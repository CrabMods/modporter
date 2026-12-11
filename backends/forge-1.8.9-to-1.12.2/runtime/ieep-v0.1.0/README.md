# Forge 1.12.2 early IEEP runtime 0.1.0

This is the source-only, directly installed preview runtime used by the Forge 1.8.9 → 1.12.2 closed IEEP rule. It is independent of the other legacy runtimes and is not selected by default. The compiled package contains only this kit's classes and its manifest. No Minecraft/Forge implementation classes or SDK JARs are shipped.

Build offline using Python 3, JDK 8u514 and four existing local inputs. The builder verifies their SHA-256 digests. `--named` takes the authentic Forge 2859 named SDK; `--minecraft` takes the original 1.12.2 dedicated server JAR; `--asm` takes ASM Debug All 5.2; `--launchwrapper` takes LaunchWrapper 1.12.

```sh
python3 build-local.py --java8 "$JAVA8_HOME" \
    --named "$FORGE2859_NAMED_SDK" --minecraft "$MINECRAFT_1122_SERVER" \
    --asm "$ASM_DEBUG_ALL_52" --launchwrapper "$LAUNCHWRAPPER_112" \
    --out "$LOCAL_BUILD_DIR" --with-local-compile-overlay
```

The early runtime SHA-256 is `abb19856f6ad94fa7e10b6e776644f179b21b4aaf6d3669b180103e5a870d078`. Install it directly, once, in the Forge 2859 `mods` directory with the generated consumers. It verifies the exact original loaded Entity class before transformation, and rejects unsupported or duplicate instrumentation. This does not claim Forge Jar-in-Jar early loading.

The optional named compile overlay is only for your local compile classpath, ahead of the named target SDK. It is derived from the verified SDK and contains third-party Entity bytecode. Do not distribute or bundle that file, and do not place it in `mods`. Its SHA-256 is `4069c540b77385457b07da91e20ccbfb032d25e5f866252c4f023d59a157a4a3`. The runtime API is also a compile input but its standalone own-code JAR supplies it at launch.

A `forge1122-ieep-closed-instance-v1` input file names the authenticated original Forge 2318 named SDK, this early runtime, the local overlay, and the authentic target Forge 2859 named SDK, in that order on four lines after the profile name. The backend stages exact target source attribution before modifying the copy. The scope does not include Watcher or network migration, a full third-party mod, or client acceptance.
