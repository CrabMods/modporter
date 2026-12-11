# Reviewed native sound-holder lookup

This explicit optional Forge 1.20.1 to Forge 1.19.2 reviewed profile only rewrites native registry fields in one closed private Holder<SoundEvent> lookup lineage. It verifies the original and staged complete Java input graphs and attributes all three native fields and methods to verified SDKs. The operations and their order are unchanged:

1. The sound registry looks up a value by the original location expression.
2. If present, the same registry finds the value's original ResourceKey.
3. If that Optional is present, the same registry invokes the native getHolderOrThrow. Otherwise the method returns the original null.

There is no unchecked cast, fallback, membership rewrite, new runtime, or change to default execution. A public lookup, unrelated key, shadow native owner, or escaped or differently typed lookup is not admitted. Arbitrary registries, Holder.Reference consumers, client playback, and whole-mod acceptance are not covered. The old sound field is deprecated; the profile neither hides that warning nor claims compatibility with a caller requiring -Werror.

Use the closed plain Java project and manifest convention in [reviewed biome keys](../forge1192-biome-native-keys/OPS.md), with the header profile<TAB>PUBLISHER_1201_TO_FORGE_435_SOUND_LINEAGE. Reuse the [structure-tag compiler inputs](../forge1192-structure-tag-key/OPS.md): the original structure-tag publisher projection and the matching modern-structure-tag and target-structure-tag closure roles. The original and target named artifacts have SHA-256 36299d272205a755a6ef122a88ad64443f2ec0896e6168d1ad82f2a2624717f1 and 17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b respectively. No signing authority is consumed.

    python3 verify-sound-lineage.py /path/to/java "$MODPORTER_CLASSPATH" \
      /path/to/modern-structure-tag.tsv /path/to/target-structure-tag.tsv /path/to/fresh-output

The replay creates fresh small Java fixtures and checks the ordinary CLI with opt-in Port, Analyze, dry-run, wrong key lineage, shadow native owner, stale staged graph, and no-profile behavior. It does not start Forge. Separate developer-scoped stock pre-world checks covered the real NamespacedWrapper: identity, missing ID returning null and unchanged location-indexed behavior in the presence of a foreign root. The foreign case is not admitted for writing. No game or whole authored provider result is implied.
