"""Replay the scoped reviewed entity-type criterion JSON through ordinary ModPorter; starts no game."""
import hashlib,json,os,shutil,subprocess,sys
from pathlib import Path
if len(sys.argv)!=6:
 raise SystemExit("usage: replay.py JAVA MODPORTER_CLASSPATH MODERN_CRITERION_TSV TARGET_CRITERION_TSV FRESH_OUT")
java,cp,modern,target_manifest,out=sys.argv[1:]
java,modern,target_manifest,out=(Path(v).resolve() for v in (java,modern,target_manifest,out))
out.mkdir(mode=0o700)
SOURCE={'gradle.properties': 'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n', 'build.gradle': 'plugins {\n    id \'net.minecraftforge.gradle\' version \'[6.0,6.2)\'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"\n}\n', 'gradle/wrapper/gradle-wrapper.properties': 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
rule='forge1192-reviewed-immediate-criterion'
def sha(b):return hashlib.sha256(b).hexdigest()
def files(p):return {x.relative_to(p).as_posix():sha(x.read_bytes()) for x in p.rglob('*') if x.is_file()}
def walk(x):
 if isinstance(x,dict):
  if x.get('ruleId')==rule:yield x
  for v in x.values():yield from walk(v)
 if isinstance(x,list):
  for v in x:yield from walk(v)
def one(label,which='alpha',branch='ok'):
 src=out/(label+'-src'); stage=out/(label+'-stage'); dest=out/(label+'-no-output')
 src.mkdir()
 for path,s in SOURCE.items():
  f=src/path;f.parent.mkdir(parents=True,exist_ok=True);f.write_text(s)

 rel=f'src/main/java/scoped/{which}/NativeMusic.java'
 folder=(src/rel).parent;folder.mkdir(parents=True)
 own="net.minecraft.advancements.critereon."
 native=own+"ContextAwarePredicate"; entity=own+"EntityPredicate"
 extra="import "+native+";\n" if which=="alpha" else ""
 body=("static boolean all(net.minecraft.world.level.storage.loot.LootContext ctx, net.minecraft.world.level.storage.loot.predicates.LootItemCondition left, net.minecraft.world.level.storage.loot.predicates.LootItemCondition right) {return ContextAwarePredicate.create(left,right).matches(ctx);}" if which=="alpha" else
       "static com.google.gson.JsonElement all(net.minecraft.advancements.critereon.SerializationContext ctx) {return "+entity+".wrap("+entity+".ANY).toJson(ctx);}")
 p="package scoped."+which+";\n"+extra+"public final class NativeMusic{\n"+body+"\n}\n"
 if which in ('beta','gamma'):
  role=('com.example.NotAnEntity.COW' if branch=='fieldshadow' else 'net.minecraft.world.entity.EntityType.COW' if which=='beta' else 'net.minecraft.world.entity.EntityType.PIG')
  expr=entity+".Builder.entity().of("+role+").build()"
  if branch=='open': expr=entity+".Builder.entity().build()"
  if branch=='dynamic': expr=entity+".Builder.entity().of(pick()).build()"
  p=p.replace(entity+".ANY",expr)
  if branch=='fieldshadow':
   u=src/'src/main/java/com/example/NotAnEntity.java'
   u.parent.mkdir(parents=True)
   u.write_text("package com.example; public final class NotAnEntity { public static final net.minecraft.world.entity.EntityType<?> COW=net.minecraft.world.entity.EntityType.COW; }")
 if branch=='escape':p=p.replace("public final class NativeMusic{","public final class NativeMusic{ ContextAwarePredicate escaped;")
 if branch=='methodref':p=p.replace("public final class NativeMusic{","public final class NativeMusic{ java.util.function.Supplier<ContextAwarePredicate> opaque=ContextAwarePredicate::create;")
 if branch=='obsolete':p=p.replace(entity+".ANY",entity+".Builder.entity().build()")
 if branch=='shadow':
  p=p.replace(extra,"")
  extra=""
  (folder/'ContextAwarePredicate.java').write_text("package scoped."+which+"; final class ContextAwarePredicate {static "+native+" create(net.minecraft.world.level.storage.loot.predicates.LootItemCondition a,net.minecraft.world.level.storage.loot.predicates.LootItemCondition b){return "+native+".create(a,b);}}")
 target=p.replace(extra,"\n",1).replace("ContextAwarePredicate.create",entity+".Composite.create",1) if which=="alpha" and extra else p.replace("ContextAwarePredicate.create",entity+".Composite.create",1) if which=="alpha" else p.replace(entity+".wrap(",entity+".Composite.wrap(")
 if branch=='drift':target=target.replace("create(left,right)","create(right,left)")
 (src/rel).write_text(p)
 shutil.copytree(src,stage)
 (stage/rel).write_text(target)
 source=files(src);before=files(stage)
 inputs=out/(label+'.tsv'); inputs.write_text('\n'.join(['profile\tPUBLISHER_1201_TO_FORGE_435_IMMEDIATE_ENTITY_TYPE_JSON',
  *['file\t'+v+'\t'+k for k,v in sorted(source.items())],
  'staged\t'+str(stage),'modern-classpath\t'+str(modern),'target-classpath\t'+str(target_manifest)])+'\n')
 report=out/(label+'.report.json')
 cmd=[java,'-XX:+PerfDisableSharedMem','-Xmx384m','-cp',cp,'com.modporter.cli.MainKt','port' if branch!='default' and branch!='analyze' else 'analyze',
   '--src',src,'--from','forge@1.20.1','--to','forge@1.19.2','--experimental','--rule-report',report]
 if branch!='default':cmd+=['--route-rule-inputs',inputs]
 if branch not in ('default','analyze'):cmd+=['--out',dest,'--offline','--no-resolve-deps']
 if branch=='dry':cmd+=['--dry-run']
 p1=subprocess.run(cmd,capture_output=True,timeout=90);raw=p1.stdout+p1.stderr;(out/(label+'.raw')).write_bytes(raw)
 assert files(src)==source and files(stage)==before
 refused=dict(dynamic='open entity predicate',fieldshadow='open entity predicate',methodref='method reference',open='open entity predicate',escape='unconsumed criterion type reference',shadow='unproved binary source member',drift='scope bytes differ')
 if branch in refused:
  assert not dest.exists() and p1.returncode==1 and refused[branch].encode() in raw and not report.exists(),(label,p1.returncode,raw.decode())
 else:
  assert p1.returncode==0 and report.exists(),(label,p1.returncode,raw.decode())
  if branch in ('ok',):
   assert (dest/rel).read_text()==target and 'forge_version=43.5.0' in (dest/'gradle.properties').read_text()
  else:assert not dest.exists()
  row=list(walk(json.loads(report.read_bytes())))
  assert (not row if branch=='default' else row and row[0]['accepted']==1 and row[0]['changes']==1),(label,row)
 print(label,p1.returncode,sha(raw),flush=True)
one('typed-cow','beta')
one('typed-pig','gamma')
one('typed-dry','beta','dry')
one('typed-default','beta','default')
one('typed-open','beta','open')
one('typed-dynamic','beta','dynamic')
one('typed-fieldshadow','beta','fieldshadow')
