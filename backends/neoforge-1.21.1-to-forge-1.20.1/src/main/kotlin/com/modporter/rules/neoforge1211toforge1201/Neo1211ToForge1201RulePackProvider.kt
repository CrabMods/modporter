package com.modporter.rules.neoforge1211toforge1201

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Formal RulePackProvider for `neoforge@1.21.1 -> forge@1.20.1`.
 *
 * Uses dual-SDK-verified reverse mappings (`api-types.json`, `resource-renames.json`,
 * `target-members-forge-1.20.1.tsv.gz`), AST/symbol proof, and strict refusal for
 * unprovable DataComponents, CustomPacketPayload codecs, AttachmentType, and mixed-bus subscribers.
 */
class Neo1211ToForge1201RulePackProvider : RulePackProvider {
    override val id = "neoforge1211-forge1201"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(
            context.source.coordinate.toString() == "neoforge@1.21.1" &&
                context.target.coordinate.toString() == "forge@1.20.1"
        ) {
            "Rule pack '$id' only supports neoforge@1.21.1 -> forge@1.20.1 " +
                "(got ${context.source.coordinate} -> ${context.target.coordinate})"
        }
        val symbols = Neo1211SourceClasspath(context)
        return listOf(
            Neo1211SyntaxGate(),
            symbols,
            Neo1211ToForge1201BuildPass(context),
            Neo1211BackportToolComponent(symbols),
            Neo1211BackportNetworking(symbols),
            Neo1211BackportEnchantments(symbols),
            Neo1211ToForge1201ApiPass(
                context = context,
                symbols = symbols,
                targetMembersResource = TARGET_MEMBERS_RESOURCE,
                reverseTableResource = REVERSE_TABLE_RESOURCE,
                eventBusesResource = EVENT_BUSES_RESOURCE
            ),
            Neo1211ToForge1201ResourcesPass(
                context = context,
                resourceRenamesResource = RESOURCE_RENAMES_RESOURCE,
                targetTagsResource = TARGET_TAGS_RESOURCE,
                sourceClasspath = symbols
            ),
            Neo1211ToForge1201MetadataPass(context.source.coordinate, context.target.coordinate)
        )
    }

    companion object {
        const val TARGET_MEMBERS_RESOURCE = "/rules/neoforge1211toforge1201/target-members-forge-1.20.1.tsv.gz"
        const val REVERSE_TABLE_RESOURCE = "/rules/neoforge1211toforge1201/api-types.json"
        const val RESOURCE_RENAMES_RESOURCE = "/rules/neoforge1211toforge1201/resource-renames.json"
        const val TARGET_TAGS_RESOURCE = "/rules/neoforge1211toforge1201/target-tags-forge-1.20.1.json"
        const val EVENT_BUSES_RESOURCE = "/rules/neoforge1211toforge1201/event-buses.json"
    }
}

/** Verifies every Java source parses cleanly as Java 21 before transformation. */
internal class Neo1211SyntaxGate : Pass {
    override val name = "NeoForge 1.21.1 source syntax"
    override val order = -3
    override val migratesBuildRoot = true

    private val excluded = setOf(".git", ".gradle", "build", "out", "run", "runs")

    override fun analyze(projectDir: Path): PassResult = check(projectDir)
    override fun apply(projectDir: Path): PassResult = check(projectDir)

    private fun check(projectDir: Path): PassResult {
        if (!projectDir.isDirectory()) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        val errors = mutableListOf<String>()
        Files.walk(projectDir).use { stream ->
            stream.filter { it.isRegularFile() && it.extension == "java" }.sorted().forEach { file ->
                val rel = projectDir.relativize(file)
                if (rel.any { it.toString() in excluded }) return@forEach
                val parts = rel.map { it.toString() }
                if (parts.none { it == "src" }) return@forEach
                val parsed = parser.parse(file.readText())
                if (!parsed.isSuccessful) {
                    errors += "$rel: Java 21 parse error: ${parsed.problems.joinToString("; ") { it.message }}"
                }
            }
        }
        return PassResult(name, emptyList(), errors = errors)
    }
}
