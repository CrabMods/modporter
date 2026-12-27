"""In-memory packaging controls. No JVM, builds, downloads or fixture artifacts."""
import io
import unittest
import zipfile

from smoke_runner import _verify_payload


class PayloadTest(unittest.TestCase):
    identity = ("example-1.jar", "demo/Example.class", "example", "1")
    loader = "META-INF/mods.toml"
    descriptor = (
        'modLoader="javafml"\nloaderVersion="[40,)"\n[[mods]]\nmodId="example"\nversion="1"\n'
        '[[dependencies.example]]\nmodId="minecraft"\nmandatory=true\nversionRange="[1.18.2,1.19)"\n'
        '[[dependencies.example]]\nmodId="forge"\nmandatory=true\nversionRange="[40,)"\n'
    )
    # Only a byte-level contract probe, not a loadable or JVM-verified class.
    entry = b"\xca\xfe\xba\xbe demo/Example Lnet/minecraftforge/fml/common/Mod; example"

    def verify(self, contents, name=None):
        stream = io.BytesIO()
        stream.name = name or self.identity[0]
        with zipfile.ZipFile(stream, "w") as archive:
            for path, data in contents.items():
                archive.writestr(path, data)
        with zipfile.ZipFile(stream) as archive:
            _verify_payload(archive, self.identity)

    def test_valid_fixture_and_negative_controls(self):
        good = {self.loader: self.descriptor, self.identity[1]: self.entry}
        self.verify(good)
        bad = [{}, {self.loader: self.descriptor}, {self.identity[1]: self.entry},
               {**good, self.identity[1]: b""},
               {**good, self.loader: self.descriptor.replace("[40,)", "[43,)")},
               {**good, self.loader: self.descriptor.replace("example", "different")},
               {**good, self.loader: self.descriptor.replace("1.18.2", "1.19.2")}]
        for stale in ("fabric.mod.json", "quilt.mod.json", "META-INF/neoforge.mods.toml", "mcmod.info"):
            bad.append({**good, stale: "{}"})
        for i, contents in enumerate(bad):
            with self.subTest(case=i), self.assertRaises(RuntimeError):
                self.verify(contents)
        with self.assertRaises(RuntimeError):
            self.verify(good, "example-2.jar")


if __name__ == "__main__":
    unittest.main()
