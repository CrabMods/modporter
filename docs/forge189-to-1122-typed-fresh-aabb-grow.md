# Forge 1.8.9 → 1.12.2: fresh symmetric bounding boxes

The explicit `forge1122-typed-fresh-aabb-grow-v1` selector applies when a
native six-double `new AxisAlignedBB(...)` is immediately expanded and the
result is consumed only as one of its original six native final double
bounds. The port moves the box's type to `net.minecraft.util.math` and changes
the three-argument call from `expand` to `grow`. The target's three-argument
`expand` moves the directed end of each axis, not both ends.

Pass the normal three-line `--route-rule-inputs` file containing the selector,
physical old compiler SDK path, and physical target compiler SDK path. The
same pinned compiler authorities are described in
[the stock mouse hit snapshot](forge189-to-1122-typed-mouse-hit-block-snapshot.md).
There is no runtime dependency, default behavior change, or environment-specific
source rule. Both exact declaring owners, primitive descriptors, constructor
and final bound fields are verified by compiler attribution. This selection
refuses open receivers, escaping results, anonymous boxes, method references,
noncanonical type spelling, other constructors, and any imported AABB type use
that would be moved outside the proved union. No arguments are reordered or
converted by the source rewrite.

The old six-double constructor and the new six-double constructor both
normalize corners. The old two-BlockPos constructor preserves the input
corner order, while the target two-BlockPos constructor normalizes immediately.
These constructors are observably different before symmetric growth, including
at integer-wrap boundaries; do not infer equivalence from ordered test input
or from a zero offset on the reversed axis. Player/entity-produced and author
subclass boxes can also override expansion. No world collision query, rendering
callback, or public AABB signature is in this profile.

Using the exact stock named SDK classfiles on Java 8, 12,000 fresh six-double
cases matched on all six raw result `double` bit patterns and evaluation count
(SHA-256 `ce1337c650f21a87ce2794ad1a45c874c5e289b9b9c31f42ecea241d60921467`).
The independent two-BlockPos negative covered reversed plain corners and
`pos.add(1,1,1)` at an integer boundary. In the latter case, the identical
expansion after the naïve target constructor changed the lower X bound from
`-2147483645` to `-2147483651`. The profile keeps this case unmodified.
