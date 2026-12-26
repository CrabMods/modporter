---
name: modporter
description: Migrate Minecraft Java Edition mods across Forge 1.7.10 -> Forge 1.8.9 (experimental), Forge 1.8.9 -> Forge 1.12.2 (experimental), Forge 1.12.2 -> Forge 1.16.5 (experimental), Forge 1.16.5 -> Forge 1.18.2 (experimental), Forge 1.18.2 -> Forge 1.19.2 (experimental), Forge 1.19.2 -> Forge 1.20.1 (experimental), Fabric 1.20.1 -> Fabric 1.21.1 (experimental), Forge 1.20.1 -> Forge 1.19.2 (experimental), Forge 1.20.1 -> NeoForge 1.21.1, Fabric 1.21.1 -> NeoForge 1.21.1 (experimental), Fabric 1.21.1 -> Fabric 26.1.2 (experimental), NeoForge 1.21.1 -> Forge 1.20.1 (experimental), NeoForge 1.21.1 -> NeoForge 26.1.2 (experimental), NeoForge 26.1.2 -> NeoForge 1.21.1 (experimental), NeoForge 26.2 -> NeoForge 26.1.2 (experimental) using ModPorter's deterministic CLI. Use when a user asks to inspect, plan, port, or automate a mod migration between these routes.
---

# ModPorter CLI Migration Skill

Use `modporter` to run deterministic, rule-based migrations of Minecraft mod source trees—never rewrite bulk loader migrations ad hoc when ModPorter handles the route cleanly.

## Supported Routes

<!-- modporter:auto:skill-routes:start -->
| From | To | Status | Target Stack | CLI Flags |
| --- | --- | --- | --- | --- |
| `forge@1.7.10` | `forge@1.8.9` | Experimental | Forge `11.15.1.2318-1.8.9`, Java `8`, Gradle `2.14`, ForgeGradle `2.1-SNAPSHOT` | `--experimental --offline --sdk-lock ./sdk.json` |
| `forge@1.8.9` | `forge@1.12.2` | Experimental | Forge `14.23.5.2860`, Java `8`, Gradle `4.9`, ForgeGradle `3.0.197` | `--experimental --offline --sdk-lock ./sdk.json` |
| `forge@1.12.2` | `forge@1.16.5` | Experimental | Forge `36.2.42`, Java `8`, Gradle `8.4`, ForgeGradle `[6.0,6.2)` | `--experimental --offline --sdk-lock ./sdk.json` |
| `forge@1.16.5` | `forge@1.18.2` | Experimental | Forge `40.3.0`, Java `17`, Gradle `8.8`, ForgeGradle `[6.0,6.2)` | `--experimental --offline --sdk-lock ./sdk.json` |
| `forge@1.18.2` | `forge@1.19.2` | Experimental | Forge `43.5.0`, Java `17`, Gradle `8.8`, ForgeGradle `[6.0,6.2)` | `--experimental --offline --sdk-lock ./sdk.json` |
| `forge@1.19.2` | `forge@1.20.1` | Experimental | Forge `47.4.0`, Java `17`, Gradle `8.8`, ForgeGradle `[6.0,6.2)` | `--experimental --offline --sdk-lock ./sdk.json` |
| `fabric@1.20.1` | `fabric@1.21.1` | Experimental | Fabric `0.18.4`, Java `21`, Gradle `9.7.0`, net.fabricmc.fabric-loom-remap `1.18.2` | `--experimental --offline --sdk-lock ./sdk.json` |
| `forge@1.20.1` | `forge@1.19.2` | Experimental | Forge `43.5.0`, Java `17`, Gradle `8.8`, ForgeGradle `[6.0,6.2)` | `--experimental --offline --sdk-lock ./sdk.json` |
| `forge@1.20.1` | `neoforge@1.21.1` | Available | NeoForge `21.1.230`, Java `21`, Gradle `8.14.4`, ModDevGradle `2.0.140` | *(default)* |
| `fabric@1.21.1` | `neoforge@1.21.1` | Experimental | NeoForge `21.1.230`, Java `21`, Gradle `8.14.4`, ModDevGradle `2.0.140` | `--experimental --offline --sdk-lock ./sdk.json` |
| `fabric@1.21.1` | `fabric@26.1.2` | Experimental | Fabric `0.19.5`, Java `25`, unobfuscated, Gradle `9.5.0`, net.fabricmc.fabric-loom `1.17.21` | `--experimental --offline --sdk-lock ./sdk.json` |
| `neoforge@1.21.1` | `forge@1.20.1` | Experimental | Forge `47.4.0`, Java `17`, Gradle `8.8`, ForgeGradle `[6.0,6.2)` | `--experimental` |
| `neoforge@1.21.1` | `neoforge@26.1.2` | Experimental | NeoForge `26.1.2.126`, Java `25`, unobfuscated, Gradle `9.2.1`, ModDevGradle `2.0.148` | `--experimental` |
| `neoforge@26.1.2` | `neoforge@1.21.1` | Experimental | NeoForge `21.1.230`, Java `21`, Gradle `8.14.4`, ModDevGradle `2.0.140` | `--experimental` |
| `neoforge@26.2` | `neoforge@26.1.2` | Experimental | NeoForge `26.1.2.126`, Java `25`, unobfuscated, Gradle `9.2.1`, ModDevGradle `2.0.148` | `--experimental` |

For `forge@1.20.1` -> `neoforge@26.1.2`, run the two single-edge hops sequentially and inspect/build the `1.21.1` intermediate output before hopping to `26.1.2`.
<!-- modporter:auto:skill-routes:end -->

<!-- modporter:auto:skill-workflow:start -->
## 1. Verify and extract the component ZIP

Use the [published ZIP](https://github.com/CrabMods/modporter/releases/download/v0.5.18/modporter-0.5.18-components.zip) with Java 17+. Verify its companion `.zip.sha256`. Stop on failure. Use a fresh extraction directory for each version.

```sh
curl -fsSLO https://github.com/CrabMods/modporter/releases/download/v0.5.18/modporter-0.5.18-components.zip &&
curl -fsSLO https://github.com/CrabMods/modporter/releases/download/v0.5.18/modporter-0.5.18-components.zip.sha256 &&
sha256sum -c modporter-0.5.18-components.zip.sha256 &&
test ! -e ./modporter-cli &&
unzip -q modporter-0.5.18-components.zip -d ./modporter-cli &&
./modporter-cli/modporter routes
```

On macOS, use `shasum -a 256 -c` for the checksum.

### Windows PowerShell

```powershell
$ErrorActionPreference = 'Stop'
$zip = 'modporter-0.5.18-components.zip'
$url = 'https://github.com/CrabMods/modporter/releases/download/v0.5.18/' + $zip
Invoke-WebRequest $url -OutFile $zip
Invoke-WebRequest "$url.sha256" -OutFile "$zip.sha256"
$expected = (Get-Content -Raw "$zip.sha256").Split(" ")[0]
if ((Get-FileHash $zip -Algorithm SHA256).Hash -ne $expected) { throw 'ZIP checksum mismatch' }
if (Test-Path .\modporter-cli) { throw 'Choose a fresh directory' }
Expand-Archive -LiteralPath $zip -DestinationPath .\modporter-cli
.\modporter-cli\modporter.cmd routes
```

Use `.\modporter-cli\modporter.cmd` in place of `./modporter-cli/modporter` in the examples below.

Keep the bundled components together. Use `routes` to check the installed pipelines before selecting `--from` and `--to`. Build a local ZIP with `./mod-build.ps1 gradle :componentZip`.

## 2. Prepare JDK Toolchains

- **Running ModPorter CLI**: Java 17+.
- **`forge@1.7.10` -> `forge@1.8.9`**: Java 8 to compile/test the generated legacy Gradle project; prepare verified source and target Forge development SDKs in `sdk.json` ([SDK guide](https://github.com/CrabMods/modporter/blob/main/docs/legacy-world-validation.md)).
- **`forge@1.8.9` -> `forge@1.12.2`**: Java 8 to compile/test the generated legacy Gradle project; prepare verified source and target Forge development SDKs in `sdk.json` ([SDK guide](https://github.com/CrabMods/modporter/blob/main/docs/forge1122-world-validation.md)).
- **`forge@1.12.2` -> `forge@1.16.5`**: Java 8 to compile/test the generated legacy Gradle project; prepare verified source and target Forge development SDKs in `sdk.json` ([SDK guide](https://github.com/CrabMods/modporter/blob/main/docs/forge1165-world-validation.md)).
- **`forge@1.16.5` -> `forge@1.18.2`**: Java 17 to compile/test the generated legacy Gradle project; prepare verified source and target Forge development SDKs in `sdk.json` ([SDK guide](https://github.com/CrabMods/modporter/blob/main/docs/forge1182-world-validation.md)).
- **`forge@1.18.2` -> `forge@1.19.2`**: Java 17 to compile/test the generated legacy Gradle project; prepare verified source and target Forge development SDKs in `sdk.json` ([SDK guide](https://github.com/CrabMods/modporter/blob/main/docs/forge1192-world-validation.md)).
- **`forge@1.19.2` -> `forge@1.20.1`**: Java 17 to compile/test the generated legacy Gradle project; prepare verified source and target Forge development SDKs in `sdk.json` ([SDK guide](https://github.com/CrabMods/modporter/blob/main/docs/forge1201-world-validation.md)).
- **`fabric@1.20.1` -> `fabric@1.21.1`**: Java 21 to compile/test the generated legacy Gradle project; prepare verified source and target Forge development SDKs in `sdk.json` ([SDK guide](https://github.com/CrabMods/modporter/blob/main/docs/fabric-world-validation.md)).
- **`forge@1.20.1` -> `forge@1.19.2`**: Java 17 to compile/test the generated legacy Gradle project; prepare verified source and target Forge development SDKs in `sdk.json` ([SDK guide](https://github.com/CrabMods/modporter/blob/main/docs/forge1192-world-validation.md)).
- **`forge@1.20.1` -> `neoforge@1.21.1`**: Java 21 (`MODPORTER_JAVA_21_HOME` if not active `JAVA_HOME`) to resolve SDKs and build the generated project.
- **`fabric@1.21.1` -> `neoforge@1.21.1`**: Java 21 to compile/test the generated legacy Gradle project; prepare verified source and target Forge development SDKs in `sdk.json` ([SDK guide](https://github.com/CrabMods/modporter/blob/main/README.md#quick-start)).
- **`fabric@1.21.1` -> `fabric@26.1.2`**: Java 25 to compile/test the generated legacy Gradle project; prepare verified source and target Forge development SDKs in `sdk.json` ([SDK guide](https://github.com/CrabMods/modporter/blob/main/docs/fabric-world-validation.md)).
- **`neoforge@1.21.1` -> `forge@1.20.1`**: Set `MODPORTER_JAVA_21_HOME` (source Java 21 classpath resolution and target Java 17 / Gradle 8.8 compile gate).
- **`neoforge@1.21.1` -> `neoforge@26.1.2`**: Set `MODPORTER_JAVA_21_HOME` and `MODPORTER_JAVA_25_HOME` (source Java 21 classpath resolution and target Java 25 / Gradle 9.2.1 compile gate).
- **`neoforge@26.1.2` -> `neoforge@1.21.1`**: Set `MODPORTER_JAVA_25_HOME` (source Java 25 classpath resolution and target Java 21 / Gradle 8.14.4 compile gate).
- **`neoforge@26.2` -> `neoforge@26.1.2`**: Set `MODPORTER_JAVA_25_HOME` (source Java 25 classpath resolution and target Java 25 / Gradle 9.2.1 compile gate).

## 3. Standard Migration Workflow

1. **Inspect source facts and available routes** (read-only):

```sh
./modporter-cli/modporter inspect --src ./input-mod
./modporter-cli/modporter routes
```

2. **Preview migration plan** (no writes):

```sh
./modporter-cli/modporter plan --src ./input-mod --from forge@1.7.10 --to forge@1.8.9
./modporter-cli/modporter plan --src ./input-mod --from forge@1.8.9 --to forge@1.12.2
./modporter-cli/modporter plan --src ./input-mod --from forge@1.12.2 --to forge@1.16.5
./modporter-cli/modporter plan --src ./input-mod --from forge@1.16.5 --to forge@1.18.2
./modporter-cli/modporter plan --src ./input-mod --from forge@1.18.2 --to forge@1.19.2
./modporter-cli/modporter plan --src ./input-mod --from forge@1.19.2 --to forge@1.20.1
./modporter-cli/modporter plan --src ./input-mod --from fabric@1.20.1 --to fabric@1.21.1
./modporter-cli/modporter plan --src ./input-mod --from forge@1.20.1 --to forge@1.19.2
./modporter-cli/modporter plan --src ./input-mod --from forge@1.20.1 --to neoforge@1.21.1
./modporter-cli/modporter plan --src ./input-mod --from fabric@1.21.1 --to neoforge@1.21.1
./modporter-cli/modporter plan --src ./input-mod --from fabric@1.21.1 --to fabric@26.1.2
./modporter-cli/modporter plan --src ./input-mod --from neoforge@1.21.1 --to forge@1.20.1
./modporter-cli/modporter plan --src ./input-mod --from neoforge@1.21.1 --to neoforge@26.1.2
./modporter-cli/modporter plan --src ./input-mod --from neoforge@26.1.2 --to neoforge@1.21.1
./modporter-cli/modporter plan --src ./input-mod --from neoforge@26.2 --to neoforge@26.1.2
```

3. **Run migration into a fresh output directory** (never overwrite the original source tree):

```sh
# Route: Forge 1.7.10 -> Forge 1.8.9 (Experimental)
./modporter-cli/modporter port \
  --src ./input-mod \
  --out ./out-forge-1.8.9 \
  --from forge@1.7.10 \
  --to forge@1.8.9 \
  --experimental \
  --offline \
  --sdk-lock ./sdk.json \
  --rule-report ./rules.json

# Route: Forge 1.8.9 -> Forge 1.12.2 (Experimental)
./modporter-cli/modporter port \
  --src ./input-mod \
  --out ./out-forge-1.12.2 \
  --from forge@1.8.9 \
  --to forge@1.12.2 \
  --experimental \
  --offline \
  --sdk-lock ./sdk.json \
  --rule-report ./rules.json

# Route: Forge 1.12.2 -> Forge 1.16.5 (Experimental)
./modporter-cli/modporter port \
  --src ./input-mod \
  --out ./out-forge-1.16.5 \
  --from forge@1.12.2 \
  --to forge@1.16.5 \
  --experimental \
  --offline \
  --sdk-lock ./sdk.json \
  --rule-report ./rules.json

# Route: Forge 1.16.5 -> Forge 1.18.2 (Experimental)
./modporter-cli/modporter port \
  --src ./input-mod \
  --out ./out-forge-1.18.2 \
  --from forge@1.16.5 \
  --to forge@1.18.2 \
  --experimental \
  --offline \
  --sdk-lock ./sdk.json \
  --rule-report ./rules.json

# Route: Forge 1.18.2 -> Forge 1.19.2 (Experimental)
./modporter-cli/modporter port \
  --src ./input-mod \
  --out ./out-forge-1.19.2 \
  --from forge@1.18.2 \
  --to forge@1.19.2 \
  --experimental \
  --offline \
  --sdk-lock ./sdk.json \
  --rule-report ./rules.json

# Route: Forge 1.19.2 -> Forge 1.20.1 (Experimental)
./modporter-cli/modporter port \
  --src ./input-mod \
  --out ./out-forge-1.20.1 \
  --from forge@1.19.2 \
  --to forge@1.20.1 \
  --experimental \
  --offline \
  --sdk-lock ./sdk.json \
  --rule-report ./rules.json

# Route: Fabric 1.20.1 -> Fabric 1.21.1 (Experimental)
./modporter-cli/modporter port \
  --src ./input-mod \
  --out ./out-fabric-1.21.1 \
  --from fabric@1.20.1 \
  --to fabric@1.21.1 \
  --experimental \
  --offline \
  --sdk-lock ./sdk.json \
  --rule-report ./rules.json

# Route: Forge 1.20.1 -> Forge 1.19.2 (Experimental)
./modporter-cli/modporter port \
  --src ./input-mod \
  --out ./out-forge-1.19.2 \
  --from forge@1.20.1 \
  --to forge@1.19.2 \
  --experimental \
  --offline \
  --sdk-lock ./sdk.json \
  --rule-report ./rules.json

# Route: Forge 1.20.1 -> NeoForge 1.21.1
./modporter-cli/modporter port \
  --src ./input-mod \
  --out ./out-neoforge-1.21.1 \
  --from forge@1.20.1 \
  --to neoforge@1.21.1

# Route: Fabric 1.21.1 -> NeoForge 1.21.1 (Experimental)
./modporter-cli/modporter port \
  --src ./input-mod \
  --out ./out-neoforge-1.21.1 \
  --from fabric@1.21.1 \
  --to neoforge@1.21.1 \
  --experimental \
  --offline \
  --sdk-lock ./sdk.json \
  --rule-report ./rules.json

# Route: Fabric 1.21.1 -> Fabric 26.1.2 (Experimental)
./modporter-cli/modporter port \
  --src ./input-mod \
  --out ./out-fabric-26.1.2 \
  --from fabric@1.21.1 \
  --to fabric@26.1.2 \
  --experimental \
  --offline \
  --sdk-lock ./sdk.json \
  --rule-report ./rules.json

# Route: NeoForge 1.21.1 -> Forge 1.20.1 (Experimental)
./modporter-cli/modporter port \
  --src ./input-mod \
  --out ./out-forge-1.20.1 \
  --from neoforge@1.21.1 \
  --to forge@1.20.1 \
  --experimental

# Route: NeoForge 1.21.1 -> NeoForge 26.1.2 (Experimental)
./modporter-cli/modporter port \
  --src ./input-mod \
  --out ./out-neoforge-26.1.2 \
  --from neoforge@1.21.1 \
  --to neoforge@26.1.2 \
  --experimental

# Route: NeoForge 26.1.2 -> NeoForge 1.21.1 (Experimental)
./modporter-cli/modporter port \
  --src ./input-mod \
  --out ./out-neoforge-1.21.1 \
  --from neoforge@26.1.2 \
  --to neoforge@1.21.1 \
  --experimental

# Route: NeoForge 26.2 -> NeoForge 26.1.2 (Experimental)
./modporter-cli/modporter port \
  --src ./input-mod \
  --out ./out-neoforge-26.1.2 \
  --from neoforge@26.2 \
  --to neoforge@26.1.2 \
  --experimental
```

Use `--port-catalog <catalog.json>` when migrating mods that depend on another generated port whose official upstream artifact is not yet published.
<!-- modporter:auto:skill-workflow:end -->

## 4. Inspect Output & Report Generalizable Issues Upstream

- Check the CLI summary (or pass `--report <file.md>` / `--rule-report <file.json>`) for confidence levels, dependency closures, or refused patterns.
- Compile and test the generated project using its target JDK (`./gradlew build` / GameTests / client smoke).
- If you hit a repeatable loader or API pattern that failed to migrate cleanly, file an issue with the upstream commit, route, ModPorter version, report excerpt, and compile error at https://github.com/CrabMods/modporter/issues so it can be fixed as a reusable rule.
- Never redistribute generated third-party mod code or assets unless the original mod's complete license (both code and assets) permits redistribution.
