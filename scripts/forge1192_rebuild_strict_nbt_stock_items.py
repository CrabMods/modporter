#!/usr/bin/env python3
"""Rebuild a reviewed Forge 40.3.10 named stock item class from the official installed dedicated SDK.
These new named SDKs do not reproduce, replace, or claim existing backend artifact pins."""
import hashlib,json,os,re,shutil,subprocess,sys,zipfile
from pathlib import Path
if len(sys.argv) not in (6,7):
    raise SystemExit("usage: <new output dir> <official Forge 40.3.10 server root> <jdk17 java> <ForgeAutoRenamingTool-fatjar> <srgutils-jar> [Items|ItemStack]")
r,installed,j,fart,util=(Path(arg).resolve() for arg in sys.argv[1:6])
owner = sys.argv[6] if len(sys.argv)==7 else 'Items'
roles = {'Items': ('stock-items-named-server-compile.jar','3b569a197857bccfca94bd130905ff3970a526de2004e0261540c1eb44f7d3bb'),
         'ItemStack': ('stock-stack-named-server-compile.jar','96958045ff3f181966bd9d41789fe8e3ddc92ffe259e3fa09cc338d2c9bfdf42')}
if owner not in roles:raise SystemExit('Unsupported stock class projection')
output_name,expected=roles[owner]
assert r.parent.is_dir() and not r.exists() and shutil.disk_usage(r.parent).free>=12_000_000
old=True
libs=installed/'libraries'
v,mcp=('1.18.2-40.3.10','1.18.2-20220404.173914')
game=libs/'net/minecraft/server'/mcp
forge=libs/'net/minecraftforge/forge'/v
tsrg=libs/'de/oceanlabs/mcp/mcp_config'/mcp/f'mcp_config-{mcp}-mappings-merged.txt'
moj=game/f'server-{mcp}-mappings.txt'
patch=forge/f'forge-{v}-server.jar'
universal=forge/f'forge-{v}-universal.jar'
srg=game/f'server-{mcp}-srg.jar'
args=forge/'unix_args.txt'
def sha(p):
 with p.open('rb') as x:return hashlib.file_digest(x,'sha256').hexdigest()
def bsha(x):return hashlib.sha256(x).hexdigest()
cans={
 'patch':(patch,'92de04b82205209189d6e501516d0cb1ec72a97e9779a4f11d058940de04c3c1','6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2'),
 'universal':(universal,'8a355283d1b35c994a2176ffef03e8b59ec9be3bfeb641ee31fcede17e249f17','a414bf748159d4793cfc7f4bc7f7f1458024f65ca84236dc9e7d43a289251f75'),
 'srg':(srg,'483126784d3736fc9863135f9409b5497b3a5c89f73f590a82875202bc148d29','18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a'),
 'merged':(tsrg,'343c93e401a05b40f07b72586fe858605f6463ab6e2c9ac8d7ef571164704cbf','0f118fa240b8e17d7f7756a8d4faad3d8f547133ac115e2d730db770b65df684'),
 'official':(moj,'2a674d9721824beb424337dab39a2ec3553babf0fa4c75fde66706c73c17539a','e3e93dac4d886924ff3b81ce5d210925b9e4112776fdef4d0e6d5fefb062a879'),
 'fart':(fart,*['c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679']*2),
 'srgutil':(util,*['f10b366cdc4df20de8a50511f49fded5ea0fe8f7a476ff984a12f65a1602533e']*2)}
for key,(p,h1,h2) in cans.items():assert p.is_file() and sha(p)==(h1 if old else h2),key
assert sha(args)==('a5c285aafec0ea10370a87813ad839c24f41949f8cffa86f736cf7d779589592' if old else '6eba42de11a8eb4050c8c2997f0f870d6a7491e7fd0b165f0ec5017902b49853')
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
surface={'net/minecraft/world/item/'+owner+'.class'}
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
with zipfile.ZipFile(r/'named-raw.jar') as raw,zipfile.ZipFile(r/output_name,'x') as out:
 names=zipclasses(raw)
 assert set(names)==set(reverse),(len(names),len(reverse),list(sorted(set(names)^set(reverse)))[:12])
 for n in names:
  data=raw.read(n)
  indexed[reverse[n]].update({'namedPath':n,'named':bsha(data)})
  writezip(out,n,data)
named=r/output_name
with zipfile.ZipFile(named) as z:assert z.testzip() is None
run('canary',j.with_name('javap'),'-p','-classpath',named,
      'net.minecraft.world.item.'+owner)
proof=(r/'canary.raw').read_text()
if owner=='Items':
 assert 'DIAMOND_SWORD;' in proof and 'IRON_SWORD;' in proof and 'POTION;' in proof
else:
 assert 'setDamageValue(int);' in proof and 'getOrCreateTag();' in proof and 'setTag(net.minecraft.nbt.CompoundTag);' in proof
if old:
 run('old_name',j.with_name('javap'),'-p','-classpath',os.pathsep.join(map(str,[named,*picked])),'net.minecraftforge.registries.ForgeRegistryEntry')
 assert 'getRegistryName();' in (r/'old_name.raw').read_text()
manifest={k:[str(p),sha(p)] for k,(p,*_) in cans.items()}
receipt={'route':'old','scope':'server-only attribution ABI; no full client ABI, no source remap of installed runtime; not previous named profile',
 'inputs':manifest,'unixArgs':[str(args),sha(args)],'classOverlap':collision,'classes':indexed,
 'launchClasspath':[(str(x),sha(x)) for x in picked],
 'namedJar':sha(named),'mapping':sha(r/'srg-to-official.tsrg'),'classesCount':len(indexed)}
(r/'sdk-receipt.json.gz').write_bytes(__import__('gzip').compress(json.dumps(receipt,sort_keys=True,separators=(',',':')).encode(),mtime=0))
with (r/'raw-verified-attribution-classpath.tsv').open('x') as f:
 for p in [named,*picked]:print(sha(p),str(p),sep='\t',file=f)
assert sha(named)==expected
print('SCOPED_NAMED_SERVER_SDK_EXIT0','old',sha(named),sha(r/'srg-to-official.tsrg'),sha(r/'sdk-receipt.json.gz'),len(indexed))
for tmp in ('overlay-srg.jar','named-raw.jar'):
 (r/tmp).unlink()
