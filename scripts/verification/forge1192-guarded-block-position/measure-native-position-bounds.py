#!/usr/bin/env python3
"""Probe exact installed native Position argument dispatch, floor and exceptional behavior."""
import hashlib,os,subprocess,sys
from pathlib import Path

if len(sys.argv)!=5:
    raise SystemExit("usage: measure-native-position-bounds.py JDK_BIN MODERN_STOCK LEGACY_STOCK FRESH_OUTPUT")
jdk,modern,legacy,out=map(lambda p:Path(p).resolve(),sys.argv[1:])
out.mkdir(mode=0o700)
def sha(p):
    with p.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
SOURCETEXT="""import net.minecraft.core.*;
import java.util.*;
class CoordinateProbe {
  static final class Tracked implements Position {
    final double x,y,z; final int fail; final StringBuilder calls=new StringBuilder();
    Tracked(double a,double b,double c,int fail){x=a;y=b;z=c;this.fail=fail;}
    double step(char axis,int index,double value){calls.append(axis);if(index==fail)throw new IllegalStateException("axis:"+axis);return value;}
    public double m_7096_(){return step('x',1,x);}
    public double m_7098_(){return step('y',2,y);}
    public double m_7094_(){return step('z',3,z);}
  }
  static BlockPos nativePoint(Position point){return @CALL@;}
  public static void main(String[] args){
    double[] v={-0.0,0.0,-0.1,-1.9,0.1,1.9,-2147483648d,2147483647d,-2147483649d,
      2147483648d,Double.NEGATIVE_INFINITY,Double.POSITIVE_INFINITY,Double.NaN};
    for(int i=0;i<v.length;i++)for(int j=0;j<v.length;j++)for(int k=0;k<v.length;k++){
      var arg=new Tracked(v[i],v[j],v[k],0);
      var p=nativePoint(arg);
      if(!"xyz".equals(arg.calls.toString()))throw new AssertionError(arg.calls);
      System.out.println("POINT "+i+":"+j+":"+k+" "+p.m_123341_()+":"+p.m_123342_()+":"+p.m_123343_());
    }
    for(int i=1;i<=3;i++){
      var arg=new Tracked(0,0,0,i);
      try {nativePoint(arg);throw new AssertionError();} catch(IllegalStateException e) {
        if(!"xyz".substring(0,i).equals(arg.calls.toString()))throw new AssertionError(arg.calls);
        System.out.println("THROW "+e.getMessage()+":"+arg.calls);
      }
    }
    try {nativePoint(null);throw new AssertionError();} catch(NullPointerException e) {
      System.out.println("NULL "+e.getClass().getName()+":"+e.getMessage());
    }
  }
}
"""
rows=[]
for current,location,v,mc,pin in (
    (True,modern,"1.20.1-47.3.0","1.20.1-20230612.114412","cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2"),
    (False,legacy,"1.19.2-43.5.0","1.19.2-20220805.130853","18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a")):
    lib=location/"libraries"
    args=(lib/"net/minecraftforge/forge"/v/"unix_args.txt").read_text().splitlines()
    libs=[location/p for p in next(s.split("=",1)[1].split(":") for s in args if s.startswith("-DlegacyClassPath="))]
    srg=lib/"net/minecraft/server"/mc/f"server-{mc}-srg.jar"
    assert sha(srg)==pin and all(p.is_file() for p in libs)
    where=out/("modern" if current else "legacy");where.mkdir()
    src=where/"CoordinateProbe.java";src.write_text(SOURCETEXT.replace("@CALL@","BlockPos.m_274446_(point)" if current else "new BlockPos(point)"))
    cp=os.pathsep.join(map(str,[where,srg,*libs]))
    def run(log,*argv):
        with (where/(log+".raw")).open("xb") as f:
            subprocess.run(list(map(str,argv)),cwd=where,stdout=f,stderr=subprocess.STDOUT,check=True,timeout=35)
    run("javac",jdk/"javac","-proc:none","-Werror","-Xlint:all","--release","17","-cp",cp,"-d",where,src)
    run("java",jdk/"java","-Xmx225m","-XX:+UseSerialGC","-XX:ActiveProcessorCount=2","-Djava.io.tmpdir="+str(where),"-cp",cp,"CoordinateProbe")
    text=(where/"java.raw").read_text().splitlines()
    assert len(text)==2201 and text[-1].startswith("NULL java.lang.NullPointerException:")
    rows.append(text)
    print(v,len(text),sha(where/"java.raw"),text[-1],flush=True)
assert rows[0][:-1]==rows[1][:-1]
print("2200 NONNULL_NATIVE_POSITION_RESULTS_MATCH",flush=True)
assert rows[0][-1]!=rows[1][-1],"The deliberately excluded null diagnostic differs in the scoped matching JDK kits"
print("NULL_DETAIL_MATCH",False,flush=True)
