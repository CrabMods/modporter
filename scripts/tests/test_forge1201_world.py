"""Unit tests for Forge 1.20.1 fail-closed world verifier."""

from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
import zipfile

SCRIPTS_DIR = Path(__file__).resolve().parent.parent
VERIFIER_SCRIPT = SCRIPTS_DIR / "verify_forge1201_world.py"
sys.path.insert(0, str(SCRIPTS_DIR))

from strict_artifacts import fingerprint, runtime_payload
from forge1201_case_stage import verify_build_dir, verify_convert_dir
from run_forge1201_world import (
    BOOTSTRAP_MODULE_PREFIXES,
    _stage_dev_icons,
    _build_bootstrap_cmd,
    _resolve_bootstrap_spec,
)
import verify_forge1201_world as verifier_mod
from verify_forge1201_world import (
    PNG_MAGIC,
    RUNTIME_WARNING_POLICY,
    main as verify_main,
    verify_run,
    verify_run_detailed,
)


def _sha256_file(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def _append_lifecycle_lines(text: str, lines: list[str]) -> str:
    if text and not text.endswith("\n"):
        text += "\n"
    return text + "\n".join(lines) + "\n"


def _make_valid_bundle(
    root: Path,
    client_only: bool = False,
    policy: str | None = RUNTIME_WARNING_POLICY,
    include_game_logs: bool = True,
    server_init_log: str = "[01:02:03] [main/INFO] [minecraft/Main]: Done loading\n",
    server_init_game_log: str | None = None,
    client_log: str = "[01:02:05] [Render thread/INFO] [minecraft/Minecraft]: Done loading\n",
    client_game_log: str | None = None,
    server_reopen_log: str = "[01:02:04] [main/INFO] [minecraft/Main]: Done loading\n",
    server_reopen_game_log: str | None = None,
    port: int = 42345,
) -> Path:
    root.mkdir(parents=True, exist_ok=True)
    prod_jar = root / "examplemod-1.0.0.jar"
    userdev_jar = root / "target-userdev.jar"
    with zipfile.ZipFile(prod_jar, "w") as zf:
        zf.writestr("META-INF/mods.toml", '[[mods]]\nmodId="examplemod"\n')
        zf.writestr("com/example/ExampleMod.class", b"\xca\xfe\xba\xbe\x00\x00\x00\x3dsrg-class-bytes")
    with zipfile.ZipFile(userdev_jar, "w") as zf:
        zf.writestr("META-INF/mods.toml", '[[mods]]\nmodId="examplemod"\n')
        zf.writestr("com/example/ExampleMod.class", b"\xca\xfe\xba\xbe\x00\x00\x00\x3dofficial-class-bytes")
    for side in (("client",) if client_only else ("server", "client")):
        s_mods = root / "runtime" / side / "mods"
        s_mods.mkdir(parents=True, exist_ok=True)
        (s_mods / "target-userdev.jar").write_bytes(userdev_jar.read_bytes())
    if client_only:
        (root / "runtime" / "server" / "mods").mkdir(parents=True, exist_ok=True)

    prod_sha = hashlib.sha256(prod_jar.read_bytes()).hexdigest()
    prod_payload_sha = runtime_payload(prod_jar)
    ud_sha = hashlib.sha256(userdev_jar.read_bytes()).hexdigest()
    ud_payload_sha = runtime_payload(userdev_jar)

    shot = root / "client-screenshot.png"
    shot.write_bytes(PNG_MAGIC + (b"\x01\x02\x03\x04" * 40))

    blk_cnt = 0 if client_only else 2
    be_cnt = 0 if client_only else 1
    item_cnt = 0 if client_only else 2
    srv_init = root / "server-initial-receipt.json"
    srv_init.write_text(json.dumps({
        "phase": "server-initial",
        "passed": True,
        "clientJoined": True,
        "clientOnlyTarget": client_only,
        "placedBlockCount": blk_cnt,
        "verifiedBlockEntityCount": be_cnt,
        "verifiedItemCount": item_cnt,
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
        "clientOnlyTarget": client_only,
        "targetModIds": ["examplemod"],
        "placedBlockCount": blk_cnt,
        "verifiedBlockEntityCount": be_cnt,
        "verifiedDimensionCount": 0,
        "failures": [],
    }), encoding="utf-8")

    cli_rec = root / "client-receipt.json"
    cli_rec.write_text(json.dumps({
        "phase": "client",
        "passed": True,
        "loadedTargetModIds": ["examplemod"],
        "checkedBlockCount": blk_cnt,
        "checkedItemCount": item_cnt,
        "checkedEntityCount": 0,
        "screenshotWidth": 854,
        "screenshotHeight": 480,
        "screenshotDistinctPixels": 24,
        "inputActionsExecuted": 6 * item_cnt,
        "failures": [],
    }), encoding="utf-8")

    iso_rec = root / "desktop-isolation.json"
    iso_rec.write_text(json.dumps({
        "active": True,
        "windowHintsApplied": True,
        "createWindowIntercepted": True,
    }), encoding="utf-8")

    (root / "placed-state.json").write_text(json.dumps({
        "placedBlocks": [{"id": f"examplemod:blk_{i}", "x": 100 + i * 4, "y": 121, "z": 100, "entityBlock": (i == 0)} for i in range(blk_cnt)],
        "items": [f"examplemod:item_{i}" for i in range(item_cnt)],
        "entities": [],
        "dimensions": [],
    }), encoding="utf-8")

    s1_tail = [
        "[01:02:03] [Server thread/INFO] [minecraft/DedicatedServer]: Starting minecraft server version 1.20.1",
        f"[01:02:03] [Server thread/INFO] [minecraft/DedicatedServer]: Starting Minecraft server on 127.0.0.1:{port}",
        "[01:02:03] [Server thread/INFO] [minecraft/MinecraftServer]: ModPorterProbe joined the game",
        "[01:02:03] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server",
    ]
    c_tail = [
        "[01:02:05] [Render thread/INFO] [minecraft/Minecraft]: Setting user: ModPorterProbe",
        f"[01:02:05] [Render thread/INFO] [minecraft/ConnectScreen]: Connecting to 127.0.0.1, {port}",
    ]
    s2_tail = [
        "[01:02:04] [Server thread/INFO] [minecraft/DedicatedServer]: Starting minecraft server version 1.20.1",
        f"[01:02:04] [Server thread/INFO] [minecraft/DedicatedServer]: Starting Minecraft server on 127.0.0.1:{port}",
        "[01:02:04] [Server thread/INFO] [minecraft/DedicatedServer]: Done (1.0s)! For help, type \"help\"",
        "[01:02:04] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server",
    ]

    s_init = root / "server-initial.log"
    cli = root / "client.log"
    s_reopen = root / "server-reopen.log"
    s_init.write_text(_append_lifecycle_lines(server_init_log, s1_tail), encoding="utf-8")
    cli.write_text(_append_lifecycle_lines(client_log, c_tail), encoding="utf-8")
    s_reopen.write_text(_append_lifecycle_lines(server_reopen_log, s2_tail), encoding="utf-8")

    sg_init = root / "server-initial-game.log"
    cg = root / "client-game.log"
    sg_reopen = root / "server-reopen-game.log"
    sg_init.write_text(_append_lifecycle_lines(server_init_log if server_init_game_log is None else server_init_game_log, s1_tail), encoding="utf-8")
    cg.write_text(_append_lifecycle_lines(client_log if client_game_log is None else client_game_log, c_tail), encoding="utf-8")
    sg_reopen.write_text(_append_lifecycle_lines(server_reopen_log if server_reopen_game_log is None else server_reopen_game_log, s2_tail), encoding="utf-8")

    rkey = fingerprint({
        "format": "modporter.native-payload.v1",
        "route": "forge-1.19.2-to-forge-1.20.1",
        "case": "examplemod",
        "candidate": prod_payload_sha,
        "dependencies": [],
        "environment": "forge-1.20.1-47.4.0-jdk17",
        "scenario": "paired-silent-world-v1",
    })
    manifest = {
        "clientOnlyTarget": client_only,
        "port": port,
        "productionJar": str(prod_jar),
        "targetJarSha256": prod_sha,
        "targetJarRuntimePayloadSha256": prod_payload_sha,
        "targetUserdevJar": str(userdev_jar),
        "targetUserdevJarSha256": ud_sha,
        "targetUserdevJarRuntimePayloadSha256": ud_payload_sha,
        "runtimeKey": rkey,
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
        "serverInitialLog": str(s_init),
        "serverInitialLogSha256": _sha256_file(s_init),
        "clientLog": str(cli),
        "clientLogSha256": _sha256_file(cli),
        "serverReopenLog": str(s_reopen),
        "serverReopenLogSha256": _sha256_file(s_reopen),
    }
    if policy is not None:
        manifest["runtimeWarningPolicy"] = policy
    if include_game_logs:
        manifest.update({
            "serverInitialGameLog": str(sg_init),
            "serverInitialGameLogSha256": _sha256_file(sg_init),
            "clientGameLog": str(cg),
            "clientGameLogSha256": _sha256_file(cg),
            "serverReopenGameLog": str(sg_reopen),
            "serverReopenGameLogSha256": _sha256_file(sg_reopen),
        })
    (root / "run-manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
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
                run_dir = _make_valid_bundle(Path(td), client_log=msg + "\n")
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

    def test_reopen_must_have_fresh_game_log(self):
        with tempfile.TemporaryDirectory() as td:
            run = _make_valid_bundle(Path(td))
            path = run / "run-manifest.json"
            manifest = json.loads(path.read_bytes())
            log = run / "server-reopen-game.log"
            log.write_bytes((run / "server-initial-game.log").read_bytes())
            manifest["serverReopenGameLogSha256"] = _sha256_file(log)
            path.write_text(json.dumps(manifest), encoding="utf8")
            self.assertIn("Stale log after reopening", str(verify_run(run)[1]))

    def test_game_only_warning_rejected_even_when_all_digests_match(self):
        with tempfile.TemporaryDirectory() as td:
            run = _make_valid_bundle(Path(td))
            log = run / "client-game.log"
            with log.open("a", encoding="utf8") as output:
                output.write("[Render thread/WARN] [ModelBakery]: Unable to load model: example:missing\n")
            path = run / "run-manifest.json"
            manifest = json.loads(path.read_bytes())
            manifest["clientGameLogSha256"] = _sha256_file(log)
            path.write_text(json.dumps(manifest), encoding="utf8")
            self.assertIn("example:missing", str(verify_run(run)[1]))
            log.unlink()
            self.assertFalse(verify_run(run)[0])

    def test_valid_bundle_passes(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td))
            ok, errors, audit = verify_run_detailed(run_dir)
            self.assertTrue(ok, errors)
            self.assertEqual(audit["runtimeWarningPolicy"], RUNTIME_WARNING_POLICY)

    def test_stale_pre_policy_and_missing_game_logs_fail(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td), policy=None)
            ok, errs = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("runtimeWarningPolicy" in e for e in errs), errs)
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td), include_game_logs=False)
            ok, errs = verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("clientGameLog" in e for e in errs), errs)

    def test_game_log_only_missing_texture_and_unknown_warn_block(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            bad = "[01:02:05] [Worker-Main-1/WARN] [net.minecraft.client.resources.model.ModelManager/]: Missing textures in model demo:wheel#inventory:\n"
            run_dir = _make_valid_bundle(Path(td), client_game_log=bad)
            ok, errs, audit = verify_run_detailed(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any(f["log"] == "game" for f in audit["findings"]), audit["findings"])
            self.assertTrue(any("game-log-only" in e for e in errs), errs)

    def test_exact_vanilla_overload_passes_and_tampered_fails(self) -> None:
        ok_console = "[01:02:03] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2093ms or 41 ticks behind\n"
        ok_game = "[23Dec2026 01:02:03.123] [Server thread/WARN] [net.minecraft.server.MinecraftServer/]: Can't keep up! Is the server overloaded? Running 2093ms or 41 ticks behind\n"
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td), server_init_log=ok_console, server_init_game_log=ok_game)
            ok, errs, audit = verify_run_detailed(run_dir)
            self.assertTrue(ok, errs)
            self.assertEqual(
                [(c["log"], c["conditionId"]) for c in audit["allowedConditions"]],
                [("console", "vanilla-server-overload"), ("game", "vanilla-server-overload")],
            )

        bad = "[01:02:03] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Running 2093ms behind\n"
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td), server_init_log=bad, server_init_game_log=bad)
            ok, errs = verify_run(run_dir)
            self.assertFalse(ok, errs)

    def test_dist_fatal_no_longer_silently_ignored(self) -> None:
        line = "[01:02:03] [modloading-worker-0/FATAL] [ne.mi.fm.lo.RuntimeDistCleaner/DISTXFORM]: Attempted to load class net/minecraft/client/Minecraft for invalid dist DEDICATED_SERVER\n"
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_valid_bundle(Path(td), server_init_log=line, server_init_game_log=line)
            ok, errs = verify_run(run_dir)
            self.assertFalse(ok, errs)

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

    def _build_vanilla_fixture(self, root: Path, *, client_console: str, client_game: str, with_control: bool = True):
        fg = root / "caches" / "forge_gradle"
        assets_dir = fg / "assets"
        sounds_bytes = json.dumps({"entity.cod.ambient": {"sounds": []}}).encode("utf-8")
        sounds_sha1 = hashlib.sha1(sounds_bytes).hexdigest()
        sounds_sha256 = hashlib.sha256(sounds_bytes).hexdigest()
        obj_path = assets_dir / "objects" / sounds_sha1[:2] / sounds_sha1
        obj_path.parent.mkdir(parents=True, exist_ok=True)
        obj_path.write_bytes(sounds_bytes)

        idx_bytes = json.dumps({"objects": {"minecraft/sounds.json": {"hash": sounds_sha1}}}).encode("utf-8")
        idx_sha256 = hashlib.sha256(idx_bytes).hexdigest()
        idx_path = assets_dir / "indexes" / "5.json"
        idx_path.parent.mkdir(parents=True, exist_ok=True)
        idx_path.write_bytes(idx_bytes)

        shader_contents = {
            "assets/minecraft/shaders/core/rendertype_entity_translucent_emissive.json": b'{"vertex":"test"}',
            "assets/minecraft/shaders/core/rendertype_entity_translucent_emissive.vsh": b"void main() {}",
            "assets/minecraft/shaders/core/rendertype_entity_translucent_emissive.fsh": b"void main() {}",
        }
        shader_hashes = {k: hashlib.sha256(v).hexdigest() for k, v in shader_contents.items()}
        client_jar = fg / "minecraft_repo" / "versions" / "1.20.1" / "client.jar"
        client_jar.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(client_jar, "w") as zf:
            for entry, data in shader_contents.items():
                zf.writestr(entry, data)
        jar_sha256 = _sha256_file(client_jar)

        run_dir = _make_valid_bundle(root / "run", client_log=client_console, client_game_log=client_game)
        mp = run_dir / "run-manifest.json"
        m = json.loads(mp.read_text(encoding="utf-8"))
        m["assetsDir"] = str(assets_dir)
        m["assetIndex"] = "5"
        mp.write_text(json.dumps(m), encoding="utf-8")

        ctrl_dir = None
        if with_control:
            ctrl_c = (
                "[01:02:05] [Render thread/WARN] [minecraft/SoundEngine]: Missing sound for event: minecraft:item.goat_horn.play\n"
                "[01:02:05] [Render thread/WARN] [minecraft/SoundEngine]: Missing sound for event: minecraft:entity.goat.screaming.horn_break\n"
                "[01:02:05] [Render thread/WARN] [minecraft/ShaderInstance]: Shader rendertype_entity_translucent_emissive could not find sampler named Sampler2 in the specified shader program.\n"
            )
            ctrl_g = (
                "[23Dec2026 01:02:05.100] [Render thread/WARN] [net.minecraft.client.sounds.SoundEngine/]: Missing sound for event: minecraft:item.goat_horn.play\n"
                "[23Dec2026 01:02:05.101] [Render thread/WARN] [net.minecraft.client.sounds.SoundEngine/]: Missing sound for event: minecraft:entity.goat.screaming.horn_break\n"
                "[23Dec2026 01:02:05.102] [Render thread/WARN] [net.minecraft.client.renderer.ShaderInstance/]: Shader rendertype_entity_translucent_emissive could not find sampler named Sampler2 in the specified shader program.\n"
            )
            ctrl_dir = _make_valid_bundle(root / "vanilla-ctrl", client_log=ctrl_c, client_game_log=ctrl_g)
            cmp = ctrl_dir / "run-manifest.json"
            cm = json.loads(cmp.read_text(encoding="utf-8"))
            (ctrl_dir / "target-userdev.jar").unlink()
            for s in ("server", "client"):
                (ctrl_dir / "runtime" / s / "mods" / "target-userdev.jar").unlink()
            cm.update({
                "vanillaControl": True,
                "productionJar": None,
                "targetJarSha256": None,
                "targetJarRuntimePayloadSha256": None,
                "targetUserdevJar": None,
                "targetUserdevJarSha256": None,
                "targetUserdevJarRuntimePayloadSha256": None,
                "runtimeKey": None,
                "modporterJar": None,
                "modporterJarSha256": None,
                "extraModPayloads": [],
                "assetsDir": str(assets_dir),
                "assetIndex": "5",
            })
            cmp.write_text(json.dumps(cm), encoding="utf-8")
            for rk in ("serverInitialReceipt", "clientReceipt"):
                rp = Path(cm[rk])
                ro = json.loads(rp.read_text(encoding="utf-8"))
                ro["loadedTargetModIds"] = []
                rp.write_text(json.dumps(ro), encoding="utf-8")

        patches = dict(
            PINNED_ASSET_INDEX_SIZE=len(idx_bytes),
            PINNED_ASSET_INDEX_SHA256=idx_sha256,
            PINNED_SOUNDS_OBJECT_SHA1=sounds_sha1,
            PINNED_SOUNDS_SIZE=len(sounds_bytes),
            PINNED_SOUNDS_SHA256=sounds_sha256,
            PINNED_EMISSIVE_SHADER_JARS={"client.jar": jar_sha256, "client-extra.jar": "0" * 64},
            PINNED_EMISSIVE_SHADER_FILES=shader_hashes,
        )
        return run_dir, ctrl_dir, patches

    def test_vanilla_resource_defects_separate_cleanly_and_reject_violations(self) -> None:
        cli_c = (
            "[01:02:05] [Render thread/WARN] [minecraft/SoundEngine]: Missing sound for event: minecraft:item.goat_horn.play\n"
            "[01:02:05] [Render thread/WARN] [minecraft/SoundEngine]: Missing sound for event: minecraft:entity.goat.screaming.horn_break\n"
            "[01:02:05] [Render thread/WARN] [minecraft/ShaderInstance]: Shader rendertype_entity_translucent_emissive could not find sampler named Sampler2 in the specified shader program.\n"
        )
        cli_g = (
            "[23Dec2026 01:02:05.100] [Render thread/WARN] [net.minecraft.client.sounds.SoundEngine/]: Missing sound for event: minecraft:item.goat_horn.play\n"
            "[23Dec2026 01:02:05.101] [Render thread/WARN] [net.minecraft.client.sounds.SoundEngine/]: Missing sound for event: minecraft:entity.goat.screaming.horn_break\n"
            "[23Dec2026 01:02:05.102] [Render thread/WARN] [net.minecraft.client.renderer.ShaderInstance/]: Shader rendertype_entity_translucent_emissive could not find sampler named Sampler2 in the specified shader program.\n"
        )
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            run_dir, ctrl_dir, patches = self._build_vanilla_fixture(root, client_console=cli_c, client_game=cli_g, with_control=True)
            with mock.patch.multiple(verifier_mod, **patches):
                out_json = root / "audit.json"
                self.assertEqual(verify_main(["--run-dir", str(run_dir), "--vanilla-control-run", str(ctrl_dir), "--json-out", str(out_json)]), 0)
                audit = json.loads(out_json.read_text(encoding="utf-8"))
                self.assertTrue(audit["passed"])
                self.assertEqual(audit["findingCount"], 0)
                self.assertEqual(audit["environmentNotices"], [])
                self.assertEqual(len(audit["preexistingVanillaConditions"]), 6)

                self.assertEqual(verify_main(["--run-dir", str(run_dir), "--json-out", str(root / "audit-noctrl.json")]), 0)

                cm_path = ctrl_dir / "run-manifest.json"
                cm = json.loads(cm_path.read_text(encoding="utf-8"))
                cm["vanillaControl"] = False
                cm_path.write_text(json.dumps(cm), encoding="utf-8")
                self.assertEqual(verify_main(["--run-dir", str(run_dir), "--vanilla-control-run", str(ctrl_dir)]), 1)

                mods_dir = run_dir / "runtime" / "client" / "mods"
                mods_dir.mkdir(parents=True, exist_ok=True)
                with zipfile.ZipFile(mods_dir / "override.jar", "w") as zf:
                    zf.writestr("assets/minecraft/sounds.json", json.dumps({"item.goat_horn.play": {"sounds": ["x"]}}))
                    zf.writestr("assets/minecraft/shaders/core/rendertype_entity_translucent_emissive.fsh", b"override")
                out_ov = root / "audit-ov.json"
                self.assertEqual(verify_main(["--run-dir", str(run_dir), "--json-out", str(out_ov)]), 1)
                audit_ov = json.loads(out_ov.read_text(encoding="utf-8"))
                self.assertEqual(len(audit_ov["preexistingVanillaConditions"]), 2)
                self.assertEqual(audit_ov["findingCount"], 4)

        bad_cases = (
            ("double-count", cli_c + cli_c.splitlines()[0] + "\n", cli_g + cli_g.splitlines()[0] + "\n"),
            ("mismatch-count", cli_c + cli_c.splitlines()[0] + "\n", cli_g),
            ("game-log-only", "[01:02:05] [Render thread/INFO] [minecraft/Minecraft]: ok\n", cli_g.splitlines()[0] + "\n"),
            ("spoofed-logger", "[01:02:05] [Render thread/WARN] [com.evil.SoundEngine/]: Missing sound for event: minecraft:item.goat_horn.play\n",
             "[23Dec2026 01:02:05.100] [Render thread/WARN] [com.evil.SoundEngine/]: Missing sound for event: minecraft:item.goat_horn.play\n"),
        )
        for label, bc, bg in bad_cases:
            with self.subTest(case=label), tempfile.TemporaryDirectory() as td:
                root = Path(td)
                run_dir, ctrl_dir, patches = self._build_vanilla_fixture(root, client_console=bc, client_game=bg, with_control=True)
                with mock.patch.multiple(verifier_mod, **patches):
                    self.assertEqual(verify_main(["--run-dir", str(run_dir), "--vanilla-control-run", str(ctrl_dir)]), 1)

    def test_cli_subprocess_positive_and_negative_controls(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            ok_console = "[01:02:03] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2093ms or 41 ticks behind\n"
            ok_game = "[23Dec2026 01:02:03.123] [Server thread/WARN] [net.minecraft.server.MinecraftServer/]: Can't keep up! Is the server overloaded? Running 2093ms or 41 ticks behind\n"
            pos_dir = _make_valid_bundle(root / "pos", server_init_log=ok_console, server_init_game_log=ok_game)
            pos_out = root / "pos.json"
            pos_proc = subprocess.run(
                [sys.executable, "-B", str(VERIFIER_SCRIPT), "--run-dir", str(pos_dir), "--json-out", str(pos_out)],
                capture_output=True, text=True,
            )
            self.assertEqual(pos_proc.returncode, 0, pos_proc.stderr)
            pos_audit = json.loads(pos_out.read_text(encoding="utf-8"))
            self.assertTrue(pos_audit["passed"])
            self.assertEqual(pos_audit["findingCount"], 0)
            self.assertEqual(
                [(c["log"], c["conditionId"]) for c in pos_audit["environmentNotices"]],
                [("console", "vanilla-server-overload"), ("game", "vanilla-server-overload")],
            )

            cli_c = (
                "[01:02:05] [Render thread/WARN] [minecraft/SoundEngine]: Missing sound for event: minecraft:item.goat_horn.play\n"
                "[01:02:05] [Render thread/WARN] [minecraft/SoundEngine]: Missing sound for event: minecraft:entity.goat.screaming.horn_break\n"
                "[01:02:05] [Render thread/WARN] [minecraft/ShaderInstance]: Shader rendertype_entity_translucent_emissive could not find sampler named Sampler2 in the specified shader program.\n"
            )
            cli_g = (
                "[23Dec2026 01:02:05.100] [Render thread/WARN] [net.minecraft.client.sounds.SoundEngine/]: Missing sound for event: minecraft:item.goat_horn.play\n"
                "[23Dec2026 01:02:05.101] [Render thread/WARN] [net.minecraft.client.sounds.SoundEngine/]: Missing sound for event: minecraft:entity.goat.screaming.horn_break\n"
                "[23Dec2026 01:02:05.102] [Render thread/WARN] [net.minecraft.client.renderer.ShaderInstance/]: Shader rendertype_entity_translucent_emissive could not find sampler named Sampler2 in the specified shader program.\n"
            )
            van_dir = _make_valid_bundle(root / "vanilla", client_log=cli_c, client_game_log=cli_g)
            van_out = root / "vanilla.json"
            van_proc = subprocess.run(
                [sys.executable, "-B", str(VERIFIER_SCRIPT), "--run-dir", str(van_dir), "--json-out", str(van_out)],
                capture_output=True, text=True,
            )
            self.assertEqual(van_proc.returncode, 1)
            van_audit = json.loads(van_out.read_text(encoding="utf-8"))
            self.assertFalse(van_audit["passed"])
            self.assertEqual(van_audit["findingCount"], 6)
            self.assertEqual(van_audit["preexistingVanillaConditions"], [])

            neg_cases = [
                ("tampered-overload", dict(
                    server_init_log="[01:02:03] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2093ms or 41 ticks behind extra\n",
                )),
                ("game-log-only-model", dict(
                    client_game_log="[23Dec2026 01:02:05.100] [Worker-Main-1/WARN] [net.minecraft.client.resources.model.ModelBakery/]: Unable to load model: 'examplemod:missing#inventory'\n",
                )),
                ("game-log-only-bare-error-repro", dict(
                    client_game_log="[01:02:05] [Render thread/INFO] [minecraft/Minecraft]: ok\n[ERROR] Missing model example:orb\n",
                )),
                ("console-only-bare-error-repro", dict(
                    client_log="[01:02:05] [Render thread/INFO] [minecraft/Minecraft]: ok\n[ERROR] Missing model example:orb\n",
                    client_game_log="[01:02:05] [Render thread/INFO] [minecraft/Minecraft]: ok\n",
                )),
                ("game-log-only-severe", dict(
                    client_game_log="[SEVERE] Failed loading example:qux\n",
                )),
                ("console-only-fatal", dict(
                    client_log="[FATAL] Missing registration example:baz\n",
                    client_game_log="[01:02:05] [Render thread/INFO] [minecraft/Minecraft]: ok\n",
                )),
                ("game-log-only-bare-warn", dict(
                    client_game_log="[WARN] Missing texture example:foo\n",
                )),
                ("console-only-nonstd-prefix", dict(
                    client_log="SLF4J: WARN Multiple bindings\n",
                    client_game_log="[01:02:05] [Render thread/INFO] [minecraft/Minecraft]: ok\n",
                )),
                ("legacy-policy", dict(policy="legacy-v1")),
                ("missing-policy", dict(policy=None)),
                ("tightened-cfg-header", dict(
                    server_init_log=(
                        "[01:02:03] [Server thread/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Configuration file .\\config\\demo.toml is not correct. Correcting\n"
                        "[01:02:03] [Server thread/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Incorrect key a.b was corrected from null to its default, 1.\n"
                        "[01:02:03] [Server thread/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Failed to save config file\n"
                    ),
                )),
            ]
            for name, kwargs in neg_cases:
                with self.subTest(neg=name):
                    nd = _make_valid_bundle(root / name, **kwargs)
                    nout = root / f"{name}.json"
                    nproc = subprocess.run(
                        [sys.executable, "-B", str(VERIFIER_SCRIPT), "--run-dir", str(nd), "--json-out", str(nout)],
                        capture_output=True, text=True,
                    )
                    self.assertEqual(nproc.returncode, 1, f"{name} unexpectedly passed")
                    self.assertFalse(json.loads(nout.read_text(encoding="utf-8"))["passed"])

    def test_independent_severity_blocks_missing_thread_logger_and_nonstandard_prefixes(self) -> None:
        info_line = "[01:02:05] [Render thread/INFO] [minecraft/Minecraft]: ok\n"
        with tempfile.TemporaryDirectory() as td:
            root = _make_valid_bundle(
                Path(td),
                client_log=info_line,
                client_game_log=info_line + "[ERROR] Missing model example:orb\n",
            )
            ok, errs, audit = verify_run_detailed(root)
            self.assertFalse(ok, errs)
            self.assertFalse(audit["passed"])
            self.assertEqual(audit["findingCount"], 1)
            self.assertEqual(audit["findings"][0]["logKey"], "clientGameLog")
            self.assertEqual(audit["findings"][0]["line"], 2)
            self.assertEqual(audit["findings"][0]["severity"], "fatal")

        bad_lines = (
            ("[WARN] Missing texture example:foo", "warning"),
            ("[WARNING] Deprecated recipe example:bar", "warning"),
            ("[ERROR] Missing model example:orb", "fatal"),
            ("[FATAL] Missing registration example:baz", "fatal"),
            ("[SEVERE] Failed loading example:qux", "fatal"),
            ("[01:02:05] [ERROR] Missing model example:orb", "fatal"),
            ("[01:02:05] [main/SEVERE] Broken dimension", "fatal"),
            ("[01:02:05] [main/WARNING] Broken loot", "warning"),
            ("ERROR: Missing model example:orb", "fatal"),
            ("FATAL Broken registry", "fatal"),
            ("SEVERE: Broken world", "fatal"),
            ("WARNING: Missing sound", "warning"),
            ("WARN: Missing tag", "warning"),
            ("SLF4J: WARN Multiple bindings", "warning"),
            ("LWJGL: ERROR Failed init", "fatal"),
            ("\x1b[31m[ERROR] ANSI colored failure\x1b[0m", "fatal"),
            ("2026-12-23 19:20:20,477 main WARN Unexpected Log4j status warning", "warning"),
            ("2026-12-23 19:20:20,477 main ERROR Advanced terminal features are not available in this environment", "fatal"),
            ("2026-12-23 19:20:20,477 main WARN Advanced terminal features are not available in this environment extra", "warning"),
        )
        for bad_line, exp_sev in bad_lines:
            for mode in ("console-only", "game-log-only"):
                with self.subTest(line=bad_line, mode=mode), tempfile.TemporaryDirectory() as td:
                    if mode == "console-only":
                        root = _make_valid_bundle(Path(td), client_log=info_line + bad_line + "\n", client_game_log=info_line)
                    else:
                        root = _make_valid_bundle(Path(td), client_log=info_line, client_game_log=info_line + bad_line + "\n")
                    ok, errs, audit = verify_run_detailed(root)
                    self.assertFalse(ok, f"Expected failure for {mode}: {bad_line!r}")
                    self.assertEqual(audit["findingCount"], 1, errs)
                    self.assertEqual(audit["findings"][0]["severity"], exp_sev, audit["findings"])
                    self.assertEqual(audit["findings"][0]["log"], "console" if mode == "console-only" else "game")

        non_tty = "2026-12-23 19:20:20,477 main WARN Advanced terminal features are not available in this environment\n"
        with tempfile.TemporaryDirectory() as td:
            root = _make_valid_bundle(Path(td), server_init_log=non_tty + info_line, server_init_game_log=info_line)
            ok, errs, audit = verify_run_detailed(root)
            self.assertTrue(ok, errs)
            self.assertEqual([c["conditionId"] for c in audit["allowedConditions"]], ["log4j-non-tty-terminal-notice"])

        with tempfile.TemporaryDirectory() as td:
            root = _make_valid_bundle(Path(td), client_log=info_line, client_game_log=non_tty + info_line)
            ok, errs, audit = verify_run_detailed(root)
            self.assertFalse(ok, errs)
            self.assertEqual(audit["findingCount"], 1)
            self.assertEqual(audit["findings"][0]["logKey"], "clientGameLog")

    def test_dependency_control_positive_and_negative(self) -> None:
        dep_c = "[01:02:05] [Render thread/WARN] [me.je.li.pl.va.in.ItemStackListFactory/]: Item Group has no display items. Operator Utilities\n"
        dep_g = "[24Dec2026 01:02:05.100] [Render thread/WARN] [mezz.jei.library.plugins.vanilla.ingredients.ItemStackListFactory/]: Item Group has no display items. Operator Utilities\n"

        def write_dep_jar(path: Path, mod_id: str = "depmod", extra_bytes: bytes = b"dep-cls") -> tuple[str, str]:
            path.parent.mkdir(parents=True, exist_ok=True)
            with zipfile.ZipFile(path, "w") as zf:
                zf.writestr("META-INF/mods.toml", f'modLoader="javafml"\nloaderVersion="[47,)"\n[[mods]]\nmodId="{mod_id}"\n')
                zf.writestr("com/dep/Dep.class", extra_bytes)
            return _sha256_file(path), runtime_payload(path)

        def make_dep_ctrl(
            ctrl_dir: Path,
            *,
            client_log: str = dep_c,
            client_game_log: str = dep_g,
            prod_jar: str | None = None,
            dep_mod_id: str = "depmod",
            loaded_ids: list[str] | None = None,
            vanilla_flag: bool = False,
            extra_server_jar: bool = False,
        ) -> tuple[Path, dict]:
            _make_valid_bundle(ctrl_dir, client_log=client_log, client_game_log=client_game_log)
            (ctrl_dir / "target-userdev.jar").unlink()
            for s in ("server", "client"):
                (ctrl_dir / "runtime" / s / "mods" / "target-userdev.jar").unlink()
            srv_jar = ctrl_dir / "runtime" / "server" / "mods" / "dep.jar"
            cli_jar = ctrl_dir / "runtime" / "client" / "mods" / "dep.jar"
            dep_sha, dep_rps = write_dep_jar(srv_jar, mod_id=dep_mod_id)
            write_dep_jar(cli_jar, mod_id=dep_mod_id)
            if extra_server_jar:
                write_dep_jar(ctrl_dir / "runtime" / "server" / "mods" / "sneaky.jar", mod_id="sneaky", extra_bytes=b"s")
            ids = ["depmod"] if loaded_ids is None else loaded_ids
            for fname in ("server-initial-receipt.json", "client-receipt.json"):
                rp = ctrl_dir / fname
                rd = json.loads(rp.read_text(encoding="utf-8"))
                rd["loadedTargetModIds"] = list(ids)
                rp.write_text(json.dumps(rd), encoding="utf-8")
            entry = {"name": "dep.jar", "sha256": dep_sha, "runtimePayloadSha256": dep_rps}
            mp = ctrl_dir / "run-manifest.json"
            m = json.loads(mp.read_text(encoding="utf-8"))
            m["productionJar"] = prod_jar
            m["modporterJar"] = None
            m["modporterJarSha256"] = None
            m["vanillaControl"] = vanilla_flag
            m["assetIndex"] = verifier_mod.PINNED_ASSET_INDEX
            m["extraModPayloads"] = [entry]
            mp.write_text(json.dumps(m), encoding="utf-8")
            return ctrl_dir, entry

        def attach_dep(run_dir: Path, entry: dict, ctrl_dir: Path | None = None) -> None:
            if ctrl_dir is not None:
                for s in ("server", "client"):
                    src_d = ctrl_dir / "runtime" / s / "mods" / entry["name"]
                    if src_d.is_file():
                        (run_dir / "runtime" / s / "mods" / entry["name"]).write_bytes(src_d.read_bytes())
            mp = run_dir / "run-manifest.json"
            m = json.loads(mp.read_text(encoding="utf-8"))
            m["assetIndex"] = verifier_mod.PINNED_ASSET_INDEX
            m["extraModPayloads"] = [entry]
            m["runtimeKey"] = verifier_mod._compute_expected_runtime_key(m, ["examplemod"], m["targetJarRuntimePayloadSha256"])
            mp.write_text(json.dumps(m), encoding="utf-8")

        # Positive: exact 1+1 match with verified dep payload and declared modId passes
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            ctrl, dep_entry = make_dep_ctrl(root / "ctrl")
            run = _make_valid_bundle(root / "run", client_log=dep_c, client_game_log=dep_g)
            attach_dep(run, dep_entry, ctrl)
            ok, errs, audit = verify_run_detailed(run, dependency_control_runs=[ctrl])
            self.assertTrue(ok, errs)
            self.assertEqual(audit["findingCount"], 0)
            self.assertEqual(len(audit["preexistingDependencyConditions"]), 2)
            out = root / "pos.json"
            proc = subprocess.run(
                [sys.executable, "-B", str(VERIFIER_SCRIPT), "--run-dir", str(run), "--dependency-control-run", str(ctrl), "--json-out", str(out)],
                capture_output=True, text=True,
            )
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertTrue(json.loads(out.read_text(encoding="utf-8"))["passed"])

        # Negatives
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            ctrl, _ = make_dep_ctrl(root / "ctrl_mm")
            run = _make_valid_bundle(root / "run_mm", client_log=dep_c, client_game_log=dep_g)
            attach_dep(run, {"name": "dep.jar", "sha256": "b" * 64, "runtimePayloadSha256": "b" * 64})
            self.assertFalse(verify_run(run, dependency_control_runs=[ctrl])[0])

        for label, kw in [
            ("non-null-prod-jar", dict(prod_jar="x.jar")),
            ("undeclared-mod-id", dict(loaded_ids=["depmod", "sneaky"])),
            ("target-mod-in-control", dict(dep_mod_id="examplemod", loaded_ids=["examplemod"])),
            ("empty-loaded-ids", dict(loaded_ids=[])),
            ("extra-server-jar", dict(extra_server_jar=True)),
            ("vanilla-control-true", dict(vanilla_flag=True)),
        ]:
            with self.subTest(dep_neg=label), tempfile.TemporaryDirectory() as td:
                root = Path(td)
                ctrl, dep_entry = make_dep_ctrl(root / "ctrl", **kw)
                run = _make_valid_bundle(root / "run", client_log=dep_c, client_game_log=dep_g)
                attach_dep(run, dep_entry)
                self.assertFalse(verify_run(run, dependency_control_runs=[ctrl])[0], label)

        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            ctrl, dep_entry = make_dep_ctrl(root / "ctrl_2x")
            run = _make_valid_bundle(root / "run_2x", client_log=dep_c + dep_c, client_game_log=dep_g + dep_g)
            attach_dep(run, dep_entry)
            self.assertFalse(verify_run(run, dependency_control_runs=[ctrl])[0])

        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            ctrl, dep_entry = make_dep_ctrl(root / "ctrl_go")
            run = _make_valid_bundle(root / "run_go", client_log="[01:02:05] [Render thread/INFO] [minecraft/Minecraft]: ok\n", client_game_log=dep_g)
            attach_dep(run, dep_entry)
            self.assertFalse(verify_run(run, dependency_control_runs=[ctrl])[0])

        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            ctrl, dep_entry = make_dep_ctrl(root / "ctrl_sp")
            spoof_c = "[01:02:05] [Render thread/WARN] [com.evil.ItemStackListFactory/]: Item Group has no display items. Operator Utilities\n"
            spoof_g = "[24Dec2026 01:02:05.100] [Render thread/WARN] [com.evil.ItemStackListFactory/]: Item Group has no display items. Operator Utilities\n"
            run = _make_valid_bundle(root / "run_sp", client_log=spoof_c, client_game_log=spoof_g)
            attach_dep(run, dep_entry)
            self.assertFalse(verify_run(run, dependency_control_runs=[ctrl])[0])

        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            fatal_c = "[01:02:05] [Render thread/WARN] [me.je.li.pl.va.in.ItemStackListFactory/]: Mixin apply failed demo\n"
            fatal_g = "[24Dec2026 01:02:05.100] [Render thread/WARN] [mezz.jei.library.plugins.vanilla.ingredients.ItemStackListFactory/]: Mixin apply failed demo\n"
            ctrl, dep_entry = make_dep_ctrl(root / "ctrl_fat", client_log=fatal_c, client_game_log=fatal_g)
            run = _make_valid_bundle(root / "run_fat", client_log=fatal_c, client_game_log=fatal_g)
            attach_dep(run, dep_entry)
            self.assertFalse(verify_run(run, dependency_control_runs=[ctrl])[0])

    def test_upstream_invalid_pack_path_positive_and_negative(self) -> None:
        def setup_case(base: Path, *, rel_path: str = "sounds/SOUND-LICENSE.txt", jar_bytes: bytes = b"MIT", src_bytes: bytes = b"MIT", logger_c: str = "minecraft/Util", logger_g: str = "net.minecraft.Util/", omit_console: bool = False) -> tuple[Path, Path]:
            msg = f"Invalid path in pack: examplemod:{rel_path}, ignoring"
            c_line = "[01:02:05] [Render thread/INFO] [minecraft/Minecraft]: ok\n" if omit_console else f"[01:02:05] [Worker-Main-3/ERROR] [{logger_c}]: {msg}\n"
            g_line = f"[24Dec2026 01:02:05.100] [Worker-Main-3/ERROR] [{logger_g}]: {msg}\n"
            run_dir = _make_valid_bundle(base / "run", client_log=c_line, client_game_log=g_line)
            entry = f"assets/examplemod/{rel_path}"
            prod_jar = run_dir / "examplemod-1.0.0.jar"
            ud_jar = run_dir / "target-userdev.jar"
            with zipfile.ZipFile(prod_jar, "w") as zf:
                zf.writestr("META-INF/mods.toml", '[[mods]]\nmodId="examplemod"\n')
                zf.writestr("com/example/ExampleMod.class", b"\xca\xfe\xba\xbe\x00\x00\x00\x3dsrg-class-bytes")
                zf.writestr(entry, jar_bytes)
            with zipfile.ZipFile(ud_jar, "w") as zf:
                zf.writestr("META-INF/mods.toml", '[[mods]]\nmodId="examplemod"\n')
                zf.writestr("com/example/ExampleMod.class", b"\xca\xfe\xba\xbe\x00\x00\x00\x3dofficial-class-bytes")
                zf.writestr(entry, jar_bytes)
            for s in ("server", "client"):
                (run_dir / "runtime" / s / "mods" / "target-userdev.jar").write_bytes(ud_jar.read_bytes())
            mp = run_dir / "run-manifest.json"
            m = json.loads(mp.read_text(encoding="utf-8"))
            m["targetJarSha256"] = _sha256_file(prod_jar)
            m["targetJarRuntimePayloadSha256"] = runtime_payload(prod_jar)
            m["targetUserdevJarSha256"] = _sha256_file(ud_jar)
            m["targetUserdevJarRuntimePayloadSha256"] = runtime_payload(ud_jar)
            m["runtimeKey"] = verifier_mod._compute_expected_runtime_key(m, ["examplemod"], m["targetJarRuntimePayloadSha256"])
            mp.write_text(json.dumps(m), encoding="utf-8")

            src_file = base / "upstream" / "src/main/resources" / entry
            src_file.parent.mkdir(parents=True, exist_ok=True)
            src_file.write_bytes(src_bytes)
            ev_path = base / "ev.json"
            ev_path.write_text(json.dumps({
                "schema": "modporter.upstream-invalid-pack-path.v1",
                "targetJarSha256": m["targetJarSha256"],
                "entries": [{
                    "id": "example-license",
                    "namespace": "examplemod",
                    "packRoot": "assets",
                    "relPath": rel_path,
                    "entry": entry,
                    "sha256": hashlib.sha256(src_bytes).hexdigest(),
                    "upstreamSourcePath": str(src_file),
                    "logMatches": [
                        {"logKey": "clientLog", "targetLines": [1], "targetLogSha256": m["clientLogSha256"]},
                        {"logKey": "clientGameLog", "targetLines": [1], "targetLogSha256": m["clientGameLogSha256"]},
                    ],
                }],
            }), encoding="utf-8")
            return run_dir, ev_path

        # Positive
        with tempfile.TemporaryDirectory() as td:
            run, ev = setup_case(Path(td))
            ok, errs, audit = verify_run_detailed(run, upstream_invalid_pack_path_evidence=ev)
            self.assertTrue(ok, errs)
            self.assertEqual(audit["findingCount"], 0)
            self.assertEqual(len(audit["preexistingUpstreamConditions"]), 2)
            out = Path(td) / "out.json"
            proc = subprocess.run(
                [sys.executable, "-B", str(VERIFIER_SCRIPT), "--run-dir", str(run), "--upstream-invalid-pack-path-evidence", str(ev), "--json-out", str(out)],
                capture_output=True, text=True,
            )
            self.assertEqual(proc.returncode, 0, proc.stderr)

        # Negatives
        for label, kw in [
            ("jar-sha-mismatch", dict(jar_bytes=b"TAMPERED", src_bytes=b"MIT")),
            ("valid-lowercase-path", dict(rel_path="sounds/sound-license.txt")),
            ("non-doc-json", dict(rel_path="sounds/BAD.json")),
            ("non-doc-png", dict(rel_path="textures/BAD.png")),
            ("spoofed-logger", dict(logger_c="com.evil.Util/", logger_g="com.evil.Util/")),
            ("game-only", dict(omit_console=True)),
        ]:
            with self.subTest(neg=label), tempfile.TemporaryDirectory() as td:
                run, ev = setup_case(Path(td), **kw)
                self.assertFalse(verify_run(run, upstream_invalid_pack_path_evidence=ev)[0], label)

    def test_upstream_config_range_defect_positive_and_negative(self) -> None:
        def setup_cfg_case(
            base: Path,
            *,
            mode: str = "sync-and-reopen",
            up_line: str = 'this.cooldownThreshold = builder.comment("x").defineInRange("cooldownThreshold", 0, 75, 1000);',
            port_line: str | None = None,
            clamped_log: str = "75",
            toml_val: str = "75",
            extra_reopen_key: bool = False,
            dup_reopen: bool = False,
            omit_client_console: bool = False,
            spoof_logger: bool = False,
            bad_jar_sha: bool = False,
            watcher_plus_reopen: bool = False,
        ) -> tuple[Path, Path]:
            port_line = up_line if port_line is None else port_line
            srv_init_c = (
                "[01:02:03] [Server thread/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Configuration file .\\world\\serverconfig\\demo-server.toml is not correct. Correcting\n"
                "[01:02:03] [Server thread/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Incorrect key server.cooldownThreshold was corrected from null to its default, 0. \n"
            )
            srv_init_g = (
                "[24Dec2026 01:02:03.100] [Server thread/WARN] [net.minecraftforge.common.ForgeConfigSpec/CORE]: Configuration file .\\world\\serverconfig\\demo-server.toml is not correct. Correcting\n"
                "[24Dec2026 01:02:03.100] [Server thread/WARN] [net.minecraftforge.common.ForgeConfigSpec/CORE]: Incorrect key server.cooldownThreshold was corrected from null to its default, 0. \n"
            )
            cli_c = "[01:02:04] [Render thread/INFO] [minecraft/Minecraft]: ok\n"
            cli_g = "[24Dec2026 01:02:04.100] [Render thread/INFO] [net.minecraft.client.Minecraft/]: ok\n"
            reopen_c = "[01:02:05] [Server thread/INFO] [minecraft/MinecraftServer]: ok\n"
            reopen_g = "[24Dec2026 01:02:05.100] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: ok\n"

            matches: list[dict] = []
            if mode == "watcher-race":
                wc_log = "com.evil.ConfigFileTypeHandler/CONFIG" if spoof_logger else "ne.mi.fm.co.ConfigFileTypeHandler/CONFIG"
                wg_log = "com.evil.ConfigFileTypeHandler/CONFIG" if spoof_logger else "net.minecraftforge.fml.config.ConfigFileTypeHandler/CONFIG"
                srv_init_c += f"[01:02:03] [Thread-1/WARN] [{wc_log}]: Configuration file C:\\x\\.\\world\\serverconfig\\demo-server.toml is not correct. Correcting\n"
                srv_init_g += f"[24Dec2026 01:02:03.105] [Thread-1/WARN] [{wg_log}]: Configuration file C:\\x\\.\\world\\serverconfig\\demo-server.toml is not correct. Correcting\n"
                if watcher_plus_reopen:
                    reopen_c += "[01:02:05] [Server thread/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Configuration file .\\world\\serverconfig\\demo-server.toml is not correct. Correcting\n"
                    reopen_g += "[24Dec2026 01:02:05.105] [Server thread/WARN] [net.minecraftforge.common.ForgeConfigSpec/CORE]: Configuration file .\\world\\serverconfig\\demo-server.toml is not correct. Correcting\n"
                matches = [
                    {"logKey": "serverInitialLog", "kind": "watcher-race", "targetLines": [3]},
                    {"logKey": "serverInitialGameLog", "kind": "watcher-race", "targetLines": [3]},
                ]
            else:
                cc_log = "com.evil.ForgeConfigSpec/CORE" if spoof_logger else "ne.mi.co.ForgeConfigSpec/CORE"
                cg_log = "com.evil.ForgeConfigSpec/CORE" if spoof_logger else "net.minecraftforge.common.ForgeConfigSpec/CORE"
                if not omit_client_console:
                    cli_c = (
                        f"[01:02:04] [Netty Client IO #0/WARN] [{cc_log}]: Configuration file SimpleCommentedConfig:{{server=SimpleCommentedConfig:{{cooldownThreshold=0}}}} is not correct. Correcting\n"
                        f"[01:02:04] [Netty Client IO #0/WARN] [{cc_log}]: Incorrect key server.cooldownThreshold was corrected from 0 to its default, {clamped_log}. \n"
                    )
                cli_g = (
                    f"[24Dec2026 01:02:04.100] [Netty Client IO #0/WARN] [{cg_log}]: Configuration file SimpleCommentedConfig:{{server=SimpleCommentedConfig:{{cooldownThreshold=0}}}} is not correct. Correcting\n"
                    f"[24Dec2026 01:02:04.100] [Netty Client IO #0/WARN] [{cg_log}]: Incorrect key server.cooldownThreshold was corrected from 0 to its default, {clamped_log}. \n"
                )
                rc_pair = (
                    "[01:02:05] [Server thread/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Configuration file .\\world\\serverconfig\\demo-server.toml is not correct. Correcting\n"
                    f"[01:02:05] [Server thread/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Incorrect key server.cooldownThreshold was corrected from 0 to its default, {clamped_log}. \n"
                )
                rg_pair = (
                    "[24Dec2026 01:02:05.100] [Server thread/WARN] [net.minecraftforge.common.ForgeConfigSpec/CORE]: Configuration file .\\world\\serverconfig\\demo-server.toml is not correct. Correcting\n"
                    f"[24Dec2026 01:02:05.100] [Server thread/WARN] [net.minecraftforge.common.ForgeConfigSpec/CORE]: Incorrect key server.cooldownThreshold was corrected from 0 to its default, {clamped_log}. \n"
                )
                if extra_reopen_key:
                    rc_pair += "[01:02:05] [Server thread/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Incorrect key server.other was corrected from 1 to its default, 2. \n"
                    rg_pair += "[24Dec2026 01:02:05.100] [Server thread/WARN] [net.minecraftforge.common.ForgeConfigSpec/CORE]: Incorrect key server.other was corrected from 1 to its default, 2. \n"
                if dup_reopen:
                    rc_pair = rc_pair + rc_pair
                    rg_pair = rg_pair + rg_pair
                reopen_c = rc_pair
                reopen_g = rg_pair
                matches = [
                    {"logKey": "clientLog", "kind": "client-sync-clamp", "targetLines": [1, 2]},
                    {"logKey": "clientGameLog", "kind": "client-sync-clamp", "targetLines": [1, 2]},
                    {"logKey": "serverReopenLog", "kind": "server-reopen-clamp", "targetLines": [1, 2]},
                    {"logKey": "serverReopenGameLog", "kind": "server-reopen-clamp", "targetLines": [1, 2]},
                ]

            run_dir = _make_valid_bundle(
                base / "run",
                server_init_log=srv_init_c,
                server_init_game_log=srv_init_g,
                client_log=cli_c,
                client_game_log=cli_g,
                server_reopen_log=reopen_c,
                server_reopen_game_log=reopen_g,
            )
            toml_path = run_dir / "runtime" / "server" / "world" / "serverconfig" / "demo-server.toml"
            toml_path.parent.mkdir(parents=True, exist_ok=True)
            toml_path.write_text(f"[server]\n\tcooldownThreshold = {toml_val}\n", encoding="utf-8")

            up_file = base / "upstream" / "Config.java"
            up_file.parent.mkdir(parents=True, exist_ok=True)
            up_file.write_text(up_line + "\n", encoding="utf-8")
            port_file = run_dir / "proj" / "Config.java"
            port_file.parent.mkdir(parents=True, exist_ok=True)
            port_file.write_text(port_line + "\n", encoding="utf-8")

            mp = run_dir / "run-manifest.json"
            m = json.loads(mp.read_text(encoding="utf-8"))
            m["targetProject"] = str(run_dir / "proj")
            mp.write_text(json.dumps(m), encoding="utf-8")

            for lm in matches:
                lm["targetLogSha256"] = m[f"{lm['logKey']}Sha256"]
            ev_path = base / "cfg-ev.json"
            ev_path.write_text(json.dumps({
                "schema": "modporter.upstream-config-default-out-of-range.v1",
                "targetJarSha256": ("0" * 64) if bad_jar_sha else m["targetJarSha256"],
                "entries": [{
                    "id": "demo-range-bug",
                    "configFile": "demo-server.toml",
                    "configKey": "cooldownThreshold",
                    "keyPath": "server.cooldownThreshold",
                    "upstreamSourcePath": str(up_file),
                    "upstreamSourceSha256": _sha256_file(up_file),
                    "portedSourcePath": str(port_file),
                    "portedSourceSha256": _sha256_file(port_file),
                    "sourceLine": 1,
                    "logMatches": matches,
                }],
            }), encoding="utf-8")
            return run_dir, ev_path

        # Positives: both sync+reopen and watcher-race pass via CLI
        for mode, exp_count in (("sync-and-reopen", 8), ("watcher-race", 2)):
            with self.subTest(pos=mode), tempfile.TemporaryDirectory() as td:
                run, ev = setup_cfg_case(Path(td), mode=mode)
                # Without evidence flag, MUST fail closed
                self.assertFalse(verify_run(run)[0], f"{mode} must fail without evidence")
                out = Path(td) / "out.json"
                proc = subprocess.run(
                    [sys.executable, "-B", str(VERIFIER_SCRIPT), "--run-dir", str(run), "--upstream-config-range-defect-evidence", str(ev), "--json-out", str(out)],
                    capture_output=True, text=True,
                )
                self.assertEqual(proc.returncode, 0, proc.stderr)
                audit = json.loads(out.read_text(encoding="utf-8"))
                self.assertEqual(audit["findingCount"], 0)
                self.assertEqual(len(audit["preexistingUpstreamConditions"]), exp_count)

        # Negatives
        for label, kw in [
            ("default-in-range", dict(up_line='this.cooldownThreshold = builder.defineInRange("cooldownThreshold", 100, 75, 1000);')),
            ("source-mismatch", dict(port_line='this.cooldownThreshold = builder.defineInRange("cooldownThreshold", 75, 75, 1000);')),
            ("wrong-clamped", dict(clamped_log="100")),
            ("extra-reopen-key", dict(extra_reopen_key=True)),
            ("count-increased-2x", dict(dup_reopen=True)),
            ("game-only", dict(omit_client_console=True)),
            ("spoofed-logger", dict(spoof_logger=True)),
            ("wrong-target-jar-sha", dict(bad_jar_sha=True)),
            ("persisted-toml-unclamped", dict(toml_val="0")),
            ("watcher-plus-reopen", dict(mode="watcher-race", watcher_plus_reopen=True)),
        ]:
            with self.subTest(neg=label), tempfile.TemporaryDirectory() as td:
                run, ev = setup_cfg_case(Path(td), **kw)
                self.assertFalse(verify_run(run, upstream_config_range_defect_evidence=ev)[0], label)

    def test_first_boot_empty_string_config_default(self) -> None:
        hdr_c = "[01:02:03] [main/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Configuration file C:\\x\\config\\demo-common.toml is not correct. Correcting\n"
        key_c = "[01:02:03] [main/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Incorrect key server.optout.pattern_excludes was corrected from null to its default, .\n"
        hdr_g = "[24Dec2026 01:02:03.100] [main/WARN] [net.minecraftforge.common.ForgeConfigSpec/CORE]: Configuration file C:\\x\\config\\demo-common.toml is not correct. Correcting\n"
        key_g = "[24Dec2026 01:02:03.100] [main/WARN] [net.minecraftforge.common.ForgeConfigSpec/CORE]: Incorrect key server.optout.pattern_excludes was corrected from null to its default, .\n"
        with tempfile.TemporaryDirectory() as td:
            run = _make_valid_bundle(Path(td) / "ok", server_init_log=hdr_c + key_c, server_init_game_log=hdr_g + key_g)
            self.assertTrue(verify_run(run)[0])
        with tempfile.TemporaryDirectory() as td:
            bad_c = "[01:02:03] [main/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Incorrect key server.optout.pattern_excludes was corrected from foo to its default, .\n"
            bad_g = "[24Dec2026 01:02:03.100] [main/WARN] [net.minecraftforge.common.ForgeConfigSpec/CORE]: Incorrect key server.optout.pattern_excludes was corrected from foo to its default, .\n"
            run = _make_valid_bundle(Path(td) / "nonnull", server_init_log=hdr_c + bad_c, server_init_game_log=hdr_g + bad_g)
            self.assertFalse(verify_run(run)[0])
        with tempfile.TemporaryDirectory() as td:
            run = _make_valid_bundle(Path(td) / "reopen", server_reopen_log=hdr_c + key_c, server_reopen_game_log=hdr_g + key_g)
            self.assertFalse(verify_run(run)[0])

    def test_upstream_resource_defect_positive_and_negative(self) -> None:
        import struct

        def make_png(w: int, h: int) -> bytes:
            ihdr = struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)
            return b"\x89PNG\r\n\x1a\n" + struct.pack(">I", len(ihdr)) + b"IHDR" + ihdr + b"\x00\x00\x00\x00"

        def write_base(base: Path, jar_files: dict[str, bytes], **log_kw):
            run = _make_valid_bundle(base / "run", **log_kw)
            mp = run / "run-manifest.json"
            m = json.loads(mp.read_text(encoding="utf-8"))
            prod_jar = Path(m["productionJar"])
            ud_jar = run / "target-userdev.jar"
            with zipfile.ZipFile(prod_jar, "w") as zf:
                zf.writestr("META-INF/mods.toml", '[[mods]]\nmodId="examplemod"\n')
                zf.writestr("com/example/ExampleMod.class", b"\xca\xfe\xba\xbe\x00\x00\x00\x3dsrg-class-bytes")
                for k, v in jar_files.items():
                    zf.writestr(k, v)
            with zipfile.ZipFile(ud_jar, "w") as zf:
                zf.writestr("META-INF/mods.toml", '[[mods]]\nmodId="examplemod"\n')
                zf.writestr("com/example/ExampleMod.class", b"\xca\xfe\xba\xbe\x00\x00\x00\x3dofficial-class-bytes")
                for k, v in jar_files.items():
                    zf.writestr(k, v)
            for s in ("server", "client"):
                (run / "runtime" / s / "mods" / "target-userdev.jar").write_bytes(ud_jar.read_bytes())
            m["targetJarSha256"] = _sha256_file(prod_jar)
            m["targetJarRuntimePayloadSha256"] = runtime_payload(prod_jar)
            m["targetUserdevJarSha256"] = _sha256_file(ud_jar)
            m["targetUserdevJarRuntimePayloadSha256"] = runtime_payload(ud_jar)
            m["runtimeKey"] = verifier_mod._compute_expected_runtime_key(m, ["examplemod"], m["targetJarRuntimePayloadSha256"])
            m["targetProject"] = str(base / "proj")
            mp.write_text(json.dumps(m), encoding="utf-8")
            return run, m

        # 1. npot-texture-mipmap positive + negatives
        def npot_case(base: Path, w: int = 48, h: int = 36, to_mip: int = 2, tamper_jar: bool = False, spoof: bool = False, dup: bool = False):
            png = make_png(w, h)
            jar_png = make_png(16, 16) if tamper_jar else png
            rel = "assets/demo/textures/item/foo.png"
            up_file = base / "up" / rel
            up_file.parent.mkdir(parents=True, exist_ok=True)
            up_file.write_bytes(png)
            lc = "com.evil.SpriteLoader/" if spoof else "minecraft/SpriteLoader"
            lg = "com.evil.SpriteLoader/" if spoof else "net.minecraft.client.renderer.texture.SpriteLoader/"
            cl = f"[01:02:04] [Worker-Main-3/WARN] [{lc}]: Texture demo:item/foo with size {w}x{h} limits mip level from 4 to {to_mip}\n"
            cg = f"[24Dec2026 01:02:04.100] [Worker-Main-3/WARN] [{lg}]: Texture demo:item/foo with size {w}x{h} limits mip level from 4 to {to_mip}\n"
            if dup:
                cl += cl
                cg += cg
            run, m = write_base(base, {rel: jar_png}, client_log=cl, client_game_log=cg)
            ev = base / "ev.json"
            ev.write_text(json.dumps({
                "schema": "modporter.upstream-resource-defect.v1",
                "targetJarSha256": m["targetJarSha256"],
                "entries": [{
                    "id": "demo-npot", "kind": "npot-texture-mipmap",
                    "namespace": "demo", "texturePath": "item/foo",
                    "upstreamSourcePath": str(up_file), "sha256": hashlib.sha256(png).hexdigest(),
                    "fromMip": 4, "toMip": to_mip,
                    "logMatches": [
                        {"logKey": "clientLog", "targetLines": [1], "targetLogSha256": m["clientLogSha256"]},
                        {"logKey": "clientGameLog", "targetLines": [1], "targetLogSha256": m["clientGameLogSha256"]},
                    ],
                }],
            }), encoding="utf-8")
            return run, ev

        with tempfile.TemporaryDirectory() as td:
            run, ev = npot_case(Path(td))
            self.assertFalse(verify_run(run)[0])
            out = Path(td) / "out.json"
            proc = subprocess.run([sys.executable, "-B", str(VERIFIER_SCRIPT), "--run-dir", str(run), "--upstream-resource-defect-evidence", str(ev), "--json-out", str(out)], capture_output=True, text=True)
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertEqual(len(json.loads(out.read_text(encoding="utf-8"))["preexistingUpstreamConditions"]), 2)
        for lbl, kw in [("tamper", dict(tamper_jar=True)), ("pot", dict(w=16, h=16, to_mip=4)), ("wrong-mip", dict(to_mip=1)), ("spoof", dict(spoof=True)), ("dup", dict(dup=True))]:
            with self.subTest(npot_neg=lbl), tempfile.TemporaryDirectory() as td:
                run, ev = npot_case(Path(td), **kw)
                self.assertFalse(verify_run(run, upstream_resource_defect_evidence=ev)[0], lbl)

        # 2. missing-sound-file + missing-datapack-tag + geckolib + mixin + jei-potion positives & key negatives
        with tempfile.TemporaryDirectory() as td:
            b = Path(td)
            s_bytes = json.dumps({"hit": {"sounds": [{"name": "demo:entities/a/hit"}]}}).encode("utf-8")
            up_s = b / "up/src/main/resources/assets/demo/sounds.json"
            up_s.parent.mkdir(parents=True, exist_ok=True)
            up_s.write_bytes(s_bytes)
            cl = "[01:02:04] [Worker-Main-2/WARN] [minecraft/SoundManager]: File demo:sounds/entities/a/hit.ogg does not exist, cannot add it to event demo:hit\n"
            cg = "[24Dec2026 01:02:04.100] [Worker-Main-2/WARN] [net.minecraft.client.sounds.SoundManager/]: File demo:sounds/entities/a/hit.ogg does not exist, cannot add it to event demo:hit\n"
            run, m = write_base(b, {"assets/demo/sounds.json": s_bytes}, client_log=cl, client_game_log=cg)
            ev = b / "ev.json"
            ev.write_text(json.dumps({"schema": "modporter.upstream-resource-defect.v1", "targetJarSha256": m["targetJarSha256"], "entries": [{
                "id": "demo-snd", "kind": "missing-sound-file",
                "eventNamespace": "demo", "eventPath": "hit", "soundNamespace": "demo", "soundPath": "entities/a/hit",
                "upstreamSourcePath": str(up_s), "upstreamResourcesRoot": str(b / "up/src/main/resources"),
                "sha256": hashlib.sha256(s_bytes).hexdigest(),
                "logMatches": [
                    {"logKey": "clientLog", "targetLines": [1], "targetLogSha256": m["clientLogSha256"]},
                    {"logKey": "clientGameLog", "targetLines": [1], "targetLogSha256": m["clientGameLogSha256"]},
                ],
            }]}), encoding="utf-8")
            self.assertTrue(verify_run(run, upstream_resource_defect_evidence=ev)[0])
            # Adding the .ogg must fail closed
            (b / "up/src/main/resources/assets/demo/sounds/entities/a").mkdir(parents=True, exist_ok=True)
            (b / "up/src/main/resources/assets/demo/sounds/entities/a/hit.ogg").write_bytes(b"ogg")
            self.assertFalse(verify_run(run, upstream_resource_defect_evidence=ev)[0])

        with tempfile.TemporaryDirectory() as td:
            b = Path(td)
            t_bytes = json.dumps({"biomes": "#demo:is_x"}).encode("utf-8")
            ref_entry = "data/demo/forge/biome_modifier/m.json"
            up_t = b / "up/src/main/resources" / ref_entry
            up_t.parent.mkdir(parents=True, exist_ok=True)
            up_t.write_bytes(t_bytes)
            sl = "[01:02:03] [main/WARN] [minecraft/MappedRegistry]: Not all defined tags for registry ResourceKey[minecraft:root / minecraft:worldgen/biome] are present in data pack: demo:is_x\n"
            sg = "[24Dec2026 01:02:03.100] [main/WARN] [net.minecraft.core.MappedRegistry/]: Not all defined tags for registry ResourceKey[minecraft:root / minecraft:worldgen/biome] are present in data pack: demo:is_x\n"
            run, m = write_base(b, {ref_entry: t_bytes}, server_init_log=sl, server_init_game_log=sg)
            ev = b / "ev.json"
            ev.write_text(json.dumps({"schema": "modporter.upstream-resource-defect.v1", "targetJarSha256": m["targetJarSha256"], "entries": [{
                "id": "demo-tag", "kind": "missing-datapack-tag", "referencingEntry": ref_entry,
                "tagNamespace": "demo", "tagPath": "is_x",
                "registryKey": "ResourceKey[minecraft:root / minecraft:worldgen/biome]", "registryTagDir": "worldgen/biome",
                "upstreamSourcePath": str(up_t), "upstreamResourcesRoot": str(b / "up/src/main/resources"),
                "sha256": hashlib.sha256(t_bytes).hexdigest(),
                "logMatches": [
                    {"logKey": "serverInitialLog", "targetLines": [1], "targetLogSha256": m["serverInitialLogSha256"]},
                    {"logKey": "serverInitialGameLog", "targetLines": [1], "targetLogSha256": m["serverInitialGameLogSha256"]},
                ],
            }]}), encoding="utf-8")
            self.assertTrue(verify_run(run, upstream_resource_defect_evidence=ev)[0])

        with tempfile.TemporaryDirectory() as td:
            b = Path(td)
            a_bytes = json.dumps({"animations": {"animation.demo.walk": {}}}).encode("utf-8")
            up_a = b / "up/src/main/resources/assets/demo/animations/demo.animation.json"
            up_a.parent.mkdir(parents=True, exist_ok=True)
            up_a.write_bytes(a_bytes)
            cl = "[01:02:04] [Worker-Main-5/ERROR] [so.be.ge.GeckoLib/]: Unable to parse animation: animation.demo.walk\n"
            cg = "[24Dec2026 01:02:04.100] [Worker-Main-5/ERROR] [software.bernie.geckolib.GeckoLib/]: Unable to parse animation: animation.demo.walk\n"
            run, m = write_base(b, {"assets/demo/animations/demo.animation.json": a_bytes}, client_log=cl, client_game_log=cg)
            ev = b / "ev.json"
            ev.write_text(json.dumps({"schema": "modporter.upstream-resource-defect.v1", "targetJarSha256": m["targetJarSha256"], "entries": [{
                "id": "demo-anim", "kind": "geckolib-invalid-molang-animation",
                "namespace": "demo", "animationRelPath": "demo.animation.json", "animationName": "animation.demo.walk",
                "upstreamSourcePath": str(up_a), "sha256": hashlib.sha256(a_bytes).hexdigest(),
                "logMatches": [
                    {"logKey": "clientLog", "targetLines": [1], "targetLogSha256": m["clientLogSha256"]},
                    {"logKey": "clientGameLog", "targetLines": [1], "targetLogSha256": m["clientGameLogSha256"]},
                ],
            }]}), encoding="utf-8")
            self.assertTrue(verify_run(run, upstream_resource_defect_evidence=ev)[0])
            self.assertFalse(verify_run(run)[0])

        with tempfile.TemporaryDirectory() as td:
            b = Path(td)
            mc_bytes = json.dumps({"mixins": ["FooMixin"]}).encode("utf-8")
            java_src = "public class FooMixin { public FooMixin(int a) {} public FooMixin(String b) {} }\n"
            up_mc = b / "up/demo.mixins.json"
            up_mc.parent.mkdir(parents=True, exist_ok=True)
            up_mc.write_bytes(mc_bytes)
            up_j = b / "up/FooMixin.java"
            up_j.write_text(java_src, encoding="utf-8")
            pt_j = b / "proj/FooMixin.java"
            pt_j.parent.mkdir(parents=True, exist_ok=True)
            pt_j.write_text(java_src, encoding="utf-8")
            ml = "[01:02:03] [main/WARN] [mixin/]: Mixin demo.mixins.json:FooMixin has multiple constructors, (I)V was selected\n"
            mg = "[24Dec2026 01:02:03.100] [main/WARN] [mixin/]: Mixin demo.mixins.json:FooMixin has multiple constructors, (I)V was selected\n"
            run, m = write_base(b, {"demo.mixins.json": mc_bytes}, server_init_log=ml, server_init_game_log=mg)
            ev = b / "ev.json"
            ev.write_text(json.dumps({"schema": "modporter.upstream-resource-defect.v1", "targetJarSha256": m["targetJarSha256"], "entries": [{
                "id": "demo-mx", "kind": "mixin-multiple-constructors",
                "mixinConfig": "demo.mixins.json", "mixinClass": "FooMixin", "selectedDescriptor": "(I)V",
                "upstreamMixinConfigPath": str(up_mc), "mixinConfigSha256": hashlib.sha256(mc_bytes).hexdigest(),
                "upstreamSourcePath": str(up_j), "portedSourcePath": str(pt_j), "sourceSha256": _sha256_file(up_j),
                "logMatches": [
                    {"logKey": "serverInitialLog", "targetLines": [1], "targetLogSha256": m["serverInitialLogSha256"]},
                    {"logKey": "serverInitialGameLog", "targetLines": [1], "targetLogSha256": m["serverInitialGameLogSha256"]},
                ],
            }]}), encoding="utf-8")
            self.assertTrue(verify_run(run, upstream_resource_defect_evidence=ev)[0])
            pt_j.write_text("public class FooMixin {}\n", encoding="utf-8")
            self.assertFalse(verify_run(run, upstream_resource_defect_evidence=ev)[0])

        with tempfile.TemporaryDirectory() as td:
            b = Path(td)
            p_src = 'public static final Potion LONG_LUCK = new Potion("luck", new MobEffectInstance(MobEffects.LUCK, 6000));\n'
            up_p = b / "up/ModPotions.java"
            up_p.parent.mkdir(parents=True, exist_ok=True)
            up_p.write_text(p_src, encoding="utf-8")
            pt_p = b / "proj/ModPotions.java"
            pt_p.parent.mkdir(parents=True, exist_ok=True)
            pt_p.write_text(p_src, encoding="utf-8")
            cl = "[01:02:04] [Render thread/WARN] [me.je.li.pl.va.in.ItemStackListFactory/]: 1 duplicate items were found in 'Combat' creative tab's: displayItems\n"
            cg = "[24Dec2026 01:02:04.100] [Render thread/WARN] [mezz.jei.library.plugins.vanilla.ingredients.ItemStackListFactory/]: 1 duplicate items were found in 'Combat' creative tab's: displayItems\n"
            run, m = write_base(b, {}, client_log=cl, client_game_log=cg)
            (run / "client-debug.log").write_text(
                cg + "This may indicate:\n[minecraft:tipped_arrow:luck;effect.minecraft.luck, Duration: 6000]\n",
                encoding="utf-8",
            )
            ev = b / "ev.json"
            ev.write_text(json.dumps({"schema": "modporter.upstream-resource-defect.v1", "targetJarSha256": m["targetJarSha256"], "entries": [{
                "id": "demo-jei-luck", "kind": "jei-duplicate-vanilla-potion-subtype",
                "tabName": "Combat", "duplicateCount": 1,
                "upstreamSourcePath": str(up_p), "upstreamSourceSha256": _sha256_file(up_p),
                "portedSourcePath": str(pt_p), "portedSourceSha256": _sha256_file(pt_p), "sourceLine": 1,
                "logMatches": [
                    {"logKey": "clientLog", "targetLines": [1], "targetLogSha256": m["clientLogSha256"]},
                    {"logKey": "clientGameLog", "targetLines": [1], "targetLogSha256": m["clientGameLogSha256"]},
                ],
            }]}), encoding="utf-8")
            self.assertTrue(verify_run(run, upstream_resource_defect_evidence=ev)[0])
            # Game-only must fail
            (run / "client-debug.log").write_text(cg + "This may indicate:\n[demo:evil_item]\n", encoding="utf-8")
            self.assertFalse(verify_run(run, upstream_resource_defect_evidence=ev)[0])

    def test_expected_creative_tabs_and_client_reopen_verification(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            srv_rc = (
                "[01:02:03] [main/INFO] [minecraft/Main]: Done loading\n"
                "[01:02:10] [Server thread/INFO] [minecraft/MinecraftServer]: [ModPorterProbe: Reloading!]\n"
                "[01:02:10] [Server thread/INFO] [minecraft/RecipeManager]: Loaded 7 recipes\n"
                "[01:02:10] [Server thread/INFO] [minecraft/AdvancementList]: Loaded 1271 advancements\n"
            )
            srv_rg = (
                "[24Dec2026 01:02:03.100] [main/INFO] [net.minecraft.server.Main/]: Done loading\n"
                "[24Dec2026 01:02:10.100] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: [ModPorterProbe: Reloading!]\n"
                "[24Dec2026 01:02:10.200] [Server thread/INFO] [net.minecraft.world.item.crafting.RecipeManager/]: Loaded 7 recipes\n"
                "[24Dec2026 01:02:10.300] [Server thread/INFO] [net.minecraft.advancements.AdvancementList/]: Loaded 1271 advancements\n"
            )
            cli_rc = (
                "[01:02:05] [Render thread/INFO] [minecraft/Minecraft]: Done loading\n"
                "[01:02:10] [Render thread/INFO] [minecraft/ChatComponent]: [System] [CHAT] Reloading!\n"
            )
            cli_rg = (
                "[24Dec2026 01:02:05.100] [Render thread/INFO] [net.minecraft.client.Minecraft/]: Done loading\n"
                "[24Dec2026 01:02:10.100] [Render thread/INFO] [net.minecraft.client.gui.components.ChatComponent/]: [System] [CHAT] Reloading!\n"
            )
            run = _make_valid_bundle(
                root,
                server_init_log=srv_rc,
                server_init_game_log=srv_rg,
                client_log=cli_rc,
                client_game_log=cli_rg,
            )
            manifest = json.loads((run / "run-manifest.json").read_text(encoding="utf-8"))
            srv_reopen_p = Path(manifest["serverReopenReceipt"])
            srv_reopen = json.loads(srv_reopen_p.read_text(encoding="utf-8"))
            srv_reopen["clientJoined"] = True
            srv_reopen_p.write_text(json.dumps(srv_reopen), encoding="utf-8")
            tabs_good = {
                "demo:tab": {
                    "title": "Demo",
                    "displayCount": 2,
                    "searchCount": 2,
                    "displayItemIds": ["demo:a", "demo:b"],
                    "searchTabItemIds": ["demo:a", "demo:b"],
                    "targetDisplayItemIds": ["demo:a", "demo:b"],
                    "targetSearchTabItemIds": ["demo:a", "demo:b"],
                }
            }
            cli_path = Path(manifest["clientReceipt"])
            cli = json.loads(cli_path.read_text(encoding="utf-8"))
            cli["creativeTabs"] = tabs_good
            cli["creativeTabsAfterReload"] = tabs_good
            cli_path.write_text(json.dumps(cli), encoding="utf-8")

            cr_rec = dict(cli)
            cr_rec["phase"] = "client-reopen"
            cr_rec.pop("creativeTabsAfterReload", None)
            cr_rec_path = run / "client-reopen-receipt.json"
            cr_rec_path.write_text(json.dumps(cr_rec), encoding="utf-8")
            cr_iso_path = run / "client-reopen-isolation.json"
            cr_iso_path.write_text(json.dumps({"active": True, "windowHintsApplied": True, "createWindowIntercepted": True}), encoding="utf-8")
            cr_shot_path = run / "client-reopen-screenshot.png"
            cr_shot_path.write_bytes(PNG_MAGIC + b"\x00" * 200)
            cr_log = run / "client-reopen.log"
            cr_log.write_text(
                "[01:02:04] [Render thread/INFO] [demo/]: ok\n"
                "[01:02:04] [Render thread/INFO] [minecraft/Minecraft]: Setting user: ModPorterProbe\n"
                f"[01:02:04] [Render thread/INFO] [minecraft/ConnectScreen]: Connecting to 127.0.0.1, {manifest['port']}\n",
                encoding="utf-8",
            )
            cr_game_log = run / "client-reopen-game.log"
            cr_game_log.write_text(
                "[24Dec2026 01:02:04.100] [Render thread/INFO] [demo/]: ok\n"
                "[24Dec2026 01:02:04.101] [Render thread/INFO] [net.minecraft.client.Minecraft/]: Setting user: ModPorterProbe\n"
                f"[24Dec2026 01:02:04.102] [Render thread/INFO] [net.minecraft.client.gui.screens.ConnectScreen/]: Connecting to 127.0.0.1, {manifest['port']}\n",
                encoding="utf-8",
            )
            for rk in ("serverReopenLog", "serverReopenGameLog"):
                rp = Path(manifest[rk])
                rp.write_text(rp.read_text(encoding="utf-8") + "[01:02:04] [Server thread/INFO] [minecraft/MinecraftServer]: ModPorterProbe joined the game\n", encoding="utf-8")
                manifest[rk + "Sha256"] = _sha256_file(rp)
            manifest.update({
                "verifyClientReopen": True,
                "verifyDatapackReload": True,
                "playerPlacement": False,
                "extraModPayloads": [],
                "clientReopenExit": 0,
                "clientReopenReceipt": str(cr_rec_path),
                "clientReopenIsolationReceipt": str(cr_iso_path),
                "clientReopenScreenshotPath": str(cr_shot_path),
                "clientReopenLog": str(cr_log),
                "clientReopenLogSha256": _sha256_file(cr_log),
                "clientReopenGameLog": str(cr_game_log),
                "clientReopenGameLogSha256": _sha256_file(cr_game_log),
            })
            manifest["runtimeKey"] = verifier_mod._compute_expected_runtime_key(
                manifest, ["examplemod"], manifest["targetJarRuntimePayloadSha256"]
            )
            (run / "run-manifest.json").write_text(json.dumps(manifest), encoding="utf-8")

            exp_file = root / "expected-tabs.json"
            exp_file.write_text(json.dumps({"demo:tab": ["demo:a", "demo:b"]}), encoding="utf-8")
            self.assertTrue(verify_run(run, expected_creative_tabs=exp_file)[0])

            # Missing search item must fail
            cli_bad_search = json.loads(cli_path.read_text(encoding="utf-8"))
            cli_bad_search["creativeTabs"]["demo:tab"]["searchTabItemIds"] = ["demo:a"]
            cli_bad_search["creativeTabsAfterReload"]["demo:tab"]["searchTabItemIds"] = ["demo:a"]
            cli_path.write_text(json.dumps(cli_bad_search), encoding="utf-8")
            self.assertFalse(verify_run(run, expected_creative_tabs=exp_file)[0])

            # Restore and corrupt client-reopen creativeTabs
            cli_path.write_text(json.dumps(cli), encoding="utf-8")
            cr_bad = dict(cr_rec)
            cr_bad["creativeTabs"] = {"demo:tab": {**tabs_good["demo:tab"], "displayItemIds": ["demo:a"]}}
            cr_rec_path.write_text(json.dumps(cr_bad), encoding="utf-8")
            self.assertFalse(verify_run(run, expected_creative_tabs=exp_file)[0])

            # Restore client-reopen receipt and inject unverified WARN into client-reopen-game.log
            cr_rec_path.write_text(json.dumps(cr_rec), encoding="utf-8")
            cr_game_log.write_text("[24Dec2026 01:02:04.100] [Render thread/WARN] [demo/]: Boom\n", encoding="utf-8")
            manifest["clientReopenGameLogSha256"] = _sha256_file(cr_game_log)
            (run / "run-manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
            self.assertFalse(verify_run(run, expected_creative_tabs=exp_file)[0])

    def test_dependency_control_bytecode_verified_config_reload_fatal_positive_and_negative(self) -> None:
        import struct

        class _CpBuilder:
            def __init__(self) -> None:
                self.entries: list[bytes] = []

            def utf8(self, s: str) -> int:
                b = s.encode("utf-8")
                self.entries.append(struct.pack(">BH", 1, len(b)) + b)
                return len(self.entries)

            def cls(self, name: str) -> int:
                ni = self.utf8(name)
                self.entries.append(struct.pack(">BH", 7, ni))
                return len(self.entries)

            def string(self, s: str) -> int:
                ui = self.utf8(s)
                self.entries.append(struct.pack(">BH", 8, ui))
                return len(self.entries)

            def nat(self, name: str, desc: str) -> int:
                ni = self.utf8(name)
                di = self.utf8(desc)
                self.entries.append(struct.pack(">BHH", 12, ni, di))
                return len(self.entries)

            def ref(self, tag: int, owner: str, name: str, desc: str) -> int:
                ci = self.cls(owner)
                nt = self.nat(name, desc)
                self.entries.append(struct.pack(">BHH", tag, ci, nt))
                return len(self.entries)

        def _build_class(this_name: str, methods: list[tuple[str, str, bytes]], cp: _CpBuilder) -> bytes:
            this_idx = cp.cls(this_name)
            super_idx = cp.cls("java/lang/Object")
            code_attr_name = cp.utf8("Code")
            m_blobs: list[bytes] = []
            for m_name, m_desc, bytecode in methods:
                ni = cp.utf8(m_name)
                di = cp.utf8(m_desc)
                code_attr = struct.pack(">HIHHI", code_attr_name, 12 + len(bytecode), 4, 4, len(bytecode)) + bytecode + struct.pack(">HH", 0, 0)
                m_blobs.append(struct.pack(">HHHH", 0x0009, ni, di, 1) + code_attr)
            header = struct.pack(">IHHH", 0xCAFEBABE, 0, 61, len(cp.entries) + 1)
            cp_bytes = b"".join(cp.entries)
            cls_tail = struct.pack(">HHHHH", 0x0021, this_idx, super_idx, 0, 0)
            return header + cp_bytes + cls_tail + struct.pack(">H", len(m_blobs)) + b"".join(m_blobs) + struct.pack(">H", 0)

        def _build_top_jar(path: Path, *, include_cfg_bytecode: bool = True) -> tuple[str, str]:
            path.parent.mkdir(parents=True, exist_ok=True)
            cp1 = _CpBuilder()
            f_logger = cp1.ref(9, "mcjty/theoneprobe/TheOneProbe", "logger", "Lorg/apache/logging/log4j/Logger;")
            f_core = cp1.ref(9, "net/minecraftforge/fml/Logging", "CORE", "Lorg/apache/logging/log4j/Marker;")
            s_fmt = cp1.string("{} config just got changed on the file system!")
            s_mod = cp1.string("theoneprobe")
            m_fatal = cp1.ref(11, "org/apache/logging/log4j/Logger", "fatal", "(Lorg/apache/logging/log4j/Marker;Ljava/lang/String;Ljava/lang/Object;)V")
            on_change_bc = (
                struct.pack(">BH", 0xB2, f_logger)
                + struct.pack(">BH", 0xB2, f_core)
                + struct.pack(">BH", 0x13, s_fmt)
                + struct.pack(">BH", 0x13, s_mod)
                + struct.pack(">BHBB", 0xB9, m_fatal, 4, 0)
                + b"\xB1"
            )
            cfg_cls_bytes = _build_class(
                "mcjty/theoneprobe/config/ConfigReload",
                [("onFileChange", "(Lnet/minecraftforge/fml/event/config/ModConfigEvent$Reloading;)V", on_change_bc if include_cfg_bytecode else b"\xB1")],
                cp1,
            )

            cp2 = _CpBuilder()
            f_cli = cp2.ref(9, "net/minecraftforge/fml/config/ModConfig$Type", "CLIENT", "Lnet/minecraftforge/fml/config/ModConfig$Type;")
            f_com = cp2.ref(9, "net/minecraftforge/fml/config/ModConfig$Type", "COMMON", "Lnet/minecraftforge/fml/config/ModConfig$Type;")
            m_reg = cp2.ref(10, "net/minecraftforge/fml/ModLoadingContext", "registerConfig", "(Lnet/minecraftforge/fml/config/ModConfig$Type;Lnet/minecraftforge/fml/config/IConfigSpec;)V")
            ctor_bc = (
                struct.pack(">BH", 0xB2, f_cli)
                + struct.pack(">BH", 0xB6, m_reg)
                + struct.pack(">BH", 0xB2, f_com)
                + struct.pack(">BH", 0xB6, m_reg)
                + b"\xB1"
            )
            main_cls_bytes = _build_class(
                "mcjty/theoneprobe/TheOneProbe",
                [("<init>", "()V", ctor_bc)],
                cp2,
            )

            with zipfile.ZipFile(path, "w") as zf:
                zf.writestr("META-INF/mods.toml", 'modLoader="javafml"\nloaderVersion="[47,)"\n[[mods]]\nmodId="theoneprobe"\n')
                zf.writestr("mcjty/theoneprobe/config/ConfigReload.class", cfg_cls_bytes)
                zf.writestr("mcjty/theoneprobe/TheOneProbe.class", main_cls_bytes)
            return _sha256_file(path), runtime_payload(path)

        ok_info_c = "[01:02:05] [Render thread/INFO] [minecraft/Minecraft]: ok\n"
        ok_info_g = "[24Dec2026 01:02:05.100] [Render thread/INFO] [net.minecraft.client.Minecraft/]: ok\n"

        def _fc(thread: str = "Thread-1", level: str = "FATAL", logger: str = "mc.th.TheOneProbe/CORE", msg: str = "theoneprobe config just got changed on the file system!") -> str:
            return f"[01:02:05] [{thread}/{level}] [{logger}]: {msg}\n"

        def _fg(thread: str = "Thread-1", level: str = "FATAL", logger: str = "mcjty.theoneprobe.TheOneProbe/CORE", msg: str = "theoneprobe config just got changed on the file system!") -> str:
            return f"[24Dec2026 01:02:05.100] [{thread}/{level}] [{logger}]: {msg}\n"

        def _make_pair(
            root: Path,
            *,
            include_cfg_bytecode: bool = True,
            ctrl_srv_reopen_c: str | None = None,
            ctrl_srv_reopen_g: str | None = None,
            ctrl_cli_c: str | None = None,
            ctrl_cli_g: str | None = None,
            tgt_srv_init_c: str | None = None,
            tgt_srv_init_g: str | None = None,
            tgt_cli_c: str | None = None,
            tgt_cli_g: str | None = None,
            tgt_gametest: bool = False,
        ) -> tuple[Path, Path]:
            ctrl_dir = root / "ctrl"
            _make_valid_bundle(
                ctrl_dir,
                client_log=ok_info_c if ctrl_cli_c is None else ctrl_cli_c,
                client_game_log=ok_info_g if ctrl_cli_g is None else ctrl_cli_g,
                server_reopen_log=ok_info_c if ctrl_srv_reopen_c is None else ctrl_srv_reopen_c,
                server_reopen_game_log=ok_info_g if ctrl_srv_reopen_g is None else ctrl_srv_reopen_g,
            )
            (ctrl_dir / "target-userdev.jar").unlink()
            for s in ("server", "client"):
                (ctrl_dir / "runtime" / s / "mods" / "target-userdev.jar").unlink()
            c_sha, c_rps = _build_top_jar(ctrl_dir / "runtime" / "server" / "mods" / "theoneprobe.jar", include_cfg_bytecode=include_cfg_bytecode)
            _build_top_jar(ctrl_dir / "runtime" / "client" / "mods" / "theoneprobe.jar", include_cfg_bytecode=include_cfg_bytecode)
            for fname in ("server-initial-receipt.json", "client-receipt.json"):
                rp = ctrl_dir / fname
                rd = json.loads(rp.read_text(encoding="utf-8"))
                rd["loadedTargetModIds"] = ["theoneprobe"]
                rp.write_text(json.dumps(rd), encoding="utf-8")
            entry = {"name": "theoneprobe.jar", "sha256": c_sha, "runtimePayloadSha256": c_rps}
            cmp_p = ctrl_dir / "run-manifest.json"
            cm = json.loads(cmp_p.read_text(encoding="utf-8"))
            cm["productionJar"] = None
            cm["modporterJar"] = None
            cm["modporterJarSha256"] = None
            cm["vanillaControl"] = False
            cm["assetIndex"] = verifier_mod.PINNED_ASSET_INDEX
            cm["extraModPayloads"] = [entry]
            cmp_p.write_text(json.dumps(cm), encoding="utf-8")

            run_dir = root / "run"
            _make_valid_bundle(
                run_dir,
                server_init_log=ok_info_c if tgt_srv_init_c is None else tgt_srv_init_c,
                server_init_game_log=ok_info_g if tgt_srv_init_g is None else tgt_srv_init_g,
                client_log=ok_info_c if tgt_cli_c is None else tgt_cli_c,
                client_game_log=ok_info_g if tgt_cli_g is None else tgt_cli_g,
            )
            _build_top_jar(run_dir / "runtime" / "server" / "mods" / "theoneprobe.jar", include_cfg_bytecode=include_cfg_bytecode)
            _build_top_jar(run_dir / "runtime" / "client" / "mods" / "theoneprobe.jar", include_cfg_bytecode=include_cfg_bytecode)
            prod_bytes = (run_dir / "examplemod-1.0.0.jar").read_bytes()
            (run_dir / "target-userdev.jar").write_bytes(prod_bytes)
            (run_dir / "runtime" / "server" / "mods" / "target-userdev.jar").write_bytes(prod_bytes)
            (run_dir / "runtime" / "client" / "mods" / "target-userdev.jar").write_bytes(prod_bytes)
            rmp = run_dir / "run-manifest.json"
            rm = json.loads(rmp.read_text(encoding="utf-8"))
            rm["targetUserdevJarSha256"] = _sha256_file(run_dir / "target-userdev.jar")
            rm["targetUserdevJarRuntimePayloadSha256"] = runtime_payload(run_dir / "target-userdev.jar")
            rm["assetIndex"] = verifier_mod.PINNED_ASSET_INDEX
            rm["extraModPayloads"] = [entry]
            rm["runtimeKey"] = verifier_mod._compute_expected_runtime_key(rm, ["examplemod"], rm["targetJarRuntimePayloadSha256"])
            if tgt_gametest:
                gt_c = run_dir / "gametest.log"
                gt_g = run_dir / "gametest-game.log"
                gt_c.write_text(_fc("Thread-1"), encoding="utf-8")
                gt_g.write_text(_fg("Thread-1"), encoding="utf-8")
                rm["gameTestExit"] = 0
                rm["gameTestLog"] = str(gt_c)
                rm["gameTestLogSha256"] = _sha256_file(gt_c)
                rm["gameTestGameLog"] = str(gt_g)
                rm["gameTestGameLogSha256"] = _sha256_file(gt_g)
            rmp.write_text(json.dumps(rm), encoding="utf-8")
            return ctrl_dir, run_dir

        # Positive: control observes 1x on server-reopen and 3x on client;
        # target observes 1x on server-initial and 2x (or 3x) on client -> PASSES
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            ctrl, run = _make_pair(
                root,
                ctrl_srv_reopen_c=_fc("Thread-1"),
                ctrl_srv_reopen_g=_fg("Thread-1"),
                ctrl_cli_c=_fc("Thread-3") * 3,
                ctrl_cli_g=_fg("Thread-3") * 3,
                tgt_srv_init_c=_fc("Thread-1"),
                tgt_srv_init_g=_fg("Thread-1"),
                tgt_cli_c=_fc("Thread-3") * 2,
                tgt_cli_g=_fg("Thread-3") * 2,
            )
            ok, errs, audit = verify_run_detailed(run, dependency_control_runs=[ctrl])
            self.assertTrue(ok, errs)
            self.assertEqual(audit["findingCount"], 0)
            self.assertEqual(len(audit["preexistingDependencyConditions"]), 6)
            out = root / "pos-top.json"
            proc = subprocess.run(
                [sys.executable, "-B", str(VERIFIER_SCRIPT), "--run-dir", str(run), "--dependency-control-run", str(ctrl), "--json-out", str(out)],
                capture_output=True, text=True,
            )
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertTrue(json.loads(out.read_text(encoding="utf-8"))["passed"])

        with tempfile.TemporaryDirectory() as td:
            ctrl3, run3 = _make_pair(
                Path(td),
                ctrl_srv_reopen_c=_fc("Thread-1"),
                ctrl_srv_reopen_g=_fg("Thread-1"),
                ctrl_cli_c=_fc("Thread-3") * 3,
                ctrl_cli_g=_fg("Thread-3") * 3,
                tgt_cli_c=_fc("Thread-3") * 3,
                tgt_cli_g=_fg("Thread-3") * 3,
            )
            ok3, errs3, audit3 = verify_run_detailed(run3, dependency_control_runs=[ctrl3])
            self.assertTrue(ok3, errs3)
            self.assertEqual(audit3["findingCount"], 0)
            self.assertEqual(len(audit3["preexistingDependencyConditions"]), 6)

        # Negatives (all must fail closed)
        negatives = [
            ("client-over-control-max-4", dict(ctrl_srv_reopen_c=_fc("Thread-1"), ctrl_srv_reopen_g=_fg("Thread-1"), ctrl_cli_c=_fc("Thread-3") * 3, ctrl_cli_g=_fg("Thread-3") * 3, tgt_cli_c=_fc("Thread-3") * 4, tgt_cli_g=_fg("Thread-3") * 4)),
            ("client-side-mismatch-ctrl-0", dict(ctrl_srv_reopen_c=_fc("Thread-1"), ctrl_srv_reopen_g=_fg("Thread-1"), tgt_cli_c=_fc("Thread-3"), tgt_cli_g=_fg("Thread-3"))),
            ("server-over-control-max-2", dict(ctrl_srv_reopen_c=_fc("Thread-1"), ctrl_srv_reopen_g=_fg("Thread-1"), ctrl_cli_c=_fc("Thread-3") * 3, ctrl_cli_g=_fg("Thread-3") * 3, tgt_srv_init_c=_fc("Thread-1") * 2, tgt_srv_init_g=_fg("Thread-1") * 2)),
            ("control-client-over-ceiling-9", dict(ctrl_cli_c=_fc("Thread-3") * 9, ctrl_cli_g=_fg("Thread-3") * 9, tgt_cli_c=_fc("Thread-3"), tgt_cli_g=_fg("Thread-3"))),
            ("control-server-over-ceiling-5", dict(ctrl_srv_reopen_c=_fc("Thread-1") * 5, ctrl_srv_reopen_g=_fg("Thread-1") * 5, tgt_srv_init_c=_fc("Thread-1"), tgt_srv_init_g=_fg("Thread-1"))),
            ("game-only", dict(ctrl_cli_c=_fc("Thread-3"), ctrl_cli_g=_fg("Thread-3"), tgt_cli_c=ok_info_c, tgt_cli_g=_fg("Thread-3"))),
            ("wrong-thread", dict(ctrl_cli_c=_fc("Thread-3"), ctrl_cli_g=_fg("Thread-3"), tgt_cli_c=_fc("Render thread"), tgt_cli_g=_fg("Render thread"))),
            ("spoofed-logger", dict(ctrl_cli_c=_fc("Thread-3"), ctrl_cli_g=_fg("Thread-3"), tgt_cli_c=_fc("Thread-3", logger="com.evil.TheOneProbe/CORE"), tgt_cli_g=_fg("Thread-3", logger="com.evil.TheOneProbe/CORE"))),
            ("wrong-message", dict(ctrl_cli_c=_fc("Thread-3"), ctrl_cli_g=_fg("Thread-3"), tgt_cli_c=_fc("Thread-3", msg="other config changed!"), tgt_cli_g=_fg("Thread-3", msg="other config changed!"))),
            ("wrong-level-error", dict(ctrl_cli_c=_fc("Thread-3"), ctrl_cli_g=_fg("Thread-3"), tgt_cli_c=_fc("Thread-3", level="ERROR"), tgt_cli_g=_fg("Thread-3", level="ERROR"))),
            ("missing-bytecode-proof", dict(include_cfg_bytecode=False, ctrl_cli_c=_fc("Thread-3"), ctrl_cli_g=_fg("Thread-3"), tgt_cli_c=_fc("Thread-3"), tgt_cli_g=_fg("Thread-3"))),
            ("control-observed-zero", dict(ctrl_srv_reopen_c=ok_info_c, ctrl_srv_reopen_g=ok_info_g, tgt_cli_c=_fc("Thread-3"), tgt_cli_g=_fg("Thread-3"))),
            ("other-fatal-in-control", dict(ctrl_srv_reopen_c=_fc("Thread-1", msg="boom"), ctrl_srv_reopen_g=_fg("Thread-1", msg="boom"), tgt_srv_init_c=_fc("Thread-1"), tgt_srv_init_g=_fg("Thread-1"))),
            ("gametest-lane", dict(ctrl_srv_reopen_c=_fc("Thread-1"), ctrl_srv_reopen_g=_fg("Thread-1"), tgt_gametest=True)),
        ]
        for label, kw in negatives:
            with self.subTest(top_fatal_neg=label), tempfile.TemporaryDirectory() as td:
                ctrl, run = _make_pair(Path(td), **kw)
                self.assertFalse(verify_run(run, dependency_control_runs=[ctrl])[0], label)

    def test_acceptance_contract_and_reload_reopen_downgrade_negatives(self) -> None:
        srv_rc = (
            "[01:02:03] [main/INFO] [minecraft/Main]: Done loading\n"
            "[01:02:10] [Server thread/INFO] [minecraft/MinecraftServer]: [ModPorterProbe: Reloading!]\n"
            "[01:02:10] [Server thread/INFO] [minecraft/RecipeManager]: Loaded 7 recipes\n"
            "[01:02:10] [Server thread/INFO] [minecraft/AdvancementList]: Loaded 1271 advancements\n"
        )
        srv_rg = (
            "[24Dec2026 01:02:03.100] [main/INFO] [net.minecraft.server.Main/]: Done loading\n"
            "[24Dec2026 01:02:10.100] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: [ModPorterProbe: Reloading!]\n"
            "[24Dec2026 01:02:10.200] [Server thread/INFO] [net.minecraft.world.item.crafting.RecipeManager/]: Loaded 7 recipes\n"
            "[24Dec2026 01:02:10.300] [Server thread/INFO] [net.minecraft.advancements.AdvancementList/]: Loaded 1271 advancements\n"
        )
        cli_rc = (
            "[01:02:05] [Render thread/INFO] [minecraft/Minecraft]: Done loading\n"
            "[01:02:10] [Render thread/INFO] [minecraft/ChatComponent]: [System] [CHAT] Reloading!\n"
        )
        cli_rg = (
            "[24Dec2026 01:02:05.100] [Render thread/INFO] [net.minecraft.client.Minecraft/]: Done loading\n"
            "[24Dec2026 01:02:10.100] [Render thread/INFO] [net.minecraft.client.gui.components.ChatComponent/]: [System] [CHAT] Reloading!\n"
        )
        tabs_good = {
            "demo:tab": {
                "title": "Demo",
                "displayCount": 1,
                "searchCount": 1,
                "displayItemIds": ["demo:a"],
                "searchTabItemIds": ["demo:a"],
                "targetDisplayItemIds": ["demo:a"],
                "targetSearchTabItemIds": ["demo:a"],
            }
        }
        sync_good = {
            "commandSent": True,
            "serverReloadCompleted": True,
            "recipesUpdatedAfterReload": True,
            "tagsUpdatedAfterReload": True,
            "capturedAfterSync": True,
        }

        def make_full(root: Path, *, s_c: str = srv_rc, s_g: str = srv_rg, c_c: str = cli_rc, c_g: str = cli_rg, sync: dict | None = sync_good) -> tuple[Path, Path, dict]:
            run = _make_valid_bundle(root / "run", server_init_log=s_c, server_init_game_log=s_g, client_log=c_c, client_game_log=c_g)
            mp = run / "run-manifest.json"
            m = json.loads(mp.read_text(encoding="utf-8"))
            si_p = Path(m["serverInitialReceipt"])
            si = json.loads(si_p.read_text(encoding="utf-8"))
            si["datapackReloadCompletedCount"] = 1
            si_p.write_text(json.dumps(si), encoding="utf-8")
            sr_p = Path(m["serverReopenReceipt"])
            sr = json.loads(sr_p.read_text(encoding="utf-8"))
            sr["clientJoined"] = True
            sr_p.write_text(json.dumps(sr), encoding="utf-8")
            cli_p = Path(m["clientReceipt"])
            cli = json.loads(cli_p.read_text(encoding="utf-8"))
            cli["creativeTabs"] = tabs_good
            cli["creativeTabsAfterReload"] = tabs_good
            if sync is not None:
                cli["datapackReloadSync"] = dict(sync)
            cli_p.write_text(json.dumps(cli), encoding="utf-8")

            cr_rec = dict(cli)
            cr_rec["phase"] = "client-reopen"
            cr_rec.pop("creativeTabsAfterReload", None)
            cr_rec.pop("datapackReloadSync", None)
            cr_rec_p = run / "client-reopen-receipt.json"
            cr_rec_p.write_text(json.dumps(cr_rec), encoding="utf-8")
            cr_iso_p = run / "client-reopen-isolation.json"
            cr_iso_p.write_text(json.dumps({"active": True, "windowHintsApplied": True, "createWindowIntercepted": True}), encoding="utf-8")
            cr_shot_p = run / "client-reopen-screenshot.png"
            cr_shot_p.write_bytes(PNG_MAGIC + b"\x00" * 200)
            cr_l = run / "client-reopen.log"
            cr_l.write_text(
                "[01:02:04] [Render thread/INFO] [demo/]: ok\n"
                "[01:02:04] [Render thread/INFO] [minecraft/Minecraft]: Setting user: ModPorterProbe\n"
                f"[01:02:04] [Render thread/INFO] [minecraft/ConnectScreen]: Connecting to 127.0.0.1, {m['port']}\n",
                encoding="utf-8",
            )
            cr_gl = run / "client-reopen-game.log"
            cr_gl.write_text(
                "[24Dec2026 01:02:04.100] [Render thread/INFO] [demo/]: ok\n"
                "[24Dec2026 01:02:04.101] [Render thread/INFO] [net.minecraft.client.Minecraft/]: Setting user: ModPorterProbe\n"
                f"[24Dec2026 01:02:04.102] [Render thread/INFO] [net.minecraft.client.gui.screens.ConnectScreen/]: Connecting to 127.0.0.1, {m['port']}\n",
                encoding="utf-8",
            )
            for rk in ("serverReopenLog", "serverReopenGameLog"):
                rp = Path(m[rk])
                rp.write_text(rp.read_text(encoding="utf-8") + "[01:02:04] [Server thread/INFO] [minecraft/MinecraftServer]: ModPorterProbe joined the game\n", encoding="utf-8")
                m[rk + "Sha256"] = _sha256_file(rp)
            m.update({
                "verifyClientReopen": True,
                "verifyDatapackReload": True,
                "playerPlacement": False,
                "extraModPayloads": [],
                "clientReopenExit": 0,
                "clientReopenReceipt": str(cr_rec_p),
                "clientReopenIsolationReceipt": str(cr_iso_p),
                "clientReopenScreenshotPath": str(cr_shot_p),
                "clientReopenLog": str(cr_l),
                "clientReopenLogSha256": _sha256_file(cr_l),
                "clientReopenGameLog": str(cr_gl),
                "clientReopenGameLogSha256": _sha256_file(cr_gl),
            })
            m["runtimeKey"] = verifier_mod._compute_expected_runtime_key(m, ["examplemod"], m["targetJarRuntimePayloadSha256"])
            mp.write_text(json.dumps(m), encoding="utf-8")
            contract = {
                "schema": "modporter.forge1201-acceptance-contract.v1",
                "route": "forge-1.19.2-to-forge-1.20.1",
                "targetModIds": ["examplemod"],
                "verifyClientReopen": True,
                "verifyDatapackReload": True,
                "playerPlacement": False,
                "requireReloadSyncReceipt": True,
                "orderedExtraModPayloads": [],
            }
            cp = root / "contract.json"
            cp.write_text(json.dumps(contract), encoding="utf-8")
            return run, cp, m

        # Positive full contract + reload sync
        with tempfile.TemporaryDirectory() as td:
            run, cp, _ = make_full(Path(td))
            ok, errs, audit = verify_run_detailed(run, acceptance_contract=cp)
            self.assertTrue(ok, errs)
            self.assertTrue(audit["datapackReloadVerified"])
            self.assertTrue(audit["clientReopenVerified"])
            self.assertIsNotNone(audit["acceptanceContractEvidence"])

        # Bug 1: verifyDatapackReload=true with creativeTabsAfterReload deleted MUST FAIL
        with tempfile.TemporaryDirectory() as td:
            run, cp, m = make_full(Path(td))
            cli_p = Path(m["clientReceipt"])
            cli = json.loads(cli_p.read_text(encoding="utf-8"))
            cli.pop("creativeTabsAfterReload")
            cli_p.write_text(json.dumps(cli), encoding="utf-8")
            self.assertFalse(verify_run(run)[0])
            self.assertFalse(verify_run(run, acceptance_contract=cp)[0])

        # Bug 2: verifyClientReopen=true with all clientReopen* keys deleted MUST FAIL
        with tempfile.TemporaryDirectory() as td:
            run, cp, m = make_full(Path(td))
            for k in verifier_mod.CLIENT_REOPEN_REQUIRED_KEYS:
                m.pop(k, None)
            (run / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            self.assertFalse(verify_run(run)[0])
            self.assertFalse(verify_run(run, acceptance_contract=cp)[0])

        # Downgrade attacks: flip manifest flags false/absent when contract or CLI requires them
        for flag, kw in [
            ("verifyDatapackReload", dict(require_datapack_reload=True)),
            ("verifyClientReopen", dict(require_client_reopen=True)),
        ]:
            with self.subTest(downgrade=flag), tempfile.TemporaryDirectory() as td:
                run, cp, m = make_full(Path(td))
                m[flag] = False
                m["runtimeKey"] = verifier_mod._compute_expected_runtime_key(m, ["examplemod"], m["targetJarRuntimePayloadSha256"])
                (run / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
                self.assertFalse(verify_run(run, acceptance_contract=cp)[0])
                self.assertFalse(verify_run(run, **kw)[0])
                m.pop(flag)
                (run / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
                self.assertFalse(verify_run(run, acceptance_contract=cp)[0])
                self.assertFalse(verify_run(run, **kw)[0])

        # Tampered runtimeKey & wrong orderedExtraModPayloads
        with tempfile.TemporaryDirectory() as td:
            run, cp, m = make_full(Path(td))
            m["runtimeKey"] = "0" * 64
            (run / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            self.assertFalse(verify_run(run, acceptance_contract=cp)[0])

        with tempfile.TemporaryDirectory() as td:
            run, cp, m = make_full(Path(td))
            c = json.loads(cp.read_text(encoding="utf-8"))
            c["orderedExtraModPayloads"] = [{"name": "dep.jar", "sha256": "a" * 64, "runtimePayloadSha256": "b" * 64}]
            cp.write_text(json.dumps(c), encoding="utf-8")
            self.assertFalse(verify_run(run, acceptance_contract=cp)[0])

        # Missing server reload completion / missing client chat confirmation
        for label, kw in [
            ("missing-server-recipes", dict(s_c=srv_rc.replace("Loaded 7 recipes\n", ""))),
            ("missing-server-advancements", dict(s_g=srv_rg.replace("Loaded 1271 advancements\n", ""))),
            ("missing-client-chat-reloading", dict(c_g="[24Dec2026 01:02:05.100] [Render thread/INFO] [net.minecraft.client.Minecraft/]: Done loading\n")),
            ("missing-reload-sync", dict(sync=None)),
            ("false-reload-sync-tags", dict(sync={**sync_good, "tagsUpdatedAfterReload": False})),
        ]:
            with self.subTest(reload_neg=label), tempfile.TemporaryDirectory() as td:
                run, cp, _ = make_full(Path(td), **kw)
                self.assertFalse(verify_run(run, acceptance_contract=cp)[0], label)

        # Historical sample without verifyClientReopen/verifyDatapackReload and without contract STILL PASSES
        with tempfile.TemporaryDirectory() as td:
            hist = _make_valid_bundle(Path(td))
            self.assertTrue(verify_run(hist)[0])

        # Reload-aware missing-datapack-tag positive (1x main + 1x Server thread after marker) and negatives
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            tag_msg = "Not all defined tags for registry ResourceKey[minecraft:root / minecraft:worldgen/biome] are present in data pack: examplemod:is_test"
            s_c_tag = (
                f"[01:02:03] [main/WARN] [minecraft/MappedRegistry]: {tag_msg}\n"
                "[01:02:10] [Server thread/INFO] [minecraft/MinecraftServer]: [ModPorterProbe: Reloading!]\n"
                "[01:02:10] [Server thread/INFO] [minecraft/RecipeManager]: Loaded 7 recipes\n"
                "[01:02:10] [Server thread/INFO] [minecraft/AdvancementList]: Loaded 1271 advancements\n"
                f"[01:02:10] [Server thread/WARN] [minecraft/MappedRegistry]: {tag_msg}\n"
            )
            s_g_tag = (
                f"[24Dec2026 01:02:03.100] [main/WARN] [net.minecraft.core.MappedRegistry/]: {tag_msg}\n"
                "[24Dec2026 01:02:10.100] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: [ModPorterProbe: Reloading!]\n"
                "[24Dec2026 01:02:10.200] [Server thread/INFO] [net.minecraft.world.item.crafting.RecipeManager/]: Loaded 7 recipes\n"
                "[24Dec2026 01:02:10.300] [Server thread/INFO] [net.minecraft.advancements.AdvancementList/]: Loaded 1271 advancements\n"
                f"[24Dec2026 01:02:10.400] [Server thread/WARN] [net.minecraft.core.MappedRegistry/]: {tag_msg}\n"
            )
            run, cp, m = make_full(root, s_c=s_c_tag, s_g=s_g_tag)
            up_res = root / "up_res"
            ref_entry = "data/examplemod/forge/biome_modifier/test.json"
            ref_bytes = b'{"biomes":"#examplemod:is_test"}'
            (up_res / ref_entry).parent.mkdir(parents=True, exist_ok=True)
            (up_res / ref_entry).write_bytes(ref_bytes)
            prod_jar = Path(m["productionJar"])
            ud_jar = run / "target-userdev.jar"
            with zipfile.ZipFile(prod_jar, "w") as zf:
                zf.writestr("META-INF/mods.toml", '[[mods]]\nmodId="examplemod"\n')
                zf.writestr("com/example/ExampleMod.class", b"\xca\xfe\xba\xbe\x00\x00\x00\x3dsrg-class-bytes")
                zf.writestr(ref_entry, ref_bytes)
            with zipfile.ZipFile(ud_jar, "w") as zf:
                zf.writestr("META-INF/mods.toml", '[[mods]]\nmodId="examplemod"\n')
                zf.writestr("com/example/ExampleMod.class", b"\xca\xfe\xba\xbe\x00\x00\x00\x3dofficial-class-bytes")
                zf.writestr(ref_entry, ref_bytes)
            for s in ("server", "client"):
                (run / "runtime" / s / "mods" / "target-userdev.jar").write_bytes(ud_jar.read_bytes())
            m["targetJarSha256"] = _sha256_file(prod_jar)
            m["targetJarRuntimePayloadSha256"] = runtime_payload(prod_jar)
            m["targetUserdevJarSha256"] = _sha256_file(ud_jar)
            m["targetUserdevJarRuntimePayloadSha256"] = runtime_payload(ud_jar)
            m["runtimeKey"] = verifier_mod._compute_expected_runtime_key(m, ["examplemod"], m["targetJarRuntimePayloadSha256"])
            (run / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ev_p = root / "tag-ev.json"
            ev_p.write_text(json.dumps({
                "schema": "modporter.upstream-resource-defect.v1",
                "targetJarSha256": m["targetJarSha256"],
                "entries": [{
                    "id": "demo-tag",
                    "kind": "missing-datapack-tag",
                    "referencingEntry": ref_entry,
                    "tagNamespace": "examplemod",
                    "tagPath": "is_test",
                    "registryKey": "ResourceKey[minecraft:root / minecraft:worldgen/biome]",
                    "registryTagDir": "worldgen/biome",
                    "upstreamSourcePath": str(up_res / ref_entry),
                    "upstreamResourcesRoot": str(up_res),
                    "sha256": _sha256_file(up_res / ref_entry),
                    "logMatches": [
                        {"logKey": "serverInitialLog", "targetLines": [1, 5], "targetLogSha256": m["serverInitialLogSha256"]},
                        {"logKey": "serverInitialGameLog", "targetLines": [1, 5], "targetLogSha256": m["serverInitialGameLogSha256"]},
                    ],
                }],
            }), encoding="utf-8")
            ok_t, errs_t, _ = verify_run_detailed(run, acceptance_contract=cp, upstream_resource_defect_evidence=ev_p)
            self.assertTrue(ok_t, errs_t)

            # Negative: both occurrences on main thread (not reload) must fail
            s_c_bad = s_c_tag.replace("[Server thread/WARN]", "[main/WARN]")
            (run / "server-initial.log").write_text(s_c_bad, encoding="utf-8")
            m["serverInitialLogSha256"] = _sha256_file(run / "server-initial.log")
            (run / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            ev_d = json.loads(ev_p.read_text(encoding="utf-8"))
            ev_d["entries"][0]["logMatches"][0]["targetLogSha256"] = m["serverInitialLogSha256"]
            ev_p.write_text(json.dumps(ev_d), encoding="utf-8")
            self.assertFalse(verify_run(run, acceptance_contract=cp, upstream_resource_defect_evidence=ev_p)[0])

    def test_target_userdev_jar_binding_positive_and_negative(self) -> None:
        def _write_mod_jar(path: Path, *, class_bytes: bytes, manifest_bytes: bytes = b"Manifest-Version: 1.0\r\n\r\n", mod_id: str = "examplemod") -> tuple[str, str]:
            path.parent.mkdir(parents=True, exist_ok=True)
            with zipfile.ZipFile(path, "w") as zf:
                zf.writestr("META-INF/MANIFEST.MF", manifest_bytes)
                zf.writestr("META-INF/mods.toml", f'[[mods]]\nmodId="{mod_id}"\n')
                zf.writestr("com/example/ExampleMod.class", class_bytes)
            return _sha256_file(path), runtime_payload(path)

        def _make_bound_run(root: Path, *, client_only: bool = False) -> tuple[Path, Path, dict, Path, Path]:
            run = _make_valid_bundle(root, client_only=client_only)
            mp = run / "run-manifest.json"
            m = json.loads(mp.read_text(encoding="utf-8"))
            prod_p = Path(m["productionJar"])
            p_sha, p_rps = _write_mod_jar(prod_p, class_bytes=b"srg-reobf-bytecode-v1")
            userdev_p = run / "target-userdev.jar"
            u_sha, u_rps = _write_mod_jar(userdev_p, class_bytes=b"official-mapped-bytecode-v1")
            ext_u = root / "trusted-userdev.jar"
            ext_u.write_bytes(userdev_p.read_bytes())
            cli_u = run / "runtime" / "client" / "mods" / "target-userdev.jar"
            cli_u.parent.mkdir(parents=True, exist_ok=True)
            cli_u.write_bytes(userdev_p.read_bytes())
            if not client_only:
                srv_u = run / "runtime" / "server" / "mods" / "target-userdev.jar"
                srv_u.parent.mkdir(parents=True, exist_ok=True)
                srv_u.write_bytes(userdev_p.read_bytes())
            m.update({
                "extraModPayloads": [],
                "targetJarSha256": p_sha,
                "targetJarRuntimePayloadSha256": p_rps,
                "targetUserdevJar": str(userdev_p),
                "targetUserdevJarSha256": u_sha,
                "targetUserdevJarRuntimePayloadSha256": u_rps,
            })
            m["runtimeKey"] = verifier_mod._compute_expected_runtime_key(m, ["examplemod"], p_rps)
            mp.write_text(json.dumps(m), encoding="utf-8")
            cp = root / "contract.json"
            cp.write_text(json.dumps({
                "schema": "modporter.forge1201-acceptance-contract.v1",
                "route": "forge-1.19.2-to-forge-1.20.1",
                "targetModIds": ["examplemod"],
                "verifyClientReopen": False,
                "verifyDatapackReload": False,
                "playerPlacement": False,
                "clientOnlyTarget": client_only,
                "productionJarSha256": p_sha,
                "productionJarRuntimePayloadSha256": p_rps,
                "targetUserdevJarSha256": u_sha,
                "targetUserdevJarRuntimePayloadSha256": u_rps,
                "orderedExtraModPayloads": [],
            }), encoding="utf-8")
            return run, cp, m, prod_p, ext_u

        # 1. Positive: SRG production + official-mapped userdev (different class bytes, identical class names & resources)
        with tempfile.TemporaryDirectory() as td:
            run, cp, _, prod_p, ext_u = _make_bound_run(Path(td))
            ok, errs, aud = verify_run_detailed(run, acceptance_contract=cp, expected_production_jar=prod_p, expected_target_userdev_jar=ext_u)
            self.assertTrue(ok, errs)
            self.assertEqual(aud["targetUserdevJarSha256"], _sha256_file(ext_u))

        # 2. Positive client-only (absent on server) + negative when placed on server
        with tempfile.TemporaryDirectory() as td:
            run, cp, _, prod_p, ext_u = _make_bound_run(Path(td), client_only=True)
            self.assertTrue(verify_run(run, acceptance_contract=cp, expected_production_jar=prod_p, expected_target_userdev_jar=ext_u)[0])
            srv_u = run / "runtime" / "server" / "mods" / "target-userdev.jar"
            srv_u.parent.mkdir(parents=True, exist_ok=True)
            srv_u.write_bytes(ext_u.read_bytes())
            self.assertFalse(verify_run(run, acceptance_contract=cp)[0])

        # 3. Negative: delete target-userdev.jar from both, server-only, client-only
        for sides in (("server", "client"), ("server",), ("client",)):
            with self.subTest(delete_sides=sides), tempfile.TemporaryDirectory() as td:
                run, cp, _, _, _ = _make_bound_run(Path(td))
                for s in sides:
                    (run / "runtime" / s / "mods" / "target-userdev.jar").unlink()
                self.assertFalse(verify_run(run, acceptance_contract=cp)[0])
                self.assertFalse(verify_run(run)[0])

        # 4. Negative: swap client-only with older same-modId JAR
        with tempfile.TemporaryDirectory() as td:
            run, cp, _, _, _ = _make_bound_run(Path(td))
            _write_mod_jar(run / "runtime" / "client" / "mods" / "target-userdev.jar", class_bytes=b"old-same-modid-bytecode")
            self.assertFalse(verify_run(run, acceptance_contract=cp)[0])
            self.assertFalse(verify_run(run)[0])

        # 5. Negative: swap both runtime sides with older same-modId JAR
        with tempfile.TemporaryDirectory() as td:
            run, cp, _, _, _ = _make_bound_run(Path(td))
            for s in ("server", "client"):
                _write_mod_jar(run / "runtime" / s / "mods" / "target-userdev.jar", class_bytes=b"old-same-modid-bytecode")
            self.assertFalse(verify_run(run, acceptance_contract=cp)[0])
            self.assertFalse(verify_run(run)[0])

        # 6. Negative: swap root + both runtime sides + self-reported manifest digests simultaneously
        with tempfile.TemporaryDirectory() as td:
            run, cp, m, _, ext_u = _make_bound_run(Path(td))
            fake_sha, fake_rps = _write_mod_jar(run / "target-userdev.jar", class_bytes=b"sneaky-swapped-bytecode")
            for s in ("server", "client"):
                (run / "runtime" / s / "mods" / "target-userdev.jar").write_bytes((run / "target-userdev.jar").read_bytes())
            m["targetUserdevJarSha256"] = fake_sha
            m["targetUserdevJarRuntimePayloadSha256"] = fake_rps
            (run / "run-manifest.json").write_text(json.dumps(m), encoding="utf-8")
            self.assertFalse(verify_run(run, acceptance_contract=cp)[0])
            self.assertFalse(verify_run(run, expected_target_userdev_jar=ext_u)[0])

        # 7. Positive: vanilla control without target-userdev.jar still passes (and adding one fails)
        with tempfile.TemporaryDirectory() as td:
            vc = _make_valid_bundle(Path(td) / "vc")
            # Remove target-userdev.jar from vanilla control fixture
            (vc / "target-userdev.jar").unlink()
            for s in ("server", "client"):
                (vc / "runtime" / s / "mods" / "target-userdev.jar").unlink()
            for rf in ("server-initial-receipt.json", "client-receipt.json"):
                rp = vc / rf
                rd = json.loads(rp.read_text(encoding="utf-8"))
                rd["loadedTargetModIds"] = []
                rp.write_text(json.dumps(rd), encoding="utf-8")
            vmp = vc / "run-manifest.json"
            vm = json.loads(vmp.read_text(encoding="utf-8"))
            vm["vanillaControl"] = True
            vm["productionJar"] = None
            vm["targetJarSha256"] = None
            vm["targetJarRuntimePayloadSha256"] = None
            vm["targetUserdevJar"] = None
            vm["targetUserdevJarSha256"] = None
            vm["targetUserdevJarRuntimePayloadSha256"] = None
            vm["runtimeKey"] = None
            vm["modporterJar"] = None
            vm["modporterJarSha256"] = None
            vm["assetIndex"] = verifier_mod.PINNED_ASSET_INDEX
            vm["extraModPayloads"] = []
            vmp.write_text(json.dumps(vm), encoding="utf-8")
            run, cp, _, _, ext_u = _make_bound_run(Path(td) / "run")
            with (
                mock.patch.object(verifier_mod, "_load_verified_vanilla_sounds", return_value=({"events": {}}, [])),
                mock.patch.object(verifier_mod, "_load_verified_vanilla_emissive_shader", return_value=({"verified": True}, [])),
            ):
                ok_vc, errs_vc, _ = verify_run_detailed(run, vanilla_control_run=vc, acceptance_contract=cp)
                self.assertTrue(ok_vc, errs_vc)
                bad_errs: list[str] = []
                vc_u = vc / "runtime" / "server" / "mods" / "target-userdev.jar"
                vc_u.parent.mkdir(parents=True, exist_ok=True)
                vc_u.write_bytes(ext_u.read_bytes())
                verifier_mod._verify_runtime_mods_on_disk(vc, vm, None, None, [], None, None, None, None, bad_errs)
                self.assertTrue(any("runtime/server/mods must be empty" in e for e in bad_errs), bad_errs)

    def test_forward_historical_cross_sample_swap_stale_jar_and_missing_reopen(self):
        with tempfile.TemporaryDirectory() as td:
            base = Path(td)
            run_a = _make_valid_bundle(base / "run-a", port=42345)
            run_b = _make_valid_bundle(base / "run-b", port=42346)
            # Build matching converted_dir for run_a
            conv_a = base / "conv-a"
            (conv_a / "build" / "libs").mkdir(parents=True)
            (conv_a / "build" / "libs" / "examplemod-1.0.0.jar").write_bytes((run_a / "examplemod-1.0.0.jar").read_bytes())
            cls_dir = conv_a / "build" / "classes" / "java" / "main" / "com" / "example"
            cls_dir.mkdir(parents=True)
            with zipfile.ZipFile(run_a / "target-userdev.jar", "r") as zf:
                (cls_dir / "ExampleMod.class").write_bytes(zf.read("com/example/ExampleMod.class"))
            ma = json.loads((run_a / "run-manifest.json").read_text(encoding="utf-8"))
            ma["productionJar"] = str(conv_a / "build" / "libs" / "examplemod-1.0.0.jar")
            ma["targetProject"] = str(conv_a)
            (run_a / "run-manifest.json").write_text(json.dumps(ma), encoding="utf-8")

            ok, errs = verify_run(run_a, converted_dir=conv_a)
            self.assertTrue(ok, errs)

            # 1. Cross-sample swap: valid run_b paired with conv_a (NO acceptance contract) MUST fail
            self.assertFalse(verify_run(run_b, converted_dir=conv_a)[0])

            # 2. Delete runtime/ + target-userdev.jar on historical run (strip targetUserdevJar* from manifest) MUST fail
            hist = base / "hist"
            _make_valid_bundle(hist, port=42347)
            hm = json.loads((hist / "run-manifest.json").read_text(encoding="utf-8"))
            for k in ("targetUserdevJar", "targetUserdevJarSha256", "targetUserdevJarRuntimePayloadSha256"):
                hm.pop(k, None)
            (hist / "run-manifest.json").write_text(json.dumps(hm), encoding="utf-8")
            (hist / "target-userdev.jar").unlink()
            for s in ("server", "client"):
                (hist / "runtime" / s / "mods" / "target-userdev.jar").unlink()
            self.assertFalse(verify_run(hist)[0])

            # 3. Same-name stale compiled .class bytes MUST fail
            (cls_dir / "ExampleMod.class").write_bytes(b"\xca\xfe\xba\xbe\x00\x00\x00\x3dstale-compiled-bytes")
            self.assertFalse(verify_run(run_a, converted_dir=conv_a)[0])

            # 4. Swapped receipts from run_b MUST fail
            swapped = _make_valid_bundle(base / "swapped", port=42348)
            sm = json.loads((swapped / "run-manifest.json").read_text(encoding="utf-8"))
            bm = json.loads((run_b / "run-manifest.json").read_text(encoding="utf-8"))
            sm["serverInitialReceipt"] = bm["serverInitialReceipt"]
            (swapped / "run-manifest.json").write_text(json.dumps(sm), encoding="utf-8")
            self.assertFalse(verify_run(swapped)[0])

            # 5. Missing reopen Done/Stopping lifecycle line MUST fail
            no_reopen = _make_valid_bundle(base / "no-reopen", port=42349)
            nm = json.loads((no_reopen / "run-manifest.json").read_text(encoding="utf-8"))
            rl = Path(nm["serverReopenLog"])
            rl.write_text(rl.read_text(encoding="utf-8").replace("Stopping server", "still running"), encoding="utf-8")
            nm["serverReopenLogSha256"] = _sha256_file(rl)
            (no_reopen / "run-manifest.json").write_text(json.dumps(nm), encoding="utf-8")
            self.assertFalse(verify_run(no_reopen)[0])


if __name__ == "__main__":
    unittest.main()
