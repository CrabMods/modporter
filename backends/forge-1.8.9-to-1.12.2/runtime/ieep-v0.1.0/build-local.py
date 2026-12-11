#!/usr/bin/env python3
"""Build the independently verified early IEEP preview runtime from local pinned APIs."""
import argparse
from hashlib import sha256
import os
from pathlib import Path
import subprocess
import tempfile
from zipfile import ZIP_STORED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parent
PINS = {
    "named": "b6ded4c2aa2562b99b6221969486858ef7f92cac82ceabaa6076e43c6933f6ec",
    "minecraft": "fe1f9274e6dad9191bf6e6e8e36ee6ebc737f373603df0946aafcded0d53167e",
    "asm": "254b82bec9da4f8efbc8b1f93ab2b87f7465227a82b36cf3d05d9e77a0e8dd2e",
    "launchwrapper": "57f402b626d16cc2705bf2a37add7adbb074f0ca3b3102fa6e23aa303dae682f",
}
RUNTIME = "abb19856f6ad94fa7e10b6e776644f179b21b4aaf6d3669b180103e5a870d078"
OVERLAY = "4069c540b77385457b07da91e20ccbfb032d25e5f866252c4f023d59a157a4a3"
ENTITY = "a1f1d1f614d5a028bdb4c4b0a6cde5f539d203961df70120f1ac1358a04ac3d6"
RUNTIME_CLASSES = (
    "proof/ieep/boot/Plugin.class",
    "proof/ieep/boot/Patch.class",
    "com/modporter/runtime/forge1122/ieep/LegacyEntityProperties.class",
    "com/modporter/runtime/forge1122/ieep/LegacyEntityProperties$IExtendedEntityProperties.class",
    "com/modporter/runtime/forge1122/ieep/Anchor.class",
)
MANIFEST = (
    b"Manifest-Version: 1.0\r\n"
    b"FMLCorePlugin: proof.ieep.boot.Plugin\r\n"
    b"FMLCorePluginContainsFMLMod: true\r\n\r\n"
)


def digest(path):
    result = sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            result.update(chunk)
    return result.hexdigest()


def expect(path, wanted):
    got = digest(path)
    if got != wanted:
        raise SystemExit(f"{path.name}: SHA-256 mismatch: {got}; expected {wanted}")


def write_entry(archive, name, payload):
    archive.writestr(ZipInfo(name, (1980, 1, 1, 0, 0, 0)), payload)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java8", required=True, type=Path, help="JDK 8 installation")
    for key in PINS:
        parser.add_argument("--" + key, required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path, help="new directory outside this source kit")
    parser.add_argument("--with-local-compile-overlay", action="store_true",
                        help="also create the non-distributable local named Entity overlay")
    args = parser.parse_args()
    java = args.java8.resolve(strict=True) / "bin/java"
    javac = args.java8.resolve(strict=True) / "bin/javac"
    inputs = {k: getattr(args, k).resolve(strict=True) for k in PINS}
    for k, path in inputs.items():
        expect(path, PINS[k])
    out = args.out.parent.resolve(strict=True) / args.out.name
    if out == ROOT or ROOT in out.parents or out.exists() or out.is_symlink():
        raise SystemExit("Output must be a new directory outside this source kit")
    env = os.environ.copy()
    for name in ("CLASSPATH", "_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS"):
        env.pop(name, None)

    def run(*words):
        subprocess.run([str(w) for w in words], env=env, cwd=temp, check=True)

    with tempfile.TemporaryDirectory(prefix=".modporter-ieep-", dir=out.parent) as inner:
        temp = Path(inner)
        classes, canonical, final = [temp / name for name in ("classes", "canonical", "final")]
        for path in (classes, canonical, final):
            path.mkdir()
        version = subprocess.check_output([str(javac), "-version"], text=True,
                                          stderr=subprocess.STDOUT, env=env, cwd=temp).strip()
        if version != "javac 1.8.0_514":
            raise SystemExit("Byte-identical build uses the verified javac 1.8.0_514")
        classpath = os.pathsep.join(str(inputs[k]) for k in ("named", "minecraft", "asm", "launchwrapper"))
        run(javac, "-proc:none", "-encoding", "UTF-8", "-cp", classpath, "-d", classes,
            *sorted((ROOT / "src").glob("*.java")), ROOT / "tools/Canonical.java")
        run(java, "-Xmx120m", "-cp", os.pathsep.join([str(classes), str(inputs["asm"])]),
            "Canonical", classes, canonical, *RUNTIME_CLASSES)
        runtime = final / "modporter-ieep-early-runtime-0.1.0.jar"
        with ZipFile(runtime, "w", ZIP_STORED) as archive:
            for name in RUNTIME_CLASSES:
                write_entry(archive, name, (canonical / name).read_bytes())
            write_entry(archive, "META-INF/MANIFEST.MF", MANIFEST)
        expect(runtime, RUNTIME)
        if args.with_local_compile_overlay:
            converter = temp / "converter"
            converter.mkdir()
            altered = temp / "Entity.class"
            run(javac, "-proc:none", "-encoding", "UTF-8", "-cp", inputs["asm"], "-d", converter,
                ROOT / "tools/Patch.java")
            run(java, "-Xmx120m", "-cp", os.pathsep.join([str(converter), str(inputs["asm"])]),
                "Patch", inputs["named"], altered)
            expect(altered, ENTITY)
            local = final / "compile-only-local"
            local.mkdir()
            overlay = local / "named-compile-overlay.jar"
            with ZipFile(overlay, "w", ZIP_STORED) as archive:
                write_entry(archive, "net/minecraft/entity/Entity.class", altered.read_bytes())
            expect(overlay, OVERLAY)
        for k, path in inputs.items():
            expect(path, PINS[k])
        if out.exists() or out.is_symlink():
            raise SystemExit("Refusing to replace output created during the build")
        final.rename(out)
    print(f"{RUNTIME}  {out / runtime.name}")
    if args.with_local_compile_overlay:
        print(f"{OVERLAY}  {out / 'compile-only-local/named-compile-overlay.jar'}")


if __name__ == "__main__":
    main()
