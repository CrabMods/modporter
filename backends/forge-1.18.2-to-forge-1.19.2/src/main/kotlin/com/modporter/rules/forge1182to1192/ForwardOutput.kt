package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.ProjectCopy
import com.modporter.registry.PipelineOptions
import java.nio.file.Files
import java.nio.file.Path

/** Bind before or during one copy. A detached pass uses only ordinary file permissions. */
internal class ForwardOutput private constructor(private val resolve: () -> ProjectCopy.CopiedOutput?) {
    @JvmOverloads
    constructor(lease: ProjectCopy.CopiedOutput? = null) : this({ lease })
    constructor(options: PipelineOptions) : this(options.bindCopiedOutput())
    internal constructor(output: ProjectCopy.PortOutput) : this(output.bind())

    fun writeString(path: Path, text: String) {
        val lease = resolve()
        if (lease == null) Files.writeString(path, text) else lease.writeString(path, text)
    }

    fun replaceCopiedGroup(
        sourceRoot: Path, edits: Map<Path, Pair<String, String>>, install: () -> Unit
    ): Boolean = resolve()?.replaceCopiedGroup(sourceRoot, edits, install) ?: false
}

internal fun PipelineOptions.forwardOutput(): ForwardOutput = ForwardOutput(this)
