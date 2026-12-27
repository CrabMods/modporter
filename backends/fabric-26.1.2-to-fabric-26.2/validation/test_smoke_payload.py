"""Offline archive controls. No JVM or external tooling."""
import json
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile

from smoke_runner import _payload_identity, _verify_payload


def class_bytes(name):
    # A tiny class with this_class, java/lang/Object and no members.
    pool = b""
    for index, text in [(1, name), (3, "java/lang/Object")]:
        encoded = text.encode()
        pool += struct.pack(">BH", 1, len(encoded)) + encoded + struct.pack(">BH", 7, index)
    return (struct.pack(">IHHH", 0xCAFEBABE, 0, 69, 5) + pool
            + struct.pack(">7H", 0x21, 2, 4, 0, 0, 0, 0))


class PayloadTest(unittest.TestCase):
    def test_archive_identity_and_negative_controls(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            src, out = root / "src", root / "out"
            name = "org/example/Init"
            doc = {"schemaVersion": 1, "id": "probe", "version": "1.0",
                   "entrypoints": {"main": ["org.example.Init"]}}
            for base, mc in [(src, "~26.1.2"), (out, "~26.2")]:
                res = base / "src/main/resources"
                res.mkdir(parents=True)
                doc["depends"] = {"minecraft": mc}
                (res / "fabric.mod.json").write_text(json.dumps(doc), encoding="utf-8")
            identity = _payload_identity(src, out)
            jar = root / "probe-1.0.jar"
            metadata = {"fabric.mod.json": json.dumps(doc)}
            payload = {**metadata, name + ".class": class_bytes(name)}
            for label, contents in [
                ("empty", {}),
                ("metadata only", metadata),
                ("unrelated class", {**payload, name + ".class": class_bytes("other/Init")}),
                ("stale", {**payload, "META-INF/mods.toml": ""}),
                ("nested", {**payload, "old/fabric.mod.json": "{}"}),
                ("wrong id", {**payload, "fabric.mod.json": json.dumps({**doc, "id": "other"})}),
                ("wrong entrypoint", {**payload, "fabric.mod.json": json.dumps({**doc, "entrypoints": {}})}),
                ("control", payload),
            ]:
                with self.subTest(label=label):
                    with zipfile.ZipFile(jar, "w") as archive:
                        for key, value in contents.items():
                            archive.writestr(key, value)
                    if label == "control":
                        _verify_payload([jar], identity)
                    else:
                        with self.assertRaises(ValueError):
                            _verify_payload([jar], identity)
            with self.assertRaises(ValueError):
                _verify_payload([jar, jar], identity)
            with self.assertRaises(ValueError):
                _verify_payload([root / "other.jar"], identity)


if __name__ == "__main__":
    unittest.main()
