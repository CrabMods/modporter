#!/usr/bin/env python3
"""Independently compile ordinary CLI source output and verify the actual native overload."""
import hashlib,os,subprocess,sys
from pathlib import Path

if len(sys.argv)!=6:
    raise SystemExit("usage: verify-emitted-guarded-position.py JDK_BIN MODERN_TSV LEGACY_TSV ORDINARY_REPLAY FRESH_OUTPUT")
jdk,modern,legacy,ordinary,out=map(lambda p:Path(p).resolve(),sys.argv[1:])
out.mkdir(mode=0o700)
def sha(p):
    with p.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
for original,manifest,digest in (
    (True,modern,"41d2ba85715b1e7156c867fedb1f81c966b4d8d32862188d2b3719fe1cea262d"),
    (False,legacy,"17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b")):
    inspected=[(expected,Path(path)) for expected,path in (row.split("\t") for row in manifest.read_text().splitlines())]
    assert inspected[0][0]==digest and all(sha(path)==h for h,path in inspected)
    for case in ("port","field"):
        src=ordinary/(case+("-source" if original else "-port"))/"src/main/java/seed/PositionConsumer.java"
        root=out/(("modern" if original else "legacy")+"-"+case);root.mkdir()
        def run(log,*args):
            with (root/(log+".raw")).open("xb") as f:
                subprocess.run(list(map(str,args)),cwd=root,stdout=f,stderr=subprocess.STDOUT,check=True,timeout=45)
        run("actual-javac",jdk/"javac","--release","17","-proc:none","-Werror","-Xlint:all",
            "-cp",os.pathsep.join(str(path) for h,path in inspected),"-d",root,src)
        run("actual-javap",jdk/"javap","-c","-p","-classpath",root,"seed.PositionConsumer")
        program=(root/"actual-javap.raw").read_text()
        match="BlockPos.containing:(Lnet/minecraft/core/Position;)" if original else 'BlockPos."<init>":(Lnet/minecraft/core/Position;)V'
        assert program.count(match)==1 and program.index("ifnull")<program.index(match),program
        if not original:assert "BlockPos.\"<init>\":(Lnet/minecraft/world/phys/Vec3;)" not in program
        print(root.name,sha(root/"actual-javap.raw"),flush=True)
