import copy
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import components
import release_scope as rs


class ComponentTest(unittest.TestCase):
    def setUp(self):
        self.catalog = components.load(ROOT)

    def select(self, path, catalog=None):
        catalog = catalog or self.catalog
        with patch.object(rs, "git", return_value=path):
            return rs.select("a"*40, "b"*40, catalog=catalog, previous=catalog)

    def test_packaged_validation_is_production(self):
        path = "backends/neoforge-1.21.1-to-neoforge-26.1.2/validation/scripts/"
        self.assertEqual(self.select(path + "runtime_process_inventory.ps1"), [list(rs.NEXT)])
        self.assertEqual(self.select(path + "test.ps1"), [])

    def test_shared_folder_covers_every_owner(self):
        specs = copy.deepcopy(dict(self.catalog.modules.values()))
        directory, c = next((d, c) for d, c in specs.items() if c["module"] == "backend-forge-189")
        name = c["routes"][0]["id"]
        c["routes"].append(dict(c["routes"][0], id="another", rulePacks=["new"], **{"from":"forge@1.7.10"}))
        c["packs"].append(dict(c["packs"][0], id="new", **{"from":"forge@1.7.10"}))
        c["providers"]["new"] = "org.example.OtherProvider"
        c["smoke"]["another"] = dict(adapter="component", runner="check.py")
        catalog = components.Catalog(specs)
        self.assertEqual(self.select(directory + "/src/main/java/OtherProvider.java", catalog),
                         [list(rs.FORGE1122), ["forge@1.7.10","forge@1.12.2"]])
        self.assertIn(name, catalog.routes)

    def test_upstream_first_and_no_duplicate(self):
        self.assertEqual(self.catalog.closure(["neoforge-1.21.1-to-neoforge-26.1.2",
                                               "forge-1.20.1-to-neoforge-1.21.1"]),
                         ["forge-1.20.1-to-neoforge-1.21.1", "neoforge-1.21.1-to-neoforge-26.1.2"])

    def test_conflicts_or_missing_coverage_stop_registration(self):
        for section in ["providers", "smoke"]:
            specs = copy.deepcopy(dict(self.catalog.modules.values()))
            specs["backends/forge-1.8.9-to-forge-1.12.2"][section].clear()
            with self.assertRaises(ValueError):
                components.Catalog(specs)
        specs = copy.deepcopy(dict(self.catalog.modules.values()))
        specs["backends/neoforge-1.21.1-to-neoforge-26.1.2"]["profiles"][0]["javaRelease"] = 42
        with self.assertRaises(ValueError):
            components.Catalog(specs)

    def test_route_plan_distinguishes_code_tests_and_validation(self):
        from check_components import plan
        folder = "backends/forge-1.8.9-to-forge-1.12.2/"
        prod = plan([folder + "src/main/kotlin/API.kt"], self.catalog)
        self.assertEqual(prod["tasks"], [":backend-forge-189:test"])
        self.assertEqual(prod["routes"], ["forge-1.8.9-to-forge-1.12.2"])
        self.assertFalse(prod["full"])
        tests = plan([folder + "src/test/kotlin/ApiTest.kt"], self.catalog)
        self.assertEqual(tests["routes"], [])
        validation = plan([folder + "validation/observe.py"], self.catalog)
        self.assertEqual(validation["revalidate"], prod["routes"])
        self.assertFalse(validation["tasks"])
        self.assertTrue(plan(["engine/src/main/example.kt"], self.catalog)["full"])

    def test_shared_templates_only_select_consumers(self):
        from check_components import plan
        affected = plan(["shared/compat/src/main/Template.kt"], self.catalog)
        self.assertEqual(affected["modules"], ["backend-forge-1201", "backend-neoforge-2612"])
        self.assertEqual(len(affected["routes"]), 2)
        self.assertFalse(affected["full"])

    def test_single_backend_test_edit_is_filtered_to_its_class(self):
        from check_components import plan
        path = next((ROOT / "backends/forge-1.8.9-to-forge-1.12.2/src/test").rglob("Forge189To1122TypedApiPassTest.kt"))
        selected = plan([path.relative_to(ROOT).as_posix()], self.catalog)
        self.assertEqual(selected["tests"], ["*.Forge189To1122TypedApiPassTest"])
        self.assertEqual(selected["python"], [])
        self.assertEqual(selected["routes"], [])

    def test_new_backend_needs_no_host_registration(self):
        import tempfile, json
        from check_components import plan
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            folder = root / "backends" / "demo"
            folder.mkdir(parents=True)
            source, target = "forge@1.20.1", "forge@1.12.2"
            edge = dict(id="demo", status="EXPERIMENTAL", validationProfile="fixture", rulePacks=["demo"],
                        **{"from": source, "to": target})
            row = dict(module="backend-demo", api=1, version="1.0.0", routes=[edge],
                       profiles=[self.catalog.profiles[source], self.catalog.profiles[target]],
                       packs=[dict(id="demo", revision=1, **{"from":source, "to":target})],
                       providers={"demo":"org.example.DemoProvider"},
                       smoke={"demo":{"adapter":"component", "runner":"verify.py"}})
            (folder / "component.json").write_text(json.dumps(row))
            (folder / "verify.py").write_text("# fixture")
            catalog = components.load(root)
            self.assertIn((source, target), catalog.custom_runners(root))
            selected = plan(["backends/demo/component.json"], catalog)
            self.assertEqual(selected["modules"], ["backend-demo"])
            self.assertEqual(selected["routes"], ["demo"])
            self.assertIn(":backend-demo:test", selected["tasks"])
            self.assertIn(":componentZip", selected["tasks"])

    def test_zip_auto_sdk_route_notes_reject_mandatory_sdk_lock(self):
        import component_distribution as distribution
        import zip_sdk

        distribution.validate_sdk_route_notes(self.catalog)
        specs = copy.deepcopy(dict(self.catalog.modules.values()))
        route_dir = "backends/forge-1.16.5-to-forge-1.18.2"
        specs[route_dir]["routes"][0]["note"] = (
            "Use --experimental and --sdk-lock with named 1.16.5 and 1.18.2 Forge development SDKs."
        )
        mutated = components.Catalog(specs)
        with self.assertRaisesRegex(ValueError, "forge-1.16.5-to-forge-1.18.2"):
            distribution.validate_sdk_route_notes(mutated)

        future_route = "neoforge-26.2-to-neoforge-26.1.2"
        specs_future = copy.deepcopy(dict(self.catalog.modules.values()))
        specs_future[f"backends/{future_route}"]["routes"][0]["note"] = (
            "Use --experimental and --sdk-lock with named NeoForge 26.2 SDKs."
        )
        future_catalog = components.Catalog(specs_future)
        with patch.dict(zip_sdk.JDKS, {future_route: (25,)}):
            with self.assertRaisesRegex(ValueError, future_route):
                distribution.validate_sdk_route_notes(future_catalog)
