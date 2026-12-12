# Attributed client UI projection for Yarn H1

This optional pass extends [the local list pass](YARN_LIST.md) over an
entire client source tree. It is **not** automatic from a successful
list diagnosis. The default is review only. It does not execute authored
code or change an author's tree, invoke Gradle or processors, export a
project, authorize hop two, or produce a Linux or visual receipt.

Use the same externally pinned H1 input schema and revisions as the list
pass, except:

* `kind` is `fabric-yarn-ui-inputs.v1`. The source API uses the same
  reviewed matrix classes. The target classpath must contain the
  published JOML 1.10.5 JAR (`MATRIX`), without a second matrix owner.
  Both classpath orders must produce **identical** edits and witnesses,
  with zero target attribution errors. The old diagnostics command
  remains independent. Classpath order is not a runtime compatibility claim.
* The target Loader 0.18.4 supplies its own pinned MixinExtras 0.5.0
  nested library. The classpath includes its classes for attribution;
  no processor runs. No second MixinExtras owner is accepted.
* There must be one mandatory unambiguous client mixin config with
  `defaultRequire: 1` and no plugin, parent, explicit refmap, common or
  server mixins. Generated accessors live in that package; non-mixin
  helpers are in a distinct sibling package. An occupied namespace,
  prior access widener or overlay drift refuses this pass.

With a trusted JDK 21 and the pinned inputs:

```sh
python3 -B scripts/fabric_yarn_ui.py --src "$SOURCE" --lock "$LOCK" \
    --profile "$PROFILE" --trusted-profile-sha256 "$PIN"
```

The result `REVIEW_REQUIRED` exposes the exact UTF-8 review text
(`review_document_utf8`, including its final newline) and a digest.
Review the source, affected files, owners, UTF-16 source offsets, actual
decisions and required manual checks. If approved, supply those exact
bytes **outside the project** and an independently trusted approval hash.
Do not auto-approve the generated proposal or use a project's own hash.
The digest binds the whole input and draft, both SDK and operator
profile, implementation and templates, exact method and field sites,
insertion offsets, selected helpers, resource edits, and native method
flags. Stray keys, stale locations, changed scripts or newlines require
a fresh review. The optional command pair is:

```sh
python3 -B scripts/fabric_yarn_ui.py --src "$SOURCE" --lock "$LOCK" \
    --profile "$PROFILE" --trusted-profile-sha256 "$PIN" \
    --intent "$INTENT" --trusted-intent-sha256 "$INTENT_PIN"
python3 -B scripts/fabric_tests/native_yarn_ui.py --src "$SOURCE" --lock "$LOCK" \
    --profile "$PROFILE" --trusted-profile-sha256 "$PIN" \
    --intent "$INTENT" --trusted-intent-sha256 "$INTENT_PIN"
```

Only the internal `fabric.yarn_ui.stage` consumer can receive the
approved intermediate. The command reports `INTERMEDIATE_ONLY`, never a
handoff. The second command also runs independent-package SDK controls
including an unpaired terminal draw, escaped builders, altered
scroll conditions and out-of-range UVs. No acceptance is implied.

## What changes and what to inspect

* Actual attributed widget overrides and native list subclasses need two
  method-level, non-transitive v2 access entries. Check exact owner bytes
  and method flags, execute Loader's class tweaker on private snapshots,
  then compare complete canonical classes against a copy with only FINAL
  removed from `ClickableWidget.render` and
  `EntryListWidget.getEntryAtPosition`. No game bytes enter the draft.
  Non-transitive is **not** instance isolation: access changes affect
  those loaded client classes. Recheck the final intermediary access
  file and actual Loader application at package validation.
* Preserve the terminal draw-to-callback handoff and the public builder
  and tessellator signature. Prove both ends, one terminal draw, complete
  groups, no alias escape, exactly three colour quads on the positive
  branch. Keep the zero path free of new work. Positive scroll accepts
  the prior ended builder and opens a fresh batch with the same allocator.
  Foreign, still-building, closed or pending work is rejected rather than
  drawing another batch. Third parties can observe the new builder
  identity or explicit rejection. Exercise foreign owners and the
  shader/flush order with a real render context before acceptance.
* Preserve authored background and draw order, list bounds, legacy
  callbacks, right-button and release semantics, narration owner, initial
  focus, option rows and resize. The six-tick caret projection uses a
  single MixinExtras expression hook restricted to the generated input
  subtype. The old public button callback remains behind a subclass
  adapting raw UV and disabled/hover state; it is not a generated GUI
  atlas name. The old tutorial toast gets a dedicated stable token.
  Exercise keyboard, mouse, scroll, focus, resize and visibility in-game.
* Prefer the installed old images on every draw. Otherwise use native
  dirt for the tiled panel and the native trial animation (different art,
  timing and override paths). For errors, the normal and highlighted
  32-pixel regions become separate native sprites. The default old
  19-pixel region at a 152-pixel texture scale was transparent, not a
  shrunken visible icon; keep hover and click active. The settings can
  be read separately, so mixed dimensions cannot throw or silently
  collapse into the usual cases. A cropped sprite on a pack with
  non-stretch scaling can use the native non-cropped path. No claim
  of pixel identity across packs, filtering or intercepted draw calls.
* A required grid injector retains the grid prefix only when the
  remaining old locals are demonstrably unused. Never lower its require
  count or trust a debug LVT alone. Keep the server-links button when
  the native nonempty-links variant has one feedback, one links and no
  report-bugs button. Use the existing full-width below layout for the
  replace style for that opening, and retain the authored icon path.
  Do not write config. Prior text reads can be observed by other mods.
  Other layouts do not gain this fallback. Verify the injected method
  body for missing-local error stubs, not just process exit status.
* The private descriptor preserves the author entries, contributors,
  custom metadata, incompatibilities and version placeholder. It binds
  the reviewed target game, minimum loader and Java, registers only
  used client helpers and names the access file. It is **not** proof of
  the authored release graph, remote Gradle scripts, mod dependencies,
  version expansion, license placement, remap, AP order or successful
  runtime. Those remain independent gates. No Windows step is executed.

For a separately approved private packaging experiment, see the
[independent UI verifier](YARN_UI_INDEPENDENT.md). Its output is never
a Loom result or a second-hop input.
