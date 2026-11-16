# ModPorter architecture

ModPorter migrates source projects along explicit loader/Minecraft version
routes. It produces a basis for developer review. Transformations are rule-based;
no language-model service participates in the registered execution path.

## Layers

```text
cli/                     inspect, routes, plan, port, analyze, validate
platforms/               exact coordinates, static project facts, profiles
routes/                  route graph, planning, context, execution
rules/                   applicability descriptors and Kotlin factory bindings
rules/legacy/            accepted Forge 1.20.1 -> NeoForge 1.21.1 assembly
core/pipeline/           ordered pass execution, project lifetime, results
core/transforms/         existing version-scoped semantic implementations
resources/               existing version-scoped resource implementations
dependencies/            explicit generated-port pins and integrity checks
report/                  transformation findings and route provenance
```

Configuration and implementation are separate:

| Data | Responsibility |
| --- | --- |
| `src/main/resources/platforms/profiles.json` | Java, loader, mapping mode, build and resource settings |
| `src/main/resources/routes/migrations.json` | Directed source/target edges, status, aliases, validation profile |
| `src/main/resources/rules/packs.json` | Rule-pack revision, exact applicability, mapping namespace |
| `src/main/resources/mappings/forge2neo/` | Existing accepted mapping data, scoped to the old route |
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
is not an implementation claim: the 26.1.2 profile records Java 25 and unobfuscated
names, but intentionally has no guessed SDK/plugin lock. The route remains
`PLANNED` until its rules and target validation adapter exist.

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
| `neoforge@1.21.1` | `neoforge@26.1.2` | PLANNED |

`plan` can show planned edges, without modifying a project. `port` and `analyze`
refuse them. Graph search considers registered edges only and prefers executable
paths. A path being present does not prove composition: the current executor
accepts one registered available edge, and refuses multi-edge execution until
an intermediate-artifact executor and separate composition gates are added.

`MigrationContext` binds the route to exact source/target profiles and detection
evidence. Rule packs reject mismatched endpoints before creating passes. The
pipeline supplies that context to version-aware applicability checks, while
preserving existing `ProjectScopedPass` and `PlannedChangesAwarePass` contracts.
Reports record the route, profile, rule-pack revisions, and source evidence.
A named validation profile describes a separate native gate, not a passing test.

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

The next implementation task is the 1.21.1 -> 26.1.2 rule pack: prove Java 25
parser support, pin the target SDK/toolchain, implement API/resource deltas, and
add target-specific server/GameTest/client adapters. Use original-author target
artifacts where available and our pinned generated ports otherwise. Test both
native and previously generated 1.21.1 inputs. Re-run the old strict11 route and
validate actual composed outputs before claiming the full old-to-new path.
