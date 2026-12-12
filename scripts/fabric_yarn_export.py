#!/usr/bin/env python3
"""Export the exact replayed Yarn source, not a mod archive or hop-two receipt."""
from __future__ import annotations

import argparse
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import BadZipFile

import fabric_yarn_independent as verifier
from fabric.qualified_h1 import MAX_PROFILE, SOURCE, TARGET, checked_bytes
from fabric.route import (BUILD, PROPERTIES, RECEIPT, SETTINGS, WRAPPER, Refused, digest,
                          json_object, render_json, require, scan, tree_digest)
from fabric.yarn_h1 import identity, stage
from fabric.yarn_layout import JAR
from fabric_port import publish

KIND = "fabric-yarn-h1-source-export.v1"
CONTROL = {"profile", "projection", "toolchain", "intent", "sdk"}


def read_inputs(args, source):
    """Toolchain and plan hashes come from the externally pinned verification,
    never a project file, the name of a directory or a hash recomputed as trust.
    """
    raw = checked_bytes(args.receipt, args.trusted_receipt_sha256, source, MAX_PROFILE)
    receipt = json_object(raw, "Yarn independent verification")
    require(args.receipt.name == verifier.independent.RECORD and receipt.get("kind") == verifier.KIND and
            receipt.get("status") == verifier.independent.LABEL and
            all(receipt.get(k) == v for k, v in verifier.PROTECTED.items()),
            "expected independent Yarn verification, never a promoted result")
    stamp = receipt["inputs"]
    controls = stamp["control_sha256"]
    require(receipt.get("inputs_sha256") == digest(render_json(stamp)) and stamp.get("scheme") == verifier.KIND
            and stamp.get("scope") == verifier.PROTECTED and controls.keys() == CONTROL
            and controls["profile"] == args.trusted_profile_sha256
            and controls["intent"] == args.trusted_intent_sha256,
            "unbound independent verification controls")
    plan = checked_bytes(args.projection, controls["projection"], source, 900 * 1024)
    return receipt, plan


def reuse(args, receipt, directory):
    # Always specify the reuse pin. The export path cannot compile an archive
    # on a cache miss. The verifier rechecks code, JDK, tools, input roles,
    # original source, controls, log inventory and exact archive bytes.
    controls = receipt["inputs"]["control_sha256"]
    verified = verifier.run(argparse.Namespace(
        src=args.src, out=directory, lock=args.lock,
        profile=args.profile, trusted_profile_sha256=args.trusted_profile_sha256,
        intent=args.intent, trusted_intent_sha256=args.trusted_intent_sha256,
        projection=args.projection, trusted_projection_sha256=controls["projection"],
        toolchain=args.toolchain, trusted_toolchain_sha256=controls["toolchain"],
        reuse_receipt_sha256=args.trusted_receipt_sha256,
    ))
    require(verified == {
        "mode": "REUSED_EXACT_EVIDENCE", "receipt_sha256": args.trusted_receipt_sha256,
        "archive": receipt["archive"], "inputs_sha256": receipt["inputs_sha256"], **verifier.PROTECTED,
    }, "expected immutable independent verification")


def check_tree(original, staged, plan):
    required = {BUILD, PROPERTIES, SETTINGS, WRAPPER, JAR, "gradlew", "gradlew.bat"}
    require(RECEIPT not in staged and required <= original.keys() <= staged.keys(), "incomplete source output")
    require(tree_digest(original) == plan["source_tree_sha256"] and
            tree_digest(staged) == plan["intermediate_tree_sha256"], "source output digest mismatch")
    require(all(original[k] == staged[k] for k in required - {BUILD, PROPERTIES, WRAPPER})
            and digest(staged[JAR].contents) == plan["gradle_projection"]["wrapper_jar_sha256"],
            "changed launcher, wrapper JAR or settings")
    changed = []
    for name, entry in sorted(staged.items()):
        require(name == JAR or not name.lower().endswith((".jar", ".class", ".war", ".zip", ".jmod")),
                "only the authored pinned Gradle wrapper JAR may accompany the source")
        previous = original.get(name)
        if previous != entry:
            require((previous is not None and previous.mode == entry.mode) or
                    (previous is None and entry.mode == 0o644), "unexpected permission change")
            changed.append({"path": name, "before": digest(previous.contents) if previous else None,
                            "after": digest(entry.contents)})
    require(changed == plan["changes"], "unreviewed source or resource change")


def export(args):
    source, dest, directory = args.src.absolute(), args.out.absolute(), args.receipt.absolute().parent
    require(source.resolve(strict=True) == source and dest.parent.resolve(strict=True) == dest.parent
            and directory.resolve(strict=True) == directory and not dest.exists() and not dest.is_symlink()
            and not dest.is_relative_to(source) and not dest.is_relative_to(directory),
            "fresh canonical output outside source and evidence required")
    receipt, plan = read_inputs(args, source)
    reuse(args, receipt, directory)
    stamp = receipt["inputs"]
    original = scan(source)
    require(RECEIPT not in original and tree_digest(original) == stamp["source_tree_sha256"]
            and identity() == stamp["projection_code_sha256"], "source or producer changed after verification")
    with TemporaryDirectory(prefix="modporter-yarn-export-") as tmp:
        work = Path(tmp).resolve()
        require(not any(work.is_relative_to(p) for p in (source, dest, directory)), "overlapping workspace")
        staged, replay = stage(source, args.lock, args.profile, args.trusted_profile_sha256, work,
                               args.intent, args.trusted_intent_sha256)
        require(render_json(replay) == plan and stamp["projected_tree_sha256"] == replay["intermediate_tree_sha256"],
                "replayed Yarn plan differs from independent verification")
        check_tree(original, staged, replay)
    # Detect changes during replay. No author tasks or game entrypoints are executed.
    require(read_inputs(args, source) == (receipt, plan), "verification changed during replay")
    reuse(args, receipt, directory)
    require(scan(source) == original and identity() == stamp["projection_code_sha256"],
            "stale producer or original after replay")
    result = {
        "kind": KIND, "from": "fabric@" + SOURCE, "to": "fabric@" + TARGET,
        "status": "SOURCE_ONLY", "artifact_build": "NOT_RUN", **verifier.PROTECTED,
        "source_tree_sha256": stamp["source_tree_sha256"], "output_tree_sha256": stamp["projected_tree_sha256"],
        "projected_files": len(staged), "changes": len(replay["changes"]),
        "rules_sha256": stamp["projection_code_sha256"], "control_sha256": stamp["control_sha256"],
        "verification_receipt_sha256": args.trusted_receipt_sha256, "inputs_sha256": receipt["inputs_sha256"],
        "exporter_sha256": digest(Path(__file__).read_bytes()),
    }
    output = render_json(result)
    publish(dest, (source, directory), {".": staged})
    return output


def main(argv=None):
    cli = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    cli.add_argument("action", choices=("port",))
    cli.add_argument("--to", choices=(TARGET,), required=True)
    for key in ("src", "out", "lock", "profile", "intent", "projection", "toolchain", "receipt"):
        cli.add_argument("--" + key, type=Path, required=True)
    for key in ("profile", "intent", "receipt"):
        cli.add_argument("--trusted-" + key + "-sha256", required=True)
    try:
        sys.stdout.buffer.write(export(cli.parse_args(argv)))
        return 0
    except (Refused, OSError, ValueError, TypeError, KeyError, AttributeError, IndexError,
            subprocess.TimeoutExpired, BadZipFile, RecursionError) as exc:
        print("Fabric Yarn source output refused:", exc, file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
