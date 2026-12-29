# Forge 1.18.2 to Fabric 1.18.2

**EXPERIMENTAL · PROTOCOL_V1 · Linux JVM compile, JUnit, packaged smoke and real-mod matrix pending.**

The [component](../../../backends/forge-1.18.2-to-fabric-1.18.2/component.json)
owns one forward edge and the revision 1 pack `forge1182-fabric1182`.
Root settings discover its module automatically. The backend convention runs
`scripts/components.py` to generate
`META-INF/services/com.modporter.rules.RulePackProvider` from the provider map.
The [pipeline inventory](../pipelines/forge-1.18.2-to-fabric-1.18.2.json)
lists the six implementation files. These direction-specific rules cannot
establish a reverse route. In particular a Fabric initializer alone cannot
identify a Forge event bus, registry binding or tick phase.

## Accepted project

Use `--experimental` and a route-specific `modporter.sdk-pair.v1` lock.
Both SDKs and their ordered compile classpaths must be named for their
respective mappings. Include Loader and the named API modules on the Fabric
side. Source and target attribution each use a full JDK with release 17,
annotation processing disabled and no class generation.

The [source fixture](../../../backends/forge-1.18.2-to-fabric-1.18.2/src/test/resources/forge1182)
illustrates the supported single-module grammar. The build pins Mojang-mapped
Forge 40.3.0, ForgeGradle 6, Java 17 and Gradle 8.8 on input. Output uses
Yarn 1.18.2+build.4, Loader 0.16.10, Fabric API 0.77.0+1.18.2, Loom 1.8.13
and the profile checksum for Gradle 8.10.2.

| Rule | Required evidence and result | Refuse the whole plan |
| --- | --- | --- |
| Build | Complete Groovy settings and build, official mappings, one Forge coordinate, unique group and version, literal matching properties and known wrapper | Additional plugins, repositories, dependencies or tasks, includes, Kotlin DSL, MixinGradle, access transformers, unknown properties or conflicting versions |
| Metadata | One literal javafml 40 mod with a license and matching version and ID. Carry its display fields into Fabric schema 1. Accept only reviewed mandatory, unordered, both-side Forge and Minecraft constraints. | Additional integrations or tables, placeholders, comments that JSON would discard, duplicate keys, mixin configuration, coremods, other loader descriptors or existing Fabric output |
| Entrypoints | Unique public concrete `@Mod` first, then explicit top-level subscribers in source path order. Only `Dist.CLIENT` subscribers get `ClientModInitializer`. | Missing or mismatched identity, unproven bus or side, client references from common code, subscriber constructors, nested classes or unsupported annotations |
| Registry | One bound vanilla item or stone block register with unique literal paths, direct vanilla constructor lambdas and one proven mod-bus attachment. Emit `net.minecraft.util.registry.Registry.register` in declaration order. Lazy supplier fields keep direct `.get()` reads. | Computed namespace or path, unsupported factory or settings, escaping handles, conditional or repeated attachment, aliasing the bus or mixing registries |
| Lifecycle and ticks | Event-independent common setup, server started, stopping and stopped callbacks, or one explicit START or END comparison against the subscribed client or server tick | Event escape, priority, cancellation policy, duplicate callback, undeclared phase, different receiver, extra branch or nested capture |
| Commands and interaction | Map the dispatcher to [command v1](https://maven.fabricmc.net/docs/fabric-api-0.77.0+1.18.2/net/fabricmc/fabric/api/command/v1/CommandRegistrationCallback.html). Right-click item and block observers return PASS. The [item callback](https://github.com/FabricMC/fabric/blob/1.18.2/fabric-events-interaction-v0/src/main/java/net/fabricmc/fabric/api/event/player/UseItemCallback.java) ignores the PASS value, so use its empty stack without a second hand read. | Unmapped command environment, event mutation, cancellation, early interaction return or unproven event getter |
| Client hooks | [Forge ClientRegistry](https://github.com/MinecraftForge/MinecraftForge/blob/1.18.x/src/main/java/net/minecraftforge/client/ClientRegistry.java) registration in client setup and direct renderer registration on the mod bus. On the Forge bus, map tooltip callbacks and post-overlay handlers guarded by `ElementType.ALL`. | Other setup work, foreign registration owner, partial HUD layers, missing guard, incompatible callback or distribution |

## Refusal and verification

Only resolved symbols and their exact source spans are eligible. Preserve
unrelated literals, comments, files and sibling locals. An edit containing
an ambiguous comment delimiter or a source with Unicode escapes is refused.
Registration argument lists stay in place and evaluate once in source order.
Reject unmatched Forge uses even if another class could resolve after import
removal. Both SDK checks must succeed.

One engine pass holds the entire plan in memory. Preview never publishes.
A refusal yields no changes, accepted matches or project writes. The pass
rechecks its inputs and output collision before publication. Each replacement
uses a reserved journal slot and a non-replacing hard link. Publication errors trigger rollback and
surface as I/O failures. A process crash can interrupt a multi-file publish.
The CLI may independently copy input and write reports.

The [JUnit suite](../../../backends/forge-1.18.2-to-fabric-1.18.2/src/test/kotlin/com/modporter/rules/forge1182tofabric1182/ForgeToFabric1182Test.kt)
uses synthetic SDKs and checks complete project snapshots on refusals.
On Linux, run `:backend-forge-to-fabric-1182:test` and the package gates.
Prepare the exact wrappers with the pinned dependency bootstrap, then run
the [smoke adapter](../../../backends/forge-1.18.2-to-fabric-1.18.2/validation/smoke_runner.py)
with `MODPORTER_GATE_JAVA_17_HOME` and an
isolated `GRADLE_USER_HOME`. Verify the remapped jar and both entrypoint groups.
The real-mod matrix must separately check source and target builds, registry
timing, callback order and results, client behavior, server restart, world
assertions and Strict diagnostics. Catalog checks confer no runtime acceptance.

## Static hardening and Linux handoff

**PENDING Linux JVM.** Run the component JUnit suite on a full JDK with
symlink, hard-link and atomic-move support. The synthetic SDKs exercise
source and target attribution. They provide no real-game compatibility evidence.
The release runner accepts a distribution ZIP, invokes its extracted launcher
with automatic SDK preparation, then verifies offline cache reuse. The receipt
identifies the original ZIP digest and mapping choice. Both ordered classpaths must be complete. Manifest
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
The ZIP prepares JDK 17 SDKs. The resolver retains the supplied lock path,
document, physical IDs and SHA-256 values. An explicitly named lock is
authoritative even when there is a sibling sdk.json. Each attribution checks
these bindings and the ordered classpath before compiling from verified copies.
The Fabric target uses Yarn.

Use a private, local workspace with all editors, watchers that write files
and other external writers stopped until cleanup finishes. The four publishers
take one nonblocking lease per physical root through rollback and cleanup.
Linux requires flock, procfs, renameat2 with RENAME_NOREPLACE, linkat and
secure directory streams. Windows uses a named semaphore and native file IDs.
Neither platform locks out arbitrary programs that ignore the lease. Directory
replacement stops recovery. Inspect retained journals before another run.

The CLI, engine and pipeline reject parent traversal and linked ancestors before
project discovery or preview copying. A custom lock needs the same mapping
files beside it as the ZIP cache. For Yarn supply the exact Yarn v2 and
intermediary v2 archives listed in mapping-pins.properties. For official
mappings supply Mojang's client.txt for the route version. The checks bind
the table bytes and Fabric game class names. Only the primary archive may
supply Minecraft classes. Test resources use synthetic pins on the JUnit
classpath only. Real archive verification and Windows qualification are pending.

Mapped member evidence pairs source and target accesses in traversal order
within each compilation unit. An inherited selection through a mapped receiver
requires a reviewed declaration. A changed order or signature blocks the port.
