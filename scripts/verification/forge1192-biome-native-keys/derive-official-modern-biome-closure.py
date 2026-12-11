#!/usr/bin/env python3
"""Generate deterministic server-only compile SDKs from actual installed official runtime.
These new named SDKs do not reproduce, replace, or claim existing backend artifact pins."""
import hashlib,json,os,re,shutil,subprocess,sys,zipfile
from pathlib import Path
if len(sys.argv)!=7 or sys.argv[-1] not in ('original','target','climate','audio','dye','criterion','constant-bonemeal','entity-ground-accessor','armor-slot-accessor','player-dimension-criterion','structure-command-reference','chunk-inaccessible','loot-any-of-terms','enum-codec-default','entity-type-json','pack-version','map-color-copy','entity-type-tag','structure-tag'):
 raise SystemExit("usage: derive-official-modern-biome-closure.py FRESH_OUTPUT STOCK_INSTALL JDK17_BIN FART_JAR SRGUTILS_JAR original|target|climate|audio|dye|criterion|constant-bonemeal|entity-ground-accessor|armor-slot-accessor|player-dimension-criterion|structure-command-reference|chunk-inaccessible|loot-any-of-terms|enum-codec-default|entity-type-json|pack-version|map-color-copy|entity-type-tag|structure-tag")
r=Path(sys.argv[1]).absolute()
installed,bin_dir,fart,util=[Path(x).resolve(strict=True) for x in sys.argv[2:6]]
player_dimension=sys.argv[-1]=='player-dimension-criterion'
armor_slot=sys.argv[-1]=='armor-slot-accessor'
entity_ground=sys.argv[-1]=='entity-ground-accessor'
structure_tag=sys.argv[-1]=='structure-tag'
entity_type_tag=sys.argv[-1]=='entity-type-tag' or structure_tag or entity_ground or armor_slot
map_color_copy=sys.argv[-1]=='map-color-copy' or entity_type_tag
pack_version=sys.argv[-1]=='pack-version' or map_color_copy
entity_type_json=sys.argv[-1]=='entity-type-json'
enum_codec_default=sys.argv[-1]=='enum-codec-default'
loot_any_of_terms=sys.argv[-1]=='loot-any-of-terms'
chunk_inaccessible=sys.argv[-1]=='chunk-inaccessible'
constant_bonemeal=sys.argv[-1]=='constant-bonemeal'
structure_command_reference=sys.argv[-1]=='structure-command-reference' or constant_bonemeal
criterion=sys.argv[-1]=='criterion' or player_dimension or pack_version or entity_type_json or enum_codec_default or loot_any_of_terms or chunk_inaccessible or structure_command_reference
dye=sys.argv[-1]=='dye' or criterion
audio=sys.argv[-1]=='audio' or dye
climate=sys.argv[-1]=='climate' or audio
original=sys.argv[-1] in ('original','climate','audio','dye','criterion','constant-bonemeal','entity-ground-accessor','armor-slot-accessor','player-dimension-criterion','structure-command-reference','chunk-inaccessible','loot-any-of-terms','enum-codec-default','entity-type-json','pack-version','map-color-copy','entity-type-tag','structure-tag')
assert r.resolve()==r and r.parent.is_dir() and not r.exists()
assert shutil.disk_usage(r.parent).free>=12_000_000
j=bin_dir/'java'
libs=installed/'libraries'
v,mcp=('1.20.1-47.3.0','1.20.1-20230612.114412') if original else ('1.19.2-43.5.0','1.19.2-20220805.130853')
game=libs/'net/minecraft/server'/mcp
forge=libs/'net/minecraftforge/forge'/v
tsrg=libs/'de/oceanlabs/mcp/mcp_config'/mcp/f'mcp_config-{mcp}-mappings-merged.txt'
moj=game/f'server-{mcp}-mappings.txt'
patch=forge/f'forge-{v}-server.jar'
universal=forge/f'forge-{v}-universal.jar'
srg=game/f'server-{mcp}-srg.jar'
args=forge/'unix_args.txt'
def sha(p):
 with p.open('rb') as x:return hashlib.file_digest(x,'sha256').hexdigest()
def bsha(x):return hashlib.sha256(x).hexdigest()
cans={
 'patch':(patch,('729f188c185e1915b4f70c80676ebdd9b4f24c5de6acc2dede21dd0136cbc287' if original else '6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2')),
 'universal':(universal,('a3c07e6b33fe8a4b42fdb4841a37e3ffda62797366c7050c481d799d6d35831c' if original else 'a414bf748159d4793cfc7f4bc7f7f1458024f65ca84236dc9e7d43a289251f75')),
 'srg':(srg,('cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2' if original else '18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a')),
 'merged':(tsrg,('ea4366a7c3ddf9e1857a3edb1d81887d44efd7c5c0c3d1e321fc85feead857f4' if original else '0f118fa240b8e17d7f7756a8d4faad3d8f547133ac115e2d730db770b65df684')),
 'official':(moj,('dca153d20defb32cfac3f069c3bf77b3e13c30ae63847637479d3137e099bb72' if original else 'e3e93dac4d886924ff3b81ce5d210925b9e4112776fdef4d0e6d5fefb062a879')),
 'fart':(fart,'c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679'),
 'srgutil':(util,'f10b366cdc4df20de8a50511f49fded5ea0fe8f7a476ff984a12f65a1602533e')}
for key,(p,h2) in cans.items():assert p.is_file() and sha(p)==h2,key
assert sha(args)==('8bf4398328de5707a6bfb5ea84d286cc20bf72884b19b83f351495f1e7cd654a' if original else '6eba42de11a8eb4050c8c2997f0f870d6a7491e7fd0b165f0ec5017902b49853')
r.mkdir(mode=0o700)
indexed={}; collision=[]; jvm=[j,'-Xmx420m','-XX:+UseSerialGC','-XX:ActiveProcessorCount=2']
def zipclasses(z):
 a=[n for n in z.namelist() if n.endswith('.class') and n!='module-info.class' and not n.startswith('META-INF/versions/')]
 assert len(a)==len(set(a))
 return sorted(a)
def writezip(z,n,b):
 i=zipfile.ZipInfo(n,(1980,1,1,0,0,0));i.compress_type=zipfile.ZIP_DEFLATED
 z.writestr(i,b)
def run(name,*argv):
 with (r/(name+'.raw')).open('xb') as f:
  subprocess.run(list(map(str,argv)),cwd=r,stdout=f,stderr=subprocess.STDOUT,check=True,timeout=300)
roots=[
'net/minecraft/core/Registry','net/minecraft/core/HolderOwner','net/minecraft/core/HolderLookup',
'net/minecraft/core/IdMap',
'net/minecraft/resources/ResourceKey','net/minecraft/resources/ResourceLocation',
'net/minecraft/tags/TagKey','net/minecraft/world/level/block/Block',
'net/minecraft/world/level/block/state/BlockBehaviour','net/minecraft/world/level/biome/Biome',
'net/minecraft/world/flag/FeatureElement','net/minecraft/world/level/ItemLike',
'net/minecraft/core/Holder','net/minecraft/core/HolderSet',
'net/minecraft/util/RandomSource','net/minecraft/network/chat/Component','net/minecraft/network/chat/FormattedText',
'net/minecraft/core/registries/Registries',
'net/minecraft/world/level/chunk/ChunkGenerator',
'net/minecraftforge/registries/DeferredRegister','net/minecraftforge/registries/IForgeRegistry',
'net/minecraftforge/registries/RegistryObject','net/minecraftforge/registries/RegisterEvent',
'net/minecraftforge/registries/RegistryBuilder',
'net/minecraft/world/item/Item','net/minecraftforge/common/extensions/IForgeItem',
'net/minecraft/core/RegistrySetBuilder','net/minecraft/core/RegistryAccess','net/minecraft/core/HolderGetter',
'net/minecraft/core/registries/BuiltInRegistries','net/minecraft/data/registries/VanillaRegistries',
'net/minecraft/data/worldgen/BootstapContext','net/minecraft/world/level/levelgen/feature/ConfiguredFeature',
'net/minecraft/world/level/levelgen/feature/Feature','net/minecraft/world/level/levelgen/feature/configurations/FeatureConfiguration',
'net/minecraft/world/level/levelgen/feature/configurations/NoneFeatureConfiguration',
'net/minecraft/world/level/levelgen/placement/PlacedFeature','net/minecraft/world/level/levelgen/placement/PlacementModifier',
'net/minecraftforge/common/data/DatapackBuiltinEntriesProvider','net/minecraft/data/registries/RegistriesDatapackGenerator',
'net/minecraft/world/level/levelgen/placement/CountPlacement','net/minecraft/world/level/levelgen/placement/RepeatingPlacement','net/minecraft/util/valueproviders/IntProvider','net/minecraft/data/DataGenerator','net/minecraft/data/DataProvider','net/minecraft/data/PackOutput','net/minecraft/resources/RegistryOps']
if climate:
 roots += ['net/minecraft/world/level/biome/BiomeSpecialEffects','net/minecraft/world/level/biome/MobSpawnSettings',
           'net/minecraft/core/BlockPos','net/minecraft/core/Vec3i','net/minecraft/world/level/biome/BiomeGenerationSettings',
           'net/minecraft/world/level/LevelReader','net/minecraft/world/level/LightLayer']
roots += ['net/minecraft/data/tags/TagsProvider','net/minecraft/data/tags/IntrinsicHolderTagsProvider',
'net/minecraft/data/tags/BlockTagsProvider','net/minecraft/data/tags/ItemTagsProvider','net/minecraft/data/tags/BiomeTagsProvider',
'net/minecraftforge/common/data/ExistingFileHelper','net/minecraft/data/CachedOutput','net/minecraft/data/PackOutput',
'net/minecraft/world/item/enchantment/Enchantment','net/minecraft/world/level/block/entity/BlockEntityType',
'net/minecraft/world/item/enchantment/Enchantments','net/minecraft/core/DefaultedRegistry','net/minecraft/tags/TagBuilder',
'net/minecraft/world/level/block/entity/BlockEntity','net/minecraft/tags/TagEntry','net/minecraft/tags/TagFile']
roots += ['net/minecraft/data/loot/LootTableProvider','net/minecraft/world/level/block/BedBlock','net/minecraft/world/level/block/state/properties/BedPart','net/minecraft/world/level/block/Blocks','net/minecraft/world/level/storage/loot/LootDataType','net/minecraft/data/loot/BlockLootSubProvider',
 'net/minecraft/data/loot/LootTableSubProvider','net/minecraft/world/flag/FeatureFlagSet',
 'net/minecraft/world/flag/FeatureFlags','net/minecraft/world/flag/FeatureFlagRegistry',
 'net/minecraft/world/level/storage/loot/LootTable','net/minecraft/world/level/storage/loot/LootPool',
 'net/minecraft/world/level/storage/loot/ValidationContext','net/minecraft/world/level/storage/loot/parameters/LootContextParamSet',
 'net/minecraft/world/level/storage/loot/parameters/LootContextParamSets','net/minecraft/world/level/storage/loot/predicates/ExplosionCondition',
 'net/minecraft/world/level/storage/loot/functions/ApplyExplosionDecay','net/minecraft/world/level/storage/loot/functions/FunctionUserBuilder',
 'net/minecraft/world/level/storage/loot/predicates/ConditionUserBuilder','net/minecraft/world/level/block/SlabBlock',
 'net/minecraft/world/level/block/state/properties/SlabType','net/minecraft/world/level/storage/loot/functions/SetItemCountFunction',
 'net/minecraft/world/level/storage/loot/providers/number/ConstantValue','net/minecraft/world/level/storage/loot/entries/LootItem']
roots += ['net/minecraft/world/RandomSequence','net/minecraft/world/RandomSequences',
'net/minecraft/world/level/levelgen/RandomSupport','net/minecraft/world/level/levelgen/XoroshiroRandomSource',
'net/minecraft/world/level/levelgen/Xoroshiro128PlusPlus','net/minecraft/world/level/levelgen/BitRandomSource',
'net/minecraft/world/level/storage/loot/LootContext','net/minecraft/world/level/storage/loot/LootParams',
'net/minecraft/nbt/CompoundTag','net/minecraft/nbt/NbtOps','net/minecraft/world/level/saveddata/SavedData',
'net/minecraft/world/level/storage/DimensionDataStorage']
roots += ['net/minecraft/server/MinecraftServer','net/minecraft/server/level/ServerLevel','net/minecraft/world/level/Level','net/minecraft/nbt/NbtIo','net/minecraft/nbt/Tag','net/minecraft/world/level/storage/LevelResource','net/minecraft/server/players/PlayerList']
roots += ['net/minecraft/world/level/storage/loot/Deserializers']
roots += ['net/minecraft/core/HolderGetter','net/minecraft/core/HolderLookup','net/minecraft/core/Holder','net/minecraft/core/HolderSet','net/minecraft/data/registries/VanillaRegistries','net/minecraft/world/level/biome/BiomeGenerationSettings','net/minecraft/world/level/levelgen/GenerationStep','net/minecraft/data/worldgen/Carvers','net/minecraft/world/level/levelgen/carver/ConfiguredWorldCarver','net/minecraft/data/worldgen/placement/MiscOverworldPlacements','net/minecraft/world/level/biome/Biome','net/minecraft/resources/RegistryOps','net/minecraft/core/registries/BuiltInRegistries']
if not climate:
 roots += ['net/minecraft/world/level/levelgen/carver/CarverConfiguration','net/minecraft/world/level/levelgen/carver/WorldCarver','net/minecraft/world/level/levelgen/carver/CaveCarverConfiguration','net/minecraft/world/level/levelgen/carver/CanyonCarverConfiguration','net/minecraft/world/level/levelgen/carver/CarverDebugSettings']
if audio:
 roots += ['net/minecraft/sounds/Music','net/minecraft/sounds/Musics','net/minecraft/sounds/SoundEvent',
           'net/minecraft/sounds/SoundEvents','net/minecraft/world/level/biome/AmbientMoodSettings',
           'net/minecraftforge/registries/RegistryObject','net/minecraftforge/registries/ForgeRegistries']
if dye:
 roots += ['net/minecraft/world/item/DyeColor','net/minecraft/world/level/material/MapColor','net/minecraft/util/ByIdMap',
           'net/minecraft/util/StringRepresentable','net/minecraft/util/FastColor','net/minecraft/util/Mth']
if criterion:
 roots += ['net/minecraft/advancements/critereon/ContextAwarePredicate','net/minecraft/advancements/critereon/EntityPredicate',
  'net/minecraft/advancements/critereon/SerializationContext','net/minecraft/advancements/critereon/DeserializationContext',
  'net/minecraft/world/level/storage/loot/LootContext','net/minecraft/world/level/storage/loot/LootParams',
  'net/minecraft/world/level/storage/loot/predicates/LootItemCondition','net/minecraft/world/level/storage/loot/predicates/LootItemConditions',
  'net/minecraft/world/level/storage/loot/predicates/LootItemRandomChanceCondition']
 roots += ["net/minecraft/world/entity/EntityType"]
if pack_version:
 roots += ["net/minecraft/WorldVersion","net/minecraft/DetectedVersion",
           "net/minecraft/SharedConstants","net/minecraft/server/packs/PackType",
           "net/minecraft/world/level/storage/DataVersion"]
if map_color_copy:
 roots += ["net/minecraft/world/level/block/state/BlockBehaviour",
           "net/minecraft/world/level/block/Block","net/minecraft/world/level/block/Blocks",
           "net/minecraft/world/level/block/state/BlockState","net/minecraft/world/level/material/MapColor"]
if entity_type_tag:
 roots += ["net/minecraft/world/entity/Entity","net/minecraft/world/Nameable",
           "net/minecraft/world/level/entity/EntityAccess","net/minecraft/world/level/entity/EntityTypeTest",
           "net/minecraft/world/flag/FeatureElement","net/minecraft/commands/CommandSource",
           "net/minecraftforge/common/capabilities/CapabilityProvider","net/minecraftforge/common/capabilities/ICapabilityProvider",
           "net/minecraftforge/common/capabilities/ICapabilityProviderImpl","net/minecraftforge/common/extensions/IForgeEntity"]
if structure_tag:
 roots += ["net/minecraft/world/level/levelgen/structure/Structure","net/minecraft/world/level/levelgen/structure/StructureType"]
if entity_type_json:
 roots += ["net/minecraft/world/entity/animal/Cow","net/minecraft/world/entity/animal/Pig","net/minecraft/world/entity/animal/Animal","net/minecraft/world/entity/AgeableMob","net/minecraft/world/entity/PathfinderMob","net/minecraft/world/entity/Mob"]
if enum_codec_default:
 roots += ["net/minecraft/util/GsonHelper"]
if loot_any_of_terms:
 roots += ["net/minecraft/world/level/storage/loot/predicates/AnyOfCondition","net/minecraft/world/level/storage/loot/predicates/CompositeLootItemCondition","net/minecraft/world/level/storage/loot/predicates/LootItemBlockStatePropertyCondition","net/minecraft/advancements/critereon/StatePropertiesPredicate","net/minecraft/world/level/storage/loot/LootContextUser"]
if chunk_inaccessible:
 roots += [ "net/minecraft/server/level/FullChunkStatus","net/minecraft/world/level/chunk/LevelChunk","net/minecraft/world/level/chunk/ChunkAccess","net/minecraft/world/level/BlockGetter","net/minecraft/world/level/LevelHeightAccessor","net/minecraft/world/level/chunk/StructureAccess","net/minecraft/world/level/chunk/LightChunk","net/minecraft/world/level/biome/BiomeManager","net/minecraftforge/common/capabilities/ICapabilityProviderImpl","net/minecraftforge/common/capabilities/ICapabilityProvider","net/minecraftforge/common/capabilities/INBTSerializable","net/minecraftforge/common/capabilities/ICapabilitySerializable","net/minecraftforge/common/extensions/IForgeBlockGetter"]
if structure_command_reference:
 roots += ["net/minecraft/commands/arguments/ResourceKeyArgument","net/minecraft/commands/CommandSourceStack","net/minecraft/commands/SharedSuggestionProvider","net/minecraft/commands/CommandSource","net/minecraftforge/common/extensions/IForgeCommandSourceStack","net/minecraft/world/level/levelgen/structure/Structure","net/minecraft/world/level/levelgen/structure/StructureType","net/minecraftforge/event/server/ServerStartedEvent","net/minecraftforge/event/server/ServerLifecycleEvent","net/minecraftforge/registries/tags/IReverseTag"]
if constant_bonemeal:
 roots += ["net/minecraft/world/level/block/BonemealableBlock","net/minecraft/world/level/BlockGetter","net/minecraft/world/level/LevelReader",
           "net/minecraft/world/level/BlockAndTintGetter","net/minecraft/world/level/CollisionGetter","net/minecraft/world/level/SignalGetter",
           "net/minecraft/world/level/LevelHeightAccessor","net/minecraft/world/level/biome/BiomeManager","net/minecraft/world/level/block/state/BlockState",
           "net/minecraft/core/BlockPos","net/minecraft/core/Vec3i","net/minecraft/world/level/chunk/ChunkStatus","net/minecraft/world/level/chunk/ChunkAccess",
           "net/minecraft/world/level/LevelAccessor","net/minecraft/world/level/CommonLevelAccessor","net/minecraft/world/level/EntityGetter",
           "net/minecraft/world/level/LevelTimeAccess","net/minecraft/world/level/LevelSimulatedReader"]
if entity_ground:
 roots += ["net/minecraftforge/common/capabilities/ICapabilitySerializable",
           "net/minecraftforge/common/util/INBTSerializable","net/minecraft/world/phys/Vec3"]
if armor_slot:
 roots += ["net/minecraft/world/item/ArmorItem","net/minecraft/world/entity/EquipmentSlot",
           "net/minecraft/world/item/Equipable","net/minecraft/world/item/Vanishable","net/minecraft/world/item/ArmorMaterial",
           "net/minecraft/world/item/ArmorMaterials","net/minecraft/world/item/ItemStack",
           "net/minecraft/world/item/Items","net/minecraft/world/InteractionResultHolder",
           "net/minecraft/world/InteractionHand"]
if player_dimension:
 roots += ["net/minecraft/advancements/critereon/PlayerTrigger","net/minecraft/advancements/critereon/SimpleCriterionTrigger",
           "net/minecraft/advancements/critereon/AbstractCriterionTriggerInstance","net/minecraft/advancements/CriterionTriggerInstance",
           "net/minecraft/advancements/CriterionTrigger","net/minecraft/advancements/CriteriaTriggers",
           "net/minecraft/advancements/critereon/LocationPredicate","net/minecraft/advancements/critereon/MinMaxBounds"]
surface={r+'.class' for r in roots}
with zipfile.ZipFile(patch) as p,zipfile.ZipFile(universal) as u,zipfile.ZipFile(srg) as b:
 maps={name:set(zipclasses(z)) for name,z in [('patch',p),('universal',u),('srg',b)]}
 zips={'patch':p,'universal':u,'srg':b}
 surface.intersection_update(set.union(*maps.values()))
 for needed in ('core/Registry','resources/ResourceKey','resources/ResourceLocation','world/level/chunk/ChunkGenerator','world/item/Item'):
  assert 'net/minecraft/'+needed+'.class' in surface
 surface|={n for n in set.union(*maps.values()) if any(n.startswith(r+'$') for r in roots)}
 with zipfile.ZipFile(r/'overlay-srg.jar','x') as out:
  for n in sorted(surface):
   roles=[x for x in ('patch','srg','universal') if n in maps[x]]
   winner=roles[0]
   data=zips[winner].read(n)
   if 'universal' in roles and len(roles)>1:assert u.read(n)==data,(n,roles)
   if len(roles)>1:collision.append((n,roles))
   indexed[n]={'origin':winner,'srg':bsha(data)}
   writezip(out,n,data)
(r/'Bridge.java').write_text('''import java.io.File;import java.nio.file.Path;import net.minecraftforge.srgutils.IMappingFile;
class Bridge{public static void main(String[] x)throws Exception{
 IMappingFile.load(new File(x[0])).reverse().chain(IMappingFile.load(new File(x[1])).reverse())
   .write(Path.of(x[2]),IMappingFile.Format.TSRG2,false);
}}''')
run('mapping',*jvm,'--class-path',util,r/'Bridge.java',tsrg,moj,r/'srg-to-official.tsrg')
# Loader/library paths in the official args, plus explicit Forge FML jars. Release SDK classes win.
picked=[]
for line in args.read_text().splitlines():
 if line.startswith('-DlegacyClassPath='):
  picked.extend(installed/x for x in line.partition('=')[2].split(':'))
for artifact in ('javafmllanguage','fmlcore','mclanguage','lowcodelanguage'):
 picked.extend(sorted((libs/'net/minecraftforge'/artifact/v).glob('*.jar')))
picked=list(dict.fromkeys([patch,srg,universal,*picked]))
assert len(picked)>25 and all(p.is_file() for p in picked)
run('rename',*jvm,'-jar',fart,'--input',r/'overlay-srg.jar','--output',r/'named-raw.jar',
 '--map',r/'srg-to-official.tsrg','--threads','1',*[a for x in picked for a in ('--lib',str(x))])
classmap={}
for line in (r/'srg-to-official.tsrg').read_text().splitlines()[1:]:
 if line and not line.startswith('\t'):
  k,v_=line.split()[:2];classmap[k+'.class']=v_+'.class'
reverse={}
for name in indexed:
 new=classmap.get(name,name)
 assert new not in reverse,(name,reverse.get(new))
 reverse[new]=name
with zipfile.ZipFile(r/'named-raw.jar') as raw,zipfile.ZipFile(r/'composed-item-chunk-named-server-compile.jar','x') as out:
 names=zipclasses(raw)
 assert set(names)==set(reverse),(len(names),len(reverse),list(sorted(set(names)^set(reverse)))[:12])
 for n in names:
  data=raw.read(n)
  indexed[reverse[n]].update({'namedPath':n,'named':bsha(data)})
  writezip(out,n,data)
named=r/'composed-item-chunk-named-server-compile.jar'
assert original and len(indexed)>130
with zipfile.ZipFile(named) as z:assert z.testzip() is None
run('canary',j.with_name('javap'),'-p','-classpath',named,
      ('net.minecraft.core.registries.Registries' if original else 'net.minecraft.core.Registry'),'net.minecraft.world.level.chunk.ChunkGenerator','net.minecraftforge.registries.DeferredRegister','net.minecraft.tags.TagKey','net.minecraft.world.item.Item','net.minecraft.resources.ResourceLocation','net.minecraft.resources.ResourceKey')
proof=(r/'canary.raw').read_text()
assert (' CHUNK_GENERATOR;' if original else ' CHUNK_GENERATOR_REGISTRY;') in proof and 'net.minecraft.resources.ResourceKey<? extends net.minecraft.core.Registry<B>>, java.lang.String' in proof
assert (' ITEM;' if original else ' ITEM_REGISTRY;') in proof and 'hashedCodec(' in proof
manifest={k:[str(p),sha(p)] for k,(p,*_) in cans.items()}
receipt={'route':'Forge '+v+' server','scope':'server-only attribution ABI; no full client ABI, no source remap of installed runtime; not previous named profile',
 'inputs':manifest,'unixArgs':[str(args),sha(args)],'classOverlap':collision,'classes':indexed,
 'launchClasspath':[(str(x),sha(x)) for x in picked],
 'namedJar':sha(named),'mapping':sha(r/'srg-to-official.tsrg'),'classesCount':len(indexed)}
(r/'sdk-receipt.json.gz').write_bytes(__import__('gzip').compress(json.dumps(receipt,sort_keys=True,separators=(',',':')).encode(),mtime=0))
with (r/'raw-verified-attribution-classpath.tsv').open('x') as f:
 for p in [named,*picked]:print(sha(p),str(p),sep='\t',file=f)
if constant_bonemeal or entity_ground or armor_slot or player_dimension:
 with (r/('closed-player-dimension-attribution.tsv' if player_dimension else 'closed-armor-slot-attribution.tsv' if armor_slot else 'closed-entity-ground-attribution.tsv' if entity_ground else 'closed-bonemeal-attribution.tsv')).open('x') as f:
  for p in [named,*[x for x in picked if x not in (patch,srg,universal)]]:print(sha(p),str(p),sep='\t',file=f)
print('SCOPED_OFFICIAL_FEATURE_BOOTSTRAP_ORIGINAL_SDK_EXIT0',v,sha(named),sha(r/'srg-to-official.tsrg'),sha(r/'sdk-receipt.json.gz'),len(indexed))
for tmp in ('overlay-srg.jar','named-raw.jar'):
 (r/tmp).unlink()
