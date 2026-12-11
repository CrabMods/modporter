# Exact three-double BlockPos constructors

The optional forge1122-fresh-double-blockpos-v1 selector relocates a fresh final
BlockPos local only when all three argument expressions already have Java type
double and the allocation binds to the native (DDD) constructor. The pinned
target compiler must prove the same constructor and the exact closed native
integer coordinate getter uses. No floor call, int cast, offset or reordered
expression is inserted.

The proof does not cover a position passed into World, reflection, a field or
a caller; it cannot settle lighting, collision, world generation, loading or
rendering. Defaults and the existing integer and directional selectors are
unchanged.
