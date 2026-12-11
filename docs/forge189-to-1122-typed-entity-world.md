# Forge 1.8.9 to 1.12.2: typed Entity world field

Select `forge1122-typed-entity-world-field-v1` as the first line of the explicit three-line named SDK input. Use the [same pinned compiler archives](forge189-to-1122-typed-blocks.md). The selector substitutes the compiler-bound rule for the older lexical Entity world-field rule in this invocation; without the selector the existing route is unchanged.

The Forge 2318 declaration `Entity.worldObj` and Forge 2859 declaration `Entity.world` are the same public mutable slot under SRG `field_70170_p`, with JVM descriptor `Lnet/minecraft/world/World;`. Across both SDKs the constructor and `setWorld(World)` store the incoming reference directly. This pass changes only a typed instance field token. Direct read, write, receiver evaluation, null behavior and field lookup are not replaced with method calls, casting, object copying or a new lifetime contract.

Both old and staged target compiler graphs must resolve the same stock declaring owner and field type, and the physical Java-only source cohort is bounded and may have at most one edited unit. Other author-defined fields are untouched; a target field shadow or a bare inherited legacy reference refuses the entire source unit. No dimension scheduling, entity lifecycle, world allocation or NBT conversion is included. No runtime or app artifact is emitted.
