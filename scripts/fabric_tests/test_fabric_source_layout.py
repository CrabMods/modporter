"""Tests use real Fabric CLI source output, never run Gradle or game."""
from hashlib import sha256
import json
import unittest

import test_fabric_port as base
from fabric.route import BUILD, MOD_FILE, RECEIPT, scan

JAVA_DECL = "sourceSets.main.java.srcDirs += 'author/sources' // retain\n"
RES_DECL = "\tsourceSets.main.resources.srcDirs += 'packaged'  // retain\r\n"
ICON = "assets/example/icon.png"


class FabricLayoutTests(unittest.TestCase):
    setUp = base.FabricPortTests.setUp
    put = staticmethod(base.FabricPortTests.put)
    cli = base.FabricPortTests.cli

    def layout(self, alternate_java=True):
        build = self.src / BUILD
        build.write_bytes(build.read_bytes() + JAVA_DECL.encode() + RES_DECL.encode())
        meta = self.src / MOD_FILE
        old_java = self.src / self.initializer
        new_java = self.initializer.replace("src/main/java", "author/sources")
        if alternate_java:
            self.put(self.src, new_java, old_java.read_bytes())
            old_java.unlink()
            self.initializer = new_java
        meta.unlink()
        self.metadata["icon"] = ICON
        self.put(self.src, "packaged/fabric.mod.json", json.dumps(self.metadata))
        self.put(self.src, "src/main/resources/" + ICON, b"\x89PNG\r\n\x1a\nfixture")
        # Directory names are author-chosen, not looked up by mod ID.
        return scan(self.src)

    def test_literal_appends_are_preserved_through_h1_and_h2(self):
        before = self.layout()
        out = self.root / "layout-chain"
        run = self.cli("chain", self.src, out)
        self.assertEqual(run.returncode, 0, run.stderr)
        for version in ("1.21.1", "26.1.2"):
            stage = out / ("fabric-" + version)
            new = scan(stage)
            self.assertTrue(new[BUILD].contents.endswith((JAVA_DECL + RES_DECL).encode()))
            self.assertEqual(new[self.initializer], before[self.initializer])
            icon = "src/main/resources/" + ICON
            self.assertEqual(new[icon], before[icon])
            self.assertNotIn(MOD_FILE, new)
            self.assertEqual(json.loads(new["packaged/fabric.mod.json"].contents)["depends"]["minecraft"], version)
            rec = json.loads(new[RECEIPT].contents)
            self.assertEqual(rec["build"], "NOT_RUN")
            self.assertIn("packaged/fabric.mod.json", rec["changes"])
        self.assertEqual(scan(self.src), before)

    def test_default_root_is_not_replaced_and_duplicate_owner_is_refused(self):
        self.layout(alternate_java=False)
        out = self.root / "uses-default-root"
        run = self.cli("port", self.src, out, "1.21.1")
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertTrue((out / self.initializer).is_file())
        suffix = self.initializer.removeprefix("src/main/java/")
        self.put(self.src, "author/sources/" + suffix, (self.src / self.initializer).read_bytes())
        dup = self.root / "must-not-write"
        result = self.cli("port", self.src, dup, "1.21.1")
        self.assertEqual(result.returncode, 2)
        self.assertIn("duplicate main java output path", result.stderr)
        self.assertFalse(dup.exists())

    def test_ambiguous_or_non_top_level_roots_and_duplicates_refuse(self):
        self.layout()
        b = self.src / BUILD
        exact = b.read_bytes()
        for data in (
            exact.replace(b"java.srcDirs +=", b"java.srcDirs ="),
            exact.replace(b"'author/sources'", b"'src/main/java/more'"),
            exact.replace(b"'author/sources'", b"'build/test'"),
            exact + b"sourceSets.main.java.srcDirs += 'extra'\n",
            exact.replace(JAVA_DECL.encode(), ("if (true) {\n" + JAVA_DECL + "}\n").encode()),
            exact.replace(JAVA_DECL.encode(), ("/*\n" + JAVA_DECL + "*/\n").encode()),
            exact + b"sourceSets { main { resources.srcDirs = ['somewhere'] } }\n",
            exact.replace(JAVA_DECL.encode(), b"sourceSets.main.java.srcDirs += project.javaSource\n"),
        ):
            with self.subTest(data_sha=sha256(data).hexdigest()):
                b.write_bytes(data)
                output = self.root / "refused"
                run = self.cli("port", self.src, output, "1.21.1")
                self.assertEqual(run.returncode, 2)
                self.assertFalse(output.exists())
        b.write_bytes(exact)
        self.put(self.src, "packaged/" + ICON, (self.src / "src/main/resources" / ICON).read_bytes())
        run = self.cli("port", self.src, self.root / "duplicate-icon", "1.21.1")
        self.assertEqual(run.returncode, 2)
        self.assertIn("duplicate main resources output path", run.stderr)


if __name__ == "__main__":
    unittest.main()
