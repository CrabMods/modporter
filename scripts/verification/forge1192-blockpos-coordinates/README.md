# Compiler-certified BlockPos coordinate factories
This is an explicit, default-off Forge 1.20.1 → Forge 1.19.2 route profile.
Supply `--experimental --route-rule-inputs <review.tsv>` to an ordinary
`port` command with a fresh explicit `--out` (or use `--dry-run`).
It does not replace or widen the pre-existing default BlockPos pass.

The manifest starts with `profile<TAB>PUBLISHER_1201_TO_FORGE_435_BLOCKPOS_COORDINATE_FACTORIES`.
Its remaining rows use `source<TAB>SHA256<TAB>relative-path`, and `modern` or
`target<TAB>SHA256<TAB>absolute-physical-path` for compiler artifacts.
Every source file and the exact static build envelope are covered, without
custom or generated roots, extra classpath entries, annotation processing, or
executing Gradle during attribution. See the adjacent registry-profile
documentation for the exact shared closed build envelope. Coordinate sites
must belong to one reviewed Java file. All proposed sites must pass both
complete source graph proofs, or none are changed. The route checks final
graph bytes against the reviewed edit after the ordinary downstream passes.

Accepted Java calls are precisely original publisher-owned
`BlockPos.containing(Position)` and `BlockPos.containing(double,double,double)`,
explicitly selected through the native type, not through a value. Only
standalone argument syntax (names, member selections over standalone
qualifiers, literals, and parentheses) is reviewed: calls, object creation,
conditional or switch expressions and other expressions whose Java target
typing may change are held. Unrecognized spelling, nested draft edits, and
arbitrary custom Build/SDK graphs are not supported. The generated target is
checked against the actual Forge 43.5.0 named `BlockPos` constructors. An exact
`Position` cast avoids the separately overloaded Vec3/Vec3i constructors; each
numeric argument is explicitly passed as a double in left-to-right order.
Argument and comment text is otherwise preserved.

The ordered original compiler input is the 97 publisher-derived declaration
closure (`72b7831c02dcb4b13beb4efdf7c91b2a086394d23291a3b4b6f1ec525a8e1345`)
plus JSR305 3.0.2 (`766ad2a0783f2687962c8ad74ceecc38a28b9f72a2d085ee438b7813e928d0c7`).
The ordered target compiler input is the Forge 43.5.0 official-1.19.2 named
JAR (`7a0f1e5fd0ae189c8c725091f7341cc0c954a5667fe2f8a46b81cb9857bf5c53`)
plus that same JSR305. This is only a closed compiler scope. The original
declarations are reconstructed locally from authenticated Mojang input and
mappings using the supplied derivation plus the shared
`../forge1192-dimension-key/ActualPublisherNamedDeclarations.java` filter.
No vendor JAR, declaration JAR, or mod code is checked in. The scoped ABI
fixture is not a Forge 47.3.0 install, source-mod build, or complete mod run.

`verify-coordinate-cli.py` replays actual normal CLI baseline vs. configured
and unconfigured runs, verifies no writes on rejected authority/overload/value
qualifier/poly context, dry run, and runs exact target javac and javap.
A prior separate authentic Mojang-vs-target runtime differential checked
39,683 numeric triples (including NaN/infinities, signed zero, saturation
limits, tiny floats and randomized IEEE values) and 27 Position reads,
including throwing getters and evaluation order, without booting FML.
It checks the native values, not full mod behavior.

