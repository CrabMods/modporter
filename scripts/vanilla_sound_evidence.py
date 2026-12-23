"""Prove that an empty sound warning comes from a pinned vanilla empty event.

An unknown event, a changed definition or a mod overriding the same event
remains a finding. Match both native logs one occurrence at a time.
"""
from collections import Counter
import hashlib
import json
from pathlib import Path
import re
import sys
from zipfile import ZipFile, BadZipFile

from strict_runtime_diagnostics import POLICY

INDEX = "1fc31868f35985e6b7a5f871ccc203b51d3a106e4b6ade07a36438665277ca44"
OBJECT = "d4bdfba22b31906e9aded146b5e71ac4e16740b1"
SOUNDS = "d27357984ac6704ace0509c4bbad034d2fab91ee762d55fe5f3db7851dc0d607"
RULE = "modporter.vanilla-empty-sound.v1"
ASSET = "assets/minecraft/sounds.json"
PREFIX = r"^\[[^\[\]]*\d{2}:\d{2}:\d{2}(?:\.\d+)?\] \[Render thread/WARN\] \["
SUFFIX = r"\]: Unable to play empty soundEvent: minecraft:([a-z0-9_./-]+)$"
PATTERNS = {"console": re.compile(PREFIX + "minecraft/SoundEngine" + SUFFIX),
            "game": re.compile(PREFIX + r"net\.minecraft\.client\.sounds\.SoundEngine/SOUNDS" + SUFFIX)}


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def empty_events(inventory, harness):
    if str(inventory["assetIndex"]) != "30":
        raise ValueError("Expected 26.1.2 asset index 30")
    root = Path(inventory["assetRoot"]).resolve(strict=True)
    index = (root / "indexes/30.json").read_bytes()
    if (hashlib.sha256(index).hexdigest() != INDEX or
            json.loads(index)["objects"]["minecraft/sounds.json"]["hash"] != OBJECT):
        raise ValueError("Vanilla asset index mismatch")
    data = (root / "objects" / OBJECT[:2] / OBJECT).read_bytes()
    if hashlib.sha256(data).hexdigest() != SOUNDS or hashlib.sha1(data).hexdigest() != OBJECT:
        raise ValueError("Vanilla sounds object mismatch")
    events = {name for name, desc in json.loads(data).items() if desc.get("sounds") == []}
    loaded = harness["target"]["runtimeModJarInventory"]
    if not any(jar["modId"] == harness["target"]["modId"] and jar["regularJar"] is True and
               jar["sha256"] == harness["target"]["jarSha256"] for jar in loaded):
        raise ValueError("Missing loaded target")
    for jar in loaded:
        path = Path(jar["path"])
        if not jar["regularJar"]:
            if jar["modId"] != "exact_jar_validation" or (path / ASSET).exists():
                raise ValueError("Unverified resource provider")
            continue
        if sha(path) != jar["sha256"]:
            raise ValueError("Changed runtime resource provider")
        with ZipFile(path) as archive:
            for entry in archive.infolist():
                if entry.filename == ASSET or entry.filename.endswith("/" + ASSET):
                    events.difference_update(json.loads(archive.read(entry)).keys())
    return events


def verified(console, game, harness, classpaths):
    lines = {}
    for role, path in (("console", console), ("game", game)):
        lines[role] = [(i, text, match[1]) for i, text in enumerate(
            Path(path).read_text(encoding="utf-8-sig").splitlines(), 1)
            if (match := PATTERNS[role].fullmatch(text))]
    if not lines["console"] or not lines["game"]:
        return []
    inventory = json.loads(Path(classpaths).read_text(encoding="utf-8-sig"))
    available = empty_events(inventory, harness)
    counts = {role: Counter(entry[2] for entry in rows) for role, rows in lines.items()}
    return [dict(log=role, line=i, conditionId="vanilla-empty-sound:minecraft:" + name, text=text,
                 note="The pinned vanilla event has an empty sound list and no loaded mod overrides it.",
                 evidence=dict(kind="vanilla-empty-sound", rule=RULE, event="minecraft:" + name,
                               targetJarSha256=harness["target"]["jarSha256"], assetIndexSha256=INDEX,
                               objectId=OBJECT, soundsSha256=SOUNDS))
            for role, entries in lines.items() for i, text, name in entries
            if name in available and counts["console"][name] == counts["game"][name]]


def verify_audit(audit, harness, directory):
    entries = [row for row in audit.get("allowedConditions", [])
               if row.get("conditionId", "").startswith("vanilla-empty-sound:") or
               (row.get("evidence") or {}).get("kind") == "vanilla-empty-sound"]
    if not entries:
        return
    expected = verified(directory / "runtime.log", directory / "game-latest.log", harness,
                        directory / "runtime-classpaths.json")
    key = lambda row: (row["log"], row["line"])
    if sorted(entries, key=key) != sorted(expected, key=key):
        raise ValueError("Vanilla sound evidence does not match the loaded assets and logs")


if __name__ == "__main__":
    try:
        console, game, harness = map(Path, sys.argv[1:])
        result = verified(console, game, json.loads(harness.read_text(encoding="utf-8-sig")),
                          console.parent / "runtime-classpaths.json")
    except (OSError, ValueError, TypeError, KeyError, BadZipFile):
        result = []
    print(json.dumps(result, ensure_ascii=True))
