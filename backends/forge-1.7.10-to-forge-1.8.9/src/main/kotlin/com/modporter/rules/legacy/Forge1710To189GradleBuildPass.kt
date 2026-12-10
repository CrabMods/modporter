package com.modporter.rules.legacy

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.Path

/** Explicitly fail for custom/unproved build layouts; never silently invent dependencies. */
internal class Forge1710To189GradleBuildPass : ProjectScopedPass {
    override val name = "Legacy ForgeGradle 2.1 SDK migration"
    override val order = 110

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        val relative = Path.of("build.gradle")
        val file = project.resolve(relative)
        if (!Files.isRegularFile(file) || Files.exists(project.resolve("build.gradle.kts"))) {
            return PassResult(name, emptyList(), listOf("Expected a single ForgeGradle build.gradle"))
        }
        val before = Files.readString(file)
        val props = project.resolve("gradle.properties")
        val result = Forge1710To189GradleBuild.rewrite(before, if (Files.isRegularFile(props)) Files.readString(props) else "")
        result.unsupported?.let { return PassResult(name, emptyList(), listOf("$relative: $it")) }
        val after = result.source
        val changes = result.edits.map {
            Change(relative, it.line, "Pin Forge 1.8.9 build declaration", it.before, it.after,
                Confidence.HIGH, "forge1710-forge189-gradle-sdk")
        }
        if (apply && after != before) Files.writeString(file, after)
        return PassResult(name, changes)
    }
}
