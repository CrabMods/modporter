"""Compile a separate test mod for an isolated Forge 1.7.10 server or 1.8.9 client."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

SOURCE = (Path(__file__).resolve().parents[1] / "backends/forge-1.7.10-to-forge-1.8.9"
          / "src/test/resources/routes/legacy")
CLIENT = ("LegacyInputObserver189.java", "LegacyWorldGate189.java")
SERVER = ("LegacySourceDrop1710.java",)
PLUGIN = "com.modporter.validation.legacy.observer.LegacyInputObserver189"


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def package(args):
    binaries = args.java_home / "bin"
    java = binaries / ("java.exe" if os.name == "nt" else "java")
    javac = binaries / ("javac.exe" if os.name == "nt" else "javac")
    libs = sorted(args.libraries.rglob("*.jar"))
    if not libs:
        raise ValueError("Missing game libraries")
    sources = [SOURCE / name for name in (CLIENT if args.role == "client" else SERVER)]
    evidence = args.output.with_suffix(".inputs.json")
    if args.output.exists() or evidence.exists():
        raise ValueError("Output or build receipt already exists")
    if args.text_input and args.role != "client":
        raise ValueError("Only the client accepts a private text fixture")
    files = [*sources, args.sdk, args.srg, args.forgegradle, java, javac]
    if args.text_input:
        files.append(args.text_input)
    inventory = {p.name: sha(p) for p in files}
    dependencies = {p.relative_to(args.libraries).as_posix(): sha(p) for p in libs}
    cp = os.pathsep.join(map(str, [args.forgegradle, args.sdk, *libs]))
    with tempfile.TemporaryDirectory(dir=args.output.parent, prefix="legacy-test-") as tmp:
        work = Path(tmp)
        out = work / "classes"
        out.mkdir()
        subprocess.run([javac, "-encoding", "UTF-8", "-source", "8", "-target", "8", "-proc:none",
                        "-cp", cp, "-d", out, *sources], check=True)
        mcp = work / "test-mcp.jar"
        with zipfile.ZipFile(mcp, "x") as archive:
            if args.role == "client":
                archive.writestr("META-INF/MANIFEST.MF",
                                 "Manifest-Version: 1.0\r\nFMLCorePlugin: " + PLUGIN +
                                 "\r\nFMLCorePluginContainsFMLMod: true\r\n\r\n")
                if args.text_input:
                    archive.write(args.text_input, "test-input.txt")
            for file in sorted(out.rglob("*.class")):
                archive.write(file, file.relative_to(out).as_posix())
        target = work / "test-srg.jar"
        subprocess.run([java, "-cp", cp, "net.md_5.specialsource.SpecialSource",
                        "-l", "-i", mcp, "-o", target, "-m", args.srg], check=True)
        with zipfile.ZipFile(target) as z:
            if z.testzip() is not None or len(z.namelist()) != len(set(z.namelist())):
                raise ValueError("Invalid remapped test archive")
            if not all(any(n.endswith("/" + p.stem + ".class") for n in z.namelist()) for p in sources):
                raise ValueError("Missing probe entry point")
        if any(sha(p) != inventory[p.name] for p in files) or any(
                sha(args.libraries / name) != digest for name, digest in dependencies.items()):
            raise ValueError("Probe inputs changed while compiling")
        with args.output.open("xb") as stream:
            stream.write(target.read_bytes())
        with evidence.open("x", encoding="utf-8") as stream:
            json.dump(dict(role=args.role, inputs=inventory, libraries=dependencies,
                           probe=sha(args.output)), stream, indent=2)
    print(sha(args.output), args.output)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--role", choices=["client", "source-server"], required=True)
    for key in ("java-home", "sdk", "srg", "libraries", "forgegradle", "output"):
        parser.add_argument("--" + key, type=Path, required=True)
    parser.add_argument("--text-input", type=Path)
    package(parser.parse_args())


if __name__ == "__main__":
    main()
