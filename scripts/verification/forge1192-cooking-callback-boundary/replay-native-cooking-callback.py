"""Fresh Forge launch fixture; hands native methods the same callback and never opens a world."""
import gzip, hashlib, os, re, shutil, subprocess, sys, zipfile
from pathlib import Path

if len(sys.argv)!=5 or sys.argv[1] not in {"original","target"}:
    raise SystemExit("Usage: replay-native-cooking-callback.py original|target FRESH_OUT STOCK_FORGE_INSTALL JDK17_BIN")
source=Path(__file__).resolve().parent/"CookingCallbackProbe.java.in"
mode,out,sdk,bin=sys.argv[1],*(Path(x).resolve() for x in sys.argv[2:])
original=mode=="original"
v,mc,sd,ad=("1.20.1-47.3.0","1.20.1-20230612.114412","729f188c185e1915b4f70c80676ebdd9b4f24c5de6acc2dede21dd0136cbc287","8bf4398328de5707a6bfb5ea84d286cc20bf72884b19b83f351495f1e7cd654a") if original else ("1.19.2-43.5.0","1.19.2-20220805.130853","6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2","6eba42de11a8eb4050c8c2997f0f870d6a7491e7fd0b165f0ec5017902b49853")
lib=sdk/"libraries"; forge=lib/"net/minecraftforge/forge"/v
args=forge/"unix_args.txt"; patched=forge/f"forge-{v}-server.jar"
srg=lib/"net/minecraft/server"/mc/f"server-{mc}-srg.jar"
univ=forge/f"forge-{v}-universal.jar"
def sha(p):
    with p.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
expected_srg="cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2" if original else "18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a"
assert sha(patched)==sd and sha(args)==ad and sha(srg)==expected_srg
assert shutil.disk_usage(out.parent).free>=16_777_216
out.mkdir(mode=0o700)
work=out/"work";work.mkdir();(work/"libraries").symlink_to(lib,target_is_directory=True)
(work/"mods").mkdir();(work/"config").mkdir()
(work/"eula.txt").write_text("eula=true\n")
(work/"config/fml.toml").write_text('versionCheck=false\nsplashscreen=true\ndefaultConfigPath="defaultconfigs"\ndisableOptimizedDFU=true\nmaxThreads=-1\n')
src=out/"CookingCallbackProbe.java"
if original:
    factory="""return SimpleCookingRecipeBuilder.m_247607_(Ingredient.f_43901_,net.minecraft.data.recipes.RecipeCategory.FOOD,result,0.2f,200,
        switch(mode){case 0 -> net.minecraft.world.item.crafting.RecipeSerializer.f_44091_;case 1 -> net.minecraft.world.item.crafting.RecipeSerializer.f_44092_;case 2 -> net.minecraft.world.item.crafting.RecipeSerializer.f_44093_;case 3 -> net.minecraft.world.item.crafting.RecipeSerializer.f_44094_;default -> throw new AssertionError(mode);});"""
else:
    factory="""return switch(mode){case 0 -> SimpleCookingRecipeBuilder.m_126272_(Ingredient.f_43901_,result,0.2f,200);
    case 1 -> SimpleCookingRecipeBuilder.m_126267_(Ingredient.f_43901_,result,0.2f,200);
    case 2 -> SimpleCookingRecipeBuilder.m_176796_(Ingredient.f_43901_,result,0.2f,200);
    case 3 -> SimpleCookingRecipeBuilder.m_176784_(Ingredient.f_43901_,result,0.2f,200);
    default -> throw new AssertionError(mode);};"""
src.write_text(source.read_text().replace("@SIDE@",str(original).lower()).replace("@FACTORY@",factory))
mixin=out/"BeforeLevel.java"
mixin.write_text("""package com.modporter.fixture.cooking.mixin;
import net.minecraft.server.Main;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(value=Main.class,remap=false)
public abstract class BeforeLevel{
 @Inject(method="main([Ljava/lang/String;)V",at=@At(value="INVOKE",target="Lnet/minecraftforge/server/loading/ServerModLoader;load()V",shift=At.Shift.AFTER),cancellable=true,remap=false,require=1)
 private static void verify(String[] args,CallbackInfo ci){try{com.modporter.fixture.cooking.CookingCallbackProbe.afterNative();}catch(Exception e){throw new IllegalStateException(e);}ci.cancel();}
}
""")
classes=out/"classes";classes.mkdir()
cp=[patched,univ,srg]+[p for p in sorted(lib.rglob("*.jar")) if p not in (patched,univ,srg)]
with (out/"javac.raw").open("xb") as f:
    subprocess.run([bin/"javac","--release","17","-proc:none","-Werror","-cp",os.pathsep.join(map(str,cp)),"-d",classes,src,mixin],stdout=f,stderr=subprocess.STDOUT,check=True,timeout=60)
jar=work/"mods/probe.jar"
with zipfile.ZipFile(jar,"x",zipfile.ZIP_DEFLATED) as z:
    for p in sorted(classes.rglob("*.class")): z.write(p,p.relative_to(classes).as_posix())
    z.writestr("META-INF/MANIFEST.MF","Manifest-Version: 1.0\r\nMixinConfigs: modporter_cooking_callback_probe.mixins.json\r\n\r\n")
    loader="[47,48)" if original else "[43,44)"
    z.writestr("META-INF/mods.toml",'modLoader="javafml"\nloaderVersion="'+loader+'"\nlicense="MIT"\n[[mods]]\nmodId="modporter_cooking_callback_probe"\nversion="1"\ndisplayName="Native Cooking Callback Fixture"\n')
    z.writestr("modporter_cooking_callback_probe.mixins.json",'{"required":true,"minVersion":"0.8","package":"com.modporter.fixture.cooking.mixin","compatibilityLevel":"JAVA_17","mixins":["BeforeLevel"],"injectors":{"defaultRequire":1}}')
if os.environ.get("COOKING_PREPARE_ONLY")=="1":
    print(mode,sha(jar),sha(patched),sha(srg),sha(args));raise SystemExit(0)
print(mode,sha(jar),sha(patched),sha(srg),sha(args),flush=True)
p=subprocess.run([bin/"java","-Xmx640m","-XX:+UseSerialGC","-XX:ActiveProcessorCount=2","-Djava.io.tmpdir="+str(out),"@"+str(args),"nogui"],cwd=work,input=b"",stdout=subprocess.PIPE,stderr=subprocess.STDOUT,check=False,timeout=110)
(out/"native.raw.gz").write_bytes(gzip.compress(p.stdout,mtime=0))
print("EXIT",p.returncode,"RAW_SHA256",hashlib.sha256(p.stdout).hexdigest(),flush=True)
if p.returncode: raise SystemExit(p.returncode)
assert p.stdout.count(b"ACTUAL_NATIVE_COOKING_CALLBACK_ORDER 12")==1
assert not re.search(br"Preparing level|Done \([0-9.]+s\)!|/(?:ERROR|FATAL)\]",p.stdout)
assert not (work/"world").exists()
print("ROWS_SHA256",sha(work/"callback-rows.txt"))
