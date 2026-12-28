# Real Mod Benchmarking

ModPorter can be driven as an engineering benchmark instead of a one-off conversion script.
The benchmark manifest is `src/test/resources/benchmarks/real-mods.tsv`.

## Incremental checks

Run `python -B scripts/check_components.py` to inspect the plan before running
it with `--run`. The default compares local changes, including untracked files,
with HEAD. For committed work specify `--base <commit> --head HEAD`. Use
`--base all` for a complete build. The planner selects all owners of changed
shared code. It distinguishes test, verification and production inputs.
Use `--package` to include the two distribution checks.

Pull requests use the merge base. A workflow dispatch compares its commit
with a successful ancestor from the same repository, branch and CI workflow.
Without a suitable run, CI compares against the latest release tag or runs a
full build if the published tag is unavailable or unrelated. Choose
`checks-only` to run the selected checks without requesting release packages.

For changes limited to documentation, tests and the [eligible verification
scripts](../scripts/ci_scope.py), CI can reuse the component ZIP from a previous successful run on
the same host. It verifies the artifact digest, ZIP checksum, component lock and extracted launchers. Expired archives require
a new assembly. A digest mismatch stops the job. A version-only change
rebuilds archives without selecting migration suites.

For pinned local workloads add `--cases <trusted-file> --cache <private-dir>`.
The case file runs local commands with the current user's privileges. Keep
it outside downloaded sources. Supply a JSON array with one object per case.
Each object declares `route`, `id`, `environment` and ordered `stages`.
Each stage has a unique `id`, a `kind` of `convert`, `build` or `native`,
an ordered `inputs` object, and two argument arrays named `command` and
`verify`. Paths are relative to the case file. Reference a prior output as
`@stage/path` and interpolate inputs with `{label}`. Commands write only to
their new `{out}` directory. Copy a project before running a build that writes
into it. The current verifier must check the original evidence on every hit.

Include every effective tool, SDK and resolved dependency in the inputs or
bind their checked hashes in the environment. Preserve dependency order.
A native stage also needs `runtime` and `scenario`. Only list ordinary JAR
input labels under `payloads` when the consumer accepts repackaging. Signed
JARs use raw bytes. Changing one stage triggers a new downstream run only
when an input to that run changes. Store original test receipts and artifacts
together. These checks supplement cold verification of the distributed ZIP in CI.

## Release scope and evidence reuse

Use the SHA-256 of the original component ZIP as the producer identity.
On both Ubuntu and Windows, package CI extracts the ZIP and launches the
affected migrations with empty user caches. It builds each result and checks
offline reuse for every applicable SDK. Changes to the shared launcher,
packaging or SDK preparation select every active route. An empty migration
scope still checks the archive and the installed route list.

Use the same branch for candidate and final CI. The previous published tag,
including developer previews, determines the route scope. A successful branch
CI can supply the original receipt when the ZIP digest, baseline, routes,
verification code, fixtures, runner image, Python and JDKs match. Only the
candidate commit may advance. The final job preserves the exact receipt with
its original tested commit and run. Missing or stale evidence requires a
fresh check on that host. Checks-only runs never supply release evidence.

Give Release the successful package CI run on the exact tag commit and the
accepted ZIP digest. Release verifies both hosts' receipts against the original
CI artifacts, compares both ZIPs and checks the downloaded draft against that
digest and all required Strict reports before promotion. Missing evidence
blocks publication. After promotion one clean Ubuntu runner downloads both
public files without credentials, ports Fabric 1.21.1 to NeoForge 1.21.1
with the shipped launcher, builds the result and checks offline SDK reuse.
The README and index update only after this succeeds. The verify-published
option runs just that public sample and never promotes or syncs anything.

Compare the candidate with the previous published tag. This policy applies to
every migration route. Keep the canonical build, unit tests, archive checks
and package checksums on both CI hosts. Select route-specific Strict suites
and cold migrations with `python -B scripts/release_scope.py --baseline <tag>`.
A newly registered route and changes to a backend, rule pack or endpoint
select the affected routes. Unknown shared build or runtime changes select
all enabled routes. A narrower review of a shared file must identify the base
commit, candidate blob, affected routes and reason in `docs/releases/impact.json`.
A changed blob invalidates the review. A downstream fixture may require an
upstream conversion or SDK bootstrap. This prerequisite does not select the
upstream native suite. If the complete component declaration differs only in
route help text, CI checks the installed route without repeating native tests
for that text. Changes to code, providers, rule packs, profiles and other
component fields still select their owners. A route-specific verifier change
rechecks its evidence.
Hosted CI uses public fixtures. Private native runs use the trusted local case
manifest and the cache rules below.

1. Keep the last accepted receipt for each unaffected route, including its
   original release and producer. Do not relabel it as a new test.
2. For an affected route, resolve each pinned source, SDK lock, rule set and
   dependencies. Use a valid conversion cache entry or regenerate the mod with
   the launcher from the extracted candidate ZIP. Verify the output inventory and migration report.
3. Compare each built JAR with the tested one. `scripts/strict_artifacts.py`
   fingerprints member names and uncompressed bytes including services,
   resources and manifests. Only archive metadata such as timestamps,
   compression and ZIP order may differ. Use the raw hash for signed or
   byte-sensitive consumers. Compare ordered runtime dependencies, game,
   loader, relevant environment, scenario and required observations as well.
4. Validate the original evidence and receipt hashes with the current reader.
   Retain the tested JAR hash and the candidate JAR hash separately. A different
   producer alone does not invalidate equivalent native evidence. A changed
   dependency invalidates the dependent scenarios. A missing, incomplete or
   incompatible record requires a fresh run of the affected checks.
5. Record the producing CI build, current hashes, fresh and reused counts,
   observed actions and exceptions. Publish only a package with the same
   SHA-256 as the accepted producer. Keep raw logs and local inputs private.

## Recorded input scope

The default public regression manifest locks the source revisions in the
accepted v0.5.1 matrix. Git fetches use the complete commit. Create requires
the original source snapshot through `MODPORTER_BENCHMARK_SOURCE_CREATE`
or `-CreateSource` on the Strict wrapper. The runner verifies its SHA-256
`d6a7482014bf52793ea6d949019142a0c8337e5496f6f282411fb752a85324e9`.
A missing or changed snapshot blocks the case.

WorldEdit's recorded input is the Forge-only project with its core and retained
libraries. It is derived from official commit
`b04ab0e267285e51bcc064a25cf429f10f9b4aba`; the complete prepared Git tree is
`781261ac5a63f3f15d79d83bb487bb3e2972d46d`. This is a declared input scope,
not a result for the complete Bukkit/Fabric/Sponge/CLI monorepo.
`scripts/prepare_worldedit_benchmark.py` reconstructs and verifies that input
from the official repository while preserving its GPLv3 license. It refuses
to overwrite an existing directory whose state does not match.

The public Strict wrapper and direct benchmark tasks can prepare or reuse
the verified Forge-only tree automatically:

```powershell
./scripts/run_strict_benchmarks.ps1 -CreateSource /path/to/original-create -KeepWork
# Run a subset without the Create source snapshot.
./scripts/run_strict_benchmarks.ps1 -Cases hotbath,showercore -KeepWork
```

The wrapper verifies and sets `MODPORTER_BENCHMARK_SOURCE_WORLDEDIT` for the
prepared checkout. A caller supplying its own prepared checkout must pass
the same tree verification.

## Source Providers

The manifest is tab-separated:

```text
id  displayName  provider  location  ref  subdir  required  dependencies
```

Provider types:

| Provider | Meaning |
|----------|---------|
| `git` | Fetch the full commit in `ref` and verify that exact checkout. |
| `snapshot` | Verify the local source snapshot against the SHA-256 in `ref`. |
| `prepared-worldedit` | Verify the Forge-only tree derived from the full upstream commit in `ref`. |
| `missing` | Entry with no configured source provider. |

## Regression and upstream tracking

The Forge 1.20.1 to NeoForge 1.21.1 benchmark has three entry points:

| Entry point | Inputs and purpose |
|-------------|--------------------|
| `strictRealModBenchmark` | Public regression using the 11 recorded inputs above. |
| `publicTrackingRealModBenchmark` | The latest source-branch commits listed in `src/test/resources/benchmarks/public-tracking.tsv`. InstantWorldMirror, HotBath, and ShowerCore track `1.20.1`. |
| `privateRealModBenchmark` | Sources selected through an external manifest supplied by the operator. |

Tracking resolves all selected inputs at the start of each run, then tests those
exact commits. ShowerCore uses the same run's tracked HotBath revision. Public
tracking leaves the regression pins and published benchmark snapshot unchanged.
Promote a new regression pin after validating the new input.

```powershell
./mod-build.ps1 gradle publicTrackingRealModBenchmark --no-daemon
./mod-build.ps1 gradle publicTrackingRealModBenchmark --no-daemon '-PmodporterBenchmarkCases=showercore'
```

Both new entry points default to the full Strict runtime on Windows. On Linux
they default to candidate validation, which runs compilation, dedicated server,
and GameTest with functional warning checks. Use `-PmodporterBenchmarkGate=candidate`
to request that gate on Windows. A successful Windows Strict run already includes
those candidate checks. The Create-specific managed data-generation receipt
in this route requires Windows. Use `-PmodporterBenchmarkResolveOnly=true` to check input
resolution and hashes before running conversion or Minecraft.

### Private inputs

Create the private TSV outside the public checkout. Use the same eight columns
as the public manifest and set `required` to `true` for every row. Use separate
files for fixed and tracking cases, or put both in one file with distinct IDs.
Dependency IDs are resolved inside the selected manifest. Relative source
paths are resolved from the manifest directory.

| Private provider | `location` | `ref` |
|------------------|--------------|-------|
| `git` | Git URL or local repository | Full 40-character commit |
| `snapshot` | Local directory containing the complete source project | Lowercase SHA-256 from the source snapshot inventory |
| `git-branch` | Git URL or local repository | Source branch |
| `snapshot-latest` | Local directory containing the complete source project | `-` |

Use `.` for the snapshot subdirectory. Snapshot providers copy the source into
the isolated run directory before conversion. Pinned snapshots must match the
inventory hash. Each tracking snapshot records its staged inventory hash.
`scripts/verify_strict_acceptance.py --verify-source-snapshot <dir> --sha256 <hash>`
checks an existing pin. Running `snapshot-latest` in resolve-only mode also records
the hash you can use to create a fixed pin.

```powershell
./mod-build.ps1 gradle privateRealModBenchmark --no-daemon '-PmodporterPrivateManifest=S:/private-benchmarks/fixed.tsv'
./mod-build.ps1 gradle privateRealModBenchmark --no-daemon '-PmodporterPrivateManifest=S:/private-benchmarks/tracking.tsv'
```

The private task keeps its benchmark reports, logs, and Gradle test results in a
unique `private-<uuid>` directory beside the manifest. Keep that directory and its
source manifests in storage restricted to the authorized operators. Public tasks
do not read the private manifest or schedule its gate. The private task leaves
the public README and website catalog unchanged. The optional
`MODPORTER_PRIVATE_FRAMEWORK_ROOT` build sidecar is independent of this manifest.

On Linux, use `python3 -B scripts/run_gradle.py gradle` in place of
`./mod-build.ps1 gradle` in these commands.

The benchmark deletes fetched sources and converted outputs by default. Public
tracking keeps reports and logs in its unique run directory. For the public
regression and experimental tasks, the default is `build/real-mod-benchmark/reports/`. Set `MODPORTER_BENCHMARK_RUN_ID` to reserve a new,
previously nonexistent root at `build/real-mod-benchmark/runs/<id>/`; the harness rejects reused
ids so an earlier run cannot be reset or overwritten. Combine it with
`MODPORTER_BENCHMARK_KEEP_WORK=true` when the isolated run must retain fetched sources, converted
projects, runtime directories, and the generated client smoke save.

Benchmark reports record the resolved Git commits or verified snapshot
identities. The published matrix records the accepted baseline evidence.

`dependencies` is a comma-separated list of other benchmark ids, or `-`. When a selected case has
dependencies, the harness expands the run list transitively, compiles dependency cases first, builds
their jars into `build/real-mod-benchmark/tmp/artifacts/`, then copies those jars into the dependent
case's temporary `libs/` directory before compile. Those jars are test artifacts and are deleted with
the rest of `tmp/` unless `MODPORTER_BENCHMARK_KEEP_WORK=true`.

## Test Modes

| Mode | Entry point | Verification | Signal |
|------|-------------|--------------|--------|
| Unit/rule tests | `src/test/kotlin/com/modporter/transforms` | Expected text, AST, and build/resource rewrites | Fast regression coverage for deterministic rules |
| Synthetic pipeline tests | `BuildVerificationTest` | Converted project shape and major Forge-to-NeoForge structure | Good coverage for common surfaces, not a compiler proof |
| Synthetic compile gate | `FORGE2NEO_COMPILE_TEST=true ./gradlew testKitTest` | Minimal converted projects compile against NeoForge 1.21.1 | Strong signal for covered minimal APIs |
| Real mod benchmark | `./gradlew realModBenchmark` | Provider-backed real mods convert in temp workspaces, optionally compile/runtime-test with log audit, then clean up | Main engineering loop for hands-off porting |
| Strict real mod benchmark | `./gradlew strictRealModBenchmark` | Hands-off compile, dedicated server lifecycle, GameTest server, client boot, client saved-world quick-load, and warning-clean logs | Definition of a genuinely successful port |

## Run The Benchmark

```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-21"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
.\gradlew.bat realModBenchmark --no-daemon
```

This automatically fetches any configured `git` providers, ports them in a temporary work area,
validates conversion structure, writes a report, then cleans the temporary work area.

## Override Sources

For a separate local experiment, use `realModBenchmark` with an explicit source override:

```powershell
# Use a local checkout.
$env:MODPORTER_BENCHMARK_SOURCE_RADIOS = "E:\path\to\Radios"

# Or point a target at a Git repo/ref.
$env:MODPORTER_BENCHMARK_GIT_RADIOS = "https://example.com/Radios.git"
$env:MODPORTER_BENCHMARK_REF_RADIOS = "1.20.1"
```

Override names are based on the manifest id. For example `ping_system` uses:

```powershell
$env:MODPORTER_BENCHMARK_SOURCE_PING_SYSTEM = "E:\path\to\ping_system"
```

## Optional Gates

```powershell
# Fail if optional manifest sources/providers are missing.
$env:MODPORTER_BENCHMARK_STRICT = "true"

# Fail if any converted mod still has medium/low-confidence changes.
$env:MODPORTER_BENCHMARK_HANDS_OFF = "true"

# Run compileJava in each converted output.
$env:MODPORTER_BENCHMARK_COMPILE = "true"

# Run runServer as a bounded smoke test after compile.
# This requires the server to reach the ready/world-load marker, terminates the process tree,
# and fails on crash/error/fatal log lines.
$env:MODPORTER_BENCHMARK_RUNSERVER = "true"
$env:MODPORTER_BENCHMARK_TIMEOUT_SECONDS = "240"

# Run the generated gameTestServer run config.
$env:MODPORTER_BENCHMARK_RUNGAMETESTSERVER = "true"

# Run the client until title-screen readiness markers are reached.
$env:MODPORTER_BENCHMARK_RUNCLIENT = "true"

# Quick-load a vanilla smoke world in the client.
$env:MODPORTER_BENCHMARK_RUNCLIENTWORLD = "true"

# Optional: use a prepared vanilla singleplayer save instead of generating one.
$env:MODPORTER_BENCHMARK_CLIENT_WORLD = "E:\path\to\vanilla-smoke-world"

# Optional: override the vanilla server jar used to generate the client smoke world.
$env:MODPORTER_BENCHMARK_MINECRAFT_SERVER_JAR = "E:\path\to\minecraft_1.21.1_server.jar"

# Optional: override the Java 21 executable used by vanilla smoke-world generation.
$env:MODPORTER_BENCHMARK_JAVA21 = "C:\Program Files\Java\jdk-21\bin\java.exe"

# After a progress marker such as client startup, terminate and fail if final markers never arrive.
$env:MODPORTER_BENCHMARK_PROGRESS_GRACE_SECONDS = "75"

# Fail runtime gates on non-allowlisted WARN lines. The allowlist is limited to known platform noise.
$env:MODPORTER_BENCHMARK_LOG_CLEAN = "true"

# Turn on the strict success definition in one switch. This implies hands-off, compile,
# runServer, runGameTestServer, runClient, runClientWorld, and logClean.
$env:MODPORTER_BENCHMARK_STRICT_RUNTIME = "true"

# Keep fetched sources and converted outputs for debugging.
$env:MODPORTER_BENCHMARK_KEEP_WORK = "true"

# Write this run below a unique, repository-contained output root.
$env:MODPORTER_BENCHMARK_RUN_ID = "strict-20261101T120000"

# Refresh the README benchmark snapshot after a complete strict success.
$env:MODPORTER_BENCHMARK_UPDATE_README = "true"
```

For the full success gate, prefer:

```powershell
.\gradlew.bat strictRealModBenchmark --no-daemon
```

## Current Benchmark Targets

Synced from `src/test/resources/benchmarks/real-mods.tsv`:

<!-- modporter:auto:benchmark-targets:start -->
| Target | Provider | Source / Pin | Required | Dependencies |
| --- | --- | --- | --- | --- |
| ConstructionWand | `git` | `Theta-Dev/ConstructionWand@bc64f11a` | yes | — |
| InstantWorldMirror | `git` | `crabsatellite/InstantWorldMirror@eeeafdb6` | yes | — |
| HotBath | `git` | `crabsatellite/hotBath@7d284519` | yes | — |
| ShowerCore | `git` | `crabsatellite/ShowerCore@2f17206e` | yes | `hotbath` |
| Sakura Mod | `git` | `0999312/Sakura_mod@0201301e` | yes | — |
| Twilight Forest | `git` | `TeamTwilight/twilightforest@1bc3a4c2` | yes | — |
| The Aether | `git` | `The-Aether-Team/The-Aether@2f0be3a5` | yes | — |
| Beyond the Veil | `git` | `valeriotor/Beyond-The-Veil@f86887c1` | yes | — |
| StarMeowCraft | `git` | `rawchickenNEG/StarMeowCraft@77c9f63b` | yes | — |
| Create | `snapshot` | SHA-256 `d6a7482014bf…` | yes | — |
| WorldEdit | `prepared-worldedit` | `EngineHub/WorldEdit@b04ab0e2` | yes | — |
| Radios | `missing` | Known future target (skipped unless strict mode is enabled) | no | — |
| LeaningTower | `missing` | Known future target (skipped unless strict mode is enabled) | no | — |
| VillagerTourism | `missing` | Known future target (skipped unless strict mode is enabled) | no | — |
| ping_system | `missing` | Known future target (skipped unless strict mode is enabled) | no | — |
<!-- modporter:auto:benchmark-targets:end -->

The intended iteration loop is:

1. Add a `git` provider for a benchmark mod or provide an env override.
2. Run `realModBenchmark` without extra gates to confirm conversion structure.
3. Enable `MODPORTER_BENCHMARK_COMPILE=true` and fix compile failures with deterministic rules.
4. Enable `MODPORTER_BENCHMARK_HANDS_OFF=true` and drive medium/low buckets down to zero.
5. Enable `MODPORTER_BENCHMARK_RUNSERVER=true` for dedicated server startup and world generation.
6. Enable `MODPORTER_BENCHMARK_RUNGAMETESTSERVER=true` for the generated GameTest server run through completion/shutdown.
7. Enable `MODPORTER_BENCHMARK_RUNCLIENT=true` for client boot coverage.
8. Enable `MODPORTER_BENCHMARK_RUNCLIENTWORLD=true` for client saved-world load coverage.
9. Enable `MODPORTER_BENCHMARK_LOG_CLEAN=true` to enforce warning-clean runtime logs.
10. Enable `MODPORTER_BENCHMARK_UPDATE_README=true` only for a complete strict run that should refresh release documentation.
11. Use `MODPORTER_BENCHMARK_STRICT_RUNTIME=true` or `strictRealModBenchmark` as the success bar.

## Runtime Coverage Boundary

`MODPORTER_BENCHMARK_COMPILE=true` only proves the converted sources compile.
`MODPORTER_BENCHMARK_RUNSERVER=true` starts a dedicated server, waits for the ready/world-load marker,
terminates the process tree, and audits the complete runtime log for crash/error/fatal signals.
`MODPORTER_BENCHMARK_RUNGAMETESTSERVER=true` runs the generated GameTest server to completion/shutdown
and audits that runtime log as a server start-to-down gate.
`MODPORTER_BENCHMARK_RUNCLIENT=true` starts the client and waits for resource/audio readiness markers.
`MODPORTER_BENCHMARK_RUNCLIENTWORLD=true` stages a vanilla smoke save into
`run/saves/modporter_smoke_world`, then runs `runClientWorld`, which quick-loads that saved world with
`--quickPlaySingleplayer`. By default the harness generates that save with the local
`minecraft_1.21.1_server.jar`; `MODPORTER_BENCHMARK_CLIENT_WORLD` can point at a prepared vanilla save.
If the client reaches startup readiness but the integrated-server/world-load markers never appear,
`MODPORTER_BENCHMARK_PROGRESS_GRACE_SECONDS` bounds the wait, terminates the process tree, and reports
the missing world-load markers as a failure.

### Strict runtime diagnostics for every migration route

Apply the same API migration standard to every loader, direction and hop.
Preserve the author's behavior and resources. Fix regressions introduced by
conversion. Keep pre-existing issues visible in the report without editing
the source or changing gameplay to silence a diagnostic.

With `MODPORTER_BENCHMARK_LOG_CLEAN=true`, new, worsened or unverified
diagnostics fail Strict. The `verified-upstream-and-vanilla.v4` reader
continues the v2 distinction between a regression and a verified existing
issue. Match each occurrence to the original resource, an independent
baseline, a pinned platform condition or a controlled dependency run.
Check the relevant hashes, versions, scenario, logger, thread, level,
complete message and occurrence count. A matching namespace, substring or
previous success flag is insufficient. Command and shader diagnostics
require the same evidence as any other platform condition.

Inspect both the console and game logs, including initial startup, the
client before reload, server restart and applicable GameTests. A confirmed
diagnostic cannot substitute for a required observation. Crashes, lost
functionality, missing registrations, incomplete interactions and failed
assertions remain failures. Report limited observations and unsupported
inputs separately from a complete Strict pass.

Use a positive control for the verified original occurrence. Change the
source evidence, add an unmatched occurrence, substitute a logger or
introduce a failure in the game log alone to check that the audit rejects
each case. Recheck old evidence with the current reader. Rerun only the
affected or missing checks after verifying the artifact, dependency order,
environment and scenario. Report native, chained and round-trip cases separately.

For a warning in an isolated upstream GameTest, both game logs must contain
one matching warning in the same single-test batch. The full logger, server
thread, message and all result values must agree. Only an unsigned time ID
with a literal prefix in the identical test method can vary. The audit keeps
both log locations, the source digests and the successful native test report.
The final verifier reads that evidence again. A failed or skipped test blocks
acceptance. Only a verified match can account for the existing warning.

For an external client dependency diagnostic, run the same pinned dependencies
with a different zero-item target in an isolated client session. Set
`MODPORTER_CLIENT_DEPENDENCY_CONTROL` to its validation evidence directory when
running the affected profile. The verifier requires a completed client session,
the same loaded dependency JARs, game, loader, Java, classpath JARs, assets and
world fixture. Only recognized pre-world diagnostics that match in both the
console and game logs of both runs with identical occurrence counts qualify.
The control can supply origin evidence even when its log audit failed. It never
counts as profile acceptance. Unset the variable for unrelated profiles.

The audit records the vanilla server overload
notice (`Can't keep up! Is the server overloaded? Running Nms or N ticks behind`, logged by
`MinecraftServer` on the server thread) as a host scheduling
notice and does not fail a gate. The same wording from any other logger, level or thread is still a
finding. NeoForge's `Mod 'x' took N s to run a deferred task` notice is treated the same way when
`x` is not the converted mod and is evidenced as an external dependency (a loaded runtime mod or an
active build dependency); the converted mod's own notice still needs matching input and converted
`enqueueWork` fingerprints.
`strictRealModBenchmark` enables all of those gates. A mod should only be called successfully ported
when that strict runtime benchmark passes.

### Required in-world checks for every strict route

Every loader and direction must provide both native world checks before a full strict pass.
New runtime adapters must supply the same evidence to `scripts/verify_dimension_gate.py`.
An unsupported adapter or an old receipt missing either check cannot count as a pass.

* Visit every non-vanilla server dimension with the client player. Wait for active chunks
  and server ticks, satisfy the encounters in `strict-dimensions.json`, and return to the
  overworld. A warning or error during the visit fails the run unless it is a
  verified pre-existing diagnostic or host notice under the same policy.
* Enumerate the target namespace at runtime, including entries absent from creative tabs.
  Place each block item through native use and check its state on both sides. For each
  remaining item, verify a grounded drop and the actual main-hand stack. Dispatch attack
  and use against air, a block and a living target. Verify the key event and crosshair
  hit for each input. A normal refusal by the item is valid. A missing event, crash or
  logged error fails the run.
* Spawn each registered creature, match its identity on the client and server, and
  observe it alive across ticks. Restore the isolated test area and player inventory.
  A registry with zero entries still requires a live inventory and completion record.

This checks safe execution of default stacks. Recipes, equipment variants, and interactions
that need specific targets or game state still need their own functional scenarios.

## Website acceptance records

The full 26.1.2 route gate writes `website-benchmark-acceptance.json` from
its sealed server, GameTest, client and native data evidence. The record
binds the upstream revision, input kind, input inventory, producer JAR and
candidate JAR. The gate updates `verifiedRuns` in `docs/tested-mods.json`
for matching public catalog entries. The website reads these records from
`main`, alongside the historical benchmark results.

Public benchmark jobs can configure `-PublishWebsiteCatalog` to publish
the generated catalog entry after a pass. The update is a fast-forward
commit containing the catalog alone. Add `-AddPublicWebsiteEntry` for a
job with publicly listed inputs to register a new mod from its publicly
readable upstream commit. Each mod keeps the latest result for each route
and input kind. Identical inputs and artifacts leave the catalog unchanged.

## Second strict batch

The [second strict batch](strict-batch2.json) requires all 17 named cases. Each
case records its migration route, prerequisite ports, and runtime profiles.
The Forge-to-NeoForge result for Urushi supplies the 1.21.1 input for its
26.1.2 migration once the first hop passes strict acceptance.

When a required integration lacks a verified target-version artifact, add the
dependency to the batch's dependency port list and reference it from each
affected profile. Pin the original release artifact and the source revision
when available. Port and validate the dependency before running those profiles.
Keep the original integration enabled and verify its behavior in the consumer.
Record a missing source input on the dependency and continue with independent
profiles. These prerequisite ports support the 17 cases and 51 required
profiles listed in the batch.

Use the same hashed ModPorter package for the batch. Record the input revision,
candidate hash, and three-lane runtime receipt for each run. For a profile with
an integration dependency, pass its mod ID to `Invoke-RouteCandidate.ps1
-IntegrationRuntimeMods` and supply its verified artifact in the dependency or
port catalog. Test the feature the dependency enables as well as the base run.
Loading the dependency alone establishes the runtime setup for the feature test.
Use `-SkipWebsiteCatalog` for local batch runs.

The 26.1.2 route runner checks the receipt cache by default for server candidates,
headless checkpoints, full strict mods, and library gates. The cache binds the
exact JARs, runtime classpaths and assets, source inputs, validation policy, and
integration profile. A hit references the original sealed evidence and skips
Minecraft launches. Full mod and headless hits also skip datagen. The library
gate builds its library and test mod before checking for a hit. The ledger
records the reused receipt and both producer identities. Use `-Fresh` when
investigating a flaky run. Cache entries live under
`validation/build/strict-case-cache` in the 26.1.2 backend.
Standalone `Invoke-Validation.ps1` runs also reuse exact receipts for their
requested lane under `validation/build/strict-lane-cache`, with the same
`-Fresh` override. Route calls use that same lane cache on a route-cache miss.
A later profile can reuse an existing direct archive and canonical build in the same
converted project. The runner checks the source inventory, producer, Java binaries,
archive set and recorded build steps. If native datagen changed staged resources,
the direct archive must reproduce the earlier source digest. Every integration
profile still requires its own matching runtime evidence and final verification.

For a native strict case copied into another working directory, a cache miss
also checks earlier sealed projects with the same candidate JAR and profile.
Only the local project prefix and elapsed resolution timings may differ in
the source SDK inventory. Both raw inventory hashes must match their own
provenance. The runner compares ordered artifact hashes, loader, source sets
and resolution limits, reconstructs the previous project digest and checks
the sealed acceptance again. Missing evidence or a different JVM configuration
prevents this reuse.

The 26.1.2 candidate build collects diagnostics in one Gradle invocation with
`--continue`. A failed non-core check may be attributed to the 1.21.1 input
only after a successful upstream assembly and reproduction of the same
failure. For tests, both runs must report the same failed cases, exceptions,
assertion sites and suite counts. When the conversion exposes ModDevGradle's
main classpath to unit tests, the comparison runs the unchanged input tests
with the input's own main classpath. The proof records the module, the
candidate build script and the Gradle hook. An upstream test compilation failure cannot
explain a failing test in the migrated project. The strict receipt retains the
original logs and their hashes. Reuse checks the proof again. These exceptions
do not waive any required runtime scenario or gameplay observation.

The Construction Wand Botania profile includes Masterful Botany, which registers
the Alfsteel spreader referenced by Botania's axe tag. This also requires Curios and
LibX. The local LibX prerequisite in `strict-batch2.json` changes the dynamic pack
metadata to the running game's version. Use `scripts/prepare_libx_benchmark.py` with
`--source` (the pinned DatapackHelper.java), `--jar` (upstream LibX), `--runtime`
(the original profile's strict-runtime-classpaths.json), `--output` and `--receipt`.
Pin the resulting JAR by its digest in the runtime catalog. Record the modified
dependency in the result. The original archive remains unchanged.

Each passing lane can be reused if a later lane fails or a different gate
requests the same runtime inputs. Runtime recycling happens on a lane-cache
miss, immediately before launch.

The 1.21.1 benchmark worker uses `MODPORTER_BENCHMARK_MAX_HEAP` (default 4 GiB).
Its child JVMs also default to a 4 GiB maximum heap. An explicit Java heap or
RAM limit in the environment or on the child command line takes precedence.
These defaults apply only to the benchmark process tree.

The 1.21.1 benchmark defaults to reusing passing native suites for the same
source, compiled outputs, resolved launch inputs, fixture world, and requested
lanes. When no run ID is supplied, native runs receive a unique one to retain
their original logs. With work retention enabled, the final strict verifier
can audit the original GameTest isolation evidence via the reused receipt.
Private benchmark receipts stay next to their private manifest. A
vanilla fixture generated by the benchmark can also be reused after its original
server log and frozen world are checked. Set `MODPORTER_BENCHMARK_FRESH=true`
or pass `-Fresh` to `scripts/run_strict_benchmarks.ps1` to request a new run.
