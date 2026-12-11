"""Replay the scoped reviewed pack-version through ordinary ModPorter; starts no game."""
import hashlib,json,os,shutil,subprocess,sys
from pathlib import Path
if len(sys.argv)!=6:
 raise SystemExit("usage: replay.py JAVA MODPORTER_CLASSPATH MODERN_PACK_VERSION_TSV TARGET_PACK_VERSION_TSV FRESH_OUT")
java,cp,modern,target_manifest,out=sys.argv[1:]
java,modern,target_manifest,out=(Path(v).resolve() for v in (java,modern,target_manifest,out))
out.mkdir(mode=0o700)
SOURCE={'gradle.properties': 'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n', 'build.gradle': 'plugins {\n    id \'net.minecraftforge.gradle\' version \'[6.0,6.2)\'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"\n}\n', 'gradle/wrapper/gradle-wrapper.properties': 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
rule='forge1192-reviewed-builtin-pack-version'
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
 det="net.minecraft.DetectedVersion"; pack="net.minecraft.server.packs.PackType"
 extra="import "+det+";\nimport "+pack+";\n" if which=="alpha" else ""
 useDet="DetectedVersion" if which=="alpha" else det
 usePack="PackType" if which=="alpha" else pack
 role="CLIENT_RESOURCES" if which=="alpha" else "SERVER_DATA"
 body="static int value() {return "+useDet+".BUILT_IN.getPackVersion("+usePack+"."+role+");}"
 if branch=="open":body=body.replace(useDet+".BUILT_IN","net.minecraft.SharedConstants.getCurrentVersion()")
 if branch=="dynamic":body=body.replace("value()", "value("+usePack+" type)").replace(usePack+"."+role,"type")
 untouched="static Object keep() { return "+usePack+".values(); }"
 if branch=="shadow":
  extra=extra.replace("import "+det+";\n","")
  (folder/"DetectedVersion.java").write_text("package scoped."+which+"; final class DetectedVersion {static net.minecraft.WorldVersion BUILT_IN=net.minecraft.DetectedVersion.BUILT_IN;}")
 p="package scoped."+which+";\n"+extra+"public final class NativeMusic{\n"+body+"\n"+untouched+"\n}\n"
 token=usePack+"."+role
 target=p.replace(token+")",token+".bridgeType)")
 if branch=="dynamic":target=p.replace("getPackVersion(type)","getPackVersion(type.bridgeType)")
 if branch=="drift":target=target.replace("CLIENT_RESOURCES","SERVER_DATA")
 (src/rel).write_text(p)
 shutil.copytree(src,stage)
 (stage/rel).write_text(target)
 source=files(src);before=files(stage)
 inputs=out/(label+'.tsv'); inputs.write_text('\n'.join(['profile\tPUBLISHER_1201_TO_FORGE_435_BUILTIN_PACK_VERSION',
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
 refused=dict(open='No bounded exact BUILT_IN pack version access',dynamic='Noncanonical BUILT_IN pack role',shadow='unproved binary source member',drift='scope bytes differ')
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
one('open',branch='open')
one('dynamic',branch='dynamic')
one('shadow','alpha','shadow')
one('drift',branch='drift')
