import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import component_distribution as distribution
import components
import zip_sdk as sdk


class PublicSdkTests(unittest.TestCase):
    def test_routes_are_owned_and_all_public_inputs_are_packaged(self):
        catalog = components.load(ROOT)
        paths = distribution.sdk_files(catalog)
        self.assertTrue(all((ROOT / s).is_file() for s in paths))
        for route, edge in catalog.routes.items():
            required = any(catalog.packs[k].get("requiresSdkPair") for k in edge["rulePacks"])
            args = ["port", "--experimental", "--src", str(ROOT),
                    "--from", edge["from"], "--to", edge["to"]]
            self.assertEqual(sdk.requested(args, []), [route] if required else [])
            self.assertEqual(sdk.requested(["analyze", *args[1:]], []), [route] if required else [])
            self.assertEqual(sdk.requested([*args, "--sdk-lock", "explicit.json"], []), [])
            self.assertEqual(sdk.requested([*args, "--sdk-lock=missing.json"], []), [])
            self.assertEqual(sdk.requested([*args, "--help"], []), [])
        with self.assertRaisesRegex(ValueError, "ZIP SDK recipe"):
            with patch.dict(sdk.JDKS, {"test-new-route":(17,)}):
                distribution.sdk_files(catalog)

    def test_no_crossing_steps_or_rewriting_invalid_plans(self):
        args = ["port", "--experimental", "--src", str(ROOT),
                "--from", "fabric@1.20.1", "--to", "fabric@26.1.2"]
        self.assertEqual(sdk.requested(args, []), [])
        keys = ["fabric-1.20.1-to-fabric-1.21.1", "fabric-1.21.1-to-fabric-26.1.2"]
        plan = dict(hops=[{},{}], requiredSdkLockKeys=keys, refusals=[dict(code="MISSING_SDK_LOCK_MAP")])
        with patch.object(sdk.subprocess, "run") as run:
            run.return_value.stdout = json.dumps(plan)
            self.assertEqual(sdk.requested(["compose", *args[1:]], []), keys)
            self.assertEqual(sdk.requested(["compose", *args[1:], "--plan-json"], []), [])
            plan["refusals"].append(dict(code="SOURCE_INSPECTION_CONFLICT"))
            run.return_value.stdout = json.dumps(plan)
            self.assertEqual(sdk.requested(["compose", *args[1:]], []), [])

    @staticmethod
    def example(route, work):
        obj = dict(schema="modporter.sdk-pair.v1", route=route,
                   sourceClasspath=[], targetClasspath=[])
        for part in ["source", "target"]:
            jar = work / (part + ".jar")
            with zipfile.ZipFile(jar, "w") as z:
                z.writestr("example", part)
            obj[part] = {"path":jar.name, "sha256":sdk.digest(jar)}
        lock = work / "sdk.json"
        lock.write_text(json.dumps(obj), encoding="utf8")
        return lock

    def test_first_use_reuse_and_modified_cache(self):
        route = "forge-1.16.5-to-forge-1.18.2"
        with tempfile.TemporaryDirectory() as temp, patch.object(sdk, "prepare", side_effect=self.example) as prepare:
            cache = Path(temp).resolve() / "empty cache"
            with self.assertRaisesRegex(ValueError, "online first"):
                sdk.cached_pair(route, True, cache, "first")
            self.assertFalse(cache.exists())
            lock = sdk.cached_pair(route, False, cache, "first")
            self.assertEqual(sdk.cached_pair(route, True, cache, "first"), lock)
            self.assertEqual(sdk.cached_pair(route, False, cache, "first"), lock)
            self.assertEqual(prepare.call_count, 1)
            with zipfile.ZipFile(lock.parent / "target.jar", "a") as z:
                z.writestr("extra", "changed")
            with self.assertRaisesRegex(ValueError, "checksum"):
                sdk.cached_pair(route, False, cache, "first")
            self.assertEqual(prepare.call_count, 1)

    def test_wrong_route_and_paths_fail_before_output(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            route = next(iter(sdk.JDKS))
            path = self.example(route, root)
            with self.assertRaisesRegex(ValueError, "does not match"):
                sdk.validate(path, "different")
            data = json.loads(path.read_bytes())
            data["source"]["path"] = "../escaped.jar"
            path.write_text(json.dumps(data))
            with self.assertRaisesRegex(ValueError, "Unsafe"):
                sdk.validate(path, route)
            with patch.dict(os.environ, MODPORTER_SDK_CACHE=str(root / "inside")):
                with self.assertRaisesRegex(ValueError, "outside"):
                    sdk.requested(["port", "--src", str(root), "--experimental", "--from=forge@1.16.5",
                                   "--to=forge@1.18.2"], [])
                self.assertFalse((root / "inside").exists())

    def test_creator_failure_leaves_no_cache(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(sdk, "prepare", side_effect=ValueError("setup failed")):
            cache = Path(temp).resolve()
            with self.assertRaisesRegex(ValueError, "setup failed"):
                sdk.cached_pair(next(iter(sdk.JDKS)), False, cache, "first")
            self.assertEqual(list(cache.iterdir()), [])
