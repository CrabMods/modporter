# Reviewed native dust color: Forge 1.20.1 to 1.19.2

The 1.20.1 dust options constructor takes a JOML vector. The 1.19.2
constructor takes its native Mojang math vector even when JOML is available.
This profile is the narrow allocation conversion:

```java
new DustParticleOptions(new org.joml.Vector3f(r, g, b), scale)
new DustParticleOptions(new com.mojang.math.Vector3f(r, g, b), scale)
```

Both javac passes prove the exact outer constructor and native `(float, float,
float)` inner constructor. Input and staged Java/build graphs are pinned; the
only changes are the color type's spelling and, when no other uses exist, its
old import. Argument expressions, evaluation order, allocation ownership,
and scale stay in place. A shared/escaping vector, another constructor,
unreviewed source graph, or inaccurate staged file is refused. This is not a
global JOML substitution.

Four independent authored use sites exist in Twilight Forest 4.3.2508
(`BuilderBlock`, `TrollsteinnBlock`, `VanishingBlock` and `CarminiteGolem`);
the rule does not inspect mod IDs or those identifiers. No whole-mod compile,
particle engine, render, global network registration, or client compatibility
is claimed.

## Scope and verification

Enable explicitly with the existing reviewed Forge input transport:
`--experimental --route-rule-inputs <manifest>`, profile
`PUBLISHER_1201_TO_FORGE_435_DUST_COLOR`. Use the static reviewed Gradle
envelope, original `file<TAB>sha256<TAB>relative-path` rows, an independent
`staged<TAB>path` tree and ordered `modern-classpath<TAB>path` /
`target-classpath<TAB>path` TSVs. Each compiler TSV row is an artifact's
SHA-256 followed by a tab and its physical absolute path. The modern TSV
starts with the official Minecraft 1.20.1 server SRG archive
`cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2`,
then Forge 47.3.0 universal
`a3c07e6b33fe8a4b42fdb4841a37e3ffda62797366c7050c481d799d6d35831c`;
it includes JOML 1.10.5
`cac9f22f83a7aa33eebda73c16ff5261e3cb4911b6bafcf4c79ea486099d0c9a`.
Target begins with the official-named Forge 43.5.0 joined SDK
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.
Do not change the default profiles or publish publisher JARs with this rule.

`bash verify-dust-payload.sh JDK_BIN MODERN_TSV TARGET_TSV NEW_OUTPUT_DIR`
reproduces the standalone in-memory native payload test using the checked
libraries. It does not start Minecraft, use network connections, create
worlds or test packet/registry IDs. The 324 finite color/scale fixtures
compare native codec round trips and exact 16-byte float payloads; the four
exceptional floating-point fixtures compare the payload and scale behavior
only. Current 328-row receipt SHA-256:
`f940e5a3eadb66702de88529d7cb9ad7d6022dea25a53473e2ce2473acb82aa6`.
