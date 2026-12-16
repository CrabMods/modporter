# Forge 1.16.5 to 1.18.2 migration and validation

The experimental route migrates Java sources, resources and ForgeGradle
projects. Work on a copy and keep the output outside the source tree.
The generated project targets Forge 40.3.0, Java 17 and Gradle 8.8.

## Prepare the SDK lock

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

To create a baseline lock from a clean checkout, set `MODPORTER_JAVA_17_HOME`
and `MODPORTER_JAVA_21_HOME` to your JDK directories. Make JDK 8 available
to Gradle for the 1.16.5 SDK merge step. If toolchain discovery is disabled,
include its directory in `org.gradle.java.installations.paths`.
Run the example below in a new work directory. With `MODPORTER_FORGE1182_SDK_LOCK` unset,
the runner downloads both development classpaths, writes
`./smoke/sdk/sdk.json`, converts a small fixture and builds it. Setting
that variable to an existing lock skips SDK preparation. The first build
needs network access. Project dependencies may require additional entries.

The verification runner requires the standalone producer JAR, supplied here
as `$MODPORTER_JAR`. For ordinary migration, extract the [component ZIP](../README.md#quick-start)
into `./modporter-cli` and use its launcher.

~~~sh
python -B backends/forge-1.16.5-to-forge-1.18.2/validation/smoke_runner.py \
  --route forge-1.16.5-to-forge-1.18.2 --jar "$MODPORTER_JAR" \
  --work ./smoke --result ./smoke/result.json
~~~

## Migrate a project

~~~sh
./modporter-cli/modporter port --experimental --offline \
  --from forge@1.16.5 --to forge@1.18.2 --sdk-lock ./sdk/sdk.json \
  --src ./original --out ./converted --report ./report.md
~~~

Review the report and check for errors and skipped rules. Use the generated
wrapper with Java 17 to build the output. The offline switch applies to the
conversion. Gradle needs access to the project's dependencies.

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
