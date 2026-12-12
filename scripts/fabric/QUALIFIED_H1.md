# Reviewed Fabric H1 source projection

This is a separate, opt-in entry to the **Fabric source provider**, not an
automatic fallback. It currently accepts an intentionally narrow shape:
official mappings on 1.20.1, one Fabric child using a local loader
convention, a shared Java project with an ordered access/implementation
split, and the state-property and constructor contracts below. Ordinary
flat routes, Yarn diagnostics, replay and built-artifact handoff do not
use it. A missing or unproven precondition refuses this projection; it
does not rewrite a partial project or disable the failing integration.

## Operator steps

Use a trusted JDK 21 (`JAVA_HOME`), Python 3.11+, and the project CLI.
The profile is local **outside** the author tree. All input pins must
come from an independently reviewed source, not untrusted project files.

```sh
# Bash: retain the same pinned inputs for review and application.
h1=(port --experimental --from fabric@1.20.1 --to fabric@1.21.1
    --src "$SOURCE" --fabric-sdk-lock "$SDK"
    --fabric-h1-profile "$PROFILE"
    --trusted-fabric-h1-profile-sha256 "$PROFILE_PIN")
java -jar modporter-all.jar "${h1[@]}" --dry-run > "$PREVIEW"
```

A successful preview returns `REVIEW_REQUIRED`. Extract the proposal
without changing its UTF-8 or final LF. Saving it is **not** approval:

```sh
python3 -B - "$PREVIEW" "$PROPOSAL" <<'PY'
from hashlib import sha256
from pathlib import Path
import json, sys
result = json.loads(Path(sys.argv[1]).read_bytes())
raw = result["review_document_utf8"].encode("utf-8")
if result["status"] != "REVIEW_REQUIRED" or sha256(raw).hexdigest() != result["review_sha256"]:
    raise SystemExit("invalid review preview")
with Path(sys.argv[2]).open("xb") as out:
    out.write(raw)
PY
```

Review the exact location, API hashes, factory call sites, original source
hashes, proposed replacement hash and **all** behavior differences below.
To hold the migration, stop here. Only if the project owner approves this
exact choice, supply the independently recorded document and digest for
the same reviewed project. Never pipe a generated digest into approval.

```sh
java -jar modporter-all.jar "${h1[@]}" \
    --fabric-h1-intent "$REVIEWED_INTENT" \
    --trusted-fabric-h1-intent-sha256 "$REVIEWED_PIN" \
    --out "$FRESH_DIRECTORY"
```

The intent, SDK lock, profile, and JARs must have canonical paths outside
the input tree. A new source digest needs a new independently pinned
profile. Any change to the measured impact or replacement invalidates the
intent. The hashes bind bytes, not the identity or authority of a signer.
No author-provided setting enables this rule; a supervisor must decide
which profiles and choices are trusted. Keep the review with the private
project, not in a global table of allowed mods.

### Input profile

UTF-8 JSON with no duplicate keys; fields are exact. The H1 SDK lock uses
the normal Fabric lock schema. Select Loader 0.18.4, the remapping Loom
1.14.4 plugin, Gradle 9.2.1 and the independently verified wrapper JAR
already in the source. Only the H1 entry is used by this operation.

- `schema`: integer 1; `kind`: `fabric-qualified-h1-inputs.v1`.
- `source_tree_sha256`: the digest from the existing `fabric.route`
  source scanner (`tree_digest(scan(path))`), **not** a Git tree or tar
  hash. The existing exclusions for VCS, IDE and build files apply.
- `sdk_lock_sha256`: SHA-256 of the exact lock bytes.
- `model_config`: source-relative path of the actual client model Mixin
  configuration, resolved through the active descriptor and resource roots.
- `inputs`: object with exactly these roles. Each file spec is
  `{"path":"/absolute/file.jar","sha256":"<lowercase hex>"}`.
  - `old_api`, `new_api`: one authentic **named** game JAR each (1.20.1,
    1.21.1). Keep vanilla inputs private. Verify upstream and mapping
    provenance independently before approving the profile.
  - `tools`: ordered file specs for ASM 9.9, ASM Tree 9.9, Gson 2.10.1,
    Error Prone annotations 2.36.0. The provider also requires its own
    pinned tool digests. Only these and the shipped tools are on the
    rule execution classpath.
  - `libraries`: ordered file specs for the matching game and compilation
    APIs (including Loader 0.18.4, Mixin, Guava, Fastutil, DFU,
    logging, ASM, and annotations). Do not include other game classes.
  - `access_libraries`: ordered file specs for the author's isolated
    Guava 31.0.1-jre access compile and required annotations.

The standalone developer entry point is `scripts/fabric_h1_projection.py`
with action `plan` or `port`, `--src`, `--to 1.21.1`, `--lock`,
`--profile`, `--trusted-profile-sha256` and, for output, `--intent`,
`--trusted-intent-sha256`, `--out`. See
`scripts/fabric_tests/native_qualified_projection.py --help` for the
real CLI / standalone parity and stale-review controls with local inputs.

## What is proved and what remains external

- The projection preserves module ownership and conventional resource
  paths. It changes the selected plugin declarations, Java level, archive
  providers, legacy Mixin AP setting, wrapper distribution and game
  dependency in a new copy. The original Loader predicate is preserved;
  its full runtime range is **not** tested. Siblings are retained; shared
  sources and the wrapper are selected for the Fabric target only.
- A direct private custom-map strategy use must resolve to the legacy
  identity enum. Only a confined map with one synchronized lookup is
  adapted. A property predicate key uses identity for the canonical
  property and ordinary equality for the value, because the target game
  looks up properties by reference. A bound state shadow preserves the
  immutable/lazy source setter and getter via a reference-key view. Native
  target maps are not replaced merely to service the old getter.
- The old model hook rewrites the variant after construction. The record
  target instead pools **after** ROOT lowercasing and **before** its only
  final assignment. The stored identifier supplies the original namespace
  and path references. The original accessors, normalization helper,
  private concurrent pool, config plugin and reload registration remain.
  **Tradeoff:** `vanilla` and `inventory` now pass through that canonical
  constructor too. Equal text can share a different String reference and
  remain in the pool until the same reload clear. There is no promise of
  identical String identity or retention. This decision is per project,
  not permission to widen other hooks, inspect caller stacks or drop code.
  The caller inventory is for the supplied game APIs, not all future mods.
- The provider checks selected bytecode contracts, source attribution
  and a three-part target compilation with annotation processing disabled.
  It never runs an author build, generated class, game or annotation
  processor. It cannot certify arbitrary Gradle logic, prove all possible
  runtime configurations, or establish loader behavior by compilation.
  `SOURCE_PROJECTION_ONLY` is not an artifact or an H2 receipt. A native
  target graph, actual AP/refmap and primary remap archive, same-JAR server
  and resource checks and applicable Headless tests are separate gates.
  A development JAR, manual reconstruction, stock release, or successful
  compiler invocation cannot substitute for a primary build.

For a separate offline developer build of this reviewed projection, see
[Independent H1 compiler](INDEPENDENT_H1.md). Its intermediary JAR does
not satisfy Loom-primary, H2 or runtime acceptance gates.
