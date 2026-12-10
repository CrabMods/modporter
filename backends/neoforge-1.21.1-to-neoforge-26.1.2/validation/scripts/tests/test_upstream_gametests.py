"""The expected upstream GameTests follow the 1.21.1 discovery and naming rules over the project's own GameTest run."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
ENUMERATOR = ROOT / 'scripts' / 'upstream_gametests.py'

EXAMPLE = '''package example;
public final class Example { public static final String MODID = "example"; }
'''
# The same holder shapes as the porter's Neo2612GameTestContractsTest fixture: both sides must agree.
TESTS = '''package example.gametest;
import example.Example;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
@GameTestHolder(Example.MODID)
@PrefixGameTestTemplate(false)
public final class ExampleGameTests {
    private static final String EMPTY = "empty";
    // @GameTest(template = "commented") must not count
    private ExampleGameTests() {}
    @GameTest(template = EMPTY, timeoutTicks = 40)
    public static void Places_Thing(GameTestHelper helper) { helper.succeed(); }
    @GameTest(template = "light_" + EMPTY, batch = "bath_light", timeoutTicks = 2000, setupTicks = 5L, required = false)
    public static void light(GameTestHelper helper) { throw new GameTestAssertException("@GameTest in a string"); }
    @PrefixGameTestTemplate
    @net.minecraft.gametest.framework.GameTest(batch = "defaultBatch", rotationSteps = 1)
    public static void prefixed(GameTestHelper helper) throws Exception { }
    @GameTest(template = EMPTY)
    public static void asserts(GameTestHelper h) { }
}
'''
INSTANCE = '''package example.gametest;
import net.minecraft.gametest.framework.*;
import net.neoforged.neoforge.gametest.*;
@GameTestHolder("other")
@PrefixGameTestTemplate(false)
public class InstanceTests {
    @GameTest(templateNamespace = "example", template = "empty", manualOnly = true, skyAccess = true)
    public void runs(GameTestHelper helper) { helper.succeed(); }
}
'''
DEFAULT_PREFIX = '''package example.gametest;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
@GameTestHolder("bucket")
public class BucketTests {
    @GameTest public static void Fills(GameTestHelper helper) { }
}
'''

# The project's own GameTest run: loads every declared mod (ModDevGradle), every namespace enabled.
BUILD = """plugins { id 'net.neoforged.moddev' version '2.0.140' }
neoForge {
    runs {
        gameTestServer { type = "gameTestServer" }
    }
    mods {
        example { sourceSet(sourceSets.main) }
        bucket { sourceSet(sourceSets.bucketTest) }
    }
}
"""
# ForgeGradle: mods per run (configureEach), the namespace only in the gameTestServer run, a second dev mod added
# to that run outside the runs block (the shape of the pinned HotBath build).
FORGE_BUILD = """plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
minecraft {
    runs {
        configureEach {
            property 'forge.logging.console.level', 'debug'
            mods { "${mod_id}" { source sourceSets.main } }
        }
        server { property 'forge.enabledGameTestNamespaces', 'unrelated' }
        gameTestServer {
            // Comma-separated list of namespaces to load gametests from. Empty = all namespaces.
            property 'forge.enabledGameTestNamespaces', mod_id
        }
    }
}
minecraft.runs.gameTestServer {
    mods { bucket_tests { source sourceSets.bucketTest } }
}
"""
FORGE_HOLDER = DEFAULT_PREFIX.replace('net.neoforged.neoforge.gametest.GameTestHolder', 'net.minecraftforge.gametest.GameTestHolder')
FORGE_TESTS = TESTS.replace('net.neoforged.neoforge.gametest.', 'net.minecraftforge.gametest.')
KOTLIN_BUILD = """plugins { id("net.neoforged.moddev") }
neoForge {
    runs {
        register("client") { client() }
        register("gameTestServer") {
            type = "gameTestServer"
            systemProperty("neoforge.enabledGameTestNamespaces", "example")
        }
    }
    mods { register("example") { sourceSet(sourceSets["main"]) } }
}
"""


class UpstreamGameTestEnumerationTests(unittest.TestCase):
    def enumerate(self, files, extra_args=()):
        with tempfile.TemporaryDirectory(prefix='modporter-upstream-gametests-') as directory:
            root = Path(directory) / 'input'
            for name, text in files.items():
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(text, encoding='utf-8')
            output = Path(directory) / 'expected.json'
            result = subprocess.run([sys.executable, '-B', '-I', str(ENUMERATOR), str(root), str(output),
                                     *[str(a).replace('ROOT', str(Path(directory))) for a in extra_args]],
                                    capture_output=True, text=True,
                                    creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
            document = json.loads(output.read_text(encoding='utf-8'))
            self.assertEqual(result.returncode, 2 if document['refused'] else 0, result.stderr)
            return document

    def base(self, tests=TESTS):
        return {'build.gradle': BUILD, 'src/main/java/example/Example.java': EXAMPLE,
                'src/main/java/example/gametest/ExampleGameTests.java': tests,
                'src/main/java/example/gametest/InstanceTests.java': INSTANCE}

    def test_names_and_templates_follow_1_21_1_registry_rules(self):
        document = self.enumerate(self.base())
        self.assertFalse(document['refused'], document['reasons'])
        self.assertEqual([(t['id'], t['structure'], t['required'], t['timeoutTicks']) for t in document['tests']], [
            ('example:asserts', 'example:empty', True, 100),
            ('example:examplegametests.prefixed', 'example:examplegametests.prefixed', True, 100),
            ('example:light', 'example:light_empty', False, 2000),
            ('example:places_thing', 'example:empty', True, 40),
        ])
        self.assertEqual([t['id'] for t in document['manualOnlyTests']], ['example:runs'])

    def test_default_prefix_and_other_source_sets(self):
        document = self.enumerate({'build.gradle': BUILD, 'src/bucketTest/java/example/gametest/BucketTests.java': DEFAULT_PREFIX})
        self.assertEqual([(t['id'], t['structure']) for t in document['tests']],
                         [('bucket:buckettests.fills', 'bucket:buckettests.fills')])
        self.assertEqual(document['sourceSets'], ['src/bucketTest'])

    def test_int_products_use_source_constants_and_refuse_overflow(self):
        authored = TESTS.replace('private static final String EMPTY',
                                 'private static final int TICKS_PER_SECOND = 20; private static final String EMPTY')
        product = authored.replace('timeoutTicks = 40', 'timeoutTicks = 2 * TICKS_PER_SECOND')
        result = self.enumerate(self.base(product))
        self.assertFalse(result['refused'], result['reasons'])
        self.assertEqual(next(t['timeoutTicks'] for t in result['tests'] if t['id'] == 'example:places_thing'), 40)
        imported = TESTS.replace('import example.Example;', 'import example.Example; import static example.Clock.TICKS;')
        imported = imported.replace('timeoutTicks = 40', 'timeoutTicks = 2 * TICKS')
        files = self.base(imported)
        files['src/main/java/example/Clock.java'] = 'package example; class Clock { public static final int TICKS = 20; }'
        result = self.enumerate(files)
        self.assertFalse(result['refused'], result['reasons'])
        self.assertEqual(next(t['timeoutTicks'] for t in result['tests'] if t['id'] == 'example:places_thing'), 40)
        overflow = authored.replace('timeoutTicks = 40', 'timeoutTicks = 2000000000 * 2')
        result = self.enumerate(self.base(overflow))
        self.assertTrue(result['refused'], result)
        self.assertIn('overflows int', ' '.join(result['reasons']))

    def test_java_decimal_literals_with_underscores_preserve_exact_test_inventory(self):
        for expression in ('24_000', '24__000', '(24_0_00)', '2 * 12_000'):
            with self.subTest(expression=expression):
                authored = TESTS.replace('timeoutTicks = 40', f'timeoutTicks = {expression}')
                result = self.enumerate(self.base(authored))
                self.assertFalse(result['refused'], result['reasons'])
                self.assertEqual([(t['id'], t['required'], t['timeoutTicks']) for t in result['tests']], [
                    ('example:asserts', True, 100),
                    ('example:examplegametests.prefixed', True, 100),
                    ('example:light', False, 2000),
                    ('example:places_thing', True, 24000),
                ])
                self.assertEqual([t['id'] for t in result['manualOnlyTests']], ['example:runs'])

    def test_separator_tokens_outside_decimal_grammar_fail_closed(self):
        for expression in ('_24_000', '24_000_', '24_000_L', '24_ 000', '24_.0',
                           '0_24000', '02_4000', '0x24_000', '２４_０００'):
            with self.subTest(expression=expression):
                authored = TESTS.replace('timeoutTicks = 40', f'timeoutTicks = {expression}')
                result = self.enumerate(self.base(authored))
                self.assertTrue(result['refused'], result)
                self.assertNotIn('example:places_thing', [t['id'] for t in result['tests']])
                self.assertIn('constant', ' '.join(result['reasons']))

    def test_runtime_computed_or_unbound_tests_are_refused(self):
        variants = {
            'generator': TESTS.replace('private ExampleGameTests() {}',
                                       '@net.minecraft.gametest.framework.GameTestGenerator static java.util.Collection<?> g() { return null; }'),
            'outside-holder': TESTS.replace('@GameTestHolder(Example.MODID)', ''),
            'event': TESTS + 'class Listener { void on(net.neoforged.neoforge.event.RegisterGameTestsEvent e) { e.register(ExampleGameTests.class); } }',
            'attempts': TESTS.replace('timeoutTicks = 40)', 'timeoutTicks = 40, attempts = 2)'),
            'library-constant': TESTS.replace('template = EMPTY, timeoutTicks', 'template = java.io.File.separator, timeoutTicks'),
            'duplicate': TESTS.replace('void asserts', 'void LIGHT'),
        }
        for name, text in variants.items():
            with self.subTest(name):
                document = self.enumerate(self.base(text))
                self.assertTrue(document['refused'], name)
                self.assertEqual(document['tests'], [])

    def test_data_driven_test_instances_are_refused(self):
        files = self.base()
        files['src/main/resources/data/example/test_instance/a.json'] = '{"type": "minecraft:function"}'
        self.assertTrue(self.enumerate(files)['refused'])

    def test_no_upstream_tests(self):
        document = self.enumerate({'src/main/java/example/Example.java': EXAMPLE})
        self.assertFalse(document['refused'])
        self.assertEqual(document['tests'], [])
        self.assertIsNone(document['runConfiguration'])

    def forge_tree(self, build=FORGE_BUILD):
        return {'build.gradle': build, 'gradle.properties': 'mod_id=example\n',
                'src/main/java/example/Example.java': EXAMPLE,
                'src/main/java/example/gametest/ExampleGameTests.java': FORGE_TESTS,
                'src/bucketTest/java/example/gametest/BucketTests.java': FORGE_HOLDER,
                # Not a mod of the run: its tests and even its refusals do not count.
                'src/extra/java/example/gametest/Loose.java': TESTS.replace('@GameTestHolder(Example.MODID)', '')}

    def test_the_gametest_run_decides_loaded_source_sets_and_namespaces(self):
        document = self.enumerate(self.forge_tree())
        self.assertFalse(document['refused'], document['reasons'])
        configuration = document['runConfiguration']
        self.assertEqual((configuration['platform'], configuration['namespaceProperty'], configuration['enabledNamespaces'],
                          configuration['loadedSourceSets']),
                         ('forge', 'forge.enabledGameTestNamespaces', ['example'], ['bucketTest', 'main']))
        self.assertEqual([t['id'] for t in document['tests']],
                         ['example:asserts', 'example:examplegametests.prefixed', 'example:light', 'example:places_thing'])
        self.assertEqual([(t['id'], t['excludedBecause']) for t in document['excludedTests']],
                         [('bucket:buckettests.fills', 'namespace bucket is not in forge.enabledGameTestNamespaces')])
        self.assertTrue(document['ignoredReasonsOutsideTheRun'])
        self.assertEqual(document['requiredSourceSets'], ['src/bucketTest', 'src/main'])
        kotlin = self.enumerate({'build.gradle.kts': KOTLIN_BUILD, 'src/main/java/example/Example.java': EXAMPLE,
                                 'src/main/java/example/gametest/ExampleGameTests.java': TESTS,
                                 'src/main/java/example/gametest/InstanceTests.java': INSTANCE})
        self.assertFalse(kotlin['refused'], kotlin['reasons'])
        self.assertEqual(len(kotlin['tests']), 4)
        # The filter reads the template namespace (templateNamespace before the holder value), so other holds an example test.
        self.assertEqual([t['id'] for t in kotlin['manualOnlyTests']], ['example:runs'])

    def test_moddevgradle_loaded_mods_and_conditions(self):
        guarded = BUILD.replace('}\n"""', '').rstrip() + """
runs.configureEach { run -> if (run.name != 'gameTestServer') run.loadedMods.set(neoForge.mods.matching { it.name != 'bucket' }) }
"""
        files = {'build.gradle': guarded, 'src/main/java/example/Example.java': EXAMPLE,
                 'src/bucketTest/java/example/gametest/BucketTests.java': DEFAULT_PREFIX}
        self.assertEqual([t['id'] for t in self.enumerate(files)['tests']], ['bucket:buckettests.fills'])
        files['build.gradle'] = guarded.replace("run.name != 'gameTestServer'", "run.name == 'gameTestServer'")
        self.assertIn('loadedMods', ' '.join(self.enumerate(files)['reasons']))
        conditional = BUILD.replace('bucket { sourceSet(sourceSets.bucketTest) }',
                                    'if (ponderInWorkspace) { bucket { sourceSet(project(":other").sourceSets.main) } }')
        conditional = 'boolean ponderInWorkspace = rootProject.hasProperty("workspace.ponder")\n' + conditional
        files = {'build.gradle': conditional, 'src/main/java/example/Example.java': EXAMPLE,
                 'src/main/java/example/gametest/ExampleGameTests.java': TESTS}
        self.assertEqual(len(self.enumerate(files)['tests']), 4)
        files['gradle.properties'] = 'workspace.ponder=true\n'
        self.assertIn('another Gradle project', ' '.join(self.enumerate(files)['reasons']))
        files.pop('gradle.properties')
        files['build.gradle'] = conditional.replace('if (ponderInWorkspace)', 'if (System.getenv("X") != null)')
        self.assertIn('cannot evaluate the condition', ' '.join(self.enumerate(files)['reasons']))

    def test_unevaluable_run_configurations_are_refused(self):
        variants = {
            'no-run': FORGE_BUILD.replace('gameTestServer {', 'gameTestServerX {').replace('runs.gameTestServer', 'runs.gameTestServerX'),
            'computed-namespace': FORGE_BUILD.replace("property 'forge.enabledGameTestNamespaces', mod_id",
                                                      "property 'forge.enabledGameTestNamespaces', computeNamespaces()"),
            'undefined-property': FORGE_BUILD.replace("'forge.enabledGameTestNamespaces', mod_id", "'forge.enabledGameTestNamespaces', other_id"),
            'jvm-argument': FORGE_BUILD + "tasks.withType(JavaExec) { jvmArgs '-Dforge.enabledGameTestNamespaces=x' }\n",
            'no-mods': FORGE_BUILD.replace('mods { "${mod_id}" { source sourceSets.main } }', '').replace(
                'mods { bucket_tests { source sourceSets.bucketTest } }', ''),
            'no-plugin': FORGE_BUILD.replace("id 'net.minecraftforge.gradle' version '[6.0,6.2)'", "id 'java'").replace('minecraft {', 'other {'),
        }
        for name, build in variants.items():
            with self.subTest(name):
                document = self.enumerate(self.forge_tree(build))
                self.assertTrue(document['refused'], name)
                self.assertEqual(document['tests'], [])

    def test_test_command_lookup_mixins_are_exempt_with_their_proof(self):
        mixin = '''package example.mixin;
import net.minecraft.gametest.framework.GameTestRegistry;
import net.minecraft.gametest.framework.TestCommand;
import net.minecraft.gametest.framework.TestFunction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
@Mixin(TestCommand.class)
public class TestCommandMixin {
    @Redirect(method = "runTest(Lnet/minecraft/server/level/ServerLevel;)V",
              at = @At(value = "INVOKE", target = "Lnet/minecraft/gametest/framework/GameTestRegistry;getTestFunction(Ljava/lang/String;)Lnet/minecraft/gametest/framework/TestFunction;"))
    private static TestFunction lookup(String name) { return GameTestRegistry.getTestFunction(name); }
}
'''
        files = {**self.base(), 'src/main/java/example/mixin/TestCommandMixin.java': mixin}
        document = self.enumerate(files)
        self.assertFalse(document['refused'], document['reasons'])
        self.assertEqual(len(document['tests']), 4)
        self.assertEqual([(e['file'], e['target'], e['registryCalls']) for e in document['exemptions']],
                         [('src/main/java/example/mixin/TestCommandMixin.java', 'net.minecraft.gametest.framework.TestCommand',
                           ['getTestFunction'])])
        self.assertTrue(document['exemptions'][0]['evidence'])
        variants = {
            'registers': mixin.replace('return GameTestRegistry.getTestFunction(name);',
                                       'GameTestRegistry.register(null); return null;'),
            'other-target': mixin.replace('@Mixin(TestCommand.class)', '@Mixin(net.minecraft.gametest.framework.GameTestServer.class)'),
            'two-targets': mixin.replace('@Mixin(TestCommand.class)', '@Mixin({TestCommand.class, example.Example.class})'),
            'generator': mixin.replace('private static TestFunction lookup',
                                       '@net.minecraft.gametest.framework.GameTestGenerator static java.util.List<?> g() { return null; }\n    private static TestFunction lookup'),
        }
        for name, text in variants.items():
            with self.subTest(name):
                document = self.enumerate({**self.base(), 'src/main/java/example/mixin/TestCommandMixin.java': text})
                self.assertTrue(document['refused'], name)
                self.assertEqual(document['exemptions'], [])

    def test_accepted_run_cross_check(self):
        log = '[main/INFO] Enabled Gametest Namespaces: [example]\n[Server thread/INFO] All {0} required tests passed :)\n'
        files = self.forge_tree()
        files['../accepted.log'] = log.format(4)
        document = self.enumerate(files, ['--accepted-log', 'ROOT/accepted.log'])
        self.assertTrue(document['acceptedRun']['matches'], document['reasons'])
        files['../accepted.log'] = log.format(5)
        self.assertIn('the accepted run passed 5', ' '.join(self.enumerate(files, ['--accepted-log', 'ROOT/accepted.log'])['reasons']))
        # The accepted converted tree may add tests in files the original does not have (a conversion harness)...
        accepted = {'../accepted/' + name: text for name, text in self.forge_tree().items()}
        accepted['../accepted/src/main/java/example/harness/Smoke.java'] = FORGE_HOLDER.replace(
            'package example.gametest;', 'package example.harness;').replace('"bucket"', '"example"').replace('BucketTests', 'Smoke')
        files = {**self.forge_tree(), **accepted, '../accepted.log': log.format(5)}
        document = self.enumerate(files, ['--accepted-log', 'ROOT/accepted.log', '--accepted-source-root', 'ROOT/accepted'])
        self.assertFalse(document['refused'], document['reasons'])
        self.assertEqual([t['id'] for t in document['acceptedRun']['conversionAddedTests']], ['example:smoke.fills'])
        self.assertEqual(len(document['tests']), 4)
        # ...but an upstream test the derivation drops is refused.
        files = {**self.forge_tree(), **{k: v for k, v in accepted.items() if 'harness' not in k}, '../accepted.log': log.format(5)}
        files['../accepted/build.gradle'] = FORGE_BUILD.replace("property 'forge.enabledGameTestNamespaces', mod_id",
                                                                "property 'forge.enabledGameTestNamespaces', 'example,bucket'")
        files['../accepted.log'] = log.format(5).replace('[example]', '[example, bucket]')
        document = self.enumerate(files, ['--accepted-log', 'ROOT/accepted.log', '--accepted-source-root', 'ROOT/accepted'])
        self.assertIn('upstream tests this derivation drops', ' '.join(document['reasons']))


if __name__ == '__main__':
    unittest.main()
