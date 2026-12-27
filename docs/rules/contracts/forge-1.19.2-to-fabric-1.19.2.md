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
| Metadata | One literal javafml 43 descriptor. Bind its ID and version to the build. Carry license, name, description and author text into JSON. Require Minecraft and Forge dependencies with reviewed ranges, mandatory on both sides and no ordering. | Additional dependencies, duplicate or unknown keys, template values, mixin configs, coremods, access transformers, competing descriptors and occupied output. |
| Entrypoints | A single public concrete `@Mod` class becomes the first main initializer. Explicitly bound top-level subscribers become separate initializers. Only `Dist.CLIENT` subscribers become client entrypoints. | Foreign namespace, ambiguous bus, subscriber instance initialization, priorities, cancellation policy or client references in common code. |
| Registry | One private item or block deferred register, unique literal keys, direct vanilla factories and one proven mod-bus binding. Emit ordered `net.minecraft.util.registry.Registry.register` calls with `Registry.ITEM` or `Registry.BLOCK`. Map `Item.Properties` to `Item.Settings` and retain explicit `Material` in `AbstractBlock.Settings.of`. | Custom registries, settings or factories, dynamic IDs, side-effecting qualifiers, duplicate bindings, unreviewed material and handles escaping direct `.get()` reads. |
| Lifecycle and ticks | One local static zero-argument call in common or client setup on the mod bus. Server starting, started, stopping and stopped callbacks on the game bus. Select server or client tick callbacks from a bound START or END equality guard. | Captured events, queued work, repeated callbacks for one phase, incorrect side, else branches and computed phase qualifiers. |
| Commands and interactions | Command v2 dispatcher, build context and selection. Observational right-click block and item callbacks return PASS. A returned item stack observed by the handler is captured once for a sole direct static-field assignment. | Cancellation, event mutation, early interaction returns, reordered hand reads and unsupported getters. |
| Client hooks | Direct mod-bus key and entity renderer calls retain argument expressions in order. Post-HUD maps PoseStack to MatrixStack and preserves partial ticks. Tooltips use the three-argument client callback. | Conditional registration, nested event capture, unexpected signatures, wrong distribution and unbound receivers. |

## Ownership and publication

A full JDK attributes all sources in memory, first against the locked source
classpath and then against the locked target classpath. Both tasks disable
processors and stop before code generation. Compiler symbols establish the
event parameter, registry, bus and handle identities. Only bound ranges
change. Helper methods may reuse local names. A removed declaration cannot
silently rebind in another file. Unsupported ownership, wildcard or static
imports, nested classes, generated-name capture and overlapping declarations
refuse the project. Comments outside edits stay in place. Reject ambiguous
comment delimiters inside retired ranges and comments that the accepted
build or TOML grammar cannot carry.

The engine runs one project pass. Preview and apply each plan all files anew.
A refusal returns no changes or accepted matches and performs no filesystem
writes. The pass rechecks its inputs before staging. Publication requires
same-directory atomic moves and hard-link support for exclusive creation of
the Fabric descriptor. Only the parsed `META-INF/mods.toml` is retired, last.
I/O failures trigger reverse-order restoration and propagate as errors.
Multiple files cannot be committed atomically across a process crash. The
CLI may independently create the requested output copy and reports.

## Verification still required

The [JUnit suite](../../../backends/forge-1.19.2-to-fabric-1.19.2/src/test/kotlin/com/modporter/rules/forge1192tofabric1192/ForgeToFabric1192Test.kt)
uses disjoint synthetic SDKs, including a late target failure. It compares
the complete project tree, file identities, modification times and bytes on
refusal. On Linux, compile and run `:backend-forge-to-fabric-1192:test`,
package the component and standalone producer, and run the
[smoke runner](../../../backends/forge-1.19.2-to-fabric-1.19.2/validation/smoke_runner.py)
with a private `FORGE1192_FABRIC1192_SDK_LOCK` or `--sdk-lock`,
`MODPORTER_GATE_JAVA_17_HOME` and an isolated `GRADLE_USER_HOME`.
Prepare both exact wrappers through the pinned dependency bootstrap.
Require the per-rule report, remapped jar, descriptor and entrypoint classes.

Independently verify source and target builds, registry timing, setup thread
and order, command invocation, interaction results, client input, HUD,
tooltips, server restart, world content and diagnostics under the
[Strict procedure](../../BENCHMARKING.md). Catalog checks confer no runtime,
Strict, release or reverse-route acceptance.
