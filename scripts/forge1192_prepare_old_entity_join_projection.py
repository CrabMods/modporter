#!/usr/bin/env python3
"""Derive named Level/Entity source declarations only; no patching or full-client SDK claim."""
import hashlib,json,os,subprocess,sys,zipfile
from pathlib import Path
import argparse
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument("--base-classpath",required=True,type=Path,
    help="Ordered UTF-8 SHA256<TAB>absolute JAR paths; first two are publisher patched 40.1 client and vanilla SRG.")
parser.add_argument("--base-classpath-sha256",required=True)
parser.add_argument("--srg-to-official",required=True,type=Path)
parser.add_argument("--java",required=True,type=Path)
parser.add_argument("--fart",required=True,type=Path)
parser.add_argument("--output",required=True,type=Path)
args=parser.parse_args()
mf,mp,java,fart,out=[p.resolve() for p in (args.base_classpath,args.srg_to_official,args.java,args.fart,args.output)]
if out.exists() or not out.parent.is_dir():
    parser.error("Output must be a fresh directory below an existing directory")
def sha(p):
    with p.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
assert mf.stat().st_size <= 65_536 and sha(mf)==args.base_classpath_sha256
assert sha(mp)=='c78cd6741a79f735d8686fb5f3a96143058eb575425b3be37c2e4322de775fd0'
assert sha(fart)=='c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679'
operands=[(h,Path(p)) for h,p in (l.split('\t',1) for l in mf.read_text().splitlines())]
assert all(p.resolve()==p and sha(p)==h for h,p in operands)
patch,vanilla=(p for _,p in operands[:2])
assert operands[0][0]=='f77beb3e2c3115c233991d8318bb5defdc2aa113c116e6794d995b3d0fa6151c'
assert operands[1][0]=='1203e857332e8d8655beb956dfc62e7fb527ca5419904e48185cc4c5bb0ccd62'
out.mkdir(mode=0o700)
def run(label,*args):
    with (out/(label+'.raw')).open('xb') as log:
        p=subprocess.run(list(map(str,args)),cwd=out,stdout=log,stderr=subprocess.STDOUT,timeout=140)
    assert p.returncode==0,(label,p.returncode)
def put(z,n,b):
    f=zipfile.ZipInfo(n,(1980,1,1,0,0,0));f.compress_type=zipfile.ZIP_DEFLATED;z.writestr(f,b)
original=out/'srg-projection.jar'
renamed=out/'renamed.jar'
sdk=out/'old-entity-join-named-source-owners.jar'
entries=sorted('net/minecraft/world/entity/Entity.class net/minecraft/world/level/Level.class'.split())
memo={}
with zipfile.ZipFile(patch) as p,zipfile.ZipFile(vanilla) as v,zipfile.ZipFile(original,'x') as z:
    for name in entries:
        assert p.namelist().count(name)<=1 and v.namelist().count(name)<=1
        jar=p if name in p.namelist() else v
        data=jar.read(name);put(z,name,data)
        memo[name]={'original':str(patch if jar==p else vanilla),'originalClassSha256':hashlib.sha256(data).hexdigest()}
rest=[p for _,p in operands]
run('projection',java,'-Xmx500m','-XX:+UseSerialGC','-XX:ActiveProcessorCount=2',
    '-jar',fart,'--input',original,'--output',renamed,'--map',mp,'--threads','1',
    *[v for p in rest for v in ('--lib',p)])
with zipfile.ZipFile(renamed) as i,zipfile.ZipFile(sdk,'x') as z:
    assert sorted(x for x in i.namelist() if x.endswith('.class'))==entries
    for name in entries:
        b=i.read(name);put(z,name,b);memo[name]['namedClassSha256']=hashlib.sha256(b).hexdigest()
run('canary',java.with_name('javap'),'-p','-classpath',os.pathsep.join(map(str,[sdk,*rest])),
    'net.minecraft.world.level.Level','net.minecraft.world.entity.Entity','net.minecraftforge.event.entity.EntityJoinWorldEvent')
text=(out/'canary.raw').read_text()
for token in ('boolean isClientSide()', 'java.util.UUID getUUID()', 'net.minecraft.world.level.Level getWorld()'):
    assert token in text,token
assert sha(sdk)=='e457e82aa18e5800dc98456fc0cc63f964ff0f4ce7068ad36c74943ab6a977d5'
manifest=out/'old-entity-join-classpath.tsv'
manifest.write_text(sha(sdk)+'\t'+str(sdk)+'\n'+''.join(h+'\t'+str(p)+'\n' for h,p in operands))
(out/'receipt.json').write_text(json.dumps({'projectionSha256':sha(sdk),'fullMapSha256':sha(mp),
    'verifiedSourceManifestSha256':sha(mf),'derivedClasspathManifestSha256':sha(manifest),'classes':memo},indent=2))
print('TRUE_40_1_ENTITY_JOIN_NAMED_LEVEL_ENTITY_PROJECTION',sha(sdk),sha(manifest),out)
original.unlink()
renamed.unlink()
