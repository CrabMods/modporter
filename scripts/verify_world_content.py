"""Read back the item and living entity inventory from the native client and integrated server."""
import hashlib
import json
from pathlib import Path
import re
import uuid

INPUTS = ["ATTACK_AIR", "ATTACK_BLOCK", "ATTACK_ENTITY", "USE_AIR", "USE_ENTITY", "USE_BLOCK"]
MARKER = re.compile(r"\[ModPorterContent\] (BEGIN|CHECK|OK|RESTORED|PASS) (.+)$")
ERROR = re.compile(r"(?i)(?:[ /\[](ERROR|FATAL|SEVERE)(?:\]|:|\s)|Exception in thread|Ticking entity|^Caused by: "
                   r"|Failed to create screen for menu type:)")
ID = re.compile(r"[a-z0-9_.-]+:[a-z0-9_./-]+")
ANSI = re.compile(r"\x1b\[[0-9;]*m")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def validate_inventory(inventory, namespace):
    require(isinstance(inventory, dict) and set(inventory) == {"BLOCK", "ITEM", "MOB"},
            "Missing live block, item or creature registry inventory")
    for kind, ids in inventory.items():
        require(isinstance(ids, list) and all(isinstance(key, str) and ID.fullmatch(key)
                and key.partition(":")[0] == namespace for key in ids) and ids == sorted(set(ids)),
                f"Bad live {kind} inventory")
    require(not set(inventory["ITEM"]).intersection(inventory["BLOCK"]), "An item has two placement classifications")


def _position(value):
    return isinstance(value, list) and len(value) == 3 and all(type(n) is int for n in value)


def _source_observation(path, item, digest):
    """Read an independent source run. Target-side claims cannot supply the baseline."""
    start = False
    result = None
    for raw in path.read_text(encoding="utf-8-sig", errors="strict").splitlines():
        line = ANSI.sub("", raw).rstrip()
        if start and result is None:
            require(not ERROR.search(line), f"Error during original drop: {item}")
        if "[ModPorterDrop] " not in line:
            continue
        action, _, payload = line.split("[ModPorterDrop] ", 1)[1].partition(" ")
        if action == "BEGIN":
            require(not start and payload == f"{item} {digest}", f"Wrong original item or artifact: {item}")
            start = True
        else:
            require(start and result is None and action == "PASS", f"Invalid original drop trace: {item}")
            result = json.loads(payload)
    require(isinstance(result, dict) and result.get("item") == item and result.get("sourceSha256") == digest,
            f"No bound original drop: {item}")
    require(result.get("dropCancelled") is True and result.get("storedStack") is True and
            _position(result.get("position")) and type(result.get("serverTicks")) is int and
            result["serverTicks"] >= 10, f"Source did not retain the physical replacement: {item}")
    block = result.get("block")
    require(isinstance(block, str) and ID.fullmatch(block) and block != "minecraft:air",
            f"No original replacement block: {item}")
    uuid.UUID(str(result.get("uuid")))
    return result


def source_drops(manifest):
    """Only accept externally pinned trials supplied by the runner, never a path from a game log."""
    trials = (manifest or {}).get("sourceDropTrials", {})
    require(isinstance(trials, dict), "Invalid source drop trial manifest")
    checked = {}
    for item, trial in trials.items():
        require(isinstance(trial, dict) and ID.fullmatch(item), "Malformed source drop binding")
        digest = trial.get("sourceSha256")
        require(isinstance(digest, str) and re.fullmatch("[0-9a-f]{64}", digest), "Missing original artifact digest")
        def bound(name):
            entry = trial.get(name)
            require(isinstance(entry, dict) and isinstance(entry.get("file"), str), f"Missing {name} for {item}")
            path = Path(entry["file"]).resolve(strict=True)
            require(hashlib.sha256(path.read_bytes()).hexdigest() == entry.get("sha256"), f"Changed {name} for {item}")
            return path
        bound("original")
        require(trial["original"]["sha256"] == digest, "Original drop artifact differs from the release pin")
        result = json.loads(bound("result").read_bytes())
        require(type(result.get("exit")) is int and result["exit"] == 0 and result.get("item") == item
                and result.get("sourceSha256") == digest, "Source trial failed or belongs to another input")
        bound("probe")
        require(result.get("probeSha256") == trial["probe"]["sha256"], "Source probe changed")
        console, game = bound("console"), bound("game")
        require(not console.samefile(game) and result.get("serverLog") == trial["console"]["sha256"],
                "Both independent original logs are required")
        for log in (console, game):
            inventories = [line.split("[ModPorterSourceItems] ", 1)[1] for line in
                           log.read_text(encoding="utf-8-sig", errors="strict").splitlines()
                           if "[ModPorterSourceItems] " in line]
            require(len(inventories) == 1, "Missing unambiguous source inventory")
            sha, _, encoded = inventories[0].partition(" ")
            inventory = json.loads(encoded)
            require(sha == digest and item in inventory and inventory == sorted(set(inventory)) and
                    inventory == sorted(manifest["expectedRegisteredItemIds"]), "Source inventory not bound to this trial")
        original = _source_observation(console, item, digest)
        require(_source_observation(game, item, digest) == original, "Original drop logs disagree")
        checked[item] = original
    return checked


def validate_sample(key, sample, originals=None, canceled_drops=None, self_clearing=None, self_despawning=None, unplaceable_blocks=None):
    require(isinstance(sample, dict) and sample.get("clientLoaded") is True, f"Client did not load {key}")
    if key.startswith("BLOCK/"):
        block_id = key.split("/", 1)[1]
        if sample.get("unplaceable") is True:
            require(block_id in (unplaceable_blocks or ()),
                    f"Unexpected unplaceable block without manifest binding: {key}")
            require(sample.get("expected") == block_id and "placed" not in sample,
                    f"Invalid unplaceable block observation: {key}")
            return
        require("unplaceable" not in sample, f"Invalid unplaceable flag on placed block: {key}")
        block = sample.get("placed")
        require(isinstance(block, str) and ID.fullmatch(block) and block != "minecraft:air",
                f"Missing actual placement of {key}")
    else:
        uuid.UUID(str(sample.get("uuid")))
        require(type(sample.get("serverTicks")) is int and sample["serverTicks"] > 0,
                f"Missing server ticks for {key}")
        if key.startswith("ITEM/"):
            if sample.get("selfCleared") is True:
                item = key.split("/", 1)[1]
                require(item in (self_clearing or ()), f"Unexpected self-clearing item without manifest binding: {key}")
                require(sample.get("held") is False and sample.get("inputs") == [] and sample.get("serverTicks") >= 10,
                        f"Invalid self-clearing observation: {key}")
                if sample.get("dropCancelled") is True and "replacement" not in sample:
                    require(item in (canceled_drops or ()) and sample.get("onGround") is False,
                            f"Invalid self-clearing canceled drop: {key}")
                else:
                    require(sample.get("onGround") is True, f"Missing onGround observation for {key}")
                return
            if "floorContact" in sample:
                require(sample["floorContact"] == "NATIVE_MOVE_NO_DISPLACEMENT" and sample.get("onGround") is True
                        and "replacement" not in sample and "dropType" not in sample,
                        f"Invalid stationary drop collision evidence for {key}")
            require(sample.get("inputs") == INPUTS, f"Missing or repeated interaction targets for {key}")
            require(sample.get("held") is True, f"Missing held observation for {key}")
            if sample.get("dropCancelled") is True and "replacement" not in sample:
                item = key.split("/", 1)[1]
                require(item in (canceled_drops or ()), f"Unexpected canceled drop without manifest binding: {key}")
                require(sample.get("onGround") is False and sample.get("serverTicks") >= 10,
                        f"Invalid canceled drop observation: {key}")
                return
            if "replacement" not in sample:
                require(sample.get("onGround") is True, f"Missing onGround observation for {key}")
                return
            item = key.split("/", 1)[1]
            source = (originals or {}).get(item)
            require(source is not None, f"Missing independently verified original drop for {key}")
            replacement = sample["replacement"]
            require(sample.get("onGround") is False and isinstance(replacement, dict) and
                    replacement.get("item") == item and replacement.get("block") == source["block"] and
                    replacement.get("clientLoaded") is True and replacement.get("storedStack") is True and
                    replacement.get("dropCancelled") is True and _position(replacement.get("position")) and
                    sample["serverTicks"] >= 10 and sample["uuid"] != source["uuid"],
                    f"Target did not reproduce the original drop replacement for {key}")
        elif sample.get("selfDespawned") is True:
            mob = key.split("/", 1)[1]
            require(mob in (self_despawning or ()), f"Unexpected self-despawning mob without manifest binding: {key}")
            require(sample.get("serverTicks") >= 10, f"Invalid self-despawning observation: {key}")


def inherited(number, line, reviewed):
    # Fatal lines and runtime exceptions cannot be downgraded to resource diagnostics.
    return (number in reviewed and re.search(r"/(?:WARN|ERROR)\]", line) is not None
            and not re.search(r"(?i)(?:Exception in thread|Ticking entity|/FATAL\]|Encountered an unexpected exception"
                              r"|Failed to create screen for menu type:|\[ModPorterContent\])", line))


def parse(path, reviewed=(), originals=None, canceled_drops=None, self_clearing=None, self_despawning=None, unplaceable_blocks=None):
    inventory = None
    observations = {}
    namespace = None
    active = None
    restored_player = None
    complete = False
    with Path(path).open(encoding="utf-8-sig", errors="strict") as log:
        for number, raw in enumerate(log, 1):
            line = ANSI.sub("", raw).rstrip()
            if inventory is not None and not complete and ERROR.search(line) and not inherited(number, line, reviewed):
                raise ValueError(f"In-world registry error at {path}:{number}: {line[:400]}")
            marker = MARKER.search(line)
            if not marker:
                continue
            action, text = marker.groups()
            require(not complete, "Unexpected content evidence after completion")
            left, sep, right = text.partition(" ")
            require(sep and right, "Malformed world content event")
            if action == "BEGIN":
                require(inventory is None and re.fullmatch(r"[a-z0-9_.-]+", left), "Duplicate or invalid content inventory")
                namespace, inventory = left, json.loads(right)
                validate_inventory(inventory, namespace)
                continue
            require(inventory is not None, "Missing live content inventory")
            require(restored_player is None or action == "PASS", "Unexpected event after fixture cleanup")
            if action == "CHECK":
                key = f"{left}/{right}"
                require(active is None and right in inventory.get(left, []) and key not in observations,
                        f"Unexpected or repeated content check: {key}")
                active = key
            elif action == "OK":
                require(active == left, f"Unbound content observation: {left}")
                sample = json.loads(right)
                validate_sample(left, sample, originals, canceled_drops, self_clearing, self_despawning, unplaceable_blocks)
                observations[left] = sample
                active = None
            elif action == "RESTORED":
                require(active is None and left == namespace, "Unbound restoration check")
                restored_player = str(uuid.UUID(right))
            else:
                require(restored_player is not None, "Missing fixture restoration")
                require(active is None and left == namespace and right == str(len(observations)),
                        "Incomplete or inconsistent content summary")
                complete = True
    require(complete and inventory is not None, f"No complete in-world content evidence in {path}")
    expected = {f"{kind}/{ident}" for kind, entries in inventory.items() for ident in entries}
    require(observations.keys() == expected, f"Missing registered content: {sorted(expected - observations.keys())[:12]}")
    return dict(schema="modporter.world-content.v1", namespace=namespace, inventory=inventory,
                observations=observations, player=restored_player, restored=True)


def verify(logs, harness=None, manifest=None, namespace=None, reviewed=None):
    result = None
    originals = source_drops(manifest)
    canceled_drops = set((manifest or {}).get("expectedCanceledDrops") or ())
    require(all(isinstance(s, str) and ID.fullmatch(s) for s in canceled_drops), "Invalid expectedCanceledDrops")
    self_clearing = set((manifest or {}).get("expectedSelfClearingItems") or ())
    require(all(isinstance(s, str) and ID.fullmatch(s) for s in self_clearing), "Invalid expectedSelfClearingItems")
    self_despawning = set((manifest or {}).get("expectedSelfDespawningMobs") or ())
    require(all(isinstance(s, str) and ID.fullmatch(s) for s in self_despawning), "Invalid expectedSelfDespawningMobs")
    unplaceable_blocks = set((manifest or {}).get("expectedUnplaceableBlocks") or ())
    require(all(isinstance(s, str) and ID.fullmatch(s) for s in unplaceable_blocks), "Invalid expectedUnplaceableBlocks")
    for log in logs:
        observed = parse(log, (reviewed or {}).get(Path(log), ()), originals, canceled_drops, self_clearing, self_despawning, unplaceable_blocks)
        require(result is None or result == observed, "Console and game registry evidence disagree")
        result = observed
    require(result is not None, "Missing registry evidence")
    if unplaceable_blocks:
        observed_unplaceable = {
            k.split("/", 1)[1] for k, s in result["observations"].items()
            if k.startswith("BLOCK/") and s.get("unplaceable") is True
        }
        require(observed_unplaceable == unplaceable_blocks,
                f"Expected unplaceable blocks mismatch: {sorted(observed_unplaceable ^ unplaceable_blocks)}")
    if canceled_drops:
        observed_canceled = {
            k.split("/", 1)[1] for k, s in result["observations"].items()
            if k.startswith("ITEM/") and s.get("dropCancelled") is True and "replacement" not in s
        }
        require(observed_canceled == canceled_drops,
                f"Expected canceled drops mismatch: {sorted(observed_canceled ^ canceled_drops)}")
    if self_clearing:
        observed_self_clearing = {
            k.split("/", 1)[1] for k, s in result["observations"].items()
            if k.startswith("ITEM/") and s.get("selfCleared") is True
        }
        require(observed_self_clearing == self_clearing,
                f"Expected self-clearing items mismatch: {sorted(observed_self_clearing ^ self_clearing)}")
    if self_despawning:
        observed_self_despawning = {
            k.split("/", 1)[1] for k, s in result["observations"].items()
            if k.startswith("MOB/") and s.get("selfDespawned") is True
        }
        require(observed_self_despawning == self_despawning,
                f"Expected self-despawning mobs mismatch: {sorted(observed_self_despawning ^ self_despawning)}")
    if originals:
        used = {key.split("/", 1)[1] for key, sample in result["observations"].items()
                if key.startswith("ITEM/") and "replacement" in sample}
        require(used == set(originals), "Unconsumed source drop evidence")
        result["sourceDropObservations"] = originals
    if harness is not None:
        require(harness.get("worldContent") == result, "Content evidence is not bound to the client harness")
    if namespace is not None:
        require(result["namespace"] == namespace, "Wrong mod namespace in world content evidence")
    if manifest is not None:
        require(result["namespace"] == manifest["targetModId"], "Content inventory belongs to a different candidate")
        items = set(result["inventory"]["BLOCK"]) | set(result["inventory"]["ITEM"])
        expected = set(manifest["expectedRegisteredItemIds"])
        require(items == expected, f"Live and source item registry differ: {sorted(items ^ expected)[:12]}")
    return result
