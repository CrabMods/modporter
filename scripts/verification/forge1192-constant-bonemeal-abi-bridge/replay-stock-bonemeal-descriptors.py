"""Exact old/new native interface call descriptors with no opened world."""
import hashlib,os,subprocess,sys
from pathlib import Path
if len(sys.argv)!=5:
    raise SystemExit("Usage: replay-stock-bonemeal-descriptors.py JDK17_BIN FORGE47_3_INSTALL FORGE43_5_INSTALL FRESH_OUTPUT")
jdk,original,target,out=map(lambda p:Path(p).resolve(),sys.argv[1:])
fixture=Path(__file__).with_name("BonemealNativeInterface.java.in").read_text()
out.mkdir(mode=0o700)
common=[]
selected=os.environ.get("MODPORTER_BONEMEAL_SIDE")
assert selected in (None,"original","target")
for role,stock,mc,pin in [
    ("original",original,"1.20.1-20230612.114412","cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2"),
    ("target",target,"1.19.2-20220805.130853","18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a")
]:
    if selected not in (None,role):continue
    modern=role=="original";d=out/role;d.mkdir()
    lib=stock/"libraries"
    official=lib/"net/minecraft/server"/mc/f"server-{mc}-srg.jar"
    with official.open("rb") as f:
        assert hashlib.file_digest(f,"sha256").hexdigest()==pin
    path=d/"BonemealNativeInterface.java"
    def bridge(value):
        return "" if modern else """@Override public boolean m_7370_(BlockGetter w,BlockPos p,BlockState b,boolean c){
            if(w==null || w instanceof LevelReader)return this.m_7370_((LevelReader)w,p,b,c);
            return """+value+""";
        }"""
    target_only="" if modern else """
        var getter=unread(BlockGetter.class);
        if(!yes.m_7370_(getter,null,null,false) || no.m_7370_(getter,null,null,true) ||
          !Observer.calls.equals(List.of(false,true)) || reads!=0)throw new AssertionError("Legacy-only receiver");
        System.out.println("TARGET_ONLY native BlockGetter yes=true no=false reads=0");
    """
    path.write_text(fixture.replace("@RETAINED_OVERRIDE@","@Override" if modern else "")
                    .replace("@BRIDGE_YES@",bridge("true")).replace("@BRIDGE_NO@",bridge("false")).replace("@TARGET_ONLY@",target_only))
    cp=os.pathsep.join(map(str,[official,*sorted(p for p in lib.rglob("*.jar") if p!=official)]))
    with (d/"compile.raw").open("xb") as f:
        subprocess.run([jdk/"javac","--release","17","-proc:none","-Werror","-Xlint:all","-cp",cp,"-d",d,path],check=True,stdout=f,stderr=subprocess.STDOUT,timeout=60)
    p=subprocess.run([jdk/"java","-Xmx360m","-Djava.io.tmpdir="+str(d),"-cp",str(d)+os.pathsep+cp,"BonemealNativeInterface"],
                     capture_output=True,timeout=60,check=False)
    (d/"run.raw").write_bytes(p.stdout);(d/"stderr.raw").write_bytes(p.stderr)
    print(role,p.returncode,hashlib.sha256(p.stdout).hexdigest(),flush=True)
    assert p.returncode==0 and not p.stderr and b"/ERROR" not in p.stdout,p.stderr.decode()
    rendered=[r.split(b"[STDOUT]: ",1)[-1] for r in p.stdout.splitlines()]
    mark=b"COMMON yes=true no=false child=true,null-child=false reads=0 dispatch=[false,true]"
    assert rendered.count(mark)==1,p.stdout
    assert (rendered.count(b"TARGET_ONLY native BlockGetter yes=true no=false reads=0")==1)==(role=="target")
    common.append(mark)
assert len(common)==(1 if selected else 2) and len(set(common))==1
