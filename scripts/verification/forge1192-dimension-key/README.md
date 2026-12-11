# Explicit 1.20.1 → Forge 43.5 dimension-key compiler profile

This is a source-only, default-off backend profile. It is reachable only by
explicit reviewed input on the existing experimental Forge 1.20.1 to Forge
1.19.2 route. It carries no SDK code and distributes no runtime or mod.
Its only admitted role is the native, statically resolved
`ResourceKey.create(Registries.DIMENSION, id)`, migrated to the target native
`ResourceKey.create(net.minecraft.core.Registry.DIMENSION_REGISTRY, id)`. Both
registry roots represent `minecraft:dimension`; this is not the separate level
stem role. There is no per-mod criterion.

The caller explicitly selects `PUBLISHER_1201_TO_FORGE_435_DIMENSION_KEY`.
An immutable draft is only input to the target compiler. The proof accepts
physical reviewed Java sources, one effective `src/main/java` root for this
profile, exact ordered dependency bytes, and the two compiler-resolved spans on
each side. The rest of the Java source graph must be identical. The generic
helper refuses source shims claiming native class names, wrong overloads,
duplicate/MR native owners, unpinned JARs, hidden manifest classpaths, and
incomplete compilation. The CLI profile uses the exact static ForgeGradle envelope below: no custom
sourceSets, external dependencies, settings, plugins other than the reviewed
ForgeGradle pin, secondary build files, generated Java or symlinks. It
authenticates the complete input graph before copying, compiler-proves the
original and an isolated staged target, atomically writes one source file to a
new output tree, and verifies that all later program passes emit exactly the
approved Java bytes and audited target envelope. Evidence based on the narrow
profile cannot approve an arbitrary Forge 47 application.

## Normal CLI profile

Use `port --src <project> --out <new-directory> --from forge@1.20.1
--to forge@1.19.2 --experimental --offline --no-resolve-deps
--route-rule-inputs <external-manifest> --rule-report <report.json>`.
Dry run uses the same compiler proof but never writes the project. Without the
option this rule is not registered and the ordinary route is unchanged.
The UTF-8 manifest has exactly one header row
`profile<TAB>PUBLISHER_1201_TO_FORGE_435_DIMENSION_KEY`, then two kinds of
records: `source<TAB>SHA256<TAB>relative/path` for **every** project file
(including the three literal build files) and ordered
`modern<TAB>SHA256<TAB>absolute/path` /
`target<TAB>SHA256<TAB>absolute/path` for the approved SDK graph below.
The exact accepted fixtures, build envelope and JSON assertions are in
`verify-cli-profile.py`; supply the ordinary baseline CLI classpath and
the profile-enabled CLI classpath built on the same latest-main rule policy.

Normal-port evidence on Linux with main policy `163287dc` plus backport
`a6acfc0`: baseline and patched default exit 0, complete target bytes
identical, JSON `24f78407…` identical and no rule registration. Two distinct
reviewed projects exit 0, each with one change/acceptance and no refusal or
fallback. Wrong target digest exits 1 with one formal refusal and no writes
to the copied tree; configured dry-run exits 0 with no output tree. Output
hashes `8a1e17af…` and `4c4c0524…` refer to the two scoped Java fixtures.
This is real CLI and compiler evidence, not a Gradle build or runtime check.

## Reproduce the compiler proof on Linux

Use Java 17 (tested 17.0.19+10). If the 63-class publisher declaration fixture
is not already available, use the source in this directory to derive it from
the official client and mapping downloads without persisting those complete
inputs. A produced archive which differs from the expected hash is refused.

```sh
python3 scripts/verification/forge1192-dimension-key/derive_publisher_closure.py \
  "$scratch/publisher" "$jdk17" "$pinned_fart"
bash scripts/verification/forge1192-dimension-key/verify-profile.sh \
  "$scratch/replay" "$jdk17" "$modern_list" "$legacy_list"
```

The manifest format is one `SHA256 ABSOLUTE_PHYSICAL_PATH` per line (exactly
one space delimiter). The source manifest contains these ordered bytes:
1. Publisher-derived named fixture, `7b1b0a438bd92e606e9507dbf20f22b6bf68864d0ce557de7685ef7c2033a4a4`
2. fastutil 8.5.9, `9578bf2a1700cf20d21746a2ee89e57ba1abbd37fa9feda68ff5e9a28473a7f9`
3. DataFixerUpper 6.0.8, `6e38e9fc5404be7e45189aa14ca6058bc85df20d6760a212b6d48e666abf0fef`
4. Guava 31.1-jre, `a42edc9cab792e39fe39bb94f3fca655ed157ff87a8af78e1d6ba5b07c4a00ab`
5. Gson 2.10, `0cdd163ce3598a20fc04eee71b140b24f6f2a3b35f0a499dbbdd9852e83fbfaf`

The target manifest has the authenticated generated Forge
`1.19.2-43.5.0_mapped_official_1.19.2` named compile SDK,
`7a0f1e5fd0ae189c8c725091f7341cc0c954a5667fe2f8a46b81cb9857bf5c53`.
No dependencies are omitted in the effective reviewed **fixture** classpath.
The thin source fixture is not a complete or generally runnable Forge SDK.

Linux evidence: JDK 17 compiled the repo tests (5/5) and both real fixture
inputs (two ABI spans per side). The witness rejects a tampered source,
swapped profiles, a missing target proof, a comment-decoy import, a different
staged source graph and a reordered source classpath. It writes only the exact
fixture source to the new replay directory. Actual log SHA256
`58d124cb0234939fd0b2a151e0d0dd31c94e576fe10597b23e1ad962448c3256`;
emitted target source SHA256
`ea96dc8b77eb1618877e348ea54fedd77de4f64c768f9e8593693ab92db9b97c`;
JUnit log SHA256
`5804ee6514fb5a296777b079b1fd9d9374c426d6183d46b60f43c76f2484f1a3`.

## Forge 47.3.0 boundary

Official Forge release commit
[`e1f0572`](https://github.com/MinecraftForge/MinecraftForge/commit/e1f057278d7f527cb9b440f11c735e6ef5d02038)
has no patch for `Registries.java`. Its
[`ResourceKey.java.patch`](https://github.com/MinecraftForge/MinecraftForge/blob/e1f057278d7f527cb9b440f11c735e6ef5d02038/patches/minecraft/net/minecraft/resources/ResourceKey.java.patch)
Git blob `47b8810fb2c1e4561201cb633a0bf90ee0567434` authenticates the
patch source; comparison with the distributed userdev confirms the exact
added and removed lines. It adds Comparable, equals, and compareTo, not a
factory change. That does not make the publisher thin declaration fixture a
whole Forge 47 build graph. Neither native interning lifetime/GC (modern weak
values versus old strong synchronized map), arbitrary escaping values,
custom roots/processors, nor any broader migration is claimed or enabled.

## Separate nominal registry-key profile

Choose the header `profile<TAB>PUBLISHER_1201_TO_FORGE_435_NOMINAL_REGISTRY_KEY`
to evaluate one **nominally authenticated registry role**. The previous
`PUBLISHER_1201_TO_FORGE_435_DIMENSION_KEY` remains available, unchanged in
accepted inputs and output, and neither profile is selected by default. The
same closed ForgeGradle envelope, fresh output requirement, and external
whole-graph review manifest apply. The nominal profile accepts a single
source site (not an arbitrary build or multi-project configuration).

Only the `DIMENSION`, `LEVEL_STEM`, `DIMENSION_TYPE`, `BIOME`, and
`CHUNK_GENERATOR` roles are reviewed. The nominal type authenticates
`ResourceKey<Registry<Level>>` separately from
`ResourceKey<Registry<LevelStem>>` even though both registry roots have
the same resource ID. For the codec-backed registry, the proof pins the
nested `Codec<? extends ChunkGenerator>` together with the appropriate
DFU artifact. Source-owned classes with the same qualified name cannot
authenticate any part of the nominal signature. The role recognizer
preserves the genuine `ResourceKey.create` or `RegistryAccess.registryOrThrow`
call, including the receiver; it only replaces the authenticated field.
Qualified references do not create or remove imports. A same-spelled
authored `registryOrThrow` is refused, even when it compiles. No claim is
made about the behavior of alternative RegistryAccess implementations,
source initialization, native intern/GC lifetime, or gameplay.

Use the same derivation script with `--nominal-roles`. It reproduces the
78-class narrow modern named declaration archive
`a3867aa961f733381549b9aaa0b0ad62ab821187645f275ddad6c742284d80cf`.
Use that first entry in the modern classpath manifest, followed by the
same four dependencies in their existing order. For the nominal target
classpath, append DataFixerUpper 5.0.28
`d1990b4801ee970f211dd507d0f7f299e86af36f6330da83cfba87a8ddf4076d`
after the Forge 43.5 named SDK. The declarations are evidence for this
closed profile, not a full Forge 47 SDK. Authentication of the original
Forge ResourceKey source patch is described above.

The same `verify-cli-profile.py` accepts two optional trailing manifests
(nominal source and nominal target) to replay the original controls plus
the nominal role/consumer matrix, the wrong native-owner refusal, and
dry-run/default-off controls. Run it with the published prior CLI and the
updated candidate built against the same main pipeline policy. Both
profiles run the unchanged standard ModPorter Port gate with the exact
static fixture envelope. These are compile and normal-CLI proofs, not
an application build or runtime test.

## Scope guard regressions for the legacy explicit profiles

The legacy dimension and nominal profiles fail closed on a candidate that
would remove the modern `Registries` import while an escaped Unicode source
token can conceal another reference to it. Before tokenization, Java can
translate such a spelling into an authentic additional reference. Removing
the import can silently rebind that other reference even if both versions
compile. In addition, the native static factory/field probes now require
a real type qualifier, not an inherited static value lookup. A nominal
`RegistryAccess.registryOrThrow` receiver remains an instance probe. None
of these checks expands the accepted scope, changes prior pin lists, or
changes the unconfigured pipeline.

The first regression is an ordinary Port **negative** with deliberately
nonmatching but physically authentic available compiler inputs. It proves
that the escape is refused before attempting artifact authority. The
before tool still reaches the expected pin refusal. The test does not
substitute these artifacts for the historical full named SDK or claim a
positive replay of either original profile.

```sh
python3 verify-legacy-escaped-import-reject.py FRESH_OUTPUT JDK17_BIN BEFORE_CP AFTER_CP MODERN_PROJECTION TARGET_PROJECTION MODERN_DFU TARGET_DFU JSR305 TWO_EXTRA_JAR_PATHS...
```

`LegacyNominalQualifierProof.java` separately exercises real Java
attribution for a valid native BIOME construction on the authentic
portable modern/target projections, and the refusal of inherited value
qualifiers selected through the `Registries` and `ResourceKey` labels.
Compile this witness against the guarded ModPorter JVM classes and run it
with output-directory, modern projection, target projection, modern DFU,
target DFU and JSR305 arguments, in that order. Use the sibling BLOCK-reverse
modern 130-class and TagKey target 51-class projection recipes. This is
two-sided/compiler-only evidence, not an old pinned CLI run.
