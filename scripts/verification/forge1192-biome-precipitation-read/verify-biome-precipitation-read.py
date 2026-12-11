import hashlib,json,os,shutil,subprocess,sys
from pathlib import Path
if len(sys.argv)<6:
 raise SystemExit('usage: verify-biome-precipitation-read.py JAVA MODPORTER_CLASSPATH MODERN_TSV TARGET_TSV FRESH_OUTPUT [CASE ...]')
java,cp,modern,target,out=sys.argv[1:6]
modern,target,out=map(lambda x:Path(x).resolve(),(modern,target,out))
out.mkdir(mode=0o700)
BASE={'gradle.properties': 'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n', 'build.gradle': 'plugins {\n    id \'net.minecraftforge.gradle\' version \'[6.0,6.2)\'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"\n}\n', 'gradle/wrapper/gradle-wrapper.properties': 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
# No original author code or asset is used as the portable replay fixture.
RULE='forge1192-reviewed-biome-precipitation-read'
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
 rel=Path('src/main/java/seed/WeatherConsumer.java')
 for p,s in BASE.items():put(src/p,s)
 original='package seed;\nimport net.minecraft.world.level.biome.Biome;\npublic final class WeatherConsumer {\n    public static boolean wet(Biome biome) { return biome.hasPrecipitation(); }\n    public static boolean dry(Biome biome) { return !biome.hasPrecipitation(); }\n}\n'
 if label=='field':
  original='package seed;\nimport net.minecraft.world.level.biome.Biome;\npublic final class WeatherConsumer {\n  public static boolean rainAllowed(Biome biome, boolean enabled) {return enabled && biome.hasPrecipitation();}\n}\n'
 if label=='dynamic':original=original.replace('biome.hasPrecipitation()', 'java.util.Objects.requireNonNull(biome).hasPrecipitation()')
 if label=='own-method':original=original.replace('public final class WeatherConsumer {','public final class WeatherConsumer { public boolean hasPrecipitation(){return true;}')
 if label=='reference':original=original.replace('public final class WeatherConsumer {','public final class WeatherConsumer { java.util.function.Predicate<Biome> f=Biome::hasPrecipitation;')
 if label=='implicit':original=original.replace('biome.hasPrecipitation()', 'hasPrecipitation()')
 if label=='overload':original=original.replace('biome.hasPrecipitation()', 'biome.hasPrecipitation(false)')
 if label=='unicode':original=original.replace('class WeatherConsumer',r'class WeatherCons\u0075mer')
 target_text=original.replace('biome.hasPrecipitation()', '(biome.getPrecipitation() != net.minecraft.world.level.biome.Biome.Precipitation.NONE)')
 if label=='implicit':target_text=target_text.replace('hasPrecipitation()', 'true')
 if label=='overload':target_text=target_text.replace('hasPrecipitation(false)', 'getPrecipitation()')
 if label=='dynamic':target_text=target_text.replace('.hasPrecipitation()', '.getPrecipitation()')
 if label=='drift':target_text=target_text.replace('Precipitation.NONE','Precipitation.RAIN')
 put(src/rel,original); shutil.copytree(src,stage);put(stage/rel,target_text)
 if label=='shadow':
  x='package net.minecraft.world.level.biome; public final class Biome {public boolean hasPrecipitation(){return false;} public Precipitation getPrecipitation(){return Precipitation.NONE;} public enum Precipitation{NONE}}'
  u='src/main/java/net/minecraft/world/level/biome/Biome.java'
  put(src/u,x);put(stage/u,x)
 if label=='other':
  x='package seed; class Other {boolean read(net.minecraft.world.level.biome.Biome biome){return biome.hasPrecipitation();}}'
  u='src/main/java/seed/Other.java'
  put(src/u,x);put(stage/u,x)
 old=graph(src);staged=graph(stage)
 m=out/(label+'.tsv'); m.write_text('\n'.join(['profile\tPUBLISHER_1201_TO_FORGE_435_BIOME_PRECIPITATION_READ',*['file\t'+v+'\t'+k for k,v in sorted(old.items())],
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
 neg={'sdk':'Wrong verified native biome precipitation read SDK','dynamic':'Unsupported precipitation receiver or setter','implicit':'requires an explicit receiver',
      'own-method':'Authored precipitation accessor','reference':'Precipitation method reference',
      'overload':'Unsupported precipitation receiver or setter','shadow':'Authored precipitation accessor',
      'other':'Unselected precipitation accessor call','unicode':'without Unicode escapes','drift':'scope bytes differ'}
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
cases=('port','field','analyze','dry','dynamic','implicit','own-method','reference','overload','shadow','other','unicode','drift','sdk','default')
selected=sys.argv[6:] or cases
assert len(set(selected))==len(selected) and set(selected)<=set(cases)
for label in selected:one(label)
