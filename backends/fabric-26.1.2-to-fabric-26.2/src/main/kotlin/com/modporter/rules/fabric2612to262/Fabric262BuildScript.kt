package com.modporter.rules.fabric2612to262

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslStatementKind
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.StagedProject
import java.nio.file.Files
import java.nio.file.Path

private val RECEIVER_SCOPE_FUNCTIONS = setOf("run", "let", "apply", "also", "with", "use", "tap")
private val EXTRA_READS = setOf("get", "getAt", "getProperty", "has", "hasProperty", "getValue", "getProperties")
private val EXTENSION_LOOKUPS = setOf(
    "get", "getAt", "getByName", "findByName", "getByType", "findByType", "getExtraProperties",
)

private val GROOVY_NON_CALLABLE_KEYWORDS = setOf(
    "return", "yield", "assert", "throw", "if", "else", "while", "for", "switch", "case", "synchronized",
    "catch", "do", "try", "finally", "break", "continue", "new", "in", "as", "instanceof",
    "def", "final", "static", "public", "private", "protected", "void",
    "boolean", "byte", "char", "short", "int", "long", "float", "double", "true", "false", "null",
)
private val KOTLIN_NON_CALLABLE_KEYWORDS = setOf(
    "return", "throw", "if", "else", "while", "for", "when", "do", "try", "catch", "in", "as", "is",
    "val", "var", "break", "continue", "true", "false", "null",
)

/** A deliberately small set of direct, literal declarations parsed via [GradleDslParser]. Never evaluate a build. */
internal class Fabric262BuildScript(
    private val info: Fabric262ProjectLayout.ProjectInfo,
    private val coordinates: Map<String, Pair<String, String>>,
) {
    data class Binding(val owner: String, val artifact: String?, val version: String,
                       val key: String?, val range: IntRange)

    private val script = info.gradleSource
    private val statements = script.statements
    private val document = script.document
    private val consumed = BooleanArray(statements.length)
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

    // Both scan directions must stop at the same expression boundaries. The lexer can split '>>>' into '>>' and '>'.
    private fun GradleDslToken.typeArgumentDelta(): Int? = when (text) {
        "<" -> 1
        ">", ">>", ">>>" -> -text.length
        ".", ",", "?", "@", "[", "]" -> 0
        else -> if (kind == GradleDslTokenKind.IDENTIFIER) 0 else null
    }

    private fun List<GradleDslToken>.beforeTypeArguments(i: Int): Int? {
        var before = i - 1
        if (getOrNull(before)?.text?.endsWith('>') == true) {
            var depth = 0
            do {
                depth -= getOrNull(before--)?.typeArgumentDelta() ?: return null
            } while (depth > 0)
        }
        return before
    }

    private fun List<GradleDslToken>.isMember(i: Int): Boolean {
        val kind = getOrNull(beforeTypeArguments(i) ?: return false)?.kind
        return kind == GradleDslTokenKind.DOT || kind == GradleDslTokenKind.SAFE_DOT
    }

    private fun List<GradleDslToken>.memberAfterDot(dotIndex: Int): Int? {
        val dot = getOrNull(dotIndex) ?: return null
        var member = when (dot.text) {
            ".", "?." -> dotIndex + 1
            "*", "?" -> {
                // The shared lexer splits Groovy's *. and ??. into two adjacent tokens.
                val next = getOrNull(dotIndex + 1) ?: return null
                val suffix = if (dot.text == "*") "." else "?."
                if (next.text != suffix || dot.endOffset != next.startOffset) return null
                dotIndex + 2
            }
            else -> return null
        }
        if (getOrNull(member)?.text == "<") {
            var depth = 0
            do {
                depth += getOrNull(member++)?.typeArgumentDelta() ?: return null
            } while (depth > 0)
            if (depth != 0) return null
        }
        return member.takeIf { it in indices }
    }

    // Only the innermost delimiter matters: a closure inside an argument list restores statement newlines.
    private fun List<GradleDslToken>.hidesNewlineBefore(left: Int): Boolean {
        val stack = ArrayDeque<String>()
        for (i in 0 until left) {
            when (val delimiter = this[i].text) {
                // Groovy permits a newline to separate resources in a try header.
                "(" -> stack.addLast(if (getOrNull(i - 1)?.text == "try" && !isMember(i - 1)) "try(" else "(")
                "[", "{" -> stack.addLast(delimiter)
                ")", "]", "}" -> stack.removeLastOrNull()
            }
        }
        return when (stack.lastOrNull()) {
            "(", "[" -> true
            else -> false
        }
    }

    private fun Fabric262GradleSource.callTargetBefore(open: Int): GradleDslToken? {
        val target = code.getOrNull(open - 1) ?: return null
        val gap = target.endOffset until code[open].startOffset
        if (gap.any { statements[it] == ';' }) return null
        if (gap.any { statements[it] in "\r\n" } && !code.hidesNewlineBefore(open)) return null
        return target
    }

    private fun List<GradleDslToken>.isCallable(i: Int, dialect: GradleDslDialect): Boolean {
        val keywords = when (dialect) {
            GradleDslDialect.GROOVY -> GROOVY_NON_CALLABLE_KEYWORDS
            GradleDslDialect.KOTLIN -> KOTLIN_NON_CALLABLE_KEYWORDS
        }
        return when (this[i].kind) {
            GradleDslTokenKind.IDENTIFIER -> {
                if (dialect == GradleDslDialect.KOTLIN && getOrNull(i - 1)?.text == "@" &&
                    getOrNull(i - 2)?.text in setOf("return", "break", "continue") && !isMember(i - 2)) return false
                this[i].text !in keywords || isMember(i)
            }
            GradleDslTokenKind.STRING, GradleDslTokenKind.RBRACKET, GradleDslTokenKind.RBRACE -> true
            else -> false
        }
    }

    // Walk chained calls back to their callee. A cast or a control header has no callable target.
    private fun Fabric262GradleSource.isCallResultClose(closeIndex: Int, dialect: GradleDslDialect): Boolean {
        var depth = 0
        for (i in closeIndex downTo 0) {
            when (code[i].kind) {
                GradleDslTokenKind.RPAREN -> depth++
                GradleDslTokenKind.LPAREN -> {
                    depth--
                    if (depth != 0) continue
                    val target = callTargetBefore(i) ?: return false
                    if (target.kind != GradleDslTokenKind.RPAREN) return code.isCallable(i - 1, dialect)
                }
                else -> Unit
            }
        }
        return false
    }

    // verifyDispatch checks delimiter balance. Strings are single tokens, even inside arguments.
    private fun List<GradleDslToken>.afterGroup(start: Int): Int? {
        val open = getOrNull(start)?.text ?: return null
        val close = when (open) {
            "(" -> ")"
            "[" -> "]"
            "{" -> "}"
            else -> return null
        }
        var depth = 1
        var at = start + 1
        while (depth > 0) {
            when (getOrNull(at++)?.text ?: return null) {
                open -> depth++
                close -> depth--
            }
        }
        return at
    }

    private fun List<GradleDslToken>.startsType(at: Int): Boolean =
        getOrNull(at)?.kind == GradleDslTokenKind.IDENTIFIER || getOrNull(at)?.text in setOf("@", "(")

    private fun List<GradleDslToken>.afterTypeAnnotation(start: Int): Int? {
        var at = start + 1
        if (getOrNull(at)?.text == "[") return afterGroup(at)
        while (true) {
            if (getOrNull(at)?.kind != GradleDslTokenKind.IDENTIFIER) return null
            at++
            if (getOrNull(at)?.text != ".") break
            at++
        }
        if (getOrNull(at)?.text == "<") at = afterCastArguments(at) ?: return null
        if (getOrNull(at)?.text == "(") {
            val end = afterGroup(at) ?: return null
            // In @Ann (Project) the group itself can be the annotated type.
            if (startsType(end)) return end
        }
        return at
    }

    private fun List<GradleDslToken>.afterCastArguments(start: Int): Int? {
        var at = start
        var depth = 0
        var parens = 0
        do {
            val token = getOrNull(at++) ?: return null
            when (token.text) {
                "@" -> at = afterTypeAnnotation(at - 1) ?: return null
                "(" -> parens++
                ")" -> if (--parens < 0) return null
                "*" -> Unit
                else -> depth += token.typeArgumentDelta() ?: return null
            }
        } while (depth > 0)
        return at.takeIf { depth == 0 && parens == 0 }
    }

    // A cast can wrap the receiver at any grouping level. Only empty brackets belong to the type.
    private fun List<GradleDslToken>.afterCastType(start: Int): Int? {
        var at = start
        var groups = 0
        while (true) {
            when (getOrNull(at)?.text) {
                "(" -> {
                    groups++
                    at++
                }
                "suspend" -> if (startsType(at + 1)) at++ else break
                "@" -> at = afterTypeAnnotation(at) ?: return null
                else -> break
            }
        }
        while (true) {
            if (getOrNull(at)?.kind != GradleDslTokenKind.IDENTIFIER) return null
            at++
            if (getOrNull(at)?.text == "<") at = afterCastArguments(at) ?: return null
            if (getOrNull(at)?.text != ".") break
            at++
        }
        // Consume only parentheses opened by the type, leaving the receiver's grouping intact.
        while (true) {
            while (getOrNull(at)?.text == "[" && getOrNull(at + 1)?.text == "]") at += 2
            if (getOrNull(at)?.text == "?") at++
            if (groups == 0) return at
            if (getOrNull(at)?.text != ")") return null
            groups--
            at++
        }
    }

    // Move over the primary to the left of a selector, including calls and indexed qualifiers.
    // Leave any enclosing argument list for the usual call-target check.
    private fun Fabric262GradleSource.beforeQualifier(dot: Int): Int? {
        var at = dot - 1
        while (true) {
            while (code.getOrNull(at)?.text == "!" && code.getOrNull(at - 1)?.text == "!") at -= 2
            val token = code.getOrNull(at) ?: return null
            val close = token.text
            val open = when (close) {
                ")" -> "("
                "]" -> "["
                "}" -> "{"
                else -> return when (token.kind) {
                    GradleDslTokenKind.IDENTIFIER, GradleDslTokenKind.STRING, GradleDslTokenKind.NUMBER -> at - 1
                    else -> null
                }
            }
            var depth = 1
            while (depth > 0) {
                when (code.getOrNull(--at)?.text ?: return null) {
                    close -> depth++
                    open -> depth--
                }
            }
            val target = callTargetBefore(at) ?: return at - 1
            at--
            if (target.kind != GradleDslTokenKind.RPAREN && !code.isCallable(at, dialect)) return at
        }
    }

    private data class ReceiverUse(val after: Int, val passedToWith: Boolean = false, val indexedCall: Boolean = false)

    private fun Fabric262GradleSource.isWithCall(open: Int): Boolean {
        val callee = code.beforeTypeArguments(open) ?: return false
        return memberName(code, callee) == "with" &&
            (!code.isMember(callee) || code.getOrNull(callee - 2)?.text == "kotlin")
    }

    private fun Fabric262GradleSource.receiverUse(i: Int, end: Int = i + 1): ReceiverUse {
        var left = i - 1
        var after = end
        while (true) {
            when (code.getOrNull(after)?.text) {
                "!" -> if (code.getOrNull(after + 1)?.text == "!") {
                    after += 2
                    continue
                }
                "as" -> {
                    val start = if (code.getOrNull(after + 1)?.text == "?") after + 2 else after + 1
                    after = code.afterCastType(start) ?: break
                    continue
                }
            }
            val delimiter = code.getOrNull(after)?.text
            if (delimiter != ")" && delimiter != ",") break
            while (code.getOrNull(left)?.text in setOf(".", "?.")) {
                val dot = code[left]
                val prefix = code.getOrNull(left - 1)
                if (prefix != null && prefix.endOffset == dot.startOffset &&
                    (prefix.text == "?" && dot.text == "?." || prefix.text == "*" && dot.text == ".")) left--
                left = beforeQualifier(left) ?: break
            }
            if (dialect == GradleDslDialect.GROOVY && code.getOrNull(left)?.text == ")") {
                var open = left - 1
                while (code.getOrNull(open)?.typeArgumentDelta() != null) open--
                if (code.getOrNull(open)?.text != "(" || code.afterCastType(open + 1) != left ||
                    isCallResultClose(left, dialect)) break
                left = open - 1
                continue
            }
            if (dialect == GradleDslDialect.KOTLIN && code.getOrNull(left)?.text == "=" &&
                code.getOrNull(left - 1)?.text == "receiver" && code.getOrNull(left - 2)?.text == "(" &&
                callTargetBefore(left - 2) != null && isWithCall(left - 2)) {
                return ReceiverUse(after, passedToWith = true)
            }
            if (code.getOrNull(left)?.text != "(") break
            val target = callTargetBefore(left)
            if (target != null) {
                if (isWithCall(left)) return ReceiverUse(after, passedToWith = true)
                if (code.isCallable(left - 1, dialect)) {
                    return ReceiverUse(after, indexedCall = delimiter == ")" && code.isSubscript(after + 1))
                }
                if (target.kind == GradleDslTokenKind.RPAREN && isCallResultClose(left - 1, dialect)) break
                // An assignment RHS requires an expression, so yield here is an identifier, not a statement.
                if (dialect == GradleDslDialect.GROOVY && target.text == "yield" &&
                    code.getOrNull(left - 2)?.kind == GradleDslTokenKind.ASSIGN) break
            }
            if (delimiter == ",") break
            left--
            after++
        }
        return ReceiverUse(after)
    }

    private fun List<GradleDslToken>.isSubscript(at: Int): Boolean {
        val tok = getOrNull(at) ?: return false
        if (tok.text != "?") return tok.text == "["
        val next = getOrNull(at + 1) ?: return false
        return next.text == "[" && tok.endOffset == next.startOffset
    }

    private fun Fabric262GradleSource.literalValue(token: GradleDslToken): String? {
        if (token.kind != GradleDslTokenKind.STRING || expressionsIn(token).isNotEmpty() || isSlashy(token)) return null
        if (dialect != GradleDslDialect.GROOVY) return token.unquotedLiteralOrNull(dialect)
        val raw = token.span.slice(original)
        val width = if (raw.startsWith(raw.first().toString().repeat(3))) 3 else 1
        return decodeGroovy(raw.substring(width, raw.length - width))
    }

    private fun Fabric262GradleSource.memberName(tokens: List<GradleDslToken>, i: Int): String? {
        val token = tokens.getOrNull(i) ?: return null
        if (token.kind == GradleDslTokenKind.IDENTIFIER) return token.text.removeSurrounding("`")
        if (token.kind != GradleDslTokenKind.STRING || !tokens.isMember(i)) return null
        if (isSlashy(token)) return original.substring(token.startOffset + 1, token.endOffset - 1)
        return literalValue(token)
    }

    private fun Fabric262GradleSource.isInvocation(
        tokens: List<GradleDslToken>, i: Int, trailingBrace: Int? = null,
    ): Boolean {
        val next = tokens.getOrNull(i + 1)
        val start = next?.startOffset ?: trailingBrace ?: return false
        val gap = tokens[i].endOffset until start
        if (gap.any { this.statements[it] == ';' }) return false
        if (gap.any { this.statements[it] in "\r\n" } && !tokens.hidesNewlineBefore(i + 1)) return false
        if (this.statements[start] in "({") return true
        if (dialect != GradleDslDialect.GROOVY || next == null) return false
        return when (next.kind) {
            GradleDslTokenKind.STRING, GradleDslTokenKind.NUMBER -> true
            GradleDslTokenKind.IDENTIFIER -> next.text !in setOf("as", "in", "instanceof")
            // Groovy permits whitespace before a subscript, e.g. map.add [0].
            else -> false
        }
    }

    // The shared parser classifies statements starting with val/var as declarations even in Groovy.
    private fun Fabric262GradleSource.isIndexedGroovyCall(tokens: List<GradleDslToken>): Boolean {
        if (dialect != GradleDslDialect.GROOVY || tokens.firstOrNull()?.text !in setOf("val", "var")) return false
        var receiver = 1
        while (tokens.getOrNull(receiver)?.text == "(") receiver++
        if (receiver == 1 || tokens.getOrNull(receiver)?.text !in Fabric262ProjectLayout.receiverNames) return false
        var after = receiver + 1
        repeat(receiver - 1) {
            if (tokens.getOrNull(after++)?.text != ")") return false
        }
        return tokens.isSubscript(after) && isInvocation(tokens, 0)
    }

    private fun verifyDispatch(input: Fabric262GradleSource, embedded: Boolean = false) {
        require(input.document.isBalanced) { "Unbalanced Gradle build" }
        val code = input.code
        require(code.indices.none { i ->
            val token = code[i]
            val next = code.getOrNull(i + 1)
            if (code.isMember(i)) {
                if (token.kind == GradleDslTokenKind.LPAREN) return@none true
                if (token.kind == GradleDslTokenKind.STRING &&
                    (input.original.startsWith("$/", token.startOffset) || '\\' in token.span.slice(input.original) ||
                        token.hasInterpolation || input.expressionsIn(token).isNotEmpty())) return@none true
            }
            when (input.memberName(code, i) ?: token.text) {
                "::" -> true
                "metaClass", "getMetaClass", "invokeMethod", "getMetaMethod" ->
                    code.isMember(i) || next?.text == "(" || next?.text == "{"
                ".", "?." -> next?.text == "&"
                "dependencies" -> code.isSubscript(input.receiverUse(i).after) ||
                    embedded && next?.text in setOf("(", "{")
                // An interpolation cannot be a standalone, editable declaration.
                "add", "minecraft" -> embedded &&
                    (next?.text in setOf("(", "{") || input.isInvocation(code, i))
                else -> false
            }
        }) { "Indirect Gradle dependency addition via callable reference or dynamic dispatch" }
        require(!Fabric262ProjectLayout.shadowsReceiver(code, input.text)) { "Shadowed Gradle receiver" }
        for (expression in input.expressions) verifyDispatch(expression.body, embedded = true)
    }

    init {
        verifyDispatch(script)
        val receivers = Fabric262ProjectLayout.receiverNames + setOf("plugins", "inputs", "tasks", "processResources")
        for (parsedStmt in document.allStatements) {
            val headerEnd = parsedStmt.trailingBlock?.openBraceOffset ?: parsedStmt.endOffset
            val raw = statements.substring(parsedStmt.startOffset, headerEnd)
            val stmt = raw.trim()
            if (stmt.isEmpty()) continue
            val offset = parsedStmt.startOffset + raw.takeWhile { it.isWhitespace() }.length
            val chain = parsedStmt.ownerChain
            val bindingStmt = if (parsedStmt.statementKind == GradleDslStatementKind.VARIABLE_DECLARATION &&
                script.isIndexedGroovyCall(parsedStmt.tokens)) {
                parsedStmt.copy(statementKind = GradleDslStatementKind.EXPRESSION)
            } else parsedStmt
            if (chain.isEmpty() || chain == listOf("dependencies") || chain == listOf("ext")) {
                require(!Fabric262ProjectLayout.shadows(bindingStmt, "minecraft")) {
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
            require(receivers.none { Fabric262ProjectLayout.shadows(bindingStmt, it) }) {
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
                script.memberName(tokens, i) == "add" &&
                    script.isInvocation(tokens, i, parsedStmt.trailingBlock?.openBraceOffset)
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
                val config = tokens.getOrNull(configIndex)?.let { script.literalValue(it) }
                require(config != null && tokens.getOrNull(configIndex + 1)?.text == ",") { "Indirect Gradle configuration" }
                if (config == "minecraft") {
                    require(parsedStmt.trailingBlock == null && tokens.size == 8 &&
                        tokens[3].text == "(" && tokens[5].text == "," && tokens[7].text == ")") {
                        "Opaque Minecraft dependency addition"
                    }
                    val arg = tokens[6]
                    require(arg.kind == GradleDslTokenKind.STRING && !script.isSlashy(arg) && arg.text.first() in "'\"" &&
                        arg.text.last() == arg.text.first()) { "Indirect Minecraft binding" }
                    bindCoordinate(arg.span.slice(script.original).drop(1).dropLast(1),
                        arg.startOffset + 1, arg.text.first(), true)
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
                        for (interp in script.expressionsIn(tok)) {
                            val expr = interp.span.slice(script.original)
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
                consumed.fill(true, valueSpan.startOffset, valueSpan.endOffset)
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
        consumed.fill(true, start, start + value.length)
    }

    private fun taskInputOffsets(): Set<Int> = buildSet {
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
                add(token.startOffset)
            }
        }
    }

    private fun Fabric262GradleSource.configuresExtraProperties(dot: Int, member: Int): Boolean {
        // Groovy can put type arguments before the method name, Kotlin after it.
        if ((dot + 1 until member).any { memberName(code, it) == "ExtraPropertiesExtension" }) return true
        var at = member + 1
        if (code.getOrNull(at)?.text == "<") {
            val end = code.afterCastArguments(at) ?: return true
            if ((at + 1 until end).any { memberName(code, it) == "ExtraPropertiesExtension" }) return true
            at = end
        }
        // Inspect the target argument only, leaving unrelated configuration bodies alone.
        val start = at
        while (code.getOrNull(at)?.text == "(") at++
        val target = code.getOrNull(at) ?: return false
        if (target.kind == GradleDslTokenKind.STRING) {
            val stringValue = if (isSlashy(target) && original[target.startOffset] == '/' &&
                expressionsIn(target).isEmpty()) {
                original.substring(target.startOffset + 1, target.endOffset - 1)
            } else literalValue(target)
            if (stringValue == null || stringValue == "ext") return true
            // A literal prefix alone does not prove the name of a compound expression.
            var end = at + 1
            repeat((at - start - 1).coerceAtLeast(0)) {
                if (code.getOrNull(end++)?.text != ")") return true
            }
            return code.getOrNull(end)?.text !in setOf(")", ",", "{")
        }
        if (target.text == "{" || target.text == ")") return false
        while (code.getOrNull(at + 1)?.text == ".") {
            if (memberName(code, at) == "ExtraPropertiesExtension") return true
            at += 2
        }
        // A class literal identifies the type. A variable or call could supply any name.
        return memberName(code, at) != "class"
    }

    private fun verifyConsumers() {
        val taskInputs = taskInputOffsets()
        val keys = owners.keys + info.properties.keys.filter { it == "minecraft_range" || it == "minecraft_dependency" }
        if (keys.isEmpty()) return
        val reads = mutableListOf<Int>()
        val message = "Unproven Gradle property consumer"
        // Check structural access on the full token stream. Only proven reads of a
        // specific key may subsequently be discharged by a binding or safe metadata.
        fun inspect(input: Fabric262GradleSource, base: Int) {
            val code = input.code
            for ((i, token) in code.withIndex()) {
                val name = input.memberName(code, i) ?: continue
                val next = code.getOrNull(i + 1)
                if (name == "properties" && !code.isMember(i) && next?.text == ":" &&
                    code.getOrNull(i - 1)?.text in setOf("[", ",", "(")) continue
                val offset = base + token.startOffset
                if (name in keys) reads.add(offset)
                val call = next?.text == "(" && input.callTargetBefore(i + 1) != null
                when (name) {
                    "properties" -> require(input === script && offset in taskInputs) { message }
                    "getProperties" -> require(next?.text != "(") { message }
                    "project", "rootProject", "getProject", "getRootProject", "findProject" -> {
                        val end = when {
                            name == "getProject" || name == "getRootProject" -> {
                                if (!call || code.getOrNull(i + 2)?.text != ")") continue
                                i + 3
                            }
                            call && (name == "project" || name == "findProject") -> {
                                var end = requireNotNull(code.afterGroup(i + 1)) { message }
                                if (name == "project" && code.getOrNull(end)?.text == "{") {
                                    end = requireNotNull(code.afterGroup(end)) { message }
                                }
                                end
                            }
                            name == "findProject" -> continue
                            else -> i + 1
                        }
                        val after = input.receiverUse(i, end).after
                        val memberIndex = code.memberAfterDot(after)
                        val member = memberIndex?.let { input.memberName(code, it) }
                        require(!code.isSubscript(after) && member != "getAt" && member !in RECEIVER_SCOPE_FUNCTIONS) { message }
                    }
                    "ext", "extra", "extraProperties", "getExtraProperties" -> {
                        val end = if (name == "getExtraProperties") {
                            if (!call || code.getOrNull(i + 2)?.text != ")") continue
                            i + 3
                        } else i + 1
                        val (after, passedToWith) = input.receiverUse(i, end)
                        val memberIndex = code.memberAfterDot(after)
                        val member = memberIndex?.let { input.memberName(code, it) }
                        val suffix = code.getOrNull(after)?.text
                        require(!code.isSubscript(after) && member !in EXTRA_READS &&
                            member !in RECEIVER_SCOPE_FUNCTIONS && !passedToWith &&
                            suffix != "{" && !(name in setOf("ext", "extra") && suffix == "(")) { message }
                    }
                    "extensions", "getExtensions" -> {
                        val end = if (name == "getExtensions") {
                            if (!call || code.getOrNull(i + 2)?.text != ")") continue
                            i + 3
                        } else i + 1
                        val (after, passedToWith) = input.receiverUse(i, end)
                        val memberIndex = code.memberAfterDot(after)
                        val member = memberIndex?.let { input.memberName(code, it) }
                        // In fn((extensions.getExtraProperties()))[0] only the call result is indexed.
                        val indexedCall = member == "getExtraProperties" && memberIndex != null &&
                            code.getOrNull(memberIndex + 1)?.text == "(" && code.getOrNull(memberIndex + 2)?.text == ")" &&
                            input.receiverUse(memberIndex, memberIndex + 3).indexedCall
                        require(!code.isSubscript(after) && member !in RECEIVER_SCOPE_FUNCTIONS && !passedToWith &&
                            (member !in EXTENSION_LOOKUPS || indexedCall) &&
                            !(member == "configure" && memberIndex != null &&
                                input.configuresExtraProperties(after, memberIndex))) { message }
                    }
                    "apply" -> require(code.getOrNull(i + if (next?.text == "(") 2 else 1)?.text != "from") { message }
                    "findProperty", "property", "gradleProperty", "hasProperty" -> {
                        val parens = next?.text == "("
                        if (!parens && !input.isInvocation(code, i)) continue
                        val arg = code.getOrNull(i + if (parens) 2 else 1)
                        val key = requireNotNull(arg?.let { input.literalValue(it) }) { message }
                        require(key.matches(Regex("""[\w.-]+""")) &&
                            (!parens || code.getOrNull(i + 3)?.text == ")")) { message }
                        if (key in keys) reads.add(offset)
                    }
                }
            }
            for ((_, span, body) in input.expressions) {
                val prefix = if (input.original.startsWith("\${", span.startOffset)) 2 else 1
                inspect(body, base + span.startOffset + prefix)
            }
        }
        inspect(script, 0)
        consumeSafeMinecraftMetadata()
        require(reads.all { consumed[it] }) { message }
        fun visit(dir: Path) {
            Files.list(dir).use { paths ->
                paths.forEach { path ->
                    if (path == info.buildGradleFile || path.fileName.toString() in
                        setOf(".git", ".gradle", "build", "out", "run", "runs", ".modporter")) return@forEach
                    StagedProject.checkEntry(path)
                    if (Files.isDirectory(path)) visit(path)
                    else if (path.toString().endsWith(".gradle") || path.toString().endsWith(".gradle.kts")) {
                        val otherDialect = GradleDslDialect.fromFileName(path.fileName.toString())
                        val other = Fabric262GradleSource.scan(Files.readString(path), otherDialect)
                        verifyDispatch(other)
                        reads.clear()
                        inspect(other, 0)
                        require(reads.isEmpty()) { message }
                    }
                }
            }
        }
        visit(info.root)
    }
}

// Groovy octal uses at most two digits unless the leading digit is 0..3.
// Decode once so an escaped backslash cannot introduce another escape.
internal fun decodeGroovy(raw: String): String = buildString {
    var i = 0
    while (i < raw.length) {
        val ch = raw[i++]
        if (ch != '\\') {
            append(ch)
            continue
        }
        require(i < raw.length) { "Incomplete Groovy escape" }
        when (val escape = raw[i++]) {
            in '0'..'7' -> {
                val start = i - 1
                val limit = start + if (escape <= '3') 3 else 2
                while (i < raw.length && i < limit && raw[i] in '0'..'7') i++
                append(raw.substring(start, i).toInt(8).toChar())
            }
            'u' -> {
                require(i + 4 <= raw.length && raw.substring(i, i + 4).all { it in "0123456789abcdefABCDEF" }) {
                    "Invalid Groovy Unicode escape"
                }
                append(raw.substring(i, i + 4).toInt(16).toChar())
                i += 4
            }
            'b' -> append('\b')
            't' -> append('\t')
            'n' -> append('\n')
            'f' -> append('\u000c')
            'r' -> append('\r')
            's' -> append(' ')
            '\\', '\'', '"', '$' -> append(escape)
            '\n' -> Unit
            '\r' -> if (raw.getOrNull(i) == '\n') i++
            else -> throw IllegalArgumentException("Invalid Groovy escape")
        }
    }
}
