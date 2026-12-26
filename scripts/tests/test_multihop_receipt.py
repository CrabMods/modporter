import copy
import json
import os
import re
import struct
import sys
import tempfile
import unittest
import zipfile
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import components
from strict_artifacts import runtime_payload, sha256
import verify_multihop_receipt as vmr


def _write_file(path: Path, text: str) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8", newline="\n")
    return path


def _write_jar(path: Path, entries: list[tuple[str, bytes, int, tuple[int, int, int, int, int, int]]]) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    body = bytearray()
    central = bytearray()
    for name, data, flag_bits, dt in entries:
        name_bytes = name.encode("utf-8")
        crc = zlib.crc32(data) & 0xFFFFFFFF
        dos_time = (dt[3] << 11) | (dt[4] << 5) | (dt[5] // 2)
        dos_date = ((dt[0] - 1980) << 9) | (dt[1] << 5) | dt[2]
        local_offset = len(body)
        flags = flag_bits | 0x0800
        body += struct.pack(
            "<IHHHHHIIIHH",
            0x04034B50, 20, flags, 0, dos_time, dos_date, crc, len(data), len(data), len(name_bytes), 0,
        )
        body += name_bytes
        body += data
        central += struct.pack(
            "<IHHHHHHIIIHHHHHII",
            0x02014B50, 20, 20, flags, 0, dos_time, dos_date, crc, len(data), len(data),
            len(name_bytes), 0, 0, 0, 0, 0, local_offset,
        )
        central += name_bytes
    cen_offset = len(body)
    body += central
    body += struct.pack(
        "<IHHHHIIH",
        0x06054B50, 0, 0, len(entries), len(entries), len(central), cen_offset, 0,
    )
    path.write_bytes(bytes(body))
    return path


def _build_valid_chain(
    root: Path,
    edges: list[str],
    *,
    allow_experimental: bool = True,
    include_final_out: bool = True,
    routes_by_id: dict | None = None,
    packs_by_id: dict | None = None,
):
    catalog = components.load(ROOT)
    routes = catalog.routes if routes_by_id is None else routes_by_id
    packs = catalog.packs if packs_by_id is None else packs_by_id
    src = root / "src-mod"
    _write_file(src / "gradle.properties", "minecraft_version=1.16.5\n")
    _write_file(src / "src/main/java/example/ModMain.java", "package example;\nclass ModMain { int stage = 0; }\n")
    # Include a .git file in source to verify ProjectCopy-aligned exclusion on source inventory.
    _write_file(src / ".git", "gitdir: /unused\n")

    producer_jar = _write_jar(
        root / "modporter-test-all.jar",
        [("META-INF/MANIFEST.MF", b"Manifest-Version: 1.0\n", 0, (2020, 1, 1, 0, 0, 0))],
    )
    producer_sha = sha256(producer_jar)

    inter = root / "intermediate"
    inter.mkdir(parents=True, exist_ok=True)
    receipt_path = inter / "multihop-receipt.json"
    receipt_base = receipt_path.parent

    source_sha = vmr.compute_directory_inventory_sha256(src, exclude_project_copy_ignored=True)
    prev_dir = src
    prev_sha = source_sha
    prev_prov_sha = source_sha
    hops = []

    for idx, edge_id in enumerate(edges, start=1):
        edge = routes[edge_id]
        hop_dir = inter / f"hop-{idx:02d}-{edge_id}"
        proj = hop_dir / "project"
        _write_file(proj / "gradle.properties", f"minecraft_version={edge['to'].split('@')[1]}\n")
        _write_file(proj / "src/main/java/example/ModMain.java", f"package example;\nclass ModMain {{ int stage = {idx}; }}\n")
        report = _write_file(hop_dir / "report.md", f"# Hop {idx} ({edge_id})\n")
        rule_report = _write_file(hop_dir / "rule-report.json", json.dumps({"schemaVersion": 1, "route": edge_id}) + "\n")
        out_sha = vmr.compute_directory_inventory_sha256(proj, exclude_project_copy_ignored=False)

        requires_sdk = any(packs[p].get("requiresSdkPair", False) for p in edge["rulePacks"])
        sdk_lock_sha = None
        sdk_lock_path = None
        if requires_sdk:
            sdk_file = _write_file(root / f"sdk-{idx}.json", json.dumps({"route": edge_id}))
            sdk_lock_sha = sha256(sdk_file)
            sdk_lock_path = os.path.relpath(sdk_file, receipt_base).replace("\\", "/")

        pack_revisions = {p: packs[p]["revision"] for p in edge["rulePacks"]}
        hop_prov_sha = vmr.compute_hop_provenance_sha256(
            hop_index=idx,
            edge_id=edge_id,
            from_coord=edge["from"],
            to_coord=edge["to"],
            producer_sha256=producer_sha,
            sdk_lock_sha256=sdk_lock_sha,
            rule_pack_revisions=pack_revisions,
            input_inventory_sha256=prev_sha,
            output_inventory_sha256=out_sha,
            previous_hop_provenance_sha256=prev_prov_sha,
        )

        hops.append({
            "hopIndex": idx,
            "edgeId": edge_id,
            "from": edge["from"],
            "to": edge["to"],
            "routeStatus": edge["status"],
            "validationProfile": edge["validationProfile"],
            "rulePackRevisions": pack_revisions,
            "producerSha256": producer_sha,
            "sdkLockPath": sdk_lock_path,
            "sdkLockSha256": sdk_lock_sha,
            "inputDir": os.path.relpath(prev_dir, receipt_base).replace("\\", "/"),
            "outputDir": os.path.relpath(proj, receipt_base).replace("\\", "/"),
            "inputInventorySha256": prev_sha,
            "outputInventorySha256": out_sha,
            "previousHopProvenanceSha256": prev_prov_sha,
            "hopProvenanceSha256": hop_prov_sha,
            "reportPath": os.path.relpath(report, receipt_base).replace("\\", "/"),
            "reportSha256": sha256(report),
            "ruleReportPath": os.path.relpath(rule_report, receipt_base).replace("\\", "/"),
            "ruleReportSha256": sha256(rule_report),
            "errorCount": 0,
            "refusalCount": 0,
            "skippedCount": 0,
            "changeCount": 2,
            "status": "PASSED",
        })
        prev_dir = proj
        prev_sha = out_sha
        prev_prov_sha = hop_prov_sha

    final_out = None
    final_sha = None
    if include_final_out:
        final_out_path = root / "final-out"
        last_edge = routes[edges[-1]]
        _write_file(final_out_path / "gradle.properties", f"minecraft_version={last_edge['to'].split('@')[1]}\n")
        _write_file(
            final_out_path / "src/main/java/example/ModMain.java",
            f"package example;\nclass ModMain {{ int stage = {len(edges)}; }}\n",
        )
        final_out = os.path.relpath(final_out_path, receipt_base).replace("\\", "/")
        final_sha = prev_sha

    receipt = {
        "schema": vmr.RECEIPT_SCHEMA,
        "status": "COMPLETED",
        "from": routes[edges[0]]["from"],
        "to": routes[edges[-1]]["to"],
        "allowExperimental": allow_experimental,
        "plannedEdges": edges,
        "sourceDir": os.path.relpath(src, receipt_base).replace("\\", "/"),
        "sourceInventorySha256": source_sha,
        "intermediateRoot": ".",
        "finalOutputDir": final_out,
        "finalOutputInventorySha256": final_sha,
        "producerVersion": "0.5.13",
        "producerSha256": producer_sha,
        "producerJarPath": os.path.relpath(producer_jar, receipt_base).replace("\\", "/"),
        "failedAtHopIndex": None,
        "failureReason": None,
        "hops": hops,
    }
    receipt_path.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    return receipt_path, receipt, src, inter, producer_sha


class MultiHopReceiptVerifierTest(unittest.TestCase):
    def test_valid_two_hop_and_three_hop_chains_verify(self):
        with tempfile.TemporaryDirectory() as tmp:
            r2, _, _, _, prod2 = _build_valid_chain(
                Path(tmp) / "two",
                ["forge-1.20.1-to-neoforge-1.21.1", "neoforge-1.21.1-to-neoforge-26.1.2"],
            )
            summary2 = vmr.verify_multihop_receipt(r2, expected_producer_sha256=prod2)
            self.assertTrue(summary2["verified"])
            self.assertEqual(summary2["hops"], 2)
            self.assertEqual(summary2["from"], "forge@1.20.1")
            self.assertEqual(summary2["to"], "neoforge@26.1.2")

            r3, _, _, _, prod3 = _build_valid_chain(
                Path(tmp) / "three",
                [
                    "forge-1.16.5-to-forge-1.18.2",
                    "forge-1.18.2-to-forge-1.19.2",
                    "forge-1.19.2-to-forge-1.20.1",
                ],
            )
            summary3 = vmr.verify_multihop_receipt(r3, expected_producer_sha256=prod3)
            self.assertTrue(summary3["verified"])
            self.assertEqual(summary3["hops"], 3)
            self.assertEqual(summary3["from"], "forge@1.16.5")
            self.assertEqual(summary3["to"], "forge@1.20.1")

    def test_all_registered_origin_main_chains_and_roundtrip_cycle_refusal(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)

            # 1. Legacy Forge 3-hop chain: forge@1.7.10 -> 1.8.9 -> 1.12.2 -> 1.16.5
            r_legacy, _, _, inter_legacy, prod_legacy = _build_valid_chain(
                base / "legacy-3hop",
                [
                    "forge-1.7.10-to-forge-1.8.9",
                    "forge-1.8.9-to-forge-1.12.2",
                    "forge-1.12.2-to-forge-1.16.5",
                ],
            )
            s_legacy = vmr.verify_multihop_receipt(r_legacy, expected_producer_sha256=prod_legacy)
            self.assertEqual((s_legacy["from"], s_legacy["to"], s_legacy["hops"]), ("forge@1.7.10", "forge@1.16.5", 3))
            self.assertEqual(vmr.main([str(r_legacy), "--expected-producer-sha256", prod_legacy]), 0)
            _write_file(inter_legacy / "hop-02-forge-1.8.9-to-forge-1.12.2/project/tamper.txt", "bad")
            self.assertEqual(vmr.main([str(r_legacy)]), 1)

            # 2. Full 5-hop Forge -> NeoForge 26.1.2 chain (mixed SDK-locked hops 1-3 + non-SDK hops 4-5)
            r_five, rec_five, _, inter_five, prod_five = _build_valid_chain(
                base / "five-hop",
                [
                    "forge-1.16.5-to-forge-1.18.2",
                    "forge-1.18.2-to-forge-1.19.2",
                    "forge-1.19.2-to-forge-1.20.1",
                    "forge-1.20.1-to-neoforge-1.21.1",
                    "neoforge-1.21.1-to-neoforge-26.1.2",
                ],
            )
            s_five = vmr.verify_multihop_receipt(r_five, expected_producer_sha256=prod_five)
            self.assertEqual((s_five["from"], s_five["to"], s_five["hops"]), ("forge@1.16.5", "neoforge@26.1.2", 5))
            self.assertEqual(vmr.main([str(r_five), "--expected-producer-sha256", prod_five]), 0)
            # Unexpected SDK lock on non-SDK hop 4 must fail
            bad_sdk = copy.deepcopy(rec_five)
            bad_sdk["hops"][3]["sdkLockSha256"] = "c" * 64
            p_bad_sdk = inter_five / "unexpected-sdk.json"
            p_bad_sdk.write_text(json.dumps(bad_sdk), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "does not require an SDK lock"):
                vmr.verify_multihop_receipt(p_bad_sdk)
            # Tampering hop 3 intermediate inventory must fail
            _write_file(inter_five / "hop-03-forge-1.19.2-to-forge-1.20.1/project/tamper.txt", "bad")
            with self.assertRaisesRegex(ValueError, "Tampered intermediate inventory at hop 3"):
                vmr.verify_multihop_receipt(r_five)

            # 3. Fabric 2-hop chain: fabric@1.20.1 -> 1.21.1 -> 26.1.2
            r_fab, _, _, inter_fab, prod_fab = _build_valid_chain(
                base / "fabric-2hop",
                [
                    "fabric-1.20.1-to-fabric-1.21.1",
                    "fabric-1.21.1-to-fabric-26.1.2",
                ],
            )
            s_fab = vmr.verify_multihop_receipt(r_fab, expected_producer_sha256=prod_fab)
            self.assertEqual((s_fab["from"], s_fab["to"], s_fab["hops"]), ("fabric@1.20.1", "fabric@26.1.2", 2))
            self.assertEqual(vmr.main([str(r_fab), "--expected-producer-sha256", prod_fab]), 0)
            _write_file(inter_fab / "hop-01-fabric-1.20.1-to-fabric-1.21.1/project/tamper.txt", "bad")
            self.assertEqual(vmr.main([str(r_fab)]), 1)

            # 4. Round-trip cycle: forge@1.19.2 -> 1.20.1 -> 1.19.2 MUST be rejected
            r_rt, rec_rt, _, inter_rt, _ = _build_valid_chain(
                base / "roundtrip-cycle",
                [
                    "forge-1.19.2-to-forge-1.20.1",
                    "forge-1.20.1-to-forge-1.19.2",
                ],
            )
            with self.assertRaisesRegex(ValueError, "identical"):
                vmr.verify_multihop_receipt(r_rt)
            self.assertEqual(vmr.main([str(r_rt)]), 1)
            # Even if receipt.to is altered so from != to, explicit cycle check still rejects hop 2!
            forged_rt = copy.deepcopy(rec_rt)
            forged_rt["to"] = "neoforge@1.21.1"
            p_forged_rt = inter_rt / "forged-cycle.json"
            p_forged_rt.write_text(json.dumps(forged_rt), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Cycle detected"):
                vmr.verify_multihop_receipt(p_forged_rt)

    def test_rejects_tampered_intermediate_inventory(self):
        with tempfile.TemporaryDirectory() as tmp:
            receipt_path, _, _, inter, _ = _build_valid_chain(
                Path(tmp),
                ["forge-1.18.2-to-forge-1.19.2", "forge-1.19.2-to-forge-1.20.1"],
            )
            hop1_java = inter / "hop-01-forge-1.18.2-to-forge-1.19.2/project/src/main/java/example/ModMain.java"
            hop1_java.write_text("package example;\nclass ModMain { int stage = 999; }\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Tampered intermediate inventory at hop 1"):
                vmr.verify_multihop_receipt(receipt_path)

    def test_rejects_missing_hop(self):
        with tempfile.TemporaryDirectory() as tmp:
            receipt_path, receipt, _, _, _ = _build_valid_chain(
                Path(tmp),
                [
                    "forge-1.16.5-to-forge-1.18.2",
                    "forge-1.18.2-to-forge-1.19.2",
                    "forge-1.19.2-to-forge-1.20.1",
                ],
            )
            tampered = copy.deepcopy(receipt)
            tampered["hops"].pop()
            receipt_path.write_text(json.dumps(tampered, indent=2), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Missing or extra hops"):
                vmr.verify_multihop_receipt(receipt_path)

    def test_rejects_broken_chain_link(self):
        with tempfile.TemporaryDirectory() as tmp:
            receipt_path, receipt, _, _, _ = _build_valid_chain(
                Path(tmp),
                ["forge-1.18.2-to-forge-1.19.2", "forge-1.19.2-to-forge-1.20.1"],
            )
            tampered = copy.deepcopy(receipt)
            tampered["hops"][1]["inputInventorySha256"] = "a" * 64
            receipt_path.write_text(json.dumps(tampered, indent=2), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Broken chain link at hop 2"):
                vmr.verify_multihop_receipt(receipt_path)

    def test_rejects_skipped_minecraft_version_even_with_custom_route_catalog(self):
        with tempfile.TemporaryDirectory() as tmp:
            receipt_path, receipt, _, _, _ = _build_valid_chain(
                Path(tmp),
                ["forge-1.18.2-to-forge-1.19.2", "forge-1.19.2-to-forge-1.20.1"],
            )
            catalog = components.load(ROOT)
            custom_routes = copy.deepcopy(catalog.routes)
            custom_packs = copy.deepcopy(catalog.packs)
            custom_routes["forge-1.16.5-to-forge-1.19.2"] = {
                "id": "forge-1.16.5-to-forge-1.19.2",
                "from": "forge@1.16.5",
                "to": "forge@1.19.2",
                "status": "AVAILABLE",
                "rulePacks": ["forge1182-forge1192"],
                "validationProfile": "synthetic",
            }
            tampered = copy.deepcopy(receipt)
            tampered["from"] = "forge@1.16.5"
            tampered["plannedEdges"][0] = "forge-1.16.5-to-forge-1.19.2"
            tampered["hops"][0]["edgeId"] = "forge-1.16.5-to-forge-1.19.2"
            tampered["hops"][0]["from"] = "forge@1.16.5"
            tampered["hops"][0]["routeStatus"] = "AVAILABLE"
            receipt_path.write_text(json.dumps(tampered, indent=2), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "skips Minecraft versions"):
                vmr.verify_multihop_receipt(receipt_path, routes_by_id=custom_routes, packs_by_id=custom_packs)

    def test_rejects_non_experimental_flag_missing_sdk_partial_failure_and_producer_mismatch(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            receipt_path, receipt, src, inter, prod = _build_valid_chain(
                base,
                ["forge-1.18.2-to-forge-1.19.2", "forge-1.19.2-to-forge-1.20.1"],
            )

            # 1. Expected producer mismatch
            with self.assertRaisesRegex(ValueError, "Producer JAR SHA-256 mismatch"):
                vmr.verify_multihop_receipt(receipt_path, expected_producer_sha256="b" * 64)

            # 2. Non-experimental refusal
            no_exp = copy.deepcopy(receipt)
            no_exp["allowExperimental"] = False
            p_no_exp = inter / "no-exp.json"
            p_no_exp.write_text(json.dumps(no_exp), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "allowExperimental=false"):
                vmr.verify_multihop_receipt(p_no_exp)

            # 3. Missing SDK lock digest on SDK-locked hop
            no_sdk = copy.deepcopy(receipt)
            no_sdk["hops"][0]["sdkLockSha256"] = None
            p_no_sdk = inter / "no-sdk.json"
            p_no_sdk.write_text(json.dumps(no_sdk), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "sdkLockSha256"):
                vmr.verify_multihop_receipt(p_no_sdk)

            # 4. Partial failure receipt rejected
            failed = copy.deepcopy(receipt)
            failed["status"] = "FAILED"
            failed["failedAtHopIndex"] = 2
            failed["failureReason"] = "Hop 2 failed closed"
            p_fail = inter / "failed.json"
            p_fail.write_text(json.dumps(failed), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "not COMPLETED"):
                vmr.verify_multihop_receipt(p_fail)

            # 5. Tampered report file
            report = inter / "hop-01-forge-1.18.2-to-forge-1.19.2/report.md"
            orig_report = report.read_bytes()
            report.write_bytes(orig_report + b"tampered\n")
            with self.assertRaisesRegex(ValueError, "Tampered hop\\[1\\]\\.report"):
                vmr.verify_multihop_receipt(receipt_path)
            report.write_bytes(orig_report)

            # 6. Tampered source directory
            _write_file(src / "extra.txt", "drift\n")
            with self.assertRaisesRegex(ValueError, "Source directory inventory tampered"):
                vmr.verify_multihop_receipt(receipt_path)

    def test_cli_main_exit_codes(self):
        with tempfile.TemporaryDirectory() as tmp:
            receipt_path, _, _, inter, prod = _build_valid_chain(
                Path(tmp),
                ["forge-1.20.1-to-neoforge-1.21.1", "neoforge-1.21.1-to-neoforge-26.1.2"],
            )
            self.assertEqual(vmr.main([str(receipt_path), "--expected-producer-sha256", prod]), 0)
            _write_file(inter / "hop-01-forge-1.20.1-to-neoforge-1.21.1/project/tamper.txt", "bad")
            self.assertEqual(vmr.main([str(receipt_path)]), 1)

    def test_wave3_26_2_and_same_version_cross_loader_chains_and_refusals(self):
        # 1. Direct adjacency checks on extended ladder
        self.assertEqual(vmr.STEP_BY_VERSION["26.1.2"], 8)
        self.assertEqual(vmr.STEP_BY_VERSION["26.2"], 9)
        self.assertTrue(vmr._is_adjacent_minecraft("neoforge@26.1.2", "neoforge@26.2"))
        self.assertTrue(vmr._is_adjacent_minecraft("neoforge@26.2", "neoforge@26.1.2"))
        self.assertTrue(vmr._is_adjacent_minecraft("fabric@26.1.2", "fabric@26.2"))
        self.assertTrue(vmr._is_adjacent_minecraft("neoforge@1.21.1", "fabric@1.21.1"))
        self.assertTrue(vmr._is_adjacent_minecraft("fabric@1.21.1", "neoforge@1.21.1"))
        self.assertTrue(vmr._is_adjacent_minecraft("neoforge@26.2", "fabric@26.2"))
        self.assertFalse(vmr._is_adjacent_minecraft("neoforge@1.21.1", "neoforge@1.21.1"))
        self.assertFalse(vmr._is_adjacent_minecraft("forge@1.18.1", "fabric@1.18.2"))
        self.assertFalse(vmr._is_adjacent_minecraft("neoforge@1.21.1", "neoforge@26.2"))
        self.assertFalse(vmr._is_adjacent_minecraft("forge@99.0", "fabric@99.0"))

        catalog = components.load(ROOT)
        routes = copy.deepcopy(catalog.routes)
        packs = copy.deepcopy(catalog.packs)
        packs.update({
            "neoforge1211-fabric1211": {"id": "neoforge1211-fabric1211", "revision": 1, "requiresSdkPair": False},
            "fabric1211-neoforge1211": {"id": "fabric1211-neoforge1211", "revision": 1, "requiresSdkPair": False},
            "neoforge2612-neoforge262": {"id": "neoforge2612-neoforge262", "revision": 1, "requiresSdkPair": False},
            "fabric2612-fabric262": {"id": "fabric2612-fabric262", "revision": 1, "requiresSdkPair": False},
            "neoforge1211-neoforge262-skip": {"id": "neoforge1211-neoforge262-skip", "revision": 1, "requiresSdkPair": False},
        })
        routes.update({
            "neoforge-1.21.1-to-fabric-1.21.1": {
                "id": "neoforge-1.21.1-to-fabric-1.21.1",
                "from": "neoforge@1.21.1",
                "to": "fabric@1.21.1",
                "status": "EXPERIMENTAL",
                "rulePacks": ["neoforge1211-fabric1211"],
                "validationProfile": "fabric-1.21.1",
            },
            "fabric-1.21.1-to-neoforge-1.21.1": {
                "id": "fabric-1.21.1-to-neoforge-1.21.1",
                "from": "fabric@1.21.1",
                "to": "neoforge@1.21.1",
                "status": "EXPERIMENTAL",
                "rulePacks": ["fabric1211-neoforge1211"],
                "validationProfile": "neoforge-1.21.1-strict11",
            },
            "neoforge-26.1.2-to-neoforge-26.2": {
                "id": "neoforge-26.1.2-to-neoforge-26.2",
                "from": "neoforge@26.1.2",
                "to": "neoforge@26.2",
                "status": "EXPERIMENTAL",
                "rulePacks": ["neoforge2612-neoforge262"],
                "validationProfile": "neoforge-26.2",
            },
            "fabric-26.1.2-to-fabric-26.2": {
                "id": "fabric-26.1.2-to-fabric-26.2",
                "from": "fabric@26.1.2",
                "to": "fabric@26.2",
                "status": "EXPERIMENTAL",
                "rulePacks": ["fabric2612-fabric262"],
                "validationProfile": "fabric-26.2",
            },
            "neoforge-1.21.1-to-neoforge-26.2-skip": {
                "id": "neoforge-1.21.1-to-neoforge-26.2-skip",
                "from": "neoforge@1.21.1",
                "to": "neoforge@26.2",
                "status": "AVAILABLE",
                "rulePacks": ["neoforge1211-neoforge262-skip"],
                "validationProfile": "neoforge-26.2",
            },
        })

        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)

            # 2. Positive cross-loader chain: forge@1.20.1 -> neoforge@1.21.1 -> fabric@1.21.1
            r_xl, rec_xl, _, inter_xl, prod_xl = _build_valid_chain(
                base / "xloader",
                ["forge-1.20.1-to-neoforge-1.21.1", "neoforge-1.21.1-to-fabric-1.21.1"],
                routes_by_id=routes,
                packs_by_id=packs,
            )
            summary_xl = vmr.verify_multihop_receipt(
                r_xl, expected_producer_sha256=prod_xl, routes_by_id=routes, packs_by_id=packs
            )
            self.assertEqual((summary_xl["from"], summary_xl["to"], summary_xl["hops"]), ("forge@1.20.1", "fabric@1.21.1", 2))
            # Tampered intermediate rejected
            tamper_xl = _write_file(inter_xl / "hop-02-neoforge-1.21.1-to-fabric-1.21.1/project/tamper.txt", "bad")
            with self.assertRaisesRegex(ValueError, "Tampered intermediate inventory at hop 2"):
                vmr.verify_multihop_receipt(r_xl, routes_by_id=routes, packs_by_id=packs)
            tamper_xl.unlink()

            # 3. Positive 26.2 chain: neoforge@1.21.1 -> neoforge@26.1.2 -> neoforge@26.2
            r_262, rec_262, _, inter_262, prod_262 = _build_valid_chain(
                base / "neo262",
                ["neoforge-1.21.1-to-neoforge-26.1.2", "neoforge-26.1.2-to-neoforge-26.2"],
                routes_by_id=routes,
                packs_by_id=packs,
            )
            summary_262 = vmr.verify_multihop_receipt(
                r_262, expected_producer_sha256=prod_262, routes_by_id=routes, packs_by_id=packs
            )
            self.assertEqual((summary_262["from"], summary_262["to"], summary_262["hops"]), ("neoforge@1.21.1", "neoforge@26.2", 2))
            # Broken chain link rejected
            broken = copy.deepcopy(rec_262)
            broken["hops"][1]["inputInventorySha256"] = "e" * 64
            p_broken = inter_262 / "broken-262.json"
            p_broken.write_text(json.dumps(broken), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Broken chain link at hop 2"):
                vmr.verify_multihop_receipt(p_broken, routes_by_id=routes, packs_by_id=packs)

            # 4. Positive 3-hop combined cross-loader + 26.2: neoforge@1.21.1 -> fabric@1.21.1 -> fabric@26.1.2 -> fabric@26.2
            r_comb, _, _, _, prod_comb = _build_valid_chain(
                base / "combined-262",
                [
                    "neoforge-1.21.1-to-fabric-1.21.1",
                    "fabric-1.21.1-to-fabric-26.1.2",
                    "fabric-26.1.2-to-fabric-26.2",
                ],
                routes_by_id=routes,
                packs_by_id=packs,
            )
            summary_comb = vmr.verify_multihop_receipt(
                r_comb, expected_producer_sha256=prod_comb, routes_by_id=routes, packs_by_id=packs
            )
            self.assertEqual((summary_comb["from"], summary_comb["to"], summary_comb["hops"]), ("neoforge@1.21.1", "fabric@26.2", 3))

            # 5. Negative: cross-loader cycle neoforge@1.21.1 -> fabric@1.21.1 -> neoforge@1.21.1 rejected!
            r_cyc, rec_cyc, _, inter_cyc, _ = _build_valid_chain(
                base / "xloader-cycle",
                ["neoforge-1.21.1-to-fabric-1.21.1", "fabric-1.21.1-to-neoforge-1.21.1"],
                routes_by_id=routes,
                packs_by_id=packs,
            )
            with self.assertRaisesRegex(ValueError, "identical"):
                vmr.verify_multihop_receipt(r_cyc, routes_by_id=routes, packs_by_id=packs)
            forged_cyc = copy.deepcopy(rec_cyc)
            forged_cyc["to"] = "neoforge@26.1.2"
            p_forged_cyc = inter_cyc / "forged-xloader-cycle.json"
            p_forged_cyc.write_text(json.dumps(forged_cyc), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Cycle detected"):
                vmr.verify_multihop_receipt(p_forged_cyc, routes_by_id=routes, packs_by_id=packs)

            # 6. Negative: non-adjacent skip directly to 26.2 rejected!
            r_skip, _, _, _, _ = _build_valid_chain(
                base / "skip-262",
                ["forge-1.20.1-to-neoforge-1.21.1", "neoforge-1.21.1-to-neoforge-26.2-skip"],
                routes_by_id=routes,
                packs_by_id=packs,
            )
            with self.assertRaisesRegex(ValueError, "skips Minecraft versions"):
                vmr.verify_multihop_receipt(r_skip, routes_by_id=routes, packs_by_id=packs)

    def test_strict_chain_reopen_invalidates_downstream_on_intermediate_producer_sdk_or_inventory_change(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            edges = [
                "forge-1.16.5-to-forge-1.18.2",
                "forge-1.18.2-to-forge-1.19.2",
                "forge-1.19.2-to-forge-1.20.1",
            ]
            receipt_path, receipt, _, inter, prod = _build_valid_chain(base, edges)
            expected_locks = {h["edgeId"]: h["sdkLockSha256"] for h in receipt["hops"]}

            # Baseline reopen passes with full provenance chain & expected SDK lock map.
            ok = vmr.verify_multihop_receipt(
                receipt_path,
                expected_producer_sha256=prod,
                expected_sdk_lock_sha256_by_edge=expected_locks,
            )
            self.assertTrue(ok["verified"])
            self.assertEqual(ok["hops"], 3)

            # 1a. Mutating intermediate hop 2 producerSha256 fails closed.
            bad_prod = copy.deepcopy(receipt)
            bad_prod["hops"][1]["producerSha256"] = "1" * 64
            p_bad_prod = inter / "bad-hop2-prod.json"
            p_bad_prod.write_text(json.dumps(bad_prod), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "producerSha256 mismatch"):
                vmr.verify_multihop_receipt(p_bad_prod, expected_producer_sha256=prod)

            # 1b. Stripping per-hop producerSha256 on hop 2 fails closed.
            strip_prod = copy.deepcopy(receipt)
            strip_prod["hops"][1]["producerSha256"] = None
            p_strip_prod = inter / "strip-hop2-prod.json"
            p_strip_prod.write_text(json.dumps(strip_prod), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Inconsistent per-hop producerSha256"):
                vmr.verify_multihop_receipt(p_strip_prod, expected_producer_sha256=prod)

            # 2a. Modifying hop 2 on-disk sdk-2.json invalidates reopen fail-closed.
            sdk2 = base / "sdk-2.json"
            orig_sdk2 = sdk2.read_bytes()
            sdk2.write_bytes(orig_sdk2 + b"\n")
            with self.assertRaisesRegex(ValueError, "Tampered or changed SDK lock at hop 2"):
                vmr.verify_multihop_receipt(receipt_path, expected_producer_sha256=prod)
            sdk2.write_bytes(orig_sdk2)

            # 2b. Mutating hop 1 sdkLockSha256 (even if hop 1 provenance is recomputed and sdkLockPath removed)
            #     still invalidates downstream hop 2's previousHopProvenanceSha256 fail-closed!
            fake_sdk = "4" * 64
            mut_sdk = copy.deepcopy(receipt)
            h0 = mut_sdk["hops"][0]
            h0["sdkLockPath"] = None
            h0["sdkLockSha256"] = fake_sdk
            h0["hopProvenanceSha256"] = vmr.compute_hop_provenance_sha256(
                hop_index=1,
                edge_id=h0["edgeId"],
                from_coord=h0["from"],
                to_coord=h0["to"],
                producer_sha256=prod,
                sdk_lock_sha256=fake_sdk,
                rule_pack_revisions=h0["rulePackRevisions"],
                input_inventory_sha256=h0["inputInventorySha256"],
                output_inventory_sha256=h0["outputInventorySha256"],
                previous_hop_provenance_sha256=receipt["sourceInventorySha256"],
            )
            p_mut_sdk = inter / "mut-hop1-sdk.json"
            p_mut_sdk.write_text(json.dumps(mut_sdk), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Broken provenance chain at hop 2"):
                vmr.verify_multihop_receipt(p_mut_sdk, expected_producer_sha256=prod)

            # 2c. Reopen with mismatched expected_sdk_lock_sha256_by_edge fails closed.
            with self.assertRaisesRegex(ValueError, "Chain reopen SDK lock mismatch at hop 2"):
                vmr.verify_multihop_receipt(
                    receipt_path,
                    expected_producer_sha256=prod,
                    expected_sdk_lock_sha256_by_edge={**expected_locks, "forge-1.18.2-to-forge-1.19.2": "5" * 64},
                )

            # 3a. Mutating hop 1 intermediate inventory on disk invalidates reopen fail-closed.
            hop1_proj = inter / "hop-01-forge-1.16.5-to-forge-1.18.2/project"
            hop1_java = hop1_proj / "src/main/java/example/ModMain.java"
            orig_java = hop1_java.read_bytes()
            hop1_java.write_bytes(orig_java + b"// mutated\n")
            with self.assertRaisesRegex(ValueError, "Tampered intermediate inventory at hop 1"):
                vmr.verify_multihop_receipt(receipt_path, expected_producer_sha256=prod)

            # 3b. Even if an attacker patches hop 1 outputInventorySha256 + hop 2 inputInventorySha256 + hop 1 provenance,
            #     downstream hop 2 previousHopProvenanceSha256 STILL fails closed!
            mut_inv_sha = vmr.compute_directory_inventory_sha256(hop1_proj, exclude_project_copy_ignored=False)
            forged_inv = copy.deepcopy(receipt)
            fh0 = forged_inv["hops"][0]
            fh0["outputInventorySha256"] = mut_inv_sha
            fh0["hopProvenanceSha256"] = vmr.compute_hop_provenance_sha256(
                hop_index=1,
                edge_id=fh0["edgeId"],
                from_coord=fh0["from"],
                to_coord=fh0["to"],
                producer_sha256=prod,
                sdk_lock_sha256=fh0["sdkLockSha256"],
                rule_pack_revisions=fh0["rulePackRevisions"],
                input_inventory_sha256=fh0["inputInventorySha256"],
                output_inventory_sha256=mut_inv_sha,
                previous_hop_provenance_sha256=receipt["sourceInventorySha256"],
            )
            forged_inv["hops"][1]["inputInventorySha256"] = mut_inv_sha
            p_forged_inv = inter / "forged-inv-chain.json"
            p_forged_inv.write_text(json.dumps(forged_inv), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Broken provenance chain at hop 2"):
                vmr.verify_multihop_receipt(p_forged_inv, expected_producer_sha256=prod)

            # 3c. Stripping provenance from hop 2 fails closed.
            hop1_java.write_bytes(orig_java)
            strip_prov = copy.deepcopy(receipt)
            strip_prov["hops"][1]["previousHopProvenanceSha256"] = None
            strip_prov["hops"][1]["hopProvenanceSha256"] = None
            p_strip_prov = inter / "strip-prov.json"
            p_strip_prov.write_text(json.dumps(strip_prov), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Inconsistent provenance chain binding"):
                vmr.verify_multihop_receipt(p_strip_prov, expected_producer_sha256=prod)

            # Revert -> baseline passes again.
            self.assertTrue(
                vmr.verify_multihop_receipt(
                    receipt_path,
                    expected_producer_sha256=prod,
                    expected_sdk_lock_sha256_by_edge=expected_locks,
                )["verified"]
            )

    def test_security_hygiene_symlinks_path_traversal_empty_missing_dirs_forked_hops_and_out_of_order_provenance(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            edges = [
                "forge-1.16.5-to-forge-1.18.2",
                "forge-1.18.2-to-forge-1.19.2",
                "forge-1.19.2-to-forge-1.20.1",
            ]
            _, orig_receipt, _, inter, prod = _build_valid_chain(
                base,
                edges,
                allow_experimental=True,
            )
            receipt_dir = base / "receipts"
            receipt_dir.mkdir()
            receipt = copy.deepcopy(orig_receipt)

            def rebase(raw: str) -> str:
                return os.path.relpath((inter / raw).resolve(), receipt_dir).replace("\\", "/")

            receipt["sourceDir"] = rebase(receipt["sourceDir"])
            receipt["intermediateRoot"] = rebase(receipt["intermediateRoot"])
            receipt["finalOutputDir"] = rebase(receipt["finalOutputDir"])
            receipt["producerJarPath"] = rebase(receipt["producerJarPath"])
            for hop in receipt["hops"]:
                hop["inputDir"] = rebase(hop["inputDir"])
                hop["outputDir"] = rebase(hop["outputDir"])
                hop["reportPath"] = rebase(hop["reportPath"])
                hop["ruleReportPath"] = rebase(hop["ruleReportPath"])
                if hop["sdkLockPath"] is not None:
                    hop["sdkLockPath"] = rebase(hop["sdkLockPath"])
            baseline_path = receipt_dir / "baseline.json"
            baseline_path.write_text(json.dumps(receipt, indent=2), encoding="utf-8")
            self.assertTrue(vmr.verify_multihop_receipt(baseline_path, expected_producer_sha256=prod)["verified"])

            def write_mut(name: str, mutated: dict) -> Path:
                target = receipt_dir / name
                target.write_text(json.dumps(mutated, indent=2), encoding="utf-8")
                return target

            # === Class 1: Symlink / path-traversal escapes ===
            outside_dir = base / "outside-escape" / "project"
            outside_dir.mkdir(parents=True)
            (outside_dir / "pwn.txt").write_text("escape\n", encoding="utf-8")
            outside_report = base / "outside-report.md"
            outside_report.write_text("escaped report\n", encoding="utf-8")

            m = copy.deepcopy(receipt)
            m["hops"][0]["outputDir"] = "../outside-escape/project"
            with self.assertRaisesRegex(ValueError, "escapes intermediateRoot"):
                vmr.verify_multihop_receipt(write_mut("trav-out.json", m), expected_producer_sha256=prod)

            m = copy.deepcopy(receipt)
            m["hops"][0]["reportPath"] = "../outside-report.md"
            m["hops"][0]["reportSha256"] = vmr.sha256(outside_report)
            with self.assertRaisesRegex(ValueError, "escapes intermediateRoot"):
                vmr.verify_multihop_receipt(write_mut("trav-report.json", m), expected_producer_sha256=prod)

            m = copy.deepcopy(receipt)
            m["hops"][1]["inputDir"] = "../outside-escape/project"
            with self.assertRaisesRegex(ValueError, "escapes intermediateRoot"):
                vmr.verify_multihop_receipt(write_mut("trav-in.json", m), expected_producer_sha256=prod)

            m = copy.deepcopy(receipt)
            m["hops"][0]["outputDir"] = "../intermediate/hop-01\x00/project"
            with self.assertRaisesRegex(ValueError, "Control character"):
                vmr.verify_multihop_receipt(write_mut("ctrl-char.json", m), expected_producer_sha256=prod)

            m = copy.deepcopy(receipt)
            m["finalOutputDir"] = receipt["hops"][2]["outputDir"]
            with self.assertRaisesRegex(ValueError, "overlaps"):
                vmr.verify_multihop_receipt(write_mut("final-overlap.json", m), expected_producer_sha256=prod)

            sym_receipt = receipt_dir / "sym-receipt.json"
            can_symlink = True
            try:
                sym_receipt.symlink_to(baseline_path)
            except OSError:
                can_symlink = False

            if can_symlink:
                with self.assertRaisesRegex(ValueError, "regular file"):
                    vmr.verify_multihop_receipt(sym_receipt, expected_producer_sha256=prod)
                sym_receipt.unlink()

                # Internal symlink parent component inside intermediateRoot.
                sym_parent = inter / "hop-01-alias"
                sym_parent.symlink_to(inter / "hop-01-forge-1.16.5-to-forge-1.18.2", target_is_directory=True)
                m = copy.deepcopy(receipt)
                m["hops"][0]["outputDir"] = "../intermediate/hop-01-alias/project"
                with self.assertRaisesRegex(ValueError, "Symbolic link"):
                    vmr.verify_multihop_receipt(write_mut("sym-parent.json", m), expected_producer_sha256=prod)
                sym_parent.unlink()

                # Planted symlink file inside hop 1 inventory.
                planted = inter / "hop-01-forge-1.16.5-to-forge-1.18.2" / "project" / "evil-link.txt"
                planted.symlink_to(outside_report)
                with self.assertRaisesRegex(ValueError, "Symbolic link"):
                    vmr.verify_multihop_receipt(baseline_path, expected_producer_sha256=prod)
                planted.unlink()

                # Symlink report file inside intermediateRoot pointing outside.
                sym_rep = inter / "hop-01-forge-1.16.5-to-forge-1.18.2" / "sym-report.md"
                sym_rep.symlink_to(outside_report)
                m = copy.deepcopy(receipt)
                m["hops"][0]["reportPath"] = "../intermediate/hop-01-forge-1.16.5-to-forge-1.18.2/sym-report.md"
                m["hops"][0]["reportSha256"] = vmr.sha256(outside_report)
                with self.assertRaisesRegex(ValueError, "Symbolic link"):
                    vmr.verify_multihop_receipt(write_mut("sym-report.json", m), expected_producer_sha256=prod)
                sym_rep.unlink()

            # === Class 2: Empty / missing intermediate directories ===
            (base / "empty-inter").mkdir()
            (inter / "hop-01-empty" / "project").mkdir(parents=True)
            file_as_dir = inter / "hop-01-file"
            file_as_dir.write_text("not a dir\n", encoding="utf-8")

            m = copy.deepcopy(receipt)
            m["intermediateRoot"] = "../missing-inter"
            with self.assertRaisesRegex(ValueError, "intermediateRoot"):
                vmr.verify_multihop_receipt(write_mut("missing-inter.json", m), expected_producer_sha256=prod)

            m = copy.deepcopy(receipt)
            m["intermediateRoot"] = "../empty-inter"
            with self.assertRaisesRegex(ValueError, "empty"):
                vmr.verify_multihop_receipt(write_mut("empty-inter.json", m), expected_producer_sha256=prod)

            m = copy.deepcopy(receipt)
            m["hops"][0]["outputDir"] = "../intermediate/hop-01-missing/project"
            with self.assertRaisesRegex(ValueError, "hop\\[1\\]\\.outputDir"):
                vmr.verify_multihop_receipt(write_mut("missing-hop.json", m), expected_producer_sha256=prod)

            m = copy.deepcopy(receipt)
            m["hops"][0]["outputDir"] = "../intermediate/hop-01-file"
            with self.assertRaisesRegex(ValueError, "hop\\[1\\]\\.outputDir"):
                vmr.verify_multihop_receipt(write_mut("file-hop.json", m), expected_producer_sha256=prod)

            m = copy.deepcopy(receipt)
            m["hops"][0]["outputDir"] = "../intermediate/hop-01-empty/project"
            with self.assertRaisesRegex(ValueError, "empty"):
                vmr.verify_multihop_receipt(write_mut("empty-hop.json", m), expected_producer_sha256=prod)
            file_as_dir.unlink()

            # === Class 3: Duplicate / forked hop indices ===
            m = copy.deepcopy(receipt)
            m["hops"][1]["hopIndex"] = 1
            with self.assertRaisesRegex(ValueError, "Duplicate or forked hopIndex 1"):
                vmr.verify_multihop_receipt(write_mut("dup-idx.json", m), expected_producer_sha256=prod)

            m = copy.deepcopy(receipt)
            fork_hop = copy.deepcopy(receipt["hops"][1])
            fork_hop["outputDir"] = "../intermediate/hop-01-empty/project"
            m["hops"].insert(2, fork_hop)
            with self.assertRaisesRegex(ValueError, "Duplicate or forked hopIndex 2"):
                vmr.verify_multihop_receipt(write_mut("forked-extra.json", m), expected_producer_sha256=prod)

            m = copy.deepcopy(receipt)
            m["hops"][0]["hopIndex"] = 2
            m["hops"][1]["hopIndex"] = 1
            with self.assertRaisesRegex(ValueError, "Non-consecutive hopIndex"):
                vmr.verify_multihop_receipt(write_mut("swapped-idx.json", m), expected_producer_sha256=prod)

            m = copy.deepcopy(receipt)
            m["hops"][2]["hopIndex"] = 4
            with self.assertRaisesRegex(ValueError, "Non-consecutive hopIndex"):
                vmr.verify_multihop_receipt(write_mut("gap-idx.json", m), expected_producer_sha256=prod)

            m = copy.deepcopy(receipt)
            m["hops"][2]["inputDir"] = receipt["hops"][1]["inputDir"]
            with self.assertRaisesRegex(ValueError, "reuses already-consumed inputDir"):
                vmr.verify_multihop_receipt(write_mut("forked-input.json", m), expected_producer_sha256=prod)

            m = copy.deepcopy(receipt)
            m["hops"][1]["inputDir"] = receipt["sourceDir"]
            with self.assertRaisesRegex(ValueError, "reuses already-consumed inputDir"):
                vmr.verify_multihop_receipt(write_mut("forked-src.json", m), expected_producer_sha256=prod)

            # === Class 4: Out-of-order previousHopProvenanceSha256 ===
            def recompute_prov(hop: dict, prev_prov: str) -> dict:
                updated = copy.deepcopy(hop)
                updated["previousHopProvenanceSha256"] = prev_prov
                updated["hopProvenanceSha256"] = vmr.compute_hop_provenance_sha256(
                    hop_index=updated["hopIndex"],
                    edge_id=updated["edgeId"],
                    from_coord=updated["from"],
                    to_coord=updated["to"],
                    producer_sha256=prod,
                    sdk_lock_sha256=updated["sdkLockSha256"],
                    rule_pack_revisions=updated["rulePackRevisions"],
                    input_inventory_sha256=updated["inputInventorySha256"],
                    output_inventory_sha256=updated["outputInventorySha256"],
                    previous_hop_provenance_sha256=prev_prov,
                )
                return updated

            m = copy.deepcopy(receipt)
            m["hops"][0] = recompute_prov(m["hops"][0], receipt["hops"][1]["hopProvenanceSha256"])
            with self.assertRaisesRegex(ValueError, "Broken provenance chain at hop 1"):
                vmr.verify_multihop_receipt(write_mut("prov-fwd-1.json", m), expected_producer_sha256=prod)

            m = copy.deepcopy(receipt)
            m["hops"][1] = recompute_prov(m["hops"][1], receipt["sourceInventorySha256"])
            with self.assertRaisesRegex(ValueError, "Broken provenance chain at hop 2"):
                vmr.verify_multihop_receipt(write_mut("prov-rewind-2.json", m), expected_producer_sha256=prod)

            m = copy.deepcopy(receipt)
            m["hops"][1] = recompute_prov(m["hops"][1], receipt["hops"][2]["previousHopProvenanceSha256"])
            m["hops"][2] = recompute_prov(m["hops"][2], receipt["hops"][1]["previousHopProvenanceSha256"])
            with self.assertRaisesRegex(ValueError, "Broken provenance chain at hop 2"):
                vmr.verify_multihop_receipt(write_mut("prov-swap-23.json", m), expected_producer_sha256=prod)

            m = copy.deepcopy(receipt)
            m["hops"][2] = recompute_prov(m["hops"][2], receipt["hops"][0]["hopProvenanceSha256"])
            with self.assertRaisesRegex(ValueError, "Broken provenance chain at hop 3"):
                vmr.verify_multihop_receipt(write_mut("prov-skip-2.json", m), expected_producer_sha256=prod)

            m = copy.deepcopy(receipt)
            m["hops"][1]["previousHopProvenanceSha256"] = receipt["hops"][1]["hopProvenanceSha256"]
            with self.assertRaisesRegex(ValueError, "Broken provenance chain at hop 2"):
                vmr.verify_multihop_receipt(write_mut("prov-self-2.json", m), expected_producer_sha256=prod)

            # Baseline still verifies cleanly.
            self.assertTrue(vmr.verify_multihop_receipt(baseline_path, expected_producer_sha256=prod)["verified"])

    def test_strict_replay_check_and_bundle_export_verify_2hop_3hop_and_cross_loader(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            catalog = components.load(ROOT)

            # 1. 2-hop cross-loader registered chain: forge@1.20.1 -> neoforge@1.21.1 -> neoforge@26.1.2
            r2_path, r2_doc, src2, inter2, prod2 = _build_valid_chain(
                base / "two",
                ["forge-1.20.1-to-neoforge-1.21.1", "neoforge-1.21.1-to-neoforge-26.1.2"],
                allow_experimental=True,
            )
            strict2 = vmr.verify_multihop_receipt(r2_path, expected_producer_sha256=prod2, strict_replay_check=True)
            self.assertTrue(strict2["verified"] and strict2["strictReplayChecked"])
            self.assertTrue(strict2["distinctHopTreesVerified"] and strict2["distinctHopReportsVerified"])
            expected_merkle2 = vmr.compute_chain_merkle_root_sha256(
                r2_doc["sourceInventorySha256"],
                [h["hopProvenanceSha256"] for h in r2_doc["hops"]],
            )
            self.assertEqual(strict2["merkleRootSha256"], expected_merkle2)

            bundle2_path = base / "bundles" / "bundle-2hop.json"
            bundle2 = vmr.export_multihop_bundle(r2_path, bundle2_path, expected_producer_sha256=prod2)
            self.assertEqual(bundle2["schema"], vmr.BUNDLE_SCHEMA)
            self.assertEqual(bundle2["merkleRootSha256"], expected_merkle2)
            self.assertEqual([h["crossLoader"] for h in bundle2["hops"]], [True, False])
            self.assertEqual(bundle2["distinctHopTreeCount"], 2)
            self.assertEqual(bundle2["distinctReportCount"], 2)
            self.assertEqual(bundle2["distinctRuleReportCount"], 2)
            verified2 = vmr.verify_multihop_bundle(bundle2_path, expected_receipt_path=r2_path, expected_producer_sha256=prod2)
            self.assertTrue(verified2["verified"] and verified2["bundleVerified"])
            self.assertEqual(verified2["bundleDigestSha256"], bundle2["bundleDigestSha256"])

            # CLI --strict-replay-check and --bundle exit 0!
            self.assertEqual(vmr.main([str(r2_path), "--strict-replay-check", "--expected-producer-sha256", prod2]), 0)
            self.assertEqual(vmr.main(["--bundle", str(bundle2_path), "--expected-producer-sha256", prod2]), 0)

            # 2. 3-hop SDK-locked registered chain: forge@1.16.5 -> forge@1.18.2 -> forge@1.19.2 -> forge@1.20.1
            r3_path, _, _, _, prod3 = _build_valid_chain(
                base / "three",
                [
                    "forge-1.16.5-to-forge-1.18.2",
                    "forge-1.18.2-to-forge-1.19.2",
                    "forge-1.19.2-to-forge-1.20.1",
                ],
                allow_experimental=True,
            )
            bundle3_path = base / "bundles" / "bundle-3hop.json"
            self.assertEqual(
                vmr.main([str(r3_path), "--export-bundle", str(bundle3_path), "--expected-producer-sha256", prod3]),
                0,
            )
            verified3 = vmr.verify_multihop_bundle(bundle3_path, expected_producer_sha256=prod3)
            self.assertEqual(verified3["hops"], 3)
            self.assertTrue(verified3["bundleVerified"])

            # 3. 3-hop cross-loader chain with same-version cross-loader hop:
            #    forge@1.20.1 -> neoforge@1.21.1 -> fabric@1.21.1 -> fabric@26.1.2
            xl_routes = dict(catalog.routes)
            xl_packs = dict(catalog.packs)
            xl_routes["neoforge-1.21.1-to-fabric-1.21.1"] = {
                "id": "neoforge-1.21.1-to-fabric-1.21.1",
                "from": "neoforge@1.21.1",
                "to": "fabric@1.21.1",
                "status": "EXPERIMENTAL",
                "validationProfile": "fabric-1.21.1",
                "rulePacks": ["neoforge1211-fabric1211"],
            }
            xl_packs["neoforge1211-fabric1211"] = {"revision": 1, "requiresSdkPair": False}
            rxl_path, _, _, _, prod_xl = _build_valid_chain(
                base / "xl3",
                [
                    "forge-1.20.1-to-neoforge-1.21.1",
                    "neoforge-1.21.1-to-fabric-1.21.1",
                    "fabric-1.21.1-to-fabric-26.1.2",
                ],
                allow_experimental=True,
                routes_by_id=xl_routes,
                packs_by_id=xl_packs,
            )
            bundle_xl_path = base / "bundles" / "bundle-xl3.json"
            bundle_xl = vmr.export_multihop_bundle(
                rxl_path,
                bundle_xl_path,
                expected_producer_sha256=prod_xl,
                routes_by_id=xl_routes,
                packs_by_id=xl_packs,
            )
            self.assertEqual([h["crossLoader"] for h in bundle_xl["hops"]], [True, True, False])
            verified_xl = vmr.verify_multihop_bundle(
                bundle_xl_path,
                expected_receipt_path=rxl_path,
                expected_producer_sha256=prod_xl,
                routes_by_id=xl_routes,
                packs_by_id=xl_packs,
            )
            self.assertTrue(verified_xl["verified"] and verified_xl["bundleVerified"])

            # 4. Negative strict-replay & bundle security cases:
            # 4a. Shared raw report across hops
            shared = copy.deepcopy(r2_doc)
            shared["hops"][1]["reportPath"] = shared["hops"][0]["reportPath"]
            shared["hops"][1]["reportSha256"] = shared["hops"][0]["reportSha256"]
            p_shared = inter2 / "neg-shared-report.json"
            p_shared.write_text(json.dumps(shared), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "inside its own hop root"):
                vmr.verify_multihop_receipt(p_shared, expected_producer_sha256=prod2, strict_replay_check=True)
            p_shared.unlink()

            # 4b. Identical reportPath == ruleReportPath
            same = copy.deepcopy(r2_doc)
            same["hops"][0]["ruleReportPath"] = same["hops"][0]["reportPath"]
            same["hops"][0]["ruleReportSha256"] = same["hops"][0]["reportSha256"]
            p_same = inter2 / "neg-same-log.json"
            p_same.write_text(json.dumps(same), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "distinct reportPath and ruleReportPath"):
                vmr.verify_multihop_receipt(p_same, expected_producer_sha256=prod2, strict_replay_check=True)
            p_same.unlink()

            # 4c. Unsigned legacy receipt under strict_replay_check=True
            leg = copy.deepcopy(r2_doc)
            for h in leg["hops"]:
                h["producerSha256"] = None
                h["previousHopProvenanceSha256"] = None
                h["hopProvenanceSha256"] = None
            p_leg = inter2 / "neg-legacy.json"
            p_leg.write_text(json.dumps(leg), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "complete per-hop Merkle provenance"):
                vmr.verify_multihop_receipt(p_leg, expected_producer_sha256=prod2, strict_replay_check=True)
            p_leg.unlink()

            # 4d. Overlapping/nested hop root inside Hop 1's isolated hop root
            nested_root = inter2 / "hop-01-forge-1.20.1-to-neoforge-1.21.1" / "nested-hop2"
            nested_proj = nested_root / "project"
            _write_file(nested_proj / "gradle.properties", "minecraft_version=26.1.2\n")
            _write_file(nested_proj / "src/main/java/example/ModMain.java", "package example;\nclass ModMain { int stage = 2; }\n")
            nested_rep = _write_file(nested_root / "report.md", "nested\n")
            nested_rule = _write_file(nested_root / "rule-report.json", "{}\n")
            nested = copy.deepcopy(r2_doc)
            nested["hops"][1]["outputDir"] = "hop-01-forge-1.20.1-to-neoforge-1.21.1/nested-hop2/project"
            nested["hops"][1]["reportPath"] = "hop-01-forge-1.20.1-to-neoforge-1.21.1/nested-hop2/report.md"
            nested["hops"][1]["reportSha256"] = sha256(nested_rep)
            nested["hops"][1]["ruleReportPath"] = "hop-01-forge-1.20.1-to-neoforge-1.21.1/nested-hop2/rule-report.json"
            nested["hops"][1]["ruleReportSha256"] = sha256(nested_rule)
            p_nested = inter2 / "neg-nested.json"
            p_nested.write_text(json.dumps(nested), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "overlapping hop isolated roots"):
                vmr.verify_multihop_receipt(p_nested, expected_producer_sha256=prod2, strict_replay_check=True)
            p_nested.unlink()

            # 4e. Export inside sourceDir or overwriting existing bundle refused
            with self.assertRaisesRegex(ValueError, "outside sourceDir"):
                vmr.export_multihop_bundle(r2_path, src2 / "bad-bundle.json", expected_producer_sha256=prod2)
            with self.assertRaisesRegex(ValueError, "already exists"):
                vmr.export_multihop_bundle(r2_path, bundle2_path, expected_producer_sha256=prod2)

            # 4f. Tampered bundle digest AND forged digest against live receipt rejected
            tam_b = copy.deepcopy(bundle2)
            tam_b["merkleRootSha256"] = "f" * 64
            p_tam_b = base / "bundles" / "tampered.json"
            p_tam_b.write_text(json.dumps(tam_b), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Tampered multi-hop receipt bundle digest"):
                vmr.verify_multihop_bundle(p_tam_b, expected_producer_sha256=prod2)

            forged_b = copy.deepcopy(bundle2)
            forged_b["merkleRootSha256"] = "e" * 64
            forged_b["bundleDigestSha256"] = vmr.compute_bundle_digest_sha256(forged_b)
            p_forged_b = base / "bundles" / "forged.json"
            p_forged_b.write_text(json.dumps(forged_b), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "merkleRootSha256"):
                vmr.verify_multihop_bundle(p_forged_b, expected_producer_sha256=prod2)

            # 4g. Mismatched explicit receipt path rejected
            with self.assertRaisesRegex(ValueError, "does not match requested receipt"):
                vmr.verify_multihop_bundle(bundle2_path, expected_receipt_path=r3_path, expected_producer_sha256=prod2)

    def test_explain_plan_json_schema_validation_and_negative_cases(self):
        schema_text = vmr.PLAN_SCHEMA_PATH.read_text(encoding="utf-8")
        schema_doc = json.loads(schema_text)
        self.assertEqual(schema_doc["properties"]["schema"]["const"], vmr.PLAN_SCHEMA)
        for forbidden in ("manual", "follow-up", "placeholder"):
            self.assertNotIn(forbidden, schema_text.lower())

        valid_plan = {
            "schema": "modporter.multihop-plan.v1",
            "dryRun": True,
            "executable": True,
            "requestedFrom": "forge@1.20.1",
            "requestedTo": "fabric@1.21.1",
            "requestedEdges": None,
            "resolvedFrom": "forge@1.20.1",
            "resolvedTo": "fabric@1.21.1",
            "allowExperimental": True,
            "sourceDir": None,
            "sourceEvidence": [],
            "hops": [
                {
                    "hopIndex": 1,
                    "edgeId": "forge-1.20.1-to-neoforge-1.21.1",
                    "routeId": "forge-1.20.1-to-neoforge-1.21.1",
                    "from": "forge@1.20.1",
                    "to": "neoforge@1.21.1",
                    "routeStatus": "AVAILABLE",
                    "componentStatus": "STABLE",
                    "validationProfile": "neoforge-1.21.1-strict11",
                    "rulePackRevisions": {"forge1201-neoforge1211": 1},
                    "requiresSdkPair": False,
                    "sdkLockKey": None,
                    "sdkLockStatus": "NOT_REQUIRED",
                    "adjacencyProof": {
                        "kind": "ADJACENT_VERSION_STEP",
                        "fromStepIndex": 6,
                        "toStepIndex": 7,
                        "stepDelta": 1,
                        "sameVersionCrossLoader": False,
                        "valid": True,
                    },
                    "fromLoader": "forge",
                    "toLoader": "neoforge",
                    "crossLoader": True,
                    "fromMappingMode": "mojang-mapped",
                    "toMappingMode": "mojang-mapped",
                    "mappingChanged": False,
                    "fromJavaRelease": 17,
                    "toJavaRelease": 21,
                    "javaChanged": True,
                },
                {
                    "hopIndex": 2,
                    "edgeId": "neoforge-1.21.1-to-fabric-1.21.1",
                    "routeId": "neoforge-1.21.1-to-fabric-1.21.1",
                    "from": "neoforge@1.21.1",
                    "to": "fabric@1.21.1",
                    "routeStatus": "EXPERIMENTAL",
                    "componentStatus": "EXPERIMENTAL",
                    "validationProfile": "fabric-1.21.1",
                    "rulePackRevisions": {"neoforge1211-fabric1211": 1},
                    "requiresSdkPair": False,
                    "sdkLockKey": None,
                    "sdkLockStatus": "NOT_REQUIRED",
                    "adjacencyProof": {
                        "kind": "SAME_VERSION_CROSS_LOADER",
                        "fromStepIndex": 7,
                        "toStepIndex": 7,
                        "stepDelta": 0,
                        "sameVersionCrossLoader": True,
                        "valid": True,
                    },
                    "fromLoader": "neoforge",
                    "toLoader": "fabric",
                    "crossLoader": True,
                    "fromMappingMode": "mojang-mapped",
                    "toMappingMode": "intermediary",
                    "mappingChanged": True,
                    "fromJavaRelease": 21,
                    "toJavaRelease": 21,
                    "javaChanged": False,
                },
            ],
            "requiredSdkLockKeys": [],
            "loaderTransitions": [
                {"hopIndex": 1, "edgeId": "forge-1.20.1-to-neoforge-1.21.1", "from": "forge", "to": "neoforge", "changed": True},
                {"hopIndex": 2, "edgeId": "neoforge-1.21.1-to-fabric-1.21.1", "from": "neoforge", "to": "fabric", "changed": True},
            ],
            "mappingTransitions": [
                {"hopIndex": 1, "edgeId": "forge-1.20.1-to-neoforge-1.21.1", "from": "mojang-mapped", "to": "mojang-mapped", "changed": False},
                {"hopIndex": 2, "edgeId": "neoforge-1.21.1-to-fabric-1.21.1", "from": "mojang-mapped", "to": "intermediary", "changed": True},
            ],
            "javaTransitions": [
                {"hopIndex": 1, "edgeId": "forge-1.20.1-to-neoforge-1.21.1", "from": "17", "to": "21", "changed": True},
                {"hopIndex": 2, "edgeId": "neoforge-1.21.1-to-fabric-1.21.1", "from": "21", "to": "21", "changed": False},
            ],
            "refusals": [],
        }
        self.assertEqual(vmr.validate_explain_plan_json(json.dumps(valid_plan))["hops"][1]["adjacencyProof"]["kind"], "SAME_VERSION_CROSS_LOADER")

        with tempfile.TemporaryDirectory() as tmp:
            pfile = Path(tmp) / "plan.json"
            pfile.write_text(json.dumps(valid_plan), encoding="utf-8")
            self.assertEqual(vmr.main(["--validate-explain-plan", str(pfile)]), 0)

        # Negative schema cases:
        extra = copy.deepcopy(valid_plan)
        extra["unexpected"] = True
        with self.assertRaisesRegex(ValueError, "violate schema"):
            vmr.validate_explain_plan_json(extra)

        missing = copy.deepcopy(valid_plan)
        del missing["dryRun"]
        with self.assertRaisesRegex(ValueError, "violate schema"):
            vmr.validate_explain_plan_json(missing)

        bad_dry = copy.deepcopy(valid_plan)
        bad_dry["dryRun"] = False
        with self.assertRaisesRegex(ValueError, "dryRun must be boolean true"):
            vmr.validate_explain_plan_json(bad_dry)

        bad_exec = copy.deepcopy(valid_plan)
        bad_exec["refusals"] = [{"code": "NO_REGISTERED_PATH", "message": "missing", "edgeId": None}]
        with self.assertRaisesRegex(ValueError, "executable=True disagrees"):
            vmr.validate_explain_plan_json(bad_exec)

        bad_status = copy.deepcopy(valid_plan)
        bad_status["hops"][0]["componentStatus"] = "EXPERIMENTAL"
        with self.assertRaisesRegex(ValueError, "componentStatus disagrees"):
            vmr.validate_explain_plan_json(bad_status)

        bad_proof = copy.deepcopy(valid_plan)
        bad_proof["hops"][0]["adjacencyProof"]["kind"] = "NON_ADJACENT_REFUSED"
        with self.assertRaisesRegex(ValueError, "adjacencyProof.valid"):
            vmr.validate_explain_plan_json(bad_proof)

        bad_trans = copy.deepcopy(valid_plan)
        bad_trans["loaderTransitions"] = bad_trans["loaderTransitions"][:1]
        with self.assertRaisesRegex(ValueError, "must match hops length"):
            vmr.validate_explain_plan_json(bad_trans)

        bad_code = copy.deepcopy(valid_plan)
        bad_code["executable"] = False
        bad_code["refusals"] = [{"code": "BOGUS_CODE", "message": "bad", "edgeId": None}]
        with self.assertRaisesRegex(ValueError, "Invalid refusal code"):
            vmr.validate_explain_plan_json(bad_code)

    def test_receipt_and_bundle_json_schemas_enforce_additional_properties_false_and_negative_cases(self):
        for schema_path, def_name in (
            (vmr.RECEIPT_SCHEMA_PATH, "hopRecord"),
            (vmr.BUNDLE_SCHEMA_PATH, "bundleHopEntry"),
        ):
            text = schema_path.read_text(encoding="utf-8")
            doc = json.loads(text)
            self.assertEqual(doc["$schema"], "https://json-schema.org/draft/2020-12/schema")
            self.assertIs(doc["additionalProperties"], False)
            self.assertIs(doc["$defs"][def_name]["additionalProperties"], False)
            for forbidden in ("manual", "follow-up", "placeholder"):
                self.assertNotIn(forbidden, text.lower())

        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            r2_path, r2_doc, _, inter2, prod2 = _build_valid_chain(
                base / "two",
                ["forge-1.20.1-to-neoforge-1.21.1", "neoforge-1.21.1-to-neoforge-26.1.2"],
                allow_experimental=True,
            )
            bundle_path = base / "bundles" / "b2.json"
            bundle_doc = vmr.export_multihop_bundle(r2_path, bundle_path, expected_producer_sha256=prod2)

            # Positive receipt (COMPLETED + FAILED) and bundle schema validations + CLI exit 0.
            self.assertEqual(vmr.validate_receipt_json_schema(r2_doc)["status"], "COMPLETED")
            self.assertEqual(vmr.validate_bundle_json_schema(bundle_doc)["hopsCount"], 2)
            self.assertEqual(vmr.main(["--validate-receipt-schema", str(r2_path)]), 0)
            self.assertEqual(vmr.main(["--validate-bundle-schema", str(bundle_path)]), 0)

            failed_doc = copy.deepcopy(r2_doc)
            failed_doc["status"] = "FAILED"
            failed_doc["failedAtHopIndex"] = 2
            failed_doc["failureReason"] = "Hop 2 failed closed"
            failed_doc["finalOutputDir"] = None
            failed_doc["finalOutputInventorySha256"] = None
            failed_doc["hops"][1]["status"] = "FAILED"
            failed_doc["hops"][1]["errorCount"] = 1
            self.assertEqual(vmr.validate_receipt_json_schema(failed_doc)["status"], "FAILED")

            # Negative receipt schema tests (additionalProperties: false, missing keys, invalid enums/invariants).
            extra_rec = copy.deepcopy(r2_doc)
            extra_rec["extraRootProp"] = 123
            with self.assertRaisesRegex(ValueError, "violate schema"):
                vmr.validate_receipt_json_schema(extra_rec)
            p_extra_rec = inter2 / "extra-rec.json"
            p_extra_rec.write_bytes(json.dumps(extra_rec, indent=2).encode("utf-8"))
            self.assertEqual(vmr.main(["--validate-receipt-schema", str(p_extra_rec)]), 1)
            with self.assertRaisesRegex(ValueError, "unknown additional properties"):
                vmr.verify_multihop_receipt(p_extra_rec, expected_producer_sha256=prod2)
            p_extra_rec.unlink()

            extra_hop = copy.deepcopy(r2_doc)
            extra_hop["hops"][0]["extraHopProp"] = True
            with self.assertRaisesRegex(ValueError, "violate schema"):
                vmr.validate_receipt_json_schema(extra_hop)
            p_extra_hop = inter2 / "extra-hop.json"
            p_extra_hop.write_bytes(json.dumps(extra_hop, indent=2).encode("utf-8"))
            with self.assertRaisesRegex(ValueError, "unknown additional properties"):
                vmr.verify_multihop_receipt(p_extra_hop, expected_producer_sha256=prod2)
            p_extra_hop.unlink()

            missing_rec = copy.deepcopy(r2_doc)
            del missing_rec["producerSha256"]
            with self.assertRaisesRegex(ValueError, "violate schema"):
                vmr.validate_receipt_json_schema(missing_rec)

            bad_status = copy.deepcopy(r2_doc)
            bad_status["status"] = "UNKNOWN"
            with self.assertRaisesRegex(ValueError, "Invalid receipt status"):
                vmr.validate_receipt_json_schema(bad_status)

            bad_comp = copy.deepcopy(r2_doc)
            bad_comp["failedAtHopIndex"] = 1
            with self.assertRaisesRegex(ValueError, "must not carry failure metadata"):
                vmr.validate_receipt_json_schema(bad_comp)

            bad_fail = copy.deepcopy(failed_doc)
            bad_fail["failedAtHopIndex"] = None
            with self.assertRaisesRegex(ValueError, "FAILED receipt must record"):
                vmr.validate_receipt_json_schema(bad_fail)

            zero_sha = copy.deepcopy(r2_doc)
            zero_sha["sourceInventorySha256"] = "0" * 64
            with self.assertRaisesRegex(ValueError, "Invalid or zero SHA-256"):
                vmr.validate_receipt_json_schema(zero_sha)

            # Negative bundle schema tests (additionalProperties: false, missing keys, invalid counts/crossLoader).
            extra_b = copy.deepcopy(bundle_doc)
            extra_b["extraBundleProp"] = "bad"
            with self.assertRaisesRegex(ValueError, "violate schema"):
                vmr.validate_bundle_json_schema(extra_b)
            p_extra_b = base / "bundles" / "extra-b.json"
            p_extra_b.write_bytes(json.dumps(extra_b, indent=2).encode("utf-8"))
            self.assertEqual(vmr.main(["--validate-bundle-schema", str(p_extra_b)]), 1)
            with self.assertRaisesRegex(ValueError, "unknown additional properties"):
                vmr.verify_multihop_bundle(p_extra_b, expected_producer_sha256=prod2)

            extra_bh = copy.deepcopy(bundle_doc)
            extra_bh["hops"][0]["extraHopProp"] = 1
            with self.assertRaisesRegex(ValueError, "violate schema"):
                vmr.validate_bundle_json_schema(extra_bh)
            p_extra_bh = base / "bundles" / "extra-bh.json"
            p_extra_bh.write_bytes(json.dumps(extra_bh, indent=2).encode("utf-8"))
            with self.assertRaisesRegex(ValueError, "unknown additional properties"):
                vmr.verify_multihop_bundle(p_extra_bh, expected_producer_sha256=prod2)

            missing_b = copy.deepcopy(bundle_doc)
            del missing_b["merkleRootSha256"]
            with self.assertRaisesRegex(ValueError, "violate schema"):
                vmr.validate_bundle_json_schema(missing_b)

            bad_cnt = copy.deepcopy(bundle_doc)
            bad_cnt["hopsCount"] = 3
            with self.assertRaisesRegex(ValueError, "hopsCount disagrees"):
                vmr.validate_bundle_json_schema(bad_cnt)

            bad_xl = copy.deepcopy(bundle_doc)
            bad_xl["hops"][0]["crossLoader"] = False
            with self.assertRaisesRegex(ValueError, "crossLoader disagrees"):
                vmr.validate_bundle_json_schema(bad_xl)

    def test_cli_exit_code_contract_and_zero_partial_writes_on_failure(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            r2_path, _, _, inter2, prod2 = _build_valid_chain(
                base / "two",
                ["forge-1.20.1-to-neoforge-1.21.1", "neoforge-1.21.1-to-neoforge-26.1.2"],
                allow_experimental=True,
            )
            # Exit 0 on valid strict-replay + bundle export + bundle verify.
            ok_bundle = base / "bundles" / "ok.json"
            self.assertEqual(vmr.main([str(r2_path), "--strict-replay-check", "--expected-producer-sha256", prod2]), 0)
            self.assertEqual(vmr.main([str(r2_path), "--export-bundle", str(ok_bundle), "--expected-producer-sha256", prod2]), 0)
            self.assertTrue(ok_bundle.is_file())
            self.assertEqual(vmr.main(["--bundle", str(ok_bundle), "--expected-producer-sha256", prod2]), 0)

            # Exit 1 with ZERO partial bundle written on producer mismatch or tampered inventory.
            never_written = base / "bundles" / "must-not-exist.json"
            self.assertEqual(
                vmr.main([str(r2_path), "--export-bundle", str(never_written), "--expected-producer-sha256", "a" * 64]),
                1,
            )
            self.assertFalse(never_written.exists())

            hop1_java = inter2 / "hop-01-forge-1.20.1-to-neoforge-1.21.1/project/src/main/java/example/ModMain.java"
            orig_bytes = hop1_java.read_bytes()
            hop1_java.write_bytes(orig_bytes + b"// tamper\n")
            self.assertEqual(
                vmr.main([str(r2_path), "--export-bundle", str(never_written), "--expected-producer-sha256", prod2]),
                1,
            )
            self.assertFalse(never_written.exists())
            hop1_java.write_bytes(orig_bytes)
            self.assertEqual(vmr.main([str(r2_path), "--strict-replay-check", "--expected-producer-sha256", prod2]), 0)

    def test_cli_contract_reference_matches_kotlin_enums_schemas_and_wording_verbatim(self):
        cli_doc_path = ROOT / "docs" / "multihop-cli.md"
        kt_source_path = ROOT / "src" / "main" / "kotlin" / "com" / "modporter" / "routes" / "MultiHopComposer.kt"
        self.assertTrue(cli_doc_path.is_file(), f"Missing CLI contract reference: {cli_doc_path}")
        self.assertTrue(kt_source_path.is_file(), f"Missing Kotlin source: {kt_source_path}")

        doc_text = cli_doc_path.read_text(encoding="utf-8")
        kt_text = kt_source_path.read_text(encoding="utf-8")

        # Zero forbidden wording anywhere in docs/multihop-cli.md.
        lower_doc = doc_text.lower()
        for forbidden in ("manual", "follow-up", "placeholder"):
            self.assertNotIn(forbidden, lower_doc, f"Forbidden wording {forbidden!r} found in {cli_doc_path}")

        def parse_kt_enum(enum_name: str) -> list[str]:
            match = re.search(rf"enum\s+class\s+{enum_name}\s*\{{([^}}]+)\}}", kt_text, re.MULTILINE)
            self.assertIsNotNone(match, f"Could not locate enum class {enum_name} in {kt_source_path}")
            raw_body = match.group(1)
            codes = [item.strip() for item in raw_body.split(",") if item.strip()]
            self.assertTrue(all(re.fullmatch(r"[A-Z0-9_]+", c) for c in codes), f"Invalid parsed enum codes: {codes}")
            return codes

        def parse_doc_section_codes(section_header: str) -> list[str]:
            pattern = rf"{re.escape(section_header)}\s*\n(.*?)(?=\n## |\Z)"
            match = re.search(pattern, doc_text, re.DOTALL)
            self.assertIsNotNone(match, f"Missing section {section_header!r} in {cli_doc_path}")
            return re.findall(r"^\|\s*`([A-Z0-9_]+)`\s*\|", match.group(1), re.MULTILINE)

        kt_refusals = parse_kt_enum("MultiHopRefusalCode")
        doc_refusals = parse_doc_section_codes("## 4. Upfront Plan Refusal Codes (`MultiHopRefusalCode`)")
        self.assertEqual(len(kt_refusals), 14)
        self.assertEqual(
            doc_refusals,
            kt_refusals,
            f"MultiHopRefusalCode drift between Kotlin and {cli_doc_path}: doc={doc_refusals} vs kt={kt_refusals}",
        )

        kt_ver_codes = parse_kt_enum("MultiHopVerificationErrorCode")
        doc_ver_codes = parse_doc_section_codes(
            "## 5. Receipt & Bundle Verification Diagnostic Codes (`MultiHopVerificationErrorCode`)"
        )
        self.assertEqual(len(kt_ver_codes), 16)
        self.assertEqual(
            doc_ver_codes,
            kt_ver_codes,
            f"MultiHopVerificationErrorCode drift between Kotlin and {cli_doc_path}: doc={doc_ver_codes} vs kt={kt_ver_codes}",
        )

        # Commands, exit codes 0/1/2, and all 3 Draft-2020-12 JSON Schema files must be documented and exist.
        for required_token in ("modporter compose", "modporter verify-receipt", "| `0` |", "| `1` |", "| `2` |"):
            self.assertIn(required_token, doc_text, f"Missing {required_token!r} in {cli_doc_path}")

        for schema_rel in (
            "docs/schemas/multihop-plan.v1.schema.json",
            "docs/schemas/multihop-receipt.v1.schema.json",
            "docs/schemas/multihop-bundle.v1.schema.json",
        ):
            self.assertIn(schema_rel, doc_text, f"Missing schema path {schema_rel!r} in {cli_doc_path}")
            self.assertTrue((ROOT / schema_rel).is_file(), f"Referenced schema file missing on disk: {schema_rel}")

    def test_strict_jar_archive_entry_ambiguity_and_runtime_payload_parity(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            t2020 = (2020, 1, 1, 0, 0, 0)
            t2025 = (2025, 6, 15, 12, 30, 0)

            # 1. Unsigned JARs: timestamp-invariant, bit-for-bit identical to strict_artifacts.runtime_payload.
            unsigned_a = _write_jar(
                root / "unsigned-a.jar",
                [
                    ("META-INF/", b"", 0, t2020),
                    ("META-INF/", b"", 0, t2020),
                    ("META-INF/MANIFEST.MF", b"Manifest-Version: 1.0\n", 0, t2020),
                    ("p/Mod.class", b"bytecode-v1", 0, t2020),
                ],
            )
            unsigned_b = _write_jar(
                root / "unsigned-b.jar",
                [
                    ("p/Mod.class", b"bytecode-v1", 0, t2025),
                    ("META-INF/MANIFEST.MF", b"Manifest-Version: 1.0\n", 0, t2025),
                ],
            )
            unsigned_changed = _write_jar(
                root / "unsigned-changed.jar",
                [
                    ("META-INF/MANIFEST.MF", b"Manifest-Version: 1.0\n", 0, t2020),
                    ("p/Mod.class", b"bytecode-v2", 0, t2020),
                ],
            )
            self.assertNotEqual(sha256(unsigned_a), sha256(unsigned_b))
            self.assertFalse(vmr.validate_jar_archive_strict(unsigned_a)["signed"])
            payload_a = vmr.compute_jar_runtime_payload_sha256(unsigned_a)
            self.assertEqual(payload_a, vmr.compute_jar_runtime_payload_sha256(unsigned_b))
            self.assertEqual(payload_a, runtime_payload(unsigned_a))
            self.assertEqual(payload_a, runtime_payload(unsigned_b))
            self.assertNotEqual(payload_a, vmr.compute_jar_runtime_payload_sha256(unsigned_changed))

            # 2. Signed archives (.SF, .RSA, .DSA, .EC, META-INF/SIG-*) preserve exact byte identity.
            for marker in ("META-INF/CERT.SF", "META-INF/CERT.RSA", "META-INF/CERT.DSA", "META-INF/CERT.EC", "META-INF/SIG-CUSTOM"):
                safe = marker.replace("/", "_").replace(".", "_")
                signed_1 = _write_jar(
                    root / f"signed-{safe}-1.jar",
                    [
                        ("META-INF/MANIFEST.MF", b"Manifest-Version: 1.0\n", 0, t2020),
                        (marker, b"sig-bytes", 0, t2020),
                        ("p/Mod.class", b"bytecode-v1", 0, t2020),
                    ],
                )
                signed_2 = _write_jar(
                    root / f"signed-{safe}-2.jar",
                    [
                        ("META-INF/MANIFEST.MF", b"Manifest-Version: 1.0\n", 0, t2025),
                        (marker, b"sig-bytes", 0, t2025),
                        ("p/Mod.class", b"bytecode-v1", 0, t2025),
                    ],
                )
                self.assertTrue(vmr.validate_jar_archive_strict(signed_1)["signed"])
                self.assertEqual(vmr.compute_jar_runtime_payload_sha256(signed_1), sha256(signed_1))
                self.assertEqual(vmr.compute_jar_runtime_payload_sha256(signed_1), runtime_payload(signed_1))
                self.assertNotEqual(
                    vmr.compute_jar_runtime_payload_sha256(signed_1),
                    vmr.compute_jar_runtime_payload_sha256(signed_2),
                )

            # 3. Unsigned ambiguous/encrypted/empty archives MUST fail in both vmr and strict_artifacts.runtime_payload.
            unsigned_invalid = {
                "duplicate-entry": [("p/Mod.class", b"v1", 0, t2020), ("p/Mod.class", b"v2", 0, t2020)],
                "dotdot-root": [("../evil.class", b"x", 0, t2020)],
                "dotdot-inner": [("a/../b.class", b"x", 0, t2020)],
                "backslash-file": [("p\\Mod.class", b"x", 0, t2020)],
                "absolute-file": [("/abs/Mod.class", b"x", 0, t2020)],
                "noncanonical-dot-slash": [("./p/Mod.class", b"x", 0, t2020)],
                "noncanonical-inner-dot": [("p/./Mod.class", b"x", 0, t2020)],
                "noncanonical-double-slash": [("p//Mod.class", b"x", 0, t2020)],
                "encrypted-file": [("p/Secret.class", b"cipher", 1, t2020)],
                "empty-jar": [],
                "dir-only-jar": [("META-INF/", b"", 0, t2020)],
            }
            for label, entries in unsigned_invalid.items():
                bad = _write_jar(root / f"bad-{label}.jar", entries)
                with self.subTest(case=label):
                    with self.assertRaises(ValueError):
                        vmr.validate_jar_archive_strict(bad)
                    with self.assertRaises(ValueError):
                        vmr.compute_jar_runtime_payload_sha256(bad)
                    with self.assertRaises(ValueError):
                        runtime_payload(bad)

            # 4. Signed archives with ambiguous/encrypted entries + unsafe dirs + corrupt/symlink JARs MUST fail closed.
            extra_invalid = {
                "dotdot-dir": [("../", b"", 0, t2020), ("p/Mod.class", b"x", 0, t2020)],
                "backslash-dir": [("p\\dir/", b"", 0, t2020), ("p/Mod.class", b"x", 0, t2020)],
                "encrypted-dir": [("p/", b"", 1, t2020), ("p/Mod.class", b"x", 0, t2020)],
                "single-dot-file": [(".", b"x", 0, t2020)],
                "signed-with-duplicate": [
                    ("META-INF/CERT.SF", b"sig", 0, t2020),
                    ("p/Mod.class", b"v1", 0, t2020),
                    ("p/Mod.class", b"v2", 0, t2020),
                ],
                "signed-with-dotdot": [("META-INF/CERT.SF", b"sig", 0, t2020), ("../evil.class", b"x", 0, t2020)],
                "signed-with-encrypted": [("META-INF/CERT.SF", b"sig", 0, t2020), ("p/Secret.class", b"cipher", 1, t2020)],
            }
            for label, entries in extra_invalid.items():
                bad = _write_jar(root / f"extra-{label}.jar", entries)
                with self.subTest(case=label):
                    with self.assertRaises(ValueError):
                        vmr.validate_jar_archive_strict(bad)
                    with self.assertRaises(ValueError):
                        vmr.compute_jar_runtime_payload_sha256(bad)

            corrupt = _write_file(root / "corrupt.jar", "not-a-zip-archive\n")
            with self.assertRaises(ValueError):
                vmr.validate_jar_archive_strict(corrupt)

            sym_jar = root / "sym.jar"
            try:
                sym_jar.symlink_to(unsigned_a)
                can_symlink = True
            except OSError:
                can_symlink = False
            if can_symlink:
                with self.assertRaises(ValueError):
                    vmr.validate_jar_archive_strict(sym_jar)
                sym_jar.unlink()

            # 5. End-to-end: verify_multihop_receipt rejects a receipt whose on-disk producerJarPath has duplicate entries.
            r2_path, receipt2, _, inter2, _ = _build_valid_chain(
                root / "chain",
                ["forge-1.20.1-to-neoforge-1.21.1", "neoforge-1.21.1-to-neoforge-26.1.2"],
                allow_experimental=True,
            )
            dup_jar = root / "bad-duplicate-entry.jar"
            dup_sha = sha256(dup_jar)
            mut = copy.deepcopy(receipt2)
            mut["producerJarPath"] = os.path.relpath(dup_jar, inter2).replace("\\", "/")
            mut["producerSha256"] = dup_sha
            mut_path = inter2 / "dup-prod-receipt.json"
            mut_path.write_bytes(json.dumps(mut, indent=2).encode("utf-8"))
            with self.assertRaisesRegex(ValueError, "duplicate entry"):
                vmr.verify_multihop_receipt(mut_path, expected_producer_sha256=dup_sha)
            mut_path.unlink()


if __name__ == "__main__":
    unittest.main()
