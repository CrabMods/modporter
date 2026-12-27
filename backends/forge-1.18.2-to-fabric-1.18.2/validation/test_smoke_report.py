"""Exercise the component's report gate without launching a port or a build."""
import json
import unittest
from unittest.mock import Mock

from smoke_runner import BACKEND, EXPECTED, HANDLERS, ROUTE, verify_report


class SmokeReportTest(unittest.TestCase):
    @staticmethod
    def report():
        rules = [dict(ruleId="forge1182.fabric1182." + name, registered=True,
                      changes=changes, accepted=accepted, hiddenChanges=0, refused=0, fallbacks=0)
                 for name, (changes, accepted) in EXPECTED.items()]
        result = {"pass": "Forge 1.18.2 to Fabric 1.18.2 (PROTOCOL_V1)", "status": "ran",
                  "rules": rules, "errors": [], "skipped": [], "refusals": [], "fallbacks": []}
        return dict(schemaVersion=1, dryRun=False, route=ROUTE, passes=[result])

    @staticmethod
    def markdown():
        fixture = BACKEND / "src/test/resources/forge1182"
        properties = (fixture / "gradle.properties").read_text(encoding="utf-8").splitlines()
        namespace, = (line.split("=", 1)[1] for line in properties if line.startswith("mod_id="))
        rows = ["**Mode**: APPLIED\n", f"- Route: `{ROUTE}`\n", "**Total changes**: 61\n"]
        for owner in ("Display", "Hooks", "Keys", "Lamp"):
            file = f"src/main/java/org/example/{owner}.java"
            lines = (fixture / file).read_text(encoding="utf-8").splitlines()

            def change(line, rule, after, before=""):
                rows.append(f"- **{file}:{line}** - Convert {rule}\n  - Before: `{before}`\n  - After: `{after}`\n")

            annotation, = (i for i, line in enumerate(lines, 1) if line.startswith("@Mod"))
            client = "Client" if "Dist.CLIENT" in lines[annotation - 1] else ""
            change(annotation, "entrypoint", "", lines[annotation - 1])
            change(annotation + 1, "entrypoint", f" implements net.fabricmc.api.{client}ModInitializer ")
            for (source, line, rule), binding in HANDLERS.items():
                if source == owner:
                    change(line, rule, f"        {binding}\n", lines[line - 1].strip())
            if owner == "Lamp":
                change(14, "registry", "", lines[13])
                for i, name in enumerate(("LAMP", "SHADE"), 15):
                    change(i, "registry", f"Supplier<net.minecraft.item.Item> {name} = () -> _mpStored_{name};\n"
                           f'        _mpStored_{name} = net.minecraft.util.registry.Registry.register('
                           f'items, new Identifier("{namespace}", "{name.lower()}"), new net.minecraft.item.Item(settings));\n',
                           lines[i - 1])
                change(18, "registry", "", "\n".join(lines[17:21]))
            binder = "" if owner == "Lamp" else "        _mpBind();\n    }\n\n    private static void _mpBind() {\n"
            change(len(lines), "entrypoint", f"\n    @Override public void onInitialize{client}() {{\n{binder}    }}\n")
        return "".join(rows)

    def check(self, data, text=None):
        path, markdown = Mock(), Mock()
        path.read_text.return_value = json.dumps(data)
        markdown.read_text.return_value = self.markdown() if text is None else text
        verify_report(path, markdown)

    def test_requires_exact_applied_route(self):
        self.check(self.report())
        for change in [dict(schemaVersion=True), dict(dryRun=True), dict(route="reverse"), dict(passes=[])]:
            with self.subTest(change=change), self.assertRaises(ValueError):
                self.check(self.report() | change)

    def test_blocks_skips_and_decisions(self):
        for change in [dict(status="not_applicable"), dict(errors=["error"]), dict(skipped=["skip"]),
                       dict(refusals=[{}]), dict(fallbacks=[{}])]:
            report = self.report()
            report["passes"][0].update(change)
            with self.subTest(change=change), self.assertRaises(ValueError):
                self.check(report)

    def test_requires_each_rule_once(self):
        for duplicate in (True, False):
            report = self.report()
            rules = report["passes"][0]["rules"]
            if duplicate:
                rules.append(rules[0])
            else:
                rules.pop()
            with self.assertRaises(ValueError):
                self.check(report)

    def test_rejects_hidden_misattributed_or_collapsed_ticks(self):
        for change in [dict(changes=0), dict(accepted=1), dict(registered=False), dict(hiddenChanges=1),
                       dict(refused=1), dict(fallbacks=1), dict(changes=2.0)]:
            report = self.report()
            tick, = (r for r in report["passes"][0]["rules"] if r["ruleId"].endswith(".tick"))
            tick.update(change)
            with self.subTest(change=change), self.assertRaises(ValueError):
                self.check(report)

    def test_requires_two_handle_matches_and_four_registry_edits(self):
        self.assertEqual((4, 2), EXPECTED["registry"])
        for change in (dict(accepted=1), dict(accepted=3), dict(changes=3), dict(changes=5)):
            report = self.report()
            row, = (r for r in report["passes"][0]["rules"] if r["ruleId"].endswith(".registry"))
            row.update(change)
            with self.subTest(change=change), self.assertRaises(ValueError):
                self.check(report)

    def test_rejects_wrong_attribution_even_with_exact_totals(self):
        text = self.markdown()
        tick = "ServerTickEvents.END_SERVER_TICK.register((_mpServer) -> { ticks++; });"
        for old, new in (
            (tick, ""), (tick, tick + tick), ("frames++;", "ticks++;"), ("Hooks.java:22", "Lamp.java:22"),
            ("APPLIED", "DRY RUN"), ("**Total changes**: 61", "**Total changes**: 60"),
            ("Lamp.java:16", "Lamp.java:15"), ("_mpStored_SHADE = ", "_mpStored_LAMP = "),
            ('", "shade"),', '", "lamp"),'), ("_mpBind();", "_mpBind(); " + tick),
            ("onInitialize() {", "onInitialize() { Registry.register();"),
            ("Convert interaction", "Convert entrypoint"),
        ):
            self.assertIn(old, text)
            with self.subTest(old=old), self.assertRaises(ValueError):
                self.check(self.report(), text.replace(old, new, 1))
