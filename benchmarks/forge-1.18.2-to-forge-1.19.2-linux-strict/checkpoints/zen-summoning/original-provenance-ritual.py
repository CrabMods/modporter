import io,zipfile,hashlib,urllib.request,concurrent.futures,json,subprocess,os
def grab(pair):
 u,h=pair
 b=urllib.request.urlopen(u,timeout=25).read()
 assert hashlib.sha256(b).hexdigest()==h
 return zipfile.ZipFile(io.BytesIO(b))
with concurrent.futures.ThreadPoolExecutor() as ex:
 source, release=ex.map(grab,[
 ('https://codeload.github.com/TeamDman/ZenSummoning/zip/b52bd3a6e3f96a26b800a5ca83a6e84fe7e88d30','80f4fa85508e5808869429ab32a88fc59aa5918fbdd80932f78951dd0b3b41ff'),
 ('https://mediafilez.forgecdn.net/files/3855/514/ZenSummoning-1.18.2-1.3.8.jar','a9b8d7052c714b3f0dcd80388f3f47ec79688fe94eb29b641faf2e82547fd85f')])
def source_path(suffix):
 a=[n for n in source.namelist() if n.endswith('/'+suffix)]
 assert len(a)==1
 return a[0]
rs={n.split('/resources/',1)[1]:n for n in source.namelist() if '/resources/' in n and not n.endswith('/') and n.split('/resources/',1)[1].startswith(('assets/','data/'))}
target={n for n in release.namelist() if n.startswith(('assets/','data/')) and not n.endswith('/')}
assert target==set(rs)
for n in sorted(target):
 old,new=release.read(n),source.read(rs[n])
 if old==new: print('BYTES',n,flush=True)
 else:
  a,b=json.loads(old),json.loads(new)
  assert a==b,n
  print('JSON_EQUIVALENT',n,flush=True)
srcs=[n.split('/src/main/java/',1)[1][:-5]+'.class' for n in source.namelist() if n.endswith('.java') and '/src/main/java/' in n]
assert len(srcs)==19 and all(p in release.namelist() for p in srcs)
assert sum(n.endswith('.class') for n in release.namelist())==25
tile=source.read(source_path('TileAltar.java')).decode(); assert 'TIME_TO_SPAWN   = 5 * 20' in tile
for k in ['tile.summonCountdown--;','if (tile.summonCountdown > 0) return;','tile.summonFinish();','compound.putInt("summonCountdown", summonCountdown);','nbt.getInt("summonCountdown")']:
 assert tile.count(k)==1,k
director=source.read(source_path('SummoningDirector.java')).decode()
for k in ['CraftTweakerConstants.RELOAD_LISTENER_SOURCE_ID','CraftTweakerConstants.CLIENT_RECIPES_UPDATED_SOURCE_ID','summonings.add(INFO);','summonings.remove(INFO);']:
 assert director.count(k)==1,k
bag=source.read(source_path('WeightedRandomBag.java')).decode()
assert bag.startswith('package ca.teamdman.zensummoning.util;')
js=bag[bag.index('\n')+1:]+'''
void req(boolean b){ if(!b) throw new AssertionError(); }
void prove() throws Exception {
 var field = WeightedRandomBag.class.getDeclaredField("rand");
 field.setAccessible(true);
 int n=0;
 var b=new WeightedRandomBag<String>();
 req(b.isEmpty() && b.getRandom()==null && b.size()==0);
 b.addEntry("a",1.0); b.addEntry("b",3.0); b.addEntry("c",4.0);
 req(b.getList().equals(java.util.List.of("a","b","c")));
 for(int seed=0;seed<32;seed++){
  var r=new java.util.Random(seed);
  field.set(b,new java.util.Random(seed));
  for(int j=0;j<128;j++){
   double x=r.nextDouble()*8;
   req(b.getRandom().equals(x<=1?"a":x<=4?"b":"c"));
   n++;
  }
  var found=new java.util.ArrayList<String>();
  for(String x:b)found.add(x);
  req(found.size()==3 && new java.util.HashSet<>(found).equals(java.util.Set.of("a","b","c")));
 }
 System.out.println("ZEN_ORIGINAL_WEIGHTED_ALGORITHM="+n+";PERMUTATIONS=32");
}
prove();
/exit
'''
jdk=os.path.abspath(os.environ['FORGE1192_SDK_ROOT'])+'/official/jdk-17.0.19+10'
p=subprocess.run([jdk+'/bin/jshell','-J-Xmx192m','--execution','local','-'],input=js.encode(),capture_output=True,timeout=80)
assert b'ZEN_ORIGINAL_WEIGHTED_ALGORITHM=4096;PERMUTATIONS=32' in p.stdout,(p.stdout,p.stderr)
print('AUTHORED_JAVA=19;PUBLISHER_CLASSES=25;RELEASE_RESOURCES=7')
print(p.stdout.decode(),end='')
