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
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraftforge.client.model.generators.ItemModelBuilder;
@SuppressWarnings("removal")
final class ModelWriter {
    static String emit() {
        return new ItemModelBuilder(new ResourceLocation("fixture", "item/example"), null)
            .transforms()
            .transform(ItemDisplayContext.GUI).rotation(31.0F, 136.0F, 0.0F).scale(0.625F).end()
            .transform(ItemDisplayContext.FIRST_PERSON_LEFT_HAND).translation(0F,-1F,2F).end()
            .transform(ItemDisplayContext.GROUND).rotation(90F, 0F, 0F).scale(0.25F, 0.25F, 0.25F).end()
            .end().toJson().toString();
    }
}
'''
rel='src/main/java/witness/ModelWriter.java'
def h(x):return hashlib.sha256(x).hexdigest()
def put(p,s):p.parent.mkdir(parents=True,exist_ok=True);p.write_text(s)
def graph(p):return {x.relative_to(p).as_posix():h(x.read_bytes()) for x in p.rglob('*') if x.is_file()}
for case in (sys.argv[6:] or ['pair','qualified','alias','other-enum','nonliteral','escape','shadow','drift','default','analyze']):
 s=before
 if case=='qualified':
  s=s.replace('import net.minecraft.world.item.ItemDisplayContext;\n','').replace('transform(ItemDisplayContext.', 'transform(net.minecraft.world.item.ItemDisplayContext.')
 if case=='alias':
  s=s.replace('        return new ItemModelBuilder(new ResourceLocation("fixture", "item/example"), null)', '        ItemModelBuilder builder = new ItemModelBuilder(new ResourceLocation("fixture", "item/example"), null);\n        return builder')
 if case=='other-enum':s=s.replace('ItemDisplayContext.GUI','ItemDisplayContext.OTHER')
 if case=='nonliteral':s=s.replace('rotation(31.0F','rotation(Float.parseFloat("31")')
 if case=='shadow':
  s=s.replace('import net.minecraft.world.item.ItemDisplayContext;\n','').replace('    static String emit()', '    enum ItemDisplayContext { GUI, FIRST_PERSON_LEFT_HAND, GROUND }\n    static String emit()')
 if case=='escape':s=s.replace('    static String emit', '    static Object exposed() { return ItemDisplayContext.FIXED; }\n    static String emit')
 st=out/(case+'-src');p=out/(case+'-stage');dest=out/(case+'-port')
 for key,v in base.items():put(st/key,v)
 put(st/rel,s);shutil.copytree(st,p)
 changed=s.replace('import net.minecraft.world.item.ItemDisplayContext;\n','').replace(
  'net.minecraft.world.item.ItemDisplayContext.','ItemDisplayContext.').replace(
  'ItemDisplayContext.','net.minecraft.client.renderer.block.model.ItemTransforms.TransformType.')
 if case=='drift':changed=changed.replace('31.0F','33.0F')
 put(p/rel,changed)
 initial,frozen=graph(st),graph(p)
 manifest=out/(case+'.tsv')
 manifest.write_text('profile\tPUBLISHER_1201_TO_FORGE_435_MODEL_DISPLAY_CONTEXT\n'+''.join(f'file\t{sha}\t{k}\n' for k,sha in sorted(initial.items()))+f'staged\t{p}\nmodern-classpath\t{modern}\ntarget-classpath\t{legacy}\n')
 train='analyze' if case in ('default','analyze') else 'port'
 cmd=[java,'-XX:+PerfDisableSharedMem','-Djava.io.tmpdir='+str(out),'-Xmx290m','-cp',cp,'com.modporter.cli.MainKt',train,'--src',str(st),'--from','forge@1.20.1','--to','forge@1.19.2','--experimental','--rule-report',str(out/(case+'.json'))]
 if train=='port':cmd+=['--out',str(dest),'--offline','--no-resolve-deps']
 if case!='default':cmd+=['--route-rule-inputs',str(manifest)]
 result=subprocess.run(cmd,capture_output=True,timeout=100); raw=result.stdout+result.stderr
 (out/(case+'.raw')).write_bytes(raw)
 assert initial==graph(st) and frozen==graph(p)
 bad={'alias':'fresh owned','other-enum':'Unreviewed native model display role',
  'nonliteral':'Unreviewed model vector','escape':'escapes native datagen','shadow':'unresolved reviewed original','drift':'bytes differ'}
 if case in bad:assert result.returncode==1 and bad[case].encode() in raw and not dest.exists(),(case,result.returncode,raw.decode())
 elif train=='port':assert result.returncode==0 and (dest/rel).read_text()==changed,(case,result.returncode,raw.decode())
 else:assert result.returncode==0 and not dest.exists(),(case,result.returncode,raw.decode())
 print(case,result.returncode,h(raw),dest.exists(),flush=True)
