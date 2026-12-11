import hashlib,json,os,shutil,subprocess,sys
from pathlib import Path
if len(sys.argv)<6:
 raise SystemExit('usage: verify-guarded-block-position.py JAVA MODPORTER_CLASSPATH MODERN_TSV TARGET_TSV FRESH_OUTPUT [CASE ...]')
java,cp,modern,target,out=sys.argv[1:6]
modern,target,out=map(lambda x:Path(x).resolve(),(modern,target,out))
out.mkdir(mode=0o700)
BASE={'gradle.properties': 'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n', 'build.gradle': 'plugins {\n    id \'net.minecraftforge.gradle\' version \'[6.0,6.2)\'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"\n}\n', 'gradle/wrapper/gradle-wrapper.properties': 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
# No original author code or asset is used as the portable replay fixture.
RULE='forge1192-reviewed-guarded-block-position'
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
 rel=Path('src/main/java/seed/PositionConsumer.java')
 for p,s in BASE.items():put(src/p,s)
 original='package seed;\nimport net.minecraft.core.BlockPos;\nimport net.minecraft.core.Position;\npublic final class PositionConsumer {\n    public static BlockPos project(Position point, boolean enabled) {\n        if (point!=null) return BlockPos.containing(point);\n        return null;\n    }\n}\n'
 if label=='field':
  original='package seed;\nimport net.minecraft.core.BlockPos;\nimport net.minecraft.world.phys.Vec3;\npublic final class PositionConsumer {\n  public static BlockPos convert(Vec3 from, boolean ready) {\n    Vec3 p = from;\n    if (p != null && ready) return BlockPos.containing(p);\n    return null;\n  }\n}\n'
 if label=='dynamic':original=original.replace('containing(point)','containing((point))')
 if label=='unguarded':original=original.replace('if (point!=null)','if (enabled)')
 if label=='field-input':original=original.replace('Position point, boolean enabled','boolean enabled').replace('public final class PositionConsumer {','public final class PositionConsumer { public static Position point;')
 if label=='foreign':original=original.replace('point!=null','point==null')
 if label=='or':original=original.replace('point!=null','point!=null || enabled')
 if label=='reassign':original=original.replace('if (point!=null) return BlockPos.containing(point);','if (point!=null) {point=null; return BlockPos.containing(point);}')
 if label=='lambda':original=original.replace('if (point!=null) return BlockPos.containing(point);','if (point!=null) {java.util.function.Supplier<BlockPos> fn=()->BlockPos.containing(point); return fn.get();}')
 if label=='reference':original=original.replace('public final class PositionConsumer {','public final class PositionConsumer { java.util.function.Function<Position,BlockPos> f=BlockPos::containing;')
 if label=='unicode':original=original.replace('class PositionConsumer',r'class PositionCons\u0075mer')
 target_text=original.replace('BlockPos.containing((point))','new net.minecraft.core.BlockPos(point)').replace('BlockPos.containing(point)','new net.minecraft.core.BlockPos(point)').replace('BlockPos.containing(p)','new net.minecraft.core.BlockPos((net.minecraft.core.Position) p)')
 if label=='drift':target_text=target_text.replace('point!=null','point==null')
 if label=='shadow':
  original=original.replace('import net.minecraft.core.BlockPos;','').replace('public static BlockPos project','public static net.minecraft.core.BlockPos project').replace('public final class PositionConsumer {','public final class PositionConsumer { static class BlockPos {static net.minecraft.core.BlockPos containing(Position p){return null;}}')
  target_text=original.replace('BlockPos.containing(point)','new net.minecraft.core.BlockPos(point)')
 put(src/rel,original); shutil.copytree(src,stage);put(stage/rel,target_text)
 if label=='other':
  x='package seed; class Other {net.minecraft.core.BlockPos read(net.minecraft.core.Position p){return net.minecraft.core.BlockPos.containing(p);}}'
  u='src/main/java/seed/Other.java'
  put(src/u,x);put(stage/u,x)
 old=graph(src);staged=graph(stage)
 m=out/(label+'.tsv'); m.write_text('\n'.join(['profile\tPUBLISHER_1201_TO_FORGE_435_GUARDED_BLOCK_POSITION',*['file\t'+v+'\t'+k for k,v in sorted(old.items())],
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
 neg={'sdk':'Wrong verified native guarded BlockPos Position factory SDK','dynamic':'needs one local argument',
      'unguarded':'requires a local under an explicit nonnull then-guard','foreign':'requires a local under an explicit nonnull then-guard','or':'requires a local under an explicit nonnull then-guard',
      'reassign':'Position local is unbound, shadowed, or reassigned','field-input':'Position local is unbound, shadowed, or reassigned',
      'reference':'Position factory method reference','shadow':'unproved binary source member','lambda':"escapes the guard's direct execution",
      'other':'Unselected Position factory call','unicode':'without Unicode escapes','drift':'scope bytes differ'}
 if label in neg:
  assert run.returncode==1 and neg[label].encode() in raw and not dest.exists(),(label,run.returncode,raw.decode())
 else:
  assert run.returncode==0 and report.exists(),(label,run.returncode,raw.decode())
  xs=list(walk(json.loads(report.read_bytes())))
  if label in ('port','field'):
   assert (dest/rel).read_text()==target_text and 'forge_version=43.5.0' in (dest/'gradle.properties').read_text(),label
  else:assert not dest.exists()
  assert bool(xs)==(label!='default'),(label,xs)
 print(label,run.returncode,sha(raw),dest.exists(),flush=True)
cases=('port','field','analyze','dry','dynamic','unguarded','field-input','foreign','or','reassign','reference','shadow','lambda','other','unicode','drift','sdk','default')
selected=sys.argv[6:] or cases
assert len(set(selected))==len(selected) and set(selected)<=set(cases)
for label in selected:one(label)
