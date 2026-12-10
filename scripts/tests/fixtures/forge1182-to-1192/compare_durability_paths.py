"""Compare pinned native damage control flow and diagnose the changed tag lookup dispatch."""

import argparse
import pathlib
import re

PINS = {
    "net.minecraft.world.item.ItemStack":
        "7f56dc2e9d771dcedab798c8580c7fe917584e7e02a16ce04ceacc0588be0c14",
    "net.minecraft.world.item.enchantment.DigDurabilityEnchantment":
        "0733a24ad1b8ed8c86dbd5e604ee962afac9a437d9ce01b95a8b3d90202728a3",
    "net.minecraft.world.item.enchantment.EnchantmentHelper":
        "2a4a79fc21a42bf6429811c2e9aa8527110909d9b9b5faab96eefece44e27b49",
}


def body(text, declaration):
    capture = re.search(r"(?m)^  " + re.escape(declaration) + r"\n    Code:\n((?:[^\n]+\n)+?)\n", text)
    if not capture:
        raise ValueError(declaration)
    return capture[1]


def operations(text):
    raw = re.findall(r"^[ \t]*(\d+):[ \t]+(\w+)[ \t]*([^\n]*)", text, re.M)
    idx = {pc: i for i, (pc, _, _) in enumerate(raw)}
    normalized = []
    for _, op, rest in raw:
        value = rest.split("//", 1)[0].strip()
        if op.startswith("if") or op == "goto":
            normalized.append((op, idx[value]))
        elif op in ("invokevirtual", "invokeinterface"):
            normalized.append("dispatch")
        elif op in ("aload", "iload", "istore", "astore", "iinc"):
            normalized.append((op, value))
        else:
            normalized.append(op)
    return normalized


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("legacy", type=pathlib.Path)
    parser.add_argument("target", type=pathlib.Path)
    args = parser.parse_args()
    old, new = args.legacy.read_text(), args.target.read_text()
    if any(f"NATIVE_CLASS Minecraft {owner} {pin}" not in old for owner, pin in PINS.items()):
        raise SystemExit("old artifact identities are missing")
    old_damage = body(old, "public boolean a(int, java.util.Random, adx);")
    new_damage = body(new, "public boolean hurt(int, net.minecraft.util.RandomSource, net.minecraft.server.level.ServerPlayer);")
    old_unbreaking = body(old, "public static boolean a(buw, int, java.util.Random);")
    new_unbreaking = body(new, "public static boolean shouldIgnoreDurabilityDrop(net.minecraft.world.item.ItemStack, int, net.minecraft.util.RandomSource);")
    descriptor = "(net.minecraft.world.item.enchantment.Enchantment, net.minecraft.world.item.ItemStack);"
    old_tag = body(old, "public static int a(byq, buw);")
    new_tag = body(new, f"public static int getTagEnchantmentLevel{descriptor}")
    new_lookup = body(new, f"public static int getItemEnchantmentLevel{descriptor}")
    assert operations(old_damage) == operations(new_damage), "damage control flow changed"
    assert operations(old_unbreaking) == operations(new_unbreaking), "Unbreaking control flow changed"
    assert all("float 0.6f" in code and code.count("nextFloat:()F") == code.count("nextInt:(I)I") == 1
               for code in (old_unbreaking, new_unbreaking)), "draw members changed"
    assert operations(old_tag) == operations(new_tag), "stored tag scan changed"
    assert operations(old_tag) != operations(new_lookup) and "ItemStack.getEnchantmentLevel:" in new_lookup
    assert "EnchantmentHelper.getItemEnchantmentLevel:" in new_damage
    print("LEGACY_DURABILITY_READBACK drawPath=2 storedTagScanMatch=true targetGenericDispatchDiffers=true")


if __name__ == "__main__":
    main()
