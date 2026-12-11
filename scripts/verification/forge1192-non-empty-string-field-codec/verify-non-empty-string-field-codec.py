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
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.util.ExtraCodecs;
final class MaterialConsumer {
    record Material(String material) {}
    static final Codec<Material> CONTENT = RecordCodecBuilder.create(instance -> instance.group(
        ExtraCodecs.NON_EMPTY_STRING.fieldOf("armor_material").forGetter(Material::material)
    ).apply(instance, Material::new));
}
'''
helper='\n    private static com.mojang.serialization.Codec<String> modporter1192NonEmptyStringCodec() {\n        return com.mojang.serialization.Codec.STRING.flatXmap(\n            __s -> __s.isEmpty() ? com.mojang.serialization.DataResult.error("Expected non-empty string")\n                : com.mojang.serialization.DataResult.success(__s),\n            __s -> __s.isEmpty() ? com.mojang.serialization.DataResult.error("Expected non-empty string")\n                : com.mojang.serialization.DataResult.success(__s));\n    }\n\n'
def h(x):return hashlib.sha256(x).hexdigest()
def put(p,s):p.parent.mkdir(parents=True,exist_ok=True);p.write_text(s)
def graph(p):return {x.relative_to(p).as_posix():h(x.read_bytes()) for x in p.rglob('*') if x.is_file()}
cases=('plain','nested','different-field','dynamic','identity','not-static','double-use','shadow-owner','drift','default','analyze')
selected=sys.argv[6:] or cases
assert len(set(selected))==len(selected) and set(selected)<=set(cases)
for case in selected:
 text=before
 if case=='different-field':text=text.replace('ExtraCodecs.NON_EMPTY_STRING.fieldOf("armor_material")','net.minecraft.util.ExtraCodecs.NON_EMPTY_STRING.fieldOf("material_name")')
 if case=="dynamic":text=text.replace('fieldOf("armor_material")','fieldOf(key())')
 if case=='identity':text=text.replace('    record Material', '    static Object expose() {return ExtraCodecs.NON_EMPTY_STRING;}\n    record Material')
 if case=='not-static':text=text.replace('static final Codec<Material>','final Codec<Material>')
 if case=='double-use':text=text.replace('instance.group(', 'instance.group(ExtraCodecs.NON_EMPTY_STRING.fieldOf("other").forGetter(value -> value.material()), ')
 if case=='shadow-owner':
  text=text.replace('import net.minecraft.util.ExtraCodecs;','').replace('    record Material', '''    static final class ExtraCodecs {
        static final Codec<String> NON_EMPTY_STRING = Codec.STRING;
    }
    record Material''')
 if case=='nested':
  text=text.replace('    record Material(String material) {}\n    static final Codec<Material>', '    public record Material(String material) {\n    static final Codec<Material>').replace(').apply(instance, Material::new));\n}', ').apply(instance, Material::new));\n    }\n}')
 src=out/(case+'-src');stage=out/(case+'-stage');dest=out/(case+'-port')
 for p,v in base.items():put(src/p,v)
 put(src/rel,text);shutil.copytree(src,stage)
 old=text.replace('net.minecraft.util.ExtraCodecs.NON_EMPTY_STRING.fieldOf','ExtraCodecs.NON_EMPTY_STRING.fieldOf')
 after=old.replace('ExtraCodecs.NON_EMPTY_STRING.fieldOf','modporter1192NonEmptyStringCodec().fieldOf')
 if case=='nested':after=after[:-8]+helper+'    }\n}\n'
 else:after=after[:-2]+helper+'}\n'
 if case=='drift':after=after.replace('Expected non-empty string','Changed')
 put(stage/rel,after)
 initial,frozen=graph(src),graph(stage)
 p=out/(case+'.tsv');p.write_text('profile\tPUBLISHER_1201_TO_FORGE_435_NON_EMPTY_STRING_FIELD_CODEC\n'+
  ''.join(f'file\t{sha}\t{k}\n' for k,sha in sorted(initial.items()))+
  f'staged\t{stage}\nmodern-classpath\t{modern}\ntarget-classpath\t{legacy}\n')
 selector='analyze' if case in ('default','analyze') else 'port'
 cmd=[java,'-XX:+PerfDisableSharedMem','-Djava.io.tmpdir='+str(out),'-Xmx355m','-cp',cp,'com.modporter.cli.MainKt',
  selector,'--src',str(src),'--from','forge@1.20.1','--to','forge@1.19.2','--experimental','--rule-report',str(out/(case+'.json'))]
 if selector=='port':cmd+=['--out',str(dest),'--offline','--no-resolve-deps']
 if case!='default':cmd+=['--route-rule-inputs',str(p)]
 r=subprocess.run(cmd,capture_output=True,timeout=100)
 raw=r.stdout+r.stderr;(out/(case+'.raw')).write_bytes(raw)
 assert graph(src)==initial and graph(stage)==frozen
 errors={'dynamic':'literal name','identity':'Exactly one','not-static':'single-evaluation static','double-use':'Exactly one',
   'shadow-owner':'unproved binary source member','drift':'scope bytes differ'}
 if case in errors:assert r.returncode==1 and errors[case].encode() in raw and not dest.exists(),(case,r.returncode,raw.decode())
 else:
  assert r.returncode==0,(case,r.returncode,raw.decode())
  if selector=='port':assert (dest/rel).read_text()==after
  else:assert not dest.exists()
 print(case,r.returncode,h(raw),dest.exists(),flush=True)
