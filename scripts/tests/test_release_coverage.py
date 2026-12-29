import copy
import json
from pathlib import Path
import sys
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import release_coverage as rc
import update_release_readme as renderer


class CoverageTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.record = json.loads((ROOT / "docs/distribution.json").read_bytes())
        cls.ctx = renderer.load_context(ROOT, cls.record["tag"])
        cls.actual = rc.build(ROOT / "docs", cls.record, cls.ctx.routes, cls.ctx.catalog)

    def test_public_totals_are_distinct_and_auditable(self):
        result = self.actual
        self.assertEqual(result["tag"], self.record["tag"])
        self.assertEqual(result["archiveSha256"], self.record["sha256"])
        self.assertEqual(set(result["routes"]), set(self.record["pipelines"]))
        projects, current, strict = set(), set(), set()
        pairs = 0
        for route in result["routes"].values():
            ids = set()
            this = set()
            for row in route["reports"]:
                self.assertTrue((ROOT / "docs" / row["file"]).is_file())
                self.assertLessEqual(rc.version(row["tag"]), rc.version(result["tag"]))
                strict.update(p for p,v in row["projects"].items() if v == "strict")
                ids.update(row["projects"])
                if row["tag"] == result["tag"]:
                    this.update(row["projects"])
            self.assertEqual(sorted(ids), route["projects"])
            self.assertEqual(sorted(this), route["thisRelease"])
            projects.update(ids)
            pairs += len(ids)
            current.update(this)
        self.assertEqual(projects, set(result["names"]))
        self.assertEqual(len(projects), result["projectCount"])
        self.assertEqual(len(strict), result["strictProjectCount"])
        self.assertEqual(len(current), result["thisReleaseCount"])
        self.assertEqual(pairs, result["routeProjectCount"])

    def test_pinned_release_counts_and_exclusions(self):
        baseline = dict(self.record, tag="v0.5.19",
                        sha256="a85c5f1a36a54e95b77a363343a3e73fb40efe20d3a5d2d677cdc0d5c44863a9")
        result = rc.build(ROOT / "docs", baseline, self.ctx.routes, self.ctx.catalog)
        self.assertEqual((98, 120, 56, 4), tuple(result[k] for k in
                         ("projectCount", "routeProjectCount", "strictProjectCount", "thisReleaseCount")))
        switch = result["routes"]["fabric-1.21.1-to-neoforge-1.21.1"]
        self.assertEqual(len(switch["projects"]), 8)
        self.assertEqual(len(switch["thisRelease"]), 4)
        self.assertNotIn("crate-delight", result["names"])
        self.assertNotIn("vmp", result["names"])
        self.assertEqual(result["routes"]["neoforge-1.21.1-to-forge-1.20.1"]["projects"],
                         ["cow_tools","player_presence_logger"])
        self.assertEqual(len(result["routes"]["forge-1.20.1-to-forge-1.19.2"]["projects"]), 7)
        self.assertNotIn("strict-batch2.json", json.dumps(result))

    def test_filter_uses_zip_and_numeric_versions(self):
        rid = "fabric-1.21.1-to-neoforge-1.21.1"
        record = dict(self.record, pipelines={rid: self.record["pipelines"][rid]}, tag="v0.5.18",
                      sha256="f3b1df5e4e8f6917f79853bb2658dc771d5e019575c6b9cac4933496576e4f55")
        result = rc.build(ROOT / "docs", record, self.ctx.routes, self.ctx.catalog)
        self.assertEqual(set(result["routes"]), {rid})
        self.assertEqual(result["projectCount"], 4)
        self.assertEqual(result["thisReleaseCount"], 0)
        self.assertNotIn("breadity", result["names"])
        self.assertGreater(rc.version("v0.5.10"),rc.version("v0.5.9"))

    def test_wrong_zip_and_failed_rows_are_not_counted(self):
        report = ROOT / "docs/verification-0.5.19-fabric-to-neoforge-1211.json"
        source = json.loads(report.read_bytes())
        with self.assertRaises(ValueError):
            rc.build(ROOT / "docs", dict(self.record, tag="v0.5.19", sha256="0"*64),
                     self.ctx.routes, self.ctx.catalog)
        for key in ["passed", "clientStrictVerified", "serverBoot2Passed"]:
            invalid = copy.deepcopy(source)
            invalid["cases"][0][key] = False
            with self.assertRaises(ValueError):
                list(rc.report_rows(report, invalid, "v0.5.19"))

    def test_public_list_has_one_row_per_mod_without_management_totals(self):
        table = rc.project_table(self.actual, self.ctx.routes, self.ctx.catalog)
        self.assertEqual(len([s for s in table.splitlines() if s.startswith("| ")]) - 2,
                         self.actual["projectCount"])
        self.assertIn("| AppleSkin |", table)
        self.assertIn("fabric@1.21.1 → neoforge@1.21.1", table)
        self.assertNotIn("this release", table)
        self.assertNotIn("strictProjectCount",table)
        self.assertNotIn("Strict or GameTest",rc.release_summary(self.actual))
