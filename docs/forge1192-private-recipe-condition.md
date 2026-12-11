# Forge 1.18.2 → 1.19.2: private recipe condition bridge

Forge 40.3.0's `ICondition.test(IContext)` default invokes `test()` without reading the context. Forge 43.5.0 instead requires the context overload and removed the no-argument interface method. The optional rule keeps the old concrete no-argument method and body, drops only the isolated Java `@Override` token that no longer applies, and adds the exact target override that delegates to it.

This is a source rule for a narrow case: a private static final condition implements only the exact stock interface and uses a private final nested serializer registered directly through `CraftingHelper`. The rule checks that allocations stay within the stock serializer flow and that serialization does not export the concrete condition. Public/inherited implementations, existing context methods, a detached serializer, nominal/reflection observations found in the covered source, and direct old no-argument calls through the interface are not rewritten. It does not make already compiled external callers of the deleted Forge interface method compatible or certify complete mod/client behavior.

Under `--experimental`, pass the following single JVM argument before launching the normal ModPorter command:

```bash
evidence=$(printf '%s\t%s\t%s\t%s' \
  "$OLD_ORDERED_SDK_TSV" "$OLD_TSV_SHA256" "$TARGET_ORDERED_SDK_TSV" "$TARGET_TSV_SHA256")
java "-Dmodporter.forge1182.privateRecipeConditionEvidence=$evidence" \
  -jar "$MODPORTER_JAR" port --experimental --from forge@1.18.2 --to forge@1.19.2 \
  --src "$SOURCE_ROOT" --out "$OUTPUT_ROOT"
```

Each manifest lists the actual named compilation classpath in resolution order, one line per JAR: lower-case SHA-256, a tab, then an absolute canonical path. Put the accepted full official-mapped SDK role first (source Forge 40.3.0, SHA-256 `3ec96a2c0484fe8b9829c95c2c239cc9ea2a73e4629ee9739dff0bdf2f36d1b5`; target Forge 43.5.0, SHA-256 `17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`). Include the exact compilation dependencies; a plain SRG runtime or network-downloaded unverified projection is not substituted. Both whole source graphs must attribute, the target delegate must resolve back to the original body, and a refusal authorizes no writes in this rule. Use `--dry-run` for the same proof without applying.
