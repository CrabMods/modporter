# Native dye palette primitive reads

The optional `forge1122-typed-native-dye-palette-reads-v1` profile pins the two existing Forge named SDKs through the normal three-line route-rule input. No default behavior or shared runtime changes.

The old declared public static-final `ItemDye.dyeColors` and target `ItemDye.DYE_COLORS` map to the same field role (`field_150922_c`, JVM descriptor `[I`). The sixteen native initialization values and their order are identical. The rewrite only changes the field token when the original expression directly reads one integer element or the length and the type qualifier statically resolves to the native ItemDye. The original shared array is neither frozen nor copied. Index evaluation, bounds failures, method calls around the read and colour arithmetic are left untouched.

Array aliasing or escape, element mutation, and evaluating an authored receiver to reach a static field are outside the profile. This does not substitute the different material or display-color palettes, run client rendering, or verify gameplay.
