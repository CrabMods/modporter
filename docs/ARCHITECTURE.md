# ModPorter architecture

ModPorter migrates source projects along explicit loader/Minecraft version
routes. It produces a basis for developer review. Transformations are rule-based;
no language-model service participates in the registered execution path.

## Source layout

    src/                                          CLI, route registry, planner, executor and provider API
    backends/
      forge-1.20.1-to-neoforge-1.21.1/              Forge-to-NeoForge rules, mappings and support templates
      neoforge-1.21.1-to-neoforge-26.1.2/           NeoForge version rules, templates and target validation

Backend directory names match the route IDs in `routes/migrations.json`.
Each name identifies both the source and target. The host's
`core/pipeline` runs the ordered passes that the selected backend supplies.

| Data | Responsibility |
| --- | --- |
| `src/main/resources/platforms/profiles.json` | Java, loader, mapping mode, build and resource settings |
| `src/main/resources/routes/migrations.json` | Directed source/target edges, status, aliases, validation profile |
| `src/main/resources/rules/packs.json` | Rule-pack revision, exact applicability, mapping namespace |
| `backends/forge-1.20.1-to-neoforge-1.21.1/src/main/resources/mappings/forge2neo/` | Existing accepted mapping data, scoped to the old route |
| Local `--port-catalog` | Exact generated dependency artifacts, provenance and receipt hashes |
| Kotlin rule implementations | Semantic analysis, source rewriting and explicit refusal |

Descriptors select semantic code. They do not turn structured migrations into
unrestricted text replacement. The CLI contains no transformation rules.
The planner does not inspect ASTs or resolve dependencies. The generic pipeline
owns ordering and lifetime, not Minecraft version constants.

## Coordinates and profiles

`PlatformCoordinate` is a loader plus an exact Minecraft release identifier,
for example `neoforge@1.21.1` or `neoforge@26.1.2`. Game versions are opaque
identifiers, not floating-point numbers or assumed `1.x.y` values. Minecraft and
loader versions remain separate fields.

`PlatformProfile` owns the target toolchain and resource configuration. A profile
is not an acceptance claim: the 26.1.2 profile pins Java 25, unobfuscated names,
NeoForge 26.1.2.126, ModDevGradle 2.0.148, Gradle 9.2.1 and its distribution
checksum. Resource/data formats retain both major and minor components. The
route stays marked `EXPERIMENTAL` on the CLI while single-invocation chained
execution remains future work.

`ProjectInspector` reads static build/property/import evidence without evaluating
Gradle. Import-only projects need an explicit source version. Explicit `--from`
may fill missing evidence, but contradicting evidence is refused. Multi-loader
builds are listed per module; execution requires selecting one loader module
with `--src`. Both author-written and ModPorter-generated sources are accepted;
a tool marker is not required. Build loader facts take priority over compatibility
shim imports in generated projects.

## Route planning and execution

The current registered routes are:

| Source | Target | Status |
| --- | --- | --- |
| `forge@1.20.1` | `neoforge@1.21.1` | AVAILABLE |
| `neoforge@1.21.1` | `neoforge@26.1.2` | EXPERIMENTAL |

`plan` can show planned or experimental edges, without modifying a project.
`port` and `analyze` require `--experimental` for experimental routes; planned
routes never execute. Graph search considers registered edges only and prefers executable
paths. A path being present does not prove composition: the current executor
accepts one registered enabled edge, and refuses multi-edge execution until
an intermediate-artifact executor and separate composition gates are added.

`MigrationContext` binds the route to exact source/target profiles and detection
evidence. Rule packs reject mismatched endpoints before creating passes. The
pipeline supplies that context to version-aware applicability checks, while
preserving existing `ProjectScopedPass` and `PlannedChangesAwarePass` contracts.
Reports record the route, profile, rule-pack revisions, and source evidence.
A named validation profile describes a separate native gate, not a passing test.

`port` and `analyze` accept `--rule-report <file.json>` for per-rule changes,
accepted matches, fallbacks, and unresolved source contracts. A defined
fallback is selected during analysis and applied during conversion. Strict
acceptance still checks unresolved contracts and the resulting artifact.

## Adding a migration route

1. Define any new endpoint profiles in `platforms/profiles.json`.
2. Register a directed edge in `routes/migrations.json` and its exact
   source/target rule-pack descriptors in `rules/packs.json`. Give the edge a
   validation profile and a status that reflects its acceptance.
3. Put the route's implementation under `backends/<route-id>/`. Implement
   `RulePackProvider` for each new pack and list its public no-argument
   implementation in `META-INF/services/com.modporter.rules.RulePackProvider`.
   The provider ID matches the descriptor ID. The engine uses the route's
   pack order and each provider's passes through the shared pipeline.
4. If a provider needs isolated parser dependencies, include its Gradle
   module in `settings.gradle.kts` and bundle its shaded artifact as a
   runtime dependency of the app. Check provider loading in the assembled
   app and validate the new route against its exact artifacts.

## Frontend isolation and semantic source facts

The Forge backend's `api-surfaces.json` lists source files relative to its
backend directory.

Both routes use the same `RulePackProvider` lookup. The root Gradle
project includes the Forge 1.20.1 backend's source and resources in its
main source set, so it uses JavaParser 3.26.4 and can supply the legacy
API. The NeoForge 26.1.2 backend shades JavaParser 3.28.2, Javassist and
Guava into private packages in its own Gradle module. The fat JAR merges
the provider records. The 26.1.2 route also recognizes selected generated
1.21.1 helpers by matching the exact originals from the first route.

The NeoForge classpath producer runs before build/source changes. It resolves
the actual source Gradle classpath, including builtBy producers, with the source
JDK. Source Java files and every classpath JAR are hash-bound in a current
inventory. Project-owned SDK outputs are preserved before the target build can
replace them. JavaParser source type solvers carry the same symbol resolver as
the direct source parser, including helper methods in other source files.

Java rules resolve owners against that original classpath, plan changes before
writes, print and reparse with the target frontend, and require structural AST
equality. Variable type projections notify the owning declaration rather than
relying on changes to lexical phantom nodes. Unsupported ownership or printing
contracts fail before any Java file in that pass is written.

Initial 26.1.2 families include SDK/build migration, type and method deltas, NBT
getter defaults, registry property identifiers, item model definitions, and
source callback bridges for single numeric predicates and item tints. Predicate
ordering outside that supported shape is refused. Callback/lifecycle rendering
changes carry MEDIUM confidence and need dedicated native visual evidence.

The backend separates declarative API/dependency pins from semantic transports.
`api-types.json` contains owner/signature-bound substitutions;
`dependencies.json` contains exact upstream target coordinates and evidence URLs;
`api-surfaces.json` lists external published library API surfaces and gates library
interop helpers so project-owned classes are never matched as external dependencies.
General AST and structural passes inspect project types, annotations, call sites,
and generated datagen assets uniformly across mods without target-mod branches.
Explicit local candidates are verified through the host catalog. The build
transport preserves dependency configurations and non-transitive candidate pins.
Unknown dependencies remain active and require target closure before acceptance.

Semantic families handle item interactions, append-only tooltip consumers,
NBT/container serialization, deferred recipe-provider construction, registry
lookup transport through project helpers, resource-backed model generation,
material repair components, transactional item-handler consumers, and immutable
block-outline extraction. These implementations reject unsupported ownership,
escaping mutable state, and evaluation-order shapes. Generated helper templates
belong to this exact version edge and compile against its pinned SDK. JVM and
SDK probes establish those contracts; native strict gates establish runtime
acceptance separately.

The Gradle 9 edge transports the reviewed public `ensure` command to the
process-provider API and retains its exit-status check. Supported client-only
void callbacks use explicit side dispatch; client tooltip overrides delegate
to their inherited implementation on a dedicated server. Unsupported member
stripping shapes are refused. Target dependency data can remove a duplicate
runtime edge when the owning mod bundles the same dependency, while preserving
compile-only dependencies and each declaration's configuration.

Archive rules normalize literal root version labels, exclude the datagen cache,
and package the licenses of generated support sources. A following provenance
pass retains the previous port record and notice, identifies the current tool
JAR, and records hashes for this edge's generated support files. The upstream
license stays unchanged. These records identify production inputs and outputs;
strict runtime receipts remain separate and bind the exact final JAR.

The standalone `backends/neoforge-1.21.1-to-neoforge-26.1.2/validation` project owns this target's
native adapter. Its three native exact-JAR lanes (`server`, `gametest`, and
`client` saved-world quick-load) load staged, hash-pinned candidate JARs and
verify server readiness, save-after-stop, project GameTests, world loading,
datagen equivalence against 1.21.1 outputs, and log cleanliness. Known log
conditions come from an independently stopped SDK baseline without the target
mod, with exact messages restricted to the verified lane. All 11 benchmark
targets pass all three native lanes on `0.5.1`.

## Existing route compatibility

`Forge2NeoPipeline` and `PipelineRegistry` are compatibility facades for current
API callers and benchmark runners. `forge2neo` is a deprecated alias for the exact
old route; it never selects a newer target. Old import-detected CLI calls retain
that route and print the explicit replacement command. Version-oriented calls
require `--to`, and may use `--from auto` when source facts are unambiguous.

`Forge1201ToNeo1211Rules` preserves the accepted assembly and shared lifetime:

1. Dependency/source inventory prepass.
2. Legacy source contracts.
3. Ordered text rules.
4. AST rules.
5. Structural transformations.
6. Build migration, sharing the prepass build instance.
7. Resource migration.

The existing large implementations remain at their stable package paths to
preserve tests and internal contracts. They are not a generic 26.x rule library.
Build/resource entry points explicitly reject other targets. New rule packs
must live under `rules/` with exact descriptors; reusable families can be extracted
from the old implementation with their source/refusal tests, rather than copying
its complete pipeline or silently broadening applicability.

## Dependency resolution and our generated ports

Upstream mappings and ModPorter candidates have separate catalogs. Online lookup
uses the target coordinate and checks each returned artifact's loader and game
version. A mapping catalog for another target is refused.

An explicit `--port-catalog` supplies our generated ports when the target upstream
artifact is absent. Each entry pins an exact source module and target platform,
a local Maven coordinate, a JAR hash, source revision, upstream URL, license,
package ownership, and a validation-receipt hash. Pins are checked before project
copying and again during resolution. Missing or changed selected pins stop the
operation. No online fallback replaces a broken pin.

Candidate source-graph decisions bind the candidate entry into dependency
preparation receipts. Declaring configurations and candidate transitivity are
preserved. Neighboring artifact names and another target version cannot inherit
a pin. The generated report identifies candidate provenance. See
[PORT_CANDIDATES.md](PORT_CANDIDATES.md) for the local schema and workflow.

## Validation and next extension

Architecture tests cover source conflicts, multi-module refusal, graph cycles,
planned-route refusal, rule scoping, context propagation, legacy/output parity,
and candidate integrity/configuration handling. The normal JVM/build/TestKit
checks remain the canonical build gate. The frozen 0.4.0 strict record remains
historical evidence for its exact tool bytes; architecture tests do not refresh it.

Both routes passed all 11 strict benchmark targets on `0.5.1` (`main`):
`forge@1.20.1 -> neoforge@1.21.1` (274 required GameTests including 60/60 native
Create GameTests) and `neoforge@1.21.1 -> neoforge@26.1.2` (3-lane exact-JAR
`server`, `gametest`, and `client` receipts plus two-hop chaining validated
end-to-end on ConstructionWand). Automatic multi-edge composition inside a
single `port` invocation and target-dependency publication for private or
restricted third-party assets remain separate work.
