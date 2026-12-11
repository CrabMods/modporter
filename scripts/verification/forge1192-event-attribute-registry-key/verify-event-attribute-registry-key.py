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
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.RangedAttribute;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.RegistryObject;
final class EventAttributeKeys {
    static final DeferredRegister<GameEvent> FN =
        DeferredRegister.create(Registries.GAME_EVENT, "independent");
    static final DeferredRegister<Attribute> COND =
        DeferredRegister.create(Registries.ATTRIBUTE, "independent");
    static final RegistryObject<GameEvent> ITEM_FN = FN.register("f", () -> new GameEvent("signal", 4));
    static final RegistryObject<Attribute> ITEM_COND = COND.register("c", () -> new RangedAttribute("example.distance", -1.0, -1.0, 1024.0).setSyncable(true));
}
'''
rel='src/main/java/witness/EventAttributeKeys.java'
def h(x):return hashlib.sha256(x).hexdigest()
def put(p,s):p.parent.mkdir(parents=True,exist_ok=True);p.write_text(s)
def graph(p):return {x.relative_to(p).as_posix():h(x.read_bytes()) for x in p.rglob('*') if x.is_file()}
for case in (sys.argv[6:] or ['pair','qualified','cross-role','stage-role','wrong-profile','optional','shadow','default','analyze']):
 s=before
 if case=='qualified':
  s=s.replace('import net.minecraft.core.registries.Registries;\n','').replace('create(Registries.', 'create(net.minecraft.core.registries.Registries.')
 if case=='cross-role':s=s.replace('create(Registries.GAME_EVENT','create(Registries.ATTRIBUTE')
 if case=='optional':s=s.replace('DeferredRegister.create(', 'DeferredRegister.createOptional(')
 if case=='shadow':
  s=s.replace('import net.minecraft.core.registries.Registries;','').replace('    static final DeferredRegister', '''    static final class Registries {
        static final net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<GameEvent>> GAME_EVENT = null;
        static final net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<Attribute>> ATTRIBUTE = null;
    }
    static final DeferredRegister''',1)
 st=out/(case+'-src');p=out/(case+'-stage'); dest=out/(case+'-port')
 for key,v in base.items():put(st/key,v)
 put(st/rel,s);shutil.copytree(st,p)
 changed=s.replace('import net.minecraft.core.registries.Registries;\n','').replace('net.minecraft.core.registries.Registries.', 'Registries.').replace(
  'Registries.GAME_EVENT','net.minecraft.core.Registry.GAME_EVENT_REGISTRY').replace(
  'Registries.ATTRIBUTE','net.minecraft.core.Registry.ATTRIBUTE_REGISTRY')
 if case=='stage-role':changed=changed.replace('Registry.GAME_EVENT_REGISTRY','Registry.ATTRIBUTE_REGISTRY',1)
 put(p/rel,changed)
 initial,frozen=graph(st),graph(p)
 manifest=out/(case+'.tsv')
 manifest.write_text('profile\tPUBLISHER_1201_TO_FORGE_435_EVENT_ATTRIBUTE_REGISTRY_KEYS\n'+''.join(f'file\t{sha}\t{k}\n' for k,sha in sorted(initial.items()))+f'staged\t{p}\nmodern-classpath\t{modern}\ntarget-classpath\t{legacy}\n')
 train='analyze' if case in ('default','analyze') else 'port'
 cmd=[java,'-XX:+PerfDisableSharedMem','-Djava.io.tmpdir='+str(out),'-Xmx310m','-cp',cp,'com.modporter.cli.MainKt',train,'--src',str(st),'--from','forge@1.20.1','--to','forge@1.19.2','--experimental','--rule-report',str(out/(case+'.json'))]
 if train=='port':cmd+=['--out',str(dest),'--offline','--no-resolve-deps']
 if case=='wrong-profile':manifest.write_text(manifest.read_text().replace('EVENT_ATTRIBUTE_REGISTRY_KEYS','LOOT_REGISTRY_KEYS'))
 if case!='default':cmd+=['--route-rule-inputs',str(manifest)]
 result=subprocess.run(cmd,capture_output=True,timeout=100); raw=result.stdout+result.stderr
 (out/(case+'.raw')).write_bytes(raw)
 assert initial==graph(st) and frozen==graph(p)
 bad={'cross-role':'unresolved reviewed original','stage-role':'scope bytes differ','wrong-profile':'direct native loot serializer registry key','optional':'direct native game event or attribute registry key','shadow':'direct native game event or attribute registry key'}
 if case in bad:assert result.returncode==1 and bad[case].encode() in raw and not dest.exists(),(case,result.returncode,raw.decode())
 elif train=='port':assert result.returncode==0 and (dest/rel).read_text()==changed,(case,result.returncode,raw.decode())
 else:assert result.returncode==0 and not dest.exists(),(case,result.returncode,raw.decode())
 print(case,result.returncode,h(raw),dest.exists(),flush=True)
