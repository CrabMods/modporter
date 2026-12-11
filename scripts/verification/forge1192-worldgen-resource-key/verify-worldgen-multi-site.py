import hashlib,json,os,re,subprocess,sys
from pathlib import Path
d,J=map(Path,sys.argv[1:3]); old,new=sys.argv[3:5]; m,t,md,td,j=map(Path,sys.argv[5:])
d.mkdir()
def hash(p):return hashlib.sha256(p.read_bytes()).hexdigest()
def graph(p):return {str(f.relative_to(p)):hash(f) for f in sorted(p.rglob('*')) if f.is_file()}
profile='PUBLISHER_1201_TO_FORGE_435_WORLDGEN_RESOURCE_KEY'
rid='forge1192-reviewed-worldgen-resource-key'
intro='package probe;\nimport net.minecraft.resources.ResourceLocation;\n'
source_a=intro+'import net.minecraft.core.registries.Registries;\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.world.level.levelgen.DensityFunction;\nclass Probe { ResourceKey<DensityFunction> key(ResourceLocation id){ return ResourceKey.create(Registries.DENSITY_FUNCTION, /* preserve */ id); } }\n'
source_b=intro+'import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;\nclass Probe { net.minecraft.resources.ResourceKey<NoiseGeneratorSettings> key(ResourceLocation id){ return net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.NOISE_SETTINGS, id); } }\n'
source_a=source_a.replace('package probe;\nimport net.minecraft.resources.ResourceLocation;\n','package probe;\n').replace('import net.minecraft.core.registries.Registries;\n','import net.minecraft.core.registries.Registries;\nimport net.minecraft.resources.ResourceLocation;\n')
def fixture(n,s):
 p=d/('input-'+n)
 f=p/'src/main/java/probe/Probe.java'; f.parent.mkdir(parents=True); f.write_text(s)
 g=p/'gradle/wrapper';g.mkdir(parents=True)
 (p/'build.gradle').write_text("""plugins {
    id 'net.minecraftforge.gradle' version '[6.0,6.2)'
}
minecraft {
    mappings channel: mapping_channel, version: mapping_version
}
dependencies {
    minecraft "net.minecraftforge:forge:@{minecraft_version}-@{forge_version}"
}
""".replace('@',chr(36)))
 (p/'gradle.properties').write_text('minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n')
 (g/'gradle-wrapper.properties').write_text('distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n')
 return p,f
def config(n,p,bad=False):
 q=d/(n+'.tsv')
 rows=['profile\t'+profile]+['source\t'+v+'\t'+k for k,v in graph(p).items()]
 for kind, libs in [('modern',[t if bad else m,md,j]),('target',[t,td,j])]:
  rows.extend(kind+'\t'+hash(a)+'\t'+str(a) for a in libs)
 q.write_text('\n'.join(rows)+'\n'); return q
env={k:v for k,v in os.environ.items() if not k.startswith('MODPORTER_FORGE1192_') and k not in {'CLASSPATH','JAVA_TOOL_OPTIONS','JDK_JAVA_OPTIONS','_JAVA_OPTIONS'}}
def proc(argv,name):
 p=d/(name+'.raw.log')
 with p.open('xb') as out: n=subprocess.run(argv,env=env,stdout=out,stderr=subprocess.STDOUT,timeout=100).returncode
 print(name,n,hash(p),flush=True);return n,p
def cli(n,p,cp=new,manifest=None,mode='analyze'):
 out=d/(n+'.out'); rep=d/(n+'.json'); human=d/(n+'.md'); orig=graph(p)
 cmd=[str(J/'java'),'-Xmx430m','-XX:+UseSerialGC','-XX:ActiveProcessorCount=2','-cp',cp,'com.modporter.cli.MainKt','analyze' if mode=='analyze' else 'port','--src',str(p),'--from','forge@1.20.1','--to','forge@1.19.2','--experimental','--rule-report',str(rep),'--report',str(human)]
 if mode!='analyze':cmd+=['--out',str(out),'--offline','--no-resolve-deps']
 if mode=='dry':cmd+=['--dry-run']
 if manifest:cmd+=['--route-rule-inputs',str(manifest)]
 n,raw=proc(cmd,n)
 assert graph(p)==orig
 return n,rep,human,raw,out
def counts(q,c):
 rs=[x for p in json.loads(q.read_text())['passes'] for x in p['rules'] if x['ruleId']==rid]
 assert len(rs)==1 and rs[0]['registered'] and tuple(rs[0][k] for k in ['changes','accepted','refused','fallbacks'])==c,rs

multi="""package probe;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
class Probe {
 ResourceKey<DensityFunction> density(ResourceLocation here) {
  return ResourceKey.create(Registries.DENSITY_FUNCTION, /* untouched first */ next(here,3));
 }
 ResourceKey<NoiseGeneratorSettings> noise(ResourceLocation here) {
  return net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.NOISE_SETTINGS, /* untouched second */ next(here,7));
 }
 ResourceKey<DensityFunction> duplicateRole(ResourceLocation here) {
  return ResourceKey.create(Registries.DENSITY_FUNCTION, next(here,11));
 }
 private ResourceLocation next(ResourceLocation here,int value) { java.util.Objects.requireNonNull(here, String.valueOf(value)); return here; }
}
"""
p,f=fixture('multi-closed-one-file',multi)
before=cli('new-multi-default-before',p,old)
after=cli('new-multi-default-after',p)
assert before[0]==after[0]==0 and before[1].read_bytes()==after[1].read_bytes() and rid not in after[1].read_text()
run=cli('new-multi-ordinary-port',p,manifest=config('multi',p),mode='apply')
assert run[0]==0,run[3].read_text()
counts(run[1],(1,1,0,0))
assert '3 separately certified native worldgen key factories' in run[2].read_text()
exact=multi.replace('import net.minecraft.core.registries.Registries;\n','').replace('net.minecraft.core.registries.Registries.NOISE_SETTINGS','net.minecraft.core.Registry.NOISE_GENERATOR_SETTINGS_REGISTRY').replace('Registries.DENSITY_FUNCTION','net.minecraft.core.Registry.DENSITY_FUNCTION_REGISTRY')
q=run[4]/'src/main/java/probe/Probe.java'
assert q.read_text()==exact
work=d/'independent-target-classes'
n,log=proc([str(J/'javac'),'--release','17','-Xlint:all','-classpath',os.pathsep.join(map(str,[t,td,j])),'-d',str(work),str(q)],'new-multi-target-javac')
assert n==0,log.read_text()
n,log=proc([str(J/'javap'),'-classpath',str(work),'-c','probe.Probe'],'new-multi-target-javap')
text=log.read_text()
assert n==0 and text.count('Registry.DENSITY_FUNCTION_REGISTRY:')==2 and text.count('Registry.NOISE_GENERATOR_SETTINGS_REGISTRY:')==1
assert text.count('Method next:')==3 and text.count('ResourceKey.create:')==3
for body in re.split(r'\n  net.minecraft.resources.ResourceKey[^;]+;\n',text)[1:]:
 assert body.index('getstatic')<body.index('Method next:')<body.index('ResourceKey.create:')
def no_partial(name, project, expected):
 bad=cli(name,project,manifest=config(name,project),mode='apply')
 assert bad[0]!=0,bad[3].read_text()
 for src,content in expected.items():
  q=bad[4]/src
  assert not q.exists() or q.read_text()==content
 return bad
shadow=multi.replace('class Probe {','class Probe extends Carrier {')
p,f=fixture('mixed-authenticated-and-value-factory',shadow)
(p/'src/main/java/probe/Carrier.java').write_text('package probe; class Carrier { static net.minecraft.core.registries.Registries Registries; }\n')
bad=no_partial('entire-mixed-batch-refused',p,{'src/main/java/probe/Probe.java':shadow})
assert 'value instead of its native type' in bad[3].read_text()
p,f=fixture('multiple-files-still-held',multi)
separate=source_b.replace('class Probe {','class Other {')
(p/'src/main/java/probe/Other.java').write_text(separate)
bad=no_partial('multiple-files-no-apply',p,{'src/main/java/probe/Probe.java':multi,'src/main/java/probe/Other.java':separate})
assert 'must contain supported native registry-key sites in exactly one Java file' in bad[3].read_text()
print('WORLDGEN_MULTI_PORT_EXACT_THREE_SITES_SAME_FILE_REAL_TARGET_ABI_AND_ATOMIC_REFUSALS')
