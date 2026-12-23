"""Unit tests for Forge 1.20.1 fail-closed world verifier."""

from __future__ import annotations

import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from strict_artifacts import runtime_payload
from strict_runtime_diagnostics import FORGE_LOGS, forge_log_records
from forge1201_case_stage import verify_build_dir, verify_convert_dir
from run_forge1201_world import (
    BOOTSTRAP_MODULE_PREFIXES,
    _stage_dev_icons,
    _build_bootstrap_cmd,
    _resolve_bootstrap_spec,
)
from verify_forge1201_world import PNG_MAGIC, verify_run


def _make_valid_bundle(root: Path, client_only: bool = False) -> Path:
    prod_jar = root / "examplemod-1.0.0.jar"
    with zipfile.ZipFile(prod_jar, "w") as zf:
        zf.writestr("META-INF/mods.toml", "modId=\"examplemod\"\n")
        zf.writestr("com/example/ExampleMod.class", b"fake-class-bytes")
    prod_sha = hashlib.sha256(prod_jar.read_bytes()).hexdigest()
    prod_payload_sha = runtime_payload(prod_jar)

    shot = root / "client-screenshot.png"
    shot.write_bytes(PNG_MAGIC + (b"\x01\x02\x03\x04" * 40))

    srv_init = root / "server-initial-receipt.json"
    srv_init.write_text(json.dumps({
        "phase": "server-initial",
        "passed": True,
        "clientJoined": True,
        "clientOnlyTarget": client_only,
        "placedBlockCount": 0 if client_only else 2,
        "verifiedBlockEntityCount": 0 if client_only else 1,
        "verifiedItemCount": 0 if client_only else 2,
        "verifiedEntityCount": 0,
        "verifiedDimensionCount": 0,
        "targetModIds": ["examplemod"],
        "loadedTargetModIds": [] if client_only else ["examplemod"],
        "failures": [],
    }), encoding="utf-8")

    srv_reopen = root / "server-reopen-receipt.json"
    srv_reopen.write_text(json.dumps({
        "phase": "server-reopen",
        "passed": True,
        "placedBlockCount": 0 if client_only else 2,
        "verifiedBlockEntityCount": 0 if client_only else 1,
        "verifiedDimensionCount": 0,
        "failures": [],
    }), encoding="utf-8")

    cli_rec = root / "client-receipt.json"
    cli_rec.write_text(json.dumps({
        "phase": "client",
        "passed": True,
        "loadedTargetModIds": ["examplemod"],
        "screenshotWidth": 854,
        "screenshotHeight": 480,
        "screenshotDistinctPixels": 24,
        "inputActionsExecuted": 12,
        "failures": [],
    }), encoding="utf-8")

    iso_rec = root / "desktop-isolation.json"
    iso_rec.write_text(json.dumps({
        "active": True,
        "windowHintsApplied": True,
        "createWindowIntercepted": True,
    }), encoding="utf-8")

    for name in FORGE_LOGS.values():
        (root / name).write_text(f"[INFO] {name} Done loading\n", encoding="utf-8")

    (root / "run-manifest.json").write_text(json.dumps({
        "clientOnlyTarget": client_only,
        "productionJar": str(prod_jar),
        "targetJarSha256": prod_sha,
        "targetJarRuntimePayloadSha256": prod_payload_sha,
        "buildExit": 0,
        "serverInitialExit": 0,
        "clientExit": 0,
        "serverReopenExit": 0,
        "serverInitialReceipt": str(srv_init),
        "serverReopenReceipt": str(srv_reopen),
        "clientReceipt": str(cli_rec),
        "isolationReceipt": str(iso_rec),
        "screenshotPath": str(shot),
        **forge_log_records(root),
    }), encoding="utf-8")
    return root


class Forge1201WorldVerifierTest(unittest.TestCase):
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

    def test_resource_and_player_placement_failures_are_rejected(self) -> None:
        for msg in ("Couldn't parse element loot_tables:example:oak", "Failed to load function demo:clear",
                    "Failed to load model example:models/item/tool.json"):
            with self.subTest(msg=msg), tempfile.TemporaryDirectory() as td:
                run_dir = _make_valid_bundle(Path(td))
                (run_dir / "client.log").write_text(msg, encoding="utf-8")
                self.assertFalse(verify_run(run_dir)[0])
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            path = run_dir / "run-manifest.json"
            data = json.loads(path.read_bytes())
            data["playerPlacement"] = True
            path.write_text(json.dumps(data), encoding="utf-8")
            self.assertFalse(verify_run(run_dir)[0])

    def test_matching_mod_and_phase_required_on_both_sides(self) -> None:
        for filename, key, value in (
            ("client", "loadedTargetModIds", ["unrelated"]),
            ("server-initial", "loadedTargetModIds", ["unrelated"]),
            ("server-initial", "targetModIds", []),
            ("server-initial", "clientOnlyTarget", True),
            ("server-reopen", "phase", "server-initial"),
            ("client", "failures", ["load failed"]),
        ):
            with self.subTest(receipt=filename, key=key), tempfile.TemporaryDirectory() as td:
                run_dir = _make_valid_bundle(Path(td))
                path = run_dir / f"{filename}-receipt.json"
                data = json.loads(path.read_bytes())
                data[key] = value
                path.write_text(json.dumps(data), encoding="utf-8")
                self.assertFalse(verify_run(run_dir)[0])

    def test_server_reopen_must_have_fresh_game_log_and_no_warnings(self):
        with tempfile.TemporaryDirectory() as td:
            run = _make_valid_bundle(Path(td))
            log = run / "server-reopen-latest.log"
            log.write_bytes((run / "server-initial-latest.log").read_bytes())
            with self.assertRaisesRegex(ValueError, "Stale server log"):
                forge_log_records(run)
            log.write_text("[Server thread/WARN] [example/]: discarded recipe", encoding="utf8")
            self.assertIn("discarded recipe", str(verify_run(run)[1]))

    def test_game_only_warning_rejected_even_when_all_digests_match(self):
        with tempfile.TemporaryDirectory() as td:
            run = _make_valid_bundle(Path(td))
            log = run / "client-latest.log"
            log.write_text("[Render thread/WARN] [ModelBakery]: Unable to load model: example:missing", encoding="utf8")
            path = run / "run-manifest.json"
            receipt = json.loads(path.read_bytes())
            receipt["clientLatestLogSha256"] = hashlib.sha256(log.read_bytes()).hexdigest()
            path.write_text(json.dumps(receipt), encoding="utf8")
            ok, errors = verify_run(run)
            self.assertFalse(ok)
            self.assertTrue(any("example:missing" in error for error in errors), errors)
            log.unlink()
            self.assertFalse(verify_run(run)[0])

    def test_valid_bundle_passes(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            ok, errors = verify_run(run_dir)
            self.assertTrue(ok, errors)

    def test_client_only_bundle_passes_when_client_loads_target(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td), client_only=True)
            ok, errors = verify_run(run_dir)
            self.assertTrue(ok, errors)

    def test_tampered_jar_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            (run_dir / "examplemod-1.0.0.jar").write_bytes(b"tampered")
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("SHA-256 mismatch" in e for e in errors), errors)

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

    def test_resolve_bootstrap_spec_includes_mapping_zip_and_passes_cp(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            sdk_ws = Path(td)
            (sdk_ws / "build" / "classpath").mkdir(parents=True)
            cp_file = sdk_ws / "build" / "classpath" / "runServer_minecraftClasspath.txt"
            cp_file.write_text("", encoding="utf-8")
            mods_dir = sdk_ws / "mods"
            mods_dir.mkdir()
            runtime_cp = []
            for prefix in BOOTSTRAP_MODULE_PREFIXES:
                jar_path = mods_dir / f"{prefix}1.0.jar"
                jar_path.write_bytes(b"mod")
                runtime_cp.append(str(jar_path))
            mapping_zip = mods_dir / "mapping-1.20.1-mapping.zip"
            mapping_zip.write_bytes(b"map")
            runtime_cp.append(str(mapping_zip))
            (sdk_ws / "launch-spec.json").write_text(
                json.dumps({"runtimeClasspath": runtime_cp, "gradleUserHome": str(sdk_ws / "gh")}),
                encoding="utf-8",
            )

            spec = _resolve_bootstrap_spec(sdk_ws, is_client=False)
            self.assertEqual(spec["mappingZip"], str(mapping_zip))
            self.assertIn("asm-1.0.jar", spec["modulePath"])
            self.assertIn("asm-commons-1.0.jar", spec["modulePath"])
            for client_mode in (False, True):
                cmd, _ = _build_bootstrap_cmd("java", spec, is_client=client_mode, extra_jvm_args=[], game_dir=sdk_ws, probe_classes=sdk_ws)
                cp_idx = cmd.index("-cp")
                self.assertEqual(cmd[cp_idx + 1], str(mapping_zip))


if __name__ == "__main__":
    unittest.main()
