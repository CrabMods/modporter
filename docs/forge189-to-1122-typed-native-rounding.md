# Forge 1.8.9 → 1.12.2: descriptor-locked native rounding

Opt in to `forge1122-typed-native-math-rounding-v1` with a three-line
`--route-rule-inputs` manifest: profile, exact old named SDK absolute path,
and exact independent staged target compiler authority absolute path. See
[compiler authority reconstruction](forge189-to-1122-typed-mouse-hit-block-snapshot.md).
The default and the previously registered numeric profiles are unchanged.
Neither SDK is a runtime dependency.

The rule moves the stock MathHelper owner and maps its historical
`floor_float` / `floor_double` to `floor` and
`ceiling_float_int` / `ceiling_double_int` to `ceil`.
Every old and staged argument must already have exactly the same primitive
type (float or double), and the stock operation must have the same int result
descriptor. Source argument expressions are preserved. Do not implicitly
widen or add a cast: with input integer `16777217`, naive target
`floor(int)` or `ceil(int)` call syntax selects the float overload and
returns `16777216`, whereas the original double operation returns
`16777217`. The matched native methods preserve the original finite, signed
zero, NaN, infinity and near-overflow behavior, including cases that are
not equivalent to mathematical rounding followed by a cast.

This is a bounded single-file opt-in with stock javac attribution and a
staged recheck. Unsupported MathHelper calls in the same source unit, method
references and static imports are held rather than silently converted.
The scope does not claim client rendering, UI behavior beyond the verified
arithmetic, or whole-project compatibility.
