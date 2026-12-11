import hashlib,json,os,re,subprocess,sys
from pathlib import Path
d,J=map(Path,sys.argv[1:3]); old,new=sys.argv[3:5]; m,t,md,td,j=map(Path,sys.argv[5:])
d.mkdir()
def hash(p):return hashlib.sha256(p.read_bytes()).hexdigest()
def graph(p):return {str(f.relative_to(p)):hash(f) for f in sorted(p.rglob('*')) if f.is_file()}
profile='PUBLISHER_1201_TO_FORGE_435_CHUNK_CODEC_DEFERRED_REGISTER'
rid='forge1192-reviewed-chunk-codec-register'

intro="""package probe;
import com.mojang.serialization.Codec;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.resources.ResourceKey;
import net.minecraft.core.Registry;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraftforge.registries.DeferredRegister;
"""
line='import net.minecraft.core.registries.Registries;\n'
source_a=intro+line+"""class Probe {
 private static String namespace(){return "probe";}
 static DeferredRegister<Codec<? extends ChunkGenerator>> owner() {
  return DeferredRegister.create(Registries.CHUNK_GENERATOR, /* keep */ namespace());
 }
}
"""
source_b=intro+"""class Probe {
 static net.minecraftforge.registries.DeferredRegister<Codec<? extends ChunkGenerator>> owner() {
  return net.minecraftforge.registries.DeferredRegister.create(net.minecraft.core.registries.Registries.CHUNK_GENERATOR, "probe");
 }
}
"""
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

a,af=fixture('short-canonical',source_a); b,bf=fixture('full-canonical',source_b)
for tag,p,src,qual in [('short',a,source_a,'Registries'),('full',b,source_b,'net.minecraft.core.registries.Registries')]:
 before=cli(tag+'-unconfigured-before',p,old); after=cli(tag+'-unconfigured-after',p)
 assert before[0]==after[0]==0 and before[1].read_bytes()==after[1].read_bytes() and rid not in after[1].read_text()
 run=cli(tag+'-normal-port',p,manifest=config(tag,p),mode='apply')
 assert run[0]==0,run[3].read_text()
 counts(run[1],(1,1,0,0))
 assert 'One canonical type-qualified native DeferredRegister' in run[2].read_text()
 out=run[4]/'src/main/java/probe/Probe.java'
 expected=src.replace(line,'').replace(qual+'.CHUNK_GENERATOR','net.minecraft.core.Registry.CHUNK_GENERATOR_REGISTRY')
 assert out.read_text()==expected
 classes=d/(tag+'-target-classes')
 status,log=proc([str(J/'javac'),'--release','17','-Xlint:all','-classpath',os.pathsep.join(map(str,[t,td,j])),'-d',str(classes),str(out)],tag+'-target-javac'); assert status==0,log.read_text()
 status,log=proc([str(J/'javap'),'-classpath',str(classes),'-c','probe.Probe'],tag+'-target-javap')
 txt=log.read_text(); call='DeferredRegister.create:(Lnet/minecraft/resources/ResourceKey;Ljava/lang/String;)'
 assert status==0 and 'Registry.CHUNK_GENERATOR_REGISTRY:' in txt and call in txt,txt
 if tag=='short': assert txt.index('Registry.CHUNK_GENERATOR_REGISTRY:')<txt.index('Method namespace:')<txt.index(call)
def refuse(name,p,c,message):
 r=cli(name,p,manifest=c,mode='apply')
 q=r[4]/'src/main/java/probe/Probe.java'
 assert r[0]!=0 and (not q.exists() or q.read_bytes()==(p/'src/main/java/probe/Probe.java').read_bytes()),r[3].read_text()
 assert message in r[3].read_text(),r[3].read_text()
 return r
k,_=fixture('dynamic-same-nominal-role',source_a.replace('Registries.CHUNK_GENERATOR, /* keep */ namespace()', 'choose(), /* keep */ namespace()').replace(' private static String namespace()', ' private static ResourceKey<Registry<Codec<? extends ChunkGenerator>>> choose(){return Registries.CHUNK_GENERATOR;}\n private static String namespace()'))
refuse('dynamic-same-nominal-held',k,config('dynamic',k),'must contain one canonical native DeferredRegister site')
q,_=fixture('factory-value-qualifier',source_a.replace('class Probe {','class Probe extends Carrier {'))
(q/'src/main/java/probe/Carrier.java').write_text('package probe; class Carrier { static net.minecraftforge.registries.DeferredRegister<?> DeferredRegister; }\n')
res=refuse('value-factory-held',q,config('value',q),'value instead of its native type');counts(res[1],(0,0,1,0))
res=refuse('wrong-sdk-held',a,config('bad-pin',a,True),'unpinned ChunkGenerator codec registration classpath');counts(res[1],(0,0,1,0))
d0=cli('dry-no-output',a,manifest=config('dry',a),mode='dry');assert d0[0]==0 and not d0[4].exists()
s,i=fixture('stale-closed-graph',source_a);c=config('stale',s);i.write_text(source_a+'\n')
refuse('stale-no-write',s,c,'Reviewed Java hashes or exact compiler inputs are incomplete')
print('CHUNK_CODEC_CANONICAL_NORMAL_PORT_2_REAL_TARGET_ABIS_NEW_NEGATIVE_CONTROLS_NO_DEFAULT_CHANGE_PASS')
