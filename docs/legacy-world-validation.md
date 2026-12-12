# Native world checks for Forge 1.8.9

A full result requires separate evidence from an isolated dedicated server and a native client with an integrated server. A build, a successful login, an inventory screenshot or a previously saved result without both world contracts cannot earn a full pass.

## Choosing a migration rule

Check the source contract first. Preserve the player-visible result, save data, network format, item identity and integration callbacks. Where the target exposes the same behavior through its native API, prefer that API. For example, a registry that no longer exposes named custom stacks may still publish their names and factories on its variant enum. Use those factories to retain the original metadata.

When target APIs cannot express a legacy behavior, keep the smallest reusable adapter and verify the result independently. Record the observable differences when an exact correspondence is unavailable. A game action that the original item intentionally refuses is a valid observation. Missing dispatch, discarded logic and crashes still fail.

When a published dependency itself fails an independently reproduced protocol check, keep its exact release and source hashes. Rebuild the complete matching source with the verified rule and its own access transformers. Compare the archive inventory, test the unmodified dependency as a negative control, verify compressed and uncompressed round trips, and retry the same native interaction with identical candidate bytes. Record and bind the rebuilt dependency separately. A private rebuild does not authorize distribution of a third-party artifact.

## What the client checks

The test mod verifies the loaded candidate hash, enumerates its live registry including items outside creative tabs, and captures the initial player state. Every registered block item must place a matching block through normal game use. The integrated server and client must agree on the block state. A client-only placement may require an extra use on still water. An optional text fixture is served through a private in-memory AWT clipboard inside the test process. The probe records the fixture bytes in its build inventory.

For each remaining item the probe checks a real dropped stack, an equipped stack and six inputs. It aims the player, waits for the game’s own hit test and queues the actual attack or use key. An observer at the native client entry points records the held item and hit kind on dispatch. Both keys must reach air, a block and a living target in order. The item itself may decline the action. The probe cannot infer a successful gameplay outcome from a key press.

Registered living entities must spawn and remain alive for multiple ticks. Forge 1.8.9 uses network entity IDs for tracking. The probe checks the tracked ID and class, and records the server UUID. It restores the player, inventory, replacement blocks and air volume, checks both sides after the inventory preview, then disconnects. Non-vanilla dimension IDs fail closed until a visit adapter can prove traversal, active chunks, encounter requirements and return.

## A drop that becomes a block

The default rule requires a grounded item. The shared verifier also permits the same physical replacement observed in an independent run of the original mod. The caller supplies a separate trusted manifest with the original artifact, source inventory and two matching native logs. A claim in a target log alone is insufficient.

The source server must reject the spawn, create a non-air block storing that exact stack and retain it for at least ten server ticks. The target must reproduce that block for the same item, show it on the client, check the stored stack on the server, and record its actual position and server ticks. Positions can differ. The held stack, all six interaction observations, cleanup and second log are still required. A canceled spawn without a verified replacement fails.

## Replaying the checks

Use a disposable directory and the route’s pinned Forge SDK, MCP-to-SRG mappings, ForgeGradle and matching libraries. Keep test mods outside all distributable artifacts. Build the client probe with JDK 8.

```sh
python scripts/build_legacy_world_probe.py --role client --java-home "$JAVA8_HOME" \
  --sdk "$TARGET_SDK" --srg "$TARGET_MCP_SRG" --libraries "$GAME_LIBS" \
  --forgegradle "$FORGEGRADLE" --output "$WORK/probe.jar"
```

Add `--text-input` only for a controlled fixture. Use `--role source-server` and the source SDK and mappings for an original drop trial. The source server probe takes `modporter.drop.item` and `modporter.drop.sourceSha256` JVM properties. Keep the complete source artifact, fixture, build receipt, process result, console log and FML game log.

Run the native client with the candidate, its runtime dependencies and the probe. Set the JVM properties `modporter.probe.target`, `modporter.probe.sha256` and `modporter.probe.root`. Read back a completed client run using the shared world and dimension validators.

```sh
python scripts/verify_legacy_world.py --runtime "$CLIENT_RUN" --source "$ORIGINAL" \
  --candidate "$CANDIDATE" --probe "$WORK/probe.jar" --namespace "$MOD_ID" \
  --output "$WORK/world-checks.json"
java -Djava.awt.headless=true scripts/VerifyLegacyClientImage.java "$CLIENT_RUN/screenshots/windows-client.png"
```

Use JDK 17 for the image check. The client run must include the actual installed JARs, captured logs, inventory screenshot, level data and parent process result. The optional `--reference-manifest` is supplied by the runner. Its `sourceDropTrials` maps each affected item ID to the pinned original SHA-256 and file/digest records for the original JAR, source archive, source probe, process result, console and game logs. The source archive’s Java inventory must match the unconverted input. Every additional proof must be consumed. World readback alone does not authorize release.
