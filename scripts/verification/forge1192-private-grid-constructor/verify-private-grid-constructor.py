import hashlib,json,os,shutil,subprocess,sys
from pathlib import Path
if len(sys.argv)<6:
 raise SystemExit('usage: verify-private-grid-constructor.py JAVA MODPORTER_CLASSPATH MODERN_TSV TARGET_TSV FRESH_OUTPUT [CASE ...]')
java,cp,modern,target,out=sys.argv[1:6]
modern,target,out=map(lambda x:Path(x).resolve(),(modern,target,out))
out.mkdir(mode=0o700)
BASE={'gradle.properties': 'minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n', 'build.gradle': 'plugins {\n    id \'net.minecraftforge.gradle\' version \'[6.0,6.2)\'\n}\nminecraft {\n    mappings channel: mapping_channel, version: mapping_version\n}\ndependencies {\n    minecraft "net.minecraftforge:forge:${minecraft_version}-${forge_version}"\n}\n', 'gradle/wrapper/gradle-wrapper.properties': 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.12-bin.zip\n'}
# No original author code or asset is used as the portable replay fixture.
RULE='forge1192-reviewed-private-grid-constructor'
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
 rel=Path('src/main/java/seed/GridMenu.java')
 for p,s in BASE.items():put(src/p,s)
 original='package seed;\nimport net.minecraft.world.inventory.AbstractContainerMenu;\nimport net.minecraft.world.inventory.CraftingContainer;\nimport net.minecraft.world.inventory.TransientCraftingContainer;\nimport net.minecraft.world.inventory.MenuType;\npublic abstract class GridMenu extends AbstractContainerMenu {\n    protected GridMenu(MenuType<?> type) {super(type, 1);}\n    private final CraftingContainer grid = new TransientCraftingContainer(this, 2, 2);\n    public int storage() {return grid.getWidth() * grid.getHeight();}\n}\n'
 if label=='field':
  original=original.replace('new TransientCraftingContainer(this, 2, 2)','new net.minecraft.world.inventory.TransientCraftingContainer(this, 2, 1)').replace('    public int storage()', '    private final CraftingContainer second = new net.minecraft.world.inventory.TransientCraftingContainer(this, 3, 3);\n    public int storage()')
 if label=='dynamic':original=original.replace('this, 2, 2','this, getWidth(), 2')
 if label=='public':original=original.replace('private final CraftingContainer','public final CraftingContainer')
 if label=='mutable':original=original.replace('private final CraftingContainer','private CraftingContainer')
 if label=='static-grid':original=original.replace('private final CraftingContainer','private static final CraftingContainer')
 if label=='quantity':original=original.replace('this, 2, 2','this, 0, 2')
 if label=='foreign-menu':original=original.replace('this, 2, 2','null, 2, 2')
 if label=='four-args':original=original.replace('this, 2, 2','this, 2, 2, net.minecraft.core.NonNullList.create()')
 if label=='escaped':original=original.replace('private final CraftingContainer grid', 'private final TransientCraftingContainer grid')
 if label=='anonymous':original=original.replace('this, 2, 2);','this, 2, 2) {};')
 if label=='local-only':original=original.replace('    private final CraftingContainer grid = new TransientCraftingContainer(this, 2, 2);\n','').replace('return grid.getWidth()', 'CraftingContainer grid = new TransientCraftingContainer(this, 2, 2); return grid.getWidth()')
 if label=='nestmate':original=original.replace('    public int storage()', '    static class Other {Object expose(GridMenu m){return m.grid;}} public int storage()')
 if label=='identity':original=original.replace('public int storage()', 'public Class<?> inspect() {return grid.getClass();} public int storage()')
 if label=='alias':original=original.replace('public int storage()', 'public Object expose() {return grid;} public int storage()')
 if label=='setter':original=original.replace('public int storage()', 'public void set(net.minecraft.world.item.ItemStack value) {grid.setItem(0,value);} public int storage()')
 if label=='unicode':original=original.replace('class GridMenu',r'class GridMen\u0075')
 target_text=original.replace('import net.minecraft.world.inventory.TransientCraftingContainer;\n','').replace('new net.minecraft.world.inventory.TransientCraftingContainer(','new net.minecraft.world.inventory.CraftingContainer(').replace('new TransientCraftingContainer(','new net.minecraft.world.inventory.CraftingContainer(')
 if label=='drift':target_text=target_text.replace('this, 2, 2','this, 3, 2')
 put(src/rel,original); shutil.copytree(src,stage);put(stage/rel,target_text)
 if label=='other':
  x='package seed; class Other {net.minecraft.world.inventory.TransientCraftingContainer grid;}'
  u='src/main/java/seed/Other.java'
  put(src/u,x);put(stage/u,x)
 old=graph(src);staged=graph(stage)
 m=out/(label+'.tsv'); m.write_text('\n'.join(['profile\tPUBLISHER_1201_TO_FORGE_435_PRIVATE_GRID_CONSTRUCTOR',*['file\t'+v+'\t'+k for k,v in sorted(old.items())],
    'staged\t'+str(stage),'modern-classpath\t'+str(target if label=='sdk' else modern),'target-classpath\t'+str(target)])+'\n')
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
 neg={'sdk':'Wrong verified native private crafting-grid allocation SDK','dynamic':'positive integer dimensions',
       'public':'Only private final native CraftingContainer','mutable':'Only private final native CraftingContainer',
       'static-grid':'Only private final native CraftingContainer','quantity':'positive integer dimensions',
       'foreign-menu':'positive integer dimensions','four-args':'positive integer dimensions',
       'escaped':'type escapes a native allocation','anonymous':'positive integer dimensions','nestmate':'escapes the declaring menu source type','identity':'not a reviewed native method','alias':'must not escape',
       'local-only':'direct private field initializer','other':'Unselected transient crafting type',
       'unicode':'without Unicode escapes','drift':'scope bytes differ'}
 if label in neg:
  assert run.returncode==1 and neg[label].encode() in raw and not dest.exists(),(label,run.returncode,raw.decode())
 else:
  assert run.returncode==0 and report.exists(),(label,run.returncode,raw.decode())
  xs=list(walk(json.loads(report.read_bytes())))
  if label in ('port','field','setter'):
   assert (dest/rel).read_text()==target_text and 'forge_version=43.5.0' in (dest/'gradle.properties').read_text(),label
  else:assert not dest.exists()
  assert bool(xs)==(label!='default'),(label,xs)
 print(label,run.returncode,sha(raw),dest.exists(),flush=True)
cases=('port','field','setter','analyze','dry','dynamic','public','mutable','static-grid','quantity','foreign-menu','four-args','escaped','anonymous','nestmate','identity','alias','local-only','other','unicode','drift','sdk','default')
selected=sys.argv[6:] or cases
assert len(set(selected))==len(selected) and set(selected)<=set(cases)
for label in selected:one(label)
