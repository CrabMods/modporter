from copy import deepcopy
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import verify_forge1192_inputs as inputs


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
            root = Path(temp)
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

    def test_lock_rejects_uncovered_required_case_or_altered_prior_source(self):
        actual = inputs.load_lock()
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
            with TemporaryDirectory() as temp:
                dest = Path(temp)
                (dest / "real-mods.tsv").write_bytes((inputs.BENCHMARKS / "real-mods.tsv").read_bytes())
                (dest / "forge1192-strict-inputs.json").write_text(json.dumps(fake))
                with self.assertRaises(ValueError):
                    inputs.load_lock(dest)


if __name__ == "__main__":
    unittest.main()
