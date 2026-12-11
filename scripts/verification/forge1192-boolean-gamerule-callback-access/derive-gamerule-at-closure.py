"""Rebuild source-authority and target canonical GameRules AT projections from genuine Forge releases."""
import hashlib,os,subprocess,sys,zipfile
from pathlib import Path

if len(sys.argv)!=9 or sys.argv[1] not in {"original","target","target-untransformed"}:
    raise SystemExit("Usage: derive-gamerule-at-closure.py ROLE STOCK_INSTALL BASE_NAMED_TSV JDK17_BIN OFFICIAL_AT_FAT_JAR FART_JAR SRG_TO_OFFICIAL_MAP FRESH_OUTPUT")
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
cls="net/minecraft/world/level/GameRules"
access="public net.minecraft.world.level.GameRules$BooleanValue m_46252_(ZLjava/util/function/BiConsumer;)Lnet/minecraft/world/level/GameRules$Type;"
register="public net.minecraft.world.level.GameRules m_46189_(Ljava/lang/String;Lnet/minecraft/world/level/GameRules$Category;Lnet/minecraft/world/level/GameRules$Type;)Lnet/minecraft/world/level/GameRules$Key;"
with zipfile.ZipFile(univ) as u:
    config=u.read("META-INF/accesstransformer.cfg").decode()
normalized=[l.split("#",1)[0].strip() for l in config.splitlines()]
assert normalized.count(access)==int(modern) and normalized.count(register)==1
rule=out/"expected-exact-roles.cfg";rule.write_text(register+"\n"+(access+"\n" if role!="target-untransformed" else ""))
def managed(name,args):
    with (out/(name+".raw")).open("xb") as f:
        subprocess.run(list(map(str,args)),stdout=f,stderr=subprocess.STDOUT,check=True,cwd=out,timeout=80)
j=[jdk/"java","-Xmx420m","-XX:+UseSerialGC","-XX:ActiveProcessorCount=2","-Djava.io.tmpdir="+str(out)]
with zipfile.ZipFile(official) as z,zipfile.ZipFile(out/"role-srg.jar","x") as f:
    members=[n for n in sorted(z.namelist()) if n==cls+".class" or n.startswith(cls+"$") and n.endswith(".class")]
    assert len(members)==9
    for n in members:
        f.writestr(n,z.read(n))
managed("official-at",j+["-jar",tool,"--inJar",out/"role-srg.jar","--outJar",out/"at-role-srg.jar","--logFile",out/"at-service.log","--atFile",rule])
managed("official-rename",j+["-jar",fart,"--input",out/"at-role-srg.jar","--map",mapping,"--output",out/"at-role-named.jar","--threads","1","--lib",official])
final=out/"gamerule-at-named.jar"
with zipfile.ZipFile(base) as b,zipfile.ZipFile(out/"at-role-named.jar") as r,zipfile.ZipFile(final,"x") as z:
    assert all(n in r.namelist() for n in members)
    # Keep this compiler role small and independently pinned. It does not replace the SDK.
    extra_roots={"net/minecraft/server/MinecraftServer","net/minecraft/commands/CommandSourceStack",
                 "net/minecraft/commands/CommandSource","net/minecraft/commands/SharedSuggestionProvider",
                 "net/minecraft/resources/ResourceLocation","net/minecraft/server/players/PlayerList",
                 "net/minecraft/server/level/ServerLevel",
                 "net/minecraft/world/level/Level","net/minecraft/world/level/storage/LevelResource"}
    chosen={n for n in b.namelist() if any(n==r+".class" or n.startswith(r+"$") and n.endswith(".class") for r in extra_roots)}
    assert all(r+".class" in chosen for r in extra_roots)
    for n in sorted(chosen|set(members)):
        info=zipfile.ZipInfo(n,(1980,1,1,0,0,0))
        info.compress_type=zipfile.ZIP_DEFLATED
        z.writestr(info,(r if n in members else b).read(n))
(out/"compiler-classpath.tsv").write_text(str(sha(final))+"\t"+str(final)+"\n"+"".join(h+"\t"+str(p)+"\n" for h,p in classpath[1:]))
managed("public-role-proof",[jdk/"javap","-p","-classpath",final,"net.minecraft.world.level.GameRules$BooleanValue"])
trace=(out/"public-role-proof.raw").read_text()
assert ("public static net.minecraft.world.level.GameRules$Type<net.minecraft.world.level.GameRules$BooleanValue> create(boolean, java.util.function.BiConsumer" in trace)==(role!="target-untransformed")
print(role,sha(final),final.stat().st_size)
