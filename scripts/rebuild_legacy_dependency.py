"""Rebuild a pinned target dependency from its complete source JAR. Never rewrite the released binary."""
import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import subprocess
import zipfile


def require(ok, message):
    if not ok:
        raise ValueError(message)


def sha(file):
    with file.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def classpath(files):
    return os.pathsep.join(str(path.resolve(strict=True)) for path in files)


def rebuild(args):
    java = "java.exe" if os.name == "nt" else "java"
    javac = "javac.exe" if os.name == "nt" else "javac"
    launcher = args.java_home / "bin" / java
    compiler = args.legacy_home / "bin" / javac
    runtime = args.legacy_home / "bin" / java
    stage = args.output.resolve()
    helper = Path(__file__).with_name("BuildSourceSdk.java")
    tools = [args.producer, args.source, args.release, args.asm, args.sdk, args.mappings,
             args.reverse, args.forgegradle, launcher, compiler, runtime, helper, Path(__file__)]
    libs = sorted(args.libraries.rglob("*.jar"))
    require(libs, "Missing game libraries")
    inputs = {str(p.resolve()): sha(p) for p in [*tools, *args.compile_lib, *libs]}
    require(sha(args.source) == args.source_sha256 and sha(args.release) == args.release_sha256,
            "Source or release differs from pin")
    stage.mkdir(exist_ok=False)
    classes = stage / "classes"
    classes.mkdir()
    sources = []
    edits = []
    with zipfile.ZipFile(args.source) as source, zipfile.ZipFile(args.release) as binary:
        for archive in (source, binary):
            require(archive.testzip() is None and len(archive.namelist()) == len(set(archive.namelist())),
                    "Corrupt archive or duplicate paths")
        expected = {n for n in binary.namelist() if not n.endswith("/")}
        transformers = [n for n in source.namelist() if n.endswith("_at.cfg")]
        require(len(transformers) == 1, "Expected one original access transformer")
        at = stage / "source-at.cfg"
        at.write_bytes(source.read(transformers[0]))
        for name in source.namelist():
            if name.endswith("/"):
                continue
            require(not PurePosixPath(name).is_absolute() and ".." not in PurePosixPath(name).parts
                    and "\\" not in name and ":" not in name and not name.endswith(".class"), "Bad source entry")
            raw = source.read(name)
            if name.endswith(".java"):
                path = stage / "source" / name
                path.parent.mkdir(parents=True, exist_ok=True)
                with path.open("xb") as stream:
                    stream.write(raw)
                rule = None
                if all(token in raw for token in (b"Inflater", b"Deflater", b"writeByteArray", b"writeVarInt", b"PacketBuffer")):
                    rule = "LegacyCompressedFrames"
                elif all(token in raw for token in (b"findContainerFor", b"findUniqueIdentifierFor")):
                    rule = "LegacyRegistryOwners"
                if rule:
                    generated = stage / "generated" / name
                    generated.parent.mkdir(parents=True, exist_ok=True)
                    subprocess.run([launcher, "-cp", args.producer, "com.modporter.rules.legacy." + rule, path, generated],
                                   check=True)
                    edits.append({"rule": rule, "file": name, "input": sha(path), "generated": sha(generated)})
                    path = generated
                sources.append(path)
            else:
                entry = "META-INF/" + name if name.endswith("_at.cfg") and "/" not in name else name
                if name == "META-INF/MANIFEST.MF":
                    raw = binary.read(name)
                elif name.endswith(".info"):
                    raw = raw.replace(b"${version}", args.version.encode()).replace(b"${mc_version}", b"1.8.9")
                require(entry in expected and raw == binary.read(entry), "Resource differs: " + name)
                path = classes / entry
                path.parent.mkdir(parents=True, exist_ok=True)
                with path.open("xb") as stream:
                    stream.write(raw)
    require(len(edits) == args.expected_edits and edits, "Unexpected number of dependency edits")
    access = stage / "named-access.jar"
    subprocess.run([launcher, "-cp", args.asm, helper, args.sdk, at, access, args.reverse], check=True)
    cp = [access, args.sdk, args.asm, *args.compile_lib, *[j for j in libs if not j.name.startswith("asm-all")]]
    paths = stage / "sources.args"
    paths.write_text("".join(f'"{p.as_posix()}"\n' for p in sources), encoding="utf8")
    with (stage / "javac.log").open("xb") as log:
        subprocess.run([compiler, "-J-Duser.language=en", "-encoding", "UTF-8", "-proc:none", "-g", "-cp",
                        classpath(cp), "-d", classes, "@" + str(paths)], stdout=log, stderr=subprocess.STDOUT, check=True)
    partial = stage / "compiled.jar"
    with zipfile.ZipFile(partial, "x") as out:
        for file in sorted(classes.rglob("*")):
            if file.is_file():
                entry = zipfile.ZipInfo(file.relative_to(classes).as_posix(), (1980, 1, 1, 0, 0, 0))
                out.writestr(entry, file.read_bytes(), compress_type=zipfile.ZIP_DEFLATED)
    jar = stage / args.release.name
    subprocess.run([runtime, "-cp", classpath([args.forgegradle, classes, args.sdk, *libs]),
                    "net.md_5.specialsource.SpecialSource", "-l", "-i", partial, "-o", jar, "-m", args.mappings],
                   check=True)
    with zipfile.ZipFile(jar) as rebuilt:
        entries = [n for n in rebuilt.namelist() if not n.endswith("/")]
        require(rebuilt.testzip() is None and len(entries) == len(expected) and set(entries) == expected,
                "Rebuilt class or resource inventory differs")
    require(all(sha(Path(p)) == digest for p, digest in inputs.items()), "Rebuild input changed during compilation")
    record = dict(inputs=inputs, producer=sha(args.producer), source=sha(args.source), release=sha(args.release),
                  edits=edits, sourceFiles=len(sources), classes=sum(n.endswith(".class") for n in expected),
                  jar=jar.name, sha256=sha(jar))
    (stage / "receipt.json").write_text(json.dumps(record, indent=2) + "\n", encoding="utf8")
    print(record["jar"], record["sourceFiles"], record["classes"], record["sha256"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("source", "release", "output", "java-home", "legacy-home", "asm", "sdk", "mappings",
                "reverse", "forgegradle", "libraries", "producer"):
        parser.add_argument("--" + key, type=Path, required=True)
    for key in ("source-sha256", "release-sha256", "version"):
        parser.add_argument("--" + key, required=True)
    parser.add_argument("--compile-lib", type=Path, action="append", default=[])
    parser.add_argument("--expected-edits", type=int, default=1)
    rebuild(parser.parse_args())
