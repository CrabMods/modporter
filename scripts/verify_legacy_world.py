"""Fail-closed readback for Forge 1.8.9 native world trials, in addition to build and server checks."""
import argparse
import hashlib
import json
import re
import sys
import zipfile
from pathlib import Path


def require(ok, why):
    if not ok:
        raise ValueError(why)


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def validate_original_sources(source, manifest):
    # Bind the reference mod to the original input, independently of all target evidence.
    files = {f.relative_to(source / "src/main/java").as_posix(): f for f in (source / "src/main/java").rglob("*.java")}
    require(files, "Missing Java sources for original drop replay")
    for trial in manifest.get("sourceDropTrials", {}).values():
        archive = Path(trial["sourceArchive"]["file"])
        require(digest(archive) == trial["sourceArchive"]["sha256"], "Original source release changed")
        with zipfile.ZipFile(archive) as published:
            names = [name for name in published.namelist() if name.endswith(".java")]
            require(len(names) == len(files) and set(names) == files.keys(), "Original Java inventory differs")
            for name, file in files.items():
                require(file.read_bytes().replace(b"\\r\\n", b"\\n") ==
                        published.read(name).replace(b"\\r\\n", b"\\n"), f"Original Java file differs: {name}")


def verify_placement_events(data, observations):
    required = {key: row["automatedPlacement"] for key, row in observations.items() if "automatedPlacement" in row}
    found = {}
    for match in re.finditer(r"MODPORTER189_AUTOMATED_PLACEMENT (\S+) (.+)$", data, re.MULTILINE):
        key, payload = match.groups()
        require(key.startswith("BLOCK/") and key not in found, "Duplicate or misplaced automation event")
        value = json.loads(payload)
        require(value.get("initialClientLoaded") is True and value.get("serverPlaceEvent") is True
                and type(value.get("serverTicks")) is int and value["serverTicks"] > 0,
                "Missing initial or subsequent native placement")
        block = value.get("block")
        require(isinstance(block, str) and ":" in block and block != "minecraft:air" and
                value.get("syncedState", "").split("[", 1)[0] == block and value.get("syncedTile"),
                "Missing synchronized replacement")
        found[key] = value
    require(found == required, "Native automation event differs from placement observation")


def check(runtime, source, candidate, probe, namespace, gate, manifest=None, controls=None):
    from strict_runtime_diagnostics import forge_findings
    client = json.loads((runtime.parent / "result.json").read_bytes())[runtime.name]
    require(all(client.get(k) is True for k in ("processPassed", "loaded", "worldReady", "nativeInventory", "saved"))
            and isinstance(client.get("failures"), list), "Incomplete native client run")
    audit = None
    if controls is not None:
        from verify_legacy_diagnostics import verify
        require(controls["expected"].get("controlTarget"), "A separate zero-item native control is required")
        audit = verify(runtime, candidate, Path(controls["dependencyControl"]), Path(controls["sourceControl"]),
                       Path(controls["targetServer"]), controls["expected"], client["failures"])
    require(not client["failures"], "Functional native client failures remain")
    sha = digest(candidate)
    require(client["artifactSha256"] == sha, "Candidate differs from client run")
    installed = [digest(j) for j in (runtime / "mods").rglob("*.jar")]
    require(installed.count(sha) == 1 and installed.count(digest(probe)) == 1, "Wrong candidate or probe installed")
    require(source.is_dir() and any(source.rglob("*.java")), "Missing original source inventory")
    screenshot = runtime / "screenshots/windows-client.png"
    require(digest(screenshot) == client["image"].lower(), "Wrong inventory frame")
    require((runtime / "saves/modporter-win-189/level.dat").stat().st_size > 0, "Missing world save")
    logs = [runtime / "windows-client.log", runtime / "logs/latest.log"]
    bindings = {}
    if manifest is not None:
        validate_original_sources(source, manifest)
        bindings["manifest"] = manifest
    result = gate.verify(logs, [source, candidate], namespace=namespace.lower(), **bindings)
    content = result["worldContent"]
    expected = {key: sample["inputs"] for key, sample in content["observations"].items() if key.startswith("ITEM/")}
    for log in logs:
        data = log.read_text(encoding="utf-8-sig", errors="strict")
        require("MODPORTER189_CLIENT_TARGET_OK " + namespace + " " + sha in data, "Missing loaded artifact identity")
        require("MODPORTER189_CLIENT_FAIL" not in data, "Probe failed after reporting progress")
        require("Exception in thread" not in data, "Uncaught runtime exception including shutdown")
        findings = list(forge_findings(data, log.name))
        require(not findings, " | ".join(findings[:5]))
        verify_placement_events(data, content["observations"])
        hits = {}
        for match in re.finditer(r"MODPORTER189_NATIVE_INPUT (\S+) (\w+) hit=(\w+)", data):
            key, action, target = match.groups()
            expected_hit = action.split("_", 1)[1]
            require(target == ("MISS" if expected_hit == "AIR" else expected_hit), "Input target differs from hit")
            hits.setdefault(key, []).append(action)
        require(expected == hits, "Input trace differs from native observations")
    return {"schema": "modporter.legacy-world-readback.v1", "candidate": sha, "probe": digest(probe),
            "diagnosticOrigins": audit,
            "logs": [digest(f) for f in logs], "inventoryFrame": digest(screenshot), "checks": result}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("runtime", "source", "candidate", "probe", "output"):
        parser.add_argument("--" + key, type=Path, required=True)
    parser.add_argument("--namespace", required=True)
    parser.add_argument("--reference-manifest", type=Path)
    parser.add_argument("--diagnostic-controls", type=Path)
    parser.add_argument("--gate-root", type=Path, default=Path(__file__).resolve().parents[1])
    args = parser.parse_args()
    checks = (args.gate_root / "scripts").resolve(strict=True)
    for name in ("verify_dimension_gate.py", "verify_world_content.py"):
        require((checks / name).is_file(), "Missing shared world verification: " + name)
    # The route branch may use a newer shared content verifier alongside the main dimension policy.
    # live_contract records the actual imported verifier digest.
    import verify_world_content
    sys.path.insert(0, str(checks))
    import verify_dimension_gate as gate
    require(gate.content is verify_world_content, "Content verifier differs from the selected module")
    manifest = json.loads(args.reference_manifest.read_bytes()) if args.reference_manifest else None
    controls = json.loads(args.diagnostic_controls.read_bytes()) if args.diagnostic_controls else None
    result = check(args.runtime, args.source, args.candidate, args.probe, args.namespace, gate, manifest, controls)
    if args.diagnostic_controls:
        result["diagnosticControls"] = digest(args.diagnostic_controls)
    if args.reference_manifest:
        result["referenceManifest"] = digest(args.reference_manifest)
    with args.output.open("x", encoding="utf8") as f:
        json.dump(result, f, indent=2, sort_keys=True)
        f.write("\n")
    counts = {k: len(v) for k, v in result["checks"]["worldContent"]["inventory"].items()}
    print(args.namespace, counts, result["candidate"])


if __name__ == "__main__":
    main()
