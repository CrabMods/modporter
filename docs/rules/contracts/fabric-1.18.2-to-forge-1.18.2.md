# Fabric 1.18.2 to Forge 1.18.2

**EXPERIMENTAL. Linux JVM compilation, JUnit, source and converted builds, and the native matrix are pending the next VM stage.** This review establishes the intended source shapes only. No Strict, release, round-trip or reverse-route acceptance is claimed.

The [component](../../../backends/fabric-1.18.2-to-forge-1.18.2/component.json) uses component API 1, pack `fabric1182-forge1182` revision 1. The settings loop includes `:backend-fabric-to-forge-1182` from its manifest. The existing component generator writes the single provider to `META-INF/services/com.modporter.rules.RulePackProvider`. All [pipeline rules](../pipelines/fabric-1.18.2-to-forge-1.18.2.json) are direction-specific. No table key establishes a reversible rename.

## Admission

The [Loom fixture](../../../backends/fabric-1.18.2-to-forge-1.18.2/src/test/resources/loom) supplies a complete example. Use one Groovy root, Java 17 toolchain, Minecraft 1.18.2, Loom 1.8.13, Loader 0.16.10, Gradle 8.10.2 and official Mojang mappings or the narrow Yarn 1.18.2+build.4 subset. Fabric API calls require the aggregate 0.77.0+1.18.2 dependency in both build and descriptor. The full script, property bindings, settings and wrapper must match. Unknown plugins or closures, extra source sets, catalogs, mixed DSL, additional dependencies, duplicate keys, wrong versions and missing or mismatched wrapper checksums refuse.

`GradleDslParser` checks the original and rendered `build.gradle` and `settings.gradle` in Groovy mode. Each script must be balanced and every statement must match its immediate scope. Dependency order may vary. Comments, semicolons, closure parameters, conditional statements and extra calls are outside this grammar. The rendered scripts must bind the original root name, Forge plugin repository, toolchain, official mappings, Forge dependency and JAR reobfuscation task.

Require schema 1, one main entrypoint and at most one separate client entrypoint, an unchanged Forge-compatible id, name, license, build-backed version, exact game and supported loader requirements. Reject unsupported entrypoints, adapters, side-only environments, access wideners, Mixins, nested jars, individual API modules, unknown metadata, occupied outputs and missing source files. The only retired file is the parsed, validated source descriptor.

The IDs `minecraft`, `forge`, `fabric`, `fabricloader` and `java` are reserved. Inspect every JSON file under `src/main/resources/data/` before planning metadata changes. Reject malformed or duplicate keys, conditional recipe types and nested or namespaced `conditions` and `load_conditions` keys. This route has no verified predicate mappings. Plain data files pass through unchanged.

## Reviewed transformations

| Evidence | Output and boundary |
| --- | --- |
| Pinned Loom project and matching metadata | ForgeGradle `[6.0,6.2)`, Forge 40.3.0, Java 17, official mappings, checksummed Gradle 8.8, reobfuscation, `META-INF/mods.toml` and `pack.mcmeta` with resource format 8 and data format 9 |
| Exact path, package, public class, interface import and initializer signature | A new public `<Main>ForgeEntry` class in the same package owns `@Mod` and calls the original initializer once per Forge construction. The ordinary class keeps its implicit constructor. An occupied path, a conflicting type or a package equal to or nested under the generated class name blocks conversion. The client uses a physical-client-only mod-bus subscriber with enqueued `FMLClientSetupEvent` work. |
| Direct inline server starting, started, stopping or stopped callback | Corresponding Forge server event and its server instance |
| Explicit START or END server/client tick | Phase-filtered game-bus listener. Forge 40 server ticks obtain the current server from `ServerLifecycleHooks`. Client ticks use the client singleton. |
| Unconsumed `Registry.register(Registry.ITEM, …)`, unique literal key in this namespace and plain item properties | Capture the key and item once in order. Register the named item in a typed mod-bus `RegistryEvent.Register<Item>` listener. |
| Static final `FabricItemGroupBuilder.build` with a unique literal key and reviewed lazy vanilla stack icon | `CreativeModeTab` with the namespace and path label, `makeIcon()` and a proven field reference in the registered item's `tab` |
| Official names, empty buffer factory or direct outbound play send | Fresh `FriendlyByteBuf` or the matching vanilla custom payload packet. Capture arguments left to right before connection access. Accept exact parameters of the current method, unique local zero-argument static factories of the required type, or a direct empty buffer factory. Receivers, overload ambiguity and channel negotiation refuse. Peer interoperability is pending. |
| Literal client key registration and three-argument tooltip listener | Forge 40 `ClientRegistry.registerKeyBinding` during enqueued setup and game-bus `ItemTooltipEvent` with stack, flags and tooltip lines |

Yarn support covers the explicit item, group, icon, key and literal tooltip shapes, and lifecycle or tick callbacks that do not read mapped parameters. No general Yarn remapping is provided. JavaParser checks owners per compilation unit, rejects ambiguous declarations and generated-name collisions, and limits edits to original syntax ranges. It reparses the result and checks comment tokens and remaining retired symbols. Unrelated helpers remain byte-identical. Dynamic keys, shadowed owners, qualified platform accesses, unproven scopes and discarded comments veto the entire conversion.

## Transaction and pending checks

One project-scoped pass builds a fresh in-memory plan on every preview and apply. All files and target paths must pass inspection before any write, directory creation or removal. A semantic refusal returns the rule, project-relative location and reason with no accepted changes. Report paths use forward slashes. Inspection and publication errors omit raw filesystem exception text.

Publication exclusively creates `.modporter-1182.transaction` in the project root. It stages outputs there, repeats the inventory and checks file identities and bytes before and after moving each original into the journal. New names use hard links that fail on collision. The descriptor moves last, after another Java and data inventory. A changed input or publication failure triggers reverse recovery. The filesystem must supply stable file keys, hard links and same-filesystem atomic moves. The lock coordinates publishers but cannot stop arbitrary editors or guarantee filesystem-wide crash recovery.

After the final checks, a cleanup failure preserves the committed changes and reports the retained journal path in the Markdown cleanup warnings. Inspect retained files before resolving a stale journal. A new run never reuses it.

The [JUnit suite](../../../backends/fabric-1.18.2-to-forge-1.18.2/src/test/kotlin/com/modporter/rules/fabric1182toforge1182/FabricToForge1182Test.kt) compares bytes, timestamps and directories on preview and refusal. It also injects file swaps, late edits and cleanup failures. The [smoke runner](../../../backends/fabric-1.18.2-to-forge-1.18.2/validation/smoke_runner.py) requires an applied Markdown report and matching structured rule report. All 16 registered rules must have their expected fixture counts, including 14 active rules. Hidden edits, refusals, fallbacks, errors and skips block smoke. The runner checks the producer and a target JAR containing the dedicated Forge entry, original initializer, client hooks and checked descriptors. On Linux, compile the component, run JUnit, verify source compilation, then run the packaged conversion and target build. The [Strict matrix](../../BENCHMARKING.md) still needs independent server and client checks, item and tab registration, lifecycle order, key and tooltip behavior, payload interoperability, world save/reopen, content assertions and diagnostic comparisons.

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
