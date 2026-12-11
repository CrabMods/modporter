# Joint integer clamp and float ceil profile

The optional `forge1122-typed-native-math-int-clamp-float-ceil-v1` selector uses the
existing three-line compiler manifest for Forge 2318 and staged Forge 2859. It combines
only the already supported exact stock signatures `clamp_int(III)I → clamp(III)I`
and `ceiling_float_int(F)I → ceil(F)I`. These calls can be nested. Each callee,
parameter type, and result is verified through both SDKs. The compiler sees the actual
staged joint source before one guarded file write. Authored casts, precedence,
operands, and evaluation order are unchanged. A third unapproved stock operation
or more than one edited file does not cause a partial source write.

For example, a float division of clamped inventory size before applying ceil keeps the
explicit cast and its existing signed/zero-divisor semantics. Both ordinary generated
and original snippets were actually compiled and executed against their Java 8 SDKs.
The default, standalone integer clamp and rounding selectors remain unchanged.
