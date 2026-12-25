"""Component smoke runner for the forge-1.18.2-to-forge-1.16.5 backport route."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys

ROUTE_ID = "forge-1.18.2-to-forge-1.16.5"


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def _resolve_java(*env_keys: str) -> str:
    exe = "java.exe" if os.name == "nt" else "java"
    for key in env_keys:
        val = os.environ.get(key, "").strip()
        if val:
            candidate = Path(val).resolve() / "bin" / exe
            if candidate.is_file():
                return str(candidate)
    found = shutil.which(exe)
    if found:
        return found
    raise FileNotFoundError(f"Could not locate {exe} from {env_keys}")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--route", required=True)
    parser.add_argument("--work", type=Path, required=True)
    parser.add_argument("--result", type=Path, required=True)
    parser.add_argument("--sdk-lock", type=Path)
    parser.add_argument("--source", type=Path)
    args = parser.parse_args()

    if args.route != ROUTE_ID:
        raise ValueError(f"Unexpected route {args.route} (expected {ROUTE_ID})")
    if not args.sdk_lock or not args.sdk_lock.is_file():
        raise FileNotFoundError("forge-1.18.2-to-forge-1.16.5 smoke requires --sdk-lock")

    args.work.mkdir(parents=True, exist_ok=True)
    project_out = args.work / "out"
    report_path = args.work / "report.json"
    java17 = _resolve_java("MODPORTER_JAVA_17_HOME", "JAVA_HOME")
    src = args.source
    if src is None:
        raise ValueError("--source project directory is required for smoke execution")

    cmd = [
        java17,
        "-jar",
        str(args.jar.resolve()),
        "port",
        "--from",
        "forge@1.18.2",
        "--to",
        "forge@1.16.5",
        "--experimental",
        "--offline",
        "--sdk-lock",
        str(args.sdk_lock.resolve()),
        "--src",
        str(src.resolve()),
        "--out",
        str(project_out.resolve()),
        "--report",
        str(report_path.resolve()),
    ]
    proc = subprocess.run(cmd, check=False, text=True, capture_output=True)
    passed = proc.returncode == 0 and report_path.is_file()
    result = {
        "route": ROUTE_ID,
        "passed": passed,
        "producer": _sha256(args.jar),
        "report": str(report_path.relative_to(args.work)) if report_path.is_file() else "",
        "project": str(project_out.relative_to(args.work)) if project_out.is_dir() else "",
        "built": [],
        "exitCode": proc.returncode,
        "stdout": proc.stdout[-4000:],
        "stderr": proc.stderr[-4000:],
    }
    args.result.parent.mkdir(parents=True, exist_ok=True)
    args.result.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
