# Native block-loot compatibility slice (private review)

This scope ports the inner legacy block-loot helper/registered callback, not a
complete LootTableProvider or gameplay RNG. The generic compiler proof handles
only an explicit-this bound method reference of a known native declaration;
it certifies owner and overload, not absence of downstream virtual overrides.

Modern helper compositors obtain the item once per explosion callback, use the
constructor's actual resistance set by reference, and may dispatch virtually
to an overriding condition/decay hook. The old apparently analogous methods
are static and consult the vanilla global set. The target bridge therefore
keeps the supplied set and the exact generic virtual hook signatures. Slab
double-state, counted and single drops and block-property condition are verified
by actual game serialization, with an old-native-static counterexample.

The AST staging layer refuses public or extensible provider ABI, unknown
feature sets, mixed providers, inherited custom callbacks, changed block order
and missing/extra known blocks. It acts only on an explicitly closed final
two-sided compiled provider, with stock slab registration and the supported
native method reference. No ordinary Apply should consume this partial rule
unconditionally. Actual upstream providers need author/dependency boundaries
proved as a whole; in particular, public extension points must not be silently
converted to private/final or implemented against an artificial ABI.

The real original outer LootTableProvider attaches each table's named RNG and
uses its own required-table/ValidationContext policy. The actual authored
generated loot schema contains random_sequence. Do not discard it or infer
that output-only compatibility proves actual gameplay semantics. Before
admitting ordinary full-output Port, verify the exact released shared runtime
loader/save/reload binding and faithful ordered validation. No author files,
game artifacts, private keys, or author/generator-specific recognition rules
are included in this source checkpoint.
