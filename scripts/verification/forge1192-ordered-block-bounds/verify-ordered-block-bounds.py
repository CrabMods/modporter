import hashlib, json, shutil, subprocess, sys
from pathlib import Path
if len(sys.argv) < 6:
 raise SystemExit("usage: verify-ordered-block-bounds.py JAVA MODPORTER_CP MODERN_TSV TARGET_TSV FRESH_OUTPUT [CASE ...]")
java, cp, modern, legacy, out = sys.argv[1:6]
modern,legacy,out=map(lambda p: Path(p).resolve(),(modern,legacy,out))
out.mkdir(mode=0o700)
rel='src/main/java/standalone/Bounds.java'
rule='forge1192-reviewed-ordered-block-bounds'
base={'gradle.properties':'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n',
 'build.gradle':'''plugins {
    id 'net.minecraftforge.gradle' version '[6.0,6.2)'
}
minecraft {
    mappings channel: mapping_channel, version: mapping_version
}
dependencies {
    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"
}
''',
 'gradle/wrapper/gradle-wrapper.properties':'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
sourceText='''package standalone;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
final class Bounds {
    static BlockPos[] corners(AABB box, AABB other) {
        BlockPos minPos = BlockPos.containing(box.minX, box.minY, box.minZ);
        BlockPos maxPos = BlockPos.containing(box.maxX, box.maxY, box.maxZ);
        return new BlockPos[]{minPos,maxPos};
    }
}
'''
def digest(b):return hashlib.sha256(b).hexdigest()
def read(root):return {p.relative_to(root).as_posix():digest(p.read_bytes()) for p in root.rglob('*') if p.is_file()}
def put(path, text):
 path.parent.mkdir(parents=True,exist_ok=True);path.write_text(text)
def matches(x):
 if isinstance(x,dict):
  if x.get('ruleId')==rule: yield x
  for v in x.values():yield from matches(v)
 if isinstance(x,list):
  for v in x:yield from matches(v)
def projected(s):
 for idx,prefix in enumerate(('min','max')):
  names=[f'modporterBoundsCoordinate{idx}_{i}' for i in range(3)]
  declaration='        BlockPos '+prefix+'Pos = '
  old=declaration+'BlockPos.containing('+', '.join('box.'+prefix+x for x in 'XYZ')+');'
  payload=''.join('        double '+n+' = box.'+prefix+x+';\n' for n,x in zip(names,'XYZ'))
  if old in s:
   s=s.replace(old,payload+declaration+'new net.minecraft.core.BlockPos('+', '.join(names)+');')
 return s
pos=('port','local','analyze','dry','default')
negative={'order':'ordered native AABB corner','other-box':'same explicit source local read','shape':'direct BlockPos local initializer',
 'escape':'Bounds must originate','comment':'Opaque/commented source corner','method':'Deferred BlockPos factory','missing':'Unselected ordered bounds read',
 'drift':'scope bytes differ','wrong-pin':'Wrong verified native','shadow':'unproved binary source member'}
for label in sys.argv[6:] or (*pos,*negative):
 s=sourceText
 if label=='local':
  s=s.replace('AABB box, AABB other) {','AABB source, AABB other) {\n        AABB box = source;')
 if label=='order':s=s.replace('box.minX, box.minY, box.minZ','box.minY, box.minX, box.minZ')
 if label=='other-box':s=s.replace('box.minX, box.minY','box.minX, other.minY')
 if label=='shape':s=s.replace('BlockPos minPos = BlockPos.containing(box.minX, box.minY, box.minZ);','BlockPos minPos = true ? BlockPos.containing(box.minX, box.minY, box.minZ) : max();')
 if label=='escape':s=s.replace('    static BlockPos[] corners(AABB box, AABB other)','    static AABB box;\n    static BlockPos[] corners(AABB other)')
 if label=='comment':s=s.replace('box.minX, box.minY','box.minX, /* retain */ box.minY')
 if label=='method':s += '\nclass Deferred { Object x = BlockPos::containing; }\n'
 if label=='shadow':s=s.replace('import net.minecraft.world.phys.AABB;','class AABB { double minX,minY,minZ,maxX,maxY,maxZ; }')
 src,staged,dest=[out/(label+'-'+z) for z in ('src','staged','out')]
 for p,t in base.items():put(src/p,t)
 put(src/rel,s)
 if label=='missing':put(src/'src/main/java/standalone/Other.java',s.replace('class Bounds','class Other'))
 shutil.copytree(src,staged)
 to=projected(s)
 if label in negative and to==s:to=s+'\n'
 if label=='drift':to=to.replace('modporterBoundsCoordinate0_2);','modporterBoundsCoordinate0_1);',1)
 put(staged/rel,to)
 initial,verified=read(src),read(staged)
 proof=out/(label+'.tsv')
 proof.write_text('profile\tPUBLISHER_1201_TO_FORGE_435_ORDERED_AABB_BLOCKPOS\n'+
    ''.join(f'file\t{h}\t{p}\n' for p,h in sorted(initial.items()))+
    f'staged\t{staged}\nmodern-classpath\t{legacy if label=="wrong-pin" else modern}\ntarget-classpath\t{legacy}\n')
 mode='analyze' if label in ('analyze','default') else 'port'
 report=out/(label+'.json')
 cmd=[java,'-Xmx380m','-XX:+PerfDisableSharedMem','-Djava.io.tmpdir='+str(out),'-cp',cp,'com.modporter.cli.MainKt',mode,'--src',str(src),'--from','forge@1.20.1','--to','forge@1.19.2','--experimental','--rule-report',str(report)]
 if mode=='port':cmd += ['--out',str(dest),'--offline','--no-resolve-deps']
 if label!='default':cmd += ['--route-rule-inputs',str(proof)]
 if label=='dry':cmd += ['--dry-run']
 r=subprocess.run(cmd,capture_output=True,timeout=120); raw=r.stdout+r.stderr;(out/(label+'.raw')).write_bytes(raw)
 assert read(src)==initial and read(staged)==verified
 if label in negative:
  assert r.returncode==1 and negative[label].encode() in raw and not dest.exists(),(label,r.returncode,raw.decode())
 else:
  assert r.returncode==0 and report.exists(),(label,r.returncode,raw.decode())
  assert bool(list(matches(json.loads(report.read_bytes()))))==(label!='default')
  if label in ('port','local'):assert (dest/rel).read_text()==to
  else:assert not dest.exists()
 print(label,r.returncode,digest(raw),dest.exists(),flush=True)
