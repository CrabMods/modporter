#!/usr/bin/env python3
"""Opt-in isolated compile and official named-to-SRG reobfuscation; never used by default."""
import argparse, hashlib, json, os, pathlib, subprocess, tempfile, zipfile

PIN = {
    "forge": ("forge-1.18.2-40.3.0_mapped_official_1.18.2.jar", "96c1be42004787f2701e5cace4736fa268b5b4f7f308cce8413022f017b7c0ea"),
    "tconstruct": ("TConstruct-1.18.2-3.7.2.167.jar", "f3ee9421fc214dcfd863b304fd09e9ad09b21e12f75a80b2133063972e23e6bd"),
    "mantle": ("Mantle-1.18.2-1.9.54.jar", "6d3845b4a835c19552ea7052ea26570c8c92d70b29451c35978b2f48cca156e2"),
    "javafmllanguage": ("javafmllanguage-1.18.2-40.3.0.jar", "f159657015dcd6512f68d2e589ba81aa94288a0a63c2fe5be7baa443ce9ffac3"),
    "mixin": ("mixin-0.8.5.jar", "ca15a907e4d1f6b38cefed51d7df96a83347dcfb0bc8ced53111519e991d887d"),
    "asm": ("asm-9.7.1.jar", "8cadd43ac5eb6d09de05faecca38b917a040bb9139c7edeb4cc81c740b713281"),
    "asmTree": ("asm-tree-9.7.1.jar", "9929881f59eb6b840e86d54570c77b59ce721d104e6dfd7a40978991c2d3b41f"),
    "fart": ("ForgeAutoRenamingTool-0.1.17-all.jar", "9b3e6709f542915a91b784068591159430d4e1ab8d6e35dfd9a1d69545f16682"),
    "mapping": ("srg_to_official_1.18.2.tsrg", "17161b701085fa6cae3947c9aab68f00ce5aa6bedd184f7fdc8b95f991cb18fb"),
}
MOD_ID = "modporter_legacy_tcon_rgb_1182"
VERSION = "1.0.0"
MODULE = "com.modporter.compat:legacy-tcon-rgb-forge1182"
MIXIN = "modporter_legacy_tcon_rgb_1182.mixins.json"
TARGET = "com/modporter/runtime/forge1182/tcon/mixin/LegacyModifierColorMixin.class"
runtime_output = "legacy-tcon-rgb-forge1182-" + VERSION + ".jar"

def digest(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()

def member(archive, name, payload):
    entry = zipfile.ZipInfo(name, (2020, 1, 1, 0, 0, 0))
    entry.compress_type = zipfile.ZIP_DEFLATED
    archive.writestr(entry, payload)

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--inputs", type=pathlib.Path, required=True)
    parser.add_argument("--java", type=pathlib.Path, required=True)
    parser.add_argument("--output", type=pathlib.Path, required=True, help="Existing empty destination directory")
    args = parser.parse_args()
    raw = json.loads(args.inputs.read_bytes())
    if set(raw) != set(PIN):
        raise ValueError("Expected exactly the pinned input roles")
    paths = {name: pathlib.Path(path) for name, path in raw.items()}
    for role, path in paths.items():
        name, sha = PIN[role]
        if not path.is_absolute() or path.resolve(strict=True) != path or not path.is_file() or path.name != name or digest(path) != sha:
            raise ValueError("Wrong physical pinned input for " + role)
    j = args.java.resolve(strict=True)
    javac = j.with_name("javac")
    if 'version "17' not in subprocess.check_output([str(j), "-version"], stderr=subprocess.STDOUT, text=True):
        raise ValueError("JDK 17 is required")
    out = args.output.resolve(strict=True)
    if args.output.is_symlink() or not out.is_dir() or any(out.iterdir()):
        raise ValueError("Use an empty isolated output directory")
    root = pathlib.Path(__file__).resolve().parent / "src/main"
    sources = sorted((root / "java").rglob("*.java"))
    resources = sorted(p for p in (root / "resources").rglob("*") if p.is_file())
    if len(sources) != 4 or len(resources) != 2:
        raise ValueError("Unexpected shared runtime source layout")
    env = {k: v for k, v in os.environ.items() if k not in {"CLASSPATH", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS"}}
    with tempfile.TemporaryDirectory(prefix="tcon-rgb-runtime-build-", dir=out) as work:
        tmp = pathlib.Path(work)
        classes = tmp / "classes"
        classes.mkdir()
        cp = os.pathsep.join(str(paths[k]) for k in ("forge", "tconstruct", "mantle", "javafmllanguage", "mixin", "asm", "asmTree"))
        subprocess.run([str(javac), "-J-Xmx220m", "-J-XX:ActiveProcessorCount=1", "-proc:none",
            "--release", "17", "-classpath", cp, "-d", str(classes), *map(str, sources)], check=True, timeout=60, env=env)
        named = tmp / "runtime-named.jar"
        with zipfile.ZipFile(named, "x") as z:
            manifest = f"Manifest-Version: 1.0\r\nFMLModType: MOD\r\nAutomatic-Module-Name: {MOD_ID}\r\nImplementation-Version: {VERSION}\r\nMixinConfigs: {MIXIN}\r\n\r\n"
            member(z, "META-INF/MANIFEST.MF", manifest.encode())
            for directory, fs in ((classes, sorted(classes.rglob("*.class"))), (root / "resources", resources)):
                for f in fs:
                    member(z, f.relative_to(directory).as_posix(), f.read_bytes())
        release = tmp / runtime_output
        subprocess.run([str(j), "-Xmx220m", "-XX:ActiveProcessorCount=1", "-jar", str(paths["fart"]),
             "--input", str(named), "--output", str(release), "--names", str(paths["mapping"]),
             "--reverse", *[opt for k in ("forge", "tconstruct", "mantle", "javafmllanguage", "mixin", "asm", "asmTree") for opt in ("--lib", str(paths[k]))], "--threads", "1"],
             check=True, timeout=75, env=env)
        with zipfile.ZipFile(release) as z:
            if z.testzip() is not None or TARGET not in z.namelist():
                raise ValueError("Release archive validation failed")
        bytecode = subprocess.check_output([str(j.with_name("javap")), "-p", "-c", "-v", "-classpath",
            str(release), TARGET.removesuffix(".class").replace("/", ".")], env=env, text=True, timeout=30)
        invocations = [line for line in bytecode.splitlines() if "invokestatic" in line and "TextColor." in line]
        if len(invocations) != 1 or "TextColor.m_131266_:" not in invocations[0] or 'method=["getTextColor"]' not in bytecode:
            raise ValueError("Release native invocation or TCon selector did not survive reobfuscation")
        if any(digest(path) != PIN[role][1] for role, path in paths.items()):
            raise ValueError("A pinned input changed during the build")
        receipt = {"coordinate": MODULE, "modId": MOD_ID, "version": VERSION,
                   "sha256": digest(release), "namedSha256": digest(named),
                   "inputs": {name: PIN[name][1] for name in PIN}}
        final = out / runtime_output
        if final.exists():
            raise ValueError("Destination unexpectedly appeared")
        os.link(release, final)
        print(json.dumps(receipt, sort_keys=True))
    return 0

if __name__ == "__main__":
    raise SystemExit(main())
