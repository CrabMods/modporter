# Forge 1.19.2 → Forge 1.20.1

Use this experimental step on a source copy. It converts a Forge project to
Forge 47.4.0 on Java 17 with Gradle 8.8. It does not install mods or upgrade saves.

## First run with the component ZIP

Use the [current release](../README.md#quick-start) with Java 21, Python 3.11+ and JDK 17.
Extract it into `./modporter-cli`. Start online with a copy of your source project.
On Windows use `.\modporter-cli\modporter.cmd` in PowerShell.

~~~sh
./modporter-cli/modporter port --src ./original --out ./converted --from forge@1.19.2 --to forge@1.20.1 --experimental --report ./report.md
~~~

The launcher prepares the development SDKs and verifies the cache. You can also
run `./modporter-cli/modporter sdk --from forge@1.19.2 --to forge@1.20.1` before going offline.
Keep the output outside the original project. Check the report before building.

## Optional custom classpath

Use these developer steps only for a custom SDK pair. The standard ZIP launcher handles the base SDKs automatically.

Use the scripts from the same tag as the downloaded CLI. Supply a JDK 17
home and an empty working directory outside your source tree. The first
command downloads and verifies the two Forge MDKs, resolves named development
classes and writes a local SDK lock. Run the second command from the extracted
component ZIP directory, adjusting the paths for your workspace.

~~~sh
python -B scripts/prepare_forge1201_sdk.py --work-root /path/to/work --jdk-home /path/to/jdk17
~~~

Use .\modporter.cmd on Windows. Keep the lock with its bundle. For external
integrations supply a reviewed local dependency catalog with --port-catalog.
Compile the output with its wrapper before testing it in a disposable world.

## Verification scope

The paired probe starts an isolated dedicated server, joins from a client,
records loaded content and a screenshot, and reopens the saved world. It
checks registered content and persistence, with client-only projects loaded
on the client. It does not prove gameplay parity or compatibility with real
saves. No third-party projects, SDKs or saves are included in the download.

The resource pass updates alternative loot conditions, separate-perspective
models and embedded data packs. Direct weather commands keep positive
durations in seconds. A zero duration selects the target game's weather cycle,
whose timing can differ from the old command. Review converted functions
if exact timing matters.

### 0.5.10 observations

[Per-project evidence](verification-0.5.10-forge1201.json) covers 16 upstream
projects. The probes observed 284 placed blocks, 145 block entities, 939
item stacks and 81 entity checks. They checked all 284 placed blocks on
reopen. Counts sum the observations in individual projects. They do not
measure unique content or the number of GameTests.

On Windows, the packaged launcher under Java 17 reproduced the same Greek
Fantasy output tree as the standalone JAR. The report records the ZIP
checksum and the output digest.

Seven projects ran again for this release. Nine retained earlier observations.
The nativeCheck field distinguishes those groups. The verification field
separately records reuse across producer hashes, including equivalent
outputs from the local candidate and the CI package.

The release producer must reproduce the tested project trees. The runtime
comparison checks the production JAR payload, the development JAR actually
loaded, ordered dependency payloads, runtime and scenario. The evidence
lists the producer used at test time separately. The projects use the
pinned integrations in the dependency catalog. These checks do not install
all sixteen projects together or replace each pinned input with a new build.

- Telepads used the placement callback after the client joined. The block
  entity retained its overworld dimension on reload. Naming and teleport
  behavior were outside this check.
- Greek Fantasy loaded its leaf loot tables and weather functions. The
  four affected Dungeons Mobs item models loaded with the target Forge
  perspective loader.
- Controllable joined after the initial menu finished loading. Its probe
  did not exercise physical gamepad input. Fog Looks Good Now was checked
  as a client-only mod. Library and client projects may register no blocks
  or items.

### Remaining diagnostics

Dungeons Mobs has three animation tracks with a bare minus sign as a Molang
expression in the original JSON. The Vindicator left walk and run and Squall
Golem activation tracks still fail to parse. The converter leaves the source
values unchanged. These tracks are outside the passing observations.

The game ignores an uppercase sound license filename in MrCrayfish’s Gun Mod.
The One Probe reports a configuration change when RPG Gods loads. The report
lists these diagnostics separately from failed loading and persistence checks.
