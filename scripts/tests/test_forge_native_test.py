"""Public adapter ownership checks; no local Forge install or native launch is required."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
from managed_exact_native_evidence import ManagedNativeEvidence, MeasuredRun, Outcome, OwnerAdmission


@unittest.skipUnless(sys.platform == "linux", "The scoped native route is Linux-only")
class ForgeOwnerEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.base = Path(self.tmp.name).resolve()
        self.project = self.base / "project"
        self.project.mkdir()
        self.owner = self.base / "owner"
        self.owner.mkdir(mode=0o700)
        self.store = self.owner / "managed"
        self.store.mkdir(mode=0o700)
        for directory in ("jdk", "stock"):
            (self.owner / directory).mkdir()
        self.fixture = self.owner / "probe.jar"
        self.fixture.write_bytes(b"never executed")
        self.profile = self.owner / "profile.json"
        self.profile.write_text(json.dumps(dict(
            schema="forge1192-count-codec-v1", jdk=str(self.owner / "jdk"),
            stock=str(self.owner / "stock"), fixture=str(self.fixture),
            fixtureSha256=hashlib.sha256(self.fixture.read_bytes()).hexdigest(),
            store=str(self.store), count=4, acceptedEula=True,
        )))
        self.profile.chmod(0o600)

    def invoke(self, profile=None, trailing=()):
        environment = dict(os.environ)
        environment.pop("MODPORTER_FORGE_TEST_PROFILE", None)
        if profile is not None:
            environment["MODPORTER_FORGE_TEST_PROFILE"] = str(profile)
        return subprocess.run([sys.executable, str(SCRIPTS / "run_gradle.py"),
            "--project-root", str(self.project), "forge-test", *trailing],
            env=environment, capture_output=True, check=False, timeout=10)

    def test_externally_owned_known_policy_is_required(self):
        self.assertIn(b"local owner", self.invoke().stderr)
        inside = self.project / "profile.json"
        shutil.copyfile(self.profile, inside)
        inside.chmod(0o600)
        self.assertIn(b"from the build checkout", self.invoke(inside).stderr)
        self.profile.chmod(0o644)
        self.assertIn(b"owner-private regular file", self.invoke(self.profile).stderr)
        self.assertFalse(list(self.store.glob("count-codec-preworld-*")))

    def test_unknown_launch_arguments_and_symlink_lock_do_not_run(self):
        denied = self.invoke(self.profile, ("--launch-target", "other"))
        self.assertEqual(denied.returncode, 2)
        self.assertIn(b"unrecognized arguments", denied.stderr)
        decoy = self.owner / "decoy"
        decoy.write_text("must not change")
        (self.store / ".forge-acceptance.lock").symlink_to(decoy)
        self.assertEqual(self.invoke(self.profile).returncode, 2)
        self.assertEqual(decoy.read_text(), "must not change")
        self.assertFalse(list(self.store.glob("count-codec-preworld-*")))

    def test_forged_newer_observation_cannot_override_a_verified_cache_entry(self):
        cases = []
        h = hashlib.sha256(b"fixed role").hexdigest()
        def measure():
            return MeasuredRun("forge-test", "scoped", h, h, h, h, (("consumer",h),), (), h)
        def launch(directory, _measured):
            cases.append("native")
            (directory / "proof.txt").write_text("verified result")
        def verify(directory, _measured):
            path = directory / "proof.txt"
            if path.read_text() != "verified result":
                raise ValueError("invalid original native receipt")
            return Outcome(path,h,h)
        gate = ManagedNativeEvidence(OwnerAdmission(self.store,"forge-test","scoped",measure,verify,launch))
        clean = gate.run_and_remember()
        corrupt = self.store / "scoped-zz-invalid-observation"
        corrupt.mkdir(mode=0o700)
        shutil.copyfile(clean.root / "exact-native-binding.json",corrupt / "exact-native-binding.json")
        (corrupt / "proof.txt").write_text("forged result")
        self.assertEqual(gate.find(),clean)
        self.assertEqual(cases,["native"])


if __name__ == "__main__":
    unittest.main()
