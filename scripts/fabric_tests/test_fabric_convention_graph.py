"""Bounded convention source graph: these are declarations, not a built archive."""
import json

import test_fabric_port as base
from fabric.route import BUILD, MOD_FILE, SETTINGS, scan


BRIDGE = """plugins {
    id 'fixture.java-conventions'
}
tasks.withType(JavaCompile) {
    source(project(":shared").sourceSets.main.allSource)
    dependsOn project(":shared").compileExtraJava
}
dependencies {
    implementation project(":shared")
    runtimeOnly files(project(":shared").sourceSets.extra.java.outputDir)
}
processResources {
    from project(":shared").sourceSets.main.output.resourcesDir
    dependsOn project(":shared").processResources
}
"""


class DeclaredConventionGraphTests(base.unittest.TestCase):
    setUp = base.FabricPortTests.setUp
    put = staticmethod(base.FabricPortTests.put)
    cli = base.FabricPortTests.cli

    def author(self):
        (self.src / BUILD).unlink()
        (self.src / MOD_FILE).unlink()
        self.put(self.src, SETTINGS, 'include("shared", "clientAdapter", "ignored")\n')
        self.put(self.src, "clientAdapter/" + BUILD, """plugins {
            id 'fabric-loom' version '1.0-SNAPSHOT'
            id 'fixture.loader-conventions'
        }
        """)
        self.put(self.src, "buildSrc/build.gradle", "plugins { id 'groovy-gradle-plugin' }\n")
        self.convention = self.put(self.src, "buildSrc/src/main/groovy/fixture.loader-conventions.gradle",
                                   BRIDGE)
        self.put(self.src, "shared/" + BUILD, "plugins { id 'java' }\n")
        self.put(self.src, "ignored/" + BUILD, "// no loader scripts evaluated\n")
        self.put(self.src, "clientAdapter/" + MOD_FILE, json.dumps(
            self.metadata | {"icon": "brand/logo.png", "mixins": ["bridge.mixins.json"]}))
        self.put(self.src, "shared/src/main/resources/brand/logo.png", b"author icon")
        self.put(self.src, "shared/src/main/resources/bridge.mixins.json", b'{"required":true}')
        self.put(self.src, "ignored/src/main/resources/bridge.mixins.json", b"not a bridge producer")

    def witnessed(self):
        result = self.cli("inspect")
        self.assertEqual(0, result.returncode, result.stderr)
        return json.loads(result.stdout)["gradle_project_ownership"]

    def test_roles_keep_shared_resource_and_java_candidates_without_promotion(self):
        self.author()
        before = scan(self.src)
        owner = self.witnessed()
        self.assertEqual(owner["source_output_graph"], "DECLARED_CONVENTION_EDGES_ONLY")
        detail = owner["convention_graph"]
        self.assertEqual(detail["shared_project"], ":shared")
        self.assertEqual(detail["java_source_candidates"], ["clientAdapter/src/main/java", "shared/src/main/java"])
        self.assertEqual(detail["resource_declaration_sources"]["brand/logo.png"],
                         "shared/src/main/resources/brand/logo.png")
        self.assertEqual(detail["resource_declaration_sources"]["bridge.mixins.json"],
                         "shared/src/main/resources/bridge.mixins.json")
        self.assertEqual(detail["primary_archive"], "NOT_VERIFIED")
        for command in ("plan", "port"):
            out = self.root / "must-not-exist"
            result = self.cli(command, target="1.21.1", out=out if command == "port" else None)
            self.assertEqual(2, result.returncode, result.stderr)
            self.assertIn("declared Gradle source/copy bridge", result.stderr)
            self.assertIn("require an explicit migration profile", result.stderr)
            self.assertFalse(out.exists())
        self.assertEqual(scan(self.src), before)

    def test_ambiguous_or_missing_resource_has_no_selected_owner(self):
        self.author()
        self.put(self.src, "clientAdapter/src/main/resources/BRAND/Logo.png", b"shadow")
        (self.src / "shared/src/main/resources/bridge.mixins.json").unlink()
        detail = self.witnessed()["convention_graph"]
        self.assertNotIn("brand/logo.png", detail["resource_declaration_sources"])
        self.assertNotIn("bridge.mixins.json", detail["resource_declaration_sources"])
        self.assertTrue(any("brand/logo.png" in m for m in detail["problems"]))
        self.assertTrue(any("bridge.mixins.json" in m for m in detail["problems"]))
        result = self.cli("plan", target="1.21.1")
        self.assertEqual(2, result.returncode, result.stderr)
        self.assertIn("no unique exact resource source", result.stderr)

    def test_dynamic_or_disagreeing_edges_remain_unresolved(self):
        self.author()
        for invalid in (
            BRIDGE.replace('from project(":shared")', '// from project(":shared")'),
            BRIDGE.replace('from project(":shared")', 'from project(":ignored")'),
            BRIDGE.replace('source(project(":shared")', 'source(project(namedProject)'),
            BRIDGE.replace('source(project(":shared").sourceSets.main.allSource)',
                           'if (enabled) {\n        source(project(":shared").sourceSets.main.allSource)\n    }'),
            BRIDGE.replace('compileExtraJava', 'compileExtraJava.withProperty()'),
            BRIDGE.replace('implementation project(":shared")', 'implementation project(":ignored")'),
            BRIDGE + '\nprocessResources {\n}\n',
            "package other\n" + BRIDGE,
            "def documentation = /\n" + BRIDGE + "/\n",
            "def documentation = $/\n" + BRIDGE + "/$\n",
            BRIDGE.replace("tasks.withType", "if (false)\ntasks.withType"),
            BRIDGE.replace("tasks.withType", "false &&\ntasks.withType"),
            BRIDGE.replace("tasks.withType(JavaCompile) {", "using(\ntasks.withType(JavaCompile) {")
                  .replace("dependencies {", ")\ndependencies {"),
            BRIDGE + "\n// \\u002f requires the Groovy pre-lexer\n",
        ):
            with self.subTest(invalid=invalid):
                self.convention.write_text(invalid)
                ownership = self.witnessed()
                self.assertEqual(ownership["source_output_graph"], "UNRESOLVED")
                self.assertNotIn("convention_graph", ownership)
        self.convention.write_text(BRIDGE)
        self.put(self.src, "buildSrc/settings.gradle", "rootProject.name='custom'\n")
        self.assertEqual(self.witnessed()["source_output_graph"], "UNRESOLVED")
