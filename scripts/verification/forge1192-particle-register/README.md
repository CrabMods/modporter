# Reviewed Forge particle event overloads (Forge 1.20.1 → 1.19.2)

The unreviewed route must not rename calls merely because their receiver is a
parameter declared as `RegisterParticleProvidersEvent`. Both native event
classes are extensible; an instance can override the modern name but not the
legacy one. Changing the virtual call can silently skip a producer. The default
safety pass diagnoses matching unproved parameter use and does not edit it.

The opt-in `PUBLISHER_1201_TO_FORGE_435_PARTICLE_EVENT_REGISTER` handles a narrow
different shape: an immediate call on a fresh, non-anonymous native event
constructor. It proves the event constructor and exact overload with javac on
each side. `registerSpriteSet` has the `SpriteParticleRegistration<T>` role;
`registerSpecial` has the `ParticleProvider<T>` role. Both map to a different
overload of `register`, not to each other. The source edit is only the method
label. It does not replace an argument, synthesize a constructor lambda, or
reorder evaluation. Deferred receivers, externally supplied events, method
references to the registration method, and `registerSprite` are not ported by
this profile.

This checks source attribution and ordinary Port output, not particle reloads,
client atlases, renders, Forge client execution, or whole-mod compatibility.

## Compiler projection

The modern client needs authentic declarations and Forge's public access
directive for its otherwise package-private nested factory interface. Use a
JDK 17 and the official Forge 47.3.0 installer tool artifacts. No publisher
classes are distributed in this repository.

1. Run `python3 derive-particle-publisher.py NEW_PREPARED_DIR` (without
   `-O`). It reads the fixed official Mojang endpoints, checks SHA-1, SHA-256
   and byte count, and retains only five exact client declarations. Sparse ZIP
   reads are compared against the full sequential digest, and `zipfile`
   verifies CRC. The process does not save the full client or mappings.
2. Run `bash build-particle-compiler-projection.sh JDK_BIN FART_JAR FORGE_UNIVERSAL_JAR AT_8_0_4_JAR AT_CLASSPATH NEW_PREPARED_DIR NEW_OUTPUT_DIR`.
   The AT classpath is the official Forge 47.3.0 install's AT dependencies
   (ASM, ANTLR, logging and dependencies). The publisher access directive is
   selected from the verified universal archive and applied by the genuine
   Forge access transformer. The projection is pinned at
   `c0baecea567643d6068950df41195924655d5cba064572bf02a1f32d5dc82356`.
3. Modern compiler TSV starts with that projection, the original official
   1.20.1 server SRG archive
   `cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2`,
   and Forge 47.3.0 universal
   `a3c07e6b33fe8a4b42fdb4841a37e3ffda62797366c7050c481d799d6d35831c`
   in that order, then ordered real dependencies. The 1.19.2 TSV starts with
   the genuine official-named Forge 43.5.0 joined SDK
   `17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`,
   then its ordered real dependencies. Each row is SHA-256, a tab, and an
   absolute artifact path.

## Selection

Use the existing closed reviewed Forge project envelope. Create an independent
staged copy with only the exact native method labels changed in one Java file.
The manifest is UTF-8 TSV: `profile<TAB>PUBLISHER_1201_TO_FORGE_435_PARTICLE_EVENT_REGISTER`,
a `file<TAB>sha256<TAB>relative-path` row for every source workspace file,
and `staged`, `modern-classpath` and `target-classpath` rows with their
absolute paths. Invoke ordinary Analyze or Port with `--experimental
--route-rule-inputs manifest.tsv`. Independent positive and refusal cases have
verified exact output and source preservation; a failed Port may create an
unchanged project copy and is not a candidate artifact.
