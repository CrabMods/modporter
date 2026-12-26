# Forge 1.12.2 to Forge 1.8.9

This experimental route backports standalone Forge 1.12.2 Java source projects
(Forge `14.23.5.2860`) to Forge `1.8.9-11.15.1.2318-1.8.9` using ForgeGradle
`2.1-20211118.174922-42`, `stable_22` mappings, Gradle `2.14`, and JDK 8.
Work on a copy. The route does not convert compiled mods, ASM coremods, or
existing saves.

## Verification status

All runtime checks documented below are **Linux Candidate Verified (pending
final Windows Client Strict)**. Dedicated server Boot #1 / Boot #2 world save
and reopen checks ran on headless Linux against the real Forge
`1.8.9-11.15.1.2318-1.8.9` server jar using
`backends/forge-1.12.2-to-forge-1.8.9/validation/server_verify.py` (with
deterministic `level-seed=123456` shared by baseline and candidate runs) under
the `verified-upstream-and-vanilla.v2` diagnostic audit policy. Final Windows
GPU `runClient` Strict acceptance has not yet been executed; **`clientSideOnly=true`
mods are NEVER counted as client-verified or server-loaded from dedicated server
runs.**

## Usage and SDK lock

Bootstrap or reuse the paired `forge@1.12.2` / `forge@1.8.9` SDK lock via the
component smoke runner (`backends/forge-1.12.2-to-forge-1.8.9/validation/smoke_runner.py`),
then run the CLI offline with `--experimental` and `--sdk-lock`:

~~~sh
java -Dfile.encoding=UTF-8 -jar modporter-all.jar port \
  --offline --experimental \
  --from forge@1.12.2 --to forge@1.8.9 \
  --sdk-lock /path/to/sdk/sdk.json \
  --src /path/to/source-copy \
  --out /path/to/converted \
  --report /path/to/report.md \
  --rule-report /path/to/rules.json
~~~

Converted projects target JDK 8, ForgeGradle `2.1-20211118.174922-42`,
`jar.finalizedBy('reobfJar')`, and UTF-8 `JavaCompile`. All four migration
passes (`GradleBuildPass` -> `ResourcePass` -> `TypedApiPass` ->
`ValidationPass`) share a single cross-pass atomic staging transaction so any
refusal in any pass leaves zero bytes modified on disk. Member visibility is
enforced per JLS §6.6.2 (including nested-class `OuterSubclass.this.member`
access) against the target 1.8.9 SDK bytecode index and pinned `mcp_stable/22`
SRG-to-MCP Access Transformer resolution (`srg-to-mcp-189.tsv.gz`, 13,315 unique
SRG entries; AT comments are never trusted). Post-migration validation
(`forge1122-189.validation.mod-metadata-contract`) and `server_verify.py`
(JVM §4.7.16 `RuntimeVisibleAnnotations` bytecode audit) independently fail
closed on unexpanded template tokens (`@id@`, `${...}`) in `@Mod(modid)`,
`@Mod(modid)` vs `mcmod.info` conflicts, and wrong/mismatched mod IDs.

## Milestone 5 generic rule expansions (SDK / bytecode verified)

- **Annotation config & event bus lowering (`Forge1122AnnotationAndConfigRewriter.kt`)**:
  - `forge1122-189.config.annotation-config`: Lowers top-level public `@Config`
    (`Config.Type.INSTANCE`, primitives/`String`/1D arrays, 1-level nested
    category objects, `@Config.Name`/`Comment`/`RangeInt`/`RangeDouble`/`Ignore`)
    and `ConfigManager.sync(..., Config.Type.INSTANCE)` to Forge 1.8.9
    `net.minecraftforge.common.config.Configuration` initialized in `@Mod`'s
    `FMLPreInitializationEvent`; fails closed on `Map`/`Enum`/unsupported types,
    non-`INSTANCE` types, missing initializers, or ambiguous `@Mod` classes.
  - `forge1122-189.fml.event-bus-subscriber`: Lowers `@Mod.EventBusSubscriber`
    (with static 1-arg `void` `@SubscribeEvent` handlers and `@SideOnly`/side
    guards) to a `public static final` bridge class registered on
    `MinecraftForge.EVENT_BUS` in `FMLPreInitializationEvent`; fails closed on
    non-static handlers, `RegistryEvent`/`ModelRegistryEvent`, or inaccessible
    host classes.
- **Bytecode-verified 1.8.9 SDK rewrites**:
  - Event getter -> field rewrites for `EntityTravelToDimensionEvent`,
    `FillBucketEvent`, `MouseEvent`, and `FMLNetworkEvent`.
  - Exact-descriptor `EntityPlayer#dropItem(boolean)` -> `dropOneItem(boolean)`
    and `EntityPlayer#dropItem(ItemStack, boolean)` ->
    `dropPlayerItemWithRandomChoice(ItemStack, boolean)`.
  - `CommandBase` static helper leading-`MinecraftServer` arg removal
    (`getPlayer`, `getEntity`, `getPlayerName`, `getEntityName`, `getEntityList`
    -> `func_175763_c`), guarded for argument purity.
  - `GuiSlot#drawSlot(int, int, int, int, int, int, float)` -> 6-arg 1.8.9
    `drawSlot` (refuses fail-closed if `partialTicks` is read).
  - SRG-verified `forge1122-189.fml.reflection-helper` lowering for
    `ReflectionHelper.findMethod` and `ObfuscationReflectionHelper.findField`
    (verifies SRG IDs against `srg-to-mcp-189.tsv.gz`; refuses 1.12.2-only SRG).
  - FQN static call owner rename (`net.minecraft.util.math.MathHelper.clamp(...)`
    -> `net.minecraft.util.MathHelper.clamp_int(...)`).
  - JLS §6.6.2 enclosing-subclass protected member access
    (`OuterSubclass.this.fontRendererObj`), Gradle 2.14 compatibility
    (`gradlePluginPortal()`, JitPack ForgeGradle forks, stripping Gradle 4
    `output.resourcesDir = java.outputDir`), and fail-closed refusal of unmapped
    `testCompile`/`testImplementation` dependencies.

## Linux Candidate Verified matrix (Milestone 5 Canonical Evidence)

Producer & verification artifacts (payload digests computed via `scripts/strict_artifacts.py::runtime_payload`):
- `modporter-0.5.13-all.jar` SHA-256: `cb6ce10543e2665872bd582bbba65126adb3ef118186eef8563e8d3484f86bd5`
- `modporter-0.5.13-components.zip` SHA-256: `94d1c28973ebe6614f169bb0891442b81f11cfb0bcf6cf3398e823a70c24b1cb`
- Paired `1.12.2 -> 1.8.9` SDK lock SHA-256: `27b05bdfd2b351913630e1b29520ebecb9124b366d3dafcd95b26416f69d12ee`
- Paired `1.8.9 -> 1.12.2` forward SDK lock SHA-256 (round-trip): `be9312f13d2052b7c6a62fa2c702768422125ca044870dcc4285d0ba0fc7dddd`
- Automated checks: `scripts/rules.py check` PASS, Python tests **`32/32` PASS**
  (`27` catalog/component + `5` `validation/test_server_verify.py` bytecode/metadata
  contract tests), `:backend-forge-1122-to-189:test` **`10/10` JUnit suites PASS**
  (zero compiler warnings), `smoke_runner.py` PASS (`srgVerified=true`, `11`
  SRG symbols).
- Unmodified upstream Forge 1.8.9 server controls (`3/3` `UPSTREAM_CONTROL_PASS`
  with full raw Boot #1/#2 logs):
  - `rt-vouiren__slashping-189` (`f2e9c886`): `UPSTREAM_CONTROL_PASS`, compiled
    `@Mod(modid='slashping', clientSideOnly=false)`, `runtimePayloadSha256`
    `ce5a0891ece0...`.
  - `rt-eofitg__eofitgtweaks-189` (`1fcac425`): `UPSTREAM_CONTROL_PASS`, compiled
    `@Mod(modid='eofitgtweaks', clientSideOnly=true)`, `runtimePayloadSha256`
    `db5c7d54ff75...` (proving native 1.8.9 expands `@ID@ -> eofitgtweaks`; the
    round-trip `@id@` regression originates in Stage 2
    `Forge189To1122FmlPass.kt:308` lowercasing `Reference.MOD_ID`, and this
    backport route refuses the corrupted input fail-closed with zero disk
    mutation).
  - `rt-xitadopt__input-recorder-189` (`b9a18eb8`): `UPSTREAM_CONTROL_PASS`,
    compiled `@Mod(modid='inputrecorder', clientSideOnly=true)`,
    `runtimePayloadSha256` `e1d19cea6c42...`.
- Strict 4-bucket outcome distribution across all `58` evaluated projects
  (`0` build failures, `0` port errors):
  1. **Dedicated Server Loaded Boot #1/#2 PASS**: **`10`** (`9` real upstream
     mods + `1` built-in `smoke1122` fixture; `0` blocking diagnostics).
  2. **Server-Compatible `clientSideOnly=true` Mods** (NOT server-loaded;
     client runtime NOT yet verified — pending Windows Client Strict): **`12`**.
  3. **Build + SRG Only Client Mods** (upstream `@Mod` omits `clientSideOnly=true`;
     pending Windows Client Strict): **`6`**.
  4. **Verified Fail-Closed Refusals**: **`30`** (`30/30` verified
     `zeroDiskMutationVerified=true`).

### 1. Dedicated Server Loaded Boot #1 / Boot #2 PASS (`10` cases: `9` real upstream + `1` `smoke1122`)

| Case | Origin | Pinned Commit | Rewrites | Built JAR (SRG / `runtime_payload`) | Boot #1 / Boot #2 Audit |
| :--- | :--- | :--- | ---: | :--- | :--- |
| `morpheus-final-1122` | Native 1.12.2 (`Quetzi/Morpheus`, server-side) | `3cbed9ca` | 101 | `Morpheus-1.12.2-3.4.-custom.jar` (12 classes, 134 SRG, `c0fbaa411ba3...`) | PASS (`loaded=['morpheus']`, `0` blocking) |
| `deathcounter-1122` | Native 1.12.2 (`iChun/DeathCounter`, server-side) | `80d85886` | 61 | `DeathCounter-1.12.2-1.1.0.jar` (2 classes, 54 SRG, `d6412e33d9f6...`) | PASS (`loaded=['deathcounter']`, `0` blocking) |
| `gumppreston__playtime-1122` | Native 1.12.2 (`gumppreston/PlayTime`, server-side) | `34d576c2` | 19 | `PlayTime-1.0.jar` (5 classes, 18 SRG, `53b8b3c5a1f1...`) | PASS (`loaded=['playtime']`, `0` blocking) |
| `fonnymunkey__portaldupebegone-1122` | Native 1.12.2 (`fonnymunkey/PortalDupeBegone`, `@Config` + `@Mod.EventBusSubscriber`) | `2defb2c9` | 15 | `PortalDupeBegone-1.0.0.jar` (7 classes, 9 SRG, `9e64ea27aaae...`) | PASS (`loaded=['portaldupebegone']`, `0` blocking) |
| `bili-enderman__torchautocraft-1122` | Native 1.12.2 (`Bili-Enderman/TorchAutoCraft`, `EntityPlayer#dropItem`) | `f40a3de9` | 37 | `torchautocraft-1.0.6.jar` (3 classes, 64 SRG, `8de000e21b4e...`) | PASS (`loaded=['torchautocraft']`, `0` blocking) |
| `rt-morpheus-189` | Round-trip `1.8.9 -> 1.12.2 -> 1.8.9` (`Quetzi/Morpheus`, server-side) | `f6ceeb21` | 63 | `Morpheus-1.12.2-2.0.-custom.jar` (12 classes, 90 SRG, `7f3ccac1a4f6...`) | PASS (`loaded=['morpheus']`, `0` blocking) |
| `rt-vouiren__slashping-189` | Round-trip `1.8.9 -> 1.12.2 -> 1.8.9` (`vouiren/slashping`, server-side) | `f2e9c886` | 28 | `slashping-1.0.jar` (4 classes, 24 SRG, `ef5b0eb36137...`) | PASS (`loaded=['slashping']`, `0` blocking) |
| `rt-tangeruff__sanguine-189` | Round-trip `1.8.9 -> 1.12.2 -> 1.8.9` (`tangeruff/Sanguine`, server-side) | `b765fef1` | 16 | `sanguine-1.0.jar` (3 classes, 29 SRG, `06ae111a79f8...`) | PASS (`loaded=['sanguine']`, `0` blocking) |
| `rt-dubfib__autoutils-189` | Round-trip `1.8.9 -> 1.12.2 -> 1.8.9` (`dubfib/autoutils`, server-side) | `6aee09a8` | 6 | `modid-1.0.jar` (3 classes, 8 SRG, `e182c64225bd...`) | PASS (`loaded=['autoutils']`, `0` blocking) |
| `smoke1122` | Native 1.12.2 built-in fixture (server-side) | n/a | 25 | `smoke1122-1.0.0.jar` (2 classes, 14 SRG, `8071b35f3d44...`) | PASS (`loaded=['smoke1122']`, `0` blocking) |

### 2. Server-Compatible `clientSideOnly=true` Mods (`12` cases; Client Runtime Pending Windows Client Strict)

Each JAR below passed compiled bytecode `@Mod(modid, clientSideOnly=true)` vs
`mcmod.info` verification, SRG verification, and clean FML server-side
disablement (`Disabling mod <id> it is client side only.`, `0` blocking
diagnostics). Client-side loading and rendering have **not** been verified yet:

| Case | Origin | Pinned Commit | Rewrites | Built JAR (SRG / `runtime_payload`) | Compiled `@Mod(modid)` |
| :--- | :--- | :--- | ---: | :--- | :--- |
| `modnametooltip-1122` | Native 1.12.2 (`mezz/ModNameTooltip`) | `094ab21b` | 26 | `modnametooltip_1.8.9-1.10.1.jar` (7 classes, 5 SRG, `f58fea315c23...`) | `modnametooltip` |
| `ameyuh0716__mc-command-binder-1122` | Native 1.12.2 (`Ameyuh0716/mc-command-binder`) | `7f9a1668` | 65 | `CmdBinder-1.2.0.jar` (17 classes, 332 SRG, `5389a9cd7d56...`) | `cmdbinder` |
| `keksuccino__load-my-resources-1122` | Native 1.12.2 (`Keksuccino/Load-My-Resources`, SRG-verified `ObfuscationReflectionHelper.findField`) | `b936eade` | 8 | `loadmyresources-1.0.0.jar` (11 classes, 30 SRG, `3530d1163e8e...`) | `loadmyresources` |
| `rt-jcrm1__technotechno-189` | Round-trip (`jcrm1/TechnoTechno`) | `9799697c` | 8 | `TechnoTechno-1.0.jar` (4 classes, 10 SRG, `788d4489d59f...`) | `technotechno` |
| `rt-controlling-189` | Round-trip (`jaredlll08/Controlling`, SRG AT `field_146290_a`) | `8c4c8c01` | 57 | `Controlling-7.0.0.jar` (13 classes, 290 SRG, `393a6d06d326...`) | `controlling` |
| `rt-rzzhh__realping-189` | Round-trip (`RZzHh/RealPing`) | `bd7baae5` | 32 | `RealPing-1.0.jar` (4 classes, 26 SRG, `b94b92c15721...`) | `realping` |
| `rt-atharva-tiwari12__freelook-mod-189` | Round-trip (`Atharva-Tiwari12/Freelook-Mod`) | `1a223d54` | 13 | `freelookmod-1.0.jar` (1 class, 27 SRG, `25d8cb9e6d0e...`) | `freelookmod` |
| `rt-thirdwick__rearrange-menu-189` | Round-trip (`thirdwick/rearrange-menu`) | `c6f27e97` | 72 | `menueditor-1.0.0.jar` (5 classes, 191 SRG, `47baaba91c4c...`) | `menueditor` |
| `rt-i-r-o-n__notepad-189` | Round-trip (`i-r-o-n/Notepad`) | `75ec7fa9` | 94 | `modid-1.0.jar` (6 classes, 17 SRG, `d7f7cc5dbfa0...`) | `notepad` |
| `rt-miqhtiedev__boopmod-189` | Round-trip (`Miqhtiedev/BoopMod`) | `89938d8f` | 53 | `BoopMod-1.0.jar` (9 classes, 28 SRG, `acb213e1353c...`) | `boopmod` |
| `rt-xitadopt__input-recorder-189` | Round-trip (`XitadoPt/input-recorder`, `MouseEvent` getters + FQN `MathHelper`) | `b9a18eb8` | 76 | `inputrecorder-1.0.1.jar` (26 classes, 373 SRG, `2234af17e7d5...`) | `inputrecorder` |
| `rt-ksyzov__accountmanager-189` | Round-trip (`ksyzov/AccountManager`, JLS §6.6.2 inner `Outer.this.fontRendererObj` + `GuiSlot#drawSlot`) | `8acdc9f6` | 42 | `AccountManager-1.4.jar` (12 classes, 190 SRG, `f7c13390bca1...`) | `accountmanager` |

### 3. Build + SRG Only Client Round-Trips (`6` cases; Pending Windows Client Strict)

These client-only upstream Forge 1.8.9 mods omit `clientSideOnly=true` on
`@Mod` and reference client-only classes (`CustomModLoadingErrorDisplayException`,
`GuiScreen`, `Minecraft`) during dedicated server startup; they compiled and
verified SRG bytecode cleanly and are not counted as server passes:

| Case | Origin | Pinned Commit | Rewrites | Built JAR (SRG / `runtime_payload`) |
| :--- | :--- | :--- | ---: | :--- |
| `rt-tipthescales-189` | Round-trip (`jaredlll08/TipTheScales`, AT-widened `GuiOptionsRowList#createButton -> func_148182_a`) | `898ea8c0` | 17 | `TipTheScales-1.8.9-3.0.0.jar` (8 classes, 59 SRG, `2bb65d2ad6e2...`) |
| `rt-qcyyyyy__qcy-custom-timers-forge-1.8.9-189` | Round-trip (`Qcyyyyy/Qcy-Custom-Timers-Forge-1.8.9`) | `a244ef9e` | 49 | `qct-1.1.jar` (10 classes, 145 SRG, `790165527019...`) |
| `rt-vonr__linuxlwjglkeyfix-189` | Round-trip (`Vonr/LinuxLWJGLKeyFix`) | `0f1b6f4e` | 5 | `LinuxLWJGLKeyFix-1.0.jar` (1 class, 14 SRG, `cfbcb83f233e...`) |
| `rt-itssyfe__srp-189` | Round-trip (`itssyfe/srp`) | `05cbc9b3` | 68 | `SRP-2.0.jar` (14 classes, 121 SRG, `5771061cf70e...`) |
| `rt-sasiloxr__motionblurmod-189` | Round-trip (`sasiloxr/MotionBlurMod`) | `dbf5caa6` | 20 | `NewMotionBlur-1.1.jar` (4 classes, 38 SRG, `3f7efa03a2ee...`) |
| `rt-alexdoru__examplemod1.8.9-189` | Round-trip (`Alexdoru/ExampleMod1.8.9`) | `ce0ea8e0` | 2 | `Example Mod-1.0.jar` (6 classes, 26 SRG, `9441f70ab72d...`) |

### 4. Verified Fail-Closed Refusal Controls (`30` upstream projects, cross-pass zero disk mutation)

Every conversion below stopped cleanly with `zeroDiskMutationVerified=true`
(every file in the output tree matched the input SHA-256 across Passes 1–4):

- **Unexpanded `@Mod(modid)` template token or `@Mod` vs `mcmod.info` conflict
  (`forge1122-189.validation.mod-metadata-contract`)**:
  `eofitg/EofitgTweaks` round-trip (`1fcac425`, unexpanded `@id@` token
  introduced by Stage 2 `Forge189To1122FmlPass.kt:308` mismatching
  `content.replace('@ID@', ...)`), `TartaricAcid/ExtraPlayerRenderer`
  round-trip (`720a5463`, upstream `@Mod(modid="extraplayerrenderer")` vs
  `mcmod.info` conflict), `NicholasBlackburn1/ToastMod` (`89a77b3e`, upstream
  `@Mod(modid="ndbToastMod")` vs `mcmod.info` `"examplemod"`),
  `IamMusavaRibica/ScammerChecker` round-trip (`6afd1b87`, upstream
  `@Mod(modid="scammerchecker")` vs `mcmod.info` `"sc"`), `Minikloon/KloonMute`
  round-trip (`6249cf97`, upstream `@Mod(modid="kloonmute")` vs `mcmod.info`
  `"examplemod"`).
- **Narrowed Forge 1.8.9 member visibility (JLS §6.6.2, no `public` AT)**:
  `Soidraw/TimeFreeze` (`f36f6f91`, external calls to protected
  `MinecraftServer#createNewCommandManager`), `AS50SB/Locatel` (`ce19325c`,
  external access to unrenamed protected `MinecraftServer#commandManager` +
  absent 1.12.2-only `Biome#REGISTRY`).
- **Removed 1.12.2-only vanilla/Forge methods on surviving target classes**:
  `ro4y/SpawnEggDrops` (`1bc00282`, `EntityList#getKey`,
  `ItemMonsterPlacer#applyEntityIdToItemStack`, `ItemMonsterPlacer#getNamedIdFrom`),
  `fortyune812/1.12.2-KsuChat-forge` (`67fe4d54`, `NetHandlerPlayServer#disconnect`,
  `PlayerList#reloadWhitelist`, `NetworkDispatcher#getConnectionType`),
  `bl4ckscor3/Sit` (`2f3aca19`, `@Config` lowered cleanly, then refused on
  1.9+ `EntityRegistry#registerModEntity(ResourceLocation)`,
  `EntityLivingBase#getHeldItemMainhand`, `Block#isAir(IBlockState, IBlockAccess, BlockPos)`).
- **1.12.2 ASM coremods (`IFMLLoadingPlugin` / `IClassTransformer`)**:
  `zlainsama/OfflineSkins` (`3a5d2a65`), `lumien231/Chunk-Animator` (`18785c57`),
  `lumien231/Hardcore-Darkness` (`c32130c6`), `TwelveIterationMods/DefaultOptions`
  round-trip (`6b8c485b`), `lumien231/Bloodmoon` round-trip (`47fca6af`).
- **Unmapped Gradle plugins / dependencies / repositories / build contract**:
  `cewko/unkrypt` round-trip (`1fd5c31e`, unmapped `testCompile 'junit:junit:4.12'`),
  `portablejim/VeinMiner` (`f7688363`, `org.ajoberstar.grgit`),
  `YaLTeR/MouseTweaks` (`c980bc11`, LiteLoader + Mixin),
  `TwelveIterationMods/TrashSlot` (`a9146aff`, JEI + CurseForge Maven in local
  `dependencies.gradle` / `common.gradle`), `way2muchnoise/BetterAdvancements`
  (`d425d733`, JEI + remote Maven), `Urmomia/urmomia-1.12.2` (`143cce0b`,
  unmapped `net.engio:mbassador:1.3.0`), `abusez/accountmanager` round-trip
  (`5576d317`, 3 unmapped Apache Commons/HttpClient dependencies),
  `CharyeahOwO/vibe-ai-guide` (`8c9d378e`, Pass 4 `build-contract` refusal),
  `ManTouQAQ/Forge-1.8.9-MDK-GroovyDSL-Template` round-trip (`0e7abc41`, Pass 4
  `build-contract` refusal).
- **1.12.2 JSON recipe data**: `VsnGamer/ElevatorMod` (`84c6a52b`, 16 JSON
  recipes with no Forge 1.8.9 loader).
- **Absent 1.9–1.12 vanilla/Forge APIs**: `jaredlll08/Clumps` (`c607c2b4`,
  `SoundEvents`, `SoundCategory`, `Enchantments.MENDING`), `iChun/Ding`
  (`b4834275`, `SoundEvent`), `jaredlll08/Controlling` native 1.12.2
  (`f64f1c3e`, `net.minecraftforge.client.settings.KeyModifier`),
  `zlainsama/CleanView` (`f6974b56`, `PotionUtils`), `Guichaguri/BetterFps`
  (`7ea260f2`, `CriteriaTriggers`, `NonNullList`, `sendStatusMessage(true)`, ASM
  coremod).
