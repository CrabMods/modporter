# Legacy enchantment level reads (Forge 1.8.9 → 1.12.2)

The explicit selector `forge1122-typed-shared-legacy-enchantment-level-v1`
requires the exact [1.13.0 shared runtime](../backends/forge-1.8.9-to-1.12.2/runtime/v1.13.0/README.md)
and its approved evidence receipt. Default migrations and previous runtime
coordinates are unchanged.

Only the native old `EnchantmentHelper.getEnchantmentLevel(int, ItemStack)` in
an authored instance method with an exact stock `Enchantment.<field>.effectId`
is admitted. The matched fields are power, punch, flame, infinity and sharpness.
The stack expression stays intact and is evaluated once. The original
first-match, signed level, duplicate order and null handling are retained;
unrecognized or dynamic IDs, alternate owners, constructors, initializers,
static method scope and incompatible wider source shapes are held. The guard
does not migrate the code that obtains an item stack or any inventory behavior.

The underlying old comparison uses a numeric short tag, not an enchantment
object. The target native lookup rejects null and treats nonpositive counts as
empty; this bridge deliberately does neither. Both runtime hosts explicitly
declare the same pinned version, and the standard Forge loader can share one
runtime. Prior versions are intentionally not accepted for these hosts.
