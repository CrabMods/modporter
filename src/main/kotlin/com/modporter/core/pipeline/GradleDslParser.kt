package com.modporter.core.pipeline

/**
 * Pure, policy-free Gradle Groovy & Kotlin DSL lexer and brace-depth block-scope parser.
 *
 * This module performs lexical scanning, block-tree extraction, statement splitting, qualified-name
 * indexing, and span-safe text edit application ONLY. All version, loader, repository, and plugin
 * migration policies belong strictly inside individual single-hop backends.
 */

enum class GradleDslDialect {
    GROOVY,
    KOTLIN;

    companion object {
        fun fromFileName(fileName: String): GradleDslDialect =
            if (fileName.endsWith(".kts", ignoreCase = true)) KOTLIN else GROOVY
    }
}

enum class GradleDslTokenKind {
    IDENTIFIER,
    NUMBER,
    STRING,
    LBRACE,
    RBRACE,
    LPAREN,
    RPAREN,
    LBRACKET,
    RBRACKET,
    DOT,
    SAFE_DOT,
    COMMA,
    COLON,
    SEMICOLON,
    NEWLINE,
    ARROW,
    ASSIGN,
    COMPOUND_ASSIGN,
    OPERATOR,
    LINE_COMMENT,
    BLOCK_COMMENT,
    UNKNOWN
}

enum class GradleStringQuoteStyle {
    SINGLE,
    DOUBLE,
    TRIPLE_SINGLE,
    TRIPLE_DOUBLE,
    SLASHY,
    DOLLAR_SLASHY
}

data class GradleDslSpan(
    val startOffset: Int,
    val endOffset: Int
) {
    init {
        require(startOffset >= 0 && endOffset >= startOffset) {
            "Invalid GradleDslSpan [$startOffset, $endOffset)"
        }
    }

    val length: Int get() = endOffset - startOffset

    fun slice(source: String): String = source.substring(startOffset, endOffset)
}

data class GradleDslToken(
    val kind: GradleDslTokenKind,
    val startOffset: Int,
    val endOffset: Int,
    val text: String,
    val quoteStyle: GradleStringQuoteStyle? = null,
    val interpolations: List<GradleDslSpan> = emptyList()
) {
    val span: GradleDslSpan get() = GradleDslSpan(startOffset, endOffset)
    val isTrivia: Boolean
        get() = kind == GradleDslTokenKind.LINE_COMMENT || kind == GradleDslTokenKind.BLOCK_COMMENT
    val hasInterpolation: Boolean get() = interpolations.isNotEmpty()

    /**
     * Returns the unquoted literal value when this token is a non-interpolated [GradleDslTokenKind.STRING].
     * Returns `null` for non-strings or strings containing GString / Kotlin template interpolation so
     * callers never guess interpolated runtime values.
     */
    fun unquotedLiteralOrNull(): String? = unquotedLiteralOrNull(GradleDslDialect.KOTLIN)

    fun unquotedLiteralOrNull(dialect: GradleDslDialect): String? {
        if (kind != GradleDslTokenKind.STRING || hasInterpolation) return null
        val style = quoteStyle ?: return null
        val delimLen = when (style) {
            GradleStringQuoteStyle.SINGLE, GradleStringQuoteStyle.DOUBLE -> 1
            GradleStringQuoteStyle.TRIPLE_SINGLE, GradleStringQuoteStyle.TRIPLE_DOUBLE -> 3
            // Pattern text is opaque. Never interpret its escapes as plugin IDs or versions.
            GradleStringQuoteStyle.SLASHY, GradleStringQuoteStyle.DOLLAR_SLASHY -> return null
        }
        if (text.length < delimLen * 2) return null
        val inner = text.substring(delimLen, text.length - delimLen)
        if (dialect == GradleDslDialect.KOTLIN && style == GradleStringQuoteStyle.TRIPLE_DOUBLE) {
            return inner
        }
        return unescapeStandardString(inner)
    }

    private fun unescapeStandardString(raw: String): String? {
        if ('\\' !in raw) return raw
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\' && i + 1 < raw.length) {
                when (raw[i + 1]) {
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'b' -> { sb.append('\b'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    '\'' -> { sb.append('\''); i += 2 }
                    '"' -> { sb.append('"'); i += 2 }
                    '$' -> { sb.append('$'); i += 2 }
                    'u' -> {
                        if (i + 6 <= raw.length) {
                            val hex = raw.substring(i + 2, i + 6).toIntOrNull(16)
                            if (hex != null) {
                                sb.append(hex.toChar())
                                i += 6
                            } else return null
                        } else return null
                    }
                    else -> return null
                }
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }
}

enum class GradleDslDiagnosticKind {
    UNTERMINATED_COMMENT,
    UNTERMINATED_STRING,
    UNTERMINATED_INTERPOLATION,
    UNMATCHED_CLOSING_BRACE,
    UNCLOSED_BLOCK,
    UNTERMINATED_IDENTIFIER,
    UNMATCHED_CLOSING_DELIMITER,
    MISMATCHED_DELIMITER,
    UNCLOSED_DELIMITER,
    NESTING_LIMIT
}

data class GradleDslDiagnostic(
    val kind: GradleDslDiagnosticKind,
    val offset: Int,
    val message: String
)

enum class GradleDslStatementKind {
    BLOCK,
    CALL_WITH_BLOCK,
    ASSIGNMENT,
    VARIABLE_DECLARATION,
    CALL,
    EXPRESSION
}

data class GradleDslMapEntry(
    val key: String,
    val keySpan: GradleDslSpan,
    val valueSpan: GradleDslSpan,
    val valueRawText: String,
    val valueLiteralOrNull: String?
)

data class GradleDslQualifiedName(
    val name: String,
    val startOffset: Int,
    val endOffset: Int,
    val ownerChain: List<String>
) {
    val span: GradleDslSpan get() = GradleDslSpan(startOffset, endOffset)
}

data class GradleDslBlock(
    val name: String,
    val qualifiedHeader: String,
    val ownerChain: List<String>,
    val depth: Int,
    val headerStartOffset: Int,
    val openBraceOffset: Int,
    val closeBraceOffset: Int,
    val startOffset: Int,
    val endOffset: Int,
    val bodyStartOffset: Int,
    val bodyEndOffset: Int,
    val rawText: String,
    val bodyText: String,
    val closureParameters: List<String>,
    val statements: List<GradleDslStatement>,
    val childBlocks: List<GradleDslBlock>
) {
    val span: GradleDslSpan get() = GradleDslSpan(startOffset, endOffset)
    val bodySpan: GradleDslSpan get() = GradleDslSpan(bodyStartOffset, bodyEndOffset)
}

data class GradleDslStatement(
    val startOffset: Int,
    val endOffset: Int,
    val ownerChain: List<String>,
    val depth: Int,
    val statementKind: GradleDslStatementKind,
    val rawText: String,
    val tokens: List<GradleDslToken>,
    val headName: String? = null,
    val assignmentTarget: String? = null,
    val assignmentTargetSpan: GradleDslSpan? = null,
    val assignmentValueSpan: GradleDslSpan? = null,
    val callTarget: String? = null,
    val callArgumentsSpan: GradleDslSpan? = null,
    val mapEntries: List<GradleDslMapEntry> = emptyList(),
    val qualifiedNames: List<GradleDslQualifiedName> = emptyList(),
    val trailingBlock: GradleDslBlock? = null
) {
    val span: GradleDslSpan get() = GradleDslSpan(startOffset, endOffset)

    /**
     * Pure syntactic lookup for a named clause value inside this statement, covering:
     * - map/named arguments (`key: value` / `key = value`),
     * - Groovy infix command clauses (`keyword value` or `keyword(value)`),
     * - Kotlin/Groovy chained method clauses (`.keyword(value)`).
     * Never matches inside comments or string literals.
     */
    fun clauseValueSpan(keyword: String): GradleDslSpan? {
        val named = mapEntries.filter { it.key == keyword }
        require(named.size <= 1) { "Duplicate '$keyword' at $startOffset" }
        var found = named.singleOrNull()?.valueSpan
        var depth = 0
        for ((i, tok) in tokens.withIndex()) {
            when (tok.kind) {
                GradleDslTokenKind.LPAREN, GradleDslTokenKind.LBRACKET, GradleDslTokenKind.LBRACE -> depth++
                GradleDslTokenKind.RPAREN, GradleDslTokenKind.RBRACKET, GradleDslTokenKind.RBRACE -> depth--
                GradleDslTokenKind.IDENTIFIER -> {
                    if (depth != 0 || i == 0 || tok.text != keyword) continue
                    val first = tokens.getOrNull(i + 1) ?: continue
                    val value = when (first.kind) {
                        GradleDslTokenKind.LPAREN -> {
                            val close = closingIndex(i + 1)
                            require(close > i + 2) { "Empty '$keyword' at ${tok.startOffset}" }
                            GradleDslSpan(tokens[i + 2].startOffset, tokens[close - 1].endOffset)
                        }
                        GradleDslTokenKind.STRING, GradleDslTokenKind.NUMBER -> first.span
                        GradleDslTokenKind.IDENTIFIER -> {
                            // Keep a whole provider/catalog expression, including chained calls and subscripts.
                            var end = i + 1
                            while (end + 1 < tokens.size) {
                                when (tokens[end + 1].kind) {
                                    GradleDslTokenKind.LPAREN, GradleDslTokenKind.LBRACKET -> end = closingIndex(end + 1)
                                    GradleDslTokenKind.DOT, GradleDslTokenKind.SAFE_DOT -> {
                                        val member = tokens.getOrNull(end + 2) ?: break
                                        if (member.kind != GradleDslTokenKind.IDENTIFIER || member.text == "apply") break
                                        end += 2
                                    }
                                    else -> break
                                }
                            }
                            GradleDslSpan(first.startOffset, tokens[end].endOffset)
                        }
                        else -> continue
                    }
                    require(found == null) { "Duplicate '$keyword' at ${tok.startOffset}" }
                    found = value
                }
                else -> Unit
            }
        }
        return found
    }

    private fun closingIndex(open: Int): Int {
        var depth = 0
        for (i in open until tokens.size) {
            when (tokens[i].kind) {
                GradleDslTokenKind.LPAREN, GradleDslTokenKind.LBRACKET -> depth++
                GradleDslTokenKind.RPAREN, GradleDslTokenKind.RBRACKET -> if (--depth == 0) return i
                else -> Unit
            }
        }
        throw IllegalArgumentException("Unclosed clause at ${tokens[open].startOffset}")
    }

    /** Returns true if [clauseValueSpan] finds [keyword] (and optionally matches trimmed [expectedRawValue]). */
    fun hasClause(source: String, keyword: String, expectedRawValue: String? = null): Boolean {
        val valueSpan = clauseValueSpan(keyword) ?: return false
        return expectedRawValue == null || valueSpan.slice(source).trim() == expectedRawValue
    }
}

data class GradleDslTextEdit(
    val startOffset: Int,
    val endOffset: Int,
    val replacement: String
) {
    init {
        require(startOffset >= 0 && endOffset >= startOffset) {
            "Invalid GradleDslTextEdit span [$startOffset, $endOffset)"
        }
    }
}

data class GradleDslDocument(
    val source: String,
    val dialect: GradleDslDialect,
    val tokens: List<GradleDslToken>,
    val topLevelStatements: List<GradleDslStatement>,
    val topLevelBlocks: List<GradleDslBlock>,
    val allBlocks: List<GradleDslBlock>,
    val allStatements: List<GradleDslStatement>,
    val allQualifiedNames: List<GradleDslQualifiedName>,
    val diagnostics: List<GradleDslDiagnostic>
) {
    val isBalanced: Boolean get() = diagnostics.isEmpty()

    fun requireBalanced(): GradleDslDocument {
        require(isBalanced) {
            "Gradle DSL script has lexical/structural errors: " +
                diagnostics.joinToString("; ") { "${it.kind}@${it.offset}: ${it.message}" }
        }
        return this
    }

    /** Returns every block matching an exact [ownerChain] (e.g. `listOf("buildscript", "repositories")`). */
    fun blocks(ownerChain: List<String>): List<GradleDslBlock> =
        allBlocks.filter { it.ownerChain == ownerChain }

    /** Returns every block matching an exact vararg [ownerChain]. */
    fun blocks(vararg ownerChain: String): List<GradleDslBlock> = blocks(ownerChain.toList())

    /** Returns direct statements owned by the exact [ownerChain] (empty list for top-level statements). */
    fun statementsIn(ownerChain: List<String>): List<GradleDslStatement> =
        allStatements.filter { it.ownerChain == ownerChain }

    /** Returns direct statements owned by the exact vararg [ownerChain]. */
    fun statementsIn(vararg ownerChain: String): List<GradleDslStatement> = statementsIn(ownerChain.toList())

    /** Returns all assignment statements matching an optional exact [ownerChain] and [target]. */
    fun assignments(ownerChain: List<String>? = null, target: String? = null): List<GradleDslStatement> =
        allStatements.filter { stmt ->
            stmt.statementKind == GradleDslStatementKind.ASSIGNMENT &&
                (ownerChain == null || stmt.ownerChain == ownerChain) &&
                (target == null || stmt.assignmentTarget == target)
        }

    /** Returns all call statements (with or without trailing block) matching an optional exact [ownerChain] and [target]. */
    fun calls(ownerChain: List<String>? = null, target: String? = null): List<GradleDslStatement> =
        allStatements.filter { stmt ->
            (stmt.statementKind == GradleDslStatementKind.CALL ||
                stmt.statementKind == GradleDslStatementKind.CALL_WITH_BLOCK) &&
                (ownerChain == null || stmt.ownerChain == ownerChain) &&
                (target == null || stmt.callTarget == target)
        }

    /** Returns all qualified identifier references matching an optional exact [ownerChain] and [name]. */
    fun qualifiedNames(ownerChain: List<String>? = null, name: String? = null): List<GradleDslQualifiedName> =
        allQualifiedNames.filter { ref ->
            (ownerChain == null || ref.ownerChain == ownerChain) &&
                (name == null || ref.name == name)
        }
}

object GradleDslParser {

    private val DECLARATION_KEYWORDS = setOf("def", "val", "var", "final", "const")
    private val CONTROL_KEYWORDS = setOf("if", "else", "for", "while", "switch", "when", "try", "catch", "finally", "return", "throw")
    private val CONTINUATION_TRAILING_KINDS = setOf(
        GradleDslTokenKind.COMMA,
        GradleDslTokenKind.DOT,
        GradleDslTokenKind.SAFE_DOT,
        GradleDslTokenKind.ASSIGN,
        GradleDslTokenKind.COMPOUND_ASSIGN,
        GradleDslTokenKind.COLON,
        GradleDslTokenKind.ARROW,
        GradleDslTokenKind.OPERATOR
    )

    /** Tokenizes Groovy or Kotlin Gradle DSL source with exact character offsets and interpolation spans. */
    fun lex(
        source: String,
        dialect: GradleDslDialect = GradleDslDialect.GROOVY
    ): Pair<List<GradleDslToken>, List<GradleDslDiagnostic>> {
        val diagnostics = mutableListOf<GradleDslDiagnostic>()
        val (tokens, _) = scanCode(source, dialect, 0, 0, diagnostics)
        return tokens to diagnostics
    }

    // Templates use the same lexical rules as the outer script. Their tokens stay private
    // so that e.g. a closure inside a GString can never become a script-level block.
    private fun scanCode(
        source: String,
        dialect: GradleDslDialect,
        startOffset: Int,
        templateDepth: Int,
        diagnostics: MutableList<GradleDslDiagnostic>
    ): Pair<List<GradleDslToken>, Int> {
        val tokens = mutableListOf<GradleDslToken>()
        var i = startOffset
        val n = source.length
        val delimiters = ArrayDeque<Int>()

        while (i < n) {
            val ch = source[i]
            if (ch == '}' && templateDepth > 0 && delimiters.isEmpty()) return tokens to i + 1
            if (ch in "([{") {
                if (delimiters.size >= 256) {
                    diagnostics += GradleDslDiagnostic(GradleDslDiagnosticKind.NESTING_LIMIT, i, "Delimiter nesting exceeds 256")
                    return tokens to n
                }
                delimiters.addLast(i)
            } else if (ch in ")]}") {
                val open = delimiters.removeLastOrNull()
                if (open == null) {
                    val kind = if (ch == '}') GradleDslDiagnosticKind.UNMATCHED_CLOSING_BRACE
                        else GradleDslDiagnosticKind.UNMATCHED_CLOSING_DELIMITER
                    diagnostics += GradleDslDiagnostic(kind, i, "Unexpected closing '$ch'")
                } else if ("([{".indexOf(source[open]) != ")]}".indexOf(ch)) {
                    diagnostics += GradleDslDiagnostic(GradleDslDiagnosticKind.MISMATCHED_DELIMITER, i,
                        "'$ch' does not close '${source[open]}' at $open")
                }
            }
            when {
                ch == ' ' || ch == '\t' || ch == '\u000C' -> i++
                ch == '\r' -> {
                    val start = i
                    i += if (i + 1 < n && source[i + 1] == '\n') 2 else 1
                    tokens += GradleDslToken(GradleDslTokenKind.NEWLINE, start, i, source.substring(start, i))
                }
                ch == '\n' -> {
                    tokens += GradleDslToken(GradleDslTokenKind.NEWLINE, i, i + 1, "\n")
                    i++
                }
                ch == '/' && i + 1 < n && source[i + 1] == '/' -> {
                    val start = i
                    i += 2
                    while (i < n && source[i] != '\n' && source[i] != '\r') i++
                    tokens += GradleDslToken(GradleDslTokenKind.LINE_COMMENT, start, i, source.substring(start, i))
                }
                ch == '/' && i + 1 < n && source[i + 1] == '*' -> {
                    val start = i
                    i = scanBlockComment(source, i, dialect, diagnostics)
                    tokens += GradleDslToken(GradleDslTokenKind.BLOCK_COMMENT, start, i, source.substring(start, i))
                }
                ch == '\'' || ch == '"' || (dialect == GradleDslDialect.GROOVY &&
                    (source.startsWith("$/", i) || (ch == '/' && canStartSlashy(tokens)))) -> {
                    val (tok, nextPos) = scanStringLiteral(source, i, dialect, diagnostics, templateDepth)
                    tokens += tok
                    i = nextPos
                }
                ch == '{' -> { tokens += GradleDslToken(GradleDslTokenKind.LBRACE, i, i + 1, "{"); i++ }
                ch == '}' -> { tokens += GradleDslToken(GradleDslTokenKind.RBRACE, i, i + 1, "}"); i++ }
                ch == '(' -> { tokens += GradleDslToken(GradleDslTokenKind.LPAREN, i, i + 1, "("); i++ }
                ch == ')' -> { tokens += GradleDslToken(GradleDslTokenKind.RPAREN, i, i + 1, ")"); i++ }
                ch == '[' -> { tokens += GradleDslToken(GradleDslTokenKind.LBRACKET, i, i + 1, "["); i++ }
                ch == ']' -> { tokens += GradleDslToken(GradleDslTokenKind.RBRACKET, i, i + 1, "]"); i++ }
                ch == ',' -> { tokens += GradleDslToken(GradleDslTokenKind.COMMA, i, i + 1, ","); i++ }
                ch == ';' -> { tokens += GradleDslToken(GradleDslTokenKind.SEMICOLON, i, i + 1, ";"); i++ }
                ch == ':' -> {
                    if (i + 1 < n && source[i + 1] == ':') {
                        tokens += GradleDslToken(GradleDslTokenKind.OPERATOR, i, i + 2, "::")
                        i += 2
                    } else {
                        tokens += GradleDslToken(GradleDslTokenKind.COLON, i, i + 1, ":")
                        i++
                    }
                }
                ch == '?' && i + 1 < n && source[i + 1] == '.' -> {
                    tokens += GradleDslToken(GradleDslTokenKind.SAFE_DOT, i, i + 2, "?.")
                    i += 2
                }
                ch == '.' -> {
                    if (i + 1 < n && source[i + 1] == '.') {
                        val end = if (i + 2 < n && source[i + 2] == '<') i + 3 else i + 2
                        tokens += GradleDslToken(GradleDslTokenKind.OPERATOR, i, end, source.substring(i, end))
                        i = end
                    } else {
                        tokens += GradleDslToken(GradleDslTokenKind.DOT, i, i + 1, ".")
                        i++
                    }
                }
                ch == '-' && i + 1 < n && source[i + 1] == '>' -> {
                    tokens += GradleDslToken(GradleDslTokenKind.ARROW, i, i + 2, "->")
                    i += 2
                }
                ch == '=' -> {
                    if (i + 1 < n && source[i + 1] == '=') {
                        val end = if (i + 2 < n && source[i + 2] == '=') i + 3 else i + 2
                        tokens += GradleDslToken(GradleDslTokenKind.OPERATOR, i, end, source.substring(i, end))
                        i = end
                    } else if (i + 1 < n && (source[i + 1] == '~' || source[i + 1] == '>')) {
                        tokens += GradleDslToken(GradleDslTokenKind.OPERATOR, i, i + 2, source.substring(i, i + 2))
                        i += 2
                    } else {
                        tokens += GradleDslToken(GradleDslTokenKind.ASSIGN, i, i + 1, "=")
                        i++
                    }
                }
                (ch == '+' || ch == '-' || ch == '*' || ch == '/' || ch == '%') && i + 1 < n && source[i + 1] == '=' -> {
                    tokens += GradleDslToken(GradleDslTokenKind.COMPOUND_ASSIGN, i, i + 2, source.substring(i, i + 2))
                    i += 2
                }
                (ch == '!' || ch == '<' || ch == '>') && i + 1 < n && source[i + 1] == '=' -> {
                    val end = if (ch == '!' && i + 2 < n && source[i + 2] == '=') i + 3 else i + 2
                    tokens += GradleDslToken(GradleDslTokenKind.OPERATOR, i, end, source.substring(i, end))
                    i = end
                }
                ch == '?' && i + 1 < n && source[i + 1] == ':' -> {
                    tokens += GradleDslToken(GradleDslTokenKind.OPERATOR, i, i + 2, "?:")
                    i += 2
                }
                (ch == '&' && i + 1 < n && source[i + 1] == '&') ||
                    (ch == '|' && i + 1 < n && source[i + 1] == '|') ||
                    (ch == '<' && i + 1 < n && source[i + 1] == '<') ||
                    (ch == '>' && i + 1 < n && source[i + 1] == '>') ||
                    (ch == '+' && i + 1 < n && source[i + 1] == '+') ||
                    (ch == '-' && i + 1 < n && source[i + 1] == '-') -> {
                    tokens += GradleDslToken(GradleDslTokenKind.OPERATOR, i, i + 2, source.substring(i, i + 2))
                    i += 2
                }
                ch == '`' && dialect == GradleDslDialect.KOTLIN -> {
                    val start = i
                    i++
                    while (i < n && source[i] != '`' && source[i] != '\n' && source[i] != '\r') i++
                    if (i < n && source[i] == '`') i++ else {
                        diagnostics += GradleDslDiagnostic(GradleDslDiagnosticKind.UNTERMINATED_IDENTIFIER,
                            start, "Unterminated backtick identifier")
                    }
                    tokens += GradleDslToken(GradleDslTokenKind.IDENTIFIER, start, i, source.substring(start, i))
                }
                isIdentStart(ch) -> {
                    val start = i
                    i++
                    while (i < n && isIdentPart(source[i])) i++
                    tokens += GradleDslToken(GradleDslTokenKind.IDENTIFIER, start, i, source.substring(start, i))
                }
                ch.isDigit() -> {
                    val start = i
                    i++
                    while (i < n && (source[i].isLetterOrDigit() || source[i] == '_')) i++
                    if (i + 1 < n && source[i] == '.' && source[i + 1].isDigit()) {
                        i++
                        while (i < n && (source[i].isLetterOrDigit() || source[i] == '_')) i++
                    }
                    tokens += GradleDslToken(GradleDslTokenKind.NUMBER, start, i, source.substring(start, i))
                }
                ch in "+-*/%!<>&|^~?@" -> {
                    tokens += GradleDslToken(GradleDslTokenKind.OPERATOR, i, i + 1, ch.toString())
                    i++
                }
                else -> {
                    tokens += GradleDslToken(GradleDslTokenKind.UNKNOWN, i, i + 1, ch.toString())
                    i++
                }
            }
        }
        for (open in delimiters) {
            val kind = if (source[open] == '{') GradleDslDiagnosticKind.UNCLOSED_BLOCK else GradleDslDiagnosticKind.UNCLOSED_DELIMITER
            diagnostics += GradleDslDiagnostic(kind, open, "Unclosed '${source[open]}'")
        }
        if (templateDepth > 0) {
            diagnostics += GradleDslDiagnostic(GradleDslDiagnosticKind.UNTERMINATED_INTERPOLATION,
                startOffset - 2, "Unterminated string interpolation")
        }
        return tokens to i
    }

    private fun canStartSlashy(tokens: List<GradleDslToken>): Boolean {
        val previous = tokens.lastOrNull { !it.isTrivia } ?: return true
        return when (previous.kind) {
            GradleDslTokenKind.IDENTIFIER -> previous.text in setOf("return", "throw", "case", "in", "assert")
            GradleDslTokenKind.NUMBER, GradleDslTokenKind.STRING, GradleDslTokenKind.RPAREN,
            GradleDslTokenKind.RBRACKET, GradleDslTokenKind.RBRACE -> false
            GradleDslTokenKind.OPERATOR -> previous.text != "++" && previous.text != "--"
            else -> true
        }
    }

    /**
     * Replaces comments (and optionally string literals) with spaces while keeping exact character
     * offsets and line endings intact, with full GString `${...}` and Kotlin raw `"""..."""` awareness.
     */
    fun maskCode(
        source: String,
        dialect: GradleDslDialect = GradleDslDialect.GROOVY,
        maskStrings: Boolean = true
    ): String {
        val (tokens, diagnostics) = lex(source, dialect)
        require(diagnostics.isEmpty()) { "Cannot mask invalid Gradle DSL: $diagnostics" }
        val chars = source.toCharArray()
        for (tok in tokens) {
            val shouldMask = tok.isTrivia || (maskStrings && tok.kind == GradleDslTokenKind.STRING)
            if (!shouldMask) continue
            for (pos in tok.startOffset until tok.endOffset) {
                if (chars[pos] != '\n' && chars[pos] != '\r') {
                    chars[pos] = ' '
                }
            }
        }
        return String(chars)
    }

    /** Parses [source] into a complete block-scoped AST with exact offsets, owner chains, and diagnostics. */
    fun parse(
        source: String,
        dialect: GradleDslDialect = GradleDslDialect.GROOVY
    ): GradleDslDocument {
        val (tokens, lexDiagnostics) = lex(source, dialect)
        if (lexDiagnostics.isNotEmpty()) {
            // Never expose a partially indexed script to a caller that queries before requireBalanced().
            return GradleDslDocument(source, dialect, tokens, emptyList(), emptyList(), emptyList(),
                emptyList(), emptyList(), lexDiagnostics)
        }
        val diagnostics = lexDiagnostics.toMutableList()
        val allBlocks = mutableListOf<GradleDslBlock>()
        val allStatements = mutableListOf<GradleDslStatement>()
        val allQualifiedNames = mutableListOf<GradleDslQualifiedName>()

        val codeTokens = tokens.filterNot { it.isTrivia }
        val (topStatements, topBlocks) = parseScope(
            source = source,
            dialect = dialect,
            codeTokens = codeTokens,
            startIdx = 0,
            endIdx = codeTokens.size,
            ownerChain = emptyList(),
            depth = 0,
            allBlocks = allBlocks,
            allStatements = allStatements,
            allQualifiedNames = allQualifiedNames,
            diagnostics = diagnostics
        )

        return GradleDslDocument(
            source = source,
            dialect = dialect,
            tokens = tokens,
            topLevelStatements = topStatements,
            topLevelBlocks = topBlocks,
            allBlocks = allBlocks,
            allStatements = allStatements,
            allQualifiedNames = allQualifiedNames,
            diagnostics = diagnostics
        )
    }

    /**
     * Applies non-overlapping [GradleDslTextEdit] replacements to [source] fail-closed.
     * Throws [IllegalArgumentException] if any edit is out of bounds or overlaps another edit.
     */
    fun applyEdits(source: String, edits: List<GradleDslTextEdit>): String {
        if (edits.isEmpty()) return source
        val sorted = edits.sortedWith(compareBy<GradleDslTextEdit> { it.startOffset }.thenBy { it.endOffset })
        var prevEnd = 0
        var prevStart = -1
        for (edit in sorted) {
            require(edit.endOffset <= source.length) {
                "Edit span [${edit.startOffset}, ${edit.endOffset}) exceeds source length ${source.length}"
            }
            require(edit.startOffset >= prevEnd && edit.startOffset != prevStart) {
                "Overlapping GradleDslTextEdit spans: previous ended at $prevEnd, next starts at ${edit.startOffset}"
            }
            prevEnd = edit.endOffset
            prevStart = edit.startOffset
        }
        val sb = StringBuilder(source)
        for (edit in sorted.asReversed()) {
            sb.replace(edit.startOffset, edit.endOffset, edit.replacement)
        }
        return sb.toString()
    }

    private fun scanBlockComment(
        source: String,
        start: Int,
        dialect: GradleDslDialect,
        diagnostics: MutableList<GradleDslDiagnostic>
    ): Int {
        var i = start + 2
        val n = source.length
        var depth = 1
        while (i < n && depth > 0) {
            if (dialect == GradleDslDialect.KOTLIN && source[i] == '/' && i + 1 < n && source[i + 1] == '*') {
                depth++
                i += 2
            } else if (source[i] == '*' && i + 1 < n && source[i + 1] == '/') {
                depth--
                i += 2
            } else {
                i++
            }
        }
        if (depth > 0) {
            diagnostics += GradleDslDiagnostic(
                GradleDslDiagnosticKind.UNTERMINATED_COMMENT,
                start,
                "Unterminated block comment starting at offset $start"
            )
        }
        return i
    }

    private fun scanStringLiteral(
        source: String,
        start: Int,
        dialect: GradleDslDialect,
        diagnostics: MutableList<GradleDslDiagnostic>,
        templateDepth: Int
    ): Pair<GradleDslToken, Int> {
        val n = source.length
        val quote = source[start]
        val triple = quote in "'\"" && start + 2 < n && source[start + 1] == quote && source[start + 2] == quote
        val style = when {
            quote == '/' -> GradleStringQuoteStyle.SLASHY
            quote == '$' -> GradleStringQuoteStyle.DOLLAR_SLASHY
            quote == '\'' && triple -> GradleStringQuoteStyle.TRIPLE_SINGLE
            quote == '\'' -> GradleStringQuoteStyle.SINGLE
            triple -> GradleStringQuoteStyle.TRIPLE_DOUBLE
            else -> GradleStringQuoteStyle.DOUBLE
        }
        val slashy = style == GradleStringQuoteStyle.SLASHY
        val dollarSlashy = style == GradleStringQuoteStyle.DOLLAR_SLASHY
        val supportsInterpolation = quote != '\''
        val supportsBackslashEscape = !dollarSlashy && !slashy &&
            !(dialect == GradleDslDialect.KOTLIN && style == GradleStringQuoteStyle.TRIPLE_DOUBLE)
        val delimLen = if (triple) 3 else if (dollarSlashy) 2 else 1
        val interpolations = mutableListOf<GradleDslSpan>()

        var i = start + delimLen
        var terminated = false
        while (i < n) {
            val ch = source[i]
            if (dollarSlashy && source.startsWith("/$", i)) {
                i += 2
                terminated = true
                break
            }
            if ((supportsBackslashEscape && ch == '\\') || (slashy && source.startsWith("\\/", i)) ||
                (dollarSlashy && ch == '$' && (source.getOrNull(i + 1) == '$' || source.getOrNull(i + 1) == '/'))) {
                i = minOf(i + 2, n)
                continue
            }
            if (supportsInterpolation && ch == '$') {
                if (i + 1 < n && source[i + 1] == '{') {
                    val interpStart = i
                    if (templateDepth >= 64) {
                        diagnostics += GradleDslDiagnostic(GradleDslDiagnosticKind.NESTING_LIMIT, i, "Template nesting exceeds 64")
                        i = n
                        break
                    }
                    val (_, afterInterp) = scanCode(source, dialect, i + 2, templateDepth + 1, diagnostics)
                    interpolations += GradleDslSpan(interpStart, afterInterp)
                    i = afterInterp
                    continue
                } else if (i + 1 < n && isIdentStart(source[i + 1])) {
                    val interpStart = i
                    i += 2
                    while (i < n && isIdentPart(source[i]) && source[i] != '$') i++
                    if (dialect == GradleDslDialect.GROOVY) {
                        while (i + 1 < n && source[i] == '.' && isIdentStart(source[i + 1])) {
                            i += 2
                            while (i < n && isIdentPart(source[i]) && source[i] != '$') i++
                        }
                    }
                    interpolations += GradleDslSpan(interpStart, i)
                    continue
                }
            }
            if (dollarSlashy) {
                i++
                continue
            }
            if (triple) {
                if (ch == quote && i + 2 < n && source[i + 1] == quote && source[i + 2] == quote) {
                    // For Kotlin raw strings, consume trailing extra quotes (e.g. `"""a""""` ends on final 3).
                    if (dialect == GradleDslDialect.KOTLIN && quote == '"') {
                        var runEnd = i + 3
                        while (runEnd < n && source[runEnd] == '"') runEnd++
                        i = runEnd
                    } else {
                        i += 3
                    }
                    terminated = true
                    break
                }
            } else {
                if (ch == quote) {
                    i++
                    terminated = true
                    break
                }
                if (!slashy && (ch == '\n' || ch == '\r')) {
                    break
                }
            }
            i++
        }
        if (!terminated) {
            diagnostics += GradleDslDiagnostic(
                GradleDslDiagnosticKind.UNTERMINATED_STRING,
                start,
                "Unterminated $style string literal starting at offset $start"
            )
        }
        val token = GradleDslToken(
            kind = GradleDslTokenKind.STRING,
            startOffset = start,
            endOffset = i,
            text = source.substring(start, i),
            quoteStyle = style,
            interpolations = interpolations
        )
        return token to i
    }

    private fun parseScope(
        source: String,
        dialect: GradleDslDialect,
        codeTokens: List<GradleDslToken>,
        startIdx: Int,
        endIdx: Int,
        ownerChain: List<String>,
        depth: Int,
        allBlocks: MutableList<GradleDslBlock>,
        allStatements: MutableList<GradleDslStatement>,
        allQualifiedNames: MutableList<GradleDslQualifiedName>,
        diagnostics: MutableList<GradleDslDiagnostic>
    ): Pair<List<GradleDslStatement>, List<GradleDslBlock>> {
        val statements = mutableListOf<GradleDslStatement>()
        val blocks = mutableListOf<GradleDslBlock>()

        var i = startIdx
        while (i < endIdx) {
            val tok = codeTokens[i]
            if (tok.kind == GradleDslTokenKind.NEWLINE || tok.kind == GradleDslTokenKind.SEMICOLON) {
                i++
                continue
            }
            if (tok.kind == GradleDslTokenKind.RBRACE) {
                diagnostics += GradleDslDiagnostic(
                    GradleDslDiagnosticKind.UNMATCHED_CLOSING_BRACE,
                    tok.startOffset,
                    "Unexpected closing '}' at offset ${tok.startOffset}"
                )
                i++
                continue
            }

            // Collect one full statement at brace depth 0 within [startIdx, endIdx).
            val stmtStartIdx = i
            var parenDepth = 0
            var bracketDepth = 0
            var angleDepth = 0
            var trailingBlockOpenIdx = -1
            var trailingBlockCloseIdx = -1
            var stmtEndIdx = stmtStartIdx

            while (i < endIdx) {
                val cur = codeTokens[i]
                when (cur.kind) {
                    GradleDslTokenKind.LPAREN -> { parenDepth++; i++ }
                    GradleDslTokenKind.RPAREN -> { if (parenDepth > 0) parenDepth--; i++ }
                    GradleDslTokenKind.LBRACKET -> { bracketDepth++; i++ }
                    GradleDslTokenKind.RBRACKET -> { if (bracketDepth > 0) bracketDepth--; i++ }
                    GradleDslTokenKind.LBRACE -> {
                        val closeIdx = findMatchingRBrace(codeTokens, i, endIdx)
                        if (closeIdx < 0) {
                            diagnostics += GradleDslDiagnostic(
                                GradleDslDiagnosticKind.UNCLOSED_BLOCK,
                                cur.startOffset,
                                "Unclosed '{' starting at offset ${cur.startOffset}"
                            )
                            i = endIdx
                            stmtEndIdx = endIdx
                            break
                        }
                        if (parenDepth == 0 && bracketDepth == 0 && angleDepth == 0) {
                            // Check if this '{...}' is a trailing closure/block ending this statement,
                            // or an embedded closure expression followed by chain/args (e.g. `foo { ... }.bar()`).
                            val nextNonNewline = nextNonNewlineIndex(codeTokens, closeIdx + 1, endIdx)
                            val chainedAfterBrace = nextNonNewline in (closeIdx + 1) until endIdx &&
                                (codeTokens[nextNonNewline].kind == GradleDslTokenKind.DOT ||
                                    codeTokens[nextNonNewline].kind == GradleDslTokenKind.SAFE_DOT)
                            if (!chainedAfterBrace) {
                                trailingBlockOpenIdx = i
                                trailingBlockCloseIdx = closeIdx
                                i = closeIdx + 1
                                stmtEndIdx = i
                                break
                            }
                        }
                        i = closeIdx + 1
                    }
                    GradleDslTokenKind.RBRACE -> {
                        if (parenDepth == 0 && bracketDepth == 0) {
                            stmtEndIdx = i
                            break
                        }
                        i++
                    }
                    GradleDslTokenKind.SEMICOLON -> {
                        if (parenDepth == 0 && bracketDepth == 0) {
                            stmtEndIdx = i
                            i++
                            break
                        }
                        i++
                    }
                    GradleDslTokenKind.NEWLINE -> {
                        if (parenDepth == 0 && bracketDepth == 0 && angleDepth == 0) {
                            val prevNonNl = prevNonNewlineIndex(codeTokens, stmtStartIdx, i - 1)
                            val nextNonNl = nextNonNewlineIndex(codeTokens, i + 1, endIdx)
                            val continuesByPrev = prevNonNl >= stmtStartIdx &&
                                codeTokens[prevNonNl].kind in CONTINUATION_TRAILING_KINDS
                            val continuesByNext = nextNonNl in (i + 1) until endIdx && (
                                codeTokens[nextNonNl].kind == GradleDslTokenKind.DOT ||
                                    codeTokens[nextNonNl].kind == GradleDslTokenKind.SAFE_DOT ||
                                    (codeTokens[nextNonNl].kind == GradleDslTokenKind.LBRACE &&
                                        looksLikeBlockHeader(codeTokens, stmtStartIdx, prevNonNl + 1))
                                )
                            if (!continuesByPrev && !continuesByNext) {
                                stmtEndIdx = i
                                i++
                                break
                            }
                        }
                        i++
                    }
                    GradleDslTokenKind.OPERATOR -> {
                        if (dialect == GradleDslDialect.KOTLIN && parenDepth == 0 && bracketDepth == 0) {
                            if (cur.text == "<" && looksLikeTypeArgStart(codeTokens, i, endIdx)) {
                                angleDepth++
                            } else if (cur.text == ">" && angleDepth > 0) {
                                angleDepth--
                            }
                        }
                        i++
                    }
                    else -> i++
                }
                stmtEndIdx = i
            }

            val headerEndIdx = if (trailingBlockOpenIdx >= 0) trailingBlockOpenIdx else stmtEndIdx
            val headerTokens = codeTokens.subList(stmtStartIdx, headerEndIdx)
                .filter { it.kind != GradleDslTokenKind.NEWLINE && it.kind != GradleDslTokenKind.SEMICOLON }
            val fullSliceEndIdx = if (trailingBlockCloseIdx >= 0) trailingBlockCloseIdx + 1 else stmtEndIdx
            val fullTokensNoNl = codeTokens.subList(stmtStartIdx, fullSliceEndIdx)
                .filter { it.kind != GradleDslTokenKind.NEWLINE && it.kind != GradleDslTokenKind.SEMICOLON }
            if (fullTokensNoNl.isEmpty()) continue

            val stmtStartOffset = fullTokensNoNl.first().startOffset
            val stmtEndOffset = fullTokensNoNl.last().endOffset
            val rawText = source.substring(stmtStartOffset, stmtEndOffset)

            // Parse trailing block recursively if present.
            var parsedBlock: GradleDslBlock? = null
            if (trailingBlockOpenIdx >= 0 && trailingBlockCloseIdx > trailingBlockOpenIdx) {
                val openBraceTok = codeTokens[trailingBlockOpenIdx]
                val closeBraceTok = codeTokens[trailingBlockCloseIdx]
                val blockName = extractBlockOwnerName(headerTokens)
                val qualifiedHeader = if (headerTokens.isNotEmpty()) {
                    source.substring(headerTokens.first().startOffset, headerTokens.last().endOffset).trim()
                } else {
                    "{}"
                }
                val childOwnerChain = ownerChain + blockName
                val (closureParams, bodyTokenStart) = extractClosureParameters(
                    codeTokens,
                    trailingBlockOpenIdx + 1,
                    trailingBlockCloseIdx
                )
                val (childStmts, childBlocks) = parseScope(
                    source = source,
                    dialect = dialect,
                    codeTokens = codeTokens,
                    startIdx = bodyTokenStart,
                    endIdx = trailingBlockCloseIdx,
                    ownerChain = childOwnerChain,
                    depth = depth + 1,
                    allBlocks = allBlocks,
                    allStatements = allStatements,
                    allQualifiedNames = allQualifiedNames,
                    diagnostics = diagnostics
                )
                parsedBlock = GradleDslBlock(
                    name = blockName,
                    qualifiedHeader = qualifiedHeader,
                    ownerChain = childOwnerChain,
                    depth = depth + 1,
                    headerStartOffset = stmtStartOffset,
                    openBraceOffset = openBraceTok.startOffset,
                    closeBraceOffset = closeBraceTok.startOffset,
                    startOffset = stmtStartOffset,
                    endOffset = closeBraceTok.endOffset,
                    bodyStartOffset = openBraceTok.endOffset,
                    bodyEndOffset = closeBraceTok.startOffset,
                    rawText = source.substring(stmtStartOffset, closeBraceTok.endOffset),
                    bodyText = source.substring(openBraceTok.endOffset, closeBraceTok.startOffset),
                    closureParameters = closureParams,
                    statements = childStmts,
                    childBlocks = childBlocks
                )
                blocks += parsedBlock
                allBlocks += parsedBlock
            }

            val stmtQualifiedNames = extractQualifiedNames(headerTokens, ownerChain)
            allQualifiedNames += stmtQualifiedNames

            val statement = classifyStatement(
                source = source,
                dialect = dialect,
                startOffset = stmtStartOffset,
                endOffset = stmtEndOffset,
                ownerChain = ownerChain,
                depth = depth,
                rawText = rawText,
                headerTokens = headerTokens,
                qualifiedNames = stmtQualifiedNames,
                trailingBlock = parsedBlock
            )
            statements += statement
            allStatements += statement
        }

        return statements to blocks
    }

    private fun classifyStatement(
        source: String,
        dialect: GradleDslDialect,
        startOffset: Int,
        endOffset: Int,
        ownerChain: List<String>,
        depth: Int,
        rawText: String,
        headerTokens: List<GradleDslToken>,
        qualifiedNames: List<GradleDslQualifiedName>,
        trailingBlock: GradleDslBlock?
    ): GradleDslStatement {
        if (headerTokens.isEmpty()) {
            return GradleDslStatement(
                startOffset = startOffset,
                endOffset = endOffset,
                ownerChain = ownerChain,
                depth = depth,
                statementKind = if (trailingBlock != null) GradleDslStatementKind.BLOCK else GradleDslStatementKind.EXPRESSION,
                rawText = rawText,
                tokens = headerTokens,
                qualifiedNames = qualifiedNames,
                trailingBlock = trailingBlock
            )
        }

        val first = headerTokens.first()
        val headName = extractLeadingQualifiedName(headerTokens)

        // 1. Local variable declarations (`def x = ...`, `val x = ...`, `var x = ...`, `final String x = ...`, `String x = ...`).
        if (first.kind == GradleDslTokenKind.IDENTIFIER && first.text in DECLARATION_KEYWORDS) {
            return GradleDslStatement(
                startOffset = startOffset,
                endOffset = endOffset,
                ownerChain = ownerChain,
                depth = depth,
                statementKind = GradleDslStatementKind.VARIABLE_DECLARATION,
                rawText = rawText,
                tokens = headerTokens,
                headName = headName,
                qualifiedNames = qualifiedNames,
                trailingBlock = trailingBlock
            )
        }

        // Check for top-level `=` assignment within headerTokens (at parenDepth=0, bracketDepth=0, braceDepth=0).
        val topAssignIdx = findTopLevelToken(headerTokens, GradleDslTokenKind.ASSIGN)
        if (topAssignIdx > 0) {
            val lhsTokens = headerTokens.subList(0, topAssignIdx)
            val rhsTokens = headerTokens.subList(topAssignIdx + 1, headerTokens.size)
            // Typed variable declaration like `String version = '1.0'` has 2 adjacent identifiers on LHS.
            if (lhsTokens.size >= 2 &&
                lhsTokens[0].kind == GradleDslTokenKind.IDENTIFIER &&
                lhsTokens[1].kind == GradleDslTokenKind.IDENTIFIER) {
                return GradleDslStatement(
                    startOffset = startOffset,
                    endOffset = endOffset,
                    ownerChain = ownerChain,
                    depth = depth,
                    statementKind = GradleDslStatementKind.VARIABLE_DECLARATION,
                    rawText = rawText,
                    tokens = headerTokens,
                    headName = lhsTokens[1].text,
                    qualifiedNames = qualifiedNames,
                    trailingBlock = trailingBlock
                )
            }
            if (looksLikeAssignmentTarget(lhsTokens)) {
                val targetSpan = GradleDslSpan(lhsTokens.first().startOffset, lhsTokens.last().endOffset)
                val targetText = lhsTokens.joinToString("") { it.text }
                val valueSpan = when {
                    rhsTokens.isNotEmpty() -> GradleDslSpan(rhsTokens.first().startOffset, rhsTokens.last().endOffset)
                    trailingBlock != null -> trailingBlock.span
                    else -> null
                }
                return GradleDslStatement(
                    startOffset = startOffset,
                    endOffset = endOffset,
                    ownerChain = ownerChain,
                    depth = depth,
                    statementKind = GradleDslStatementKind.ASSIGNMENT,
                    rawText = rawText,
                    tokens = headerTokens,
                    headName = targetText,
                    assignmentTarget = targetText,
                    assignmentTargetSpan = targetSpan,
                    assignmentValueSpan = valueSpan,
                    qualifiedNames = qualifiedNames,
                    trailingBlock = trailingBlock
                )
            }
        }

        // 2. Pure block statement (`plugins { ... }`, `neoForge { ... }`, `ext { ... }`, `tasks.jar { ... }`).
        if (trailingBlock != null && isPureBlockHeader(headerTokens)) {
            return GradleDslStatement(
                startOffset = startOffset,
                endOffset = endOffset,
                ownerChain = ownerChain,
                depth = depth,
                statementKind = GradleDslStatementKind.BLOCK,
                rawText = rawText,
                tokens = headerTokens,
                headName = headName,
                qualifiedNames = qualifiedNames,
                trailingBlock = trailingBlock
            )
        }

        // 3. Call / command-expression (with or without trailing block).
        if (first.kind == GradleDslTokenKind.IDENTIFIER && first.text !in CONTROL_KEYWORDS) {
            val (calleeName, afterCalleeIdx) = parseCalleePrefix(headerTokens)
            if (calleeName != null && afterCalleeIdx < headerTokens.size) {
                val argTokens = headerTokens.subList(afterCalleeIdx, headerTokens.size)
                val nextTok = argTokens.first()
                val isParenCall = nextTok.kind == GradleDslTokenKind.LPAREN
                val isGroovyCommandCall = !isParenCall && nextTok.kind in setOf(
                    GradleDslTokenKind.STRING,
                    GradleDslTokenKind.IDENTIFIER,
                    GradleDslTokenKind.NUMBER,
                    GradleDslTokenKind.LBRACKET
                )
                if (isParenCall || isGroovyCommandCall) {
                    val (argsSpan, innerArgTokens) = extractCallArguments(headerTokens, afterCalleeIdx)
                    val mapEntries = extractMapEntries(source, dialect, innerArgTokens)
                    return GradleDslStatement(
                        startOffset = startOffset,
                        endOffset = endOffset,
                        ownerChain = ownerChain,
                        depth = depth,
                        statementKind = if (trailingBlock != null) {
                            GradleDslStatementKind.CALL_WITH_BLOCK
                        } else {
                            GradleDslStatementKind.CALL
                        },
                        rawText = rawText,
                        tokens = headerTokens,
                        headName = calleeName,
                        callTarget = calleeName,
                        callArgumentsSpan = argsSpan,
                        mapEntries = mapEntries,
                        qualifiedNames = qualifiedNames,
                        trailingBlock = trailingBlock
                    )
                }
            }
        }

        return GradleDslStatement(
            startOffset = startOffset,
            endOffset = endOffset,
            ownerChain = ownerChain,
            depth = depth,
            statementKind = if (trailingBlock != null) GradleDslStatementKind.CALL_WITH_BLOCK else GradleDslStatementKind.EXPRESSION,
            rawText = rawText,
            tokens = headerTokens,
            headName = headName,
            callTarget = if (trailingBlock != null) headName else null,
            qualifiedNames = qualifiedNames,
            trailingBlock = trailingBlock
        )
    }

    private fun extractCallArguments(
        headerTokens: List<GradleDslToken>,
        afterCalleeIdx: Int
    ): Pair<GradleDslSpan?, List<GradleDslToken>> {
        val firstArgTok = headerTokens[afterCalleeIdx]
        if (firstArgTok.kind == GradleDslTokenKind.LPAREN) {
            var depth = 0
            var closeIdx = -1
            for (k in afterCalleeIdx until headerTokens.size) {
                when (headerTokens[k].kind) {
                    GradleDslTokenKind.LPAREN -> depth++
                    GradleDslTokenKind.RPAREN -> {
                        depth--
                        if (depth == 0) {
                            closeIdx = k
                            break
                        }
                    }
                    else -> Unit
                }
            }
            if (closeIdx > afterCalleeIdx) {
                val inner = headerTokens.subList(afterCalleeIdx + 1, closeIdx)
                val span = if (inner.isNotEmpty()) {
                    GradleDslSpan(inner.first().startOffset, inner.last().endOffset)
                } else {
                    GradleDslSpan(firstArgTok.endOffset, headerTokens[closeIdx].startOffset)
                }
                return span to inner
            }
        }
        val slice = headerTokens.subList(afterCalleeIdx, headerTokens.size)
        val span = if (slice.isNotEmpty()) GradleDslSpan(slice.first().startOffset, slice.last().endOffset) else null
        return span to slice
    }

    private fun extractMapEntries(
        source: String,
        dialect: GradleDslDialect,
        argTokens: List<GradleDslToken>
    ): List<GradleDslMapEntry> {
        if (argTokens.isEmpty()) return emptyList()
        val entries = mutableListOf<GradleDslMapEntry>()
        var chunkStart = 0
        var pDepth = 0
        var bDepth = 0
        var cDepth = 0

        fun processChunk(start: Int, end: Int) {
            if (end - start < 3) return
            val keyTok = argTokens[start]
            val sepTok = argTokens[start + 1]
            if ((keyTok.kind == GradleDslTokenKind.IDENTIFIER || keyTok.kind == GradleDslTokenKind.STRING) &&
                (sepTok.kind == GradleDslTokenKind.COLON || sepTok.kind == GradleDslTokenKind.ASSIGN)) {
                val valTokens = argTokens.subList(start + 2, end)
                if (valTokens.isEmpty()) return
                val keyName = if (keyTok.kind == GradleDslTokenKind.STRING) {
                    keyTok.unquotedLiteralOrNull(dialect) ?: keyTok.text
                } else {
                    keyTok.text
                }
                val valSpan = GradleDslSpan(valTokens.first().startOffset, valTokens.last().endOffset)
                val literal = if (valTokens.size == 1 && valTokens[0].kind == GradleDslTokenKind.STRING) {
                    valTokens[0].unquotedLiteralOrNull(dialect)
                } else null
                entries += GradleDslMapEntry(
                    key = keyName,
                    keySpan = keyTok.span,
                    valueSpan = valSpan,
                    valueRawText = source.substring(valSpan.startOffset, valSpan.endOffset),
                    valueLiteralOrNull = literal
                )
            }
        }

        for (i in argTokens.indices) {
            when (argTokens[i].kind) {
                GradleDslTokenKind.LPAREN -> pDepth++
                GradleDslTokenKind.RPAREN -> if (pDepth > 0) pDepth--
                GradleDslTokenKind.LBRACKET -> bDepth++
                GradleDslTokenKind.RBRACKET -> if (bDepth > 0) bDepth--
                GradleDslTokenKind.LBRACE -> cDepth++
                GradleDslTokenKind.RBRACE -> if (cDepth > 0) cDepth--
                GradleDslTokenKind.COMMA -> {
                    if (pDepth == 0 && bDepth == 0 && cDepth == 0) {
                        processChunk(chunkStart, i)
                        chunkStart = i + 1
                    }
                }
                else -> Unit
            }
        }
        processChunk(chunkStart, argTokens.size)
        return entries
    }

    private fun extractQualifiedNames(
        tokens: List<GradleDslToken>,
        ownerChain: List<String>
    ): List<GradleDslQualifiedName> {
        val result = mutableListOf<GradleDslQualifiedName>()
        var i = 0
        while (i < tokens.size) {
            if (tokens[i].kind == GradleDslTokenKind.IDENTIFIER) {
                val startIdx = i
                var j = i
                val parts = mutableListOf(tokens[i].text)
                while (j + 2 < tokens.size &&
                    tokens[j + 1].kind == GradleDslTokenKind.DOT &&
                    tokens[j + 2].kind == GradleDslTokenKind.IDENTIFIER) {
                    parts += tokens[j + 2].text
                    j += 2
                }
                if (parts.size >= 2) {
                    result += GradleDslQualifiedName(
                        name = parts.joinToString("."),
                        startOffset = tokens[startIdx].startOffset,
                        endOffset = tokens[j].endOffset,
                        ownerChain = ownerChain
                    )
                    i = j + 1
                    continue
                }
            }
            i++
        }
        return result
    }

    private fun extractLeadingQualifiedName(tokens: List<GradleDslToken>): String? {
        if (tokens.isEmpty() || tokens[0].kind != GradleDslTokenKind.IDENTIFIER) return null
        val parts = mutableListOf(tokens[0].text)
        var i = 0
        while (i + 2 < tokens.size &&
            tokens[i + 1].kind == GradleDslTokenKind.DOT &&
            tokens[i + 2].kind == GradleDslTokenKind.IDENTIFIER) {
            parts += tokens[i + 2].text
            i += 2
        }
        return parts.joinToString(".")
    }

    private fun parseCalleePrefix(tokens: List<GradleDslToken>): Pair<String?, Int> {
        if (tokens.isEmpty() || tokens[0].kind != GradleDslTokenKind.IDENTIFIER) return null to 0
        val parts = mutableListOf(tokens[0].text)
        var i = 1
        while (i + 1 < tokens.size &&
            (tokens[i].kind == GradleDslTokenKind.DOT || tokens[i].kind == GradleDslTokenKind.SAFE_DOT) &&
            tokens[i + 1].kind == GradleDslTokenKind.IDENTIFIER) {
            parts += tokens[i + 1].text
            i += 2
        }
        // Skip optional Kotlin generic type arguments `<...>` after callee name.
        if (i < tokens.size && tokens[i].kind == GradleDslTokenKind.OPERATOR && tokens[i].text == "<") {
            val endAngle = findMatchingAngle(tokens, i)
            if (endAngle > i) i = endAngle + 1
        }
        return parts.joinToString(".") to i
    }

    private fun extractBlockOwnerName(headerTokens: List<GradleDslToken>): String {
        if (headerTokens.isEmpty()) return "{}"
        val (callee, _) = parseCalleePrefix(headerTokens)
        return callee ?: headerTokens.first().text
    }

    private fun isPureBlockHeader(headerTokens: List<GradleDslToken>): Boolean {
        if (headerTokens.isEmpty()) return true
        val (callee, afterIdx) = parseCalleePrefix(headerTokens)
        return callee != null && afterIdx == headerTokens.size
    }

    private fun looksLikeAssignmentTarget(lhsTokens: List<GradleDslToken>): Boolean {
        if (lhsTokens.isEmpty() || lhsTokens[0].kind != GradleDslTokenKind.IDENTIFIER) return false
        var i = 1
        var bracketDepth = 0
        while (i < lhsTokens.size) {
            val tok = lhsTokens[i]
            when {
                bracketDepth > 0 -> {
                    if (tok.kind == GradleDslTokenKind.LBRACKET) bracketDepth++
                    else if (tok.kind == GradleDslTokenKind.RBRACKET) bracketDepth--
                    i++
                }
                tok.kind == GradleDslTokenKind.DOT || tok.kind == GradleDslTokenKind.SAFE_DOT -> {
                    if (i + 1 >= lhsTokens.size || lhsTokens[i + 1].kind != GradleDslTokenKind.IDENTIFIER) return false
                    i += 2
                }
                tok.kind == GradleDslTokenKind.LBRACKET -> {
                    bracketDepth = 1
                    i++
                }
                else -> return false
            }
        }
        return bracketDepth == 0
    }

    private fun extractClosureParameters(
        codeTokens: List<GradleDslToken>,
        bodyStartIdx: Int,
        bodyEndIdx: Int
    ): Pair<List<String>, Int> {
        var i = bodyStartIdx
        while (i < bodyEndIdx && codeTokens[i].kind == GradleDslTokenKind.NEWLINE) i++
        var scan = i
        var pDepth = 0
        while (scan < bodyEndIdx) {
            val tok = codeTokens[scan]
            when (tok.kind) {
                GradleDslTokenKind.NEWLINE, GradleDslTokenKind.SEMICOLON,
                GradleDslTokenKind.LBRACE, GradleDslTokenKind.RBRACE -> return emptyList<String>() to bodyStartIdx
                GradleDslTokenKind.LPAREN -> pDepth++
                GradleDslTokenKind.RPAREN -> if (pDepth > 0) pDepth--
                GradleDslTokenKind.ARROW -> {
                    if (pDepth == 0) {
                        val params = codeTokens.subList(i, scan)
                            .filter { it.kind == GradleDslTokenKind.IDENTIFIER }
                            .map { it.text }
                        return params to (scan + 1)
                    }
                }
                else -> Unit
            }
            scan++
        }
        return emptyList<String>() to bodyStartIdx
    }

    private fun findMatchingRBrace(codeTokens: List<GradleDslToken>, openIdx: Int, endIdx: Int): Int {
        var depth = 0
        for (k in openIdx until endIdx) {
            when (codeTokens[k].kind) {
                GradleDslTokenKind.LBRACE -> depth++
                GradleDslTokenKind.RBRACE -> {
                    depth--
                    if (depth == 0) return k
                }
                else -> Unit
            }
        }
        return -1
    }

    private fun findTopLevelToken(tokens: List<GradleDslToken>, target: GradleDslTokenKind): Int {
        var p = 0
        var b = 0
        var c = 0
        for (i in tokens.indices) {
            when (tokens[i].kind) {
                GradleDslTokenKind.LPAREN -> p++
                GradleDslTokenKind.RPAREN -> if (p > 0) p--
                GradleDslTokenKind.LBRACKET -> b++
                GradleDslTokenKind.RBRACKET -> if (b > 0) b--
                GradleDslTokenKind.LBRACE -> c++
                GradleDslTokenKind.RBRACE -> if (c > 0) c--
                target -> if (p == 0 && b == 0 && c == 0) return i
                else -> Unit
            }
        }
        return -1
    }

    private fun findMatchingAngle(tokens: List<GradleDslToken>, openIdx: Int): Int {
        var depth = 0
        for (k in openIdx until tokens.size) {
            val tok = tokens[k]
            if (tok.kind == GradleDslTokenKind.OPERATOR && tok.text == "<") depth++
            else if (tok.kind == GradleDslTokenKind.OPERATOR && tok.text == ">") {
                depth--
                if (depth == 0) return k
            } else if (tok.kind !in setOf(
                    GradleDslTokenKind.IDENTIFIER,
                    GradleDslTokenKind.DOT,
                    GradleDslTokenKind.COMMA,
                    GradleDslTokenKind.OPERATOR
                )) {
                return -1
            }
        }
        return -1
    }

    private fun looksLikeTypeArgStart(tokens: List<GradleDslToken>, openIdx: Int, endIdx: Int): Boolean {
        if (openIdx <= 0 || tokens[openIdx - 1].kind != GradleDslTokenKind.IDENTIFIER) return false
        var depth = 0
        for (k in openIdx until endIdx) {
            val tok = tokens[k]
            if (tok.kind == GradleDslTokenKind.NEWLINE || tok.kind == GradleDslTokenKind.SEMICOLON) return false
            if (tok.kind == GradleDslTokenKind.OPERATOR && tok.text == "<") depth++
            else if (tok.kind == GradleDslTokenKind.OPERATOR && tok.text == ">") {
                depth--
                if (depth == 0) {
                    val nextIdx = k + 1
                    return nextIdx < endIdx && (tokens[nextIdx].kind == GradleDslTokenKind.LPAREN ||
                        tokens[nextIdx].kind == GradleDslTokenKind.LBRACE)
                }
            } else if (tok.kind !in setOf(
                    GradleDslTokenKind.IDENTIFIER,
                    GradleDslTokenKind.DOT,
                    GradleDslTokenKind.COMMA,
                    GradleDslTokenKind.OPERATOR
                )) {
                return false
            }
        }
        return false
    }

    private fun looksLikeBlockHeader(tokens: List<GradleDslToken>, startIdx: Int, endExclusive: Int): Boolean {
        if (endExclusive <= startIdx) return false
        val first = tokens[startIdx]
        if (first.kind != GradleDslTokenKind.IDENTIFIER) return false
        if (first.text in DECLARATION_KEYWORDS) return false
        // Reject if statement already contains a top-level assignment `=`.
        val slice = tokens.subList(startIdx, endExclusive).filter { it.kind != GradleDslTokenKind.NEWLINE }
        return findTopLevelToken(slice, GradleDslTokenKind.ASSIGN) < 0
    }

    private fun prevNonNewlineIndex(tokens: List<GradleDslToken>, minIdx: Int, fromIdx: Int): Int {
        var k = fromIdx
        while (k >= minIdx && tokens[k].kind == GradleDslTokenKind.NEWLINE) k--
        return k
    }

    private fun nextNonNewlineIndex(tokens: List<GradleDslToken>, fromIdx: Int, endIdx: Int): Int {
        var k = fromIdx
        while (k < endIdx && tokens[k].kind == GradleDslTokenKind.NEWLINE) k++
        return k
    }

    private fun isIdentStart(ch: Char): Boolean = ch == '_' || ch == '$' || ch.isLetter()
    private fun isIdentPart(ch: Char): Boolean = ch == '_' || ch == '$' || ch.isLetterOrDigit()
}
