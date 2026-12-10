import urllib.request, concurrent.futures, io, zipfile, hashlib,re,struct,collections
urls={'src':('https://codeload.github.com/illusivesoulworks/constructsarmory/zip/509d429fa367eee2bdcf288cf68e6f4726dfde31','43185fa72bb7a78744ccdae490c0bf1739a61eeff178a32b67a712c58c35f28b'),'tcon':('https://edge.forgecdn.net/files/5748/362/TConstruct-1.18.2-3.7.2.167.jar','f3ee9421fc214dcfd863b304fd09e9ad09b21e12f75a80b2133063972e23e6bd'),'mantle':('https://edge.forgecdn.net/files/5979/027/Mantle-1.18.2-1.9.54.jar','6d3845b4a835c19552ea7052ea26570c8c92d70b29451c35978b2f48cca156e2'),'original':('https://edge.forgecdn.net/files/3861/380/constructsarmory-forge-2.0.0-alpha.2%2B1.16.5.jar','172dc1d22b6833187339ae6c431200c482fa7ea8c658be8b52eb1ba5d9f17969')}
def pin(args):
 k,(url,h)=args
 with urllib.request.urlopen(url,timeout=20) as f:b=f.read(30_000_000)
 assert hashlib.sha256(b).hexdigest()==h,(k,hashlib.sha256(b).hexdigest())
 return k,zipfile.ZipFile(io.BytesIO(b))
def classinfo(data):
 f=io.BytesIO(data); assert f.read(4)==b'\xca\xfe\xba\xbe'
 u1=lambda:f.read(1)[0]
 u2=lambda:struct.unpack('>H',f.read(2))[0]
 u4=lambda:struct.unpack('>I',f.read(4))[0]
 minor,major=u2(),u2(); c=[None]*u2(); i=1
 while i<len(c):
  t=u1()
  if t==1:c[i]=f.read(u2()).decode('utf8','replace')
  elif t in (7,8,16,19,20):c[i]=u2()
  elif t in (9,10,11,12,17,18):c[i]=(t,u2(),u2())
  elif t in (3,4):f.read(4)
  elif t in (5,6):f.read(8);i+=1
  elif t==15:f.read(3)
  else:raise ValueError(t)
  i+=1
 flags,this,parent=u2(),u2(),u2()
 hierarchy=[c[c[p]] for p in [parent]+[u2() for _ in range(u2())] if p]
 def fields():
  a=[]
  for _ in range(u2()):
   acc,name,desc=u2(),c[u2()],c[u2()]; a.append((acc,name,desc))
   for __ in range(u2()): u2();f.seek(u4(),1)
  return a
 attrs=fields();methods=fields()
 refs={(tag,c[c[o]],c[c[p][1]],c[c[p][2]]) for e in c if isinstance(e,tuple) and len(e)==3 for tag,o,p in [e] if tag in (9,10,11)}
 return major,hierarchy,attrs,methods,refs
with concurrent.futures.ThreadPoolExecutor() as ex:z=dict(ex.map(pin,urls.items()))
orig=z['original']; t=z['tcon']

import json
def load(j,n):return json.loads(j.read(n))
def resources(j,p):return {n:load(j,n) for n in j.namelist() if n.startswith(p) and n.endswith('.json')}
oldroot='data/constructsarmory/'
targetroot='data/tconstruct/'
old=resources(orig,oldroot+'recipes/')
new=resources(t,targetroot+'recipes/')
def schema(o):return tuple(sorted(o))
def shapes(data):
 r=collections.defaultdict(collections.Counter)
 for n,o in data.items():r[o['type']][schema(o)]+=1
 return r
s0,s1=shapes(old),shapes(new)
assert sum(map(sum,(c.values() for c in s0.values())))==39 and len(s0)==6 and set(s0)<=set(s1)
for typ,v in sorted(s0.items()):
 print('FAMILY',typ,'old',sorted(v.items()),'matching target shapes',[(sorted(sh),s1[typ][sh]) for sh in sorted(v)],'target top',s1[typ].most_common(3))
slots={'boots':'feet','chestplate':'body','helmet':'head','leggings':'legs'}
for slot,plate in slots.items():
 tool='material_armor_'+slot
 parts=['constructsarmory:'+plate+'_plate','constructsarmory:mail']
 layout=load(orig,oldroot+'tinkering/station_layouts/'+tool+'.json')
 spec=load(orig,oldroot+'tinkering/tool_definitions/'+tool+'.json')
 assert [x['icon'] for x in layout['input_slots']]==parts
 assert [x['filter']['item'] for x in layout['input_slots']]==parts
 assert [x['item'] for x in spec['parts']]==parts
 assert spec['slots']=={'upgrades':1,'defense':2,'abilities':1}
 rec=old[oldroot+'recipes/tools/building/'+tool+'.json'];print('BUILD',tool,rec)
 st=[o for o in resources(t,targetroot+'tinkering/station_layouts/').values() if schema(o)==schema(layout)]
 assert st and any(o.get('input_slots') and schema(o['input_slots'][0])==schema(layout['input_slots'][0]) for o in st)
 plate_stock=load(t,targetroot+'tinkering/tool_definitions/plate_'+slot+'.json')
 assert plate_stock.get('parts')!=spec['parts']
 print('LAYOUT',slot,parts,spec['slots'],'native aligned layouts',len(st))
print('PASS four ordered layouts/definitions and no stock armor substitution; data loader not executed')
