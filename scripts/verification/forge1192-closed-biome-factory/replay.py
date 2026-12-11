"""Ordinary Linux CLI smoke test for explicit biome Analyze; never starts native Forge."""
import hashlib,json,subprocess,sys
from pathlib import Path
if len(sys.argv)!=7:
 raise SystemExit("usage: replay.py JAVA MODPORTER_CLASSPATH MODERN_MANIFEST TARGET_MANIFEST RUNTIME_NAMED OUT")
java,cp,modern_manifest,target_manifest,bridge,out=sys.argv[1:]
java,modern_manifest,target_manifest,bridge,out=tuple(Path(x).resolve() for x in (java,modern_manifest,target_manifest,bridge,out))
out.mkdir(mode=0o700)
ENVELOPE={'build.gradle': 'plugins {\n    id \'net.minecraftforge.gradle\' version \'[6.0,6.2)\'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"\n}\n', 'gradle.properties': 'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n', 'gradle/wrapper/gradle-wrapper.properties': 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
FIXTURES={('alpha', 'modern'): 'package scope.alpha;\nimport java.util.Map;\nimport net.minecraft.core.HolderLookup;\nimport net.minecraft.core.Registry;\nimport net.minecraft.core.RegistryAccess;\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.world.level.biome.BiomeGenerationSettings;\nimport net.minecraft.world.level.levelgen.GenerationStep;\nimport net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver;\nimport net.minecraft.world.level.levelgen.placement.PlacedFeature;\npublic final class Factory {\n public static BiomeGenerationSettings build(Registry<PlacedFeature> f, Registry<ConfiguredWorldCarver<?>> c,\n       ResourceKey<PlacedFeature> fKey, ResourceKey<ConfiguredWorldCarver<?>> cKey) {\n   var context = new RegistryAccess.ImmutableRegistryAccess(Map.of(net.minecraft.core.registries.Registries.PLACED_FEATURE,f,net.minecraft.core.registries.Registries.CONFIGURED_CARVER,c));\n   return (new BiomeGenerationSettings.Builder(context.lookupOrThrow(net.minecraft.core.registries.Registries.PLACED_FEATURE), context.lookupOrThrow(net.minecraft.core.registries.Registries.CONFIGURED_CARVER))).addFeature(GenerationStep.Decoration.VEGETAL_DECORATION, fKey).addCarver(GenerationStep.Carving.AIR, cKey).build();\n }\n}\n', ('alpha', 'target'): 'package scope.alpha;\nimport java.util.Map;\nimport net.minecraft.core.HolderLookup;\nimport net.minecraft.core.Registry;\nimport net.minecraft.core.RegistryAccess;\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.world.level.biome.BiomeGenerationSettings;\nimport net.minecraft.world.level.levelgen.GenerationStep;\nimport net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver;\nimport net.minecraft.world.level.levelgen.placement.PlacedFeature;\npublic final class Factory {\n public static BiomeGenerationSettings build(Registry<PlacedFeature> f, Registry<ConfiguredWorldCarver<?>> c,\n       ResourceKey<PlacedFeature> fKey, ResourceKey<ConfiguredWorldCarver<?>> cKey) {\n   var context = new RegistryAccess.ImmutableRegistryAccess(Map.of(net.minecraft.core.Registry.PLACED_FEATURE_REGISTRY,f,net.minecraft.core.Registry.CONFIGURED_CARVER_REGISTRY,c));\n   return (com.modporter.compat.forge1192.worldgen.ScopedBiomeLookup1192.ordered(context).builder()).addFeature(GenerationStep.Decoration.VEGETAL_DECORATION, fKey).addCarver(GenerationStep.Carving.AIR, cKey).build();\n }\n}\n', ('beta', 'modern'): 'package scope.beta;\nimport java.util.Map;\nimport net.minecraft.core.HolderLookup;\nimport net.minecraft.core.Registry;\nimport net.minecraft.core.RegistryAccess;\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.world.level.biome.BiomeGenerationSettings;\nimport net.minecraft.world.level.levelgen.GenerationStep;\nimport net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver;\nimport net.minecraft.world.level.levelgen.placement.PlacedFeature;\npublic final class Factory {\n public static BiomeGenerationSettings build(Registry<PlacedFeature> f, Registry<ConfiguredWorldCarver<?>> c,\n       ResourceKey<PlacedFeature> fKey, ResourceKey<ConfiguredWorldCarver<?>> cKey) {\n   var context = new RegistryAccess.ImmutableRegistryAccess(Map.of(net.minecraft.core.registries.Registries.PLACED_FEATURE,f,net.minecraft.core.registries.Registries.CONFIGURED_CARVER,c));\n   return (new BiomeGenerationSettings.Builder(context.lookupOrThrow(net.minecraft.core.registries.Registries.PLACED_FEATURE), context.lookupOrThrow(net.minecraft.core.registries.Registries.CONFIGURED_CARVER))).addCarver(GenerationStep.Carving.AIR, cKey).addFeature(GenerationStep.Decoration.VEGETAL_DECORATION, fKey).build();\n }\n}\n', ('beta', 'target'): 'package scope.beta;\nimport java.util.Map;\nimport net.minecraft.core.HolderLookup;\nimport net.minecraft.core.Registry;\nimport net.minecraft.core.RegistryAccess;\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.world.level.biome.BiomeGenerationSettings;\nimport net.minecraft.world.level.levelgen.GenerationStep;\nimport net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver;\nimport net.minecraft.world.level.levelgen.placement.PlacedFeature;\npublic final class Factory {\n public static BiomeGenerationSettings build(Registry<PlacedFeature> f, Registry<ConfiguredWorldCarver<?>> c,\n       ResourceKey<PlacedFeature> fKey, ResourceKey<ConfiguredWorldCarver<?>> cKey) {\n   var context = new RegistryAccess.ImmutableRegistryAccess(Map.of(net.minecraft.core.Registry.PLACED_FEATURE_REGISTRY,f,net.minecraft.core.Registry.CONFIGURED_CARVER_REGISTRY,c));\n   return (com.modporter.compat.forge1192.worldgen.ScopedBiomeLookup1192.ordered(context).builder()).addCarver(GenerationStep.Carving.AIR, cKey).addFeature(GenerationStep.Decoration.VEGETAL_DECORATION, fKey).build();\n }\n}\n'}
rule='forge1192-reviewed-closed-biome-factory'
def sha(v):return hashlib.sha256(v).hexdigest()
def inventory(root):return {x.relative_to(root).as_posix():sha(x.read_bytes()) for x in root.rglob('*') if x.is_file()}
def walk(x):
 if isinstance(x,dict):
  if x.get('ruleId')==rule:yield x
  for v in x.values():yield from walk(v)
 if isinstance(x,list):
  for v in x:yield from walk(v)
def one(name,fixture='alpha',alter=False,wrong=False,default=False,port=False,dry=False):
 src=out/(name+'-src'); stage=out/(name+'-stage')
 src.mkdir();st='src/main/java/scope/'+fixture+'/Factory.java'
 for rel,body in ENVELOPE.items():
  f=src/rel; f.parent.mkdir(parents=True,exist_ok=True);f.write_text(body)

 f=src/st;f.parent.mkdir(parents=True)
 f.write_text(FIXTURES[fixture,'modern'])
 import shutil
 shutil.copytree(src,stage)

 f=stage/st
 s=FIXTURES[fixture,'target'].encode()
 if alter:s=s.replace(b'GenerationStep.Carving.AIR',b'GenerationStep.Carving.LIQUID')
 f.write_bytes(s)
 before=inventory(src); staged=inventory(stage); profile=out/(name+'.tsv')
 profile.write_text('\n'.join([
  'profile\tPUBLISHER_1201_TO_FORGE_435_CLOSED_BIOME_FACTORY_ANALYSIS_ONLY',
  *['file\t'+h+'\t'+k for k,h in sorted(before.items())],
  'staged\t'+str(stage),'modern-classpath\t'+str(modern_manifest),
  'target-classpath\t'+str(target_manifest),
  'runtime-named\t'+str(target_manifest if wrong else bridge),
 ])+'\n')
 dest=out/(name+'-not-written')
 result=out/(name+'.json')
 args=[java,'-XX:+PerfDisableSharedMem','-Xmx384m','-cp',cp,'com.modporter.cli.MainKt',
       'port' if port else 'analyze','--src',src,'--from','forge@1.20.1','--to','forge@1.19.2','--experimental','--rule-report',result]
 if not default:args.extend(['--route-rule-inputs',profile])
 if port:args.extend(['--out',dest,'--offline','--no-resolve-deps'])
 if dry:args.append('--dry-run')
 p=subprocess.run(args,capture_output=True,timeout=90)
 raw=p.stdout+p.stderr;(out/(name+'.raw')).write_bytes(raw)
 assert not dest.exists() and inventory(src)==before and inventory(stage)==staged
 if alter or wrong or (port and not dry):
  expected='Staged source differs' if alter else 'Wrong immutable biome runtime' if wrong else 'analysis-only and cannot Port'
  assert p.returncode==1 and expected.encode() in raw and not result.exists(),(p.returncode,raw.decode())
 else:
  assert p.returncode==0 and result.exists(),(p.returncode,raw.decode())
  row=list(walk(json.loads(result.read_bytes())))
  if default:assert not row,row
  else:
   assert row,row
   print('RULE_COUNTERS',name,row,flush=True)
 print(name,p.returncode,sha(raw),flush=True)
one('alpha')
one('beta','beta')
one('unconfigured',default=True)
one('dry-run',port=True,dry=True)
one('apply-before-copy',port=True)
one('changed-stage',alter=True)
one('wrong-runtime',wrong=True)
