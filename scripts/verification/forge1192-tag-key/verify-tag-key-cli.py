import hashlib,json,os,re,subprocess,sys
from pathlib import Path
d,J=map(Path,sys.argv[1:3]); old,new=sys.argv[3:5]; m,t,md,td,j=map(Path,sys.argv[5:])
d.mkdir()
def hash(p):return hashlib.sha256(p.read_bytes()).hexdigest()
def graph(p):return {str(f.relative_to(p)):hash(f) for f in sorted(p.rglob('*')) if f.is_file()}
profile='PUBLISHER_1201_TO_FORGE_435_TAG_KEY_BLOCK_BIOME_ANALYSIS'
rid='forge1192-reviewed-tag-key-analysis'
intro='package probe;\nimport net.minecraft.resources.ResourceLocation;\n'
source_a=intro+'import net.minecraft.core.registries.Registries;\nimport net.minecraft.tags.TagKey;\nimport net.minecraft.world.level.block.Block;\nclass Probe { TagKey<Block> key(ResourceLocation id){return TagKey.create(Registries.BLOCK, /* preserve */ id);} }\n'
source_b=intro+'import net.minecraft.world.level.biome.Biome;\nclass Probe { net.minecraft.tags.TagKey<Biome> key(ResourceLocation id){return net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.BIOME, id);} }\n'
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
 assert not out.exists() and graph(p)==orig
 return n,rep,human,raw
def counts(q,c):
 rs=[x for p in json.loads(q.read_text())['passes'] for x in p['rules'] if x['ruleId']==rid]
 assert len(rs)==1 and rs[0]['registered'] and tuple(rs[0][k] for k in ['changes','accepted','refused','fallbacks'])==c,rs
a,af=fixture('block',source_a);b,bf=fixture('biome',source_b)
for tag,p,src,code,owner,role in [('block',a,af,source_a,'Registries','BLOCK'),('biome',b,bf,source_b,'net.minecraft.core.registries.Registries','BIOME')]:
 before=cli(tag+'-before',p,old); after=cli(tag+'-default',p)
 assert before[0]==after[0]==0 and before[1].read_bytes()==after[1].read_bytes()
 assert rid not in after[1].read_text()
 cfg=config(tag,p)
 run=cli(tag+'-configured',p,manifest=cfg)
 assert run[0]==0
 counts(run[1],(0,1,0,0))
 emitted=code.replace('import net.minecraft.core.registries.Registries;\n','').replace(owner+'.'+role,'net.minecraft.core.Registry.'+role+'_REGISTRY')
 work=d/('independent-javac-'+tag);work.mkdir()
 f=work/'Probe.java';f.write_text(emitted)
 assert hash(f) in run[2].read_text() and 'This project was not run' in run[2].read_text()
 target=work/'classes';target.mkdir()
 status,log=proc([str(J/'javac'),'--release','17','-Xlint:all','-classpath',os.pathsep.join(map(str,[t,td,j])),'-d',str(target),str(f)],tag+'-ordinary-javac')
 assert status==0
 status,log=proc([str(J/'javap'),'-classpath',str(target),'-c','probe.Probe'],tag+'-javap')
 assert status==0 and 'TagKey.create:' in log.read_text() and 'Registry.'+role+'_REGISTRY:' in log.read_text()
dry=cli('supplier-dry',a,manifest=config('dry',a),mode='dry');assert dry[0]==0;counts(dry[1],(0,1,0,0))
bad=cli('wrong-pinned-owner',a,manifest=config('bad-pin',a,True));assert bad[0]!=0;counts(bad[1],(0,0,1,0))
v,_=fixture('value-qualifier',source_a.replace('class Probe {','class Probe extends Carrier {'))
(v/'src/main/java/probe/Carrier.java').write_text('package probe; class Carrier { static net.minecraft.core.registries.Registries Registries; }\n')
bad=cli('inherited-value-selector',v,manifest=config('value',v));assert bad[0]!=0 and 'value instead of its native type' in bad[3].read_text();counts(bad[1],(0,0,1,0))
item,_=fixture('held-item',source_a.replace('Registries.BLOCK','Registries.ITEM'))
bad=cli('item-held',item,manifest=config('item-held',item)); assert bad[0]!=0 and 'must contain supported sites' in bad[3].read_text()
s,sf=fixture('stale',source_a); c=config('stale',s); sf.write_text(source_a+'\n')
bad=cli('stale-graph',s,manifest=c); assert bad[0]!=0 and not bad[1].exists()
apply=cli('apply-before-copy',a,manifest=config('apply',a),mode='apply')
assert apply[0]!=0 and not apply[1].exists() and 'analysis-only' in apply[3].read_text()
print('TAG_ANALYZE_ONLY_REAL_CLI_TWO_INPUTS_DEFAULT_NO_WRITES_REFUSALS_AND_TARGET_ABI_PASS')
