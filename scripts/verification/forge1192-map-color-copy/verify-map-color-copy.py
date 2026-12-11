"""Replay the scoped reviewed map-color-copy through ordinary ModPorter; starts no game."""
import hashlib,json,os,shutil,subprocess,sys
from pathlib import Path
if len(sys.argv)!=6:
 raise SystemExit("usage: replay.py JAVA MODPORTER_CLASSPATH MODERN_MAP_COLOR_COPY_TSV TARGET_MAP_COLOR_COPY_TSV FRESH_OUT")
java,cp,modern,target_manifest,out=sys.argv[1:]
java,modern,target_manifest,out=(Path(v).resolve() for v in (java,modern,target_manifest,out))
out.mkdir(mode=0o700)
SOURCE={'gradle.properties': 'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n', 'build.gradle': 'plugins {\n    id \'net.minecraftforge.gradle\' version \'[6.0,6.2)\'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"\n}\n', 'gradle/wrapper/gradle-wrapper.properties': 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
rule='forge1192-reviewed-map-color-copy'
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
 behavior="net.minecraft.world.level.block.state.BlockBehaviour"
 native="net.minecraft.world.level.material.MapColor"
 old="net.minecraft.world.level.material.MaterialColor"
 importMap="import "+native+";\n" if which=="alpha" else ""
 extra="import "+behavior+";\n"+importMap if which=="alpha" else ""
 props="BlockBehaviour.Properties" if which=="alpha" else behavior+".Properties"
 key="COLOR_GRAY" if which=="alpha" else "SAND"
 color="MapColor" if which=="alpha" else native
 expr=props+".copy(block).mapColor("+color+"."+key+")"
 if branch=="bare":expr=expr.replace(".copy(block)",".of()")
 if branch=="dynamic":expr=expr.replace(color+"."+key,"state -> "+color+".COLOR_GRAY")
 if branch=="shadow":
  extra=extra.replace(importMap,"");importMap=""
  (folder/"MapColor.java").write_text("package scoped."+which+"; final class MapColor {static final "+native+" COLOR_GRAY="+native+".COLOR_GRAY;}")
 body="static "+behavior+".Properties build("+behavior+" block) {return "+expr+".strength(5.0f).noOcclusion();}"
 if branch=="escape": body+="static "+color+" palette(){return "+color+"."+key+";}"
 p="package scoped."+which+";\n"+extra+"public final class NativeMusic{\n"+body+"\n}\n"
 target=p.replace(importMap,"\n",1) if importMap else p
 target=target.replace(".mapColor("+color+"."+key+")",".color("+old+"."+key+")")
 if branch=="dynamic":target=p.replace(".mapColor(state -> "+color+".COLOR_GRAY)",".color("+old+".COLOR_GRAY)")
 if branch=="drift":target=target.replace(".strength(5.0f)",".strength(2.0f)")
 (src/rel).write_text(p)
 shutil.copytree(src,stage)
 (stage/rel).write_text(target)
 source=files(src);before=files(stage)
 inputs=out/(label+'.tsv'); inputs.write_text('\n'.join(['profile\tPUBLISHER_1201_TO_FORGE_435_MAP_COLOR_COPY',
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
 refused=dict(bare='Open Properties carrier',dynamic='Map color function or open receiver',
              escape='Unconsumed native map color type',shadow='unproved binary source member',drift='scope bytes differ')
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
one('bare',branch='bare')
one('dynamic',branch='dynamic')
one('escape',branch='escape')
one('shadow','alpha','shadow')
one('drift',branch='drift')
