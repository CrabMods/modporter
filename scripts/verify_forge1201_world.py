"""Fail-closed verifier for Forge 1.20.1 silent paired Strict world verification runs."""

from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys

REPO_ROOT = Path(__file__).resolve().parent.parent
if str(Path(__file__).resolve().parent) not in sys.path:
    sys.path.insert(0, str(Path(__file__).resolve().parent))
from strict_artifacts import runtime_payload
from strict_runtime_diagnostics import FORGE_LOGS, forge_findings, forge_log_records

PNG_MAGIC = b"\x89PNG\r\n\x1a\n"

DIST_VIOLATION_PATTERN = re.compile(r"\bAttempted to load class .* for invalid dist\b")
DEV_SAFE_REFERENT_DIST_LINE = re.compile(
    r"\[modloading-worker-\d+/FATAL\] \[ne\.mi\.fm\.lo\.RuntimeDistCleaner/DISTXFORM\]: "
    r"Attempted to load class (?:net/minecraft/client/|com/mojang/blaze3d/)\S+ for invalid dist DEDICATED_SERVER\s*$"
)
UNCAUGHT_DIST_OR_LOAD_ERROR = re.compile(
    r"(?:java\.lang\.RuntimeException:\s*Attempted to load class|BootstrapMethodError|Caused by:.*invalid dist|"
    r"\bModLoadingException\b|\bFailed to create mod instance\b|\bErrors occurred during loading\b|"
    r"\bFatal error occurred launching Minecraft\b|Exception caught during firing event|\bUnsafe Referent usage found\b)"
)

LOG_FATAL_PATTERNS = (
    re.compile(r"\[minecraft/ArgumentTypes\]: Could not (?:serialize|deserialize)\b"),
    re.compile(r"\bjava\.util\.ConcurrentModificationException\b"),
    re.compile(r"\bMixin apply failed\b"),
    re.compile(r"(?:Couldn't parse element loot_tables:|Failed to load function |Failed to load model [^ ]+:models/)"),
    re.compile(r"\bFatal error occurred launching Minecraft\b"),
    re.compile(r"\bModLoadingException\b"),
    re.compile(r"\bFailed to create mod instance\b"),
    re.compile(r"\bErrors occurred during loading\b"),
    DIST_VIOLATION_PATTERN,
    re.compile(r"\bjava\.lang\.NoSuchMethodError\b"),
    re.compile(r"\bjava\.lang\.NoSuchFieldError\b"),
    re.compile(r"\bjava\.lang\.NoClassDefFoundError\b"),
    re.compile(r"\bjava\.lang\.ClassNotFoundException\b"),
    re.compile(r"Exception caught during firing event"),
    re.compile(r"\bUnsafe Referent usage found\b"),
)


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


def _check_log_clean(log_path: Path, label: str, errors: list[str], target_namespaces: list[str] | None = None) -> None:
    if not log_path.is_file():
        errors.append(f"Missing {label}: {log_path}")
        return
    text = log_path.read_text(encoding="utf-8", errors="replace")
    errors.extend(forge_findings(text, label))
    datapack_pats = [
        re.compile(rf"(?:Parsing error loading recipe|Couldn't parse loot table|Couldn't parse loot modifier|Parsing error loading biome modifier|Parsing error loading.*?) {re.escape(ns)}:")
        for ns in (target_namespaces or [])
    ]
    lines = text.splitlines()
    has_uncaught_dist_or_load_error = any(UNCAUGHT_DIST_OR_LOAD_ERROR.search(l) for l in lines)
    for line in lines:
        matched = False
        for pat in LOG_FATAL_PATTERNS:
            if pat.search(line):
                if (
                    pat is DIST_VIOLATION_PATTERN
                    and not has_uncaught_dist_or_load_error
                    and DEV_SAFE_REFERENT_DIST_LINE.search(line)
                ):
                    matched = True
                    break
                errors.append(f"{label} fatal pattern ({pat.pattern}): {line.strip()[:220]}")
                matched = True
                break
        if matched:
            continue
        for pat in datapack_pats:
            if pat.search(line):
                errors.append(f"{label} datapack error ({pat.pattern}): {line.strip()[:220]}")
                break


def verify_run(
    run_dir: Path,
    repo_root: Path | None = None,
    expected_modporter_jar: Path | None = None,
    upstream_dir: Path | None = None,
    converted_dir: Path | None = None,
) -> tuple[bool, list[str]]:
    errors: list[str] = []
    manifest = _load_json(run_dir / "run-manifest.json", "run-manifest.json", errors)
    if manifest is None:
        return False, errors

    # 1. Exit codes and production JAR hash
    for key in ("buildExit", "serverInitialExit", "clientExit", "serverReopenExit"):
        if manifest.get(key) != 0:
            errors.append(f"Non-zero exit code for {key}: {manifest.get(key)}")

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
        verifier = repo_root / "scripts" / "verify_forge1201_rule_scope.py"
        if not verifier.is_file():
            errors.append(f"Missing rule scope verifier: {verifier}")
        else:
            cmd = [sys.executable, "-B", str(verifier), "--repo", str(repo_root)]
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

    client_only = manifest.get("clientOnlyTarget") is True
    for receipt, phase in ((srv_init, "server-initial"), (srv_reopen, "server-reopen"), (cli_rec, "client")):
        if receipt is not None and (receipt.get("phase") != phase or receipt.get("failures")):
            errors.append(f"Invalid {phase} phase or nonempty failure list")
    if srv_init and srv_init.get("clientOnlyTarget") is not client_only:
        errors.append("Inconsistent client-only target scope")

    target_namespaces = []
    if srv_init is not None:
        if srv_init.get("passed") is not True:
            errors.append(f"server-initial failed: {srv_init.get('failures')}")
        if manifest.get("playerPlacement") and (
            not srv_init.get("playerPlacements") or srv_init["playerPlacements"] != srv_init.get("placedBlockCount")
        ):
            errors.append("Missing player placement callbacks")
        if srv_init.get("clientJoined") is not True:
            errors.append("server-initial never observed paired client join")
        raw_targets = srv_init.get("targetModIds") or []
        if isinstance(raw_targets, list):
            target_namespaces = [str(x) for x in raw_targets if x]
        loaded_targets = srv_init.get("loadedTargetModIds")
        if not target_namespaces:
            errors.append("Missing expected target mod IDs")
        if not client_only:
            if loaded_targets is not None:
                if not isinstance(loaded_targets, list) or not all(t in loaded_targets for t in target_namespaces):
                    errors.append("server-initial did not load all target mod IDs")
            elif int(srv_init.get("placedBlockCount", 0)) == 0 and int(srv_init.get("verifiedItemCount", 0)) == 0 and int(srv_init.get("verifiedEntityCount", 0)) == 0:
                errors.append("server-initial verified zero target content (blocks/items/entities)")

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
        client_ids = cli_rec.get("loadedTargetModIds")
        if not isinstance(client_ids, list) or not all(t in client_ids for t in target_namespaces):
            errors.append("client probe did not load all target mod IDs")
        if int(cli_rec.get("screenshotWidth", 0)) <= 0 or int(cli_rec.get("screenshotHeight", 0)) <= 0:
            errors.append("client receipt reported zero screenshot dimensions")
        if int(cli_rec.get("screenshotDistinctPixels", 0)) < 4:
            errors.append(f"client screenshot too uniform: distinctPixels={cli_rec.get('screenshotDistinctPixels')}")

    if iso_rec is not None:
        if iso_rec.get("active") is not True or iso_rec.get("windowHintsApplied") is not True or iso_rec.get("createWindowIntercepted") is not True:
            errors.append(f"desktop isolation incomplete: {iso_rec}")

    # 4. PNG header check
    shot_path = Path(manifest.get("screenshotPath", ""))
    if not shot_path.is_file():
        errors.append(f"Missing screenshot PNG: {shot_path}")
    else:
        data = shot_path.read_bytes()
        if not data.startswith(PNG_MAGIC) or len(data) < 128:
            errors.append(f"Invalid or tiny PNG screenshot at {shot_path} ({len(data)} bytes)")

    # 5. Clean logs
    try:
        records = forge_log_records(run_dir)
        for key, value in records.items():
            if manifest.get(key) != value:
                errors.append(f"Missing or changed log binding: {key}")
    except (OSError, ValueError) as exc:
        errors.append(str(exc))
    for name in FORGE_LOGS.values():
        log = run_dir / name
        if log.is_file() and not log.is_symlink():
            _check_log_clean(log, name, errors, target_namespaces)

    return len(errors) == 0, errors


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Verify a Forge 1.20.1 strict paired world run.")
    parser.add_argument("--run-dir", type=Path, required=True)
    parser.add_argument("--repo", type=Path, default=None)
    parser.add_argument("--modporter-jar", type=Path, default=None)
    parser.add_argument("--upstream", type=Path, default=None)
    parser.add_argument("--converted", type=Path, default=None)
    args = parser.parse_args(argv)
    ok, errors = verify_run(
        args.run_dir,
        repo_root=args.repo,
        expected_modporter_jar=args.modporter_jar,
        upstream_dir=args.upstream,
        converted_dir=args.converted,
    )
    if not ok:
        for err in errors:
            print(f"FAIL: {err}", file=sys.stderr)
        return 1
    print(f"Forge 1.20.1 paired strict verification passed: {args.run_dir}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
