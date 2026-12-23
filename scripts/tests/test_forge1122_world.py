"""Mutation tests for the reader only. Test data is never runtime proof."""
import copy
import json
from pathlib import Path
import sys
import tempfile
import unittest
import uuid

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import verify_forge1122_world as reader


class PlacementReaderTest(unittest.TestCase):
    def setUp(self):
        self.id = "example:sample"
        self.session = uuid.uuid4().hex
        self.payload = dict(item=self.id, expected=self.id, placed=self.id,
                            before="minecraft:air", position=[4, 31, 2], actor=str(uuid.uuid4()),
                            hand="MAIN_HAND", face="UP", useEvents=1, placeEvents=1,
                            serverState=self.id + "[state=default]", serverTicks=12)
        self.server = dict(self.payload, result="SUCCESS", consumed=True,
                           actorKind="ForgeFakePlayer",
                           dispatch="PlayerInteractionManager.processRightClickBlock")
        self.integrated = dict(self.payload, actorKind="IntegratedPlayer",
                               dispatch="KeyBinding.rightClickMouse", hit="BLOCK", clientLoaded=True,
                               clientBefore="minecraft:air", clientState=self.payload["serverState"])

    def test_failed_class_patches_and_model_lookup_are_fatal_even_when_logged_at_warn(self):
        for message in ("Patching Class EntityPlayer FAILED!",
                        "java.lang.NoSuchMethodException: net.minecraftforge.client.model.ModelLoader$VanillaModelWrapper.<init>()",
                        "Encountered issue while trying to load model, trying fallback."):
            warning = "[08:00:01] [Client thread/WARN] [example]: " + message
            with self.assertRaises(ValueError):
                reader.verify_client_log_alarms(warning + "\nMODPORTER1122_CLIENT_TARGET_OK example", "example", "candidate.jar")
        self.assertIsNone(reader.verify_client_log_alarms(
            "[main/INFO] [sample]: Patching Class EntityPlayer done\nMODPORTER1122_CLIENT_TARGET_OK example",
            "example", "candidate.jar"))

    def test_cannot_substitute_the_lanes(self):
        reader.validate(self.id, self.server, False)
        reader.validate(self.id, self.integrated, True)
        with self.assertRaises((KeyError, ValueError)):
            reader.validate(self.id, self.server, True)
        with self.assertRaises((KeyError, ValueError)):
            reader.validate(self.id, self.integrated, False)
        with self.assertRaises(ValueError):
            reader.validate(self.id, dict(self.server, clientState=self.payload["serverState"]), False)

    def test_exact_actor_event_and_state_are_required(self):
        bad = {"clientState": self.id + "[state=changed]", "clientBefore": self.id,
               "clientLoaded": 1, "dispatch": "setBlockState", "actorKind": "ForgeFakePlayer",
               "serverBefore": "minecraft:stone", "placeEvents": 2, "useEvents": True, "position": [4, True, 2],
               "face": "DOWN", "serverTicks": 9, "hand": "OFF_HAND", "expected": "example:other"}
        for key, value in bad.items():
            with self.subTest(key=key), self.assertRaises(ValueError):
                sample = copy.deepcopy(self.integrated)
                sample["before" if key == "serverBefore" else key] = value
                reader.validate(self.id, sample, True)

    def test_server_log_requires_cleanup_and_no_prior_errors(self):
        pin = "1" * 64
        prefix = reader.ACTION
        rows = [
            f"{prefix}BEGIN example {pin} {self.session} " +
            json.dumps(dict(BLOCK=[self.id], ITEM=[], MOB=[])),
            f"{prefix}PLACED {self.id} " + json.dumps(self.server),
            f"{prefix}RESTORED {self.session} 1", "Stopping server", "Saving worlds",
        ]
        with tempfile.TemporaryDirectory() as work:
            path = Path(work) / "parser-unit-test.txt"

            def read(lines):
                path.write_text("\n".join(lines), encoding="utf-8")
                return reader._server(path, "example", pin, self.session)

            self.assertEqual(read(rows)["client"], "NOT_RUN")
            for bad in (rows[1:], rows[0:1] + rows[2:], rows[:2] + rows[3:], rows[:-1],
                        rows + rows[1:2], ["[Server thread/ERROR] incomplete recipe"] + rows,
                        ["[ModPorterContent] PASS example 1"] + rows):
                with self.assertRaises(ValueError):
                    read(bad)

    def test_launch_binding_rejects_stale_plan_and_changed_world(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            mod = root / "mods" / "test-file.jar"
            mod.parent.mkdir()
            mod.write_bytes(b"unit-test marker; not an executable")
            plan_file = root / "launch-plan.json"
            inputs_file = root / "inputs.json"
            inputs_file.write_text("{}", encoding="utf-8")
            state = root / ("qa1122-" + self.session) / "level.dat"
            state.parent.mkdir()
            state.write_bytes(b"unit-test marker; not a world")
            args = ["-Dmodporter.probe." + name + "=" + value for name, value in (
                ("target", "example"), ("root", str(root)), ("sha256", reader.sha(mod)),
                ("session", self.session), ("role", "dedicated"))]
            plan = dict(session=self.session, gameDir=str(root), jvmArgs=args, role="dedicated",
                        mods={mod.name: reader.sha(mod)})
            plan_file.write_text(json.dumps(plan), encoding="utf-8")
            record = dict(role="dedicated", launchPlanSha256=reader.sha(plan_file),
                          artifactSha256=reader.sha(mod), inputsSha256=reader.sha(inputs_file),
                          worldSha256=reader.sha(state), adapterSha256="1"*64)
            def check():
                return reader.check_plan(root, record, "example", "dedicated", self.session)
            self.assertEqual(check(), record["launchPlanSha256"])
            for source in (mod, plan_file, state, inputs_file):
                data = source.read_bytes()
                source.write_bytes(data + b" ")
                with self.assertRaises(ValueError):
                    check()
                source.write_bytes(data)
            with self.assertRaises(ValueError):
                reader.check_plan(root, record, "example", "integrated", self.session)

    def test_no_relaunch_of_changed_or_incomplete_evidence(self):
        import run_forge1122_world as runner
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            locked = root / "inputs.json"
            locked.write_text('{"namespace":"before"}', encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Evidence inputs differ"):
                runner.recheck(root, "integrated", "example", None, None, None, dict(namespace="after"))
            with self.assertRaises(FileNotFoundError):
                runner.recheck(root, "integrated", "example", None, None, None, dict(namespace="before"))

    def test_empty_block_mode_is_opt_in_and_requires_restored_summary(self):
        pin = "2" * 64
        prefix = reader.ACTION
        rows = [
            f"{prefix}BEGIN example {pin} {self.session} " +
            json.dumps(dict(BLOCK=[], ITEM=["example:item_a"], MOB=[])),
            f"{prefix}RESTORED {self.session} 0", "Stopping server", "Saving worlds",
        ]
        with tempfile.TemporaryDirectory() as work:
            path = Path(work) / "item-only.txt"
            path.write_text("\n".join(rows), encoding="utf-8")
            with self.assertRaises(ValueError):
                reader._server(path, "example", pin, self.session)
            parsed = reader._server(path, "example", pin, self.session, allow_empty_blocks=True)
            self.assertEqual(parsed["inventory"]["ITEM"], ["example:item_a"])

    def test_expected_canceled_drop_is_opt_in_and_strict(self):
        import verify_world_content as content
        sample = dict(
            clientLoaded=True,
            uuid=self.session[:8] + "-0000-4000-8000-" + self.session[8:20],
            networkId=-1,
            serverTicks=15,
            held=True,
            onGround=False,
            dropCancelled=True,
            inputs=list(content.INPUTS),
        )
        with self.assertRaisesRegex(ValueError, "Unexpected canceled drop"):
            content.validate_sample("ITEM/example:item_a", sample)
        content.validate_sample("ITEM/example:item_a", sample, canceled_drops={"example:item_a"})
        bad_ground = dict(sample, onGround=True)
        with self.assertRaisesRegex(ValueError, "Invalid canceled drop"):
            content.validate_sample("ITEM/example:item_a", bad_ground, canceled_drops={"example:item_a"})
        with self.assertRaisesRegex(ValueError, "Invalid canceled drop"):
            content.validate_sample("ITEM/example:item_a", dict(sample, serverTicks=5), canceled_drops={"example:item_a"})

    def test_expected_self_clearing_item_is_opt_in_and_strict(self):
        import verify_world_content as content
        sample = dict(
            clientLoaded=True,
            uuid=self.session[:8] + "-0000-4000-8000-" + self.session[8:20],
            networkId=-1,
            serverTicks=15,
            held=False,
            selfCleared=True,
            onGround=False,
            dropCancelled=True,
            inputs=[],
        )
        with self.assertRaisesRegex(ValueError, "Unexpected self-clearing item"):
            content.validate_sample("ITEM/example:item_a", sample, canceled_drops={"example:item_a"})
        content.validate_sample(
            "ITEM/example:item_a", sample, canceled_drops={"example:item_a"}, self_clearing={"example:item_a"}
        )
        with self.assertRaisesRegex(ValueError, "Invalid self-clearing observation"):
            content.validate_sample(
                "ITEM/example:item_a", dict(sample, held=True), canceled_drops={"example:item_a"}, self_clearing={"example:item_a"}
            )
        grounded = dict(sample, networkId=42, onGround=True)
        del grounded["dropCancelled"]
        content.validate_sample("ITEM/example:item_a", grounded, self_clearing={"example:item_a"})

    def test_expected_self_despawning_mob_is_opt_in_and_strict(self):
        import verify_world_content as content
        sample = dict(
            clientLoaded=True,
            uuid=self.session[:8] + "-0000-4000-8000-" + self.session[8:20],
            networkId=7,
            serverTicks=15,
            selfDespawned=True,
        )
        with self.assertRaisesRegex(ValueError, "Unexpected self-despawning mob"):
            content.validate_sample("MOB/example:mob_a", sample)
        content.validate_sample("MOB/example:mob_a", sample, self_despawning={"example:mob_a"})
        with self.assertRaisesRegex(ValueError, "Invalid self-despawning observation"):
            content.validate_sample(
                "MOB/example:mob_a", dict(sample, serverTicks=5), self_despawning={"example:mob_a"}
            )

    def test_expected_mob_nbt_is_opt_in_and_strict(self):
        good = {"example:mob_a": '{spell:"example:pacify",fuse:200}'}
        self.assertEqual(reader.validate_mob_nbt(good, "example"), good)
        with self.assertRaisesRegex(ValueError, "Bad expectedMobNbt key"):
            reader.validate_mob_nbt({"other:mob_a": "{fuse:10}"}, "example")
        with self.assertRaisesRegex(ValueError, "Bad expectedMobNbt SNBT"):
            reader.validate_mob_nbt({"example:mob_a": "{}"}, "example")
        with self.assertRaisesRegex(ValueError, "Bad expectedMobNbt mapping"):
            reader.validate_mob_nbt(["example:mob_a"], "example")

    def test_expected_sneak_placed_block_is_opt_in_and_strict(self):
        with self.assertRaisesRegex(ValueError, "Unexpected sneak placement"):
            reader.validate(self.id, dict(self.server, sneaking=True), False)
        with self.assertRaisesRegex(ValueError, "Unexpected sneak placement"):
            reader.validate(self.id, dict(self.integrated, sneaking=True), True)
        with self.assertRaisesRegex(ValueError, "Expected sneak placement"):
            reader.validate(self.id, self.server, False, sneak_placed=[self.id])
        with self.assertRaisesRegex(ValueError, "Expected sneak placement"):
            reader.validate(self.id, self.integrated, True, sneak_placed=[self.id])
        reader.validate(self.id, dict(self.server, sneaking=True), False, sneak_placed=[self.id])
        reader.validate(self.id, dict(self.integrated, sneaking=True), True, sneak_placed=[self.id])
        with self.assertRaisesRegex(ValueError, "Missing native event"):
            reader.validate(self.id, dict(self.server, sneaking=True, placeEvents=0), False, sneak_placed=[self.id])

        pin = "3" * 64
        prefix = reader.ACTION
        rows = [
            f"{prefix}BEGIN example {pin} {self.session} "
            + json.dumps(dict(BLOCK=[self.id], ITEM=[], MOB=[])),
            f"{prefix}PLACED {self.id} " + json.dumps(dict(self.server, sneaking=True)),
            f"{prefix}RESTORED {self.session} 1",
            "Stopping server",
            "Saving worlds",
        ]
        with tempfile.TemporaryDirectory() as work:
            path = Path(work) / "sneak-server.txt"
            path.write_text("\n".join(rows), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Unexpected sneak placement"):
                reader._server(path, "example", pin, self.session)
            parsed = reader._server(path, "example", pin, self.session, sneak_placed=[self.id])
            self.assertTrue(parsed["observations"][self.id]["sneaking"])

    def test_expected_support_blocks_and_item_nbt_are_opt_in_and_strict(self):
        with self.assertRaisesRegex(ValueError, "Unexpected support block"):
            reader.validate(self.id, dict(self.server, support="minecraft:dirt"), False)
        with self.assertRaisesRegex(ValueError, "Expected support block mismatch"):
            reader.validate(self.id, self.integrated, True, support_blocks={self.id: "minecraft:dirt"})
        with self.assertRaisesRegex(ValueError, "Unexpected block item NBT"):
            reader.validate(self.id, dict(self.server, itemNbt='{name:"crops"}'), False)
        with self.assertRaisesRegex(ValueError, "Expected block item NBT mismatch"):
            reader.validate(self.id, self.integrated, True, block_item_nbt={self.id: '{name:"crops"}'})

        bound_server = dict(self.server, support="minecraft:dirt", itemNbt='{name:"crops"}')
        bound_client = dict(self.integrated, support="minecraft:dirt", itemNbt='{name:"crops"}')
        reader.validate(self.id, bound_server, False,
                        support_blocks={self.id: "minecraft:dirt"},
                        block_item_nbt={self.id: '{name:"crops"}'})
        reader.validate(self.id, bound_client, True,
                        support_blocks={self.id: "minecraft:dirt"},
                        block_item_nbt={self.id: '{name:"crops"}'})

        for bad_support in ("minecraft:air", "minecraft:stone", "example:soil"):
            with self.assertRaisesRegex(ValueError, "Bad expectedSupportBlocks"):
                reader.validate_support_blocks({self.id: bad_support}, "example", {self.id})
        for bad_nbt in ("", "{}", "name:crops", " {name:1} "):
            with self.assertRaisesRegex(ValueError, "Bad expectedBlockItemNbt"):
                reader.validate_block_item_nbt({self.id: bad_nbt}, "example", {self.id})

        pin = "4" * 64
        prefix = reader.ACTION
        rows = [
            f"{prefix}BEGIN example {pin} {self.session} "
            + json.dumps(dict(BLOCK=[self.id], ITEM=[], MOB=[])),
            f"{prefix}PLACED {self.id} " + json.dumps(bound_server),
            f"{prefix}RESTORED {self.session} 1",
            "Stopping server",
            "Saving worlds",
        ]
        with tempfile.TemporaryDirectory() as work:
            path = Path(work) / "bound-server.txt"
            path.write_text("\n".join(rows), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Unexpected support block"):
                reader._server(path, "example", pin, self.session)
            parsed = reader._server(path, "example", pin, self.session,
                                    support_blocks={self.id: "minecraft:dirt"},
                                    block_item_nbt={self.id: '{name:"crops"}'})
            self.assertEqual(parsed["observations"][self.id]["support"], "minecraft:dirt")
            self.assertEqual(parsed["observations"][self.id]["itemNbt"], '{name:"crops"}')

        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            mod = root / "mods" / "test-file.jar"
            mod.parent.mkdir()
            mod.write_bytes(b"unit-test marker")
            inputs_file = root / "inputs.json"
            inputs_meta = dict(
                supportBlocks={self.id: "minecraft:dirt"},
                blockItemNbt={self.id: '{name:"crops"}'},
            )
            inputs_file.write_text(json.dumps(inputs_meta), encoding="utf-8")
            state = root / ("qa1122-" + self.session) / "level.dat"
            state.parent.mkdir()
            state.write_bytes(b"world marker")
            args = ["-Dmodporter.probe." + name + "=" + value for name, value in (
                ("target", "example"),
                ("root", str(root)),
                ("sha256", reader.sha(mod)),
                ("session", self.session),
                ("role", "dedicated"),
                ("supportBlocks", f"{self.id}=minecraft:dirt"),
                ("blockItemNbt", reader.encode_block_item_nbt({self.id: '{name:"crops"}'})),
            )]
            plan_file = root / "launch-plan.json"
            plan_file.write_text(json.dumps(dict(
                session=self.session, gameDir=str(root), jvmArgs=args, role="dedicated",
                mods={mod.name: reader.sha(mod)},
            )), encoding="utf-8")
            record = dict(
                role="dedicated", launchPlanSha256=reader.sha(plan_file),
                artifactSha256=reader.sha(mod), inputsSha256=reader.sha(inputs_file),
                worldSha256=reader.sha(state), adapterSha256="1" * 64,
            )
            self.assertEqual(reader.check_plan(root, record, "example", "dedicated", self.session),
                             record["launchPlanSha256"])

    def test_expected_unplaceable_blocks_is_opt_in_and_strict(self):
        import verify_world_content as content
        srv = dict(item=self.id, expected=self.id, unplaceable=True, actor=self.server["actor"],
                   actorKind="ForgeFakePlayer", serverTicks=10)
        cli = dict(item=self.id, expected=self.id, unplaceable=True, actor=self.integrated["actor"],
                   actorKind="IntegratedPlayer", serverTicks=10, clientLoaded=True)
        with self.assertRaisesRegex(ValueError, "Unexpected unplaceable block"):
            reader.validate(self.id, srv, False)
        with self.assertRaisesRegex(ValueError, "Unexpected unplaceable block"):
            reader.validate(self.id, cli, True)
        with self.assertRaisesRegex(ValueError, "Unexpected unplaceable block"):
            content.validate_sample("BLOCK/" + self.id, cli)
        with self.assertRaisesRegex(ValueError, "Invalid unplaceable block observation"):
            reader.validate(self.id, self.server, False, unplaceable_blocks=[self.id])

        reader.validate(self.id, srv, False, unplaceable_blocks=[self.id])
        reader.validate(self.id, cli, True, unplaceable_blocks=[self.id])
        content.validate_sample("BLOCK/" + self.id, cli, unplaceable_blocks={self.id})

        pin = "5" * 64
        prefix = reader.ACTION
        rows = [
            f"{prefix}BEGIN example {pin} {self.session} " + json.dumps(dict(BLOCK=[self.id], ITEM=[], MOB=[])),
            f"{prefix}UNPLACEABLE {self.id} " + json.dumps(srv),
            f"{prefix}RESTORED {self.session} 1",
            "Stopping server",
            "Saving worlds",
        ]
        with tempfile.TemporaryDirectory() as work:
            path = Path(work) / "unplaceable-server.txt"
            path.write_text("\n".join(rows), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Unplaceable block binding mismatch"):
                reader._server(path, "example", pin, self.session)
            parsed = reader._server(path, "example", pin, self.session, unplaceable_blocks=[self.id])
            self.assertTrue(parsed["observations"][self.id]["unplaceable"])

        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            mod = root / "mods" / "test-file.jar"
            mod.parent.mkdir()
            mod.write_bytes(b"unit-test marker")
            inputs_file = root / "inputs.json"
            inputs_file.write_text(json.dumps(dict(unplaceableBlocks=[self.id])), encoding="utf-8")
            state = root / ("qa1122-" + self.session) / "level.dat"
            state.parent.mkdir()
            state.write_bytes(b"world marker")
            args = ["-Dmodporter.probe." + name + "=" + value for name, value in (
                ("target", "example"), ("root", str(root)), ("sha256", reader.sha(mod)),
                ("session", self.session), ("role", "dedicated"), ("unplaceableBlocks", self.id))]
            plan_file = root / "launch-plan.json"
            plan_file.write_text(json.dumps(dict(
                session=self.session, gameDir=str(root), jvmArgs=args, role="dedicated",
                mods={mod.name: reader.sha(mod)})), encoding="utf-8")
            record = dict(
                role="dedicated", launchPlanSha256=reader.sha(plan_file),
                artifactSha256=reader.sha(mod), inputsSha256=reader.sha(inputs_file),
                worldSha256=reader.sha(state), adapterSha256="1" * 64)
            self.assertEqual(reader.check_plan(root, record, "example", "dedicated", self.session),
                             record["launchPlanSha256"])

    def test_inherited_asset_diagnostics_are_source_proven_and_strict(self):
        import zipfile
        with tempfile.TemporaryDirectory() as temp:
            base = Path(temp)
            src_res = base / "src_res"
            src_ns = src_res / "assets" / "example"
            (src_ns / "models" / "item").mkdir(parents=True)
            (src_ns / "blockstates").mkdir(parents=True)
            (src_ns / "textures" / "items").mkdir(parents=True)
            (src_ns / "models" / "item" / "badTex.json").write_text(
                '{"parent":"builtin/generated","textures":{"layer0":"example:items/missingTex"}}',
                encoding="utf-8",
            )
            (src_ns / "models" / "item" / "goodItem.json").write_text(
                '{"parent":"builtin/generated","textures":{"layer0":"example:items/realTex"}}',
                encoding="utf-8",
            )
            (src_ns / "textures" / "items" / "realTex.png").write_bytes(b"PNG-DATA")
            (src_ns / "blockstates" / "pump.json").write_text(
                """{
                  "forge_marker": 1,
                  "variants": {
                    "tier": { "tier-0": {}, "tier-1": {} },
                    "rotation": { "east": {} }
                  }
                }""",
                encoding="utf-8",
            )
            (src_ns / "blockstates" / "fluid.json").write_text(
                """{
                  "forge_marker": 1,
                  "variants": { "level": { 0:{}, 1:{} }, "inventory": [{}] }
                }""",
                encoding="utf-8",
            )

            cand_jar = base / "example-1.12.2.jar"
            with zipfile.ZipFile(cand_jar, "w") as z:
                z.writestr(
                    "assets/example/models/item/badtex.json",
                    '{"parent":"builtin/generated","textures":{"layer0":"example:items/missingtex"}}',
                )
                z.writestr(
                    "assets/example/models/item/gooditem.json",
                    '{"parent":"builtin/generated","textures":{"layer0":"example:items/realtex"}}',
                )
                z.writestr("assets/example/textures/items/realtex.png", b"PNG-DATA")
                z.writestr(
                    "assets/example/blockstates/pump.json",
                    '{"forge_marker":1,"variants":{"tier":{"tier_0":{},"tier_1":{}},"rotation":{"east":{}}}}',
                )
                z.writestr(
                    "assets/example/blockstates/fluid.json",
                    '{"forge_marker":1,"variants":{"level":{"0":{},"1":{}},"inventory":[{}]}}',
                )

            dep_jar = base / "dep-1.12.2.jar"
            with zipfile.ZipFile(dep_jar, "w") as z:
                z.writestr("assets/other/textures/items/other.png", b"PNG")

            spec = {
                "sourceResourcesDir": str(src_res),
                "missingTextures": ["textures/items/missingtex.png"],
                "missingVariants": [
                    "example:absentblock#inventory",
                    "example:absentblock#normal",
                    "example:pump#rotation=east,tier=tier_3",
                ],
            }
            validated = reader.validate_inherited_asset_diagnostics(
                spec, "example", cand_jar, runtime_jars=[cand_jar, dep_jar]
            )
            self.assertEqual(validated["missingTextures"], ["textures/items/missingtex.png"])

            # Construct valid pre-world + post-boot client log matching the spec
            log_lines = [
                "[08:00:00] [Client thread/INFO] [FML]: Loading",
                "[08:00:01] [Client thread/ERROR] [FML]: Exception loading model for variant example:absentblock#inventory, normal location exception: ",
                "net.minecraftforge.client.model.ModelLoaderRegistry$LoaderException: Exception loading model example:item/absentblock with loader VanillaLoader.INSTANCE, skipping",
                "\tat net.minecraftforge.client.model.ModelLoaderRegistry.getModel(ModelLoaderRegistry.java:161)",
                "Caused by: java.io.FileNotFoundException: example:models/item/absentblock.json",
                "\tat net.minecraft.client.resources.FallbackResourceManager.func_110536_a(FallbackResourceManager.java:69)",
                "[08:00:01] [Client thread/ERROR] [FML]: Exception loading model for variant example:pump#rotation=east,tier=tier_3",
                "net.minecraftforge.client.model.ModelLoaderRegistry$LoaderException: Exception loading model example:pump#rotation=east,tier=tier_3 with loader VariantLoader.INSTANCE, skipping",
                "\tat net.minecraftforge.client.model.ModelLoaderRegistry.getModel(ModelLoaderRegistry.java:161)",
                "Caused by: net.minecraft.client.renderer.block.model.ModelBlockDefinition$MissingVariantException",
                "\tat net.minecraft.client.renderer.block.model.ModelBlockDefinition.func_188004_c(ModelBlockDefinition.java:83)",
                "[08:00:01] [Client thread/FATAL] [FML]: Suppressed additional 1 model loading errors for domain example",
                "[08:00:02] [Client thread/ERROR] [FML.TEXTURE_ERRORS]: +=+=+=+=+=+=+=+=",
                "[08:00:02] [Client thread/ERROR] [FML.TEXTURE_ERRORS]: The following texture errors were found.",
                "[08:00:02] [Client thread/ERROR] [FML.TEXTURE_ERRORS]: ==================",
                "[08:00:02] [Client thread/ERROR] [FML.TEXTURE_ERRORS]:   DOMAIN example",
                "[08:00:02] [Client thread/ERROR] [FML.TEXTURE_ERRORS]: ------------------",
                "[08:00:02] [Client thread/ERROR] [FML.TEXTURE_ERRORS]:   domain example is missing 1 texture",
                "[08:00:02] [Client thread/ERROR] [FML.TEXTURE_ERRORS]:     domain example has 1 location:",
                f"[08:00:02] [Client thread/ERROR] [FML.TEXTURE_ERRORS]:       mod example resources at C:\\mods\\{cand_jar.name}",
                "[08:00:02] [Client thread/ERROR] [FML.TEXTURE_ERRORS]: -------------------------",
                "[08:00:02] [Client thread/ERROR] [FML.TEXTURE_ERRORS]:     The missing resources for domain example are:",
                "[08:00:02] [Client thread/ERROR] [FML.TEXTURE_ERRORS]:       textures/items/missingtex.png",
                "[08:00:02] [Client thread/ERROR] [FML.TEXTURE_ERRORS]: -------------------------",
                "[08:00:02] [Client thread/ERROR] [FML.TEXTURE_ERRORS]:     No other errors exist for domain example",
                "[08:00:02] [Client thread/ERROR] [FML.TEXTURE_ERRORS]: ==================",
                "[08:00:02] [Client thread/ERROR] [FML.TEXTURE_ERRORS]: +=+=+=+=+=+=+=+=",
                f"[08:00:03] [Client thread/INFO] [STDOUT]: [ClientWorld1122:boot:1]: MODPORTER1122_CLIENT_TARGET_OK example {'1'*64} {self.session}",
                "[08:00:04] [Server thread/INFO]: Loaded",
            ]
            log_text = "\n".join(log_lines)
            with self.assertRaisesRegex(ValueError, "Functional client diagnostics"):
                reader.verify_client_log_alarms(log_text, "example", cand_jar.name, inherited=validated)
            audit = reader.classify_client_log_alarms(log_text, "example", cand_jar.name, inherited=validated)
            self.assertEqual(audit["totalMissingVariants"], 3)
            self.assertEqual(audit["suppressedVariantCount"], 1)

            # 1. Default strict mode without binding rejects the log
            with self.assertRaisesRegex(ValueError, "Failed or mixed client log"):
                reader.verify_client_log_alarms(log_text, "example", cand_jar.name, inherited=None)

            # 2. Any in-world error after MODPORTER1122_CLIENT_TARGET_OK fails even with binding
            with self.assertRaisesRegex(ValueError, "Failed or mixed client log"):
                reader.verify_client_log_alarms(
                    log_text + "\n[08:00:05] [Server thread/ERROR]: Ticking block entity",
                    "example",
                    cand_jar.name,
                    inherited=validated,
                )

            # 3. Extra suppressed model loading error fails
            with self.assertRaisesRegex(ValueError, "Missing variant count mismatch"):
                reader.verify_client_log_alarms(
                    log_text.replace("Suppressed additional 1", "Suppressed additional 2"),
                    "example",
                    cand_jar.name,
                    inherited=validated,
                )

            # 4. Non-ModelLoader pre-world error or JsonSyntaxException fails
            with self.assertRaisesRegex(ValueError, "Unverified pre-world client error"):
                reader.verify_client_log_alarms(
                    "[08:00:00] [Client thread/ERROR] [FML]: Broken mixin\n" + log_text,
                    "example",
                    cand_jar.name,
                    inherited=validated,
                )
            with self.assertRaisesRegex(ValueError, "Unexpected cause in ModelLoader"):
                reader.verify_client_log_alarms(
                    log_text.replace(
                        "Caused by: java.io.FileNotFoundException: example:models/item/absentblock.json",
                        "Caused by: com.google.gson.JsonSyntaxException: bad json",
                    ),
                    "example",
                    cand_jar.name,
                    inherited=validated,
                )

            # 5. Wrong domain fails
            with self.assertRaisesRegex(ValueError, "Unverified pre-world client error"):
                reader.verify_client_log_alarms(
                    log_text.replace("example:absentblock#inventory", "other:absentblock#inventory"),
                    "example",
                    cand_jar.name,
                    inherited=validated,
                )

            # 6. Unproven variants & textures fail validate_inherited_asset_diagnostics
            with self.assertRaisesRegex(ValueError, "Variant example:pump#rotation=east,tier=tier_0 exists"):
                reader.validate_inherited_asset_diagnostics(
                    dict(spec, missingVariants=["example:pump#rotation=east,tier=tier_0"]),
                    "example",
                    cand_jar,
                )
            with self.assertRaisesRegex(ValueError, "Item model exists in 1.8.9 source resources"):
                reader.validate_inherited_asset_diagnostics(
                    dict(spec, missingVariants=["example:gooditem#inventory"]),
                    "example",
                    cand_jar,
                )
            with self.assertRaisesRegex(ValueError, "Inventory variant exists in 1.8.9 source blockstate"):
                reader.validate_inherited_asset_diagnostics(
                    dict(spec, missingVariants=["example:fluid#inventory"]),
                    "example",
                    cand_jar,
                )
            with self.assertRaisesRegex(ValueError, "Inherited missing texture exists in 1.8.9 source resources"):
                reader.validate_inherited_asset_diagnostics(
                    dict(spec, missingTextures=["textures/items/realtex.png"]),
                    "example",
                    cand_jar,
                )
            with self.assertRaisesRegex(ValueError, "not referenced by any 1.8.9 model/blockstate JSON"):
                reader.validate_inherited_asset_diagnostics(
                    dict(spec, missingTextures=["textures/items/unreferenced.png"]),
                    "example",
                    cand_jar,
                )

    def test_silent_client_config_and_hidden_desktop_isolation(self):
        import os
        import sys
        import hidden_desktop
        import run_forge1122_world as runner

        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            runner.prepare_silent_client_config(root)
            splash = (root / "config" / "splash.properties").read_text(encoding="ascii")
            self.assertEqual(splash.strip(), "enabled=false")
            opts = (root / "options.txt").read_text(encoding="utf-8")
            for expected in (
                "soundCategory_master:0.0",
                "narrator:0",
                "fullscreen:false",
                "pauseOnLostFocus:false",
                "maxFps:60",
            ):
                self.assertIn(expected, opts)

            if os.name == "nt":
                log_path = root / "hidden.log"
                env = dict(os.environ)
                env["ALSOFT_DRIVERS"] = "null"
                child_code = (
                    "import os, sys;"
                    f"sys.path.insert(0, {repr(str(Path(__file__).resolve().parents[1]))});"
                    "import hidden_desktop;"
                    "print('DESKTOP=' + hidden_desktop.current_desktop_name());"
                    "print('ALSOFT=' + os.environ.get('ALSOFT_DRIVERS', ''))"
                )
                with log_path.open("xb") as log:
                    rc = hidden_desktop.run_hidden_desktop(
                        [sys.executable, "-c", child_code],
                        cwd=root,
                        stdout_file=log,
                        env=env,
                        desktop_name="modporter-test-hidden",
                    )
                self.assertEqual(rc, 0)
                output = log_path.read_text(encoding="utf-8")
                self.assertIn("DESKTOP=modporter-test-hidden", output)
                self.assertNotIn("DESKTOP=Default", output)
                self.assertIn("ALSOFT=null", output)

    def test_load_lenient_json_quotes_bareword_values_and_preserves_booleans(self):
        parsed = reader._load_lenient_json(
            '{"ambientocclusion": false, "flag": true, "extra": null, "faces": {"down": {"cullface": down}}}'
        )
        self.assertIs(parsed["ambientocclusion"], False)
        self.assertIs(parsed["flag"], True)
        self.assertIsNone(parsed["extra"])
        self.assertEqual(parsed["faces"]["down"]["cullface"], "down")

    def test_extra_forge_blockstate_detail_requires_matching_missing_resource(self):
        variant = "example:crate#normal"
        spec = {"missingVariants": [variant], "missingTextures": [],
                "sourceAssetsDigest": "3" * 64, "missingBlockstates": [variant]}
        lines = [
            "[08:00:01] [Client thread/ERROR] [FML]: Exception loading model for variant " + variant,
            "net.minecraftforge.client.model.ModelLoaderRegistry$LoaderException: Exception loading model " + variant,
            "Caused by: net.minecraft.client.renderer.block.model.ModelBlockDefinition$MissingVariantException",
            "[08:00:01] [Client thread/ERROR] [FML]: Exception loading blockstate for the variant " + variant + ": ",
            "java.lang.Exception: Could not load model definition for variant example:crate",
            "\tat net.minecraftforge.client.model.ModelLoader.load(ModelLoader.java:269)",
            "Caused by: java.lang.RuntimeException: Encountered an exception when loading model definition of model example:blockstates/crate.json",
            "Caused by: java.io.FileNotFoundException: example:blockstates/crate.json",
            "MODPORTER1122_CLIENT_TARGET_OK example",
        ]
        def audit(rows, inherited=spec):
            return reader.verify_client_log_alarms("\n".join(rows), "example", "candidate.jar", inherited)
        with self.assertRaisesRegex(ValueError, "Functional client diagnostics"):
            audit(lines)
        origin = reader.classify_client_log_alarms("\n".join(lines), "example", "candidate.jar", spec)
        self.assertEqual(origin["printedVariants"], [variant])
        with self.assertRaises(ValueError):
            audit(lines, dict(spec, missingBlockstates=[]))
        for bad in (lines[3:], lines[:8] + lines[3:], lines[:7] + lines[8:],
                    lines[:7] + [lines[7].replace("crate.json", "other.json")] + lines[8:]):
            with self.assertRaises(ValueError):
                audit(bad)

    def test_dependency_inherited_asset_diagnostics_binding(self):
        import zipfile
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            dep_src = root / "dep-src" / "resources" / "assets" / "depmod"
            (dep_src / "blockstates").mkdir(parents=True)
            (dep_src / "blockstates" / "widget.json").write_text('{"variants":{"normal":{"model":"depmod:widget"}}}', encoding="utf-8")

            cand_jar = root / "automod-1.0.jar"
            with zipfile.ZipFile(cand_jar, "w") as zf:
                zf.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n")

            dep_jar = root / "depmod-1.0.jar"
            with zipfile.ZipFile(dep_jar, "w") as zf:
                zf.writestr("assets/depmod/blockstates/widget.json", '{"variants":{"normal":{"model":"depmod:widget"}}}')

            spec = {
                "depmod": {
                    "jarName": dep_jar.name,
                    "sourceResourcesDir": str(root / "dep-src" / "resources"),
                    "missingVariants": ["depmod:absentblock#inventory", "depmod:widget#inventory"],
                }
            }
            validated = reader.validate_dependency_inherited_asset_diagnostics(
                spec, "automod", cand_jar, runtime_jars=[dep_jar]
            )
            self.assertEqual(validated["depmod"]["jarName"], dep_jar.name)

            log_lines = [
                "[08:00:01] [Client thread/ERROR] [FML]: Exception loading model for variant depmod:absentblock#inventory, normal location exception: ",
                "net.minecraftforge.client.model.ModelLoaderRegistry$LoaderException: Exception loading model depmod:item/absentblock",
                "\tat net.minecraft.launchwrapper.Launch.main(Launch.java:28)",
                "Caused by: java.io.FileNotFoundException: depmod:models/item/absentblock.json",
                "\tat net.minecraft.launchwrapper.Launch.main(Launch.java:28)",
                "[08:00:01] [Client thread/FATAL] [FML]: Suppressed additional 1 model loading errors for domain depmod",
                f"[08:00:03] [Client thread/INFO] [STDOUT]: [ClientWorld1122:boot:1]: MODPORTER1122_CLIENT_TARGET_OK automod {'1'*64} {self.session}",
                "[08:00:04] [Server thread/INFO]: Loaded",
            ]
            log_text = "\n".join(log_lines)
            with self.assertRaisesRegex(ValueError, "Functional client diagnostics"):
                reader.verify_client_log_alarms(log_text, "automod", cand_jar.name, dep_inherited=validated)
            audit = reader.classify_client_log_alarms(
                log_text, "automod", cand_jar.name, inherited=None, dep_inherited=validated
            )
            self.assertEqual(audit["dependencies"]["depmod"]["totalMissingVariants"], 2)
            self.assertEqual(audit["dependencies"]["depmod"]["suppressedVariantCount"], 1)

            with self.assertRaisesRegex(ValueError, "Unverified pre-world client error"):
                reader.verify_client_log_alarms(
                    log_text.replace("depmod:absentblock#inventory", "automod:absentblock#inventory"),
                    "automod",
                    cand_jar.name,
                    inherited=None,
                    dep_inherited=validated,
                )

            with self.assertRaisesRegex(ValueError, "Unverified missing variant error"):
                reader.verify_client_log_alarms(
                    log_text.replace("depmod:absentblock#inventory", "depmod:undeclared#inventory"),
                    "automod",
                    cand_jar.name,
                    inherited=None,
                    dep_inherited=validated,
                )

            with self.assertRaisesRegex(ValueError, "Missing or ambiguous dependency JAR"):
                reader.validate_dependency_inherited_asset_diagnostics(
                    {"depmod": {**spec["depmod"], "jarName": "missing-dep.jar"}},
                    "automod",
                    cand_jar,
                    runtime_jars=[dep_jar],
                )

            with self.assertRaisesRegex(ValueError, "cannot repeat candidate namespace"):
                reader.validate_dependency_inherited_asset_diagnostics(
                    {"automod": spec["depmod"]},
                    "automod",
                    cand_jar,
                    runtime_jars=[dep_jar],
                )


if __name__ == "__main__":
    unittest.main()
