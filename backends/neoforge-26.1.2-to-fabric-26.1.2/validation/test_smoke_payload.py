"""Pure Python controls for the supplied-source archive contract."""
import io
import json
import struct
import unittest
import zipfile
from unittest.mock import MagicMock

from smoke_runner import _payload_contract, _verify_payload


def _class_header(name, hook=None):
    """Synthetic constant pool and member table for the static reader only."""
    pool = []

    def utf8(value):
        data = value.encode("ascii")
        pool.append(struct.pack(">BH", 1, len(data)) + data)
        return len(pool)

    def class_ref(value):
        index = utf8(value)
        pool.append(struct.pack(">BH", 7, index))
        return len(pool)

    owner = class_ref("demo/" + name)
    parent = class_ref("java/lang/Object")
    interfaces = methods = b"\0\0"
    if hook:
        interfaces = struct.pack(">HH", 1, class_ref("net/fabricmc/api/" + hook[0]))
        methods = struct.pack(">HHHHH", 1, 1, utf8(hook[1]), utf8("()V"), 0)
    return (struct.pack(">IHHH", 0xCAFEBABE, 0, 69, len(pool) + 1) + b"".join(pool)
            + struct.pack(">HHH", 33, owner, parent) + interfaces + b"\0\0" + methods + b"\0\0")


class SmokePayloadTest(unittest.TestCase):
    def setUp(self):
        descriptor = {
            "schemaVersion": 1, "id": "example", "version": "1",
            "entrypoints": {"main": ["demo.Bootstrap"], "client": ["demo.Client"]},
            "depends": {"fabricloader": ">=0.19", "fabric-api": "*", "minecraft": "26.1.2", "java": ">=25"},
            "accessWidener": "example.accesswidener", "mixins": ["example.mixins.json"],
        }
        project = MagicMock()
        (project / "src/main/resources/fabric.mod.json").read_text.return_value = json.dumps(descriptor)
        source = MagicMock()
        java = MagicMock(stem="ModEntry")
        java.read_text.return_value = 'package demo; @Mod("example") public class ModEntry {}'
        (source / "src/main/java").rglob.return_value = [java]
        self.contract = _payload_contract(project, source)
        self.payload = {
            "fabric.mod.json": json.dumps(descriptor),
            "example.accesswidener": "accessWidener v2 official",
            "example.mixins.json": "{}",
            "demo/ModEntry.class": _class_header("ModEntry"),
            "demo/Bootstrap.class": _class_header("Bootstrap", ("ModInitializer", "onInitialize")),
            "demo/Client.class": _class_header("Client", ("ClientModInitializer", "onInitializeClient")),
        }

    def verify(self, payload):
        data = io.BytesIO()
        with zipfile.ZipFile(data, "w") as archive:
            for name, content in payload.items():
                archive.writestr(name, content)
        with zipfile.ZipFile(data) as archive:
            _verify_payload(archive, *self.contract)

    def test_complete_supplied_contract(self):
        self.verify(self.payload)

    def test_wrong_class_identity_or_missing_initializer(self):
        for binary in (_class_header("Unrelated"), _class_header("Bootstrap")):
            with self.assertRaises(RuntimeError):
                self.verify({**self.payload, "demo/Bootstrap.class": binary})

    def test_missing_descriptor_classes_and_resources(self):
        for omitted in self.payload:
            with self.subTest(omitted=omitted), self.assertRaises(RuntimeError):
                self.verify({k: v for k, v in self.payload.items() if k != omitted})

    def test_retired_metadata_and_invalid_class(self):
        for name in ("META-INF/neoforge.mods.toml", "META-INF/accesstransformer.cfg", "demo/Client.class"):
            with self.subTest(name=name), self.assertRaises(RuntimeError):
                self.verify({**self.payload, name: "invalid"})

    def test_built_descriptor_cannot_drop_entrypoint_or_change_id(self):
        for key, value in (("entrypoints", {}), ("id", "another"), ("depends", {})):
            changed = dict(self.contract[0], **{key: value})
            with self.subTest(key=key), self.assertRaises(RuntimeError):
                self.verify({**self.payload, "fabric.mod.json": json.dumps(changed)})
