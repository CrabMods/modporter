"""Rebuild stock and target ArmorStand AT projections from genuine Forge releases."""
import hashlib,os,subprocess,sys,zipfile
from pathlib import Path

if len(sys.argv)!=9 or sys.argv[1] not in {"original","target"}:
    raise SystemExit("Usage: derive-armor-arms-at-closure.py ROLE STOCK_INSTALL BASE_NAMED_TSV JDK17_BIN OFFICIAL_AT_FAT_JAR FART_JAR SRG_TO_OFFICIAL_MAP FRESH_OUTPUT")
role=sys.argv[1]
stock,tsv,jdk,tool,fart,mapping,out=map(lambda x:Path(x).resolve(strict=False),sys.argv[2:])
modern=role=="original"
mc="1.20.1-20230612.114412" if modern else "1.19.2-20220805.130853"
v="1.20.1-47.3.0" if modern else "1.19.2-43.5.0"
lib=stock/"libraries"
official=lib/"net/minecraft/server"/mc/f"server-{mc}-srg.jar"
univ=lib/"net/minecraftforge/forge"/v/f"forge-{v}-universal.jar"
def sha(p):
    with p.open("rb") as f:return hashlib.file_digest(f,"sha256").hexdigest()
assert sha(official)==("cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2" if modern else "18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a")
assert sha(univ)==("a3c07e6b33fe8a4b42fdb4841a37e3ffda62797366c7050c481d799d6d35831c" if modern else "a414bf748159d4793cfc7f4bc7f7f1458024f65ca84236dc9e7d43a289251f75")
for artifact,want in ((tool,"30df657b616428956ca8e7540a59a600e461a1ff9c6872368b02bf6ac4944209"),
    (fart,"c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679"),
    (mapping,"9fde234239f3935d123001562044e0f1af40b9c4812d911b451cf95a96bbca06" if modern else "9d8a44999f713d65954f535d2baf65707bb5f2307b56205fa9f1859a50cec2c7")):
    assert sha(artifact)==want
classpath=[(cols[0],Path(cols[1]).resolve(strict=True)) for l in tsv.read_text().splitlines() if (cols:=l.split("\t"))]
anchor,base=classpath[0]
assert anchor==("265e1c36a3dc75a7cac9afba568c07ae5417ce95607e0d7503476425c9434646" if modern else "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b")
assert all(sha(p)==h for h,p in classpath)
out.mkdir(mode=0o700)
patched=lib/"net/minecraftforge/forge"/v/f"forge-{v}-server.jar"
assert sha(patched)==("729f188c185e1915b4f70c80676ebdd9b4f24c5de6acc2dede21dd0136cbc287" if modern else "6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2")
owner="net/minecraft/world/entity/decoration/ArmorStand"
access="public net.minecraft.world.entity.decoration.ArmorStand m_31675_(Z)V"
with zipfile.ZipFile(univ) as u:
    config=u.read("META-INF/accesstransformer.cfg").decode()
assert not any(l.split("#",1)[0].strip().startswith("public net.minecraft.world.entity.decoration.ArmorStand m_31675_") for l in config.splitlines())
rule=out/"expected-exact-role.cfg"
rule.write_text(access+"\n")
def managed(name,args):
    with (out/(name+".raw")).open("xb") as f:
        subprocess.run(list(map(str,args)),stdout=f,stderr=subprocess.STDOUT,check=True,cwd=out,timeout=90)
j=[jdk/"java","-Xmx420m","-XX:+UseSerialGC","-XX:ActiveProcessorCount=2","-Djava.io.tmpdir="+str(out)]
roots={owner,"net/minecraft/world/entity/Entity","net/minecraft/world/entity/LivingEntity",
 "net/minecraft/world/entity/Attackable","net/minecraft/world/entity/EntityType","net/minecraft/world/entity/Pose",
 "net/minecraft/commands/CommandSource","net/minecraft/world/Nameable","net/minecraft/world/level/entity/EntityAccess",
 "net/minecraft/world/level/Level","net/minecraft/world/level/LevelAccessor","net/minecraft/world/level/LevelReader",
 "net/minecraft/world/level/BlockGetter","net/minecraft/world/level/LevelHeightAccessor","net/minecraft/world/level/CommonLevelAccessor",
 "net/minecraft/world/level/EntityGetter","net/minecraft/world/level/entity/LevelEntityGetter","net/minecraft/world/level/LevelSimulatedReader",
 "net/minecraft/world/level/LevelTimeAccess","net/minecraft/world/level/BlockAndTintGetter",
 "net/minecraft/network/syncher/SynchedEntityData","net/minecraft/network/syncher/EntityDataAccessor",
 "net/minecraft/nbt/CompoundTag","net/minecraft/nbt/Tag","net/minecraft/core/BlockPos","net/minecraft/core/Vec3i",
 "net/minecraft/world/entity/EntityDimensions","net/minecraft/resources/ResourceLocation",
 "net/minecraftforge/common/extensions/IForgeEntity","net/minecraftforge/common/extensions/IForgeLivingEntity",
 "net/minecraftforge/common/extensions/IForgeLevel","net/minecraftforge/common/extensions/IForgeBlockGetter",
 "net/minecraftforge/common/capabilities/CapabilityProvider","net/minecraftforge/common/capabilities/ICapabilityProvider",
 "net/minecraftforge/common/capabilities/ICapabilityProviderImpl","net/minecraftforge/common/capabilities/ICapabilitySerializable","net/minecraftforge/common/util/INBTSerializable"}
is_role=lambda n:any(n==b+".class" or n.startswith(b+"$") and n.endswith(".class") for b in roots)
with zipfile.ZipFile(official) as z,zipfile.ZipFile(patched) as p,zipfile.ZipFile(univ) as u,zipfile.ZipFile(out/"role-srg.jar","x") as f:
    archives=[p,z,u]
    names={n for q in archives for n in q.namelist() if is_role(n)}
    assert all(q+".class" in names for q in roots if q!="net/minecraft/world/entity/Attackable")
    assert (("net/minecraft/world/entity/Attackable.class" in names)==modern)
    for n in sorted(names):
        f.writestr(n,next(q.read(n) for q in archives if n in q.namelist()))
managed("stock-role-proof",[jdk/"javap","-p","-classpath",out/"role-srg.jar","net.minecraft.world.entity.decoration.ArmorStand"])
flags=(out/"stock-role-proof.raw").read_text()
assert ("public void m_31675_(boolean);" in flags)==modern and ("private void m_31675_(boolean);" in flags)!=modern
if modern:
    role_input=out/"role-srg.jar"
else:
    role_input=out/"at-role-srg.jar"
    managed("official-at",j+["-jar",tool,"--inJar",out/"role-srg.jar","--outJar",role_input,"--logFile",out/"at-service.log","--atFile",rule])
managed("official-rename",j+["-jar",fart,"--input",role_input,"--map",mapping,"--output",out/"at-role-named.jar","--threads","1","--lib",official,"--lib",univ])
final=out/"armor-arms-at-named.jar"
with zipfile.ZipFile(out/"at-role-named.jar") as r,zipfile.ZipFile(final,"x") as z:
    for n in sorted(x for x in r.namelist() if x.endswith(".class")):
        info=zipfile.ZipInfo(n,(1980,1,1,0,0,0));info.compress_type=zipfile.ZIP_DEFLATED
        z.writestr(info,r.read(n))
(out/"compiler-classpath.tsv").write_text(str(sha(final))+"\t"+str(final)+"\n"+"".join(h+"\t"+str(p)+"\n" for h,p in classpath[1:]))
managed("public-role-proof",[jdk/"javap","-p","-classpath",final,"net.minecraft.world.entity.decoration.ArmorStand"])
assert "public void setShowArms(boolean);" in (out/"public-role-proof.raw").read_text()
print(role,sha(final),final.stat().st_size)
