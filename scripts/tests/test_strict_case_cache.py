import json
from pathlib import Path
import sys
from subprocess import CompletedProcess
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from strict_case_cache import ACCEPTANCE, CHECKPOINT, LIBRARY, NATIVE_LANE, LANES, NATIVE_EVIDENCE, artifact, digest, fingerprint, lookup, remember, run_case
from strict_route_cache import effective_scope, lookup_receipt, retain
from strict_case_cache import SOURCE_SCRATCH, tree_sha
from dimension_fixtures import attach, create_jar


class StrictCaseCacheTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        files = {}
        for name in ("producer", "candidate", "java", "javaModules", "verifier", "runtimePolicy"):
            path = self.root / name
            path.write_text(name, encoding="utf-8")
            files[name] = str(path)
        create_jar(files['candidate'])
        trees = {}
        for name in ("input", "originalSource", "validation", "pristineWorld", "runtimePlatform"):
            root = self.root / name
            root.mkdir()
            (root / "fixture").write_text(name, encoding="utf-8")
            trees[name] = str(root)
        dependency = self.root / "library.jar"
        dependency.write_bytes(b"runtime dependency")
        self.scope = {
            "case": "example", "target": "neoforge@26.1.2", "mode": "full", "sourceModule": ":",
            "profile": {"lanes": sorted(LANES)}, "files": files, "trees": trees,
            "runtimeDependencies": {"required-library": str(dependency)},
        }
        lanes = {}
        for name in LANES:
            receipt = self.root / f"{name}.json"
            artifacts = {}
            for role in NATIVE_EVIDENCE | {"stagingReceipt", "pristineWorldPostRunReceipt"}:
                evidence = self.root / f"{name}-{role}.json"
                data = {}
                if role == "stagingReceipt":
                    data = {"lane": name, "targetJarSha256": artifact(files["candidate"])["sha256"],
                            "targetModId": self.scope["case"]}
                evidence.write_text(json.dumps(data), encoding="utf-8")
                artifacts[role] = artifact(evidence)
            if name == "client":
                dimension_proof = attach(self.root, files["candidate"], artifacts, {})
            log_audit = Path(artifacts["logAuditReceipt"]["path"])
            log_audit.write_text(json.dumps(dict(
                passed=True, lane=name, runtimeWarningPolicy="verified-upstream-and-vanilla.v4", findings=[], findingCount=0,
                allowedConditions=[], allowedConditionCount=0, logSha256=artifacts["runtimeLog"]["sha256"],
                gameLog=artifacts["gameLog"])), encoding="utf-8")
            artifacts["logAuditReceipt"] = artifact(log_audit)
            receipt.write_text(json.dumps({"lane": name, "passed": True, "artifacts": artifacts}), encoding="utf-8")
            lanes[name] = {
                "passed": True, "unknownLogFindingCount": 0, "processStartCount": 1, "worldLoadCount": 1,
                "receipt": artifact(receipt),
                "pinnedRuntimeDependencies": [{"sha256": artifact(dependency)["sha256"]}],
            }
        lanes["client"]["dimensionVisits"] = dimension_proof
        candidate = artifact(files["candidate"])
        native = self.root / "native-data-readback.json"
        native.write_text(json.dumps({"candidateJarSha256": candidate["sha256"], "failures": []}), encoding="utf-8")
        direct = self.root / "direct-data.json"
        direct.write_text(json.dumps({"passed": True, "jar": candidate}), encoding="utf-8")
        verifier_dependency = self.root / "verifier-policy.py"
        verifier_dependency.write_text("# strict policy", encoding="utf-8")
        self.accepted = {
            "schema": ACCEPTANCE, "passed": True, "target": self.scope["target"], "modId": "example",
            "sourceModule": ":", "lanes": lanes,
            "verifierDependencies": [artifact(verifier_dependency)],
            "directData": {"report": artifact(direct), "native": {"receipt": artifact(native)}},
            **{name: artifact(path) for name, path in files.items() if name in {"candidate", "producer", "verifier"}},
        }
        self.receipt = self.root / "acceptance.json"
        self.receipt.write_text(json.dumps(self.accepted), encoding="utf-8")
        self.entry = self.root / "cache.json"

    def record(self):
        remember(self.scope, self.receipt, self.entry, fingerprint(self.scope))

    def test_relocated_sdk_requires_the_same_ordered_inputs_provenance_and_sealed_acceptance(self):
        self.scope["mode"] = "native"
        self.scope["profile"]["gate"] = "strict"
        self.scope["files"].pop("producer")
        old_project = self.root / "first"
        new_project = self.root / "second"

        def bind(root, elapsed, loader="21.1.230", order=("mod.jar", "api.jar"), cap=3600, extra=False):
            inventory = root / ".modporter/source-sdk/inventory-current.json"
            inventory.parent.mkdir(parents=True, exist_ok=True)
            sdk = dict(schema="modporter.source-classpath.v1", loaderVersion=loader, sourceFiles=4,
                       resolution=dict(schema="modporter.resolution-watchdog.v1", exited=True,
                                       elapsedSeconds=elapsed, longestSilenceSeconds=elapsed / 2,
                                       stallLimitSeconds=600, capSeconds=cap),
                       artifacts=[dict(path=str(root / "build" / name), sha256=digest(name)) for name in order])
            inventory.write_text(json.dumps(sdk), encoding="utf-8")
            provenance = dict(generator=str(root),
                              migration=dict(sourceSdkInventorySha256=artifact(inventory)["sha256"], changed=extra))
            (root / "MODPORTER-PROVENANCE.json").write_text(json.dumps(provenance), encoding="utf-8")
            return inventory

        source = bind(old_project, 30)
        self.scope["trees"]["candidateProject"] = str(old_project)
        (self.root / "strict-cache-scope.json").write_text(json.dumps(self.scope), encoding="utf-8")
        old = fingerprint(self.scope)
        remember(self.scope, self.receipt, self.root / (digest(old) + ".json"), old)
        self.scope["trees"]["candidateProject"] = str(new_project)
        current = bind(new_project, 4)

        def check():
            return lookup_receipt(fingerprint(self.scope), self.root, self.scope)

        self.assertNotEqual(fingerprint(self.scope), old)
        self.assertEqual(check(), artifact(self.receipt))
        stale = fingerprint(self.scope)
        stale["trees"]["candidateProject"] = "0" * 64
        self.assertIsNone(lookup_receipt(stale, self.root, self.scope))
        self.scope["profile"]["javaOptions"] = "-XX:ActiveProcessorCount=2"
        self.assertIsNone(check())
        self.scope["profile"].pop("javaOptions")
        for change in [dict(loader="21.1.231"), dict(order=("api.jar", "mod.jar")), dict(cap=120),
                       dict(extra=True), dict(order=("new.jar", "api.jar"))]:
            bind(new_project, 4, **change)
            self.assertIsNone(check(), str(change))
        bind(new_project, 4)
        current.write_text("{}", encoding="utf-8")
        self.assertIsNone(check())
        bind(new_project, 4)
        source.write_text("{}", encoding="utf-8")
        self.assertIsNone(check())
        bind(old_project, 30)
        self.assertEqual(check(), artifact(self.receipt))
        self.receipt.write_text("{}", encoding="utf-8")
        self.assertIsNone(check())

    def post_datagen_run(self, junit_only=False):
        project = self.root / "candidate-project"
        project.mkdir()
        self.scope["mode"] = "native"
        self.scope["files"].pop("producer")
        self.scope["trees"]["candidateProject"] = str(project)
        self.scope["profile"]["gate"] = "strict"
        # The CLI seals this snapshot in a separate file before the build.
        before = json.loads(json.dumps(fingerprint(self.scope)))
        generated = project / ("runs/junit/junit_jvm_args.txt" if junit_only else "generated.json")
        generated.parent.mkdir(parents=True, exist_ok=True)
        generated.write_text("{}", encoding="utf-8")
        data = self.root / "datagen.json"
        data.write_text(json.dumps(dict(applicable=not junit_only, passed=True)), encoding="utf-8")
        self.accepted.update(datagenEvidence=artifact(data), postDatagenBuild=artifact(generated))
        self.receipt.write_text(json.dumps(self.accepted), encoding="utf-8")
        steps = {
            "direct-build": dict(jar=self.accepted["candidate"]),
            "build": dict(jar=artifact(generated), packagedSourceSha256=tree_sha(project, SOURCE_SCRATCH)),
            "datagen": dict(evidence=artifact(data)), "acceptance": dict(receipt=artifact(self.receipt))
        }
        ledger = dict(passed=True, scope="strict", producer=self.accepted["producer"], projectRoot=str(project),
                      steps={k: dict(passed=True, result=v) for k, v in steps.items()})
        (self.root / "route-candidate.json").write_text(json.dumps(ledger), encoding="utf-8")
        return before, project

    def test_verified_post_datagen_tree_is_reused_under_its_own_key(self):
        before, project = self.post_datagen_run()
        result = retain(self.scope, before, self.receipt, self.root)
        self.assertIsNone(lookup_receipt(before, self.root))
        self.assertEqual(lookup_receipt(fingerprint(self.scope), self.root), result)
        (project / "unexpected").write_text("changed", encoding="utf-8")
        self.assertIsNone(lookup_receipt(fingerprint(self.scope), self.root))
        with self.assertRaisesRegex(ValueError, "verified datagen output"):
            retain(self.scope, before, self.receipt, self.root)

    def test_junit_argument_files_are_bound_even_without_datagen(self):
        before, project = self.post_datagen_run(junit_only=True)
        retained = retain(self.scope, before, self.receipt, self.root)
        self.assertEqual(lookup_receipt(fingerprint(self.scope), self.root), retained)
        (project / "runs/junit/other.txt").write_text("changed", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "Unexpected project change"):
            retain(self.scope, before, self.receipt, self.root)

    def test_datagen_does_not_excuse_changed_inputs_or_a_different_receipt(self):
        before, _ = self.post_datagen_run()
        self.scope["profile"]["extra"] = "different"
        with self.assertRaisesRegex(ValueError, "Inputs other than"):
            retain(self.scope, before, self.receipt, self.root)
        self.scope["profile"].pop("extra")
        self.receipt.write_text("{}", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "Sealed evidence changed"):
            retain(self.scope, before, self.receipt, self.root)

    def test_config_guard_rechecks_bytes_without_keying_on_per_run_paths(self):
        config = self.root / "original.properties"
        next_config = self.root / "next.properties"
        config.write_text("targetJarPath=original/build/mod.jar\n", encoding="utf-8")
        next_config.write_text("targetJarPath=next/build/mod.jar\n", encoding="utf-8")
        self.scope["configGuard"] = artifact(config)
        before = fingerprint(self.scope)
        self.scope["configGuard"] = artifact(next_config)
        self.assertEqual(fingerprint(self.scope), before)
        next_config.write_text("targetJarPath=another.jar\n", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "Sealed evidence changed"):
            fingerprint(self.scope)

    def test_dependency_order_is_part_of_the_cache_key(self):
        other = self.root / "other.jar"
        other.write_bytes(b"second library")
        pins = self.scope["runtimeDependencies"]
        pins["extra"] = str(other)
        before = fingerprint(self.scope)
        self.scope["runtimeDependencies"] = dict(reversed(list(pins.items())))
        self.assertNotEqual(digest(before), digest(fingerprint(self.scope)))

    def test_green_summary_cannot_hide_a_game_only_functional_warning(self):
        lane = self.accepted["lanes"]["server"]
        run = Path(lane["receipt"]["path"])
        data = json.loads(run.read_bytes())
        files = data["artifacts"]
        game = Path(files["gameLog"]["path"])
        game.write_text("[Server thread/WARN] [minecraft/RecipeManager]: skipped example:bad", encoding="utf8")
        files["gameLog"] = artifact(game)
        path = Path(files["logAuditReceipt"]["path"])
        audit = json.loads(path.read_bytes())
        audit["gameLog"] = files["gameLog"]
        path.write_text(json.dumps(audit), encoding="utf8")
        files["logAuditReceipt"] = artifact(path)
        run.write_text(json.dumps(data), encoding="utf8")
        lane["receipt"] = artifact(run)
        self.receipt.write_text(json.dumps(self.accepted), encoding="utf8")
        with self.assertRaisesRegex(ValueError, "Unverified runtime diagnostic"):
            self.record()

    def test_identical_scope_reuses_but_fixture_and_runtime_changes_invalidate(self):
        self.record()
        self.assertEqual(lookup(fingerprint(self.scope), self.entry), artifact(self.receipt))
        for role in ("pristineWorld", "runtimePlatform", "validation"):
            file = Path(self.scope["trees"][role]) / "fixture"
            before = file.read_bytes()
            file.write_bytes(before + b" changed")
            self.assertIsNone(lookup(fingerprint(self.scope), self.entry), role)
            file.write_bytes(before)
        Path(self.scope["runtimeDependencies"]["required-library"]).write_bytes(b"other library")
        self.assertIsNone(lookup(fingerprint(self.scope), self.entry))

    def test_runtime_reuse_can_survive_an_identical_candidate_from_another_producer(self):
        self.record()
        native = self.root / "native-cache.json"
        self.scope["mode"] = "native"
        remember(self.scope, self.receipt, native, fingerprint(self.scope))
        Path(self.scope["files"]["producer"]).write_bytes(b"new producer")
        self.assertEqual(lookup(fingerprint(self.scope), native), artifact(self.receipt))
        self.scope["mode"] = "full"
        self.assertIsNone(lookup(fingerprint(self.scope), self.entry))
        self.scope["mode"] = "native"
        Path(self.scope["files"]["candidate"]).write_bytes(b"new candidate")
        self.assertIsNone(lookup(fingerprint(self.scope), native))

    def test_native_archive_metadata_can_change_but_verified_bytes_stay_bound(self):
        import zipfile
        self.scope["mode"] = "native"
        old = Path(self.scope["files"]["candidate"])
        original = self.root / "original.jar"
        original.write_bytes(old.read_bytes())
        self.scope["files"]["candidate"] = str(original)
        self.record()
        candidate = self.root / "new.jar"
        with zipfile.ZipFile(old) as source, zipfile.ZipFile(candidate, "w") as out:
            for name in reversed(source.namelist()):
                out.writestr(name, source.read(name))
            out.comment = b"repack"
        self.scope["files"]["candidate"] = str(candidate)
        self.assertNotEqual(candidate.read_bytes(), original.read_bytes())
        self.assertEqual(lookup(fingerprint(self.scope), self.entry), artifact(self.receipt))
        self.scope["profile"]["byteSensitive"] = True
        self.assertIsNone(lookup(fingerprint(self.scope), self.entry))
        self.scope["profile"].pop("byteSensitive")
        with zipfile.ZipFile(candidate, "a") as out:
            out.writestr("META-INF/services/example", b"new")
        self.assertIsNone(lookup(fingerprint(self.scope), self.entry))

    def test_client_without_dimension_evidence_cannot_reuse_even_for_a_mod_without_dimensions(self):
        self.record()
        self.accepted["lanes"]["client"].pop("dimensionVisits")
        self.receipt.write_text(json.dumps(self.accepted), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "dimension evidence"):
            self.record()

    def test_missing_or_changed_receipt_cannot_reuse(self):
        self.record()
        Path(self.accepted["lanes"]["gametest"]["receipt"]["path"]).unlink()
        self.assertIsNone(lookup(fingerprint(self.scope), self.entry))

    def test_edited_native_log_invalidates_an_unchanged_summary(self):
        self.record()
        (self.root / "client-gameLog.json").write_text("invalid evidence", encoding="utf-8")
        self.assertIsNone(lookup(fingerprint(self.scope), self.entry))

    def test_success_exit_with_wrong_receipt_fails_the_matrix(self):
        result_path = self.root / "fresh.json"
        self.accepted["producer"]["sha256"] = "0" * 64

        def launch(*args, **kwargs):
            result_path.write_text(json.dumps(self.accepted), encoding="utf-8")
            return CompletedProcess(args[0], 0)

        with patch("strict_case_cache.subprocess.run", side_effect=launch):
            result = run_case(self.scope, self.entry, result_path, ["native-runner"])
        self.assertFalse(result["passed"])
        self.assertIn("different producer", result["cacheError"])
        self.assertFalse(self.entry.exists())

    def test_optional_exact_candidate_binds_full_case_acceptance(self):
        wrong_jar = self.root / "other.jar"
        wrong_jar.write_bytes(b"other artifact")
        self.scope["files"]["candidate"] = str(wrong_jar)
        with self.assertRaisesRegex(ValueError, "different candidate"):
            self.record()

    def test_route_scope_and_gradle_module_path_bind_the_same_module(self):
        self.scope["sourceModule"] = ""
        self.record()
        self.scope["sourceModule"] = "minecraft/forge"
        self.accepted["sourceModule"] = ":minecraft:forge"
        self.receipt.write_text(json.dumps(self.accepted), encoding="utf-8")
        self.record()
        self.scope["sourceModule"] = "minecraft/fabric"
        with self.assertRaisesRegex(ValueError, "strict scope"):
            self.record()

    def test_checkpoints_reuse_only_their_own_required_native_lanes(self):
        for gate, required in (("candidate", ("server",)), ("headless", ("server", "gametest"))):
            self.scope["profile"]["gate"] = gate
            checkpoint = {
                **self.accepted, "schema": CHECKPOINT, "scope": gate, "build": "passed",
                "lanes": {name: self.accepted["lanes"][name]["receipt"] for name in required},
            }
            self.receipt.write_text(json.dumps(checkpoint), encoding="utf-8")
            with patch("strict_case_cache.verify_lane", side_effect=lambda _dir, name, *_args: self.accepted["lanes"][name]):
                self.record()
                self.assertIsNotNone(lookup(fingerprint(self.scope), self.entry))
            self.scope["profile"]["gate"] = "strict"
            self.assertIsNone(lookup(fingerprint(self.scope), self.entry))

    def test_library_cache_pins_both_library_and_test_mod(self):
        self.scope["profile"]["gate"] = "library"
        self.scope["files"]["library"] = self.scope["runtimeDependencies"]["required-library"]
        library = {
            **self.accepted, "schema": LIBRARY, "testMod": {"modId": "example", "jar": self.accepted["candidate"]},
            "library": artifact(self.scope["files"]["library"]),
        }
        self.receipt.write_text(json.dumps(library), encoding="utf-8")
        self.record()
        self.assertIsNotNone(lookup(fingerprint(self.scope), self.entry))
        Path(self.scope["files"]["library"]).write_bytes(b"different library")
        self.assertIsNone(lookup(fingerprint(self.scope), self.entry))

    def test_standalone_receipt_reuse_checks_exact_lane_and_native_evidence(self):
        self.scope["profile"]["gate"] = "gametest"
        accepted = {
            **self.accepted, "schema": NATIVE_LANE, "lane": "gametest",
            "run": self.accepted["lanes"]["gametest"]["receipt"],
        }
        self.receipt.write_text(json.dumps(accepted), encoding="utf-8")
        with patch("strict_case_cache.verify_lane", return_value=self.accepted["lanes"]["gametest"]) as verify:
            self.record()
            self.assertIsNotNone(lookup(fingerprint(self.scope), self.entry))
            verify.assert_called_with(self.root, "gametest", self.accepted["candidate"]["sha256"], "example")
        self.scope["profile"]["gate"] = "client"
        self.assertIsNone(lookup(fingerprint(self.scope), self.entry))

    def test_resolved_native_lane_reuses_older_receipts_across_download_modes(self):
        self.scope["mode"] = "native"
        self.scope["profile"].update(gate="server", offline=True)
        assets = self.root / "assets"
        (assets / "indexes").mkdir(parents=True)
        (assets / "indexes" / "test.json").write_text('{"objects": {}}', encoding="utf-8")
        inputs = self.root / "runtime-classpaths.json"
        inputs.write_text(json.dumps({"runs": {}, "assetRoot": str(assets), "assetIndex": "test"}), encoding="utf-8")
        self.scope["runtimeClasspaths"] = str(inputs)
        accepted = {
            **self.accepted, "schema": NATIVE_LANE, "lane": "server",
            "run": self.accepted["lanes"]["server"]["receipt"],
        }
        self.receipt.write_text(json.dumps(accepted), encoding="utf-8")
        historical = fingerprint(self.scope)
        effective = fingerprint(effective_scope(self.scope))
        self.scope["profile"] = {**self.scope["profile"], "offline": False}
        self.assertEqual(effective, fingerprint(effective_scope(self.scope)))
        self.assertNotEqual(historical, fingerprint(self.scope))
        self.assertNotIn("offline", effective["profile"])
        with patch("strict_case_cache.verify_lane", return_value=self.accepted["lanes"]["server"]):
            remember({**self.scope, "profile": historical["profile"]}, self.receipt,
                     self.root / (digest(historical) + ".json"), historical)
            self.assertEqual(lookup_receipt(effective, self.root), artifact(self.receipt))
            Path(self.scope["files"]["candidate"]).write_bytes(b"different candidate")
            self.assertIsNone(lookup_receipt(fingerprint(effective_scope(self.scope)), self.root))

    def test_old_task_only_exclusion_cannot_be_reused(self):
        self.accepted["inheritedExcludedBuildTasks"] = [{"path": ":test"}]
        self.receipt.write_text(json.dumps(self.accepted), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "Missing current inherited build evidence"):
            remember(self.scope, self.receipt, self.entry, fingerprint(self.scope))

    def test_verifier_dependency_drift_invalidates_native_reuse(self):
        self.record()
        (self.root / "verifier-policy.py").write_text("# edited policy", encoding="utf-8")
        self.assertIsNone(lookup(fingerprint(self.scope), self.entry))

    def test_validation_readme_edit_alone_keeps_the_runtime_scope(self):
        self.record()
        (Path(self.scope["trees"]["validation"]) / "README.md").write_text("Updated guide", encoding="utf-8")
        self.assertEqual(lookup(fingerprint(self.scope), self.entry), artifact(self.receipt))

    def test_scope_change_during_test_cannot_replace_the_previous_pass(self):
        self.record()
        before = fingerprint(self.scope)
        saved = self.entry.read_bytes()
        Path(self.scope["files"]["runtimePolicy"]).write_bytes(b"new policy")
        with self.assertRaisesRegex(ValueError, "changed during"):
            remember(self.scope, self.receipt, self.entry, before)
        self.assertEqual(self.entry.read_bytes(), saved)

    def test_default_cache_lookup_reuses_a_pass_without_launching_a_test_process(self):
        self.record()
        with patch("strict_case_cache.subprocess.run") as launch:
            report = run_case(self.scope, self.entry, command=["must-not-launch"])
        launch.assert_not_called()
        self.assertTrue(report["passed"])
        self.assertTrue(report["reused"])
        self.assertEqual(report["candidateSha256"], self.accepted["candidate"]["sha256"])

        Path(self.scope["files"]["producer"]).write_bytes(b"new producer")
        with patch("strict_case_cache.subprocess.run") as launch:
            report = run_case(self.scope, self.entry, command=["must-not-launch"], reuse_only=True)
        launch.assert_not_called()
        self.assertFalse(report["passed"])
        self.assertEqual(report["exitCode"], 3)


if __name__ == "__main__":
    unittest.main()
