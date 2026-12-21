# Forge 1.12.2 to 1.16.5

This experimental pipeline converts a copy of a Forge 1.12.2 project to
Forge 36.2.42. It covers Gradle configuration, mod metadata and bootstrap,
typed Java API changes, resources and data packs. Select this single hop
explicitly. Review and test the result before attempting another hop.

## Toolchains

Use Java 17 or newer for the CLI. The generated project runs Gradle 8.4
with ForgeGradle 6 and a Java 8 toolchain for the mod. Keep a JDK 8 installation
visible to Gradle. The shared 1.16.5 source profile also describes older
projects consumed by the separate 1.16.5 to 1.18.2 pipeline.

## Prepare a lock

Use two named development SDKs and their ordered compile classpaths.
The release fixture uses Forge 14.23.5.2860 with stable 39-1.12 mappings and
Forge 36.2.42 with snapshot 20210309-1.16.5 mappings. Keep SDKs and libraries
under the lock file's parent. Repeat each classpath option for each library
in resolution order. Keep source projects and outputs in separate directories.

~~~sh
python -B scripts/prepare_forge1165_sdk.py \
  --source ./sdk/source/forge-named.jar --target ./sdk/target/forge-named.jar \
  --source-classpath ./sdk/source-libs/library.jar \
  --target-classpath ./sdk/target-libs/library.jar --output ./sdk/sdk.json
~~~

This route is **source only**. The published v0.5.8 ZIP does not include it.
Build from the repository root with `./mod-build.ps1 build :componentZip`.
Extract the local `build/distributions/modporter-0.5.9-components.zip` to a
fresh `modporter-cli` directory. Use `.\modporter-cli\modporter.cmd` for PowerShell.

~~~sh
./modporter-cli/modporter port --experimental --offline \
  --from forge@1.12.2 --to forge@1.16.5 --sdk-lock ./sdk/sdk.json \
  --src ./original --out ./converted --rule-report ./rules.json
~~~

The public [smoke test](../backends/forge-1.12.2-to-forge-1.16.5/validation/smoke_runner.py)
can resolve both SDKs from an empty cache and assemble a small migrated project.
Set `MODPORTER_JAVA_8_HOME` and `MODPORTER_JAVA_17_HOME` to their JDK roots.
The runner takes the standalone producer JAR, a working directory and an
unused result path. Its first run needs network access.

## Verification scope

The [Windows observations](verification-0.5.9-forge1165.json) describe the
source build at [434793408](https://github.com/CrabMods/modporter/commit/4347934085dd8b79ec7e189f4986c824445133a7).
The downloadable v0.5.8 package does not include this route.

### Custom dimensions

Use a disposable world. The bridge maps the three vanilla dimension IDs.
A nullable lookup of an unloaded world returns `null`. A direct request for
an unmapped ID fails before accessing a world. Legacy custom providers,
their chunk generators and separate saves still require native implementations.
Do not test on a live save.

### What was checked

We tested eleven 1.12.2 inputs and Concrete, a 1.12.1 prerequisite.
All twelve used fresh game sessions. The dedicated server placed blocks, saved and reopened the same world.
Of 1,198 registered block IDs, 1,191 placements persisted and 7 cleared
themselves. The probes recorded 148 living entities and 2,143 item registrations.
A separate client checked models, dispatched six inputs per project and saved
a screenshot. When a block item was available, the probe prepared a stone
support and an empty target, used the item and checked the resulting block.
Libraries without blocks have loading coverage only.

Each run used isolated game directories and per-input ForgeGradle coordinates.
The launcher checked the mapped mod descriptors before startup. The checks
cover selected interactions. They do not establish complete gameplay or full
Strict acceptance.

### Log review

The counts below refer to matching error lines across the initial server,
reopened server and client logs. The initial audit used the logs for the
linked baseline. A single defect can produce multiple lines.

| Check | [Baseline](https://github.com/CrabMods/modporter/blob/dcda1330db2ed2c5e62e1d27a5be5ae40eebcf84/docs/verification-0.5.9-forge1165.json) | Current source build |
| --- | ---: | ---: |
| OpenBlocks recipe parsing | 9 | 0 |
| The Betweenlands missing textures | 300 | 0 |
| WarpDrive invalid metadata | 57 | 0 |
| LookingGlass preinitialization failures | 2 | 0 |

The Betweenlands registered 246 generated sprites. Its custom dimension
remains unavailable. Recipe and loot table processing still produced errors.
OpenBlocks also logged block entity and texture errors. Davinci’s Vessels reported a
configuration initialization error with both the catalog dependencies
and the newly built dependencies. A prior Chocolate Quest Repoured run
crashed during client-side entity tracking. The latest runs completed,
but the crash has no verified fix.

We also reran MovingWorld, Davinci’s Vessels, OpenBlocks and Chocolate
Quest Repoured with dependencies built by the same tool. Those four
sessions are recorded separately and do not increase the project count.

### Mystcraft inputs

* **Unchanged source** at `9bc8ddc` failed compilation with 24 errors.
  The earlier run with 27 errors remains in the evidence history. No game
  session is attributed to the unchanged input.
* **Prepared source** restored parts of the author's earlier enum, block state
  and GUI contracts and corrected local state references in seven files.
  The build succeeded. The dedicated server stopped when the profiler
  requested an unmapped dimension (`-2147483648`). There is no reopen or
  client result for this input.

Neither Mystcraft input contributes to the successful totals. The report
records source and patch hashes separately. No third-party builds, worlds,
source archives or SDKs are distributed.
