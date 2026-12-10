#!/usr/bin/env python3
"""Rebuild the pinned ModPorter Forge 1.19.2 datagen runtime. No download or publication."""
import argparse, hashlib, json, os, shutil, subprocess, zipfile
from pathlib import Path

kit = Path(__file__).resolve().parent
lock = json.loads((kit / 'build.lock.json').read_bytes())
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--jdk', required=True, type=Path, help='Exact locked Temurin JDK root')
parser.add_argument('--classpath-file', required=True, type=Path, help='104 local paths in lock order, one per line; relative paths are relative to this file')
parser.add_argument('--processor', required=True, type=Path, help='Mixin 0.8.5 processor JAR')
parser.add_argument('--mapping', required=True, type=Path, help='ForgeGradle createMcpToSrg/output.tsrg')
parser.add_argument('--fart', required=True, type=Path, help='ForgeAutoRenamingTool 0.1.22 all JAR')
parser.add_argument('--out', type=Path, help='Nonexistent output directory')
parser.add_argument('--check-inputs', action='store_true', help='Validate local dependency and source bytes, then stop')
args = parser.parse_args()
if not args.check_inputs and args.out is None:
    parser.error('--out is required unless --check-inputs is given')
if not __debug__:
    parser.error('Python optimized mode is not supported')
def sha(p):
    with p.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()
def check(p, digest):
    if not p.is_file() or sha(p) != digest:
        raise SystemExit(f'Unverified input or output: {p}')
def members(d):
    return {p.relative_to(d).as_posix():sha(p) for p in sorted(d.rglob('*')) if p.is_file()}
def env_clean():
    return {k:v for k,v in os.environ.items() if k not in {
        'JAVA_TOOL_OPTIONS','_JAVA_OPTIONS','JDK_JAVA_OPTIONS','CLASSPATH','MOD_CLASSES','MCP_MAPPINGS','JDK_JAVAC_OPTIONS'}}
tool=lock['toolchain']
java=args.jdk.absolute()/'bin/java'
for name in ('java','javac','javap'):
    check(java.with_name(name),tool[name])
ap=args.processor.absolute();mapping=args.mapping.absolute();fart=args.fart.absolute()
for field,path in {'processor':ap,'mapping':mapping,'fart':fart}.items():
    check(path,tool[field])
base=args.classpath_file.absolute().parent
dep=[]
for line in args.classpath_file.read_text(encoding='utf-8').splitlines():
    if line.strip():
        path=(base/line.strip()).absolute()
        dep.append(str(path))
expected_cp=lock['compileClasspath']
if len(dep) != len(expected_cp):
    raise SystemExit('Compile classpath length does not match lock')
for path,row in zip(dep,expected_cp,strict=True):
    if Path(path).name != row['file']:
        raise SystemExit(f'Unexpected classpath order: {Path(path).name}; expected {row["file"]}')
    check(Path(path),row['sha256'])
source=kit/'src/main/java'
if members(source)!=lock['sourceSha256']:
    raise SystemExit('Pinned source manifest is not byte-identical')
if args.check_inputs:
    print('Verified pinned SDK and 14 runtime sources.')
    raise SystemExit(0)
root=args.out.absolute()
if not root.parent.is_dir() or root.exists():
    raise SystemExit('Require an existing parent and fresh output directory')
if shutil.disk_usage(root.parent).free < 4*1024*1024:
    raise SystemExit('Require 4 MiB of free working space')
root.mkdir()
for name in ('classes','tmp'): (root/name).mkdir()
files={p.stem:p for p in source.rglob('*.java')}
files=dict(sorted(files.items()))
if len(files)!=14:
    raise SystemExit('Source basename collision')
want={'net/minecraft/data/recipes/ShapedRecipeBuilder':{'save'},
      'net/minecraft/data/recipes/ShapelessRecipeBuilder':{'save'},
      'net/minecraft/data/recipes/SimpleCookingRecipeBuilder':{'save'},
      'net/minecraft/data/recipes/SingleItemRecipeBuilder':{'save'},
      'net/minecraft/world/item/CreativeModeTab':{'getRecipeFolderName'}}
rows=[]
k=''
for line in mapping.read_text().splitlines():
 fields=line.split()
 if not line.startswith('\t'):
  k=fields[0]
  if k in want:rows.append(f'CL: {k} {k}')
 elif k in want and not line.startswith('\t\t') and fields[0] in want[k]:
  a,d,b=fields;rows.append(f'MD: {k}/{a} {d} {k}/{b} {d}')
assert len(rows)==10,rows
precise=root/'known-targets.srg';precise.write_text('\n'.join(rows)+'\n')
REF='modporter_datagen_runtime_1192.refmap.json'
CONFIG='modporter_datagen_runtime_1192.mixins.json'
ref=root/REF
out=root/'processor-output.srg'
opts=[str(java.with_name('javac')),'-J-Xmx270m','-J-XX:+UseSerialGC','-J-XX:ActiveProcessorCount=2',
 '-J-Djava.io.tmpdir='+str(root/'tmp'),'--release','17','-encoding','UTF-8','-g:none','-classpath',os.pathsep.join(dep),
 '-processorpath',str(ap),'-processor','org.spongepowered.tools.obfuscation.MixinObfuscationProcessorInjection,org.spongepowered.tools.obfuscation.MixinObfuscationProcessorTargets',
 '-AreobfSrgFile='+str(precise),'-AoutRefMapFile='+str(ref),'-AoutSrgFile='+str(out),'-d',str(root/'classes'),*map(str,files.values())]
raw=root/'native-processor.raw.log'
with raw.open('xb') as f:
 subprocess.run(opts,cwd=root,env=env_clean(),stdout=f,stderr=subprocess.STDOUT,timeout=90,check=True)
mapping_json=json.loads(ref.read_bytes())['mappings']
assert {k.rsplit('/',1)[-1] for k in mapping_json}=={'CategorizedCraftingFolderMixin','CategorizedCookingMixin','CategorizedSingleItemFolderMixin'}
assert all('m_126140_' in str(v) and 'm_40783_' in str(v) for v in mapping_json.values()),mapping_json
mod='''modLoader="javafml"
loaderVersion="[43,44)"
license="Apache-2.0"
[[mods]]
modId="modporter_datagen_runtime_1192"
version="1.1.0"
displayName="ModPorter Shared Forge 1.19.2 Categorized Datagen Runtime"
[[dependencies.modporter_datagen_runtime_1192]]
modId="forge"
mandatory=true
versionRange="[43.5.0,44)"
ordering="NONE"
side="BOTH"
[[dependencies.modporter_datagen_runtime_1192]]
modId="minecraft"
mandatory=true
versionRange="[1.19.2]"
ordering="NONE"
side="BOTH"
'''
mod+='''[[mods]]
modId="modporter_smithing_runtime_1192"
version="1.1.0"
displayName="ModPorter Shared Forge 1.19.2 Three-Input Smithing Data"
[[dependencies.modporter_smithing_runtime_1192]]
modId="modporter_datagen_runtime_1192"
mandatory=true
versionRange="[1.1.0]"
ordering="NONE"
side="BOTH"
'''
mf='Manifest-Version: 1.0\r\nFMLModType: MOD\r\nImplementation-Version: 1.1.0\r\nAutomatic-Module-Name: org.modporter.datagen.forge1192\r\nMixinConfigs: '+CONFIG+'\r\n\r\n'
config=json.dumps(dict(required=True,minVersion='0.8.5',package='org.modporter.runtime.forge1192.mixin.data',compatibilityLevel='JAVA_17',refmap=REF,
  mixins=['CategorizedCraftingFolderMixin','CategorizedCookingMixin','CategorizedSingleItemFolderMixin'],injectors={'defaultRequire':1}),sort_keys=True)+'\n'
members0={p.relative_to(root/'classes').as_posix():p.read_bytes() for p in (root/'classes').rglob('*.class')}
assert all(n.startswith('org/modporter/runtime/forge1192/') for n in members0)
named=root/'named-runtime-not-for-release.jar'
with zipfile.ZipFile(named,'x',compression=zipfile.ZIP_DEFLATED) as z:
 def add(name,data):
  entry=zipfile.ZipInfo(name,(1980,1,1,0,0,0));entry.compress_type=zipfile.ZIP_DEFLATED;z.writestr(entry,data)
 add('META-INF/MANIFEST.MF',mf); add('META-INF/mods.toml',mod);add(CONFIG,config);add(REF,ref.read_bytes())
 add('pack.mcmeta','{"pack":{"description":"ModPorter categorized native recipe support","pack_format":9,"forge:data_pack_format":10}}\n')
 for name,data in sorted(members0.items()):add(name,data)
target=root/'forge1192-categorized-datagen-runtime-1.1.0.jar'
fun=[str(java),'-Xmx260m','-XX:+UseSerialGC','-XX:ActiveProcessorCount=2','-jar',str(fart),'--input',str(named),'--output',str(target),'--names',str(mapping),'--threads','2']
for path in dep:
 if path.endswith('.jar'):fun.extend(('--lib',path))
reobf=root/'native-reobf.raw.log'
with reobf.open('xb') as out0:
 subprocess.run(fun,cwd=root,env=env_clean(),stdout=out0,stderr=subprocess.STDOUT,timeout=90,check=True)
with zipfile.ZipFile(named) as a,zipfile.ZipFile(target) as b:
 assert a.testzip() is None and b.testzip() is None
 for n in ('META-INF/MANIFEST.MF','META-INF/mods.toml',CONFIG,REF):assert a.read(n)==b.read(n),n
 assert {n for n in b.namelist() if n.endswith('.class')}==set(members0)
 assert all(n.startswith('org/modporter/runtime/forge1192/') for n in b.namelist() if n.endswith('.class'))
canary=subprocess.check_output([str(java.with_name('javap')),'-c','-s','-p','-classpath',str(target), 
 'org.modporter.runtime.forge1192.data.CategorizedCrafting$Shaped','org.modporter.runtime.forge1192.data.CategorizedCrafting$Shapeless',
 'org.modporter.runtime.forge1192.mixin.data.CategorizedCookingMixin','org.modporter.runtime.forge1192.mixin.data.CategorizedSingleItemFolderMixin',
 'org.modporter.runtime.forge1192.smithing.ThreeInputTransform$Serializer','org.modporter.runtime.forge1192.smithing.SmithingDatagenRuntime'],env=env_clean())
(root/'reobf-canary.raw.txt').write_bytes(canary)
assert canary.count(b'm_126140_')>=4 and b'm_40783_' in canary and b'SmithingCore.register' in canary and b'SmithingTemplates.register' in canary
record={'coordinate':'org.modporter.compat:forge1192-categorized-datagen-runtime:1.1.0', 'scope':'data-only; no gameplay, author inputs, menu or template assets', 'artifact':target.name,'artifact_bytes':target.stat().st_size,'artifact_sha256':sha(target),'named_sha256':sha(named),
        'sources':members(source),'classes':members(root/'classes'),'refmap_sha256':sha(ref),'native_ap':sha(raw),'native_reobf':sha(reobf),'canary_sha256':sha(root/'reobf-canary.raw.txt')}
(root/'provenance.json').write_text(json.dumps(record,indent=2,sort_keys=True)+'\n')
expected=lock['expected']
check(target,expected['artifactSha256'])
check(named,expected['namedSha256'])
check(ref,expected['refmapSha256'])
assert target.stat().st_size==expected['artifactBytes']
print('REBUILT_PINNED_RUNTIME_UNPUBLISHED',target.name,record['artifact_sha256'],record['artifact_bytes'])
print('AP_REOBF_RECEIPTS',record['native_ap'],record['native_reobf'],record['refmap_sha256'])
