"""Reader regression checks only. None of these transcripts is a native game result."""
import copy
import json
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from verify_forge1182_content import validate


class Forge1182ContentTest(unittest.TestCase):
    def setUp(self):
        area = tempfile.TemporaryDirectory()
        self.addCleanup(area.cleanup)
        self.logs = [Path(area.name) / name for name in ("console.log", "latest.log")]
        self.key = "testkit:table"
        self.uuid = "fe15e923-fe80-44d1-b452-77f8f9388be9"
        self.manifest = dict(expectedRegisteredItemIds=[self.key], targetModId="testkit")
        self.sample = dict(placed=self.key, clientLoaded=True, action="useItemOn", player=self.uuid,
                           serverTicks=8, clientState="Block{testkit:table}", serverState="Block{testkit:table}",
                           heldBefore=2, heldAfter=1, position=[0, 76, 0])

    def transcript(self, sample):
        inventory = {"BLOCK": [self.key], "ITEM": [], "MOB": []}
        stages = ["BEGIN testkit " + json.dumps(inventory), "CHECK BLOCK " + self.key,
                  "OK BLOCK/" + self.key + " " + json.dumps(sample), "RESTORED testkit " + self.uuid,
                  "PASS testkit 1"]
        return "".join("[ModPorterContent] " + line + "\n" for line in stages)

    def check(self, sample=None, other=None):
        data = self.transcript(sample or self.sample)
        for path, text in zip(self.logs, (data, other or data)):
            path.write_text(text, encoding="utf-8")
        return validate(self.logs, self.manifest)

    def test_content_readback_only(self):
        self.assertEqual("modporter.world-content.v1", self.check()["schema"])

    def test_every_field_is_required(self):
        for field in self.sample:
            with self.subTest(field=field), self.assertRaises(ValueError):
                sample = copy.deepcopy(self.sample)
                del sample[field]
                self.check(sample)

    def test_not_any_non_air_block(self):
        for patch in (dict(placed="testkit:other"), dict(serverState="Block{testkit:other}"),
                      dict(clientState="Block{testkit:other}", serverState="Block{testkit:other}"),
                      dict(action="setBlock"), dict(heldBefore=1), dict(heldAfter=True),
                      dict(heldAfter=2), dict(serverTicks=2), dict(position=[0, False, 0]),
                      dict(player="3212e923-fe80-44d1-b452-77f8f9388be9")):
            with self.subTest(changes=patch), self.assertRaises(ValueError):
                self.check({**self.sample, **patch})

    def test_server_and_client_are_not_interchangeable(self):
        raw = self.transcript(self.sample)
        for log in ("NATIVE_PLACE|PASS|create\n", raw + "NATIVE_PLACE|PASS|reopen\n",
                    raw + "NATIVE_PLACE|FAIL|fixture\n", raw.replace("RESTORED", "MISSING"),
                    raw.replace("76", "75")):
            with self.subTest(log=log), self.assertRaises(ValueError):
                self.check(other=log)
        self.check()
        with self.assertRaises(ValueError):
            validate([self.logs[0], self.logs[0]], self.manifest)

    def test_first_log_types_and_duplicate_values(self):
        raw = self.transcript(self.sample)
        for changed in (raw.replace('"heldAfter": 1', '"heldAfter": true'),
                        raw.replace('"heldAfter": 1', '"heldAfter": 1.0'),
                        raw.replace('"heldAfter": 1', '"heldAfter": 2, "heldAfter": 1')):
            self.assertNotEqual(raw, changed)
            self.logs[0].write_text(changed, encoding="utf-8")
            self.logs[1].write_text(raw, encoding="utf-8")
            with self.assertRaises(ValueError):
                validate(self.logs, self.manifest)

    def test_no_silent_inventory_subset(self):
        self.manifest["expectedRegisteredItemIds"].append("testkit:another")
        with self.assertRaises(ValueError):
            self.check()


if __name__ == "__main__":
    unittest.main()
