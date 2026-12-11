# Forge 1.12.2 shared legacy runtime 1.7.0

This independent, opt-in capability reads the old public final
`net.minecraftforge.event.world.WorldEvent.world` slot without replacing it
with a virtual call to an author-overridable `getWorld()`. The target stores
the constructor value in the corresponding private final `World` field. The
runtime qualifies that exact slot and fails closed on a mismatched capability,
owner, descriptor or modifiers. It reads the receiver once and does not
write the slot, invoke callbacks, change event construction or affect world data.

Build the reproducible SRG artifact using the pinned Temurin Java 8,
Forge 2859 named SDK, MCP named-to-SRG mappings and ASM specified in
[v1.3.0](../v1.3.0/README.md):

```sh
python3 build.py --java-home "$JAVA8_HOME" \
  --sdk "$OUTPUT_DIR/forge-2859-named-sdk.jar" \
  --mappings "$OUTPUT_DIR/snapshot-20171003-to-srg.tsrg" \
  --asm "$ASM_JAR" --output "$OUTPUT_DIR/forge1122-legacy-runtime-1.7.0.jar"
```

Select `forge1122-typed-shared-legacy-world-event-v1` via the normal three-line
`--route-rule-inputs` file (selector, old physical Forge 2318 named SDK path,
target physical Forge 2859 compiler authority path), and add the exact
`com.modporter:forge1122-legacy-runtime:1.7.0` artifact and receipt to
`--port-catalog`. The pinned named compiler authorities are documented in
[the stock hit snapshot](../../../../docs/forge189-to-1122-typed-mouse-hit-block-snapshot.md).
The bounded source profile requires source and native `@Mod` bootstrap
edits in one guarded Java unit; other cohorts remain analyze/refuse only.
Open event subclasses are supported for the attributed inherited slot; an
author-defined field of the same name is not rewritten. Implicit, super
and overlapping source shapes are held.

The exact local catalog receipt format is:

```properties
runtimeSha256=8d9a41687b05902e820c3b90f3797ec1b81c1ceca3f48a70de82138fe058a50c
inheritedLegacyRuntimeV16Sha256=2a3feadcdf471b93e95e76056a5a6a761cdad96485e526cc26c45a97e3d8c400
worldEventAbi=forge1122-legacy-world-event-slot/1
nativeOldWorldEventSlotTrace=33c0517dc6249ed25cb2ede353f7bfc542d799ed961872440b67dd132cc6aa82
nativeWorldEventGeneratedDualLoad=a8b57d15d7e3cf31160958d589df7287c04932386b5f86087de0dae9ac33fb7d
nativeWorldEventWrongVersion=38f5172f34ee887c7dce7cb3e6839f5397c67bb999d5d9910df8ffb32fc63b34
nativeWorldEventWrongCapability=a9e808fa8807174c839212c7164721ddcbea7a9d09c81c49b44a0b59ecbffad2
```

Both independently migrated hosts compiled with Java 8 and loaded one exact
nested artifact on stock Forge 2859. Each saw the actual non-null world
once at load/save/unload, with identity preserved, then normal save and exit.
The unchanged 1.5.0/1.6.0 builds and selectors are not upgraded by this
profile. In particular do not mix independently selected incompatible
versions in one instance; selecting 1.7.0 for other capabilities needs its
own verified profile and co-install evidence. This is not a world-save
migration or whole-mod acceptance.
