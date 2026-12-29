"""Offline invariants for live, inverse and pinned contract evidence."""
from collections import Counter
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import components
import rule_contracts as contracts
import rule_inventory as inventory
import rules


class ContractConsistencyTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.catalog = components.load(ROOT)
        cls.live = rules.indexed(ROOT, "pipelines")
        cls.dev = rules.indexed(ROOT, "development")
        cls.edges = {**cls.catalog.routes, **cls.dev}
        cls.specs = rules.indexed(ROOT, "contracts")

    def test_every_contract_has_one_owner_two_projections_and_real_sources(self):
        rows = []
        report = rules.review(ROOT, action="contracts", emit=rows.append)
        owned = Counter(cid for route in report for cid in route.get("contracts", ()))
        self.assertEqual(owned, Counter(self.specs.keys()))
        self.assertEqual(Counter(r["contract"] for r in rows), Counter({k: 2 for k in owned}))
        for fwd, rev in zip(rows[::2], rows[1::2]):
            cid = fwd["contract"]
            spec = self.specs[cid]
            with self.subTest(contract=cid):
                self.assertEqual(rev["contract"], cid)
                self.assertEqual((fwd["from"], fwd["to"]), (rev["to"], rev["from"]))
                self.assertEqual(fwd["result"], rev["match"])
                self.assertEqual(fwd["sources"], rev["sources"])
                self.assertEqual({Path(x["path"]).name for x in fwd["sources"]},
                                 {spec["table"], *spec.get("additionalTables", [])})
                for src in fwd["sources"]:
                    self.assertTrue(src["location"])
                    self.assertRegex(src["sha256"], "^[0-9a-f]{64}$")
                if spec["kind"] == "ONE_WAY":
                    self.assertEqual(rev["operation"], "reject-ambiguous")
                    self.assertNotIn("result", rev)
                    self.assertIsNone(rev["reverseReference"])
                else:
                    self.assertEqual(fwd["match"], rev["result"])
                    if fwd["operation"] == "rename-type":
                        self.assertEqual(fwd["requires"], rev["requires"])
                        self.assertEqual(fwd["reject"], rev["reject"])
                for row in (fwd, rev):
                    self.assertTrue(row["reviewOnly"])
                    known = dict.fromkeys(row["requires"], True)
                    literal = row.get("literal")
                    expected = "REJECT" if row["operation"] == "reject-ambiguous" else "MATCH"
                    self.assertEqual(contracts.classify(row, True, known, trailing_literal=literal), expected)
                    self.assertEqual(contracts.classify(row, None, known, trailing_literal=literal), "REJECT")
                    self.assertEqual(contracts.classify(row, False, known), "UNRELATED")
                    for guard in known:
                        missing = known.copy()
                        del missing[guard]
                        self.assertEqual(contracts.classify(row, True, missing, trailing_literal=literal), "REJECT")
                    for reason in row["reject"]:
                        proof = {**known, reason: True}
                        self.assertEqual(contracts.classify(row, True, proof, trailing_literal=literal), "REJECT")

    def test_duplicate_id_forward_or_inverse_and_orphans_block_review(self):
        spec = self.specs["minecraft.atlas-set"]
        rev = spec["reverse"]
        for change, error in [
            ({}, "Duplicate contract ID"),
            ({"id": "duplicate"}, "Competing contract"),
            ({"id": "other", "from": "other.Source"}, "Competing contract"),
            ({"id": "copied", "route": rev["route"], "from": spec["to"], "to": spec["from"],
              "reverse": {**rev, "route": spec["route"]}}, "Competing contract"),
            ({"id": "orphan", "route": "missing"}, "Unregistered forward"),
            ({"id": "orphan", "table": "missing.tsv"}, "unregistered contract table"),
            ({"id": "orphan", "reverse": {**rev, "route": "missing"}}, "unknown reverse route"),
            ({"id": "orphan", "reverse": {**rev, "table": "missing.tsv"}}, "unknown live reverse table"),
            ({"id": "wrong", "reverse": {**rev, "route": spec["route"]}}, "reverse endpoints"),
        ]:
            with self.subTest(change=change), self.assertRaisesRegex(ValueError, error):
                rules.check_contract_owners([spec, {**spec, **change}], self.live, self.edges)

    def test_all_paired_forge_rows_bind_both_tables_independently(self):
        pairs = [s for s in self.specs.values() if s["route"] == "forge-1.19.2-to-forge-1.20.1"
                 and "reverse" in s]
        self.assertEqual(len(pairs), 11)
        route = "forge-1.20.1-to-forge-1.19.2"
        rel, _ = rules.check_backend(ROOT, self.catalog, self.live[route])
        for spec in pairs:
            self.assertEqual(spec["reverse"]["route"], route)
            self.assertEqual(spec["reverse"]["table"], "class-renames.tsv")
            inverse = {**spec, "route": route, "from": spec["to"], "to": spec["from"]}
            self.assertEqual(len(rel.bind(inverse)), 1)
            with self.assertRaisesRegex(ValueError, "ambiguous type"):
                rel.bind({**inverse, "to": "other.Target"})
        # Neither the forward registry split nor the Kotlin-only backport has a paired row.
        for cid in ("minecraft.builtin-registries", "minecraft.forge1201backport.bamboo-block"):
            self.assertNotIn("reverse", self.specs[cid])

    def test_source_table_cannot_mask_another_origin_or_conflicting_target(self):
        spec = {**self.specs["minecraft.atlas-set"], "table": "a.tsv", "from": "a.A", "to": "b.B"}
        for extra in (b"other.C\tb.B", b"a.A\tother.C", b"a.A\tb.B", b"a.A\tb.B\na.A\tother.C"):
            rel = contracts.Relations()
            for item in inventory.inventory([("a.tsv", b"a.A\tb.B"), ("b.tsv", extra)], spec["route"],
                                            {"a.tsv": "type-pairs", "b.tsv": "type-pairs"}):
                rel.observe(item)
            with self.subTest(extra=extra), self.assertRaisesRegex(ValueError, "ambiguous type"):
                rel.bind(spec)

    def test_cross_table_merges_require_all_origins_and_refuse_the_inverse(self):
        for cid, arity in (("minecraft.forge189.baked-model", 4), ("minecraft.mutable-component", 7),
                           ("minecraft.forge1165.jigsaw-placement-placer", 2),
                           ("minecraft.forge1165.dirt-path-block", 2)):
            spec = self.specs[cid]
            self.assertEqual(len(spec["from"]), arity)
            self.assertEqual(spec["operation"], "merge-types")
            route = spec["route"]
            rel, _ = rules.check_backend(ROOT, self.catalog, self.live[route])
            self.assertEqual(len(rel.bind(spec)), arity)
            for change in ({"from": spec["from"][:-1]}, {"additionalTables": []},
                           {"additionalTables": ["wrong.tsv"]}, {"additionalTables": [spec["table"]]}):
                with self.subTest(cid=cid, change=change), self.assertRaises(ValueError):
                    bad = {**spec, **change}
                    contracts.project(bad, self.edges)
                    rel.bind(bad)
            with self.assertRaises(ValueError):
                contracts.project({**spec, "reverse": self.specs["minecraft.atlas-set"]["reverse"]}, self.edges)

    def test_nested_type_keys_keep_their_own_table_spelling(self):
        for cid, owner, alternate in (
            ("forge.forge1710.gui-config-entries-boolean-entry",
             "cpw.mods.fml.client.config.GuiConfigEntries.BooleanEntry",
             "cpw.mods.fml.client.config.GuiConfigEntries$BooleanEntry"),
            ("forge.forge1710.fml-handshake-message-client-hello",
             "cpw.mods.fml.common.network.handshake.FMLHandshakeMessage.ClientHello",
             "cpw.mods.fml.common.network.handshake.FMLHandshakeMessage$ClientHello"),
            ("minecraft.forge189.particle-spell-witch-factory",
             "net.minecraft.client.particle.EntitySpellParticleFX$WitchFactory",
             "net.minecraft.client.particle.EntitySpellParticleFX.WitchFactory"),
            ("minecraft.forge189.cartesian-product-product-iterator",
             "net.minecraft.util.Cartesian$Product$ProductIterator",
             "net.minecraft.util.Cartesian.Product.ProductIterator"),
        ):
            with self.subTest(contract=cid):
                spec = self.specs[cid]
                self.assertEqual(spec["from"], owner)
                rel, _ = rules.check_backend(ROOT, self.catalog, self.live[spec["route"]])
                self.assertEqual(len(rel.bind(spec)), 1)
                with self.assertRaisesRegex(ValueError, "ambiguous type"):
                    rel.bind({**spec, "from": alternate})

    def test_similar_names_cannot_cross_type_owners(self):
        route = "forge-1.16.5-to-forge-1.18.2"
        rel, _ = rules.check_backend(ROOT, self.catalog, self.live[route])
        for left_id, right_id, left_target, right_target in (
            ("world-item-properties", "item-properties",
             "net.minecraft.world.item.Item$Properties", "net.minecraft.client.renderer.item.ItemProperties"),
            ("click-event-action", "hover-event-action",
             "net.minecraft.network.chat.ClickEvent$Action", "net.minecraft.network.chat.HoverEvent$Action"),
            ("layer-light-engine", "level-light-engine",
             "net.minecraft.world.level.lighting.LayerLightEngine", "net.minecraft.world.level.lighting.LevelLightEngine"),
        ):
            with self.subTest(target=left_target):
                left = self.specs["minecraft.forge1165." + left_id]
                right = self.specs["minecraft.forge1165." + right_id]
                self.assertEqual((left["to"], right["to"]), (left_target, right_target))
                for spec, other in ((left, right), (right, left)):
                    self.assertEqual(len(rel.bind(spec)), 1)
                    with self.assertRaisesRegex(ValueError, "ambiguous type"):
                        rel.bind({**spec, "to": other["to"]})

    def test_unresolved_tag_override_has_no_reviewed_projection(self):
        # The registered TSV says Tag, but the later Kotlin class map selects TagKey.
        # Its identity entries for Tag$... also need review before binding nested owners.
        for spec in self.specs.values():
            if spec["route"] == "forge-1.16.5-to-forge-1.18.2":
                sources = spec["from"] if spec["operation"] == "merge-types" else [spec["from"]]
                for owner in [*sources, spec["to"]]:
                    self.assertNotIn(owner.partition("$")[0], {
                        "net.minecraft.tags.ITag", "net.minecraft.tags.Tag", "net.minecraft.tags.TagKey",
                    }, spec["id"])

    def test_forge_key_mapping_requires_mcp_evidence_and_excludes_both_yarn_spellings(self):
        spec = self.specs["minecraft.forge1165.key-mapping"]
        self.assertEqual(spec["from"], "net.minecraft.client.settings.KeyBinding")
        self.assertEqual(spec["to"], "net.minecraft.client.KeyMapping")
        rel, _ = rules.check_backend(ROOT, self.catalog, self.live[spec["route"]])
        self.assertEqual(len(rel.bind(spec)), 1)
        for package in ("option", "options"):
            with self.subTest(package=package), self.assertRaisesRegex(ValueError, "ambiguous type"):
                rel.bind({**spec, "from": f"net.minecraft.client.{package}.KeyBinding"})
        for row in contracts.project(spec, self.edges):
            proof = dict.fromkeys(row["requires"], True)
            self.assertEqual(contracts.classify(row, True, proof), "MATCH")
            del proof["source-namespace"]
            self.assertEqual(contracts.classify(row, True, proof), "REJECT")

    def test_all_forge1165_projections_reject_missing_namespace(self):
        specs = [s for s in self.specs.values() if s["route"] == "forge-1.16.5-to-forge-1.18.2"]
        self.assertTrue(specs)
        for spec in specs:
            with self.subTest(contract=spec["id"]):
                for row in contracts.project(spec, self.edges):
                    proof = {k: True for k in row["requires"] if k != "source-namespace"}
                    self.assertEqual(contracts.classify(row, True, proof), "REJECT", row)
                weakened = [k for k in spec["requires"] if k != "source-namespace"]
                with self.assertRaisesRegex(ValueError, "source-namespace"):
                    contracts.validate({**spec, "requires": weakened}, self.edges)

    def test_backport_choices_do_not_replace_forward_owners(self):
        registry = self.specs["forge.forge1122.registries"]
        self.assertEqual(set(registry["from"]), {
            "net.minecraftforge.fml.common.registry." + name
            for name in ("GameRegistry", "EntityRegistry", "ForgeRegistries")
        })
        _, reverse = contracts.project(registry, self.edges)
        self.assertEqual(reverse["operation"], "reject-ambiguous")
        self.assertNotIn("result", reverse)
        rel, _ = rules.check_backend(ROOT, self.catalog, self.live[registry["route"]])
        for cid, forward, backport in (
            ("i-world-info", "net.minecraft.world.storage.IWorldInfo", "net.minecraft.world.storage.IServerWorldInfo"),
            ("render-system", "com.mojang.blaze3d.systems.RenderSystem", "com.mojang.blaze3d.platform.GlStateManager"),
        ):
            with self.subTest(contract=cid):
                spec = self.specs["minecraft.forge1122." + cid]
                self.assertEqual(spec["to"], forward)
                self.assertNotIn("reverse", spec)
                with self.assertRaisesRegex(ValueError, "ambiguous type"):
                    rel.bind({**spec, "to": backport})

    def test_variant_owners_and_mixed_namespace_jigsaw_aliases(self):
        model = self.specs["minecraft.forge1165.block-model-variant"]
        data = self.specs["minecraft.forge1165.blockstate-variant"]
        self.assertEqual(model["to"], "net.minecraft.client.renderer.block.model.Variant")
        self.assertEqual(data["to"], "net.minecraft.data.models.blockstates.Variant")
        rel, _ = rules.check_backend(ROOT, self.catalog, self.live[model["route"]])
        with self.assertRaisesRegex(ValueError, "ambiguous type"):
            rel.bind({**model, "to": data["to"]})

        alias = self.specs["minecraft.forge1165.jigsaw-placement-placer"]
        self.assertEqual([Path(row["path"]).name for row in rel.bind(alias)],
                         ["class-renames.tsv", "official-1165-to-1182-classes.tsv"])
        forward, reverse = contracts.project(alias, self.edges)
        proof = dict.fromkeys(forward["requires"], True)
        self.assertEqual(contracts.classify(forward, True, proof), "MATCH")
        self.assertEqual(contracts.classify(reverse, True, proof), "REJECT")
        del proof["source-namespace"]
        self.assertEqual(contracts.classify(forward, True, proof), "REJECT")

    def test_fml_retained_owner_rows_exclude_packages_and_require_loader_proof(self):
        spec = self.specs["forge.forge1710.mod-event-handler"]
        rel = contracts.Relations()
        data = b"# retained\ncommon.Mod.EventHandler\ncommon.event.*\n"
        for item in inventory.inventory([(spec["table"], data)], spec["route"], {spec["table"]: "fml-owners"}):
            rel.observe(item)
        self.assertEqual(list(rel.types), ["cpw.mods.fml.common.Mod.EventHandler"])
        self.assertEqual(rel.bind(spec)[0]["location"], "2")
        with self.assertRaisesRegex(ValueError, "FML owner guard"):
            rel.bind({**spec, "requires": ["resolved-owner", "target-sdk", "type-reference-only"]})
        with self.assertRaisesRegex(ValueError, "Invalid FML owner"):
            list(inventory.records(spec["table"], b"common.*.Mod", "fml-owners"))
        with patch.object(rules, "backend_files", return_value=[
                ("Forge1710To189FmlImports.kt", b'private const val oldPrefix = "other."')]):
            with self.assertRaisesRegex(ValueError, "FML owner relocation drift"):
                rules.check_backend(ROOT, self.catalog, self.live[spec["route"]])

    def test_kotlin_map_is_named_literal_only_and_preserves_source_locations(self):
        row = r'    "a.Old\$Nested" to "b.New\$Nested",'
        source = 'val other = mapOf(\n    "a.Old" to "b.No",\n)\nval names = linkedMapOf(\n' + row + '\n)'
        def read(text):
            return list(inventory.kotlin_type_pairs("Pass.kt", text, "names"))
        self.assertEqual(read(source), [("5", "type-pairs", ["a.Old$Nested", "b.New$Nested"])])
        for invalid in (source + "\n" + source, source.replace("names", "unrelated"), source[:-1],
                        source.replace(row, row + "\n" + row), source.replace(row, '"a.Old" to calculate(),'),
                        source.replace(row, '"a.Old" to "$dynamic.New",'), source.replace(row, "")):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                read(invalid)

    def test_kotlin_map_requires_one_active_literal_declaration(self):
        active = 'private val TYPE_RENAMES = mapOf(\n    "a.Old" to "b.New",\n)'
        history = "/* outer /* nested */\n" + active + "\n*/"
        raw = 'val example = """\n' + active + '\n"""'
        empty = "private val TYPE_RENAMES = emptyMap<String, String>()"

        def read(source):
            return list(inventory.kotlin_type_pairs("Pass.kt", source, "TYPE_RENAMES"))

        for invalid in (history, raw, "// " + active, empty + "\n" + history,
                        empty + "\n" + active, "val TYPE_RENAMES = compute()\n" + history,
                        active.replace('"a.Old" to "b.New",', '/* "a.Old" to "b.New", */'),
                        active + "\n/* unterminated"):
            with self.subTest(source=invalid), self.assertRaises(ValueError):
                read(invalid)
        prefix = 'val text = "escaped \\" /* //" // """\n' + history + "\n" + raw + "\n"
        self.assertEqual(read(prefix + active), [(str(prefix.count("\n") + 2), "type-pairs", ["a.Old", "b.New"])])

    def test_kotlin_map_rejects_computed_continuations(self):
        active = 'val names = mapOf(\n    "a.Old" to "b.New",\n)'
        for suffix in (
                "\n    .filterValues { false }", " /* comment */ .filterKeys { false }",
                "\n/* outer /* nested */\n */ .filterKeys { false }",
                " // end?\r\n    ?.let { emptyMap() }", "?.let { emptyMap() }",
                " .filterValues { false }", ".toMutableMap()", '.plus("x" to "y")',
                ' + ("x" to "y")', '\n+ ("x" to "y")', '\n- "a.Old"',
                " as Map<String, String>", "\nas Map<String, String>",
                "\nlet { emptyMap() }", "\napply { clear() }", "\nalso { clear() }",
                "\nrun { emptyMap() }", "\ncustomInfix other", "\n{ false }", "\nvalLike other"):
            with self.subTest(suffix=suffix), self.assertRaisesRegex(ValueError, "Computed type map"):
                next(inventory.kotlin_type_pairs("Pass.kt", active + suffix, "names"))

    def test_kotlin_map_accepts_only_complete_literal_initializers(self):
        active = 'val names = linkedMapOf(\n    "a.Old" to "b.New",\n)'
        for suffix in ("", " // done", " /* outer /* nested */ */", "; val next = 1", "\n}",
                       "\nval next = 1", " // done\r\n    private const val NEXT = 1",
                       "\n/* outer /* nested */ */\nprivate fun next() = 1"):
            with self.subTest(suffix=suffix):
                self.assertEqual(list(inventory.kotlin_type_pairs("Pass.kt", active + suffix, "names")),
                                 [("2", "type-pairs", ["a.Old", "b.New"])])

    def test_kotlin_map_rejects_getters_before_emitting_pairs(self):
        for factory in ("mapOf", "linkedMapOf"):
            active = f'val names = {factory}(\n    "a.Old" to "b.New",\n)'
            for suffix in (
                    "; get() = field.filterValues { false }", "; /* c */ get() = emptyMap()",
                    "\n    get() = emptyMap()", "; // comment\r\n    get() = emptyMap()",
                    "\n/* outer /* nested */ */ get /* comment */ () { return emptyMap() }",
                    '\n@Suppress("unused")\nget() = emptyMap()', '; @Deprecated("old") get() = field',
                    "\n@JvmField", '\n@Suppress("unused")\n.filterValues { false }',
                    '\n@Suppress("unused"\nval next = 1'):
                with self.subTest(factory=factory, suffix=suffix), self.assertRaisesRegex(
                        ValueError, "Computed type map"):
                    next(inventory.kotlin_type_pairs("Pass.kt", active + suffix, "names"))

    def test_kotlin_map_accepts_annotated_declarations(self):
        for factory in ("mapOf", "linkedMapOf"):
            active = f'val names = {factory}(\n    "a.Old" to "b.New",\n)'
            for suffix in (
                    ";", "; /* done */\n}", '\n@Suppress("unused")\nprivate val next = 1',
                    "\n@JvmField val next = 1", '; @Suppress("unused") fun get() = 1',
                    '\r\n@kotlin.Suppress("unused") /* c */ @JvmField\r\nval next = 1',
                    '\n@get:Deprecated("old", ReplaceWith("other()"))\nval next = 1'):
                with self.subTest(factory=factory, suffix=suffix):
                    self.assertEqual(list(inventory.kotlin_type_pairs("Pass.kt", active + suffix, "names")),
                                     [("2", "type-pairs", ["a.Old", "b.New"])])

    def test_forge1201_backend_rejects_filtered_type_renames(self):
        route = "forge-1.20.1-to-forge-1.19.2"
        original = rules.backend_files

        def mutated(root, folder):
            for path, data in original(root, folder):
                if Path(path).name == "Forge1201TypeAndMemberRewriters.kt":
                    start = data.index(b"private val TYPE_RENAMES = mapOf(")
                    end = data.index(b")", start) + 1
                    data = data[:end] + suffix + data[end:]
                yield path, data

        with patch.object(rules, "backend_files", mutated):
            for suffix in (b"\n        .filterValues { false }", b"; get() = field.filterValues { false }",
                           b"; /* c */ get() = emptyMap()", b"\n        get() = emptyMap()"):
                with self.subTest(suffix=suffix), self.assertRaisesRegex(
                        ValueError, r"Computed type map .*Forge1201TypeAndMemberRewriters\.kt/TYPE_RENAMES"):
                    rules.check_backend(ROOT, self.catalog, self.live[route])
            suffix = b'\n    @Suppress("unused")'
            rel, _ = rules.check_backend(ROOT, self.catalog, self.live[route])
            self.assertEqual(len(rel.bind(self.specs["minecraft.forge1201backport.bamboo-block"])), 1)

    def test_reverse_tsv_cannot_replace_commented_kotlin_pair(self):
        rev = self.specs["minecraft.atlas-set"]["reverse"]
        pair = rev["evidence"][0].encode()
        original = rules.backend_files

        def without_pair(root, folder):
            for path, data in original(root, folder):
                if Path(path).name == rev["source"]:
                    self.assertEqual(data.count(pair), 1)
                    data = data.replace(pair, b"// " + pair)
                yield path, data

        with patch.object(rules, "backend_files", without_pair):
            with self.assertRaisesRegex(ValueError, r"minecraft\.atlas-set: wrong table"):
                rules.review(ROOT, route=rev["route"])

    def test_fabric_namespaces_and_pass_boundaries(self):
        first = self.specs["fabric.fabric1201.food-component"]
        second = self.specs["fabric.fabric1211.food-properties"]
        self.assertEqual(first["to"], second["from"])
        self.assertEqual(self.edges[first["route"]]["to"], self.edges[second["route"]]["from"])
        self.assertEqual(second["to"], "net.minecraft.world.food.FoodProperties")
        route = second["route"]
        rel, _ = rules.check_backend(ROOT, self.catalog, self.live[route])
        for spec in self.specs.values():
            if spec["route"].startswith("fabric-"):
                self.assertIn("source-namespace", spec["requires"])
                self.assertNotIn("reverse", spec)
        with self.assertRaisesRegex(ValueError, "namespace guard"):
            rel.bind({**second, "requires": ["type-reference-only", "resolved-owner", "target-sdk"]})
        with self.assertRaisesRegex(ValueError, "intermediate Fabric"):
            rel.bind({**second, "from": "net.minecraft.util.Identifier",
                      "to": "net.minecraft.resources.ResourceLocation"})
        self.assertNotIn("net.minecraft.util.Identifier",
                         [s["from"] for s in self.specs.values() if s["route"] == route])
        self.assertIn("fabric-1.19.2-to-fabric-1.20.1", self.live)
        self.assertNotIn("fabric-1.20.1-to-fabric-1.19.2", self.edges)
        forward = "fabric-1.18.2-to-fabric-1.19.2"
        _, summary = rules.check_backend(ROOT, self.catalog, self.live[forward])
        self.assertEqual(self.catalog.routes[forward]["status"], "EXPERIMENTAL")
        self.assertEqual(summary["entries"]["type-pairs"], 35)
        self.assertNotIn("fabric-1.19.2-to-fabric-1.18.2", self.edges)
        self.assertNotIn("fabric-26.1.2-to-fabric-26.2", self.edges)
        self.assertNotIn("fabric-26.2-to-fabric-26.1.2", self.edges)

    def test_composed_shadow_requires_both_literal_stages_and_their_evidence(self):
        route = "fabric-1.21.1-to-fabric-26.1.2"
        rel, _ = rules.check_backend(ROOT, self.catalog, self.live[route])
        path = ROOT / "docs/rules/unified" / (route + ".unified-v2.json")
        doc = inventory.read_json(path.read_bytes())
        rule, = [r for r in doc["rules"] if r["kind"] == "TYPE_RENAME"
                 and r["target"]["owner"] == "net.minecraft.resources.Identifier"]
        first, = rel.types["net.minecraft.util.Identifier"]
        mid = "net.minecraft.resources.ResourceLocation"
        self.assertTrue(contracts._matches_fabric_pass_chain(rel, rule, first, mid))
        for change in ({"evidence": rule["evidence"][:1]}, {"target": {"owner": "wrong.Target"}},
                       {"additionalSources": []}, {"reversibility": "GUARDED"},
                       {"contractId": "fabric.fabric1211.identifier"}):
            with self.subTest(change=change):
                self.assertFalse(contracts._matches_fabric_pass_chain(rel, {**rule, **change}, first, mid))

    def test_conflict_detection_keeps_corroboration_and_rejects_same_table_conflicts(self):
        rel = contracts.Relations()
        for name, target in (("a.tsv", "b.B"), ("b.tsv", "b.B"), ("c.tsv", "c.C")):
            for row in inventory.inventory([(name, f"a.A\t{target}".encode())], "fixture", {name: "type-pairs"}):
                rel.observe(row)
            if target == "b.B":
                self.assertEqual(rel.conflicting_types(), {})
        self.assertEqual(rel.conflicting_types(), {"a.A": {"a.tsv": "b.B", "b.tsv": "b.B", "c.tsv": "c.C"}})
        rel.observe({**row, "value": ["a.A", "d.D"]})
        with self.assertRaisesRegex(ValueError, "Conflicting rows within a table"):
            rel.conflicting_types()

    def test_pending_drift_is_exact_and_cannot_bind_either_answer(self):
        key = "forge-1.18.2-to-forge-1.19.2"
        desc = self.live[key]
        rel, summary = rules.check_backend(ROOT, self.catalog, desc)
        conflicts = summary["pendingTypeConflicts"]
        self.assertEqual(len(conflicts), 1)
        source, targets = next(iter(conflicts.items()))
        for table, target in targets.items():
            with self.assertRaisesRegex(ValueError, "ambiguous type"):
                rel.bind({**self.specs["forge.entity-join-level-event"], "table": table,
                          "from": source, "to": target})
        with self.assertRaisesRegex(ValueError, "type conflict declaration"):
            rules.check_backend(ROOT, self.catalog, {**desc, "pendingTypeConflicts": {}})

    def test_1181_and_1182_share_a_version_step_but_never_a_contract(self):
        dev = self.dev["forge-1.18.1-to-forge-1.19.2"]
        live = self.specs["forge.entity-join-level-event"]
        edge = self.edges[live["route"]]
        self.assertEqual(dev["to"], edge["to"])
        self.assertNotEqual(dev["from"], edge["from"])
        with self.assertRaisesRegex(ValueError, "Unregistered forward"):
            rules.check_contract_owners([{**live, "route": dev["id"]}], self.live, self.edges)
        inverse = {**dev, "from": dev["to"], "to": dev["from"]}
        ref = {"route": "wrong-sdk", "source": "Reverse.kt", "evidence": ["token"]}
        with self.assertRaisesRegex(ValueError, "reverse endpoints"):
            contracts.project({**live, "reverse": ref}, {**self.edges, "wrong-sdk": inverse})


if __name__ == "__main__":
    unittest.main()
