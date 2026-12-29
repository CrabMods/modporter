# Unified pipeline protocol v1

**Option 1 defines a black-box input/output contract.** A backend can keep
its current execution engine when it satisfies the boundary contract and its
Strict gates. Adopting this protocol changes neither the migration output
nor the release scope of an unchanged producer.

| Scope | Enforced requirements |
| --- | --- |
| Every registered route | Registration, unique rule IDs, fail-closed outcomes, atomic refusal, safe reports and retention of adopted shared components |
| New route, absent from [the baseline](protocol-baseline.json) | All of the above, plus the shared `GradleDslParser` from day one |
| Existing route in the baseline | Keep the established implementation and reviewed exceptions. Protect any adopted shared parser or rule adapter against regression. |
| Informational inventory | Internal file formats, presence of a v2 shadow table and scanner candidates |

## Required black-box contract

### Inputs and registration

Register each route in its owning `backends/<component>/component.json` and
in `docs/rules/pipelines/<route>.json`. Match the route ID, both version
endpoints, ordered pack IDs, providers, validation profile and smoke
requirements. Keep development records separate. Follow the
[rule contract guide](README.md) for table roles, adjacent versions,
direction-specific implementations and both review directions.

A migration consumes a specified source tree, route, SDKs, ordered dependency
inputs and options. Require explicit preconditions for every transformation.
Prove owner, overload, target availability, evaluation order and applicable
version constraints. Leave proven unrelated symbols untouched. Refuse relevant
inputs with missing proof, conflicting owners, overlapping writers or
unsupported semantics. Never invent a default or retry a weaker rule.

### Outputs and safety

* Give every rule a stable, unique ID. Register IDs before discovery, including
  inactive rules and refusal-only cases. Trace changes, hidden changes,
  accepted matches and refusals to their IDs. Keep the same external IDs on
  refactors. New missing or empty `registeredRuleIds` declarations fail the
  source audit. The baseline names existing declaration gaps by file and
  class so they cannot exempt another pass.
* Analysis is read-only. Stage edits, generated files, deletions and moves in
  isolation. Validate and reparse before publishing. A blocking refusal must
  return zero applied changes and leave the entire input tree byte-for-byte
  unchanged, including paths and file existence. Roll back publication
  failures. Retain actionable reasons and locations for refusals.
* No silent fallback or unauthorized use of `acceptFallback` and
  `RuleFallback`. The single historical reporting statement identified in
  `scripts/rules.py` is pinned to its exact file, text and occurrence count.
  A copy, relocation or new call fails.
* Select rewrites by resolved API and owner evidence. Do not enable or
  disable them for one project's literal mod ID, namespace or package.
  A platform package check still needs the usual overload and SDK proof.
* Structured artifacts must contain zero host paths. Use project-relative
  slash-separated paths, stable logical identifiers or content digests.
  Exclude machine paths, credentials and raw game logs from public JSON,
  Markdown, summaries and receipts. Do not echo offending input or an absolute
  exception path in diagnostics.
* Retain shared components already adopted in production. Record
  `GradleDslParser` and `UnifiedRulePassAdapter` independently in the
  route's `adopted` list when each enters service. Removing a recorded
  component, replacing shared Gradle parsing with a private scanner, or
  demoting a live adapter to shadow-only execution fails the gate.

## New routes

A new route must pass every boundary check and call the shared
`GradleDslParser.parse` in production from its first change. Select the
actual Groovy or Kotlin dialect, use scoped token spans, preserve comments
and interpolation, reject unsupported syntax and reparse the result. A
test-only reference, an import, or a parser call alongside a bespoke Gradle
scanner does not qualify. No registration gaps or fallback exceptions carry
over from another route.

The choice of internal rule engine is independent of this requirement. A
new backend can pass with imperative code, legacy tables or a validated
v2 resource. Do not add a new route to the grandfathered set to bypass
day-one checks. Keep it outside the baseline until reviewed. When recording
it, retain the parser in `adopted` and record any live rule adapter too.

## Existing routes and internal formats

Existing backends are grandfathered for internal implementation choices.
They can keep `.rules`, `.tsv`, compressed indexes, backend-specific JSON,
imperative Kotlin or Java, and existing Gradle handling. No bulk rewrite,
adapter conversion, duplicate runtime table or new Strict campaign is
required for a protocol-only change. Continue to apply the normal
[release and evidence rules](../BENCHMARKING.md) to actual producer changes.

The baseline's `informational` object records the observed source formats
and table status. These labels describe the implementation. They are not a
required progression.

| Label | Observation |
| --- | --- |
| `LEGACY` | No unified-v2 table was found. |
| `SHADOW_ONLY` | A v2 review table exists without complete live binding. |
| `LIVE_UNIFIED` | Each registered pack binds a packaged v2 resource through its production provider. |

Adding or retiring a shadow document does not change production adoption.
Only explicit shared-component commitments are protected as runtime
dependencies. Existing scanner candidates remain visible for review.
The checker never writes the baseline. Remove resolved registration and
fallback exceptions when their fixes land. Never broaden an exception to
make a failing change pass.

### Static source checks

The checker masks comments, character literals and strings in production
Kotlin, Kotlin fragments and Java. It pairs braces and parentheses and reads
back the original string operands for identity checks. The following findings
block existing and new routes.

| Code | What the checker looks for | How to address it |
| --- | --- | --- |
| `silent_fallback` | Empty or logging-only handlers, default or no-op returns in catches and recovery blocks, direct fallback branches and defaults after a failed transformation | Propagate the failure or record a blocking refusal. Keep negative lookup predicates separate from migration outcomes. |
| `hardcoded_target` | Literal project ID or package comparisons, including reversed operands, membership, Kotlin `when` and Java `switch` | Prove ownership and match the applicable API. Metadata values alone and standard platform package prefixes do not select projects. |
| `early_mutation` | A write before a later gate, a direct publication loop without recognized recovery, or sequential replacement moves | Stage and validate all edits. Journal destinations and restore them if publication fails. |

The checker resolves simple Kotlin and Java string constants, including
same-package and imported fields, inside registration sets and set unions.
Unknown, cyclic or ambiguous references in those sets fail the audit.
The scorecard's `literalRegistrations` counts distinct resolved IDs per route.
Repeats within direct registrations or within named sets fail. A named set
can also advertise a direct pass's ID on the same route. The checker counts
that overlap in `informational.namedSetOverlaps` and compares the full union
against other routes and tables. `conflictingRegistrations` counts those conflicts.

The checker follows unregistered abstract pass bases to their concrete
subclasses within the component. It recognizes a typed Kotlin
`Pass by delegate` wrapper, including `StagedProjectPass, Pass by pass`, and a
typed pass/plan list whose mapped wrapper directly forwards each step's
registration. It still checks the underlying passes and scans the wrapper for
writes. A parameter of type `Pass` alone declares no implementation.

A production parser call can coexist with regexes for version strings,
Unicode properties or coordinates. The scanner checks direct regexes and
local string constants for structural patterns such as comment stripping,
brace walks, block regexes and script tokenizers even in a file that calls
the shared parser. One file's parser call cannot qualify a separate private
scanner. SDK package guards for `org.spongepowered`, `cpw.mods` and `org.joml` do
not exempt mod ID or resource namespace dispatch.

The checker accounts for argument evaluation, explicitly named temporary
destinations and separate braced success and refusal arms. Moving a temporary
file onto an input counts as publication. A write before a later gate reports
`gateLine`. Even with no later gate, writes, stream output, copies and moves in
`for`, `while`, `do/while`, `forEach`, `onEach` and `map` can leave partial
output. The checker reports `unjournaled_loop` for these operations and
`sequential_replace` for a pair of replacement moves. It tracks earlier
moves across nested blocks and intervening moves, excluding opposite
`if/else` arms even without braces. Two linked moves also qualify when
only one uses replacement semantics.
Recognized recovery includes a preimage recorded before a write and restored
from the same journal in reverse order, or an isolated move aside followed
by a guarded install and restoration of that target. Both handlers must
propagate failure. Reverse writes must use default truncation or recognized
options including `TRUNCATE_EXISTING`. Restoring a backup over a published
file requires `REPLACE_EXISTING`. Per-file rollback alone cannot protect earlier iterations.
Only paired stale-input and recovery probes are excluded from later gate
checks. A later rule refusal still blocks. These patterns cannot prove
that a staging path is private or follow arbitrary aliases and helper calls.
Verify those properties with the provider's refusal and rollback tests.

The optional `reviewedFindings` list records pre-existing source patterns
from `e1412b0d2` and `204df36d1` separately from the format inventory. Some are probes,
transaction checks or match reporting after output. A recorded pattern
does not establish runtime safety. Each entry binds one check and one
`src/main`-relative file within its route to the SHA-256 of the matched
span offsets and source lines, including the preceding line. Offsets are
relative to that excerpt. The new loop and sequential replacement checks
use the reason, absolute character offsets and a digest of the entire
decoded source file because recovery may be far from publication. A change
anywhere in that file invalidates those pins. Each entry covers one occurrence. A changed
excerpt, another copy, a different file or a new route gets no exemption.
The original fallback API and registration checks remain independent.
Review any change to this list separately and remove resolved entries.
Every unconsumed fingerprint appears in the route's `stalePins` and fails
the check, including when the source file has been deleted.

### Catalog review at `8ed63766a` (v0.5.22)

The 17 routes contain 7,294 unified rules across 12 shadow tables, five
legacy implementations and zero live adapters. All 410 earlier fingerprints
still match. The 285 additional observations below bring the total to 695.
Each new pin covers a single site. Direct writes remain publication risks
pending backend review and failure testing.

| Route | Added | Source review |
| --- | ---: | --- |
| Fabric 1.18.2 → 1.19.2 | 2 | Verified recovery and staging copies described below |
| Fabric 1.20.1 → 1.21.1 | 1 | Typed API source flush |
| Fabric 1.21.1 → 26.1.2 | 4 | Metadata, mapping and API source writes |
| Forge 1.7.10 → 1.8.9 | 1 | Temporary bundled API archive |
| Forge 1.8.9 → 1.12.2 | 2 | Temporary bundled API archive and library copy |
| Forge 1.12.2 → 1.16.5 | 1 | In-memory JAR assembly in `NativeRegistryCompanionProjection` |
| Forge 1.16.5 → 1.18.2 | 2 | Library copy and UTF-8 normalization during parsing |
| Forge 1.18.2 → 1.19.2 | 1 | Library copy |
| Forge 1.19.2 → 1.20.1 | 3 | Library, nested JAR and dependency copies |
| Forge 1.20.1 → 1.19.2 | 1 | Library copy |
| Forge 1.20.1 → NeoForge 1.21.1 | 242 | 240 text writes across build, Java, resource and recovery loops, a scratch snapshot and a temporary project restore |
| NeoForge 1.21.1 → Forge 1.20.1 | 12 | Build, metadata, Java and resource writes |
| NeoForge 1.21.1 → 26.1.2 | 8 | Classpath archive and seven source, build, metadata or resource flushes |
| NeoForge 26.1.2 → 1.21.1 | 4 | Staged classpath copy and three API, build or metadata flushes |
| NeoForge 26.2 → 26.1.2 | 1 | Recreating a recovery copy during reverse rollback |

Fabric 1.18.2 → 1.19.2 uses the shared parser in its build pass and
layout reader. The baseline protects that adoption. In
`Fabric1182ToFabric1192RulePackProvider.kt`, `stage` creates a private
temporary directory. Lines 129 and 133 copy into that directory. Lines
130 and 135 check the recovery bytes and staged text before installation.
The abstract `Fabric1182PlannedPass` has three concrete passes registering
46 distinct IDs in total, with no registration or fallback exceptions.

### Catalog review at `204df36d1`

The 16-route inventory has 12 shadow tables, four legacy implementations
and zero live adapters. Fabric 1.19.2 → 1.20.1 passed the new-route audit
before inclusion. Its Gradle build pass parses both scripts, applies edits
and reparses the result. Its layout reader also uses the shared parser.
Its 48 resolved IDs have no static conflicts. The baseline protects that
parser and adds no exceptions for the route.

The table counts source observations in `reviewedFindings`. The separate
registration column counts named pass declarations with known gaps.
The only legacy fallback API entry remains on Forge 1.20.1 → NeoForge
1.21.1. Counts include recovery code that needs manual review and direct
publication sites that still need backend work.

| Route | Prior sites | Added | Registration gaps | Review of additions |
| --- | ---: | ---: | ---: | --- |
| Fabric 1.19.2 → 1.20.1 | 0 | 0 | 0 | Shared parser protected |
| Fabric 1.20.1 → 1.21.1 | 12 | 0 | 0 | Unchanged |
| Fabric 1.21.1 → 26.1.2 | 10 | 0 | 0 | Unchanged |
| Fabric 1.21.1 → NeoForge 1.21.1 | 1 | 6 | 0 | Missing-file and project probes, install and reverse recovery checks |
| Forge 1.7.10 → 1.8.9 | 21 | 15 | 11 | Source, generated file and library flushes |
| Forge 1.8.9 → 1.12.2 | 2 | 18 | 7 | Source and resource loops, case-only rename through a temporary path |
| Forge 1.12.2 → 1.16.5 | 108 | 25 | 11 | Source, build and resource loops, case-only rename, one backup restoration |
| Forge 1.16.5 → 1.18.2 | 2 | 14 | 0 | Build, typed API, resource and validation writes |
| Forge 1.18.2 → 1.19.2 | 0 | 12 | 0 | Build, resource, API and validation writes |
| Forge 1.19.2 → 1.20.1 | 1 | 13 | 0 | Build, resource, API and validation writes |
| Forge 1.20.1 → 1.19.2 | 0 | 11 | 0 | Backport build, resource, API and validation writes |
| Forge 1.20.1 → NeoForge 1.21.1 | 44 | 11 | 7 | Seven source or resource publications and four paired install/restore sites |
| NeoForge 1.21.1 → Forge 1.20.1 | 0 | 2 | 9 | Resource folder and tag moves |
| NeoForge 1.21.1 → 26.1.2 | 46 | 1 | 12 | Resource move loop |
| NeoForge 26.1.2 → 1.21.1 | 26 | 0 | 6 | Unchanged |
| NeoForge 26.2 → 26.1.2 | 1 | 8 | 0 | Compiler scratch write and negative proof, six transaction preparation, deletion and cleanup checks |

Two replacement sequences require special attention. At this revision,
`Forge189To1122ResourcePass.kt` lines 151–152 and
`Forge1122To1165ResourcesAndDatapackPass.kt` lines 626–627 can displace
the original before the second move succeeds. Test failure at the second
move when addressing these sites.

The reverse loop in
`Forge1122EntityPositionPass.kt` restores a prepared backup, and
`DatagenIngredientValues.kt` and `LegacyRecordItems.kt` journal applied
outputs and reconstruct prior content in reverse order. Their recovery
shapes fall outside the automatic recognizer. Keep those observations
separate from confirmed defects.

Before making this audit mandatory, replay each pending candidate against
its own catalog, review every new finding, and exercise real publication
failures and recovery in the owning backend. Include failures after earlier
files have committed. Check the original tree, restoration of deleted paths,
retention of recovery data and the reported outcome. A passing comparison
with this baseline establishes no runtime guarantees.

### Optional v2 adoption

Routes choosing `modporter.unified-rules.v2` follow its schema, guard,
refusal, provenance and collision rules. Supported kinds are `TYPE_RENAME`,
`MEMBER_RENAME`, `CALL_APPEND_LITERAL`, `CALL_REMOVE_LITERAL`, `CALL_REWRITE`,
`METADATA_MAPPING`, `RESOURCE_FORMAT` and bounded `CUSTOM_AST`. A custom
operation requires a registered ID, explicit scope and tested handler.
The protocol leaves the handler's internal representation to the backend.

Keep review tables in `docs/rules/unified`. For live use, declare the
`.unified-v2.json` resource with the `unified-v2` inventory role. The
checker recognizes a provider's `create` method loading a literal resource
path through `UnifiedRuleLoader.loadResource` into a local variable and
returning a list containing `UnifiedRulePassAdapter(ruleSet = table, …)`.
Verify actual dispatch and complete registration in runtime tests. A
shadow comparator or a test fixture alone cannot establish live adoption.

## Verification and scorecard

Run from the repository root.

```sh
python -B scripts/rules.py check --snapshots
python -B scripts/rules.py check-protocol
python -B scripts/rules.py check-protocol --json
python -B scripts/check_protocol.py --json --summary summary.json --summary report.md
python -B -m unittest scripts/tests/test_protocol_checker.py
```

The component runner invokes the ordinary catalog check before selected
tests. Run the protocol audit explicitly during candidate review. Its failures
remain blocking for that command. The snapshot option separately checks pinned source
objects. The protocol command audits the full catalog and emits one
`modporter.protocol-scorecard.v1` JSON object. Both entry points preserve
the compact JSON output by default. Explicit `--json` adds remediation
`hints` for catalog and route errors. Exit status is 0 for a clean audit,
1 for violations or unreadable audit inputs and 2 for invalid arguments.
Invalid arguments produce a short JSON error without echoing supplied paths.

* `required_black_box` reports registration, ID, fallback, path and
  adopted-component violations. Catalog failures also block the command.
* `new_route_required` reports the extra shared-parser requirement for
  routes absent from the baseline.
* `informational` and `tiers` expose format observations. The scorecard
  includes scanner candidates, known gaps, historical reporting debt and
  counts of matched legacy findings. Route `findings` include a stable code,
  relative file, line and remediation hint for each new source violation.
* Repeat `--summary FILE` to check explicit fleet summaries alongside the
  full catalog. The checker scans decoded JSON keys and values and Markdown
  text for drive paths, UNC shares, user profiles, home directories and
  lane workspaces. Missing, malformed and unsupported files fail closed.
  `summaries.findings` uses one-based argument positions and never prints
  the filename or payload. Python callers can reuse `has_host_path(value)`
  for decoded JSON or text and `check_summary(path)` for a file. The latter
  returns `None`, `host_path` or `invalid_summary`.

Static checks inspect component and pipeline declarations, v2 documents,
statically resolved registrations, production source patterns and the emitted
scorecard. They cannot establish runtime control flow, dynamic ID coverage,
the contents of arbitrary generated reports or zero mutation. Internal
reference data is distinct from emitted protocol artifacts. Verify report
contents and transaction safety using the actual provider and Strict evidence.

For a behavior-preserving refactor, run before/after differential JUnit
tests on isolated identical inputs. Compare complete file sets and bytes,
ordered changes, IDs, accepted matches, hidden outcomes, refusal IDs and
reasons. Include unrelated, ambiguous, missing-SDK and late multi-file
refusal cases. Assert zero mutation on both rejected trees. Replay the
previously verified real-mod pass and refusal scenarios with matching
prerequisites. Apply existing evidence reuse rules only to unchanged cases.

## Amendments for real-world cases

When a real mod exposes an overly rigid check, preserve a minimal reproducer
and the exact expected I/O, affected versions and refusal behavior. Identify
the false positive and a nearby unsafe case that must continue to fail.
Review the change against every affected route and both directions.

Change `docs/rules/PROTOCOL_V1.md`, `scripts/check_protocol.py` and
`scripts/tests/test_protocol_checker.py` together. Include the positive
reproducer, a negative control and a scorecard comparison. Require review
of any baseline change separately from the checker logic. Keep the prior
safety invariant until the amendment and its tests are accepted. A rule
format preference alone does not justify a forced backend migration.
