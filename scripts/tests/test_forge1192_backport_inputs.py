import sys
from copy import deepcopy
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import verify_forge1192_backport_inputs as inputs


class Forge1192InputsTest(unittest.TestCase):
    def test_real_lock_matches_exact_canonical_baseline(self):
        cases = inputs.load_lock()["cases"]
        self.assertEqual(len(cases), 11)
        self.assertEqual(sum(case["requiredGameTests"] for case in cases), 274)
        self.assertEqual(cases[3]["requiredDependencies"], ["hotbath"])
        self.assertEqual(cases[9]["inputSha256"], inputs.CREATE_HASH)

    def test_locked_revisions_are_not_the_moving_git_refs(self):
        by_id = {case["id"]: case for case in inputs.load_lock()["cases"]}
        self.assertEqual(by_id["instantworldmirror"]["commit"], "eeeafdb6d998260c04324018024b52d6cc53a07d")
        self.assertEqual(by_id["beyondtheveil"]["commit"], "f86887c1001e8aacb9366756f3be0366c6c39fe0")
        self.assertEqual(by_id["worldedit"]["tree"], inputs.WORLDEDIT_TREE)

    def test_missing_original_cannot_be_substituted_even_after_baseline_parsing(self):
        with patch.object(inputs, "verify_original_input", return_value={"algorithm": inputs.CREATE_ALGORITHM, "sha256": "0" * 64}):
            with self.assertRaisesRegex(ValueError, "Create source differs"):
                inputs.source_overrides(inputs.load_lock(), Path("create.json"), Path("worldedit"))

    def test_verified_sources_produce_separate_exact_git_and_local_kinds(self):
        with TemporaryDirectory() as temp:
            root = Path(temp).resolve(strict=True)
            create = (root / "create")
            create.mkdir()
            worldedit = (root / "worldedit")
            worldedit.mkdir()
            with patch.object(inputs, "verify_original_input", return_value={
                    "algorithm": inputs.CREATE_ALGORITHM, "sha256": inputs.CREATE_HASH, "root": str(create)
            }), patch.object(inputs, "verify_prepared") as verify:
                plan = inputs.source_overrides(inputs.load_lock(), root / "create.json", worldedit)
            verify.assert_called_once_with(worldedit)
            self.assertEqual(len(plan), 20)  # 9 exact Git pairs and 2 verified local roots.
            self.assertNotIn("MODPORTER_BENCHMARK_REF_CREATE", plan)
            self.assertNotIn("MODPORTER_BENCHMARK_REF_WORLDEDIT", plan)
            self.assertEqual(plan["MODPORTER_BENCHMARK_SOURCE_CREATE"], str(create))
            self.assertEqual(plan["MODPORTER_BENCHMARK_SOURCE_WORLDEDIT"], str(worldedit))

    def test_frozen_ledger_does_not_require_a_release_readme(self):
        manifest, route_lock, report = self.records()
        lock = inputs._validate_inputs(manifest, route_lock, report)
        self.assertEqual(lock, inputs.load_lock())
        rows = [line.split("\t") for line in manifest.decode().splitlines() if line and not line.startswith("#")]
        required = [row for row in rows if row[6] == "true"]
        self.assertEqual(len(required), 11)
        for case, row in zip(lock["cases"], required):
            self.assertEqual(case["id"], row[0])
            self.assertEqual(case.get("commit", case.get("inputSha256")), row[4])

    @staticmethod
    def records():
        return ((inputs.BENCHMARKS / "real-mods.tsv").read_bytes(),
                (inputs.BENCHMARKS / "forge1192-backport-strict-inputs.json").read_bytes(),
                (inputs.ROOT / "docs/strict-0.5.1.json").read_bytes())

    def test_same_prefix_different_commit_and_relocated_source_are_rejected(self):
        manifest, lock, report = self.records()
        cases = [case for case in json.loads(lock)["cases"] if "commit" in case]
        self.assertEqual(len(cases), 10)
        sources = {line.split(b"\t")[0]: line.split(b"\t")[3] for line in manifest.splitlines()
                   if line and not line.startswith(b"#")}
        for case in cases:
            revision = case["commit"].encode("ascii")
            changed = revision[:8] + b"0" * 32
            self.assertNotEqual(revision, changed)
            changed_lock = lock.replace(revision, changed)
            changed_manifest = manifest.replace(revision, changed)
            self.assertNotEqual(lock, changed_lock)
            self.assertNotEqual(manifest, changed_manifest)
            with self.subTest(source=case["id"]):
                with self.assertRaisesRegex(ValueError, "Frozen strict manifest"):
                    inputs._validate_inputs(changed_manifest, lock, report)
                with self.assertRaisesRegex(ValueError, "Backport input lock"):
                    inputs._validate_inputs(manifest, changed_lock, report)
                with self.assertRaises(ValueError):
                    inputs._validate_inputs(changed_manifest, changed_lock, report)
                source = sources[case["id"].encode("ascii")]
                url = case["url"].encode("ascii")
                relocated = b"https://github.com/other/" + url.rsplit(b"/", 1)[-1]
                with self.assertRaisesRegex(ValueError, "Backport input lock"):
                    inputs._validate_inputs(manifest, lock.replace(url, relocated), report)
                with self.assertRaisesRegex(ValueError, "Frozen strict manifest"):
                    inputs._validate_inputs(manifest.replace(source, relocated), lock, report)

    def test_records_cannot_redefine_their_own_trust_anchors(self):
        manifest, lock, report = self.records()
        # In-memory inputs only. The original snapshot and WorldEdit tree
        # must stay locked, even when declared counts still add up.
        invalid = (
            (manifest, lock.replace(inputs.CREATE_HASH.encode(), b"0" * 64), report),
            (manifest, lock.replace(inputs.WORLDEDIT_TREE.encode(), b"0" * 40), report),
            (manifest, lock.replace(inputs.ORIGINAL_MANIFEST.encode(), inputs.FROZEN_MANIFEST.encode()), report),
            (manifest, lock, report.replace(b'"requiredPassed": 1,', b'"requiredPassed": true,', 1)),
            (manifest.replace(b"\tgit\t", b"\tsnapshot\t", 1), lock, report),
            (manifest.replace(b"\ttrue\thotbath", b"\ttrue\t-", 1), lock, report),
        )
        for number, records in enumerate(invalid):
            with self.subTest(case=number), self.assertRaises(ValueError):
                inputs._validate_inputs(*records)

    def test_lock_rejects_uncovered_required_case_or_altered_prior_source(self):
        actual = inputs.load_lock()
        manifest, route_lock, report = self.records()

        def serialized(value):
            return (json.dumps(value, indent=2) + "\n").encode()

        self.assertEqual(serialized(actual), route_lock)
        for label in ("remove", "revision", "coverage", "dependency"):
            fake = deepcopy(actual)
            if label == "remove":
                fake["cases"].pop()
            elif label == "revision":
                fake["cases"][1]["commit"] = "a" * 40
            elif label == "coverage":
                fake["cases"][3]["requiredGameTests"] = 1
            else:
                fake["cases"][3]["requiredDependencies"] = []
            with self.subTest(case=label), self.assertRaisesRegex(ValueError, "Backport input lock"):
                inputs._validate_inputs(manifest, serialized(fake), report)


if __name__ == "__main__":
    unittest.main()
