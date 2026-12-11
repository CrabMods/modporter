# Native packed block-position reads (Forge 1.8.9 → 1.12.2)

Select `forge1122-typed-packed-block-position-v1` explicitly with
`--route-rule-inputs` and the pinned Forge 2318/stable 22 and Forge 2859
named compiler authorities. The default route is unchanged and no runtime
library is needed.

The exact static `BlockPos.fromLong(long)` may move namespaces only when
immediately consumed by its native `getX`, `getY`, `getZ` or `toLong`
primitive method. Original input evaluation and all native pack/unpack calls
remain in place. A spelling match does not establish a decoder from a
method name: both compilers bind the stock owners, qualifier, exact input
type and consumer role. As such, inline positions cannot escape to a caller,
a generic object, a field, a method reference or an arbitrary consumer.

Ordinary Analyze/Port, original and emitted Java 8 compilation, and
native decoded and re-encoded values were checked with two independent
imports/spellings. The tests covered empty compound reads, signed axis
edges and deterministic long values. The new rule is not a schema, packet,
world or author-declaration migration; in particular it does not rewrite
the exposed return type of a position-producing method.
