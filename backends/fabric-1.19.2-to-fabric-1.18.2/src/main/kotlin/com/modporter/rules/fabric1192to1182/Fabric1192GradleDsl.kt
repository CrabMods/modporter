package com.modporter.rules.fabric1192to1182

/**
 * Comment-, string-, and brace-scope-aware Gradle Groovy/Kotlin DSL lexer and block parser.
 * Guarantees build-script rewrites touch only real code tokens in their valid Gradle DSL blocks
 * and never corrupt line/block comments, single/double/triple-quoted strings, assignments,
 * or unrelated blocks such as `ext`, `repositories`, `publishing`, or `buildscript`.
 */
internal object Fabric1192GradleDsl {
    enum class Kind {
        IDENT,
        NUMBER,
        STRING,
        COMMENT,
        LBRACE,
        RBRACE,
        LPAREN,
        RPAREN,
        LBRACKET,
        RBRACKET,
        DOT,
        EQ,
        COLON,
        COMMA,
        SEMI,
        NEWLINE,
        OTHER,
    }

    data class Token(
        val kind: Kind,
        val text: String,
        val start: Int,
        val end: Int,
        val line: Int,
        val quote: String = "",
        val unquoted: String = "",
        val isMultilineString: Boolean = false,
    )

    data class BlockScope(
        val id: Int,
        val parentId: Int?,
        val depth: Int,
        val headerTokens: List<Token>,
        val lbraceTokenIdx: Int,
        val rbraceTokenIdx: Int,
        val lbraceOffset: Int,
        val rbraceOffset: Int,
    ) {
        val headerName: String?
            get() = headerTokens.singleOrNull()?.takeIf { it.kind == Kind.IDENT }?.text

        val leadingIdent: String?
            get() = headerTokens.firstOrNull()?.takeIf { it.kind == Kind.IDENT }?.text

        val headerHasAssignment: Boolean
            get() = headerTokens.any { it.kind == Kind.EQ }
    }

    data class TextEdit(
        val start: Int,
        val end: Int,
        val replacement: String,
    )

    class ParsedDsl(
        val source: String,
        val isKotlinDsl: Boolean,
        val allTokens: List<Token>,
        val codeTokens: List<Token>,
        val blocks: List<BlockScope>,
        val tokenBlockId: IntArray,
        val unbalancedBraces: Boolean,
    ) {
        private val blocksById: Map<Int, BlockScope> = blocks.associateBy { it.id }

        fun enclosingBlock(codeIdx: Int): BlockScope? {
            if (codeIdx !in tokenBlockId.indices) return null
            val bid = tokenBlockId[codeIdx]
            return if (bid >= 0) blocksById[bid] else null
        }

        fun enclosingChain(codeIdx: Int): List<BlockScope> {
            val chain = mutableListOf<BlockScope>()
            var cur = enclosingBlock(codeIdx)
            while (cur != null) {
                chain.add(cur)
                cur = cur.parentId?.let { blocksById[it] }
            }
            chain.reverse()
            return chain
        }

        fun isInsideExcludedBlock(codeIdx: Int): Boolean =
            enclosingChain(codeIdx).any { b ->
                b.headerHasAssignment || b.headerTokens.any { it.kind == Kind.IDENT && it.text in EXCLUDED_BLOCK_NAMES }
            }

        fun topLevelBlocksNamed(name: String): List<BlockScope> =
            blocks.filter { it.depth == 0 && !it.headerHasAssignment && it.headerName == name }

        fun projectDependencyBlocks(): List<BlockScope> =
            blocks.filter { b ->
                if (b.headerHasAssignment || b.headerName != "dependencies") return@filter false
                var p = b.parentId?.let { blocksById[it] }
                while (p != null) {
                    if (p.headerHasAssignment || p.headerName !in PROJECT_CONTAINER_BLOCKS) return@filter false
                    p = p.parentId?.let { blocksById[it] }
                }
                true
            }

        fun archiveTaskBlocks(): List<BlockScope> =
            blocks.filter { b ->
                if (isBlockInsideExcluded(b)) return@filter false
                isArchiveTaskHeader(b.headerTokens)
            }

        private fun isBlockInsideExcluded(b: BlockScope): Boolean {
            var p = b.parentId?.let { blocksById[it] }
            while (p != null) {
                if (p.headerHasAssignment || p.headerTokens.any { it.kind == Kind.IDENT && it.text in EXCLUDED_BLOCK_NAMES }) return true
                p = p.parentId?.let { blocksById[it] }
            }
            return false
        }

        /**
         * Returns indices in [codeTokens] that begin statements directly inside [block]
         * (i.e. immediate children of [block], not nested sub-blocks).
         */
        fun directStatementStartsIn(block: BlockScope): List<Int> {
            val starts = mutableListOf<Int>()
            var expectStart = true
            var i = block.lbraceTokenIdx + 1
            while (i < block.rbraceTokenIdx) {
                val tok = codeTokens[i]
                if (tokenBlockId[i] != block.id) {
                    if (tok.kind == Kind.RBRACE && enclosingBlock(i)?.parentId == block.id) {
                        expectStart = true
                    }
                    i++
                    continue
                }
                when (tok.kind) {
                    Kind.NEWLINE, Kind.SEMI -> expectStart = true
                    Kind.LBRACE -> {
                        val child = blocks.firstOrNull { it.lbraceTokenIdx == i }
                        if (child != null) {
                            i = child.rbraceTokenIdx
                            expectStart = true
                        }
                    }
                    else -> {
                        if (expectStart) {
                            starts.add(i)
                            expectStart = false
                        }
                    }
                }
                i++
            }
            return starts
        }

        /** Returns indices in [codeTokens] that begin top-level (depth-0) statements. */
        fun topLevelStatementStarts(): List<Int> {
            val starts = mutableListOf<Int>()
            var expectStart = true
            var i = 0
            while (i < codeTokens.size) {
                val tok = codeTokens[i]
                if (tokenBlockId[i] >= 0) {
                    i++
                    continue
                }
                when (tok.kind) {
                    Kind.NEWLINE, Kind.SEMI -> expectStart = true
                    Kind.LBRACE -> {
                        val child = blocks.firstOrNull { it.lbraceTokenIdx == i }
                        if (child != null) {
                            i = child.rbraceTokenIdx
                            expectStart = true
                        }
                    }
                    else -> {
                        if (expectStart) {
                            starts.add(i)
                            expectStart = false
                        }
                    }
                }
                i++
            }
            return starts
        }

        /** Returns the exclusive end index of the statement starting at [stmtStartIdx] within the same block. */
        fun statementEndIdx(stmtStartIdx: Int): Int {
            val ownerId = tokenBlockId[stmtStartIdx]
            var parenDepth = 0
            var bracketDepth = 0
            var i = stmtStartIdx
            while (i < codeTokens.size) {
                val tok = codeTokens[i]
                if (tokenBlockId[i] != ownerId) {
                    if (tok.kind == Kind.RBRACE && tokenBlockId[i] == ownerId) break
                    if (tok.kind == Kind.LBRACE) {
                        val child = blocks.firstOrNull { it.lbraceTokenIdx == i }
                        if (child != null) {
                            i = child.rbraceTokenIdx + 1
                            continue
                        }
                    }
                    break
                }
                when (tok.kind) {
                    Kind.LPAREN -> parenDepth++
                    Kind.RPAREN -> if (parenDepth > 0) parenDepth--
                    Kind.LBRACKET -> bracketDepth++
                    Kind.RBRACKET -> if (bracketDepth > 0) bracketDepth--
                    Kind.LBRACE -> {
                        if (parenDepth == 0 && bracketDepth == 0) return i
                        val child = blocks.firstOrNull { it.lbraceTokenIdx == i }
                        if (child != null) {
                            i = child.rbraceTokenIdx + 1
                            continue
                        }
                    }
                    Kind.NEWLINE, Kind.SEMI -> if (parenDepth == 0 && bracketDepth == 0) return i
                    Kind.RBRACE -> if (parenDepth == 0 && bracketDepth == 0) return i
                    else -> {}
                }
                i++
            }
            return i
        }
    }

    private val EXCLUDED_BLOCK_NAMES = setOf(
        "ext",
        "extra",
        "repositories",
        "publishing",
        "publications",
        "buildscript",
    )

    private val PROJECT_CONTAINER_BLOCKS = setOf(
        "allprojects",
        "subprojects",
    )

    private val ARCHIVE_TASK_DIRECT_NAMES = setOf(
        "jar",
        "sourcesJar",
        "remapJar",
        "remapSourcesJar",
        "shadowJar",
        "javadocJar",
    )

    private val ARCHIVE_TYPE_NAMES = setOf(
        "Jar",
        "Zip",
        "AbstractArchiveTask",
        "RemapJarTask",
        "RemapSourcesJarTask",
    )

    private fun isArchiveTaskHeader(header: List<Token>): Boolean {
        if (header.isEmpty()) return false
        if (header.any { it.kind == Kind.EQ }) return false
        val first = header.first()
        if (header.size == 1 && first.kind == Kind.IDENT && first.text in ARCHIVE_TASK_DIRECT_NAMES) {
            return true
        }
        // Groovy: task sourcesJar(type: Jar) { ... } or task sourcesJar(type: Jar, dependsOn: classes) { ... }
        if (first.kind == Kind.IDENT && first.text == "task") {
            val hasArchiveType = header.any { it.kind == Kind.IDENT && it.text in ARCHIVE_TYPE_NAMES }
            val hasArchiveName = header.getOrNull(1)?.let { it.kind == Kind.IDENT && it.text in ARCHIVE_TASK_DIRECT_NAMES } == true
            if (hasArchiveType || hasArchiveName) return true
        }
        // tasks.named("jar") / tasks.named<Jar>("jar") / tasks.register("sourcesJar", Jar) / tasks.withType(Jar) / tasks.jar
        if (first.kind == Kind.IDENT && first.text == "tasks") {
            val mentionsArchiveType = header.any { it.kind == Kind.IDENT && it.text in ARCHIVE_TYPE_NAMES }
            val mentionsArchiveName = header.any {
                (it.kind == Kind.IDENT && it.text in ARCHIVE_TASK_DIRECT_NAMES) ||
                    (it.kind == Kind.STRING && !it.isMultilineString && it.unquoted in ARCHIVE_TASK_DIRECT_NAMES)
            }
            if (mentionsArchiveType || mentionsArchiveName) return true
        }
        return false
    }

    fun parse(source: String, isKotlinDsl: Boolean): ParsedDsl {
        val allTokens = tokenize(source, isKotlinDsl)
        val codeTokens = allTokens.filter { it.kind != Kind.COMMENT }
        val blocks = mutableListOf<BlockScope>()
        val tokenBlockId = IntArray(codeTokens.size) { -1 }
        var unbalanced = false

        data class OpenBlock(
            val id: Int,
            val parentId: Int?,
            val depth: Int,
            val headerTokens: List<Token>,
            val lbraceTokenIdx: Int,
            val lbraceOffset: Int,
        )

        val stack = ArrayDeque<OpenBlock>()
        var nextBlockId = 0

        for (i in codeTokens.indices) {
            val tok = codeTokens[i]
            val currentBlock = stack.lastOrNull()
            when (tok.kind) {
                Kind.LBRACE -> {
                    val header = collectHeaderTokens(codeTokens, tokenBlockId, i, currentBlock?.id ?: -1)
                    val open = OpenBlock(
                        id = nextBlockId++,
                        parentId = currentBlock?.id,
                        depth = stack.size,
                        headerTokens = header,
                        lbraceTokenIdx = i,
                        lbraceOffset = tok.start,
                    )
                    tokenBlockId[i] = currentBlock?.id ?: -1
                    stack.addLast(open)
                }
                Kind.RBRACE -> {
                    if (stack.isEmpty()) {
                        unbalanced = true
                        tokenBlockId[i] = -1
                    } else {
                        val closed = stack.removeLast()
                        tokenBlockId[i] = closed.parentId ?: -1
                        blocks.add(
                            BlockScope(
                                id = closed.id,
                                parentId = closed.parentId,
                                depth = closed.depth,
                                headerTokens = closed.headerTokens,
                                lbraceTokenIdx = closed.lbraceTokenIdx,
                                rbraceTokenIdx = i,
                                lbraceOffset = closed.lbraceOffset,
                                rbraceOffset = tok.start,
                            )
                        )
                    }
                }
                else -> {
                    tokenBlockId[i] = currentBlock?.id ?: -1
                }
            }
        }
        if (stack.isNotEmpty()) unbalanced = true
        blocks.sortBy { it.lbraceTokenIdx }

        return ParsedDsl(
            source = source,
            isKotlinDsl = isKotlinDsl,
            allTokens = allTokens,
            codeTokens = codeTokens,
            blocks = blocks,
            tokenBlockId = tokenBlockId,
            unbalancedBraces = unbalanced,
        )
    }

    private fun collectHeaderTokens(
        codeTokens: List<Token>,
        tokenBlockId: IntArray,
        lbraceIdx: Int,
        ownerBlockId: Int,
    ): List<Token> {
        val rev = mutableListOf<Token>()
        var j = lbraceIdx - 1
        var parenDepth = 0
        var bracketDepth = 0
        while (j >= 0) {
            if (tokenBlockId[j] != ownerBlockId) break
            val t = codeTokens[j]
            when (t.kind) {
                Kind.RPAREN -> {
                    parenDepth++
                    rev.add(t)
                }
                Kind.LPAREN -> {
                    if (parenDepth > 0) {
                        parenDepth--
                        rev.add(t)
                    } else break
                }
                Kind.RBRACKET -> {
                    bracketDepth++
                    rev.add(t)
                }
                Kind.LBRACKET -> {
                    if (bracketDepth > 0) {
                        bracketDepth--
                        rev.add(t)
                    } else break
                }
                Kind.NEWLINE, Kind.SEMI, Kind.LBRACE, Kind.RBRACE -> {
                    if (parenDepth == 0 && bracketDepth == 0) break
                    rev.add(t)
                }
                else -> rev.add(t)
            }
            j--
        }
        rev.reverse()
        return rev
    }

    fun applyEdits(source: String, edits: List<TextEdit>): String {
        if (edits.isEmpty()) return source
        val sorted = edits.sortedWith(compareByDescending<TextEdit> { it.start }.thenByDescending { it.end })
        // Fail loudly on overlapping edits so two rules can never silently corrupt each other
        for (idx in 0 until sorted.size - 1) {
            val later = sorted[idx]
            val earlier = sorted[idx + 1]
            require(earlier.end <= later.start) {
                "Overlapping Gradle DSL edits detected: [${earlier.start}, ${earlier.end}) overlaps [${later.start}, ${later.end})"
            }
        }
        val sb = StringBuilder(source)
        for (e in sorted) {
            sb.replace(e.start, e.end, e.replacement)
        }
        return sb.toString()
    }

    fun tokenize(src: String, isKotlinDsl: Boolean): List<Token> {
        val out = mutableListOf<Token>()
        val n = src.length
        var i = 0
        var line = 1

        fun countNewlines(from: Int, to: Int): Int {
            var count = 0
            for (k in from until to) if (src[k] == '\n') count++
            return count
        }

        while (i < n) {
            val c = src[i]
            // Spaces / tabs
            if (c == ' ' || c == '\t' || c == '\u000C') {
                i++
                continue
            }
            // Newlines
            if (c == '\r' || c == '\n') {
                val start = i
                val startLine = line
                if (c == '\r' && i + 1 < n && src[i + 1] == '\n') i += 2 else i++
                line++
                out.add(Token(Kind.NEWLINE, src.substring(start, i), start, i, startLine))
                continue
            }
            // Line comment //
            if (c == '/' && i + 1 < n && src[i + 1] == '/') {
                val start = i
                val startLine = line
                i += 2
                while (i < n && src[i] != '\n' && src[i] != '\r') i++
                out.add(Token(Kind.COMMENT, src.substring(start, i), start, i, startLine))
                continue
            }
            // Block comment /* ... */ (nested in Kotlin DSL)
            if (c == '/' && i + 1 < n && src[i + 1] == '*') {
                val start = i
                val startLine = line
                i += 2
                var depth = 1
                while (i < n && depth > 0) {
                    if (isKotlinDsl && src[i] == '/' && i + 1 < n && src[i + 1] == '*') {
                        depth++
                        i += 2
                    } else if (src[i] == '*' && i + 1 < n && src[i + 1] == '/') {
                        depth--
                        i += 2
                    } else {
                        if (src[i] == '\n') line++
                        i++
                    }
                }
                out.add(Token(Kind.COMMENT, src.substring(start, i), start, i, startLine))
                continue
            }
            // Triple double-quoted string """..."""
            if (c == '"' && i + 2 < n && src[i + 1] == '"' && src[i + 2] == '"') {
                val start = i
                val startLine = line
                i += 3
                while (i < n) {
                    if (!isKotlinDsl && src[i] == '\\' && i + 1 < n) {
                        if (src[i + 1] == '\n') line++
                        i += 2
                    } else if (src[i] == '$' && i + 1 < n && src[i + 1] == '{') {
                        val next = skipInterpolationBrace(src, i + 2, isKotlinDsl)
                        line += countNewlines(i + 2, next)
                        i = next
                    } else if (src[i] == '"' && i + 2 < n && src[i + 1] == '"' && src[i + 2] == '"') {
                        if (isKotlinDsl) {
                            while (i + 3 < n && src[i + 3] == '"') i++
                        }
                        i += 3
                        break
                    } else {
                        if (src[i] == '\n') line++
                        i++
                    }
                }
                val raw = src.substring(start, i)
                val inner = if (raw.length >= 6 && raw.endsWith("\"\"\"")) raw.substring(3, raw.length - 3) else raw.substring(3)
                out.add(Token(Kind.STRING, raw, start, i, startLine, quote = "\"\"\"", unquoted = inner, isMultilineString = true))
                continue
            }
            // Triple single-quoted string '''...''' (Groovy)
            if (!isKotlinDsl && c == '\'' && i + 2 < n && src[i + 1] == '\'' && src[i + 2] == '\'') {
                val start = i
                val startLine = line
                i += 3
                while (i < n) {
                    if (src[i] == '\\' && i + 1 < n) {
                        if (src[i + 1] == '\n') line++
                        i += 2
                    } else if (src[i] == '\'' && i + 2 < n && src[i + 1] == '\'' && src[i + 2] == '\'') {
                        i += 3
                        break
                    } else {
                        if (src[i] == '\n') line++
                        i++
                    }
                }
                val raw = src.substring(start, i)
                val inner = if (raw.length >= 6 && raw.endsWith("'''")) raw.substring(3, raw.length - 3) else raw.substring(3)
                out.add(Token(Kind.STRING, raw, start, i, startLine, quote = "'''", unquoted = inner, isMultilineString = true))
                continue
            }
            // Double-quoted string "..."
            if (c == '"') {
                val start = i
                val startLine = line
                i++
                while (i < n) {
                    val ch = src[i]
                    if (ch == '\\' && i + 1 < n) {
                        if (src[i + 1] == '\n') line++
                        i += 2
                    } else if (ch == '$' && i + 1 < n && src[i + 1] == '{') {
                        val next = skipInterpolationBrace(src, i + 2, isKotlinDsl)
                        line += countNewlines(i + 2, next)
                        i = next
                    } else if (ch == '"') {
                        i++
                        break
                    } else if (ch == '\n' || ch == '\r') {
                        break
                    } else {
                        i++
                    }
                }
                val raw = src.substring(start, i)
                val inner = if (raw.length >= 2 && raw.endsWith("\"")) raw.substring(1, raw.length - 1) else raw.substring(1)
                out.add(Token(Kind.STRING, raw, start, i, startLine, quote = "\"", unquoted = inner, isMultilineString = false))
                continue
            }
            // Single-quoted string '...'
            if (c == '\'') {
                val start = i
                val startLine = line
                i++
                while (i < n) {
                    val ch = src[i]
                    if (ch == '\\' && i + 1 < n) {
                        if (src[i + 1] == '\n') line++
                        i += 2
                    } else if (ch == '\'') {
                        i++
                        break
                    } else if (ch == '\n' || ch == '\r') {
                        break
                    } else {
                        i++
                    }
                }
                val raw = src.substring(start, i)
                val inner = if (raw.length >= 2 && raw.endsWith("'")) raw.substring(1, raw.length - 1) else raw.substring(1)
                out.add(Token(Kind.STRING, raw, start, i, startLine, quote = "'", unquoted = inner, isMultilineString = false))
                continue
            }
            // Identifier
            if (c.isLetter() || c == '_' || c == '$') {
                val start = i
                i++
                while (i < n && (src[i].isLetterOrDigit() || src[i] == '_' || src[i] == '$')) i++
                out.add(Token(Kind.IDENT, src.substring(start, i), start, i, line))
                continue
            }
            // Number
            if (c.isDigit()) {
                val start = i
                i++
                while (i < n && (src[i].isDigit() || src[i] == '_')) i++
                out.add(Token(Kind.NUMBER, src.substring(start, i), start, i, line))
                continue
            }
            // Single-char punctuation
            val kind = when (c) {
                '{' -> Kind.LBRACE
                '}' -> Kind.RBRACE
                '(' -> Kind.LPAREN
                ')' -> Kind.RPAREN
                '[' -> Kind.LBRACKET
                ']' -> Kind.RBRACKET
                '.' -> Kind.DOT
                '=' -> Kind.EQ
                ':' -> Kind.COLON
                ',' -> Kind.COMMA
                ';' -> Kind.SEMI
                else -> Kind.OTHER
            }
            out.add(Token(kind, c.toString(), i, i + 1, line))
            i++
        }
        return out
    }

    /** Skips from right after `${` until the matching `}`, handling nested quotes, comments, and braces. */
    private fun skipInterpolationBrace(src: String, startPos: Int, isKotlinDsl: Boolean): Int {
        val n = src.length
        var i = startPos
        var depth = 1
        while (i < n && depth > 0) {
            val ch = src[i]
            when {
                ch == '/' && i + 1 < n && src[i + 1] == '/' -> {
                    i += 2
                    while (i < n && src[i] != '\n' && src[i] != '\r') i++
                }
                ch == '/' && i + 1 < n && src[i + 1] == '*' -> {
                    i += 2
                    var cDepth = 1
                    while (i < n && cDepth > 0) {
                        if (isKotlinDsl && src[i] == '/' && i + 1 < n && src[i + 1] == '*') {
                            cDepth++; i += 2
                        } else if (src[i] == '*' && i + 1 < n && src[i + 1] == '/') {
                            cDepth--; i += 2
                        } else i++
                    }
                }
                ch == '\'' -> {
                    i++
                    while (i < n) {
                        if (src[i] == '\\' && i + 1 < n) i += 2
                        else if (src[i] == '\'') { i++; break }
                        else i++
                    }
                }
                ch == '"' -> {
                    i++
                    while (i < n) {
                        if (src[i] == '\\' && i + 1 < n) i += 2
                        else if (src[i] == '$' && i + 1 < n && src[i + 1] == '{') {
                            i = skipInterpolationBrace(src, i + 2, isKotlinDsl)
                        } else if (src[i] == '"') { i++; break }
                        else i++
                    }
                }
                ch == '{' -> { depth++; i++ }
                ch == '}' -> { depth--; i++ }
                else -> i++
            }
        }
        return i
    }
}
