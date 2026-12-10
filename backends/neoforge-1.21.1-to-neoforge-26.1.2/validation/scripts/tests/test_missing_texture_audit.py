"""Client lane: a 26.1.2 missing-texture WARN passes only per (model, texture) pair whose texture the accepted 1.21.1 log misses too."""
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
PWSH = shutil.which('pwsh')
MARKERS = '\n'.join([
    '[ExactJarValidation] PASS target-jar-origin',
    '[ExactJarValidation] PASS client-world-ready',
    '[ExactJarValidation] PASS creative-inventory-rendered',
    '[ExactJarValidation] PASS mod-creative-tabs-all-rows-rendered',
    '[ExactJarValidation] client receipt sealed',
]) + '\n'
BASELINE_MODEL = 'smc:potato_server#active=true,facing=west,potato_state=0'
BASELINE_TEXTURE = 'minecraft:textures/atlas/blocks.png:minecraft:potato_server_block_front_on'
BASELINE = ('[11:40:07] [Worker-Main-15/INFO] [minecraft/ModelManager]: unrelated\n'
            f'[11:40:07] [Worker-Main-15/WARN] [minecraft/ModelManager]: Missing textures in model {BASELINE_MODEL}:\n'
            f'    {BASELINE_TEXTURE}\n')
WARN = ('[12:00:00] [Worker-Main-3/WARN] [minecraft/ModelManager]: Missing textures in model smc:block/potato_server_on:\n'
        '    minecraft:potato_server_block_front_on\n')


@unittest.skipUnless(PWSH, 'PowerShell 7 is required')
class MissingTextureAuditTests(unittest.TestCase):
    def audit(self, log, textures=('minecraft:potato_server_block_front_on',), baseline_root=True, line=2):
        """Runs the client-lane audit with one missingTextures condition; returns (exit code, receipt or None, output)."""
        with tempfile.TemporaryDirectory(prefix='modporter-texture-audit-') as directory:
            root = Path(directory)
            (root / 'scripts').mkdir()
            (root / 'config').mkdir()
            (root / 'baseline').mkdir()
            shutil.copy(ROOT / 'scripts/Test-ValidationLogs.ps1', root / 'scripts')
            baseline = root / 'baseline/starmeowcraft-runClient.log'
            baseline.write_bytes(BASELINE.encode('utf-8'))
            policy = json.loads((ROOT / 'config/known-log-conditions.json').read_text(encoding='utf-8'))
            policy['conditions'].append({
                'id': 'test-1211-missing-texture', 'lanes': ['client'], 'matchKind': 'missingTextures',
                'value': 'smc:block/potato_server_on', 'textures': list(textures),
                'baseline': {'log': baseline.name, 'sha256': hashlib.sha256(baseline.read_bytes()).hexdigest(), 'line': line,
                             'model': BASELINE_MODEL, 'textures': [BASELINE_TEXTURE]},
                'provenance': 'test fixture', 'reason': 'the accepted 1.21.1 client log misses the same texture'})
            (root / 'config/known-log-conditions.json').write_text(json.dumps(policy), encoding='utf-8')
            (root / 'runtime.log').write_text(log + MARKERS, encoding='utf-8')
            (root / 'harness.json').write_text(json.dumps({
                'allScenariosPassed': True, 'requestedScenarios': ['client'], 'observedScenarios': ['client']}), encoding='utf-8')
            command = [PWSH, '-NoProfile', '-File', str(root / 'scripts/Test-ValidationLogs.ps1'), '-Lane', 'client',
                       '-LogPath', str(root / 'runtime.log'), '-HarnessReceiptPath', str(root / 'harness.json'),
                       '-OutputPath', str(root / 'audit.json')]
            if baseline_root:
                command += ['-BaselineLogRoot', str(root / 'baseline')]
            result = subprocess.run(command, capture_output=True, text=True, stdin=subprocess.DEVNULL,
                                    creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
            audit = root / 'audit.json'
            receipt = json.loads(audit.read_text(encoding='utf-8-sig')) if audit.exists() else None
            return result.returncode, receipt, result.stdout + result.stderr

    def test_pair_backed_by_the_same_1211_texture_still_blocks(self):
        code, receipt, output = self.audit(WARN)
        self.assertNotEqual(code, 0, output)
        self.assertEqual(receipt['allowedConditions'], [])
        self.assertEqual(receipt['findings'][0]['conditionId'], 'test-1211-missing-texture')
        self.assertIn('minecraft:potato_server_block_front_on', receipt['findings'][0]['text'])
        self.assertIn('provenance', receipt['findings'][0])

    def test_every_texture_of_the_warn_needs_its_pair(self):
        code, receipt, output = self.audit(WARN + '    minecraft:other_texture\n')
        self.assertNotEqual(code, 0, output)
        self.assertEqual([f['text'] for f in receipt['findings']],
                         ['Missing textures in model smc:block/potato_server_on: minecraft:potato_server_block_front_on',
                          'Missing textures in model smc:block/potato_server_on: minecraft:other_texture'])
        self.assertIn('the lane has no game log to compare with the 1.21.1 baseline',
                      receipt['findings'][1]['refusedBecause'])

    def test_another_model_is_not_covered(self):
        code, receipt, output = self.audit(WARN.replace('smc:block/potato_server_on', 'smc:block/potato_server_off'))
        self.assertNotEqual(code, 0, output)
        self.assertEqual(receipt['findingCount'], 1)

    def test_baseline_is_re_read(self):
        code, receipt, output = self.audit(WARN, baseline_root=False)
        self.assertNotEqual(code, 0, output)
        self.assertIn('no -BaselineLogRoot', receipt['findings'][0]['text'])
        code, receipt, output = self.audit(WARN, line=1)
        self.assertNotEqual(code, 0, output)
        self.assertIn('is not the missing-texture WARN', receipt['findings'][0]['text'])

    def test_condition_texture_must_be_missing_in_the_baseline(self):
        code, receipt, output = self.audit(WARN, textures=('minecraft:other_texture',))
        self.assertNotEqual(code, 0, output)
        self.assertIsNone(receipt)
        # PowerShell wraps the refusal; its first words name the condition check.
        self.assertIn('Missing-texture condition', output)


if __name__ == '__main__':
    unittest.main()
