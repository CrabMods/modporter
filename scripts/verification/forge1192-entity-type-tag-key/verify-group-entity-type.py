"""Replay the scoped reviewed entity-type-tag-key through ordinary ModPorter; starts no game."""
import hashlib,json,os,shutil,subprocess,sys
from pathlib import Path
if len(sys.argv)!=6:
 raise SystemExit("usage: replay.py JAVA MODPORTER_CLASSPATH MODERN_ENTITY_TYPE_TAG_KEY_TSV TARGET_ENTITY_TYPE_TAG_KEY_TSV FRESH_OUT")
java,cp,modern,target_manifest,out=sys.argv[1:]
java,modern,target_manifest,out=(Path(v).resolve() for v in (java,modern,target_manifest,out))
out.mkdir(mode=0o700)
SOURCE={'gradle.properties': 'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n', 'build.gradle': 'plugins {\n    id \'net.minecraftforge.gradle\' version \'[6.0,6.2)\'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"\n}\n', 'gradle/wrapper/gradle-wrapper.properties': 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
rule='forge1192-reviewed-entity-type-tag-key'
def sha(b):return hashlib.sha256(b).hexdigest()
def files(p):return {x.relative_to(p).as_posix():sha(x.read_bytes()) for x in p.rglob('*') if x.is_file()}
def walk(x):
 if isinstance(x,dict):
  if x.get('ruleId')==rule:yield x
  for v in x.values():yield from walk(v)
 if isinstance(x,list):
  for v in x:yield from walk(v)
def one(label,mode="analyze",variant="ok"):
 src=out/(label+"-source"); target=out/(label+"-staged"); dest=out/(label+"-not-created")
 src.mkdir()
 for name,data in SOURCE.items():
  f=src/name;f.parent.mkdir(parents=True,exist_ok=True);f.write_text(data)
 base="src/main/java/scope/entity"
 source=src/base
 source.mkdir(parents=True)
 entity="net.minecraft.world.entity.EntityType"
 const="net.minecraft.core.registries.Registries.ENTITY_TYPE"
 old="net.minecraft.core.Registry.ENTITY_TYPE_REGISTRY"
 rcl="net.minecraft.resources.ResourceLocation"
 typ="net.minecraft.tags.TagKey<"+entity+"<?>>"
 first="package scope.entity; public class First {static "+rcl+" id(){return new "+rcl+"(\"group\",\"first\");} public static "+typ+" value(){return net.minecraft.tags.TagKey.create("+const+",id());}}\n"
 second="package scope.entity; public class Second {public static "+typ+" value(){return net.minecraft.tags.TagKey.create("+const+",First.id());}}\n"
 names=["First","Second"]
 if variant=="one":names.pop()
 (source/"First.java").write_text(first)
 if len(names)>1:(source/"Second.java").write_text(second)
 shutil.copytree(src,target)
 for x in names:
  p=target/base/(x+".java")
  t=p.read_text().replace(const,old)
  if x=="Second" and variant=="wrong-id":t=t.replace("First.id()","new "+rcl+"(\"foreign\",\"else\")")
  p.write_text(t)
 source_digest=files(src);staged_digest=files(target)
 manifest=out/(label+".tsv")
 header='profile\tPUBLISHER_1201_TO_FORGE_435_ENTITY_TYPE_TAG_KEY'
 if variant!="one":header+="_GROUP"
 manifest.write_text('\n'.join([header,*['file\t'+h+'\t'+p for p,h in sorted(source_digest.items())],
   "staged\t"+str(target),"modern-classpath\t"+str(modern),"target-classpath\t"+str(target_manifest)])+'\n')
 if variant=="stale":(target/base/"Second.java").write_text(second)
 stable_staged=files(target)
 report=out/(label+".json")
 cmd=[java,"-XX:+PerfDisableSharedMem","-Xmx350m","-cp",cp,"com.modporter.cli.MainKt","port" if mode in ("port","dry") else "analyze",
      "--src",src,"--from","forge@1.20.1","--to","forge@1.19.2","--experimental","--rule-report",report]
 if variant!="default":cmd+=["--route-rule-inputs",manifest]
 if mode in ("port","dry"):cmd+=["--out",dest,"--offline","--no-resolve-deps"]
 if mode=="dry":cmd+=["--dry-run"]
 run=subprocess.run(cmd,capture_output=True,timeout=90); raw=run.stdout+run.stderr;(out/(label+".raw")).write_bytes(raw)
 assert files(src)==source_digest and files(target)==stable_staged
 if mode=="port" and variant!="one" or variant in ("wrong-id","stale"):
  assert run.returncode==1 and not report.exists() and not dest.exists(),(label,run.returncode,raw.decode())
  want="analysis-only" if mode=="port" else "scope bytes differ" if variant=="wrong-id" else "bounded complete"
  assert want.encode() in raw,(label,raw.decode())
 else:
  assert run.returncode==0 and report.exists(),(label,run.returncode,raw.decode())
  n=list(walk(json.loads(report.read_bytes())))
  if variant=="default":assert not n
  else:assert n and n[0]["accepted"]==(1 if variant=="one" else 2),(label,n)
  if variant=="one" and mode=="port":assert (dest/base/"First.java").read_text()==(target/base/"First.java").read_text()
  else:assert not dest.exists()
 print(label,run.returncode,sha(raw),flush=True)

one("group-analyze")
one("group-dry","dry")
one("group-exact-apply-refusal","port")
one("group-foreign-stage","analyze","wrong-id")
one("group-stale-stage","analyze","stale")
one("default-unaffected","analyze","default")
one("single-unchanged-writer","port","one")
