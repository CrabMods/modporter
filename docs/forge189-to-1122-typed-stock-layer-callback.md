# Forge 1.8.9 → 1.12.2: fixed vanilla render-layer callback

This is an explicit source-only profile, not a whole render migration. It
preserves a public, parameterless override of the stock `Block.getBlockLayer()`
with a single return of a qualified vanilla enum constant on a direct vanilla
`Block` or `BlockRotatedPillar` subclass. The declaration name, annotations,
modifiers, constant identity, body and virtual dispatch remain intact; the old
`net.minecraft.util.EnumWorldBlockLayer` type becomes
`net.minecraft.util.BlockRenderLayer`. The four enum constants retain their
names, ordinal positions and stock display strings. In both SDKs, vanilla
`canRenderInLayer` delegates to the virtual callback and compares its result by
reference; the target adds an unused state argument to this stock implementation.

Select `forge1122-typed-stock-layer-callback-v1` with a three-line
`--route-rule-inputs` manifest (profile, absolute exact old SDK path, absolute
exact staged target compiler authority path). See
[the compiler-only authority reconstruction](forge189-to-1122-typed-mouse-hit-block-snapshot.md);
this profile uses precisely those same two byte identities. The target authority
is not a globally canonical ForgeGradle classpath or a runtime dependency.

The old and staged target source must bind the public override via javac
`Elements.overrides` to the exact stock slot, and bind the same vanilla enum
constant at the corresponding source position. No explicit use of the old enum
outside the fixed callback, call/reference to the callback from the analyzed
cohort, or competing `canRenderInLayer` is authorized. The existing opt-in scoped
Java source and preimage rules apply; at most one source file changes. This does
not certify external consumers, dynamic callbacks, other block-state or geometry
behavior, or rendering on a running client. The default route is unchanged.
