# Forge 1.19.2 to Fabric 1.19.2

**EXPERIMENTAL (PROTOCOL_V1). Linux JVM compilation, JUnit, packaged smoke,
and the real-mod matrix are pending the next VM stage.**

The [component](../../../backends/forge-1.19.2-to-fabric-1.19.2/component.json)
declares API 1 and pack `forge1192-fabric1192` revision 1. Root settings discover
`:backend-forge-to-fabric-1192` from its manifest. The shared backend convention
generates `META-INF/services/com.modporter.rules.RulePackProvider` from the
provider map. The [pipeline](../pipelines/forge-1.19.2-to-fabric-1.19.2.json)
lists the direction-specific code. No inverse or round trip is claimed.

## Admission

Use `--experimental` with a route-bound `modporter.sdk-pair.v1` lock.
Supply the Mojang-mapped Forge 43.5.0 SDK and the Yarn Fabric 1.19.2 SDK,
each with its own ordered compile classpath. Include Loader and named Fabric
API modules on the target side. The [fixture](../../../backends/forge-1.19.2-to-fabric-1.19.2/src/test/resources/forge1192)
shows the accepted single-module, Java 17 Groovy syntax. This route covers
a narrow subset of the Forge MDK and of Mojang to Yarn mappings.

| Surface | Reviewed forward relationship | Examples that refuse the entire project |
| --- | --- | --- |
| Build | ForgeGradle 6.0 with official mappings, validated group, version, game and Forge properties, Gradle 8.8 wrapper. Emit Loom 1.8.13, Yarn 1.19.2+build.28, Loader 0.16.10, Fabric API 0.77.0+1.19.2 and checksummed Gradle 8.10.2. | Unknown DSL, extra modules, plugins, dependencies, scripts or properties, MixinGradle, access transformers and conflicting versions. |
| Resources | Inspect JSON under both main data and asset trees. Keep vanilla loot predicates and advancement criteria in their own contexts. At descriptor retirement, compare all resource names, file identities and bytes, including opaque assets and `pack.mcmeta`. | Late additions, removals, replacements or edits, duplicate keys, malformed JSON, Forge conditional recipes, unproved `conditions`, loader condition keys such as `fabric:load_conditions` and loader predicates. |
| Metadata | One literal javafml 43 descriptor. Bind its ID and version to the build. Carry license, name, description and author text into JSON. Require Minecraft and Forge dependencies with reviewed ranges, mandatory on both sides and no ordering. | Additional dependencies, duplicate or unknown keys, template values, mixin configs, coremods, access transformers, competing descriptors and occupied output. |
| Entrypoints | A single public concrete `@Mod` class becomes the first main initializer. Explicitly bound top-level subscribers become separate initializers. Only `Dist.CLIENT` subscribers become client entrypoints. | Foreign namespace, ambiguous bus, subscriber instance initialization, priorities, cancellation policy or client references in common code. |
| Registry | One private item or block deferred register, unique literal keys, direct vanilla factories and one proven mod-bus binding. Emit ordered `net.minecraft.util.registry.Registry.register` calls with `Registry.ITEM` or `Registry.BLOCK`. Map `Item.Properties` to `Item.Settings` and retain explicit `Material` in `AbstractBlock.Settings.of`. | Custom registries, settings or factories, dynamic IDs, side-effecting qualifiers, duplicate bindings, unreviewed material and handles escaping direct `.get()` reads. |
| Lifecycle and ticks | One local static zero-argument call in common or client setup on the mod bus. Server starting, started, stopping and stopped callbacks on the game bus. Select server or client tick callbacks from a bound START or END equality guard. | Captured events, queued work, repeated callbacks for one phase, incorrect side, else branches and computed phase qualifiers. |
| Commands and interactions | Command v2 dispatcher, build context and selection. Observational right-click block and item callbacks return PASS. A returned item stack observed by the handler is captured once for a sole direct static-field assignment. | Cancellation, event mutation, early interaction returns, reordered hand reads and unsupported getters. |
| Client hooks | Direct mod-bus key and entity renderer calls retain argument expressions in order. Post-HUD maps PoseStack to MatrixStack and preserves partial ticks. Tooltips use the three-argument client callback. | Conditional registration, nested event capture, unexpected signatures, wrong distribution and unbound receivers. |

## Ownership and publication

The shared `GradleDslParser` reads both Groovy scripts. The backend checks
the ordered statements, unconditional blocks and exact argument tokens in
each scope. It parses the rendered Loom scripts again and verifies the
project name, plugin choice, properties, toolchain, repositories and dependencies.

A full JDK attributes all sources in memory, first against the locked source
classpath and then against the locked target classpath. Both tasks disable
processors and stop before code generation. Compiler symbols establish the
event parameter, registry, bus and handle identities. Only bound ranges
change. Helper methods may reuse local names. Before introducing a main or
client initializer, reject an existing method of that name callable with zero
arguments, including a single varargs parameter. This check includes source
subclasses. A removed declaration cannot silently rebind in another file.
Unsupported ownership, wildcard or static imports, nested classes,
generated-name capture and overlapping declarations
refuse the project. Comments outside edits stay in place. Reject ambiguous
comment delimiters inside retired ranges and comments that the accepted
build or TOML grammar cannot carry.

The engine runs one project pass. Preview and apply each plan all files anew.
Planning refusals perform no writes. The pass rechecks its inputs before staging.
Publication requires stable file keys, same-filesystem atomic moves and hard
links. It moves the TOML and each file scheduled for replacement into a
private journal, checks each moved file against its reviewed identity and
bytes, and installs outputs only at vacant names. A recovery link keeps the
TOML available until the final resource and input checks pass.

On failure the pass withdraws outputs into the journal, verifies ownership
and restores files in reverse order. A recovered conflict returns a refusal
with no changes or accepted matches. If an editor has occupied a name, the
pass preserves that save, retains the displaced file in the journal and
reports the relative recovery path on the publication error. Cleanup errors
remain suppressed on a failed publication. After commit, a cleanup failure
leaves the edits intact and produces a Markdown note identifying the leftover.
Multiple files cannot be committed atomically across a process crash. The
CLI may independently create the requested output copy and reports.

## Rule evidence

All 14 IDs use the `forge1192-fabric1192.` prefix. Reports use project-relative
slash paths. Compiler diagnostics identify the source location and diagnostic
code without embedding SDK paths. The report counts a match per initializer,
registry handle and event handler. It attributes moved bodies to the original
constructor or handler line. The entrypoint rule owns the annotation, interface
and initializer shell. Remaining imports and type edits belong to the scope
rule. An enclosing edit consumes its inner rewrites once.

The [fixture expectations](../../../backends/forge-1.19.2-to-fabric-1.19.2/src/test/resources/forge1192-outcomes.json)
bind each rule to its match count and ordered source locations per file.
JUnit checks the pass output. Packaged smoke rejects duplicate JSON fields
at every nesting level and compares the schema v1 totals with the Markdown
locations, retaining duplicate edits on the same line.
Run the report controls independently with
`python -B -m unittest discover -s backends/forge-1.19.2-to-fabric-1.19.2/validation -p test_smoke_runner.py`.

## Verification still required

The [JUnit suite](../../../backends/forge-1.19.2-to-fabric-1.19.2/src/test/kotlin/com/modporter/rules/forge1192tofabric1192/ForgeToFabric1192Test.kt)
uses disjoint synthetic SDKs, including a late target failure. It compares
the complete project tree, file identities, modification times and bytes on
planning refusal. Publication tests inject late resource writes, same-byte
replacements and collisions during installation and recovery.
On Linux, compile and run `:backend-forge-to-fabric-1192:test`,
package the component and standalone producer, and run the
[smoke runner](../../../backends/forge-1.19.2-to-fabric-1.19.2/validation/smoke_runner.py)
with `MODPORTER_GATE_JAVA_17_HOME` and an isolated `GRADLE_USER_HOME`.
Prepare both exact wrappers through the pinned dependency bootstrap.
Require the per-rule report, remapped jar, descriptor and entrypoint classes.

Independently verify source and target builds, registry timing, setup thread
and order, command invocation, interaction results, client input, HUD,
tooltips, server restart, world content and diagnostics under the
[Strict procedure](../../BENCHMARKING.md). Catalog checks confer no runtime,
Strict, release or reverse-route acceptance.

## Static hardening and Linux handoff

**PENDING Linux JVM.** Run the component JUnit suite on a full JDK with
symlink, hard-link and atomic-move support. The synthetic SDKs exercise
source and target attribution. They provide no real-game compatibility evidence.
Smoke prepares the pair unless a custom lock is supplied via `FORGE1192_FABRIC1192_SDK_LOCK`
or `--sdk-lock`. Both ordered classpaths must be complete. Manifest
`Class-Path` entries, undeclared libraries, missing symbols and ambiguous
calls veto the project before publication. Use the mapping namespace selected
by the source build and the destination namespace emitted by the route.

Admission checks reject traversal, indirect inputs, competing Gradle scopes,
datagen source ownership, and unbound loader resources including access rules,
Mixin configuration and refmaps. The shared Groovy parser checks original and
rendered scripts. A late Java inventory change aborts publication. Recovery
preserves a racing editor's save and reports any original retained in the
exclusive journal. Atomic moves protect individual entries. A machine crash
can still require journal recovery.

Run the extracted ZIP online and offline on Linux. Validate recipe bytes,
namespace selection, complete classpaths, target compilation and the smoke
receipt before qualifying this route.

## Publication and SDK ownership

The route binds the transaction directory, live parents and journal entries to
physical identities. On directory replacement, stop recovery and preserve both
trees for inspection. A cleanup warning after commit does not undo publication.
The ZIP prepares JDK 17 SDKs. An explicit pair uses the route's `sdk.json` beside
both primary JARs, with ordered relative classpaths. Each attribution checks
the lock, file identities, SHA-256 and namespace before compiling from copies.
The Fabric target uses Yarn.

### Open shared-core follow-up P1-01

The provider rejects literal parent traversal. The public engine still normalizes
the root in `Pipeline.runPasses` before the provider sees it. Validate original
root spelling before normalization and add preview and apply regression tests
through `MigrationEngine.run`. Direct pass tests do not cover that boundary.
