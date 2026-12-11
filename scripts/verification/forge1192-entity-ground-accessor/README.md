# Native Entity ground-state accessor (Forge 1.20.1 → 1.19.2)

The explicit reviewed profile `PUBLISHER_1201_TO_FORGE_435_ENTITY_GROUND_ACCESSOR`
renames a compiler-resolved zero-argument `Entity.onGround()` to the target
official name `Entity.isOnGround()`. The actual Forge 47.3.0 and 43.5.0 SRG
methods have the same owner, virtual method identifier `m_20096_:()Z`, and
body: load this, read native boolean field `f_19861_`, return it.
The edit does not read the field instead of calling the method; it leaves
receiver evaluation, overriding at the native call site, null behavior,
short-circuiting, and surrounding code untouched.

The closed reviewed scope is one edited file in the stock source envelope;
all source roots and staged bytes are checked with the existing route input
transport. Both compilers must resolve every edited call to the native
Entity implementation. The scope accepts explicit variable, `this`, or
`this.field` receivers, but refuses implicit and computed receivers, Java
declarations of the old/new call names in the supplied source tree, method
references, extra unselected calls, and different stage/SDK identities.
This is a deliberately opt-in caller edit, not a broad rename of an
authored virtual API, whole-mod acceptance, or a physics parity claim.

Observed motivating call sites include the reset/launch guards in released
Aerbunny and GroundAttackGoal source. The checked fixtures are independent
and public-safe, not copies of either author's project.

## Replay

Use the current ModPorter JVM classpath and real matched official Forge
installations. Verify the published stock classpath roles, not a mock SDK.
Derive the narrow Forge 47.3.0 compiler SDK with the adjacent
`forge1192-biome-native-keys/derive-official-modern-biome-closure.py` mode
`entity-ground-accessor`. Its first classpath entry in
`closed-entity-ground-attribution.tsv` must be SHA-256
`d4af8e2f00b4185dc622f1b45878eff4208ba71ddb6263be92f3c43aaa446cf7`.
The target first entry is the existing official-named 43.5.0 SDK
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`;
it is not interchangeable with the SRG server. The two TSV classpaths
list ordered SHA-256 and physical file path per line.

Run `verify-entity-ground-accessor.py` with the JDK java executable,
ModPorter classpath, original and target TSV manifests, and a new output
directory. That script exercises ordinary Port, Analyze, dry-run, disabled
default and fail-before-copy cases. Next use
`verify-emitted-entity-ground-bytecode.py` with the same manifests,
matched installs and their SRG-to-official maps. It compiles the actual
accepted ordinary source trees, remaps through official FART, checks the executable
SRG caller instructions and metadata, and independently reads the getter bodies from
the two pinned stock Forge distributions. FART retains unused named constant-pool
entries, so the complete classfile SHA can differ. It does not boot a world.
An already measured output can be independently re-read with --readback
(JDK bin directory and its existing output directory).
