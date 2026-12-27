# Unified pipeline protocol v1

This protocol applies to every registered migration route, in either direction.
A route owns its version-specific semantics. The engine owns validation, planning
and pass accounting. A shadow table is review material until the provider uses
the packaged resource. The [baseline](protocol-baseline.json) records migration
debt. A passing baseline check alone cannot qualify a release.

## Registration and execution

1. Register the adjacent edge, ordered packs, providers, profiles and smoke
   requirements in the owning `component.json`. Match that edge and pack order
   in `pipelines/<route>.json`. Inspect both directions using the
   [contract guide](README.md). Keep development snapshots out of the registry.
2. Use **one** `modporter.unified-rules.v2` JSON resource per pack under the
   component's `src/main/resources`. Give it a unique `.unified-v2.json`
   basename and the pipeline table role `unified-v2`. Move the shadow document
   from `docs/rules/unified` at cutover. Do not ship a second editable table,
   regenerate rules from the old implementation at runtime, or retain a switch
   back to the old reader. SDK indexes can provide facts, never a second set
   of executable mappings.
3. Load the resource with `UnifiedRuleLoader.loadResource` in the registered
   provider's `create` method. Verify the route, pack and both coordinates.
   Return a `UnifiedRulePassAdapter` using that validated rule set. The
   machine-checkable Kotlin form binds the literal resource path to a local
   `val` and passes it as `ruleSet = table` directly in the returned list.

   ```kotlin
   val table = UnifiedRuleLoader.loadResource("/rules/example.unified-v2.json", javaClass.classLoader)
   require(table.routeId == context.route.id && table.packId == id)
   require(table.from == context.source.platform && table.to == context.target.platform)
   return listOf(UnifiedRulePassAdapter(
       name = "Example", order = 120, ruleSet = table, resolver = resolver, executor = executor
   ))
   ```

4. Give each rule a globally unique, stable ID, exact source symbols, explicit
   guards and refusal policies, evidence locations, confidence, description and
   reviewed reverse status. Supply an explicit reason for each unavailable
   inverse. Reject duplicate JSON keys, competing source signatures and
   ambiguous targets. A reviewed one-way merge requires a single rule with
   `additionalSources`. Do not merge distinct operations to evade a collision.
5. Each pass exposes complete `registeredRuleIds` before discovery. Include
   inactive, unmatched, skipped and refusal-only rules. The adapter derives
   these from the validated set. Explicit passes must override the property.
   All changes, accepted matches, hidden changes and refusals must trace to
   their registered IDs. Preserve historical externally reported IDs and
   refusal semantics across refactors. Unmatched managed symbols require a
   registered refusal ID. Unknown ownership is never evidence of irrelevance.

## Rule vocabulary

| Kind | Required scope and proof |
| --- | --- |
| `TYPE_RENAME` | Resolve owner, namespace, wildcard surface and target. A type match alone cannot authorize changing a member. |
| `MEMBER_RENAME` | Resolve declaring owner, field or method identity, exact descriptor, receiver and target visibility. Preserve dispatch. |
| `CALL_APPEND_LITERAL` | Prove the exact target overload and typed final literal. Preserve evaluation and comments. |
| `CALL_REMOVE_LITERAL` | Prove the exact source overload and trailing literal. Reject computed or side-effecting arguments. |
| `CALL_REWRITE` | Bind every template input, including receiver, overload, nullability and evaluation order. |
| `METADATA_MAPPING` | Bind the format, version, field path, old value and target constraints. Preserve unknown fields. |
| `RESOURCE_FORMAT` | Prove input format and ownership, destination uniqueness and generated provenance. Validate the result. |
| `CUSTOM_AST` | Bound a complex, multi-statement operation to specific nodes, owners, SDK checks, guards, refusal policies and one named handler. |

Each semantic rule must prove `RESOLVED_OWNER` and `TARGET_SDK` using the
actual SDK pair or verified generated provenance where applicable. A resolver
must establish every additional guard independently. Copying the declared
guard list into a match, or always returning true for SDK availability, is
invalid. Leave proven unrelated symbols alone. Refuse relevant unresolved,
shadowed, conflicting or unsupported input. No silent defaults, implicit
fallbacks, retries with weaker rules, `acceptFallback` or `RuleFallback`.

A `CUSTOM_AST` entry documents why the ordinary kinds cannot express the
operation. Name its implementation and bounds in the evidence and contract.
Declare a flat `val customAstHandlers = mapOf("route.rule" to ::rewrite)`
and `override val registeredRuleIds = customAstHandlers.keys` in its owning
pass. Each referenced function must be declared there. Require a bijection
between entries and bindings, including declarations that never match a given
fixture. Dispatch only on a validated plan. Prove the handler cannot change
unrelated nodes. Generic escape hatches and parallel mapping tables are forbidden.

## Build rewrites and transaction boundary

Use the shared `GradleDslParser.parse` for **all** Gradle rewrites, including
settings, plugins, repositories, source sets and embedded build logic. Select
the actual Groovy or Kotlin dialect. Resolve scope and token spans, preserve
comments and interpolation, refuse unsupported syntax and reparse the staged
result. Do not use backend regexes, tokenizers or ad hoc DSL scanners.

Discovery and analysis must be read-only. Plan against a stable input snapshot.
The planner must reject competing writers, overlapping spans, duplicate
destinations, incomplete proofs and missing SDK symbols before execution.
The executor must stage the entire write, generation, rename and deletion set
in isolation, reparse and validate it, then publish it atomically. Roll back
publication failures. On refusal leave every original byte and path intact,
emit zero applied changes and retain all blocking diagnostics. The adapter
guards entry to the executor. It cannot undo writes made by an executor.

Use project-relative slash-separated paths or opaque content IDs in structured
reports, evidence references and Markdown summaries. No home directories,
drive roots, machine paths or credentials. Keep raw logs, caches, SDKs, upstream
binaries and private fixtures outside tracked source.

## Before/After Equivalence Verification

A refactor needs both differential JUnit evidence and previously verified
real-mod parity before promotion.

* Pin the previous producer and candidate, exact input bytes, SDK and ordered
  dependencies, options, environment and scenario. Run each on independent
  copies. Invoke production providers in their original order. Keep a frozen
  test oracle outside production. A second invocation of the new implementation
  cannot serve as the old oracle.
* Compare analysis, apply and repeat runs. Assert the full relative file set
  and bytes, generated and removed files, ordered edits, locations, before and
  after text, confidence, change IDs, accepted and hidden outcomes, refusal
  IDs, reasons, errors and registration coverage. Include positive, unrelated,
  malformed, ambiguous, shadowed, missing SDK, conflicting and late multi-file
  refusal controls. Snapshot both trees before every rejection and demand zero
  mutations on both sides. A comparator that only checks change sites and a
  blocking boolean is insufficient.
* Replay previously verified real-mod passes **and refusals** with the same
  prerequisites and required scenarios. Compare outputs and diagnostics,
  including pre-existing warnings. Apply the [Strict reuse rules](../BENCHMARKING.md)
  to unchanged evidence. Record missing inputs as pending. Keep SDK availability,
  JUnit results, conversion parity, native runtime and client acceptance separate.
  Any unexplained drift or missing required parity blocks promotion.

## Machine gate and burn-down

Run both checks from the repository root.

```sh
python -B scripts/rules.py check --snapshots
python -B scripts/rules.py check-protocol
```

The component runner executes both management gates before selected tests,
with snapshot verification available separately. The second command emits
one `modporter.protocol-scorecard.v1` JSON object and
exits nonzero on violations. It scans the whole registered catalog without
filters. The ordered tiers are `LEGACY` (no v2 table), `SHADOW_ONLY` (validated
table without complete production binding) and `LIVE_UNIFIED` (packaged,
inventoried resources bound by every provider). Tier measures declarative
execution only. Gradle, registration, handler and fallback checks are separate.

An absent baseline entry requires live execution, shared parsing and zero
exceptions. Existing entries set a minimum tier and pin known scanner and
registration debt by component-relative file and pass class. The only historical fallback
is the exact reporting statement already identified by `rules.py`. A new
site, repeated occurrence, missing pipeline, stale route, new unregistered
pass file, unbound handler or tier regression fails. Raise the floor and
remove paid exceptions in the same reviewed change as each promotion. Never
regenerate the baseline to absorb a failure.

The scanner checks direct source patterns, literal IDs, the documented factory
and handler forms, and strict v2 schema validation. A Gradle-related file with
scanner signatures is a review candidate even if it also calls the parser.
`UNVERIFIED` means no positive parser evidence. Source scans cannot prove
control flow, dynamic registration, guard truth, implicit defaults, transaction
safety or runtime equivalence. Test those through real providers.

## Amendments and stop conditions

When a real case cannot be represented losslessly, stop cutover and keep the
last verified producer and tier. File a minimal reproducer with route, pinned
input references, expected behavior, current rejection and affected operations.
Propose the narrowest versioned change and review both directions, collision
rules, compatibility and existing tables. Require maintainer review, paired
Kotlin/Python validation tests, negative controls, schema and documentation
updates, and the full equivalence evidence before raising the tier. A breaking
wire change requires a new schema version. Never overload a namespace, invent
a parameter or suppress a refusal to make a table load.

The Forge 1.7.10 to 1.8.9 member table demonstrates this boundary.
`Forge1710MemberIdentityTest` reads its field and method rows. The target
field and zero-argument method share a name on both `EntityZombie`
(`isBreakDoorsTaskSet`) and `InventoryBasic` (`hasCustomName`). The v2
signature collapses each pair to one key, so two individually valid
`MEMBER_RENAME` rules trigger `AMBIGUOUS_TARGET` together. Member kind must
survive serialization, validation, planning and reverse projection before
this route can migrate those mappings.
