package com.modporter.rules.fabric2612toneoforge2612

import com.modporter.core.pipeline.GradleDslBlock
import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslDocument
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatement
import com.modporter.core.pipeline.GradleDslTextEdit
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.GradleStringQuoteStyle
import java.nio.file.Path

internal val GradleDslStatement.words get() = tokens.map { it.text }
internal fun GradleDslStatement.replaceWith(text: String) = GradleDslTextEdit(startOffset, endOffset, text)
internal fun GradleDslBlock.direct(name: String) = childBlocks.filter { it.qualifiedHeader == name }

/** The shared parser owns lexical structure. These policies apply to direct statements only. */
internal object FabricToNeo2612Gradle {
    val retired = setOf("yarn_mappings", "loom_version", "loader_version", "fabric_version", "fabric_api_version")
    val plugins = setOf("fabric-loom", "net.fabricmc.fabric-loom", "net.fabricmc.fabric-loom-remap")

    fun document(file: Path, text: String): GradleDslDocument {
        val dialect = GradleDslDialect.fromFileName(file.fileName.toString())
        val doc = GradleDslParser.parse(text, dialect).requireBalanced()
        val closing = ArrayDeque<String>()
        for (token in doc.tokens) {
            require(token.kind != GradleDslTokenKind.UNKNOWN) { "Unsupported Gradle syntax" }
            when (token.text) {
                "(" -> closing.addLast(")")
                "[" -> closing.addLast("]")
                "{" -> closing.addLast("}")
                ")", "]", "}" -> require(closing.removeLastOrNull() == token.text) { "Unmatched Gradle delimiter" }
            }
        }
        require(closing.isEmpty()) { "Unclosed Gradle delimiter" }
        return doc
    }

    fun liveProperty(doc: GradleDslDocument): String? {
        val code = doc.tokens.filterNot { it.isTrivia || it.kind == GradleDslTokenKind.NEWLINE }
        val getters = setOf("property", "findProperty", "hasProperty", "gradleProperty", "getByName", "get")
        for ((i, token) in code.withIndex()) {
            if (token.text.trim('`') in retired) return token.text
            val key = token.unquotedLiteralOrNull(doc.dialect)
            if (key in retired) {
                val before = code.getOrNull(i - 1)?.text
                val after = code.getOrNull(i + 1)?.text
                if (before == "[" && after == "]" ||
                    before == "(" && after == ")" && code.getOrNull(i - 2)?.text in getters) return key
            }
            for (span in token.interpolations) {
                val expression = span.slice(doc.source).drop(1).removeSurrounding("{", "}")
                liveProperty(GradleDslParser.parse(expression, doc.dialect).requireBalanced())?.let { return it }
            }
        }
        return null
    }

    fun widener(doc: GradleDslDocument): String? {
        val identifiers = doc.tokens.filter { it.kind == GradleDslTokenKind.IDENTIFIER }.map { it.text.trim('`') }
        val count = identifiers.count { it == "accessWidenerPath" }
        require(doc.tokens.flatMap { it.interpolations }.none { "accessWidenerPath" in it.slice(doc.source) }) {
            "interpolated widener reference"
        }
        if (count == 0) return null
        require(count == 1 && identifiers.count { it == "loom" } == 1) { "ambiguous Loom binding" }
        val loom = doc.topLevelBlocks.singleOrNull { it.qualifiedHeader == "loom" }
        require(loom != null && loom.closureParameters.isEmpty()) { "expected a direct top-level loom block" }
        // A newline may end a parser statement without ending the control-flow construct.
        val earlier = doc.topLevelStatements.takeWhile { it.startOffset < loom.startOffset }
        require(earlier.none { statement ->
            val tokens = statement.words
            tokens.firstOrNull() in setOf("return", "throw", "break", "continue") ||
                statement.trailingBlock == null && tokens.any { it in setOf("if", "else", "while", "for", "do", "when", "switch") }
        }) { "cannot prove an unconditional loom call" }
        val next = doc.tokens.firstOrNull { it.startOffset >= loom.endOffset && !it.isTrivia }
        require(next == null || next.kind in setOf(GradleDslTokenKind.NEWLINE, GradleDslTokenKind.SEMICOLON)) {
            "continued loom call"
        }
        val assignment = loom.statements.singleOrNull()
        require(assignment != null && assignment.trailingBlock == null &&
            doc.tokens.none { it.startOffset in loom.bodyStartOffset until loom.bodyEndOffset &&
                !it.isTrivia && it.kind != GradleDslTokenKind.NEWLINE && it !in assignment.tokens }
        ) { "expected only one accessWidenerPath assignment" }
        val literal = assignment.tokens.singleOrNull { it.kind == GradleDslTokenKind.STRING }
        require(literal != null && '\\' !in literal.text &&
            (literal.quoteStyle == GradleStringQuoteStyle.DOUBLE ||
                doc.dialect == GradleDslDialect.GROOVY && literal.quoteStyle == GradleStringQuoteStyle.SINGLE)
        ) { "expected a literal widener path" }
        val words = assignment.words
        val file = listOf("file", "(", literal.text, ")")
        val setter = listOf("accessWidenerPath", ".", "set", "(")
        val rootFile = listOf("rootDir", ".", "toPath", "(", ")", ".", "resolve", "(", literal.text, ")", ".", "toFile", "(", ")")
        when (words) {
            listOf("accessWidenerPath", "=") + file, setter + file + ")" ->
                require(identifiers.count { it == "file" } == 1) { "ambiguous file binding" }
            setter + rootFile + ")" -> require(identifiers.count { it == "rootDir" } == 1) { "ambiguous rootDir" }
            else -> throw IllegalArgumentException("unsupported accessWidenerPath expression")
        }
        return requireNotNull(literal.unquotedLiteralOrNull(doc.dialect)) { "computed widener path" }
    }

    fun pluginMapping(block: GradleDslBlock): Boolean {
        val guard = block.statements.singleOrNull() ?: return false
        val id = guard.tokens.getOrNull(8) ?: return false
        if (id.unquotedLiteralOrNull() !in plugins ||
            guard.words != listOf("if", "(", "requested", ".", "id", ".", "id", "==", id.text, ")")) return false
        val use = guard.trailingBlock?.statements?.singleOrNull() ?: return false
        val coordinate = use.tokens.getOrNull(2)?.text ?: return false
        if (use.words != listOf("useModule", "(", coordinate, ")") || use.trailingBlock != null ||
            !coordinate.startsWith("\"net.fabricmc:fabric-loom:") || !coordinate.endsWith('"')) return false
        val version = coordinate.substringAfterLast(':').dropLast(1)
        return version == "\$loom_version" || version == "\${loom_version}" ||
            version.isNotEmpty() && version.all { it.isLetterOrDigit() || it in "_.+-" }
    }

    fun pluginId(stmt: GradleDslStatement): String? {
        val tokens = stmt.tokens
        if (stmt.headName != "id") return null
        val wrapped = tokens.getOrNull(1)?.text == "("
        val id = tokens.getOrNull(if (wrapped) 2 else 1)?.unquotedLiteralOrNull()
        if (id !in plugins) return null
        val tail = tokens.drop(if (wrapped) 4 else 2)
        require((!wrapped || tokens.getOrNull(3)?.text == ")") && stmt.trailingBlock == null &&
            (tail.isEmpty() || tail.first().text == "version" &&
                (tail.size == 2 && tail[1].kind == GradleDslTokenKind.STRING ||
                    tail.size == 4 && tail[1].text == "(" && tail[2].kind == GradleDslTokenKind.STRING && tail[3].text == ")"))
        ) { "unsupported Loom plugin declaration" }
        return id
    }

    private fun arguments(tokens: List<GradleDslToken>): List<GradleDslToken> =
        if (tokens.firstOrNull()?.text == "(" && tokens.last().text == ")") tokens.drop(1).dropLast(1) else tokens

    private fun reads(value: List<GradleDslToken>, key: String): Boolean {
        val words = value.map { it.text }
        return words == listOf("project", ".", key) ||
            (words.size == 6 && words.take(2) == listOf("project", ".") && words[2] in setOf("property", "findProperty") &&
                words[3] == "(" && value[4].unquotedLiteralOrNull() == key && words[5] == ")")
    }

    private fun GradleDslStatement.loaderAlias(): String? {
        val w = words
        return if (w.firstOrNull() == "def" &&
            w.drop(2) == listOf("=", "project", ".", "loader_version", ".", "toString", "(", ")")) w[1] else null
    }

    /** Only erase inputs consumed by this exact resource template. Keep all other task bodies. */
    fun resourceEdits(doc: GradleDslDocument, loaderVersion: String?): List<GradleDslTextEdit> {
        val edits = mutableListOf<GradleDslTextEdit>()
        val groovy = doc.dialect == GradleDslDialect.GROOVY
        val aliases = doc.topLevelStatements.filter { groovy && it.loaderAlias() != null }
        val declaration = aliases.singleOrNull()
        val alias = declaration?.loaderAlias()
        for (resource in doc.topLevelBlocks.filter { it.qualifiedHeader in setOf("processResources", "tasks.processResources") }) {
            var found = false
            for (stmt in resource.statements) {
                if (stmt.headName !in setOf("include", "filesMatching") || stmt.tokens.size != 4 ||
                    stmt.tokens[1].text != "(" || stmt.tokens[3].text != ")") continue
                val name = stmt.tokens[2]
                if (name.unquotedLiteralOrNull() != "fabric.mod.json") continue
                edits += GradleDslTextEdit(name.startOffset + 1, name.endOffset - 1, "META-INF/neoforge.mods.toml")
                if (stmt.headName == "include") continue
                require(!found) { "multiple Fabric resource templates" }
                found = true
                val template = stmt.trailingBlock ?: continue
                val expand = template.statements.singleOrNull() ?: continue
                if (expand.headName != "expand" || expand.trailingBlock != null) continue
                val namedCall = groovy && expand.tokens.getOrNull(1)?.text == "("
                val args = if (groovy) arguments(expand.tokens.drop(1)) else {
                    if (expand.words.take(4) != listOf("expand", "(", "mapOf", "(") ||
                        expand.words.takeLast(2) != listOf(")", ")")) continue
                    expand.tokens.drop(4).dropLast(2)
                }
                if (args.isEmpty()) continue
                val entries = mutableListOf<MutableList<GradleDslToken>>(mutableListOf())
                for (token in args) {
                    if (token.text == ",") entries.add(mutableListOf()) else entries.last().add(token)
                }
                if (entries.any { it.size < 3 || it[1].text != (if (groovy) ":" else "to") }) continue
                val keys = entries.mapNotNull { it.first().unquotedLiteralOrNull() }
                if (keys.distinct().size != entries.size) continue
                // Only admit direct project reads in the parenthesized Groovy form.
                // A nested map, chained call or expression may own some of these commas.
                if (namedCall && entries.indices.any { !reads(entries[it].drop(2), keys[it]) }) continue
                val removed = mutableSetOf<String>()
                val retained = mutableListOf<String>()
                for ((i, entry) in entries.withIndex()) {
                    val key = keys[i]
                    val value = entry.drop(2)
                    if (key in retired && reads(value, key)) {
                        removed += key
                    } else if (declaration != null && alias != null && key == "loader_version" &&
                        value.singleOrNull()?.text == alias && !loaderVersion.isNullOrBlank() &&
                        declaration.endOffset < resource.startOffset &&
                        (keys == listOf("version", "loader_version") || keys == listOf("version", "minecraft_version", "loader_version")) &&
                        entries.all { it.size == 3 && it.last().kind == GradleDslTokenKind.IDENTIFIER } &&
                        doc.tokens.count { it.text == alias } == 2 &&
                        doc.tokens.none { it.hasInterpolation && alias in it.text }) {
                        edits += declaration.replaceWith("")
                        removed += key
                    } else {
                        val start = if (i == 0) entry.first().startOffset else entries[i - 1].last().endOffset
                        val raw = doc.source.substring(start, entry.last().endOffset)
                        retained += if (i == 0) raw else raw.substringAfter(',')
                    }
                }
                if (removed.isEmpty()) continue
                require(doc.tokens.none { it.isTrivia && it.startOffset in expand.startOffset until expand.endOffset }) {
                    "cannot retire a commented expansion"
                }
                edits += if (retained.isEmpty()) expand.replaceWith("") else
                    GradleDslTextEdit(args.first().startOffset, args.last().endOffset, retained.joinToString(",").trimStart())
                for (input in resource.statements.filter { it.headName == "inputs.property" && it.trailingBlock == null }) {
                    val pair = arguments(input.tokens.drop(3))
                    val key = pair.firstOrNull()?.unquotedLiteralOrNull() ?: continue
                    if (key in removed && pair.getOrNull(1)?.text == "," && reads(pair.drop(2), key)) {
                        edits += input.replaceWith("")
                    }
                }
            }
        }
        for (decl in aliases) require(decl.replaceWith("") in edits) {
            "Cannot prove that '${decl.loaderAlias()}' is used only by the Fabric loader_version metadata expansion."
        }
        return edits
    }
}
