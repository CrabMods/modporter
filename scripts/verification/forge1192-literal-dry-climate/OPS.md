# Reviewed literal dry biome backport

Only an explicit direct native Biome.BiomeBuilder.hasPrecipitation(false)
on a fresh native constructor is supported, followed by a closed fluent
chain and terminal native build. ModPorter replaces this setter with the older
native .precipitation(Biome.Precipitation.NONE), after verifying the exact
original and destination Java graphs plus constructor, setter, fluent call
and genuine enum constant ownership. The normal copied output is verified
after other passes. No global/default rule is enabled, and no runtime
dependency is added.

The exact source envelope has no generated or custom Java roots. As with
the reviewed biome-key profile, use a separate complete staged source tree,
change only the selected setter, and provide the same full original file
manifest and separate compiler classpath TSVs. The only staging difference
in the eligible Java file must be the direct setter projecting to the fully
qualified target spelling. The first TSV row is:

    profile PUBLISHER_1201_TO_FORGE_435_LITERAL_DRY_CLIMATE

Use real tabs as separators and ordinary analyze or port with
--experimental --from forge@1.20.1 --to forge@1.19.2 --route-rule-inputs.
For a local independent replay after building the ModPorter CLI, use:

    python3 replay.py /path/to/jdk/bin/java "$MODPORTER_CLASSPATH" \
      /path/to/modern-climate.tsv /path/to/target.tsv /path/to/fresh-output

Derive the reviewed modern compiler JAR using the existing
derive-official-modern-biome-closure.py tool from
[the biome-key directory](../forge1192-biome-native-keys/OPS.md), but pass the
explicit climate mode rather than original. It yields SHA-256
9bc8d35d6a0c9356dcbdfee14b772f0c5f525980c8429fd4d9e2714438d7a05c
from 276 genuine publisher classes. For the no-shadow compiler manifests,
invoke close-biome-compiler-artifacts.py with modern-climate for that JAR and
target for the existing verified 43.5 named official SDK.

For an independent FIELD/ENUM_CONSTANT smoke test, run JDK 17 source mode
with the standard ModPorter classpath:

    /path/to/jdk/bin/java -cp "$MODPORTER_CLASSPATH" NativeEnumProofSmoke.java \
      /path/to/fresh-enum-check /path/to/target.tsv

Native scoped receipts examined 36 biomes and 252 positional temperature
queries on official Forge 47.3 and Forge 43.5. Each direct weather codec
roundtripped its own schema before comparison: false vs. none is the only
removed difference; all remaining data was equal. Modern true and implicit
default genuinely selected RAIN at low altitude and SNOW at high altitude
on the same biome. The target constructor without a setter genuinely failed.
This is not a full weather simulation, world test, or whole-mod acceptance.
Dynamic/implicit/true/public-parameter flows, duplicate setters, escaping
builders, and externally supplied/missing compile-owner proofs remain out
of scope. Whole author data release or manual source edits are not provided.
