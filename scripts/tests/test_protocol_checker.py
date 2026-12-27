"""Protocol checks run on disposable, catalog-valid components without a Java toolchain."""
import contextlib
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import check_protocol as protocol
import check_components
import ci_scope
import components
import rule_inventory
from scripts.tests.test_unified_rule_v2 import make_rule_set, rl_rule


ROUTE = "forge-1.7.10-to-forge-1.8.9"
SOURCE = "forge@1.7.10"
TARGET = "forge@1.8.9"
PROVIDER = '''class Provider : RulePackProvider {
    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val table = UnifiedRuleLoader.loadResource("/rules/pilot.unified-v2.json", javaClass.classLoader)
        return listOf(UnifiedRulePassAdapter(name="pilot", order=1, ruleSet=table, resolver=r, executor=e))
    }
}'''
GRADLE = '''class GradlePass : Pass {
    override val registeredRuleIds = setOf("build")
    fun migrate(text: String) = GradleDslParser.parse(text)
}'''
CUSTOM = '''class CustomPass : Pass {
    private val customAstHandlers = mapOf("pilot.custom" to ::rewrite)
    override val registeredRuleIds = customAstHandlers.keys
    private fun rewrite() = Unit
}'''


def write(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(data if isinstance(data, str) else json.dumps(data), encoding="utf-8")


class ProtocolTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.docs = self.root / "docs/rules"
        self.base = self.docs / "protocol-baseline.json"
        self.backend = self.root / "backends" / ROUTE
        self.main = self.backend / "src/main"
        self.pipeline = self.docs / "pipelines" / (ROUTE + ".json")
        self.shadow = self.docs / "unified" / (ROUTE + ".unified-v2.json")
        self.live = self.main / "resources/rules/pilot.unified-v2.json"
        self.provider = self.main / "kotlin/example/Provider.kt"
        self.gradle = self.provider.with_name("GradlePass.kt")
        self.custom = self.provider.with_name("CustomPass.kt")
        self.table = make_rule_set([rl_rule(id="pilot.type")], route_id=ROUTE,
                                   src=SOURCE, dst=TARGET, pack_id="pilot")
        edge = {"id": ROUTE, "from": SOURCE, "to": TARGET, "status": "EXPERIMENTAL",
                "validationProfile": "test", "rulePacks": ["pilot"]}
        write(self.backend / "component.json", {
            "module": "backend-pilot", "api": 1, "version": "1.0.0", "routes": [edge],
            "providers": {"pilot": "example.Provider"}, "profiles": [{"platform": SOURCE}, {"platform": TARGET}],
            "packs": [{"id": "pilot", "from": SOURCE, "to": TARGET, "revision": 1}],
            "smoke": {ROUTE: {"adapter": "legacy"}}})
        self.spec = dict(id=ROUTE, packs=["pilot"], tables={self.live.name: "unified-v2"}, directionSpecific=[])
        write(self.pipeline, self.spec)
        write(self.provider, PROVIDER)
        write(self.gradle, GRADLE)
        write(self.live, self.table)
        self.floor("LIVE_UNIFIED")

    def floor(self, tier):
        rows = {} if tier is None else {ROUTE: dict(tier=tier, gradle="SHARED", missingRegistrations=[],
                                                    fallbacks=[], scannerCandidates=[])}
        write(self.base, dict(schema=protocol.SCHEMA, routes=rows))

    def check(self, ok, error=None):
        report = protocol.audit(self.root)
        self.assertEqual(ok, report["ok"], report)
        self.assertNotIn(str(self.root), json.dumps(report))
        if error:
            self.assertIn(error, json.dumps(report))
        return report["routes"][0]

    def shadow_only(self):
        self.live.unlink()
        write(self.shadow, self.table)
        write(self.pipeline, dict(self.spec, tables={}))
        write(self.provider, "class Provider : RulePackProvider {}")

    def test_compliant_new_backend_and_machine_output(self):
        self.floor(None)
        row = self.check(True)
        self.assertEqual(("LIVE_UNIFIED", 1, "SHARED"), (row["tier"], row["rules"], row["gradle"]))
        self.assertEqual([], row["missingRegistrations"])
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            self.assertEqual(0, protocol.main(self.root))
        self.assertEqual(1, json.loads(out.getvalue())["tiers"]["LIVE_UNIFIED"])

    def test_shadow_promotion_and_live_demotion(self):
        self.floor("SHADOW_ONLY")
        self.assertEqual("LIVE_UNIFIED", self.check(True)["tier"])
        self.shadow_only()
        self.assertEqual("SHADOW_ONLY", self.check(True)["tier"])
        self.floor("LIVE_UNIFIED")
        self.check(False, "tier below LIVE_UNIFIED")
        self.shadow.unlink()
        self.assertEqual("LEGACY", self.check(False, "tier below LIVE_UNIFIED")["tier"])
        self.floor("SHADOW_ONLY")
        self.check(False, "tier below SHADOW_ONLY")

    def test_new_legacy_and_new_shadow_fail(self):
        self.floor(None)
        self.shadow_only()
        self.check(False, "tier below LIVE_UNIFIED")
        self.shadow.unlink()
        self.check(False, "tier below LIVE_UNIFIED")
        self.floor("LEGACY")
        self.check(True)

    def test_imports_comments_test_code_and_detached_adapter_are_not_live(self):
        write(self.main.parent / "test/kotlin/Provider.kt", PROVIDER)
        for code in ["// " + PROVIDER.replace("\n", "\n// "), 'val s = """' + PROVIDER + '"""',
                     PROVIDER.replace("ruleSet=table", "ruleSet=other"),
                     PROVIDER.replace("return listOf", "val unused = listOf"),
                     PROVIDER.replace("/rules/pilot", "/rules/wrong")]:
            with self.subTest(code=code):
                write(self.provider, code)
                self.check(False, "unbound live resource")

    def test_component_pipeline_and_rule_id_integrity(self):
        self.pipeline.unlink()
        self.check(False, "inventory mismatch")
        write(self.pipeline, dict(self.spec, packs=["wrong"]))
        self.check(False)
        write(self.pipeline, self.spec)
        write(self.shadow, self.table)
        self.check(False, "duplicate rule ID")
        self.shadow.unlink()
        self.table["rules"] *= 2
        write(self.live, self.table)
        self.check(False)
        write(self.live, '{"schema": 1, "schema": 2}')
        self.check(False)

    def test_missing_or_empty_registration(self):
        for code in [GRADLE.replace("registeredRuleIds", "other"), GRADLE.replace('setOf("build")', 'emptySet()'),
                     GRADLE + "\nclass Other : Pass {}"]:
            write(self.gradle, code)
            self.check(False, "missing registeredRuleIds")

    def test_duplicate_literal_id_and_new_scanner_on_indebted_route(self):
        write(self.gradle, GRADLE.replace('setOf("build")', 'setOf("build", "build")'))
        self.check(False, "duplicate rule ID")
        write(self.gradle, GRADLE + "\nfun tokenizeGradle() = Unit")
        data = protocol.read(self.base)
        data["routes"][ROUTE].update(gradle="BESPOKE", scannerCandidates=["kotlin/example/GradlePass.kt"])
        write(self.base, data)
        self.check(True)
        write(self.gradle.with_name("NewGradleScanner.kt"), 'val pattern = Regex("dependencies")')
        self.check(False, "new scanner")

    def test_orphan_backend_fails(self):
        write(self.root / "backends/orphan/src/main/kotlin/Pass.kt", GRADLE)
        self.check(False, "without component registration")

    def test_protocol_tooling_does_not_change_the_producer(self):
        paths = ["scripts/check_protocol.py", "docs/rules/protocol-baseline.json", "docs/rules/PROTOCOL_V1.md"]
        self.assertTrue(ci_scope.unchanged_package(paths))
        plan = check_components.plan(paths, components.load(self.root))
        self.assertEqual(["test_protocol_checker.py"], plan["python"])
        self.assertEqual([], plan["tasks"])
        self.assertEqual([], plan["routes"])

    def test_inventory_reproduces_field_and_method_collision(self):
        # The wire form can omit parameters for a field. Both signature readers still give it ().
        owner = "net.minecraft.inventory.InventoryBasic"
        rules = []
        for source, extra in [("field_94051_e", {}), ("hasCustomInventoryName", {"parameters": []})]:
            rule = rl_rule(id=source, kind="MEMBER_RENAME",
                           source=dict(owner=owner, member=source, namespace="mcp-srg", **extra),
                           target=dict(owner=owner, member="hasCustomName", namespace="mcp-srg", **extra))
            rule_inventory.validate_unified_v2(dict(self.table, rules=[rule]))
            rules.append(rule)
        with self.assertRaisesRegex(ValueError, "AMBIGUOUS_TARGET"):
            rule_inventory.validate_unified_v2(dict(self.table, rules=rules))

    def test_fallback_apis_and_negative_controls(self):
        write(self.gradle, GRADLE + '\n// RuleFallback()\nval label = "acceptFallback()"\n')
        self.check(True)
        for call in ["m.acceptFallback\n (reason)", "RuleFallback(reason)", "m::acceptFallback",
                     "m.acceptFallback /* why */ (reason)"]:
            write(self.gradle, GRADLE + "\n" + call)
            self.check(False, "unauthorized fallback")

    def test_bespoke_scanner_even_with_shared_parser(self):
        for code in [GRADLE.replace("GradleDslParser.parse(text)", 'Regex("plugins")'),
                     GRADLE + "\nfun tokenizeGradleDsl() = Unit", GRADLE.replace("GradleDslParser", "Local")]:
            write(self.gradle, code)
            self.check(False, "Gradle parser regression")

    def test_custom_handlers_must_be_bound_and_registered_in_both_directions(self):
        write(self.custom, CUSTOM)
        self.check(False, "CUSTOM_AST registration mismatch")
        self.table["rules"] += [rl_rule(id="pilot.custom", kind="CUSTOM_AST",
                                        source={"owner": "example.Legacy"}, rewriteTemplate="rewrite")]
        write(self.live, self.table)
        self.assertEqual(1, self.check(True)["customHandlers"])
        for code in [CUSTOM.replace("fun rewrite", "fun other"), CUSTOM.replace("pilot.custom", "other"),
                     CUSTOM.replace("customAstHandlers.keys", 'setOf("other")'), ""]:
            write(self.custom, code)
            self.check(False)

    def test_no_host_paths_in_scorecard_on_failure(self):
        for path in [r"S:\private\mod", "/home/build/private/mod"]:
            self.table["rules"][0]["evidence"][0]["location"] = path
            write(self.live, self.table)
            with contextlib.redirect_stdout(io.StringIO()) as stream:
                self.assertEqual(1, protocol.main(self.root))
            self.assertNotIn("private", stream.getvalue())
            self.assertFalse(json.loads(stream.getvalue())["ok"])

    def test_malformed_or_stale_baseline_fails_closed(self):
        for data in ["{}", '{"schema":1,"schema":2}', "not json"]:
            write(self.base, data)
            self.assertFalse(protocol.audit(self.root)["ok"])
        self.floor("LIVE_UNIFIED")
        write(self.base, self.base.read_text().replace(ROUTE, "removed"))
        self.check(False, "removed routes")


if __name__ == "__main__":
    unittest.main()
