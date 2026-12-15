package com.modporter.registry

import com.modporter.core.pipeline.Pass
import com.modporter.mapping.MappingDatabase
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
) {
    // Run-local I/O state is neither a pipeline option nor part of its public data contract.
    @get:JvmSynthetic
    internal val portOutput = com.modporter.core.pipeline.ProjectCopy.PortOutput()

    @get:JvmSynthetic
    val copiedOutput: com.modporter.core.pipeline.ProjectCopy.CopiedOutput?
        get() = portOutput.active

    /** Resolve only this invocation's lease, including passes built just before the copy. */
    @JvmSynthetic
    fun bindCopiedOutput(): () -> com.modporter.core.pipeline.ProjectCopy.CopiedOutput? = portOutput.bind()

    @JvmSynthetic
    fun copyForPort(source: Path, destination: Path): AutoCloseable =
        portOutput.copyForPort(source, destination)
}

/**
 * Describes a migration pipeline: source framework, target framework,
 * mapping files, and the passes to execute.
 */
data class PipelineDefinition(
    val id: String,
    val displayName: String,
    val sourceFramework: String,
    val targetFramework: String,
    val mappingsPrefix: String,
    val passFactory: (MappingDatabase, PipelineOptions) -> List<Pass>,
    val validationPatterns: List<String> = emptyList(),
    val detectionPatterns: List<String> = emptyList()
)
