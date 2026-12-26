package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.comments.BlockComment
import com.github.javaparser.ast.comments.Comment
import com.github.javaparser.ast.comments.LineComment
import com.github.javaparser.ast.comments.TraditionalJavadocComment
import com.github.javaparser.printer.DefaultPrettyPrinter
import com.github.javaparser.printer.DefaultPrettyPrinterVisitor
import com.github.javaparser.printer.configuration.DefaultPrinterConfiguration
import com.modporter.platforms.SourceMask
import java.util.Collections
import java.util.IdentityHashMap

/** Compare executable structure and comment contents independently of parser attachment. */
internal object Neo2612PrintedSource {
    private fun java25Parser() = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))

    fun reparseMethod(method: MethodDeclaration): MethodDeclaration {
        val parsed = java25Parser().parseMethodDeclaration(method.toString())
        check(parsed.isSuccessful) { "Cannot reprint ${method.nameAsString}: ${parsed.problems}" }
        return parsed.result.orElseThrow()
    }

    data class VerifiedPrint(val source: String, val movedComments: List<String>, val canonicalFormatting: Boolean)

    private fun canonicalSource(unit: CompilationUnit, visitComment: (Comment) -> Unit = {}): String =
        canonicalPrint(unit, null, visitComment)

    private fun canonicalPrint(node: com.github.javaparser.ast.Node, skipComment: Comment? = null, visitComment: (Comment) -> Unit = {}): String {
        val seen = Collections.newSetFromMap(IdentityHashMap<Comment, Boolean>())
        val ranges = mutableSetOf<String>()
        fun first(comment: Comment): Boolean =
            comment !== skipComment &&
                seen.add(comment) && (comment.range.isEmpty || ranges.add("${comment.range.orElseThrow()}|${comment.javaClass.simpleName}|${comment.content}"))
        val printer = DefaultPrettyPrinter({ configuration ->
            object : DefaultPrettyPrinterVisitor(configuration) {
                override fun visit(comment: TraditionalJavadocComment, argument: Void?) {
                    if (!first(comment)) return
                    visitComment(comment)
                    printer.println("/**${comment.content}*/")
                }

                override fun visit(comment: BlockComment, argument: Void?) {
                    if (!first(comment)) return
                    visitComment(comment)
                    printer.println("/*${comment.content}*/")
                }

                override fun visit(comment: LineComment, argument: Void?) {
                    if (!first(comment)) return
                    visitComment(comment)
                    printer.println("//${comment.content}")
                }
            }
        }, DefaultPrinterConfiguration())
        return printer.print(node)
    }

    /** Prefer the lexical layout. The canonical printer must pass the same AST and comment checks. */
    fun printVerified(unit: CompilationUnit, parser: JavaParser, preferCanonical: Boolean = false, lexical: () -> String): VerifiedPrint {
        fun checked(source: String, canonical: Boolean): VerifiedPrint {
            val (restored, moved) = restoreLostComments(unit, source, parser, canonical)
            verify(unit, restored, parser)
            return VerifiedPrint(restored, moved, canonical)
        }
        if (preferCanonical) return checked(canonicalSource(unit), true)
        return try {
            checked(lexical(), false)
        } catch (lexicalFailure: RuntimeException) {
            try {
                checked(canonicalSource(unit), true)
            } catch (canonicalFailure: RuntimeException) {
                throw IllegalArgumentException("${lexicalFailure.message}; canonical formatting also failed: ${canonicalFailure.message}", canonicalFailure)
            }
        }
    }

    /** Reprint a newly extended header while retaining the full lexical body; whole-unit verification still follows. */
    fun classHeader(type: com.github.javaparser.ast.body.ClassOrInterfaceDeclaration, printed: String): String {
        val lexical = com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.print(type)
        val at = printed.indexOf(lexical)
        require(at >= 0 && printed.indexOf(lexical, at + 1) < 0) { "Cannot identify a unique lexical class header for ${type.nameAsString}" }
        val keyword = Regex("\\b(?:class|interface)\\s+${Regex.escape(type.nameAsString)}\\b")
        fun start(text: String) = keyword.find(SourceMask.mask(text))?.range?.first
            ?: throw IllegalArgumentException("Cannot identify class keyword for ${type.nameAsString}")
        fun body(text: String, from: Int): Int {
            val masked = SourceMask.mask(text)
            var parentheses = 0; var angles = 0; var brackets = 0
            for (index in from until masked.length) when (masked[index]) {
                '(' -> parentheses++
                ')' -> parentheses--
                '[' -> brackets++
                ']' -> brackets--
                '<' -> if (parentheses == 0) angles++
                '>' -> if (parentheses == 0) angles--
                '{' -> if (parentheses == 0 && angles == 0 && brackets == 0) return index
            }
            throw IllegalArgumentException("Cannot identify class body for ${type.nameAsString}")
        }
        val canonical = type.clone().also { it.members.clear() }.toString()
        val oldStart = start(lexical)
        val newStart = start(canonical)
        return printed.substring(0, at + oldStart) + canonical.substring(newStart, body(canonical, newStart)) +
            printed.substring(at + body(lexical, oldStart))
    }
    /*
     * Lexical-printer facts the Java contracts must respect (probed with JavaParser 3.28.2):
     * - a line comment trailing an argument is attributed to that argument, but its text sits in the parent's text
     *   right before the next sibling. Removing that next sibling (NodeList.removeAt/remove, then re-adding the node
     *   elsewhere) deletes the comment from the printed output while the planned AST keeps it, so verification fails;
     * - replacing a node in place (node.replace(placeholder); placeholder.replace(newNode)) keeps the neighbouring
     *   tokens and comments;
     * - adding or removing a comment through the observer after such losses can corrupt the parent's text.
     * So a rewrite that moves an existing node into a new wrapper replaces it in place instead of removing it.
     *
     * The printer also drops the comment textually right before a replaced or removed node even when the parser
     * attributes it to the previous sibling (`List.of(), // reason` before a rewritten next argument). Such a lost
     * comment is restored by [restoreLostComments] rather than through the observer.
     */

    /**
     * A planned anonymous class creation (`new T(args) { body }`) as a lexically preserved node. The printer does not
     * observe a replaced creation type, and reparsing the whole creation from its pretty-printed text drops comments
     * and layout of the body. Instead the creation's own lexical text (which already carries every rewrite inside its
     * arguments and body) keeps everything after the header, the header gets the planned type, and the reparsed node is
     * registered with the lexical printer so its body prints verbatim. Returns null for any other shape (a qualified
     * `outer.new`, explicit constructor type arguments, or a header that is not `new <type>`); callers reprint those
     * as before, and the printed-source verification fails closed if a print still differs from the plan.
     */
    fun anonymousCreation(expression: com.github.javaparser.ast.expr.Expression): com.github.javaparser.ast.expr.Expression? {
        val creation = expression as? com.github.javaparser.ast.expr.ObjectCreationExpr ?: return null
        if (!creation.anonymousClassBody.isPresent || creation.scope.isPresent || creation.typeArguments.isPresent) return null
        val text = runCatching {
            com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.print(creation)
        }.getOrNull() ?: return null
        val open = text.indexOf('(')
        if (open < 0 || !anonymousHeader.matches(text.substring(0, open))) return null
        val planned = "new " + creation.type.toString() + text.substring(open)
        val parsed = java25Parser().parseExpression<com.github.javaparser.ast.expr.Expression>(planned)
        if (!parsed.isSuccessful || !parsed.result.isPresent) return null
        return com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.setup(parsed.result.orElseThrow())
    }
    private val anonymousHeader = Regex("""new\s+[\p{L}\p{N}_$.<>?,\s\[\]]+""")

    /** Comments as the verification counts them: one per lexical comment, keyed by kind and content. */
    private fun commentKeys(value: CompilationUnit, emitted: List<Comment> = emptyList()): List<Pair<String, Comment>> {
        val ranges = mutableSetOf<String>()
        val seen = Collections.newSetFromMap(IdentityHashMap<Comment, Boolean>())
        return (listOfNotNull(value.comment.orElse(null)) + value.allContainedComments + emitted).filter {
            seen.add(it) && (it.range.isEmpty || ranges.add("${it.range.orElseThrow()}|${it.javaClass.simpleName}|${it.content}"))
        }.map { (it.javaClass.simpleName + ":" + it.content) to it }
    }

    /**
     * Re-inserts each planned comment the lexical printer lost, unchanged in kind and content, as its own line right
     * before the statement (or member declaration) that holds its node. The statement's printed text must occur exactly
     * once in the output; otherwise the comment cannot be placed and the caller's verification fails closed. Returns
     * the printed text and one description per moved comment for the migration report.
     */
    fun restoreLostComments(unit: CompilationUnit, printed: String, parser: JavaParser, canonical: Boolean = false): Pair<String, List<String>> {
        val reparsed = parser.parse(printed).result.orElse(null) ?: return printed to emptyList()
        val remaining = commentKeys(reparsed).groupingBy { it.first }.eachCount().toMutableMap()
        val lost = commentKeys(unit).filter { (key, _) ->
            val left = remaining[key] ?: 0
            if (left > 0) { remaining[key] = left - 1; false } else true
        }
        var text = printed
        val moved = mutableListOf<String>()
        for ((_, comment) in lost) {
            fun unplaceable(reason: String): Nothing =
                throw IllegalArgumentException("The printer lost the comment '${comment.content.trim().take(60)}' and it cannot be restored: $reason")
            if (comment is com.github.javaparser.ast.comments.JavadocComment) unplaceable("a Javadoc comment belongs to its declaration")
            val anchor = comment.commentedNode.orElse(null) ?: comment.parentNode.orElse(null) ?: unplaceable("it has no anchor node")
            // The nearest enclosing statement or member declaration printed exactly once (a lambda's synthetic
            // expression statement, for example, never appears in the output as such).
            val candidates = generateSequence(anchor) { it.parentNode.orElse(null) }.filter {
                (it is com.github.javaparser.ast.stmt.Statement && it !is com.github.javaparser.ast.stmt.BlockStmt) ||
                    it is com.github.javaparser.ast.body.BodyDeclaration<*>
            }
            var placed: Triple<com.github.javaparser.ast.Node, Int, String>? = null
            if (!canonical) {
                for (candidate in candidates) {
                    val candidateText = com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.print(candidate)
                    val found = text.indexOf(candidateText)
                    if (candidateText.isBlank() || found < 0) continue
                    if (text.indexOf(candidateText, found + 1) >= 0) unplaceable("the printed ${candidate.javaClass.simpleName} occurs more than once")
                    placed = Triple(candidate, found, candidateText)
                    break
                }
            } else {
                val textLines = mutableListOf<Triple<Int, String, String>>()
                var pos = 0
                while (pos <= text.length) {
                    val nl = text.indexOf('\n', pos)
                    val lineEnd = if (nl < 0) text.length else nl
                    val raw = text.substring(pos, lineEnd).trimEnd('\r')
                    val lineIndent = raw.takeWhile { it == ' ' || it == '\t' }
                    textLines += Triple(pos, lineIndent, raw.substring(lineIndent.length).trimEnd())
                    if (nl < 0) break
                    pos = nl + 1
                }
                for (candidate in candidates) {
                    val candidateText = canonicalPrint(candidate, skipComment = comment).trimEnd('\r', '\n')
                    if (candidateText.isBlank()) continue
                    val candLines = candidateText.lines().map { it.trimEnd('\r').trimEnd() }
                    val matches = mutableListOf<Int>()
                    for (i in 0..(textLines.size - candLines.size)) {
                        val baseIndent = textLines[i].second
                        val ok = candLines.indices.all { k ->
                            val expectedLine = candLines[k]
                            val (_, actualIndent, actualContent) = textLines[i + k]
                            if (expectedLine.isEmpty()) actualContent.isEmpty()
                            else actualIndent + actualContent == baseIndent + expectedLine
                        }
                        if (ok) matches += i
                    }
                    if (matches.isEmpty()) continue
                    if (matches.size > 1) unplaceable("the printed ${candidate.javaClass.simpleName} occurs more than once")
                    val idx = matches.single()
                    placed = Triple(candidate, textLines[idx].first + textLines[idx].second.length, candidateText)
                    break
                }
            }
            val (_, at, holderText) = placed ?: unplaceable("no enclosing statement or member declaration is found in the output")
            val lineStart = text.lastIndexOf('\n', at - 1) + 1
            val indent = text.substring(lineStart, at).takeWhile { it == ' ' || it == '\t' }
            val rendered = when (comment) {
                is com.github.javaparser.ast.comments.LineComment -> "//" + comment.content
                else -> "/*" + comment.content + "*/"
            }
            text = text.substring(0, at) + rendered + "\n" + indent + text.substring(at)
            moved += "${rendered.trim()} (moved before: ${holderText.lineSequence().first().trim().take(80)})"
        }
        return text to moved
    }

    fun verify(unit: CompilationUnit, printed: String, parser: JavaParser) {
        val reparsed = parser.parse(printed)
        require(reparsed.isSuccessful) {
            "Printed target does not parse as Java 25: ${reparsed.problems.firstOrNull()?.let { problem ->
                problem.location.flatMap { it.begin.range }.map { "line ${it.begin.line}: " }.orElse("") + problem.message.lineSequence().first() }}"
        }
        // Canonical parsing normalizes empty optional constructor containers.
        // The typed visitor reaches retained comments that a rewritten node's generic child list may miss.
        val emitted = mutableListOf<Comment>()
        val canonical = canonicalSource(unit) { emitted += it }
        val planned = parser.parse(canonical)
        require(planned.isSuccessful) { "Planned target does not parse as Java 25" }
        val expected = planned.result.orElseThrow()
        val actual = reparsed.result.orElseThrow()
        // Field variable types can be phantom nodes outside child traversal.
        // Reparse comment-masked Java so those nodes cannot retain attachments.
        fun structure(value: String) = parser.parse(SourceMask.mask(value, literals = false)).let {
            require(it.isSuccessful) { "Comment-masked target does not parse" }
            it.result.orElseThrow()
        }
        val plannedComments = commentKeys(unit, emitted).groupingBy { it.first }.eachCount()
        val printedComments = commentKeys(actual).groupingBy { it.first }.eachCount()
        require(structure(canonical) == structure(printed) && plannedComments == printedComments) {
            val expectedLines = expected.toString().lines()
            val actualLines = actual.toString().lines()
            val index = (0 until maxOf(expectedLines.size, actualLines.size))
                .firstOrNull { expectedLines.getOrNull(it) != actualLines.getOrNull(it) }
            val changedComments = (plannedComments.keys + printedComments.keys).filter { plannedComments[it] != printedComments[it] }
                .take(3).joinToString("; ") { key -> "${key.take(85)} (${plannedComments[key] ?: 0} planned, ${printedComments[key] ?: 0} printed)" }
            "Printed target differs from the planned AST or comment contents; source was not changed. " +
                if (index == null) "Comment readback: $changedComments" else
                    "First canonical difference at ${index + 1}: expected=${expectedLines.getOrNull(index)}; printed=${actualLines.getOrNull(index)}"
        }
    }
}
