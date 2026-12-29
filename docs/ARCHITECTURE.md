# ModPorter architecture

ModPorter migrates source projects along explicit loader/Minecraft version
routes. It produces a basis for developer review. Transformations are rule-based;
no language-model service participates in the registered execution path.

## Source layout

<!-- modporter:auto:arch-layout:start -->
```text
src/                                     CLI, route registry, planner, executor and provider API
backends/
  forge-1.7.10-to-forge-1.8.9/           forge@1.7.10 -> forge@1.8.9 (EXPERIMENTAL; Gradle subproject :backend-forge-1710, automatic SDK setup)
  forge-1.8.9-to-forge-1.12.2/           forge@1.8.9 -> forge@1.12.2 (EXPERIMENTAL; Gradle subproject :backend-forge-189, automatic SDK setup)
  forge-1.12.2-to-forge-1.16.5/          forge@1.12.2 -> forge@1.16.5 (EXPERIMENTAL; Gradle subproject :backend-forge-1122, automatic SDK setup)
  forge-1.16.5-to-forge-1.18.2/          forge@1.16.5 -> forge@1.18.2 (EXPERIMENTAL; Gradle subproject :backend-forge-1165, automatic SDK setup)
  fabric-1.18.2-to-fabric-1.19.2/        fabric@1.18.2 -> fabric@1.19.2 (EXPERIMENTAL; Gradle subproject :backend-fabric-1182, automatic SDK setup)
  forge-1.18.2-to-forge-1.19.2/          forge@1.18.2 -> forge@1.19.2 (EXPERIMENTAL; Gradle subproject :backend-forge-1182, automatic SDK setup)
  fabric-1.19.2-to-fabric-1.20.1/        fabric@1.19.2 -> fabric@1.20.1 (EXPERIMENTAL; Gradle subproject :backend-fabric-1192, automatic SDK setup)
  forge-1.19.2-to-forge-1.20.1/          forge@1.19.2 -> forge@1.20.1 (EXPERIMENTAL; Gradle subproject :backend-forge-1192, automatic SDK setup)
  fabric-1.20.1-to-fabric-1.21.1/        fabric@1.20.1 -> fabric@1.21.1 (EXPERIMENTAL; Gradle subproject :backend-fabric-1201, automatic SDK setup)
  forge-1.20.1-to-forge-1.19.2/          forge@1.20.1 -> forge@1.19.2 (EXPERIMENTAL; Gradle subproject :backend-forge-1201-to-1192, automatic SDK setup)
  forge-1.20.1-to-neoforge-1.21.1/       forge@1.20.1 -> neoforge@1.21.1 (AVAILABLE; Gradle subproject :backend-forge-1201)
  fabric-1.21.1-to-neoforge-1.21.1/      fabric@1.21.1 -> neoforge@1.21.1 (EXPERIMENTAL; Gradle subproject :backend-fabric-to-neoforge-1211, automatic SDK setup)
  fabric-1.21.1-to-fabric-26.1.2/        fabric@1.21.1 -> fabric@26.1.2 (EXPERIMENTAL; Gradle subproject :backend-fabric-2612, automatic SDK setup)
  neoforge-1.21.1-to-forge-1.20.1/       neoforge@1.21.1 -> forge@1.20.1 (EXPERIMENTAL; Gradle subproject :backend-neoforge-1211-to-forge-1201)
  neoforge-1.21.1-to-neoforge-26.1.2/    neoforge@1.21.1 -> neoforge@26.1.2 (EXPERIMENTAL; Gradle subproject :backend-neoforge-2612)
  neoforge-26.1.2-to-neoforge-1.21.1/    neoforge@26.1.2 -> neoforge@1.21.1 (EXPERIMENTAL; Gradle subproject :backend-neoforge-2612-to-1211)
  neoforge-26.2-to-neoforge-26.1.2/      neoforge@26.2 -> neoforge@26.1.2 (EXPERIMENTAL; Gradle subproject :backend-neoforge-262-to-2612)
```
<!-- modporter:auto:arch-layout:end -->

Each directory has one `component.json` and may provide several routes. The
component owns its code, resources, tests, version and smoke prerequisites.
Gradle discovers directories at configuration time. The `:engine` module owns
the public interfaces, planning, execution and generated catalogs. The root
application compiles the CLI. It loads rule providers at runtime. Common
templates live in `:shared-compat`, used by the two modern routes.

The following JSON paths refer to generated resources inside the application.

| Data | Responsibility |
| --- | --- |
| `platforms/profiles.json` | Java, loader, mapping mode, build and resource settings |
| `routes/migrations.json` | Directed source/target edges, status, aliases, validation profile |
| `rules/packs.json` | Rule-pack revision, exact applicability, SDK lock requirement, mapping namespace |
| `backends/forge-1.20.1-to-neoforge-1.21.1/src/main/resources/mappings/forge2neo/` | Existing accepted mapping data, scoped to the Forge 1.20.1 -> NeoForge 1.21.1 route |
| Local `--port-catalog` | Exact generated dependency artifacts, provenance and receipt hashes |
| Local `--sdk-lock` | Optional override for projects with a custom development classpath. The ZIP launcher prepares base SDKs automatically |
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
is not an acceptance claim. Resource/data formats retain both major and minor
components. Registered profiles (synced from `platforms/profiles.json`):

<!-- modporter:auto:arch-profiles:start -->
| Platform | Java | Mapping Mode | Loader | Gradle / Build Plugin | Pack Formats |
| --- | --- | --- | --- | --- | --- |
| `forge@1.7.10` | Java `8` | `mcp-srg` | — | ForgeGradle `1.2-SNAPSHOT` | — |
| `forge@1.8.9` | Java `8` | `mcp-srg` | `11.15.1.2318-1.8.9` | Gradle `2.14`, ForgeGradle `2.1-SNAPSHOT` | — |
| `forge@1.12.2` | Java `8` | `mcp-srg` | `14.23.5.2860` | Gradle `4.9`, ForgeGradle `3.0.197` | res `3` |
| `forge@1.16.5` | Java `8` | `mcp-srg` | `36.2.42` | Gradle `6.8.3`, ForgeGradle `4.1.+` | data `6`, res `6` |
| `forge@1.18.2` | Java `17` | `mojang-mapped` | `40.3.0` | Gradle `8.8`, ForgeGradle `[6.0,6.2)` | data `9`, res `8` |
| `fabric@1.18.2` | Java `17` | `yarn` | `0.16.10` | Gradle `8.10.2`, fabric-loom `1.8.13` | data `9`, res `8` |
| `forge@1.19.2` | Java `17` | `mojang-mapped` | `43.5.0` | Gradle `8.8`, ForgeGradle `[6.0,6.2)` | data `10`, res `9` |
| `fabric@1.19.2` | Java `17` | `yarn` | `0.16.10` | Gradle `8.10.2`, fabric-loom `1.8.13` | data `10`, res `9` |
| `forge@1.20.1` | Java `17` | `mojang-mapped` | `47.4.0` | Gradle `8.8`, ForgeGradle `[6.0,6.2)` | data `15`, res `15` |
| `fabric@1.20.1` | Java `17` | `yarn` | `0.16.10` | Gradle `8.10.2`, fabric-loom `1.8.13` | data `15`, res `15` |
| `neoforge@1.21.1` | Java `21` | `mojang-mapped` | `21.1.230` | Gradle `8.14.4`, ModDevGradle `2.0.140` | data `48`, res `34` |
| `fabric@1.21.1` | Java `21` | `yarn` | `0.18.4` | Gradle `9.7.0`, net.fabricmc.fabric-loom-remap `1.18.2` | data `48`, res `34` |
| `neoforge@26.1.2` | Java `25` | `unobfuscated` | `26.1.2.126` | Gradle `9.2.1`, ModDevGradle `2.0.148` | data `101.1`, res `84.0` |
| `fabric@26.1.2` | Java `25` | `unobfuscated` | `0.19.5` | Gradle `9.5.0`, net.fabricmc.fabric-loom `1.17.21` | data `101.1`, res `84.0` |
| `neoforge@26.2` | Java `25` | `unobfuscated` | `26.2.0.95` | Gradle `9.2.1`, ModDevGradle `2.0.151` | data `107.1`, res `88.0` |
<!-- modporter:auto:arch-profiles:end -->

`ProjectInspector` reads static build/property/import evidence without evaluating
Gradle. Import-only projects need an explicit source version. Explicit `--from`
may fill missing evidence, but contradicting evidence is refused. Multi-loader
builds are listed per module; execution requires selecting one loader module
with `--src`. Both author-written and ModPorter-generated sources are accepted;
a tool marker is not required. Build loader facts take priority over compatibility
shim imports in generated projects.

## Route planning and execution

The current registered routes (synced from `routes/migrations.json` and `rules/packs.json`) are:

<!-- modporter:auto:arch-routes:start -->
| Source | Target | Status | Rule Packs | Validation Profile | CLI Flags |
| --- | --- | --- | --- | --- | --- |
| `forge@1.7.10` | `forge@1.8.9` | `EXPERIMENTAL` | `forge1710-forge189` | `forge-1.8.9-legacy-strict7` | `--experimental` |
| `forge@1.8.9` | `forge@1.12.2` | `EXPERIMENTAL` | `forge189-forge1122` | `forge-1.12.2-strict10` | `--experimental` |
| `forge@1.12.2` | `forge@1.16.5` | `EXPERIMENTAL` | `forge1122-forge1165` | `forge-1.16.5-experimental-strict` | `--experimental` |
| `forge@1.16.5` | `forge@1.18.2` | `EXPERIMENTAL` | `forge1165-forge1182` | `forge-1.18.2-strict10` | `--experimental` |
| `fabric@1.18.2` | `fabric@1.19.2` | `EXPERIMENTAL` | `fabric1182-fabric1192` | `fabric-1.19.2` | `--experimental` |
| `forge@1.18.2` | `forge@1.19.2` | `EXPERIMENTAL` | `forge1182-forge1192` | `forge-1.19.2-strict10` | `--experimental` |
| `fabric@1.19.2` | `fabric@1.20.1` | `EXPERIMENTAL` | `fabric1192-fabric1201` | `fabric-1.20.1` | `--experimental` |
| `forge@1.19.2` | `forge@1.20.1` | `EXPERIMENTAL` | `forge1192-forge1201` | `forge-1.20.1-strict12` | `--experimental` |
| `fabric@1.20.1` | `fabric@1.21.1` | `EXPERIMENTAL` | `fabric1201-fabric1211` | `fabric-1.21.1` | `--experimental` |
| `forge@1.20.1` | `forge@1.19.2` | `EXPERIMENTAL` | `forge1201-forge1192` | `forge-1.19.2-strict11` | `--experimental` |
| `forge@1.20.1` | `neoforge@1.21.1` | `AVAILABLE` | `forge1201-neoforge1211` | `neoforge-1.21.1-strict11` | *(default)* |
| `fabric@1.21.1` | `neoforge@1.21.1` | `EXPERIMENTAL` | `fabric1211-neoforge1211` | `neoforge-1.21.1-fabric-port` | `--experimental` |
| `fabric@1.21.1` | `fabric@26.1.2` | `EXPERIMENTAL` | `fabric1211-fabric2612` | `fabric-26.1.2` | `--experimental` |
| `neoforge@1.21.1` | `forge@1.20.1` | `EXPERIMENTAL` | `neoforge1211-forge1201` | `forge-1.20.1-backport-strict` | `--experimental` |
| `neoforge@1.21.1` | `neoforge@26.1.2` | `EXPERIMENTAL` | `neoforge1211-neoforge2612` | `neoforge-26.1.2` | `--experimental` |
| `neoforge@26.1.2` | `neoforge@1.21.1` | `EXPERIMENTAL` | `neoforge2612-neoforge1211` | `neoforge-1.21.1-backport-strict` | `--experimental` |
| `neoforge@26.2` | `neoforge@26.1.2` | `EXPERIMENTAL` | `neoforge262-neoforge2612` | `neoforge-26.1.2` | `--experimental` |
<!-- modporter:auto:arch-routes:end -->

`plan` can show planned or experimental edges, without modifying a project.
`port` and `analyze` require `--experimental` for experimental routes.
For a route that declares `requiresSdkPair`, the ZIP launcher prepares and
verifies the required SDK pair automatically. An explicit lock takes precedence.
Planned routes never execute. A single `port` call converts exactly one edge.
Use `compose` to pass the actual output of an adjacent step to the next one.

`MigrationContext` binds the route to exact source/target profiles and detection
evidence. Rule packs reject mismatched endpoints before creating passes. The
pipeline supplies that context to version-aware applicability checks, while
preserving existing `ProjectScopedPass` and `PlannedChangesAwarePass` contracts.
Reports record the route, profile, rule-pack revisions, and source evidence.
A named validation profile describes a separate native gate, not a passing test.

`port` and `analyze` accept `--rule-report <file.json>` for per-rule changes,
accepted matches, historical fallback events and unresolved source contracts.
Strict acceptance still checks unresolved contracts and the resulting artifact.

### SDK identity and execution paths

The resolver hashes the bytes it decodes for each SDK lock. Composition records
that digest and checks the current lock again when reopening the receipt.
Distinct locked paths to one physical JAR are rejected before copying. Independent
files with identical bytes remain valid. On Windows JDK 21, `fileKey()` returns
`null`. SHA-256 protects content, but a replacement preserving bytes, size,
creation time and modification time can be indistinguishable from the original.
The verifier makes no general claim of physical continuity in that case.

Both Fabric 1.21.1 mapping joins require a unique pair of locked Tiny JARs and
one exact `mojang-client-mappings-1.21.1.txt` beside the source artifacts.
The CLI verifies the recipe's SHA-256 against the exact bytes decoded into an
immutable string. Providers consume that string and read the Tiny JARs from
their invocation snapshots. Symbolic links are refused. On file systems with
the Unix attribute view, the resolver requires `unix:nlink == 1` for the text.
Windows NTFS hard-link count enforcement is pending integration with shared
`PhysicalFileIdentity`. A second NTFS name can therefore exist, but changes
through it cannot alter the verified string consumed by a provider.

Direct `MigrationEngine.run` callers must supply an SDK pair for any route
whose rule packs require one, including previews. The engine checks this
before creating providers or a preview workspace.

Project roots and execution destinations reject native parent traversal and
linked prefixes before use. Use absolute or ordinary relative paths with
canonical spelling. Windows drive-relative paths and short-name aliases that
expand during canonicalization are unsupported. A literal backslash is valid
in a POSIX project path, but multi-hop inventories and receipts reject it
because it cannot represent a portable path component.

Composition reserves each hop directory for its project and reports. Keep
receipts outside those directories and the final output so writing the receipt
cannot change a recorded inventory. The default is
`<intermediate-root>/multihop-receipt.json`.

## Rule ownership across directions

Use the [rule inventory](rules/README.md) to find the owner, source location,
version pair and evidence for an existing change. Every registered route has a
management descriptor. Shared contracts describe relationships between specific
source and target expressions. The original provider, pass order, parser,
writer and runtime gates stay with each backend.

Treat a unique type mapping as a review candidate. A reverse reference requires
its own proof of ownership and behavior. An unrelated symbol is left alone.
Missing evidence for a relevant input or competing meanings require rejection.
New rules may not retry with a weaker transformation or assume a default.
The catalog reports the existing post-hurt fallback separately for review.

See the [bidirectional design](RFC_BIDIRECTIONAL_RULES.zh-CN.md) for the
boundary between shared semantics and direction-specific implementation.

## Adding a migration route

1. Add a directory under `backends/` and declare a unique `backend-*` module,
   API level, component version, profiles, routes, packs and provider classes
   in `component.json`. Identical profiles may be shared. Conflicting definitions
   stop the build. Declare shared library names under `shared` and any extra
   packaged files under `resources` as source-to-destination paths.
2. Register the route's [inventory and contracts](rules/README.md).
   Implement the `RulePackProvider` in `src/main/kotlin` and put JUnit tests
   under `src/test/kotlin`. The convention in `gradle/backend.gradle` supplies
   the toolchain, parser, tests and service entry. A backend using a different
   parser declares `isolated` and supplies its own relocated Shadow configuration.
3. For an executable route set `smoke.<route-id>.adapter` to `component` and
   `runner` to a relative Python file in the component. The runner receives
   `--jar`, `--route`, `--work` and `--result`. For each declared `requires`
   predecessor it receives the converted project via `--source`. The result
   contains `passed`, the exact producer hash in `producer`, a `report` file, a
   `project` directory and a `built` list of JARs, all relative to the work
   directory. The built-in adapters cover the original pinned fixtures.
4. Run `python -B scripts/check_components.py --run`. Route-specific Python
   tests can be listed under `pythonTests` and existing external Gradle suites
   under `testTasks`. A new route requires its own validation evidence before
   claiming support. Refresh the generated docs with
   `python -B scripts/update_release_readme.py`.

The [release manifest](distribution.json) records the verified component ZIP,
its SHA-256 and the pipeline IDs from its own `components.lock.json`. Sync Docs
refreshes the main-branch route tables on component changes. Publishing a
release also refreshes the manifest, README, skill and workflow from the ZIP
and its adjacent `.sha256` file. A pipeline on main can precede its first
release. Only bundled routes get installation examples for the published ZIP.

For a local component distribution run `./mod-build.ps1 gradle :componentZip`.
It produces the component ZIP under `build/distributions/`. Extract the entire archive
and run `.\modporter.cmd routes` on Windows or `./modporter routes` on Unix.
The ZIP checksum identifies the release. Its lock binds the API level, component
versions, route owners and hashes of the launchers, libraries and SDK helpers.
The launcher prepares missing SDKs in a separate user cache. It verifies each
entry before reuse. Explicit locks remain available for custom classpaths.

## Frontend isolation and semantic source facts

The Forge backend's `api-surfaces.json` lists source files relative to its
backend directory.

Each Forge module uses JavaParser 3.26.4. The 26.1.2 backend relocates
JavaParser 3.28.2, Javassist and Guava into private packages. Each backend JAR carries its own service record. The 26.1.2 route checks the exact canonical helpers
from the shared templates before transporting generated source.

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

<!-- modporter:auto:arch-validation:start -->
[Search tested mods by name](https://crabmods.com/tools/modporter/mods)

- forge@1.7.10 → forge@1.8.9 · [v0.5.5](strict-0.5.5.json)
- forge@1.8.9 → forge@1.12.2 · [v0.5.8](strict-0.5.8.json) · [v0.5.7](strict-0.5.7.json)
- forge@1.12.2 → forge@1.16.5 · [v0.5.9](verification-0.5.9-forge1165.json)
- forge@1.16.5 → forge@1.18.2 · [v0.5.8](strict-0.5.8-forge1182.json)
- fabric@1.18.2 → fabric@1.19.2 · [v0.5.22](verification-0.5.22-fabric1182.json)
- forge@1.18.2 → forge@1.19.2 · [v0.5.11](strict-0.5.11-forge1192.json)
- fabric@1.19.2 → fabric@1.20.1 · [v0.5.21](verification-0.5.21-fabric1192.json)
- forge@1.19.2 → forge@1.20.1 · [v0.5.13](verification-0.5.13-forge1201.json) · [v0.5.10](verification-0.5.10-forge1201.json)
- fabric@1.20.1 → fabric@1.21.1 · [v0.5.12](verification-0.5.12-fabric.json)
- forge@1.20.1 → forge@1.19.2 · [v0.5.13](verification-0.5.13-forge1192-backport.json)
- forge@1.20.1 → neoforge@1.21.1 · [v0.5.1](strict-0.5.1.json) · [v0.5.0](strict-0.5.0.json)
- fabric@1.21.1 → neoforge@1.21.1 · [v0.5.19](verification-0.5.19-fabric-to-neoforge-1211.json) · [v0.5.16](verification-0.5.16-fabric-to-neoforge-1211.json)
- fabric@1.21.1 → fabric@26.1.2 · [v0.5.12](verification-0.5.12-fabric.json)
- neoforge@1.21.1 → forge@1.20.1 · [v0.5.14](verification-0.5.14-neo1211-backport.json)
- neoforge@1.21.1 → neoforge@26.1.2 · [v0.5.1](strict-0.5.1.json) · [v0.5.0](strict-0.5.0.json)
- neoforge@26.1.2 → neoforge@1.21.1 · [v0.5.15](verification-0.5.15-neo2612-backport.json)
- neoforge@26.2 → neoforge@26.1.2 · [v0.5.20](verification-0.5.20-neoforge-262-to-2612.json) · [v0.5.18](verification-0.5.18-neoforge-262-to-2612.json) · [v0.5.17](verification-0.5.17-neoforge-262-to-2612.json)
<!-- modporter:auto:arch-validation:end -->

Automatic multi-edge composition inside a single `port` invocation and
target-dependency publication for private or restricted third-party assets
remain separate work.
