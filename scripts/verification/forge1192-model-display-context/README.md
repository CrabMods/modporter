# Reviewed stock item model display context backport

Select `PUBLISHER_1201_TO_FORGE_435_MODEL_DISPLAY_CONTEXT` explicitly on
Forge 1.20.1 → 1.19.2. This pure datagen source rule rewrites official
`ItemDisplayContext` enum constants to the legacy
`ItemTransforms.TransformType` constants only in the direct native Forge
model transform chain rooted at a fresh `new ItemModelBuilder`. The
compiler proves the two enum owners and native constructor, transform
and vector methods on the exact original and independently staged Java
graphs. Literal numeric arguments, signed zeros, insertion order,
repeated contexts, and all author-written vectors are unchanged.

The nine stock roles include both hands in both normal perspectives,
ground, GUI, fixed, head and none. The rule does not reach arbitrary
enum values, aliases, open provider/factory subclass dispatch, graphics
API signatures, game rendering, or JOML matrices. Author item model
providers motivate the role; this does not prove whole original author
provider migration and does not claim pixels.

## Compiler and normal CLI replay

Run `verify-model-context.py <java17> <normal-cli-classpath> <modern-tsv>
<target-tsv> <new-output-root> [cases...]`. The target first entry is
Forge 43.5.0 official-named
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.
The original builder owner is genuine 47.3.0 universal
`a3c07e6b33fe8a4b42fdb4841a37e3ffda62797366c7050c481d799d6d35831c`.
As original first role entry, extract a single original
`net/minecraft/world/item/ItemDisplayContext.class` from genuine patched
Forge47.3.0 server `729f188c185e1915b4f70c80676ebdd9b4f24c5de6acc2dede21dd0136cbc287`.
Pack with a 1980-01-01 timestamp, normal ZIP_DEFLATED; SHA-256
`de46af74ad2bf872511be9c95ab921e100e8017cdb2b872581a65f9ab40dba2b`.
Rename with ForgeAutoRenamingTool 0.1.22-all, one thread, exact
SRG-to-official mapping
`9fde234239f3935d123001562044e0f1af40b9c4812d911b451cf95a96bbca06`
and original official library dependencies. Expected named enum owner
`827a00fef98c8a2af8473d3bc7f876713986d73a8c292343232a4ea375f34e22`.
The remainder is the existing original named dependency header projection
`265e1c36a3dc75a7cac9afba568c07ae5417ce95607e0d7503476425c9434646`,
original Forge universal and installed runtime compile dependencies.
Do not also add the original patched or SRG server, which would duplicate
the proven enum owner. No publisher class is shipped.

Ordinary results include two successful Port fixtures, six before-copy
refusals and default/configured read-only Analyze. Exact emitted Java
also compiles with `-Xlint:all -Werror` and a pure target JVM produces the
expected JSON display data. The author-provided ResourceLocation
constructor deprecation is unrelated; fixture annotation acknowledges it
without changing the source operation.

## Native model JSON comparison

For a separate pure JVM comparison, fill `ModelContextTrace.java.in`
with `@CONTEXT_IMPORT@` / `@CONTEXT@` equal to
`net.minecraft.world.item.ItemDisplayContext` / `ItemDisplayContext` on
genuine Forge47.3 patched plus vanilla SRG + original Forge universal
and installed runtime libraries. On the target official-named SDK,
use `net.minecraft.client.renderer.block.model.ItemTransforms.TransformType` /
`TransformType`. Compile each as `ModelContextTrace.java`; the target's own
ResourceLocation warning may be acknowledged with `@SuppressWarnings("removal")`
before the witness class. Both actual native builder runs match all 321
complete ordered JSON lines byte-for-byte, including duplicate selection
and signed inputs, SHA-256
`b7c366ebba0fc5daccecae51685acf80bb16f5a4db389c3eca83fc075d8b5c69`.
This uses neither a game process nor a substitute model builder.
