"""Scope exact old/new native ApplyBonusCount and formula instruction readback."""
import argparse
import pathlib
import re


def method(source, name, declaration):
    match = re.search(r"^(?:public |final )?(?:class|interface) " + re.escape(name) + r"\b[^\n]*\{", source, re.M)
    if not match:
        raise ValueError(name)
    section = source[match.end():].split("\nCompiled from", 1)[0]
    found = re.search(r"(?m)^  " + re.escape(declaration) + r"\n    Code:\n((?:[^\n]+\n)+?)\n", section)
    if not found:
        raise ValueError(declaration)
    return found[1]


def operations(block):
    raw = re.findall(r"^[ \t]*(\d+):[ \t]+(\w+)[ \t]*([^\n]*)", block, re.M)
    indexes = {pc: i for i, (pc, _, _) in enumerate(raw)}
    result = []
    for _, op, rest in raw:
        token = rest.split("//", 1)[0].strip()
        if op in ("invokevirtual", "invokeinterface", "invokestatic"):
            result.append("call")
        elif op.startswith("if") or op == "goto":
            result.append((op, indexes[token]))
        elif op in ("bipush", "sipush", "iload", "istore", "aload", "astore", "iinc"):
            result.append((op, token))
        else:
            result.append(op)
    return result


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("legacy", type=pathlib.Path)
    p.add_argument("target", type=pathlib.Path)
    args = p.parse_args()
    old, new = args.legacy.read_text(), args.target.read_text()
    owner = "net.minecraft.world.level.storage.loot.functions.ApplyBonusCount"
    expected = {
        "ApplyBonusCount": "81a0540204ab8bf3dba1a8f230caedfcbb652ff4ddd63cc5e742f8b85a38e92c",
        "ApplyBonusCount$Formula": "aa09e32037aa017e901144a7713a507e7d58f824397a803fadf1428b13d94c85",
        "ApplyBonusCount$OreDrops": "1ef3d3e0d4b21cc2fe302ad0f9b175eed2f0f4971ddb662a849102e7a182155c",
        "ApplyBonusCount$UniformBonusCount": "7afcd6ca4625a68b73c0dcba7e77bcd4f327be1bd349f401584324cf411fa471",
        "ApplyBonusCount$BinomialWithBonusCount": "9781264e9dd71e1ddcccf0d9935bc044712c9f2e95177a3d4899cd908e6d901d",
    }
    if any(f"NATIVE_CLASS Minecraft {owner.rsplit('.', 1)[0]}.{name} {pin}" not in old
           for name, pin in expected.items()):
        raise SystemExit("legacy evidence missing official class identities")

    left = method(old, "dmb", "public buw a(buw, dlc);")
    right = method(new, owner, "public net.minecraft.world.item.ItemStack run(net.minecraft.world.item.ItemStack, net.minecraft.world.level.storage.loot.LootContext);")
    old_selector = "dmb$b.a:(Ljava/util/Random;II)I"
    new_selector = "ApplyBonusCount$Formula.calculateNewCount:(Lnet/minecraft/util/RandomSource;II)I"
    if operations(left) != operations(right) or left.count(old_selector) != 1 or right.count(new_selector) != 1:
        raise SystemExit("native run call or control-flow changed")
    if any(pc not in left or pc not in right for pc in ("23: istore        4", "39: invokeinterface")):
        raise SystemExit("native local/redirect offsets changed")

    case_map = ("OreDrops", "UniformBonusCount", "BinomialWithBonusCount")
    for name, obf, draw in zip(case_map, ("dmb$d", "dmb$f", "dmb$a"), ("nextInt:(I)I", "nextInt:(I)I", "nextFloat:()F")):
        a = method(old, obf, "public int a(java.util.Random, int, int);")
        b = method(new, f"{owner}${name}", "public int calculateNewCount(net.minecraft.util.RandomSource, int, int);")
        if operations(a) != operations(b) or a.count(draw) != 1 or b.count(draw) != 1:
            raise SystemExit(f"formula {name} draw or instruction flow changed")
    print("NATIVE_LOOT_FORMULA_READBACK redirects=1 enchantmentStoreSlot=4 sameFormulaAlgorithms=3")


if __name__ == "__main__":
    main()
