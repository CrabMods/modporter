"""Cold ZIP decisions, evidence identity and release rejection controls."""
import hashlib
import copy
import io
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import ci_zip as ci
import release_scope as rs


class ColdScope(unittest.TestCase):
    def test_help_only_is_cold_checked_but_any_code_or_declaration_change_is_native(self):
        catalog = ci.components.load(ROOT)
        before = copy.deepcopy(catalog)
        rid = "fabric-1.19.2-to-fabric-1.20.1"
        folder = catalog.owners[rid]
        path = folder + "/component.json"
        before.routes[rid]["note"] = "Use --experimental and --sdk-lock"
        def selected(paths):
            with patch.object(rs, "git", return_value="\n".join(paths)):
                return rs.select("a" * 40, "b" * 40, catalog=catalog, previous=before)
        self.assertEqual(selected([path]), [])
        self.assertEqual(rs.smoke_routes(catalog, [], [path]), [list(rs.FABRIC1192)])
        self.assertEqual(selected([path, folder + "/src/main/X.kt"]), [list(rs.FABRIC1192)])
        before.modules["backend-fabric-1192"][1]["version"] = "0.9.0"
        self.assertEqual(selected([path]), [list(rs.FABRIC1192)])
        before.modules["backend-fabric-1192"][1]["version"] = catalog.modules["backend-fabric-1192"][1]["version"]
        before.packs["fabric1192-fabric1201"]["revision"] = 99
        self.assertEqual(selected([path]), [list(rs.FABRIC1192)])

    def test_smoke_selection_and_prerequisites_are_independent_of_native(self):
        catalog = ci.components.load(ROOT)
        one = [list(rs.FABRIC_TO_NEO1211)]
        self.assertEqual(rs.smoke_routes(catalog, one, []), one)
        selected = [list(rs.NEXT)]
        self.assertEqual(rs.smoke_routes(catalog, selected, []), [list(rs.MODERN), list(rs.NEXT)])
        self.assertEqual(selected, [list(rs.NEXT)])
        self.assertEqual(rs.smoke_routes(catalog, [], ["docs/releases/update.md"]), [])
        self.assertEqual(rs.smoke_routes(catalog, [], [
            "backends/fabric-1.21.1-to-neoforge-1.21.1/validation/smoke_runner.py"]), one)
        for path in ("scripts/component_distribution.py", "scripts/zip_sdk.py",
                     "scripts/standalone_release_inputs.py", "gradle/wrapper/gradle-wrapper.jar",
                     "backends/forge-1.16.5-to-forge-1.18.2/validation/smoke_runner.py"):
            self.assertEqual(len(rs.smoke_routes(catalog, one, [path])), len(catalog.smoke), path)

    def test_missing_published_base_forces_full_ci_but_blocks_promotion(self):
        with patch.object(ci.ci_scope, "published_tag", return_value=""):
            plan = ci.published_scope("a" * 40)
            self.assertEqual(len(plan["smoke"]), len(ci.components.load(ROOT).smoke))
            self.assertIsNone(plan["base"])
            with self.assertRaises(ValueError):
                ci.published_scope("a" * 40, publishing=True)


class ColdEvidence(unittest.TestCase):
    def setUp(self):
        self.sha = "a" * 64
        self.old, self.head = "b" * 40, "c" * 40
        pair = list(rs.FABRIC_TO_NEO1211)
        self.plan = dict(base="d" * 40, head=self.head, affected=[pair], smoke=[pair])
        self.env = dict(os="Linux", arch="X64", image="ubuntu24", version="20260101",
                        python="3.12.3", java={n: self.sha for n in ci.JDKS})
        self.proof = dict(schema="modporter-standalone-release-v1", verified=True,
                          distribution="components.zip", candidateSha256=self.sha,
                          scope=dict(self.plan, head=self.old), fixtureRevision=ci.FIXTURE_REVISION,
                          publicCentralMirror=True, sdkRoutes=["fabric-1.21.1-to-neoforge-1.21.1"],
                          routes=[{"from":pair[0], "to":pair[1], "producer":self.sha, "reportSha256":self.sha,
                                   "built":[dict(name="output.jar", sha256=self.sha)]}])
        self.record = dict(schema=ci.SCHEMA, testedRun=41, testedHead=self.old, host="ubuntu",
                           environment=self.env, verifier=self.sha, proof=self.proof)
        repo = dict(full_name="owner/repo", id=88)
        self.original = dict(id=41, head_sha=self.old, head_branch="release", status="completed",
                             repository=repo, head_repository=repo, path=".github/workflows/ci.yml",
                             event="workflow_dispatch", conclusion="success")
        self.final = dict(self.original, head_sha=self.head, id=42)
        self.enterContext(patch.dict(os.environ, GITHUB_REPOSITORY=repo["full_name"], MODPORTER_RELEASE_TAG="v1.2.3",
                                     GITHUB_REF_NAME="release", GITHUB_REF_TYPE="branch"))
        self.enterContext(patch.object(ci, "verifier", return_value=self.sha))
        self.enterContext(patch.object(ci.ci_scope.subprocess, "run")).return_value.returncode = 0

    def test_preserves_original_bytes_and_requires_them_at_release(self):
        raw = json.dumps(self.record).encode()
        windows = json.dumps(dict(self.record, host="windows", environment=dict(self.env, os="Windows"))).encode()
        runs = {"runs/42": self.final, "runs/41": self.original}
        with patch.object(ci, "api", side_effect=lambda key: json.dumps(runs[key])), \
                patch.object(rs, "git", return_value=self.head), \
                patch.object(ci, "published_scope", return_value=self.plan), \
                patch.object(ci, "download", side_effect=[raw, raw, windows, windows]) as read:
            self.assertEqual(ci.accept(42, self.sha), self.plan)
            self.assertEqual([call.args[0]["id"] for call in read.call_args_list], [42, 41, 42, 41])
        with patch.object(ci, "api", return_value=json.dumps(self.original)), \
                patch.object(ci, "download", side_effect=[raw, raw + b" "]):
            with self.assertRaisesRegex(ValueError, "differs from the original"):
                ci.evidence(self.final, "ubuntu", self.plan, self.sha)
        with patch.object(ci, "api", return_value=json.dumps(self.original)), \
                patch.object(rs, "git", return_value=self.head):
            with self.assertRaisesRegex(ValueError, "exact tag"):
                ci.accept(41, self.sha)
        with patch.object(rs, "git", side_effect=[self.head, self.old]):
            with self.assertRaisesRegex(ValueError, "tag moved"):
                ci.accept(42, self.sha)

    def test_strict_producer_must_be_a_bound_package_run_on_the_release_branch(self):
        windows = dict(self.record, host="windows", environment=dict(self.env, os="Windows"))
        runs = {"runs/42": self.final, "runs/41": self.original}
        with patch.object(ci, "api", side_effect=lambda key: json.dumps(runs[key])), \
                patch.object(rs, "git", return_value=self.head), \
                patch.object(ci, "published_scope", return_value=self.plan), \
                patch.object(ci, "download", side_effect=lambda run, host: json.dumps(
                    windows if host == "windows" else self.record).encode()):
            self.assertEqual(ci.accept(42, self.sha, producer=(41, self.old)), self.plan)
            for change in (dict(id=43), dict(head_sha=self.head), dict(head_branch="other"),
                           dict(conclusion="failure")):
                runs["runs/41"] = dict(self.original, **change)
                with self.subTest(change=change), self.assertRaises(ValueError):
                    ci.accept(42, self.sha, producer=(41, self.old))
            runs["runs/41"] = self.original
            windows["proof"] = dict(self.proof, candidateSha256="f" * 64)
            with self.assertRaisesRegex(ValueError, "Wrong package"):
                ci.accept(42, self.sha, producer=(41, self.old))

    def test_docs_only_hit_skips_cold_job_even_after_a_checks_only_run(self):
        raw = json.dumps(self.record).encode()
        with tempfile.TemporaryDirectory() as temp, \
                patch.dict(os.environ, RUNNER_TEMP=temp, GITHUB_SHA=self.head), \
                patch.object(sys, "argv", ["ci_zip.py", "plan", "--host", "ubuntu"]), \
                patch.object(ci.ci_scope, "dispatches", return_value=[self.final, self.original]), \
                patch.object(rs, "git", return_value=self.head), patch.object(ci, "environment", return_value=self.env), \
                patch.object(ci, "published_scope", return_value=self.plan), patch.object(ci, "output") as emit, \
                patch.object(ci.release_zip, "checked", return_value=self.sha), \
                patch.object(ci, "download", side_effect=[FileNotFoundError(), raw]):
            ci.main()
            self.assertEqual(emit.call_args.kwargs["reused"], "true")
            self.assertEqual((Path(temp) / "zip-proof/ubuntu.json").read_bytes(), raw)
            self.assertEqual(self.proof["scope"]["head"], self.old)

    def test_fresh_check_records_the_original_proof_and_refuses_an_old_scope(self):
        proof = dict(self.proof, scope=self.plan)
        with tempfile.TemporaryDirectory() as temp, \
                patch.dict(os.environ, RUNNER_TEMP=temp, GITHUB_SHA=self.head, GITHUB_RUN_ID="42",
                           MODPORTER_RELEASE_SCOPE=json.dumps(self.plan)), \
                patch.object(sys, "argv", ["ci_zip.py", "record", "--host", "ubuntu"]), \
                patch.object(rs, "git", return_value=self.head), patch.object(ci, "environment", return_value=self.env), \
                patch.object(ci.release_zip, "checked", return_value=self.sha):
            raw = Path(temp) / "zip-cold.json"
            target = Path(temp) / "zip-proof/ubuntu.json"
            raw.write_text(json.dumps(self.proof))
            with self.assertRaisesRegex(ValueError, "scope"):
                ci.main()
            self.assertFalse(target.exists())
            raw.write_text(json.dumps(proof))
            ci.main()
            record = json.loads(target.read_bytes())
            self.assertEqual(record, dict(self.record, testedRun=42, testedHead=self.head, proof=proof))

    def test_cache_miss_requires_real_run(self):
        raw = json.dumps(self.record).encode()
        with patch.object(ci.ci_scope, "dispatches", return_value=[self.original]), \
                patch.object(ci, "download", return_value=raw):
            for env in (dict(self.env, version="new"), dict(self.env, python="3.12.4"),
                        dict(self.env, java={**self.env["java"], "17":"3" * 64})):
                self.assertIsNone(ci.reusable("ubuntu", self.plan, self.sha, env))
            self.assertIsNone(ci.reusable("ubuntu", self.plan, "0" * 64, self.env))
            self.assertIsNone(ci.reusable("ubuntu", dict(self.plan, base="e" * 40), self.sha, self.env))
            with patch.object(ci, "verifier", return_value="f" * 64):
                self.assertIsNone(ci.reusable("ubuntu", self.plan, self.sha, self.env))
        with patch.object(ci.ci_scope, "dispatches", return_value=[self.original]), \
                patch.object(ci, "download", side_effect=FileNotFoundError()):
            self.assertIsNone(ci.reusable("ubuntu", self.plan, self.sha, self.env))

    def test_reject_wrong_host_missing_or_extra_routes_and_unbuilt_outputs(self):
        for key, val in (("host", "windows"), ("schema", "wrong"), ("testedHead", self.head),
                         ("testedRun", 0), ("verifier", "old")):
            with self.subTest(key=key), self.assertRaises(ValueError):
                ci.verify(dict(self.record, **{key: val}), "ubuntu", self.plan, self.sha)
        row = self.proof["routes"][0]
        for change in (dict(sdkRoutes=[]), dict(routes=[]), dict(routes=[row, row]),
                       dict(routes=[dict(row, built=[])]), dict(routes=[dict(row, producer="0" * 64)]),
                       dict(publicCentralMirror=False), dict(fixtureRevision="stale"), dict(verified=False)):
            with self.subTest(change=change), self.assertRaises(ValueError):
                ci.verify(dict(self.record, proof=dict(self.proof, **change)), "ubuntu", self.plan, self.sha)
        for plan in (dict(self.plan, affected=[]), dict(self.plan, smoke=[list(rs.LEGACY)])):
            with self.assertRaises(ValueError):
                ci.verify(self.record, "ubuntu", plan, self.sha)

    def test_origin_and_artifact_binding(self):
        for change in (dict(event="pull_request"), dict(head_branch="other"), dict(conclusion="failure"),
                       dict(head_repository=None), dict(path="other.yml")):
            with self.assertRaises(ValueError):
                ci.successful(dict(self.original, **change), self.head, "release")
        data = io.BytesIO()
        with zipfile.ZipFile(data, "w") as archive:
            archive.writestr("ubuntu.json", b"receipt")
        source = dict(id=41, head_sha=self.old, head_branch="release", repository_id=88, head_repository_id=88)
        art = dict(id=5, name="zip-first-use-ubuntu", expired=False, workflow_run=source,
                   digest="sha256:" + hashlib.sha256(data.getvalue()).hexdigest())
        def read(*items):
            with patch.object(ci, "api", side_effect=[json.dumps(dict(artifacts=items)), data.getvalue()]):
                return ci.download(self.original, "ubuntu")
        self.assertEqual(read(art), b"receipt")
        with self.assertRaises(FileNotFoundError):
            read(dict(art, expired=True))
        for items in ([art, art], [dict(art, digest="bad")], [dict(art, workflow_run=dict(source, id=42))]):
            with self.assertRaises(ValueError):
                read(*items)
