#!/usr/bin/env python3
"""Build only the native events ABI, never a replacement SDK or a game jar."""
import argparse
from hashlib import sha256
from io import BytesIO
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZIP_STORED, ZipFile, ZipInfo

HERE = Path(__file__).resolve().parent
ROOT = "com/modporter/runtime/forge1122/legacy/nativeevents/"
API = ("NativeEventSlots", "LegacyRuntimeMod", "LegacyHurtAmount", "LegacyWorldEventSlot", "LegacyEntityEventSlots",
       "LegacyPlayerEventSlot", "LegacyPlayerCloneSlot", "LegacyLivingAttackSlots", "LegacyLivingDropsSlot")
PINS = {
    "sdk": "b6ded4c2aa2562b99b6221969486858ef7f92cac82ceabaa6076e43c6933f6ec",
    "asm": "254b82bec9da4f8efbc8b1f93ab2b87f7465227a82b36cf3d05d9e77a0e8dd2e",
    "guava": "972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480",
    "launchwrapper": "57f402b626d16cc2705bf2a37add7adbb074f0ca3b3102fa6e23aa303dae682f",
    "log4j": "1205ab764b1326f7d96d99baa4a4e12614599bf3d735790947748ee116511fa2",
}
AT = "26069a03bb185bef49073f4cfcad11019f1caf886fb168e881479541afa327bb"
EXPECTED = "70e5bdd355b0d7cd036ccdc6aa5fab8ad8d998d99c45a40ac81ab7cdd9e5e42b"


def check(path, expected):
    if not path.is_file() or path != path.resolve(strict=True) or sha256(path.read_bytes()).hexdigest() != expected:
        raise ValueError("Not the exact physical input: " + str(path))
    return path


def pack(classes, cfg):
    entries = {"META-INF/MANIFEST.MF": (b"Manifest-Version: 1.0\r\n"
                b"Maven-Artifact: com.modporter:forge1122-legacy-runtime:2.0.0\r\n"
                b"FMLAT: modporter_events_at.cfg\r\n\r\n"),
               "META-INF/modporter_events_at.cfg": cfg.read_bytes()}
    expected = sorted(ROOT + n + ".class" for n in API)
    if sorted(p.relative_to(classes).as_posix() for p in classes.rglob("*") if p.is_file()) != expected:
        raise ValueError("Unexpected event runtime output")
    for name in expected:
        content = (classes / name).read_bytes()
        if content[:8] != b"\xca\xfe\xba\xbe\x00\x00\x00\x34":
            raise ValueError("Expected Java 8 classfile")
        if any(token in content for token in (b"java/lang/reflect", b"java/lang/invoke", b"java/lang/Class",
                                              b"forName", b"getDeclared", b"setAccessible", b"ReflectionHelper")):
            raise ValueError("Non-native access in " + name)
        entries[name] = content
    out = BytesIO()
    with ZipFile(out, "w", compression=ZIP_STORED) as jar:
        for name, data in entries.items():
            info = ZipInfo(name)
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            jar.writestr(info, data)
    return out.getvalue()


def build(a):
    paths = [check(getattr(a, k).absolute(), h) for k, h in PINS.items()]
    cfg = check(HERE / "src/main/resources/META-INF/modporter_events_at.cfg", AT)
    sources = sorted((HERE / "src/main/java").rglob("*.java"))
    if [s.relative_to(HERE / "src/main/java").as_posix() for s in sources] != sorted(ROOT+n+".java" for n in API):
        raise ValueError("Unexpected event runtime source set")
    target = a.output.absolute()
    if os.path.lexists(target):
        raise FileExistsError(target)
    env = os.environ.copy()
    for k in ("CLASSPATH", "_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "JDK_JAVAC_OPTIONS"):
        env.pop(k, None)
    env.update(LC_ALL="C", TZ="UTC")
    jdk = a.java_home.resolve(strict=True) / "bin"
    version = subprocess.run([jdk / "java", "-version"], capture_output=True, text=True, env=env, check=True).stderr
    if 'openjdk version "1.8.0_514"' not in version or "(Temurin)(build 1.8.0_514-b01)" not in version:
        raise ValueError("Use Temurin 8u514-b01")
    with TemporaryDirectory(prefix=".event-runtime-", dir=target.parent) as d:
        temp = Path(d)
        view, classes, tools = (temp / name for name in ("view", "classes", "tools"))
        for p in (view, classes, tools):
            p.mkdir()
        javac = [jdk / "javac", "-J-Xmx240m", "-J-XX:+UseSerialGC", "-J-XX:ActiveProcessorCount=1",
                 "-encoding", "UTF-8", "-proc:none", "-Xlint:all", "-Werror"]
        cp = os.pathsep.join(map(str, paths))

        def run(argv):
            subprocess.run(argv, check=True, cwd=temp, env=env)

        run(javac + ["-cp", cp, "-d", tools, HERE / "tools/EventCompilerView.java"])
        run([jdk / "java", "-Xmx192m", "-XX:+UseSerialGC", "-XX:ActiveProcessorCount=1",
             "-cp", str(tools) + os.pathsep + cp, "EventCompilerView", cfg, paths[0], view])
        run(javac + ["-cp", str(view) + os.pathsep + cp, "-d", classes, *sources])
        for k, path in zip(PINS, paths):
            check(path, PINS[k])
        payload = pack(classes, check(cfg, AT))
        digest = sha256(payload).hexdigest()
        if digest != EXPECTED:
            raise ValueError("Unexpected event runtime SHA-256 " + digest)
        stage = temp / "approved.jar"
        stage.write_bytes(payload)
        os.link(stage, target)
        print(digest, target)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in (*PINS, "java-home", "output"):
        parser.add_argument("--"+name, required=True, type=Path)
    build(parser.parse_args())
