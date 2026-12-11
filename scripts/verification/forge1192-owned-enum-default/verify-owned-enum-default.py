"""Replay the reviewed owned native enum codec fallback through ordinary ModPorter; starts no game."""
import hashlib,json,os,shutil,subprocess,sys
from pathlib import Path
if len(sys.argv)!=6:
 raise SystemExit("usage: replay.py JAVA MODPORTER_CLASSPATH MODERN_CRITERION_TSV TARGET_CRITERION_TSV FRESH_OUT")
java,cp,modern,target_manifest,out=sys.argv[1:]
java,modern,target_manifest,out=(Path(v).resolve() for v in (java,modern,target_manifest,out))
out.mkdir(mode=0o700)
SOURCE={'gradle.properties': 'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n', 'build.gradle': 'plugins {\n    id \'net.minecraftforge.gradle\' version \'[6.0,6.2)\'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"\n}\n', 'gradle/wrapper/gradle-wrapper.properties': 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
rule='forge1192-reviewed-owned-enum-default'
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
 enum='Lighting' if which=='alpha' else 'Status'
 values='KNOWN("literal"), FALLBACK("fallback")' if which=='alpha' else ', '.join('N'+str(i)+'("name'+str(i)+'")' for i in range(17))+', FALLBACK("fallback")'
 if branch=='nullname':values=values.replace('KNOWN("literal")','KNOWN(null)')
 if branch=='openenum': values=values.replace('KNOWN("literal")','KNOWN("literal"){public String getSerializedName(){return "override";}}')
 code="package scoped."+which+""";
import net.minecraft.util.StringRepresentable;
@SuppressWarnings("deprecation")
public enum """+enum+" implements StringRepresentable {"+values+""";
 public static final StringRepresentable.EnumCodec<"""+enum+"> CODEC=StringRepresentable.fromEnum("+enum+"""::values);
 private final String name;
 """+enum+"""(String name) { this.name = name; }
 public String getSerializedName() { return this.name; }
}
"""
 (folder/(enum+'.java')).write_text(code)
 source_call=enum+".CODEC.byName(key(), "+enum+".FALLBACK)"
 target_call="java.util.Objects.requireNonNullElse("+enum+".CODEC.byName(key()), "+enum+".FALLBACK)"
 if branch=='dynamic':source_call=enum+".CODEC.byName(key(), fallback())"
 if branch=='foreign':
  (folder/'Foreign.java').write_text("package scoped."+which+"; final class Foreign { static final "+enum+" FALLBACK="+enum+".FALLBACK; }")
  source_call=enum+".CODEC.byName(key(), Foreign.FALLBACK)"
 p="package scoped."+which+""";
@SuppressWarnings("deprecation")
public final class NativeMusic{
 static String key(){return "literal";}
 static """+enum+" fallback(){return "+enum+".FALLBACK;}\n static "+enum+" select(){return "+source_call+";}\n}\n"
 target=p.replace(source_call,target_call)
 if branch=='drift': target=target.replace("key()", "keyReplaced()")
 if branch=='jdkshadow':
  (folder/'java.java').write_text("package scoped."+which+"; final class java { static final class util { static final class Objects { static <T> T requireNonNullElse(T a,T b){return b;} } } }")
 (src/rel).write_text(p)
 shutil.copytree(src,stage)
 (stage/rel).write_text(target)
 source=files(src);before=files(stage)
 inputs=out/(label+'.tsv'); inputs.write_text('\n'.join(['profile\tPUBLISHER_1201_TO_FORGE_435_OWNED_ENUM_DEFAULT',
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
 refused=dict(jdkshadow='Unproved java.base enum fallback operation',nullname='Nonliteral or overridden enum serialized name',openenum='Nonliteral or overridden enum serialized name',foreign='own initialized enum constant',dynamic='literal same-owner static enum roles',drift='scope bytes differ')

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
one('owned-enum-short')
one('owned-enum-long','beta')
one('owned-default',branch='default')
one('owned-dry',branch='dry')
one('owned-nullname',branch='nullname')
one('owned-openenum',branch='openenum')
one('owned-foreign',branch='foreign')
one('owned-dynamic',branch='dynamic')
one('owned-drift',branch='drift')
one('owned-jdk-shadow',branch='jdkshadow')
