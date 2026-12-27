# Fabric 1.16.5 to Forge 1.16.5

**EXPERIMENTAL. Linux JVM compilation, JUnit, converted-mod build and matrix verification are pending the next VM stage.** There is no Strict, client, release or reverse-route acceptance.

The [component](../../../backends/fabric-1.16.5-to-forge-1.16.5/component.json) declares component API 1 (PROTOCOL_V1), pack `fabric1165-forge1165` revision 1. The manifest supplies the existing settings loop with `:backend-fabric-to-forge-1165` and the component generator with the sole provider for `META-INF/services/com.modporter.rules.RulePackProvider`. The [pipeline](../pipelines/fabric-1.16.5-to-forge-1.16.5.json) lists directional implementations. Each conversion needs project or expression evidence beyond a name pair. No reverse transformation follows from this review.

## Input contract

The [fixture](../../../backends/fabric-1.16.5-to-forge-1.16.5/src/test/resources/loom) defines the accepted single-project Groovy syntax. The rule reads source text without running Gradle.

* Require Java 8 source and target, Gradle 8.10.2 with checksum, Loom 1.8.13, Loader 0.16.10, Minecraft 1.16.5 and Yarn 1.16.5+build.10. Accept only the listed coordinates and the optional aggregate Fabric API 0.42.0+1.16. Reject extra plugins, catalogs, dependency substitutions, ambiguous properties, Kotlin DSL, other source sets and additional Groovy statements.
* Match schema 1 with an unchanged Forge-compatible id, explicit project version or proven version expansion, name, license, matching dependencies, one main class and at most one distinct client class. Reject duplicate fields, additional entrypoints, unsupported environments, adapters, modules, Mixins, access wideners, embedded jars, links and occupied outputs. Retire only the parsed root Fabric descriptor after successful publication.
* Match the declared package, path, class, imported initializer and exact no-argument method. Resolve each API owner through explicit imports in that compilation unit. Reject conflicting or shadowed names, wildcard and static imports on entrypoints, nested classes, generated-name collisions, intermediary references and unconsumed Fabric or Yarn nodes. Unrelated helpers and assets stay byte-identical. Reparse generated Java 8 and compare comment content, kind and multiplicity.

## Reviewed directional relationships

| Accepted source | Target and constraints |
| --- | --- |
| Pinned Loom project and metadata | Forge 36.2.42, Java 8 toolchain, MCP snapshot 20210309-1.16.5, javafml 36, `META-INF/mods.toml` and pack format 6. The generated build uses the [existing Forge 1.16.5 SDK recipe](../../../backends/forge-1.12.2-to-forge-1.16.5/validation/smoke_runner.py) with ForgeGradle 6.0.54 and checksummed Gradle 8.4. The shared native Forge profile still describes FG4 and Gradle 6.8.3. |
| Main and optional client initializer | `@Mod` constructor and physical-client-only mod-bus subscriber with work enqueued during `FMLClientSetupEvent`. |
| Inline server lifecycle and client/server ticks | Game bus. Fabric starting maps to `FMLServerAboutToStartEvent` before world loading. Started, stopping and stopped use the matching FML events. Ticks retain START or END. Allow a field increment, a declared no-argument action or printing that callback's instance. Other mapped member use refuses. |
| Direct `Registry.register(Registry.ITEM, …)` | Unique key in the mod namespace. Capture key and item once in order, then publish through a generic mod-bus `RegistryEvent.Register<Item>` listener. Reject consumed results, dynamic keys, other registries and unknown settings. |
| Item group | A static final `FabricItemGroupBuilder.build` with a reviewed vanilla icon becomes an `ItemGroup` with lazy `createIcon`. Allow a proven group field or an enumerated vanilla group on bare item settings. |
| Empty buffer factory or direct play send | `PacketBuffer` and vanilla `SCustomPayloadPlayPacket` or `CCustomPayloadPacket`. Prove each formal in the sending method, or accept a literal channel and a verified fresh-buffer factory. Capture arguments left to right before connection access. Receivers, negotiation and unknown payload producers refuse. Peer interoperability remains unverified. |
| Client keybind and tooltip | Register the literal key via `ClientRegistry` during client setup. Append one literal text component to `ItemTooltipEvent.getToolTip()` only when the receiver is the current lambda's third parameter. |

## Publication and verification

A single project-scoped pass plans all files in memory. Preview and apply each inspect the tree afresh. Any semantic refusal discards every planned edit and returns the rule, file, line and reason. No file or directory is created, removed or rewritten on refusal. Successful apply stages sibling files, retains backups through replacement and retires `fabric.mod.json` last. Publication I/O errors trigger rollback with restoration failures reported separately. Multiple filesystem operations cannot guarantee crash atomicity.

[JUnit](../../../backends/fabric-1.16.5-to-forge-1.16.5/src/test/kotlin/com/modporter/rules/fabric1165toforge1165/FabricToForge1165Test.kt) checks provider discovery, preview parity, direction-specific output, lexical scope and whole-tree bytes, directories and modification times on early and late refusal. The [component smoke](../../../backends/fabric-1.16.5-to-forge-1.16.5/validation/smoke_runner.py) requires a clean conversion report, unchanged producer and a built Java 8 target JAR with both entry classes and target descriptors. On Linux, confirm the pinned source API and compile both sides before testing registration, event timing, client isolation, packet direction, persistence and diagnostics under the [Strict procedure](../../BENCHMARKING.md).
