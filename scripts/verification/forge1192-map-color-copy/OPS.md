# Reviewed native scalar color after Properties.copy (Forge backport)

This optional rule changes a direct native scalar color setter on a
fresh Properties.copy receiver, using the matching old MaterialColor
constant. It keeps the argument to copy, downstream fluent behavior,
and other properties intact. It does not choose an old Material for
a bare modern Properties.of(), remove instrument/flammability traits,
change function-typed color logic, or migrate palette types in public
APIs. No runtime is installed and the profile is off by default.

See [the reviewed biome keys procedure](../forge1192-biome-native-keys/OPS.md)
for the closed plain-Java file inventory, source/target stage and reviewed
build envelope. The first row is
`profile<TAB>PUBLISHER_1201_TO_FORGE_435_MAP_COLOR_COPY`.

Use the official modern projection mode `map-color-copy` (316
declarations, SHA-256
`8fc719d5c0457181cc0d3dd7777f7c930f84426d345c72d46169f616983a9bd8`)
and compiler-path closer modes `modern-map-color-copy` and
`target-map-color-copy`. The target is the independently authenticated
official Forge 43.5 named SDK (SHA-256
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`).

    python3 verify-map-color-copy.py /path/to/java "$MODPORTER_CLASSPATH" \
      /path/to/modern-map-color-copy.tsv /path/to/target-map-color-copy.tsv /path/to/new-output

Two stock runtime witnesses preserve copy identity and all noncolor
instance fields for three palettes. Genuine two-side SDK evaluation
matched all 62 named palette constants at all four brightness levels
(packed ID plus RGB). This establishes the scalar setter, not a full
block, Minecraft client render, author mod, or removed Material API.
