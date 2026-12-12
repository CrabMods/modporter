"""List subpass contracts. No mod source, Gradle or game inputs required."""
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from fabric.route import BUILD, PROPERTIES, Entry, Refused
from fabric.yarn_list import METADATA, agreement, declarations, mapping_pair, rule_identity


def entry(value):
    return Entry(value.encode(), 0o644)


class ListInputs(unittest.TestCase):
    source = "src/main/java/other/Example.java"

    def setUp(self):
        self.files = {
            self.source: entry("package other; class Example {}"),
            METADATA: entry('{"environment":"client"}'),
            PROPERTIES: entry("""minecraft_version=1.20.1
yarn_mappings=1.20.1+build.2
fabric_version=0.83.1+1.20.1
loader_version=0.14.21
quilt_loader_version=0.17.7
display=Other Label
loaders=fabric, quilt
"""),
            BUILD: entry("""dependencies {
    minecraft "com.mojang:minecraft:$project.minecraft_version"
    mappings "net.fabricmc:yarn:$project.yarn_mappings:v2"
    mod "fabric-loader", "net.fabricmc:fabric-loader:$project.loader_version"
    includeMod "fabric-api", fabricApi.module("fabric-api-base", project.fabric_version)
    includeMod "fabric-api", fabricApi.module("fabric-resource-loader-v0", project.fabric_version)
    includeMod "fabric-api", fabricApi.module("fabric-screen-api-v1", project.fabric_version)
    includeMod "fabric-api", fabricApi.module("fabric-key-binding-api-v1", project.fabric_version)
    includeMod "fabric-api", fabricApi.module("fabric-lifecycle-events-v1", project.fabric_version)
    compileOnly "org.quiltmc:quilt-loader:$project.quilt_loader_version"
}"""),
        }

    def test_labels_never_used_as_owners(self):
        self.assertEqual([self.source], declarations(self.files))
        self.assertRegex(rule_identity(), "^[a-f0-9]{64}$")

    def test_unattributed_or_ambiguous_input(self):
        cases = ({"src/other/Thing.java": entry("")},
                 {"src/main/kotlin/Thing.kt": entry("")},
                 {"src/main/resources/client.accesswidener": entry("")},
                 {"src/other/fabric.mod.json": entry("{}")},
                 {METADATA: entry('{"environment":"*"}')},
                 {METADATA: entry('{"environment":"client","jars":[]}')},
                 {METADATA: entry('{"environment":"client","accessWidener":"file"}')})
        for add in cases:
            with self.subTest(add=add), self.assertRaises(Refused):
                declarations({**self.files, **add})

    def test_declaration_drift(self):
        for before, after in (("fabric-screen-api-v1", "other"),
                              ("compileOnly", "implementation"),
                              ("includeMod", "mod"),
                              ("dependencies {", "/* dependencies {"),
                              ("dependencies {", "dependencies {\n}\ndependencies {")):
            build = self.files[BUILD].contents.decode().replace(before, after)
            with self.subTest(before=before), self.assertRaises(Refused):
                declarations({**self.files, BUILD: entry(build)})

    def test_reject_duplicate_or_escaped_revision(self):
        for addition in ("loader_version=0.14.21", "yarn_mappings=1.20.1+build.2",
                         "other=a\\\n b", "loader\\u005fversion=0.14.21"):
            props = self.files[PROPERTIES].contents.decode() + addition
            with self.subTest(addition=addition), self.assertRaises(Refused):
                declarations({**self.files, PROPERTIES: entry(props)})

    def test_loader_order_needs_identical_bytes_and_diagnostics(self):
        a = ({"p": entry("X")}, {"targetErrors": [1]})
        self.assertEqual(a, agreement(a, a))
        for b in (({"p": entry("Y")}, a[1]), (a[0], {"targetErrors": [2]})):
            with self.assertRaises(Refused):
                agreement(a, b)

    def test_mappings_must_be_exact_for_this_profile(self):
        with TemporaryDirectory() as folder:
            work = Path(folder)
            for rows in (None, {"1.20.1": {}},
                         {"1.20.1": {"path": "/no/file", "sha256": "0"*64}, "1.21.1": {}}):
                with self.subTest(rows=rows), self.assertRaises(Refused):
                    mapping_pair(rows, work, work)
            self.assertEqual([], list(work.iterdir()))


if __name__ == "__main__":
    unittest.main()
