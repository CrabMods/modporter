"""Run the strict case matrix and reuse passing receipts for identical cases."""

import argparse
import json
from pathlib import Path

from strict_case_cache import file_sha, read, run_case


def run_matrix(cases, reuse_only=False):
    names = [case["scope"]["case"] for case in cases]
    if not names or len(names) != len(set(names)):
        raise ValueError("The strict matrix needs a nonempty set of unique cases")
    if any(case["scope"]["mode"] != "full" for case in cases):
        raise ValueError("A full matrix must bind the migration producer for every case")
    producer_paths = {Path(case["scope"]["files"]["producer"]) for case in cases}
    producer_hashes = {file_sha(path) for path in producer_paths}
    if len(producer_hashes) != 1:
        raise ValueError("Every strict case must use the same producer SHA-256")
    producer_sha = producer_hashes.pop()
    results = []
    for name, case in zip(names, cases):
        status = run_case(case["scope"], case["cache"], case.get("receipt"), case.get("command", ()), reuse_only)
        if status["passed"] and read(status["accepted"]["path"])["producer"]["sha256"] != producer_sha:
            raise ValueError(f"{name} passed with a different producer SHA-256")
        results.append({"case": name, **status})
    if any(file_sha(path) != producer_sha for path in producer_paths):
        raise ValueError("The producer SHA-256 changed during the strict matrix")
    failed = [case["case"] for case in results if not case["passed"]]
    return {
        "schema": "modporter.strict-matrix-cache-result.v1", "passed": not failed,
        "producerSha256": producer_sha,
        "untested": failed if reuse_only else [], "failed": [] if reuse_only else failed,
        "reused": sum(case["reused"] for case in results),
        "freshPassed": sum(case["passed"] and not case["reused"] for case in results),
        "cases": results,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--matrix", type=Path, required=True)
    parser.add_argument("--receipt", type=Path, required=True)
    parser.add_argument("--reuse-only", action="store_true")
    args = parser.parse_args()
    if args.receipt.exists():
        parser.error("The matrix receipt must use a fresh path")
    report = run_matrix(read(args.matrix)["cases"], args.reuse_only)
    with args.receipt.open("x", encoding="utf-8") as stream:
        json.dump(report, stream, indent=2, sort_keys=True)
        stream.write("\n")
    print(json.dumps({key: report[key] for key in ("passed", "reused", "freshPassed", "failed", "untested")}))
    return 0 if report["passed"] else 3 if args.reuse_only else 2


if __name__ == "__main__":
    raise SystemExit(main())
