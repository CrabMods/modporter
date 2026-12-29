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
