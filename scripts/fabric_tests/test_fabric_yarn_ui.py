"""No game or mod inputs. Check ownership, review and exact resource edits."""
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from fabric.route import BUILD, Entry, Refused, digest, json_object, render_json, tree_digest
from fabric.yarn_ui import (ACCESS, JAVA_ROOT, METADATA, RESOURCE_ROOT, TEMPLATES, authorize,
                            configure, contract, identity, support)


def text(value):
    return Entry(value.encode(), 0o644)


def data(value):
    return Entry(render_json(value), 0o644)


class UiTests(unittest.TestCase):
    path = RESOURCE_ROOT + "test.mixins.json"
    required = JAVA_ROOT + "org/demo/hooks/Handoff.java"

    def setUp(self):
        self.meta = {
            "schemaVersion": 1, "environment": "client", "mixins": ["test.mixins.json"],
            "depends": {"fabricloader": ">=0.12.13", "minecraft": ">=1.19.4-", "fabric-screen-api-v1": ">=1.0.4"},
            "breaks": {"an_optional_extension": "*"}, "version": "$version", "contributors": ["Anon"],
            "custom": {"trigger": True}, "entrypoints": {"client": ["org.demo.Main"]},
        }
        self.config = {"package": "org.demo.hooks", "client": ["Handoff"], "minVersion": "0.8", "required": True,
                       "compatibilityLevel": "JAVA_16", "injectors": {"defaultRequire": 1}}
        self.tree = {METADATA: data(self.meta), BUILD: text("plugins {}"), self.path: data(self.config),
                     self.required: text("package org.demo.hooks; class Handoff {}")}
        self.registered = [{"path": self.required, "rule": "ui.capture-grid-prefix"}]

    def test_resources_keep_unrelated_author_fields(self):
        access = {"declarations": "accessWidener\tv2\tnamed\n"}
        edits = configure(self.tree, ["PorterBuilderAccess", "PorterGuard"], access, self.registered)
        self.assertEqual({METADATA, self.path, RESOURCE_ROOT+ACCESS}, set(edits))
        meta = json_object(edits[METADATA].contents, "metadata")
        conf = json_object(edits[self.path].contents, "config")
        expected = self.meta | {"depends": self.meta["depends"] | {
            "minecraft": "1.21.1", "fabricloader": ">=0.18.4", "java": ">=21"}, "accessWidener": ACCESS}
        self.assertEqual(expected, meta)
        self.assertEqual(self.config | {"client": ["Handoff", "PorterBuilderAccess"]}, conf)
        self.assertEqual(data(self.meta), self.tree[METADATA])

    def test_client_only_and_original_predicate(self):
        for delta in ({"environment": "*"}, {"mixins": ["test.mixins.json", "more.json"]},
                      {"accessWidener": ACCESS}, {"jars": []}, {"languageAdapters": {}},
                      {"depends": {"fabricloader": ">=0.20.0", "minecraft": ">=1.19.4"}},
                      {"depends": self.meta["depends"] | {"java": ">=22"}},
                      {"depends": self.meta["depends"] | {"minecraft": ">=1.21.1"}},
                      {"depends": self.meta["depends"] | {"minecraft": ["1.20.1", "1.20.2"]}}):
            with self.subTest(delta=delta), self.assertRaises(Refused):
                contract(self.tree | {METADATA: data(self.meta | delta)})

    def test_no_conditional_or_unregistered_mixins(self):
        for delta in ({"client": []}, {"client": ["Handoff", "Handoff"]}, {"server": ["Else"]},
                      {"required": False}, {"plugin": "P"}, {"package": "bad/../path"}, {"parent": "p"},
                      {"refmap": "retained.json"}, {"client": ["NotOnDisk"]}, {"injectors": {}},
                      {"injectors": {"defaultRequire": 0}}, {"injectors": {"defaultRequire": True}}):
            with self.subTest(delta=delta), self.assertRaises(Refused):
                contract(self.tree | {self.path: data(self.config | delta)})
        with self.assertRaises(Refused):
            configure(self.tree, ["PorterInputTime"], {}, [{"path": "Other.java", "rule": "ui.capture-grid-prefix"}])

    def test_collisions(self):
        for name in (JAVA_ROOT+"org/demo/porter_121/Other.java", RESOURCE_ROOT+ACCESS,
                     JAVA_ROOT+"com/llamalad7/mixinextras/Extra.java"):
            with self.subTest(name=name), self.assertRaises(Refused):
                contract(self.tree | {name: text("clash")})
        with self.assertRaises(Refused):
            support({JAVA_ROOT+"org/demo/hooks/PorterBuilderAccess.java": text("existing")},
                    "org.demo.hooks", "org.demo.bridge")

    def test_only_the_chosen_namespaces(self):
        _, _, cfg, helper, clients = contract(self.tree)
        self.assertEqual("org.demo.porter_121", helper)
        self.assertEqual(["org.demo.hooks.Handoff"], clients)
        first = support(self.tree, cfg["package"], helper)
        other = support(self.tree, "nonfixture.hooks", "nonfixture.bridge")
        self.assertEqual(len(first), sum(len(s) for s in TEMPLATES.values()))
        for row in first.values():
            self.assertNotIn(b"@MIXINS@", row.contents)
            self.assertNotIn(b"@HELPERS@", row.contents)
        self.assertNotEqual(tree_digest(first), tree_digest(other))
        self.assertRegex(identity(), "^[a-f0-9]{64}$")

    def test_only_exact_external_intent(self):
        with TemporaryDirectory() as folder:
            source = Path(folder).resolve() / "project"
            source.mkdir()
            doc = {"source": "a", "line": 15, "range": [5, 11]}
            expected = render_json(doc)
            path = source.parent / "intent"
            self.assertFalse(authorize(expected, source))
            with self.assertRaises(Refused):
                authorize(expected, source, path)
            with self.assertRaises(Refused):
                authorize(expected, source, None, digest(expected))
            path.write_bytes(expected)
            self.assertTrue(authorize(expected, source, path, digest(expected)))
            with self.assertRaises(Refused):
                authorize(expected, source, path, "0"*64)
            inside = source / "intent"
            inside.write_bytes(expected)
            with self.assertRaises(Refused):
                authorize(expected, source, inside, digest(expected))
            for stale in (expected+b"\n", render_json(doc | {"line": 16}), render_json(doc | {"allow_all": True})):
                path.write_bytes(stale)
                with self.assertRaises(Refused):
                    authorize(expected, source, path, digest(stale))


if __name__ == "__main__":
    unittest.main()
