import base64
import copy
import io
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


    def test_fabric_mapping_survives_publication_and_is_verified_on_reuse(self):
        from hashlib import sha256
        content = b"mock mappings"
        relative = Path("jars/mojang-client-mappings-1.21.1.txt")
        for route in ["fabric-1.21.1-to-neoforge-1.21.1","fabric-1.21.1-to-fabric-26.1.2"]:
            files = sdk.mapping_files(route)
            self.assertEqual(files[relative],"140c47931cccc8fc9e4c22d7603e2d714d1a953a146f51ea7397d95c955536ec")

            def prepare(key, work):
                lock = self.example(key, work)
                (work / relative.parent).mkdir()
                (work / relative).write_bytes(content)
                return lock

            for change in ("missing", "changed"):
                with tempfile.TemporaryDirectory() as temp, patch.object(sdk,"prepare",side_effect=prepare) as build, \
                        patch.object(sdk,"mapping_files",return_value={relative:sha256(content).hexdigest()}):
                    cache = Path(temp).resolve()
                    lock = sdk.cached_pair(route,False,cache,"test")
                    target = lock.parent / relative
                    self.assertEqual(target.read_bytes(),content)
                    self.assertEqual(sdk.cached_pair(route,True,cache,"test"),lock)
                    if change == "missing":
                        target.unlink()
                    else:
                        target.write_bytes(b"wrong")
                    with self.assertRaisesRegex(ValueError,"SDK mapping"):
                        sdk.cached_pair(route,True,cache,"test")
                    self.assertEqual(build.call_count,1)
    def test_missing_fabric_mapping_never_commits_an_incomplete_cache(self):
        with tempfile.TemporaryDirectory() as d, patch.object(sdk, "prepare", side_effect=self.example):
            cache = Path(d).resolve()
            with self.assertRaisesRegex(ValueError, "SDK mapping"):
                sdk.cached_pair("fabric-1.21.1-to-neoforge-1.21.1",False,cache,"test")
            self.assertEqual(list(cache.iterdir()), [])

    def test_zip_sdk_route_notes_forbid_mandatory_sdk_lock_prompts(self):
        catalog = components.load(ROOT)
        distribution.validate_sdk_route_notes(catalog)
        for route in sorted(sdk.JDKS):
            note = catalog.routes[route].get("note") or ""
            self.assertIn("--experimental", note, route)
            self.assertNotIn("Use --experimental and --sdk-lock", note, route)
            self.assertIn("optional", note.lower(), route)

        legacy_counterexamples = [
            "Use --experimental and --sdk-lock with named 1.20.1 and 1.21.1 Yarn Fabric development SDKs.",
            "Use --experimental and --sdk-lock with named 1.21.1 (Yarn or Official) and unobfuscated 26.1.2 Fabric SDKs.",
            "Use --experimental and --sdk-lock with named Fabric 1.21.1 (Yarn or Official) and NeoForge 1.21.1 (Mojang) SDKs.",
            "Use --experimental and --sdk-lock with named Forge 1.12.2 and 1.16.5 development SDKs and classpaths.",
            "Use --experimental and --sdk-lock with named 1.16.5 and 1.18.2 Forge development SDKs.",
            "Use --experimental and --sdk-lock with named 1.18.2 and 1.19.2 Forge development SDKs.",
            "Use --experimental and --sdk-lock with named 1.19.2 and 1.20.1 Forge development SDKs.",
            "Use --experimental and --sdk-lock with named 1.20.1 and 1.19.2 Forge development SDKs.",
            "Use --experimental and --sdk-lock with named development SDKs and the source and target classpaths.",
            "Use --experimental and --sdk-lock with named 1.8.9 and 1.12.2 Forge development SDKs.",
            "Requires --experimental and --sdk-lock with local SDKs.",
            "Pass --sdk-lock with named development SDKs.",
            "--experimental and --sdk-lock are required.",
            "Must provide --sdk-lock-map for this route.",
            "Requires --experimental. Runs with --sdk-lock for development SDKs.",
        ]
        sample_route = next(iter(sdk.JDKS))
        for bad_note in legacy_counterexamples:
            mutated = copy.deepcopy(catalog)
            mutated.routes[sample_route]["note"] = bad_note
            with self.assertRaisesRegex(ValueError, "--sdk-lock", msg=bad_note):
                distribution.validate_sdk_route_notes(mutated)

        # Future newly onboarded route registered in zip_sdk.JDKS must also be checked.
        future_route = "neoforge-26.2-to-neoforge-26.1.2"
        with patch.dict(sdk.JDKS, {future_route: (25,)}):
            bad_future = copy.deepcopy(catalog)
            bad_future.routes[future_route]["note"] = "Use --experimental and --sdk-lock with NeoForge 26.2 SDKs."
            with self.assertRaisesRegex(ValueError, future_route):
                distribution.validate_sdk_route_notes(bad_future)

            good_future = copy.deepcopy(catalog)
            good_future.routes[future_route]["note"] = (
                "Requires --experimental. The component ZIP prepares the NeoForge 26.2 SDKs automatically; "
                "custom --sdk-lock is optional."
            )
            distribution.validate_sdk_route_notes(good_future)

    @staticmethod
    def mapping_properties(route, kind, filename):
        path, = (ROOT / "backends" / route / "src" / kind / "resources").rglob(filename)
        return dict(line.split("=", 1) for line in path.read_text().splitlines()
                    if line and not line.startswith("#"))

    def test_cross_loader_recipes_and_namespaces(self):
        import cross_loader_sdk as cross

        def synthetic(route, work, mapping):
            for name, content in tables.items():
                (work / name).write_bytes(base64.b64decode(content))
            lock = self.example(route, work)
            data = json.loads(lock.read_bytes())
            for side, platform in zip(("source", "target"), route.split("-to-")):
                namespace = mapping if platform.startswith("fabric-") else "official"
                jar = work / data[side]["path"]
                with zipfile.ZipFile(jar, "a") as archive:
                    archive.writestr(cross.MARKERS[namespace], b"fixture")
                data[side]["sha256"] = sdk.digest(jar)
            lock.write_text(json.dumps(data))
            return lock

        for route in sdk.JDKS.keys() & sdk.CROSS_LOADER:
            self.assertEqual(sdk.JDKS[route], (17,))
            recipe = sdk.module(ROOT / "backends" / route / "validation/prepare_sdk.py")
            self.assertEqual(recipe.ROUTE, route)
            tables = self.mapping_properties(route, "test", "fixture-tables.properties")
            production = self.mapping_properties(route, "main", "mapping-pins.properties")
            fixture = self.mapping_properties(route, "test", "mapping-pins.properties")
            version = route.split("-")[1]
            pins = {}
            for namespace in ("official", "yarn", "intermediary"):
                name, algorithm, digest = cross.proof_pin(version, namespace)
                self.assertEqual(production[namespace + ".file"], name)
                self.assertEqual(production[namespace + ".digest"], digest)
                self.assertEqual(fixture[namespace + ".file"], name)
                self.assertNotEqual(fixture[namespace + ".digest"], digest)
                pins[namespace] = (name, algorithm, fixture[namespace + ".digest"])

            with tempfile.TemporaryDirectory() as temp, patch.object(sdk, "prepare", side_effect=synthetic) as build, \
                    patch.object(cross, "proof_pin", side_effect=lambda v, ns: pins[ns]):
                cache = Path(temp).resolve()
                yarn = sdk.cached_pair(route, False, cache, "pin", "yarn")
                self.assertEqual(yarn, sdk.cached_pair(route, True, cache, "pin", "yarn"))
                proof = yarn.parent / "client.txt"
                self.assertEqual(sdk.validate(yarn, route, "yarn")[Path("client.txt")], sdk.digest(proof))
                original = proof.read_bytes()
                proof.unlink()
                with self.assertRaisesRegex(ValueError, "Missing or indirect mapping namespace proof"):
                    sdk.cached_pair(route, True, cache, "pin", "yarn")
                proof.write_bytes(b"wrong build")
                with self.assertRaisesRegex(ValueError, "Changed mapping namespace proof"):
                    sdk.cached_pair(route, True, cache, "pin", "yarn")
                proof.write_bytes(original)
                if route in sdk.CROSS_LOADER_FABRIC_ROUTES:
                    with self.assertRaisesRegex(ValueError, "online first"):
                        sdk.cached_pair(route, True, cache, "pin", "official")
                    official = sdk.cached_pair(route, False, cache, "pin", "official")
                    self.assertNotEqual(official, yarn)
                    with self.assertRaisesRegex(ValueError, "namespace"):
                        sdk.validate(official, route, "yarn")
                    self.assertEqual(build.call_count, 2)
                else:
                    with self.assertRaisesRegex(ValueError, "Yarn"):
                        sdk.cached_pair(route, False, cache, "pin", "official")
                    self.assertEqual(build.call_count, 1)

                # A valid re-hashed archive with an unreviewed foreign class must still fail.
                data = json.loads(yarn.read_bytes())
                side = "source" if route in sdk.CROSS_LOADER_FABRIC_ROUTES else "target"
                jar = yarn.parent / data[side]["path"]
                with zipfile.ZipFile(jar, "a") as archive:
                    archive.writestr("net/minecraft/world/item/CreativeModeTab.class", b"mixed")
                data[side]["sha256"] = sdk.digest(jar)
                yarn.write_text(json.dumps(data))
                with self.assertRaisesRegex(ValueError, "namespace class"):
                    sdk.validate(yarn, route, "yarn")
                (yarn.parent / pins["yarn"][0]).write_bytes(b"wrong build")
                with self.assertRaisesRegex(ValueError, "Changed mapping namespace proof"):
                    sdk.validate(yarn, route, "yarn")

    def test_yarn_stages_and_verifies_only_unchanged_mojang_names(self):
        import cross_loader_sdk as cross

        route = "forge-1.18.2-to-fabric-1.18.2"
        tables = self.mapping_properties(route, "test", "fixture-tables.properties")
        pins = self.mapping_properties(route, "test", "mapping-pins.properties")
        client = io.BytesIO(base64.b64decode(tables["client.txt"]))
        tiny_pins = {pins[key + ".file"]: pins[key + ".digest"] for key in ("yarn", "intermediary")}
        event = "net/minecraft/util/profiling/jfr/event/WorldLoadFinishedEvent.class"
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            modules = root / "caches/modules-2/files-2.1"
            modules.mkdir(parents=True)
            for name in tiny_pins:
                (modules / name).write_bytes(base64.b64decode(tables[name]))
            old = self.example(route, root)
            pair = json.loads(old.read_bytes())
            with zipfile.ZipFile(root / "source.jar", "a") as jar:
                jar.writestr(cross.MARKERS["official"], b"forge")
            pair["source"]["sha256"] = sdk.digest(root / "source.jar")
            with zipfile.ZipFile(root / "target.jar", "a") as jar:
                jar.writestr(cross.MARKERS["yarn"], b"fabric")
                jar.writestr(event, b"unchanged")
            output = root / "output"
            with patch.dict(cross.PINS, tiny_pins), patch.dict(cross.OFFICIAL, {"1.18.2": pins["official.digest"]}), \
                    patch.object(cross.forge, "bootstrap_sdks", return_value=old), \
                    patch.object(cross.forge, "verify_sdk_lock", return_value=pair), \
                    patch.object(cross, "loom", return_value=(root / "target.jar", [])), \
                    patch.object(cross.urllib.request, "urlopen", return_value=client):
                cross.prepare(route, output, ROOT, gradle_home=root, jdk17_home=root, mappings="yarn")
                lock = output / "sdk.json"
                sdk.validate(lock, route, "yarn")
                data = json.loads(lock.read_bytes())
                target = output / data["target"]["path"]
                clean = target.read_bytes()
                for entry in ("net/minecraft/world/item/Item.class", "net/minecraft/fake/Unverified.class",
                              "net/minecraft/example/Renamed.class"):
                    with self.subTest(entry=entry):
                        target.write_bytes(clean)
                        with zipfile.ZipFile(target, "a") as jar:
                            jar.writestr(entry, b"foreign")
                        data["target"]["sha256"] = sdk.digest(target)
                        lock.write_text(json.dumps(data))
                        with self.assertRaises(ValueError) as failure:
                            sdk.validate(lock, route, "yarn")
                        self.assertEqual(str(failure.exception), f"Unverified mapping namespace class: {entry}")

    def test_cross_loader_mapping_selection_requires_proof(self):
        import cross_loader_sdk as cross
        for route in sdk.CROSS_LOADER_FABRIC_ROUTES:
            with tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                args = ["port", "--src", str(root)]
                props, build = root / "gradle.properties", root / "build.gradle"
                props.write_text("")
                build.write_text("mappings loom.officialMojangMappings()")
                self.assertEqual(sdk.source_mappings(route, args), "official")
                build.write_text('mappings "net.fabricmc:yarn:${project.yarn_mappings}:v2"')
                with self.assertRaises(ValueError):
                    sdk.source_mappings(route, args)
                declaration = "yarn_mappings=" + cross.YARN[route.split("-")[1]]
                props.write_text(declaration)
                self.assertEqual(sdk.source_mappings(route, args), "yarn")
                for invalid in [declaration + "0", declaration + "\n" + declaration]:
                    props.write_text(invalid)
                    with self.assertRaises(ValueError):
                        sdk.source_mappings(route, args)

    def test_fabric_1182_route_manifest_and_generated_note_reject_legacy_prompt(self):
        route = "fabric-1.18.2-to-fabric-1.19.2"
        catalog = components.load(ROOT)
        self.assertEqual(sdk.JDKS.get(route), (17,))
        self.assertIn(route, catalog.routes)

        manifest_path = ROOT / "backends" / route / "component.json"
        manifest = json.loads(manifest_path.read_bytes())
        manifest_note = manifest["routes"][0]["note"]
        self.assertEqual(catalog.routes[route]["note"], manifest_note)

        # Verify generated CLI route registry (routes/migrations.json) carries the exact manifest note.
        with tempfile.TemporaryDirectory() as tmp_out:
            gen_dir = Path(tmp_out)
            old_cwd = os.getcwd()
            try:
                os.chdir(ROOT)
                components.generate(gen_dir)
            finally:
                os.chdir(old_cwd)
            generated_routes = json.loads((gen_dir / "routes" / "migrations.json").read_bytes())
            gen_edge = next(r for r in generated_routes if r["id"] == route)
            self.assertEqual(gen_edge["note"], manifest_note)

        for required_token in (
            "--experimental",
            "automatically",
            "Java 21",
            "Python 3.11+",
            "JDK 17",
            "--offline",
            "optional",
        ):
            self.assertIn(required_token, manifest_note, f"Missing {required_token!r} in {route} note")
        self.assertNotIn("Use --experimental and --sdk-lock", manifest_note)
        distribution.validate_sdk_route_notes(catalog)

        # Auto-SDK activates without --sdk-lock, while explicit custom --sdk-lock stays strictly passed through.
        base_args = ["port", "--experimental", "--src", str(ROOT), "--from", "fabric@1.18.2", "--to", "fabric@1.19.2"]
        self.assertEqual(sdk.requested(base_args, []), [route])
        self.assertEqual(sdk.requested([*base_args, "--sdk-lock", "custom.json"], []), [])

        # Reject the old prompt even if someone restores it in the source manifest.
        mutated = copy.deepcopy(catalog)
        mutated.routes[route]["note"] = (
            "Use --experimental and --sdk-lock with named 1.18.2 and 1.19.2 Yarn Fabric development SDKs."
        )
        with self.assertRaisesRegex(ValueError, route):
            distribution.validate_sdk_route_notes(mutated)
