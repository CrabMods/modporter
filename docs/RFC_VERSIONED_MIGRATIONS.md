# Versioned migration paths: target research and architecture proposal

This proposal records the original design for 0.5.0. The current
[route table](../README.md#supported-migration-routes) is generated from all
registered components. See [the architecture guide](ARCHITECTURE.md) for the
implementation and run `./modporter-cli/modporter routes` to inspect the
pipelines installed from a release ZIP. Run each hop separately.

The [rule management guide](rules/README.md) and
[bidirectional design](RFC_BIDIRECTIONAL_RULES.zh-CN.md) describe the next
layer. A shared relation can describe both directions while each executable
edge keeps its own provider, preconditions and acceptance evidence.
Ambiguity requires an explicit refusal. The inventory cannot enable a route.

Generated ModPorter ports supply source fixtures and explicit dependency candidates
when original-author target artifacts are absent; see [PORT_CANDIDATES.md](PORT_CANDIDATES.md).

## Original target selection (0.5.0)

Implement **NeoForge 1.21.1 -> NeoForge 26.1.2** first. Retain the existing
Forge 1.20.1 -> NeoForge 1.21.1 path, then add a separately validated
26.1.2 -> 26.2 path when needed. Minecraft's latest stable release is already
26.3, so latest-release status alone is a poor target-selection rule.

There is no verified representative player-count comparison for all Java or
NeoForge installations in this review. Mod downloads, project search counts,
and Bukkit/Paper server telemetry do not establish that comparison.

Evidence supporting the target choice:

- [Twilight Forest's official files](https://www.curseforge.com/minecraft/mc-mods/the-twilight-forest/files/9556075)
  include a NeoForge 26.1.2 release, 4.9.3912, published November 11.
- [AE2](https://modrinth.com/mod/ae2/versions) has 26.1.2 beta releases, while
  its currently listed 26.2/26.3 artifacts are alpha releases.
- JEI, Curios, Architectury, Jade, Waystones, Sodium, Iris, Lithium, and
  WorldEdit already list releases for both version families. They therefore
  do not independently settle the choice.
- The original Create, Mekanism, Aether, and Farmer's Delight binary catalogs
  checked here still have 1.21.1 releases as their relevant published baseline.
  A source branch or an unofficial port is recorded separately from a binary
  release. Mekanism has 26.x source branches, including a 26.3 default branch.
- The [NeoForge 26.1 release article](https://neoforged.net/news/26.1release/)
  presents 26.1 as a likely stable modding target, but explicitly labels that
  prediction as the author's personal assessment, not an organization-wide
  support commitment.

The compact current survey, source-project links, artifact status, and API
query definitions are in [version-targets-current.json](research/version-targets-current.json).
Modrinth search facets are project-level metadata: loader and game-version
tags can come from different artifacts of a multi-loader project. Their
counts are discovery proxies, not exact loader/version compatibility counts.

## Why this is a platform boundary

26.1 uses Java 25 and unobfuscated Minecraft, and the NeoForge upgrade guide
requires Gradle 9.1 or newer. Build plugins and SDK coordinates must be pinned
from current metadata rather than copying the article's March example versions.
The [official migration primer](https://docs.neoforged.net/primer/docs/26.1/)
also documents API and language changes. Parser support for Java 25 must be
proved; v0.4.0's JavaParser 3.26.4 `BLEEDING_EDGE` setting is not that proof.

Rendering, GUI extraction, item/fluid templates, component data, resources,
and Mixin/reflection names need dedicated rules. In 26.2, experimental Vulkan
adds a further validation dimension. The existing 1.21.1 OpenGL-oriented
client harness and saved-world fixture are version-specific implementations.

## Released v0.4.0 constraints that motivated this change

- `PipelineDefinition` stores source and target in untyped framework strings.
- `PipelineRegistry` registers one path and detects it from Java import
  patterns. Source detection cannot decide a user's desired destination.
- `Forge2NeoPipeline` creates passes whose constructors do not carry a typed
  source/target context.
- `BuildSystemPass`, `DependencyResolver`, and `ResourceMigrationPass` embed
  target 1.21.1, Java 21, dependency API filters, and resource/metadata values.
- `Pass.isApplicable` receives only a project path, which cannot prevent an
  old source-version rule from running on a new source platform.
- The artifact inventory already contains useful platform identities,
  classpath order, SDK fingerprints, and source-contract facts. Reuse them.
- `docs/ARCHITECTURE.md` is stale: it still presents Forge2Neo and AI-assist
  execution as current architecture. The registered v0.4.0 path is rule-based.

## Public interface

Keep the product name **ModPorter**. Make both endpoints explicit:

```text
modporter inspect --src ./mod
modporter routes
modporter plan --src ./mod --from auto --to neoforge@26.1.2

modporter port --src ./mod --out ./mod-neoforge-26.1.2 \
  --from neoforge@1.21.1 --to neoforge@26.1.2

modporter port --src ./mod --out ./mod-neoforge-1.21.1 \
  --from forge@1.20.1 --to neoforge@1.21.1
```

These commands are implemented on `main`. The 26.1.2 route keeps `--experimental`
while single-invocation composition remains future work. `forge2neo` is a deprecated alias for the
exact old path; its meaning must never change to a new target. A source can
be auto-detected when evidence is unambiguous. A destination must be supplied.
An explicit source conflicting with detected SDK/build facts is an error.
Multi-loader modules are reported separately. Unsupported or ambiguous
requests produce a plan/refusal, rather than choosing the best import score.

## Data model and separation of responsibilities

```kotlin
data class PlatformCoordinate(
    val edition: Edition,
    val loader: LoaderId,
    val minecraft: MinecraftVersionId
)

data class ResolvedPlatform(
    val coordinate: PlatformCoordinate,
    val loaderVersion: String,
    val javaRelease: Int,
    val mappingMode: MappingMode,
    val buildToolchain: ToolchainLock,
    val sdk: ArtifactInventory,
    val resourceFormats: ResourceFormats
)

data class MigrationEdge(
    val id: EdgeId,
    val from: PlatformCoordinate,
    val to: PlatformCoordinate,
    val rulePacks: List<RulePackId>,
    val validationProfile: ValidationProfileId
)

data class MigrationContext(
    val edge: MigrationEdge,
    val source: ResolvedPlatform,
    val target: ResolvedPlatform,
    val projectFacts: ProjectFacts,
    val dependencyLock: DependencyLock
)
```

`MinecraftVersionId` is an authoritative game-version identifier, including
release/prerelease identity. Do not use floating-point comparisons, assume a
`1.x.y` prefix, or infer binary compatibility from calendar-version proximity.
Minecraft and loader versions remain separate even when their prefixes match.

The engine owns planning, transactions, printed/reparsed source checks,
reporting, provenance, and receipts. Platform adapters own SDK discovery and
build/runtime launching. Rule packs own narrowly scoped transformations:

```text
core/                  execution, plans, source facts, provenance
platforms/             forge, neoforge; SDK and build/runtime adapters
routes/                explicit source/target edges and composition
rules/minecraft/       shared vanilla API deltas
rules/loaders/         loader API deltas
rules/libraries/       dependency API contracts
rules/resources/       versioned data and asset transformations
validation/            target-specific server, GameTest and client adapters
```

A rule declares source and target applicability, prerequisites, postconditions,
and semantic ownership. Complex Kotlin AST rules remain code; descriptors
select them. Do not duplicate the full pipeline for every version pair or
turn semantic analysis into unrestricted textual substitutions.

## Resolution and composition

Begin with two explicit public edges:

```text
forge@1.20.1 ----existing edge----> neoforge@1.21.1
                                      |
                                  new edge
                                      v
                               neoforge@26.1.2
                                      |
                                 future edge
                                      v
                                neoforge@26.2
```

Use ordered API-delta packs internally where helpful, but do not pretend
every intermediate Minecraft release is a supported public migration edge.
Plan only registered edges. A shorter graph path does not prove semantic
correctness. Chaining two individually tested edges also does not establish
acceptance for their composition: test the actual generated intermediate
source and final artifact.

Both native author-written NeoForge 1.21.1 input and ModPorter-generated
NeoForge 1.21.1 input must be accepted on their own evidence. Never require a
ModPorter marker merely to recognize an ordinary NeoForge project.

Dependency lookup consumes the target coordinate and module, querying exact
artifact-level loader/game-version compatibility. Preserve required/optional,
compile/runtime, source-set, and transitive-dependency distinctions. Missing
targets remain explicit findings. Pin resolution results and artifact hashes
for reproducibility; do not silently choose an unrelated loader or newest file.

## Implementation sequence and remaining work

1. Foundation implemented: coordinates, profiles, route IDs, scoped rule packs,
   and CLI inspection/planning/execution. The remaining list records the original
   sequence and the extension work beyond that foundation.
   Wrap the complete v0.4.0 path in a legacy adapter without rewriting its
   transformation internals. Test aliases, source conflicts, unsupported
   targets, module detection, and equivalent legacy output.
2. Inject `MigrationContext` into platform/dependency/build/resource handling.
   Move the 1.21.1 constants into its profile while retaining explicit guards
   on rules whose proofs only cover that version.
3. Implement the NeoForge 1.21.1 -> 26.1.2 edge. Use authoritative 1.21.1 source
   pins, target SDKs, API primers, and source-level refusal fixtures. Start
   with a small mod, then server/data/library APIs, then rendering-heavy mods.
   Twilight Forest and AE2 provide useful official target references.
4. Validate direct inputs and the two-edge 1.20.1 chain independently. Retain
   the original 11-target baseline as a regression contract, then add 26.2
   after the new edge is useful and its target dependencies exist.

Every route and target profile gets its own compile, datagen, server,
GameTest, client/world, inventory/icon, log, and cleanup coverage. Loader
availability or a successful build is not a verified mod migration. Native
profiles record exact JARs, process/world/scenario counts, source fingerprints,
and failures. Target worlds and rendering adapters follow the target version.

Plans and reports record source detection evidence, requested endpoints,
resolved platform locks, each edge/rule-pack revision, intermediate hashes,
and final validation. Keep current evidence and necessary fixtures; recycle
superseded intermediate working trees after downstream binding succeeds.

## Scope of this proposal

This is a source-project migration tool. Installing old mod JARs directly on
new Minecraft versions, downgrading projects, cross-loader ports, and existing
player-world upgrades each need their own explicitly registered implementation
and tests. The graph does not imply universal support for arbitrary versions.
