"""Exercise reviewed native ArmorStand instance access through ModPorter's normal CLI."""
import hashlib,json,os,subprocess,sys
from pathlib import Path
if len(sys.argv)!=6:
    raise SystemExit("Usage: verify-armor-arms-access-ordinary.py JAVA CLI_CP ORIGINAL_AT_TSV TARGET_AT_TSV FRESH_OUTPUT")
jdk,cp,modern,legacy,out=sys.argv[1:]
modern,legacy,out=map(lambda p:Path(p).resolve(),(modern,legacy,out))
out.mkdir(mode=0o700)
prefix="profile\tPUBLISHER_1201_TO_FORGE_435_ARMOR_STAND_ARMS_ACCESS"
directive="public net.minecraft.world.entity.decoration.ArmorStand m_31675_(Z)V\n"
at="src/main/resources/META-INF/accesstransformer.cfg"
jpath="src/main/java/example/ArmsFixture.java"
builder="plugins {\n    id 'net.minecraftforge.gradle' version '[6.0,6.2)'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n    accessTransformer = file('"+at+"')\n}\ndependencies {\n    minecraft \"net.minecraftforge:forge:${minecraft_version}-${forge_version}\"\n}\n"
meta={"build.gradle":builder,"gradle.properties":"minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n",
      "gradle/wrapper/gradle-wrapper.properties":"distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n"}
course="""package example;
import net.minecraft.world.entity.decoration.ArmorStand;
public final class ArmsFixture {
    public static void show(Object receiver) {
        if(receiver instanceof ArmorStand stand) { stand.setShowArms(true); }
    }
    public static void hide(ArmorStand stand) {
        stand.setShowArms(false);
    }
}
"""
def digest(b):return hashlib.sha256(b).hexdigest()
def snapshot(root):return {p.relative_to(root).as_posix():digest(p.read_bytes()) for p in root.rglob("*") if p.is_file()}
def write(root,rel,data):
    p=root/rel;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(data)
def collect(a):
    if isinstance(a,dict):
        if a.get("ruleId")=="forge1192-reviewed-armor-stand-arms-access":yield a
        for v in a.values():yield from collect(v)
    if isinstance(a,list):
        for v in a:yield from collect(v)
def one(case):
    space=out/case;space.mkdir(); src=space/"src"; staged=space/"staged"; output=space/"port"
    extra="# Existing module-owned AT entries are kept byte-for-byte.\npublic net.minecraft.world.level.block.Block f_49787_\n"
    code=course
    edit=extra+directive
    if case=="fqn":code=course.replace("instanceof ArmorStand stand","instanceof net.minecraft.world.entity.decoration.ArmorStand stand")
    if case=="source-shadow":
        code=course.replace("import net.minecraft.world.entity.decoration.ArmorStand;","").replace(
            "    public static void show", """    static class ArmorStand { void setShowArms(boolean flag){} }
    public static void show""")
    if case=="conflict":extra+="public-f net.minecraft.world.entity.decoration.ArmorStand *()\n";edit=extra+directive
    if case=="no-owner":local_meta=meta|{"build.gradle":builder.replace("    accessTransformer = file('"+at+"')\n","")}
    else:local_meta=meta
    if case=="stale":edit+="public net.minecraft.world.entity.decoration.ArmorStand m_31671_()Z\n"
    if case=="open":code=course.replace("stand.setShowArms(false);","stand.setShowArms(prop());").replace("    public static void show","    private static boolean prop(){return true;}\n    public static void show")
    if case=="method-ref":code=course.replace("stand.setShowArms(false);","java.util.function.Consumer<Boolean> x=stand::setShowArms; x.accept(false);")
    for p in (src,staged):
        for k,v in local_meta.items():write(p,k,v)
        write(p,jpath,code)
    write(src,at,extra);write(staged,at,edit)
    a=snapshot(src); b=snapshot(staged)
    proof=space/"proof.tsv"; report=space/"rule-report.json"
    proof.write_text("\n".join([prefix,*["file\t"+v+"\t"+p for p,v in sorted(a.items())],
        "staged\t"+str(staged),"modern-classpath\t"+str(modern),"target-classpath\t"+str(modern if case=="wrong-pin" else legacy)])+"\n")
    cmd=[jdk,"-XX:+PerfDisableSharedMem","-Xmx384m","-cp",cp,"com.modporter.cli.MainKt","analyze" if case=="default" else "port",
         "--src",str(src),"--from","forge@1.20.1","--to","forge@1.19.2","--experimental","--rule-report",str(report)]
    if case!="default":
        cmd+=["--route-rule-inputs",str(proof),"--out",str(output),"--offline","--no-resolve-deps"]
    if case=="dry":cmd+=["--dry-run"]
    p=subprocess.run(cmd,capture_output=True,check=False,timeout=90)
    raw=p.stdout+p.stderr
    (space/"raw.log").write_bytes(raw)
    assert a==snapshot(src) and b==snapshot(staged)
    failures={"open":"local receiver and a literal Boolean flag","method-ref":"method references are outside","conflict":"already configured or conflicts","no-owner":"supported ForgeGradle accessTransformer owner",
              "stale":"must add exactly the native arms setter","wrong-pin":"Wrong named official ArmorStand compiler access projection",
              "source-shadow":"unproved binary source member"}
    if case in failures:
        assert p.returncode==1 and failures[case].encode() in raw and not output.exists() and not report.exists(),(case,p.returncode,raw.decode())
    else:
        assert p.returncode==0 and report.exists(),(case,p.returncode,raw.decode())
        result=list(collect(json.loads(report.read_bytes())))
        assert not result if case=="default" else result and result[0]["accepted"]==1 and result[0]["changes"]==1,result
        if case in ("authored-shaped","fqn"):
            assert (output/at).read_text()==edit and (output/jpath).read_text()==code
        else:assert not output.exists()
    print(case,p.returncode,digest(raw),flush=True)
cases=os.environ.get("MODPORTER_ARMOR_ARMS_REPLAY","authored-shaped,fqn,default,dry,open,conflict,no-owner,stale,wrong-pin,source-shadow,method-ref")
for c in cases.split(","):one(c)
