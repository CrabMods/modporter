#!/usr/bin/env python3
"""Isolated Fabric source pipeline: route catalog, inspection, dry-run plan and source port.

A source chain is not a JAR build or Linux runtime acceptance.
"""

import argparse
from pathlib import Path
import shutil
import sys
import tempfile

from fabric.artifact import admit_first_build, expected_source_fields
from fabric.catalog import route_catalog
from fabric.effective import read_review
from fabric.route import (
    Entry, HOPS, RECEIPT, Refused, blockers, inspect, prepare, render_json, require, scan, tree_digest,
)


def write_tree(root, tree):
    root.mkdir()
    for filename, entry in sorted(tree.items()):
        path = root / filename
        path.parent.mkdir(parents=True, exist_ok=True)
        with path.open("xb") as f:
            f.write(entry.contents)
        path.chmod(entry.mode)


def publish(destination: Path, sources: tuple[Path, ...], trees):
    """Do not publish a target directory until all requested source edits pass."""
    destination = destination.parent.resolve(strict=True) / destination.name
    require(not destination.exists() and not destination.is_symlink(),
            f"output already exists: {destination}")
    require(all(destination != source and source not in destination.parents for source in sources),
            "output must be outside the input tree")
    temp = Path(tempfile.mkdtemp(prefix=".fabric-port-", dir=destination.parent))
    pending = temp / "complete"
    try:
        if len(trees) == 1 and next(iter(trees)) == ".":
            write_tree(pending, trees["."])
        else:
            pending.mkdir()
            for name, tree in trees.items():
                write_tree(pending / name, tree)
        require(not destination.exists() and not destination.is_symlink(), "output path appeared during operation")
        pending.rename(destination)
    finally:
        shutil.rmtree(temp)


def replay_first_source(tree, original_arg, lock):
    require(original_arg is not None and not original_arg.is_symlink(),
            "provide the original 1.20.1 source with --original to replay the first hop")
    original = original_arg.resolve(strict=True)
    replay, _ = prepare(scan(original), "1.21.1", lock)
    require(replay == tree, "supplied first-hop tree does not match replay from original source")
    return original


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__)
    modes = p.add_subparsers(dest="command", required=True)
    modes.add_parser("routes", help="list isolated Fabric source profiles (no runtime gate)")
    binding = modes.add_parser("handoff-binding", help="print replay-checked H1 source bindings, not build evidence")
    binding.add_argument("--src", required=True, type=Path, help="exact emitted first-hop source tree")
    binding.add_argument("--original", required=True, type=Path, help="original first-hop source tree")
    binding.add_argument("--lock", required=True, type=Path, help="same reviewed exact Fabric SDK lock")
    for name in ("inspect", "plan", "port", "chain"):
        mode = modes.add_parser(name)
        mode.add_argument("--src", required=True, type=Path)
        if name == "inspect":
            mode.add_argument("--effective-binding", type=Path)
            mode.add_argument("--effective-graph-log", type=Path)
            mode.add_argument("--effective-exit-status", type=Path)
            mode.add_argument("--trusted-effective-binding-sha256")
        if name in ("port", "chain"):
            mode.add_argument("--out", required=True, type=Path)
        if name in ("plan", "port", "chain"):
            mode.add_argument("--lock", required=True, type=Path, help="reviewed exact Fabric SDK version/digest lock")
        if name in ("plan", "port"):
            mode.add_argument("--to", choices=tuple(HOPS.values()), required=True)
            mode.add_argument("--original", type=Path,
                              help="hop two requires original source to replay and verify the supplied intermediate")
            mode.add_argument("--require-h1-build", action="store_true",
                              help="opt in to checking independent H1 build evidence before H2 source migration")
            mode.add_argument("--first-jar", type=Path, help="primary JAR from the completed H1 build")
            mode.add_argument("--first-build-receipt", type=Path,
                              help="completed H1 build receipt from an independently trusted builder")
            mode.add_argument("--trusted-first-build-receipt-sha256",
                              help="receipt SHA-256 from that trusted builder")
    a = p.parse_args(argv)
    try:
        if a.command == "routes":
            sys.stdout.buffer.write(render_json(route_catalog()))
            return 0
        require(not a.src.is_symlink(), "source must not be a symlink")
        source = a.src.resolve(strict=True)
        tree = scan(source)
        if a.command == "inspect":
            facts = inspect(tree)
            doc = {**facts, "tree_sha256": tree_digest(tree), "next_route_coordinate": HOPS.get(facts["minecraft"]),
                   "static_scan": "INSPECT_ONLY", "known_blockers": blockers(tree, facts), "strict": "NOT_VERIFIED"}
            evidence = (a.effective_binding, a.effective_graph_log, a.effective_exit_status,
                        a.trusted_effective_binding_sha256)
            if any(item is not None for item in evidence):
                require(all(item is not None for item in evidence),
                        "supply effective binding, raw graph log, process status and independent binding SHA-256 together")
                doc["historical_effective_review"] = read_review(tree, facts, *evidence)
        elif a.command == "handoff-binding":
            lock = a.lock.read_bytes()
            replay_first_source(tree, a.original, lock)
            doc = {"expected_first_build_source_binding": expected_source_fields(tree, lock),
                   "kind": "fabric-h1-source-binding", "build": "NOT_RUN", "strict": "NOT_VERIFIED"}
        elif a.command in ("plan", "port"):
            lock = a.lock.read_bytes()
            output, doc = prepare(tree, a.to, lock)
            input_roots = (source,)
            evidence = (a.first_jar, a.first_build_receipt, a.trusted_first_build_receipt_sha256)
            supplied = any(value is not None for value in evidence)
            require(not (a.require_h1_build or supplied) or a.to == "26.1.2",
                    "first-hop build evidence is only supported on the second hop")
            require(not supplied or a.require_h1_build, "first-hop evidence requires explicit --require-h1-build")
            if a.to == "26.1.2":
                original = replay_first_source(tree, a.original, lock)
                input_roots += (original,)
                if a.require_h1_build:
                    require(all(value is not None for value in evidence),
                            "supply the first-hop JAR, build receipt and independently trusted receipt SHA-256 together")
                    doc = {**doc, "first_hop_build_handoff": admit_first_build(tree, lock, *evidence)}
                    output[RECEIPT] = Entry(render_json(doc), output[RECEIPT].mode)
            elif a.original is not None:
                raise Refused("--original is only for the second hop")
            if a.command == "plan":
                doc = {**doc, "planned_only": True, "output_written": False}
            else:
                publish(a.out, input_roots, {".": output})
        else:
            lock = a.lock.read_bytes()
            stage1, receipt1 = prepare(tree, "1.21.1", lock)
            stage2, receipt2 = prepare(stage1, "26.1.2", lock)
            publish(a.out, (source,), {"fabric-1.21.1": stage1, "fabric-26.1.2": stage2})
            doc = {"stages": [receipt1, receipt2], "kind": "fabric-source-chain",
                   "artifact_build": "NOT_RUN", "strict": "NOT_VERIFIED"}
        sys.stdout.buffer.write(render_json(doc))
        return 0
    except (Refused, OSError) as err:
        print(f"Fabric source migration refused: {err}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
