package com.modporter.rules.neoforge2612to262

import com.modporter.core.pipeline.*
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import java.io.IOException
import java.nio.file.Path

object Neo262Rules {
    const val SOURCE_PLATFORM = "neoforge@26.1.2"
    const val TARGET_PLATFORM = "neoforge@26.2"
    const val TARGET_MC_VERSION = "26.2"
    const val TARGET_MC_RANGE = "[26.2]"
    const val TARGET_NEO_VERSION = "26.2.0.95"
    const val TARGET_NEO_RANGE = "[26.2.0.95,)"
    const val TARGET_MODDEV_VERSION = "2.0.151"
    const val TARGET_GRADLE_VERSION = "9.2.1"
    const val TARGET_JAVA_RELEASE = 25

    const val SOURCE_RESOURCE_FORMAT_MAJOR = 84
    const val SOURCE_RESOURCE_FORMAT_MINOR = 0
    const val TARGET_RESOURCE_FORMAT_MAJOR = 88
    const val TARGET_RESOURCE_FORMAT_MINOR = 0

    const val SOURCE_DATA_FORMAT_MAJOR = 101
    const val SOURCE_DATA_FORMAT_MINOR = 1
    const val TARGET_DATA_FORMAT_MAJOR = 107
    const val TARGET_DATA_FORMAT_MINOR = 1

    fun create(context: MigrationContext, @Suppress("UNUSED_PARAMETER") options: PipelineOptions): List<Pass> {
        require(context.source.platform == SOURCE_PLATFORM && context.target.platform == TARGET_PLATFORM) {
            "Rule pack neoforge2612-neoforge262 only supports $SOURCE_PLATFORM -> $TARGET_PLATFORM, " +
                "got ${context.source.platform} -> ${context.target.platform}"
        }
        return coordinated(context)
    }

    internal fun coordinated(
        context: MigrationContext,
        checkpoint: (Neo262Project.Step, Path) -> Unit = { _, _ -> },
    ): List<Pass> {
        val build = Neo262BuildPass(context)
        val api = Neo262ApiPass(context)
        val resources = Neo262ResourcesPass(context)
        val passes: List<ProjectScopedPass> = listOf(build, api, resources)
        val plans: List<(Path, Neo262Project) -> PassResult> = listOf(build::plan, api::plan, resources::plan)

        // Pipeline snapshots each result immediately. Plan the entire route before returning
        // the first applied count, then supply the committed results in their original slots.
        val committed = ArrayDeque<Pair<Path, PassResult>>()
        fun prepare(root: Path) {
            check(committed.isEmpty())
            val project = Neo262Project(root, checkpoint)
            val module = GradleModLayout.modModule(root)
            val results = mutableListOf<PassResult>()
            for ((index, plan) in plans.withIndex()) {
                val dir = if (passes[index].migratesBuildRoot) root else module
                val result = try {
                    plan(dir, project)
                } catch (_: IOException) {
                    PassResult(passes[index].name, emptyList(), errors = listOf("Cannot read a verified project input."))
                }
                results += result.relativeTo(root)
                if (result.errorCount != 0) break
            }
            project.finish(results, write = true).forEachIndexed { index, result ->
                committed.addLast((if (passes[index].migratesBuildRoot) root else module) to result)
            }
        }
        return passes.mapIndexed { index, pass ->
            object : ProjectScopedPass by pass {
                override val registeredRuleIds = pass.registeredRuleIds
                override fun analyze(projectDir: Path) = pass.analyze(projectDir).relativeTo(projectDir)
                override fun apply(projectDir: Path): PassResult {
                    if (index == 0) prepare(projectDir)
                    val (dir, result) = committed.removeFirst()
                    check(dir == projectDir && result.passName == name) { "Unexpected NeoForge 26.2 pass order or scope" }
                    return result
                }

                override fun finishProject(projectDir: Path) {
                    committed.clear()
                    pass.finishProject(projectDir)
                }
            }
        }
    }

    private fun PassResult.relativeTo(root: Path) = copy(
        changes = changes.map { it.copy(file = root.relativize(it.file)) },
        refusals = refusals.map { it.copy(file = root.relativize(it.file)) },
    )
}
