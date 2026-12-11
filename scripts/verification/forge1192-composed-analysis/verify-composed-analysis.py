from pathlib import Path
import hashlib, json, os, subprocess, sys
if len(sys.argv) != 9:
    raise SystemExit("usage: verify-composed-analysis.py FRESH_OUTPUT JDK17_HOME BEFORE_CLI_CP AFTER_CLI_CP COORDINATE_CLOSURE_JAR JSR305_JAR NOMINAL_MODERN_CP NOMINAL_TARGET_CP")
d=Path(sys.argv[1]).resolve(); d.mkdir()
jdk=Path(sys.argv[2]).resolve(strict=True)/'bin/java'
old,new=sys.argv[3:5]
coord,jsr=map(lambda f: Path(f).resolve(strict=True),sys.argv[5:7])
nommodern=[Path(l.split(' ',1)[1]) for l in Path(sys.argv[7]).read_text().splitlines()]
nomtarget=[Path(l.split(' ',1)[1]) for l in Path(sys.argv[8]).read_text().splitlines()]
assert len(nommodern)==5 and len(nomtarget)==2
source_cp=[coord,*nommodern[1:],jsr]
target_cp=[*nomtarget,jsr]
source='src/main/java/joint'
role='forge1192-reviewed-coordinate-nominal-analysis'
def bytesha(path):
 with path.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def graph(p):
 return {x.relative_to(p).as_posix():bytesha(x) for x in sorted(p.rglob('*')) if x.is_file()}
ENVELOPE = {
    'build.gradle': """plugins {
    id 'net.minecraftforge.gradle' version '[6.0,6.2)'
}
minecraft {
    mappings channel: mapping_channel, version: mapping_version
}
dependencies {
    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"
}
""",
    'gradle.properties': "minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n",
    'gradle/wrapper/gradle-wrapper.properties': "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n",
}
CASES = {
    'Coords.java': "package joint;\nimport net.minecraft.core.BlockPos;\nimport net.minecraft.core.Position;\nclass Coords {\n    static BlockPos read(Position p) { return BlockPos.containing(p); }\n    static BlockPos finish(net.minecraft.resources.ResourceLocation id, int a, int b, int c) {\n        if (Keys.get(id) == null || Support.value != 31) throw new IllegalArgumentException();\n        return BlockPos.containing(a,b,c);\n    }\n}\n\n",
    'Keys.java': "package joint;\nimport net.minecraft.core.registries.Registries;\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.resources.ResourceLocation;\nimport net.minecraft.world.level.dimension.LevelStem;\nclass Keys { static ResourceKey<LevelStem> get(ResourceLocation id) { return ResourceKey.create(Registries.LEVEL_STEM,id); } }\n\n",
    'Support.java': "package joint; class Support { static int value = 31; }\n",
}
def input(name,read=False):
 q=d/name
 for k,value in ENVELOPE.items():
    p=q/k
    p.parent.mkdir(parents=True,exist_ok=True)
    p.write_text(value)
 for case,body in CASES.items():
    p=q/source/case
    p.parent.mkdir(parents=True,exist_ok=True)
    if read and case=='Keys.java':
      body=body.replace('import net.minecraft.resources.ResourceKey;','import net.minecraft.core.Registry;\nimport net.minecraft.core.RegistryAccess;')
      body=body.replace('ResourceKey<LevelStem> get(ResourceLocation id) { return ResourceKey.create(Registries.LEVEL_STEM,id); }',
       'Registry<LevelStem> get(RegistryAccess access, ResourceLocation id) { return access.registryOrThrow(Registries.LEVEL_STEM); }')
    if read and case=='Coords.java':
      body=body.replace('Keys.get(id)','Keys.get(null,id)')
    p.write_text(body)
 return q
def manifest(name,p,bad=False):
 m=d/(name+'.tsv')
 b=['profile\tPUBLISHER_1201_TO_FORGE_435_COORDINATE_LEVEL_STEM_ANALYSIS']
 b+=['source\t'+digest+'\t'+f for f,digest in graph(p).items()]
 for k,cp in [('modern',source_cp),('target',target_cp)]:
  for i,p in enumerate(cp):
   s=('0'*64) if bad and k=='modern' and i==0 else bytesha(p)
   b.append(k+'\t'+s+'\t'+str(p))
 m.write_text('\n'.join(b)+'\n')
 return m
env={k:v for k,v in os.environ.items() if not k.startswith('MODPORTER_FORGE1192_') and k not in ('CLASSPATH','JAVA_TOOL_OPTIONS','JDK_JAVA_OPTIONS','_JAVA_OPTIONS')}
def cli(tag,p,mode,cp=new,m=None):
 raw=d/(tag+'.raw.log')
 report=d/(tag+'.rules.json')
 preview=d/(tag+'.report.md')
 argv=[str(jdk),'-Xmx430m','-XX:+UseSerialGC','-XX:ActiveProcessorCount=2','-cp',cp,'com.modporter.cli.MainKt',
       'analyze' if mode=='analyze' else 'port','--src',str(p),'--from','forge@1.20.1','--to','forge@1.19.2',
       '--experimental','--rule-report',str(report),'--report',str(preview)]
 out=d/('out-'+tag)
 if mode!='analyze':argv+=['--out',str(out),'--offline','--no-resolve-deps']
 if mode=='dry':argv+=['--dry-run']
 if m is not None:argv+=['--route-rule-inputs',str(m)]
 original=graph(p)
 with raw.open('wb') as stream:
  r=subprocess.run(argv,stdout=stream,stderr=subprocess.STDOUT,env=env,timeout=75)
 assert not out.exists() and graph(p)==original,(tag,graph(p),original)
 print('ACTUAL_JOINT_ANALYSIS_CLI',tag,r.returncode,bytesha(raw),bytesha(report) if report.exists() else 'no-report',flush=True)
 return r.returncode,report,raw,preview
def count(r,want):
 q=json.loads(r[1].read_text())
 items=[x for y in q['passes'] for x in y['rules'] if x['ruleId']==role]
 assert len(items)==1 and items[0]['registered'],items
 actual=tuple(items[0][k] for k in ('changes','accepted','refused','fallbacks'))
 assert actual==want,actual
p=input('source')
m=manifest('source',p)
old_file=cli('no-profile-base',p,'analyze',cp=old)
default=cli('no-profile-new',p,'analyze')
assert old_file[0]==default[0]==0 and old_file[1].read_bytes()==default[1].read_bytes()
assert role not in default[1].read_text()
for mode in ('analyze','dry'):
 a=cli('factory-'+mode,p,mode,m=m)
 assert a[0]==0,a
 count(a,(0,1,0,0))
 assert 'Certified coordinate plan' in a[3].read_text() and 'Certified nominal key plan' in a[3].read_text()
f=cli('apply-refused-before-copy',p,'apply',m=m)
assert f[0]!=0 and not f[1].exists() and 'analysis-only' in f[2].read_text(),f
r=input('native-registry-access',True)
r1=cli('native-registry-access-analyze',r,'analyze',m=manifest('reader',r))
assert r1[0]==0,r1
count(r1,(0,1,0,0))
assert 'Certified coordinate plan' in r1[3].read_text() and 'Certified nominal key plan' in r1[3].read_text()
bad=cli('wrong-artifact-line',p,'analyze',m=manifest('bad-artifact',p,True))
assert bad[0]!=0
count(bad,(0,0,1,0))
p2=input('tampered')
m2=manifest('pre-tampered',p2)
q=p2/source/'Support.java'
q.write_text(q.read_text().replace('31','32'))
b=cli('stale-complete-source-graph',p2,'analyze',m=m2)
assert b[0]!=0 and not b[1].exists()
print('NORMAL_MODPORTER_TWO_RULES_ANALYSIS_ONLY_NO_SOURCE_OR_OUTPUT_WRITES_PASS')

