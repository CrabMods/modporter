package com.modporter.rules.fabric2612to262

import com.modporter.core.pipeline.GradleDslDialect
import com.modporter.core.pipeline.GradleDslParser
import com.modporter.core.pipeline.GradleDslToken
import com.modporter.core.pipeline.GradleDslTokenKind

/** Both views retain the original offsets. Only the parser sees placeholders for slashy literals. */
internal class Fabric262GradleSource private constructor(
    val original: String,
    val dialect: GradleDslDialect,
    val text: String,
    val statements: String,
    private val interpolatedSlashy: Boolean,
) {
    val document by lazy { GradleDslParser.parse(text, dialect) }
    val code by lazy { document.tokens.filterNot { it.isTrivia || it.kind == GradleDslTokenKind.NEWLINE } }

    fun isSlashy(token: GradleDslToken) =
        token.kind == GradleDslTokenKind.STRING && original[token.startOffset] == '/'

    // Braced interpolation stops scanning. Short $name forms survive only in the original.
    fun hasSlashyInterpolation(token: GradleDslToken) = isSlashy(token) &&
        (token.startOffset + 1 until token.endOffset - 1).any {
            original[it] == '$' && Character.isJavaIdentifierStart(original.codePointAt(it + 1))
        }

    fun checkedStatements(): String {
        require(!interpolatedSlashy) { "Unproven Gradle dependency addition in slashy interpolation" }
        return statements
    }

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

        private fun endsValue(token: GradleDslToken) = when (token.kind) {
            GradleDslTokenKind.IDENTIFIER -> token.text !in nonValueKeywords
            GradleDslTokenKind.NUMBER, GradleDslTokenKind.STRING, GradleDslTokenKind.RBRACE,
            GradleDslTokenKind.RBRACKET, GradleDslTokenKind.RPAREN -> true
            else -> token.text == "++" || token.text == "--"
        }

        fun scan(source: String, dialect: GradleDslDialect): Fabric262GradleSource {
            if (dialect != GradleDslDialect.GROOVY) {
                return Fabric262GradleSource(source, dialect, source,
                    GradleDslParser.maskCode(source, dialect, maskStrings = false), false)
            }
            val text = source.toCharArray()
            val statements = source.toCharArray()
            val hiddenNewlines = ArrayDeque<Boolean>()
            var afterValue = false
            var afterTry = false
            var offset = 0
            var tokens = GradleDslParser.lex(source, dialect).first.iterator()
            while (tokens.hasNext()) {
                val token = tokens.next()
                val start = offset + token.startOffset
                val end = offset + token.endOffset
                if (token.isTrivia) {
                    // A block comment is one gap, even across lines. Line terminators
                    // outside comments are separate tokens. Pad to preserve edit offsets.
                    statements.fill(' ', start, end)
                    continue
                }
                if (token.text == "\\" && end < source.length && source[end] in "\r\n") {
                    val newline = tokens.next()
                    val after = offset + newline.endOffset
                    text.fill(' ', start, after)
                    statements.fill(' ', start, after)
                    continue
                }
                when (token.text) {
                    "(" -> hiddenNewlines.addLast(!afterTry)
                    "[" -> hiddenNewlines.addLast(true)
                    "{" -> hiddenNewlines.addLast(false)
                    ")", "]", "}" -> hiddenNewlines.removeLastOrNull()
                }
                if (token.kind == GradleDslTokenKind.NEWLINE && hiddenNewlines.lastOrNull() == true) continue
                afterTry = token.text == "try"
                if (source[start] == '/' && !afterValue) {
                    var close = start + 1
                    while (close < source.length && source[close] != '/') {
                        if (source.startsWith("\${", close)) {
                            // Never hide executable interpolation, even if its expression contains slashes.
                            return Fabric262GradleSource(source, dialect, String(text), String(statements), true)
                        }
                        close += if (source.startsWith("\\/", close)) 2 else 1
                    }
                    if (close < source.length) {
                        text[start] = '\''
                        text.fill(' ', start + 1, close)
                        text[close] = '\''
                        afterValue = true
                        // A quote or comment inside a slashy can swallow tokens beyond its delimiter.
                        // Resume at the exact boundary in that case.
                        var through = end
                        while (through <= close && tokens.hasNext()) through = offset + tokens.next().endOffset
                        if (through > close + 1) {
                            offset = close + 1
                            tokens = GradleDslParser.lex(source.substring(offset), dialect).first.iterator()
                        }
                        continue
                    }
                }
                afterValue = endsValue(token)
            }
            return Fabric262GradleSource(source, dialect, String(text), String(statements), false)
        }
    }
}
