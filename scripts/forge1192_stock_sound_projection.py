#!/usr/bin/env python3
"""Generate deterministic server-only compile SDKs from actual installed official runtime.
These new named SDKs do not reproduce, replace, or claim existing backend artifact pins."""
import argparse
import gzip
import hashlib
import json
import os
import shutil
import subprocess
import zipfile
from pathlib import Path

if not __debug__:
    raise SystemExit("Do not run this producer with Python optimization; checks are mandatory.")

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--role", choices=("old", "target"), required=True)
parser.add_argument("--forge-install", type=Path, required=True, help="Official Linux Forge server install root")
parser.add_argument("--java", type=Path, required=True, help="JDK 17 bin/java")
parser.add_argument("--fart", type=Path, required=True, help="ForgeAutoRenamingTool 0.1.22 all JAR")
parser.add_argument("--srgutils", type=Path, required=True, help="SRGUtils 0.6.2 JAR")
parser.add_argument("--out", type=Path, required=True, help="New private directory (parent must exist)")
config = parser.parse_args()
old = config.role == "old"
requested = config.out.absolute()
if requested.exists() or requested.is_symlink():
    parser.error("--out must be a fresh directory")
r = requested.parent.resolve(strict=True) / requested.name
if shutil.disk_usage(r.parent).free < 12_000_000:
    parser.error("need at least 12 MB of ordinary free space in --out's parent")
installed = config.forge_install.resolve(strict=True)
libs=installed/'libraries'
v,mcp=('1.18.2-40.1.0','1.18.2-20220404.173914') if old else ('1.19.2-43.5.0','1.19.2-20220805.130853')
game=libs/'net/minecraft/server'/mcp
forge=libs/'net/minecraftforge/forge'/v
tsrg=libs/'de/oceanlabs/mcp/mcp_config'/mcp/f'mcp_config-{mcp}-mappings-merged.txt'
moj=game/f'server-{mcp}-mappings.txt'
patch=forge/f'forge-{v}-server.jar'
universal=forge/f'forge-{v}-universal.jar'
srg=game/f'server-{mcp}-srg.jar'
args=forge/'unix_args.txt'
fart=config.fart.resolve(strict=True)
util=config.srgutils.resolve(strict=True)
j=config.java.resolve(strict=True)
if not j.with_name("javap").is_file():
    parser.error("--java must be from a JDK, not a JRE")
def sha(p):
 with p.open('rb') as x:return hashlib.file_digest(x,'sha256').hexdigest()
def bsha(x):return hashlib.sha256(x).hexdigest()
cans={
 'patch':(patch,'fa72f90519ebefdce203837301e71c2f4401a740fc0d1425ba7fafb458256180','6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2'),
 'universal':(universal,'05ec49ef13ee7f586886b7a6af5496ab5c6482d37176773b2ecc37eb51ec454c','a414bf748159d4793cfc7f4bc7f7f1458024f65ca84236dc9e7d43a289251f75'),
 'srg':(srg,'21e577a279080a511f8349e9293b05ddcbbf4c06c0d4392f313c0404ff5a67be','18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a'),
 'merged':(tsrg,'343c93e401a05b40f07b72586fe858605f6463ab6e2c9ac8d7ef571164704cbf','0f118fa240b8e17d7f7756a8d4faad3d8f547133ac115e2d730db770b65df684'),
 'official':(moj,'2a674d9721824beb424337dab39a2ec3553babf0fa4c75fde66706c73c17539a','e3e93dac4d886924ff3b81ce5d210925b9e4112776fdef4d0e6d5fefb062a879'),
 'fart':(fart,*['c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679']*2),
 'srgutil':(util,*['f10b366cdc4df20de8a50511f49fded5ea0fe8f7a476ff984a12f65a1602533e']*2)}
for key,(p,h1,h2) in cans.items():assert p.is_file() and sha(p)==(h1 if old else h2),key
assert sha(args)==('4f95c1bca23ece9f0e3cae5b5cd797c70c1deb2f1799eeccc9fa6293920a0e07' if old else '6eba42de11a8eb4050c8c2997f0f870d6a7491e7fd0b165f0ec5017902b49853')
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
 'net/minecraft/sounds/SoundEvent.class',
 'net/minecraft/sounds/SoundEvents.class',
 'net/minecraft/resources/ResourceLocation.class',
}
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
picked=list(dict.fromkeys(p.resolve(strict=True) for p in [patch,srg,universal,*picked]))
assert len(picked)>25 and all(p.is_file() for p in picked)
assert all(not any(c in str(p) for c in '\t\r\n') for p in [r,*picked])
run('rename',*jvm,'-jar',fart,'--input',r/'overlay-srg.jar','--output',r/'named-raw.jar',
 '--map',r/'srg-to-official.tsrg','--threads','1',*[a for x in picked for a in ('--lib',str(x))])
assert sha(r/'srg-to-official.tsrg')==('57e4a92e8230e201ab842e21c37e2359fefd38144fb13387c9875f6a274a4864' if old else
                                     '4b72682ab9e3b4e1caecdfb1805804cf746579192bae91a82f35ac8e21c8ed51'), 'Unexpected mapping bytes'
classmap={}
for line in (r/'srg-to-official.tsrg').read_text().splitlines()[1:]:
 if line and not line.startswith('\t'):
  k,v_=line.split()[:2];classmap[k+'.class']=v_+'.class'
reverse={}
for name in indexed:
 new=classmap.get(name,name)
 assert new not in reverse,(name,reverse.get(new))
 reverse[new]=name
with zipfile.ZipFile(r/'named-raw.jar') as raw,zipfile.ZipFile(r/'sound-named-server-compile.jar','x') as out:
 names=zipclasses(raw)
 assert set(names)==set(reverse),(len(names),len(reverse),list(sorted(set(names)^set(reverse)))[:12])
 for n in names:
  data=raw.read(n)
  indexed[reverse[n]].update({'namedPath':n,'named':bsha(data)})
  writezip(out,n,data)
named=r/'sound-named-server-compile.jar'
assert sha(named)==('0a64678cd620f5c1811beca6c107861af669c7d39622f38858869f5f070fd5b6' if old else
                   'a07c72fb76372d521054de2ef8a03b9fa99a794c26590d3d8e9338ba7f7b1328'), 'Unexpected projection bytes'
with zipfile.ZipFile(named) as z:assert z.testzip() is None
run('canary',j.with_name('javap'),'-p','-classpath',named,
      'net.minecraft.sounds.SoundEvent','net.minecraft.sounds.SoundEvents','net.minecraft.resources.ResourceLocation')
proof=(r/'canary.raw').read_text()
assert 'getLocation();' in proof and 'EVOKER_PREPARE_WOLOLO;' in proof and 'toString();' in proof
if old:
 run('old_name',j.with_name('javap'),'-p','-classpath',os.pathsep.join(map(str,[named,*picked])),'net.minecraftforge.registries.ForgeRegistryEntry')
 assert 'getRegistryName();' in (r/'old_name.raw').read_text()
manifest={k:[str(p),sha(p)] for k,(p,*_) in cans.items()}
receipt={'route':config.role,'scope':'server-only attribution ABI; no full client ABI, no source remap of installed runtime; not previous named profile',
 'inputs':manifest,'unixArgs':[str(args),sha(args)],'classOverlap':collision,'classes':indexed,
 'launchClasspath':[(str(x),sha(x)) for x in picked],
 'namedJar':sha(named),'mapping':sha(r/'srg-to-official.tsrg'),'classesCount':len(indexed)}
(r/'sdk-receipt.json.gz').write_bytes(gzip.compress(json.dumps(receipt,sort_keys=True,separators=(',',':')).encode(),mtime=0))
with (r/'raw-verified-attribution-classpath.tsv').open('x') as f:
 for p in [named,*picked]:print(sha(p),str(p),sep='\t',file=f)
print('SCOPED_NAMED_SERVER_SDK_EXIT0',config.role,sha(named),sha(r/'srg-to-official.tsrg'),sha(r/'sdk-receipt.json.gz'),len(indexed))
for tmp in ('overlay-srg.jar','named-raw.jar'):
 (r/tmp).unlink()
