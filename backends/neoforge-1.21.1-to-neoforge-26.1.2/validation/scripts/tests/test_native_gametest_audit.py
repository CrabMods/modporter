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
UPSTREAM_MARKERS = '\n'.join([
    '[ExactJarValidation] PASS target-jar-origin',
    '[ExactJarValidation] PASS native-gametest-upstream',
    '[ExactJarValidation] gametest receipt sealed',
    'All 2 required tests passed :)',
    'Game test server shutting down',
])
UPSTREAM = {
    'schemaVersion': 1, 'refused': False, 'reasons': [],
    'tests': [
        {'id': 'example:fills', 'structure': 'example:empty', 'required': True, 'timeoutTicks': 40},
        {'id': 'example:light', 'structure': 'example:light_empty', 'required': False, 'timeoutTicks': 2000},
    ],
}
UPSTREAM_CASES = ('<testcase name="example:fills" classname="example:empty"/>'
                  '<testcase name="example:light" classname="example:light_empty"/>')


@unittest.skipUnless(PWSH, 'PowerShell 7 is required')
class NativeGameTestAuditTests(unittest.TestCase):
    def audit(self, report, expected, log=MARKERS, upstream=None):
        with tempfile.TemporaryDirectory(prefix='modporter-gametest-audit-') as directory:
            root = Path(directory)
            (root / 'runtime.log').write_text(log, encoding='utf-8')
            scenario = 'native-gametest-upstream' if upstream is not None else 'native-gametest-smoke'
            (root / 'harness.json').write_text(json.dumps({
                'allScenariosPassed': True,
                'requestedScenarios': ['target-jar-origin', scenario],
                'observedScenarios': ['target-jar-origin', scenario],
            }), encoding='utf-8')
            if report is not None:
                (root / 'gametest-results.xml').write_text(report, encoding='utf-8')
            command = [
                PWSH, '-NoProfile', '-File', str(ROOT / 'scripts/Test-ValidationLogs.ps1'),
                '-Lane', 'gametest', '-LogPath', str(root / 'runtime.log'),
                '-HarnessReceiptPath', str(root / 'harness.json'),
                '-OutputPath', str(root / 'audit.json'),
            ]
            if upstream is not None:
                (root / 'gametest-expected.json').write_text(json.dumps(upstream), encoding='utf-8')
                command += ['-ExpectedGameTestsPath', str(root / 'gametest-expected.json')]
            result = subprocess.run(command, capture_output=True, text=True,
                creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
            receipt = json.loads((root / 'audit.json').read_text(encoding='utf-8-sig'))
            self.assertEqual(result.returncode == 0, expected, result.stdout + result.stderr)
            self.assertEqual(receipt['passed'], expected)
            if expected:
                self.assertEqual(receipt['nativeTestReport']['testCount'],
                                 1 if upstream is None else len(upstream['tests']))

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

    def test_datagen_conditions_never_apply_to_runtime_lanes(self):
        # A pinned development-dependency datagen condition (known-log-conditions schema 3) leaves this lane failing.
        self.audit('<testsuite>' + CASE + '</testsuite>', False,
            MARKERS + "\n[main/WARN] [mixin/]: Reference map 'iris.refmap.json' for mixins.iris.json could not be read. "
            'If this is a development environment you can ignore this message')

    def test_prohibit_external_entities(self):
        self.audit('<!DOCTYPE testsuite [<!ENTITY external SYSTEM "file:///C:/secret">]><testsuite>'
            + CASE + '</testsuite>', False)


    def upstream(self, cases, expected, log=UPSTREAM_MARKERS):
        self.audit('<testsuite><testsuite>' + cases + '</testsuite></testsuite>', expected, log, UPSTREAM)

    def test_every_upstream_test_passes_natively(self):
        self.upstream(UPSTREAM_CASES, True)

    def test_missing_upstream_test(self):
        self.upstream(UPSTREAM_CASES.split('/>')[0] + '/>', False)

    def test_skipped_optional_upstream_test(self):
        self.upstream(UPSTREAM_CASES.replace(
            'classname="example:light_empty"/>', 'classname="example:light_empty"><skipped message="optional"/></testcase>'), False)

    def test_failed_upstream_test(self):
        self.upstream(UPSTREAM_CASES.replace(
            'classname="example:empty"/>', 'classname="example:empty"><failure message="failed"/></testcase>'), False)

    def test_extra_or_substituted_upstream_test(self):
        self.upstream(UPSTREAM_CASES + '<testcase name="example:other" classname="example:empty"/>', False)
        self.upstream(UPSTREAM_CASES.replace('example:fills', 'example:fill'), False)

    def test_upstream_test_on_another_structure(self):
        self.upstream(UPSTREAM_CASES.replace('classname="example:empty"', 'classname="minecraft:empty"'), False)

    def test_duplicate_upstream_test(self):
        self.upstream(UPSTREAM_CASES + UPSTREAM_CASES.split('/>')[0] + '/>', False)

    def test_upstream_needs_upstream_markers(self):
        self.upstream(UPSTREAM_CASES, False, MARKERS)
        self.upstream(UPSTREAM_CASES, False, UPSTREAM_MARKERS.replace('All 2 required', 'All 1 required'))

    def test_smoke_report_cannot_satisfy_upstream(self):
        self.upstream(CASE, False)


if __name__ == '__main__':
    unittest.main()
