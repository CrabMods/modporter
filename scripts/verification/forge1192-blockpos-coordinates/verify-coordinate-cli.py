import hashlib,json,os,sys,subprocess
from pathlib import Path
if len(sys.argv) != 8:
    raise SystemExit("usage: verify-coordinate-cli.py EMPTY_OUTPUT_DIR JDK17_HOME BASELINE_CLI_CP CONFIGURED_CLI_CP ORIGINAL_DECLARATIONS_JAR TARGET_NAMED_FORGE_JAR JSR305_JAR")
d = Path(sys.argv[1]).resolve()
d.mkdir()
jd = Path(sys.argv[2]).resolve(strict=True) / 'bin'
java = str(jd / 'java')
old, new = sys.argv[3:5]
modern, target, jsr = [Path(v).resolve(strict=True) for v in sys.argv[5:]]

def sha(p):
    with p.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()

def proc(argv, name, env):
    receipt = d / name
    with receipt.open("wb") as log:
        status = subprocess.run(argv, stdout=log, stderr=subprocess.STDOUT, env=env, timeout=120).returncode
    print(name, status, sha(receipt), flush=True)
    return status

env={k:v for k,v in os.environ.items() if not k.startswith('MODPORTER_FORGE1192_') and k not in ('CLASSPATH','JAVA_TOOL_OPTIONS','JDK_JAVA_OPTIONS','_JAVA_OPTIONS')}
def fixture(pkg, code=None):
 p=d/('input-'+pkg)
 s=p/'src/main/java'/pkg/'Fixture.java'; s.parent.mkdir(parents=True,exist_ok=True)
 s.write_text(code if code is not None else f'package {pkg};\nimport net.minecraft.core.registries.Registries;\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.resources.ResourceLocation;\nimport net.minecraft.world.level.Level;\npublic class Fixture {{ public ResourceKey<Level> load(ResourceLocation id) {{ return ResourceKey.create(Registries.DIMENSION, id); }} }}\n')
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
 (p/'gradle.properties').write_text("minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n")
 w=p/'gradle/wrapper/gradle-wrapper.properties';w.parent.mkdir(parents=True,exist_ok=True)
 w.write_text("distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n")
 return p,s
def cli(name,cls,input,review=None,dry=False):
 target=d/('output-'+name); report=d/(name+'.rules.json')
 args=[java,'-Xmx440m','-XX:+UseSerialGC','-XX:ActiveProcessorCount=2','-cp',':'.join([cls]),'com.modporter.cli.MainKt','port','--src',str(input),'--out',str(target),'--from','forge@1.20.1','--to','forge@1.19.2','--experimental','--offline','--no-resolve-deps','--rule-report',str(report)]
 if review is not None: args+=['--route-rule-inputs',str(review)]
 if dry: args+=['--dry-run']
 status=proc(args,name+'.raw.log',env)
 return status,target,report
def scope(p):
 return {f.relative_to(p).as_posix():sha(f) for f in sorted(p.rglob('*')) if f.is_file()}
role='forge1192-reviewed-blockpos-coordinate-factories'
def manifest(tag,p,authority=modern):
 m=d/(tag+'.tsv')
 cp=lambda k,paths:[k+'\t'+sha(q)+'\t'+str(q) for q in paths]
 m.write_text('\n'.join(['profile\tPUBLISHER_1201_TO_FORGE_435_BLOCKPOS_COORDINATE_FACTORIES']
 +['source\t'+v+'\t'+k for k,v in scope(p).items()]
 +cp('modern',[authority,jsr])+cp('target',[target,jsr]))+'\n')
 return m
def rules(res):
 return [x for p in json.loads(res[2].read_text())['passes'] for x in p['rules'] if x['ruleId']==role]
def assert_rules(res,counts):
 rr=rules(res)
 assert len(rr)==1 and rr[0]['registered']
 assert tuple(rr[0][k] for k in ('changes','accepted','refused','fallbacks'))==counts,rr
def make(pkg,expression, declaration):
 return fixture(pkg,'package '+pkg+';\nimport net.minecraft.core.BlockPos;\nimport net.minecraft.core.Position;\n'
 +'class Parent {}\nclass Fixture extends Parent { public BlockPos sample('+declaration+'){return '+expression+';} }\n')
positions=make('scopedpos','BlockPos.containing(/* preserve */ p /* tail */)','Coordinate p')
positions[1].write_text(positions[1].read_text().replace('class Parent {}','class Parent {}\nclass Coordinate extends net.minecraft.core.Vec3i implements Position { Coordinate(){ super(0, 0, 0); } public double x(){return -0.01;} public double y(){return 2.9;} public double z(){return 0.0;} }'))
numerics=make('scopedtriple','net.minecraft.core.BlockPos.containing(x, y, z)','int x, float y, byte z')
data=[(positions,'BlockPos.containing(/* preserve */ p /* tail */)','new net.minecraft.core.BlockPos(/* preserve */ (net.minecraft.core.Position) (p) /* tail */)'),
      (numerics,'net.minecraft.core.BlockPos.containing(x, y, z)','new net.minecraft.core.BlockPos((double) (x), (double) (y), (double) (z))')]
for (p,src),f,t in data:
 tag=p.name
 baseline=cli(tag+'-base',old,p)
 unchanged=cli(tag+'-without-profile',new,p)
 assert baseline[0]==unchanged[0]==0
 assert scope(baseline[1])==scope(unchanged[1]) and baseline[2].read_bytes()==unchanged[2].read_bytes() and not rules(unchanged)
 config=manifest(tag,p)
 good=cli(tag+'-configured',new,p,config)
 assert good[0]==0,good
 assert_rules(good,(1,1,0,0))
 result=good[1]/src.relative_to(p)
 assert result.read_text()==src.read_text().replace(f,t),(result.read_text(),f,t)
 out=d/(tag+'-target-classes');out.mkdir()
 assert proc([str(jd/'javac'),'--release','17','-Xlint:all','-Werror','-classpath',str(target)+':'+str(jsr),'-d',str(out),str(result)],tag+'-target-javac.raw.log',env)==0
 tag2=src.parent.name
 report=tag+'-target-javap.raw.log'
 assert proc([str(jd/'javap'),'-classpath',str(out),'-c',tag2+'.Fixture'],report,env)==0
 signature=(':(Lnet/minecraft/core/Position;)V' if tag2=='scopedpos' else ':(DDD)V')
 assert 'BlockPos."<init>"'+signature in (d/report).read_text()
 print('ACTUAL_COORDINATE_NORMAL_CLI_NATIVE_TARGET',tag2,sha(result),sha(good[2]),sha(unchanged[2]),flush=True)
 dry=cli(tag+'-dry',new,p,config,True)
 assert dry[0]==0 and not dry[1].exists()
 assert_rules(dry,(1,1,0,0))
def reject(tag,p,config):
 res=cli(tag,new,p,config)
 assert res[0]!=0 and scope(res[1])==scope(p),res
 assert_rules(res,(0,0,1,0))
 print('ACTUAL_COORDINATE_NO_EDIT',tag,sha(res[2]),flush=True)
p,s=positions
reject('wrong-authority',p,manifest('bad-authority',p,target))
v,vs=make('valueowner','BlockPos.containing(p)','Position p')
vs.write_text(vs.read_text().replace('class Parent {}','class Parent { static BlockPos BlockPos; }'))
reject('wrong-qualifier',v,manifest('bad-owner',v))
o,osrc=make('wrongoverload','BlockPos.containing(p)','Object p')
reject('wrong-overload',o,manifest('bad-overload',o))
poly, file = make('polycontext','BlockPos.containing(read())','')
file.write_text(file.read_text().replace('class Parent {}','class Parent { static <T extends Position> T read(){return null;} }'))
held = cli('unsupported-poly-context', new, poly, manifest('unsupported-poly', poly))
assert held[0] != 0 and scope(held[1]) == scope(poly), held
assert not rules(held) or rules(held)[0]['accepted'] == 0
print('NORMAL_PORT_CERTIFIED_COORDINATE_TWO_NATIVE_OVERLOADS_NEGATIVES_DEFAULT_AND_DRY_PASS')

