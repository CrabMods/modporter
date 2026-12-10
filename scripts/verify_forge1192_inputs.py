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
CREATE_HASH = "d6a7482014bf52793ea6d949019142a0c8337e5496f6f282411fb752a85324e9"
CREATE_ALGORITHM = "sha256-relative-nul-size-nul-file-sha256-lf-v1"
WORLDEDIT_HEAD = "b04ab0e267285e51bcc064a25cf429f10f9b4aba"
WORLDEDIT_TREE = "781261ac5a63f3f15d79d83bb487bb3e2972d46d"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def load_lock(benchmarks=BENCHMARKS, canonical_root=ROOT):
    manifest = benchmarks / "real-mods.tsv"
    lock = json.loads((benchmarks / "forge1192-strict-inputs.json").read_text(encoding="utf-8"))
    require(lock["schema"] == "modporter.forge1192.strict-inputs.v1" and lock["route"] == ROUTE
            and lock["canonicalBase"] == CANONICAL_BASE, "Unexpected Forge backport lock identity")
    require(lock["manifestSha256"] == hashlib.sha256(manifest.read_bytes()).hexdigest(),
            "Canonical strict manifest changed")
    lines = [line for line in manifest.read_text(encoding="utf-8").splitlines() if line and not line.startswith("#")]
    # The committed manifest uses the literal backslash-t representation.
    rows = list(csv.reader((line.replace(r"\t", "\t") for line in lines), delimiter="\t"))
    canonical = [row for row in rows if row[6] == "true"]
    previous = json.loads((canonical_root / "docs/strict-0.5.1.json").read_text(encoding="utf-8"))
    prior_lane = previous["routes"]["forge@1.20.1->neoforge@1.21.1"]
    prior_counts = {item["target"]: item["requiredPassed"] for item in prior_lane["gameTests"]}
    cases = lock["cases"]
    require(len(cases) == len(canonical) == 11, "Incorrect strict case count")
    require([case["id"] for case in cases] == [row[0] for row in canonical] == previous["targets"],
            "Incorrect strict case order")
    readme = (canonical_root / "README.md").read_text(encoding="utf-8")
    for case, row in zip(cases, canonical):
        ident = case["id"]
        deps = [] if row[7] == "-" else row[7].split(",")
        require(case["requiredGameTests"] == prior_counts[ident], f"Required GameTest parity differs: {ident}")
        require(case.get("requiredDependencies", []) == deps, f"Benchmark dependencies changed: {ident}")
        if ident == "create":
            require(case["kind"] == "original-input" and case["fingerprintAlgorithm"] == CREATE_ALGORITHM
                    and case["inputSha256"] == CREATE_HASH, "Create original input was replaced")
        else:
            upstream = re.fullmatch(r"https://github\.com/([\w.-]+/[\w.-]+)\.git", case["url"])
            commit = case["commit"]
            require(upstream and re.fullmatch("[0-9a-f]{40}", commit)
                    and f"`{upstream.group(1)}@{commit[:8]}`" in readme,
                    f"Git input does not match the recorded benchmark: {ident}")
            if ident == "worldedit":
                require(case["kind"] == "prepared-git" and commit == WORLDEDIT_HEAD
                        and case["tree"] == WORLDEDIT_TREE, "WorldEdit input is not the accepted prepared tree")
            else:
                require(case["kind"] == "git", f"Unexpected source kind: {ident}")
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
