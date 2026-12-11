package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Validates an existing conventional Forge AT, never replaces or broadens it. */
internal class ForgeAccessTransformerSurface(private val evidence: String) : ProjectScopedPass {
    override val name = "Forge access transformer symbol review"
    override val order = -2
    override val abortOnErrors = false
    override fun finishProject(projectDir: Path) {}
    override fun analyze(projectDir: Path) = review(projectDir)
    override fun apply(projectDir: Path) = review(projectDir)

    private fun review(projectDir: Path): PassResult {
        val project = projectDir.toAbsolutePath().normalize()
        val resource = "META-INF/accesstransformer.cfg"
        return try {
            val configs = listOf("src/main/resources", "src/generated/resources").map { root ->
                var path = project
                require(!Files.isSymbolicLink(path)) { "Symbolic project directory" }
                for (component in (root + "/" + resource).split('/')) {
                    path = path.resolve(component)
                    require(!Files.isSymbolicLink(path)) { "Symbolic conventional access transformer path" }
                }
                path
            }.filter { Files.exists(it, NOFOLLOW_LINKS) }
            if (configs.isEmpty()) return PassResult(name, emptyList())
            require(configs.size == 1) { "Conventional resources contain multiple access transformers; effective packaging is unknown" }
            val cfg = configs.single()
            require(Files.isRegularFile(cfg, NOFOLLOW_LINKS) && Files.size(cfg) <= 128 * 1024) { "Expected one bounded regular access transformer" }
            val report = TypedAccessTransformerSurface.review(Files.readAllBytes(cfg), evidence)
            val relative = project.relativize(cfg).toString()
            PassResult(name, emptyList(),
                notes = listOf(ReportNote(name, "$relative: ${report.count { it.stable() }} stable exact directives. " +
                    "The input file is preserved. Ordinary Gradle packaging, runtime transformation, and caller behavior are separate gates.")) +
                    report.filter { it.stable() }.map { ReportNote(name, "$relative:${it.line()}: ${it.detail()}") },
                skipped = report.filterNot { it.stable() }.map { "$relative:${it.line()}: ${it.detail()}; no write" })
        } catch (e: Exception) {
            PassResult(name, emptyList(), skipped = listOf("${e.message ?: "Unproved access transformer evidence"}; no write"))
        }
    }
}

