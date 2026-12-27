"""Archive checks only. These tests never invoke the CLI or a build."""
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

from smoke_runner import _archive_contract, _verify_archive


class ArchiveTest(unittest.TestCase):
    def setUp(self):
        area = tempfile.TemporaryDirectory()
        self.addCleanup(area.cleanup)
        root = Path(area.name)
        self.jar = root / "sample-1.0.jar"
        self.descriptor = {
            "schemaVersion": 1,
            "id": "example",
            "version": "1.0",
            "entrypoints": {"main": ["demo.Example"]},
            "depends": {"minecraft": "~1.19.2"},
        }
        for name in ("source", "target"):
            res = root / name / "src/main/resources"
            res.mkdir(parents=True)
            if name == "target":
                self.descriptor["depends"]["minecraft"] = "~1.18.2"
            (res / "fabric.mod.json").write_text(json.dumps(self.descriptor), encoding="utf-8")
        (root / "source/gradle.properties").write_text("archives_base_name=sample\n", encoding="utf-8")
        self.contract = _archive_contract(root / "source", root / "target")
        # Minimal classfile with this_class demo/Example and superclass java/lang/Object.
        self.mod = (bytes.fromhex("cafebabe0000003d000501000c") + b"demo/Example" +
                    bytes.fromhex("070001010010") + b"java/lang/Object" +
                    bytes.fromhex("0700030021000200040000000000000000"))
        self.payload = {"fabric.mod.json": json.dumps(self.descriptor), "demo/Example.class": self.mod}

    def verify(self, members, path=None):
        path = path or self.jar
        with zipfile.ZipFile(path, "w") as jar:
            for key, value in members.items():
                jar.writestr(key, value)
        _verify_archive(path, self.contract)

    def test_valid_payload(self):
        self.verify(self.payload)

    def test_empty_metadata_only_and_wrong_class(self):
        for members in ({}, {"fabric.mod.json": self.payload["fabric.mod.json"]},
                        {"demo/Example.class": self.mod}, {**self.payload, "demo/Example.class": b""},
                        {**self.payload, "demo/Example.class": self.mod.replace(b"Example", b"Another")},
                        {**self.payload, "demo/Example.class": self.mod.replace(bytes.fromhex("00210002"), bytes.fromhex("00210004"))}):
            with self.subTest(members=list(members)), self.assertRaises(ValueError):
                self.verify(members)

    def test_wrong_identity_stale_descriptor_and_entrypoint(self):
        with self.assertRaises(ValueError):
            self.verify(self.payload, self.jar.with_name("other-1.0.jar"))
        for stale in ("META-INF/mods.toml", "META-INF/neoforge.mods.toml", "quilt.mod.json", "old/fabric.mod.json"):
            with self.subTest(stale=stale), self.assertRaises(ValueError):
                self.verify({**self.payload, stale: "{}"})
        for field in ({"id": "other"}, {"version": "2"}, {"entrypoints": {"main": ["demo.Other"]}},
                      {"depends": {"minecraft": "~1.19.2"}}):
            with self.subTest(field=field), self.assertRaises(ValueError):
                self.verify({**self.payload, "fabric.mod.json": json.dumps({**self.descriptor, **field})})


if __name__ == "__main__":
    unittest.main()
