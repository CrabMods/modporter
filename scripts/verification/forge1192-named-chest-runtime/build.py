"""Isolated default-inactive code-only Forge 43.5 runtime producer; does not publish or launch."""
import hashlib,json,os,shutil,subprocess,sys,zipfile
from pathlib import Path
src=Path(__file__).resolve().parent/"java"; review=src; earlier=src
jdk,stock,named,fart,mapping,out=map(lambda p:Path(p).resolve(),sys.argv[1:])
libs=stock/"libraries"; f=libs/"net/minecraftforge/forge/1.19.2-43.5.0"
patched=f/"forge-1.19.2-43.5.0-server.jar"
universal=f/"forge-1.19.2-43.5.0-universal.jar"
srg=libs/"net/minecraft/server/1.19.2-20220805.130853/server-1.19.2-20220805.130853-srg.jar"
def digest(path):
    with Path(path).open("rb") as fp:return hashlib.file_digest(fp,"sha256").hexdigest()
for p,h in (
 (patched,"6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2"),
 (named,"17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b"),
 (fart,"c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679"),
 (mapping,"9d8a44999f713d65954f535d2baf65707bb5f2307b56205fa9f1859a50cec2c7")):
    assert digest(p)==h
assert shutil.disk_usage(out.parent).free>=12_000_000
out.mkdir(mode=0o700); classes=out/"classes"; classes.mkdir()
name="forge1192-named-chest-runtime-1.0.0"
def run(label,args):
    with (out/label).open("xb") as fp:subprocess.run(args,cwd=out,stdout=fp,stderr=subprocess.STDOUT,check=True,timeout=120)
def emit(zipfile_,name_,data):
    e=zipfile.ZipInfo(name_,(1980,1,1,0,0,0));e.compress_type=zipfile.ZIP_DEFLATED;e.external_attr=0o100644<<16
    zipfile_.writestr(e,data)
stockcp=[patched,srg,universal]+[p for p in sorted(libs.rglob("*.jar")) if p not in (patched,srg,universal)]
sources=[src/s for s in ("NamedChestRuntime1192.java","NamedChestOwnerResourcePlan.java")]
sources += [earlier/s for s in ("NamedLootSeed1192.java","NamedLootSeedState.java","NamedLootRootIngress1192.java",
                              "ReviewedLootDecodeScope1192.java","NamedLootDecodedTable1192.java")]
sources += [review/s for s in ("NamedLootPerDraw1192.java","ScopedNamedLootStreams1192.java",
                              "ScopedChestRoot1192.java","ReviewedLootReload1192.java")]
cp=os.pathsep.join(map(str,[named,*stockcp]))
run("named-javac.raw",[jdk/"javac","--release","17","-proc:none","-cp",cp,"-d",classes,*sources])
primary=[earlier/"NamedLoot1192Mixins.java",earlier/"NamedLootObjectIngressMixins.java",review/"ScopedChestRootMixin.java"]
cp_srg=os.pathsep.join(map(str,[classes,*stockcp]))
run("native-SRG-ap.raw",[jdk/"javac","--release","17","-Werror","-cp",cp_srg,"-d",classes,*primary])
run("patched-LootTables.javap",[jdk/"javap","-v","-p","-classpath",patched,"net.minecraft.world.level.storage.loot.LootTables"])
bytecode=(out/"patched-LootTables.javap").read_text()
signature="private void lambda$apply$0(net.minecraft.server.packs.resources.ResourceManager, com.google.common.collect.ImmutableMap$Builder, net.minecraft.resources.ResourceLocation, com.google.gson.JsonElement);"
fragment=bytecode.split(signature)
assert len(fragment)==2 and "ACC_SYNTHETIC" in fragment[1][:600] and "ForgeHooks.loadLootTable" in fragment[1][:6000]
adapter=src/"NamedChestActiveReloadMixin.java"
run("native-synthetic-owner-ap.raw",[jdk/"javac","--release","17","-cp",cp_srg,"-d",classes,adapter])
warnings=[l for l in (out/"native-synthetic-owner-ap.raw").read_text().splitlines() if "warning:" in l]
assert len(warnings)==1 and 'Cannot find target method "lambda$apply$0(' in warnings[0]
template=out/(name+"-named.tmp.jar")
with zipfile.ZipFile(template,"x") as zip_:
    for p in sorted(classes.rglob("*.class")):emit(zip_,p.relative_to(classes).as_posix(),p.read_bytes())
runtime_tmp=out/(name+"-srg.tmp.jar")
run("native-reobf.raw",[jdk/"java","-Xmx400m","-jar",fart,"--input",template,"--map",mapping,"--reverse","--output",runtime_tmp,
                        "--threads","1",*[v for p in [named,*stockcp] for v in ("--lib",p)]])
runtime=out/(name+".jar")
with zipfile.ZipFile(runtime_tmp) as remapped,zipfile.ZipFile(runtime,"x") as final:
    for path in sorted(remapped.namelist()):
        if path.endswith(".class"):
            assert path.startswith("com/modporter/compat/forge1192/loot/"),path
            emit(final,path,remapped.read(path))
    emit(final,"META-INF/MANIFEST.MF",b"Manifest-Version: 1.0\r\nMixinConfigs: modporter_named_chest_1192.mixins.json\r\n\r\n")
    emit(final,"META-INF/mods.toml",b'modLoader="javafml"\nloaderVersion="[43,44)"\nlicense="MIT"\n[[mods]]\nmodId="modporter_named_chest_runtime_1192"\nversion="1.0.0"\ndisplayName="ModPorter Named Chest Compatibility"\n')
    for path,obj in (
        ("pack.mcmeta",dict(pack=dict(pack_format=10,description="Code-only ModPorter named chest runtime"))),
        ("modporter_named_chest_1192.mixins.json",dict(required=True,minVersion="0.8",package="com.modporter.compat.forge1192.loot.mixin",
         compatibilityLevel="JAVA_17",mixins=["NamedLootPairAccessor","NamedLootSourceAccessor","NamedLootDecodedTableMixin",
         "NamedLootForgeObjectIngress","NamedLootChestBuilderAccessor","ScopedChestRootMixin","NamedChestActiveReloadMixin"],
         injectors={"defaultRequire":1}))):
        emit(final,path,json.dumps(obj,sort_keys=True,separators=(",",":")).encode())
with zipfile.ZipFile(runtime) as z:assert z.testzip() is None and not any("fixture" in path.lower() or path.startswith("data/") for path in z.namelist())
(out/"provenance.json").write_text(json.dumps(dict(executableScope="built-only; no native launch or published artifact",
    productionClasses=digest(runtime),sources={p.name:digest(p) for p in [*sources,*primary,adapter]},
    artifacts=[(str(p),digest(p)) for p in [jdk/"java",jdk/"javac",named,mapping,fart,*stockcp]]),sort_keys=True))
expected="9c7f02d67007a6870dfc879a6ada4f048dbab7c0399fb1cf6c6a0539b741fdef"
assert digest(runtime)==expected and runtime.stat().st_size==29129,"Canonical inactive runtime output identity changed"
print("DEFAULT_INACTIVE_CODE_ONLY_FORGE435_NAMED_CHEST_RUNTIME",digest(runtime),runtime.stat().st_size)
