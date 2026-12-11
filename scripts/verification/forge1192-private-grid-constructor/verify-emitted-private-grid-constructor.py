#!/usr/bin/env python3
"""Independently compile ordinary CLI source output and verify the actual native overload."""
import hashlib,os,subprocess,sys
from pathlib import Path

if len(sys.argv)<6:
    raise SystemExit("usage: verify-emitted-private-grid-constructor.py JDK_BIN MODERN_TSV LEGACY_TSV ORDINARY_REPLAY FRESH_OUTPUT [CASE ...]")
jdk,modern,legacy,ordinary,out=map(lambda p:Path(p).resolve(),sys.argv[1:6])
out.mkdir(mode=0o700)
def sha(p):
    with p.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
for original,manifest,digest in (
    (True,modern,"ab9189cdae65eae48281832ec2ad28435d5bffa7c4aa195fe092ff21344927a2"),
    (False,legacy,"17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b")):
    inspected=[(expected,Path(path)) for expected,path in (row.split("\t") for row in manifest.read_text().splitlines())]
    assert inspected[0][0]==digest and all(sha(path)==h for h,path in inspected)
    for case in (sys.argv[6:] or ("port","field","setter")):
        src=ordinary/(case+("-source" if original else "-port"))/"src/main/java/seed/GridMenu.java"
        root=out/(("modern" if original else "legacy")+"-"+case);root.mkdir()
        def run(log,*args):
            with (root/(log+".raw")).open("xb") as f:
                subprocess.run(list(map(str,args)),cwd=root,stdout=f,stderr=subprocess.STDOUT,check=True,timeout=45)
        run("actual-javac",jdk/"javac","--release","17","-proc:none","-Werror","-Xlint:all",
            "-cp",os.pathsep.join(str(path) for h,path in inspected),"-d",root,src)
        run("actual-javap",jdk/"javap","-c","-p","-classpath",root,"seed.GridMenu")
        program=(root/"actual-javap.raw").read_text()
        role="TransientCraftingContainer" if original else "CraftingContainer"
        sig=role+'."<init>":(Lnet/minecraft/world/inventory/AbstractContainerMenu;II)V'
        assert program.count(sig)==(2 if case=="field" else 1), program
        assert "private final net.minecraft.world.inventory.CraftingContainer grid;" in program
        assert "putfield" in program and program.index("invokespecial")<program.index(sig)<program.index("putfield")
        if not original:assert "TransientCraftingContainer" not in program
        print(root.name,sha(root/"actual-javap.raw"),flush=True)
