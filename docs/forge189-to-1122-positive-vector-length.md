# Fresh native positive-length test (Forge 1.8.9 → 1.12.2)

The explicit `forge1122-typed-fresh-vector-positive-length-v1` route rule
uses the pinned old Forge 2318/stable 22 and target Forge 2859 named
compiler authorities. Default behavior is unchanged and no runtime is added.

Both compilers must bind a stock constructor with three exact double
expressions, the immediate native `lengthVector()` result, and its direct
`> +0.0` double comparison. The native constructors normalize negative
zero and the native length uses a float square root widened to double.
This rule keeps the native computation and original XYZ evaluation order;
it does not replace it with a higher-precision square root.

Comparing the raw native double lengths revealed distinct NaN payloads.
The positive-length boolean is invariant for those NaNs, hence only that
closed boolean comparison is supported. Returning or storing the length,
accumulation, borrowed/local mutable vectors, constructor references,
normalization and other operations are not covered. No client or world is
started by the ordinary and numeric verification.
