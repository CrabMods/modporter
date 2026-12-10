#!/usr/bin/env python3
"""Build the explicitly selected Forge 1.12.2 legacy ray runtime from source."""
import argparse
import importlib.util
import os
from pathlib import Path
from subprocess import CalledProcessError, run
import sys
from tempfile import TemporaryDirectory

HERE = Path(__file__).resolve().parent
BASE = HERE.parent / "v1.3.0"
spec = importlib.util.spec_from_file_location("forge1122_legacy_v13_build", BASE / "build.py")
v13 = importlib.util.module_from_spec(spec)
sys.dont_write_bytecode = True
spec.loader.exec_module(v13)
VERSION = "1.4.0"
EXPECTED = "eef9de2da647f628f2428193382549dadb7378053a8611cc1b8313ba5ccf0785"

def build(args):
    sdk = v13.verified(args.sdk, v13.SDK_SHA256, "Forge 2859 named SDK")
    mapping = v13.verified(args.mappings, v13.MAPPINGS_SHA256, "MCP named-to-SRG mapping")
    asm = v13.verified(args.asm, v13.ASM_SHA256, "ASM 5.2")
    env = v13.tool_env()
    jdk = args.java_home.resolve(strict=True) / "bin"
    version = run([jdk / "java", "-version"], env=env, capture_output=True, text=True, check=True).stderr
    if 'openjdk version "1.8.0_514"' not in version or "(Temurin)(build 1.8.0_514-b01)" not in version:
        raise ValueError("This artifact uses pinned Temurin OpenJDK 8u514-b01")
    output = args.output.absolute()
    if os.path.lexists(output):
        raise FileExistsError(f"Refuse to overwrite {output}")
    base_sources = tuple(p for p in sorted((BASE / "src/main/java").rglob("*.java")) if p.name != "LegacyRuntimeMod.java")
    new_sources = tuple(sorted((HERE / "src/main/java").rglob("*.java")))
    if len(base_sources) != 8 or {p.name for p in new_sources} != {"LegacyRuntimeMod.java", "LegacyWorldRayTrace.java"}:
        raise ValueError("Unexpected shared runtime source units")
    with TemporaryDirectory(prefix=".forge1122-ray-runtime-", dir=output.parent) as tmp:
        stage = Path(tmp)
        classes = stage / "classes"
        classes.mkdir()
        sdk_names = stage / "compiler-only-inner-names.jar"
        reobf = stage / "reobf.jar"
        run([jdk / "jjs", "-scripting", "-J-Xmx120m", "-cp", asm, HERE / "fix-ray-inner-names.js", "--",
             sdk, sdk_names], cwd=stage, env=env, check=True)
        run([jdk / "javac", "-J-Xmx150m", "-J-XX:+UseSerialGC", "-encoding", "UTF-8", "-proc:none",
             "-cp", os.pathsep.join(map(str,(sdk_names,sdk))), "-d", classes,
             *base_sources, *new_sources], cwd=stage, env=env, check=True)
        run([jdk / "jjs", "-scripting", "-J-Xmx140m", "-cp", asm, BASE / "reobf.js", "--",
             classes, sdk, mapping, reobf], cwd=stage, env=env, check=True)
        v13.ARTIFACT = f"com.modporter:forge1122-legacy-runtime:{VERSION}"
        v13.CLASSES += ("LegacyWorldRayTrace", "LegacyWorldRayTrace$1")
        payload = v13.pack(reobf)
        digest = v13.sha256(payload).hexdigest()
        if digest != EXPECTED:
            raise ValueError(f"Built ray runtime differs from the pinned artifact: {digest}")
        v13.no_overwrite(output,payload,stage)
    print(f"{EXPECTED}  {output}")

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("java-home","sdk","mappings","asm","output"):
        parser.add_argument("--"+key,type=Path,required=True)
    try:
        build(parser.parse_args())
    except (OSError,ValueError,CalledProcessError) as exc:
        parser.exit(1,f"{exc}\n")
