# Forge committed block round-trip (1.18.2 → 1.19.2)

This rule is not enabled by default. It is separate from registry-field renames,
block-state conversion, legacy ore sampling, and biome/datapack migration.

Provide ordered old and target compiler classpath manifests as UTF-8 TSV.
Each line contains the SHA-256 of one complete local JAR, a tab, and its
absolute physical path. The first row on each side must be the reviewed full
named Forge SDK for that side. Do not list the sound projection, server-only
SRG binaries, or another version of the SDK as the Forge role.

| Role | Exact SDK SHA-256 |
| --- | --- |
| Forge 1.18.2 named source attribution (40.3.0) | `3ec96a2c0484fe8b9829c95c2c239cc9ea2a73e4629ee9739dff0bdf2f36d1b5` |
| Forge 1.19.2 named target attribution (43.5.0) | `17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b` |

Bind the manifests through the existing opt-in JVM mechanism:

```sh
printf -v evidence '%s\t%s\t%s\t%s' \
  "$OLD_MANIFEST" "$(sha256sum "$OLD_MANIFEST" | cut -d ' ' -f1)" \
  "$TARGET_MANIFEST" "$(sha256sum "$TARGET_MANIFEST" | cut -d ' ' -f1)"
java "-Dmodporter.forge1182.committedBlockRoundTripEvidence=$evidence" \
  -jar modporter.jar port --experimental \
  --from forge@1.18.2 --to forge@1.19.2 --src "$PROJECT" \
  --dry-run --report block-round-trip.md --rule-report block-round-trip.json
```

The attributed old block must come from the immediately preceding local
assignment or initializer, using the same native Forge block registry. The
original null-check boundary is retained. The rule retrieves the canonical
resource key of that exact object, not the supplied alias or input text.
Arbitrary block values, intervening evaluation, and alternate registry owners
are not generalized here. The native witness covers construction and the
pre-level frozen registry, including one isolated alias snapshot and restore,
not concurrent registry remapping or arbitrary lifecycle stages. A refusal or failed complete target
source attribution prevents this transaction from writing. This does not
promise migration of an author's world loading or resource behavior.

