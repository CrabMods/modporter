import hashlib,json,os,shutil,subprocess,sys
from pathlib import Path
if len(sys.argv)<6:
 raise SystemExit('usage: verify-primitive-block-coordinates.py JAVA MODPORTER_CLASSPATH MODERN_TSV TARGET_TSV FRESH_OUTPUT [CASE ...]')
java,cp,modern,target,out=sys.argv[1:6]
modern,target,out=map(lambda x:Path(x).resolve(),(modern,target,out))
out.mkdir(mode=0o700)
BASE={'gradle.properties': 'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n', 'build.gradle': 'plugins {\n    id \'net.minecraftforge.gradle\' version \'[6.0,6.2)\'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"\n}\n', 'gradle/wrapper/gradle-wrapper.properties': 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
# No original author code or asset is used as the portable replay fixture.
RULE='forge1192-reviewed-primitive-block-coordinates'
def sha(data):return hashlib.sha256(data).hexdigest()
def graph(p):return {x.relative_to(p).as_posix():sha(x.read_bytes()) for x in p.rglob('*') if x.is_file()}
def walk(x):
 if isinstance(x,dict):
  if x.get('ruleId')==RULE: yield x
  for v in x.values():yield from walk(v)
 if isinstance(x,list):
  for v in x:yield from walk(v)
def put(p,data):
 p.parent.mkdir(parents=True,exist_ok=True);p.write_text(data)
def one(label):
 src=out/(label+'-source'); stage=out/(label+'-staged'); dest=out/(label+'-port')
 rel=Path('src/main/java/seed/CoordinateConsumer.java')
 for p,s in BASE.items():put(src/p,s)
 original='package seed;\nimport net.minecraft.core.BlockPos;\npublic final class CoordinateConsumer {\n    public static BlockPos project(double sample) {\n        double x=sample; double y=-0.1; double z=2.9;\n        return BlockPos.containing(x, y, z);\n    }\n}\n'
 if label=='field':
  original='package seed;\nimport net.minecraft.core.BlockPos;\npublic final class CoordinateConsumer {\n  public static BlockPos loop(int depth) {\n    for(int x=0;x<depth;x++) for(int y=0;y<depth;y++) for(int z=0;z<depth;z++) {\n      if(x+y+z>3) return BlockPos.containing(x, y, z);\n    }\n    return null;\n  }\n}\n'
 if label=='literals':original=original.replace('containing(x, y, z)', "containing(-2, 3, 'A')")
 if label=='mixed':original=original.replace('double x=sample; double y=-0.1; double z=2.9;', 'int x=(int)sample; long y=2147483648L; float z=-0.1f;')
 if label=='dynamic':original=original.replace('containing(x, y, z)','containing(Math.ceil(x), y, z)')
 if label=='boxed':original=original.replace('double x=sample','Double x=sample')
 if label=='field-input':original=original.replace('double x=sample; ','').replace('public final class CoordinateConsumer {','public final class CoordinateConsumer { static double x=1;')
 if label=='computed':original=original.replace('containing(x, y, z)','containing(x++, y, z)')
 if label=='lambda':original=original.replace('return BlockPos.containing(x, y, z);','java.util.function.Supplier<BlockPos> fn=()->BlockPos.containing(x, y, z); return fn.get();')
 if label=='unicode':original=original.replace('class CoordinateConsumer',r'class Coordina\u0074eConsumer')
 if label=='reference':original=original.replace('public final class CoordinateConsumer {','public final class CoordinateConsumer { interface Factory{BlockPos run(double a,double b,double c);} Factory read=BlockPos::containing;')
 target_text=original.replace('BlockPos.containing(', 'new net.minecraft.core.BlockPos(')
 if label=='field':target_text=target_text.replace('BlockPos(x, y, z)','BlockPos((double) x, y, z)')
 if label=='literals':target_text=target_text.replace('BlockPos(-2, 3', 'BlockPos((double) -2, 3')
 if label=='drift':target_text=target_text.replace('BlockPos(x, y, z)','BlockPos(z, y, x)')
 if label=='shadow':
  original=original.replace('import net.minecraft.core.BlockPos;','').replace('static BlockPos project','static net.minecraft.core.BlockPos project').replace('public final class CoordinateConsumer {','public final class CoordinateConsumer { static class BlockPos{ static net.minecraft.core.BlockPos containing(double x,double y,double z){return null;} }')
  target_text=original.replace('BlockPos.containing(x, y, z)','new net.minecraft.core.BlockPos(x, y, z)')
 put(src/rel,original); shutil.copytree(src,stage);put(stage/rel,target_text)
 if label=='other':
  x='package seed; class Other {net.minecraft.core.BlockPos read(double a,double b,double c){return net.minecraft.core.BlockPos.containing(a,b,c);}}'
  u='src/main/java/seed/Other.java'
  put(src/u,x);put(stage/u,x)
 old=graph(src);staged=graph(stage)
 m=out/(label+'.tsv'); m.write_text('\n'.join(['profile\tPUBLISHER_1201_TO_FORGE_435_PRIMITIVE_BLOCK_COORDINATES',*['file\t'+v+'\t'+k for k,v in sorted(old.items())],
    'staged\t'+str(stage),'modern-classpath\t'+str(target if label=='sdk' else modern),'target-classpath\t'+str(target)])+'\n')
 report=out/(label+'.json')
 mode='analyze' if label in ('analyze','default') else 'port'
 command=[java,'-XX:+PerfDisableSharedMem','-Djava.io.tmpdir='+str(out),'-Xmx450m','-cp',cp,'com.modporter.cli.MainKt',mode,
   '--src',str(src),'--from','forge@1.20.1','--to','forge@1.19.2','--experimental','--rule-report',str(report)]
 if mode=='port':command+=['--out',str(dest),'--offline','--no-resolve-deps']
 if label!='default':command+=['--route-rule-inputs',str(m)]
 if label=='dry':command+=['--dry-run']
 run=subprocess.run(command,capture_output=True,timeout=135)
 raw=run.stdout+run.stderr;(out/(label+'.raw')).write_bytes(raw)
 assert graph(src)==old and graph(stage)==staged,(label,'inputs mutated')
 neg={'sdk':'Wrong verified native primitive BlockPos coordinates SDK','dynamic':'refuses computed, boxed, or effectful arguments',
       'boxed':'needs three primitive passive arguments','field-input':'not a verified local primitive',
       'computed':'refuses computed, boxed, or effectful arguments','lambda':'crosses a deferred or local type boundary',
       'reference':'Coordinate factory method reference','shadow':'unproved binary source member',
       'other':'Unselected primitive coordinate factory','unicode':'without Unicode escapes','drift':'scope bytes differ'}
 if label in neg:
  assert run.returncode==1 and neg[label].encode() in raw and not dest.exists(),(label,run.returncode,raw.decode())
 else:
  assert run.returncode==0 and report.exists(),(label,run.returncode,raw.decode())
  xs=list(walk(json.loads(report.read_bytes())))
  if label in ('port','field','literals','mixed'):
   assert (dest/rel).read_text()==target_text and 'forge_version=43.5.0' in (dest/'gradle.properties').read_text(),label
  else:assert not dest.exists()
  assert bool(xs)==(label!='default'),(label,xs)
 print(label,run.returncode,sha(raw),dest.exists(),flush=True)
cases=('port','field','literals','mixed','analyze','dry','dynamic','boxed','field-input','computed','lambda','reference','shadow','other','unicode','drift','sdk','default')
selected=sys.argv[6:] or cases
assert len(set(selected))==len(selected) and set(selected)<=set(cases)
for label in selected:one(label)
