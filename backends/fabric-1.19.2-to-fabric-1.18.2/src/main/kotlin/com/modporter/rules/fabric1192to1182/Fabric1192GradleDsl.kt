package com.modporter.rules.fabric1192to1182

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslTextEdit
import com.modporter.core.pipeline.GradleDslTokenKind
import com.modporter.core.pipeline.GradleStringQuoteStyle

/**
 * Backend block-scope view over the shared [GradleDslParser] Groovy/Kotlin lexer,
 * structural balance diagnostics, and non-overlapping span edit applier.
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
        val dialect = if (isKotlinDsl) GradleDslDialect.KOTLIN else GradleDslDialect.GROOVY
        val doc = GradleDslParser.parse(source, dialect)
        val lineStarts = buildLineStarts(source)
        val allTokens = doc.tokens.map { tok ->
            val kind = when (tok.kind) {
                GradleDslTokenKind.IDENTIFIER -> Kind.IDENT
                GradleDslTokenKind.NUMBER -> Kind.NUMBER
                GradleDslTokenKind.STRING -> Kind.STRING
                GradleDslTokenKind.LINE_COMMENT, GradleDslTokenKind.BLOCK_COMMENT -> Kind.COMMENT
                GradleDslTokenKind.LBRACE -> Kind.LBRACE
                GradleDslTokenKind.RBRACE -> Kind.RBRACE
                GradleDslTokenKind.LPAREN -> Kind.LPAREN
                GradleDslTokenKind.RPAREN -> Kind.RPAREN
                GradleDslTokenKind.LBRACKET -> Kind.LBRACKET
                GradleDslTokenKind.RBRACKET -> Kind.RBRACKET
                GradleDslTokenKind.DOT -> Kind.DOT
                GradleDslTokenKind.ASSIGN -> Kind.EQ
                GradleDslTokenKind.COLON -> Kind.COLON
                GradleDslTokenKind.COMMA -> Kind.COMMA
                GradleDslTokenKind.SEMICOLON -> Kind.SEMI
                GradleDslTokenKind.NEWLINE -> Kind.NEWLINE
                else -> Kind.OTHER
            }
            val quote = when (tok.quoteStyle) {
                GradleStringQuoteStyle.SINGLE -> "'"
                GradleStringQuoteStyle.DOUBLE -> "\""
                GradleStringQuoteStyle.TRIPLE_SINGLE -> "'''"
                GradleStringQuoteStyle.TRIPLE_DOUBLE -> "\"\"\""
                null -> ""
            }
            val isMultiline = tok.quoteStyle == GradleStringQuoteStyle.TRIPLE_SINGLE ||
                tok.quoteStyle == GradleStringQuoteStyle.TRIPLE_DOUBLE
            val unquoted = if (kind == Kind.STRING && quote.isNotEmpty()) {
                val delimLen = quote.length
                if (tok.text.length >= delimLen * 2 && tok.text.endsWith(quote)) {
                    tok.text.substring(delimLen, tok.text.length - delimLen)
                } else if (tok.text.length >= delimLen) {
                    tok.text.substring(delimLen)
                } else {
                    ""
                }
            } else {
                ""
            }
            Token(
                kind = kind,
                text = tok.text,
                start = tok.startOffset,
                end = tok.endOffset,
                line = lineOf(lineStarts, tok.startOffset),
                quote = quote,
                unquoted = unquoted,
                isMultilineString = isMultiline,
            )
        }
        val codeTokens = allTokens.filter { it.kind != Kind.COMMENT }
        val blocks = mutableListOf<BlockScope>()
        val tokenBlockId = IntArray(codeTokens.size) { -1 }
        var unbalanced = !doc.isBalanced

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

    fun applyEdits(source: String, edits: List<TextEdit>): String =
        GradleDslParser.applyEdits(source, edits.map { GradleDslTextEdit(it.start, it.end, it.replacement) })

    private fun buildLineStarts(source: String): IntArray {
        val starts = ArrayList<Int>(64)
        starts.add(0)
        for (idx in source.indices) {
            if (source[idx] == '\n') starts.add(idx + 1)
        }
        return starts.toIntArray()
    }

    private fun lineOf(lineStarts: IntArray, offset: Int): Int {
        val pos = lineStarts.binarySearch(offset)
        return if (pos >= 0) pos + 1 else -pos - 1
    }
}
