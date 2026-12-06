# ModPorter — Rule-Based Mod Porter & Migration Tool for Minecraft

ModPorter is a deterministic, rule-based mod porter and source migration tool
for Minecraft Java Edition developers. It migrates mod projects across explicit
loader and version routes, reducing repetitive build-system, API, and resource
work so developers can focus on mod-specific behavior and review:

- **`forge@1.20.1` -> `neoforge@1.21.1`** (default route, targeting Java 21,
  Gradle 8.14.4, ModDevGradle 2.0.140, and NeoForge 21.1.230)
- **`neoforge@1.21.1` -> `neoforge@26.1.2`** (selected via `--experimental`,
  targeting Java 25, unobfuscated Minecraft, Gradle 9.2.1, ModDevGradle 2.0.148,
  and NeoForge 26.1.2.126)

The project is intended for development, research, and learning. Generated
projects are candidates for human review and focused gameplay testing before
wider distribution. Migration fixes belong in reusable ModPorter rules; the
generated examples are not separately hand-maintained feature forks.

## Developer Workflow

1. Keep an unchanged copy of the original mod source and record its revision.
2. Run ModPorter into a separate output directory.
3. Review the transformation report and generated code.
4. Build and validate the generated project, then review its gameplay details.
5. Report repeatable migration problems to
   [ModPorter Issues](https://github.com/CrabMods/modporter/issues) so a general
   rule can be fixed and the project regenerated.

```sh
java -jar build/libs/modporter-0.5.0-all.jar inspect --src /path/to/forge-mod
java -jar build/libs/modporter-0.5.0-all.jar routes
java -jar build/libs/modporter-0.5.0-all.jar plan \
  --src /path/to/forge-mod --from forge@1.20.1 --to neoforge@1.21.1
java -jar build/libs/modporter-0.5.0-all.jar port \
  --src /path/to/forge-mod --out /path/to/neoforge-candidate \
  --from forge@1.20.1 --to neoforge@1.21.1 --add-tool-credit
```

Download `modporter-0.5.0-all.jar` (with `SHA256SUMS`) from
[GitHub Releases](https://github.com/CrabMods/modporter/releases/tag/v0.5.0),
or build it locally with `./mod-build.ps1 shadowJar`. `--pipeline forge2neo`
remains a deprecated alias for the exact `forge@1.20.1` -> `neoforge@1.21.1`
route.

To migrate a NeoForge 1.21.1 project (native or ModPorter-generated) to NeoForge
26.1.2:

```sh
java -jar build/libs/modporter-0.5.0-all.jar port \
  --src /path/to/neoforge-1.21.1 --out /path/to/neoforge-26.1.2 \
  --from neoforge@1.21.1 --to neoforge@26.1.2 --experimental
```

The `neoforge@26.1.2` backend resolves and hashes the original source classpath
with Java 21 before changing the build profile (`MODPORTER_JAVA_21_HOME` can
select that source JDK). Its Java 25 parser (`JavaParser 3.28.2`) is relocated
and isolated from the legacy route's parser. The CLI keeps `--experimental` on
this route while strict packaged-JAR promotion and native release gates remain
separate from developer-preview packaging.

`--add-tool-credit` adds a concise ModPorter entry to supported mod metadata
while preserving the original authors and existing credits.

## Recorded Strict Benchmarks

### Version 0.5.0 Source Checkout (`e21c723`, December 6, 2026)

Both active migration routes passed all **11/11** required strict benchmark
targets on a single audited `0.5.0` source revision, with zero failed or
skipped targets:

- **`forge@1.20.1` -> `neoforge@1.21.1` (11/11 Strict Regression + Create Freeze)**:
  Passed all **11/11** targets (`38,672` transformations, `0` errors, `0`
  skipped transforms, `0` low-confidence changes, `0` unresolved review signals)
  and **274** required GameTests including **60/60 original Create GameTests**,
  with clean compile, dedicated server, GameTest, client boot, saved-world load,
  creative-tab item browsing, and runtime log audit.
- **`neoforge@1.21.1` -> `neoforge@26.1.2` (11/11 Exact-JAR Strict + Two-Hop)**:
  Passed all **11/11** targets (`0` failed, `0` skipped) under single-producer
  replay (`modporter-0.5.0-all.jar`), covering packaged exact-JAR dedicated
  server, native GameTest (including **60/60 native Create GameTests**), and
  client saved-world quick-load lanes with **0** unknown log findings across all
  33 lane receipts, datagen equivalence verification against 1.21.1 outputs
  (`263` Sakura, `892` Twilight Forest, `559` The Aether, `135` Beyond the Veil,
  `307` StarMeowCraft, and `2,406` Create items), and two-hop chaining
  (`forge@1.20.1 -> neoforge@1.21.1 -> neoforge@26.1.2`) validated end-to-end on
  ConstructionWand. See the [0.5.0 benchmark record](docs/strict-0.5.0.json).

### Frozen 0.4.0 Release Baseline (November 16, 2026)

The published `v0.4.0` developer preview passed all **11/11** `forge@1.20.1` ->
`neoforge@1.21.1` strict targets and 274 required GameTests; its tool checksum
and verification counts remain recorded in the
[0.4.0 benchmark record](docs/strict-0.4.0.json).

| Target | Verified input |
| --- | --- |
| ConstructionWand | `Theta-Dev/ConstructionWand@bc64f11a7d79` |
| InstantWorldMirror | `CrabMods/InstantWorldMirror@eeeafdb6d998` |
| HotBath | `CrabMods/hotBath@7d284519936b` |
| ShowerCore | `CrabMods/ShowerCore@2f17206e9cb2` |
| Sakura Mod | `0999312/Sakura_mod@0201301e5aa3` |
| Twilight Forest | `TeamTwilight/twilightforest@1bc3a4c21213` |
| The Aether | `The-Aether-Team/The-Aether@2f0be3a51bae` |
| Beyond the Veil | `valeriotor/Beyond-The-Veil@f86887c1001e` |
| StarMeowCraft | `rawchickenNEG/StarMeowCraft@77c9f63b73a7` |
| Create | Original source snapshot, SHA-256 prefix `d6a7482014bf` |
| WorldEdit | Prepared Forge-only input, derived from `b04ab0e26728` |

### Verification Scope

| Automated check | Coverage |
| --- | --- |
| Conversion and compilation | Source, build-system, and resource migration; generated project compiles |
| Dedicated server | Server startup and the declared shutdown gate |
| GameTest | The test suite present in each verified source project |
| Client | Client boot and saved-world loading |
| Item interface | Creative inventory opens; all displayed stacks in the relevant tabs are browsed |
| Runtime logs | Strict warning/error audit; accepted upstream or dependency findings require source evidence. Host-speed notices (vanilla server overload, NeoForge deferred-task duration of a dependency mod) are recorded, not counted as findings |

The checks cover project loading and item-interface presentation. Detailed
behavior of individual items, blocks, machines, and integrations remains an
area for developer review and focused playtesting.

The recorded baseline is a source-project validation result. A separately
published candidate JAR is identified and tested as its own artifact. See
[Benchmarking](docs/BENCHMARKING.md) for exact input scope and reproduction.

## How the Rules Work

Explicit version routes select scoped rule packs and platform profiles; see
[Architecture](docs/ARCHITECTURE.md). Configuration descriptors, mapping data,
and Kotlin semantic rules have separate responsibilities. The current
Forge 1.20.1 -> NeoForge 1.21.1 rule pack applies source-contract checks followed by
text, AST, structural, build-system, and resource transformations. Rules use
source structure and API evidence, with regression tests for refusal cases
and unchanged-input behavior as well as successful migration.

Where an original-author target dependency is unavailable, an explicit
[generated-port catalog](docs/PORT_CANDIDATES.md) can pin our ModPorter candidates
by platform, source revision, artifact hash and validation-receipt hash.

New mods can expose additional API families or project structures. A useful
issue report includes the input revision, ModPorter version, transformation
report, and relevant build/runtime logs. Fixing the reusable rule improves
later generated ports as well.

## Build and Test

The tool uses Java 17 or newer. NeoForge 1.21.1 verification uses Java 21.
Python and PowerShell 7 are required for the project-owned public build/test
entry point.

```powershell
# Canonical build, tests, coverage report, and fat JAR
./mod-build.ps1 build shadowJar --no-daemon `
  '-Dorg.gradle.jvmargs=-Xmx4g' `
  '-Pkotlin.compiler.execution.strategy=in-process'

# Rule and integration tests
./mod-build.ps1 gradle test --no-daemon

# Strict source-project benchmark (prepares the declared WorldEdit input)
./scripts/run_strict_benchmarks.ps1 -KeepWork
```

The full build uses a 4 GB Gradle heap and compiles Kotlin in that process.
The public entry point uses the checked-in Gradle wrapper and
`gradle/modporter-testing.gradle`; it does not require `gh`, a GitHub token, or
private framework credentials. Maintainers may explicitly select an ignored
local sidecar with `MODPORTER_PRIVATE_FRAMEWORK_ROOT`; a selected sidecar must
pass its own authenticated check before the public build starts. CI builds and
packages in the public profile on Windows and Ubuntu. Version tags publish a
developer-preview JAR and its SHA-256 checksum after the CI gates pass.

## CI Automation & AI Agent Skill

- **GitHub Actions workflow**: Copy
  [examples/github-workflows/modporter-port.yml](examples/github-workflows/modporter-port.yml)
  to download the verified `v0.5.0` release JAR, run `inspect` and `port` in CI,
  and upload the migrated output and report as workflow artifacts.
- **AI Agent Skill**: Coding agents (Antigravity, Codex, Claude Code, Cursor) can
  load [skills/modporter/SKILL.md](skills/modporter/SKILL.md) or install it via:

```sh
npx skills add CrabMods/modporter
```

## Generated Research Ports

Example repositories use `<mod-name>-modporter-port` with branches named for
the target Minecraft version (`26.1.2` default branch, `1.21.1` legacy branch).
Public port repositories are published only when a mod's entire license (code
and assets) permits redistribution:

| Mod | License | Default Branch (`26.1.2`) | Legacy Branch |
| --- | --- | --- | --- |
| ConstructionWand | MIT | [CrabMods/construction-wand-modporter-port](https://github.com/CrabMods/construction-wand-modporter-port) | [`1.21.1`](https://github.com/CrabMods/construction-wand-modporter-port/tree/1.21.1) |
| Sakura Mod | MIT | [CrabMods/sakura-modporter-port](https://github.com/CrabMods/sakura-modporter-port) | [`1.21.1`](https://github.com/CrabMods/sakura-modporter-port/tree/1.21.1) |
| WorldEdit (Forge input) | GPL-3.0 | [CrabMods/worldedit-modporter-port](https://github.com/CrabMods/worldedit-modporter-port) | [`1.21.1`](https://github.com/CrabMods/worldedit-modporter-port/tree/1.21.1) |

They identify the upstream revision, generator, validation scope, and license,
and route migration reports back to ModPorter. Human review remains part of
preparing a generated project for wider release. The
[upstream 1.21.1 release status](docs/UPSTREAM_RELEASE_STATUS.md) records which
benchmark owners publish official binaries and which checks remain unresolved.

Original mod copyrights and licenses remain with their owners. ModPorter does
not grant redistribution rights to an input project's code or assets.

## License

ModPorter is licensed under [Apache-2.0](LICENSE). Third-party dependencies
and regression fixtures retain their own licenses; see [NOTICE](NOTICE) and
[third-party attribution](third_party/README.md).
