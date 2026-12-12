"""The data-run log audit allows a WARN line only through a pinned, attributed development-dependency condition."""
import copy
import hashlib
import importlib.util
import io
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

SCRIPT = Path(__file__).resolve().parents[1] / 'datagen_log_audit.py'
spec = importlib.util.spec_from_file_location('datagen_log_audit', SCRIPT)
audit = importlib.util.module_from_spec(spec)
spec.loader.exec_module(audit)

MESSAGE = 'Devdep found a fine match for a pipeline: EXAMPLE'
VALUE = f'/WARN] [Devdep/]: {MESSAGE}'
CLASS = 'org/example/devdep/Matcher.class'


def jar_bytes(entries):
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, 'w') as archive:
        for name, data in entries.items():
            archive.writestr(name, data)
    return buffer.getvalue()


DEPENDENCY_TOML = b'modLoader="javafml"\nloaderVersion="*"\nlicense="MIT"\n[[mods]]\nmodId="devdep"\nversion="1.0+mc26.1.2"\n'


class DatagenLogAuditTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix='modporter-datagen-log-audit-')
        self.root = Path(self.temporary.name)
        self.dependency = self.root / 'devdep.jar'
        self.dependency.write_bytes(jar_bytes({'META-INF/neoforge.mods.toml': DEPENDENCY_TOML,
                                               CLASS: b'\xca\xfe' + MESSAGE.encode() + b'Devdep'}))
        self.candidate = self.root / 'candidate'
        self.toml = self.candidate / 'src/main/resources/META-INF/neoforge.mods.toml'
        self.toml.parent.mkdir(parents=True)
        self.toml.write_text('modLoader="javafml"\nloaderVersion="[4,)"\nlicense="MIT"\n[[mods]]\nmodId="example"\n'
                             '[[dependencies.example]]\nmodId="neoforge"\ntype="required"\n', encoding='utf-8')
        self.condition = dict(
            id='datagen-dev-devdep-match', lanes=['datagen'], matchKind='suffix', value=VALUE, provenance='test fixture',
            reason='test', devDependency=dict(
                modId='devdep', coordinate='org.example:devdep:1.0', version='1.0+mc26.1.2',
                jarSha256=hashlib.sha256(self.dependency.read_bytes()).hexdigest(), logger='Devdep',
                jarEvidence=[dict(entry=CLASS, contains=MESSAGE)],
                targetLog=dict(path='S:/evidence/26.log', sha256='a' * 64, line=7),
                baseline1211=dict(kind='verbatim-log-line', log='S:/evidence/1211.log', logSha256='b' * 64, line=3,
                                  text=f'[00:00:00] [main/WARN] [Devdep/]: {MESSAGE}')))
        self.policy = dict(schemaVersion=3, context=dict(minecraftVersion='26.1.2', neoForgeVersion='26.1.2.126'),
                           conditions=[self.condition])

    def tearDown(self):
        self.temporary.cleanup()

    def write_policy(self, policy=None):
        path = self.root / 'known-log-conditions.json'
        path.write_text(json.dumps(policy or self.policy), encoding='utf-8')
        return path

    def log(self, *lines, loaded=True):
        listing = [
            '[00:00:00] [main/INFO] [net.neoforged.fml.loading.FMLLoader/]: Building game content classloader:',
            ' - example (composite(folder(S:/candidate/build/classes/java/main)))',
        ] + ([f' - devdep (jar({self.dependency.as_posix()}))'] if loaded else []) + [
            '[00:00:01] [main/INFO] [net.neoforged.fml.loading.FMLLoader/]: Built game content classloader in 5ms']
        path = self.root / 'latest.log'
        path.write_text('\n'.join(listing + list(lines)) + '\n', encoding='utf-8')
        return path

    def run_audit(self, *lines, loaded=True, policy=None):
        return audit.audit(self.candidate, '', self.log(*lines, loaded=loaded), self.write_policy(policy))

    def test_pinned_attributed_development_dependency_line_is_allowed(self):
        result = self.run_audit(f'[00:00:02] [modloading-worker-0/WARN] [Devdep/]: {MESSAGE}')
        self.assertTrue(result['passed'], result['findings'])
        self.assertEqual(result['allowedConditionCount'], 1)
        self.assertEqual(result['devDependencies'][0]['loadedFrom']['logLine'], 3)

    def test_unknown_warning_and_error_are_findings(self):
        result = self.run_audit('[00:00:02] [main/WARN] [example/]: candidate warning',
                                f'[00:00:03] [main/ERROR] [Devdep/]: {MESSAGE}')
        self.assertFalse(result['passed'])
        self.assertEqual([f['severity'] for f in result['findings']], ['warning', 'fatal'])
        self.assertEqual(result['allowedConditionCount'], 0)

    def test_platform_mixinextras_warning_requires_identical_jar_and_no_candidate_copy(self):
        external = self.root / 'mixinextras-neoforge-0.5.5.jar'
        external.write_bytes(jar_bytes({CLASS: b'\xca\xfe'}))
        platform = self.root / 'neoforge-26.1.2.126-universal.jar'
        nested = f'META-INF/jarjar/{external.name}'
        platform.write_bytes(jar_bytes({
            nested: external.read_bytes(),
            'META-INF/jarjar/metadata.json': json.dumps({'jars': [{
                'identifier': {'group': 'io.github.llamalad7', 'artifact': 'mixinextras-neoforge'},
                'path': nested,
            }]}),
        }))
        log = self.root / 'latest.log'
        log.write_text('\n'.join([
            '[00:00:00] [main/INFO] [net.neoforged.fml.loading.FMLLoader/]: Starting FancyModLoader version 11.0.15 (CLIENT in DEV)',
            '[00:00:01] [main/WARN] [net.neoforged.jarjar.selection.JarSelector/]: Attempted to select a dependency jar '
            f'for JarJar which was passed in as source: library:mixinextras.neoforge. Using jar({external.as_posix()})',
            '[00:00:02] [main/INFO] [net.neoforged.fml.loading.FMLLoader/]: Building game content classloader:',
            f' - neoforge (composite(filtered(jar({platform.as_posix()}))))',
            f' - mixinextras.neoforge (jar({external.as_posix()}))',
            '[00:00:03] [main/INFO] [net.neoforged.neoforge.data.loading.DatagenModLoader/]: Initializing Data Gatherer for mods [example]',
            '[00:00:04] [main/INFO] [net.neoforged.neoforge.common.NeoForgeMod/NEOFORGE-MOD]: NeoForge mod loading, version 26.1.2.126, for MC 26.1.2',
        ]), encoding='utf-8')
        policy = self.write_policy()
        result = audit.audit(self.candidate, '', log, policy)
        self.assertTrue(result['passed'], result['findings'])
        self.assertEqual(result['allowedConditions'][0]['evidence']['rule'], audit.PLATFORM_MIXINEXTRAS_RULE)
        candidate_jar = self.root / 'candidate.jar'
        candidate_jar.write_bytes(jar_bytes({'example.properties': b'x=y'}))
        self.assertTrue(audit.verify_not_shipped(result, [candidate_jar], policy)[0]['notShipped'])
        candidate_jar.write_bytes(jar_bytes({nested: external.read_bytes()}))
        with self.assertRaisesRegex(ValueError, 'ships classes'):
            audit.verify_not_shipped(result, [candidate_jar], policy)
        external.write_bytes(jar_bytes({CLASS: b'changed'}))
        self.assertFalse(audit.audit(self.candidate, '', log, policy)['passed'])

    def test_dependency_not_loaded_or_another_jar_is_refused(self):
        result = self.run_audit(f'[00:00:02] [main/WARN] [Devdep/]: {MESSAGE}', loaded=False)
        self.assertFalse(result['passed'])
        self.assertIn('did not load devdep', result['findings'][0]['refusedBecause'][0])
        policy = copy.deepcopy(self.policy)
        policy['conditions'][0]['devDependency']['jarSha256'] = 'c' * 64
        result = self.run_audit(f'[00:00:02] [main/WARN] [Devdep/]: {MESSAGE}', policy=policy)
        self.assertIn('not the pinned JAR', result['findings'][0]['refusedBecause'][0])

    def test_wrong_version_or_missing_evidence_is_refused(self):
        policy = copy.deepcopy(self.policy)
        policy['conditions'][0]['devDependency']['version'] = '1.0+mc1.21.1'
        policy['conditions'][0]['devDependency']['jarEvidence'] = [dict(entry=CLASS, contains='a string the jar lacks')]
        result = self.run_audit(f'[00:00:02] [main/WARN] [Devdep/]: {MESSAGE}', policy=policy)
        reasons = ' '.join(result['findings'][0]['refusedBecause'])
        self.assertIn('declares version', reasons)
        self.assertIn('jar evidence not found', reasons)

    def test_candidate_that_requires_the_dependency_is_refused(self):
        for declaration in ('type="required"', 'mandatory=true', ''):
            with self.subTest(declaration=declaration):
                self.toml.write_text('[[mods]]\nmodId="example"\n[[dependencies.example]]\nmodId="devdep"\n' + declaration + '\n',
                                     encoding='utf-8')
                result = self.run_audit(f'[00:00:02] [main/WARN] [Devdep/]: {MESSAGE}')
                self.assertFalse(result['passed'])
                self.assertIn('the candidate requires devdep', result['findings'][0]['refusedBecause'][-1])
        self.toml.write_text('[[mods]]\nmodId="example"\n[[dependencies.example]]\nmodId="devdep"\ntype="optional"\n',
                             encoding='utf-8')
        self.assertTrue(self.run_audit(f'[00:00:02] [main/WARN] [Devdep/]: {MESSAGE}')['passed'])

    def refused(self, mutate, message):
        policy = copy.deepcopy(self.policy)
        mutate(policy)
        with self.assertRaisesRegex(audit.PolicyError, message):
            audit.load_policy(self.write_policy(policy))

    def test_gradle_template_owner_keeps_required_dependencies_visible_to_the_audit(self):
        for mod_id, reason in [('devdep', 'the candidate requires devdep'),
                               ('${required_mod}', 'dependencies without a literal mod id')]:
            with self.subTest(mod_id=mod_id):
                self.toml.write_text('[[mods]]\nmodId="example"\n[[dependencies.${mod_id}]] # Gradle owner\n'
                                     f'modId="{mod_id}"\ntype="required"\n', encoding='utf-8')
                result = self.run_audit(f'[00:00:02] [main/WARN] [Devdep/]: {MESSAGE}')
                self.assertFalse(result['passed'])
                self.assertTrue(any(reason in text for text in result['findings'][0]['refusedBecause']))

    def test_policy_schema(self):
        audit.load_policy(self.write_policy())
        self.refused(lambda p: p.update(schemaVersion=2), 'Unsupported')
        self.refused(lambda p: p['conditions'][0].update(lanes=['datagen', 'server']), 'datagen lane only')
        self.refused(lambda p: p['conditions'][0].update(lanes=['nightly']), 'Invalid lanes')
        self.refused(lambda p: p['conditions'][0].pop('devDependency'), 'needs a devDependency')
        self.refused(lambda p: p['conditions'][0].update(lanes=['server']), 'datagen-only')
        self.refused(lambda p: p['conditions'][0].update(value=f'[Devdep/]: {MESSAGE}'), 'WARN level and the logger')
        self.refused(lambda p: p['conditions'][0].update(matchKind='regex', value='Devdep'), 'anchored')
        self.refused(lambda p: p['conditions'][0]['devDependency']['baseline1211'].update(text='[main/WARN] [Devdep/]: other'),
                     'does not match the condition verbatim')
        self.refused(lambda p: p['conditions'][0]['devDependency'].update(jarEvidence=[]), 'non-empty')
        self.refused(lambda p: p['conditions'][0]['devDependency'].update(coordinate='org.example:devdep:1.+'), 'exact')
        self.refused(lambda p: p['conditions'][0]['devDependency'].update(
            baseline1211=dict(kind='jar-code-path', coordinate='org.example:devdep:1.0', jarSha256='a' * 64,
                              jarEvidence=[dict(entry=CLASS, contains=MESSAGE)], note='same')), '1.21.1 build')

    def test_pinned_policy_file_is_valid(self):
        policy = audit.load_policy()
        datagen = [c for c in policy['conditions'] if 'datagen' in c['lanes']]
        self.assertTrue(datagen)
        self.assertTrue(all(c['lanes'] == ['datagen'] and c['matchKind'] == 'suffix' for c in datagen))

    def test_built_jar_must_not_provide_require_or_ship_the_dependency(self):
        result = self.run_audit(f'[00:00:02] [main/WARN] [Devdep/]: {MESSAGE}')
        policy = self.write_policy()
        clean = self.root / 'clean.jar'
        clean.write_bytes(jar_bytes({'META-INF/neoforge.mods.toml': b'[[mods]]\nmodId="example"\n', 'org/example/Mod.class': b'x'}))
        records = audit.verify_not_shipped(result, [clean], policy)
        self.assertTrue(records[0]['notShipped'])
        cases = {
            'ships classes': {CLASS: b'x'},
            'provides devdep': {'META-INF/neoforge.mods.toml': b'[[mods]]\nmodId="devdep"\n'},
            'requires devdep': {'META-INF/neoforge.mods.toml': b'[[mods]]\nmodId="example"\n[[dependencies.example]]\nmodId="devdep"\n'},
            'evidence string': {'org/example/Mod.class': MESSAGE.encode()},
            'provides devdep (META-INF/jarjar': {'META-INF/jarjar/devdep.jar': jar_bytes({'META-INF/neoforge.mods.toml': DEPENDENCY_TOML})},
        }
        for expected, entries in cases.items():
            with self.subTest(expected=expected):
                jar = self.root / 'bad.jar'
                jar.write_bytes(jar_bytes(entries))
                with self.assertRaises(ValueError) as caught:
                    audit.verify_not_shipped(result, [jar], policy)
                self.assertIn(expected.split(' (')[0].split()[0], str(caught.exception))


FML_START = '[main/INFO] [net.neoforged.fml.loading.FMLLoader/]: Starting FancyModLoader version 11.0.15 (CLIENT in DEV)'
NEO_LOADING = ('[modloading-worker-0/INFO] [net.neoforged.neoforge.common.NeoForgeMod/NEOFORGE-MOD]: NeoForge mod loading, '
               'version 26.1.2.126, for MC 26.1.2')
CONTROL_LINE = f'[main/WARN] [Devdep/]: {MESSAGE}'


class DatagenControlRunTests(unittest.TestCase):
    """Condition (c) by a control data run: verbatim in an empty-mod run with the same platform and dev JARs."""

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix='modporter-datagen-control-')
        self.root = Path(self.temporary.name)
        self.dependency = self.root / 'cache' / 'devdep.jar'
        self.dependency.parent.mkdir()
        self.dependency.write_bytes(jar_bytes({'META-INF/neoforge.mods.toml': DEPENDENCY_TOML,
                                               CLASS: b'\xca\xfe' + MESSAGE.encode() + b'Devdep'}))
        self.required = self.root / 'cache' / 'reqdep.jar'
        self.required.write_bytes(jar_bytes({'META-INF/neoforge.mods.toml': b'[[mods]]\nmodId="reqdep"\nversion="2"\n'}))
        self.universal = self.root / 'cache' / 'neoforge-26.1.2.126-universal.jar'
        self.universal.write_bytes(jar_bytes({'META-INF/neoforge.mods.toml': b'[[mods]]\nmodId="neoforge"\n'}))
        self.candidate = self.root / 'candidate'
        toml = self.candidate / 'src/main/resources/META-INF/neoforge.mods.toml'
        toml.parent.mkdir(parents=True)
        toml.write_text('license="MIT"\n[[mods]]\nmodId="example"\n[[dependencies.example]]\nmodId="reqdep"\ntype="required"\n'
                        '[[dependencies.example]]\nmodId="devdep"\ntype="optional"\n', encoding='utf-8')
        (self.candidate / 'build.gradle').write_text("plugins {\n    id 'net.neoforged.moddev' version '2.0.148'\n}\n",
                                                     encoding='utf-8')
        for name, data in (('gradlew', b'#!/bin/sh\n'), ('gradlew.bat', b'@echo off\r\n'),
                           ('gradle/wrapper/gradle-wrapper.jar', jar_bytes({'org/gradle/wrapper/Main.class': b'x'})),
                           ('gradle/wrapper/gradle-wrapper.properties', b'distributionUrl=gradle-9.2.1-bin.zip\n')):
            path = self.candidate / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)
        self.condition = dict(
            id='datagen-dev-devdep-control', lanes=['datagen'], matchKind='suffix', value=VALUE, provenance='test fixture',
            devDependency=dict(
                modId='devdep', coordinate='org.example:devdep:1.0', version='1.0+mc26.1.2',
                jarSha256=hashlib.sha256(self.dependency.read_bytes()).hexdigest(), logger='Devdep',
                jarEvidence=[dict(entry=CLASS, contains=MESSAGE)],
                targetLog=dict(path='S:/evidence/26.log', sha256='a' * 64, line=9),
                baseline1211=dict(kind='control-run', log='S:/evidence/control.log', logSha256='b' * 64, line=8,
                                  text=f'[00:00:00] {CONTROL_LINE}')))
        self.policy = self.root / 'known-log-conditions.json'
        self.policy.write_text(json.dumps(dict(schemaVersion=3, conditions=[self.condition], context=dict(
            minecraftVersion='26.1.2', neoForgeVersion='26.1.2.126'))), encoding='utf-8')

    def tearDown(self):
        self.temporary.cleanup()

    def run_log(self, path, own, mods, warnings, gatherer, extra=()):
        universal = self.universal.as_posix()
        listing = [
            '[00:00:00] [main/INFO] [net.neoforged.fml.loading.FMLLoader/]: Building game content classloader:',
            f' - minecraft (composite(filtered(jar({own}/build/moddev/artifacts/minecraft-patched-26.1.2.126.jar))))',
            f' - mixinextras.neoforge (jar({universal} > mixinextras-neoforge-0.5.5.jar))',
            f' - neoforge (composite(filtered(jar({universal}))))',
            ' - net.neoforged.fml.generated (empty(VirtualJar/net.neoforged.fml.generated))',
        ] + [f' - {mod} ({source})' for mod, source in mods] + list(extra)
        lines = [f'[00:00:00] {FML_START}'] + listing + [
            '[00:00:01] [main/INFO] [net.neoforged.fml.loading.FMLLoader/]: Built game content classloader in 5ms',
            f'[00:00:02] [main/INFO] [net.neoforged.neoforge.data.loading.DatagenModLoader/]: Initializing Data Gatherer for mods [{gatherer}]',
            f'[00:00:03] {NEO_LOADING}'] + [f'[00:00:0{4 + i}] {w}' for i, w in enumerate(warnings)]
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text('\n'.join(lines) + '\n', encoding='utf-8')
        return path

    def candidate_log(self, *warnings):
        mods = [('example', f'composite(folder({self.candidate.as_posix()}/build/classes/java/main))'),
                ('devdep', f'jar({self.dependency.as_posix()})'), ('reqdep', f'jar({self.required.as_posix()})')]
        return self.run_log(self.root / 'candidate-run' / 'latest.log', self.candidate.as_posix(), mods, warnings, 'example')

    def control(self, log, warnings=(CONTROL_LINE,), mods=None, session=None, tamper=None):
        control = self.root / f'control-{len(list(self.root.glob("control-*")))}'
        plan_path = control / 'plan.json'
        plan = audit.control_plan(self.candidate, '', log, 'data')
        self.assertEqual(plan['reasons'], [])
        control.mkdir()
        plan_path.write_text(json.dumps(plan), encoding='utf-8')
        project = control / 'project'
        audit.write_control_project(plan, project)
        if tamper:
            tamper(project)
        runtime = control / 'runtime'
        own = [(audit.CONTROL_MOD_ID, f'composite(folder({project.as_posix()}/build/classes/java/main), '
                                      f'folder({project.as_posix()}/build/resources/main))'),
               ('devdep', f'jar({self.dependency.as_posix()})')]
        if mods is not None:
            own = [(mod, source.replace('{project}', project.as_posix())) for mod, source in mods]
        control_log = self.run_log(runtime / 'logs' / 'latest.log', project.as_posix(), own, list(warnings),
                                   audit.CONTROL_MOD_ID)
        receipt = control / 'session.json'
        receipt.write_text(json.dumps(session or dict(passed=True, exitCode=0, runtimeDirectory=str(runtime))), encoding='utf-8')
        record = control / 'datagen-control.json'
        record.write_text(json.dumps(audit.seal_control(plan_path, project, receipt, control_log)), encoding='utf-8')
        return record

    def test_plan_names_the_development_only_jars_and_the_generated_project_has_no_code(self):
        log = self.candidate_log(CONTROL_LINE)
        plan = audit.control_plan(self.candidate, '', log, 'data')
        self.assertEqual(plan['reasons'], [])
        self.assertEqual([d['modId'] for d in plan['devDependencies']], ['devdep'])
        self.assertEqual([d['modId'] for d in plan['requiredDependencies']], ['reqdep'])
        self.assertEqual(plan['dataRun'], dict(name='data', type='clientData'))
        self.assertEqual(plan['moddev']['version'], '2.0.148')
        files = audit.control_project_files(plan)
        self.assertEqual(sorted(n for n in files if n.startswith('src/')), ['src/main/resources/META-INF/neoforge.mods.toml'])
        build = files['build.gradle'].decode()
        self.assertIn("version '2.0.148'", build)
        self.assertIn('clientData()', build)
        self.assertIn(f"implementation files('{self.dependency.as_posix()}')", build)
        self.assertNotIn('reqdep', build)
        self.assertEqual(files['gradlew.bat'], (self.candidate / 'gradlew.bat').read_bytes())

    def test_plan_refuses_a_run_a_control_cannot_reproduce(self):
        extra = [f' - sibling (composite(folder({self.root.as_posix()}/sibling/build/classes/java/main)))']
        mods = [('example', f'composite(folder({self.candidate.as_posix()}/build/classes))')]
        log = self.run_log(self.root / 'odd' / 'latest.log', self.candidate.as_posix(), mods, [CONTROL_LINE], 'example', extra)
        (self.candidate / 'gradle/wrapper/gradle-wrapper.jar').unlink()
        reasons = ' '.join(audit.control_plan(self.candidate, '', log, 'data')['reasons'])
        self.assertIn('sibling is not loaded from exactly one JAR', reasons)
        self.assertIn('gradle-wrapper.jar', reasons)

    def test_line_verbatim_in_the_control_run_passes_and_names_it(self):
        log = self.candidate_log(CONTROL_LINE, '[main/WARN] [example/]: the candidate own line')
        record = self.control(log)
        result = audit.audit(self.candidate, '', log, self.policy, control_run=record)
        self.assertTrue(result['controlRun']['passed'], result['controlRun']['reasons'])
        self.assertEqual(result['allowedConditionCount'], 1)
        evidence = result['allowedConditions'][0]['evidence']
        self.assertEqual(evidence['kind'], 'control-run')
        self.assertIn(str(record.resolve().as_posix()), evidence['note'])
        self.assertEqual([f['text'] for f in result['findings']], ['[00:00:05] [main/WARN] [example/]: the candidate own line'])
        self.assertIs(result['findings'][0]['inControlRun'], False)

    def test_line_needs_its_own_valid_control_run(self):
        log = self.candidate_log(CONTROL_LINE)
        result = audit.audit(self.candidate, '', log, self.policy)
        self.assertIn('has none', result['findings'][0]['refusedBecause'][0])
        cases = {
            'not verbatim': dict(warnings=('[modloading-worker-1/WARN] [Devdep/]: ' + MESSAGE,)),
            'session did not pass': dict(session=dict(passed=False, exitCode=1, runtimeDirectory='x')),
            'not exactly the generated': dict(tamper=lambda p: (p / 'src/main/java').mkdir(parents=True)
                                              or (p / 'src/main/java/Code.java').write_text('class Code {}')),
            'did not load devdep': dict(mods=[(audit.CONTROL_MOD_ID, 'composite(folder({project}/build/classes/java/main))')]),
        }
        for expected, arguments in cases.items():
            with self.subTest(expected=expected):
                record = self.control(log, **arguments)
                result = audit.audit(self.candidate, '', log, self.policy, control_run=record)
                self.assertFalse(result['passed'])
                self.assertIn(expected, ' '.join(result['findings'][0]['refusedBecause']))

    def test_control_run_must_load_the_same_jars_and_no_candidate_code(self):
        log = self.candidate_log(CONTROL_LINE)
        other = self.root / 'cache' / 'devdep-other.jar'
        other.write_bytes(jar_bytes({'META-INF/neoforge.mods.toml': DEPENDENCY_TOML, CLASS: b'other'}))
        project_folder = 'composite(folder({project}/build/classes/java/main))'
        for expected, extra in {
                'another JAR': [('devdep', f'jar({other.as_posix()})')],
                'candidate mod example': [('devdep', f'jar({self.dependency.as_posix()})'),
                                          ('example', f'composite(folder({self.candidate.as_posix()}/build/classes))')],
                'did not load as a development dependency': [('devdep', f'jar({self.dependency.as_posix()})'),
                                                             ('reqdep', f'jar({self.required.as_posix()})')]}.items():
            with self.subTest(expected=expected):
                mods = [(audit.CONTROL_MOD_ID, project_folder)] + extra
                result = audit.audit(self.candidate, '', log, self.policy, control_run=self.control(log, mods=mods))
                self.assertIn(expected, ' '.join(result['controlRun']['reasons']))
                self.assertFalse(result['passed'])

    def test_control_run_must_log_the_line_as_often(self):
        log = self.candidate_log(CONTROL_LINE, CONTROL_LINE)
        result = audit.audit(self.candidate, '', log, self.policy, control_run=self.control(log))
        self.assertEqual(result['findingCount'], 2)
        self.assertIn('2 times, the control data run 1 times', result['findings'][0]['refusedBecause'][0])

    def test_control_plan_must_re_derive_from_the_candidate_run(self):
        log = self.candidate_log(CONTROL_LINE)
        record = self.control(log)
        self.dependency.write_bytes(self.dependency.read_bytes() + b'\0')
        summary, _ = audit.control_evidence(record, self.candidate, '', log, audit.read_log_lines(log))
        self.assertFalse(summary['passed'])

    def test_control_run_baseline_schema(self):
        audit.load_policy(self.policy)
        broken = copy.deepcopy(self.condition)
        broken['devDependency']['baseline1211']['text'] = '[main/WARN] [Devdep/]: another message'
        self.policy.write_text(json.dumps(dict(schemaVersion=3, conditions=[broken], context=dict(
            minecraftVersion='26.1.2', neoForgeVersion='26.1.2.126'))), encoding='utf-8')
        with self.assertRaisesRegex(audit.PolicyError, 'control run line does not match'):
            audit.load_policy(self.policy)

    def write_conditions(self, *conditions):
        self.policy.write_text(json.dumps(dict(schemaVersion=3, conditions=list(conditions), context=dict(
            minecraftVersion='26.1.2', neoForgeVersion='26.1.2.126'))), encoding='utf-8')

    def test_control_run_baseline_may_keep_a_secondary_code_path(self):
        code_path = dict(kind='jar-code-path', coordinate='org.example:devdep:0.9', jarSha256='c' * 64,
                         jarEvidence=[dict(entry=CLASS, contains=MESSAGE)], note='the 1.21.1 build has the same code path')
        kept = copy.deepcopy(self.condition)
        kept['devDependency']['baseline1211']['secondary'] = code_path
        self.write_conditions(kept)
        audit.load_policy(self.policy)
        # The control run alone decides: with its control record the line passes, without one it does not.
        log = self.candidate_log(CONTROL_LINE)
        self.assertTrue(audit.audit(self.candidate, '', log, self.policy, control_run=self.control(log))['passed'])
        self.assertIn('has none', audit.audit(self.candidate, '', log, self.policy)['findings'][0]['refusedBecause'][0])
        for message, mutate in {
                'secondary evidence of a control-run baseline is a jar-code-path': lambda b: b.update(
                    secondary=dict(code_path, kind='verbatim-log-line')),
                'code-path baseline is': lambda b: b['secondary'].update(note=''),
                '1.21.1 build of the dependency': lambda b: b['secondary'].update(coordinate='org.example:devdep:1.0'),
                'a verbatim-log-line baseline is': lambda b: b.update(kind='verbatim-log-line')}.items():
            with self.subTest(message=message):
                broken = copy.deepcopy(kept)
                mutate(broken['devDependency']['baseline1211'])
                self.write_conditions(broken)
                with self.assertRaisesRegex(audit.PolicyError, message):
                    audit.load_policy(self.policy)

    def test_control_run_line_is_permitted_never_required(self):
        # A load-dependent line (for example a timeout) in the control run does not have to appear in the audited run.
        log = self.candidate_log()
        result = audit.audit(self.candidate, '', log, self.policy, control_run=self.control(log))
        self.assertTrue(result['passed'])
        self.assertEqual((result['findingCount'], result['allowedConditionCount']), (0, 0))

    def test_command_line_plan_and_seal(self):
        log = self.candidate_log(CONTROL_LINE)
        plan = self.root / 'cli-plan.json'
        exit_code = audit.main(['--candidate', str(self.candidate), '--runtime-log', str(log), '--plan-control',
                                str(self.root / 'cli-project'), '--data-run', 'data', '--output', str(plan)])
        self.assertEqual(exit_code, 0)
        self.assertTrue((self.root / 'cli-project/build.gradle').is_file())
        clean = self.root / 'clean-plan.json'
        clean_log = self.candidate_log()
        self.assertEqual(audit.main(['--candidate', str(self.candidate), '--runtime-log', str(clean_log), '--plan-control',
                                     str(self.root / 'unused'), '--data-run', 'data', '--output', str(clean)]), 3)
        self.assertFalse((self.root / 'unused').exists())

    def test_required_external_dependency_missing_refmap_is_proven_and_candidate_own_refused(self):
        ext_jar = self.root / 'cache' / 'extlib.jar'
        ext_toml = b'modLoader="javafml"\n[[mods]]\nmodId="reqdep"\nversion="1.0"\n[[mixins]]\nconfig="reqdep.mixins.json"\n'
        ext_jar.write_bytes(jar_bytes({
            'META-INF/neoforge.mods.toml': ext_toml,
            'reqdep.mixins.json': b'{"package":"org.example.reqdep.mixin","refmap":"reqdep.refmap.json"}',
            'org/example/reqdep/Api.class': b'api',
        }))
        self.required.write_bytes(ext_jar.read_bytes())
        refmap_line = "[main/WARN] [mixin/]: Reference map 'reqdep.refmap.json' for reqdep.mixins.json could not be read. If this is a development environment you can ignore this message"
        log = self.candidate_log(refmap_line)
        result = audit.audit(self.candidate, '', log, self.policy)
        self.assertTrue(result['passed'], result['findings'])
        self.assertEqual(result['allowedConditionCount'], 1)
        ev = result['allowedConditions'][0]['evidence']
        self.assertEqual(ev['kind'], 'external-dependency-dev-mixin-refmap')
        self.assertEqual(ev['rule'], audit.EXTERNAL_MIXIN_REFMAP_RULE)
        self.assertEqual(ev['modId'], 'reqdep')

        # Candidate JAR with jarJar embedding exact external dependency archive passes verify_not_shipped,
        # while a candidate JAR shipping the dependency's mixin config at top level is refused.
        bundled = self.root / 'candidate-jarjar.jar'
        bundled.write_bytes(jar_bytes({
            'META-INF/neoforge.mods.toml': b'[[mods]]\nmodId="example"\n',
            'META-INF/jarjar/reqdep.jar': ext_jar.read_bytes(),
            'org/example/Mod.class': b'mod',
        }))
        records = audit.verify_not_shipped(result, [bundled], self.policy)
        self.assertTrue(any(r['conditionId'] == 'external-dep-dev-mixin-refmap:reqdep:reqdep.mixins.json' and r['mixinConfigExclusive'] for r in records))

        own_shipped = self.root / 'candidate-bad.jar'
        own_shipped.write_bytes(jar_bytes({
            'META-INF/neoforge.mods.toml': b'[[mods]]\nmodId="example"\n',
            'reqdep.mixins.json': b'{}',
        }))
        with self.assertRaisesRegex(ValueError, 'contains dependency mixin config'):
            audit.verify_not_shipped(result, [own_shipped], self.policy)

        # Missing refmap belonging to candidate's own mixin config is refused.
        (self.candidate / 'src/main/resources/reqdep.mixins.json').write_text('{"refmap":"reqdep.refmap.json"}', encoding='utf-8')
        refused = audit.audit(self.candidate, '', log, self.policy)
        self.assertFalse(refused['passed'])
        self.assertIn('candidate ships mixin config', refused['findings'][0]['refusedBecause'][0])

    def test_inherited_1211_biome_feature_filter_proofs(self):
        input_root = self.root / 'input1211'
        biome_rel = 'data/example/worldgen/biome/forest.json'
        feat_rel = 'data/example/worldgen/placed_feature/ore.json'
        van_feat_rel = 'data/minecraft/worldgen/placed_feature/bush.json'
        mc_jar = self.root / 'minecraft.jar'
        mc_jar.write_bytes(jar_bytes({
            van_feat_rel: json.dumps({'feature': 'minecraft:bush', 'placement': []}).encode('utf-8'),
        }))

        def write_json(base, rel, obj):
            p = base / 'src/generated/resources' / rel
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(json.dumps(obj), encoding='utf-8')

        biome_obj = {'features': [['example:ore', 'minecraft:bush']]}
        feat_obj = {'feature': 'example:ore', 'placement': [{'type': 'minecraft:in_square'}]}
        write_json(input_root, biome_rel, biome_obj)
        write_json(input_root, feat_rel, feat_obj)
        write_json(self.candidate, biome_rel, biome_obj)
        write_json(self.candidate, feat_rel, feat_obj)

        lines = [
            '[Worker-Main-1/ERROR] [net.minecraft.util.Util/]: Placed feature example:ore in biome example:forest is missing BiomeFilter.biome()',
            '[Worker-Main-1/ERROR] [net.minecraft.util.Util/]: Placed feature minecraft:bush in biome example:forest is missing BiomeFilter.biome()',
        ]
        log = self.root / 'biome-filter.log'
        log.write_text('\n'.join([
            '[00:00:00] [main/INFO] [net.neoforged.fml.loading.FMLLoader/]: Building game content classloader:',
            f' - minecraft (jar({mc_jar.as_posix()}))',
            ' - example (composite(folder(S:/candidate/build/classes/java/main)))',
            '[00:00:01] [main/INFO] [net.neoforged.fml.loading.FMLLoader/]: Built game content classloader in 5ms',
        ] + lines) + '\n', encoding='utf-8')

        # Positive case: inherited mod and vanilla placed_feature lines both pass when input_root is supplied.
        res = audit.audit(self.candidate, '', log, self.policy, input_root=input_root)
        self.assertTrue(res['passed'], res['findings'])
        self.assertEqual(res['allowedConditionCount'], 2)
        self.assertEqual(res['allowedConditions'][0]['evidence']['kind'], 'inherited-1211-biome-feature-filter')
        self.assertEqual(res['allowedConditions'][0]['evidence']['rule'], audit.INHERITED_BIOME_FILTER_RULE)
        self.assertIn('minecraftJarSha256', res['allowedConditions'][1]['evidence'])

        # Negative 1: omitting input_root refuses.
        no_input = audit.audit(self.candidate, '', log, self.policy)
        self.assertFalse(no_input['passed'])
        self.assertIn('no --input 1.21.1 root', no_input['findings'][0]['refusedBecause'][0])

        # Negative 2: exceeding 1.21.1 biome occurrence count refuses.
        dup_log = self.root / 'dup-biome-filter.log'
        dup_log.write_text(log.read_text(encoding='utf-8') + lines[0] + '\n', encoding='utf-8')
        dup = audit.audit(self.candidate, '', dup_log, self.policy, input_root=input_root)
        self.assertFalse(dup['passed'])
        self.assertIn('exceeding 1.21.1 count', dup['findings'][0]['refusedBecause'][-1])

        # Negative 3: 1.21.1 placed feature had BiomeFilter.biome() -> refused.
        write_json(input_root, feat_rel, {'feature': 'example:ore', 'placement': [{'type': 'minecraft:biome'}]})
        had_filter = audit.audit(self.candidate, '', log, self.policy, input_root=input_root)
        self.assertFalse(had_filter['passed'])
        self.assertIn('already has BiomeFilter.biome()', had_filter['findings'][0]['refusedBecause'][0])

        # Negative 4: 1.21.1 biome did not reference feature -> refused.
        write_json(input_root, feat_rel, feat_obj)
        write_json(input_root, biome_rel, {'features': [['minecraft:bush']]})
        missing_ref = audit.audit(self.candidate, '', log, self.policy, input_root=input_root)
        self.assertFalse(missing_ref['passed'])
        self.assertIn('does not reference placed feature', missing_ref['findings'][0]['refusedBecause'][0])


if __name__ == '__main__':
    unittest.main()
