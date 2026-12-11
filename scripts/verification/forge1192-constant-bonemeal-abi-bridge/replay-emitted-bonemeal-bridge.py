"""Independent javac, genuine remap and native Java interface execution of ordinary Port output."""
import hashlib,os,subprocess,sys,zipfile
from pathlib import Path

if len(sys.argv)!=11 or sys.argv[1] not in {"original","target"}:
    raise SystemExit("Usage: replay-emitted-bonemeal-bridge.py ROLE JAVA_BIN FORGE_INSTALL VERIFIED_TSV FART SRG_TO_OFFICIAL_MAP ORDINARY_REPLAY_DIR FRESH_OUT FIRST_CASE SECOND_CASE")
role=sys.argv[1]
jdk,stock,tsv,fart,mapping,suite,out=map(lambda p:Path(p).resolve(),sys.argv[2:9])
cases=sys.argv[9:]
assert cases==["constant-false","class-child"]
modern=role=="original"
mc="1.20.1-20230612.114412" if modern else "1.19.2-20220805.130853"
lib=stock/"libraries"
stockcp=lib/"net/minecraft/server"/mc/f"server-{mc}-srg.jar"
def sha(p):
    with p.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
assert sha(stockcp)==("cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2" if modern else "18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a")
assert sha(mapping)==("9fde234239f3935d123001562044e0f1af40b9c4812d911b451cf95a96bbca06" if modern else "9d8a44999f713d65954f535d2baf65707bb5f2307b56205fa9f1859a50cec2c7")
assert sha(fart)=="c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679"
entries=[(h,Path(p).resolve()) for h,p in (z.split("\t") for z in tsv.read_text().splitlines())]
assert entries[0][0]==("6477ca745166736cb70d6782636bdb937fec8d8d912b850fc4bb620a44c30e0a" if modern else "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b")
assert all(sha(p)==h for h,p in entries)
deps=[stockcp,*sorted(x for x in lib.rglob("*.jar") if x!=stockcp)]
remap_cp=list(dict.fromkeys([*(x for h,x in entries),*deps]))
out.mkdir(mode=0o700)
for case in cases:
    child=case=="class-child"
    p=out/case;p.mkdir()
    named=p/"named";named.mkdir()
    actual=suite/case/("src" if modern else "port")/"src/main/java/example"
    selected=sorted(actual.glob("*.java"))
    assert len(selected)==(2 if child else 1)
    if child:
        same=suite/"constant-true"/("src" if modern else "port")/"src/main/java/example/ReviewedCrop.java"
        assert sha(same)==sha(actual/"ReviewedCrop.java")
    def launched(n,argv):
        with (p/(n+".raw")).open("xb") as f:
            subprocess.run(list(map(str,argv)),stdout=f,stderr=subprocess.STDOUT,check=True,timeout=90,cwd=p)
    launched("exact-emission-javac",[jdk/"javac","--release","17","-proc:none","-Werror","-Xlint:all","-cp",
        os.pathsep.join(str(x) for h,x in entries),"-d",named,*selected])
    launched("native-overloads-javap",[jdk/"javap","-c","-p","-classpath",named,"example.ReviewedCrop"])
    javap=(p/"native-overloads-javap.raw").read_text()
    assert javap.count("public boolean isValidBonemealTarget(")==(1 if modern else 2)
    if not modern: assert "Method isValidBonemealTarget:(Lnet/minecraft/world/level/LevelReader;" in javap
    namedjar=p/"actual-named.jar";srg=p/"actual-srg.jar"
    with zipfile.ZipFile(namedjar,"x",zipfile.ZIP_DEFLATED) as z:
        for x in sorted(named.rglob("*.class")):z.write(x,x.relative_to(named).as_posix())
    launched("actual-srg-fart",[jdk/"java","-Xmx300m","-XX:ActiveProcessorCount=2","-Djava.io.tmpdir="+str(p),"-jar",fart,
        "--input",namedjar,"--output",srg,"--map",mapping,"--reverse","--threads","1",*[x for j in remap_cp for x in ("--lib",j)]])
    test=p/"EmittedBridgeRunner.java"
    test.write_text("""import java.lang.reflect.Proxy;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.BonemealableBlock;
import example.ReviewedCrop;
class EmittedBridgeRunner {
    static <T>T noReads(Class<T> type){
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(o,m,a)->{throw new AssertionError(m);}));
    }
    public static void main(String[] unused) {
        net.minecraft.SharedConstants.m_142977_(); net.minecraft.server.Bootstrap.m_135870_();
        BonemealableBlock crop=new ReviewedCrop(); var reader=noReads(LevelReader.class);
        boolean answer=crop.m_7370_(reader,null,null,false);
        if(answer!=@BRANCH@)throw new AssertionError("Wrong dispatcher value");
        @CHILD@
        @TARGET_CHECK@
        System.out.println("EMITTED_NATIVE "+answer+" @LABEL@");
    }
}
""".replace("@BRANCH@",str(child).lower()).replace("@LABEL@",case).replace("@CHILD@","" if not child else """
        var owner=new example.ObservedChild(); BonemealableBlock via=owner;
        if(!via.m_7370_(reader,null,null,true) || via.m_7370_(null,null,null,false) ||
           !owner.calls.equals(java.util.List.of(false,true))) throw new AssertionError(owner.calls);
""").replace("@TARGET_CHECK@","" if modern else
        'if(crop.m_7370_(noReads(BlockGetter.class),null,null,false)!=answer)throw new AssertionError("Legacy interface-only fallback");'))
    runtime=os.pathsep.join(map(str,[p,srg,*deps]))
    launched("stock-interface-fixture-javac",[jdk/"javac","--release","17","-proc:none","-Werror","-Xlint:all","-cp",runtime,"-d",p,test])
    launched("genuine-emitted-run",[jdk/"java","-Xmx360m","-XX:ActiveProcessorCount=2","-Djava.io.tmpdir="+str(p),"-cp",runtime,"EmittedBridgeRunner"])
    log=(p/"genuine-emitted-run.raw").read_bytes()
    marker=f"EMITTED_NATIVE {str(child).lower()} {case}".encode()
    assert log.count(marker)==1 and b"/ERROR" not in log,log
    print(role,case,sha(actual/"ReviewedCrop.java"),sha(srg),hashlib.sha256(log).hexdigest(),flush=True)
