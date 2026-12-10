import os,re,glob,io,zipfile,hashlib,urllib.request,concurrent.futures,base64,subprocess,sys
root=os.path.abspath(os.environ['FORGE1192_SDK_ROOT'])
jdk=root+'/official/jdk-17.0.19+10'
def load(q):
 k,u,h=q
 b=urllib.request.urlopen(u,timeout=25).read(25_000_001)
 assert len(b)<25_000_001 and hashlib.sha256(b).hexdigest()==h,(k,len(b),hashlib.sha256(b).hexdigest())
 return k,zipfile.ZipFile(io.BytesIO(b))
pins=[('source','https://codeload.github.com/Partonetrain/managear/zip/ea7b1ffa1fe9c2c0f385d69b3aa29110452e8cb5','1d426d567b136df6e55415b078ce00457cc028c3b71df5e927f615a2dccb8ee8'),('botania','https://cdn.modrinth.com/data/pfjLUfGv/versions/aTGY8zMJ/Botania-1.19.2-440.2-FORGE.jar','1319174ffff5087db8370289a383208c95f1171362dffbb9bdc4ba3b91a9fda8'),('silentgear','https://cdn.modrinth.com/data/73mSSnCf/versions/4T9KJGkB/silent-gear-1.19.2-3.2.6.jar','7e78097245befff184412256721a918563e35c8ea85d4d3d834fd909d54615a1')]
with concurrent.futures.ThreadPoolExecutor() as e: z=dict(e.map(load,pins))
ss={}
for n in z['source'].namelist():
 if '/src/main/java/' not in n or not n.endswith('.java'): continue
 s=z['source'].read(n).decode()
 name=n.split('/src/main/java/',1)[1][:-5].replace('/','.')
 if name.endswith('.ManaBurstTrait'):
  repl={'EntityManaBurst':'ManaBurstEntity','ModSounds':'BotaniaSounds','ModItems':'BotaniaItems','ItemTerraSword':'TerraBladeItem'}
  for old,new in repl.items():
   assert old in s
   s=s.replace(old,new)
  s=re.sub(r'import vazkii\.botania\.common\.item\.equipment\.(armor\.elementium\.ItemElementiumBoots|tool\.elementium\.ItemElementiumAxe);\r?\n','',s)
 ss[name]=s
 print('SOURCE',name,hashlib.sha256(s.encode()).hexdigest())
assert len(ss)==3
prefix=['vazkii.botania.common.entity.ManaBurstEntity','vazkii.botania.common.handler.BotaniaSounds','vazkii.botania.common.item.BotaniaItems','vazkii.botania.common.item.equipment.tool.terrasteel.TerraBladeItem','vazkii.botania.api.mana.ManaItemHandler','net.silentchaos512.gear.api.GearApi','net.silentchaos512.gear.gear.trait.SimpleTrait','net.silentchaos512.gear.api.traits.']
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
with open(mc[0],'rb') as f: actual=hashlib.file_digest(f,'sha256').hexdigest()
assert actual=='7a0f1e5fd0ae189c8c725091f7341cc0c954a5667fe2f8a46b81cb9857bf5c53'
print('MAPPED',actual)
cp=mc+glob.glob(root+'/forge1192-auth-maven/**/*.jar',recursive=True)+glob.glob(root+'/forge1192-gradle-home/caches/modules-2/files-2.1/com.google.guava/guava/31.1-jre/**/*.jar',recursive=True)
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
J+='for(var e:outputs.entrySet())if(e.getValue().out!=null)System.out.println("CLASS "+e.getKey()+" "+HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(e.getValue().out.toByteArray())));\n/exit\n'
p=subprocess.run([jdk+'/bin/jshell','-J-Xmx400m','--execution','local','-'],input=J.encode(),capture_output=True,timeout=100)
out=p.stdout+p.stderr
print(out.decode(errors='replace'));print('RESULT_SHA',hashlib.sha256(out).hexdigest())
sys.exit(0 if b'COMPILE=true' in out and b'OUT=3' in out else 1)
