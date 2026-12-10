#!/usr/bin/env python3
"""Build the opt-in shared Forge 1.12.2 runtime from source; no downloads or registration."""
from argparse import ArgumentParser
from hashlib import sha256
from io import BytesIO
import os
from pathlib import Path
from subprocess import CalledProcessError, run
from tempfile import TemporaryDirectory
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

HERE = Path(__file__).resolve().parent
NAMESPACE = "com/modporter/runtime/forge1122/legacy/"
CLASSES = (
    "LegacyRuntimeAbi", "LegacyWorldDifficulty",
    "ai/LegacyRangedAttackGoal", "ai/LegacyRangedAttackMob",
    "LegacyMeleeRuntimeAbi", "ai/LegacyMeleeSwing", "ai/LegacyMeleeSwing$1",
    "ai/LegacyMeleeAttackGoal", "LegacyRuntimeMod",
    "LegacyWorldBlockState", "LegacyWorldBlockState$1",
)
ARTIFACT = "com.modporter:forge1122-legacy-runtime:1.3.0"
ARTIFACT_SHA256 = "44c6022041191a3aa963a0b7d4048ee3aac4493678a7a74f656c46e7489708ee"
SDK_SHA256 = "b6ded4c2aa2562b99b6221969486858ef7f92cac82ceabaa6076e43c6933f6ec"
MAPPINGS_SHA256 = "ce0236398c345807f5edecca4e5364ec7dff796df06fc7b2a46710f8b6e3f650"
ASM_SHA256 = "254b82bec9da4f8efbc8b1f93ab2b87f7465227a82b36cf3d05d9e77a0e8dd2e"

def verified(path, expected, label):
    with path.open("rb") as source:
        digest = sha256()
        for chunk in iter(lambda: source.read(1 << 20), b""):
            digest.update(chunk)
    if digest.hexdigest() != expected:
        raise ValueError(f"{label} SHA-256 mismatch: expected {expected}; got {digest.hexdigest()}")
    return path.resolve(strict=True)

def tool_env():
    env = os.environ.copy()
    for name in ("CLASSPATH", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "JDK_JAVAC_OPTIONS", "NASHORN_ARGS"):
        env.pop(name, None)
    env.update(LC_ALL="C", TZ="UTC")
    return env

def no_overwrite(path, payload, stage, *, mode=0o600):
    temp = stage / "approved.jar"
    fd = os.open(temp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, mode)
    with os.fdopen(fd, "wb") as destination:
        destination.write(payload)
    os.link(temp, path)  # Writes only the verified artifact, atomically, never overwrites.

def pack(reobf):
    names = [NAMESPACE + name + ".class" for name in CLASSES]
    out = BytesIO()
    with ZipFile(reobf) as source, ZipFile(out, "w", compression=ZIP_DEFLATED, compresslevel=9) as result:
        if sorted(source.namelist()) != sorted(names):
            raise ValueError("Unexpected runtime classes; refusing to package extra content")
        for name, payload in (
            ("META-INF/MANIFEST.MF", f"Manifest-Version: 1.0\r\nMaven-Artifact: {ARTIFACT}\r\n\r\n".encode("ascii")),
            *((n, source.read(n)) for n in names),
        ):
            if name.endswith(".class") and payload[:8] != bytes.fromhex("cafebabe00000034"):
                raise ValueError(f"Unexpected Java class format: {name}")
            info = ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.compress_type = ZIP_DEFLATED
            result.writestr(info, payload)
    return out.getvalue()

def build(args):
    sdk = verified(args.sdk, SDK_SHA256, "Forge 2859 named SDK")
    mappings = verified(args.mappings, MAPPINGS_SHA256, "MCP snapshot to SRG")
    asm = verified(args.asm, ASM_SHA256, "ASM 5.2")
    env = tool_env()
    jdk = args.java_home.resolve(strict=True) / "bin"
    java = jdk / "java"
    result = run([java, "-version"], env=env, capture_output=True, text=True, check=True)
    if 'openjdk version "1.8.0_514"' not in result.stderr or "(Temurin)(build 1.8.0_514-b01)" not in result.stderr:
        raise ValueError("This artifact uses pinned Temurin OpenJDK 8u514-b01")
    out = args.output.absolute()
    if os.path.lexists(out):
        raise FileExistsError(f"Refuse to overwrite {out}")
    sources = sorted((HERE / "src/main/java").rglob("*.java"))
    if len(sources) != 9:
        raise ValueError("Expected exactly nine runtime Java source units")
    with TemporaryDirectory(prefix=".forge1122-legacy-runtime-", dir=out.parent) as tmp:
        stage = Path(tmp)
        classes = stage / "classes"
        classes.mkdir()
        reobf = stage / "reobf.jar"
        run([jdk / "javac", "-J-Xmx130m", "-J-XX:+UseSerialGC", "-encoding", "UTF-8", "-proc:none",
             "-cp", sdk, "-d", classes, *sources], cwd=stage, env=env, check=True)
        run([jdk / "jjs", "-scripting", "-J-Xmx130m", "-cp", asm, HERE / "reobf.js", "--",
             classes, sdk, mappings, reobf], cwd=stage, env=env, check=True)
        payload = pack(reobf)
        digest = sha256(payload).hexdigest()
        if digest != ARTIFACT_SHA256:
            raise ValueError(f"Built runtime differs from the pinned artifact: {digest}")
        no_overwrite(out, payload, stage)
    print(f"{ARTIFACT_SHA256}  {out}")

if __name__ == "__main__":
    parser = ArgumentParser(description=__doc__)
    for key in ("java-home", "sdk", "mappings", "asm", "output"):
        parser.add_argument("--" + key, type=Path, required=True)
    try:
        build(parser.parse_args())
    except (OSError, ValueError, CalledProcessError) as exc:
        parser.exit(1, f"{exc}\n")
