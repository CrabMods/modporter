package com.modporter.rules.neoforge262to2612

import com.modporter.core.pipeline.Pass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext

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
        return listOf(
            Neo262To2612BuildPass(context),
            Neo262To2612ApiPass(context),
            Neo262To2612ResourcesPass(context),
        )
    }
}
