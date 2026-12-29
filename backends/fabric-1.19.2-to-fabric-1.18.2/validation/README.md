# Fabric 1.19.2 to 1.18.2 verification

The shared Gradle parser gate (P1.01) is aligned with `origin/main`:
`Fabric1192GradleDsl` delegates Groovy/Kotlin DSL lexing, balance diagnostics,
and non-overlapping span edits directly to `com.modporter.core.pipeline.GradleDslParser`.

The route is registered for automatic component ZIP SDK preparation
(`scripts/zip_sdk.py`) and zero-lock CLI execution via `smoke_runner.py`
(`--distribution` with `zip_consumer.launcher`, no `-jar`, no mandatory `--sdk-lock`).

Run the archive controls without building a mod using
`python -B -m unittest discover -s backends/fabric-1.19.2-to-fabric-1.18.2/validation -p test_smoke_runner.py`.
The smoke runner derives the expected mod identity and entrypoint classes
from the source descriptor and the archive name from Gradle properties.
It refuses an unproved archive identity. These checks do not exercise the
loader, Kotlin passes, or Strict scenarios.
