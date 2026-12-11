import hashlib,json,os,re,subprocess,sys
from pathlib import Path
d,J=map(Path,sys.argv[1:3]); old,new=sys.argv[3:5]; m,t,md,td,j=map(Path,sys.argv[5:])
d.mkdir()
def hash(p):return hashlib.sha256(p.read_bytes()).hexdigest()
def graph(p):return {str(f.relative_to(p)):hash(f) for f in sorted(p.rglob('*')) if f.is_file()}
profile='PUBLISHER_1201_TO_FORGE_435_ITEM_AND_CHUNK_CODEC_FACTORIES'
rid='forge1192-reviewed-canonical-registry-factory-composition'



intro="""package probe;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraftforge.registries.DeferredRegister;
import com.mojang.serialization.Codec;
"""
line='import net.minecraft.core.registries.Registries;\n'
selectors={"ITEM":"Registries.ITEM","CHUNK_GENERATOR":"net.minecraft.core.registries.Registries.CHUNK_GENERATOR"}
a_body=""" public static TagKey<Item> item(ResourceLocation id) {
   return TagKey.create(ITEM_ROLE, /* location preserved */ material(id));
 }
"""
b_body=""" public static DeferredRegister<Codec<? extends ChunkGenerator>> codec(String namespace) {
   return net.minecraftforge.registries.DeferredRegister.create(CHUNK_ROLE, /* namespace preserved */ owner(namespace));
 }
"""
helpers=""" private static ResourceLocation material(ResourceLocation id){return id;}
 private static String owner(String namespace){return namespace;}
"""
def program(a,b,direct=True):
 begin=intro+(line if direct else "")+"public class Probe {\n"
 owner="Registries" if direct else "net.minecraft.core.registries.Registries"
 return (begin+a+b+helpers+"}\n").replace("ITEM_ROLE",owner+".ITEM").replace("CHUNK_ROLE","net.minecraft.core.registries.Registries.CHUNK_GENERATOR")
source_a=program(a_body,b_body)
source_b=program(b_body,a_body,direct=False)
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


refs=[
("net.minecraft.core.registries.Registries.CHUNK_GENERATOR","net.minecraft.core.Registry.CHUNK_GENERATOR_REGISTRY"),
("net.minecraft.core.registries.Registries.ITEM","net.minecraft.core.Registry.ITEM_REGISTRY"),
("Registries.ITEM","net.minecraft.core.Registry.ITEM_REGISTRY"),
]
a,af=fixture('import-plus-fqn',source_a); b,bf=fixture('all-fqn-reversed-order',source_b)
for case,p,code in [('mixed',a,source_a),('reverse',b,source_b)]:
 before=cli(case+'-before-default',p,old); after=cli(case+'-after-default',p)
 assert before[0]==after[0]==0 and before[1].read_bytes()==after[1].read_bytes()
 assert rid not in after[1].read_text()
 ach=cli(case+'-real-port',p,manifest=config(case,p),mode='apply')
 assert ach[0]==0,ach[3].read_text(); counts(ach[1],(1,1,0,0))
 report=ach[2].read_text(); assert 'Two separately authenticated canonical native factories' in report and '4 original and 4 target ABI spans.' in report
 expected=code.replace(line,'')
 for previous,new in refs: expected=expected.replace(previous,new)
 out=ach[4]/'src/main/java/probe/Probe.java'; assert out.read_text()==expected
 cls=d/(case+'-target-classes')
 n,log=proc([str(J/'javac'),'--release','17','-Xlint:all','-classpath',os.pathsep.join(map(str,[t,td,j])),'-d',str(cls),str(out)],case+'-target-javac')
 assert n==0,log.read_text()
 n,log=proc([str(J/'javap'),'-classpath',str(cls),'-c','probe.Probe'],case+'-target-javap')
 text=log.read_text(); assert n==0
 item='TagKey.create:(Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/resources/ResourceLocation;)'
 chunk='DeferredRegister.create:(Lnet/minecraft/resources/ResourceKey;Ljava/lang/String;)'
 assert text.index('Registry.ITEM_REGISTRY:')<text.index('Method material:')<text.index(item)
 assert text.index('Registry.CHUNK_GENERATOR_REGISTRY:')<text.index('Method owner:')<text.index(chunk)
 print('COMPOSED_TARGET_FILE_SHA256',case,hash(out))
def reject(name,project,manifest,message):
 r=cli(name,project,manifest=manifest,mode='apply')
 assert r[0]!=0 and message in r[3].read_text(),r[3].read_text()
 for p in project.glob('src/main/java/**/*.java'):
  q=r[4]/p.relative_to(project)
  assert not q.exists() or q.read_bytes()==p.read_bytes()
 return r
bad=source_a.replace('public class Probe {','public class Probe extends Carrier {')
p,_=fixture('one-native-role-plus-spoofed-factory',bad)
(p/'src/main/java/probe/Carrier.java').write_text('package probe; class Carrier { static net.minecraft.tags.TagKey<net.minecraft.world.item.Item> TagKey; }\n')
reject('no-partial-on-inherited-factory-value',p,config('mixed-owner',p),'value instead of its native type')
p,_=fixture('split-source-boundary',program(a_body,''))
(p/'src/main/java/probe/Other.java').write_text(program('',b_body,False).replace('public class Probe','public class Other'))
reject('no-multifile-write',p,config('split',p),'requires an ITEM factory and a ChunkGenerator codec factory in the same Java file')
p,_=fixture('extra-disallowed-role',source_a.replace(' private static ResourceLocation material', ' static Object other(){return Registries.BLOCK;}\n private static ResourceLocation material'))
reject('extra-role-no-partial',p,config('other-role',p),'requires an ITEM factory and a ChunkGenerator codec factory in the same Java file')
r=reject('wrong-composed-pins',a,config('wrong-pin',a,True),'unpinned canonical registry composition classpath');counts(r[1],(0,0,1,0))
dry=cli('dry-no-write',a,manifest=config('dry',a),mode='dry')
assert dry[0]==0 and not dry[4].exists()
print('FRONT_TO_BACK_COMPOSED_SAME_FILE_2_NATIVE_FACTORIES_NORMAL_PORT_ABI_AND_ATOMIC_REFUSALS')
