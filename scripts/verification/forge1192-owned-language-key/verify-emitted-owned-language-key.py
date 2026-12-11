#!/usr/bin/env python3
"""Javac, genuine SRG remap, and tiny native ResourceLocation evaluation for ordinary outputs."""
import hashlib,os,re,subprocess,sys,zipfile
from pathlib import Path

if len(sys.argv)!=11:
    raise SystemExit("usage: verify-emitted-owned-language-key.py JDK_BIN MODERN_STOCK LEGACY_STOCK MODERN_TSV LEGACY_TSV FART MODERN_MAP LEGACY_MAP ORDINARY_OUT FRESH_OUT")
jdk,modern,legacy,modern_tsv,legacy_tsv,fart,modern_map,legacy_map,ordinary,out=map(lambda p:Path(p).resolve(),sys.argv[1:])
out.mkdir(mode=0o700)
def sha(p):
    with p.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
assert sha(fart)=="c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679"
traces={}
for current,install,tsv,mp,forge,mcp,sdkpin,srgpin,mappingpin in (
    (True,modern,modern_tsv,modern_map,"1.20.1-47.3.0","1.20.1-20230612.114412",
     "75f7b1672c1877a32e0253582f810b8d89c185e97e8ae10c30379f8d92ababab",
     "cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2",
     "9fde234239f3935d123001562044e0f1af40b9c4812d911b451cf95a96bbca06"),
    (False,legacy,legacy_tsv,legacy_map,"1.19.2-43.5.0","1.19.2-20220805.130853",
     "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b",
     "18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a",
     "9d8a44999f713d65954f535d2baf65707bb5f2307b56205fa9f1859a50cec2c7")):
    label="modern" if current else "legacy"
    lib=install/"libraries"
    froot=lib/"net/minecraftforge/forge"/forge
    srg=lib/"net/minecraft/server"/mcp/f"server-{mcp}-srg.jar"
    assert sha(srg)==srgpin and sha(mp)==mappingpin
    deps=[install/x for x in next(s.split("=",1)[1].split(":") for s in (froot/"unix_args.txt").read_text().splitlines() if s.startswith("-DlegacyClassPath="))]
    sdk=[(tag,Path(path).resolve()) for tag,path in (row.split("\t") for row in tsv.read_text().splitlines())]
    assert sdk[0][0]==sdkpin and all(sha(p)==tag for tag,p in sdk) and all(p.is_file() for p in deps)
    traces[label]={}
    for case in ("port","field"):
        stage=out/(label+"-"+case);stage.mkdir()
        named=stage/"named";named.mkdir()
        source=ordinary/(case+("-source" if current else "-port"))/"src/main/java/seed/LanguageConsumer.java"
        def run(log,*args):
            with (stage/(log+".raw")).open("xb") as f:
                subprocess.run(list(map(str,args)),cwd=stage,stdout=f,stderr=subprocess.STDOUT,check=True,timeout=80)
            return (stage/(log+".raw")).read_text()
        compiler=[jdk/"javac","--release","17","-proc:none","-Xlint:all"]
        log=run("exact-javac",*compiler,"-cp",os.pathsep.join(str(p) for h,p in sdk),"-d",named,source)
        warnings=[line for line in log.splitlines() if "warning:" in line]
        assert (len(warnings)==0 or
            (not current and len(warnings)==1 and re.search(
                r"warning: \[removal\] ResourceLocation\(String(?:,String)?\) in ResourceLocation has been deprecated and marked for removal$",warnings[0]))),log
        code=run("exact-javap",jdk/"javap","-c","-p","-classpath",named,"seed.LanguageConsumer")
        sig="toLanguageKey:(Ljava/lang/String;"+("Ljava/lang/String;" if current else "")+")Ljava/lang/String;"
        assert code.count(sig)==(2 if case=="port" else 1),code
        inp=stage/"input.jar"; output=stage/"srg.jar"
        with zipfile.ZipFile(inp,"x",zipfile.ZIP_DEFLATED) as z:
            z.write(named/"seed/LanguageConsumer.class","seed/LanguageConsumer.class")
        ancestry=list(dict.fromkeys([*(p for h,p in sdk),srg,*deps]))
        run("actual-fart",jdk/"java","-Xmx220m","-XX:+UseSerialGC","-XX:ActiveProcessorCount=2",
            "-Djava.io.tmpdir="+str(stage),"-jar",fart,"--input",inp,"--output",output,"--reverse","--map",mp,
            "--threads","1",*(x for p in ancestry for x in ("--lib",p)))
        runner=stage/"NativeLanguageProbe.java"
        body="""String[][] ids={{"minecraft:stone","minecraft.stone"},{"stone","minecraft.stone"},
          {"custom:folder/file","custom.folder/file"},{"name-space:foo_bar.7","name-space.foo_bar.7"},
          {"custom:","custom."},{":simple","minecraft.simple"}};
        for(var item:ids) {
          var keys=seed.LanguageConsumer.both(item[0]);
          if (!keys.equals(java.util.List.of("demo_topic."+item[1]+".title","demo_topic."+item[1]+".author")))
            throw new AssertionError(keys);
          System.out.println("LANG_PAIR "+String.join("|",keys));
        }""" if case=="port" else """String[][] ids={{"minecraft","stone"},{"custom","folder/file"},{"custom",""},
          {"ms-test","a.b_c-3"},{"minecraft","nested/a.b"}};
        for(var item:ids) {
          String value=seed.LanguageConsumer.two(item[0],item[1]);
          if(!value.equals("topic."+item[0]+"."+item[1]+"."))throw new AssertionError(value);
          System.out.println("LANG_PAIR "+value);
        }"""
        runner.write_text("public class NativeLanguageProbe {public static void main(String[] a) {"+body+"}}\n")
        c=os.pathsep.join(map(str,[stage,output,srg,*deps]))
        run("witness-javac",*compiler,"-Werror","-cp",c,"-d",stage,runner)
        raw=run("native-java",jdk/"java","-Xmx128m","-XX:+UseSerialGC","-XX:ActiveProcessorCount=2",
            "-Djava.io.tmpdir="+str(stage),"-cp",c,"NativeLanguageProbe")
        rows=[l.removeprefix("LANG_PAIR ") for l in raw.splitlines() if l.startswith("LANG_PAIR ")]
        assert len(rows)==(6 if case=="port" else 5) and "/ERROR" not in raw
        traces[label][case]=rows
        print(label,case,len(rows),len(warnings),sha(stage/"native-java.raw"),flush=True)
assert traces["modern"]==traces["legacy"]
trace=out/"language-key-trace.txt"
trace.write_text("\n".join(traces["modern"]["port"]+traces["modern"]["field"])+"\n")
print("NATIVE_OWNED_LANGUAGE_KEY_MATCH",sha(trace),flush=True)
