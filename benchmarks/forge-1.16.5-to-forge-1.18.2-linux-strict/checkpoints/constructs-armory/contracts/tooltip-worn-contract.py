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

def code_methods(raw):
 f=io.BytesIO(raw); assert f.read(4)==b'\xca\xfe\xba\xbe'; f.read(4)
 u1=lambda:f.read(1)[0]
 u2=lambda:struct.unpack('>H',f.read(2))[0]
 u4=lambda:struct.unpack('>I',f.read(4))[0]
 c=[None]*u2()
 i=1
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
 def ref(i):
  if not isinstance(c[i],tuple):return c[i]
  _,o,p=c[i]; return (c[c[o]],c[c[p][1]],c[c[p][2]])
 f.read(6); f.read(2*u2())
 def members(want):
  out={}
  for _ in range(u2()):
   access,name,desc=u2(),c[u2()],c[u2()]
   for __ in range(u2()):
    attr,n=c[u2()],u4()
    b=f.read(n)
    if want and attr=='Code':
     ln=struct.unpack('>I',b[4:8])[0]
     out[name,desc]=list(trace(b[8:8+ln],ref))
  return out
 members(False);return members(True)
lengths={**dict.fromkeys([16,18,*range(21,26),*range(54,59),169,188],2),**dict.fromkeys([17,19,20,132,*range(153,169),*range(178,185),187,189,192,193,198,199],3),185:5,186:5,197:4,200:5,201:5}
def trace(code,ref):
 i=0
 while i<len(code):
  op=code[i]
  if op in range(178,186):
   yield (i,hex(op),ref(int.from_bytes(code[i+1:i+3],'big')))
  if op in range(153,168) or op in (198,199):
   yield (i,hex(op),i+int.from_bytes(code[i+1:i+3],'big',signed=True))
  if op in (170,171):
   b=(i+4)&~3
   if op==170:
    lo,hi=struct.unpack_from('>ii',code,b+4);i=b+12+4*(hi-lo+1)
   else:i=b+8+8*struct.unpack_from('>i',code,b+4)[0]
  elif op==196:i+=6 if code[i+1]==132 else 4
  else:i+=lengths.get(op,1)
 assert i==len(code)
def sample(jar,suffix,method,marker=None):
 path=next(x for x in jar.namelist() if x.endswith('/'+suffix+'.class'))
 all=code_methods(jar.read(path))
 selected={(n,d):[v for v in ops if isinstance(v[-1],int) or v[0] in (138,139,140,141) or any(q in v[-1][1] for q in ('Iterator','get','has','next','size','add','is','onUpdate','Tag'))] for (n,d),ops in all.items() if n==method and (marker is None or marker in d)}
 for d,seq in selected.items():
  print('METHOD',suffix,d)
  for op in seq:print(op)
 assert len(selected)==1,(suffix,len(selected))
 return next(iter(selected.values()))
old=sample(orig,'MaterialArmorItem','getArmorStats')
native=sample(t,'TooltipUtil','getArmorStats','mantle/client/TooltipKey')
print('EVENT_SOURCE')
s=z['src']; path=next(x for x in s.namelist() if x.endswith('/ConstructsArmoryEvents.java'))
for j,l in enumerate(s.read(path).decode().splitlines(),1):
 if j>=65:print(j,l)
mod=lambda rows,name:[i for i,op,ref in rows if isinstance(ref,tuple) and ref[1]==name]
assert len(mod(old,'addInformation'))==1 and not mod(old,'addTooltip')
assert len(mod(native,'addTooltip'))==1 and not mod(native,'addInformation')
for rows,call in ((old,'addInformation'),(native,'addTooltip')):
 pc,=mod(rows,call)
 assert any(isinstance(v,int) and v<pc<i for i,op,v in rows),rows
print('PASS exact old and target armor tooltip constructions contain one dispatch inside each modifier loop; native runtime not executed')
for n in t.namelist():
 if n.endswith('/ModifiableArmorMaterial.class'):
  _,_,fields,methods,_=classinfo(t.read(n))
  arm=[(a,f,d) for a,f,d in fields if f=='ARMOR_SLOTS']; print('ARMOR_SLOTS',arm); assert any(a&1 and d=='[Lnet/minecraft/world/entity/EquipmentSlot;' for a,f,d in arm)
 if n.endswith('/EquipmentContext.class'):
  ms=classinfo(t.read(n))[3]; assert any(a&1 and f=='getToolInSlot' and d=='(Lnet/minecraft/world/entity/EquipmentSlot;)Lslimeknights/tconstruct/library/tools/nbt/IToolStackView;' for a,f,d in ms)
hooks=[(i,op,v) for i,op,v in native if isinstance(v,tuple) and v[1]=='TOOLTIP']
assert hooks==[(138,'0xb2',('slimeknights/tconstruct/library/modifiers/TinkerHooks','TOOLTIP','Lslimeknights/tconstruct/library/modifiers/ModifierHook;'))]
import tomllib
tcon=tomllib.loads(t.read('META-INF/mods.toml').decode())
mantle=tomllib.loads(z['mantle'].read('META-INF/mods.toml').decode())
def dep(obj,mod,target):
 return next(x for x in obj['dependencies'][mod] if x['modId']==target)
assert dep(tcon,'tconstruct','forge')['versionRange']=='[40.1.88,)'
assert dep(tcon,'tconstruct','mantle')['versionRange']=='[1.9.49,)'
assert dep(mantle,'mantle','forge')['versionRange']=='[40.1.9,)'
assert all(k in s.read(path).decode() for k in ('living.isSpectator()', '!context.hasModifiableArmor()', '!living.world.isRemote() && living.isAlive() && living.ticksExisted % 20 == 0','context.getToolInSlot(slotType)','getModule(IArmorUpdateModifier.class)'))
print('PASS worn update source guards and authentic target EquipmentSlot lookup; runtime not executed')
