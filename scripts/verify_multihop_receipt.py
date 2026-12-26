"""Standalone fail-closed verifier for modporter.multihop-receipt.v1 provenance receipts."""
import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[1]
if str(ROOT / "scripts") not in sys.path:
    sys.path.insert(0, str(ROOT / "scripts"))

import components
from rules import MINECRAFT_STEPS as RULES_MINECRAFT_STEPS
from strict_artifacts import fingerprint, sha256

# Extends rules.MINECRAFT_STEPS with Wave 3 target 26.2, matching MinecraftVersionLadder.STEPS.
MULTIHOP_MINECRAFT_STEPS = (
    RULES_MINECRAFT_STEPS
    if any("26.2" in step for step in RULES_MINECRAFT_STEPS)
    else RULES_MINECRAFT_STEPS + (("26.2",),)
)
STEP_BY_VERSION = {version: idx for idx, step in enumerate(MULTIHOP_MINECRAFT_STEPS) for version in step}

RECEIPT_SCHEMA = "modporter.multihop-receipt.v1"
BUNDLE_SCHEMA = "modporter.multihop-bundle.v1"
PLAN_SCHEMA = "modporter.multihop-plan.v1"
PLAN_SCHEMA_PATH = ROOT / "docs" / "schemas" / "multihop-plan.v1.schema.json"
RECEIPT_SCHEMA_PATH = ROOT / "docs" / "schemas" / "multihop-receipt.v1.schema.json"
BUNDLE_SCHEMA_PATH = ROOT / "docs" / "schemas" / "multihop-bundle.v1.schema.json"
SHA256_RX = re.compile(r"^[a-f0-9]{64}$")
ZERO_SHA256 = "0" * 64
COORD_RX = re.compile(r"^(forge|neoforge|fabric)@([0-9][A-Za-z0-9.+_-]*)$")
PROJECT_COPY_GENERATED_DIRS = frozenset({
    ".git", ".gradle", "build", "out", "run", "run-client", "run-server", "runs"
})
VALID_LOADERS = frozenset({"forge", "neoforge", "fabric"})
VALID_ROUTE_TO_COMPONENT_STATUS = {
    "AVAILABLE": "STABLE",
    "EXPERIMENTAL": "EXPERIMENTAL",
    "PLANNED": "PLANNED",
}
VALID_SDK_STATUSES = frozenset({"NOT_REQUIRED", "VERIFIED", "MISSING", "INVALID", "UNEXPECTED"})
VALID_ADJACENCY_KINDS = frozenset({
    "ADJACENT_VERSION_STEP",
    "SAME_VERSION_CROSS_LOADER",
    "NON_ADJACENT_REFUSED",
})
VALID_REFUSAL_CODES = frozenset({
    "IDENTICAL_ENDPOINTS",
    "SINGLE_HOP_ONLY",
    "NO_REGISTERED_PATH",
    "UNREGISTERED_EDGE",
    "DISCONTIGUOUS_CHAIN",
    "VERSION_SKIP_REJECTED",
    "CYCLE_DETECTED",
    "PLANNED_EDGE_DISABLED",
    "EXPERIMENTAL_FLAG_REQUIRED",
    "MISSING_SDK_LOCK_MAP",
    "MISSING_SDK_LOCK_ENTRY",
    "INVALID_SDK_LOCK",
    "UNEXPECTED_SDK_LOCK",
    "SOURCE_INSPECTION_CONFLICT",
})


def _require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def _validate_sha256(value: object, label: str) -> str:
    _require(
        isinstance(value, str) and bool(SHA256_RX.fullmatch(value)) and value != ZERO_SHA256,
        f"Invalid or zero SHA-256 for {label}: {value!r}",
    )
    return value


def _is_non_symlink_regular_file(path: Path) -> bool:
    return path.exists() and not path.is_symlink() and path.is_file()


def _require_non_symlink_dir(path: Path, label: str) -> Path:
    _require(
        path.exists() and not path.is_symlink() and path.is_dir(),
        f"Expected an existing non-symlink directory for {label}: {path}",
    )
    canonical = path.resolve(strict=True)
    if getattr(path, "is_junction", lambda: False)():
        raise ValueError(f"Junction directory refused for {label}: {path}")
    return canonical


def _parse_coordinate(value: object, label: str) -> tuple[str, str]:
    _require(isinstance(value, str), f"Expected coordinate string for {label}: {value!r}")
    match = COORD_RX.fullmatch(value)
    _require(match is not None, f"Invalid PlatformCoordinate for {label}: {value!r}")
    return match.group(1), match.group(2)


def _is_adjacent_minecraft(from_coord: str, to_coord: str) -> bool:
    from_loader, from_mc = _parse_coordinate(from_coord, "from")
    to_loader, to_mc = _parse_coordinate(to_coord, "to")
    start = STEP_BY_VERSION.get(from_mc)
    end = STEP_BY_VERSION.get(to_mc)
    if start is None or end is None:
        return False
    if start == end:
        return from_mc == to_mc and from_loader != to_loader
    return abs(start - end) == 1


def _resolve_receipt_path(receipt_base: Path, raw: object, label: str) -> Path:
    _require(isinstance(raw, str) and bool(raw.strip()), f"Receipt contains blank path for {label}")
    _require(all(ord(ch) >= 0x20 for ch in raw), f"Control character in receipt path refused for {label}")
    parsed = Path(raw)
    combined = parsed if parsed.is_absolute() else (receipt_base / parsed)
    return Path(os.path.normpath(str(combined)))


def _require_contained_no_symlink_components(
    resolved: Path,
    raw_root: Path,
    canonical_root: Path,
    label: str,
    *,
    allow_equal: bool = False,
) -> None:
    if resolved.is_relative_to(canonical_root):
        matched_root = canonical_root
    elif resolved.is_relative_to(raw_root):
        matched_root = raw_root
    else:
        raise ValueError(f"{label} escapes intermediateRoot (path traversal refused): {resolved}")
    if not allow_equal:
        _require(resolved != matched_root, f"{label} must reside strictly inside intermediateRoot: {resolved}")
    rel = resolved.relative_to(matched_root)
    current = canonical_root
    for part in rel.parts:
        if not part or part == ".":
            continue
        current = current / part
        if current.is_symlink() or getattr(current, "is_junction", lambda: False)():
            raise ValueError(f"Symbolic link or junction component refused for {label}: {current}")
        if os.path.lexists(current) and current.resolve(strict=True) != current:
            raise ValueError(f"Non-canonical or junction component refused for {label}: {current}")


def compute_directory_inventory_sha256(root: Path, *, exclude_project_copy_ignored: bool = False) -> str:
    """Deterministic directory SHA-256 inventory matching MultiHopComposer.hashDirectoryInventory."""
    canonical_root = _require_non_symlink_dir(Path(root), "inventory")
    entries: dict[str, str] = {}

    for current, dirnames, filenames in os.walk(canonical_root, topdown=True, followlinks=False):
        current_path = Path(current)
        if current_path.is_symlink() or getattr(current_path, "is_junction", lambda: False)():
            raise ValueError(f"Symbolic link or junction directory refused in inventory: {current_path}")
        if current_path.resolve(strict=True) != current_path:
            raise ValueError(f"Non-canonical directory refused in inventory: {current_path}")

        kept_dirs: list[str] = []
        for dirname in sorted(dirnames):
            child = current_path / dirname
            if child.is_symlink() or getattr(child, "is_junction", lambda: False)():
                raise ValueError(f"Symbolic link or junction directory refused in inventory: {child}")
            if child.resolve(strict=True) != child:
                raise ValueError(f"Non-canonical directory refused in inventory: {child}")
            if exclude_project_copy_ignored:
                parent_build = (
                    current_path == canonical_root
                    or _is_non_symlink_regular_file(current_path / "build.gradle")
                    or _is_non_symlink_regular_file(current_path / "build.gradle.kts")
                )
                if parent_build and dirname in PROJECT_COPY_GENERATED_DIRS:
                    continue
                if child == canonical_root / ".modporter" / "tmp":
                    continue
            kept_dirs.append(dirname)
        dirnames[:] = kept_dirs

        for filename in sorted(filenames):
            file_path = current_path / filename
            if file_path.is_symlink() or file_path.resolve(strict=True) != file_path:
                raise ValueError(f"Symbolic link file refused in inventory: {file_path}")
            if exclude_project_copy_ignored and current_path == canonical_root and filename == ".git":
                continue
            _require(file_path.is_file(), f"Non-regular file refused in inventory: {file_path}")
            rel = file_path.relative_to(canonical_root).as_posix()
            _require(all(ord(ch) >= 0x20 for ch in rel), f"Control character in path refused: {rel!r}")
            entries[rel] = sha256(file_path)

    _require(bool(entries), f"Directory inventory is empty: {root}")
    return fingerprint(entries)


def _verify_bound_file(
    receipt_base: Path,
    raw_intermediate_root: Path,
    intermediate_root: Path,
    raw_path: object,
    expected_sha: object,
    label: str,
) -> Path:
    digest = _validate_sha256(expected_sha, f"{label}Sha256")
    resolved = _resolve_receipt_path(receipt_base, raw_path, f"{label}Path")
    _require_contained_no_symlink_components(resolved, raw_intermediate_root, intermediate_root, label)
    _require(_is_non_symlink_regular_file(resolved), f"Missing or invalid {label} file: {resolved}")
    canonical = resolved.resolve(strict=True)
    _require(canonical.is_relative_to(intermediate_root), f"{label} file escapes intermediateRoot: {canonical}")
    actual = sha256(canonical)
    _require(actual == digest, f"Tampered {label} file: disk={actual}, receipt={digest}")
    return canonical


def _is_signed_jar_marker_name(name: str) -> bool:
    upper = name.upper()
    return upper.startswith("META-INF/") and (
        upper.endswith((".SF", ".RSA", ".DSA", ".EC"))
        or upper.startswith("META-INF/SIG-")
    )


def _is_canonical_jar_file_entry_name(name: str) -> bool:
    if not name or "\\" in name or name.startswith("/") or name.endswith("/"):
        return False
    key = PurePosixPath(name)
    if key.is_absolute() or ".." in key.parts or str(key) != name or name == ".":
        return False
    return all(part not in ("", ".", "..") for part in name.split("/"))


def _is_safe_jar_directory_entry_name(name: str) -> bool:
    if not name.endswith("/") or "\\" in name or name.startswith("/"):
        return False
    trimmed = name[:-1]
    if not trimmed:
        return False
    return all(part not in ("", ".", "..") for part in trimmed.split("/"))


def validate_jar_archive_strict(jar_path: Path) -> dict:
    """Strict ZIP/JAR archive validator matching scripts/strict_artifacts.py::runtime_payload and MultiHopComposer."""
    target = Path(jar_path)
    _require(not target.is_symlink(), f"Symbolic link JAR archive refused: {target}")
    _require(_is_non_symlink_regular_file(target), f"Expected an existing non-symlink regular JAR file: {target}")
    canonical = target.resolve(strict=True)
    signed = False
    seen_files: set[str] = set()
    ordered_files: list[str] = []
    try:
        with zipfile.ZipFile(canonical) as jar:
            for info in jar.infolist():
                name = info.filename
                if _is_signed_jar_marker_name(name):
                    signed = True
                _require(
                    not (info.flag_bits & 1),
                    f"Ambiguous JAR entry {name!r} (encrypted entry refused)",
                )
                if info.is_dir():
                    _require(_is_safe_jar_directory_entry_name(name), f"Ambiguous JAR entry {name!r}")
                    continue
                _require(_is_canonical_jar_file_entry_name(name), f"Ambiguous JAR entry {name!r}")
                _require(name not in seen_files, f"Ambiguous JAR entry {name!r} (duplicate entry refused)")
                seen_files.add(name)
                ordered_files.append(name)
    except zipfile.BadZipFile as exc:
        raise ValueError(f"Invalid or corrupt JAR archive ({canonical}): {exc}") from exc
    _require(bool(ordered_files), f"Empty JAR: {canonical}")
    return {"signed": signed, "fileEntries": ordered_files}


def compute_jar_runtime_payload_sha256(jar_path: Path) -> str:
    """Deterministic JAR runtime payload SHA-256 matching strict_artifacts.runtime_payload and MultiHopComposer."""
    inspection = validate_jar_archive_strict(jar_path)
    canonical = Path(jar_path).resolve(strict=True)
    if inspection["signed"]:
        return sha256(canonical)
    entries: dict[str, str] = {}
    try:
        with zipfile.ZipFile(canonical) as jar:
            for info in jar.infolist():
                if info.is_dir():
                    continue
                with jar.open(info) as stream:
                    entries[info.filename] = hashlib.file_digest(stream, "sha256").hexdigest()
    except (zipfile.BadZipFile, RuntimeError) as exc:
        raise ValueError(f"Failed reading JAR archive ({canonical}): {exc}") from exc
    return fingerprint(entries)


def compute_hop_provenance_sha256(
    *,
    hop_index: int,
    edge_id: str,
    from_coord: str,
    to_coord: str,
    producer_sha256: str,
    sdk_lock_sha256: str | None,
    rule_pack_revisions: dict[str, int],
    input_inventory_sha256: str,
    output_inventory_sha256: str,
    previous_hop_provenance_sha256: str,
) -> str:
    """Deterministic per-hop chained provenance SHA-256 matching MultiHopComposer.computeHopProvenanceSha256."""
    payload = {
        "edgeId": edge_id,
        "from": from_coord,
        "hopIndex": hop_index,
        "inputInventorySha256": input_inventory_sha256,
        "outputInventorySha256": output_inventory_sha256,
        "previousHopProvenanceSha256": previous_hop_provenance_sha256,
        "producerSha256": producer_sha256,
        "rulePackRevisions": dict(sorted(rule_pack_revisions.items())),
        "sdkLockSha256": sdk_lock_sha256,
        "to": to_coord,
    }
    return fingerprint(payload)


def compute_chain_merkle_root_sha256(
    source_inventory_sha256: str,
    hop_provenance_sha256s: list[str],
) -> str:
    """Domain-separated deterministic SHA-256 Merkle root matching MultiHopComposer.computeChainMerkleRootSha256."""
    import hashlib

    valid_source = _validate_sha256(source_inventory_sha256, "sourceInventorySha256")
    _require(
        len(hop_provenance_sha256s) >= 2,
        f"Merkle root requires at least 2 hop provenance digests, found {len(hop_provenance_sha256s)}",
    )
    valid_leaves = [valid_source] + [
        _validate_sha256(digest, f"hop[{idx}].hopProvenanceSha256")
        for idx, digest in enumerate(hop_provenance_sha256s, start=1)
    ]
    level = [hashlib.sha256(f"leaf:{leaf}".encode("utf-8")).hexdigest() for leaf in valid_leaves]
    while len(level) > 1:
        nxt: list[str] = []
        for idx in range(0, len(level), 2):
            left = level[idx]
            right = level[idx + 1] if idx + 1 < len(level) else level[idx]
            nxt.append(hashlib.sha256(f"node:{left}:{right}".encode("utf-8")).hexdigest())
        level = nxt
    return level[0]


def compute_bundle_digest_sha256(bundle: dict) -> str:
    """Canonical SHA-256 digest of a modporter.multihop-bundle.v1 manifest matching Kotlin bit-for-bit."""
    payload = {k: v for k, v in bundle.items() if k != "bundleDigestSha256"}
    return fingerprint(payload)


def validate_explain_plan_json(raw_or_doc: str | dict) -> dict:
    """Validate a modporter.multihop-plan.v1 JSON document against docs/schemas/multihop-plan.v1.schema.json."""
    if isinstance(raw_or_doc, str):
        try:
            doc = json.loads(raw_or_doc)
        except Exception as exc:
            raise ValueError(f"Malformed multi-hop plan JSON: {exc}") from exc
    else:
        doc = raw_or_doc
    _require(isinstance(doc, dict), "Multi-hop plan JSON root must be an object")

    schema_doc = json.loads(PLAN_SCHEMA_PATH.read_text(encoding="utf-8"))
    root_required = set(schema_doc["required"])
    hop_required = set(schema_doc["$defs"]["planHop"]["required"])
    adj_required = set(schema_doc["$defs"]["adjacencyProof"]["required"])
    trans_required = set(schema_doc["$defs"]["transitionSummary"]["required"])
    refusal_required = set(schema_doc["$defs"]["planRefusal"]["required"])

    _require(
        set(doc.keys()) == root_required,
        f"Multi-hop plan JSON root keys violate schema "
        f"(missing={sorted(root_required - set(doc.keys()))}, extra={sorted(set(doc.keys()) - root_required)})",
    )
    _require(doc["schema"] == PLAN_SCHEMA, f"Multi-hop plan schema must be {PLAN_SCHEMA!r}")
    _require(type(doc["dryRun"]) is bool and doc["dryRun"] is True, "Multi-hop plan dryRun must be boolean true")
    _require(type(doc["executable"]) is bool, "Multi-hop plan executable must be boolean")
    _require(type(doc["allowExperimental"]) is bool, "Multi-hop plan allowExperimental must be boolean")
    for nullable_str in ("requestedFrom", "requestedTo", "resolvedFrom", "resolvedTo", "sourceDir"):
        val = doc[nullable_str]
        _require(val is None or isinstance(val, str), f"Multi-hop plan {nullable_str} must be string or null")
    req_edges = doc["requestedEdges"]
    _require(
        req_edges is None or (isinstance(req_edges, list) and all(isinstance(e, str) and bool(e) for e in req_edges)),
        "Multi-hop plan requestedEdges must be null or list of non-empty strings",
    )
    _require(
        isinstance(doc["sourceEvidence"], list) and all(isinstance(e, str) for e in doc["sourceEvidence"]),
        "Multi-hop plan sourceEvidence must be list of strings",
    )
    _require(
        isinstance(doc["requiredSdkLockKeys"], list)
        and all(isinstance(k, str) and bool(k) for k in doc["requiredSdkLockKeys"]),
        "Multi-hop plan requiredSdkLockKeys must be list of non-empty strings",
    )

    hops = doc["hops"]
    _require(isinstance(hops, list), "Multi-hop plan hops must be a list")
    refusals = doc["refusals"]
    _require(isinstance(refusals, list), "Multi-hop plan refusals must be a list")
    expected_exec = len(refusals) == 0 and len(hops) >= 2
    _require(
        doc["executable"] is expected_exec,
        f"Multi-hop plan executable={doc['executable']} disagrees with refusals={len(refusals)}, hops={len(hops)}",
    )

    for list_key in ("loaderTransitions", "mappingTransitions", "javaTransitions"):
        arr = doc[list_key]
        _require(isinstance(arr, list) and len(arr) == len(hops), f"Multi-hop plan {list_key} must match hops length")
        for idx, item in enumerate(arr):
            _require(isinstance(item, dict) and set(item.keys()) == trans_required, f"Invalid {list_key}[{idx}] keys")
            _require(type(item["hopIndex"]) is int and item["hopIndex"] == idx + 1, f"Invalid {list_key}[{idx}].hopIndex")
            _require(isinstance(item["edgeId"], str) and bool(item["edgeId"]), f"Invalid {list_key}[{idx}].edgeId")
            _require(isinstance(item["from"], str) and bool(item["from"]), f"Invalid {list_key}[{idx}].from")
            _require(isinstance(item["to"], str) and bool(item["to"]), f"Invalid {list_key}[{idx}].to")
            _require(type(item["changed"]) is bool, f"Invalid {list_key}[{idx}].changed")

    expected_sdk_keys: list[str] = []
    for idx, hop in enumerate(hops):
        expected_idx = idx + 1
        _require(isinstance(hop, dict) and set(hop.keys()) == hop_required, f"Invalid hops[{idx}] keys")
        _require(type(hop["hopIndex"]) is int and hop["hopIndex"] == expected_idx, f"Non-consecutive plan hopIndex at {idx}")
        _require(isinstance(hop["edgeId"], str) and bool(hop["edgeId"]), f"Invalid hops[{idx}].edgeId")
        _require(hop["routeId"] == hop["edgeId"], f"hops[{idx}].routeId must equal edgeId")
        from_loader, _ = _parse_coordinate(hop["from"], f"hops[{idx}].from")
        to_loader, _ = _parse_coordinate(hop["to"], f"hops[{idx}].to")
        _require(hop["fromLoader"] in VALID_LOADERS and hop["toLoader"] in VALID_LOADERS, f"Invalid loaders in hops[{idx}]")
        _require(hop["fromLoader"] == from_loader and hop["toLoader"] == to_loader, f"Loader mismatch in hops[{idx}]")
        _require(type(hop["crossLoader"]) is bool and hop["crossLoader"] == (from_loader != to_loader), f"crossLoader mismatch in hops[{idx}]")
        _require(hop["routeStatus"] in VALID_ROUTE_TO_COMPONENT_STATUS, f"Invalid routeStatus in hops[{idx}]")
        _require(
            hop["componentStatus"] == VALID_ROUTE_TO_COMPONENT_STATUS[hop["routeStatus"]],
            f"componentStatus disagrees with routeStatus in hops[{idx}]",
        )
        _require(isinstance(hop["validationProfile"], str) and bool(hop["validationProfile"]), f"Invalid validationProfile in hops[{idx}]")
        revs = hop["rulePackRevisions"]
        _require(
            isinstance(revs, dict) and all(isinstance(k, str) and type(v) is int and v >= 1 for k, v in revs.items()),
            f"Invalid rulePackRevisions in hops[{idx}]",
        )
        _require(type(hop["requiresSdkPair"]) is bool, f"Invalid requiresSdkPair in hops[{idx}]")
        _require(hop["sdkLockStatus"] in VALID_SDK_STATUSES, f"Invalid sdkLockStatus in hops[{idx}]")
        _require(
            hop["sdkLockKey"] == (hop["edgeId"] if hop["requiresSdkPair"] else None),
            f"sdkLockKey disagrees with requiresSdkPair in hops[{idx}]",
        )
        if hop["requiresSdkPair"]:
            expected_sdk_keys.append(hop["edgeId"])

        proof = hop["adjacencyProof"]
        _require(isinstance(proof, dict) and set(proof.keys()) == adj_required, f"Invalid adjacencyProof keys in hops[{idx}]")
        _require(proof["kind"] in VALID_ADJACENCY_KINDS, f"Invalid adjacencyProof.kind in hops[{idx}]")
        _require(type(proof["valid"]) is bool and proof["valid"] == (proof["kind"] != "NON_ADJACENT_REFUSED"), f"Invalid adjacencyProof.valid in hops[{idx}]")
        _require(
            type(proof["sameVersionCrossLoader"]) is bool
            and proof["sameVersionCrossLoader"] == (proof["kind"] == "SAME_VERSION_CROSS_LOADER"),
            f"Invalid adjacencyProof.sameVersionCrossLoader in hops[{idx}]",
        )
        for step_key in ("fromStepIndex", "toStepIndex"):
            sv = proof[step_key]
            _require(sv is None or (type(sv) is int and sv >= 0), f"Invalid adjacencyProof.{step_key} in hops[{idx}]")
        _require(proof["stepDelta"] is None or type(proof["stepDelta"]) is int, f"Invalid adjacencyProof.stepDelta in hops[{idx}]")

        _require(isinstance(hop["fromMappingMode"], str) and bool(hop["fromMappingMode"]), f"Invalid fromMappingMode in hops[{idx}]")
        _require(isinstance(hop["toMappingMode"], str) and bool(hop["toMappingMode"]), f"Invalid toMappingMode in hops[{idx}]")
        _require(
            type(hop["mappingChanged"]) is bool and hop["mappingChanged"] == (hop["fromMappingMode"] != hop["toMappingMode"]),
            f"mappingChanged mismatch in hops[{idx}]",
        )
        _require(type(hop["fromJavaRelease"]) is int and hop["fromJavaRelease"] >= 8, f"Invalid fromJavaRelease in hops[{idx}]")
        _require(type(hop["toJavaRelease"]) is int and hop["toJavaRelease"] >= 8, f"Invalid toJavaRelease in hops[{idx}]")
        _require(
            type(hop["javaChanged"]) is bool and hop["javaChanged"] == (hop["fromJavaRelease"] != hop["toJavaRelease"]),
            f"javaChanged mismatch in hops[{idx}]",
        )

        lt, mt, jt = doc["loaderTransitions"][idx], doc["mappingTransitions"][idx], doc["javaTransitions"][idx]
        _require(
            lt["edgeId"] == hop["edgeId"] and lt["from"] == hop["fromLoader"] and lt["to"] == hop["toLoader"] and lt["changed"] == hop["crossLoader"],
            f"loaderTransitions[{idx}] disagrees with hop {expected_idx}",
        )
        _require(
            mt["edgeId"] == hop["edgeId"] and mt["from"] == hop["fromMappingMode"] and mt["to"] == hop["toMappingMode"] and mt["changed"] == hop["mappingChanged"],
            f"mappingTransitions[{idx}] disagrees with hop {expected_idx}",
        )
        _require(
            jt["edgeId"] == hop["edgeId"] and jt["from"] == str(hop["fromJavaRelease"]) and jt["to"] == str(hop["toJavaRelease"]) and jt["changed"] == hop["javaChanged"],
            f"javaTransitions[{idx}] disagrees with hop {expected_idx}",
        )

    _require(doc["requiredSdkLockKeys"] == expected_sdk_keys, "requiredSdkLockKeys disagrees with hops")
    for idx, refusal in enumerate(refusals):
        _require(isinstance(refusal, dict) and set(refusal.keys()) == refusal_required, f"Invalid refusals[{idx}] keys")
        _require(refusal["code"] in VALID_REFUSAL_CODES, f"Invalid refusal code in refusals[{idx}]")
        _require(isinstance(refusal["message"], str) and bool(refusal["message"].strip()), f"Blank message in refusals[{idx}]")
        _require(refusal["edgeId"] is None or isinstance(refusal["edgeId"], str), f"Invalid edgeId in refusals[{idx}]")

    return doc


def _load_schema_keys(schema_path: Path, def_name: str) -> tuple[set[str], set[str]]:
    schema_doc = json.loads(schema_path.read_text(encoding="utf-8"))
    return set(schema_doc["required"]), set(schema_doc["$defs"][def_name]["required"])


def validate_receipt_json_schema(raw_or_doc: str | dict) -> dict:
    """Validate a modporter.multihop-receipt.v1 JSON document against docs/schemas/multihop-receipt.v1.schema.json."""
    if isinstance(raw_or_doc, str):
        try:
            doc = json.loads(raw_or_doc)
        except Exception as exc:
            raise ValueError(f"Malformed multi-hop receipt JSON: {exc}") from exc
    else:
        doc = raw_or_doc
    _require(isinstance(doc, dict), "Multi-hop receipt JSON root must be an object")

    root_required, hop_required = _load_schema_keys(RECEIPT_SCHEMA_PATH, "hopRecord")
    _require(
        set(doc.keys()) == root_required,
        f"Multi-hop receipt JSON root keys violate schema "
        f"(missing={sorted(root_required - set(doc.keys()))}, extra={sorted(set(doc.keys()) - root_required)})",
    )
    _require(doc["schema"] == RECEIPT_SCHEMA, f"Multi-hop receipt schema must be {RECEIPT_SCHEMA!r}")
    _require(doc["status"] in ("COMPLETED", "FAILED"), f"Invalid receipt status: {doc['status']!r}")
    _parse_coordinate(doc["from"], "from")
    _parse_coordinate(doc["to"], "to")
    _require(type(doc["allowExperimental"]) is bool, "Multi-hop receipt allowExperimental must be boolean")
    planned = doc["plannedEdges"]
    _require(
        isinstance(planned, list)
        and len(planned) >= 2
        and all(isinstance(e, str) and bool(e.strip()) for e in planned)
        and len(set(planned)) == len(planned),
        "Multi-hop receipt plannedEdges must have at least 2 unique non-blank edges",
    )
    for req_str in ("sourceDir", "intermediateRoot", "producerVersion"):
        _require(isinstance(doc[req_str], str) and bool(doc[req_str].strip()), f"Multi-hop receipt {req_str} must be non-blank string")
    _validate_sha256(doc["sourceInventorySha256"], "sourceInventorySha256")
    _validate_sha256(doc["producerSha256"], "producerSha256")
    for nullable_str in ("finalOutputDir", "producerJarPath", "failureReason"):
        val = doc[nullable_str]
        _require(val is None or (isinstance(val, str) and bool(val.strip())), f"Multi-hop receipt {nullable_str} must be null or non-blank string")
    if doc["finalOutputInventorySha256"] is not None:
        _validate_sha256(doc["finalOutputInventorySha256"], "finalOutputInventorySha256")
    failed_idx = doc["failedAtHopIndex"]
    _require(failed_idx is None or (type(failed_idx) is int and failed_idx >= 1), "Invalid failedAtHopIndex")

    hops = doc["hops"]
    _require(isinstance(hops, list) and len(hops) >= 1, "Multi-hop receipt hops must be a non-empty list")
    if doc["status"] == "COMPLETED":
        _require(failed_idx is None and doc["failureReason"] is None, "COMPLETED receipt must not carry failure metadata")
        _require(len(hops) >= 2, "COMPLETED receipt must contain at least 2 hops")
    else:
        _require(
            type(failed_idx) is int and failed_idx >= 1 and isinstance(doc["failureReason"], str) and bool(doc["failureReason"].strip()),
            "FAILED receipt must record failedAtHopIndex >= 1 and non-blank failureReason",
        )

    for idx, hop in enumerate(hops):
        expected_idx = idx + 1
        _require(isinstance(hop, dict) and set(hop.keys()) == hop_required, f"Multi-hop receipt hops[{idx}] keys violate schema")
        _require(type(hop["hopIndex"]) is int and hop["hopIndex"] == expected_idx, f"Non-consecutive receipt hopIndex at {idx}")
        for req_str in ("edgeId", "validationProfile", "inputDir", "outputDir", "reportPath", "ruleReportPath"):
            _require(isinstance(hop[req_str], str) and bool(hop[req_str].strip()), f"Invalid hops[{idx}].{req_str}")
        _parse_coordinate(hop["from"], f"hops[{idx}].from")
        _parse_coordinate(hop["to"], f"hops[{idx}].to")
        _require(hop["routeStatus"] in VALID_ROUTE_TO_COMPONENT_STATUS, f"Invalid hops[{idx}].routeStatus")
        _require(hop["status"] in ("PASSED", "FAILED"), f"Invalid hops[{idx}].status")
        revs = hop["rulePackRevisions"]
        _require(
            isinstance(revs, dict) and bool(revs) and all(isinstance(k, str) and type(v) is int and v >= 1 for k, v in revs.items()),
            f"Invalid hops[{idx}].rulePackRevisions",
        )
        for sha_key in ("inputInventorySha256", "outputInventorySha256", "reportSha256", "ruleReportSha256"):
            _validate_sha256(hop[sha_key], f"hops[{idx}].{sha_key}")
        for null_sha in ("producerSha256", "sdkLockSha256", "previousHopProvenanceSha256", "hopProvenanceSha256"):
            if hop[null_sha] is not None:
                _validate_sha256(hop[null_sha], f"hops[{idx}].{null_sha}")
        if hop["sdkLockPath"] is not None:
            _require(isinstance(hop["sdkLockPath"], str) and bool(hop["sdkLockPath"].strip()), f"Invalid hops[{idx}].sdkLockPath")
        for count_key in ("errorCount", "refusalCount", "skippedCount", "changeCount"):
            _require(type(hop[count_key]) is int and hop[count_key] >= 0, f"Invalid hops[{idx}].{count_key}")
    return doc


def validate_bundle_json_schema(raw_or_doc: str | dict) -> dict:
    """Validate a modporter.multihop-bundle.v1 JSON document against docs/schemas/multihop-bundle.v1.schema.json."""
    if isinstance(raw_or_doc, str):
        try:
            doc = json.loads(raw_or_doc)
        except Exception as exc:
            raise ValueError(f"Malformed multi-hop bundle JSON: {exc}") from exc
    else:
        doc = raw_or_doc
    _require(isinstance(doc, dict), "Multi-hop bundle JSON root must be an object")

    root_required, hop_required = _load_schema_keys(BUNDLE_SCHEMA_PATH, "bundleHopEntry")
    _require(
        set(doc.keys()) == root_required,
        f"Multi-hop bundle JSON root keys violate schema "
        f"(missing={sorted(root_required - set(doc.keys()))}, extra={sorted(set(doc.keys()) - root_required)})",
    )
    _require(doc["schema"] == BUNDLE_SCHEMA, f"Multi-hop bundle schema must be {BUNDLE_SCHEMA!r}")
    _require(doc["receiptSchema"] == RECEIPT_SCHEMA, f"Multi-hop bundle receiptSchema must be {RECEIPT_SCHEMA!r}")
    _require(isinstance(doc["receiptPath"], str) and bool(doc["receiptPath"].strip()), "Multi-hop bundle receiptPath must be non-blank")
    _parse_coordinate(doc["from"], "from")
    _parse_coordinate(doc["to"], "to")
    _require(type(doc["allowExperimental"]) is bool, "Multi-hop bundle allowExperimental must be boolean")
    for sha_key in (
        "receiptSha256",
        "producerSha256",
        "sourceInventorySha256",
        "finalOutputInventorySha256",
        "merkleRootSha256",
        "bundleDigestSha256",
    ):
        _validate_sha256(doc[sha_key], sha_key)

    hops = doc["hops"]
    _require(isinstance(hops, list) and len(hops) >= 2, "Multi-hop bundle hops must contain at least 2 hops")
    _require(type(doc["hopsCount"]) is int and doc["hopsCount"] == len(hops), "Multi-hop bundle hopsCount disagrees with hops")
    planned = doc["plannedEdges"]
    _require(
        isinstance(planned, list)
        and len(planned) == len(hops)
        and all(isinstance(e, str) and bool(e.strip()) for e in planned)
        and len(set(planned)) == len(hops),
        "Multi-hop bundle plannedEdges must contain unique edges matching hopsCount",
    )
    for count_key in ("distinctHopTreeCount", "distinctReportCount", "distinctRuleReportCount"):
        _require(type(doc[count_key]) is int and doc[count_key] == len(hops), f"Multi-hop bundle {count_key} must equal hopsCount")

    for idx, hop in enumerate(hops):
        expected_idx = idx + 1
        _require(isinstance(hop, dict) and set(hop.keys()) == hop_required, f"Multi-hop bundle hops[{idx}] keys violate schema")
        _require(type(hop["hopIndex"]) is int and hop["hopIndex"] == expected_idx, f"Non-consecutive bundle hopIndex at {idx}")
        _require(isinstance(hop["edgeId"], str) and hop["edgeId"] == planned[idx], f"Bundle hops[{idx}].edgeId disagrees with plannedEdges")
        fl, _ = _parse_coordinate(hop["from"], f"hops[{idx}].from")
        tl, _ = _parse_coordinate(hop["to"], f"hops[{idx}].to")
        _require(type(hop["crossLoader"]) is bool and hop["crossLoader"] == (fl != tl), f"Bundle hops[{idx}].crossLoader disagrees with coordinates")
        for req_str in ("inputDir", "outputDir", "reportPath", "ruleReportPath"):
            _require(isinstance(hop[req_str], str) and bool(hop[req_str].strip()), f"Invalid bundle hops[{idx}].{req_str}")
        for sha_key in (
            "inputInventorySha256",
            "outputInventorySha256",
            "previousHopProvenanceSha256",
            "hopProvenanceSha256",
            "reportSha256",
            "ruleReportSha256",
        ):
            _validate_sha256(hop[sha_key], f"hops[{idx}].{sha_key}")
        if hop["sdkLockSha256"] is not None:
            _validate_sha256(hop["sdkLockSha256"], f"hops[{idx}].sdkLockSha256")
    return doc


def verify_multihop_receipt(
    receipt_path: Path,
    *,
    expected_producer_sha256: str | None = None,
    expected_sdk_lock_sha256_by_edge: dict[str, str] | None = None,
    strict_replay_check: bool = False,
    routes_by_id: dict[str, dict] | None = None,
    packs_by_id: dict[str, dict] | None = None,
) -> dict:
    """Verify a modporter.multihop-receipt.v1 JSON file and re-hash every intermediate inventory."""
    receipt_file = Path(receipt_path)
    _require(
        _is_non_symlink_regular_file(receipt_file),
        f"Multi-hop receipt must be an existing regular file: {receipt_file}",
    )
    canonical_receipt = receipt_file.resolve(strict=True)
    receipt_base = canonical_receipt.parent
    try:
        receipt = json.loads(canonical_receipt.read_text(encoding="utf-8"))
    except Exception as exc:
        raise ValueError(f"Malformed multi-hop receipt JSON ({receipt_file}): {exc}") from exc

    _require(isinstance(receipt, dict), "Multi-hop receipt root must be a JSON object")
    allowed_receipt_root, allowed_receipt_hop = _load_schema_keys(RECEIPT_SCHEMA_PATH, "hopRecord")
    extra_root_keys = sorted(set(receipt.keys()) - allowed_receipt_root)
    _require(not extra_root_keys, f"Multi-hop receipt contains unknown additional properties: {extra_root_keys}")
    _require(
        receipt.get("schema") == RECEIPT_SCHEMA,
        f"Unsupported multi-hop receipt schema: {receipt.get('schema')!r} (expected {RECEIPT_SCHEMA!r})",
    )
    _require(
        receipt.get("status") == "COMPLETED",
        f"Multi-hop receipt is not COMPLETED (status={receipt.get('status')!r}, "
        f"failedAtHopIndex={receipt.get('failedAtHopIndex')!r}): {receipt.get('failureReason') or 'incomplete chain'}",
    )
    _require(
        receipt.get("failedAtHopIndex") is None and receipt.get("failureReason") is None,
        "COMPLETED multi-hop receipt must not contain failure metadata",
    )

    producer_sha = _validate_sha256(receipt.get("producerSha256"), "producerSha256")
    if expected_producer_sha256 is not None:
        expected = _validate_sha256(expected_producer_sha256, "expectedProducerSha256")
        _require(
            producer_sha == expected,
            f"Producer JAR SHA-256 mismatch: receipt={producer_sha}, expected={expected}",
        )
    producer_jar_raw = receipt.get("producerJarPath")
    if producer_jar_raw is not None:
        jar_path = _resolve_receipt_path(receipt_base, producer_jar_raw, "producerJarPath")
        _require(
            _is_non_symlink_regular_file(jar_path) and jar_path.suffix == ".jar",
            f"Recorded producer JAR is missing or invalid: {jar_path}",
        )
        actual_jar_sha = sha256(jar_path.resolve(strict=True))
        _require(
            actual_jar_sha == producer_sha,
            f"Recorded producer JAR SHA-256 mismatch on disk: actual={actual_jar_sha}, receipt={producer_sha}",
        )
        validate_jar_archive_strict(jar_path)

    receipt_from = receipt.get("from")
    receipt_to = receipt.get("to")
    _parse_coordinate(receipt_from, "from")
    _parse_coordinate(receipt_to, "to")
    _require(receipt_from != receipt_to, f"Receipt source and target are identical: {receipt_from}")

    allow_experimental = receipt.get("allowExperimental")
    _require(isinstance(allow_experimental, bool), "allowExperimental must be a boolean")

    if routes_by_id is None or packs_by_id is None:
        catalog = components.load(ROOT)
        routes_by_id = catalog.routes if routes_by_id is None else routes_by_id
        packs_by_id = catalog.packs if packs_by_id is None else packs_by_id

    planned_edges = receipt.get("plannedEdges")
    _require(
        isinstance(planned_edges, list)
        and len(planned_edges) >= 2
        and all(isinstance(edge, str) and edge for edge in planned_edges),
        f"Multi-hop receipt must plan at least 2 edges: {planned_edges!r}",
    )
    _require(
        len(set(planned_edges)) == len(planned_edges),
        f"Multi-hop receipt plannedEdges contains duplicates: {planned_edges}",
    )

    hops = receipt.get("hops")
    _require(isinstance(hops, list) and all(isinstance(h, dict) for h in hops), "Receipt hops must be a list of objects")
    for idx, hop in enumerate(hops):
        extra_hop_keys = sorted(set(hop.keys()) - allowed_receipt_hop)
        _require(not extra_hop_keys, f"Multi-hop receipt hops[{idx}] contains unknown additional properties: {extra_hop_keys}")
    seen_hop_indices: set[int] = set()
    for hop in hops:
        hop_idx_val = hop.get("hopIndex")
        if type(hop_idx_val) is int:
            _require(
                hop_idx_val not in seen_hop_indices,
                f"Duplicate or forked hopIndex {hop_idx_val} detected in receipt (edge {hop.get('edgeId')!r})",
            )
            seen_hop_indices.add(hop_idx_val)
    seen_hop_edges: set[str] = set()
    for hop in hops:
        hop_edge_val = hop.get("edgeId")
        if isinstance(hop_edge_val, str) and hop_edge_val:
            _require(
                hop_edge_val not in seen_hop_edges,
                f"Duplicate or forked edgeId {hop_edge_val!r} detected in receipt hops",
            )
            seen_hop_edges.add(hop_edge_val)
    _require(
        len(hops) == len(planned_edges),
        f"Missing or extra hops in receipt: expected {len(planned_edges)} ({planned_edges}), found {len(hops)}",
    )
    executed_ids = [h.get("edgeId") for h in hops]
    _require(
        executed_ids == planned_edges,
        f"Executed hop edgeIds {executed_ids} do not match plannedEdges {planned_edges}",
    )

    raw_source_dir = _resolve_receipt_path(receipt_base, receipt.get("sourceDir"), "sourceDir")
    source_dir = _require_non_symlink_dir(raw_source_dir, "sourceDir")
    raw_intermediate_root = _resolve_receipt_path(receipt_base, receipt.get("intermediateRoot"), "intermediateRoot")
    intermediate_root = _require_non_symlink_dir(raw_intermediate_root, "intermediateRoot")
    _require(
        not intermediate_root.is_relative_to(source_dir) and not source_dir.is_relative_to(intermediate_root),
        "Receipt intermediateRoot and sourceDir overlap",
    )
    _require(
        any(intermediate_root.iterdir()),
        f"Receipt intermediateRoot directory is empty: {intermediate_root}",
    )

    recorded_source_sha = _validate_sha256(receipt.get("sourceInventorySha256"), "sourceInventorySha256")
    actual_source_sha = compute_directory_inventory_sha256(source_dir, exclude_project_copy_ignored=True)
    _require(
        actual_source_sha == recorded_source_sha,
        f"Source directory inventory tampered or changed: disk={actual_source_sha}, receipt={recorded_source_sha}",
    )

    visited_coords = {receipt_from}
    seen_input_dirs: set[Path] = set()
    seen_output_dirs: set[Path] = set()
    hop_roots_strict: list[tuple[int, Path]] = []
    hop_outputs_strict: list[tuple[int, Path]] = []
    seen_report_files: set[Path] = set()
    seen_rule_report_files: set[Path] = set()
    provenance_leaves: list[str] = []
    expected_coord = receipt_from
    expected_input_sha = recorded_source_sha
    expected_input_dir = source_dir
    expected_prev_provenance_sha = recorded_source_sha
    has_per_hop_producer: bool | None = None
    has_provenance_chain: bool | None = None

    for idx, hop in enumerate(hops):
        expected_index = idx + 1
        _require(
            type(hop.get("hopIndex")) is int and hop["hopIndex"] == expected_index,
            f"Non-consecutive hopIndex at position {idx}: expected {expected_index}, got {hop.get('hopIndex')!r}",
        )
        edge_id = hop.get("edgeId")
        registered = routes_by_id.get(edge_id)
        _require(registered is not None, f"Receipt references unregistered edge {edge_id!r}")

        hop_from = hop.get("from")
        hop_to = hop.get("to")
        _parse_coordinate(hop_from, f"hop[{expected_index}].from")
        _parse_coordinate(hop_to, f"hop[{expected_index}].to")
        _require(
            hop_from == registered["from"] and hop_to == registered["to"],
            f"Hop {expected_index} ({edge_id}) endpoints {hop_from} -> {hop_to} disagree with "
            f"registered route {registered['from']} -> {registered['to']}",
        )
        _require(
            _is_adjacent_minecraft(hop_from, hop_to),
            f"Hop {expected_index} ({edge_id}) skips Minecraft versions ({hop_from} -> {hop_to})",
        )
        _require(
            hop_from == expected_coord,
            f"Discontiguous hop {expected_index} ({edge_id}): expected source {expected_coord}, got {hop_from}",
        )
        _require(
            hop_to not in visited_coords,
            f"Cycle detected in receipt at hop {expected_index} ({edge_id}): coordinate {hop_to} repeated",
        )
        visited_coords.add(hop_to)

        _require(
            hop.get("routeStatus") == registered["status"],
            f"Hop {expected_index} ({edge_id}) routeStatus {hop.get('routeStatus')!r} "
            f"disagrees with registered {registered['status']!r}",
        )
        _require(registered["status"] != "PLANNED", f"Hop {expected_index} ({edge_id}) uses a PLANNED route")
        _require(
            registered["status"] == "AVAILABLE" or allow_experimental,
            f"Hop {expected_index} ({edge_id}) is EXPERIMENTAL but receipt allowExperimental=false",
        )
        _require(
            hop.get("status") == "PASSED",
            f"Hop {expected_index} ({edge_id}) did not pass (status={hop.get('status')!r})",
        )
        for counter in ("errorCount", "refusalCount", "skippedCount"):
            _require(
                type(hop.get(counter)) is int and hop[counter] == 0,
                f"Hop {expected_index} ({edge_id}) has non-zero {counter}: {hop.get(counter)!r}",
            )
        _require(
            type(hop.get("changeCount")) is int and hop["changeCount"] >= 0,
            f"Hop {expected_index} ({edge_id}) has invalid changeCount: {hop.get('changeCount')!r}",
        )

        expected_revisions = {pack_id: packs_by_id[pack_id]["revision"] for pack_id in registered["rulePacks"]}
        _require(
            hop.get("rulePackRevisions") == expected_revisions,
            f"Hop {expected_index} ({edge_id}) rulePackRevisions mismatch: "
            f"receipt={hop.get('rulePackRevisions')!r}, expected={expected_revisions!r}",
        )

        hop_producer_raw = hop.get("producerSha256")
        hop_producer_present = hop_producer_raw is not None
        if has_per_hop_producer is None:
            has_per_hop_producer = hop_producer_present
        else:
            _require(
                hop_producer_present == has_per_hop_producer,
                f"Inconsistent per-hop producerSha256 binding at hop {expected_index} ({edge_id}); downstream chain invalidated",
            )
        if hop_producer_present:
            effective_hop_producer = _validate_sha256(hop_producer_raw, f"hop[{expected_index}].producerSha256")
            _require(
                effective_hop_producer == producer_sha,
                f"Hop {expected_index} ({edge_id}) producerSha256 mismatch: "
                f"hop={effective_hop_producer} != receipt={producer_sha}; downstream chain invalidated",
            )
        else:
            effective_hop_producer = producer_sha

        requires_sdk = any(packs_by_id[pack_id].get("requiresSdkPair", False) for pack_id in registered["rulePacks"])
        hop_sdk_path_raw = hop.get("sdkLockPath")
        if requires_sdk:
            recorded_sdk_sha = _validate_sha256(hop.get("sdkLockSha256"), f"hop[{expected_index}].sdkLockSha256")
            if hop_sdk_path_raw is not None:
                sdk_file = _resolve_receipt_path(receipt_base, hop_sdk_path_raw, f"hop[{expected_index}].sdkLockPath")
                _require(
                    _is_non_symlink_regular_file(sdk_file),
                    f"Missing or invalid SDK lock file at hop {expected_index} ({edge_id}): {sdk_file}; downstream chain invalidated",
                )
                actual_sdk_sha = sha256(sdk_file.resolve(strict=True))
                _require(
                    actual_sdk_sha == recorded_sdk_sha,
                    f"Tampered or changed SDK lock at hop {expected_index} ({edge_id}): "
                    f"disk={actual_sdk_sha}, receipt={recorded_sdk_sha}; downstream chain invalidated",
                )
        else:
            _require(
                hop.get("sdkLockSha256") is None and hop_sdk_path_raw is None,
                f"Hop {expected_index} ({edge_id}) does not require an SDK lock, "
                f"but receipt recorded sdkLockSha256={hop.get('sdkLockSha256')!r}, sdkLockPath={hop_sdk_path_raw!r}",
            )

        resolved_input_dir = _resolve_receipt_path(receipt_base, hop.get("inputDir"), f"hop[{expected_index}].inputDir")
        if idx > 0 and resolved_input_dir != source_dir and resolved_input_dir != raw_source_dir:
            _require_contained_no_symlink_components(
                resolved_input_dir,
                raw_intermediate_root,
                intermediate_root,
                f"hop[{expected_index}].inputDir",
            )
        hop_input_dir = _require_non_symlink_dir(resolved_input_dir, f"hop[{expected_index}].inputDir")
        _require(
            hop_input_dir not in seen_input_dirs,
            f"Forked hop {expected_index} ({edge_id}) reuses already-consumed inputDir: {hop_input_dir}",
        )
        seen_input_dirs.add(hop_input_dir)
        _require(
            hop_input_dir == expected_input_dir,
            f"Hop {expected_index} ({edge_id}) inputDir ({hop_input_dir}) != previous directory ({expected_input_dir})",
        )

        hop_input_sha = _validate_sha256(hop.get("inputInventorySha256"), f"hop[{expected_index}].inputInventorySha256")
        hop_output_sha = _validate_sha256(hop.get("outputInventorySha256"), f"hop[{expected_index}].outputInventorySha256")
        _require(
            hop_input_sha == expected_input_sha,
            f"Broken chain link at hop {expected_index} ({edge_id}): "
            f"inputInventorySha256={hop_input_sha} != previous outputInventorySha256={expected_input_sha}",
        )

        resolved_output_dir = _resolve_receipt_path(receipt_base, hop.get("outputDir"), f"hop[{expected_index}].outputDir")
        _require_contained_no_symlink_components(
            resolved_output_dir,
            raw_intermediate_root,
            intermediate_root,
            f"hop[{expected_index}].outputDir",
        )
        hop_output_dir = _require_non_symlink_dir(resolved_output_dir, f"hop[{expected_index}].outputDir")
        _require(
            hop_output_dir.is_relative_to(intermediate_root) and hop_output_dir != intermediate_root,
            f"Hop {expected_index} ({edge_id}) outputDir escapes intermediateRoot: {hop_output_dir}",
        )
        _require(
            hop_output_dir != source_dir and hop_output_dir not in seen_output_dirs,
            f"Hop {expected_index} ({edge_id}) outputDir overlaps source or another hop: {hop_output_dir}",
        )
        seen_output_dirs.add(hop_output_dir)

        actual_output_sha = compute_directory_inventory_sha256(hop_output_dir, exclude_project_copy_ignored=False)
        _require(
            actual_output_sha == hop_output_sha,
            f"Tampered intermediate inventory at hop {expected_index} ({edge_id}): "
            f"disk={actual_output_sha}, receipt={hop_output_sha}",
        )

        report_canonical = _verify_bound_file(receipt_base, raw_intermediate_root, intermediate_root, hop.get("reportPath"), hop.get("reportSha256"), f"hop[{expected_index}].report")
        rule_report_canonical = _verify_bound_file(receipt_base, raw_intermediate_root, intermediate_root, hop.get("ruleReportPath"), hop.get("ruleReportSha256"), f"hop[{expected_index}].ruleReport")

        if strict_replay_check:
            _require(
                hop_producer_present and hop.get("previousHopProvenanceSha256") is not None and hop.get("hopProvenanceSha256") is not None,
                f"Strict replay check requires complete per-hop Merkle provenance binding at hop {expected_index} ({edge_id})",
            )
            hop_root = hop_output_dir.parent
            _require(
                hop_root.is_relative_to(intermediate_root) and hop_root != intermediate_root,
                f"Strict replay check requires hop {expected_index} ({edge_id}) to reside in its own isolated directory inside intermediateRoot: {hop_output_dir}",
            )
            for other_idx, other_out in hop_outputs_strict:
                _require(
                    not hop_output_dir.is_relative_to(other_out) and not other_out.is_relative_to(hop_output_dir),
                    f"Strict replay check detected overlapping hop output trees between hop {other_idx} ({other_out}) and hop {expected_index} ({hop_output_dir})",
                )
            for other_idx, other_root in hop_roots_strict:
                _require(
                    not hop_root.is_relative_to(other_root) and not other_root.is_relative_to(hop_root),
                    f"Strict replay check detected overlapping hop isolated roots between hop {other_idx} ({other_root}) and hop {expected_index} ({hop_root})",
                )
            _require(
                not hop_root.is_relative_to(source_dir) and not source_dir.is_relative_to(hop_root),
                f"Strict replay check detected hop {expected_index} root overlapping sourceDir: {hop_root}",
            )
            _require(
                report_canonical != rule_report_canonical,
                f"Strict replay check requires distinct reportPath and ruleReportPath at hop {expected_index} ({edge_id})",
            )
            _require(
                report_canonical.is_relative_to(hop_root) and not report_canonical.is_relative_to(hop_output_dir),
                f"Strict replay check requires hop {expected_index} reportPath ({report_canonical}) inside its own hop root ({hop_root}) and outside its project output dir",
            )
            _require(
                rule_report_canonical.is_relative_to(hop_root) and not rule_report_canonical.is_relative_to(hop_output_dir),
                f"Strict replay check requires hop {expected_index} ruleReportPath ({rule_report_canonical}) inside its own hop root ({hop_root}) and outside its project output dir",
            )
            _require(
                report_canonical not in seen_report_files,
                f"Strict replay check detected shared/duplicate raw report file across hops: {report_canonical}",
            )
            _require(
                rule_report_canonical not in seen_rule_report_files,
                f"Strict replay check detected shared/duplicate rule report file across hops: {rule_report_canonical}",
            )
            seen_report_files.add(report_canonical)
            seen_rule_report_files.add(rule_report_canonical)
            hop_roots_strict.append((expected_index, hop_root))
            hop_outputs_strict.append((expected_index, hop_output_dir))

        hop_has_provenance = (
            hop.get("hopProvenanceSha256") is not None
            or hop.get("previousHopProvenanceSha256") is not None
        )
        if has_provenance_chain is None:
            has_provenance_chain = hop_has_provenance
        else:
            _require(
                hop_has_provenance == has_provenance_chain,
                f"Inconsistent provenance chain binding at hop {expected_index} ({edge_id}); downstream chain invalidated",
            )
        if hop_has_provenance:
            recorded_prev_prov = _validate_sha256(
                hop.get("previousHopProvenanceSha256"),
                f"hop[{expected_index}].previousHopProvenanceSha256",
            )
            recorded_hop_prov = _validate_sha256(
                hop.get("hopProvenanceSha256"),
                f"hop[{expected_index}].hopProvenanceSha256",
            )
            _require(
                recorded_prev_prov == expected_prev_provenance_sha,
                f"Broken provenance chain at hop {expected_index} ({edge_id}): "
                f"previousHopProvenanceSha256={recorded_prev_prov} != expected={expected_prev_provenance_sha}; downstream chain invalidated",
            )
            computed_hop_prov = compute_hop_provenance_sha256(
                hop_index=expected_index,
                edge_id=edge_id,
                from_coord=hop_from,
                to_coord=hop_to,
                producer_sha256=effective_hop_producer,
                sdk_lock_sha256=hop.get("sdkLockSha256"),
                rule_pack_revisions=hop["rulePackRevisions"],
                input_inventory_sha256=hop_input_sha,
                output_inventory_sha256=hop_output_sha,
                previous_hop_provenance_sha256=recorded_prev_prov,
            )
            _require(
                recorded_hop_prov == computed_hop_prov,
                f"Provenance hash mismatch at hop {expected_index} ({edge_id}): "
                f"recorded={recorded_hop_prov} != computed={computed_hop_prov}; downstream chain invalidated",
            )
            expected_prev_provenance_sha = recorded_hop_prov
            provenance_leaves.append(recorded_hop_prov)

        expected_coord = hop_to
        expected_input_sha = hop_output_sha
        expected_input_dir = hop_output_dir

    if expected_sdk_lock_sha256_by_edge:
        hops_by_edge = {h["edgeId"]: h for h in hops}
        for req_edge, expected_lock_sha in expected_sdk_lock_sha256_by_edge.items():
            expected = _validate_sha256(expected_lock_sha, f"expectedSdkLockSha256[{req_edge}]")
            hop = hops_by_edge.get(req_edge)
            _require(hop is not None, f"Chain reopen references edge {req_edge!r} absent from receipt")
            _require(
                hop.get("sdkLockSha256") == expected,
                f"Chain reopen SDK lock mismatch at hop {hop['hopIndex']} ({req_edge}): "
                f"receipt={hop.get('sdkLockSha256')}, expected={expected}; downstream chain invalidated",
            )

    _require(
        expected_coord == receipt_to,
        f"Receipt final hop target {expected_coord} does not match receipt target {receipt_to}",
    )

    final_dir_raw = receipt.get("finalOutputDir")
    final_sha_raw = receipt.get("finalOutputInventorySha256")
    if final_dir_raw is not None or final_sha_raw is not None:
        _require(
            final_dir_raw is not None and final_sha_raw is not None,
            "Receipt finalOutputDir and finalOutputInventorySha256 must both be set or both be null",
        )
        final_recorded_sha = _validate_sha256(final_sha_raw, "finalOutputInventorySha256")
        _require(
            final_recorded_sha == expected_input_sha,
            f"Receipt finalOutputInventorySha256 ({final_recorded_sha}) does not match final hop output ({expected_input_sha})",
        )
        final_dir = _require_non_symlink_dir(
            _resolve_receipt_path(receipt_base, final_dir_raw, "finalOutputDir"),
            "finalOutputDir",
        )
        _require(
            not final_dir.is_relative_to(source_dir)
            and not source_dir.is_relative_to(final_dir)
            and not final_dir.is_relative_to(intermediate_root)
            and not intermediate_root.is_relative_to(final_dir),
            f"Receipt finalOutputDir ({final_dir}) overlaps sourceDir or intermediateRoot",
        )
        actual_final_sha = compute_directory_inventory_sha256(final_dir, exclude_project_copy_ignored=False)
        _require(
            actual_final_sha == final_recorded_sha,
            f"Tampered final output inventory: disk={actual_final_sha}, receipt={final_recorded_sha}",
        )
        if strict_replay_check:
            for h_idx, h_root in hop_roots_strict:
                _require(
                    not h_root.is_relative_to(final_dir) and not final_dir.is_relative_to(h_root),
                    f"Strict replay check detected hop {h_idx} root overlapping finalOutputDir: {h_root}",
                )

    merkle_root = (
        compute_chain_merkle_root_sha256(recorded_source_sha, provenance_leaves)
        if len(provenance_leaves) == len(hops)
        else None
    )

    result = {
        "verified": True,
        "schema": RECEIPT_SCHEMA,
        "from": receipt_from,
        "to": receipt_to,
        "hops": len(hops),
        "producerSha256": producer_sha,
        "sourceInventorySha256": recorded_source_sha,
        "finalOutputInventorySha256": expected_input_sha,
    }
    if merkle_root is not None:
        result["merkleRootSha256"] = merkle_root
    if strict_replay_check:
        result["strictReplayChecked"] = True
        result["distinctHopTreesVerified"] = True
        result["distinctHopReportsVerified"] = True
    return result


def export_multihop_bundle(
    receipt_path: Path,
    bundle_out: Path,
    *,
    expected_producer_sha256: str | None = None,
    expected_sdk_lock_sha256_by_edge: dict[str, str] | None = None,
    routes_by_id: dict[str, dict] | None = None,
    packs_by_id: dict[str, dict] | None = None,
) -> dict:
    """Verify with strict replay checks and export a modporter.multihop-bundle.v1 manifest."""
    summary = verify_multihop_receipt(
        receipt_path,
        expected_producer_sha256=expected_producer_sha256,
        expected_sdk_lock_sha256_by_edge=expected_sdk_lock_sha256_by_edge,
        strict_replay_check=True,
        routes_by_id=routes_by_id,
        packs_by_id=packs_by_id,
    )
    canonical_receipt = Path(receipt_path).resolve(strict=True)
    receipt = json.loads(canonical_receipt.read_text(encoding="utf-8"))
    receipt_base = canonical_receipt.parent
    source_dir = _require_non_symlink_dir(_resolve_receipt_path(receipt_base, receipt["sourceDir"], "sourceDir"), "sourceDir")
    inter_dir = _require_non_symlink_dir(_resolve_receipt_path(receipt_base, receipt["intermediateRoot"], "intermediateRoot"), "intermediateRoot")
    final_dir = (
        _require_non_symlink_dir(_resolve_receipt_path(receipt_base, receipt["finalOutputDir"], "finalOutputDir"), "finalOutputDir")
        if receipt.get("finalOutputDir") is not None
        else None
    )

    target = Path(bundle_out)
    _require(not target.is_symlink(), f"Refusing to export receipt bundle to symbolic link: {target}")
    _require(not os.path.lexists(target), f"Receipt bundle output already exists; refusing to overwrite: {target}")
    target.parent.mkdir(parents=True, exist_ok=True)
    canonical_parent = target.parent.resolve(strict=True)
    canonical_out = canonical_parent / target.name
    _require(
        not canonical_out.is_relative_to(source_dir)
        and not canonical_out.is_relative_to(inter_dir)
        and (final_dir is None or not canonical_out.is_relative_to(final_dir)),
        f"Receipt bundle output must reside outside sourceDir, intermediateRoot, and finalOutputDir: {canonical_out}",
    )

    hops_entries = []
    for hop in receipt["hops"]:
        from_loader, _ = _parse_coordinate(hop["from"], "from")
        to_loader, _ = _parse_coordinate(hop["to"], "to")
        hops_entries.append({
            "crossLoader": from_loader != to_loader,
            "edgeId": hop["edgeId"],
            "from": hop["from"],
            "hopIndex": hop["hopIndex"],
            "hopProvenanceSha256": hop["hopProvenanceSha256"],
            "inputDir": hop["inputDir"],
            "inputInventorySha256": hop["inputInventorySha256"],
            "outputDir": hop["outputDir"],
            "outputInventorySha256": hop["outputInventorySha256"],
            "previousHopProvenanceSha256": hop["previousHopProvenanceSha256"],
            "reportPath": hop["reportPath"],
            "reportSha256": hop["reportSha256"],
            "ruleReportPath": hop["ruleReportPath"],
            "ruleReportSha256": hop["ruleReportSha256"],
            "sdkLockSha256": hop.get("sdkLockSha256"),
            "to": hop["to"],
        })

    rel_receipt = os.path.relpath(canonical_receipt, canonical_parent).replace("\\", "/")
    bundle = {
        "schema": BUNDLE_SCHEMA,
        "receiptSchema": receipt["schema"],
        "receiptPath": rel_receipt,
        "receiptSha256": sha256(canonical_receipt),
        "from": receipt["from"],
        "to": receipt["to"],
        "allowExperimental": receipt["allowExperimental"],
        "plannedEdges": receipt["plannedEdges"],
        "hopsCount": len(receipt["hops"]),
        "producerSha256": receipt["producerSha256"],
        "sourceInventorySha256": receipt["sourceInventorySha256"],
        "finalOutputInventorySha256": summary["finalOutputInventorySha256"],
        "merkleRootSha256": summary["merkleRootSha256"],
        "distinctHopTreeCount": len(receipt["hops"]),
        "distinctReportCount": len(receipt["hops"]),
        "distinctRuleReportCount": len(receipt["hops"]),
        "hops": hops_entries,
    }
    bundle["bundleDigestSha256"] = compute_bundle_digest_sha256(bundle)
    canonical_out.write_text(json.dumps(bundle, indent=2) + "\n", encoding="utf-8", newline="\n")
    return bundle


def verify_multihop_bundle(
    bundle_path: Path,
    *,
    expected_receipt_path: Path | None = None,
    expected_producer_sha256: str | None = None,
    expected_sdk_lock_sha256_by_edge: dict[str, str] | None = None,
    routes_by_id: dict[str, dict] | None = None,
    packs_by_id: dict[str, dict] | None = None,
) -> dict:
    """Verify a modporter.multihop-bundle.v1 manifest and its full strict replay provenance chain."""
    bfile = Path(bundle_path)
    _require(_is_non_symlink_regular_file(bfile), f"Multi-hop receipt bundle must be an existing regular file: {bfile}")
    canonical_bundle = bfile.resolve(strict=True)
    bundle_base = canonical_bundle.parent
    try:
        bundle = json.loads(canonical_bundle.read_text(encoding="utf-8"))
    except Exception as exc:
        raise ValueError(f"Malformed multi-hop receipt bundle JSON ({bfile}): {exc}") from exc

    _require(isinstance(bundle, dict), "Multi-hop receipt bundle root must be a JSON object")
    allowed_bundle_root, allowed_bundle_hop = _load_schema_keys(BUNDLE_SCHEMA_PATH, "bundleHopEntry")
    extra_bundle_keys = sorted(set(bundle.keys()) - allowed_bundle_root)
    _require(not extra_bundle_keys, f"Multi-hop receipt bundle contains unknown additional properties: {extra_bundle_keys}")
    raw_bundle_hops = bundle.get("hops")
    if isinstance(raw_bundle_hops, list):
        for idx, b_hop in enumerate(raw_bundle_hops):
            if isinstance(b_hop, dict):
                extra_bh_keys = sorted(set(b_hop.keys()) - allowed_bundle_hop)
                _require(
                    not extra_bh_keys,
                    f"Multi-hop bundle hops[{idx}] contains unknown additional properties: {extra_bh_keys}",
                )
    _require(bundle.get("schema") == BUNDLE_SCHEMA, f"Unsupported multi-hop bundle schema: {bundle.get('schema')!r}")
    _require(bundle.get("receiptSchema") == RECEIPT_SCHEMA, f"Unsupported receiptSchema in bundle: {bundle.get('receiptSchema')!r}")

    recorded_digest = _validate_sha256(bundle.get("bundleDigestSha256"), "bundleDigestSha256")
    computed_digest = compute_bundle_digest_sha256(bundle)
    _require(
        recorded_digest == computed_digest,
        f"Tampered multi-hop receipt bundle digest: recorded={recorded_digest} != computed={computed_digest}",
    )

    resolved_receipt = _resolve_receipt_path(bundle_base, bundle.get("receiptPath"), "receiptPath")
    _require(_is_non_symlink_regular_file(resolved_receipt), f"Bundle references missing or invalid receipt: {resolved_receipt}")
    canonical_receipt = resolved_receipt.resolve(strict=True)
    if expected_receipt_path is not None:
        exp_path = Path(expected_receipt_path)
        _require(_is_non_symlink_regular_file(exp_path), f"Expected receipt path invalid: {exp_path}")
        _require(
            exp_path.resolve(strict=True) == canonical_receipt,
            f"Bundle receiptPath ({canonical_receipt}) does not match requested receipt ({exp_path.resolve(strict=True)})",
        )

    recorded_receipt_sha = _validate_sha256(bundle.get("receiptSha256"), "receiptSha256")
    actual_receipt_sha = sha256(canonical_receipt)
    _require(
        actual_receipt_sha == recorded_receipt_sha,
        f"Bundle receiptSha256 mismatch on disk: actual={actual_receipt_sha}, bundle={recorded_receipt_sha}",
    )

    summary = verify_multihop_receipt(
        canonical_receipt,
        expected_producer_sha256=expected_producer_sha256,
        expected_sdk_lock_sha256_by_edge=expected_sdk_lock_sha256_by_edge,
        strict_replay_check=True,
        routes_by_id=routes_by_id,
        packs_by_id=packs_by_id,
    )
    receipt = json.loads(canonical_receipt.read_text(encoding="utf-8"))
    _require(
        bundle.get("from") == receipt["from"]
        and bundle.get("to") == receipt["to"]
        and bundle.get("allowExperimental") == receipt["allowExperimental"]
        and bundle.get("plannedEdges") == receipt["plannedEdges"]
        and bundle.get("hopsCount") == len(receipt["hops"])
        and bundle.get("producerSha256") == receipt["producerSha256"]
        and bundle.get("sourceInventorySha256") == receipt["sourceInventorySha256"]
        and bundle.get("finalOutputInventorySha256") == summary["finalOutputInventorySha256"]
        and bundle.get("distinctHopTreeCount") == len(receipt["hops"])
        and bundle.get("distinctReportCount") == len(receipt["hops"])
        and bundle.get("distinctRuleReportCount") == len(receipt["hops"]),
        "Multi-hop bundle metadata disagrees with verified receipt",
    )
    _require(
        bundle.get("merkleRootSha256") == summary["merkleRootSha256"],
        f"Multi-hop bundle merkleRootSha256 ({bundle.get('merkleRootSha256')}) disagrees with verified Merkle root ({summary['merkleRootSha256']})",
    )
    bundle_hops = bundle.get("hops")
    _require(isinstance(bundle_hops, list) and len(bundle_hops) == len(receipt["hops"]), "Multi-hop bundle hop count disagrees with receipt")
    for idx, b_hop in enumerate(bundle_hops):
        _require(isinstance(b_hop, dict), f"Multi-hop bundle hops[{idx}] must be an object")
    for b_hop, r_hop in zip(bundle_hops, receipt["hops"]):
        fl, _ = _parse_coordinate(r_hop["from"], "from")
        tl, _ = _parse_coordinate(r_hop["to"], "to")
        expected_entry = {
            "crossLoader": fl != tl,
            "edgeId": r_hop["edgeId"],
            "from": r_hop["from"],
            "hopIndex": r_hop["hopIndex"],
            "hopProvenanceSha256": r_hop["hopProvenanceSha256"],
            "inputDir": r_hop["inputDir"],
            "inputInventorySha256": r_hop["inputInventorySha256"],
            "outputDir": r_hop["outputDir"],
            "outputInventorySha256": r_hop["outputInventorySha256"],
            "previousHopProvenanceSha256": r_hop["previousHopProvenanceSha256"],
            "reportPath": r_hop["reportPath"],
            "reportSha256": r_hop["reportSha256"],
            "ruleReportPath": r_hop["ruleReportPath"],
            "ruleReportSha256": r_hop["ruleReportSha256"],
            "sdkLockSha256": r_hop.get("sdkLockSha256"),
            "to": r_hop["to"],
        }
        _require(b_hop == expected_entry, f"Multi-hop bundle hop {r_hop['hopIndex']} ({r_hop['edgeId']}) disagrees with verified receipt")

    return {
        **summary,
        "bundleVerified": True,
        "bundleDigestSha256": recorded_digest,
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("receipt", nargs="?", type=Path, help="Path to modporter.multihop-receipt.v1 JSON file")
    parser.add_argument("--expected-producer-sha256", help="Require an exact producer JAR SHA-256")
    parser.add_argument("--strict-replay-check", action="store_true", help="Enforce strict replay invariants and Merkle root check")
    parser.add_argument("--export-bundle", type=Path, help="Export verified modporter.multihop-bundle.v1 manifest")
    parser.add_argument("--bundle", type=Path, help="Verify a modporter.multihop-bundle.v1 manifest")
    parser.add_argument("--validate-explain-plan", type=Path, help="Validate a modporter.multihop-plan.v1 JSON file against schema")
    parser.add_argument("--validate-receipt-schema", type=Path, help="Validate a modporter.multihop-receipt.v1 JSON file against schema")
    parser.add_argument("--validate-bundle-schema", type=Path, help="Validate a modporter.multihop-bundle.v1 JSON file against schema")
    args = parser.parse_args(argv)
    try:
        if args.validate_explain_plan is not None:
            doc = validate_explain_plan_json(args.validate_explain_plan.read_text(encoding="utf-8"))
            print(json.dumps({"valid": True, "schema": doc["schema"], "executable": doc["executable"], "hops": len(doc["hops"])}, indent=2, sort_keys=True))
            return 0
        if args.validate_receipt_schema is not None:
            doc = validate_receipt_json_schema(args.validate_receipt_schema.read_text(encoding="utf-8"))
            print(json.dumps({"valid": True, "schema": doc["schema"], "status": doc["status"], "hops": len(doc["hops"])}, indent=2, sort_keys=True))
            return 0
        if args.validate_bundle_schema is not None:
            doc = validate_bundle_json_schema(args.validate_bundle_schema.read_text(encoding="utf-8"))
            print(json.dumps({"valid": True, "schema": doc["schema"], "hopsCount": doc["hopsCount"], "bundleDigestSha256": doc["bundleDigestSha256"]}, indent=2, sort_keys=True))
            return 0
        if args.bundle is not None:
            summary = verify_multihop_bundle(
                args.bundle,
                expected_receipt_path=args.receipt,
                expected_producer_sha256=args.expected_producer_sha256,
            )
        elif args.export_bundle is not None:
            _require(args.receipt is not None, "--export-bundle requires a receipt path")
            bundle = export_multihop_bundle(
                args.receipt,
                args.export_bundle,
                expected_producer_sha256=args.expected_producer_sha256,
            )
            summary = verify_multihop_bundle(
                args.export_bundle,
                expected_receipt_path=args.receipt,
                expected_producer_sha256=args.expected_producer_sha256,
            )
            summary["exportedBundle"] = str(args.export_bundle)
            summary["bundleDigestSha256"] = bundle["bundleDigestSha256"]
        else:
            _require(args.receipt is not None, "Provide a receipt path, --bundle, or --validate-explain-plan")
            summary = verify_multihop_receipt(
                args.receipt,
                expected_producer_sha256=args.expected_producer_sha256,
                strict_replay_check=args.strict_replay_check,
            )
    except ValueError as exc:
        print(f"Multi-hop receipt verification failed: {exc}", file=sys.stderr)
        return 1
    print(json.dumps(summary, indent=2, sort_keys=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
