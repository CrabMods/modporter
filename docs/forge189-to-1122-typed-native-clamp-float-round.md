# Int clamp with float rounding in one unit

The explicit forge1122-typed-native-math-int-clamp-float-round-v1 profile uses the
same old and target named SDK pins as the int-clamp/float-ceil profile. It adds
the already verified float floor overload in the same compiler-bound source
transaction. It accepts exact primitive argument and result descriptors only,
retaining the caller's evaluation order, short circuit, casts and arithmetic.
The default, prior profiles, double rounding, static imports and a multi-unit
write are unaffected. This is a source operation, not a GUI acceptance test.
