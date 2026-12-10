# Transport 3.7.0 exact-input Forge 1.18.2 parity fixtures

**Static evidence only.** No target mod build, native gameplay, or Linux Strict pass.
These files are benchmark evidence and are not production ModPorter rules. Use
the common pipeline from CrabMods/modporter main `b2f0ed4a93ab96cdee6175eecc6d9fb07d595f07`
for the actual migration. Generic rules must derive their behavior from types,
verified source/target API, and resource or bytecode evidence rather than mod names.

The author source is MIT; see LICENSE.md (exact author license from both refs).
Inputs outside this checkpoint:

- [Official 3.7.0 release, file 3386772](https://www.curseforge.com/minecraft/mc-mods/transport/files/3386772);
  CDN filename `Transport-1.16.5-3.7.0.jar`.
- [Author 1.16.5 source](https://github.com/BrassGoggledCoders/Transport/tree/4cb94901f4ae1ca6964162963588cd45be2228d1)
  and [1.18.2 4.1.1 donor](https://github.com/BrassGoggledCoders/Transport/tree/f92a1e010cd757e38797ab534b28fb04e1da2d2a);
  the scripts pin the exact GitHub codeload tar.gz bytes.
- [Forge 1.18.2 40.1.20 MDK](https://maven.minecraftforge.net/net/minecraftforge/forge/1.18.2-40.1.20/forge-1.18.2-40.1.20-mdk.zip)
  verified against publisher SHA-1 `6db6b8f25714ffd15fbf743a18f200fd2d50e06a`; SHA-256 is checked by the script.
  This establishes a native toolchain input, not a built or launched instance.

```sh
python3 compare_release_to_donor.py original.jar author-1.16.5.tar.gz donor-1.18.2.tar.gz
python3 inventory_registrate.py original.jar --javap /verified/jdk17/bin/javap \
  --package xyz.brassgoggledcoders.transport.content
bash check_target_toolchain.sh forge-1.18.2-40.1.20-mdk.zip /verified/jdk17 /isolated/cache
```

364 original release resources agree with the pinned old source (JSON semantic
identity or bytes as appropriate); two source models are not in the release.
The donor is missing 333 resources under the original paths, changes 18, and
matches 13. It omits all 41 Patchouli resources under original paths; 44/47
recipes, 90/101 models, and 16/19 blockstates are absent at those paths.
It retains only 16 of 270 full original Java paths across original and donor
API+Transport, which is path-level, not blanket functional equivalence or absence.

The compiled release inventory proves 52 conservative direct Registrate
literal initializers across 13 of 19 content classes. Helper-generated rails
and dynamic/late entries require actual registry enumeration. Do not treat
the output as an exhaustive registry or a production migration rewrite.

## Native validation sequence

1. Start from exact 3.7.0 author tree, not the smaller donor. Keep original
   namespace, IDs, registration and data shape unless a versioned, validated
   compatibility conversion is necessary. Establish target dependency pins
   before compile; old packaged metadata requires Patchouli and Titanium,
   while Immersive Engineering is optional and needs present/absent fixtures.
2. Build/reobfuscate the common-pipeline output prior to datagen; record the
   loaded artifact hash independently, and check generated and packaged
   resource closure without dropping original resources. The donor's Forge
   40.1.20 GameTest setup is an API example, not a 3.7.0 baseline.
3. Preserve/verify rail paths (turnout, wye, crossing, elevator, scaffolding,
   bumper, hold/timed hold), loaders for item/fluid/energy, cargo minecart,
   modular/hulled boat, steam locomotive, navigation chart/buoy/dock,
   module/hull/slot/engine configurations, rail worker bench recipes,
   menus/models/render, Patchouli integration, and optional IE behavior.
   Record rotation/redstone, conservation, player ownership, local and
   multiplayer sync and persistence. Compare old/target worlds and replay
   saved state with actual Linux clients and dedicated server. Add zero-missing
   or explained dispositions for every baseline registry and data entry.
4. The cold toolchain check only establishes JDK 17 and MDK integrity.
   When it returns 75, provision real writable space or a separately verified
   shared Gradle installation and isolated build outputs; do not bypass.
