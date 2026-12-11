# Immutable single-pass BlockPos boxes

The opt-in profile `forge1122-typed-single-pass-block-box-v1` pins the existing named 1.8.9 and 1.12.2 Forge SDKs. The standard route-rule input lists the profile and the two SDK paths. The rule cannot be used with a shared runtime and has no effect on the default route.

The legacy native `BlockPos.getAllInBox(BlockPos, BlockPos)` must be consumed directly by one enhanced-for statement. Both bounds are freshly constructed native integer positions, not calls on borrowed positions or dynamic aliases. The cursor may only be read via the native primitive coordinate getters; it cannot escape or be captured. Both compilers attribute the bounds, iterator and scalar reads, and Apply edits only one Java unit.

This scope preserves inclusive coordinate normalization, x/y/z stepping order, fresh independent cursor values within one traversal and Java evaluation order. It does not rewrite mutable positions, repeated iteration of one iterable, borrowed endpoints, external callbacks, or an entire world-generation routine. The old iterable may share its first position across different iterations; the target gives each iterator a different first object.
