"""Replay the scoped reviewed structure-tag-key through ordinary ModPorter; starts no game."""
import hashlib,json,os,shutil,subprocess,sys
from pathlib import Path
if len(sys.argv)!=6:
 raise SystemExit("usage: replay.py JAVA MODPORTER_CLASSPATH MODERN_STRUCTURE_TAG_KEY_TSV TARGET_STRUCTURE_TAG_KEY_TSV FRESH_OUT")
java,cp,modern,target_manifest,out=sys.argv[1:]
java,modern,target_manifest,out=(Path(v).resolve() for v in (java,modern,target_manifest,out))
out.mkdir(mode=0o700)
SOURCE={'gradle.properties': 'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n', 'build.gradle': 'plugins {\n    id \'net.minecraftforge.gradle\' version \'[6.0,6.2)\'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"\n}\n', 'gradle/wrapper/gradle-wrapper.properties': 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
rule='forge1192-reviewed-structure-tag-key'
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
 registries="net.minecraft.core.registries.Registries"; registry="net.minecraft.core.Registry"
 loc="net.minecraft.resources.ResourceLocation"; key="net.minecraft.tags.TagKey"
 entity="net.minecraft.world.level.levelgen.structure.Structure"
 oldImp="import "+registries+";\n" if which=="alpha" else ""
 extra=oldImp
 sel="Registries" if which=="alpha" else registries
 typ=entity
 token=sel+".STRUCTURE"
 if branch=="role":token=sel+".BLOCK";typ="net.minecraft.world.level.block.Block"
 body="static "+key+"<"+typ+"> tag(String name) {return "+key+".create("+token+",new "+loc+"(\"generic\",name));}"
 if branch=="dynamic":
  body=body.replace(token, "root").replace("tag(String name)", "tag(String name,net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<"+typ+">> root)")
 if which=="beta" and branch=="ok":body="static "+key+"<"+typ+"> tag("+loc+" id) { return "+key+".create("+token+",id); }"
 if branch=="mixed":body+="static Object other(){return "+sel+".BLOCK;}"
 if branch=="shadow":
  shadow=src/"src/main/java/net/minecraft/core/registries/Registries.java"
  shadow.parent.mkdir(parents=True)
  shadow.write_text("package net.minecraft.core.registries; public final class Registries {public static final net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<net.minecraft.world.level.levelgen.structure.Structure>> STRUCTURE=net.minecraft.resources.ResourceKey.createRegistryKey(new net.minecraft.resources.ResourceLocation(\"minecraft\",\"entity_type\"));}")
 p="package scoped."+which+";\n"+extra+"public final class NativeMusic{\n"+body+"\n}\n"
 target=p.replace(oldImp,"",1) if oldImp else p
 target=target.replace(token,registry+".STRUCTURE_REGISTRY")
 if branch=="dynamic":target=target.replace(".create(root,", ".create("+registry+".STRUCTURE_REGISTRY,")
 if branch=="drift":target=target.replace("generic","different")
 if target==p:target=p.replace("generic","different")
 (src/rel).write_text(p)
 shutil.copytree(src,stage)
 (stage/rel).write_text(target)
 source=files(src);before=files(stage)
 inputs=out/(label+'.tsv'); inputs.write_text('\n'.join(['profile\tPUBLISHER_1201_TO_FORGE_435_STRUCTURE_TAG_KEY',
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
 refused=dict(role='No closed exact STRUCTURE tag factory',dynamic='No closed exact STRUCTURE tag factory',
              mixed='No closed exact STRUCTURE tag factory',shadow='unproved binary source member',drift='scope bytes differ')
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
if os.environ.get("REPLAY_NEGATIVES_ONLY") != "1":
 one('alpha')
 one('beta','beta')
 one('default',branch='default')
 one('dry',branch='dry')
 one('analyze',branch='analyze')
one('role',branch='role')
one('dynamic',branch='dynamic')
one('mixed',branch='mixed')
one('shadow','alpha','shadow')
one('drift',branch='drift')
