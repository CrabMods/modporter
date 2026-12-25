import copy
import json
import os
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import components
from strict_artifacts import sha256
import verify_multihop_receipt as vmr


def _write_file(path: Path, text: str) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8", newline="\n")
    return path


def _build_valid_chain(root: Path, edges: list[str], *, allow_experimental: bool = True, include_final_out: bool = True):
    catalog = components.load(ROOT)
    src = root / "src-mod"
    _write_file(src / "gradle.properties", "minecraft_version=1.16.5\n")
    _write_file(src / "src/main/java/example/ModMain.java", "package example;\nclass ModMain { int stage = 0; }\n")
    # Include a .git file in source to verify ProjectCopy-aligned exclusion on source inventory.
    _write_file(src / ".git", "gitdir: /unused\n")

    producer_jar = _write_file(root / "modporter-test-all.jar", "fake-jar-payload-v1")
    producer_sha = sha256(producer_jar)

    inter = root / "intermediate"
    inter.mkdir(parents=True, exist_ok=True)
    receipt_path = inter / "multihop-receipt.json"
    receipt_base = receipt_path.parent

    source_sha = vmr.compute_directory_inventory_sha256(src, exclude_project_copy_ignored=True)
    prev_dir = src
    prev_sha = source_sha
    hops = []

    for idx, edge_id in enumerate(edges, start=1):
        edge = catalog.routes[edge_id]
        hop_dir = inter / f"hop-{idx:02d}-{edge_id}"
        proj = hop_dir / "project"
        _write_file(proj / "gradle.properties", f"minecraft_version={edge['to'].split('@')[1]}\n")
        _write_file(proj / "src/main/java/example/ModMain.java", f"package example;\nclass ModMain {{ int stage = {idx}; }}\n")
        report = _write_file(hop_dir / "report.md", f"# Hop {idx} ({edge_id})\n")
        rule_report = _write_file(hop_dir / "rule-report.json", json.dumps({"schemaVersion": 1, "route": edge_id}) + "\n")
        out_sha = vmr.compute_directory_inventory_sha256(proj, exclude_project_copy_ignored=False)

        requires_sdk = any(catalog.packs[p].get("requiresSdkPair", False) for p in edge["rulePacks"])
        sdk_lock_sha = None
        if requires_sdk:
            sdk_file = _write_file(root / f"sdk-{idx}.json", json.dumps({"route": edge_id}))
            sdk_lock_sha = sha256(sdk_file)

        hops.append({
            "hopIndex": idx,
            "edgeId": edge_id,
            "from": edge["from"],
            "to": edge["to"],
            "routeStatus": edge["status"],
            "validationProfile": edge["validationProfile"],
            "rulePackRevisions": {p: catalog.packs[p]["revision"] for p in edge["rulePacks"]},
            "sdkLockSha256": sdk_lock_sha,
            "inputDir": os.path.relpath(prev_dir, receipt_base).replace("\\", "/"),
            "outputDir": os.path.relpath(proj, receipt_base).replace("\\", "/"),
            "inputInventorySha256": prev_sha,
            "outputInventorySha256": out_sha,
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

    final_out = None
    final_sha = None
    if include_final_out:
        final_out_path = root / "final-out"
        last_edge = catalog.routes[edges[-1]]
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
        "from": catalog.routes[edges[0]]["from"],
        "to": catalog.routes[edges[-1]]["to"],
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
            orig_report = report.read_text(encoding="utf-8")
            report.write_text(orig_report + "tampered\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Tampered hop\\[1\\]\\.report"):
                vmr.verify_multihop_receipt(receipt_path)
            report.write_text(orig_report, encoding="utf-8")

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


if __name__ == "__main__":
    unittest.main()
