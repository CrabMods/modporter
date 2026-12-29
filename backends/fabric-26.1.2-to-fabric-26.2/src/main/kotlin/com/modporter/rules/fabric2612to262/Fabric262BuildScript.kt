package com.modporter.rules.fabric2612to262

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslStatementKind
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.StagedProject
import java.nio.file.Files
import java.nio.file.Path

/** A deliberately small set of direct, literal declarations parsed via [GradleDslParser]. Never evaluate a build. */
internal class Fabric262BuildScript(
    private val info: Fabric262ProjectLayout.ProjectInfo,
    private val coordinates: Map<String, Pair<String, String>>,
) {
    data class Binding(val owner: String, val artifact: String?, val version: String,
                       val key: String?, val range: IntRange)

    private val script = info.gradleSource
    private val dialect = script.dialect
    private val source = script.text
    private val statements = script.checkedStatements()
    private val document = script.document
    private val consumed = StringBuilder(statements)
    val bindings = mutableListOf<Binding>()
    val owners = mutableMapOf<String, String>()

    private val dependency = Regex(
        """(?:minecraft|(?:mod)?(?:[Ii]mplementation|[Aa]pi|[Cc]ompileOnly|[Rr]untimeOnly)|include)\s*(\(?)\s*(['"])(.+)\2\s*(\)?)"""
    )
    private val loom = Regex(
        """id\s*\(?\s*(['"])net\.fabricmc\.fabric-loom\1\s*\)?\s+version\s+(['"])([^'"]+)\2"""
    )
    private val property = Regex(
        """\$(?:\{(?:project\.)?([\w]+)}|(?:project\.)?(\w+)|\{project\.property\("(\w+)"\)})"""
    )

    // The shared lexer splits Groovy's spread operator into '*' and '.'.
    private fun List<GradleDslToken>.isMember(i: Int) =
        getOrNull(i - 1)?.kind == GradleDslTokenKind.DOT || getOrNull(i - 1)?.kind == GradleDslTokenKind.SAFE_DOT

    private fun List<GradleDslToken>.memberName(i: Int): String? {
        val token = this[i]
        if (token.kind == GradleDslTokenKind.IDENTIFIER) return token.text.removeSurrounding("`")
        if (token.kind != GradleDslTokenKind.STRING || !isMember(i)) return null
        if (script.isSlashy(token)) return statements.substring(token.startOffset + 1, token.endOffset - 1)
        return token.unquotedLiteralOrNull(dialect)
    }

    init {
        require(document.isBalanced) { "Unbalanced Gradle build" }
        // Statements omit closure parameters and may split before '='. Keep literals opaque
        // in the token stream so neither their contents nor tokens across them can match.
        val code = script.code
        require(code.indices.none { i ->
            val token = code[i]
            val next = code.getOrNull(i + 1)
            if (code.isMember(i) && (token.kind == GradleDslTokenKind.LPAREN ||
                    token.hasInterpolation || script.hasSlashyInterpolation(token))) return@none true
            when (code.memberName(i) ?: token.text) {
                "::" -> true
                "metaClass", "getMetaClass", "invokeMethod", "getMetaMethod" ->
                    code.isMember(i) || next?.text == "(" || next?.text == "{"
                ".", "?." -> next?.text == "&"
                "dependencies" -> {
                    var after = i + 1
                    while (code.getOrNull(after)?.text == ")") after++
                    code.getOrNull(after)?.kind == GradleDslTokenKind.LBRACKET
                }
                else -> false
            }
        }) { "Indirect Gradle dependency addition via callable reference or dynamic dispatch" }
        require(!Fabric262ProjectLayout.shadowsReceiver(code, source)) { "Shadowed Gradle receiver" }
        val receivers = Fabric262ProjectLayout.receiverNames + setOf("plugins", "inputs", "tasks", "processResources")
        for (parsedStmt in document.allStatements) {
            val headerEnd = parsedStmt.trailingBlock?.openBraceOffset ?: parsedStmt.endOffset
            val raw = statements.substring(parsedStmt.startOffset, headerEnd)
            val stmt = raw.trim()
            if (stmt.isEmpty()) continue
            val offset = parsedStmt.startOffset + raw.takeWhile { it.isWhitespace() }.length
            val chain = parsedStmt.ownerChain
            if (chain.isEmpty() || chain == listOf("dependencies") || chain == listOf("ext")) {
                require(!Fabric262ProjectLayout.shadows(parsedStmt, "minecraft")) {
                    "Shadowed Gradle dependency binding"
                }
            }
            if (chain.size == 1 && chain.single() in setOf("plugins", "dependencies", "base")) {
                val block = requireNotNull(document.allBlocks.singleOrNull {
                    offset in it.bodyStartOffset until it.bodyEndOffset
                }) { "Unproven Gradle owner" }
                require(block.qualifiedHeader == chain.single() && block.closureParameters.isEmpty()) {
                    "Foreign or shadowed Gradle block"
                }
            }
            require(receivers.none { Fabric262ProjectLayout.shadows(parsedStmt, it) }) {
                "Shadowed Gradle receiver"
            }
            if ("dependencies" in chain && coordinates.keys.any { it in stmt }) {
                require(chain == listOf("dependencies")) { "Nested or split Gradle dependency statement" }
            }
            if ("plugins" in chain && "net.fabricmc.fabric-loom" in stmt) {
                require(chain == listOf("plugins")) { "Opaque Loom plugin declaration" }
            }
            // Find calls independently of the receiver. Qualified-name indexing stops at parentheses
            // and cannot establish whether a local alias refers to the dependency handler.
            val tokens = parsedStmt.tokens
            val additions = tokens.indices.filter { i ->
                if (tokens.memberName(i) != "add") return@filter false
                // A trailing closure's opening brace is outside the statement header.
                val next = tokens.getOrNull(i + 1)
                val start = next?.startOffset ?: parsedStmt.trailingBlock?.openBraceOffset ?: return@filter false
                if ((tokens[i].endOffset until start).any { statements[it] in "\r\n;" }) {
                    return@filter false
                }
                if (statements[start] in "({") return@filter true
                if (dialect != GradleDslDialect.GROOVY || next == null) return@filter false
                when (next.kind) {
                    GradleDslTokenKind.STRING, GradleDslTokenKind.NUMBER -> true
                    GradleDslTokenKind.IDENTIFIER -> next.text !in setOf("as", "in", "instanceof")
                    // Groovy permits whitespace before an indexing suffix, e.g. map.add [0].
                    else -> false
                }
            }
            if (additions.isNotEmpty()) {
                val call = requireNotNull(additions.singleOrNull()) { "Multiple Gradle additions in one statement" }
                var receiver = call - 2
                while (tokens.getOrNull(receiver)?.text == ")") receiver--
                require(tokens.getOrNull(receiver)?.text == "dependencies") { "Unproven Gradle addition receiver" }
                require(receiver == 0 && call == 2 && tokens[1].text == "." && parsedStmt.callTarget == "dependencies.add" &&
                    chain.isEmpty()) { "Indirect Gradle dependency addition" }
                val configIndex = if (tokens.getOrNull(3)?.text == "(") 4 else 3
                // A placeholder for a slashy string cannot prove a configuration name.
                val config = tokens.getOrNull(configIndex)?.takeUnless(script::isSlashy)
                    ?.unquotedLiteralOrNull(dialect)
                require(config != null && tokens.getOrNull(configIndex + 1)?.text == ",") { "Indirect Gradle configuration" }
                if (config == "minecraft") {
                    require(parsedStmt.trailingBlock == null && tokens.size == 8 &&
                        tokens[3].text == "(" && tokens[5].text == "," && tokens[7].text == ")") {
                        "Opaque Minecraft dependency addition"
                    }
                    val arg = tokens[6]
                    require(arg.kind == GradleDslTokenKind.STRING && !script.isSlashy(arg) && arg.text.first() in "'\"" &&
                        arg.text.last() == arg.text.first()) { "Indirect Minecraft binding" }
                    bindCoordinate(arg.text.drop(1).dropLast(1), arg.startOffset + 1, arg.text.first(), true)
                } else require("com.mojang:minecraft:" !in stmt) { "Unproven Minecraft configuration" }
                continue
            }
            if (chain.size == 1) {
                when (chain.single()) {
                    "plugins" -> {
                        require(parsedStmt.headName != "alias") { "Unproven plugin alias" }
                        val plugin = loom.matchEntire(stmt)
                        if (plugin != null) {
                            val header = parsedStmt.tokens.map { it.text }
                            require(parsedStmt.trailingBlock == null &&
                                (header.size == 4 || header.size == 6 && header[1] == "(" && header[3] == ")")) {
                                "Opaque Loom plugin declaration"
                            }
                            val version = plugin.groups[3]!!
                            require('$' !in version.value || plugin.groupValues[2] == "\"") {
                                "Non-interpolating Loom property"
                            }
                            add("loom", null, version.value, offset + version.range.first, version.value)
                        } else require(!stmt.contains("net.fabricmc.fabric-loom")) { "Opaque Loom plugin declaration" }
                    }
                    "dependencies" -> {
                        val match = dependency.matchEntire(stmt)
                        val known = coordinates.keys.any { it in stmt }
                        if (parsedStmt.headName == "minecraft") {
                            require(known) { "Indirect Minecraft binding" }
                        }
                        if (known) {
                            require(match != null && match.groupValues[1].isEmpty() == match.groupValues[4].isEmpty()) {
                                "Opaque Gradle dependency statement"
                            }
                            val arg = match.groups[3]!!
                            bindCoordinate(arg.value, offset + arg.range.first, match.groupValues[2].single(),
                                parsedStmt.headName == "minecraft")
                        }
                    }
                }
            }
        }
        require(bindings.any { it.owner == "minecraft" }) { "Missing proven Minecraft dependency" }
        require(bindings.count { it.owner == "loom" } == 1) { "Expected one proven Loom plugin" }
        // No first-owner decision. Each property must have one proven producer and no other uses.
        for ((key, uses) in bindings.filter { it.key != null }.groupBy { it.key!! }) {
            val owner = uses.map { it.owner }.distinct().singleOrNull()
            require(owner != null && key.matches(Regex("[A-Za-z0-9_]+")) && key in info.properties) { "Conflicting or missing Gradle property '$key'" }
            val definition = Regex("""(?m)^[ \t]*${Regex.escape(key)}[ \t]*=[ \t]*[\w.+-]+[ \t]*$""")
            require(definition.containsMatchIn(Files.readString(info.root.resolve("gradle.properties")))) {
                "Opaque Gradle property definition"
            }
            owners[key] = owner
        }
        verifyConsumers()
    }

    private fun consumeSafeMinecraftMetadata() {
        val mcKeys = owners.filterValues { it == "minecraft" }.keys
        if (mcKeys.isEmpty()) return
        val nonMcMigrated = (owners.keys - mcKeys) +
            info.properties.keys.filter { it == "minecraft_range" || it == "minecraft_dependency" }
        val interpRx = Regex("""^\$(?:\{(?:project\.)?([A-Za-z_]\w*)}|(?:project\.)?([A-Za-z_]\w*))$""")

        for (parsedStmt in document.allStatements) {
            if (parsedStmt.statementKind != GradleDslStatementKind.ASSIGNMENT) continue
            val isVersionAssign = parsedStmt.ownerChain.isEmpty() &&
                parsedStmt.assignmentTarget in setOf("version", "archivesBaseName", "base.archivesName")
            val isBaseArchivesAssign = parsedStmt.ownerChain == listOf("base") &&
                parsedStmt.assignmentTarget in setOf("archivesName", "archivesBaseName")
            if (!isVersionAssign && !isBaseArchivesAssign) continue
            val valueSpan = parsedStmt.assignmentValueSpan ?: continue
            val assignIdx = parsedStmt.tokens.indexOfFirst { it.kind == GradleDslTokenKind.ASSIGN }
            if (assignIdx < 0) continue
            val rhsTokens = parsedStmt.tokens.subList(assignIdx + 1, parsedStmt.tokens.size)
            if (rhsTokens.isEmpty()) continue

            var safe = true
            var usesMcKey = false
            for ((index, tok) in rhsTokens.withIndex()) {
                when (tok.kind) {
                    GradleDslTokenKind.STRING -> {
                        for (interp in tok.interpolations) {
                            val expr = interp.slice(source)
                            val m = interpRx.matchEntire(expr)
                            if (m == null) {
                                safe = false
                                break
                            }
                            val id = m.groupValues[1].ifEmpty { m.groupValues[2] }
                            if (id in nonMcMigrated) {
                                safe = false
                                break
                            }
                            if (id in mcKeys) usesMcKey = true
                        }
                    }
                    GradleDslTokenKind.IDENTIFIER -> {
                        if (tok.text in nonMcMigrated) safe = false
                        if (tok.text in mcKeys) usesMcKey = true
                    }
                    GradleDslTokenKind.DOT -> {
                        // Only a single project.<key> receiver is proven.
                        if (rhsTokens.getOrNull(index - 1)?.text != "project" ||
                            rhsTokens.getOrNull(index - 2)?.kind == GradleDslTokenKind.DOT ||
                            rhsTokens.getOrNull(index + 1)?.kind != GradleDslTokenKind.IDENTIFIER) safe = false
                    }
                    GradleDslTokenKind.OPERATOR -> if (tok.text != "+") safe = false
                    else -> safe = false
                }
                if (!safe) break
            }
            if (safe && usesMcKey) {
                for (index in valueSpan.startOffset until valueSpan.endOffset) {
                    consumed.setCharAt(index, ' ')
                }
            }
        }
    }

    private fun bindCoordinate(value: String, start: Int, quote: Char, minecraft: Boolean) {
        val prefix = requireNotNull(coordinates.keys.singleOrNull { value.startsWith(it) }) {
            "Ambiguous dependency coordinate"
        }
        val (owner, artifact) = coordinates.getValue(prefix)
        require((owner == "minecraft") == minecraft) { "Unproven Minecraft configuration" }
        val version = value.removePrefix(prefix)
        require('$' !in version || quote == '"') { "Non-interpolating dependency" }
        add(owner, artifact, version, start, value)
    }

    private fun add(owner: String, artifact: String?, version: String, start: Int, value: String) {
        val key = if ('$' in version) {
            val match = requireNotNull(property.matchEntire(version)) { "Opaque Gradle version expression" }
            match.groupValues.drop(1).single { it.isNotEmpty() }
        } else {
            require(version.matches(Regex("""[\w.+-]+"""))) { "Opaque dependency version" }
            null
        }
        val range = start until start + value.length
        bindings.add(Binding(owner, artifact, version, key, range))
        for (index in range) consumed.setCharAt(index, ' ')
    }

    private fun consumeTaskInputs() {
        for (stmt in document.allStatements) {
            if (stmt.headName != "expand" || stmt.trailingBlock != null) continue
            val blocks = document.allBlocks.filter { stmt.startOffset in it.bodyStartOffset until it.bodyEndOffset }
                .sortedBy { it.depth }
            if (blocks.size !in 1..2 || blocks.any { it.closureParameters.isNotEmpty() } ||
                blocks.first().qualifiedHeader !in setOf("processResources", "tasks.processResources") ||
                blocks.size == 2 && !Regex("""filesMatching\s*\(\s*(['"])[^'"]+\1\s*\)""")
                    .matches(blocks.last().qualifiedHeader)) continue
            val tokens = stmt.tokens
            for ((i, token) in tokens.withIndex()) {
                if (token.text != "properties" || tokens.getOrNull(i - 1)?.text != "." ||
                    tokens.getOrNull(i - 2)?.text != "inputs" ||
                    tokens.getOrNull(i - 3)?.text !in setOf("expand", "(", ":", ",")) continue
                for (offset in token.startOffset until token.endOffset) consumed.setCharAt(offset, ' ')
            }
        }
    }

    private fun verifyConsumers() {
        consumeSafeMinecraftMetadata()
        consumeTaskInputs()
        val keys = owners.keys + info.properties.keys.filter { it == "minecraft_range" || it == "minecraft_dependency" }
        if (keys.isEmpty()) return
        val usages = Regex("""(?<![\w])(?:${keys.joinToString("|") { Regex.escape(it) }})(?![\w])""")
        fun verify(input: Fabric262GradleSource, text: StringBuilder = StringBuilder(input.checkedStatements())) {
            // Only hide inert slashy bodies here. Keep member names and shorthand
            // GString reads visible, and leave the coordinate checks untouched.
            if (input.dialect == GradleDslDialect.GROOVY) {
                for ((i, token) in input.code.withIndex()) {
                    if (!input.isSlashy(token) || input.code.isMember(i) || input.hasSlashyInterpolation(token)) continue
                    for (offset in token.startOffset + 1 until token.endOffset - 1) text.setCharAt(offset, ' ')
                }
            }
            require(!usages.containsMatchIn(text) &&
                !Regex("""\b(?:findProperty|property|gradleProperty|hasProperty)\s*\((?!\s*(['"])[\w.-]+\1\s*\))|\b(?:project\.)?(?:properties\b|getProperties\s*\()|\bproject\s*\[|\bapply\s*(?:\(\s*)?from\b""")
                    .containsMatchIn(text)) { "Unproven Gradle property consumer" }
        }
        verify(script, consumed)
        fun visit(dir: Path) {
            Files.list(dir).use { paths ->
                paths.forEach { path ->
                    if (path == info.buildGradleFile || path.fileName.toString() in
                        setOf(".git", ".gradle", "build", "out", "run", "runs", ".modporter")) return@forEach
                    StagedProject.checkEntry(path)
                    if (Files.isDirectory(path)) visit(path)
                    else if (path.toString().endsWith(".gradle") || path.toString().endsWith(".gradle.kts")) {
                        val otherDialect = GradleDslDialect.fromFileName(path.fileName.toString())
                        verify(Fabric262GradleSource.scan(Files.readString(path), otherDialect))
                    }
                }
            }
        }
        visit(info.root)
    }
}
