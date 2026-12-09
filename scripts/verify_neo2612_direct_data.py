"""Read the recipe, loot and worldgen payload from a pre-datagen candidate JAR."""

import argparse
import hashlib
import json
from pathlib import Path
import zipfile


SCHEMA = "modporter.neo2612-direct-data.v1"
DATA_DIRECTORIES = {"loot_table", "recipe"}
LEGACY_DIRECTORIES = {"loot_tables", "recipes"}
WORLDGEN_DIRECTORIES = {"biome", "configured_feature", "placed_feature"}


def kind_of(parts):
    if parts[2] == "worldgen" and len(parts) >= 5 and parts[3] in WORLDGEN_DIRECTORIES:
        return parts[3]
    return parts[2] if parts[2] in DATA_DIRECTORIES else None


def sha(data):
    return hashlib.sha256(data).hexdigest()


def loot_entries(value):
    """Visit entries in nested pools, composites and functions."""
    if isinstance(value, dict):
        for key, child in value.items():
            if key in {"entries", "children"} and isinstance(child, list):
                for entry in child:
                    if isinstance(entry, dict):
                        yield entry
            yield from loot_entries(child)
    elif isinstance(value, list):
        for child in value:
            yield from loot_entries(child)


def legacy_air_entries(value):
    return (entry for entry in loot_entries(value) if entry.get("type") in ("item", "minecraft:item")
            and entry.get("name") in ("air", "minecraft:air"))


def legacy_tool_enchantments(value):
    if isinstance(value, list):
        return any(legacy_tool_enchantments(child) for child in value)
    if isinstance(value, dict):
        predicate = value.get("predicate")
        return ((value.get("condition") in ("match_tool", "minecraft:match_tool") and isinstance(predicate, dict)
                 and "enchantments" in predicate) or any(legacy_tool_enchantments(child) for child in value.values()))
    return False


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
            kind = kind_of(parts)
            if kind is None:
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
            if kind == "loot_table" and any(legacy_air_entries(parsed)):
                findings.append(f"Minecraft 26.1.2 rejects the vanilla AIR item in {name}")
            if kind == "loot_table" and legacy_tool_enchantments(parsed):
                findings.append(f"Minecraft 26.1.2 ignores legacy match_tool enchantments in {name}")
            if kind == "loot_table" and any(entry.get("type") in ("loot_table", "minecraft:loot_table")
                    and entry.get("value") in ("empty", "minecraft:empty") for entry in loot_entries(parsed)):
                findings.append(f"Removed minecraft:empty loot table reference in {name}")
            if kind == "biome":
                carvers = parsed.get("carvers")
                if isinstance(carvers, dict) and "type" not in carvers:
                    findings.append(f"Removed per-step biome carver map in {name}")
                effects = parsed.get("effects")
                if isinstance(effects, dict) and effects.keys() & {
                    "fog_color", "sky_color", "water_fog_color", "ambient_sound", "mood_sound", "additions_sound",
                    "particle", "music",
                }:
                    findings.append(f"Legacy biome effects must be carried as environment attributes in {name}")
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


def source_data_files(source_roots):
    """Resolve the input roots' recipe and loot paths in the target directory layout."""
    files = {}
    for root in source_roots:
        for file in root.glob("data/*/*/**/*.json"):
            name = file.relative_to(root).as_posix()
            parts = name.split("/")
            if kind_of(parts) is not None:
                files.setdefault(name, []).append(file)
            elif parts[2] in LEGACY_DIRECTORIES:
                parts[2] = parts[2][:-1]
                files.setdefault("/".join(parts), []).append(file)
    return files


def source_coverage(source_roots, packaged, inherited_excludes):
    """Find checked-in recipes and loot tables missing from the direct JAR."""
    required = set(source_data_files(source_roots))
    excluded = sorted(name for name in required - packaged.keys() if inherited_excludes(name))
    return required, excluded, sorted(required - packaged.keys() - set(excluded))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--provenance", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    report = inspect(args.jar, args.provenance)
    with args.output.open("x", encoding="utf-8") as output:
        json.dump(report, output, indent=2)
        output.write("\n")
    for finding in report["findings"]:
        print(finding)
    return 0 if report["passed"] else 2


if __name__ == "__main__":
    raise SystemExit(main())
