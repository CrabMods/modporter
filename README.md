# ModPorter — Rule-Based Mod Porter & Migration Tool for Minecraft

ModPorter is a deterministic, rule-based source migration tool for Minecraft
Java Edition mod developers. No language model participates in migration
execution: static project inspection, classpath symbol resolution,
isolated versioned AST rules, Gradle toolchain rewrites, and resource/datagen
transports convert projects across explicit routes so developers can focus on
mod-specific behavior and testing.

<!-- modporter:auto:header-links:start -->
**[Download v0.5.5](https://github.com/CrabMods/modporter/releases/tag/v0.5.5)** ·
**[Interactive Showcase](https://crabmods.com/tools/modporter)** ·
**[Tested Mods (31)](docs/tested-mods.json)** ·
**[Architecture](docs/ARCHITECTURE.md)** ·
**[Report Issue](https://github.com/CrabMods/modporter/issues)**
<!-- modporter:auto:header-links:end -->

## Supported Migration Routes

<!-- modporter:auto:routes:start -->
| Route | Status | Target Stack | CLI Flags | Strict Result |
| --- | --- | --- | --- | --- |
| **Forge `1.20.1` -> NeoForge `1.21.1`** | Available | NeoForge `21.1.230`, Java `21`, Gradle `8.14.4`, ModDevGradle `2.0.140` | *(default)* | **11** mods ([v0.5.1](docs/strict-0.5.1.json): `11/11`, `274` GameTests) |
| **NeoForge `1.21.1` -> NeoForge `26.1.2`** | Experimental | NeoForge `26.1.2.126`, Java `25`, unobfuscated, Gradle `9.2.1`, ModDevGradle `2.0.148` | `--experimental` | **11** mods (2 two-hop, 9 prepared; [v0.5.1](docs/strict-0.5.1.json): `33` lanes) |
| **Forge `1.7.10` -> Forge `1.8.9`** | Experimental | Forge `11.15.1.2318-1.8.9`, Java `8`, Gradle `2.14`, ForgeGradle `2.1-SNAPSHOT` | `--experimental --sdk-lock ./sdk.json` | **7** mods ([v0.5.5](docs/strict-0.5.5.json): `7/7`, `46` blocks, `114` items, `2` creatures) |
| **Forge `1.8.9` -> Forge `1.12.2`** | Experimental | Forge `14.23.5.2860`, Java `8`, Gradle `4.9`, ForgeGradle `3.0.197` | `--experimental --sdk-lock ./sdk.json` | **13** mods ([v0.5.6](docs/strict-0.5.6.json): `13/13`, `230` blocks, `385` items, `75` creatures) |

*Multi-hop `1.20.1 -> 26.1.2` runs sequentially (`1.20.1 -> 1.21.1`, then `1.21.1 -> 26.1.2`); verified end-to-end on Construction Wand, InstantWorldMirror.*
<!-- modporter:auto:routes:end -->

## Quick Start

<!-- modporter:auto:quickstart:start -->
Requires **Java 17+** to run the CLI.

```sh
# 1. Download & verify v0.5.5
curl -fsSLO https://github.com/CrabMods/modporter/releases/download/v0.5.5/modporter-0.5.5-all.jar
curl -fsSLO https://github.com/CrabMods/modporter/releases/download/v0.5.5/SHA256SUMS
sha256sum -c SHA256SUMS

# 2. Inspect & plan (read-only)
java -jar modporter-0.5.5-all.jar inspect --src ./my-mod
java -jar modporter-0.5.5-all.jar plan --src ./my-mod --from forge@1.20.1 --to neoforge@1.21.1

# 3a. Forge 1.20.1 -> NeoForge 1.21.1 (Java 21; auto-resolves SDKs)
java -jar modporter-0.5.5-all.jar port --src ./my-mod --out ./out-1.21.1 \
  --from forge@1.20.1 --to neoforge@1.21.1

# 3b. NeoForge 1.21.1 -> NeoForge 26.1.2 (Experimental; JDK 21 source -> Java 25 / Gradle 9.2.1)
export MODPORTER_JAVA_21_HOME=/path/to/jdk-21
export MODPORTER_JAVA_25_HOME=/path/to/jdk-25
java -jar modporter-0.5.5-all.jar port --src ./my-mod --out ./out-26.1.2 \
  --from neoforge@1.21.1 --to neoforge@26.1.2 --experimental

# 3c. Forge 1.7.10 -> Forge 1.8.9 (Experimental; Java 8 target; requires sdk.json)
java -jar modporter-0.5.5-all.jar port --src ./my-mod --out ./out-1.8.9 \
  --from forge@1.7.10 --to forge@1.8.9 --experimental --offline --sdk-lock ./sdk.json

# 3d. Forge 1.8.9 -> Forge 1.12.2 (Experimental; Java 8 target; requires sdk.json)
java -jar modporter-0.5.5-all.jar port --src ./my-mod --out ./out-1.12.2 \
  --from forge@1.8.9 --to forge@1.12.2 --experimental --offline --sdk-lock ./sdk.json
```

- **Toolchains & SDKs**: Set `MODPORTER_JAVA_21_HOME` / `MODPORTER_JAVA_25_HOME` when those JDKs are not your active `JAVA_HOME`; `--out` must be outside `--src`. For `1.7.10 -> 1.8.9`, `1.8.9 -> 1.12.2`, prepare `sdk.json` first ([1.8.9 SDK guide](docs/legacy-world-validation.md), [1.12.2 SDK guide](docs/forge1122-world-validation.md)).
- **Skill & CI**: Install the agent skill (`npx skills add CrabMods/modporter`, [SKILL.md](skills/modporter/SKILL.md)) or copy [modporter-port.yml](examples/github-workflows/modporter-port.yml) into `.github/workflows/`.
<!-- modporter:auto:quickstart:end -->

## Tested Mods

<!-- modporter:auto:benchmarks:start -->
Synced from [docs/tested-mods.json](docs/tested-mods.json) (**31** mods verified across **4** routes; milestone `v0.5.6`; updated `2026-12-15`). Public port repositories are published only when a mod's code and assets permit redistribution; no third-party binaries are redistributed here.

| Mod | Verified Routes | Public Port |
| --- | --- | --- |
| **Create** | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* | Local benchmark only *(restricted assets)* |
| **Twilight Forest** | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* | Local benchmark only *(restricted assets)* |
| **Construction Wand** | `1.20.1 -> 1.21.1 -> 26.1.2` *(two-hop)* | [CrabMods/construction-wand-modporter-port](https://github.com/CrabMods/construction-wand-modporter-port) (`MIT`) |
| **The Aether** | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* | Local benchmark only *(restricted assets)* |
| **WorldEdit (Forge)** | `1.20.1 -> 1.21.1` · `1.21.1 -> 26.1.2` *(prepared)* | [CrabMods/worldedit-modporter-port](https://github.com/CrabMods/worldedit-modporter-port) (`GPL-3.0`) |
| **Thaumcraft** | `1.8.9 -> 1.12.2` *(reconstructed)* | Local benchmark only *(restricted assets)* |
| **MCMultiPart** | `1.8.9 -> 1.12.2` | Local benchmark only |
| **Mine & Blade: Battlegear 2** | `1.8.9 -> 1.12.2` | Local benchmark only *(restricted assets)* |
| **Automagy** | `1.8.9 -> 1.12.2` *(reconstructed)* | Local benchmark only *(restricted assets)* |
| **Steve's Workshop** | `1.7.10 -> 1.8.9` *(reconstructed)* | Local benchmark only |

Additional public port repositories: [Sakura Mod](https://github.com/CrabMods/sakura-modporter-port).

*Showing 10 representative entries of 31 tested mods (ordered by upstream popularity). Browse all 31 mods, upstream links, licenses, and receipts on [crabmods.com/tools/modporter](https://crabmods.com/tools/modporter#matrix) or in [docs/tested-mods.json](docs/tested-mods.json).*
<!-- modporter:auto:benchmarks:end -->

Automated strict gates verify compilation, datagen parity (and direct packaged
data on `26.1.2`), clean server/client boot, saved-world loading, GameTests or
native world checks, and zero unexplained log findings ([benchmark criteria](docs/BENCHMARKING.md),
[Forge 1.8.9 world checks](docs/legacy-world-validation.md)). Detailed gameplay
behavior remains an area for developer review and focused playtesting; report
repeatable rule gaps to [ModPorter Issues](https://github.com/CrabMods/modporter/issues).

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

# Run root (1.21.1 + 1.8.9) and 26.1.2 backend rule tests
./mod-build.ps1 gradle :test :backend-neoforge-2612:test --no-daemon
```

## License

ModPorter is licensed under [Apache-2.0](LICENSE). Third-party dependencies
and regression fixtures retain their own licenses; see [NOTICE](NOTICE) and
[third-party attribution](third_party/README.md). Original mod copyrights and
licenses remain with their respective owners.
