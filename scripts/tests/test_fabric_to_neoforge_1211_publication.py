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


class Fabric262PublicationTest(unittest.TestCase):
    def setUp(self):
        from unittest.mock import patch
        s = self.suite = _valid_suite(tag="v1.2.3")
        s.update(schema="modporter.fabric262-observations.v1", componentsZipSha256=s["producerSha256"])
        s["from"], s["to"] = rs.FABRIC262
        s["baselineProof"].update(loader="fabric", minecraft="26.2", javaMajor=25, loaderVersion="0.20.1")
        first = s["cases"].pop()
        for i, name in enumerate(("servux", "zmor", "lifesteal", "cheesebridge", "betterloadingscreen"), 1):
            n = i * 1000
            s["cases"].append(dict(first, id=name, source=_hex(n, 40), dependencyPayloads=[_hex(7)],
                sdkLockSha256=s["sdkLockSha256"], portLogSha256=_hex(n+1), reportSha256=_hex(n+2),
                jarSha256=_hex(n+3), testedJar=_hex(n+3), projectDigest=_hex(n+4), runtimeKey=_hex(n+5),
                builtPayload=_hex(n+6), testedPayload=_hex(n+6), serverBoot1Sha256=_hex(n+7),
                serverBoot2Sha256=_hex(n+8), clientSha256=_hex(n+9), gameTestsPassed=True,
                diagnosticsPassed=True, worldContentRestored=True, gameTestsSha256=_hex(n+10),
                worldReceiptSha256=_hex(n+11), diagnosticsSha256=_hex(n+12),
                rawLogSha256={key: _hex(n+j) for j, key in enumerate(first["rawLogSha256"], 100)}))
        s["refusals"][0].update(testedProducer=s["producerSha256"], sdkLockSha256=s["sdkLockSha256"],
            beforeTreeSha256=_hex(60), afterTreeSha256=_hex(60), portLogSha256=_hex(61))
        plan = dict(schema="modporter.fabric262-inputs.v1", route="fabric-26.1.2-to-fabric-26.2", tag=s["tag"],
                    producerRun=51999000016, producerCommit=_hex(2, 40), producerSha256=_hex(1))
        for field in ("cases", "refusals"):
            plan[field] = {r["id"]: r["source"] for r in s[field]}
        raw = json.dumps(plan).encode()
        s["sourcePlanSha256"] = hashlib.sha256(raw).hexdigest()
        reader = patch.object(rs, "fabric262_plan", return_value=raw)
        self.plan_reader = reader.start()
        self.addCleanup(reader.stop)

    def test_current_policy_and_producer_pins(self):
        import release_coverage
        s = dict(self.suite, policy="verified-upstream-and-vanilla.v4")
        path = Path("verification-1.2.3-fabric262.json")
        self.assertEqual(len(list(release_coverage.report_rows(path, s, s["tag"]))), 5)
        for change in (dict(policy="verified-upstream-and-vanilla.v3"), dict(producerRun=51999000017),
                       dict(producerRun=True), dict(producerCommit=_hex(9, 40)), dict(producerCommit="0" * 40)):
            with self.subTest(change=change), self.assertRaises(ValueError):
                list(release_coverage.report_rows(path, dict(s, **change), s["tag"]))
        original = json.loads(self.plan_reader.return_value)
        for change in (dict(producerCommit="0" * 40), dict(producerRun=None), dict(producerSha256=_hex(99))):
            plan = dict(original, **change)
            raw = json.dumps(plan).encode()
            self.plan_reader.return_value = raw
            bad = dict(s, sourcePlanSha256=hashlib.sha256(raw).hexdigest())
            if "producerCommit" in change:
                bad.update(change)
            with self.subTest(pin=change), self.assertRaises(ValueError):
                rs.verify_fabric262_publication(bad, s["producerSha256"], s["tag"])

    def test_rejects_phase_receipt_replay_within_and_across_cases(self):
        for field in ("serverBoot1Sha256", "serverBoot2Sha256", "clientSha256",
                      "gameTestsSha256", "worldReceiptSha256", "diagnosticsSha256"):
            for i, other in ((1, field), (1, "clientSha256"), (0, "serverBoot2Sha256")):
                if i == 0 and other == field:
                    continue
                s = copy.deepcopy(self.suite)
                s["cases"][i][other] = s["cases"][0][field]
                with self.subTest(field=field, case=i, other=other), self.assertRaisesRegex(ValueError, "phase receipt"):
                    rs.verify_fabric262_publication(s, s["producerSha256"], s["tag"])

    def test_coverage_requires_verified_successes_and_excludes_refusals(self):
        import release_coverage
        s = self.suite
        path = Path("verification-1.2.3-fabric262.json")
        rows = list(release_coverage.report_rows(path, s, s["tag"]))
        self.assertEqual([r[2]["id"] for r in rows], [r["id"] for r in s["cases"]])
        s["refusals"][0]["afterTreeSha256"] = _hex(999)
        with self.assertRaises(ValueError):
            list(release_coverage.report_rows(path, s, s["tag"]))

    def test_refuses_missing_or_unbound_inputs_and_native_receipts(self):
        s = self.suite
        verify = rs.verify_fabric262_publication
        with self.assertRaises(ValueError):
            verify(s, _hex(999), s["tag"])
        for change in (dict(refusals=[]), dict(cases=s["cases"][1:]), dict(sourcePlanSha256=_hex(999)),
                       dict(componentsZipSha256=_hex(999)), dict(producerSha256=_hex(999))):
            with self.subTest(fields=list(change)), self.assertRaises(ValueError):
                verify(dict(s, **change), s["producerSha256"], s["tag"])
        for group, changes in (
            ("cases", [dict(testedProducer=_hex(999)), dict(clientStrictVerified=False),
                       dict(worldContentRestored=False), dict(diagnosticsPassed=False), dict(source=_hex(99, 40))]),
            ("refusals", [dict(testedProducer=_hex(999)), dict(source=_hex(99, 40)), dict(errors=0),
                          dict(portExit=0), dict(atomicZeroDiskDiff=False), dict(sdkLockSha256=_hex(999)),
                          dict(afterTreeSha256=_hex(999)), dict(beforeTreeSha256=None, afterTreeSha256=None)])):
            for change in changes:
                bad = copy.deepcopy(s)
                bad[group][0].update(change)
                with self.subTest(group=group, change=change), self.assertRaises(ValueError):
                    verify(bad, s["producerSha256"], s["tag"])


class Fabric1192PublicationTest(unittest.TestCase):
    def setUp(self):
        suite = self.suite = _valid_suite(tag="v0.5.21")
        suite.update(schema="modporter.fabric1192-observations.v1",
                     componentsZipSha256=suite["producerSha256"])
        suite["from"], suite["to"] = rs.FABRIC1192
        suite["baselineProof"].update(loader="fabric", minecraft="1.20.1", javaMajor=17, loaderVersion="0.16.10")
        first = suite["cases"][0]
        first.update(id="flint-tools", source="44fcbac0cbd6a711db45957e6b81d12f24a7fb43", dependencyPayloads=[_hex(7)])
        second = dict(first, id="cactusnerf", source="c6374839b6ee8615e479bd16881f05d97c099445",
                      reportSha256=_hex(40), jarSha256=_hex(41), testedJar=_hex(41),
                      projectDigest=_hex(42), runtimeKey=_hex(43), builtPayload=_hex(44), testedPayload=_hex(44),
                      serverBoot1Sha256=_hex(45), serverBoot2Sha256=_hex(46), clientSha256=_hex(47),
                      rawLogSha256={key: _hex(i) for i, key in enumerate(first["rawLogSha256"], 201)})
        suite["cases"].append(second)
        suite["refusals"][0]["id"] = "negative-declaration"
        suite["refusals"].append(dict(suite["refusals"][0], id="skyblock-creator",
                                       source=_hex(54, 40), reportSha256=_hex(55)))

    def test_observations_require_exact_zip_and_both_sources_and_refusals(self):
        import release_coverage
        s = self.suite
        producer = s["producerSha256"]
        rs.verify_fabric1192_publication(s, producer, s["tag"])
        rows = list(release_coverage.report_rows(Path("verification-0.5.21-fabric1192.json"), s, s["tag"]))
        self.assertEqual([r[2]["id"] for r in rows], ["flint-tools", "cactusnerf"])
        a, b = s["cases"]
        for change in (dict(componentsZipSha256=_hex(999)), dict(cases=[a]), dict(refusals=s["refusals"][:1]),
                       dict(baselineProof=dict(s["baselineProof"], loaderVersion="0.16.9")),
                       dict(cases=[a, dict(b, source=a["source"])]),
                       dict(cases=[a, dict(b, clientStrictVerified=False)]),
                       dict(cases=[a, dict(b, dependencyPayloads=[])]),
                       dict(cases=[a, dict(b, reportSha256=a["reportSha256"])]),
                       dict(cases=[a, dict(b, runtimeKey=a["runtimeKey"])]),
                       dict(cases=[a, dict(b, rawLogSha256=a["rawLogSha256"])])):
            with self.subTest(fields=list(change)), self.assertRaises(ValueError):
                rs.verify_fabric1192_publication(dict(s, **change), producer, s["tag"])


class Fabric1182PublicationTest(unittest.TestCase):
    def setUp(self):
        s = self.suite = _valid_suite(tag="v0.5.22")
        s.update(schema="modporter.fabric1182-observations.v1", componentsZipSha256=s["producerSha256"])
        s["from"], s["to"] = rs.FABRIC1182
        s["baselineProof"].update(loader="fabric", minecraft="1.19.2", loaderVersion="0.16.10", javaMajor=17)
        case = s["cases"].pop()
        for n, (slug, commit) in enumerate((
            ("grind-enchantments", "55ab540b0e6cfa950a452331e95a47db059c137a"),
            ("custom-portal-api", "d8eb986528d59d58a599eb61df996d6fede0496c"),
            ("bee-fix", "ed83b68a50121dc96038470f622d31a4a1fb5b6e"),
            ("player-pressure-plates", "61260f4bead6adfa8d07b358d5428054ad17cd3a"),
        ), 1):
            seed = 100 * n
            logs = {key: _hex(i) for i, key in enumerate(case["rawLogSha256"], seed)}
            s["cases"].append(dict(case, id=slug, source=commit, rawLogSha256=logs,
                                   jarSha256=_hex(seed+10), testedJar=_hex(seed+10),
                                   testedPayload=_hex(seed+11), builtPayload=_hex(seed+11),
                                   runtimeKey=_hex(seed+12), projectDigest=_hex(seed+13),
                                   reportSha256=_hex(seed+14), dependencyPayloads=[_hex(30)],
                                   serverBoot1Sha256=logs["serverBoot1Log"], serverBoot2Sha256=logs["serverBoot2Log"],
                                   clientSha256=_hex(seed+15)))
        negative = s["refusals"].pop()
        for i, name in enumerate(("konkrete", "appleskin", "natures-compass", "simplechat", "dark-matter",
                                  "synth-range-negative", "synth-malformed-gradle-dsl"), 500):
            s["refusals"].append(dict(negative, id=name, source=_hex(i, 40), reportSha256=_hex(i+20)))

    def test_published_projects_come_only_from_verified_inputs(self):
        import release_coverage
        s = self.suite
        rows = release_coverage.report_rows(Path("verification-0.5.22-fabric1182.json"), s, s["tag"])
        self.assertEqual([(a, b, case["id"], kind) for a, b, case, kind in rows],
                         [(*rs.FABRIC1182, case["id"], "observation") for case in s["cases"]])

    def test_wrong_producer_route_sources_or_incomplete_runtime_are_rejected(self):
        s = self.suite
        a, b, *rest = s["cases"]
        for update in (dict(componentsZipSha256=_hex(909)), dict(to="fabric@1.20.1"),
                       dict(cases=s["cases"][:-1]), dict(refusals=s["refusals"][:-1]),
                       dict(baselineProof=dict(s["baselineProof"], minecraft="1.20.1")),
                       dict(refusals=[dict(s["refusals"][0], atomicZeroDiskDiff=False), *s["refusals"][1:]]),
                       *(dict(cases=[a, dict(b, **{key: a[key]}), *rest])
                         for key in ("source", "reportSha256", "projectDigest", "runtimeKey", "rawLogSha256")),
                       dict(cases=[a, dict(b, dependencyPayloads=[]), *rest]),
                       dict(cases=[a, dict(b, clientStrictVerified=False), *rest])):
            with self.subTest(fields=list(update)), self.assertRaises(ValueError):
                rs.verify_fabric1182_publication(dict(s, **update), s["producerSha256"], s["tag"])


if __name__ == "__main__":
    unittest.main()
