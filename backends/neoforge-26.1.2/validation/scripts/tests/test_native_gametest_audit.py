"""Reject missing, failed or substituted native GameTest results."""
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
    '[ExactJarValidation] PASS native-gametest-smoke',
    '[ExactJarValidation] gametest receipt sealed',
    'All 1 required tests passed :)',
    'Game test server shutting down',
])
CASE = '<testcase name="exact_jar_validation:modporter_smoke" classname="minecraft:empty"/>'


@unittest.skipUnless(PWSH, 'PowerShell 7 is required')
class NativeGameTestAuditTests(unittest.TestCase):
    def audit(self, report, expected, log=MARKERS):
        with tempfile.TemporaryDirectory(prefix='modporter-gametest-audit-') as directory:
            root = Path(directory)
            (root / 'runtime.log').write_text(log, encoding='utf-8')
            (root / 'harness.json').write_text(json.dumps({
                'allScenariosPassed': True,
                'requestedScenarios': ['target-jar-origin', 'native-gametest-smoke'],
                'observedScenarios': ['target-jar-origin', 'native-gametest-smoke'],
            }), encoding='utf-8')
            if report is not None:
                (root / 'gametest-results.xml').write_text(report, encoding='utf-8')
            result = subprocess.run([
                PWSH, '-NoProfile', '-File', str(ROOT / 'scripts/Test-ValidationLogs.ps1'),
                '-Lane', 'gametest', '-LogPath', str(root / 'runtime.log'),
                '-HarnessReceiptPath', str(root / 'harness.json'),
                '-OutputPath', str(root / 'audit.json'),
            ], capture_output=True, text=True,
                creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
            receipt = json.loads((root / 'audit.json').read_text(encoding='utf-8-sig'))
            self.assertEqual(result.returncode == 0, expected, result.stdout + result.stderr)
            self.assertEqual(receipt['passed'], expected)
            if expected:
                self.assertEqual(receipt['nativeTestReport']['testCount'], 1)

    def test_exact_native_success(self):
        self.audit('<testsuite><testsuite>' + CASE + '</testsuite></testsuite>', True)

    def test_missing_native_report(self):
        self.audit(None, False)

    def test_native_failure_even_with_success_log(self):
        self.audit('<testsuite>' + CASE.replace('/>', '><failure message="failed"/></testcase>') + '</testsuite>', False)

    def test_substituted_test_id(self):
        self.audit('<testsuite>' + CASE.replace('modporter_smoke', 'different') + '</testsuite>', False)

    def test_duplicate_test(self):
        self.audit('<testsuite>' + CASE * 2 + '</testsuite>', False)

    def test_missing_native_completion_log(self):
        self.audit('<testsuite>' + CASE + '</testsuite>', False,
            MARKERS.replace('All 1 required tests passed :)', ''))

    def test_unknown_warning(self):
        self.audit('<testsuite>' + CASE + '</testsuite>', False,
            MARKERS + '\n[Server thread/WARN] [candidate]: Unexpected target warning')

    def test_prohibit_external_entities(self):
        self.audit('<!DOCTYPE testsuite [<!ENTITY external SYSTEM "file:///C:/secret">]><testsuite>'
            + CASE + '</testsuite>', False)


if __name__ == '__main__':
    unittest.main()
