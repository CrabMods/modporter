package com.modporter.rules.neoforge2612to262

import com.modporter.core.pipeline.*
import com.modporter.routes.MigrationContext
import java.nio.file.Path

/** Only edit literal tokens belonging to the reviewed plugin or NeoForge extension. */
internal object Neo262Scripts {
    const val GROOVY_BUILD = "build.gradle"
    private val plugins = setOf("net.neoforged.moddev", "net.neoforged.moddev.repositories")

    fun migrate(
        path: Path,
        document: GradleDslDocument,
        context: MigrationContext,
        refusals: MutableList<RuleRefusal>,
    ): String {
        fun reject(offset: Int): String {
            val line = document.source.take(offset).count { it == '\n' } + 1
            refusals += RuleRefusal(Neo262BuildPass.RULE_BUILD_SCRIPT, path, line,
                "Cannot prove a scoped, balanced Gradle version declaration.")
            return document.source
        }

        val diagnostic = document.diagnostics.firstOrNull()
        if (diagnostic != null) return reject(diagnostic.offset)
        val edits = mutableListOf<GradleDslTextEdit>()
        val plugin = context.target.buildPluginVersion ?: Neo262Rules.TARGET_MODDEV_VERSION
        val loader = context.target.loaderVersion ?: Neo262Rules.TARGET_NEO_VERSION
        val coordinates = Neo262Coordinates(context)
        for (statement in document.topLevelStatements) {
            val block = statement.trailingBlock ?: continue
            if (block.qualifiedHeader !in setOf("plugins", "neoForge") || block.closureParameters.isNotEmpty()) continue
            for (child in block.statements) {
                val tokens = child.tokens
                if (tokens.isEmpty() || child.trailingBlock != null) continue
                val version: GradleDslToken
                val replacement: String
                if (block.name == "plugins") {
                    if (tokens.first().text != "id") continue
                    val parenthesized = tokens.getOrNull(1)?.text == "("
                    val idIndex = if (parenthesized) 2 else 1
                    val id = tokens.getOrNull(idIndex)?.unquotedLiteralOrNull(document.dialect)
                    if (id !in plugins) continue
                    val clause = if (parenthesized) 4 else 2
                    if (parenthesized && tokens.getOrNull(3)?.text != ")") return reject(child.startOffset)
                    if (tokens.getOrNull(clause)?.text != "version") continue
                    val wrapped = tokens.getOrNull(clause + 1)?.text == "("
                    val index = clause + if (wrapped) 2 else 1
                    version = tokens.getOrNull(index) ?: return reject(child.startOffset)
                    if (wrapped && tokens.getOrNull(index + 1)?.text != ")") return reject(child.startOffset)
                    val rest = tokens.drop(index + if (wrapped) 2 else 1).map { it.text }
                    if (rest.isNotEmpty() && rest != listOf("apply", "false")) return reject(child.startOffset)
                    val current = version.unquotedLiteralOrNull(document.dialect) ?: return reject(child.startOffset)
                    if (!coordinates.isOlderModDev(current, plugin)) continue
                    replacement = plugin
                } else {
                    if (child.assignmentTarget != "version") continue
                    val value = tokens.getOrNull(2) ?: return reject(child.startOffset)
                    val current = value.unquotedLiteralOrNull(document.dialect) ?: continue
                    if (!current.startsWith("26.1.2.")) continue
                    val revision = current.removePrefix("26.1.2.").substringBefore('-')
                    if (tokens.size != 3 || revision.isEmpty() || !revision.all(Char::isDigit) ||
                        current.any { !it.isLetterOrDigit() && it !in "._-" }
                    ) return reject(child.startOffset)
                    version = value
                    replacement = loader
                }
                if (version.quoteStyle !in setOf(GradleStringQuoteStyle.SINGLE, GradleStringQuoteStyle.DOUBLE)) {
                    return reject(version.startOffset)
                }
                edits += GradleDslTextEdit(version.startOffset + 1, version.endOffset - 1, replacement)
            }
        }
        if (edits.isEmpty()) return document.source
        val result = GradleDslParser.applyEdits(document.source, edits)
        val verified = GradleDslParser.parse(result, document.dialect)
        if (!verified.isBalanced || verified.allStatements.map { it.ownerChain } != document.allStatements.map { it.ownerChain }) {
            return reject(edits.first().startOffset)
        }
        return result
    }

    fun hasCoreLib(source: String): Boolean {
        val dep = "de.maxhenkel.corelib:corelib:\${corelib_version}+\${minecraft_version}"
        val script = GradleDslParser.parse(source, GradleDslDialect.GROOVY)
        if (!script.isBalanced) return false
        val declarations = script.statementsIn("dependencies").map { it.rawText }
            .filter { "de.maxhenkel.corelib:corelib:" in it }
        if (script.tokens.count { !it.isTrivia && "de.maxhenkel.corelib:corelib:" in it.text } != declarations.size) return false
        val bindings = declarations.filterNot { it == "compileOnly \"$dep:javadoc\"" }
        return bindings.size == 2 && "shadow \"$dep:api\"" in bindings && "runtimeOnly \"$dep\"" in bindings
    }
}
