#!/usr/bin/env python3
"""Ordinary Forge AABB proof for source-owned private primitive offset fields."""
import hashlib,re,shutil,subprocess,sys
from pathlib import Path
java,cp,modern,target,out=sys.argv[1:]
modern,target,out=map(lambda p:Path(p).resolve(),(modern,target,out))
out.mkdir(mode=0o700)
rel='src/main/java/plain/MathCorners.java'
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
original='''package plain;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
final class MathCorners {
  private int reach = 9;
  private int depth = 7;
  void update(int dx, int dz) {this.reach=dx;this.depth=dz;}
  BlockPos[] get(AABB boundingBox) {
    BlockPos min = BlockPos.containing(boundingBox.minX - this.reach, boundingBox.minY - 3, boundingBox.minZ - this.depth);
    BlockPos max = BlockPos.containing(Math.ceil(boundingBox.maxX - 1) + this.reach, Math.ceil(boundingBox.maxY - 1) + 4, Math.ceil(boundingBox.maxZ - 1) + this.depth);
    return new BlockPos[]{min,max};
  }
}
'''
def h(x):return hashlib.sha256(x).hexdigest()
def put(p,s):p.parent.mkdir(parents=True,exist_ok=True);p.write_text(s)
def graph(p):return {x.relative_to(p).as_posix():h(x.read_bytes()) for x in p.rglob('*') if x.is_file()}
for case in ('live-ints','no-ceil','volatile','static','public','boxed','foreign-owner','implicit'):
 text=original
 if case=='no-ceil':
  text=text.replace('Math.ceil(boundingBox.maxX - 1)','boundingBox.maxX').replace('Math.ceil(boundingBox.maxY - 1)','boundingBox.maxY').replace('Math.ceil(boundingBox.maxZ - 1)','boundingBox.maxZ')
 if case=='volatile':text=text.replace('private int reach','private volatile int reach')
 if case=='static':text=text.replace('private int reach','private static int reach')
 if case=='public':text=text.replace('private int reach','public int reach')
 if case=='boxed':text=text.replace('private int reach','private Integer reach')
 if case=='foreign-owner':
  text=text.replace('final class MathCorners {','final class MathCorners extends Parent {').replace('  private int reach = 9;\n','')
  text+='class Parent {protected int reach=9;}\n'
 if case=='implicit':text=text.replace('boundingBox.minX - this.reach','boundingBox.minX - reach')
 src=out/(case+'-src');stage=out/(case+'-stage');dest=out/(case+'-port')
 for p,v in base.items():put(src/p,v)
 put(src/rel,text);shutil.copytree(src,stage)
 expected=text
 for idx,(nn,q) in enumerate(re.findall(r'    BlockPos (min|max) = BlockPos\.containing\((.*)\);\n',text)):
  names=[f'modporterBoundsCoordinate{idx}_{i}' for i in range(3)]
  args=q.split(', ')
  replacement=''.join(f'    double {n} = {expr};\n' for n,expr in zip(names,args))
  replacement+=f'    BlockPos {nn} = new net.minecraft.core.BlockPos('+', '.join(names)+');\n'
  expected=expected.replace(f'    BlockPos {nn} = BlockPos.containing({q});\n',replacement)
 put(stage/rel,expected)
 original_graph, frozen=graph(src), graph(stage)
 p=out/(case+'.tsv');p.write_text('profile\tPUBLISHER_1201_TO_FORGE_435_ORDERED_AABB_BLOCKPOS\n'+
  ''.join(f'file\t{sha}\t{k}\n' for k,sha in sorted(original_graph.items()))+
  f'staged\t{stage}\nmodern-classpath\t{modern}\ntarget-classpath\t{target}\n')
 r=subprocess.run([java,'-XX:+PerfDisableSharedMem','-Djava.io.tmpdir='+str(out),'-Xmx400m','-cp',cp,'com.modporter.cli.MainKt',
  'port','--src',str(src),'--out',str(dest),'--from','forge@1.20.1','--to','forge@1.19.2','--experimental','--offline','--no-resolve-deps',
  '--route-rule-inputs',str(p),'--rule-report',str(out/(case+'.json'))],capture_output=True,timeout=120)
 raw=r.stdout+r.stderr;(out/(case+'.raw')).write_bytes(raw)
 assert graph(src)==original_graph and graph(stage)==frozen
 errors={k:'Offset is not a source-declared private nonstatic nonvolatile this.int field' for k in ('volatile','static','public','boxed','foreign-owner')}
 errors['implicit']='literal offsets'
 if case in errors:
  assert r.returncode==1 and errors[case].encode() in raw and not dest.exists(),(case,r.returncode,raw.decode())
 else:
  assert r.returncode==0 and (dest/rel).read_text()==expected,(case,r.returncode,raw.decode())
 print(case,r.returncode,h(raw),dest.exists(),flush=True)
