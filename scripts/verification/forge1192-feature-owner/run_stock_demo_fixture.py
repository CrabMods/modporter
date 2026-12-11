#!/usr/bin/env python3
"""Run only the scoped 43.5 official SRG server/FML worldgen ResourceKey contract.
Start dedicated in an isolated directory; short-circuit Forge's own pre-level-load hook."""
import gzip, hashlib, json, os, re, shutil, stat, subprocess, sys, zipfile
from pathlib import Path
if len(sys.argv)!=7: raise SystemExit("usage: phase.py stock-install jdk17/bin/java PRIVATE_OUT alpha-all.jar beta-all.jar actual-forgegradle-native.raw")
stock,j,dst,alpha,beta,gradle=[Path(x).resolve() for x in sys.argv[1:]]
assert dst.parent.parent==Path('/tmp') and dst.parent.name.startswith('modporter-managed-forge-') and dst.name.startswith('pre-world-feature-datagen-')
for owned in (dst.parent,dst):
 st=owned.lstat()
 assert stat.S_ISDIR(st.st_mode) and st.st_uid==os.geteuid() and not (st.st_mode&0o077)
assert not any(dst.iterdir())
assert shutil.disk_usage(dst.parent).free>=6_291_456
lib=stock/'libraries'
fv=lib/'net/minecraftforge/forge/1.19.2-43.5.0'
srg=lib/'net/minecraft/server/1.19.2-20220805.130853/server-1.19.2-20220805.130853-srg.jar'
args=fv/'unix_args.txt'
server=fv/'forge-1.19.2-43.5.0-server.jar'
univ=fv/'forge-1.19.2-43.5.0-universal.jar'
def sha(p):
 with p.open('rb') as o: return hashlib.file_digest(o,'sha256').hexdigest()
assert sha(server)=='6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2'
assert sha(univ)=='a414bf748159d4793cfc7f4bc7f7f1458024f65ca84236dc9e7d43a289251f75'
assert sha(args)=='6eba42de11a8eb4050c8c2997f0f870d6a7491e7fd0b165f0ec5017902b49853'
pk='com.modporter.fixture.tagkey'

src="""package com.modporter.fixture.tagkey;
@net.minecraftforge.fml.common.Mod("modporter_chunk_codec_probe")
public final class ChunkCodecProbe {
 private static Class<?> observed(String id) throws ReflectiveOperationException {
  Object mod=net.minecraftforge.fml.ModList.get().getModObjectById("modporter_feature_probe_"+id).orElseThrow();
  if(!mod.getClass().getName().equals("modprobe."+id+".Probe"))throw new AssertionError(mod);
  var runtime=(Class<?>)mod.getClass().getMethod("runtimeType").invoke(mod);
  mod.getClass().getMethod("runAuthored").invoke(mod);
  return runtime;
 }
 public static void afterNative() {
  try {
   var a=observed("alpha"); var b=observed("beta");
   if(a!=b || !a.getModule().isNamed() || !"modporter_feature_datagen_runtime".equals(a.getModule().getName()))
    throw new AssertionError(a+" / "+b+" / "+a.getModule());
   if(a.getProtectionDomain().getCodeSource()==null || !a.getProtectionDomain().getCodeSource().getLocation().toString().contains("forge1192-feature-datagen-runtime"))
    throw new AssertionError("wrong native source "+a.getProtectionDomain());
   var libraryContainer=net.minecraftforge.fml.ModList.get().getModContainerById("modporter_feature_datagen_runtime").orElseThrow();
   if(!libraryContainer.getModId().equals("modporter_feature_datagen_runtime"))throw new AssertionError(libraryContainer);
   System.out.println("NATIVE_DUAL_FEATURE_RUNTIME_TWO_REAL_DATA_PROVIDERS_PASS " + a.getModule().getName());
  } catch(ReflectiveOperationException e) {throw new AssertionError(e);}
 }
}
"""
mixin='''package com.modporter.fixture.tagkey.mixin;
import net.minecraft.server.Main;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(value=Main.class, remap=false)
public abstract class BeforeLevel {
    @Inject(method="main([Ljava/lang/String;)V",
        at=@At(value="INVOKE",target="Lnet/minecraftforge/server/loading/ServerModLoader;load()V",shift=At.Shift.AFTER),cancellable=true,remap=false,require=1)
    private static void stopBeforeLevel(String[] args, CallbackInfo ci) {
        com.modporter.fixture.tagkey.ChunkCodecProbe.afterNative();
        ci.cancel();
    }
}
'''

cfg={"required":True,"minVersion":"0.8","package":pk+".mixin","compatibilityLevel":"JAVA_17","mixins":["BeforeLevel"],"injectors":{"defaultRequire":1}}
meta='''modLoader="javafml"
loaderVersion="[43,44)"
license="MIT"
[[mods]]
modId="modporter_chunk_codec_probe"
version="1"
displayName="ModPorter stock TagKey phase fixture"
'''
assert dst.is_dir()
work=dst/'work'; work.mkdir()
(work/'libraries').symlink_to(lib,target_is_directory=True)
(work/'mods').mkdir()
phase=gradle.read_text()
assert phase.count('BUILD SUCCESSFUL')==2 and len(re.findall(r'^> Task :reobfJarJar$',phase,re.M))==2
expected='8da6833d62b01be3dfdc24d96f0dddc1e3d29a683bda7e23fdfea4aada8302d9'
man={}
for name,outer in [('alpha',alpha),('beta',beta)]:
 with zipfile.ZipFile(outer) as z:
  assert z.testzip() is None
  items=json.loads(z.read('META-INF/jarjar/metadata.json'))['jars']
  assert len(items)==1 and items[0]['identifier']=={'group':'org.modporter.compat','artifact':'forge1192-feature-datagen-runtime'}
  dep=items[0]; assert dep.get('isObfuscated') is True and dep['version']=={'range':'[1.0.1]','artifactVersion':'1.0.1'},dep
  jar=z.read(dep['path']); assert hashlib.sha256(jar).hexdigest()==expected
  assert f'modprobe/{name}/Probe.class' in z.namelist() and not any(n.startswith('com/modporter/compat/worldgen/') for n in z.namelist())
  man[name]={'actualConsumer':sha(outer),'exactNested':expected,'jarJarMetadata':dep}
 shutil.copyfile(outer,work/'mods'/f'{name}.jar')
(dst/'actual-nested-metadata.json').write_text(json.dumps(man,indent=2)+'\n')
# The user has approved Minecraft EULA for this isolated test.
(work/'eula.txt').write_text('eula=true\n')
(work/'server.properties').write_text('online-mode=true\nserver-ip=127.0.0.1\nserver-port=0\nenable-query=false\nenable-rcon=false\nlevel-name=isolated-chunk-codec-phase\n')
sources=dst/'sources';sources.mkdir()
(sources/'ChunkCodecProbe.java').write_text(src)
(sources/'BeforeLevel.java').write_text(mixin)
classes=dst/'classes';classes.mkdir()
try:
 jars=[server,univ,srg]+[p for p in sorted(lib.rglob('*.jar')) if p not in (server,univ,srg)]
 cmd=[str(j.with_name('javac')),'--release','17','-proc:none','-cp',os.pathsep.join(map(str,jars)),
      '-d',str(classes),*(str(x) for x in sorted(sources.glob('*.java')))]
 with (dst/'javac.raw').open('xb') as w:
  subprocess.run(cmd,stdout=w,stderr=subprocess.STDOUT,check=True,timeout=90,cwd=work)
 with zipfile.ZipFile(work/'mods/probe.jar','x',zipfile.ZIP_DEFLATED) as z:
  z.writestr('META-INF/MANIFEST.MF','Manifest-Version: 1.0\r\nMixinConfigs: chunk_codec_probe.mixins.json\r\n\r\n')
  z.writestr('META-INF/mods.toml',meta)
  z.writestr('chunk_codec_probe.mixins.json',json.dumps(cfg))
  for p in sorted(classes.rglob('*.class')):z.write(p,p.relative_to(classes).as_posix())
 cmd=[str(j),'-Xmx640m','-XX:+UseSerialGC','-XX:ActiveProcessorCount=2','@'+str(args),'nogui']
 (dst/'command.json').write_text(json.dumps(cmd))
 run=subprocess.run(cmd,cwd=work,input=b'',stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=140,check=False)
 raw=run.stdout
 (dst/'native.raw.gz').write_bytes(gzip.compress(raw,mtime=0))

 (dst/'native.receipt.json').write_text(json.dumps({'exit':run.returncode,'rawSha256':hashlib.sha256(raw).hexdigest(),'phase':'stock Forge 43.5 FML after stock Bootstrap and ServerModLoader.load, returned before auth and level setup'},indent=2)+'\n')
 assert run.returncode==0,(run.returncode,raw[-6000:])
 for token in (b'NATIVE_DUAL_FEATURE_RUNTIME_TWO_REAL_DATA_PROVIDERS_PASS',):
  assert raw.count(token)==1,(token,raw[-6000:])
 assert not re.search(br'Preparing level|Done \([0-9.]+s\)!|/(?:ERROR|FATAL)\]',raw)
 assert b'Found 1 dependencies adding them to mods collection' in raw,raw[-7000:]
 assert not list(work.glob('*/region/*.mca'))
 receipts={}
 for flavor in ('alpha','beta'):
  ns='modporter_feature_probe_'+flavor
  root=work/ns
  layout=f'data/{ns}/worldgen/'
  a=layout+'configured_feature/probe.json';b=layout+'placed_feature/probe.json'
  trees={p.relative_to(root).as_posix():p for p in root.rglob('*.json')}
  assert set(trees)=={a,b},trees
  assert json.loads(trees[a].read_text())=={'config':{},'type':'minecraft:no_op'}
  assert json.loads(trees[b].read_text())=={'feature':ns+':probe','placement':[{'type':'minecraft:count','count':5 if flavor=='alpha' else 8}]}
  receipts[flavor]={k:sha(v) for k,v in trees.items()}
 (dst/'actual-generated-json-sha256.json').write_text(json.dumps(receipts,indent=2)+'\n')
 print('TRUE_DUAL_FEATURE_SHARED_RUNTIME_STOCK_EXIT0',hashlib.sha256(raw).hexdigest(),dst)
finally:
 print('REGENERABLE_CLASS_BYTES_CLEANED',sum(p.stat().st_size for p in classes.rglob('*.class')))
 shutil.rmtree(classes)
