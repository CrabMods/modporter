# ModPorter — Rule-Based Mod Porter & Migration Tool for Minecraft

ModPorter is a **Minecraft mod porting tool** for multiple Forge and NeoForge
versions. One component ZIP includes a Java CLI and extensible migration
pipelines. Choose a source and target to preview changes to Java code, Gradle
builds and resources before converting a copy of your project.

<!-- modporter:auto:header-links:start -->
**[Component ZIP](https://github.com/CrabMods/modporter/releases/download/v0.5.19/modporter-0.5.19-components.zip)** ·
**[Download v0.5.19](https://github.com/CrabMods/modporter/releases/tag/v0.5.19)** ·
**[Interactive Showcase](https://crabmods.com/tools/modporter)** ·
**[Tested Mods (41)](docs/tested-mods.json)** ·
**[Architecture](docs/ARCHITECTURE.md)** ·
**[Report Issue](https://github.com/CrabMods/modporter/issues)**
<!-- modporter:auto:header-links:end -->

## Supported Migration Routes

<!-- modporter:auto:routes:start -->
| Route | Status | Target Stack | CLI Flags | Strict Result |
| --- | --- | --- | --- | --- |
| **Forge `1.7.10` -> Forge `1.8.9`** | Experimental | Forge `11.15.1.2318-1.8.9`, Java `8`, Gradle `2.14`, ForgeGradle `2.1-SNAPSHOT` | `--experimental --offline --sdk-lock ./sdk.json` | **7** mods ([v0.5.5](docs/strict-0.5.5.json): `7/7`, `46` blocks, `114` items, `2` creatures) |
| **Forge `1.8.9` -> Forge `1.12.2`** | Experimental | Forge `14.23.5.2860`, Java `8`, Gradle `4.9`, ForgeGradle `3.0.197` | `--experimental --offline --sdk-lock ./sdk.json` | **13** mods ([v0.5.8](docs/strict-0.5.8.json): `13/13`, `230` blocks, `385` items, `75` creatures) |
| **Forge `1.12.2` -> Forge `1.16.5`** | Experimental | Forge `36.2.42`, Java `8`, Gradle `8.4`, ForgeGradle `[6.0,6.2)` | `--experimental --offline --sdk-lock ./sdk.json` | [World checks · 12 upstream + 1 prepared](docs/forge1165-world-validation.md#verification-scope) |
| **Forge `1.16.5` -> Forge `1.18.2`** | Experimental | Forge `40.3.0`, Java `17`, Gradle `8.8`, ForgeGradle `[6.0,6.2)` | `--experimental --offline --sdk-lock ./sdk.json` | **10** mods ([v0.5.8](docs/strict-0.5.8-forge1182.json): `10/10`, `624` blocks, `1057` items, `68` creatures) |
| **Forge `1.18.2` -> Forge `1.19.2`** | Experimental | Forge `43.5.0`, Java `17`, Gradle `8.8`, ForgeGradle `[6.0,6.2)` | `--experimental --offline --sdk-lock ./sdk.json` | **13** mods ([v0.5.11](docs/strict-0.5.11-forge1192.json): `13/13`, `274` blocks, `502` items, `36` creatures) |
| **Forge `1.19.2` -> Forge `1.20.1`** | Experimental | Forge `47.4.0`, Java `17`, Gradle `8.8`, ForgeGradle `[6.0,6.2)` | `--experimental --offline --sdk-lock ./sdk.json` | [World checks · 16 projects and limits](docs/forge1201-world-validation.md#verification-scope) |
| **Fabric `1.20.1` -> Fabric `1.21.1`** | Experimental | Fabric `0.18.4`, Java `21`, Gradle `9.7.0`, net.fabricmc.fabric-loom-remap `1.18.2` | `--experimental --offline --sdk-lock ./sdk.json` | 1 native ([v0.5.12](docs/verification-0.5.12-fabric.json), 6 checks) |
| **Forge `1.20.1` -> Forge `1.19.2`** | Experimental | Forge `43.5.0`, Java `17`, Gradle `8.8`, ForgeGradle `[6.0,6.2)` | `--experimental --offline --sdk-lock ./sdk.json` | [World checks · scope and limits](docs/forge1192-backport-world-validation.md#verification-scope) |
| **Forge `1.20.1` -> NeoForge `1.21.1`** | Available | NeoForge `21.1.230`, Java `21`, Gradle `8.14.4`, ModDevGradle `2.0.140` | *(default)* | **11** mods ([v0.5.1](docs/strict-0.5.1.json): `11/11`, `274` GameTests) |
| **Fabric `1.21.1` -> NeoForge `1.21.1`** | Experimental | NeoForge `21.1.230`, Java `21`, Gradle `8.14.4`, ModDevGradle `2.0.140` | `--experimental --offline --sdk-lock ./sdk.json` | Pending strict suite |
| **Fabric `1.21.1` -> Fabric `26.1.2`** | Experimental | Fabric `0.19.5`, Java `25`, unobfuscated, Gradle `9.5.0`, net.fabricmc.fabric-loom `1.17.21` | `--experimental --offline --sdk-lock ./sdk.json` | 1 native + 1 chained ([v0.5.12](docs/verification-0.5.12-fabric.json), 10 checks) |
| **NeoForge `1.21.1` -> Forge `1.20.1`** | Experimental | Forge `47.4.0`, Java `17`, Gradle `8.8`, ForgeGradle `[6.0,6.2)` | `--experimental` | Pending strict suite |
| **NeoForge `1.21.1` -> NeoForge `26.1.2`** | Experimental | NeoForge `26.1.2.126`, Java `25`, unobfuscated, Gradle `9.2.1`, ModDevGradle `2.0.148` | `--experimental` | **11** mods (2 two-hop, 9 prepared; [v0.5.1](docs/strict-0.5.1.json): `33` lanes) |
| **NeoForge `26.1.2` -> NeoForge `1.21.1`** | Experimental | NeoForge `21.1.230`, Java `21`, Gradle `8.14.4`, ModDevGradle `2.0.140` | `--experimental` | Pending strict suite |
| **NeoForge `26.2` -> NeoForge `26.1.2`** | Experimental | NeoForge `26.1.2.126`, Java `25`, unobfuscated, Gradle `9.2.1`, ModDevGradle `2.0.148` | `--experimental` | Pending strict suite |

*Multi-hop `1.20.1 -> 26.1.2` runs sequentially (`1.20.1 -> 1.21.1`, then `1.21.1 -> 26.1.2`); verified end-to-end on Construction Wand, InstantWorldMirror.*
<!-- modporter:auto:routes:end -->

## Quick Start

<!-- modporter:auto:quickstart:start -->
Download one [component ZIP](https://github.com/CrabMods/modporter/releases/download/v0.5.19/modporter-0.5.19-components.zip) for all **15** bundled migration pipelines. Requires **Java 17+**.
Keep `core/`, `lib/`, `components/` and `components.lock.json` together. The launcher loads the pipeline selected by `--from` and `--to`.
Extract each release into a new directory to avoid mixing component versions.

### Windows PowerShell

```powershell
$ErrorActionPreference = 'Stop'
$zip = 'modporter-0.5.19-components.zip'
$url = 'https://github.com/CrabMods/modporter/releases/download/v0.5.19/' + $zip
Invoke-WebRequest $url -OutFile $zip
Invoke-WebRequest "$url.sha256" -OutFile "$zip.sha256"
$expected = (Get-Content -Raw "$zip.sha256").Split(" ")[0]
if ((Get-FileHash $zip -Algorithm SHA256).Hash -ne $expected) { throw 'ZIP checksum mismatch' }
if (Test-Path .\modporter-cli) { throw 'Choose a fresh directory' }
Expand-Archive -LiteralPath $zip -DestinationPath .\modporter-cli
.\modporter-cli\modporter.cmd routes
```

Use `.\modporter-cli\modporter.cmd` in place of `./modporter-cli/modporter` in the examples below.

### Linux and macOS

On macOS, replace `sha256sum -c` with `shasum -a 256 -c`. Stop if any installation step fails.

```sh
# 1. Download, verify and extract v0.5.19 in a fresh directory
curl -fsSLO https://github.com/CrabMods/modporter/releases/download/v0.5.19/modporter-0.5.19-components.zip &&
curl -fsSLO https://github.com/CrabMods/modporter/releases/download/v0.5.19/modporter-0.5.19-components.zip.sha256 &&
sha256sum -c modporter-0.5.19-components.zip.sha256 &&
test ! -e ./modporter-cli &&
unzip -q modporter-0.5.19-components.zip -d ./modporter-cli &&
./modporter-cli/modporter routes

# 2. Inspect the project and preview a pipeline
./modporter-cli/modporter inspect --src ./my-mod
./modporter-cli/modporter plan --src ./my-mod --from forge@1.20.1 --to neoforge@1.21.1

# 3. Run ONE of the following pipelines.

# 3a. Forge 1.7.10 -> Forge 1.8.9 (Experimental; Java 8 target; requires sdk.json)
./modporter-cli/modporter port --src ./my-mod --out ./out-1.8.9 \
  --from forge@1.7.10 --to forge@1.8.9 --experimental --offline --sdk-lock ./sdk.json

# 3b. Forge 1.8.9 -> Forge 1.12.2 (Experimental; Java 8 target; requires sdk.json)
./modporter-cli/modporter port --src ./my-mod --out ./out-1.12.2 \
  --from forge@1.8.9 --to forge@1.12.2 --experimental --offline --sdk-lock ./sdk.json

# 3c. Forge 1.12.2 -> Forge 1.16.5 (Experimental; Java 8 target; requires sdk.json)
./modporter-cli/modporter port --src ./my-mod --out ./out-1.16.5 \
  --from forge@1.12.2 --to forge@1.16.5 --experimental --offline --sdk-lock ./sdk.json

# 3d. Forge 1.16.5 -> Forge 1.18.2 (Experimental; Java 17 target; requires sdk.json)
./modporter-cli/modporter port --src ./my-mod --out ./out-1.18.2 \
  --from forge@1.16.5 --to forge@1.18.2 --experimental --offline --sdk-lock ./sdk.json

# 3e. Forge 1.18.2 -> Forge 1.19.2 (Experimental; Java 17 target; requires sdk.json)
./modporter-cli/modporter port --src ./my-mod --out ./out-1.19.2 \
  --from forge@1.18.2 --to forge@1.19.2 --experimental --offline --sdk-lock ./sdk.json

# 3f. Forge 1.19.2 -> Forge 1.20.1 (Experimental; Java 17 target; requires sdk.json)
./modporter-cli/modporter port --src ./my-mod --out ./out-1.20.1 \
  --from forge@1.19.2 --to forge@1.20.1 --experimental --offline --sdk-lock ./sdk.json

# 3g. Fabric 1.20.1 -> Fabric 1.21.1 (Experimental; Java 21 target; requires sdk-lock.json)
./modporter-cli/modporter port --src ./my-mod --out ./out-fabric-1.21.1 \
  --from fabric@1.20.1 --to fabric@1.21.1 --experimental --offline --sdk-lock ./sdk-1201/sdk-lock.json

# 3h. Forge 1.20.1 -> Forge 1.19.2 (Experimental; Java 17 target; requires sdk.json)
./modporter-cli/modporter port --src ./my-mod --out ./out-1.19.2 \
  --from forge@1.20.1 --to forge@1.19.2 --experimental --offline --sdk-lock ./sdk.json

# 3i. Forge 1.20.1 -> NeoForge 1.21.1 (Java 21; auto-resolves SDKs)
./modporter-cli/modporter port --src ./my-mod --out ./out-1.21.1 \
  --from forge@1.20.1 --to neoforge@1.21.1

# 3j. Fabric 1.21.1 -> NeoForge 1.21.1 (Experimental; Java 21 target; requires sdk-lock.json)
./modporter-cli/modporter port --src ./my-mod --out ./out-fabric-1.21.1 \
  --from fabric@1.21.1 --to neoforge@1.21.1 --experimental --offline --sdk-lock ./sdk-1211/sdk-lock.json

# 3k. Fabric 1.21.1 -> Fabric 26.1.2 (Experimental; Java 25 target; requires sdk-lock.json)
./modporter-cli/modporter port --src ./my-mod --out ./out-fabric-26.1.2 \
  --from fabric@1.21.1 --to fabric@26.1.2 --experimental --offline --sdk-lock ./sdk-1211/sdk-lock.json

# 3l. NeoForge 1.21.1 -> Forge 1.20.1 (Experimental; JDK 21 source -> Java 17 / Gradle 8.8)
export MODPORTER_JAVA_21_HOME=/path/to/jdk-21
./modporter-cli/modporter port --src ./my-mod --out ./out-1.20.1 \
  --from neoforge@1.21.1 --to forge@1.20.1 --experimental

# 3m. NeoForge 1.21.1 -> NeoForge 26.1.2 (Experimental; JDK 21 source -> Java 25 / Gradle 9.2.1)
export MODPORTER_JAVA_21_HOME=/path/to/jdk-21
export MODPORTER_JAVA_25_HOME=/path/to/jdk-25
./modporter-cli/modporter port --src ./my-mod --out ./out-26.1.2 \
  --from neoforge@1.21.1 --to neoforge@26.1.2 --experimental

# 3n. NeoForge 26.1.2 -> NeoForge 1.21.1 (Experimental; JDK 25 source -> Java 21 / Gradle 8.14.4)
export MODPORTER_JAVA_25_HOME=/path/to/jdk-25
./modporter-cli/modporter port --src ./my-mod --out ./out-1.21.1 \
  --from neoforge@26.1.2 --to neoforge@1.21.1 --experimental

# 3o. NeoForge 26.2 -> NeoForge 26.1.2 (Experimental; JDK 25 source -> Java 25 / Gradle 9.2.1)
export MODPORTER_JAVA_25_HOME=/path/to/jdk-25
./modporter-cli/modporter port --src ./my-mod --out ./out-26.1.2 \
  --from neoforge@26.2 --to neoforge@26.1.2 --experimental
```

- Set `MODPORTER_JAVA_21_HOME` / `MODPORTER_JAVA_25_HOME` when those JDKs are not your active `JAVA_HOME`. Keep `--out` outside `--src`. Prepare `sdk.json` for [forge@1.7.10 -> forge@1.8.9](docs/legacy-world-validation.md), [forge@1.8.9 -> forge@1.12.2](docs/forge1122-world-validation.md), [forge@1.12.2 -> forge@1.16.5](docs/forge1165-world-validation.md), [forge@1.16.5 -> forge@1.18.2](docs/forge1182-world-validation.md), [forge@1.18.2 -> forge@1.19.2](docs/forge1192-world-validation.md), [forge@1.19.2 -> forge@1.20.1](docs/forge1201-world-validation.md), [fabric@1.20.1 -> fabric@1.21.1](docs/fabric-world-validation.md), [forge@1.20.1 -> forge@1.19.2](docs/forge1192-backport-world-validation.md), `fabric@1.21.1 -> neoforge@1.21.1`, [fabric@1.21.1 -> fabric@26.1.2](docs/fabric-world-validation.md).
- Install the agent skill (`npx skills add CrabMods/modporter`, [SKILL.md](skills/modporter/SKILL.md)) or copy [modporter-port.yml](examples/github-workflows/modporter-port.yml) into `.github/workflows/`.
<!-- modporter:auto:quickstart:end -->

## Tested Mods

<!-- modporter:auto:benchmarks:start -->
Thank you to the authors and contributors of the projects listed below.
Explore the [test results by Minecraft version](https://crabmods.com/tools/modporter#matrix) or see the [catalog](docs/tested-mods.json) for source revisions and licenses.

<details>
<summary>View all 41 projects in alphabetical order</summary>

| Original project | Routes tested |
| --- | --- |
| [Archmagus](https://github.com/Agadar/Archmagus/tree/7a776eb4fa4eba423fdc509cccba2703dd2161a6) | `1.8.9 -> 1.12.2` |
| [Atum 2](https://github.com/TeamMetallurgy/Atum2/tree/a0258c23061f59192367d61e5885b49b26960fe2) | `1.16.5 -> 1.18.2` |
| [Automagy](https://www.curseforge.com/minecraft/mc-mods/automagy/files/2304977) | `1.8.9 -> 1.12.2` *(reconstructed)* |
| [Better Diving](https://github.com/Meldexun/BetterDiving/tree/ba922987e656b21c455f3ba5ad504f39c7554b70) | `1.16.5 -> 1.18.2` |
| [BetterStorage](https://github.com/copygirl/BetterStorage/tree/f48dcb1243df6f1fc2fc8c605de2493f49ef4503) | `1.7.10 -> 1.8.9` |
| [Beyond the Veil](https://github.com/valeriotor/Beyond-The-Veil/tree/f86887c1) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* |
| [BigTrees](https://github.com/vidaj/bigtrees/tree/75170fcd05caa49296f7e2f4a99d352813070277) | `1.8.9 -> 1.12.2` |
| [BuildCraft Additions](https://github.com/AEnterprise/Buildcraft-Additions/tree/63e9ab1ca223a3e14dba203ef661c08309f6410e) | `1.7.10 -> 1.8.9` |
| [Chinese Workshop](https://github.com/574448121/ChineseWorkshop/tree/4688446c3bf5a604911a3230f57162533cf76d15) | `1.16.5 -> 1.18.2` |
| [Construct's Armory](https://github.com/illusivesoulworks/constructsarmory/tree/509d429fa367eee2bdcf288cf68e6f4726dfde31) | `1.16.5 -> 1.18.2` |
| [Construction Wand](https://github.com/Theta-Dev/ConstructionWand/tree/bc64f11a7d799e921995821878a031bcfde4e22a) | `1.20.1 -> 1.21.1 -> 26.1.2` *(two-hop)* |
| [Create](https://github.com/Creators-of-Create/Create) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* |
| [Cuchaz Ships](https://github.com/cuchaz/ships-mod/tree/d319e9eb8d14cb5ba75eb9264654e3c2674391c7) | `1.7.10 -> 1.8.9` *(rebuilt dep)* |
| [Fish's Undead Rising](https://github.com/FuGu0416/Fishs_Undead_Rising/tree/22e08f0a03a65c1dcdc1f5ef06b4728597d12251) | `1.16.5 -> 1.18.2` |
| [Hot Bath](https://github.com/CrabMods/hotBath/tree/7d284519) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* |
| [Hydraulicraft](https://github.com/K-4U/Hydraulicraft/tree/45d6e77c3b35920c82e3c05364897128f58f72b6) | `1.8.9 -> 1.12.2` |
| [InfiniteInvo](https://github.com/Funwayguy/InfiniteInvo/tree/e1213efe9ab90134bd1a007b3ffd4552cf6e6236) | `1.8.9 -> 1.12.2` |
| [InstantWorldMirror](https://github.com/CrabMods/InstantWorldMirror/tree/eeeafdb6) | `1.20.1 -> 1.21.1 -> 26.1.2` *(two-hop)* |
| [Intangible](https://www.curseforge.com/minecraft/mc-mods/intangible/files/2284654) | `1.8.9 -> 1.12.2` *(reconstructed)* |
| [K4Lib](https://github.com/K-4U/K4Lib/tree/6f40112f62d597ffb8d6b76845a8e6d9ad8565cc) | `1.8.9 -> 1.12.2` |
| [Loot Games](https://github.com/TimeConqueror/LootGames/tree/076767b751c8cc38205df917058f31893b9767c7) | `1.16.5 -> 1.18.2` |
| [Loot++](https://www.curseforge.com/minecraft/mc-mods/loot/files/2313594) | `1.8.9 -> 1.12.2` *(reconstructed)* |
| [MCMultiPart](https://github.com/amadornes/MCMultiPart/tree/10d8b589a1e06956b1b36175dfc048d58d23a979) | `1.8.9 -> 1.12.2` |
| [Mine & Blade: Battlegear 2](https://github.com/Mine-and-blade-admin/Battlegear2/tree/8789c1da0e02321c00b54d2a1838ec9002f45b56) | `1.8.9 -> 1.12.2` |
| [Open Terrain Generator](https://github.com/PG85/OpenTerrainGenerator/tree/f63635d61a9aaba894275d47e4f58da39d7e8b05) | `1.16.5 -> 1.18.2` |
| [Paint This!](https://github.com/pau101/Paint-This/tree/49f755f86088d43d45f29d2cad11a53c53fa3754) | `1.8.9 -> 1.12.2` |
| [Project Blue](https://www.csse.canterbury.ac.nz/greg.ewing/minecraft/mods/ProjectBlue/) | `1.7.10 -> 1.8.9` |
| [RandomPatches](https://github.com/TheRandomLabs/RandomPatches/tree/acec31ba25abd8d288d9103c6dd650de9ae6cbd2) | `1.16.5 -> 1.18.2` |
| [RF Windmills](https://github.com/EmilyMansfield/rfwindmill/tree/b00fd2f4cd51a336df89aa720aa106e68fd48c41) | `1.7.10 -> 1.8.9` |
| [Sakura Mod](https://github.com/0999312/Sakura_mod/tree/0201301e) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* |
| [ShowerCore](https://github.com/CrabMods/ShowerCore/tree/2f17206e) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* |
| [StarMeowCraft](https://github.com/rawchickenNEG/StarMeowCraft/tree/77c9f63b) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* |
| [Steve's Workshop](https://github.com/Vswe/Production) | `1.7.10 -> 1.8.9` *(reconstructed)* |
| [Thaumcraft](https://www.curseforge.com/minecraft/mc-mods/thaumcraft/files/2287496) | `1.8.9 -> 1.12.2` *(reconstructed)* |
| [The Aether](https://github.com/The-Aether-Team/The-Aether/tree/2f0be3a5) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* |
| [Transport](https://github.com/BrassGoggledCoders/Transport/tree/4cb94901f4ae1ca6964162963588cd45be2228d1) | `1.16.5 -> 1.18.2` |
| [Tubes](https://github.com/Schmoller/Tubes/tree/e9f50892e4accadcdd873980fbf9c3b4012c6e2b) | `1.7.10 -> 1.8.9` |
| [Twilight Forest](https://github.com/TeamTwilight/twilightforest/tree/1bc3a4c2) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* |
| [WorldEdit (Forge)](https://github.com/EngineHub/WorldEdit/tree/b04ab0e267285e51bcc064a25cf429f10f9b4aba) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* |
| [YUNG's Better Portals](https://github.com/YUNG-GANG/YUNGs-Better-Portals/tree/c08eb5f06d5ec90a8d19b3cd06dc1d82283031c3) | `1.16.5 -> 1.18.2` |
| [Zelda Sword Skills](https://github.com/coolAlias/ZeldaSwordSkills/tree/7cb8b870b42d4f1a87eba4c49a818486ec748f3b) | `1.8.9 -> 1.12.2` |

A two-hop test uses the output of the first migration as input to the second. Prepared inputs are project snapshots assembled for testing. Reconstructed inputs come from a released JAR.

</details>
<!-- modporter:auto:benchmarks:end -->

Each result covers the versions, inputs and scenarios in its
[test record](docs/BENCHMARKING.md). See the [SDK guides](#quick-start) for
in-game checks. Please test the gameplay and integrations your project relies on
before distributing a port. You can [report migration issues](https://github.com/CrabMods/modporter/issues)
with the source revision and steps to reproduce them.

## Architecture & Building from Source

Each [backend](backends) declares its pipelines in `component.json`. The [distribution manifest](docs/distribution.json) lists the pipelines in the published ZIP. The ZIP contains the launcher, SDK preparation tools and verified component set. Use the same archive for local runs and automation.

- **Versioned route engine**: `inspect`, `routes`, `plan`, and `port` bind each
  run to explicit source/target platform profiles ([docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)).
- **Frontend isolation**: `backends/neoforge-1.21.1-to-neoforge-26.1.2` compiles independently
  with relocated `JavaParser 3.28.2`, Javassist, and Guava so legacy Java 21
  parsing remains isolated.
- **Owner-resolved AST rules**: Transformations resolve receiver/owner types
  against a hashed Java 21 source-classpath inventory before rewriting Java 25
  ASTs and Gradle 9 builds.
- **Pinned candidate dependencies**: `--port-catalog` pins locally built
  generated dependencies by coordinate, revision, JAR hash, and validation
  receipt ([docs/PORT_CANDIDATES.md](docs/PORT_CANDIDATES.md)).

```powershell
# Build and test the CLI, then package the component ZIP (JDK 17 & 21, Python)
./mod-build.ps1 build :componentZip --no-daemon `
  '-Dorg.gradle.jvmargs=-Xmx4g' `
  '-Pkotlin.compiler.execution.strategy=in-process'

# Discover the checks for affected pipelines
python -B scripts/check_components.py
```

## License

ModPorter is licensed under [Apache-2.0](LICENSE). Third-party dependencies
and regression fixtures retain their own licenses. See [NOTICE](NOTICE) and
[third-party attribution](third_party/README.md). Original mod copyrights and
licenses remain with their respective owners.
