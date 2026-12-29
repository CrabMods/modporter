package com.modporter.rules.neoforge262to2612

import com.modporter.core.pipeline.GradleModLayout
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

internal data class Neo262Plan(val result: PassResult, val edits: Map<Path, String> = emptyMap()) {
    fun apply(root: Path): PassResult {
        if (result.errorCount != 0) return result.copy(changes = emptyList())
        Neo262Transaction().publish(root, edits)
        return result
    }
}

// Keep absolute paths and source text inside the planner. Report paths are rooted at
// the original build, independent of the module and the location of either report.
private class ReportPath(private val relative: Path) : Path by relative {
    override fun toString() = relative.invariantSeparatorsPathString
}

private fun PassResult.forReport(root: Path): PassResult {
    fun relative(file: Path): Path {
        val absolute = file.toAbsolutePath().normalize()
        require(absolute.startsWith(root)) { "Migration finding outside the project" }
        val local = root.relativize(absolute)
        return if (local.fileSystem.separator == "/") local else ReportPath(local)
    }
    fun safe(text: String): String = if (unsafeReportText.containsMatchIn(text)) {
        "Source details omitted (local path or private value)"
    } else text.take(512)
    return copy(
        changes = changes.map {
            it.copy(file = relative(it.file), description = safe(it.description), before = "", after = "")
        },
        refusals = refusals.map { it.copy(file = relative(it.file), reason = safe(it.reason)) },
        errors = errors.map(::safe),
    )
}

private val unsafeReportText = Regex("""(?i)(?:[a-z]:[\\/]|\\|(?:^|[^\w.])\/|file:|password|secret|token\s*[:=]|[\r\n])""")

/**
 * Pipeline snapshots each pass result immediately. Plan once, then return each
 * pass's own outcomes only after publication or veto. The first refusal still
 * aborts later passes and their rule registrations remain visible as unrun.
 */
private class Neo262Route(private val steps: List<Pair<Pass, (Path) -> Neo262Plan>>) {
    private val results = ArrayDeque<PassResult>()
    private var root: Path? = null

    fun passes(): List<Pass> = steps.mapIndexed { index, (step, _) ->
        object : ProjectScopedPass {
            override val name = step.name
            override val order = step.order
            override val migratesBuildRoot = step.migratesBuildRoot
            override val registeredRuleIds = step.registeredRuleIds

            override fun analyze(projectDir: Path): PassResult {
                if (index == 0) root = projectDir
                return step.analyze(projectDir).forReport(root ?: projectDir)
            }

            override fun apply(projectDir: Path): PassResult {
                if (index == 0) run(projectDir)
                return results.removeFirst().also { check(it.passName == step.name) }
            }

            override fun finishProject(projectDir: Path) {
                results.clear()
                root = null
            }
        }
    }

    private fun run(project: Path) {
        check(results.isEmpty())
        val module = GradleModLayout.modModule(project)
        val edits = linkedMapOf<Path, String>()
        for ((step, plan) in steps) {
            val next = plan(if (step.migratesBuildRoot) project else module)
            results.addLast(next.result.forReport(project))
            if (next.result.errorCount != 0) {
                for (i in results.indices) results[i] = results[i].copy(changes = emptyList())
                return
            }
            for ((path, content) in next.edits) {
                check(edits.put(path, content) == null) { "Conflicting migration edits" }
            }
        }
        Neo262Transaction().publish(project, edits)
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

    fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.source.platform == SOURCE_PLATFORM && context.target.platform == TARGET_PLATFORM) {
            "Rule pack neoforge262-neoforge2612 only supports $SOURCE_PLATFORM -> $TARGET_PLATFORM, " +
                "got ${context.source.platform} -> ${context.target.platform}"
        }
        val build = Neo262To2612BuildPass(context)
        val api = Neo262To2612ApiPass(context, Neo262ColorBindings(options.offline || !options.resolveDeps))
        val resources = Neo262To2612ResourcesPass(context)
        return Neo262Route(listOf(build to build::plan, api to api::plan, resources to resources::plan)).passes()
    }
}
