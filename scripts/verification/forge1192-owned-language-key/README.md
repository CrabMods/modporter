# Reviewed owned ResourceLocation language key (Forge 1.20.1 → 1.19.2)

The explicit, default-off `PUBLISHER_1201_TO_FORGE_435_OWNED_LANGUAGE_KEY`
profile converts `id.toLanguageKey("prefix", "suffix")` to the exact
native legacy prefix operation followed by the literal suffix:
`(id.toLanguageKey("prefix") + "." + "suffix")`.

The original two-argument operation and the legacy one-argument operation
both call the same native no-argument key encoder. Only an explicitly
constructed exact native ResourceLocation, bound in the same execution
scope and not reassigned, is admitted. The compiler proves the original
and target native constructors and method overloads. The code preserves
the ResourceLocation constructor, its arguments, order of repeated calls,
and literal spelling. The profile refuses open receivers (including a map
callback parameter), a captured receiver created in a different execution
scope, dynamic affixes, anonymous subclasses, method references, and a
different staged source or SDK.

The two real title/author key calls model the locally created ID in
Twilight Forest's released MagicPaintingItem source; the portable
fixtures contain no author source or assets. This is key construction
only. No renderer, tooltip styling, translation content, or arbitrary
ResourceLocation subtype is migrated.

## Verify

Use the official 47.3.0 compiler closure
`75f7b1672c1877a32e0253582f810b8d89c185e97e8ae10c30379f8d92ababab`
(the existing verified PlayerTrigger dimension criterion compiler role)
and 43.5.0 named compiler
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.
Their ordered TSVs bind artifact paths and SHA-256. The original closure
is reproducible using mode `player-dimension-criterion` in the adjacent
biome compiler derivation.

Run `verify-owned-language-key.py` using the Java executable, ModPorter
classpath, both manifests and an empty output directory. It verifies
ordinary Port, Analyze, dry-run, the disabled default, and refusals
before output copy. Then run `verify-emitted-owned-language-key.py`
on the accepted output, using the matched official SRG game libraries
and maps. It independently compiles and remaps both shapes and exercises
their actual emitted bytes without starting FML or a world. The existing
legacy Forge deprecation on each original ResourceLocation string
constructor is retained and recorded, not hidden by a source edit or
blanket warning suppression.
