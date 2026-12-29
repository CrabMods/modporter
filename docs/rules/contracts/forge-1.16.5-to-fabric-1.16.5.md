# Forge 1.16.5 to Fabric 1.16.5

**EXPERIMENTAL | PROTOCOL_V1 | Native runtime acceptance pending.**

The [component](../../../backends/forge-1.16.5-to-fabric-1.16.5/component.json)
owns the forward edge and pack revision 1. Root settings include the module
from its manifest. The backend resource task generates
`META-INF/services/com.modporter.rules.RulePackProvider` from the provider map.
The [inventory](../pipelines/forge-1.16.5-to-fabric-1.16.5.json) declares
hand-written rules. Their guards depend on whole-project evidence. No inverse
or round trip has been accepted.

## Required input

Run the component ZIP with `--experimental`. On first use it prepares the
named Forge and Fabric SDKs and their ordered classpaths using JDKs 8 and 17.
An offline run requires an intact prepared cache.

For development, `--sdk-lock` optionally supplies a route-bound
`modporter.sdk-pair.v1` lock with both named jars and all compile dependencies,
including Loader and the named Fabric API modules.
The backend runs on a full JDK 17 and attributes both projects with Java 8
language and library constraints. It disables annotation processing and
does not emit class files. A missing owner on either side blocks the plan.

The [fixture](../../../backends/forge-1.16.5-to-fabric-1.16.5/src/test/resources/forge1165)
shows the accepted single-module layout and literal build grammar. The source
uses Forge 36.2.42, ForgeGradle 4.1, snapshot 20210309-1.16.5 and Gradle 6.8.3.
The target pins Yarn 1.16.5+build.10, Loader 0.16.10, Fabric API 0.42.0+1.16,
Loom 1.8.13 and Gradle 8.10.2. The target build runs on JDK 17 and emits Java 8
bytecode. The [pinned Yarn v2 archive](https://maven.fabricmc.net/net/fabricmc/yarn/1.16.5+build.10/yarn-1.16.5+build.10-v2.jar)
maps class_304 to `net.minecraft.client.option.KeyBinding`. The smoke runner
checks that owner in the target SDK before the first migration.

## Reviewed direction-specific decisions

| Surface | Accepted | Refuse the whole project |
| --- | --- | --- |
| Build | Shared Groovy parser with exact block owners, statement order and tokens, official Forge 1.16.5 MDK blocks (`ForgeGradle` 3/4.1/5.1/6.0, optional `settings.gradle`, `runs`, `jar`, `processResources`, Java 8, Gradle 4.9–8.x wrapper) with verbatim comment preservation and `official:1.16.5` allowed only when 0 `net.minecraft.*` symbols require remapping | Extra plugins, unknown tasks, third-party repositories, MixinGradle, `mixin.*` run properties, access transformers, `apply from:`, dependency overrides, computed versions, inline block comments inside statements, duplicate keys, other modules or DSL |
| Resources | One javafml 36 mod with matching literal or proven `processResources` / `${file.jarVersion}` metadata, optional URLs/credits/`logoFile`, verbatim TOML comment preservation under `custom`, `side="CLIENT"` mapped to `"environment": "client"` only with attributed client subscribers, an inert mod entrypoint, no common subscribers and no server data, and vanilla `loot_tables`/`advancements` nested `"conditions"` | Unbound templating, unknown keys or tables, integration dependencies, ordering, mixed or conflicting side constraints, unreferenced root PNGs, coremods, mixins, access transformers, malformed/duplicate JSON, Forge load conditions or recipe `"conditions"`, conflicting descriptors |
| Entrypoints | One public concrete `@Mod` initializes first, optionally lowering a direct `FMLCommonSetupEvent` `this::setup` mod-bus listener with an unused event parameter into `onInitialize()`. Each explicit class subscriber becomes a common or client initializer according to its bus and distribution. | Missing or conflicting ownership, ambiguous ordering, extra subscriber constructors, used `FMLCommonSetupEvent` parameters, priorities, client symbols in common code, direct calls to removed handlers, existing overloads of the generated initializer |
| Registries | One private vanilla item or block deferred register. Unique literal paths, default item settings or rock block settings, direct factories, one exact mod-bus binding. Register in declaration order during initialization. Keep direct handle reads through a supplier. | Computed keys or factories, effectful constant receivers, aliases, escaped handles, repeated or conditional binding, interleaved initialization |
| Common callbacks | FML server started, stopping and stopped, explicit start or end tick guards, v1 command dispatcher with an unused inferred Brigadier context and observational right-click block or item events. Return PASS after the interaction body. | Other phases, multiple listeners for one callback, event escapes, cancellation, early interaction returns, unmapped getters or command environment conversion |
| Client callbacks | Client tick phases and tooltip lines on the Forge bus. Direct registration of static final key fields in client setup on the mod bus. Map consuming `isPressed()` to `wasPressed()` and held `isKeyDown()` to `isPressed()`. | Wrong side or bus, unregistered fields, key aliases, computed key constructors or nested event captures |
| Ownership | Resolve imports, type references, fields and parameters with compiler symbols. Rewrite bounded source ranges and retain unrelated methods, strings, comments and files. | Missing or shadowed SDK ownership, unsupported Forge uses including capabilities and SimpleChannel, wildcard or static imports, generated-name capture, overlapping ranges or comments inside a replaced span |

A single numeric exact version or interval must include Minecraft 1.16.5
or both the declared Forge version and the configured Forge SDK version,
as applicable. An explicit archive name is preserved independently of the
settings project name. Duplicate archive declarations are refused.

The project ID comes from the input. Source metadata, annotation values and
registry namespaces must agree. Literal build files or TOML containing comments
outside the accepted grammar are refused to avoid losing text. Java files are
never removed by name. Only the validated, converted Forge descriptor is retired.

## Publication and verification boundary

A single engine pass plans every edit in memory. Preview never publishes.
Apply rebuilds the plan, attributes the entire target, then rechecks its inputs.
Every rule refusal returns no changes, accepted matches or files written.
The publisher verifies source identity and text, captures each original by
atomic move into a private project journal and installs staged files by
no-clobber hard link. It retires the Forge descriptor last. A failed operation
rolls back transaction-owned files and reports an error. If another writer
owns a destination, the publisher preserves the competing edit and retains
the journal for recovery. The filesystem must support file keys, hard links
and atomic moves. A process crash can interrupt a multi-file update. The CLI separately owns output
copying and report creation.

**Journal cleanup is incomplete by design.** After publication or a clean
rollback, the backend moves the whole journal to a fresh
`.modporter-retired-*` name in the project root without replacing an entry.
Even a verified directory handle cannot condition an unlink on the file key.
The backend therefore leaves the journal intact and reports the directory in
a warning or a suppressed rollback diagnostic. Check the journal before sharing
the project. It contains original source bytes and may contain hard links to
live project files. Do not edit those links. Inspect and remove the journal
only after excluding other writers and confirming recovery is unnecessary.

**P1-W1 remains open.** Windows JDKs that return a null NIO `fileKey()` for
files or directories cannot establish publication identity. This backend
fails closed pending shared Windows identity support.

JUnit uses separate synthetic SDK jars. Negative controls compare the full
project tree, contents, file identity and modification times after both preview
and apply. The synthetic SDKs cannot establish real loader compatibility.

For the Linux stage run `:backend-forge-to-fabric-1165:test`, package the
component ZIP and exercise the registered smoke runner with `--distribution`,
`--route`, `--work` and `--result`. Use an isolated `GRADLE_USER_HOME` and the
pinned dependency bootstrap with the exact project wrappers. Check cold
preparation and offline reuse without a supplied lock. The smoke checks the generated remapped jar,
descriptor, entrypoint classes and structured rule counts. A separate
in-place negative case verifies that an initializer overload conflict leaves
the file tree and applied counts unchanged. Verify source and target builds, registration
timing, interactions, callback order, key consumption, server restart, client
behavior and Strict diagnostics independently in the real-mod matrix.
