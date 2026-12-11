#!/usr/bin/env python3
"""Build a private, unapproved library artifact from code-only verified sources."""
import hashlib,json,os,subprocess,sys,zipfile,shutil
from pathlib import Path
if len(sys.argv) not in (8,9) or (len(sys.argv)==9 and sys.argv[6]!="--resolved-inputs"):
 raise SystemExit("usage: build.py NEW_OUT JDK17_HOME FULL_NAMED_SDK OFFICIAL_FART SRG_TO_OFFICIAL GRADLE_CLASSPATH_LOG closure_manifest")
out,jdk,named,fart,srg=map(lambda s:Path(s).resolve(),sys.argv[1:6]); here=Path(__file__).resolve().parent
log,digests=map(lambda s:Path(s).resolve(),sys.argv[-2:]); offline_resolution=len(sys.argv)==9
def sha(p):
 with p.open('rb') as raw:return hashlib.file_digest(raw,'sha256').hexdigest()
expected={
 named:'17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b',
 fart:'c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679',
 srg:'9d8a44999f713d65954f535d2baf65707bb5f2307b56205fa9f1859a50cec2c7'}
for p,h in expected.items():assert p.is_file() and sha(p)==h,p
if offline_resolution:
 index=json.loads(log.read_text(encoding='ascii'))
 assert index['schema']=='modporter-local-exact-input-resolution-v1'
 resolved=index['runtimeCompiler']
 jars=[Path(x['path']).resolve(strict=True) for x in resolved]
 assert [r['sha256'] for r in resolved]==[sha(p) for p in jars], 'Resolved runtime compiler bytes changed'
else:
 jars=[Path(x.split(' ',1)[1]).resolve(strict=True) for x in log.read_text().splitlines() if x.startswith('ACTUAL_FORGE435_CLASSPATH ')]
assert len(jars)==101 and len(set(jars))==len(jars) and sum(sha(p)==expected[named] for p in jars)==1
hashes=[line.split('  ',1)[0] for line in digests.read_text().splitlines()]
assert hashes==[sha(x) for x in jars],"classpath bytes differ from actual complete official ForgeGradle build"
assert not out.exists()
out.mkdir(mode=0o700); classes=out/'classes'; classes.mkdir()
files=[here/x for x in ('StagedRegistry.java','FeaturePatchWriter.java','FeaturePatchDataProvider.java','FeatureRuntime.java')]
def run(label,*argv):
 with (out/(label+'.raw')).open('xb') as f:subprocess.run([str(v) for v in argv],stdout=f,stderr=subprocess.STDOUT,check=True,timeout=100,cwd=out)
def zwrite(z,n,b):
 i=zipfile.ZipInfo(n,(1980,1,1,0,0,0)); i.compress_type=zipfile.ZIP_DEFLATED; z.writestr(i,b)
def write(path,parts):
 with zipfile.ZipFile(path,'x') as z:
  for name,data in sorted(parts.items()):zwrite(z,name,data)
run('official-named-javac',jdk/'bin/javac','--release','17','-proc:none','-cp',os.pathsep.join(map(str,jars)),'-d',classes,*files)
clazz={p.relative_to(classes).as_posix():p.read_bytes() for p in classes.rglob('*.class')}
man=b'Manifest-Version: 1.0\r\nFMLModType: MOD\r\nAutomatic-Module-Name: org.modporter.runtime.feature.datagen.forge1192\r\nImplementation-Version: 1.0.1\r\n\r\n'
meta={'META-INF/MANIFEST.MF':man,'META-INF/mods.toml':(here/'mods.toml').read_bytes()}
named_package=out/'named.jar'; write(named_package,clazz|meta)
srg_raw=out/'renamed.jar'
run('official-fart-reobf',jdk/'bin/java','-Xmx640m','-jar',fart,'--input',named_package,'--output',srg_raw,'--map',srg,'--reverse','--threads','1',*[a for x in jars for a in ('--lib',str(x))])
with zipfile.ZipFile(srg_raw) as z:
 cast={n:z.read(n) for n in z.namelist() if n.endswith('.class')}
 assert set(cast)==set(clazz) and all(n.startswith('com/modporter/compat/worldgen/') for n in cast)
 assert b'm_203505_' in cast['com/modporter/compat/worldgen/StagedRegistry.class']
target=out/'forge1192-feature-datagen-runtime-1.0.1.jar'
write(target,cast|meta)
with zipfile.ZipFile(target) as z:assert z.testzip() is None
run('javap-native-canary',jdk/'bin/javap','-c','-p','-classpath',target,'com.modporter.compat.worldgen.StagedRegistry','com.modporter.compat.worldgen.FeaturePatchDataProvider')
(out/'receipt.json').write_text(json.dumps({'candidate':'org.modporter.compat:forge1192-feature-datagen-runtime:1.0.1','approval':False,'nativeLoaderProof':None,
 'runtimeSha256':sha(target),'namedCompileSha256':sha(named_package),'officialSdkSha256':sha(named),'toolSha256':sha(fart),'mappingSha256':sha(srg),
 'codeOnlySources':{x.name:sha(x) for x in files},'classCount':len(cast)},indent=2)+'\n')
shutil.rmtree(classes)
print('UNAPPROVED_OFFICIAL_FEATURE_DATAGEN_RUNTIME_SOURCE_KIT_EXIT0',sha(target),sha(out/'receipt.json'))
