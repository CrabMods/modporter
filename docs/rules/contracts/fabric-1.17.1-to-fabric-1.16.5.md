# Fabric 1.17.1 to 1.16.5 review

This experimental PROTOCOL_V1 component uses the [pipeline inventory](../pipelines/fabric-1.17.1-to-fabric-1.16.5.json)
and a route-bound `modporter.sdk-pair.v1` lock. The component convention creates
the service descriptor from `providers`. The reverse projections are for review
only. There is no executable forward edge.

## Evidence required for a conversion

Each SDK must contain named Minecraft classes and its matching `version.json`.
Supply the full compile classpath, including exactly one
`yarn-<version>+build.<n>-v2.jar` with intermediary and named Tiny v2 columns
and one Fabric Loader. The target profile pins Loader 0.16.14, Loom 1.8.13
and Gradle 8.10.2. A build using Fabric API needs both matching aggregate
artifacts and the named libraries that its sources use.

The [NBT table](../../../backends/fabric-1.17.1-to-fabric-1.16.5/src/main/resources/routes/fabric1171to1165/nbt-types.tsv)
lists candidate pairs for compound, element and list types. A particular Yarn
build can use different names. Activate a pair only when the two mappings agree
on one intermediary identity. ItemStack get, get-or-create, set and subtag calls
additionally need the same intermediary member and descriptor on both sides.
A type relationship alone never licenses a method rewrite.

The Java 16 compiler attributes the entire source set with processors disabled.
Only resolved name tokens may change. The Java 8 compiler checks the planned
project in memory, including the translated positions, owners and signatures.
A same-named local class or parameter keeps its own binding. A new target name
that resolves to a nested class blocks the migration even if Java accepts it.
The Java 8 helper for `Objects.requireNonNullElse(a, b)` evaluates both arguments
once in source order and checks the second for null only when the first is null.
Only a type-qualified ordinary call can use the helper.

## Limits and verification

* The build grammar covers one Groovy Loom module with explicit Java 16
  settings and literal or directly property-bound coordinates. Reject computed
  DSL, version catalogs, other source sets and unverified plugins or dependencies.
* Exact 1.17.1 dependencies become 1.16.5. Bounded 1.17.x requirements become
  `>=1.16.5 <1.17`. A present pack must declare numeric format 7.
  Other supported resources are PNGs and language JSON. Datapacks, Mixins,
  access wideners and embedded mods need separate review.
* Reject records, binding patterns, missing Java 8 APIs and unavailable target
  symbols, including 1.17-only entities. No textual substitution covers a
  failed binding. Every planning refusal returns zero changes and leaves
  project files untouched. Installation checks preimages, replaces files
  atomically one at a time and restores backups on a later move failure.
  This does not provide crash atomicity across multiple files.
* The JUnit fixtures use synthetic, digest-locked SDKs. The component smoke
  runner prepares real Loom classpaths through the ZIP, compiles the source, ports it offline and
  checks the remapped mod and class release. Catalog checks alone establish
  neither JVM execution nor native acceptance. Real-mod and runtime matrix
  results remain separate from component smoke.
