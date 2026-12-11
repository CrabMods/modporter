# 1.18.2 BiomeDictionary source attribution SDKs

This is a compiler authority choice for the existing explicit dictionary
route. It is not a shared-runtime artifact or a change to runtime admission.

The ordered original-source classpath manifest retains the publisher's
Forge 40.1.0 universal option. A complete, official-mapped Forge 40.3.0
compiler artifact is also admitted as the **first** manifest row if its
SHA-256 is:

`3ec96a2c0484fe8b9829c95c2c239cc9ea2a73e4629ee9739dff0bdf2f36d1b5`

Every manifest row is a SHA-256, a tab, then an absolute physical JAR path.
Use only one dictionary owner. All three class family members must come from
the exact authority; duplicate, replaced, extra or multi-release members
are rejected. The complete role contains the expected native Minecraft
classes and the legacy Forge biome event class used for original attribution.

The source proof is read-only. Given a JDK plus the ModPorter classes:

```sh
java -cp "$MODPORTER_CLASSES" \
  com.modporter.rules.forge1182to1192.TypedDictionaryProof \
  "$PROJECT/src/main/java" "$ORIGINAL_CLASSPATH_MANIFEST"
```

The proof's proposed import is not an authorized write by itself. A separately
reviewed shared compatibility runtime is still required by the normal route.
BiomeLoadingEvent scheduling, registry state, and game behavior are not
inferred from the source proof.

