"""Build the test-only Forge 43.5 client observer offline. Never build or modify the candidate here."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import zipfile

SOURCES = Path(__file__).resolve().parents[1] / "src/test/resources/benchmark-process/forge43-item"
SDK = "aae677760e3fcce6ea730299b9846f0dbf8301d981c8bbe87f4680d5e159fa4d"
SDK_PROFILES = {
    "original": SDK,
    "fg6-43.5-1ce7a1cb": "1ce7a1cbd0e6ec314fb38b11d009a794d252ed65949d4295e7adc66af52a4884",
}
RENAMER = "86a5c5d35b87e19c3ea99ffdc6d8e12b2bca3067a646a40a9fd91b6dc0d9376c"
MAPPING = "223e759b10b8959c1b91ef59e2cb669896c2978017d67eb03cad337d18f3f287"


def check(ok, detail):
    if not ok:
        raise ValueError(detail)


def sha(path):
    with path.open("rb") as fh:
        return hashlib.file_digest(fh, "sha256").hexdigest()


def classpath(lock, profile="original"):
    """TSV: SHA-256 TAB file name (absolute, or relative to lock), one row per SDK file in compiler order."""
    check(profile in SDK_PROFILES, "Unknown Forge 43.5 SDK profile")
    names, hashes = [], []
    for line in lock.read_text(encoding="utf-8-sig").splitlines():
        fingerprint, name = line.split("\t", 1)
        path = (lock.parent / name).resolve(strict=True)
        check(path.is_file() and sha(path) == fingerprint, f"SDK changed: {name}")
        check(os.pathsep not in str(path), "Classpath contains a path separator")
        names.append(path)
        hashes.append(fingerprint)
    sequence = ("\n".join(hashes) + "\n").encode("ascii")
    check(len(names) == 101 and hashlib.sha256(sequence).hexdigest() == SDK_PROFILES[profile], "Wrong Forge 43.5 SDK or entry order")
    return names


def save(path, data):
    with path.open("xb") as stream:
        stream.write(data)
    return path


def json_file(path, obj):
    return save(path, json.dumps(obj, sort_keys=True, indent=2).encode())


def command(out, tag, exe, flags, args, admit):
    # Keep JDK options outside the javac argument file. Avoid the Windows command-line length limit.
    argline = []
    for arg in map(str, args):
        check(not any(c in arg for c in '"\r\n\t'), "Unsafe argument file string")
        argline.append('"' + arg.replace("\\", "\\\\") + '"')
    argfile = save(out / (tag + ".args"), ("\n".join(argline) + "\n").encode("utf-8"))
    prefix = "-J" if tag == "compile" else ""
    vm = ["-XX:-UsePerfData", "-XX:+UseSerialGC", "-XX:ActiveProcessorCount=1",
          "-Djava.io.tmpdir=" + str(out), "-Duser.home=" + str(out), "-Dfile.encoding=UTF-8", *flags]
    argv = [str(exe), *(prefix + arg for arg in vm), "@" + str(argfile)]
    json_file(out / (tag + ".argv.json"), argv)
    timeout = admit()
    with (out / (tag + ".raw")).open("xb") as stream:
        result = subprocess.run(argv, cwd=out, stdout=stream, stderr=subprocess.STDOUT, timeout=timeout,
                                env=dict(os.environ, TMPDIR=str(out), TEMP=str(out), TMP=str(out)), check=False)
    save(out / (tag + ".exit"), f"{result.returncode}\n".encode())
    result.check_returncode()
    return {"arguments": sha(argfile), "console": sha(out / (tag + ".raw")), "exit": result.returncode}


def build(args, admit=lambda: 240, *, sdk_profile="original"):
    check(not any(os.getenv(k) for k in ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "CLASSPATH",
                                         "MOD_CLASSES", "JDK_JAVAC_OPTIONS")), "Unset injected Java arguments")
    home = args.java_home.resolve(strict=True)
    java = home / "bin" / ("java.exe" if os.name == "nt" else "java")
    javac = home / "bin" / ("javac.exe" if os.name == "nt" else "javac")
    release = (home / "release").read_text(encoding="utf-8").splitlines()
    check(any(line.startswith('JAVA_VERSION="17.') for line in release), "Use a Java 17 JDK")
    rename = args.renamer.resolve(strict=True)
    names = args.names.resolve(strict=True)
    lock = args.sdk_tsv.resolve(strict=True)
    check(sha(rename) == RENAMER and sha(names) == MAPPING, "Wrong renamer or official-to-SRG mapping")
    libs = classpath(lock, sdk_profile)
    sources = [SOURCES / "java" / (stem + ".java") for stem in ("ItemActionProbe", "ItemInputGate", "SupportTrial")]
    metadata = {name: SOURCES / "resources" / name for name in ("pack.mcmeta", "META-INF/mods.toml")}
    checked = [Path(__file__).resolve(), lock, java, javac, home / "lib/modules", home / "release",
               *libs, rename, names, *sources, *metadata.values()]

    def snapshot():
        return {str(path): sha(path) for path in checked}

    before = snapshot()
    out = args.out.parent.resolve(strict=True) / args.out.name
    out.mkdir(mode=0o700)
    json_file(out / "inputs.json", before)
    classes = out / "classes"
    classes.mkdir()
    compiled = command(out, "compile", javac, ["-Xmx163m"],
                       ["-Xlint:all", "-Werror", "-proc:none", "--release", "17", "-encoding", "UTF-8",
                        "-cp", os.pathsep.join(map(str, libs)), "-d", classes, *sources], admit)
    named = out / "observer-named.jar"
    files = {file.relative_to(classes).as_posix(): file for file in classes.rglob("*.class")}
    files.update(metadata)
    with zipfile.ZipFile(named, mode="x") as jar:
        for name in sorted(files):
            jar.writestr(zipfile.ZipInfo(name), files[name].read_bytes(), compress_type=zipfile.ZIP_DEFLATED)
    jar_path = out / "mp-item-probe.jar"
    rename_args = ["-cp", rename, "net.minecraftforge.renamer.Main", "--input", named, "--output", jar_path,
                   "--names", names]
    for lib in libs:
        rename_args.extend(["--lib", lib])
    renamed = command(out, "reobf", java, ["-Xmx218m"], [*rename_args, "--disable-abstract-param"], admit)
    with zipfile.ZipFile(jar_path) as jar:
        members = [row for row in jar.namelist() if not row.endswith("/")]
        check(jar.testzip() is None and sorted(members) == sorted(files), "Renamer changed archive membership")
        for name, source in metadata.items():
            check(jar.read(name) == source.read_bytes(), "Renamer changed mod resources")
        data = b"".join(jar.read(name) for name in members if name.endswith(".class"))
        check(all(word not in data for word in (b"java/lang/reflect", b"EmbeddedChannel", b"FakePlayer",
              b"Serverbound", b"setBlockAndUpdate")), "Disallowed observer or unremapped call")
        check(b"net/minecraft/client/KeyMapping" in data and b"net/minecraft/world/entity/item/ItemEntity" in data,
              "Missing client input path or physical item observation")
    check(before == snapshot(), "Observer inputs changed during the build")
    report = {"sdkProfile": sdk_profile, "sdk": SDK_PROFILES[sdk_profile], "inputs": sha(out / "inputs.json"),
              "named": sha(named), "observer": sha(jar_path),
              "compile": compiled, "reobf": renamed}
    json_file(out / "build.json", report)
    return report


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    for name in ("java-home", "renamer", "names", "sdk-tsv", "out"):
        cli.add_argument("--" + name, type=Path, required=True)
    cli.add_argument("--sdk-profile", choices=tuple(SDK_PROFILES), default="original",
                     help="Exact SDK and classpath order; no automatic fallback")
    args = cli.parse_args()
    print(json.dumps(build(args, sdk_profile=args.sdk_profile), sort_keys=True))


if __name__ == "__main__":
    main()
