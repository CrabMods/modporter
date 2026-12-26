import copy
import hashlib
from pathlib import Path
import sys
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import release_scope as rs


def _hex(seed: int, length: int = 64) -> str:
    return hashlib.sha256(f"nf262to2612-{seed}".encode("ascii")).hexdigest()[:length]


def _valid_suite(producer: str | None = None, tag: str = "v0.5.17") -> dict:
    prod = producer or _hex(1)
    return {
        "schema": "modporter.neoforge-262-to-2612-observations.v1",
        "from": "neoforge@26.2",
        "to": "neoforge@26.1.2",
        "routeStatus": "EXPERIMENTAL",
        "tag": tag,
        "producerRun": 51999000017,
        "producerCommit": _hex(2, 40),
        "producerSha256": prod,
        "componentsZipSha256": _hex(3),
        "sdkLockSha256": _hex(4),
        "policy": "verified-upstream-and-vanilla.v2",
        "payloadAlgorithm": "modporter.strict_artifacts.runtime_payload.v1",
        "host": "Windows",
        "baselineProof": {
            "schema": "modporter.baseline-control-proof.v1",
            "origin": "vanilla-sdk",
            "sha256": _hex(5),
            "minecraft": "26.1.2",
            "loader": "neoforge",
            "loaderVersion": "26.1.2.126",
            "javaMajor": 25,
        },
        "cases": [
            {
                "id": "smoke_mod",
                "source": _hex(10, 40),
                "reportSha256": _hex(11),
                "projectDigest": _hex(12),
                "jarSha256": _hex(13),
                "testedJar": _hex(13),
                "builtPayload": _hex(14),
                "testedPayload": _hex(14),
                "testedProducer": prod,
                "runtimeKey": _hex(15),
                "dependencyPayloads": [],
                "verification": "fresh",
                "passed": True,
                "blockingErrors": [],
                "atomicZeroDiskDiff": True,
                "serverBoot1Passed": True,
                "serverBoot2Passed": True,
                "clientStrictVerified": True,
                "serverBoot1Sha256": _hex(16),
                "serverBoot2Sha256": _hex(17),
                "clientSha256": _hex(18),
                "rawLogSha256": {
                    "serverBoot1Log": _hex(101),
                    "serverBoot1GameLog": _hex(102),
                    "serverBoot2Log": _hex(103),
                    "serverBoot2GameLog": _hex(104),
                    "clientLog": _hex(105),
                    "clientGameLog": _hex(106),
                },
            }
        ],
        "refusals": [
            {
                "id": "unsupported_262_content",
                "source": _hex(20, 40),
                "reportSha256": _hex(21),
                "portExit": 1,
                "errors": 2,
                "atomicZeroDiskDiff": True,
            }
        ],
    }


class NeoForge262To2612PublicationTest(unittest.TestCase):
    def test_valid_suite_passes(self):
        suite = _valid_suite()
        rs.verify_neoforge_262_to_2612_publication(suite, suite["producerSha256"], "v0.5.17")

    def test_rejects_mismatched_producer_or_non_windows_or_bad_payload_algo(self):
        suite = _valid_suite()
        with self.assertRaises(ValueError):
            rs.verify_neoforge_262_to_2612_publication(suite, _hex(999), "v0.5.17")
        bad_host = copy.deepcopy(suite)
        bad_host["host"] = "Linux"
        with self.assertRaises(ValueError):
            rs.verify_neoforge_262_to_2612_publication(bad_host, suite["producerSha256"], "v0.5.17")
        bad_algo = copy.deepcopy(suite)
        bad_algo["payloadAlgorithm"] = "custom-nul-path-sha256"
        with self.assertRaises(ValueError):
            rs.verify_neoforge_262_to_2612_publication(bad_algo, suite["producerSha256"], "v0.5.17")

    def test_rejects_replayed_logs_or_non_atomic_refusal_or_machine_paths(self):
        suite = _valid_suite()
        replayed = copy.deepcopy(suite)
        replayed["cases"][0]["rawLogSha256"]["serverBoot2Log"] = replayed["cases"][0]["rawLogSha256"]["serverBoot1Log"]
        with self.assertRaises(ValueError):
            rs.verify_neoforge_262_to_2612_publication(replayed, suite["producerSha256"], "v0.5.17")
        non_atomic = copy.deepcopy(suite)
        non_atomic["refusals"][0]["atomicZeroDiskDiff"] = False
        with self.assertRaises(ValueError):
            rs.verify_neoforge_262_to_2612_publication(non_atomic, suite["producerSha256"], "v0.5.17")
        for leaked_path in (
            "Built in /var/lib/mp-lane-04/work",
            "Read S:/private/review/results.json",
            r"Read S:\private\review\results.json",
        ):
            leaked = copy.deepcopy(suite)
            leaked["note"] = leaked_path
            with self.assertRaises(ValueError, msg=leaked_path):
                rs.verify_neoforge_262_to_2612_publication(leaked, suite["producerSha256"], "v0.5.17")

    def test_rejects_refusal_overlapping_passing_case(self):
        suite = _valid_suite()
        for field in ("id", "source", "reportSha256"):
            bad = copy.deepcopy(suite)
            bad["refusals"][0][field] = bad["cases"][0][field]
            with self.assertRaises(ValueError, msg=f"overlap on {field}"):
                rs.verify_neoforge_262_to_2612_publication(bad, suite["producerSha256"], "v0.5.17")

    def test_rejects_all_zero_commits_and_sources(self):
        suite = _valid_suite()
        bad_pc = copy.deepcopy(suite)
        bad_pc["producerCommit"] = "0" * 40
        with self.assertRaises(ValueError):
            rs.verify_neoforge_262_to_2612_publication(bad_pc, suite["producerSha256"], "v0.5.17")
        bad_src = copy.deepcopy(suite)
        bad_src["cases"][0]["source"] = "0" * 40
        with self.assertRaises(ValueError):
            rs.verify_neoforge_262_to_2612_publication(bad_src, suite["producerSha256"], "v0.5.17")
        bad_rsrc = copy.deepcopy(suite)
        bad_rsrc["refusals"][0]["source"] = "0" * 40
        with self.assertRaises(ValueError):
            rs.verify_neoforge_262_to_2612_publication(bad_rsrc, suite["producerSha256"], "v0.5.17")

    def test_rejects_identical_phase_receipts_and_bool_port_exit(self):
        suite = _valid_suite()
        same_receipts = copy.deepcopy(suite)
        same_receipts["cases"][0]["serverBoot2Sha256"] = same_receipts["cases"][0]["serverBoot1Sha256"]
        same_receipts["cases"][0]["clientSha256"] = same_receipts["cases"][0]["serverBoot1Sha256"]
        with self.assertRaises(ValueError):
            rs.verify_neoforge_262_to_2612_publication(same_receipts, suite["producerSha256"], "v0.5.17")
        bool_exit = copy.deepcopy(suite)
        bool_exit["refusals"][0]["portExit"] = True
        with self.assertRaises(ValueError):
            rs.verify_neoforge_262_to_2612_publication(bool_exit, suite["producerSha256"], "v0.5.17")

    def test_rejects_cloned_case_reusing_runtime_key_or_receipts(self):
        suite = _valid_suite()
        dup = copy.deepcopy(suite["cases"][0])
        dup["id"] = "smoke_mod_clone"
        dup["source"] = _hex(30, 40)
        dup["rawLogSha256"] = {
            "serverBoot1Log": _hex(201),
            "serverBoot1GameLog": _hex(202),
            "serverBoot2Log": _hex(203),
            "serverBoot2GameLog": _hex(204),
            "clientLog": _hex(205),
            "clientGameLog": _hex(206),
        }
        bad = copy.deepcopy(suite)
        bad["cases"].append(dup)
        with self.assertRaises(ValueError):
            rs.verify_neoforge_262_to_2612_publication(bad, suite["producerSha256"], "v0.5.17")

        # Even if report/project/jar/payload differ, reusing runtimeKey or a phase receipt fails closed.
        reused_rk = copy.deepcopy(dup)
        reused_rk["reportSha256"] = _hex(31)
        reused_rk["projectDigest"] = _hex(32)
        reused_rk["jarSha256"] = _hex(33)
        reused_rk["testedJar"] = _hex(33)
        reused_rk["builtPayload"] = _hex(34)
        reused_rk["testedPayload"] = _hex(34)
        reused_rk["serverBoot1Sha256"] = _hex(36)
        reused_rk["serverBoot2Sha256"] = _hex(37)
        reused_rk["clientSha256"] = _hex(38)
        bad_rk = copy.deepcopy(suite)
        bad_rk["cases"].append(reused_rk)
        with self.assertRaises(ValueError):
            rs.verify_neoforge_262_to_2612_publication(bad_rk, suite["producerSha256"], "v0.5.17")

        reused_rcpt = copy.deepcopy(reused_rk)
        reused_rcpt["runtimeKey"] = _hex(35)
        reused_rcpt["clientSha256"] = suite["cases"][0]["clientSha256"]
        bad_rcpt = copy.deepcopy(suite)
        bad_rcpt["cases"].append(reused_rcpt)
        with self.assertRaises(ValueError):
            rs.verify_neoforge_262_to_2612_publication(bad_rcpt, suite["producerSha256"], "v0.5.17")


if __name__ == "__main__":
    unittest.main()
