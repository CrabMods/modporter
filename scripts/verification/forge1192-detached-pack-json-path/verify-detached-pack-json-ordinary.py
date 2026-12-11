"""Replay a reviewed detached PackOutput path safety scope through ordinary ModPorter."""
from pathlib import Path
import hashlib,json,os,subprocess,sys

if len(sys.argv)!=6:
    raise SystemExit("Usage: verify-detached-pack-json-ordinary.py JAVA CP ORIGINAL_SDK_TSV TARGET_SDK_TSV FRESH_OUTPUT")
java,cp,src_pin,dst_pin,output=sys.argv[1:]
src_pin,dst_pin,output=map(lambda x:Path(x).resolve(),(src_pin,dst_pin,output))
output.mkdir(mode=0o700)
rid="forge1192-reviewed-detached-pack-json-path"
prefix="package sample;\npublic final class PackPath {\n"
body="    public static java.nio.file.Path make(String namespace,String key) {\n        "
tail="\n    }\n}\n"
java_rel="src/main/java/sample/PackPath.java"
metadata={"gradle.properties":"minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n",
          "build.gradle":"plugins {\n    id 'net.minecraftforge.gradle' version '[6.0,6.2)'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft \"net.minecraftforge:forge:${minecraft_version}-${forge_version}\"\n}\n",
          "gradle/wrapper/gradle-wrapper.properties":"distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n"}
def sha(data): return hashlib.sha256(data).hexdigest()
def files(path): return {p.relative_to(path).as_posix():sha(p.read_bytes()) for p in path.rglob("*") if p.is_file()}
def collect(o):
    if isinstance(o,dict):
        if o.get("ruleId")==rid: yield o
        for val in o.values(): yield from collect(val)
    if isinstance(o,list):
        for val in o: yield from collect(val)
def save(project,fname,value):
    f=project/fname;f.parent.mkdir(parents=True,exist_ok=True);f.write_text(value)
def build(which,label,category="DATA_PACK",folder="stalactites/entries"):
    base='java.nio.file.Path.of("generated")'
    enum="net.minecraft.data.PackOutput.Target."+category
    output_root={"DATA_PACK":"data","RESOURCE_PACK":"assets","REPORTS":"reports"}[category]
    locator="new net.minecraft.resources.ResourceLocation(namespace,key)"
    packs="new net.minecraft.data.PackOutput("+base+")"
    local_prefix=body
    fqn_key=locator
    dst='final java.nio.file.Path $mpTargetRoot0 = '+base+'.resolve("'+output_root+'");\n'
    dst+='final net.minecraft.resources.ResourceLocation $mpResourceId0 = '+fqn_key+';\n'
    dst+='return $mpTargetRoot0.resolve($mpResourceId0.getNamespace()).resolve("'+folder+'").resolve($mpResourceId0.getPath() + ".json");'
    extra=""
    if which=="folder": folder="../"+folder
    if which=="stored":
        local_prefix+="var existing="+packs+";\n        "
        packs="existing"
    if which=="variable-id":
        local_prefix+="var location="+locator+";\n        "
        locator="location"
    if which=="dynamic-enum":
        local_prefix+='var kind='+enum+';\n        '
        enum="kind"
    if which=="shadow":
        packs="new PackOutput("+base+")"
        enum="PackOutput.Target."+category
        extra=' static final class PackOutput { PackOutput(java.nio.file.Path r){} enum Target {DATA_PACK} PackOutput createPathProvider(Target t,String folder){return this;} java.nio.file.Path json(net.minecraft.resources.ResourceLocation i){return java.nio.file.Path.of("fake");}}\n'
    if which=="path-shadow":
        extra=' static final H java = new H(); static final class H { H nio=this,file=this,Path=this; java.nio.file.Path of(String a){return null;}}\n'
    if which=="drift": dst=dst.replace(' + ".json"', ' + ".unreviewed"')
    expression=f'return {packs}.createPathProvider({enum},"{folder}").json({locator});'
    root=output/label;root.mkdir()
    src=root/"src"; stg=root/"stg"; dest=root/"port"
    for p in (src,stg):
        for n,s in metadata.items(): save(p,n,s)
    save(src,java_rel,prefix+extra+local_prefix+expression+tail)
    save(stg,java_rel,prefix+extra+local_prefix+dst+tail)
    before=files(src); target=files(stg)
    proof=root/"proof.tsv"; report=root/"report.json"
    proof.write_text("\n".join(["profile\tPUBLISHER_1201_TO_FORGE_435_DETACHED_PACK_JSON_PATH",*[f"file\t{v}\t{k}" for k,v in sorted(before.items())],
                                     "staged\t"+str(stg),"modern-classpath\t"+str(src_pin),"target-classpath\t"+str(dst_pin)])+"\n")
    cmd=[java,"-XX:+PerfDisableSharedMem","-Xmx384m","-cp",cp,"com.modporter.cli.MainKt",
         "analyze" if which=="default" else "port","--src",str(src),"--from","forge@1.20.1","--to","forge@1.19.2","--experimental","--rule-report",str(report)]
    if which!="default": cmd+=["--route-rule-inputs",str(proof),"--out",str(dest),"--offline","--no-resolve-deps"]
    if which=="dry":cmd+=["--dry-run"]
    p=subprocess.run(cmd,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,check=False,timeout=90)
    r=p.stdout;(root/"raw.log").write_bytes(r)
    reasons={"folder":"literal relative pack subdirectory","stored":"stored or foreign PackOutput","variable-id":"direct native non-null ResourceLocation","dynamic-enum":"Dynamic pack target",
             "shadow":"unproved binary source member","path-shadow":"Path.of must be supplied by the Java platform","drift":"bytes differ from the closed plan"}
    assert files(src)==before and files(stg)==target
    if which in reasons:
        assert p.returncode==1 and reasons[which].encode() in r and not dest.exists() and not report.exists(),(label,p.returncode,r.decode())
    else:
        assert p.returncode==0 and report.is_file(),(label,p.returncode,r.decode())
        rows=list(collect(json.loads(report.read_bytes())))
        assert (not rows if which=="default" else rows and rows[0]["accepted"]==1 and rows[0]["changes"]==1),rows
        if which=="ok": assert files(dest)[java_rel]==target[java_rel]
        else: assert not dest.exists()
    print(label,p.returncode,sha(r),flush=True)

selection=os.environ.get("MODPORTER_DETACHED_PACK_FIXTURE")
if selection is None:
    build("ok","data")
    build("ok","assets","RESOURCE_PACK","models/item")
    build("ok","reports","REPORTS","manifest")
    for m in ("default","dry","folder","stored","variable-id","dynamic-enum","shadow","path-shadow","drift"):
        build(m,m)
elif selection=="path-shadow":
    build("path-shadow","path-shadow")
elif selection=="review-check":
    build("ok","data")
    build("path-shadow","path-shadow")
else:
    raise SystemExit("Unknown optional independent replay case")
