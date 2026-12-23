import copy
import json
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import verify_dimension_gate as gate
from dimension_fixtures import log_text, report_for


class WorldGatesTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.jar = self.root / "candidate.jar"
        self.log = self.root / "client.log"
        self.game = self.root / "game.log"
        self.dimension = "aether:the_aether"
        self.mob = "aether:sheepuff"
        with zipfile.ZipFile(self.jar, "w") as jar:
            jar.writestr("data/aether/dimension/the_aether.json", "{}")
            jar.writestr("data/aether/dimension_type/other.json", "{}")
        self.visits = report_for([self.dimension])
        self.visits["visits"][self.dimension]["naturalMobs"][self.mob] = dict(
            aiEnabled=True, uuid="12345678-1234-4444-8888-abcdef012345", ticks=41, spawnReason="NATURAL")
        self.inventory = dict(BLOCK=["aether:soil"], ITEM=["aether:wand"], MOB=[self.mob])
        self.samples = {
            "BLOCK/aether:soil": dict(clientLoaded=True, placed="aether:soil"),
            "ITEM/aether:wand": dict(clientLoaded=True, held=True, onGround=True, inputs=["ATTACK_AIR", "ATTACK_BLOCK", "ATTACK_ENTITY",
                                            "USE_AIR", "USE_ENTITY", "USE_BLOCK"],
                                    serverTicks=8, uuid="11111111-2222-4333-8444-555555555555"),
            "MOB/aether:sheepuff": dict(clientLoaded=True, serverTicks=8, uuid="aaaa1111-2222-4333-8444-555555555555")
        }
        self.manifest = dict(targetModId="aether", expectedRegisteredItemIds=["aether:soil", "aether:wand"])

    def transcript(self, visits=None, samples=None):
        records = self.samples if samples is None else samples
        namespace = self.manifest["targetModId"]
        lines = [log_text(visits if visits is not None else self.visits),
                 f"[ModPorterContent] BEGIN {namespace} " + json.dumps(self.inventory)]
        for key, sample in records.items():
            lines.append("[ModPorterContent] CHECK " + key.replace("/", " ", 1))
            lines.append(f"[ModPorterContent] OK {key} " + json.dumps(sample))
        lines.append(f"[ModPorterContent] RESTORED {namespace} {self.visits['player']}")
        lines.append(f"[ModPorterContent] PASS {namespace} {len(records)}")
        return "\n".join(lines) + "\n"

    def check(self, text, game=None):
        self.log.write_text(text, encoding="utf-8")
        self.game.write_text(text if game is None else game, encoding="utf-8")
        return gate.verify([self.log, self.game], [self.jar], manifest=self.manifest)

    def test_requires_exact_dimension_and_every_live_item_and_mob(self):
        proof = self.check(self.transcript())
        self.assertEqual(proof["expectedDimensions"], [self.dimension])
        self.assertEqual(proof["worldContent"]["observations"], self.samples)
        with self.assertRaisesRegex(ValueError, "absent from the running server"):
            self.check(self.transcript(visits=report_for()))
        for missing in self.samples:
            incomplete = {key: value for key, value in self.samples.items() if key != missing}
            with self.subTest(missing=missing), self.assertRaisesRegex(ValueError, "Missing registered content"):
                self.check(self.transcript(samples=incomplete))

    def test_rejects_a_warning_or_crash_on_either_side_during_transition(self):
        text = self.transcript()
        for failure in ("[Server thread/WARN] [world]: missing biome", "[Render thread/ERROR] [renderer]: exception",
                        "[Server thread/FATAL] [minecraft]: Ticking entity"):
            bad = text.replace("[ModPorterDimensions] SERVER", failure + "\n[ModPorterDimensions] SERVER")
            for console, game in ((text, bad), (bad, text)):
                with self.subTest(failure=failure), self.assertRaisesRegex(ValueError, "warning or error"):
                    self.check(console, game)

    def test_dropped_item_held_item_and_both_inputs_are_independent(self):
        for name in ("held", "onGround", "clientLoaded", "inputs", "serverTicks"):
            samples = copy.deepcopy(self.samples)
            samples["ITEM/aether:wand"].pop(name)
            with self.subTest(missing=name), self.assertRaises(ValueError):
                self.check(self.transcript(samples=samples))
        self.manifest["expectedRegisteredItemIds"].append("aether:lost_item")
        with self.assertRaisesRegex(ValueError, "source item registry differ"):
            self.check(self.transcript())

    def test_every_native_target_and_restored_player_are_required(self):
        for i in range(6):
            samples = copy.deepcopy(self.samples)
            samples["ITEM/aether:wand"]["inputs"].pop(i)
            with self.subTest(missing=i), self.assertRaisesRegex(ValueError, "interaction targets"):
                self.check(self.transcript(samples=samples))
        marker = "[ModPorterContent] RESTORED aether " + self.visits["player"]
        with self.assertRaisesRegex(ValueError, "restoration"):
            self.check(self.transcript().replace(marker, ""))
        with self.assertRaisesRegex(ValueError, "Player changed"):
            self.check(self.transcript().replace(marker, marker[:-1] + "2"))
        with self.assertRaisesRegex(ValueError, "In-world registry error"):
            self.check(self.transcript().replace(marker, "[Render thread/ERROR] item use failed\n" + marker))

    def test_summoned_creatures_require_the_real_item_as_well_as_live_ticks(self):
        self.inventory["MOB"] = ["aether:cloud_minion"]
        self.inventory["ITEM"] = ["aether:cloud_staff"]
        self.manifest["expectedRegisteredItemIds"] = ["aether:soil", "aether:cloud_staff"]
        self.samples["ITEM/aether:cloud_staff"] = self.samples.pop("ITEM/aether:wand")
        mob = self.samples.pop("MOB/aether:sheepuff")
        self.samples["MOB/aether:cloud_minion"] = mob
        with self.assertRaisesRegex(ValueError, "Missing native summoning"):
            self.check(self.transcript())
        mob["spawnItem"] = "aether:cloud_staff"
        self.assertTrue(self.check(self.transcript())["passed"])

    def test_item_backed_entities_require_the_real_block_interaction_and_synced_stack(self):
        item, creature = "create:cardboard_package_12x10", "create:package"
        self.manifest = dict(targetModId="create", expectedRegisteredItemIds=[item])
        self.inventory = dict(BLOCK=[], ITEM=[item], MOB=[creature])
        mob = dict(self.samples["MOB/aether:sheepuff"], spawnItem=item)
        drop = dict(self.samples["ITEM/aether:wand"], dropType=creature, dropStackSynced=True)
        self.samples = {"ITEM/" + item: drop, "MOB/" + creature: mob}
        with self.assertRaisesRegex(ValueError, "Missing block use"):
            self.check(self.transcript())
        mob.update(spawnInput="USE_BLOCK", spawnStackSynced=False)
        with self.assertRaisesRegex(ValueError, "Missing block use"):
            self.check(self.transcript())
        mob["spawnStackSynced"] = True
        self.assertTrue(self.check(self.transcript())["passed"])
        mob["spawnInput"] = "USE_AIR"
        with self.assertRaisesRegex(ValueError, "Missing block use"):
            self.check(self.transcript())

    def test_stationary_collision_never_replaces_the_ground_or_held_observation(self):
        sample = self.samples["ITEM/aether:wand"]
        sample["floorContact"] = "NATIVE_MOVE_NO_DISPLACEMENT"
        self.assertTrue(self.check(self.transcript())["passed"])
        for changes in (dict(onGround=False), dict(held=False), dict(floorContact="NO_GRAVITY"),
                        dict(replacement={}), dict(dropType="minecraft:cow")):
            self.samples["ITEM/aether:wand"] = dict(sample, **changes)
            with self.assertRaises(ValueError):
                self.check(self.transcript())

    def test_custom_drop_requires_matching_entity_stack_and_regular_interactions(self):
        item = "create:cardboard_package_10x12"
        self.manifest = dict(targetModId="create", expectedRegisteredItemIds=[item])
        self.inventory = dict(BLOCK=[], ITEM=[item], MOB=[])
        observation = self.samples["ITEM/aether:wand"]
        self.samples = {"ITEM/" + item: observation}
        with self.assertRaisesRegex(ValueError, "Missing native drop"):
            self.check(self.transcript())
        observation.update(dropType="create:package", dropStackSynced=True)
        self.assertTrue(self.check(self.transcript())["passed"])
        for changes in (dict(dropType="minecraft:item"), dict(dropStackSynced=False), dict(onGround=False),
                        dict(held=False), dict(inputs=["USE_BLOCK"])):
            self.samples["ITEM/" + item] = dict(observation, **changes)
            with self.assertRaises(ValueError):
                self.check(self.transcript())

    def test_attachment_requires_the_persisted_target_on_the_declared_host(self):
        item = "create:metal_bracket"
        self.manifest = dict(targetModId="create", expectedRegisteredItemIds=[item])
        self.inventory = dict(BLOCK=[item], ITEM=[], MOB=[])
        block = dict(clientLoaded=True, placed=item, attachedTo="create:shaft", attachmentStateKey="Bracket")
        self.samples = {"BLOCK/" + item: block}
        self.assertTrue(self.check(self.transcript())["passed"])
        for changes in (dict(placed="create:shaft"), dict(attachedTo=item), dict(attachmentStateKey="Other")):
            self.samples["BLOCK/" + item] = dict(block, **changes)
            with self.assertRaisesRegex(ValueError, "Missing native attached state"):
                self.check(self.transcript())

    def test_configured_placement_requires_changed_synchronized_item(self):
        item = "create:factory_gauge"
        self.manifest = dict(targetModId="create", expectedRegisteredItemIds=[item])
        self.inventory = dict(BLOCK=[item], ITEM=[], MOB=[])
        block = dict(clientLoaded=True, placed=item, primedBy="create:stock_ticker", primedStackSynced=True)
        self.samples = {"BLOCK/" + item: block}
        self.assertTrue(self.check(self.transcript())["passed"])
        for changes in (dict(primedStackSynced=False), dict(primedBy=item), dict(placed="create:stock_ticker")):
            self.samples["BLOCK/" + item] = dict(block, **changes)
            with self.assertRaisesRegex(ValueError, "Missing synchronized first use"):
                self.check(self.transcript())

    def test_secondary_use_placement_must_be_confirmed(self):
        item = "create:clipboard"
        self.manifest = dict(targetModId="create", expectedRegisteredItemIds=[item])
        self.inventory = dict(BLOCK=[item], ITEM=[], MOB=[])
        block = dict(clientLoaded=True, placed=item)
        self.samples = {"BLOCK/" + item: block}
        with self.assertRaisesRegex(ValueError, "Missing sneak placement"):
            self.check(self.transcript())
        block["sneakPlacement"] = True
        self.assertTrue(self.check(self.transcript())["passed"])

    def test_in_place_placement_requires_original_and_result_and_native_use(self):
        item = "create:cart_assembler"
        self.manifest = dict(targetModId="create", expectedRegisteredItemIds=[item])
        self.inventory = dict(BLOCK=[item], ITEM=[], MOB=[])
        valid = dict(clientLoaded=True, placed=item, convertedFrom="minecraft:rail", conversionInput="USE_BLOCK")
        self.samples = {"BLOCK/" + item: valid}
        self.assertTrue(self.check(self.transcript())["passed"])
        for changes in (dict(placed="minecraft:rail"), dict(convertedFrom=item), dict(conversionInput="USE_AIR")):
            self.samples["BLOCK/" + item] = dict(valid, **changes)
            with self.assertRaisesRegex(ValueError, "Missing in-place block use"):
                self.check(self.transcript())

    def test_link_item_must_connect_both_ends_with_the_declared_result(self):
        item = "create:belt_connector"
        self.manifest = dict(targetModId="create", expectedRegisteredItemIds=[item])
        self.inventory = dict(BLOCK=[item], ITEM=[], MOB=[])
        block = dict(clientLoaded=True, placed="create:belt")
        self.samples = {"BLOCK/" + item: block}
        with self.assertRaisesRegex(ValueError, "Missing native two-point placement"):
            self.check(self.transcript())
        block["linkedAnchors"] = 2
        self.assertTrue(self.check(self.transcript())["passed"])
        block["placed"] = "create:shaft"
        with self.assertRaisesRegex(ValueError, "Missing native two-point placement"):
            self.check(self.transcript())

    def test_supported_placements_require_the_verified_fixture_and_real_target(self):
        item = "create:andesite_tunnel"
        self.manifest = dict(targetModId="create", expectedRegisteredItemIds=[item])
        self.inventory = dict(BLOCK=[item], ITEM=[], MOB=[])
        block = dict(clientLoaded=True, placed=item)
        self.samples = {"BLOCK/" + item: block}
        with self.assertRaisesRegex(ValueError, "Missing verified placement support"):
            self.check(self.transcript())
        block["supportLayout"] = "create:horizontal_belt"
        self.assertTrue(self.check(self.transcript())["passed"])
        block["supportLayout"] = "unverified"
        with self.assertRaisesRegex(ValueError, "Missing verified placement support"):
            self.check(self.transcript())

    def test_disabled_spawner_is_a_persistent_block_and_its_mob_is_still_required(self):
        # TeamTwilight/twilightforest@1bc3a4c21213bc443967e92125613cb9ef47891e
        # FinalBossSpawnerBlockEntity.spawnMyBoss returns false. BossSpawnerBlockEntity.tick
        # consumes a spawner only when that method succeeds.
        spawner = "twilightforest:final_boss_boss_spawner"
        mob = "twilightforest:plateau_boss"
        self.manifest = dict(targetModId="twilightforest", expectedRegisteredItemIds=[spawner])
        self.inventory = dict(BLOCK=[spawner], ITEM=[], MOB=[mob])
        self.samples = {f"BLOCK/{spawner}": dict(clientLoaded=True, placed=spawner),
                        f"MOB/{mob}": self.samples["MOB/aether:sheepuff"]}
        self.assertTrue(self.check(self.transcript())["passed"])
        self.samples[f"BLOCK/{spawner}"].update(spawnedType=mob, ticksResumed=True,
                                                spawnedUuids=["12345678-1111-4444-8888-999999999999"])
        with self.assertRaisesRegex(ValueError, "Unapproved placement"):
            self.check(self.transcript())
        del self.samples[f"MOB/{mob}"]
        with self.assertRaisesRegex(ValueError, "Missing registered content"):
            self.check(self.transcript())

    def test_consuming_blocks_require_placement_and_all_resulting_creatures(self):
        from unittest.mock import patch
        policy = json.loads(gate.POLICY.read_text(encoding="utf-8"))
        policy["consumedPlacements"]["aether:soil"] = {"entity": self.mob, "count": 2}
        configured = self.root / "policy.json"
        configured.write_text(json.dumps(policy), encoding="utf-8")
        block = self.samples["BLOCK/aether:soil"]
        with patch.object(gate, "POLICY", configured):
            with self.assertRaisesRegex(ValueError, "native placement effect"):
                self.check(self.transcript())
            block.update(spawnedType=self.mob, ticksResumed=True,
                         spawnedUuids=["11111111-1111-4444-8888-999999999999"] * 2)
            with self.assertRaisesRegex(ValueError, "native placement effect"):
                self.check(self.transcript())
            block["spawnedUuids"][1] = "11111111-1111-4444-8888-999999999998"
            self.assertTrue(self.check(self.transcript())["passed"])
            block["ticksResumed"] = False
            with self.assertRaisesRegex(ValueError, "native placement effect"):
                self.check(self.transcript())
        with self.assertRaisesRegex(ValueError, "Unapproved placement"):
            self.check(self.transcript())

    def test_companion_is_additional_to_the_independent_registry_checks(self):
        self.inventory["MOB"] = ["aether:owner", "aether:sheepuff"]
        self.samples["MOB/aether:owner"] = dict(clientLoaded=True, serverTicks=5,
                                                 uuid="99999999-1111-4444-8888-999999999999")
        policy = json.loads(gate.POLICY.read_text(encoding="utf-8"))
        policy["companionMobs"][self.mob] = "aether:owner"
        policy_file = self.root / "policy.json"
        policy_file.write_text(json.dumps(policy), encoding="utf-8")
        from unittest.mock import patch
        with patch.object(gate, "POLICY", policy_file):
            with self.assertRaisesRegex(ValueError, "Missing live companion"):
                self.check(self.transcript())
            mob = self.samples["MOB/aether:sheepuff"]
            mob.update(companion="aether:owner", companionUuid=mob["uuid"])
            with self.assertRaisesRegex(ValueError, "Missing live companion"):
                self.check(self.transcript())
            mob.update(companionUuid="11111111-1111-4444-8888-999999999999")
            self.assertTrue(self.check(self.transcript())["passed"])

    def test_an_origin_record_cannot_waive_a_functional_warning(self):
        import hashlib
        text = self.transcript()
        warning = "[Render thread/WARN] [minecraft/SoundEngine]: Missing sound for event: aether:existing"
        marker = "[Server thread/INFO] [ModPorterDimensions] SERVER"
        log = self.root / "example-runClientWorld.log"
        origin = log.with_name(log.name + ".origins.json")
        reviewed = text.replace(marker, warning + "\n" + marker)
        line = str(reviewed.splitlines().index(warning) + 1)

        def bind(content):
            log.write_text(content, encoding="utf-8")
            record = {"policy": gate.vanilla.POLICY, "sha256": hashlib.sha256(log.read_bytes()).hexdigest(),
                      line: "source-inherited missing sound definition warning (aether:existing)"}
            origin.write_text(json.dumps(record), encoding="utf-8")

        bind(reviewed)
        with self.assertRaisesRegex(ValueError, "warning or error"):
            gate.verify([log], [self.jar], manifest=self.manifest)
        log.write_text(reviewed + "\n", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "different log bytes"):
            gate.verify([log], [self.jar])
        for text in (reviewed.replace(warning, warning + "\n" + warning),
                     reviewed.replace(warning, "[Server thread/FATAL] Ticking entity"),
                     reviewed.replace(warning, "[Render thread/ERROR] Failed to create screen for menu type: aether:test")):
            bind(text)
            with self.assertRaisesRegex(ValueError, "warning or error"):
                gate.verify([log], [self.jar])

    def test_a_clean_flag_or_ordinary_host_note_cannot_waive_dimension_warnings(self):
        import hashlib
        text = self.transcript().replace("[ModPorterDimensions] SERVER",
                                         "[Server thread/WARN] missing biome\n[ModPorterDimensions] SERVER")
        self.log.write_text(text, encoding="utf-8")
        self.game.write_text(text, encoding="utf-8")
        digest = hashlib.sha256(self.log.read_bytes()).hexdigest()
        audit = dict(runtimeWarningPolicy=gate.vanilla.POLICY, logSha256=digest, gameLog=dict(sha256=digest),
                     passed=True, findingCount=0, allowedConditions=[dict(line=3, conditionId="host-warning")])
        with self.assertRaisesRegex(ValueError, "warning or error"):
            gate.verify([self.log, self.game], [self.jar], harness={}, audit=audit)

    def test_native_key_events_cannot_cover_a_missing_menu_screen(self):
        valid = self.transcript()
        for log in ["[Render thread/WARN] [minecraft/MenuScreens]: Failed to create screen for menu type: aether:book",
                    "[Render thread/ERROR] [renderer]: frame failed"]:
            marked = valid.replace("[ModPorterContent] OK ITEM/", log + "\n[ModPorterContent] OK ITEM/")
            with self.assertRaisesRegex(ValueError, "In-world registry error"):
                self.check(valid, marked)

    def test_requires_real_mob_ticks_and_an_actual_block(self):
        for value in (dict(aiEnabled=False), dict(ticks=0), dict(spawnReason="COMMAND")):
            visits = copy.deepcopy(self.visits)
            visits["visits"][self.dimension]["naturalMobs"][self.mob].update(value)
            with self.subTest(value=value), self.assertRaisesRegex(ValueError, "Invalid natural mob"):
                self.check(self.transcript(visits))
        self.samples["BLOCK/aether:soil"]["placed"] = "minecraft:air"
        with self.assertRaisesRegex(ValueError, "Missing actual placement"):
            self.check(self.transcript())

    def test_zero_content_still_requires_a_runtime_inventory_and_complete_proof(self):
        with self.assertRaisesRegex(ValueError, "No complete in-world"):
            self.check(log_text(self.visits))
        with self.assertRaisesRegex(ValueError, "No complete native dimension"):
            self.check("[ModPorterContent] PASS aether 0")
