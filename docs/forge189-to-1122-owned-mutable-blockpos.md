# Owned mutable block positions

The opt-in profile `forge1122-typed-owned-mutable-blockpos-v1` expects the pinned 1.8.9 Forge SDK and the pinned 1.12.2 named compiler projection with correct nested type metadata. The ordinary binary-only named server jar has a legacy inner-class short name and is not a substitute for the compiler projection. No default behavior or shared runtime changes.

This profile admits a zero-argument stock `BlockPos.MutableBlockPos` allocated directly into a local in the owning Java block. It keeps only calls to the three numeric getters and a discarded-result `set(int,int,int)`, which becomes `setPos(int,int,int)`. The stock allocator and method signatures must be attributed by both compilers. The setter writes x, y and z in the same order; receiver and argument evaluation are unchanged. Apply edits only one source unit.

The borrowed, captured, aliased and escaping forms are not accepted, nor is passing the receiver or the setter result to a world/block callback. Offsets, other inherited operations, and nominal uses are not migrated. In particular, a zero offset returns the receiver on the old mutable implementation but an immutable copy on the target. A matching setter shape does not authorize a world/callback or rendering migration.
