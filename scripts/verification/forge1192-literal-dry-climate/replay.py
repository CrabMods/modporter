"""Run normal explicit literal dry-climate source acceptance; never starts the game."""
import hashlib,re,json,os,shutil,subprocess,sys
from pathlib import Path
if len(sys.argv)!=6:
 raise SystemExit("usage: replay.py JAVA MODPORTER_CLASSPATH MODERN_CLOSURE_TSV TARGET_CLOSURE_TSV FRESH_OUT")
j,cp,modern,target,out=sys.argv[1:]
j,modern,target,out=(Path(x).resolve() for x in (j,modern,target,out))
out.mkdir(mode=0o700)
def h(b):return hashlib.sha256(b).hexdigest()
SOURCE_ENVELOPE={'build.gradle': 'plugins {\n    id \'net.minecraftforge.gradle\' version \'[6.0,6.2)\'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"\n}\n', 'gradle.properties': 'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n', 'gradle/wrapper/gradle-wrapper.properties': 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
def files(root):return {x.relative_to(root).as_posix():h(x.read_bytes()) for x in root.rglob('*') if x.is_file()}
def run(label,member='false',how='port',reject='',fixture='heath'):
 src=out/(label+'-src');stage=out/(label+'-staged');dest=out/(label+'-out')
 src.mkdir();st=f'src/main/java/scoped/{fixture}/DryFactory.java'
 for rel,s in SOURCE_ENVELOPE.items():
  f=src/rel; f.parent.mkdir(parents=True,exist_ok=True);f.write_text(s)

 f=src/st;f.parent.mkdir(parents=True)
 t=('.155F','.4F') if fixture=='heath' else ('1.0F','0.0F')
 # Keep authored expressions and non-climate fields byte-for-byte in both views.
 body='''package scoped.%s;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.MobSpawnSettings;
public final class DryFactory {
 public static Biome create() {
   return new Biome.BiomeBuilder().HAS_DRY
        .temperature(%s).downfall(%s)
        .temperatureAdjustment(Biome.TemperatureModifier.NONE)
        .generationSettings(BiomeGenerationSettings.EMPTY).mobSpawnSettings(MobSpawnSettings.EMPTY)
        .specialEffects(new BiomeSpecialEffects.Builder().fogColor(64).waterColor(11).waterFogColor(91).skyColor(10).build())
        .build();
 }
}
'''%(fixture,*t)
 old=body.replace('HAS_DRY','hasPrecipitation('+member+')')
 new=body.replace('HAS_DRY','precipitation(net.minecraft.world.level.biome.Biome.Precipitation.NONE)')
 if member=='missing':
  old=body.replace('.HAS_DRY','')
 if member=='escape':
  old=old.replace('hasPrecipitation(escape)','hasPrecipitation(false)').replace('.temperature('+t[0]+')','.clone().temperature('+t[0]+')')
 if member=='duplicate':
  old=old.replace('hasPrecipitation(duplicate)','hasPrecipitation(false).hasPrecipitation(true)')
 if label=='drifted-stage':new=new.replace('.fogColor(64)','.fogColor(65)')
 f.write_text(old);shutil.copytree(src,stage)
 (stage/st).write_text(new)
 sourcefiles=files(src);stagefiles=files(stage)
 profile=out/(label+'.tsv')
 profile.write_text('\n'.join(['profile\tPUBLISHER_1201_TO_FORGE_435_LITERAL_DRY_CLIMATE',*['file\t'+v+'\t'+k for k,v in sorted(sourcefiles.items())],
  'staged\t'+str(stage),'modern-classpath\t'+str(modern),'target-classpath\t'+str(target)])+'\n')
 report=out/(label+'.json')
 cmd=[j,'-XX:+PerfDisableSharedMem','-Xmx384m','-cp',cp,'com.modporter.cli.MainKt','analyze' if how in ('analyze','default') else 'port',
      '--src',src,'--from','forge@1.20.1','--to','forge@1.19.2','--experimental','--rule-report',report]
 if how!='default':cmd+=['--route-rule-inputs',profile]
 if how in ('port','dry-run'):cmd+=['--out',dest,'--offline','--no-resolve-deps']
 if how=='dry-run':cmd+=['--dry-run']
 result=subprocess.run(cmd,capture_output=True,timeout=80);raw=result.stdout+result.stderr
 (out/(label+'.raw')).write_bytes(raw)
 assert files(src)==sourcefiles and files(stage)==stagefiles
 if reject:
  assert result.returncode==1 and not dest.exists() and not report.exists() and reject.encode() in raw,(label,result.returncode,raw.decode())
 else:
  assert result.returncode==0 and report.exists(),(label,result.returncode,raw.decode())
  if how=='port':
   assert (dest/st).read_text()==new
   assert 'forge_version=43.5.0' in (dest/'gradle.properties').read_text()
  else: assert not dest.exists()
  doc=json.loads(report.read_bytes()); print('report',label, h(report.read_bytes()), re.findall(r'"ruleId":"forge1192-reviewed-literal-dry-climate"',json.dumps(doc,separators=(',',':'))).__len__(),flush=True)
 print(label,result.returncode,h(raw),flush=True)
run('first-port')
run('second-port',fixture='dryvale')
run('first-analyze',how='analyze')
run('unconfigured',how='default')
run('dry-run',how='dry-run')
for label,member in [('true','true'),('dynamic','Boolean.getBoolean("weather")'),('missing','missing'),('duplicate','duplicate'),('escaped','escape')]:
 run(label,member=member,reject='one explicit direct native false')
run('drifted-stage',reject='Staged dry climate bytes differ')
