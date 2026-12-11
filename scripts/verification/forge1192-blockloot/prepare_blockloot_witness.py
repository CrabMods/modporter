from pathlib import Path
import sys
mode,output=sys.argv[1:]
modern=mode=="modern"
assert mode in {"modern","target"}
opts={
  "BASE": "net.minecraft.data.loot.BlockLootSubProvider" if modern else "com.modporter.compat.loot.forge1192.ScopedBlockLoot1192",
  "SUPER": "super(resistant,net.minecraft.world.flag.FeatureFlags.REGISTRY.allFlags());" if modern else "super(resistant);",
  "SLAB": "createSlabItemTable" if modern else "scopedSlab",
  "SINGLE": "createSingleItemTable" if modern else "scopedSingleItem",
  "PROPERTY": "createSinglePropConditionTable" if modern else "scopedSingleProperty",
  "DECAY": "applyExplosionDecay" if modern else "scopedExplosionDecay",
  "SERIALIZER": "net.minecraft.world.level.storage.loot.LootDataType.TABLE.parser().toJsonTree(b.build())" if modern else "net.minecraft.world.level.storage.loot.LootTables.serialize(b.build())",
  "TARGET_NEGATIVE_CLASS": "" if modern else "private static final class NativeStatics extends net.minecraft.data.loot.BlockLoot { static LootTable.Builder slab(){return createSlabItemTable(Blocks.OAK_SLAB);} }",
  "TARGET_NEGATIVE": "" if modern else 'check(!json(NativeStatics.slab()).equals(data.get("slab_resistant")), "old native static unexpectedly kept the provider resistance");',
}
source=Path(__file__).with_name("BlockLootProbe.java.in").read_text()
for k,v in opts.items():source=source.replace("@"+k+"@",v)
Path(output).write_text(source)
