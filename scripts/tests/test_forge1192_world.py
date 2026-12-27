"""Unit tests for Forge 1.19.2 fail-closed world verifier."""

from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import sys
import tempfile
import time
import unittest
from unittest import mock
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import hidden_desktop
from strict_artifacts import runtime_payload
from forge1192_case_stage import verify_build_dir, verify_convert_dir
import run_forge1192_world as runner
from run_forge1192_world import (
    BOOTSTRAP_MODULES,
    _compute_server_wait_ticks,
    _make_client_abort_check,
    _stage_dev_icons,
    _build_bootstrap_cmd,
    _build_userdev_jar,
    _filter_jarjar_duplicates,
    _find_production_jar,
    _resolve_bootstrap_spec,
)
from verify_forge1192_rule_scope import reflection_regression_findings
from verify_forge1192_world import PNG_MAGIC, verify_run, verify_run_with_audit


def _make_valid_bundle(root: Path, *, control_only: bool = False) -> Path:
    root.mkdir(parents=True, exist_ok=True)
    prod_jar = root / "examplemod-1.0.0.jar"
    userdev_jar = root / "target-userdev.jar"
    with zipfile.ZipFile(prod_jar, "w") as zf:
        zf.writestr("META-INF/mods.toml", "modId=\"examplemod\"\n")
        zf.writestr("com/example/ExampleMod.class", b"fake-class-bytes")
    if not control_only:
        with zipfile.ZipFile(userdev_jar, "w") as zf:
            zf.writestr("META-INF/mods.toml", "modId=\"examplemod\"\n")
            zf.writestr("com/example/ExampleMod.class", b"fake-class-bytes")
    prod_sha = hashlib.sha256(prod_jar.read_bytes()).hexdigest()
    prod_payload_sha = runtime_payload(prod_jar)

    shot = root / "client-screenshot.png"
    shot.write_bytes(PNG_MAGIC + (b"\x01\x02\x03\x04" * 40))

    if control_only:
        blocks = []
        items = []
        entities = []
        loaded = []
        targets = []
        be_count = 0
        inputs = 0
    else:
        blocks = [
            {"id": "examplemod:block_a", "x": 100, "y": 121, "z": 100, "entityBlock": True},
            {"id": "examplemod:block_b", "x": 104, "y": 121, "z": 100, "entityBlock": False},
        ]
        items = ["examplemod:item_a", "examplemod:item_b"]
        entities = []
        loaded = ["examplemod"]
        targets = ["examplemod"]
        be_count = 1
        inputs = 12

    (root / "placed-state.json").write_text(json.dumps({
        "placedBlocks": blocks,
        "items": items,
        "entities": entities,
        "dimensions": [],
    }), encoding="utf-8")

    srv_init = root / "server-initial-receipt.json"
    srv_init.write_text(json.dumps({
        "phase": "server-initial",
        "passed": True,
        "clientJoined": True,
        "placedBlockCount": len(blocks),
        "verifiedBlockEntityCount": be_count,
        "registeredBlockEntityTypeCount": be_count,
        "verifiedItemCount": len(items),
        "verifiedEntityCount": len(entities),
        "verifiedDimensionCount": 0,
        "targetModIds": targets,
        "loadedTargetModIds": loaded,
        "dimensions": [],
        "failures": [],
    }), encoding="utf-8")

    srv_reopen = root / "server-reopen-receipt.json"
    srv_reopen.write_text(json.dumps({
        "phase": "server-reopen",
        "passed": True,
        "placedBlockCount": len(blocks),
        "verifiedBlockEntityCount": be_count,
        "verifiedDimensionCount": 0,
        "dimensions": [],
        "failures": [],
    }), encoding="utf-8")

    cli_rec = root / "client-receipt.json"
    cli_rec.write_text(json.dumps({
        "phase": "client",
        "passed": True,
        "checkedBlockCount": len(blocks),
        "checkedItemCount": len(items),
        "checkedEntityCount": len(entities),
        "visitedDimensions": [],
        "screenshotWidth": 854,
        "screenshotHeight": 480,
        "screenshotDistinctPixels": 24,
        "inputActionsExecuted": inputs,
        "failures": [],
    }), encoding="utf-8")

    iso_rec = root / "desktop-isolation.json"
    iso_rec.write_text(json.dumps({
        "active": True,
        "windowHintsApplied": True,
        "createWindowIntercepted": True,
    }), encoding="utf-8")

    default_logs = {
        "serverInitialLogSha256": (
            "server-initial.log",
            '[00:00:01] [Server thread/INFO] [minecraft/DedicatedServer]: Done (1.000s)! For help, type "help"\n'
            "[00:00:02] [Server thread/INFO] [minecraft/MinecraftServer]: ModPorterProbe joined the game\n",
        ),
        "serverInitialGameLogSha256": (
            "server-initial-latest.log",
            '[23Dec2026 00:00:01.000] [Server thread/INFO] [net.minecraft.server.dedicated.DedicatedServer/]: Done (1.000s)! For help, type "help"\n'
            "[23Dec2026 00:00:02.000] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: ModPorterProbe joined the game\n",
        ),
        "serverReopenLogSha256": (
            "server-reopen.log",
            '[00:01:01] [Server thread/INFO] [minecraft/DedicatedServer]: Done (0.500s)! For help, type "help"\n',
        ),
        "serverReopenGameLogSha256": (
            "server-reopen-latest.log",
            '[23Dec2026 00:01:01.000] [Server thread/INFO] [net.minecraft.server.dedicated.DedicatedServer/]: Done (0.500s)! For help, type "help"\n',
        ),
        "clientLogSha256": (
            "client.log",
            "[00:00:02] [Render thread/INFO] [minecraft/Minecraft]: Client ready\n",
        ),
        "clientLatestLogSha256": (
            "client-latest.log",
            "[23Dec2026 00:00:02.000] [Render thread/INFO] [net.minecraft.client.Minecraft/]: Client ready\n",
        ),
    }
    log_hashes = {}
    for sha_key, (name, text) in default_logs.items():
        lp = root / name
        lp.write_text(text, encoding="utf-8")
        log_hashes[sha_key] = hashlib.sha256(lp.read_bytes()).hexdigest()

    (root / "run-manifest.json").write_text(json.dumps({
        "controlOnly": control_only,
        "productionJar": None if control_only else str(prod_jar),
        "targetJarSha256": None if control_only else prod_sha,
        "targetJarRuntimePayloadSha256": None if control_only else prod_payload_sha,
        "extraModPayloads": [],
        "buildExit": 0,
        "serverInitialExit": 0,
        "clientExit": 0,
        "serverReopenExit": 0,
        "serverInitialReceipt": str(srv_init),
        "serverReopenReceipt": str(srv_reopen),
        "clientReceipt": str(cli_rec),
        "isolationReceipt": str(iso_rec),
        "screenshotPath": str(shot),
        "serverInitialLog": str(root / "server-initial.log"),
        "serverInitialGameLog": str(root / "server-initial-latest.log"),
        "clientLog": str(root / "client.log"),
        "clientLatestLog": str(root / "client-latest.log"),
        "serverReopenLog": str(root / "server-reopen.log"),
        "serverReopenGameLog": str(root / "server-reopen-latest.log"),
        **log_hashes,
    }), encoding="utf-8")
    return root


class Forge1192WorldVerifierTest(unittest.TestCase):
    def test_dev_icon_requires_a_real_packaged_resource_and_reference(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            with zipfile.ZipFile(root / "example.jar", "w") as archive:
                archive.writestr("icon.png", PNG_MAGIC + b"example")
                archive.writestr("unused.png", PNG_MAGIC)
                archive.writestr("sample/Test.class", b"../src/main/resources/icon.png")
            self.assertEqual(_stage_dev_icons(root / "example.jar", root), ["icon.png"])
            self.assertEqual((root / "src/main/resources/icon.png").read_bytes(), PNG_MAGIC + b"example")
            self.assertFalse((root / "src/main/resources/unused.png").exists())

    def test_valid_bundle_passes(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            ok, errors = verify_run(run_dir)
            self.assertTrue(ok, errors)

    def test_tampered_jar_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            (run_dir / "examplemod-1.0.0.jar").write_bytes(b"tampered")
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("SHA-256 mismatch" in e for e in errors), errors)

    def test_runtime_payload_mismatch_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            manifest = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
            manifest["targetJarRuntimePayloadSha256"] = "0" * 64
            (run_dir / "run-manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("runtimePayload SHA-256 mismatch" in e for e in errors), errors)

    def test_stage_verifiers_fail_closed_on_tamper(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            mod_jar = root / "mod.jar"
            with zipfile.ZipFile(mod_jar, "w") as zf:
                zf.writestr("META-INF/mods.toml", "modId=\"ex\"\n")
            named = root / "ex-1.0.jar"
            named.write_bytes(mod_jar.read_bytes())
            userdev = root / "target-userdev.jar"
            userdev.write_bytes(mod_jar.read_bytes())
            extras_dir = root / "runtime-extras"
            extras_dir.mkdir()
            (extras_dir / "extras.json").write_text(json.dumps({"deps": [], "atForgeJar": None}), encoding="utf-8")
            digest = hashlib.sha256(mod_jar.read_bytes()).hexdigest()
            payload_digest = runtime_payload(mod_jar)
            (root / "build-receipt.json").write_text(
                json.dumps({
                    "modJarName": "ex-1.0.jar",
                    "jarSha256": digest,
                    "runtimePayloadSha256": payload_digest,
                    "userdevSha256": digest,
                    "userdevRuntimePayloadSha256": payload_digest,
                }),
                encoding="utf-8",
            )
            self.assertEqual(verify_build_dir(root), 0)
            (root / "build-receipt.json").write_text(json.dumps({"modJarName": "ex-1.0.jar"}), encoding="utf-8")
            self.assertEqual(verify_build_dir(root), 1)
            self.assertEqual(verify_convert_dir(root / "missing", mod_jar, root), 1)

    def test_missing_desktop_isolation_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            (run_dir / "desktop-isolation.json").write_text(
                json.dumps({"active": True, "windowHintsApplied": False, "createWindowIntercepted": False}),
                encoding="utf-8",
            )
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("desktop isolation" in e for e in errors), errors)

    def test_reopen_block_loss_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            reopen = json.loads((run_dir / "server-reopen-receipt.json").read_text(encoding="utf-8"))
            reopen["placedBlockCount"] = 1
            (run_dir / "server-reopen-receipt.json").write_text(json.dumps(reopen), encoding="utf-8")
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("placedBlockCount" in e for e in errors), errors)

    def test_datapack_biome_modifier_error_for_target_mod_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            (run_dir / "server-initial.log").write_text(
                "[Worker-Main/ERROR] [minecraft/RegistryOps]: Parsing error loading biome modifier examplemod:add_ores\n",
                encoding="utf-8",
            )
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("datapack error" in e for e in errors), errors)

    def test_unverified_error_in_client_latest_and_mixin_minversion_fail(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            latest = run_dir / "client-latest.log"
            latest.write_text(
                "[00:00:01] [modloading-worker-0/ERROR] [appeng.client.guidebook.Guide/]: Specified invalid page id in system property guideDev.ae2guide.startupPage\n",
                encoding="utf-8",
            )
            m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
            m["clientLatestLogSha256"] = hashlib.sha256(latest.read_bytes()).hexdigest()
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("client-latest.log" in e and "ERROR" in e for e in errors), errors)

        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            srv = run_dir / "server-initial.log"
            srv.write_text(
                '[00:00:01] [main/ERROR] [mixin/]: Mixin config foo.mixin.json does not specify "minVersion" property\n',
                encoding="utf-8",
            )
            m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
            m["serverInitialLogSha256"] = hashlib.sha256(srv.read_bytes()).hexdigest()
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("minVersion" in e for e in errors), errors)

    def test_unverified_fatal_and_functional_warn_and_tampered_log_hash_fail(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            cli = run_dir / "client.log"
            cli.write_text(
                "[00:00:02] [Worker-Main-6/WARN] [minecraft/ModelBakery]: Unable to load model: 'examplemod:foo#inventory' referenced from: examplemod:foo#inventory: java.io.FileNotFoundException: examplemod:models/item/foo.json\n",
                encoding="utf-8",
            )
            m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
            m["clientLogSha256"] = hashlib.sha256(cli.read_bytes()).hexdigest()
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("unverified WARN" in e for e in errors), errors)

        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            (run_dir / "client.log").write_text("[00:00:01] [main/INFO] [test/]: modified\n", encoding="utf-8")
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("clientLogSha256 mismatch" in e for e in errors), errors)

        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            cli = run_dir / "client.log"
            cli.write_text("[00:00:01] [main/FATAL] [example/]: boom\n", encoding="utf-8")
            m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
            m["clientLogSha256"] = hashlib.sha256(cli.read_bytes()).hexdigest()
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("unverified FATAL" in e for e in errors), errors)

    def test_upstream_functional_warn_is_separated_when_verified_and_blocks_on_bad_evidence(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            base = Path(td)
            run_dir = _make_valid_bundle(base / "run")
            upstream = base / "upstream"
            upstream.mkdir()
            line_c = "[00:00:02] [Worker-Main-6/WARN] [minecraft/ModelBakery]: Unable to load model: 'examplemod:orb#inventory' referenced from: examplemod:orb#inventory: java.io.FileNotFoundException: examplemod:models/item/orb.json\n"
            line_l = "[23Dec2026 00:00:02.123] [Worker-Main-6/WARN] [net.minecraft.client.resources.model.ModelBakery/]: Unable to load model: 'examplemod:orb#inventory' referenced from: examplemod:orb#inventory: java.io.FileNotFoundException: examplemod:models/item/orb.json\n"
            (run_dir / "client.log").write_text(line_c, encoding="utf-8")
            (run_dir / "client-latest.log").write_text(line_l, encoding="utf-8")
            m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
            m["clientLogSha256"] = hashlib.sha256((run_dir / "client.log").read_bytes()).hexdigest()
            m["clientLatestLogSha256"] = hashlib.sha256((run_dir / "client-latest.log").read_bytes()).hexdigest()
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ev = {
                "upstream": [{
                    "kind": "upstream-missing-item-model",
                    "upstreamSourceDir": str(upstream),
                    "namespace": "examplemod",
                    "path": "orb",
                }],
            }
            # Under verified-upstream-and-vanilla.v2, exact paired upstream defect passes separately!
            ok, errors, audit = verify_run_with_audit(run_dir, diagnostic_evidence=ev)
            self.assertTrue(ok, errors)
            self.assertEqual(audit["policy"], "verified-upstream-and-vanilla.v2")
            self.assertEqual(len(audit["verifiedPreExistingDiagnostics"]), 2)
            self.assertEqual(audit["unverifiedFindings"], [])
            self.assertEqual(audit["blockingFindings"], [])
            self.assertEqual(audit["allowedEnvironmentNotices"], [])
            self.assertTrue(all(x["category"] == "upstream" and isinstance(x["evidence"], dict) for x in audit["verifiedPreExistingDiagnostics"]))

            # Count increase (2x) MUST fail closed!
            (run_dir / "client.log").write_text(line_c + line_c, encoding="utf-8")
            (run_dir / "client-latest.log").write_text(line_l + line_l, encoding="utf-8")
            m["clientLogSha256"] = hashlib.sha256((run_dir / "client.log").read_bytes()).hexdigest()
            m["clientLatestLogSha256"] = hashlib.sha256((run_dir / "client-latest.log").read_bytes()).hexdigest()
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ok_dup, _errs_dup, aud_dup = verify_run_with_audit(run_dir, diagnostic_evidence=ev)
            self.assertFalse(ok_dup)
            self.assertEqual(len(aud_dup["unverifiedFindings"]), 4)
            self.assertEqual(aud_dup["verifiedPreExistingDiagnostics"], [])

            # Restore 1x pair, then check upstream actually HAS the model -> invalid evidence & unverified!
            (run_dir / "client.log").write_text(line_c, encoding="utf-8")
            (run_dir / "client-latest.log").write_text(line_l, encoding="utf-8")
            m["clientLogSha256"] = hashlib.sha256((run_dir / "client.log").read_bytes()).hexdigest()
            m["clientLatestLogSha256"] = hashlib.sha256((run_dir / "client-latest.log").read_bytes()).hexdigest()
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            present_model = upstream / "assets" / "examplemod" / "models" / "item" / "orb.json"
            present_model.parent.mkdir(parents=True)
            present_model.write_text("{}", encoding="utf-8")
            ok, errors, audit = verify_run_with_audit(run_dir, diagnostic_evidence=ev)
            self.assertFalse(ok)
            self.assertTrue(any("Upstream actually HAS" in e for e in errors), errors)
            self.assertTrue(len(audit["unverifiedFindings"]) >= 1)

        # Paired upstream blockstate and Patchouli flag pass separately when JSON is preserved in JAR.
        with tempfile.TemporaryDirectory() as td:
            base = Path(td)
            run_dir = _make_valid_bundle(base / "run")
            upstream = base / "upstream"
            rel = "src/main/resources/data/examplemod/patchouli_books/book/en_us/entries/x.json"
            pfile = upstream / rel
            pfile.parent.mkdir(parents=True)
            patch_doc = {"flag": "other:flag", "name": "Entry"}
            pfile.write_text(json.dumps(patch_doc, indent=2), encoding="utf-8")
            psha = hashlib.sha256(pfile.read_bytes()).hexdigest()
            prod_jar = run_dir / "examplemod-1.0.0.jar"
            with zipfile.ZipFile(prod_jar, "w") as zf:
                zf.writestr("META-INF/mods.toml", 'modId="examplemod"\n')
                zf.writestr("com/example/ExampleMod.class", b"fake-class-bytes")
                zf.writestr("data/examplemod/patchouli_books/book/en_us/entries/x.json", json.dumps(patch_doc))
            (run_dir / "client.log").write_text(
                "[00:00:02] [Worker-Main-1/WARN] [minecraft/ModelBakery]: Exception loading blockstate definition: 'examplemod:blockstates/circuit.json' missing model for variant: 'examplemod:circuit#'\n"
                "[00:00:03] [Render thread/WARN] [patchouli/]: Queried for unknown config flag: other:flag\n",
                encoding="utf-8",
            )
            (run_dir / "client-latest.log").write_text(
                "[23Dec2026 00:00:02.000] [Worker-Main-1/WARN] [net.minecraft.client.resources.model.ModelBakery/]: Exception loading blockstate definition: 'examplemod:blockstates/circuit.json' missing model for variant: 'examplemod:circuit#'\n"
                "[23Dec2026 00:00:03.000] [Render thread/WARN] [patchouli/]: Queried for unknown config flag: other:flag\n",
                encoding="utf-8",
            )
            m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
            m["targetJarSha256"] = hashlib.sha256(prod_jar.read_bytes()).hexdigest()
            m["targetJarRuntimePayloadSha256"] = runtime_payload(prod_jar)
            m["clientLogSha256"] = hashlib.sha256((run_dir / "client.log").read_bytes()).hexdigest()
            m["clientLatestLogSha256"] = hashlib.sha256((run_dir / "client-latest.log").read_bytes()).hexdigest()
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ev = {
                "upstream": [
                    {"kind": "upstream-missing-blockstate", "upstreamSourceDir": str(upstream), "namespace": "examplemod", "path": "circuit"},
                    {"kind": "upstream-patchouli-flag", "upstreamSourceDir": str(upstream), "file": rel, "fileSha256": psha, "flag": "other:flag"},
                ],
            }
            ok, errors, audit = verify_run_with_audit(run_dir, diagnostic_evidence=ev)
            self.assertTrue(ok, errors)
            self.assertEqual(len(audit["verifiedPreExistingDiagnostics"]), 4)
            self.assertEqual(audit["unverifiedFindings"], [])
            self.assertEqual(audit["blockingFindings"], [])

            # Mutated Patchouli JSON inside built JAR -> MUST fail closed!
            with zipfile.ZipFile(prod_jar, "w") as zf:
                zf.writestr("META-INF/mods.toml", 'modId="examplemod"\n')
                zf.writestr("com/example/ExampleMod.class", b"fake-class-bytes")
                zf.writestr("data/examplemod/patchouli_books/book/en_us/entries/x.json", json.dumps({"flag": "other:flag", "name": "Changed"}))
            m["targetJarSha256"] = hashlib.sha256(prod_jar.read_bytes()).hexdigest()
            m["targetJarRuntimePayloadSha256"] = runtime_payload(prod_jar)
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ok_mut, errs_mut, _ = verify_run_with_audit(run_dir, diagnostic_evidence=ev)
            self.assertFalse(ok_mut)
            self.assertTrue(any("Patchouli JSON" in e and "differs from upstream" in e for e in errs_mut), errs_mut)

            # Same-name logger with different message (not in evidence) -> MUST fail closed!
            with zipfile.ZipFile(prod_jar, "w") as zf:
                zf.writestr("META-INF/mods.toml", 'modId="examplemod"\n')
                zf.writestr("com/example/ExampleMod.class", b"fake-class-bytes")
                zf.writestr("data/examplemod/patchouli_books/book/en_us/entries/x.json", json.dumps(patch_doc))
            m["targetJarSha256"] = hashlib.sha256(prod_jar.read_bytes()).hexdigest()
            m["targetJarRuntimePayloadSha256"] = runtime_payload(prod_jar)
            (run_dir / "client.log").write_text(
                (run_dir / "client.log").read_text(encoding="utf-8")
                + "[00:00:04] [Render thread/WARN] [patchouli/]: Queried for unknown config flag: other:new_flag\n",
                encoding="utf-8",
            )
            (run_dir / "client-latest.log").write_text(
                (run_dir / "client-latest.log").read_text(encoding="utf-8")
                + "[23Dec2026 00:00:04.000] [Render thread/WARN] [patchouli/]: Queried for unknown config flag: other:new_flag\n",
                encoding="utf-8",
            )
            m["clientLogSha256"] = hashlib.sha256((run_dir / "client.log").read_bytes()).hexdigest()
            m["clientLatestLogSha256"] = hashlib.sha256((run_dir / "client-latest.log").read_bytes()).hexdigest()
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ok_same, _errs_same, aud_same = verify_run_with_audit(run_dir, diagnostic_evidence=ev)
            self.assertFalse(ok_same)
            self.assertEqual(len(aud_same["unverifiedFindings"]), 2)
            self.assertTrue(all("other:new_flag" in u for u in aud_same["unverifiedFindings"]))

    def test_dependency_control_v2_passes_paired_warns_and_blocks_errors_or_aggravation(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            base = Path(td)
            run_dir = _make_valid_bundle(base / "run")
            ctrl_dir = _make_valid_bundle(base / "ctrl", control_only=True)
            dep_jar = base / "dep.jar"
            with zipfile.ZipFile(dep_jar, "w") as zf:
                zf.writestr("META-INF/mods.toml", 'modId="silentgear"\n')
                zf.writestr("pkg/Dep.class", b"dep-bytes")
            dep_sha = hashlib.sha256(dep_jar.read_bytes()).hexdigest()
            dep_payload = runtime_payload(dep_jar)
            warn_c = "[00:00:03] [Worker-Main-1/WARN] [minecraft/ModelBakery]: Unable to resolve texture reference: #missing in silentgear:block/material_grader\n"
            warn_l = "[23Dec2026 00:00:03.000] [Worker-Main-1/WARN] [net.minecraft.client.resources.model.ModelBakery/]: Unable to resolve texture reference: #missing in silentgear:block/material_grader\n"
            for d in (run_dir, ctrl_dir):
                mods = d / "runtime" / "client" / "mods"
                mods.mkdir(parents=True)
                (mods / "dep.jar").write_bytes(dep_jar.read_bytes())
                m = json.loads((d / "run-manifest.json").read_text(encoding="utf-8"))
                m["extraModPayloads"] = [{"name": "dep.jar", "sha256": dep_sha, "runtimePayloadSha256": dep_payload}]
                (d / "client.log").write_text(warn_c, encoding="utf-8")
                (d / "client-latest.log").write_text(warn_l, encoding="utf-8")
                m["clientLogSha256"] = hashlib.sha256((d / "client.log").read_bytes()).hexdigest()
                m["clientLatestLogSha256"] = hashlib.sha256((d / "client-latest.log").read_bytes()).hexdigest()
                (d / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ctrl_m_sha = hashlib.sha256((ctrl_dir / "run-manifest.json").read_bytes()).hexdigest()
            ev = {"dependencyControl": {"controlRunDir": str(ctrl_dir), "controlManifestSha256": ctrl_m_sha}}

            # Positive: exact paired dependency WARN passes separately under v2!
            ok, errors, audit = verify_run_with_audit(run_dir, diagnostic_evidence=ev)
            self.assertTrue(ok, errors)
            self.assertEqual(audit["unverifiedFindings"], [])
            self.assertEqual(audit["blockingFindings"], [])
            self.assertEqual(len(audit["verifiedPreExistingDiagnostics"]), 2)
            self.assertTrue(all(x["category"] == "dependency" for x in audit["verifiedPreExistingDiagnostics"]))

            # Negative 1: count increase in target (2x vs 1x in control) MUST fail closed!
            (run_dir / "client.log").write_text(warn_c + warn_c, encoding="utf-8")
            (run_dir / "client-latest.log").write_text(warn_l + warn_l, encoding="utf-8")
            rm = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
            rm["clientLogSha256"] = hashlib.sha256((run_dir / "client.log").read_bytes()).hexdigest()
            rm["clientLatestLogSha256"] = hashlib.sha256((run_dir / "client-latest.log").read_bytes()).hexdigest()
            (run_dir / "run-manifest.json").write_text(json.dumps(rm), encoding="utf-8")
            ok_cnt, _errs_cnt, aud_cnt = verify_run_with_audit(run_dir, diagnostic_evidence=ev)
            self.assertFalse(ok_cnt)
            self.assertEqual(len(aud_cnt["unverifiedFindings"]), 4)

            # Negative 2: game-log-only dependency WARN MUST fail closed!
            (run_dir / "client.log").write_text("[00:00:02] [Render thread/INFO] [minecraft/Minecraft]: Client ready\n", encoding="utf-8")
            (run_dir / "client-latest.log").write_text(warn_l, encoding="utf-8")
            rm["clientLogSha256"] = hashlib.sha256((run_dir / "client.log").read_bytes()).hexdigest()
            rm["clientLatestLogSha256"] = hashlib.sha256((run_dir / "client-latest.log").read_bytes()).hexdigest()
            (run_dir / "run-manifest.json").write_text(json.dumps(rm), encoding="utf-8")
            ok_go, _errs_go, aud_go = verify_run_with_audit(run_dir, diagnostic_evidence=ev)
            self.assertFalse(ok_go)
            self.assertEqual(len(aud_go["unverifiedFindings"]), 1)

            # Negative 3: ERROR in both target and control MUST fail closed!
            err_c = "[00:00:02] [modloading-worker-0/ERROR] [ap.cl.gu.Guide/]: Specified invalid page id\n"
            err_l = "[23Dec2026 00:00:02.000] [modloading-worker-0/ERROR] [appeng.client.guidebook.Guide/]: Specified invalid page id\n"
            for d in (run_dir, ctrl_dir):
                (d / "client.log").write_text(err_c + warn_c, encoding="utf-8")
                (d / "client-latest.log").write_text(err_l + warn_l, encoding="utf-8")
                m = json.loads((d / "run-manifest.json").read_text(encoding="utf-8"))
                m["clientLogSha256"] = hashlib.sha256((d / "client.log").read_bytes()).hexdigest()
                m["clientLatestLogSha256"] = hashlib.sha256((d / "client-latest.log").read_bytes()).hexdigest()
                (d / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ev_err = {"dependencyControl": {"controlRunDir": str(ctrl_dir), "controlManifestSha256": hashlib.sha256((ctrl_dir / "run-manifest.json").read_bytes()).hexdigest()}}
            ok_err, errs_err, aud_err = verify_run_with_audit(run_dir, diagnostic_evidence=ev_err)
            self.assertFalse(ok_err)
            self.assertTrue(any("Invalid dependency control evidence" in e for e in errs_err), errs_err)
            self.assertGreaterEqual(len(aud_err["unverifiedFindings"]), 2)

            # Negative 4: mismatched extraModPayloads MUST fail as invalid evidence!
            rm = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
            rm["extraModPayloads"] = []
            (run_dir / "run-manifest.json").write_text(json.dumps(rm), encoding="utf-8")
            ok_mm, errs_mm, _ = verify_run_with_audit(run_dir, diagnostic_evidence=ev_err)
            self.assertFalse(ok_mm)
            self.assertTrue(any("extraModPayloads mismatch" in e for e in errs_mm), errs_mm)

        # Negative 5: dependency warning mentioning target namespace MUST fail closed even if matched in control!
        with tempfile.TemporaryDirectory() as td:
            base = Path(td)
            run_dir = _make_valid_bundle(base / "run")
            ctrl_dir = _make_valid_bundle(base / "ctrl", control_only=True)
            t_c = "[00:00:03] [Worker-Main-1/WARN] [minecraft/ModelBakery]: Missing texture examplemod:foo\n"
            t_l = "[23Dec2026 00:00:03.000] [Worker-Main-1/WARN] [net.minecraft.client.resources.model.ModelBakery/]: Missing texture examplemod:foo\n"
            for d in (run_dir, ctrl_dir):
                (d / "client.log").write_text(t_c, encoding="utf-8")
                (d / "client-latest.log").write_text(t_l, encoding="utf-8")
                m = json.loads((d / "run-manifest.json").read_text(encoding="utf-8"))
                m["clientLogSha256"] = hashlib.sha256((d / "client.log").read_bytes()).hexdigest()
                m["clientLatestLogSha256"] = hashlib.sha256((d / "client-latest.log").read_bytes()).hexdigest()
                (d / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ev_ns = {"dependencyControl": {"controlRunDir": str(ctrl_dir), "controlManifestSha256": hashlib.sha256((ctrl_dir / "run-manifest.json").read_bytes()).hexdigest()}}
            ok_ns, _errs_ns, aud_ns = verify_run_with_audit(run_dir, diagnostic_evidence=ev_ns)
            self.assertFalse(ok_ns)
            self.assertEqual(len(aud_ns["unverifiedFindings"]), 2)
            self.assertEqual(aud_ns["verifiedPreExistingDiagnostics"], [])

    def test_game_log_only_missing_model_and_server_game_log_gz_and_gametest_fail(self) -> None:
        import gzip
        # 1. Clean client.log, missing model ONLY in client-latest.log
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            latest = run_dir / "client-latest.log"
            latest.write_text(
                "[23Dec2026 00:00:02.123] [Worker-Main-6/WARN] [net.minecraft.client.resources.model.ModelBakery/]: "
                "Unable to load model: 'examplemod:ghost#inventory' referenced from: examplemod:ghost#inventory: "
                "java.io.FileNotFoundException: examplemod:models/item/ghost.json\n",
                encoding="utf-8",
            )
            m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
            m["clientLatestLogSha256"] = hashlib.sha256(latest.read_bytes()).hexdigest()
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ok, errors, audit = verify_run_with_audit(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("clientLatestLog" in e and "ghost" in e for e in errors), errors)

        # 2. Clean console logs, functional WARN ONLY in archived runtime/server/logs/*.log.gz
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            (run_dir / "server-initial-latest.log").unlink()
            (run_dir / "server-reopen-latest.log").unlink()
            srv_logs = run_dir / "runtime" / "server" / "logs"
            srv_logs.mkdir(parents=True)
            gz_path = srv_logs / "2026-12-23-1.log.gz"
            with gzip.open(gz_path, "wt", encoding="utf-8") as fh:
                fh.write("[23Dec2026 00:00:02.000] [Server thread/WARN] [net.minecraft.server.MinecraftServer/]: Hidden gz functional warning\n")
            (srv_logs / "latest.log").write_text("[23Dec2026 00:00:03.000] [main/INFO] [net.minecraft.server.Main/]: Reopen ok\n", encoding="utf-8")
            m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
            del m["serverInitialGameLog"]
            del m["serverReopenGameLog"]
            del m["serverInitialGameLogSha256"]
            del m["serverReopenGameLogSha256"]
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ok, errors, audit = verify_run_with_audit(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("Hidden gz functional warning" in e for e in errors), errors)
            self.assertEqual(audit["logSha256s"]["serverInitialGameLog"], hashlib.sha256(gz_path.read_bytes()).hexdigest())

        # 3. Clean main 6 logs, functional WARN ONLY in gametest.log
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            gt = run_dir / "gametest.log"
            gt.write_text("[00:00:04] [Server thread/WARN] [examplemod/]: GameTest warning\n", encoding="utf-8")
            ok, errors, _ = verify_run_with_audit(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("gameTestLog" in e and "GameTest warning" in e for e in errors), errors)

    def test_exact_vanilla_server_overload_passes_and_mutated_variants_fail(self) -> None:
        # Positive example: exact vanilla overload in both console & game server logs
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            console_line = "[00:00:05] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2587ms or 51 ticks behind\n"
            game_line = "[23Dec2026 00:00:05.123] [Server thread/WARN] [net.minecraft.server.MinecraftServer/]: Can't keep up! Is the server overloaded? Running 2587ms or 51 ticks behind\n"
            (run_dir / "server-initial.log").write_text(
                (run_dir / "server-initial.log").read_text(encoding="utf-8") + console_line, encoding="utf-8"
            )
            (run_dir / "server-initial-latest.log").write_text(
                (run_dir / "server-initial-latest.log").read_text(encoding="utf-8") + game_line, encoding="utf-8"
            )
            (run_dir / "server-reopen.log").write_text(
                (run_dir / "server-reopen.log").read_text(encoding="utf-8") + console_line, encoding="utf-8"
            )
            (run_dir / "server-reopen-latest.log").write_text(
                (run_dir / "server-reopen-latest.log").read_text(encoding="utf-8") + game_line, encoding="utf-8"
            )
            m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
            for key, fn in (
                ("serverInitialLogSha256", "server-initial.log"),
                ("serverInitialGameLogSha256", "server-initial-latest.log"),
                ("serverReopenLogSha256", "server-reopen.log"),
                ("serverReopenGameLogSha256", "server-reopen-latest.log"),
            ):
                m[key] = hashlib.sha256((run_dir / fn).read_bytes()).hexdigest()
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ok, errors, audit = verify_run_with_audit(run_dir)
            self.assertTrue(ok, errors)
            self.assertEqual(len(audit["allowedEnvironmentNotices"]), 4)
            self.assertTrue(all(x["conditionId"] == "vanilla-host:server-overload-notice" for x in audit["allowedEnvironmentNotices"]))
            self.assertEqual(audit["verifiedPreExistingDiagnostics"], [])
            self.assertEqual(audit["blockingFindings"], [])

        # Negative counterexamples: every mutated overload variant MUST fail!
        mutations = [
            ("server-initial.log", "[00:00:05] [Worker-Main-1/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2587ms or 51 ticks behind\n"),
            ("server-initial.log", "[00:00:05] [Server thread/ERROR] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2587ms or 51 ticks behind\n"),
            ("server-initial.log", "[00:00:05] [Server thread/WARN] [example/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2587ms or 51 ticks behind\n"),
            ("server-initial.log", "[00:00:05] [Server thread/WARN] [net.minecraft.server.MinecraftServer/]: Can't keep up! Is the server overloaded? Running 2587ms or 51 ticks behind\n"),
            ("server-initial-latest.log", "[23Dec2026 00:00:05.123] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2587ms or 51 ticks behind\n"),
            ("server-initial.log", "[00:00:05] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2587ms or 51 ticks behind!\n"),
            ("server-initial.log", "[00:00:05] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Running 2587ms or 51 ticks behind\n"),
            ("client.log", "[00:00:05] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2587ms or 51 ticks behind\n"),
            ("server-initial-latest.log", "[2026-12-23T00:00:05.123Z] [Server thread/WARN] [net.minecraft.server.MinecraftServer/]: Can't keep up! Is the server overloaded? Running 2587ms or 51 ticks behind\n"),
            ("server-initial-latest.log", "[23Dec2026 00:00:05.123] [Server thread/WARN]: Can't keep up! Is the server overloaded? Running 2587ms or 51 ticks behind\n"),
            ("server-initial-latest.log", "[00:00:05] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2587ms or 51 ticks behind\n"),
            ("server-initial.log", "[23Dec2026 00:00:05.123] [Server thread/WARN] [net.minecraft.server.MinecraftServer/]: Can't keep up! Is the server overloaded? Running 2587ms or 51 ticks behind\n"),
        ]
        sha_key_map = {
            "server-initial.log": "serverInitialLogSha256",
            "server-initial-latest.log": "serverInitialGameLogSha256",
            "client.log": "clientLogSha256",
        }
        for fname, bad_line in mutations:
            with self.subTest(fname=fname, bad_line=bad_line.strip()):
                with tempfile.TemporaryDirectory() as td:
                    run_dir = _make_valid_bundle(Path(td))
                    (run_dir / fname).write_text(
                        (run_dir / fname).read_text(encoding="utf-8") + bad_line, encoding="utf-8"
                    )
                    m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
                    m[sha_key_map[fname]] = hashlib.sha256((run_dir / fname).read_bytes()).hexdigest()
                    (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
                    ok, errors, audit = verify_run_with_audit(run_dir)
                    self.assertFalse(ok, f"Expected failure for mutated overload: {fname} {bad_line}")
                    self.assertEqual(audit["allowedEnvironmentNotices"], [])
                    self.assertEqual(len(audit["unverifiedFindings"]), 1)

    def test_probe_movement_dist_fatal_and_reopen_or_nonnull_config_fail(self) -> None:
        cases = [
            ("server-initial.log", "serverInitialLogSha256", "[00:00:02] [Server thread/WARN] [minecraft/ServerGamePacketListenerImpl]: ModPorterProbe moved too quickly! -1.5,58.0,0.5\n"),
            ("server-initial.log", "serverInitialLogSha256", "[00:00:02] [modloading-worker-0/FATAL] [ne.mi.fm.lo.RuntimeDistCleaner/DISTXFORM]: Attempted to load class net/minecraft/client/Minecraft for invalid dist DEDICATED_SERVER\n"),
            ("server-reopen.log", "serverReopenLogSha256", "[00:00:02] [Server thread/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Incorrect key gear.dummyToolTier was corrected from WOOD to its default, WOOD.\n"),
            ("server-reopen.log", "serverReopenLogSha256", "[00:00:02] [Server thread/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Incorrect key server.foo was corrected from null to its default, true.\n"),
            ("server-initial.log", "serverInitialLogSha256", "[00:00:02] [main/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Configuration file C:/x/mod.toml is not correct. Correcting\n[00:00:02] [main/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Incorrect key a.b was corrected from WOOD to its default, WOOD.\n"),
        ]
        for fname, sha_key, text in cases:
            with self.subTest(fname=fname, text=text.splitlines()[0]):
                with tempfile.TemporaryDirectory() as td:
                    run_dir = _make_valid_bundle(Path(td))
                    (run_dir / fname).write_text(text, encoding="utf-8")
                    m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
                    m[sha_key] = hashlib.sha256((run_dir / fname).read_bytes()).hexdigest()
                    (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
                    ok, _errors, audit = verify_run_with_audit(run_dir)
                    self.assertFalse(ok)
                    self.assertEqual(audit["allowedEnvironmentNotices"], [])
                    self.assertTrue(len(audit["blockingFindings"]) >= 1)

    def test_vanilla_sound_and_shader_warns_v2_paired_pass_and_negative_checks(self) -> None:
        import forge1192_diagnostic_audit as diag_audit

        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            gh = root / "gradle-home-1192"
            sounds_bytes = json.dumps({"entity.cod.ambient": {"sounds": []}}).encode("utf-8")
            obj_hash = hashlib.sha1(sounds_bytes).hexdigest()
            sounds_sha = hashlib.sha256(sounds_bytes).hexdigest()
            obj_path = gh / "caches" / "forge_gradle" / "assets" / "objects" / obj_hash[:2] / obj_hash
            obj_path.parent.mkdir(parents=True)
            obj_path.write_bytes(sounds_bytes)

            idx_bytes = json.dumps({"objects": {"minecraft/sounds.json": {"hash": obj_hash}}}).encode("utf-8")
            idx_sha = hashlib.sha256(idx_bytes).hexdigest()
            idx_path = gh / "caches" / "forge_gradle" / "assets" / "indexes" / "1.19.json"
            idx_path.parent.mkdir(parents=True)
            idx_path.write_bytes(idx_bytes)

            shader_contents = {
                "assets/minecraft/shaders/core/rendertype_entity_translucent_emissive.json": b'{"vertex":"test"}',
                "assets/minecraft/shaders/core/rendertype_entity_translucent_emissive.vsh": b"void main() {}",
                "assets/minecraft/shaders/core/rendertype_entity_translucent_emissive.fsh": b"void main() {}",
            }
            shader_hashes = {k: hashlib.sha256(v).hexdigest() for k, v in shader_contents.items()}
            client_jar = gh / "caches" / "forge_gradle" / "minecraft_repo" / "versions" / "1.19.2" / "client.jar"
            client_jar.parent.mkdir(parents=True)
            with zipfile.ZipFile(client_jar, "w") as zf:
                for entry, data in shader_contents.items():
                    zf.writestr(entry, data)
            jar_sha = hashlib.sha256(client_jar.read_bytes()).hexdigest()

            v_console = (
                "[00:00:02] [Render thread/WARN] [minecraft/SoundEngine]: Missing sound for event: minecraft:item.goat_horn.play\n"
                "[00:00:03] [Render thread/WARN] [minecraft/SoundEngine]: Unable to play empty soundEvent: minecraft:entity.cod.ambient\n"
                "[00:00:04] [Render thread/WARN] [minecraft/ShaderInstance]: Shader rendertype_entity_translucent_emissive could not find sampler named Sampler2 in the specified shader program.\n"
            )
            v_game = (
                "[23Dec2026 00:00:02.000] [Render thread/WARN] [net.minecraft.client.sounds.SoundEngine/]: Missing sound for event: minecraft:item.goat_horn.play\n"
                "[23Dec2026 00:00:03.000] [Render thread/WARN] [net.minecraft.client.sounds.SoundEngine/SOUNDS]: Unable to play empty soundEvent: minecraft:entity.cod.ambient\n"
                "[23Dec2026 00:00:04.000] [Render thread/WARN] [net.minecraft.client.renderer.ShaderInstance/]: Shader rendertype_entity_translucent_emissive could not find sampler named Sampler2 in the specified shader program.\n"
            )
            run_dir = _make_valid_bundle(root / "run")
            (run_dir / "client.log").write_text(v_console, encoding="utf-8")
            (run_dir / "client-latest.log").write_text(v_game, encoding="utf-8")
            m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
            m["clientLogSha256"] = hashlib.sha256((run_dir / "client.log").read_bytes()).hexdigest()
            m["clientLatestLogSha256"] = hashlib.sha256((run_dir / "client-latest.log").read_bytes()).hexdigest()
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")

            with mock.patch.multiple(
                diag_audit,
                PINNED_ASSET_INDEX_SHA256=idx_sha,
                PINNED_SOUNDS_OBJECT=obj_hash,
                PINNED_SOUNDS_SHA256=sounds_sha,
                PINNED_EMISSIVE_SHADER_JARS={"client.jar": jar_sha, "client-extra.jar": "0" * 64},
                PINNED_EMISSIVE_SHADER_FILES=shader_hashes,
            ):
                # Positive: paired console+game vanilla warnings pass separately under v2!
                audit = diag_audit.audit_run_logs(
                    run_dir,
                    m,
                    target_namespaces=["examplemod"],
                    assets_root=gh / "caches" / "forge_gradle" / "assets",
                    gradle_home=gh,
                )
                self.assertTrue(audit["passed"], audit)
                self.assertEqual(audit["unverifiedFindings"], [])
                self.assertEqual(audit["blockingFindings"], [])
                self.assertEqual(len(audit["verifiedPreExistingDiagnostics"]), 6)
                self.assertTrue(all(x["category"] == "vanilla" for x in audit["verifiedPreExistingDiagnostics"]))

                # Negative 1: game-log-only vanilla warning MUST fail closed!
                (run_dir / "client.log").write_text("[00:00:02] [Render thread/INFO] [minecraft/Minecraft]: Client ready\n", encoding="utf-8")
                m["clientLogSha256"] = hashlib.sha256((run_dir / "client.log").read_bytes()).hexdigest()
                (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
                audit_go = diag_audit.audit_run_logs(
                    run_dir, m, target_namespaces=["examplemod"], assets_root=gh / "caches" / "forge_gradle" / "assets", gradle_home=gh
                )
                self.assertFalse(audit_go["passed"])
                self.assertEqual(len(audit_go["unverifiedFindings"]), 3)

                # Negative 2: count increase (2x goat_horn) MUST fail closed!
                dup_c = "[00:00:02] [Render thread/WARN] [minecraft/SoundEngine]: Missing sound for event: minecraft:item.goat_horn.play\n"
                dup_g = "[23Dec2026 00:00:02.000] [Render thread/WARN] [net.minecraft.client.sounds.SoundEngine/]: Missing sound for event: minecraft:item.goat_horn.play\n"
                (run_dir / "client.log").write_text(v_console + dup_c, encoding="utf-8")
                (run_dir / "client-latest.log").write_text(v_game + dup_g, encoding="utf-8")
                m["clientLogSha256"] = hashlib.sha256((run_dir / "client.log").read_bytes()).hexdigest()
                m["clientLatestLogSha256"] = hashlib.sha256((run_dir / "client-latest.log").read_bytes()).hexdigest()
                (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
                audit_dup = diag_audit.audit_run_logs(
                    run_dir, m, target_namespaces=["examplemod"], assets_root=gh / "caches" / "forge_gradle" / "assets", gradle_home=gh
                )
                self.assertFalse(audit_dup["passed"])
                self.assertEqual(len(audit_dup["unverifiedFindings"]), 4)

                # Negative 3: mod overriding sounds.json & shader revokes vanilla attribution.
                (run_dir / "client.log").write_text(v_console, encoding="utf-8")
                (run_dir / "client-latest.log").write_text(v_game, encoding="utf-8")
                m["clientLogSha256"] = hashlib.sha256((run_dir / "client.log").read_bytes()).hexdigest()
                m["clientLatestLogSha256"] = hashlib.sha256((run_dir / "client-latest.log").read_bytes()).hexdigest()
                (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
                mods_dir = run_dir / "runtime" / "client" / "mods"
                mods_dir.mkdir(parents=True)
                with zipfile.ZipFile(mods_dir / "override.jar", "w") as zf:
                    zf.writestr("assets/minecraft/sounds.json", json.dumps({"item.goat_horn.play": {"sounds": ["x"]}}))
                    zf.writestr("assets/minecraft/shaders/core/rendertype_entity_translucent_emissive.fsh", b"override")
                audit_ov = diag_audit.audit_run_logs(
                    run_dir, m, target_namespaces=["examplemod"], assets_root=gh / "caches" / "forge_gradle" / "assets", gradle_home=gh
                )
                self.assertFalse(audit_ov["passed"])
                self.assertGreaterEqual(len(audit_ov["unverifiedFindings"]), 4)

    def test_missing_any_of_six_log_sha256_in_manifest_fails(self) -> None:
        keys = (
            "serverInitialLogSha256",
            "serverInitialGameLogSha256",
            "serverReopenLogSha256",
            "serverReopenGameLogSha256",
            "clientLogSha256",
            "clientLatestLogSha256",
        )
        for bad_val in (None, "", "not-a-sha"):
            for key in keys:
                with self.subTest(key=key, bad_val=bad_val):
                    with tempfile.TemporaryDirectory() as td:
                        run_dir = _make_valid_bundle(Path(td))
                        m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
                        if bad_val is None:
                            del m[key]
                        else:
                            m[key] = bad_val
                        (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
                        ok, errors = verify_run(run_dir)
                        self.assertFalse(ok)
                        self.assertTrue(any(f"Missing or invalid {key}" in e for e in errors), errors)

    def test_initial_and_reopen_log_mixup_or_swap_fails(self) -> None:
        # (a) copy server-initial.log -> server-reopen.log (re-hashed)
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            (run_dir / "server-reopen.log").write_bytes((run_dir / "server-initial.log").read_bytes())
            m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
            m["serverReopenLogSha256"] = hashlib.sha256((run_dir / "server-reopen.log").read_bytes()).hexdigest()
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("Duplicate log SHA-256" in e for e in errors), errors)
            self.assertTrue(any("unexpectedly contains initial client join marker" in e for e in errors), errors)

        # (b) copy server-initial-latest.log -> server-reopen-latest.log (re-hashed)
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            (run_dir / "server-reopen-latest.log").write_bytes((run_dir / "server-initial-latest.log").read_bytes())
            m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
            m["serverReopenGameLogSha256"] = hashlib.sha256((run_dir / "server-reopen-latest.log").read_bytes()).hexdigest()
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("Duplicate log SHA-256" in e for e in errors), errors)

        # (c) swap server-initial.log <-> server-reopen.log (distinct hashes, wrong phase!)
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            si_bytes = (run_dir / "server-initial.log").read_bytes()
            sr_bytes = (run_dir / "server-reopen.log").read_bytes()
            (run_dir / "server-initial.log").write_bytes(sr_bytes)
            (run_dir / "server-reopen.log").write_bytes(si_bytes)
            m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
            m["serverInitialLogSha256"] = hashlib.sha256(sr_bytes).hexdigest()
            m["serverReopenLogSha256"] = hashlib.sha256(si_bytes).hexdigest()
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("missing paired client join marker" in e for e in errors), errors)
            self.assertTrue(any("unexpectedly contains initial client join marker" in e for e in errors), errors)

        # (d) swap ONLY server-initial-latest.log <-> server-reopen-latest.log
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            sig_bytes = (run_dir / "server-initial-latest.log").read_bytes()
            srg_bytes = (run_dir / "server-reopen-latest.log").read_bytes()
            (run_dir / "server-initial-latest.log").write_bytes(srg_bytes)
            (run_dir / "server-reopen-latest.log").write_bytes(sig_bytes)
            m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
            m["serverInitialGameLogSha256"] = hashlib.sha256(srg_bytes).hexdigest()
            m["serverReopenGameLogSha256"] = hashlib.sha256(sig_bytes).hexdigest()
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("serverInitialGameLog missing paired client join marker" in e for e in errors), errors)
            self.assertTrue(any("serverReopenGameLog unexpectedly contains initial client join marker" in e for e in errors), errors)

        # (e) point serverReopenLog path to server-initial.log
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
            m["serverReopenLog"] = m["serverInitialLog"]
            m["serverReopenLogSha256"] = m["serverInitialLogSha256"]
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("Duplicate log path" in e for e in errors), errors)

    def test_game_log_only_failure_across_all_three_game_logs(self) -> None:
        targets = (
            ("server-initial-latest.log", "serverInitialGameLogSha256", "serverInitialGameLog"),
            ("server-reopen-latest.log", "serverReopenGameLogSha256", "serverReopenGameLog"),
            ("client-latest.log", "clientLatestLogSha256", "clientLatestLog"),
        )
        for fname, sha_key, role in targets:
            with self.subTest(role=role):
                with tempfile.TemporaryDirectory() as td:
                    run_dir = _make_valid_bundle(Path(td))
                    lp = run_dir / fname
                    lp.write_text(
                        lp.read_text(encoding="utf-8")
                        + "[23Dec2026 00:02:00.000] [Render thread/WARN] [examplemod/]: Game-log-only functional warning\n",
                        encoding="utf-8",
                    )
                    m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
                    m[sha_key] = hashlib.sha256(lp.read_bytes()).hexdigest()
                    (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
                    ok, errors = verify_run(run_dir)
                    self.assertFalse(ok)
                    self.assertTrue(any(role in e and "Game-log-only functional warning" in e for e in errors), errors)

    def test_dependency_control_missing_log_sha256_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            base = Path(td)
            run_dir = _make_valid_bundle(base / "run")
            ctrl_dir = _make_valid_bundle(base / "ctrl", control_only=True)
            cm = json.loads((ctrl_dir / "run-manifest.json").read_text(encoding="utf-8"))
            del cm["serverInitialGameLogSha256"]
            (ctrl_dir / "run-manifest.json").write_text(json.dumps(cm), encoding="utf-8")
            ctrl_sha = hashlib.sha256((ctrl_dir / "run-manifest.json").read_bytes()).hexdigest()
            ev = {"dependencyControl": {"controlRunDir": str(ctrl_dir), "controlManifestSha256": ctrl_sha}}
            ok, errors = verify_run(run_dir, diagnostic_evidence=ev)
            self.assertFalse(ok)
            self.assertTrue(any("Control run missing or invalid serverInitialGameLogSha256" in e for e in errors), errors)

    def test_nonstandard_and_missing_logger_or_thread_diagnostics_never_pass_silently(self) -> None:
        # Exact user counterexample in client-latest.log
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            lp = run_dir / "client-latest.log"
            lp.write_text(
                lp.read_text(encoding="utf-8")
                + "[23Dec2026 00:02:00.000] [Render thread/WARN]: Missing model example:orb\n",
                encoding="utf-8",
            )
            m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
            m["clientLatestLogSha256"] = hashlib.sha256(lp.read_bytes()).hexdigest()
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ok, errors, audit = verify_run_with_audit(run_dir)
            self.assertFalse(ok)
            self.assertTrue(
                any("clientLatestLog" in e and "Missing model example:orb" in e for e in audit["unverifiedFindings"]),
                errors,
            )

        # Game-log-only negative subtests across all 3 game logs
        game_targets = (
            ("client-latest.log", "clientLatestLogSha256", "clientLatestLog"),
            ("server-initial-latest.log", "serverInitialGameLogSha256", "serverInitialGameLog"),
            ("server-reopen-latest.log", "serverReopenGameLogSha256", "serverReopenGameLog"),
        )
        game_bad_lines = (
            "[23Dec2026 00:02:00.000] [Render thread/WARN]: Missing model example:orb",
            "[23Dec2026 00:02:00.000] [pool/thread/ERROR] [examplemod/]: Pool error",
            "[23Dec2026 00:02:00.000] [pool/thread/ERROR]: Pool error without logger",
            "[2026-12-23T00:02:00.000Z] [Render thread/WARN] [minecraft/ModelBakery]: Missing model example:orb",
            "2026-12-23 00:02:00,000 main WARN Missing model example:orb",
            "[ERROR] Missing model example:orb",
            "[WARN] Missing model example:orb",
            "[FATAL] Fatal crash",
            "[SEVERE] Severe failure",
            "SEVERE: JUL failure",
            "custom-prefix/ERROR: Nonstandard error",
            "2026-12-23 00:02:00,000 main WARN Advanced terminal features are not available in this environment",
        )
        for fname, sha_key, role in game_targets:
            for bad in game_bad_lines:
                with self.subTest(role=role, line=bad):
                    with tempfile.TemporaryDirectory() as td:
                        run_dir = _make_valid_bundle(Path(td))
                        lp = run_dir / fname
                        lp.write_text(lp.read_text(encoding="utf-8") + bad + "\n", encoding="utf-8")
                        m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
                        m[sha_key] = hashlib.sha256(lp.read_bytes()).hexdigest()
                        (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
                        ok, errors, audit = verify_run_with_audit(run_dir)
                        self.assertFalse(ok, f"Expected failure for {role}: {bad}")
                        self.assertEqual(audit["allowedEnvironmentNotices"], [], errors)
                        self.assertTrue(any(role in u for u in audit["unverifiedFindings"]), audit)

        # Console-log-only negative subtests across all 3 console logs
        console_targets = (
            ("server-initial.log", "serverInitialLogSha256", "serverInitialLog"),
            ("server-reopen.log", "serverReopenLogSha256", "serverReopenLog"),
            ("client.log", "clientLogSha256", "clientLog"),
        )
        console_bad_lines = (
            "[00:02:00] [Render thread/WARN]: Missing model example:orb",
            "[00:02:00] [pool/thread/ERROR] [examplemod/]: Pool error",
            "[2026-12-23T00:02:00.000Z] [Render thread/WARN] [minecraft/ModelBakery]: Missing model example:orb",
            "[ERROR] Missing model example:orb",
            "[WARN] Missing model example:orb",
            "[FATAL] Fatal crash",
            "[SEVERE] Severe failure",
            "SEVERE: JUL failure",
            "2026-12-23 00:02:00,000 main ERROR Advanced terminal features are not available in this environment",
            "2026-12-23 00:02:00,000 worker WARN Advanced terminal features are not available in this environment",
            "2026-12-23 00:02:00,000 main WARN Advanced terminal features are not available in this environment!",
        )
        for fname, sha_key, role in console_targets:
            for bad in console_bad_lines:
                with self.subTest(role=role, line=bad):
                    with tempfile.TemporaryDirectory() as td:
                        run_dir = _make_valid_bundle(Path(td))
                        lp = run_dir / fname
                        lp.write_text(lp.read_text(encoding="utf-8") + bad + "\n", encoding="utf-8")
                        m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
                        m[sha_key] = hashlib.sha256(lp.read_bytes()).hexdigest()
                        (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
                        ok, errors, audit = verify_run_with_audit(run_dir)
                        self.assertFalse(ok, f"Expected failure for {role}: {bad}")
                        self.assertEqual(audit["allowedEnvironmentNotices"], [], errors)
                        self.assertTrue(any(role in u for u in audit["unverifiedFindings"]), audit)

        # Positive check: exact Log4j2 headless pipe notice on all 3 console logs passes
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            notice = "2026-12-23 00:02:00,000 main WARN Advanced terminal features are not available in this environment\n"
            m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
            for fname, sha_key, _role in console_targets:
                lp = run_dir / fname
                lp.write_text(notice + lp.read_text(encoding="utf-8"), encoding="utf-8")
                m[sha_key] = hashlib.sha256(lp.read_bytes()).hexdigest()
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ok, errors, audit = verify_run_with_audit(run_dir)
            self.assertTrue(ok, errors)
            self.assertEqual(audit["unverifiedFindings"], [])
            self.assertEqual(audit["blockingFindings"], [])
            self.assertEqual(len(audit["allowedEnvironmentNotices"]), 3)
            self.assertTrue(
                all(x["conditionId"] == "log4j2-console:no-advanced-terminal" for x in audit["allowedEnvironmentNotices"])
            )

    def test_dependency_control_rejects_malformed_and_nonstandard_severity_lines(self) -> None:
        bad_lines = (
            "[23Dec2026 00:02:00.000] [Render thread/WARN]: Missing model example:orb",
            "[ERROR] Missing model example:orb",
            "[SEVERE] Severe failure",
            "[2026-12-23T00:02:00.000Z] [Render thread/WARN] [minecraft/ModelBakery]: Missing model example:orb",
            "[23Dec2026 00:02:00.000] [Render thread/FATAL] [examplemod/]: Fatal failure",
        )
        for bad in bad_lines:
            with self.subTest(line=bad):
                with tempfile.TemporaryDirectory() as td:
                    base = Path(td)
                    run_dir = _make_valid_bundle(base / "run")
                    ctrl_dir = _make_valid_bundle(base / "ctrl", control_only=True)
                    for d in (run_dir, ctrl_dir):
                        lp = d / "client-latest.log"
                        lp.write_text(lp.read_text(encoding="utf-8") + bad + "\n", encoding="utf-8")
                        m = json.loads((d / "run-manifest.json").read_text(encoding="utf-8"))
                        m["clientLatestLogSha256"] = hashlib.sha256(lp.read_bytes()).hexdigest()
                        (d / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
                    ctrl_sha = hashlib.sha256((ctrl_dir / "run-manifest.json").read_bytes()).hexdigest()
                    ev = {"dependencyControl": {"controlRunDir": str(ctrl_dir), "controlManifestSha256": ctrl_sha}}
                    ok, errors, audit = verify_run_with_audit(run_dir, diagnostic_evidence=ev)
                    self.assertFalse(ok)
                    self.assertTrue(any("Invalid dependency control evidence" in e for e in errors), errors)
                    self.assertTrue(any("clientLatestLog" in u for u in audit["unverifiedFindings"]), audit)
                    self.assertEqual(audit["verifiedPreExistingDiagnostics"], [])

    def test_verify_native_dir_accepts_evidence_and_invalidates_on_tamper(self) -> None:
        from forge1192_case_stage import verify_native_dir

        with tempfile.TemporaryDirectory() as td:
            base = Path(td)
            run_dir = _make_valid_bundle(base / "run")
            upstream = base / "upstream"
            upstream.mkdir()
            line_c = "[00:00:02] [Worker-Main-6/WARN] [minecraft/ModelBakery]: Unable to load model: 'examplemod:orb#inventory' referenced from: examplemod:orb#inventory: java.io.FileNotFoundException: examplemod:models/item/orb.json\n"
            line_l = "[23Dec2026 00:00:02.123] [Worker-Main-6/WARN] [net.minecraft.client.resources.model.ModelBakery/]: Unable to load model: 'examplemod:orb#inventory' referenced from: examplemod:orb#inventory: java.io.FileNotFoundException: examplemod:models/item/orb.json\n"
            (run_dir / "client.log").write_text(line_c, encoding="utf-8")
            (run_dir / "client-latest.log").write_text(line_l, encoding="utf-8")
            m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
            m["clientLogSha256"] = hashlib.sha256((run_dir / "client.log").read_bytes()).hexdigest()
            m["clientLatestLogSha256"] = hashlib.sha256((run_dir / "client-latest.log").read_bytes()).hexdigest()
            (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ev_path = base / "evidence.json"
            ev_path.write_text(json.dumps({
                "upstream": [{
                    "kind": "upstream-missing-item-model",
                    "upstreamSourceDir": str(upstream),
                    "namespace": "examplemod",
                    "path": "orb",
                }],
            }), encoding="utf-8")
            audit_out = base / "audit.json"
            self.assertEqual(verify_native_dir(run_dir, diagnostic_evidence=ev_path, audit_out=audit_out), 0)
            self.assertEqual(json.loads(audit_out.read_text(encoding="utf-8"))["policy"], "verified-upstream-and-vanilla.v2")
            # Without evidence, must fail closed!
            self.assertEqual(verify_native_dir(run_dir), 1)
            # Adding model to upstream invalidates cached native verification!
            p = upstream / "assets" / "examplemod" / "models" / "item" / "orb.json"
            p.parent.mkdir(parents=True)
            p.write_text("{}", encoding="utf-8")
            self.assertEqual(verify_native_dir(run_dir, diagnostic_evidence=ev_path), 1)

    def test_old_cache_with_missing_logger_warning_in_gz_or_client_latest_fails(self) -> None:
        import gzip

        for where in ("gz", "client-latest"):
            with self.subTest(where=where):
                with tempfile.TemporaryDirectory() as td:
                    run_dir = _make_valid_bundle(Path(td))
                    (run_dir / "server-initial-latest.log").unlink()
                    (run_dir / "server-reopen-latest.log").unlink()
                    srv_logs = run_dir / "runtime" / "server" / "logs"
                    srv_logs.mkdir(parents=True)
                    gz_text = (
                        '[23Dec2026 00:00:01.000] [Server thread/INFO] [net.minecraft.server.dedicated.DedicatedServer/]: Done (1.000s)! For help, type "help"\n'
                        "[23Dec2026 00:00:02.000] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: ModPorterProbe joined the game\n"
                    )
                    if where == "gz":
                        gz_text += "[23Dec2026 00:02:00.000] [Render thread/WARN]: Missing model example:orb\n"
                    with gzip.open(srv_logs / "2026-12-23-1.log.gz", "wt", encoding="utf-8") as fh:
                        fh.write(gz_text)
                    (srv_logs / "latest.log").write_text(
                        '[23Dec2026 00:01:01.000] [Server thread/INFO] [net.minecraft.server.dedicated.DedicatedServer/]: Done (0.500s)! For help, type "help"\n',
                        encoding="utf-8",
                    )
                    if where == "client-latest":
                        lp = run_dir / "client-latest.log"
                        lp.write_text(
                            lp.read_text(encoding="utf-8")
                            + "[23Dec2026 00:02:00.000] [Render thread/WARN]: Missing model example:orb\n",
                            encoding="utf-8",
                        )
                    m = json.loads((run_dir / "run-manifest.json").read_text(encoding="utf-8"))
                    del m["serverInitialGameLog"]
                    del m["serverReopenGameLog"]
                    for k in (
                        "serverInitialLogSha256",
                        "serverInitialGameLogSha256",
                        "serverReopenLogSha256",
                        "serverReopenGameLogSha256",
                        "clientLogSha256",
                        "clientLatestLogSha256",
                    ):
                        m.pop(k, None)
                    (run_dir / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
                    ok, errors, audit = verify_run_with_audit(run_dir)
                    self.assertFalse(ok)
                    expected_role = "serverInitialGameLog" if where == "gz" else "clientLatestLog"
                    self.assertTrue(
                        any(expected_role in u and "Missing model example:orb" in u for u in audit["unverifiedFindings"]),
                        audit,
                    )
                    self.assertTrue(any("Missing or invalid serverInitialLogSha256" in e for e in errors), errors)
                    self.assertTrue(any("Missing or invalid clientLatestLogSha256" in e for e in errors), errors)

    def test_receipt_and_placed_state_consistency_checks_fail_closed(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            cli = json.loads((run_dir / "client-receipt.json").read_text(encoding="utf-8"))
            cli["inputActionsExecuted"] = 5
            (run_dir / "client-receipt.json").write_text(json.dumps(cli), encoding="utf-8")
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("inputActionsExecuted" in e for e in errors), errors)

        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            srv = json.loads((run_dir / "server-initial-receipt.json").read_text(encoding="utf-8"))
            srv["loadedTargetModIds"] = ["other"]
            (run_dir / "server-initial-receipt.json").write_text(json.dumps(srv), encoding="utf-8")
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("loadedTargetModIds" in e for e in errors), errors)

        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            ps = json.loads((run_dir / "placed-state.json").read_text(encoding="utf-8"))
            ps["items"].append("foreign:bad_item")
            (run_dir / "placed-state.json").write_text(json.dumps(ps), encoding="utf-8")
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("outside target namespace" in e for e in errors), errors)

    def test_resolve_bootstrap_spec_includes_mapping_zip_and_passes_cp(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            sdk_ws = Path(td)
            (sdk_ws / "build" / "classpath").mkdir(parents=True)
            cp_file = sdk_ws / "build" / "classpath" / "runServer_minecraftClasspath.txt"
            cp_file.write_text("", encoding="utf-8")
            mods_dir = sdk_ws / "mods"
            mods_dir.mkdir()
            runtime_cp = []
            for mod_name in BOOTSTRAP_MODULES:
                jar_path = mods_dir / mod_name
                jar_path.write_bytes(b"mod")
                runtime_cp.append(str(jar_path))
            mapping_zip = mods_dir / "mapping-1.19.2-mapping.zip"
            mapping_zip.write_bytes(b"map")
            runtime_cp.append(str(mapping_zip))
            (sdk_ws / "launch-spec.json").write_text(
                json.dumps({"runtimeClasspath": runtime_cp, "gradleUserHome": str(sdk_ws / "gh")}),
                encoding="utf-8",
            )

            spec = _resolve_bootstrap_spec(sdk_ws, is_client=False)
            self.assertEqual(spec["mappingZip"], str(mapping_zip))
            for client_mode in (False, True):
                cmd, _ = _build_bootstrap_cmd("java", spec, is_client=client_mode, extra_jvm_args=[], game_dir=sdk_ws, probe_classes=sdk_ws)
                cp_idx = cmd.index("-cp")
                self.assertEqual(cmd[cp_idx + 1], str(mapping_zip))


def _pid_exited_within(pid: int, wait_ms: int = 2000) -> bool:
    import ctypes
    from ctypes import wintypes

    SYNCHRONIZE = 0x00100000
    PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
    STILL_ACTIVE = 259
    kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
    kernel32.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
    kernel32.OpenProcess.restype = wintypes.HANDLE
    kernel32.WaitForSingleObject.argtypes = [wintypes.HANDLE, wintypes.DWORD]
    kernel32.WaitForSingleObject.restype = wintypes.DWORD
    kernel32.GetExitCodeProcess.argtypes = [wintypes.HANDLE, ctypes.POINTER(wintypes.DWORD)]
    kernel32.GetExitCodeProcess.restype = wintypes.BOOL
    kernel32.CloseHandle.argtypes = [wintypes.HANDLE]
    kernel32.CloseHandle.restype = wintypes.BOOL
    h = kernel32.OpenProcess(SYNCHRONIZE | PROCESS_QUERY_LIMITED_INFORMATION, False, pid)
    if not h:
        return True
    try:
        rc = kernel32.WaitForSingleObject(h, wait_ms)
        if rc == 0:
            return True
        code = wintypes.DWORD()
        if kernel32.GetExitCodeProcess(h, ctypes.byref(code)):
            return code.value != STILL_ACTIVE
        return False
    finally:
        kernel32.CloseHandle(h)


def _make_fake_server_proc(ready_flag: Path):
    ready_flag.parent.mkdir(parents=True, exist_ok=True)
    ready_flag.write_text("ready\n", encoding="utf-8")

    class _FakeServerProc:
        def __init__(self) -> None:
            self.returncode: int | None = None
            self.killed = False

        def poll(self) -> int | None:
            return self.returncode

        def kill(self) -> None:
            self.killed = True
            self.returncode = -9

        def wait(self, timeout=None) -> int:
            if self.returncode is None:
                self.returncode = 0
            return self.returncode

    return _FakeServerProc()


def _make_minimal_jar(path: Path) -> Path:
    with zipfile.ZipFile(path, "w") as zf:
        zf.writestr("META-INF/mods.toml", 'modId="examplemod"\n')
    return path


class Forge1192TimeoutAndCleanupTest(unittest.TestCase):
    def test_compute_server_wait_ticks_scales_with_timeout(self) -> None:
        self.assertEqual(_compute_server_wait_ticks(420), 8400)
        self.assertEqual(_compute_server_wait_ticks(900), 18000)
        self.assertEqual(_compute_server_wait_ticks(30), 600)
        self.assertEqual(_compute_server_wait_ticks(5), 200)
        for bad in (0, -1, -60):
            with self.assertRaises(ValueError):
                _compute_server_wait_ticks(bad)

    def test_make_client_abort_check_distinguishes_early_server_exit_from_normal_shutdown(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            done_flag = root / "client.done"
            srv_log = root / "server-initial.log"

            class _Proc:
                def __init__(self, rc):
                    self.rc = rc

                def poll(self):
                    return self.rc

            alive_proc = _Proc(None)
            dead_proc = _Proc(0)

            check_alive = _make_client_abort_check(alive_proc, done_flag, srv_log, post_done_grace_sec=0.05)
            self.assertIsNone(check_alive())

            check_dead = _make_client_abort_check(dead_proc, done_flag, srv_log, post_done_grace_sec=0.05)
            reason = check_dead()
            self.assertIsInstance(reason, str)
            self.assertIn("server-initial exited with code 0", reason)

            done_flag.write_text("done\n", encoding="utf-8")
            self.assertIsNone(check_dead())
            time.sleep(0.08)
            late_reason = check_dead()
            self.assertIsInstance(late_reason, str)
            self.assertIn("did not exit", late_reason)

    @unittest.skipUnless(os.name == "nt", "Windows hidden desktop only")
    def test_hidden_desktop_timeout_kills_process_tree(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            pids_file = root / "pids.json"
            log_path = root / "hidden-timeout.log"
            child_script = (
                "import json, subprocess, sys, time\n"
                f"pids_path = {repr(str(pids_file))}\n"
                "gc = subprocess.Popen([sys.executable, '-c', 'import time; time.sleep(60)'])\n"
                "import os\n"
                "with open(pids_path, 'w', encoding='utf-8') as f:\n"
                "    json.dump({'child': os.getpid(), 'grandchild': gc.pid}, f)\n"
                "time.sleep(60)\n"
            )
            start = time.monotonic()
            with log_path.open("wb") as lf:
                with self.assertRaises(hidden_desktop.HiddenDesktopTimeoutError):
                    hidden_desktop.run_hidden_desktop(
                        [sys.executable, "-c", child_script],
                        cwd=root,
                        stdout_file=lf,
                        desktop_name=f"modporter-test-to-{os.getpid()}",
                        timeout_sec=1.2,
                        poll_interval_ms=50,
                    )
            elapsed = time.monotonic() - start
            self.assertLess(elapsed, 6.0, f"Hidden desktop timeout took too long: {elapsed:.2f}s")
            self.assertTrue(pids_file.is_file(), "Child did not start and record PIDs")
            pids = json.loads(pids_file.read_text(encoding="utf-8"))
            self.assertTrue(_pid_exited_within(pids["child"], 2000), f"Child PID still alive: {pids['child']}")
            self.assertTrue(_pid_exited_within(pids["grandchild"], 2000), f"Grandchild PID still alive: {pids['grandchild']}")

    @unittest.skipUnless(os.name == "nt", "Windows hidden desktop only")
    def test_hidden_desktop_abort_check_kills_client_on_server_exit(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            pid_file = root / "pid.txt"
            log_path = root / "hidden-abort.log"
            child_script = (
                "import os, time\n"
                f"open({repr(str(pid_file))}, 'w', encoding='utf-8').write(str(os.getpid()))\n"
                "time.sleep(60)\n"
            )
            started_at = time.monotonic()

            def _abort_soon():
                if pid_file.is_file():
                    return "server-initial exited early"
                return None

            with log_path.open("wb") as lf:
                with self.assertRaises(hidden_desktop.HiddenDesktopAbortedError):
                    hidden_desktop.run_hidden_desktop(
                        [sys.executable, "-c", child_script],
                        cwd=root,
                        stdout_file=lf,
                        desktop_name=f"modporter-test-ab-{os.getpid()}",
                        timeout_sec=10.0,
                        abort_check=_abort_soon,
                        poll_interval_ms=50,
                    )
            self.assertLess(time.monotonic() - started_at, 8.0)
            self.assertTrue(pid_file.is_file())
            pid = int(pid_file.read_text(encoding="utf-8").strip())
            self.assertTrue(_pid_exited_within(pid, 2000), f"Child PID still alive: {pid}")

    def test_run_world_probe_passes_max_server_wait_ticks_and_never_forges_client_done(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            out_dir = root / "out"
            sdk_ws = root / "sdk"
            sdk_ws.mkdir()
            gradle_home = root / "gh"
            gradle_home.mkdir()
            jdk_home = root / "jdk"
            jdk_home.mkdir()
            mod_jar = _make_minimal_jar(root / "mod.jar")
            userdev_jar = _make_minimal_jar(root / "target-userdev.jar")

            fake_spec = {
                "modulePath": "",
                "mappingZip": "map.zip",
                "classpathFile": "cp.txt",
                "assetsDir": "assets",
                "nativesDir": "natives",
            }
            fake_probe = {
                "probeClasses": str(root / "probe-classes"),
                "agentJar": str(root / "agent.jar"),
                "probeJarSha256": "p" * 64,
                "agentJarSha256": "a" * 64,
            }
            captured: dict = {}

            def _fake_popen(cmd, **kwargs):
                captured["server_cmd"] = cmd
                fake = _make_fake_server_proc(out_dir / "server-initial.ready")
                captured["server_proc"] = fake
                return fake

            def _fake_client(client_cmd, client_dir, cf, client_env, *, timeout_sec, abort_check, desktop_name=None):
                captured["client_timeout_sec"] = timeout_sec
                captured["abort_check"] = abort_check
                return 0  # Exits 0 without writing client.done or client-receipt.json

            with (
                mock.patch.object(runner, "build_probe", return_value=fake_probe),
                mock.patch.object(runner, "_resolve_bootstrap_spec", return_value=fake_spec),
                mock.patch.object(runner, "_java_exe", return_value="java"),
                mock.patch.object(runner.subprocess, "Popen", side_effect=_fake_popen),
                mock.patch.object(runner.subprocess, "run") as mock_sub_run,
                mock.patch.object(runner, "_run_isolated_client", side_effect=_fake_client),
            ):
                with self.assertRaises(RuntimeError) as ctx:
                    runner.run_world_probe(
                        target_project=None,
                        output_dir=out_dir,
                        sdk_ws=sdk_ws,
                        gradle_home=gradle_home,
                        jdk_home=jdk_home,
                        target_mod_ids="examplemod",
                        timeout_sec=900,
                        skip_build=True,
                        prebuilt_jar=mod_jar,
                        prebuilt_userdev_jar=userdev_jar,
                    )
            self.assertIn("without writing client.done", str(ctx.exception))
            self.assertIn("-Dmodporter.probe.maxServerWaitTicks=18000", captured["server_cmd"])
            self.assertEqual(captured["client_timeout_sec"], 900)
            self.assertTrue(callable(captured["abort_check"]))
            self.assertFalse((out_dir / "client.done").exists())
            self.assertTrue(captured["server_proc"].killed)
            mock_sub_run.assert_not_called()

    def test_run_world_probe_passes_timeout_and_abort_check_to_hidden_desktop(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            out_dir = root / "out"
            sdk_ws = root / "sdk"
            sdk_ws.mkdir()
            gradle_home = root / "gh"
            gradle_home.mkdir()
            jdk_home = root / "jdk"
            jdk_home.mkdir()
            mod_jar = _make_minimal_jar(root / "mod.jar")
            userdev_jar = _make_minimal_jar(root / "target-userdev.jar")

            fake_spec = {
                "modulePath": "",
                "mappingZip": "map.zip",
                "classpathFile": "cp.txt",
                "assetsDir": "assets",
                "nativesDir": "natives",
            }
            fake_probe = {
                "probeClasses": str(root / "probe-classes"),
                "agentJar": str(root / "agent.jar"),
                "probeJarSha256": "p" * 64,
                "agentJarSha256": "a" * 64,
            }
            captured: dict = {}

            def _fake_popen(cmd, **kwargs):
                fake = _make_fake_server_proc(out_dir / "server-initial.ready")
                captured["server_proc"] = fake
                return fake

            def _fake_hidden(command, cwd, stdout_file, env=None, desktop_name=None, timeout_sec=None, abort_check=None):
                captured["timeout_sec"] = timeout_sec
                captured["abort_check"] = abort_check
                captured["desktop_name"] = desktop_name
                raise hidden_desktop.HiddenDesktopAbortedError("server exited before client.done")

            with (
                # Patch only the runner. Changing os.name globally also changes pathlib on Linux.
                mock.patch.object(runner, "os", wraps=os) as host,
                mock.patch.object(runner, "build_probe", return_value=fake_probe),
                mock.patch.object(runner, "_resolve_bootstrap_spec", return_value=fake_spec),
                mock.patch.object(runner, "_java_exe", return_value="java"),
                mock.patch.object(runner.subprocess, "Popen", side_effect=_fake_popen),
                mock.patch.object(runner.subprocess, "run") as mock_sub_run,
                mock.patch.object(runner, "run_hidden_desktop", side_effect=_fake_hidden),
            ):
                host.name = "nt"
                with self.assertRaises(hidden_desktop.HiddenDesktopAbortedError):
                    runner.run_world_probe(
                        target_project=None,
                        output_dir=out_dir,
                        sdk_ws=sdk_ws,
                        gradle_home=gradle_home,
                        jdk_home=jdk_home,
                        target_mod_ids="examplemod",
                        timeout_sec=900,
                        skip_build=True,
                        prebuilt_jar=mod_jar,
                        prebuilt_userdev_jar=userdev_jar,
                    )
            self.assertEqual(captured["timeout_sec"], 900)
            self.assertTrue(callable(captured["abort_check"]))
            self.assertTrue(captured["desktop_name"].startswith("modporter-1192-"))
            self.assertFalse((out_dir / "client.done").exists())
            self.assertTrue(captured["server_proc"].killed)
            mock_sub_run.assert_not_called()

    def test_run_world_probe_fast_fails_and_kills_hung_crashed_server(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            out_dir = root / "out"
            sdk_ws = root / "sdk"
            sdk_ws.mkdir()
            gradle_home = root / "gh"
            gradle_home.mkdir()
            jdk_home = root / "jdk"
            jdk_home.mkdir()
            mod_jar = _make_minimal_jar(root / "mod.jar")
            userdev_jar = _make_minimal_jar(root / "target-userdev.jar")

            fake_spec = {
                "modulePath": "",
                "mappingZip": "map.zip",
                "classpathFile": "cp.txt",
                "assetsDir": "assets",
                "nativesDir": "natives",
            }
            fake_probe = {
                "probeClasses": str(root / "probe-classes"),
                "agentJar": str(root / "agent.jar"),
                "probeJarSha256": "p" * 64,
                "agentJarSha256": "a" * 64,
            }
            captured: dict = {}

            class _HungServerProc:
                def __init__(self) -> None:
                    self.returncode: int | None = None
                    self.killed = False

                def poll(self) -> int | None:
                    return self.returncode

                def kill(self) -> None:
                    self.killed = True
                    self.returncode = -9

                def wait(self, timeout=None) -> int:
                    return self.returncode if self.returncode is not None else -9

            def _fake_popen(cmd, **kwargs):
                crash_dir = out_dir / "runtime" / "server" / "crash-reports"
                crash_dir.mkdir(parents=True, exist_ok=True)
                (crash_dir / "crash-test-fml.txt").write_text("Mod Loading has failed\n", encoding="utf-8")
                fake = _HungServerProc()
                captured["server_proc"] = fake
                return fake

            started = time.monotonic()
            with (
                mock.patch.object(runner, "build_probe", return_value=fake_probe),
                mock.patch.object(runner, "_resolve_bootstrap_spec", return_value=fake_spec),
                mock.patch.object(runner, "_java_exe", return_value="java"),
                mock.patch.object(runner.subprocess, "Popen", side_effect=_fake_popen),
                mock.patch.object(runner.subprocess, "run") as mock_sub_run,
                mock.patch.object(runner, "_run_isolated_client") as mock_client,
            ):
                with self.assertRaises(RuntimeError) as ctx:
                    runner.run_world_probe(
                        target_project=None,
                        output_dir=out_dir,
                        sdk_ws=sdk_ws,
                        gradle_home=gradle_home,
                        jdk_home=jdk_home,
                        target_mod_ids="examplemod",
                        timeout_sec=120,
                        skip_build=True,
                        prebuilt_jar=mod_jar,
                        prebuilt_userdev_jar=userdev_jar,
                    )
            elapsed = time.monotonic() - started
            self.assertLess(elapsed, 5.0, f"Startup crash fast-fail took too long: {elapsed:.2f}s")
            self.assertIn("crashed during startup", str(ctx.exception))
            self.assertIn("crash-test-fml.txt", str(ctx.exception))
            self.assertTrue(captured["server_proc"].killed)
            self.assertFalse((out_dir / "client.done").exists())
            mock_client.assert_not_called()
            mock_sub_run.assert_not_called()


def _load_smoke_runner_module():
    import importlib.util

    repo_root = Path(__file__).resolve().parents[2]
    runner_path = repo_root / "backends" / "forge-1.18.2-to-forge-1.19.2" / "validation" / "smoke_runner.py"
    spec = importlib.util.spec_from_file_location("forge1192_smoke_runner", runner_path)
    assert spec and spec.loader
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def _make_fake_jdk(root: Path, version: str) -> Path:
    exe_name = "java.exe" if os.name == "nt" else "java"
    bin_dir = root / "bin"
    bin_dir.mkdir(parents=True, exist_ok=True)
    (bin_dir / exe_name).write_bytes(b"fake-java")
    (root / "release").write_text(f'JAVA_VERSION="{version}"\n', encoding="utf-8")
    return root


def _make_sdk_bundle(root: Path) -> tuple[Path, Path, Path]:
    import prepare_forge1192_sdk as sdk

    src_dir = root / "from"
    dst_dir = root / "to"
    src_dir.mkdir(parents=True, exist_ok=True)
    dst_dir.mkdir(parents=True, exist_ok=True)
    src_jar = src_dir / "forge-1.18.2-40.3.0_mapped_official_1.18.2.jar"
    dst_jar = dst_dir / "forge-1.19.2-43.5.0_mapped_official_1.19.2.jar"
    lib_jar = src_dir / "lib.jar"
    with zipfile.ZipFile(src_jar, "w") as zf:
        for marker in sdk.SOURCE_MARKERS:
            zf.writestr(marker, b"src-class")
    with zipfile.ZipFile(dst_jar, "w") as zf:
        for marker in sdk.TARGET_MARKERS:
            zf.writestr(marker, b"dst-class")
    with zipfile.ZipFile(lib_jar, "w") as zf:
        zf.writestr("lib/Entry.class", b"lib-class")
    lock_path = root / "sdk.json"
    sdk.pin_sdk(lock_path, src_jar, dst_jar, [lib_jar], [])
    return lock_path, src_jar, dst_jar


class Forge1192ColdSmokeAndSdkLockTest(unittest.TestCase):
    def test_verify_sdk_lock_accepts_valid_and_rejects_tamper_and_traversal(self) -> None:
        import prepare_forge1192_sdk as sdk

        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            lock_path, src_jar, dst_jar = _make_sdk_bundle(root)
            valid = sdk.verify_sdk_lock(lock_path)
            self.assertEqual(valid["route"], sdk.ROUTE_ID)

            original = json.loads(lock_path.read_text(encoding="utf-8"))

            with self.assertRaises(FileNotFoundError):
                sdk.verify_sdk_lock(root / "missing.json")

            # Tampered checksum
            bad_sha = json.loads(json.dumps(original))
            bad_sha["source"]["sha256"] = "0" * 64
            tampered = root / "bad-sha.json"
            tampered.write_text(json.dumps(bad_sha), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "SHA-256 mismatch"):
                sdk.verify_sdk_lock(tampered)

            # Wrong route / schema
            bad_route = dict(original, route="forge-1.16.5-to-forge-1.18.2")
            (root / "bad-route.json").write_text(json.dumps(bad_route), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "route"):
                sdk.verify_sdk_lock(root / "bad-route.json")

            bad_schema = dict(original, schema="wrong.schema.v0")
            (root / "bad-schema.json").write_text(json.dumps(bad_schema), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "schema"):
                sdk.verify_sdk_lock(root / "bad-schema.json")

            # Missing class markers
            bad_marker_jar = root / "from" / "bad-marker.jar"
            with zipfile.ZipFile(bad_marker_jar, "w") as zf:
                zf.writestr("net/minecraft/Empty.class", b"x")
            bad_marker = json.loads(json.dumps(original))
            bad_marker["source"] = {
                "path": "from/bad-marker.jar",
                "sha256": sdk.sha256_file(bad_marker_jar),
            }
            (root / "bad-marker.json").write_text(json.dumps(bad_marker), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "missing"):
                sdk.verify_sdk_lock(root / "bad-marker.json")

            # Duplicate path
            dup = json.loads(json.dumps(original))
            dup["targetClasspath"] = [dup["sourceClasspath"][0]]
            (root / "dup.json").write_text(json.dumps(dup), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Duplicate"):
                sdk.verify_sdk_lock(root / "dup.json")

            # Identical source/target SHA-256
            both_src = root / "from" / "both.jar"
            both_dst = root / "to" / "both.jar"
            with zipfile.ZipFile(both_src, "w") as zf:
                for marker in (*sdk.SOURCE_MARKERS, *sdk.TARGET_MARKERS):
                    zf.writestr(marker, b"both")
            both_dst.write_bytes(both_src.read_bytes())
            both_sha = sdk.sha256_file(both_src)
            ident = json.loads(json.dumps(original))
            ident["source"] = {"path": "from/both.jar", "sha256": both_sha}
            ident["target"] = {"path": "to/both.jar", "sha256": both_sha}
            (root / "ident.json").write_text(json.dumps(ident), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Identical"):
                sdk.verify_sdk_lock(root / "ident.json")

            # Path traversal
            outside = root.parent / f"escape-{os.getpid()}.jar"
            with zipfile.ZipFile(outside, "w") as zf:
                zf.writestr("x.class", b"x")
            try:
                trav = json.loads(json.dumps(original))
                trav["sourceClasspath"] = [
                    {"path": f"../{outside.name}", "sha256": sdk.sha256_file(outside)}
                ]
                (root / "trav.json").write_text(json.dumps(trav), encoding="utf-8")
                with self.assertRaisesRegex(ValueError, "escapes"):
                    sdk.verify_sdk_lock(root / "trav.json")
            finally:
                outside.unlink(missing_ok=True)

            # Mutating dst JAR after pinning fails
            dst_jar.write_bytes(b"corrupted")
            with self.assertRaises(Exception):
                sdk.verify_sdk_lock(lock_path)

    def test_load_component_pins_matches_repo_and_rejects_mismatch(self) -> None:
        import prepare_forge1192_sdk as sdk

        repo_root = Path(__file__).resolve().parents[2]
        pins = sdk._load_component_pins(repo_root)
        self.assertEqual(pins["gradleVersion"], "8.8")
        self.assertEqual(pins["fromForge"], "1.18.2-40.3.0")
        self.assertEqual(pins["toForge"], "1.19.2-43.5.0")
        self.assertEqual(len(pins["gradleDistributionSha256"]), 64)

        with tempfile.TemporaryDirectory() as td:
            fake_repo = Path(td)
            comp_path = fake_repo / "backends" / sdk.ROUTE_ID / "component.json"
            comp_path.parent.mkdir(parents=True)
            spec = json.loads((repo_root / "backends" / sdk.ROUTE_ID / "component.json").read_text(encoding="utf-8"))
            spec["profiles"][1]["loaderVersion"] = "43.9.9"
            comp_path.write_text(json.dumps(spec), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "loaderVersion"):
                sdk._load_component_pins(fake_repo)

    def test_verify_bootstrap_artifacts_enforces_pinned_hashes(self) -> None:
        import prepare_forge1192_sdk as sdk

        with tempfile.TemporaryDirectory() as td:
            gh = Path(td) / "gh"
            fg_jar = Path(td) / f"ForgeGradle-{sdk.FORGE_GRADLE_VERSION}.jar"
            fg_jar.write_bytes(b"fg")
            fg_hash = sdk.sha256_file(fg_jar)
            fake_pins = {}
            for mc_ver, info in sdk.PINNED_SDK_INPUTS.items():
                forge_ver = info["forgeVersion"]
                ud = (
                    gh / "caches" / "forge_gradle" / "maven_downloader"
                    / "net" / "minecraftforge" / "forge" / forge_ver
                    / f"forge-{forge_ver}-userdev.jar"
                )
                ud.parent.mkdir(parents=True, exist_ok=True)
                ud.write_bytes(f"userdev-{mc_ver}".encode("utf-8"))
                cl = gh / "caches" / "forge_gradle" / "minecraft_repo" / "versions" / mc_ver / "client.jar"
                cl.parent.mkdir(parents=True, exist_ok=True)
                cl.write_bytes(f"client-{mc_ver}".encode("utf-8"))
                fake_pins[mc_ver] = dict(
                    info,
                    userdevSha256=sdk.sha256_file(ud),
                    clientSha256=sdk.sha256_file(cl),
                )

            with (
                mock.patch.object(sdk, "FORGE_GRADLE_SHA256", fg_hash),
                mock.patch.object(sdk, "PINNED_SDK_INPUTS", fake_pins),
            ):
                for mc_ver in ("1.18.2", "1.19.2"):
                    verified = sdk._verify_bootstrap_artifacts(gh, [fg_jar], mc_ver)
                    self.assertEqual(verified["forgeGradle"], fg_hash)

                # Tamper userdev
                ud18 = (
                    gh / "caches" / "forge_gradle" / "maven_downloader"
                    / "net" / "minecraftforge" / "forge" / "1.18.2-40.3.0"
                    / "forge-1.18.2-40.3.0-userdev.jar"
                )
                ud18.write_bytes(b"tampered")
                with self.assertRaisesRegex(RuntimeError, "userdev.jar SHA-256 mismatch"):
                    sdk._verify_bootstrap_artifacts(gh, [fg_jar], "1.18.2")

                # Missing client.jar
                cl19 = gh / "caches" / "forge_gradle" / "minecraft_repo" / "versions" / "1.19.2" / "client.jar"
                cl19.unlink()
                with self.assertRaisesRegex(RuntimeError, "Missing pinned Minecraft client artifact"):
                    sdk._verify_bootstrap_artifacts(gh, [fg_jar], "1.19.2")

    def test_resolve_java_strictly_enforces_java_17(self) -> None:
        import prepare_forge1192_sdk as sdk

        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            jdk17 = _make_fake_jdk(root / "jdk17", "17.0.17")
            jdk21 = _make_fake_jdk(root / "jdk21", "21.0.9")

            with mock.patch.dict(
                os.environ,
                {"JAVA_HOME": str(jdk21), "MODPORTER_GATE_JAVA_17_HOME": str(jdk17)},
                clear=True,
            ):
                resolved = sdk.resolve_java(
                    None,
                    "MODPORTER_JAVA_17_HOME",
                    "MODPORTER_GATE_JAVA_17_HOME",
                    "JAVA_HOME",
                    required_major=17,
                )
                self.assertEqual(resolved.parent.parent, jdk17.resolve())

            with self.assertRaisesRegex(ValueError, "Expected Java 17"):
                sdk.resolve_java(jdk21, required_major=17)

            with mock.patch.dict(os.environ, {"JAVA_HOME": str(jdk21)}, clear=True):
                with self.assertRaisesRegex(FileNotFoundError, "Java 17"):
                    sdk.resolve_java(None, "MODPORTER_JAVA_17_HOME", "JAVA_HOME", required_major=17)

    def test_merge_java_tool_options_preserves_user_home(self) -> None:
        import prepare_forge1192_sdk as sdk

        merged = sdk.merge_java_tool_options('"-Duser.home=S:\\isolated dir\\java-user"')
        self.assertIn('"-Duser.home=S:\\isolated dir\\java-user"', merged)
        self.assertIn("-Duser.language=en", merged)
        self.assertIn("-Duser.country=US", merged)
        self.assertEqual(sdk.merge_java_tool_options(merged), merged)

    def test_smoke_runner_cold_start_bootstraps_and_preserves_java_tool_options(self) -> None:
        import prepare_forge1192_sdk as sdk
        import zip_consumer

        smoke = _load_smoke_runner_module()
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            jdk17 = _make_fake_jdk(root / "jdk17", "17.0.17")
            jdk21 = _make_fake_jdk(root / "jdk21", "21.0.9")
            gradle_home = root / "gradle-user"
            gradle_home.mkdir()
            distribution = root / "modporter-components.zip"
            (root / "cli/components").mkdir(parents=True)
            component = _make_minimal_jar(root / "cli/components/forge1192.jar")
            entry = {"jar": "components/forge1192.jar", "routes": [smoke.ROUTE_ID]}
            record = json.dumps({"components": {"backend": entry}})
            (root / "cli/components.lock.json").write_text(record, encoding="utf8")
            with zipfile.ZipFile(distribution, "w") as zf:
                zf.write(component, entry["jar"])
                zf.writestr("components.lock.json", record)
            work = root / "work"
            result_path = work / "result.json"
            pins = sdk._load_component_pins(Path(__file__).resolve().parents[2])
            recorded: dict = {}

            def _expected_location(archive, route):
                self.assertEqual(archive, distribution.resolve())
                self.assertEqual(route, smoke.ROUTE_ID)
                return root / "auto" / "sdk.json"

            def _fake_run(cmd, cwd=None, env=None, check=False):
                cmd_list = [str(c) for c in cmd]
                if "port" in cmd_list:
                    self.assertEqual(Path(cmd_list[0]), zip_consumer.launcher(distribution.resolve().parent / "cli"))
                    self.assertNotIn("--sdk-lock", cmd_list)
                    self.assertNotIn("--offline", cmd_list)
                    self.assertFalse((root / "auto/sdk.json").exists())
                    _make_sdk_bundle(root / "auto")
                    recorded["bootstrap_gradle_home"] = Path(os.environ["GRADLE_USER_HOME"])
                    out_dir = Path(cmd_list[cmd_list.index("--out") + 1])
                    report_path = Path(cmd_list[cmd_list.index("--report") + 1])
                    (out_dir / "gradle" / "wrapper").mkdir(parents=True, exist_ok=True)
                    (out_dir / "gradle" / "wrapper" / "gradle-wrapper.jar").write_bytes(b"wrap")
                    (out_dir / "gradle" / "wrapper" / "gradle-wrapper.properties").write_text(
                        f"distributionSha256Sum={pins['gradleDistributionSha256']}\n",
                        encoding="utf-8",
                    )
                    (out_dir / ("gradlew.bat" if os.name == "nt" else "gradlew")).write_text("echo ok\n", encoding="utf-8")
                    report_path.write_text("**Total errors**: 0\n**Total skipped**: 0\n", encoding="utf-8")
                    return mock.Mock(returncode=0)
                if "verify_forge1192_rule_scope.py" in " ".join(cmd_list):
                    return mock.Mock(returncode=0)
                if "org.gradle.wrapper.GradleWrapperMain" in cmd_list:
                    recorded["build_cmd"] = cmd_list
                    recorded["build_env"] = dict(env or {})
                    libs = Path(cwd) / "build" / "libs"
                    libs.mkdir(parents=True, exist_ok=True)
                    with zipfile.ZipFile(libs / "smoke1182-1.0.0.jar", "w") as zf:
                        zf.writestr("META-INF/mods.toml", 'modId="smoke1182"\n')
                        zf.writestr("com/example/smoke1182/SmokeMod.class", b"class")
                    return mock.Mock(returncode=0)
                raise AssertionError(f"Unexpected command: {cmd_list}")

            with (
                mock.patch.dict(
                    os.environ,
                    {
                        "GRADLE_USER_HOME": str(gradle_home),
                        "JAVA_HOME": str(jdk21),
                        "MODPORTER_GATE_JAVA_17_HOME": str(jdk17),
                        "MODPORTER_GATE_JAVA_21_HOME": str(jdk21),
                        "JAVA_TOOL_OPTIONS": '"-Duser.home=' + str(root / "java-user") + '"',
                    },
                    clear=True,
                ),
                mock.patch.object(zip_consumer, "prepared_lock", side_effect=_expected_location),
                mock.patch.object(smoke.subprocess, "run", side_effect=_fake_run),
            ):
                rc = smoke.main([
                    "--distribution", str(distribution),
                    "--route", smoke.ROUTE_ID,
                    "--work", str(work),
                    "--result", str(result_path),
                ])
            self.assertEqual(rc, 0)
            # Windows runners may spell the same TEMP directory via its 8.3 alias.
            self.assertTrue(recorded["bootstrap_gradle_home"].samefile(gradle_home))
            self.assertNotIn("--offline", recorded["build_cmd"])
            self.assertTrue(Path(recorded["build_env"]["GRADLE_USER_HOME"]).samefile(gradle_home))
            self.assertIn("-Duser.home=", recorded["build_env"]["JAVA_TOOL_OPTIONS"])
            self.assertIn("-Duser.language=en", recorded["build_env"]["JAVA_TOOL_OPTIONS"])
            proof = json.loads(result_path.read_text(encoding="utf-8"))
            self.assertTrue(proof["passed"])
            self.assertEqual(proof["sdkMode"], "zip-first-use")
            self.assertEqual(proof["producer"], sdk.sha256_file(distribution))
            self.assertEqual(len(proof["sourceSdk"]), 64)
            self.assertEqual(len(proof["targetSdk"]), 64)
            self.assertEqual(proof["built"], ["ported/build/libs/smoke1182-1.0.0.jar"])

    def test_smoke_runner_explicit_lock_fails_closed_and_skips_bootstrap_when_valid(self) -> None:
        import prepare_forge1192_sdk as sdk
        import zip_consumer

        smoke = _load_smoke_runner_module()
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            jdk17 = _make_fake_jdk(root / "jdk17", "17.0.17")
            jdk21 = _make_fake_jdk(root / "jdk21", "21.0.9")
            gradle_home = root / "gh"
            gradle_home.mkdir()
            distribution = root / "modporter-components.zip"
            (root / "cli/components").mkdir(parents=True)
            component = _make_minimal_jar(root / "cli/components/forge1192.jar")
            entry = {"jar": "components/forge1192.jar", "routes": [smoke.ROUTE_ID]}
            record = json.dumps({"components": {"backend": entry}})
            (root / "cli/components.lock.json").write_text(record, encoding="utf8")
            with zipfile.ZipFile(distribution, "w") as zf:
                zf.write(component, entry["jar"])
                zf.writestr("components.lock.json", record)
            pins = sdk._load_component_pins(Path(__file__).resolve().parents[2])

            env = {
                "JAVA_HOME": str(jdk21),
                "MODPORTER_GATE_JAVA_17_HOME": str(jdk17),
                "MODPORTER_GATE_JAVA_21_HOME": str(jdk21),
            }
            # Missing explicit lock must fail without calling bootstrap_sdks
            with (
                mock.patch.dict(os.environ, env, clear=True),
                mock.patch.object(zip_consumer, "prepared_lock") as mock_boot,
            ):
                with self.assertRaises(FileNotFoundError):
                    smoke.main([
                        "--distribution", str(distribution),
                        "--route", smoke.ROUTE_ID,
                        "--work", str(root / "w-missing"),
                        "--result", str(root / "w-missing" / "result.json"),
                        "--sdk-lock", str(root / "does-not-exist.json"),
                    ])
                mock_boot.assert_not_called()

            # Tampered explicit lock via env var must fail without calling bootstrap_sdks
            lock_dir = root / "sdk-bad"
            lock_path, _, dst_jar = _make_sdk_bundle(lock_dir)
            dst_jar.write_bytes(b"corrupted")
            with (
                mock.patch.dict(os.environ, {**env, "MODPORTER_FORGE1192_SDK_LOCK": str(lock_path)}, clear=True),
                mock.patch.object(zip_consumer, "prepared_lock") as mock_boot,
            ):
                with self.assertRaises(ValueError):
                    smoke.main([
                        "--distribution", str(distribution),
                        "--route", smoke.ROUTE_ID,
                        "--work", str(root / "w-tampered"),
                        "--result", str(root / "w-tampered" / "result.json"),
                    ])
                mock_boot.assert_not_called()

            # Valid explicit lock + explicit gradle-home skips bootstrap and runs --offline
            good_lock, _, _ = _make_sdk_bundle(root / "sdk-good")
            captured_build: list[str] = []

            def _fake_run(cmd, cwd=None, env=None, check=False):
                cmd_list = [str(c) for c in cmd]
                if "port" in cmd_list:
                    self.assertEqual(Path(cmd_list[0]), zip_consumer.launcher(distribution.resolve().parent / "cli"))
                    self.assertEqual(cmd_list[cmd_list.index("--sdk-lock") + 1], str(good_lock.resolve()))
                    self.assertIn("--offline", cmd_list)
                    out_dir = Path(cmd_list[cmd_list.index("--out") + 1])
                    report_path = Path(cmd_list[cmd_list.index("--report") + 1])
                    (out_dir / "gradle" / "wrapper").mkdir(parents=True, exist_ok=True)
                    (out_dir / "gradle" / "wrapper" / "gradle-wrapper.jar").write_bytes(b"wrap")
                    (out_dir / "gradle" / "wrapper" / "gradle-wrapper.properties").write_text(
                        f"distributionSha256Sum={pins['gradleDistributionSha256']}\n",
                        encoding="utf-8",
                    )
                    (out_dir / ("gradlew.bat" if os.name == "nt" else "gradlew")).write_text("echo ok\n", encoding="utf-8")
                    report_path.write_text("**Total errors**: 0\n**Total skipped**: 0\n", encoding="utf-8")
                    return mock.Mock(returncode=0)
                if "verify_forge1192_rule_scope.py" in " ".join(cmd_list):
                    return mock.Mock(returncode=0)
                if "org.gradle.wrapper.GradleWrapperMain" in cmd_list:
                    captured_build.extend(cmd_list)
                    libs = Path(cwd) / "build" / "libs"
                    libs.mkdir(parents=True, exist_ok=True)
                    with zipfile.ZipFile(libs / "smoke1182-1.0.0.jar", "w") as zf:
                        zf.writestr("META-INF/mods.toml", 'modId="smoke1182"\n')
                        zf.writestr("com/example/smoke1182/SmokeMod.class", b"class")
                    return mock.Mock(returncode=0)
                raise AssertionError(f"Unexpected command: {cmd_list}")

            with (
                mock.patch.dict(os.environ, env, clear=True),
                mock.patch.object(zip_consumer, "prepared_lock") as mock_boot,
                mock.patch.object(smoke.subprocess, "run", side_effect=_fake_run),
            ):
                rc = smoke.main([
                    "--distribution", str(distribution),
                    "--route", smoke.ROUTE_ID,
                    "--work", str(root / "w-good"),
                    "--result", str(root / "w-good" / "result.json"),
                    "--sdk-lock", str(good_lock),
                    "--gradle-home", str(gradle_home),
                ])
            self.assertEqual(rc, 0)
            mock_boot.assert_not_called()
            self.assertIn("--offline", captured_build)
            proof = json.loads((root / "w-good" / "result.json").read_text(encoding="utf-8"))
            self.assertEqual(proof["sdkMode"], "explicit")
            self.assertEqual(proof["sdkLock"], sdk.sha256_file(good_lock))

    def test_sdk_scripts_contain_no_machine_specific_paths(self) -> None:
        repo_root = Path(__file__).resolve().parents[2]
        forbidden = ("S:\\", "C:\\", "D:\\", "E:\\", "/Users/", "/home/")
        for rel in (
            "scripts/prepare_forge1192_sdk.py",
            "backends/forge-1.18.2-to-forge-1.19.2/validation/smoke_runner.py",
            "scripts/forge1192_diagnostic_audit.py",
            "scripts/verify_forge1192_world.py",
            "scripts/run_forge1192_world.py",
            "scripts/release_scope.py",
            "docs/strict-forge1192.json",
            "docs/forge1192-world-validation.md",
        ):
            text = (repo_root / rel).read_text(encoding="utf-8")
            for token in forbidden:
                self.assertNotIn(token, text, f"Machine-specific path token {token!r} found in {rel}")
        test_text = (repo_root / "scripts/tests/test_forge1192_world.py").read_text(encoding="utf-8")
        self.assertNotIn("modporter-1182-to-1192-" + "work", test_text)


if __name__ == "__main__":
    unittest.main()
