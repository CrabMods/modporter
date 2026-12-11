# Scoped Forge 1.19.2 biome holder runtime

This optional code-only library adapts the two typed native registry roles used by
the modern biome generation-settings builder. Call `ScopedBiomeLookup1192.ordered`
with the actual old registry access that owns both role registries, then acquire
its builder. It never consults a global fallback or adds content. It deliberately
does not backport dynamic bootstrap, climate, arbitrary public builder contracts,
or automatically rewrite projects. No default ModPorter rule installs it.

## Build

Run with Python 3.11+, Java 17, an official Forge 1.19.2–43.5.0 server
installation, the exact ForgeGradle named target JAR, ForgeAutoRenamingTool
0.1.22, and the exact SRG→official mapping produced by ForgeGradle:

```sh
python3 build.py /path/to/jdk/bin /path/to/stock-server \
  /path/to/forge-1.19.2-43.5.0_mapped_official_1.19.2.jar \
  /path/to/ForgeAutoRenamingTool-0.1.22-all.jar \
  /path/to/srg_to_official_1.19.2.tsrg /path/to/fresh-output
```

The script verifies the four pinned compiler/remapping roles and records the
actual whole ordered library digests and exact output digest. The verified
code-only SRG JAR SHA-256 is
`4abe9697cc34377a202aad59f0b59dacdc94b08c4c6f074610af7d21ac3776cb`.
No vendor classes, game assets, author files, or signed evidence are provided
here. Matching the artifact digest proves the rebuild, not a new game test.
Verified separately under a stock Forge 43.5 pre-world launch as an independent
module; no client, publication, JarJar, or whole-mod migration is asserted.
