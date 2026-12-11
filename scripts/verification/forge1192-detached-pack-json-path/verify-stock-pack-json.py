"""Compare actual release PackOutput and legacy Path/ResourceLocation without Forge boot or world files."""
import hashlib
import os
from pathlib import Path
import subprocess
import sys

if len(sys.argv)!=5:
    raise SystemExit("Usage: verify-stock-pack-json.py JDK17_BIN FORGE47_3_INSTALL FORGE43_5_INSTALL FRESH_OUT")
jdk,modern,legacy,out=map(lambda x:Path(x).resolve(),sys.argv[1:])
fixture=Path(__file__).resolve().with_name("PackPathTrace.java.in").read_text()
out.mkdir(mode=0o700)
pairs=[
    ("original",modern/"libraries","1.20.1-20230612.114412",
     "cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2",
     """return new net.minecraft.data.PackOutput(r).m_245269_(switch(target){case "data" -> net.minecraft.data.PackOutput.Target.DATA_PACK;case "assets" -> net.minecraft.data.PackOutput.Target.RESOURCE_PACK;case "reports" -> net.minecraft.data.PackOutput.Target.REPORTS;default -> throw new AssertionError(target);},folder).m_245731_(id);"""),
    ("target",legacy/"libraries","1.19.2-20220805.130853",
     "18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a",
     """Path targetRoot=r.resolve(target);
        return targetRoot.resolve(id.m_135827_()).resolve(folder).resolve(id.m_135815_()+".json");"""),
]
outputs=[]
for role,lib,mc,want,route in pairs:
    p=out/role
    p.mkdir()
    f=p/"PackPathTrace.java"
    f.write_text(fixture.replace("@ROUTE@",route))
    server=lib/"net/minecraft/server"/mc/f"server-{mc}-srg.jar"
    with server.open("rb") as inp:
        assert hashlib.file_digest(inp,"sha256").hexdigest()==want
    cp=os.pathsep.join(map(str,[p,server,*sorted(x for x in lib.rglob("*.jar") if x!=server)]))
    with (p/"javac.raw").open("xb") as log:
        subprocess.run([jdk/"javac","--release","17","-Xlint:all","-Werror","-proc:none","-cp",cp,"-d",p,f],
                       stdout=log,stderr=subprocess.STDOUT,check=True,timeout=45)
    proc=subprocess.run([jdk/"java","-Xmx256m","-Djava.io.tmpdir="+str(out),"-cp",cp,"PackPathTrace",p/"paths.zip"],
                        stdout=subprocess.PIPE,stderr=subprocess.PIPE,check=False,timeout=40)
    (p/"trace.raw").write_bytes(proc.stdout)
    (p/"stderr.raw").write_bytes(proc.stderr)
    print(role,proc.returncode,len(proc.stdout.splitlines()),hashlib.sha256(proc.stdout).hexdigest(),flush=True)
    if proc.returncode:
        raise SystemExit(proc.returncode)
    outputs.append(proc.stdout)
assert len(outputs[0].splitlines())==1728 and outputs[0]==outputs[1]
