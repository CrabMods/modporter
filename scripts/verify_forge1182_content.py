"""Read the 1.18.2 placement slice using the shared verifier; never certify a full Strict case."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import sys
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import verify_world_content as common


def digest(path):
    with path.open("rb") as handle:
        return hashlib.file_digest(handle, "sha256").hexdigest()


def unique_fields(pairs):
    result = dict(pairs)
    common.require(len(result) == len(pairs), "Duplicate field in placement evidence")
    return result


def validate(logs, manifest):
    common.require(len(logs) == 2 and all(p.is_file() and not p.is_symlink() for p in logs)
                   and not logs[0].samefile(logs[1]), "Expected separate console and game logs")
    key = manifest.get("expectedRegisteredItemIds")
    common.require(isinstance(key, list) and len(key) == 1 and isinstance(key[0], str)
                   and common.ID.fullmatch(key[0]), "Expected one original item")
    key = key[0]
    ns = key.partition(":")[0]
    common.require(ns not in ("minecraft", "mp_place1182") and manifest.get("targetModId") == ns,
                   "Wrong candidate namespace")
    common.require(not manifest.get("sourceDropTrials"), "Not a source replacement trial")
    result = common.verify(logs, manifest=manifest, namespace=ns)
    # Python comparison treats True == 1 and 1.0 == 1. Re-parse both channels
    # with the shared reader, compare exact JSON types, and reject duplicate keys.
    reference = json.dumps(result, sort_keys=True, allow_nan=False)
    for log in logs:
        sample = common.parse(log)
        common.require(reference == json.dumps(sample, sort_keys=True, allow_nan=False),
                       "Console and game value types differ")
        for line in log.read_text(encoding="utf-8-sig").splitlines():
            marker = common.MARKER.search(common.ANSI.sub("", line).rstrip())
            if marker is not None and marker.group(1) in {"BEGIN", "OK"}:
                json.loads(marker.group(2).partition(" ")[2], object_pairs_hook=unique_fields)
    common.require(result["inventory"] == {"BLOCK": [key], "ITEM": [], "MOB": []},
                   "Unsupported additional, missing or non-block content")
    record = result["observations"]["BLOCK/" + key]
    common.require(record.get("action") == "useItemOn" and record["placed"] == key
                   and record.get("player") == result["player"], "Detached placement")
    common.require(type(record.get("serverTicks")) is int and record["serverTicks"] >= 6,
                   "Missing integrated server ticks")
    state = record.get("serverState")
    common.require(isinstance(state, str) and state == record.get("clientState")
                   and re.fullmatch(r"Block\{" + re.escape(key) + r"\}(?:\[[^\r\n]*\])?", state),
                   "Client/server block state mismatch")
    common.require(isinstance(record.get("position"), list) and len(record["position"]) == 3
                   and all(type(n) is int for n in record["position"]), "No native block position")
    common.require(type(record.get("heldBefore")) is int and record["heldBefore"] == 2
                   and type(record.get("heldAfter")) is int and record["heldAfter"] == 1,
                   "Survival item was not consumed exactly once")
    for log in logs:
        for line in log.read_text(encoding="utf-8-sig").splitlines():
            common.require("NATIVE_PLACE|FAIL|" not in line and "NATIVE_PLACE|PASS|" not in line,
                           "Dedicated or failed evidence is not a client run")
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for field in ("console", "game", "manifest", "candidate", "observer", "output"):
        parser.add_argument("--" + field, type=Path, required=True)
    args = parser.parse_args()
    logs = [args.console, args.game]
    paths = [*logs, args.manifest, args.candidate, args.observer]
    before = [digest(p) for p in paths]
    manifest = json.loads(args.manifest.read_text(encoding="utf-8"), object_pairs_hook=unique_fields)
    common.require(before[3] == manifest["candidateSHA256"] and before[4] == manifest["observerSHA256"],
                   "Wrong candidate or observer")
    common.require(not args.observer.samefile(args.candidate), "Observer is not the candidate")
    cls = "com/modporter/validation/forge1182/"
    with zipfile.ZipFile(args.candidate) as candidate, zipfile.ZipFile(args.observer) as observer:
        common.require(all(k not in candidate.namelist() and k in observer.namelist() for k in
                           [cls + "Placement1182.class", cls + "ClientPlacement1182.class"]),
                       "Missing separate placement observer")
    result = validate(logs, manifest)
    common.require(before == [digest(p) for p in paths], "Inputs changed during verification")
    receipt = {"scope": "forge-1.18.2-singleton-placement", "worldContent": result, "strict": False,
               "sha256": dict(zip(("console", "game", "manifest", "candidate", "observer"), before)),
               "contentVerifier": digest(Path(common.__file__)), "placementVerifier": digest(Path(__file__))}
    with args.output.open("x", encoding="utf-8") as out:
        json.dump(receipt, out, sort_keys=True, indent=2)
        out.write("\n")


if __name__ == "__main__":
    main()
