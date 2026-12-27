# Legacy & Adjacent Forge Backends Unification Audit

This historical audit describes its stated baselines. For current counts,
Kotlin map bindings, multi-table merges and pending conflicts, see
[Forge and Fabric type contracts](ADJACENT_CONTRACTS.md).

This audit inventories the 7 adjacent Forge migration backends (`forge@1.7.10` through `forge@1.20.1`, including the `1.20.1 -> 1.19.2` backport) against ModPorter's component catalog, declarative pipeline inventories (`docs/rules/pipelines/*.json`), bidirectional review contracts (`docs/rules/contracts/*.json`), `registeredRuleIds` telemetry, and structured `RuleRefusal` coverage.

All table counts, candidate classifications, and collision sets below were extracted directly from `scripts/rules.py` and `scripts/rule_contracts.py` against the working tree baseline (`e98de8eb9`).

## 1. Executive Summary

At baseline (`e98de8eb9`), ModPorter registered **11 live routes**, **3 development edges**, and **17 declarative contracts** (`13` across the 7 Forge backends below; `4` across NeoForge `1.20.1 -> 1.21.1 -> 26.1.2`). Across the 7 Forge backends, **5,850 type-pair source entries** existed in declared tables, yet only **13** (`0.22%`) were backed by reviewed declarative contracts, and **zero** forward contracts existed on `forge-1.20.1-to-forge-1.19.2`.

Key structural gaps identified:

1. **Sparse declarative contract coverage across legacy Forge hops**: `1.7.10 -> 1.8.9`, `1.8.9 -> 1.12.2`, and `1.16.5 -> 1.18.2` each carried only a single reviewed contract despite hundreds to thousands of verified type mappings.
2. **Incomplete `1.19.2 <-> 1.20.1` bidirectional pairing**: Both routes declare 12-row `class-renames.tsv` tables sharing 11 exact inverse pairs, plus 1 forward-only registry-owner delta (`BuiltinRegistries -> BuiltInRegistries`) and 1 backport-owned enum delta (`ItemDisplayContext -> ItemTransforms$TransformType`), yet only 3 pairs were contracted.
3. **`registeredRuleIds` gap on oldest legacy backends**: `forge-1.7.10-to-forge-1.8.9` and `forge-1.8.9-to-forge-1.12.2` do not override `Pass.registeredRuleIds` on any pass, whereas `1.12.2 -> 1.16.5` through `1.20.1 -> 1.19.2` do (with one early-return omission in `Forge1165To1182TypedApiPass`).
4. **Uneven structured `RuleRefusal` adoption**: Only `forge-1.20.1-to-forge-1.19.2` systematically emits structured `RuleRefusal` records across all rewriters (`165` occurrences across 9 files); `1.12.2 -> 1.16.5` emits `RuleRefusal` in 2 observed-analysis guards; the other 5 Forge backends rely on `PassResult.errors` or silent preservation without structured `RuleRefusal` objects.
5. **Hardcoded Kotlin type-rename maps drifting from declared tables**: Three backends keep hardcoded Kotlin type-rename maps outside `.tsv`/`.rules` tables (`FORGE_CLASS_MOVES` in `1.16.5 -> 1.18.2`, `EXTRA_CLASS_RENAMES` in `1.18.2 -> 1.19.2`, and `BambooStalkBlock -> BambooBlock` in `1.20.1 -> 1.19.2`), including one confirmed override of a stale TSV row (`templatesystem.StructureManager` in `1.18.2 -> 1.19.2`).

## 2. Route-by-Route Inventory Matrix

| Route | Module | Pack (Rev) | Source Files | Declared Tables (`role`) | `typeSources` | Unique 1:1 | Collisions (`ambiguousDestinations`) | Generated Helpers | Baseline Contracts |
| --- | --- | --- | ---: | --- | ---: | ---: | ---: | ---: | ---: |
| `forge-1.7.10-to-forge-1.8.9` | `backend-forge-1710` | `forge1710-forge189` (11) | 134 | `forge1710-189-api.rules` (`dsl`), `forge1710-189-renames.tsv` (`mapping`), `forge1710-mcp-names.tsv` (`index`), `forge189-hidden-fields.tsv` (`index`) | 36 | 16 (`constraints` via DSL) | 0 (`0`) | 20 (`$C.*`) | 1 |
| `forge-1.8.9-to-forge-1.12.2` | `backend-forge-189` | `forge189-forge1122` (3) | 57 | `forge189-1122-api.rules` (`dsl`), `forge189-1122-auto-events.rules` (`dsl`), `forge189-1122-class-moves.tsv` (`type-pairs`), `forge189-1122-renames.tsv` (`mapping`), 4 `index` TSVs | 392 | 344 (`type-pairs`) + 17 (`dsl`) | 6 rows across 2 targets (`1` multi-source) | 26 (`$C.*`) | 1 |
| `forge-1.12.2-to-forge-1.16.5` | `backend-forge-1122` | `forge1122-forge1165` (2) | 313 | `class-renames.tsv` (`type-pairs`) | 613 | 556 | 57 rows across 26 targets (`26`) | 0 | 3 |
| `forge-1.16.5-to-forge-1.18.2` | `backend-forge-1165` | `forge1165-forge1182` (2) | 16 | `class-renames.tsv` (`type-pairs`), `official-1165-to-1182-classes.tsv` (`type-pairs`), `field-renames.tsv.gz` (`mapping`), `method-renames.tsv.gz` (`mapping`), `srg-1182.tsv.gz` (`index`) | 4,602 | 4,534 | 70 rows across 34 targets (`32` multi-source) | 0 | 1 |
| `forge-1.18.2-to-forge-1.19.2` | `backend-forge-1182` | `forge1182-forge1192` (1) | 16 | `class-renames.tsv` (`type-pairs`), `field-renames.tsv.gz` (`mapping`), `method-renames.tsv.gz` (`mapping`), `srg-1192.tsv.gz` (`index`) | 197 | 188 | 9 rows across 4 targets (`4`) | 0 | 4 |
| `forge-1.19.2-to-forge-1.20.1` | `backend-forge-1192` | `forge1192-forge1201` (1) | 18 | `class-renames.tsv` (`type-pairs`), `field-renames.tsv.gz` (`mapping`), `method-renames.tsv.gz` (`mapping`), `srg-1201.tsv.gz` (`index`) | 12 | 12 | 0 (`0`) | 0 | 3 |
| `forge-1.20.1-to-forge-1.19.2` | `backend-forge-1201-to-1192` | `forge1201-forge1192` (1) | 21 | `class-renames.tsv` (`type-pairs`), `srg-1192.tsv.gz` (`index`) | 12 | 12 | 0 (`0`) | 0 | 0 (3 inbound reverse refs) |

## 3. `registeredRuleIds` and `RuleRefusal` Coverage Audit

| Route | `registeredRuleIds` Coverage | `RuleRefusal` Coverage | Refusal & Guard Mechanism Today |
| --- | --- | --- | --- |
| `forge-1.7.10-to-forge-1.8.9` | **None** (`0` of 5 active passes override `registeredRuleIds`; emits ad-hoc `Change.ruleId` strings) | **None** (`0` usages of `RuleRefusal`) | `Forge1710To189Directions` and `Forge1710To189VanillaMembersPass` collect string `refused` lists and surface them via `PassResult.errors`; `Forge1710To189FmlPass` rolls back writes on unresolved FML imports. |
| `forge-1.8.9-to-forge-1.12.2` | **None** (`0` of 7 active passes override `registeredRuleIds`) | **None** (`0` usages of `RuleRefusal`) | `Forge189To1122TypedApiPass` and `Forge189HookContracts` suppress writes and emit `PassResult.errors` on unresolved hooks or SDK mismatches. |
| `forge-1.12.2-to-forge-1.16.5` | **Full** (4 whole-mod `--sdk-lock` passes + all opt-in / native-pair passes declare `registeredRuleIds`) | **Partial** (`RuleRefusal` used in `ActionResultObservedAnalyze.kt` and `LootObservedAnalyze.kt`) | Observed-analysis stages emit structured `RuleRefusal`; main `--sdk-lock` `Forge1122To1165TypedApiPass` reports blocking failures via `PassResult.errors`. |
| `forge-1.16.5-to-forge-1.18.2` | **Full** (all 5 passes declare `registeredRuleIds`; merged by `Pipeline`, though the direct early return at `Forge1165To1182TypedApiPass.kt:77` omits `registeredRuleIds = registeredRuleIds`) | **None** (`0` usages of `RuleRefusal`) | Stale 1.16.5 imports checked in `Forge1165To1182FmlValidationPass` via `PassResult.errors`; no structured `RuleRefusal` records on shadowed or missing targets. |
| `forge-1.18.2-to-forge-1.19.2` | **Full** (all 5 passes declare `registeredRuleIds`; 10 semantic rule IDs in `Forge1182SemanticRewriters.ALL_RULE_IDS`) | **None** (`0` usages of `RuleRefusal`) | Forbidden 1.18.2 imports and missing SDK report via `PassResult.errors`; `acceptedMatches` populated across typed/validation/runtime-contract passes. |
| `forge-1.19.2-to-forge-1.20.1` | **Full** (all 5 passes declare `registeredRuleIds`; 19 semantic rule IDs in `Forge1192SemanticRewriters.ALL_RULE_IDS`) | **None** (`0` usages of `RuleRefusal`) | Shadowed/ambiguous/missing-target renames preserve source code cleanly (verified in `Forge1192ToForge1201RuleContractsTest`), and surviving deleted 1.19.2 imports emit `PassResult.errors` in `ValidationPass` rather than structured `RuleRefusal`. |
| `forge-1.20.1-to-forge-1.19.2` | **Full** (all 5 passes declare `registeredRuleIds`; 37 fine-grained rule IDs in `TypedApiPass`) | **Full (Gold Standard)** (`165` occurrences across 9 production files) | `Forge1201NameResolution` + all rewriters explicitly check SDK presence, lexical/top-level/package-root shadowing, and overload/override safety, emitting structured `RuleRefusal` records on every unproved input. |

## 4. Table Collisions, Cross-Table Duplication, and Kotlin Drift Findings

### 4.1 `forge-1.7.10-to-forge-1.8.9`
- **No collisions** (`0` ambiguous destinations).
- Of 36 `== type` entries in `forge1710-189-api.rules`:
  - `20` target generated compatibility helpers (`$C.*`), ineligible for `rename-type`.
  - `1` (`net.minecraft.util.ChunkCoordinates checked -> net.minecraft.util.BlockPos`) carries the DSL `checked` modifier on its header token, making it direction-specific rather than a raw table `rename-type`.
  - `9` are third-party mod API relocations (IC2 and Thaumcraft 4 -> 5), excluded from vanilla/Forge SDK contracts.
  - `6` are clean 1:1 vanilla/Forge/Guava SDK type pairs (`ForgeDirection`, `EntityClientPlayerMP`, `GuiPlayerInfo`, `IEntitySelector`, `SlotFurnace`, `IUpdatePlayerListBox`).

### 4.2 `forge-1.8.9-to-forge-1.12.2`
- **2 cross-table collisions** between `forge189-1122-api.rules` (`dsl`) and `forge189-1122-class-moves.tsv` (`type-pairs`):
  1. `net.minecraft.block.BlockDirectional -> net.minecraft.block.BlockHorizontal` is duplicated verbatim in both tables (`origins=2` for the same source string).
  2. `net.minecraft.client.renderer.block.model.IBakedModel` receives 4 origins across 2 tables: `IFlexibleBakedModel`, `IPerspectiveAwareModel`, `ISmartItemModel` in `forge189-1122-api.rules` and `net.minecraft.client.resources.model.IBakedModel` in `forge189-1122-class-moves.tsv`. Because `rule_contracts.py` requires all merged origins of a `merge-types` contract to reside in a single `table`, neither collision can be bound to one table until table ownership is consolidated.
- All remaining `344` rows in `forge189-1122-class-moves.tsv` and `17` non-helper DSL rows in `forge189-1122-api.rules` are clean 1:1 type mappings.

### 4.3 `forge-1.12.2-to-forge-1.16.5`
- **26 many-to-one collisions** inside `class-renames.tsv` (`57` rows total), all single-table (`MERGE_OK`):
  - **Genuine semantic consolidations** (eligible for `ONE_WAY` `merge-types` contracts):
    - `FMLCommonSetupEvent` <= `[FMLPreInitializationEvent, FMLInitializationEvent, FMLPostInitializationEvent]`
    - `ForgeRegistries` <= `[GameRegistry, EntityRegistry, ForgeRegistries]`
    - `RotatedPillarBlock` <= `[BlockLog, BlockOldLog, BlockRotatedPillar]` (already contracted)
    - `FlowingFluidBlock` <= `[BlockLiquid, BlockDynamicLiquid, BlockStaticLiquid]`
    - `SnowBlock` <= `[BlockSnow, BlockSnowBlock]`
    - `BlockNamedItem` <= `[ItemSeedFood, ItemSeeds, ItemBlockSpecial]`
    - `Rarity` <= `[EnumRarity, IRarity]`
    - `FollowOwnerGoal` <= `[EntityAIFollowOwner, EntityAIFollowOwnerFlying]`
    - `Inventory` <= `[InventoryBasic, ContainerHorseChest]`
    - `Texture` <= `[AbstractTexture, ITextureObject]`
    - `ClippingHelper` <= `[ICamera, Frustum]`
  - **Transitional/intermediate-name dual rows** (both 1.12.2 and partially migrated names in the same TSV, e.g., `BlockSlab.EnumBlockHalf` + `SlabBlock.EnumBlockHalf -> SlabType`, `GlStateManager.SourceFactor` + `RenderSystem.SourceFactor -> GlStateManager.SourceFactor`): valid one-way merges in table semantics, documented as consolidation debt rather than pure upstream API merges.
  - **Identity rows** (e.g., `net.minecraft.world.chunk.Chunk -> net.minecraft.world.chunk.Chunk`, `net.minecraft.util.text.ITextComponent -> net.minecraft.util.text.ITextComponent`) exist in `class-renames.tsv` and are intentionally excluded from `rename-type` contracts.

### 4.4 `forge-1.16.5-to-forge-1.18.2`
- **All 34 rows of `official-1165-to-1182-classes.tsv` collide cross-table with `class-renames.tsv`**: `class-renames.tsv` maps MCP 1.16.5 -> Official 1.18.2 while `official-1165-to-1182-classes.tsv` maps Official 1.16.5 -> Official 1.18.2. Two entries (`net.minecraft.client.multiplayer.ServerAddress`, `net.minecraft.realms.RealmsServerAddress`) repeat the identical source FQN in both files.
- **Hidden Kotlin map (`FORGE_CLASS_MOVES`)**: `Forge1165To1182Mappings.kt:419-570` defines 150 hardcoded Kotlin class-move entries outside any `.tsv` table (invisible to `rules.py` `type-pairs` scanning), including:
  - Duplicate Kotlin map key `net.minecraftforge.fml.server.ServerLifecycleHooks` (lines 447 and 485), plus entries repeating MCP keys already declared in `class-renames.tsv` (e.g., `Biome$Category` at line 512 vs. `class-renames.tsv:4033`, `Biome$RainType` at line 510 vs. `class-renames.tsv:4035`).
  - Target divergence on `net.minecraft.util.IntRange` and `net.minecraft.util.RangedInteger`: `official-1165-to-1182-classes.tsv:8` maps `IntRange` and `class-renames.tsv:3593` maps `RangedInteger` to `net.minecraft.world.level.storage.loot.IntRange`, whereas `FORGE_CLASS_MOVES` (lines 508–509) maps both to `net.minecraft.util.valueproviders.UniformInt` (and wins in `allClassRenames` merge order).
- **4,534 clean 1:1 MCP -> Official type pairs** exist in `class-renames.tsv` (requiring the `"source-namespace"` guard).

### 4.5 `forge-1.18.2-to-forge-1.19.2`
- **4 single-table many-to-one collisions** in `class-renames.tsv` (`9` rows total, 100% `MERGE_OK`):
  - `Structure` <= `[ConfiguredStructureFeature, StructureFeature]` (contracted)
  - `IClientItemExtensions` <= `[IItemRenderProperties, RenderProperties]` (contracted)
  - `ModelData` <= `[EmptyModelData, IModelData, ModelDataMap]` (contracted in this unification pass)
  - `ModelDataManager` <= `[ForgeModelDataManager, ModelDataManager]` (contracted in this unification pass)
- **Confirmed table vs. Kotlin drift (`EXTRA_CLASS_RENAMES`)**: `Forge1182SemanticRewriters.kt` defines 51 hardcoded entries in `EXTRA_CLASS_RENAMES` checked before `class-renames.tsv`. Notably:
  - `class-renames.tsv:76` maps `net.minecraft.world.level.levelgen.structure.templatesystem.StructureManager -> net.minecraft.world.level.StructureManager` (stale/incorrect; `net.minecraft.world.level.StructureManager` is the 1.19.2 rename of `StructureFeatureManager`).
  - `EXTRA_CLASS_RENAMES` overrides this at runtime to `net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager`.
  - Consequently, `templatesystem.StructureManager` is intentionally **not** contracted against the stale TSV row and is flagged here for future table cleanup.

### 4.6 `forge-1.19.2-to-forge-1.20.1` <-> `forge-1.20.1-to-forge-1.19.2`
- **11 exact bidirectional `class-renames.tsv` pairs** (`Matrix3f`, `Matrix4f`, `Quaternion`/`Quaternionf`, `Vector3d`, `Vector3f`, `Vector4f`, `ClientTelemetryManager`, `Widget`/`Renderable`, `AtlasSet`, `MaterialColor`/`MapColor`, `IForgeTransformation`): all 11 are now backed by guarded contracts on `forge-1.19.2-to-forge-1.20.1` with live verified reverse evidence in `Forge1201TypeAndMemberRewriters.kt`.
- **1 forward-table-only pair**: `net.minecraft.data.BuiltinRegistries -> net.minecraft.core.registries.BuiltInRegistries`. In 1.20.1, `BuiltInRegistries` consolidates registries from both 1.19.2 `net.minecraft.core.Registry` and `net.minecraft.data.BuiltinRegistries`; therefore, the reverse route (`Forge1201EntityWorldBlockRewriters.kt`) performs per-member SDK verification rather than a blind 1:1 class rename, and the contract intentionally omits a 1:1 `reverse` binding.
- **1 backport-table-only pair**: `net.minecraft.world.item.ItemDisplayContext -> net.minecraft.client.renderer.block.model.ItemTransforms$TransformType`. Contracted on `forge-1.20.1-to-forge-1.19.2` with live reverse evidence in `Forge1192EntityAndApiRewriters.kt`.
- **1 Kotlin-only backport entry**: `net.minecraft.world.level.block.BambooStalkBlock -> net.minecraft.world.level.block.BambooBlock` exists in `Forge1201TypeAndMemberRewriters.TYPE_RENAMES` but is absent from `forge-1.20.1-to-forge-1.19.2/class-renames.tsv` (flagged for future table alignment).

## 5. Unification Coverage Summary & Roadmap

### 5.1 Declarative Contract Coverage (Baseline vs. Unified — M1–M4)

| Route | Baseline (`e98de8eb9`) | Unified Total | Guarded `rename-type` | One-Way `merge-types` | Live / Snapshot Reverse Refs |
| --- | ---: | ---: | ---: | ---: | ---: |
| `forge-1.7.10-to-forge-1.8.9` | 1 | 6 | 6 | 0 | 0 |
| `forge-1.8.9-to-forge-1.12.2` | 1 | 30 | 30 | 0 | 0 |
| `forge-1.12.2-to-forge-1.16.5` | 3 | 38 | 27 | 11 | 0 |
| `forge-1.16.5-to-forge-1.18.2` | 1 | 31 | 31 | 0 | 0 |
| `forge-1.18.2-to-forge-1.19.2` | 4 | 28 | 24 | 4 (100% of table merges) | 0 |
| `forge-1.19.2-to-forge-1.20.1` | 3 | 12 | 12 (100% of table) | 0 | 11 (`forge-1.20.1-to-forge-1.19.2`) |
| `forge-1.20.1-to-forge-1.19.2` | 0 | 1 | 1 (100% of unique table rows) | 0 | 1 (`forge-1.19.2-to-forge-1.20.1`) |
| **7 Legacy/Adjacent Forge Subtotal** | **13** | **146** | **131** | **15** | **12** |
| `forge-1.20.1-to-neoforge-1.21.1` | 1 | 53 | 53 (100% of `class-renames.json`) | 0 | 0 |
| `neoforge-1.21.1-to-neoforge-26.1.2` | 3 | 56 | 53 + 1 `append-literal` | 2 (100% of `api-types.json` merges) | 2 (dev snapshots) |
| `fabric-1.20.1-to-fabric-1.21.1` | 0 | 0 | 0 (`tables: {}` on `origin/main`) | 0 | 0 |
| `fabric-1.21.1-to-fabric-26.1.2` | 0 | 0 | 0 (`tables: {}` on `origin/main`) | 0 | 0 |
| **Repository Total** | **17** | **255** | **237 + 1 `append-literal`** | **17** | **14** |

> **Fabric table status (`origin/main`)**: Both `docs/rules/pipelines/fabric-1.20.1-to-fabric-1.21.1.json` and `docs/rules/pipelines/fabric-1.21.1-to-fabric-26.1.2.json` declare `"tables": {}` (all rewrites currently live inside `directionSpecific` Kotlin passes with no resource tables). Because `rule_contracts.py` strictly requires every contract to bind to a live declared table, zero Fabric contracts can be created without refactoring production Fabric backends (explicitly out of scope for non-invasive contract unification).

### 5.2 Cross-Backend Contract & Negative Test Suites Added

Each of the 7 Forge backends now includes a self-contained JUnit rule-contract suite using synthetic paired SDKs (requiring zero external Minecraft downloads) that verifies positive matches, unrelated user symbols with identical simple names, and missing-target / shadowed-owner / forbidden-import refusals:

- `backends/forge-1.7.10-to-forge-1.8.9/src/test/kotlin/com/modporter/routes/Forge1710To189RuleContractsTest.kt`
- `backends/forge-1.8.9-to-forge-1.12.2/src/test/kotlin/com/modporter/rules/forge189to1122/Forge189To1122RuleContractsTest.kt`
- `backends/forge-1.12.2-to-forge-1.16.5/src/test/kotlin/com/modporter/rules/forge1122to1165/Forge1122To1165RuleContractsTest.kt`
- `backends/forge-1.16.5-to-forge-1.18.2/src/test/kotlin/com/modporter/rules/forge1165to1182/Forge1165To1182RuleContractsTest.kt`
- `backends/forge-1.18.2-to-forge-1.19.2/src/test/kotlin/com/modporter/rules/forge1182to1192/Forge1182ToForge1192RuleContractsTest.kt`
- `backends/forge-1.19.2-to-forge-1.20.1/src/test/kotlin/com/modporter/rules/forge1192to1201/Forge1192ToForge1201BidirectionalContractsTest.kt`
- `backends/forge-1.20.1-to-forge-1.19.2/src/test/kotlin/com/modporter/rules/forge1201to1192/Forge1201ToForge1192BidirectionalContractsTest.kt`

## 6. Drift Remediation Catalog (Deferred Production Remediation Plan)

The three table-vs-Kotlin drifts below were confirmed directly against `origin/main` (`e98de8eb9`). They are intentionally **not** modified in this non-invasive unification branch so production rewrite behavior and native `Strict` caches remain completely unaffected (`check_components.plan` `routes: []`). Each item below gives exact coordinates and a safe, standalone remediation plan for a dedicated backend PR.

### 6.1 Drift 1 — Stale `templatesystem.StructureManager` TSV Row & `EXTRA_CLASS_RENAMES` Override (`forge-1.18.2-to-forge-1.19.2`)
- **Affected files & lines**:
  - `backends/forge-1.18.2-to-forge-1.19.2/src/main/resources/routes/forge1182to1192/class-renames.tsv:76` maps `net.minecraft.world.level.levelgen.structure.templatesystem.StructureManager -> net.minecraft.world.level.StructureManager` (stale/wrong target; `net.minecraft.world.level.StructureManager` is the 1.19.2 rename of `StructureFeatureManager`).
  - `backends/forge-1.18.2-to-forge-1.19.2/src/main/kotlin/com/modporter/rules/forge1182to1192/Forge1182SemanticRewriters.kt:194-245` (`EXTRA_CLASS_RENAMES`, checked before `mappings.classRenames` at lines `773` and `6025`) overrides line 76 at runtime to `net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager` (line 242) and maps `net.minecraft.world.level.StructureFeatureManager -> net.minecraft.world.level.StructureManager` (line 241).
- **Remediation plan**:
  1. Fix `class-renames.tsv:76` to `net.minecraft.world.level.levelgen.structure.templatesystem.StructureManager -> net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager` and append `net.minecraft.world.level.StructureFeatureManager -> net.minecraft.world.level.StructureManager`.
  2. Migrate the remaining non-identity, non-overlapping entries of `EXTRA_CLASS_RENAMES` into `class-renames.tsv` (keeping identity anchors and multi-source `MutableComponent` subclasses explicitly classified as `ONE_WAY` merges or guarded semantic rules).
  3. Add declarative contracts `minecraft.forge1182.structure-template-manager.json` and `minecraft.forge1182.structure-manager.json`, add a synthetic-SDK regression test covering both `StructureManager` and `StructureFeatureManager` in the same compilation unit, and re-run `forge-1.18.2-to-forge-1.19.2` `Strict` native gates (`:backend-forge-1182:test` + affected native mods).

### 6.2 Drift 2 — Hardcoded `FORGE_CLASS_MOVES` (150 Entries), Duplicate Key, and `IntRange`/`RangedInteger` Divergence (`forge-1.16.5-to-forge-1.18.2`)
- **Affected files & lines**:
  - `backends/forge-1.16.5-to-forge-1.18.2/src/main/kotlin/com/modporter/rules/forge1165to1182/Forge1165To1182Mappings.kt:419-570` (`FORGE_CLASS_MOVES`, merged over TSVs at line 930).
  - Duplicate Kotlin map key: `net.minecraftforge.fml.server.ServerLifecycleHooks` appears identically at lines `447` and `485`.
  - Redundant MCP keys duplicating `class-renames.tsv`: e.g. `net.minecraft.world.biome.Biome$RainType` (line `510` vs. `class-renames.tsv:4035`) and `net.minecraft.world.biome.Biome$Category` (line `512` vs. `class-renames.tsv:4033`).
  - Target divergence: `FORGE_CLASS_MOVES` maps both `net.minecraft.util.IntRange` (line `508`) and `net.minecraft.util.RangedInteger` (line `509`) to `net.minecraft.util.valueproviders.UniformInt`, overriding `official-1165-to-1182-classes.tsv:8` (`IntRange -> net.minecraft.world.level.storage.loot.IntRange`) and `class-renames.tsv:3593` (`RangedInteger -> net.minecraft.world.level.storage.loot.IntRange`).
- **Remediation plan**:
  1. Remove the duplicate `ServerLifecycleHooks` key at line 485 and verify whether `net.minecraft.util.IntRange` / `RangedInteger` in real 1.16.5 Mojmap/MCP SDKs correspond to `UniformInt` (worldgen `IntProvider`) or `loot.IntRange` (loot tables) — split by owner/usage site or document the exact authoritative target in one single place rather than conflicting across TSV and Kotlin map.
  2. Extract the clean Forge-package relocations (`net.minecraftforge.*`) into a dedicated declared table `forge-class-moves.tsv` registered in `docs/rules/pipelines/forge-1.16.5-to-forge-1.18.2.json` (`"role": "type-pairs"`), leaving only explicitly justified semantic/compatibility overrides in Kotlin.
  3. Bind reviewed contracts to the new `forge-class-moves.tsv` table, fix the direct-call `registeredRuleIds` early return at `Forge1165To1182TypedApiPass.kt:77`, and re-verify `:backend-forge-1165:test` + `Strict` 1.16.5 -> 1.18.2 native suite.

### 6.3 Drift 3 — Kotlin-Only `BambooStalkBlock -> BambooBlock` Absent from Backport Table (`forge-1.20.1-to-forge-1.19.2`)
- **Affected files & lines**:
  - `backends/forge-1.20.1-to-forge-1.19.2/src/main/kotlin/com/modporter/rules/forge1201to1192/Forge1201TypeAndMemberRewriters.kt:44` defines `"net.minecraft.world.level.block.BambooStalkBlock" to "net.minecraft.world.level.block.BambooBlock"` inside `TYPE_RENAMES` (and already covered by `Forge1201ToForge1192RuleContractsTest.kt:2527-2576`).
  - `backends/forge-1.20.1-to-forge-1.19.2/src/main/resources/routes/forge1201to1192/class-renames.tsv` omits this row (only declares 12 rows: the 11 paired `1.19.2 <-> 1.20.1` classes + `ItemDisplayContext`), making `BambooStalkBlock` invisible to `rules.py` type-pair scanning and unbindable by `docs/rules/contracts/*.json`.
- **Remediation plan**:
  1. Append `net.minecraft.world.level.block.BambooStalkBlock\tnet.minecraft.world.level.block.BambooBlock` to `backends/forge-1.20.1-to-forge-1.19.2/src/main/resources/routes/forge1201to1192/class-renames.tsv` (and load `TYPE_RENAMES` from `class-renames.tsv` or add a unit test asserting exact set equality between `TYPE_RENAMES` and `class-renames.tsv` minus `ItemDisplayContext`).
  2. Add guarded contract `docs/rules/contracts/minecraft.forge1201backport.bamboo-block.json` (`operation: "rename-type"`, intentionally no 1:1 `reverse` unless `1.19.2 -> 1.20.1` adds a matching guarded `BambooBlock -> BambooStalkBlock` rename, since 1.20.1 split bamboo into `BambooBlock` + `BambooStalkBlock`).
  3. Re-verify `python3 -B scripts/rules.py check`, `:backend-forge-1201-to-1192:test`, and `forge-1.20.1-to-forge-1.19.2` `Strict` native gates.

### 6.4 Additional Structural Hygiene Tasks
- Resolve the `BlockDirectional -> BlockHorizontal` cross-table duplication and `IBakedModel` 4-way split across `forge189-1122-api.rules` and `forge189-1122-class-moves.tsv` (`forge-1.8.9-to-forge-1.12.2`).
- Adopt `Pass.registeredRuleIds` on `forge-1.7.10-to-forge-1.8.9` and `forge-1.8.9-to-forge-1.12.2` passes, and unify structured `RuleRefusal` reporting across pre-backport Forge backends.
- Extract declarative type/member tables for `fabric-1.20.1-to-fabric-1.21.1` and `fabric-1.21.1-to-fabric-26.1.2` once concurrent Fabric backend work stabilizes so Fabric routes can participate in `docs/rules/contracts/*.json`.
