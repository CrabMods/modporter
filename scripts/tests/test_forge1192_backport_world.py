import hashlib
from pathlib import Path
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
import zipfile

SCRIPTS_DIR = Path(__file__).resolve().parents[1]
VERIFIER_SCRIPT = SCRIPTS_DIR / "verify_forge1192_backport_world.py"
sys.path.insert(0, str(SCRIPTS_DIR))
from strict_artifacts import fingerprint, runtime_payload
import verify_forge1192_backport_world as verifier_mod
from verify_forge1192_backport_world import (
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


def _write_clean_run(
    root: Path,
    mod_id: str,
    extra_files: dict[str, bytes] | None = None,
    server_init_log: str = "[01:02:03] [main/INFO] [minecraft/Main]: ok\n",
    server_init_game_log: str | None = None,
    client_log: str = "[01:02:05] [Render thread/INFO] [minecraft/Minecraft]: ok\n",
    client_game_log: str | None = None,
    server_reopen_log: str = "[01:02:04] [main/INFO] [minecraft/Main]: ok\n",
    server_reopen_game_log: str | None = None,
    is_baseline: bool = False,
    policy: str | None = RUNTIME_WARNING_POLICY,
    include_game_logs: bool = True,
    player_placement: bool = False,
    player_placements_count: int | None = None,
    client_only: bool = False,
    mc_version: str | None = None,
    port: int = 41234,
    extra_manifest: dict | None = None,
) -> tuple[Path, Path, dict]:
    root.mkdir(parents=True, exist_ok=True)
    is_vanilla = bool(extra_manifest and extra_manifest.get("vanillaControl") is True)
    eff_mc = mc_version or ("1.20.1" if (is_baseline and not is_vanilla) else "1.19.2")
    eff_forge = f"{eff_mc}-47.4.0" if eff_mc == "1.20.1" else f"{eff_mc}-43.5.0"
    eff_route = "forge-1.19.2-to-forge-1.20.1" if eff_mc == "1.20.1" else "forge-1.20.1-to-forge-1.19.2"

    prod = root / "mod.jar"
    userdev = root / "target-userdev.jar"
    if not is_vanilla:
        with zipfile.ZipFile(prod, "w") as zf:
            zf.writestr("META-INF/mods.toml", f'[[mods]]\nmodId="{mod_id}"\n')
            zf.writestr("com/example/DemoMod.class", b"\xca\xfe\xba\xbe\x00\x00\x00\x3dsrg-bytes")
            for name, data in (extra_files or {}).items():
                zf.writestr(name, data)
        with zipfile.ZipFile(userdev, "w") as zf:
            zf.writestr("META-INF/mods.toml", f'[[mods]]\nmodId="{mod_id}"\n')
            # Different .class bytes simulate official-mapped userdev vs SRG-reobf productionJar.
            zf.writestr("com/example/DemoMod.class", b"\xca\xfe\xba\xbe\x00\x00\x00\x3dofficial-bytes")
            for name, data in (extra_files or {}).items():
                zf.writestr(name, data)
        for side in (("client",) if client_only else ("server", "client")):
            s_mods = root / "runtime" / side / "mods"
            s_mods.mkdir(parents=True, exist_ok=True)
            shutil.copy2(userdev, s_mods / "target-userdev.jar")
        if client_only:
            (root / "runtime" / "server" / "mods").mkdir(parents=True, exist_ok=True)
    else:
        for side in ("server", "client"):
            (root / "runtime" / side / "mods").mkdir(parents=True, exist_ok=True)

    prod_sha = _sha256_file(prod) if prod.is_file() else None
    prod_rps = runtime_payload(prod) if prod.is_file() else None
    ud_sha = _sha256_file(userdev) if userdev.is_file() else None
    ud_rps = runtime_payload(userdev) if userdev.is_file() else None

    shot = root / "shot.png"
    shot.write_bytes(PNG_MAGIC + b"\x00" * 200)
    srv_init = root / "srv-init.json"
    srv_reopen = root / "srv-reopen.json"
    cli = root / "cli.json"
    iso = root / "iso.json"
    placed_state = root / "placed-state.json"

    s1_tail = [
        f"[01:02:03] [Server thread/INFO] [minecraft/DedicatedServer]: Starting minecraft server version {eff_mc}",
        f"[01:02:03] [Server thread/INFO] [minecraft/DedicatedServer]: Starting Minecraft server on 127.0.0.1:{port}",
        "[01:02:03] [Server thread/INFO] [minecraft/MinecraftServer]: ModPorterProbe joined the game",
        "[01:02:03] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server",
    ]
    c_tail = [
        "[01:02:05] [Render thread/INFO] [minecraft/Minecraft]: Setting user: ModPorterProbe",
        f"[01:02:05] [Render thread/INFO] [minecraft/ConnectScreen]: Connecting to 127.0.0.1, {port}",
    ]
    s2_tail = [
        f"[01:02:04] [Server thread/INFO] [minecraft/DedicatedServer]: Starting minecraft server version {eff_mc}",
        f"[01:02:04] [Server thread/INFO] [minecraft/DedicatedServer]: Starting Minecraft server on 127.0.0.1:{port}",
        "[01:02:04] [Server thread/INFO] [minecraft/DedicatedServer]: Done (1.0s)! For help, type \"help\"",
        "[01:02:04] [Server thread/INFO] [minecraft/MinecraftServer]: Stopping server",
    ]

    l1, l2, l3 = root / "l1.log", root / "l2.log", root / "l3.log"
    g1, g2, g3 = root / "g1.log", root / "g2.log", root / "g3.log"
    l1.write_text(_append_lifecycle_lines(server_init_log, s1_tail), encoding="utf-8")
    l2.write_text(_append_lifecycle_lines(client_log, c_tail), encoding="utf-8")
    l3.write_text(_append_lifecycle_lines(server_reopen_log, s2_tail), encoding="utf-8")
    g1.write_text(_append_lifecycle_lines(server_init_log if server_init_game_log is None else server_init_game_log, s1_tail), encoding="utf-8")
    g2.write_text(_append_lifecycle_lines(client_log if client_game_log is None else client_game_log, c_tail), encoding="utf-8")
    g3.write_text(_append_lifecycle_lines(server_reopen_log if server_reopen_game_log is None else server_reopen_game_log, s2_tail), encoding="utf-8")

    blk_cnt = 0 if (client_only or is_vanilla) else 2
    be_cnt = 0 if (client_only or is_vanilla) else 1
    item_cnt = 0 if (client_only or is_vanilla) else 1
    init_obj = {
        "phase": "server-initial",
        "passed": True,
        "clientJoined": True,
        "clientOnlyTarget": client_only,
        "targetModIds": [] if is_vanilla else [mod_id],
        "loadedTargetModIds": [] if (client_only or is_vanilla) else [mod_id],
        "placedBlockCount": blk_cnt,
        "verifiedBlockEntityCount": be_cnt,
        "registeredBlockEntityTypeCount": be_cnt,
        "verifiedItemCount": item_cnt,
        "verifiedEntityCount": 0,
        "verifiedDimensionCount": 0,
        "failures": [],
    }
    if player_placement:
        init_obj["playerPlacements"] = blk_cnt if player_placements_count is None else player_placements_count
    srv_init.write_text(json.dumps(init_obj), encoding="utf-8")
    srv_reopen.write_text(json.dumps({
        "phase": "server-reopen",
        "passed": True,
        "clientOnlyTarget": client_only,
        "targetModIds": [] if is_vanilla else [mod_id],
        "loadedTargetModIds": [],
        "placedBlockCount": blk_cnt,
        "verifiedBlockEntityCount": be_cnt,
        "verifiedDimensionCount": 0,
        "failures": [],
    }), encoding="utf-8")
    cli.write_text(json.dumps({
        "phase": "client",
        "passed": True,
        "loadedTargetModIds": [] if is_vanilla else [mod_id],
        "checkedBlockCount": blk_cnt,
        "checkedItemCount": item_cnt,
        "checkedEntityCount": 0,
        "inputActionsExecuted": 6 * item_cnt,
        "screenshotWidth": 854,
        "screenshotHeight": 480,
        "screenshotDistinctPixels": 20,
        "failures": [],
    }), encoding="utf-8")
    iso.write_text(json.dumps({
        "active": True,
        "windowHintsApplied": True,
        "createWindowIntercepted": True,
    }), encoding="utf-8")
    if not is_vanilla:
        placed_state.write_text(json.dumps({
            "placedBlocks": [{"id": f"{mod_id}:blk_{i}", "x": 100 + i * 4, "y": 121, "z": 100, "entityBlock": (i == 0)} for i in range(blk_cnt)],
            "items": [f"{mod_id}:item_{i}" for i in range(item_cnt)],
            "entities": [],
            "dimensions": [],
        }), encoding="utf-8")

    scen = "paired-player-placement-v1" if player_placement else "paired-silent-world-v1"
    rkey = None if is_vanilla else fingerprint({
        "format": "modporter.native-payload.v1",
        "route": eff_route,
        "case": mod_id,
        "candidate": prod_rps,
        "dependencies": [],
        "environment": f"forge-{eff_forge}-jdk17",
        "scenario": scen,
    })
    manifest = {
        "buildExit": 0,
        "serverInitialExit": 0,
        "clientExit": 0,
        "serverReopenExit": 0,
        "clientOnlyTarget": client_only,
        "playerPlacement": player_placement,
        "port": port,
        "productionJar": None if is_vanilla else str(prod),
        "targetJarSha256": prod_sha,
        "targetJarRuntimePayloadSha256": prod_rps,
        "targetUserdevJar": None if is_vanilla else str(userdev),
        "targetUserdevJarSha256": ud_sha,
        "targetUserdevJarRuntimePayloadSha256": ud_rps,
        "runtimeKey": rkey,
        "extraModPayloads": [],
        "modporterJar": None if is_baseline else "modporter.jar",
        "modporterJarSha256": None if is_baseline else "0" * 64,
        "serverInitialReceipt": str(srv_init),
        "serverReopenReceipt": str(srv_reopen),
        "clientReceipt": str(cli),
        "isolationReceipt": str(iso),
        "screenshotPath": str(shot),
        "serverInitialLog": str(l1),
        "serverInitialLogSha256": _sha256_file(l1),
        "clientLog": str(l2),
        "clientLogSha256": _sha256_file(l2),
        "serverReopenLog": str(l3),
        "serverReopenLogSha256": _sha256_file(l3),
    }
    if policy is not None:
        manifest["runtimeWarningPolicy"] = policy
    if include_game_logs:
        manifest.update({
            "serverInitialGameLog": str(g1),
            "serverInitialGameLogSha256": _sha256_file(g1),
            "clientGameLog": str(g2),
            "clientGameLogSha256": _sha256_file(g2),
            "serverReopenGameLog": str(g3),
            "serverReopenGameLogSha256": _sha256_file(g3),
        })
    if extra_manifest:
        manifest.update(extra_manifest)
    manifest_path = root / "run-manifest.json"
    manifest_path.write_text(json.dumps(manifest), encoding="utf-8")
    return manifest_path, prod, manifest


class Forge1192BackportWorldVerifierTest(unittest.TestCase):
    def test_accepts_complete_clean_run_and_rejects_missing_isolation(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _, _, manifest = _write_clean_run(root, "demo", player_placement=True)
            ok, errors, audit = verify_run_detailed(root)
            self.assertTrue(ok, errors)
            self.assertEqual(audit["runtimeWarningPolicy"], RUNTIME_WARNING_POLICY)
            self.assertEqual(audit["findingCount"], 0)
            self.assertEqual(audit["inheritedConditions"], [])

            Path(manifest["isolationReceipt"]).write_text(
                json.dumps({"active": True, "windowHintsApplied": False, "createWindowIntercepted": False}),
                encoding="utf-8",
            )
            ok2, errors2 = verify_run(root)
            self.assertFalse(ok2)
            self.assertTrue(any("desktop isolation" in e for e in errors2))

    def test_stale_pre_policy_and_missing_game_logs_fail_re_audit(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "no-policy"
            _write_clean_run(root, "demo", policy=None)
            ok, errs = verify_run(root)
            self.assertFalse(ok)
            self.assertTrue(any("runtimeWarningPolicy" in e for e in errs), errs)

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "no-game-logs"
            _write_clean_run(root, "demo", include_game_logs=False)
            ok, errs = verify_run(root)
            self.assertFalse(ok)
            self.assertTrue(any("serverInitialGameLog" in e for e in errs), errs)
            self.assertTrue(any("clientGameLog" in e for e in errs), errs)
            self.assertTrue(any("serverReopenGameLog" in e for e in errs), errs)

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "tampered-sha"
            _, _, manifest = _write_clean_run(root, "demo")
            Path(manifest["clientGameLog"]).write_text("[01:02:05] [Render thread/INFO] [minecraft/Minecraft]: altered\n", encoding="utf-8")
            ok, errs = verify_run(root)
            self.assertFalse(ok)
            self.assertTrue(any("SHA-256 mismatch" in e for e in errs), errs)

    def test_game_log_only_missing_model_and_datapack_warning_block_strict(self):
        cases = (
            ("clientGameLog", "[01:02:05] [Worker-Main-3/WARN] [net.minecraft.client.resources.model.ModelBakery/]: Unable to load model: 'demo:missing#inventory'"),
            ("serverInitialGameLog", "[01:02:03] [main/WARN] [net.minecraft.world.item.crafting.RecipeManager/]: Couldn't load recipe demo:bad"),
            ("serverReopenGameLog", "[01:02:04] [Server thread/ERROR] [net.minecraft.server.ServerAdvancementManager/]: Parsing error loading custom advancement demo:bad"),
        )
        for key, bad_line in cases:
            with self.subTest(log=key), tempfile.TemporaryDirectory() as tmp:
                kwargs = {
                    "client_game_log": bad_line + "\n" if key == "clientGameLog" else None,
                    "server_init_game_log": bad_line + "\n" if key == "serverInitialGameLog" else None,
                    "server_reopen_game_log": bad_line + "\n" if key == "serverReopenGameLog" else None,
                }
                root = Path(tmp)
                _write_clean_run(root, "demo", **kwargs)
                ok, errs, audit = verify_run_detailed(root)
                self.assertFalse(ok)
                self.assertTrue(any(f["log"] == "game" and f["logKey"] == key for f in audit["findings"]), audit["findings"])
                self.assertTrue(any("game-log-only" in e for e in errs), errs)

    def test_exact_vanilla_overload_passes_and_tampered_variants_fail(self):
        ok_console = "[01:02:03] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2092ms or 41 ticks behind\n"
        ok_game = "[23Dec2026 01:02:03.123] [Server thread/WARN] [net.minecraft.server.MinecraftServer/]: Can't keep up! Is the server overloaded? Running 2092ms or 41 ticks behind\n"
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _write_clean_run(root, "demo", server_init_log=ok_console, server_init_game_log=ok_game)
            ok, errs, audit = verify_run_detailed(root)
            self.assertTrue(ok, errs)
            self.assertEqual(audit["findingCount"], 0)
            self.assertEqual(
                [(c["log"], c["conditionId"]) for c in audit["allowedConditions"]],
                [("console", "vanilla-server-overload"), ("game", "vanilla-server-overload")],
            )

        # Game-log-only exact vanilla overload also passes
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _write_clean_run(root, "demo", server_init_game_log=ok_game)
            ok, errs, audit = verify_run_detailed(root)
            self.assertTrue(ok, errs)
            self.assertEqual(audit["allowedConditions"][0]["log"], "game")
            self.assertEqual(audit["allowedConditions"][0]["conditionId"], "vanilla-server-overload")

        # Spoofed game-log logger cannot hide behind a valid console overload line
        spoofed_game = "[23Dec2026 01:02:03.123] [Server thread/WARN] [com.evil.MinecraftServer/]: Can't keep up! Is the server overloaded? Running 2092ms or 41 ticks behind\n"
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _write_clean_run(root, "demo", server_init_log=ok_console, server_init_game_log=spoofed_game)
            ok, errs, audit = verify_run_detailed(root)
            self.assertFalse(ok, errs)
            self.assertTrue(any(f["log"] == "game" and "com.evil.MinecraftServer" in f["text"] for f in audit["findings"]), audit["findings"])

        bad_variants = (
            "[01:02:03] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2092ms or 41 ticks behind extra\n",
            "[01:02:03] [Server thread/ERROR] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2092ms or 41 ticks behind\n",
            "[01:02:03] [main/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2092ms or 41 ticks behind\n",
            "[01:02:03] [Server thread/WARN] [minecraft/OtherServer]: Can't keep up! Is the server overloaded? Running 2092ms or 41 ticks behind\n",
            "[01:02:03] [Server thread/WARN] [minecraft/MinecraftServer]: Server overloaded by 2092ms\n",
        )
        for bad in bad_variants:
            with self.subTest(bad=bad.strip()), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                _write_clean_run(root, "demo", server_init_log=bad, server_init_game_log=bad)
                ok, errs, audit = verify_run_detailed(root)
                self.assertFalse(ok)
                self.assertGreaterEqual(audit["findingCount"], 1, errs)

    def test_unknown_warnings_empty_sound_and_config_corrections_block(self):
        cases = (
            ("unknown-warn", "client_log", "[01:02:05] [Render thread/WARN] [demo/]: Something went wrong\n"),
            ("empty-sound", "client_log", "[01:02:05] [Render thread/WARN] [minecraft/SoundEngine]: Unable to play empty soundEvent: minecraft:entity.cod.ambient\n"),
            ("fml-config", "server_init_log", "[01:02:03] [main/WARN] [ne.mi.fm.lo.FMLConfig/CORE]: Configuration file C:\\x\\fml.toml is not correct. Correcting\n"),
            ("non-null-cfg", "server_init_log", "[01:02:03] [modloading-worker-0/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Incorrect key a.b was corrected from 1 to its default, 2. \n"),
            ("cfg-on-reopen", "server_reopen_log", "[01:02:04] [modloading-worker-0/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Incorrect key a.b was corrected from null to its default, 2. \n"),
            ("dead-sound-unpinned", "client_log", "[01:02:05] [Render thread/WARN] [minecraft/SoundEngine]: Missing sound for event: minecraft:item.goat_horn.play\n"),
            ("moved-too-quickly", "server_init_log", "[01:02:03] [Server thread/WARN] [minecraft/ServerGamePacketListenerImpl]: ModPorterProbe moved too quickly! -1.5,17.0,0.5\n"),
        )
        for label, field, line in cases:
            with self.subTest(case=label), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                _write_clean_run(root, "demo", **{field: line})
                ok, errs, audit = verify_run_detailed(root)
                self.assertFalse(ok, f"Expected {label} to fail")
                self.assertGreaterEqual(audit["findingCount"], 1, errs)

    def test_first_boot_spaced_config_key_allows_null_default_but_rejects_non_null(self):
        cfg_ok = (
            "[01:02:03] [Server thread/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Configuration file .\\world\\serverconfig\\demo-server.toml is not correct. Correcting\n"
            "[01:02:03] [Server thread/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Incorrect key Some Section.Allow Feature was corrected from null to its default, true. \n"
        )
        cfg_ok_game = (
            "[23Dec2026 01:02:03.000] [Server thread/WARN] [net.minecraftforge.common.ForgeConfigSpec/CORE]: Configuration file .\\world\\serverconfig\\demo-server.toml is not correct. Correcting\n"
            "[23Dec2026 01:02:03.000] [Server thread/WARN] [net.minecraftforge.common.ForgeConfigSpec/CORE]: Incorrect key Some Section.Allow Feature was corrected from null to its default, true. \n"
        )
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _write_clean_run(root, "demo", server_init_log=cfg_ok, server_init_game_log=cfg_ok_game)
            ok, errs, audit = verify_run_detailed(root)
            self.assertTrue(ok, errs)
            self.assertEqual(len(audit["allowedConditions"]), 4)

        cfg_bad = (
            "[01:02:03] [Server thread/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Configuration file .\\world\\serverconfig\\demo-server.toml is not correct. Correcting\n"
            "[01:02:03] [Server thread/WARN] [ne.mi.co.ForgeConfigSpec/CORE]: Incorrect key Some Section.Allow Feature was corrected from false to its default, true. \n"
        )
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _write_clean_run(root, "demo", server_init_log=cfg_bad, server_init_game_log=cfg_bad)
            ok, errs, audit = verify_run_detailed(root)
            self.assertFalse(ok)
            self.assertEqual(audit["findingCount"], 4, errs)

    def test_player_placement_mismatch_blocks(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _write_clean_run(root, "demo", player_placement=True, player_placements_count=1)
            ok, errs = verify_run(root)
            self.assertFalse(ok)
            self.assertTrue(any("player placement" in e for e in errs), errs)

    def _build_inherited_fixture(self, tmp: str):
        base_root = Path(tmp)
        res_entry = "data/demo/advancements/broken.json"
        res_bytes = b'{"criteria":{"c":{"trigger":"demo:broken"}}}'
        res_sha = hashlib.sha256(res_bytes).hexdigest()
        src_root = base_root / "src"
        src_res = src_root / res_entry
        src_res.parent.mkdir(parents=True, exist_ok=True)
        src_res.write_bytes(res_bytes)

        defect_console = "[main/ERROR] [minecraft/ServerAdvancementManager]: Parsing error loading custom advancement demo:broken: Invalid criterion trigger: demo:broken"
        defect_game = "[main/ERROR] [net.minecraft.server.ServerAdvancementManager/]: Parsing error loading custom advancement demo:broken: Invalid criterion trigger: demo:broken"
        tgt_dir = base_root / "target-run"
        base_dir = base_root / "baseline-run"
        _, tgt_jar, tgt_manifest = _write_clean_run(
            tgt_dir, "demo", {res_entry: res_bytes},
            server_init_log=f"[10:00:01] {defect_console}\n",
            server_init_game_log=f"[23Dec2026 10:00:01.100] {defect_game}\n",
            server_reopen_log=f"[10:05:01] {defect_console}\n",
            server_reopen_game_log=f"[23Dec2026 10:05:01.100] {defect_game}\n",
            is_baseline=False,
        )
        base_manifest_path, base_jar, base_manifest = _write_clean_run(
            base_dir, "demo", {res_entry: res_bytes},
            server_init_log=f"[06:00:01] {defect_console}\n",
            server_init_game_log=f"[23Dec2026 06:00:01.100] {defect_game}\n",
            server_reopen_log=f"[06:05:01] {defect_console}\n",
            server_reopen_game_log=f"[23Dec2026 06:05:01.100] {defect_game}\n",
            is_baseline=True,
        )
        evidence = {
            "schema": "modporter.inherited-1201-resource-defect.v2",
            "targetModId": "demo",
            "targetJarSha256": _sha256_file(tgt_jar),
            "baselineRun": {
                "manifestPath": str(base_manifest_path),
                "targetJarSha256": _sha256_file(base_jar),
            },
            "entries": [{
                "id": "demo-broken-advancement",
                "kind": "inherited-1201-resource-defect",
                "resources": [{
                    "entry": res_entry,
                    "sha256": res_sha,
                    "upstreamSourcePath": str(src_res),
                }],
                "logMatches": [
                    {
                        "logKey": lk,
                        "targetLines": [1],
                        "targetLogSha256": _sha256_file(Path(tgt_manifest[lk])),
                        "baselineLogKey": lk,
                        "baselineLines": [1],
                        "baselineLogSha256": _sha256_file(Path(base_manifest[lk])),
                    }
                    for lk in ("serverInitialLog", "serverInitialGameLog", "serverReopenLog", "serverReopenGameLog")
                ],
            }],
        }
        ev_path = base_root / "evidence.json"
        ev_path.write_text(json.dumps(evidence, indent=2), encoding="utf-8")
        return tgt_dir, base_dir, tgt_jar, base_jar, tgt_manifest, base_manifest, src_res, ev_path, evidence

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
        idx_path = assets_dir / "indexes" / "1.19.json"
        idx_path.parent.mkdir(parents=True, exist_ok=True)
        idx_path.write_bytes(idx_bytes)

        shader_contents = {
            "assets/minecraft/shaders/core/rendertype_entity_translucent_emissive.json": b'{"vertex":"test"}',
            "assets/minecraft/shaders/core/rendertype_entity_translucent_emissive.vsh": b"void main() {}",
            "assets/minecraft/shaders/core/rendertype_entity_translucent_emissive.fsh": b"void main() {}",
        }
        shader_hashes = {k: hashlib.sha256(v).hexdigest() for k, v in shader_contents.items()}
        client_jar = fg / "minecraft_repo" / "versions" / "1.19.2" / "client.jar"
        client_jar.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(client_jar, "w") as zf:
            for entry, data in shader_contents.items():
                zf.writestr(entry, data)
        jar_sha256 = _sha256_file(client_jar)

        run_dir = root / "run"
        _write_clean_run(
            run_dir,
            "demo",
            client_log=client_console,
            client_game_log=client_game,
            extra_manifest={"assetsDir": str(assets_dir), "assetIndex": "1.19"},
        )
        ctrl_dir = None
        if with_control:
            ctrl_dir = root / "vanilla-ctrl"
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
            _, _, cm = _write_clean_run(
                ctrl_dir,
                "demo",
                client_log=ctrl_c,
                client_game_log=ctrl_g,
                is_baseline=True,
                extra_manifest={
                    "vanillaControl": True,
                    "productionJar": None,
                    "targetJarSha256": None,
                    "targetJarRuntimePayloadSha256": None,
                    "extraModPayloads": [],
                    "assetsDir": str(assets_dir),
                    "assetIndex": "1.19",
                },
            )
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

    def test_inherited_baseline_separates_preexisting_upstream_and_passes(self):
        with tempfile.TemporaryDirectory() as tmp:
            tgt_dir, _, _, _, _, _, _, ev_path, _ = self._build_inherited_fixture(tmp)
            ok_default, errs_default = verify_run(tgt_dir)
            self.assertFalse(ok_default)
            self.assertEqual(len(errs_default), 4)

            ok_ev, errs_ev, audit = verify_run_detailed(tgt_dir, upstream_baseline_evidence=ev_path)
            self.assertTrue(ok_ev, errs_ev)
            self.assertTrue(audit["passed"])
            self.assertEqual(audit["findingCount"], 0)
            self.assertEqual(len(audit["preexistingUpstreamConditions"]), 4)
            self.assertEqual(len(audit["inheritedConditions"]), 4)
            self.assertTrue(all(f["blocksAcceptance"] is False for f in audit["preexistingUpstreamConditions"]))
            self.assertEqual(
                verify_main(["--run-dir", str(tgt_dir), "--upstream-baseline-evidence", str(ev_path)]),
                0,
            )

    def test_inherited_baseline_absent_resource_and_mipmap_positive_and_negative(self):
        with tempfile.TemporaryDirectory() as tmp:
            base_root = Path(tmp)
            src_root = base_root / "src"
            tex_rel = "assets/demo/textures/item/npot.png"
            tex_bytes = b"\x89PNG\r\n\x1a\nnpot"
            tex_path = src_root / tex_rel
            tex_path.parent.mkdir(parents=True, exist_ok=True)
            tex_path.write_bytes(tex_bytes)
            tex_sha = hashlib.sha256(tex_bytes).hexdigest()

            miss_c = "[Worker-Main-3/WARN] [minecraft/ModelBakery]: Unable to load model: 'demo:missing#inventory'"
            miss_g = "[Worker-Main-3/WARN] [net.minecraft.client.resources.model.ModelBakery/]: Unable to load model: 'demo:missing#inventory'"
            mip_b_c = "[Worker-Main-9/WARN] [minecraft/SpriteLoader]: Texture demo:item/npot with size 72x72 limits mip level from 4 to 3"
            mip_b_g = "[Worker-Main-9/WARN] [net.minecraft.client.renderer.texture.SpriteLoader/]: Texture demo:item/npot with size 72x72 limits mip level from 4 to 3"
            mip_t_c = "[Worker-Main-13/WARN] [minecraft/TextureAtlas]: Texture demo:item/npot with size 72x72 limits mip level from 4 to 3"
            mip_t_g = "[Worker-Main-13/WARN] [net.minecraft.client.renderer.texture.TextureAtlas/]: Texture demo:item/npot with size 72x72 limits mip level from 4 to 3"

            tgt_dir = base_root / "tgt"
            base_dir = base_root / "base"
            _, tgt_jar, tm = _write_clean_run(
                tgt_dir, "demo", {tex_rel: tex_bytes},
                client_log=f"[10:00:01] {miss_c}\n[10:00:02] {mip_t_c}\n",
                client_game_log=f"[23Dec2026 10:00:01.000] {miss_g}\n[23Dec2026 10:00:02.000] {mip_t_g}\n",
            )
            base_mp, base_jar, bm = _write_clean_run(
                base_dir, "demo", {tex_rel: tex_bytes},
                client_log=f"[06:00:01] {miss_c}\n[06:00:02] {mip_b_c}\n",
                client_game_log=f"[23Dec2026 06:00:01.000] {miss_g}\n[23Dec2026 06:00:02.000] {mip_b_g}\n",
                is_baseline=True,
            )
            ev = {
                "schema": "modporter.inherited-1201-resource-defect.v2",
                "targetModId": "demo",
                "targetJarSha256": _sha256_file(tgt_jar),
                "baselineRun": {"manifestPath": str(base_mp), "targetJarSha256": _sha256_file(base_jar)},
                "entries": [
                    {
                        "id": "demo-missing-model",
                        "kind": "inherited-1201-resource-defect",
                        "absentResources": [{"entry": "assets/demo/models/item/missing.json", "upstreamSourceRoot": str(src_root)}],
                        "logMatches": [
                            {"logKey": lk, "targetLines": [1], "targetLogSha256": _sha256_file(Path(tm[lk])),
                             "baselineLogKey": lk, "baselineLines": [1], "baselineLogSha256": _sha256_file(Path(bm[lk]))}
                            for lk in ("clientLog", "clientGameLog")
                        ],
                    },
                    {
                        "id": "demo-npot-mipmap",
                        "kind": "inherited-1201-texture-mipmap-defect",
                        "resources": [{"entry": tex_rel, "sha256": tex_sha, "upstreamSourcePath": str(tex_path)}],
                        "logMatches": [
                            {"logKey": lk, "targetLines": [2], "targetLogSha256": _sha256_file(Path(tm[lk])),
                             "baselineLogKey": lk, "baselineLines": [2], "baselineLogSha256": _sha256_file(Path(bm[lk]))}
                            for lk in ("clientLog", "clientGameLog")
                        ],
                    },
                ],
            }
            ev_path = base_root / "ev.json"
            ev_path.write_text(json.dumps(ev), encoding="utf-8")
            ok, errs, audit = verify_run_detailed(tgt_dir, upstream_baseline_evidence=ev_path)
            self.assertTrue(ok, errs)
            self.assertEqual(len(audit["preexistingUpstreamConditions"]), 4)

            # Negative: absentResource unexpectedly exists in source root
            present = src_root / "assets/demo/models/item/missing.json"
            present.parent.mkdir(parents=True, exist_ok=True)
            present.write_text("{}", encoding="utf-8")
            ok_bad, errs_bad = verify_run(tgt_dir, upstream_baseline_evidence=ev_path)
            self.assertFalse(ok_bad)
            self.assertTrue(any("unexpectedly exists" in e for e in errs_bad), errs_bad)
            present.unlink()

            # Negative: spoofed same-name logger for mipmap fails closed
            bad_c = Path(tm["clientLog"])
            bad_c.write_text(f"[10:00:01] {miss_c}\n[10:00:02] [Worker-Main-13/WARN] [com.evil.TextureAtlas/]: Texture demo:item/npot with size 72x72 limits mip level from 4 to 3\n", encoding="utf-8")
            tm["clientLogSha256"] = _sha256_file(bad_c)
            (tgt_dir / "run-manifest.json").write_text(json.dumps(tm), encoding="utf-8")
            ev["entries"][0]["logMatches"][0]["targetLogSha256"] = tm["clientLogSha256"]
            ev["entries"][1]["logMatches"][0]["targetLogSha256"] = tm["clientLogSha256"]
            ev_path.write_text(json.dumps(ev), encoding="utf-8")
            ok_sp, errs_sp = verify_run(tgt_dir, upstream_baseline_evidence=ev_path)
            self.assertFalse(ok_sp)
            self.assertTrue(any("do not match verbatim" in e for e in errs_sp), errs_sp)

    def test_inherited_baseline_rejects_behavioral_loss_count_increase_and_game_only(self):
        # Behavioral regression: placedBlockCount dropped below baseline
        with tempfile.TemporaryDirectory() as tmp:
            tgt_dir, base_dir, _, _, _, _, _, ev_path, _ = self._build_inherited_fixture(tmp)
            b_rec = base_dir / "srv-init.json"
            obj = json.loads(b_rec.read_text(encoding="utf-8"))
            obj["placedBlockCount"] = 5
            b_rec.write_text(json.dumps(obj), encoding="utf-8")
            br_rec = base_dir / "srv-reopen.json"
            robj = json.loads(br_rec.read_text(encoding="utf-8"))
            robj["placedBlockCount"] = 5
            br_rec.write_text(json.dumps(robj), encoding="utf-8")
            ok, errs = verify_run(tgt_dir, upstream_baseline_evidence=ev_path)
            self.assertFalse(ok)
            self.assertTrue(any("Behavioral regression" in e for e in errs), errs)

        # Increased occurrence count: target has 2 lines, baseline has 1
        with tempfile.TemporaryDirectory() as tmp:
            tgt_dir, _, _, _, tgt_m, _, _, ev_path, ev = self._build_inherited_fixture(tmp)
            tlog = Path(tgt_m["serverInitialLog"])
            tlog.write_text(tlog.read_text(encoding="utf-8") * 2, encoding="utf-8")
            tgt_m["serverInitialLogSha256"] = _sha256_file(tlog)
            (tgt_dir / "run-manifest.json").write_text(json.dumps(tgt_m), encoding="utf-8")
            ev["entries"][0]["logMatches"][0]["targetLogSha256"] = tgt_m["serverInitialLogSha256"]
            # Unattributed 2nd line must fail
            ev_path.write_text(json.dumps(ev), encoding="utf-8")
            self.assertFalse(verify_run(tgt_dir, upstream_baseline_evidence=ev_path)[0])
            # Claiming 2 targetLines against 1 baselineLine must also fail
            ev["entries"][0]["logMatches"][0]["targetLines"] = [1, 2]
            ev_path.write_text(json.dumps(ev), encoding="utf-8")
            ok, errs = verify_run(tgt_dir, upstream_baseline_evidence=ev_path)
            self.assertFalse(ok)
            self.assertTrue(any("fewer baseline lines" in e for e in errs), errs)

        # Unpaired game-log-only upstream match must fail
        with tempfile.TemporaryDirectory() as tmp:
            tgt_dir, _, _, _, _, _, _, ev_path, ev = self._build_inherited_fixture(tmp)
            ev["entries"][0]["logMatches"] = [m for m in ev["entries"][0]["logMatches"] if m["logKey"] != "serverInitialLog"]
            ev_path.write_text(json.dumps(ev), encoding="utf-8")
            ok, errs = verify_run(tgt_dir, upstream_baseline_evidence=ev_path)
            self.assertFalse(ok)
            self.assertTrue(any("paired equal console and game" in e for e in errs), errs)

    def test_inherited_baseline_rejects_tampered_resource_sha(self):
        with tempfile.TemporaryDirectory() as tmp:
            tgt_dir, _, _, _, _, _, src_res, ev_path, _ = self._build_inherited_fixture(tmp)
            src_res.write_bytes(b'{"criteria":{}}')
            ok, errs = verify_run(tgt_dir, upstream_baseline_evidence=ev_path)
            self.assertFalse(ok)
            self.assertTrue(any("resource SHA-256 mismatch" in e for e in errs), errs)

    def test_inherited_baseline_rejects_mismatched_log_line(self):
        with tempfile.TemporaryDirectory() as tmp:
            tgt_dir, _, _, _, _, base_manifest, _, ev_path, evidence = self._build_inherited_fixture(tmp)
            base_log = Path(base_manifest["serverInitialLog"])
            base_log.write_text("[06:00:01] [main/ERROR] [minecraft/ServerAdvancementManager]: Different line\n", encoding="utf-8")
            evidence["entries"][0]["logMatches"][0]["baselineLogSha256"] = _sha256_file(base_log)
            ev_path.write_text(json.dumps(evidence), encoding="utf-8")
            ok, errs = verify_run(tgt_dir, upstream_baseline_evidence=ev_path)
            self.assertFalse(ok)
            self.assertTrue(any("do not match verbatim" in e for e in errs), errs)

    def test_inherited_baseline_rejects_baseline_with_fatal_error(self):
        with tempfile.TemporaryDirectory() as tmp:
            tgt_dir, _, _, _, _, base_manifest, _, ev_path, _ = self._build_inherited_fixture(tmp)
            base_client_log = Path(base_manifest["clientLog"])
            base_client_log.write_text("[06:02:05] [main/ERROR] java.lang.NoClassDefFoundError: broken\n", encoding="utf-8")
            ok, errs = verify_run(tgt_dir, upstream_baseline_evidence=ev_path)
            self.assertFalse(ok)
            self.assertTrue(any("Baseline clientLog" in e and "fatal pattern" in e for e in errs), errs)

    def test_inherited_baseline_rejects_non_null_baseline_modporter_jar(self):
        with tempfile.TemporaryDirectory() as tmp:
            tgt_dir, base_dir, _, _, _, base_manifest, _, ev_path, _ = self._build_inherited_fixture(tmp)
            base_manifest["modporterJar"] = "ported.jar"
            (base_dir / "run-manifest.json").write_text(json.dumps(base_manifest), encoding="utf-8")
            ok, errs = verify_run(tgt_dir, upstream_baseline_evidence=ev_path)
            self.assertFalse(ok)
            self.assertTrue(any("unmodified upstream 1.20.1" in e for e in errs), errs)

    def test_inherited_baseline_rejects_wrong_target_jar_sha(self):
        with tempfile.TemporaryDirectory() as tmp:
            tgt_dir, _, _, _, _, _, _, ev_path, evidence = self._build_inherited_fixture(tmp)
            evidence["targetJarSha256"] = "f" * 64
            ev_path.write_text(json.dumps(evidence), encoding="utf-8")
            ok, errs = verify_run(tgt_dir, upstream_baseline_evidence=ev_path)
            self.assertFalse(ok)
            self.assertTrue(any("targetJarSha256 mismatch" in e for e in errs), errs)

    def test_vanilla_resource_defects_separate_cleanly_and_reject_violations(self):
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
        # Positive control with AND without --vanilla-control-run
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            run_dir, ctrl_dir, patches = self._build_vanilla_fixture(root, client_console=cli_c, client_game=cli_g, with_control=True)
            with mock.patch.multiple(verifier_mod, **patches):
                out_json = root / "audit.json"
                self.assertEqual(verify_main(["--run-dir", str(run_dir), "--vanilla-control-run", str(ctrl_dir), "--json-out", str(out_json)]), 0)
                audit = json.loads(out_json.read_text(encoding="utf-8"))
                self.assertTrue(audit["passed"])
                self.assertEqual(audit["findingCount"], 0)
                self.assertEqual(audit["environmentNotices"], [])
                self.assertEqual(len(audit["preexistingVanillaConditions"]), 6)
                self.assertIsNotNone(audit["vanillaControlEvidence"])

                # Also passes without --vanilla-control-run when count is exact 1+1
                self.assertEqual(verify_main(["--run-dir", str(run_dir), "--json-out", str(root / "audit-noctrl.json")]), 0)

                # Negative: tampered vanilla control with vanillaControl=False fails
                cm_path = ctrl_dir / "run-manifest.json"
                cm = json.loads(cm_path.read_text(encoding="utf-8"))
                cm["vanillaControl"] = False
                cm_path.write_text(json.dumps(cm), encoding="utf-8")
                self.assertEqual(verify_main(["--run-dir", str(run_dir), "--vanilla-control-run", str(ctrl_dir)]), 1)

                # Negative: mod overriding sounds.json & shader revokes vanilla qualification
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

        # Negative: count increase (2+2), console/game mismatch (2+1), game-log-only (0+1), spoofed same-name logger
        bad_cases = (
            ("double-count", cli_c + cli_c.splitlines()[0] + "\n", cli_g + cli_g.splitlines()[0] + "\n"),
            ("mismatch-count", cli_c + cli_c.splitlines()[0] + "\n", cli_g),
            ("game-log-only", "[01:02:05] [Render thread/INFO] [minecraft/Minecraft]: ok\n", cli_g.splitlines()[0] + "\n"),
            ("spoofed-logger", "[01:02:05] [Render thread/WARN] [com.evil.SoundEngine/]: Missing sound for event: minecraft:item.goat_horn.play\n",
             "[23Dec2026 01:02:05.100] [Render thread/WARN] [com.evil.SoundEngine/]: Missing sound for event: minecraft:item.goat_horn.play\n"),
        )
        for label, bc, bg in bad_cases:
            with self.subTest(case=label), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                run_dir, ctrl_dir, patches = self._build_vanilla_fixture(root, client_console=bc, client_game=bg, with_control=True)
                with mock.patch.multiple(verifier_mod, **patches):
                    self.assertEqual(verify_main(["--run-dir", str(run_dir), "--vanilla-control-run", str(ctrl_dir)]), 1)

    def test_cli_subprocess_positive_and_negative_controls(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            # Positive control: exact vanilla overload in both console & game logs passes CLI exit 0.
            pos_dir = root / "pos"
            ok_console = "[01:02:03] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2092ms or 41 ticks behind\n"
            ok_game = "[23Dec2026 01:02:03.123] [Server thread/WARN] [net.minecraft.server.MinecraftServer/]: Can't keep up! Is the server overloaded? Running 2092ms or 41 ticks behind\n"
            _write_clean_run(pos_dir, "demo", server_init_log=ok_console, server_init_game_log=ok_game)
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

            # Negative control: unpinned vanilla lines without assets fail CLI exit 1.
            van_dir = root / "vanilla"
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
            _write_clean_run(van_dir, "demo", client_log=cli_c, client_game_log=cli_g)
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
                    server_init_log="[01:02:03] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2092ms or 41 ticks behind extra\n",
                )),
                ("game-log-only-model", dict(
                    client_game_log="[23Dec2026 01:02:05.100] [Worker-Main-1/WARN] [net.minecraft.client.resources.model.ModelBakery/]: Unable to load model: 'demo:missing#inventory'\n",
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
                    nd = root / name
                    _write_clean_run(nd, "demo", **kwargs)
                    nout = root / f"{name}.json"
                    nproc = subprocess.run(
                        [sys.executable, "-B", str(VERIFIER_SCRIPT), "--run-dir", str(nd), "--json-out", str(nout)],
                        capture_output=True, text=True,
                    )
                    self.assertEqual(nproc.returncode, 1, f"{name} unexpectedly passed")
                    self.assertFalse(json.loads(nout.read_text(encoding="utf-8"))["passed"])

            # Positive CLI subprocess with verified --upstream-baseline-evidence
            inh_root = root / "inh"
            inh_tgt, _, _, _, _, _, _, inh_ev, _ = self._build_inherited_fixture(str(inh_root))
            inh_out = root / "inh.json"
            inh_proc = subprocess.run(
                [
                    sys.executable, "-B", str(VERIFIER_SCRIPT),
                    "--run-dir", str(inh_tgt),
                    "--upstream-baseline-evidence", str(inh_ev),
                    "--json-out", str(inh_out),
                ],
                capture_output=True, text=True,
            )
            self.assertEqual(inh_proc.returncode, 0, inh_proc.stderr)
            inh_audit = json.loads(inh_out.read_text(encoding="utf-8"))
            self.assertTrue(inh_audit["passed"])
            self.assertEqual(inh_audit["findingCount"], 0)
            self.assertEqual(len(inh_audit["preexistingUpstreamConditions"]), 4)

    def test_independent_severity_blocks_missing_thread_logger_and_nonstandard_prefixes(self):
        info_line = "[01:02:05] [Render thread/INFO] [minecraft/Minecraft]: ok\n"
        # Exact user reproduction: normal INFO + newline + [ERROR] Missing model example:orb
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _write_clean_run(root, "demo", client_log=info_line, client_game_log=info_line + "[ERROR] Missing model example:orb\n")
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
                with self.subTest(line=bad_line, mode=mode), tempfile.TemporaryDirectory() as tmp:
                    root = Path(tmp)
                    if mode == "console-only":
                        _write_clean_run(root, "demo", client_log=info_line + bad_line + "\n", client_game_log=info_line)
                    else:
                        _write_clean_run(root, "demo", client_log=info_line, client_game_log=info_line + bad_line + "\n")
                    ok, errs, audit = verify_run_detailed(root)
                    self.assertFalse(ok, f"Expected failure for {mode}: {bad_line!r}")
                    self.assertEqual(audit["findingCount"], 1, errs)
                    self.assertEqual(audit["findings"][0]["severity"], exp_sev, audit["findings"])
                    self.assertEqual(audit["findings"][0]["log"], "console" if mode == "console-only" else "game")

        # Exact Log4j2 non-TTY notice allowed on console ONLY, rejected on game log.
        non_tty = "2026-12-23 19:20:20,477 main WARN Advanced terminal features are not available in this environment\n"
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _write_clean_run(root, "demo", server_init_log=non_tty + info_line, server_init_game_log=info_line)
            ok, errs, audit = verify_run_detailed(root)
            self.assertTrue(ok, errs)
            self.assertEqual([c["conditionId"] for c in audit["allowedConditions"]], ["log4j-non-tty-terminal-notice"])

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _write_clean_run(root, "demo", client_log=info_line, client_game_log=non_tty + info_line)
            ok, errs, audit = verify_run_detailed(root)
            self.assertFalse(ok, errs)
            self.assertEqual(audit["findingCount"], 1)
            self.assertEqual(audit["findings"][0]["logKey"], "clientGameLog")

    def test_six_tampering_attacks_cross_sample_stale_jar_and_missing_behavior(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            conv_a = base / "conv-a"
            conv_b = base / "conv-b"
            run_a = base / "run-a"
            run_b = base / "run-b"

            _, prod_a, manifest_a = _write_clean_run(run_a, "moda")
            _, prod_b, manifest_b = _write_clean_run(run_b, "modb", port=41235)

            # Build realistic converted_dir/build/libs + build/classes/java/main (remapped official bytes != SRG prod_a bytes)
            for conv_dir, prod_src, ud_src in (
                (conv_a, prod_a, run_a / "target-userdev.jar"),
                (conv_b, prod_b, run_b / "target-userdev.jar"),
            ):
                libs = conv_dir / "build" / "libs"
                cls_dir = conv_dir / "build" / "classes" / "java" / "main" / "com" / "example"
                libs.mkdir(parents=True, exist_ok=True)
                cls_dir.mkdir(parents=True, exist_ok=True)
                shutil.copy2(prod_src, libs / "mod.jar")
                with zipfile.ZipFile(ud_src, "r") as zf:
                    (cls_dir / "DemoMod.class").write_bytes(zf.read("com/example/DemoMod.class"))
            manifest_a["productionJar"] = str(conv_a / "build" / "libs" / "mod.jar")
            manifest_a["targetProject"] = str(conv_a)
            (run_a / "run-manifest.json").write_text(json.dumps(manifest_a), encoding="utf-8")

            manifest_b["productionJar"] = str(conv_b / "build" / "libs" / "mod.jar")
            manifest_b["targetProject"] = str(conv_b)
            (run_b / "run-manifest.json").write_text(json.dumps(manifest_b), encoding="utf-8")

            def copy_manifest_and_mods(dst: Path) -> Path:
                dst.mkdir(parents=True, exist_ok=True)
                shutil.copy2(run_a / "run-manifest.json", dst / "run-manifest.json")
                shutil.copy2(run_a / "target-userdev.jar", dst / "target-userdev.jar")
                for side in ("server", "client"):
                    s_dst = dst / "runtime" / side / "mods"
                    s_dst.mkdir(parents=True, exist_ok=True)
                    shutil.copy2(run_a / "runtime" / side / "mods" / "target-userdev.jar", s_dst / "target-userdev.jar")
                return dst

            # Original copy with real external logs/receipts + remapped .class bytes MUST pass
            orig = copy_manifest_and_mods(base / "orig")
            ok, errs, audit = verify_run_detailed(orig, converted_dir=conv_a)
            self.assertTrue(ok, errs)
            self.assertEqual(audit["targetUserdevJarSha256"], _sha256_file(run_a / "target-userdev.jar"))

            # (1) Delete target-userdev.jar from both runtime sides
            t1 = copy_manifest_and_mods(base / "t1")
            (t1 / "runtime" / "client" / "mods" / "target-userdev.jar").unlink()
            (t1 / "runtime" / "server" / "mods" / "target-userdev.jar").unlink()
            self.assertFalse(verify_run(t1, converted_dir=conv_a)[0])

            # (2) Swap only client target-userdev.jar to mod B
            t2 = copy_manifest_and_mods(base / "t2")
            shutil.copy2(run_b / "target-userdev.jar", t2 / "runtime" / "client" / "mods" / "target-userdev.jar")
            self.assertFalse(verify_run(t2, converted_dir=conv_a)[0])

            # (3) Swap root + both runtime target-userdev.jar to mod B
            t3 = copy_manifest_and_mods(base / "t3")
            shutil.copy2(run_b / "target-userdev.jar", t3 / "target-userdev.jar")
            shutil.copy2(run_b / "target-userdev.jar", t3 / "runtime" / "client" / "mods" / "target-userdev.jar")
            shutil.copy2(run_b / "target-userdev.jar", t3 / "runtime" / "server" / "mods" / "target-userdev.jar")
            self.assertFalse(verify_run(t3, converted_dir=conv_a)[0])

            # (4) Zero out / delete runtimeKey
            t4 = copy_manifest_and_mods(base / "t4")
            m4 = json.loads((t4 / "run-manifest.json").read_text(encoding="utf-8"))
            m4["runtimeKey"] = "0" * 64
            (t4 / "run-manifest.json").write_text(json.dumps(m4), encoding="utf-8")
            self.assertFalse(verify_run(t4, converted_dir=conv_a)[0])
            del m4["runtimeKey"]
            (t4 / "run-manifest.json").write_text(json.dumps(m4), encoding="utf-8")
            self.assertFalse(verify_run(t4, converted_dir=conv_a)[0])

            # (5) Replace 3 receipts with mod B receipts
            t5 = copy_manifest_and_mods(base / "t5")
            m5 = json.loads((t5 / "run-manifest.json").read_text(encoding="utf-8"))
            for rk in ("serverInitialReceipt", "serverReopenReceipt", "clientReceipt"):
                m5[rk] = manifest_b[rk]
            (t5 / "run-manifest.json").write_text(json.dumps(m5), encoding="utf-8")
            self.assertFalse(verify_run(t5, converted_dir=conv_a)[0])

            # (6) Replace productionJar + SHA + payload with mod B
            t6 = copy_manifest_and_mods(base / "t6")
            m6 = json.loads((t6 / "run-manifest.json").read_text(encoding="utf-8"))
            m6["productionJar"] = manifest_b["productionJar"]
            m6["targetJarSha256"] = manifest_b["targetJarSha256"]
            m6["targetJarRuntimePayloadSha256"] = manifest_b["targetJarRuntimePayloadSha256"]
            (t6 / "run-manifest.json").write_text(json.dumps(m6), encoding="utf-8")
            self.assertFalse(verify_run(t6, converted_dir=conv_a)[0])

            # Cross-sample swap: valid mod B run paired with mod A converted_dir MUST fail
            self.assertFalse(verify_run(run_b, converted_dir=conv_a)[0])

            # Same-name stale JAR: compiled class bytes differ from target-userdev.jar
            (conv_a / "build" / "classes" / "java" / "main" / "com" / "example" / "DemoMod.class").write_bytes(
                b"\xca\xfe\xba\xbe\x00\x00\x00\x3dstale-bytes"
            )
            self.assertFalse(verify_run(orig, converted_dir=conv_a)[0])

    def test_client_only_acceptance_contract_and_missing_behavior(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            co_dir = base / "co"
            _, co_prod, co_manifest = _write_clean_run(co_dir, "clientmod", client_only=True)
            contract_path = base / "contract.json"
            contract = {
                "schema": "modporter.forge1192-acceptance-contract.v1",
                "route": "forge-1.20.1-to-forge-1.19.2",
                "targetModIds": ["clientmod"],
                "playerPlacement": False,
                "clientOnlyTarget": True,
                "orderedExtraModPayloads": [],
                "productionJarSha256": _sha256_file(co_prod),
                "productionJarRuntimePayloadSha256": runtime_payload(co_prod),
                "targetUserdevJarSha256": _sha256_file(co_dir / "target-userdev.jar"),
                "targetUserdevJarRuntimePayloadSha256": runtime_payload(co_dir / "target-userdev.jar"),
            }
            contract_path.write_text(json.dumps(contract), encoding="utf-8")
            ok, errs, audit = verify_run_detailed(
                co_dir,
                acceptance_contract=contract_path,
                expected_production_jar=co_prod,
                expected_target_userdev_jar=co_dir / "target-userdev.jar",
                expected_target_mod_ids=["clientmod"],
            )
            self.assertTrue(ok, errs)
            self.assertIsNotNone(audit["acceptanceContractEvidence"])

            # Reject wrong expected_target_mod_ids
            self.assertFalse(verify_run(co_dir, expected_target_mod_ids=["other"])[0])

            # Reject target-userdev.jar placed on server for client-only mod
            shutil.copy2(co_dir / "target-userdev.jar", co_dir / "runtime" / "server" / "mods" / "target-userdev.jar")
            self.assertFalse(verify_run(co_dir, acceptance_contract=contract_path)[0])
            (co_dir / "runtime" / "server" / "mods" / "target-userdev.jar").unlink()

            # Missing join log line fails
            bad_join = base / "bad-join"
            _, _, bm = _write_clean_run(bad_join, "demo")
            l1 = Path(bm["serverInitialLog"])
            l1.write_text(l1.read_text(encoding="utf-8").replace("ModPorterProbe joined the game", "nobody joined"), encoding="utf-8")
            bm["serverInitialLogSha256"] = _sha256_file(l1)
            (bad_join / "run-manifest.json").write_text(json.dumps(bm), encoding="utf-8")
            self.assertFalse(verify_run(bad_join)[0])

            # Client inputActionsExecuted mismatch fails
            bad_inp = base / "bad-inp"
            _, _, im = _write_clean_run(bad_inp, "demo")
            cp = Path(im["clientReceipt"])
            co = json.loads(cp.read_text(encoding="utf-8"))
            co["inputActionsExecuted"] = 0
            cp.write_text(json.dumps(co), encoding="utf-8")
            self.assertFalse(verify_run(bad_inp)[0])

            # Foreign namespace in placed-state.json fails
            bad_ps = base / "bad-ps"
            _write_clean_run(bad_ps, "demo")
            ps = json.loads((bad_ps / "placed-state.json").read_text(encoding="utf-8"))
            ps["items"] = ["evil:item_0"]
            (bad_ps / "placed-state.json").write_text(json.dumps(ps), encoding="utf-8")
            self.assertFalse(verify_run(bad_ps)[0])

    def test_no_machine_specific_paths_in_backport_scripts_and_doc(self):
        repo_root = Path(__file__).resolve().parents[2]
        forbidden = (
            r"(?i)\b[A-Z]:[\\/]+(?:modporter(?:[\\/]|-)|Users[\\/]|\.gradle[\\/])",
            r"(?i)\bmodporter-\d{4}-to-\d{4}(?:-work)?\b",
        )
        targets = (
            "scripts/verify_forge1192_backport_world.py",
            "scripts/verify_forge1201_world.py",
            "scripts/run_forge1192_backport_world.py",
            "scripts/run_forge1201_world.py",
            "scripts/build_forge1192_backport_srg_table.py",
            "scripts/tests/test_forge1192_backport_world.py",
            "scripts/tests/test_forge1201_world.py",
            "docs/forge1192-backport-world-validation.md",
        )
        for rel in targets:
            text = (repo_root / rel).read_text(encoding="utf-8")
            for token in forbidden:
                self.assertNotRegex(text, token, f"Machine-specific path found in {rel}")


if __name__ == "__main__":
    unittest.main()
