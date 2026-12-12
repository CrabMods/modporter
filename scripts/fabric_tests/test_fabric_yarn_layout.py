"""Synthetic Fabric Gradle projection and fail-closed controls; no game execution."""
from copy import deepcopy
import json
from pathlib import Path
import unittest
from zipfile import ZipFile

import test_fabric_port as base
import test_fabric_sdk_preflight as sdk
from fabric.route import BUILD, MOD_FILE, PROPERTIES, REMAP, WRAPPER, Entry, Refused, digest, properties, scan
from fabric.yarn_h1 import YARN
from fabric.yarn_layout import JAR, project


FIXTURE = """plugins {
    id "fabric-loom" version "1.9.2"
    id 'maven-publish'
}
sourceCompatibility = JavaVersion.VERSION_17
targetCompatibility = JavaVersion.VERSION_17
group = project.maven_group
archivesBaseName = project.archives_base_name
version = "mc" + project.minecraft_version + "-" + project.mod_version
def semver_version = project.mod_version + "+mc" + project.minecraft_version
repositories {
    mavenCentral()
}
dependencies {
    mappings "net.fabricmc:yarn:${project.yarn_mappings}:v2"
    modImplementation "net.fabricmc:fabric-loader:${project.loader_version}"
    minecraft "com.mojang:minecraft:${project.minecraft_version}"
    modApi("org.demo:lib:${project.lib_version}") {
        exclude(group: "org.other")
    }
    include "org.demo:lib:${project.lib_version}"
    modCompileOnly "org.demo:compat-1.20.1-fabric:1.0.1" // preserve :1.0.1 as comment
}
java {
    withSourcesJar()
}
processResources {
    inputs.property "version", semver_version
    filesMatching("fabric.mod.json") {
        expand "version": semver_version
    }
}
tasks.withType(JavaCompile).configureEach {
    it.options.encoding = "UTF-8"
    it.options.release = 17
}
task libraryJar(type: Jar, dependsOn: classes) {
    archiveClassifier.set "contract"
    from sourceSets.main.output
    include "demo/api/**"
}
jar {
    from("LICENSE") {
        rename { "${it}_${project.archivesBaseName}" }
    }
}
artifacts {
    archives sourcesJar
    archives libraryJar
}
publishing {
    publications {
        mavenJava(MavenPublication) {
            groupId = group
            artifactId = archivesBaseName
            artifact(remapJar) {
                builtBy remapJar
            }
            artifact(sourcesJar) {
                builtBy remapSourcesJar
            }
            artifact(libraryJar)
        }
    }
}
"""


def pin(path):
    return {"path": str(path), "sha256": digest(path.read_bytes())}


class YarnLayoutTests(unittest.TestCase):
    put = staticmethod(base.FabricPortTests.put)
    with_h1 = sdk.FabricSdkPreflightTests.with_h1
    marker_args = sdk.FabricSdkPreflightTests.marker_args

    def setUp(self):
        base.FabricPortTests.setUp(self)
        self.root, self.src = self.root.resolve(), self.src.resolve()
        self.archive = self.root / "distribution.zip"
        self.archive.write_bytes(b"non-runnable synthetic distribution digest input")
        self.marker = self.root / "marker.pom"
        self.marker_args()
        self.with_h1(loader="0.18.4", wrapper_jar_sha256=digest(self.wrapper_jar))
        impl = self.root / "fabric-loom-1.14.4.jar"
        with ZipFile(impl, "w") as z:
            z.writestr(f"META-INF/gradle-plugins/{REMAP}.properties",
                       "implementation-class=net.fabricmc.loom.LoomRemapGradlePlugin\n")
            z.writestr("net/fabricmc/loom/LoomRemapGradlePlugin.class", b"not bytecode")
        self.inputs = {"marker": pin(self.marker), "implementation": pin(impl),
                       "distribution": pin(self.archive), "dependencies": [
                           self.pair("demo-library", "lib"), self.pair("demo-compat", "compat-{}-fabric")]}
        self.put(self.src, BUILD, FIXTURE)
        self.put(self.src, PROPERTIES, "# lib_version=0.0.1\nminecraft_version=1.20.1\n"
                 "loader_version=0.16.10\nyarn_mappings=1.20.1+build.10\nmaven_group=example.demo\n"
                 "lib_version = 1.0.1\narchives_base_name=demo\nmod_version=0.2.0\n")
        self.put(self.src, WRAPPER, (self.src / WRAPPER).read_text() +
                 "distributionBase=GRADLE_USER_HOME\ndistributionPath=wrapper/dists\n"
                 "zipStoreBase=GRADLE_USER_HOME\nzipStorePath=wrapper/dists\n")
        self.put(self.src, "LICENSE", "fixture\n")
        self.put(self.src, MOD_FILE, json.dumps(self.metadata | {"version": "${version}", "mixins": ["demo.json"]}))
        self.put(self.src, "src/main/resources/demo.json", '{"required":true}')
        self.put(self.src, "src/main/resources/pack.mcmeta", '{"pack":{"pack_format":1,"description":"Legacy"}}')
        self.tree = scan(self.src)

    def pair(self, mod, module):
        result = {}
        for role, game, version in (("before", "1.20.1", "1.0.1"), ("after", "1.21.1", "2.0.3")):
            name = module.format(game)
            path = self.root / f"{name}-{version}.jar"
            with ZipFile(path, "w") as jar:
                jar.writestr("fabric.mod.json", json.dumps({"schemaVersion": 1, "id": mod, "version": version}))
            result[role] = {"gav": f"org.demo:{name}:{version}", "file": pin(path)}
        return result

    def run_projection(self, tree=None, inputs=None):
        return project(self.tree if tree is None else tree, self.src, self.lock.read_bytes(),
                       self.inputs if inputs is None else inputs, YARN)

    def test_build_preserves_roles_metadata_pack_and_ownership(self):
        changed, report = self.run_projection()
        self.assertEqual(changed.keys(), {BUILD, PROPERTIES, WRAPPER})
        projected = self.tree | changed
        self.assertEqual(scan(self.src), self.tree)
        self.assertEqual(properties(projected)["lib_version"], "2.0.3")
        self.assertIn(b"# lib_version=0.0.1\n", changed[PROPERTIES].contents)
        self.assertIn(b"distributionSha256Sum=" + pin(self.archive)["sha256"].encode(), changed[WRAPPER].contents)
        text = changed[BUILD].contents.decode()
        for part in ('id "net.fabricmc.fabric-loom-remap" version "1.14.4"', 'modApi("org.demo:lib:',
                     'exclude(group: "org.other")', 'include "org.demo:lib:${project.lib_version}"',
                     'modCompileOnly "org.demo:compat-1.21.1-fabric:2.0.3" // preserve :1.0.1 as comment',
                     'java.sourceCompatibility = JavaVersion.VERSION_21', 'java.targetCompatibility = JavaVersion.VERSION_21',
                     "useLegacyMixinAp.set(true)", 'defaultRefmapName.set("fixturemod-refmap.json")',
                     "it.options.release = 21", 'include "demo/api/**"', "builtBy remapJar",
                     "builtBy remapSourcesJar", "archives libraryJar", "artifact(libraryJar)"):
            self.assertIn(part, text)
        self.assertNotIn("archivesBaseName", text)
        self.assertEqual(report["auxiliary"], {"task": "libraryJar", "classifier": "contract", "include": "demo/api/**"})
        self.assertEqual(report["resource_version"], "0.2.0+mc1.21.1")
        self.assertEqual(report["license_members"], ["LICENSE_demo"])
        self.assertEqual(report["projected_primary_name"], "demo-mc1.21.1-0.2.0.jar")
        self.assertEqual([r["role"] for r in report["dependency_roles"]], ["modApi", "include", "modCompileOnly"])
        self.assertEqual(report["dependency_roles"][0]["exclude"], ["org.other"])
        self.assertEqual(report["task_graph"], "NOT_VERIFIED")
        self.assertEqual(report["actual_variants"], "NOT_RESOLVED")
        self.assertEqual(report["archive"], "NOT_BUILT")

    def test_classified_variant_requires_verified_api_and_runtime(self):
        row = self.inputs["dependencies"][0]["after"]
        original = Path(row["file"]["path"])
        file = original.with_name(original.stem + "-fabric.jar")
        original.rename(file)
        row["file"] = pin(file)
        with self.assertRaisesRegex(Refused, "classifier"):
            self.run_projection()
        metadata = {"component": {"group": "org.demo", "module": "lib", "version": "2.0.3"}, "variants": []}
        path = self.root / "lib.module"
        for use in ("java-api", "java-runtime"):
            metadata["variants"].append({
                "attributes": {"org.gradle.category": "library", "org.gradle.dependency.bundling": "external",
                               "org.gradle.usage": use, "org.gradle.jvm.version": 21,
                               "org.gradle.libraryelements": "jar"},
                "files": [{"name": file.name, "url": file.name, "sha256": pin(file)["sha256"]}]})
        path.write_text(json.dumps(metadata))
        row["module"] = pin(path)
        self.run_projection()
        metadata["variants"][-1]["files"][0]["sha256"] = "0" * 64
        path.write_text(json.dumps(metadata))
        row["module"] = pin(path)
        with self.assertRaisesRegex(Refused, "module artifact"):
            self.run_projection()

    def test_reject_unsupported_source_or_ambiguous_edits(self):
        for key, old, new in (
            (BUILD, "withSourcesJar()", "withSourcesJar(); println('extra')"),
            (BUILD, "java {", "def java = 9\njava {"),
            (BUILD, "publishing {", "afterEvaluate { println('extra') }\npublishing {"),
            (BUILD, "artifact(libraryJar)", "artifact(sourcesJar)"),
            (BUILD, "builtBy remapJar", "builtBy jar"),
            (BUILD, "LICENSE", "LICENSE-COPY"),
            (BUILD, "demo/api/**", "${project.namespace}/**"),
            (BUILD, "id 'maven-publish'", "id 'maven-publish' apply false"),
            (BUILD, "lib_version", "other_version"),
            (BUILD, "demo:lib:", "demo:unrelated:"),
            (BUILD, "1.0.1", "1.0.+"),
            (WRAPPER, "distributionUrl", "distributionUrl=x\ndistributionUrl"),
            (WRAPPER, "services.gradle.org", "untrusted.invalid"),
            (WRAPPER, "wrapper/dists", "../../escape"),
            (PROPERTIES, "lib_version =", "lib_version = 1.0.1\nlib_version ="),
            (PROPERTIES, "maven_group", "org.gradle.java.home=/tmp\nmaven_group"),
            (PROPERTIES, "mod_version=0.2.0", ""),
            (PROPERTIES, "yarn_mappings=1.20.1+build.10", "yarn_mappings=1.20.1+build.1"),
            (MOD_FILE, "${version}", "${other}"),
            ("src/main/resources/demo.json", "true", 'true,"refmap":"old.json"'),
        ):
            with self.subTest(key=key, old=old, new=new):
                entry = self.tree[key]
                self.assertIn(old.encode(), entry.contents)
                replacement = Entry(entry.contents.replace(old.encode(), new.encode(), 1), entry.mode)
                with self.assertRaises(Refused):
                    self.run_projection(tree=self.tree | {key: replacement})
        for key in ("src/main/resources/fixturemod-refmap.json", "buildSrc/build.gradle", "extra.gradle.kts"):
            with self.subTest(key=key), self.assertRaises(Refused):
                self.run_projection(tree=self.tree | {key: Entry(b"fixture", 0o644)})

    def test_reject_unbound_handoff_profile(self):
        for role in ("distribution", "marker", "implementation"):
            refs = deepcopy(self.inputs)
            refs[role]["sha256"] = "0"*64
            with self.subTest(role=role), self.assertRaises(Refused):
                self.run_projection(inputs=refs)
        for alter in ("digest", "duplicate", "missing", "module", "version", "missing-field", "name"):
            refs = deepcopy(self.inputs)
            pairs = refs["dependencies"]
            row = pairs[0]["after"]
            if alter == "digest":
                row["file"]["sha256"] = "0"*64
            elif alter == "duplicate":
                pairs.append(pairs[0])
            elif alter == "missing":
                pairs.pop()
            elif alter == "module":
                row["gav"] = "wrong.group:lib:2.0.3"
            elif alter == "version":
                row["gav"] = "org.demo:lib:2.0.+"
            elif alter == "missing-field":
                del row["file"]
            elif alter == "name":
                path = Path(row["file"]["path"])
                with ZipFile(path, "w") as jar:
                    jar.writestr("fabric.mod.json", '{"schemaVersion":1,"id":"other","version":"2.0.3"}')
                row["file"] = pin(path)
            with self.subTest(alter=alter), self.assertRaises(Refused):
                self.run_projection(inputs=refs)
        with self.assertRaises(Refused):
            self.run_projection(tree=self.tree | {JAR: Entry(b"new", 0o644)})
