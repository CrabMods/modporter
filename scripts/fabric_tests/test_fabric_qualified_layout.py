"""Pure controls for the internal H1 layout projection, never a build receipt."""
import json
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from fabric.qualified_layout import LayoutRefusal, project_qualified_layout
from fabric.route import (Entry, Refused, build_template, prepare, settings_template, tree_digest,
                         BUILD, MOD_FILE, SETTINGS, WRAPPER)


LOADER = "Runtime"
SHARED = "Support"
ROOT = "buildSrc/src/main/groovy/acme.loader.gradle"
PARENT = "buildSrc/src/main/groovy/acme.java.gradle"
CHILD = LOADER + "/build.gradle"
COMMON = SHARED + "/build.gradle"
PROFILE = {"gradle": "9.2.1", "loom": "1.14.4"}
ARCH = "project.getExtensions().getByType(org.gradle.api.plugins.BasePluginExtension).getArchivesName()"

BRIDGE = """plugins {
    id 'acme.java'
}
archivesBaseName = "\x24{baseLabel}-\x24{suffix()}" + project.name.toLowerCase()
jar {
    from project(":Support").sourceSets.extras.java.outputDir
}
tasks.withType(JavaCompile) {
    source(project(":Support").sourceSets.main.allSource)
    dependsOn project(":Support").compileExtrasJava
}
dependencies {
    implementation project(":Support")
    runtimeOnly files(project(":Support").sourceSets.extras.java.outputDir)
}
processResources {
    from project(":Support").sourceSets.main.output.resourcesDir
    dependsOn project(":Support").processResources
}
"""
CHILD_BUILD = """plugins {
    id 'fabric-loom' version '1.0-SNAPSHOT'
    id 'acme.loader'
}
jar {
    filesMatching("*.mixin.json") {
        expand "refmap_target": "\x24{archivesBaseName}-"
    }
}
"""
SHARED_BUILD = """plugins {
    id 'acme.java'
}
sourceSets {
    extras {
        java
    }
}
"""


def entry(s, mode=0o644):
    return Entry(s.encode(), mode)


def fixture():
    return {
        SETTINGS: entry('include("Support", "Runtime", "Sibling")\n'),
        "buildSrc/build.gradle": entry("plugins { id 'groovy-gradle-plugin' }\n"),
        ROOT: entry(BRIDGE, 0o755),
        PARENT: entry("plugins {\n    id 'java'\n}\n"),
        CHILD: entry(CHILD_BUILD.replace("\n", "\r\n")),
        COMMON: entry(SHARED_BUILD),
        "Sibling/build.gradle": entry("// Left unchanged\n"),
        "gradle.properties": entry("minecraft_version=1.20.1\nloader_version=0.14.21\n"),
        "Runtime/" + MOD_FILE: entry(json.dumps({
            "schemaVersion": 1,
            "id": "example",
            "version": "1",
            "mixins": ["demo.mixin.json"],
        })),
        "Support/src/main/resources/demo.mixin.json": entry("{}\n"),
    }


class QualifiedLayoutTest(unittest.TestCase):
    def test_exact_atomic_edits_and_preserved_bytes(self):
        t = fixture()
        before = tree_digest(t)
        out, evidence = project_qualified_layout(t, "1.21.1", PROFILE)
        self.assertEqual(set(out), {ROOT, CHILD})
        expected = BRIDGE.replace('archivesBaseName = "\x24{baseLabel}-\x24{suffix()}" + project.name.toLowerCase()',
                                  ARCH + '.set("\x24{baseLabel}-\x24{suffix()}" + project.name.toLowerCase())')
        expected = expected.replace(".outputDir", ".getDestinationDirectory().getAsFile().get()")
        self.assertEqual(out[ROOT], entry(expected, 0o755))
        expected_child = CHILD_BUILD.replace("\x24{archivesBaseName}", "\x24{" + ARCH + ".get()}")
        self.assertEqual(out[CHILD], entry(expected_child.replace("\n", "\r\n")))
        self.assertEqual(evidence["explicit_compile_task"], ":Support:compileExtrasJava")
        self.assertEqual(evidence["primary_archive_task"], ":Runtime:remapJar")
        self.assertEqual((evidence["source_migration"], evidence["target_build"]), ("NOT_ADMITTED", "NOT_RUN"))
        self.assertEqual(tree_digest(t), before)

    def test_coded_refusal_and_no_input_changes(self):
        cases = (
            ("archive-binding", ROOT, BRIDGE.replace("archivesBaseName = ", "task late {\narchivesBaseName = ", 1)
             .replace("jar {", "}\njar {", 1)),
            ("archive-binding", CHILD, CHILD_BUILD + CHILD_BUILD[CHILD_BUILD.index("jar {"):]),
            ("foreign-legacy-binding", "Sibling/build.gradle", "archive = archivesBaseName\n"),
            ("shadowed-binding", ROOT, BRIDGE + "\ndef project = anything()\n"),
            ("shadowed-binding", ROOT, BRIDGE + '\nprintln "\x24{project.metaClass}"\n'),
            ("compile-owner", ROOT, BRIDGE.replace(".compileExtrasJava", ".compileMainJava")),
            ("compile-owner", COMMON, SHARED_BUILD.replace("        java\n", "        resources\n")),
            ("extra-build-logic", PARENT, "plugins {\n    id 'java'\n}\napply from: other\n"),
            ("extra-build-logic", "Runtime/custom.gradle", "// author customization is not discarded\n"),
            ("extra-build-logic", CHILD, CHILD_BUILD + "\napply from: source(\"other.gradle\")\n"),
            ("extra-build-logic", "buildSrc/src/main/resources/META-INF/gradle-plugins/acme.java.properties",
             "implementation-class=unexpected.Overridden\n"),
            ("undiscovered-ownership", "Runtime/src/main/resources/demo.mixin.json", "{}\n"),
            ("class-destination", ROOT, BRIDGE.replace("sourceSets.extras.java.outputDir", "sourceSets.elsewhere.java.outputDir", 1)),
            ("unsupported-groovy", CHILD, CHILD_BUILD + "\nString more = /abc/\n"),
            ("archive-binding", CHILD, CHILD_BUILD.replace('    filesMatching("*.mixin.json") {',
             '    filesMatching("other.json") {\n        expand stuff\n    }\n    filesMatching("*.mixin.json") {')),
            ("unsupported-groovy", CHILD, CHILD_BUILD + "\n.foo\n"),
        )
        for code, path, text in cases:
            with self.subTest(code=code, path=path):
                t = fixture() | {path: entry(text)}
                before = tree_digest(t)
                with self.assertRaises(LayoutRefusal) as got:
                    project_qualified_layout(t, "1.21.1", PROFILE)
                self.assertEqual(got.exception.code, code)
                self.assertEqual(tree_digest(t), before)

    def test_sdk_and_existing_route_boundaries(self):
        t = fixture()
        off_profile = (("26.1.2", PROFILE), ("1.21.1", PROFILE | {"gradle": "8.14.4"}))
        for target, lock in off_profile:
            with self.subTest(target=target, lock=lock), self.assertRaises(LayoutRefusal) as got:
                project_qualified_layout(t, target, lock)
            self.assertEqual(got.exception.code, "unsupported-sdk")
        wrapper = entry("never executes: shape-only fixture")
        from fabric.route import digest
        target = {"loader": "0.16.14", "loom": "1.14.4", "gradle": "8.14.4", "gradle_sha256": "2" * 64,
                  "wrapper_jar_sha256": digest(wrapper.contents)}
        lock_raw = json.dumps({"schema": 1, "targets": {"1.21.1": target,
                              "26.1.2": target | {"loader": "0.18.6", "gradle": "9.4.0"}}}).encode()
        with self.assertRaisesRegex(Refused, "require an explicit migration profile"):
            prepare(t, "1.21.1", lock_raw)
        flat = {
            BUILD: entry(build_template("1.20.1")), SETTINGS: entry(settings_template("example")),
            "gradle.properties": entry("minecraft_version=1.20.1\nloader_version=0.14.21\n"
                                       "loom_version=1.14.4\nmaven_group=acme\nmod_version=0.1.0\n"),
            WRAPPER: entry("distributionUrl=https\\://services.gradle.org/distributions/gradle-8.14.4-bin.zip\n"),
            "gradle/wrapper/gradle-wrapper.jar": wrapper,
            "gradlew": entry("#!/bin/sh\n"), "gradlew.bat": entry("@echo off\n"),
            MOD_FILE: entry(json.dumps({"schemaVersion": 1, "id": "example", "version": "0.1.0",
                         "environment": "*", "entrypoints": {"main": ["sample.Mod"]},
                         "depends": {"minecraft": "1.20.1", "fabricloader": ">=0.14.21", "java": ">=17"}})),
            "src/main/java/sample/Mod.java": entry("package sample;\nimport net.fabricmc.api.ModInitializer;\n"
                "public final class Mod implements ModInitializer { @Override public void onInitialize() {} }\n"),
        }
        before = tree_digest(flat)
        self.assertTrue(prepare(flat, "1.21.1", lock_raw))
        self.assertEqual(tree_digest(flat), before)
