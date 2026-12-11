# Forge 1.18.2 → 1.19.2: committed enchantment namespace

This experimental rule changes the removed `getRegistryName()` call to
`net.minecraft.core.Registry.ENCHANTMENT.getKey(value)` inside a specific
first-action namespace test. It preserves the original stock vanilla-registry
iterator, the scalar `getNamespace()` call, the argument and evaluation order,
and the entire guarded body. It does not register anything or add a runtime.

The historical proof requires an exact stock enhanced-for binding, a constant
**non-Minecraft** namespace, and a private, unshared common-setup callback
registered on the genuine MOD event bus that queues the loop using
`FMLCommonSetupEvent.enqueueWork`. The 1.19.2 stock registry has an additional
vanilla enchantment, so a `minecraft` predicate, an `else` branch, or an
arbitrary action before filtering cannot share this proof. Arbitrary readers,
escaped identifiers, aliases, reflective or rebound callback paths, and
DataGen stream/filter phase remain out of scope. Any mixed unsafe finding
keeps the selected original-source transaction from partially writing.
A target javac attribution of the complete frozen Java graph checks the
same native symbol and source shape again before the atomic write.

## Rebuild compile roles and run

1. Install the official dedicated-server distributions for exactly Forge
   **1.18.2-40.2.0** and **1.19.2-43.5.0** in isolated installations. Use
   the matching official server distributions, patched SRG jars, Mojang
   official mappings, and the installer’s matching MCP merged mappings.
   This recipe expects preserved installer outputs; verifying that a launcher
   exists alone is insufficient. No third-party game bytecode is included here.
2. Obtain official ForgeAutoRenamingTool `0.1.22:all`, srgutils `0.6.2`,
   and JDK 17. Run this script once per side:

   ```sh
   python3 scripts/rebuild-forge1192-enchantment-key-sdk.py old \
     --install "$FORGE_40_2_HOME" --fart "$FART_JAR" \
     --srgutils "$SRGUTILS_JAR" --java "$JAVA_HOME/bin/java" --out "$OLD_SDK"
   python3 scripts/rebuild-forge1192-enchantment-key-sdk.py target \
     --install "$FORGE_43_5_HOME" --fart "$FART_JAR" \
     --srgutils "$SRGUTILS_JAR" --java "$JAVA_HOME/bin/java" --out "$TARGET_SDK"
   ```

   A patch-only old installation may use `--vanilla-inputs` for the
   separately verified identical 1.18.2 Mojang and MCP mappings. The script
   validates their bytes and the actual 40.2.0 patched package independently.
   Each output contains a three-class attribution projection, a role receipt,
   and `raw-verified-attribution-classpath.tsv` with physical absolute paths.
   This is not a complete named SDK. The production admission additionally
   requires the expected Forge, FML and EventBus class origins and order.
3. Pass an explicit JVM property plus the ordinary experimental route. Bind the
   two manifests by SHA-256; do not edit either file after hashing.

   ```sh
   old="$OLD_SDK/raw-verified-attribution-classpath.tsv"
   target="$TARGET_SDK/raw-verified-attribution-classpath.tsv"
   evidence="$(printf '%s\t%s\t%s\t%s' "$old" "$(sha256sum "$old" | cut -d' ' -f1)" \
     "$target" "$(sha256sum "$target" | cut -d' ' -f1)")"
   java "-Dmodporter.forge1182.committedEnchantmentKeyEvidence=$evidence" \
     -jar "$MODPORTER_JAR" port --experimental --offline \
     --from forge@1.18.2 --to forge@1.19.2 --src "$ORIGINAL_PROJECT" \
     --out "$NEW_PROJECT" --rule-report "$RULE_REPORT"
   ```

The rule is absent without the property and experimental route. The native
evidence covers dedicated-server common setup and the pre-level registry
boundary, including genuinely unbound objects and the extra target vanilla
entry. It does not prove GUI, saved-world paths, open DataGen callbacks, or
arbitrary third-party registry mutations.
