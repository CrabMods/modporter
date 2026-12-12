# Physical observation on Forge 1.16.5

These test-only sources have no migration special cases and do not belong in a migrated mod. They observe one live registry entry per **private, disposable survival session**. They are not a full-world validator, a dedicated-server launcher or an automated login. Use an owner-authorized client launcher and a test copy without personal worlds, public LAN, remote connections or unrelated mods. Leave production, launcher and acceptance policy unchanged.

## Build offline

Use Python 3.11+, a reviewed JDK 8 (tested with 8u514), and Forge 36.2.34 with MCP snapshot 20210309. The owner supplies the matching named Forge client projection, its member map, FART 0.1.17 and all libraries. Put the exact 22 files in one private folder under the names in `sdk.json`. Do not substitute installer, userdev, universal, or server jars for the named patched client. Keep the launcher JAR intact: the script uses only its classes during javac so an auxiliary manifest cannot add unpinned libraries. Source names, SDK hashes, ordered classpath, and expected class/resource hashes before and after SRG remapping are locked. No third-party files are bundled or fetched.

From this directory in PowerShell (the JDK hashes are from the owner's independent manifest):

```powershell
py -3.11 -B build.py --java $Java8 --javac $Javac8 --java-sha256 $TrustedJavaHash --javac-sha256 $TrustedJavacHash --sdk $SdkFolder --out $NewBuildDirectory
```

A new directory retains command lines, both raw logs, exits and the observer. A mismatch fails without emitting a reviewed observer. Use the resulting `observer.json` digest for this run, not another build's outer ZIP digest. Use only a reviewed candidate and its required dependencies. Put the unmodified candidate and the observer in a fresh private client profile's mods directory. Never copy the observer into production. Launch the actual Forge client with that profile and retain the complete console **and** the independently generated `logs/latest.log`. Do not copy, edit or concatenate logs. Do not put credentials in receipts. Retain an external owner record of candidate, dependencies, game/Forge/JDK and launcher fingerprints, the live registry inventory and the intended item or item-to-block association before the run.

## Observe a BlockItem

In the approved launcher supply the following **JVM** properties, replacing all brackets:

```text
-Dmodporter.probe.mode=integrated-disposable
-Dmodporter.probe.target=<modid>
-Dmodporter.probe.sha256=<candidate-sha256>
-Dmodporter.probe.observerSHA256=<observer-sha256>
-Dmodporter.probe.blockItem=<modid:item>
```

Use an unfocused setup phase to arrange a safe, bare stone or dirt support, ordinary survival placement permissions and an unobstructed air cell above. Enter the session with the item in the main hand, no offhand item, and focus on the upper face at normal reach. Do not hold or press a second key while the observer queues one use of the normal binding. This is a queued game input, not proof that a person physically clicked. It must go through the actual bound input event, the two real right-click events and a noncancelled server placement; it cannot write the target block directly. A replacement, multi-block placement, nonstandard consumption or changing state requires a separately reviewed contract. The observer checks the registry association, before states, matching survival consumption, and the full synchronized registry state after at least twelve server observations. Wait for the logged `MATCH` then exit normally.

## Observe an ordinary item

Use the same target and both hashes, replacing the mode with `integrated-disposable-item` and the blockItem property with `-Dmodporter.probe.item=<modid:item>`. This mode never synthesizes the six inputs. Equip the exact ordinary item in the main hand with an empty offhand. Use a private disposable world, safe inert targets, no other players. Wait for both HELD records. Manually perform each ordinary action once, waiting for the corresponding OBSERVED and for the swing to finish before continuing:

1. ATTACK_AIR: miss, empty air. The client has LeftClickEmpty; the server observes a new matching main-hand swing, not a fictitious server empty-hit event.
2. ATTACK_BLOCK: a targeted safe block.
3. ATTACK_ENTITY: a safe, non-player test entity.
4. USE_AIR: miss, empty air.
5. USE_ENTITY: a non-player interactable test subject.
6. USE_BLOCK: a targeted safe block.

Each input requires the real bound input event plus the matching client and server observations. Block coordinates or entity network ID and UUID must agree where applicable. Finally use the normal drop key once over solid ground and stay back. Do not substitute a command-spawned item. A genuine server toss and a live dropped item with matching UUID, network ID, item type and on-ground status on both peers are required. The current tick counters measure entity lifetime and client observations, not ten consecutive grounded ticks. Wait for GROUND_MATCH, then exit normally. Items whose behavior consumes or replaces the held item, cancels the toss, or intentionally uses a different drop need separate semantics; a blocked sample does not authorize skipping it.

## Read the native logs

The following command lines assume this directory and unmodified inputs. Obtain the reviewed verifier hash from the versioned checkout; a different reader is rejected. Do not redirect a failed command into a success receipt.

```powershell
$Common = @('--candidate', $Candidate, '--candidate-sha256', $CandidateSha, '--probe', $Observer, '--probe-sha256', $ObserverSha, '--console', $ConsoleLog, '--game', $LatestLog, '--verifier', '..\verify_world_content.py', '--verifier-sha256', '4143bb2210972b5e56f2b4710b7ebfaa20325a38034b6fb48ddf72fcd4df733a', '--namespace', $ModId, '--item', $RegisteredItem)
# Use only the applicable line for this session.
py -3.11 -B read_block.py @Common --block $ExpectedBlock
py -3.11 -B read_item.py @Common
```

The readers check installed-file identities, observer classes/resources, event ordering and consistency in the two raw logs, then invoke the unchanged shared `validate_sample` for the actual observed entry. They do not issue a full PASS, make unsigned logs tamper-proof or permit mixing sessions. Keep the originals in an owner-controlled location. A full result still needs complete independent registries, every item and living entity, the dedicated lane, game/world contracts, player restoration and any additional required gates. Keep the input world pristine and discard the working copy according to the owner's policy. Failure, absence of a display and lack of a real run are not positive observations.

## Aggregate review of real captures

Run the following from the repository root with Python 3.11+ in the trusted runner.
Use an exact checkout with original LF line endings and the native files.
Do not reconstruct log lines, use a
dedicated-server trace as a client log or mint an inventory from the target output.

```text
python -I -B scripts/forge1165_observation/verify_integrated.py --inventory INVENTORY --inventory-sha256 SOURCE_INVENTORY_SHA256 --capture CAPTURE --capture-sha256 CAPTURE_SHA256 --candidate-sha256 OUTPUT_JAR_SHA256
```

All three SHA-256 values come from independent runner-controlled records, not the
candidate project. Keep the readers and observation JAR outside that project. Use
hexadecimal lowercase digests. Do not point a runner at an untrusted manifest.
Each file reference contains only `file` (an ordinary relative path under the
capture manifest's directory, with forward slashes) and `sha256`. A log pair
contains only `console` and `game`, each a file reference. Evidence should be
immutable while auditing. Duplicate JSON keys, reused files, links and duplicate
captures fail closed.

The two JSON documents have exact schemas:

* Inventory, derived from independent source evidence: `targetModId`,
  `sourceSha256` (original JAR), `blocks` (item ID to placed block ID map),
  `items` (every non-placeable item ID), `mobs` (every living-entity ID), and
  `expectedRegisteredItemIds` (union of blocks' item IDs and other item IDs).
  Each list is sorted and unique. Use fully namespaced registry IDs.
* Capture: `schema` is `modporter.forge1165.observation.v1`; `inventorySha256`
  is the source inventory digest. `candidate`, `original` and `observer` are file
  references to the output JAR, original JAR and separate production observer.
  `integrated` is the complete integrated-client log pair, not a summary.
  `samples` is a list of additional native runs with exactly one row per
  registered item. Each row has `kind` (`BLOCK` or `ITEM`), `item` (the item
  ID), and `logs` (a separate log pair for this observer run).

The integrated run must already emit the repository's complete native dimension
and content events. The additional runs go through the unchanged, single-item
observation readers above. They do not generate or substitute for the central
events. Only single-mod JavaFML candidates are admitted. The gate checks the candidate's
namespace in its own metadata and compares the integrated live inventory against the external
inventory, verifies the exact placed block ID and requires the original output
binding in every scoped run. Use the same player UUID throughout. No omitted roles, substitute drops or caller-supplied
exceptions are admitted by this entry point. Empty item inventories are outside
this contract. A verified itemless mod should use the original Strict route, not this
supplementary item audit. Its dimension, registry and creature gates still apply.

This is an additional read-only check, **not** a launcher, full Strict command,
build, migration score, or evidence that a graphical run happened. Successful
output explicitly has `strict: false`. The capture must be issued and sealed by an independent runner that observed the
actual installed candidate in each session. Digests prevent accidental substitution;
they do not authenticate a self-reported or forged log. Missing captures or a failed reader mean
the observation gate has not passed.
