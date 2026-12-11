import hashlib,json,os,shutil,subprocess,sys
from pathlib import Path
if len(sys.argv)<6:
 raise SystemExit('usage: verify-player-dimension-criterion.py JAVA MODPORTER_CLASSPATH MODERN_TSV TARGET_TSV FRESH_OUTPUT [CASE ...]')
java,cp,modern,target,out=sys.argv[1:6]
modern,target,out=map(lambda x:Path(x).resolve(),(modern,target,out))
out.mkdir(mode=0o700)
BASE={'gradle.properties': 'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n', 'build.gradle': 'plugins {\n    id \'net.minecraftforge.gradle\' version \'[6.0,6.2)\'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"\n}\n', 'gradle/wrapper/gradle-wrapper.properties': 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
# No original author code or asset is used as the portable replay fixture.
RULE='forge1192-reviewed-player-dimension-criterion'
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
 rel=Path('src/main/java/seed/CriterionConsumer.java')
 for p,s in BASE.items():put(src/p,s)
 original='package seed;\nimport net.minecraft.advancements.critereon.PlayerTrigger;\nimport net.minecraft.advancements.critereon.EntityPredicate;\nimport net.minecraft.advancements.critereon.LocationPredicate;\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.resources.ResourceLocation;\nimport net.minecraft.world.level.Level;\npublic final class CriterionConsumer {\n public static PlayerTrigger.TriggerInstance create(ResourceLocation id, ResourceKey<Level> key) {\n    return new PlayerTrigger.TriggerInstance(id, EntityPredicate.wrap(EntityPredicate.Builder.entity().located(LocationPredicate.inDimension(key)).build()));\n }\n}\n'
 if label=='field':
  original=original.replace('import net.minecraft.advancements.critereon.PlayerTrigger;', 'import net.minecraft.advancements.critereon.PlayerTrigger.TriggerInstance;').replace('PlayerTrigger.TriggerInstance create','TriggerInstance create').replace('new PlayerTrigger.TriggerInstance','new TriggerInstance')
 if label=='any':original=original.replace('EntityPredicate.Builder.entity().located(LocationPredicate.inDimension(key)).build()','EntityPredicate.ANY')
 if label=='no-location':original=original.replace('.located(LocationPredicate.inDimension(key))','')
 if label=='computed':original=original.replace('inDimension(key)','inDimension(java.util.Objects.requireNonNull(key))')
 if label=='parent':original=original.replace('new PlayerTrigger.TriggerInstance','new OpenTrigger').replace('public final class CriterionConsumer {','public final class CriterionConsumer { static class OpenTrigger extends PlayerTrigger.TriggerInstance { OpenTrigger(ResourceLocation id,net.minecraft.advancements.critereon.ContextAwarePredicate p){super(id,p);} }')
 if label=='anonymous':original=original.replace('.build()));','.build())) {};')
 if label=='escaped':original=original.replace('return new PlayerTrigger.TriggerInstance(id, EntityPredicate.wrap(', 'var open=EntityPredicate.wrap(').replace('.build()));','.build()); return new PlayerTrigger.TriggerInstance(id, open);')
 if label=='reference':original=original.replace('public final class CriterionConsumer {','public final class CriterionConsumer { java.util.function.Function<EntityPredicate,net.minecraft.advancements.critereon.ContextAwarePredicate> f=EntityPredicate::wrap;')
 if label=='unicode':original=original.replace('class CriterionConsumer',r'class CriterionCons\u0075mer')
 target_text=original.replace('EntityPredicate.wrap(', 'net.minecraft.advancements.critereon.EntityPredicate.Composite.wrap(')
 if label=='drift':target_text=target_text.replace('inDimension(key)','inDimension(null)')
 if label=='shadow':
  original=original.replace('import net.minecraft.advancements.critereon.PlayerTrigger;','').replace('public final class CriterionConsumer {','public final class CriterionConsumer { static class PlayerTrigger { static final class TriggerInstance extends net.minecraft.advancements.critereon.PlayerTrigger.TriggerInstance { TriggerInstance(ResourceLocation id,Object p){super(id,null);} } }')
  target_text=original.replace('EntityPredicate.wrap(', 'net.minecraft.advancements.critereon.EntityPredicate.Composite.wrap(')
 put(src/rel,original); shutil.copytree(src,stage);put(stage/rel,target_text)
 if label=='other':
  x='package seed; class Other {Object make(){return net.minecraft.advancements.critereon.EntityPredicate.wrap(net.minecraft.advancements.critereon.EntityPredicate.ANY);}}'
  u='src/main/java/seed/Other.java'
  put(src/u,x);put(stage/u,x)
 old=graph(src);staged=graph(stage)
 m=out/(label+'.tsv'); m.write_text('\n'.join(['profile\tPUBLISHER_1201_TO_FORGE_435_PLAYER_DIMENSION_CRITERION',*['file\t'+v+'\t'+k for k,v in sorted(old.items())],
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
 neg={'sdk':'Wrong verified native PlayerTrigger dimension criterion SDK','computed':'requires an explicit named dimension key',
       'any':'Unreviewed open entity predicate expression','no-location':'Unreviewed entity predicate builder shape',
       'anonymous':'needs the direct native PlayerTrigger constructor','parent':'needs the direct native PlayerTrigger constructor',
       'escaped':'must be immediately consumed','reference':'leaves wrap references held','shadow':'unproved binary source member',
       'other':'Unselected native predicate wrapping call','unicode':'without Unicode escapes','drift':'scope bytes differ'}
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
cases=('port','field','analyze','dry','computed','any','no-location','parent','anonymous','escaped','reference','shadow','other','unicode','drift','sdk','default')
selected=sys.argv[6:] or cases
assert len(set(selected))==len(selected) and set(selected)<=set(cases)
for label in selected:one(label)
