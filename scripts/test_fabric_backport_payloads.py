"""Archive controls shared by the two standalone Fabric backport smoke adapters."""
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
import zipfile


class FabricBackportPayloadTest(unittest.TestCase):
    def test_supplied_source_payload(self):
        for route in ("fabric-26.1.2-to-fabric-1.21.1", "fabric-1.21.1-to-fabric-1.20.1"):
            path = Path(__file__).resolve().parents[1] / "backends" / route / "validation/smoke_runner.py"
            spec = importlib.util.spec_from_file_location("smoke", path)
            smoke = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(smoke)
            with self.subTest(route=route), tempfile.TemporaryDirectory() as workspace:
                root = Path(workspace)
                resources = root / "src/main/resources"
                resources.mkdir(parents=True)
                doc = {"id": "example", "entrypoints": {"main": ["example.Main"],
                       "client": [{"value": "example.Client::start"}]}, "mixins": ["example.mixins.json"]}
                config = {"package": "example.mixin", "mixins": ["ExampleMixin"]}
                descriptor = "fabric.mod.json"
                (resources / descriptor).write_text(json.dumps(doc), encoding="utf-8")
                (resources / "example.mixins.json").write_text(json.dumps(config), encoding="utf-8")
                contract = smoke._payload_contract(root)
                payload = {descriptor: json.dumps(doc), "example.mixins.json": json.dumps(config),
                           **{name: b"\xca\xfe\xba\xbe" for name in
                              ("example/Main.class", "example/Client.class", "example/mixin/ExampleMixin.class")}}

                def check(contents):
                    jar = root / "candidate.jar"
                    with zipfile.ZipFile(jar, "w") as archive:
                        for name, body in contents.items():
                            archive.writestr(name, body)
                    smoke._verify_payload(jar, contract)

                check(payload)
                for invalid in ({}, {descriptor: json.dumps(doc)}, {**payload, "example/Main.class": b""},
                                {**payload, descriptor: json.dumps({**doc, "id": "different"})},
                                {**payload, descriptor: json.dumps({**doc, "entrypoints": {}})},
                                {**payload, "META-INF/mods.toml": ""},
                                {k: v for k, v in payload.items() if k != "example/Client.class"},
                                {k: v for k, v in payload.items() if k != "example/mixin/ExampleMixin.class"}):
                    with self.assertRaises(RuntimeError):
                        check(invalid)


if __name__ == "__main__":
    unittest.main()
