"""Offline controls for the fixed smoke fixture. No JVM or SDK required."""

import importlib.util
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch


spec = importlib.util.spec_from_file_location("neo262_smoke", Path(__file__).with_name("smoke_runner.py"))
smoke = importlib.util.module_from_spec(spec)
spec.loader.exec_module(smoke)


def ledger(negative=False):
    rules = []
    for suffix, count in smoke.COUNTS.items():
        amount = 0 if negative else count
        rules.append(dict(ruleId=smoke.PREFIX + suffix, registered=True, changes=amount,
                          accepted=amount, hiddenChanges=0, fallbacks=0,
                          refused=int(negative and suffix == "registry.items")))
    refusals = [dict(ruleId=smoke.PREFIX + "registry.items", file=smoke.PROBE,
                     line=20, reason="Unproven registration timing")] if negative else []
    row = {"pass": "NeoForge 26.2 to Fabric 26.2", "status": "ran", "rules": rules,
           "errors": [], "skipped": [], "fallbacks": [], "refusals": refusals}
    return {"route": smoke.ROUTE, "dryRun": False, "passes": [row]}


class SmokeChecks(unittest.TestCase):
    def test_exact_counts_and_registration(self):
        smoke.verify_ledger(ledger())
        self.assertEqual(14, len(smoke.COUNTS))
        self.assertEqual(41, sum(smoke.COUNTS.values()))
        for suffix in ("event.commands", "event.client", "event.lifecycle", "registry.items", "entrypoint"):
            for key, value in (("accepted", 0), ("changes", 0), ("registered", False),
                               ("hiddenChanges", 1), ("fallbacks", 1)):
                with self.subTest(rule=suffix, key=key), self.assertRaises(ValueError):
                    data = ledger()
                    rules = data["passes"][0]["rules"]
                    next(r for r in rules if r["ruleId"] == smoke.PREFIX + suffix)[key] = value
                    smoke.verify_ledger(data)
        for duplicate in (True, False):
            data = ledger()
            rules = data["passes"][0]["rules"]
            if duplicate:
                rules.append(rules[0])
            else:
                rules.pop()
            with self.assertRaises(ValueError):
                smoke.verify_ledger(data)

    def test_early_read_requires_specific_atomic_refusal(self):
        smoke.verify_ledger(ledger(True), early_read=True)
        for change in ("accepted", "file", "ruleId", "missing", "positive"):
            data = ledger(change != "positive")
            row = data["passes"][0]
            if change == "accepted":
                row["rules"][0]["accepted"] = 1
            elif change == "missing":
                row["refusals"].clear()
            elif change != "positive":
                row["refusals"][0][change] = "other"
            with self.subTest(change=change), self.assertRaises(ValueError):
                smoke.verify_ledger(data, early_read=True)

    def test_pre_event_fixture_calls_accessor_before_listener(self):
        with tempfile.TemporaryDirectory() as folder, patch.object(smoke.shutil, "copy2"):
            root = Path(folder)
            smoke.project(root, smoke.SOURCE, early_read=True)
            code = (root / smoke.PROBE).read_text(encoding="utf-8")
            self.assertIn("ITEMS.register(bus);\n        observed = item();\n        NeoForge.", code)
            self.assertIn("private Item item() { return GEM.get(); }", code)

    def test_intact_class_names_do_not_prove_calls_or_bodies(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            package = root / "src/main/java/probe"
            for name, code in smoke.EXPECTED_SOURCES.items():
                smoke.write(package / (name + ".java"), code)
            smoke.verify_sources(root)
            for name, old, new in (
                ("ProbeFabricModInitializer", "new Probe();", ""),
                ("Probe", "GEM = net.minecraft.core.Registry.register", "// GEM = net.minecraft.core.Registry.register"),
                ("Probe", "SERVER_STARTED", "SERVER_STOPPED"),
                ("Probe", "this::onStarted", "this::other"),
                ("Probe", "return GEM;", "return null;"),
                ("Probe", "public Probe() {", "public Probe() { observed = item();"),
                ("Probe", "observed = item();", ""),
                ("CommandsHook", 'event.register(Commands.literal("portcheck"));', ""),
                ("CommandsHookFabricSubscriber", "CommandsHook::registerCommands", "CommandsHook::other"),
                ("ClientFabricSubscriber", "END_CLIENT_TICK", "START_CLIENT_TICK"),
                ("Client", "ticks++;", ""),
            ):
                original = smoke.EXPECTED_SOURCES[name]
                self.assertIn(old, original)
                path = package / (name + ".java")
                path.write_text(original.replace(old, new), encoding="utf-8")
                with self.subTest(name=name, mutation=old), self.assertRaises(ValueError):
                    smoke.verify_sources(root)
                path.write_text(original, encoding="utf-8")


if __name__ == "__main__":
    unittest.main()
