"""Atomic Yarn source export. These are synthetic boundaries, not runtime evidence."""
import argparse
import json
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import fabric_yarn_export as exporter
from fabric.route import (BUILD, PROPERTIES, RECEIPT, SETTINGS, WRAPPER, Entry, Refused,
                          digest, render_json, scan, tree_digest)
from fabric.yarn_layout import JAR
from fabric_port import write_tree


def entry(value, mode=0o644):
    return Entry(value.encode(), mode)


def expected(tree, after):
    changes = [{"path": name, "before": digest(tree[name].contents) if name in tree else None,
                "after": digest(item.contents)}
               for name, item in sorted(after.items()) if item != tree.get(name)]
    return {"source_tree_sha256": tree_digest(tree), "intermediate_tree_sha256": tree_digest(after),
            "gradle_projection": {"wrapper_jar_sha256": digest(after[JAR].contents)}, "changes": changes}


class YarnSourceOutput(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        folder = Path(temp.name).resolve()
        self.tree = {BUILD: entry("old"), SETTINGS: entry("root"), PROPERTIES: entry("old version"),
                     WRAPPER: entry("old distribution"), JAR: entry("wrapper"), "gradlew": entry("script", 0o755),
                     "gradlew.bat": entry("bat"), "src/project/Helper.java": entry("original")}
        self.after = self.tree | {BUILD: entry("new"), WRAPPER: entry("new distribution"),
                                 PROPERTIES: entry("new version"), "src/project/Next.java": entry("new class")}
        self.plan = expected(self.tree, self.after)
        self.args = argparse.Namespace(
            src=folder / "source", out=folder / "out", receipt=folder / "checks" / "independent-build.json",
            lock=folder / "sdk", projection=folder / "plan", profile=folder / "profile", toolchain=folder / "tools",
            intent=folder / "intent", trusted_profile_sha256=digest(b"profile"), trusted_intent_sha256=digest(b"intent"))
        write_tree(self.args.src, self.tree)
        self.args.receipt.parent.mkdir()
        self.args.projection.write_bytes(render_json(self.plan))
        controls = {"projection": digest(render_json(self.plan)), "profile": self.args.trusted_profile_sha256,
                    "intent": self.args.trusted_intent_sha256, "toolchain": digest(b"tools"), "sdk": digest(b"sdk")}
        stamp = {"scheme": exporter.verifier.KIND, "scope": exporter.verifier.PROTECTED,
                 "control_sha256": controls, "projection_code_sha256": exporter.identity(),
                 "source_tree_sha256": self.plan["source_tree_sha256"],
                 "projected_tree_sha256": self.plan["intermediate_tree_sha256"]}
        self.receipt = {"inputs": stamp, "inputs_sha256": digest(render_json(stamp)), "kind": exporter.verifier.KIND,
                        "status": exporter.verifier.independent.LABEL, **exporter.verifier.PROTECTED,
                        "archive": {"name": "not-a-loom-primary.jar"}}
        self.pin(self.receipt)

    def pin(self, value):
        raw = render_json(value)
        self.args.receipt.write_bytes(raw)
        self.args.trusted_receipt_sha256 = digest(raw)

    def test_tree_deliverables_exclude_archives_and_changed_launchers(self):
        exporter.check_tree(self.tree, self.after, self.plan)
        for extra in ("mod.jar", "data/MOD.JAR", "build/App.class", "payload.zip", RECEIPT,
                      "gradlew", "gradlew.bat", JAR, SETTINGS):
            altered = self.after | {extra: entry("unexpected")}
            with self.subTest(extra=extra), self.assertRaises(Refused):
                exporter.check_tree(self.tree, altered, expected(self.tree, altered))
        changed = self.after | {BUILD: entry("new", 0o755)}
        with self.assertRaises(Refused):
            exporter.check_tree(self.tree, changed, expected(self.tree, changed))
        dropped = dict(self.after)
        del dropped["src/project/Helper.java"]
        with self.assertRaises(Refused):
            exporter.check_tree(self.tree, dropped, expected(self.tree, dropped))
        with self.assertRaises(Refused):
            exporter.check_tree(self.tree, self.after, self.plan | {"changes": []})

    def test_pinned_plan_and_project_intent_cannot_drift(self):
        exporter.read_inputs(self.args, self.args.src)
        for field in ("trusted_receipt_sha256", "trusted_profile_sha256", "trusted_intent_sha256"):
            with self.subTest(field=field), patch.object(self.args, field, "0" * 64), self.assertRaises(Refused):
                exporter.read_inputs(self.args, self.args.src)
        for key in ("handoff", "linux_headless", "loom_primary", "resource_reload"):
            self.pin(self.receipt | {key: "PASSED"})
            with self.subTest(key=key), self.assertRaises(Refused):
                exporter.read_inputs(self.args, self.args.src)
        self.pin(self.receipt)
        self.args.projection.write_bytes(render_json(self.plan) + b" ")
        with self.assertRaises(Refused):
            exporter.read_inputs(self.args, self.args.src)

    def test_export_accepts_only_exact_evidence_reuse(self):
        expected_result = {"mode": "REUSED_EXACT_EVIDENCE", "archive": self.receipt["archive"],
                           "inputs_sha256": self.receipt["inputs_sha256"],
                           "receipt_sha256": self.args.trusted_receipt_sha256, **exporter.verifier.PROTECTED}
        with patch.object(exporter.verifier, "run", return_value=expected_result) as checked:
            exporter.reuse(self.args, self.receipt, self.args.receipt.parent)
            args, = checked.call_args.args
            self.assertEqual(args.reuse_receipt_sha256, self.args.trusted_receipt_sha256)
            self.assertEqual(args.out, self.args.receipt.parent)
            self.assertEqual(args.trusted_toolchain_sha256, digest(b"tools"))
            for wrong in ({"mode": "BUILT_INDEPENDENT"}, {"archive": {}}, {"handoff": "ADMITTED"}):
                checked.return_value = expected_result | wrong
                with self.subTest(wrong=wrong), self.assertRaises(Refused):
                    exporter.reuse(self.args, self.receipt, self.args.receipt.parent)

    def test_replay_mismatch_and_late_input_change_never_publish(self):
        with patch.object(exporter, "reuse") as reuse, patch.object(exporter, "stage") as stage:
            for altered in ((self.after, self.plan | {"extra": 1}), (self.tree, self.plan)):
                stage.return_value = altered
                with self.assertRaises(Refused):
                    exporter.export(self.args)
                self.assertFalse(self.args.out.exists())
            stage.return_value = self.after, self.plan
            reuse.side_effect = [None, Refused("evidence changed during replay")]
            with self.assertRaises(Refused):
                exporter.export(self.args)
            self.assertFalse(self.args.out.exists())
            self.assertFalse(list(self.args.out.parent.glob(".fabric-port-*")))

    def test_success_exports_only_checked_source_in_fresh_directory(self):
        with patch.object(exporter, "reuse") as reuse, patch.object(
                exporter, "stage", return_value=(self.after, self.plan)) as stage:
            result = json.loads(exporter.export(self.args))
            self.assertEqual(result["kind"], exporter.KIND)
            self.assertEqual(result["status"], "SOURCE_ONLY")
            self.assertEqual(result["output_tree_sha256"], tree_digest(self.after))
            self.assertEqual(result["verification_receipt_sha256"], self.args.trusted_receipt_sha256)
            self.assertTrue(all(result[k] == v for k, v in exporter.verifier.PROTECTED.items()))
            self.assertEqual(scan(self.args.out), self.after)
            self.assertEqual(scan(self.args.src), self.tree)
            for dest in (self.args.out, self.args.src / "output", self.args.receipt.parent / "output"):
                with self.subTest(dest=dest), patch.object(self.args, "out", dest), self.assertRaises(Refused):
                    exporter.export(self.args)
            self.assertEqual(reuse.call_count, 2)
            self.assertEqual(stage.call_count, 1)
            self.assertEqual(scan(self.args.out), self.after)


if __name__ == "__main__":
    unittest.main()
