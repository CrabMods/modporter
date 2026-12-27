# Fabric 1.18.2 to Forge 1.18.2

**EXPERIMENTAL. Linux JVM compilation, JUnit, source and converted builds, and the native matrix are pending the next VM stage.** This review establishes the intended source shapes only. No Strict, release, round-trip or reverse-route acceptance is claimed.

The [component](../../../backends/fabric-1.18.2-to-forge-1.18.2/component.json) uses PROTOCOL_V1 (component API 1), pack `fabric1182-forge1182` revision 1. The settings loop includes `:backend-fabric-to-forge-1182` from its manifest. The existing component generator writes the single provider to `META-INF/services/com.modporter.rules.RulePackProvider`. All [pipeline rules](../pipelines/fabric-1.18.2-to-forge-1.18.2.json) are direction-specific. No table key establishes a reversible rename.

## Admission

The [Loom fixture](../../../backends/fabric-1.18.2-to-forge-1.18.2/src/test/resources/loom) supplies a complete example. Use one Groovy root, Java 17 toolchain, Minecraft 1.18.2, Loom 1.8.13, Loader 0.16.10, Gradle 8.10.2 and official Mojang mappings or the narrow Yarn 1.18.2+build.4 subset. Fabric API calls require the aggregate 0.77.0+1.18.2 dependency in both build and descriptor. The full script, property bindings, settings and wrapper must match. Unknown plugins or closures, extra source sets, catalogs, mixed DSL, additional dependencies, duplicate keys, wrong versions and mismatched wrapper checksums refuse.

Require schema 1, one main entrypoint and at most one separate client entrypoint, an unchanged Forge-compatible id, name, license, build-backed version, exact game and supported loader requirements. Reject unsupported entrypoints, adapters, side-only environments, access wideners, Mixins, nested jars, individual API modules, unknown metadata, occupied outputs and missing source files. The only retired file is the parsed, validated source descriptor.

## Reviewed transformations

| Evidence | Output and boundary |
| --- | --- |
| Pinned Loom project and matching metadata | ForgeGradle `[6.0,6.2)`, Forge 40.3.0, Java 17, official mappings, checksummed Gradle 8.8, reobfuscation, `META-INF/mods.toml` and `pack.mcmeta` with resource format 8 and data format 9 |
| Exact path, package, public class, interface import and initializer signature | Common `@Mod` constructor or physical-client-only mod-bus subscriber with enqueued `FMLClientSetupEvent` work |
| Direct inline server starting, started, stopping or stopped callback | Corresponding Forge server event and its server instance |
| Explicit START or END server/client tick | Phase-filtered game-bus listener. Forge 40 server ticks obtain the current server from `ServerLifecycleHooks`. Client ticks use the client singleton. |
| Unconsumed `Registry.register(Registry.ITEM, …)`, unique literal key in this namespace and plain item properties | Capture the key and item once in order. Register the named item in a typed mod-bus `RegistryEvent.Register<Item>` listener. |
| Static final `FabricItemGroupBuilder.build` with a unique literal key and reviewed lazy vanilla stack icon | `CreativeModeTab` with the namespace and path label, `makeIcon()` and a proven field reference in the registered item's `tab` |
| Official names, empty buffer factory or direct outbound play send | Fresh `FriendlyByteBuf` or the matching vanilla custom payload packet. Capture arguments left to right before connection access. Accept exact parameters of the current method, unique local zero-argument static factories of the required type, or a direct empty buffer factory. Receivers, overload ambiguity and channel negotiation refuse. Peer interoperability is pending. |
| Literal client key registration and three-argument tooltip listener | Forge 40 `ClientRegistry.registerKeyBinding` during enqueued setup and game-bus `ItemTooltipEvent` with stack, flags and tooltip lines |

Yarn support covers the explicit item, group, icon, key and literal tooltip shapes, and lifecycle or tick callbacks that do not read mapped parameters. No general Yarn remapping is provided. JavaParser checks owners per compilation unit, rejects ambiguous declarations and generated-name collisions, and limits edits to original syntax ranges. It reparses the result and checks comment tokens and remaining retired symbols. Unrelated helpers remain byte-identical. Dynamic keys, shadowed owners, qualified platform accesses, unproven scopes and discarded comments veto the entire conversion.

## Transaction and pending checks

One project-scoped pass builds a fresh in-memory plan on every preview and apply. All files and target paths must pass inspection before any write, directory creation or removal. A semantic refusal returns the rule, location and reason with no accepted changes. Publication stages sibling files, retains backups, replaces existing files individually and retires the Fabric descriptor last. Commit I/O errors surface separately with rollback failures. Multi-file publication has no filesystem-wide crash guarantee.

The [JUnit suite](../../../backends/fabric-1.18.2-to-forge-1.18.2/src/test/kotlin/com/modporter/rules/fabric1182toforge1182/FabricToForge1182Test.kt) compares bytes, timestamps and directories on preview and refusal. The [smoke runner](../../../backends/fabric-1.18.2-to-forge-1.18.2/validation/smoke_runner.py) requires an applied report, matching producer and a built target JAR with both entrypoints and the checked descriptors. On Linux, compile the component, run JUnit, verify source compilation, then run the packaged conversion and target build. The [Strict matrix](../../BENCHMARKING.md) still needs independent server and client checks, item and tab registration, lifecycle order, key and tooltip behavior, payload interoperability, world save/reopen, content assertions and diagnostic comparisons.
