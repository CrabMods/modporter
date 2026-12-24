#!/usr/bin/env python3
"""Bind the Forge 1.19.2 gate to the previous all11 inputs, not their moving branches.

This is a read-only preflight of source identity. It is not the runtime gate
and does not invoke the older NeoForge runner.
"""
from __future__ import annotations

import argparse
import csv
import hashlib
import json
import re
import sys
from pathlib import Path

from prepare_worldedit_benchmark import EXPECTED_TREE, UPSTREAM_COMMIT, verify_prepared
from verify_strict_acceptance import verify_original_input

ROOT = Path(__file__).resolve().parents[1]
BENCHMARKS = ROOT / "src/test/resources/benchmarks"
ROUTE = "forge-1.20.1-to-forge-1.19.2"
CANONICAL_BASE = "71a548005ee468a3273d4e171510e4b3cdd3e485"
# The route lock records the historical manifest at CANONICAL_BASE (then
# mostly branch names). The checked-in TSV now freezes all eleven inputs.
# Review the records together before advancing any of these byte identities.
ORIGINAL_MANIFEST = "0398285803261362193928e31ab8373eeacf0dfe605d5a91745621137f7e3f3c"
FROZEN_MANIFEST = "835a5581c2b8cb4c868ce266626f2c0ca59aa95fffd4359472ba6152e873ed96"
ROUTE_LOCK = "a6f171e3a16a41e3933bbf44b857a28239909a421b2e9846c9211e964617db8a"
STRICT_051 = "0023a2dae0b16a9b1c964490188554d556d612511d0f1b28755157c56a26db6c"
CREATE_HASH = "d6a7482014bf52793ea6d949019142a0c8337e5496f6f282411fb752a85324e9"
CREATE_ALGORITHM = "sha256-relative-nul-size-nul-file-sha256-lf-v1"
WORLDEDIT_HEAD = "b04ab0e267285e51bcc064a25cf429f10f9b4aba"
WORLDEDIT_TREE = "781261ac5a63f3f15d79d83bb487bb3e2972d46d"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def load_lock(benchmarks=BENCHMARKS, canonical_root=ROOT):
    return _validate_inputs(
        (benchmarks / "real-mods.tsv").read_bytes(),
        (benchmarks / "forge1192-backport-strict-inputs.json").read_bytes(),
        (canonical_root / "docs/strict-0.5.1.json").read_bytes(),
    )


def _validate_inputs(manifest, route_lock, strict_report):
    """Check the bytes we actually parse. The release README is not a source of pins."""
    require(hashlib.sha256(manifest).hexdigest() == FROZEN_MANIFEST, "Frozen strict manifest changed")
    require(hashlib.sha256(route_lock).hexdigest() == ROUTE_LOCK, "Backport input lock changed")
    require(hashlib.sha256(strict_report).hexdigest() == STRICT_051, "Strict 0.5.1 baseline changed")
    lock = json.loads(route_lock)
    require(lock["schema"] == "modporter.forge1192.strict-inputs.v1" and lock["route"] == ROUTE
            and lock["canonicalBase"] == CANONICAL_BASE and lock["manifestSha256"] == ORIGINAL_MANIFEST,
            "Unexpected Forge backport lock identity")
    lines = [line for line in manifest.decode("utf-8").splitlines() if line and not line.startswith("#")]
    rows = list(csv.reader(lines, delimiter="\t"))
    require(all(len(row) == 8 for row in rows), "Unexpected benchmark columns")
    canonical = [row for row in rows if row[6] == "true"]
    require(all(row[5] == "." for row in canonical), "Unexpected benchmark source root")
    previous = json.loads(strict_report)
    prior_lane = previous["routes"]["forge@1.20.1->neoforge@1.21.1"]
    prior_counts = {item["target"]: item["requiredPassed"] for item in prior_lane["gameTests"]}
    cases = lock["cases"]
    require(len(cases) == len(canonical) == 11, "Incorrect strict case count")
    require([case["id"] for case in cases] == [row[0] for row in canonical] == previous["targets"],
            "Incorrect strict case order")
    for case, row in zip(cases, canonical):
        ident = case["id"]
        deps = [] if row[7] == "-" else row[7].split(",")
        require(case["requiredGameTests"] == prior_counts[ident], f"Required GameTest parity differs: {ident}")
        require(case.get("requiredDependencies", []) == deps, f"Benchmark dependencies changed: {ident}")
        if ident == "create":
            require(row[2:4] == ["snapshot", "-"] and case["kind"] == "original-input"
                    and case["fingerprintAlgorithm"] == CREATE_ALGORITHM
                    and row[4] == case["inputSha256"] == CREATE_HASH, "Create original input was replaced")
        else:
            # The two frozen records already bind both complete URLs, including
            # historical owner changes. Do not infer aliases or follow moving refs.
            commit = case["commit"]
            require(re.fullmatch(r"https://github\.com/[\w.-]+/[\w.-]+\.git", case["url"])
                    and re.fullmatch("[0-9a-f]{40}", commit) and commit == row[4],
                    f"Git input does not match the frozen benchmark: {ident}")
            if ident == "worldedit":
                require(row[2] == "prepared-worldedit" and case["kind"] == "prepared-git"
                        and commit == WORLDEDIT_HEAD and case["tree"] == WORLDEDIT_TREE,
                        "WorldEdit input is not the accepted prepared tree")
            else:
                require(row[2] == case["kind"] == "git", f"Unexpected source kind: {ident}")
    require(sum(case["requiredGameTests"] for case in cases) == prior_lane["requiredGameTestsPassed"],
            "Total native GameTest coverage changed")
    return lock


def source_overrides(lock, create_manifest, worldedit_dir):
    create = verify_original_input(create_manifest)
    require(create["algorithm"] == CREATE_ALGORITHM and create["sha256"] == CREATE_HASH,
            "Create source differs from the canonical original snapshot")
    require(UPSTREAM_COMMIT == WORLDEDIT_HEAD and EXPECTED_TREE == WORLDEDIT_TREE,
            "WorldEdit preparation pin changed")
    verify_prepared(worldedit_dir)
    overrides = {}
    for case in lock["cases"]:
        ident = case["id"].upper()
        if case["kind"] == "git":
            overrides[f"MODPORTER_BENCHMARK_GIT_{ident}"] = case["url"]
            overrides[f"MODPORTER_BENCHMARK_REF_{ident}"] = case["commit"]
        else:
            path = create["root"] if ident == "CREATE" else worldedit_dir
            overrides[f"MODPORTER_BENCHMARK_SOURCE_{ident}"] = str(Path(path).resolve(strict=True))
    return overrides


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--create-original-manifest", type=Path)
    parser.add_argument("--worldedit-dir", type=Path)
    args = parser.parse_args()
    lock = load_lock()
    if args.create_original_manifest is None or args.worldedit_dir is None:
        parser.error("All eleven need both the original Create manifest and the exact prepared WorldEdit directory")
    overrides = source_overrides(lock, args.create_original_manifest, args.worldedit_dir)
    print(json.dumps({"route": ROUTE, "sourceOverrides": overrides}, indent=2))


if __name__ == "__main__":
    try:
        main()
    except (AssertionError, KeyError, OSError, ValueError, RuntimeError) as exc:
        print(str(exc), file=sys.stderr)
        raise SystemExit(2)
