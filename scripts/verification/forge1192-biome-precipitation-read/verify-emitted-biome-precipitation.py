#!/usr/bin/env python3
"""Compile ordinary outputs and compare native climate-presence behavior without starting FML or a world."""
import hashlib,os,subprocess,sys,zipfile
from pathlib import Path

if len(sys.argv)!=11:
    raise SystemExit("usage: verify-emitted-biome-precipitation.py JDK_BIN MODERN_INSTALL LEGACY_INSTALL MODERN_TSV LEGACY_TSV FART MODERN_MAP LEGACY_MAP ORDINARY_OUT FRESH_OUT")
jdk,modern,legacy,modern_tsv,legacy_tsv,fart,modern_map,legacy_map,ordinary,out=map(lambda p:Path(p).resolve(),sys.argv[1:])
def sha(path):
    with path.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
assert sha(fart)=="c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679"
out.mkdir(mode=0o700)
roles=(
    (True,modern,modern_tsv,modern_map,"1.20.1-47.3.0","1.20.1-20230612.114412",
     "31c34f58a47f92d2c364a5093da4f81b6555292e925e1e35a0782b8d5f5f9fc5",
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
        source=ordinary/(n+("-source" if new else "-port"))/"src/main/java/seed/WeatherConsumer.java"
        pkg=root/n;pkg.mkdir()
        run(n+"-actual-javac",jdk/"javac","--release","17","-proc:none","-Werror","-Xlint:all",
            "-cp",os.pathsep.join(map(str,compiler_deps)),"-d",pkg,source)
    probe=root/"WeatherProbe.java"
    probe.write_text("""package seed;
import net.minecraft.world.level.biome.*;
public final class WeatherProbe {
  static Biome fixture(String mode, float temp) {
    return new Biome.BiomeBuilder().@SET@.temperature(temp).downfall(0.2f)
      .specialEffects(new BiomeSpecialEffects.Builder().fogColor(1).waterColor(2).waterFogColor(3).skyColor(4).build())
      .mobSpawnSettings(MobSpawnSettings.EMPTY).generationSettings(BiomeGenerationSettings.EMPTY).build();
  }
  public static void main(String[] noargs) throws ReflectiveOperationException {
    net.minecraft.SharedConstants.tryDetectVersion();
    Class.forName("net.minecraft.server.Bootstrap").getMethod("m_135870_").invoke(null);
    for(String mode : new String[]{"NONE","RAIN","SNOW"}) for(float t : new float[]{-0.5f,0.0f,0.149999f,0.15f,0.9f}) {
      boolean expect=!mode.equals("NONE");
      var result=fixture(mode,t);
      if(WeatherConsumer.wet(result)!=expect || WeatherConsumer.dry(result)==expect) throw new AssertionError(mode);
      System.out.println("PRECIP_READ "+mode+":"+Float.floatToIntBits(t)+":"+expect);
    }
    try { WeatherConsumer.wet(null); throw new AssertionError("Null receiver unexpectedly accepted"); }
    catch (NullPointerException expected) { System.out.println("PRECIP_READ NULL_NPE"); }
  }
}
""".replace("@SET@","hasPrecipitation(!mode.equals(\"NONE\"))" if new else "precipitation(Biome.Precipitation.valueOf(mode))"))
    # The two independent caller classes have the same FQN. Package and execute only the
    # positive direct and negated fixture here; the separate guard is compiled and inspected.
    named=root/"port"; payload=root/"named.jar"; remap=root/"srg.jar"
    run("probe-javac",jdk/"javac","--release","17","-proc:none","-Werror","-Xlint:all","-cp",
        os.pathsep.join(map(str,[named,*compiler_deps])),"-d",named,probe)
    with zipfile.ZipFile(payload,"x",zipfile.ZIP_DEFLATED) as z:
        for p in sorted(named.rglob("*.class")):z.write(p,p.relative_to(named).as_posix())
    args_remap=[p for p in dict.fromkeys([*compiler_deps,patch,srg]) if p.is_file()]
    run("actual-fart",jdk/"java","-Xmx300m","-Djava.io.tmpdir="+str(root),"-XX:ActiveProcessorCount=2","-jar",fart,
        "--input",payload,"--output",remap,"--map",mp,"--reverse","--threads","1",*(x for p in args_remap for x in ("--lib",p)))
    checks=run("guard-javap",jdk/"javap","-p","-c","-classpath",root/"field","seed.WeatherConsumer")
    assert checks.index("ifeq")<checks.index("Biome."+("hasPrecipitation" if new else "getPrecipitation"))
    if not new:assert "Biome$Precipitation.NONE" in checks
    raw=run("native-java",jdk/"java","-Xmx360m","-Dterminal.ansi=false","-Djava.io.tmpdir="+str(root),
        "-XX:+UseSerialGC","-XX:ActiveProcessorCount=2","-cp",os.pathsep.join(map(str,[remap,srg,*dependencies])),"seed.WeatherProbe")
    trace=[row.split("PRECIP_READ ",1)[1].strip() for row in raw.splitlines() if "PRECIP_READ " in row]
    assert len(trace)==16 and trace[-1]=="NULL_NPE" and "/ERROR" not in raw
    all_traces.append(trace)
    print(label,sha(root/"native-java.raw"),len(trace),flush=True)
assert all_traces[0]==all_traces[1]
(root.parent/"precipitation-trace.txt").write_text("\n".join(all_traces[0])+"\n")
print("NATIVE_PRECIPITATION_READ_MATCH",sha(out/"precipitation-trace.txt"),flush=True)
