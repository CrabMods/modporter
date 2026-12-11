# Reviewed native structure TagKey factory

The explicit opt-in profile translates only the native
`TagKey.create(Registries.STRUCTURE, id)` factory to use the exact old
`Registry.STRUCTURE_REGISTRY` declaration. The old and modern anchors
must be proven as `ResourceKey<Registry<Structure>>` from their real
compiler artifacts. User-supplied IDs and expressions, additional tag
roles and ordinary defaults are unchanged. No compatibility runtime or
owner authority is consumed.

Use the closed plain Java project and manifest procedure in
[the reviewed biome keys directory](../forge1192-biome-native-keys/OPS.md).
The header is `profile<TAB>PUBLISHER_1201_TO_FORGE_435_STRUCTURE_TAG_KEY`.
Select `structure-tag` for the official modern projection and the
`modern-structure-tag` and `target-structure-tag` compiler closer roles.
Modern SHA-256:
`36299d272205a755a6ef122a88ad64443f2ec0896e6168d1ad82f2a2624717f1`.
The older independently produced named SDK remains
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.
Existing entity-type single and grouped profile behavior is independent.

    python3 verify-structure-tag-key.py /path/to/java "$MODPORTER_CLASSPATH" \
      /path/to/modern-structure-tag.tsv /path/to/target-structure-tag.tsv /path/to/fresh-output

The optional separate stock phase verifier checks the role identity,
live interning, plain and hashed codecs, invalid input, and wrong-role
casts for the new exact factory before world creation. It is not
evidence of datapack membership, registered structures, placement, or a
whole authored provider.
