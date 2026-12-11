# Canonical inventory model-key text (Forge 1.8.9 → 1.12.2)

Explicitly select `forge1122-typed-canonical-model-key-v1` using the
pinned Forge 2318/stable 22 and target Forge 2859 named compiler authorities.
With no selector, the normal pipeline is unchanged. No runtime is added.

This rule moves the native two-String constructor only for a known
lowercase ASCII namespace and path, literal `inventory` variant, and an
immediate exact native `toString()` or `getVariant()` projection. A String
literal, compile-time String constant or their String concatenation can
prove the key; arbitrary evaluated String sources do not qualify. Both
compilers bind the original and emitted roles, and no model object escapes.

No model registration, asset lookup, renderer, client event, dynamic
resource path normalization, uppercase folding, other variant or
ResourceLocation-argument constructor is handled. Linux verification
compiles the exact ordinary output and compares the native string results
under multiple locales without starting the game or model loader.
