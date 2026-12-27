package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.SimpleName

/**
 * Java 22+ permits unused lambda parameters spelled '_' (even several
 * in one list). The 1.21.1 toolchain is Java 21 without preview flags.
 * Keep the original target context, evaluation order, expression and throws.
 * References, locals, patterns, resources, catches and explicitly typed slots do not qualify.
 * Verify exact token identity and every Java 21 diagnostic before writing.
 * Debug-local names, generated lambda method names, serialized forms and
 * processor observations are outside this source-level guarantee.
 */
internal object NeoBackportUnnamedLambda {
    private val candidate = Regex("""(?<!\p{javaJavaIdentifierPart})_(?!\p{javaJavaIdentifierPart})""")
    private const val REASON = "'_' is a reserved keyword."

    fun lower(source: String, report: (Int, String) -> Unit = { _, _ -> }): String {
        if (!candidate.containsMatchIn(source)) return source
        require(source.length <= 1_048_576) { "Unbounded Java source with possible unnamed bindings" }
        val parser = JavaParser(ParserConfiguration().setTabSize(1)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        val parsed = parser.parse(source)
        // This includes underscores confined to strings, documentation,
        // text blocks and comments. Never recover a partially parsed tree.
        if (parsed.isSuccessful) return source
        if (parsed.problems.none { it.message == REASON } &&
            !candidate.containsMatchIn(com.modporter.platforms.SourceMask.mask(source))) return source
        require(parsed.problems.size in 1..4096 && parsed.problems.all { it.message == REASON } &&
            "\\u" !in source && source.codePoints().noneMatch(Character::isIdentifierIgnorable)) {
            "Ambiguous unnamed parameter or unrelated Java syntax"
        }
        val unit = parsed.result.orElseThrow()
        val slots = unit.findAll(SimpleName::class.java).filter { it.identifier == "_" }
        val positions = slots.map { name ->
            require(discard(name)) { "Expected an inferred unused lambda parameter" }
            name.range.orElseThrow()
        }.toSet()
        val diagnostics = parsed.problems.map {
            val location = it.location.orElseThrow()
            require(location.begin.text == "_" && location.end.text == "_") { "Unresolved unnamed binding syntax" }
            location.toRange().orElseThrow()
        }
        require(positions.size == slots.size && positions.size == diagnostics.size && positions == diagnostics.toSet()) {
            "Unaccounted unnamed Java token"
        }

        // Require exact token round-trip, including tabs, CRLF and comments.
        // Avoid shadowing a captured variable or even a reference in a nested
        // scope. Java-ignorable characters and Unicode escapes were excluded.
        val tokens = unit.tokenRange.orElseThrow()
        val used = tokens.mapTo(hashSetOf()) { it.text }
        var next = 0
        val emitted = hashSetOf<String>()
        var offset = 0
        val out = buildString {
            for (token in tokens) {
                require(source.startsWith(token.text, offset)) { "Java token position drift" }
                offset += token.text.length
                if (token.text == "_") {
                    require(token.range.orElseThrow() in positions) { "Unowned underscore token" }
                    var fresh: String
                    do { fresh = "modporterUnused" + next++ } while (!used.add(fresh))
                    report(token.range.orElseThrow().begin.line, fresh)
                    emitted += fresh
                    append(fresh)
                } else append(token.text)
            }
        }
        require(offset == source.length && emitted.size == slots.size) { "Incomplete unnamed binding proof" }
        checkNames(parser, out, emitted)
        return out
    }

    private fun discard(name: SimpleName): Boolean {
        val parent = name.parentNode.orElse(null)
        return when (parent) {
            is Parameter -> {
                val lambda = parent.parentNode.orElse(null) as? LambdaExpr ?: return false
                parent.name === name && lambda.parameters.all { it.type.isUnknownType &&
                    it.annotations.isEmpty() && it.modifiers.isEmpty() && !it.isVarArgs }
            }
            else -> false
        }
    }

    private fun checkNames(parser: JavaParser, source: String, emitted: Set<String>) {
        val parsed = parser.parse(source)
        require(parsed.isSuccessful) { "Named source does not reparse as Java 21" }
        val names = parsed.result.orElseThrow().findAll(SimpleName::class.java).filter { it.identifier in emitted }
        require(names.size == emitted.size && names.map { it.identifier }.toSet() == emitted &&
            names.all(::discard)) { "Generated name is missing, captured or not a discarded binding" }
    }
}
