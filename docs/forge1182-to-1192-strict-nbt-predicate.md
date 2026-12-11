# Explicit strict-NBT predicate profile: Forge 1.18.2 → 1.19.2

This opt-in rewrites the disappearing Forge `NBTIngredient.of(...).test(...)`
to the native `StrictNBTIngredient` when attribution proves the operands originate from fresh ItemStacks allocated
over exact native `Items` fields and the ingredient instance is used only by the
immediately enclosing Boolean predicate. An inline stack or an unescaped local
stack may qualify. Local preparation is limited to straight-line, preceding
native `setTag` and `setDamageValue` statements in the same block as the returned
predicate. The rule leaves the preparation and original ingredient data
unchanged. Conditional writes, aliases, reassignment, captured stack references,
and concrete type use elsewhere refuse the explicit source transaction.

Brewing registrations, custom factories, subclassing, method references and
ingredient objects returned to or registered with other code are outside this
profile. The two stock serializers retain the same registered `forge:nbt` ID,
but native fixture parity does not make escaping concrete class identity
portable. Do not rewrite recipe JSON for this rule.

## Evidence and invocation

The historical authority is installed official Forge **40.3.10**. Rebuild the
one-class named `Items` projection and ordered historical manifest from that
distribution using JDK 17, Forge Auto Renaming Tool 0.1.22's bundled JAR, and
srgutils 0.6.2:

```sh
python3 scripts/forge1192_rebuild_strict_nbt_stock_items.py \
  "$NEW_OUTPUT_DIRECTORY" "$FORGE_40_3_10_SERVER" "$JAVA_17" "$FART_JAR" "$SRGUTILS_JAR"
old="$NEW_OUTPUT_DIRECTORY/raw-verified-attribution-classpath.tsv"
new="$REVIEWED_FORGE_43_5_0_TARGET_TSV"
evidence=$(printf '%s\t%s\t%s\t%s' \
  "$(sha256sum "$old" | cut -d ' ' -f 1)" "$old" \
  "$(sha256sum "$new" | cut -d ' ' -f 1)" "$new")

java "-Dmodporter.forge1182.strictNbtPredicateEvidence=$evidence" \
  -jar "$MODPORTER_JAR" port --from forge@1.18.2 --to forge@1.19.2 \
  --src "$MOD_SOURCE" --out "$OUTPUT" --experimental --offline \
  --dry-run --rule-report "$REPORT_JSON"
```

For the local preparation profile, use the same script and pass `ItemStack`
as the final argument with a separate output directory, `$STACK_ROLE`. Start the
historical manifest with the reviewed named `Items` row, then the reviewed named
`ItemStack` row, then append the installed 40.3.10 classpath rows from the original
manifest (without its initial named `Items` row). For a joint run with the
LivingDeath and LivingChangeTarget rules, append the historical manifest from
`scripts/forge1192_prepare_40_3_10_living_target_classpath.py` instead; it contains
the extra Forge loader/event roles. Use the resulting manifest with each
selected property so the original and target Java graph can be checked together.

Use canonical absolute paths. The target is the reviewed Forge **43.5.0**
named attribution classpath, described by ordered `sha256<TAB>absolute path`
rows. This historical projection is a scoped compiler aid, not a complete
named SDK, and is not interchangeable with other scope manifests. Check
`forge-typed-native-strict-nbt-predicate` in the rule report before applying.

The verified stock pre-world tests check exact JSON, matching item, damage and
share-tag readback, native brewing lookup, and byte-identical encode/decode
round trips within each release. The tool verifies the emitted Java against the
target role before atomic source replacement. These scoped tests do not certify
cross-version numeric wire registries, an entire mod, or gameplay/UI outside the
documented predicate.
