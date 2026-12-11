"""Protocol and ownership tests. This deliberately does not simulate a Forge result."""
from pathlib import Path
import subprocess
import tempfile
import unittest

from deployment_native_issuer import (OPENSSL, ROUTE, LANE, Workspace, authority_file,
                                       issue, subject_role, verifier_id)
from managed_exact_native_evidence import (ManagedNativeEvidence, MeasuredRun, Outcome, OwnerAdmission, _digest_file)


class DeploymentProtocol(unittest.TestCase):
    def test_protocol(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            private = root / "key"
            private.mkdir(mode=0o700)
            store = root / "store"
            store.mkdir(mode=0o700)
            keys = []
            for index in range(2):
                k = private / f"key{index}.pem"
                subprocess.run([OPENSSL, "genpkey", "-algorithm", "ED25519", "-out", str(k)], check=True)
                k.chmod(0o600)
                keys.append(k)
            hashes = "a" * 64
            subject = Workspace("genuine-label", hashes, hashes, hashes, hashes)
            verifiers = (("verifier-source", Path(__file__).resolve()),)
            verifier = verifier_id(verifiers)
            calls = []

            def measure():
                roles = ((verifiers[0][0], _digest_file(verifiers[0][1])), subject_role(subject))
                return MeasuredRun(ROUTE, LANE, hashes, hashes, hashes, hashes, (("candidate", hashes),), roles, hashes)

            def launch(folder, _):
                calls.append(folder)
                (folder / "raw").write_bytes(b"PROTOCOL-UNIT-TEST-ONLY")

            def verify(folder, _):
                raw = folder / "raw"
                self.assertEqual(raw.read_bytes(), b"PROTOCOL-UNIT-TEST-ONLY")
                return Outcome(raw, _digest_file(raw), hashes)

            owner = OwnerAdmission(store, ROUTE, LANE, measure, verify, launch)
            with self.assertRaisesRegex(ValueError, "not the provisioned revision"):
                issue(owner, lambda: (subject,), verifiers, "b" * 64, keys[0])
            with self.assertRaisesRegex(ValueError, "not bound"):
                issue(owner, lambda: (Workspace("wrong", hashes, hashes, hashes, hashes),),
                      verifiers, verifier, keys[0])
            self.assertFalse(calls)
            with self.assertRaisesRegex(ValueError, 'could not be rebound'):
                issue(owner, lambda: (subject,), verifiers, verifier, keys[0])
            self.assertFalse(calls)
            ManagedNativeEvidence(owner).run_and_remember()
            signed = issue(owner, lambda: (subject,), verifiers, verifier, keys[0])
            self.assertEqual(issue(owner, lambda: (subject,), verifiers, verifier, keys[0]), signed)
            self.assertEqual(len(calls), 1)
            self.assertNotEqual(authority_file(keys[0], verifier), authority_file(keys[1], verifier))
            self.assertNotEqual(issue(owner, lambda: (subject,), verifiers, verifier, keys[1]), signed)
            keys[0].chmod(0o644)
            with self.assertRaisesRegex(ValueError, "0600"):
                issue(owner, lambda: (subject,), verifiers, verifier, keys[0])
            self.assertEqual(len(calls), 1)


if __name__ == "__main__":
    unittest.main()
