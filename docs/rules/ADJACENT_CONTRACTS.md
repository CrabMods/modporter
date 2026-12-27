# Forge and Fabric type contracts

A contract owns a source operation on one registered route. The checker derives
two **review-only** projections. A reverse projection by itself establishes
neither a reverse implementation nor an SDK or runtime result. A
`reverse.source` reference identifies inspected implementation text. When
`reverse.table` is present the inverse row must also bind independently.

## Wave 3 coverage against `94b7cb40b`

The catalog grew from 3,870 to **4,220 contracts**. The 350 new records
comprise 331 guarded type renames and 19 one-way merges, bringing the merge
count to 58. Each record has one live owner. None adds a reverse reference,
an executable route, an SDK result or a runtime qualification.

| Forge owner | Added | Total | Review boundary |
| --- | ---: | ---: | --- |
| [1.7.10 → 1.8.9](pipelines/forge-1.7.10-to-forge-1.8.9.json) | 117 | 189 | Retained FML owners for [configuration entries](contracts/forge.forge1710.gui-config-entries-boolean-entry.json), lifecycle, game and network events, registries, versioning and loading plugins. The exact dotted suffix must occur in the retained list. Require loader proof and restrict review to explicit non-static imports and qualified annotations. |
| [1.8.9 → 1.12.2](pipelines/forge-1.8.9-to-forge-1.12.2.json) | 38 | 341 | Named nested particle types from the class-move TSV. The [witch factory](contracts/minecraft.forge189.particle-spell-witch-factory.json) and its enclosing particle each have an exact opposite row in the inspected backport. Preserve the binary `$` separator. Anonymous classes were excluded. |
| [1.12.2 → 1.16.5](pipelines/forge-1.12.2-to-forge-1.16.5.json) | 0 | 558 | No uncovered unique non-identity pair in the forward TSV had a matching backport row. See the disagreements below. |
| [1.16.5 → 1.18.2](pipelines/forge-1.16.5-to-forge-1.18.2.json) | 195 | 2,057 | 176 MCP pairs with exact opposite rows, plus 19 MCP and Official alias groups. All require the source namespace. |

The 176 pairs cover client particles, block models, textures and block entity
renderers (85), data generation (35), block state properties (21) and tree
generation and state providers (35). Resolve the [client model](contracts/minecraft.forge1165.block-model-variant.json)
and [data generator](contracts/minecraft.forge1165.blockstate-variant.json)
versions of `Variant` independently. A shared simple name gives no owner proof.

The 19 merges cover 14 structure pool types, `StructurePieceType`,
`AgeableMob$AgeableMobGroupData`, `MinMaxBounds$Doubles`, `WeightedEntry`
and `TickPriority`. The [jigsaw placer](contracts/minecraft.forge1165.jigsaw-placement-placer.json)
has two source owners in separate tables. The inspected backport chooses the
MCP owner. That choice cannot recover the original namespace. Every merge
projects to `reject-ambiguous` in reverse. Type review makes no claim about
numeric conversion, enum values, constructors or member behavior.

### Cross-branch observations and unresolved disagreements

These are manual comparisons of committed source at the Git revisions below.
Only the development descriptors under `development/` participate in
`check --snapshots`. None of the following opposite routes is registered
here. A matching pair of names does not establish a round trip.

**Yarn 1.16.5+build.10 has conflicting KeyBinding spellings in source.**
At `1641edf8a966`, `LoomBuild.kt:75` requires this pin and
`FabricApi.java:41,239` expects `net.minecraft.client.options.KeyBinding`.
The `ClientHooks.java:8` fixture imports the same owner. At `dbedd96f007a`,
`ForgeGradlePass.kt:65` writes that pin while `JavaMigration.java:179`
maps Forge's `net.minecraft.client.settings.KeyBinding` to
`net.minecraft.client.option.KeyBinding`. The synthetic `FixtureSdks.kt:148,156`
agrees with the singular spelling. Neither fixture settles which owner the
pinned Yarn artifact declares. Keep this pair pending until that is checked.

| Fabric pair | From Fabric / to Fabric revisions | Observed source and limits |
| --- | --- | --- |
| Forge 1.18.2 | `d45600bf173f` / `0489fec0de4f` | `FabricApi.java:286` and `JavaMigration.java:207` agree on `client.option.KeyBinding` and `client.KeyMapping`. Registration has its own client guard. |
| Forge 1.19.2 | `718741fdd3a3` / `701d0df12b44` | The same owners occur in `FabricApi.java:238` and `JavaMigration.java:212`. The forward pass emits a registration event handler. |
| Forge 1.20.1 | `0ad4c2bdf976` / `56b7cb174d72` | `FabricApi.java:275` and `JavaMigration.java:167` agree on those owners. These later versions do not resolve the 1.16.5 disagreement. |
| NeoForge 1.21.1 | `dff039aed064` / `cab287b1e55e` | `FabricToNeoForge1211ApiPass.kt:1626–1627` and `NeoForgeToFabricApiPass.kt:232–233` pair client tick start/end with Pre/Post. Callback adaptation is directional. |
| NeoForge 26.1.2 | `865ff0613880` / `a68ccb6661e8` | `FabricToNeo2612ApiPass.kt:1134–1145` wraps callbacks. `NeoToFabric2612ApiPass.kt:2338–2339` selects bridge events registered in `NeoToFabric2612EntrypointAndBridgePass.kt:2278–2283`. |
| NeoForge 26.2 | `877d400ae1a0` / `114946b91a8c` | `FabricToNeo262ApiPass.kt:1257–1268` and `EventPass.kt:25–26` agree on tick phases. The event and callback types have different roles. |

| Adjacent pair | Forward / backport evidence | Decision |
| --- | --- | --- |
| Fabric 1.16.5 ↔ 1.17.1 | `da7f8b1936e7` / `29de9550eba2` | `yarn-nbt.tsv` and `nbt-types.tsv` have exact opposite pairs for `CompoundTag`, `ListTag` and `Tag` in `net.minecraft.nbt`. Only the forward table has `StringTag → NbtString`. Neither route has a local owner. |
| Fabric 1.17.1 ↔ 1.18.2 | `b74a919672a6` / `373aba74a727` | `YarnNames.java` and `YarnSdk.kt` use Tiny v2 intermediary identities and descriptors. The two inventories declare no literal type table. |
| Forge 1.7.10 ↔ 1.8.9 | Live retained list / `466074a5d7e8` | `JavaBackport.kt:74–75` rejects other FML imports beyond `Mod`. The retained list cannot be inverted wholesale. |
| Forge 1.8.9 ↔ 1.12.2 | Live class moves / `5fc0711cd84b` | Compared the nested types and their enclosing owners against `routes/forge1122to189/class-renames.tsv`. Its single `IBakedModel` choice cannot undo the four-way [merge](contracts/minecraft.forge189.baked-model.json). |
| Forge 1.12.2 ↔ 1.16.5 | Live class renames / `d60dc7db38c0` | The two class tables disagree on inversion for two owners. See below. |
| Forge 1.16.5 ↔ 1.18.2 | Live MCP and Official tables / `a3d62ed44891` | Checked `routes/forge1182to1165/class-renames.tsv` for unique opposite rows and `ambiguous-exclusions.tsv` for excluded classes. No excluded class was selected. |

**Forge 1.12.2 ↔ 1.16.5 has asymmetric table entries.** The forward
[WorldInfo](contracts/minecraft.forge1122.i-world-info.json) row targets
`IWorldInfo`, while backport row 187 starts from `IServerWorldInfo`.
The forward [GlStateManager](contracts/minecraft.forge1122.render-system.json)
row targets `com.mojang.blaze3d.systems.RenderSystem`, while backport row
283 starts from `com.mojang.blaze3d.platform.GlStateManager`. The backport's
`Forge1165To1122TypedApiPass.kt:1786–1826` separately checks fog calls.
Also, the backport table header lists `ForgeRegistries` as excluded, yet
line 21 selects one of its three forward origins. Preserve the one-way merge.
No existing contract was changed to reconcile these observations.

## Wave 2 coverage against `ccbbab129`

Counts refer to contract files. A forward contract with a backport reference
counts once. The 324 additions and 17 revisions bring the entire catalog to
3,870 contracts, including 39 one-way merges.

| Owning route | Added | Revised | Total | Evidence and boundary |
| --- | ---: | ---: | ---: | --- |
| [Forge 1.7.10 → 1.8.9](pipelines/forge-1.7.10-to-forge-1.8.9.json) | 66 | 0 | 72 | [Mod.EventHandler](contracts/forge.forge1710.mod-event-handler.json), lifecycle, event bus, registries, networking, client and side owners from the retained FML list. Explicit non-static imports and qualified annotations only. |
| [Forge 1.8.9 → 1.12.2](pipelines/forge-1.8.9-to-forge-1.12.2.json) | 25 | 0 | 303 | Nested types for packets, chat, block positions, models and particles. [IBakedModel](contracts/minecraft.forge189.baked-model.json) has four origins across the DSL and TSV. |
| [Forge 1.12.2 → 1.16.5](pipelines/forge-1.12.2-to-forge-1.16.5.json) | 30 | 0 | 558 | Block properties, rendering, chunk and entity types. Fifteen [alias groups](contracts/minecraft.forge1122.slab-type.json) include intermediate spellings and refuse automatic inversion. |
| [Forge 1.16.5 → 1.18.2](pipelines/forge-1.16.5-to-forge-1.18.2.json) | 135 | 5 | 1,862 | Screens, server management, chat, palettes, chunk storage and world generation from the MCP table. [AgeableMob](contracts/minecraft.forge1165.ageable-mob.json), DirtPathBlock, MobBucketItem, WeightedRandom and BinomialDistributionGenerator also have Official origins. |
| [Forge 1.18.2 → 1.19.2](pipelines/forge-1.18.2-to-forge-1.19.2.json) | 7 | 1 | 197 | Literal rows in `EXTRA_CLASS_RENAMES` cover models, input, overlays, GUI, targeting and ore. [MutableComponent](contracts/minecraft.mutable-component.json) has one TSV origin and six additional Kotlin origins. |
| [Forge 1.19.2 → 1.20.1](pipelines/forge-1.19.2-to-forge-1.20.1.json) | 0 | 11 | 12 | The eleven [paired renames](contracts/minecraft.atlas-set.json) now require the backport TSV as well as Kotlin evidence. BuiltInRegistries still needs per-member review. |
| [Forge 1.20.1 → 1.19.2](pipelines/forge-1.20.1-to-forge-1.19.2.json) | 1 | 0 | 2 | [BambooStalkBlock](contracts/minecraft.forge1201backport.bamboo-block.json) binds to `TYPE_RENAMES` only. ItemDisplayContext has a hand-written reverse reference. |
| [Fabric 1.20.1 → 1.21.1](pipelines/fabric-1.20.1-to-fabric-1.21.1.json) | 3 | 0 | 3 | `h1TypeRenames` covers tooltip context, tooltip data and [FoodComponent](contracts/fabric.fabric1201.food-component.json) in Yarn. |
| [Fabric 1.21.1 → 26.1.2](pipelines/fabric-1.21.1-to-fabric-26.1.2.json) | 57 | 0 | 57 | 52 direct Yarn entries from `curatedCoreTypes` and five Official-stage or Fabric API entries from `pass2FqnMap`. The source namespace must be known. |

### Fabric inputs and pending routes

The 1.21.1 provider runs the Yarn-to-Official pass before the 26.1.2 API pass.
For example, the first hop's food type is the second hop's Yarn input for
[FoodProperties](contracts/fabric.fabric1211.food-properties.json). Each hop
requires its own proof. For identifiers, Yarn `net.minecraft.util.Identifier`
first becomes the intermediate `net.minecraft.resources.ResourceLocation`.
Only the [Official-stage pair](contracts/fabric.fabric1211.identifier.json)
binds to the final `net.minecraft.resources.Identifier`. No direct Yarn
shortcut is inferred. Identity rows, nested aliases and the context-sensitive
PoseStack conversion remain outside these contracts.

| Requested Fabric pair | Status in this checkout |
| --- | --- |
| 1.18.2 ↔ 1.19.2 | Pending in both directions. No registered route or pinned provider. |
| 1.19.2 ↔ 1.20.1 | Pending in both directions. No registered route or pinned provider. |
| 1.20.1 ↔ 1.21.1 | Forward source reviewed. Reverse implementation pending. |
| 1.21.1 ↔ 26.1.2 | Forward source reviewed. Reverse implementation pending. |
| 26.1.2 ↔ 26.2 | Pending in both directions. No registered route or pinned provider. |

The first five Forge pairs also lack a registered reverse provider. No new
executable routes, packs or SDK profiles are declared here.

## How the evidence is checked

- `fml-owners` reads the retained suffixes in `fml-public-owners-1710-to-189.txt`.
  The checker verifies the prefix constants, resource reference and relocation
  expression in `Forge1710To189FmlImports.kt`. Wildcard package records stay
  separate from type candidates. A type match says nothing about member parity.
- `kotlin-type-map:<name>` reads a single literal `mapOf` or `linkedMapOf`
  declaration in a named directional source. Each row must contain two quoted
  qualified names and a trailing comma. Duplicate keys, computed values,
  missing terminators and multiple matching declarations fail the scan.
  Code and literal searches remain available. These are static observations.
- A merge may list `additionalTables`. Each source must bind once in the
  declared tables, every table must contribute, and the complete set of
  origins must agree. A parallel implementation map may repeat a table row.
  A conflicting target, competing table owner or unlisted origin blocks the
  contract. A merge's reverse has no result, even with all positive proofs.
- The [1.18.1 pin](development/forge-1.18.1-to-forge-1.19.2.json) names the
  [entity-join pair](contracts/forge.entity-join-level-event.json) in a
  `typeObservations` entry. The checker compares the live pair with the
  pinned provider selection and the exact `ForgeEventAccessors.kt` row.
  This observation creates no 1.18.1 projection. The pinned NeoForge backport
  references are checked independently against their own revision.
- The 1.18.2 [StructureManager conflict](LEGACY_FORGE_UNIFICATION_AUDIT.md)
  remains pending. The TSV points to `world.level.StructureManager` and
  Kotlin points to `templatesystem.StructureTemplateManager`. The inventory
  records both exact answers under `pendingTypeConflicts`. A changed or
  missing conflict fails validation. Neither answer can bind or appear as
  a shadow rule. The shadow report preserves the disagreement.
- The shadow export only includes reviewed rows from the new source adapters.
  It checks each owning contract and each declared reverse table link.
  Duplicate and unknown contract references fail per route. One ID may be
  linked in each of the two independently evidenced directions.

## Reproduce locally

```sh
python -B scripts/rules.py check --snapshots
python -B scripts/rules.py contracts --route forge-1.18.2-to-forge-1.19.2 --find minecraft.mutable-component
python -B scripts/rules.py contracts --route fabric-1.21.1-to-fabric-26.1.2 --find fabric.fabric1211.identifier
python -B -m unittest scripts/tests/test_contract_consistency.py scripts/tests/test_rule_catalog.py scripts/tests/test_unified_rule_v2.py
```

The snapshot check needs both pinned commits in the local Git object database.
The unit tests use local sources and synthetic Git responses for drift controls.
No command above executes the inspected backend.
