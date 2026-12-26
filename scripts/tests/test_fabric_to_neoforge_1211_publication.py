import copy
import hashlib
import json
from pathlib import Path
import sys
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import release_scope as rs


def _hex(seed: int, length: int = 64) -> str:
    return hashlib.sha256(f"f2n1211-{seed}".encode("ascii")).hexdigest()[:length]


def _valid_suite(producer: str | None = None, tag: str = "v0.5.16") -> dict:
    prod = producer or _hex(1)
    return {
        "schema": "modporter.fabric-to-neoforge-1211-observations.v1",
        "from": "fabric@1.21.1",
        "to": "neoforge@1.21.1",
        "routeStatus": "EXPERIMENTAL",
        "tag": tag,
        "producerRun": 51999000016,
        "producerCommit": _hex(2, 40),
        "producerSha256": prod,
        "componentsZipSha256": _hex(3),
        "sdkLockSha256": _hex(4),
        "policy": "verified-upstream-and-vanilla.v2",
        "host": "Windows",
        "baselineProof": {
            "schema": "modporter.baseline-control-proof.v1",
            "origin": "vanilla-sdk",
            "sha256": _hex(5),
            "minecraft": "1.21.1",
            "loader": "neoforge",
            "loaderVersion": "21.1.230",
            "javaMajor": 21,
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
                "id": "vmp-fabric",
                "source": _hex(20, 40),
                "reportSha256": _hex(21),
                "portExit": 1,
                "errors": 2,
                "atomicZeroDiskDiff": True,
            }
        ],
    }


class FabricToNeoForge1211PublicationTest(unittest.TestCase):
    def test_valid_suite_passes(self):
        suite = _valid_suite()
        rs.verify_fabric_to_neoforge_1211_publication(suite, suite["producerSha256"], "v0.5.16")

    def test_rejects_mismatched_producer_or_non_windows(self):
        suite = _valid_suite()
        with self.assertRaises(ValueError):
            rs.verify_fabric_to_neoforge_1211_publication(suite, _hex(999), "v0.5.16")
        bad_host = copy.deepcopy(suite)
        bad_host["host"] = "Linux"
        with self.assertRaises(ValueError):
            rs.verify_fabric_to_neoforge_1211_publication(bad_host, suite["producerSha256"], "v0.5.16")

    def test_rejects_replayed_logs_or_non_atomic_refusal_or_machine_path(self):
        suite = _valid_suite()
        replayed = copy.deepcopy(suite)
        replayed["cases"][0]["rawLogSha256"]["serverBoot2Log"] = replayed["cases"][0]["rawLogSha256"]["serverBoot1Log"]
        with self.assertRaises(ValueError):
            rs.verify_fabric_to_neoforge_1211_publication(replayed, suite["producerSha256"], "v0.5.16")
        non_atomic = copy.deepcopy(suite)
        non_atomic["refusals"][0]["atomicZeroDiskDiff"] = False
        with self.assertRaises(ValueError):
            rs.verify_fabric_to_neoforge_1211_publication(non_atomic, suite["producerSha256"], "v0.5.16")
        leaked = copy.deepcopy(suite)
        leaked["note"] = "Built in /var/lib/mp-lane-09/work"
        with self.assertRaises(ValueError):
            rs.verify_fabric_to_neoforge_1211_publication(leaked, suite["producerSha256"], "v0.5.16")


if __name__ == "__main__":
    unittest.main()
