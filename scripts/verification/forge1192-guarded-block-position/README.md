# Guarded local Position to BlockPos (Forge 1.20.1 → 1.19.2)

The explicit, default-off reviewed profile
`PUBLISHER_1201_TO_FORGE_435_GUARDED_BLOCK_POSITION` changes a direct
`BlockPos.containing(position)` call to the legacy native
`new BlockPos(Position)` constructor. For a statically narrower local such
as Vec3, the emitted source explicitly widens to native Position to
prevent accidentally selecting the distinct legacy Vec3 constructor.
Both compilers attest the actual overload; the original authoritative
Position factory and legacy Position constructor read x, y and z once
in that order. Surrounding branches and call evaluation stay in place.

The selected argument must be a single method-local value or parameter,
bound in the enclosing lexical scope, without reassignment. The call
must be inside the then-branch of an explicit nonnull check on that value;
a leading nonnull conjunct is allowed. A computed argument, field,
optional short-circuit with OR, deferred call, foreign symbol, type or
SDK mismatch, and unreviewed source/stage drift are held. Both runtimes
throw NPE on an unguarded null but include different helpful detail;
this is why an unguarded path is not migrated. The proof is scoped to
ordinary successful allocation and tested authored exceptions, not
VM resource exhaustion or stack-trace identity across different native APIs.
It does not touch the independent three-coordinate overload or other
BlockPos rules. No shared runtime is installed.

The motivating nonnull shapes occur in released Aether and Twilight
Forest local-coordinate call sites. The portable fixtures are original
examples; they contain no mod source or assets.

## Replay

Reuse the authentic Position type authority from
[owned eye-offset center](../forge1192-owned-eye-offset-center/OPS.md):
the official 47.3.0 named compile closure pins SHA-256
`41d2ba85715b1e7156c867fedb1f81c966b4d8d32862188d2b3719fe1cea262d`.
The matching official-named 43.5.0 compiler first artifact is
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.
The ordered classpath manifests carry SHA-256 and actual artifact paths.

- `verify-guarded-block-position.py` drives ordinary Analyze, Port,
  dry-run, default-off and no-copy refusal cases.
- `verify-emitted-guarded-position.py` independently compiles original
  and emitted code with warnings treated as errors and reads the native
  constructor or factory descriptor and its prior guard from bytecode.
- `measure-native-position-bounds.py` uses the two installed official SRG
  game inputs, with no FML or world. It measures 2,197 coordinate triples
  (including signed extremes, zero, infinities and NaN), three ordered
  throwing-getter cases, and the deliberately held null diagnostic.
