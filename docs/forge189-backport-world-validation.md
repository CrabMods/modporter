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
GPU `runClient` Strict acceptance has not yet been executed.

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
enforced per JLS §6.6.2 against the target 1.8.9 SDK bytecode index and pinned
`mcp_stable/22` SRG-to-MCP Access Transformer resolution (`srg-to-mcp-189.tsv.gz`,
13,315 unique SRG entries; AT comments are never trusted).

## Linux Candidate Verified matrix (Milestone 4)

Producer artifacts verified on Linux:
- `modporter-0.5.13-all.jar` SHA-256: `1d6796d33fff9405f092a7b1bda8287e766c8b2299f6137164b38d5db939bedd`
- `modporter-0.5.13-components.zip` SHA-256: `449568c9e00682d82a5e22e2b1c2c8926468d4eee1e7fb7d035c274fd0cadfbd`
- Paired `1.12.2 -> 1.8.9` SDK lock SHA-256: `27b05bdfd2b351913630e1b29520ebecb9124b366d3dafcd95b26416f69d12ee`
- Paired `1.8.9 -> 1.12.2` forward SDK lock SHA-256 (round-trip): `be9312f13d2052b7c6a62fa2c702768422125ca044870dcc4285d0ba0fc7dddd`
- Automated checks: `scripts/rules.py check` PASS, Python catalog/component
  tests `27/27` PASS, `:backend-forge-1122-to-189:test` `9/9` JUnit suites PASS
  (zero compiler warnings), `smoke_runner.py` PASS (`srgVerified=true`, `11`
  SRG symbols).
- Outcome distribution across all `45` evaluated projects: `17` Dedicated Server
  Boot #1/#2 FULL PASS (`8` server-loaded + `9` `clientSideOnly=true`, `0`
  blocking diagnostics across all 34 boots), `4` Build + SRG Verified
  client-only round-trips (pending Windows Client Strict), `24` honest
  fail-closed refusals (`24/24` verified `zeroDiskMutationVerified=true`), and
  `0` build failures or port errors.

### Dedicated Server Boot #1 / Boot #2 FULL PASS (`17` cases, `0` blocking diagnostics)

| Case | Origin | Pinned Commit | Rewrites | Built JAR (SRG hits) | Boot #1 / Boot #2 Audit |
| :--- | :--- | :--- | ---: | :--- | :--- |
| `morpheus-final-1122` | Native 1.12.2 (`Quetzi/Morpheus`, server-side) | `3cbed9ca` | 101 | `Morpheus-1.12.2-3.4.-custom.jar` (12 classes, 134 SRG) | PASS (`loaded=['morpheus']`, `0` blocking) |
| `deathcounter-1122` | Native 1.12.2 (`iChun/DeathCounter`, server-side) | `80d85886` | 61 | `DeathCounter-1.12.2-1.1.0.jar` (2 classes, 54 SRG) | PASS (`loaded=['deathcounter']`, `0` blocking) |
| `gumppreston__playtime-1122` | Native 1.12.2 (`gumppreston/PlayTime`, server-side) | `34d576c2` | 19 | `PlayTime-1.0.jar` (5 classes, 18 SRG) | PASS (`loaded=['playtime']`, `0` blocking) |
| `nicholasblackburn1__toastmod-1122` | Native 1.12.2 (`NicholasBlackburn1/ToastMod`, server-side) | `89a77b3e` | 3 | `modid-1.0.jar` (1 class, 0 SRG — pure FML mod) | PASS (`loaded=['ndbToastMod']`, `0` blocking) |
| `modnametooltip-1122` | Native 1.12.2 (`mezz/ModNameTooltip`, `clientSideOnly=true`) | `094ab21b` | 26 | `modnametooltip_1.8.9-1.10.1.jar` (7 classes, 5 SRG) | PASS (FML disabled client-only mod cleanly, `0` blocking) |
| `ameyuh0716__mc-command-binder-1122` | Native 1.12.2 (`Ameyuh0716/mc-command-binder`, `clientSideOnly=true`) | `7f9a1668` | 65 | `CmdBinder-1.2.0.jar` (17 classes, 332 SRG) | PASS (FML disabled client-only mod cleanly, `0` blocking) |
| `rt-morpheus-189` | Round-trip `1.8.9 -> 1.12.2 -> 1.8.9` (`Quetzi/Morpheus`, server-side) | `f6ceeb21` | 63 | `Morpheus-1.12.2-2.0.-custom.jar` (12 classes, 90 SRG) | PASS (`loaded=['morpheus']`, `0` blocking) |
| `rt-vouiren__slashping-189` | Round-trip `1.8.9 -> 1.12.2 -> 1.8.9` (`vouiren/slashping`, server-side) | `f2e9c886` | 28 | `slashping-1.0.jar` (4 classes, 24 SRG) | PASS (`loaded=['slashping']`, `0` blocking) |
| `rt-iammusavaribica__scammerchecker-189` | Round-trip `1.8.9 -> 1.12.2 -> 1.8.9` (`IamMusavaRibica/ScammerChecker`, server-side) | `6afd1b87` | 19 | `ScammerChecker-1.1.jar` (5 classes, 9 SRG) | PASS (`loaded=['scammerchecker']`, `0` blocking) |
| `rt-jcrm1__technotechno-189` | Round-trip `1.8.9 -> 1.12.2 -> 1.8.9` (`jcrm1/TechnoTechno`, `clientSideOnly=true`) | `9799697c` | 8 | `TechnoTechno-1.0.jar` (4 classes, 10 SRG) | PASS (FML disabled client-only mod cleanly, `0` blocking) |
| `rt-controlling-189` | Round-trip `1.8.9 -> 1.12.2 -> 1.8.9` (`jaredlll08/Controlling`, `clientSideOnly=true`, SRG AT `field_146290_a`) | `8c4c8c01` | 57 | `Controlling-7.0.0.jar` (13 classes, 290 SRG) | PASS (FML disabled client-only mod cleanly, `0` blocking) |
| `rt-rzzhh__realping-189` | Round-trip `1.8.9 -> 1.12.2 -> 1.8.9` (`RZzHh/RealPing`, `clientSideOnly=true`) | `bd7baae5` | 32 | `RealPing-1.0.jar` (4 classes, 26 SRG) | PASS (FML disabled client-only mod cleanly, `0` blocking) |
| `rt-atharva-tiwari12__freelook-mod-189` | Round-trip `1.8.9 -> 1.12.2 -> 1.8.9` (`Atharva-Tiwari12/Freelook-Mod`, `clientSideOnly=true`) | `1a223d54` | 13 | `freelookmod-1.0.jar` (1 class, 27 SRG) | PASS (FML disabled client-only mod cleanly, `0` blocking) |
| `rt-thirdwick__rearrange-menu-189` | Round-trip `1.8.9 -> 1.12.2 -> 1.8.9` (`thirdwick/rearrange-menu`, `clientSideOnly=true`) | `c6f27e97` | 72 | `menueditor-1.0.0.jar` (5 classes, 191 SRG) | PASS (FML disabled client-only mod cleanly, `0` blocking) |
| `rt-eofitg__eofitgtweaks-189` | Round-trip `1.8.9 -> 1.12.2 -> 1.8.9` (`eofitg/EofitgTweaks`, `clientSideOnly=true`) | `1fcac425` | 9 | `EofitgTweaks-0.1.1.jar` (8 classes, 30 SRG) | PASS (FML disabled client-only mod cleanly, `0` blocking) |
| `rt-i-r-o-n__notepad-189` | Round-trip `1.8.9 -> 1.12.2 -> 1.8.9` (`i-r-o-n/Notepad`, `clientSideOnly=true`) | `75ec7fa9` | 94 | `modid-1.0.jar` (6 classes, 17 SRG) | PASS (FML disabled client-only mod cleanly, `0` blocking) |
| `smoke1122` | Native 1.12.2 built-in fixture (server-side) | n/a | 25 | `smoke1122-1.0.0.jar` (2 classes, 14 SRG) | PASS (`loaded=['smoke1122']`, `0` blocking) |

### Build + SRG Verified Client-Only Round-Trips (`4` cases; Pending Windows Client Strict)

These client-only upstream Forge 1.8.9 mods omit `clientSideOnly=true` on
`@Mod` and reference client-only classes (`CustomModLoadingErrorDisplayException`,
`GuiScreen`, `KeyBinding`, `Minecraft`) during dedicated server startup; they
compiled and verified SRG bytecode cleanly and are not counted as dedicated
server passes:

| Case | Origin | Pinned Commit | Rewrites | Built JAR (SRG hits) |
| :--- | :--- | :--- | ---: | :--- |
| `rt-tipthescales-189` | Round-trip (`jaredlll08/TipTheScales`, AT-widened `GuiOptionsRowList#createButton -> func_148182_a`) | `898ea8c0` | 17 | `TipTheScales-1.8.9-3.0.0.jar` (8 classes, 59 SRG) |
| `rt-qcyyyyy__qcy-custom-timers-forge-1.8.9-189` | Round-trip (`Qcyyyyy/Qcy-Custom-Timers-Forge-1.8.9`) | `a244ef9e` | 49 | `qct-1.1.jar` (10 classes, 145 SRG) |
| `rt-vonr__linuxlwjglkeyfix-189` | Round-trip (`Vonr/LinuxLWJGLKeyFix`) | `0f1b6f4e` | 5 | `LinuxLWJGLKeyFix-1.0.jar` (1 class, 14 SRG) |
| `rt-minikloon__kloonmute-189` | Round-trip (`Minikloon/KloonMute`, `KeyBinding` on server) | `6249cf97` | 17 | `KloonMute-1.0.jar` (1 class, 16 SRG) |

### Verified Fail-Closed Refusal Controls (`24` upstream projects, cross-pass zero disk mutation)

Every conversion below stopped cleanly with `zeroDiskMutationVerified=true`
(every file in the output tree matched the input SHA-256 across Passes 1–4):

- **Narrowed Forge 1.8.9 member visibility (JLS §6.6.2, no `public` AT)**:
  `Soidraw/TimeFreeze` (`f36f6f91`, external calls to protected
  `MinecraftServer#createNewCommandManager`), `AS50SB/Locatel` (`ce19325c`,
  external access to unrenamed protected `MinecraftServer#commandManager` +
  absent 1.12.2-only `Biome#REGISTRY`).
- **Removed 1.12.2-only vanilla/Forge methods on surviving target classes**:
  `ro4y/SpawnEggDrops` (`1bc00282`, `EntityList#getKey`,
  `ItemMonsterPlacer#applyEntityIdToItemStack`, `ItemMonsterPlacer#getNamedIdFrom`),
  `fortyune812/1.12.2-KsuChat-forge` (`67fe4d54`, `NetHandlerPlayServer#disconnect`,
  `PlayerList#reloadWhitelist`, `NetworkDispatcher#getConnectionType`).
- **1.12.2 ASM coremods (`IFMLLoadingPlugin` / `IClassTransformer`)**:
  `zlainsama/OfflineSkins` (`3a5d2a65`), `lumien231/Chunk-Animator` (`18785c57`),
  `lumien231/Hardcore-Darkness` (`c32130c6`), `TwelveIterationMods/DefaultOptions`
  round-trip (`6b8c485b`), `lumien231/Bloodmoon` round-trip (`47fca6af`).
- **Unmapped Gradle plugins / dependencies / repositories / build contract**:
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
  coremod), `bl4ckscor3/Sit` (`2f3aca19`, `@Config`, `@Mod.EventBusSubscriber`).
