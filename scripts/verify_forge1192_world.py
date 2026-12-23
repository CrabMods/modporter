"""Fail-closed verifier for Forge 1.19.2 silent paired Strict world verification runs."""

from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import zipfile

REPO_ROOT = Path(__file__).resolve().parent.parent
if str(Path(__file__).resolve().parent) not in sys.path:
    sys.path.insert(0, str(Path(__file__).resolve().parent))
import forge1192_diagnostic_audit as diag_audit
from strict_artifacts import runtime_payload

PNG_MAGIC = b"\x89PNG\r\n\x1a\n"

# Back-compat re-exports used by existing tests.
LOG_FATAL_PATTERNS = diag_audit.ALWAYS_FATAL_PATTERNS
DIST_VIOLATION_PATTERN = diag_audit.DIST_VIOLATION_PATTERN
UNCAUGHT_DIST_OR_LOAD_ERROR = diag_audit.UNCAUGHT_DIST_OR_LOAD_ERROR


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _load_json(path: Path, label: str, errors: list[str]) -> dict | None:
    if not path.is_file():
        errors.append(f"Missing {label}: {path}")
        return None
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        if not isinstance(data, dict):
            errors.append(f"{label} must be a JSON object: {path}")
            return None
        return data
    except Exception as exc:
        errors.append(f"Invalid JSON in {label} ({path}): {exc}")
        return None


def _id_namespace(raw_id: str) -> str:
    return raw_id.split(":", 1)[0] if ":" in raw_id else ""


def _check_placed_state(
    state_path: Path,
    srv_init: dict | None,
    srv_reopen: dict | None,
    cli_rec: dict | None,
    target_namespaces: list[str],
    errors: list[str],
) -> None:
    state = _load_json(state_path, "placed-state.json", errors)
    if state is None:
        return
    blocks = state.get("placedBlocks")
    items = state.get("items")
    entities = state.get("entities")
    dims = state.get("dimensions")
    for name, val in (("placedBlocks", blocks), ("items", items), ("entities", entities), ("dimensions", dims)):
        if not isinstance(val, list):
            errors.append(f"placed-state.json field {name!r} must be a list")
            return

    ns_set = set(target_namespaces)
    block_ids: list[str] = []
    block_entity_count = 0
    for rec in blocks:
        if not isinstance(rec, dict) or not isinstance(rec.get("id"), str):
            errors.append("placed-state.json contains invalid placedBlocks entry")
            return
        bid = rec["id"]
        if ns_set and _id_namespace(bid) not in ns_set:
            errors.append(f"placed-state.json block outside target namespace: {bid}")
        block_ids.append(bid)
        if rec.get("entityBlock") is True:
            block_entity_count += 1
    if len(block_ids) != len(set(block_ids)):
        errors.append("placed-state.json contains duplicate placedBlocks IDs")

    for label, lst in (("items", items), ("entities", entities)):
        if not all(isinstance(x, str) for x in lst):
            errors.append(f"placed-state.json {label} entries must be strings")
            return
        if len(lst) != len(set(lst)):
            errors.append(f"placed-state.json contains duplicate {label} IDs")
        if ns_set:
            for x in lst:
                if _id_namespace(x) not in ns_set:
                    errors.append(f"placed-state.json {label} entry outside target namespace: {x}")

    if not all(isinstance(x, str) for x in dims) or len(dims) != len(set(dims)):
        errors.append("placed-state.json dimensions must be unique strings")
        return

    if srv_init is not None:
        if len(blocks) != srv_init.get("placedBlockCount"):
            errors.append(f"placed-state.json placedBlocks ({len(blocks)}) != server-initial placedBlockCount ({srv_init.get('placedBlockCount')})")
        if block_entity_count != srv_init.get("verifiedBlockEntityCount"):
            errors.append(f"placed-state.json entityBlock count ({block_entity_count}) != server-initial verifiedBlockEntityCount ({srv_init.get('verifiedBlockEntityCount')})")
        if len(items) != srv_init.get("verifiedItemCount"):
            errors.append(f"placed-state.json items ({len(items)}) != server-initial verifiedItemCount ({srv_init.get('verifiedItemCount')})")
        if len(entities) != srv_init.get("verifiedEntityCount"):
            errors.append(f"placed-state.json entities ({len(entities)}) != server-initial verifiedEntityCount ({srv_init.get('verifiedEntityCount')})")
        if len(dims) != srv_init.get("verifiedDimensionCount"):
            errors.append(f"placed-state.json dimensions ({len(dims)}) != server-initial verifiedDimensionCount ({srv_init.get('verifiedDimensionCount')})")
        srv_dims = srv_init.get("dimensions")
        if isinstance(srv_dims, list) and sorted(srv_dims) != sorted(dims):
            errors.append(f"placed-state.json dimensions {sorted(dims)} != server-initial dimensions {sorted(srv_dims)}")

    if srv_reopen is not None:
        if len(blocks) != srv_reopen.get("placedBlockCount"):
            errors.append(f"placed-state.json placedBlocks ({len(blocks)}) != server-reopen placedBlockCount ({srv_reopen.get('placedBlockCount')})")
        if block_entity_count != srv_reopen.get("verifiedBlockEntityCount"):
            errors.append(f"placed-state.json entityBlock count ({block_entity_count}) != server-reopen verifiedBlockEntityCount ({srv_reopen.get('verifiedBlockEntityCount')})")
        reopen_dims = srv_reopen.get("dimensions")
        if isinstance(reopen_dims, list) and sorted(reopen_dims) != sorted(dims):
            errors.append(f"placed-state.json dimensions {sorted(dims)} != server-reopen dimensions {sorted(reopen_dims)}")

    if cli_rec is not None:
        if cli_rec.get("checkedBlockCount") != len(blocks):
            errors.append(f"client checkedBlockCount ({cli_rec.get('checkedBlockCount')}) != placed-state placedBlocks ({len(blocks)})")
        if cli_rec.get("checkedItemCount") != len(items):
            errors.append(f"client checkedItemCount ({cli_rec.get('checkedItemCount')}) != placed-state items ({len(items)})")
        if cli_rec.get("checkedEntityCount") != len(entities):
            errors.append(f"client checkedEntityCount ({cli_rec.get('checkedEntityCount')}) != placed-state entities ({len(entities)})")
        visited_dims = cli_rec.get("visitedDimensions")
        if isinstance(visited_dims, list):
            if len(visited_dims) != len(dims) or sorted(visited_dims) != sorted(dims):
                errors.append(f"client visitedDimensions ({visited_dims}) != placed-state dimensions ({dims})")
        elif len(dims) > 0:
            errors.append("client receipt missing visitedDimensions for non-empty custom dimensions")


def verify_run(
    run_dir: Path,
    repo_root: Path | None = None,
    expected_modporter_jar: Path | None = None,
    upstream_dir: Path | None = None,
    converted_dir: Path | None = None,
    diagnostic_evidence: dict | None = None,
    expected_log_sha256: dict[str, str] | None = None,
    assets_root: Path | None = None,
) -> tuple[bool, list[str]]:
    ok, errors, _audit = verify_run_with_audit(
        run_dir,
        repo_root=repo_root,
        expected_modporter_jar=expected_modporter_jar,
        upstream_dir=upstream_dir,
        converted_dir=converted_dir,
        diagnostic_evidence=diagnostic_evidence,
        expected_log_sha256=expected_log_sha256,
        assets_root=assets_root,
    )
    return ok, errors


def verify_run_with_audit(
    run_dir: Path,
    repo_root: Path | None = None,
    expected_modporter_jar: Path | None = None,
    upstream_dir: Path | None = None,
    converted_dir: Path | None = None,
    diagnostic_evidence: dict | None = None,
    expected_log_sha256: dict[str, str] | None = None,
    assets_root: Path | None = None,
) -> tuple[bool, list[str], dict | None]:
    errors: list[str] = []
    manifest = _load_json(run_dir / "run-manifest.json", "run-manifest.json", errors)
    if manifest is None:
        return False, errors, None

    control_only = bool(manifest.get("controlOnly"))

    # 1. Exit codes and production/userdev JAR hashes
    for key in ("buildExit", "serverInitialExit", "clientExit", "serverReopenExit"):
        if manifest.get(key) != 0:
            errors.append(f"Non-zero exit code for {key}: {manifest.get(key)}")

    if not control_only:
        prod_jar_raw = manifest.get("productionJar")
        if not prod_jar_raw or not Path(prod_jar_raw).is_file():
            errors.append(f"Missing built productionJar: {prod_jar_raw}")
        else:
            actual_jar_sha = _sha256(Path(prod_jar_raw))
            if actual_jar_sha != manifest.get("targetJarSha256"):
                errors.append(f"productionJar SHA-256 mismatch: expected {manifest.get('targetJarSha256')}, got {actual_jar_sha}")
            if manifest.get("targetJarRuntimePayloadSha256"):
                try:
                    actual_payload_sha = runtime_payload(Path(prod_jar_raw))
                    if actual_payload_sha != manifest["targetJarRuntimePayloadSha256"]:
                        errors.append(
                            f"productionJar runtimePayload SHA-256 mismatch: expected {manifest['targetJarRuntimePayloadSha256']}, got {actual_payload_sha}"
                        )
                except Exception as exc:
                    errors.append(f"Invalid productionJar archive for runtimePayload check ({prod_jar_raw}): {exc}")

        userdev_path = run_dir / "target-userdev.jar"
        if not userdev_path.is_file() or not zipfile.is_zipfile(userdev_path):
            errors.append(f"Missing or invalid target-userdev.jar: {userdev_path}")

    # 2. ModPorter JAR SHA-256 & rule-scope / zero-reflection audit
    if expected_modporter_jar is not None:
        if not expected_modporter_jar.is_file():
            errors.append(f"Missing expected ModPorter JAR: {expected_modporter_jar}")
        else:
            expected_sha = _sha256(expected_modporter_jar)
            recorded_sha = manifest.get("modporterJarSha256")
            if recorded_sha != expected_sha:
                errors.append(f"modporterJarSha256 mismatch: expected {expected_sha}, got {recorded_sha}")

    if repo_root is not None:
        verifier = repo_root / "scripts" / "verify_forge1192_rule_scope.py"
        if not verifier.is_file():
            errors.append(f"Missing rule scope verifier: {verifier}")
        else:
            cmd = [sys.executable, str(verifier), "--repo", str(repo_root)]
            if expected_modporter_jar is not None and expected_modporter_jar.is_file():
                cmd.extend(["--jar", str(expected_modporter_jar)])
            elif manifest.get("modporterJar") and Path(manifest["modporterJar"]).is_file():
                cmd.extend(["--jar", str(manifest["modporterJar"])])
            if upstream_dir is not None and converted_dir is not None:
                cmd.extend(["--upstream", str(upstream_dir), "--converted", str(converted_dir)])
            proc = subprocess.run(cmd, capture_output=True, text=True)
            if proc.returncode != 0:
                errors.append(f"Rule scope / reflection check failed: {(proc.stderr or proc.stdout).strip()}")

    # 3. Receipts
    srv_init = _load_json(Path(manifest.get("serverInitialReceipt", "")), "server-initial-receipt.json", errors)
    srv_reopen = _load_json(Path(manifest.get("serverReopenReceipt", "")), "server-reopen-receipt.json", errors)
    cli_rec = _load_json(Path(manifest.get("clientReceipt", "")), "client-receipt.json", errors)
    iso_rec = _load_json(Path(manifest.get("isolationReceipt", "")), "desktop-isolation.json", errors)

    target_namespaces: list[str] = []
    if srv_init is not None:
        if srv_init.get("passed") is not True:
            errors.append(f"server-initial failed: {srv_init.get('failures')}")
        if srv_init.get("clientJoined") is not True:
            errors.append("server-initial never observed paired client join")
        raw_targets = srv_init.get("targetModIds") or []
        if isinstance(raw_targets, list):
            target_namespaces = [str(x) for x in raw_targets if x]
        loaded_targets = srv_init.get("loadedTargetModIds")
        if not control_only:
            if not isinstance(loaded_targets, list) or not loaded_targets:
                errors.append("server-initial loaded zero target mod IDs")
            elif target_namespaces and sorted(str(x) for x in loaded_targets) != sorted(target_namespaces):
                errors.append(
                    f"server-initial loadedTargetModIds ({sorted(loaded_targets)}) != targetModIds ({sorted(target_namespaces)})"
                )
            if int(srv_init.get("registeredBlockEntityTypeCount", 0)) > 0 and int(srv_init.get("verifiedBlockEntityCount", 0)) == 0:
                errors.append("server-initial registered BlockEntityTypes but verified zero BlockEntities")
        elif loaded_targets:
            errors.append(f"control-only run unexpectedly loaded target mods: {loaded_targets}")

    if srv_reopen is not None:
        if srv_reopen.get("passed") is not True:
            errors.append(f"server-reopen failed: {srv_reopen.get('failures')}")
        if srv_init is not None:
            for field in ("placedBlockCount", "verifiedBlockEntityCount", "verifiedDimensionCount"):
                if srv_reopen.get(field) != srv_init.get(field):
                    errors.append(
                        f"server-reopen {field} ({srv_reopen.get(field)}) != server-initial ({srv_init.get(field)})"
                    )

    if cli_rec is not None:
        if cli_rec.get("passed") is not True:
            errors.append(f"client probe failed: {cli_rec.get('failures')}")
        if int(cli_rec.get("screenshotWidth", 0)) <= 0 or int(cli_rec.get("screenshotHeight", 0)) <= 0:
            errors.append("client receipt reported zero screenshot dimensions")
        if int(cli_rec.get("screenshotDistinctPixels", 0)) < 4:
            errors.append(f"client screenshot too uniform: distinctPixels={cli_rec.get('screenshotDistinctPixels')}")
        checked_items = int(cli_rec.get("checkedItemCount", -1))
        input_actions = int(cli_rec.get("inputActionsExecuted", -1))
        if checked_items < 0 or input_actions != 6 * checked_items:
            errors.append(
                f"client inputActionsExecuted ({input_actions}) != 6 * checkedItemCount ({checked_items})"
            )

    if iso_rec is not None:
        if iso_rec.get("active") is not True or iso_rec.get("windowHintsApplied") is not True or iso_rec.get("createWindowIntercepted") is not True:
            errors.append(f"desktop isolation incomplete: {iso_rec}")

    # Cross-check placed-state.json consistency across all receipts.
    if not control_only:
        _check_placed_state(run_dir / "placed-state.json", srv_init, srv_reopen, cli_rec, target_namespaces, errors)

    # 4. PNG header check
    shot_path = Path(manifest.get("screenshotPath", ""))
    if not shot_path.is_file():
        errors.append(f"Missing screenshot PNG: {shot_path}")
    else:
        data = shot_path.read_bytes()
        if not data.startswith(PNG_MAGIC) or len(data) < 128:
            errors.append(f"Invalid or tiny PNG screenshot at {shot_path} ({len(data)} bytes)")

    # 5. Strict 6-log (+ GameTest) zero-exemption diagnostic audit
    client_joined = bool(srv_init.get("clientJoined")) if srv_init is not None else True
    audit = diag_audit.audit_run_logs(
        run_dir,
        manifest,
        target_namespaces=target_namespaces,
        diagnostic_evidence=diagnostic_evidence,
        assets_root=assets_root,
        client_joined=client_joined,
    )
    errors.extend(audit["blockingFindings"])

    # 6. Require valid recorded & expected SHA-256 for ALL 6 original logs.
    hash_keys = {
        "serverInitialLog": "serverInitialLogSha256",
        "serverInitialGameLog": "serverInitialGameLogSha256",
        "serverReopenLog": "serverReopenLogSha256",
        "serverReopenGameLog": "serverReopenGameLogSha256",
        "clientLog": "clientLogSha256",
        "clientLatestLog": "clientLatestLogSha256",
    }
    for role, sha_key in hash_keys.items():
        actual_sha = audit["logSha256s"].get(role)
        recorded_sha = manifest.get(sha_key)
        if not isinstance(recorded_sha, str) or not re.fullmatch(r"[a-f0-9]{64}", recorded_sha):
            errors.append(f"Missing or invalid {sha_key} in run-manifest.json")
        elif actual_sha and recorded_sha != actual_sha:
            errors.append(f"{sha_key} mismatch vs run-manifest.json: expected {recorded_sha}, got {actual_sha}")
        if expected_log_sha256 and sha_key in expected_log_sha256:
            exp = expected_log_sha256[sha_key]
            if actual_sha != exp:
                errors.append(f"{sha_key} mismatch vs expected pin: expected {exp}, got {actual_sha}")

    return len(errors) == 0, errors, audit


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Verify a Forge 1.19.2 strict paired world run.")
    parser.add_argument("--run-dir", type=Path, required=True)
    parser.add_argument("--repo", type=Path, default=None)
    parser.add_argument("--modporter-jar", type=Path, default=None)
    parser.add_argument("--upstream", type=Path, default=None)
    parser.add_argument("--converted", type=Path, default=None)
    parser.add_argument("--diagnostic-evidence", type=Path, default=None)
    parser.add_argument("--expected-log-sha256", default=None, help="JSON object mapping *LogSha256 keys to expected hashes")
    parser.add_argument("--audit-out", type=Path, default=None)
    args = parser.parse_args(argv)
    evidence = json.loads(args.diagnostic_evidence.read_text(encoding="utf-8")) if args.diagnostic_evidence else None
    expected_logs = json.loads(args.expected_log_sha256) if args.expected_log_sha256 else None
    ok, errors, audit = verify_run_with_audit(
        args.run_dir,
        repo_root=args.repo,
        expected_modporter_jar=args.modporter_jar,
        upstream_dir=args.upstream,
        converted_dir=args.converted,
        diagnostic_evidence=evidence,
        expected_log_sha256=expected_logs,
    )
    if args.audit_out is not None and audit is not None:
        args.audit_out.parent.mkdir(parents=True, exist_ok=True)
        args.audit_out.write_text(json.dumps(audit, indent=2) + "\n", encoding="utf-8")
    if not ok:
        for err in errors:
            print(f"FAIL: {err}", file=sys.stderr)
        return 1
    print(f"Forge 1.19.2 paired strict verification passed: {args.run_dir}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
