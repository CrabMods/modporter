# Forge 1.18.2 / TConstruct legacy fixed RGB runtime

This source-only module is **not** loaded, built, or bundled by default. It is shared by every explicitly migrated consumer of the exact target ABI. It sets an old fixed 24-bit color on opted-in modifier instances only. Other modifiers use the genuine Mantle resource-pack colors as before. This does not rewrite or normalize user resource packs, run an installer, or migrate a modifier registry.

To build one physical release JAR, supply an input JSON object containing absolute paths for the nine roles pinned in `build_runtime.py`. Use JDK 17 and a fresh empty destination:

```sh
python3 build_runtime.py --inputs pinned-inputs.json --java /path/to/jdk17/bin/java --output ./fresh-empty-dir
```

The isolated build compiles against real Forge/TCon/ASM/Mixin, reobfuscates the candidate through the pinned Forge Auto Renaming Tool, checks the TCon getter injection selector and Minecraft RGB symbol, and emits a hash receipt. It never downloads dependencies or modifies the supplied artifacts.

For compatible consumers, use one common dependency coordinate `com.modporter.compat:legacy-tcon-rgb-forge1182`, version `1.0.0`, mod ID `modporter_legacy_tcon_rgb_1182`, and identical nested JAR bytes. Never copy bridge classes into consumers or add another Mixin config. Request exact compatible versions in Forge Jar-in-Jar and declare the mod dependency. Publish no candidate JAR solely on the strength of this build: native activation and actual supplying type/lifecycle still require verification. Userdev named test artifacts are not production artifacts.
