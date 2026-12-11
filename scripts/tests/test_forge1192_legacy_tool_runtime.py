"""Package integrity checks; native loading evidence is independent of these tests."""
from argparse import Namespace
from importlib.util import module_from_spec, spec_from_file_location
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase, main
import json
import os
import zipfile

_script = Path(__file__).resolve().parents[1] / "forge1192-legacy-tool-runtime.py"
_spec = spec_from_file_location("legacy_tool_runtime", _script)
_runtime = module_from_spec(_spec)
_spec.loader.exec_module(_runtime)


class LegacyToolPackagingTest(TestCase):
    def setUp(self):
        self.scratch = TemporaryDirectory()
        self.addCleanup(self.scratch.cleanup)
        self.work = Path(self.scratch.name)

    def test_invalid_runtime_does_not_create_output(self):
        bad = self.work / "wrong.jar"
        bad.write_bytes(b"not the native runtime")
        out = self.work / "not-produced.jar"
        with self.assertRaisesRegex(ValueError, "Wrong digest"):
            _runtime.package(Namespace(consumer=bad, runtime=bad, output=out, mod_id="tool_consumer"))
        self.assertFalse(out.exists())

    def native_runtime(self):
        raw = os.environ.get("MODPORTER_FORGE1192_TOOL_TEST_RUNTIME")
        if raw is None:
            self.skipTest("Exact publisher-derived runtime was not supplied")
        return _runtime.pinned(Path(raw), _runtime.RUNTIME)

    def packaged_input(self, name, extra=None):
        src = self.work / (name+".jar")
        entries = {"META-INF/mods.toml": f'[[mods]]\nmodId="{name}"\n'.encode(),
                   name+"/BytecodeReference.class": (_runtime.API+"/LegacyToolHooks").encode()}
        entries.update(extra or {})
        _runtime.zip_bytes(src, entries)
        return src

    def test_disjoint_consumers_embed_the_same_pinned_binary(self):
        native = self.native_runtime()
        produced = []
        for name in ("tool_alpha", "tool_beta"):
            out = self.work / (name+"-assembled.jar")
            _runtime.package(Namespace(consumer=self.packaged_input(name), runtime=native, output=out, mod_id=name))
            with zipfile.ZipFile(out) as jar:
                self.assertFalse(any(n.startswith(_runtime.API+"/") for n in jar.namelist()))
                meta = json.loads(jar.read(_runtime.METADATA))
                self.assertEqual(meta["jars"][0]["version"]["range"], "[0.1.0]")
                produced.append(jar.read(_runtime.NESTED))
        self.assertEqual(produced, [native.read_bytes(), native.read_bytes()])

    def test_signed_and_occupied_runtime_paths_do_not_write(self):
        runtime = self.native_runtime()
        for n, extra in (("signed_tool", {"META-INF/DUMMY.SF": b"signed"}),
                         ("occupied_tool", {_runtime.API+"/LegacyToolHooks.class": b"conflict"})):
            out = self.work / (n+"-never.jar")
            with self.assertRaises(ValueError):
                _runtime.package(Namespace(consumer=self.packaged_input(n, extra), runtime=runtime, output=out, mod_id=n))
            self.assertFalse(out.exists())


if __name__ == "__main__":
    main()
