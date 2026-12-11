#!/usr/bin/env python3
"""Run only the scoped official paired stock Forge SRG server/FML TagKey contract.
Start dedicated in an isolated directory; return after stock Forge mod loading and before world/auth setup."""
import gzip, hashlib, json, os, re, shutil, subprocess, sys, zipfile
from pathlib import Path
if len(sys.argv)!=6 or sys.argv[1] not in ("original","target") or sys.argv[5]!="--accepted-eula":
 raise SystemExit("usage: verify-stock-tag-key-structure-phase.py original|target STOCK_INSTALL JDK17_BIN FRESH_OUTPUT --accepted-eula")
modern=sys.argv[1]=="original"
stock,bin_dir,dst=[Path(x).resolve() for x in sys.argv[2:5]]
j=bin_dir/'java'
assert not dst.exists() and dst.parent.is_dir()
assert shutil.disk_usage(dst.parent).free>=6_291_456
lib=stock/'libraries'
version,mcp,major=("1.20.1-47.3.0","1.20.1-20230612.114412","47,48") if modern else ("1.19.2-43.5.0","1.19.2-20220805.130853","43,44")
fv=lib/'net/minecraftforge/forge'/version
srg=lib/'net/minecraft/server'/mcp/f'server-{mcp}-srg.jar'
args=fv/'unix_args.txt'
server=fv/f'forge-{version}-server.jar'
univ=fv/f'forge-{version}-universal.jar'

def sha(p):
 with p.open('rb') as o: return hashlib.file_digest(o,'sha256').hexdigest()
assert sha(server)==('729f188c185e1915b4f70c80676ebdd9b4f24c5de6acc2dede21dd0136cbc287' if modern else '6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2')
assert sha(univ)==('a3c07e6b33fe8a4b42fdb4841a37e3ffda62797366c7050c481d799d6d35831c' if modern else 'a414bf748159d4793cfc7f4bc7f7f1458024f65ca84236dc9e7d43a289251f75')
assert sha(args)==('8bf4398328de5707a6bfb5ea84d286cc20bf72884b19b83f351495f1e7cd654a' if modern else '6eba42de11a8eb4050c8c2997f0f870d6a7491e7fd0b165f0ec5017902b49853')
assert sha(srg)==('cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2' if modern else '18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a')
pk='com.modporter.fixture.tagkey'

src='''package com.modporter.fixture.tagkey;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraftforge.fml.common.Mod;
@Mod("modporter_tag_key_structure_probe")
public final class TagKeyStructureProbe {
    private static void check(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
    }
    private static <T> TagKey<T> role(ResourceKey<Registry<T>> root, ResourceLocation id, String expected) {
        ResourceKey<Registry<T>> again = ResourceKey.m_135788_(new ResourceLocation(expected));
        check(root == again && expected.equals(root.m_135782_().toString()), "root registry identity "+expected);
        TagKey<T> key = TagKey.m_203882_(root,id);
        TagKey<T> same = TagKey.m_203882_(again,new ResourceLocation(id.toString()));
        check(key == same && key.f_203867_() == root && key.f_203868_().equals(id), "binding and same live key interning "+expected);
        check(key.m_207645_(root) && key.m_207647_(root).orElseThrow() == key, "isFor and cast "+expected);
        System.out.println("ACTUAL_FORGE_NATIVE_TAG_KEY_STRUCTURE_ROLE "+expected+" "+id);
        return key;
    }
    public static void afterNative() {
        ResourceLocation id=new ResourceLocation("modporter_probe","ruins");
        var root=Registries.f_256944_;
        var key=role(root,id,"minecraft:worldgen/structure");
        var plain=TagKey.m_203877_(root);
        var hashed=TagKey.m_203886_(root);
        check(plain.parse(JsonOps.INSTANCE,new JsonPrimitive(id.toString())).result().orElseThrow()==key,"plain decode identity");
        check(plain.encodeStart(JsonOps.INSTANCE,key).result().orElseThrow().equals(new JsonPrimitive(id.toString())),"plain encode");
        check(hashed.parse(JsonOps.INSTANCE,new JsonPrimitive("#"+id)).result().orElseThrow()==key,"hashed decode identity");
        check(hashed.encodeStart(JsonOps.INSTANCE,key).result().orElseThrow().equals(new JsonPrimitive("#"+id)),"hashed encode");
        check(hashed.parse(JsonOps.INSTANCE,new JsonPrimitive(id.toString())).error().isPresent(),"unprefixed hashed tag accepted");
        check(plain.parse(JsonOps.INSTANCE,new JsonPrimitive("invalid namespace!:id")).error().isPresent(),"invalid vanilla tag location accepted");
        check(!key.m_207645_(Registries.f_256747_) && key.m_207647_(Registries.f_256747_).isEmpty(), "block role must not accept the worldgen structure tag");
        check(!key.m_207645_(Registries.f_256952_) && key.m_207647_(Registries.f_256952_).isEmpty(), "biome role must not accept the worldgen structure tag");
        System.out.println("NATIVE_STRUCTURE_TAG_KEY_CODEC_ROUNDTRIP_INVALID_AND_CROSS_ROLE");
    }
}
'''
if not modern:
 src=src.replace('import net.minecraft.core.registries.Registries;','')
 src=src.replace('Registries.f_256944_','Registry.f_235725_').replace('Registries.f_256747_','Registry.f_122901_').replace('Registries.f_256952_','Registry.f_122885_')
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
        com.modporter.fixture.tagkey.TagKeyStructureProbe.afterNative();
        ci.cancel();
    }
}
'''

cfg={"required":True,"minVersion":"0.8","package":pk+".mixin","compatibilityLevel":"JAVA_17","mixins":["BeforeLevel"],"injectors":{"defaultRequire":1}}
meta='''modLoader="javafml"
loaderVersion="[47,48)"
license="MIT"
[[mods]]
modId="modporter_tag_key_structure_probe"
version="1"
displayName="ModPorter stock TagKey phase fixture"
'''.replace('[47,48)', '['+major+')')
dst.mkdir(mode=0o700)
work=dst/'work'; work.mkdir()
(work/'libraries').symlink_to(lib,target_is_directory=True)
(work/'mods').mkdir()
# The user has approved Minecraft EULA for this isolated test.
(work/'eula.txt').write_text('eula=true\n')
(work/'server.properties').write_text('online-mode=true\nserver-ip=127.0.0.1\nserver-port=0\nenable-query=false\nenable-rcon=false\nlevel-name=isolated-tag-key-phase\n')
sources=dst/'sources';sources.mkdir()
(sources/'TagKeyStructureProbe.java').write_text(src)
(sources/'BeforeLevel.java').write_text(mixin)
classes=dst/'classes';classes.mkdir()
try:
 jars=[server,univ,srg]+[p for p in sorted(lib.rglob('*.jar')) if p not in (server,univ,srg)]
 cmd=[str(j.with_name('javac')),'--release','17','-proc:none','-cp',os.pathsep.join(map(str,jars)),
      '-d',str(classes),*(str(x) for x in sorted(sources.glob('*.java')))]
 with (dst/'javac.raw').open('xb') as w:
  subprocess.run(cmd,stdout=w,stderr=subprocess.STDOUT,check=True,timeout=90,cwd=work)
 with zipfile.ZipFile(work/'mods/probe.jar','x',zipfile.ZIP_DEFLATED) as z:
  z.writestr('META-INF/MANIFEST.MF','Manifest-Version: 1.0\r\nMixinConfigs: tag_key_structure_probe.mixins.json\r\n\r\n')
  z.writestr('META-INF/mods.toml',meta)
  z.writestr('tag_key_structure_probe.mixins.json',json.dumps(cfg))
  for p in sorted(classes.rglob('*.class')):z.write(p,p.relative_to(classes).as_posix())
 cmd=[str(j),'-Xmx640m','-XX:+UseSerialGC','-XX:ActiveProcessorCount=2','@'+str(args),'nogui']
 (dst/'command.json').write_text(json.dumps(cmd))
 env={k:v for k,v in os.environ.items() if k not in {'CLASSPATH','JAVA_TOOL_OPTIONS','JDK_JAVA_OPTIONS','_JAVA_OPTIONS'}}
 run=subprocess.run(cmd,cwd=work,env=env,input=b'',stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=140,check=False)
 raw=run.stdout
 (dst/'native.raw.gz').write_bytes(gzip.compress(raw,mtime=0))

 (dst/'native.receipt.json').write_text(json.dumps({'exit':run.returncode,'rawSha256':hashlib.sha256(raw).hexdigest(),'phase':f'stock Forge {version} FML after stock Bootstrap and ServerModLoader.load, returned before auth and level setup'},indent=2)+'\n')
 assert run.returncode==0,(run.returncode,raw[-6000:])
 for token in (b'ACTUAL_FORGE_NATIVE_TAG_KEY_STRUCTURE_ROLE minecraft:worldgen/structure modporter_probe:ruins',b'NATIVE_STRUCTURE_TAG_KEY_CODEC_ROUNDTRIP_INVALID_AND_CROSS_ROLE'):
  assert raw.count(token)==1,(token,raw[-6000:])
 assert not re.search(br'Preparing level|Done \([0-9.]+s\)!|/(?:ERROR|FATAL)\]',raw)
 assert not list(work.glob('*/region/*.mca'))
 print('TRUE_STOCK_FORGE_TAGKEY_STRUCTURE_PRE_LEVEL_EXIT0', version,hashlib.sha256(raw).hexdigest(),dst)
finally:
 print('REGENERABLE_CLASS_BYTES_CLEANED',sum(p.stat().st_size for p in classes.rglob('*.class')))
 shutil.rmtree(classes)
