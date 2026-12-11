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
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraftforge.common.ForgeConfigSpec;
final class ConfigWriter {
    private static final List<String> DEFAULT = new ArrayList<>();
    private static final List<String> EVAL = new ArrayList<>();
    private static List<String> values() { EVAL.add("default"); return DEFAULT; }
    private static Predicate<Object> validator() { EVAL.add("validator"); return o -> o instanceof String; }
    static String emit() {
        var builder = new ForgeConfigSpec.Builder();
        var value = builder.push("common").comment("Example comment").translation("feature.labels")
            .defineListAllowEmpty("feature.labels", values(), validator());
        if (value.getDefault() != DEFAULT) throw new AssertionError("lost reference");
        return value.getPath()+";"+EVAL+";"+builder.pop().build().getSpec().get(value.getPath());
    }
}
'''
helper='''
    private static <T> net.minecraftforge.common.ForgeConfigSpec.ConfigValue<java.util.List<? extends T>>
    modporter1192DefineListAllowEmpty(net.minecraftforge.common.ForgeConfigSpec.Builder __mp1192ConfigBuilder,
            String path, java.util.List<? extends T> value, java.util.function.Predicate<Object> predicate) {
        return __mp1192ConfigBuilder.defineListAllowEmpty(java.util.List.of(path.split("\\\\.", -1)), () -> value, predicate);
    }

'''
rel='src/main/java/witness/ConfigWriter.java'
def h(x):return hashlib.sha256(x).hexdigest()
def put(p,s):p.parent.mkdir(parents=True,exist_ok=True);p.write_text(s)
def graph(p):return {x.relative_to(p).as_posix():h(x.read_bytes()) for x in p.rglob('*') if x.is_file()}
for case in (sys.argv[6:] or ['owned','fresh-inline','open-builder','dynamic-path','supplied','drift','default','analyze']):
 s=before
 if case=='fresh-inline':
  s=s.replace('var builder = new ForgeConfigSpec.Builder();\n        var value = builder.', 'var value = new ForgeConfigSpec.Builder().').replace('+";"+builder.pop().build().getSpec().get(value.getPath())','')
 if case=='open-builder':
  s=s.replace('emit() {\n        var builder = new ForgeConfigSpec.Builder();','emit(ForgeConfigSpec.Builder builder) {')
 if case=='dynamic-path':s=s.replace('("feature.labels", values()', '(String.valueOf("feature.labels"), values()')
 if case=='supplied':s=s.replace('("feature.labels", values()', '("feature.labels", () -> values()')
 st=out/(case+'-src');p=out/(case+'-stage');dest=out/(case+'-port')
 for key,v in base.items():put(st/key,v)
 put(st/rel,s);shutil.copytree(st,p)
 beforecall='builder.push(' if case!='fresh-inline' else 'new ForgeConfigSpec.Builder().push('
 changed=s.replace('var value = '+beforecall,'var value = modporter1192DefineListAllowEmpty('+beforecall).replace(
  '.translation("feature.labels")\n            .defineListAllowEmpty(','.translation("feature.labels"), ')
 changed=changed[:-2]+helper+'}\n'
 if case=='drift':changed=changed.replace('() -> value','() -> java.util.List.of()')
 put(p/rel,changed)
 initial,frozen=graph(st),graph(p)
 manifest=out/(case+'.tsv')
 manifest.write_text('profile\tPUBLISHER_1201_TO_FORGE_435_CONFIG_LIST\n'+''.join(f'file\t{sha}\t{k}\n' for k,sha in sorted(initial.items()))+f'staged\t{p}\nmodern-classpath\t{modern}\ntarget-classpath\t{legacy}\n')
 train='analyze' if case in ('default','analyze') else 'port'
 cmd=[java,'-XX:+PerfDisableSharedMem','-Djava.io.tmpdir='+str(out),'-Xmx290m','-cp',cp,'com.modporter.cli.MainKt',train,'--src',str(st),'--from','forge@1.20.1','--to','forge@1.19.2','--experimental','--rule-report',str(out/(case+'.json'))]
 if train=='port':cmd+=['--out',str(dest),'--offline','--no-resolve-deps']
 if case!='default':cmd+=['--route-rule-inputs',str(manifest)]
 result=subprocess.run(cmd,capture_output=True,timeout=100);raw=result.stdout+result.stderr
 (out/(case+'.raw')).write_bytes(raw)
 assert initial==graph(st) and frozen==graph(p)
 bad={'open-builder':'unique owned stable','dynamic-path':'literal dotted path','supplied':'descriptor','drift':'bytes differ'}
 if case in bad:assert result.returncode==1 and bad[case].encode() in raw and not dest.exists(),(case,result.returncode,raw.decode())
 elif train=='port':assert result.returncode==0 and (dest/rel).read_text()==changed,(case,result.returncode,raw.decode())
 else:assert result.returncode==0 and not dest.exists(),(case,result.returncode,raw.decode())
 print(case,result.returncode,h(raw),dest.exists(),flush=True)
