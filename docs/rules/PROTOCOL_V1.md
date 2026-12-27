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
python -B -m unittest scripts/tests/test_protocol_checker.py
```

The component runner invokes the ordinary catalog and protocol checks
before selected tests. The snapshot option separately checks pinned source
objects. The protocol command audits the full catalog and emits one
`modporter.protocol-scorecard.v1` JSON object. A failed check exits nonzero.

* `required_black_box` reports registration, ID, fallback, path and
  adopted-component violations. Catalog failures also block the command.
* `new_route_required` reports the extra shared-parser requirement for
  routes absent from the baseline.
* `informational` and `tiers` expose format observations. The scorecard
  includes scanner candidates, known gaps and historical reporting debt.

Static checks inspect component and pipeline declarations, v2 documents,
direct literal registrations, production source patterns and the emitted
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
