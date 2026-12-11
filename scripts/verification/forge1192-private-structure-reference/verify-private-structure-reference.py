"""Replay the reviewed native private structure-reference migration through ordinary ModPorter; starts no game."""
import hashlib,json,os,shutil,subprocess,sys
from pathlib import Path
if len(sys.argv)!=6:
 raise SystemExit("usage: replay.py JAVA MODPORTER_CLASSPATH MODERN_CRITERION_TSV TARGET_CRITERION_TSV FRESH_OUT")
java,cp,modern,target_manifest,out=sys.argv[1:]
java,modern,target_manifest,out=(Path(v).resolve() for v in (java,modern,target_manifest,out))
out.mkdir(mode=0o700)
SOURCE={'gradle.properties': 'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n', 'build.gradle': 'plugins {\n    id \'net.minecraftforge.gradle\' version \'[6.0,6.2)\'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"\n}\n', 'gradle/wrapper/gradle-wrapper.properties': 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
rule='forge1192-reviewed-private-structure-reference'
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
 fqn="net.minecraft.commands.arguments.ResourceKeyArgument"
 owner="ResourceKeyArgument" if which=="alpha" else fqn
 reg="net.minecraft.world.level.levelgen.structure.Structure"
 ref="Holder.Reference<Structure>"
 access="private"
 add="import "+fqn+";\n" if which=="alpha" else ""
 m="getStructure"
 incoming='context, "structure"'
 if branch=="public":access="public"
 if branch=="holder":ref="Holder<Structure>"
 if branch=="dynamic":incoming='context, name()'
 if branch=="shadow":
  add=""
  (folder/'ResourceKeyArgument.java').write_text("package scoped."+which+"; final class ResourceKeyArgument{static net.minecraft.core.Holder.Reference<"+reg+"> getStructure(com.mojang.brigadier.context.CommandContext<net.minecraft.commands.CommandSourceStack> c,String id){return null;}}")
 caller=owner+"."+m+"("+incoming+")"
 p="package scoped."+which+""";
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.Holder;
import net.minecraft.world.level.levelgen.structure.Structure;
"""+add+"public final class NativeMusic{\n"
 p+=" static String name(){return \"structure\";}\n"
 p+=" static int nativeCall(CommandContext<CommandSourceStack> context)throws CommandSyntaxException{return consume(context.getSource(), "+caller+");}\n"
 consume="h.key().location().toString().length()" if branch!="holder" else "h.value().toString().length()"
 p+=" "+access+" static int consume(CommandSourceStack source,"+ref+" h){return "+consume+";}\n}\n"
 target=p.replace(caller,"(net.minecraft.core.Holder.Reference<"+reg+">) "+caller)
 if branch=="drift": target=target.replace('context, "structure"','context, "other"')
 (src/rel).write_text(p)
 shutil.copytree(src,stage)
 (stage/rel).write_text(target)
 source=files(src);before=files(stage)
 inputs=out/(label+'.tsv'); inputs.write_text('\n'.join(['profile\tPUBLISHER_1201_TO_FORGE_435_PRIVATE_STRUCTURE_REFERENCE',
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
 refused=dict(public='private static compiler-resolved helper',holder='exact native Holder.Reference<Structure>',dynamic='literal Brigadier argument name',shadow='unproved binary source member',drift='scope bytes differ')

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
one('authored-private-structure')
one('fqn-private-structure','beta')
one('default',branch='default')
one('dry',branch='dry')
one('public-helper',branch='public')
one('holder-not-reference',branch='holder')
one('dynamic-arg',branch='dynamic')
one('shadow-owner',branch='shadow')
one('drift',branch='drift')
