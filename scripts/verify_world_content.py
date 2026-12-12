"""Read back the item and living entity inventory from the native client and integrated server."""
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


def validate_sample(key, sample):
    require(isinstance(sample, dict) and sample.get("clientLoaded") is True, f"Client did not load {key}")
    if key.startswith("BLOCK/"):
        block = sample.get("placed")
        require(isinstance(block, str) and ID.fullmatch(block) and block != "minecraft:air",
                f"Missing actual placement of {key}")
    else:
        uuid.UUID(str(sample.get("uuid")))
        require(type(sample.get("serverTicks")) is int and sample["serverTicks"] > 0,
                f"Missing server ticks for {key}")
        if key.startswith("ITEM/"):
            require(sample.get("inputs") == INPUTS, f"Missing or repeated interaction targets for {key}")
            for action in ("held", "onGround"):
                require(sample.get(action) is True, f"Missing {action} observation for {key}")


def inherited(number, line, reviewed):
    # Fatal lines and runtime exceptions cannot be downgraded to resource diagnostics.
    return (number in reviewed and re.search(r"/(?:WARN|ERROR)\]", line) is not None
            and not re.search(r"(?i)(?:Exception in thread|Ticking entity|/FATAL\]|Encountered an unexpected exception"
                              r"|Failed to create screen for menu type:|\[ModPorterContent\])", line))


def parse(path, reviewed=()):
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
                validate_sample(left, sample)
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
    for log in logs:
        observed = parse(log, (reviewed or {}).get(Path(log), ()))
        require(result is None or result == observed, "Console and game registry evidence disagree")
        result = observed
    require(result is not None, "Missing registry evidence")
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
