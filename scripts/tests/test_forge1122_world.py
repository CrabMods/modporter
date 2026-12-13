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


if __name__ == "__main__":
    unittest.main()
