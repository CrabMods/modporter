#!/usr/bin/env python3
"""Compile the ordinary outputs against both real SDKs, then compare actual SRG bytecode."""
import hashlib, os, re, subprocess, sys, zipfile
from pathlib import Path

def compare(jdk, location):
    for case in ("port", "field"):
        def structure(role):
            cmd=[jdk/"javap","-v","-p","-classpath",location/role/case/"srg.jar","seed.ArmorConsumer"]
            raw=subprocess.check_output(list(map(str,cmd)),text=True,timeout=40)
            lines=raw.splitlines()[3:]
            assert sum("invokevirtual" in row and ".m_40402_:()Lnet/minecraft/world/entity/EquipmentSlot;" in row for row in lines)==1
            ignored=[line for line in lines if re.search(r"\b(?:getEquipmentSlot|getSlot)\b",line)]
            # FART leaves the original, now unused source-name entries in the constant pool.
            assert len(ignored)==3 and all(re.match(r"\s+#\d+ = (?:Methodref|NameAndType|Utf8) ",line) for line in ignored)
            assert all("m_40402_" not in line for line in ignored)
            return [re.sub(r"\b(?:getEquipmentSlot|getSlot)\b","originalUnusedName",line) if line in ignored else line for line in lines]
        modern,legacy=structure("modern"),structure("legacy")
        assert modern==legacy,case
        print(case,hashlib.sha256("\n".join(modern).encode()).hexdigest(),flush=True)
    print("IDENTICAL_EXECUTABLE_SRG_CALLERS_AND_BRANCHES; UNUSED_NAMED_CONSTANTS_DIFFER",flush=True)

if len(sys.argv)==4 and sys.argv[1]=="--readback":
    compare(Path(sys.argv[2]).resolve(),Path(sys.argv[3]).resolve())
    sys.exit(0)

if len(sys.argv)!=12:
    raise SystemExit("usage: verify-emitted-armor-slot-native.py JDK_BIN ORIGINAL_INSTALL TARGET_INSTALL ORIGINAL_TSV TARGET_TSV FART MODERN_MAP LEGACY_MAP ORDINARY_REPLAY EXPECTED_ORIGINAL_SDK_SHA FRESH_OUTPUT")
j, *paths = sys.argv[1:]
j = Path(j).resolve()
modern, legacy, modern_tsv, legacy_tsv, fart, modern_map, legacy_map, ordinary = map(lambda p: Path(p).resolve(), paths[:8])
pin, out = paths[8], Path(paths[9]).resolve()
def sha(p):
    with p.open("rb") as f: return hashlib.file_digest(f,"sha256").hexdigest()
assert pin == "31c34f58a47f92d2c364a5093da4f81b6555292e925e1e35a0782b8d5f5f9fc5"
assert sha(fart) == "c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679"
out.mkdir(mode=0o700)
rows={}
for role, install, tsv, mapping, forge, mc, patch_sha, srg_sha, map_sha, sdk_pin in (
    ("modern",modern,modern_tsv,modern_map,"1.20.1-47.3.0","1.20.1-20230612.114412",
     "729f188c185e1915b4f70c80676ebdd9b4f24c5de6acc2dede21dd0136cbc287",
     "cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2",
     "9fde234239f3935d123001562044e0f1af40b9c4812d911b451cf95a96bbca06",pin),
    ("legacy",legacy,legacy_tsv,legacy_map,"1.19.2-43.5.0","1.19.2-20220805.130853",
     "6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2",
     "18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a",
     "9d8a44999f713d65954f535d2baf65707bb5f2307b56205fa9f1859a50cec2c7",
     "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b")):
    lib=install/"libraries"
    patch=lib/"net/minecraftforge/forge"/forge/f"forge-{forge}-server.jar"
    srg=lib/"net/minecraft/server"/mc/f"server-{mc}-srg.jar"
    assert sha(patch)==patch_sha and sha(srg)==srg_sha and sha(mapping)==map_sha
    inputs=[(digest,Path(path).resolve()) for digest,path in (row.split("\t") for row in tsv.read_text().splitlines())]
    assert inputs[0][0]==sdk_pin and all(sha(p)==h for h,p in inputs)
    state=out/role; state.mkdir()
    def run(location, log, *args):
        with (location/(log+".raw")).open("xb") as stream:
            subprocess.run(list(map(str,args)),cwd=location,stdout=stream,stderr=subprocess.STDOUT,check=True,timeout=100)
        return (location/(log+".raw")).read_text()
    def opcodes(body):
        return [re.sub(r"\s+"," ",re.sub(r"#\d+","#",x.strip())) for x in body.splitlines() if re.match(r"\s+\d+:",x)]
    getter=run(state,"native-armor", j/"javap","-p","-c","-classpath",patch,"net.minecraft.world.item.ArmorItem")
    body=getter.split("public net.minecraft.world.entity.EquipmentSlot m_40402_();",1)[1].split("\n\n",1)[0]
    assert (".m_266308_:()Lnet/minecraft/world/entity/EquipmentSlot;" in body if role=="modern"
        else "f_40377_:Lnet/minecraft/world/entity/EquipmentSlot;" in body)
    pristine=run(state,"native-vanilla-armor", j/"javap","-p","-c","-classpath",srg,"net.minecraft.world.item.ArmorItem")
    vanilla_body=pristine.split("public net.minecraft.world.entity.EquipmentSlot m_40402_();",1)[1].split("\n\n",1)[0]
    assert opcodes(body)==opcodes(vanilla_body)
    rows[role]={}
    for case in ("port","field"):
        x=state/case; x.mkdir()
        src=ordinary/(case+("-source" if role=="modern" else "-port"))/"src/main/java/seed/ArmorConsumer.java"
        classes=x/"classes"; classes.mkdir()
        run(x,"javac",j/"javac","--release","17","-proc:none","-Werror","-Xlint:all",
            "-cp",os.pathsep.join(str(p) for h,p in inputs),"-d",classes,src)
        named=x/"named.jar"; remapped=x/"srg.jar"
        with zipfile.ZipFile(named,"x",zipfile.ZIP_DEFLATED) as z:
            z.write(classes/"seed/ArmorConsumer.class","seed/ArmorConsumer.class")
        ancestry=[p for h,p in inputs]+[patch,srg]
        run(x,"fart",j/"java","-Xmx300m","-XX:ActiveProcessorCount=2","-Djava.io.tmpdir="+str(x),"-jar",fart,
            "--input",named,"--output",remapped,"--map",mapping,"--reverse","--threads","1",
            *(v for p in dict.fromkeys(ancestry) for v in ("--lib",p)))
        asm=run(x,"caller-srg",j/"javap","-p","-c","-classpath",remapped,"seed.ArmorConsumer")
        code=opcodes(asm)
        assert sum("ArmorItem.m_40402_:()Lnet/minecraft/world/entity/EquipmentSlot;" in line for line in code)==1
        assert any("ifeq" in line for line in code)
        with zipfile.ZipFile(remapped) as z:
            emit=z.read("seed/ArmorConsumer.class")
        rows[role][case]=(code,hashlib.sha256(emit).hexdigest())
        print(role,case,sha(x/"caller-srg.raw"), rows[role][case][1],flush=True)
    inventory={}
    for line in mapping.read_text().splitlines():
        if line and not line.startswith("\t"):
            owner=line.split()[0]
        elif owner=="net/minecraft/world/item/Items" and line.startswith("\t") and not line.startswith("\t\t"):
            words=line.split()
            if len(words)==2:inventory[words[1]]=words[0]
    rows_for_runtime=[]
    for case in ("port","field"):
        x=state/case
        src=x/"StockArmorRunner.java"
        expression=("seed.ArmorConsumer.slot(armor)==expected" if case=="port"
             else "new seed.ArmorConsumer(armor).landing(true,expected)")
        checks=[]
        for material in ("LEATHER","CHAINMAIL","IRON","GOLDEN","DIAMOND","NETHERITE"):
            for armor,slot in (("HELMET","HEAD"),("CHESTPLATE","CHEST"),("LEGGINGS","LEGS"),("BOOTS","FEET")):
                field=inventory[material+"_"+armor]
                checks.append(f'check("{material}_{armor}", (ArmorItem)Items.{field}, EquipmentSlot.{slot});')
        if case=="port":
            checks.append('if(seed.ArmorConsumer.slot(new Object())!=null || seed.ArmorConsumer.slot(null)!=null)throw new AssertionError();')
        else:
            checks.append('if(new seed.ArmorConsumer(null).landing(false,EquipmentSlot.HEAD))throw new AssertionError();')
        src.write_text('''import net.minecraft.world.item.*;
import net.minecraft.world.entity.EquipmentSlot;
class StockArmorRunner {
 static void check(String label, ArmorItem armor, EquipmentSlot expected) {
   if (!(@CALL@)) throw new AssertionError(label);
   System.out.println("ARMOR_SLOT_NATIVE "+label+":"+expected.name());
 }
 public static void main(String[] a){
   net.minecraft.SharedConstants.m_142977_();
   net.minecraft.server.Bootstrap.m_135870_();
   @CHECKS@
 }
}
'''.replace("@CALL@",expression).replace("@CHECKS@","\n".join(checks)))
        args=(lib/"net/minecraftforge/forge"/forge/"unix_args.txt").read_text().splitlines()
        paths=next(line.partition("=")[2].split(":") for line in args if line.startswith("-DlegacyClassPath="))
        deps=[install/path for path in paths]
        annotations=lib/"com/google/errorprone/error_prone_annotations/2.1.3/error_prone_annotations-2.1.3.jar"
        assert sha(annotations)=="03d0329547c13da9e17c634d1049ea2ead093925e290567e1a364fd6b1fc7ff8"
        if annotations not in deps: deps.append(annotations)
        assert all(path.is_file() for path in deps)
        cp=os.pathsep.join(map(str,[x,x/"srg.jar",srg,*deps]))
        run(x,"stock-javac",j/"javac","--release","17","-proc:none","-Werror","-Xlint:all","-cp",cp,"-d",x,src)
        raw=run(x,"stock-java",j/"java","-Xmx360m","-XX:+UseSerialGC","-XX:ActiveProcessorCount=2",
            "-Djava.io.tmpdir="+str(x),"-cp",cp,"StockArmorRunner")
        trace=[re.sub(r"\x1b\[[0-9;]*m","",line.split("ARMOR_SLOT_NATIVE ",1)[1]).strip() for line in raw.splitlines() if "ARMOR_SLOT_NATIVE " in line]
        assert len(trace)==24 and trace[-1]=="NETHERITE_BOOTS:FEET" and "/ERROR" not in raw,raw
        rows_for_runtime.append(trace)
        print(role,case,"actual stock",len(trace),sha(x/"stock-java.raw"),flush=True)
    assert rows_for_runtime[0]==rows_for_runtime[1]
    (state/"native-trace.txt").write_text("\n".join(rows_for_runtime[0])+"\n")
assert {name:value[0] for name,value in rows["modern"].items()}=={name:value[0] for name,value in rows["legacy"].items()},rows
compare(j,out)
assert (out/"modern/native-trace.txt").read_bytes()==(out/"legacy/native-trace.txt").read_bytes()
print("IDENTICAL_VANILLA_ARMOR_SLOTS; EXACT_FORGE_GETTERS_MATCH_THEIR_NATIVE_BASE",sha(out/"modern/native-trace.txt"),flush=True)
