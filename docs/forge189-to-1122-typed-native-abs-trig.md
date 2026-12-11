# Forge 1.8.9 → 1.12.2: exact native absolute value with trigonometry

Select `forge1122-typed-native-abs-trig-v1` through `--route-rule-inputs`
with the 2318 stable_22 and 2859 staged MCP compiler SDK pins used by the
other native MathHelper profiles. Default behavior and prior selectors do not change.

The compiler must resolve old `MathHelper.abs(float): float` or
`MathHelper.abs_int(int): int` and staged target `MathHelper.abs` with the
same original descriptor. The class edit also admits already proven trig/sqrt
calls through the same planner, so a nested cosine expression can be staged
in a single operation. The owner must be a native type spelling, not an
object receiver. Computations and surrounding expressions stay in source
order. An int passed to the old float overload is held: switching the class
owner alone would select the target int overload. No casts or standard Java
absolute-value replacements are synthesized.

Java 8 probes compare raw float bits (negative zero, NaN payloads/signs,
infinities and subnormals), signed int edges including MIN_VALUE overflow,
and the original authored nested bobbing arithmetic on unchanged generated
target source. These are calculator/compile results, not rendering acceptance.
