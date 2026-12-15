package com.modporter.registry

import com.modporter.dependencies.PortCandidateCatalog
import java.nio.file.Path

/**
 * Options that affect pipeline behavior, passed from CLI to passes.
 */
data class PipelineOptions(
    val offline: Boolean = false,
    val resolveDeps: Boolean = true,
    val addToolCredit: Boolean = false,
    val toolCreditName: String = "ModPorter",
    val toolCreditUrl: String = "https://github.com/CrabMods/modporter",
    val portCandidates: PortCandidateCatalog = PortCandidateCatalog.EMPTY,
    val sdkPair: SdkPair? = null
)
