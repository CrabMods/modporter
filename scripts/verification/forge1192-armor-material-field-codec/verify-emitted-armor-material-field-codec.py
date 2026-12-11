#!/usr/bin/env python3
"""Verify the exact emitted RecordCodecBuilder field against both stock JVMs, with no game process."""
import hashlib,re,subprocess,sys,zipfile
from pathlib import Path
if len(sys.argv)!=11:
 raise SystemExit("usage: JDK_BIN MODERN_INSTALL LEGACY_INSTALL MODERN_TSV LEGACY_TSV FART MODERN_MAP LEGACY_MAP ORDINARY_OUTPUT FRESH")
jdk, mo, le, mtsv, ltsv, fart, mmap, lmap, ordinary, out = map(lambda p:Path(p).resolve(),sys.argv[1:])
out.mkdir(mode=0o700)
def sha(p):
 with p.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
assert sha(fart)=='c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679'
roles=[
 ('modern',mo,mtsv,mmap,'1.20.1-47.3.0','1.20.1-20230612.114412','31c34f58a47f92d2c364a5093da4f81b6555292e925e1e35a0782b8d5f5f9fc5','cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2','9fde234239f3935d123001562044e0f1af40b9c4812d911b451cf95a96bbca06'),
 ('legacy',le,ltsv,lmap,'1.19.2-43.5.0','1.19.2-20220805.130853','17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b','18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a','9d8a44999f713d65954f535d2baf65707bb5f2307b56205fa9f1859a50cec2c7')]
traces=[]
for n,inst,tsv,mapping,forge,mc,sdkpin,srgpin,mappingpin in roles:
 d=out/n;d.mkdir()
 sdk=[(h,Path(f).resolve()) for h,f in (x.split('\t') for x in tsv.read_text().splitlines())]
 assert sdk[0][0]==sdkpin and all(sha(p)==h for h,p in sdk)
 srg=inst/'libraries/net/minecraft/server'/mc/f'server-{mc}-srg.jar'
 assert sha(srg)==srgpin and sha(mapping)==mappingpin
 args=inst/'libraries/net/minecraftforge/forge'/forge/'unix_args.txt'
 deps=[inst/p for p in next(x.split('=',1)[1].split(':') for x in args.read_text().splitlines() if x.startswith('-DlegacyClassPath='))]
 assert all(p.is_file() for p in deps)
 root=ordinary/('plain-src' if n=='modern' else 'plain-port')
 src=root/'src/main/java/witness/MaterialConsumer.java'
 temp=d/'Witness.java'
 temp.write_text(r'''package witness;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.world.item.ArmorMaterials;
public final class Witness {
  public static void inspect(){
    var codec=MaterialConsumer.CONTENT;
    for(var m:ArmorMaterials.values()){
      var v=new MaterialConsumer.Material(m);
      var text=codec.encodeStart(JsonOps.INSTANCE,v).getOrThrow(false,System.err::println);
      var id=codec.encodeStart(JsonOps.COMPRESSED,v).getOrThrow(false,System.err::println);
      if (!codec.parse(JsonOps.INSTANCE,text).getOrThrow(false,System.err::println).equals(v) ||
          !codec.parse(JsonOps.COMPRESSED,id).getOrThrow(false,System.err::println).equals(v)) throw new AssertionError(m);
      System.out.println("RECORD_ARMOR "+m.name()+":"+text+"/"+id);
    }
    for(String text:new String[]{"{\"armor_material\":\"invalid\"}","{}"})
      System.out.println("RECORD_FAIL "+codec.parse(JsonOps.INSTANCE,JsonParser.parseString(text)).error().orElseThrow().message());
    for(String text:new String[]{"[-1]","[7]","[]"}){
      try{
        System.out.println("RECORD_FAIL "+codec.parse(JsonOps.COMPRESSED,JsonParser.parseString(text)).error().orElseThrow().message());
      }catch(IndexOutOfBoundsException e){
        if(!text.equals("[]"))throw e;
        System.out.println("RECORD_THROW "+e.getClass().getName()+": "+e.getMessage());
      }
    }
  }
}
''')
 def run(log,*cmd):
  with (d/(log+'.raw')).open('xb') as f:subprocess.run(list(map(str,cmd)),cwd=d,stdout=f,stderr=subprocess.STDOUT,check=True,timeout=65)
  return (d/(log+'.raw')).read_text()
 cl=':'.join(str(p) for _,p in sdk); classes=d/'classes'
 run('javac',jdk/'javac','-g','-proc:none','-Xlint:all','-Werror','-cp',cl,'-d',classes,src,temp)
 code=run('actual-javap',jdk/'javap','-c','-p','-classpath',classes,'witness.MaterialConsumer')
 if n=='modern':assert 'ArmorMaterials.CODEC:' in code
 else:
    for helper in ('orCompressed','stringResolverCodec','idResolverCodec'):
        assert 'ExtraCodecs.'+helper+':' in code
    assert 'ArmorMaterials.CODEC:' not in code
 ip=d/'input.jar';op=d/'emitted-srg.jar'
 with zipfile.ZipFile(ip,'x',compression=zipfile.ZIP_DEFLATED) as z:
  for x in sorted(classes.rglob('*.class')):z.write(x,x.relative_to(classes).as_posix())
 jvm=[jdk/'java','-XX:+PerfDisableSharedMem','-XX:+UseSerialGC','-XX:ActiveProcessorCount=2','-Djava.io.tmpdir='+str(d)]
 ancestry=list(dict.fromkeys([*(p for _,p in sdk),srg,*deps]))
 run('native-fart',*jvm,'-Xmx250m','-jar',fart,'--reverse','--map',mapping,'--input',ip,'--output',op,'--threads','1',
     *(f for p in ancestry for f in ('--lib',p)))
 boot=d/'Boot.java'
 boot.write_text("public final class Boot {public static void main(String[] args){net.minecraft.SharedConstants.m_142977_(); net.minecraft.server.Bootstrap.m_135870_();witness.Witness.inspect();}}\n")
 launchcp=':'.join(map(str,[op,srg,*deps]))
 run('boot-javac',jdk/'javac','-proc:none','-Xlint:all','-Werror','-cp',launchcp,'-d',d,boot)
 raw=run('native',*jvm,'-Xmx340m','-cp',str(d)+':'+launchcp,'Boot')
 rows=[re.sub(r"\x1b\[[0-9;]*m","",x).strip().split('[STDOUT]: ')[1] for x in raw.splitlines()
       if '[STDOUT]: RECORD_' in x]
 assert len(rows)==12 and not re.search(r'\[main/ERROR\]',raw),raw
 traces.append(rows)
 print(n,sha(d/'actual-javap.raw'),sha(d/'native.raw'),flush=True)
assert traces[0]==traces[1],traces
assert traces[0][-1]=='RECORD_THROW java.lang.IndexOutOfBoundsException: Index 0 out of bounds for length 0'
(out/'verified-12-rows.txt').write_text('\n'.join(traces[0])+'\n')
print('RECORD_ARMOR_EXACT',sha(out/'verified-12-rows.txt'),flush=True)
