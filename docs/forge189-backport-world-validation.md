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
`backends/forge-1.12.2-to-forge-1.8.9/validation/server_verify.py` under the
`verified-upstream-and-vanilla.v2` diagnostic audit policy. Final Windows GPU
`runClient` Strict acceptance has not yet been executed.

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
`jar.finalizedBy('reobfJar')`, and UTF-8 `JavaCompile`.

## Linux Candidate Verified matrix (Milestone 2)

Producer artifact verified on Linux:
- `modporter-0.5.13-all.jar` SHA-256: `b42168d1ea8395e69fa17212822007d520609d81d7d9733aabdc99ee38874c45`
- `modporter-0.5.13-components.zip` SHA-256: `3af10933a5ffff37b1369c0c72d3ee374a1112839cb865cbf6056a19fb166518`
- Paired SDK lock SHA-256: `27b05bdfd2b351913630e1b29520ebecb9124b366d3dafcd95b26416f69d12ee`
- Automated checks: `scripts/rules.py check` PASS, Python catalog/component
  tests `27/27` PASS, `:backend-forge-1122-to-189:test` `7/7` JUnit suites PASS,
  `smoke_runner.py` PASS (`srgVerified=true`, `11` SRG symbols).

### Dedicated Server Boot #1 / Boot #2 FULL PASS (`0` blocking diagnostics)

| Case | Origin | Pinned Commit | Rewrites | Built JAR (SRG hits) | Boot #1 / Boot #2 Audit |
| :--- | :--- | :--- | ---: | :--- | :--- |
| `morpheus-final-1122` | Native 1.12.2 (`Quetzi/Morpheus`, server-side) | `3cbed9ca` | 101 | `Morpheus-1.12.2-3.4.-custom.jar` (12 classes, 134 SRG) | PASS (`loaded=['morpheus']`, `0` blocking) |
| `modnametooltip-1122` | Native 1.12.2 (`mezz/ModNameTooltip`, `clientSideOnly=true`) | `094ab21b` | 26 | `modnametooltip_1.8.9-1.10.1.jar` (7 classes, 5 SRG) | PASS (FML disabled client-only mod cleanly, `0` blocking) |
| `rt-morpheus-189` | Round-trip `1.8.9 -> 1.12.2 -> 1.8.9` (`Quetzi/Morpheus`, server-side) | `f6ceeb21` | 63 | `Morpheus-1.12.2-2.0.-custom.jar` (12 classes, 90 SRG) | PASS (`loaded=['morpheus']`, `0` blocking) |
| `rt-controlling-189` | Round-trip `1.8.9 -> 1.12.2 -> 1.8.9` (`jaredlll08/Controlling`, `clientSideOnly=true`) | `8c4c8c01` | 57 | `Controlling-7.0.0.jar` (13 classes, 290 SRG) | PASS (FML disabled client-only mod cleanly, `0` blocking) |
| `smoke1122` | Native 1.12.2 built-in fixture | n/a | 25 | `smoke1122-1.0.0.jar` (2 classes, 14 SRG) | PASS (`loaded=['smoke1122']`, `0` blocking) |

### Build + SRG Verified (Client-Only; Pending Windows Client Strict)

| Case | Origin | Pinned Commit | Rewrites | Built JAR (SRG hits) | Dedicated Server Note |
| :--- | :--- | :--- | ---: | :--- | :--- |
| `rt-tipthescales-189` | Round-trip `1.8.9 -> 1.12.2 -> 1.8.9` (`jaredlll08/TipTheScales`, AT-widened `GuiOptionsRowList#createButton -> func_148182_a`) | `898ea8c0` | 17 | `TipTheScales-1.8.9-3.0.0.jar` (8 classes, 59 SRG) | Upstream `@Mod` omits `clientSideOnly=true` and references client-only `CustomModLoadingErrorDisplayException` in `preInit`; cannot boot on dedicated server (pending Windows Client Strict) |

### Verified Fail-Closed Refusal Controls (`16` upstream projects, zero disk mutation)

Every conversion below stopped cleanly during migration before writing mutated
files on disk when encountering 1.9–1.12-only features, bytecode coremods, or
unmapped offline build dependencies:

- **1.12.2 ASM coremods (`IFMLLoadingPlugin` / `IClassTransformer`)**:
  `zlainsama/OfflineSkins` (`3a5d2a65`), `lumien231/Chunk-Animator` (`18785c57`),
  `lumien231/Hardcore-Darkness` (`c32130c6`), `TwelveIterationMods/DefaultOptions`
  round-trip (`6b8c485b`), `lumien231/Bloodmoon` round-trip (`47fca6af`).
- **Unmapped Gradle plugins / dependencies / repositories (including local
  `apply from:` scripts)**: `portablejim/VeinMiner` (`f7688363`,
  `org.ajoberstar.grgit`), `YaLTeR/MouseTweaks` (`c980bc11`, LiteLoader +
  Mixin), `TwelveIterationMods/TrashSlot` (`a9146aff`, JEI + CurseForge Maven in
  local `dependencies.gradle` / `common.gradle`),
  `way2muchnoise/BetterAdvancements` (`d425d733`, JEI + remote Maven).
- **1.12.2 JSON recipe data**: `VsnGamer/ElevatorMod` (`84c6a52b`, 16 JSON
  recipes with no Forge 1.8.9 loader).
- **Absent 1.9–1.12 vanilla/Forge APIs**: `jaredlll08/Clumps` (`c607c2b4`,
  `SoundEvents`, `SoundCategory`, `Enchantments.MENDING`), `iChun/Ding`
  (`b4834275`, `SoundEvent`), `jaredlll08/Controlling` native 1.12.2
  (`f64f1c3e`, `net.minecraftforge.client.settings.KeyModifier`),
  `zlainsama/CleanView` (`f6974b56`, `PotionUtils`), `Guichaguri/BetterFps`
  (`7ea260f2`, `CriteriaTriggers`, `NonNullList`, `sendStatusMessage(true)`, ASM
  coremod), `bl4ckscor3/Sit` (`2f3aca19`, `@Config`, `@Mod.EventBusSubscriber`).
