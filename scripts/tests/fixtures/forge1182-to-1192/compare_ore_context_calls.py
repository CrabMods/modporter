"""Compare the signed source and actual target ore RNG getter and predicate path."""
import argparse
import pathlib
import re

PINS = {
    "FeaturePlaceContext": "aef4f0431f624260eec75fc9c1bb0b5161d87a670a051823a1884972de4eae05",
    "OreFeature": "b84521527658837266714204858903363ae74edeccd76f4967f49c359c4729cb",
    "configurations.OreConfiguration$TargetBlockState":
        "0655a5c2b93c9560e3a903dd753e3fcfea1ec116e4aab54a193c95b170f5b4e9",
}


def instructions(text, signature):
    method = re.search(r"(?m)^  " + re.escape(signature) + r"\n    Code:\n((?:[^\n]+\n)+?)\n", text)
    if not method:
        raise ValueError(signature)
    body = method[1]
    found = re.findall(r"^[ \t]*(\d+):[ \t]+(\w+)[ \t]*([^\n]*)", body, re.M)
    offsets = {pc: i for i, (pc, _, _) in enumerate(found)}
    normalized = []
    for _, op, rest in found:
        token = rest.split("//", 1)[0].strip()
        if op.startswith("if") or op == "goto":
            normalized.append((op, offsets[token]))
        elif op in ("invokevirtual", "invokeinterface"):
            normalized.append("invoke")
        elif op in ("aload", "lload", "fload", "iload", "istore"):
            normalized.append((op, token))
        else:
            normalized.append(op)
    return body, normalized


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("legacy", type=pathlib.Path)
    parser.add_argument("target", type=pathlib.Path)
    args = parser.parse_args()
    old, new = args.legacy.read_text(), args.target.read_text()
    path = "net.minecraft.world.level.levelgen.feature."
    if any(f"NATIVE_CLASS Minecraft {path}{name} {pin}" not in old for name, pin in PINS.items()):
        raise SystemExit("old class identity mismatch")
    g0, go0 = instructions(old, "public java.util.Random d();")
    g1, go1 = instructions(new, "public net.minecraft.util.RandomSource random();")
    assert go0 == go1 == ["aload_0", "getfield", "areturn"] and "Field random:" in g1
    o1, ao = instructions(old, "protected static boolean a(java.util.Random, float);")
    n1, an = instructions(new, "protected static boolean shouldSkipAirCheck(net.minecraft.util.RandomSource, float);")
    assert ao == an and o1.count("nextFloat:()F") == n1.count("nextFloat:()F") == 1
    b0, b0ops = instructions(old, "public static boolean a(cov, java.util.function.Function<gj, cov>, java.util.Random, dak, dak$a, gj$a);")
    n0, n0ops = instructions(new,
        "public static boolean canPlaceOre(net.minecraft.world.level.block.state.BlockState, "
        "java.util.function.Function<net.minecraft.core.BlockPos, net.minecraft.world.level.block.state.BlockState>, "
        "net.minecraft.util.RandomSource, net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration, "
        "net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration$TargetBlockState, net.minecraft.core.BlockPos$MutableBlockPos);")
    assert b0ops == n0ops and "dhp.a:(Lcov;Ljava/util/Random;)Z" in b0 and "RuleTest.test:" in n0
    print("ORE_NATIVE_CONTEXT_READBACK directField=true ruleTestPath=true skipAirCheck=true")


if __name__ == "__main__":
    main()
