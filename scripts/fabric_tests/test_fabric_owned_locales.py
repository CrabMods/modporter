"""Production Fabric language retention; no loader, Gradle or Minecraft startup."""
import json
import unittest

import test_fabric_port as base
from fabric.route import BUILD, RECEIPT, scan

AUTHOR_LOCALE = "assets/fixturemod/lang/"


class FabricOwnedLocaleTests(unittest.TestCase):
    setUp = base.FabricPortTests.setUp
    put = staticmethod(base.FabricPortTests.put)
    cli = base.FabricPortTests.cli

    def test_both_hops_preserve_raw_owned_translation_bytes_in_each_resource_root(self):
        build = self.src / BUILD
        build.write_bytes(build.read_bytes() + b"sourceSets.main.resources.srcDirs += 'packaged'\n")
        en = 'src/main/resources/' + AUTHOR_LOCALE + 'en_us.json'
        ja = 'packaged/' + AUTHOR_LOCALE + 'ja_jp.json'
        self.put(self.src, en, '{\r\n "text.fixturemod.time": "%1$s left: %2$.2f %%"\r\n}\r\n')
        self.put(self.src, ja, '{"ui.fixturemod.time.@Tooltip":"残り%1$s","ui.fixturemod.empty":""}\n')
        before = scan(self.src)
        dest = self.root / 'both'
        actual = self.cli("chain", self.src, dest)
        self.assertEqual(actual.returncode, 0, actual.stderr)
        for ver in ("1.21.1", "26.1.2"):
            output = scan(dest / ("fabric-" + ver))
            self.assertEqual(output[en], before[en])
            self.assertEqual(output[ja], before[ja])
            self.assertNotIn(en, json.loads(output[RECEIPT].contents)["changes"])
            self.assertEqual(json.loads(output[RECEIPT].contents)["build"], "NOT_RUN")
        self.assertEqual(scan(self.src), before)

    def test_bad_values_duplicate_keys_or_wrong_namespace_do_not_write(self):
        dest = self.root / 'unwritten'
        for relative, body, error in (
            ('src/main/resources/' + AUTHOR_LOCALE + 'en_us.json', '{"text.fixturemod.key": {"nested":"value"}}', "flat string"),
            ('src/main/resources/' + AUTHOR_LOCALE + 'en_us.json', '{"text.fixturemod.key":"a","text.fixturemod.key":"b"}', "duplicate JSON key"),
            ('src/main/resources/' + AUTHOR_LOCALE + 'en_us.json', '{"text.prefixturemod.key": "foreign key"}', "mod namespace in translation keys"),
            ('src/main/resources/' + AUTHOR_LOCALE + 'en_us.json', b'{"text.fixturemod.key":"\xff"}', "invalid JSON"),
            ('src/main/resources/' + AUTHOR_LOCALE + 'en_us.json', '{"text.fixturemod.key":"\\ud800"}', "invalid Unicode"),
            ('src/main/resources/assets/minecraft/lang/en_us.json', '{"text.fixturemod.key":"foreign namespace"}', "unreviewed files"),
            ('src/main/resources/' + AUTHOR_LOCALE + 'EN_US.json', '{"text.fixturemod.key":"not portable"}', "nonportable language path"),
            (AUTHOR_LOCALE + 'en_us.json', '{"text.fixturemod.key":"not a resource-root input"}', "unreviewed files"),
            ('src/main/resources/' + AUTHOR_LOCALE + 'en_us.json', b' ' * 1024**2 + b'{}', "size limit"),
        ):
            with self.subTest(relative=relative, error=error):
                file = self.put(self.src, relative, body)
                try:
                    actual = self.cli("port", self.src, dest, "1.21.1")
                    self.assertEqual(actual.returncode, 2, actual.stderr)
                    self.assertIn(error, actual.stderr)
                    self.assertFalse(dest.exists())
                finally:
                    file.unlink()

    def test_case_aliases_are_never_published(self):
        lower = self.put(self.src, 'src/main/resources/' + AUTHOR_LOCALE + 'en_us.json', '{"text.fixturemod.key":"A"}')
        case_alias = self.put(self.src, 'src/main/resources/' + AUTHOR_LOCALE + 'En_us.json', lower.read_bytes())
        dest = self.root / 'unwritten'
        result = self.cli("port", self.src, dest, "1.21.1")
        self.assertEqual(result.returncode, 2, result.stderr)
        self.assertIn("duplicate main resources output path", result.stderr)
        self.assertFalse(dest.exists())
        self.assertEqual(case_alias.read_bytes(), lower.read_bytes())

    def test_same_packaged_locale_or_different_case_is_refused(self):
        script = self.src / BUILD
        script.write_bytes(script.read_bytes() + b"sourceSets.main.resources.srcDirs += 'packaged'\n")
        body = '{"text.fixturemod.key":"A"}'
        self.put(self.src, 'src/main/resources/' + AUTHOR_LOCALE + 'en_us.json', body)
        for suffix in ('en_us.json', 'EN_US.json'):
            file = self.put(self.src, 'packaged/' + AUTHOR_LOCALE + suffix, body)
            dest = self.root / 'unwritten'
            result = self.cli("port", self.src, dest, "1.21.1")
            self.assertEqual(result.returncode, 2, result.stderr)
            self.assertIn("duplicate main resources output path", result.stderr)
            self.assertFalse(dest.exists())
            file.unlink()


if __name__ == "__main__":
    unittest.main()
