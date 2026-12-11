# Owned structure-box centre

The opt-in profile `forge1122-typed-owned-structure-centre-v1` uses the existing fixed old and named target SDKs through the ordinary route-rule input. It does not alter any default pass or package a shared runtime.

The old stock `StructureBoundingBox#getCenter()` returns a newly constructed BlockPos observed as a Vec3i. On the target the exact recipe is preserved as `min + (max - min + 1) / 2` for each axis, using int on every intermediate and retaining the original evaluation order and overflow. Both compilers attribute the native constructors and roles; the target additionally verifies all nine native field reads and the exact generated arithmetic.

Only a fresh six-int stock box local is eligible. The box cannot be mutated, aliased, handed to callbacks, captured or returned, and its local centre can only be read via the native primitive coordinate getters. Borrowed or subclassed boxes may override the old virtual method and are not rewritten. This does not migrate world generation or arbitrary bounding-box behavior.
