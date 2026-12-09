package com.modporter.rules.legacy

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.SourceMask
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** Explicitly fail for custom/unproved build layouts; never silently invent dependencies. */
internal class Forge1710To189GradleBuildPass : Pass {
    override val name = "Legacy ForgeGradle 2.1 SDK migration"
    override val order = 110

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(project: Path, apply: Boolean): PassResult {
        val relative = Path.of("build.gradle")
        val file = project.resolve(relative)
        if (!Files.isRegularFile(file) || Files.exists(project.resolve("build.gradle.kts"))) {
            return PassResult(name, emptyList(), listOf("Expected a single literal ForgeGradle build.gradle"))
        }
        val before = Files.readString(file)
        val result = Forge1710To189GradleBuild.rewrite(before)
        result.unsupported?.let { return PassResult(name, emptyList(), listOf("$relative: $it")) }
        var after = result.source
        val changes = result.edits.map {
            Change(relative, it.line, "Pin Forge 1.8.9 build declaration", it.before, it.after,
                Confidence.HIGH, "forge1710-forge189-gradle-sdk")
        }.toMutableList()
        if (Files.isRegularFile(project.resolve("src/main/java/com/piepenguin/rfwindmill/RFWindmill.java"))) {
            try {
                Forge1710To189WindmillApiPass.verifyTargetPackagingTree(project)
                val packed = rfApiOutput(after)
                if (packed != after) {
                    changes += Change(relative, after.count { it == '\n' } + 1,
                        "Bundle the audited target API classes and original BuildCraft license", "",
                        packed.substring(after.length), Confidence.HIGH, "forge1710-forge189-rf-api-jar")
                    after = packed
                }
            } catch (e: IOException) {
                return PassResult(name, emptyList(), listOf("$relative: ${e.message}"))
            } catch (e: IllegalArgumentException) {
                return PassResult(name, emptyList(), listOf("$relative: ${e.message}"))
            }
        }
        if (apply && after != before) Files.writeString(file, after)
        return PassResult(name, changes)
    }

    companion object {
        private val jarBlock = Regex("""\bjar[ \t]*\{""")

        internal fun rfApiOutput(source: String): String {
            val newline = if ("\r\n" in source) "\r\n" else "\n"
            val block = """
                jar {
                    from(sourceSets.api.output)
                    from("src/api/java/buildcraft/LICENSE") {
                        into("buildcraft")
                    }
                }
            """.trimIndent().replace("\n", newline)
            if (source.endsWith(newline + block + newline) &&
                jarBlock.findAll(SourceMask.mask(source)).count() == 1) return source
            require(!jarBlock.containsMatchIn(SourceMask.mask(source))) { "Unrecognized RF jar layout" }
            return source + newline + block + newline
        }
    }
}
