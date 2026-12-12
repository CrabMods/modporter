# Named userdev resource contracts (Forge 1.18.2 → 1.19.2)

This is a separate opt-in for the ordinary experimental route, not an
addition to the historical projection allowlists. It supports an intact
Java module with mixed, not-yet-ported dependencies. The entire graph
must bind on the old API before **and after** these edits. The target
proof is per member, not a successful target compilation of the project.

## Scope

* `forge-named-constant-resource-factory` changes the exact construction
  prefix of an external ResourceLocation(String, String) with canonical
  literal or compile-time static-final string arguments. It supports field
  initializers, nested expressions and return sites. It never inlines,
  caches or combines allocations. The userdev binaries must implement
  fromNamespaceAndPath by passing those same arguments to that constructor.
  A single-string constructor is **not** this rule. An observable qualifier,
  anonymous constructor, dynamic pair or unpreservable prefix blocks the
  transaction.
* `forge-named-stock-sound-location` changes the getter token only in a
  direct, type-qualified stock SoundEvents field's
  `getRegistryName().toString()`. The existing bytecode catalog verifies
  the registration factory, individual field initialization, common
  value, location projection and string construction. It does not infer
  aliases or unregistered sound identity. A returned ResourceLocation,
  a value-qualified field or any other registry is not eligible.

Both rules share one immutable Java snapshot. Each accepted source span
has its own rule identifier and position; installation uses just one
image per changed file and the existing atomic writer. All source
bindings, manifest contents, compiler files and source fingerprints are
rechecked. A source declaration in a platform or vendor namespace cannot
substitute for an SDK. Generated data need not be deleted: only regular
resource data under src/generated/resources/assets or data (JSON, mcmeta,
PNG and Ogg), and the old generator cache ledger, are admitted there.
Generated Java, symbolic links, mixed-language source trees and extra
compiler profiles that intersect these edits are refused.

## Inputs

Pass the JVM property `modporter.forge1182.namedResourceEvidence` as four
tab-separated fields: historical manifest SHA-256, historical manifest
absolute path, target manifest SHA-256, target manifest absolute path.
Each manifest is UTF-8 with LF endings. A row is the lower-case SHA-256,
a literal tab and the physical absolute JAR path. The same values are
used for Analyze and Port. Do not commit manifests containing local paths.

The exact historical and target ForgeGradle 5.1.77 named compile
classpaths are, in actual resolved order, the reviewed 40.3.0 (84 files)
and 43.5.0 (101 files) releases. NamedResourceClasspath pins the leading
SDK and the digest of each complete ordered list of SHA-256 values
(each followed by LF). Neither a runtime graph nor a differently built
SDK is interchangeable. Optional, paired extras follow the stock graph:
CraftTweaker 9.1.140 → 10.1.56, then JEI 9.7.0.195 → JEI 11.81.0.1103
common and Forge APIs. Each pair may be absent; no arbitrary suffixes or
implicit launches. The test JVM takes the two file paths in
`modporter.test.namedResourceOldManifest` and
`modporter.test.namedResourceTargetManifest`.

The separate native data-layer witness evaluated the common 1,203
stock fields, including reverse registry lookups, and verified fresh
allocations. This proves neither audio playback nor that a project with
other still-obsolete APIs is ready for a target build.

