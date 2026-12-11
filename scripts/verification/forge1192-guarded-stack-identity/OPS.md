# Reviewed guarded native item identity

This explicit optional Forge 1.20.1 to Forge 1.19.2 route preserves the item identity comparison for two locally captured native ItemStack values. It only admits a native immediate early return on either empty stack before a negated ItemStack.isSameItem check on those same locals. An optional intervening int literal declaration is allowed; reassignment, field rereads and arbitrary calls in between are not. Both guard calls and comparison owners are attributed against exact original and staged Java graphs.

The target expression uses the native left.is(right.getItem()) and leaves the source guard and return value unchanged. It does not compare stack count, tag, or damage, and does not use the old static isSame, which has a different empty-stack contract. No recipe cost/selection logic, client behavior, default execution or compatibility runtime is modified.

Follow the closed Java workspace and reviewed manifest convention in [biome keys](../forge1192-biome-native-keys/OPS.md), with header profile<TAB>PUBLISHER_1201_TO_FORGE_435_GUARDED_STACK_IDENTITY. Rebuild the exact original compiler declarations from installed official Forge 47.3.0:

    python3 derive-guarded-stack-compiler.py FRESH_SDK STOCK_47_3 JDK17_BIN FORGE_AUTO_RENAMING_TOOL_JAR SRGUTILS_0_6_2_JAR pack-version
    python3 close-guarded-stack-original.py STOCK_47_3 FRESH_SDK/composed-item-chunk-named-server-compile.jar FRESH_MODERN_TSV

The historical pack-version argument selects the immutable 373-declaration compiler projection. Its SHA-256 is 524ec8f803eeb9997860e82ac234a65714845bdccf73ad59626cf9ae2fa0eaef. The target 43.5 mapped named artifact remains 17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b; reuse its target-structure-tag role from the [target compiler instructions](../forge1192-structure-tag-key/OPS.md).

    python3 verify-guarded-stack-identity.py /path/to/java "$MODPORTER_CLASSPATH" \
      FRESH_MODERN_TSV /path/to/target-structure-tag.tsv FRESH_OUTPUT

Ordinary replay exercises scoped Port, Analyze, dry-run, empty guard/field/assignment/owner/generation refusals, and unchanged no-profile behavior. It never starts Forge. Only for a genuinely new native input, the independent stock verifier accepts original or target:

    python3 verify-stock-stack-identity.py SIDE STOCK_INSTALL JDK17_BIN FRESH_OUTPUT --accepted-eula

The stock comparison checks real ItemStack same item with differing damage, tag and count, different items, independent empty stacks, and becoming empty. The old static isSame is deliberately confirmed as the wrong empty-stack alias. Game exits before world creation. These are comparison results, not an uncrafting menu acceptance or full recipe behavioral test.
