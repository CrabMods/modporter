# Atomic vanilla Items, Blocks and Entity world field union

This optional Forge 1.8.9 to 1.12.2 profile, `forge1122-typed-items-blocks-entity-world-field-union-v1`, uses the existing three-line route-rule input (selector, stock old SDK path, stock named target SDK path). It does not accept an alternate shared runtime. No default pass changes.

The profile attributes all selected fields on both pinned SDKs, including unchanged declaration descriptors, and only allows Apply when the edits fit in one Java source unit. The existing Items, Blocks, and Entity world schemas are reused. The additional Blocks row is `wool` → `WOOL`, `field_150325_L`, descriptor `Lnet/minecraft/block/Block;`. Both native initializers load the registry entry named `wool`; the input must not treat an evaluated qualifier as a type name.

This proves field binding and preserves the enclosing comparison, argument expression and control flow. It is not a proof of arbitrary item registry substitutions, block metadata, armor gameplay, or mod initialization. Other owner/profile selectors remain unchanged.
