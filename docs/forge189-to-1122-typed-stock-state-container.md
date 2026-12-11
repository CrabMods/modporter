# Forge 1.8.9 → 1.12.2: fixed vanilla block state container

Opt in to `forge1122-typed-stock-state-container-v1` with a three-line
`--route-rule-inputs` manifest: profile, exact old named SDK pathname, and
exact independent staged target compiler authority pathname. See the
[authority reconstruction](forge189-to-1122-typed-mouse-hit-block-snapshot.md).
The default route is unchanged. The staged authority is not a runtime
dependency or a claim of globally canonical ForgeGradle output.

This source-only profile handles one closed Java source edit that changes the
nominal type of the protected native `Block.createBlockState()` override and
its returned fresh constructor. It requires a final direct stock Block
subclass, original receiver `this`, and one or two bare, private static final
properties from exact stock factories on the same class. The supported value
sets are native Bool and literal Integer `0..2`. Each name must be a distinct
literal matching the target's native `^[a-z0-9_]+$` validation. For two
properties, require one of each proven stock type. Their argument evaluation
order, default state enumeration, and state transition semantics are preserved.

The target container uses a sorted map keyed by property name; the historical
implementation sorted a list. Two separately typed properties with the same
name can produce six old states and only three new states. Dynamic providers,
duplicate/invalid names, public or custom enum properties, inherited fields,
open receiver hierarchies, and other uses or consumers of the container are not
authorized by this profile. The SDK proofs bind both the old and staged target
override, property factory and constructor ABI. This is not a block registry,
save-format, rendering, or whole authored mod acceptance gate.
