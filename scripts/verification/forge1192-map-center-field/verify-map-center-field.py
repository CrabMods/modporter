#!/usr/bin/env python3
import hashlib,shutil,subprocess,sys
from pathlib import Path
java,cp,modern,legacy,out=sys.argv[1:6]
modern,legacy,out=map(lambda p:Path(p).resolve(),(modern,legacy,out))
out.mkdir(mode=0o700)
rel='src/main/java/witness/MaterialConsumer.java'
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
before='''package witness;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.nbt.CompoundTag;
final class Reader {
    static int accept(CompoundTag nbt) {
        MapItemSavedData data = MapItemSavedData.load(nbt);
        return data.centerX * 31 + data.centerZ;
    }
}
'''
rel='src/main/java/witness/Reader.java'
def h(x):return hashlib.sha256(x).hexdigest()
def put(p,s):p.parent.mkdir(parents=True,exist_ok=True);p.write_text(s)
def graph(p):return {x.relative_to(p).as_posix():h(x.read_bytes()) for x in p.rglob('*') if x.is_file()}
for case in (sys.argv[6:] or ['plain','qualified','nullable','rebound','wrong-owner','drift','default','analyze']):
 s=before
 if case=='qualified':s=s.replace('MapItemSavedData.load','net.minecraft.world.level.saveddata.maps.MapItemSavedData.load')
 if case=='nullable':s=s.replace('data.centerX','((MapItemSavedData)null).centerX')
 if case=='rebound':s=s.replace('        return','        data = null;\n        return')
 if case=='wrong-owner':s=s.replace('import net.minecraft.world.level.saveddata.maps.MapItemSavedData;', '').replace('    static int accept','''    static class MapItemSavedData {
        int centerX,centerZ,x,z;
        static MapItemSavedData load(CompoundTag ignored) { return new MapItemSavedData(); }
    }
    static int accept''')
 st=out/(case+'-src');p=out/(case+'-stage'); dest=out/(case+'-port')
 for key,v in base.items():put(st/key,v)
 put(st/rel,s);shutil.copytree(st,p)
 changed=s.replace('.centerX','.x').replace('.centerZ','.z')
 if case=='drift':changed=changed.replace(' * 31',' * 29')
 put(p/rel,changed)
 initial,frozen=graph(st),graph(p)
 manifest=out/(case+'.tsv')
 manifest.write_text('profile\tPUBLISHER_1201_TO_FORGE_435_MAP_CENTER_FIELD\n'+''.join(f'file\t{sha}\t{k}\n' for k,sha in sorted(initial.items()))+f'staged\t{p}\nmodern-classpath\t{modern}\ntarget-classpath\t{legacy}\n')
 train='analyze' if case in ('default','analyze') else 'port'
 cmd=[java,'-XX:+PerfDisableSharedMem','-Djava.io.tmpdir='+str(out),'-Xmx310m','-cp',cp,'com.modporter.cli.MainKt',train,'--src',str(st),'--from','forge@1.20.1','--to','forge@1.19.2','--experimental','--rule-report',str(out/(case+'.json'))]
 if train=='port':cmd+=['--out',str(dest),'--offline','--no-resolve-deps']
 if case!='default':cmd+=['--route-rule-inputs',str(manifest)]
 result=subprocess.run(cmd,capture_output=True,timeout=90); raw=result.stdout+result.stderr
 (out/(case+'.raw')).write_bytes(raw)
 assert initial==graph(st) and frozen==graph(p)
 bad={'nullable':'single native load local','rebound':'stable method-root','wrong-owner':'unproved binary source member','drift':'scope bytes differ'}
 if case in bad:assert result.returncode==1 and bad[case].encode() in raw and not dest.exists(),(case,result.returncode,raw.decode())
 elif train=='port':assert result.returncode==0 and (dest/rel).read_text()==changed,(case,result.returncode,raw.decode())
 else:assert result.returncode==0 and not dest.exists(),(case,result.returncode,raw.decode())
 print(case,result.returncode,h(raw),dest.exists(),flush=True)
