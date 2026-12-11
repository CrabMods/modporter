# Exact degree wrap and integer random range (Forge 1.8.9 to 1.12.2)

Explicit `forge1122-typed-native-math-angle-random-v1` reuses the existing
compiler-bound stock MathHelper pipeline. Use a three-line
`--route-rule-inputs` manifest: selector, named Forge 2318 stable-22 compiler
JAR, and staged Forge 2859 MCP compiler authority. Both archives are pinned.
One closed Java unit may be changed; Gradle project support is preview only.
Neither the standard default nor prior selected math profiles change.

The two native roles are independent:

- `wrapAngleTo180_float(F)F` to `wrapDegrees(F)F`: the old remainder and bounds
  comparisons use the same float operations. The argument must already be
  float (no int widening or double retargeting).
- `getRandomIntegerInRange(Random, int, int)` to `getInt(Random, int, int)`:
  preserves the inclusive bounds, min>=max early return, original integer
  overflow/exception behavior, single dispatch of Random's virtual
  `nextInt`, and original source expression evaluation order. Require an
  already attributed stock `java.util.Random` reference (its value may be null),
  plus exact int bounds. A bare null is ambiguous with target getInt(String, int, int), so it is held rather than cast automatically. Do not migrate RNG state/seeding.

The old lexical RNG profile remains unchanged. This profile additionally
attributes the exact method and result in both staged SDK graphs, permits
fully qualified ownership, and checks the complete single authored cohort.
Static imports, method references, other MathHelper methods, evaluated
receivers, and user shadows are not rewritten.

Two independent native CPU witnesses used the exact wrapped yaw expression
from Zelda Sword Skills and the integer RNG expression from Archmagus's
ore XP callback. This tests the math fragment, not full AI, block/drop,
Gradle, client or server Strict acceptance.

