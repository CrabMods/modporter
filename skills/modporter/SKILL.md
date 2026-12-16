---
name: modporter
description: Migrate Minecraft Java Edition mods across Forge 1.20.1 -> NeoForge 1.21.1, NeoForge 1.21.1 -> NeoForge 26.1.2 (experimental), Forge 1.7.10 -> Forge 1.8.9 (experimental), Forge 1.8.9 -> Forge 1.12.2 (experimental), Forge 1.16.5 -> Forge 1.18.2 (experimental) using ModPorter's deterministic CLI. Use when a user asks to inspect, plan, port, or automate a mod migration between these routes.
---

# ModPorter CLI Migration Skill

Use `modporter` to run deterministic, rule-based migrations of Minecraft mod source trees—never rewrite bulk loader migrations ad hoc when ModPorter handles the route cleanly.

## Supported Routes

<!-- modporter:auto:skill-routes:start -->
| From | To | Status | Target Stack | CLI Flags |
| --- | --- | --- | --- | --- |
| `forge@1.20.1` | `neoforge@1.21.1` | Available | NeoForge `21.1.230`, Java `21`, Gradle `8.14.4`, ModDevGradle `2.0.140` | *(default)* |
| `neoforge@1.21.1` | `neoforge@26.1.2` | Experimental | NeoForge `26.1.2.126`, Java `25`, unobfuscated, Gradle `9.2.1`, ModDevGradle `2.0.148` | `--experimental` |
| `forge@1.7.10` | `forge@1.8.9` | Experimental | Forge `11.15.1.2318-1.8.9`, Java `8`, Gradle `2.14`, ForgeGradle `2.1-SNAPSHOT` | `--experimental --sdk-lock ./sdk.json` |
| `forge@1.8.9` | `forge@1.12.2` | Experimental | Forge `14.23.5.2860`, Java `8`, Gradle `4.9`, ForgeGradle `3.0.197` | `--experimental --sdk-lock ./sdk.json` |
| `forge@1.16.5` | `forge@1.18.2` | Experimental | Forge `40.3.0`, Java `17`, Gradle `8.8`, ForgeGradle `[6.0,6.2)` | `--experimental --sdk-lock ./sdk.json` |

For `forge@1.20.1` -> `neoforge@26.1.2`, run the two single-edge hops sequentially and inspect/build the `1.21.1` intermediate output before hopping to `26.1.2`.
<!-- modporter:auto:skill-routes:end -->

<!-- modporter:auto:skill-workflow:start -->
## 1. Acquire and Verify the Release JAR

Download `modporter-0.5.8-all.jar` and `SHA256SUMS` from https://github.com/CrabMods/modporter/releases/tag/v0.5.8 and verify the checksum before executing:

```sh
curl -fsSLO https://github.com/CrabMods/modporter/releases/download/v0.5.8/modporter-0.5.8-all.jar
curl -fsSLO https://github.com/CrabMods/modporter/releases/download/v0.5.8/SHA256SUMS
sha256sum -c SHA256SUMS
```

Or build from a local checkout (JDK 17 & 21, Python): `./mod-build.ps1 gradle shadowJar`.

## 2. Prepare JDK Toolchains

- **Running ModPorter CLI**: Java 17+.
- **`forge@1.20.1` -> `neoforge@1.21.1`**: Java 21 (`MODPORTER_JAVA_21_HOME` if not active `JAVA_HOME`) to resolve SDKs and build the generated project.
- **`neoforge@1.21.1` -> `neoforge@26.1.2`**: Set `MODPORTER_JAVA_21_HOME` and `MODPORTER_JAVA_25_HOME` (source Java 21 classpath resolution and target Java 25 / Gradle 9.2.1 compile gate).
- **`forge@1.7.10` -> `forge@1.8.9`**: Java 8 to compile/test the generated legacy Gradle project; prepare verified source and target Forge development SDKs in `sdk.json` (see `docs/legacy-world-validation.md`).
- **`forge@1.8.9` -> `forge@1.12.2`**: Java 8 to compile/test the generated legacy Gradle project; prepare verified source and target Forge development SDKs in `sdk.json` (see `docs/forge1122-world-validation.md`).
- **`forge@1.16.5` -> `forge@1.18.2`**: Java 17 to compile/test the generated legacy Gradle project; prepare verified source and target Forge development SDKs in `sdk.json` (see `docs/forge1182-world-validation.md`).

## 3. Standard Migration Workflow

1. **Inspect source facts and available routes** (read-only):

```sh
java -jar modporter-0.5.8-all.jar inspect --src ./input-mod
java -jar modporter-0.5.8-all.jar routes
```

2. **Preview migration plan** (no writes):

```sh
java -jar modporter-0.5.8-all.jar plan --src ./input-mod --from forge@1.20.1 --to neoforge@1.21.1
java -jar modporter-0.5.8-all.jar plan --src ./input-mod --from neoforge@1.21.1 --to neoforge@26.1.2
java -jar modporter-0.5.8-all.jar plan --src ./input-mod --from forge@1.7.10 --to forge@1.8.9
java -jar modporter-0.5.8-all.jar plan --src ./input-mod --from forge@1.8.9 --to forge@1.12.2
java -jar modporter-0.5.8-all.jar plan --src ./input-mod --from forge@1.16.5 --to forge@1.18.2
```

3. **Run migration into a fresh output directory** (never overwrite the original source tree):

```sh
# Route: Forge 1.20.1 -> NeoForge 1.21.1
java -jar modporter-0.5.8-all.jar port \
  --src ./input-mod \
  --out ./out-neoforge-1.21.1 \
  --from forge@1.20.1 \
  --to neoforge@1.21.1

# Route: NeoForge 1.21.1 -> NeoForge 26.1.2 (Experimental)
java -jar modporter-0.5.8-all.jar port \
  --src ./input-mod \
  --out ./out-neoforge-26.1.2 \
  --from neoforge@1.21.1 \
  --to neoforge@26.1.2 \
  --experimental

# Route: Forge 1.7.10 -> Forge 1.8.9 (Experimental)
java -jar modporter-0.5.8-all.jar port \
  --src ./input-mod \
  --out ./out-forge-1.8.9 \
  --from forge@1.7.10 \
  --to forge@1.8.9 \
  --experimental \
  --offline \
  --sdk-lock ./sdk.json \
  --rule-report ./rules.json

# Route: Forge 1.8.9 -> Forge 1.12.2 (Experimental)
java -jar modporter-0.5.8-all.jar port \
  --src ./input-mod \
  --out ./out-forge-1.12.2 \
  --from forge@1.8.9 \
  --to forge@1.12.2 \
  --experimental \
  --offline \
  --sdk-lock ./sdk.json \
  --rule-report ./rules.json

# Route: Forge 1.16.5 -> Forge 1.18.2 (Experimental)
java -jar modporter-0.5.8-all.jar port \
  --src ./input-mod \
  --out ./out-forge-1.18.2 \
  --from forge@1.16.5 \
  --to forge@1.18.2 \
  --experimental \
  --offline \
  --sdk-lock ./sdk.json \
  --rule-report ./rules.json
```

Use `--port-catalog <catalog.json>` when migrating mods that depend on another generated port whose official upstream artifact is not yet published.
<!-- modporter:auto:skill-workflow:end -->

## 4. Inspect Output & Report Generalizable Issues Upstream

- Check the CLI summary (or pass `--report <file.md>` / `--rule-report <file.json>`) for confidence levels, dependency closures, or refused patterns.
- Compile and test the generated project using its target JDK (`./gradlew build` / GameTests / client smoke).
- If you hit a repeatable loader or API pattern that failed to migrate cleanly, file an issue with the upstream commit, route, ModPorter version, report excerpt, and compile error at https://github.com/CrabMods/modporter/issues so it can be fixed as a reusable rule.
- Never redistribute generated third-party mod code or assets unless the original mod's complete license (both code and assets) permits redistribution.
