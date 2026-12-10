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
for n in sorted(t.namelist()):
 if n.endswith(('/ArmorSlotType.class','/IToolStatProvider.class','/ToolStack.class','/Modifier.class','/EquipmentContext.class','/ToolDefinition.class','/ModifiableArmorMaterial$Builder.class')):
  m,h,a,p,r=classinfo(t.read(n)); print('TARGET',n,m,h)
  for acc,name,d in a+p:
   if name in ('HELMET','CHESTPLATE','LEGGINGS','BOOTS','buildStats','validate','getModifierLevel','getStats','getModifier','getSlot','setStatsProvider','getPersistentData','getVolatileData','from','copy','isBroken','getParts','getMaterials','getModifiers','getDefinition','getArmor','getId','getDurability') and acc&1: print(' ',name,d)
R=collections.Counter(); F=collections.defaultdict(set)
for n in orig.namelist():
 if n.endswith('.class'):
  for tag,owner,name,desc in classinfo(orig.read(n))[-1]:
   if owner.startswith('slimeknights/tconstruct'):
    R[owner]+=1
    if 'IModifierToolStack' in owner or 'TooltipFlag' in owner: F[owner].add((name,desc))
for o,q in sorted(F.items()):print('OLD',o,sorted(q))
print('RELEASE_JAVA',sum(n.endswith('.class') for n in orig.namelist()))
print('RELEASE_FIXTURES',[(p,sum(n.startswith(p) and n.endswith('.json') for n in orig.namelist())) for p in ['data/constructsarmory/recipes/','data/constructsarmory/tinkering/','assets/constructsarmory/models/','data/constructsarmory/tags/']])

def methods(n):
 return {(name,desc) for acc,name,desc in classinfo(t.read(n+'.class'))[3] if acc&1}
def exact(n,name,desc):
 assert (name,desc) in methods(n), (n,name,desc)
lib='slimeknights/tconstruct/library/'
nbt=lib+'tools/nbt/'
defn=lib+'tools/definition/'
slots='slimeknights/tconstruct/tools/item/ArmorSlotType'
slot_fields={(name,d) for a,name,d in classinfo(t.read(slots+'.class'))[2] if a&1}
for k in ('HELMET','CHESTPLATE','LEGGINGS','BOOTS'):assert (k,'L'+slots+';') in slot_fields
exact(slots,'fromEquipment','(Lnet/minecraft/world/entity/EquipmentSlot;)L'+slots+';')
exact(defn+'IToolStatProvider','buildStats','(L'+defn+'ToolDefinition;L'+nbt+'MaterialNBT;)L'+nbt+'StatsNBT;')
assert not any(n=='buildStats' and 'java/util/List' in d for n,d in methods(defn+'IToolStatProvider'))
exact(defn+'ModifiableArmorMaterial$Builder','setStatsProvider','(L'+slots+';L'+defn+'IToolStatProvider;)L'+defn+'ModifiableArmorMaterial$Builder;')
exact(nbt+'MaterialNBT','get','(I)L'+lib+'materials/definition/MaterialVariant;')
exact(nbt+'MaterialNBT','getList','()Ljava/util/List;')
exact(nbt+'ToolStack','getMaterials','()L'+nbt+'MaterialNBT;')
exact(nbt+'ToolStack','getVolatileData','()L'+nbt+'IModDataView;')
exact(nbt+'IToolStackView','getMultiplier','(L'+lib+'tools/stat/INumericToolStat;)F')
for path in (nbt+'IModifierToolStack.class',lib+'utils/TooltipFlag.class',lib+'tools/ToolDefinition.class'):assert path not in t.namelist()
for name in ('MaterialVariant','IToolContext'):
 candidate=next(x for x in t.namelist() if x.endswith('/'+name+'.class'))
 ci=classinfo(t.read(candidate))
 print('FOLLOWUP',name,ci[1],[(n,d) for a,n,d in ci[3] if a&1])
for key,n in [('recipes',39),('tinkering',8),('tags',10)]:
 assert sum(x.startswith('data/constructsarmory/'+key+'/') and x.endswith('.json') for x in orig.namelist())==n
print('PASS pinned classfile contract and original receipt counts; no Java compile/Forge gameplay')
