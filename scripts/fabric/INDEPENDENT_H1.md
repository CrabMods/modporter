# Independent Fabric H1 compiler (developer checkout only)

**Purpose:** build and inspect an actual intermediary mod JAR before a
complete target Gradle setup is available. This is a separate offline
command for the narrow [reviewed source projection](QUALIFIED_H1.md).
It does not replace any default provider, Gradle task, loader, or acceptance
gate. It does not run the author's Gradle scripts, tests or game. No input
mod is chosen by ID. Only a supported declared graph and an already approved
projection may be used.

## Required local inputs

1. Keep the exact original project, Fabric SDK lock and projected project
   from the source provider. Retain the exact successful source projection
   **JSON**, not a dry run, as an independent file outside both projects.
   Use the same source revision of ModPorter. Check that the supplied
   projection is from the real provider; the SHA-256 of an untrusted
   self-description is **not** authentication.
2. Preserve the reviewed `profile` and `intent` from that run. The profile
   pins both named game API JARs and every ordered library. Record the
   provenance of source-built compile libraries separately: these are not
   a claim that runtime binaries are present. A changed owner, semantic
   decision, active Mixin site, replacement, helper, projection or source
   requires fresh review.
3. Use an isolated trusted Linux environment, a complete JDK 21 in the
   absolute directory `JAVA_HOME`, Python 3.11+ with zlib, and a local
   non-CI archive profile. GITHUB_ACTIONS is deliberately unsupported: the
   reviewed upstream name expression includes a run number on CI. Do not
   disguise a CI execution as the local expression.
4. Prepare a toolchain record outside both projects. Require an independently
   trusted SHA-256 for each of the four records (projection, profile, intent,
   toolchain). Every toolchain key below is mandatory. Paths must be absolute
   and canonical, refer to regular files, and match the built-in SHA-256 pins
   in `scripts/fabric_independent_h1.py`. No URLs, version ranges, custom
   processor classes, project-provided plugins or automatic downloads.

```json
{
  "schema": 1,
  "kind": "fabric-independent-intermediary.v1",
  "source_date_epoch": 1704275688,
  "files": {
    "mapping_io": "/offline/mapping-io-0.8.0.jar",
    "tiny_remapper": "/offline/tiny-remapper-0.12.0-fat.jar",
    "extensions": "/offline/fabric-mixin-compile-extensions-0.6.0.jar",
    "intermediary": "/offline/intermediary-1.21.1-v2.jar",
    "client": "/private/1.21.1/client.jar",
    "client_mappings": "/private/1.21.1/client.txt",
    "common_mixin": "/offline/mixin-0.8.5.jar",
    "common_asm": "/offline/asm-9.3.jar",
    "common_asm_tree": "/offline/asm-tree-9.3.jar"
  }
}
```

The timestamp is an example. Select a fixed UTC Unix timestamp, normally
the input revision's commit time. It freezes the two wall-clock manifest
fields and ZIP times. Keep private game inputs, official mappings, profiles
and build outputs outside the repository. The game archive and mapping
files are never included in the output.

## Build and reuse

Run from the repository root. Use the same pinned bytes as above and an
empty **name** for a new output directory under an existing trusted parent:

```bash
args=(scripts/fabric_independent_h1.py
  --src "$SOURCE" --projected "$PROJECTED" --lock "$SDK"
  --projection "$PROJECTION" --trusted-projection-sha256 "$PROJECTION_PIN"
  --profile "$PROFILE" --trusted-profile-sha256 "$PROFILE_PIN"
  --intent "$INTENT" --trusted-intent-sha256 "$INTENT_PIN"
  --toolchain "$TOOLS" --trusted-toolchain-sha256 "$TOOLS_PIN"
  --out "$NEW_DIRECTORY")
python3 -B "${args[@]}"
```

A successful run publishes one `*-independent-intermediary.jar`,
`independent-build.json`, and four compilation logs as a directory.
Retain the receipt digest from the trusted result **outside** that
directory. To verify and reuse the unchanged result, supply the same
arguments and the independently retained digest:

```bash
python3 -B "${args[@]}" --reuse-receipt-sha256 "$BUILD_RECEIPT_PIN"
```

Reuse rechecks all inputs, project trees, producer and SDK bytes, ordered
tool paths via their records, JDK identity, Python/zlib versions, the
independently pinned receipt, all four logs, archive digest and size. It
does not rerun compilation, annotation processing, remapping or game tests.
A mismatch or additional output is refused, not treated as a cache hit or
a reason to overwrite evidence. Ordinary builds also refuse an existing
destination. The fingerprint covers this recipe only; it is **not** a
runtime or Linux acceptance cache.

## What this does and does not prove

- The projection's declared source sets, access/implementation ordering,
  fixed common API, loader dependencies and resource transforms determine
  the recipe. Unknown active dependencies, conflicting transformations
  and unknown copy inputs are refused. This bounded static inspection does
  not interpret arbitrary Groovy or prove the effective Gradle graph.
- Compile shared Java first with the separate 0.8.5 Mixin and 9.3 ASM APIs;
  compile access against the isolated Guava 31.0.1 classpath, then compile
  implementation against access plus shared APIs/output. Compile shared
  and loader sources together for the actual Mixin processing pass. The
  only processors are the two reviewed Sponge Mixin processors from
  Loader 0.18.4's pinned installer closure with Fabric's mapping extension.
  The projected source-only class-name sets must match all three emitted
  ownership groups. Diagnostics are retained; compiler errors/warnings
  abort. Informational notes are not warning-free API certification.
- Join the official client names to the Fabric intermediary mappings,
  resolve inherited names against the game bytecode and require the
  reviewed mapping digest. Use both the join and AP member mappings in
  TinyRemapper. Verify referenced game type names and member descriptors
  against the raw client and its independent official→intermediary map.
  This is not an access-checking JVM linker, a Mixin application test,
  or verification of dynamically resolved strings.
- Retain the project license, icon, descriptor (expand the reviewed version
  only), Mixin configuration, AP refmap, implementation classes and manual
  access resources. The archive is unsigned. It carries the *actual*
  independent producer and `ModPorter-Loom-Primary: false`; the conventional
  Mixin remap metadata does not assert that Loom ran.
- `INDEPENDENT_INTERMEDIARY_ONLY` is not a successful `:remapJar`, a
  primary H1 receipt, a [built handoff](HANDOFF.md) or a target runtime
  result. No H2, server, Candidate, Headless or Windows claim is authorized
  by this output. Run the authentic producer and relevant gates separately.
