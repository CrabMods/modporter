"""Unit tests verifying forge-1.18.2-to-forge-1.16.5 component declarations and reverse mapping invariants."""

from __future__ import annotations

import ast
import gzip
import importlib.util
import json
from pathlib import Path
import sys
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import components

ROUTE_ID = "forge-1.18.2-to-forge-1.16.5"
BACKEND_DIR = ROOT / "backends" / ROUTE_ID
TABLES_DIR = BACKEND_DIR / "src" / "main" / "resources" / "routes" / "forge1182to1165"


class Forge1165BackportRuleScopeTest(unittest.TestCase):
    def test_component_registered_and_profiles_match_forward_route(self):
        catalog = components.load(ROOT)
        self.assertIn(ROUTE_ID, catalog.routes)
        edge = catalog.routes[ROUTE_ID]
        self.assertEqual(edge["from"], "forge@1.18.2")
        self.assertEqual(edge["to"], "forge@1.16.5")
        self.assertEqual(edge["status"], "EXPERIMENTAL")
        self.assertTrue(catalog.packs["forge1182-forge1165"]["requiresSdkPair"])

        fwd_spec = json.loads((ROOT / "backends" / "forge-1.16.5-to-forge-1.18.2" / "component.json").read_text("utf-8"))
        bwd_spec = json.loads((BACKEND_DIR / "component.json").read_text("utf-8"))
        fwd_profiles = {p["platform"]: p for p in fwd_spec["profiles"]}
        bwd_profiles = {p["platform"]: p for p in bwd_spec["profiles"]}
        self.assertEqual(bwd_profiles["forge@1.18.2"], fwd_profiles["forge@1.18.2"])
        self.assertEqual(bwd_profiles["forge@1.16.5"], fwd_profiles["forge@1.16.5"])

    def test_reverse_tables_have_zero_duplicate_keys_and_exclude_conflicts(self):
        # Class table: unique 1.18.2 keys, no ambiguous or semantic-only targets
        cls_rows = [l.split("\t") for l in (TABLES_DIR / "class-renames.tsv").read_text("utf-8").splitlines() if l.strip()]
        cls_keys = [r[0] for r in cls_rows]
        self.assertEqual(len(cls_keys), len(set(cls_keys)), "Duplicate keys in class-renames.tsv")
        cls_map = {r[0]: r[1] for r in cls_rows}
        self.assertEqual(cls_map["net.minecraft.core.BlockPos"], "net.minecraft.util.math.BlockPos")
        self.assertEqual(cls_map["net.minecraft.world.level.Level"], "net.minecraft.world.World")
        self.assertNotIn("net.minecraft.client.gui.components.AbstractWidget", cls_map)
        self.assertNotIn("net.minecraft.server.packs.resources.ReloadableResourceManager", cls_map)
        self.assertNotIn("net.minecraft.world.level.block.entity.BlockEntityTicker", cls_map)
        self.assertNotIn("net.minecraft.tags.TagKey", cls_map)

        # Method table: 6 columns (owner, moj, arity, mcp, desc, srg), unique (owner, moj, desc), conflict excluded
        with gzip.open(TABLES_DIR / "method-renames.tsv.gz", "rt", encoding="utf-8") as f:
            m_rows = [l.rstrip("\n").split("\t") for l in f if l.strip()]
        self.assertTrue(all(len(r) == 6 for r in m_rows), "Expected 6 columns in method-renames.tsv.gz")
        self.assertEqual(
            [r[1:] for r in m_rows if r[5] == "func_148195_a"],
            [["updateOnlineServers", "1", "updateOnlineServers",
              "(Lnet/minecraft/client/multiplayer/ServerList;)V", "func_148195_a"]],
        )
        m_keys = [(r[0], r[1], r[4]) for r in m_rows]
        self.assertEqual(len(m_keys), len(set(m_keys)), "Duplicate keys in method-renames.tsv.gz")
        self.assertNotIn(
            (
                "net.minecraft.world.level.pathfinder.FlyNodeEvaluator",
                "getBlockPathType",
                "(Lnet/minecraft/world/level/BlockGetter;III)Lnet/minecraft/world/level/pathfinder/BlockPathTypes;",
            ),
            set(m_keys),
        )

        # Exclusion ledger records every omitted conflict
        excl_rows = [l.split("\t") for l in (TABLES_DIR / "ambiguous-exclusions.tsv").read_text("utf-8").splitlines() if l.strip()]
        excl_symbols = {r[1] for r in excl_rows}
        self.assertIn("net.minecraft.client.gui.components.AbstractWidget", excl_symbols)
        self.assertIn("net.minecraft.server.packs.resources.ReloadableResourceManager", excl_symbols)
        self.assertIn("net.minecraft.world.level.block.entity.BlockEntityTicker", excl_symbols)
        self.assertIn("net.minecraft.tags.TagKey", excl_symbols)

        # Reverse SRG table: unique (owner, srg1182) for fields and (owner, srg1182, desc) for methods
        with gzip.open(TABLES_DIR / "srg-1182-to-1165.tsv.gz", "rt", encoding="utf-8") as f:
            srg_rows = [l.rstrip("\n").split("\t") for l in f if l.strip()]
        f_srg_keys = [(r[2], r[1]) for r in srg_rows if r[0] == "F"]
        m_srg_keys = [(r[2], r[1], r[4]) for r in srg_rows if r[0] == "M"]
        self.assertEqual(len(f_srg_keys), len(set(f_srg_keys)), "Duplicate field keys in srg-1182-to-1165.tsv.gz")
        self.assertEqual(len(m_srg_keys), len(set(m_srg_keys)), "Duplicate method keys in srg-1182-to-1165.tsv.gz")
        f_map = {(r[2], r[1]): r[4] for r in srg_rows if r[0] == "F"}
        self.assertEqual(f_map[("net.minecraft.world.food.FoodData", "f_38698_")], "field_75126_c")
        self.assertEqual(f_map[("net.minecraft.client.KeyMapping", "f_90814_")], "field_151472_e")
        m_map = {(r[2], r[1]): r[5] for r in srg_rows if r[0] == "M"}
        self.assertEqual(m_map[("net.minecraft.client.renderer.LevelRenderer", "m_109782_")], "func_228445_b_")

    def test_smoke_runner_propagates_en_us_locale_and_preserves_existing_java_tool_options(self):
        smoke_path = BACKEND_DIR / "validation" / "smoke_runner.py"
        spec = importlib.util.spec_from_file_location("forge1182_to_1165_smoke_runner", smoke_path)
        assert spec is not None and spec.loader is not None
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)

        env = module._with_en_us_locale(
            {"JAVA_TOOL_OPTIONS": "-Duser.home=/tmp/custom-home", "PATH": "/usr/bin"},
            java_home=Path("/opt/jdk17"),
            gradle_home=Path("/tmp/gradle-home"),
        )
        tokens = env["JAVA_TOOL_OPTIONS"].split()
        self.assertIn("-Duser.home=/tmp/custom-home", tokens)
        self.assertIn("-Duser.language=en", tokens)
        self.assertIn("-Duser.country=US", tokens)
        self.assertEqual(env["GRADLE_USER_HOME"], str(Path("/tmp/gradle-home")))

        # Idempotence: already-present en_US flags are not duplicated
        env2 = module._with_en_us_locale(env)
        self.assertEqual(env2["JAVA_TOOL_OPTIONS"].split().count("-Duser.language=en"), 1)
        self.assertEqual(env2["JAVA_TOOL_OPTIONS"].split().count("-Duser.country=US"), 1)

        # Every subprocess.run call in smoke_runner.py must explicitly pass env=
        tree = ast.parse(smoke_path.read_text("utf-8"))
        subproc_calls = [
            node
            for node in ast.walk(tree)
            if isinstance(node, ast.Call)
            and isinstance(node.func, ast.Attribute)
            and node.func.attr == "run"
            and isinstance(node.func.value, ast.Name)
            and node.func.value.id == "subprocess"
        ]
        self.assertGreaterEqual(len(subproc_calls), 3)
        for call in subproc_calls:
            kw_names = {kw.arg for kw in call.keywords}
            self.assertIn("env", kw_names, f"subprocess.run at line {call.lineno} missing env= with en_US locale")


if __name__ == "__main__":
    unittest.main()
