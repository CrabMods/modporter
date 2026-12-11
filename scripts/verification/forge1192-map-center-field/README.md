# Reviewed saved map center field reads

`PUBLISHER_1201_TO_FORGE_435_MAP_CENTER_FIELD` is an explicit, default-off
Forge 1.20.1 → 1.19.2 profile. The native public final primitive fields
`MapItemSavedData.centerX` and `centerZ` become `x` and `z` by changing only
the member token, authenticated on both complete Java graphs and exact member
spans. The native receiver and all evaluation stay in place. The planner
admits explicit `this` subject to actual paired owner proof, or a unique stable
method-root local initialized by the exact native `MapItemSavedData.load`.
It refuses ambient nullable receivers, reassignment, different owners,
mismatched staged bytes, and arbitrary source/SDK names.

Both original native constructors assign the first and second int directly
to center X and Z. Both native loaders read NBT `xCenter`/`zCenter`, create a
new native map instance and return that instance (never a null receiver).
No NBT codec, decorations, map rendering, source access transformers, or
arbitrary data conversion is changed. This is not a claim about full map
persistence. Authentic TFMagicMapData motivates the local load/read shape;
its subclass/access-transformer graph remains outside the stock envelope.

Run `verify-map-center-field.py <java17> <normal-cli-classpath> <modern-tsv>
<target-tsv> <new-output-root> [cases...]` with the existing ordered
`sha256<TAB>absolute path` format. The first target Java classpath entry is
exact genuine Forge 43.5.0 official-named
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.

The first original entry is the publisher-derived 1.20.1 named compile
projection `e7e1db696b7f290a8627c56c480d8d01f535377e5859a9eba22d19acfca909b5`.
Use the genuine server SRG
`cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2`.
Extract class entries under these prefixes: `net/minecraft/world/level/saveddata/maps/`,
`net/minecraft/world/level/saveddata/SavedData`, `net/minecraft/nbt/`,
`net/minecraft/resources/ResourceKey`, `net/minecraft/resources/ResourceLocation`,
`net/minecraft/resources/ResourceLocationException`. Archive in lexical
order, 1980-01-01, ZIP_DEFLATED default. Source projection hash:
`870db1737e75451d7ed53dd2e0449025fdcd370789db614c14208434a9058fec`.
Rename with genuine ForgeAutoRenamingTool 0.1.22-all
(`--threads 1`, original server and publisher deps as `--lib`), using the
existing SRG-to-official mapping
`9fde234239f3935d123001562044e0f1af40b9c4812d911b451cf95a96bbca06`.
No SDK or publisher classes are shipped with this rule.

Ordinary CLI demonstrates two local-load positive writes, four refusals
before output copy, and unchanged default and reviewed read-only analysis.
The ordinary-emitted reader also passes plain target javac
`-Xlint:all -Werror -proc:none`: genuine owner getfield X/Z, one call to
native load, same arithmetic. Unchanged source is refused by target
javac because the two new field names are unavailable.
