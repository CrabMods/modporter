package com.modporter.rules.fabric1182to1192

import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.io.path.readText
import kotlin.io.path.writeText
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider

/**
 * Rule pack migrating native Yarn Fabric 1.18.2 mods to Yarn Fabric 1.19.2
 * using paired SDK locks, JavaParser symbol resolution, and Javassist bytecode contracts.
 */
class Fabric1182ToFabric1192RulePackProvider : RulePackProvider {
    override val id = "fabric1182-fabric1192"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> =
        passes(Fabric1182SdkContext(options.sdkPair))

    internal fun passes(sdk: Fabric1182SdkContext): List<Pass> {
        val edits = Fabric1182Edits()
        return listOf(
            Fabric1182GradleBuildPass(sdk, edits),
            Fabric1182TypedApiPass(sdk, edits),
            Fabric1182ResourceAndValidationPass(sdk, edits),
        )
    }
}

/** Hold proposed changes until every pass has accepted this project, including Java validation. */
internal class Fabric1182Edits {
    private val replacements = linkedMapOf<Path, String>()
    private val relocations = linkedMapOf<Path, Pair<Path, String>>()

    fun replace(path: Path, content: String) {
        replacements[path] = content
    }

    fun effectiveText(path: Path): String = replacements[path] ?: path.readText()

    fun relocate(source: Path, target: Path, content: String) {
        check(target !in relocations) { "Duplicate resource destination: $target" }
        relocations[target] = source to content
    }

    fun publish() {
        for ((target, move) in relocations) {
            Files.createDirectories(target.parent)
            Files.writeString(target, move.second, StandardOpenOption.CREATE_NEW)
        }
        for ((path, content) in replacements) path.writeText(content)
        for ((source, _) in relocations.values) Files.delete(source)
    }

    fun clear() {
        replacements.clear()
        relocations.clear()
    }
}

/** ProjectScopedPass aborts on refusal and the pipeline always clears its state in finally. */
internal abstract class Fabric1182PlannedPass(
    private val shared: Fabric1182Edits?,
    private val last: Boolean = false,
) : ProjectScopedPass {
    protected abstract fun plan(projectDir: Path, edits: Fabric1182Edits): PassResult

    final override fun analyze(projectDir: Path): PassResult =
        plan(projectDir, shared ?: Fabric1182Edits())

    final override fun apply(projectDir: Path): PassResult {
        val edits = shared ?: Fabric1182Edits()
        val result = plan(projectDir, edits)
        if (result.errorCount == 0 && (last || shared == null)) edits.publish()
        return result
    }

    final override fun finishProject(projectDir: Path) {
        shared?.clear()
    }
}
