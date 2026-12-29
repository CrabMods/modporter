# Fabric 1.16.5 to Forge 1.16.5

**EXPERIMENTAL. Linux JVM compilation, JUnit, zero-lock `components.zip` smoke, P1.12 `KeyBinding` verification, and Forge 1.16.5 dedicated-server dual-boot checks are verified on Linux (pending final Windows Client Strict).** There is no Windows Client Strict, release, or reverse-route acceptance.

The [component](../../../backends/fabric-1.16.5-to-forge-1.16.5/component.json) declares component API 1 (PROTOCOL_V1), pack `fabric1165-forge1165` revision 1. The manifest supplies the existing settings loop with `:backend-fabric-to-forge-1165` and the component generator with the sole provider for `META-INF/services/com.modporter.rules.RulePackProvider`. The [pipeline](../pipelines/fabric-1.16.5-to-forge-1.16.5.json) lists directional implementations. Each conversion needs project or expression evidence beyond a name pair. No reverse transformation follows from this review.

## Input contract

The [fixture](../../../backends/fabric-1.16.5-to-forge-1.16.5/src/test/resources/loom) defines the accepted single-project Groovy syntax. The rule reads source text without running Gradle.

* Require Java 8 source and target, Gradle 8.10.2 with checksum, Loom 1.8.13, Loader 0.16.10, Minecraft 1.16.5 and Yarn 1.16.5+build.10. Accept only the listed coordinates and the optional aggregate Fabric API 0.42.0+1.16. Reject extra plugins, catalogs, dependency substitutions, ambiguous properties, Kotlin DSL, other source sets and additional Groovy statements.
* Match schema 1 with an unchanged Forge-compatible id, explicit project version or proven version expansion, name, license, matching dependencies, one main class and at most one distinct client class. Reject duplicate fields, additional entrypoints, unsupported environments, adapters, modules, Mixins, access wideners, embedded jars, links and occupied outputs. Retire only the parsed root Fabric descriptor after successful publication.
* Inspect every JSON object and array under `src/main/resources/data/`. No conditional resource translation is verified for this pair. Refuse condition fields (including `fabric:load_conditions` and Forge `conditions`), `forge:conditional` recipes, duplicate keys, malformed input and excessive nesting. Keep unconditional files byte-identical.
* Match the declared package, path, class, imported initializer and exact no-argument method. Resolve each API owner through explicit imports in that compilation unit. Reject conflicting or shadowed names, wildcard and static imports on entrypoints, nested classes, generated-name collisions, intermediary references and unconsumed Fabric or Yarn nodes. Unrelated helpers and assets stay byte-identical. Reparse generated Java 8 and compare comment content, kind and multiplicity.

## Reviewed directional relationships

| Accepted source | Target and constraints |
| --- | --- |
| Pinned Loom project and metadata | Forge 36.2.42, Java 8 toolchain, MCP snapshot 20210309-1.16.5, javafml 36, `META-INF/mods.toml` and pack format 6. The generated build uses the [existing Forge 1.16.5 SDK recipe](../../../backends/forge-1.12.2-to-forge-1.16.5/validation/smoke_runner.py) with ForgeGradle 6.0.54 and checksummed Gradle 8.4. The shared native Forge profile still describes FG4 and Gradle 6.8.3. |
| Main and optional client initializer | Generate a separate public `<Main>ForgeEntry` class in the main package. Its `@Mod` constructor creates one main instance and invokes `onInitialize()` once. Ordinary main construction and subclass construction do not register callbacks. Refuse generated-name collisions. The physical-client-only mod-bus subscriber enqueues work during `FMLClientSetupEvent`. |
| Inline server lifecycle and client/server ticks | Game bus. Fabric starting maps to `FMLServerAboutToStartEvent` before world loading. Started, stopping and stopped use the matching FML events. Ticks retain START or END. Allow a field increment, a declared no-argument action or printing that callback's instance. Other mapped member use refuses. |
| Direct `Registry.register(Registry.ITEM, …)` | Unique key in the mod namespace. Capture key and item once in order, then publish through a generic mod-bus `RegistryEvent.Register<Item>` listener. Reject consumed results, dynamic keys, other registries and unknown settings. |
| Item group | A static final `FabricItemGroupBuilder.build` with a reviewed vanilla icon becomes an `ItemGroup` with lazy `createIcon`. Allow a proven group field or an enumerated vanilla group on bare item settings. |
| Empty buffer factory or direct play send | `PacketBuffer` and vanilla `SCustomPayloadPlayPacket` or `CCustomPayloadPacket`. Prove each formal in the sending method, or accept a literal channel and a verified fresh-buffer factory. Capture arguments left to right before connection access. Receivers, negotiation and unknown payload producers refuse. Peer interoperability remains unverified. |
| Client tooltip | Append one literal text component to `ItemTooltipEvent.getToolTip()` only when the receiver is the current lambda's third parameter. |
| Client keybind | Direct `KeyBindingHelper.registerKeyBinding(new KeyBinding(translationKey, code, category))` using verified singular `net.minecraft.client.option.KeyBinding` in a client initializer becomes `net.minecraftforge.fml.client.registry.ClientRegistry.registerKeyBinding(new net.minecraft.client.settings.KeyBinding(translationKey, code, category))` (invoked inside `FMLClientSetupEvent` via `enqueueWork`). Plural `net.minecraft.client.options.KeyBinding`, server-side usage, non-literal or negative arguments, and `getBoundKeyOf` refuse with `f2f.1165.keybind`. |

### Verified keybind evidence (P1.12)

Verified on Linux against pinned upstream artifacts:

* `net.fabricmc:yarn:1.16.5+build.10:v2` (`yarn-1.16.5+build.10-v2.jar`, SHA-256 `9a7263629e5870f2788cc947f932b3d8d8606c29145babe1377b4c49796da615`), `mappings/mappings.tiny`: unique class row `c	net/minecraft/class_304	net/minecraft/client/option/KeyBinding` and constructor `m	(Ljava/lang/String;ILjava/lang/String;)V	<init>	<init>` (`translationKey`, `code`, `category`).
* `net.fabricmc.fabric-api:fabric-key-binding-api-v1:1.0.5+3cc0f0907d` (from `fabric-api:0.42.0+1.16`, SHA-256 `9777d4bb666c7629ad38f52c32afae6491d3ba4a155b1c2a4c783b3742f8cafc`): `public static net.minecraft.class_304 registerKeyBinding(net.minecraft.class_304)`.
* Forge `1.16.5-36.2.42` (`snapshot_20210309-1.16.5`): `public static synchronized void net.minecraftforge.fml.client.registry.ClientRegistry.registerKeyBinding(net.minecraft.client.settings.KeyBinding)` and `public net.minecraft.client.settings.KeyBinding(String, int, String)`.

## Publication and verification

A single project-scoped pass plans all files in memory. Preview and apply each inspect the tree afresh. A semantic refusal discards all planned edits and leaves the input untouched. Reports use slash-separated project-relative paths, including during preview on a copy. Filesystem error messages and path-bearing excerpts stay out of reports.

Apply exclusively creates `.modporter-fabric1165.lock` in the project root for staging and recovery. It rechecks the plan after staging, moves each reviewed original to a private backup, checks the captured identity and bytes, and publishes staged files with create-if-absent hard links. It retires `fabric.mod.json` last. A filesystem without file keys, atomic moves or hard links cannot complete publication. The lock coordinates publishers. Independent editors can still write, so detected drift aborts publication and triggers reverse recovery. Conflicting editor files and unrestored backups are preserved. Multiple filesystem operations cannot guarantee crash atomicity.

Once publication is committed, a cleanup failure keeps the change counts and accepted matches. A Markdown cleanup warning identifies the retained file under the transaction directory. Inspect any recovery files before clearing a retained lock.

[JUnit](../../../backends/fabric-1.16.5-to-forge-1.16.5/src/test/kotlin/com/modporter/rules/fabric1165toforge1165/FabricToForge1165Test.kt) covers provider discovery, preview parity, ordinary construction, lexical scope, disjoint report roots, resource refusals, publication drift and cleanup faults. The [component smoke](../../../backends/fabric-1.16.5-to-forge-1.16.5/validation/smoke_runner.py) requires matching registered rule IDs and exact fixture edit and acceptance counts in the applied JSON report. Layout and scope are refusal-only. Blocking outcomes, hidden changes and fallbacks fail the gate. The Markdown totals, producer identity and Java 8 JAR with the Forge entry, main, client and target descriptors are checked separately. On Linux, confirm the pinned source API and compile both sides before testing registration, event timing, client isolation, packet direction, persistence and diagnostics under the [Strict procedure](../../BENCHMARKING.md).
