# Forge 1.16.5 to 1.18.2 migration and validation

The experimental route migrates Java sources, resources and ForgeGradle
projects. Work on a copy and keep the output outside the source tree.
The generated project targets Forge 40.3.0, Java 17 and Gradle 8.8.

## First run with the component ZIP

Use the [current release](../README.md#quick-start) with Java 21, Python 3.11+, JDK 8 and JDK 17.
Extract it into `./modporter-cli`. Start online with a copy of your source project.
On Windows use `.\modporter-cli\modporter.cmd` in PowerShell.

~~~sh
./modporter-cli/modporter port --src ./original --out ./converted --from forge@1.16.5 --to forge@1.18.2 --experimental --report ./report.md
~~~

The launcher prepares the development SDKs and verifies the cache. You can also
run `./modporter-cli/modporter sdk --from forge@1.16.5 --to forge@1.18.2` before going offline.
Keep the output outside the original project. Check the report before building.

## Optional custom classpath

Use these developer steps only for a custom SDK pair. The standard ZIP launcher handles the base SDKs automatically.

Use the named development JARs for Forge 1.16.5-36.2.42 with MCP snapshot
`20210309-1.16.5` and Forge 1.18.2-40.3.0 with official mappings. Keep both
JARs and their ordered classpaths under the directory containing `sdk.json`.
Supply one `--source-classpath` or `--target-classpath` flag per required
library. Replace the example paths with your own files.

~~~sh
python -B scripts/prepare_forge1182_sdk.py \
  --source ./sdk/from/forge-named.jar --target ./sdk/to/forge-named.jar \
  --source-classpath ./sdk/from/library.jar --target-classpath ./sdk/to/library.jar \
  --output ./sdk/sdk.json
~~~

## What the checks cover

The [0.5.8 results](strict-0.5.8-forge1182.json) cover ten upstream inputs.
Chinese Workshop and YUNG's Better Portals target 1.16.5 with build files
pinned to 1.16.3 and 1.16.4 respectively. Specify the source platform
explicitly. The Open Terrain Generator case uses its Forge subproject.

The [case driver](../scripts/forge1182_case_stage.py) verifies conversion,
build and runtime separately. The build records a reobfuscated production
JAR and the mapped userdev JAR used for the game session. A client joins a
dedicated server in a disposable world. The checks compare content counts
and exercise item inputs. The server then reopens the same world to check
persistence. The input total counts six probe actions per tested item.
RandomPatches has lifecycle coverage only. These checks leave individual
patch effects, terrain generation and extended multiplayer play unverified.

For local validation, `MODPORTER_FORGE1182_ROOT` locates the development
workspace under `sdk/ws-1182` and the Gradle cache under
`sdk/gradle-home-1182`. Use an isolated development profile with the
required runtime dependencies. See the [runner](../scripts/run_forge1182_world.py)
for project, artifact and dependency options. Recheck an existing run with
`python -B scripts/verify_forge1182_world.py --run-dir ./run --repo .`.
Keep worlds, screenshots and logs local.

## Dependency diagnostics

In a control without Transport, the same dependency set reported an
Immersive Engineering texture reference and a JEI ingredient removal for
Quark. A control for Atum 2 also reproduced a The One Probe configuration
event. Some development class probes log distribution checks during server
startup. The verifier rejects uncaught load failures and errors parsing
target recipes or loot resources. Check your own dependency versions and
play scenarios before sharing a build.
