"""Run a new native Forge pre-world GameRules witness with exact ordinary-Port source and resource."""
import gzip
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

if len(sys.argv)!=10 or sys.argv[1] not in {"original","target"}:
    raise SystemExit("Usage: replay-native-gamerule-access.py original|target ORDINARY_PROJECT STOCK_INSTALL COMPILER_TSV JDK17_BIN FART_JAR SRG_TO_OFFICIAL_MAP FRESH_OUT prepare|run")
role=sys.argv[1]
src,stock,tsv,jdk,fart,mapping,out=map(lambda x:Path(x).resolve(),sys.argv[2:9])
stage=sys.argv[9]
assert stage in {"prepare","run"}
modern=role=="original"
v="1.20.1-47.3.0" if modern else "1.19.2-43.5.0"
mc="1.20.1-20230612.114412" if modern else "1.19.2-20220805.130853"
lib=stock/"libraries"
forge=lib/"net/minecraftforge/forge"/v
patch=forge/f"forge-{v}-server.jar"; uni=forge/f"forge-{v}-universal.jar"; args=forge/"unix_args.txt"
srg=lib/"net/minecraft/server"/mc/f"server-{mc}-srg.jar"
def sha(p):
    with Path(p).open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
assert sha(patch)==("729f188c185e1915b4f70c80676ebdd9b4f24c5de6acc2dede21dd0136cbc287" if modern else "6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2")
assert sha(srg)==("cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2" if modern else "18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a")
assert sha(args)==("8bf4398328de5707a6bfb5ea84d286cc20bf72884b19b83f351495f1e7cd654a" if modern else "6eba42de11a8eb4050c8c2997f0f870d6a7491e7fd0b165f0ec5017902b49853")
assert sha(mapping)==("9fde234239f3935d123001562044e0f1af40b9c4812d911b451cf95a96bbca06" if modern else "9d8a44999f713d65954f535d2baf65707bb5f2307b56205fa9f1859a50cec2c7")
assert sha(fart)=="c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679"
roles=[(h,Path(p).resolve()) for h,p in (line.split("\t") for line in tsv.read_text().splitlines())]
assert roles[0][0]==("d7e94e86a02534fa01092c93aa6c1c3e432e7f3326ca4b9f623ec1c5f87770e2" if modern else "1faa13b9d272c4bbd43c328a84bb0ba308882582484947bb50af4b5ddf76e8e4")
assert all(sha(p)==h for h,p in roles)
assert shutil.disk_usage(out.parent).free>=20_971_520
out.mkdir(mode=0o700)
work=out/"work";work.mkdir();(work/"libraries").symlink_to(lib,target_is_directory=True)
(work/"mods").mkdir();(work/"config").mkdir()
(work/"eula.txt").write_text("eula=true\n")
(work/"config/fml.toml").write_text('versionCheck=false\nsplashscreen=true\ndefaultConfigPath="defaultconfigs"\ndisableOptimizedDFU=true\nmaxThreads=-1\n')
test=Path(__file__).with_name("GameruleNativeWitness.java.in")
probe=out/"GameruleNativeWitness.java";probe.write_bytes(test.read_bytes())
source=src/"src/main/java/example/RuleFixture.java"
atpath="META-INF/accesstransformer.cfg"
atbytes=(src/"src/main/resources"/atpath).read_bytes()
assert atbytes.count(b"m_46252_(ZLjava/util/function/BiConsumer;)")==int(not modern)
mixin=out/"BeforeLevel.java"
mixin.write_text("""package example.mixin;
import net.minecraft.server.Main;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(value=Main.class,remap=false)
public abstract class BeforeLevel{
 @Inject(method="main([Ljava/lang/String;)V",at=@At(value="INVOKE",target="Lnet/minecraftforge/server/loading/ServerModLoader;load()V",shift=At.Shift.AFTER),cancellable=true,remap=false,require=1)
 private static void verify(String[] args,CallbackInfo ci){try{example.GameruleNativeWitness.afterNative();}catch(Exception e){throw new IllegalStateException(e);}ci.cancel();}
}
""")
classes=out/"classes";classes.mkdir()
launch=[patch,uni,srg]+[p for p in sorted(lib.rglob("*.jar")) if p not in (patch,uni,srg)]
compile_paths=list(dict.fromkeys([*(p for h,p in roles),*launch]))
def command(name,argv):
    with (out/(name+".raw")).open("xb") as f:
        subprocess.run(list(map(str,argv)),cwd=work,stdout=f,stderr=subprocess.STDOUT,check=True,timeout=90)
command("actual-stock-javac",[jdk/"javac","--release","17","-proc:none","-Werror","-cp",os.pathsep.join(map(str,compile_paths)),"-d",classes,source,probe,mixin])
named=out/"consumer-named.jar"
with zipfile.ZipFile(named,"x",zipfile.ZIP_DEFLATED) as j:
    for p in sorted(classes.rglob("*.class")):j.write(p,p.relative_to(classes).as_posix())
mod=work/"mods/gamerule-at-fixture.jar"
command("actual-fart",[jdk/"java","-Xmx380m","-jar",fart,"--input",named,"--map",mapping,"--reverse",
                       "--output",mod,"--threads","1",*[x for p in compile_paths for x in ("--lib",p)]])
with zipfile.ZipFile(mod,"a",zipfile.ZIP_DEFLATED) as z:
    z.writestr(atpath,atbytes)
    z.writestr("META-INF/MANIFEST.MF","Manifest-Version: 1.0\r\nMixinConfigs: modporter_gamerule_probe.mixins.json\r\n\r\n")
    loader="[47,48)" if modern else "[43,44)"
    z.writestr("META-INF/mods.toml",'modLoader="javafml"\nloaderVersion="'+loader+'"\nlicense="MIT"\n[[mods]]\nmodId="modporter_gamerule_at_probe"\nversion="1"\ndisplayName="ModPorter Native Gamerule Access Fixture"\n')
    z.writestr("modporter_gamerule_probe.mixins.json",'{"required":true,"minVersion":"0.8","package":"example.mixin","compatibilityLevel":"JAVA_17","mixins":["BeforeLevel"],"injectors":{"defaultRequire":1}}')
cmd=[str(jdk/"java"),"-Xmx640m","-XX:+UseSerialGC","-XX:ActiveProcessorCount=2","-Djava.io.tmpdir="+str(out),"@"+str(args),"nogui"]
receipt=dict(role=role,source=sha(source),at=hashlib.sha256(atbytes).hexdigest(),mod=sha(mod),argv=cmd)
(out/"prepared.json").write_text(json.dumps(receipt,sort_keys=True)+"\n")
print("PREPARED",role,receipt["source"],receipt["at"],receipt["mod"],flush=True)
if stage=="prepare":raise SystemExit(0)
raw=subprocess.run(cmd,cwd=work,input=b"",stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=120,check=False)
(out/"native.raw.gz").write_bytes(gzip.compress(raw.stdout,mtime=0))
receipt.update(exit=raw.returncode,raw=hashlib.sha256(raw.stdout).hexdigest())
(out/"native.json").write_text(json.dumps(receipt,sort_keys=True)+"\n")
print("NATIVE",role,raw.returncode,receipt["raw"],flush=True)
assert raw.returncode==0 and raw.stdout.count(b"ACTUAL_FORGE_BOOLEAN_GAMERULE_ACCESS default=true null-server-not-fired callback=[false, true]")==1
assert not re.search(br"Preparing level|Done \([0-9.]+s\)!|/(?:ERROR|FATAL)\]",raw.stdout) and not (work/"world").exists()
