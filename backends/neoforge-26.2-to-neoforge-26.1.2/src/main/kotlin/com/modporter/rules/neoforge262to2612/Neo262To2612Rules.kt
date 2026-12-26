package com.modporter.rules.neoforge262to2612

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * Route-scoped staging coordinator that buffers file edits across Build, API, and Resources
 * passes and flushes them to disk only after all passes complete with zero errors and zero refusals.
 */
internal class Neo262To2612StagingCoordinator(private val expectedPasses: Int) {
    private val stagedEdits = linkedMapOf<Path, String>()
    private val recordedPasses = linkedSetOf<String>()
    private var anyWriteMode = false
    private var failed = false
    private var flushed = false

    fun recordPass(
        passName: String,
        writeMode: Boolean,
        edits: Map<Path, String>,
        hasBlockingFindings: Boolean,
    ) {
        if (flushed) {
            reset()
        }
        recordedPasses += passName
        if (writeMode) {
            anyWriteMode = true
            stagedEdits.putAll(edits)
        }
        if (hasBlockingFindings) {
            failed = true
        }
    }

    fun flushIfReady() {
        if (flushed) return
        flushed = true
        if (!anyWriteMode || failed || recordedPasses.size < expectedPasses) {
            stagedEdits.clear()
            return
        }
        for ((file, content) in stagedEdits) {
            file.parent?.let { Files.createDirectories(it) }
            file.writeText(content)
        }
        stagedEdits.clear()
    }

    private fun reset() {
        stagedEdits.clear()
        recordedPasses.clear()
        anyWriteMode = false
        failed = false
        flushed = false
    }
}

object Neo262To2612Rules {
    const val SOURCE_PLATFORM = "neoforge@26.2"
    const val TARGET_PLATFORM = "neoforge@26.1.2"
    const val TARGET_MC_VERSION = "26.1.2"
    const val TARGET_MC_RANGE = "[26.1.2]"
    const val TARGET_NEO_VERSION = "26.1.2.126"
    const val TARGET_NEO_RANGE = "[26.1.2.126,)"
    const val TARGET_MODDEV_VERSION = "2.0.148"
    const val TARGET_GRADLE_VERSION = "9.2.1"
    const val TARGET_JAVA_RELEASE = 25

    const val SOURCE_RESOURCE_FORMAT_MAJOR = 88
    const val SOURCE_RESOURCE_FORMAT_MINOR = 0
    const val TARGET_RESOURCE_FORMAT_MAJOR = 84
    const val TARGET_RESOURCE_FORMAT_MINOR = 0

    const val SOURCE_DATA_FORMAT_MAJOR = 107
    const val SOURCE_DATA_FORMAT_MINOR = 1
    const val TARGET_DATA_FORMAT_MAJOR = 101
    const val TARGET_DATA_FORMAT_MINOR = 1

    fun create(context: MigrationContext, @Suppress("UNUSED_PARAMETER") options: PipelineOptions): List<Pass> {
        require(context.source.platform == SOURCE_PLATFORM && context.target.platform == TARGET_PLATFORM) {
            "Rule pack neoforge262-neoforge2612 only supports $SOURCE_PLATFORM -> $TARGET_PLATFORM, " +
                "got ${context.source.platform} -> ${context.target.platform}"
        }
        val staging = Neo262To2612StagingCoordinator(expectedPasses = 3)
        return listOf(
            Neo262To2612BuildPass(context, staging),
            Neo262To2612ApiPass(context, staging),
            Neo262To2612ResourcesPass(context, staging),
        )
    }
}
