import hashlib,json,os,shutil,subprocess,sys
from pathlib import Path
if len(sys.argv)<6:
 raise SystemExit('usage: verify-entity-ground-accessor.py JAVA MODPORTER_CLASSPATH MODERN_TSV TARGET_TSV FRESH_OUTPUT [CASE ...]')
java,cp,modern,target,out=sys.argv[1:6]
modern,target,out=map(lambda x:Path(x).resolve(),(modern,target,out))
out.mkdir(mode=0o700)
BASE={'gradle.properties': 'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n', 'build.gradle': 'plugins {\n    id \'net.minecraftforge.gradle\' version \'[6.0,6.2)\'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"\n}\n', 'gradle/wrapper/gradle-wrapper.properties': 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
# No original author code or asset is used as the portable replay fixture.
RULE='forge1192-reviewed-entity-ground-accessor'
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
 rel=Path('src/main/java/seed/Ground.java')
 for p,s in BASE.items():put(src/p,s)
 original='package seed;\nimport net.minecraft.world.entity.Entity;\npublic final class Ground {\n    static boolean jump(Entity actor, boolean ready) {return ready && actor.onGround();}\n    static boolean reset(Entity actor) {return !actor.onGround();}\n}\n'
 if label=='field':
  original='package seed;\nimport net.minecraft.world.entity.Entity;\npublic final class Ground {\n  private final Entity actor;\n  public Ground(Entity actor){this.actor=actor;}\n  boolean landing(boolean wasFalling) {return wasFalling && this.actor.onGround();}\n}\n'
 if label=='dynamic': original=original.replace('actor.onGround()', 'java.util.Objects.requireNonNull(actor).onGround()')
 if label=='own-method': original=original.replace('public final class Ground {','public final class Ground { public boolean isOnGround(){return false;}')
 if label=='reference': original=original.replace('public final class Ground {','public final class Ground { java.util.function.Predicate<Entity> p=Entity::onGround;')
 if label=='implicit': original=original.replace('actor.onGround()', 'onGround()')
 if label=='overload': original=original.replace('actor.onGround()', 'actor.onGround(2)')
 if label=='unicode': original=original.replace('class Ground',r'class Gro\u0075nd')
 target_text=original.replace('.onGround(','.isOnGround(')
 if label=='implicit':target_text=target_text.replace(' onGround()', ' isOnGround()').replace('!onGround()', '!isOnGround()').replace('&& onGround()', '&& isOnGround()')
 if label=='drift':target_text=target_text.replace('ready &&','!ready &&')
 put(src/rel,original); shutil.copytree(src,stage);put(stage/rel,target_text)
 if label=='shadow':
  x='package net.minecraft.world.entity; public class Entity {public boolean onGround(){return false;} public boolean isOnGround(){return true;}}'
  u='src/main/java/net/minecraft/world/entity/Entity.java'
  put(src/u,x);put(stage/u,x)
 if label=='other':
  x='package seed; class Other {boolean read(net.minecraft.world.entity.Entity entity){return entity.onGround();}}'
  u='src/main/java/seed/Other.java'
  put(src/u,x);put(stage/u,x)
 old=graph(src);staged=graph(stage)
 m=out/(label+'.tsv'); m.write_text('\n'.join(['profile\tPUBLISHER_1201_TO_FORGE_435_ENTITY_GROUND_ACCESSOR',*['file\t'+v+'\t'+k for k,v in sorted(old.items())],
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
 neg={'sdk':'Wrong verified native entity ground accessor SDK','dynamic':'Unsupported ground accessor receiver or overload','implicit':'requires an explicit receiver',
      'own-method':'Authored ground accessor declaration','reference':'Ground accessor method reference',
      'overload':'Unsupported ground accessor receiver or overload','shadow':'Authored ground accessor declaration',
      'other':'Unselected original ground accessor call','unicode':'without Unicode escapes','drift':'scope bytes differ'}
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
cases=('port','field','analyze','dry','dynamic','implicit','own-method','reference','overload','shadow','other','unicode','drift','sdk','default')
selected=sys.argv[6:] or cases
assert len(set(selected))==len(selected) and set(selected)<=set(cases)
for label in selected:one(label)
