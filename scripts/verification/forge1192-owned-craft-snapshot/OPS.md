# Reviewed owned crafting grid snapshot

This explicit optional Forge 1.20.1 to Forge 1.19.2 profile only covers a final non-static CraftingContainer field directly constructed by the original stock TransientCraftingContainer(menu, width, height). The field is observed in its own lexical class through this.field. Its getItems snapshot must only be consumed by the existing stream/filter(nonempty)/toList/size chain. Other callbacks, delegated receivers, anonymous constructors, a caller-provided list, and escaped or live containers are not admitted.

The old stock CraftingContainer constructor and eager ordered shallow immutable list retain the original dimensions, references and storage order. The original filter and downstream operations are untouched. Compiler attribution checks the original and target native methods and the four generated java.base methods, not merely their textual names. Foreign or same-name source owners, mutable fields, arbitrary callbacks, Unicode escapes and stale staged content are refused. This scope makes no guarantee for unsynchronized cross-thread container mutation, whole menus, or recipe behavior. The default route is unchanged; it consumes no runtime or signing authority.

Follow the closed Java workspace and reviewed manifest convention in [biome keys](../forge1192-biome-native-keys/OPS.md), using header profile<TAB>PUBLISHER_1201_TO_FORGE_435_OWNED_CRAFT_SNAPSHOT. The compiler declaration artifact can be rebuilt from installed official Forge 47.3.0:

    python3 derive-owned-craft-compiler.py FRESH_SDK STOCK_47_3 JDK17_BIN FORGE_AUTO_RENAMING_TOOL_JAR SRGUTILS_0_6_2_JAR pack-version
    python3 close-owned-craft-original.py STOCK_47_3 FRESH_SDK/composed-item-chunk-named-server-compile.jar FRESH_MODERN_TSV

The historical pack-version argument selects the immutable 392-declaration publisher compiler projection and does not edit a pack. It produces ab9189cdae65eae48281832ec2ad28435d5bffa7c4aa195fe092ff21344927a2. The exact target named 43.5 artifact remains 17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b; reuse the target-structure-tag closure from the [target compiler instructions](../forge1192-structure-tag-key/OPS.md).

    python3 verify-owned-craft-snapshot.py /path/to/java "$MODPORTER_CLASSPATH" \
       FRESH_MODERN_TSV /path/to/target-structure-tag.tsv FRESH_OUTPUT

This ordinary replay does not start Minecraft. It covers two source forms and no-output Analyze, dry-run, defaults and preflight refusals. Only for a genuinely new native identity, the optional stock test driver can check one side at a time:

    python3 verify-stock-craft-snapshot.py original STOCK_INSTALL JDK17_BIN FRESH_OUTPUT --accepted-eula
    python3 verify-stock-craft-snapshot.py target STOCK_INSTALL JDK17_BIN FRESH_OUTPUT --accepted-eula

The stock test covers a 3-by-2 real grid, item identity and order, a nonempty count, immutability, preservation of old references after replacement, and exact mutation notifications at a pre-world stage. It does not validate live networking, client GUI behavior, or gameplay.
