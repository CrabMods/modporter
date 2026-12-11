# Reviewed native entity-type TagKey factory

The opt-in profile translates only the explicitly qualified native
`TagKey.create(Registries.ENTITY_TYPE, id)` factory. It preserves
the second argument and all public entity tag types. The old native
`Registry.ENTITY_TYPE_REGISTRY` is checked as an authenticated nested
`ResourceKey<Registry<EntityType<?>>>` symbol, not just by field spelling
or type erasure. No external library or compatibility runtime is installed.

Use the reviewed closed Java workspace and manifest procedure in
[the biome keys directory](../forge1192-biome-native-keys/OPS.md).
The first line is `profile<TAB>PUBLISHER_1201_TO_FORGE_435_ENTITY_TYPE_TAG_KEY`.
The production default, earlier BLOCK/BIOME/ITEM profiles, mixed registry
roles, dynamic roots, and unclaimed tag providers are unchanged.

The separate stock runtime program in this directory checks the same
native entity-type resource key, live tag interning, plain/hashed codec
round trips, malformed inputs and cross-role casts for Forge 47.3.0
and 43.5.0 without opening a world. It cannot attest that datapack tags
are present or that any particular mod's provider has been migrated.

Use official producer mode `entity-type-tag` to build the 332-declaration
modern compiler JAR, SHA-256
`f586456bf8723029d237c5b8e40273a4eb6406a4d95f825ad568daf7bfffba0a`.
Select `modern-entity-type-tag` and `target-entity-type-tag` in the
compiler-path closer. The separately verified complete named Forge 43.5
compiler JAR remains
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.

    python3 verify-entity-type-tag-key.py /path/to/java "$MODPORTER_CLASSPATH" \
      /path/to/modern-entity-type-tag.tsv /path/to/target-entity-type-tag.tsv /path/to/fresh-output

For source-only revalidation of a fresh stock profile, pass `original`
or `target`, the matching stock server installation, JDK bin, a new
directory, and the EULA flag to the separate native script. Reuse prior
receipts for unchanged executable inputs rather than rerunning them.

## Grouped analysis

Use the separate header
`profile<TAB>PUBLISHER_1201_TO_FORGE_435_ENTITY_TYPE_TAG_KEY_GROUP`
for 2–8 changed Java files in one independently pre-staged graph.
All other files must match the original inventory. One compiler task
per side verifies all submitted type and method spans together; no
individual file can report a candidate if another planned file drifts.
The group supports ordinary Analyze and Port dry-run only. Ordinary
Apply is refused before the pipeline copies anything. It does not imply
an atomic multi-file writer or enable any other registry role.
The single-file profile keeps its existing ordinary write path.

    python3 verify-group-entity-type.py /path/to/java "$MODPORTER_CLASSPATH" \
      /path/to/modern-entity-type-tag.tsv /path/to/target-entity-type-tag.tsv /path/to/fresh-output
