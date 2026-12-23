import importlib.util
from pathlib import Path
import sys
import tempfile
import unittest


SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
spec = importlib.util.spec_from_file_location("neo2612_acceptance", SCRIPTS / "verify_neo2612_acceptance.py")
audit = importlib.util.module_from_spec(spec)
spec.loader.exec_module(audit)
from dimension_fixtures import attach


class CanonicalBuildTests(unittest.TestCase):
    def test_hygiene_entry_binds_both_scripts_and_requires_the_full_build(self):
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as tmp:
            source, project = [Path(tmp) / folder for folder in ("source", "candidate")]
            for root in (source, project):
                (root / "scripts").mkdir(parents=True)
                for path in audit.HYGIENE_ENTRY:
                    (root / path).write_text(path, encoding="utf-8")
            pins = {name: audit.sha(source / name) for name in audit.HYGIENE_ENTRY}
            log = ("Source hygiene passed: no internal reports or local runtime files.\n"
                   "> Task :check\n> Task :build\n> Task :modporterRouteArchive\nBUILD SUCCESSFUL in 1m")
            with self.assertRaises(ValueError):
                audit.canonical_build_evidence(project, source, log)
            with patch.object(audit, "HYGIENE_ENTRY", pins):
                self.assertEqual("source-hygiene-gradle", audit.canonical_build_evidence(project, source, log)["entry"])
                for invalid in (log.split("\n", 1)[1], log.replace(":build", ":build SKIPPED"),
                                log.replace(":check", ":check FAILED"), log.replace(":check", ":build"),
                                log.replace(":modporterRouteArchive", ":jar"), log + "\nBUILD FAILED"):
                    with self.assertRaises(ValueError):
                        audit.canonical_build_evidence(project, source, invalid)
                (source / "scripts/check_public_tree.py").write_text("changed", encoding="utf-8")
                with self.assertRaises(ValueError):
                    audit.canonical_build_evidence(project, source, log)


class SharedResourceTests(unittest.TestCase):
    def test_shared_copy_inputs_are_complete_and_reach_direct_coverage(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            resources = root / "common/src/main/resources"
            recipe = resources / "data/demo/recipe/tool.json"
            recipe.parent.mkdir(parents=True)
            recipe.write_text("{}", encoding="utf-8")
            row = dict(path=recipe.relative_to(root).as_posix(), sha256=audit.sha(recipe))
            src = dict(sharedCompileSources=[dict(path="common/src/main/java/Tool.java")],
                       sharedResourceSources=[row])
            roots = audit.verified_shared_resources(root, src)
            self.assertEqual([resources], roots)
            self.assertIn("data/demo/recipe/tool.json", audit.source_coverage(roots, {}, lambda _: False)[2])
            with self.assertRaisesRegex(ValueError, "not owned"):
                audit.verified_shared_resources(root, dict(src, sharedCompileSources=[]))
            with self.assertRaisesRegex(ValueError, "duplicated"):
                audit.verified_shared_resources(root, dict(src, sharedResourceSources=[row, row]))
            with self.assertRaisesRegex(ValueError, "not owned"):
                audit.verified_shared_resources(root, dict(src, sharedResourceSources=[dict(row, path="../file")]))
            (resources / "other.txt").write_text("another", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Incomplete"):
                audit.verified_shared_resources(root, src)
            recipe.write_text("changed", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "changed"):
                audit.verified_shared_resources(root, src)


class InheritedLogConditionTests(unittest.TestCase):
    """modporter.inherited-1211-resource-defect.v1 evidence of an allowed runtime line."""

    def evidence(self, root, game_text, baseline_text):
        game = root / "game-latest.log"
        game.write_text(f"[21Nov2026 17:57:17.974] {game_text}\n", encoding="utf-8")
        baseline = root / "baseline-latest.log"
        baseline.write_text(f"[18Nov2026 19:22:02.116] {baseline_text}\n", encoding="utf-8")
        return dict(passed=True, findingCount=0, gameLog=audit.artifact(game), allowedConditions=[dict(
            line=1, conditionId="inherited", text="x", evidence=dict(
                kind="inherited-1211-resource-defect", baselineLog=audit.artifact(baseline), baselineLines=[1],
                gameLogLines=[1], targetModId="example", targetJarSha256="a" * 64,
                resources=[dict(entry="assets/example/sounds.json", sha256="b" * 64,
                                input=dict(path=str(root / "sounds.json"), sha256="b" * 64))]))])

    def test_inherited_line_names_the_jar_and_the_verbatim_baseline(self):
        line = "[Render thread/ERROR] [net.minecraft.client.sounds.SoundManager/]: Missing subtitle"
        with tempfile.TemporaryDirectory(prefix="modporter-inherited-") as temporary:
            root = Path(temporary)
            record = self.evidence(root, line, line)
            audit.verify_inherited_log_conditions(record, "client", "a" * 64, "example")
            with self.assertRaisesRegex(ValueError, "another JAR or mod"):
                audit.verify_inherited_log_conditions(record, "client", "c" * 64, "example")
            record["allowedConditions"][0]["evidence"]["resources"][0]["sha256"] = "d" * 64
            with self.assertRaisesRegex(ValueError, "differs from its 1.21.1 input"):
                audit.verify_inherited_log_conditions(record, "client", "a" * 64, "example")
            other = self.evidence(root, line, line.replace("Render thread", "Worker-Main-2"))
            with self.assertRaisesRegex(ValueError, "not verbatim"):
                audit.verify_inherited_log_conditions(other, "client", "a" * 64, "example")

    def test_inherited_console_baseline_format_verifies_console_and_game_logger(self):
        console_line = "[resourceLoad/WARN] [minecraft/SoundManager]: File other:sounds/zaia.ogg does not exist, cannot add it to event example:zaia"
        game_line = "[resourceLoad/WARN] [net.minecraft.client.sounds.SoundManager/]: File other:sounds/zaia.ogg does not exist, cannot add it to event example:zaia"
        baseline_line = "[Worker-Main-10/WARN] [minecraft/SoundManager]: File other:sounds/zaia.ogg does not exist, cannot add it to event example:zaia"
        with tempfile.TemporaryDirectory(prefix="modporter-inherited-console-") as temporary:
            root = Path(temporary)
            game = root / "game-latest.log"
            game.write_text(f"[21Nov2026 17:57:17.974] {game_line}\n", encoding="utf-8")
            console = root / "runtime.log"
            console.write_text(f"[17:57:17] {console_line}\n", encoding="utf-8")
            baseline = root / "accepted-runClient.log"
            baseline.write_text(f"[08:59:00] {baseline_line}\n", encoding="utf-8")
            record = dict(
                passed=True, findingCount=0,
                logPath=str(console), logSha256=audit.sha(console),
                gameLog=audit.artifact(game),
                allowedConditions=[dict(
                    line=1, conditionId="inherited-1211-sound-file-missing:example:zaia", text="x",
                    evidence=dict(
                        kind="inherited-1211-resource-defect",
                        baselineFormat="console",
                        baselineLog=audit.artifact(baseline),
                        baselineLines=[1],
                        platformThreadRename={"from": "Worker-Main-10", "to": "resourceLoad"},
                        consoleLines=[1],
                        gameLogLines=[1],
                        targetModId="example",
                        targetJarSha256="a" * 64,
                        resources=[dict(entry="assets/example/sounds.json", sha256="b" * 64,
                                        input=dict(path=str(root / "sounds.json"), sha256="b" * 64))]))])
            audit.verify_inherited_log_conditions(record, "client", "a" * 64, "example")
            record["allowedConditions"][0]["evidence"]["consoleLines"] = []
            with self.assertRaisesRegex(ValueError, "console/baseline line counts"):
                audit.verify_inherited_log_conditions(record, "client", "a" * 64, "example")
            record["allowedConditions"][0]["evidence"]["consoleLines"] = [1]
            game.write_text(f"[21Nov2026 17:57:17.974] {game_line.replace('SoundManager/', 'WrongClass/')}\n", encoding="utf-8")
            record["gameLog"] = audit.artifact(game)
            with self.assertRaisesRegex(ValueError, "does not match inherited console event"):
                audit.verify_inherited_log_conditions(record, "client", "a" * 64, "example")

    def test_inherited_missing_item_model_event_rename_verifies_and_rejects_present_asset(self):
        import zipfile
        with tempfile.TemporaryDirectory(prefix="modporter-inherited-item-") as temporary:
            root = Path(temporary)
            jar = root / "primary.jar"
            with zipfile.ZipFile(jar, "w") as archive:
                archive.writestr("META-INF/neoforge.mods.toml", '[[mods]]\nmodId="example"\n')
            jar_sha = audit.sha(jar)
            game_line = "[Render thread/WARN] [net.minecraft.client.resources.model.ModelManager/]: Missing item model for location example:descriptive_item"
            console_line = "[Render thread/WARN] [minecraft/ModelManager]: Missing item model for location example:descriptive_item"
            baseline_line = "[Worker-Main-15/WARN] [minecraft/ModelBakery]: Unable to load model: 'example:item/descriptive_item' referenced from: example:item/descriptive_item: java.io.FileNotFoundException: example:models/item/descriptive_item.json"
            game = root / "game-latest.log"
            game.write_text(f"[30Nov2026 18:39:03.100] {game_line}\n", encoding="utf-8")
            console = root / "runtime.log"
            console.write_text(f"[18:39:03] {console_line}\n", encoding="utf-8")
            baseline = root / "accepted-runClient.log"
            baseline.write_text(f"[08:52:02] {baseline_line}\n", encoding="utf-8")
            record = dict(
                passed=True, findingCount=0,
                logPath=str(console), logSha256=audit.sha(console),
                gameLog=audit.artifact(game),
                allowedConditions=[dict(
                    line=1, conditionId="inherited-1211-missing-item-model:example:descriptive_item", text="x",
                    evidence=dict(
                        kind="inherited-1211-resource-defect",
                        baselineFormat="console",
                        baselineLog=audit.artifact(baseline),
                        baselineLines=[1],
                        platformThreadRename={"from": "Worker-Main-15", "to": "Render thread"},
                        platformEventRename={"rule": "vanilla-1211-modelbakery-missing-item-model-to-2612-modelmanager", "item": "example:descriptive_item"},
                        consoleLines=[1],
                        gameLogLines=[1],
                        targetModId="example",
                        targetJarSha256=jar_sha,
                        loadedJar=audit.artifact(jar),
                        resources=[],
                        absentEntries=["assets/example/items/descriptive_item.json", "assets/example/models/item/descriptive_item.json"],
                    ))])
            audit.verify_inherited_log_conditions(record, "client", jar_sha, "example")
            with zipfile.ZipFile(jar, "w") as archive:
                archive.writestr("META-INF/neoforge.mods.toml", '[[mods]]\nmodId="example"\n')
                archive.writestr("assets/example/items/descriptive_item.json", "{}")
            jar_sha = audit.sha(jar)
            record["allowedConditions"][0]["evidence"]["targetJarSha256"] = jar_sha
            record["allowedConditions"][0]["evidence"]["loadedJar"] = audit.artifact(jar)
            with self.assertRaisesRegex(ValueError, "defines absent entry"):
                audit.verify_inherited_log_conditions(record, "client", jar_sha, "example")

    def test_dependency_requires_unique_jar_metadata_and_unshadowed_resource_readback(self):
        import zipfile
        with tempfile.TemporaryDirectory(prefix="modporter-dependency-log-") as directory:
            root = Path(directory)
            line = "[Render thread/ERROR] [net.minecraft.client.sounds.SoundManager/]: Missing subtitle"
            record = self.evidence(root, line, line)
            resource = root / 'sounds.json'
            resource.write_text('{"test":{}}', encoding='utf-8')
            dependency, primary = root / 'dependency.jar', root / 'primary.jar'
            def jar(path, mod, entries=None):
                with zipfile.ZipFile(path, 'w') as archive:
                    archive.writestr('META-INF/neoforge.mods.toml', f'[[mods]]\nmodId="{mod}"\nversion="1"\n')
                    for name, data in (entries or {}).items(): archive.writestr(name, data)
            jar(dependency, 'example', {'assets/example/sounds.json': resource.read_bytes()})
            jar(primary, 'consumer')
            def inventory():
                return {'target': {'runtimeModJarInventory': [dict(modId='consumer', regularJar=True, path=str(primary), sha256=audit.sha(primary)),
                    dict(modId='example', regularJar=True, path=str(dependency), sha256=audit.sha(dependency))]}}
            evidence = record['allowedConditions'][0]['evidence']
            evidence.update(targetModId='example', targetJarSha256=audit.sha(dependency), loadedJarOrigin='runtimeModJarInventory', loadedJar=audit.artifact(dependency))
            evidence['resources'][0].update(sha256=audit.sha(resource), input=audit.artifact(resource))
            audit.verify_inherited_log_conditions(record, 'client', audit.sha(primary), 'consumer', inventory())
            duplicated = inventory()
            duplicated['target']['runtimeModJarInventory'].append(duplicated['target']['runtimeModJarInventory'][1])
            with self.assertRaisesRegex(ValueError, 'not uniquely bound'):
                audit.verify_inherited_log_conditions(record, 'client', audit.sha(primary), 'consumer', duplicated)
            jar(primary, 'consumer', {'assets/example/sounds.json': resource.read_bytes()})
            with self.assertRaisesRegex(ValueError, 'also provided by another loaded JAR'):
                audit.verify_inherited_log_conditions(record, 'client', audit.sha(primary), 'consumer', inventory())
            jar(primary, 'consumer')
            jar(dependency, 'wrong_id', {'assets/example/sounds.json': resource.read_bytes()})
            evidence.update(targetJarSha256=audit.sha(dependency), loadedJar=audit.artifact(dependency))
            with self.assertRaisesRegex(ValueError, 'readback differs'):
                audit.verify_inherited_log_conditions(record, 'client', audit.sha(primary), 'consumer', inventory())


class BoundArtifactTests(unittest.TestCase):
    def test_nested_artifacts_are_rehashed_and_size_checked(self):
        with tempfile.TemporaryDirectory(prefix="modporter-native-audit-") as temporary:
            p = Path(temporary) / "trace.json"
            p.write_text('{"passed":true}', encoding="utf-8")
            record = audit.artifact(p)
            audit.verify_records({"scenarios": [{"artifacts": [record]}]})
            record["bytes"] += 1
            with self.assertRaisesRegex(ValueError, "Changed size"):
                audit.verify_records({"nested": [record]})

    def test_changed_payload_with_original_size_is_refused(self):
        with tempfile.TemporaryDirectory(prefix="modporter-native-audit-") as temporary:
            p = Path(temporary) / "framebuffer.bin"
            p.write_bytes(b"original")
            record = audit.artifact(p)
            p.write_bytes(b"replaced")
            with self.assertRaisesRegex(ValueError, "Changed evidence"):
                audit.verify_records({"screenshots": [record]})

    def test_missing_bound_artifact_is_refused(self):
        with tempfile.TemporaryDirectory(prefix="modporter-native-audit-") as temporary:
            p = Path(temporary) / "missing.png"
            with self.assertRaisesRegex(ValueError, "Missing or linked"):
                audit.verify_records({"path": str(p), "sha256": "0" * 64})


class DatagenEquivalenceBindingTests(unittest.TestCase):
    def test_smithing_trim_source_bindings_rederive_in_the_final_acceptance_verifier(self):
        import json
        spec = importlib.util.spec_from_file_location("binding_equivalence", audit.DATAGEN_EQUIVALENCE)
        equivalence = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(equivalence)
        with tempfile.TemporaryDirectory(prefix="modporter-trim-equivalence-") as directory:
            root = Path(directory)
            input_root = root / "input"
            pattern = input_root / "src/main/resources/data/example/trim_pattern/mechanical.json"
            pattern.parent.mkdir(parents=True)
            pattern.write_text(json.dumps(dict(asset_id="example:visual", template_item="example:template", description="Pattern")), encoding="utf-8")
            baseline = root / "baseline"
            name = "data/example/recipe/trim.json"
            source = baseline / name
            source.parent.mkdir(parents=True)
            source.write_text(json.dumps(dict(type="minecraft:smithing_trim", template={"item":"example:template"},
                base={"tag":"minecraft:trimmable_armor"}, addition={"tag":"minecraft:trim_materials"})), encoding="utf-8")
            record = root / "baseline-record.json"
            record.write_text(json.dumps(dict(schema=equivalence.BASELINE_SCHEMA, root=str(baseline), files={name:audit.sha(source)},
                input=dict(treeDigest=equivalence.tree_digest(input_root)))), encoding="utf-8")
            module = root / "candidate"
            generated = module / "src/generated/resources"
            target = generated / name
            target.parent.mkdir(parents=True)
            target.write_text(json.dumps(dict(type="minecraft:smithing_trim", template="example:template",
                base="#minecraft:trimmable_armor", addition="#minecraft:trim_materials", pattern="example:mechanical")), encoding="utf-8")
            result = equivalence.run(record, generated, equivalence.tree_digest(input_root), module, audit.AIR_LOOT_TEMPLATE,
                input_root, audit.TRIM_PATTERN_BINDINGS)
            report = root / "equivalence.json"
            report.write_text(json.dumps(result), encoding="utf-8")
            datagen = dict(files={name:audit.sha(target)}, carried={})
            self.assertEqual(audit.verify_datagen_equivalence(report, module, input_root, datagen)["comparedCount"], 1)
            helper = module / "src/main/java/com/modporter/generated/example/v2612/datagen/LegacySmithingTrimRecipes.java"
            helper.parent.mkdir(parents=True)
            helper.write_text("source-bound helper", encoding="utf-8")
            self.assertIn(helper.relative_to(module).as_posix(), audit.datagen_replicas(module))
            result["supportContracts"][0]["files"][0]["pattern"] = "example:visual"
            report.write_text(json.dumps(result), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "does not re-derive"):
                audit.verify_datagen_equivalence(report, module, input_root, datagen)

    def test_carried_comparison_must_rederive_and_bind_the_checked_packaged_map(self):
        import json
        spec = importlib.util.spec_from_file_location("binding_equivalence", audit.DATAGEN_EQUIVALENCE)
        equivalence = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(equivalence)
        with tempfile.TemporaryDirectory(prefix="modporter-equivalence-bind-") as directory:
            root = Path(directory)
            input_root = root / "input"
            input_root.mkdir()
            (input_root / "input.txt").write_text("original input", encoding="utf-8")
            baseline = root / "baseline"
            name = "data/example/recipe/a.json"
            data = dict(type="example:machine", input={"item": "minecraft:stone"})
            source = baseline / name
            source.parent.mkdir(parents=True)
            source.write_text(json.dumps(data), encoding="utf-8")
            record = root / "baseline-record.json"
            record.write_text(json.dumps(dict(schema=equivalence.BASELINE_SCHEMA, root=str(baseline), files={name: audit.sha(source)},
                input=dict(treeDigest=equivalence.tree_digest(input_root)))), encoding="utf-8")
            module = root / "candidate"
            generated = module / "src/generated/resources"
            generated.mkdir(parents=True)
            carried = module / "src/carried/resources" / name
            carried.parent.mkdir(parents=True)
            carried.write_text(json.dumps(data), encoding="utf-8")
            (module / "MODPORTER-PROVENANCE.json").write_text(json.dumps(dict(carriedDataOutputs=dict(
                root="src/carried/resources", rule="neo2612-optional-integration-carried-output", files=[dict(path=name, sha256=audit.sha(carried))]))), encoding="utf-8")
            result = equivalence.run(record, generated, equivalence.tree_digest(input_root), module, audit.AIR_LOOT_TEMPLATE)
            report = root / "equivalence.json"
            report.write_text(json.dumps(result), encoding="utf-8")
            datagen = dict(files={}, carried={name: audit.sha(carried)})
            accepted = audit.verify_datagen_equivalence(report, module, input_root, datagen)
            self.assertEqual(accepted["comparedCount"], 1)
            with self.assertRaisesRegex(ValueError, "not a checked/packaged"):
                audit.verify_datagen_equivalence(report, module, input_root, dict(files={}, carried={}))
            result["carried"]["files"][name] = "0" * 64
            report.write_text(json.dumps(result), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "does not re-derive"):
                audit.verify_datagen_equivalence(report, module, input_root, datagen)


class CarriedOutputTests(unittest.TestCase):
    """Carried data generator outputs are exactly the provenance record, outside the 26.1.2 run's output and in the JAR."""
    NAME = "data/example/recipe/canvas.json"

    def candidate(self, jar_text='{"neoforge:conditions":[]}', file_text='{"neoforge:conditions":[]}'):
        import hashlib
        import zipfile
        temporary = tempfile.TemporaryDirectory(prefix="modporter-carried-")
        self.addCleanup(temporary.cleanup)
        project = Path(temporary.name)
        carried = project / "src/carried/resources" / self.NAME
        carried.parent.mkdir(parents=True)
        carried.write_text(file_text, encoding="utf-8")
        jar = project / "candidate.jar"
        with zipfile.ZipFile(jar, "w") as archive:
            archive.writestr(self.NAME, jar_text)
        digest = hashlib.sha256(file_text.encode("utf-8")).hexdigest()
        provenance = {"carriedDataOutputs": {"root": "src/carried/resources", "files": [{"path": self.NAME, "sha256": digest}]}}
        datagen = {"files": {"data/example/recipe/paper.json": "0" * 64}, "carriedRoot": "src/carried/resources", "carried": {self.NAME: digest}}
        return project, provenance, datagen, zipfile.ZipFile(jar)

    def test_bound_carried_outputs_pass(self):
        project, provenance, datagen, archive = self.candidate()
        with archive:
            self.assertEqual(audit.verify_carried(project, provenance, datagen, archive), 1)
            self.assertEqual(audit.verify_carried(project, {}, {"files": {}}, archive), 0)

    def test_unbound_carried_outputs_are_refused(self):
        project, provenance, datagen, archive = self.candidate(jar_text="{}")
        with archive, self.assertRaisesRegex(ValueError, "not bound to exact JAR"):
            audit.verify_carried(project, provenance, datagen, archive)
        project, provenance, datagen, archive = self.candidate()
        datagen["files"][self.NAME] = datagen["carried"][self.NAME]
        with archive, self.assertRaisesRegex(ValueError, "not bound to exact JAR"):
            audit.verify_carried(project, provenance, datagen, archive)
        project, provenance, datagen, archive = self.candidate()
        with archive, self.assertRaisesRegex(ValueError, "differ from provenance"):
            audit.verify_carried(project, {}, datagen, archive)
        project, provenance, datagen, archive = self.candidate()
        with archive, self.assertRaisesRegex(ValueError, "differ from provenance"):
            audit.verify_carried(project, provenance, {"files": {}}, archive)


class DatagenControlRunTests(unittest.TestCase):
    """The datagen log audit re-derives together with the control data run record the evidence names."""

    def test_identical_policy_in_isolated_adapter_re_derives_but_policy_drift_refuses(self):
        import json
        with tempfile.TemporaryDirectory(prefix="modporter-datagen-policy-copy-") as temporary:
            root = Path(temporary)
            project = root / "candidate"
            (project / "src/main/resources/META-INF").mkdir(parents=True)
            (project / "src/main/resources/META-INF/neoforge.mods.toml").write_text('[[mods]]\nmodId="example"\n', encoding="utf-8")
            log = root / "latest.log"
            log.write_text("[00:00:00] [main/INFO] [net.minecraft.data.DataGenerator/]: All providers took: 0 ms\n", encoding="utf-8")
            spec_audit = importlib.util.spec_from_file_location("datagen_log_audit", audit.DATAGEN_LOG_AUDIT)
            log_audit = importlib.util.module_from_spec(spec_audit)
            spec_audit.loader.exec_module(log_audit)
            policy = root / "isolated-policy.json"
            policy.write_bytes(log_audit.POLICY.read_bytes())
            stored = root / "datagen-log-audit.json"
            stored.write_text(json.dumps(log_audit.audit(project, "", log, policy_path=policy)), encoding="utf-8")
            datagen = dict(runtimeLog=str(log), logAudit=audit.artifact(stored), runtimeAllowedConditionCount=0)
            self.assertEqual(audit.verify_datagen_log_audit(datagen, project, "", [])["allowedConditionCount"], 0)
            original = stored.read_text(encoding="utf-8")
            changed = json.loads(original)
            changed["findingCount"] = 1
            stored.write_text(json.dumps(changed), encoding="utf-8")
            datagen["logAudit"] = audit.artifact(stored)
            with self.assertRaisesRegex(ValueError, "does not re-derive"):
                audit.verify_datagen_log_audit(datagen, project, "", [])
            stored.write_text(original, encoding="utf-8")
            datagen["logAudit"] = audit.artifact(stored)
            policy.write_bytes(policy.read_bytes() + b"\n")
            with self.assertRaisesRegex(ValueError, "policy changed"):
                audit.verify_datagen_log_audit(datagen, project, "", [])

    def test_verify_external_mixin_refmap_conditions_checks_pinned_and_jarjar_archives(self):
        import hashlib
        import json
        import zipfile
        with tempfile.TemporaryDirectory(prefix="modporter-ext-refmap-") as temporary:
            root = Path(temporary)
            dep_jar = root / "extlib.jar"
            with zipfile.ZipFile(dep_jar, "w") as z:
                z.writestr("META-INF/neoforge.mods.toml", '[[mods]]\nmodId="extlib"\n[[mixins]]\nconfig="extlib.mixins.json"\n')
                z.writestr("extlib.mixins.json", '{"refmap":"extlib.refmap.json"}')
            dep_bytes = dep_jar.read_bytes()
            dep_sha = hashlib.sha256(dep_bytes).hexdigest()

            cand_jar = root / "cand.jar"
            with zipfile.ZipFile(cand_jar, "w") as z:
                z.writestr("META-INF/neoforge.mods.toml", '[[mods]]\nmodId="example"\n')
                z.writestr("META-INF/jarjar/extlib.jar", dep_bytes)
            cand_sha = hashlib.sha256(cand_jar.read_bytes()).hexdigest()

            msg = "Reference map 'extlib.refmap.json' for extlib.mixins.json could not be read. If this is a development environment you can ignore this message"
            game_log = root / "game.log"
            game_log.write_text(
                "[01Nov2026 00:00:00.000] [main/INFO] [net.neoforged.fml.loading.FMLLoader/]: Starting FancyModLoader version 11.0.15 (CLIENT in DEV)\n"
                f"[01Nov2026 00:00:05.000] [main/WARN] [mixin/]: {msg}\n",
                encoding="utf-8",
            )
            cfg = root / "example.properties"
            cfg.write_text(f"runtimeDependencies=file:{dep_jar.as_posix()}#sha256={dep_sha}\n", encoding="utf-8")
            run = dict(targetConfig=dict(path=str(cfg)))
            harness = dict(target=dict(
                modId="example", loadedJarPath=str(cand_jar), jarSha256=cand_sha,
                runtimeModJarInventory=[dict(modId="extlib", path=str(root / "recycled/extlib.jar"), sha256=dep_sha, regularJar=True)],
            ))
            ev_pinned = dict(
                kind="external-dependency-dev-mixin-refmap",
                rule=audit.EXTERNAL_MIXIN_REFMAP_RULE,
                origin="runtimeModJarInventory",
                depModId="extlib",
                depJarSha256=dep_sha,
                targetModId="example",
                targetJarSha256=cand_sha,
                mixinConfig="extlib.mixins.json",
                refmap="extlib.refmap.json",
                gameLogLines=[2],
            )
            record = dict(
                gameLog=dict(path=str(game_log), sha256=audit.sha(game_log)),
                allowedConditions=[dict(conditionId="external-dep-dev-mixin-refmap:extlib:extlib.mixins.json",
                                        text=f"[00:00:05] [main/WARN] [mixin/]: {msg}", evidence=ev_pinned)],
            )
            audit.verify_external_mixin_refmap_conditions(record, run, harness, "client", cand_sha, "example")

            ev_jarjar = dict(ev_pinned, origin="targetJarJar", nestedEntry="META-INF/jarjar/extlib.jar", nestedSha256=dep_sha)
            del ev_jarjar["depJarSha256"]
            record["allowedConditions"][0]["evidence"] = ev_jarjar
            audit.verify_external_mixin_refmap_conditions(record, run, harness, "client", cand_sha, "example")

            bad_jar = root / "bad.jar"
            with zipfile.ZipFile(bad_jar, "w") as z:
                z.writestr("META-INF/neoforge.mods.toml", '[[mods]]\nmodId="example"\n')
                z.writestr("extlib.mixins.json", '{}')
            bad_sha = hashlib.sha256(bad_jar.read_bytes()).hexdigest()
            harness["target"]["loadedJarPath"] = str(bad_jar)
            harness["target"]["jarSha256"] = bad_sha
            ev_jarjar["targetJarSha256"] = bad_sha
            with self.assertRaisesRegex(ValueError, "ships external mixin config"):
                audit.verify_external_mixin_refmap_conditions(record, run, harness, "client", bad_sha, "example")

    def test_control_run_record_re_derives_with_the_log_audit(self):
        import hashlib
        import json
        with tempfile.TemporaryDirectory(prefix="modporter-datagen-control-verify-") as temporary:
            root = Path(temporary)
            project = root / "candidate"
            (project / "src/main/resources/META-INF").mkdir(parents=True)
            (project / "src/main/resources/META-INF/neoforge.mods.toml").write_text('[[mods]]\nmodId="example"\n', encoding="utf-8")
            log = root / "latest.log"
            log.write_text("[00:00:00] [main/INFO] [net.minecraft.data.DataGenerator/]: All providers took: 0 ms\n", encoding="utf-8")
            record = root / "datagen-control.json"
            record.write_text(json.dumps(dict(schema="modporter.datagen-control-record.v1")), encoding="utf-8")
            sha = lambda p: hashlib.sha256(Path(p).read_bytes()).hexdigest()  # noqa: E731
            spec_audit = importlib.util.spec_from_file_location("datagen_log_audit", audit.DATAGEN_LOG_AUDIT)
            log_audit = importlib.util.module_from_spec(spec_audit)
            spec_audit.loader.exec_module(log_audit)
            stored = root / "datagen-log-audit.json"
            stored.write_text(json.dumps(log_audit.audit(project, "", log, control_run=record), indent=2), encoding="utf-8")
            datagen = dict(runtimeLog=str(log), logAudit=dict(path=str(stored), sha256=sha(stored)),
                           runtimeAllowedConditionCount=0, controlRun=dict(path=str(record), sha256=sha(record)))
            result = audit.verify_datagen_log_audit(datagen, project, "", [])
            self.assertEqual(result["controlRun"]["rule"], "modporter.datagen-control-run.v1")
            self.assertFalse(result["controlRun"]["passed"])  # an invalid record allows nothing; this log needs none
            without = dict(datagen, controlRun=None)
            with self.assertRaisesRegex(ValueError, "does not re-derive"):
                audit.verify_datagen_log_audit(without, project, "", [])
            record.write_text(json.dumps(dict(schema="changed")), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "control run record changed"):
                audit.verify_datagen_log_audit(datagen, project, "", [])


class GameTestReportTests(unittest.TestCase):
    """Smoke lanes hold only the pinned harness test; upstream lanes hold exactly the derived upstream tests."""
    SMOKE = '<testcase name="exact_jar_validation:modporter_smoke" classname="minecraft:empty"/>'
    UPSTREAM = ('<testcase name="example:fills" classname="example:empty"/>'
                '<testcase name="example:light" classname="example:light_empty"/>')

    def lane(self, cases, mode, detected, tests=None):
        import json
        temporary = tempfile.TemporaryDirectory(prefix="modporter-gametest-report-")
        self.addCleanup(temporary.cleanup)
        directory = Path(temporary.name)
        (directory / "gametest-results.xml").write_text("<testsuite><testsuite>" + cases + "</testsuite></testsuite>", encoding="utf-8")
        classification = {"scannedFileCount": 3, "upstreamGameTestsDetected": detected}
        if tests is not None:
            expected = directory / "gametest-expected.json"
            expected.write_text(json.dumps({"refused": False, "tests": tests}), encoding="utf-8")
            classification["expectedTests"] = audit.artifact(expected)
        (directory / "gametest-source-classification.json").write_text(json.dumps(classification), encoding="utf-8")
        return directory, {"gameTestMode": mode}

    TESTS = [{"id": "example:fills", "structure": "example:empty"}, {"id": "example:light", "structure": "example:light_empty"}]

    def test_smoke_and_upstream_reports(self):
        directory, run = self.lane(self.SMOKE, "smoke", False)
        self.assertEqual(audit.verify_gametest_report(directory, run), (audit.SCENARIOS["gametest"], 1))
        directory, run = self.lane(self.UPSTREAM, "upstream", True, self.TESTS)
        self.assertEqual(audit.verify_gametest_report(directory, run), (audit.UPSTREAM_GAMETEST_SCENARIOS, 2))

    def test_upstream_reports_must_be_exact(self):
        variants = [
            self.UPSTREAM.split("/>")[0] + "/>",
            self.UPSTREAM + '<testcase name="example:extra" classname="example:empty"/>',
            self.UPSTREAM.replace('classname="example:empty"', 'classname="minecraft:empty"'),
            self.UPSTREAM.replace('classname="example:light_empty"/>', 'classname="example:light_empty"><skipped/></testcase>'),
            self.UPSTREAM + self.UPSTREAM.split("/>")[0] + "/>",
        ]
        for cases in variants:
            directory, run = self.lane(cases, "upstream", True, self.TESTS)
            with self.assertRaises(ValueError):
                audit.verify_gametest_report(directory, run)
        directory, run = self.lane(self.SMOKE, "smoke", True)
        with self.assertRaisesRegex(ValueError, "Smoke fallback"):
            audit.verify_gametest_report(directory, run)
        directory, run = self.lane(self.UPSTREAM, "upstream", False, self.TESTS)
        with self.assertRaisesRegex(ValueError, "Upstream mode"):
            audit.verify_gametest_report(directory, run)


class PinnedDependencyTests(unittest.TestCase):
    def test_overlay_proof_requires_registered_content_for_the_exact_mob_and_both_probe_modes(self):
        loaded = [dict(modIds=[key], observedInModList=True) for key in ("jade", "theoneprobe")]
        subject = dict(observations={"MOB/golems:golem": dict(clientLoaded=True, uuid="unique")})
        jade = dict(uid="golems:jade_entity_provider", rows=2)
        top = dict(uid="golems", rows=dict(NORMAL=2, EXTENDED=3))
        for key, details in (("jade", jade), ("theoneprobe", top)):
            proof = dict(entity="golems:golem", material="golems:coal", uuid="unique", providers={key: details})
            def verify(value, mods=loaded):
                return audit.verify_entity_overlays(dict(entityOverlayEvidence=value), mods, subject, [key])
            self.assertEqual(verify(proof), proof)
            with self.assertRaises(ValueError):
                verify(proof, [])
            for replacement in (dict(uuid="other"), dict(material="golems:stone"), dict(providers={}),
                                dict(providers={key: dict(details, uid="another")}),
                                dict(providers={key: dict(details, rows=False)}),
                                dict(providers={key: dict(details, rows=dict(NORMAL=1, EXTENDED=0))})):
                with self.assertRaises(ValueError):
                    verify(dict(proof, **replacement))

    def test_botania_provider_requires_observed_dependencies_and_real_mana_consumption(self):
        mods = [dict(modIds=[mid], observedInModList=True) for mid in ("botania", "patchouli")]
        evidence = dict(passed=True, provider="botania:dirt_rod", manaBefore=150,
                        availableBefore=2, stoneRemaining=1, manaAfterStone=150,
                        dirtRemaining=0, manaAfterDirt=75, availableAfter=0,
                        boundary={"nativeAt75": 0, "nativeAt76": 1, "wandAt76": 1})
        harness = dict(botaniaBlockProvider=evidence)
        self.assertEqual(evidence, audit.verify_botania_block_provider(harness, mods))
        with self.assertRaises(ValueError):
            audit.verify_botania_block_provider({}, mods)
        for mod in mods:
            with self.assertRaises(ValueError):
                audit.verify_botania_block_provider(harness, [mod])
        for bad in (dict(manaAfterDirt=150), dict(manaAfterStone=75), dict(stoneRemaining=True),
                    dict(dirtRemaining=1), dict(availableBefore=0), dict(availableAfter=1), dict(boundary={}),
                    dict(boundary={"nativeAt75": 0, "nativeAt76": 1, "wandAt76": 0})):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                audit.verify_botania_block_provider(dict(botaniaBlockProvider={**evidence, **bad}), mods)

    """Every mod of a pinned file: runtime dependency must be loaded by FML from exactly that JAR."""

    def setUp(self):
        import hashlib
        import zipfile
        temporary = tempfile.TemporaryDirectory(prefix="modporter-pinned-deps-")
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.jar = self.root / "libmod.jar"
        with zipfile.ZipFile(self.jar, "w") as archive:
            archive.writestr("META-INF/neoforge.mods.toml", 'modLoader="javafml"\n[[mods]]\nmodId="libmod"\nversion="1"\n')
        self.library = self.root / "plain.jar"
        with zipfile.ZipFile(self.library, "w") as archive:
            archive.writestr("example/Api.class", b"api")
        self.sha = hashlib.sha256(self.jar.read_bytes()).hexdigest()
        library_sha = hashlib.sha256(self.library.read_bytes()).hexdigest()
        config = self.root / "target.properties"
        config.write_text("targetModId=dependent\nruntimeDependencies=file:%s#sha256=%s;file:%s#sha256=%s;org.example:util:1.0\n"
                          % (self.jar.as_posix(), self.sha, self.library.as_posix(), library_sha), encoding="utf-8")
        self.run_receipt = {"targetConfig": {"path": str(config)}}

    def harness(self, path=None, sha=None):
        return {"target": {"runtimeModJarInventory": [
            {"modId": "libmod", "regularJar": True, "path": str(path or self.jar), "sha256": sha or self.sha}]}}

    def test_pinned_mods_must_come_from_their_pinned_jar(self):
        observed = audit.verify_pinned_dependencies(self.run_receipt, self.harness(), "server")
        self.assertEqual([(entry["modIds"], entry["observedInModList"]) for entry in observed],
                         [(["libmod"], True), ([], False)])
        with self.assertRaisesRegex(ValueError, "not loaded from its pinned JAR"):
            audit.verify_pinned_dependencies(self.run_receipt, self.harness(sha="0" * 64), "server")
        with self.assertRaisesRegex(ValueError, "not loaded from its pinned JAR"):
            audit.verify_pinned_dependencies(self.run_receipt, self.harness(path=self.root / "elsewhere.jar"), "server")
        with self.assertRaisesRegex(ValueError, "not loaded from its pinned JAR"):
            audit.verify_pinned_dependencies(self.run_receipt, {"target": {"runtimeModJarInventory": []}}, "server")
        self.jar.write_bytes(b"replaced")
        with self.assertRaisesRegex(ValueError, "Pinned runtime dependency changed"):
            audit.verify_pinned_dependencies(self.run_receipt, self.harness(), "server")



class ArchiveAccountingTests(unittest.TestCase):
    """A Shadow archive holds only entries of the recorded inputs of its exact build; its own outputs exactly once."""

    def setUp(self):
        import hashlib
        import zipfile
        temporary = tempfile.TemporaryDirectory(prefix="modporter-archive-")
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.module = self.root / "mod"
        own = {"build/classes/java/main/a/A.class": b"own class", "build/resources/main/META-INF/neoforge.mods.toml": b"toml",
               "MODPORTER-LICENSES/neoforge-26.1.2/Apache-2.0.txt": b"apache"}
        for name, data in own.items():
            path = self.module / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)
        self.dependency = self.root / "lib.jar"
        with zipfile.ZipFile(self.dependency, "w") as archive:
            archive.writestr("lib/L.class", b"library class")
            archive.writestr("org/example/res.txt", b"resource")
            archive.writestr("META-INF/MANIFEST.MF", b"Manifest-Version: 1.0\r\n\r\n")
        sha = lambda path: hashlib.sha256(path.read_bytes()).hexdigest()
        sources = [("a/A.class", self.module / "build/classes/java/main/a/A.class"),
                   ("META-INF/neoforge.mods.toml", self.module / "build/resources/main/META-INF/neoforge.mods.toml"),
                   ("neoforge-26.1.2/Apache-2.0.txt", self.module / "MODPORTER-LICENSES/neoforge-26.1.2/Apache-2.0.txt"),
                   ("lib.jar", self.dependency)]
        self.export = {"schema": "modporter.route-archive.v1", "project": ":mod", "projectDir": str(self.module),
                       "archiveTask": ":mod:shadowJar", "manifest": {"Manifest-Version": "1.0", "Main-Class": "a.A"},
                       "excludedLintTasks": [],
                       "shadow": {"sources": [{"relativePath": r, "path": str(f), "sha256": sha(f)} for r, f in sources],
                                  "includedDependencies": [{"path": str(self.dependency), "sha256": sha(self.dependency)}],
                                  "relocations": [{"type": audit.SIMPLE_RELOCATOR, "pattern": "org.example", "shadedPattern": "shaded",
                                                   "includes": [], "excludes": [], "rawString": False, "skipStringConstants": False}],
                                  "transformers": [], "minimize": True}}
        self.own = {"a/A.class": hashlib.sha256(b"own class").hexdigest(),
                    "META-INF/neoforge.mods.toml": hashlib.sha256(b"toml").hexdigest()}
        self.entries = {"META-INF/MANIFEST.MF": b"Manifest-Version: 1.0\r\nMain-Class: a.A\r\n\r\n", "a/A.class": b"own class",
                        "META-INF/neoforge.mods.toml": b"toml", "META-INF/modporter/neoforge-26.1.2/Apache-2.0.txt": b"apache",
                        "lib/L.class": b"library class", "shaded/res.txt": b"resource"}

    def account(self, entries=None, export=None, own=None, extra=()):
        import zipfile
        archive = self.root / "mod/build/libs/mod-dist.jar"
        archive.parent.mkdir(parents=True, exist_ok=True)
        if archive.exists():
            archive.unlink()
        with zipfile.ZipFile(archive, "w") as jar:
            for name, data in (self.entries if entries is None else entries).items():
                jar.writestr(name, data)
            for name, data in extra:
                jar.writestr(name, data)
        evidence = self.root / f"evidence-{len(list(self.root.glob('evidence-*')))}"
        evidence.mkdir()
        return audit.account_shadow_archive(archive, export or self.export, self.module, own or self.own, None, evidence)

    def test_recorded_inputs_account_for_every_entry(self):
        result = self.account()
        self.assertEqual((result["entries"], result["identical"], result["relocatedPath"], result["manifest"]), (6, 4, 1, 1))
        self.assertIsNone(result["relocatedClassCheck"])

    def test_unrecorded_or_changed_entries_are_refused(self):
        import json
        import warnings
        with self.assertRaisesRegex(ValueError, "no recorded shadow input"):
            self.account(entries={**self.entries, "extra/Foreign.txt": b"foreign"})
        with self.assertRaisesRegex(ValueError, "no recorded shadow input"):
            self.account(entries={**self.entries, "shaded/res.txt": b"changed"})
        with self.assertRaisesRegex(ValueError, "need --java"):
            self.account(entries={**self.entries, "lib/L.class": b"rewritten class"})
        with self.assertRaisesRegex(ValueError, "effective manifest"):
            self.account(entries={**self.entries, "META-INF/MANIFEST.MF": b"Manifest-Version: 1.0\r\n\r\n"})
        missing = dict(self.entries)
        del missing["a/A.class"]
        with self.assertRaisesRegex(ValueError, "exactly once"):
            self.account(entries=missing)
        with warnings.catch_warnings():
            warnings.simplefilter("ignore")
            with self.assertRaisesRegex(ValueError, "duplicate entries"):
                self.account(extra=[("lib/L.class", b"library class")])
        with self.assertRaisesRegex(ValueError, "not shadowJar sources"):
            self.account(own={**self.own, "a/B.class": "0" * 64})
        changed = json.loads(json.dumps(self.export))
        changed["shadow"]["transformers"] = ["ServiceFileTransformer"]
        with self.assertRaisesRegex(ValueError, "transformers are not modeled"):
            self.account(export=changed)
        changed = json.loads(json.dumps(self.export))
        changed["shadow"]["relocations"][0]["includes"] = ["org.example.Kept"]
        with self.assertRaisesRegex(ValueError, "relocation is not modeled"):
            self.account(export=changed)
        self.dependency.write_bytes(b"replaced")
        with self.assertRaisesRegex(ValueError, "Shadowed dependency changed"):
            self.account()

    def test_names_manifests_and_licenses(self):
        relocations = [("org.example", "shaded")]
        self.assertEqual(audit.unrelocated_name("shaded/res.txt", relocations), "org/example/res.txt")
        self.assertEqual(audit.unrelocated_name("META-INF/versions/9/shaded/A.class", relocations), "META-INF/versions/9/org/example/A.class")
        self.assertEqual(audit.unrelocated_name("shadedx/A.class", relocations), "shadedx/A.class")
        self.assertEqual(audit.manifest_attributes(b"Manifest-Version: 1.0\r\nLong: ab\r\n c\r\n\r\nName: x\r\nY: z\r\n"),
                         {"Manifest-Version": "1.0", "Long": "abc"})
        source, candidate = self.root / "input", self.root / "candidate"
        for directory in (source, candidate):
            directory.mkdir()
            (directory / "LICENSE.txt").write_text("GPL", encoding="utf-8")
            (directory / "README.md").write_text("readme", encoding="utf-8")
        self.assertEqual(audit.verify_input_licenses(candidate, source), ["LICENSE.txt"])
        (candidate / "COPYING").write_text("other", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "Input license changed"):
            audit.verify_input_licenses(candidate, source)
        (candidate / "COPYING").unlink()
        (candidate / "LICENSE.txt").write_text("MIT", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "Input license changed"):
            audit.verify_input_licenses(candidate, source)
        (source / "LICENSE.txt").unlink()
        with self.assertRaisesRegex(ValueError, "no root license file"):
            audit.verify_input_licenses(candidate, source)

    def test_archive_record_names_the_module_archive(self):
        import hashlib
        archive = self.module / "build/libs/mod-dist.jar"
        archive.parent.mkdir(parents=True, exist_ok=True)
        archive.write_bytes(b"jar")
        record = self.root / "route-archive.json"
        export = {**self.export, "archive": {"path": str(archive), "sha256": hashlib.sha256(b"jar").hexdigest()}}
        record.write_text(__import__("json").dumps(export), encoding="utf-8")
        self.assertEqual(audit.candidate_archive(record, self.module, "mod")[1], archive.resolve())
        with self.assertRaisesRegex(ValueError, "another project"):
            audit.candidate_archive(record, self.module, "other")
        archive.write_bytes(b"rebuilt")
        with self.assertRaisesRegex(ValueError, "changed after its build"):
            audit.candidate_archive(record, self.module, "mod")
        self.assertEqual(audit.module_directory(self.root, "mod"), self.module.resolve())
        self.assertEqual(audit.module_directory(self.root, ""), self.root)
        with self.assertRaises(ValueError):
            audit.module_directory(self.root, "../mod")


class ExcludedLintTests(unittest.TestCase):
    """Only source-format lint task types may be disabled, each skipped in the build log, each in the receipt."""
    LOG = "> Task :mod:checkstyleMain SKIPPED\n> Task :mod:checkLicenseMain SKIPPED\n> Task :mod:test\nBUILD SUCCESSFUL\n"
    TASKS = [{"path": ":mod:checkLicenseMain", "type": "net.minecraftforge.licenser.tasks.LicenseCheck"},
             {"path": ":mod:checkstyleMain", "type": "org.gradle.api.plugins.quality.Checkstyle"}]

    def test_recorded_lint_exclusions_reach_the_receipt(self):
        records = audit.excluded_lint_tasks({"excludedLintTasks": self.TASKS}, self.LOG)
        self.assertEqual([(r["path"], r["type"]) for r in records], [(t["path"], t["type"]) for t in self.TASKS])
        self.assertTrue(all(r["reason"] == audit.LINT_EXCLUSION_REASON for r in records))
        self.assertEqual(audit.excluded_lint_tasks({"excludedLintTasks": []}, self.LOG), [])

    def test_other_exclusions_are_refused(self):
        with self.assertRaisesRegex(ValueError, "not source-format lint"):
            audit.excluded_lint_tasks({"excludedLintTasks": [{"path": ":mod:test", "type": "org.gradle.api.tasks.testing.Test"}]},
                                      self.LOG + "> Task :mod:test SKIPPED\n")
        with self.assertRaisesRegex(ValueError, "was not skipped"):
            audit.excluded_lint_tasks({"excludedLintTasks": [{"path": ":mod:pmdMain", "type": "org.gradle.api.plugins.quality.Pmd"}]},
                                      self.LOG)
        with self.assertRaisesRegex(ValueError, "does not list"):
            audit.excluded_lint_tasks({}, self.LOG)
        with self.assertRaisesRegex(ValueError, "repeat"):
            audit.excluded_lint_tasks({"excludedLintTasks": self.TASKS + self.TASKS[:1]}, self.LOG)


class InheritedExcludedBuildTaskTests(unittest.TestCase):
    """Non-lint, non-core tasks may be excluded only with a verified 1.21.1 failure proof."""

    def test_only_the_same_executed_test_and_cause_are_inherited(self):
        import json
        with tempfile.TemporaryDirectory(prefix="modporter-test-compare-") as directory:
            candidate = Path(directory) / "candidate.log"
            upstream = Path(directory) / "source.log"
            rows = [{"kind": "failure", "task": ":test", "className": "Foo", "name": "test1",
                     "causes": [{"type": "AssertionError", "message": "missing foo", "site": "Foo:8"}]},
                    {"kind": "summary", "task": ":test", "failed": 1, "total": 5, "skipped": 0, "result": "FAILURE"}]
            text = ("> Task :test FAILED\n" +
                    "".join(audit.inherited_build.MARKER + json.dumps(event) + "\n" for event in rows) +
                    "Execution failed for task ':test'.\n> There were failing tests. See the report at: file:///x\nBUILD FAILED\n")
            candidate.write_text(text, encoding="utf-8")
            upstream.write_text(text.replace("file:///x", "file:///y"), encoding="utf-8")
            audit.inherited_build.compare(candidate, upstream, [":test"])
            def missing(project, file="item.json"):
                return text.replace("missing foo", json.dumps(
                    f"missing {project / 'src' / 'main' / 'resources' / file} (cwd={project})")[1:-1])
            roots = dict(candidate_root=Path(directory) / "target", source_root=Path(directory) / "input")
            candidate.write_text(missing(roots["candidate_root"]), encoding="utf-8")
            upstream.write_text(missing(roots["source_root"]), encoding="utf-8")
            audit.inherited_build.compare(candidate, upstream, [":test"], **roots)
            for changed in (missing(roots["source_root"], "other.json"), missing(Path(directory) / "foreign")):
                upstream.write_text(changed, encoding="utf-8")
                with self.assertRaisesRegex(ValueError, "changed failure"):
                    audit.inherited_build.compare(candidate, upstream, [":test"], **roots)
            candidate.write_text(text, encoding="utf-8")
            for other in [text.replace("test1", "test2"), text.replace("missing foo", "missing bar"),
                          text.replace('":test"', '":other"'), text.replace('"failed": 1', '"failed": 2'),
                          text.replace(":test FAILED", ":compileTestJava FAILED"),
                          text.replace("There were failing tests", "Test executor crashed")]:
                upstream.write_text(other, encoding="utf-8")
                with self.assertRaises(ValueError):
                    audit.inherited_build.compare(candidate, upstream, [":test"])
            with self.assertRaisesRegex(ValueError, "distinct logs"):
                audit.inherited_build.compare(candidate, candidate, [":test"])

    def test_input_classpath_must_match_the_candidate_and_the_executed_input_test(self):
        import json
        with tempfile.TemporaryDirectory(prefix="modporter-input-classpath-") as directory:
            root = Path(directory)
            upstream = root / "input"
            upstream.mkdir()
            def write(path, text):
                path.write_text(text, encoding="utf-8")
                return audit.artifact(path)
            hook = SCRIPTS.parent / "backends/neoforge-1.21.1-to-neoforge-26.1.2/validation/scripts/strict-failures.init.gradle"
            rows = [{"kind": "failure", "task": ":test", "className": "Example", "name": "checksTag",
                     "causes": [{"type": "AssertionError", "message": "missing tag", "site": "Example:8"}]},
                    {"kind": "summary", "task": ":test", "failed": 1, "total": 3, "skipped": 0, "result": "FAILURE"}]
            failure = ("> Task :test FAILED\n" +
                       "".join(audit.inherited_build.MARKER + json.dumps(row) + "\n" for row in rows) +
                       "Execution failed for task ':test'.\n> There were failing tests.\nBUILD FAILED\n")
            proof = {"schema": audit.inherited_build.SCHEMA, "inputRoot": str(upstream), "sourceModule": ":",
                     "inputBuildScript": write(upstream / "build.gradle", "plugins { id 'net.neoforged.moddev' }"),
                     "assembleLog": write(root / "assemble.log", "BUILD SUCCESSFUL\n"),
                     "probeLog": write(root / "candidate.log", failure), "tasks": [":test"],
                     "inputTestClasspath": {"module": ":", "initScript": audit.artifact(hook),
                                            "candidateBuildScript": write(root / "build.gradle",
                                                                          "// modporter-test-modding-classpath\n")}}
            export = {"projectDir": str(root), "inheritedExcludedTasks": [
                {"path": ":test", "type": "org.gradle.api.tasks.testing.Test"}]}

            def verify(prefix="MODPORTER_INPUT_TEST_CLASSPATH :\n"):
                proof["tasksLog"] = write(root / "input.log", prefix + failure)
                path = root / "proof.json"
                write(path, json.dumps(proof))
                return audit.inherited_excluded_build_tasks(export, path, "> Task :test SKIPPED\n",
                                                            upstream, upstream, "")

            self.assertEqual(verify()[0]["path"], ":test")
            for wrong in ("", "MODPORTER_INPUT_TEST_CLASSPATH :other\n",
                          "MODPORTER_INPUT_TEST_CLASSPATH :\n" * 2):
                with self.assertRaisesRegex(ValueError, "recorded module"):
                    verify(wrong)
            export["projectDir"] = str(upstream)
            with self.assertRaisesRegex(ValueError, "Candidate lacks"):
                verify()
            export["projectDir"] = str(root)
            proof["inputTestClasspath"]["module"] = ":different"
            with self.assertRaisesRegex(ValueError, "matching failed test"):
                verify()
            del proof["inputTestClasspath"]
            with self.assertRaisesRegex(ValueError, "recorded module"):
                verify()

    def test_proven_inherited_failure_passes_and_unproven_or_core_tasks_fail_closed(self):
        import json
        with tempfile.TemporaryDirectory(prefix="modporter-inherited-tasks-") as directory:
            root = Path(directory)
            input_root = root / "input"
            input_root.mkdir()
            build_gradle = input_root / "build.gradle"
            build_gradle.write_text("plugins { id 'java' }\n", encoding="utf-8")
            assemble_log = root / "assemble.log"
            assemble_log.write_text("> Task :assemble\nBUILD SUCCESSFUL\n", encoding="utf-8")
            tasks_log = root / "tasks.log"
            current_log = root / "probe.log"
            for log in (current_log, tasks_log):
                log.write_text("> Task :customCheck FAILED\nExecution failed for task ':customCheck'.\n"
                               "> Missing required entry: original.json\nBUILD FAILED\n", encoding="utf-8")
            candidate_log = "> Task :compileJava\n> Task :customCheck SKIPPED\n> Task :test\nBUILD SUCCESSFUL\n"
            proof = root / "proof.json"
            proof.write_text(json.dumps({
                "schema": audit.inherited_build.SCHEMA,
                "probeLog": audit.artifact(current_log),
                "inputRoot": str(input_root),
                "sourceModule": ":",
                "inputBuildScript": audit.artifact(build_gradle),
                "assembleLog": audit.artifact(assemble_log),
                "tasksLog": audit.artifact(tasks_log),
                "tasks": [":customCheck"],
            }), encoding="utf-8")
            export = {"inheritedExcludedTasks": [{"path": ":customCheck", "type": "org.gradle.api.DefaultTask"}]}
            records = audit.inherited_excluded_build_tasks(export, proof, candidate_log, input_root, input_root, "")
            self.assertEqual([r["path"] for r in records], [":customCheck"])
            unresolved_records = audit.inherited_excluded_build_tasks(
                export, proof, candidate_log, input_root, input_root / ".", ""
            )
            self.assertEqual([r["path"] for r in unresolved_records], [":customCheck"])

            with self.assertRaisesRegex(ValueError, "without excluded tasks"):
                audit.inherited_excluded_build_tasks({"inheritedExcludedTasks": []}, proof, candidate_log, input_root, input_root, "")
            with self.assertRaisesRegex(ValueError, "require --inherited-build-tasks"):
                audit.inherited_excluded_build_tasks(export, None, candidate_log, input_root, input_root, "")
            with self.assertRaisesRegex(ValueError, "not eligible"):
                audit.inherited_excluded_build_tasks(
                    {"inheritedExcludedTasks": [{"path": ":compileTestJava", "type": "org.gradle.api.tasks.compile.JavaCompile"}]},
                    proof, "> Task :compileTestJava SKIPPED\n", input_root, input_root, ""
                )
            test_tasks_log = root / "test-tasks.log"
            test_tasks_log.write_text("> Task :compileTestJava FAILED\nFAILURE: Build failed\n", encoding="utf-8")
            test_proof = root / "test-proof.json"
            test_proof.write_text(json.dumps({
                "schema": audit.inherited_build.SCHEMA,
                "probeLog": audit.artifact(current_log),
                "inputRoot": str(input_root),
                "sourceModule": ":",
                "inputBuildScript": audit.artifact(build_gradle),
                "assembleLog": audit.artifact(assemble_log),
                "tasksLog": audit.artifact(test_tasks_log),
                "tasks": [":test"],
            }), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "did not fail on candidate"):
                audit.inherited_excluded_build_tasks(
                    {"inheritedExcludedTasks": [{"path": ":test", "type": "org.gradle.api.tasks.testing.Test"}]},
                    test_proof, "> Task :compileJava\n> Task :compileTestJava\n> Task :test SKIPPED\nBUILD SUCCESSFUL\n",
                    input_root, input_root, "",
                )
            tasks_log.write_text(current_log.read_text().replace("original.json", "migrated.json"), encoding="utf-8")
            proof.write_text(json.dumps({
                **json.loads(proof.read_text(encoding="utf-8")),
                "tasksLog": audit.artifact(tasks_log),
            }), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "changed failure"):
                audit.inherited_excluded_build_tasks(export, proof, candidate_log, input_root, input_root, "")
            tasks_log.write_text("> Task :customCheck UP-TO-DATE\nBUILD SUCCESSFUL\n", encoding="utf-8")
            proof.write_text(json.dumps({
                **json.loads(proof.read_text(encoding="utf-8")),
                "tasksLog": audit.artifact(tasks_log),
            }), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "did not fail on accepted 1.21.1 input"):
                audit.inherited_excluded_build_tasks(export, proof, candidate_log, input_root, input_root, "")


class BaselineArchiveComparisonTests(unittest.TestCase):
    """The candidate archive matches the accepted 1.21.1 archive minus platform entries, every difference explained."""
    RELOCATION = {"type": "com.github.jengelman.gradle.plugins.shadow.relocation.SimpleRelocator", "pattern": "org.example",
                  "shadedPattern": "shaded", "includes": [], "excludes": [], "rawString": False, "skipStringConstants": None}
    OWN = [("runtimeClasspath:project :core")]
    PLATFORM = ["modDevRuntimeDependencies:net.neoforged:neoforge:21.1.1"]

    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="modporter-baseline-")
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)

    def jar(self, name, entries):
        import zipfile
        path = self.root / name
        with zipfile.ZipFile(path, "w") as archive:
            for entry in entries:
                archive.writestr(entry, entry.encode("utf-8"))
        return path

    def module(self, version, requests, reasons):
        return {"kind": "module", "module": "org.example:lib", "version": version, "selectionReasons": reasons,
                "requests": requests, "reachedFrom": sorted({n for r in requests for n in r["reachedFrom"]}),
                "configuration": "runtimeClasspath"}

    def record(self, name, archive_entries, dependencies, own):
        import hashlib
        archive = self.jar(f"{name}-dist.jar", archive_entries)
        sources = []
        for relative in own:
            path = self.root / name / "classes" / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(relative, encoding="utf-8")
            sources.append({"relativePath": relative, "path": str(path), "sha256": "0" * 64})
        included = []
        for jar_name, entries, origin in dependencies:
            path = self.jar(f"{name}-{jar_name}", entries)
            included.append({"path": str(path), "sha256": "0" * 64, "origins": [origin]})
        return {"schema": "modporter.route-archive.v1", "archive": {"path": str(archive),
                "sha256": hashlib.sha256(archive.read_bytes()).hexdigest()}, "manifest": {},
                "shadow": {"sources": sources, "includedDependencies": included, "relocations": [self.RELOCATION],
                           "transformers": [], "minimize": True}}

    def records(self, baseline_requests=None, candidate_extra=(), baseline_extra=()):
        platform = {"kind": "file", "declaredIn": ["modDevRuntimeDependencies"], "configuration": "runtimeClasspath"}
        project = {"kind": "project", "project": ":core", "reachedFrom": self.OWN, "configuration": "runtimeClasspath"}
        requests = baseline_requests or [
            {"requested": "org.example:lib:1", "from": "project :core", "reachedFrom": self.OWN},
            {"requested": "org.example:lib:2", "from": "net.neoforged:accesstransformers:10", "reachedFrom": self.PLATFORM}]
        baseline = self.record("baseline", ["META-INF/MANIFEST.MF", "a/A.class", "net/minecraft/M.class", "shaded/X.class",
                                            "shaded/Y.class", "core/C.class"] + [e for e, _ in baseline_extra],
                               [("minecraft.jar", ["net/minecraft/M.class", "META-INF/MANIFEST.MF"], platform),
                                ("lib-2.jar", ["org/example/X.class", "org/example/Y.class"],
                                 self.module("2", requests, ["CONFLICT_RESOLUTION: between versions 2 and 1"])),
                                ("core.jar", ["core/C.class"], project)] + [d for _, d in baseline_extra],
                               ["a/A.class"])
        candidate = self.record("candidate", ["META-INF/MANIFEST.MF", "a/A.class", "a/Gen.class", "shaded/X.class",
                                              "shaded/Z.class", "core/C.class"] + [e for e, _ in candidate_extra],
                                [("lib-1.jar", ["org/example/X.class", "org/example/Z.class"],
                                  self.module("1", [{"requested": "org.example:lib:1", "from": "project :core",
                                                     "reachedFrom": self.OWN}], ["REQUESTED: requested"])),
                                 ("core.jar", ["core/C.class"], project)] + [d for _, d in candidate_extra],
                                ["a/A.class", "a/Gen.class"])
        return baseline, candidate

    def compare(self, baseline, candidate):
        return audit.compare_baseline_archive(baseline, candidate, Path(candidate["archive"]["path"]))

    def test_platform_entries_are_excluded_and_differences_explained(self):
        result = self.compare(*self.records())
        self.assertEqual((result["baselineEntries"], result["platformEntriesExcluded"], result["commonEntries"],
                          result["onlyBaseline"], result["onlyCandidate"]), (6, 1, 4, 1, 2))
        differences = {(d["origin"], d["key"]): d for d in result["differences"]}
        self.assertEqual(differences[("own", "sources")]["onlyCandidate"], ["a/Gen.class"])
        change = differences[("module", "org.example:lib")]
        self.assertEqual((change["reason"], change["baselineVersion"], change["candidateVersion"]),
                         ("platform-driven resolution change", "2", "1"))
        self.assertEqual((change["onlyBaseline"], change["onlyCandidate"]), (["shaded/Y.class"], ["shaded/Z.class"]))

    def test_unexplained_differences_are_refused(self):
        own_raise = [{"requested": "org.example:lib:1", "from": "project :core", "reachedFrom": self.OWN},
                     {"requested": "org.example:lib:2", "from": "project :app", "reachedFrom": ["runtimeClasspath:project :app"]}]
        with self.assertRaisesRegex(ValueError, "without a platform-driven reason"):
            self.compare(*self.records(baseline_requests=own_raise))
        platform = {"kind": "file", "declaredIn": ["modDevRuntimeDependencies"], "configuration": "runtimeClasspath"}
        with self.assertRaisesRegex(ValueError, "holds platform entries"):
            self.compare(*self.records(candidate_extra=[("net/minecraft/M.class", ("minecraft.jar", ["net/minecraft/M.class"], platform))]))
        loose = {"kind": "file", "declaredIn": ["implementation"], "configuration": "runtimeClasspath"}
        with self.assertRaisesRegex(ValueError, "not explained"):
            self.compare(*self.records(candidate_extra=[("loose/L.class", ("loose.jar", ["loose/L.class"], loose))]))
        other = {"kind": "module", "module": "org.other:extra", "version": "1", "selectionReasons": ["REQUESTED: requested"],
                 "requests": [], "reachedFrom": self.OWN, "configuration": "runtimeClasspath"}
        with self.assertRaisesRegex(ValueError, "module set changed"):
            self.compare(*self.records(baseline_extra=[("org/other/E.class", ("extra.jar", ["org/other/E.class"], other))]))
        baseline, candidate = self.records()
        Path(baseline["archive"]["path"]).write_bytes(b"rebuilt")
        with self.assertRaisesRegex(ValueError, "Baseline archive changed"):
            self.compare(baseline, candidate)

    def test_attribution_needs_the_same_bytes_and_expanded_dependencies_keep_their_origin(self):
        import hashlib
        import zipfile
        baseline, candidate = self.records()
        # The platform's data/x/pack.mcmeta is not the mod's own pack.mcmeta (same file name, other bytes).
        platform_jar = Path(baseline["shadow"]["includedDependencies"][0]["path"])
        with zipfile.ZipFile(platform_jar, "a") as jar:
            jar.writestr("data/x/pack.mcmeta", b"platform pack")
        baseline["shadow"]["includedDependencies"][0]["sha256"] = hashlib.sha256(platform_jar.read_bytes()).hexdigest()
        own = self.root / "baseline" / "resources" / "pack.mcmeta"
        own.parent.mkdir(parents=True)
        own.write_bytes(b"mod pack")
        baseline["shadow"]["sources"].append({"relativePath": "pack.mcmeta", "path": str(own),
                                              "sha256": hashlib.sha256(b"mod pack").hexdigest()})
        archive = Path(baseline["archive"]["path"])
        with zipfile.ZipFile(archive, "a") as jar:
            jar.writestr("data/x/pack.mcmeta", b"platform pack")
        baseline["archive"]["sha256"] = hashlib.sha256(archive.read_bytes()).hexdigest()
        # The candidate's copy spec visits the core project JAR expanded: its tree is that dependency, not own output.
        expanded = self.root / "candidate" / "expanded" / "core" / "C.class"
        expanded.parent.mkdir(parents=True)
        expanded.write_bytes(b"core/C.class")
        candidate["shadow"]["sources"].append({"relativePath": "core/C.class", "path": str(expanded),
                                               "sha256": hashlib.sha256(b"core/C.class").hexdigest()})
        attributed, _ = audit.attribute_archive(candidate, Path(candidate["archive"]["path"]))
        self.assertEqual(attributed["core/C.class"], {("project", ":core")})
        result = self.compare(baseline, candidate)
        self.assertEqual((result["platformEntriesExcluded"], result["onlyBaseline"]), (2, 1))


class LicenseCarryOverTests(unittest.TestCase):
    """modporter.inherited-no-root-license.v1: an input without a root license file is carried exactly, never waived."""

    # A mods.toml template with a ${...} table header is not valid TOML; only its top-level lines are read.
    INPUT_TOML = ('modLoader="javafml"\nlicense="${mod_license}"\n[[mods]]\nmodId="example"\n'
                  '[[dependencies.${mod_id}]]\nmodId="neoforge"\n')
    CANDIDATE_TOML = 'license="${mod_license}"\n[[mods]]\nmodId="example"\n'
    SHIPPED_TOML = 'license="MIT License"\n[[mods]]\nmodId="example"\n'
    THIRD_PARTY = b"third-party license text\n"

    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="modporter-license-carry-")
        self.addCleanup(temporary.cleanup)
        self.base = Path(temporary.name)
        self.cases = 0

    def write_tree(self, root, files):
        for relative, content in files.items():
            if content is None:
                continue
            path = root / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            if isinstance(content, bytes):
                path.write_bytes(content)
            else:
                path.write_text(content, encoding="utf-8")

    @staticmethod
    def write_jar(path, entries):
        import zipfile
        with zipfile.ZipFile(path, "w") as archive:
            for name, data in entries.items():
                if data is not None:
                    archive.writestr(name, data)
        return path

    def case(self, input_files=None, candidate_files=None, archive=None, jar=None):
        """A fresh input, candidate and both JARs; a None value leaves that file or entry out."""
        self.cases += 1
        root = self.base / f"case{self.cases}"
        input_root, candidate = root / "input", root / "candidate"
        self.write_tree(input_root, {"README.md": "readme", "gradle.properties": "# mod\nmod_license=MIT License\n",
                                     "src/main/resources/META-INF/neoforge.mods.toml": self.INPUT_TOML,
                                     "src/main/resources/licenses/LICENSE-Other": self.THIRD_PARTY, **(input_files or {})})
        self.write_tree(candidate, {"README.md": "readme", "gradle.properties": "mod_license = MIT License\n",
                                    "MODPORTER-LICENSES/Apache-2.0.txt": "support license",
                                    "src/main/resources/META-INF/neoforge.mods.toml": self.CANDIDATE_TOML,
                                    **(candidate_files or {})})
        input_archive = self.write_jar(root / "input-1211.jar", {
            "META-INF/neoforge.mods.toml": self.SHIPPED_TOML, "licenses/": b"", "licenses/LICENSE-Other": self.THIRD_PARTY,
            "example/LicenseScreen.class": b"old", **(archive or {})})
        candidate_jar = self.write_jar(root / "candidate.jar", {
            "META-INF/neoforge.mods.toml": self.SHIPPED_TOML, "licenses/LICENSE-Other": self.THIRD_PARTY,
            "example/LicenseScreen.class": b"new", **(jar or {})})
        return input_root, candidate, input_archive, candidate_jar

    def upstream(self, files):
        import subprocess
        self.cases += 1
        checkout = self.base / f"upstream{self.cases}"
        self.write_tree(checkout, files)

        def git(*arguments):
            return subprocess.run(["git", "-C", str(checkout), "-c", "core.autocrlf=false", "-c", "user.name=fixture",
                                   "-c", "user.email=fixture@example.invalid", *arguments], capture_output=True, text=True,
                                  check=True, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0)).stdout.strip()

        git("init", "-q")
        git("add", "-A")
        git("commit", "-q", "-m", "fixture")
        return checkout, git("rev-parse", "HEAD")

    def verify(self, case, upstream=(None, None), input_archive=True):
        input_root, candidate, archive, jar = case
        return audit.verify_license_carry_over(candidate, input_root, candidate, input_root, jar,
                                               archive if input_archive else None, "example", *upstream)

    def test_exact_carry_over_records_the_declaration_chain_and_the_shipped_license_files(self):
        checkout, commit = self.upstream({"README.md": "readme", "src/Mod.java": "class Mod {}"})
        record = self.verify(self.case(), (checkout, commit))
        self.assertEqual(record["rule"], "modporter.inherited-no-root-license.v1")
        self.assertEqual(record["note"], "inherited: upstream has no root license file; declared license carried unchanged")
        self.assertEqual(record["declaredLicense"], "MIT License")
        self.assertEqual([step["text"] for step in record["inputDeclaration"]],
                         ['license="${mod_license}"', "mod_license=MIT License"])
        self.assertEqual([step["text"] for step in record["candidateDeclaration"]],
                         ['license="${mod_license}"', "mod_license = MIT License"])
        self.assertEqual(record["shippedLicense"], {"inputArchive": "MIT License", "candidate": "MIT License"})
        self.assertEqual([entry["path"] for entry in record["carriedLicenseFiles"]], ["licenses/LICENSE-Other"])
        self.assertEqual(record["upstream"], {"checkout": str(checkout.resolve()), "commit": commit,
                                              "rootEntries": ["README.md", "src"], "licenseFiles": []})
        self.assertIn("MODPORTER-LICENSES", record["candidateRootEntries"])
        self.assertIsNone(self.verify(self.case())["upstream"])

    def test_primary_license_files_end_the_carry_over_and_upstream_material_must_reach_the_input(self):
        with self.assertRaisesRegex(ValueError, "input has a primary root license file; the carry-over does not apply"):
            self.verify(self.case(input_files={"LICENSE": "MIT"}))
        checkout, commit = self.upstream({"README.md": "readme", "COPYING": "GPL"})
        with self.assertRaisesRegex(ValueError, "pinned upstream commit has a primary root license file: \\['COPYING'\\]"):
            self.verify(self.case(), (checkout, commit))
        checkout, commit = self.upstream({"README.md": "readme", "TEMPLATE_LICENSE.txt": "MDK template"})
        with self.assertRaisesRegex(ValueError, "TEMPLATE_LICENSE.txt of the pinned upstream commit is not in the 1.21.1 input"):
            self.verify(self.case(), (checkout, commit))
        with self.assertRaisesRegex(ValueError, "TEMPLATE_LICENSE.txt of the pinned upstream commit is not in the 1.21.1 input"):
            self.verify(self.case(input_files={"TEMPLATE_LICENSE.txt": "edited template"}), (checkout, commit))
        record = self.verify(self.case(input_files={"TEMPLATE_LICENSE.txt": "MDK template"}), (checkout, commit))
        self.assertEqual([entry["path"] for entry in record["upstream"]["licenseFiles"]], ["TEMPLATE_LICENSE.txt"])
        with self.assertRaisesRegex(ValueError, "not at its pinned commit"):
            self.verify(self.case(), (checkout, "0" * 40))
        with self.assertRaisesRegex(ValueError, "needs both the pinned checkout and its commit"):
            self.verify(self.case(), (checkout, None))
        with self.assertRaisesRegex(ValueError, "candidate root adds a primary license file"):
            self.verify(self.case(candidate_files={"LICENSE": "MIT"}))

    def test_all_rights_reserved_is_compared_as_the_exact_declared_string(self):
        """The IWM shape: a literal declaration in the input, a gradle.properties one in the candidate, an MDK template."""
        reserved = 'license="All Rights Reserved"\n[[mods]]\nmodId="example"\n'
        files = {"TEMPLATE_LICENSE.txt": "MDK template",
                 "src/main/resources/META-INF/neoforge.mods.toml": 'modLoader="javafml"\n' + reserved}
        candidate = {"TEMPLATE_LICENSE.txt": "MDK template", "gradle.properties": "mod_license=All Rights Reserved\n"}
        shipped = {"META-INF/neoforge.mods.toml": reserved}
        record = self.verify(self.case(input_files=files, candidate_files=candidate, archive=shipped, jar=shipped))
        self.assertEqual(record["declaredLicense"], "All Rights Reserved")
        self.assertEqual([step["text"] for step in record["inputDeclaration"]], ['license="All Rights Reserved"'])
        self.assertEqual([step["text"] for step in record["candidateDeclaration"]],
                         ['license="${mod_license}"', "mod_license=All Rights Reserved"])
        with self.assertRaisesRegex(ValueError, "The candidate declares license 'All rights reserved'"):
            self.verify(self.case(input_files=files, candidate_files={**candidate, "gradle.properties": "mod_license=All rights reserved\n"},
                                  archive=shipped, jar=shipped))
        with self.assertRaisesRegex(ValueError, "candidate JAR ships license 'All Rights Reserved ', not 'All Rights Reserved'"):
            self.verify(self.case(input_files=files, candidate_files=candidate, archive=shipped,
                                  jar={"META-INF/neoforge.mods.toml": reserved.replace('Reserved"', 'Reserved "')}))

    def test_declared_license_must_resolve_to_the_same_string_everywhere(self):
        with self.assertRaisesRegex(ValueError, "The candidate declares license 'Apache-2.0', the 1.21.1 input 'MIT License'"):
            self.verify(self.case(candidate_files={"gradle.properties": "mod_license=Apache-2.0\n"}))
        with self.assertRaisesRegex(ValueError, "expected exactly one mod_license entry, found 2"):
            self.verify(self.case(input_files={"gradle.properties": "mod_license=MIT License\nmod_license=MIT\n"}))
        with self.assertRaisesRegex(ValueError, "uses an escape, a continuation"):
            self.verify(self.case(input_files={"gradle.properties": "mod_license=MIT \\\n  License\n"}))
        with self.assertRaisesRegex(ValueError, "partial template"):
            self.verify(self.case(input_files={"src/main/resources/META-INF/neoforge.mods.toml":
                                               'license="${mod_license} or later"\n[[mods]]\nmodId="example"\n'}))
        with self.assertRaisesRegex(ValueError, "expected exactly one top-level license, found 0"):
            self.verify(self.case(input_files={"src/main/resources/META-INF/neoforge.mods.toml":
                                               '[[mods]]\nmodId="example"\nlicense="MIT License"\n'}))
        with self.assertRaisesRegex(ValueError, "needs exactly one neoforge.mods.toml source, found 2"):
            self.verify(self.case(input_files={"src/main/templates/META-INF/neoforge.mods.toml": self.INPUT_TOML}))
        with self.assertRaisesRegex(ValueError, "1.21.1 build output ships license 'MIT', its source declares 'MIT License'"):
            self.verify(self.case(archive={"META-INF/neoforge.mods.toml": 'license="MIT"\n[[mods]]\nmodId="example"\n'}))
        with self.assertRaisesRegex(ValueError, "candidate JAR ships license 'MIT', not 'MIT License'"):
            self.verify(self.case(jar={"META-INF/neoforge.mods.toml": 'license="MIT"\n[[mods]]\nmodId="example"\n'}))
        with self.assertRaisesRegex(ValueError, "does not declare example"):
            self.verify(self.case(archive={"META-INF/neoforge.mods.toml": 'license="MIT License"\n[[mods]]\nmodId="other"\n'}))

    def test_every_license_file_of_the_1211_build_output_is_carried_byte_identical(self):
        with self.assertRaisesRegex(ValueError, "needs the 1.21.1 build output archive"):
            self.verify(self.case(), input_archive=False)
        with self.assertRaisesRegex(ValueError, "licenses/LICENSE-Other of the 1.21.1 build output is not carried byte-identical"):
            self.verify(self.case(jar={"licenses/LICENSE-Other": None}))
        with self.assertRaisesRegex(ValueError, "licenses/LICENSE-Other of the 1.21.1 build output is not carried byte-identical"):
            self.verify(self.case(jar={"licenses/LICENSE-Other": b"changed\n"}))
        with self.assertRaisesRegex(ValueError, "META-INF/LICENSE.txt of the 1.21.1 build output is not this input's resource"):
            self.verify(self.case(archive={"META-INF/LICENSE.txt": b"shadowed dependency license"}))
        # A license name in any position of any component counts; generated resources are this input's too.
        generated = {"src/generated/resources/assets/example/ASSET_LICENSE": b"asset terms\n"}
        record = self.verify(self.case(input_files=generated, archive={"assets/example/ASSET_LICENSE": b"asset terms\n"},
                                       jar={"assets/example/ASSET_LICENSE": b"asset terms\n"}))
        self.assertEqual([entry["path"] for entry in record["carriedLicenseFiles"]],
                         ["assets/example/ASSET_LICENSE", "licenses/LICENSE-Other"])
        with self.assertRaisesRegex(ValueError, "assets/example/ASSET_LICENSE of the 1.21.1 build output is not carried"):
            self.verify(self.case(input_files=generated, archive={"assets/example/ASSET_LICENSE": b"asset terms\n"}))

    def test_windows_autocrlf_checkout_of_upstream_license_material_is_accepted_when_gitattributes_allows_it(self):
        checkout, commit = self.upstream({"README.md": b"readme\n", "TEMPLATE_LICENSE.txt": b"line 1\nline 2\n"})
        crlf = b"line 1\r\nline 2\r\n"
        record = self.verify(self.case(input_files={"TEMPLATE_LICENSE.txt": crlf},
                                       candidate_files={"TEMPLATE_LICENSE.txt": crlf}), (checkout, commit))
        self.assertEqual(len(record["upstream"]["licenseFiles"]), 1)
        self.assertEqual(record["upstream"]["licenseFiles"][0]["checkoutFilter"], "core.autocrlf=true")
        self.assertEqual(record["upstream"]["licenseFiles"][0]["inputSha256"],
                         audit.hashlib.sha256(crlf).hexdigest())

        lf_only_checkout, lf_only_commit = self.upstream({
            "README.md": b"readme\n",
            ".gitattributes": b"TEMPLATE_LICENSE.txt text eol=lf\n",
            "TEMPLATE_LICENSE.txt": b"line 1\nline 2\n",
        })
        with self.assertRaisesRegex(ValueError, "TEMPLATE_LICENSE.txt of the pinned upstream commit is not in the 1.21.1 input"):
            self.verify(self.case(input_files={"TEMPLATE_LICENSE.txt": crlf},
                                  candidate_files={"TEMPLATE_LICENSE.txt": crlf}), (lf_only_checkout, lf_only_commit))


class RootLicenseFileTests(unittest.TestCase):
    """Every license-named root file or directory is carried byte for byte, primary license file or not."""

    SUPPORT = b"Apache License\nVersion 2.0\n"

    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="modporter-root-licenses-")
        self.addCleanup(temporary.cleanup)
        self.base = Path(temporary.name)
        self.cases = 0

    def trees(self, input_files, candidate_files):
        self.cases += 1
        roots = []
        for side, files in (("input", input_files), ("candidate", candidate_files)):
            root = self.base / f"case{self.cases}" / side
            root.mkdir(parents=True)
            for relative, content in {"README.md": "readme", **files}.items():
                path = root / relative
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(content if isinstance(content, bytes) else content.encode("utf-8"))
            roots.append(root)
        return roots

    def verify(self, input_files, candidate_files, support=None):
        input_root, candidate = self.trees(input_files, candidate_files)
        return audit.verify_root_license_files(candidate, input_root, support)

    def test_identical_license_named_entries_pass_and_are_recorded(self):
        files = {"TEMPLATE_LICENSE.txt": "MDK template", "licences/terms.txt": "terms", "LICENSE": "MIT"}
        records = self.verify(files, files)
        self.assertEqual([(record["name"], record["kind"]) for record in records],
                         [("LICENSE", "file"), ("TEMPLATE_LICENSE.txt", "file"), ("licences", "directory")])
        self.assertEqual(records[2]["files"][0]["path"], "licences/terms.txt")

    def test_dropped_changed_or_added_license_material_fails_closed(self):
        with self.assertRaisesRegex(ValueError, "Root license material TEMPLATE_LICENSE.txt of the 1.21.1 input is not carried"):
            self.verify({"TEMPLATE_LICENSE.txt": "MDK template"}, {})
        with self.assertRaisesRegex(ValueError, "Root license material TEMPLATE_LICENSE.txt differs"):
            self.verify({"TEMPLATE_LICENSE.txt": "MDK template"}, {"TEMPLATE_LICENSE.txt": "MDK template\n"})
        with self.assertRaisesRegex(ValueError, "Root license material LICENSE-ASSETS.txt of the 1.21.1 input is not carried"):
            self.verify({"LICENSE": "MIT", "LICENSE-ASSETS.txt": "assets"}, {"LICENSE": "MIT"})
        with self.assertRaisesRegex(ValueError, "Root license material licenses differs"):
            self.verify({"licenses/a.txt": "a"}, {"licenses/a.txt": "a", "licenses/b.txt": "b"})
        with self.assertRaisesRegex(ValueError, "candidate root adds license material the 1.21.1 input does not have: ASSETS_LICENSE.txt"):
            self.verify({}, {"ASSETS_LICENSE.txt": "assets"})

    def test_only_modporter_support_license_may_be_added(self):
        generated = {"MODPORTER-LICENSES/neoforge-26.1.2/Apache-2.0.txt": self.SUPPORT}
        records = self.verify({}, generated, self.SUPPORT)
        self.assertEqual(records[0]["generatedSupportLicense"], "neoforge-26.1.2/Apache-2.0.txt")
        self.verify(generated, generated, self.SUPPORT)
        with self.assertRaisesRegex(ValueError, "adds license material the 1.21.1 input does not have: MODPORTER-LICENSES"):
            self.verify({}, generated)
        with self.assertRaisesRegex(ValueError, "is not the 1.21.1 input's tree plus ModPorter's support license"):
            self.verify({}, {"MODPORTER-LICENSES/neoforge-26.1.2/Apache-2.0.txt": b"other text"}, self.SUPPORT)
        with self.assertRaisesRegex(ValueError, "is not the 1.21.1 input's tree plus ModPorter's support license"):
            self.verify({}, {**generated, "MODPORTER-LICENSES/extra.txt": "extra"}, self.SUPPORT)


class CreativeGuiAndGeneratedExcludeTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="modporter-neo2612-new-gates-")
        self.addCleanup(temporary.cleanup)
        self.base = Path(temporary.name)

    def test_verify_lane_checks_gui_coverage_and_four_way_item_partition(self):
        import hashlib
        import json
        client = self.base / "client-lane"
        (client / "screenshots").mkdir(parents=True)
        (client / "screenshots/tab0.png").write_bytes(b"png")
        src_root = self.base / "harness-src"
        (src_root / "src").mkdir(parents=True)
        harness_file = src_root / "src/H.java"
        harness_file.write_text("class H {}\n", encoding="utf-8")
        harness_sha = audit.sha(harness_file)
        snap = f"src/H.java|{harness_file.stat().st_size}|{harness_sha}\n"
        (client / "harness-source-manifest.json").write_text(json.dumps(dict(
            projectRoot=str(src_root), rootSha256=hashlib.sha256(snap.encode()).hexdigest(),
            fileCount=1, files=[dict(path="src/H.java", bytes=harness_file.stat().st_size, sha256=harness_sha)]
        )), encoding="utf-8")
        jar_sha = "a" * 64
        trace = dict(
            sessionId="s1", targetModId="example",
            registeredItemSetExactMatch=True, occupiedSlotCoverageExact=True, targetSlotCoverageExact=True,
            registeredDefaultGuiModelCoverageExact=True,
            nativeScreenCloseObserved=True, mousePositionRestored=True, inventoryBaselineRestored=True,
            expectedRegisteredItemIds=["example:a", "example:b", "example:c", "example:d"],
            displayedDefaultItemIds=["example:a"],
            displayedCustomStackItemIds=["example:b"],
            searchTabOnlyItemIds=["example:c"],
            untabbedRegisteredItemIds=["example:d"],
            screenshots=[dict(asynchronousReadbackComplete=True, renderFramePostObserved=True, decodedPng=dict(fullyDecoded=True))],
        )
        (client / "client-creative-render-trace.json").write_text(json.dumps(trace), encoding="utf-8")
        (client / "pristine-world-post-run.json").write_text(json.dumps(dict(passed=True)), encoding="utf-8")
        (client / "original-source-baseline.json").write_text(json.dumps(dict(
            originalSourceVerified=True, originalSource=dict(noItemRegistrations=False),
            expectedContentManifest=dict(noItemRegistrations=False)
        )), encoding="utf-8")
        harness = dict(
            sessionId="s1", allScenariosPassed=True, failedCount=0, cleanupFailureCount=0,
            processStartCount=1, worldLoadCount=1,
            requestedScenarios=audit.SCENARIOS["client"], observedScenarios=audit.SCENARIOS["client"],
            scenarioCount=len(audit.SCENARIOS["client"]),
            scenarios=[dict(passed=True, cleanupPassed=True, unexecuted=False) for _ in audit.SCENARIOS["client"]],
            target=dict(modId="example", jarSha256=jar_sha, originIsExpectedRegularJar=True, runtimeModJarInventory=[]),
            naturalExitRequested=True, nativeOverworldSaveObserved=True,
            integratedServerStoppedEventObserved=True, serverPlayerStateRestored=True,
            expectedRegisteredItemCount=4, observedRegisteredItemCount=4,
            registeredDefaultGuiModelVerifiedCount=4, registeredDefaultGuiModelCoverageExact=True,
            creativeTargetStackCount=2,
            occupiedSlotCount=2, occupiedSlotIconEvidenceCount=2, occupiedSlotIconExceptionCount=0,
            targetSlotCount=2, targetSlotIconEvidenceCount=2, targetSlotIconExceptionCount=0,
            screenshotCount=1,
        )
        artifacts = {"harnessReceipt": {"path": str(client / "harness.json")}}
        attach(client, client / "candidate.jar", artifacts, harness)
        (client / "log-audit.json").write_text(json.dumps(dict(
            passed=True, lane="client", findingCount=0, findings=[], runtimeWarningPolicy="verified-upstream-and-vanilla.v4",
            allowedConditions=[], allowedConditionCount=0, logSha256=artifacts["runtimeLog"]["sha256"],
            gameLog=artifacts["gameLog"])), encoding="utf-8")
        jar_sha = harness["target"]["jarSha256"]
        (client / "runtime-session.json").write_text(json.dumps(dict(
            passed=True, runtimeExitValidated=True, harnessValidated=True, exitCode=0,
            sessionId="s1", harnessReceiptSha256=audit.sha(client / "harness.json")
        )), encoding="utf-8")
        (client / "validation-run.json").write_text(json.dumps(dict(
            passed=True, lane="client", noItemRegistrations=False, exitResults=dict(gradle=0), artifacts=artifacts,
            harnessSource=dict(unchanged=True, beforeRootSha256=hashlib.sha256(snap.encode()).hexdigest(),
                               afterRootSha256=hashlib.sha256(snap.encode()).hexdigest()),
            targetConfig=audit.artifact(client / "pristine-world-post-run.json"),
        )), encoding="utf-8")
        (client / "pristine-world-post-run.json").write_text(json.dumps(dict(passed=True)), encoding="utf-8")
        # Rewrite targetConfig ref to a properties file so pinned_runtime_dependencies reads cleanly
        props = client / "example.properties"
        props.write_text("targetModId=example\n", encoding="utf-8")
        run_doc = json.loads((client / "validation-run.json").read_text(encoding="utf-8"))
        run_doc["targetConfig"] = audit.artifact(props)
        (client / "validation-run.json").write_text(json.dumps(run_doc), encoding="utf-8")
        self.assertTrue(audit.verify_lane(client, "client", jar_sha, "example")["passed"])
        audit_path = client / "log-audit.json"
        current_audit = audit_path.read_text(encoding="utf-8")
        audit_path.write_text(json.dumps(dict(passed=True, findingCount=0)), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "predates the functional warning policy"):
            audit.verify_lane(client, "client", jar_sha, "example")
        audit_path.write_text(current_audit, encoding="utf-8")

        bad_trace = dict(trace, untabbedRegisteredItemIds=[])
        (client / "client-creative-render-trace.json").write_text(json.dumps(bad_trace), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "does not equal expectedRegisteredItemIds"):
            audit.verify_lane(client, "client", jar_sha, "example")

        bad_trace2 = dict(trace, registeredDefaultGuiModelCoverageExact=False)
        (client / "client-creative-render-trace.json").write_text(json.dumps(bad_trace2), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "registeredDefaultGuiModelCoverageExact"):
            audit.verify_lane(client, "client", jar_sha, "example")

    def test_verify_generated_resources_accepts_inherited_exclude_and_rejects_invented_exclude(self):
        import zipfile
        mod_in = self.base / "input"
        mod_out = self.base / "candidate"
        (mod_in).mkdir()
        (mod_out / "src/generated/resources/data/example/.wiki").mkdir(parents=True)
        (mod_out / "src/generated/resources/data/example/recipe").mkdir(parents=True)
        wiki = mod_out / "src/generated/resources/data/example/.wiki/info.json"
        recipe = mod_out / "src/generated/resources/data/example/recipe/a.json"
        wiki.write_text('{"wiki":true}', encoding="utf-8")
        recipe.write_text('{"ok":true}', encoding="utf-8")
        (mod_in / "build.gradle").write_text(
            'sourceSets.main { resources { exclude(".cache/"); exclude("data/example/.wiki") } }\n',
            encoding="utf-8",
        )
        jar = self.base / "candidate.jar"
        with zipfile.ZipFile(jar, "w") as z:
            z.writestr("data/example/recipe/a.json", recipe.read_bytes())
        datagen = {"files": {
            "data/example/.wiki/info.json": audit.sha(wiki),
            "data/example/recipe/a.json": audit.sha(recipe),
        }}
        export = {
            "resourceExcludes": [".cache/", "data/example/.wiki"],
            "excludedGeneratedResources": ["data/example/.wiki/info.json"],
        }
        with zipfile.ZipFile(jar) as archive:
            self.assertEqual(
                audit.verify_generated_resources(mod_out, mod_in, datagen, export, archive),
                ["data/example/.wiki/info.json"],
            )
            bad_export = {
                "resourceExcludes": [".cache/", "data/example/.wiki"],
                "excludedGeneratedResources": ["data/example/.wiki/info.json", "data/example/recipe/a.json"],
            }
            with self.assertRaisesRegex(ValueError, "without matching 1.21.1 exclude"):
                audit.verify_generated_resources(mod_out, mod_in, datagen, bad_export, archive)


if __name__ == "__main__":
    unittest.main()
