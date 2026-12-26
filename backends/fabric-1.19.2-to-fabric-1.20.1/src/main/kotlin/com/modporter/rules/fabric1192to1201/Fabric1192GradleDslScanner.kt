package com.modporter.rules.fabric1192to1201

/**
 * Comment- and string-aware Gradle DSL (Groovy `.gradle` and Kotlin `.gradle.kts`) lexer and
 * brace-scope block tree scanner.
 *
 * Ensures Gradle build rewrites never mutate comments (`//`, `/* ... */`), string literals
 * (`'...'`, `"..."`, `'''...'''`, `"""..."""`), or statements outside their proven DSL scope
 * (e.g. `plugins { ... }`, archive tasks vs `ext { ... }`, and per-scope `repositories { ... }`).
 */
internal object Fabric1192GradleDslScanner {
    enum class TokenKind {
        IDENT,
        NUMBER,
        STRING,
        SYMBOL,
        NEWLINE,
        COMMENT,
    }

    data class Token(
        val kind: TokenKind,
        val text: String,
        val start: Int,
        val end: Int,
    ) {
        fun unquotedString(): String? {
            if (kind != TokenKind.STRING) return null
            return when {
                text.length >= 6 && text.startsWith("\"\"\"") && text.endsWith("\"\"\"") ->
                    text.substring(3, text.length - 3)
                text.length >= 6 && text.startsWith("'''") && text.endsWith("'''") ->
                    text.substring(3, text.length - 3)
                text.length >= 2 && (text.startsWith("\"") && text.endsWith("\"") || text.startsWith("'") && text.endsWith("'")) ->
                    text.substring(1, text.length - 1)
                else -> null
            }
        }
    }

    data class TextEdit(
        val start: Int,
        val end: Int,
        val replacement: String,
    )

    class DslBlock(
        val headerTokens: List<Token>,
        val headerStart: Int,
        val openBrace: Int,
        val closeBrace: Int,
        val parent: DslBlock?,
        val directStatements: List<List<Token>>,
        val children: List<DslBlock>,
    ) {
        /** Leading DSL block name (e.g. `plugins`, `repositories`, `buildscript`, `ext`, `jar`). */
        val primaryName: String? = extractPrimaryName(headerTokens)

        fun ancestorNames(): List<String> {
            val out = mutableListOf<String>()
            var cur = parent
            while (cur != null) {
                cur.primaryName?.let { out.add(it) }
                cur = cur.parent
            }
            out.reverse()
            return out
        }

        fun hasAncestorNamed(name: String): Boolean {
            var cur = parent
            while (cur != null) {
                if (cur.primaryName == name) return true
                cur = cur.parent
            }
            return false
        }

        fun allBlocks(): List<DslBlock> {
            val out = mutableListOf<DslBlock>()
            fun visit(b: DslBlock) {
                out.add(b)
                for (c in b.children) visit(c)
            }
            visit(this)
            return out
        }
    }

    data class ParsedScript(
        val text: String,
        val isKts: Boolean,
        val tokens: List<Token>,
        val root: DslBlock,
    ) {
        val allBlocks: List<DslBlock> = root.children.flatMap { it.allBlocks() }

        fun lineOf(offset: Int): Int {
            var line = 1
            val limit = offset.coerceIn(0, text.length)
            for (i in 0 until limit) {
                if (text[i] == '\n') line++
            }
            return line
        }

        fun tokensInRange(start: Int, end: Int): List<Token> =
            tokens.filter { it.start >= start && it.end <= end }
    }

    private val ARCHIVE_TASK_NAMES = setOf(
        "jar",
        "sourcesJar",
        "javadocJar",
        "shadowJar",
        "remapJar",
        "remapSourcesJar",
        "zip",
        "tar",
    )

    private val ARCHIVE_CLASS_NAMES = setOf(
        "Jar",
        "Zip",
        "Tar",
        "ShadowJar",
        "RemapJarTask",
        "RemapSourcesJarTask",
        "AbstractArchiveTask",
    )

    private val NON_ARCHIVE_ANCESTORS = setOf(
        "ext",
        "extra",
        "publishing",
        "dependencies",
        "repositories",
        "plugins",
        "pluginManagement",
        "buildscript",
        "loom",
    )

    fun parse(text: String, isKts: Boolean): ParsedScript {
        val tokens = lex(text, isKts)
        val root = parseBlocks(text, tokens)
        return ParsedScript(text, isKts, tokens, root)
    }

    fun applyEdits(text: String, edits: List<TextEdit>): String {
        if (edits.isEmpty()) return text
        val ordered = edits.sortedByDescending { it.start }
        var prevStart = text.length + 1
        val sb = StringBuilder(text)
        for (e in ordered) {
            require(e.start in 0..e.end && e.end <= text.length) {
                "Out-of-bounds TextEdit [${e.start}, ${e.end}) for length ${text.length}"
            }
            require(e.end <= prevStart) {
                "Overlapping TextEdits at [${e.start}, ${e.end}) vs next start $prevStart"
            }
            sb.replace(e.start, e.end, e.replacement)
            prevStart = e.start
        }
        return sb.toString()
    }

    fun isZeroArgCall(stmt: List<Token>, methodName: String): Boolean =
        stmt.size == 3 &&
            stmt[0].kind == TokenKind.IDENT && stmt[0].text == methodName &&
            stmt[1].kind == TokenKind.SYMBOL && stmt[1].text == "(" &&
            stmt[2].kind == TokenKind.SYMBOL && stmt[2].text == ")"

    fun isArchiveTaskBlock(block: DslBlock): Boolean {
        val hdr = block.headerTokens
        if (hdr.isEmpty()) return false
        if (block.primaryName in NON_ARCHIVE_ANCESTORS) return false
        if (block.ancestorNames().any { it in NON_ARCHIVE_ANCESTORS }) return false

        // 1. Simple or dotted archive task name: jar, tasks.jar, project.tasks.jar, sourcesJar, shadowJar, remapJar
        if (hdr.all { it.kind == TokenKind.IDENT || it.text == "." }) {
            val lastIdent = hdr.lastOrNull { it.kind == TokenKind.IDENT }?.text
            if (lastIdent in ARCHIVE_TASK_NAMES) return true
        }

        // 2. task foo(type: Jar) / task(foo, type: Jar)
        if (hdr.first().kind == TokenKind.IDENT && hdr.first().text == "task") {
            for (i in 0 until hdr.size - 2) {
                if (hdr[i].kind == TokenKind.IDENT && hdr[i].text == "type" &&
                    hdr[i + 1].text == ":" &&
                    hdr[i + 2].kind == TokenKind.IDENT && hdr[i + 2].text in ARCHIVE_CLASS_NAMES
                ) {
                    return true
                }
            }
        }

        // 3. tasks.withType(Jar) / tasks.withType<Jar>() / .configureEach / .all
        val withTypeIdx = hdr.indexOfFirst { it.kind == TokenKind.IDENT && it.text == "withType" }
        if (withTypeIdx >= 0) {
            val tail = hdr.subList(withTypeIdx + 1, hdr.size)
            if (tail.any { it.kind == TokenKind.IDENT && it.text in ARCHIVE_CLASS_NAMES }) return true
        }

        // 4. tasks.named/getByName/findByName/register/create
        val taskCallIdx = hdr.indexOfFirst {
            it.kind == TokenKind.IDENT && it.text in setOf("named", "getByName", "findByName", "register", "create")
        }
        if (taskCallIdx >= 0) {
            val callName = hdr[taskCallIdx].text
            val tail = hdr.subList(taskCallIdx + 1, hdr.size)
            // Explicit archive type argument: named<Jar>(...), register<Jar>(...), register("foo", Jar), create("foo", Jar::class)
            if (tail.any { it.kind == TokenKind.IDENT && it.text in ARCHIVE_CLASS_NAMES }) return true
            // Named existing archive task by exact task name: tasks.named("jar") / tasks.getByName('sourcesJar')
            if (callName in setOf("named", "getByName", "findByName")) {
                val firstStr = tail.firstOrNull { it.kind == TokenKind.STRING }?.unquotedString()
                if (firstStr in ARCHIVE_TASK_NAMES) return true
            }
        }

        return false
    }

    /**
     * Computes an edit range to remove a standalone statement on its own line (including leading
     * indentation and trailing newline) or just the statement (and optional `;`) when sharing a line.
     */
    fun removalRangeForStatement(text: String, stmt: List<Token>): Pair<Int, Int> {
        val start = stmt.first().start
        val end = stmt.last().end
        var lineStart = start
        while (lineStart > 0 && text[lineStart - 1] != '\n' && text[lineStart - 1] != '\r') {
            lineStart--
        }
        var lineEnd = end
        while (lineEnd < text.length && text[lineEnd] != '\n' && text[lineEnd] != '\r') {
            lineEnd++
        }
        val beforeOnLine = text.substring(lineStart, start)
        val afterOnLine = text.substring(end, lineEnd)
        if (beforeOnLine.isBlank() && afterOnLine.trim().let { it.isEmpty() || it == ";" }) {
            var removeEnd = lineEnd
            if (removeEnd < text.length && text[removeEnd] == '\r') removeEnd++
            if (removeEnd < text.length && text[removeEnd] == '\n') removeEnd++
            return lineStart to removeEnd
        }
        var removeEnd = end
        while (removeEnd < lineEnd && (text[removeEnd] == ' ' || text[removeEnd] == '\t')) removeEnd++
        if (removeEnd < lineEnd && text[removeEnd] == ';') removeEnd++
        return start to removeEnd
    }

    private fun extractPrimaryName(header: List<Token>): String? {
        if (header.isEmpty()) return null
        // Simple: `plugins`, `repositories`, `ext`, `buildscript`, `jar`
        if (header.size == 1 && header[0].kind == TokenKind.IDENT) return header[0].text
        // Dotted without parens: `project.repositories`, `tasks.jar`
        if (header.all { it.kind == TokenKind.IDENT || it.text == "." }) {
            return header.lastOrNull { it.kind == TokenKind.IDENT }?.text
        }
        // Call form like `repositories(...)` or `maven { ... }` -> leading ident
        return header.firstOrNull { it.kind == TokenKind.IDENT }?.text
    }

    private fun lex(text: String, isKts: Boolean): List<Token> {
        val out = mutableListOf<Token>()
        var i = 0
        val n = text.length
        while (i < n) {
            val ch = text[i]
            when {
                ch == '\r' -> {
                    val start = i
                    i++
                    if (i < n && text[i] == '\n') i++
                    out.add(Token(TokenKind.NEWLINE, text.substring(start, i), start, i))
                }
                ch == '\n' -> {
                    out.add(Token(TokenKind.NEWLINE, "\n", i, i + 1))
                    i++
                }
                ch == ' ' || ch == '\t' || ch == '\u000C' -> {
                    i++
                }
                ch == '/' && i + 1 < n && text[i + 1] == '/' -> {
                    val start = i
                    i += 2
                    while (i < n && text[i] != '\n' && text[i] != '\r') i++
                    out.add(Token(TokenKind.COMMENT, text.substring(start, i), start, i))
                }
                ch == '/' && i + 1 < n && text[i + 1] == '*' -> {
                    val start = i
                    i += 2
                    var depth = 1
                    while (i < n && depth > 0) {
                        if (isKts && text[i] == '/' && i + 1 < n && text[i + 1] == '*') {
                            depth++
                            i += 2
                        } else if (text[i] == '*' && i + 1 < n && text[i + 1] == '/') {
                            depth--
                            i += 2
                        } else {
                            i++
                        }
                    }
                    out.add(Token(TokenKind.COMMENT, text.substring(start, i), start, i))
                }
                ch == '"' && i + 2 < n && text[i + 1] == '"' && text[i + 2] == '"' -> {
                    val start = i
                    i = scanTripleQuoted(text, i, '"', allowEscapes = !isKts, allowInterpolation = true)
                    out.add(Token(TokenKind.STRING, text.substring(start, i), start, i))
                }
                !isKts && ch == '\'' && i + 2 < n && text[i + 1] == '\'' && text[i + 2] == '\'' -> {
                    val start = i
                    i = scanTripleQuoted(text, i, '\'', allowEscapes = true, allowInterpolation = false)
                    out.add(Token(TokenKind.STRING, text.substring(start, i), start, i))
                }
                ch == '"' -> {
                    val start = i
                    i = scanQuoted(text, i, '"', allowInterpolation = true, isKts = isKts)
                    out.add(Token(TokenKind.STRING, text.substring(start, i), start, i))
                }
                ch == '\'' -> {
                    val start = i
                    i = scanQuoted(text, i, '\'', allowInterpolation = false, isKts = isKts)
                    out.add(Token(TokenKind.STRING, text.substring(start, i), start, i))
                }
                ch.isLetter() || ch == '_' || ch == '$' -> {
                    val start = i
                    i++
                    while (i < n && (text[i].isLetterOrDigit() || text[i] == '_' || text[i] == '$')) i++
                    out.add(Token(TokenKind.IDENT, text.substring(start, i), start, i))
                }
                ch.isDigit() -> {
                    val start = i
                    i++
                    while (i < n && (text[i].isLetterOrDigit() || text[i] == '_')) i++
                    out.add(Token(TokenKind.NUMBER, text.substring(start, i), start, i))
                }
                else -> {
                    out.add(Token(TokenKind.SYMBOL, ch.toString(), i, i + 1))
                    i++
                }
            }
        }
        return out
    }

    private fun scanQuoted(text: String, start: Int, quote: Char, allowInterpolation: Boolean, isKts: Boolean): Int {
        var i = start + 1
        val n = text.length
        while (i < n) {
            val ch = text[i]
            if (ch == '\\' && i + 1 < n) {
                i += 2
                continue
            }
            if (allowInterpolation && ch == '$' && i + 1 < n && text[i + 1] == '{') {
                i = scanInterpolationBraces(text, i + 2, isKts)
                continue
            }
            if (ch == quote) {
                return i + 1
            }
            if (ch == '\n' || ch == '\r') {
                return i
            }
            i++
        }
        return n
    }

    private fun scanTripleQuoted(
        text: String,
        start: Int,
        quote: Char,
        allowEscapes: Boolean,
        allowInterpolation: Boolean,
    ): Int {
        var i = start + 3
        val n = text.length
        while (i < n) {
            val ch = text[i]
            if (allowEscapes && ch == '\\' && i + 1 < n) {
                i += 2
                continue
            }
            if (allowInterpolation && ch == '$' && i + 1 < n && text[i + 1] == '{') {
                i = scanInterpolationBraces(text, i + 2, isKts = !allowEscapes)
                continue
            }
            if (ch == quote && i + 2 < n && text[i + 1] == quote && text[i + 2] == quote) {
                return i + 3
            }
            i++
        }
        return n
    }

    private fun scanInterpolationBraces(text: String, startAfterOpen: Int, isKts: Boolean): Int {
        var i = startAfterOpen
        val n = text.length
        var depth = 1
        while (i < n && depth > 0) {
            val ch = text[i]
            when {
                ch == '{' -> { depth++; i++ }
                ch == '}' -> { depth--; i++ }
                ch == '"' -> i = scanQuoted(text, i, '"', allowInterpolation = true, isKts = isKts)
                ch == '\'' -> i = scanQuoted(text, i, '\'', allowInterpolation = false, isKts = isKts)
                ch == '/' && i + 1 < n && text[i + 1] == '/' -> {
                    i += 2
                    while (i < n && text[i] != '\n' && text[i] != '\r') i++
                }
                ch == '/' && i + 1 < n && text[i + 1] == '*' -> {
                    i += 2
                    while (i < n && !(text[i] == '*' && i + 1 < n && text[i + 1] == '/')) i++
                    if (i + 1 < n) i += 2
                }
                else -> i++
            }
        }
        return i
    }

    private fun parseBlocks(text: String, tokens: List<Token>): DslBlock {
        fun nextSignificantToken(fromIdx: Int): Token? {
            var j = fromIdx
            while (j < tokens.size) {
                val tk = tokens[j]
                if (tk.kind != TokenKind.COMMENT && tk.kind != TokenKind.NEWLINE) return tk
                j++
            }
            return null
        }

        class MutableNode(
            val headerTokens: List<Token>,
            val headerStart: Int,
            val openBrace: Int,
            var closeBrace: Int = text.length,
            val directStatements: MutableList<List<Token>> = mutableListOf(),
            val children: MutableList<MutableNode> = mutableListOf(),
            val curStmt: MutableList<Token> = mutableListOf(),
            var parenDepth: Int = 0,
            var bracketDepth: Int = 0,
        ) {
            fun flushStmt() {
                if (curStmt.isNotEmpty()) {
                    directStatements.add(curStmt.toList())
                    curStmt.clear()
                }
            }
        }

        val rootNode = MutableNode(emptyList(), 0, -1, text.length)
        val nodeStack = ArrayDeque<MutableNode>()
        nodeStack.addLast(rootNode)

        for (idx in tokens.indices) {
            val tok = tokens[idx]
            val top = nodeStack.last()
            when (tok.kind) {
                TokenKind.COMMENT -> continue
                TokenKind.NEWLINE -> {
                    if (top.parenDepth == 0 && top.bracketDepth == 0) {
                        val next = nextSignificantToken(idx + 1)
                        val continues = next != null && (next.text == "{" || next.text == ".")
                        if (!continues) {
                            top.flushStmt()
                        }
                    }
                }
                TokenKind.SYMBOL -> {
                    when (tok.text) {
                        "(" -> { top.parenDepth++; top.curStmt.add(tok) }
                        ")" -> { if (top.parenDepth > 0) top.parenDepth--; top.curStmt.add(tok) }
                        "[" -> { top.bracketDepth++; top.curStmt.add(tok) }
                        "]" -> { if (top.bracketDepth > 0) top.bracketDepth--; top.curStmt.add(tok) }
                        ";" -> {
                            if (top.parenDepth == 0 && top.bracketDepth == 0) top.flushStmt()
                            else top.curStmt.add(tok)
                        }
                        "{" -> {
                            val hdr = top.curStmt.toList()
                            val hdrStart = hdr.firstOrNull()?.start ?: tok.start
                            top.curStmt.clear()
                            val child = MutableNode(hdr, hdrStart, tok.start)
                            top.children.add(child)
                            nodeStack.addLast(child)
                        }
                        "}" -> {
                            top.flushStmt()
                            if (nodeStack.size > 1) {
                                top.closeBrace = tok.end
                                nodeStack.removeLast()
                            }
                        }
                        else -> top.curStmt.add(tok)
                    }
                }
                else -> top.curStmt.add(tok)
            }
        }
        while (nodeStack.isNotEmpty()) {
            val top = nodeStack.removeLast()
            top.flushStmt()
        }

        fun freeze(node: MutableNode, parent: DslBlock?): DslBlock {
            val childrenList = mutableListOf<DslBlock>()
            val block = DslBlock(
                headerTokens = node.headerTokens,
                headerStart = node.headerStart,
                openBrace = node.openBrace,
                closeBrace = node.closeBrace,
                parent = parent,
                directStatements = node.directStatements.toList(),
                children = childrenList,
            )
            for (c in node.children) {
                childrenList.add(freeze(c, if (parent == null && node === rootNode) null else block))
            }
            return block
        }

        return freeze(rootNode, null)
    }
}
