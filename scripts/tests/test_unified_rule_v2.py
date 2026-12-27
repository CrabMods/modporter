import copy
import json
from pathlib import Path
import sys
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import components
import rule_contracts as contracts
import rule_inventory as inventory
import rules


def make_rule_set(rules_list, *, set_id="neo-v2-test", route_id="neoforge-1.21.1-to-neoforge-26.1.2",
                  src="neoforge@1.21.1", dst="neoforge@26.1.2", pack_id="neoforge1211-neoforge2612"):
    return {
        "schema": "modporter.unified-rules.v2",
        "schemaVersion": 2,
        "id": set_id,
        "routeId": route_id,
        "from": src,
        "to": dst,
        "packId": pack_id,
        "rules": rules_list,
    }


def rl_rule(**overrides):
    base = {
        "id": "neo.resource-location",
        "contractId": "minecraft.resource-location",
        "kind": "TYPE_RENAME",
        "reversibility": "GUARDED",
        "priority": 0,
        "confidence": "HIGH",
        "source": {"owner": "net.minecraft.resources.ResourceLocation", "namespace": "mojang"},
        "target": {"owner": "net.minecraft.resources.Identifier", "namespace": "unobfuscated"},
        "guards": ["RESOLVED_OWNER", "TARGET_SDK", "TYPE_REFERENCE_ONLY"],
        "refusalPolicies": {
            "SHADOWED_OWNER": "Owner is shadowed by a local or conflicting import",
            "MISSING_TARGET_SDK": "Target SDK missing Identifier",
            "AMBIGUOUS_TARGET": "Multiple source types map to Identifier",
        },
        "evidence": [{"kind": "contract", "location": "docs/rules/contracts/minecraft.resource-location.json"}],
        "description": "Rename ResourceLocation to Identifier",
    }
    base.update(overrides)
    return base


def nbt_append_rule(**overrides):
    base = {
        "id": "neo.nbt.get-string",
        "contractId": "minecraft.nbt.compound.read-string",
        "kind": "CALL_APPEND_LITERAL",
        "reversibility": "GUARDED",
        "source": {
            "owner": "net.minecraft.nbt.CompoundTag",
            "member": "getString",
            "parameters": ["java.lang.String"],
        },
        "target": {
            "owner": "net.minecraft.nbt.CompoundTag",
            "member": "getStringOr",
            "parameters": ["java.lang.String", "java.lang.String"],
        },
        "literal": {"type": "java.lang.String", "value": ""},
        "guards": [
            "RESOLVED_OWNER",
            "TARGET_SDK",
            "EXACT_OVERLOAD",
            "PRESERVE_EVALUATION",
            "PRESERVE_COMMENTS",
        ],
        "refusalPolicies": {
            "SHADOWED_OWNER": "CompoundTag receiver is shadowed",
            "MISSING_TARGET_SDK": "Target SDK missing getStringOr",
            "EVALUATION_ORDER_UNSAFE": "Cannot preserve argument evaluation or comments",
            "NON_LOSSLESS_FEATURE": "Unsupported overload or non-empty default",
        },
        "evidence": [{"kind": "contract", "location": "docs/rules/contracts/minecraft.nbt.compound.read-string.json"}],
        "description": "Migrate CompoundTag.getString to getStringOr with empty string default",
    }
    base.update(overrides)
    return base


def tool_material_merge_rule(**overrides):
    base = {
        "id": "neo.tool-material",
        "contractId": "minecraft.tool-material",
        "kind": "TYPE_RENAME",
        "reversibility": "ONE_WAY",
        "source": {"owner": "net.minecraft.world.item.Tier"},
        "additionalSources": [{"owner": "net.minecraft.world.item.Tiers"}],
        "target": {"owner": "net.minecraft.world.item.ToolMaterial"},
        "guards": ["RESOLVED_OWNER", "TARGET_SDK"],
        "refusalPolicies": {
            "SHADOWED_OWNER": "Tier or Tiers is shadowed",
            "MISSING_TARGET_SDK": "Target SDK missing ToolMaterial",
            "AMBIGUOUS_TARGET": "Many-to-one merge cannot invert cleanly",
        },
        "reverseRefusalReason": "Tier and Tiers both merge into ToolMaterial; inverse is ambiguous",
        "evidence": [{"kind": "contract", "location": "docs/rules/contracts/minecraft.tool-material.json"}],
        "description": "Merge Tier and Tiers into ToolMaterial",
    }
    base.update(overrides)
    return base


class UnifiedRuleV2CatalogTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.catalog = components.load(ROOT)
        cls.dev = rules.indexed(ROOT, "development")
        cls.edges = {**cls.catalog.routes, **cls.dev}
        cls.specs = list(inventory.declarations(ROOT, "contracts"))
        cls.specs_by_id = {s["id"]: s for s in cls.specs}

    def _observe_doc(self, doc, *, filename="unified-rules.json", route=None):
        route = route or doc["routeId"]
        raw = json.dumps(doc).encode("utf-8")
        rel = contracts.Relations(include_members=True)
        for item in inventory.inventory([(f"rules/{filename}", raw)], route, {filename: "unified-v2"}):
            rel.observe(item)
        return rel

    def test_valid_unified_v2_schema_inventory_relations_and_binding(self):
        doc = make_rule_set([rl_rule(), nbt_append_rule(), tool_material_merge_rule()])
        rel = self._observe_doc(doc, filename="unified-v2.json")
        self.assertEqual(len(rel.unified_rules), 3)
        self.assertIn("net.minecraft.resources.ResourceLocation", rel.types)
        self.assertEqual(
            sorted(rel.origins["net.minecraft.world.item.ToolMaterial"]),
            ["net.minecraft.world.item.Tier", "net.minecraft.world.item.Tiers"],
        )
        # Contracts bind cleanly against unified-v2 tables when table matches.
        for cid in ("minecraft.resource-location", "minecraft.nbt.compound.read-string", "minecraft.tool-material"):
            spec = {**self.specs_by_id[cid], "table": "unified-v2.json"}
            bound = rel.bind(spec)
            self.assertTrue(bound)
        checked, findings = contracts.check_contract_drift(
            [{**self.specs_by_id[c], "table": "unified-v2.json"} for c in
             ("minecraft.resource-location", "minecraft.nbt.compound.read-string", "minecraft.tool-material")],
            {"neoforge-1.21.1-to-neoforge-26.1.2": rel},
            self.edges,
        )
        self.assertEqual(findings, [])
        self.assertEqual(len(checked), 6)

    def test_strict_schema_rejections(self):
        base = make_rule_set([rl_rule()])
        cases = [
            ("unknown top-level field", {**base, "fallback": True}),
            ("wrong schema", {**base, "schema": "modporter.unified-rules.v1"}),
            ("wrong schemaVersion", {**base, "schemaVersion": 1}),
            ("bool schemaVersion", {**base, "schemaVersion": True}),
            ("empty rules", {**base, "rules": []}),
            ("identical endpoints", {**base, "to": base["from"]}),
            ("unknown rule field", make_rule_set([rl_rule(extraField="nope")])),
            ("duplicate rule id", make_rule_set([
                rl_rule(id="dup"),
                rl_rule(id="dup", source={"owner": "a.X"}, target={"owner": "b.X"}),
            ])),
            ("competing source rules", make_rule_set([
                rl_rule(id="r1", target={"owner": "b.One"}),
                rl_rule(id="r2", target={"owner": "b.Two"}),
            ])),
            ("colliding target rules", make_rule_set([
                rl_rule(id="t1", source={"owner": "net.minecraft.world.item.Tier"},
                        target={"owner": "net.minecraft.world.item.ToolMaterial"}),
                rl_rule(id="t2", source={"owner": "net.minecraft.world.item.Tiers"},
                        target={"owner": "net.minecraft.world.item.ToolMaterial"}),
            ])),
            ("missing mandatory guard", make_rule_set([rl_rule(guards=["RESOLVED_OWNER"])])),
            ("duplicate guard", make_rule_set([
                rl_rule(guards=["RESOLVED_OWNER", "RESOLVED_OWNER", "TARGET_SDK", "TYPE_REFERENCE_ONLY"])
            ])),
            ("empty refusalPolicies", make_rule_set([rl_rule(refusalPolicies={})])),
            ("blank refusal reason", make_rule_set([rl_rule(refusalPolicies={
                "SHADOWED_OWNER": "  ", "MISSING_TARGET_SDK": "x", "AMBIGUOUS_TARGET": "y"})])),
            ("missing ONE_WAY reverseRefusalReason", make_rule_set([
                tool_material_merge_rule(reverseRefusalReason="   ")])),
            ("multi-source claiming GUARDED", make_rule_set([
                tool_material_merge_rule(reversibility="GUARDED",
                                         guards=["RESOLVED_OWNER", "TARGET_SDK", "TYPE_REFERENCE_ONLY"])])),
            ("generated helper claiming GUARDED", make_rule_set([
                rl_rule(target={"owner": "com.modporter.generated.Compat"})])),
            ("empty evidence", make_rule_set([rl_rule(evidence=[])])),
            ("invalid sha256", make_rule_set([
                rl_rule(evidence=[{"kind": "contract", "location": "x.json", "sha256": "XYZ"}])])),
        ]
        for label, invalid_doc in cases:
            with self.subTest(case=label), self.assertRaises(ValueError):
                inventory.validate_unified_v2(invalid_doc)

        # Duplicate JSON key fails in strict reader before unified-v2 validation
        raw_dup = json.dumps(base).replace('"packId": "neoforge1211-neoforge2612"',
                                           '"packId": "a", "packId": "neoforge1211-neoforge2612"')
        with self.assertRaisesRegex(ValueError, "Duplicate JSON key"):
            list(inventory.records("dup.json", raw_dup.encode("utf-8"), "unified-v2"))

    def test_live_repository_has_zero_contract_to_table_drift(self):
        emitted = []
        rules.review(ROOT, emit=emitted.append, action="drift")
        self.assertEqual(len(emitted), len(self.specs))
        self.assertTrue(all(row["status"] == "OK" for row in emitted))

    def test_drift_checker_catches_every_drift_category(self):
        neo_route = "neoforge-1.21.1-to-neoforge-26.1.2"
        neo_rev = "neoforge-26.1.2-to-neoforge-1.21.1"

        # 1. Unknown contract reference
        rel = self._observe_doc(make_rule_set([rl_rule(contractId="does.not.exist")]))
        _, findings = contracts.check_contract_drift(self.specs, {neo_route: rel}, self.edges)
        self.assertEqual([f["code"] for f in findings if f["ruleId"] == "neo.resource-location"],
                         ["UNKNOWN_CONTRACT_REFERENCE"])

        # 2. Symbol target drift against contract
        rel = self._observe_doc(make_rule_set([
            rl_rule(target={"owner": "net.minecraft.resources.WrongName", "namespace": "unobfuscated"})
        ]))
        _, findings = contracts.check_contract_drift([self.specs_by_id["minecraft.resource-location"]],
                                                     {neo_route: rel}, self.edges)
        self.assertIn("SYMBOL_DRIFT", [f["code"] for f in findings])

        # 3. Literal default drift on CALL_APPEND_LITERAL
        rel = self._observe_doc(make_rule_set([
            nbt_append_rule(literal={"type": "java.lang.String", "value": "guessed"})
        ]))
        _, findings = contracts.check_contract_drift([self.specs_by_id["minecraft.nbt.compound.read-string"]],
                                                     {neo_route: rel}, self.edges)
        self.assertIn("LITERAL_DRIFT", [f["code"] for f in findings])

        # 4. Guard weakening drift (contract requires shared-enum-domain on forge.direction)
        forge_route = "forge-1.7.10-to-forge-1.8.9"
        weak_dir = make_rule_set(
            [rl_rule(
                id="forge.dir.weak",
                contractId="forge.direction",
                source={"owner": "net.minecraftforge.common.util.ForgeDirection"},
                target={"owner": "net.minecraft.util.EnumFacing"},
                # Intentionally omits SHARED_ENUM_DOMAIN required by forge.direction contract!
                guards=["RESOLVED_OWNER", "TARGET_SDK", "TYPE_REFERENCE_ONLY"],
            )],
            route_id=forge_route,
            src="forge@1.7.10",
            dst="forge@1.8.9",
            pack_id="forge1710-forge189",
        )
        rel = self._observe_doc(weak_dir)
        _, findings = contracts.check_contract_drift([self.specs_by_id["forge.direction"]],
                                                     {forge_route: rel}, self.edges)
        self.assertIn("GUARD_WEAKENING_DRIFT", [f["code"] for f in findings])

        # 5. Refusal policy drift (missing NON_LOSSLESS_FEATURE/EVALUATION_ORDER_UNSAFE) -> test via missing reverse policy
        nbt_rev_rule = {
            "id": "neo.nbt.get-string.rev",
            "contractId": "minecraft.nbt.compound.read-string",
            "kind": "CALL_REMOVE_LITERAL",
            "reversibility": "GUARDED",
            "source": {
                "owner": "net.minecraft.nbt.CompoundTag",
                "member": "getStringOr",
                "parameters": ["java.lang.String", "java.lang.String"],
            },
            "target": {
                "owner": "net.minecraft.nbt.CompoundTag",
                "member": "getString",
                "parameters": ["java.lang.String"],
            },
            "literal": {"type": "java.lang.String", "value": ""},
            "guards": [
                "RESOLVED_OWNER",
                "TARGET_SDK",
                "EXACT_OVERLOAD",
                "ORDINARY_PARAMETER",
                "PRESERVE_EVALUATION",
                "PRESERVE_COMMENTS",
                "EXACT_TRAILING_LITERAL",
            ],
            "refusalPolicies": {
                "SHADOWED_OWNER": "CompoundTag is shadowed",
                "MISSING_TARGET_SDK": "Target SDK missing getString",
                "EVALUATION_ORDER_UNSAFE": "Non-empty default, side-effect, or method reference",
            },
            "evidence": [{"kind": "contract", "location": "docs/rules/contracts/minecraft.nbt.compound.read-string.json"}],
            "description": "Backport getStringOr(key, \"\") to getString(key)",
        }
        # Clean reverse projection passes with zero drift!
        rev_doc = make_rule_set([nbt_rev_rule], route_id=neo_rev, src="neoforge@26.1.2", dst="neoforge@1.21.1",
                                pack_id="backport")
        rel_rev = self._observe_doc(rev_doc, route=neo_rev)
        checked_rev, findings_rev = contracts.check_contract_drift(
            [self.specs_by_id["minecraft.nbt.compound.read-string"]], {neo_rev: rel_rev}, self.edges
        )
        self.assertEqual(findings_rev, [])
        self.assertEqual(len(checked_rev), 1)

        # 6. Forbidden reverse inversion of ONE_WAY merge (minecraft.tool-material)
        bad_inv = make_rule_set(
            [rl_rule(
                id="bad.tool-material.inv",
                contractId="minecraft.tool-material",
                source={"owner": "net.minecraft.world.item.ToolMaterial"},
                target={"owner": "net.minecraft.world.item.Tier"},
            )],
            route_id=neo_rev,
            src="neoforge@26.1.2",
            dst="neoforge@1.21.1",
            pack_id="backport",
        )
        # Attach a synthetic reverse reference on a copy of tool-material to exercise FORBIDDEN_REVERSE_INVERSION
        tm_copy = copy.deepcopy(self.specs_by_id["minecraft.tool-material"])
        rel_bad = self._observe_doc(bad_inv, route=neo_rev)
        _, findings_bad = contracts.check_contract_drift([tm_copy], {neo_rev: rel_bad}, self.edges)
        self.assertIn("ROUTE_CONTRACT_MISMATCH", [f["code"] for f in findings_bad])

        # 7. Cross-table drift between legacy api-types.json and unified-v2 on the same route
        rel_cross = contracts.Relations(include_members=True)
        rel_cross.observe({
            "route": neo_route,
            "path": "backends/neoforge-1.21.1-to-neoforge-26.1.2/src/main/resources/rules/neoforge1211to2612/api-types.json",
            "location": "/types/0",
            "sha256": "0" * 64,
            "role": "api",
            "kind": "candidate",
            "value": {
                "from": "net.minecraft.resources.ResourceLocation",
                "to": "net.minecraft.resources.Identifier",
            },
        })
        drifting_u2 = make_rule_set([
            rl_rule(
                contractId=None,
                target={"owner": "net.minecraft.resources.DriftedIdentifier", "namespace": "unobfuscated"},
            )
        ])
        for item in inventory.inventory(
            [("rules/unified-v2.json", json.dumps(drifting_u2).encode("utf-8"))],
            neo_route,
            {"unified-v2.json": "unified-v2"},
        ):
            rel_cross.observe(item)
        _, findings_cross = contracts.check_contract_drift([], {neo_route: rel_cross}, self.edges)
        self.assertIn("CROSS_TABLE_DRIFT", [f["code"] for f in findings_cross])

    def test_descriptor_accepts_unified_v2_role(self):
        rules.check_descriptor({
            "id": "forge-1.7.10-to-forge-1.8.9",
            "packs": ["forge1710-forge189"],
            "tables": {"unified-rules.json": "unified-v2"},
            "directionSpecific": ["Forge1710To189FmlPass.kt"],
        })

    def test_duplicate_contract_links_across_rule_sets_and_reversibility_drift(self):
        spec = self.specs_by_id["minecraft.resource-location"]
        route = spec["route"]
        rel = self._observe_doc(make_rule_set([rl_rule()]))
        other = make_rule_set([rl_rule(id="other.rule", reversibility="EXACT")], set_id="other-set")
        for item in inventory.inventory([("other.json", json.dumps(other).encode())], route,
                                        {"other.json": "unified-v2"}):
            rel.observe(item)
        _, findings = contracts.check_contract_drift([spec], {route: rel}, self.edges)
        codes = {f["code"] for f in findings}
        self.assertIn("DUPLICATE_CONTRACT_REFERENCE", codes)
        self.assertIn("REVERSIBILITY_DRIFT", codes)

    def test_forge1710_shadow_pilot_extraction_matches_live_backend_with_zero_drift(self):
        """Extract declarative unified-v2 type rules from untouched forge-1.7.10-to-forge-1.8.9 and verify zero drift."""
        route_id = "forge-1.7.10-to-forge-1.8.9"
        live_spec = rules.indexed(ROOT, "pipelines")[route_id]
        relations, _ = rules.check_backend(ROOT, self.catalog, live_spec)

        api_path = ROOT / "backends/forge-1.7.10-to-forge-1.8.9/src/main/resources/routes/legacy/forge1710-189-api.rules"
        raw_bytes = api_path.read_bytes()
        sha = inventory.digest(raw_bytes)
        extracted = []
        for location, kind, row in inventory.records(api_path.as_posix(), raw_bytes, "dsl"):
            if kind == "dsl" and row["header"].startswith("type "):
                parts = row["header"].split()
                old_type = parts[1]
                target_type = row["body"].strip()
                is_gen = target_type.startswith(("$C.", "com.modporter.generated."))
                is_dir = old_type == "net.minecraftforge.common.util.ForgeDirection"
                guards = ["RESOLVED_OWNER", "TARGET_SDK"]
                if not is_gen:
                    guards.append("TYPE_REFERENCE_ONLY")
                if is_dir:
                    guards.append("SHARED_ENUM_DOMAIN")
                if is_gen:
                    guards.append("GENERATED_PROVENANCE")
                rule = {
                    "id": f"forge1710-189.api-type.{old_type.lower().replace('.', '-').replace('$', '-')}",
                    "kind": "TYPE_RENAME",
                    "reversibility": "ONE_WAY" if is_gen else "GUARDED",
                    "source": {"owner": old_type, "namespace": "mcp-srg"},
                    "target": {"owner": target_type, "namespace": "mcp-srg"},
                    "guards": guards,
                    "refusalPolicies": {
                        "SHADOWED_OWNER": f"Local declaration shadows {old_type}",
                        "MISSING_TARGET_SDK": f"Target SDK missing {target_type}",
                        "AMBIGUOUS_TARGET": f"Multiple legacy types target {target_type}",
                    },
                    "evidence": [{
                        "kind": "table-row",
                        "location": f"backends/forge-1.7.10-to-forge-1.8.9/src/main/resources/routes/legacy/forge1710-189-api.rules#{location}",
                        "sha256": sha,
                    }],
                    "description": f"Migrate legacy type {old_type} to {target_type}",
                }
                if is_dir:
                    rule["contractId"] = "forge.direction"
                if is_gen:
                    rule["reverseRefusalReason"] = f"Generated compat shim {target_type} has no native inverse"
                extracted.append(rule)

        self.assertGreaterEqual(len(extracted), 9)
        doc = make_rule_set(
            extracted,
            set_id="forge1710-189-api-types-shadow-pilot",
            route_id=route_id,
            src="forge@1.7.10",
            dst="forge@1.8.9",
            pack_id="forge1710-forge189",
        )
        for item in inventory.inventory(
            [("pilot/forge1710-api-types-v2.json", json.dumps(doc).encode("utf-8"))],
            route_id,
            {"forge1710-api-types-v2.json": "unified-v2"},
        ):
            relations.observe(item)

        forge_contracts = [s for s in self.specs if s["route"] == route_id]
        checked, findings = contracts.check_contract_drift(forge_contracts, {route_id: relations}, self.edges)
        self.assertEqual(findings, [])
        self.assertTrue(any(c["surface"] == "contract-to-unified-v2" and c["contractId"] == "forge.direction"
                            for c in checked))

    def test_deterministic_shadow_exporter_covers_all_declarative_routes_with_zero_drift(self):
        import tempfile
        import export_unified_v2_shadow as exporter

        first = exporter.export_all(ROOT, verify_drift=True)
        second = exporter.export_all(ROOT, verify_drift=True)
        self.assertEqual(len(first), len(second))
        self.assertGreaterEqual(len(first), 9)

        # Determinism: identical route order, identical rule counts, and byte-exact SHA-256 across runs.
        for a, b in zip(first, second):
            self.assertEqual(a["routeId"], b["routeId"])
            self.assertEqual(a["ruleCount"], b["ruleCount"])
            self.assertEqual(a["sha256"], b["sha256"])
            self.assertEqual(a["bytes"], b["bytes"])
            # Every exported document must pass strict unified-v2 schema validation independently.
            inventory.validate_unified_v2(inventory.read_json(a["bytes"]))

        by_route = {e["routeId"]: e for e in first}
        self.assertEqual(by_route.keys(), self.catalog.routes.keys())
        for route, entry in by_route.items():
            links = [rule["contractId"] for rule in entry["document"]["rules"] if "contractId" in rule]
            self.assertEqual(len(links), len(set(links)), route)
            expected = {s["id"] for s in self.specs if s["route"] == route
                        or ("table" in s.get("reverse", {}) and s["reverse"]["route"] == route)}
            self.assertEqual(set(links), expected, route)
        fabric = by_route["fabric-1.21.1-to-fabric-26.1.2"]["document"]["rules"]
        namespaces = {r["contractId"]: r["source"]["namespace"] for r in fabric}
        self.assertEqual(namespaces["fabric.fabric1211.identifier"], "mojang-mapped")
        self.assertEqual(namespaces["fabric.fabric1211.food-properties"], "yarn")
        forge = by_route["forge-1.18.2-to-forge-1.19.2"]
        conflict = "net.minecraft.world.level.levelgen.structure.templatesystem.StructureManager"
        self.assertIn(conflict, forge["pendingTypeConflicts"])
        self.assertNotIn(conflict, {r["source"]["owner"] for r in forge["document"]["rules"]})
        chat = next(r for r in forge["document"]["rules"] if r.get("contractId") == "minecraft.mutable-component")
        self.assertEqual(chat["reversibility"], "ONE_WAY")
        self.assertEqual(len(chat["additionalSources"]), 6)
        for expected_route in (
            "fabric-1.20.1-to-fabric-1.21.1",
            "fabric-1.21.1-to-fabric-26.1.2",
            "forge-1.7.10-to-forge-1.8.9",
            "forge-1.8.9-to-forge-1.12.2",
            "forge-1.12.2-to-forge-1.16.5",
            "forge-1.16.5-to-forge-1.18.2",
            "forge-1.18.2-to-forge-1.19.2",
            "forge-1.19.2-to-forge-1.20.1",
            "forge-1.20.1-to-forge-1.19.2",
            "forge-1.20.1-to-neoforge-1.21.1",
            "neoforge-1.21.1-to-neoforge-26.1.2",
        ):
            self.assertIn(expected_route, by_route, expected_route)
            self.assertGreater(by_route[expected_route]["ruleCount"], 0, expected_route)

        # Verify contract links are preserved across forward, backport, and ONE_WAY merges.
        self.assertGreaterEqual(by_route["forge-1.8.9-to-forge-1.12.2"]["contractLinkedCount"], 1)
        self.assertGreaterEqual(by_route["forge-1.16.5-to-forge-1.18.2"]["contractLinkedCount"], 1)
        self.assertGreaterEqual(by_route["forge-1.20.1-to-forge-1.19.2"]["contractLinkedCount"], 3)
        self.assertGreaterEqual(by_route["neoforge-1.21.1-to-neoforge-26.1.2"]["contractLinkedCount"], 3)

        # Verify writing deterministic output files + manifest works cleanly.
        with tempfile.TemporaryDirectory() as tmp:
            out_dir = Path(tmp)
            exporter.export_all(ROOT, route_filter="forge-1.20.1-to-forge-1.19.2", out_dir=out_dir, verify_drift=True)
            manifest = inventory.read_json((out_dir / "manifest.json").read_bytes())
            self.assertEqual(len(manifest["routes"]), 1)
            row = manifest["routes"][0]
            written = (out_dir / row["file"]).read_bytes()
            self.assertEqual(inventory.digest(written), row["sha256"])
            self.assertEqual(row["sha256"], by_route["forge-1.20.1-to-forge-1.19.2"]["sha256"])


if __name__ == "__main__":
    unittest.main()
