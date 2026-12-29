# Fabric 1.20.1 to Forge 1.20.1

**EXPERIMENTAL.** The paired mapping implementation awaits Linux JVM, real SDK and native Strict verification.

The [component](../../../backends/fabric-1.20.1-to-forge-1.20.1/component.json) uses component API 1 (PROTOCOL_V1), pack `fabric1201-forge1201` revision 1. The existing settings loop includes `:backend-fabric-to-forge-1201` and the component generator writes `META-INF/services/com.modporter.rules.RulePackProvider`. The [pipeline inventory](../pipelines/fabric-1.20.1-to-forge-1.20.1.json) lists the directional implementations. Their eligibility depends on project-wide evidence, so no reversible name-pair contract is registered.

## Admission and refusal

The [test project](../../../backends/fabric-1.20.1-to-forge-1.20.1/src/test/resources/loom) shows the accepted Groovy grammar. The converter does not execute the source build or infer identities from filenames.

* Use one root, Java 17, `src/main/java` and `src/main/resources`. The profile binds Loom 1.8.13, Loader 0.16.10 and Gradle 8.10.2. The entire script must match the plugin, project version/group, optional archive name, dependency block and optional version expansion. Accept official Mojang mappings or paired Yarn 1.20.1+build.10. Reject unknown plugins or statements, catalogs, Kotlin DSL, additional source sets, conflicting properties, mismatched coordinates and unverified wrapper URLs or checksums.
* Require schema 1, a Forge-compatible id unchanged from the source, version backed by `mod_version`, name, license, exact game dependency, supported loader dependency and one main class. A separate client class is optional. Only the aggregate Fabric API dependency can accompany the reviewed API calls. Reject duplicate fields, unknown dependency modules, adapters, additional entrypoints, incompatible environments, unregistered Mixins, access wideners, nested jars, unsupported metadata or existing output descriptors.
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

## Paired Java namespaces

The ZIP recipe in `scripts/prepare_crossloader1201.py` exports isolated named
compile classpaths from Loom and ForgeGradle. It joins the Mojang client
ProGuard names to pinned Intermediary and Yarn v2 records by declaring class,
member kind, name and JVM descriptor. Only the explicit intersection is
eligible. An input referencing a missing row blocks the entire plan.

A manual `modporter.sdk-pair.v1` lock must list the same SHA-256 checked
`names.jar` on both classpaths. Its only entries under
`META-INF/modporter/1.20.1/` are `pair` (Yarn build, Yarn SDK SHA-256, Mojang
SDK SHA-256, one LF-terminated line each) and `names.tiny` (Tiny 2.0 with
`yarn` and `mojang` columns, class and member rows, descriptors in Yarn).
A reversed pair, duplicate source or destination, missing owner or mismatched
member descriptor is a refusal. The engine verifies the route and JAR hashes.

`shared/names1201` uses the Java 17 compiler tree API with annotation processing
disabled. Class imports, types, fields, calls, method references and overrides
are resolved before edits. The target source graph must also attribute. Explicit
static member imports need a single directly declared owner. Wildcards and
overloaded static imports are refused. An explicit Loom
official-mappings build needs no namespace change.

One root `<name>.mixins.json` may declare a required common JAVA_17 configuration
with a package and explicit classes. Its source set must exactly match the
attributed Mixin owners. Registration is carried between the Fabric descriptor
and a final Groovy `jar { manifest { attributes('MixinConfigs': 'demo.mixins.json') } }`
declaration. The shared pass supports one class literal or binary target,
descriptor-qualified Inject and Redirect methods, HEAD, RETURN, TAIL and
owner-qualified INVOKE or FIELD injection points. Bare selectors, plugins,
existing refmaps, explicit remap policies and unreviewed annotations block
conversion. Production refmap generation, reobfuscation and injection behavior
require independent Linux verification.

Run `:shared-names1201:test` and the backend tests on Linux before accepting
a candidate. The Java fixtures use synthetic SDKs and establish no game behavior.

## Transaction and verification

One project-scoped engine pass builds an invocation-local plan. Preview and apply independently inspect every input before publication. A rule refusal returns a file, line, rule and reason, with no accepted changes, writes, removals or directory creation. Successful publication stages sibling files, retains backups during replacement and removes the Fabric descriptor last. I/O errors use rollback and surface restoration failures. There is no filesystem-wide crash-atomicity guarantee.

The JUnit suite checks provider discovery, preview/apply parity, positive transformations and whole-tree identity on early and late refusals. The [component smoke runner](../../../backends/fabric-1.20.1-to-forge-1.20.1/validation/smoke_runner.py) uses a prepared `FABRIC1201_FORGE1201_SDK_LOCK` and adds a malformed Java file after both entrypoints in traversal order. It requires the packaged CLI to report a single scope refusal in preview and in-place apply, with no accepted changes and identical file hashes, directory entries and modification times. The positive control requires an unchanged producer, a clean conversion report and a built Forge JAR containing both classes and target descriptors.

Independently verify server boot, save/reopen, registration, payload behavior, client events, world gates and diagnostics under the [Strict procedure](../../BENCHMARKING.md).
