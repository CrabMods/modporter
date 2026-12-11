"""Build the independent code-only runtime; no game, publication or user-specific scope."""
import hashlib,json,os,shutil,subprocess,sys,zipfile
from pathlib import Path

jdk,stock,named,fart,mapping,out=(Path(p).resolve() for p in sys.argv[1:])
src=Path(__file__).resolve().parent/"src"
libs=stock/"libraries";base=libs/"net/minecraftforge/forge/1.19.2-43.5.0"
patch=base/"forge-1.19.2-43.5.0-server.jar"
universal=base/"forge-1.19.2-43.5.0-universal.jar"
srg=libs/"net/minecraft/server/1.19.2-20220805.130853/server-1.19.2-20220805.130853-srg.jar"

def sha(p):
    with Path(p).open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()

for path,pin in (
 (patch,"6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2"),
 (named,"17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b"),
 (fart,"c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679"),
 (mapping,"9d8a44999f713d65954f535d2baf65707bb5f2307b56205fa9f1859a50cec2c7")):
    assert sha(path)==pin
assert shutil.disk_usage(out.parent).free>=12_000_000
out.mkdir(mode=0o700);classes=out/"classes";classes.mkdir()
artifacts=[named,patch,srg,universal,*[p for p in sorted(libs.rglob("*.jar")) if p not in {patch,srg,universal}]]
source=sorted(src.glob("*.java"));assert len(source)==3
def run(label,cmd):
    with (out/label).open("xb") as f:subprocess.run(cmd,cwd=out,stdout=f,stderr=subprocess.STDOUT,timeout=120,check=True)
def emit(z,label,data):
    item=zipfile.ZipInfo(label,(1980,1,1,0,0,0));item.compress_type=zipfile.ZIP_DEFLATED;item.external_attr=0o100644<<16
    z.writestr(item,data)
run("official-named-javac.raw",[jdk/"javac","--release","17","-Werror","-proc:none","-cp",os.pathsep.join(map(str,artifacts)),"-d",classes,*source])
input_=out/"holder-named.jar";remap=out/"holder-srg.tmp.jar"
with zipfile.ZipFile(input_,"x") as z:
    for f in sorted(classes.rglob("*.class")):emit(z,f.relative_to(classes).as_posix(),f.read_bytes())
run("official-reobf.raw",[jdk/"java","-Xmx400m","-jar",fart,"--input",input_,"--map",mapping,"--reverse","--output",remap,"--threads","1",
    *[x for p in artifacts for x in ("--lib",p)]])
final=out/"forge1192-biome-holder-runtime-1.0.0.jar"
with zipfile.ZipFile(remap) as reader,zipfile.ZipFile(final,"x") as z:
    for path in sorted(n for n in reader.namelist() if n.endswith(".class")):
        assert path.startswith("com/modporter/compat/forge1192/worldgen/")
        emit(z,path,reader.read(path))
    emit(z,"META-INF/MANIFEST.MF",b"Manifest-Version: 1.0\r\n\r\n")
    emit(z,"META-INF/mods.toml",b'''modLoader="javafml"
loaderVersion="[43,44)"
license="MIT"
[[mods]]
modId="modporter_biome_holder_runtime_1192"
version="1.0.0"
displayName="ModPorter scoped native biome holders"
[[dependencies.modporter_biome_holder_runtime_1192]]
modId="forge"
mandatory=true
versionRange="[43.5.0]"
ordering="NONE"
side="BOTH"
''')
    emit(z,"pack.mcmeta",b'{"pack":{"description":"Code-only biome holder role carrier","pack_format":10}}')
with zipfile.ZipFile(final) as z:assert z.testzip() is None and all(n.endswith(".class") or n in ("META-INF/MANIFEST.MF","META-INF/mods.toml","pack.mcmeta") for n in z.namelist())
(out/"compiler-provenance.json").write_text(json.dumps(dict(mode="code-only build, no launch or publication",artifact=sha(final),
    sources={p.name:sha(p) for p in source},tools=[(str(p),sha(p)) for p in [jdk/"java",jdk/"javac",fart,mapping,*artifacts]]),sort_keys=True))
print("CANONICAL_TYPED_BIOME_HOLDER_RUNTIME_BUILT",sha(final),final.stat().st_size)
