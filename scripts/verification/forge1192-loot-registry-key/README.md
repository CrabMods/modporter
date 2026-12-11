# Reviewed native loot serializer registry keys

The explicit, default-off `PUBLISHER_1201_TO_FORGE_435_LOOT_REGISTRY_KEYS`
profile covers a bounded single Java file in a reviewed closed source graph.
It rewrites exact qualified direct calls to the Forge
`DeferredRegister.create(ResourceKey, String)` overload:

| 1.20.1 key | 1.19.2 key | Native registry ID |
|---|---|---|
| Registries.LOOT_FUNCTION_TYPE | Registry.LOOT_FUNCTION_REGISTRY | minecraft:loot_function_type |
| Registries.LOOT_CONDITION_TYPE | Registry.LOOT_ITEM_REGISTRY | minecraft:loot_condition_type |

Both sides must resolve the same exact nested generic native role
(`ResourceKey<Registry<LootItemFunctionType>>` or
`ResourceKey<Registry<LootItemConditionType>>`), not a compatible erased
name, optional factory or authored lookalike. The namespace expression,
registration calls, lambda/supplier source and serializer callbacks remain
untouched. No native runtime is installed, no registration/event timing is
claimed, and no loot data is converted. The two original author sites
motivated this generic rule; the verification fixtures are independent.

## Reproduction

Run `verify-loot-registry-key.py <java17> <normal-cli-classpath> <modern-tsv>
<target-tsv> <new-output-root> [cases...]`. The original and target TSVs
use the ordered `sha256<TAB>absolute path` format. Use the source and
target native DFU version for the compiler dependency graph.

The first modern record reuses the official publisher-derived 47.3.0
compile projection from the reviewed structure-key toolchain,
`265e1c36a3dc75a7cac9afba568c07ae5417ce95607e0d7503476425c9434646`.
It already contains Registries/Registry/ResourceKey/Forge DeferredRegister.
Add the following four *unaltered* nominal hierarchy classes from genuine
Minecraft 1.20.1 server SRG
`cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2`:
under `net/minecraft/world/level/storage/loot/`, use `Serializer.class`,
`SerializerType.class`, `functions/LootItemFunctionType.class`,
`predicates/LootItemConditionType.class` in this order. Package just
these entries using ZIP_DEFLATED default and 1980-01-01 timestamps.
Expected header supplemental digest:
`3621b4ebe6db5e5d46c50e2d96236a851e3e4ee6e1c08e5c21e19e1c43f086f8`.
Do not also include duplicate owner classes from full raw server/universal
artifacts in this compiler classpath; the verifier refuses them.
The first target record is genuine 43.5.0 official-named
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`,
which includes both producer and generic role declarations. No publisher
JAR or bytes are shipped.

Ordinary Port exercises two paired scenarios and pre-copy rejection of
crossed source roles, staged key swap, optional factory, and source shadow.
Ordinary default and reviewed Analyze remain non-writing. Target javac
refuses original modern source, and accepts actual emitted source with
`-Xlint:all -Werror -proc:none`. Bytecode confirms the distinct native
target fields and both registration supplier call sites.
