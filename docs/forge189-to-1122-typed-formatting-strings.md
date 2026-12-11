# Opt-in compiler-bound formatting strings

For the Forge 1.8.9→1.12.2 route, select `forge1122-typed-formatting-strings-v1` with
`--route-rule-inputs`. The three-line manifest names the selector, the exact Forge 2318 stable-22
named SDK, and the exact staged Forge 2859 MCP named SDK. Analyze and Port use the existing
attributed single-file write guard. The default lexical profile is unchanged.

Only the native type-qualified static `getTextWithoutFormattingCodes(String):String` and
an explicit stock enum constant directly concatenated with a String are in scope.
The result is a String, not an exposed enum instance. Nominal enums, typed returns and storage
of enum objects, reflection, enum methods/overloads outside the approved shape, static imports,
and an evaluated expression qualifying the static method are not rewritten. No GUI,
translation, tooltip event context, packet delivery, or rendering behavior is migrated here.

Both real Java 8 implementations agree on the strip method, null and unchanged-reference behavior,
all 65,536 UTF-16 code units in a format marker test, native enum spellings and concatenation.
The two normal source examples exercise a standalone or nested strip and a qualified constant.
