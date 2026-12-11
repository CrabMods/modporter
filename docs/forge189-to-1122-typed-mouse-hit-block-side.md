# Opt-in side field on a closed mouse-over block snapshot

Select `forge1122-typed-mouse-hit-block-side-snapshot-v1` and the exact Forge 2318 /
staged Forge 2859 named authorities in the existing three-line route input manifest.
Both compilers must bind the stock `Minecraft.objectMouseOver` field, the short-circuit
`snapshot != null && snapshot.typeOfHit == BLOCK` and the first true-branch statement
reading the exact public mutable `EnumFacing sideHit` field on that same local.
The native enum result does not change type or identity. The original guard and side read
do not move and the ray is not recomputed.

Returning the read directly or assigning the result to an exact EnumFacing local is
supported. Extra reads, writes, aliasing the snapshot, an intervening operation before
the read, and changes of nominal result type are held. The original BLOCK-only and
entity-only selectors are unchanged. This does not migrate a World query, player
interaction event, placement, arbitrary ray computation or GUI rendering.
