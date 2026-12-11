import hashlib,json,os,shutil,subprocess,sys
from pathlib import Path
if len(sys.argv)!=6:
 raise SystemExit('usage: verify-owned-craft-snapshot.py JAVA MODPORTER_CLASSPATH MODERN_TSV TARGET_TSV FRESH_OUTPUT')
java,cp,modern,target,out=sys.argv[1:]
modern,target,out=map(lambda x:Path(x).resolve(),(modern,target,out))
out.mkdir(mode=0o700)
BASE={'gradle.properties': 'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n', 'build.gradle': 'plugins {\n    id \'net.minecraftforge.gradle\' version \'[6.0,6.2)\'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"\n}\n', 'gradle/wrapper/gradle-wrapper.properties': 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
# No original author code or asset is used as the portable replay fixture.
R='net.minecraft.core.Registry'; B='net.minecraft.core.registries.BuiltInRegistries'
RULE='forge1192-reviewed-owned-craft-snapshot'
def sha(data):return hashlib.sha256(data).hexdigest()
def graph(p):return {x.relative_to(p).as_posix():sha(x.read_bytes()) for x in p.rglob('*') if x.is_file()}
def walk(x):
 if isinstance(x,dict):
  if x.get('ruleId')==RULE: yield x
  for v in x.values():yield from walk(v)
 if isinstance(x,list):
  for v in x:yield from walk(v)
def put(p,data):
 p.parent.mkdir(parents=True,exist_ok=True);p.write_text(data)
def one(label):
 src=out/(label+'-source'); stage=out/(label+'-staged'); dest=out/(label+'-port')
 rel=Path('src/main/java/seed/SnapshotMenu.java')
 for p,s in BASE.items():put(src/p,s.replace(r'${','${'))
 original='package seed;\nimport net.minecraft.world.inventory.*;\npublic abstract class SnapshotMenu extends AbstractContainerMenu {\n    protected SnapshotMenu(MenuType<?> type) {super(type,1);}\n    private final CraftingContainer slots=new net.minecraft.world.inventory.TransientCraftingContainer(this,2,3);\n    int occupied() {\n        return this.slots.getItems().stream().filter(x -> !x.isEmpty()).toList().size();\n    }\n}\n'

 foreign='net.minecraft.world.inventory.TransientCraftingContainer'
 if label=='import':original=original.replace('import net.minecraft.world.inventory.*;','import net.minecraft.world.inventory.*;\nimport '+foreign+';').replace('new '+foreign,'new TransientCraftingContainer')
 if label=='foreign':original=original.replace('this.slots.getItems()','other.getItems()')
 if label=='field':original=original.replace('private final CraftingContainer','private CraftingContainer')
 if label=='intervening':original=original.replace('!x.isEmpty()','predicate(x)')
 if label=='unicode':original=original.replace('int occupied',r'int occupi\u0065d')
 if label=='jdkshadow':
  original=original.replace('    int occupied','    static class java {static class util {static class List extends seed.JdkAliases.ListAlias {} static class stream {static class IntStream extends seed.JdkAliases.IntAlias {}}}}\n    int occupied')
 ctor='TransientCraftingContainer' if label=='import' else foreign
 target_text=original.replace("import "+foreign+";","").replace('new '+ctor,'new net.minecraft.world.inventory.CraftingContainer')
 target_call="java.util.List.copyOf(java.util.stream.IntStream.range(0, this.slots.getContainerSize()).mapToObj($modporter$craftIndex -> this.slots.getItem($modporter$craftIndex)).toList())"
 target_text=target_text.replace('this.slots.getItems()',target_call)
 if label=='drift':target_text=target_text.replace('.range(0,','.range(1,')
 put(src/rel,original); shutil.copytree(src,stage);put(stage/rel,target_text)
 if label=='jdkshadow':
  p='src/main/java/seed/JdkAliases.java'
  aliases='package seed; import java.util.List; import java.util.Collection; import java.util.stream.IntStream; public class JdkAliases { public static class ListAlias {public static <T> List<T> copyOf(Collection<T> args){return List.of();}} public static class IntAlias {public static IntStream range(int first,int last){return IntStream.range(first,last);}} }'
  put(src/p,aliases);put(stage/p,aliases)
 if label=='shadow':
  bl='package net.minecraft.world.inventory; public class TransientCraftingContainer implements CraftingContainer {public TransientCraftingContainer(AbstractContainerMenu c,int w,int h){} public net.minecraft.world.item.ItemStack getItem(int n){return null;} public net.minecraft.world.item.ItemStack removeItem(int a,int b){return null;} public net.minecraft.world.item.ItemStack removeItemNoUpdate(int a){return null;} public void setItem(int i,net.minecraft.world.item.ItemStack s){} public boolean isEmpty(){return true;} public void clearContent(){} public void setChanged(){} public boolean stillValid(net.minecraft.world.entity.player.Player p){return true;} public int getContainerSize(){return 0;} public int getWidth(){return 0;} public int getHeight(){return 0;} public java.util.List<net.minecraft.world.item.ItemStack> getItems(){return java.util.List.of();} public void fillStackedContents(net.minecraft.world.entity.player.StackedContents c){} }'
  u='src/main/java/net/minecraft/world/inventory/TransientCraftingContainer.java'
  put(src/u,bl);put(stage/u,bl)
 old=graph(src);staged=graph(stage)
 m=out/(label+'.tsv'); m.write_text('\n'.join(['profile\tPUBLISHER_1201_TO_FORGE_435_OWNED_CRAFT_SNAPSHOT',*['file\t'+v+'\t'+k for k,v in sorted(old.items())],
    'staged\t'+str(stage),'modern-classpath\t'+str(modern),'target-classpath\t'+str(target)])+'\n')
 report=out/(label+'.json')
 mode='analyze' if label in ('analyze','default') else 'port'
 command=[java,'-XX:+PerfDisableSharedMem','-Djava.io.tmpdir='+str(out),'-Xmx450m','-cp',cp,'com.modporter.cli.MainKt',mode,
   '--src',str(src),'--from','forge@1.20.1','--to','forge@1.19.2','--experimental','--rule-report',str(report)]
 if mode=='port':command+=['--out',str(dest),'--offline','--no-resolve-deps']
 if label!='default':command+=['--route-rule-inputs',str(m)]
 if label=='dry':command+=['--dry-run']
 run=subprocess.run(command,capture_output=True,timeout=135)
 raw=run.stdout+run.stderr;(out/(label+'.raw')).write_bytes(raw)
 assert graph(src)==old and graph(stage)==staged,(label,'inputs mutated')
 neg={'foreign':'Expected one owned crafting constructor and closed shallow snapshot','shadow':'unproved binary source member','jdkshadow':'Unproved JDK copyOf/IntStream snapshot owner','intervening':'Expected one owned crafting constructor and closed shallow snapshot','field':'Expected one owned crafting constructor and closed shallow snapshot','unicode':'without Unicode escapes','drift':'scope bytes differ'}
 if label in neg:
  assert run.returncode==1 and neg[label].encode() in raw and not dest.exists(),(label,run.returncode,raw.decode())
 else:
  assert run.returncode==0 and report.exists(),(label,run.returncode,raw.decode())
  xs=list(walk(json.loads(report.read_bytes())))
  if label in ('port','import'):
   assert (dest/rel).read_text()==target_text and 'forge_version=43.5.0' in (dest/'gradle.properties').read_text(),label
  else:assert not dest.exists()
  assert bool(xs)==(label!='default'),(label,xs)
 print(label,run.returncode,sha(raw),dest.exists(),flush=True)
for label in ('port','import','analyze','dry','foreign','shadow','jdkshadow','intervening','field','unicode','drift','default'):one(label)
