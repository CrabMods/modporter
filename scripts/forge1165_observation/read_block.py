"""Two-observation reader: a single real integrated BlockItem, never a full world pass.
Uses the unchanged shared sample reader only after native evidence checks.
"""
import sys,re,hashlib,json,uuid,argparse
from pathlib import Path
def require(value,reason):
 if not value:raise ValueError(reason)
def sha(f):
 with f.open('rb') as stream:return hashlib.file_digest(stream,'sha256').hexdigest()
def no_duplicate(items):
 out={}
 for key,value in items:
  require(key not in out,'duplicate evidence field')
  out[key]=value
 return out
def read(path,common,args):
 events=[]
 records=[]
 for line in path.read_text(encoding='utf-8-sig',errors='strict').splitlines():
  line=common.ANSI.sub('',line).rstrip()
  require(not common.ERROR.search(line),'unexpected runtime diagnostic')
  if '[ModPorterPlacement1165]' not in line:continue
  action,sep,raw=line.split('[ModPorterPlacement1165] ',1)[1].partition(' ')
  require(sep and action!='FAIL','observer failed')
  sample=json.loads(raw,object_pairs_hook=no_duplicate)
  require(isinstance(sample,dict),'missing evidence')
  require(sample['mod']==args.namespace and sample['sha256']==args.candidate_sha256 and sample['observerSHA256']==args.probe_sha256,'wrong installed artifact')
  require(sample['item']==args.item and sample['block']==args.block,'wrong item-to-block mapping')
  require(sample['hand']=='MAIN_HAND' and sample['face']=='UP','wrong hand/face')
  uuid.UUID(sample['player'])
  require(all(type(sample[k])is int for k in ('x','y','z','count'))and sample['count']>0,'invalid coordinates/stack')
  require(sample['support']in ('Block{minecraft:stone}','Block{minecraft:dirt}') and sample['clientBefore']=='Block{minecraft:air}','unusable site')
  if records:
   require(all(sample[k]==v for k,v in records[-1].items()),'changed identity, count, or coordinates')
  records.append(sample);events.append(action)
 require(len(events)==7 and events[:2]==['QUEUE','DISPATCH'] and events[-1]=='MATCH','queue/dispatch/synchronization missing')
 require(set(events[2:-1])=={'CLIENT_USE','SERVER_USE','PLACE','SERVER_STABLE'} and events.index('SERVER_USE')<events.index('PLACE')<events.index('SERVER_STABLE'),'event order')
 require(records[1].get('input')=='USE_BLOCK' and records[events.index('SERVER_USE')].get('serverBefore')=='Block{minecraft:air}','not a placement')
 final=records[-1];state=final['placed']
 require(re.fullmatch(r'Block\{'+re.escape(args.block)+r'\}(?:\[[^]\r\n]+\])?',state),'wrong resulting state key')
 require(all(final[k]==state for k in ('clientAfter','serverAfter','serverStable')),'client/server disagreement')
 require(12<=final['serverTicks']<=100 and final['clientLoaded'] is True and final['afterCount']==final['serverCount']==final['count']-1,'missing stability or survival consumption')
 return events,records
def load_reader(a):
 # Compile the pinned source bytes, never an adjacent .pyc.
 raw=a.verifier.read_bytes()
 require(hashlib.sha256(raw).hexdigest()==a.verifier_sha256,'shared verifier changed during validation')
 scope={'__name__':'modporter_verified_world_reader','__file__':str(a.verifier)}
 exec(compile(raw,str(a.verifier),'exec'),scope)
 from types import SimpleNamespace
 import zipfile
 lock=Path(__file__).resolve().with_name('sdk.json')
 require(sha(lock)=='2e45635dbb5272c536f97781d28b977f9efce7fe7e4198725fc713bd9e0c3d88','unreviewed reference observer')
 expected=json.loads(lock.read_bytes())['productionEntries']
 with zipfile.ZipFile(a.probe)as jar:
  names=jar.namelist()
  require(len(names)==len(set(names)) and {k for k in names if not k.endswith('/')}==set(expected),'unexpected observer payload')
  require(all(hashlib.sha256(jar.read(k)).hexdigest()==v for k,v in expected.items()),'observer classes differ from reference')
 require(not a.candidate.samefile(a.probe) and a.candidate_sha256!=a.probe_sha256,'candidate and observer must differ')
 return SimpleNamespace(**scope)

def main():
 p=argparse.ArgumentParser()
 for k in ('candidate','probe','console','game','verifier'):p.add_argument('--'+k,type=Path,required=True)
 for k in ('namespace','item','block','candidate-sha256','probe-sha256','verifier-sha256'):p.add_argument('--'+k,required=True)
 a=p.parse_args()
 for k in ('candidate','probe','verifier'):
  require(sha(getattr(a,k))==getattr(a,k+'_sha256'),'input changed: '+k)
 require(a.verifier_sha256=='4143bb2210972b5e56f2b4710b7ebfaa20325a38034b6fb48ddf72fcd4df733a','unaudited shared reader')
 require(not a.console.samefile(a.game)and sha(a.console)!=sha(a.game),'need independently captured logs')
 hashes=[sha(p)for p in (a.console,a.game,a.probe,a.candidate)]
 mod=load_reader(a)
 require(all(mod.ID.fullmatch(k)and k.partition(':')[0]==a.namespace for k in (a.item,a.block)), 'wrong registry namespace')
 ev,rows=read(a.console,mod,a)
 require((ev,rows)==read(a.game,mod,a),'independent logs disagree')
 terminal=rows[-1]
 key='BLOCK/'+terminal['item']
 sample={'clientLoaded':terminal['clientLoaded'],'placed':terminal['block'],'native':terminal}
 mod.validate_sample(key,sample)
 require(hashes==[sha(p)for p in (a.console,a.game,a.probe,a.candidate)],'evidence changed during readback')
 print(json.dumps(dict(scope='single native integrated placement only',consoleSha=sha(a.console),gameSha=sha(a.game),candidateSha=sha(a.candidate),probeSha=sha(a.probe),verified=key,events=ev,details=sample,fullRegistry=False,strict=False),sort_keys=True))
if __name__=='__main__':main()
