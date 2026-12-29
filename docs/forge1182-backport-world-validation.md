# Forge 1.19.2 -> Forge 1.18.2 Backport Validation Summary

> **Verification Tier**: **Linux Candidate Verified (pending final Windows Client Strict)**  
> All server runtime checks below were executed on Linux Dedicated Server (`forgeserveruserdev`, Boot #1 initial setup + world save + Boot #2 reopen persistence) with `verified-upstream-and-vanilla.v2` console and game log auditing against a clean vanilla Forge 1.18.2 (40.3.0) baseline control. Optional `xvfb-run` + Mesa headless client runs are **early crash pre-checks only** and **NEVER substitute for Windows GPU Client Strict acceptance**, which remains pending.

## Route Specification

- **Route ID**: `forge-1.19.2-to-forge-1.18.2` (component backend `backends/forge-1.19.2-to-forge-1.18.2`, component `order: 15`)
- **Source SDK**: Forge `1.19.2-43.5.0` (official Mojang mappings, Java 17)
- **Target SDK**: Forge `1.18.2-40.3.0` (official Mojang mappings, Java 17, ForgeGradle `6.0.54`, Gradle `8.8`)
- **Producer (Zero-Lock `v0.5.21` Head)**: raw `modporter-0.5.21-components.zip` (`bd7c8a876e2b60c6d97d6007c7acc6570f98c77d6edbad6480ed79d70697e71b`, invoked directly via unpacked `components.zip` launcher with zero `all.jar`, zero user `--sdk-lock`, and zero post-unzip JAR substitution; cold auto-SDK smoke `sdkMode: "zip-first-use"` `sdkLock: 50275ef83a1dd508d81c4862166a2fa86cf4b658809ddd709100131b13d98fb3`, `smoke1192-1.0.0.jar` `8d8584e44dc8aa9e701ffcfa01d707825ca1a5c0b16bfb9782445341aaa58f05`). Historical M4/M5 receipts remain preserved in their prior evidence bundles.

## Automated Gate Summary (`v0.5.21` Zero-Lock Linux JVM)

- `python3 -B scripts/rules.py check`: **PASS** (`registered: 17`, `contracts: 1007`)
- `python3 -B scripts/check_components.py --base all` + 44 Python ZIP/component/CI tests + `test_smoke_runner.py`: **PASS**
- `:backend-forge-1192-to-1182:test`: **32/32 PASS** (`Forge1192SoundnessTest` 7/7, `Forge1192ToForge1182RuleContractsTest` 18/18, `Forge1192TransactionTest` 7/7)
- Affected core `:test` (`TransactionalPortTest`, `GradleDslParserTest`, `ProjectTransactionTest`, `ReportGeneratorTest`): **24/24 PASS**
- `routes/forge1192to1182/class-renames.tsv` paired-SDK bytecode check: **192/192 PASS (`bad=0`)**
- Cold zero-lock self-bootstrapping smoke test (`validation/smoke_runner.py` with raw `modporter-0.5.21-components.zip`, zero `--sdk-lock`): **PASS** (`sdkMode: "zip-first-use"`, `smoke1192-1.0.0.jar`)
- Vanilla Forge 1.18.2 Dedicated Server Control (Boot #1 + Boot #2 + log audit): **PASS** (`0` blocking diagnostics)

## Verified Zero-Lock Real Open-Source Mod Matrix (`v0.5.21` — Linux Candidate Verified)

All 5 native 1.19.2 mods below passed raw `modporter-0.5.21-components.zip` `port` (ZERO `--sdk-lock`, `0` errors, `0` skipped) -> Gradle `1.18.2` build -> Dedicated Server Boot #1 -> World Save -> Dedicated Server Boot #2 Reopen Persistence -> `verified-upstream-and-vanilla.v2` log audit with **`0` blocking diagnostics**:

| # | Mod | Upstream Ref | Port / Build | Server Boot #1/#2 & Log Audit | Candidate JAR SHA-256 (`v0.5.21`) |
| --- | --- | --- | --- | --- | --- |
| 1 | `ironchest` (`progwml6/ironchest`) | `1.19` @ `5aefae4` (29 changes) | PASS / PASS | PASS (`14` blocks, `14` BEs, `21` items, `0` blocking) | `33833a996cd30d44e09566c646c0cd3397a143a37c44cf1fac6d0478f52fd3e2` |
| 2 | `torchmaster` (`xalcon/TorchMaster`) | `mc/1.19.2` @ `f21e231` (27 changes) | PASS / PASS | PASS (`4` blocks, `1` BE, `4` items, `0` blocking) | `f4709646e27f760f9d3c546943782dc3f0ae62d0292de72af0c6fa862d59e7ce` |
| 3 | `eyesinthedarkness` (`gigaherz/EyesInTheDarkness`) | `1.19.2` @ `5f0a612` (15 changes) | PASS / PASS | PASS (`1` entity, `1` item, `0` blocking) | `51a06f19dd22a6a2b8a75e9ee8f47fb5d968a3cde8c51c07a941a51cdb01b7cd` |
| 4 | `configured` (`MrCrayfish/Configured`) | `1.19.2` @ `e2e01c7` (157 changes) | PASS / PASS | PASS (`configured` loaded, `0` blocking) | `9307bad8b9efefc40d551e03a8688b19ebfaa08b7330e8b597690f8d29d8d393` |
| 5 | `catalogue` (`MrCrayfish/Catalogue`) | `1.19.2` @ `6955722` (34 changes) | PASS / PASS | PASS (`catalogue` loaded, `0` blocking) | `942a0432702f2854dee25cc922d249aa4aabb9212367db1182a82fbb09fc8724` |

> **Wave A9 strict soundness refusals (`0` output writes proven)**: `charginggadgets` (`3c472bd`), `toolbelt` (`cfa1481`), and `laserio` (`ea93791`) are now explicitly refused fail-closed with `EVALUATION_ORDER_UNSAFE` (conditional `DataGenerator.addProvider(boolean, DataProvider)` and `ItemInput(Holder, CompoundTag)` constructor argument-effect checks). All 6 refusal-suite mods (`prettypipes`, `theoneprobe`, `elevatormod`, `farmersdelight`, `deeperanddarker`, `curios`) plus `astikorcarts` (`3dcdd94`) verified `portExit=1`, `outputExists=False`, and `sourceUnmodified=True`. `foglooksgoodnow` (`c42ea73`) surfaced future soundness candidates (`RandomSource`/`Random` overload collision, 1.19-only Darkness APIs, `ViewportEvent#getPartialTick -> getPartialTicks`).

## Historical M4/M5 Real Open-Source Mod Matrix (Pre-Wave-A9 Producer)

All 10 mods below passed `modporter port` (`0` errors, `0` skipped) -> Gradle `1.18.2` build -> Dedicated Server Boot #1 -> World Save -> Dedicated Server Boot #2 Reopen Persistence -> `verified-upstream-and-vanilla.v2` log audit with **`0` blocking diagnostics across all 20 server boots**:

| # | Mod | Direction | Upstream Ref | Port / Build | Server Boot #1/#2 & Log Audit | Reverse Round-Trip (`1.19.2` Build) | Candidate JAR SHA-256 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | `ironchest` (`progwml6/ironchest`) | Native `1.19.2 -> 1.18.2` | `1.19` @ `5aefae4` (79 Java files, 28 changes) | PASS / PASS | PASS (`14` blocks, `14` BEs, `21` items, `0` blocking) | PASS | `9ee1d7cd9086a4df8122c2c70aaa8f040adbe6aedce3ce9b60c447f5fc782f89` |
| 2 | `laserio` (`Direwolf20-MC/LaserIO`) | Native `1.19.2 -> 1.18.2` | `1.19.2` @ `ea93791` (158 changes; runtime dep `Patchouli-1.18.2-71.1` SHA-256 `80ae93e0...`) | PASS / PASS | PASS (`2` blocks, `2` BEs, `16` items, `0` blocking) | N/A | `f21f24808ab25e0530f74770a9233fd1b944bb53fa19da6eb31d77ffbf271115` |
| 3 | `torchmaster` (`xalcon/TorchMaster`) | Native `1.19.2 -> 1.18.2` | `mc/1.19.2` @ `f21e231` (27 changes) | PASS / PASS | PASS (`4` blocks, `1` BE, `4` items, `0` blocking) | PASS | `bdc5f921e9d77771bbccc9e4e28e14a5e6b9bce03f37ca1da37b9c5c5e401466` |
| 4 | `charginggadgets` (`Direwolf20-MC/ChargingGadgets`) | Native `1.19.2 -> 1.18.2` | `1.19.2-1.9.0` @ `3c472bd` (20 changes) | PASS / PASS | PASS (`1` block, `1` BE, `1` item, `0` blocking) | PASS | `c41ffbf12ee959bc984f09611e3f2e881bd4cd5225d853fb7c05bcebddc3889a` |
| 5 | `eyesinthedarkness` (`gigaherz/EyesInTheDarkness`) | Native `1.19.2 -> 1.18.2` | `1.19.2` @ `5f0a612` (15 changes; custom mob entity + HUD overlay) | PASS / PASS | PASS (`1` entity, `1` item, `0` blocking) | PASS | `1206556f84ee7f6b75ecb6a369cc8c1d606791e7d152f3c3906fe66b135e5846` |
| 6 | `configured` (`MrCrayfish/Configured`) | Native `1.19.2 -> 1.18.2` | `1.19.2` @ `e2e01c7` (157 changes; config GUI + tooltip delegate + network + world storage) | PASS / PASS | PASS (`configured` loaded, `0` blocking) | N/A | `69efef8339d3f6f2564cfd5b93c9b8906576f25e58ff72b225c47c7ef11bcee6` |
| 7 | `catalogue` (`MrCrayfish/Catalogue`) | Native `1.19.2 -> 1.18.2` | `1.19.2` @ `6955722` (34 changes; mod list GUI + `ConfigGuiHandler` + `PathResourcePack` + `ItemParser`) | PASS / PASS | PASS (`catalogue` loaded, `0` blocking) | N/A | `efb7ca5aeb9aec39e4c295ce1dfc14ee6210e534f92d1cefddfb3b2ea1b82874` |
| 8 | `elevatormod` (`VsnGamer/ElevatorMod`) | Round-trip `1.18.2 -> 1.19.2 -> 1.18.2` | `1.18.x` @ `c427d06` | PASS / PASS | PASS (`16` blocks, `16` BEs, `16` items, `0` blocking) | N/A | `54b4330695f735c99ede00d60c14f5fe7be2db8834d23f55cadc3d4c9c3aeea7` |
| 9 | `ironchest` (`progwml6/ironchest`) | Round-trip `1.18.2 -> 1.19.2 -> 1.18.2` | `1.18` @ `842f134` | PASS / PASS | PASS (`14` blocks, `14` BEs, `21` items, `0` blocking) | N/A | `3cb1c1f787f7a5838010068332d6bf9e607c46aae2d4fe3a46e2736ff6960729` |
| 10 | `infiniverse` (`Commoble/infiniverse`) | Round-trip `1.18.2 -> 1.19.2 -> 1.18.2` | `1.18.x` @ `279e627` (dynamic dimensions API) | PASS / PASS | PASS (`infiniverse` loaded, `0` blocking) | N/A | `430b798c1c457cafefb0c959397b1f8e41669f6cc027cf2df18e21d6d5c83677` |

## Optional Linux Xvfb + Mesa Early Client Crash Pre-Check

> **Strictly labeled**: **Linux Xvfb+Mesa Early Client Crash Pre-Check ONLY (NEVER substitutes for Windows GPU Client Strict)**.  
> Executed via `backends/forge-1.19.2-to-forge-1.18.2/validation/xvfb_client_precheck.py` under `xvfb-run` + Mesa `llvmpipe` on the exact built candidate JARs above to verify client-side mod loading, `FMLClientSetupEvent`, entity/block-entity renderers, overlay/screen registration, and `minecraft:textures/atlas/blocks.png-atlas` stitching without fatal crashes or mod asset errors.

| Mod | Candidate JAR SHA-256 | Atlas Stitch | Sound Stage | Mod Loaded Marker | Crash Reports / Blocking Diagnostics | Elapsed |
| --- | --- | --- | --- | --- | --- | --- |
| `ironchest` | `9ee1d7cd9086a4df8122c2c70aaa8f040adbe6aedce3ce9b60c447f5fc782f89` | PASS | PASS | `ironchest: true` | `0` / `0` | `34.51s` |
| `eyesinthedarkness` | `1206556f84ee7f6b75ecb6a369cc8c1d606791e7d152f3c3906fe66b135e5846` | PASS | PASS | `eyesinthedarkness: true` | `0` / `0` | `37.52s` |

## Verified Fail-Closed Explicit Refusal Matrix (13 Native 1.19.2 Mods)

All 13 native 1.19.2 mods below were rejected cleanly with zero silent feature drops and zero false passes:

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
| `theoneprobe` (`McJtyMods/TheOneProbe`, `1.19`) | `forge1192-1182.gameplay.apis` (`MISSING_TARGET_SDK`) | `ForgeConfigSpec.ConfigValue#getDefault()` introduced in Forge 1.19 (absent in 1.18.2 SDK) |
| `buildinggadgets` (`Direwolf20-MC/BuildingGadgets`, `1.19.2`) | `client.baked-model` + `gameplay.apis` + `registries.register-event` + `missing-mappings` | `ChunkRenderTypeSet`, non-null `renderSingleBlock`, non-false `putBulkData`, unlowerable `RegisterEvent` / `MissingMappingsEvent` |
| `lostcities` (`McJtyMods/LostCities`, `1.19`) | `forge1192-1182.biome-modifier-refusal` + `target-registry-availability` | Forge 1.19 `biome_modifier` JSON + 1.19 `minecraft:mangrove_*` blocks absent in 1.18.2 SDK |
| `prettypipes` (`Ellpeck/PrettyPipes`, `1.19`) | `forge1192-1182.client.baked-model` (`NON_LOSSLESS_FEATURE`) | Call-site `IForgeBakedModel#getRenderTypes(BlockState, RandomSource, ModelData)` in `PipeRenderer` (no lossless 1.18.2 BakedModel equivalent) |

### Observed External-Build / Cross-Lane Edge Cases (Documented Honestly)

- `reap` (`henkelmax/reap`, `outdated/1.19.2` @ `97977a9`) & `sleepingbags` (`henkelmax/sleeping-bags`, `outdated/1.19.2` @ `739cf4e`): `modporter port` passed (`0` errors) and remote `mod-gradle-scripts` configuration succeeded after preserving required publishing plugins; downstream Gradle resolution stopped on third-party Maven coordinate `de.maxhenkel.corelib:corelib:1.18.2-1.1.1` (upstream 1.18.2 uses a different `corelib` artifact version).
- `toolbelt` (`gigaherz/ToolBelt`, `1.18` @ `80960dc` round-trip `1.18.2 -> 1.19.2 -> 1.18.2`): both port directions and Gradle 1.18.2 build passed (`ToolBelt-1.18.2-1.18.9.jar`), but server startup hit `Missing License Information` caused by the previously reported multiline `[^\]]*` `mods.toml` bug in the upstream forward backend (`Forge1182ToForge1192GradleBuildPass.kt:1646`, outside this lane's scope).

## Implemented Generic Rules Summary

- **Gradle / FML / AT / Resources**: Forge `1.18.2-40.3.0`, pinned ForgeGradle `6.0.54`, Gradle `8.8`, official mappings, `classifier` -> `archiveClassifier.set(...)`, Gradle 8 `archiveName` (`baseName`/`version`/`extension` -> `archiveFileName` / `archiveBaseName.get()` / `archiveVersion.get()` / `archiveExtension.get()`), lazy `from({ configurations.<X>.collect { ... } })` wrapping for ForgeGradle 6 compatibility, config-time `task replaceResources` Gradle 8 adaptation, publishing plugin/block/script cleanup (`modrinth`, `curseforge`, `uploadArchives`, `apply from: '*curseforge.gradle'/'*modrinth.gradle'`, preserving required plugins when remote `apply from: 'https://...'` is present), exact and range `mods.toml` retargeting (`[1.19.2]` / `[1.19.2,1.20)` -> `[1.18.2,1.19)`), Maven range inclusion validation, `pack.mcmeta` (`9/10` -> `8/9`), `biome_modifier` refusal, and SDK-driven target registry availability checks.
- **Registries, Capabilities & Events**: `ForgeRegistries` / `ForgeRegistries.Keys` inverse renames, `ForgeCapabilities` -> `CapabilityItemHandler`/`CapabilityFluidHandler`/`CapabilityEnergy`, provable `RegisterEvent` (`@SubscribeEvent`, `addListener` / `Owner.this::method` -> `addGenericListener`, guarded single-key & setup-only handlers, same-file `RegisterEvent.RegisterHelper<T>` -> `IForgeRegistry<T>` helper lowering, `ResourceKey#location()`, `Registry.*_REGISTRY`, `CraftingHelper.register`) -> `RegistryEvent.Register<T>`, `implements RecipeSerializer<T>` -> `extends ForgeRegistryEntry<RecipeSerializer<?>>`, provable `MissingMappingsEvent` (for-each & `.forEach`) -> split `RegistryEvent.MissingMappings<T>`, `RegisterColorHandlersEvent`, `RegisterParticleProvidersEvent`, `RenderGuiOverlayEvent.Pre/Post` -> `RenderGameOverlayEvent.PreLayer/PostLayer` (`getPoseStack -> getMatrixStack`, `getPartialTick -> getPartialTicks`, `VanillaGuiOverlay.<X>.type()/id()` -> `ForgeIngameGui.*_ELEMENT`, 26 constants), `ForgeGui.{leftHeight,rightHeight}` -> `ForgeIngameGui.{left_height,right_height}`, `ScreenEvent.Opening` -> `ScreenOpenEvent` (`getNewScreen`/`setNewScreen`/`getCurrentScreen`), `VillageSiegeEvent`/`LevelEvent`/`LivingEvent`/`PlayerEvent` accessors.
- **Client Rendering & Gameplay APIs**: Post-order nested `Component` factories + automatic `var` -> `MutableComponent` widening + `CommonComponents.EMPTY` -> `TextComponent.EMPTY` + `Component::literal -> TextComponent::new`, lossless `RandomSource -> java.util.Random`, `Item#getEnchantmentValue(ItemStack)` -> `getEnchantmentValue()` when stack parameter is unused (with `MISSING_TARGET_SDK` refusal when stack-dependent), call-site & override `NON_LOSSLESS_FEATURE` refusal for `IForgeBakedModel#getRenderTypes(BlockState, RandomSource, ModelData)`, `ConfigScreenHandler` -> `ConfigGuiHandler` (`ConfigGuiFactory`, `getGuiFactoryFor`), `PathPackResources` -> `PathResourcePack`, `LevelStorageSource#loadLevelSummaries(findLevelCandidates()).join()` -> `getLevelList()`, `LevelSummary#getIcon()` (`File` -> `.toPath()`), `FluidType.BUCKET_VOLUME` -> `FluidAttributes.BUCKET_VOLUME` (with explicit refusal for all other `FluidType` APIs), explicit `MISSING_TARGET_SDK` refusal for `ForgeConfigSpec.ConfigValue#getDefault()`, `ModelData` -> `IModelData`/`ModelDataMap`/`EmptyModelData`, `IQuadTransformer` -> `QuadTransformer`, `BakedModel#getQuads` 5->4 arg + `MinecraftForgeClient.getRenderType()`, `ModelEvent`, `IClientItemExtensions` -> `IItemRenderProperties`/`RenderProperties`, `IClientFluidTypeExtensions` -> `Fluid#getAttributes()`, `RegisterKeyMappingsEvent` -> `FMLClientSetupEvent` + `ClientRegistry`, `RegisterClientTooltipComponentFactoriesEvent` (direct + provable project-wide delegating handlers) -> `FMLClientSetupEvent` + `MinecraftForgeClient`, `RegisterGuiOverlaysEvent` -> `FMLClientSetupEvent` + `OverlayRegistry`, `DataProvider.saveStable` -> `DataProvider.save(Gson, ...)`, `BufferUploader.drawWithShader/draw(buf.end())` -> `buf.end(); BufferUploader.end(buf)` (with `EVALUATION_ORDER_UNSAFE` refusal on complex receivers), `SimpleChannel.MessageBuilder#consumerNetworkThread -> consumer`, `Slot#initialize` lossless check, `ItemInput` / `ItemParser` (`.item().value()` & `.item().get()`), `NetworkHooks.openScreen -> openGui`, `Entity#sendSystemMessage`, `ICondition#test(IContext)`, and **192/192 SDK-verified 1:1 class renames**.
