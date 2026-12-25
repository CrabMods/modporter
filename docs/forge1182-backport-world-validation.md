# Forge 1.19.2 -> Forge 1.18.2 Backport Validation Summary

> **Verification Tier**: **Linux Candidate Verified (pending final Windows Client Strict)**  
> All runtime checks below were executed on Linux Dedicated Server (`forgeserveruserdev`, Boot #1 initial setup + world save + Boot #2 reopen persistence) with `verified-upstream-and-vanilla.v2` console and game log auditing against a clean vanilla Forge 1.18.2 (40.3.0) baseline control. Final Windows GPU Client Strict acceptance remains pending.

## Route Specification

- **Route ID**: `forge-1.19.2-to-forge-1.18.2` (component backend `backends/forge-1.19.2-to-forge-1.18.2`)
- **Source SDK**: Forge `1.19.2-43.5.0` (official Mojang mappings, Java 17)
- **Target SDK**: Forge `1.18.2-40.3.0` (official Mojang mappings, Java 17, ForgeGradle `6.0.54`, Gradle `8.8`)
- **Producer**: `modporter-0.5.13-all.jar` (`c02811ff3e075bf8880f03a02d0202f494698099b849aa35d48d12af135f00e8`)
- **Components Archive**: `modporter-0.5.13-components.zip` (`f80260f81810192443e43dac7801870a485b3d43fce896534d0d85093098ea3b`)

## Automated Gate Summary

- `python3 -B scripts/rules.py check`: **PASS**
- `python3 -B scripts/check_components.py --base all`: **PASS**
- `:backend-forge-1192-to-1182:test`: **17/17 PASS** (positive + negative contracts for every rule and explicit refusal)
- `routes/forge1192to1182/class-renames.tsv` paired-SDK bytecode check: **188/188 PASS (`bad=0`)**
- `backends/forge-1.19.2-to-forge-1.18.2/validation/smoke_runner.py`: **PASS**
- Vanilla Forge 1.18.2 Dedicated Server Control (Boot #1 + Boot #2 + log audit): **PASS** (`0` blocking diagnostics)

## Verified Real Open-Source Mod Matrix (Linux Candidate Verified)

| Mod | Direction | Upstream Ref | Port / Build | Server Boot #1/#2 & Log Audit | Reverse Round-Trip (`1.19.2` Build) | Candidate JAR SHA-256 |
| --- | --- | --- | --- | --- | --- | --- |
| `ironchest` (`progwml6/ironchest`) | Native `1.19.2 -> 1.18.2` | `1.19` @ `5aefae4` (79 Java files) | PASS / PASS | PASS (`14` blocks, `14` BEs, `21` items, `0` blocking) | PASS | `ad2207295858736be64af016e96d25658628540b6d06cda5426dcd253e26993b` |
| `laserio` (`Direwolf20-MC/LaserIO`) | Native `1.19.2 -> 1.18.2` | `1.19.2` @ `ea93791` (158 changes; runtime dep `Patchouli-1.18.2-71.1`) | PASS / PASS | PASS (`2` blocks, `2` BEs, `16` items, `0` blocking) | N/A | `fcfcc0cbbf9479ef116f8c73e994ae28540436b1b1cfda1c5fa11fc6217a4f67` |
| `torchmaster` (`xalcon/TorchMaster`) | Native `1.19.2 -> 1.18.2` | `mc/1.19.2` @ `f21e231` | PASS / PASS | PASS (`4` blocks, `1` BE, `4` items, `0` blocking) | PASS | `491f4d6758741fe07fc741057c12ded356b45e098b11aed3d1359b0b5e23a8f2` |
| `charginggadgets` (`Direwolf20-MC/ChargingGadgets`) | Native `1.19.2 -> 1.18.2` | `1.19.2-1.9.0` @ `3c472bd` | PASS / PASS | PASS (`1` block, `1` BE, `1` item, `0` blocking) | PASS | `b616541c8beaf98a72a0482fffbcc9b28a8e2c8c2261cfd70de1590156bbe51c` |
| `eyesinthedarkness` (`gigaherz/EyesInTheDarkness`) | Native `1.19.2 -> 1.18.2` | `1.19.2` @ `5f0a612` (custom mob entity + HUD overlay) | PASS / PASS | PASS (`1` entity, `1` item, `0` blocking) | PASS | `39f5496dd128ebd1814d9de273c9aa843d58b400cc4a2b7601afeb41634be597` |
| `elevatormod` (`VsnGamer/ElevatorMod`) | Round-trip `1.18.2 -> 1.19.2 -> 1.18.2` | `1.18.x` @ `c427d06` | PASS / PASS | PASS (`16` blocks, `16` BEs, `16` items, `0` blocking) | N/A | `b002790d25c658f00cabd30b5577c40d82edd805a67a64a83d4c8cdc828045a5` |
| `ironchest` (`progwml6/ironchest`) | Round-trip `1.18.2 -> 1.19.2 -> 1.18.2` | `1.18` @ `842f134` | PASS / PASS | PASS (`14` blocks, `14` BEs, `21` items, `0` blocking) | N/A | `bdc34c76a53f78944078c4dc87940000b5cecd01e887fbd99bf5ef655f82aa00` |

## Verified Fail-Closed Explicit Refusal Matrix (Native 1.19.2)

All 9 mods below were rejected cleanly with zero silent feature drops and zero false passes:

| Mod | Refusal Rule / Category | Root Cause |
| --- | --- | --- |
| `curios` (`TheIllusiveC4/Curios`, `1.19.x`) | `forge1192-1182.unsupported-119-feature` (`MISSING_TARGET_SDK`) | 1.19 `ArgumentTypeInfo`, `ArgumentTypeInfos`, `SingletonArgumentInfo`, `CommandBuildContext` |
| `backpacked` (`MrCrayfish/Backpacked`, `1.19.2`) | `forge1192-1182.unsupported-119-feature` (`MISSING_TARGET_SDK`, `NON_LOSSLESS_FEATURE`) | 1.19 `ArgumentTypeInfo*` + `ProfilePublicKey` |
| `deeperanddarker` (`KyaniteMods/DeeperAndDarker`, `forge-1.19.2`) | `forge1192-1182.target-registry-availability` | 1.19 vanilla content absent in 1.18.2 SDK (`minecraft:deep_dark`, `minecraft:sculk`, `minecraft:reinforced_deepslate`) |
| `farmersdelight` (`vectorwing/FarmersDelight`, `1.19`) | `forge1192-1182.biome-modifier-refusal` + `target-registry-availability` | Forge 1.19 `biome_modifier` JSON + 1.19 `minecraft:mangrove_*` / `minecraft:mud` / `minecraft:packed_mud` |
| `storagedrawers` (`jaquadro/StorageDrawers`, `1.19`) | `forge1192-1182.target-registry-availability` | 1.19 `minecraft:mangrove_*` recipes absent in 1.18.2 SDK |
| `elevatormod` (`VsnGamer/ElevatorMod`, `1.19.2`) | `forge1192-1182.client.baked-model` (`MISSING_TARGET_SDK`, `NON_LOSSLESS_FEATURE`) | 1.19 `IForgeBlock#getAppearance`, `ChunkRenderTypeSet`, `IForgeBakedModel#getRenderTypes` |
| `gravestone` (`henkelmax/gravestone`, `outdated/1.19.2`) | `forge1192-1182.unsupported-119-feature` (`NON_LOSSLESS_FEATURE`) | 1.19 `ProfilePublicKey` chat-signing API |
| `corpse` (`henkelmax/corpse`, `outdated/1.19.2`) | `forge1192-1182.registries.forge-registries-fields` + `unsupported-119-feature` | 1.19 `ENTITY_DATA_SERIALIZERS` wrapper mismatch + `ProfilePublicKey` |
| `mininggadgets` (`Direwolf20-MC/MiningGadgets`, `mc/1.19.2`) | `forge1192-1182.gameplay.apis` (`NON_LOSSLESS_FEATURE`) | `VertexConsumer#putBulkData` 9-arg with non-false `readExistingColor` |

## Implemented Generic Rules Summary

- **Gradle / FML / AT / Resources**: Forge `1.18.2-40.3.0`, pinned ForgeGradle `6.0.54`, Gradle `8.8`, official mappings, `classifier` -> `archiveClassifier.set(...)`, config-time `task replaceResources` Gradle 8 adaptation, publishing plugin/block cleanup (`modrinth`, `curseforge`, `uploadArchives`), exact and range `mods.toml` retargeting (`[1.19.2]` / `[1.19.2,1.20)` -> `[1.18.2,1.19)`), Maven range inclusion validation, `pack.mcmeta` (`9/10` -> `8/9`), `biome_modifier` refusal, and SDK-driven target registry availability checks.
- **Registries, Capabilities & Events**: `ForgeRegistries` / `ForgeRegistries.Keys` inverse renames, `ForgeCapabilities` -> `CapabilityItemHandler`/`CapabilityFluidHandler`/`CapabilityEnergy`, provable `RegisterEvent` (`@SubscribeEvent`, `addListener` -> `addGenericListener`, guarded single-key setup, `Registry.*_REGISTRY`, `CraftingHelper.register`) -> `RegistryEvent.Register<T>`, provable `MissingMappingsEvent` (for-each & `.forEach`) -> split `RegistryEvent.MissingMappings<T>`, `RegisterColorHandlersEvent`, `RegisterParticleProvidersEvent`, `RenderGuiOverlayEvent.Pre/Post` -> `RenderGameOverlayEvent.PreLayer/PostLayer` + `ForgeIngameGui.*_ELEMENT` (26 constants), `VillageSiegeEvent`/`LevelEvent`/`LivingEvent`/`PlayerEvent` accessors.
- **Client Rendering & Gameplay APIs**: `Component` factories + `Component::literal -> TextComponent::new`, lossless `RandomSource -> java.util.Random`, `ModelData` -> `IModelData`/`ModelDataMap`/`EmptyModelData`, `IQuadTransformer` -> `QuadTransformer`, `BakedModel#getQuads` 5->4 arg + `MinecraftForgeClient.getRenderType()`, `ModelEvent`, `IClientItemExtensions` -> `IItemRenderProperties`/`RenderProperties`, `IClientFluidTypeExtensions` -> `Fluid#getAttributes()`, `RegisterKeyMappingsEvent` -> `FMLClientSetupEvent` + `ClientRegistry`, `RegisterClientTooltipComponentFactoriesEvent` -> `FMLClientSetupEvent` + `MinecraftForgeClient`, `RegisterGuiOverlaysEvent` -> `FMLClientSetupEvent` + `OverlayRegistry`, `DataProvider.saveStable` -> `DataProvider.save(Gson, ...)`, `BufferUploader.drawWithShader/draw(buf.end())` -> `buf.end(); BufferUploader.end(buf)` (with `EVALUATION_ORDER_UNSAFE` refusal on complex receivers), `SimpleChannel.MessageBuilder#consumerNetworkThread -> consumer`, `Slot#initialize` lossless check, `ItemInput` / `ItemParser` lowering, `NetworkHooks.openScreen -> openGui`, `Entity#sendSystemMessage`, `ICondition#test(IContext)`, and 188/188 SDK-verified 1:1 class renames.
