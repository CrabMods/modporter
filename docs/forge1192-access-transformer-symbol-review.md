# Forge 1.18.2 → 1.19.2: review existing access transformers

This optional, read-only check compares a conventional `META-INF/accesstransformer.cfg` against authoritative source and target Forge SDK symbols. It does not add permissions, create an AT, rewrite the existing AT, or claim runtime activation.

Use the Forge 1.18.2 → 1.19.2 route with `--experimental` and provide the following JVM property before running normal ModPorter:

```bash
evidence=$(printf '%s\t%s\t%s\t%s' \
  "$OLD_NAMED_SDK" "$OLD_FORGE_SRG_TO_OFFICIAL" "$TARGET_NAMED_SDK" "$TARGET_FORGE_SRG_TO_OFFICIAL")
java "-Dmodporter.forge1182.accessTransformerEvidence=$evidence" \
  -jar "$MODPORTER_JAR" port --experimental --from forge@1.18.2 --to forge@1.19.2 \
  --src "$SOURCE_ROOT" --out "$OUTPUT_ROOT" --report "$REPORT"
```

The accepted roles are an independently verified complete Forge 40.3.0 named 1.18.2 JAR, its ForgeGradle SRG-to-official TSRG2 output, an independently verified complete Forge 43.5.0 named 1.19.2 JAR, and its ForgeGradle SRG-to-official TSRG2 output, in that order. Use absolute paths. These are SDK/mapping roles, not distributable game runtime binaries. The verifier checks each file against the reviewed platform input SHA-256; projections, same-name artifacts, unrelated mappings, and other versions are not interchangeable.

| Role | SHA-256 |
| --- | --- |
| Forge 40.3.0 named SDK | `3ec96a2c0484fe8b9829c95c2c239cc9ea2a73e4629ee9739dff0bdf2f36d1b5` |
| ForgeGradle 1.18.2 mapping | `17161b701085fa6cae3947c9aab68f00ce5aa6bedd184f7fdc8b95f991cb18fb` |
| Forge 43.5.0 named SDK | `17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b` |
| ForgeGradle 1.19.2 mapping | `9d8a44999f713d65954f535d2baf65707bb5f2307b56205fa9f1859a50cec2c7` |

An exact field or method directive is stable when both mappings and both actual classfiles agree on its owner, named member, descriptor, generic signature, and access flags (including the declaring class flags); declared method exceptions must also agree. This check does not attest behavior after a model reload, a call in a resource loader, or a changed game lifecycle. The review holds wildcards, class-only directives, non-Minecraft directives, duplicates, descriptor mismatches, and conflicting conventional resources. Neither a stable report nor a source checkout proves that ForgeGradle packaged the file or Forge applied it when launching the game; those are separate verification steps.
