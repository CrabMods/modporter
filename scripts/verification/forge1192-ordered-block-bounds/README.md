# Ordered native AABB corners (Forge 1.20.1 → 1.19.2)

The explicit, default-off `PUBLISHER_1201_TO_FORGE_435_ORDERED_AABB_BLOCKPOS`
profile replaces certain direct local variable initializers using
`BlockPos.containing(box.minX, box.minY, box.minZ)` or the ordered maximum
corner. It stages exactly three double field reads in the same caller, in
the same order, before the legacy `BlockPos(DDD)` allocation. Moving the
reads directly into `new` would permit native class initialization before
the reads, including before an original null field access. No helper call,
runtime library, or additional field evaluation is introduced.

A bounded extension also accepts an integer literal plus/minus offset on a
native corner field and the form `Math.ceil(field +/− literal) +/− literal`.
The exact arithmetic expression is copied byte for byte; it is not simplified.
When ceil is present, an independent two-sided javac oracle additionally
requires the exact invocation to resolve as static `java.lang.Math.ceil(D)D`
in `java.base`, with the owner type as qualifier. For an outer addition/subtraction the offset may also be an explicit
`this.field`, but only if both Java attributions bind to a private
nonstatic nonvolatile `int` declared in that same source class. Each
read stays live in the original caller; mutable values are not cached,
copied across corner computations, or assumed constant. This closure
does not include implicit fields, inherited fields, other receivers,
boxed fields, or arbitrary calls. Foreign Math, numeric casts, and
floating offsets remain outside the profile.

Admission requires a single standalone Java declaration in a block, a
preceding AABB local or direct method parameter, matching native binary
field owners on both immutable compiler classpaths, the exact legacy
constructor descriptor, the complete reviewed Java/build graph, and an
independently staged byte-exact target. Deferred or anonymous owners, fields
used as receiver instead of a local, mixed boxes, renamed/reordered axes,
arbitrary computations, comments in the replaced call, and unresolved
additional selected uses are not admitted. This does not normalize other
coordinate APIs or unrelated overloads and does not claim whole authored
files compile. The genuine Aerbunny raw lower/upper corners and the integer expansion and
ceil in AetherBossMob, and the mutable private offsets in SunSpirit motivated these shapes; the portable fixture contains no author content.

## Replay

1. Use the original verified Forge 47.3 official server mapping at
   SHA-256 `9fde234239f3935d123001562044e0f1af40b9c4812d911b451cf95a96bbca06`.
   Run `derive-ordered-aabb-closure.py JDK_BIN FORGE473_INSTALL FART MAPPING FRESH_OUT`
   to reconstruct the one-class named proof JAR
   (`a7f17ba752d4716ea884a061fc7f1b1727c1f04902ae9b810ffd1b04beaf7fc6`).
   No publisher class bytes are included here.
2. Prepend its digest/path line to the ordered compiler manifest for
   [owned crafting snapshot](../forge1192-owned-craft-snapshot/OPS.md).
   The next original entry is the verified closure
   `ab9189cdae65eae48281832ec2ad28435d5bffa7c4aa195fe092ff21344927a2`;
   use the exact named target closure
   `17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.
   Both manifests contain SHA-256, tab, absolute physical path.
3. Run `verify-ordered-block-bounds.py JAVA MODPORTER_CP MODERN_TSV LEGACY_TSV FRESH_OUTPUT`
   for ordinary Port, Analyze, dry/default, and pre-copy refusal checks. Run
   `verify-emitted-ordered-block-bounds.py` with the same manifests and
   ordinary output for strict independent javac, actual SRG remapping and a
   small publisher Minecraft JVM check of three corner pairs and the original
   first-field null failure. No Forge game process, client, or world is needed.

For the separate arithmetic delta, run
`verify-ordered-bounds-arithmetic.py JAVA MODPORTER_CP MODERN_TSV LEGACY_TSV FRESH_OUTPUT`.
It invokes normal Port for simple and explicitly qualified Java Math and
verifies refusal before output for an authored shadow Math, a dynamic call,
a floating constant, and a reordered corner.


For live offsets, use `verify-owned-int-bounds.py` with the same launcher,
ModPorter classpath and ordered SDK manifests. The newly emitted output
can independently run through `verify-emitted-owned-int-bounds.py`
using the same arguments as the stock verifier. It exercises three
mutations of private offsets and the original first-field null read.
This is not a full boss/content compile or game run.
