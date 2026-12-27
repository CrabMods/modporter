# Forge and Fabric type contracts

A contract owns a source operation on one registered route. The checker derives
two **review-only** projections. A reverse projection by itself establishes
neither a reverse implementation nor an SDK or runtime result. A
`reverse.source` reference identifies inspected implementation text. When
`reverse.table` is present the inverse row must also bind independently.

## Coverage against `ccbbab129`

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
