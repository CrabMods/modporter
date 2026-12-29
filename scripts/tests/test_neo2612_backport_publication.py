import copy
import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import release_scope as rs


def _hex(seed: int, length: int = 64) -> str:
    return hashlib.sha256(f"neo2612-backport-{seed}".encode("ascii")).hexdigest()[:length]


def _valid_suite(producer: str | None = None, tag: str = "v0.5.15") -> dict:
    prod = producer or _hex(1)
    prior_prod = _hex(2)
    cow_backport_digest = _hex(10)
    return {
        "schema": "modporter.neo2612-backport-observations.v1",
        "from": "neoforge@26.1.2",
        "to": "neoforge@1.21.1",
        "routeStatus": "EXPERIMENTAL",
        "tag": tag,
        "producerRun": 51999000001,
        "producerCommit": _hex(3, 40),
        "producerSha256": prod,
        "componentsZipSha256": prod,
        "offlineManifestRefusals": {
            name: dict(testedProducer=prod, offline=True, preCopy=False, atomicZeroDiskDiff=True,
                       portExit=1, reportSha256=_hex(index))
            for index, name in enumerate(("missing", "malformed", "duplicate", "symlink"), 900)
        },
        "policy": "verified-upstream-and-vanilla.v2",
        "roundtripPolicy": "verified-upstream-and-vanilla.v4",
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
                "id": "cow_tools",
                "kind": "native",
                "targetPlatform": "neoforge@1.21.1",
                "source": "b5393890bdb15b456420827e37815fe4b65eb93e",
                "reportSha256": _hex(11),
                "projectDigest": cow_backport_digest,
                "jarSha256": _hex(12),
                "testedJar": _hex(13),
                "builtPayload": _hex(14),
                "testedPayload": _hex(14),
                "testedProducer": prior_prod,
                "runtimeKey": _hex(15),
                "dependencyPayloads": [],
                "verification": "reused",
                "passed": True,
                "blockingErrors": [],
                "runtimeWarningPolicy": "verified-upstream-and-vanilla.v2",
                "serverBoot1Passed": True,
                "serverReloadPassed": True,
                "serverBoot1Port": 57320,
                "serverReloadPort": 57566,
                "creativeBrowsePassed": True,
                "dimensionVerifierPassed": True,
                "strictReceiptSha256": _hex(16),
                "verifierAuditV2Sha256": _hex(17),
                "dimensionReceiptSha256": _hex(18),
                "rawLogSha256": {
                    "buildLog": _hex(101),
                    "serverBoot1Log": _hex(102),
                    "serverBoot1GameLog": _hex(103),
                    "serverReloadLog": _hex(104),
                    "serverReloadGameLog": _hex(105),
                    "clientWorldLog": _hex(106),
                    "clientWorldGameLog": _hex(107),
                },
            },
            {
                "id": "player_presence_logger",
                "kind": "chain",
                "targetPlatform": "neoforge@1.21.1",
                "source": _hex(20),
                "upstreamSource": "574add8f88c1eb9757c84b33601324829fd6f14a",
                "previousHopReportSha256": _hex(21),
                "reportSha256": _hex(22),
                "projectDigest": _hex(23),
                "jarSha256": _hex(24),
                "testedJar": _hex(24),
                "builtPayload": _hex(25),
                "testedPayload": _hex(25),
                "testedProducer": prior_prod,
                "runtimeKey": _hex(26),
                "dependencyPayloads": [],
                "verification": "reused",
                "passed": True,
                "blockingErrors": [],
                "runtimeWarningPolicy": "verified-upstream-and-vanilla.v2",
                "serverBoot1Passed": True,
                "serverReloadPassed": True,
                "serverBoot1Port": 64644,
                "serverReloadPort": 61432,
                "creativeBrowsePassed": True,
                "dimensionVerifierPassed": True,
                "strictReceiptSha256": _hex(27),
                "verifierAuditV2Sha256": _hex(28),
                "dimensionReceiptSha256": _hex(29),
                "rawLogSha256": {
                    "buildLog": _hex(201),
                    "serverBoot1Log": _hex(202),
                    "serverBoot1GameLog": _hex(203),
                    "serverReloadLog": _hex(204),
                    "serverReloadGameLog": _hex(205),
                    "clientWorldLog": _hex(206),
                    "clientWorldGameLog": _hex(207),
                },
            },
            {
                "id": "cow_tools",
                "kind": "roundtrip",
                "targetPlatform": "neoforge@26.1.2",
                "source": cow_backport_digest,
                "reportSha256": _hex(31),
                "projectDigest": _hex(32),
                "jarSha256": _hex(33),
                "testedJar": _hex(33),
                "builtPayload": _hex(34),
                "testedPayload": _hex(34),
                "testedProducer": prod,
                "runtimeKey": _hex(35),
                "dependencyPayloads": [],
                "verification": "fresh",
                "passed": True,
                "blockingErrors": [],
                "runtimeWarningPolicy": "verified-upstream-and-vanilla.v4",
                "serverInitialPassed": True,
                "serverReopenPassed": True,
                "gameTestPassed": True,
                "clientStrictVerified": True,
                "serverInitialSha256": _hex(36),
                "serverReopenSha256": _hex(37),
                "gameTestSha256": _hex(38),
                "clientSha256": _hex(39),
                "acceptanceSha256": _hex(40),
                "rawLogSha256": {
                    "serverInitialLog": _hex(301),
                    "serverInitialGameLog": _hex(302),
                    "serverReopenLog": _hex(303),
                    "serverReopenGameLog": _hex(304),
                    "gameTestLog": _hex(305),
                    "gameTestGameLog": _hex(306),
                    "clientLog": _hex(307),
                    "clientGameLog": _hex(308),
                },
            },
        ],
        "refusals": [
            {
                "id": "constructionwand",
                "source": "bc64f11a7d799e921995821878a031bcfde4e22a",
                "status": "refused_target_lacks_semantics",
                "testedProducer": prod,
                "portExit": 1,
                "errors": 3,
                "reportSha256": _hex(41),
                "refusedApis": [
                    "net.minecraft.world.item.ToolMaterial",
                    "net.neoforged.neoforge.data.event.GatherDataEvent.Client",
                ],
            },
            {
                "id": "extragolems",
                "source": "097c99f2e27b001405ccb8d76cd4032c25ff87d4",
                "status": "refused_target_lacks_semantics",
                "testedProducer": prod,
                "portExit": 1,
                "errors": 116,
                "reportSha256": _hex(42),
            },
        ],
        "routeBRegression": {
            "baselineTag": "v0.5.13",
            "baselineProducerSha256": _hex(50),
            "byteIdenticalNonCowTools": True,
            "verifiedModsCount": 5,
            "elevenModStaticScanInterferenceCount": 0,
        },
    }


class Neo2612BackportPublicationTest(unittest.TestCase):
    def setUp(self):
        self.suite = _valid_suite()
        self.producer = self.suite["producerSha256"]

    def verify(self, suite=None, producer=None, tag="v0.5.15"):
        rs.verify_neo2612_backport_publication(
            self.suite if suite is None else suite,
            self.producer if producer is None else producer,
            tag,
        )

    def test_valid_suite_and_optional_1211_gametest_logs_pass(self):
        self.verify()
        with_gt = copy.deepcopy(self.suite)
        with_gt["cases"][0]["rawLogSha256"]["gameTestLog"] = _hex(401)
        with_gt["cases"][0]["rawLogSha256"]["gameTestGameLog"] = _hex(402)
        self.verify(with_gt)

    def test_rejects_swapped_producer_or_zero_hash_or_wrong_tag(self):
        with self.assertRaises(ValueError):
            self.verify(producer="0" * 64)
        with self.assertRaises(ValueError):
            self.verify(producer=_hex(999))
        with self.assertRaises(ValueError):
            self.verify(tag="v0.5.16")

    def test_rejects_foreign_roundtrip_source(self):
        bad = copy.deepcopy(self.suite)
        next(c for c in bad["cases"] if c["kind"] == "roundtrip")["source"] = _hex(900)
        with self.assertRaises(ValueError):
            self.verify(bad)

    def test_rejects_missing_or_duplicate_case(self):
        missing = copy.deepcopy(self.suite)
        missing["cases"].pop()
        with self.assertRaises(ValueError):
            self.verify(missing)
        dup = copy.deepcopy(self.suite)
        dup["cases"].append(copy.deepcopy(dup["cases"][0]))
        with self.assertRaises(ValueError):
            self.verify(dup)

    def test_rejects_unverified_roundtrip_client_or_missing_reopen(self):
        for field in ("clientStrictVerified", "serverInitialPassed", "serverReopenPassed", "gameTestPassed"):
            with self.subTest(field=field):
                bad = copy.deepcopy(self.suite)
                next(c for c in bad["cases"] if c["kind"] == "roundtrip")[field] = False
                with self.assertRaises(ValueError):
                    self.verify(bad)

    def test_rejects_wrong_warning_policy_or_missing_baseline_proof(self):
        bad_policy = copy.deepcopy(self.suite)
        bad_policy["roundtripPolicy"] = "verified-upstream-and-vanilla.v2"
        with self.assertRaises(ValueError):
            self.verify(bad_policy)
        bad_bp = copy.deepcopy(self.suite)
        bad_bp["baselineProof"]["loaderVersion"] = "21.1.0"
        with self.assertRaises(ValueError):
            self.verify(bad_bp)

    def test_rejects_mismatched_payload_or_fresh_producer_mismatch(self):
        bad_payload = copy.deepcopy(self.suite)
        bad_payload["cases"][0]["testedPayload"] = _hex(901)
        with self.assertRaises(ValueError):
            self.verify(bad_payload)
        bad_fresh = copy.deepcopy(self.suite)
        rt = next(c for c in bad_fresh["cases"] if c["kind"] == "roundtrip")
        rt["testedProducer"] = _hex(902)
        with self.assertRaises(ValueError):
            self.verify(bad_fresh)
        bad_fresh_jar = copy.deepcopy(self.suite)
        rt2 = next(c for c in bad_fresh_jar["cases"] if c["kind"] == "roundtrip")
        rt2["testedJar"] = _hex(903)
        with self.assertRaises(ValueError):
            self.verify(bad_fresh_jar)

    def test_rejects_reused_server_ports_or_replayed_or_unpaired_logs(self):
        bad_port = copy.deepcopy(self.suite)
        bad_port["cases"][0]["serverReloadPort"] = bad_port["cases"][0]["serverBoot1Port"]
        with self.assertRaises(ValueError):
            self.verify(bad_port)
        replayed_same = copy.deepcopy(self.suite)
        replayed_same["cases"][0]["rawLogSha256"]["serverReloadLog"] = (
            replayed_same["cases"][0]["rawLogSha256"]["serverBoot1Log"]
        )
        with self.assertRaises(ValueError):
            self.verify(replayed_same)
        replayed_cross = copy.deepcopy(self.suite)
        replayed_cross["cases"][1]["rawLogSha256"]["buildLog"] = (
            replayed_cross["cases"][0]["rawLogSha256"]["buildLog"]
        )
        with self.assertRaises(ValueError):
            self.verify(replayed_cross)
        unpaired_gt = copy.deepcopy(self.suite)
        unpaired_gt["cases"][0]["rawLogSha256"]["gameTestLog"] = _hex(403)
        with self.assertRaises(ValueError):
            self.verify(unpaired_gt)

    def test_rejects_omitted_or_invalid_refusals(self):
        omitted = copy.deepcopy(self.suite)
        omitted["refusals"].pop()
        with self.assertRaises(ValueError):
            self.verify(omitted)
        zero_err = copy.deepcopy(self.suite)
        zero_err["refusals"][1]["errors"] = 0
        with self.assertRaises(ValueError):
            self.verify(zero_err)
        missing_api = copy.deepcopy(self.suite)
        missing_api["refusals"][0]["refusedApis"] = ["net.minecraft.world.item.ToolMaterial"]
        with self.assertRaises(ValueError):
            self.verify(missing_api)

    def test_rejects_machine_paths_and_route_b_regression_failure(self):
        leaked = copy.deepcopy(self.suite)
        leaked["note"] = "Built under /var/lib/mp-lane-17/work"
        with self.assertRaises(ValueError):
            self.verify(leaked)
        bad_reg = copy.deepcopy(self.suite)
        bad_reg["routeBRegression"]["elevenModStaticScanInterferenceCount"] = 1
        with self.assertRaises(ValueError):
            self.verify(bad_reg)
        same_base = copy.deepcopy(self.suite)
        same_base["routeBRegression"]["baselineProducerSha256"] = self.producer
        with self.assertRaises(ValueError):
            self.verify(same_base)

    def test_ordinary_refusals_require_integer_exit_and_matching_producer(self):
        for i in range(len(self.suite["refusals"])):
            for key, value in (("portExit", True), ("portExit", 1.0), ("testedProducer", _hex(700)),
                               ("testedProducer", None)):
                with self.subTest(row=i, key=key, value=value):
                    suite = copy.deepcopy(self.suite)
                    row = suite["refusals"][i]
                    if value is None:
                        del row[key]
                    else:
                        row[key] = value
                    with self.assertRaisesRegex(ValueError, "refusal record"):
                        rs.verify_neo2612_candidate(suite, self.producer, suite["tag"])

    def test_reports_cannot_be_shared_by_cases_or_ordinary_refusals(self):
        for i in range(len(self.suite["cases"]) + len(self.suite["refusals"])):
            for j in range(i):
                with self.subTest(original=j, replay=i):
                    suite = copy.deepcopy(self.suite)
                    rows = suite["cases"] + suite["refusals"]
                    rows[i]["reportSha256"] = rows[j]["reportSha256"]
                    with self.assertRaisesRegex(ValueError, "Duplicate.*reportSha256"):
                        self.verify(suite)
                    with self.assertRaisesRegex(ValueError, "Duplicate.*reportSha256"):
                        rs.verify_neo2612_candidate(suite, self.producer, suite["tag"])

    def test_offline_controls_cannot_replay_any_other_report(self):
        for name in self.suite["offlineManifestRefusals"]:
            for row in self.suite["cases"] + self.suite["refusals"] + list(self.suite["offlineManifestRefusals"].values()):
                if row is self.suite["offlineManifestRefusals"][name]:
                    continue
                with self.subTest(control=name, digest=row["reportSha256"]):
                    suite = copy.deepcopy(self.suite)
                    suite["offlineManifestRefusals"][name]["reportSha256"] = row["reportSha256"]
                    with self.assertRaisesRegex(ValueError, "offline launcher manifest control"):
                        rs.verify_neo2612_candidate(suite, self.producer, suite["tag"])

    def test_historical_observation_is_not_candidate_evidence(self):
        archived = json.loads((ROOT / "docs/verification-0.5.15-neo2612-backport.json").read_bytes())
        rs.verify_neo2612_backport_publication(archived, archived["producerSha256"], archived["tag"])
        with self.assertRaises(ValueError):
            rs.verify_neo2612_candidate(archived, archived["producerSha256"], archived["tag"])
        archived["refusals"][0]["reportSha256"] = _hex(999)
        with self.assertRaisesRegex(ValueError, "refusal record"):
            rs.verify_neo2612_backport_publication(archived, archived["producerSha256"], archived["tag"])

    def test_candidate_rejects_pre_copy_replay_and_wrong_zip(self):
        def verify():
            rs.verify_neo2612_candidate(self.suite, self.producer, self.suite["tag"])
        verify()
        for field, value in (("preCopy", True), ("testedProducer", _hex(700)), ("reportSha256", _hex(901))):
            self.suite = _valid_suite()
            self.suite["offlineManifestRefusals"]["missing"][field] = value
            with self.assertRaises(ValueError):
                verify()
        self.suite = _valid_suite()
        self.suite["componentsZipSha256"] = _hex(800)
        with self.assertRaises(ValueError):
            verify()

    def test_cli_main_enforces_neo2612_backport_publication_when_affected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            import io
            archive = root / "modporter-0.5.15-components.zip"
            engine = io.BytesIO()
            with zipfile.ZipFile(engine, "w") as zf:
                zf.writestr(
                    "routes/migrations.json",
                    json.dumps([
                        {"id": "neoforge-26.1.2-to-neoforge-1.21.1",
                         "from": "neoforge@26.1.2",
                         "to": "neoforge@1.21.1",
                         "status": "EXPERIMENTAL"},
                    ]),
                )
            cli = io.BytesIO()
            with zipfile.ZipFile(cli, "w") as zf:
                zf.writestr("modporter-version.properties", "version=0.5.15")
            files = {"modporter": b"launcher", "modporter.cmd": b"win", "sdk/scripts/zip_sdk.py": b"helper",
                     "core/modporter.jar": cli.getvalue(), "core/engine.jar": engine.getvalue()}
            with zipfile.ZipFile(archive, "w") as zf:
                for name, data in files.items():
                    zf.writestr(name, data)
                zf.writestr("components.lock.json", json.dumps({
                    "version":"0.5.15", "format":1, "api":1, "components":{},
                    "files":{name:hashlib.sha256(data).hexdigest() for name,data in files.items()}
                }))
            digest = hashlib.sha256(archive.read_bytes()).hexdigest()
            head = _hex(60, 40)
            scope = {
                "base": _hex(61, 40),
                "head": head,
                "affected": [list(rs.NEOFORGE_BACKPORT)],
                "smoke": [list(rs.NEOFORGE_BACKPORT)],
            }
            docs_dir = root / "docs"
            docs_dir.mkdir()
            (docs_dir / "verification-0.5.15-neo2612-backport.json").write_text(
                json.dumps(_valid_suite(producer=digest, tag="v0.5.15")),
                encoding="utf-8",
            )
            receipts_dir = root / "receipts"
            receipts_dir.mkdir()
            standalone = {
                "schema": "modporter-standalone-release-v1",
                "verified": True,
                "candidateSha256": digest, "distribution": "components.zip", "sdkRoutes": [],
                "scope": scope,
                "routes": [
                    {
                        "from": rs.NEOFORGE_BACKPORT[0],
                        "to": rs.NEOFORGE_BACKPORT[1],
                        "producer": digest,
                        "reportSha256": _hex(70),
                        "built": [{"name": "smoke2612-1.0.0.jar", "sha256": _hex(71)}],
                    }
                ],
            }
            for host in ("ubuntu", "windows"):
                (receipts_dir / f"{host}.json").write_text(json.dumps(standalone), encoding="utf-8")

            argv = [
                "release_scope.py",
                "--scope", json.dumps(scope),
                "--tag", "v0.5.15",
                "--components-zip", str(archive),
                "--receipts", str(receipts_dir),
            ]
            orig_cwd = Path.cwd()
            try:
                import os
                os.chdir(root)
                with patch.object(rs, "git", return_value=head), patch.object(sys, "argv", argv):
                    rs.main()
                # Tamper with the verification JSON and confirm main() fails closed.
                bad = _valid_suite(producer=digest, tag="v0.5.15")
                bad["cases"][2]["clientStrictVerified"] = False
                (docs_dir / "verification-0.5.15-neo2612-backport.json").write_text(
                    json.dumps(bad), encoding="utf-8"
                )
                with patch.object(rs, "git", return_value=head), patch.object(sys, "argv", argv):
                    with self.assertRaises(ValueError):
                        rs.main()
            finally:
                os.chdir(orig_cwd)


if __name__ == "__main__":
    unittest.main()
