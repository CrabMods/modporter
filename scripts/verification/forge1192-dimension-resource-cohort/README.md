# Reviewed dimension resource-key roles

Select `PUBLISHER_1201_TO_FORGE_435_DIMENSION_RESOURCE_COHORT` explicitly
for Forge 1.20.1 → Forge 1.19.2. The rule projects only the registry
argument of a bound `ResourceKey.create(ResourceKey, ResourceLocation)`
call appearing directly in a variable initializer or return statement.

| Modern field | Legacy field in `net.minecraft.core.Registry` | Exact registry element |
| --- | --- | --- |
| `Registries.DIMENSION_TYPE` | `DIMENSION_TYPE_REGISTRY` | `DimensionType` |
| `Registries.DIMENSION` | `DIMENSION_REGISTRY` | `Level` |
| `Registries.LEVEL_STEM` | `LEVEL_STEM_REGISTRY` | `LevelStem` |

Native `DIMENSION` and `LEVEL_STEM` have the same
`minecraft:dimension` ID and share interned registry and same-named
entry objects on both versions. Their full generic roles are nevertheless
different and the compiler must approve each exact nominal source and
target reference. `DIMENSION_TYPE` is separately
`minecraft:dimension_type`. No cast or inference from equal IDs is used
to interchange these fields. The identifier expression is left as authored.

Use the authenticated first SDKs and matching DFUs from the existing
feature-key profile. `Level` already resides in the first modern SDK.
Add the exact 8,951-byte two-class supplement, without adding duplicate owners:
`c9267aa716d9855207a00344b9a6c510b57c44e53d9e5ec588e5cc392bf4eb98`.

```sh
python3 derive-dimension-role-closure.py <official-1.20.1-server-srg.jar> <new-roles.jar>
python3 verify-dimension-resource-cohort.py <jdk17-bin> <normal-cli-classpath> <modern-tsv> <target-tsv> <new-output-dir>
```

The ordinary replay covers a same-identifier group, fully qualified
names, four before-copy refusals, explicit/default analysis, and an
independent target compilation with its original SDK deprecation warning.
The profile does not change bootstrapping, codecs, level stems themselves,
registry population, rendering, worlds, or default behavior.
