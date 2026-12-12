"""Both the source replay and observations on the target are mandatory for a replaced item drop."""
import hashlib
import importlib.util
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
import uuid

spec = importlib.util.spec_from_file_location("content", Path(__file__).parents[1] / "verify_world_content.py")
content = importlib.util.module_from_spec(spec)
spec.loader.exec_module(content)


class ReplacedDrop(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        folder = Path(tmp.name)

        def pin(name, body):
            path = folder / name
            path.write_text(body, encoding="utf8")
            return dict(file=str(path), sha256=hashlib.sha256(path.read_bytes()).hexdigest())

        self.item = "sample:container"
        jar = pin("original.jar", "original")
        probe = pin("fixture.jar", "fixture")
        digest = jar["sha256"]
        source = dict(sourceSha256=digest, item=self.item, block="sample:placed", position=[1, 2, 3],
                      uuid=str(uuid.uuid4()), serverTicks=10, dropCancelled=True, storedStack=True)
        body = (f"[ModPorterSourceItems] {digest} " + json.dumps([self.item]) +
                f"\n[ModPorterDrop] BEGIN {self.item} {digest}\n[ModPorterDrop] PASS " + json.dumps(source))
        console = pin("console.log", body)
        self.binding = dict(sourceSha256=digest, original=jar, probe=probe, console=console, game=pin("game.log", body),
                            result=pin("result.json", json.dumps(dict(exit=0, serverLog=console["sha256"],
                                                                      item=self.item, sourceSha256=digest,
                                                                      probeSha256=probe["sha256"]))))
        self.manifest = dict(targetModId="sample", expectedRegisteredItemIds=[self.item],
                             sourceDropTrials={self.item: self.binding})
        self.originals = content.source_drops(self.manifest)
        self.key = "ITEM/" + self.item
        self.sample = dict(uuid=str(uuid.uuid4()), clientLoaded=True, held=True, serverTicks=50, onGround=False,
                           inputs=list(content.INPUTS), replacement=dict(item=self.item, clientLoaded=True,
                           dropCancelled=True, storedStack=True, position=[8, 5, 11], block="sample:placed"))

    def testSameOutcomeAtAnotherPosition(self):
        content.validate_sample(self.key, self.sample, self.originals)
        normal = dict(self.sample, onGround=True)
        normal.pop("replacement")
        content.validate_sample(self.key, normal)
        with self.assertRaises(ValueError):
            content.validate_sample(self.key, dict(normal, onGround=False))

    def testCannotWaiveAnyInputOrHeldStack(self):
        for missing in content.INPUTS:
            with self.subTest(missing=missing), self.assertRaises(ValueError):
                content.validate_sample(self.key, dict(self.sample, inputs=[i for i in content.INPUTS if i != missing]),
                                        self.originals)
        with self.assertRaises(ValueError):
            content.validate_sample(self.key, dict(self.sample, held=False), self.originals)

    def testNoTargetOnlyClaimOrUnrelatedReplacement(self):
        with self.assertRaises(ValueError):
            content.validate_sample(self.key, self.sample)
        for update in [dict(clientLoaded=False), dict(storedStack=False), dict(dropCancelled=False),
                       dict(block="sample:other"), dict(position=[1, 2]), dict(item="sample:other")]:
            sample = dict(self.sample, replacement={**self.sample["replacement"], **update})
            with self.subTest(update=update), self.assertRaises(ValueError):
                content.validate_sample(self.key, sample, self.originals)

    def testRejectsStaleInputsAndDuplicateLogs(self):
        self.binding["game"] = self.binding["console"]
        with self.assertRaisesRegex(ValueError, "independent"):
            content.source_drops(self.manifest)
        Path(self.binding["original"]["file"]).write_bytes(b"wrong version")
        with self.assertRaisesRegex(ValueError, "Changed original"):
            content.source_drops(self.manifest)
