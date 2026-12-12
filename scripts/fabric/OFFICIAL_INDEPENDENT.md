# Independent common + Fabric H1 build

This is an **opt-in private diagnostic** over [the official-named Java
stage](OFFICIAL_COMMON.md). It does not create a Gradle handoff, launch
a game, modify the SDK, download dependencies, evaluate build scripts,
invoke other loaders, or substitute an upstream port. The original
project and downstream Loom gate remain independent.

## Exact invocation

Use Python 3.11+ on Linux with a trusted JDK 21 as `JAVA_HOME`. Keep
the source, output, profiles, logs and review files separate. Start from
a previously verified Java projection and its original review:

```sh
build=(python3 -B scripts/fabric_official_independent.py
       --src "$ORIGINAL" --lock "$SDK"
       --profile "$PROFILE" --trusted-profile-sha256 "$PROFILE_PIN"
       --intent "$INTENT" --trusted-intent-sha256 "$INTENT_PIN"
       --projection "$VERIFIED" --trusted-projection-sha256 "$VERIFIED_PIN")
"${build[@]}" --preview-assets > assets-preview.json
# Inspect the entire diff, constraints and external item tags. Independently
# approve and pin a packaging recipe ONLY if the behavior is acceptable.
build+=(--packaging "$RECIPE" --trusted-packaging-sha256 "$RECIPE_PIN")
"${build[@]}" --out "$FRESH"
# Optional: reuse only exact independently retained evidence.
"${build[@]}" --out "$FRESH" --reuse-receipt-sha256 "$RECEIPT_PIN"
```

The preview is a read-only review of source resources, metadata,
descriptor expansion and intended module paths. It requires the accepted
Java scope but does **not** replay the Java stage or certify the SDK or
module binaries. Review the actual original tree too: client JSON, images,
services, license texts and third-party metadata can affect behavior.
A reviewed packaging JSON object must have exactly these fields:

* `schema`: integer 1; `kind`: `fabric-official-independent.v1`.
* `source_tree_sha256`: original scanner digest in the accepted projection;
  `projection_sha256`: the hash of its exact **raw bytes**.
* `rules_sha256` and `resource_review_sha256`: approved implementation
  and asset review from preview. The chain also binds the user-reviewed
  Java scope, SDK lock and profile. New inputs require a new review.
* `source_date_epoch`: integer UTC seconds from the chosen source revision,
  used for both manifest times and reproducible ZIP entries.
* `tools`: absolute, independently held file paths keyed by `client`,
  `client_mappings`, `intermediary`, `mapping_io`, `tiny_remapper` and
  `extensions`. Use the official 1.21.1 client/raw mappings, Fabric
  Intermediary v2, mapping-io 0.8.0, Tiny Remapper 0.12.0 fat JAR
  and Fabric Mixin Compile Extensions 0.6.0. The independent producer
  enforces the published byte pins, not a version label.
* `modules`: absolute file paths for `cardinal-components-base` and
  `cardinal-components-entity` 6.1.2 and `spectrelib` Fabric 0.17.2+1.21.
  All three original intermediary JARs are embedded byte-for-byte in
  source declaration order. Retain their children, not a flattened
  or renamed set. These dependency identifiers describe a supported
  classpath, not the identity of the project being converted.

Do not commit private approvals, mod files, client data, module JARs,
mappings, generated archives or unsubstituted machine paths. The exact
scope and output are **not** a public release or redistribution license.

## Rules and limits

* A cold build re-runs the approved Java stage, including old and target
  compile checks and the real transitive-access projection. Require the
  same intermediate source and byte-identical report. Compile common
  and Fabric sources together as declared, with only the pinned Mixin
  processors. Compare emitted names with both processor-free compiles.
  Reject unknown or duplicate output. Never use source-supplied processors.
* Derive named → intermediary Tiny from the pinned raw game, official
  maps and Intermediary. It must match the reviewed inherited table.
  Remap only project classes. Check type/member references against the
  raw game, then derive Mixin mappings independently from both class
  sets and SDK methods. This subset handles instance callbacks at HEAD,
  TAIL and one exact named invocation (including AFTER), inferred field
  setters, shadows and unique fields. Reject unsupported selectors,
  competing targets, incomplete AP maps, mismatched signatures, and
  unauthenticated owners. Compiler linkage is not runtime weaving.
* Consume direct source resources, common resources, licenses and the
  declared root documents. Preserve client texture bytes, language keys,
  model/atlas JSON, other authored client JSON, service descriptors and
  custom component IDs. Validate PNG framing, not decoding or visuals.
  Both required Mixin configurations use Java 21 and one generated
  nonempty refmap. Expand string properties without executing templates.
  Mark the version as an independent build, not a new upstream release.
  Require Minecraft 1.21.1, Java 21 and the external Fabric API baseline
  0.104.0+1.21.1 (Loader minimum 0.15.11 from that API). Compilation
  uses the reviewed Loader 0.18.4; no broader runtime matrix is certified.
* A dual content pack has one pack.mcmeta. The 1.21.1 client specifies
  resource format 34 and data format 48. Use format 34 and the inclusive
  interval 34–48, only on this exact Minecraft target. Do not add support
  for intermediate game versions. A filter, feature or overlay requires
  separate treatment and is refused here.
* Move recipe, advancement, loot-table and block/item tag **directories**
  to their singular names, not arbitrary words: parent keys such as
  `minecraft:recipes/root`, loot `blocks/`, rewards, and tag identities
  survive. Crafting result `item` becomes `id`, with explicit original
  count or the default of 1; ingredients keep `item`/`tag` and nested
  alternatives. Preserve pattern spaces, groups and slot order. Convert
  inventory-change item predicates to holder keys, lists or `#tag`;
  keep requirement groups and rewards. `copy_name` from `block_entity`
  remains registered and reads `Nameable.getCustomName()`; it is not
  equivalent to copying a component from an unrelated implementation.
  Preserve supported loot and tag files byte-for-byte.
* Do not rename public item tags, silently broaden accept sets with an
  alias, synthesize an ingredient, or silently remove an optional recipe.
  Report references without a project definition even when another pack
  may supply them. The target ingredient tag lookup uses getTagOrEmpty.
  No guarantee about third-party pack contents, registry validity or
  successful DataGen/resource reload follows from this static review.
* Resource review and the archive are deterministic over the pinned
  inputs. Exact reuse verifies physical control files, tools, dependencies,
  implementation, JDK and runtime, archive bytes, log inventory and
  receipt. Extra/missing outputs or changed inputs fail closed. A new
  build publishes one fresh directory atomically and never overwrites.
  A success says `INDEPENDENT_INTERMEDIARY_ONLY`: no effective Gradle
  graph, Loom, H2, Knot, gameplay, packet exchange, server or Linux
  Candidate/Headless gate is certified.

Run `python3 -B -m unittest discover -s scripts/fabric_tests` for the
Fabric-only controls. Use the exact commands above for real SDK evidence.
