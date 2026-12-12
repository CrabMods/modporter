"""One bound, ordinary non-BlockItem observed through an integrated physical client and server.
This is a per-item input/held/drop reader, never an inventory/world pass.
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

INPUTS = ['ATTACK_AIR','ATTACK_BLOCK','ATTACK_ENTITY','USE_AIR','USE_ENTITY','USE_BLOCK']
HOOKS = {'ATTACK_AIR':{'LeftClickEmpty'}, 'ATTACK_BLOCK':{'LeftClickBlock'}, 'ATTACK_ENTITY':{'AttackEntityEvent'},
         'USE_AIR':{'RightClickItem'},'USE_BLOCK':{'RightClickBlock'},'USE_ENTITY':{'EntityInteract','EntityInteractSpecific'}}
def read(path,common,args):
 events=[]
 for raw in path.read_text(encoding='utf-8-sig',errors='strict').splitlines():
  line=common.ANSI.sub('',raw).rstrip()
  require(not common.ERROR.search(line),'runtime diagnostic during input observation')
  if '[ModPorterItem1165]' not in line:continue
  require(line.count('[ModPorterItem1165] ')==1,'unexpected observer marker')
  name,sep,encoded=line.split('[ModPorterItem1165] ',1)[1].partition(' ')
  require(sep and name!='FAIL','observer failed')
  data=json.loads(encoded,object_pairs_hook=no_duplicate)
  events.append((name,data))
 require(len(events)==29,'expected two held observations + four per input + three toss stages')
 names=[event[0] for event in events]
 require(names[:2]==['HELD_CLIENT','HELD_SERVER'],'client/server held order')
 identity=events[0][1]
 require(type(identity)is dict and set(identity)=={'item','player','candidateSHA','probeSHA'},'unexpected identity')
 require(identity['item']==args.item and identity['candidateSHA']==args.candidate_sha256 and identity['probeSHA']==args.probe_sha256,'wrong mod or probe')
 require(str(uuid.UUID(identity['player']))==identity['player'],'noncanonical player uuid')
 for name,data in events:
  require(type(data)is dict and all(data[k]==v for k,v in identity.items()),'cross-player, cross-artifact or cross-item evidence')
 require(events[1][1]==identity,'changed identity')
 require(common.INPUTS==INPUTS,'unexpected shared input order')
 last_tick=0
 for i,expected in enumerate(INPUTS):
  stage=events[2+4*i:6+4*i]
  expected_server='SERVER_SWING' if expected=='ATTACK_AIR' else 'SERVER_EVENT'
  require(stage[0][0]=='DISPATCH' and stage[3][0]=='OBSERVED','missing input dispatch or completion')
  require({stage[1][0],stage[2][0]}=={'CLIENT_EVENT',expected_server},'missing gameplay hook')
  if expected=='ATTACK_AIR':require(stage[1][0]=='CLIENT_EVENT','swing preceded client miss')
  ray=stage[0][1]['target']
  require(type(ray)is str,'missing ray')
  if expected.endswith('_AIR'):require(ray=='miss','expected air')
  elif expected.endswith('_BLOCK'):
   require(re.fullmatch(r'block:-?\d+:-?\d+:-?\d+',ray),'expected block')
   x,y,z=map(int,ray.split(':')[1:])
   require(abs(x)<30000000 and abs(z)<30000000 and 0<=y<256,'hit out of bounds')
  else:
   kind,entity,eid=ray.split(':')
   require(kind=='entity' and str(uuid.UUID(entity))==entity and entity!=identity['player'] and 0<int(eid)<=2147483647 and str(int(eid))==eid,'wrong entity')
  client=server=False
  for event,data in stage:
   common_keys=set(identity)|{'step','action','target','client','server','serverTick'}
   if event in ('CLIENT_EVENT','SERVER_EVENT'):
    require(data.get('hook') in HOOKS[expected],'wrong gameplay hook')
    common_keys.add('hook')
   require(set(data)==common_keys and type(data['step'])is int and data['step']==i,'out of order')
   require(data['action']==expected and data['target']==ray,'event changed between dispatch and observation')
   if event=='CLIENT_EVENT':client=True
   if event==expected_server:server=True
   require(data['client']is client and data['server']is server,'missing peer acknowledgment')
   require(type(data['serverTick'])is int and data['serverTick']>=max(1,last_tick),'invalid tick')
   last_tick=data['serverTick']
  require(server and client,'wrong delivery')
 require(names[-3:]==['TOSS_SERVER','GROUND_SERVER','GROUND_MATCH'],'no real drop and synchronized ground observation')
 toss=events[-3][1]
 require(set(toss)==set(identity)|{'uuid','network'},'unexpected toss')
 require(str(uuid.UUID(toss['uuid']))==toss['uuid'] and toss['uuid']!=identity['player'],'invalid dropped item uuid')
 require(type(toss['network'])is int and 0<toss['network']<=2147483647,'invalid network id')
 for name,row in events[-2:]:
  keys=set(toss)|{'onGround'}
  if name=='GROUND_MATCH':keys.update(('clientLoaded','clientTicks','serverTicks'))
  require(set(row)==keys and all(row[k]==v for k,v in toss.items()) and type(row['network'])is int and row['onGround'] is True,'substituted or ungrounded entity')
 terminal=events[-1][1]
 require(terminal['clientLoaded'] is True and type(terminal['clientTicks'])is int and terminal['clientTicks']>=3 and type(terminal['serverTicks'])is int and terminal['serverTicks']>=10,'not stable long enough')
 return events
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
 for k in ('namespace','item','candidate-sha256','probe-sha256','verifier-sha256'):p.add_argument('--'+k,required=True)
 a=p.parse_args()
 for k in ('candidate','probe','verifier'):
  require(sha(getattr(a,k))==getattr(a,k+'_sha256'),'input changed: '+k)
 require(a.verifier_sha256=='4143bb2210972b5e56f2b4710b7ebfaa20325a38034b6fb48ddf72fcd4df733a','unaudited shared reader')
 require(not a.console.samefile(a.game)and sha(a.console)!=sha(a.game),'need independently captured logs')
 hashes=[sha(p)for p in (a.console,a.game,a.probe,a.candidate)]
 mod=load_reader(a)
 require(mod.ID.fullmatch(a.item) and a.item.partition(':')[0]==a.namespace,'bad item identity')
 require(not a.candidate.samefile(a.probe) and a.candidate_sha256!=a.probe_sha256,'candidate and observer must differ')
 records=read(a.console,mod,a)
 require(records==read(a.game,mod,a),'independent console and game log disagree')
 native=records[-1][1];key='ITEM/'+native['item']
 sample={k:native[k]for k in ('clientLoaded','serverTicks','uuid','onGround')}
 sample.update(inputs=[entry[1]['action']for entry in records if entry[0]=='OBSERVED'],held=records[0][1]==records[1][1])
 mod.validate_sample(key,sample)
 require(hashes==[sha(p)for p in (a.console,a.game,a.probe,a.candidate)],'evidence changed during readback')
 print(json.dumps(dict(scope='single native integrated non-block item only',consoleSha=sha(a.console),gameSha=sha(a.game),candidateSha=sha(a.candidate),probeSha=sha(a.probe),verified=key,events=records,details=sample,fullRegistry=False,strict=False),sort_keys=True))
if __name__=='__main__':main()
