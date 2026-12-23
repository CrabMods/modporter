"""Negative binding checks around the shared main-branch native world verifier."""
import importlib.util
import json
import sys
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock


sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
spec = importlib.util.spec_from_file_location("legacy_world", Path(__file__).parents[1] / "verify_legacy_world.py")
world = importlib.util.module_from_spec(spec)
spec.loader.exec_module(world)


class TestDiagnosticOrigin(unittest.TestCase):
    def test_only_verified_translation_pages_can_be_shared_by_the_control(self):
        spec = importlib.util.spec_from_file_location("origins", Path(__file__).parents[1] / "verify_legacy_diagnostics.py")
        origins = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(origins)
        def archive(name, data):
            return Mock(**{"namelist.return_value": [name], "read.return_value": data})
        path = "assets/example/localizations/en_US/example.txt"
        for name, raw, other, ok in [
            (path, b"abc\n", b"abc\r\n", True),
            (path, b"abc", b"different", False),
            (path.replace("localizations", "models"), b"abc", b"abc", False),
            (path.replace(".txt", ".json"), b"abc", b"abc", False),
        ]:
            product, source = archive(name, raw), archive(name, other)
            if ok:
                self.assertIn(name, origins.verify_localizations(product, source, product, [name]))
            else:
                with self.assertRaises(ValueError):
                    origins.verify_localizations(product, source, product, [name])
            with self.assertRaises(ValueError):
                origins.verify_localizations(product, source, archive(name, b"mismatch"), [name])

    def test_conservation_of_model_errors_and_two_server_phases(self):
        from collections import Counter
        spec = importlib.util.spec_from_file_location("origins", Path(__file__).parents[1] / "verify_legacy_diagnostics.py")
        origins = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(origins)
        model = origins.MODEL + 'sample:block#inventory for item "sample:block"'
        self.assertTrue(origins.eligible(model, {"sample"}))
        self.assertFalse(origins.eligible(model, {"unknown"}))
        self.assertFalse(origins.eligible("[Client thread/ERROR]:   Unknown failure", {"sample"}))
        self.assertFalse(origins.eligible("[Server thread/ERROR]:   textures/test.png", {"sample"}))
        observed = Counter([model, "[Client thread/ERROR]: duplicate recipe"])
        server = Counter(["[Server thread/ERROR] [Example]: duplicate recipe"])
        one = Counter([model])
        result = origins.compare(observed, one, server, server, server, [model])
        self.assertEqual((result["reproducedInDependency"], result["reproducedInSource"]), (1, 1))
        for actual, original, second, flags in [
                (observed + one, server, server, [model]),
                (observed, Counter(), server, [model]),
                (observed, server, Counter(), [model]),
                (observed, server, server, ["MODPORTER189_CLIENT_FAIL"]),
                (observed, server, server, [model, model]),
                (observed + Counter([model + " new"]), server, server, [model])]:
            with self.assertRaises(ValueError):
                origins.compare(actual, one, original, server, second, flags)


class TestLegacyWorld(unittest.TestCase):
    def setUp(self):
        folder = TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        root = Path(folder.name)
        self.source = root / "source"
        self.source.mkdir()
        (self.source / "Input.java").write_text("class Input {}")
        self.runtime = root / "run"
        self.candidate = root / "candidate.jar"
        self.probe = root / "probe.jar"
        for file in [self.candidate, self.probe]:
            file.write_bytes(file.name.encode())
            installed = self.runtime / "mods" / file.name
            installed.parent.mkdir(parents=True, exist_ok=True)
            installed.write_bytes(file.read_bytes())
        image = self.runtime / "screenshots/windows-client.png"
        image.parent.mkdir()
        image.write_bytes(b"test-frame")
        save = self.runtime / "saves/modporter-win-189/level.dat"
        save.parent.mkdir(parents=True)
        save.write_bytes(b"fixture")
        self.outcome = {key: True for key in ("processPassed", "loaded", "worldReady", "nativeInventory", "saved")}
        self.outcome.update(image=world.digest(image), artifactSha256=world.digest(self.candidate), failures=[])
        self.logs = [self.runtime / "windows-client.log", self.runtime / "logs/latest.log"]
        self.actions = ["ATTACK_AIR", "ATTACK_BLOCK", "ATTACK_ENTITY", "USE_AIR", "USE_ENTITY", "USE_BLOCK"]
        for log in self.logs:
            log.parent.mkdir(exist_ok=True)
            log.write_text("MODPORTER189_CLIENT_TARGET_OK Sample " + world.digest(self.candidate) + "\n" + "".join(
                "MODPORTER189_NATIVE_INPUT ITEM/sample:item " + action + " hit=" +
                action.split("_")[1].replace("AIR", "MISS") + "\n" for action in self.actions
            ), encoding="utf8")
        self.gate = Mock()
        self.gate.verify.return_value = {"passed": True, "worldContent": {"observations": {
            "ITEM/sample:item": {"inputs": self.actions}
        }}}

    def verify(self):
        (self.runtime.parent / "result.json").write_text(json.dumps({"run": self.outcome}))
        return world.check(self.runtime, self.source, self.candidate, self.probe, "Sample", self.gate)

    def test_game_log_only_missing_model_rejects_apparent_client_success(self):
        with self.logs[1].open("a", encoding="utf8") as stream:
            stream.write("[Client thread/WARN] [FML]: Unable to load model: sample:broken\n")
        with self.assertRaisesRegex(ValueError, "sample:broken"):
            self.verify()

    def test_requires_native_placement_before_synchronized_automation(self):
        key = "BLOCK/sample:controller"
        detail = dict(initialClientLoaded=True, serverPlaceEvent=True, serverTicks=8, block="provider:output",
                      syncedState="provider:output[variant=1]", syncedTile="provider.Output")
        marker = f"MODPORTER189_AUTOMATED_PLACEMENT {key} "
        log = marker + json.dumps(detail) + "\n"
        rows = {key: {"automatedPlacement": detail}}
        world.verify_placement_events(log, rows)
        for bad in ("", log + log, marker + json.dumps(dict(detail, initialClientLoaded=False)),
                    marker + json.dumps(dict(detail, syncedTile="")), marker + json.dumps(dict(detail, serverTicks=0))):
            with self.assertRaises(ValueError):
                world.verify_placement_events(bad, rows)

    def testRequiresBothLogsAndTheActualCandidate(self):
        self.assertEqual(self.verify()["candidate"], world.digest(self.candidate))
        self.gate.verify.assert_called_once_with(self.logs, [self.source, self.candidate], namespace="sample")
        self.candidate.write_bytes(b"new build")
        with self.assertRaisesRegex(ValueError, "differs"):
            self.verify()

    def testRejectsAnUnobservedActionOrFabricatedTarget(self):
        log = self.logs[1]
        data = log.read_text()
        log.write_text(data.replace("hit=BLOCK", "hit=MISS"))
        with self.assertRaisesRegex(ValueError, "target"):
            self.verify()
        log.write_text(data[:data.rfind("MODPORTER189_NATIVE_INPUT")])
        with self.assertRaisesRegex(ValueError, "Input trace"):
            self.verify()

    def testNoInventoryOnlyOrPostPassCrash(self):
        self.gate.verify.side_effect = ValueError("No complete native dimension evidence")
        with self.assertRaisesRegex(ValueError, "dimension"):
            self.verify()
        self.gate.verify.side_effect = None
        log = self.logs[0]
        log.write_text(log.read_text() + 'Exception in thread "Server thread"\n')
        with self.assertRaisesRegex(ValueError, "Uncaught"):
            self.verify()

    def testRefusesMissingProbeOrFailedClient(self):
        self.outcome["processPassed"] = False
        with self.assertRaisesRegex(ValueError, "Incomplete"):
            self.verify()
        self.outcome["processPassed"] = True
        (self.runtime / "mods" / self.probe.name).write_bytes(b"different")
        with self.assertRaisesRegex(ValueError, "probe"):
            self.verify()
