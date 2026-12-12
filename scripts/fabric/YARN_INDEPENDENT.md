# Independent Yarn H1 verification

This is an optional, offline check of a **reviewed producer plan**. It
creates a private diagnostic archive, not the primary Loom output. It never
runs the author's build or launch tasks, grants a handoff, or promotes
evidence into a Linux gate.

## Inputs

Start with the [Yarn H1 projection](YARN_H1.md), a trusted Linux JDK 21
(`JAVA_HOME`) and Python 3.11+. Save the JSON output from the successful
producer dry-run and have it reviewed independently of the mod source.
Use a plan with a Gradle declaration projection and explicit legacy Mixin
AP, no unresolved sites, and no processor-free target compile errors.
A reviewed project intent is required if the plan used one. Use the
original tree, not an export of generated files, a prebuilt JAR or a
substitute upstream target release.

Keep the profile, SDK lock, approved documents, projection and tool files
private and separate from the checkout. The toolchain JSON contains only
these fields (replace the sample paths with canonical absolute file paths):

```json
{
  "kind": "fabric-yarn-independent.v1",
  "source_date_epoch": 1704067200,
  "files": {
    "mapping_io": "/private/mapping-io-0.8.0.jar",
    "tiny_remapper": "/private/tiny-remapper-0.12.0-fat.jar",
    "extensions": "/private/fabric-mixin-compile-extensions-0.6.0.jar",
    "intermediary": "/private/intermediary-1.21.1-v2.jar",
    "client": "/private/client.jar"
  }
}
```

The five file digests are built into the verifier. The source date is an
integer Unix timestamp between 315532800 and 4102444799 inclusive, not a
caller-supplied runtime clock. Do not commit any game or mod inputs or
outputs.

```sh
args=(--src "$SRC" --out "$NEW_DIR" --lock "$LOCK"
      --profile "$PROFILE" --trusted-profile-sha256 "$PROFILE_PIN"
      --toolchain "$TOOLS" --trusted-toolchain-sha256 "$TOOLS_PIN"
      --projection "$PLAN" --trusted-projection-sha256 "$PLAN_PIN")
# Only for an applied, independently authorized intent:
args+=(--intent "$INTENT" --trusted-intent-sha256 "$INTENT_PIN")
python3 -B scripts/fabric_yarn_independent.py "${args[@]}"
```

A fresh result contains one `*-independent.jar`, four logs and
`independent-build.json`. To reuse existing evidence, run the same command
with `--reuse-receipt-sha256 "$PREVIOUSLY_TRUSTED_RECEIPT_SHA"`. The
expected receipt hash must be held separately. Reuse rechecks the original
source, inputs, build roles, verifier and runtime identities, exact status,
logs, archive bytes and file inventory. It does not compile or remap again.
A stale or damaged result is refused, never repaired in place.

## What this measures

- A fresh run replays the producer and compares its whole result with the
  pinned plan. It preserves reviewed package paths across Java roots, and
  fails on ambiguous ownership. Only declared `include` inputs become
  nested JARs. Compile-only files are not embedded as runtime dependencies.
- Compiler classpaths and processor paths are distinct. Processor execution
  is limited to the pinned Mixin AP and its installer-derived dependencies.
  AP warnings, unknown generated files and unowned class outputs fail.
- The target Yarn map is reversed with Mapping-IO. Omitted intermediary
  class rows are eligible as identities only for the same physical raw
  game owner, absent from the official mapping, with identical Yarn names.
  Verification of game references still uses actual bytecode definitions.
- For the supported single-target literal `@Inject` and explicit getter
  `@Accessor` subset, verify target names, handler descriptors and
  unchanged selector literals after remapping, including handlers that
  share one refmap key. Resolve each selector against the named API and
  compare the entire result with both AP refmap views. Nonempty AP
  member renames and unsupported handler types are refused. This does
  not establish injection-point reachability, callback counts or runtime
  compatibility with other mods.
- Retain literal client pack metadata unchanged; a metadata read is not
  a successful resource reload. Filters, overlays, undeclared resources
  and arbitrary resource transforms are outside this subset.

`INDEPENDENT_INTERMEDIARY_ONLY` is a diagnostic label. Even a successful
replay leaves the effective Gradle graph unverified and requires a real
Loom primary build, separate runtime evidence and the ordinary route
gates. Do not pass this archive to hop two or publish it.

## Export to a separate Loom runner

A reviewed clean plan and independently trusted verification can back
**source output only**. Use the same current checkout for both the CLI
and the verifier. On the same verified Linux host (same JDK and Python),
keep the verifier's result directory intact. The plan and toolchain hashes
come from that separately pinned receipt. Profile and intent still need
their own independent pins. The intent must be the one actually approved
for this project, not a new dry-run proposal.

```sh
modporter port --experimental --from fabric@1.20.1 --to fabric@1.21.1 \
  --src "$SRC" --out "$NEW_SOURCE" --fabric-sdk-lock "$LOCK" \
  --fabric-h1-profile "$PROFILE" --trusted-fabric-h1-profile-sha256 "$PROFILE_PIN" \
  --fabric-h1-intent "$INTENT" --trusted-fabric-h1-intent-sha256 "$INTENT_PIN" \
  --fabric-yarn-plan "$PLAN" --fabric-yarn-toolchain "$TOOLS" \
  --fabric-yarn-verification "$NEW_DIR/independent-build.json" \
  --trusted-fabric-yarn-verification-sha256 "$PREVIOUSLY_TRUSTED_RECEIPT_SHA"
```

Use an explicit fresh directory outside the source and evidence. Do not
combine this operation with `--dry-run`, class preflight, source replay
from a previous hop, or build handoff. The existing H1 preview remains
read-only. Intent alone still cannot export the Yarn subpass.

The provider checks the evidence and all pinned inputs, replays the
producer in memory, compares the complete plan, tree and changed files,
and rechecks the evidence before publishing the directory in one rename.
A difference refuses output. There is no fallback build on a cache miss
and no test rerun in place of a previous verification. A replay performs
the source attribution passes, not the independent archive compilation.
Only the original reviewed Gradle wrapper JAR can be present as a JAR.
No application JAR, generated class files or handoff record are copied.

Use the `SOURCE_ONLY` JSON printed to stdout to check the source digest
before running the projected project on a trusted build runner. The
exact same source may then be submitted to the real Loom `:remapJar`
task. Never run an unfamiliar author build unsandboxed. This provider does
not run Gradle, verify the effective task graph, certify publication or
authorize a second hop. In particular, `loom_primary` remains `NOT_RUN`
and `handoff` remains `NOT_ADMITTED`.
