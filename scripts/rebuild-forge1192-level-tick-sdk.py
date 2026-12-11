#!/usr/bin/env python3
"""Generate deterministic server-only compile SDKs from actual installed official runtime.
These new named SDKs do not reproduce, replace, or claim existing backend artifact pins."""
import argparse,hashlib,json,os,re,shutil,subprocess,sys,zipfile
from pathlib import Path
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('side',choices=['old','target'])
parser.add_argument('--install',required=True,type=Path,help='verified official patched Forge server installation')
parser.add_argument('--vanilla-inputs',type=Path,help='verified same Minecraft 1.18.2 vanilla mappings for a patch-only recovery')
parser.add_argument('--fart',required=True,type=Path)
parser.add_argument('--srgutils',required=True,type=Path)
parser.add_argument('--java',required=True,type=Path)
parser.add_argument('--projection',choices=['level-tick','entity-leave','chunk-lifetime','clone-persistent','effect-added','entity-data-serializer'],default='level-tick')
parser.add_argument('--out',required=True,type=Path,help='nonexistent output directory')
a=parser.parse_args()
old=a.side=='old'
r=a.out.absolute()
assert r.parent.is_dir() and r.parent.resolve()==r.parent and not r.exists() and not r.is_symlink()
assert shutil.disk_usage(r.parent).free>=12_000_000
installed=a.install.resolve(strict=True)
libs=installed/'libraries'
v,mcp=('1.18.2-40.2.0','1.18.2-20220404.173914') if old else ('1.19.2-43.5.0','1.19.2-20220805.130853')
game=libs/'net/minecraft/server'/mcp
forge=libs/'net/minecraftforge/forge'/v
hop=(a.vanilla_inputs.resolve(strict=True) if a.vanilla_inputs else installed)/'libraries'
tsrg=hop/'de/oceanlabs/mcp/mcp_config'/mcp/f'mcp_config-{mcp}-mappings-merged.txt'
moj=hop/'net/minecraft/server'/mcp/f'server-{mcp}-mappings.txt'
patch=forge/f'forge-{v}-server.jar'
universal=forge/f'forge-{v}-universal.jar'
srg=game/f'server-{mcp}-srg.jar'
args=forge/'unix_args.txt'
fart=a.fart.resolve(strict=True)
util=a.srgutils.resolve(strict=True)
j=a.java.resolve(strict=True)
def sha(p):
 with p.open('rb') as x:return hashlib.file_digest(x,'sha256').hexdigest()
def bsha(x):return hashlib.sha256(x).hexdigest()
cans={
 'patch':(patch,'4993f609d3a36a79be1d097cddd26b70b408110072852c669feaa47e0d4033ab','6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2'),
 'universal':(universal,'df22490651a6fe07a0996c3cf59a89df0b1e74579418be98aba0ccdc7b16ab7d','a414bf748159d4793cfc7f4bc7f7f1458024f65ca84236dc9e7d43a289251f75'),
 'srg':(srg,'21e577a279080a511f8349e9293b05ddcbbf4c06c0d4392f313c0404ff5a67be','18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a'),
 'merged':(tsrg,'343c93e401a05b40f07b72586fe858605f6463ab6e2c9ac8d7ef571164704cbf','0f118fa240b8e17d7f7756a8d4faad3d8f547133ac115e2d730db770b65df684'),
 'official':(moj,'2a674d9721824beb424337dab39a2ec3553babf0fa4c75fde66706c73c17539a','e3e93dac4d886924ff3b81ce5d210925b9e4112776fdef4d0e6d5fefb062a879'),
 'fart':(fart,*['c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679']*2),
 'srgutil':(util,*['f10b366cdc4df20de8a50511f49fded5ea0fe8f7a476ff984a12f65a1602533e']*2)}
for key,(p,h1,h2) in cans.items():assert p.is_file() and sha(p)==(h1 if old else h2),key
assert sha(args)==('85ddbbd9ff22efb2efd02ef058f95bdd56c4452bef42ac09e7d5c431a0bf0c09' if old else '6eba42de11a8eb4050c8c2997f0f870d6a7491e7fd0b165f0ec5017902b49853')
r.mkdir(mode=0o700)
indexed={}; collision=[]; jvm=[j,'-Xmx420m','-XX:+UseSerialGC','-XX:ActiveProcessorCount=2']
def zipclasses(z):
 a=[n for n in z.namelist() if n.endswith('.class') and n!='module-info.class' and not n.startswith('META-INF/versions/')]
 assert len(a)==len(set(a))
 return sorted(a)
def writezip(z,n,b):
 i=zipfile.ZipInfo(n,(1980,1,1,0,0,0));i.compress_type=zipfile.ZIP_DEFLATED
 z.writestr(i,b)
def run(name,*argv):
 with (r/(name+'.raw')).open('xb') as f:
  subprocess.run(list(map(str,argv)),cwd=r,stdout=f,stderr=subprocess.STDOUT,check=True,timeout=300)
surface={
 'net/minecraft/world/level/Level.class',
 'net/minecraft/server/level/ServerLevel.class',
 'net/minecraft/resources/ResourceLocation.class',
}
if a.projection=='entity-leave':
 surface={'net/minecraft/world/entity/Entity.class','net/minecraft/world/entity/Entity$RemovalReason.class'}
if a.projection=='chunk-lifetime':
 surface={'net/minecraft/world/level/chunk/ChunkAccess.class','net/minecraft/world/level/ChunkPos.class'}
if a.projection=='clone-persistent':
 surface={'net/minecraft/nbt/CompoundTag.class'}
if a.projection=='effect-added':
 surface={'net/minecraft/world/effect/MobEffectInstance.class'}
if a.projection=='entity-data-serializer':
 surface={'net/minecraft/network/syncher/EntityDataSerializer.class'}
named_file=('tick' if a.projection=='level-tick' else a.projection)+'-named-server-compile.jar'

with zipfile.ZipFile(patch) as p,zipfile.ZipFile(universal) as u,zipfile.ZipFile(srg) as b:
 maps={name:set(zipclasses(z)) for name,z in [('patch',p),('universal',u),('srg',b)]}
 zips={'patch':p,'universal':u,'srg':b}
 with zipfile.ZipFile(r/'overlay-srg.jar','x') as out:
  for n in sorted(surface):
   roles=[x for x in ('patch','srg','universal') if n in maps[x]]
   winner=roles[0]
   data=zips[winner].read(n)
   if 'universal' in roles and len(roles)>1:assert u.read(n)==data,(n,roles)
   if len(roles)>1:collision.append((n,roles))
   indexed[n]={'origin':winner,'srg':bsha(data)}
   writezip(out,n,data)
(r/'Bridge.java').write_text('''import java.io.File;import java.nio.file.Path;import net.minecraftforge.srgutils.IMappingFile;
class Bridge{public static void main(String[] x)throws Exception{
 IMappingFile.load(new File(x[0])).reverse().chain(IMappingFile.load(new File(x[1])).reverse())
   .write(Path.of(x[2]),IMappingFile.Format.TSRG2,false);
}}''')
run('mapping',*jvm,'--class-path',util,r/'Bridge.java',tsrg,moj,r/'srg-to-official.tsrg')
# Loader/library paths in the official args, plus explicit Forge FML jars. Release SDK classes win.
picked=[]
for line in args.read_text().splitlines():
 if line.startswith('-DlegacyClassPath='):
  picked.extend(installed/x for x in line.partition('=')[2].split(':'))
for artifact in ('javafmllanguage','fmlcore','mclanguage','lowcodelanguage'):
 picked.extend(sorted((libs/'net/minecraftforge'/artifact/v).glob('*.jar')))
picked=list(dict.fromkeys([patch,srg,universal,*picked]))
assert len(picked)>25 and all(p.is_file() for p in picked)
run('rename',*jvm,'-jar',fart,'--input',r/'overlay-srg.jar','--output',r/'named-raw.jar',
 '--map',r/'srg-to-official.tsrg','--threads','1',*[a for x in picked for a in ('--lib',str(x))])
classmap={}
for line in (r/'srg-to-official.tsrg').read_text().splitlines()[1:]:
 if line and not line.startswith('\t'):
  k,v_=line.split()[:2];classmap[k+'.class']=v_+'.class'
reverse={}
for name in indexed:
 new=classmap.get(name,name)
 assert new not in reverse,(name,reverse.get(new))
 reverse[new]=name
with zipfile.ZipFile(r/'named-raw.jar') as raw,zipfile.ZipFile(r/named_file,'x') as out:
 names=zipclasses(raw)
 assert set(names)==set(reverse),(len(names),len(reverse),list(sorted(set(names)^set(reverse)))[:12])
 for n in names:
  data=raw.read(n)
  indexed[reverse[n]].update({'namedPath':n,'named':bsha(data)})
  writezip(out,n,data)
named=r/named_file
with zipfile.ZipFile(named) as z:assert z.testzip() is None
if a.projection=='level-tick':
 run('canary',j.with_name('javap'),'-p','-classpath',named,
     'net.minecraft.world.level.Level','net.minecraft.server.level.ServerLevel','net.minecraft.resources.ResourceLocation')
 proof=(r/'canary.raw').read_text()
 assert ' isClientSide;' in proof and 'extends net.minecraft.world.level.Level' in proof and 'getNamespace();' in proof and 'getPath();' in proof
elif a.projection=='entity-leave':
 run('canary',j.with_name('javap'),'-p','-classpath',named,
     'net.minecraft.world.entity.Entity','net.minecraft.world.entity.Entity$RemovalReason')
 proof=(r/'canary.raw').read_text()
 assert ' getRemovalReason();' in proof and ' getUUID();' in proof and ' CHANGED_DIMENSION;' in proof and ' DISCARDED;' in proof
elif a.projection=='chunk-lifetime':
 run('canary',j.with_name('javap'),'-p','-classpath',named,
     'net.minecraft.world.level.chunk.ChunkAccess','net.minecraft.world.level.ChunkPos')
 proof=(r/'canary.raw').read_text()
 assert 'net.minecraft.world.level.ChunkPos getPos();' in proof and 'long toLong();' in proof
elif a.projection=='clone-persistent':
 run('canary',j.with_name('javap'),'-p','-classpath',named,'net.minecraft.nbt.CompoundTag')
 proof=(r/'canary.raw').read_text()
 assert 'int getInt(java.lang.String);' in proof and 'void putInt(java.lang.String, int);' in proof
elif a.projection=='effect-added':
 run('canary',j.with_name('javap'),'-p','-classpath',named,'net.minecraft.world.effect.MobEffectInstance')
 proof=(r/'canary.raw').read_text()
 assert 'int getDuration();' in proof and 'int getAmplifier();' in proof
else:
 run('canary',j.with_name('javap'),'-p','-classpath',named,'net.minecraft.network.syncher.EntityDataSerializer')
 proof=(r/'canary.raw').read_text()
 assert 'void write(net.minecraft.network.FriendlyByteBuf, T);' in proof and 'T read(net.minecraft.network.FriendlyByteBuf);' in proof and 'T copy(T);' in proof
manifest={k:[str(p),sha(p)] for k,(p,*_) in cans.items()}
receipt={'route':a.side,'scope':'server-only attribution ABI; no full client ABI, no source remap of installed runtime; not previous named profile',
 'inputs':manifest,'unixArgs':[str(args),sha(args)],'classOverlap':collision,'classes':indexed,
 'launchClasspath':[(str(x),sha(x)) for x in picked],
 'namedJar':sha(named),'mapping':sha(r/'srg-to-official.tsrg'),'classesCount':len(indexed)}
(r/'sdk-receipt.json.gz').write_bytes(__import__('gzip').compress(json.dumps(receipt,sort_keys=True,separators=(',',':')).encode(),mtime=0))
with (r/'raw-verified-attribution-classpath.tsv').open('x') as f:
 for p in dict.fromkeys(x.resolve(strict=True) for x in [named,*picked]):print(sha(p),str(p),sep='\t',file=f)
print('SCOPED_NAMED_SERVER_SDK_EXIT0',a.side,sha(named),sha(r/'srg-to-official.tsrg'),sha(r/'sdk-receipt.json.gz'),len(indexed))
for tmp in ('overlay-srg.jar','named-raw.jar'):
 (r/tmp).unlink()

