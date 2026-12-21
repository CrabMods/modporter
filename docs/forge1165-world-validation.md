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

Eleven inputs use 1.12.2. Concrete uses 1.12.1 and is counted separately as a prerequisite.
The [observations](verification-0.5.9-forge1165.json) cover separate Windows
dedicated server and client launches. The server placed blocks in a test world,
saved and reopened it. The client checked models, dispatched six inputs per
project and recorded a screenshot. The item totals count registrations.
Across 1,198 registered block IDs, 1,191 placements were observed again
after reopening. Seven blocks cleared themselves. The server observed
148 living entities. The probes counted 2,143 registered items and
dispatched 72 client inputs across the twelve projects. The inputs
exercise the client once per project, without per-item coverage.
A library with no blocks has loading coverage only. No third-party builds,
worlds or SDKs are distributed.

All twelve cases used new conversions and existing verified builds and
game sessions. Reuse required an identical generated tree, matching
runtime payloads and ordered dependencies, and a recheck of the recorded
world, screenshots, inputs and logs. Error and warning counts are log lines,
including repeated messages and stack traces.

These are bounded observations. The probes do not establish warning-clean
logs or complete gameplay. LookingGlass initialization failures, missing textures, blockstate problems, recipe
errors and other diagnostics remain. In particular, check OpenBlocks recipes,
The Betweenlands resources and WarpDrive recipe metadata. Mystcraft converted, but the new project reported 27 Java compilation errors.
It has no native result.
