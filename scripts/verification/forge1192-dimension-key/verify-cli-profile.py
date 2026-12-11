import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys

if len(sys.argv) not in (7,9):
    raise SystemExit("usage: verify-cli-profile.py NEW_OUTPUT_DIR JDK17_HOME BASELINE_CLI_CP PROFILE_CLI_CP MODERN_CP_MANIFEST LEGACY_CP_MANIFEST [NOMINAL_MODERN_CP_MANIFEST NOMINAL_LEGACY_CP_MANIFEST]")
d = Path(sys.argv[1]).resolve()
d.mkdir()
java = str(Path(sys.argv[2]).resolve(strict=True) / "bin/java")
base, feature = sys.argv[3:5]
nominal_cps = dict(zip(('modern.cp','old.cp'), map(lambda x: Path(x).resolve(strict=True), sys.argv[7:9])))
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
def manifest(name,p,s,broken=False,nominal=False):
 m=d/(name+'.tsv')
 x=['profile\tPUBLISHER_1201_TO_FORGE_435_'+('NOMINAL_REGISTRY_KEY' if nominal else 'DIMENSION_KEY')]+['source\t'+sha(a)+'\t'+a.relative_to(p).as_posix() for a in sorted(p.rglob('*')) if a.is_file()]
 for k,f in [('modern','modern.cp'),('target','old.cp')]:
  for l in (nominal_cps if nominal else cp_manifests)[f].read_text().splitlines():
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

if nominal_cps:
    nominal_id="forge1192-reviewed-nominal-registry-key"

    def check_out(r, src, source, expected):
        assert r[0]==0 and (r[1]/source.relative_to(src)).read_text()==expected
        counts=rules(r)
        assert len(counts)==1 and counts[0]['registered'] and (counts[0]['changes'],counts[0]['accepted'],counts[0]['refused'],counts[0]['fallbacks'])==(1,1,0,0)
        print("ACTUAL_NOMINAL_CLI_TYPED_OUTPUT", source.relative_to(src), sha(r[1]/source.relative_to(src)), sha(r[2]))

    def rules(r):
        report=json.loads(r[2].read_text())
        return [x for p in report['passes'] for x in p['rules'] if x['ruleId']==nominal_id]

    fname="net.minecraft.core.registries.Registries.LEVEL_STEM"
    fcode=("package stemproof;\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.resources.ResourceLocation;\n"
        "import net.minecraft.world.level.dimension.LevelStem;\nclass Fixture {"
        " ResourceKey<LevelStem> key(ResourceLocation id) { return net.minecraft.resources.ResourceKey.create("+fname+", id); }}\n")
    fs, ff = fixture('stemproof', fcode)
    fd=cli('nominal-factory-default-off',feature,fs)
    assert fd[0]==0 and (fd[1]/ff.relative_to(fs)).read_bytes()==ff.read_bytes() and not rules(fd)
    fm=manifest('nominal-factory-valid',fs,ff,nominal=True)
    f=cli('nominal-native-factory',feature,fs,fm)
    check_out(f,fs,ff,fcode.replace(fname,"net.minecraft.core.Registry.LEVEL_STEM_REGISTRY"))

    for pkg,role, t in (
        ('biomeread','BIOME','net.minecraft.world.level.biome.Biome'),
        ('codecchunk','CHUNK_GENERATOR','com.mojang.serialization.Codec<? extends net.minecraft.world.level.chunk.ChunkGenerator>'),
    ):
        code=(f"package {pkg};\nimport net.minecraft.core.registries.Registries;\n"
            "import net.minecraft.core.Registry;\nimport net.minecraft.core.RegistryAccess;\n"
            f"class Fixture {{ Registry<{t}> lookup(RegistryAccess access) {{ return access.registryOrThrow(Registries.{role}); }} }}\n")
        rs,rf=fixture(pkg,code)
        tmp=manifest('nominal-'+pkg,rs,rf,nominal=True)
        rr=cli('nominal'+pkg,feature,rs,tmp)
        check_out(rr,rs,rf,code.replace("import net.minecraft.core.registries.Registries;\n","")
            .replace("Registries."+role,"net.minecraft.core.Registry."+role+"_REGISTRY"))

    code=("package wrongowner;\nimport net.minecraft.core.registries.Registries;\n"
        "import net.minecraft.core.Registry;\nimport net.minecraft.resources.ResourceKey;\n"
        "import net.minecraft.world.level.biome.Biome;\nclass Fixture {"
        " Registry<Biome> lookup(WrongAccess access){return access.registryOrThrow(Registries.BIOME);}"
        " static class WrongAccess { <T> Registry<T> registryOrThrow(ResourceKey<? extends Registry<T>> key){throw new AssertionError();} } }\n")
    ws,wf=fixture('wrongowner',code)
    w=cli('nominal-wrong-owner',feature,ws,manifest('nominal-wrong-owner-config',ws,wf,nominal=True))
    assert w[0]!=0 and scope(w[1])==scope(ws)
    wr=rules(w)
    assert len(wr)==1 and (wr[0]['changes'],wr[0]['accepted'],wr[0]['refused'],wr[0]['fallbacks'])==(0,0,1,0)
    print("ACTUAL_NOMINAL_WRONG_OWNER_REFUSAL",sha(w[2]))
    dry2=cli('nominal-factory-dry-run',feature,fs,fm,True)
    assert dry2[0]==0 and not dry2[1].exists() and rules(dry2)[0]['accepted']==1
    print("NORMAL_PORT_NOMINAL_PROFILE_DEFAULT_OFF_THREE_POSITIVES_OWNER_REFUSAL_AND_DRY_PASS")

    remaining = [
        ("levelkey","DIMENSION","net.minecraft.world.level.Level","factory"),
        ("levelread","DIMENSION","net.minecraft.world.level.Level","read"),
        ("stemread","LEVEL_STEM","net.minecraft.world.level.dimension.LevelStem","nested"),
        ("dimtypekey","DIMENSION_TYPE","net.minecraft.world.level.dimension.DimensionType","factory"),
        ("dimtyperead","DIMENSION_TYPE","net.minecraft.world.level.dimension.DimensionType","read"),
        ("biomekey","BIOME","net.minecraft.world.level.biome.Biome","factory"),
        ("generator","CHUNK_GENERATOR","com.mojang.serialization.Codec<? extends net.minecraft.world.level.chunk.ChunkGenerator>","factory"),
    ]
    for pkg,role,t,kind in remaining:
        marker=f"net.minecraft.core.registries.Registries.{role}"
        if kind=="factory":
            decl=f"net.minecraft.resources.ResourceKey<{t}> one(net.minecraft.resources.ResourceLocation id)"
            method=f"net.minecraft.resources.ResourceKey.create({marker}, id)"
        elif kind=="nested":
            decl=f"net.minecraft.core.Registry<{t}> one(net.minecraft.world.level.Level level)"
            method=f"level.registryAccess().registryOrThrow({marker})"
        else:
            decl=f"net.minecraft.core.Registry<{t}> one(net.minecraft.core.RegistryAccess access)"
            method=f"access.registryOrThrow({marker})"
        code=f"package {pkg};\nclass Fixture {{ {decl} {{ return {method}; }} }}\n"
        fs,ff=fixture(pkg,code)
        run=cli('nominal-matrix-'+pkg,feature,fs,manifest('nominal-matrix-'+pkg+'-config',fs,ff,nominal=True))
        check_out(run,fs,ff,code.replace(marker,f"net.minecraft.core.Registry.{role}_REGISTRY"))
    print("ALL_FIVE_KEYS_BOTH_NATIVE_CONSUMERS_NORMAL_CLI_PASS")
