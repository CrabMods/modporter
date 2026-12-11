# Reviewed native game event and attribute registration keys

Select `PUBLISHER_1201_TO_FORGE_435_EVENT_ATTRIBUTE_REGISTRY_KEYS`
explicitly for Forge 1.20.1 → 1.19.2 on a single reviewed Java file in
a complete compiler envelope. The ordinary backend shares the existing
direct-DeferredRegister verification with the loot role, but the
two explicit configuration headers admit different, nonoverlapping
type pairs. Nothing is enabled by default.

- `Registries.GAME_EVENT` → `Registry.GAME_EVENT_REGISTRY`; role:
  `ResourceKey<Registry<GameEvent>>`, ID `minecraft:game_event`.
- `Registries.ATTRIBUTE` → `Registry.ATTRIBUTE_REGISTRY`; role:
  `ResourceKey<Registry<Attribute>>`, ID `minecraft:attribute`.

The factory overload, namespace and registration lambdas are unchanged.
Ordinary verification uses independent real native `GameEvent(String,int)`
and `RangedAttribute(String,double,double,double).setSyncable(true)`
suppliers. The exact emitted source compiles against 43.5 with
`-Xlint:all -Werror`; unchanged modern source does not. The paired
native holder or attribute lifecycle in a running game is not claimed.

Run `verify-event-attribute-registry-key.py <java17> <normal-cli-classpath>
<modern-tsv> <target-tsv> <new-output-root> [cases...]`. Use the same exact
first modern and target SDK records as the loot registry profile:
`265e1c36a3dc75a7cac9afba568c07ae5417ce95607e0d7503476425c9434646`
and `17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.
Use the source and target native DFU versions from that guide, but
replace the modern supplemental role JAR with the following named
projection, with no duplicate binary owners:

Extract three entries from the same genuine 1.20.1 server SRG
`cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2`.
In order: `net/minecraft/world/entity/ai/attributes/Attribute.class`,
`net/minecraft/world/entity/ai/attributes/RangedAttribute.class`,
`net/minecraft/world/level/gameevent/GameEvent.class`. Archive with
ZIP_DEFLATED defaults and 1980-01-01 timestamps, hash
`c6a58e0b138ec714855de13f8901226e85099d74926748cf61c668031b2cdbd8`.
Use ForgeAutoRenamingTool 0.1.22-all with the authentic SRG-to-official
mapping `9fde234239f3935d123001562044e0f1af40b9c4812d911b451cf95a96bbca06`,
one thread, original publisher classpath as `--lib`. Expected
named JAR `0b10ca2ff1d87c4a7f2c011ed733b8f7dbd8b9fd7ece78eb520f9a2989a7dc4c`.
No publisher binaries are distributed.

The harness shows two ordinary successful Port cases, five before-copy
refusals (including crossed roles and attempting to use the loot setting),
default Analyze, and explicit read-only Analyze.
