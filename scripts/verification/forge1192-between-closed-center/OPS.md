# Reviewed native block centers from betweenClosed

This optional Forge 1.20.1 to Forge 1.19.2 rule rewrites the center call on the unreassigned local variable of a stock six-int BlockPos.betweenClosed enhanced for loop to the target's native Vec3.atCenterOf. It does not change the six bounds or how often they are evaluated. It requires the exact original and target native method owners and overloads, and matches the complete Java source and staged graphs. Arbitrary position receivers, subclasses, reference rebindings, delayed captures, and arbitrary iterators remain unchanged. No runtime, world change, or signing authority is involved.

Follow the closed workspace and reviewed manifest procedure in [reviewed biome keys](../forge1192-biome-native-keys/OPS.md), using header profile<TAB>PUBLISHER_1201_TO_FORGE_435_BETWEEN_CLOSED_CENTER and independent staged bytes. To rebuild the exact original compiler declarations from official Forge 47.3.0 stock installation:

    python3 derive-between-closed-compiler.py FRESH_SDK STOCK_47_3 JDK17_BIN FORGE_AUTO_RENAMING_TOOL_JAR SRGUTILS_0_6_2_JAR pack-version
    python3 close-between-closed-original.py STOCK_47_3 FRESH_SDK/composed-item-chunk-named-server-compile.jar FRESH_MODERN_TSV

The historical pack-version argument selects the same immutable 325-declaration server projection; it does not change a resource pack. Input and expected output pins are declared in the checked script. The resulting named JAR SHA-256 is 2803b835ec143ecd0618878c48a3861b9462aa8772c81603e2e5da8f3da7a23b. Target uses the existing exact named 17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b and the existing target-structure-tag role in the [target compiler instructions](../forge1192-structure-tag-key/OPS.md).

    python3 verify-between-closed-center.py /path/to/java "$MODPORTER_CLASSPATH" \
      FRESH_MODERN_TSV /path/to/target-structure-tag.tsv FRESH_OUTPUT

The replay runs the normal CLI, scoped qualified/import Port, Analyze, dry-run, same-name shadow, stage drift, reassignment refusal, and ordinary no-profile control. It does not start Minecraft. Independent tests of the true position APIs checked native mutable iterator class and identity reuse, 5,832 coordinate rows across 729 signed range slices, and an overriding subclass whose output differs and must not be rewritten. The tests say nothing about world generation, a mod's actual combat/world behavior, or source scopes where Position dispatch remains open.
