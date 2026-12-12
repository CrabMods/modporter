"""Temporary synthetic games only. These exercise evidence ownership, not the Minecraft gate."""
import argparse
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest import mock
import zipfile

import sys
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import forge1192_block_gate as runner
import test_forge1192_block_gate as fixtures


class SessionTest(unittest.TestCase):
    def setUp(self):
        case=fixtures.BlockGateTest(methodName='test_shared_contract_accepts_matching_logs')
        case.setUp()
        self.addCleanup(case.doCleanups)
        self.data=case
        owned=TemporaryDirectory()
        self.addCleanup(owned.cleanup)
        base=Path(owned.name)
        self.args=argparse.Namespace(evidence=base/'history',jars=case.folder,source=case.inputs,
            world=base/'fixtures',manifest=base/'manifest.json',runtime_lock=base/'runtime.json')
        self.args.runtime_lock.write_bytes(runner.document(dict(javaMajor=17,modulesSha256='1'*64)))
        self.args.world.mkdir()
        (self.args.world/'level.dat').write_bytes(b'fake; never booted')
        (self.args.source/'Example.java').write_text('class Example {}',encoding='ascii')
        self.probe=case.folder/'test-only.jar'
        with zipfile.ZipFile(self.probe,'x') as z:
            z.writestr('META-INF/mods.toml','test only')
        case.expected.update(candidateFile=case.candidate.name,observerFile=self.probe.name,dependencies=[],
            minecraft='1.19.2',forge='43.5.0',candidateSha256=runner.sha(case.candidate),
            observerSha256=runner.sha(self.probe))
        self.args.manifest.write_bytes(runner.document(case.expected))
        self.folder=base/'trial'
        self.inputs=runner.lock_args(self.args)

    def write_trial(self):
        runner.stage(self.args,self.folder,self.inputs)
        home=self.folder/'game'
        self.data.binding=runner.read(self.folder/'before.json')['binding']
        self.data.ns=self.data.binding['target']
        (home/'.probe-started').touch()
        (home/'logs').mkdir()
        text=self.data.render(self.data.raw)
        (self.folder/'console.log').write_text('console\n'+text,encoding='utf-8')
        (home/'logs/latest.log').write_text('game\n'+text,encoding='utf-8')

    def test_unmodified_hit_reverifies_without_staging(self):
        self.write_trial()
        runner.verify(self.args,self.folder,self.inputs)
        receipt=self.folder/'observed.json'
        before=receipt.read_bytes()
        with mock.patch.object(runner,'stage',side_effect=AssertionError), \
             mock.patch.object(runner.gate,'verify',wraps=runner.gate.verify) as verify:
            runner.verify(self.args,self.folder,self.inputs)
            verify.assert_called_once()
        self.assertEqual(receipt.read_bytes(),before)
        self.assertFalse(json.loads(before)['strict'])
        with self.assertRaises(FileExistsError):
            runner.stage(self.args,self.folder,self.inputs)
        with (self.folder/'console.log').open('a',encoding='utf-8') as log:
            log.write('post-seal change\n')
        with self.assertRaisesRegex(ValueError,'Sealed receipt changed'):
            runner.verify(self.args,self.folder,self.inputs)

    def test_extra_mod_or_profile_substitution_fails(self):
        self.write_trial()
        extra=self.folder/'game/mods/extra.jar'
        extra.write_bytes(b'extra')
        with self.assertRaises(ValueError):
            runner.verify(self.args,self.folder,self.inputs)
        extra.unlink()
        (self.folder/'launch.json').write_text('{}',encoding='ascii')
        with self.assertRaises(ValueError):
            runner.verify(self.args,self.folder,self.inputs)

    def test_symlink_in_fixture_refuses(self):
        try:
            (self.args.world/'indirect').symlink_to(self.probe)
        except (OSError,NotImplementedError):
            self.skipTest('symlink creation not available')
        with self.assertRaises(ValueError):
            runner.lock_args(self.args)

    def test_lock_or_binary_changes_miss(self):
        self.write_trial()
        self.args.runtime_lock.write_bytes(runner.document(dict(javaMajor=17,modulesSha256='2'*64)))
        changed=runner.lock_args(self.args)
        self.assertNotEqual(changed,self.inputs)
        with self.assertRaises(ValueError):
            runner.verify(self.args,self.folder,changed)
        self.probe.write_bytes(b'other')
        with self.assertRaises(ValueError):
            runner.lock_args(self.args)

    def test_mod_fingerprint_matches_java_byte_contract(self):
        pairs={'z.jar':'f'*64,'Z.jar':'a'*64}
        rows=('a'*64+'  Z.jar\n'+'f'*64+'  z.jar\n').encode('ascii')
        self.assertEqual(runner.installed_digest(pairs),runner.hashlib.sha256(rows).hexdigest())

    def test_diagnostic_not_downgraded(self):
        self.write_trial()
        with (self.folder/'console.log').open('a',encoding='utf8')as f:
            f.write('[Client/WARN] Warning after probe\n')
        with self.assertRaises(SystemExit):
            runner.verify(self.args,self.folder,self.inputs)
        self.assertTrue(runner.read(self.folder/'observed.json')['runtimeDiagnostics']['console.log'])


if __name__=='__main__':
    unittest.main()
