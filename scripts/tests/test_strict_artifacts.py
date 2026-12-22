import hashlib
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from release_scope import FORGE1122, MODERN, verify_receipt
from standalone_release_inputs import ARCHIVES, BIGTREES_ARCHIVE
from strict_artifacts import item_counts, runtime_key, sha256, verify_reuse


class ArtifactReuseTest(unittest.TestCase):
    def test_payload_reuse_and_invalidation(self):
        with TemporaryDirectory() as folder:
            root = Path(folder)
            def write(name, data, year):
                path = root / name
                with zipfile.ZipFile(path, "w") as z:
                    z.writestr(zipfile.ZipInfo("p/Mod.class", (year, 1, 1, 0, 0, 0)), data)
                    z.writestr("META-INF/MANIFEST.MF", "Version: test")
                return path
            original = write("first.jar", b"classes", 2020)
            packed = write("second.jar", b"classes", 2025)
            change = write("change.jar", b"new", 2020)
            lib = write("library.jar", b"dependency", 2020)
            self.assertNotEqual(sha256(original), sha256(packed))
            def key(path, deps=(lib,), game="server", mod="one"):
                return runtime_key("route", mod, path, deps, environment={"loader": "pinned"},
                                   scenario={"role": game})
            a = key(original)
            self.assertEqual(a, key(packed))
            for different in (key(change), key(packed, ()), key(packed, game="client"), key(packed, mod="two")):
                self.assertNotEqual(a, different)
                self.assertIsNone(verify_reuse(a, different, original, sha256(original), self.fail))
            receipt = root / "proof.json"
            receipt.write_text("{}", encoding="utf-8")
            pin = sha256(receipt)
            self.assertEqual("verified", verify_reuse(a, key(packed), receipt, pin, lambda: "verified"))
            with self.assertRaises(ValueError):
                verify_reuse(a, a, receipt, pin, lambda: False)
            receipt.write_text("changed", encoding="utf-8")
            self.assertIsNone(verify_reuse(a, a, receipt, pin, self.fail))
            write("library.jar", b"new dependency", 2020)
            self.assertNotEqual(a, key(original))

    def test_count_observed_actions_and_preserve_self_clearing_items(self):
        content = {"inventory": {"ITEM": ["held", "ephemeral"]},
                   "observations": {"ITEM/ephemeral": {"selfCleared": True}}}
        actions = ["ATTACK_AIR", "ATTACK_BLOCK", "ATTACK_ENTITY", "USE_AIR", "USE_ENTITY", "USE_BLOCK"]
        trace = [["BLOCK/placed", "USE_BLOCK"]] + [["ITEM/held", a] for a in actions]
        pair = {"integrated": {"checks": {"worldContent": content}, "nativeInputs": trace}}
        self.assertEqual({"items": 2, "inputs": 6, "selfClearingItems": ["ephemeral"]}, item_counts(pair))
        trace.pop()
        with self.assertRaises(ValueError):
            item_counts(pair)

    def test_paired_world_gate_rejects_changed_outputs_and_incomplete_runs(self):
        import json
        import release_scope as rs
        path = Path(__file__).resolve().parents[2] / "docs/strict-0.5.8-forge1182.json"
        proof = json.loads(path.read_bytes())
        def verify(value):
            rs.verify_paired_suite(value, proof["producerSha256"], "v0.5.8")
        verify(proof)
        rows = proof["cases"]
        for mutation in (dict(testedPayload="0" * 64), dict(testedUserdevPayload="0" * 64),
                         dict(reopenedBlocks=-1), dict(inputs=-1), dict(clientJoined=False),
                         dict(isolated=False), dict(screenshotSha256=""), dict(serverReopened=False)):
            with self.subTest(mutation=mutation), self.assertRaises(ValueError):
                verify(dict(proof, cases=[dict(rows[0], **mutation), *rows[1:]]))
        for invalid in (dict(proof, producerSha256="0" * 64), dict(proof, cases=rows[:-1]),
                        dict(proof, totals=dict(proof["totals"], reused=99))):
            with self.assertRaises(ValueError):
                verify(invalid)

    def test_forge1201_publication_binds_producer_and_world_evidence(self):
        import copy
        import json
        import release_scope as rs
        path = Path(__file__).resolve().parents[2] / "docs/verification-0.5.10-forge1201.json"
        report = json.loads(path.read_bytes())
        digest = report["producerSha256"]
        rs.verify_forge1201_publication(report, digest, "v0.5.10")
        with self.assertRaises(ValueError):
            rs.verify_forge1201_publication(report, "0" * 64, "v0.5.10")
        for key, value in (("loadedOnClient", False), ("clientJoined", False), ("passed", False),
                           ("reopenedBlocks", -1), ("testedPayload", "0" * 64),
                           ("blockingErrors", ["failed to load"]), ("logSha256", [])):
            altered = copy.deepcopy(report)
            altered["cases"][0][key] = value
            with self.subTest(key=key), self.assertRaises(ValueError):
                rs.verify_forge1201_publication(altered, digest, "v0.5.10")

    def test_standalone_coverage_matches_release_scope(self):
        digest = hashlib.sha256(b"jar").hexdigest()
        plan = {"smoke": [list(FORGE1122)]}
        row = {"from": FORGE1122[0], "to": FORGE1122[1], "producer": digest,
               "sourceSDK": digest, "targetSDK": digest, "sdkLock": digest, "reportSha256": digest,
               "fixtureSha256": ARCHIVES[BIGTREES_ARCHIVE][1], "built": [{"name": "a.jar", "sha256": digest}]}
        proof = {"schema": "modporter-standalone-release-v1", "verified": True, "scope": plan,
                 "candidateSha256": digest, "routes": [row]}
        verify_receipt(proof, plan, digest)
        for rows in ([], [row, row], [dict(row, producer="0" * 64)],
                     [dict(row, **{"from": MODERN[0], "to": MODERN[1]})]):
            with self.assertRaises(ValueError):
                verify_receipt(dict(proof, routes=rows), plan, digest)

    def test_shared_changes_are_fail_closed_and_route_changes_are_selective(self):
        import json
        from unittest.mock import patch
        import release_scope as rs
        base, head = "a" * 40, "b" * 40
        names = ["old", "second"]
        edges = [dict(id=name, rulePacks=[name], status="EXPERIMENTAL",
                      **{"from": "a", "to": name}) for name in names]
        changes = []
        def git(*args):
            if args[0] == "diff":
                return "\n".join(changes)
            if args[0] == "rev-parse":
                return "c" * 40
            rev, filename = args[1].split(":", 1)
            if filename == rs.ROUTES:
                return json.dumps(edges)
            if filename == rs.PACKS:
                return json.dumps([{"id": name} for name in names])
            if filename == rs.PROFILES:
                return json.dumps([{"platform": p} for p in ["a", *names]])
            raise AssertionError(filename)
        with patch.object(rs, "git", side_effect=git):
            self.assertEqual(rs.select(base, head), [])
            changes.append("backends/second/src/main/java/Example.java")
            self.assertEqual(rs.select(base, head), [["a", "second"]])
            changes.append("src/main/engine.kt")
            self.assertEqual(rs.select(base, head), [["a", "old"], ["a", "second"]])
            review = {"src/main/engine.kt": {"blob": "c" * 40, "reason": "Second only", "routes": ["second"]}}
            self.assertEqual(rs.select(base, head, review), [["a", "second"]])
            review["src/main/engine.kt"]["blob"] = "d" * 40
            with self.assertRaises(ValueError):
                rs.select(base, head, review)
