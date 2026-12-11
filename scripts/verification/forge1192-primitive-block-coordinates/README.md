# Reviewed three-primitive BlockPos factory (Forge 1.20.1 → 1.19.2)

The default-off reviewed profile
`PUBLISHER_1201_TO_FORGE_435_PRIMITIVE_BLOCK_COORDINATES` ports the exact
native `BlockPos.containing(double,double,double)` factory to the old
`new BlockPos(double,double,double)` constructor. Both endpoints floor all
three doubles in x/y/z order with the native `Mth.floor(double)` method.
When all arguments could select the older int constructor, the new call
widens its first argument to double explicitly. The paired compiler proof
confirms the actual three-double descriptor, not just the member name.

Only passive numeric literals (including signed literal forms), local
primitive reads and known primitive parameters qualify. For example the
rule covers the integer loop-coordinate shape seen in Aerbunny and the
double local-coordinate shape in EnforcedHomePoint. It refuses method
invocations, field reads, Java boxed values, captured locals across an
unreviewed deferred boundary, foreign types, source/stage drift, and
routes or SDKs that fail the reviewed scope. This restriction prevents a
native class-initialization reorder relative to user code inside an
argument. The rule does not migrate the separate Position overload,
reorder primitive reads, or consume a shared runtime.

## Verify

Reuse the verified modern `41d2ba85715b1e7156c867fedb1f81c966b4d8d32862188d2b3719fe1cea262d`
and legacy `17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`
official-named compiler roles documented in
[owned eye-offset center](../forge1192-owned-eye-offset-center/OPS.md).
Run `verify-primitive-block-coordinates.py` with the JDK java executable,
ModPorter classpath, both ordered SHA-256 classpath TSVs, and a fresh
output directory. It tests ordinary Port and Analyze, dry-run, the
disabled default, and failure before copy.

Run `verify-emitted-primitive-coordinates.py` to compile the original and
emitted sources with warnings as errors, then check their actual native
descriptors. The fixtures are independent; no published mod assets are
needed. No world or FML runs are required. The official SRG numerical
evidence for the same underlying three-double branches is available in the
[guarded Position verification](../forge1192-guarded-block-position/README.md):
the modern Position overload delegates here, and the legacy Position
constructor delegates to the legacy three-double constructor. It is reused
rather than claimed as a fresh runtime test of the newly emitted callers.
