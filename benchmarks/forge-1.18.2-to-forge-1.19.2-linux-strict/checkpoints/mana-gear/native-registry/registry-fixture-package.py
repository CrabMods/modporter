import os,re,glob,io,zipfile,hashlib,urllib.request,concurrent.futures,base64,subprocess,sys
root=os.path.abspath(os.environ['FORGE1192_SDK_ROOT'])
jdk=root+'/official/jdk-17.0.19+10'
def load(q):
 k,u,h=q
 b=urllib.request.urlopen(u,timeout=25).read(25_000_001)
 assert len(b)<25_000_001 and hashlib.sha256(b).hexdigest()==h,(k,len(b),hashlib.sha256(b).hexdigest())
 return k,zipfile.ZipFile(io.BytesIO(b))
ss={'proof.managear.MaterialRegistryProof':"package proof.managear;\n\nimport java.util.Objects;\nimport net.minecraft.core.Registry;\nimport net.minecraft.nbt.CompoundTag;\nimport net.minecraft.resources.ResourceLocation;\nimport net.minecraft.world.item.ItemStack;\nimport net.minecraft.world.item.Items;\nimport net.minecraftforge.common.MinecraftForge;\nimport net.minecraftforge.event.server.ServerStartedEvent;\nimport net.minecraftforge.fml.common.Mod;\nimport net.silentchaos512.gear.api.part.PartType;\nimport net.silentchaos512.gear.api.util.StatGearKey;\nimport net.silentchaos512.gear.gear.material.MaterialInstance;\nimport net.silentchaos512.gear.gear.material.MaterialManager;\nimport net.silentchaos512.gear.gear.trait.TraitManager;\n\n@Mod(\"managear_strict_fixture\")\npublic final class MaterialRegistryProof {\n    public MaterialRegistryProof() {\n        MinecraftForge.EVENT_BUS.addListener(this::run);\n    }\n\n    private static void require(boolean condition, String description) {\n        if (!condition) throw new IllegalStateException(description);\n    }\n\n    private void run(ServerStartedEvent event) {\n        try {\n            final StatGearKey enchant = Objects.requireNonNull(StatGearKey.read(\"enchantment_value\"));\n            require(StatGearKey.read(\"enchantability\") == null, \"old unqualified name registered unexpectedly\");\n            for (String trait : new String[]{\"mana\", \"manaburst\", \"pixie\"}) {\n                final ResourceLocation id = new ResourceLocation(\"managear\", trait);\n                final var loaded = Objects.requireNonNull(TraitManager.get(id), trait);\n                require(loaded.getId().equals(id), \"wrong trait identity: \" + trait);\n            }\n            check(\"manasteel\", 20.0F, enchant);\n            check(\"elementium\", 20.0F, enchant);\n            check(\"terrasteel\", 26.0F, enchant);\n            System.out.println(\"MANAGEAR_NATIVE_MATERIAL_REGISTRY_PROOF_OK 3 materials, 3 traits, ingredients, stats, material NBT\");\n        } catch (Throwable failure) {\n            System.err.println(\"MANAGEAR_NATIVE_MATERIAL_REGISTRY_PROOF_FAILED\");\n            failure.printStackTrace();\n        }\n    }\n\n    private static void check(String name, float expected, StatGearKey stat) {\n        final ResourceLocation id = new ResourceLocation(\"managear\", name);\n        final var material = Objects.requireNonNull(MaterialManager.get(id), name);\n        require(material.getId().equals(id), \"unknown material fallback: \" + id);\n        final var ingot = Registry.ITEM.getOptional(new ResourceLocation(\"botania\", name + \"_ingot\")).orElseThrow();\n        require(material.getIngredient().test(new ItemStack(ingot)), \"Botania ingot not accepted: \" + name);\n        require(!material.getIngredient().test(new ItemStack(Items.DIRT)), \"dirt accepted: \" + name);\n        final var inst = MaterialInstance.of(material);\n        require(inst.getStatModifiers(PartType.MAIN, stat, ItemStack.EMPTY).stream()\n            .anyMatch(v -> Float.floatToIntBits(v.getValue()) == Float.floatToIntBits(expected)),\n            \"expected enchantment value missing: \" + name + \" \" + expected);\n        final var restored = MaterialInstance.read(inst.write(new CompoundTag()));\n        require(restored.getId().equals(id), \"material NBT lost identity: \" + name);\n        System.out.println(\"MANAGEAR_NATIVE_MATERIAL \" + id + \" enchantment_value=\" + expected);\n    }\n}\n"}
mc=glob.glob(root+'/forge1192-gradle-home/caches/forge_gradle/minecraft_user_repo/**/forge-1.19.2-43.5.0_mapped_official_1.19.2.jar',recursive=True)
assert len(mc)==1
with open(mc[0],'rb') as f: assert hashlib.file_digest(f,'sha256').hexdigest()=='7a0f1e5fd0ae189c8c725091f7341cc0c954a5667fe2f8a46b81cb9857bf5c53'
cp=mc+glob.glob(root+'/forge1192-auth-maven/**/*.jar',recursive=True)+glob.glob(root+'/forge1192-gradle-home/caches/modules-2/files-2.1/com.google.guava/guava/31.1-jre/**/*.jar',recursive=True)
mods=os.path.abspath(os.environ['MANAGEAR_DEPENDENCY_DIR'])
for jar,expected in [('silent-gear-1.19.2-3.2.6.jar','7e78097245befff184412256721a918563e35c8ea85d4d3d834fd909d54615a1'),('silent-lib-1.19.2-7.0.3.jar','14e35328bccfc3a91ab27860dd4048c14e865cc547ca7c1a6010f55e988e72b9')]:
 p=os.path.join(mods,jar)
 with open(p,'rb') as f: assert hashlib.file_digest(f,'sha256').hexdigest()==expected
 cp.append(p)
J=r'''
import java.util.*;
import java.io.*;
import java.net.*;
import javax.tools.*;
import java.util.stream.*;
import java.security.*;
class Data extends SimpleJavaFileObject { String n; byte[] b; ByteArrayOutputStream out; Data(String n, Kind k, byte[] b){super(URI.create("memory:///"+n.replace('.','/')+k.extension),k);this.n=n;this.b=b;} public CharSequence getCharContent(boolean a){ return new String(b, java.nio.charset.StandardCharsets.UTF_8); } public InputStream openInputStream(){return new ByteArrayInputStream(b);} public OutputStream openOutputStream(){out=new ByteArrayOutputStream();return out;} }
Map<String,Data> deps=new LinkedHashMap<>();
List<Data> sources=new ArrayList<>();
JavaCompiler p=ToolProvider.getSystemJavaCompiler();
var d=new DiagnosticCollector<JavaFileObject>();
var base=p.getStandardFileManager(d,Locale.ROOT,null);
Map<String,Data> outputs=new TreeMap<>();
class FM extends ForwardingJavaFileManager<StandardJavaFileManager> { FM(StandardJavaFileManager b){super(b);} public String inferBinaryName(Location l, JavaFileObject f){return f instanceof Data a?a.n:super.inferBinaryName(l,f);} public JavaFileObject getJavaFileForInput(Location l,String n,JavaFileObject.Kind k)throws IOException{if(l==StandardLocation.CLASS_PATH&&k==JavaFileObject.Kind.CLASS&&deps.containsKey(n))return deps.get(n);return super.getJavaFileForInput(l,n,k);} public Iterable<JavaFileObject> list(Location l,String n,Set<JavaFileObject.Kind> k,boolean rec)throws IOException{var a=new ArrayList<JavaFileObject>();for(var x:super.list(l,n,k,rec))a.add(x);if(l==StandardLocation.CLASS_PATH&&k.contains(JavaFileObject.Kind.CLASS))for(var x:deps.values()){var pkg=x.n.substring(0,x.n.lastIndexOf('.'));if(pkg.equals(n)||(rec&&pkg.startsWith(n+".")))a.add(x);}return a;} public JavaFileObject getJavaFileForOutput(Location l,String n,JavaFileObject.Kind k,FileObject sibling){var o=new Data(n,k,null);outputs.put(n,o);return o;} }
'''
import json
e=lambda b:base64.b64encode(b).decode()
for n,s in ss.items(): J+=f'sources.add(new Data("{n}",JavaFileObject.Kind.SOURCE,Base64.getDecoder().decode("{e(s.encode())}")));\n'
J+='var opts=List.of("--release","17","-proc:none","-classpath",'+json.dumps(':'.join(cp))+');\n'
J+='boolean ok=p.getTask(null,new FM(base),d,opts,null,sources).call();\n'
J+='for(var x:d.getDiagnostics())System.out.println("DIAG "+x);\n'
J+='System.out.println("COMPILE="+ok+" DEPS="+deps.size()+" OUT="+outputs.size());\n'
J+='for(var e:outputs.entrySet())if(e.getValue().out!=null)System.out.println("CLASS "+e.getKey()+" "+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(e.getValue().out.toByteArray())));\n/exit\n'
R=glob.glob(root+'/forge1192-gradle-home/**/renamer-2.0.4-all.jar',recursive=True)
M=os.environ['FORGE1192_REOBF_MAPPING']
assert len(R)==1
def hf(p):
 with open(p,'rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
assert hf(R[0])=='86a5c5d35b87e19c3ea99ffdc6d8e12b2bca3067a646a40a9fd91b6dc0d9376c'
assert hf(M)=='223e759b10b8959c1b91ef59e2cb669896c2978017d67eb03cad337d18f3f287'
J=J[:J.rfind('/exit')]
J+='String renamerPath='+json.dumps(R[0])+';\n'
J+='String mappingPath='+json.dumps(M)+';\n'
J+='String depsCp='+json.dumps(':'.join(cp))+';\n'
J+=r'''
void remap() throws Exception {
 var loader=new java.net.URLClassLoader(new java.net.URL[]{java.nio.file.Path.of(renamerPath).toUri().toURL()});
 var c=loader.loadClass("net.minecraftforge.renamer.api.ClassProvider");
 var bc=loader.loadClass("net.minecraftforge.renamer.api.ClassProvider$Builder");
 var builder=c.getMethod("builder").invoke(null);
 for(String p:depsCp.split(":"))bc.getMethod("addLibrary",java.nio.file.Path.class).invoke(builder,java.nio.file.Path.of(p));
 for(var e:deps.entrySet())bc.getMethod("addClass",String.class,byte[].class).invoke(builder,e.getKey().replace('.','/'),e.getValue().b);
 for(var e:outputs.entrySet())bc.getMethod("addClass",String.class,byte[].class).invoke(builder,e.getKey().replace('.','/'),e.getValue().out.toByteArray());
 var cp=bc.getMethod("build").invoke(builder);
 var files=loader.loadClass("net.minecraftforge.renamer.relocated.net.minecraftforge.srgutils.IMappingFile");
 var m=files.getMethod("load",java.io.File.class).invoke(null,new java.io.File(mappingPath));
 var tr=loader.loadClass("net.minecraftforge.renamer.internal.RenamingTransformer");
 var transformer=tr.getConstructor(c,files,java.util.function.Consumer.class,boolean.class).newInstance(cp,m,(java.util.function.Consumer<String>)System.err::println,false);
 var ce=loader.loadClass("net.minecraftforge.renamer.api.Transformer$ClassEntry");
 var ei=loader.loadClass("net.minecraftforge.renamer.api.Transformer$Entry");
 for(var e:outputs.entrySet()){
  var input=ce.getMethod("create",String.class,long.class,byte[].class).invoke(null,e.getKey().replace('.','/')+".class",0L,e.getValue().out.toByteArray());
  var out=tr.getMethod("process",ce).invoke(transformer,input);
  var bytes=(byte[])ei.getMethod("getData").invoke(out);
  if(Arrays.equals(bytes,e.getValue().out.toByteArray())) throw new AssertionError("no remap "+e.getKey());
  System.out.println("SRG "+e.getKey()+" "+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))+" "+Base64.getEncoder().encodeToString(bytes));
 }
 c.getMethod("close").invoke(cp);
 System.out.println("RENAMER_IN_MEMORY_OK");
}
remap()
/exit
'''
p=subprocess.run([jdk+'/bin/jshell','-J-Xmx400m','--execution','local','-'],input=J.encode(),capture_output=True,timeout=100)
out=p.stdout+p.stderr
lines=out.decode(errors="replace").splitlines()
for line in lines:
 if line.startswith(("SRG ","CLASS ")): print(" ".join(line.split()[:3]))
 else: print(line)
assert b"COMPILE=true" in p.stdout and b"OUT=1" in p.stdout and b"RENAMER_IN_MEMORY_OK" in p.stdout and b"Exception" not in p.stdout
rs=[ln.split() for ln in lines if ln.startswith("SRG ")]
assert len(rs)==1
_,name,d,b64=rs[0]; klass=base64.b64decode(b64); assert hashlib.sha256(klass).hexdigest()==d
mcmeta=b'{"pack":{"description":"Native Mana Gear registry fixture","pack_format":9,"forge:resource_pack_format":9,"forge:data_pack_format":10}}\n'
mods_toml="modLoader=\"javafml\"\nloaderVersion=\"[43,)\"\nlicense=\"MIT\"\n\n[[mods]]\nmodId=\"managear_strict_fixture\"\nversion=\"1.0.0\"\ndisplayName=\"Mana Gear Native Material Registry Fixture\"\ndescription='''Optional stock-run benchmark only; does not alter Mana Gear.'''\n\n[[dependencies.managear_strict_fixture]]\nmodId=\"managear\"\nmandatory=true\nversionRange=\"[1.19.2-2.2.4]\"\nordering=\"AFTER\"\nside=\"SERVER\"\n\n[[dependencies.managear_strict_fixture]]\nmodId=\"silentgear\"\nmandatory=true\nversionRange=\"[3.2.6]\"\nordering=\"AFTER\"\nside=\"SERVER\"\n\n[[dependencies.managear_strict_fixture]]\nmodId=\"botania\"\nmandatory=true\nversionRange=\"[1.19.2-440.2-FORGE]\"\nordering=\"AFTER\"\nside=\"SERVER\"\n".encode()
buf=io.BytesIO()
with zipfile.ZipFile(buf,'w') as jar:
 for n,b in sorted({'META-INF/mods.toml':mods_toml, 'pack.mcmeta':mcmeta, name.replace(".","/")+".class":klass}.items()):
  e=zipfile.ZipInfo(n,(1980,1,1,0,0,0)); e.compress_type=zipfile.ZIP_DEFLATED; e.external_attr=0o644<<16; jar.writestr(e,b)
b=buf.getvalue(); print("NATIVE_FIXTURE_JAR_SHA",hashlib.sha256(b).hexdigest(),"bytes",len(b))
if len(sys.argv)==2:
 with open(sys.argv[1],"xb") as f:f.write(b)
