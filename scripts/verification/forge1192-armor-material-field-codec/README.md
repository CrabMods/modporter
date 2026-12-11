# Reviewed native ArmorMaterials codec field (Forge 1.20.1 → 1.19.2)

The explicit, default-off `PUBLISHER_1201_TO_FORGE_435_ARMOR_MATERIAL_FIELD_CODEC`
profile backports the exact native `ArmorMaterials.CODEC.fieldOf("…").forGetter(…)`
shape inside a direct static `RecordCodecBuilder.create` initializer. It retains
the field name and getter lambda unchanged. The rewrite inserts a private,
source-local helper called at the original codec lookup site, not a new eagerly
initialized static field, packaged runtime, or global codec.

The legacy helper uses the native string and ordinal resolver codecs selected
by native compressed operations. The seven stock names, including
`chainmail` rather than the enum identifier `CHAIN`, and their ordered ordinals
are preserved. This profile does not replace the public `EnumCodec` type,
`byName` methods, arbitrary codec identities/reflection, effectful field names,
multiple uses, exposed aliases, or alternate use sites. It does not port
armor materials, trim, loot gameplay, or loading generally. The original
Aether gloves loot modifier prompted the shape; the fixtures are independent.

## Replay

Use the published source artifact and provenance recipe from
[restricted armor slot verification](../forge1192-armor-slot-accessor/README.md)
with source SDK digest `31c34f58a47f92d2c364a5093da4f81b6555292e925e1e35a0782b8d5f5f9fc5`.
Use official named target SDK digest
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.
Their respective native Mojang DFU artifacts are bound by digest as well:
`6e38e9fc5404be7e45189aa14ca6058bc85df20d6760a212b6d48e666abf0fef`
(6.0.8) and `d1990b4801ee970f211dd507d0f7f299e86af36f6330da83cfba87a8ddf4076d`
(5.0.28). The manifest is ordered SHA-256, tab, absolute physical path.

Run `verify-armor-material-field-codec.py JAVA MODPORTER_CP MODERN_TSV LEGACY_TSV FRESH_OUTPUT`
for ordinary Port, read-only Analyze/default, and pre-copy refusals. The
`verify-emitted-armor-material-field-codec.py` verifier independently
compiles the original and emitted source, remaps them to their exact stock
publisher runtimes, and observes native record JSON, compressed ordinals,
round trips, failures and the original short compressed input exception.
No Forge game, client, or world is needed.
