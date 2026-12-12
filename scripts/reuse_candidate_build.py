"""Locate a verified prior assembly of the same project for another native integration profile.

A failed runtime lane does not invalidate successful assembly or datagen. No runtime
or acceptance status is copied. The native lane caches and final verifier run as usual.
"""
import json
import sys
from pathlib import Path
from zipfile import ZipFile, BadZipFile

from verify_neo2612_acceptance import inherited_excluded_build_tasks, module_directory

from strict_case_cache import SOURCE_SCRATCH, file_sha, read, tree_sha


def check(value, reason):
    if not value:
        raise ValueError(reason)


def verify_artifacts(node):
    if isinstance(node, list):
        for item in node:
            verify_artifacts(item)
    elif isinstance(node, dict):
        if {"path", "sha256"} <= node.keys():
            check(file_sha(node["path"]) == node["sha256"], f"changed assembly artifact {node['path']}")
        for item in node.values():
            verify_artifacts(item)


def verified_manifest(result):
    """Only the run-local path of a proven registry receipt may differ between profiles."""
    verify_artifacts({k: v for k, v in result.items() if k != "runtimeReceipt"})
    manifest = Path(result["manifest"]["path"]).resolve(strict=True)
    payload = read(manifest)
    registry = result.get("runtimeReceipt")
    check(registry == payload.get("source", {}).get("runtimeReceipt"), "registry proof and manifest disagree")
    if not registry:
        return result["manifest"]["sha256"]
    path = Path(registry["path"])
    check(not path.is_absolute() and ".." not in path.parts and
          path.parts == ("build", "route-candidates", manifest.parent.name, path.name),
          "registry receipt outside its run")
    check(file_sha(manifest.parent / path.name) == registry["sha256"], "registry receipt changed")
    del payload["source"]["runtimeReceipt"]["path"]
    return payload


def source_matches(root, module, snapshot, direct, generated):
    # The direct jar is assembled before native datagen updates src/generated.
    # Reconstruct only those exact resource bytes, keeping every other source
    # and build file in the original digest. No prior digest match means no reuse.
    if tree_sha(root, SOURCE_SCRATCH, normalize_provenance=True) == snapshot:
        return True
    if not generated.get("applicable"):
        return False
    resources = module / "src/generated/resources"
    outputs = generated["files"]
    check(isinstance(outputs, dict) and outputs, "no generated output inventory")
    check(all(file_sha(resources / name) == sha for name, sha in outputs.items()), 'missing or changed datagen file')
    restored = {}
    with ZipFile(direct) as jar:
        entries = set(jar.namelist())
        for file in resources.rglob("*"):
            if not file.is_file():
                continue
            path = file.relative_to(resources).as_posix()
            rel = file.relative_to(root).as_posix()
            if path.startswith(".cache/") and len(path) == 47 and all(c in "0123456789abcdef" for c in path[7:]):
                restored[rel] = None
            elif path in outputs:
                check(file_sha(file) == outputs[path], "generated resource drift")
                restored[rel] = jar.read(path) if path in entries else None
    return tree_sha(root, SOURCE_SCRATCH, normalize_provenance=True, original_bytes=restored) == snapshot


def match(prior, current, java):
    previous = read(prior)
    for key in ("schema", "projectRoot", "moduleRoot", "sourceModule", "inputRoot", "originalSourceRoot",
                "modId", "libraryGate", "runnerOs", "offline"):
        check(previous[key] == current[key], f"different {key}")
    check(not previous["libraryGate"] and previous["producer"]["sha256"] == current["producer"]["sha256"],
          "different producer or library gate")
    steps = previous["steps"]
    for key in ("expected-content-manifest", "direct-build", "datagen", "build"):
        check(steps[key]["passed"] is True, f"missing successful {key}")
        if key != "expected-content-manifest":
            verify_artifacts(steps[key]["result"])
    check(verified_manifest(steps["expected-content-manifest"]["result"]) ==
          verified_manifest(current["steps"]["expected-content-manifest"]["result"]), "different content manifest")
    snapshot = read(prior.parent / "strict-cache-fingerprint.json")
    check(snapshot["case"] == current["modId"] and snapshot["target"] == "neoforge@26.1.2", "different target")
    for name, file in (("java", java), ("javaModules", java.parent.parent / "lib/modules")):
        check(snapshot["files"][name] == file_sha(file), "changed JDK")
    for role, key in (("input", "inputRoot"), ("originalSource", "originalSourceRoot")):
        check(tree_sha(current[key], SOURCE_SCRATCH) == snapshot["trees"][role], f"{role} changed")
    project = Path(current["projectRoot"])
    module = Path(current["moduleRoot"])
    build = steps["build"]["result"]
    if build.get("inheritedBuildTasksProof") or build.get("inheritedExcludedTasks"):
        source = Path(current["inputRoot"])
        inherited_excluded_build_tasks(
            read(build["archiveExport"]["path"]), Path(build["inheritedBuildTasksProof"]["path"]),
            Path(build["buildLog"]["path"]).read_text(encoding="utf-8-sig"), source,
            module_directory(source, current["sourceModule"]), current["sourceModule"])
    check({Path(entry["path"]).resolve() for entry in build["builtArchives"]} ==
          {jar.resolve() for jar in (module / "build/libs").glob("*.jar")}, "ambiguous archive inventory")
    direct = steps["direct-build"]["result"]
    check(snapshot["files"]["candidate"] == direct["jar"]["sha256"], "different direct archive")
    check(read(direct["data"]["path"])["provenance"]["sha256"] == file_sha(module / "MODPORTER-PROVENANCE.json"),
          "changed candidate provenance")
    generated = read(steps["datagen"]["result"]["evidence"]["path"])
    check(generated["passed"] is True and Path(generated["candidate"]).samefile(project), "different datagen project")
    if generated.get("applicable"):
        check(file_sha(generated["runtimeLog"]) == generated["runtimeLogSha256"], "changed datagen log")
        verify_artifacts(generated.get("logAudit"))
    if "packagedSourceSha256" in build:
        check(build["packagedSourceSha256"] == tree_sha(project, SOURCE_SCRATCH),
              "source does not match the packaged project fingerprint")
    else:
        check(source_matches(project, module, snapshot["trees"]["candidateProject"], direct["jar"]["path"], generated),
              "source does not reproduce the pre-datagen fingerprint")
    return prior


def find(ledger, java):
    current = read(ledger)
    reasons = []
    for candidate in sorted(ledger.parent.parent.glob("*/route-candidate.json"), reverse=True):
        if candidate == ledger or candidate.is_symlink():
            continue
        try:
            if read(candidate).get("projectRoot") != current["projectRoot"]:
                continue
            return match(candidate, current, java)
        except (KeyError, ValueError, TypeError, OSError, BadZipFile) as error:
            reasons.append(f"{candidate.parent.name}: {error}")
    raise ValueError("No verified prior assembly. " + " | ".join(reasons[:3]))


if __name__ == "__main__":
    if sys.argv[1] == "--hash-project":
        print(tree_sha(Path(sys.argv[2]), SOURCE_SCRATCH))
    else:
        print(json.dumps({"ledger": str(find(Path(sys.argv[1]).resolve(strict=True), Path(sys.argv[2])))}))
