"""Normal read-only review for exactly owned variable-range native audio; starts no game."""
import hashlib,json,os,shutil,subprocess,sys
from pathlib import Path
if len(sys.argv)!=6:
 raise SystemExit("usage: replay.py JAVA MODPORTER_CLASSPATH MODERN_AUDIO_TSV TARGET_AUDIO_TSV FRESH_OUT")
java,cp,modern,target_manifest,out=sys.argv[1:]
java,modern,target_manifest,out=(Path(v).resolve() for v in (java,modern,target_manifest,out))
out.mkdir(mode=0o700)
SOURCE={'gradle.properties': 'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n', 'build.gradle': 'plugins {\n    id \'net.minecraftforge.gradle\' version \'[6.0,6.2)\'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"\n}\n', 'gradle/wrapper/gradle-wrapper.properties': 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
rule='forge1192-reviewed-variable-sound-factory'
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
 reg='OWNER' if which=='alpha' else 'SOUND_TABLE'
 factory=(f'new ResourceLocation("{which}music", key)' if which=='alpha' else 'prefix(key)')
 extra='' if which=='alpha' else f' static ResourceLocation prefix(String key) {{return new ResourceLocation("{which}music",key);}}'
 p=f'''package scoped.{which};
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;
public final class NativeMusic {{
 private static final DeferredRegister<SoundEvent> {reg}=DeferredRegister.create(ForgeRegistries.SOUND_EVENTS,"{which}music");
 {extra}
 private static RegistryObject<SoundEvent> entry(String key) {{
   return {reg}.register(key,()->SoundEvent.createVariableRangeEvent({factory}));
 }}
}}
'''
 ordinal=0
 if which=='gamma':
  p=p.replace('   return ',r'   String \u0024modporter$soundLocation0 = key;'+'\n   return ',1)
  ordinal=1
 selected=f'$modporter$soundLocation{ordinal}'
 target=p.replace(f'SoundEvent.createVariableRangeEvent({factory})',
  '{ '+f'net.minecraft.resources.ResourceLocation {selected} = ({factory}); return new net.minecraft.sounds.SoundEvent({selected});'+' }')
 if branch=='reference':p=p.replace(f'()->SoundEvent.createVariableRangeEvent({factory})','SoundEvent::createVariableRangeEvent')
 if branch=='expression':p=p.replace(f'()->SoundEvent.createVariableRangeEvent({factory})',f'()->{{return SoundEvent.createVariableRangeEvent({factory});}}')
 if branch=='fixed':p=p.replace('createVariableRangeEvent('+factory+')','createFixedRangeEvent('+factory+',3.25f)')
 if branch=='drift':target=target.replace('register(key,','register("oops",')
 if branch=='shadow':
  a=f' {reg}.register'
  x=f' private static final DeferredRegister<SoundEvent> {reg}=DeferredRegister.create(ForgeRegistries.SOUND_EVENTS,"{which}music");'
  y=f' private static final Mimic {reg}=new Mimic();\n static final class Mimic {{ RegistryObject<SoundEvent> register(String s, java.util.function.Supplier<SoundEvent> supplier){{return null;}}}}'
  p=p.replace(x,y);target=target.replace(x,y)
 (src/rel).write_text(p)
 shutil.copytree(src,stage)
 (stage/rel).write_text(target)
 source=files(src);before=files(stage)
 inputs=out/(label+'.tsv'); inputs.write_text('\n'.join(['profile\tPUBLISHER_1201_TO_FORGE_435_VARIABLE_SOUND_FACTORY',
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
 refused=dict(reference='Unsupported variable sound consumer',fixed='No bounded direct',
              expression='Unsupported variable sound consumer',shadow='unproved binary source member',
              drift='Staged variable sound factory bytes differ')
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
one('alpha')
one('beta','beta')
one('gamma-escaped-local','gamma')
one('default',branch='default')
one('dry',branch='dry')
one('analyze',branch='analyze')
for branch in ('reference','expression','fixed','shadow','drift'):
 one(branch,branch=branch)
