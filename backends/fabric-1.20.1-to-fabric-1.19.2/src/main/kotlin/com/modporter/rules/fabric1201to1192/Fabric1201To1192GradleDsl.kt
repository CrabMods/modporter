package com.modporter.rules.fabric1201to1192

/**
 * Comment- and string-aware Gradle Groovy/Kotlin DSL lexer and brace-scope analyzer.
 *
 * Ensures Gradle build/settings script transformations never mutate line comments (`//...`),
 * block comments (`/*...*/`, nested in Kotlin DSL), single/double/triple-quoted string literals
 * (including backslash escapes and `${...}` interpolations), or expressions outside their owning
 * DSL blocks (such as top-level `plugins { ... }`, `pluginManagement { ... }`, and
 * `dependencies { ... }`).
 */
internal object Fabric1201To1192GradleDsl {
    enum class TokenKind {
        IDENT,
        NUMBER,
        STRING,
        CHAR,
        LBRACE,
        RBRACE,
        LPAREN,
        RPAREN,
        LBRACKET,
        RBRACKET,
        DOT,
        COMMA,
        SEMI,
        EQ,
        NEWLINE,
        SYMBOL,
        LINE_COMMENT,
        BLOCK_COMMENT,
    }

    data class Token(
        val kind: TokenKind,
        val text: String,
        val start: Int,
        val end: Int,
        val line: Int,
        val stringContent: String? = null,
        val stringQuote: String? = null,
        val isTripleString: Boolean = false,
    ) {
        val isComment: Boolean get() = kind == TokenKind.LINE_COMMENT || kind == TokenKind.BLOCK_COMMENT
    }

    data class DslBlock(
        val name: String,
        val depth: Int,
        val parentName: String?,
        val headerTokenIndex: Int,
        val lbraceTokenIndex: Int,
        val rbraceTokenIndex: Int,
        val lbraceCharOffset: Int,
        val rbraceCharOffset: Int,
    )

    data class PluginDeclaration(
        val pluginId: String,
        val idToken: Token,
        val version: String?,
        val versionToken: Token?,
        val startOffset: Int,
        val endOffset: Int,
        val line: Int,
        val block: DslBlock,
    )

    data class DependencyStatement(
        val configuration: String,
        val startTokenIndex: Int,
        val endTokenIndex: Int,
        val line: Int,
        val stringTokens: List<Token>,
    )

    data class TextEdit(
        val start: Int,
        val end: Int,
        val replacement: String,
    )

    data class ParsedScript(
        val source: String,
        val isKts: Boolean,
        val allTokens: List<Token>,
        val codeTokens: List<Token>,
        val blocks: List<DslBlock>,
    )

    fun parse(source: String, isKts: Boolean): ParsedScript {
        val allTokens = tokenize(source, isKts)
        val codeTokens = allTokens.filter { !it.isComment }
        val blocks = findBlocks(codeTokens)
        return ParsedScript(source, isKts, allTokens, codeTokens, blocks)
    }

    fun stripComments(parsed: ParsedScript): String {
        val sb = StringBuilder(parsed.source)
        for (tok in parsed.allTokens) {
            if (tok.isComment) {
                for (idx in tok.start until tok.end) {
                    if (sb[idx] != '\n' && sb[idx] != '\r') sb[idx] = ' '
                }
            }
        }
        return sb.toString()
    }

    fun applyEdits(source: String, edits: List<TextEdit>): String {
        if (edits.isEmpty()) return source
        val sorted = edits.sortedWith(compareBy<TextEdit> { it.start }.thenBy { it.end })
        for (i in 1 until sorted.size) {
            require(sorted[i - 1].end <= sorted[i].start) {
                "Overlapping Gradle DSL edits: ${sorted[i - 1]} vs ${sorted[i]}"
            }
        }
        val sb = StringBuilder(source)
        for (edit in sorted.asReversed()) {
            sb.replace(edit.start, edit.end, edit.replacement)
        }
        return sb.toString()
    }

    fun tokenize(source: String, isKts: Boolean): List<Token> {
        val out = mutableListOf<Token>()
        val n = source.length
        var i = 0
        var line = 1

        fun scanInterpolatedExpr(startIdx: Int): Pair<Int, Int> {
            // startIdx points at '{' right after '$'
            var j = startIdx + 1
            var depth = 1
            var addedLines = 0
            while (j < n && depth > 0) {
                val ch = source[j]
                when {
                    ch == '\n' -> {
                        addedLines++
                        j++
                    }
                    ch == '{' -> {
                        depth++
                        j++
                    }
                    ch == '}' -> {
                        depth--
                        j++
                    }
                    ch == '"' -> {
                        j++
                        while (j < n) {
                            val sc = source[j]
                            if (sc == '\\' && j + 1 < n) {
                                if (source[j + 1] == '\n') addedLines++
                                j += 2
                            } else if (sc == '"') {
                                j++
                                break
                            } else {
                                if (sc == '\n') addedLines++
                                j++
                            }
                        }
                    }
                    ch == '\'' -> {
                        j++
                        while (j < n) {
                            val sc = source[j]
                            if (sc == '\\' && j + 1 < n) {
                                if (source[j + 1] == '\n') addedLines++
                                j += 2
                            } else if (sc == '\'') {
                                j++
                                break
                            } else {
                                if (sc == '\n') addedLines++
                                j++
                            }
                        }
                    }
                    else -> j++
                }
            }
            return j to addedLines
        }

        while (i < n) {
            val c = source[i]
            when {
                c == ' ' || c == '\t' || c == '\u000C' -> i++
                c == '\r' -> {
                    val start = i
                    val tokLine = line
                    if (i + 1 < n && source[i + 1] == '\n') i += 2 else i++
                    line++
                    out.add(Token(TokenKind.NEWLINE, source.substring(start, i), start, i, tokLine))
                }
                c == '\n' -> {
                    out.add(Token(TokenKind.NEWLINE, "\n", i, i + 1, line))
                    i++
                    line++
                }
                c == '/' && i + 1 < n && source[i + 1] == '/' -> {
                    val start = i
                    val tokLine = line
                    i += 2
                    while (i < n && source[i] != '\n' && source[i] != '\r') i++
                    out.add(Token(TokenKind.LINE_COMMENT, source.substring(start, i), start, i, tokLine))
                }
                c == '/' && i + 1 < n && source[i + 1] == '*' -> {
                    val start = i
                    val tokLine = line
                    i += 2
                    var depth = 1
                    while (i < n && depth > 0) {
                        if (isKts && source[i] == '/' && i + 1 < n && source[i + 1] == '*') {
                            depth++
                            i += 2
                        } else if (source[i] == '*' && i + 1 < n && source[i + 1] == '/') {
                            depth--
                            i += 2
                        } else {
                            if (source[i] == '\n') line++
                            i++
                        }
                    }
                    out.add(Token(TokenKind.BLOCK_COMMENT, source.substring(start, i), start, i, tokLine))
                }
                c == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"' -> {
                    val start = i
                    val tokLine = line
                    i += 3
                    val contentStart = i
                    var contentEnd = n
                    while (i < n) {
                        if (!isKts && source[i] == '\\' && i + 1 < n) {
                            if (source[i + 1] == '\n') line++
                            i += 2
                        } else if (source[i] == '$' && i + 1 < n && source[i + 1] == '{') {
                            val (nextIdx, added) = scanInterpolatedExpr(i + 1)
                            i = nextIdx
                            line += added
                        } else if (source[i] == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"') {
                            if (isKts) {
                                while (i + 3 < n && source[i + 3] == '"') i++
                            }
                            contentEnd = i
                            i += 3
                            break
                        } else {
                            if (source[i] == '\n') line++
                            i++
                        }
                    }
                    out.add(
                        Token(
                            kind = TokenKind.STRING,
                            text = source.substring(start, i),
                            start = start,
                            end = i,
                            line = tokLine,
                            stringContent = source.substring(contentStart, contentEnd.coerceAtMost(i)),
                            stringQuote = "\"\"\"",
                            isTripleString = true,
                        )
                    )
                }
                !isKts && c == '\'' && i + 2 < n && source[i + 1] == '\'' && source[i + 2] == '\'' -> {
                    val start = i
                    val tokLine = line
                    i += 3
                    val contentStart = i
                    var contentEnd = n
                    while (i < n) {
                        if (source[i] == '\\' && i + 1 < n) {
                            if (source[i + 1] == '\n') line++
                            i += 2
                        } else if (source[i] == '\'' && i + 2 < n && source[i + 1] == '\'' && source[i + 2] == '\'') {
                            contentEnd = i
                            i += 3
                            break
                        } else {
                            if (source[i] == '\n') line++
                            i++
                        }
                    }
                    out.add(
                        Token(
                            kind = TokenKind.STRING,
                            text = source.substring(start, i),
                            start = start,
                            end = i,
                            line = tokLine,
                            stringContent = source.substring(contentStart, contentEnd.coerceAtMost(i)),
                            stringQuote = "'''",
                            isTripleString = true,
                        )
                    )
                }
                c == '"' -> {
                    val start = i
                    val tokLine = line
                    i++
                    val contentStart = i
                    var contentEnd = n
                    while (i < n) {
                        val sc = source[i]
                        if (sc == '\\' && i + 1 < n) {
                            if (source[i + 1] == '\n') line++
                            i += 2
                        } else if (sc == '$' && i + 1 < n && source[i + 1] == '{') {
                            val (nextIdx, added) = scanInterpolatedExpr(i + 1)
                            i = nextIdx
                            line += added
                        } else if (sc == '"') {
                            contentEnd = i
                            i++
                            break
                        } else {
                            if (sc == '\n') line++
                            i++
                        }
                    }
                    out.add(
                        Token(
                            kind = TokenKind.STRING,
                            text = source.substring(start, i),
                            start = start,
                            end = i,
                            line = tokLine,
                            stringContent = source.substring(contentStart, contentEnd.coerceAtMost(i)),
                            stringQuote = "\"",
                            isTripleString = false,
                        )
                    )
                }
                c == '\'' -> {
                    val start = i
                    val tokLine = line
                    i++
                    val contentStart = i
                    var contentEnd = n
                    while (i < n) {
                        val sc = source[i]
                        if (sc == '\\' && i + 1 < n) {
                            if (source[i + 1] == '\n') line++
                            i += 2
                        } else if (sc == '\'') {
                            contentEnd = i
                            i++
                            break
                        } else {
                            if (sc == '\n') line++
                            i++
                        }
                    }
                    out.add(
                        Token(
                            kind = if (isKts) TokenKind.CHAR else TokenKind.STRING,
                            text = source.substring(start, i),
                            start = start,
                            end = i,
                            line = tokLine,
                            stringContent = source.substring(contentStart, contentEnd.coerceAtMost(i)),
                            stringQuote = "'",
                            isTripleString = false,
                        )
                    )
                }
                c == '{' -> { out.add(Token(TokenKind.LBRACE, "{", i, i + 1, line)); i++ }
                c == '}' -> { out.add(Token(TokenKind.RBRACE, "}", i, i + 1, line)); i++ }
                c == '(' -> { out.add(Token(TokenKind.LPAREN, "(", i, i + 1, line)); i++ }
                c == ')' -> { out.add(Token(TokenKind.RPAREN, ")", i, i + 1, line)); i++ }
                c == '[' -> { out.add(Token(TokenKind.LBRACKET, "[", i, i + 1, line)); i++ }
                c == ']' -> { out.add(Token(TokenKind.RBRACKET, "]", i, i + 1, line)); i++ }
                c == '.' -> { out.add(Token(TokenKind.DOT, ".", i, i + 1, line)); i++ }
                c == ',' -> { out.add(Token(TokenKind.COMMA, ",", i, i + 1, line)); i++ }
                c == ';' -> { out.add(Token(TokenKind.SEMI, ";", i, i + 1, line)); i++ }
                c == '=' && (i + 1 >= n || source[i + 1] != '=') -> {
                    out.add(Token(TokenKind.EQ, "=", i, i + 1, line))
                    i++
                }
                isKts && c == '`' -> {
                    val start = i
                    val tokLine = line
                    i++
                    while (i < n && source[i] != '`') {
                        if (source[i] == '\n') line++
                        i++
                    }
                    if (i < n && source[i] == '`') i++
                    out.add(Token(TokenKind.IDENT, source.substring(start, i), start, i, tokLine))
                }
                c.isLetter() || c == '_' || c == '$' -> {
                    val start = i
                    i++
                    while (i < n && (source[i].isLetterOrDigit() || source[i] == '_' || source[i] == '$')) i++
                    out.add(Token(TokenKind.IDENT, source.substring(start, i), start, i, line))
                }
                c.isDigit() -> {
                    val start = i
                    i++
                    while (i < n && (source[i].isLetterOrDigit() || source[i] == '_')) i++
                    out.add(Token(TokenKind.NUMBER, source.substring(start, i), start, i, line))
                }
                else -> {
                    val start = i
                    if ((c == '+' || c == '-' || c == '=' || c == '!' || c == '<' || c == '>') && i + 1 < n && source[i + 1] == '=') {
                        i += 2
                    } else {
                        i++
                    }
                    out.add(Token(TokenKind.SYMBOL, source.substring(start, i), start, i, line))
                }
            }
        }
        return out
    }

    private fun isStatementBoundary(tokens: List<Token>, idx: Int): Boolean {
        if (idx <= 0) return true
        val prev = tokens[idx - 1]
        return prev.kind == TokenKind.NEWLINE ||
            prev.kind == TokenKind.SEMI ||
            prev.kind == TokenKind.LBRACE ||
            prev.kind == TokenKind.RBRACE
    }

    private fun findBlocks(codeTokens: List<Token>): List<DslBlock> {
        data class OpenFrame(
            val name: String?,
            val depth: Int,
            val parentName: String?,
            val headerIdx: Int,
            val lbraceIdx: Int,
            val lbraceOffset: Int,
        )

        val blocks = mutableListOf<DslBlock>()
        val stack = ArrayDeque<OpenFrame>()
        for (i in codeTokens.indices) {
            val tok = codeTokens[i]
            if (tok.kind == TokenKind.LBRACE) {
                // Identify simple named block header: `<IDENT> {` at statement boundary (skipping optional newline before `{`)
                var prevIdx = i - 1
                while (prevIdx >= 0 && codeTokens[prevIdx].kind == TokenKind.NEWLINE) prevIdx--
                val headerIdx = if (
                    prevIdx >= 0 &&
                    codeTokens[prevIdx].kind == TokenKind.IDENT &&
                    isStatementBoundary(codeTokens, prevIdx)
                ) {
                    prevIdx
                } else {
                    -1
                }
                val name = if (headerIdx >= 0) codeTokens[headerIdx].text else null
                val parent = stack.lastOrNull()
                stack.addLast(
                    OpenFrame(
                        name = name,
                        depth = stack.size,
                        parentName = parent?.name,
                        headerIdx = headerIdx,
                        lbraceIdx = i,
                        lbraceOffset = tok.start,
                    )
                )
            } else if (tok.kind == TokenKind.RBRACE && stack.isNotEmpty()) {
                val frame = stack.removeLast()
                if (frame.name != null) {
                    blocks.add(
                        DslBlock(
                            name = frame.name,
                            depth = frame.depth,
                            parentName = frame.parentName,
                            headerTokenIndex = frame.headerIdx,
                            lbraceTokenIndex = frame.lbraceIdx,
                            rbraceTokenIndex = i,
                            lbraceCharOffset = frame.lbraceOffset,
                            rbraceCharOffset = tok.start,
                        )
                    )
                }
            }
        }
        return blocks.sortedBy { it.lbraceCharOffset }
    }

    /**
     * Finds `id(...) version ...` plugin declarations strictly inside allowed `plugins { ... }`
     * blocks at direct block depth and statement start.
     */
    fun findPluginDeclarations(
        parsed: ParsedScript,
        allowPluginManagementPlugins: Boolean,
    ): List<PluginDeclaration> {
        val code = parsed.codeTokens
        val pluginBlocks = parsed.blocks.filter { b ->
            b.name == "plugins" && (
                (b.depth == 0 && b.parentName == null) ||
                    (allowPluginManagementPlugins && b.depth == 1 && b.parentName == "pluginManagement")
                )
        }
        val out = mutableListOf<PluginDeclaration>()
        for (block in pluginBlocks) {
            var nestedDepth = 0
            var i = block.lbraceTokenIndex + 1
            val end = block.rbraceTokenIndex
            while (i < end) {
                val tok = code[i]
                if (tok.kind == TokenKind.LBRACE) {
                    nestedDepth++
                    i++
                    continue
                }
                if (tok.kind == TokenKind.RBRACE) {
                    nestedDepth--
                    i++
                    continue
                }
                if (nestedDepth != 0) {
                    i++
                    continue
                }
                if (tok.kind == TokenKind.IDENT && tok.text == "id" && isStatementBoundary(code, i)) {
                    var j = i + 1
                    val idHasParens = j < end && code[j].kind == TokenKind.LPAREN
                    if (idHasParens) j++
                    if (j >= end || code[j].kind != TokenKind.STRING || code[j].isTripleString) {
                        i++
                        continue
                    }
                    val idTok = code[j]
                    val pluginId = idTok.stringContent ?: ""
                    j++
                    if (idHasParens) {
                        if (j >= end || code[j].kind != TokenKind.RPAREN) {
                            i++
                            continue
                        }
                        j++
                    }
                    var endOffset = code[j - 1].end
                    var version: String? = null
                    var versionTok: Token? = null

                    // Optional `.version(...)` or `version ...` on the same statement (allow newline only before `.`)
                    var k = j
                    var peek = k
                    while (peek < end && code[peek].kind == TokenKind.NEWLINE) peek++
                    if (peek < end && code[peek].kind == TokenKind.DOT) {
                        k = peek + 1
                        while (k < end && code[k].kind == TokenKind.NEWLINE) k++
                    }
                    if (k < end && code[k].kind == TokenKind.IDENT && code[k].text == "version") {
                        k++
                        val verHasParens = k < end && code[k].kind == TokenKind.LPAREN
                        if (verHasParens) k++
                        if (k < end && code[k].kind == TokenKind.STRING && !code[k].isTripleString) {
                            versionTok = code[k]
                            version = versionTok.stringContent
                            k++
                            if (verHasParens) {
                                if (k < end && code[k].kind == TokenKind.RPAREN) {
                                    endOffset = code[k].end
                                    k++
                                } else {
                                    versionTok = null
                                    version = null
                                }
                            } else {
                                endOffset = versionTok.end
                            }
                        }
                    }

                    out.add(
                        PluginDeclaration(
                            pluginId = pluginId,
                            idToken = idTok,
                            version = version,
                            versionToken = versionTok,
                            startOffset = tok.start,
                            endOffset = endOffset,
                            line = tok.line,
                            block = block,
                        )
                    )
                    i = if (versionTok != null) k else j
                    continue
                }
                i++
            }
        }
        return out
    }

    /**
     * Finds dependency statements inside real project `dependencies { ... }` blocks (top-level or
     * directly inside `allprojects` / `subprojects`, explicitly excluding `buildscript`).
     */
    fun findDependencyStatements(
        parsed: ParsedScript,
        configurations: Set<String>,
    ): List<DependencyStatement> {
        val code = parsed.codeTokens
        val depBlocks = parsed.blocks.filter { b ->
            b.name == "dependencies" && (
                (b.depth == 0 && b.parentName == null) ||
                    (b.depth == 1 && b.parentName in setOf("allprojects", "subprojects"))
                )
        }
        val out = mutableListOf<DependencyStatement>()
        for (block in depBlocks) {
            var i = block.lbraceTokenIndex + 1
            val end = block.rbraceTokenIndex
            while (i < end) {
                val tok = code[i]
                if (tok.kind == TokenKind.IDENT && tok.text in configurations && isStatementBoundary(code, i)) {
                    // Collect tokens of this dependency statement up to top-level newline/semi/rbrace,
                    // tracking paren/bracket balance and skipping any trailing configuration closure `{ exclude ... }`.
                    val startIdx = i
                    var j = i + 1
                    var parenDepth = 0
                    var bracketDepth = 0
                    val strings = mutableListOf<Token>()
                    while (j < end) {
                        val t = code[j]
                        if (parenDepth == 0 && bracketDepth == 0) {
                            if (t.kind == TokenKind.NEWLINE || t.kind == TokenKind.SEMI || t.kind == TokenKind.RBRACE) {
                                break
                            }
                            if (t.kind == TokenKind.LBRACE) {
                                // Skip trailing configuration closure (e.g. `{ exclude group: ... }`)
                                var cd = 1
                                j++
                                while (j < end && cd > 0) {
                                    if (code[j].kind == TokenKind.LBRACE) cd++
                                    else if (code[j].kind == TokenKind.RBRACE) cd--
                                    j++
                                }
                                break
                            }
                        }
                        when (t.kind) {
                            TokenKind.LPAREN -> parenDepth++
                            TokenKind.RPAREN -> if (parenDepth > 0) parenDepth--
                            TokenKind.LBRACKET -> bracketDepth++
                            TokenKind.RBRACKET -> if (bracketDepth > 0) bracketDepth--
                            TokenKind.STRING -> if (!t.isTripleString) strings.add(t)
                            else -> {}
                        }
                        j++
                    }
                    out.add(
                        DependencyStatement(
                            configuration = tok.text,
                            startTokenIndex = startIdx,
                            endTokenIndex = j,
                            line = tok.line,
                            stringTokens = strings,
                        )
                    )
                    i = j
                    continue
                }
                i++
            }
        }
        return out
    }

    /**
     * Checks whether a `gradle.properties` key is actively referenced in non-comment tokens
     * (as an identifier, an exact property-lookup string literal like `property("key")`, or inside
     * an interpolated double-quoted string).
     */
    fun isPropertyReferenced(key: String, scripts: List<ParsedScript>): Boolean {
        if (scripts.isEmpty()) return true
        val interpRx = Regex("""\$\{[^}]*\b${Regex.escape(key)}\b[^}]*\}|\$(?:project\.)?${Regex.escape(key)}\b""")
        for (script in scripts) {
            for (tok in script.codeTokens) {
                if (tok.kind == TokenKind.IDENT && tok.text == key) return true
                if (tok.kind == TokenKind.STRING) {
                    val content = tok.stringContent ?: continue
                    if (content == key) return true
                    if ((tok.stringQuote == "\"" || tok.stringQuote == "\"\"\"") && interpRx.containsMatchIn(content)) {
                        return true
                    }
                }
            }
        }
        return false
    }

    /**
     * Finds `fabricApi.module(..., project.<propIdent>)` or `fabricApi.module(..., <propIdent>)` property identifiers inside real
     * `dependencies { ... }` blocks (ignoring comments and non-dependency code).
     */
    fun findFabricApiModulePropertyNames(parsed: ParsedScript, configurations: Set<String>): Set<String> {
        val code = parsed.codeTokens
        val out = linkedSetOf<String>()
        for (stmt in findDependencyStatements(parsed, configurations)) {
            var i = stmt.startTokenIndex
            val end = stmt.endTokenIndex
            while (i + 4 < end) {
                if (code[i].kind == TokenKind.IDENT && code[i].text == "fabricApi" &&
                    code[i + 1].kind == TokenKind.DOT &&
                    code[i + 2].kind == TokenKind.IDENT && code[i + 2].text == "module" &&
                    code[i + 3].kind == TokenKind.LPAREN
                ) {
                    var j = i + 4
                    var depth = 1
                    var commaIdx = -1
                    var closeIdx = -1
                    while (j < end && depth > 0) {
                        when (code[j].kind) {
                            TokenKind.LPAREN -> depth++
                            TokenKind.RPAREN -> {
                                depth--
                                if (depth == 0) closeIdx = j
                            }
                            TokenKind.COMMA -> if (depth == 1 && commaIdx < 0) commaIdx = j
                            else -> {}
                        }
                        j++
                    }
                    if (commaIdx > 0 && closeIdx > commaIdx) {
                        val argTokens = code.subList(commaIdx + 1, closeIdx)
                            .filter { it.kind != TokenKind.NEWLINE }
                        if (argTokens.size == 1 && argTokens[0].kind == TokenKind.IDENT) {
                            out.add(argTokens[0].text)
                        } else if (
                            argTokens.size == 3 &&
                            argTokens[0].kind == TokenKind.IDENT && argTokens[0].text == "project" &&
                            argTokens[1].kind == TokenKind.DOT &&
                            argTokens[2].kind == TokenKind.IDENT
                        ) {
                            out.add(argTokens[2].text)
                        }
                    }
                    i = j
                    continue
                }
                i++
            }
        }
        return out
    }

    data class ConfigureDataGenClientBlock(
        val startOffset: Int,
        val endOffset: Int,
        val line: Int,
        val clientOnly: Boolean,
    )

    /**
     * Finds `configureDataGeneration { ... }` blocks inside a top-level `fabricApi { ... }` block
     * that set Fabric Loom 1.9+'s `client = true|false` (or `client.set(true|false)`).
     * Reports `clientOnly = true` strictly when `client` is the sole statement in the block.
     */
    fun findFabricApiDataGenClientBlocks(parsed: ParsedScript): List<ConfigureDataGenClientBlock> {
        val code = parsed.codeTokens
        val out = mutableListOf<ConfigureDataGenClientBlock>()
        for (block in parsed.blocks) {
            if (block.name != "configureDataGeneration" || block.depth != 1 || block.parentName != "fabricApi") continue
            val inner = code.subList(block.lbraceTokenIndex + 1, block.rbraceTokenIndex)
                .filter { it.kind != TokenKind.NEWLINE && it.kind != TokenKind.SEMI }
            val hasClientProp = inner.indices.any { idx ->
                val t = inner[idx]
                if (t.kind != TokenKind.IDENT || t.text != "client") return@any false
                val eqForm = idx + 2 < inner.size && inner[idx + 1].kind == TokenKind.EQ &&
                    inner[idx + 2].kind == TokenKind.IDENT && inner[idx + 2].text in setOf("true", "false")
                val setForm = idx + 5 < inner.size && inner[idx + 1].kind == TokenKind.DOT &&
                    inner[idx + 2].kind == TokenKind.IDENT && inner[idx + 2].text == "set" &&
                    inner[idx + 3].kind == TokenKind.LPAREN &&
                    inner[idx + 4].kind == TokenKind.IDENT && inner[idx + 4].text in setOf("true", "false") &&
                    inner[idx + 5].kind == TokenKind.RPAREN
                eqForm || setForm
            }
            if (!hasClientProp) continue
            val clientOnly = (
                inner.size == 3 &&
                    inner[0].kind == TokenKind.IDENT && inner[0].text == "client" &&
                    inner[1].kind == TokenKind.EQ &&
                    inner[2].kind == TokenKind.IDENT && inner[2].text in setOf("true", "false")
                ) || (
                inner.size == 6 &&
                    inner[0].kind == TokenKind.IDENT && inner[0].text == "client" &&
                    inner[1].kind == TokenKind.DOT &&
                    inner[2].kind == TokenKind.IDENT && inner[2].text == "set" &&
                    inner[3].kind == TokenKind.LPAREN &&
                    inner[4].kind == TokenKind.IDENT && inner[4].text in setOf("true", "false") &&
                    inner[5].kind == TokenKind.RPAREN
                )
            val headerTok = code[block.headerTokenIndex]
            out.add(
                ConfigureDataGenClientBlock(
                    startOffset = headerTok.start,
                    endOffset = code[block.rbraceTokenIndex].end,
                    line = headerTok.line,
                    clientOnly = clientOnly,
                )
            )
        }
        return out
    }

    /**
     * Finds Java 21 -> targetJava token sequences strictly in non-comment, non-string code tokens.
     */
    fun findJava21Edits(parsed: ParsedScript, targetJava: Int): List<Pair<TextEdit, String>> {
        val code = parsed.codeTokens
        val out = mutableListOf<Pair<TextEdit, String>>()
        val n = code.size
        var i = 0
        while (i < n) {
            // 1. JavaVersion.VERSION_21
            if (i + 2 < n &&
                code[i].kind == TokenKind.IDENT && code[i].text == "JavaVersion" &&
                code[i + 1].kind == TokenKind.DOT &&
                code[i + 2].kind == TokenKind.IDENT && code[i + 2].text == "VERSION_21"
            ) {
                val rep = "JavaVersion.VERSION_$targetJava"
                out.add(TextEdit(code[i].start, code[i + 2].end, rep) to "JavaVersion.VERSION_21")
                i += 3
                continue
            }
            // 2. JavaLanguageVersion.of(21)
            if (i + 5 < n &&
                code[i].kind == TokenKind.IDENT && code[i].text == "JavaLanguageVersion" &&
                code[i + 1].kind == TokenKind.DOT &&
                code[i + 2].kind == TokenKind.IDENT && code[i + 2].text == "of" &&
                code[i + 3].kind == TokenKind.LPAREN &&
                code[i + 4].kind == TokenKind.NUMBER && code[i + 4].text == "21" &&
                code[i + 5].kind == TokenKind.RPAREN
            ) {
                val rep = "JavaLanguageVersion.of($targetJava)"
                out.add(TextEdit(code[i].start, code[i + 5].end, rep) to "JavaLanguageVersion.of(21)")
                i += 6
                continue
            }
            // 3. options.release = 21
            if (i + 4 < n &&
                code[i].kind == TokenKind.IDENT && code[i].text == "options" &&
                code[i + 1].kind == TokenKind.DOT &&
                code[i + 2].kind == TokenKind.IDENT && code[i + 2].text == "release" &&
                code[i + 3].kind == TokenKind.EQ &&
                code[i + 4].kind == TokenKind.NUMBER && code[i + 4].text == "21"
            ) {
                out.add(TextEdit(code[i + 4].start, code[i + 4].end, targetJava.toString()) to "options.release = 21")
                i += 5
                continue
            }
            // 4. options.release.set(21)
            if (i + 7 < n &&
                code[i].kind == TokenKind.IDENT && code[i].text == "options" &&
                code[i + 1].kind == TokenKind.DOT &&
                code[i + 2].kind == TokenKind.IDENT && code[i + 2].text == "release" &&
                code[i + 3].kind == TokenKind.DOT &&
                code[i + 4].kind == TokenKind.IDENT && code[i + 4].text == "set" &&
                code[i + 5].kind == TokenKind.LPAREN &&
                code[i + 6].kind == TokenKind.NUMBER && code[i + 6].text == "21" &&
                code[i + 7].kind == TokenKind.RPAREN
            ) {
                out.add(TextEdit(code[i + 6].start, code[i + 6].end, targetJava.toString()) to "options.release.set(21)")
                i += 8
                continue
            }
            // 5. targetJavaVersion = 21
            if (i + 2 < n &&
                code[i].kind == TokenKind.IDENT && code[i].text == "targetJavaVersion" &&
                code[i + 1].kind == TokenKind.EQ &&
                code[i + 2].kind == TokenKind.NUMBER && code[i + 2].text == "21"
            ) {
                out.add(TextEdit(code[i + 2].start, code[i + 2].end, targetJava.toString()) to "targetJavaVersion = 21")
                i += 3
                continue
            }
            i++
        }
        return out
    }
}
