"""Bootstrap paired Forge 1.19.2 (43.5.0) and Forge 1.18.2 (40.3.0) SDKs and write sdk-lock.json."""

from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import shutil
import sys

SCRIPT_DIR = Path(__file__).resolve().parent
if str(SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPT_DIR))

import prepare_forge1192_sdk as fwd

ROUTE_ID = "forge-1.19.2-to-forge-1.18.2"
FWD_ROUTE_ID = "forge-1.18.2-to-forge-1.19.2"
SCHEMA_ID = "modporter.sdk-pair.v1"


def write_reversed_lock(fwd_lock_path: Path, out_lock_path: Path) -> dict:
    body = json.loads(fwd_lock_path.read_text(encoding="utf-8"))
    if body.get("schema") != SCHEMA_ID or body.get("route") != FWD_ROUTE_ID:
        raise ValueError(f"Unexpected forward lock format in {fwd_lock_path}")
    rev = {
        "schema": SCHEMA_ID,
        "route": ROUTE_ID,
        "source": body["target"],
        "target": body["source"],
        "sourceClasspath": body["targetClasspath"],
        "targetClasspath": body["sourceClasspath"],
    }
    out_lock_path.parent.mkdir(parents=True, exist_ok=True)
    out_lock_path.write_text(json.dumps(rev, indent=2) + "\n", encoding="utf-8", newline="\n")
    return rev


def verify_lock(lock_path: Path) -> dict:
    resolved = lock_path.resolve(strict=True)
    body = json.loads(resolved.read_text(encoding="utf-8"))
    if body.get("schema") != SCHEMA_ID:
        raise ValueError(f"Unexpected SDK lock schema: {body.get('schema')!r}")
    if body.get("route") != ROUTE_ID:
        raise ValueError(f"Unexpected SDK lock route: {body.get('route')!r}")
    base = resolved.parent
    src_path = (base / body["source"]["path"]).resolve(strict=True)
    dst_path = (base / body["target"]["path"]).resolve(strict=True)
    if fwd.sha256_file(src_path) != body["source"]["sha256"]:
        raise ValueError("Source SDK SHA-256 mismatch")
    if fwd.sha256_file(dst_path) != body["target"]["sha256"]:
        raise ValueError("Target SDK SHA-256 mismatch")
    if body["source"]["sha256"] == body["target"]["sha256"]:
        raise ValueError("Identical source and target SDK SHA-256")
    return body


def bootstrap_sdks(
    work: Path,
    out_lock_path: Path,
    repo_root: Path,
    java17: Path,
    gradle_home: Path,
    emit_forward_lock: Path | None = None,
) -> Path:
    resolved_out = out_lock_path.resolve()
    fwd_lock = emit_forward_lock.resolve() if emit_forward_lock else (resolved_out.parent / "sdk-lock-1182-to-1192.json").resolve()
    fwd.bootstrap_sdks(work, fwd_lock, repo_root, java17, gradle_home)
    write_reversed_lock(fwd_lock, resolved_out)
    verify_lock(resolved_out)
    return resolved_out


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True, help="Output sdk-lock.json for forge-1.19.2-to-forge-1.18.2")
    parser.add_argument("--emit-forward-lock", type=Path, default=None, help="Optional forward sdk-lock.json path")
    parser.add_argument("--java-17", type=Path, default=None)
    parser.add_argument("--gradle-home", type=Path, default=None)
    parser.add_argument("--repo", type=Path, default=None)
    args = parser.parse_args(argv)

    repo_root = (args.repo or Path(__file__).resolve().parents[1]).resolve(strict=True)
    java17 = fwd.resolve_java(
        args.java_17,
        "MODPORTER_JAVA_17_HOME",
        "MODPORTER_GATE_JAVA_17_HOME",
        "JAVA_HOME_17_X64",
        "JAVA_HOME",
        required_major=17,
        repo_root=repo_root,
    )
    gradle_home = (
        args.gradle_home.resolve()
        if args.gradle_home is not None
        else Path(os.environ["GRADLE_USER_HOME"]).resolve()
        if os.environ.get("GRADLE_USER_HOME", "").strip()
        else (args.work / "gradle-home").resolve()
    )
    fwd_lock = args.emit_forward_lock.resolve() if args.emit_forward_lock else (args.output.parent / "sdk-lock-1182-to-1192.json").resolve()
    out_lock = bootstrap_sdks(args.work, args.output, repo_root, java17, gradle_home, emit_forward_lock=fwd_lock)
    print(json.dumps({"sdkLock": str(out_lock), "forwardSdkLock": str(fwd_lock)}, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
