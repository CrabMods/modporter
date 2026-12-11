package com.modporter.rules.backport

import com.modporter.core.provenance.VerifiedJavaNativeSpans.Artifact
import java.nio.file.Path

/** Separate deployment tool. Not registered with the ordinary ModPorter CLI. */
object Forge1192OwnerFeatureStage {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 6) {
            "Usage: Forge1192OwnerFeatureStage PREVIEW_MANIFEST SOURCE RUNTIME_SHA256 RUNTIME_JAR OWNER_CONF NEW_EXTERNAL_DESTINATION"
        }
        ReviewedForge1192DimensionKey.exportUnsignedStage(
            Path.of(args[0]), Path.of(args[1]), Artifact(Path.of(args[3]), args[2]), Path.of(args[4]), Path.of(args[5]),
        )
    }
}
