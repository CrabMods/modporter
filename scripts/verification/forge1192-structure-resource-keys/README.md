# Reviewed structure and structure-set resource keys

The explicit Forge 1.20.1 → Forge 1.19.2 profile
`PUBLISHER_1201_TO_FORGE_435_STRUCTURE_RESOURCE_KEYS` changes only the
registry argument of an authenticated direct
`ResourceKey.create(ResourceKey, ResourceLocation)` call:

| Modern field | Legacy field in `net.minecraft.core.Registry` | Exact registry element |
| --- | --- | --- |
| `Registries.STRUCTURE` | `STRUCTURE_REGISTRY` | `Structure` |
| `Registries.STRUCTURE_SET` | `STRUCTURE_SET_REGISTRY` | `StructureSet` |

The registry IDs stay `minecraft:worldgen/structure` and
`minecraft:worldgen/structure_set`. The registry key's full generic
declaration and both bound factory calls are checked. The identifier
expression is not changed or evaluated early. This profile does not edit
`TagKey` uses, `DeferredRegister` factory registration, open structure
holders, placement, structure sets' contents, or any default behavior.

Use the ordinary feature-key profile's authenticated first SDKs and
matching DFUs. `Structure` is in the first modern SDK; add only the
2,632-byte `StructureSet` supplement to the modern ordered TSV. Its exact
SHA-256 is `320cadb6b981179b9d216abd8ab49608e29ae3df50f05a8a5b7408ef6f6d142e`.
Do not include any second owner for either class.

```sh
python3 derive-structure-set-role.py <official-1.20.1-server-srg.jar> <new-roles.jar>
python3 verify-structure-resource-keys.py <jdk17-bin> <normal-cli-classpath> <modern-tsv> <target-tsv> <new-output-dir>
```

The producer checks the exact official Forge installation SRG input
and extracts one declaration class; no publisher binary is shipped.
The runner checks paired and fully qualified ordinary Port, explicit
and unconfigured Analyze, exact generated target javac and three
before-copy refusals. It does not run or require a world.
