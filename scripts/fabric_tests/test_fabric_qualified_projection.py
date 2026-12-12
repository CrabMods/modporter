"""Fabric H1 source projection boundaries; all fixtures use unrelated project names."""
from pathlib import Path
import json
import os
import sys
import subprocess
import tempfile
import unittest
from zipfile import ZipFile

import test_fabric_qualified_layout as sample

from fabric.qualified_h1 import (GRADLE_PIN, PROFILE, _project_files, _checked_overlay,
                                 checked_bytes, profile_inputs, _check_shadow, _review)
from fabric.route import (Entry, MOD_FILE, RECEIPT, WRAPPER, Refused, digest, json_object, render_json,
                          scan, tree_digest)
from fabric_port import write_tree

SCRIPTS = Path(__file__).resolve().parents[1]
CONFIG = "Support/src/main/resources/demo.mixin.json"
MANIFEST = "Runtime/" + MOD_FILE
WRAPPER_JAR = "gradle/wrapper/gradle-wrapper.jar"


def graph():
    tree = sample.fixture()
    child = sample.CHILD_BUILD.replace("jar {", """dependencies {
    minecraft group: 'com.mojang', name: 'minecraft', version: minecraft_version
    mappings loom.layered() {
        officialMojangMappings()
    }
    modImplementation group: 'net.fabricmc', name: 'fabric-loader', version: fabric_loader_version
}
loom {
    runs {
    }
}
jar {""")
    common = """plugins {
    id 'acme.java'
    id 'org.spongepowered.gradle.vanilla' version '0.2.1-SNAPSHOT'
}
sourceSets {
    first {
        java
    }
    extras {
        java {
            compileClasspath += first.output + main.compileClasspath + main.output
        }
    }
}
minecraft {
    version(minecraft_version)
}
dependencies {
    firstCompileOnly group: 'com.google.guava', name: 'guava', version: '31.0.1-jre'
}
"""
    wrapper = b"not a runnable wrapper"
    sdk = dict(sample.PROFILE, loader="0.18.4", gradle_sha256=GRADLE_PIN,
               wrapper_jar_sha256=digest(wrapper))
    body = {"schemaVersion": 1, "id": "example", "version": "$"+"{version}", "mixins": ["demo.mixin.json"],
            "depends": {"minecraft": ">=1.20 <1.21", "fabricloader": ">=0.14.21"},
            "custom": {"vendor:feature": {"untouched": False}}, "breaks": {"other-addon":"<=9.2"}}
    tree.update({
        sample.COMMON: sample.entry(common),
        sample.CHILD: sample.entry(child.replace("\n", "\r\n")),
        WRAPPER_JAR: Entry(wrapper, 0o644),
        WRAPPER: sample.entry("distributionBase=GRADLE_USER_HOME\ndistributionPath=wrapper/dists\n"
                              "distributionUrl=https\\://services.gradle.org/distributions/gradle-7.5.1-bin.zip\n"
                              "zipStoreBase=GRADLE_USER_HOME\nzipStorePath=wrapper/dists\n"),
        "gradle.properties": sample.entry("minecraft_version=1.20.1\nfabric_loader_version=0.14.21\nmod_id=example\n"),
        MANIFEST: sample.entry(json.dumps(body)),
        CONFIG: sample.entry(json.dumps({"package": "demo.mixin.client", "required": True,
                                         "client": ["Hook"], "injectors": {"defaultRequire": 1}})),
        "Support/src/first/java/acme/Bridge.java": sample.entry("package acme; class Bridge {}"),
        "Support/src/extras/java/demo/Source.java": sample.entry("package demo; class Source {}"),
        "Support/src/main/java/demo/mixin/client/Hook.java": sample.entry("package demo.mixin.client; class Hook {}"),
        "Runtime/src/main/java/example/Start.java": sample.entry("package example; class Start {}"),
    })
    return tree, sdk


class QualifiedSourceTests(unittest.TestCase):
    def test_scoped_layout_jdk_and_metadata(self):
        tree, sdk = graph()
        before = tree_digest(tree)
        projected, layout, _, auxiliary, originals, packs, members = _project_files(tree, sdk, CONFIG)
        self.assertEqual(tree_digest(tree), before)
        self.assertEqual(set(projected), {WRAPPER, "gradle.properties", sample.CHILD, sample.COMMON,
                                          sample.ROOT, MANIFEST})
        self.assertEqual(layout["primary_archive_task"], ":Runtime:remapJar")
        self.assertEqual(auxiliary["implementation"], ["Support/src/extras/java/demo/Source.java"])
        self.assertEqual(auxiliary["access"], ["Support/src/first/java/acme/Bridge.java"])
        self.assertEqual(len(originals), 2)
        self.assertEqual(packs, {"demo.mixin.client"})
        self.assertEqual(members, {"demo/mixin/client/Hook": ("client", CONFIG, False)})
        self.assertNotIn(b"\n", projected[sample.CHILD].contents.replace(b"\r\n", b""))
        self.assertIn(b"useLegacyMixinAp.set(true)", projected[sample.CHILD].contents)
        self.assertIn(b"distributionSha256Sum=" + GRADLE_PIN.encode(), projected[WRAPPER].contents)
        self.assertEqual(projected[MANIFEST].contents,
                         tree[MANIFEST].contents.replace(b'">=1.20 <1.21"', b'"1.21.1"'))
        self.assertNotIn(RECEIPT, projected)

    def test_malformed_graph_never_admitted(self):
        tree, sdk = graph()
        cases = [
            (sample.CHILD, "officialMojangMappings()", "otherMappings()"),
            (sample.CHILD, "    runs {", "    useLegacyMixinAp.set(false)\n    runs {"),
            (sample.COMMON, "first.output", "another.output"),
            (sample.COMMON, "31.0.1-jre", "32.1.2-jre"),
            (MANIFEST, ">=1.20 <1.21", "*"),
            (MANIFEST, ">=0.14.21", ">=0.18.4"),
            (CONFIG, '"required": true', '"required": false'),
            (CONFIG, '"defaultRequire": 1', '"defaultRequire": 0'),
            (CONFIG, '"client":', '"client": [], "client":'),
            (CONFIG, '"Hook"', '"Other"'),
            (WRAPPER, "gradle-7.5.1", "gradle-8.8"),
            ("gradle.properties", "minecraft_version=1.20.1", "minecraft_version=1.21.1"),
        ]
        for key, old, new in cases:
            with self.subTest(path=key, text=old):
                modified = tree[key].contents.decode().replace(old, new)
                self.assertNotEqual(modified.encode(), tree[key].contents)
                with self.assertRaises(Refused):
                    _project_files(tree | {key: sample.entry(modified)}, sdk, CONFIG)
        with self.assertRaises(Refused):
            _project_files(tree, sdk | {"wrapper_jar_sha256": "0"*64}, CONFIG)
        with self.assertRaises(Refused):
            _project_files(tree, sdk, "unselected-mixin.json")
        with self.assertRaises(Refused):
            _project_files(tree | {RECEIPT: sample.entry("{}")}, sdk, CONFIG)

    def test_mixin_roles_and_registration_conditionality(self):
        tree, sdk = graph()
        name = "demo/mixin/client/Hook"
        for role in ("client", "server", "mixins"):
            for plugin in (True, False):
                doc = json.loads(tree[CONFIG].contents)
                doc[role] = doc.pop("client")
                if plugin:
                    doc["plugin"] = "demo.Options"
                entries = _project_files(tree | {CONFIG: sample.entry(json.dumps(doc))}, sdk, CONFIG)[-1]
                self.assertEqual(entries[name], (role, CONFIG, plugin))
                report = "SHADOW "+name+"\nCALLSITE demo.java digest\n"
                if role == "mixins":
                    _check_shadow(report, entries)
                else:
                    with self.assertRaises(Refused):
                        _check_shadow(report, entries)
                for invalid in ("", report+report, "SHADOW demo/AbsentMixin"):
                    with self.assertRaises(Refused):
                        _check_shadow(invalid, entries)

    def test_review_roundtrip_keeps_exact_text_not_a_sorted_object(self):
        raw = '{\n  "z": "π",\n  "a": ["two", "factories"]\n}\n'.encode()
        preview = json.loads(render_json(_review(raw.decode())))
        self.assertEqual(preview["review_document_utf8"].encode(), raw)
        self.assertEqual(preview["review_sha256"], digest(raw))
        self.assertEqual(preview["status"], "REVIEW_REQUIRED")
        with self.assertRaises(Refused):
            _review('{"z":1,"z":2}')

    def test_generated_helper_cannot_enter_a_mixin_package(self):
        tree, _ = graph()
        helper = "Support/src/main/java/demo/root/modporter/compat/ImmutableReferenceView.java"
        roots = ["Support/src/main/java"]
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)/"overlay"
            write_tree(folder, {helper: sample.entry("// test")})
            for package in ("demo.root", "demo.root.modporter", "demo.root.modporter.compat"):
                with self.assertRaises(Refused):
                    _checked_overlay(tree, [folder], roots, {package})
            with self.assertRaises(Refused):
                _checked_overlay(tree, [folder, folder], roots, set())
            with self.assertRaises(Refused):
                _checked_overlay(tree | {helper.replace("Support", "Runtime"): sample.entry("")},
                                 [folder], roots, set())
            self.assertIn(helper, _checked_overlay(tree, [folder], roots, {"demo.root.mixin"}))

    def test_in_tree_authorization_and_symlinks_are_not_permitted(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp).resolve()
            root = base/"source"
            root.mkdir()
            auth = root/"project.json"
            auth.write_bytes(b"{}")
            with self.assertRaises(Refused):
                checked_bytes(auth, digest(b"{}"), root, 200)
            outside = base/"external.json"
            outside.write_bytes(b"{}")
            self.assertEqual(checked_bytes(outside, digest(b"{}"), root, 200), b"{}")
            with self.assertRaises(Refused):
                checked_bytes(outside, "0"*64, root, 200)
            if os.name != "nt":
                link = base/"link.json"
                link.symlink_to(outside)
                with self.assertRaises(Refused):
                    checked_bytes(link, digest(b"{}"), root, 200)

    def test_toolchain_does_not_follow_manifest_class_path(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp).resolve()
            fake = base/"library.jar"
            with ZipFile(fake, "w") as jar:
                jar.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nClass-Path: unpinned.jar\r\n")
            fake_ref = {"path": str(fake), "sha256": digest(fake.read_bytes())}
            inputs = {"old_api": fake_ref, "new_api": fake_ref, "tools": [fake_ref],
                      "libraries": [fake_ref], "access_libraries": [fake_ref]}
            with self.assertRaisesRegex(Refused, "manifest extends"):
                profile_inputs(inputs, base/"source", base)

    def test_review_or_stale_inputs_never_create_source_output(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve()
            t, sdk = graph()
            src = root/"source"
            write_tree(src,t)
            lock = root/"lock.json"
            lock.write_bytes(render_json({"schema": 1, "targets": {"1.21.1":sdk, "26.1.2":sdk}}))
            profile = root/"input.json"
            profile.write_bytes(render_json({"kind":PROFILE, "schema":1, "source_tree_sha256":tree_digest(t),
                                             "model_config":CONFIG, "sdk_lock_sha256":digest(lock.read_bytes()),
                                             "inputs":{}}))
            target = root/"out"
            def invoke(*extra):
                result = subprocess.run([sys.executable, "-B", str(SCRIPTS/"fabric_h1_projection.py"), "port",
                                         "--src", str(src), "--to", "1.21.1", "--out", str(target),
                                         "--lock", str(lock), "--profile", str(profile),
                                         "--trusted-profile-sha256", digest(profile.read_bytes()), *extra],
                                        capture_output=True, text=True, timeout=10)
                self.assertEqual(result.returncode, 2, result.stderr)
                self.assertFalse(target.exists())
                return result.stderr
            self.assertIn("reviewed intent", invoke())
            self.assertIn("digest together", invoke("--intent", str(lock)))
            intent = ["--intent", str(lock), "--trusted-intent-sha256", digest(lock.read_bytes())]
            self.assertIn("classpath role", invoke(*intent))
            (src/"unexpected.txt").write_bytes(b"new")
            self.assertIn("reviewed source", invoke(*intent))
