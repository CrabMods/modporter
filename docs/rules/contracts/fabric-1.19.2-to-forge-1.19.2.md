# Fabric 1.19.2 to Forge 1.19.2

**EXPERIMENTAL. Linux JVM compilation, JUnit, the converted-mod build and the runtime matrix are pending the next VM stage.** This review establishes no Strict, release, client or reverse-route acceptance.

The [component](../../../backends/fabric-1.19.2-to-forge-1.19.2/component.json) declares API 1 (PROTOCOL_V1) and pack `fabric1192-forge1192` revision 1. The settings loop includes `:backend-fabric-to-forge-1192` from that declaration. The backend convention generates `META-INF/services/com.modporter.rules.RulePackProvider` from the provider map. The [pipeline](../pipelines/fabric-1.19.2-to-forge-1.19.2.json) lists the implementations. Every relationship below is directional. Loader lifecycle, side and registration timing require a separate reverse review.

## Project admission

The [fixture](../../../backends/fabric-1.19.2-to-forge-1.19.2/src/test/resources/loom) defines the supported single-project Groovy syntax. Require Java 17, Minecraft 1.19.2, Loader 0.16.10, Loom 1.8.13, checksummed Gradle 8.10.2 and official mappings or Yarn 1.19.2+build.28. The optional aggregate Fabric API must be 0.77.0+1.19.2. Check the entire plugin, settings, properties and dependency declarations, including any archive binding and resource expansion. Refuse additional plugins, sources, build logic, catalogs, composed expressions, unknown dependencies and conflicting versions.

Require Fabric schema 1, one common class, at most one distinct client class, a Forge-compatible id, name, license, a version bound to the build, and exact game and compatible loader dependencies. Reject duplicate keys, unsupported Fabric modules, adapters, extra entrypoints, side restrictions, Mixins, access wideners, nested jars and occupied targets. Copy the id and escaped metadata into JavaFML, bound to Minecraft [1.19.2] and Forge [43.5.0,44). Write resource pack format 9. The target build uses ForgeGradle [6.0,6.2), official mappings, Forge 43.5.0, Java 17 and checksummed Gradle 8.8.

The mod id cannot be `minecraft`, `forge`, `java`, `fabric` or `fabricloader`. Inspect every JSON document under `src/main/resources/data/` before planning descriptor retirement. Reject malformed documents, duplicate keys and conditional keys at any depth, including `fabric:load_conditions` and `conditions`. No resource predicate mapping has been verified for this route. The conservative check also excludes vanilla data that uses a `conditions` key. Text values and files under `assets/` do not trigger this check.

## Reviewed Java relationships

| Proven source shape | Forge 43 output and limits |
| --- | --- |
| Exact descriptor path, class, imported initializer and public no-argument method | Generate a sibling class named by appending `ForgeEntrypoint` to the main class. Its `@Mod` constructor constructs the original class and calls `onInitialize()` once. Ordinary construction and subclass construction install no listeners. Refuse collisions. A separate physical-client subscriber on the mod bus enqueues client initialization during setup. |
| Inline server starting, started, stopping and stopped callbacks | Corresponding server lifecycle events on the game bus. Bind the server inside the listener. |
| Start or end tick on the matching side | Phase-guarded server or client tick event. World ticks, nested callbacks and phased registrations refuse. |
| Direct, unconsumed `Registry.register(Registry.ITEM, …)` with a unique literal key in the mod namespace and bare item construction | Evaluate the id and item once in order. A mod-bus RegisterEvent supplies the captured value for ForgeRegistries.Keys.ITEMS. Reject consumed registrations, dynamic keys and unsupported item settings. |
| Static final FabricItemGroupBuilder.build with a literal id and a vanilla icon supplier | CreativeModeTab with the namespace and path in its label and lazy makeIcon. Assign a proven custom or enumerated vanilla tab through Item.Properties.tab. The 1.19.2 source uses item settings for membership. |
| Fresh PacketByteBufs buffer and direct sends in Mojang-named methods | FriendlyByteBuf and direction-specific vanilla custom payload packets. Capture typed parameters, unambiguous local static factories or an inline buffer once, left to right, before resolving the connection. Reject receivers, negotiation, ambiguous factories, other scopes and unknown arguments. Peer compatibility remains unverified. |
| Unconsumed literal key mapping and three-argument tooltip callback | RegisterKeyMappingsEvent on the client mod bus and ItemTooltipEvent on the game bus. Dynamic key construction and unknown signatures refuse. |

Yarn support covers only the enumerated item, group, key, literal tooltip and unused mapped callback arguments. JavaParser checks explicit ownership, initializer shape, local declarations and generated names in each unit. Callback bindings are local to one listener. Reparse generated units and compare the ordered comment tokens. Unrelated helper units remain byte-identical. Unknown loader references, shadowed owners, conflicting declarations and lost comments veto the project.

## Publication and evidence

One project-scoped pass plans every output in memory. Preview and apply independently examine every source and recheck the inputs and output paths. A semantic refusal reports its rule, project-relative slash path, line and reason with zero accepted edits and no filesystem mutation. Reports omit filesystem exception text and preview workspace paths.

Publication requires stable file keys, same-filesystem atomic moves and hard links. An exclusive project directory, `.modporter-f2f-1192/`, holds staging files and recoverable originals outside the resource tree. Revalidate the plan after staging. Check each original's identity and bytes immediately before moving it and again at its backup name. Publish without overwriting a racing save. Retire the Fabric descriptor last. On drift or publication failure, roll back and report any originals that could not be restored. The lock coordinates participating writers. Multiple files cannot be published as one crash-atomic filesystem operation.

After publication checks pass, cleanup failures retain the committed change counts and produce a cleanup warning in the pass notes and Markdown report. The warning identifies the retained file for recovery. Never reuse an existing transaction directory.

The [JUnit suite](../../../backends/fabric-1.19.2-to-forge-1.19.2/src/test/kotlin/com/modporter/rules/fabric1192toforge1192/FabricToForge1192Test.kt) covers conversion, refusal, reports, concurrent saves and cleanup faults. The [smoke runner](../../../backends/fabric-1.19.2-to-forge-1.19.2/validation/smoke_runner.py) requires positive per-rule evidence and a built target jar. It reads the class-level runtime annotations, checks the bridge and client ids against the descriptor, and requires a client-only subscription on the mod bus. The [Python controls](../../../backends/fabric-1.19.2-to-forge-1.19.2/validation/test_smoke_runner.py) use synthetic class files. The Linux stage must still compile the backend, run the tests and exercise the converted fixture and real mods. Check server boot, registration, world save and reopen, packet peers, client input, creative tabs, tooltips and diagnostics under the [Strict procedure](../../BENCHMARKING.md).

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
The source Loom declaration and pinned properties select official or Yarn
mappings. For standalone ZIP cache preparation specify `--mappings official`
or `--mappings yarn`. Each namespace has its own cache.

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
