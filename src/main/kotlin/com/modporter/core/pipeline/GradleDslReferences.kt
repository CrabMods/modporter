package com.modporter.core.pipeline

/** A syntactic reference, never the result of executing a provider, a project or a catalog. */
data class GradleDslReference(val kind: Kind, val key: String, val span: GradleDslSpan) {
    enum class Kind { LITERAL, GRADLE_PROPERTY, FIND_PROPERTY, EXTRA, CATALOG_VERSION, CATALOG_PLUGIN }
}

/** Read exactly one supported expression. Reject computed names, defaults and unconsumed suffixes. */
fun GradleDslDocument.versionReference(span: GradleDslSpan): GradleDslReference {
    requireBalanced()
    val parts = tokens.filter {
        it.startOffset >= span.startOffset && it.endOffset <= span.endOffset &&
            !it.isTrivia && it.kind != GradleDslTokenKind.NEWLINE
    }
    require(parts.firstOrNull()?.startOffset == span.startOffset && parts.lastOrNull()?.endOffset == span.endOffset) {
        "Invalid version expression boundaries at ${span.startOffset}"
    }
    val input = GradleDslInput(parts, dialect)
    return input.reference().also { input.requireEnd() }
}

/** Only direct, named definitions in this script count. The returned spans still require interpretation. */
fun GradleDslDocument.extraProperties(): Map<String, GradleDslSpan> {
    requireBalanced()
    val result = mutableMapOf<String, GradleDslSpan>()
    for (s in assignments()) {
        val lhs = s.tokens.takeWhile { it.kind != GradleDslTokenKind.ASSIGN }
        val key = when {
            s.ownerChain == listOf("ext") || s.ownerChain == listOf("extra") ->
                lhs.singleOrNull()?.takeIf { it.kind == GradleDslTokenKind.IDENTIFIER }?.text ?: continue
            s.ownerChain.isEmpty() && lhs.first().text in setOf("ext", "extra") -> {
                val input = GradleDslInput(lhs, dialect)
                input.reference().also { input.requireEnd() }.key
            }
            else -> continue
        }
        val value = requireNotNull(s.assignmentValueSpan) { "Missing value for extra '$key' at ${s.startOffset}" }
        require(s.trailingBlock == null && result.put(key, value) == null) {
            "Ambiguous extra '$key' at ${s.startOffset}"
        }
    }
    return result
}

/** Small token cursor shared by the expression reader and the plugin request grammar. */
internal class GradleDslInput(private val tokens: List<GradleDslToken>, val dialect: GradleDslDialect) {
    private var pos = 0
    val next get() = tokens.getOrNull(pos)?.text
    val end get() = tokens[pos - 1].endOffset
    val offset get() = tokens.getOrNull(pos)?.startOffset ?: tokens.lastOrNull()?.endOffset ?: 0

    fun take(text: String): Boolean {
        if (next != text) return false
        pos++
        return true
    }

    fun expect(text: String) = require(take(text)) { "Expected '$text' at $offset" }
    fun requireEnd() = require(next == null) { "Unexpected '$next' at $offset" }

    private fun name(): String {
        val token = tokens.getOrNull(pos)
        require(token != null && token.kind == GradleDslTokenKind.IDENTIFIER) { "Expected identifier at $offset" }
        pos++
        return token.text
    }

    fun literal(): String {
        val token = requireNotNull(tokens.getOrNull(pos)) { "Missing string at $offset" }
        val value = token.unquotedLiteralOrNull(dialect)
        require(!value.isNullOrBlank() && (dialect != GradleDslDialect.KOTLIN ||
            token.quoteStyle == GradleStringQuoteStyle.DOUBLE || token.quoteStyle == GradleStringQuoteStyle.TRIPLE_DOUBLE)) {
            "Expected non-interpolated string at $offset"
        }
        pos++
        return value
    }

    fun reference(): GradleDslReference {
        val start = offset
        val kind: GradleDslReference.Kind
        val key: String
        when (next) {
            "providers", "findProperty", "project" -> {
                if (take("providers")) {
                    kind = GradleDslReference.Kind.GRADLE_PROPERTY
                    expect(".")
                    expect("gradleProperty")
                } else {
                    kind = GradleDslReference.Kind.FIND_PROPERTY
                    if (take("project")) expect(".")
                    expect("findProperty")
                }
                expect("(")
                key = literal()
                expect(")")
                if (kind == GradleDslReference.Kind.GRADLE_PROPERTY && take(".")) readGet()
            }
            "extra", "ext" -> {
                kind = GradleDslReference.Kind.EXTRA
                pos++
                key = if (take(".")) name() else {
                    expect("[")
                    literal().also { expect("]") }
                }
            }
            "libs" -> {
                pos++
                expect(".")
                kind = if (take("plugins")) GradleDslReference.Kind.CATALOG_PLUGIN else {
                    expect("versions")
                    GradleDslReference.Kind.CATALOG_VERSION
                }
                expect(".")
                val parts = mutableListOf(name())
                while (take(".")) {
                    if (next == "get" && tokens.getOrNull(pos + 1)?.text == "(") {
                        readGet()
                        break
                    }
                    parts += name()
                }
                key = parts.joinToString(".")
            }
            else -> {
                kind = GradleDslReference.Kind.LITERAL
                key = literal()
            }
        }
        return GradleDslReference(kind, key, GradleDslSpan(start, end))
    }

    private fun readGet() {
        expect("get")
        expect("(")
        expect(")")
    }
}
