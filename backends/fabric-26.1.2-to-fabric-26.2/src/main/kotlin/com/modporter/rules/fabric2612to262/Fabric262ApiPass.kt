package com.modporter.rules.fabric2612to262

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path

/**
 * Pure JavaParser AST + symbol-ownership pass applying verified unobfuscated
 * Fabric 26.1.2 -> Fabric 26.2 API transformations backed by paired SDK diffs.
 * Fails closed on unparseable source files; Milestone 2 populates exact SDK deltas.
 */
internal class Fabric262ApiPass(
    private val sdk: Fabric262SdkContext,
) : Pass {
    override val name = "Fabric 26.1.2 -> 26.2 API"
    override val order = 20

    override val registeredRuleIds = setOf(
        "fabric.262.parse-check",
    )

    override fun isApplicable(projectDir: Path): Boolean = Fabric262ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@26.1.2" &&
            context.target.platform == "fabric@26.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric262ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val accepted = mutableListOf<String>()

        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        val targetSolver = sdk.createTargetSolver(info)
        if (targetSolver != null) parserCfg.setSymbolResolver(JavaSymbolSolver(targetSolver))
        val parser = JavaParser(parserCfg)

        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in info.allJavaFiles) {
            val result = parser.parse(file)
            if (!result.isSuccessful || result.result.isEmpty) {
                refusals.add(
                    RuleRefusal(
                        "fabric.262.parse-check",
                        file,
                        1,
                        "Failed to parse Java AST: ${result.problems.joinToString("; ") { it.verboseMessage }}"
                    )
                )
                continue
            }
            parsed[file] = result.result.get()
        }

        if (refusals.isEmpty()) {
            accepted.add("fabric.262.parse-check")
        }
        val notes = listOf(
            ReportNote(
                "Fabric262ApiPass",
                "Parsed ${parsed.size}/${info.allJavaFiles.size} Java files for Fabric 26.1.2 -> 26.2 API analysis (write=$write)."
            )
        )
        return PassResult(
            name,
            changes,
            notes = notes,
            refusals = refusals,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }
}
