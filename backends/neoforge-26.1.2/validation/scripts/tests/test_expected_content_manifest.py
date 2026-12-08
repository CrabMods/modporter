"""An expected-content manifest lists its items, or proves none with noItemRegistrations and its proof."""
import copy
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
MANIFEST_SCRIPT = ROOT / 'scripts' / 'ExpectedContentManifest.ps1'
PWSH = shutil.which('pwsh')
SOURCE = {'repository': 'https://example.invalid/example.git', 'commit': 'a' * 40, 'derivation': 'test',
          'files': [{'path': 'example-forge/src/main/java/example/A.java', 'sha256': 'b' * 64},
                    {'path': 'example-forge/src/main/java/example/B.java', 'sha256': 'c' * 64}]}
ZERO = {'schemaVersion': 1, 'targetModId': 'example', 'derivationRule': 'modporter.registered-items.v1', 'source': SOURCE,
        'expectedRegisteredItemIds': [], 'iconEvidenceExceptions': [], 'noItemRegistrations': True,
        'noItemRegistrationProof': {'rule': 'modporter.no-item-registrations.v1', 'module': 'example-forge',
                                    'scannedRoot': 'example-forge/src/main/java', 'scannedFileCount': 2,
                                    'mechanismsAbsent': [{'id': 'registrate', 'description': 'd', 'sites': 0},
                                                         {'id': 'register-event', 'description': 'd', 'sites': 0}],
                                    'itemRegistryReads': []}}


@unittest.skipUnless(PWSH, 'PowerShell 7 is required')
class ExpectedContentManifestTests(unittest.TestCase):
    def evidence(self, manifest):
        with tempfile.TemporaryDirectory(prefix='modporter-expected-content-') as directory:
            root = Path(directory)
            path = root / 'targets' / 'example.expected-content.json'
            path.parent.mkdir(parents=True)
            path.write_text(json.dumps(manifest, indent=2), encoding='utf-8')
            digest = hashlib.sha256(path.read_bytes()).hexdigest()
            command = (f". '{MANIFEST_SCRIPT}'; Get-ModporterExpectedContentManifestEvidence -Values @{{ "
                       f"expectedContentManifestPath = 'targets/example.expected-content.json'; "
                       f"expectedContentManifestSha256 = '{digest}' }} -ProjectRoot '{root}' -ExpectedModId 'example' "
                       f"| ConvertTo-Json -Depth 8 -Compress")
            result = subprocess.run([PWSH, '-NoProfile', '-Command', command], capture_output=True, text=True,
                                    creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
            return result

    def test_proven_empty_manifest_is_accepted_with_its_proof(self):
        result = self.evidence(ZERO)
        self.assertEqual(result.returncode, 0, result.stderr)
        evidence = json.loads(result.stdout)
        self.assertTrue(evidence['noItemRegistrations'])
        self.assertEqual(evidence['expectedRegisteredItemCount'], 0)
        self.assertEqual(evidence['noItemRegistrationProof']['module'], 'example-forge')
        self.assertEqual(evidence['noItemRegistrationProof']['mechanismsAbsent'], ['registrate', 'register-event'])

    def test_empty_lists_need_the_flag_and_its_complete_proof(self):
        variants = {}
        no_flag = copy.deepcopy(ZERO)
        del no_flag['noItemRegistrations']
        variants['empty-without-flag'] = (no_flag, 'must not be empty')
        false_flag = copy.deepcopy(ZERO)
        false_flag['noItemRegistrations'] = False
        variants['empty-with-false-flag'] = (false_flag, 'must not be empty')
        string_flag = copy.deepcopy(ZERO)
        string_flag['noItemRegistrations'] = 'true'
        variants['string-flag'] = (string_flag, 'JSON boolean')
        with_items = copy.deepcopy(ZERO)
        with_items['expectedRegisteredItemIds'] = ['example:thing']
        variants['flag-with-items'] = (with_items, 'must list no registered item IDs')
        no_proof = copy.deepcopy(ZERO)
        del no_proof['noItemRegistrationProof']
        variants['no-proof'] = (no_proof, 'noItemRegistrationProof')
        present = copy.deepcopy(ZERO)
        present['noItemRegistrationProof']['mechanismsAbsent'][1]['sites'] = 1
        variants['present-mechanism'] = (present, 'present mechanism: register-event')
        partial = copy.deepcopy(ZERO)
        partial['noItemRegistrationProof']['scannedFileCount'] = 3
        variants['partial-coverage'] = (partial, 'cover exactly the pinned source files')
        no_mechanisms = copy.deepcopy(ZERO)
        no_mechanisms['noItemRegistrationProof']['mechanismsAbsent'] = []
        variants['no-mechanisms'] = (no_mechanisms, 'no checked mechanism')
        other_rule = copy.deepcopy(ZERO)
        other_rule['noItemRegistrationProof']['rule'] = 'guess'
        variants['other-rule'] = (other_rule, 'Unsupported no-item-registration proof rule')
        for name, (manifest, message) in variants.items():
            with self.subTest(name):
                result = self.evidence(manifest)
                self.assertNotEqual(result.returncode, 0, name)
                self.assertIn(message, result.stderr + result.stdout, name)

    def test_item_manifests_are_unchanged(self):
        manifest = copy.deepcopy(ZERO)
        del manifest['noItemRegistrations']
        del manifest['noItemRegistrationProof']
        manifest['expectedRegisteredItemIds'] = ['example:a', 'example:b']
        result = self.evidence(manifest)
        self.assertEqual(result.returncode, 0, result.stderr)
        evidence = json.loads(result.stdout)
        self.assertFalse(evidence['noItemRegistrations'])
        self.assertEqual(evidence['expectedRegisteredItemCount'], 2)

    def test_baseline_zero_item_proof_honors_separate_non_main_source_sets(self):
        baseline_script = ROOT / 'scripts' / 'Test-ExpectedContentBaseline.ps1'
        sys.path.insert(0, str(ROOT / 'scripts'))
        from source_registrations import separate_non_main_source_sets_from_scripts
        self.assertEqual(
            separate_non_main_source_sets_from_scripts(
                ['main', 'gameTest', 'extra'],
                ['sourceSets {\n    gameTest {\n        compileClasspath += sourceSets.main.output\n    }\n}\n'],
            ),
            {'test', 'gameTest'},
        )

        def run_case(build_gradle_text, expect_ok):
            with tempfile.TemporaryDirectory(prefix='modporter-baseline-zeroset-') as directory:
                base = Path(directory)
                val_root = base / 'validation'
                scripts_dir = val_root / 'scripts'
                scripts_dir.mkdir(parents=True)
                for name in ('Test-ExpectedContentBaseline.ps1', 'ExpectedContentManifest.ps1',
                             'source_registrations.py', 'upstream_gametests.py'):
                    shutil.copy2(ROOT / 'scripts' / name, scripts_dir / name)
                repo = base / 'repo'
                repo.mkdir()
                for args in (
                    ['init'],
                    ['config', 'core.autocrlf', 'false'],
                    ['config', 'core.eol', 'lf'],
                    ['config', 'user.email', 'test@example.invalid'],
                    ['config', 'user.name', 'Test'],
                    ['remote', 'add', 'origin', 'https://example.invalid/example.git'],
                ):
                    subprocess.run(['git', '-C', str(repo)] + args, check=True, capture_output=True)
                main_java = repo / 'src/main/java/example/Example.java'
                main_java.parent.mkdir(parents=True)
                main_bytes = b'package example;\npublic final class Example { public static final String MODID = "example"; }\n'
                main_java.write_bytes(main_bytes)
                gt_java = repo / 'src/gameTest/java/example/test/ExampleTests.java'
                gt_java.parent.mkdir(parents=True)
                gt_java.write_bytes(b'package example.test;\npublic final class ExampleTests {}\n')
                (repo / 'build.gradle').write_bytes(build_gradle_text.encode('utf-8'))
                subprocess.run(['git', '-C', str(repo), 'add', '.'], check=True, capture_output=True)
                subprocess.run(['git', '-C', str(repo), 'commit', '-m', 'init'], check=True, capture_output=True)
                commit = subprocess.run(['git', '-C', str(repo), 'rev-parse', 'HEAD'], check=True,
                                        capture_output=True, text=True).stdout.strip()
                manifest = copy.deepcopy(ZERO)
                manifest['source'] = {
                    'repository': 'https://example.invalid/example.git',
                    'commit': commit,
                    'derivation': 'modporter.registered-items.v1',
                    'files': [{'path': 'src/main/java/example/Example.java',
                               'sha256': hashlib.sha256(main_bytes).hexdigest()}],
                }
                manifest['noItemRegistrationProof']['module'] = ''
                manifest['noItemRegistrationProof']['scannedRoot'] = 'src/main/java'
                manifest['noItemRegistrationProof']['scannedFileCount'] = 1
                manifest_rel = 'targets/example.expected-content.json'
                manifest_path = val_root / manifest_rel
                manifest_path.parent.mkdir(parents=True)
                manifest_path.write_text(json.dumps(manifest, indent=2), encoding='utf-8')
                manifest_sha = hashlib.sha256(manifest_path.read_bytes()).hexdigest()
                target_cfg = base / 'example.properties'
                target_cfg.write_text(
                    f"targetModId=example\nexpectedContentManifestPath={manifest_rel}\n"
                    f"expectedContentManifestSha256={manifest_sha}\n",
                    encoding='utf-8',
                )
                out_path = base / 'baseline.json'
                result = subprocess.run(
                    [PWSH, '-NoProfile', '-File', str(scripts_dir / 'Test-ExpectedContentBaseline.ps1'),
                     '-TargetConfig', str(target_cfg), '-OriginalSourceRoot', str(repo), '-OutputPath', str(out_path)],
                    capture_output=True, text=True,
                    creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0),
                )
                if expect_ok:
                    self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
                else:
                    self.assertNotEqual(result.returncode, 0)
                    self.assertIn('Zero-item proof cannot cover JVM sources outside src/main/java',
                                  result.stderr + result.stdout)

        run_case('sourceSets {\n    gameTest {\n        compileClasspath += sourceSets.main.output\n    }\n}\n', True)
        run_case('plugins { id "java" }\n', False)
        run_case('sourceSets {\n    gameTest {}\n}\njar { from(sourceSets.gameTest.output) }\n', False)


if __name__ == '__main__':
    unittest.main()
