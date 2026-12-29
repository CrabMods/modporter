# Fabric 26.1.2 to 26.2 validation boundaries

This backend parses Groovy and Kotlin Gradle scripts through the shared
`GradleDslParser`, applies span-safe `GradleDslTextEdit` replacements, and
accepts only direct, proven dependency and Loom declarations.

## Refusal evidence

Use a fresh project for each case. Before conversion and again before
cleanup, compare the full set of relative paths and entry kinds in the
input, any output and the surrounding sentinel directory. Include empty
directories, SHA-256 of every regular file, and the stored destination of
every symbolic link without following it. A previously absent output must
remain absent. Check the exact refusal, zero reported edits and zero applied
changes separately. An exit status alone proves none of these properties.

`Fabric262MigrationTest` exercises preview, both Java file orders, in-place
and separate output, and an injected validation failure after earlier edits
are visible in memory. `StagedProjectTest` injects publication and restore
failures. A failed restore must preserve the recovery copy and surface a
hard error. `ReportPrivacyTest` checks both report formats.

## Offline archive checks

Run `python -B -m unittest discover -s backends/fabric-26.1.2-to-fabric-26.2/validation -p test_smoke_payload.py`.
These synthetic ZIP checks exercise descriptor, archive and class identity.
They do not establish a successful JVM build, dependency resolution,
dedicated initialization, client readiness or release acceptance.

## Release evidence

For each affected tag, commit an independently reviewed
`acceptance-inputs-vX.Y.Z.json` in this directory. Use schema
`modporter.fabric262-inputs.v1`, `tag` equal to `vX.Y.Z` and `route` equal to
`fabric-26.1.2-to-fabric-26.2`. The `cases` and `refusals` objects map stable
case IDs to upstream Git commits or SHA-256 input digests. Include every
reviewed input exactly once. Reclassify a former refusal only after verifying
its new outcome. Pin `producerRun`, `producerCommit` and `producerSha256` from
the successful package CI run that supplied the Strict ZIP. Do not generate
pins from the candidate report. Release verifies the run's commit, branch
ancestry and Windows ZIP receipt against the accepted package.

`docs/verification-X.Y.Z-fabric262.json` uses
`modporter.fabric262-observations.v1`. Bind `sourcePlanSha256` to the plan bytes
with LF line endings. Both successes and refusals must identify the accepted
ZIP in `testedProducer`, the same `sdkLockSha256` and their own `portLogSha256`.
Record the full-tree comparison in `beforeTreeSha256` and `afterTreeSha256` for
each refusal. Keep the underlying logs, SDKs and trees private. The dedicated
reader in `scripts/release_scope.py` also checks native client, server restart,
GameTest, world restoration and diagnostic evidence. Release coverage counts
only successfully verified cases. Use `verified-upstream-and-vanilla.v4` for
new diagnostics. Each server boot, client, GameTest, world and diagnostic
receipt must have a distinct digest across all cases and phases.
