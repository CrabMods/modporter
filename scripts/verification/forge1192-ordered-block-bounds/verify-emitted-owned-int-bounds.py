#!/usr/bin/env python3
"""Verify exact emitted mutable-offset arithmetic on pinned stock classes, without a game process."""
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
 ('modern',mo,mtsv,mmap,'1.20.1-47.3.0','1.20.1-20230612.114412','a7f17ba752d4716ea884a061fc7f1b1727c1f04902ae9b810ffd1b04beaf7fc6','cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2','9fde234239f3935d123001562044e0f1af40b9c4812d911b451cf95a96bbca06'),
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
 root=ordinary/('live-ints-src' if n=='modern' else 'live-ints-port')
 src=root/'src/main/java/plain/MathCorners.java'
 temp=d/'Witness.java'
 temp.write_text('''package plain;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
public final class Witness {
    private static String coordinates(BlockPos p) {return p.getX()+","+p.getY()+","+p.getZ();}
    public static void main(String[] args) {
        var provider = new MathCorners();
        var box = new AABB(-2.25,-1.01,-.125,2.24,4.01,6.21);
        for (int[] offsets : new int[][]{{9,7},{-3,10},{0,-2}}) {
            provider.update(offsets[0],offsets[1]);
            var pos=provider.get(box);
            System.out.println("LIVE_BOUNDS "+offsets[0]+","+offsets[1]+":"+coordinates(pos[0])+"|"+coordinates(pos[1]));
        }
        try {provider.get(null);throw new AssertionError("null field error absent");}
        catch(NullPointerException ex) { System.out.println("LIVE_NULL "+ex.getMessage()); }
    }
}
''')
 def run(log,*cmd):
  with (d/(log+'.raw')).open('xb') as f:subprocess.run(list(map(str,cmd)),cwd=d,stdout=f,stderr=subprocess.STDOUT,check=True,timeout=65)
  return (d/(log+'.raw')).read_text()
 cl=':'.join(str(p) for _,p in sdk); classes=d/'classes'
 run('javac',jdk/'javac','-g','-proc:none','-Xlint:all','-Werror','-cp',cl,'-d',classes,src,temp)
 bc=run('javap',jdk/'javap','-c','-p','-classpath',classes,'plain.MathCorners')
 start=bc.index('  net.minecraft.core.BlockPos[] get(')
 events=[]
 for line in bc[start:].splitlines():
    m=re.search(r'getfield\s+#\d+\s+// Field (?:net/minecraft/world/phys/AABB.)?([a-zA-Z]+):[ID]',line)
    if m:events.append(m[1])
    elif 'java/lang/Math.ceil:(D)D' in line:events.append('ceil')
    elif '.containing:(DDD)' in line or 'class net/minecraft/core/BlockPos' in line and re.search(r'\bnew\b',line):events.append('corner')
 assert events==['minX','reach','minY','minZ','depth','corner','maxX','ceil','reach','maxY','ceil','maxZ','ceil','depth','corner'],bc
 ip=d/'input.jar';op=d/'emitted-srg.jar'
 with zipfile.ZipFile(ip,'x',compression=zipfile.ZIP_DEFLATED) as z:
  for x in sorted(classes.rglob('*.class')):z.write(x,x.relative_to(classes).as_posix())
 jvm=[jdk/'java','-XX:+PerfDisableSharedMem','-XX:+UseSerialGC','-XX:ActiveProcessorCount=2','-Djava.io.tmpdir='+str(d)]
 ancestry=list(dict.fromkeys([*(p for _,p in sdk),srg,*deps]))
 run('native-fart',*jvm,'-Xmx250m','-jar',fart,'--reverse','--map',mapping,'--input',ip,'--output',op,'--threads','1',
     *(f for p in ancestry for f in ('--lib',p)))
 raw=run('native',*jvm,'-Xmx125m','-cp',':'.join(map(str,[op,srg,*deps])),'plain.Witness')
 rows=[x for x in raw.splitlines() if x.startswith(('LIVE_BOUNDS ','LIVE_NULL '))]
 assert len(rows)==4 and '/ERROR' not in raw,raw
 traces.append(rows)
 print(n,sha(d/'javap.raw'),sha(d/'native.raw'),flush=True)
# Compare the precise helpful NPE as well as the numeric coordinates: it names the first field
# and the original local receiver, not a later allocation or a synthetic helper.
assert traces[0]==traces[1],traces
assert traces[0][3]=='LIVE_NULL Cannot read field "f_82288_" because "boundingBox" is null',traces
print(*traces[0][:3],sep='\n')
print('Matched live private offset changes and original first-field failure', flush=True)
