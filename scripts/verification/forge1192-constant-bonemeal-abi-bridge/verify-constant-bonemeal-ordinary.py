"""Exercise exact older/native BonemealableBlock API through ordinary ModPorter Port."""
from pathlib import Path
import hashlib,json,os,subprocess,sys

if len(sys.argv)!=6:
    raise SystemExit("Usage: verify-constant-bonemeal-ordinary.py JAVA CLI_CP MODERN_TSV TARGET_TSV FRESH_OUTPUT")
java,cp,src_pin,dst_pin,out=sys.argv[1:]
src_pin,dst_pin,out=map(lambda x:Path(x).resolve(),(src_pin,dst_pin,out))
out.mkdir(mode=0o700)
rid="forge1192-reviewed-constant-bonemeal-abi-bridge"
rel="src/main/java/example/ReviewedCrop.java"
meta={"gradle.properties":"minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n",
      "build.gradle":"plugins {\n    id 'net.minecraftforge.gradle' version '[6.0,6.2)'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft \"net.minecraftforge:forge:${minecraft_version}-${forge_version}\"\n}\n",
      "gradle/wrapper/gradle-wrapper.properties":"distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n"}
profile="profile\tPUBLISHER_1201_TO_FORGE_435_CONSTANT_BONEMEAL_ABI"
def sha(b):return hashlib.sha256(b).hexdigest()
def tree(p):return {x.relative_to(p).as_posix():sha(x.read_bytes()) for x in p.rglob("*") if x.is_file()}
def write(root,name,message):
    p=root/name;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(message)
def report_rows(data):
    if isinstance(data,dict):
        if data.get("ruleId")==rid: yield data
        for v in data.values():yield from report_rows(v)
    if isinstance(data,list):
        for v in data:yield from report_rows(v)
def create(case):
    opt="false" if case=="constant-false" else "true"
    shape="""package example;
import net.minecraft.world.level.block.BonemealableBlock;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.Level;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.util.RandomSource;

public class ReviewedCrop implements BonemealableBlock {
    @Override
    public boolean isValidBonemealTarget(LevelReader world,BlockPos pos,BlockState state,boolean client) {
        return @RESULT@;
    }
    @Override
    public boolean isBonemealSuccess(Level world,RandomSource random,BlockPos pos,BlockState state){return true;}
    @Override
    public void performBonemeal(ServerLevel world,RandomSource random,BlockPos pos,BlockState state){}
}
"""
    declaration="    @Override\n    public boolean isValidBonemealTarget"
    bridge="""    @java.lang.Override
public boolean isValidBonemealTarget(net.minecraft.world.level.BlockGetter $mpGetter, net.minecraft.core.BlockPos $mpPos, net.minecraft.world.level.block.state.BlockState $mpState, boolean $mpClient) {
    if ($mpGetter == null || $mpGetter instanceof net.minecraft.world.level.LevelReader) {
        return this.isValidBonemealTarget((net.minecraft.world.level.LevelReader)$mpGetter, $mpPos, $mpState, $mpClient);
    }
    return @RESULT@;
}

    public boolean isValidBonemealTarget"""
    assert shape.count(declaration)==1
    source=shape.replace("@RESULT@",opt)
    candidate=shape.replace(declaration,bridge).replace("@RESULT@",opt)
    if case=="dynamic-body":source=source.replace("return "+opt+";","return client;",1)
    if case=="stale-stage":candidate=candidate.replace("return "+opt+";","return false;",1)
    extra={}
    if case=="shadow":
        interface="""package example;
interface CustomBonemeal {
  boolean isValidBonemealTarget(net.minecraft.world.level.LevelReader x,net.minecraft.core.BlockPos p,net.minecraft.world.level.block.state.BlockState s,boolean client);
  boolean isBonemealSuccess(net.minecraft.world.level.Level level,net.minecraft.util.RandomSource r,net.minecraft.core.BlockPos p,net.minecraft.world.level.block.state.BlockState s);
  void performBonemeal(net.minecraft.server.level.ServerLevel level,net.minecraft.util.RandomSource r,net.minecraft.core.BlockPos p,net.minecraft.world.level.block.state.BlockState s);
}
"""
        extra["src/main/java/example/CustomBonemeal.java"]=interface
        source=source.replace("implements BonemealableBlock","implements CustomBonemeal")
        candidate=candidate.replace("implements BonemealableBlock","implements CustomBonemeal")
    if case=="legacy-overload":
        extra["src/main/java/example/Outside.java"]="package example; class Outside { boolean isValidBonemealTarget(net.minecraft.world.level.BlockGetter x,net.minecraft.core.BlockPos p,net.minecraft.world.level.block.state.BlockState s,boolean v){return v;} }"
    if case=="class-child":
        extra["src/main/java/example/ObservedChild.java"]="""package example;
public class ObservedChild extends ReviewedCrop {
    public final java.util.List<Boolean> calls=new java.util.ArrayList<>();
    @Override public boolean isValidBonemealTarget(net.minecraft.world.level.LevelReader reader,net.minecraft.core.BlockPos p,net.minecraft.world.level.block.state.BlockState state,boolean client) {
        calls.add(reader==null); return client;
    }
}
"""
    root=out/case;root.mkdir()
    src=root/"src";stage=root/"stage";dist=root/"port";log=root/"cli.raw";rr=root/"report.json"
    for folder,bytes in [(src,source),(stage,candidate)]:
        for p,text in (meta|extra).items():write(folder,p,text)
        write(folder,rel,bytes)
    pre=tree(src);post=tree(stage)
    proof=root/"proof.tsv"
    expected=src_pin if case=="wrong-pin" else dst_pin
    proof.write_text("\n".join([profile,*["file\t"+v+"\t"+k for k,v in sorted(pre.items())],
                                  "staged\t"+str(stage),"modern-classpath\t"+str(src_pin),"target-classpath\t"+str(expected)])+"\n")
    cmd=[java,"-XX:+PerfDisableSharedMem","-Xmx384m","-cp",cp,"com.modporter.cli.MainKt","analyze" if case=="default" else "port",
         "--src",str(src),"--from","forge@1.20.1","--to","forge@1.19.2","--experimental","--rule-report",str(rr)]
    if case!="default": cmd+=["--route-rule-inputs",str(proof),"--out",str(dist),"--offline","--no-resolve-deps"]
    if case=="dry": cmd+=["--dry-run"]
    p=subprocess.run(cmd,capture_output=True,timeout=90,check=False);raw=p.stdout+p.stderr
    log.write_bytes(raw)
    assert tree(src)==pre and tree(stage)==post
    failures={"dynamic-body":"only the original public native callback","stale-stage":"bytes differ from the closed plan",
              "wrong-pin":"Wrong verified","shadow":"does not directly implement the exact native bonemeal interface",
              "legacy-overload":"An authored legacy BlockGetter overload"}
    if case in failures:
        assert p.returncode==1 and failures[case].lower().encode() in raw.lower() and not dist.exists() and not rr.exists(),(case,p.returncode,raw.decode())
    else:
        assert p.returncode==0 and rr.exists(),(case,p.returncode,raw.decode())
        rows=list(report_rows(json.loads(rr.read_bytes())))
        assert (not rows if case=="default" else rows and rows[0]["accepted"]==1 and rows[0]["changes"]==1),rows
        if case in ("default","dry"): assert not dist.exists()
        else: assert (dist/rel).read_text()==candidate and all((dist/k).read_text()==v for k,v in extra.items())
    print(case,p.returncode,sha(raw),flush=True)
for case in os.environ.get("MODPORTER_CONSTANT_BONEMEAL_CASES","constant-true,constant-false,class-child,default,dry,dynamic-body,stale-stage,wrong-pin,shadow,legacy-overload").split(","):
    create(case)
