import json
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import reuse_candidate_build as reuse
from strict_case_cache import SOURCE_SCRATCH, artifact, file_sha, tree_sha


class AssemblyReuseTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name).resolve()

        def put(file, data):
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_text(data, encoding="utf-8")
            return file

        self.project = root / "project"
        self.java = put(root / "jdk/bin/java", "jdk")
        modules = put(root / "jdk/lib/modules", "modules")
        self.source = put(self.project / "src/main/java/Foo.java", "class Foo {}")
        self.generated = put(self.project / "src/generated/resources/data/x/foo.json", "prior")
        self.provenance = put(self.project / "MODPORTER-PROVENANCE.json", '{"generator": "first"}')
        self.old = root / "runs/a/route-candidate.json"
        self.current = root / "runs/b/route-candidate.json"
        self.direct = root / "runs/a/direct.jar"
        self.direct.parent.mkdir(parents=True)
        with zipfile.ZipFile(self.direct, "w") as jar:
            jar.writestr("data/x/foo.json", "prior")
        self.canonical = put(self.project / "build/libs/mod.jar", "packaged")
        baseline = put(root / "input/src.java", "src").parent
        manifest = put(root / "manifest.json", "{}")
        put(self.old.parent / "strict-cache-fingerprint.json", json.dumps({
            "case": "test", "target": "neoforge@26.1.2",
            "files": {"java": file_sha(self.java), "javaModules": file_sha(modules), "candidate": file_sha(self.direct)},
            "trees": {"input": tree_sha(baseline), "originalSource": tree_sha(baseline),
                      "candidateProject": tree_sha(self.project, SOURCE_SCRATCH, True)}}))
        self.generated.write_text("generated", encoding="utf-8")
        data = put(root / "report.json", json.dumps({"provenance": artifact(self.provenance)}))
        log = put(root / "datagen.log", "clean")
        generated = put(root / "datagen.json", json.dumps({
            "candidate": str(self.project), "passed": True, "applicable": True, "runtimeLog": str(log),
            "runtimeLogSha256": file_sha(log), "files": {"data/x/foo.json": file_sha(self.generated)}}))

        def passed(**result):
            return dict(passed=True, result=result)

        ledger = dict(schema="test", projectRoot=str(self.project), moduleRoot=str(self.project), sourceModule="",
                      inputRoot=str(baseline), originalSourceRoot=str(baseline), modId="test", libraryGate=False,
                      runnerOs="windows", offline=True, producer={"sha256": "producer"}, passed=False,
                      steps={"expected-content-manifest": passed(manifest=artifact(manifest))})
        put(self.current, json.dumps(ledger))
        ledger["steps"].update({"direct-build": passed(jar=artifact(self.direct), data=artifact(data)),
                                "datagen": passed(evidence=artifact(generated)),
                                "build": passed(builtArchives=[artifact(self.canonical)]),
                                "lane-server": {"passed": False}})
        put(self.old, json.dumps(ledger))

    def test_old_exclusion_without_matching_test_failure_proof_is_not_reused(self):
        previous = json.loads(self.old.read_text())
        build = previous["steps"]["build"]["result"]
        export = self.old.parent / "archive.json"
        export.write_text(json.dumps({"inheritedExcludedTasks": [{"path": ":test"}]}))
        proof = self.old.parent / "proof.json"
        proof.write_text(json.dumps({"schema": "modporter.inherited-1211-build-tasks.v1"}))
        log = self.old.parent / "build.log"
        log.write_text("> Task :test SKIPPED")
        build.update(archiveExport=artifact(export), inheritedBuildTasksProof=artifact(proof), buildLog=artifact(log))
        self.old.write_text(json.dumps(previous))
        with self.assertRaisesRegex(ValueError, "Wrong inherited build tasks schema"):
            reuse.find(self.current, self.java)

    def test_prior_runtime_failure_can_only_supply_verified_assembly(self):
        self.assertEqual(reuse.find(self.current, self.java), self.old)
        prior = json.loads(self.old.read_text())
        prior["steps"]["build"]["passed"] = False
        self.old.write_text(json.dumps(prior))
        with self.assertRaisesRegex(ValueError, "missing successful build"):
            reuse.find(self.current, self.java)

    def test_distinct_run_paths_require_identical_verified_registry_and_item_inventory(self):
        def result(folder, item):
            folder.mkdir(exist_ok=True)
            raw = folder / "registry.json"
            raw.write_text('{"items":["a"]}', encoding="utf-8")
            proof = dict(path=f"build/route-candidates/{folder.name}/registry.json", sha256=file_sha(raw),
                         inputTreeDigest="same", jarSha256="same")
            manifest = folder / "content.json"
            manifest.write_text(json.dumps(dict(source=dict(runtimeReceipt=proof), expectedRegisteredItemIds=[item])))
            return dict(manifest=artifact(manifest), runtimeReceipt=proof)
        left = result(self.old.parent, "test:a")
        right = result(self.current.parent, "test:a")
        self.assertEqual(reuse.verified_manifest(left), reuse.verified_manifest(right))
        changed = result(self.current.parent, "test:b")
        self.assertNotEqual(reuse.verified_manifest(left), reuse.verified_manifest(changed))
        (self.current.parent / "registry.json").write_text("changed")
        with self.assertRaisesRegex(ValueError, "registry receipt changed"):
            reuse.verified_manifest(changed)

    def test_profile_cache_binds_registry_contents_and_normalizes_only_the_local_path(self):
        from strict_route_cache import effective_scope
        from strict_case_cache import digest

        def key(folder, items, lane):
            folder.mkdir(exist_ok=True)
            registry = folder / "registry.json"
            registry.write_text(json.dumps(items), encoding="utf-8")
            proof = dict(path=f"build/route-candidates/{folder.name}/registry.json", sha256=file_sha(registry))
            content = folder / "content.json"
            content.write_text(json.dumps(dict(derivationRule="modporter.runtime-registry-receipt.v1",
                source=dict(runtimeReceipt=proof), expectedRegisteredItemIds=items)), encoding="utf-8")
            files = {"expectedContent" if lane else "contentManifest": str(content)}
            profile = dict(gate="server" if lane else "strict")
            if lane:
                profile["settings"] = {"expectedContentManifestSha256": file_sha(content)}
            result = effective_scope(dict(mode="native", profile=profile, files=files))
            bound = Path(result["files"]["runtimeRegistry"])
            self.assertEqual(bound, registry)
            return digest((result["profile"], file_sha(bound)))

        for lane in (False, True):
            first = key(self.old.parent, ["mod:item"], lane)
            self.assertEqual(first, key(self.current.parent, ["mod:item"], lane))
            self.assertNotEqual(first, key(self.current.parent, ["mod:other"], lane))

    def test_sealed_post_datagen_tree_supports_deleted_and_added_generated_files(self):
        previous = json.loads(self.old.read_text())
        added = self.generated.with_name("after.json")
        added.write_text('{"new":true}', encoding="utf-8")
        previous["steps"]["build"]["result"]["packagedSourceSha256"] = tree_sha(self.project, SOURCE_SCRATCH)
        self.old.write_text(json.dumps(previous))
        self.assertEqual(reuse.find(self.current, self.java), self.old)
        added.write_text("{}", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "packaged project fingerprint"):
            reuse.find(self.current, self.java)

    def test_changes_to_code_generated_resources_archives_or_jdk_reject_reuse(self):
        for file in (self.source, self.generated, self.canonical, self.java, self.direct, self.provenance):
            old = file.read_bytes()
            try:
                file.write_bytes(b"changed")
                with self.subTest(file=file), self.assertRaises(ValueError):
                    reuse.find(self.current, self.java)
            finally:
                file.write_bytes(old)
        self.canonical.with_name("stale.jar").write_bytes(b"stale")
        with self.assertRaisesRegex(ValueError, "ambiguous"):
            reuse.find(self.current, self.java)
