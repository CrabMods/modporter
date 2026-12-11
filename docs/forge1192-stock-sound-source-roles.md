# Forge 1.18.2 to 1.19.2: stock sound source classpath

The stock-sound rule follows only a verified native stock `SoundEvents` field through the historical `getRegistryName().toString()` chain. It keeps dynamic/custom events, Java aliases/casts and name identity unchanged. The property remains explicit:

```
modporter.forge1182.stockSoundStringEvidence=<old-manifest-sha256><TAB><absolute-old-tsv><TAB><absolute-target-sound-projection>
```

Keep the pinned three-owner historical sound projection as row one. Each row contains lowercase SHA-256 then a tab and the physical absolute JAR path. There are now two accepted role layouts:

- Original focused run: projection, exact patched Forge40.1 server, exact joined old SRG, exact Forge40.1 universal, then manifest-pinned supporting dependencies.
- Whole-source attribution: projection, then the exact authenticated official-named 1.18.2 Forge40.3 SDK SHA `3ec96a2c0484fe8b9829c95c2c239cc9ea2a73e4629ee9739dff0bdf2f36d1b5`, then the manifest-pinned supporting dependencies. Do not append the old raw patched/joined/universal roles: those would be duplicate native class owners. The first sound-only projection and unchanged target sound projection still control the stock catalog; it is not inferred from a supplied project.

Neither layout allows foreign Forge owners, duplicate operands, versioned owner overrides or implicit JAR classpaths. This is source-typing support, not a Forge runtime installation or a mod's complete validation. Select the appropriate named compiler environment for the other authored dependencies before running ordinary Port.
