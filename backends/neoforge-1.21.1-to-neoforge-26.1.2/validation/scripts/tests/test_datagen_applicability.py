"""A declared data run is not applicable only with the static and dynamic proof of modporter.datagen-not-applicable.v1."""
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import datagen_applicability as applicability  # noqa: E402

BUILD = """plugins { id 'net.neoforged.moddev' version '1.0.7' }
neoForge {
    runs {
        data {
            data()
            programArguments.addAll '--mod', project.mod_id, '--all', '--output', file('src/generated/resources/').getAbsolutePath(), '--existing', file('src/main/resources/').getAbsolutePath()
        }
    }
}
sourceSets.main.resources { srcDir 'src/generated/resources' }
"""
MOD = 'package example;\n@Mod("example")\npublic class Example {\n    public Example(IEventBus bus) { bus.addListener(this::setup); }\n}\n'
LOG = ('[main/INFO] [net.neoforged.neoforge.data.loading.DatagenModLoader/]: Initializing Data Gatherer for mods [example]\n'
       '[main/INFO] [net.minecraft.data.DataGenerator/]: All providers took: 0 ms\n'
       '[main/INFO] [net.minecraft.data.HashCache/]: Caching: total files: 0, old count: 0, new count: 0, removed stale: 0, written: 0\n')


class DatagenApplicabilityTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix='modporter-datagen-applicability-')
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)

    def tree(self, name, files):
        root = self.root / name
        for relative, text in files.items():
            path = root / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding='utf-8')
        return root

    def projects(self, candidate=None, original=None, log=LOG, *, allow_retained=False):
        base = {'build.gradle': BUILD, 'src/main/java/example/Example.java': MOD}
        candidate_root = self.tree('candidate', {**base, **(candidate or {})})
        input_root = self.tree('input', {**base, **(original or {})})
        log_path = self.root / 'latest.log'
        log_path.write_text(log, encoding='utf-8')
        return applicability.prove(candidate_root, input_root, '', log_path, allow_retained=allow_retained)

    def test_template_data_run_without_listener_or_output_is_not_applicable(self):
        proof = self.projects(candidate={'build/tmp/Gen.java': 'GatherDataEvent', '.modporter/sdk/G.java': 'GatherDataEvent'},
                              original={'src/generated/resources/.cache/cache': 'x'})
        self.assertTrue(proof['proven'], proof['reasons'])
        self.assertEqual(proof['rule'], 'modporter.datagen-not-applicable.v1')
        self.assertEqual(proof['candidate']['scannedFileCount'], 1)
        roots = proof['input']['generatedOutput']['outputRoots']
        self.assertEqual([r['path'] for r in roots], ['src/generated', 'src/generated/resources'])
        self.assertEqual(proof['dataRun']['providersStarted'], [])

    def test_every_listener_shape_names_the_event(self):
        shapes = {
            'subscriber': '@EventBusSubscriber\nclass D { @SubscribeEvent static void gather(GatherDataEvent e) {} }',
            'method reference': 'class D { D(IEventBus b) { b.addListener(D::gather); } static void gather(net.neoforged.neoforge.data.event.GatherDataEvent e) {} }',
            'class literal': 'class D { D(IEventBus b) { b.addListener(GatherDataEvent.Client.class, e -> {}); } }',
            'reflection': 'class D { Object c = Class.forName("net.neoforged.neoforge.data.event.GatherDataEvent"); }',
        }
        for label, text in shapes.items():
            with self.subTest(label):
                self.root = Path(tempfile.mkdtemp(prefix='shape-', dir=self.root))
                proof = self.projects(original={'src/main/java/example/data/D.java': text})
                self.assertFalse(proof['proven'])
                self.assertIn('1.21.1 input names GatherDataEvent', proof['reasons'][0])
        self.root = Path(tempfile.mkdtemp(prefix='kotlin-', dir=self.root))
        proof = self.projects(candidate={'src/main/kotlin/example/D.kt': 'bus.addListener<GatherDataEvent> { }'})
        self.assertFalse(proof['proven'])
        # A Java package named build is source, not a Gradle output directory.
        self.root = Path(tempfile.mkdtemp(prefix='package-', dir=self.root))
        proof = self.projects(candidate={'src/main/java/example/build/D.java': 'void on(GatherDataEvent e) {}'})
        self.assertFalse(proof['proven'])

    def test_generated_input_output_refuses(self):
        proof = self.projects(original={'src/generated/resources/data/example/recipe/a.json': '{}'})
        self.assertFalse(proof['proven'])
        self.assertIn('has generated output under src/generated', proof['reasons'][0])

    def test_retained_datagen_requires_complete_unchanged_fallbacks_and_no_provider(self):
        name = 'data/example/enchantment/sample.json'
        retained = f'{applicability.RETAINED_ROOT}/{name}'
        generated = f'{applicability.GENERATED_ROOT}/{name}'
        proof = self.projects(candidate={retained: '{}'}, original={generated: '{}'}, allow_retained=True)
        self.assertTrue(proof['proven'], proof['reasons'])
        self.assertEqual(proof['rule'], applicability.RETAINED_RULE)
        self.assertEqual(list(proof['retainedInput']['files']), [name])

        input_root, candidate_root = self.root / 'input', self.root / 'candidate'
        log = self.root / 'latest.log'
        (candidate_root / retained).write_text('{ }', encoding='utf-8')
        self.assertFalse(applicability.prove(candidate_root, input_root, '', log, allow_retained=True)['proven'])
        (candidate_root / retained).write_text('{}', encoding='utf-8')
        (input_root / generated).with_name('another.json').write_text('{}', encoding='utf-8')
        self.assertFalse(applicability.prove(candidate_root, input_root, '', log, allow_retained=True)['proven'])
        self.assertFalse(applicability.prove(candidate_root, input_root, '', log, allow_retained=False)['proven'])

    def test_literal_output_roots_are_checked_and_non_literal_ones_refused(self):
        other = BUILD.replace("file('src/generated/resources/')", "file('generated-data/')")
        proof = self.projects(original={'build.gradle': other, 'generated-data/assets/example/lang/en_us.json': '{}'})
        self.assertFalse(proof['proven'])
        self.assertIn('generated-data', ' '.join(proof['reasons']))
        computed = BUILD.replace("file('src/generated/resources/')", 'outputDir')
        proof = self.projects(original={'build.gradle': computed})
        self.assertFalse(proof['proven'])
        self.assertIn('not one plain relative path literal', proof['reasons'][0])

    def test_output_roots_the_input_could_not_carry_refuse(self):
        for files in ({'.gitignore': 'build\nsrc/generated/\n'}, {'.gitignore': '**/generated'}, {'.gitignore': '*.json'},
                      {'src/.gitignore': 'generated'}, {'.gitattributes': 'src/generated/** export-ignore'}):
            with self.subTest(files):
                self.root = Path(tempfile.mkdtemp(prefix='ignored-', dir=self.root))
                proof = self.projects(original=files)
                self.assertFalse(proof['proven'])
                self.assertIn('could not carry', ' '.join(proof['reasons']))
        self.root = Path(tempfile.mkdtemp(prefix='kept-', dir=self.root))
        proof = self.projects(original={'.gitignore': 'build\n.gradle\nrun\n*.launch\nout\n',
                                        '.gitattributes': 'src/generated/**/*.json text eol=lf\n'})
        self.assertTrue(proof['proven'], proof['reasons'])

    def test_data_run_log_must_show_no_provider(self):
        started = LOG.replace('[main/INFO] [net.minecraft.data.DataGenerator/]: All',
                              '[main/INFO] [net.minecraft.data.DataGenerator/]: Starting provider: Recipes\n'
                              '[main/INFO] [net.minecraft.data.DataGenerator/]: All')
        self.assertFalse(self.projects(log=started)['proven'])
        self.root = Path(tempfile.mkdtemp(prefix='unfinished-', dir=self.root))
        self.assertFalse(self.projects(log=LOG.splitlines()[0] + '\n')['proven'])

    def test_command_line_exit_codes(self):
        self.projects()
        script = Path(applicability.__file__)
        arguments = [sys.executable, '-B', '-I', str(script), '--candidate', str(self.root / 'candidate'), '--input',
                     str(self.root / 'input'), '--runtime-log', str(self.root / 'latest.log')]
        proven = subprocess.run(arguments + ['--output', str(self.root / 'proof.json')], capture_output=True, text=True)
        self.assertEqual(proven.returncode, 0, proven.stderr)
        (self.root / 'input/src/generated/resources/data/example/a.json').parent.mkdir(parents=True)
        (self.root / 'input/src/generated/resources/data/example/a.json').write_text('{}', encoding='utf-8')
        refused = subprocess.run(arguments + ['--output', str(self.root / 'refusal.json')], capture_output=True, text=True)
        self.assertEqual(refused.returncode, 2, refused.stderr)


if __name__ == '__main__':
    unittest.main()
