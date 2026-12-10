#!/usr/bin/env python3
"""Isolated Fabric source pipeline: route catalog, inspection, dry-run plan and source port.

A source chain is not a JAR build or Linux runtime acceptance.
"""

import argparse
from pathlib import Path
import shutil
import sys
import tempfile

from fabric.catalog import route_catalog
from fabric.route import (
    HOPS, Refused, blockers, inspect, prepare, render_json, require, scan, tree_digest,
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


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__)
    modes = p.add_subparsers(dest="command", required=True)
    modes.add_parser("routes", help="list isolated Fabric source profiles (no runtime gate)")
    for name in ("inspect", "plan", "port", "chain"):
        mode = modes.add_parser(name)
        mode.add_argument("--src", required=True, type=Path)
        if name in ("port", "chain"):
            mode.add_argument("--out", required=True, type=Path)
        if name in ("plan", "port", "chain"):
            mode.add_argument("--lock", required=True, type=Path, help="reviewed exact Fabric SDK version/digest lock")
        if name in ("plan", "port"):
            mode.add_argument("--to", choices=tuple(HOPS.values()), required=True)
            mode.add_argument("--original", type=Path,
                              help="hop two requires original source to replay and verify the supplied intermediate")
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
        elif a.command in ("plan", "port"):
            lock = a.lock.read_bytes()
            output, doc = prepare(tree, a.to, lock)
            input_roots = (source,)
            if a.to == "26.1.2":
                require(a.original is not None and not a.original.is_symlink(),
                        "provide the original 1.20.1 source with --original to replay the first hop")
                original = a.original.resolve(strict=True)
                replay, _ = prepare(scan(original), "1.21.1", lock)
                require(replay == tree, "supplied first-hop tree does not match replay from original source")
                input_roots += (original,)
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
