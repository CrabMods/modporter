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
import net.minecraft.world.item.ArmorMaterials;
final class MaterialConsumer {
    record Material(ArmorMaterials material) {}
    static final Codec<Material> CONTENT = RecordCodecBuilder.create(instance -> instance.group(
        ArmorMaterials.CODEC.fieldOf("armor_material").forGetter(value -> value.material())
    ).apply(instance, Material::new));
}
'''
helper='''
    private static com.mojang.serialization.Codec<net.minecraft.world.item.ArmorMaterials> modporter1192ArmorMaterialCodec() {
        final var values = net.minecraft.world.item.ArmorMaterials.values();
        return net.minecraft.util.ExtraCodecs.orCompressed(net.minecraft.util.ExtraCodecs.stringResolverCodec(material -> material.getName(), name -> {
            for (var material : values) if (material.getName().equals(name)) return material;
            return null;
        }), net.minecraft.util.ExtraCodecs.idResolverCodec(net.minecraft.world.item.ArmorMaterials::ordinal,
            ordinal -> ordinal >= 0 && ordinal < values.length ? values[ordinal] : null, -1));
    }

'''
def h(x):return hashlib.sha256(x).hexdigest()
def put(p,s):p.parent.mkdir(parents=True,exist_ok=True);p.write_text(s)
def graph(p):return {x.relative_to(p).as_posix():h(x.read_bytes()) for x in p.rglob('*') if x.is_file()}
cases=('plain','different-field','dynamic','identity','not-static','double-use','shadow-owner','drift','default','analyze')
selected=sys.argv[6:] or cases
assert len(set(selected))==len(selected) and set(selected)<=set(cases)
for case in selected:
 text=before
 if case=='different-field':text=text.replace('ArmorMaterials.CODEC.fieldOf("armor_material")','net.minecraft.world.item.ArmorMaterials.CODEC.fieldOf("material_name")')
 if case=='dynamic':text=text.replace('fieldOf("armor_material")','fieldOf(key())')
 if case=='identity':text=text.replace('    record Material', '    static Object expose() {return ArmorMaterials.CODEC;}\n    record Material')
 if case=='not-static':text=text.replace('static final Codec<Material>','final Codec<Material>')
 if case=='double-use':text=text.replace('instance.group(', 'instance.group(ArmorMaterials.CODEC.fieldOf("other").forGetter(value -> value.material()), ')
 if case=='shadow-owner':
  text=text.replace('import net.minecraft.world.item.ArmorMaterials;','').replace('    record Material', '''    static final class ArmorMaterials {
        static final Codec<ArmorMaterials> CODEC = Codec.STRING.xmap(s -> new ArmorMaterials(), a -> "own");
    }
    record Material''')
 src=out/(case+'-src');stage=out/(case+'-stage');dest=out/(case+'-port')
 for p,v in base.items():put(src/p,v)
 put(src/rel,text);shutil.copytree(src,stage)
 old=text.replace('net.minecraft.world.item.ArmorMaterials.CODEC.fieldOf','ArmorMaterials.CODEC.fieldOf')
 after=old.replace('ArmorMaterials.CODEC.fieldOf','modporter1192ArmorMaterialCodec().fieldOf')
 after=after[:-2]+helper+'}\n'
 if case=='drift':after=after.replace('ordinal >= 0','ordinal > 0')
 put(stage/rel,after)
 initial,frozen=graph(src),graph(stage)
 p=out/(case+'.tsv');p.write_text('profile\tPUBLISHER_1201_TO_FORGE_435_ARMOR_MATERIAL_FIELD_CODEC\n'+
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
