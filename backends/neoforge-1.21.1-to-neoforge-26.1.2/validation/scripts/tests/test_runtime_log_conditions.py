"""Runtime-lane known log conditions: vanilla's lag warning and inherited 1.21.1 resource defects."""
import copy
import hashlib
import io
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile


ROOT = Path(__file__).resolve().parents[2]
REPO_SCRIPTS = Path(__file__).resolve().parents[5] / 'scripts'
PWSH = shutil.which('pwsh')
GAMETEST_MARKERS = [
    '[ExactJarValidation] PASS target-jar-origin',
    '[ExactJarValidation] PASS native-gametest-smoke',
    '[ExactJarValidation] gametest receipt sealed',
    'All 1 required tests passed :)',
    'Game test server shutting down',
]
SERVER_MARKERS = [
    '[ExactJarValidation] PASS target-jar-origin',
    '[ExactJarValidation] dedicated server ready tick',
    '[ExactJarValidation] PASS dedicated-server-ready-save-stop',
    '[ExactJarValidation] server receipt sealed',
]
CASE = '<testsuite><testcase name="exact_jar_validation:modporter_smoke" classname="minecraft:empty"/></testsuite>'
LAG = "[16:59:27] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2295ms or 45 ticks behind"
SOUNDS = b'{"zaia": {"subtitle": "example.sound.zaia", "sounds": [{"name": "other:zaia", "stream": true}]}}'
LANG = b'{"example.other": "Other"}'
MESSAGE = "Missing subtitle translation{key='example.sound.zaia', args=[]} for sound event: example:zaia"
GAME_TEXT = f'[Render thread/ERROR] [net.minecraft.client.sounds.SoundManager/]: {MESSAGE}'
CONSOLE = f'[17:57:17] [Render thread/ERROR] [minecraft/SoundManager]: {MESSAGE}'


def sha(data):
    return hashlib.sha256(data).hexdigest()


def jar_bytes(entries):
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, 'w') as archive:
        for name, data in entries.items():
            archive.writestr(name, data)
    return buffer.getvalue()


@unittest.skipUnless(PWSH, 'PowerShell 7 is required')
class RuntimeLogConditionTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix='modporter-runtime-conditions-')
        self.root = Path(self.temporary.name)

    def tearDown(self):
        self.temporary.cleanup()

    def run_audit(self, lane, lines, project=ROOT, harness_extra=None, game_log=None):
        run = self.root / f'run-{len(list(self.root.glob("run-*")))}'
        run.mkdir()
        (run / 'runtime.log').write_text('\n'.join(lines) + '\n', encoding='utf-8')
        scenario = {'gametest': ['target-jar-origin', 'native-gametest-smoke'],
                    'server': ['target-jar-origin', 'dedicated-server-ready-save-stop']}[lane]
        (run / 'harness.json').write_text(json.dumps(dict(allScenariosPassed=True, requestedScenarios=scenario,
                                                          observedScenarios=scenario, **(harness_extra or {}))), encoding='utf-8')
        (run / 'gametest-results.xml').write_text(CASE, encoding='utf-8')
        command = [PWSH, '-NoProfile', '-File', str(project / 'scripts/Test-ValidationLogs.ps1'), '-Lane', lane,
                   '-LogPath', str(run / 'runtime.log'), '-HarnessReceiptPath', str(run / 'harness.json'),
                   '-OutputPath', str(run / 'audit.json')]
        if game_log is not None:
            (run / 'game-latest.log').write_text('\n'.join(game_log) + '\n', encoding='utf-8')
            command += ['-GameLogPath', str(run / 'game-latest.log')]
        result = subprocess.run(command, capture_output=True, text=True, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        audit = run / 'audit.json'
        return result, (json.loads(audit.read_text(encoding='utf-8-sig')) if audit.exists() else None)

    # --- vanilla lag warning (lead decision round 5B, decision 4) ----------------------------------------------------

    def test_vanilla_lag_warning_is_a_known_platform_condition(self):
        for lane, markers in (('gametest', GAMETEST_MARKERS), ('server', SERVER_MARKERS)):
            with self.subTest(lane=lane):
                result, audit = self.run_audit(lane, markers + [LAG])
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertEqual(audit['allowedConditions'][0]['conditionId'], 'vanilla-server-overload-warning')
                self.assertIn('note', audit['allowedConditions'][0])

    def test_lag_condition_is_exactly_the_vanilla_line(self):
        for line in (LAG + ' extra', LAG.replace('Server thread', 'Worker-Main-3'), LAG.replace('2295ms', 'manyms'),
                     LAG.replace('minecraft/MinecraftServer', 'example/Example'), LAG.replace('/WARN]', '/ERROR]'),
                     LAG.replace('overloaded?', 'overloaded!')):
            with self.subTest(line=line):
                result, audit = self.run_audit('gametest', GAMETEST_MARKERS + [line])
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(audit['findingCount'], 1)

    # --- inherited 1.21.1 resource defect --------------------------------------------------------------------------

    def test_short_severity_without_logger_is_blocking_in_each_log(self):
        events = ["[WARN] ignored recipe example:foo", "[ERROR] Missing model example:orb",
                  "[FATAL] Registry failed", "[SEVERE] Failed to load example:block",
                  "[12:34:56] [pool/thread/ERROR] [example/]: Missing model example:orb"]
        for source in ("console", "game"):
            with self.subTest(source=source):
                result, audit = self.run_audit("server", SERVER_MARKERS + (events if source == "console" else []),
                                              game_log=events if source == "game" else None)
                self.assertNotEqual(result.returncode, 0)
                self.assertFalse(audit["passed"])
                self.assertEqual(audit["findingCount"], len(events))
                self.assertEqual(audit["allowedConditions"], [])
                self.assertCountEqual([row["text"] for row in audit["findings"]], events)

    def test_mirrored_overload_requires_the_complete_logger(self):
        for logger, expected in (("net.minecraft.server.MinecraftServer/", True), ("other.MinecraftServer/", False)):
            game = f"[10Dec2026 12:00:00.000] [Server thread/WARN] [{logger}]: " + LAG.split("]: ", 1)[1]
            with self.subTest(logger=logger):
                result, audit = self.run_audit("server", SERVER_MARKERS + [LAG], game_log=[game])
                self.assertEqual(result.returncode == 0, expected)
                self.assertEqual(audit["passed"], expected)
                if not expected:
                    self.assertEqual(audit["findings"][0]["text"], game)

    def test_catalog_origin_cannot_waive_ambiguous_commands_or_shader_warnings(self):
        catalog = json.loads((ROOT / "config/known-log-conditions.json").read_bytes())
        for lane in ("server", "client"):
            thread = "Render thread" if lane == "client" else "main"
            events = [f"[12:00:00] [{thread}/WARN] " + row["value"] for row in catalog["conditions"]
                      if row["id"].startswith("vanilla-2612-command-ambiguity-")
                      or (lane == "client" and row["id"] in {"vanilla-2612-client-diagnostic-11",
                                                              "vanilla-2612-client-diagnostic-12"})]
            with self.subTest(lane=lane):
                if lane == "server":
                    result, audit = self.run_audit(lane, SERVER_MARKERS + events)
                else:
                    result, audit = self._run_client_audit(events, ["[main/INFO] Ready"], {})
                self.assertNotEqual(result.returncode, 0)
                self.assertFalse(audit["passed"])
                self.assertCountEqual([row["text"] for row in audit["findings"]], events)
                self.assertEqual(audit["allowedConditions"], [])

    def test_game_log_only_logic_warning_is_blocking(self):
        lag = "[10Dec2026 12:00:00.000] [Server thread/WARN] [net.minecraft.server.MinecraftServer/]: " + LAG.split("]: ", 1)[1]
        recipe = ("[10Dec2026 12:00:01.000] [Server thread/WARN] "
                  "[net.minecraft.world.item.crafting.RecipeManager/]: Skipped registering example:unavailable")
        result, audit = self.run_audit('server', SERVER_MARKERS, game_log=[lag, recipe])
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(audit['allowedConditions'][0]['conditionId'], 'vanilla-server-overload-warning')
        self.assertEqual(audit['findings'][0]['log'], 'game')
        self.assertEqual(audit['findings'][0]['text'], recipe)

    # --- inherited 1.21.1 resource defect --------------------------------------------------------------------------

    def inherited_project(self, mutate=None):
        """A copy of the audit script with a policy holding one inherited resource condition and its evidence."""
        project = self.root / f'project-{len(list(self.root.glob("project-*")))}'
        (project / 'scripts').mkdir(parents=True)
        shutil.copy2(ROOT / 'scripts/Test-ValidationLogs.ps1', project / 'scripts/Test-ValidationLogs.ps1')
        evidence = self.root / 'evidence'
        evidence.mkdir(exist_ok=True)
        (evidence / 'sounds.json').write_bytes(SOUNDS)
        baseline = evidence / 'baseline-latest.log'
        baseline_line = f'[18Nov2026 19:22:02.116] {GAME_TEXT}'
        baseline.write_text('[18Nov2026 19:22:01.000] [main/INFO] [example/]: start\n' + baseline_line + '\n', encoding='utf-8')
        session = evidence / 'baseline-session.json'
        session.write_text('{"passed": true}', encoding='utf-8')
        condition = dict(
            id='inherited-1211-example-subtitle', lanes=['gametest'], matchKind='suffix',
            value=f'[minecraft/SoundManager]: {MESSAGE}', provenance='test fixture', reason='test fixture',
            reportNote='Inherited 1.21.1 resource defect, reproduced exactly.',
            inheritedResource=dict(
                rule='modporter.inherited-1211-resource-defect.v1', modId='example', level='ERROR', gameLogText=GAME_TEXT,
                baseline1211=dict(log=baseline.as_posix(), logSha256=sha(baseline.read_bytes()), line=2, text=baseline_line,
                                  session=dict(path=session.as_posix(), sha256=sha(session.read_bytes()))),
                resources=[dict(entry='assets/example/sounds.json', sha256=sha(SOUNDS),
                                input=dict(path=(evidence / 'sounds.json').as_posix(), sha256=sha(SOUNDS)))],
                absentEntries=['assets/other/sounds/zaia.ogg'],
                absentKeys=[dict(key='example.sound.zaia', langEntries=[dict(entry='assets/example/lang/en_us.json',
                                                                             sha256=sha(LANG))])]))
        if mutate:
            mutate(condition)
        policy = json.loads((ROOT / 'config/known-log-conditions.json').read_text(encoding='utf-8'))
        policy['conditions'] = [condition]
        (project / 'config').mkdir()
        (project / 'config/known-log-conditions.json').write_text(json.dumps(policy), encoding='utf-8')
        return project

    def target(self, entries=None):
        jar = self.root / f'target-{len(list(self.root.glob("target-*")))}.jar'
        jar.write_bytes(jar_bytes(entries if entries is not None else
                                  {'assets/example/sounds.json': SOUNDS, 'assets/example/lang/en_us.json': LANG}))
        return dict(target=dict(modId='example', loadedJarPath=str(jar), jarSha256=sha(jar.read_bytes())))

    def inherited(self, project=None, console=(CONSOLE,), game=(f'[21Nov2026 17:57:17.974] {GAME_TEXT}',), harness=None):
        return self.run_audit('gametest', GAMETEST_MARKERS + list(console), project or self.inherited_project(),
                              harness if harness is not None else self.target(), list(game))

    def blocked_origins(self, audit):
        self.assertFalse(audit['passed'])
        self.assertEqual(audit['allowedConditions'], [])
        self.assertEqual(audit['findingCount'], len(audit['findings']))
        self.assertGreater(audit['findingCount'], 0)
        return [row['origin'] for row in audit['findings']]

    def test_inherited_resource_line_blocks_with_its_evidence(self):
        result, audit = self.inherited()
        self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
        allowed = self.blocked_origins(audit)[0]
        self.assertEqual(allowed['conditionId'], 'inherited-1211-example-subtitle')
        evidence = allowed['evidence']
        self.assertEqual(evidence['kind'], 'inherited-1211-resource-defect')
        self.assertEqual((evidence['baselineLines'], evidence['gameLogLines']), ([2], [1]))
        self.assertEqual(evidence['resources'][0]['sha256'], sha(SOUNDS))
        self.assertEqual(evidence['absentKeys'][0]['langEntriesScanned'], ['assets/example/lang/en_us.json'])
        self.assertIsNotNone(audit['gameLog'])

    def dependency(self, overlay=False):
        dependency = self.target()['target']
        primary = self.target({'assets/example/sounds.json': SOUNDS} if overlay else {'META-INF/marker': b'primary'})['target']
        primary['modId'] = 'consumer'
        primary['runtimeModJarInventory'] = [dict(modId='consumer', path=primary['loadedJarPath'], sha256=primary['jarSha256'], regularJar=True),
            dict(modId='example', path=dependency['loadedJarPath'], sha256=dependency['jarSha256'], regularJar=True)]
        return dict(target=primary)

    def test_dependency_uses_actual_unique_modlist_jar_readback(self):
        harness = self.dependency()
        result, report = self.inherited(harness=harness)
        self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
        evidence = self.blocked_origins(report)[0]['evidence']
        self.assertEqual(evidence['loadedJarOrigin'], 'runtimeModJarInventory')
        self.assertEqual(evidence['loadedJar']['sha256'], harness['target']['runtimeModJarInventory'][1]['sha256'])
        duplicate = copy.deepcopy(harness)
        duplicate['target']['runtimeModJarInventory'].append(duplicate['target']['runtimeModJarInventory'][1])
        self.refused('does not bind', harness=duplicate)
        changed = copy.deepcopy(harness)
        changed['target']['runtimeModJarInventory'][1]['sha256'] = '0' * 64
        self.refused('does not bind', harness=changed)
        self.refused('also provided by another loaded JAR', harness=self.dependency(overlay=True))

    def refused(self, expected, count=1, **arguments):
        result, audit = self.inherited(**arguments)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(audit['findingCount'], count, audit['findings'])
        for finding in audit['findings']:
            if finding.get('log') != 'game':
                self.assertIn(expected, ' '.join(finding.get('refusedBecause', [])))

    def test_inherited_resource_needs_the_identical_resource(self):
        self.refused('is not the 1.21.1 input resource', harness=self.target(
            {'assets/example/sounds.json': SOUNDS + b' ', 'assets/example/lang/en_us.json': LANG}))
        self.refused('lang entry assets/example/lang/en_us.json is missing or changed', harness=self.target(
            {'assets/example/sounds.json': SOUNDS, 'assets/example/lang/en_us.json': b'{"example.other": "Changed"}'}))
        self.refused('defines example.sound.zaia', harness=self.target(
            {'assets/example/sounds.json': SOUNDS, 'assets/example/lang/en_us.json': LANG,
             'assets/other/lang/en_us.json': b'{"example.sound.zaia": "Zaia"}'}))
        self.refused('holds assets/other/sounds/zaia.ogg', harness=self.target(
            {'assets/example/sounds.json': SOUNDS, 'assets/example/lang/en_us.json': LANG, 'assets/other/sounds/zaia.ogg': b'x'}))
        harness = self.target()
        harness['target']['modId'] = 'other'
        self.refused('does not bind the loaded example JAR', harness=harness)

    def test_inherited_resource_needs_the_verbatim_baseline_and_game_log(self):
        self.refused('game log holds the line 0 times', game=('[21Nov2026 17:57:17.974] [main/INFO] [example/]: other',))
        self.refused('game log holds the line 0 times', count=2,
                     game=(f'[21Nov2026 17:57:17.974] {GAME_TEXT.replace("Render thread", "Worker-Main-2")}',))
        self.refused('not the game-log line', count=2,
                     console=(CONSOLE.replace('Render thread', 'Worker-Main-2'),))
        self.refused('1.21.1 baseline 1 times', count=2, console=(CONSOLE, CONSOLE),
                     game=(f'[21Nov2026 17:57:17.974] {GAME_TEXT}', f'[21Nov2026 17:57:18.974] {GAME_TEXT}'))
        project = self.inherited_project()
        baseline = self.root / 'evidence' / 'baseline-latest.log'
        baseline.write_bytes(baseline.read_bytes() + b'\n')
        self.refused('missing or changed', project=project)
        result, audit = self.run_audit('gametest', GAMETEST_MARKERS + [CONSOLE], self.inherited_project(), self.target())
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('no game log', ' '.join(audit['findings'][0]['refusedBecause']))

    def test_an_error_line_rejects_mismatched_inherited_level(self):
        self.refused('pinned level', console=(CONSOLE.replace('/ERROR]', '/WARN]'),),
                     game=(f'[21Nov2026 17:57:17.974] {GAME_TEXT.replace("/ERROR]", "/WARN]")}',))

    def rename_project(self, to='resourceLoad', mutate=None):
        """A WARN condition whose 1.21.1 baseline thread (Worker-Main-2) is renamed by a pinned platform change."""
        warn = 'File other:sounds/zaia.ogg does not exist, cannot add it to event example:zaia'

        def change(condition):
            evidence = self.root / 'evidence'
            sources = evidence / 'thread-sources.json'
            sources.write_text('{"26.1.2": "createReload(Util.backgroundExecutor().forName(\\"resourceLoad\\"))"}', encoding='utf-8')
            baseline = evidence / 'baseline-warn-latest.log'
            line = f'[18Nov2026 19:22:02.116] [Worker-Main-2/WARN] [net.minecraft.client.sounds.SoundManager/]: {warn}'
            baseline.write_text(line + '\n', encoding='utf-8')
            condition['value'] = f'[minecraft/SoundManager]: {warn}'
            inherited = condition['inheritedResource']
            inherited.update(level='WARN', gameLogText=f'[{to}/WARN] [net.minecraft.client.sounds.SoundManager/]: {warn}')
            inherited['baseline1211'].update(log=baseline.as_posix(), logSha256=sha(baseline.read_bytes()), line=1, text=line)
            inherited['baseline1211']['platformThreadRename'] = dict(
                **{'from': 'Worker-Main-2'}, to='resourceLoad', note='vanilla 26.1.2 names the reload executor',
                evidence=dict(path=sources.as_posix(), sha256=sha(sources.read_bytes())))
            if mutate:
                mutate(condition)
        return self.inherited_project(change), warn

    def test_a_pinned_platform_thread_rename_applies_to_the_thread_only(self):
        project, warn = self.rename_project()
        console = f'[17:57:17] [resourceLoad/WARN] [minecraft/SoundManager]: {warn}'
        game = f'[21Nov2026 17:57:17.102] [resourceLoad/WARN] [net.minecraft.client.sounds.SoundManager/]: {warn}'
        result, audit = self.run_audit('gametest', GAMETEST_MARKERS + [console], project, self.target(), [game])
        self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(self.blocked_origins(audit)[0]['evidence']['platformThreadRename']['to'], 'resourceLoad')
        # Another thread in the run is not the renamed one.
        project, warn = self.rename_project()
        result, audit = self.run_audit('gametest', GAMETEST_MARKERS + [console.replace('resourceLoad', 'Worker-Main-2')], project,
                                       self.target(), [game.replace('resourceLoad', 'Worker-Main-2')])
        self.assertNotEqual(result.returncode, 0)
        # The rename must lead from the baseline thread to the game-log thread.
        project, _ = self.rename_project(mutate=lambda c: c['inheritedResource']['baseline1211']['platformThreadRename'].update(to='Render thread'))
        result, audit = self.run_audit('gametest', GAMETEST_MARKERS + [console], project, self.target(), [game])
        self.assertIsNone(audit)
        self.assertIn('platformThreadRename is', result.stdout + result.stderr)

    def test_inherited_resource_schema(self):
        cases = {
            'with a reportNote': lambda c: c.pop('reportNote'),
            'is {': lambda c: c['inheritedResource'].update(rule='other'),
            'with its message': lambda c: c['inheritedResource'].update(gameLogText='[Render thread/ERROR] [x/]: another message'),
            'baseline1211 is': lambda c: c['inheritedResource']['baseline1211'].update(text='[00:00] [main/INFO] [x/]: other'),
            "input's own sha256": lambda c: c['inheritedResource']['resources'][0].update(sha256='a' * 64),
            'apply to runtime lanes': lambda c: c.update(lanes=['datagen'], devDependency={}),
        }
        for expected, mutate in cases.items():
            with self.subTest(expected=expected):
                result, audit = self.run_audit('gametest', GAMETEST_MARKERS + [CONSOLE], self.inherited_project(mutate),
                                               self.target(), [f'[21Nov2026 17:57:17.974] {GAME_TEXT}'])
                self.assertNotEqual(result.returncode, 0)
                self.assertIsNone(audit)
                self.assertIn(expected, result.stdout + result.stderr)

    # --- dynamic inherited 1.21.1 client resource defect + PortCatalog propagation -------------------------------

    @staticmethod
    def _png_ihdr(width, height):
        import struct
        ihdr_data = struct.pack('>IIBBBBB', width, height, 8, 6, 0, 0, 0)
        return b'\x89PNG\r\n\x1a\n' + struct.pack('>I', 13) + b'IHDR' + ihdr_data + b'\x00\x00\x00\x00'

    def _run_client_audit(self, console_lines, game_lines, harness, accepted_client_log=None, input_module=None, port_catalog=None):
        run = self.root / f'client-run-{len(list(self.root.glob("client-run-*")))}'
        run.mkdir()
        client_markers = [
            '[ExactJarValidation] PASS target-jar-origin',
            '[ExactJarValidation] PASS client-world-ready',
            '[ExactJarValidation] PASS creative-inventory-rendered',
            '[ExactJarValidation] PASS mod-creative-tabs-all-rows-rendered',
            '[ExactJarValidation] client receipt sealed',
        ]
        (run / 'runtime.log').write_text('\n'.join(client_markers + list(console_lines)) + '\n', encoding='utf-8')
        scenario = ['target-jar-origin', 'client-world-ready', 'creative-inventory-rendered', 'mod-creative-tabs-all-rows-rendered']
        (run / 'harness.json').write_text(json.dumps(dict(allScenariosPassed=True, requestedScenarios=scenario,
                                                          observedScenarios=scenario, **harness)), encoding='utf-8')
        (run / 'game-latest.log').write_text('\n'.join(game_lines) + '\n', encoding='utf-8')
        command = [PWSH, '-NoProfile', '-File', str(ROOT / 'scripts/Test-ValidationLogs.ps1'), '-Lane', 'client',
                   '-LogPath', str(run / 'runtime.log'), '-HarnessReceiptPath', str(run / 'harness.json'),
                   '-GameLogPath', str(run / 'game-latest.log'), '-OutputPath', str(run / 'audit.json')]
        if accepted_client_log is not None:
            command += ['-AcceptedClientLog', str(accepted_client_log)]
        if input_module is not None:
            command += ['-InputModuleRoot', str(input_module)]
        if port_catalog is not None:
            command += ['-PortCatalog', str(port_catalog)]
        result = subprocess.run(command, capture_output=True, text=True, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
        audit = run / 'audit.json'
        return result, (json.loads(audit.read_text(encoding='utf-8-sig')) if audit.exists() else None)

    def test_dynamic_inherited_client_sound_and_texture_and_port_catalog_propagation(self):
        dep_dir = self.root / 'dep-input'
        (dep_dir / 'src/main/resources/assets/example/lang').mkdir(parents=True)
        dep_sounds = b'{"zaia": {"subtitle": "example.sound.zaia", "sounds": [{"name": "other:zaia", "stream": true}]}}'
        dep_lang = b'{"example.other": "Other"}'
        (dep_dir / 'src/main/resources/assets/example/sounds.json').write_bytes(dep_sounds)
        (dep_dir / 'src/main/resources/assets/example/lang/en_us.json').write_bytes(dep_lang)
        dep_jar = self.root / 'dep.jar'
        dep_jar.write_bytes(jar_bytes({
            'assets/example/sounds.json': dep_sounds,
            'assets/example/lang/en_us.json': dep_lang,
        }))

        warn_msg = 'File other:sounds/zaia.ogg does not exist, cannot add it to event example:zaia'
        err_msg = "Missing subtitle translation{key='example.sound.zaia', args=[]} for sound event: example:zaia"
        engine_msg = 'Missing sound for event: example:zaia'
        mip_msg = 'Texture example:block/odd with size 17x17 limits mip level from 4 to 0'
        (dep_dir / 'src/main/resources/assets/example/textures/block').mkdir(parents=True)
        png_bytes = self._png_ihdr(17, 17)
        (dep_dir / 'src/main/resources/assets/example/textures/block/odd.png').write_bytes(png_bytes)
        dep_jar.write_bytes(jar_bytes({
            'assets/example/sounds.json': dep_sounds,
            'assets/example/lang/en_us.json': dep_lang,
            'assets/example/textures/block/odd.png': png_bytes,
        }))
        dep_sha = sha(dep_jar.read_bytes())

        baseline = self.root / 'accepted-dep-runClient.log'
        baseline.write_text('\n'.join([
            '[08:58:48] [main/DEBUG] [ne.ne.fm.lo.mo.ModFileInfo/LOADING]: Found valid mod file example.jar with {example} mods - versions {1.0}',
            f'[08:59:00] [Worker-Main-10/WARN] [minecraft/SoundManager]: {warn_msg}',
            f'[08:59:00] [Worker-Main-10/WARN] [minecraft/SpriteLoader]: {mip_msg}',
            f'[08:59:01] [Render thread/WARN] [minecraft/SoundEngine]: {engine_msg}',
            f'[08:59:02] [Render thread/ERROR] [minecraft/SoundManager]: {err_msg}',
        ]) + '\n', encoding='utf-8')

        dep_console = [
            f'[07:40:21] [resourceLoad/WARN] [minecraft/SoundManager]: {warn_msg}',
            f'[07:40:21] [resourceLoad/WARN] [minecraft/SpriteLoader]: {mip_msg}',
            f'[07:40:22] [Render thread/WARN] [minecraft/SoundEngine]: {engine_msg}',
            f'[07:40:22] [Render thread/ERROR] [minecraft/SoundManager]: {err_msg}',
        ]
        dep_game = [
            f'[21Nov2026 07:40:21.100] [resourceLoad/WARN] [net.minecraft.client.sounds.SoundManager/]: {warn_msg}',
            f'[21Nov2026 07:40:21.150] [resourceLoad/WARN] [net.minecraft.client.renderer.texture.SpriteLoader/]: {mip_msg}',
            f'[21Nov2026 07:40:22.100] [Render thread/WARN] [net.minecraft.client.sounds.SoundEngine/]: {engine_msg}',
            f'[21Nov2026 07:40:22.200] [Render thread/ERROR] [net.minecraft.client.sounds.SoundManager/]: {err_msg}',
        ]
        dep_harness = dict(target=dict(modId='example', loadedJarPath=str(dep_jar), jarSha256=dep_sha))
        result, dep_audit = self._run_client_audit(dep_console, dep_game, dep_harness, accepted_client_log=baseline, input_module=dep_dir)
        self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(len(self.blocked_origins(dep_audit)), 4)
        self.assertEqual(self.blocked_origins(dep_audit)[0]['evidence']['baselineFormat'], 'console')
        self.assertEqual(self.blocked_origins(dep_audit)[0]['evidence']['platformThreadRename']['from'], 'Worker-Main-10')

        # Missing -AcceptedClientLog fails closed.
        fail_res, fail_audit = self._run_client_audit(dep_console[:1], dep_game[:1], dep_harness, input_module=dep_dir)
        self.assertNotEqual(fail_res.returncode, 0)
        self.assertIn('no -AcceptedClientLog', ' '.join(fail_audit['findings'][0]['refusedBecause']))

        # Tampered input resource fails closed.
        (dep_dir / 'src/main/resources/assets/example/lang/en_us.json').write_bytes(b'{"example.other": "Modified"}')
        tamper_res, tamper_audit = self._run_client_audit([dep_console[3]], [dep_game[3]], dep_harness,
                                                          accepted_client_log=baseline, input_module=dep_dir)
        self.assertNotEqual(tamper_res.returncode, 0)
        self.assertIn('differs from 1.21.1 input', ' '.join(tamper_audit['findings'][0]['refusedBecause']))
        (dep_dir / 'src/main/resources/assets/example/lang/en_us.json').write_bytes(dep_lang)

        # PortCatalog propagation into consumer client lane.
        dep_run_receipt = self.root / 'dep-validation-run.json'
        dep_audit_path = self.root / 'dep-log-audit.json'
        # Even a historically green v2 catalog must only propagate attribution.
        old = dict(dep_audit, runtimeWarningPolicy='verified-upstream-and-vanilla.v2',
                   passed=True, findingCount=0, findings=[], allowedConditions=self.blocked_origins(dep_audit))
        old['allowedConditionCount'] = len(old['allowedConditions'])
        dep_audit_path.write_text(json.dumps(old), encoding='utf-8')
        dep_run_receipt.write_text(json.dumps(dict(passed=True, artifacts=dict(logAuditReceipt=dict(path=str(dep_audit_path), sha256=sha(dep_audit_path.read_bytes()))))), encoding='utf-8')
        dep_acceptance = self.root / 'dep-acceptance.json'
        dep_acceptance.write_text(json.dumps(dict(lanes=dict(client=dict(passed=True, receipt=dict(path=str(dep_run_receipt), sha256=sha(dep_run_receipt.read_bytes())))))), encoding='utf-8')
        catalog = self.root / 'ports.json'
        catalog.write_text(json.dumps(dict(schemaVersion=1, candidates=[dict(
            sha256=dep_sha, validationReceipt='dep-acceptance.json',
            validationReceiptSha256=sha(dep_acceptance.read_bytes()))])), encoding='utf-8')

        consumer_jar = self.root / 'consumer.jar'
        consumer_jar.write_bytes(jar_bytes({'META-INF/marker': b'ok'}))
        consumer_harness = dict(target=dict(
            modId='consumer', loadedJarPath=str(consumer_jar), jarSha256=sha(consumer_jar.read_bytes()),
            runtimeModJarInventory=[
                dict(modId='consumer', path=str(consumer_jar), sha256=sha(consumer_jar.read_bytes()), regularJar=True),
                dict(modId='example', path=str(dep_jar), sha256=dep_sha, regularJar=True),
            ]))
        c_res, c_audit = self._run_client_audit(dep_console, dep_game, consumer_harness, port_catalog=catalog)
        self.assertNotEqual(c_res.returncode, 0, c_res.stdout + c_res.stderr)
        self.assertEqual(self.blocked_origins(c_audit)[0]['evidence']['loadedJarOrigin'], 'runtimeModJarInventory')

        # Shadowing a dependency resource from consumer JAR is refused.
        consumer_jar.write_bytes(jar_bytes({'assets/example/sounds.json': dep_sounds}))
        consumer_harness['target']['jarSha256'] = sha(consumer_jar.read_bytes())
        consumer_harness['target']['runtimeModJarInventory'][0]['sha256'] = consumer_harness['target']['jarSha256']
        sh_res, sh_audit = self._run_client_audit([dep_console[0]], [dep_game[0]], consumer_harness, port_catalog=catalog)
        self.assertNotEqual(sh_res.returncode, 0)
        self.assertIn('shadowed by loaded JAR consumer', ' '.join(sh_audit['findings'][0]['refusedBecause']))

    def test_dynamic_inherited_missing_item_model_and_port_catalog_propagation(self):
        dep_dir = self.root / 'dep-item-input'
        (dep_dir / 'src/main/resources/assets/example').mkdir(parents=True)
        dep_jar = self.root / 'dep-item.jar'
        dep_jar.write_bytes(jar_bytes({'META-INF/marker': b'ok'}))
        dep_sha = sha(dep_jar.read_bytes())

        baseline = self.root / 'accepted-item-runClient.log'
        baseline.write_text('\n'.join([
            '[08:52:00] [main/DEBUG] [ne.ne.fm.lo.mo.ModFileInfo/LOADING]: Found valid mod file example.jar with {example} mods - versions {1.0}',
            "[08:52:02] [Worker-Main-15/WARN] [minecraft/ModelBakery]: Unable to load model: 'example:item/descriptive_item' referenced from: example:item/descriptive_item: java.io.FileNotFoundException: example:models/item/descriptive_item.json",
        ]) + '\n', encoding='utf-8')
        console = ['[18:39:03] [Render thread/WARN] [minecraft/ModelManager]: Missing item model for location example:descriptive_item']
        game = ['[30Nov2026 18:39:03.100] [Render thread/WARN] [net.minecraft.client.resources.model.ModelManager/]: Missing item model for location example:descriptive_item']
        dep_harness = dict(target=dict(modId='example', loadedJarPath=str(dep_jar), jarSha256=dep_sha))

        result, dep_audit = self._run_client_audit(console, game, dep_harness, accepted_client_log=baseline, input_module=dep_dir)
        self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(len(self.blocked_origins(dep_audit)), 1)
        ev = self.blocked_origins(dep_audit)[0]['evidence']
        self.assertEqual(ev['absentEntries'], ['assets/example/items/descriptive_item.json', 'assets/example/models/item/descriptive_item.json'])
        self.assertEqual(ev['platformEventRename']['rule'], 'vanilla-1211-modelbakery-missing-item-model-to-2612-modelmanager')
        self.assertEqual(ev['platformEventRename']['item'], 'example:descriptive_item')

        # Propagate through PortCatalog into a consumer client lane.
        dep_run_receipt = self.root / 'dep-item-validation-run.json'
        dep_audit_path = self.root / 'dep-item-log-audit.json'
        # Even a historically green v2 catalog must only propagate attribution.
        old = dict(dep_audit, runtimeWarningPolicy='verified-upstream-and-vanilla.v2',
                   passed=True, findingCount=0, findings=[], allowedConditions=self.blocked_origins(dep_audit))
        old['allowedConditionCount'] = len(old['allowedConditions'])
        dep_audit_path.write_text(json.dumps(old), encoding='utf-8')
        dep_run_receipt.write_text(json.dumps(dict(passed=True, artifacts=dict(logAuditReceipt=dict(path=str(dep_audit_path), sha256=sha(dep_audit_path.read_bytes()))))), encoding='utf-8')
        dep_acceptance = self.root / 'dep-item-acceptance.json'
        dep_acceptance.write_text(json.dumps(dict(lanes=dict(client=dict(passed=True, receipt=dict(path=str(dep_run_receipt), sha256=sha(dep_run_receipt.read_bytes())))))), encoding='utf-8')
        catalog = self.root / 'item-ports.json'
        catalog.write_text(json.dumps(dict(schemaVersion=1, candidates=[dict(
            sha256=dep_sha, validationReceipt='dep-item-acceptance.json',
            validationReceiptSha256=sha(dep_acceptance.read_bytes()))])), encoding='utf-8')

        consumer_jar = self.root / 'consumer-item.jar'
        consumer_jar.write_bytes(jar_bytes({'META-INF/marker': b'ok'}))
        consumer_harness = dict(target=dict(
            modId='consumer', loadedJarPath=str(consumer_jar), jarSha256=sha(consumer_jar.read_bytes()),
            runtimeModJarInventory=[
                dict(modId='consumer', path=str(consumer_jar), sha256=sha(consumer_jar.read_bytes()), regularJar=True),
                dict(modId='example', path=str(dep_jar), sha256=dep_sha, regularJar=True),
            ]))
        c_res, c_audit = self._run_client_audit(console, game, consumer_harness, port_catalog=catalog)
        self.assertNotEqual(c_res.returncode, 0, c_res.stdout + c_res.stderr)

        # If target JAR actually defines the model/item entry, audit must refuse.
        dep_jar.write_bytes(jar_bytes({'assets/example/items/descriptive_item.json': b'{}'}))
        dep_harness['target']['jarSha256'] = sha(dep_jar.read_bytes())
        bad_res, bad_audit = self._run_client_audit(console, game, dep_harness, accepted_client_log=baseline, input_module=dep_dir)
        self.assertNotEqual(bad_res.returncode, 0)
        self.assertIn('target JAR holds assets/example/items/descriptive_item.json', ' '.join(bad_audit['findings'][0]['refusedBecause']))

    def test_external_dependency_dev_mixin_refmap_in_runtime_lanes(self):
        dep_bytes = jar_bytes({
            'META-INF/neoforge.mods.toml': b'modLoader="javafml"\n[[mods]]\nmodId="extlib"\nversion="1.0"\n[[mixins]]\nconfig="extlib.mixins.json"\n',
            'extlib.mixins.json': b'{"package":"org.example.extlib.mixin","refmap":"extlib.refmap.json"}',
        })
        dep_jar = self.root / 'extlib.jar'
        dep_jar.write_bytes(dep_bytes)
        dep_sha = sha(dep_bytes)

        # Case 1: external dependency in runtimeModJarInventory (server lane)
        cand_jar = self.root / 'cand-ext.jar'
        cand_jar.write_bytes(jar_bytes({'META-INF/neoforge.mods.toml': b'[[mods]]\nmodId="example"\nversion="1"\n'}))
        cand_sha = sha(cand_jar.read_bytes())
        refmap_line = "[00:00:05] [main/WARN] [mixin/]: Reference map 'extlib.refmap.json' for extlib.mixins.json could not be read. If this is a development environment you can ignore this message"
        game_header = [
            '[01Nov2026 00:00:00.000] [main/INFO] [net.neoforged.fml.loading.FMLLoader/]: Starting FancyModLoader version 11.0.15 (SERVER in DEV)',
            '[01Nov2026 00:00:01.000] [main/INFO] [net.neoforged.fml.loading.FMLLoader/]: Building game content classloader:',
            f' - example (jar(mods/target-under-test.jar))',
            f' - extlib (jar({dep_jar.as_posix()}))',
            '[01Nov2026 00:00:01.050] [main/INFO] [net.neoforged.fml.loading.FMLLoader/]: Built game content classloader in 5ms',
            f'[01Nov2026 00:00:05.100] [main/WARN] [mixin/]: Reference map \'extlib.refmap.json\' for extlib.mixins.json could not be read. If this is a development environment you can ignore this message',
        ]
        harness = dict(target=dict(
            modId='example', loadedJarPath=str(cand_jar), jarSha256=cand_sha,
            runtimeModJarInventory=[
                dict(modId='example', path=str(cand_jar), sha256=cand_sha, regularJar=True),
                dict(modId='extlib', path=str(dep_jar), sha256=dep_sha, regularJar=True),
            ]))
        res, audit_doc = self.run_audit('server', SERVER_MARKERS + [refmap_line], harness_extra=harness, game_log=game_header)
        self.assertNotEqual(res.returncode, 0, res.stdout + res.stderr)
        self.assertEqual(self.blocked_origins(audit_doc)[0]['evidence']['origin'], 'runtimeModJarInventory')
        self.assertEqual(self.blocked_origins(audit_doc)[0]['evidence']['depModId'], 'extlib')

        # Case 2: external dependency embedded via jarJar inside target-under-test.jar (gametest lane)
        jarjar_cand = self.root / 'cand-jarjar.jar'
        jarjar_cand.write_bytes(jar_bytes({
            'META-INF/neoforge.mods.toml': b'[[mods]]\nmodId="example"\nversion="1"\n',
            'META-INF/jarjar/extlib.jar': dep_bytes,
        }))
        jarjar_sha = sha(jarjar_cand.read_bytes())
        jarjar_game = [
            '[01Nov2026 00:00:00.000] [main/INFO] [net.neoforged.fml.loading.FMLLoader/]: Starting FancyModLoader version 11.0.15 (SERVER in DEV)',
            '[01Nov2026 00:00:01.000] [main/INFO] [net.neoforged.fml.loading.FMLLoader/]: Building game content classloader:',
            ' - example (jar(mods/target-under-test.jar))',
            ' - extlib (jar(mods/target-under-test.jar > extlib.jar))',
            '[01Nov2026 00:00:01.050] [main/INFO] [net.neoforged.fml.loading.FMLLoader/]: Built game content classloader in 5ms',
            "[01Nov2026 00:00:05.100] [main/WARN] [mixin/]: Reference map 'extlib.refmap.json' for extlib.mixins.json could not be read. If this is a development environment you can ignore this message",
        ]
        jarjar_harness = dict(target=dict(modId='example', loadedJarPath=str(jarjar_cand), jarSha256=jarjar_sha))
        j_res, j_audit = self.run_audit('gametest', GAMETEST_MARKERS + [refmap_line], harness_extra=jarjar_harness, game_log=jarjar_game)
        self.assertNotEqual(j_res.returncode, 0, j_res.stdout + j_res.stderr)
        self.assertEqual(self.blocked_origins(j_audit)[0]['evidence']['origin'], 'targetJarJar')
        self.assertEqual(self.blocked_origins(j_audit)[0]['evidence']['nestedSha256'], dep_sha)

        # FML also exposes the extracted JarJar dependency in the runtime inventory.
        jarjar_harness['target']['runtimeModJarInventory'] = [
            dict(modId='extlib', path=str(dep_jar), sha256=dep_sha, regularJar=True)
        ]
        duplicate_res, duplicate_audit = self.run_audit(
            'gametest', GAMETEST_MARKERS + [refmap_line], harness_extra=jarjar_harness, game_log=jarjar_game
        )
        self.assertNotEqual(duplicate_res.returncode, 0, duplicate_res.stdout + duplicate_res.stderr)
        self.assertEqual(len(self.blocked_origins(duplicate_audit)), 1)
        self.assertEqual(self.blocked_origins(duplicate_audit)[0]['evidence']['origin'], 'targetJarJar')

        # A different archive byte stream claiming the same config is still ambiguous.
        other_bytes = jar_bytes({
            'META-INF/neoforge.mods.toml': b'[[mods]]\nmodId="extlib"\n[[mixins]]\nconfig="extlib.mixins.json"\n',
            'extlib.mixins.json': b'{"refmap":"extlib.refmap.json"}',
        })
        other_jar = self.root / 'other-extlib.jar'
        other_jar.write_bytes(other_bytes)
        jarjar_harness['target']['runtimeModJarInventory'][0].update(path=str(other_jar), sha256=sha(other_bytes))
        conflict_res, conflict_audit = self.run_audit(
            'gametest', GAMETEST_MARKERS + [refmap_line], harness_extra=jarjar_harness, game_log=jarjar_game
        )
        self.assertNotEqual(conflict_res.returncode, 0)
        self.assertIn('ambiguous external dependency owners', ' '.join(conflict_audit['findings'][0]['refusedBecause']))

        # Case 3: candidate ships the mixin config itself -> refused!
        bad_cand = self.root / 'cand-own.jar'
        bad_cand.write_bytes(jar_bytes({
            'META-INF/neoforge.mods.toml': b'[[mods]]\nmodId="example"\n[[mixins]]\nconfig="extlib.mixins.json"\n',
            'extlib.mixins.json': b'{"refmap":"extlib.refmap.json"}',
        }))
        bad_harness = dict(target=dict(
            modId='example', loadedJarPath=str(bad_cand), jarSha256=sha(bad_cand.read_bytes()),
            runtimeModJarInventory=[dict(modId='extlib', path=str(dep_jar), sha256=dep_sha, regularJar=True)]))
        b_res, b_audit = self.run_audit('server', SERVER_MARKERS + [refmap_line], harness_extra=bad_harness, game_log=game_header)
        self.assertNotEqual(b_res.returncode, 0)
        self.assertIn('target JAR defines or declares mixin config extlib.mixins.json', ' '.join(b_audit['findings'][0]['refusedBecause']))

    def test_unpopulated_optional_tag_recipe_placement_in_runtime_lanes(self):
        if str(REPO_SCRIPTS) not in sys.path:
            sys.path.insert(0, str(REPO_SCRIPTS))
        import verify_neo2612_acceptance as vna

        recipe_bytes = json.dumps({
            'type': 'minecraft:crafting_shaped',
            'key': {'A': '#forge:berries', 'B': 'minecraft:stick'},
            'pattern': ['AB'],
            'result': {'id': 'example:berry_snack', 'count': 1},
        }).encode('utf-8')
        empty_tag = json.dumps({'replace': False, 'values': []}).encode('utf-8')
        cand_jar = self.root / 'cand-empty-tag.jar'
        cand_jar.write_bytes(jar_bytes({
            'META-INF/neoforge.mods.toml': b'[[mods]]\nmodId="example"\nversion="1"\n',
            'data/example/recipe/berry_snack.json': recipe_bytes,
            'data/forge/tags/item/berries.json': empty_tag,
        }))
        cand_sha = sha(cand_jar.read_bytes())
        warn_line = "[00:00:05] [main/WARN] [minecraft/RecipeManager]: Recipe example:berry_snack can't be placed due to empty ingredients and will be ignored"
        game_log = [
            "[01Nov2026 00:00:05.100] [main/WARN] [net.minecraft.world.item.crafting.RecipeManager/]: Recipe example:berry_snack can't be placed due to empty ingredients and will be ignored",
        ]
        harness = dict(target=dict(
            modId='example', loadedJarPath=str(cand_jar), jarSha256=cand_sha,
            runtimeModJarInventory=[dict(modId='example', path=str(cand_jar), sha256=cand_sha, regularJar=True)],
        ))

        res, audit_doc = self.run_audit('server', SERVER_MARKERS + [warn_line], harness_extra=harness, game_log=game_log)
        self.assertNotEqual(res.returncode, 0, res.stdout + res.stderr)
        ev = self.blocked_origins(audit_doc)[0]['evidence']
        self.assertEqual(ev['kind'], 'unpopulated-optional-tag-recipe-placement')
        self.assertEqual(ev['emptyTagId'], 'forge:berries')
        vna.verify_empty_tag_recipe_placement_conditions(dict(audit_doc, allowedConditions=self.blocked_origins(audit_doc)), None, harness, 'server', cand_sha, 'example')

        # Refused if another JAR populates the tag
        dep_jar = self.root / 'dep-berries.jar'
        dep_jar.write_bytes(jar_bytes({'data/forge/tags/item/berries.json': json.dumps({'replace': False, 'values': ['minecraft:sweet_berries']}).encode('utf-8')}))
        dep_sha = sha(dep_jar.read_bytes())
        pop_harness = dict(target=dict(
            modId='example', loadedJarPath=str(cand_jar), jarSha256=cand_sha,
            runtimeModJarInventory=[
                dict(modId='example', path=str(cand_jar), sha256=cand_sha, regularJar=True),
                dict(modId='dep', path=str(dep_jar), sha256=dep_sha, regularJar=True),
            ],
        ))
        p_res, p_audit = self.run_audit('server', SERVER_MARKERS + [warn_line], harness_extra=pop_harness, game_log=game_log)
        self.assertNotEqual(p_res.returncode, 0)
        self.assertIn('no empty optional item tag fallback proven unpopulated', ' '.join(p_audit['findings'][0]['refusedBecause']))

        # Refused if recipe tag in candidate is non-empty
        cand_jar.write_bytes(jar_bytes({
            'META-INF/neoforge.mods.toml': b'[[mods]]\nmodId="example"\nversion="1"\n',
            'data/example/recipe/berry_snack.json': recipe_bytes,
            'data/forge/tags/item/berries.json': json.dumps({'replace': False, 'values': ['minecraft:sweet_berries']}).encode('utf-8'),
        }))
        cand_sha2 = sha(cand_jar.read_bytes())
        bad_harness = dict(target=dict(modId='example', loadedJarPath=str(cand_jar), jarSha256=cand_sha2))
        n_res, _ = self.run_audit('server', SERVER_MARKERS + [warn_line], harness_extra=bad_harness, game_log=game_log)
        self.assertNotEqual(n_res.returncode, 0)

        # Refused if recipe does not reference the tag at all
        other_recipe = json.dumps({
            'type': 'minecraft:crafting_shaped',
            'key': {'A': 'minecraft:stick'},
            'pattern': ['A'],
            'result': {'id': 'example:berry_snack', 'count': 1},
        }).encode('utf-8')
        cand_jar.write_bytes(jar_bytes({
            'META-INF/neoforge.mods.toml': b'[[mods]]\nmodId="example"\nversion="1"\n',
            'data/example/recipe/berry_snack.json': other_recipe,
            'data/forge/tags/item/berries.json': empty_tag,
        }))
        cand_sha3 = sha(cand_jar.read_bytes())
        no_tag_harness = dict(target=dict(modId='example', loadedJarPath=str(cand_jar), jarSha256=cand_sha3))
        t_res, t_audit = self.run_audit('server', SERVER_MARKERS + [warn_line], harness_extra=no_tag_harness, game_log=game_log)
        self.assertNotEqual(t_res.returncode, 0)
        self.assertIn('references no non-vanilla ingredient tag', ' '.join(t_audit['findings'][0]['refusedBecause']))

        # Acceptance verifier detects evidence tampering
        cand_jar.write_bytes(jar_bytes({
            'META-INF/neoforge.mods.toml': b'[[mods]]\nmodId="example"\nversion="1"\n',
            'data/example/recipe/berry_snack.json': recipe_bytes,
            'data/forge/tags/item/berries.json': empty_tag,
        }))
        self.blocked_origins(audit_doc)[0]['evidence']['emptyTagSha256'] = '0' * 64
        with self.assertRaises(ValueError):
            vna.verify_empty_tag_recipe_placement_conditions(dict(audit_doc, allowedConditions=self.blocked_origins(audit_doc)), None, harness, 'server', cand_sha, 'example')

    def test_dynamic_inherited_blockstate_variant_atlas_mip_drop_and_model_texture(self):
        if str(REPO_SCRIPTS) not in sys.path:
            sys.path.insert(0, str(REPO_SCRIPTS))
        import verify_neo2612_acceptance as vna

        mod_dir = self.root / 'example-input'
        (mod_dir / 'src/main/resources/assets/example/blockstates').mkdir(parents=True)
        (mod_dir / 'src/main/resources/assets/example/models/block').mkdir(parents=True)
        (mod_dir / 'src/main/resources/assets/example/textures/block').mkdir(parents=True)

        bs_bytes = json.dumps({
            'variants': {
                'facing=north,state=0': {'model': 'example:block/gadget_on'},
            },
        }).encode('utf-8')
        model_bytes = json.dumps({
            'textures': {
                '1': 'example:block/odd_tex',
                'particle': 'missing_particle_sprite',
            },
        }).encode('utf-8')
        png_bytes = self._png_ihdr(17, 17)
        (mod_dir / 'src/main/resources/assets/example/blockstates/gadget.json').write_bytes(bs_bytes)
        (mod_dir / 'src/main/resources/assets/example/models/block/gadget_on.json').write_bytes(model_bytes)
        (mod_dir / 'src/main/resources/assets/example/textures/block/odd_tex.png').write_bytes(png_bytes)

        jar_path = self.root / 'example-cand.jar'
        jar_path.write_bytes(jar_bytes({
            'META-INF/neoforge.mods.toml': b'[[mods]]\nmodId="example"\nversion="1.0"\n',
            'assets/example/blockstates/gadget.json': bs_bytes,
            'assets/example/models/block/gadget_on.json': model_bytes,
            'assets/example/textures/block/odd_tex.png': png_bytes,
        }))
        jar_sha = sha(jar_path.read_bytes())

        baseline = self.root / 'accepted-example-runClient.log'
        baseline.write_text('\n'.join([
            '[08:58:48] [main/DEBUG] [ne.ne.fm.lo.mo.ModFileInfo/LOADING]: Found valid mod file example.jar with {example} mods - versions {1.0}',
            '[08:59:00] [Worker-Main-5/WARN] [minecraft/SpriteLoader]: Texture example:block/odd_tex with size 17x17 limits mip level from 4 to 0',
            "[08:59:00] [Worker-Main-4/WARN] [minecraft/BlockStateModelLoader]: Exception loading blockstate definition: 'example:blockstates/gadget.json' missing model for variant: 'example:gadget#facing=south,state=2'",
            '[08:59:01] [Worker-Main-4/WARN] [minecraft/ModelManager]: Missing textures in model example:gadget#facing=north,state=0:',
            '    minecraft:textures/atlas/blocks.png:minecraft:missing_particle_sprite',
        ]) + '\n', encoding='utf-8')

        console = [
            '[03:08:54] [resourceLoad/WARN] [minecraft/SpriteLoader]: Texture example:block/odd_tex with size 17x17 limits mip level from 4 to 0',
            '[03:08:54] [resourceLoad/WARN] [minecraft/SpriteLoader]: minecraft:textures/atlas/blocks.png: dropping miplevel from 4 to 0, because of minimum power of two: 1',
            "[03:08:54] [resourceLoad/WARN] [minecraft/ModelManager]: Missing model for variant: 'Block{example:gadget}[facing=south,state=2]'",
            '[03:08:54] [resourceLoad/WARN] [minecraft/ModelManager]: Missing textures in model example:block/gadget_on:',
            '    minecraft:missing_particle_sprite',
        ]
        game = [
            '[01Dec2026 03:08:54.100] [resourceLoad/WARN] [net.minecraft.client.renderer.texture.SpriteLoader/]: Texture example:block/odd_tex with size 17x17 limits mip level from 4 to 0',
            '[01Dec2026 03:08:54.101] [resourceLoad/WARN] [net.minecraft.client.renderer.texture.SpriteLoader/]: minecraft:textures/atlas/blocks.png: dropping miplevel from 4 to 0, because of minimum power of two: 1',
            "[01Dec2026 03:08:54.102] [resourceLoad/WARN] [net.minecraft.client.resources.model.ModelManager/]: Missing model for variant: 'Block{example:gadget}[facing=south,state=2]'",
            '[01Dec2026 03:08:54.103] [resourceLoad/WARN] [net.minecraft.client.resources.model.ModelManager/]: Missing textures in model example:block/gadget_on:',
            '    minecraft:missing_particle_sprite',
        ]
        harness = dict(target=dict(
            modId='example', loadedJarPath=str(jar_path), jarSha256=jar_sha,
            runtimeModJarInventory=[dict(modId='example', path=str(jar_path), sha256=jar_sha, regularJar=True)],
        ))

        res, audit_doc = self._run_client_audit(console, game, harness, accepted_client_log=baseline, input_module=mod_dir)
        self.assertNotEqual(res.returncode, 0, res.stdout + res.stderr)
        self.assertEqual(len(self.blocked_origins(audit_doc)), 4)
        vna.verify_records(audit_doc)
        vna.verify_inherited_log_conditions(dict(audit_doc, allowedConditions=self.blocked_origins(audit_doc)), 'client', jar_sha, 'example', harness)
        vna.verify_missing_model_texture_conditions(dict(audit_doc, allowedConditions=self.blocked_origins(audit_doc)), harness, 'client', jar_sha, 'example')

        # Negative 1: missing variant is actually present in blockstate JSON -> refused
        bad_bs = json.dumps({
            'variants': {
                'facing=north,state=0': {'model': 'example:block/gadget_on'},
                'state=2,facing=south': {'model': 'example:block/gadget_on'},
            },
        }).encode('utf-8')
        (mod_dir / 'src/main/resources/assets/example/blockstates/gadget.json').write_bytes(bad_bs)
        jar_path.write_bytes(jar_bytes({
            'META-INF/neoforge.mods.toml': b'[[mods]]\nmodId="example"\nversion="1.0"\n',
            'assets/example/blockstates/gadget.json': bad_bs,
            'assets/example/models/block/gadget_on.json': model_bytes,
            'assets/example/textures/block/odd_tex.png': png_bytes,
        }))
        harness['target']['jarSha256'] = sha(jar_path.read_bytes())
        bad_bs_res, bad_bs_audit = self._run_client_audit(console, game, harness, accepted_client_log=baseline, input_module=mod_dir)
        self.assertNotEqual(bad_bs_res.returncode, 0)
        self.assertIn("already defines variant 'facing=south,state=2'", ' '.join(bad_bs_audit['findings'][0]['refusedBecause']))

        # Restore blockstate; Negative 2: missing texture exists in JAR -> refused
        (mod_dir / 'src/main/resources/assets/example/blockstates/gadget.json').write_bytes(bs_bytes)
        jar_path.write_bytes(jar_bytes({
            'META-INF/neoforge.mods.toml': b'[[mods]]\nmodId="example"\nversion="1.0"\n',
            'assets/example/blockstates/gadget.json': bs_bytes,
            'assets/example/models/block/gadget_on.json': model_bytes,
            'assets/example/textures/block/odd_tex.png': png_bytes,
            'assets/minecraft/textures/missing_particle_sprite.png': png_bytes,
        }))
        harness['target']['jarSha256'] = sha(jar_path.read_bytes())
        bad_tex_res, bad_tex_audit = self._run_client_audit(console, game, harness, accepted_client_log=baseline, input_module=mod_dir)
        self.assertNotEqual(bad_tex_res.returncode, 0)
        self.assertIn('target JAR holds assets/minecraft/textures/missing_particle_sprite.png', ' '.join(bad_tex_audit['findings'][0]['refusedBecause']))

        # Positive 2: ExtraFaceData block_light=15/sky_light=15 -> light_emission=15 migration + CRLF/tab reformatting
        emissive_input_text = (
            '{\r\n\t"textures": {\r\n\t\t"1": "example:block/odd_tex",\r\n\t\t"particle": "missing_particle_sprite"\r\n\t},\r\n'
            '\t"elements": [\r\n\t\t{"from": [0, 0, 0], "to": [16, 8, 16], "faces": {"north": {"uv": [0, 0, 16, 8], "texture": "#1", '
            '"neoforge_data": {"color": "FFFFFFFF", "block_light": 15, "sky_light": 15}}}}\r\n\t]\r\n}'
        ).encode('utf-8')
        emissive_jar_bytes = json.dumps({
            'textures': {'1': 'example:block/odd_tex', 'particle': 'missing_particle_sprite'},
            'elements': [{'from': [0, 0, 0], 'to': [16, 8, 16], 'faces': {'north': {'uv': [0, 0, 16, 8], 'texture': '#1', 'neoforge_data': {'color': 'FFFFFFFF', 'light_emission': 15}}}}],
        }, indent=4).encode('utf-8')
        (mod_dir / 'src/main/resources/assets/example/models/block/gadget_on.json').write_bytes(emissive_input_text)
        jar_path.write_bytes(jar_bytes({
            'META-INF/neoforge.mods.toml': b'[[mods]]\nmodId="example"\nversion="1.0"\n',
            'assets/example/blockstates/gadget.json': bs_bytes,
            'assets/example/models/block/gadget_on.json': emissive_jar_bytes,
            'assets/example/textures/block/odd_tex.png': png_bytes,
        }))
        mig_sha = sha(jar_path.read_bytes())
        harness['target']['jarSha256'] = mig_sha
        harness['target']['runtimeModJarInventory'] = [dict(modId='example', path=str(jar_path), sha256=mig_sha, regularJar=True)]
        mig_res, mig_audit = self._run_client_audit(console, game, harness, accepted_client_log=baseline, input_module=mod_dir)
        self.assertNotEqual(mig_res.returncode, 0, mig_res.stdout + mig_res.stderr)
        vna.verify_records(mig_audit)
        vna.verify_missing_model_texture_conditions(dict(mig_audit, allowedConditions=self.blocked_origins(mig_audit)), harness, 'client', mig_sha, 'example')

        # Negative 3: Non-ExtraFaceData change in migrated model JSON -> refused by both scripts
        tampered_jar_bytes = json.dumps({
            'textures': {'1': 'example:block/other_tex', 'particle': 'missing_particle_sprite'},
            'elements': [{'from': [0, 0, 0], 'to': [16, 8, 16], 'faces': {'north': {'uv': [0, 0, 16, 8], 'texture': '#1', 'neoforge_data': {'color': 'FFFFFFFF', 'light_emission': 15}}}}],
        }, indent=4).encode('utf-8')
        jar_path.write_bytes(jar_bytes({
            'META-INF/neoforge.mods.toml': b'[[mods]]\nmodId="example"\nversion="1.0"\n',
            'assets/example/blockstates/gadget.json': bs_bytes,
            'assets/example/models/block/gadget_on.json': tampered_jar_bytes,
            'assets/example/textures/block/odd_tex.png': png_bytes,
        }))
        bad_mig_sha = sha(jar_path.read_bytes())
        harness['target']['jarSha256'] = bad_mig_sha
        harness['target']['runtimeModJarInventory'] = [dict(modId='example', path=str(jar_path), sha256=bad_mig_sha, regularJar=True)]
        t_res, t_audit = self._run_client_audit(console, game, harness, accepted_client_log=baseline, input_module=mod_dir)
        self.assertNotEqual(t_res.returncode, 0)
        self.assertIn('differs from 1.21.1 input', ' '.join(t_audit['findings'][0]['refusedBecause']))


if __name__ == '__main__':
    unittest.main()
