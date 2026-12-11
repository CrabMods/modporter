# Forge 1.8.9 → 1.12.2: explicit material in a stock superclass constructor

Opt in to `forge1122-typed-stock-super-material-v1` with a three-line
`--route-rule-inputs` manifest: profile, exact old SDK path, and exact
independent staged target compiler authority path. See the
[authority reconstruction](forge189-to-1122-typed-mouse-hit-block-snapshot.md).
Default routing is unchanged; neither pin is injected as a runtime dependency.

This rule changes the field suffix only when a stock public static final
`Material.wood`, `Material.rock`, or `Material.iron` is the single directly
qualified argument of the original explicit, first-statement super invocation
on the native parent `Block` or `BlockRotatedPillar`. Staged javac attribution
must prove that exact constructor and corresponding native material again.
The callback body, constructor selection, evaluation order and superclass
remain unchanged. The two stock one-material constructors forward the same
material and its native map color to the corresponding two-argument constructor.
The three stock materials keep the observed class, eight behavior flags,
map-color index/RGB and normal mobility.

This profile does not uppercase other identifiers or migrate arbitrary Material
consumers. It refuses custom superclass constructors, value qualification,
static aliases, additional arguments, and detached or escaping uses. It proves
this parameter and call boundary, not general block lifecycle,
registration, full author-project migration, or actual rendering.
