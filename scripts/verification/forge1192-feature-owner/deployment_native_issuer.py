"""Trusted-operator API, not a command to sign externally collected receipts."""
import base64
from dataclasses import dataclass
import os
from pathlib import Path
import stat
import subprocess
import tempfile

from managed_exact_native_evidence import (
    HEX, ID, ManagedNativeEvidence, OwnerAdmission, _digest_file, _entries, _hash,
    _json, _owned_directory, _physical, _require,
)

OPENSSL = "/usr/bin/openssl"
ROUTE = "forge1201-forge1192"
LANE = "pre-world-feature-datagen"


@dataclass(frozen=True)
class Workspace:
    label: str
    original: str
    staged: str
    compiler: str
    runtime: str

    def digests(self):
        fields = (self.original, self.staged, self.compiler, self.runtime)
        _require(ID.fullmatch(self.label) and all(HEX.fullmatch(d) for d in fields),
                 "Invalid measured workspace label or digest")
        return fields


def subject_role(subject):
    """Add this measured subject to the owner's MeasuredRun.tool_and_input_roles."""
    return ("signed-subject-" + subject.label, _hash(_json(subject.digests())))


def verifier_id(paths):
    return _hash(_json(_entries([(role, _digest_file(path)) for role, path in paths])))


def authority_file(key, verifier, *, route=ROUTE, lane=LANE):
    """Offline provisioning only. Install these bytes in a deployment-owned 0600 file."""
    der = _public(key)
    _require(HEX.fullmatch(verifier), "Invalid configured verifier identity")
    _require(ID.fullmatch(route) and ID.fullmatch(lane), "Invalid operator-selected lane")
    return ("schema\tmodporter-owner-native-authority-v1\npublic-key\t" +
            base64.b64encode(der).decode("ascii") + "\napprove\t" + route + "\t" + lane +
            "\nverifier\t" + verifier + "\n").encode("ascii")


def _key(key):
    key = _physical(key)
    parent = _owned_directory(key.parent)
    _require(stat.S_IMODE(parent.stat().st_mode) == 0o700, "Signing directory must be 0700")
    s = key.lstat()
    _require(stat.S_ISREG(s.st_mode) and s.st_uid == os.geteuid() and stat.S_IMODE(s.st_mode) == 0o600,
             "Signing key must be owned and 0600")
    return key


def _public(key):
    return subprocess.check_output([OPENSSL, "pkey", "-in", str(_key(key)),
                                    "-pubout", "-outform", "DER"], timeout=10)


def issue(admission, measure_subjects, verifier_files, approved_verifier, signing_key, *, route=ROUTE, lane=LANE):
    """Return detached bytes only for an owner-operated, substantively verified Forge run.

    Admission and subject measurement are deployed Python code. None of these
    callbacks, verifier paths, or allow-list values comes from a project manifest.
    """
    _require(isinstance(admission, OwnerAdmission) and (admission.route, admission.lane) == (route, lane),
             "Wrong managed authority")
    verifier_files = tuple(verifier_files)
    _require(verifier_files and verifier_id(verifier_files) == approved_verifier,
             "Verifier code is not the provisioned revision")

    def measure():
        run = admission.measure()
        subjects = tuple(measure_subjects())
        _require(subjects and all(isinstance(s, Workspace) for s in subjects)
                 and len({s.label for s in subjects}) == len(subjects), "Missing or duplicate measured subjects")
        roles = dict(_entries(run.tool_and_input_roles))
        _require(all(roles.get(role) == digest for role, digest in map(subject_role, subjects))
                 and all(roles.get(role) == _digest_file(path) for role, path in verifier_files)
                 and all(s.runtime == run.runtime for s in subjects),
                 "Verifier or workspace not bound by managed measurement")
        return run, subjects

    before, subjects = measure()
    cache = ManagedNativeEvidence(admission)
    checked = cache.find()
    _require(checked is not None and checked.fingerprint == _hash(_json(before.canonical())) and
             measure() == (before, subjects) and verifier_id(verifier_files) == approved_verifier,
             "Managed result could not be rebound to the exact inputs and verifier")

    # Deployment must operate builds on a distinct unprivileged identity or in an
    # independently enforced sandbox that excludes signing material.
    public = _public(signing_key)
    exe = _hash(_json(before.artifact_roles))
    records = {}
    for s in subjects:
        lines = [
            ("schema", "modporter-native-scoped-receipt-v1"), ("issuer", _hash(public)),
            ("route", route), ("scope", lane), ("source", s.original), ("target", s.staged),
            ("sdk", s.compiler), ("runtime", s.runtime), ("executable", exe),
            ("verifier", approved_verifier), ("raw", checked.raw_stdout_sha),
            ("outputs", checked.output_manifest_sha),
        ]
        body = "".join(f"{k}\t{v}\n" for k, v in lines).encode("ascii")
        # Ed25519 via OpenSSL accepts a seekable input. No private key is copied.
        with tempfile.TemporaryFile() as payload:
            payload.write(body)
            payload.seek(0)
            sig = subprocess.check_output([OPENSSL, "pkeyutl", "-sign", "-rawin", "-inkey",
                                           str(_key(signing_key)), "-in", f"/proc/self/fd/{payload.fileno()}"],
                                          pass_fds=(payload.fileno(),), timeout=10)
        _require(len(sig) == 64, "Expected Ed25519 signature")
        records[s.label] = body + b"signature\t" + base64.b64encode(sig) + b"\n"
    return records
