"""The library gate binds linkage, identity and datagen evidence to the exact library and test mod JARs."""
import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
import verify_library_gate as gate  # noqa: E402

TOML = 'modLoader="javafml"\n[[mods]]\nmodId="{0}"\nversion="1"\n'


class LibraryGateTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix='modporter-library-gate-')
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)

    def jar(self, name, entries):
        path = self.root / name
        with zipfile.ZipFile(path, 'w') as archive:
            for entry, data in entries.items():
                archive.writestr(entry, data)
        return path

    def test_identity_library_has_no_mod_and_shares_no_class(self):
        library = self.jar('lib.jar', {'com/lib/Api.class': b'a'})
        test_mod = self.jar('test.jar', {'META-INF/neoforge.mods.toml': TOML.format('testmod'), 'com/lib/test/TestMod.class': b't'})
        self.assertEqual(gate.verify_library_identity(library, test_mod), 'testmod')
        modded = self.jar('modded.jar', {'META-INF/neoforge.mods.toml': TOML.format('lib'), 'com/lib/Api.class': b'a'})
        with self.assertRaisesRegex(ValueError, 'declares a mod'):
            gate.verify_library_identity(modded, test_mod)
        overlapping = self.jar('overlap.jar', {'META-INF/neoforge.mods.toml': TOML.format('testmod'), 'com/lib/Api.class': b'a'})
        with self.assertRaisesRegex(ValueError, 'share classes'):
            gate.verify_library_identity(library, overlapping)
        two = self.jar('two.jar', {'META-INF/neoforge.mods.toml': TOML.format('a') + TOML.format('b').split('\n', 1)[1]})
        with self.assertRaisesRegex(ValueError, 'exactly one mod'):
            gate.verify_library_identity(library, two)

    def test_linkage_report_must_pass_for_this_jar_on_an_unchanged_classpath(self):
        library = self.jar('lib.jar', {'com/lib/Api.class': b'a'})
        dependency = self.jar('dep.jar', {'com/dep/Dep.class': b'd'})
        sha = hashlib.sha256(library.read_bytes()).hexdigest()
        report = dict(schema='modporter.jar-linkage.v1', jar=dict(path=str(library), sha256=sha), passed=True, unresolved=[],
                      missingClasses=[], classesChecked=1, classReferences=3, fieldReferences=0, methodReferences=2,
                      interfaceMethodReferences=0, publicTypes=1, publicMembers=1, notChecked=['annotations'],
                      classpath=[dict(path=str(library), sha256=sha, role='jar'),
                                 dict(path=str(dependency), sha256=hashlib.sha256(dependency.read_bytes()).hexdigest(), role='classpath')])
        path = self.root / 'linkage.json'
        path.write_text(json.dumps(report), encoding='utf-8')
        self.assertEqual(gate.verify_linkage(path, sha)['classesChecked'], 1)
        with self.assertRaisesRegex(ValueError, 'another JAR'):
            gate.verify_linkage(path, '0' * 64)
        failed = self.root / 'failed.json'
        failed.write_text(json.dumps(dict(report, passed=False, unresolved=[{'owner': 'x'}])), encoding='utf-8')
        with self.assertRaisesRegex(ValueError, 'did not pass'):
            gate.verify_linkage(failed, sha)
        dependency.write_bytes(b'changed')
        with self.assertRaisesRegex(ValueError, 'classpath entry changed'):
            gate.verify_linkage(path, sha)

    def test_generated_resources_must_be_packaged_into_the_test_mod(self):
        project = self.root / 'project'
        generated = project / 'src/generated/resources/data/testmod/recipe/a.json'
        generated.parent.mkdir(parents=True)
        generated.write_text('{"a":1}', encoding='utf-8')
        sha = hashlib.sha256(generated.read_bytes()).hexdigest()
        log = self.root / 'datagen.log'
        log.write_text('ok', encoding='utf-8')
        evidence = self.root / 'datagen.json'
        evidence.write_text(json.dumps(dict(candidate=str(project), passed=True, runtimeWarnErrorFatalCount=0, runtimeLog=str(log),
                                            runtimeLogSha256=hashlib.sha256(b'ok').hexdigest(), generatedJsonCount=1,
                                            files={'data/testmod/recipe/a.json': sha})), encoding='utf-8')
        good = self.jar('test.jar', {'data/testmod/recipe/a.json': '{"a":1}'})
        self.assertTrue(gate.verify_datagen(evidence, project.resolve(), good)['applicable'])
        stale = self.jar('stale.jar', {'data/testmod/recipe/a.json': '{"a":2}'})
        with self.assertRaisesRegex(ValueError, 'not bound'):
            gate.verify_datagen(evidence, project.resolve(), stale)

    def test_not_applicable_data_run_is_re_derived(self):
        import importlib.util
        spec = importlib.util.spec_from_file_location('datagen_applicability', gate.audit.DATAGEN_APPLICABILITY)
        applicability = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(applicability)
        build = "neoForge { runs { data { data()\n programArguments.addAll '--output', file('src/generated/resources/').getAbsolutePath() } } }\n"
        trees = {}
        for name in ('project', 'input'):
            root = self.root / name
            (root / 'src/main/java/lib').mkdir(parents=True)
            (root / 'src/main/java/lib/Lib.java').write_text('package lib; public class Lib {}', encoding='utf-8')
            (root / 'build.gradle').write_text(build, encoding='utf-8')
            trees[name] = root.resolve()
        log = self.root / 'latest.log'
        log.write_text('[main/INFO] [net.minecraft.data.DataGenerator/]: All providers took: 0 ms\n', encoding='utf-8')
        session = self.root / 'session.json'
        session.write_text(json.dumps(dict(passed=True)), encoding='utf-8')
        proof = self.root / 'proof.json'
        proof.write_text(json.dumps(applicability.prove(trees['project'], trees['input'], '', log.as_posix()), indent=2), encoding='utf-8')
        sha = lambda p: hashlib.sha256(Path(p).read_bytes()).hexdigest()  # noqa: E731
        evidence = self.root / 'datagen.json'
        evidence.write_text(json.dumps(dict(
            candidate=str(trees['project']), passed=True, applicable=False, dataRuns=['data'], generatedJsonCount=0, files={},
            buildFile=dict(path=str(trees['project'] / 'build.gradle'), sha256=sha(trees['project'] / 'build.gradle')),
            notApplicable=dict(rule=applicability.RULE, proof=dict(path=str(proof), sha256=sha(proof))),
            receipt=str(session), runtimeLog=log.as_posix(), runtimeLogSha256=sha(log), runtimeWarnErrorFatalCount=0)),
            encoding='utf-8')
        test_mod = self.jar('test.jar', {'META-INF/neoforge.mods.toml': TOML.format('testmod')})
        result = gate.verify_datagen(evidence, trees['project'], test_mod, trees['input'])
        self.assertFalse(result['applicable'])
        self.assertEqual(result['notApplicable']['rule'], 'modporter.datagen-not-applicable.v1')
        with self.assertRaisesRegex(ValueError, 'needs the 1.21.1 input'):
            gate.verify_datagen(evidence, trees['project'], test_mod)
        # 1.21.1 generated output appearing after the proof: it no longer re-derives.
        (trees['input'] / 'src/generated/resources/data/lib').mkdir(parents=True)
        (trees['input'] / 'src/generated/resources/data/lib/a.json').write_text('{}', encoding='utf-8')
        with self.assertRaisesRegex(ValueError, 'does not re-derive'):
            gate.verify_datagen(evidence, trees['project'], test_mod, trees['input'])

    def test_replicated_datagen_helpers_are_judged_by_the_1_21_1_data_run(self):
        import importlib.util
        spec = importlib.util.spec_from_file_location('datagen_equivalence', gate.audit.DATAGEN_EQUIVALENCE)
        equivalence = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(equivalence)
        sha = lambda p: hashlib.sha256(Path(p).read_bytes()).hexdigest()  # noqa: E731
        project, source = self.root / 'project', self.root / 'input'
        helper = project / 'src/main/java/com/modporter/generated/lib/v2612/datagen/LegacyRecipeHelpers.java'
        helper.parent.mkdir(parents=True)
        helper.write_text('class LegacyRecipeHelpers {}', encoding='utf-8')
        self.assertEqual(gate.audit.datagen_replicas(project), ['src/main/java/com/modporter/generated/lib/v2612/datagen/LegacyRecipeHelpers.java'])
        (source / 'src').mkdir(parents=True)
        (source / 'src/A.java').write_text('class A {}', encoding='utf-8')
        baseline = self.root / 'baseline/data/testmod/recipe/a.json'
        baseline.parent.mkdir(parents=True)
        baseline.write_text(json.dumps({'type': 'minecraft:smelting', 'ingredient': {'item': 'minecraft:egg'},
                                        'result': {'count': 1, 'id': 'minecraft:cake'}}), encoding='utf-8')
        record = self.root / 'record.json'
        record.write_text(json.dumps(dict(schema=equivalence.BASELINE_SCHEMA, root=str(self.root / 'baseline'),
                                          files={'data/testmod/recipe/a.json': sha(baseline)},
                                          input=dict(treeDigest=equivalence.tree_digest(source), fileCount=1))), encoding='utf-8')
        generated = project / 'src/generated/resources/data/testmod/recipe/a.json'
        generated.parent.mkdir(parents=True)
        generated.write_text(json.dumps({'type': 'minecraft:smelting', 'ingredient': 'minecraft:egg', 'result': {'id': 'minecraft:cake'}}),
                             encoding='utf-8')
        report = self.root / 'equivalence.json'
        report.write_text(json.dumps(equivalence.run(record, project / 'src/generated/resources', equivalence.tree_digest(source))),
                          encoding='utf-8')
        datagen = dict(files={'data/testmod/recipe/a.json': sha(generated)})
        result = gate.audit.verify_datagen_equivalence(report, project, source, datagen)
        self.assertEqual(result['comparedCount'], 1)
        with self.assertRaisesRegex(ValueError, "not the data run's output"):
            gate.audit.verify_datagen_equivalence(report, project, source, dict(files={}))
        (source / 'src/B.java').write_text('class B {}', encoding='utf-8')
        with self.assertRaisesRegex(ValueError, 'another 1.21.1 input'):
            gate.audit.verify_datagen_equivalence(report, project, source, datagen)


if __name__ == '__main__':
    unittest.main()
