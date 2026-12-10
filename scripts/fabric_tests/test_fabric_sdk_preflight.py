"""Focused CLI tests; marker fixtures are not publisher evidence."""
from hashlib import sha256
import json
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
PREFLIGHT = SCRIPTS / "fabric_sdk_preflight.py"
PLUGIN = "net.fabricmc.fabric-loom-remap"
MARKER = PLUGIN + ".gradle.plugin"


class FabricSdkPreflightTests(unittest.TestCase):
    def setUp(self):
        self.temporary = TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.directory = Path(self.temporary.name)
        self.lock = self.directory / "sdk.json"
        self.archive = self.directory / "synthetic-archive.zip"
        self.archive.write_bytes(b"synthetic hash input, not a Gradle ZIP")
        self.marker = self.directory / "synthetic-marker.pom"
        self.with_h1()

    def with_h1(self, **changes):
        h1 = {"loader": "0.16.14", "loom": "1.14.4", "gradle": "9.2.1",
              "gradle_sha256": sha256(self.archive.read_bytes()).hexdigest(),
              "wrapper_jar_sha256": "0" * 64}
        self.lock.write_text(json.dumps({"schema": 1, "targets": {
            "1.21.1": {**h1, **changes},
            "26.1.2": {**h1, "loom": "1.15.5", "gradle": "9.4.0"},
        }}))
        return h1

    def run_cli(self, *args):
        return subprocess.run([sys.executable, "-B", str(PREFLIGHT), "--lock", str(self.lock), *map(str, args)],
                              capture_output=True, text=True, timeout=5)

    def marker_args(self, *, group=PLUGIN, artifact=MARKER, impl="1.14.4", prefix=""):
        self.marker.write_text(prefix + f"""<project xmlns="http://maven.apache.org/POM/4.0.0">
<modelVersion>4.0.0</modelVersion><groupId>{group}</groupId>
<artifactId>{artifact}</artifactId><version>1.14.4</version><packaging>pom</packaging>
<dependencies><dependency><groupId>net.fabricmc</groupId><artifactId>fabric-loom</artifactId>
<version>{impl}</version></dependency></dependencies></project>""")
        return ("--marker-pom", self.marker, "--trusted-marker-sha256", sha256(self.marker.read_bytes()).hexdigest())

    def test_modern_profile_declares_no_build_or_dependency_resolution(self):
        run = self.run_cli()
        self.assertEqual(run.returncode, 0, run.stderr)
        v = json.loads(run.stdout)
        self.assertEqual(v["required_plugin"], PLUGIN)
        self.assertEqual(v["inputs"]["loom_marker"]["coordinate"], f"{PLUGIN}:{MARKER}:1.14.4")
        self.assertEqual(v["inputs"]["loom_implementation"]["coordinate"], "net.fabricmc:fabric-loom:1.14.4")
        self.assertTrue(all(x["state"] == "NOT_CHECKED" for x in v["inputs"].values()))
        self.assertEqual((v["resolution"], v["compilation"], v["strict"]), ("NOT_RUN", "NOT_RUN", "NOT_VERIFIED"))

    def test_refuses_bad_profiles_without_changing_original_lock_parser(self):
        from fabric.route import pin_lock
        for overrides, label in [({"gradle":"8.14.4"}, "Gradle 9.2+"),
                                 ({"gradle":"9.1.0"}, "Gradle 9.2+"),
                                 ({"loom":"1.8.13"}, "modern remap plugin"),
                                 ({"loom":"1.15.5"}, "generic H1 preflight covers"),
                                 ({"gradle":"9.2"}, "three-part")]:
            with self.subTest(overrides=overrides):
                self.with_h1(**overrides)
                before=self.lock.read_bytes()
                pin_lock(before)
                run=self.run_cli()
                self.assertEqual(run.returncode, 2)
                self.assertEqual(run.stdout, "")
                self.assertIn(label, run.stderr)
                self.assertEqual(self.lock.read_bytes(), before)

    def test_file_digests_and_marker_coordinate_are_independent_checks(self):
        run=self.run_cli("--gradle-zip", self.archive, *self.marker_args())
        self.assertEqual(run.returncode, 0, run.stderr)
        v=json.loads(run.stdout)
        self.assertEqual(v["inputs"]["gradle_binary_zip"]["state"], "MATCHES_LOCK")
        self.assertEqual(v["inputs"]["loom_marker"]["state"], "MATCHES_EXTERNAL_PIN_AND_COORDINATE")
        self.assertEqual(v["inputs"]["loom_implementation"]["state"], "NOT_CHECKED")
        self.assertEqual(v["compilation"], "NOT_RUN")
        self.archive.write_bytes(self.archive.read_bytes()+b"!")
        fail=self.run_cli("--gradle-zip", self.archive)
        self.assertEqual(fail.returncode, 2)
        self.assertIn("SHA-256 mismatch", fail.stderr)

    def test_literal_exact_modern_marker_or_refuse(self):
        for args, label in [
            (("missing-pin",), "together"),
            (("bad-pin",), "SHA-256 mismatch"),
            (("old",), "wrong Fabric H1 marker coordinates"),
            (("wrong-version",), "exact Loom implementation"),
            (("xml-entity",), "must not contain declarations"),
        ]:
            with self.subTest(case=args[0]):
                if args[0]=="missing-pin": case=self.marker_args()[:2]
                elif args[0]=="bad-pin": case=(*self.marker_args()[:-1], "1"*64)
                elif args[0]=="old": case=self.marker_args(group="fabric-loom",artifact="fabric-loom.gradle.plugin")
                elif args[0]=="wrong-version": case=self.marker_args(impl="1.8.13")
                else: case=self.marker_args(prefix="<!DOCTYPE project []>")
                run=self.run_cli(*case)
                self.assertEqual(run.returncode, 2, run.stderr)
                self.assertEqual(run.stdout, "")
                self.assertIn(label, run.stderr)


if __name__ == "__main__":
    unittest.main()
