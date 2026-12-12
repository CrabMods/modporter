"""Synthetic parser cases only. Not native evidence."""
import hashlib
import copy
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
import zipfile

import sys
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import verify_forge1192_block_gate as gate


class BlockGateTest(unittest.TestCase):
    def setUp(self):
        clean = TemporaryDirectory()
        self.addCleanup(clean.cleanup)
        self.folder = Path(clean.name)
        self.ns = 'sample_gate'
        self.item = self.ns + ':slate'
        self.binding = dict(target=self.ns,nonce='2'*32, world='mp-'+'2'*32,
                            loader='forge-43.5.0', observer='9'*64,sha256='a'*64)
        self.expected = dict(targetModId=self.ns,expectedRegisteredItemIds=[self.item],
                             candidateSha256=self.binding['sha256'],observerSha256=self.binding['observer'])
        self.player='4ee25824-729d-48b9-9783-b3137aef2075'
        state='Block{'+self.item+'}'
        self.raw = dict(clientLoaded=True, placed=self.item, placedState=state, placementEvents=1,
                        serverTicks=11,clientTicks=14,clientStableTicks=5)
        for side in ('server','client'):
            self.raw.update({side:dict(position=[4,60,6],block=self.item,state=state,blockEntity=''),
                             side+'Click':dict(player=self.player,item=self.item,support=[4,59,6],face='UP',
                                              hit=[4.5,60.0,6.5],count=1),side+'Events':1,side+'After':0})
        self.candidate=self.folder/'sample.jar'
        with zipfile.ZipFile(self.candidate,'x') as out:
            out.writestr('pack.mcmeta','{}')
        digest=hashlib.sha256(self.candidate.read_bytes()).hexdigest()
        self.binding.update(sha256=digest,mode='client',modules='1'*64,installed='4'*64)
        self.expected.update(candidateSha256=digest)
        self.inputs=self.folder/'src'
        self.inputs.mkdir()
        self.console=self.folder/'console.log'
        self.latest=self.folder/'latest.log'

    def render(self,sample):
        ns=self.ns
        dims=dict(schema='modporter.dimension-visits.v1',player=self.player,dimensions=[],origin='minecraft:overworld',
                  returned=True,spawningRestored=True,visits={})
        return '\n'.join([
            '[ModPorterPlacement] SESSION '+json.dumps(self.binding),
            '[ModPorterContent] BEGIN '+ns+' '+json.dumps(dict(BLOCK=[self.item],ITEM=[],MOB=[])),
            '[ModPorterContent] CHECK BLOCK '+self.item,
            '[ModPorterContent] OK BLOCK/'+self.item+' '+json.dumps(sample),
            '[ModPorterContent] RESTORED '+ns+' '+self.player,
            '[ModPorterContent] PASS '+ns+' 1',
            '[ModPorterDimensions] BEGIN []',
            '[ModPorterDimensions] PASS '+json.dumps(dims),
            '[ModPorterPlacement] END '+self.binding['nonce']])+'\n'

    def check(self, first, second=None):
        self.console.write_text('Console\n'+first,encoding='utf8')
        self.latest.write_text('Game\n'+(first if second is None else second),encoding='utf8')
        return gate.verify(self.console,self.latest,self.binding,self.inputs,self.candidate,self.expected)

    def test_shared_contract_accepts_matching_logs(self):
        self.assertTrue(self.check(self.render(self.raw))['passed'])

    def test_static_or_partial_is_not_enough(self):
        for field in self.raw:
            with self.subTest(field=field), self.assertRaises(ValueError):
                self.check(self.render({k:v for k,v in self.raw.items() if k!=field}))

    def test_tampered_interaction(self):
        changes=[('serverClick','hit',[4.51,60.0,6.5]),('clientClick','support',[4,59,7]),
                 ('serverClick','player','123'),('clientClick','face','NORTH'),
                 ('client','blockEntity','sample:box'),('server','state','Block{minecraft:air}')]
        for field,sub,value in changes:
            bad=copy.deepcopy(self.raw)
            bad[field][sub]=value
            with self.subTest(field=field,sub=sub), self.assertRaises(ValueError):
                self.check(self.render(bad))
        for field,value in [('placementEvents',True),('clientEvents',0),('serverEvents',2),
                            ('clientAfter',1),('serverAfter',1),('serverTicks',9),('clientStableTicks',1)]:
            with self.subTest(field=field), self.assertRaises(ValueError):
                self.check(self.render(dict(self.raw,**{field:value})))

    def test_binding_is_bidirectional(self):
        good=self.render(self.raw)
        for invalid in [good.replace(self.binding['sha256'],'b'*64),good.replace('1'*64,'6'*64),good.replace('4'*64,'5'*64),good+good,'',good.replace('CHECK','OTHER'),
                        good.replace('PASS '+self.ns,'PASS other'),good+'[ModPorterPlacement] ABORT\n',
                        good.replace('RESTORED','MISSING'),good.replace('BEGIN []','BEGIN ["test:other"]')]:
            with self.subTest(marker=invalid[-150:]), self.assertRaises(ValueError):
                self.check(good,invalid)
        with self.assertRaises(ValueError):
            self.check(good,self.render(dict(self.raw,clientTicks=21)))

    def test_wrong_installed_artifact(self):
        self.candidate.write_bytes(b'a different file')
        with self.assertRaisesRegex(ValueError,'Observed candidate'):
            self.check(self.render(self.raw))

    def test_duplicate_log(self):
        good=self.render(self.raw)
        self.console.write_text(good,encoding='utf8')
        self.latest.write_text(good,encoding='utf8')
        for latest in (self.latest,self.console):
            with self.assertRaises(ValueError):
                gate.verify(self.console,latest,self.binding,self.inputs,self.candidate,self.expected)

    def test_source_declares_more_than_runtime(self):
        good=self.render(self.raw)
        self.expected['expectedRegisteredItemIds'].append(self.ns+':omitted')
        with self.assertRaises(ValueError):
            self.check(good)

    def test_source_dimension_not_visited(self):
        path=self.inputs/'src/main/resources/data/sample/dimension/sky.json'
        path.parent.mkdir(parents=True)
        path.write_text('{}',encoding='ascii')
        with self.assertRaises(ValueError):
            self.check(self.render(self.raw))


if __name__ == '__main__':
    unittest.main()
