# Native placement component for the Forge 1.18.2 route

This is an opt-in **test mod**, never part of migrated output. It observes a complete
namespace containing exactly one same-key BlockItem and no other items, blocks or
entity types. It rejects additional content rather than truncating the inventory.
It does not accept a direct block write, a generated feature or a dedicated-server
trace as evidence of client placement.

## Build the observer

Use Python 3.11 or newer, JDK 17 and the named Forge 40.3.0 userdev SDK with official
Minecraft 1.18.2 mappings. The externally reviewed input lock is JSON:

- `schema` is `modporter.forge1182-named-probe.v1`.
- `jdk` maps `java`, `javac`, `modules` to the SHA-256 of the two executables and
  `lib/modules` of that installation.
- `classpath` is an ordered array of objects with `path` and `sha256`, SDK first,
  then its actual compile libraries. Relative paths resolve from the lock's parent.

Run from the repository root in a new work directory:

```
python scripts/build_forge1182_content_probe.py --java-home JDK17 --lock /work/named.json --output /work/observer.jar
```

The output is a named observer for the matching userdev launcher, **not** a production
SRG artifact. Install it separately alongside the unchanged named candidate and all
matching dependencies. Keep the generated input receipt, launch command, original
candidate evidence, ordered dependencies, verification inputs and raw logs privately.
No observer, SDK or third-party binary belongs inside the migrated mod.

## Integrated client

Use a new isolated game directory and a disposable, unpublished single-player
survival save named exactly `ModPorter1182Probe`. Never use a player's existing world.
Pass these JVM properties to the named client, replacing the example key:

```
-Dmodporter.probe.mode=integrated -Dmodporter.probe.item=example:stand
```

In the overworld, hold exactly two untagged copies in the main hand. Aim at the
exposed top face of a stone block with air above and no intervening entity. Remain
stationary without clicking or switching slots. After the crosshair is stable, the
observer invokes the normal client game mode's use-on path once. It requires the
local right-click and corresponding server use-on and entity placement events,
a real inventory decrement on each side, equal loaded block states at the same
position on both sides, and a block entity if required. Only after observation
does it remove the fixture block and replace the consumed stack. It checks the
original inventory and selected slot on both sides. Discard this test save after
archiving the evidence. Advancement, statistics and arbitrary mod side effects
are not rolled back; a failed run may leave the fixture in the disposable save.

Supply the independent source manifest fields `targetModId`, `expectedRegisteredItemIds`
and the SHA-256 values `candidateSHA256`, `observerSHA256`. Capture the actual
launcher console and in-game log as separate files. Then run:

```
python scripts/verify_forge1182_content.py --manifest /work/input.json --console /work/console.log --game /work/game/logs/latest.log --candidate /work/candidate.jar --observer /work/observer.jar --output /work/placement.json
```

This reader calls the repository's unchanged `verify_world_content.verify` and
adds placement-specific checks. Its receipt is only a content component. Keep
the full runtime and artifact binding checks, dimension visits and broader Strict
gates separate. A self-authored manifest and log strings are not trusted evidence.

## Separate dedicated diagnostic

In an isolated local named server with the same dependencies, set `level-name`
to `ModPorter1182Probe`, `server-ip=127.0.0.1`, `server-port=0`, `online-mode=true`,
disable status, RCON and query, and keep the player list empty. Use the same item
property and `-Dmodporter.probe.mode=dedicated -Dmodporter.probe.phase=create`.
The harness creates only two stone supports high above the terrain. A Forge
FakePlayer points at one using a real ray, exercises a canceled use and then a
successful use through ServerPlayerGameMode. Save, stop normally, then relaunch
the identical world with `-Dmodporter.probe.phase=reopen` and compare the loaded
state and block-entity data to the first run. `NATIVE_PLACE` remains a diagnostic
prefix even if both server runs succeed. The dedicated mode never emits the
integrated client's content pass.

## Limits

Any broader namespace, alternative placement effect, unpaired block, entity or
non-block item remains unsupported by this particular probe. Non-block items need
actual drops (or an independently verified replacement), a held observation,
and attack/use against air, a block and a living target. The standard verifier
is not relaxed. Neither a successful compilation nor the reader's synthetic
regression tests count as in-world observations.
