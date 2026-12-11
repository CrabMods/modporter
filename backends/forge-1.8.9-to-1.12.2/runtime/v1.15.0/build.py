#!/usr/bin/env python3
"""Build the opt-in Forge 1.12.2 legacy shared runtime with the legacy ItemStack item/tag comparison capability."""
import argparse
import importlib.util
import os
from pathlib import Path
from subprocess import CalledProcessError, run
import sys
from tempfile import TemporaryDirectory

HERE = Path(__file__).resolve().parent
BASE = HERE.parent / "v1.3.0"
PREVIOUS = HERE.parent / "v1.4.0"
NBT = HERE.parent / "v1.5.0"
HURT = HERE.parent / "v1.6.0"
WORLD = HERE.parent / "v1.7.0"
ENTITY = HERE.parent / "v1.8.0"
PLAYER = HERE.parent / "v1.9.0"
CLONE = HERE.parent / "v1.10.0"
ATTACK = HERE.parent / "v1.11.0"
DROPS = HERE.parent / "v1.12.0"
ENCHANT = HERE.parent / "v1.13.0"
TAGS = HERE.parent / "v1.14.0"
spec = importlib.util.spec_from_file_location("forge1122_legacy_v13_build", BASE / "build.py")
v13 = importlib.util.module_from_spec(spec)
sys.dont_write_bytecode = True
spec.loader.exec_module(v13)
VERSION = "1.15.0"
EXPECTED = "a4baef375c3f2cb1e15df41a9e000fd87cde5526b188d23c0d8a1f32e631a40e"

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
    common_sources = tuple(p for p in sorted((BASE / "src/main/java").rglob("*.java"))
                           if p.name != "LegacyRuntimeMod.java")
    ray = tuple(p for p in sorted((PREVIOUS / "src/main/java").rglob("*.java"))
                if p.name != "LegacyRuntimeMod.java")
    nbt = tuple(p for p in sorted((NBT / "src/main/java").rglob("*.java")) if p.name != "LegacyRuntimeMod.java")
    hurt = tuple(p for p in sorted((HURT / "src/main/java").rglob("*.java")) if p.name != "LegacyRuntimeMod.java")
    world = tuple(p for p in sorted((WORLD / "src/main/java").rglob("*.java")) if p.name != "LegacyRuntimeMod.java")
    entity = tuple(p for p in sorted((ENTITY / "src/main/java").rglob("*.java")) if p.name != "LegacyRuntimeMod.java")
    player = tuple(p for p in sorted((PLAYER / "src/main/java").rglob("*.java")) if p.name != "LegacyRuntimeMod.java")
    clone = tuple(p for p in sorted((CLONE / "src/main/java").rglob("*.java")) if p.name != "LegacyRuntimeMod.java")
    attack = tuple(p for p in sorted((ATTACK / "src/main/java").rglob("*.java")) if p.name != "LegacyRuntimeMod.java")
    drops = tuple(p for p in sorted((DROPS / "src/main/java").rglob("*.java")) if p.name != "LegacyRuntimeMod.java")
    enchant = tuple(p for p in sorted((ENCHANT / "src/main/java").rglob("*.java")) if p.name != "LegacyRuntimeMod.java")
    tags = tuple(p for p in sorted((TAGS / "src/main/java").rglob("*.java")) if p.name != "LegacyRuntimeMod.java")
    new = tuple(sorted((HERE / "src/main/java").rglob("*.java")))
    if [p.name for p in tags] != ["LegacyStackTagEquality.java"] or [p.name for p in enchant] != ["LegacyEnchantmentLevel.java"] or [p.name for p in drops] != ["LegacyLivingDropsSlot.java"] or [p.name for p in attack] != ["LegacyLivingAttackSlots.java"] or [p.name for p in clone] != ["LegacyPlayerCloneSlot.java"] or [p.name for p in player] != ["LegacyPlayerEventSlot.java"] or [p.name for p in entity] != ["LegacyEntityEventSlots.java"] or [p.name for p in world] != ["LegacyWorldEventSlot.java"] or [p.name for p in hurt] != ["LegacyHurtAmount.java"] or len(common_sources) != 8 or [p.name for p in ray] != ["LegacyWorldRayTrace.java"] or [p.name for p in nbt] != ["LegacyNbtPredicate.java"] or {p.name for p in new} != {
        "LegacyRuntimeMod.java", "LegacyStackItemTagComparison.java"
    }:
        raise ValueError("Unexpected shared runtime source units")
    with TemporaryDirectory(prefix=".forge1122-stack-item-tag-comparison-", dir=output.parent) as tmp:
        stage = Path(tmp)
        classes = stage / "classes"
        classes.mkdir()
        sdk_names = stage / "compiler-only-inner-names.jar"
        reobf = stage / "reobf.jar"
        run([jdk / "jjs", "-scripting", "-J-Xmx120m", "-cp", asm, PREVIOUS / "fix-ray-inner-names.js", "--",
             sdk, sdk_names], cwd=stage, env=env, check=True)
        run([jdk / "javac", "-J-Xmx150m", "-J-XX:+UseSerialGC", "-encoding", "UTF-8", "-proc:none",
             "-cp", os.pathsep.join(map(str,(sdk_names,sdk))), "-d", classes,
             *common_sources, *ray, *nbt, *hurt, *world, *entity, *player, *clone, *attack, *drops, *enchant, *tags, *new], cwd=stage, env=env, check=True)
        run([jdk / "jjs", "-scripting", "-J-Xmx140m", "-cp", asm, BASE / "reobf.js", "--",
             classes, sdk, mapping, reobf], cwd=stage, env=env, check=True)
        v13.ARTIFACT = f"com.modporter:forge1122-legacy-runtime:{VERSION}"
        v13.CLASSES += ("LegacyWorldRayTrace", "LegacyWorldRayTrace$1", "LegacyNbtPredicate", "LegacyHurtAmount", "LegacyWorldEventSlot", "LegacyEntityEventSlots", "LegacyPlayerEventSlot", "LegacyPlayerCloneSlot", "LegacyLivingAttackSlots", "LegacyLivingDropsSlot", "LegacyEnchantmentLevel", "LegacyStackTagEquality", "LegacyStackItemTagComparison")
        payload = v13.pack(reobf)
        digest = v13.sha256(payload).hexdigest()
        if digest != EXPECTED:
            raise ValueError(f"Built stack item/tag comparison runtime differs from the pinned artifact: {digest}")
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
