# Reviewed configured and placed feature resource keys

The explicit Forge 1.20.1 to Forge 1.19.2 profile
`PUBLISHER_1201_TO_FORGE_435_FEATURE_RESOURCE_KEYS` admits only a direct,
compiler-attributed `ResourceKey.create(ResourceKey, ResourceLocation)`
call with one of these registry keys as its first argument:

- `Registries.CONFIGURED_FEATURE` → `Registry.CONFIGURED_FEATURE_REGISTRY`
  (native `ConfiguredFeature<?, ?>`).
- `Registries.PLACED_FEATURE` → `Registry.PLACED_FEATURE_REGISTRY`
  (native `PlacedFeature`).

The native registry IDs remain `minecraft:worldgen/configured_feature`
and `minecraft:worldgen/placed_feature`. The existing reviewed workspace
loader checks both compiler classpaths, ownership of the factory and field,
the complete generic registry type, and the exact original and projected
files. It preserves the second argument unmodified, including its evaluation.
No default behavior, feature bootstrap, registry population or gameplay
is changed or asserted. A workspace with other unsupported uses of the
original registry class is not admitted by this profile.

Run `python3 verify-feature-resource-keys.py <jdk17-bin>
<normal-cli-classpath> <modern-classpath-tsv> <target-classpath-tsv>
<new-output-directory>`. The ordered classpath TSVs take SHA-256 and
absolute physical JAR paths, one row per dependency. Reuse the same first
authenticated modern and target SDKs and matching DFUs documented for the
loot-key profile. Both feature role types are already in the first modern
SDK (`265e1c36a3dc75a7cac9afba568c07ae5417ce95607e0d7503476425c9434646`);
this profile does not install or require a second role projection. Do
not include another JAR containing the same owner classes.

The runner checks ordinary profile Analyze and two Port forms, independent
target javac and three before-copy refusals. The target may warn about the
original two-argument `ResourceLocation` constructor; the identifier
expression is deliberately not rewritten by this rule.
