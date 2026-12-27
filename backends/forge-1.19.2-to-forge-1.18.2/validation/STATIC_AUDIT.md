# Forge 1.19.2 to Forge 1.18.2 static audit

## Shared Gradle parser (P1.01)

The incoming commit `43b8f807a3bea5043eee39c7c42b59ab1d11f3d3` and
`e98de8eb9` have the same `src/main` tree, `7b62e8ab5f31ae71926f95f33ce30ef2457fdba8`.
Neither tree contains `GradleDslParser`. The shared-parser gate remains open.
The backend uses Groovy's parse and conversion phases for path declarations
and publishing-block ownership. Other build and settings edits still use
route-specific logic. This does not qualify as shared-parser integration.

## Acceptance boundary

`LINUX_JVM_PENDING`. Local checks cover rule inventory, scope, source structure
and Python archive controls. The Kotlin tests require a Linux build with the
backend dependencies, including Groovy 4.0.28 and Tomlj 1.1.1. Transaction
fixtures use disposable marker archives and do not establish SDK compatibility.
The archive control exercises bytes in memory and does not load a mod.

The transaction rejects linked inputs and unsupported path expressions.
A blocking result publishes no files. Separate output must be absent or empty.
In-place publication replaces changed files and adds new ones, leaving generated
directories alone. Publication requires atomic moves on the destination filesystem.
An incomplete rollback preserves the transaction directory and its backup tree.

Constructor calls requiring an unproved argument removal, conditional datagen
registration and explicit five-argument model layers are refused. Platform
dependency ranges are checked against the route profiles. Unsupported or
ambiguous metadata requires review.

## Producer binding (P2.03)

Existing runtime receipts remain historical. They do not bind the current
porter source commit. A fresh producer build must bind the exact porter commit,
source manifest, SDK lock, producer, report and target digest before Strict
credit can be attributed to this revision.
