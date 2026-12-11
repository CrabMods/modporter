# Fresh double positions for native combined-light reads (Forge 1.8.9 → 1.12.2)

Opt in with `forge1122-typed-stock-combined-light-position-v1` in the
[exact compiler receipt](forge189-to-1122-typed-blocks.md).
No runtime JAR is required, and the default pipeline is unchanged.

Both compilers must bind the real stock `World.getCombinedLight(BlockPos,int)`
with a fresh inline stock `BlockPos(double,double,double)` and an exact
`int` light minimum. The rule relocates only that coordinate type/import.
Receiver evaluation, coordinates, minimum light and the native virtual light
call stay where the author placed them. Other overloads and open uses of the
position are outside the profile. Apply writes at most one guarded Java file.

The differential test exercises the two actual World implementations of the
combined-light method with controlled light callbacks. It compares double
flooring (including negative fractions and exceptional values), argument
evaluation order, one SKY read then one BLOCK read on the same position,
and the packed integer. This is not a general world-lighting equivalence,
client display, GPU, or rendering claim.
