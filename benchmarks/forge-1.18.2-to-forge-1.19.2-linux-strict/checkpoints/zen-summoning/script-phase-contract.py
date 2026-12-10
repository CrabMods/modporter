import os,re,glob,io,zipfile,hashlib,urllib.request,concurrent.futures,base64,subprocess,sys
root=os.path.abspath(os.environ['FORGE1192_SDK_ROOT'])
jdk=root+'/official/jdk-17.0.19+10'
def get(p):
 k,u,h,algo=p
 for attempt in range(3):
  try:
   with urllib.request.urlopen(u,timeout=18) as f: data=f.read(20_000_001)
   break
  except (OSError,urllib.error.URLError) as e:
   print('PUBLIC INPUT RETRY',k,attempt+1,type(e).__name__,flush=True)
   if attempt==2: raise
 assert len(data)<=20_000_000 and hashlib.new(algo,data).hexdigest()==h, (k,len(data))
 print('INPUT',k,len(data),hashlib.sha256(data).hexdigest(),flush=True)
 return k,zipfile.ZipFile(io.BytesIO(data))
pins=[
 ('source','https://codeload.github.com/TeamDman/ZenSummoning/zip/b52bd3a6e3f96a26b800a5ca83a6e84fe7e88d30','80f4fa85508e5808869429ab32a88fc59aa5918fbdd80932f78951dd0b3b41ff','sha256'),
 ('ct','https://cdn.modrinth.com/data/Xg35A4rS/versions/IIcMI0Vj/CraftTweaker-forge-1.19.2-10.1.56.jar','ca2d62f472e7442b09d77583cd5688f74b186c8ae6a8d1244acbb29ddb60b3b4abaa5b8c8372de7a2dd7cb2774814b36a53c7a671b4cc9b9b03339676c7e37d7','sha512')]
with concurrent.futures.ThreadPoolExecutor() as ex:z=dict(ex.map(get,pins))
ss={n.split('/src/main/java/',1)[1][:-5].replace('/','.') :z['source'].read(n).decode() for n in z['source'].namelist() if n.endswith('.java') and '/src/main/java/' in n}

import difflib
old=dict(ss)
def find(suffix):
 x=[k for k in ss if k.endswith('.'+suffix)];assert len(x)==1;return x[0]
def rep(f,a,b,count=1):
 k=find(f); assert ss[k].count(a)==count,(f,a,ss[k].count(a));ss[k]=ss[k].replace(a,b)
zs=z['ct'].namelist()
idata=[k[:-6].replace('/','.') for k in zs if k.endswith('/IData.class') and '/crafttweaker/api/' in k]
assert len(idata)==1,idata
print('IData',idata,flush=True)
rep('MobInfo','com.blamejared.crafttweaker.api.data.base.IData',idata[0])
rep('MobInfo','return mob.getRegistryName();','return net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES.getKey(mob);')
rep('SummoningInfo','ForgeRegistries.ENTITIES','ForgeRegistries.ENTITY_TYPES')
rep('SummoningInfo','SoundEvents.EVOKER_PREPARE_WOLOLO.getRegistryName()','net.minecraft.core.Registry.SOUND_EVENT.getKey(SoundEvents.EVOKER_PREPARE_WOLOLO)')
rep('Registrar','ForgeRegistries.BLOCK_ENTITIES','ForgeRegistries.BLOCK_ENTITY_TYPES')
rep('ForgeEventHandlers','event.getWorld()','event.getLevel()')
rep('DataGenerator','net.minecraftforge.forge.event.lifecycle.GatherDataEvent','net.minecraftforge.data.event.GatherDataEvent')
rep('DataGenerator','generator.addProvider(new ','generator.addProvider(true, new ',3)
rep('BlockAltar','import net.minecraft.network.chat.TranslatableComponent;','import net.minecraft.network.chat.Component;')
rep('BlockAltar','player.sendMessage(new TranslatableComponent(','player.sendSystemMessage(Component.translatable(',3)
rep('BlockAltar','), Util.NIL_UUID);','));',3)
rep('JEIPlugin','new ItemStack(Registrar.ALTAR_BLOCK.get()), ZenSummoning.JEI_CATEGORY','new ItemStack(Registrar.ALTAR_BLOCK.get()), AltarCategory.TYPE')
rep('JEIPlugin','SummoningDirector.getSummonInfos(), ZenSummoning.JEI_CATEGORY','AltarCategory.TYPE, SummoningDirector.getSummonInfos()')
rep('AltarCategory','import mezz.jei.api.gui.IRecipeLayout;','import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;\nimport mezz.jei.api.recipe.IFocusGroup;\nimport mezz.jei.api.recipe.RecipeIngredientRole;\nimport mezz.jei.api.recipe.RecipeType;')
rep('AltarCategory','import mezz.jei.api.gui.ingredient.IGuiItemStackGroup;\n','')
rep('AltarCategory','import mezz.jei.api.ingredients.IIngredients;\n','')
rep('AltarCategory','import net.minecraft.network.chat.TranslatableComponent;\n','')
rep('AltarCategory','guiHelper.createDrawableIngredient(new ItemStack(Registrar.ALTAR_BLOCK.get()))','guiHelper.createDrawableIngredient(VanillaTypes.ITEM_STACK, new ItemStack(Registrar.ALTAR_BLOCK.get()))')
rep('AltarCategory','@Override\n\tpublic ResourceLocation getUid() {\n\t\treturn ZenSummoning.JEI_CATEGORY;\n\t}\n\n\t@Override\n\tpublic Class<SummoningInfo> getRecipeClass() {\n\t\treturn SummoningInfo.class;\n\t}','static final RecipeType<SummoningInfo> TYPE = new RecipeType<>(ZenSummoning.JEI_CATEGORY, SummoningInfo.class);\n\n\t@Override\n\tpublic RecipeType<SummoningInfo> getRecipeType() {\n\t\treturn TYPE;\n\t}')
rep('AltarCategory','new TranslatableComponent(','Component.translatable(')
k=find('AltarCategory')
i=ss[k].index('\t@Override\n\tpublic void setIngredients')
j=ss[k].index('\t@Override\n\tpublic void draw',i)
ss[k]=ss[k][:i]+'''	@Override
	public void setRecipe(IRecipeLayoutBuilder builder, SummoningInfo recipe, IFocusGroup focuses) {
		List<ItemStack> catalysts = Stream.ofNullable(recipe.getCatalyst())
				.flatMap(x -> Arrays.stream(x.getIngredient().getItems()))
				.map(IItemStack::getInternal)
				.map(ItemStack::copy)
				.toList();
		List<ItemStack> inputs = Stream.concat(catalysts.stream(), recipe.getReagents().stream()
				.flatMap(x -> Arrays.stream(x.getIngredient().getItems()))
				.map(IItemStack::getInternal)
				.map(ItemStack::copy))
				.toList();
		if (!catalysts.isEmpty()) {
			ListTag lore = new ListTag();
			lore.add(StringTag.valueOf(Component.Serializer.toJson(Component.translatable("jei.zensummoning.catalyst.lore"))));
			inputs.get(0).getOrCreateTagElement("display").put("Lore", lore);
		}
		if (!inputs.isEmpty()) {
			builder.addInputSlot(WIDTH / 2 - 8, HEIGHT / 2 - 16).addItemStack(inputs.get(0));
			final double dist = 25 + inputs.size() * 2;
			final double cut = Math.PI * 2 / (inputs.size() - 1);
			for (int i = 0; i < inputs.size() - 1; i++) {
				double x = Math.cos(cut * i) * dist;
				double y = Math.sin(cut * i) * dist;
				builder.addInputSlot(WIDTH / 2 - 8 + (int) x, HEIGHT / 2 - 8 + (int) y)
						.addItemStack(inputs.get(i + 1));
			}
		}
		builder.addOutputSlot(WIDTH / 2 - 8, HEIGHT / 2 - 8).addItemStack(new ItemStack(Registrar.ALTAR_BLOCK.get()));
		for (MobInfo mob : recipe.getMobs()) {
			SpawnEggItem egg = SpawnEggItem.byId(mob.getEntityType());
			if (egg != null) builder.addInvisibleIngredients(RecipeIngredientRole.OUTPUT).addItemStack(new ItemStack(egg));
		}
	}

'''+ss[k][j:]
for n,s in sorted(ss.items()):
 if s!=old[n]: print('ADAPTED',n,hashlib.sha256(s.encode()).hexdigest(),flush=True)
if '--emit-patch' in sys.argv:
 for n,s in sorted(ss.items()):
  if s!=old[n]:
   f='src/main/java/'+n.replace('.','/')+'.java'
   print(''.join(difflib.unified_diff(old[n].splitlines(keepends=True),s.splitlines(keepends=True),'a/'+f,'b/'+f)),end='')
 sys.exit(0)
prefix=sorted(set(m for s in ss.values() for m in re.findall(r'^import\s+((?:com\.blamejared|org\.openzen)\.[\w.]+)',s,re.M)))
prefix+=['org.openzen.zencode.java.']
print('PREFIX',prefix, 'AUTHORED',len(ss),flush=True)
allclasses={n[:-6].replace('/','.'):zz.read(n) for k,zz in z.items() if k!='source' for n in zz.namelist() if n.endswith('.class') and '/' in n}
names={n for n in allclasses if any(n==p or (p.endswith('.') and n.startswith(p)) or n.startswith(p+'$') for p in prefix)}
import struct
def refs(b):
 f=io.BytesIO(b);f.read(8)
 u2=lambda:struct.unpack('>H',f.read(2))[0]
 c=[None]*u2();i=1
 while i<len(c):
  t=f.read(1)[0]
  if t==1: c[i]=f.read(u2()).decode('utf8','replace')
  elif t in (7,8,16,19,20): c[i]=u2()
  elif t in (9,10,11,12,17,18,3,4):f.read(4)
  elif t in (5,6):f.read(8);i+=1
  elif t==15:f.read(3)
  else:raise ValueError(t)
  i+=1
 f.read(2);n=u2(); parent=u2(); ints=[u2() for _ in range(u2())]
 hierarchy={c[c[j]].replace('/','.') for j in [parent]+ints if j}
 # Preserve exact declared signatures, not implementation refs.
 explicit={v.replace('/','.') for x in c if isinstance(x,str) and len(x)<340 and x.startswith(('(','L','<')) for v in re.findall(r'L([A-Za-z0-9_$/]+)',x) if '/' in v}
 return hierarchy,explicit
for _ in range(3):
 names |= {r for n in names for r in refs(allclasses[n])[0] if r in allclasses}
names|={r for n in names for r in refs(allclasses[n])[1] if r in allclasses}
for _ in range(5):
 names |= {r for n in names for r in refs(allclasses[n])[0] if r in allclasses}
print('CLASSES',len(names),sum(len(allclasses[n]) for n in names))
mc=glob.glob(root+'/forge1192-gradle-home/caches/forge_gradle/minecraft_user_repo/**/forge-1.19.2-43.5.0_mapped_official_1.19.2.jar',recursive=True)
assert len(mc)==1
with open(mc[0],'rb') as f: assert hashlib.file_digest(f,'sha256').hexdigest()=='7a0f1e5fd0ae189c8c725091f7341cc0c954a5667fe2f8a46b81cb9857bf5c53'
cp=glob.glob(root+'/forge1192-gradle-home/caches/forge_gradle/deobf_dependencies/mezz/jei/**/*mapped_official*.jar',recursive=True)+mc+glob.glob(root+'/forge1192-auth-maven/**/*.jar',recursive=True)+glob.glob(root+'/forge1192-gradle-home/caches/modules-2/files-2.1/com.google.guava/guava/31.1-jre/**/*.jar',recursive=True)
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
for n in sorted(names):
 b=e(allclasses[n])
 if len(b)>45000:
  J+='ByteArrayOutputStream part=new ByteArrayOutputStream();\n'
  J+='\n'.join('part.writeBytes(Base64.getDecoder().decode('+json.dumps(e(allclasses[n][i:i+12000]))+'));' for i in range(0,len(allclasses[n]),12000))+'\n'
  J+=f'deps.put("{n}",new Data("{n}",JavaFileObject.Kind.CLASS,part.toByteArray()));\n'
 else:J+=f'deps.put("{n}",new Data("{n}",JavaFileObject.Kind.CLASS,Base64.getDecoder().decode("{b}")));\n'
for n,s in ss.items(): J+=f'sources.add(new Data("{n}",JavaFileObject.Kind.SOURCE,Base64.getDecoder().decode("{e(s.encode())}")));\n'
J+='var opts=List.of("--release","17","-proc:none","-classpath",'+json.dumps(':'.join(cp))+');\n'
J+='boolean ok=p.getTask(null,new FM(base),d,opts,null,sources).call();\n'
J+='for(var x:d.getDiagnostics())System.out.println("DIAG "+x);\n'
J+='System.out.println("COMPILE="+ok+" DEPS="+deps.size()+" OUT="+outputs.size());\n'
J+='for(var e:outputs.entrySet())if(e.getValue().out!=null)System.out.println("CLASS "+e.getKey()+" "+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(e.getValue().out.toByteArray()))+" "+Base64.getEncoder().encodeToString(e.getValue().out.toByteArray()));\n/exit\n'

J=J[:J.rfind('/exit')]
J+='String depPath='+json.dumps(':'.join(cp))+';\n'
J+=r'''
void probeScriptPhase() throws Exception {
 var urls=Arrays.stream(depPath.split(":")).map(x->{try{return java.nio.file.Path.of(x).toUri().toURL();}catch(Exception e){throw new RuntimeException(e);}}).toArray(java.net.URL[]::new);
 class Exact extends java.net.URLClassLoader {
  Exact(){super(urls,ClassLoader.getPlatformClassLoader());}
  @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
   Data d=outputs.get(name);
   byte[] v=d==null?(deps.containsKey(name)?deps.get(name).b:null):d.out.toByteArray();
   return v==null?super.findClass(name):defineClass(name,v,0,v.length);
  }
 }
 try(Exact loader=new Exact()){
  var source=loader.loadClass("com.blamejared.crafttweaker.api.zencode.IScriptLoadSource");
  var constants=loader.loadClass("com.blamejared.crafttweaker.api.CraftTweakerConstants");
  var info=loader.loadClass("ca.teamdman.zensummoning.common.summoning.SummoningInfo");
  var action=loader.loadClass("ca.teamdman.zensummoning.common.summoning.SummoningDirector$AddSummonInfoAction");
  var mk=action.getDeclaredConstructor(info);mk.setAccessible(true);
  var obj=mk.newInstance(new Object[]{null});
  var applies=action.getDeclaredMethod("shouldApplyOn",source);applies.setAccessible(true);
  Object server=constants.getField("RELOAD_LISTENER_SOURCE_ID").get(null);
  Object client=constants.getField("CLIENT_RECIPES_UPDATED_SOURCE_ID").get(null);
  var rl=loader.loadClass("net.minecraft.resources.ResourceLocation");
  Object[] ids={server,client,rl.getConstructor(String.class,String.class).newInstance("someothermod","reload_listener"),rl.getConstructor(String.class,String.class).newInstance("crafttweaker","unrelated_phase")};
  for(int i=0;i<ids.length;i++){
   Object id=ids[i];
   Object proxy=java.lang.reflect.Proxy.newProxyInstance(loader,new Class[]{source},(self,m,args)->{
    if(m.getName().equals("id")) return id;
    throw new AssertionError("unexpected invocation "+m);
   });
   boolean pass=(boolean)applies.invoke(obj,proxy);
   if(pass!=(i<2)) throw new AssertionError(id.toString());
   System.out.println("ZEN_ACTUAL_SCRIPT_PHASE "+id+" "+pass);
  }
 }
}
try { if(ok && outputs.size()==25) probeScriptPhase(); } catch(Throwable e){ e.printStackTrace(); System.out.println("ZEN_SCRIPT_SCOPE_FAILED "+e); }
/exit
'''
p=subprocess.run([jdk+'/bin/jshell','-J-Xmx450m','--execution','local','-'],input=J.encode(),capture_output=True,timeout=110)
for l in (p.stdout+p.stderr).decode(errors='replace').splitlines():
 if not l.startswith('CLASS '):print(l,flush=True)
assert p.stdout.count(b'ZEN_ACTUAL_SCRIPT_PHASE ')==4 and b'ZEN_SCRIPT_SCOPE_FAILED' not in p.stdout
