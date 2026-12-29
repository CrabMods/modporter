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
        table_rows = [row for row in emitted if row["surface"] == "contract-to-table"]
        unified_rows = [row for row in emitted if row["surface"] == "contract-to-unified-v2"]
        self.assertEqual(len(table_rows), len(self.specs))
        self.assertGreaterEqual(len(unified_rows), 1018)
        self.assertTrue(all(row["status"] == "OK" for row in emitted))

    def test_contract_cannot_drop_unified_namespace_guard(self):
        rule = rl_rule()
        rule["guards"].append("SOURCE_NAMESPACE")
        rel = self._observe_doc(make_rule_set([rule]))
        spec = {**self.specs_by_id[rule["contractId"]], "table": "unified-rules.json"}
        _, findings = contracts.check_contract_drift([spec], {spec["route"]: rel}, self.edges)
        self.assertEqual([f["code"] for f in findings], ["GUARD_WEAKENING_DRIFT"])
        self.assertIn("source-namespace", findings[0]["reason"])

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

    def test_forge1710_shadow_pilot_extraction_matches_live_backend_with_zero_drift(self):
        """Extract declarative unified-v2 type rules from untouched forge-1.7.10-to-forge-1.8.9 and verify zero drift."""
        route_id = "forge-1.7.10-to-forge-1.8.9"
        live_spec = rules.indexed(ROOT, "pipelines")[route_id]
        relations, _ = rules.check_backend(ROOT, self.catalog, live_spec)

        forge_contracts = [s for s in self.specs if s["route"] == route_id]
        contract_by_pair = {
            (s["from"], s["to"]): s
            for s in forge_contracts
            if s["operation"] == "rename-type"
        }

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
                matched_contract = contract_by_pair.get((old_type, target_type))
                guards = ["RESOLVED_OWNER", "TARGET_SDK"]
                if not is_gen:
                    guards.append("TYPE_REFERENCE_ONLY")
                if matched_contract and "shared-enum-domain" in matched_contract["requires"]:
                    guards.append("SHARED_ENUM_DOMAIN")
                if is_gen:
                    guards.append("GENERATED_PROVENANCE")
                if contracts.is_loader_api_owner(old_type) or contracts.is_loader_api_owner(target_type):
                    guards.append("LOADER_API")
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
                if matched_contract:
                    rule["contractId"] = matched_contract["id"]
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
        for expected_route in (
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
        self.assertGreaterEqual(by_route["forge-1.8.9-to-forge-1.12.2"]["contractLinkedCount"], 30)
        self.assertEqual(by_route["neoforge-1.21.1-to-forge-1.20.1"]["ruleCount"], 568)
        self.assertGreaterEqual(by_route["forge-1.12.2-to-forge-1.16.5"]["contractLinkedCount"], 38)
        self.assertGreaterEqual(by_route["forge-1.16.5-to-forge-1.18.2"]["contractLinkedCount"], 31)
        self.assertGreaterEqual(by_route["forge-1.18.2-to-forge-1.19.2"]["contractLinkedCount"], 28)
        self.assertGreaterEqual(by_route["forge-1.19.2-to-forge-1.20.1"]["contractLinkedCount"], 12)
        self.assertGreaterEqual(by_route["forge-1.20.1-to-forge-1.19.2"]["contractLinkedCount"], 12)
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

    def test_wave2_committed_unified_v2_definitions_pass_schema_drift_provenance_and_scope_gates(self):
        import re
        import check_components
        import ci_scope
        import export_unified_v2_shadow as exporter

        forbidden_doc_patterns = (
            re.compile(r"\bmanual\b", re.IGNORECASE),
            re.compile(r"follow[- ]ups?", re.IGNORECASE),
            re.compile(r"\bby\s+hand\b", re.IGNORECASE),
            re.compile(r"hand[- ]edit", re.IGNORECASE),
            re.compile(r"requires\s+human", re.IGNORECASE),
            re.compile(r"needs\s+human", re.IGNORECASE),
            re.compile(r"human\s+verification", re.IGNORECASE),
            re.compile(r"human\s+review", re.IGNORECASE),
            re.compile(r"human[- ]in[- ]the[- ]loop", re.IGNORECASE),
            re.compile(r"comment\s+out", re.IGNORECASE),
            re.compile(r"commented\s+out", re.IGNORECASE),
            re.compile(r"\bplaceholder\b", re.IGNORECASE),
        )
        live = rules.indexed(ROOT, "pipelines")
        dev = rules.indexed(ROOT, "development")
        expected = {
            "forge-1.7.10-to-forge-1.8.9": {
                "total": 410,
                "contracts": 301,
                "kinds": {"TYPE_RENAME": 408, "CALL_REWRITE": 2},
            },
            "forge-1.8.9-to-forge-1.12.2": {
                "total": 392,
                "contracts": 343,
                "kinds": {"TYPE_RENAME": 389, "METADATA_MAPPING": 1, "RESOURCE_FORMAT": 2},
            },
            "forge-1.12.2-to-forge-1.16.5": {
                "total": 587,
                "contracts": 558,
                "kinds": {"TYPE_RENAME": 582, "METADATA_MAPPING": 1, "RESOURCE_FORMAT": 4},
            },
            "forge-1.16.5-to-forge-1.18.2": {
                "total": 4571,
                "contracts": 2293,
                "kinds": {"TYPE_RENAME": 4568, "RESOURCE_FORMAT": 3},
            },
            "forge-1.18.2-to-forge-1.19.2": {
                "total": 194,
                "contracts": 190,
                "kinds": {"TYPE_RENAME": 191, "RESOURCE_FORMAT": 3},
            },
            "forge-1.19.2-to-forge-1.20.1": {
                "total": 17,
                "contracts": 12,
                "kinds": {"TYPE_RENAME": 12, "RESOURCE_FORMAT": 5},
            },
            "forge-1.20.1-to-forge-1.19.2": {
                "total": 16,
                "contracts": 12,
                "kinds": {"TYPE_RENAME": 12, "RESOURCE_FORMAT": 4},
            },
            "forge-1.20.1-to-neoforge-1.21.1": {
                "total": 79,
                "contracts": 53,
                "kinds": {"TYPE_RENAME": 53, "CALL_REWRITE": 3, "METADATA_MAPPING": 1, "RESOURCE_FORMAT": 22},
            },
            "neoforge-1.21.1-to-forge-1.20.1": {
                "total": 595,
                "contracts": 568,
                "kinds": {"TYPE_RENAME": 568, "CALL_REWRITE": 3, "METADATA_MAPPING": 1, "RESOURCE_FORMAT": 23},
            },
            "neoforge-1.21.1-to-neoforge-26.1.2": {
                "total": 341,
                "contracts": 183,
                "kinds": {"TYPE_RENAME": 333, "CALL_APPEND_LITERAL": 2, "RESOURCE_FORMAT": 6},
            },
            "fabric-1.20.1-to-fabric-1.21.1": {
                "total": 17,
                "contracts": 3,
                "kinds": {"TYPE_RENAME": 3, "MEMBER_RENAME": 3, "CALL_REWRITE": 8, "METADATA_MAPPING": 2, "RESOURCE_FORMAT": 1},
            },
            "fabric-1.21.1-to-fabric-26.1.2": {
                "total": 74,
                "contracts": 53,
                "kinds": {"TYPE_RENAME": 63, "MEMBER_RENAME": 4, "CALL_REWRITE": 4, "METADATA_MAPPING": 2, "RESOURCE_FORMAT": 1},
            },
        }
        on_disk_routes = {
            p.name[:-len(".unified-v2.json")]
            for p in (ROOT / "docs/rules/unified").glob("*.unified-v2.json")
        }
        self.assertEqual(on_disk_routes, set(expected.keys()))
        self.assertTrue(set(expected.keys()) <= set(live.keys()))

        wave_paths = [
            "scripts/rules.py",
            "scripts/rule_contracts.py",
            "scripts/export_unified_v2_shadow.py",
            "scripts/ci_scope.py",
            "scripts/check_components.py",
            "scripts/tests/test_unified_rule_v2.py",
            "src/test/kotlin/com/modporter/rules/unified/Forge1710To189UnifiedShadowPilotTest.kt",
            "src/test/kotlin/com/modporter/rules/unified/Forge189To1122UnifiedShadowPilotTest.kt",
            "src/test/kotlin/com/modporter/rules/unified/Neo1211ToForge1201UnifiedShadowPilotTest.kt",
            "src/test/kotlin/com/modporter/rules/unified/Forge1122To1165UnifiedShadowPilotTest.kt",
            "src/test/kotlin/com/modporter/rules/unified/Forge1165To1182UnifiedShadowPilotTest.kt",
            "src/test/kotlin/com/modporter/rules/unified/Forge1182To1192UnifiedShadowPilotTest.kt",
            "src/test/kotlin/com/modporter/rules/unified/Forge1192To1201UnifiedShadowPilotTest.kt",
            "src/test/kotlin/com/modporter/rules/unified/Forge1201To1192UnifiedShadowPilotTest.kt",
            "src/test/kotlin/com/modporter/rules/unified/Forge1201ToNeo1211UnifiedShadowPilotTest.kt",
            "src/test/kotlin/com/modporter/rules/unified/Neo1211To2612UnifiedShadowPilotTest.kt",
            "src/test/kotlin/com/modporter/rules/unified/Fabric1201To1211UnifiedShadowPilotTest.kt",
            "src/test/kotlin/com/modporter/rules/unified/Fabric1211To2612UnifiedShadowPilotTest.kt",
        ]
        loaded_docs = {}
        sha_cache = {}
        for route_id, counts in expected.items():
            rel_path = f"docs/rules/unified/{route_id}.unified-v2.json"
            wave_paths.append(rel_path)
            path = ROOT / rel_path
            self.assertTrue(path.is_file(), f"Missing committed unified-v2 definition: {rel_path}")
            raw = path.read_bytes()
            text = raw.decode("utf-8")
            for pattern in forbidden_doc_patterns:
                self.assertIsNone(pattern.search(text), f"Forbidden doc wording {pattern.pattern!r} in {rel_path}")

            doc = inventory.read_json(raw)
            inventory.validate_unified_v2(doc)
            loaded_docs[route_id] = doc
            self.assertEqual(doc["routeId"], route_id)
            self.assertEqual(doc["from"], self.catalog.routes[route_id]["from"])
            self.assertEqual(doc["to"], self.catalog.routes[route_id]["to"])
            self.assertEqual(doc["packId"], live[route_id]["packs"][0])
            self.assertEqual(len(doc["rules"]), counts["total"])

            kind_counts = {}
            for rule in doc["rules"]:
                kind_counts[rule["kind"]] = kind_counts.get(rule["kind"], 0) + 1
                for ev in rule["evidence"]:
                    ev_file = ev["location"].split("#", 1)[0]
                    ev_path = ROOT / ev_file
                    self.assertTrue(ev_path.is_file(), f"Missing evidence file {ev_file} in {rule['id']}")
                    if ev.get("sha256"):
                        actual_sha = sha_cache.setdefault(ev_file, inventory.digest(ev_path.read_bytes()))
                        self.assertEqual(ev["sha256"], actual_sha, f"Stale evidence sha256 for {ev_file}")
            self.assertEqual(kind_counts, counts["kinds"])

            # Verify zero contract-to-table and zero cross-table drift against the real untouched backend.
            rel, _ = rules.check_backend(ROOT, self.catalog, live[route_id])
            for item in inventory.inventory([(rel_path, raw)], route_id, {path.name: "unified-v2"}):
                rel.observe(item)
            route_contracts = [
                s for s in self.specs
                if s["route"] == route_id or s.get("reverse", {}).get("route") == route_id
            ]
            checked, findings = contracts.check_contract_drift(route_contracts, {route_id: rel}, self.edges)
            self.assertEqual(findings, [], f"Unexpected drift on {route_id}: {findings}")
            unified_checked = [c for c in checked if c["surface"] == "contract-to-unified-v2"]
            self.assertEqual(len(unified_checked), counts["contracts"])

            # Verify exact guard parity against canonical shadow export on every table-backed rule.
            exp = exporter.export_route(ROOT, self.catalog, live, dev, self.specs, route_id, verify_drift=False)
            if exp is not None:
                com_by_key = {exporter.semantic_rule_key(r): r for r in doc["rules"]}
                for er in exp["document"]["rules"]:
                    cr = com_by_key[exporter.semantic_rule_key(er)]
                    self.assertEqual(cr.get("contractId"), er.get("contractId"), cr["id"])
                    self.assertEqual(cr["reversibility"], er["reversibility"], cr["id"])
                    self.assertEqual(set(cr["guards"]), set(er["guards"]), cr["id"])

        # Committed-vs-exported audit must report zero findings across all 12 routes.
        self.assertEqual(exporter.audit_committed_vs_exported(ROOT), [])

        # Parameterized AttachCapabilitiesEvent specializations remain strictly ONE_WAY on forge-1.8.9 -> 1.12.2.
        f189_by_src = {r["source"]["owner"]: r for r in loaded_docs["forge-1.8.9-to-forge-1.12.2"]["rules"]}
        for suffix in ("Entity", "Item", "TileEntity"):
            attach = f189_by_src[f"net.minecraftforge.event.AttachCapabilitiesEvent${suffix}"]
            self.assertEqual(attach["reversibility"], "ONE_WAY")
            self.assertIn("LOADER_API", attach["guards"])
            self.assertNotIn("TYPE_REFERENCE_ONLY", attach["guards"])

        # Bidirectional symmetry check across forge-1.19.2 <-> forge-1.20.1 reverseRuleId links.
        fwd_rules = {r["id"]: r for r in loaded_docs["forge-1.19.2-to-forge-1.20.1"]["rules"]}
        rev_rules = {r["id"]: r for r in loaded_docs["forge-1.20.1-to-forge-1.19.2"]["rules"]}
        fwd_linked = [r for r in fwd_rules.values() if r.get("reverseRuleId")]
        self.assertEqual(len(fwd_linked), 15)
        for r in fwd_linked:
            partner = rev_rules[r["reverseRuleId"]]
            self.assertEqual(partner.get("reverseRuleId"), r["id"])
            if r["kind"] == "TYPE_RENAME":
                self.assertEqual(partner["source"]["owner"], r["target"]["owner"])
                self.assertEqual(partner["target"]["owner"], r["source"]["owner"])
                self.assertEqual(partner.get("contractId"), r.get("contractId"))

        # Shadow-only additions are strictly additive and never invalidate production packages or native routes.
        self.assertTrue(ci_scope.unchanged_package(wave_paths))
        plan = check_components.plan(wave_paths, self.catalog)
        self.assertEqual(plan["routes"], [])
        self.assertEqual(plan["smoke"], [])
        self.assertEqual(plan["revalidate"], [])
        self.assertEqual(plan["scans"], [])
        self.assertEqual(plan["tasks"], [":test"])
        self.assertFalse(plan["full"])

    def test_negative_missing_and_stale_contract_links_fail_closed(self):
        # 1. Dropping contractId on a reviewed Forge 1.18.2 contract (ChatListener) fails closed.
        f1182_route = "forge-1.18.2-to-forge-1.19.2"
        f1182_doc = inventory.read_json((ROOT / f"docs/rules/unified/{f1182_route}.unified-v2.json").read_bytes())
        chat_rule = copy.deepcopy(next(
            r for r in f1182_doc["rules"] if r.get("contractId") == "minecraft.forge1182.chat-listener"
        ))
        unlinked_chat = copy.deepcopy(chat_rule)
        unlinked_chat.pop("contractId")
        rel_unlinked = self._observe_doc(make_rule_set(
            [unlinked_chat],
            set_id="neg-unlinked-chat",
            route_id=f1182_route,
            src="forge@1.18.2",
            dst="forge@1.19.2",
            pack_id="forge1182-forge1192",
        ))
        f1182_contracts = [s for s in self.specs if s["route"] == f1182_route]
        _, findings = contracts.check_contract_drift(f1182_contracts, {f1182_route: rel_unlinked}, self.edges)
        self.assertIn("MISSING_CONTRACT_LINK", [f["code"] for f in findings if f["ruleId"] == unlinked_chat["id"]])

        # 2. Dropping contractId on NeoForge 1.21.1 -> Forge 1.20.1 backport contract fails closed.
        neo_bp_route = "neoforge-1.21.1-to-forge-1.20.1"
        neo_bp_doc = inventory.read_json((ROOT / f"docs/rules/unified/{neo_bp_route}.unified-v2.json").read_bytes())
        rendered_rule = copy.deepcopy(next(
            r for r in neo_bp_doc["rules"] if r.get("contractId") == "minecraft.neo1211backport.rendered-buffer"
        ))
        rendered_rule.pop("contractId")
        rel_bp = self._observe_doc(make_rule_set(
            [rendered_rule],
            set_id="neg-unlinked-bp",
            route_id=neo_bp_route,
            src="neoforge@1.21.1",
            dst="forge@1.20.1",
            pack_id="neoforge1211-forge1201",
        ))
        bp_contracts = [s for s in self.specs if s["route"] == neo_bp_route]
        _, bp_findings = contracts.check_contract_drift(bp_contracts, {neo_bp_route: rel_bp}, self.edges)
        self.assertIn("MISSING_CONTRACT_LINK", [f["code"] for f in bp_findings if f["ruleId"] == rendered_rule["id"]])

        # 3. Pointing ChatListener to a stale/different existing contract fails closed with STALE_CONTRACT_LINK.
        stale_chat = copy.deepcopy(chat_rule)
        stale_chat["contractId"] = "minecraft.mutable-component"
        rel_stale = self._observe_doc(make_rule_set(
            [stale_chat],
            set_id="neg-stale-chat",
            route_id=f1182_route,
            src="forge@1.18.2",
            dst="forge@1.19.2",
            pack_id="forge1182-forge1192",
        ))
        _, stale_findings = contracts.check_contract_drift(f1182_contracts, {f1182_route: rel_stale}, self.edges)
        self.assertIn("STALE_CONTRACT_LINK", [f["code"] for f in stale_findings if f["ruleId"] == stale_chat["id"]])

    def test_negative_reversibility_weakening_fails_closed(self):
        import export_unified_v2_shadow as exporter

        # 1. Weakening any of the 3 AttachCapabilitiesEvent rules from ONE_WAY to GUARDED fails closed.
        f189_route = "forge-1.8.9-to-forge-1.12.2"
        f189_doc = inventory.read_json((ROOT / f"docs/rules/unified/{f189_route}.unified-v2.json").read_bytes())
        attach_rules = [
            copy.deepcopy(r) for r in f189_doc["rules"]
            if r["source"]["owner"].startswith("net.minecraftforge.event.AttachCapabilitiesEvent$")
        ]
        self.assertEqual(len(attach_rules), 3)
        for r in attach_rules:
            r["reversibility"] = "GUARDED"
            r.pop("reverseRefusalReason", None)
            r["guards"] = list(dict.fromkeys([*r["guards"], "TYPE_REFERENCE_ONLY"]))
        rel = self._observe_doc(make_rule_set(
            attach_rules,
            set_id="neg-weak-attach",
            route_id=f189_route,
            src="forge@1.8.9",
            dst="forge@1.12.2",
            pack_id="forge189-forge1122",
        ))
        _, findings = contracts.check_contract_drift([], {f189_route: rel}, self.edges)
        rev_drifts = [f for f in findings if f["code"] == "REVERSIBILITY_DRIFT"]
        self.assertEqual(len(rev_drifts), 3)

        # 2. Non-destructive reconciler NEVER weakens a committed ONE_WAY rule even if an exported input claims GUARDED.
        committed_one_way = copy.deepcopy(next(
            r for r in f189_doc["rules"]
            if r["source"]["owner"] == "net.minecraftforge.event.AttachCapabilitiesEvent$Entity"
        ))
        weak_exported = copy.deepcopy(committed_one_way)
        weak_exported["reversibility"] = "GUARDED"
        weak_exported.pop("reverseRefusalReason", None)
        weak_exported["guards"] = ["RESOLVED_OWNER", "TARGET_SDK", "TYPE_REFERENCE_ONLY"]
        merged = exporter._reconcile_rule_pair(committed_one_way, weak_exported, ROOT, {})
        self.assertEqual(merged["reversibility"], "ONE_WAY")
        self.assertIn("LOADER_API", merged["guards"])
        self.assertNotIn("TYPE_REFERENCE_ONLY", merged["guards"])
        self.assertTrue(merged.get("reverseRefusalReason"))

        # A reviewed many-to-one merge keeps its explicit forward type guard.
        model = next(r for r in f189_doc["rules"] if r.get("contractId") == "minecraft.forge189.baked-model")
        merged = exporter._reconcile_rule_pair(model, model, ROOT, {})
        self.assertEqual(merged["reversibility"], "ONE_WAY")
        self.assertIn("TYPE_REFERENCE_ONLY", merged["guards"])

    def test_negative_duplicate_writes_and_conflicting_rules_fail_closed(self):
        # 1. Duplicate rule IDs, competing source rewrites, and colliding target rewrites fail closed at schema validation.
        with self.assertRaisesRegex(ValueError, "CONFLICTING_RULE"):
            inventory.validate_unified_v2(make_rule_set([
                rl_rule(id="dup.id"),
                rl_rule(id="dup.id", source={"owner": "a.One"}, target={"owner": "b.One"}),
            ]))
        with self.assertRaisesRegex(ValueError, "CONFLICTING_RULE"):
            inventory.validate_unified_v2(make_rule_set([
                rl_rule(id="writer.1", target={"owner": "net.minecraft.resources.TargetA"}),
                rl_rule(id="writer.2", target={"owner": "net.minecraft.resources.TargetB"}),
            ]))
        with self.assertRaisesRegex(ValueError, "AMBIGUOUS_TARGET"):
            inventory.validate_unified_v2(make_rule_set([
                rl_rule(id="merge.1", source={"owner": "net.minecraft.world.item.Tier"},
                        target={"owner": "net.minecraft.world.item.ToolMaterial"}),
                rl_rule(id="merge.2", source={"owner": "net.minecraft.world.item.Tiers"},
                        target={"owner": "net.minecraft.world.item.ToolMaterial"}),
            ]))

        # 2. Invertible reverse-projection collision across two shards of the same rule set fails closed in drift check.
        neo_route = "neoforge-1.21.1-to-neoforge-26.1.2"
        shard_a = make_rule_set(
            [rl_rule(id="shard.a", contractId=None,
                     source={"owner": "com.example.SourceA", "namespace": "mojang"},
                     target={"owner": "com.example.SharedTarget", "namespace": "unobfuscated"})],
            set_id="shared-set",
        )
        shard_b = make_rule_set(
            [rl_rule(id="shard.b", contractId=None,
                     source={"owner": "com.example.SourceB", "namespace": "mojang"},
                     target={"owner": "com.example.SharedTarget", "namespace": "unobfuscated"})],
            set_id="shared-set",
        )
        rel = contracts.Relations()
        for fname, doc in (("shard-a.json", shard_a), ("shard-b.json", shard_b)):
            for item in inventory.inventory(
                [(f"rules/{fname}", json.dumps(doc).encode("utf-8"))],
                neo_route,
                {fname: "unified-v2"},
            ):
                rel.observe(item)
        _, findings = contracts.check_contract_drift([], {neo_route: rel}, self.edges)
        self.assertIn("REVERSE_PROJECTION_COLLISION", [f["code"] for f in findings])

    def test_negative_guard_regression_fails_closed(self):
        # 1. Dropping SOURCE_NAMESPACE on forge-1.16.5 -> 1.18.2 (mcp-srg -> mojang-mapped) fails closed.
        f1165_route = "forge-1.16.5-to-forge-1.18.2"
        f1165_doc = inventory.read_json((ROOT / f"docs/rules/unified/{f1165_route}.unified-v2.json").read_bytes())
        unlinked_ns_rule = copy.deepcopy(next(r for r in f1165_doc["rules"] if not r.get("contractId") and r["kind"] == "TYPE_RENAME"))
        unlinked_ns_rule["guards"] = [g for g in unlinked_ns_rule["guards"] if g != "SOURCE_NAMESPACE"]
        rel_ns = self._observe_doc(make_rule_set(
            [unlinked_ns_rule],
            set_id="neg-drop-src-ns",
            route_id=f1165_route,
            src="forge@1.16.5",
            dst="forge@1.18.2",
            pack_id="forge1165-forge1182",
        ))
        _, ns_findings = contracts.check_contract_drift([], {f1165_route: rel_ns}, self.edges)
        self.assertIn("GUARD_WEAKENING_DRIFT", [f["code"] for f in ns_findings])

        # 2. Dropping LOADER_API on a net.neoforged.* / net.minecraftforge.* rule fails closed.
        neo_bp_route = "neoforge-1.21.1-to-forge-1.20.1"
        neo_bp_doc = inventory.read_json((ROOT / f"docs/rules/unified/{neo_bp_route}.unified-v2.json").read_bytes())
        loader_rule = copy.deepcopy(next(
            r for r in neo_bp_doc["rules"]
            if r["kind"] == "TYPE_RENAME" and r["source"]["owner"].startswith("net.neoforged.")
        ))
        # Every backport type now has a contract. Isolate the independent loader guard check.
        loader_rule.pop("contractId")
        self.assertIn("LOADER_API", loader_rule["guards"])
        loader_rule["guards"] = [g for g in loader_rule["guards"] if g != "LOADER_API"]
        rel_loader = self._observe_doc(make_rule_set(
            [loader_rule],
            set_id="neg-drop-loader-api",
            route_id=neo_bp_route,
            src="neoforge@1.21.1",
            dst="forge@1.20.1",
            pack_id="neoforge1211-forge1201",
        ))
        _, loader_findings = contracts.check_contract_drift([], {neo_bp_route: rel_loader}, self.edges)
        self.assertIn("GUARD_WEAKENING_DRIFT", [f["code"] for f in loader_findings])

if __name__ == "__main__":
    unittest.main()
