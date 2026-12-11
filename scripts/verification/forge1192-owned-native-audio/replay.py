"""Normal read-only review for exactly owned variable-range native audio; starts no game."""
import hashlib,json,os,shutil,subprocess,sys
from pathlib import Path
if len(sys.argv)!=6:
 raise SystemExit("usage: replay.py JAVA MODPORTER_CLASSPATH MODERN_AUDIO_TSV TARGET_AUDIO_TSV FRESH_OUT")
java,cp,modern,target_manifest,out=sys.argv[1:]
java,modern,target_manifest,out=(Path(v).resolve() for v in (java,modern,target_manifest,out))
out.mkdir(mode=0o700)
SOURCE={'gradle.properties': 'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n', 'build.gradle': 'plugins {\n    id \'net.minecraftforge.gradle\' version \'[6.0,6.2)\'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"\n}\n', 'gradle/wrapper/gradle-wrapper.properties': 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
rule='forge1192-reviewed-owned-variable-sound'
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
 key='sky' if which=='alpha' else 'surface/quiet'
 reg='OWNER' if which=='alpha' else 'SOUND_TABLE'
 sound='SOUND' if which=='alpha' else 'QUIET_EVENT'
 fn='entry' if which=='alpha' else 'audible'
 p=f'''package scoped.{which};
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.*;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
@Mod("{which}music")
public final class NativeMusic {{
 private static final DeferredRegister<SoundEvent> {reg}=DeferredRegister.create(ForgeRegistries.SOUND_EVENTS,"{which}music");
 private static final RegistryObject<SoundEvent> {sound}={reg}.register("{key}",()->SoundEvent.createVariableRangeEvent(new ResourceLocation("{which}music","{key}")));
 public NativeMusic(){{ {reg}.register(FMLJavaModLoadingContext.get().getModEventBus()); }}
 private static Music {fn}(){{return Musics.createGameMusic({sound}.getHolder().orElseThrow());}}
}}
'''
 target=p.replace('SoundEvent.createVariableRangeEvent(', 'new net.minecraft.sounds.SoundEvent(').replace('.getHolder().orElseThrow()', '.getHolder().orElseThrow().value()')
 if branch=='fixed':
  p=p.replace('createVariableRangeEvent(','createFixedRangeEvent(').replace(f'"{key}")));',f'"{key}"),3.25f));')
 if branch=='alias':p=p.replace(f'new ResourceLocation("{which}music","{key}")',f'new ResourceLocation("{which}music","somewhere_else")')
 if branch=='opaque':p=p.replace('().orElseThrow()', '().orElseThrow(IllegalStateException::new)')
 if branch=='public':p=p.replace('private static Music', 'public static Music')
 if branch=='drift':target=target.replace(f'new ResourceLocation("{which}music","{key}")',f'new ResourceLocation("{which}music","changed")')
 (src/rel).write_text(p)
 shutil.copytree(src,stage)
 (stage/rel).write_text(target)
 source=files(src);before=files(stage)
 inputs=out/(label+'.tsv'); inputs.write_text('\n'.join(['profile\tPUBLISHER_1201_TO_FORGE_435_OWNED_AUDIO_ANALYSIS_ONLY',
  *['file\t'+v+'\t'+k for k,v in sorted(source.items())],
  'staged\t'+str(stage),'modern-classpath\t'+str(modern),'target-classpath\t'+str(target_manifest)])+'\n')
 report=out/(label+'.report.json')
 cmd=[java,'-XX:+PerfDisableSharedMem','-Xmx384m','-cp',cp,'com.modporter.cli.MainKt','port' if branch in ('apply','dry') else 'analyze',
   '--src',src,'--from','forge@1.20.1','--to','forge@1.19.2','--experimental','--rule-report',report]
 if branch!='default':cmd+=['--route-rule-inputs',inputs]
 if branch in ('apply','dry'):cmd+=['--out',dest,'--offline','--no-resolve-deps']
 if branch=='dry':cmd+=['--dry-run']
 p1=subprocess.run(cmd,capture_output=True,timeout=90);raw=p1.stdout+p1.stderr;(out/(label+'.raw')).write_bytes(raw)
 assert files(src)==source and files(stage)==before and not dest.exists()
 refused=dict(alias='Alias key',fixed='createVariableRangeEvent',opaque='orElseThrow',public='Public, dynamic',drift='Staged source differs',apply='analysis-only and cannot Port')
 if branch in refused:
  assert p1.returncode==1 and refused[branch].encode() in raw and not report.exists(),(label,p1.returncode,raw.decode())
 else:
  assert p1.returncode==0 and report.exists(),(label,p1.returncode,raw.decode())
  row=list(walk(json.loads(report.read_bytes())))
  assert (not row if branch=='default' else row and row[0]['accepted']==1 and row[0]['changes']==0),(label,row)
 print(label,p1.returncode,sha(raw),flush=True)
one('alpha')
one('beta','beta')
one('default',branch='default')
one('dry',branch='dry')
for branch in ('alias','fixed','opaque','public','drift','apply'):
 one(branch,branch=branch)
