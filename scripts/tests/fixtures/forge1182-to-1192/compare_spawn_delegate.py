"""Compare exact old/new javap control-flow and argument liveness; not a game test."""

import argparse
import pathlib
import re

OLD_CLASS = "NATIVE_CLASS Minecraft net.minecraft.world.entity.Mob 80b2fce0811d051d3b0a54cb3c715fecb3f0621c75bb5b26b1ff5f3db8528b13"
OLD = r"  public static boolean a\(axo<\? extends aya>, caw, ayc, gj, java\.util\.Random\);"
NEW = r"  public static boolean checkMobSpawnRules\([^\n]*, net\.minecraft\.util\.RandomSource\);"
EXPECTED = [
    (0, "aload_3"), (1, "invokevirtual"), (4, "astore 5"),
    (6, "aload_2"), (7, "getstatic"), (10, "if_acmpeq 31"), (13, "aload_1"),
    (14, "aload 5"), (16, "invokeinterface"), (21, "aload_1"), (22, "aload 5"),
    (24, "aload_0"), (25, "invokevirtual"), (28, "ifeq 35"), (31, "iconst_1"),
    (32, "goto 36"), (35, "iconst_0"), (36, "ireturn"),
]
MEMBERS = [
    ("gj.c:()Lgj;", "BlockPos.below:()Lnet/minecraft/core/BlockPos;"),
    ("ayc.c:Layc;", "MobSpawnType.SPAWNER:Lnet/minecraft/world/entity/MobSpawnType;"),
    ("caw.a_:(Lgj;)Lcov;", "LevelAccessor.getBlockState:(Lnet/minecraft/core/BlockPos;)"),
    ("cov.a:(Lcab;Lgj;Laxo;)Z", "BlockState.isValidSpawn:"),
]


def instructions(text, header):
    found = re.search(header + r"\n    Code:\n((?:[^\n]+\n)+?)\n", text)
    if not found:
        raise ValueError(f"native method not found: {header}")
    body = found[1]
    result = []
    for pc, op, tail in re.findall(r"^[ \t]*(\d+):[ \t]+(\w+)[ \t]*([^\n]*)", body, re.M):
        suffix = tail.strip() if op in {"aload", "astore", "ifeq", "if_acmpeq", "goto"} else ""
        result.append((int(pc), op + (" " + suffix if suffix else "")))
    return body, result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("legacy", type=pathlib.Path)
    parser.add_argument("target", type=pathlib.Path)
    args = parser.parse_args()
    left, right = args.legacy.read_text(), args.target.read_text()
    if OLD_CLASS not in left:
        raise SystemExit("legacy evidence does not identify the pinned native Mob class")
    a, old = instructions(left, OLD)
    b, new = instructions(right, NEW)
    if old != EXPECTED or new != EXPECTED:
        raise SystemExit(f"control-flow/argument mismatch:\nold={old}\nnew={new}")
    if not all(old_name in a and new_name in b for old_name, new_name in MEMBERS):
        raise SystemExit("spawn member mismatch")
    print("NATIVE_MOB_SPAWN_DELEGATE instructions=18 abi=last-argument-changed last-argument-read=false")


if __name__ == "__main__":
    main()
