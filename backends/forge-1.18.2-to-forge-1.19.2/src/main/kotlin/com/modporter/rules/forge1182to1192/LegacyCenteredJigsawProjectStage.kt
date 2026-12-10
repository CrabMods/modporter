package com.modporter.rules.forge1182to1192

import java.security.MessageDigest
import java.util.HexFormat

/**
 * Treat the old configured feature resources as one compatibility family: a missing
 * native proof for even one known member withholds every source change in this stage.
 * Takes immutable snapshots only. The route writer still has to recheck hashes and
 * commit these changes atomically together with the authenticated Java registration changes.
 */
internal object LegacyCenteredJigsawProjectStage {
    data class FileSnapshot(val relativeResource: String, val original: String)
    data class WriteBeforeMutation(val source: String, val sourceSha256: String, val destination: String, val content: String)
    sealed interface Result {
        data class Transaction(val writes: List<WriteBeforeMutation>) : Result
        data class Hold(val path: String, val why: String) : Result
        data object NoReachableFile : Result
    }

    fun plan(
        configuredFiles: List<FileSnapshot>,
        existingTargetPaths: Set<String>,
        evidenceByOriginalPath: Map<String, RegisteredCenteredJigsawAlias>,
    ): Result {
        if (configuredFiles.isEmpty()) return Result.NoReachableFile
        if (configuredFiles.size > 10_000 || existingTargetPaths.size > 100_000) {
            return Result.Hold("", "Structure registry closure exceeds bounded proof scope")
        }
        val actual = configuredFiles.map { it.relativeResource }
        if (actual.toSet().size != actual.size || evidenceByOriginalPath.keys != actual.toSet()) {
            return Result.Hold("", "Native producer witnesses must cover each configured resource exactly once")
        }
        // Budget by UTF-16 code units before any parsing or hashing, also covers malformed inputs.
        if (configuredFiles.sumOf { it.original.length.toLong() } > 20_000_000L) {
            return Result.Hold("", "Original structure resource graph exceeds bounded proof scope")
        }
        val destinations = mutableSetOf<String>()
        val changes = mutableListOf<WriteBeforeMutation>()
        for (row in configuredFiles.sortedBy { it.relativeResource }) {
            val path = row.relativeResource
            // Determine the real target path only from the strict parser. No unvalidated
            // input path is used to look up an existing destination or drive a write.
            when (val plan = LegacyCenteredJigsawData.plan(path, row.original, false, evidenceByOriginalPath[path])) {
                LegacyCenteredJigsawData.Outcome.Unchanged -> return Result.Hold(path, "Expected a canonical legacy configured-structure resource")
                is LegacyCenteredJigsawData.Outcome.Hold -> return Result.Hold(path, plan.reason)
                is LegacyCenteredJigsawData.Outcome.Move -> {
                    if (!destinations.add(plan.target) || plan.target in existingTargetPaths) {
                        return Result.Hold(path, "An existing or duplicate target resource would be overwritten")
                    }
                    changes += WriteBeforeMutation(plan.source, sha256(row.original), plan.target, plan.output)
                }
            }
        }
        return Result.Transaction(changes.toList())
    }

    private fun sha256(text: String): String = HexFormat.of().formatHex(
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)),
    )
}
