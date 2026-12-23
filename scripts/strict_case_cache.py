"""Reuse a sealed strict case when its effective inputs have identical fingerprints."""

import argparse
from functools import cache
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile
from strict_artifacts import runtime_payload
import vanilla_sound_evidence
import strict_runtime_diagnostics as diagnostics

import verify_dimension_gate as dimensions
from verify_neo2612_acceptance import inherited_excluded_build_tasks, module_directory, verify_lane, verify_records


SCHEMA = "modporter.strict-case-cache.v1"
ACCEPTANCE = "modporter.neo2612-candidate-strict-checkpoint.v1"
CHECKPOINT = "modporter.neo2612-candidate-checkpoint.v1"
LIBRARY = "modporter.neo2612-library-gate.v1"
NATIVE_LANE = "modporter.neo2612-native-lane-cache.v1"
LANES = {"server", "gametest", "client"}
SOURCE_SCRATCH = {".git", ".gradle", ".modporter", ".minecraft-mod-testing", "build", "__pycache__"}
NATIVE_EVIDENCE = {"runtimeLog", "gameLog", "harnessReceipt", "runtimeSessionReceipt", "logAuditReceipt", "harnessSourceManifest"}


def read(path):
    return json.loads(Path(path).read_text(encoding="utf-8-sig"))


def file_sha(path):
    path = Path(path)
    if path.is_symlink() or not path.is_file():
        raise ValueError(f"Missing or linked fingerprint input: {path}")
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def tree_sha(path, excluded=(), normalize_provenance=False, *, original_bytes=None):
    root = Path(path).resolve(strict=True)
    if not root.is_dir():
        raise ValueError(f"Not a fingerprint directory: {root}")
    rows = []
    for directory, dirs, files in os.walk(root):
        parents = Path(directory).relative_to(root)
        if parents == Path("."):
            dirs[:] = [name for name in dirs if name not in excluded]
            files = [name for name in files if name not in excluded]
        for name in dirs:
            child = Path(directory, name)
            if child.is_symlink() or getattr(child, "is_junction", lambda: False)():
                raise ValueError(f"Linked fixture or source directory: {child}")
        for name in files:
            child = Path(directory, name)
            relative = child.relative_to(root).as_posix()
            if original_bytes and relative in original_bytes:
                if original_bytes[relative] is not None:
                    rows.append((relative, hashlib.sha256(original_bytes[relative]).hexdigest()))
                continue
            content_sha = file_sha(child)
            if normalize_provenance and name == "MODPORTER-PROVENANCE.json":
                provenance = read(child)
                # The artifact is pinned separately. Preserve every provenance field except its producer identity.
                provenance.pop("generator", None)
                content_sha = digest(provenance)
            rows.append((relative, content_sha))
    return digest(sorted(rows))


def digest(value):
    text = json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def reuse_key(inputs):
    """Retain both raw hashes for provenance. Only compare ordinary native JAR payloads."""
    if inputs.get("mode") == "native" and "candidateContents" in inputs:
        return digest(dict(inputs, files=dict(inputs["files"], candidate=inputs["candidateContents"])))
    return digest(inputs)


def fingerprint(scope):
    mode = scope["mode"]
    if (mode not in {"full", "native"} or scope["target"] != "neoforge@26.1.2"
            or not isinstance(scope["profile"], dict) or not scope["profile"]):
        raise ValueError("Unsupported strict profile")
    files = scope["files"]
    trees = scope["trees"]
    if "configGuard" in scope:
        check_artifact(scope["configGuard"])
    required_files = {"java", "javaModules", "verifier", "runtimePolicy"}
    required_files.add("producer" if mode == "full" else "candidate")
    required_trees = {"input", "originalSource", "validation"}
    if scope["profile"].get("gate", "strict") in {"strict", "library", "client"}:
        required_trees.add("pristineWorld")
    if (not required_files <= files.keys() or not required_trees <= trees.keys()
            or ("runtimePlatform" not in trees and "runtimeClasspaths" not in scope)):
        raise ValueError("Strict cache scope is missing required inputs")
    # Generated builds and session workspaces are outside the source roots being compared.
    excluded = {"input": SOURCE_SCRATCH, "originalSource": SOURCE_SCRATCH, "candidateProject": SOURCE_SCRATCH,
                "validation": SOURCE_SCRATCH | {"README.md"}}
    result = {
        key: scope[key] for key in ("case", "target", "mode", "sourceModule", "profile")
    }
    if scope["profile"].get("gate", "strict") in {"client", "strict", "library"}:
        result["dimensionContract"] = dimensions.live_contract()
    result["files"] = {
        role: file_sha(file) for role, file in files.items() if role != "producer" or mode == "full"
    }
    if mode == "native" and not scope["profile"].get("byteSensitive", False):
        candidate = Path(files["candidate"])
        if candidate.suffix.lower() == ".jar" and zipfile.is_zipfile(candidate):
            result["candidateContents"] = runtime_payload(candidate)
            if file_sha(candidate) != result["files"]["candidate"]:
                raise ValueError("Candidate changed during payload verification")
    result["trees"] = {
        role: tree_sha(root, excluded.get(role, ()), normalize_provenance=role == "candidateProject" and mode == "native")
        for role, root in trees.items()
    }
    dependencies = scope["runtimeDependencies"]
    if not isinstance(dependencies, dict):
        raise ValueError("Runtime dependency roles must be explicit")
    result["diagnosticReader"] = file_sha(Path(diagnostics.__file__))
    result["runtimeDependencies"] = {role: file_sha(jar) for role, jar in dependencies.items()}
    # The cache serializer sorts object keys. Bind the classpath order independently.
    result["orderedRuntimePins"] = list(result["runtimeDependencies"].values())
    if "runtimeClasspaths" in scope:
        runtime = read(scope["runtimeClasspaths"])
        @cache
        def runtime_file(path):
            return tree_sha(path) if Path(path).is_dir() else file_sha(path)

        result["runtimeClasspaths"] = {}
        for lane, inventory in runtime["runs"].items():
            java = Path(inventory["java"])
            result["runtimeClasspaths"][lane] = {
                "java": runtime_file(java), "javaModules": runtime_file(java.parent.parent / "lib/modules"),
                "files": [[Path(path).name, runtime_file(Path(path))] for path in inventory["files"]],
            }
        assets = Path(runtime["assetRoot"])
        index = assets / "indexes" / (runtime["assetIndex"] + ".json")
        object_ids = sorted({entry["hash"] for entry in read(index)["objects"].values()})
        if any(len(key) != 40 or any(c not in "0123456789abcdef" for c in key) for key in object_ids):
            raise ValueError("Invalid runtime asset hash")
        result["assets"] = {
            "index": file_sha(index),
            "objects": digest([file_sha(assets / "objects" / key[:2] / key) for key in object_ids]),
        }
    return result


def artifact(path):
    return {"path": str(Path(path).absolute()), "sha256": file_sha(path)}


def check_artifact(record):
    if file_sha(record["path"]) != record["sha256"]:
        raise ValueError(f"Sealed evidence changed: {record['path']}")


def validate_acceptance(scope, accepted):
    gate = scope["profile"].get("gate", "strict")
    if gate in LANES:
        if (accepted["schema"] != NATIVE_LANE or accepted["passed"] is not True
                or accepted["target"] != scope["target"] or accepted["modId"] != scope["case"]
                or accepted["lane"] != gate or accepted["sourceModule"] != scope["sourceModule"]
                or accepted["candidate"]["sha256"] != scope["files"]["candidate"]):
            raise ValueError("Receipt does not bind this native lane and candidate")
        check_artifact(accepted["candidate"])
        check_artifact(accepted["run"])
        result = verify_lane(Path(accepted["run"]["path"]).parent, gate, accepted["candidate"]["sha256"], scope["case"])
        check_runtime_pins(scope, result)
        return
    if gate in {"candidate", "headless"}:
        required = {"server"} if gate == "candidate" else {"server", "gametest"}
        if (accepted["schema"] != CHECKPOINT or accepted["passed"] is not True
                or accepted["scope"] != gate or accepted["target"] != scope["target"]
                or accepted["modId"] != scope["case"] or accepted["sourceModule"] != scope["sourceModule"]
                or set(accepted["lanes"]) != required or accepted["build"] != "passed"
                or accepted["candidate"]["sha256"] != scope["files"]["candidate"]):
            raise ValueError("Receipt is not a complete checkpoint for this scope")
        verify_records({k: v for k, v in accepted.items() if k != "producer"})
        for name, receipt in accepted["lanes"].items():
            check_artifact(receipt)
            lane = verify_lane(Path(receipt["path"]).parent, name, accepted["candidate"]["sha256"], scope["case"])
            check_runtime_pins(scope, lane)
        return
    if gate == "library":
        if (accepted["schema"] != LIBRARY or accepted["passed"] is not True
                or accepted["target"] != scope["target"] or accepted["testMod"]["modId"] != scope["case"]
                or accepted["testMod"]["jar"]["sha256"] != scope["files"]["candidate"]
                or accepted["library"]["sha256"] != scope["files"]["library"]
                or accepted["verifier"]["sha256"] != scope["files"]["verifier"]
                or set(accepted["lanes"]) != LANES):
            raise ValueError("Receipt is not a complete library gate for this scope")
        verify_records({k: v for k, v in accepted.items() if k != "producer"})
        for name, lane in accepted["lanes"].items():
            check_native_lane(scope, name, lane, accepted["testMod"]["jar"]["sha256"])
        return
    if (accepted["schema"] != ACCEPTANCE or accepted["passed"] is not True
            or accepted["target"] != scope["target"] or accepted["modId"] != scope["case"]
            or accepted["sourceModule"].removeprefix(":").replace(":", "/")
            != scope["sourceModule"].removeprefix(":").replace(":", "/") or set(accepted["lanes"]) != LANES
            or not accepted.get("directData", {}).get("native")):
        raise ValueError("Receipt is not a complete acceptance for the strict scope")
    for binding in ("producer", "candidate"):
        expected = scope["files"].get(binding)
        if expected is not None and accepted[binding]["sha256"] != expected:
            raise ValueError(f"Acceptance names a different {binding}")
    check_artifact(accepted["candidate"])
    check_artifact(accepted["verifier"])
    verify_records({key: value for key, value in accepted.items() if key != "producer" or scope["mode"] == "full"})
    if scope["files"]["verifier"] != accepted["verifier"]["sha256"]:
        raise ValueError("Acceptance used a different verifier")
    for dependency in accepted["verifierDependencies"]:
        check_artifact(dependency)
    if accepted.get("inheritedExcludedBuildTasks") or accepted.get("inheritedBuildEvidence"):
        evidence = accepted.get("inheritedBuildEvidence")
        if not evidence or evidence["verifier"]["sha256"] != scope["files"].get("failureVerifier"):
            raise ValueError("Missing current inherited build evidence")
        proof = Path(evidence["proof"]["path"])
        if read(proof) != evidence["records"]:
            raise ValueError("Inherited build evidence differs from its proof")
        source = Path(evidence["records"]["inputRoot"])
        module = scope["sourceModule"].removeprefix(":").replace(":", "/")
        if tree_sha(source, SOURCE_SCRATCH) != scope["trees"]["input"]:
            raise ValueError("Different upstream source for inherited failures")
        records = inherited_excluded_build_tasks(
            read(accepted["archiveRecord"]["path"]), proof,
            Path(accepted["buildLog"]["path"]).read_text(encoding="utf-8-sig"),
            source, module_directory(source, module), module)
        if records != accepted["inheritedExcludedBuildTasks"]:
            raise ValueError("Inherited exclusions differ from the verified task list")
    direct = accepted["directData"]
    check_artifact(direct["report"])
    data_audit = read(direct["report"]["path"])
    check_artifact(direct["native"]["receipt"])
    data_readback = read(direct["native"]["receipt"]["path"])
    candidate_hash = accepted["candidate"]["sha256"]
    if (data_audit["passed"] is not True or data_audit["jar"]["sha256"] != candidate_hash
            or data_readback["candidateJarSha256"] != candidate_hash or data_readback["failures"]):
        raise ValueError("Direct resource evidence does not match the accepted candidate")
    for name, lane in accepted["lanes"].items():
        check_native_lane(scope, name, lane, candidate_hash)


def check_native_lane(scope, name, lane, candidate_hash):
    if (lane["passed"] is not True or lane["unknownLogFindingCount"] != 0 or lane["processStartCount"] != 1
            or lane["worldLoadCount"] != 1):
        raise ValueError("Acceptance contains an incomplete native lane")
    check_artifact(lane["receipt"])
    run = read(lane["receipt"]["path"])
    evidence = run["artifacts"]
    required = NATIVE_EVIDENCE | {"stagingReceipt"}
    if name == "client":
        required.add("pristineWorldPostRunReceipt")
    if run["passed"] is not True or run["lane"] != name or any(not evidence.get(role) for role in required):
        raise ValueError(f"Missing native evidence for {name}")
    for record in evidence.values():
        if record is not None:
            check_artifact(record)
    audit = read(evidence["logAuditReceipt"]["path"])
    diagnostics.verify_native_diagnostics(audit, name, evidence)
    vanilla_sound_evidence.verify_audit(audit, read(evidence["harnessReceipt"]["path"]),
                                        Path(evidence["logAuditReceipt"]["path"]).parent)
    staging = read(evidence["stagingReceipt"]["path"])
    if (staging["targetJarSha256"] != candidate_hash or staging["lane"] != name
            or staging["targetModId"] != scope["case"]):
        raise ValueError(f"The {name} lane staged a different candidate")
    if name == "client":
        proof = dimensions.verify_sealed_client(run, candidate_hash)
        if proof != lane.get("dimensionVisits"):
            raise ValueError("Cached strict receipt lacks matching dimension evidence")
    check_runtime_pins(scope, lane)


def check_runtime_pins(scope, lane):
    observed = [item["sha256"] for item in lane["pinnedRuntimeDependencies"]]
    if observed != scope["orderedRuntimePins"]:
        raise ValueError("Acceptance and strict scope have different runtime dependencies")


def lookup(current, cache):
    try:
        entry = read(cache)
        if entry["schema"] != SCHEMA or entry["fingerprint"] != reuse_key(current):
            return None
        check_artifact(entry["accepted"])
        accepted = read(entry["accepted"]["path"])
        original = entry["components"]
        if reuse_key(original) != reuse_key(current):
            return None
        if original["files"].get("candidate") != current["files"].get("candidate"):
            tested = accepted["candidate"] if "candidate" in accepted else accepted["testMod"]["jar"]
            check_artifact(tested)
            if runtime_payload(tested["path"]) != current["candidateContents"]:
                return None
        validate_acceptance(original, accepted)
        return entry["accepted"]
    except (AssertionError, KeyError, OSError, ValueError, TypeError, zipfile.BadZipFile):
        return None


def remember(scope, receipt, cache, before):
    current = fingerprint(scope)
    if current != before:
        raise ValueError("The strict scope changed during the run")
    accepted = read(receipt)
    validate_acceptance(current, accepted)
    entry = {"schema": SCHEMA, "fingerprint": reuse_key(current), "components": current, "accepted": artifact(receipt)}
    cache = Path(cache)
    cache.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=cache.parent, delete=False) as stream:
        pending = Path(stream.name)
        json.dump(entry, stream, indent=2, sort_keys=True)
        stream.write("\n")
        stream.flush()
        os.fsync(stream.fileno())
    os.replace(pending, cache)
    return entry["accepted"]


def run_case(scope, cache, receipt=None, command=(), reuse_only=False):
    before = None
    cache_error = None
    try:
        before = fingerprint(scope)
    except (KeyError, OSError, ValueError, TypeError) as failure:
        cache_error = str(failure)
    cached = lookup(before, cache) if before is not None else None
    if cached is not None:
        accepted = read(cached["path"])
        return {"passed": True, "reused": True, "mode": scope["mode"], "accepted": cached,
                "candidateSha256": accepted["candidate"]["sha256"]}
    if reuse_only:
        return {"passed": False, "reused": False, "exitCode": 3, "cacheError": cache_error}
    if before is None:
        return {"passed": False, "reused": False, "exitCode": 2, "cacheError": cache_error}
    if not command or receipt is None:
        raise ValueError("A fresh receipt path and test command are required on a cache miss")
    if Path(receipt).exists():
        raise ValueError("A new strict run needs a fresh acceptance path")
    run = subprocess.run(command, check=False)
    if run.returncode:
        return {"passed": False, "reused": False, "exitCode": run.returncode}
    try:
        accepted = remember(scope, receipt, cache, before)
    except (AssertionError, KeyError, OSError, ValueError, TypeError) as failure:
        return {"passed": False, "reused": False, "exitCode": 2, "cacheError": str(failure)}
    return {"passed": True, "reused": False, "mode": scope["mode"], "accepted": accepted,
            "candidateSha256": read(receipt)["candidate"]["sha256"], "cached": True}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--scope", type=Path, required=True)
    parser.add_argument("--cache", type=Path, required=True)
    parser.add_argument("--receipt", type=Path)
    parser.add_argument("--reuse-only", action="store_true")
    parser.add_argument("command", nargs=argparse.REMAINDER)
    args = parser.parse_args(argv)
    command = args.command[1:] if args.command[:1] == ["--"] else args.command
    result = run_case(read(args.scope), args.cache, args.receipt, command, args.reuse_only)
    print(json.dumps(result))
    return result.get("exitCode", 0)


if __name__ == "__main__":
    raise SystemExit(main())
