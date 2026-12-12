#!/usr/bin/env python3
"""Build the side-neutral biome dictionary bridge. Never include game, capture or test classes."""
import argparse
from hashlib import sha256
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZIP_STORED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parent
PACKAGE = "com/modporter/runtime/forge1122/biome/"
PINS = {
    "named": "b6ded4c2aa2562b99b6221969486858ef7f92cac82ceabaa6076e43c6933f6ec",
    "minecraft": "fe1f9274e6dad9191bf6e6e8e36ee6ebc737f373603df0946aafcded0d53167e",
}
RUNTIME = "867ac79dbc34c3f5dc3f4445144a48fddb9dd74267262e14dd8407ebb44d9ee1"


def pin(file, expected):
    if not file.is_file() or file != file.resolve(strict=True) or sha256(file.read_bytes()).hexdigest() != expected:
        raise ValueError("Unverified physical input: " + str(file))
    return file


def pack(stage, classes):
    expected = sorted(PACKAGE + n + ".class" for n in ("Anchor", "BiomeIndex", "LegacyBiomeType", "NativeBiomeTags", "StockBiomes"))
    actual = sorted(p.relative_to(classes).as_posix() for p in classes.rglob("*") if p.is_file())
    if actual != expected:
        raise ValueError("Unexpected runtime classes")
    files = {"META-INF/MANIFEST.MF": b"Manifest-Version: 1.0\r\n\r\n"}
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
    with TemporaryDirectory(prefix=".biome-dictionary-", dir=target.parent) as d:
        temp = Path(d)
        classes = temp / "classes"
        classes.mkdir()
        javac = [jdk / "javac", "-J-Xmx230m", "-J-XX:+UseSerialGC", "-J-XX:ActiveProcessorCount=1",
                 "-encoding", "UTF-8", "-proc:none", "-Xlint:all", "-Werror"]
        cp = os.pathsep.join(str(path) for path in paths.values())
        subprocess.run(javac + ["-cp", cp, "-d", classes, *sorted((ROOT / "src").glob("*.java"))],
                       check=True, cwd=temp, env=env)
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
