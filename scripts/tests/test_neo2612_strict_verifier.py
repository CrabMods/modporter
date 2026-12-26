"""Unit tests and negative counterexamples for Hop 1 standalone Strict receipt verifier."""

from __future__ import annotations

import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile

REPO_ROOT = Path(__file__).resolve().parents[2]
VAL_DIR = REPO_ROOT / "backends/neoforge-26.1.2-to-neoforge-1.21.1/validation"
SCRIPTS_DIR = REPO_ROOT / "scripts"
for p in (VAL_DIR, SCRIPTS_DIR):
    if str(p) not in sys.path:
        sys.path.insert(0, str(p))

import strict_artifacts
import verify_dimension_gate as dim_gate
import verify_strict_receipt as verifier

HOP1_DIR = REPO_ROOT / ".modporter/backport-validation/hop1"
TEST_UUID = "380df991-f603-344c-a090-369bad2a924a"
ITEM_UUID = "03492567-6db7-4fc1-b749-9c9aa3d6a400"

LAG_CONSOLE = "[12:00:01] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2295ms or 45 ticks behind"
LAG_GAME = "[23Dec2026 12:00:01.123] [Server thread/WARN] [net.minecraft.server.MinecraftServer/]: Can't keep up! Is the server overloaded? Running 2295ms or 45 ticks behind"


def _sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def _make_jar(path: Path, *, mod_id: str = "demo", extra_toml: str = "", marker: str = "v1") -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    toml = (
        f'license="MIT"\n[[mods]]\nmodId="{mod_id}"\nversion="1.0.0"\n'
        f'[[dependencies.{mod_id}]]\nmodId="neoforge"\ntype="required"\nversionRange="[21.1,)"\n'
        + extra_toml
    )
    with zipfile.ZipFile(path, "w") as zf:
        zf.writestr("META-INF/neoforge.mods.toml", toml)
        zf.writestr(f"assets/{mod_id}/marker.txt", marker)
    return path


def _make_fixture(
    root: Path,
    *,
    mod_id: str = "demo",
    extra_toml: str = "",
    deps: list[dict] | None = None,
    extra_boot1_console: str = "",
    extra_boot1_game: str = "",
    extra_reload_game: str = "",
    extra_client_console: str = "",
    extra_client_game: str = "",
    gametest_console: str | None = None,
    gametest_game: str | None = None,
) -> Path:
    run_dir = root / "strict"
    logs = run_dir / "logs"
    arts = run_dir / "artifacts"
    logs.mkdir(parents=True, exist_ok=True)
    arts.mkdir(parents=True, exist_ok=True)

    jar = _make_jar(arts / f"{mod_id}-1.0.0.jar", mod_id=mod_id, extra_toml=extra_toml)
    producer = _make_jar(root / "producer.jar", mod_id="modporter", marker="producer")

    build_log = logs / "build.log"
    build_log.write_text("BUILD SUCCESSFUL\n", encoding="utf-8")
    boot1_log = logs / "server-boot1.log"
    boot1_log.write_text(
        f"Loading mod {mod_id}\nDone (1.23s)! For help, type \"help\"\n" + extra_boot1_console, encoding="utf-8"
    )
    boot1_game = logs / "server-boot1-latest.log"
    boot1_game.write_text(
        f"Loading mod {mod_id}\nDone (1.23s)! For help, type \"help\"\n" + extra_boot1_game, encoding="utf-8"
    )
    reload_log = logs / "server-reload.log"
    reload_log.write_text(
        f"Loading mod {mod_id}\nDone (0.91s)! For help, type \"help\"\n", encoding="utf-8"
    )
    reload_game = logs / "server-reload-latest.log"
    reload_game.write_text(
        f"Loading mod {mod_id}\nDone (0.91s)! For help, type \"help\"\n" + extra_reload_game, encoding="utf-8"
    )

    dim_begin = "[]"
    dim_pass = json.dumps({
        "dimensions": [],
        "origin": "minecraft:overworld",
        "player": TEST_UUID,
        "returned": True,
        "schema": "modporter.dimension-visits.v1",
        "spawningRestored": True,
        "visits": {},
    }, separators=(",", ":"))
    inv = {"BLOCK": [], "ITEM": [f"{mod_id}:wand"], "MOB": []}
    obs_entry = {
        "clientLoaded": True,
        "held": True,
        "inputs": ["ATTACK_AIR", "ATTACK_BLOCK", "ATTACK_ENTITY", "USE_AIR", "USE_ENTITY", "USE_BLOCK"],
        "onGround": True,
        "serverTicks": 2,
        "uuid": ITEM_UUID,
    }
    content_begin = json.dumps(inv, separators=(",", ":"))
    content_sample = json.dumps(obs_entry, separators=(",", ":"))
    content_lines = (
        f"Loading mod {mod_id}\n"
        f"[ModPorterDimensions] BEGIN {dim_begin}\n"
        f"[ModPorterContent] BEGIN {mod_id} {content_begin}\n"
        f"[ModPorterContent] CHECK ITEM {mod_id}:wand\n"
        f"[ModPorterContent] OK ITEM/{mod_id}:wand {content_sample}\n"
        f"[ModPorterContent] RESTORED {mod_id} {TEST_UUID}\n"
        f"[ModPorterContent] PASS {mod_id} 1\n"
        f"[ModPorterDimensions] PASS {dim_pass}\n"
    )
    console_log = logs / "client-world-console.log"
    console_log.write_text(
        content_lines + "[ModPorterBenchmark] Creative tab browse complete\n" + extra_client_console,
        encoding="utf-8",
    )
    game_log = logs / "client-world-latest.log"
    game_log.write_text(content_lines + extra_client_game, encoding="utf-8")

    dim_data = dim_gate.verify([console_log, game_log], [jar], namespace=mod_id)
    dim_receipt = run_dir / "dimension-receipt.json"
    dim_receipt.write_text(json.dumps(dim_data, indent=2, sort_keys=True) + "\n", encoding="utf-8")

    receipt: dict = {
        "schema": "modporter.hop1-strict.v2",
        "project": str(root / "proj"),
        "modId": mod_id,
        "javaHome": r"C:\Program Files\Java\jdk-21",
        "scenario": {"route": "neoforge-26.1.2-to-neoforge-1.21.1", "minecraft": "1.21.1", "neoforge": "21.1.230", "javaMajor": 21},
        "orderedDependencies": deps if deps is not None else [],
        "producerJar": str(producer),
        "producerSha256": _sha256(producer),
        "build": {
            "passed": True,
            "exitCode": 0,
            "log": str(build_log),
            "logSha256": _sha256(build_log),
            "jars": [{
                "name": jar.name,
                "path": str(jar),
                "sha256": _sha256(jar),
                "runtimePayloadSha256": strict_artifacts.runtime_payload(jar),
                "bytes": jar.stat().st_size,
            }],
        },
        "serverBoot1": {
            "passed": True,
            "reachedDone": True,
            "exitCode": 0,
            "worldSaved": True,
            "port": 40001,
            "log": str(boot1_log),
            "logSha256": _sha256(boot1_log),
            "gameLog": str(boot1_game),
            "gameLogSha256": _sha256(boot1_game),
            "issues": [],
        },
        "serverReload": {
            "passed": True,
            "reachedDone": True,
            "exitCode": 0,
            "worldSaved": True,
            "port": 40002,
            "log": str(reload_log),
            "logSha256": _sha256(reload_log),
            "gameLog": str(reload_game),
            "gameLogSha256": _sha256(reload_game),
            "issues": [],
        },
        "clientWorld": {
            "passed": True,
            "timedOut": False,
            "exitCode": 0,
            "creativeBrowsePassed": True,
            "dimensionVerifierPassed": True,
            "dimensionVerifierError": None,
            "dimensionReceipt": {
                "path": str(dim_receipt),
                "sha256": _sha256(dim_receipt),
                "dimensions": [],
                "blocks": 0,
                "items": 1,
                "mobs": 0,
                "observations": 1,
            },
            "consoleLog": str(console_log),
            "consoleLogSha256": _sha256(console_log),
            "gameLog": str(game_log),
            "gameLogSha256": _sha256(game_log),
            "issues": [],
        },
        "passed": True,
    }
    if gametest_console is not None or gametest_game is not None:
        gt_c = logs / "gametest-console.log"
        gt_g = logs / "gametest-latest.log"
        gt_c.write_text(f"Loading mod {mod_id}\n" + (gametest_console or ""), encoding="utf-8")
        gt_g.write_text(f"Loading mod {mod_id}\n" + (gametest_game or ""), encoding="utf-8")
        receipt["gameTest"] = {
            "passed": True,
            "exitCode": 0,
            "consoleLog": str(gt_c),
            "consoleLogSha256": _sha256(gt_c),
            "gameLog": str(gt_g),
            "gameLogSha256": _sha256(gt_g),
        }
    (run_dir / "strict-receipt.json").write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    return run_dir


class Hop1StrictVerifierTest(unittest.TestCase):
    def test_synthetic_positive_and_exact_vanilla_overload_pass(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_fixture(
                Path(td),
                extra_boot1_console=LAG_CONSOLE + "\n",
                extra_boot1_game=LAG_GAME + "\n",
                gametest_console=LAG_CONSOLE + "\n",
                gametest_game=LAG_GAME + "\n",
            )
            res = verifier.audit_run(
                run_dir, expected_mod_id="demo", expected_producer_jar=Path(td) / "producer.jar"
            )
            self.assertTrue(res["passed"], res["errors"])
            self.assertEqual(
                sum(1 for b in res["baselineAllowed"] if b["rule"] == "vanilla-server-overload-warning"),
                4,
                res["baselineAllowed"],
            )
            sha = _sha256(run_dir / "strict-receipt.json")
            ok_reuse, errs_reuse = verifier.verify_cached_reuse("k1", "k1", run_dir, sha)
            self.assertTrue(ok_reuse, errs_reuse)

    def test_real_old_v3_receipts_fail_under_strict_log_policy(self) -> None:
        for name, mod_id in (("cowtools-strict-v3", "cow_tools"), ("mpl-strict-v3", "player_presence_logger")):
            d = HOP1_DIR / name
            if not (d / "strict-receipt.json").is_file():
                continue
            ok, errs = verifier.verify_run(d, expected_mod_id=mod_id)
            self.assertFalse(ok, f"Expected old {name} to fail new strict log verifier")
            self.assertTrue(any("Simulation Distance" in e for e in errs), errs)
            self.assertTrue(any("server-boot1-latest.log" in e for e in errs), errs)
            sha = _sha256(d / "strict-receipt.json")
            ok_reuse, _ = verifier.verify_cached_reuse("k", "k", d, sha)
            self.assertFalse(ok_reuse, f"Old cached {name} must fail reuse verification")

    def test_forged_overload_variants_fail_direct_and_reuse(self) -> None:
        bad_lines = (
            LAG_CONSOLE + " extra",
            LAG_CONSOLE.replace("overloaded?", "overloaded!"),
            LAG_CONSOLE.replace("Server thread", "Worker-Main-3"),
            LAG_CONSOLE.replace("minecraft/MinecraftServer", "example/Example"),
            LAG_CONSOLE.replace("/WARN]", "/ERROR]"),
            LAG_CONSOLE.replace("2295ms", "manyms"),
        )
        for bad in bad_lines:
            with self.subTest(line=bad), tempfile.TemporaryDirectory() as td:
                run_dir = _make_fixture(Path(td), extra_boot1_console=bad + "\n")
                ok, errs = verifier.verify_run(run_dir)
                self.assertFalse(ok)
                self.assertTrue(errs)
                ok_reuse, _ = verifier.verify_cached_reuse("k", "k", run_dir, _sha256(run_dir / "strict-receipt.json"))
                self.assertFalse(ok_reuse)

    def test_game_log_only_missing_model_fails_direct_and_reuse(self) -> None:
        msg = "[23Dec2026 12:00:02.000] [Render thread/WARN] [net.minecraft.client.resources.model.ModelManager/]: Missing model for variant: 'demo:block#facing=north'\n"
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_fixture(Path(td), extra_client_game=msg)
            ok, errs = verifier.verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("client-world-latest.log" in e and "Missing model" in e for e in errs), errs)
            ok_reuse, _ = verifier.verify_cached_reuse("k", "k", run_dir, _sha256(run_dir / "strict-receipt.json"))
            self.assertFalse(ok_reuse)

    def test_upstream_and_functional_warnings_block_strict_and_reuse(self) -> None:
        cases = (
            ("missing_subtitle", "[23Dec2026 12:00:02.000] [Render thread/ERROR] [net.minecraft.client.sounds.SoundManager/]: Missing subtitle translation{key='demo.sub', args=[]} for sound event: demo:hit"),
            ("empty_sound", "[23Dec2026 12:00:02.000] [Render thread/WARN] [net.minecraft.client.sounds.SoundEngine/]: Unable to play empty soundEvent: minecraft:entity.puffer_fish.sting"),
            ("missing_sound_event", "[23Dec2026 12:00:02.000] [Render thread/WARN] [net.minecraft.client.sounds.SoundEngine/]: Missing sound for event: demo:custom_sound"),
            ("options_error", "[23Dec2026 12:00:02.000] [Render thread/ERROR] [net.minecraft.client.Options/]: Error parsing option value 4 for option Simulation Distance: Value 4 outside of range [5:33]"),
            ("unknown_warn", "[23Dec2026 12:00:02.000] [Server thread/WARN] [demo/Demo]: Something unexpected happened"),
            ("vanilla_goat_horn_play", "[23Dec2026 12:00:02.000] [Render thread/WARN] [net.minecraft.client.sounds.SoundEngine/]: Missing sound for event: minecraft:item.goat_horn.play"),
            ("vanilla_goat_horn_break", "[23Dec2026 12:00:02.000] [Render thread/WARN] [net.minecraft.client.sounds.SoundEngine/]: Missing sound for event: minecraft:entity.goat.screaming.horn_break"),
            ("vanilla_shader_sampler2", "[23Dec2026 12:00:02.000] [Render thread/WARN] [net.minecraft.client.renderer.ShaderInstance/]: Shader rendertype_entity_translucent_emissive could not find sampler named Sampler2 in the specified shader program."),
            ("vanilla_teleport_ambiguity", "[23Dec2026 12:00:02.000] [main/WARN] [net.minecraft.commands.Commands/]: Ambiguity between arguments [teleport, location] and [teleport, destination] with inputs: [0.1 -0.5 .9, 0 0 0]"),
        )
        for label, line in cases:
            with self.subTest(case=label), tempfile.TemporaryDirectory() as td:
                run_dir = _make_fixture(Path(td), extra_client_game=line + "\n")
                ok, errs = verifier.verify_run(run_dir)
                self.assertFalse(ok, f"Expected {label} to block Strict")
                self.assertTrue(any("client-world-latest.log" in e for e in errs), errs)
                ok_reuse, _ = verifier.verify_cached_reuse("k", "k", run_dir, _sha256(run_dir / "strict-receipt.json"))
                self.assertFalse(ok_reuse)

    def test_missing_server_game_log_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_fixture(Path(td))
            (run_dir / "logs/server-reload-latest.log").unlink()
            ok, errs = verifier.verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("server-reload-latest.log" in e for e in errs), errs)

    def test_gametest_upstream_warning_fails(self) -> None:
        line = "[23Dec2026 12:00:02.000] [Server thread/WARN] [demo/Demo]: upstream warning\n"
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_fixture(Path(td), gametest_game=line)
            ok, errs = verifier.verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("gametest-latest.log" in e for e in errs), errs)

    def test_01_tampered_raw_log_sha_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_fixture(Path(td))
            (run_dir / "logs/server-boot1.log").write_text("tampered\n", encoding="utf-8")
            ok, errs = verifier.verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("SHA-256 mismatch" in e for e in errs), errs)

    def test_02_fatal_in_server_log_caught_even_with_updated_sha(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_fixture(Path(td))
            log = run_dir / "logs/server-boot1.log"
            log.write_text(log.read_text(encoding="utf-8") + "ModLoadingException: boom\n", encoding="utf-8")
            rec = json.loads((run_dir / "strict-receipt.json").read_text(encoding="utf-8"))
            rec["serverBoot1"]["logSha256"] = _sha256(log)
            (run_dir / "strict-receipt.json").write_text(json.dumps(rec), encoding="utf-8")
            ok, errs = verifier.verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("ModLoadingException" in e for e in errs), errs)

    def test_03_fatal_in_client_game_log_caught(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_fixture(Path(td))
            log = run_dir / "logs/client-world-latest.log"
            log.write_text(log.read_text(encoding="utf-8") + "Mixin apply failed test.mixins.json\n", encoding="utf-8")
            rec = json.loads((run_dir / "strict-receipt.json").read_text(encoding="utf-8"))
            rec["clientWorld"]["gameLogSha256"] = _sha256(log)
            (run_dir / "strict-receipt.json").write_text(json.dumps(rec), encoding="utf-8")
            ok, errs = verifier.verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("Mixin apply failed" in e for e in errs), errs)

    def test_04_missing_creative_marker_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_fixture(Path(td))
            log = run_dir / "logs/client-world-console.log"
            log.write_text(log.read_text(encoding="utf-8").replace("[ModPorterBenchmark] Creative tab browse complete\n", ""), encoding="utf-8")
            rec = json.loads((run_dir / "strict-receipt.json").read_text(encoding="utf-8"))
            rec["clientWorld"]["consoleLogSha256"] = _sha256(log)
            (run_dir / "strict-receipt.json").write_text(json.dumps(rec), encoding="utf-8")
            ok, errs = verifier.verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("creative tab browse" in e for e in errs), errs)

    def test_05_tampered_artifact_payload_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_fixture(Path(td))
            jar = run_dir / "artifacts/demo-1.0.0.jar"
            _make_jar(jar, mod_id="demo", marker="tampered")
            rec = json.loads((run_dir / "strict-receipt.json").read_text(encoding="utf-8"))
            rec["build"]["jars"][0]["sha256"] = _sha256(jar)
            (run_dir / "strict-receipt.json").write_text(json.dumps(rec), encoding="utf-8")
            ok, errs = verifier.verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("runtimePayloadSha256 mismatch" in e for e in errs), errs)

    def test_06_ordered_dependency_hash_mismatch_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            dep_jar = _make_jar(Path(td) / "dep.jar", mod_id="dep")
            dep_entry = {
                "modId": "dep",
                "path": str(dep_jar),
                "sha256": _sha256(dep_jar),
                "runtimePayloadSha256": strict_artifacts.runtime_payload(dep_jar),
            }
            run_dir = _make_fixture(Path(td), deps=[dep_entry])
            _make_jar(dep_jar, mod_id="dep", marker="changed")
            ok, errs = verifier.verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("orderedDependencies[0]" in e for e in errs), errs)

    def test_07_undeclared_required_dependency_in_mods_toml_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            extra = '\n[[dependencies.demo]]\nmodId="jei"\ntype="required"\nversionRange="[19,)"\n'
            run_dir = _make_fixture(Path(td), extra_toml=extra, deps=[])
            ok, errs = verifier.verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("jei" in e and "orderedDependencies" in e for e in errs), errs)

    def test_08_unstructured_and_prefixed_severity_lines_blocked_everywhere(self) -> None:
        # Exact user reproduction across game/console and roles
        for is_game in (True, False):
            for role in ("client", "server", "build"):
                errs, allowed = verifier.audit_log_text(
                    "[FATAL] Registry failed", "repro.log", role=role, is_game_log=is_game
                )
                self.assertEqual(allowed, [])
                self.assertTrue(any("blocking FATAL" in e for e in errs), (role, is_game, errs))

        bad_lines = (
            ("bracket_warn", "[WARN] missing metadata", "WARN"),
            ("bracket_warning", "[WARNING] deprecated registry hook", "WARN"),
            ("bracket_error", "[ERROR] failed to bind codec", "ERROR"),
            ("bracket_fatal", "[FATAL] Registry failed", "FATAL"),
            ("bracket_severe", "[SEVERE] corrupted chunk header", "SEVERE"),
            ("ts_no_thread", "[12:00:00] [FATAL] Registry failed", "FATAL"),
            ("no_logger_prefix", "[Render thread/ERROR]: Shader compile failed", "ERROR"),
            ("custom_prefix_severe", ">>> prefix [SEVERE] boom", "SEVERE"),
            ("pipe_prefix_error", "launcher|ERROR|boom", "ERROR"),
            ("bare_severe_colon", "SEVERE: boom", "SEVERE"),
            ("ts_warn_no_thread", "2026-12-23 12:00:00 WARN missing thread", "WARN"),
            ("info_stdout_nested_fatal", "[12:00:00] [main/INFO] [STDOUT]: [FATAL] Registry failed", "FATAL"),
            ("threadless_overload", "[WARN] Can't keep up! Is the server overloaded? Running 2295ms or 45 ticks behind", "WARN"),
        )
        for label, line, expected_sev in bad_lines:
            with self.subTest(case=label, target="console"):
                with tempfile.TemporaryDirectory() as td:
                    run_dir = _make_fixture(Path(td), extra_client_console=line + "\n")
                    ok, errs = verifier.verify_run(run_dir)
                    self.assertFalse(ok, f"Expected console-only {label} to fail")
                    self.assertTrue(any(f"blocking {expected_sev}" in e and "client-world-console.log" in e for e in errs), errs)
                    ok_reuse, _ = verifier.verify_cached_reuse("k", "k", run_dir, _sha256(run_dir / "strict-receipt.json"))
                    self.assertFalse(ok_reuse)
            with self.subTest(case=label, target="game"):
                with tempfile.TemporaryDirectory() as td:
                    run_dir = _make_fixture(Path(td), extra_client_game=line + "\n")
                    ok, errs = verifier.verify_run(run_dir)
                    self.assertFalse(ok, f"Expected game-log-only {label} to fail")
                    self.assertTrue(any(f"blocking {expected_sev}" in e and "client-world-latest.log" in e for e in errs), errs)
                    ok_reuse, _ = verifier.verify_cached_reuse("k", "k", run_dir, _sha256(run_dir / "strict-receipt.json"))
                    self.assertFalse(ok_reuse)

    def test_08_reused_server_port_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_fixture(Path(td))
            rec = json.loads((run_dir / "strict-receipt.json").read_text(encoding="utf-8"))
            rec["serverReload"]["port"] = rec["serverBoot1"]["port"]
            (run_dir / "strict-receipt.json").write_text(json.dumps(rec), encoding="utf-8")
            ok, errs = verifier.verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("same port" in e for e in errs), errs)

    def test_09_incomplete_world_interaction_inputs_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_fixture(Path(td))
            for name in ("client-world-console.log", "client-world-latest.log"):
                p = run_dir / "logs" / name
                p.write_text(p.read_text(encoding="utf-8").replace('"USE_BLOCK"', ''), encoding="utf-8")
            rec = json.loads((run_dir / "strict-receipt.json").read_text(encoding="utf-8"))
            rec["clientWorld"]["consoleLogSha256"] = _sha256(run_dir / "logs/client-world-console.log")
            rec["clientWorld"]["gameLogSha256"] = _sha256(run_dir / "logs/client-world-latest.log")
            (run_dir / "strict-receipt.json").write_text(json.dumps(rec), encoding="utf-8")
            ok, errs = verifier.verify_run(run_dir)
            self.assertFalse(ok)
            self.assertTrue(any("replay failed" in e.lower() for e in errs), errs)

    def test_10_producer_mismatch_without_reuse_manifest_fails(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            run_dir = _make_fixture(Path(td))
            other = _make_jar(Path(td) / "other-producer.jar", mod_id="modporter", marker="other")
            ok, errs = verifier.verify_run(run_dir, expected_producer_jar=other)
            self.assertFalse(ok)
            self.assertTrue(any("Producer SHA-256 mismatch" in e for e in errs), errs)

    def _make_baseline_proof(
        self,
        root: Path,
        *,
        env: dict | None = None,
        extra_console_lines: str = "",
        extra_game_lines: str = "",
        inflate_max_count: int = 0,
        tamper_sha: bool = False,
        drop_game_entry: bool = False,
        guard_sound: list[str] | None = None,
        guard_assets: list[str] | None = None,
    ) -> Path:
        ctrl = root / "ctrl"
        ctrl.mkdir(parents=True, exist_ok=True)
        sound_c = "[12:00:05] [Render thread/WARN] [minecraft/SoundEngine]: Missing sound for event: minecraft:item.goat_horn.play"
        sound_g = "[23Dec2026 12:00:05.100] [Render thread/WARN] [net.minecraft.client.sounds.SoundEngine/]: Missing sound for event: minecraft:item.goat_horn.play"
        c_log = ctrl / "client-console.log"
        g_log = ctrl / "client-latest.log"
        c_log.write_text(sound_c + "\n" + extra_console_lines, encoding="utf-8")
        g_log.write_text(sound_g + "\n" + extra_game_lines, encoding="utf-8")
        guard: dict = {}
        if guard_sound:
            guard["soundEvents"] = guard_sound
        if guard_assets:
            guard["assetPaths"] = guard_assets
        entries = [
            {
                "id": "vanilla-1211-missing-sound-item-goat-horn-play",
                "origin": "vanilla-sdk",
                "phase": "clientWorld",
                "logKind": "console",
                "level": "WARN",
                "thread": "Render thread",
                "logger": "minecraft/SoundEngine",
                "message": "Missing sound for event: minecraft:item.goat_horn.play",
                "maxCount": 1 + inflate_max_count,
                "controlLog": str(c_log),
                "controlLogSha256": "0" * 64 if tamper_sha else _sha256(c_log),
                "resourceGuard": guard,
            }
        ]
        if not drop_game_entry:
            entries.append({
                "id": "vanilla-1211-missing-sound-item-goat-horn-play",
                "origin": "vanilla-sdk",
                "phase": "clientWorld",
                "logKind": "game",
                "level": "WARN",
                "thread": "Render thread",
                "logger": "net.minecraft.client.sounds.SoundEngine/",
                "message": "Missing sound for event: minecraft:item.goat_horn.play",
                "maxCount": 1 + inflate_max_count,
                "controlLog": str(g_log),
                "controlLogSha256": _sha256(g_log),
                "resourceGuard": guard,
            })
        proof = {
            "schema": "modporter.baseline-control-proof.v1",
            "runtimeWarningPolicy": "verified-upstream-and-vanilla.v2",
            "origin": "vanilla-sdk",
            "environment": env or {"minecraft": "1.21.1", "loader": "neoforge", "loaderVersion": "21.1.230", "javaMajor": 21},
            "controlRun": {
                "completed": True,
                "phases": {
                    "clientWorld": {
                        "exitCode": 0,
                        "consoleLog": str(c_log),
                        "consoleLogSha256": _sha256(c_log),
                        "gameLog": str(g_log),
                        "gameLogSha256": _sha256(g_log),
                    }
                },
            },
            "verifiedDiagnostics": entries,
        }
        pp = root / "baseline-proof.json"
        pp.write_text(json.dumps(proof), encoding="utf-8")
        return pp

    def test_11_verified_inherited_positive_direct_and_reuse(self) -> None:
        sound_c = "[12:00:05] [Render thread/WARN] [minecraft/SoundEngine]: Missing sound for event: minecraft:item.goat_horn.play"
        sound_g = "[23Dec2026 12:00:05.100] [Render thread/WARN] [net.minecraft.client.sounds.SoundEngine/]: Missing sound for event: minecraft:item.goat_horn.play"
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            proof = self._make_baseline_proof(root, guard_sound=["item.goat_horn.play"])
            run_dir = _make_fixture(root, extra_client_console=sound_c + "\n", extra_client_game=sound_g + "\n")
            res = verifier.audit_run(run_dir, baseline_proof=proof)
            self.assertTrue(res["passed"], res["errors"])
            self.assertEqual(res["runtimeWarningPolicy"], "verified-upstream-and-vanilla.v2")
            self.assertEqual(len(res["verifiedInherited"]), 2, res["verifiedInherited"])
            ok_reuse, errs = verifier.verify_cached_reuse(
                "k", "k", run_dir, _sha256(run_dir / "strict-receipt.json"), baseline_proof=proof
            )
            self.assertTrue(ok_reuse, errs)

    def test_12_verified_inherited_negative_counterexamples(self) -> None:
        sound_c = "[12:00:05] [Render thread/WARN] [minecraft/SoundEngine]: Missing sound for event: minecraft:item.goat_horn.play"
        sound_g = "[23Dec2026 12:00:05.100] [Render thread/WARN] [net.minecraft.client.sounds.SoundEngine/]: Missing sound for event: minecraft:item.goat_horn.play"
        diff_msg_c = "[12:00:05] [Render thread/WARN] [minecraft/SoundEngine]: Missing sound for event: demo:custom_sound"
        diff_msg_g = "[23Dec2026 12:00:05.100] [Render thread/WARN] [net.minecraft.client.sounds.SoundEngine/]: Missing sound for event: demo:custom_sound"

        # 1. Version mismatch
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            proof = self._make_baseline_proof(root, env={"minecraft": "1.20.4", "loader": "neoforge", "loaderVersion": "20.4.0", "javaMajor": 21})
            run_dir = _make_fixture(root, extra_client_console=sound_c + "\n", extra_client_game=sound_g + "\n")
            self.assertFalse(verifier.verify_run(run_dir, baseline_proof=proof)[0])
        # 2. Tampered controlLogSha256
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            proof = self._make_baseline_proof(root, tamper_sha=True)
            run_dir = _make_fixture(root, extra_client_console=sound_c + "\n", extra_client_game=sound_g + "\n")
            self.assertFalse(verifier.verify_run(run_dir, baseline_proof=proof)[0])
        # 3. Inflated maxCount (doesn't match live control log)
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            proof = self._make_baseline_proof(root, inflate_max_count=1)
            run_dir = _make_fixture(root, extra_client_console=sound_c + "\n", extra_client_game=sound_g + "\n")
            self.assertFalse(verifier.verify_run(run_dir, baseline_proof=proof)[0])
        # 4. Unpaired proof (missing game entry)
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            proof = self._make_baseline_proof(root, drop_game_entry=True)
            run_dir = _make_fixture(root, extra_client_console=sound_c + "\n", extra_client_game=sound_g + "\n")
            self.assertFalse(verifier.verify_run(run_dir, baseline_proof=proof)[0])
        # 5. Same logger, different message
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            proof = self._make_baseline_proof(root)
            run_dir = _make_fixture(root, extra_client_console=diff_msg_c + "\n", extra_client_game=diff_msg_g + "\n")
            self.assertFalse(verifier.verify_run(run_dir, baseline_proof=proof)[0])
        # 6. Worsened count (2 > baseline maxCount 1)
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            proof = self._make_baseline_proof(root)
            run_dir = _make_fixture(root, extra_client_console=sound_c + "\n" + sound_c + "\n", extra_client_game=sound_g + "\n" + sound_g + "\n")
            ok, errs = verifier.verify_run(run_dir, baseline_proof=proof)
            self.assertFalse(ok)
            self.assertTrue(any("worsened diagnostic count" in e for e in errs), errs)
        # 7. Game-log-only inherited warning (console/game parity mismatch)
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            proof = self._make_baseline_proof(root)
            run_dir = _make_fixture(root, extra_client_game=sound_g + "\n")
            ok, errs = verifier.verify_run(run_dir, baseline_proof=proof)
            self.assertFalse(ok)
            self.assertTrue(any("parity mismatch" in e for e in errs), errs)
        # 8. Target JAR overrides guarded vanilla sound event
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            proof = self._make_baseline_proof(root, guard_sound=["item.goat_horn.play"])
            run_dir = _make_fixture(root, extra_client_console=sound_c + "\n", extra_client_game=sound_g + "\n")
            jar = run_dir / "artifacts/demo-1.0.0.jar"
            with zipfile.ZipFile(jar, "a") as zf:
                zf.writestr("assets/minecraft/sounds.json", json.dumps({"item.goat_horn.play": {"sounds": []}}))
            rec = json.loads((run_dir / "strict-receipt.json").read_text(encoding="utf-8"))
            rec["build"]["jars"][0]["sha256"] = _sha256(jar)
            rec["build"]["jars"][0]["runtimePayloadSha256"] = strict_artifacts.runtime_payload(jar)
            (run_dir / "strict-receipt.json").write_text(json.dumps(rec), encoding="utf-8")
            ok, errs = verifier.verify_run(run_dir, baseline_proof=proof)
            self.assertFalse(ok)
            self.assertTrue(any("overrides guarded sound" in e for e in errs), errs)
        # 9. Pre-v2 failed receipt with unexplained error MUST still fail
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            proof = self._make_baseline_proof(root)
            run_dir = _make_fixture(root, extra_client_console=sound_c + "\n", extra_client_game=sound_g + "\n")
            rec = json.loads((run_dir / "strict-receipt.json").read_text(encoding="utf-8"))
            rec["passed"] = False
            rec["clientWorld"]["passed"] = False
            rec["clientWorld"]["issues"] = ["client-game.log:L99 blocking ERROR: Boom"]
            (run_dir / "strict-receipt.json").write_text(json.dumps(rec), encoding="utf-8")
            self.assertFalse(verifier.verify_run(run_dir, baseline_proof=proof)[0])

    def test_13_strict_runner_audit_log_uses_baseline_table(self) -> None:
        import strict_runner
        sound_c = "[12:00:05] [Render thread/WARN] [minecraft/SoundEngine]: Missing sound for event: minecraft:item.goat_horn.play"
        unknown_c = "[12:00:05] [Render thread/WARN] [minecraft/SoundEngine]: Missing sound for event: demo:custom_sound"
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            proof = self._make_baseline_proof(root, guard_sound=["item.goat_horn.play"])
            errs: list[str] = []
            summary, table = verifier.load_and_verify_baseline_proof(
                proof,
                {"minecraft": "1.21.1", "loader": "neoforge", "loaderVersion": "21.1.230", "javaMajor": 21},
                [],
                errs,
            )
            self.assertIsNotNone(summary, errs)
            self.assertEqual(errs, [])
            inherited: list[dict] = []
            ok_errs = strict_runner.audit_log(
                sound_c + "\n",
                "demo",
                role="client",
                is_game_log=False,
                phase="clientWorld",
                baseline_table=table,
                verified_inherited_out=inherited,
            )
            self.assertEqual(ok_errs, [])
            self.assertEqual(len(inherited), 1)
            # Worsened count (2 > maxCount 1) must fail
            worsened_errs = strict_runner.audit_log(
                sound_c + "\n" + sound_c + "\n",
                "demo",
                role="client",
                is_game_log=False,
                phase="clientWorld",
                baseline_table=table,
                verified_inherited_out=[],
            )
            self.assertTrue(any("worsened diagnostic count" in e for e in worsened_errs), worsened_errs)
            # Unknown WARN must fail
            unknown_errs = strict_runner.audit_log(
                unknown_c + "\n",
                "demo",
                role="client",
                is_game_log=False,
                phase="clientWorld",
                baseline_table=table,
                verified_inherited_out=[],
            )
            self.assertTrue(any("blocking WARN" in e for e in unknown_errs), unknown_errs)

    def test_strict_runner_base_env_preserves_inherited_java_tool_options(self) -> None:
        import os
        from unittest import mock
        import strict_runner

        with mock.patch.dict(os.environ, {"JAVA_TOOL_OPTIONS": "-Duser.home=cold-home"}, clear=False):
            env = strict_runner.base_env(Path("jdk21"), None)
        opts = env["JAVA_TOOL_OPTIONS"]
        self.assertIn("-Duser.home=cold-home", opts)
        self.assertIn("-Duser.language=en", opts)
        self.assertIn("-Duser.country=US", opts)
        self.assertIn("-Dfile.encoding=UTF-8", opts)


if __name__ == "__main__":
    unittest.main()
