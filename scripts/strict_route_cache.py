"""Check or retain an exact 26.1.2 strict receipt for the route runner."""

import argparse
import hashlib
import os
import json
from pathlib import Path

from strict_case_cache import (reuse_key, LANES, SOURCE_SCRATCH, check_artifact, digest, file_sha,
                               fingerprint, lookup, read, remember, tree_sha)


def registry_scope(scope):
    """Bind the full item manifest and the receipt contents without its per-run location."""
    if scope.get("mode") != "native":
        return scope
    role = "expectedContent" if scope["profile"].get("gate") in LANES else "contentManifest"
    path = scope.get("files", {}).get(role)
    if not path:
        return scope
    manifest = read(path)
    proof = manifest.get("source", {}).get("runtimeReceipt")
    if not proof or manifest.get("derivationRule") != "modporter.runtime-registry-receipt.v1":
        return scope
    from reuse_candidate_build import verified_manifest
    actual = file_sha(path)
    settings = scope["profile"].get("settings", {})
    if settings.get("expectedContentManifestSha256", actual) != actual:
        raise ValueError("Runtime configuration names a different item manifest")
    normalized = verified_manifest({"manifest": {"path": path, "sha256": actual}, "runtimeReceipt": proof})
    files = dict(scope["files"])
    del files[role]
    files["runtimeRegistry"] = str(Path(path).parent / Path(proof["path"]).name)
    profile = dict(scope["profile"], registryManifest=digest(normalized))
    if "expectedContentManifestSha256" in settings:
        profile["settings"] = dict(settings, expectedContentManifestSha256=digest(normalized))
    return dict(scope, files=files, profile=profile)


def effective_scope(scope):
    scope = registry_scope(scope)
    profile = scope["profile"]
    if (scope["mode"] == "native" and profile.get("gate") in LANES
            and "runtimeClasspaths" in scope and isinstance(profile.get("offline"), bool)):
        # Offline selects the Gradle resolution mode. The resolved runtime bytes,
        # effective config and platform are already part of every native lane fingerprint.
        return {**scope, "profile": {key: value for key, value in profile.items() if key != "offline"}}
    return scope


def bound_source_sdk(project):
    """Validate the raw inventory, retaining ordered artifacts and every resolver setting."""
    raw_project = Path(project)
    project = raw_project.resolve(strict=True)
    proof = project / "MODPORTER-PROVENANCE.json"
    inventory = project / ".modporter/source-sdk/inventory-current.json"
    provenance = read(proof)
    source_hash = provenance["migration"]["sourceSdkInventorySha256"]
    payload = inventory.read_bytes()
    if inventory.is_symlink() or proof.is_symlink() or hashlib.sha256(payload).hexdigest() != source_hash:
        raise ValueError("Unbound source SDK inventory")
    sdk = json.loads(payload)
    timing = sdk["resolution"]
    if (sdk["schema"] != "modporter.source-classpath.v1" or not sdk["artifacts"] or
            timing["schema"] != "modporter.resolution-watchdog.v1" or timing["exited"] is not True):
        raise ValueError("Missing completed SDK resolution")
    # Elapsed time and the location of a copied project do not affect compilation.
    # Keep the stall/cap limits, external locations, artifact order and source sets.
    for name in ("elapsedSeconds", "longestSilenceSeconds"):
        value = timing.pop(name)
        if type(value) not in (int, float) or not 0 <= value < float("inf"):
            raise ValueError("Invalid SDK timing evidence")
    for entry in sdk["artifacts"] + sdk.get("sourceSetArtifacts", []):
        if (not isinstance(entry.get("path"), str) or not isinstance(entry.get("sha256"), str)
                or len(entry["sha256"]) != 64 or set(entry["sha256"]) - set("0123456789abcdef")):
            raise ValueError("Missing SDK artifact digest")
        for key in ("path", "packedFrom"):
            if key not in entry:
                continue
            path = Path(entry[key])
            if not path.is_absolute() or ".." in path.parts:
                raise ValueError("Unbound SDK artifact location")
            if path.is_relative_to(raw_project):
                entry[key] = {"projectRelative": path.relative_to(raw_project).as_posix()}
            else:
                resolved = path.resolve()
                if resolved.is_relative_to(project):
                    entry[key] = {"projectRelative": resolved.relative_to(project).as_posix()}
    return provenance, digest(sdk)


def relocated_receipt(scope, current, cache):
    """Reconstruct a historical native key only when the SDK proof was relocated.

    The immutable original acceptance is still validated by lookup(). Never
    change a receipt, its recorded producer, or either raw SDK inventory.
    """
    if (current["mode"] != "native" or current["profile"].get("gate") != "strict"
            or "candidateProject" not in current["trees"]):
        return None
    project = Path(scope["trees"]["candidateProject"])
    for path in cache.glob("*.json"):
        try:
            if len(path.stem) != 64 or path.is_symlink():
                continue
            entry = read(path)
            previous = entry["components"]
            # Compare everything except the converted project tree before
            # opening its archived metadata. In particular the JAR must match.
            historical = previous["trees"]["candidateProject"]
            if (historical == current["trees"]["candidateProject"] or
                    previous != {**current, "trees": {**current["trees"], "candidateProject": historical}}
                    or reuse_key(previous) != path.stem):
                continue
            prior_dir = Path(entry["accepted"]["path"]).parent
            prior = read(prior_dir / "strict-cache-scope.json")
            old_proof, old_sdk = bound_source_sdk(prior["trees"]["candidateProject"])
            proof, sdk = bound_source_sdk(project)
            if (sdk != old_sdk or proof["migration"]["sourceSdkInventorySha256"] ==
                    old_proof["migration"]["sourceSdkInventorySha256"] or
                    tree_sha(project, SOURCE_SCRATCH, True) != current["trees"]["candidateProject"]):
                continue
            # Only substitute the verified old inventory digest. Reconstruct
            # the exact old tree with the regular producer normalization.
            proof.pop("generator", None)
            proof["migration"]["sourceSdkInventorySha256"] = old_proof["migration"]["sourceSdkInventorySha256"]
            raw = json.dumps(proof, ensure_ascii=False, sort_keys=True, separators=(",", ":")).encode("utf-8")
            if tree_sha(project, SOURCE_SCRATCH, True, original_bytes={"MODPORTER-PROVENANCE.json": raw}) != historical:
                continue
            result = lookup(previous, path)
            if result is not None and bound_source_sdk(project)[1] == sdk:
                return result
        except (AssertionError, AttributeError, OSError, KeyError, ValueError, TypeError):
            continue
    return None


def lookup_receipt(current, cache, scope=None):
    result = lookup(current, cache / (reuse_key(current) + ".json"))
    if result is None and "candidateContents" in current:
        # Older records are usable only with the exact original bytes.
        legacy = {k: v for k, v in current.items() if k != "candidateContents"}
        result = lookup(legacy, cache / (digest(legacy) + ".json"))
    if result is None and scope is not None:
        result = relocated_receipt(scope, current, cache)
    profile = current["profile"]
    if (result is not None or current["mode"] != "native" or profile.get("gate") not in LANES
            or "runtimeClasspaths" not in current or "offline" in profile):
        return result
    # Retain access to receipts sealed before the resolution flag was normalized.
    for offline in (False, True):
        historical = {**current, "profile": {**profile, "offline": offline}}
        result = lookup(historical, cache / (reuse_key(historical) + ".json"))
        if result is not None:
            return result
    return None


def packaged_fingerprint(scope, before, current, receipt):
    """Bind a changed candidate tree only to the sealed post-datagen project.

    The running mod is the pre-datagen archive. The canonical build can replace
    generated resources on disk. Never index a new tree under the old key, or
    accept a change to any other input or a change after the build was sealed.
    """
    if before == current:
        return before
    if before["mode"] != "native" or before["profile"].get("gate") != "strict":
        raise ValueError("The strict scope changed during the run")
    updated = {**before, "trees": {**before["trees"], "candidateProject": current["trees"]["candidateProject"]}}
    if updated != current:
        raise ValueError("Inputs other than the packaged project changed during the run")
    project = Path(scope["trees"]["candidateProject"])
    ledger = read(receipt.parent / "route-candidate.json")
    steps = ledger["steps"]
    for step in ("direct-build", "datagen", "build", "acceptance"):
        if steps[step]["passed"] is not True:
            raise ValueError(f"Missing passing {step} step")
    record = steps["acceptance"]["result"]["receipt"]
    check_artifact(record)
    accepted = read(receipt)
    canonical = steps["build"]["result"]
    data = steps["datagen"]["result"]["evidence"]
    data_record = read(data["path"])
    generated = data_record.get("applicable") is True
    if not generated:
        # NeoGradle's JUnit launch can create two argument files outside build/.
        # Require an exact match of the rest of the original project. The new key
        # still includes every byte of both files, including the launch classpath.
        launch_files = {f"runs/junit/junit_{kind}_args.txt": None for kind in ("jvm", "test")}
        if (data_record.get("applicable") is not False or data_record.get("passed") is not True
                or tree_sha(project, SOURCE_SCRATCH, True, original_bytes=launch_files)
                != before["trees"]["candidateProject"]):
            raise ValueError("Unexpected project change without native datagen")
    if not (ledger["passed"] is True and ledger["scope"] == "strict"
            and Path(ledger["projectRoot"]).samefile(project) and Path(record["path"]).samefile(receipt)
            and canonical["packagedSourceSha256"] == tree_sha(project, SOURCE_SCRATCH)
            and ledger["producer"]["sha256"] == accepted["producer"]["sha256"]
            and steps["direct-build"]["result"]["jar"]["sha256"] == accepted["candidate"]["sha256"]
            == current["files"]["candidate"]
            and canonical["jar"]["sha256"] == accepted["postDatagenBuild"]["sha256"]
            and data["sha256"] == accepted["datagenEvidence"]["sha256"] == file_sha(data["path"])):
        raise ValueError("A changed project is not the verified datagen output")
    return updated


def retain(scope, before, receipt, cache):
    # The caller holds the original scope lease. A second key must have its own
    # lease. Match Open-StrictReceiptCache's SHA over the serialized snapshot.
    project = scope["trees"].get("candidateProject")
    if (scope["mode"] != "native" or scope["profile"].get("gate") != "strict" or not project or
            before["trees"]["candidateProject"] == tree_sha(project, SOURCE_SCRATCH, normalize_provenance=True)):
        return remember(scope, receipt, cache / (reuse_key(before) + ".json"), before)
    current = packaged_fingerprint(scope, before, fingerprint(scope), receipt)
    target = cache / (reuse_key(current) + ".json")
    if current == before:
        raise ValueError("Candidate project changed during the post-build check")
    lock_id = reuse_key(current)
    with (cache / (lock_id + ".lock")).open("a+b") as lease:
        if os.name == "nt":
            import msvcrt
            lease.seek(0)
            msvcrt.locking(lease.fileno(), msvcrt.LK_NBLCK, 1)
        else:
            import fcntl
            fcntl.flock(lease, fcntl.LOCK_EX | fcntl.LOCK_NB)
        existing = lookup_receipt(current, cache)
        if existing is not None:
            return existing
        return remember(scope, receipt, target, current)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("scope", type=Path)
    parser.add_argument("cache", type=Path)
    parser.add_argument("snapshot", type=Path)
    operation = parser.add_mutually_exclusive_group()
    operation.add_argument("--receipt", type=Path)
    operation.add_argument("--recheck", action="store_true")
    args = parser.parse_args()
    try:
        scope = read(args.scope)
        if args.receipt is not None or args.recheck:
            current = read(args.snapshot)
            # Earlier invocations can finish sealing their original immutable snapshot.
            if "runtimeRegistry" in current.get("files", {}):
                scope = effective_scope(scope)
            elif "offline" not in current["profile"]:
                # An older lease already has the exact, unnormalized manifest key.
                scope = {**scope, "profile": {k: v for k, v in scope["profile"].items() if k != "offline"}}
            if args.receipt is not None:
                result = retain(scope, current, args.receipt, args.cache)
            else:
                result = lookup_receipt(current, args.cache, scope)
                if result is not None and fingerprint(scope) != current:
                    raise ValueError("The strict scope changed while waiting to reuse it")
        else:
            current = fingerprint(effective_scope(scope))
            with args.snapshot.open("x", encoding="utf-8") as stream:
                json.dump(current, stream, sort_keys=True)
            result = None
        print(json.dumps(result))
    except (AssertionError, OSError, ValueError, KeyError, TypeError) as error:
        print(json.dumps({"unavailable": str(error)}))


if __name__ == "__main__":
    main()
