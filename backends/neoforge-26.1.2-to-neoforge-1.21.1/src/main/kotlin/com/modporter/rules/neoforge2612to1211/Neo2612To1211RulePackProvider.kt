package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/** Formal RulePackProvider for the NeoForge 26.1.2 -> NeoForge 1.21.1 single-hop backport. */
class Neo2612To1211RulePackProvider : RulePackProvider {
    override val id = "neoforge2612-neoforge1211"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(
            context.route.id == "neoforge-26.1.2-to-neoforge-1.21.1" &&
                context.source.platform == "neoforge@26.1.2" &&
                context.target.platform == "neoforge@1.21.1"
        ) {
            "Rule pack $id applies only to neoforge@26.1.2 -> neoforge@1.21.1 (got ${context.source.platform} -> ${context.target.platform})"
        }
        val staging = NeoBackportStagingBuffer()
        val classpath = Neo2612SourceClasspath(context.source, options.offline || !options.resolveDeps, staging)
        val metadata = Neo2612To1211MetadataPass(context.source.coordinate, context.target.coordinate, staging)
        val apiPass = Neo2612To1211ApiPass(
            context = context,
            symbols = classpath,
            targetMembersResource = "/rules/neoforge2612to1211/target-members-1.21.1.tsv.gz",
            reverseTableResource = "/rules/neoforge2612to1211/api-types.json",
            staging = staging
        )
        return listOf(
            Neo2612SyntaxGate(),
            classpath,
            Neo2612To1211BuildPass(context, options.portCandidates, staging),
            apiPass,
            metadata,
            Neo2612To1211ResourcesPass(context, staging),
            NeoBackportCommitGatePass(staging)
        )
    }
}

/** Reject unparseable Java 25 sources before any build or source writes take place. */
internal class Neo2612SyntaxGate : ProjectScopedPass {
    override val name = "NeoForge 26.1.2 source syntax"
    override val registeredRuleIds = setOf("backport-source-syntax")
    override val order = -3
    override val migratesBuildRoot = false

    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path): PassResult = inspect(projectDir)
    override fun apply(projectDir: Path): PassResult = inspect(projectDir)

    private fun inspect(project: Path): PassResult {
        val parser = JavaParser(
            ParserConfiguration()
                .setTabSize(1)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)
        )
        val errors = mutableListOf<String>()
        val excluded = setOf(".git", ".gradle", "build", "out", "run", "runs")
        if (project.isDirectory()) {
            Files.walk(project).use { stream ->
                stream.filter { it.isRegularFile() && it.extension == "java" }.sorted().forEach { file ->
                    val parts = project.relativize(file).map { it.toString() }
                    val srcIdx = parts.indices.firstOrNull { parts[it] == "src" && parts.getOrNull(it + 2) == "java" }
                    if (srcIdx == null || parts.take(srcIdx).any { it in excluded }) return@forEach
                    val lowered = runCatching { NeoBackportUnnamedLambda.lower(file.readText()) }.getOrElse {
                        file.readText()
                    }
                    val parsed = parser.parse(lowered)
                    if (!parsed.isSuccessful) {
                        errors += "${project.relativize(file)}: Java syntax could not be certified (${parsed.problems.size} problems)"
                    }
                }
            }
        }
        return PassResult(name, emptyList(), errors).report(project)
    }
}
