"""Replay the reviewed native block loot disjunction through ordinary ModPorter; starts no game."""
import hashlib,json,os,shutil,subprocess,sys
from pathlib import Path
if len(sys.argv)!=6:
 raise SystemExit("usage: replay.py JAVA MODPORTER_CLASSPATH MODERN_CRITERION_TSV TARGET_CRITERION_TSV FRESH_OUT")
java,cp,modern,target_manifest,out=sys.argv[1:]
java,modern,target_manifest,out=(Path(v).resolve() for v in (java,modern,target_manifest,out))
out.mkdir(mode=0o700)
SOURCE={'gradle.properties': 'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n', 'build.gradle': 'plugins {\n    id \'net.minecraftforge.gradle\' version \'[6.0,6.2)\'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"\n}\n', 'gradle/wrapper/gradle-wrapper.properties': 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
rule='forge1192-reviewed-owned-loot-disjunction'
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
 prefix="net.minecraft.world.level.storage.loot.predicates."
 block="net.minecraft.world.level.block."
 native=prefix+"AnyOfCondition"
 imports="import "+prefix+"*;\n"
 extra=("import "+native+";" if which=="alpha" else "")
 if which=="alpha":
  imports="".join("import "+prefix+x+";\n" for x in ("LootItemCondition","LootItemBlockStatePropertyCondition"))+extra+"\n"
 names=['GRASS','TALL_GRASS'] if which=="alpha" else ['STONE','DIAMOND_BLOCK','OAK_LOG']
 args=", ".join("LootItemBlockStatePropertyCondition.hasBlockStateProperties(Blocks."+x+")" for x in names)
 src_expr="AnyOfCondition.anyOf("+args+").build()"
 dst_expr=prefix+"AlternativeLootItemCondition.alternative("+args+").build()"
 import_block="import "+block+"Blocks;\n"
 if branch=="shadow":
  import_block=""
  (folder/'Blocks.java').write_text("package scoped."+which+"; final class Blocks { static final "+block+"Block GRASS="+block+"Blocks.GRASS, TALL_GRASS="+block+"Blocks.TALL_GRASS; }")
 if branch=="dynamic":
  src_expr=src_expr.replace('Blocks.GRASS','access()')
  dst_expr=dst_expr.replace('Blocks.GRASS','access()')
 if branch=="escape":
  src_expr=src_expr.replace('.build()','')
  dst_expr=dst_expr.replace('.build()','')
 line="return new LootItemCondition[] {"+src_expr+"};"
 p="package scoped."+which+";\n"+imports+import_block+"public final class NativeMusic{\n"
 if branch=="dynamic":p+="static "+block+"Block access(){return Blocks.GRASS;}\n"
 p+="static LootItemCondition[] closed(){"+line+"}\n}\n"
 target=p.replace(src_expr,dst_expr)
 if extra:target=target.replace(extra,"",1)
 if branch=="drift":target=target.replace("Blocks.GRASS","Blocks.DIRT")
 (src/rel).write_text(p)
 shutil.copytree(src,stage)
 (stage/rel).write_text(target)
 source=files(src);before=files(stage)
 inputs=out/(label+'.tsv'); inputs.write_text('\n'.join(['profile\tPUBLISHER_1201_TO_FORGE_435_OWNED_LOOT_DISJUNCTION',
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
 refused=dict(dynamic='Open native disjunction term',escape='Disjunction builder must be immediately built',shadow='unproved binary source member',drift='scope bytes differ')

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
one('authored-block-role')
one('native-three-term','beta')
one('default',branch='default')
one('dry',branch='dry')
one('dynamic',branch='dynamic')
one('escape',branch='escape')
one('shadow',branch='shadow')
one('drift',branch='drift')
