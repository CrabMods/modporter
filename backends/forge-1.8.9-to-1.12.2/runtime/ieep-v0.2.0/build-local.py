#!/usr/bin/env python3
"""Build the independently verified direct-access early IEEP runtime from local pinned APIs."""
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
RUNTIME = "f5c5bbf74c420d2c3f23a864a6cc72e9bd36be32e5b40d9dd1f6e6e8dad95bc1"
OVERLAY = "db983502239c0591c93d3e12c843fe7c4f5770a28d983c1608fd391200844cdd"
ENTITY = "8f50cb1a2e8c99e1d773e50c47a405e17d9c2c46b9134d20a7b251140f4fc511"
RUNTIME_CLASSES = (
    "com/modporter/runtime/forge1122/ieep/boot/Plugin.class",
    "com/modporter/runtime/forge1122/ieep/boot/Patch.class",
    "com/modporter/runtime/forge1122/ieep/LegacyEntityProperties.class",
    "com/modporter/runtime/forge1122/ieep/LegacyEntityProperties$IExtendedEntityProperties.class",
    "com/modporter/runtime/forge1122/ieep/Anchor.class",
)
MANIFEST = (
    b"Manifest-Version: 1.0\r\n"
    b"FMLCorePlugin: com.modporter.runtime.forge1122.ieep.boot.Plugin\r\n"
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
        run(javac, "-Xlint:all", "-Werror", "-proc:none", "-encoding", "UTF-8", "-cp", classpath, "-d", classes,
            *sorted((ROOT / "src").glob("*.java")), ROOT / "tools/Canonical.java", ROOT / "tools/CompileOverlay.java")
        run(java, "-Xmx120m", "-cp", os.pathsep.join([str(classes), str(inputs["asm"])]),
            "Canonical", classes, canonical, *RUNTIME_CLASSES)
        # Reject unexpected helper classes, indirect access or embedded game code.
        actual = {p.relative_to(canonical).as_posix() for p in canonical.rglob("*.class")}
        if actual != set(RUNTIME_CLASSES):
            raise SystemExit("Unexpected IEEP classes")
        for name in actual:
            data = (canonical / name).read_bytes()
            if any(x in data for x in (b"java/lang/reflect/", b"getDeclaredField", b"setAccessible", b"java/lang/invoke/MethodHandles", b"sun/misc/Unsafe")):
                raise SystemExit(f"Indirect access in {name}")
        runtime = final / "modporter-ieep-early-runtime-0.2.0.jar"
        with ZipFile(runtime, "w", ZIP_STORED) as archive:
            for name in RUNTIME_CLASSES:
                write_entry(archive, name, (canonical / name).read_bytes())
            write_entry(archive, "META-INF/MANIFEST.MF", MANIFEST)
        expect(runtime, RUNTIME)
        if args.with_local_compile_overlay:
            altered = temp / "Entity.class"
            run(java, "-Xmx120m", "-cp",
                os.pathsep.join(map(str, (classes, inputs["asm"], inputs["launchwrapper"]))),
                "com.modporter.runtime.forge1122.ieep.boot.CompileOverlay", inputs["named"], altered)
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
