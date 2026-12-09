"""Read the recipe and loot table payload from a pre-datagen candidate JAR."""

import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
import zipfile


SCHEMA = "modporter.neo2612-direct-data.v1"
DATA_DIRECTORIES = {"loot_table", "recipe"}
LEGACY_DIRECTORIES = {"loot_tables", "recipes"}
EQUIVALENCE = (Path(__file__).resolve().parents[1] /
               "backends/neoforge-26.1.2/validation/scripts/datagen_equivalence.py")


def sha(data):
    return hashlib.sha256(data).hexdigest()


def legacy_air_entries(value):
    """Find legacy AIR item entries, including entries in nested pools and functions."""
    if isinstance(value, dict):
        for key, child in value.items():
            if key in {"entries", "children"} and isinstance(child, list):
                for entry in child:
                    if (isinstance(entry, dict) and entry.get("type") in ("item", "minecraft:item")
                            and entry.get("name") in ("air", "minecraft:air")):
                        yield entry
            yield from legacy_air_entries(child)
    elif isinstance(value, list):
        for child in value:
            yield from legacy_air_entries(child)


def data_payload(jar):
    files, values = {}, {}
    findings = []
    with zipfile.ZipFile(jar) as archive:
        for info in sorted(archive.infolist(), key=lambda entry: entry.filename):
            name = info.filename
            parts = name.split("/")
            if len(parts) < 4 or parts[0] != "data" or not name.endswith(".json"):
                continue
            if parts[2] in LEGACY_DIRECTORIES:
                findings.append(f"Legacy data directory: {name}")
            if parts[2] not in DATA_DIRECTORIES:
                continue
            if name in files:
                findings.append(f"Duplicate data resource: {name}")
                continue
            raw = archive.read(info)
            try:
                parsed = json.loads(raw)
                if not isinstance(parsed, dict):
                    raise ValueError("root must be an object")
            except (ValueError, UnicodeError) as exc:
                findings.append(f"Invalid data JSON: {name}: {exc}")
                continue
            files[name] = sha(raw)
            values[name] = parsed
            if parts[2] == "loot_table" and any(legacy_air_entries(parsed)):
                findings.append(f"Minecraft 26.1.2 rejects the vanilla AIR item in {name}")
    return files, values, findings


def inspect(jar, provenance):
    files, _, findings = data_payload(jar)
    jar = Path(jar).resolve(strict=True)
    provenance = Path(provenance).resolve(strict=True)
    return {
        "schema": SCHEMA,
        "passed": not findings,
        "jar": {"path": str(jar), "sha256": sha(jar.read_bytes()), "bytes": jar.stat().st_size},
        "provenance": {"path": str(provenance), "sha256": sha(provenance.read_bytes())},
        "files": files,
        "findings": findings,
    }


def compare(direct, regenerated):
    """Compare both packaged data sets with the same typed JSON equality as the datagen gate."""
    spec = importlib.util.spec_from_file_location("datagen_equivalence", EQUIVALENCE)
    equivalence = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(equivalence)
    _, before, before_errors = data_payload(direct)
    _, after, after_errors = data_payload(regenerated)
    findings = before_errors + after_errors
    findings.extend(f"Missing from direct candidate: {name}" for name in sorted(after.keys() - before.keys()))
    findings.extend(f"Only in direct candidate: {name}" for name in sorted(before.keys() - after.keys()))
    common = sorted(before.keys() & after.keys())
    for name in common:
        old, new = before[name], after[name]
        if equivalence.kind_of(name) == "recipe":
            old = equivalence.notification_default(old, {})
            new = equivalence.notification_default(new, {})
        delta = equivalence.differences(old, new)
        if delta:
            findings.append(f"Direct candidate data differs: {name}#{delta[0]['pointer']}")
    return len(common), findings


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--provenance", type=Path)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--compare-with", type=Path)
    args = parser.parse_args()
    if args.compare_with is not None:
        count, findings = compare(args.jar, args.compare_with)
        for finding in findings:
            print(finding)
        print(f"Compared {count} packaged recipes and loot tables. Findings: {len(findings)}")
        return 2 if findings else 0
    if args.provenance is None or args.output is None:
        parser.error("--provenance and --output are required for a direct inventory")
    report = inspect(args.jar, args.provenance)
    with args.output.open("x", encoding="utf-8") as output:
        json.dump(report, output, indent=2)
        output.write("\n")
    for finding in report["findings"]:
        print(finding)
    return 0 if report["passed"] else 2


if __name__ == "__main__":
    raise SystemExit(main())
