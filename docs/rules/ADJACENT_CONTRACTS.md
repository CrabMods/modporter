# Forge and Fabric type contracts

A contract owns a source operation on one registered route. The checker derives
two **review-only** projections. A reverse projection by itself establishes
neither a reverse implementation nor an SDK or runtime result. A
`reverse.source` reference identifies inspected implementation text. When
`reverse.table` is present the inverse row must also bind independently.

## Integration with the registered catalog

The 1,007-contract baseline gained 3,563 contracts and 12 revisions. Eleven
revisions require an independent inverse table match. The twelfth groups
seven [MutableComponent](contracts/minecraft.mutable-component.json) origins
across the TSV and Kotlin map and refuses inversion. The live NeoForge
[ResourceLocation](contracts/minecraft.resource-location.json) reverse
reference stays on `Neo2612To1211ApiPass.kt`. The older
`BackportIdentifierPass.kt` reference does not describe this checkout.

The unified-v2 documents gained 3,551 exact contract links. Eight Kotlin-only
Forge relations have no corresponding shadow row. Four Fabric contracts
cover the Official stage only (game rules, GUI graphics, identifiers and
level loading). Their existing one-way shadows also accept the Yarn input,
so attaching a single-stage contract would misstate the source set. Each
of those shadows and the context-sensitive pose-stack shadow must cite both
source files and match both literal stages. No direct Yarn shortcut or
reverse mapping follows from these checks.

The wave counts and revision comparisons below describe their original
snapshots. The pending tag mappings remain excluded from the contracts.
Existing unlinked TSV shadows do not establish a reviewed inverse.

## Wave 4 coverage against `f84a67e89`

The catalog grew from 4,220 to **4,570 contracts**. All 350 additions are
guarded type renames. The totals are 4,511 renames, 58 one-way merges and
one literal operation. No existing binding or reverse reference changed.
A table match still requires a resolved, accessible type in the target SDK.
It grants no member, constructor, enum, wire format or runtime equivalence.

| Forge owner | Added | Total | Source and review boundary |
| --- | ---: | ---: | --- |
| [1.7.10 → 1.8.9](pipelines/forge-1.7.10-to-forge-1.8.9.json) | 112 | 301 | The retained FML list supplies 38 common loader, 15 discovery, 37 network, 21 client and one server owner. The 22 nested owners retain dots, as in [ClientHello](contracts/forge.forge1710.fml-handshake-message-client-hello.json). |
| [1.8.9 → 1.12.2](pipelines/forge-1.8.9-to-forge-1.12.2.json) | 2 | 343 | [Product](contracts/minecraft.forge189.cartesian-product.json) and [ProductIterator](contracts/minecraft.forge189.cartesian-product-product-iterator.json) retain binary nesting. The enclosing `Cartesian` and both descendants match forward class-move lines 266–268 and backport lines 255–257 at `5fc0711cd84b`. |
| [1.12.2 → 1.16.5](pipelines/forge-1.12.2-to-forge-1.16.5.json) | 0 | 558 | The six unbound non-identity rows still have no exact opposite in `d60dc7db38c0`. See the recheck below. |
| [1.16.5 → 1.18.2](pipelines/forge-1.16.5-to-forge-1.18.2.json) | 236 | 2,293 | 123 top-level and 113 nested MCP owners. Require namespace proof even when the simple name survives the move. |

**FML.** `Forge1710To189FmlImports.kt` lines 10–15 and 27–49 bind the two
prefixes and exact suffixes. Limit review to explicit non-static type imports
and qualified annotations with loader proof. Wildcard packages and static
members are outside these records. At `53a018ba8e3b`, `JavaBackport.kt`
lines 19–20 and 74–75 still reject FML imports other than `common.Mod`.

**Class moves.** At 1.8.9, `BlockDirectional → BlockHorizontal` occurs both
in TSV line 1 and `forge189-1122-api.rules` lines 3457–3458. Even with the
opposite row at line 2, two primary owners prevent a binding. Leave the 13
anonymous classes and line 9's `GuiAchievements → GuiEditStructure` pending.

**MCP to Official.** The 236 additions cover Blaze3D (47), client settings,
input and colors (30), GUI (39), networking and chat (42), resources and
packs (9), items and block entities (27), loot builders (21), core and
geometry (11), lighting (8) and chunk storage (2). In particular,
[Item$Properties](contracts/minecraft.forge1165.world-item-properties.json)
and [ItemProperties](contracts/minecraft.forge1165.item-properties.json)
belong to different packages. The [layer](contracts/minecraft.forge1165.layer-light-engine.json)
and [level](contracts/minecraft.forge1165.level-light-engine.json) light
engines also have distinct source owners.

For each pair and each enclosing owner, compare `class-renames.tsv` against
`official-1165-to-1182-classes.tsv`, then require the exact opposite in
`routes/forge1182to1165/class-renames.tsv` at `a3d62ed44891`. Check
`ambiguous-exclusions.tsv` and both Kotlin class maps too. The forward
`Forge1165To1182Mappings.kt` lines 22–26 and reverse
`Forge1182ToForge1165Mappings.kt` lines 40–43 apply extra moves after the
tables. None of the 236 pairs relies on a guessed enclosing type.

**Pending tag conflict.** Forward line 3408 maps `net.minecraft.tags.ITag`
to `net.minecraft.tags.Tag`. Backport line 2112 agrees in reverse. The
forward Kotlin map at lines 521–529 instead selects `TagKey` for both
`ITag` and `Tag`, and retains seven `Tag$…` identities. The exact lookup
at line 74 reads this combined map. Backport line 813 of the Kotlin file
lists `TagKey` as unsupported. Hold the outer owner and the seven nested
pairs from TSV lines 3409 and 3411–3416. Line 3410's `ITag$INamedTag`
is already a semantic exclusion. This is a manual finding outside the
registered table scan.

### Wave 3 discrepancies rechecked

The comparisons below keep the original revisions and the newer evidence
separate. The Forge 1.12.2 forward line numbers refer to `class-renames.tsv`
at `f84a67e89`. The 1.16.5 backport uses `d60dc7db38c0`.

| Question | What the two sources say | Review decision |
| --- | --- | --- |
| [ForgeRegistries](contracts/forge.forge1122.registries.json) | Forward lines 15, 17 and 18 collapse `GameRegistry`, `EntityRegistry` and `ForgeRegistries` under `net.minecraftforge.fml.common.registry` to `net.minecraftforge.registries.ForgeRegistries`. Backport comment 2 explicitly excludes the collapse, yet row 21 returns the third origin. `Forge1165To1122TypedApiPass.kt` lines 304–321 skip comments and read data rows. | The row survives the comment. It cannot distinguish the three origins. Keep the one-way merge and reject the inverse. |
| [WorldInfo](contracts/minecraft.forge1122.i-world-info.json) | Forward line 269 ends at `net.minecraft.world.storage.IWorldInfo`. Backport line 187 starts at `net.minecraft.world.storage.IServerWorldInfo` and returns `WorldInfo`. | Keep the forward owner. No inverse row for `IWorldInfo`. |
| [GlStateManager](contracts/minecraft.forge1122.render-system.json) | Forward line 439 ends at `com.mojang.blaze3d.systems.RenderSystem`. Backport line 283 starts at `com.mojang.blaze3d.platform.GlStateManager`. The typed pass checks specific fog calls by name and arity at lines 1784–1826. | The call checks do not invert the class move. Keep the forward owner without a reverse binding. |

The other six unbound sources are `ItemFood`, `GameSettings.Options`,
`ChatFormatting`, `ITextProperties`, `WorldServerDemo` and `renderer.Vector3d`
(lines 140, 190, 203, 204, 583 and 610). None was promoted from the forward
table alone.

**Yarn `1.16.5+build.10`.** The [Wave 3 observations](#cross-branch-observations-and-unresolved-disagreements)
record plural `client.options.KeyBinding` at `1641edf8a966` and singular
`client.option.KeyBinding` at `dbedd96f007a`. The later snapshots differ
in what they accept.

- Fabric → Forge at `f106e3c54de6` refuses both spellings pending proof.
  See `FabricApi.java` lines 65–67, 83 and 240–242 and the two negative
  cases in `FabricToForge1165Test.kt` starting at line 204.
- Forge → Fabric at `0f555a30a2af` identifies intermediary `class_304`
  with singular `option` in `JavaMigration.java` lines 24–25 and 192.
  Its `validation/smoke_runner.py` lines 82–83 require that class in the
  named SDK. This is a check in source. No archive or SDK was inspected here.

Keep the cross-loader relationship pending until the pinned Tiny v2 mapping,
named class and helper signature are verified together. The new Forge-only
[KeyBinding → KeyMapping](contracts/minecraft.forge1165.key-mapping.json)
uses MCP `net.minecraft.client.settings.KeyBinding` (forward line 1394,
backport line 301). Neither Yarn spelling can satisfy that contract.

### Later adjacent snapshots, documentation only

Counts below compare literal **ordered pairs** in each direction's
`src/main/resources/routes/<route>/class-renames.tsv` at the listed commits.
An opposite row reverses both fully qualified names. Totals count rows, so
a many-to-one target may still have one matching opposite. Kotlin-only cases
are discussed separately. These comparisons add no contracts, providers or
development pins. The Fabric 1.19.2 forward route is now registered. Its backport remains unregistered.

| Loader and versions | Forward / backport commits | Forward / backport rows | Exact opposites | Examples and limits |
| --- | --- | ---: | ---: | --- |
| Forge 1.18.2 ↔ 1.19.2 | `f84a67e89` / `43b8f807a3be` | 197 / 192 | 179 | [ChatListener](contracts/minecraft.forge1182.chat-listener.json) moves from `client.gui.chat` to `client.multiplayer.chat` (1 / 1). [EntityJoinWorldEvent → EntityJoinLevelEvent](contracts/forge.entity-join-level-event.json) matches at 144 / 140. |
| Forge 1.19.2 ↔ 1.20.1 | `f84a67e89` / `43b8f807a3be` | 12 / 12 | 11 | Both snapshots contain identical copies of each table (Git blobs `0a1c6a9776b4` / `5ce2ee385fa4`). All six Mojang math → JOML rows match. Line 10 differs by direction. [BuiltinRegistries](contracts/minecraft.builtin-registries.json) requires field checks. [ItemDisplayContext](contracts/minecraft.item-display-context.json) uses hand-written forward evidence and a shared enum domain. |
| Fabric 1.18.2 ↔ 1.19.2 | `3eb2c8659918` / `c299bd695106` | 35 / 34 | 34 | Yarn `structure.StructureManager → structure.StructureTemplateManager` (8 / 8), `RandomDeriver → RandomSplitter` (24 / 23) and Fabric API `ItemTooltipCallback` (31 / 30) match. Forward row 17 is asymmetric. |
| Fabric 1.19.2 ↔ 1.20.1 | `0cd5e1fb22f9` / `bece330aa000` | 54 / 51 | 48 | `OreBlock → ExperienceDroppingBlock` (2 / 2) and `util.registry.RegistryKey → registry.RegistryKey` (50 / 16) match. Six math rows and three nested-type moves need separate treatment. |

- Forge 1.18.2 forward rows 77–78 share `IClientItemExtensions`.
  Backport row 130 selects only `IItemRenderProperties`. Forward rows
  102–103 start at `RenderGameOverlayEvent$Post` and `$Pre`, while reverse
  rows 91–92 end at `$PostLayer` and `$PreLayer`. The Fabric structure pair
  cannot settle the [Forge StructureManager conflict](LEGACY_FORGE_UNIFICATION_AUDIT.md)
  between TSV line 76 and `Forge1182SemanticRewriters.kt` line 242.
- Fabric 1.18.2 row 17 maps `world.gen.random.AbstractRandom` to
  `util.math.random.Random` under `net.minecraft`. The backport's
  `Fabric1192TypedApiPass.kt` lines 103–106 and 760–879 handle
  `java.util.Random` separately. Inferring `AbstractRandom` would lose
  the distinction.
- Fabric 1.19.2 rows 6 and 36–40 target JOML. In the backport,
  `Fabric1201To1192TypedApiPass.kt` lines 214–234 and 256 mark all six
  unsupported. The opposite discrepancy concerns backport rows 6, 9 and
  10. Forward `Fabric1192TypedApiPass.kt` lines 174–175, 3146 and 1494–1549
  handle `ModelTransformation.Mode`, `PlayerPositionLookS2CPacket.Flag`
  and `EntityPredicate.Extended` outside the TSV.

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
`check --snapshots`. The route status table below reflects the current Fabric registrations. A matching pair of names does not establish a round trip.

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
| 1.18.2 ↔ 1.19.2 | [Forward route](pipelines/fabric-1.18.2-to-fabric-1.19.2.json) registered as `EXPERIMENTAL` in v0.5.22 with 35 indexed type pairs. Reverse route unregistered. |
| 1.19.2 ↔ 1.20.1 | Forward route registered. No reverse provider or paired contract. |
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
- `kotlin-type-map:<name>` reads a single active literal `mapOf` or `linkedMapOf`
  declaration in a named directional source. Comments and string contents
  cannot supply declarations. Each row must contain two quoted
  qualified names and a trailing comma. Duplicate keys, computed values,
  missing terminators and multiple matching declarations fail the scan.
  Code and literal searches remain available. These are static observations.
- A merge may list `additionalTables`. Each source must bind once in the
  declared tables, every table must contribute, and the complete set of
  origins must agree. A parallel implementation map may repeat a table row.
  A conflicting target, competing table owner or unlisted origin blocks the
  contract. A merge's reverse has no result, even with all positive proofs.
- The [1.18.1 pin](development/forge-1.18.1-to-forge-1.19.2.json) checks
  a separate development provider. It supplies no 1.18.2 contract evidence.
  NeoForge 26.1.2 → 1.21.1 is a registered reverse route with live evidence.
- The 1.18.2 [StructureManager conflict](LEGACY_FORGE_UNIFICATION_AUDIT.md)
  remains pending. The TSV points to `world.level.StructureManager` and
  Kotlin points to `templatesystem.StructureTemplateManager`. The inventory
  records both exact answers under `pendingTypeConflicts`. A changed or
  missing conflict fails validation. Neither answer can bind. The exporter
  omits the conflicting source and the prior TSV-only shadow was removed.
- The exporter includes the Kotlin origins required by cross-table merges.
  A reviewed merge retains its type-reference guard and reverse refusal.
  No new executable route or backend rewrite is introduced.

## Reproduce locally

```sh
python -B scripts/rules.py check --snapshots
python -B scripts/rules.py contracts --route forge-1.18.2-to-forge-1.19.2 --find minecraft.mutable-component
python -B scripts/rules.py contracts --route fabric-1.21.1-to-fabric-26.1.2 --find fabric.fabric1211.identifier
python -B -m unittest scripts/tests/test_contract_consistency.py scripts/tests/test_rule_catalog.py scripts/tests/test_unified_rule_v2.py
```

The snapshot check needs the pinned development commit in the local Git object database.
The unit tests use local sources and synthetic drift controls.
No command above executes the inspected backend.
