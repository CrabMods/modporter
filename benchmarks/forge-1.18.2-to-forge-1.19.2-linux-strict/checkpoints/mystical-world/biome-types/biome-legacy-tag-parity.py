"""Static original Forge release versus actual target tag membership, not a world test."""
import hashlib, pathlib, re, sys, zipfile,json
old,forge,vanilla,version=map(pathlib.Path,sys.argv[1:])
assert hashlib.sha256(old.read_bytes()).hexdigest()=='747916048b8229c08d00f32a14c39933e48275020ba904fb5aa99c236ea99881'
with forge.open('rb') as f: assert hashlib.file_digest(f,'sha256').hexdigest()=='7a0f1e5fd0ae189c8c725091f7341cc0c954a5667fe2f8a46b81cb9857bf5c53'
vj=json.loads(version.read_text());assert vj['id']=='1.19.2'
with vanilla.open('rb') as f: assert hashlib.file_digest(f,'sha1').hexdigest()==vj['downloads']['client']['sha1']
s=old.read_text(); registered={}
for biome,args in re.findall(r'addTypes\(Biomes\.([A-Z0-9_]+),([^\)]+)\);',s):
 assert biome not in registered
 registered['minecraft:'+biome.lower()]={t.strip() for t in args.split(',')}
children={}
for name,args in re.findall(r'public static final Type ([A-Z_]+) = getType\("[A-Z_]+"(?:,([^\)]*))?\);',s):
 children[name]={a.strip() for a in args.split(',') if a.strip()}
assert registered and children.get('WATER')=={'OCEAN','RIVER'}
for biome,types in registered.items():
 for i in range(len(children)):
  extends={p for p,c in children.items() if types&c}
  if extends<=types:break
  types|=extends
 else: raise AssertionError('cyclic types')
tags={}
for f in (vanilla,forge):
 with zipfile.ZipFile(f) as z:
  for p in z.namelist():
   m=re.fullmatch('data/([^/]+)/tags/worldgen/biome/(.+)\\.json',p)
   if m:
    key=m[1]+':'+m[2]; v=json.loads(z.read(p))
    if key not in tags or v.get('replace',False):tags[key]=[]
    tags[key]+=v['values']
def resolve(k,seen=frozenset()):
 assert k not in seen,k
 out=set()
 for v in tags.get(k,[]):
  v=v if isinstance(v,str) else v['id']
  out |= resolve(v[1:],seen|{k}) if v.startswith('#') else {v}
 return out
types='DEAD END FOREST HILLS JUNGLE LUSH MOUNTAIN NETHER OVERWORLD PLAINS SANDY SAVANNA WASTELAND'.split()
candidates={'END':['minecraft:is_end'],'FOREST':['minecraft:is_forest'],'JUNGLE':['minecraft:is_jungle'],'MOUNTAIN':['forge:is_mountain','minecraft:is_mountain'],'NETHER':['minecraft:is_nether'],'OVERWORLD':['minecraft:is_overworld'],'SAVANNA':['minecraft:is_savanna']}
known=set(registered)
print('ORIGINAL_BIOMES',len(known),'ORIGINAL_TYPES',len(children),'TARGET_TAGS',len(tags))
for t in types:
 oldset={k for k,v in registered.items() if t in v}
 proposals=[k for k in candidates.get(t,[])+['forge:is_'+t.lower()] if k in tags]
 if not proposals:
  print(t,'no direct dictionary-equivalent named tag',sorted(oldset)); continue
 for k in proposals:
  newset=resolve(k)&known
  print(t,k,'old_count',len(oldset),'target_common_count',len(newset),'removed',sorted(oldset-newset),'extra',sorted(newset-oldset))
assert any('HILLS' in v for v in registered.values())
assert ('forge:is_hills' not in tags and 'minecraft:is_hills' not in tags)
