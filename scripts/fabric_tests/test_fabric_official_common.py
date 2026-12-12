"""Synthetic, no-game controls for the isolated official two-source projection."""
from io import BytesIO
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import fabric_official_common as port
from fabric.route import Entry, Refused, digest, json_object, render_json


def row(value):
    return Entry(value.encode(), 0o644)


def modules(edit=lambda name, records: records):
    outer = BytesIO()
    with ZipFile(outer, "w") as out:
        for name, declarations in port.ACCESS.items():
            data = BytesIO()
            with ZipFile(data, "w") as jar:
                jar.writestr("fabric.mod.json", render_json({"id": name, "accessWidener": "grant.aw"}))
                terms = ["transitive-accessible " + s for s in declarations]
                jar.writestr("grant.aw", "accessWidener v2 intermediary\n" + "\n".join(edit(name, terms)))
            out.writestr("META-INF/jars/" + name + "-1.2.3.jar", data.getvalue())
    return outer.getvalue()


class OfficialInputs(unittest.TestCase):
    def setUp(self):
        self.roles = dict(zip(port.ROLES, ("alternate.Start", "alternate.Client", "alternate.Entry", "alternate.State")))
        common, fabric = port.ROOTS
        self.tree = {
            port.PROPERTIES: row("mod_id=abc\n" + "".join(k+"="+v+"\n" for k, v in port.PROPERTIES_REQUIRED.items())),
            "common/build.gradle": row("minecraft {\nversion(minecraft_version)\n}\n"),
            "fabric/build.gradle": row(
                "id 'fabric-loom' version '1.7-SNAPSHOT'\n"
                'source(project(":common").sourceSets.main.allSource)\nfrom project(":common").sourceSets.main.resources\n'),
            port.METADATA: Entry(render_json({"schemaVersion": 1, "environment": "*",
                                             "entrypoints": {k: [v] for k, v in self.roles.items()}}), 0o644),
            common+"/alternate/Generic.java": row("package alternate; public class Generic {}"),
        }
        for module, records in port.DEPENDENCIES.items():
            key = module+"/build.gradle"
            self.tree[key] = row(self.tree[key].contents.decode()+"dependencies {\n"+"\n".join(records)+"\n}\n")
        for name in self.roles.values():
            self.tree[fabric+"/"+name.replace(".", "/")+".java"] = row("package alternate;")

    def test_declared_roots_do_not_enroll_unrelated_loaders(self):
        files, roles = port.declarations(self.tree | {"other/src/main/java/Something.java": row("not selected")})
        self.assertEqual(len(files), 5)
        self.assertEqual(roles, tuple(self.roles.values()))

    def test_refuses_shadow_source_or_unclaimed_root(self):
        for name in ("common/src/main/java/alternate/Start.java", "fabric/src/aux/X.java",
                     "common/src/main/java/Test.kt", "fabric/alt/fabric.mod.json"):
            with self.subTest(path=name), self.assertRaises(Refused):
                port.declarations(self.tree | {name: row("untrusted")})

    def test_refuses_other_version_or_unresolved_classpath(self):
        for key, a, b in ((port.PROPERTIES, "0.14.23", "0.14.24"), (port.PROPERTIES, "mod_id=abc", "mod_id=a\nmod_id=b"),
                          ("fabric/build.gradle", "officialMojangMappings()", "unreviewed()"),
                          ("common/build.gradle", "mixin", "other")):
            with self.subTest(path=key), self.assertRaises(Refused):
                port.declarations(self.tree | {key: row(self.tree[key].contents.decode().replace(a, b))})

    def test_only_config_dispatch_key_changes(self):
        meta = self.tree[port.METADATA]
        change = port.config_key(meta)
        self.assertEqual(change.contents, meta.contents.replace(b'"spectrelib":', b'"spectrelib-config":'))
        self.assertEqual(meta.mode, change.mode)
        with self.assertRaises(Refused):
            port.config_key(change)
        parsed = json_object(meta.contents, "test")
        with self.assertRaises(Refused):
            port.config_key(Entry(render_json(parsed | {"custom": {"spectrelib": 1}}), 0o644))

    def test_real_transitive_permissions_not_plain_or_duplicated_access(self):
        selected = port.transitive(modules(), "1.2.3")
        self.assertEqual(selected.count("transitive-accessible"), 3)
        for changed in (lambda n, x: x[1:], lambda n, x: x+x,
                        lambda n, x: [t.replace("transitive-", "") for t in x]):
            with self.assertRaises(Refused):
                port.transitive(modules(changed), "1.2.3")

    def test_service_must_be_an_unambiguous_fabric_provider(self):
        record = {"registryServices": ["demo.Binding=demo.Resolver"]}
        key = "src/main/resources/META-INF/services/demo.Binding"
        direct = {"fabric/" + key: row("demo.Resolver\n")}
        port.bind_services(direct, record)
        for tree in ({}, {"fabric/" + key: row("demo.Resolver\ndemo.Extra")},
                     direct | {"common/" + key: row("demo.Resolver")}):
            with self.assertRaises(Refused):
                port.bind_services(tree, record)

    def test_consent_binds_every_path_and_rule_and_is_not_an_export(self):
        with TemporaryDirectory() as folder:
            source = Path(folder).resolve() / "author"
            source.mkdir()
            original = dict(source_tree_sha256="a", intermediate_tree_sha256="b", profile_sha256="c",
                            sdk_lock_sha256="d", rules_sha256="e", bindings=["f"], registry_services=["g"],
                            changes=["h"], caveats=["i"])
            draft = port.consent(original, None, None, source)
            self.assertEqual(draft["status"], "REVIEW_REQUIRED")
            path = source.parent / "intent"
            path.write_bytes(draft["review_document_utf8"].encode())
            pin = digest(path.read_bytes())
            self.assertEqual(port.consent(original, path, pin, source)["status"], "INTERMEDIATE_ONLY")
            for key in original:
                with self.subTest(key=key), self.assertRaises(Refused):
                    port.consent(original | {key: "other"}, path, pin, source)
            with self.assertRaises(Refused):
                port.consent(original, path, None, source)

    def test_identity_is_content_based(self):
        self.assertRegex(port.identity(), r"^[0-9a-f]{64}$")
