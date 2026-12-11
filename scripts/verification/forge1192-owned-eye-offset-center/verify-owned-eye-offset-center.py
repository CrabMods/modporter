import hashlib,json,os,shutil,subprocess,sys
from pathlib import Path
if len(sys.argv)!=6:
 raise SystemExit('usage: verify-owned-eye-offset-center.py JAVA MODPORTER_CLASSPATH MODERN_TSV TARGET_TSV FRESH_OUTPUT')
java,cp,modern,target,out=sys.argv[1:]
modern,target,out=map(lambda x:Path(x).resolve(),(modern,target,out))
out.mkdir(mode=0o700)
BASE={'gradle.properties': 'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n', 'build.gradle': 'plugins {\n    id \'net.minecraftforge.gradle\' version \'[6.0,6.2)\'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"\n}\n', 'gradle/wrapper/gradle-wrapper.properties': 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
# No original author code or asset is used as the portable replay fixture.
R='net.minecraft.core.Registry'; B='net.minecraft.core.registries.BuiltInRegistries'
RULE='forge1192-reviewed-owned-eye-offset-center'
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
 rel=Path('src/main/java/seed/PositionPath.java')
 for p,s in BASE.items():put(src/p,s.replace(r'${','${'))
 original='package seed;\npublic abstract class PositionPath extends net.minecraft.world.entity.Entity {\n    protected PositionPath(net.minecraft.world.entity.EntityType<?> t, net.minecraft.world.level.Level l) {super(t,l);}\n    private net.minecraft.world.phys.Vec3 placeUpper(net.minecraft.core.Vec3i neighbors) {\n        net.minecraft.core.BlockPos base = net.minecraft.core.BlockPos.containing(this.getEyePosition()).offset(neighbors);\n        return base.getCenter();\n    }\n}\n'

 if label=='import':
  original=original.replace("package seed;","package seed; import net.minecraft.core.BlockPos;").replace("net.minecraft.core.BlockPos base","BlockPos base").replace("net.minecraft.core.BlockPos.containing","BlockPos.containing")
 if label=='foreign':
  original=original.replace('this.getEyePosition()', 'this.getEyePosition(0.5f)')
 if label=='unicode':
  original=original.replace('return base.getCenter();',r'int \u0024modporter$eyeOnce=1; return base.getCenter();')
 if label=='conflict':
  original=original.replace('return base.getCenter();','int $modporter$eyeOnce=1; return base.getCenter();')
 start='BlockPos base'
 i=original.index(start)
 if original[i-len('net.minecraft.core.'):i]=='net.minecraft.core.': i-=len('net.minecraft.core.')
 target_text=original[:i]+'final net.minecraft.world.phys.Vec3 $modporter$eyeOnce = this.getEyePosition(); '+original[i:]
 target_text=target_text.replace('net.minecraft.core.BlockPos.containing(this.getEyePosition())','new net.minecraft.core.BlockPos($modporter$eyeOnce)').replace('BlockPos.containing(this.getEyePosition())','new net.minecraft.core.BlockPos($modporter$eyeOnce)')
 target_text=target_text.replace("base.getCenter()","net.minecraft.world.phys.Vec3.atCenterOf(base)")
 if label=='drift':target_text=target_text.replace("atCenterOf(base)","atCenterOf(null)")
 put(src/rel,original); shutil.copytree(src,stage);put(stage/rel,target_text)
 if label=='shadow':
  bl='package net.minecraft.core; public class BlockPos { public static BlockPos containing(Position p){return null;} public BlockPos offset(Vec3i offset){return this;} public net.minecraft.world.phys.Vec3 getCenter(){return null;} }'
  u='src/main/java/net/minecraft/core/BlockPos.java'
  put(src/u,bl);put(stage/u,bl)
 old=graph(src);staged=graph(stage)
 m=out/(label+'.tsv'); m.write_text('\n'.join(['profile\tPUBLISHER_1201_TO_FORGE_435_OWNED_EYE_OFFSET_CENTER',*['file\t'+v+'\t'+k for k,v in sorted(old.items())],
    'staged\t'+str(stage),'modern-classpath\t'+str(modern),'target-classpath\t'+str(target)])+'\n')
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
 neg={'foreign':'Expected one owned final-native-eye/offset center lineage','shadow':'unproved binary source member','conflict':'unused local name','unicode':'without Unicode escapes','drift':'scope bytes differ'}
 if label in neg:
  assert run.returncode==1 and neg[label].encode() in raw and not dest.exists(),(label,run.returncode,raw.decode())
 else:
  assert run.returncode==0 and report.exists(),(label,run.returncode,raw.decode())
  xs=list(walk(json.loads(report.read_bytes())))
  if label in ('port','import'):
   assert (dest/rel).read_text()==target_text and 'forge_version=43.5.0' in (dest/'gradle.properties').read_text(),label
  else:assert not dest.exists()
  assert bool(xs)==(label!='default'),(label,xs)
 print(label,run.returncode,sha(raw),dest.exists(),flush=True)
for label in ('port','import','analyze','dry','foreign','shadow','conflict','unicode','drift','default'):one(label)
