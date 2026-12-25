import copy
from pathlib import Path
import sys
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
from release_scope import verify_neo1211_backport_publication


def _hex(prefix: str, length: int = 64) -> str:
    return (prefix * length)[:length]


def _make_case(case_id: str, kind: str, idx: int, producer: str, source: str) -> dict:
    p = f"{idx:x}"
    return {
        "id": case_id,
        "kind": kind,
        "source": source,
        "reportSha256": _hex(f"1{p}"),
        "projectDigest": _hex(f"2{p}"),
        "verification": "fresh",
        "jarSha256": _hex(f"3{p}"),
        "builtPayload": _hex(f"4{p}"),
        "testedJar": _hex(f"3{p}"),
        "testedPayload": _hex(f"4{p}"),
        "testedProducer": producer,
        "userdevPayload": _hex(f"5{p}"),
        "runtimeKey": _hex(f"6{p}"),
        "dependencyPayloads": [],
        "serverInitialSha256": _hex(f"7{p}"),
        "serverReopenSha256": _hex(f"8{p}"),
        "clientSha256": _hex(f"9{p}"),
        "screenshotSha256": _hex(f"a{p}"),
        "manifestSha256": _hex(f"b{p}"),
        "rawLogSha256": {
            "serverInitialLog": f"1{idx:063x}",
            "serverInitialGameLog": f"2{idx:063x}",
            "clientLog": f"3{idx:063x}",
            "clientGameLog": f"4{idx:063x}",
            "serverReopenLog": f"5{idx:063x}",
            "serverReopenGameLog": f"6{idx:063x}",
        },
        "clientJoined": True,
        "loadedOnClient": True,
        "passed": True,
        "blocks": 2,
        "reopenedBlocks": 2,
        "items": 4,
        "entities": 0,
        "blockEntities": 1,
        "blockingErrors": [],
        "datapackReloadVerified": False,
        "clientReopenVerified": False,
    }


class Neo1211BackportPublicationTest(unittest.TestCase):
    def setUp(self):
        self.producer = _hex("ab")
        self.forward = {
            "tag": "v0.5.14",
            "producerSha256": self.producer,
            "cases": [{"id": "constructionwand", "projectDigest": _hex("cd")}],
        }
        native_case = _make_case("sample_mod", "native", 1, self.producer, _hex("de", 40))
        chain_case = _make_case("constructionwand", "chain", 2, self.producer, _hex("cd"))
        roundtrip_case = _make_case("sample_mod", "roundtrip", 3, self.producer, native_case["projectDigest"])
        self.suite = {
            "schema": "modporter.neo1211-backport-observations.v1",
            "from": "neoforge@1.21.1",
            "to": "forge@1.20.1",
            "routeStatus": "EXPERIMENTAL",
            "tag": "v0.5.14",
            "producerRun": 12345,
            "producerCommit": _hex("ef", 40),
            "producerSha256": self.producer,
            "componentsZipSha256": _hex("98"),
            "policy": "verified-upstream-and-vanilla.v2",
            "host": "Windows",
            "cases": [native_case, chain_case, roundtrip_case],
            "refusals": [
                {
                    "id": "custom_dc_mod",
                    "source": _hex("77", 40),
                    "status": "refused_target_lacks_semantics",
                    "reportSha256": _hex("78"),
                    "errors": 2,
                },
                {
                    "id": "kotlin_dsl_mod",
                    "source": _hex("88", 40),
                    "status": "refused_unsupported_build_dsl",
                    "reportSha256": _hex("89"),
                    "errors": 1,
                },
            ],
        }

    def verify(self, suite=None, forward=None):
        verify_neo1211_backport_publication(
            suite if suite is not None else self.suite,
            self.producer,
            "v0.5.14",
            forward=forward if forward is not None else self.forward,
        )

    def test_valid_publication_passes(self):
        self.verify()

    def test_rejects_linux_host(self):
        bad = copy.deepcopy(self.suite)
        bad["host"] = "Linux"
        with self.assertRaises(ValueError):
            self.verify(bad)

    def test_rejects_swapped_producer_or_wrong_route(self):
        bad_prod = copy.deepcopy(self.suite)
        bad_prod["producerSha256"] = "0" * 64
        with self.assertRaises(ValueError):
            self.verify(bad_prod)

        bad_route = copy.deepcopy(self.suite)
        bad_route["to"] = "forge@1.19.2"
        with self.assertRaises(ValueError):
            self.verify(bad_route)

    def test_rejects_unbound_chain_or_roundtrip_source(self):
        bad_chain = copy.deepcopy(self.suite)
        next(c for c in bad_chain["cases"] if c["kind"] == "chain")["source"] = _hex("11")
        with self.assertRaises(ValueError):
            self.verify(bad_chain)

        bad_rt = copy.deepcopy(self.suite)
        next(c for c in bad_rt["cases"] if c["kind"] == "roundtrip")["source"] = _hex("12")
        with self.assertRaises(ValueError):
            self.verify(bad_rt)

    def test_rejects_replayed_logs_or_missing_client_reopen_receipt(self):
        bad_logs = copy.deepcopy(self.suite)
        bad_logs["cases"][1]["rawLogSha256"]["serverInitialLog"] = bad_logs["cases"][0]["rawLogSha256"]["serverInitialLog"]
        with self.assertRaises(ValueError):
            self.verify(bad_logs)

        bad_reopen = copy.deepcopy(self.suite)
        bad_reopen["cases"][0]["clientReopenVerified"] = True
        with self.assertRaises(ValueError):
            self.verify(bad_reopen)

    def test_rejects_missing_or_zero_error_refusals(self):
        empty_ref = copy.deepcopy(self.suite)
        empty_ref["refusals"] = []
        with self.assertRaises(ValueError):
            self.verify(empty_ref)

        zero_err = copy.deepcopy(self.suite)
        zero_err["refusals"][0]["errors"] = 0
        with self.assertRaises(ValueError):
            self.verify(zero_err)


if __name__ == "__main__":
    unittest.main()
