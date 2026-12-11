# Reviewed noise and density resource keys

The opt-in Forge 1.20.1 → Forge 1.19.2 profile
`PUBLISHER_1201_TO_FORGE_435_NOISE_RESOURCE_KEYS` projects the first
argument of an authenticated direct
`ResourceKey.create(ResourceKey, ResourceLocation)` call:

| Modern field | Legacy field in `net.minecraft.core.Registry` | Exact element type |
| --- | --- | --- |
| `Registries.NOISE` | `NOISE_REGISTRY` | `NormalNoise.NoiseParameters` |
| `Registries.NOISE_SETTINGS` | `NOISE_GENERATOR_SETTINGS_REGISTRY` | `NoiseGeneratorSettings` |
| `Registries.DENSITY_FUNCTION` | `DENSITY_FUNCTION_REGISTRY` | `DensityFunction` |

The registry IDs remain `minecraft:worldgen/noise`,
`minecraft:worldgen/noise_settings`, and `minecraft:worldgen/density_function`.
Both the nested noise type and its enclosing native type are pinned.
The identifier expression is left byte-for-byte in place. The compiler
checks the originals and independently staged full Java scope; the rule
does not edit a worldgen bootstrap, a codec, a density calculation, a
holder lookup, or the default route.

Use the ordinary feature-key profile's authenticated first SDKs and
matching DFUs. In the modern ordered TSV, add the exact 13,426-byte
declaration supplement with SHA-256
`97f3f19ef48d6cc4739fae27cb58ec7897629391f4c433cb7e08cf3ab5861ab1`
without adding duplicate owners. Produce the supplement as follows:

```sh
python3 derive-noise-role-closure.py <official-1.20.1-server-srg.jar> <new-roles.jar>
python3 verify-noise-resource-keys.py <jdk17-bin> <normal-cli-classpath> <modern-tsv> <target-tsv> <new-output-dir>
```

The producer authenticates the matching publisher/Forge installation SRG
input and copies only the four needed declaration classes into a local
deterministic archive. No publisher classes are distributed here. The
replay exercises both ordinary Port forms, target javac (retaining the
native deprecation warning), normal Analyze with and without the profile,
and before-copy wrong-role, wrong-stage and wrong-factory refusals.
