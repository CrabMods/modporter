"""Protocol checks run on disposable, catalog-valid components without a Java toolchain."""
import contextlib
import io
import json
from pathlib import Path
import re
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import check_protocol as protocol
import check_components
import ci_scope
import components
import rules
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

    def floor(self, tier, parser=True):
        adopted = ["GradleDslParser"] if parser else []
        if tier == "LIVE_UNIFIED":
            adopted.append("UnifiedRulePassAdapter")
        rows = {} if tier is None else {ROUTE: dict(informational=dict(tier=tier, formats=[".kt"]),
                                                    adopted=adopted, missingRegistrations=[], fallbacks=[])}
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
        report = json.loads(out.getvalue())
        self.assertEqual(1, report["tiers"]["LIVE_UNIFIED"])
        self.assertEqual({"routes": 1, "failedRoutes": 0}, report["new_route_required"])
        self.assertEqual(0, report["required_black_box"]["failedRoutes"])

    def test_shadow_promotion_and_live_demotion(self):
        self.floor("SHADOW_ONLY")
        self.assertEqual("LIVE_UNIFIED", self.check(True)["tier"])
        self.shadow_only()
        self.assertEqual("SHADOW_ONLY", self.check(True)["tier"])
        self.floor("LIVE_UNIFIED")
        self.check(False, "adopted UnifiedRulePassAdapter")
        self.shadow.unlink()
        self.assertEqual("LEGACY", self.check(False, "adopted UnifiedRulePassAdapter")["tier"])
        self.floor("SHADOW_ONLY")
        self.assertEqual("LEGACY", self.check(True)["tier"])

    def test_new_routes_require_parser_but_allow_any_internal_format(self):
        self.floor(None)
        self.shadow_only()
        self.assertEqual("SHADOW_ONLY", self.check(True)["tier"])
        self.shadow.unlink()
        self.assertEqual("LEGACY", self.check(True)["tier"])
        write(self.gradle, GRADLE.replace("GradleDslParser", "PrivateParser"))
        row = self.check(False, "new route requires shared GradleDslParser")
        self.assertTrue(row["new_route_required"])
        self.assertFalse(row["required_black_box"])
        self.floor("LEGACY", parser=False)
        self.assertFalse(self.check(True)["newRoute"])
        self.floor("LEGACY")
        self.check(False, "adopted GradleDslParser regressed")

    def test_grandfathering_cannot_waive_boundary_checks(self):
        self.shadow_only()
        self.floor("SHADOW_ONLY", parser=False)
        legacy = GRADLE.replace("GradleDslParser.parse(text)", 'Regex("dependencies")')
        write(self.gradle, legacy)
        self.assertEqual("BESPOKE", self.check(True)["gradle"])
        for change, reason in [(legacy + "\nm.acceptFallback(reason)", "unauthorized fallback"),
                               (legacy.replace("registeredRuleIds", "other"), "missing registeredRuleIds"),
                               (legacy.replace('setOf("build")', 'setOf("build","build")'), "duplicate rule ID")]:
            write(self.gradle, change)
            self.assertTrue(self.check(False, reason)["required_black_box"])

    def test_new_route_still_requires_registration_and_forbids_fallbacks(self):
        self.floor(None)
        self.shadow_only()
        self.shadow.unlink()
        write(self.gradle, GRADLE.replace("registeredRuleIds", "other") + "\nm.acceptFallback(reason)")
        row = self.check(False, "unauthorized fallback")
        self.assertIn("missing registeredRuleIds", row["required_black_box"])
        self.assertFalse(row["new_route_required"])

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

    def test_duplicate_literal_id_and_new_scanner_on_shared_route(self):
        write(self.gradle, GRADLE.replace('setOf("build")', 'setOf("build", "build")'))
        self.check(False, "duplicate rule ID")
        write(self.gradle, GRADLE)
        self.check(True)
        write(self.gradle.with_name("NewGradleScanner.kt"), 'val pattern = Regex("dependencies")')
        self.check(False, "adopted GradleDslParser regressed")

    def test_constant_registrations_collide_across_real_catalog_entries(self):
        other = "forge-1.8.9-to-forge-1.7.10"
        backend = self.root / "backends" / other
        edge = {"id": other, "from": TARGET, "to": SOURCE, "status": "EXPERIMENTAL",
                "validationProfile": "test", "rulePacks": ["reverse"]}
        write(backend / "component.json", {
            "module": "backend-reverse", "api": 1, "version": "1.0.0", "routes": [edge],
            "providers": {"reverse": "reverse.Provider"}, "profiles": [{"platform": SOURCE}, {"platform": TARGET}],
            "packs": [{"id": "reverse", "from": TARGET, "to": SOURCE, "revision": 1}],
            "smoke": {other: {"adapter": "legacy"}}})
        write(self.pipeline.with_name(other + ".json"), dict(id=other, packs=["reverse"], tables={}, directionSpecific=[]))
        provider = '''package reverse
            import api.JavaMigration
            internal const val META: String = "forge2fabric.metadata"
            class Provider : Pass {
                override val registeredRuleIds = setOf(META, Keys.SDK) + JavaMigration.RULES
                fun migrate(text: String) = GradleDslParser.parse(text)
            }'''
        write(backend / "src/main/kotlin/reverse/Provider.kt", provider)
        write(backend / "src/main/kotlin/reverse/Keys.kt",
              'package reverse\nobject Keys { const val SDK = "forge2fabric.sdk" }')
        write(backend / "src/main/java/api/JavaMigration.java", '''package api;
            final class JavaMigration {
                static final String PREFIX = "forge2fabric.", API = PREFIX + "entrypoint";
                static final Set<String> RULES = Set.of(API, Subscriber.TICK,
                    Subscriber.RENDER, Subscriber.TOOLTIP);
            }''')
        write(backend / "src/main/java/api/Subscriber.java", '''package api;
            final class Subscriber {
                static final String TICK = "forge2fabric.tick", RENDER = "forge2fabric.render",
                    TOOLTIP = "forge2fabric.tooltip";
            }''')
        write(backend / "src/main/java/other/Subscriber.java", '''package other;
            class Subscriber { static final String TICK = "wrong"; }''')
        self.assertTrue(protocol.audit(self.root)["ok"])
        write(self.gradle, '''package example
            import ids.Keys as Imported
            class GradlePass : Pass {
                override val registeredRuleIds = setOf(META, Imported.SDK) + Imported.API_IDS
                companion object { const val META = "forge2fabric.metadata" }
                fun read(source: String) = GradleDslParser.parse(source)
            }''')
        write(self.main / "kotlin/ids/Keys.kt", '''package ids
            object Keys {
                const val SDK = "forge2fabric.sdk"
                val API_IDS = setOf("forge2fabric.entrypoint", "forge2fabric.tick",
                                    "forge2fabric.render", "forge2fabric.tooltip")
            }''')
        status, report = self.run_cli("--json")
        self.assertEqual(1, status)
        first, second = report["routes"]
        self.assertEqual((6, 6), (first["literalRegistrations"], second["literalRegistrations"]))
        self.assertEqual(6, second["conflictingRegistrations"])
        self.assertIn("duplicate rule ID in pass registration", second["required_black_box"])
        self.assertNotIn("forge2fabric.", json.dumps(report))

    def test_constant_sets_reject_unknown_ambiguous_cyclic_duplicate_and_blank_ids(self):
        for source in [
            'const val A = "pilot.type"', 'const val A = " "',
            'const val A = B\nconst val B = A', 'const val A = "one"\nconst val A = "two"',
            '// const val A = "fake"', 'const val A = computed()',
        ]:
            with self.subTest(source=source):
                write(self.gradle, source + "\n" + GRADLE.replace('"build"', 'A'))
                self.check(False, "rule ID")
        write(self.gradle, 'const val A = "build"\n' + GRADLE.replace('"build"', 'A, "build"'))
        self.check(False, "duplicate rule ID")
        write(self.gradle, GRADLE.replace('setOf("build")', 'setOf("build") + Absent.RULES'))
        self.check(False, "unresolved")

    def test_field_ownership_import_ambiguity_and_local_shadows(self):
        write(self.main / "kotlin/api/Ids.kt", 'package api\nobject Ids { const val PREFIX = "pilot." }')
        write(self.main / "kotlin/alt/Ids.kt", 'package alt\nobject Ids { const val PREFIX = "other." }')
        source = '''package example
            import api.Ids.PREFIX
            class GradlePass internal constructor(val context: Context) : Pass {
                override val registeredRuleIds = setOf(PREFIX + SUFFIX)
                fun read(text: String) {
                    val PREFIX = "local."
                    GradleDslParser.parse(text)
                }
                companion object { const val SUFFIX = "type" }
            }'''
        write(self.gradle, source)
        self.check(False, "duplicate rule ID")
        write(self.gradle, source.replace("api.Ids", "alt.Ids"))
        self.check(True)
        write(self.gradle, source.replace("import api.Ids.PREFIX", "import api.Ids.*\nimport alt.Ids.*"))
        self.check(False, "unresolved")

    def test_java_getter_and_named_set_membership(self):
        java = '''package api;
            import static rules.Ids.BUILD;
            class JavaPass implements Pass {
                public Set<String> getRegisteredRuleIds() { return Set.of(BUILD); }
            }'''
        write(self.main / "java/api/JavaPass.java", java)
        write(self.main / "java/rules/Ids.java", '''package rules;
            class Ids { public static final String BUILD = "build"; }''')
        self.check(False, "duplicate rule ID")
        write(self.gradle, 'object Ids { val ALL = setOf("build") }\n' + GRADLE.replace('setOf("build")', 'Ids.ALL'))
        row = self.check(True)
        self.assertEqual(1, row["literalRegistrations"])
        self.assertEqual(1, row["informational"]["namedSetOverlaps"])
        write(self.gradle, 'object Ids { val ALL = setOf("build", "build") }\n' +
              GRADLE.replace('setOf("build")', 'Ids.ALL'))
        self.check(False, "duplicate rule ID")

    def test_single_pass_delegation_checks_the_forwarded_pass_and_publication(self):
        wrapper = '''class Staging {
            fun wrap(pass: Pass): Pass = object : Pass by pass, ProjectScopedPass {
                override fun apply(projectDir: Path): PassResult {
                    val result = pass.apply(scratch)
                    check(result.errorCount == 0)
                    Files.move(scratch, projectDir)
                    return result
                }
            }
        }'''
        path = self.provider.with_name("Staging.kt")
        write(path, wrapper)
        self.assertEqual(1, self.check(True)["literalRegistrations"])
        write(self.gradle, GRADLE.replace('registeredRuleIds', 'other'))
        self.check(False, "missing registeredRuleIds")
        write(self.gradle, GRADLE.replace('"build"', '"pilot.type"'))
        self.check(False, "duplicate rule ID")
        write(self.gradle, GRADLE)
        write(path, wrapper.replace("return result", "validateFinal(); return result"))
        self.check(False, "early mutation")
        write(path, 'class Forward(private val delegate: Pass) : Pass by delegate')
        self.check(True)
        for bad in [wrapper.replace('by pass', 'by other'), wrapper.replace('by pass', 'by pass, Other by other'),
                    wrapper.replace('by pass', ''), wrapper.replace('pass: Pass', 'pass: Any'),
                    wrapper.replace('override fun apply', 'override val registeredRuleIds = emptySet()\n override fun apply'),
                    wrapper + '\nclass Bare : Pass {}']:
            with self.subTest(source=bad):
                write(path, bad)
                self.check(False, "missing registeredRuleIds")

    def test_abstract_pass_requires_registration_on_concrete_children(self):
        base = self.provider.with_name("Plans.kt")
        child = self.provider.with_name("Step.kt")
        write(base, """internal abstract class PlannedPass(private val shared: Edits) : ProjectScopedPass {
            protected abstract fun plan(root: Path): PassResult
            final override fun apply(root: Path) = plan(root)
        }""")
        source = '''class Step(edits: Edits) : PlannedPass(edits) {
            override val registeredRuleIds = setOf("step")
            override fun plan(root: Path) = evaluate(root)
        }'''
        write(child, source)
        self.assertEqual(2, self.check(True)["literalRegistrations"])
        for bad in [source.replace("registeredRuleIds", "other"), source.replace('setOf("step")', 'emptySet()')]:
            write(child, bad)
            self.assertEqual(["kotlin/example/Step.kt#Step"],
                             self.check(False, "missing registeredRuleIds")["missingRegistrations"])
        write(child, source)
        write(base, base.read_text().replace("abstract class", "open class"))
        self.check(False, "missing registeredRuleIds")

    def test_transitive_generic_and_nested_pass_registrations(self):
        write(self.provider.with_name("Base.kt"), """abstract class Base : Pass {
            final override fun apply(root: Path) = evaluate(root)
        }
        abstract class Generic<T> : Base()""")
        write(self.provider.with_name("Middle.kt"), "abstract class Middle : Base()")
        child = self.provider.with_name("Step.kt")
        for declaration in ["class Step : Middle()", "class Step<T> : Generic<T>()",
                            "class Step : Generic<List<String>>()",
                            "class Outer { class Step : Base() }",
                            "class Outer : Pass { override val registeredRuleIds = setOf(\"outer\")\n"
                            "    class Step : Middle() }"]:
            with self.subTest(declaration=declaration):
                write(child, declaration)
                self.assertEqual(["kotlin/example/Step.kt#Step"],
                                 self.check(False, "missing registeredRuleIds")["missingRegistrations"])
                write(child, declaration.replace("()", '() { override val registeredRuleIds = setOf("step") }'))
                self.check(True)
        write(child, 'class Step : Middle() { class Other : Pass { override val registeredRuleIds = setOf("ok") } }')
        self.check(False, "missing registeredRuleIds")

    def test_annotated_nested_generic_pass_and_multiline_getter(self):
        write(self.provider.with_name("Base.kt"), "abstract class Base<T> : Pass")
        child = self.provider.with_name("Step.kt")
        for header in ["class Step<T> @JvmOverloads constructor(val n: Int = 0) : Base<List<T>>()",
                       'class Step<T> @Suppress("unused") @JvmOverloads constructor(val n: Int = 0) : Base<List<T>>()',
                       'class Step<T> @OptIn(A::class, B::class) @JvmOverloads internal constructor(n: Int = f()) : Base<T>()',
                       "class Step<T> @JvmOverloads() constructor(n: Int = 0) : Base<T>()",
                       "class Step<T> @kotlin.jvm.JvmOverloads internal constructor(n: Int = f()) : Base<T>()",
                       "class Step : Base<String>()"]:
            source = 'class Outer : Pass { override val registeredRuleIds = setOf("outer")\n' + header
            getter = "override val registeredRuleIds: Set<String>\n    get() =\n        "
            for body in ["", "{ " + getter + "emptySet() }", "{ " + getter + "kotlin.collections.emptySet<String>() }"]:
                with self.subTest(header=header, body=body):
                    write(child, source + " " + body + "\n}")
                    self.assertEqual(["kotlin/example/Step.kt#Step"],
                                     self.check(False, "missing registeredRuleIds")["missingRegistrations"])
            write(child, source + " { " + getter + 'setOf("step") }\n}')
            self.assertEqual(3, self.check(True)["literalRegistrations"])

    def test_grouped_constructor_annotations_preserve_inheritance(self):
        child = self.provider.with_name("Step.kt")
        write(self.provider.with_name("Base.kt"), "abstract class Base<T> : Pass")
        for annotations in ['@[Suppress("unused") JvmOverloads]',
                            '@OptIn(A::class)\n @[example.Mark(f(")"))\n JvmOverloads] internal']:
            with self.subTest(annotations=annotations):
                header = ("class Step<T> " + annotations + " constructor(val n: Int = f(g()))\n"
                          "    : Base<Map<String,\n List<out T>>>()")
                write(child, header)
                self.assertEqual(["kotlin/example/Step.kt#Step"],
                                 self.check(False, "missing registeredRuleIds")["missingRegistrations"])
                write(child, header + ' { override val registeredRuleIds = setOf("step") }')
                self.assertEqual(2, self.check(True)["literalRegistrations"])

    def test_projected_getter_type_and_annotations(self):
        child = self.provider.with_name("Step.kt")
        for result in ["Set<\n out String>", "kotlin.collections.Set<\n out kotlin.String\n>",
                       '@TypeTag(f(")")) Set<out String>\n @get:[Suppress("unused") Mark]']:
            with self.subTest(result=result):
                prefix = "class Step : Pass { override val registeredRuleIds: " + result + "\n get() = "
                write(child, prefix + "emptySet() }")
                self.assertEqual(["kotlin/example/Step.kt#Step"],
                                 self.check(False, "missing registeredRuleIds")["missingRegistrations"])
                write(child, prefix + 'setOf("step") }')
                self.assertEqual(2, self.check(True)["literalRegistrations"])

    def test_class_boundaries_survive_nested_template_strings_and_raw_quotes(self):
        child = self.provider.with_name("Step.kt")
        for literal in ['"prefix ${if (flag) "[4,)" else "[1,)"}"', '""""key": "value""""']:
            with self.subTest(literal=literal):
                header = "class Step : Pass { val label = " + literal + "\n"
                write(child, header + "override val registeredRuleIds = emptySet() }")
                self.check(False, "missing registeredRuleIds")
                write(child, header + 'override val registeredRuleIds = setOf("step") }')
                self.assertEqual(2, self.check(True)["literalRegistrations"])

    def test_getter_with_split_return_type(self):
        child = self.provider.with_name("Step.kt")
        for result in ["\n    Set<String>", " kotlin.collections.Set<\n    String\n>"]:
            header = "class Step : Pass {\n    override val registeredRuleIds:" + result + "\n    get() = "
            with self.subTest(result=result):
                write(child, header + "emptySet()\n}")
                self.assertEqual(["kotlin/example/Step.kt#Step"],
                                 self.check(False, "missing registeredRuleIds")["missingRegistrations"])
                write(child, header + 'setOf("step")\n}')
                self.assertEqual(2, self.check(True)["literalRegistrations"])

    def test_staged_delegation_requires_typed_forwarding(self):
        path = self.provider.with_name("Stage.kt")
        wrapper = """fun stage(pass: Pass): Pass = object : StagedProjectPass, Pass by pass {
            override fun apply(root: Path) = pass.apply(root)
        }"""
        write(path, wrapper)
        self.check(True)
        write(path, "class Wrapper(private val pass: Pass) : StagedProjectPass, Pass by pass")
        self.check(True)
        for bad in [wrapper.replace("by pass", "by other"), wrapper.replace("pass: Pass", "pass: Any"),
                    wrapper.replace(", Pass by pass", ""), wrapper + "\nclass Broken : Pass {}"]:
            with self.subTest(source=bad):
                write(path, bad)
                self.check(False, "missing registeredRuleIds")
        write(path, wrapper.replace("pass.apply(root)", "paths.map { it.writeText(data) }"))
        self.check(False, "early mutation")

    def test_orphan_backend_fails(self):
        write(self.root / "backends/orphan/src/main/kotlin/Pass.kt", GRADLE)
        self.check(False, "without component registration")

    def test_protocol_tooling_does_not_change_the_producer(self):
        paths = ["scripts/check_protocol.py", "docs/rules/protocol-baseline.json", "docs/rules/PROTOCOL_V1.md",
                 "scripts/rules.py", "scripts/tests/test_protocol_checker.py"]
        self.assertTrue(ci_scope.unchanged_package(paths))
        plan = check_components.plan(paths, components.load(self.root))
        self.assertEqual(["test_protocol_checker.py", "test_rule_catalog.py"], plan["python"])
        self.assertEqual([], plan["tasks"])
        self.assertEqual([], plan["routes"])

    def test_managed_checks_keep_catalog_and_selected_controls_without_mandatory_audit(self):
        selected = check_components.plan(["scripts/check_protocol.py"], components.load(self.root))
        with patch.object(sys, "argv", ["check_components.py", "--run"]), \
                patch.object(check_components, "compute", return_value=selected), \
                patch.object(check_components.subprocess, "run") as run, contextlib.redirect_stdout(io.StringIO()):
            check_components.main()
        self.assertEqual([[sys.executable, "-B", "scripts/rules.py", "check"],
                          [sys.executable, "-B", "-m", "unittest", "discover", "-s", "scripts/tests",
                           "-p", "test_protocol_checker.py"]], [call.args[0] for call in run.call_args_list])
        self.assertTrue(all(call.kwargs["check"] for call in run.call_args_list))

    def test_parameter_is_not_a_pass_but_multiple_supertypes_are(self):
        helper = self.provider.with_name("Context.kt")
        write(helper, "class Context { fun run(pass: Pass, root: Path) = pass.apply(root) }")
        self.check(True)
        write(helper, helper.read_text() + "\nclass Broken : Pass, ProjectScopedPass {}")
        self.check(False, "missing registeredRuleIds")

    def test_typed_pass_list_forwarding_does_not_bypass_registration(self):
        wrapper = '''class Route(private val steps: List<Pair<Pass, (Path) -> Plan>>) {
            fun passes(): List<Pass> = steps.mapIndexed { index, (step, _) ->
                object : ProjectScopedPass {
                    override val name = step.name
                    override val registeredRuleIds = step.registeredRuleIds
                    override fun apply(projectDir: Path) = results[index]
                }
            }
        }'''
        path = self.provider.with_name("Wrapper.kt")
        write(path, wrapper)
        self.assertEqual(1, self.check(True)["literalRegistrations"])
        for old, new in [("step.registered", "other.registered"), ("Pair<Pass", "Pair<Any"),
                         ("steps.mapIndexed", "others.mapIndexed")]:
            write(path, wrapper.replace(old, new))
            self.check(False, "unresolved or empty rule ID")
        write(path, wrapper)
        write(self.gradle, GRADLE.replace("registeredRuleIds", "other"))
        self.check(False, "missing registeredRuleIds")

    def test_legacy_internal_tables_are_informational(self):
        self.shadow_only()
        self.shadow.unlink()
        self.floor("LEGACY", parser=False)
        for name in ["old.rules", "names.tsv", "types.json"]:
            write(self.main / "resources" / name, "{}")
        row = self.check(True)
        self.assertEqual([".json", ".kt", ".rules", ".tsv"], row["informational"]["formats"])

    def test_fallback_apis_and_negative_controls(self):
        write(self.gradle, GRADLE + '\n// RuleFallback()\nval label = "acceptFallback()"\n')
        self.check(True)
        for call in ["m.acceptFallback\n (reason)", "RuleFallback(reason)", "m::acceptFallback",
                     "m.acceptFallback /* why */ (reason)"]:
            write(self.gradle, GRADLE + "\n" + call)
            self.check(False, "unauthorized fallback")

    def assert_source_violation(self, code, source, name="Candidate.kt"):
        path = self.provider.with_name(name)
        write(path, source)
        row = self.check(False, code.replace("_", " "))
        self.assertTrue(row["required_black_box"])
        self.assertFalse(row["new_route_required"])
        finding = next(f for f in row["findings"] if f["code"] == code)
        self.assertEqual(path.relative_to(self.main).as_posix(), finding["file"])
        self.assertGreater(finding["line"], 0)
        self.assertTrue(finding["hint"])
        path.unlink()
        return finding

    def test_new_route_rejects_swallowed_catches(self):
        self.floor(None)
        for body in ["", "/* ignore */", "return", "return null", "return false", "true", "Unit",
                     "return 0", 'return ""', "return original", "return@mapNotNull null", "continue",
                     "emptyList()", "return emptySet<String>()", "return PassResult(name, emptyList())",
                     "return PassResult.unchanged()", "return PassResult.noChanges(name)",
                     'logger.error("broken", ex)', "return Result.success(input)",
                     "if (fatal) return reject(ex); return null",
                     'log.warn("skipped", ex); return input', 'if (optional) { return false } else { throw ex }']:
            with self.subTest(body=body):
                self.assert_source_violation("silent_fallback", "try { migrate() } catch /* why */\n"
                                             "(ex: Exception) {\n" + body + "\n}")
        for body in ["return;", "return Collections.emptyList();", "return Optional.empty();",
                     "return Result.NO_OP;", "return input;", "ex.printStackTrace();"]:
            with self.subTest(java=body):
                self.assert_source_violation("silent_fallback", "try { run(); } catch (Exception ex) { " +
                                             body + " }", "Candidate.java")

    def test_soft_branches_and_result_defaults(self):
        self.floor(None)
        for body in ["return fallback()", "if (ok) strict() else fallbackToLegacy()",
                     "if (allowFallback) return input", "if (!hasProof) return original",
                     "val converted = rewrite(input) ?: useFallback(input)",
                     "val converted = if (valid) rewrite() else original",
                     "when (proof) { null -> fallbackValue }", "runCatching { run() }.getOrElse { input }",
                     "runCatching { rewrite(it) }.getOrDefault(false)",
                     "runCatching { resolve(it) }.getOrDefault(original)",
                     "runCatching { rewrite(it) }.recover { emptyList() }"]:
            with self.subTest(body=body):
                self.assert_source_violation("silent_fallback", body)

    def test_failure_propagation_and_unrelated_lookups_are_safe(self):
        self.floor(None)
        write(self.provider.with_name("Candidate.kt"), '''
            try { rewrite() } catch (e: Exception) { logger.error("bad", e); throw e }
            try { rewrite() } catch (e: Exception) { return refuse(e.message) }
            try { rewrite() } catch (e: Exception) { return REJECT }
            try { rewrite() } catch (e: Exception) { refusals.add(RuleRefusal(id, e)); return null }
            try { rewrite() } catch (e: Exception) { return PassResult(name, emptyList(), errors = listOf(e.message)) }
            runCatching { rewrite() }.getOrElse { throw it }
            runCatching { resolve() }.getOrDefault(false)
            val label = map.getOrDefault(key, "fallback")
            if (unrelated) return original
            val fallbackReason = diagnostic.reason
        ''')
        self.check(True)

    def test_independent_proof_or_terminal_refusal_in_a_handler(self):
        self.floor(None)
        source = '''try { bind() } catch (e: Exception) {
            if (uniqueOwner) { planTemplate(); return }
            unresolvedAt(unit, expr, e)
            return
        }'''
        write(self.provider.with_name("Handler.kt"), source)
        self.check(True)
        self.assert_source_violation("silent_fallback", source.replace("planTemplate(); return", "return false"))
        self.assert_source_violation("silent_fallback", source.replace("unresolvedAt(unit, expr, e)", ""))

    def test_identity_branching_both_operand_orders_and_selectors(self):
        self.floor(None)
        for body in ['if (ctx.modId == "sample_mod") onlyHere()', 'if ("sample_mod" != modID) return',
                     'if (metadata.id.equals("sample_mod")) edit()', 'if (mod.id == "sample_mod") edit()',
                     'if ("sample_mod".equalsIgnoreCase(ctx.getModId())) edit();',
                     'if (Objects.equals(modId, "sample_mod")) edit();',
                     'if (Objects.equals("sample_mod", modId)) edit();',
                     'if (targetModId.lowercase() in setOf("forge", "sample_mod")) edit()',
                     'when (context.modId) { "forge", "sample_mod" -> edit() }',
                     'switch (project.getModId()) { case "sample_mod": edit(); break; }',
                     'if (packageName.startsWith(/* owner */ "org.sample.")) edit()',
                     'if (pkg == "net.minecraftcopy") edit()', 'if (basePackage.contains("sample")) edit()',
                     'if (namespace == "sample_mod") edit()', 'if (targetPackage == """org.sample""") edit()']:
            with self.subTest(body=body):
                self.assert_source_violation("hardcoded_target", body)

    def test_platform_packages_metadata_and_dynamic_owners_are_safe(self):
        self.floor(None)
        write(self.provider.with_name("Candidate.kt"), '''
            val modId = "example"
            val packageName = "org.example"
            if (modId == expected || packageName == declaredPackage) preserve()
            if (packageName.startsWith("$owner.") || pkg.startsWith("net.minecraft.")) inspect()
            if ("forge".equals(modId) || namespace == "minecraft") inspect()
            when (modId) { "neoforge" -> log("example", "org.example") }
            if (modId.matches("[a-z][a-z0-9_]+")) inspect()
            if (methodName == "sample_mod") inspect()
        ''')
        self.check(True)

    def test_sdk_package_guards_do_not_exempt_mod_or_namespace_dispatch(self):
        write(self.provider.with_name("Guard.kt"), '''
            require(!pkg.startsWith("org.spongepowered") && !pkg.startsWith("cpw.mods"))
            if (wpkg == "org.joml" && simple in setOf("Vector3f", "Vector3d")) inspect()
            if ("org.spongepowered.asm".equals(packageName)) inspect()
            when (targetPackage) { "cpw.mods.fml", "org.joml" -> inspect() }
        ''')
        self.check(True)
        for body in ['modId == "org.joml"', '"cpw.mods".equals(mod.id)',
                     'namespace == "org.spongepowered"', 'packageModId == "org.joml"',
                     'pkg.startsWith("org.spongepoweredmod")', 'wpkg == "org.jomlextra"',
                     'packageName == "cpw.modsclone"', 'modId in setOf("minecraft", "example")']:
            with self.subTest(body=body):
                self.assert_source_violation("hardcoded_target", f"if ({body}) edit()")

    def test_write_before_late_refusal_validation_or_acceptance(self):
        self.floor(None)
        for mutation, gate in [
            ("file.writeText(after)", "if (!valid) return refuse(reason)"),
            ("Files.writeString(path, after)", "validateAll(plan)"),
            ("Files.write(path, bytes)", "require(complete)"),
            ("source.delete()", "return reject(reason)"),
            ("Files.deleteIfExists(input)", "if (missing) refusals.add(problem)"),
            ("Files.move(tmp, input)", "match.accept()"),
            ("Files.copy(source, target)", "verifyOwnership()"),
            ("if (write) { target.writeBytes(data) }", "if (!ok) return false"),
            ("files.forEach { it.writeText(value) }", "if (!ok) throw IllegalStateException()"),
            ("file.appendText(after)", "if (refusals.isNotEmpty()) return blocked"),
            ("target.writeText(after)", "if (!accepted) return result"),
        ]:
            with self.subTest(mutation=mutation, gate=gate):
                f = self.assert_source_violation("early_mutation",
                    "fun publish() {\n  validateFirst()\n  " + mutation + "\n  " + gate + "\n}")
                self.assertEqual((3, 4), (f["line"], f["gateLine"]))
        self.assert_source_violation("early_mutation",
            "class X { void publish() throws IOException { Files.write(path, data); check(plan); } }",
            "Candidate.java")

    def test_final_flush_requires_recovery_even_without_a_later_gate(self):
        for body in [
            "for ((path, bytes) in staged) { Files.write(path, bytes) }",
            "for (staged in targets) { Files.write(staged, bytes) }",
            "for ((path, text) in context.stagedWrites) Files.writeString(path, text, UTF_8)",
            "writes.entries.sortedBy { it.key }.forEach { (path, bytes) -> Files.write(path, bytes) }",
            "for (entry in plan) { Files.move(entry.tmp, entry.path, ATOMIC_MOVE, REPLACE_EXISTING) }",
            "pending.forEach { Files.writeString(root.resolve(it.path), it.content) }",
            "while (it.hasNext()) { Files.write(it.next().path, content) }",
            "for (Path path : staged.keySet()) { Files.write(path, staged.get(path)); }",
            "staged.forEach((path, text) -> Files.writeString(path, text));",
            "try { edits.forEach { Files.write(it.path, it.bytes) } } catch (e: Exception) { rollback(); throw e }",
        ]:
            with self.subTest(body=body):
                source = "fun flush() {\n validateAll()\n " + body + "\n}"
                hit = self.assert_source_violation("early_mutation", source)
                self.assertEqual((3, "unjournaled_loop"), (hit["line"], hit["reason"]))
                self.assertNotIn("gateLine", hit)

    def test_gate_free_iteration_and_publication_sinks(self):
        for body in [
            "do { Files.writeString(it.next(), data) } while (it.hasNext())",
            "do p.writeText(data); while (again);",
            "paths.onEach { p -> Files.write(p, bytes) }",
            "paths.map { p -> Files.writeString(p, data) }",
            "for (p in paths) p.writeText(data)",
            "paths.mapIndexed { i, p -> p.writeBytes(changes[i]) }",
            "paths.forEach { p -> Files.newOutputStream(p).use { it.write(bytes) } }",
            "paths.forEach { p -> Files.newBufferedWriter(p).use { it.write(text) } }",
            "paths.onEach { p -> p.outputStream().use { it.write(data) } }",
            "for (p in paths) FileOutputStream(p).write(bytes)",
            "for (chunk in chunks) out.write(chunk)",
            "val sink = Files.newOutputStream(file); chunks.map { sink.write(it) }",
            "paths.map(p -> Files.copy(tmp, p, REPLACE_EXISTING))",
            "paths.onEach { p -> tmp.copyTo(p, overwrite = true) }",
        ]:
            with self.subTest(body=body):
                hit = self.assert_source_violation("early_mutation", "fun flush() {\n" + body + "\n}")
                self.assertEqual("unjournaled_loop", hit["reason"])

    def test_iteration_and_lambda_output_sinks(self):
        for body in [
            "paths.flatMap { p -> Files.writeString(p, data); listOf(p) }",
            "paths.mapNotNull { p -> p.writeText(data); p }",
            "paths.forEachOrdered { p -> Files.write(p, data) }",
            "paths.forEachOrdered(p -> Files.write(p, data));",
            "Files.newOutputStream(file).use { sink -> for (p in paths) sink.write(p.bytes) }",
            "Files.newOutputStream(live).writer().use { sink -> chunks.forEach { sink.write(it) } }",
            "live.outputStream().writer(Charsets.UTF_8).buffered().use { dest -> chunks.map { dest.write(it) } }",
            "file.bufferedWriter().use { sink -> paths.map { sink.write(it) } }",
            "file.outputStream().use { dest -> chunks.forEach { dest.write(it) } }",
            "Files.newBufferedWriter(file).use { sink -> paths.flatMap { sink.write(it); listOf(it) } }",
        ]:
            with self.subTest(body=body):
                hit = self.assert_source_violation("early_mutation", "fun flush() { " + body + " }")
                self.assertEqual("unjournaled_loop", hit["reason"])

    def test_writer_append_and_extension_sinks(self):
        for method in ["append", "appendLine", "appendText", "writeBytes", "writeText"]:
            with self.subTest(method=method):
                source = ("fun flush() { Files.newBufferedWriter(file).use { sink -> "
                          f"chunks.forEach {{ sink.{method}(it) }} }} }}")
                hit = self.assert_source_violation("early_mutation", source)
                self.assertEqual("unjournaled_loop", hit["reason"])
        write(self.provider.with_name("Buffer.kt"), """fun collect() {
            val sink = StringBuilder()
            chunks.forEach { sink.append(it) }
            val writer = StringWriter()
            chunks.forEach { writer.appendLine(it) }
        }""")
        write(self.provider.with_name("Buffer.java"), """class Buffer {
            String collect() {
                var out = new StringBuilder();
                for (String chunk : chunks) out.append(chunk);
                return out.toString();
            }
        }""")
        self.check(True)

    def test_grouped_stream_receivers(self):
        for receiver in ["(sink)", "((sink))", "(\n ( /* outer /* ) */ still */ sink )\n )"]:
            with self.subTest(receiver=receiver):
                body = ".use { sink -> chunks.forEach { " + receiver + ".append(it) } } }"
                hit = self.assert_source_violation("early_mutation", "fun flush() { Files.newBufferedWriter(file)" + body)
                self.assertEqual("unjournaled_loop", hit["reason"])
                write(self.provider.with_name("Memory.kt"), "fun flush() { StringWriter()" + body)
                write(self.provider.with_name("Buffer.kt"), "fun flush() { Files.newBufferedWriter(file)"
                      + body.replace(receiver + ".append", "buffer(" + receiver + ").append"))
                self.check(True)

    def test_lambda_parameter_names_skip_balanced_types(self):
        for params in ["(items: List<*>, tmp: Path)",
                       "(items: Map<\n String, List<out Pair<*, Path?>>>, tmp: Path)",
                       "items: Map<*, List<Path>>, tmp: Path",
                       "(f: (List<*>, String) -> Path, tmp: Path): Pair<Fn, Path>"]:
            with self.subTest(params=params):
                source = ('fun flush() { val tmp = Files.createTempFile("a", "b"); pairs.forEach { '
                          + params + ' -> tmp.writeText(data) } }')
                hit = self.assert_source_violation("early_mutation", source)
                self.assertEqual("unjournaled_loop", hit["reason"])
                write(self.provider.with_name("Temp.kt"), source.replace("tmp: Path", "other: Path"))
                self.check(True)

    def test_typed_destructuring_shadows_temporary_only_inside_lambda(self):
        prefix = 'fun save() { val tmp = Files.createTempFile("a", "b"); '
        for params in ["(text: String, tmp: Path)", "(text: kotlin.String, tmp: java.nio.file.Path)"]:
            with self.subTest(params=params):
                loop = "pairs.forEach { " + params + " -> tmp.writeText(text) }"
                hit = self.assert_source_violation("early_mutation", prefix + loop + " }")
                self.assertEqual("unjournaled_loop", hit["reason"])
        write(self.provider.with_name("Temp.kt"), prefix + """
            pairs.forEach { (text: String, tmp: Path) -> consume(tmp, text) }
            pairs.forEach { (text: String, other: Path) -> tmp.writeText(text) }
        }""")
        self.check(True)

    def test_temp_names_are_not_private_destinations(self):
        for body in [
            "for (tmp in paths) Files.writeString(tmp, data)",
            "val tmp = path; paths.map { Files.copy(it, tmp) }",
            "val stage = live; paths.onEach { stage.resolve(it).writeText(data) }",
            "val tmp = path; Files.writeString(tmp, data); check(valid)",
            "val tmp = path; tmp.writeText(data); validate()",
            'val tmp = Files.createTempFile("a", "b"); paths.map { tmp -> tmp.writeText(data) }',
            'val tmp = Files.createTempFile("a", "b"); paths.map { tmp: Path -> tmp.writeText(data) }',
            'val tmp = Files.createTempFile("a", "b"); for (tmp in paths) Files.write(tmp, data)',
            'val tmp = Files.createTempFile("a", "b"); paths.map { val (tmp, data) = it; tmp.writeText(data) }',
            'val tmp = Files.createTempFile("a", "b"); run { var (_, tmp: Path) = pair; Files.write(tmp, b); check(ok) }',
            'val tmp = Files.createTempFile("a", "b").resolveSibling(live); paths.map { tmp.writeText(it) }',
            'val tmp = Files.createTempDirectory("a"); paths.map { tmp.resolve("../live").writeText(it) }',
        ]:
            with self.subTest(body=body):
                self.assert_source_violation("early_mutation", "fun flush() { " + body + " }")

    def test_publication_scope_and_private_destinations(self):
        write(self.provider.with_name("Scratch.kt"), """fun plan() {
            val stage = Files.createTempDirectory("stage")
            val scratch = Files.createTempDirectory("scratch")
            val tmp = Files.createTempFile("copy", ".tmp")
            run { val (tmp, data) = pair; consume(tmp, data) }
            do { consume(it.next()) } while (it.hasNext())
            Files.writeString(single, data)
            paths.map { p -> stage.resolve(p.fileName).writeText(data) }
            paths.onEach { p -> p.copyTo(tmp) }
            paths.map { p -> Files.copy(p, scratch.resolve(p.fileName)) }
            ByteArrayOutputStream().use { sink -> paths.map { sink.write(it) } }
            ByteArrayOutputStream().writer().use { sink -> chunks.forEach { sink.write(it) } }
            val output = ByteArrayOutputStream()
            for (p in paths) output.write(p.bytes)
            paths.map { p -> Files.readString(p) }
            file.writeText(finalText)
        }""")
        self.check(True)

    def test_journal_preimage_survives_until_rollback(self):
        source = """fun flush() {
            val journal = linkedMapOf<Path, String>()
            try {
                for (p in paths) {
                    journal[p] = Files.readString(p)
                    Files.writeString(p, data)
                }
            } catch (e: IOException) {
                for ((p, old) in journal.entries.toList().asReversed()) {
                    Files.writeString(p, old)
                }
                throw e
            }
        }"""
        path = self.provider.with_name("Undo.kt")
        write(path, source)
        self.check(True)
        for prefix, suffix in [
            ("", "journal[p] = data"), ("", "journal.keys.clear()"), ("", "journal.put(p, data)"),
            ("val journal = linkedMapOf<Path, String>()", ""),
            ("if (\n shouldSave(p)\n )", ""), ("if (save)\n", ""), ("if (!save) log(p) else", ""),
        ]:
            with self.subTest(prefix=prefix, suffix=suffix):
                write(path, source.replace("journal[p]", prefix + "\n journal[p]")
                      .replace("p, data)", "p, data)\n" + suffix))
                row = self.check(False, "early mutation")
                self.assertIn(1 + path.read_text().split("Files.writeString(p, data)")[0].count("\n"),
                              [f["line"] for f in row["findings"]])

    def test_map_journal_cannot_replace_first_preimage_or_escape_through_alias(self):
        source = """fun flush() {
            val journal = linkedMapOf<Path, String>()
            PREFIX
            try {
                LOOP
                    journal[p] = Files.readString(p)
                    Files.writeString(p, data)
                    AFTER
                }
            } catch (e: IOException) {
                for ((p, old) in journal.entries.toList().asReversed()) { Files.writeString(p, old) }
                throw e
            }
        }"""

        def batch(loop, prefix="", after=""):
            return source.replace("LOOP", loop).replace("PREFIX", prefix).replace("AFTER", after)

        plain = "for (p in paths) {"
        reverse = source.replace("val journal =", "val alias =").replace("PREFIX", "val journal = alias")
        reverse = reverse.replace("LOOP", plain)
        for case in [batch("for (p in listOf(live, live, staged)) {"),
                     batch("for (p in listOf(live, again, staged)) {", "val again = live"),
                     batch("for (p in listOf(live, again, staged)) {", "val again = (live)"),
                     batch("for (p in listOf(live, again)) {", "val first = (live) ; val again = (( first ))"),
                     reverse.replace("AFTER", "alias.clear()"),
                     reverse.replace("val journal = alias", "val keys = alias.keys; val journal = (alias)")
                     .replace("AFTER", "keys.clear()"),
                     batch("for (p in listOf(live, live) + rest.distinct()) {"),
                     batch("listOf(live, staged, live).forEach { p ->"),
                     batch(plain, "val paths = listOf(live, staged, live)"),
                     batch("for (unused in paths) {"),
                     batch(plain, "val alias = journal", "alias.clear()"),
                     batch(plain, "val alias: MutableMap<Path, String> = journal; val other = alias", "other.remove(p)")]:
            with self.subTest(case=case):
                hit = self.assert_source_violation("early_mutation", case)
                self.assertEqual((7, "unjournaled_loop"), (hit["line"], hit["reason"]))
        for case in [batch(plain, "val alias = separate", "alias.clear()"),
                     reverse.replace("AFTER", "separate.clear()"),
                     batch("for (p in listOf(live, again)) {", "val again = (staged)"),
                     batch("listOf(live, staged).forEach { p ->"),
                     batch("for (p in listOf(live, staged, live).distinct()) {")]:
            write(self.provider.with_name("Undo.kt"), case)
            self.check(True)

    def test_delayed_path_and_multiline_journal_aliases(self):
        source = """fun flush() {
            val alias = linkedMapOf<Path, String>()
            PREFIX
            try {
                for (p in listOf(live, again)) {
                    journal[p] = Files.readString(p)
                    Files.writeString(p, data)
                    AFTER
                }
            } catch (e: IOException) {
                for ((p, old) in journal.entries.toList().asReversed()) { Files.writeString(p, old) }
                throw e
            }
        }"""
        for decl in ["val journal: MutableMap<\n Path, String> = alias",
                     "val via: MutableMap<Path,\n String>; val journal = ((alias)); via = (journal)",
                     "val via = ((alias)); val journal: MutableMap<\n Path, String>\n journal = ((via))"]:
            with self.subTest(decl=decl):
                case = source.replace("PREFIX", decl + "\n val again: Path; again = (live)")
                distinct = case.replace("(live)", "(other)")
                for bad in [case.replace("AFTER", ""), distinct.replace("AFTER", "alias.clear()"),
                            distinct.replace("AFTER", "journal.clear()")]:
                    with self.subTest(bad=bad):
                        hit = self.assert_source_violation("early_mutation", bad)
                        self.assertEqual("unjournaled_loop", hit["reason"])
                        self.assertEqual(bad[:bad.index("Files.writeString(p, data)")].count("\n") + 1, hit["line"])
                safe = distinct.replace("AFTER", "separate.clear()")
                write(self.provider.with_name("Undo.kt"), safe)
                self.check(True)

    def test_reverse_journal_requires_overwriting_restore_options(self):
        source = """fun flush() {
            try {
                for (p in paths) {
                    journal[p] = Files.readString(p)
                    Files.writeString(p, data)
                }
            } catch (e: IOException) {
                for ((p, old) in journal.entries.toList().asReversed()) {
                    Files.writeString(p, old OPTIONS)
                }
                throw e
            }
        }"""
        path = self.provider.with_name("Undo.kt")
        for value in ["", ", UTF_8", ", StandardOpenOption.TRUNCATE_EXISTING, WRITE",
                      ", StandardCharsets.UTF_8, CREATE, WRITE, TRUNCATE_EXISTING"]:
            write(path, source.replace(" OPTIONS", value))
            self.check(True)
        for options in ["APPEND", "StandardOpenOption.APPEND", "WRITE", "CREATE", "CREATE_NEW",
                        "TRUNCATE_EXISTING, APPEND", "TRUNCATE_EXISTING, DELETE_ON_CLOSE",
                        "custom.TRUNCATE_EXISTING", "UTF_16", "unknown"]:
            with self.subTest(options=options):
                write(path, source.replace(" OPTIONS", ", " + options))
                self.assertIn(5, [f["line"] for f in self.check(False, "early mutation")["findings"]])
        write(path, source.replace("readString", "readAllBytes").replace("writeString", "write")
              .replace(" OPTIONS", ", APPEND"))
        self.check(False, "early mutation")

    def test_preimages_must_match_the_failed_batch_and_destination(self):
        source = '''fun flush() {
            val journal = mutableListOf<Pair<Path, ByteArray>>()
            try {
                for ((path, data) in staged) {
                    journal.add(path to Files.readAllBytes(path))
                    Files.write(path, data)
                }
            } catch (failure: Exception) {
                for ((target, old) in journal.asReversed()) { Files.write(target, old) }
                throw failure
            }
        }'''
        path = self.provider.with_name("Publish.kt")
        write(path, source)
        self.check(True)
        for old, new in [("readAllBytes(path)", "readAllBytes(other)"), ("write(path,", "write(other,"),
                         ("journal.asReversed()", "wrong.asReversed()"), ("target, old) }", "wrong, old) }"),
                         ("throw failure", "log(failure)"), ("Files.write(target", "if (false) Files.write(target"),
                         ("journal.add", "if (false) journal.add"),
                         ("Files.write(path, data)", "Files.write(path, data); validate()"),
                         ("Files.write(path, data)", "Files.write(path, data); journal.clear()")]:
            with self.subTest(change=new):
                write(path, source.replace(old, new))
                self.check(False, "early mutation")
        write(path, source + "\nfun other() { pending.forEach { Files.write(it.path, it.bytes) } }")
        self.check(False, "early mutation")

    def test_backup_copy_journal_restores_replacements(self):
        source = '''fun publish() {
            val journal = mutableListOf<Pair<Path, Path>>()
            try {
                staged.forEach { (path, replacement) ->
                    val backup = Files.createTempFile(path.parent, "bak", ".tmp")
                    Files.copy(path, backup, REPLACE_EXISTING)
                    journal += path to backup
                    Files.move(replacement, path, REPLACE_EXISTING)
                }
            } catch (e: Throwable) {
                journal.asReversed().forEach { (file, prior) -> Files.move(prior, file, REPLACE_EXISTING) }
                throw e
            }
        }'''
        path = self.provider.with_name("Publish.kt")
        write(path, source)
        self.check(True)
        for old, new in [("copy(path", "copy(other"), ("path to backup", "path to replacement"),
                         ("Files.copy(path", "if (\n shouldSave(path)\n )\n Files.copy(path"),
                         ("Files.createTempFile", "reuseSingleBackup"),
                         ("move(prior, file", "move(file, prior"), ("throw e", "return"),
                         ("prior, file, REPLACE_EXISTING", "prior, file"),
                         ("prior, file, REPLACE_EXISTING", "prior, file, ATOMIC_MOVE")]:
            write(path, source.replace(old, new))
            self.check(False, "early mutation")

    def test_destructive_replace_needs_paired_restoration(self):
        for moves in [
            "Files.move(source, tmp, REPLACE_EXISTING)\n Files.move(tmp, target, REPLACE_EXISTING)",
            "Files.move(source, tmp)\n Files.move(tmp, target, REPLACE_EXISTING)",
            "Files.move(target, backup, StandardCopyOption.REPLACE_EXISTING);\n"
            " Files.move(staged, target, ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);",
            "Files.move(a, root.resolve(x), REPLACE_EXISTING); Files.move(b, root.resolve(y), REPLACE_EXISTING)",
        ]:
            hit = self.assert_source_violation("early_mutation", "fun publish() {\n " + moves + "\n}")
            self.assertEqual((2, "sequential_replace"), (hit["line"], hit["reason"]))
        safe = '''fun publish() {
            Files.move(target, backup, REPLACE_EXISTING)
            try { Files.move(staged, target, REPLACE_EXISTING) }
            catch (failure: IOException) { Files.move(backup, target, REPLACE_EXISTING); throw failure }
        }'''
        write(self.provider.with_name("Swap.kt"), safe)
        self.check(True)
        for change in [safe.replace("backup, target", "wrong, target"), safe.replace("throw failure", "return"),
                       safe.replace("Files.move(backup", "if (false) Files.move(backup"),
                       safe.replace("fun publish() {", "fun publish() { for (target in targets) {") + "}"]:
            self.assert_source_violation("early_mutation", change)

    def test_move_chains_across_blocks_and_intervening_moves(self):
        first = "Files.move(live, backup, REPLACE_EXISTING)"
        last = "Files.move(staged, live, REPLACE_EXISTING)"
        for body in [first + "\nFiles.move(tmp1, tmp2)\n" + last,
                     first + "\nif (publish) { " + last + " }",
                     "if (save) { " + first + " }\nrun { Files.move(staged, live) }",
                     "Files.move(live, backup)\nFiles.move(x, y)\n" + last,
                     "if (a) " + first + " else Files.move(x, y)\n" + last]:
            with self.subTest(body=body):
                hit = self.assert_source_violation("early_mutation", "fun publish() {\n" + body + "\n}")
                self.assertEqual((2, "sequential_replace"), (hit["line"], hit["reason"]))

    def test_successful_move_can_reach_catch(self):
        first = "Files.move(live, backup, REPLACE_EXISTING)"
        last = "Files.move(staged, live, REPLACE_EXISTING)"
        for later in ["Files.delete(marker)", "finish()", "throw failure"]:
            source = f"fun publish() {{ try {{ {first}\n {later} }} catch (e: IOException) {{ {last}; throw e }} }}"
            self.assertEqual("sequential_replace", self.assert_source_violation("early_mutation", source)["reason"])
        write(self.provider.with_name("Retry.kt"), "fun publish() { try { " + first +
              " } catch (e: AtomicMoveNotSupportedException) { " + first + " } }")
        self.check(True)

    def test_throwing_if_arm_can_reach_catch_replacement(self):
        source = """fun publish() {
            try {
                if (flag) {
                    Files.move(live, backup, REPLACE_EXISTING)
                    throw IOException()
                }
            } catch (e: IOException) {
                Files.move(staged, live, REPLACE_EXISTING)
                throw e
            }
        }"""
        hit = self.assert_source_violation("early_mutation", source)
        self.assertEqual((4, "sequential_replace"), (hit["line"], hit["reason"]))

    def test_throwing_catch_arm_can_reach_finally_replacement(self):
        source = """fun publish() {
            try {
                throw IOException()
            } catch (e: IOException) {
                if (flag) {
                    Files.move(live, backup, REPLACE_EXISTING)
                    throw IOException()
                }
            } finally {
                Files.move(staged, live, REPLACE_EXISTING)
            }
        }"""
        hit = self.assert_source_violation("early_mutation", source)
        self.assertEqual((6, "sequential_replace"), (hit["line"], hit["reason"]))
        for boundary in ["", "}", "} finally { close() }"]:
            with self.subTest(boundary=boundary):
                choice = source.replace("} finally {", boundary)
                if boundary:
                    choice = choice.replace("REPLACE_EXISTING)\n            }", "REPLACE_EXISTING)")
                write(self.provider.with_name("Choice.kt"), choice)
                self.check(True)

    def test_annotated_catch_exits_still_run_finally(self):
        for parameter in ['@Suppress("UNUSED_PARAMETER") e: IOException',
                          '@[Suppress(")") Mark(nested(1))]\n e: IOException',
                          '@a.Mark("""} )""") @B(f(g())) e: IOException']:
            with self.subTest(parameter=parameter):
                source = """fun publish() {
                    try { work() } catch (PARAM) {
                        if (flag) { Files.move(live, backup, REPLACE_EXISTING); throw e }
                    } catch (other: Exception) { throw other }
                    finally { Files.move(staged, live, REPLACE_EXISTING) }
                }""".replace("PARAM", parameter)
                hit = self.assert_source_violation("early_mutation", source)
                self.assertEqual("sequential_replace", hit["reason"])
                write(self.provider.with_name("Choice.kt"), source.replace("finally {", "finally { close() }; run {"))
                self.check(True)

    def test_mutually_exclusive_moves_are_not_sequential(self):
        first = "Files.move(live, backup, REPLACE_EXISTING)"
        last = "Files.move(staged, live, REPLACE_EXISTING)"
        for body in [f"if (test()) {first} else {last}", f"if (a)\n {first};\nelse\n {last};",
                     f"if (a) {{ {first} }} else {last}", f"if (a) {first} else {{ {last} }}",
                     f"if (a) {{ {first}; return }}\n{last}"]:
            with self.subTest(body=body):
                write(self.provider.with_name("Choice.kt"), "fun choose() {\n" + body + "\n}")
                self.check(True)

    def test_private_staging_separate_methods_and_alternatives(self):
        write(self.provider.with_name("Scratch.kt"), '''fun prepare() {
            val stage = Files.createTempDirectory("stage")
            val stagedRun = Files.createTempDirectory("run")
            for ((path, data) in staged) {
                val pending = Files.createTempFile(path.parent, "scratch", ".tmp")
                Files.write(pending, data)
                Files.writeString(stage.resolve(path.fileName), text)
                val staged = stagedRun.resolve("out")
                Files.writeString(staged, text)
            }
            if (a) { Files.move(x, y, REPLACE_EXISTING) } else { Files.move(z, y, REPLACE_EXISTING) }
        }
        fun publish() { Files.move(a, b, REPLACE_EXISTING) }
        fun other() { Files.move(c, d, REPLACE_EXISTING) }''')
        self.check(True)

    def test_reverse_rollback_only_exempts_the_paired_stale_and_restore_probes(self):
        source = '''fun publish() {
            val applied = mutableListOf<String>()
            fun unchanged(key: String): Boolean {
                val file = root.resolve(key)
                return Files.isRegularFile(file) && Files.readString(file) == before.getValue(key)
            }
            try {
                for ((key, temp) in staged) {
                    val file = root.resolve(key)
                    if (key == JSON) {
                        Files.createLink(file, temp)
                    } else {
                        check(unchanged(key))
                        Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING)
                    }
                    applied.add(key)
                }
                check(unchanged(TOML)) { "stale" }
                Files.delete(root.resolve(TOML))
            } catch (failure: Exception) {
                applied.asReversed().forEach { key ->
                    try {
                        val file = root.resolve(key)
                        check(Files.readString(file) == edits.getValue(key))
                        if (key == JSON) {
                            check(Files.isSameFile(file, staged.getValue(key)))
                            Files.delete(file)
                        } else {
                            Files.move(stage(key, before.getValue(key)), file, ATOMIC_MOVE, REPLACE_EXISTING)
                        }
                    } catch (rollback: Exception) {
                        failure.addSuppressed(rollback)
                    }
                }
                throw IOException("failed", failure)
            }
        }'''
        write(self.provider.with_name("Publish.kt"), source)
        self.check(True)
        for before, after in [
            ("applied.asReversed()", "other.asReversed()"), ("applied.asReversed()", "applied"),
            ("applied.add(key)", "applied.add(other)"), ("ATOMIC_MOVE,", ""),
            ("throw IOException", "log"), ("stage(key, before", "stage(key, edits"),
            ("Files.move(stage", "if (false) Files.move(stage"),
            ("Files.createLink(file", "Files.createLink(other"),
            ("return Files.isRegularFile", "return ruleAccepted() && Files.isRegularFile"),
            ("check(unchanged(TOML))", "check(validRule(TOML))"),
            ("check(unchanged(TOML))", "if (!ok) return refuse(rule)\n check(unchanged(TOML))"),
            ("check(Files.isSameFile", "verifyOwnership(); check(Files.isSameFile"),
            ("val applied =", "target.writeText(bytes)\n val applied ="),
            ('throw IOException("failed", failure)', 'throw IOException("failed", failure)\n } finally { validateAll()'),
        ]:
            with self.subTest(change=after):
                self.assert_source_violation("early_mutation", source.replace(before, after))

    def test_atomic_restoration_readback_does_not_excuse_a_later_rule_check(self):
        source = '''fun publish() {
            try { publishAll() } catch (failure: Exception) {
                applied.asReversed().forEach { key ->
                    val file = root.resolve(key)
                    Files.move(stage(key, before.getValue(key)), file, ATOMIC_MOVE, REPLACE_EXISTING)
                    check(Files.readString(file) == before.getValue(key))
                }
                throw failure
            }
        }'''
        write(self.provider.with_name("Rollback.kt"), source)
        self.check(True)
        for unsafe in [source.replace("== before", "== other"), source.replace("asReversed().", ""),
                       source.replace("ATOMIC_MOVE,", ""), source.replace("throw failure", "return"),
                       source.replace("throw failure", "verifyRules(); throw failure"),
                       source.replace("check(Files", "if (!ok) return refuse(id)\n check(Files")]:
            self.assert_source_violation("early_mutation", unsafe)

    def test_staging_opposite_branches_arguments_and_independent_methods_are_safe(self):
        self.floor(None)
        write(self.provider.with_name("Candidate.kt"), '''
            fun publish() {
                val tmp = Files.createTempFile("plan", ".tmp")
                val staging = Files.createTempDirectory("stage")
                Files.writeString(tmp, plan)
                staging.resolve("out").writeText(after)
                if (!validateAll(plan)) return refuse(reason)
                match.accept()
                Files.move(tmp, input)
            }
            fun independent() { check(other) }
            fun commit() { if (accepted) { file.writeText(after) } else { return reject(reason) } }
            fun writeChecked() { target.writeBytes(requireNotNull(bytes)) }
            fun install() { try { Files.move(tmp, input) } catch (e: Exception) { rollback(); throw e } }
            fun other() { validate(plan); Files.writeString(path, after) }
        ''')
        write(self.provider.with_name("Separate.java"), '''
            class Separate {
                void publish() throws IOException { Files.write(target, data); }
                void inspect() { require(isValid()); }
            }
        ''')
        self.check(True)

    def test_comments_literals_and_test_sources_do_not_trigger_new_checks(self):
        self.floor(None)
        bad = 'if (modId == "bad") { file.writeText(x); validate(); } catch (e: Exception) { return null }'
        write(self.main.parent / "test/kotlin/Fixture.kt", bad)
        write(self.provider.with_name("Notes.ktfrag"), '// ' + bad + '\n/* ' + bad +
              ' */\nval a = """' + bad + '"""\nval b = "else fallback()"\nval c = \'}\'')
        self.check(True)
        self.assert_source_violation("early_mutation", bad, "Live.ktfrag")

    def test_pins_are_site_and_route_specific_with_no_format_exemptions(self):
        self.shadow_only()
        self.shadow.unlink()
        for kind, source in [("silent_fallback", "try { run() } catch (_: Exception) { return false }"),
                             ("hardcoded_target", 'if (modId == "sample") edit()'),
                             ("early_mutation", "fun edit() { file.writeText(x); validate() }")]:
            with self.subTest(kind=kind):
                self.floor("LEGACY", parser=False)
                path = self.provider.with_name("Old.kt")
                source = "// original site\n" + source
                write(path, source)
                self.check(False, kind.replace("_", " "))
                hit, = protocol.source_findings(source, protocol.mask(source))
                pin = protocol.finding_key(path.relative_to(self.main).as_posix(), hit[0], source, *hit[1:])
                baseline = protocol.read(self.base)
                baseline["routes"][ROUTE]["reviewedFindings"] = [pin]
                write(self.base, baseline)
                self.assertEqual({kind: 1}, self.check(True)["informational"]["reviewedFindings"])
                write(path, source + "\n" + source)
                self.check(False, kind.replace("_", " "))
                write(path, "/* changed */ " + source)
                self.check(False)
                write(path, source)
                self.assert_source_violation(kind, source, "Copy.kt")
                self.floor(None)
                self.assertTrue(self.check(False)["newRoute"])
                path.unlink()

    def test_bad_static_pin_is_not_a_wildcard(self):
        baseline = protocol.read(self.base)
        for pin in ["*", "silent_fallback:*", "unknown:Candidate.kt#" + "a" * 64, None]:
            baseline["routes"][ROUTE]["reviewedFindings"] = [pin]
            write(self.base, baseline)
            self.assertFalse(protocol.audit(self.root)["ok"])

    def test_duplicate_flush_lines_and_changed_journals_need_separate_review(self):
        path = self.provider.with_name("Existing.kt")
        loop = "for ((path, data) in edits) {\n Files.write(path, data)\n}\n"
        source = "fun run() {\n" + loop * 2 + "}"
        write(path, source)
        reasons = {}
        pins = [protocol.finding_key(path.relative_to(self.main).as_posix(), kind, source, start, end, reasons[start])
                for kind, start, end in protocol.source_findings(source, protocol.mask(source), reasons)]
        self.assertEqual(2, len(set(pins)))
        baseline = protocol.read(self.base)
        row = baseline["routes"][ROUTE]
        row["reviewedFindings"] = pins[:1]
        write(self.base, baseline)
        self.assertEqual(1, len(self.check(False)["findings"]))
        row["reviewedFindings"] = sorted(pins)
        write(self.base, baseline)
        self.assertEqual({"early_mutation": 2}, self.check(True)["informational"]["reviewedFindings"])
        write(path, source.replace("fun run() {", "fun run() { journal.clear()"))
        self.assertEqual(2, len(self.check(False)["findings"]))

    def test_stale_pins_block_removed_changed_and_deleted_sites(self):
        path = self.provider.with_name("Old.kt")
        source = "fun flush() { paths.onEach { it.writeText(data) } }"
        write(path, source)
        reasons = {}
        hit, = protocol.source_findings(source, protocol.mask(source), reasons)
        pin = protocol.finding_key(path.relative_to(self.main).as_posix(), hit[0], source,
                                   *hit[1:], reasons[hit[1]])
        baseline = protocol.read(self.base)
        baseline["routes"][ROUTE]["reviewedFindings"] = [pin]
        write(self.base, baseline)
        self.assertEqual([], self.check(True)["stalePins"])
        write(path, source + "\n" + source)
        row = self.check(False, "stale reviewed finding")
        self.assertEqual([pin], row["stalePins"])
        self.assertEqual(2, len(row["findings"]))
        write(path, "fun flush() {}")
        self.assertEqual([pin], self.check(False, "stale reviewed finding")["stalePins"])
        path.unlink()
        self.assertEqual([pin], self.check(False, "stale reviewed finding")["stalePins"])
        self.floor("LIVE_UNIFIED")
        self.check(True)

    def test_fabric_copy_pins_bind_real_destination_derivations(self):
        key = "fabric-1.18.2-to-fabric-1.19.2"
        root = protocol.ROOT
        catalog = components.Catalog({p.parent.relative_to(root).as_posix(): protocol.read(p)
                                      for p in root.glob("backends/*/component.json")})
        floor = protocol.baseline(root)[key]
        provider, = (root / catalog.owners[key] / "src/main").rglob("Fabric1182ToFabric1192RulePackProvider.kt")
        read_text = Path.read_text
        original = read_text(provider, encoding="utf-8-sig")
        clean = protocol.audit_route(root, catalog, key, floor, set())
        self.assertEqual([], clean["errors"])
        for name, live in [("tmp", "path"), ("backup", "original")]:
            with self.subTest(name=name):
                changed = re.sub(rf"val {name} = stage\([^\n]+", f"val {name} = {live}", original)
                self.assertNotEqual(original, changed)
                with patch.object(Path, "read_text", lambda path, *a, **kw:
                                  changed if path == provider else read_text(path, *a, **kw)):
                    row = protocol.audit_route(root, catalog, key, floor, set())
                self.assertTrue(row["errors"])
                self.assertEqual(3, len(row["stalePins"]))
                self.assertCountEqual([129, 133, 134], [f["line"] for f in row["findings"]])

    def fabric_pair(self, bad, good, error):
        """Inject probes into the actual Gradle pass, leaving the pinned provider intact."""
        root = protocol.ROOT
        key = "fabric-1.18.2-to-fabric-1.19.2"
        catalog = components.load(root)
        floor = protocol.baseline(root)[key]
        path, = (root / catalog.owners[key] / "src/main").rglob("Fabric1182GradleBuildPass.kt")
        read_text = Path.read_text
        original = read_text(path, encoding="utf-8-sig")
        for violation, snippet in [(True, bad), (False, good)]:
            with self.subTest(violation=violation, snippet=snippet):
                with patch.object(Path, "read_text", lambda file, *a, **kw:
                                  original + "\n" + snippet if file == path else read_text(file, *a, **kw)):
                    row = protocol.audit_route(root, catalog, key, floor, set())
                self.assertEqual([], row["stalePins"])
                self.assertEqual({"early_mutation": 3}, row["informational"]["reviewedFindings"])
                self.assertEqual([], row["informational"]["unreviewedLegacyFindings"])
                if not violation:
                    self.assertEqual([], row["errors"])
                elif error in ("unjournaled_loop", "sequential_replace"):
                    count = 2 if "Files.writeString(p, old)" in snippet else 1
                    self.assertEqual([error] * count, [f.get("reason") for f in row["findings"]])
                    if count == 2:
                        self.assertEqual([i for i, line in enumerate((original + "\n" + snippet).splitlines(), 1)
                                          if "Files.writeString(p," in line], [f["line"] for f in row["findings"]])
                    self.assertTrue(row["required_black_box"])
                else:
                    self.assertIn(error, row["required_black_box"])

    def test_fabric_grouped_safe_calls_and_receiver_function_types(self):
        prefix = 'fun flush() { val marker = "${"/*"}"; /* a /* b */ c */ '
        for receiver in ["((sink))?", "((sink))!!", "((sink!!))?", "(sink)!!?"]:
            source = (prefix + "Files.newBufferedWriter(file).use { sink -> chunks.forEach { "
                      + receiver + ".append(it) } } }")
            self.fabric_pair(source, source.replace("Files.newBufferedWriter(file)", "StringWriter()"),
                             "unjournaled_loop")
        for params in ["(items: String.() -> Unit, tmp: Path)",
                       "items: Map<String, List<Int>>.(Int, String) -> List<Path>, tmp: Path",
                       "(items: suspend String?.() -> (Int) -> Unit, tmp: Path)"]:
            source = (prefix + 'val tmp = Files.createTempFile("a", "b"); pairs.forEach { '
                      + params + ' -> tmp.writeText(data) } }')
            self.fabric_pair(source, source.replace("tmp: Path", "other: Path"), "unjournaled_loop")

    def test_fabric_labeled_stream_lambdas(self):
        for use, loop in [("use publish@", "forEach"), ("use publish@", "forEach chunk@"),
                          ("use", "forEach chunk@")]:
            source = ("fun flush() { Files.newBufferedWriter(file)." + use + " { sink -> chunks."
                      + loop + " { ((sink))?.append(it) } } }")
            self.fabric_pair(source, source.replace("Files.newBufferedWriter(file)", "StringWriter()"),
                             "unjournaled_loop")

    def test_fabric_parenthesized_use_lambdas(self):
        for label in ["publish@ ", "", "\n  publish@\n"]:
            source = ("fun flush() { Files.newBufferedWriter(file).use(" + label
                      + "{ sink -> chunks.forEach { ((sink))?.append(it) } }) }")
            self.fabric_pair(source, source.replace("Files.newBufferedWriter(file)", "StringWriter()"),
                             "unjournaled_loop")

    def test_fabric_grouped_and_named_use_blocks(self):
        for call in ["use((publish@ BODY))", "use(block = publish@ BODY)",
                     "use(block = ((((publish@ BODY)))),)", "use(((BODY)))",
                     "use() `publish chunks`@ BODY"]:
            body = "{ sink -> chunks.forEach { ((sink))?.append(it) } }"
            source = "fun flush() { Files.newBufferedWriter(file)." + call.replace("BODY", body) + " }"
            self.fabric_pair(source, source.replace("Files.newBufferedWriter(file)", "StringWriter()"),
                             "unjournaled_loop")

    def test_fabric_generic_use_blocks(self):
        for call in ["use<java.io.BufferedWriter, Unit>(block = ((publish@ BODY)))",
                     "use<java.io.BufferedWriter, Unit> BODY",
                     "use<java.io.BufferedWriter, Unit>() BODY",
                     "use<Map<String, java.io.BufferedWriter>, Unit> publish@ BODY",
                     "use<java.io.BufferedWriter, List<List<Unit>>>() publish@ BODY"]:
            body = "{ sink -> chunks.forEach { sink.append(it) } }"
            source = "fun flush() { Files.newBufferedWriter(file)." + call.replace("BODY", body) + " }"
            self.fabric_pair(source, source.replace("Files.newBufferedWriter(file)", "StringWriter()"),
                             "unjournaled_loop")

    def test_fabric_escaped_and_anonymous_use_blocks(self):
        for call in ["`use`<java.io.BufferedWriter, Unit> { sink -> BODY }",
                     "use<java.io.BufferedWriter, Unit>(block = fun(sink: java.io.BufferedWriter) { BODY })",
                     "`use`(block = (fun(sink: java.io.BufferedWriter): Unit { BODY }),)"]:
            source = ("fun flush() { Files.newBufferedWriter(file)."
                      + call.replace("BODY", "chunks.forEach { sink.append(it) }") + " }")
            self.fabric_pair(source, source.replace("Files.newBufferedWriter(file)", "StringWriter()"),
                             "unjournaled_loop")

    def test_fabric_writer_scope_early_returns(self):
        for call, label, ref in [("sink.let { s ->", "let", "s"), ("sink.run {", "run", "this"),
                                 ("with(sink) {", "with", "this")]:
            for result in [ref, "if (other) StringWriter() else " + ref, "unknown()"]:
                source = ("fun flush() { Files.newBufferedWriter(file).use { sink -> chunks.forEach { "
                          "val dest = " + call + " if (ok) return@" + label + " RESULT; StringWriter() }; "
                          "dest.append(it) } } }")
                self.fabric_pair(source.replace("RESULT", result), source.replace("RESULT", "StringBuffer()"),
                                 "unjournaled_loop")

    def test_fabric_writer_scope_exit_ownership(self):
        source = ("fun flush() { Files.newBufferedWriter(file).use { sink -> chunks.forEach { "
                  "val dest = sink.run { fun local() { return this }; class Local { fun f() { return sink } }; "
                  "items.run { return@run this }; items.run() { return@run this }; "
                  "with(items) { return@with this }; if (ok) EXIT; StringWriter() }; dest.append(it) } } }")
        for exit_expr in ["return", "return@run", "return@run this", "return StringWriter()"]:
            self.fabric_pair(source.replace("EXIT", exit_expr), source.replace("EXIT", "return@run StringWriter()"),
                             "unjournaled_loop")

    def test_fabric_writer_scope_local_buffers(self):
        for call, ref in [("sink.let { s ->", "s"), ("sink.run {", "this"), ("with(sink) {", "this")]:
            source = ("fun flush() { Files.newBufferedWriter(file).use { sink -> chunks.forEach { "
                      "val sink = " + call + " val x = " + ref + ".toString(); LOCAL; buf }; sink.append(it) } } }")
            for bad, good in [("var buf: Any = StringBuilder(x); if (ok) buf = " + ref,
                               "val buf = StringBuilder(x)"),
                              ("val via = " + ref + "; val buf = via",
                               "val via = StringBuilder(x); val buf = via")]:
                self.fabric_pair(source.replace("LOCAL", bad), source.replace("LOCAL", good), "unjournaled_loop")

    def test_fabric_expression_and_escaped_use_arguments(self):
        for call in ["use(block = fun(sink: java.io.BufferedWriter) = BODY)",
                     "use(`block` = { sink -> BODY })",
                     "`use`(`block` = ((fun(sink: java.io.BufferedWriter): Unit = BODY)),)"]:
            source = ("fun flush() { Files.newBufferedWriter(file)."
                      + call.replace("BODY", "chunks.forEach { sink.append(it) }") + " }")
            self.fabric_pair(source, source.replace("Files.newBufferedWriter(file)", "StringWriter()"),
                             "unjournaled_loop")

    def test_fabric_scope_writer_parameters(self):
        for call in ["both.let", "both?.let", "both.also", "both?.also", "Pair(sink, StringBuilder()).let"]:
            source = ("fun flush() { Files.newBufferedWriter(file).use { sink -> val both = Pair(sink, StringBuilder()); "
                      + call + " { PARAM -> chunks.forEach { dest.append(it) } } } }")
            self.fabric_pair(source.replace("PARAM", "(dest, _)"), source.replace("PARAM", "(_, dest)"),
                             "unjournaled_loop")
        source = ("fun flush() { Files.newBufferedWriter(file).use { sink -> val both = Pair(sink, StringBuilder()); "
                  "both.let(block = { (dest, _) -> chunks.forEach { dest.append(it) } }) } }")
        self.fabric_pair(source, source.replace("(dest, _)", "(_, dest)"), "unjournaled_loop")
        for block in ["VALUE.let { d -> LOOP(d) }", "VALUE?.also { LOOP(it) }",
                      "VALUE.run { LOOP(this) }", "VALUE?.apply { LOOP(this) }", "with(VALUE) { LOOP(this) }"]:
            source = ("fun flush() { Files.newBufferedWriter(file).use { sink -> "
                      + re.sub(r"LOOP\((\w+)\)", r"chunks.forEach { part -> \1.append(part) }", block) + " } }")
            self.fabric_pair(source.replace("VALUE", "sink"), source.replace("VALUE", "StringBuilder()"),
                             "unjournaled_loop")

    def test_fabric_escaped_stream_calls(self):
        for call in ["dest.`append`(it)", "`dest`.`write`(it)", "((`dest`))?.`appendLine`(it)"]:
            source = ("fun flush() { Files.newBufferedWriter(file).use { sink -> val (dest, _) = Pair(sink, 0); "
                      "chunks.forEach { " + call + " } } }")
            self.fabric_pair(source, source.replace("Pair(sink, 0)", "Pair(StringBuilder(), sink)"),
                             "unjournaled_loop")

    def test_fabric_typed_writer_scope_results(self):
        for expr in ["sink.let { s: java.io.BufferedWriter -> s }",
                     "sink.let { s: BufferedWriter -> if (ok) StringBuilder() else s }",
                     "sink.let { it }", "sink.run { this }", "with(sink) { this }"]:
            source = ("fun flush() { Files.newBufferedWriter(file).use { sink -> chunks.forEach { "
                      "val sink = " + expr + "; sink.append(it) } } }")
            self.fabric_pair(source, source.replace("Files.newBufferedWriter(file)", "StringWriter()"),
                             "unjournaled_loop")

    def test_fabric_writer_scope_buffer_tails(self):
        for block, alias, buffer in [
            ("sink.let { s -> val x = s.toString(); RESULT }", "s", "StringBuilder(x)"),
            ("sink.let { s: java.io.BufferedWriter -> log(s)\n RESULT }", "s", "java.lang.StringBuffer()"),
            ("sink.let { log(it); RESULT }", "it", "StringWriter()"),
            ("sink.run { log(this); RESULT }", "this", "CharArrayWriter()"),
            ("with(sink) { log(this); RESULT }", "this", "ByteArrayOutputStream()"),
            ("sink.let { s -> log(s); if (ok) StringWriter() else RESULT }", "s", "StringBuilder()"),
            ("sink.run { log(this); when (n) { 0 -> RESULT; else -> StringBuffer() } }", "this", "StringWriter()"),
        ]:
            source = ("fun flush() { Files.newBufferedWriter(file).use { sink -> chunks.forEach { "
                      "val sink = " + block + "; sink.append(it) } } }")
            self.fabric_pair(source.replace("RESULT", alias), source.replace("RESULT", buffer), "unjournaled_loop")

    def test_fabric_escaped_writer_parameters(self):
        source = ("fun flush() { Files.newBufferedWriter(file).use(fun(`sink`: BufferedWriter) = "
                  "chunks.forEach { sink.append(it) }) }")
        self.fabric_pair(source, source.replace("sink.append", "StringBuilder().append"), "unjournaled_loop")
        for body in ["val (`dest`, _) = both; LOOP", "both.let { (`dest`, _) -> LOOP }"]:
            source = ("fun flush() { Files.newBufferedWriter(file).use { sink -> val both = Pair(sink, StringBuilder()); "
                      + body.replace("LOOP", "chunks.forEach { dest.append(it) }") + " } }")
            self.fabric_pair(source, source.replace("(`dest`, _)", "(_, `dest`)"), "unjournaled_loop")

    writer_scopes = [("sink.let { s ->", "s"), ("sink.run {", "this"), ("with(sink) {", "this")]

    def test_fabric_escaped_buffer_reassignment(self):
        for call, ref in self.writer_scopes:
            source = ("fun flush() { Files.newBufferedWriter(file).use { sink -> chunks.forEach { "
                      "val dest = " + call + " var buf: Appendable = StringBuilder(); if (ok) `buf` = VALUE; buf }; "
                      "dest.append(it) } } }")
            self.fabric_pair(source.replace("VALUE", ref), source.replace("VALUE", "StringBuilder()"),
                             "unjournaled_loop")

    def test_fabric_escaped_buffer_result(self):
        for call, ref in self.writer_scopes:
            source = ("fun flush() { Files.newBufferedWriter(file).use { sink -> chunks.forEach { "
                      "val dest = " + call + " val x = " + ref + ".toString(); val buf = VALUE; `buf` }; "
                      "dest.append(it) } } }")
            self.fabric_pair(source.replace("VALUE", ref), source.replace("VALUE", "StringBuilder(x)"),
                             "unjournaled_loop")

    def test_fabric_labeled_scope_arguments(self):
        source = ("fun flush() { Files.newBufferedWriter(file).use { sink -> val both = Pair(sink, StringBuilder()); "
                  "both.let(block = keep@ { (dest, _) -> chunks.forEach { dest.append(it) } }) } }")
        self.fabric_pair(source, source.replace("(dest, _)", "(_, dest)"), "unjournaled_loop")
        for call in ["with(VALUE, block = BODY)", "with(receiver = VALUE, `block` = keep@ (BODY),)",
                     "with(receiver = VALUE) BODY"]:
            source = ("fun flush() { Files.newBufferedWriter(file).use { sink -> "
                      + call.replace("BODY", "{ chunks.forEach { this.append(it) } }") + " } }")
            self.fabric_pair(source.replace("VALUE", "sink"), source.replace("VALUE", "StringBuilder()"),
                             "unjournaled_loop")

    def test_fabric_chained_stream_receivers(self):
        source = ("fun flush() { Files.newBufferedWriter(file).use { sink -> val dest = sink; "
                  "chunks.forEach { RECEIVER.append(it) } } }")
        for receiver in ["dest.also { }", "dest.apply(::fn)", "(dest)!!", "(`dest`?.also(fn))!!"]:
            self.fabric_pair(source.replace("RECEIVER", receiver), source.replace("RECEIVER", "buffer(sink)"),
                             "unjournaled_loop")
        for call, ref in self.writer_scopes:
            label = "with" if call.startswith("with") else call.split(".")[1].split()[0]
            bad = call + " if (ok) return@" + label + " " + ref + "; StringWriter() }"
            good = call + " StringBuilder(" + ref + ".toString()) }"
            self.fabric_pair(source.replace("RECEIVER", bad), source.replace("RECEIVER", good), "unjournaled_loop")
        for call in ["sink.let({ s -> RESULT })", "sink.run(block = keep@ { RESULT })",
                     "with(receiver = sink, block = keep@ { RESULT }).also(::println)"]:
            chain = source.replace("RECEIVER", call)
            self.fabric_pair(chain.replace("RESULT", "s" if ".let" in call else "this"),
                             chain.replace("RESULT", "StringBuilder()"), "unjournaled_loop")

    preserving_calls = [
        "both.also(block = keep@ { })", "both.apply(keep@ { })", "both.also(::println)",
        "both?.apply(fn)!!", "both?.also(fun(value: Pair<A, B>) { log(value) })!!",
    ]

    def test_fabric_preserving_call_destinations(self):
        for result in self.preserving_calls:
            source = self.fabric_journal("val journal = alias; val both = Pair(live, staged); "
                                         "val (again, _) = " + result)
            self.fabric_pair(source, source.replace("Pair(live, staged)", "Pair(staged, live)"),
                             "unjournaled_loop")

    def test_fabric_preserving_call_regex(self):
        for result in self.preserving_calls:
            source = ('fun probe() { val both = Pair("//", "v"); val (sig, _) = ' + result + '; Regex("^$sig") }')
            self.fabric_pair(source, source.replace('Pair("//", "v")', 'Pair("v", "//")'),
                             "adopted GradleDslParser regressed")

    def test_fabric_renamed_writer_aliases(self):
        for local in ["val dest = VALUE",
                      "val both = Pair(VALUE, OTHER); val (dest, _) = both",
                      "val via = VALUE; val both = Pair(OTHER, via); val (_, next) = both; val dest = next",
                      "val dest = VALUE; val sink = StringBuilder()",
                      "val dest = VALUE.let { s: java.io.Writer -> s }"]:
            source = ("fun flush() { Files.newBufferedWriter(file).use { sink -> chunks.forEach { "
                      + local + "; dest.append(it) } } }")
            self.fabric_pair(source.replace("VALUE", "sink").replace("OTHER", "0"),
                             source.replace("VALUE", "StringWriter()").replace("OTHER", "sink"),
                             "unjournaled_loop")

    def test_fabric_recursive_writer_aliases(self):
        for local in ["val both = Pair(A, B); val (sink, _) = both",
                      "val both = Pair(A, B); val copy = both; val (sink, _) = copy",
                      "val (sink, _) = if (ok) { val both = Pair(A, B); both } else Pair(StringBuilder(), 0)"]:
            source = ("fun flush() { Files.newBufferedWriter(file).use { sink -> chunks.forEach { "
                      + local + "; sink.append(it) } } }")
            self.fabric_pair(source.replace("A, B", "sink, 0"), source.replace("A, B", "StringBuilder(), sink"),
                             "unjournaled_loop")

    def test_fabric_writer_adapters_and_buffer_copies(self):
        for alias, buffer in [
            ("sink", "StringBuilder(sink.toString())"),
            ("sink.also { it.flush() }", "java.lang.StringBuffer(sink.toString())"),
            ("sink.apply { flush() }", "StringWriter(sink.toString().length)"),
            ("sink.let { it }", "CharArrayWriter(sink.toString().length)"),
            ("java.io.BufferedWriter(sink)", "ByteArrayOutputStream(sink.toString().length)"),
            ("PrintWriter((sink))", "StringBuilder(sink.toString()).also { log(it) }"),
            ("OutputStreamWriter(sink)", "sink.let { StringBuilder(it.toString()) }"),
            ("sink.let { BufferedWriter(it) }", "sink.let { s -> StringBuilder(s.toString()) }"),
        ]:
            source = ("fun flush() { Files.newBufferedWriter(file).use { sink -> chunks.forEach { "
                      "val sink = EXPR; sink.append(it) } } }")
            self.fabric_pair(source.replace("EXPR", alias), source.replace("EXPR", buffer), "unjournaled_loop")

    def test_fabric_writer_alias_initializers(self):
        for alias, buffer in [
            ("(sink, _) = Pair(sink, 0)", "(sink, _) = Pair(StringBuilder(), sink)"),
            ("sink = sink.also { it.flush() }", "sink = StringBuilder()"),
            ("(_, sink) = Pair(second = sink, first = 0)", "(_, sink) = Pair(second = StringBuilder(), first = sink)"),
        ]:
            source = ("fun flush() { Files.newBufferedWriter(file).use { sink -> chunks.forEach { "
                      "val LOCAL; sink.append(it) } } }")
            self.fabric_pair(source.replace("LOCAL", alias), source.replace("LOCAL", buffer), "unjournaled_loop")

    def test_fabric_writer_shadowing(self):
        for body in ["val LOCAL = StringBuilder(); sink.append(it)",
                     "var LOCAL = StringBuilder(); sink.append(it)",
                     "buffers.forEach { LOCAL -> sink.append(it) }",
                     "buffers.forEach { LOCAL: StringBuilder -> sink.append(it) }"]:
            source = ("fun flush() { Files.newBufferedWriter(file).use { sink -> chunks.forEach { "
                      + body + " } } }")
            self.fabric_pair(source.replace("LOCAL", "buf"), source.replace("LOCAL", "sink"), "unjournaled_loop")
        for body in ["val sink = sink.append(it)", "run { val sink = StringBuilder() }; sink.append(it)",
                     "sink.append(it); val sink = StringBuilder()"]:
            source = ("fun flush() { Files.newBufferedWriter(file).use(publish@ { sink -> chunks.forEach { "
                      + body + " } }) }")
            self.fabric_pair(source, source.replace("Files.newBufferedWriter(file)", "StringWriter()"),
                             "unjournaled_loop")

    def fabric_journal(self, prefix, after=""):
        return '''fun flush() {
            val marker = "${"/*"}"
            val alias = linkedMapOf<Path, String>()
            PREFIX
            try {
                for (p in listOf(live, again)) {
                    journal[p] = Files.readString(p)
                    Files.writeString(p, data)
                    AFTER
                }
            } catch (e: IOException) {
                for ((p, old) in journal.entries.toList().asReversed()) { Files.writeString(p, old) }
                throw e
            }
        }'''.replace("PREFIX", prefix).replace("AFTER", after)

    def test_fabric_self_shadowing_initializers(self):
        for local in ["val live = live; again = live",
                      "val a = live; if (next) { val a = a; again = a } else { again = other }",
                      "val a = live; if (next) { val a: Path = ((a)); again = a } else { again = other }"]:
            prefix = ("val journal = alias; val again: Path; if (flag) { " + local
                      + " } else { again = other }")
            source = self.fabric_journal(prefix)
            self.fabric_pair(source, self.fabric_journal(prefix.replace("= live;", "= staged;", 1)),
                             "unjournaled_loop")

    def test_fabric_destructured_destinations(self):
        for kind in ("val", "var"):
            for local in [
                "(a, _) = Pair(A, B); again = a",
                "(_, a) = B to A; again = a",
                "(other, _, a) = Triple(B, spare, A); again = a",
                "((a, _), _) = Pair(Pair(A, B), spare); again = a",
                "(live, _) = Pair(A, B); again = live",
                "(a, _) = Pair(A, B); if (next) { " + kind + " (a, _) = Pair(a, spare); again = a }"
                " else { again = other }",
                "(a, _) = paths(A, spare); again = a",
            ]:
                prefix = "val journal = alias; val again: Path; if (flag) { " + kind + " "
                bad = local.replace("A", "live").replace("B", "staged")
                good = local.replace("A", "staged").replace("B", "live")
                suffix = " } else { again = other }"
                self.fabric_pair(self.fabric_journal(prefix + bad + suffix),
                                 self.fabric_journal(prefix + good + suffix), "unjournaled_loop")

    def test_fabric_aliased_and_named_tuple_destinations(self):
        for local in [
            "val both = Pair(A, B); val (a, _) = both",
            "val (a, _) = Pair(first = A, second = B)",
            "val (_, a) = Pair(second = A, first = B)",
            "val both = Pair(A, B); val copy = both; val (a, _) = copy",
            "var both = Pair(A, B); both = both; val (a, _) = both",
            "val both = Triple(third = A, first = B, second = spare); val (_, _, a) = both",
            "val both = Pair(A, B); val outer = Pair(both, spare); val ((a, _), _) = outer",
        ]:
            prefix = "val journal = alias; val again: Path; " + local + "; again = a"
            self.fabric_pair(self.fabric_journal(prefix.replace("A", "live").replace("B", "staged")),
                             self.fabric_journal(prefix.replace("A", "staged").replace("B", "live")),
                             "unjournaled_loop")

    def test_fabric_branch_local_tuple_destinations(self):
        for arm in ["val both = Pair(live, staged); both",
                    "val (both, _) = Pair(Pair(live, staged), 0); both"]:
            source = self.fabric_journal("val journal = alias; val again: Path; val (a, _) = if (ok) { "
                                         + arm + " } else Pair(staged, live); again = a")
            self.fabric_pair(source, source.replace("Pair(live, staged)", "Pair(staged, live)"),
                             "unjournaled_loop")

    def test_fabric_wrapped_branch_tuple_destinations(self):
        for result in ["both.also { }", "both.apply { }", "both!!", "((both!!.also { log(it) })).apply { }!!"]:
            source = self.fabric_journal("val journal = alias; val again: Path; val (a, _) = if (ok) { "
                                         "val both = Pair(live, staged); " + result
                                         + " } else Pair(staged, live); again = a")
            self.fabric_pair(source, source.replace("Pair(live, staged)", "Pair(staged, live)"),
                             "unjournaled_loop")

    tuple_wrappers = [
        "both.also({ })", "both.apply(block = { })", "both?.also { }!!",
        "((both!!.`also`({ log(it) })))?.apply(`block` = { })!!",
        "(both?.`apply`<Pair<A, B>>() { })!!.also<Pair<A, B>> { log(it) }",
        "((both.also((({ })),))!!.apply() { })?.also(block = { })!!",
    ]

    def test_fabric_postfix_tuple_destinations(self):
        for result in self.tuple_wrappers:
            source = self.fabric_journal("val journal = alias; val again: Path; val (a, _) = if (ok) { "
                                         "val both = Pair(live, staged); " + result
                                         + " } else Pair(staged, live); again = a")
            self.fabric_pair(source, source.replace("Pair(live, staged)", "Pair(staged, live)"),
                             "unjournaled_loop")

    def test_fabric_postfix_tuple_regex(self):
        for result in self.tuple_wrappers:
            source = ('fun probe() { val (sig, _) = if (ok) { val both = Pair("//", "v"); '
                      + result + ' } else Pair("x", 0); Regex("^$sig") }')
            self.fabric_pair(source, source.replace('Pair("//", "v")', 'Pair("v", "//")'),
                             "adopted GradleDslParser regressed")

    def test_fabric_branch_local_aliases_and_conditional_journals(self):
        local = "{ val branchAlias = live; again = branchAlias }"
        for branch in ["if (c) ARM else { again = other }", "if (c) again = other else ARM",
                       "when (c) { true -> ARM; else -> again = other }",
                       "try ARM catch (e: Exception) { again = other }",
                       "if (c) ARM else { val branchAlias = other; again = branchAlias }"]:
            prefix = "val journal = alias; val again: Path; " + branch.replace("ARM", local)
            source = self.fabric_journal(prefix)
            self.fabric_pair(source, source.replace("branchAlias = live", "branchAlias = staged"),
                             "unjournaled_loop")
        for expr in ["if (c) alias else linkedMapOf<Path, String>()",
                     "if (c) other else { val via = alias; via }",
                     "when (c) { true -> other; else -> (alias) }",
                     "try { other } catch (e: IOException) { alias } finally { cleanup() }"]:
            prefix = "val again = staged; val journal = " + expr
            source = self.fabric_journal(prefix, "alias.clear()")
            self.fabric_pair(source, source.replace("alias.clear()", "unrelated.clear()"), "unjournaled_loop")

    def test_fabric_nested_template_cannot_hide_finally(self):
        for param in ["e: IOException", '@Suppress("unused") e: IOException']:
            source = '''fun publish() {
                try { work() } catch (PARAM) {
                    if (flag) { Files.move(live, backup, REPLACE_EXISTING); throw e }
                    val marker = "${"/*"}"
                } finally { Files.move(staged, live, REPLACE_EXISTING) }
            }'''.replace("PARAM", param)
            self.fabric_pair(source, source.replace("finally {", "finally { cleanup() }; run {"),
                             "sequential_replace")

    def test_fabric_grouped_move_options(self):
        for option in ["(REPLACE_EXISTING)", "((StandardCopyOption.REPLACE_EXISTING))",
                       "( ( java.nio.file.StandardCopyOption . REPLACE_EXISTING ) )"]:
            source = '''fun publish() {
                try { work() } catch (e: IOException) {
                    if (flag) { Files.move(live, backup, OPTION); throw e }
                } finally { Files.move(staged, live, OPTION) }
            }'''.replace("OPTION", option)
            self.fabric_pair(source, source.replace("finally {", "finally { cleanup() }; run {"),
                             "sequential_replace")
            self.fabric_pair(source, source.replace(option, "choose(" + option + ")"), "sequential_replace")

    def test_fabric_conditional_regex_values(self):
        for expr in ['if (ok) "x" else "//"', 'if (ok) { "//" } else "x"',
                     'if (ok) "x" else if (next) "//" else "y"',
                     'when (x) { 1 -> "x"\n 2 -> if (ok) "//" else "y"\n else -> "z" }',
                     'other ?: (if (ok) "v" else "//")', 'if (ok) "v" else (other ?: "//")',
                     'when (x) { 1 -> "v"; else -> null } ?: "//"',
                     'if (ok) "x" else { val via = "//"; via }',
                     '"/" + (if (ok) "x" else "/")', '"/" + if (ok) "x" else "/"']:
            source = 'fun probe() { val sig: String; sig = ' + expr + '; Regex("^$sig") }'
            self.fabric_pair(source, source.replace('"/', '"v'), "adopted GradleDslParser regressed")
        source = 'fun probe() { val sig = if (flag("//")) "v" else "x"; Regex(sig) }'
        self.fabric_pair(source.replace('else "x"', 'else "//"'), source, "adopted GradleDslParser regressed")

    def test_fabric_destructured_regex_values(self):
        for local in [
            'val (sig, _) = Pair(if (ok) "x" else BAD, 0)',
            'val (sig, other) = Pair(second = "v", first = if (ok) "x" else BAD); Regex(other)',
            'val both = Pair("//", BAD); val copy = both; val (_, sig) = copy',
            'val via = BAD; val both = Pair(via, "//"); val (sig, _) = both',
            'val both = Triple(second = BAD, third = "//", first = "x"); val (_, sig, _) = both',
        ]:
            source = 'fun probe() { ' + local + '; Regex("^$sig") }'
            self.fabric_pair(source.replace("BAD", '"//"'), source.replace("BAD", '"v"'),
                             "adopted GradleDslParser regressed")

    def test_fabric_branch_local_tuple_regex(self):
        for arm in ['val both = Pair("//", 0); both',
                    'val both = Pair("//", 0); val copy = both; copy']:
            source = ('fun probe() { val (sig, _) = if (ok) { ' + arm
                      + ' } else Pair("x", 0); Regex("^$sig") }')
            self.fabric_pair(source, source.replace('Pair("//", 0)', 'Pair("v", "//")'),
                             "adopted GradleDslParser regressed")

    def test_fabric_wrapped_branch_tuple_regex(self):
        for result in ["both.also { }", "both.apply { }", "both!!", "(both.apply { }!!).also { log(it) }"]:
            source = ('fun probe() { val (sig, _) = if (ok) { val both = Pair("//", "v"); '
                      + result + ' } else Pair("x", 0); Regex("^$sig") }')
            self.fabric_pair(source, source.replace('Pair("//", "v")', 'Pair("v", "//")'),
                             "adopted GradleDslParser regressed")

    def test_fabric_delegated_parent_and_getter_bodies(self):
        for delegate in ["makeRunnable()", "makeRunnable(a, nested(b, c))",
                         "factory<Pair<A, B>>(a).makeRunnable()"]:
            header = "class Probe : Runnable by " + delegate + ", Pass"
            self.fabric_pair(header, header + ' { override val registeredRuleIds = setOf("probe") }',
                             "missing registeredRuleIds")
        for getter in ["get(): Set<String> = VALUE", "get() { return VALUE }",
                       "get(): Set<String> { return VALUE }"]:
            source = "class Probe : Pass { override val registeredRuleIds: Set<String>\n " + getter + " }"
            self.fabric_pair(source.replace("VALUE", "emptySet()"), source.replace("VALUE", 'setOf("probe")'),
                             "missing registeredRuleIds")
            self.fabric_pair(source.replace("VALUE", 'setOf("probe", "probe")'),
                             source.replace("VALUE", 'setOf("probe")'), "duplicate rule ID in pass registration")

    def test_fabric_getter_returns_after_statements(self):
        for body in [
            "check(ready); return VALUE",
            'if (flag) { return VALUE }; return setOf("other")',
            'fun local(): Set<String> { return emptySet() }\n'
            'items.map pick@ { return@pick setOf("dup", "dup") }\n'
            'if (flag) return setOf("probe")\nreturn VALUE',
            'if (flag) return ((VALUE)) else return setOf("other")',
            'check(ready); return if (flag) setOf("other") else (VALUE)',
            'when (mode) { 1 -> { check(ready); return VALUE }; else -> return setOf("other") }',
        ]:
            source = ("class Probe : Pass { override val registeredRuleIds: Set<String>\n"
                      "get(): Set<String> { " + body + " } }")
            good = source.replace("VALUE", 'setOf("probe")')
            self.fabric_pair(source.replace("VALUE", "emptySet()"), good, "missing registeredRuleIds")
            self.fabric_pair(source.replace("VALUE", 'setOf("probe", "probe")'), good,
                             "duplicate rule ID in pass registration")
        source = '''class First : Pass { override val registeredRuleIds = setOf("first") }
            class Second : Pass {
                override val registeredRuleIds: Set<String> get() {
                    if (ready) return setOf("second")
                    check(other); return setOf("first")
                }
            }'''
        self.fabric_pair(source, source.replace('return setOf("first")', 'return setOf("second")'),
                         "duplicate rule ID in pass registration")

    def test_fabric_nonlocal_getter_returns(self):
        for body in ["kotlin.run { if (flag) return VALUE }", "items.forEach { return VALUE }",
                     "get() { return VALUE }", "items.let { it.takeIf { if (flag) return VALUE; true } }"]:
            source = ("class Probe : Pass { override val registeredRuleIds: Set<String> get() { "
                      + body + '; return setOf("probe") } }')
            good = source.replace("VALUE", 'setOf("probe")')
            self.fabric_pair(source.replace("VALUE", "emptySet<String>()"), good, "missing registeredRuleIds")
            self.fabric_pair(source.replace("VALUE", 'setOf("dup", "dup")'), good,
                             "duplicate rule ID in pass registration")
        source = '''class Probe : Pass { override val registeredRuleIds: Set<String> get() {
            fun local(): Set<String> { return emptySet() }
            val callback = fun(): Set<String> { return setOf("dup", "dup") }
            class Nested { val ids: Set<String> get() { return emptySet() } }
            items.forEach { return@forEach }
            kotlin.run { if (flag) return emptySet<String>() }
            return setOf("probe")
        } }'''
        self.fabric_pair(source, source.replace("if (flag) return ", "if (flag) return@run "),
                         "missing registeredRuleIds")

    def test_legacy_lexer_delta_is_not_a_pin_or_a_file_exemption(self):
        root = protocol.ROOT
        key = "forge-1.12.2-to-forge-1.16.5"
        main = root / "backends" / key / "src/main"
        path, = main.rglob("Forge1122SdkContext.kt")
        original = path.read_text(encoding="utf-8-sig")
        catalog = components.load(root)
        floor = protocol.baseline(root)[key]
        row = protocol.audit_route(root, catalog, key, floor, set())
        self.assertEqual([], row["errors"])
        self.assertEqual(len(floor["reviewedFindings"]), sum(row["informational"]["reviewedFindings"].values()))
        self.assertEqual([("silent_fallback", 201)], [(f["code"], f["line"])
                         for f in row["informational"]["unreviewedLegacyFindings"]])
        changed = original + '\nfun save() { val x = "${"/*"}"; paths.forEach { it.writeText(data) } }'
        read_text = Path.read_text
        with patch.object(Path, "read_text", lambda file, *a, **kw:
                          changed if file == path else read_text(file, *a, **kw)):
            row = protocol.audit_route(root, catalog, key, floor, set())
        self.assertEqual([], row["stalePins"])
        self.assertEqual([], row["informational"]["unreviewedLegacyFindings"])
        self.assertCountEqual(["silent_fallback", "early_mutation"], [f["code"] for f in row["findings"]])
        self.assertTrue(row["required_black_box"])

    def test_folded_gradle_regex_operands(self):
        for expr in [r'Regex("plugins" + """\s*\{""").find(text)',
                     r'val sig = "plugins" + """\s*\{"""; Regex(sig)',
                     r'val sig = """plugins\s*\{"""; val alias = sig; Regex(alias)',
                     r'val a = "plugins"; val b = """\s*\{"""; val sig = a + b; sig.toRegex()',
                     r'final String a = "plugins"; final String b = a + "\\s*\\{"; Pattern.compile(b)',
                     r'Regex("/" + "/")', r'("plugins" + """\s*\{""").toRegex()']:
            with self.subTest(expr=expr):
                write(self.gradle, GRADLE + "\nfun probe() { " + expr + " }")
                self.assertEqual("BESPOKE", self.check(False, "adopted GradleDslParser regressed")["gradle"])
        for expr in [r'val a = """\p"""; val b = a + "{L}"; Regex(b)',
                     r'val a = """\d"""; Regex(a + "{1,3}")',
                     r'val a = """\{"""; run { val a = "x"; val alias = a; Regex(alias) }']:
            write(self.gradle, GRADLE + "\nfun probe() { " + expr + " }")
            self.assertEqual("SHARED", self.check(True)["gradle"])

    def test_qualified_and_interpolated_structural_regex_aliases(self):
        for expr in [r'val sig: kotlin.String = "plugins" + """\s*\{"""; val alias = sig; Regex(alias)',
                     r'val sig = """\s*\{"""; val alias: kotlin.String = sig; Regex("plugins$alias")',
                     r'val slash = "/"; val sig = "$slash$slash"; sig.toRegex()',
                     r'val l = "/"; val r = "/"; Regex("""${l}${r}""")']:
            with self.subTest(expr=expr):
                write(self.gradle, GRADLE + "\nfun probe() { " + expr + " }")
                self.assertEqual("BESPOKE", self.check(False, "adopted GradleDslParser regressed")["gradle"])
        for expr in [r'val sig = """\p{L}"""; Regex("""${sig}{1,3}""")',
                     r'val sig = "//"; run { val sig = "x"; Regex("$sig") }',
                     r'val sig = "//"; Regex("\$sig")']:
            write(self.gradle, GRADLE + "\nfun probe() { " + expr + " }")
            self.assertEqual("SHARED", self.check(True)["gradle"])

    def test_delayed_string_aliases_in_structural_regexes(self):
        for expr in [r'val sig = """\s*\{"""; val alias: kotlin.String; alias = sig; Regex("^$alias")',
                     'val alias: String; log(\n alias = "x"); alias = "//"; Regex(alias)',
                     'val alias: String\nval sig = "//"\nalias = (sig)\nval next = alias\nnext.toRegex()']:
            with self.subTest(expr=expr):
                write(self.gradle, GRADLE + "\nfun probe() { " + expr + " }")
                self.assertEqual("BESPOKE", self.check(False, "adopted GradleDslParser regressed")["gradle"])
        for expr in [r'val sig = """\d{1,3}"""; val alias: kotlin.String; alias = sig; Regex("^$alias")',
                     r'val alias = "//"; run { val alias: String; alias = "x"; Regex(alias) }',
                     r'val alias = "x"; run { val alias: String; alias = "//" }; Regex(alias)',
                     r'val alias: String; alias = "x"; log(alias = "//"); Regex(alias)']:
            with self.subTest(expr=expr):
                write(self.gradle, GRADLE + "\nfun probe() { " + expr + " }")
                self.assertEqual("SHARED", self.check(True)["gradle"])

    def test_delayed_regex_joins_all_branches(self):
        for branches in ['if (ok) { sig = "x" } else { sig = "//" }',
                         'if (ok) sig = "//" else sig = "x"',
                         'when (x) { 0 -> sig = "x"; 1 -> sig = "//"; else -> sig = "y" }',
                         'try { sig = "x" } catch (@Mark(f()) e: Exception) { sig = "//" }',
                         'if (ok) { sig = "x" } else { val alias = "//"; sig = ((alias)) }']:
            for operand in ['Regex(sig)', 'val copy = sig; Regex("^$copy")', '("a" + sig).toRegex()']:
                with self.subTest(branches=branches, operand=operand):
                    source = GRADLE + '\nfun probe() { val sig: String; ' + branches + '; ' + operand + ' }'
                    write(self.gradle, source)
                    self.assertEqual("BESPOKE", self.check(False, "adopted GradleDslParser regressed")["gradle"])
                    write(self.gradle, source.replace('"//"', '"v"'))
                    self.assertEqual("SHARED", self.check(True)["gradle"])

    def test_nested_comments_and_strings_are_opaque(self):
        prefix = r'fun flush() { /* outer /* nested */ paths.map { Files.write(it, b) } */' + "\n"
        body = r'val raw = """ /* ( } """; val escaped = " \" // } "; // }' + "\n"
        write(self.provider.with_name("Opaque.kt"), prefix + body + " }")
        self.check(True)
        hit = self.assert_source_violation("early_mutation", prefix + body + "paths.map { Files.write(it, b) } }")
        self.assertEqual(3, hit["line"])

    def test_unicode_values_and_indirect_gradle_structure(self):
        for expr in [r'Regex("""\p{L}+""")', r'Regex("""\d{1,3}""")',
                     r'val sig = """[\p{L}\p{N}]+"""; Regex(sig).find(text)',
                     r'val unused = """plugins\s*\{"""; Regex("""\P{Lu}+""")',
                     r'fun a() { val sig = """plugins\s*\{""" }; fun b() { val sig = "x"; Regex(sig) }']:
            with self.subTest(expr=expr):
                write(self.gradle, GRADLE + "\n" + expr)
                self.assertEqual("SHARED", self.check(True)["gradle"])
        for expr in [r'Regex("""plugins\s*\{""")', r'val sig = """plugins\s*\{"""; Regex(sig).find(text)',
                     r'val sig: String = """\p{L}+\s*\{"""; sig.toRegex()',
                     r'final String sig = "plugins\\s*\\{"; Pattern.compile(sig)']:
            with self.subTest(expr=expr):
                write(self.gradle, GRADLE + "\nfun probe() { " + expr + " }")
                self.assertEqual("BESPOKE", self.check(False, "adopted GradleDslParser regressed")["gradle"])

    def test_shared_parser_can_match_values_without_lexing_the_script(self):
        self.floor(None)
        value = r'''fun read(source: String) {
            val doc = GradleDslParser.parse(source, dialect)
            val version = Regex("""\d{1,3}\.\d+""")
            val coordinate = "[a-z.]+:[a-z-]+".toRegex()
            val library = Pattern.compile("org.example.*")
            doc.blocks("dependencies").forEach { block -> version.matches(block.name) }
            // val lexer = Regex("""plugins\s*\{""")
        }'''
        write(self.gradle, GRADLE.replace("fun migrate(text: String) = GradleDslParser.parse(text)", value))
        self.assertEqual("SHARED", self.check(True)["gradle"])
        write(self.gradle, GRADLE.replace("migrate", "parseGradle"))
        self.assertEqual("SHARED", self.check(True)["gradle"])
        write(self.gradle, GRADLE + '\nfun dispatch() { if (modId == "oneproject") rewrite() }')
        self.check(False, "hardcoded target")

    def test_shared_call_does_not_hide_structural_scanning(self):
        for body in [r'val block = Regex("""dependencies\s*\{[^}]*}""")',
                     r'val comments = """//.*|/\*.*?\*/""".toRegex()',
                     r'val braces = Pattern.compile("[{}]")',
                     "fun stripComments(s: String) = s.substringBefore(\"//\")",
                     "fun scan(s: String) { for (c in s) if (c == '{') depth++ }",
                     "fun matchingBrace(s: String) = s.indexOf('}')"]:
            with self.subTest(body=body):
                write(self.gradle, GRADLE + "\n" + body)
                self.assertEqual("BESPOKE", self.check(False, "adopted GradleDslParser regressed")["gradle"])

    def test_bespoke_scanner_even_with_shared_parser(self):
        for code in [GRADLE.replace("GradleDslParser.parse(text)", 'Regex("plugins")'),
                     GRADLE + "\nfun tokenizeGradleDsl() = Unit", GRADLE.replace("GradleDslParser", "Local")]:
            write(self.gradle, code)
            self.check(False, "adopted GradleDslParser regressed")

    def test_legacy_build_script_tokenizer_is_bespoke_even_with_shared_call(self):
        self.floor(None)
        legacy = self.provider.with_name("LegacyBuild.kt")
        source = '''internal object LegacyBuild {
            private val token = Regex("""[{};]|[a-z]+""")
            fun script(source: String) {
                var at = 0
                while (at < source.length) {
                    val match = token.matchAt(source, at) ?: error("Unsupported Groovy syntax")
                    at = match.range.last + 1
                }
            }
        }'''
        write(self.gradle, GRADLE.replace("GradleDslParser", "Local"))
        write(legacy, source)
        row = self.check(False, "new route requires shared GradleDslParser")
        self.assertEqual(("BESPOKE", False), (row["gradle"], row["parserUsed"]))
        self.assertEqual(["kotlin/example/LegacyBuild.kt"], row["scannerCandidates"])
        write(self.gradle, GRADLE)
        self.assertEqual("BESPOKE", self.check(False)["gradle"])
        write(legacy, '''fun script(source: String) = GradleDslParser.parse(source)
            // token.matchAt(source, 0)
            val note = "tokenizeScript(source)"''')
        write(self.provider.with_name("ItemNames.kt"), 'fun tokenize(name: String) = token.matchAt(name, 0)')
        self.assertEqual("SHARED", self.check(True)["gradle"])

    def test_optional_v2_keeps_schema_checks_without_prescribing_handler_syntax(self):
        self.table["rules"] += [rl_rule(id="pilot.custom", kind="CUSTOM_AST",
                                        source={"owner": "example.Legacy"}, rewriteTemplate="rewrite")]
        write(self.live, self.table)
        self.assertEqual(1, self.check(True)["customAst"])
        self.table["rules"][-1]["guards"] = []
        write(self.live, self.table)
        self.check(False, "invalid unified-v2 rules")

    def test_no_host_paths_in_scorecard_on_failure(self):
        for path in [r"S:\private\mod", "/home/build/private/mod"]:
            self.table["rules"][0]["evidence"][0]["location"] = path
            write(self.live, self.table)
            with contextlib.redirect_stdout(io.StringIO()) as stream:
                self.assertEqual(1, protocol.main(self.root))
            self.assertNotIn("private", stream.getvalue())
            self.assertFalse(json.loads(stream.getvalue())["ok"])

    def run_cli(self, *args, wrapper=False):
        with contextlib.redirect_stdout(io.StringIO()) as out, contextlib.redirect_stderr(io.StringIO()) as err:
            try:
                if wrapper:
                    with patch.object(sys, "argv", ["rules.py", "check-protocol", *args]), patch.object(
                            rules, "ROOT", self.root):
                        rules.main()
                else:
                    status = protocol.main(self.root, list(args))
            except SystemExit as exc:
                status = exc.code
        self.assertEqual("", err.getvalue())
        report = json.loads(out.getvalue())
        self.assertFalse(protocol.has_host_path(report))
        self.assertNotIn(self.root.name, out.getvalue())
        return status, report

    def test_json_and_markdown_summary_helpers_detect_profile_paths(self):
        for leaked in [r"C:\Users\secret\work", "s:/private/repo", r"\\server\share\secret",
                       "/var/lib/mp-lane-07/work", "/home/secret/mod", "/Users/secret/files", "/root/secret",
                       r"\Users\secret\file", "~/secret/log", r"%USERPROFILE%\secret", "$HOME/secret",
                       "$" + "{HOME}/secret", r"$env:USERPROFILE\secret", "file:///home/secret/build"]:
            with self.subTest(path=leaked):
                payload = {"runs": [{leaked: ["relative/file"]}]}
                self.assertTrue(protocol.has_host_path(payload))
                for suffix, data in [(".json", payload), (".md", "Report [input](" + leaked + ")")]:
                    path = self.root / ("summary" + suffix)
                    write(path, data)
                    self.assertEqual("host_path", protocol.check_summary(path))
        # Decode JSON strings before inspection. Raw text alone misses these paths.
        path = self.root / "escaped.json"
        write(path, r'{"runs": [{"log":"\/home\/secret\/mod", "input":"\u0053:\u005cprivate"}]}')
        self.assertEqual("host_path", protocol.check_summary(path))

    def test_safe_summaries_check_both_entry_points_and_stay_read_only(self):
        md = self.root / "report.md"
        data = self.root / "result.JSON"
        write(md, "## Lane 3\n[docs](https://example.org/docs) - build/reports/result.json")
        write(data, {"runs": [{"file": "src/main/resources/home/icon.png", "count": 1}, None, True]})
        original = (md.read_bytes(), data.read_bytes(), self.base.read_bytes())
        for wrapper in (True, False):
            status, report = self.run_cli("--json", "--summary", str(md), "--summary", str(data), wrapper=wrapper)
            self.assertEqual(0, status)
            self.assertEqual({"checked": 2, "findings": []}, report["summaries"])
            self.assertTrue(report["ok"])
        self.assertEqual(original, (md.read_bytes(), data.read_bytes(), self.base.read_bytes()))

    def test_summary_failures_report_index_and_hint_without_input_or_filename(self):
        clean = self.root / "good.json"
        bad = self.root / "secret-name.md"
        malformed = self.root / "secret-name.json"
        write(clean, {})
        write(bad, "Output at /var/lib/mp-lane-19/secret-value")
        write(malformed, '{"secret":0,"secret":1}')
        status, report = self.run_cli("--json", "--summary", str(clean), "--summary", str(bad),
                                      "--summary", str(malformed), "--summary", str(self.root / "missing.json"))
        self.assertEqual(1, status)
        self.assertFalse(report["ok"])
        self.assertEqual(3, report["required_black_box"]["summaryErrors"])
        self.assertEqual(0, report["required_black_box"]["failedRoutes"])
        self.assertEqual([(2, "host_path"), (3, "invalid_summary"), (4, "invalid_summary")],
                         [(f["summary"], f["code"]) for f in report["summaries"]["findings"]])
        self.assertTrue(all(f["hint"] for f in report["summaries"]["findings"]))
        self.assertNotIn("secret", json.dumps(report))
        self.assertNotIn("mp-lane", json.dumps(report))
        self.assertEqual("invalid_summary", protocol.check_summary(self.root / "unknown.log"))
        write(malformed, '{"value": NaN}')
        self.assertEqual("invalid_summary", protocol.check_summary(malformed))
        malformed.write_bytes(b"\xff\xfe\xff")
        self.assertEqual("invalid_summary", protocol.check_summary(malformed))

    def test_explicit_json_preserves_scorecard_and_adds_remediation(self):
        self.floor(None)
        write(self.gradle, GRADLE.replace("GradleDslParser", "Private") + '\nif (modId=="secret") edit()')
        for wrapper in (True, False):
            status, report = self.run_cli("--json", wrapper=wrapper)
            self.assertEqual(1, status)
            self.assertEqual("modporter.protocol-scorecard.v1", report["schema"])
            self.assertEqual(1, report["required_black_box"]["failedRoutes"])
            self.assertEqual(1, report["new_route_required"]["failedRoutes"])
            row, = report["routes"]
            self.assertIn("GradleDslParser", " ".join(row["hints"]))
            self.assertEqual("hardcoded_target", row["findings"][0]["code"])
            self.assertNotIn("secret", json.dumps(report))
        write(self.base, "not valid JSON")
        status, report = self.run_cli("--json")
        self.assertEqual(1, status)
        self.assertTrue(report["hints"])

    def test_invalid_arguments_exit_two_without_echoing_private_values(self):
        for args in [("--summary",), ("--route", "/home/secret"), ("--json", "--unknown=secret")]:
            status, report = self.run_cli(*args, wrapper=True)
            self.assertEqual(2, status)
            self.assertEqual("invalid_arguments", report["code"])
            self.assertTrue(report["hint"])
            self.assertNotIn("secret", json.dumps(report))

    def test_malformed_or_stale_baseline_fails_closed(self):
        for data in ["{}", '{"schema":1,"schema":2}', "not json"]:
            write(self.base, data)
            self.assertFalse(protocol.audit(self.root)["ok"])
        self.floor("LIVE_UNIFIED")
        write(self.base, self.base.read_text().replace(ROUTE, "removed"))
        self.check(False, "removed routes")


if __name__ == "__main__":
    unittest.main()
