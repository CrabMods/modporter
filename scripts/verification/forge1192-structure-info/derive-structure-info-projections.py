"""Derive scoped source compiler declarations, without storing a second SDK."""
import argparse
from hashlib import file_digest
from pathlib import Path
from zipfile import ZipFile, ZipInfo
import subprocess

p=argparse.ArgumentParser()
for argument in ("jdk_bin","fart","forge_patched","vanilla_srg","mappings",
                 "existing_nominal_projection","modern_runtime_tsv","fresh"):
    p.add_argument(argument,type=Path)
a=p.parse_args()

def pin(path,expected):
    with path.open("rb") as f:
        got=file_digest(f,"sha256").hexdigest()
    if got != expected:
        raise ValueError(f"Unexpected checksum: {path}")

pin(a.fart,"c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679")
pin(a.forge_patched,"729f188c185e1915b4f70c80676ebdd9b4f24c5de6acc2dede21dd0136cbc287")
pin(a.vanilla_srg,"cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2")
pin(a.mappings,"9fde234239f3935d123001562044e0f1af40b9c4812d911b451cf95a96bbca06")
pin(a.existing_nominal_projection,"1df103854457e2babff912775f3ed8ab6f9a871c87ee5746cafacb14476215f1")
deps=[]
for i,line in enumerate(a.modern_runtime_tsv.read_text(encoding="utf-8").splitlines()):
    digest, entry=line.split("\t")
    path=Path(entry)
    if not path.is_absolute() or not path.is_file():
        raise ValueError("Expected physical exact runtime artifact")
    pin(path,digest)
    if i==0:
        if digest!="cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2":
            raise ValueError("Expected official vanilla SRG first")
    else:
        deps.append(path)

out=a.fresh.resolve()
out.mkdir()
base="net/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplate"
state="net/minecraft/world/level/block/state/"
root=out/"official-input-thin.jar"
support=out/"exact-support-srg.jar"
with ZipFile(a.forge_patched) as forge, ZipFile(a.vanilla_srg) as vanilla, ZipFile(a.existing_nominal_projection) as nominal:
    with ZipFile(root,"x") as jar:
        for path in (base+".class",base+"$StructureBlockInfo.class"):
            jar.writestr(ZipInfo(path),forge.read(path))
    with ZipFile(support,"x") as jar:
        for path in (state+"BlockState.class",state+"StateHolder.class",state+"StateHolder$1.class"):
            if path in nominal.namelist():
                continue
            if path in forge.namelist():
                jar.writestr(ZipInfo(path),forge.read(path))
            elif path in vanilla.namelist():
                jar.writestr(ZipInfo(path),vanilla.read(path))

for source,target,libs,expected in (
    (root,"exact-structure-info-named.jar",[a.forge_patched,a.vanilla_srg,*deps],
     "7bb214cbf9339a0fddf5447dbecf755cc1d3d0a850b685ad28e0b9a3d09f3f68"),
    (support,"exact-support-named.jar",[a.forge_patched,a.vanilla_srg],
     "3352a3f95740cf567f6ce47bf6c322a712803f761607b0ee310acad8e54a954a"),
):
    destination=out/target
    cmd=[str(a.jdk_bin/"java"),"-XX:+PerfDisableSharedMem",f"-Djava.io.tmpdir={out}","-Xmx192m",
         "-jar",str(a.fart),"--input",str(source),"--output",str(destination),
         "--names",str(a.mappings),"--threads","1"]
    for path in libs:
        cmd+=["--lib",str(path)]
    with (out/(target+".raw")).open("xb") as f:
        subprocess.run(cmd,stdout=f,stderr=f,check=True)
    pin(destination,expected)
    print(target,expected)
