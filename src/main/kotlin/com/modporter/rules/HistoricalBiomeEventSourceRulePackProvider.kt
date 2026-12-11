package com.modporter.rules

import com.modporter.routes.MigrationContext
import java.nio.file.Path

/** Explicit, read-only backend source review. This is not native event authority or source application. */
interface HistoricalBiomeEventSourceRulePackProvider : RulePackProvider {
    /** The operator's manifest pin is not inferred from the supplied source tree. */
    fun previewHistoricalBiomeEventSources(
        context: MigrationContext,
        sourceRoot: Path,
        originalArtifactManifest: Path,
        operatorManifestSha256: String
    ): HistoricalSourcePreview.Family
    /** Review only: implicit, named and unauthenticated inline payloads never mint a compatibility receipt. */
    fun previewHistoricalInlineCarrier(
        context: MigrationContext,
        evidence: HistoricalInlineCarrierPreview.Request
    ): HistoricalInlineCarrierPreview.Decision
}
