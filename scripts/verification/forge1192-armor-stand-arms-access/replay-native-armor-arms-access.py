"""Run a fresh dedicated Forge ArmorStand witness with exact ordinary-Port source and resource."""
import gzip
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

if len(sys.argv)!=10 or sys.argv[1] not in {"original","target"}:
    raise SystemExit("Usage: replay-native-armor-arms-access.py original|target ORDINARY_PROJECT STOCK_INSTALL DERIVED_NATIVE_CLOSURE JDK17_BIN FART_JAR SRG_TO_OFFICIAL_MAP FRESH_OUT prepare|run")
role=sys.argv[1]
src,stock,closure,jdk,fart,mapping,out=map(lambda x:Path(x).resolve(),sys.argv[2:9])
stage=sys.argv[9]
assert stage in {"prepare","run"}
modern=role=="original"
v="1.20.1-47.3.0" if modern else "1.19.2-43.5.0"
mc="1.20.1-20230612.114412" if modern else "1.19.2-20220805.130853"
lib=stock/"libraries"
forge=lib/"net/minecraftforge/forge"/v
patch=forge/f"forge-{v}-server.jar"; uni=forge/f"forge-{v}-universal.jar"; args=forge/"unix_args.txt"
srg=lib/"net/minecraft/server"/mc/f"server-{mc}-srg.jar"
def sha(p):
    with Path(p).open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
assert sha(patch)==("729f188c185e1915b4f70c80676ebdd9b4f24c5de6acc2dede21dd0136cbc287" if modern else "6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2")
assert sha(srg)==("cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2" if modern else "18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a")
assert sha(args)==("8bf4398328de5707a6bfb5ea84d286cc20bf72884b19b83f351495f1e7cd654a" if modern else "6eba42de11a8eb4050c8c2997f0f870d6a7491e7fd0b165f0ec5017902b49853")
assert sha(mapping)==("9fde234239f3935d123001562044e0f1af40b9c4812d911b451cf95a96bbca06" if modern else "9d8a44999f713d65954f535d2baf65707bb5f2307b56205fa9f1859a50cec2c7")
assert sha(fart)=="c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679"
roles=[(h,Path(p).resolve()) for h,p in (line.split("\t") for line in (closure/"compiler-classpath.tsv").read_text().splitlines())]
assert roles[0][0]==("5c5eb59d18d4528518ff68713cad52164a8d650312b1ed9ff1e86695ff328e5c" if modern else "72003ce5c62b6f55cf5a41a86fd03b5354cdde2e6de2622bb90c53ddcfa7fce7")
assert all(sha(p)==h for h,p in roles)
assert shutil.disk_usage(out.parent).free>=20_971_520
out.mkdir(mode=0o700)
work=out/"work";work.mkdir();(work/"libraries").symlink_to(lib,target_is_directory=True)
(work/"mods").mkdir();(work/"config").mkdir()
(work/"eula.txt").write_text("eula=true\n")
(work/"config/fml.toml").write_text('versionCheck=false\nsplashscreen=true\ndefaultConfigPath="defaultconfigs"\ndisableOptimizedDFU=true\nmaxThreads=-1\n')
(work/"server.properties").write_text("online-mode=false\nenforce-secure-profile=false\nserver-ip=127.0.0.1\nserver-port=0\nenable-query=false\nenable-rcon=false\nlevel-type=minecraft:flat\ngenerate-structures=false\nview-distance=2\nsimulation-distance=2\ngenerator-settings={\"layers\":[{\"block\":\"minecraft:bedrock\",\"height\":1},{\"block\":\"minecraft:dirt\",\"height\":2},{\"block\":\"minecraft:grass_block\",\"height\":1}],\"biome\":\"minecraft:plains\",\"features\":false,\"lakes\":false}\n")
test=Path(__file__).with_name("ArmorArmsNativeWitness.java.in")
source=src/"src/main/java/example/ArmsFixture.java"
probe=out/"ArmorArmsNativeWitness.java";probe.write_bytes(test.read_bytes())
atpath="META-INF/accesstransformer.cfg"
atbytes=(src/"src/main/resources"/atpath).read_bytes()
assert atbytes.count(b"net.minecraft.world.entity.decoration.ArmorStand m_31675_(Z)V")==int(not modern)
launch=[patch,uni,srg]+[p for p in sorted(lib.rglob("*.jar")) if p not in (patch,uni,srg)]
named_cp=[p for h,p in roles]
def command(name,argv):
    with (out/(name+".raw")).open("xb") as f:
        subprocess.run(list(map(str,argv)),cwd=work,stdout=f,stderr=subprocess.STDOUT,check=True,timeout=90)
classes=out/"named-classes";classes.mkdir()
command("ordinary-consumer-javac",[jdk/"javac","--release","17","-proc:none","-Werror","-Xlint:all","-cp",os.pathsep.join(map(str,named_cp)),"-d",classes,source])
named=out/"consumer-named.jar"
with zipfile.ZipFile(named,"x",zipfile.ZIP_DEFLATED) as z:
    for p in sorted(classes.rglob("*.class")):z.write(p,p.relative_to(classes).as_posix())
mod=work/"mods/armor-arms-at-fixture.jar"
command("actual-fart",[jdk/"java","-Xmx380m","-jar",fart,"--input",named,"--map",mapping,"--reverse",
                       "--output",mod,"--threads","1",*[x for p in [*named_cp,*launch] for x in ("--lib",p)]])
native_role=closure/("role-srg.jar" if modern else "at-role-srg.jar")
srg_classes=out/"witness-real-srg";srg_classes.mkdir()
command("native-witness-javac",[jdk/"javac","--release","17","-proc:none","-Werror","-cp",os.pathsep.join(map(str,[native_role,mod,*launch])),"-d",srg_classes,probe])
with zipfile.ZipFile(mod,"a",zipfile.ZIP_DEFLATED) as z:
    for p in sorted(srg_classes.rglob("*.class")):z.write(p,p.relative_to(srg_classes).as_posix())
    z.writestr(atpath,atbytes)
    z.writestr("META-INF/MANIFEST.MF","Manifest-Version: 1.0\r\n\r\n")
    loader="[47,48)" if modern else "[43,44)"
    z.writestr("META-INF/mods.toml",'modLoader="javafml"\nloaderVersion="'+loader+'"\nlicense="MIT"\n[[mods]]\nmodId="modporter_armor_arms_at_probe"\nversion="1"\ndisplayName="ModPorter Native Armor Arms Fixture"\n')
cmd=[str(jdk/"java"),"-Xmx850m","-XX:+UseSerialGC","-XX:ActiveProcessorCount=2","-Djava.io.tmpdir="+str(out),"@"+str(args),"nogui"]
receipt=dict(role=role,source=sha(source),at=hashlib.sha256(atbytes).hexdigest(),mod=sha(mod),argv=cmd)
(out/"prepared.json").write_text(json.dumps(receipt,sort_keys=True)+"\n")
print("PREPARED",role,receipt["source"],receipt["at"],receipt["mod"],flush=True)
if stage=="prepare":raise SystemExit(0)
assert shutil.disk_usage(work).free>=104_857_600
assert int(re.search(r"MemAvailable:\s+(\d+)",Path("/proc/meminfo").read_text())[1])*1024>=1_600_000_000
world=work/"world";assert not world.exists()
raw=subprocess.run(cmd,cwd=work,input=b"",stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=150,check=False)
(out/"native.raw.gz").write_bytes(gzip.compress(raw.stdout,mtime=0))
receipt.update(exit=raw.returncode,raw=hashlib.sha256(raw.stdout).hexdigest())
(out/"native.json").write_text(json.dumps(receipt,sort_keys=True)+"\n")
print("NATIVE",role,raw.returncode,receipt["raw"],flush=True)
assert raw.returncode==0 and raw.stdout.count(b"ACTUAL_NATIVE_ARMOR_ARMS_SYNC_NBT_VIRTUAL 3")==1
assert b"Done (" in raw.stdout and b"Stopping server" in raw.stdout and b"All dimensions are saved" in raw.stdout
errors=[l.decode(errors="replace") for l in raw.stdout.splitlines() if re.search(br"/(?:ERROR|FATAL)\]",l)]
rows=(work/"armor-arms-scope.txt").read_bytes()
assert rows==b"BASE_FLAGS 25 29 25\nNBT ShowArms=true Small=true NoBasePlate=true Marker=true\nSUBCLASS_NBT_AND_CONSUMER [false, true]\n"
saved=world/"level.dat";assert saved.is_file() and not world.is_symlink()
items=[]
for q in sorted(world.rglob("*")):
    assert not q.is_symlink()
    if q.is_file():items.append([q.relative_to(world).as_posix(),q.stat().st_size,sha(q)])
shutil.copyfile(saved,out/"accepted.level.dat")
assert sha(saved)==sha(out/"accepted.level.dat")
receipt.update(errors=errors,strict=not errors,world=items,rows=hashlib.sha256(rows).hexdigest())
(out/"native.json").write_text(json.dumps(receipt,indent=2,sort_keys=True)+"\n")
shutil.rmtree(world)  # This script prepared a fresh root and sealed its raw log, world inventory and level.dat.
print("BEHAVIOR_ROWS",receipt["rows"],"STRICT",not errors,flush=True)
for e in errors:print("UNSUPPRESSED_NATIVE_ERROR",e,flush=True)
if errors:raise SystemExit(2)
