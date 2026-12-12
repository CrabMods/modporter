# Forge 1.19.2: checking an actual client block placement

This is a test-only observation for Forge **43.5.0** on Java 17, not a full
Strict result. It does not port a mod, replace a dedicated-server run, start a
client for you, approve a game licence, or establish the provenance of a
launcher. It never edits an existing game directory or profile.

Use this narrowly when all items in the target namespace are ordinary block
items and the corresponding block registry contains exactly those identifiers.
The observer refuses to report pass if the namespace contains another item,
an entity, or a non-one-to-one block identity, or if the runtime adds a
dimension. Other items require actual drop, ground, held and six-input
observations; creatures and custom dimensions need their own live checks.
A refusal must not be fixed by removing part of the mod.

## Build the observer separately

The test mod belongs in an isolated client trial only. Do not shade it into the
candidate, include it in a production pack, or place it in a normal game.
The observer is not part of the application's source sets.

The builder uses a previously verified Linux ForgeGradle named SDK and JDK 17.
In `src/test/resources/benchmark-process/forge1192-block` the ordered names and
SHA-256 digests in `compile-lock.json` are the complete compilation classpath
(including the Linux native JARs in this SDK, not Windows launch dependencies).
Use your local ForgeGradle 5.1.77 workspace with official 1.19.2 mappings,
Forge 1.19.2-43.5.0, and its actual `createMcpToSrg/output.tsrg`.
The shaded SpecialSource 1.11.0 tool and mappings must match the fixed SHA-256s
in `build.py`. Supply a private JSON file with absolute paths for `java`,
`javac`, `specialSource`, `mcpToSrg` and an ordered `classpath` array.
Do not commit machine paths. Run from the source checkout:

~~~sh
python3.11 src/test/resources/benchmark-process/forge1192-block/build.py sdk-local.json new-output
~~~

The builder captures pre/post inputs and raw diagnostics, compiles with
annotation processing off and warnings fatal, and remaps the observer with
SpecialSource's live lookup. Only the archive timestamps and entry attributes
are normalized for the final `modporter-block-gate-43.5.0.jar`; each mapped
byte and resource is compared to the raw output. Use that final JAR on the
Windows client. Recompilation on the client is not required.

## Isolated Windows input

Use an owner-approved, signed-in, normal Forge 43.5.0 installation with
working vanilla assets. Start from a **disposable** pristine local Survival
superflat save with no bonus chest, no custom datapacks or added dimensions,
no other players, and no open GUI. Put the player on level unobstructed
ground with empty inventory, zero movement, main hand free, at least two
clear spaces looking south, and a normal bound use key. Close the world and
client. Use a short local path. Never supply a personal save or a whole
game home. Keep the source, JARs, fixture and writable evidence tree separate.

An independent reviewer must establish every expected item from the source,
and the candidate, observer and complete runtime dependency digests. A
manifest shape follows. Replace every example string with an actual reviewed
value. Only a world-content test is bound by this manifest.

~~~json
{
  "minecraft": "1.19.2", "forge": "43.5.0",
  "targetModId": "example",
  "expectedRegisteredItemIds": ["example:slate"],
  "candidateFile": "candidate.jar", "candidateSha256": "64 lowercase hex characters",
  "observerFile": "modporter-block-gate-43.5.0.jar", "observerSha256": "64 lowercase hex characters",
  "dependencies": [{"file": "required.jar", "sha256": "64 lowercase hex characters"}]
}
~~~

Pin the **actual JDK selected for that new profile**. The observer hashes its
running Java 17 module image and checks it, not just the launcher's label.
From the checkout, for example:

~~~powershell
$javaHome = Read-Host 'Full path of the Java 17 runtime selected for the disposable profile'
$sha = (Get-FileHash -Algorithm SHA256 (Join-Path $javaHome 'lib/modules')).Hash.ToLowerInvariant()
@{javaMajor=17;modulesSha256=$sha} | ConvertTo-Json | Set-Content -Encoding UTF8 -NoClobber runtime-lock.json
$argsForTrial = @('--manifest', 'manifest.json', '--jars', 'jars', '--source', 'source',
                  '--world', 'clean-world', '--runtime-lock', 'runtime-lock.json', '--evidence', 'evidence')
py -3.11 scripts/forge1192_block_gate.py prepare @argsForTrial
~~~

Preparation creates a new content-addressed folder and prints the path to
`launch.json`. An existing folder is never used to launch a new run.
For the real, separately approved run:

1. In the official launcher create a **new** Forge 43.5.0 installation.
   Set Game Directory to exactly `gameDirectory` in the printed JSON and
   select the JDK pinned above. Append every entry of `jvmArguments` to that
   installation's JVM options as one argument each (quote the entire argument
   when it contains spaces). Keep the launcher's own required options. Do not
   copy access tokens, authentication files, or a process command line.
2. Capture the original game console independently from the game log, using
   the launcher's output capture or an approved local runner. Use the game
   process's original UTF-8 output without hand-adding markers. Keep raw logs
   private. Close other clients, launch this installation once, leave the
   window focused, and do not press controls. At the title screen the probe
   opens only the staged world. A start marker prevents another attempt on
   the same instance. A prompt, crash or refusal is not a pass.
3. Wait for normal shutdown. Preserve the console as `console.log` beside
   `launch.json`. The game must itself write `game/logs/latest.log`. Do
   not duplicate one log to manufacture the other. Run:

~~~powershell
py -3.11 scripts/forge1192_block_gate.py verify @argsForTrial
~~~

## Evidence boundaries

The client uses a real local player and the normal queued use key only after
the crosshair and live pick agree on an existing, unobstructed support face.
It neither constructs a hit nor places the subject by command. Two real
right-click events, one authoritative place event, survival inventory
decrement, matching loaded state and tile identity, at least ten server ticks
and five stable client observations are required. The observer then removes
only the checked block and verifies restoration of air, the empty inventory,
position, rotation and spawning setting. The disposable world is not a
general reversible snapshot: mod side effects can remain.

The log checker requires the launch nonce, candidate digest, whole installed
JAR set, observer, JDK and the same player. It calls the existing dimension
and world-content verifiers, then checks both independent observations and
the placement-specific invariants. Unrelated warnings/errors still require
a separate audit and are reported with line numbers. The output never marks
Strict or a runtime lease as passed. A full run must also satisfy the
owner's `Invoke-ModporterRuntimeSession.ps1` process isolation/receipt
policy, any required external controls, error audit and independent
dedicated-server evidence. Do not supply an arbitrary wrapper process as
proof of a game launch.

The owner controls the input lock, executable, account and evidence roots;
logs and hashes are not a signature against someone who can rewrite those
roots. A matching completed preparation rechecks both logs and the sealed
receipt, not the game. A changed input, including the observer, fixture,
source, mods, JDK or verifiers, invalidates that cache. Preserve a failed
trial; only a separately authorized changed trial belongs in a new root.

Parser and staging checks (synthetic fixtures only):

~~~sh
python3.11 -m unittest discover -s scripts/tests -p 'test_forge1192_*.py'
~~~
