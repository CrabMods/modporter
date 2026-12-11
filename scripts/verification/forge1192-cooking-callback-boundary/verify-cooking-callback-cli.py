"""Normal CLI regression. Uses an optional prior canonical artifact; never starts Java processes for gameplay."""
from pathlib import Path
import hashlib, os, subprocess, sys

if len(sys.argv) not in (5,6):
    raise SystemExit("Usage: verify-cooking-callback-cli.py JAVA BASELINE_CP FIXED_CP FRESH_OUTPUT [PINNED_V1_RUNTIME]")
jni,baseline,fixed=sys.argv[1:4]
out=Path(sys.argv[4]).resolve()
out.mkdir(mode=0o700)
sha="896f20a47b1f665ccc2b703323e9aca2ae047f53bf6cdc30975c6618a6403a67"
jar=Path(sys.argv[5]).resolve() if len(sys.argv)==6 else out/"intentionally-absent.jar"
def digest(b):return hashlib.sha256(b).hexdigest()
if len(sys.argv)==6:
    assert jar.is_file() and digest(jar.read_bytes())==sha
native_available=jar.exists()
build="plugins {\n    id 'net.minecraftforge.gradle' version '[6.0,6.2)'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft \"net.minecraftforge:forge:${minecraft_version}-${forge_version}\"\n}\n"
properties="minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n"
rel="src/main/java/sample/cooking/Recipes.java"
def recipe(method):
    return f"""package sample.cooking;
import net.minecraft.data.recipes.RecipeCategory;
import net.minecraft.data.recipes.SimpleCookingRecipeBuilder;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.item.crafting.Ingredient;
class Recipes {{
    static void make(Ingredient input, ItemLike result) {{
        SimpleCookingRecipeBuilder.{method}(input,RecipeCategory.FOOD,result,0.2f,200);
    }}
}}
"""
def snap(folder):
    return {p.relative_to(folder).as_posix():digest(p.read_bytes()) for p in folder.rglob("*") if p.is_file()}
def one(label,cp,method,enabled):
    case=out/label;case.mkdir()
    src=case/"src"; dest=case/"port"
    for path,body in [(rel,recipe(method)),("build.gradle",build),("gradle.properties",properties),("gradle/wrapper/gradle-wrapper.properties","distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n")]:
        p=src/path;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(body)
    env=os.environ.copy()
    for k in ("MODPORTER_FORGE1192_DATAGEN_RUNTIME_JAR","MODPORTER_FORGE1192_DATAGEN_RUNTIME_SHA256","MODPORTER_FORGE1192_PROVIDER_BUNDLE","MODPORTER_FORGE1192_PROVIDER_BUNDLE_SHA256"):
        env.pop(k,None)
    if enabled:
        env["MODPORTER_FORGE1192_DATAGEN_RUNTIME_JAR"]=str(jar)
        env["MODPORTER_FORGE1192_DATAGEN_RUNTIME_SHA256"]=sha
    before=snap(src)
    argv=[jni,"-XX:+PerfDisableSharedMem","-Xmx384m","-cp",cp,"com.modporter.cli.MainKt","port","--src",str(src),"--out",str(dest),"--from","forge@1.20.1","--to","forge@1.19.2","--experimental","--offline","--no-resolve-deps","--rule-report",str(case/"rules.json")]
    p=subprocess.run(argv,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,check=False,timeout=60,env=env)
    (case/"cli.raw").write_bytes(p.stdout)
    log=p.stdout.decode(errors="replace")
    assert snap(src)==before
    result=snap(dest)
    binding=any(x.startswith(".modporter/forge1192-categorized-datagen/") for x in result)
    print(label,p.returncode,digest(p.stdout),"runtime",binding)
    return p.returncode,log,result,binding
eq=lambda a,b:a[0]==b[0] and a[2:]==b[2:]
d0=one("default-old",baseline,"smelting",False)
d1=one("default-new",fixed,"smelting",False)
assert eq(d0,d1) and d1[0]==0 and not d1[3] and d1[2][rel]==digest(recipe("smelting").encode())
for method in ("smelting","blasting"):
    old=one(method+"-old-optin",baseline,method,True)
    new=one(method+"-new-optin",fixed,method,True)
    assert new[0]!=0 and not new[3] and f"HOLD for {method}" in new[1],new[1]
    assert new[2].get(rel) in (None,digest(recipe(method).encode()))
    if native_available: assert old[0]==0 and old[3],old[1]
    else: assert old[0]!=0 and "Missing or oversized canonical datagen artifact" in old[1] and not old[3],old[1]
for method in ("smoking","campfireCooking"):
    old=one(method+"-old-optin",baseline,method,True)
    new=one(method+"-new-optin",fixed,method,True)
    assert eq(old,new)
    if native_available:
        assert new[0]==0 and new[3] and new[2][rel]!=digest(recipe(method).encode())
    else:
        assert new[0]!=0 and "Missing or oversized canonical datagen artifact" in new[1] and not new[3]
print("CANONICAL_FIXTURE", "verified"+":"+sha if native_available else "not-present: compile/rewrite tests and opt-in rejection only")
