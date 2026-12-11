# Reviewed canonical Forge ITEM TagKey construction

Use the existing `--route-rule-inputs` manifest under `--experimental`
with the explicit `profile<TAB>PUBLISHER_1201_TO_FORGE_435_ITEM_TAG_KEY`
on ordinary `port`. The default pipeline and the existing BLOCK/BIOME
analysis-only profile and its pins are not changed.

This admits one exact type-qualified
`TagKey.create(Registries.ITEM, location)` site in a closed Java root
with the exact reviewed ForgeGradle envelope. The target owner and field
are `Registry.ITEM_REGISTRY`. Both javac snapshots verify the native
canonical method and the `ResourceKey<Registry<Item>>` field. The
location expression stays byte-for-byte. Dynamic registry choices,
other roles, inherited value qualifiers, escaped extra references,
mismatched compiler pins, and stale source graphs are not admitted.

Build the compiler projections from the two actual official
`--installServer` trees, JDK 17, ForgeAutoRenamingTool 0.1.22 all-JAR,
and SrgUtils 0.6.2:

```sh
python3 derive-tag-key-item-closure.py ORIGINAL_OUTPUT FORGE_47_3_INSTALL JDK17_BIN FART_JAR SRGUTILS_JAR original
python3 derive-tag-key-item-closure.py TARGET_OUTPUT FORGE_43_5_INSTALL JDK17_BIN FART_JAR SRGUTILS_JAR target
```

The original 35-class projection SHA-256 is
`9472b2264b86c62239d219f84af729c3106e1c9cba5610ac7d3ec878970cf7da`.
The target 25-class projection SHA-256 is
`984eec010bf744797d13fe949c925441c24eb4f7d25f666133c978b071384153`.
The ordered manifest inputs are the relevant projection, the version's
exact DFU dependency and JSR305. These are scoped server-named Java
compiler inputs, not full joined ForgeGradle SDKs. No vendor binary is in
the repository.

```sh
python3 verify-item-tag-key-cli.py FRESH_OUTPUT JDK17_BIN BEFORE_CP AFTER_CP ORIGINAL_PROJECTION TARGET_PROJECTION ORIGINAL_DFU TARGET_DFU JSR305
```

The first real ordinary Port replay checked both direct import and
fully qualified independent fixtures, unchanged defaults, and target
javac plus bytecode for the authentic method/field and argument order.
Separate stock Forge Linux probes after Bootstrap and normal mod loading
confirmed the actual ITEM registry key, same-live-key identity, native
plain and hashed codec round trips, rejection of invalid tag inputs and
cross-role casts, and return before authentication or level creation.
Tag data loading, arbitrary holder behavior, and whole-mod strict are
not claimed.
