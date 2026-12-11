import urllib.request,hashlib,json,zipfile,io,re,subprocess,sys,os
from pathlib import Path
if len(sys.argv)!=4:
 raise SystemExit("usage: derive_publisher_coordinate_closure.py NEW_OUTPUT_DIR JDK17_HOME PINNED_FART_JAR")
out=Path(sys.argv[1]).resolve()
out.mkdir()
jdk=Path(sys.argv[2]).resolve()
tool=Path(sys.argv[3]).resolve(strict=True)
assert os.statvfs(out).f_bavail*os.statvfs(out).f_frsize>=420000
official='https://piston-meta.mojang.com/mc/game/version_manifest_v2.json'
def get(url,limit):
 with urllib.request.urlopen(url,timeout=28) as response:
  b=response.read(limit+1)
 assert len(b)<=limit
 return b
def sha1(b):return hashlib.sha1(b).hexdigest()
def sha(b):return hashlib.sha256(b).hexdigest()
manifest=json.loads(get(official,500000))
v=next(x for x in manifest['versions'] if x['id']=='1.20.1')
metadata=get(v['url'],400000);assert sha1(metadata)==v['sha1']
info=json.loads(metadata)
data={}
for kind,pinned in [('client','0c3ec587af28e5a785c0b4a7b8a30f9a8f78f838'),('client_mappings','6c48521eed01fe2e8ecdadbd5ae348415f3c47da')]:
 x=info['downloads'][kind];b=get(x['url'],x['size'])
 assert len(b)==x['size'] and sha1(b)==x['sha1']==pinned
 data[kind]=b
mapping={m[2]:m[1] for line in data['client_mappings'].decode().splitlines() if (m:=re.fullmatch(r'(\S+) -> (\S+):',line))}
wanted={'net.minecraft.core.registries.Registries','net.minecraft.resources.ResourceKey','net.minecraft.resources.ResourceLocation',
 'net.minecraft.core.Registry','net.minecraft.core.RegistryAccess','net.minecraft.core.BlockPos','net.minecraft.core.Vec3i','net.minecraft.core.Position','net.minecraft.world.phys.Vec3','net.minecraft.core.Direction','net.minecraft.world.phys.AABB','net.minecraft.core.Holder','net.minecraft.core.HolderGetter','net.minecraft.core.HolderLookup',
 'net.minecraft.core.IdMap','net.minecraft.core.RecipeAddress','net.minecraft.core.WritableRegistry','net.minecraft.world.level.Level','net.minecraft.world.level.dimension.LevelStem','net.minecraft.world.level.LevelAccessor',
 'net.minecraft.world.level.LevelReader','net.minecraft.world.level.BlockGetter','net.minecraft.world.level.LevelHeightAccessor',
 'net.minecraft.world.level.EntityGetter','net.minecraft.world.level.CollisionGetter','net.minecraft.world.level.CommonLevelAccessor','net.minecraft.world.level.SignalGetter',
 'net.minecraft.world.level.BlockAndTintGetter','net.minecraft.world.level.LevelSimulatedRW','net.minecraft.world.level.LevelWriter','net.minecraft.world.level.Material','net.minecraft.world.level.LevelSimulatedReader','net.minecraft.world.level.LevelTimeAccess','net.minecraft.world.level.biome.BiomeManager',
 'net.minecraft.world.level.biome.Biome','net.minecraft.world.level.dimension.DimensionType','net.minecraft.world.level.chunk.ChunkGenerator','net.minecraft.ResourceLocationException','net.minecraft.util.ExtraCodecs','net.minecraft.util.StringRepresentable'}
obs=out/'official-subset-obfuscated.jar'
originals={}
with zipfile.ZipFile(io.BytesIO(data['client'])) as z,zipfile.ZipFile(obs,'x',zipfile.ZIP_DEFLATED) as p:
 for name,native in sorted(mapping.items()):
  if native.split('$')[0] not in wanted:continue
  entry=name.replace('.','/')+'.class'
  if entry not in z.namelist():continue
  b=z.read(entry);p.writestr(entry,b);originals[native]=sha(b)
assert 'net.minecraft.core.registries.Registries' in originals and 'net.minecraft.resources.ResourceKey' in originals
assert obs.stat().st_size<240000,(obs.stat().st_size, len(originals))
assert hashlib.file_digest(tool.open('rb'),'sha256').hexdigest()=='c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679'
java=jdk/'bin/java'
driver=(Path(__file__).parent / '../forge1192-dimension-key/ActualPublisherNamedDeclarations.java').resolve(strict=True)
named=out/'modern-one-key-official-derived-named-closure.jar'
log=out/'actual-native-publisher-asm-declarations.raw.log'
with log.open('xb') as f:
 r=subprocess.run([str(java),'-Xmx275m','-XX:+UseSerialGC','-XX:ActiveProcessorCount=2','-cp',str(tool),
  '--source','17',str(driver),str(obs),str(named)],input=data['client_mappings'],stdout=f,stderr=subprocess.STDOUT,timeout=75)
assert r.returncode==0,(r.returncode,log)
with zipfile.ZipFile(named) as j:
 assert j.testzip() is None
 assert 'net/minecraft/core/registries/Registries.class' in j.namelist()
 assert 'net/minecraft/resources/ResourceKey.class' in j.namelist()
 actual={n:sha(j.read(n)) for n in j.namelist() if n.endswith('.class')}
 receipt={'semanticScope':'native publisher-derived thin vanilla compiler closure for scoped two BlockPos coordinate factories; not a full named SDK',
 'sourceMinecraftClientSha1':info['downloads']['client']['sha1'],'officialMappingSha1':info['downloads']['client_mappings']['sha1'],'upstreamManifestSha1':v['sha1'],
 'exactObfMembersSha256':originals,'namedMembersSha256':actual,'toolSha256':hashlib.file_digest(tool.open('rb'),'sha256').hexdigest(),
 'namedJarSha256':hashlib.file_digest(named.open('rb'),'sha256').hexdigest()}
(out/'native-subset-provenance.json').write_text(json.dumps(receipt,indent=2)+'\n')
assert all(x in actual for x in ['net/minecraft/core/BlockPos.class','net/minecraft/core/Position.class','net/minecraft/core/Vec3i.class','net/minecraft/world/level/dimension/LevelStem.class','net/minecraft/world/level/biome/Biome.class','net/minecraft/world/level/dimension/DimensionType.class','net/minecraft/world/level/chunk/ChunkGenerator.class'])
assert len(actual)==97 and receipt['namedJarSha256']=='72b7831c02dcb4b13beb4efdf7c91b2a086394d23291a3b4b6f1ec525a8e1345'
print('ACTUAL_OFFICIAL_ASM_BLOCKPOS_COORDINATE_CLOSURE',len(actual),named.stat().st_size,receipt['namedJarSha256'])

