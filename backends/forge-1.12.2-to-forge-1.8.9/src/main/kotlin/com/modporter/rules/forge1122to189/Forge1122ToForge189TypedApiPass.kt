package com.modporter.rules.forge1122to189

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleRefusal
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path

/**
 * Orchestrates SDK-verified Java AST rewrites for Forge 1.12.2 -> Forge 1.8.9.
 * Requires `--sdk-lock` with named 1.12.2 and 1.8.9 Forge SDKs; buffers all edits
 * and writes to disk ONLY when zero refusals and zero errors occurred.
 */
internal class Forge1122ToForge189TypedApiPass(
    private val sdkContext: Forge1122BackportSdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.12.2 -> 1.8.9 typed SDK-verified API migration"
    override val order = 30
    override val registeredRuleIds =
        Forge1122TypeAndMemberRewriters.REGISTERED_RULE_IDS +
            Forge1122GameplayAndFmlRewriters.REGISTERED_RULE_IDS +
            Forge1122AnnotationAndConfigRewriter.REGISTERED_RULE_IDS

    override fun analyze(projectDir: Path) = run(projectDir)
    override fun apply(projectDir: Path) = run(projectDir)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path): PassResult {
        val staging = sdkContext.stagingFor(project)
        if (sdkContext.sdkPair == null) {
            staging.markBlocked()
            return PassResult(
                name,
                emptyList(),
                errors = listOf("Forge 1.12.2 -> 1.8.9 requires --sdk-lock with named 1.12.2 and 1.8.9 Forge SDK jars"),
                registeredRuleIds = registeredRuleIds,
            )
        }
        val javaFiles = Forge1122BackportJavaLayout.javaFiles(project, includeTests = false)
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val refusals = mutableListOf<RuleRefusal>()
        val pendingWrites = linkedMapOf<Path, String>()

        val solverSession = sdkContext.createSourceSolverSession(project)
        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
            .setTabSize(1)
        if (solverSession != null) {
            parserCfg.setSymbolResolver(JavaSymbolSolver(solverSession.solver))
        }
        val parser = JavaParser(parserCfg)

        val parsedUnits = linkedMapOf<Path, Pair<String, CompilationUnit>>()
        try {
            for (file in javaFiles) {
                val text = staging.readUtf8(file)
                val res = parser.parse(text)
                val cu = res.result.orElse(null)
                if (cu != null && res.isSuccessful) {
                    parsedUnits[file] = text to cu
                }
            }
            val projectIndex = Forge1122BackportNameResolution.ProjectTypeIndex.fromUnits(parsedUnits.values.map { it.second })
            val projectAt = Forge1122BackportNameResolution.ProjectAccessTransformers.fromProject(project, staging)
            val dirtyFiles = linkedSetOf<Path>()

            // 1. Per-CU gameplay / FML rewrites (runs before class renames so 1.12.2 types still resolve!)
            for ((file, pair) in parsedUnits) {
                val relFile = project.relativize(file)
                val (_, cu) = pair
                val gameplayOut = Forge1122GameplayAndFmlRewriters.rewrite(
                    relFile, cu, sdkContext, projectIndex, runAbsentApiScan = false,
                )
                changes += gameplayOut.changes
                refusals += gameplayOut.refusals
                if (gameplayOut.modified) dirtyFiles.add(file)
            }

            // 2. Project-wide `@Config` / `ConfigManager.sync` and `@Mod.EventBusSubscriber` lowerings
            val annOut = Forge1122AnnotationAndConfigRewriter.rewriteProject(project, parsedUnits, sdkContext)
            changes += annOut.changes
            refusals += annOut.refusals
            dirtyFiles.addAll(annOut.dirtyFiles)

            // 3. Per-CU fail-closed unsupported 1.9-1.12 API scan + static constants, member renames, and class renames
            for ((file, pair) in parsedUnits) {
                val relFile = project.relativize(file)
                val (_, cu) = pair
                refusals += Forge1122GameplayAndFmlRewriters.checkUnsupportedApis(relFile, cu, sdkContext)

                val typeOut = Forge1122TypeAndMemberRewriters.rewrite(relFile, cu, sdkContext, projectIndex, projectAt)
                changes += typeOut.changes
                refusals += typeOut.refusals
                if (typeOut.modified) dirtyFiles.add(file)
            }

            for (file in dirtyFiles) {
                parsedUnits[file]?.second?.let { pendingWrites[file] = it.toString() }
            }

            // Cross-pass atomic staging: stage in memory only; ValidationPass.apply() flushes once if all passes succeed.
            if (refusals.isEmpty() && errors.isEmpty()) {
                for ((file, content) in pendingWrites) {
                    staging.stageWrite(file, content)
                }
            } else {
                staging.markBlocked()
            }
        } finally {
            solverSession?.close()
        }

        return PassResult(
            name,
            if (refusals.isEmpty() && errors.isEmpty()) changes else emptyList(),
            errors = errors,
            refusals = refusals,
            registeredRuleIds = registeredRuleIds,
        )
    }
}
