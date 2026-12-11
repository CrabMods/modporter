"""Module ownership inspection is not multi-project Fabric source admission."""
import json

import test_fabric_port as base
from fabric.route import BUILD, MOD_FILE, SETTINGS, scan


class FabricGradleProjectOwnershipTests(base.unittest.TestCase):
    setUp = base.FabricPortTests.setUp
    put = staticmethod(base.FabricPortTests.put)
    cli = base.FabricPortTests.cli

    def author(self):
        (self.src / BUILD).unlink()
        (self.src / MOD_FILE).unlink()
        self.settings = self.put(self.src, SETTINGS, """pluginManagement {
            repositories {
                maven {
                    name = 'Fabric repository'
                    url = 'https://maven.fabricmc.net/'
                }
                mavenCentral()
            }
        }
        rootProject.name = "author-project-${minecraft_version}"
        include(":shared", "loaderTarget", "inertPeer")
        """)
        self.module = "loaderTarget/"
        self.child_build = self.put(self.src, self.module + BUILD, """plugins {
            id 'fabric-loom' version '1.0-SNAPSHOT'
            id 'demo.conventions'
        }
        dependencies { implementation project(":shared") }
        """)
        self.put(self.src, self.module + MOD_FILE, json.dumps(self.metadata))
        for peer in ("shared", "inertPeer"):
            self.put(self.src, peer + "/" + BUILD, "// not evaluated\n")
        self.put(self.src, "shared/src/main/java/demo/Shared.java", "class Shared {}\n")

    def test_declared_child_is_discovered_without_reviewing_source_output(self):
        self.author()
        before = scan(self.src)
        result = self.cli("inspect")
        self.assertEqual(0, result.returncode, result.stderr)
        report = json.loads(result.stdout)
        self.assertEqual(report["metadata"], self.module + MOD_FILE)
        self.assertEqual(report["gradle_project_ownership"], {
            "status": "DECLARED_MODULE_ONLY", "settings": SETTINGS,
            "included_projects": [":shared", ":loaderTarget", ":inertPeer"],
            "fabric_project": ":loaderTarget", "build_script": self.module + BUILD,
            "source_output_graph": "UNRESOLVED",
        })
        self.assertEqual(report["strict"], "NOT_VERIFIED")
        self.assertEqual(report["mapping_mode"], "unknown")
        self.assertEqual(report["static_scan"], "INSPECT_ONLY")
        self.assertIn("require an explicit migration profile", report["known_blockers"][0])
        self.assertEqual(scan(self.src), before)

    def test_unsupported_include_or_custom_project_dir_refuses(self):
        self.author()
        original = self.settings.read_text()
        for settings in (
            original + 'project(":loaderTarget").projectDir = file("elsewhere")\n',
            original + 'lazyConfiguration.projectDir = rootDir\n',
            original + 'include("loaderTarget")\n',
            original.replace('"inertPeer"', '"LOADERTARGET"'),
            original.replace('"loaderTarget"', '":nested:loaderTarget"'),
            original.replace('"loaderTarget"', 'chosenProject'),
            original.replace('include(', '// include('),
            '/*\n' + original + '\n*/\n',
        ):
            with self.subTest(settings=settings):
                self.settings.write_text(settings)
                result = self.cli("inspect")
                self.assertEqual(2, result.returncode, result.stderr)
                self.assertEqual("", result.stdout)
                self.assertNotIn("Traceback", result.stderr)

    def test_project_and_loom_declarations_cannot_be_inferred_from_paths_or_strings(self):
        self.author()
        baseline = self.child_build.read_text()
        for invalid in (
            "plugins { id 'unrelated' }\n// id 'fabric-loom'\n",
            "plugins { id 'fabric-loom' apply false }\n",
            "plugins { id 'fabric-loom'; id 'net.fabricmc.fabric-loom' }\n",
            "plugins { id 'fabric-loom' id 'another' }\n",
            "plugins { alias(libs.plugins.loom) }\n",
        ):
            with self.subTest(build=invalid):
                self.child_build.write_text(invalid)
                actual = self.cli("inspect")
                self.assertEqual(2, actual.returncode, actual.stderr)
                self.assertEqual("", actual.stdout)
        self.child_build.write_text(baseline)
        self.settings.write_text('include("shared", "inertPeer")\n')
        actual = self.cli("inspect")
        self.assertEqual(2, actual.returncode, actual.stderr)
        self.assertIn("outside a declared Gradle project", actual.stderr)

    def test_plan_port_and_chain_stay_closed_no_copy_no_receipt(self):
        self.author()
        before = scan(self.src)
        for command in ("plan", "port", "chain"):
            with self.subTest(command=command):
                out = self.root / "unwritten"
                result = self.cli(command, out=out if command != "plan" else None,
                                  target="1.21.1" if command != "chain" else None)
                self.assertEqual(2, result.returncode, result.stderr)
                self.assertEqual("", result.stdout)
                self.assertIn("multi-project Gradle source and primary archive ownership", result.stderr)
                self.assertFalse(out.exists())
        self.assertEqual(scan(self.src), before)

    def test_existing_single_module_still_uses_its_original_route(self):
        result = self.cli("inspect")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertNotIn("gradle_project_ownership", json.loads(result.stdout))
        plan = self.cli("plan", target="1.21.1")
        self.assertEqual(0, plan.returncode, plan.stderr)
        self.assertFalse(json.loads(plan.stdout)["output_written"])
