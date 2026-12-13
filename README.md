# ModPorter — Rule-Based Mod Porter & Migration Tool for Minecraft

ModPorter is a deterministic, rule-based source migration tool for Minecraft
Java Edition mod developers. No language model participates in migration
execution: static project inspection, Java 21 classpath symbol resolution,
isolated versioned AST rules, Gradle toolchain rewrites, and resource/datagen
transports convert projects across explicit routes so developers can focus on
mod-specific behavior and testing.

<!-- modporter:auto:header-links:start -->
**[Download v0.5.5](https://github.com/CrabMods/modporter/releases/tag/v0.5.5)** ·
**[Interactive Showcase](https://crabmods.com/tools/modporter)** ·
**[Tested Mods Catalog (18)](docs/tested-mods.json)** ·
**[Architecture](docs/ARCHITECTURE.md)** ·
**[Report Rule Issue](https://github.com/CrabMods/modporter/issues)**
<!-- modporter:auto:header-links:end -->

## Supported Migration Routes

<!-- modporter:auto:routes:start -->
| Route | Status | Source | Target Stack | CLI Flags | Verified Coverage |
| --- | --- | --- | --- | --- | --- |
| **`1.20.1 -> 1.21.1`** | Available | Forge `1.20.1` | NeoForge `21.1.230`, Java `21`, Gradle `8.14.4`, ModDevGradle `2.0.140` | *(default)* | **11** mods ([v0.5.1 Strict](docs/strict-0.5.1.json): `11 / 11`, `274` GameTests) |
| **`1.21.1 -> 26.1.2`** | Experimental | NeoForge `1.21.1` | NeoForge `26.1.2.126`, Java `25`, unobfuscated Minecraft, Gradle `9.2.1`, ModDevGradle `2.0.148` | `--experimental` | **11** mods (2 two-hop, 9 prepared; [v0.5.1 Strict](docs/strict-0.5.1.json): `33` exact-JAR lanes) |
| **`1.7.10 -> 1.8.9`** | Experimental | Forge `1.7.10` | Forge `11.15.1.2318-1.8.9`, Java `8`, Gradle `2.14`, ForgeGradle `2.1-SNAPSHOT` | `--experimental --sdk-lock ./sdk.json` | **7** mods ([v0.5.5 Strict](docs/strict-0.5.5.json): `7 / 7`, `46` blocks, `114` items, `2` creatures) |

The experimental [Forge 1.7.10 to Forge 1.8.9 route](docs/legacy-world-validation.md) requires a lock file pointing to verified source and target Forge development SDKs. Run ModPorter on JDK 17+ and build the migrated Gradle project on JDK 8. Some benchmark cases use reconstructed inputs or rebuilt dependencies.

*For multi-hop upgrades such as `1.20.1 -> 26.1.2`, run the single-edge routes sequentially (`1.20.1 -> 1.21.1`, then `1.21.1 -> 26.1.2`), verified end-to-end on Construction Wand, InstantWorldMirror.*
<!-- modporter:auto:routes:end -->

## Quick Start

<!-- modporter:auto:quickstart:start -->
### 1. Download & Verify `v0.5.5`

*(Running the ModPorter CLI requires Java 17+.)*

```sh
curl -fsSLO https://github.com/CrabMods/modporter/releases/download/v0.5.5/modporter-0.5.5-all.jar
curl -fsSLO https://github.com/CrabMods/modporter/releases/download/v0.5.5/SHA256SUMS
sha256sum -c SHA256SUMS
```

### 2. Migrate `Forge 1.20.1 -> NeoForge 1.21.1` (Java 21)

On this route the packaged CLI uses a checksum-pinned Gradle bootstrap and an
embedded dependency resolver. It resolves the Minecraft and loader SDKs from
the upstream Gradle repositories. A ModPorter checkout and pre-existing Gradle
cache are optional. Network access is needed for dependencies that are missing
locally. Set `MODPORTER_JAVA_21_HOME` if the Java 21 installation is not the Java
used to launch the CLI. Keep any additional Java toolchains required by the
input project's build available to Gradle. `--pipeline forge2neo` remains a deprecated CLI alias for `forge@1.20.1 -> neoforge@1.21.1`.

```sh
java -jar modporter-0.5.5-all.jar inspect --src ./my-forge-mod
java -jar modporter-0.5.5-all.jar plan --src ./my-forge-mod --from forge@1.20.1 --to neoforge@1.21.1
java -jar modporter-0.5.5-all.jar port \
  --src ./my-forge-mod \
  --out ./my-neoforge-1.21.1 \
  --from forge@1.20.1 \
  --to neoforge@1.21.1 \
  --add-tool-credit
```

### 3. Migrate `NeoForge 1.21.1 -> NeoForge 26.1.2` (Java 25, Unobfuscated, Experimental)

```sh
export MODPORTER_JAVA_21_HOME=/path/to/jdk-21
java -jar modporter-0.5.5-all.jar port \
  --src ./my-neoforge-1.21.1 \
  --out ./my-neoforge-26.1.2 \
  --from neoforge@1.21.1 \
  --to neoforge@26.1.2 \
  --experimental \
  --add-tool-credit
```

ModPorter resolves and hashes the original `1.21.1` Gradle classpath with
JDK 21 before rewriting the build to Java 25 and Gradle 9.2.1.
`--add-tool-credit` appends a concise ModPorter credit while preserving original
authors and existing licenses.

### 4. Migrate `Forge 1.7.10 -> Forge 1.8.9` (Java 8, Experimental)

Prepare the source and target Forge development SDKs and generate `sdk.json`
first (see the [Forge 1.7.10 -> 1.8.9 SDK guide](docs/legacy-world-validation.md)).
Run ModPorter on Java 17+ and build the converted project on Java 8.

```sh
java -jar modporter-0.5.5-all.jar port \
  --src ./my-forge-1.7.10 \
  --out ./my-forge-1.8.9 \
  --from forge@1.7.10 \
  --to forge@1.8.9 \
  --experimental \
  --offline \
  --sdk-lock ./sdk.json \
  --rule-report ./rules.json
```

### 5. AI Agent Skill & GitHub Actions

- **AI Agent Skill** ([skills/modporter/SKILL.md](skills/modporter/SKILL.md)) for
  Antigravity, Codex, Claude Code, and Cursor:

```sh
npx skills add CrabMods/modporter
```

- **GitHub Actions** ([examples/github-workflows/modporter-port.yml](examples/github-workflows/modporter-port.yml)):
  Copy into `.github/workflows/` to run zero-local-install cloud migrations and
  download the converted project artifact.
<!-- modporter:auto:quickstart:end -->

## Tested Mods & Strict Benchmarks

<!-- modporter:auto:benchmarks:start -->
Synced from [docs/tested-mods.json](docs/tested-mods.json) (**18** verified mods across **3** registered routes; catalog milestone `v0.5.5`; updated `2026-12-13`). Browse the interactive matrix, per-mod details, licenses, and hashes on [crabmods.com/tools/modporter](https://crabmods.com/tools/modporter#matrix).

### Route Summary

| Route | Verified Mods | Strict Gate Highlights | Receipt |
| --- | --- | --- | --- |
| **`1.20.1 -> 1.21.1`** | **11** (11 upstream) | `11 / 11` passed · `274` GameTests · `0` errors across `38,900` transforms | [docs/strict-0.5.1.json](docs/strict-0.5.1.json) |
| **`1.21.1 -> 26.1.2`** | **11** (2 two-hop, 9 prepared) | `11 / 11` passed · `33` exact-JAR lanes · `0` unexplained log findings | [docs/strict-0.5.1.json](docs/strict-0.5.1.json) |
| **`1.7.10 -> 1.8.9`** | **7** (5 upstream, 1 reconstructed, 1 rebuilt dep) | `7 / 7` Strict cases · `46` blocks · `114` items × 6 inputs · `2` creatures (Windows client + Windows/Linux servers) | [docs/strict-0.5.5.json](docs/strict-0.5.5.json) |

### Top 10 Tested Mods (by CurseForge Downloads)

| Mod | Downloads | Verified Coverage | Min ModPorter |
| --- | --- | --- | --- |
| **[Create](https://github.com/Creators-of-Create/Create)** | [223.6M](https://www.curseforge.com/minecraft/mc-mods/create) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* | `>= v0.5.1` |
| **[Twilight Forest](https://github.com/TeamTwilight/twilightforest/tree/1bc3a4c2)** | [215.2M](https://www.curseforge.com/minecraft/mc-mods/the-twilight-forest) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* | `>= v0.5.1` |
| **[Construction Wand](https://github.com/Theta-Dev/ConstructionWand/tree/bc64f11a7d799e921995821878a031bcfde4e22a)** | [92.3M](https://www.curseforge.com/minecraft/mc-mods/construction-wand) | `1.20.1 -> 1.21.1` · `1.20.1 -> 1.21.1 -> 26.1.2` *(two-hop)* | `>= v0.5.1` |
| **[The Aether](https://github.com/The-Aether-Team/The-Aether/tree/2f0be3a5)** | [83.2M](https://www.curseforge.com/minecraft/mc-mods/aether) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* | `>= v0.5.1` |
| **[WorldEdit (Forge)](https://github.com/EngineHub/WorldEdit/tree/b04ab0e267285e51bcc064a25cf429f10f9b4aba)** | [67.7M](https://www.curseforge.com/minecraft/mc-mods/worldedit) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* | `>= v0.5.1` |
| **[Steve's Workshop](https://github.com/Vswe/Production)** | [6.9M](https://www.curseforge.com/minecraft/mc-mods/steves-workshop) | `1.7.10 -> 1.8.9` *(reconstructed)* | `>= v0.5.5` |
| **[Hot Bath](https://github.com/CrabMods/hotBath/tree/7d284519)** | [2.9M](https://www.curseforge.com/minecraft/mc-mods/hotbath) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* | `>= v0.5.1` |
| **[RF Windmills](https://github.com/EmilyMansfield/rfwindmill/tree/b00fd2f4cd51a336df89aa720aa106e68fd48c41)** | [2.1M](https://www.curseforge.com/minecraft/mc-mods/rf-windmills) | `1.7.10 -> 1.8.9` | `>= v0.5.5` |
| **[Sakura Mod](https://github.com/0999312/Sakura_mod/tree/0201301e)** | [1.1M](https://www.curseforge.com/minecraft/mc-mods/sakura) | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* | `>= v0.5.1` |
| **[BuildCraft Additions](https://github.com/AEnterprise/Buildcraft-Additions/tree/63e9ab1ca223a3e14dba203ef661c08309f6410e)** | [948K](https://www.curseforge.com/minecraft/mc-mods/buildcraft-additions) | `1.7.10 -> 1.8.9` | `>= v0.5.5` |

*Showing top 10 of 18 tested mods ranked by CurseForge downloads (checked `2026-12-13`). See all 18 entries in [docs/tested-mods.json](docs/tested-mods.json) or on [crabmods.com/tools/modporter/mods](https://crabmods.com/tools/modporter/mods), and full gate criteria in [docs/BENCHMARKING.md](docs/BENCHMARKING.md) and [docs/legacy-world-validation.md](docs/legacy-world-validation.md).*
<!-- modporter:auto:benchmarks:end -->

What each strict run verifies:
- **Compile & Datagen**: Build-system, source, and resource migration plus datagen parity against baseline outputs (starting with [v0.5.3](docs/releases/0.5.3.md), NeoForge 26.1.2 also verifies packaged recipes, loot tables, biomes, and worldgen features directly before datagen).
- **Dedicated Server**: Clean server boot, world save, and shutdown gate (Windows and Linux dedicated servers for legacy Forge 1.8.9).
- **Native GameTests & World Checks**: Required GameTest suites on modern NeoForge routes, plus native client block placement, item interaction, entity tracking, and dimension visit checks.
- **Client & Saved-World Load**: Client boot, saved-world loading, creative-tab inventory browsing, and icon checks.
- **Zero Unexplained Log Findings**: Unexplained warnings or errors fail strict acceptance; exact hashes and gate details live in [docs/tested-mods.json](docs/tested-mods.json), [docs/BENCHMARKING.md](docs/BENCHMARKING.md), and [docs/legacy-world-validation.md](docs/legacy-world-validation.md).

Automated gates verify compilation, datagen parity, server/client world loading,
creative-tab presentation, and clean logs. Detailed gameplay behavior of
individual items, machines, and mod integrations remains an area for developer
review and focused playtesting before wider release. Report repeatable
migration defects to [ModPorter Issues](https://github.com/CrabMods/modporter/issues)
so reusable rules can be improved.

## Public Example Port Repositories

Public candidate repositories are published only when a mod's complete license
(both code and assets) permits open-source redistribution:

<!-- modporter:auto:public-ports:start -->
| Mod | License | Repository | Scope / Branches | Releases |
| --- | --- | --- | --- | --- |
| **Construction Wand** | MIT | [CrabMods/construction-wand-modporter-port](https://github.com/CrabMods/construction-wand-modporter-port) | 26.1.2 default · 1.21.1 branch | [Releases](https://github.com/CrabMods/construction-wand-modporter-port/releases) |
| **WorldEdit (Forge)** | GPL-3.0 | [CrabMods/worldedit-modporter-port](https://github.com/CrabMods/worldedit-modporter-port) | Forge benchmark only · 26.1.2 / 1.21.1 | [Releases](https://github.com/CrabMods/worldedit-modporter-port/releases) |
| **Sakura Mod** | MIT | [CrabMods/sakura-modporter-port](https://github.com/CrabMods/sakura-modporter-port) | 26.1.2 · 1.21.1 · MMLib excluded | [Releases](https://github.com/CrabMods/sakura-modporter-port/releases) |
<!-- modporter:auto:public-ports:end -->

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
# Build, run tests, and package fat JAR (requires JDK 21, Python, PowerShell 7)
./mod-build.ps1 build shadowJar --no-daemon `
  '-Dorg.gradle.jvmargs=-Xmx4g' `
  '-Pkotlin.compiler.execution.strategy=in-process'

# Run root and 26.1.2 backend rule tests
./mod-build.ps1 gradle :test :backend-neoforge-2612:test --no-daemon
```

## License

ModPorter is licensed under [Apache-2.0](LICENSE). Third-party dependencies
and regression fixtures retain their own licenses; see [NOTICE](NOTICE) and
[third-party attribution](third_party/README.md). Original mod copyrights and
licenses remain with their respective owners.
