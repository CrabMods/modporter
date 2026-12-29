package com.modporter.rules.fabric2612to262

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslSpan
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind

/** Parser and statement offsets are local to this script or interpolation body. */
internal class Fabric262GradleSource private constructor(
    val original: String,
    val dialect: GradleDslDialect,
    val text: String,
    val statements: String,
    private val groovyExpressions: List<Expression> = emptyList(),
) {
    data class Expression(val literalStart: Int, val span: GradleDslSpan, val body: Fabric262GradleSource)

    val document by lazy { GradleDslParser.parse(text, dialect) }
    val code by lazy { document.tokens.filterNot { it.isTrivia || it.kind == GradleDslTokenKind.NEWLINE } }
    val expressions by lazy {
        if (dialect == GradleDslDialect.GROOVY) groovyExpressions else code.flatMap { token ->
            token.interpolations.map { span ->
                val raw = span.slice(original)
                val body = if (raw.startsWith("\${")) raw.drop(2).dropLast(1) else raw.drop(1)
                Expression(token.startOffset, span, scan(body, dialect))
            }
        }
    }
    private val byLiteral by lazy { expressions.groupBy { it.literalStart } }
    fun expressionsIn(token: GradleDslToken) = byLiteral[token.startOffset].orEmpty()

    fun isSlashy(token: GradleDslToken) = token.kind == GradleDslTokenKind.STRING &&
        (original[token.startOffset] == '/' || original.startsWith("$/", token.startOffset))

    companion object {
        // Groovy 4 GroovyLexer.g4 isRegexAllowed / REGEX_CHECK_ARRAY. The shared lexer
        // groups keywords with identifiers, including this, true, false and null (values).
        private val nonValueKeywords = setOf(
            "as", "def", "in", "trait", "threadsafe", "var", "abstract", "assert", "boolean", "break",
            "yield", "byte", "case", "catch", "char", "class", "const", "continue", "default", "do",
            "double", "else", "enum", "extends", "final", "finally", "float", "for", "if", "goto",
            "implements", "import", "instanceof", "int", "interface", "long", "native", "new", "package",
            "permits", "private", "protected", "public", "record", "return", "sealed", "short", "static",
            "strictfp", "super", "switch", "synchronized", "throw", "throws", "transient", "try", "void",
            "volatile", "while",
        )

        fun scan(source: String, dialect: GradleDslDialect): Fabric262GradleSource =
            if (dialect == GradleDslDialect.GROOVY) GroovyScanner(source).code()
            else Fabric262GradleSource(source, dialect, source,
                GradleDslParser.maskCode(source, dialect, maskStrings = false))
    }

    // Determine literal boundaries before the shared lexer can treat $/ as an identifier
    // and division, or mistake a quote, comment or brace inside a slashy for outer code.
    private class GroovyScanner(private val source: String) {
        private val text = source.toCharArray()
        private val statements = source.toCharArray()
        private var pos = 0

        fun code(depth: Int = 0): Fabric262GradleSource {
            require(depth <= 128) { "Excessive Gradle interpolation nesting" }
            val start = pos
            val expressions = mutableListOf<Expression>()
            val hiddenNewlines = ArrayDeque<Boolean>()
            var afterValue = false
            var afterTry = false
            var braces = 0
            while (pos < source.length) {
                val at = pos
                val ch = source[pos]
                if (ch == '}' && depth > 0 && braces == 0) break
                when {
                    source.startsWith("//", pos) -> {
                        while (pos < source.length && source[pos] !in "\r\n") pos++
                        statements.fill(' ', at, pos)
                        continue
                    }
                    source.startsWith("/*", pos) -> {
                        val end = source.indexOf("*/", pos + 2)
                        pos = if (end < 0) source.length else end + 2
                        statements.fill(' ', at, pos)
                        continue
                    }
                    ch == '\\' && pos + 1 < source.length && source[pos + 1] in "\r\n" -> {
                        pos += if (source.startsWith("\r\n", pos + 1)) 3 else 2
                        text.fill(' ', at, pos)
                        statements.fill(' ', at, pos)
                        continue
                    }
                    ch.isWhitespace() -> {
                        pos++
                        if (ch !in "\r\n" || hiddenNewlines.lastOrNull() == true) continue
                        afterValue = false
                    }
                    ch == '"' || ch == '\'' || source.startsWith("$/", pos) || ch == '/' && !afterValue -> {
                        literal(start, depth, expressions)
                        afterValue = true
                    }
                    Character.isJavaIdentifierStart(source.codePointAt(pos)) -> {
                        advanceIdentifier(inString = false)
                        val word = source.substring(at, pos)
                        afterValue = word !in nonValueKeywords
                        afterTry = word == "try"
                        continue
                    }
                    source.startsWith("++", pos) || source.startsWith("--", pos) -> {
                        pos += 2
                        afterValue = true
                    }
                    else -> {
                        when (ch) {
                            '(' -> hiddenNewlines.addLast(!afterTry)
                            '[' -> hiddenNewlines.addLast(true)
                            '{' -> { braces++; hiddenNewlines.addLast(false) }
                            '}' -> { braces--; hiddenNewlines.removeLastOrNull() }
                            ')', ']' -> hiddenNewlines.removeLastOrNull()
                        }
                        pos++
                        afterValue = ch.isDigit() || ch in ")]}"
                    }
                }
                afterTry = false
            }
            require(depth == 0 || pos < source.length) { "Unterminated Gradle interpolation" }
            return Fabric262GradleSource(source.substring(start, pos), GradleDslDialect.GROOVY,
                text.concatToString(start, pos), statements.concatToString(start, pos), expressions)
        }

        private fun literal(base: Int, depth: Int, expressions: MutableList<Expression>) {
            val start = pos
            val quote = source[pos]
            val dollarSlashy = quote == '$'
            val slashy = dollarSlashy || quote == '/'
            val end = when {
                dollarSlashy -> "/$"
                !slashy && source.startsWith(quote.toString().repeat(3), pos) -> quote.toString().repeat(3)
                else -> quote.toString()
            }
            pos += end.length
            while (pos < source.length) {
                when {
                    source.startsWith(end, pos) -> {
                        pos += end.length
                        if (slashy) {
                            text[start] = '\''
                            text.fill(' ', start + 1, pos - 1)
                            text[pos - 1] = '\''
                        }
                        return
                    }
                    dollarSlashy && source.startsWith("$$", pos) -> pos += 2
                    dollarSlashy && source.startsWith("$/$", pos) && source[pos - 1] != '$' -> pos += 3
                    dollarSlashy && source.startsWith("$/", pos) && !source.startsWith("$/$", pos) -> pos += 2
                    quote == '/' && source.startsWith("\\/", pos) -> pos += 2
                    !slashy && source[pos] == '\\' -> pos += if (source.startsWith("\r\n", pos + 1)) 3 else 2
                    quote != '\'' && source[pos] == '$' && source.startsWith("\${", pos) -> {
                        val at = pos
                        pos += 2
                        val body = code(depth + 1)
                        // Capture the child first. Only the surrounding string is opaque to its parent.
                        text.fill(' ', at + 2, pos)
                        pos++
                        expressions.add(Expression(start - base, GradleDslSpan(at - base, pos - base), body))
                    }
                    quote != '\'' && source[pos] == '$' && startsName(pos + 1) -> {
                        val at = pos++
                        advanceIdentifier(inString = true)
                        while (source.getOrNull(pos) == '.' && startsName(pos + 1)) {
                            pos++
                            advanceIdentifier(inString = true)
                        }
                        val path = source.substring(at + 1, pos)
                        expressions.add(Expression(start - base, GradleDslSpan(at - base, pos - base),
                            Fabric262GradleSource(path, GradleDslDialect.GROOVY, path, path)))
                    }
                    else -> pos++
                }
            }
            throw IllegalArgumentException("Unterminated Gradle string at $start")
        }

        private fun startsName(at: Int) = at < source.length && source[at] != '$' &&
            Character.isJavaIdentifierStart(source.codePointAt(at))

        private fun advanceIdentifier(inString: Boolean) {
            while (pos < source.length && (!inString || source[pos] != '$')) {
                val cp = source.codePointAt(pos)
                if (!Character.isJavaIdentifierPart(cp)) break
                pos += Character.charCount(cp)
            }
        }
    }
}
