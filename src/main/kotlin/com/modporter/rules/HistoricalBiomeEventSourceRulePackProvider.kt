package com.modporter.rules

import com.modporter.routes.MigrationContext
import com.modporter.rules.forge1182to1192.TypedBiomeEventFamilyProof
import java.nio.file.Path

/** Explicit, read-only backend source review. This is not native event authority or source application. */
interface HistoricalBiomeEventSourceRulePackProvider : RulePackProvider {
    /** The operator's manifest pin is not inferred from the supplied source tree. */
    fun previewHistoricalBiomeEventSources(
        context: MigrationContext,
        sourceRoot: Path,
        originalArtifactManifest: Path,
        operatorManifestSha256: String
    ): TypedBiomeEventFamilyProof.Family
}
