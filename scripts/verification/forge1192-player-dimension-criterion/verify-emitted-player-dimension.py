#!/usr/bin/env python3
"""Compile ordinary outputs and compare native dimension criterion serialization without starting FML or a world."""
import hashlib,os,subprocess,sys,zipfile
from pathlib import Path

if len(sys.argv)!=11:
    raise SystemExit("usage: verify-emitted-player-dimension.py JDK_BIN MODERN_INSTALL LEGACY_INSTALL MODERN_TSV LEGACY_TSV FART MODERN_MAP LEGACY_MAP ORDINARY_OUT FRESH_OUT")
jdk,modern,legacy,modern_tsv,legacy_tsv,fart,modern_map,legacy_map,ordinary,out=map(lambda p:Path(p).resolve(),sys.argv[1:])
def sha(path):
    with path.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
assert sha(fart)=="c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679"
out.mkdir(mode=0o700)
roles=(
    (True,modern,modern_tsv,modern_map,"1.20.1-47.3.0","1.20.1-20230612.114412",
     "75f7b1672c1877a32e0253582f810b8d89c185e97e8ae10c30379f8d92ababab",
     "729f188c185e1915b4f70c80676ebdd9b4f24c5de6acc2dede21dd0136cbc287",
     "cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2",
     "9fde234239f3935d123001562044e0f1af40b9c4812d911b451cf95a96bbca06"),
    (False,legacy,legacy_tsv,legacy_map,"1.19.2-43.5.0","1.19.2-20220805.130853",
     "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b",
     "6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2",
     "18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a",
     "9d8a44999f713d65954f535d2baf65707bb5f2307b56205fa9f1859a50cec2c7"))
all_traces=[]
for new,install,tsv,mp,v,mcp,pin,patch_pin,srg_pin,map_pin in roles:
    label="modern" if new else "legacy"
    root=out/label;root.mkdir()
    lib=install/"libraries"
    fg=lib/"net/minecraftforge/forge"/v
    patch=fg/f"forge-{v}-server.jar"
    srg=lib/"net/minecraft/server"/mcp/f"server-{mcp}-srg.jar"
    assert sha(patch)==patch_pin and sha(srg)==srg_pin and sha(mp)==map_pin
    args=(fg/"unix_args.txt").read_text().splitlines()
    legacycp=next(row.split("=",1)[1].split(":") for row in args if row.startswith("-DlegacyClassPath="))
    sdk=[(tag,Path(path).resolve()) for tag,path in (row.split("\t") for row in tsv.read_text().splitlines())]
    assert sdk[0][0]==pin and all(sha(path)==tag for tag,path in sdk)
    compiler_deps=[p for tag,p in sdk]
    dependencies=[install/p for p in legacycp]
    assert all(p.is_file() for p in dependencies)
    def run(log,*args):
        with (root/(log+".raw")).open("xb") as f:
            subprocess.run(list(map(str,args)),cwd=root,stdout=f,stderr=subprocess.STDOUT,check=True,timeout=100)
        return (root/(log+".raw")).read_text()
    for n in ("port","field"):
        source=ordinary/(n+("-source" if new else "-port"))/"src/main/java/seed/CriterionConsumer.java"
        pkg=root/n;pkg.mkdir()
        run(n+"-actual-javac",jdk/"javac","--release","17","-proc:none","-Werror","-Xlint:all",
            "-cp",os.pathsep.join(map(str,compiler_deps)),"-d",pkg,source)
    probe=root/"CriterionProbe.java"
    probe_source="""package seed;
import net.minecraft.advancements.critereon.*;
import net.minecraft.resources.*;
import net.minecraft.world.level.Level;
public final class CriterionProbe {
  public static void main(String[] noargs) throws ReflectiveOperationException {
    Class.forName("net.minecraft.SharedConstants").getMethod("m_142977_").invoke(null);
    Class.forName("net.minecraft.server.Bootstrap").getMethod("m_135870_").invoke(null);
    var id=new ResourceLocation("proof","criterion");
    ResourceKey<Level> generated=ResourceKey.create(ResourceKey.createRegistryKey(new ResourceLocation("minecraft","dimension")),new ResourceLocation("probe","a_test/dimension"));
    for(var key:java.util.List.of(Level.OVERWORLD,Level.NETHER,Level.END,generated)){
        var trigger=CriterionConsumer.create(id,key);
        if(trigger.getCriterion()!=id)throw new AssertionError("Trigger ID changed");
        var json=trigger.serializeToJson(new SerializationContext());
        var predicates=json.getAsJsonArray("player");
        if(predicates==null || predicates.size()!=1)throw new AssertionError(json);
        var one=predicates.get(0).getAsJsonObject();
        if(!one.get("condition").getAsString().equals("minecraft:entity_properties") ||
           !one.get("entity").getAsString().equals("this") ||
           !one.getAsJsonObject("predicate").getAsJsonObject("location").get("dimension").getAsString().equals(key.location().toString()))
           throw new AssertionError(json);
        System.out.println("PLAYER_DIMENSION "+json);
    }
  }
}
"""
    if not new:
        probe_source=probe_source.replace('new ResourceLocation("proof","criterion")',
            'java.util.Objects.requireNonNull(ResourceLocation.tryParse("proof:criterion"))').replace(
            'new ResourceLocation("minecraft","dimension")',
            'java.util.Objects.requireNonNull(ResourceLocation.tryParse("minecraft:dimension"))').replace(
            'new ResourceLocation("probe","a_test/dimension")',
            'java.util.Objects.requireNonNull(ResourceLocation.tryParse("probe:a_test/dimension"))')
    probe.write_text(probe_source)
    named=root/"port"; payload=root/"named.jar"; remap=root/"srg.jar"
    run("probe-javac",jdk/"javac","--release","17","-proc:none","-Werror","-Xlint:all","-cp",
        os.pathsep.join(map(str,[named,*compiler_deps])),"-d",named,probe)
    with zipfile.ZipFile(payload,"x",zipfile.ZIP_DEFLATED) as z:
        for p in sorted(named.rglob("*.class")):z.write(p,p.relative_to(named).as_posix())
    args_remap=[p for p in dict.fromkeys([*compiler_deps,patch,srg]) if p.is_file()]
    run("actual-fart",jdk/"java","-Xmx300m","-Djava.io.tmpdir="+str(root),"-XX:ActiveProcessorCount=2","-jar",fart,
        "--input",payload,"--output",remap,"--map",mp,"--reverse","--threads","1",*(x for p in args_remap for x in ("--lib",p)))
    checks=run("constructor-javap",jdk/"javap","-p","-c","-classpath",root/"field","seed.CriterionConsumer")
    wrapper="EntityPredicate.wrap" if new else "EntityPredicate$Composite.wrap"
    target="ContextAwarePredicate" if new else "EntityPredicate$Composite"
    assert checks.count(wrapper)==1 and checks.index(wrapper)<checks.index('TriggerInstance."<init>"')
    assert target+";)V" in checks
    raw=run("native-java",jdk/"java","-Xmx360m","-Dterminal.ansi=false","-Djava.io.tmpdir="+str(root),
        "-XX:+UseSerialGC","-XX:ActiveProcessorCount=2","-cp",os.pathsep.join(map(str,[remap,srg,*dependencies])),"seed.CriterionProbe")
    trace=[row.split("PLAYER_DIMENSION ",1)[1].strip() for row in raw.splitlines() if "PLAYER_DIMENSION " in row]
    assert len(trace)==4 and "probe:a_test/dimension" in trace[-1] and "/ERROR" not in raw
    all_traces.append(trace)
    print(label,sha(root/"native-java.raw"),len(trace),flush=True)
assert all_traces[0]==all_traces[1]
(root.parent/"player-dimension-trace.txt").write_text("\n".join(all_traces[0])+"\n")
print("NATIVE_PLAYER_DIMENSION_CRITERION_MATCH",sha(out/"player-dimension-trace.txt"),flush=True)
