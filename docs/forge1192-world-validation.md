# Forge 1.18.2 to 1.19.2 migration and validation

The experimental route migrates Java sources, Kotlin DSL (`build.gradle.kts`) and Groovy ForgeGradle projects, resources, Mixin configurations, AccessTransformers, and supported third-party mod integrations from Forge 1.18.2 to Forge 1.19.2. Work on a copy and keep the output outside the source tree. The generated project targets Forge `43.5.0`, Java `17`, Gradle `8.8`, official Mojang mappings, data pack format `10`, and resource pack format `9`.

## Prepare the SDK lock

Supply named development JARs for Forge `1.18.2-40.3.0` and Forge `1.19.2-43.5.0` (both with official Mojang mappings) together with their ordered classpaths inside the directory containing `sdk.json`. Keep SDK binaries, upstream archives, and local caches outside the repository.

### Pinned upstream inputs

Automatic preparation resolves both development classpaths using ForgeGradle and checks every fetched artifact against the SHA-256 checksums below:

| Artifact | Source | SHA-256 |
| --- | --- | --- |
| Gradle `8.8` binary | `https://services.gradle.org/distributions/gradle-8.8-bin.zip` | `a4b4158601f8636cdeeab09bd76afb640030bb5b144aafe261a5e8af027dc612` |
| ForgeGradle `6.0.54` | `https://maven.minecraftforge.net/net/minecraftforge/gradle/ForgeGradle/6.0.54/ForgeGradle-6.0.54.jar` | `1d54a97a225ed5180300e8070a1c818597d98ec45a11fedecb425254b7982da2` |
| Forge `1.18.2-40.3.0` userdev | `https://maven.minecraftforge.net/net/minecraftforge/forge/1.18.2-40.3.0/forge-1.18.2-40.3.0-userdev.jar` | `6bb791a22476810fd4d7e63dafa4ec0c41a916a62f35b727498bee68c33c3aec` |
| Minecraft `1.18.2` client | `https://piston-data.mojang.com/v1/objects/2e9a3e3107cca00d6bc9c97bf7d149cae163ef21/client.jar` | `1d09e3639644b6b2254499469d0765cc005a286d19f3fa595b0ed8fb07971ec7` |
| Forge `1.19.2-43.5.0` userdev | `https://maven.minecraftforge.net/net/minecraftforge/forge/1.19.2-43.5.0/forge-1.19.2-43.5.0-userdev.jar` | `89b19584bab2300a7097bfada757802433ae963b8cbe5b9fa4776ba7cf648c40` |
| Minecraft `1.19.2` client | `https://piston-data.mojang.com/v1/objects/055b30d860ead928cba3849ba920c88b6950b654/client.jar` | `e1ac65de9b471b6916cc457fdcff00c1bafac17027aa79100c4df893b3d956db` |

### Automatic cold-start preparation

With JDK 17 configured via `MODPORTER_JAVA_17_HOME`, `MODPORTER_GATE_JAVA_17_HOME`, `JAVA_HOME_17_X64`, or `--java-17`, bootstrap both SDKs into an isolated Gradle cache and verify the generated lock:

~~~sh
python -B scripts/prepare_forge1192_sdk.py --bootstrap \
  --work ./sdk-work --gradle-home ./gradle-home-1192 \
  --output ./sdk/sdk.json
~~~

The first run requires network access to fetch the pinned upstream artifacts. No developer machine path or pre-installed SDK is required.

### Explicit lock pinning and verification

To pin already-staged named SDK JARs and ordered classpath libraries inside `./sdk`:

~~~sh
python -B scripts/prepare_forge1192_sdk.py \
  --source ./sdk/from/forge-1.18.2-40.3.0_mapped_official_1.18.2.jar \
  --target ./sdk/to/forge-1.19.2-43.5.0_mapped_official_1.19.2.jar \
  --source-classpath ./sdk/from/library.jar \
  --target-classpath ./sdk/to/library.jar \
  --output ./sdk/sdk.json
~~~

To strictly verify an existing lock file (schema, route, path containment, SHA-256 checksums, duplicate paths, and class markers):

~~~sh
python -B scripts/prepare_forge1192_sdk.py --verify ./sdk/sdk.json
~~~

### Migrate a project

~~~sh
./modporter port --experimental --offline \
  --from forge@1.18.2 --to forge@1.19.2 --sdk-lock ./sdk/sdk.json \
  --port-catalog ./catalog/port-catalog.json \
  --src ./original --out ./converted --report ./report.md
~~~

Omit `--port-catalog` for standalone mods without third-party dependencies. For mods that depend on unmigrated 1.18.2 libraries, migrate and build each prerequisite first and register its verified 1.19.2 artifact in the catalog with its SHA-256 and receipt.

## Component smoke check

With `MODPORTER_FORGE1192_SDK_LOCK` unset, the smoke runner automatically prepares both pinned SDKs into the active isolated `GRADLE_USER_HOME` (or `<work>/gradle-home`), writes `<work>/sdk/sdk.json`, converts the `smoke1182` fixture, checks rule scope and Gradle wrapper checksum pinning, and runs the native ForgeGradle `build`:

~~~sh
python -B backends/forge-1.18.2-to-forge-1.19.2/validation/smoke_runner.py \
  --route forge-1.18.2-to-forge-1.19.2 --jar "$MODPORTER_JAR" \
  --work ./smoke --result ./smoke/result.json
~~~

When `--sdk-lock` or `MODPORTER_FORGE1192_SDK_LOCK` is supplied, the runner strictly verifies that exact lock file and fails immediately if it is missing, corrupt, or invalid without falling back to automatic preparation. Pair an explicit lock with `--gradle-home` (or `MODPORTER_FORGE1192_GRADLE_HOME`) to run the native ForgeGradle build offline:

~~~sh
python -B backends/forge-1.18.2-to-forge-1.19.2/validation/smoke_runner.py \
  --route forge-1.18.2-to-forge-1.19.2 --jar "$MODPORTER_JAR" \
  --sdk-lock ./sdk/sdk.json --java-17 "$JAVA_17_HOME" \
  --gradle-home ./gradle-home-1192 --work ./smoke --result ./smoke/result.json
~~~

The pre-integration test package (`modporter-0.5.8-all.jar` SHA-256 `f7512207131dffbb73ea15f595ba06d149062ee52061bd029106076835dab714`, `modporter-0.5.8-components.zip` SHA-256 `e4f9ecb507ad1b55ee6f559605c12a290af093c0bd01447aeb77283bc56a8cb0`, commit `4dfeddf18ee184863a308690486eee8eb5ae4d09`) passes cold-start bootstrap with an empty isolated `GRADLE_USER_HOME` and unset `MODPORTER_FORGE1192_SDK_LOCK` (`passed: true`, `sdkMode: "bootstrapped"`, `0` skipped, `0` errors).

## Strict paired-world verification

The [0.5.11 release checks](strict-0.5.11-forge1192.json) cover 13 paired
worlds and one additional library. The
[Ubuntu CI package](https://github.com/CrabMods/modporter/actions/runs/51398924127)
reproduced the generated project trees and migration reports for all 14 inputs.
The checks reused the matching builds and 13 native runs after verifying the
production and development payloads, ordered dependencies, runtime, scenario
and all 78 original logs. The release record distinguishes the candidate
producer from each tested producer. The fresh and reused counts below describe
the earlier standalone validation.

The [strict-forge1192.json](strict-forge1192.json) suite records **14** Forge 1.18.2 mods converted and built with the standalone test backend (producer JAR SHA-256 `f7512207131dffbb73ea15f595ba06d149062ee52061bd029106076835dab714`, commit `4dfeddf18ee184863a308690486eee8eb5ae4d09`, components ZIP SHA-256 `e4f9ecb507ad1b55ee6f559605c12a290af093c0bd01447aeb77283bc56a8cb0`):

- **10 prescribed mods**: `advancement-book`, `illagers-plus`, `goblins-and-dungeons`, `ore-tweaker`, `super-circuit-maker-2`, `reputation`, `mystical-world`, `mana-gear`, `zen-summoning`, `lazier-ae2`
- **2 prerequisite ports**: `tklib` (paired world verified) and `noobutil` (`FMLModType: GAMELIBRARY`, converted and built cleanly, mapped payload `a065226355e836ffb3a8b294e9973f64fdc8c61afc506436894e3d9cbfba86d2` loaded natively inside `mystical-world`)
- **2 unseen holdout mods**: `guard-villagers` (`guardvillagers`) and `elevator-mod` (`elevatorid`)

Totals across the 13 paired-world runs (`7` fresh on `f751220713`: `advancement-book`, `goblins-and-dungeons`, `ore-tweaker`, `zen-summoning`, `elevator-mod`, `mana-gear`, `lazier-ae2`; `6` reused from `59f8212e43` with matching `generatedTreeSha256`, `runtime_payload`, and `runtimeKey`, re-audited under `verified-upstream-and-vanilla.v2`: `illagers-plus`, `tklib`, `super-circuit-maker-2`, `reputation`, `mystical-world`, `guard-villagers`):

- `274` placed/reopened/client-checked blocks (`29` block entities persisted across restart)
- `502` verified items (`3012` native client input actions, 6 per item)
- `36` verified entities
- `1` custom dimension (`ae2:spatial_storage` visited and verified in `lazier-ae2`)
- `0` GameTests present across all `14` upstream source trees (`@GameTest`, `RegisterGameTestsEvent`, `GameTestHelper`)

### Lossless root-cause fix (`AE2 12.8.6` + signature-aware `TransformRecipe` dispatch)

- In `appliedenergistics2-forge-12.9.12` (and `12.9.1`–`12.9.12`), `appeng.client.guidebook.Guide$Builder.<init>` passes `System.getProperty("guideDev.ae2guide.startupPage")` directly to `new ResourceLocation(null)` without a null check, emitting an `ERROR` on startup. Setting that property is not semantically equivalent because `Guide$Builder.build()` then forces `Minecraft.getInstance().setScreen(GuideScreen.openNew(...))` on startup.
- Selecting the official Forge 1.19.2 release `appliedenergistics2-forge-12.8.6` (SHA-256 `1bd50f38f41da1575e930af8385f7af72b523ff8b69c80ac559aa54e35e4ad82`) in the port catalog removes the defective guidebook startup path without modifying any third-party JAR.
- `Forge1182SemanticRewriters.kt` dispatches `TransformRecipe` constructors via `targetIndex.constructors("appeng.recipes.transform.TransformRecipe")`, supporting both the 4-arg `ItemStack` constructor (`12.9.x`) and the 5-arg `(ResourceLocation, NonNullList<Ingredient>, Item, int, TransformCircumstance)` constructor (`12.8.x`) with strict single evaluation and preserved left-to-right argument order.
- Result: **`0` `ERROR`s, `0` `ItemIndex`/`UniqueIndex` warnings** across the entire 13-mod suite and all control baselines. All `13` unaffected mods kept identical `generatedTreeSha256` on `f751220713`.

### Acceptance policy (`verified-upstream-and-vanilla.v2`)

Suite status is **`strict`** (`13/13` Strict pass, `0` blocked, `0` blocking diagnostics, `0` unverified diagnostics), aligned with `BENCHMARKING.md`'s `verified-upstream-and-vanilla.v2` policy:

- New, aggravated, unknown, `ERROR`, `FATAL`, `SEVERE`, non-standard, missing-thread/logger, ISO-dated, game-log-only, count-increased, source-mismatched, or insufficiently evidenced diagnostics **always** fail closed.
- Crashes, missing registrations, incomplete interactions, reopen persistence mismatches, and failed assertions **always** fail closed regardless of origin.
- Pre-existing `WARN` diagnostics proven not to be introduced or aggravated by migration are recorded separately in `verifiedPreExistingDiagnostics` (with console+game pair parity, exact occurrence counts, and non-path provenance hashes):
  - **Clean vanilla MC 1.19.2 baseline (`78` lines across `13` runs, `6` per run)**: backed by pinned `1.19.json` / `sounds.json` / `client.jar` shader SHA-256s (zero mod overrides) **and** a clean 6-log `control-vanilla` baseline (`manifestSha256`: `6a92c6b9391b55645295e14a2c2ca9ade58cc989a213efc9b824a1b1bced9ae9`, `extraModPayloads: []`, `serverReopen.passed: true`): missing `minecraft:item.goat_horn.play` (`26`), missing `minecraft:entity.goat.screaming.horn_break` (`26`), and `rendertype_entity_translucent_emissive` missing `Sampler2` (`26`).
  - **Unchanged upstream 1.18.2 source defects (`10` lines)**: bound to exact upstream commit, registration/block-class/Patchouli resource SHA-256, and loaded JAR binding/JSON parity:
    - `goblins-and-dungeons` (`4`): missing `weakness_orb` and `explosive_orb` item models (no `src/generated`, no `ItemModelProvider`, no textures/`en_us.json`).
    - `tklib` (`2`) and `super-circuit-maker-2` (`2`): missing `assets/tklib/blockstates/circuit.json` (`MultipartBlock` defaults to `RenderShape.MODEL`; `super-circuit-maker-2` binds the loaded `tklib` dependency JAR SHA-256).
    - `mystical-world` (`2`): Patchouli entry `sapphire.json` declaring `"flag": "roots:sapphire"` (parsed JSON inside the built JAR matches upstream verbatim; no loaded mod declares `modId="roots"`).
  - **Third-party runtime dependencies verified by 6-log isolated controls (`82` lines)**: matched 1-for-1 on exact role, phase pair, thread, raw/canonical logger, message, ordered `extraModPayloads` tuple `(name, sha256, runtimePayloadSha256)`, zero target-namespace overlap, and zero `ERROR`/`FATAL`/`SEVERE`:
    - `reputation` (`8`): `The Impossible Library 0.4.7`.
    - `mana-gear` (`44`): `Botania 440.2`, `Patchouli 77`, `SilentGear 3.2.6`, `JEI 11.65.0.1081`.
    - `lazier-ae2` (`30`): `AE2 12.8.6`, `KubeJS 1902.6.0-build.142`, `JEI 11.65.0.1081`.

### Hardened 6-log evidence chain and independent severity parsing

- `scripts/verify_forge1192_world.py`, `scripts/forge1192_diagnostic_audit.py`, `scripts/forge1192_case_stage.py`, and `scripts/release_scope.py` require valid 64-hex SHA-256 hashes for all 6 raw logs (`serverInitialLogSha256`, `serverInitialGameLogSha256`, `serverReopenLogSha256`, `serverReopenGameLogSha256`, `clientLogSha256`, `clientLatestLogSha256`), 6 distinct resolved paths, 6 pairwise-distinct digests, and initial-vs-reopen phase markers (`Done (...)! For help, type "help"` on all 4 server logs; `ModPorterProbe joined the game` present on initial logs and absent on reopen logs).
- `parse_diagnostic_line` runs in two stages across all 6 core logs, GameTest logs, and control runs: Stage A accepts canonical Forge console (`[HH:MM:SS]`), Forge game (`[ddMMMYYYY HH:mm:ss.SSS]` and locale formats, supporting `/` in thread names and nested logger brackets), and Log4j2 StatusLogger console lines; Stage B captures any non-canonical line carrying `FATAL`/`ERROR`/`WARN`/`SEVERE` (missing thread/logger, ISO dates, `WARNING:`, non-standard prefixes) as `format="nonstandard"`, which can never qualify for any env notice or pre-existing provenance rule.
- `allowedEnvironmentNotices` admits only exact, format-matched notices: vanilla server overload (`Server thread`, `WARN`, exact logger and sentence), offline-mode banner, Forge 1.19.2 language JARs missing `mods.toml`, ForgeGradle union assets URL notice, first-boot `ForgeConfigSpec` `null -> default` creation, and `log4j2-console:no-advanced-terminal` (console logs only, `main`, `WARN`, exact sentence).
- All `7` preserved old-cache runs missing the 6 `*LogSha256` keys still fail closed (`exit=1`, missing `6/6` keys).
- The package binding gate (`scripts/release_scope.py --verify-forge1192-suite docs/strict-forge1192.json --jar ... --components-zip ...`) verifies the `13+1` suite, `vanillaControl`, `noobutil` binding, 6 distinct log hashes per case, exact `verifiedPreExistingDiagnostics` counts and provenance dicts, and producer JAR/ZIP hashes.

Each paired run executed through [forge1192_case_stage.py](../scripts/forge1192_case_stage.py) and [run_forge1192_world.py](../scripts/run_forge1192_world.py) enforces:

1. Clean `convert` stage with `0` errors, `0` skipped, and passing [verify_forge1192_rule_scope.py](../scripts/verify_forge1192_rule_scope.py) (zero benchmark mod identities, zero reflection emitters, zero net-new reflection).
2. Clean offline ForgeGradle `6` `build` producing both the reobfuscated production JAR and mapped userdev JAR with SHA-256 and `runtime_payload` receipts.
3. Paired dedicated server (`forgeserveruserdev`) and silent hidden-desktop client (`forgeclientuserdev`, `headless-hidden-desktop` isolation) verifying mod loading, block/BE placement, item actions, entity checks, custom dimension visits, non-blank `854x480` screenshots, and save/stop/reopen persistence.
4. Timeout propagation (`maxServerWaitTicks = max(200, timeout_sec * 20)`), server startup crash fast-fail detection, and guaranteed isolated client cleanup on server exit or timeout.
5. Full 6-log `verified-upstream-and-vanilla.v2` diagnostic verification via [forge1192_diagnostic_audit.py](../scripts/forge1192_diagnostic_audit.py), [verify_forge1192_world.py](../scripts/verify_forge1192_world.py), and optional `--diagnostic-evidence` / `--audit-out` flags on `forge1192_case_stage.py` (`native` / `verify-native`).

## Local revalidation

~~~sh
python -B scripts/verify_forge1192_rule_scope.py --repo . --jar "$MODPORTER_JAR"
python -B scripts/verify_forge1192_world.py --run-dir ./run --repo . --diagnostic-evidence ./evidence.json
python -B scripts/release_scope.py --verify-forge1192-suite docs/strict-forge1192.json --jar "$MODPORTER_JAR" --components-zip "$COMPONENTS_ZIP"
~~~

Keep SDKs, upstream binaries, worlds, screenshots, and raw runtime logs private outside the repository.
