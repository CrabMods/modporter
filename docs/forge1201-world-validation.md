# Forge 1.19.2 → Forge 1.20.1

Use this experimental step on a source copy. It converts a Forge project to
Forge 47.4.0 on Java 17 with Gradle 8.8. It does not install mods or upgrade saves.

## Prepare a lock

Use the scripts from the same tag as the downloaded CLI. Supply a JDK 17
home and an empty working directory outside your source tree. The first
command downloads and verifies the two Forge MDKs, resolves named development
classes and writes a local SDK lock. Run the second command from the extracted
component ZIP directory, adjusting the paths for your workspace.

~~~sh
python -B scripts/prepare_forge1201_sdk.py --work-root /path/to/work --jdk-home /path/to/jdk17
./modporter port --from forge@1.19.2 --to forge@1.20.1 --experimental --offline \
  --sdk-lock /path/to/work/sdk/sdk-lock.json --src /path/to/original \
  --out /path/to/converted --report /path/to/report.md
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
