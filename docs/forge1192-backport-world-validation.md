# Forge 1.20.1 to Forge 1.19.2

This experimental route converts a Java source project from Forge 47.4.0
to 43.5.0. It uses Mojang mappings, Java 17, Gradle 8.8 and ForgeGradle 6.0.54.
Work on a copy. The route does not convert compiled mods or existing saves.

## First run with the component ZIP

Use the [current release](../README.md#quick-start) with Java 21, Python 3.11+ and JDK 17.
Extract it into `./modporter-cli`. Start online with a copy of your source project.
On Windows use `.\modporter-cli\modporter.cmd` in PowerShell.

~~~sh
./modporter-cli/modporter port --src ./original --out ./converted --from forge@1.20.1 --to forge@1.19.2 --experimental --report ./report.md
~~~

The launcher prepares the development SDKs and verifies the cache. You can also
run `./modporter-cli/modporter sdk --from forge@1.20.1 --to forge@1.19.2` before going offline.
Keep the output outside the original project. Check the report before building.

## Optional custom classpath

Use these developer steps only for a custom SDK pair. The standard ZIP launcher handles the base SDKs automatically.

Use a checkout of the same ModPorter version as the component ZIP.
From the checkout, run the following command with Python 3.12 and the
path to a JDK 17 installation. Choose a new working directory outside the mod.

~~~sh
python -B scripts/prepare_forge1192_backport_sdk.py --work-root /path/to/work --jdk-home /path/to/jdk17
~~~

The first run downloads the two Forge development kits and resolves their
libraries. Keep the generated SDK lock beside its bundle. Extract the component
ZIP and run the launcher from that directory with Java 21 on PATH. On Windows
use `.\modporter.cmd`.

Review the report before building the converted project with its Gradle
wrapper and JDK 17. Check each third-party dependency against the target
version. Test in an isolated world before using any existing save.

## Verification scope

The native inputs that built and passed the paired client and dedicated
server checks were Construction Wand and Hot Bath. Mysterious Mountain Lib
passed separately as a prerequisite. The checks cover registered content,
interactions and persistence after server restart. They do not establish
complete gameplay parity or compatibility with arbitrary modpacks.

Eight inputs required features with no verified lossless mapping in this
route. Those conversions stopped before building. Examples include recipes
using cherry planks or smithing templates and references to the cherry grove
biome. The pinned WorldEdit project declares Minecraft 1.20 and is outside
the 1.20.1 source scope. None of these nine inputs counts as a successful port.

Four additional checks started with actual outputs from the Forge 1.19.2
to 1.20.1 route. They covered Astikor Carts, Fog Looks Good Now,
Low Tech Crafting and Telepads. Construction Wand also ran in the opposite
round trip. Each step used a separate command and the appropriate SDK lock.

The [diagnostic policy](BENCHMARKING.md#strict-runtime-diagnostics-for-every-migration-route)
separates verified pre-existing conditions from new or unexplained failures.
Hot Bath retained its original missing model and resource diagnostics.
Mysterious Mountain Lib retained a missing sound reference. No applicable
upstream GameTests were found in the buildable examples.
