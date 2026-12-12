import copy
import hashlib
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import vanilla_sound_evidence as sounds


class VanillaSoundEvidenceTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        data = b'{"entity.cod.ambient":{"sounds":[]},"entity.audible":{"sounds":["sound"]}}'
        obj = hashlib.sha1(data).hexdigest()
        index = json.dumps({"objects": {"minecraft/sounds.json": {"hash": obj}}}).encode()
        self.asset = self.root / "objects" / obj[:2] / obj
        self.asset.parent.mkdir(parents=True)
        self.asset.write_bytes(data)
        (self.root / "indexes").mkdir()
        (self.root / "indexes/30.json").write_bytes(index)
        self.cp = self.root / "runtime-classpaths.json"
        self.cp.write_text(json.dumps(dict(assetRoot=str(self.root), assetIndex="30")))
        pins = patch.multiple(sounds, INDEX=hashlib.sha256(index).hexdigest(), OBJECT=obj,
                              SOUNDS=hashlib.sha256(data).hexdigest())
        pins.start()
        self.addCleanup(pins.stop)
        self.jar = self.root / "candidate.jar"
        self.set_archive({})
        self.console = self.root / "runtime.log"
        self.game = self.root / "game-latest.log"
        self.logs()

    def set_archive(self, events):
        with zipfile.ZipFile(self.jar, "w") as archive:
            archive.writestr("assets/minecraft/sounds.json", json.dumps(events))
        row = dict(path=str(self.jar), sha256=sounds.sha(self.jar), regularJar=True, modId="example")
        self.harness = dict(target=dict(modId="example", jarSha256=row["sha256"], runtimeModJarInventory=[row]))

    def logs(self, event="minecraft:entity.cod.ambient", level="WARN"):
        msg = f"Unable to play empty soundEvent: {event}"
        self.console.write_text(f"[12:34:00] [Render thread/{level}] [minecraft/SoundEngine]: {msg}\n")
        self.game.write_text(f"[12:34:00] [Render thread/{level}] [net.minecraft.client.sounds.SoundEngine/SOUNDS]: {msg}\n")

    def evidence(self):
        return sounds.verified(self.console, self.game, self.harness, self.cp)

    def test_exact_empty_event_and_replay_with_both_log_origins(self):
        self.set_archive({"item.unrelated": {"sounds": []}})
        entries = self.evidence()
        self.assertEqual([(v["log"], v["line"]) for v in entries], [("console", 1), ("game", 1)])
        sounds.verify_audit(dict(allowedConditions=entries), self.harness, self.root)
        forged = copy.deepcopy(entries)
        forged[0]["evidence"]["event"] = "minecraft:other"
        with self.assertRaises(ValueError):
            sounds.verify_audit(dict(allowedConditions=forged), self.harness, self.root)
        self.game.write_text(self.game.read_text() * 2)
        self.assertEqual([], self.evidence())

    def test_wrong_namespace_nonempty_definition_severity_and_override_are_not_vanilla(self):
        for event in ("example:entity.cod.ambient", "minecraft:entity.audible", "minecraft:undefined"):
            self.logs(event)
            self.assertEqual([], self.evidence())
        self.logs(level="ERROR")
        self.assertEqual([], self.evidence())
        self.logs()
        self.set_archive({"entity.cod.ambient": {"sounds": []}})
        self.assertEqual([], self.evidence())

    def test_unbound_or_mutated_artifacts_fail_verification(self):
        self.asset.write_bytes(b"{}")
        with self.assertRaisesRegex(ValueError, "object mismatch"):
            self.evidence()
