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
a,af=fixture('density',source_a);b,bf=fixture('noise',source_b)
for tag,p,code,owner,role,target_field in [
    ('density',a,source_a,'Registries','DENSITY_FUNCTION','DENSITY_FUNCTION_REGISTRY'),
    ('noise',b,source_b,'net.minecraft.core.registries.Registries','NOISE_SETTINGS','NOISE_GENERATOR_SETTINGS_REGISTRY'),
]:
 before=cli(tag+'-before',p,old); after=cli(tag+'-default',p)
 assert before[0]==after[0]==0 and before[1].read_bytes()==after[1].read_bytes()
 assert rid not in after[1].read_text()
 run=cli(tag+'-actual-port',p,manifest=config(tag,p),mode='apply')
 assert run[0]==0,run[3].read_text()
 counts(run[1],(1,1,0,0))
 emitted=code.replace('import net.minecraft.core.registries.Registries;\n','').replace(owner+'.'+role,'net.minecraft.core.Registry.'+target_field)
 output=run[4]/'src/main/java/probe/Probe.java'
 assert output.read_text()==emitted
 work=d/('independent-javac-'+tag);work.mkdir()
 status,log=proc([str(J/'javac'),'--release','17','-Xlint:all','-classpath',os.pathsep.join(map(str,[t,td,j])),'-d',str(work),str(output)],tag+'-ordinary-javac')
 assert status==0,log.read_text()
 status,log=proc([str(J/'javap'),'-classpath',str(work),'-c','probe.Probe'],tag+'-javap')
 assert status==0 and 'ResourceKey.create:' in log.read_text() and 'Registry.'+target_field+':' in log.read_text()
dry=cli('supplier-dry',a,manifest=config('dry',a),mode='dry')
assert dry[0]==0 and not dry[4].exists()
bad=cli('wrong-pinned-owner',a,manifest=config('bad-pin',a,True))
assert bad[0]!=0 and not bad[4].exists();counts(bad[1],(0,0,1,0))
v,_=fixture('value-qualifier',source_a.replace('class Probe {','class Probe extends Carrier {'))
(v/'src/main/java/probe/Carrier.java').write_text('package probe; class Carrier { static net.minecraft.core.registries.Registries Registries; }\n')
bad=cli('inherited-value-selector',v,manifest=config('value',v))
assert bad[0]!=0 and 'value instead of its native type' in bad[3].read_text();counts(bad[1],(0,0,1,0))
q,_=fixture('lookup-held',source_a.replace('ResourceKey.create(Registries.DENSITY_FUNCTION, /* preserve */ id)','java.util.Objects.requireNonNull(Registries.DENSITY_FUNCTION)'))
bad=cli('arbitrary-invocation-held',q,manifest=config('lookup-held',q))
assert bad[0]!=0 and 'must contain exactly one' in bad[3].read_text()
s,sf=fixture('stale',source_a); c=config('stale',s); sf.write_text(source_a+'\n')
bad=cli('stale-graph',s,manifest=c)
assert bad[0]!=0 and not bad[1].exists() and not bad[4].exists()

escaped=source_a.replace(' } }\n',' } Class<?> observed(){return '+chr(92)+'u0052egistries.class;} }\n')
p,probe=fixture('escaped-unicode-other-import-use',escaped)
(p/'src/main/java/probe/Alias.java').write_text('package probe; class Registries {}\n')
bad=cli('escaped-import-no-rebinding',p,manifest=config('escape',p),mode='apply')
q=bad[4]/'src/main/java/probe/Probe.java'
assert bad[0]!=0 and (not q.exists() or q.read_bytes()==probe.read_bytes())
assert 'must contain supported native registry-key sites in exactly one Java file' in bad[3].read_text()
print('WORLDGEN_RESOURCE_KEY_EXPLICIT_NORMAL_PORT_TWO_INDEPENDENT_INPUTS_DEFAULT_UNCHANGED_PASS')
