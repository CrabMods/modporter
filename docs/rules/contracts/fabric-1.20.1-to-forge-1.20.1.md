# Fabric 1.20.1 to Forge 1.20.1

**EXPERIMENTAL.** The packaged CLI converted the fixture and ForgeGradle built its reobfuscated JAR. Five tagged Fabric projects reached the layout guard and were refused without changing their source trees. Native runtime, Strict and reverse-route verification remain open.

The [component](../../../backends/fabric-1.20.1-to-forge-1.20.1/component.json) uses component API 1 (PROTOCOL_V1), pack `fabric1201-forge1201` revision 1. The existing settings loop includes `:backend-fabric-to-forge-1201` and the component generator writes `META-INF/services/com.modporter.rules.RulePackProvider`. The [pipeline inventory](../pipelines/fabric-1.20.1-to-forge-1.20.1.json) lists the directional implementations. Their eligibility depends on project-wide evidence, so no reversible name-pair contract is registered.

## Admission and refusal

The [test project](../../../backends/fabric-1.20.1-to-forge-1.20.1/src/test/resources/loom) shows the accepted Groovy grammar. The converter does not execute the source build or infer identities from filenames.

* Use one root, Java 17, `src/main/java` and `src/main/resources`. The profile binds Loom 1.8.13, Loader 0.16.10 and Gradle 8.10.2. The entire script must match the plugin, project version/group, optional archive name, dependency block and optional version expansion. Accept official Mojang mappings or the enumerated Yarn subset. Reject unknown plugins or statements, catalogs, Kotlin DSL, additional source sets, conflicting properties, mismatched coordinates and unverified wrapper URLs or checksums.
* Require schema 1, a Forge-compatible id unchanged from the source, version backed by `mod_version`, name, license, exact game dependency, supported loader dependency and one main class. A separate client class is optional. Only the aggregate Fabric API dependency can accompany the reviewed API calls. Reject duplicate fields, unknown dependency modules, adapters, additional entrypoints, incompatible environments, Mixins, access wideners, nested jars, unsupported metadata or existing output descriptors.
* Resolve entrypoints from exact paths, packages, class declarations, imported interfaces and method signatures. Require direct registrations and explicit owners. Reject ambiguous imports, shadowing fields, parameters or locals, generated-name collisions, nested types, unresolved platform references, unconsumed Fabric symbols, unsupported Yarn types or members and callback phases. A helper with no platform references is left byte-identical. JavaParser reparses each transformed unit and compares its comments.
* Inspect JSON files under `src/main/resources/data/`. Reject duplicate keys and `"fabric:load_conditions"`, `"forge:conditions"`, or `"conditions"` predicates at any depth, except vanilla 1.20.1 advancement criteria under `data/<namespace>/advancements/<path>.json` using `"trigger": "minecraft:inventory_changed"` with `"conditions": { "items": [ { "items": [ "<namespace>:<path>", ... ] } ] }` and explicit resource locations.

### Resource expansion in Groovy

Use at most one of `mod_id` and `modid`. Its value must match the descriptor. The aggregate Fabric API coordinate must reference the exact declared property (`fabric_version` or `fabric_api_version`) at the reviewed version `0.92.2+1.20.1`. Declaring both spellings is ambiguous even when the values agree. An explicit `org.gradle.configuration-cache=false` is preserved.

An empty root `repositories {}` block may appear between the project identity and dependencies. Any repository declaration still requires separate review. The following task declares the same version as its input and its only expansion value.

```groovy
processResources {
    inputs.property "version", project.version
    filesMatching("fabric.mod.json") {
        expand "version": project.version
    }
}
```

The input declaration is optional. The map key may be bare, single-quoted or double-quoted, with or without parentheses around the argument list. The target descriptor contains the verified version directly, so it needs no expansion task. A different owner, a second input, another target or an extra map entry vetoes the plan. The task cannot establish the plugin, loader, mapping or wrapper pins.

## Directional rules

| Source proof | Forge output |
| --- | --- |
| Pinned project and descriptor | ForgeGradle `[6.0,6.2)`, official 1.20.1 mappings, Forge 47.4.0, checksummed Gradle 8.8, `META-INF/mods.toml` and pack format 15 |
| Common initializer and optional separate client initializer | `@Mod` constructor and a physical-client-only mod-bus subscriber with enqueued client setup. Common registrations on the mod bus receive it through Forge 47.4's injected loading context. An existing `mpModBus` field blocks injection. |
| Inline server starting, started, stopping or stopped callback | Corresponding Forge server event and its server instance |
| Explicit START or END server/client tick | Game-bus tick listener guarded by the corresponding phase |
| Unconsumed default item registration with a unique literal key in the declared namespace | Mod-bus `RegisterEvent`, `ResourceLocation.fromNamespaceAndPath` and lazy item construction |
| Official names, empty buffer creation or direct send using typed method parameters | Fresh `FriendlyByteBuf` or direction-specific vanilla custom payload packet. Receivers, computed arguments and channel negotiation refuse. Peer interoperability remains unverified. |
| Literal client key mapping, three-argument tooltip callback | `RegisterKeyMappingsEvent` on the client mod bus and `ItemTooltipEvent` on the game bus |
| Single vanilla item append to a reviewed tab | `BuildCreativeModeTabContentsEvent` with a tab-key check |

Yarn coverage is restricted to the explicit registry, key, item, tab and literal tooltip shapes in `FabricApi.java` and callbacks that do not use mapped game parameters. No general Yarn remapper or SDK-derived equivalence is implied.

## Transaction and verification

One project-scoped engine pass builds an invocation-local plan. Preview and apply independently inspect every input before publication. A rule refusal returns a file, line, rule and reason, with no accepted changes, writes, removals or directory creation. Successful publication stages sibling files, retains backups during replacement and removes the Fabric descriptor last. I/O errors use rollback and surface restoration failures. There is no filesystem-wide crash-atomicity guarantee.

The JUnit suite checks provider discovery, preview/apply parity, positive transformations and whole-tree identity on early and late refusals. The [component smoke runner](../../../backends/fabric-1.20.1-to-forge-1.20.1/validation/smoke_runner.py) adds a malformed Java file after both entrypoints in traversal order. It requires the packaged CLI to report a single scope refusal in preview and in-place apply, with no accepted changes and identical file hashes, directory entries and modification times. The positive control requires an unchanged producer, a clean conversion report and a built Forge JAR containing both classes and target descriptors.

Independently verify server boot, save/reopen, registration, payload behavior, client events, world gates and diagnostics under the [Strict procedure](../../BENCHMARKING.md).
