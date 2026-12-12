"""Audit one 1.16.5 integrated-client capture. This is not a complete Strict receipt."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import tomllib
import zipfile

HERE = Path(__file__).resolve().parent
SCRIPTS = HERE.parent
sys.path.insert(0, str(SCRIPTS))
import verify_strict_acceptance as strict

SCHEMA = "modporter.forge1165.observation.v1"
CONTENT_SHA = "4143bb2210972b5e56f2b4710b7ebfaa20325a38034b6fb48ddf72fcd4df733a"
SDK_SHA = "2e45635dbb5272c536f97781d28b977f9efce7fe7e4198725fc713bd9e0c3d88"
content = strict.dimensions.content


def require(ok, message):
    if not ok:
        raise ValueError(message)


def unique(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, f"Duplicate manifest field: {key}")
        result[key] = value
    return result


def fields(row, *names):
    require(isinstance(row, dict) and row.keys() == set(names), "Expected exactly " + ", ".join(names))
    return row


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def check(path, expected):
    require(isinstance(expected, str) and re.fullmatch("[0-9a-f]{64}", expected), "Missing SHA-256")
    require(path.is_file() and not path.is_symlink() and sha(path) == expected, f"Changed input: {path}")


def document(path, expected):
    check(path, expected)
    data = path.read_bytes()
    require(hashlib.sha256(data).hexdigest() == expected, "Changed during JSON read")
    return json.loads(data.decode("utf-8"), object_pairs_hook=unique)


class Inputs:
    def __init__(self, root):
        self.root = root.resolve(strict=True)
        self.pins = {}
        self.used = set()

    def bind(self, record):
        fields(record, "file", "sha256")
        name = record["file"]
        require(isinstance(name, str) and name and "\\" not in name and ":" not in name and
                all(part not in ("", ".", "..") for part in name.split("/")), "Expected a relative capture path")
        path = self.root / name
        require(path.resolve(strict=True) == path and self.root in path.parents, "Linked or external input")
        check(path, record["sha256"])
        stat = path.stat()
        identity = (stat.st_dev, stat.st_ino)
        require(identity not in self.used and record["sha256"] not in self.pins.values(), "Reused capture")
        self.used.add(identity)
        self.pins[path] = record["sha256"]
        return path

    def logs(self, record):
        fields(record, "console", "game")
        return [self.bind(record[k]) for k in ("console", "game")]

    def recheck(self):
        for path, expected in self.pins.items():
            check(path, expected)
            require(path.resolve(strict=True) == path, "Capture path changed")


def inventory(source):
    fields(source, "targetModId", "expectedRegisteredItemIds", "blocks", "items", "mobs", "sourceSha256")
    namespace = source["targetModId"]
    require(isinstance(namespace, str) and re.fullmatch("[a-z0-9_.-]+", namespace)
            and namespace not in {"minecraft", "forge"}, "Wrong namespace")
    require(isinstance(source["blocks"], dict), "Need source item-to-block bindings")
    live = {"BLOCK": sorted(source["blocks"]), "ITEM": source["items"], "MOB": source["mobs"]}
    content.validate_inventory(live, namespace)
    for block in source["blocks"].values():
        require(isinstance(block, str) and content.ID.fullmatch(block)
                and block.partition(":")[0] == namespace, "Unknown placed block")
    expected = sorted(live["BLOCK"] + live["ITEM"])
    require(source["expectedRegisteredItemIds"] == expected, "Incomplete source item inventory")
    require(expected, "Item observation gate is not applicable to an empty item inventory")
    return live


def archive(path, observer=False, namespace=None):
    with zipfile.ZipFile(path) as jar:
        names = jar.namelist()
        require(len(names) == len(set(names)), "Duplicate archive entries")
        if observer:
            expected = document(HERE / "sdk.json", SDK_SHA)["productionEntries"]
            require(set(expected) == {name for name in names if not name.endswith("/")}, "Wrong observer entries")
            for name, digest in expected.items():
                require(hashlib.sha256(jar.read(name)).hexdigest() == digest, "Observer entry changed")
        else:
            require(not any(name.startswith("com/modporter/validation/forge1165/") for name in names),
                    "Observer must not ship inside the subject")
            if namespace is not None:
                require("META-INF/mods.toml" in names, "Missing target mod metadata")
                metadata = tomllib.loads(jar.read("META-INF/mods.toml").decode("utf-8-sig"))
                owners = metadata.get("mods")
                require(metadata.get("modLoader") == "javafml" and isinstance(owners, list)
                        and len(owners) == 1 and owners[0].get("modId") == namespace,
                        "Target JAR does not declare this single mod namespace")


def sample(row, paths, source, target, probe, player):
    fields(row, "kind", "item", "logs")
    key = row["item"]
    is_block = row["kind"] == "BLOCK"
    reader = HERE / ("read_block.py" if is_block else "read_item.py")
    pin = ("1c1ed0a1c64ed6f40f078a47fd7c32b67dc63a13dd03c7ec5c5490dc284b1f0d" if is_block else
           "7f7bd6f4c9c5100c1ceb0a69727739f9764a3f952cc63fbb94051cf9413b37fe")
    check(reader, pin)
    console, game = paths.logs(row["logs"])
    command = [
        sys.executable, "-I", "-B", str(reader),
        "--namespace", source["targetModId"], "--item", key,
        "--candidate", str(target), "--candidate-sha256", paths.pins[target],
        "--probe", str(probe), "--probe-sha256", paths.pins[probe],
        "--console", str(console), "--game", str(game),
        "--verifier", str(SCRIPTS / "verify_world_content.py"), "--verifier-sha256", CONTENT_SHA,
    ]
    if is_block:
        command.extend(["--block", source["blocks"][key]])
    result = subprocess.run(command, capture_output=True, check=False, timeout=120)
    require(result.returncode == 0 and not result.stderr,
            f"{key}: scoped observation reader failed: {result.stderr[-512:]!r}")
    record = json.loads(result.stdout, object_pairs_hook=unique)
    check(reader, pin)
    verified = row["kind"] + "/" + key
    require(record["verified"] == verified and record["candidateSha"] == paths.pins[target]
            and record["probeSha"] == paths.pins[probe] and record["consoleSha"] == paths.pins[console]
            and record["gameSha"] == paths.pins[game] and record["strict"] is False
            and record["fullRegistry"] is False, f"{key}: scoped result does not match inputs")
    details = record["details"]
    content.validate_sample(verified, details)
    evidence = details["native"] if is_block else record["events"][0][1]
    require(evidence["player"] == player, f"{key}: player differs from the integrated session")
    return record


def verify(args):
    source = document(args.inventory, args.inventory_sha256)
    live = inventory(source)
    run = document(args.capture, args.capture_sha256)
    fields(run, "schema", "candidate", "original", "observer", "inventorySha256", "integrated", "samples")
    require(run["schema"] == SCHEMA and run["inventorySha256"] == args.inventory_sha256,
            "Capture is not bound to the source inventory")
    require(run["candidate"]["sha256"] == args.candidate_sha256, "Wrong target artifact")
    paths = Inputs(args.capture.parent)
    target = paths.bind(run["candidate"])
    probe = paths.bind(run["observer"])
    archive(target, namespace=source["targetModId"])
    archive(probe, observer=True)
    require(strict.dimensions.__file__ == str(SCRIPTS / "verify_dimension_gate.py") and
            content.__file__ == str(SCRIPTS / "verify_world_content.py"), "Unexpected central reader")
    check(SCRIPTS / "verify_world_content.py", CONTENT_SHA)
    console, game = paths.logs(run["integrated"])
    subjects = [target]
    if run["original"] is not None:
        original = paths.bind(run["original"])
        require(paths.pins[original] == source["sourceSha256"], "Wrong source artifact")
        archive(original)
        subjects.append(original)
    # The Strict path must see the original logs. Never synthesize registry markers from scoped events.
    try:
        visit = strict.dimensions.verify([console, game], subjects, manifest=source)
    except ValueError as dimension_error:
        # Preserve the independent content diagnosis when an earlier gate failed.
        try:
            content.verify([console, game], manifest=source)
        except ValueError as content_error:
            if str(content_error) != str(dimension_error):
                raise ValueError(f"{dimension_error}; content: {content_error}") from dimension_error
        raise
    require(len(subjects) == 2, "Original artifact is required to verify dimension completeness")
    coverage = visit["worldContent"]
    require(coverage["inventory"] == live, "Live classifications differ from independent source inventory")
    for key, block in source["blocks"].items():
        require(coverage["observations"]["BLOCK/" + key]["placed"] == block,
                f"{key}: placed block differs from the registered item mapping")
    samples = run["samples"]
    require(isinstance(samples, list) and len(samples) == len(source["expectedRegisteredItemIds"]),
            "One additional native observation is required for each registered item")
    seen = {}
    for row in samples:
        fields(row, "kind", "item", "logs")
        kind, key = row["kind"], row["item"]
        require(kind in ("BLOCK", "ITEM") and key in live[kind] and key not in seen, "Unexpected scoped slot")
        seen[key] = sample(row, paths, source, target, probe, coverage["player"])
    require(sorted(seen) == source["expectedRegisteredItemIds"], "Incomplete scoped inventory")
    check(HERE / "sdk.json", SDK_SHA)
    check(SCRIPTS / "verify_world_content.py", CONTENT_SHA)
    paths.recheck()
    check(args.inventory, args.inventory_sha256)
    check(args.capture, args.capture_sha256)
    return dict(schema=SCHEMA, clientObservations=True, strict=False, captureSha256=args.capture_sha256,
                inventorySha256=args.inventory_sha256, candidateSha256=args.candidate_sha256,
                observerSha256=paths.pins[probe], world=visit, samples=seen)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("inventory", "capture"):
        parser.add_argument("--" + name, type=Path, required=True)
    for name in ("inventory", "capture", "candidate"):
        parser.add_argument("--" + name + "-sha256", required=True)
    args = parser.parse_args()
    print(json.dumps(verify(args), sort_keys=True))


if __name__ == "__main__":
    main()
