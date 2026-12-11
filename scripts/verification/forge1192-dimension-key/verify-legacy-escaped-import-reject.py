import hashlib,json,os,re,subprocess,sys
from pathlib import Path
d,J=map(Path,sys.argv[1:3]); old,new=sys.argv[3:5]; m,t,md,td,j,spare1,spare2=map(Path,sys.argv[5:])
d.mkdir()
def hash(p):return hashlib.sha256(p.read_bytes()).hexdigest()
def graph(p):return {str(f.relative_to(p)):hash(f) for f in sorted(p.rglob('*')) if f.is_file()}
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
def config(n,p,kind):
 q=d/(n+'.tsv')
 name='PUBLISHER_1201_TO_FORGE_435_'+kind
 rows=['profile\t'+name]+['source\t'+v+'\t'+k for k,v in graph(p).items()]
 for phase,libs in [('modern',[m,md,j,spare1,spare2]),('target',[t] if kind=='DIMENSION_KEY' else [t,td])]:
  rows.extend(phase+'\t'+hash(a)+'\t'+str(a) for a in libs)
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
for kind,field in [('DIMENSION_KEY','DIMENSION'),('NOMINAL_REGISTRY_KEY','BIOME')]:
 source="""package probe;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
class Probe {
 static ResourceKey<?> caller(ResourceLocation l) { return ResourceKey.create(Registries.FIELD,l); }
 static Class<?> otherBinding() { return UNICODE_CLASS.class; }
}
""".replace('FIELD',field).replace('UNICODE_CLASS',chr(92)+'u0052egistries')
 p,f=fixture(kind.lower(),source)
 (p/'src/main/java/probe/Peer.java').write_text('package probe; class Registries {}\n')
 base=cli(kind+'-default-prior',p,old); cand=cli(kind+'-default-guard',p)
 assert base[0]==cand[0]==0 and base[1].read_bytes()==cand[1].read_bytes()
 manifest=config(kind,p,kind)
 before=cli(kind+'-prior-wrong-pins',p,old,manifest,mode='apply')
 assert before[0]!=0 and 'Compiler classpath does not match the explicit reviewed profile' in before[3].read_text(),before[3].read_text()
 refuse=cli(kind+'-guard-pre-attribution',p,manifest=manifest,mode='apply')
 target=refuse[4]/'src/main/java/probe/Probe.java'
 assert refuse[0]!=0 and (not target.exists() or target.read_bytes()==f.read_bytes()),refuse[3].read_text()
 assert 'must contain exactly one supported native registry-key site' in refuse[3].read_text(),refuse[3].read_text()
 assert 'Compiler classpath does not match the explicit reviewed profile' not in refuse[3].read_text()
 print('LEGACY_ESCAPE_REFUSED_BEFORE_ARTIFACT_AUTHORITY',kind)
print('NEW_LEGACY_GUARD_REAL_NORMAL_PORT_NEGATIVES_NO_SOURCE_EDIT_DEFAULT_UNCHANGED_OLD_PIN_NOT_REPLAYED')
