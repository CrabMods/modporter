# Protected TileEntity world field reads

The Forge 1.8.9 to 1.12.2 opt-in profile `forge1122-typed-tile-world-field-v1` verifies the fixed old and target named SDKs through the ordinary route-rule input. It does not change defaults or use a shared runtime.

This rule only changes a read of the protected instance field `TileEntity.worldObj` into a read of `TileEntity.world` (same native mapping `field_145850_b`, descriptor `Lnet/minecraft/world/World;`). Explicit `this`/`super` and implicit reads on the current TileEntity are attributed before and after staging. Derived expressions and virtual calls, including any authored override of `getWorld()`, retain their original dispatch and null behavior: the rewrite does not call the getter. An author field that would shadow the new spelling causes refusal rather than rebinding.

Writes, borrowed/qualified receivers, and a captured enclosing TileEntity receiver are outside this profile. Lifecycle entry points and NBT, packets, and world construction are not migrated by this rule.
