# Opt-in Fabric H1 client Mixin inspection

This **developer diagnostic** checks a [trusted independent H1
archive](INDEPENDENT_H1.md), not the Gradle/Loom primary output. It does
not run as a conversion rule, select an alternative mod, weaken any gate,
or admit a handoff. An unsupported Mixin shape means that **this check**
cannot prove its coverage. Do not change, omit or disable the Mixin to
make the check pass.

**Executes code.** In addition to the independent build's trusted tools,
this uses a pinned loader, its runtime classpath and the mod's own Mixin
configuration/plugins. Knot initialization can execute arbitrary code.
This is not a sandbox or a way to validate software from unknown authors.
Use an isolated disposable Linux worker without secrets or network,
review the inputs and the code to be run, and choose the configuration
explicitly. The Java process gets an isolated work directory, home and
classpath. Do not use a real game directory or player data. Keep the
inputs, configuration and resulting report private.

## Operation

Use the same trusted JDK 21 and independently pinned inputs as the
independent build. Provide its existing output directory and independently
retained **receipt** digest (not just the archive digest). The producer
revalidates all inputs, controls, logs and archive with its exact-reuse
path. The check refuses to build a missing archive.

The additional client profile is a local JSON document outside the
projects, build and output. This is the shape; supply real lowercase
SHA-256 values and only authorized properties for your input:

```json
{
  "kind": "fabric-independent-client-weave.v1",
  "archive_sha256": "<exact independent archive digest>",
  "configuration": {"example.properties": {"optionName": true}},
  "observed_config_sha256": {"example.properties": "<effective file digest>"}
}
```

- Both maps may be empty for an input that creates no configuration.
  Every input file must have a reviewed expected output digest. Include
  files the mod creates as well. Use a separately reviewed configuration
  or an independently recorded reference; do not enroll whatever the
  current run happens to produce.
- Only flat, ASCII, literal boolean `.properties` files are supported.
  Inputs are sorted `key=value` lines with a final LF. The mod may write
  defaults, comments and spacing. The effective set of files, complete
  file hashes and every requested option must still match. These are
  **probe-only** inputs; the tool never installs a setting, edits the
  mod archive, or changes its defaults. Do not infer default behavior or
  launch a game using non-default test settings.
- Record the two trusted receipt/profile pins separately from the worker
  output. An operator-provided digest binds bytes; it cannot establish
  that their source or contents are trustworthy.

Run from the repository root with an unused output name under a trusted
existing directory:

```bash
probe=(scripts/fabric_knot_weave.py
  --src "$SOURCE" --projected "$PROJECTED" --lock "$SDK"
  --projection "$PROJECTION" --trusted-projection-sha256 "$PROJECTION_PIN"
  --profile "$PROFILE" --trusted-profile-sha256 "$PROFILE_PIN"
  --intent "$INTENT" --trusted-intent-sha256 "$INTENT_PIN"
  --toolchain "$TOOLS" --trusted-toolchain-sha256 "$TOOLS_PIN"
  --build "$BUILD" --trusted-build-sha256 "$BUILD_RECEIPT_PIN"
  --client-profile "$CLIENT_PROFILE" --trusted-client-profile-sha256 "$CLIENT_PROFILE_PIN"
  --allow-reviewed-knot-code --out "$PROBE_OUTPUT")
python3 -B "${probe[@]}"
```

Success publishes only `weave.json` and `knot.log`. No game classes,
remapped client, world, inspector bytecode or mod archive are copied
there. To check and reuse unchanged evidence, retain the receipt digest
independently, keep the same arguments, then run:

```bash
python3 -B "${probe[@]}" --reuse-weave-sha256 "$WEAVE_RECEIPT_PIN"
```

Reuse still checks the independent build fingerprint, actual archive
and AP, the client profile, all verifier sources, the trusted observation
receipt, its exact layout and the log. It runs no compiler pass, Knot or
Mixin application. A changed input is refused, not overwritten. The
record is not a signature, runtime certificate or Linux test cache.

## Boundaries of the evidence

1. This revision accepts a single independent 1.21.1 client archive
   without entrypoints, nested JARs, custom launch services or an access
   widener. It requires a distinct intermediary game owner per active
   Mixin, mandatory configurations with a common pinned AP refmap, and
   the complete projected set. Plugins are permitted; skipped target
   merges are not. Multi-mod and compatibility-mod sessions are outside
   this check.
2. A separate ASM inspector derives the owner list from the archive.
   Fabric Loader 0.18.4, using the raw 1.21.1 game client and pinned
   intermediary mappings, must initialize a **client** Knot loader in
   production namespaces and discover exactly the expected archive and
   built-ins. The driver requests each target without initializing it
   and checks its defining loader. The launcher does **not** call
   `GameProvider.launch` (or a mod initializer). This is not the normal
   launch sequence of Minecraft.
3. Check the loader's whole remapped base client against the reviewed
   canonical member digest. This is SHA-256 of `render_json` on a map
   of exact non-directory ZIP member names to uncompressed byte hashes;
   order and timestamps are not game content. Check actual fresh Mixin
   exports against this base and the archive. All merged methods must
   come from one session, with the expected owner and priority. Record
   the owner/member, field or call site, and any inapplicable aliases in
   a non-remapped multi-name selector; absent names are **not** hits.
4. Supported evidence includes direct member shadows, simple field
   accessors, reviewed constructor initialization, copies and overwrites
   with matching instructions, and narrowly checked HEAD, TAIL, INVOKE,
   NEW and STORE injections. For the straight-line variable adjustment,
   removing its exact load/call/store sequence must recover the original
   instructions. Checks of callback placement and redirect operands do
   not prove equivalence of all surrounding bytecode or runtime effects.

`CLIENT_MIXIN_EXPORTS_ONLY` is not an effective Gradle graph, Loom remap,
primary H1, H2 input, behavioral acceptance, client play session, server
load, Candidate or Headless. Actual conversion, packaging and acceptance
still have their own independent gates.
