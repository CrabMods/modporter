# Fabric Yarn H1: attributed Java and Gradle projection

This is a producer **subpass**, not the optional class-only diagnostic,
a wrapper-based build or a substitute for a released mod. It makes real
source edits inside the temporary producer workspace, reattributes them
against the target, and returns the draft **to the pipeline only**.
Missing API migrations or unrelated javac errors stay visible. No
incomplete project is exported and no artifact can reach hop two. To
export verified **source only**, see the separately gated
[runner export](YARN_INDEPENDENT.md#export-to-a-separate-loom-runner).

## Reproducible invocation

Use a trusted JDK 21, Python 3.11+, and the ordinary experimental Fabric
route. Keep all operator inputs private and outside the author tree.
Do not derive approval digests from an untrusted project.

```sh
args=(port --experimental --src "$SRC" --from fabric@1.20.1 --to fabric@1.21.1
      --fabric-sdk-lock "$LOCK" --fabric-h1-profile "$PROFILE"
      --trusted-fabric-h1-profile-sha256 "$REVIEWED_PROFILE_SHA" --dry-run)
modporter "${args[@]}"
# Only after review of the precise site, matching sources, and changed behavior:
modporter "${args[@]}" --fabric-h1-intent "$INTENT" \
  --trusted-fabric-h1-intent-sha256 "$REVIEWED_INTENT_SHA"
```

Unlike the earlier `--fabric-yarn-class-preflight`, this uses an H1
projection profile. Do not combine them. The existing official-mapped
[qualified profile](QUALIFIED_H1.md) still has its own producer, output
rules, code identity and constructor scope. A Yarn intent cannot authorize
its behavior, nor vice versa.

The profile is a JSON object with the following keys (`hud_clients` and `build_inputs` are optional):

- `schema`: integer 1; `kind`: `fabric-yarn-h1-inputs.v1`.
- `source_tree_sha256`: the reviewed `fabric.route.tree_digest` of the source,
  and `sdk_lock_sha256`: SHA-256 of the exact SDK lock bytes.
- `mappings`: an object keyed by `1.20.1` and `1.21.1`. Each is
  `{"path":"/absolute/input.jar","sha256":"<lowercase hex>"}` for the
  corresponding Yarn v2 archive, builds 10 and 3 respectively. Verify the
  independent digests against `fabric/yarn_h1.py`. Class names and member
  identities are checked by owner, intermediary symbol and descriptor.
- `hud_clients` (optional): both locally held, original client JARs keyed by
  `1.20.1` and `1.21.1`, using the same path/SHA-256 record as each mapping.
  Use the exact `HUD_CLIENTS` hashes. These are private resource inputs,
  not compile dependencies, published files or replacement server binaries.
- `build_inputs` (optional): reviewed files and mod coordinate pairs for the
  bounded single-project Gradle projection below. Omit this key for Java
  attribution alone.
- `inputs`: the isolated classpath roles of the qualified schema (same file
  specs). `tools` is the same ordered trusted toolchain. Here `old_api` and
  `new_api` are reviewed genuine **Yarn-named** API jars (including original
  version metadata). Keep private game files local. Verify the exact game,
  mapping, class remap and all additional API sources before pinning.
  `access_libraries` means the complete source support classpath including
  Loader 0.16.10 and its Mixin. `libraries` is the complete target support
  classpath including Loader 0.18.4 and its Mixin. Both API jars can include
  appropriately remapped dependency classes. No support jar may supply
  game classes. No project code runs on the rule tool classpath.

The pass currently qualifies single-project Java layouts only and assumes
no access widening. It requires clean source attribution under Java 17,
then uses Java 21 and the target classpath to check **each** recorded
binding. A different remapper's bytes for a reviewed class can require
fresh control-flow review. No author build, AP, network, game launch or
other loader conversion is run. The Gradle build graph is not inferred.

## Scope of the rules

- Rewrite plain validated literal `Identifier` construction to the throwing
  factory. The old nullable two-argument `.of` maps to `.tryParse`, not the
  identically spelled new throwing factory. Dynamic, decorated and unsafe
  uses stay out of scope. API migration does not establish that a resource
  still exists or has the same visual meaning.
- Rebind the tooltip marker and its original advanced/creative flags type.
  The new additional item context is **not** the renamed flags type.
  Retarget only qualified callback descriptors and the matching login
  callback's final additional parameter. Preserve callback bodies and
  reject ambiguous target bindings.
- For an exact empty text-content getter, return the singleton used by the
  target game's `Text.empty()`, not a copied literal or an arbitrary null.
- A special case **in game control flow**, not a mod-ID rule:
  the source `ItemStack.getTooltip` returns its mutable list at a single
  return; the target additionally returns an immutable empty list only
  for `!TooltipType.isCreative() && stack.contains(HIDE_TOOLTIP)`.
  For a qualifying mandatory client-only `@Inject(at=@At("RETURN"))`,
  the default is to **hold**. The report gives the exact UTF-8 bytes in
  `review` for this rule (`review_document_utf8`), with final newline, plus a digest.
  Only a reviewed exact document permits `@At("TAIL")`, binding the
  same mutable list on all ordinary and creative paths. This avoids
  mutation and downstream events on the new hidden path only; other
  mods can observe the absence of those callbacks. It is not blanket
  consent to infer from list emptiness, copy the list, change HUD
  visibility, or alter other selectors. The rule checks exact source,
  owner, method, application inputs, tool identity and both game bodies.
  Multiple sites, stale or changed documents, even a newly hashed one,
  cannot silently broaden the scope. Actual composability under third-party
  Mixins and event behavior still need real runtime verification.

## Closed play-S2C payloads

`play_s2c` joins a private (identifier, float) factory to every direct
server send and every static client registration, using the original javac
symbols. It is not a string replacement of packet class names. One or more
distinct literal channels may share the factory. An attributed channel
must have an unambiguous public constant in its owning namespace, a direct
one-float write and read, and one matching client-thread effect. For this
rule the ordinary client initializer first calls the unconditional
registration method. Both endpoints must be in the same main Java package;
the metadata must support both sides and already require Fabric API.
Alternative send paths, callbacks, conditional registration and observable
common static initialization are not covered.

The draft preserves the public identifiers, original send sites, all
conditions and state updates. The new packet class is selected by the
target API. The common entrypoint registers one codec per channel for
both sides, before the existing client initializer. There is no extra
`canSend` branch. Read a single big-endian float, retain the legacy 1 MiB
cap and discard the unread suffix previously ignored by the receiver.
A short payload still fails instead of defaulting to zero; rejection now
occurs during native typed decoding, not within a legacy raw handler.
Do not infer identical diagnostics, peer compatibility or disconnect
behavior from a codec test. Native Fabric schedules one `client.execute`;
the new listener does not add another. It reads the client, not an early
player snapshot, and invokes the same getter/setter on the client thread.
The tool checks the relevant SDK class fingerprints and target bindings.
An unreviewed SDK is not authorized by a source-level match.

`ATTRIBUTED` means only the source transformation was checked. `HELD`
means no part of this packet family was applied. The original metadata
is byte-preserved except for inserting a single common entrypoint;
the new file has a null `before` digest. The other witnesses under
`bindings` describe the *preceding* Java pass, so their offsets are
relative to its draft. Network `sites` use original source lines; handlers
and types are joined by `field`. Check the final tree and both endpoints
in a real game before promotion. In particular mixed peers, third-party
handlers, login ordering, transport error handling and integrated-server
behavior require runtime evidence. No native acceptance follows here.

## Binding more than one reviewed change

Read the entries in `review` by rule name. A single acceptance is the
**exact** `review_document_utf8` including its final newline. For two to
four separate acceptances, provide a canonical UTF-8 JSON document with
just these keys:

- `schema`: integer 1; `kind`: `fabric.yarn-project-intent.v1`.
- `basis_sha256`: the common basis in all accepted documents.
- `review_documents_utf8`: the exact strings, in tooltip / food / debug /
  HUD atlas order, omitting any rule not approved. No parsed-and-serialized inner
  document, extra key, duplicate rule or missing site is accepted.

Use the same encoding as `fabric.route.render_json` (sorted keys, indent
2, no ASCII escaping, one final newline). Upper bounds: 65,536 bytes per
entry, 256 KiB for the whole input. Supply its independently verified
SHA-256, not an inner hash. A partial acceptance does not authorize the
other scopes. The same source, SDK, profile and rule bytes must still
match. An old review cannot authorize a changed rule. No intent is
derived automatically from the author's files or a mod ID.

### Component-backed food (`fabric.yarn-food-component-values.v1`)

The pass joins a legacy two-field value type, its constructor, increment
getter, factory methods and callers using javac symbols. Inspect the
review's source sites, dynamic branch and caller list. Only this closed
family can opt in; lookalike fields alone are insufficient.

- Keep default values on the item prototype. Read eligibility, effects
  and effective fallback values from stack FOOD, including additions and
  removals. Retain dynamic precedence and event order.
- A component provides an **amount**, not a multiplier. Use that original
  amount in the increment getter, even for a nonzero amount at zero
  nutrition. The old multiplier field is a compatibility view:
  `amount / (2f * nutrition)`, or `0f` at zero. Float reconstruction is
  not guaranteed exact. Existing direct constructor calls keep the
  old formula. Equality and hash code still use the old public pair,
  so equal pairs may now carry different exact increments.
- This is not permission to alter display gates, health estimation,
  effect probabilities or event policy. In particular a zero-bar
  overlay may still be omitted by the author's existing logic.

### Debug visibility (`fabric.yarn-debug-raw-switch.v1`)

A raw F3 switch and visibility of the debug layer are different. For
one proven public early-return guard and its mandatory client-only
callback, append a client Mixin accessor for the raw target field. Keep
the original callback, including its order and mutable list, and the
raw-switch behavior of direct third-party calls. Do **not** substitute
`shouldShowDebugHud()`, which also tests HUD visibility.

One rendering difference requires separate approval: with F1 hiding
the HUD, a screen open and debug on, the target game no longer draws
the layer for that frame. It does not run the extra line via that
layer. Do not redraw the entire vanilla layer, change other selectors
or suppress direct calls. Actual accessor remapping, Mixin application,
third-party interactions and client rendering require separate checks.
No food, tooltip or debug review authorizes replacing removed textures.

## One list conversion, two positioned draws

A nonmandatory client-only renderer hook can appear to work with a bare
selector even though the target AP maps it to only the default-position
overload. `positioned_tooltips` records the external owner, method,
dispatch and two handler names found by attribution (not by mod ID).

- Require a private, optional, non-cancelling `HEAD` hook with exactly
  one indexed, in-place `Either.left(marker)` to `Either.right(data)`
  conversion. The marker's data must itself be both TooltipData and a
  TooltipComponent. No user callbacks, extra writes, guards, emission of
  events, other handlers or configurable Mixin plugins are copied.
- Check the actual old draw and both new bodies, including the mapping
  lambdas, collection type, marker identity, text wrap width, arguments
  and draw order. The new overloads must not call one another. Verify
  the target API's direct dispatch uses the same private final ArrayList
  on mutually exclusive paths and consumes the positioner only when
  non-null. Indirect calls by third parties are not covered.
- Preserve the existing handler and its optional policy, make its
  descriptor explicit, then attach the identical conversion to the
  second descriptor with an unused positioner argument. Preserve
  ordering and identity, including ordinary entries. Do not replace
  the original renderer, event subscriptions or positioning logic.
  Re-attribute both hooks. A held proof does not generate a sibling.

Only the pinned API, not third-party code outside that API, is examined
for the dispatch. A successful source proof is not evidence that an AP
wrote both remaps, that optional classes actually loaded, or that the
client drew a tooltip. Verify the refmap and both transformed bodies,
exercise the default and explicit paths with real list entries, and test
with and without the optional dependency before shipping.

### Removed HUD atlas (`fabric.yarn-hud-atlas.v1`)

This is a **separate project-specific acceptance** of a general transformer,
not a condition on a mod ID and not an implicit part of F3 compatibility.
An old SDK without supplied local client archives can still run the rest
of the producer. A detected sheet is then **held**, not replaced.

- Require the old literal `minecraft:textures/gui/icons.png` in a unique
  static final Identifier. Follow the attributed field (not its spelling)
  across the source set. The identifier itself, including its path, stays
  available; only witnessed uses can change. Each must be a standalone
  reviewed DrawContext overload, TextureManager bind, or RenderSystem
  channel-zero bind. Do not replace a mod's own sheet.
- Require 9×9 cells on the 256×256 sheet. Derive finite integer U/V sets
  from source constants, local arithmetic, conditional assignments and
  non-escaping private tables with data-only initialization. Check the
  cross product, including any conservative extra combinations. Dynamic
  coordinates, unknown cells, aliases, additional consumers, loop-carried
  writes and conflicting metadata/resources are not a partial match.
  This pass covers mixed or palette-bearing families only; direct-only
  artwork does not justify a new atlas type or image accessor.
- Review every caller, source line, invocation hash, cell, base sprite
  name, palette identity and derived output ID. The two real client
  archives are read locally. No game image is copied to the project.
  Alpha and transparent pixels must agree; each visible target RGB
  must have a single unambiguous source RGB. Use matching sprites as-is.
  Equal palette variants of the same base share a derived sprite. The
  review and digest also bind the generated helper, required client
  accessor, atlas source ID, both archive hashes and classpath profile.
- Prefer the installed readable old sheet, preserving the original UV
  call. A client resource reloader asks the texture manager to resolve
  it after vanilla reload. At each use, check the current manager entry,
  not a saved boolean or stale texture reference. If absent or missing,
  bind the native GUI atlas and draw the reviewed sprite at the original
  x/y, size and z, in the original order.
- Resolve the winning resource per reload, open **new** sprite contents
  through the native opener and translate only reviewed RGB keys before
  native animation and interpolation. Preserve unchanged/unknown colors,
  alpha and the contents' animation and GUI metadata (including nine-slice).
  Do not modify the shared base sprite. The bridge is registered in the
  project's client entrypoints, with a required client-only accessor to
  the matching sprite pixels. Add a new atlas source, never overwrite one.
- This is not visual equivalence for arbitrary modern resource packs:
  custom colors can weaken or change cues. Deliberate filtering, atlas
  overrides and third parties observing legacy draw/bind paths may differ.
  No visual exception applies outside the approved sites. Verify refmap,
  actual reload order, pack changes, both drawing paths and compatibility
  with other renderers in a running client before release.

## Single-project Gradle projection

If supplied, `build_inputs` extends the **same** H1 producer on its attributed
tree. It is covered by the private profile digest and therefore the exact
review basis. A new basis is not a reusable approval: compare each impact and
its sites before authorizing the new profile. Do not put pins, local paths
or operator approvals in a public sample project.

- `distribution`, `marker` and `implementation`: three separate external
  `{path, sha256}` records for a Gradle 9.2+ (9.x) binary ZIP, the
  `net.fabricmc.fabric-loom-remap` 1.14.x marker POM and its matching Loom
  implementation JAR. The selected SDK lock must match the distribution
  and the **authored** wrapper JAR. Retain the wrapper and launcher bytes.
  Verify that this wrapper honors the distribution checksum before use.
- `dependencies`: an array of `{before, after}` pairs. Each side contains a
  stable literal `gav` (group:artifact:version) and a `file` record for the
  original mod JAR. A classified file also requires a `module` record for
  its published Gradle metadata. Both ordinary external Java API and runtime
  variants must uniquely name that artifact and bind its digest. This does
  not prove actual variant selection. Verify exact publishers independently
  **before** pinning. Do not point this at the processed named API JARs.
- Bind each source dependency by group, artifact and literal or property
  version. Both ends must agree on Fabric ID and each descriptor must
  match its own pinned version. Only a delimited game token may change in
  the artifact name. Multiple roles can share one pair; role, include
  scope and exclusions are preserved. Unused pairs, stale source versions,
  unbound roles and unrelated module changes fail closed.

The rule handles a deliberately small Groovy grammar: one remapping plugin
and Maven publication, game-suffixed archive and descriptor versions, literal
main roots, supported repositories, Maven-coordinate declarations, a Java
compile task, `withSourcesJar()`, a package-filtered classified JAR, license
rename, explicit archives and a three-artifact publication. It preserves
author comments and task roles rather than regenerating a minimal build.
It updates the wrapper URL and checksum, selects Java 21 and the reviewed
platform and mod versions, and uses the typed base archive property for the
removed Gradle conventions. For Mixin registrations the projected Loom
configuration requests the legacy annotation processor explicitly with a
derived refmap name. It does not change Mixin compatibility levels, existing
pack metadata or descriptor predicates. A missing/ambiguous role is not an
invitation to drop sources, integrations, publications or resources.

`gradle_projection` is declaration evidence only. In particular, the
`primary_task` and `projected_primary_name` describe **expectations**. The
producer does not evaluate Gradle, resolve variants, read credentials, upload
or publish anything. It cannot establish the effective compile path,
transitive closure, processor output, distributable remap, launch or pack
compatibility. Verify those against the original task graph and its actual
outputs before considering handoff. In particular, do not substitute a
classified development JAR, an independently assembled test archive or a
publisher build for the real first-hop primary.

## Verification

- `python3 -B -m unittest discover -s scripts/fabric_tests` runs only Fabric tests.
- For a previously reviewed profile with one applicable tooltip site, use
  `python3 -B scripts/fabric_tests/native_yarn_h1.py --help`. The optional
  test checks isolated bundled CLI parity and refusal to publish; an
  unrelated package, same-name local type, rebound target owner and a
  modified game branch are control cases. The real SDK also checks an
  unrelated one-channel source, non-float or extra reads, side effects,
  conditional initialization, computed arguments and an unmatched call.
  With a multi-rule intent it also verifies rehashed tampering, partial
  scope isolation, exact attribution and client Mixin registration.
  For an applicable positioned pair, extra controls check a renamed
  source, unrelated side effects, indexing, registration and seven
  in-memory dataflow mutations. With the client pair, a small mixed-sprite
  control and unrelated texture check draw and hold behavior for malformed
  UV extents, unknown inputs, escapes and incomplete SDKs. Only local
  private inputs are used.
- A successful **plan** may contain nonzero target compiler errors. Read
  `target_javac_errors_without_processors`, `held_sites` and `remaining_gates`.
  This is not Mixin AP, working gameplay, a Loom build or Linux validation.

For eligible clean plans, [independent Yarn verification](YARN_INDEPENDENT.md)
can check compilation with Mixin AP, selector remapping and private packaging
without author build execution. It does not change these gates.
