package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.modporter.core.pipeline.*
import com.modporter.routes.MigrationContext
import com.modporter.registry.PipelineOptions
import com.modporter.platforms.neoforge.NeoForgeSourceClasspath
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

object Neo2612Rules {
    fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        val symbols = NeoForgeSourceClasspath(context.source, options.offline || !options.resolveDeps, Neo2612ApiTypesPass::needsSymbols)
        val visuals = Neo2612ItemVisuals()
        return listOf(Neo1211SyntaxGate(), symbols, Neo2612BuildPass(context, options.portCandidates),
            Neo2612ApiTypesPass(context, { symbols.parserConfiguration() }, { requireNotNull(symbols.solver) }, visuals),
            Neo2612ResourcesPass(context, visuals), Neo2612ProvenancePass(context))
    }
}

/** Reject broken source before build/source writes; the target compiler owns API compatibility. */
private class Neo1211SyntaxGate : ProjectScopedPass {
    override val name = "NeoForge 1.21.1 source syntax"
    override val order = -3
    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = inspect(projectDir)
    override fun apply(projectDir: Path) = inspect(projectDir)
    private fun inspect(project: Path): PassResult {
        val source = project.resolve("src/main/java")
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        val errors = mutableListOf<String>()
        if (source.isDirectory()) Files.walk(source).use { files ->
            files.filter { it.isRegularFile() && it.extension == "java" }.sorted().forEach { file ->
                val result = parser.parse(file)
                if (!result.isSuccessful) errors += "$file: ${result.problems.joinToString()}"
            }
        }
        return PassResult(name, emptyList(), errors)
    }
}
