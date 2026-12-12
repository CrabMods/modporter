# Independent checks for the reviewed Yarn UI intermediate

This separate, offline command replays [the attributed UI pass](YARN_UI.md)
and **privately** tests an explicit packaging decision. It does not run
the authored Gradle build, evaluate a remote script, infer Git tags, publish,
start a client, issue a handoff, or attest that a server or visuals work.
An independent archive is never a replacement for the actual Loom
`remapJar`, or a permitted input to hop two. Nothing here changes the
default pipeline, its admission checks or the earlier independent recipes.

## Inputs

Use a trusted JDK 21 via absolute `JAVA_HOME` on Linux, and ordinary
canonical paths. From the repository root:

```sh
python3 -B scripts/fabric_yarn_ui_independent.py \
  --src "$PRISTINE" --lock "$SDK" --out "$FRESH_OUTPUT" \
  --profile "$UI_PROFILE" --trusted-profile-sha256 "$PROFILE_PIN" \
  --projection "$ACCEPTED_REPORT" --trusted-projection-sha256 "$REPORT_PIN" \
  --intent "$APPROVED_INTENT" --trusted-intent-sha256 "$INTENT_PIN" \
  --toolchain "$INDEPENDENT_TOOLS" --trusted-toolchain-sha256 "$TOOL_PIN" \
  --packaging "$PRIVATE_RECIPE" --trusted-packaging-sha256 "$PACKAGING_PIN"
```

Keep all reviewed files and checksums independent of the source, the
producer output and each other. The projection is the exact UTF-8 JSON
returned by the approved UI pass, **not** its initial review request.
No exported tree or precompiled project classes are consumed. The tool
profile is the existing `fabric-yarn-independent.v1` toolchain: the five
local files in `fabric_yarn_independent.TOOLS` and an integer
`source_date_epoch`. The packaging document has exactly these fields:

```json
{
  "kind": "fabric-yarn-ui-packaging.v1",
  "scope": "PRIVATE_INDEPENDENT_CLIENT_CHECK",
  "ui_intent_sha256": "<independently approved digest>",
  "current_tag": "v1.2.3",
  "client_intermediary": "/absolute/local/loader-client-intermediary.jar",
  "modules": {
    "fabric-api-base": "/absolute/local/base.jar",
    "fabric-key-binding-api-v1": "/absolute/local/key.jar",
    "fabric-lifecycle-events-v1": "/absolute/local/events.jar",
    "fabric-resource-loader-v0": "/absolute/local/resources.jar",
    "fabric-screen-api-v1": "/absolute/local/screens.jar"
  }
}
```

The intermediary input is the pinned 1.21.1 Loader 0.18.4 client cache,
not the named API. It is used to **measure** two native access changes
and never packaged. Each module is the unchanged, individual intermediary
JAR pinned in `PINS` (Fabric API 0.116.7+1.21.1), not a similarly named
class folder, a full replacement API, or a downloaded target mod.

## Decision and limits

* The operator must verify tag and source identity separately and approve
  both exact controls. Only a stable `vMAJOR.MINOR.PATCH` is supported. The
  leading `v` is removed, the sole version placeholder is replaced and
  `+mc1.21.1.independent` is appended so this cannot be mistaken for an
  upstream release. The manifest independently labels this non-Loom.
* This is a deliberately reviewed **private classpath**, not a Groovy
  interpreter. The literal dependency block must declare the same five
  `includeMod` modules plus the loader, game, mappings and compile-only
  alternate loader. Reject sibling `.fabric-loader-local` and
  `.fabric-api-local` overrides: those may switch `modImplementation` to
  `implementation` even if inclusion is unchanged. Inspect remote scripts
  and any other author logic separately before approving the recipe.
  Publishing, sources, changelog, credential and external-service tasks
  are neither executed nor replaced. The alternate loader is not bundled
  and reversing its classpath position is **not** a Quilt launch.
* Re-derive the target named/intermediary mapping from the pinned official,
  intermediary and Yarn inputs. Measure the named and intermediary access
  overlays using actual Loader transformations. Compile every Java source
  in both loader orders with only verified annotation processors, explicitly
  MixinExtras before Sponge Mixin. Require matching classes, processor Tiny
  output and refmap bytes. Compiler diagnostics, omissions, collisions and
  unsupported bindings fail closed. The input tag, module list, source and
  all projection witnesses remain tied to the approved source.
* Check class/member references and derive both refmap views separately
  from the original and remapped classfiles, target SDK instructions and
  mappings. Only the reviewed getter, `ModifyArg`, grid-local `Inject`,
  expression modifier and single private long shadow forms are supported.
  A static descriptor, local-variable table and AP success do not establish
  a usable live Mixin frame. In a separate physical Loader check, inspect
  the resulting callback, modified calls and any `InjectionError` or
  missing-local stubs. Check the normal and server-links menus, clocks,
  render passes, resource overrides and third-party callbacks in a real
  client before making any claim about gameplay or visuals.
* Preserve the authored root license, translations, images (including
  high-contrast and programmer-art variants), entrypoints, compatibility
  declarations and custom data. Only the reviewed descriptor, new access
  declarations, nested-module registrations, refmap and explicit diagnostic
  version/manifest are assembled. Classpath dependencies, tools and game
  bytes are not copied wholesale.

## Evidence reuse

A fresh run writes one independent JAR, `independent-build.json` and
six logs to a **new** directory only on success. Pass the trusted receipt
digest as `--reuse-receipt-sha256` with the same existing output to verify
a cache hit instead. This rechecks physical inputs, recipes, source, JDK,
tools, code, output contents and logs; it does not rebuild the project or
re-run its selectors. A stale receipt or changed input fails rather than
silently replacing anything. Keep receipts private. A separate runner must
check the same bytes and its own complete fingerprint before reusing its
own evidence. Never promote this record to a release or Linux pass.
