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
**[0.5.1 Benchmark JSON](docs/strict-0.5.1.json)** ·
**[Architecture](docs/ARCHITECTURE.md)** ·
**[Report Rule Issue](https://github.com/CrabMods/modporter/issues)**
<!-- modporter:auto:header-links:end -->

## Supported Migration Routes

<!-- modporter:auto:routes:start -->
| Route | Source | Target Stack | CLI Flag | `v0.5.1` Strict Result |
| --- | --- | --- | --- | --- |
| **`1.20.1 -> 1.21.1`** | Forge `1.20.1` | NeoForge `21.1.230`, Java `21`, Gradle `8.14.4`, ModDevGradle `2.0.140` | *(default)* | **11 / 11** passed (`274` GameTests) |
| **`1.21.1 -> 26.1.2`** | NeoForge `1.21.1` | NeoForge `26.1.2.126`, Java `25`, unobfuscated Minecraft, Gradle `9.2.1`, ModDevGradle `2.0.148` | `--experimental` | **11 / 11** passed (`33 / 33` exact-JAR lanes) |

The experimental [Forge 1.7.10 to Forge 1.8.9 backend](docs/legacy-world-validation.md)
uses a separate pair of verified Forge development SDKs. Run ModPorter on JDK 17
or newer and the migrated Gradle project on JDK 8. The historical counts above
apply to the two routes in the table.

The [v0.5.5 Forge 1.8.9 results](docs/strict-0.5.5.json) cover **7 / 7 Strict cases**
on the Windows client and on Windows and Linux dedicated servers. The client
tests placed 46 blocks, exercised 114 other items with six inputs each and
checked two creature types. The route remains experimental. Some cases use
reconstructed inputs or rebuilt dependencies.

*For `Forge 1.20.1 -> NeoForge 26.1.2`, run the two routes sequentially
(`1.20.1 -> 1.21.1`, then `1.21.1 -> 26.1.2`), validated end-to-end on
ConstructionWand.*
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
input project's build available to Gradle.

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

### 3. Migrate `NeoForge 1.21.1 -> NeoForge 26.1.2` (Java 25, Unobfuscated)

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
authors and existing licenses. `--pipeline forge2neo` remains a deprecated CLI
alias for `forge@1.20.1 -> neoforge@1.21.1`.

### 4. AI Agent Skill & GitHub Actions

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
Starting with [v0.5.3](docs/releases/0.5.3.md), the NeoForge 26.1.2 gate
checks and runs the JAR built from the direct migration output before
datagen. The server receipt records the load result for each packaged
recipe, loot table, biome and configured or placed feature under its
NeoForge conditions.

| Mod | Pinned Source Input | `1.20.1 -> 1.21.1` | `1.21.1 -> 26.1.2` Exact-JAR Lanes | Highlighted Verification |
| --- | --- | --- | --- | --- |
| **ConstructionWand** | `Theta-Dev/ConstructionWand@bc64f11a` | Passed (`1/1` GameTest) | Server · GameTest · Client | End-to-end two-hop `1.20.1 -> 1.21.1 -> 26.1.2` |
| **InstantWorldMirror** | `CrabMods/InstantWorldMirror@eeeafdb6` | Passed (`51/51` GameTests) | Server · GameTest · Client | Two-hop run through a ModPorter-generated 1.21.1 project |
| **HotBath** | `CrabMods/hotBath@7d284519` | Passed (`1/1` GameTest) | Server · GameTest · Client | Custom fluids, particles & block entities |
| **ShowerCore** | `CrabMods/ShowerCore@2f17206e` | Passed (`155/155` GameTests) | Server · GameTest · Client | 155-case GameTest suite |
| **Sakura Mod** | `0999312/Sakura_mod@0201301e` | Passed (`1/1` GameTest) | Server · GameTest · Client | `263/263` datagen equivalence vs `1.21.1` |
| **Twilight Forest** | `TeamTwilight/twilightforest@1bc3a4c2` | Passed (`1/1` GameTest) | Server · GameTest · Client | `892/892` datagen equivalence vs `1.21.1` |
| **The Aether** | `The-Aether-Team/The-Aether@2f0be3a5` | Passed (`1/1` GameTest) | Server · GameTest · Client | `559/559` datagen equivalence vs `1.21.1` |
| **Beyond the Veil** | `valeriotor/Beyond-The-Veil@f86887c1` | Passed (`1/1` GameTest) | Server · GameTest · Client | `135/135` datagen equivalence vs `1.21.1` |
| **StarMeowCraft** | `rawchickenNEG/StarMeowCraft@77c9f63b` | Passed (`1/1` GameTest) | Server · GameTest · Client | `307/307` datagen equivalence vs `1.21.1` |
| **Create** | Create 1.20.1 snapshot (`d6a74820`) | Passed (`60/60` GameTests) | Server · GameTest · Client | `2,406/2,406` datagen items + `60/60` native `26.1.2` GameTests |
| **WorldEdit (Forge)** | `EngineHub/WorldEdit@b04ab0e2` | Passed (`1/1` GameTest) | Server · GameTest · Client | Multi-module Kotlin DSL + ShadowJar relocation |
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
| Mod | License | Default Branch (`26.1.2`) | Legacy Branch | Releases |
| --- | --- | --- | --- | --- |
| **ConstructionWand** | MIT | [CrabMods/construction-wand-modporter-port](https://github.com/CrabMods/construction-wand-modporter-port) | [`1.21.1`](https://github.com/CrabMods/construction-wand-modporter-port/tree/1.21.1) | [Releases](https://github.com/CrabMods/construction-wand-modporter-port/releases) |
| **Sakura Mod** | MIT | [CrabMods/sakura-modporter-port](https://github.com/CrabMods/sakura-modporter-port) | [`1.21.1`](https://github.com/CrabMods/sakura-modporter-port/tree/1.21.1) | [Releases](https://github.com/CrabMods/sakura-modporter-port/releases) |
| **WorldEdit (Forge)** | GPL-3.0 | [CrabMods/worldedit-modporter-port](https://github.com/CrabMods/worldedit-modporter-port) | [`1.21.1`](https://github.com/CrabMods/worldedit-modporter-port/tree/1.21.1) | [Releases](https://github.com/CrabMods/worldedit-modporter-port/releases) |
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
