import hashlib,json,os,shutil,subprocess,sys
from pathlib import Path
if len(sys.argv)<6:
 raise SystemExit('usage: verify-owned-language-key.py JAVA MODPORTER_CLASSPATH MODERN_TSV TARGET_TSV FRESH_OUTPUT [CASE ...]')
java,cp,modern,target,out=sys.argv[1:6]
modern,target,out=map(lambda x:Path(x).resolve(),(modern,target,out))
out.mkdir(mode=0o700)
BASE={'gradle.properties': 'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n', 'build.gradle': 'plugins {\n    id \'net.minecraftforge.gradle\' version \'[6.0,6.2)\'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"\n}\n', 'gradle/wrapper/gradle-wrapper.properties': 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
# No original author code or asset is used as the portable replay fixture.
RULE='forge1192-reviewed-owned-language-key'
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
 rel=Path('src/main/java/seed/LanguageConsumer.java')
 for p,s in BASE.items():put(src/p,s)
 original='package seed;\nimport net.minecraft.resources.ResourceLocation;\npublic final class LanguageConsumer {\n public static java.util.List<String> both(String id) {\n    var result=new java.util.ArrayList<String>();\n    java.util.Optional.of(id).ifPresent(value -> {\n        ResourceLocation rl = new ResourceLocation(value);\n        result.add(rl.toLanguageKey("demo_topic", "title"));\n        result.add(rl.toLanguageKey("demo_topic", "author"));\n    });\n    return result;\n }\n}\n'
 if label=='field':
  original='package seed;\nimport net.minecraft.resources.ResourceLocation;\npublic final class LanguageConsumer {\n public static String two(String namespace,String path) {\n    var rl = new ResourceLocation(namespace,path);\n    return rl.toLanguageKey("topic", "");\n }\n}\n'
 if label=='open':original=original.replace('public static java.util.List<String> both(String id)', 'public static java.util.List<String> both(String id, ResourceLocation open)').replace('ResourceLocation rl = new ResourceLocation(value);','ResourceLocation rl = open;')
 if label=='prefix':original=original.replace('rl.toLanguageKey("demo_topic", "title")','rl.toLanguageKey(value, "title")')
 if label=='reassigned':original=original.replace('result.add(rl.toLanguageKey("demo_topic", "author"));','rl = new ResourceLocation("new:name"); result.add(rl.toLanguageKey("demo_topic", "author"));')
 if label=='comment':original=original.replace('rl.toLanguageKey("demo_topic", "title")','rl.toLanguageKey(/*hold*/"demo_topic", "title")')
 if label=='captured':original=original.replace('    java.util.Optional.of(id).ifPresent(value -> {\n        ResourceLocation rl = new ResourceLocation(value);','    ResourceLocation rl = new ResourceLocation(id);\n    java.util.Optional.of(id).ifPresent(value -> {')
 if label=='reference':original=original.replace('public final class LanguageConsumer {','public final class LanguageConsumer { interface Mapper {String call(ResourceLocation id,String p,String s);} Mapper f=ResourceLocation::toLanguageKey;')
 if label=='unicode':original=original.replace('class LanguageConsumer',r'class Langua\u0067eConsumer')
 if label=='shadow':
  original=original.replace('import net.minecraft.resources.ResourceLocation;','').replace('public final class LanguageConsumer {','public final class LanguageConsumer {static final class ResourceLocation{ResourceLocation(String id){} String toLanguageKey(String a){return a;} String toLanguageKey(String a,String b){return b;}}')
 import re
 target_text=re.sub(r'rl\.toLanguageKey\((?:(?:/\*hold\*/)?("[^"]*")|value), ("[^"]*")\)',lambda z:'(rl.toLanguageKey('+(z[1] or 'value')+') + "." + '+z[2]+')',original)
 if label=='drift':target_text=target_text.replace(' + "title")', ' + "changed")')
 put(src/rel,original); shutil.copytree(src,stage);put(stage/rel,target_text)
 if label=='other':
  x='package seed; class Other {String read(net.minecraft.resources.ResourceLocation id){return id.toLanguageKey("prefix","suffix");}}'
  u='src/main/java/seed/Other.java'
  put(src/u,x);put(stage/u,x)
 old=graph(src);staged=graph(stage)
 m=out/(label+'.tsv'); m.write_text('\n'.join(['profile\tPUBLISHER_1201_TO_FORGE_435_OWNED_LANGUAGE_KEY',*['file\t'+v+'\t'+k for k,v in sorted(old.items())],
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
 neg={'sdk':'Wrong verified native owned ResourceLocation language key SDK','open':'not a fresh native ResourceLocation',
       'prefix':'requires a local receiver and two string literals','reassigned':'receiver is reassigned',
       'comment':'Opaque native language-key arguments','captured':'same execution scope','reference':'method reference stays outside',
       'shadow':'unproved binary source member','other':'Unselected two-argument language-key call',
       'unicode':'without Unicode escapes','drift':'scope bytes differ'}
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
cases=('port','field','analyze','dry','open','prefix','reassigned','comment','captured','reference','shadow','other','unicode','drift','sdk','default')
selected=sys.argv[6:] or cases
assert len(set(selected))==len(selected) and set(selected)<=set(cases)
for label in selected:one(label)
