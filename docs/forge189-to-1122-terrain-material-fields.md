# Type-checked terrain material constants

The optional `forge1122-typed-terrain-material-fields-v1` profile uses the existing three-line route-rule input: selector, pinned 1.8.9 Forge Java SDK, pinned named 1.12.2 Forge Java SDK. It cannot be combined with a shared runtime. The default path is not changed.

The four supported public static-final native fields are `leaves` → `LEAVES`, `wood` → `WOOD`, `gourd` → `GOURD` and `ice` → `ICE`. The field owner and descriptor stay `net.minecraft.block.material.Material`. Stock class initialization uses the same corresponding constructor and material settings for each selected constant. Both pinned compilers must attribute the selected source and staged postimage to the same native roles in one edited Java unit.

The rule changes only the field token. It preserves short-circuiting, the number and order of receiver reads, comparisons, input evaluation, and unrelated members. An evaluated expression such as `readMaterial().leaves` is not a native type qualifier; this profile refuses it. It does not migrate `Block#getMaterial()`, decide how a block's material is obtained, or validate gameplay as a whole.
