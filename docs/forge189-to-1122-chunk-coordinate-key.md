# Native X/Z chunk keys

The explicit profile `forge1122-typed-chunk-coordinate-key-v1` uses the fixed 1.8.9 and named 1.12.2 Forge SDKs through the ordinary route-rule input. It has no shared runtime and does not change defaults.

The old `ChunkCoordIntPair.chunkXZ2Int(int,int)` and target `ChunkPos.asLong(int,int)` are the same primitive long packing operation. They place the unsigned bits of X in the low 32 bits and the unsigned bits of Z in the high 32 bits. Both compilers must bind the exact static native two-int call through an unevaluated type qualifier.

Only the selected native type and method tokens change. Existing argument evaluation, boxing, map lookup and the resulting long key are kept. Evaluated qualifiers, method references, unrelated chunk coordinate object uses, and other overloads are outside this profile. No dimension, saved data format, NBT schema, or registry migration is implied.
