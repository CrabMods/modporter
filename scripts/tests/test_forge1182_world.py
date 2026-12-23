"""Unit tests for Forge 1.18.2 fail-closed world verifier."""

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
from forge1182_case_stage import verify_build_dir, verify_convert_dir
from run_forge1182_world import (
    BOOTSTRAP_MODULES,
    _stage_dev_icons,
    _build_bootstrap_cmd,
    _build_userdev_jar,
    _filter_jarjar_duplicates,
    _find_production_jar,
    _resolve_bootstrap_spec,
)
from verify_forge1182_rule_scope import reflection_regression_findings
from verify_forge1182_world import PNG_MAGIC, verify_run


def _make_valid_bundle(root: Path) -> Path:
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
        "placedBlockCount": 2,
        "verifiedBlockEntityCount": 1,
        "verifiedItemCount": 2,
        "verifiedEntityCount": 0,
        "verifiedDimensionCount": 0,
        "targetModIds": ["examplemod"],
        "loadedTargetModIds": ["examplemod"],
        "failures": [],
    }), encoding="utf-8")

    srv_reopen = root / "server-reopen-receipt.json"
    srv_reopen.write_text(json.dumps({
        "phase": "server-reopen",
        "passed": True,
        "placedBlockCount": 2,
        "verifiedBlockEntityCount": 1,
        "verifiedDimensionCount": 0,
        "failures": [],
    }), encoding="utf-8")

    cli_rec = root / "client-receipt.json"
    cli_rec.write_text(json.dumps({
        "phase": "client",
        "passed": True,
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


class Forge1182WorldVerifierTest(unittest.TestCase):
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

    def test_mixin_failure_in_log_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            (run_dir / "client.log").write_text("[ERROR] Mixin apply failed net.example.Mixins\n", encoding="utf-8")
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("Mixin apply failed" in e for e in errors), errors)

    def test_datapack_recipe_error_for_target_mod_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            (run_dir / "server-initial.log").write_text(
                "[Worker-Main/ERROR] [minecraft/RecipeManager]: Parsing error loading recipe examplemod:bad_recipe\n",
                encoding="utf-8",
            )
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("datapack error" in e for e in errors), errors)

    def test_missing_loot_types_and_command_serializers_block_acceptance(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run = _make_valid_bundle(Path(td))
            for event in ("[ne.mi.co.lo.LootModifierManager/]: Couldn't parse loot modifier examplemod:test",
                          "[minecraft/ArgumentTypes]: Could not serialize example",
                          "[minecraft/ArgumentTypes]: Could not deserialize minecraft:",
                          "java.util.ConcurrentModificationException"):
                (run / "server-initial.log").write_text("[Worker/ERROR] " + event + "\n", encoding="utf8")
                ok, errors = verify_run(run)
                self.assertFalse(ok, event)
                self.assertTrue(errors)

    def test_invalid_dist_fatal_still_blocks_after_successful_load(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            (run_dir / "server-initial.log").write_text(
                "[06:55:19] [modloading-worker-0/FATAL] [ne.mi.fm.lo.RuntimeDistCleaner/DISTXFORM]: "
                "Attempted to load class net/minecraft/client/multiplayer/ClientLevel for invalid dist DEDICATED_SERVER\n"
                "[06:55:25] [Server thread/INFO] [minecraft/DedicatedServer]: Done loading\n",
                encoding="utf-8",
            )
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertIn("FATAL", str(errors))

    def test_uncaught_invalid_dist_exception_still_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            (run_dir / "server-initial.log").write_text(
                "[06:55:19] [modloading-worker-0/FATAL] [ne.mi.fm.lo.RuntimeDistCleaner/DISTXFORM]: "
                "Attempted to load class net/minecraft/client/multiplayer/ClientLevel for invalid dist DEDICATED_SERVER\n"
                "java.lang.RuntimeException: Attempted to load class net/minecraft/client/multiplayer/ClientLevel for invalid dist DEDICATED_SERVER\n",
                encoding="utf-8",
            )
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("invalid dist" in e for e in errors), errors)

    def test_runtime_thread_invalid_dist_still_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            (run_dir / "server-initial.log").write_text(
                "[06:55:25] [Server thread/FATAL] [ne.mi.fm.lo.RuntimeDistCleaner/DISTXFORM]: "
                "Attempted to load class net/minecraft/client/Minecraft for invalid dist DEDICATED_SERVER\n",
                encoding="utf-8",
            )
            ok, errors = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("invalid dist" in e for e in errors), errors)

    def test_find_production_jar_skips_api_jar_and_prefers_mods_toml(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            proj = Path(td)
            libs = proj / "build" / "libs"
            libs.mkdir(parents=True)
            api_jar = libs / "sample-1.18.2-1.0-api.jar"
            main_jar = libs / "sample-1.18.2-1.0.jar"
            with zipfile.ZipFile(api_jar, "w") as zf:
                zf.writestr("com/example/api/Api.class", b"api")
            with zipfile.ZipFile(main_jar, "w") as zf:
                zf.writestr("META-INF/mods.toml", "modId=\"sample\"\n")
                zf.writestr("com/example/Main.class", b"main")
            self.assertEqual(_find_production_jar(proj), main_jar)

    def test_build_userdev_jar_preserves_bundled_deps_and_prefers_userdev_classes(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            proj = Path(td)
            cls = proj / "build" / "classes" / "java" / "main" / "com" / "example"
            cls.mkdir(parents=True)
            (cls / "Main.class").write_bytes(b"mojmap-main")
            res = proj / "build" / "resources" / "main" / "META-INF"
            res.mkdir(parents=True)
            (res / "mods.toml").write_text("modId=\"sample\"\n", encoding="utf-8")
            prod_jar = proj / "sample.jar"
            with zipfile.ZipFile(prod_jar, "w") as zf:
                zf.writestr("com/example/Main.class", b"srg-main")
                zf.writestr("com/bundled/Lib.class", b"bundled-lib")
                zf.writestr("META-INF/SIG.RSA", b"sig")
            out_jar = proj / "target-userdev.jar"
            _build_userdev_jar(proj, prod_jar, out_jar)
            with zipfile.ZipFile(out_jar, "r") as zf:
                self.assertEqual(zf.read("com/example/Main.class"), b"mojmap-main")
                self.assertEqual(zf.read("com/bundled/Lib.class"), b"bundled-lib")
                self.assertNotIn("META-INF/SIG.RSA", zf.namelist())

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
            mapping_zip = mods_dir / "mapping-1.18.2-mapping.zip"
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

            mapping_zip.unlink()
            with self.assertRaises(FileNotFoundError):
                _resolve_bootstrap_spec(sdk_ws, is_client=False)

    def test_filter_jarjar_duplicates_drops_embedded_mapped_duplicate(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            d = Path(td)
            host = d / "host-1.0_mapped_official_1.18.2.jar"
            with zipfile.ZipFile(host, "w") as zf:
                zf.writestr("META-INF/jarjar/Foo-1.0.jar", b"inner")
            dup = d / "Foo-1.0_mapped_official_1.18.2.jar"
            with zipfile.ZipFile(dup, "w") as zf:
                zf.writestr("foo/Bar.class", b"bar")
            other = d / "Baz-2.0_mapped_official_1.18.2.jar"
            with zipfile.ZipFile(other, "w") as zf:
                zf.writestr("baz/Qux.class", b"qux")
            kept = _filter_jarjar_duplicates([host, dup, other])
            self.assertEqual(kept, [host, other])

    def test_multi_module_distributions_jar_and_userdev_resolution(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            proj = Path(td)
            forge_mod = proj / "platforms" / "forge"
            dists = forge_mod / "build" / "distributions"
            dists.mkdir(parents=True)
            dist_jar = dists / "sample-forge-1.18.2.jar"
            with zipfile.ZipFile(dist_jar, "w") as zf:
                zf.writestr("META-INF/mods.toml", "modId=\"sample\"\n")
                zf.writestr("com/example/common/CommonHelper.class", b"common")
            cls = forge_mod / "build" / "classes" / "java" / "main" / "com" / "example" / "forge"
            cls.mkdir(parents=True)
            (cls / "ForgeEntry.class").write_bytes(b"forge")
            self.assertEqual(_find_production_jar(proj), dist_jar)
            out_jar = proj / "target-userdev.jar"
            _build_userdev_jar(proj, dist_jar, out_jar)
            with zipfile.ZipFile(out_jar, "r") as zf:
                self.assertEqual(zf.read("com/example/forge/ForgeEntry.class"), b"forge")
                self.assertEqual(zf.read("com/example/common/CommonHelper.class"), b"common")

    def test_reflection_regression_aligns_multi_module_upstream_root(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            upstream = root / "up"
            converted = root / "cvt"
            for base in (upstream, converted):
                base.mkdir(parents=True, exist_ok=True)
                (base / "settings.gradle").write_text("include 'common', 'platforms:forge'\n", encoding="utf-8")
                (base / "common" / "src" / "main" / "java" / "c").mkdir(parents=True)
                (base / "common" / "src" / "main" / "java" / "c" / "Helper.java").write_text(
                    "import java.lang.reflect.Constructor;\nclass Helper {}\n",
                    encoding="utf-8",
                )
                (base / "platforms" / "forge" / "src" / "main" / "java" / "f").mkdir(parents=True)
                (base / "platforms" / "forge" / "src" / "main" / "java" / "f" / "Mod.java").write_text(
                    "class Mod {}\n",
                    encoding="utf-8",
                )
            self.assertEqual(reflection_regression_findings(upstream / "platforms" / "forge", converted), [])
            (converted / "platforms" / "forge" / "src" / "main" / "java" / "f" / "Mod.java").write_text(
                "class Mod { Object o = Class.forName(\"x\"); }\n",
                encoding="utf-8",
            )
            violations = reflection_regression_findings(upstream / "platforms" / "forge", converted)
            self.assertTrue(violations, violations)


if __name__ == "__main__":
    unittest.main()
