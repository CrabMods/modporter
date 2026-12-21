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

We used the [0.5.9 component archive](https://github.com/CrabMods/modporter/releases/tag/v0.5.9)
to convert a synthetic two-world project and verified the generated tree
against the standalone producer. The [verification record](verification-0.5.9-forge1165.json)
binds each run to its inputs, output, dependencies and game evidence.

### World and client checks

We ran twelve unchanged projects on Windows. Eleven use 1.12.2. Concrete,
a 1.12.1 prerequisite, is included once. We used the converted dependencies
from the same producer, in their recorded order. Each project received
a fresh server, a restart from its saved world, and a separate client.

| Observation | Result |
| --- | ---: |
| Registered blocks | 1,198 |
| Placements observed again after restart | 1,191 |
| Blocks that cleared themselves | 7 |
| Registered items | 2,143 |
| Living entities observed | 148 |
| Client input actions | 72 |

The client checked renderer and model availability and dispatched forward,
jump, sneak, inventory, attack and use. When the project had a block item,
we used it against a stone support with an empty target. A library with no
blocks has loading coverage only. Registration counts do not measure behavior.

| Earlier defect | Result in the tested scenarios |
| --- | --- |
| OpenBlocks | No recipe parsing or block entity load errors |
| The Betweenlands | 246 generated sprites, no missing texture, recipe or loot table errors |
| WarpDrive | No invalid item metadata errors |
| LookingGlass and Davinci’s Vessels | No lifecycle callback failures |
| Chocolate Quest Repoured | Tracking packets now require a server entity. The sampled client run completed. |

### Custom worlds

Legacy registrations with explicit provider classes now construct native
server worlds. Unmapped direct access fails before world lookup. A nullable
lookup of a world that is not loaded returns `null`. The three vanilla IDs
keep their native meanings.

The [isolation fixture](../backends/forge-1.12.2-to-forge-1.16.5/validation/DimensionProbe.java)
registers provider type 31 for dimensions 37 and 38. At the same non-zero
chunk coordinates, one dimension generates gold and the other diamond.
The test writes distinct blocks above those markers, reopens the save
and verifies both values and the unchanged overworld control. It checks
separate region files under `dimensions/migrationprobe/legacy/`.
Use `--dimension-fixture` on the smoke runner to build this input.
Run the resulting JAR with the paired world harness and mod ID
`migrationprobe` to check both launches.

### Mystcraft

We kept this input outside the twelve-project totals.

- The original source at `9bc8ddc` fails compilation with 24 errors including
  a duplicate field and undeclared variables. No native run is attributed
  to that source.
- A separate input restored the author's earlier enum, state and page-provider
  definitions and corrected local state references. Seven input files changed.
  The report includes the source revision, reference commits and patch digest.
- The prepared build loaded with LookingGlass, created the custom profiling
  world at ID `-2147483648`, populated 12 chunks on the first run
  and 22 after reopening. The client rendered 91 banner layers and
  91 shield layers. This sample does not establish that the full in-game
  profiling campaign completed.

### Limits

The route is experimental. Use disposable worlds. Travel between dimensions
with remote clients, every individual feature, complete rendering parity
and migration of existing player saves remain unverified.

The report counts log lines separately from test outcomes. The dedicated
flat-world setup logs a registry-operations diagnostic. Chocolate Quest
Repoured requests three default directories absent from the original
resource tree. WarpDrive logs an asteroid structure group and block
resistance blacklist entries. Review those settings before testing related
features. The suite does not claim a warning-free game or full Strict
acceptance. No third-party inputs or outputs are included in the download.
