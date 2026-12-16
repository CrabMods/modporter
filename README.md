# ModPorter — Rule-Based Mod Porter & Migration Tool for Minecraft

ModPorter helps Minecraft Java Edition mod developers migrate a project to a
new game version or loader. It applies version-specific rules to Java source,
Gradle builds and resources. You can inspect a project, preview the changes
and test the converted copy before deciding what to release.

<!-- modporter:auto:header-links:start -->
**[Download v0.5.7](https://github.com/CrabMods/modporter/releases/tag/v0.5.7)** ·
**[Interactive Showcase](https://crabmods.com/tools/modporter)** ·
**[Tested Mods (31)](docs/tested-mods.json)** ·
**[Architecture](docs/ARCHITECTURE.md)** ·
**[Report Issue](https://github.com/CrabMods/modporter/issues)**
<!-- modporter:auto:header-links:end -->

## Supported Migration Routes

<!-- modporter:auto:routes:start -->
| Route | Status | Target Stack | CLI Flags | Strict Result |
| --- | --- | --- | --- | --- |
| **Forge `1.7.10` -> Forge `1.8.9`** | Experimental | Forge `11.15.1.2318-1.8.9`, Java `8`, Gradle `2.14`, ForgeGradle `2.1-SNAPSHOT` | `--experimental --sdk-lock ./sdk.json` | **7** mods ([v0.5.5](docs/strict-0.5.5.json): `7/7`, `46` blocks, `114` items, `2` creatures) |
| **Forge `1.8.9` -> Forge `1.12.2`** | Experimental | Forge `14.23.5.2860`, Java `8`, Gradle `4.9`, ForgeGradle `3.0.197` | `--experimental --sdk-lock ./sdk.json` | **13** mods ([v0.5.7](docs/strict-0.5.7.json): `13/13`, `230` blocks, `385` items, `75` creatures) |
| **Forge `1.16.5` -> Forge `1.18.2`** | Experimental | Forge `40.3.0`, Java `17`, Gradle `8.8`, ForgeGradle `[6.0,6.2)` | `--experimental --sdk-lock ./sdk.json` | Pending strict suite |
| **Forge `1.20.1` -> NeoForge `1.21.1`** | Available | NeoForge `21.1.230`, Java `21`, Gradle `8.14.4`, ModDevGradle `2.0.140` | *(default)* | **11** mods ([v0.5.1](docs/strict-0.5.1.json): `11/11`, `274` GameTests) |
| **NeoForge `1.21.1` -> NeoForge `26.1.2`** | Experimental | NeoForge `26.1.2.126`, Java `25`, unobfuscated, Gradle `9.2.1`, ModDevGradle `2.0.148` | `--experimental` | **11** mods (2 two-hop, 9 prepared; [v0.5.1](docs/strict-0.5.1.json): `33` lanes) |

*Multi-hop `1.20.1 -> 26.1.2` runs sequentially (`1.20.1 -> 1.21.1`, then `1.21.1 -> 26.1.2`); verified end-to-end on Construction Wand, InstantWorldMirror.*
<!-- modporter:auto:routes:end -->

## Quick Start

<!-- modporter:auto:quickstart:start -->
Requires **Java 17+** to run the CLI.

```sh
# 1. Download & verify v0.5.7
curl -fsSLO https://github.com/CrabMods/modporter/releases/download/v0.5.7/modporter-0.5.7-all.jar
curl -fsSLO https://github.com/CrabMods/modporter/releases/download/v0.5.7/SHA256SUMS
sha256sum -c SHA256SUMS

# 2. Inspect & plan (read-only)
java -jar modporter-0.5.7-all.jar inspect --src ./my-mod
java -jar modporter-0.5.7-all.jar plan --src ./my-mod --from forge@1.20.1 --to neoforge@1.21.1

# 3a. Forge 1.7.10 -> Forge 1.8.9 (Experimental; Java 8 target; requires sdk.json)
java -jar modporter-0.5.7-all.jar port --src ./my-mod --out ./out-1.8.9 \
  --from forge@1.7.10 --to forge@1.8.9 --experimental --offline --sdk-lock ./sdk.json

# 3b. Forge 1.8.9 -> Forge 1.12.2 (Experimental; Java 8 target; requires sdk.json)
java -jar modporter-0.5.7-all.jar port --src ./my-mod --out ./out-1.12.2 \
  --from forge@1.8.9 --to forge@1.12.2 --experimental --offline --sdk-lock ./sdk.json

# 3c. Forge 1.16.5 -> Forge 1.18.2 (Experimental; Java 17 target; requires sdk.json)
java -jar modporter-0.5.7-all.jar port --src ./my-mod --out ./out-1.18.2 \
  --from forge@1.16.5 --to forge@1.18.2 --experimental --offline --sdk-lock ./sdk.json

# 3d. Forge 1.20.1 -> NeoForge 1.21.1 (Java 21; auto-resolves SDKs)
java -jar modporter-0.5.7-all.jar port --src ./my-mod --out ./out-1.21.1 \
  --from forge@1.20.1 --to neoforge@1.21.1

# 3e. NeoForge 1.21.1 -> NeoForge 26.1.2 (Experimental; JDK 21 source -> Java 25 / Gradle 9.2.1)
export MODPORTER_JAVA_21_HOME=/path/to/jdk-21
export MODPORTER_JAVA_25_HOME=/path/to/jdk-25
java -jar modporter-0.5.7-all.jar port --src ./my-mod --out ./out-26.1.2 \
  --from neoforge@1.21.1 --to neoforge@26.1.2 --experimental
```

- Set `MODPORTER_JAVA_21_HOME` / `MODPORTER_JAVA_25_HOME` when those JDKs are not your active `JAVA_HOME`. Keep `--out` outside `--src`. For `1.7.10 -> 1.8.9`, `1.8.9 -> 1.12.2`, `1.16.5 -> 1.18.2`, prepare `sdk.json` first ([1.8.9 SDK guide](docs/legacy-world-validation.md), [1.12.2 SDK guide](docs/forge1122-world-validation.md)).
- Install the agent skill (`npx skills add CrabMods/modporter`, [SKILL.md](skills/modporter/SKILL.md)) or copy [modporter-port.yml](examples/github-workflows/modporter-port.yml) into `.github/workflows/`.
<!-- modporter:auto:quickstart:end -->

## Tested Mods

<!-- modporter:auto:benchmarks:start -->
Thank you to the authors and contributors of the projects listed below.
Explore the [test results by Minecraft version](https://crabmods.com/tools/modporter#matrix) or see the [catalog](docs/tested-mods.json) for source revisions and licenses.

<details>
<summary>View all 31 projects in alphabetical order</summary>

| Original project | Routes tested |
| --- | --- |
| [Archmagus](https://github.com/Agadar/Archmagus/tree/7a776eb4fa4eba423fdc509cccba2703dd2161a6) | `1.8.9 -> 1.12.2` |
| [Automagy](https://www.curseforge.com/minecraft/mc-mods/automagy/files/2304977) | `1.8.9 -> 1.12.2` *(reconstructed)* |
| [BetterStorage](https://github.com/copygirl/BetterStorage/tree/f48dcb1243df6f1fc2fc8c605de2493f49ef4503) | `1.7.10 -> 1.8.9` |
| [Beyond the Veil](https://github.com/valeriotor/Beyond-The-Veil/tree/f86887c1) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* |
| [BigTrees](https://github.com/vidaj/bigtrees/tree/75170fcd05caa49296f7e2f4a99d352813070277) | `1.8.9 -> 1.12.2` |
| [BuildCraft Additions](https://github.com/AEnterprise/Buildcraft-Additions/tree/63e9ab1ca223a3e14dba203ef661c08309f6410e) | `1.7.10 -> 1.8.9` |
| [Construction Wand](https://github.com/Theta-Dev/ConstructionWand/tree/bc64f11a7d799e921995821878a031bcfde4e22a) | `1.20.1 -> 1.21.1 -> 26.1.2` *(two-hop)* |
| [Create](https://github.com/Creators-of-Create/Create) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* |
| [Cuchaz Ships](https://github.com/cuchaz/ships-mod/tree/d319e9eb8d14cb5ba75eb9264654e3c2674391c7) | `1.7.10 -> 1.8.9` *(rebuilt dep)* |
| [Hot Bath](https://github.com/CrabMods/hotBath/tree/7d284519) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* |
| [Hydraulicraft](https://github.com/K-4U/Hydraulicraft/tree/45d6e77c3b35920c82e3c05364897128f58f72b6) | `1.8.9 -> 1.12.2` |
| [InfiniteInvo](https://github.com/Funwayguy/InfiniteInvo/tree/e1213efe9ab90134bd1a007b3ffd4552cf6e6236) | `1.8.9 -> 1.12.2` |
| [InstantWorldMirror](https://github.com/CrabMods/InstantWorldMirror/tree/eeeafdb6) | `1.20.1 -> 1.21.1 -> 26.1.2` *(two-hop)* |
| [Intangible](https://www.curseforge.com/minecraft/mc-mods/intangible/files/2284654) | `1.8.9 -> 1.12.2` *(reconstructed)* |
| [K4Lib](https://github.com/K-4U/K4Lib/tree/6f40112f62d597ffb8d6b76845a8e6d9ad8565cc) | `1.8.9 -> 1.12.2` |
| [Loot++](https://www.curseforge.com/minecraft/mc-mods/loot/files/2313594) | `1.8.9 -> 1.12.2` *(reconstructed)* |
| [MCMultiPart](https://github.com/amadornes/MCMultiPart/tree/10d8b589a1e06956b1b36175dfc048d58d23a979) | `1.8.9 -> 1.12.2` |
| [Mine & Blade: Battlegear 2](https://github.com/Mine-and-blade-admin/Battlegear2/tree/8789c1da0e02321c00b54d2a1838ec9002f45b56) | `1.8.9 -> 1.12.2` |
| [Paint This!](https://github.com/pau101/Paint-This/tree/49f755f86088d43d45f29d2cad11a53c53fa3754) | `1.8.9 -> 1.12.2` |
| [Project Blue](https://www.csse.canterbury.ac.nz/greg.ewing/minecraft/mods/ProjectBlue/) | `1.7.10 -> 1.8.9` |
| [RF Windmills](https://github.com/EmilyMansfield/rfwindmill/tree/b00fd2f4cd51a336df89aa720aa106e68fd48c41) | `1.7.10 -> 1.8.9` |
| [Sakura Mod](https://github.com/0999312/Sakura_mod/tree/0201301e) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* |
| [ShowerCore](https://github.com/CrabMods/ShowerCore/tree/2f17206e) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* |
| [StarMeowCraft](https://github.com/rawchickenNEG/StarMeowCraft/tree/77c9f63b) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* |
| [Steve's Workshop](https://github.com/Vswe/Production) | `1.7.10 -> 1.8.9` *(reconstructed)* |
| [Thaumcraft](https://www.curseforge.com/minecraft/mc-mods/thaumcraft/files/2287496) | `1.8.9 -> 1.12.2` *(reconstructed)* |
| [The Aether](https://github.com/The-Aether-Team/The-Aether/tree/2f0be3a5) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* |
| [Tubes](https://github.com/Schmoller/Tubes/tree/e9f50892e4accadcdd873980fbf9c3b4012c6e2b) | `1.7.10 -> 1.8.9` |
| [Twilight Forest](https://github.com/TeamTwilight/twilightforest/tree/1bc3a4c2) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* |
| [WorldEdit (Forge)](https://github.com/EngineHub/WorldEdit/tree/b04ab0e267285e51bcc064a25cf429f10f9b4aba) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* |
| [Zelda Sword Skills](https://github.com/coolAlias/ZeldaSwordSkills/tree/7cb8b870b42d4f1a87eba4c49a818486ec748f3b) | `1.8.9 -> 1.12.2` |

A two-hop test uses the output of the first migration as input to the second. Prepared inputs are project snapshots assembled for testing. Reconstructed inputs come from a released JAR.

</details>
<!-- modporter:auto:benchmarks:end -->

Each result covers the versions, inputs and scenarios in its
[test record](docs/BENCHMARKING.md). The [Forge 1.8.9](docs/legacy-world-validation.md)
and [Forge 1.12.2](docs/forge1122-world-validation.md) guides describe the in-game
checks. Please test the gameplay and integrations your project relies on
before distributing a port. You can [report migration issues](https://github.com/CrabMods/modporter/issues)
with the source revision and steps to reproduce them.

## Architecture & Building from Source

The [backend directories](backends) are named for the full source-to-target route.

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
# Build, run tests, and package fat JAR (requires JDK 17 & 21, Python)
./mod-build.ps1 build shadowJar --no-daemon `
  '-Dorg.gradle.jvmargs=-Xmx4g' `
  '-Pkotlin.compiler.execution.strategy=in-process'

# Run root (1.21.1 + 1.8.9 + 1.12.2) and 26.1.2 backend rule tests
./mod-build.ps1 gradle :test :backend-neoforge-2612:test --no-daemon
```

## License

ModPorter is licensed under [Apache-2.0](LICENSE). Third-party dependencies
and regression fixtures retain their own licenses. See [NOTICE](NOTICE) and
[third-party attribution](third_party/README.md). Original mod copyrights and
licenses remain with their respective owners.
