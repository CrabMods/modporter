package com.modporter.core.pipeline

import java.nio.file.Path

/**
 * A final pass that judges the outcome of the passes before it, such as a compile gate over the migrated sources.
 * It receives their filtered results in both modes, and it is still invoked when an earlier project-scoped pass
 * aborted the pipeline, so it can record that it did not run. When [precedingResults] hold errors or skipped
 * source shapes it must not change the project and should return a note saying so.
 * The handoff is scoped to one [Pipeline.run] invocation and never persists across projects.
 */
interface OutcomeGatePass : Pass {
    fun analyze(projectDir: Path, precedingResults: List<PassResult>): PassResult
    fun apply(projectDir: Path, precedingResults: List<PassResult>): PassResult
}
