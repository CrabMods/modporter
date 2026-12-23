# Repository Instructions

<!-- modporter-public-testing:start -->
## Public build and runtime gates

- Use `mod-build.ps1 build` as the canonical build. It runs the repository's
  Gradle wrapper and public `gradle/modporter-testing.gradle` hook without
  contacting a private release or account.
- `MODPORTER_PRIVATE_FRAMEWORK_ROOT` may point to a separate ignored local
  sidecar. When selected, its authenticated `ensure` gate must pass before the
  public build starts; missing, stale, changed, or inaccessible sidecars fail
  the command without falling back to the public profile.
- Never let uncoordinated Minecraft runtimes reuse the same game directory,
  save, or port. Batch compatible scenarios and reset scenario-owned state
  between cases.
<!-- modporter-public-testing:end -->

## Rule management

- Start each route from the current component API. Check `python -B scripts/rules.py list`
  and look up both directions before adding a new transformation. Keep ownership,
  tests and version-specific behavior in the backend.
- Follow [the rule contract guide](docs/rules/README.md). Register each component
  route in `docs/rules/pipelines/` and record reviewed relationships in
  `docs/rules/contracts/`. Keep development snapshots out of executable registries.
- Require explicit preconditions. Leave unrelated symbols alone. Reject relevant
  inputs with missing proof, ambiguous ownership or conflicting rules. Never guess
  a default, retry with a weaker rule or introduce a fallback.
- Run `python -B scripts/rules.py check` and the component checks. Inspect both
  source snapshots when changing a cross-branch binding. Catalog review alone
  never qualifies a runtime or reverse route.

## Build dependencies

- Reuse the [shared dependency setup](https://github.com/CrabMods/modporter-dependencies/blob/3fcbb70b66a41482cbea13729066f19a61fad0a4/README.md) at the SHA pinned by CI. Set the build's isolated `GRADLE_USER_HOME` to the same home passed to `prepare`.
- For a real source or generated mod project, pass its exact `gradle/wrapper/gradle-wrapper.properties` as `--wrapper` to the shared bootstrap. Keep the project's Gradle and Java versions and record any unresolved coordinate or URL.
- Match the [dependency pipeline](https://github.com/CrabMods/modporter-dependencies/tree/3fcbb70b66a41482cbea13729066f19a61fad0a4/pipelines) to the migration route. For example, use `--pipeline forge-1.16.5-to-1.18.2` when preparing its wrapper and fetching pinned archives.

## Release verification across all routes

- Compare the candidate with the last published release. Run Strict only on
  affected routes. Review changes to shared code for every route they affect.
  Retain the last verified version and evidence for unaffected routes.
- On an affected route, check each mod independently. Reuse a valid conversion
  when its inputs match. Reuse native checks when the complete mod payload,
  ordered runtime dependencies, environment and scenario match and the original
  evidence passes the current reader. Record the original tested artifact and
  the new producer separately. Rerun only changed cases or missing checks.
- Follow [the release and cache procedure](docs/BENCHMARKING.md#release-scope-and-evidence-reuse).
  Keep SDKs, upstream binaries, machine paths and raw game evidence private.

## Strict diagnostics

Follow [Strict runtime diagnostics](docs/BENCHMARKING.md#strict-runtime-diagnostics-for-every-migration-route)
for new runs, cached receipts and release checks. Preserve upstream behavior
when migrating APIs. Separate verified pre-existing diagnostics from new,
worse or unexplained ones. The latter block Strict. Do not change the
author's design to silence a diagnostic. Keep required behavior, registration,
world and test assertions mandatory. Exercise both positive and negative
controls before reporting success.

## Strict integration dependencies

- When a required integration has no verified target-version artifact, add the
  dependency as a prerequisite port and continue the intake and verification
  under the current strict batch. See [the batch procedure](docs/BENCHMARKING.md#second-strict-batch).
- Preserve the original integration and the required runtime scenario. Record
  unavailable inputs and proceed with independent scenarios while the dependency
  is pending.

## Task artifact cleanup

- On Windows, send authorized obsolete task artifacts to the Recycle Bin by
  default. Permanent deletion and emptying the Recycle Bin require explicit
  user instructions.
- Verify each literal target stays inside its named task directory, has no
  reparse points, and is not used by an active process. Preserve original
  inputs, real saves, current acceptance evidence, and unrelated work.
- A `blocked by policy` rejection does not complete cleanup. Record the exact
  rejected action, then use the authorized recoverable Recycle Bin operation
  for the same scoped target. Do not retry permanent deletion through another
  tool or disable an approval guard.
- Verify the original path is absent and the Recycle Bin metadata and payload
  identify that exact target. Report it as recycled; do not claim disk space
  was freed. If recycling itself fails, preserve the target and report the
  concrete remaining blocker.
