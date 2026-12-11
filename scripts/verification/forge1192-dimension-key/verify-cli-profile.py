import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys

if len(sys.argv) != 7:
    raise SystemExit("usage: verify-cli-profile.py NEW_OUTPUT_DIR JDK17_HOME BASELINE_CLI_CP PROFILE_CLI_CP MODERN_CP_MANIFEST LEGACY_CP_MANIFEST")
d = Path(sys.argv[1]).resolve()
d.mkdir()
java = str(Path(sys.argv[2]).resolve(strict=True) / "bin/java")
base, feature = sys.argv[3:5]
cp_manifests = {"modern.cp": Path(sys.argv[5]).resolve(strict=True), "old.cp": Path(sys.argv[6]).resolve(strict=True)}

def sha(p):
    with p.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()

def proc(argv, name, env):
    receipt = d / name
    with receipt.open("wb") as log:
        status = subprocess.run(argv, stdout=log, stderr=subprocess.STDOUT, env=env, timeout=120).returncode
    print(name, status, sha(receipt), flush=True)
    return status

role='forge1192-reviewed-dimension-key'
env={k:v for k,v in os.environ.items() if not k.startswith('MODPORTER_FORGE1192_') and k not in ('CLASSPATH','JAVA_TOOL_OPTIONS','JDK_JAVA_OPTIONS','_JAVA_OPTIONS')}
def fixture(pkg):
 p=d/('input-'+pkg)
 s=p/'src/main/java'/pkg/'Fixture.java'; s.parent.mkdir(parents=True,exist_ok=True)
 s.write_text(f'package {pkg};\nimport net.minecraft.core.registries.Registries;\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.resources.ResourceLocation;\nimport net.minecraft.world.level.Level;\npublic class Fixture {{ public ResourceKey<Level> load(ResourceLocation id) {{ return ResourceKey.create(Registries.DIMENSION, id); }} }}\n')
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
def manifest(name,p,s,broken=False):
 m=d/(name+'.tsv')
 x=['profile\tPUBLISHER_1201_TO_FORGE_435_DIMENSION_KEY']+['source\t'+sha(a)+'\t'+a.relative_to(p).as_posix() for a in sorted(p.rglob('*')) if a.is_file()]
 for k,f in [('modern','modern.cp'),('target','old.cp')]:
  for l in cp_manifests[f].read_text().splitlines():
   digest,path=l.split(' ',1)
   if broken and k=='target': digest='0'*64
   x.append(k+'\t'+digest+'\t'+path)
 m.write_text('\n'.join(x)+'\n')
 return m
a,af=fixture('smallowner'); z,zf=fixture('independentowner')
def cli(name,cls,input,review=None,dry=False):
 target=d/('output-'+name); report=d/(name+'.rules.json')
 args=[java,'-Xmx440m','-XX:+UseSerialGC','-XX:ActiveProcessorCount=2','-cp',':'.join([cls]),'com.modporter.cli.MainKt','port','--src',str(input),'--out',str(target),'--from','forge@1.20.1','--to','forge@1.19.2','--experimental','--offline','--no-resolve-deps','--rule-report',str(report)]
 if review is not None: args+=['--route-rule-inputs',str(review)]
 if dry: args+=['--dry-run']
 status=proc(args,name+'.raw.log',env)
 return status,target,report
baseline=cli('main-policy-baseline',base,a)
default=cli('explicit-feature-default-off',feature,a)
accepted=cli('reviewed-positive',feature,a,manifest('valid-a',a,af))
independent=cli('reviewed-independent',feature,z,manifest('valid-z',z,zf))
refused=cli('reviewed-negative',feature,z,manifest('bad-z',z,zf,True))
dry=cli('reviewed-dry',feature,a,manifest('valid-dry',a,af),True)
def scope(p):
 return {f.relative_to(p).as_posix():sha(f) for f in sorted(p.rglob('*')) if f.is_file()}
assert baseline[0]==default[0]==accepted[0]==independent[0]==dry[0]==0 and refused[0]!=0
assert scope(baseline[1])==scope(default[1]) and sha(default[1]/af.relative_to(a))==sha(af)
assert (default[1]/'gradle.properties').read_text().splitlines()[:2]==['minecraft_version=1.19.2','forge_version=43.5.0']
assert scope(refused[1])==scope(z) and not dry[1].exists()
for r,src,source in [(accepted,a,af),(independent,z,zf)]:
 text=(r[1]/source.relative_to(src)).read_text()
 assert text==source.read_text().replace('import net.minecraft.core.registries.Registries;\n','').replace('Registries.DIMENSION','net.minecraft.core.Registry.DIMENSION_REGISTRY')
 print('ACTUAL_CLI_EMITTED_SOURCE',source.relative_to(src),sha(r[1]/source.relative_to(src)))
for r in [baseline,default,accepted,independent,refused,dry]:
 x=json.loads(r[2].read_text())
 counts=[rr for pp in x['passes'] for rr in pp['rules'] if rr['ruleId']==role]
 if r in [baseline,default]: assert not counts,counts
 else:
  assert len(counts)==1
  c=counts[0]; assert c['registered'] and c['fallbacks']==0,c
  if r==refused: assert (c['changes'],c['accepted'],c['refused'])==(0,0,1),c
  else: assert (c['changes'],c['accepted'],c['refused'])==(1,1,0),c
 print('ACTUAL_RULE_JSON',r[2].name,sha(r[2]),counts)
print('NORMAL_PORT_CLI_DEFAULT_IDENTICAL_POSITIVE_INDEPENDENT_REFUSAL_DRY_PASS')
