"""Fresh pre-world contract; never launches an already-tested output by default."""
import gzip
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import zipfile

here=Path(__file__).resolve().parent
mode=sys.argv[1]
src,jdk,stock,named,fart,mapping,out=map(lambda p:Path(p).resolve(),sys.argv[2:])
assert mode in {"modern","target"} and not out.exists() and shutil.disk_usage(out.parent).free>=8_388_608
modern=mode=="modern"
version="1.20.1-47.3.0" if modern else "1.19.2-43.5.0"
mc="1.20.1-20230612.114412" if modern else "1.19.2-20220805.130853"
library=stock/"libraries"
release=library/"net/minecraftforge/forge"/version
srg=library/"net/minecraft/server"/mc/f"server-{mc}-srg.jar"
universal=release/f"forge-{version}-universal.jar"
server=release/f"forge-{version}-server.jar"
args=release/"unix_args.txt"
def digest(p):
    with Path(p).open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
assert digest(server)==("729f188c185e1915b4f70c80676ebdd9b4f24c5de6acc2dede21dd0136cbc287" if modern else "6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2")
assert digest(args)==("8bf4398328de5707a6bfb5ea84d286cc20bf72884b19b83f351495f1e7cd654a" if modern else "6eba42de11a8eb4050c8c2997f0f870d6a7491e7fd0b165f0ec5017902b49853")
assert digest(mapping)==("9fde234239f3935d123001562044e0f1af40b9c4812d911b451cf95a96bbca06" if modern else "9d8a44999f713d65954f535d2baf65707bb5f2307b56205fa9f1859a50cec2c7")
assert digest(named)==("85fb0ec675b36c6a25eb205f5d8600791ef8d3165466512cb260b25b9a253276" if modern else "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b")
assert digest(fart)=="c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679"
out.mkdir(mode=0o700)
work=out/"work"; work.mkdir()
(work/"libraries").symlink_to(library,target_is_directory=True)
(work/"mods").mkdir()
(work/"config").mkdir()
(work/"config/fml.toml").write_text('versionCheck=false\nsplashscreen=true\ndefaultConfigPath="defaultconfigs"\ndisableOptimizedDFU=true\nmaxThreads=-1\n')
(work/"eula.txt").write_text("eula=true\n")
(work/"server.properties").write_text("online-mode=true\nserver-ip=127.0.0.1\nserver-port=0\nenable-query=false\nenable-rcon=false\n")
srcout=out/"src"; srcout.mkdir()
shutil.copyfile(src,srcout/"BlockLootProbe.java")
if not modern:
    shutil.copyfile(here/"ScopedBlockLoot1192.java",srcout/"ScopedBlockLoot1192.java")
(srcout/"BeforeLevel.java").write_text("""package com.modporter.fixture.blockloot.mixin;
import net.minecraft.server.Main;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(value=Main.class,remap=false)
public abstract class BeforeLevel{
 @Inject(method="main([Ljava/lang/String;)V",at=@At(value="INVOKE",target="Lnet/minecraftforge/server/loading/ServerModLoader;load()V",shift=At.Shift.AFTER),cancellable=true,remap=false,require=1)
 private static void scope(String[] args,CallbackInfo ci){com.modporter.fixture.blockloot.BlockLootProbe.afterNative();ci.cancel();}
}
""")
classes=out/"classes";classes.mkdir()
launchlibs=[server,universal,srg]+[p for p in sorted(library.rglob("*.jar")) if p not in (server,universal,srg)]
j=jdk/"java"
def run(n,argv,timeout):
    with (out/n).open("xb") as f:
        subprocess.run(argv,stdout=f,stderr=subprocess.STDOUT,check=True,timeout=timeout,cwd=work)
run("named-javac.raw",[jdk/"javac","--release","17","-proc:none","-cp",os.pathsep.join(map(str,[named,*launchlibs])),
                     "-d",classes,*sorted(srcout.glob("*.java"))],60)
zipped=out/"probe-named.jar"
with zipfile.ZipFile(zipped,"x",zipfile.ZIP_DEFLATED) as z:
    for f in sorted(classes.rglob("*.class")):z.write(f,f.relative_to(classes).as_posix())
jar=work/"mods/probe.jar"
run("official-reobf.raw",[j,"-Xmx400m","-jar",fart,"--input",zipped,"--map",mapping,"--reverse",
                        "--output",jar,"--threads","1",*[x for p in [named,*launchlibs] for x in ("--lib",p)]],90)
with zipfile.ZipFile(jar,"a",zipfile.ZIP_DEFLATED) as z:
    z.writestr("META-INF/MANIFEST.MF","Manifest-Version: 1.0\r\nMixinConfigs: modporter_test_tags.mixins.json\r\n\r\n")
    loader="[47,48)" if modern else "[43,44)"
    z.writestr("META-INF/mods.toml",'modLoader="javafml"\nloaderVersion="'+loader+'"\nlicense="MIT"\n[[mods]]\nmodId="modporter_block_loot_probe"\nversion="1"\ndisplayName="ModPorter tags scope"\n')
    z.writestr("modporter_test_tags.mixins.json",json.dumps(dict(required=True,minVersion="0.8",package="com.modporter.fixture.blockloot.mixin",compatibilityLevel="JAVA_17",mixins=["BeforeLevel"],injectors={"defaultRequire":1})))
cmd=[str(j),"-Xmx640m","-XX:+UseSerialGC","-XX:ActiveProcessorCount=2","@"+str(args),"nogui"]
(out/"command.json").write_text(json.dumps(cmd))
p=subprocess.run(cmd,cwd=work,input=b"",stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=140,check=False)
raw=p.stdout
(out/"native.raw.gz").write_bytes(gzip.compress(raw,mtime=0))
receipt=dict(exit=p.returncode,probe=digest(jar),rawSha256=hashlib.sha256(raw).hexdigest())
(out/"native.receipt.json").write_text(json.dumps(receipt))
assert p.returncode==0,raw[-6500:]
assert raw.count(b"NATIVE_SCOPED_BLOCK_LOOT_HELPERS_COMPOSITES_AND_VIRTUAL_DISPATCH")==1
assert not re.search(br"Preparing level|Done \([0-9.]+s\)!|/(?:ERROR|FATAL)\]",raw)
data=work/"loot-inner.json"
emitted=json.loads(data.read_text())
assert len(emitted)==7,emitted
(out/"generated-normalized.json").write_text(json.dumps(emitted,sort_keys=True,indent=2)+"\n")
print("SCOPED_NATIVE_BLOCK_LOOT_INNER_BUILDERS",mode,receipt["rawSha256"],digest(out/"generated-normalized.json"))
shutil.rmtree(classes)
