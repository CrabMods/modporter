# Forge 1.8.9 → 1.12.2: retain old public block-mask callbacks

Opt in to `forge1122-typed-stock-block-mask-bridge-v1` with a three-line
`--route-rule-inputs` manifest (profile, exact old SDK absolute path, exact
independent staged target compiler authority absolute path). See the
[compiler authority reconstruction](forge189-to-1122-typed-mouse-hit-block-snapshot.md).
The default route is unchanged and neither SDK is a runtime dependency.

The scope is a public, non-final, parameterless `isOpaqueCube()` or
`isFullCube()` boolean literal override on a direct stock Block or
BlockRotatedPillar subclass. The legacy declaration and body are retained.
The source-only annotation `java.lang.Override` is removed from the no-arg
method and a public stock override with the target native `IBlockState`
argument is added. It invokes the retained virtual legacy method exactly once;
it does not replace the original value or prevent an independent Java subclass
from overriding the original no-arg method. Compiler attribution proves the
original and staged stock slots and exact delegation. The existing bounded
Java source cohort and single-file preimage protections still apply.

This profile does not claim equivalence for arbitrary Java reflection over
method inventories, method handle lookup, author overloads, known mask callers
or method references, open subclass declarations in the input cohort, dynamic
legacy bodies, or mixed callback annotations; it holds those source cases.
The added target callback is necessarily visible alongside the old one. This is
not a block save-format, geometry, rendering, or whole-project acceptance gate.
