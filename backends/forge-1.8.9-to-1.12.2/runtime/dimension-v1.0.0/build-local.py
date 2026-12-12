#!/usr/bin/env python3
"""Build just the early provider compatibility plugin. The named compiler view stays temporary."""
import argparse
from hashlib import sha256
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZIP_STORED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parent
PACKAGE = "com/modporter/runtime/forge1122/dimension/"
PROVIDER = "net/minecraft/world/WorldProvider.class"
PINS = {
    "old": "0f96b578156f7508806de0cc8c26ddd2b3dbd41d28d913ad5531177626629192",
    "named": "b6ded4c2aa2562b99b6221969486858ef7f92cac82ceabaa6076e43c6933f6ec",
    "minecraft": "fe1f9274e6dad9191bf6e6e8e36ee6ebc737f373603df0946aafcded0d53167e",
    "asm": "254b82bec9da4f8efbc8b1f93ab2b87f7465227a82b36cf3d05d9e77a0e8dd2e",
    "launchwrapper": "57f402b626d16cc2705bf2a37add7adbb074f0ca3b3102fa6e23aa303dae682f",
}
RUNTIME = "ffd7e4f8a1691655bd2208e0d36d4168a485ae3c8a2cfa72ce2fbb769766c222"


def pin(file, expected):
    if not file.is_file() or file != file.resolve(strict=True) or sha256(file.read_bytes()).hexdigest() != expected:
        raise ValueError("Unverified physical input: " + str(file))
    return file


def pack(stage, classes):
    expected = sorted(PACKAGE + n + ".class" for n in ("Anchor", "ProviderId", "boot/Plugin", "boot/Patch"))
    actual = sorted(p.relative_to(classes).as_posix() for p in classes.rglob("*") if p.is_file())
    if actual != expected:
        raise ValueError("Unexpected runtime classes")
    files = {"META-INF/MANIFEST.MF": (b"Manifest-Version: 1.0\r\n"
             b"FMLCorePlugin: com.modporter.runtime.forge1122.dimension.boot.Plugin\r\n"
             b"FMLCorePluginContainsFMLMod: true\r\n\r\n")}
    for name in expected:
        content = (classes / name).read_bytes()
        if content[:8] != b"\xca\xfe\xba\xbe\x00\x00\x00\x34":
            raise ValueError("Not Java 8: " + name)
        if any(s in content for s in (b"java/lang/reflect", b"java/lang/invoke", b"java/lang/Class",
                                       b"getClass", b"getDeclared", b"setAccessible", b"ReflectionHelper")):
            raise ValueError("Unexpected dynamic lookup: " + name)
        files[name] = content
    with ZipFile(stage, "x", compression=ZIP_STORED) as archive:
        for name, content in files.items():
            info = ZipInfo(name)
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            archive.writestr(info, content)


def build(args):
    paths = {k: pin(getattr(args, k).absolute(), sha) for k, sha in PINS.items()}
    target = args.output.absolute()
    if os.path.lexists(target):
        raise FileExistsError(target)
    env = os.environ.copy()
    for k in ("CLASSPATH", "_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "JDK_JAVAC_OPTIONS"):
        env.pop(k, None)
    env.update(LC_ALL="C", TZ="UTC")
    jdk = args.java_home.resolve(strict=True) / "bin"
    version = subprocess.run([jdk / "java", "-version"], capture_output=True, text=True, env=env, check=True).stderr
    if 'openjdk version "1.8.0_514"' not in version or "(Temurin)(build 1.8.0_514-b01)" not in version:
        raise ValueError("Use Temurin 8u514-b01")
    with TemporaryDirectory(prefix=".provider-compile-", dir=target.parent) as d:
        temp = Path(d)
        view, classes, tools = (temp / name for name in ("view", "classes", "tools"))
        for folder in (view, classes, tools):
            folder.mkdir()
        for name in ("old", "named"):
            with ZipFile(paths[name]) as sdk:
                (temp / (name + ".class")).write_bytes(sdk.read(PROVIDER))
        overlay = view / PROVIDER
        overlay.parent.mkdir(parents=True)
        javac = [jdk / "javac", "-J-Xmx230m", "-J-XX:+UseSerialGC", "-J-XX:ActiveProcessorCount=1",
                 "-encoding", "UTF-8", "-proc:none", "-Xlint:all", "-Werror"]
        cp = os.pathsep.join(str(f) for k, f in paths.items() if k != "old")

        def run(argv):
            subprocess.run(argv, check=True, cwd=temp, env=env)

        run(javac + ["-cp", cp, "-d", classes, ROOT / "src/Plugin.java", ROOT / "src/Patch.java"])
        run(javac + ["-cp", str(classes) + os.pathsep + cp, "-d", tools, ROOT / "tools/CompileView.java"])
        run([jdk / "java", "-Xmx150m", "-XX:+UseSerialGC", "-XX:ActiveProcessorCount=1", "-cp",
             os.pathsep.join([str(tools), str(classes), cp]), "com.modporter.runtime.forge1122.dimension.boot.CompileView",
             temp / "old.class", temp / "named.class", overlay])
        run(javac + ["-cp", str(view) + os.pathsep + cp, "-d", classes, ROOT / "src/ProviderId.java", ROOT / "src/Anchor.java"])
        for k, path in paths.items():
            pin(path, PINS[k])
        stage = temp / "checked.jar"
        pack(stage, classes)
        sha = sha256(stage.read_bytes()).hexdigest()
        if sha != RUNTIME:
            raise ValueError("Unexpected runtime digest " + sha)
        os.link(stage, target)
        print(sha, target)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in (*PINS, "java-home", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    build(parser.parse_args())
