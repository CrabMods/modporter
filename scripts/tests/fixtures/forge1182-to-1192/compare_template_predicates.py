"""Check native no-draw RuleTest subclasses from authenticated javap output."""
import argparse
import pathlib
import re


def method(text, owner, declaration):
    class_match = re.search(r"^public class " + re.escape(owner) + r"\b[^\n]*\{", text, re.M)
    if not class_match:
        raise ValueError(f"Missing class or not extensible: {owner}")
    source = text[class_match.end():].split("\nCompiled from", 1)[0]
    match = re.search(r"(?m)^  " + re.escape(declaration) + r"\n    Code:\n((?:[^\n]+\n)+?)\n", source)
    if not match:
        raise ValueError(f"Missing exact callback: {declaration}")
    return match[1]


def tokens(raw):
    code = []
    for pc, op, rest in re.findall(r"^[ \t]*(\d+):[ \t]+(\w+)[ \t]*([^\n]*)", raw, re.M):
        operand = rest.strip() if op in {"if_acmpne", "goto"} else ""
        code.append((int(pc), op, operand))
    return code


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("legacy", type=pathlib.Path)
    parser.add_argument("target", type=pathlib.Path)
    args = parser.parse_args()
    old, new = args.legacy.read_text(), args.target.read_text()
    base = "net.minecraft.world.level.levelgen.structure.templatesystem."
    cases = [
        ("TagMatchTest", "551d9a2cb756ff2168ac5c15606ae048be5e5ea8ed229a4a9a0540e5e0c6f52b",
         "cov.a:(Laif;)Z", "BlockState.is:(Lnet/minecraft/tags/TagKey;)Z"),
        ("BlockMatchTest", "dfb312914325faf76a80f1194acae7cb83c0fbaef25ba123cbdd5a213b776727",
         "cov.a:(Lcdq;)Z", "BlockState.is:(Lnet/minecraft/world/level/block/Block;)Z"),
        ("BlockStateMatchTest", "9fc443b25bd9f5257a3e27b5d2d529e9604ee29c6938d5c8492031d08e193f04", "", ""),
    ]
    for simple, pin, old_member, new_member in cases:
        qualified = base + simple
        if f"NATIVE_CLASS Minecraft {qualified} {pin}" not in old:
            raise SystemExit(f"unverified source class identity: {simple}")
        old_type = re.search(rf"(?m)^CLASS {re.escape(qualified)} ([A-Za-z0-9_$]+)\.class$", old)
        if not old_type:
            raise SystemExit(f"unverified source mapping: {simple}")
        a = method(old, old_type[1], "public boolean a(cov, java.util.Random);")
        b = method(new, qualified,
                   "public boolean test(net.minecraft.world.level.block.state.BlockState, net.minecraft.util.RandomSource);")
        if old_member not in a or new_member not in b or tokens(a) != tokens(b):
            raise SystemExit(f"native predicate difference: {simple}")
        assert all(op not in {"aload_2", "aload"} for _, op, _ in tokens(a)), simple
    print("NATIVE_TEMPLATE_PREDICATES cases=3 exactOpcodePaths=true entropyLoads=0")


if __name__ == "__main__":
    main()
