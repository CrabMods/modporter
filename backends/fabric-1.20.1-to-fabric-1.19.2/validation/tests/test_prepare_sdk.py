"""Offline pair construction with synthetic downloads and Loom exports."""
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import prepare_sdk as sdk


class YarnLockTests(unittest.TestCase):
    def test_pair_binds_each_loom_export_to_its_own_verified_yarn(self):
        def download(url, dest, digest):
            dest.write_bytes(url.encode())
            return dest

        def export(**kwargs):
            jar = kwargs["out_jar"]
            jar.write_bytes(kwargs["mc_version"].encode())
            return jar

        with tempfile.TemporaryDirectory() as work, \
                patch.object(sdk, "_download_verified", side_effect=download), \
                patch.object(sdk, "_export_loom_mc_jar", side_effect=export) as loom, \
                patch.object(sdk, "PINNED_MOJANG_CLIENTS", []):
            root = Path(work)
            result = sdk.prepare_sdks(root / "sdk", root, root / "jdk", root / "gradle")
            lock = json.loads(Path(result["sdkLock"]).read_bytes())
            self.assertEqual(lock["route"], "fabric-1.20.1-to-fabric-1.19.2")
            self.assertEqual(loom.call_count, 2)
            for call, role, expected in zip(loom.call_args_list, ("source", "target"),
                                            ("1.20.1+build.10", "1.19.2+build.28")):
                self.assertEqual(call.kwargs["yarn_version"], expected)
                self.assertEqual(call.kwargs["mc_version"], expected.split("+")[0])
                name = f"yarn-{expected}-v2.jar"
                entries = [e for e in lock[role + "Classpath"] if Path(e["path"]).name.startswith("yarn-")]
                pins = [digest for side, file, url, digest in sdk.PINNED_MAVEN
                        if side == role and file == name and url.endswith("/" + name)]
                self.assertEqual(len(pins), 1)
                self.assertEqual(entries, [{"path": "jars/" + name, "sha256": pins[0]}])

    def test_invalid_cached_bytes_do_not_prove_the_mapping(self):
        with tempfile.TemporaryDirectory() as work, patch.object(sdk.urllib.request, "urlopen",
                                                                 side_effect=OSError("offline")) as fetch:
            _, name, url, digest = next(pin for pin in sdk.PINNED_MAVEN
                                        if pin[0] == "target" and pin[1].startswith("yarn-"))
            jar = Path(work) / name
            jar.write_bytes(b"wrong archive")
            with self.assertRaisesRegex(OSError, "offline"):
                sdk._download_verified(url, jar, digest)
            fetch.assert_called_once()
