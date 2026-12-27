package com.modporter.rules.forge1192to1182

import com.modporter.core.pipeline.OwnedPaths
import com.modporter.core.pipeline.ProjectRefusal
import com.modporter.platforms.SourceMask
import org.codehaus.groovy.ast.ASTNode
import org.codehaus.groovy.ast.CodeVisitorSupport
import org.codehaus.groovy.ast.expr.BinaryExpression
import org.codehaus.groovy.ast.expr.ClosureExpression
import org.codehaus.groovy.ast.expr.ConstantExpression
import org.codehaus.groovy.ast.expr.Expression
import org.codehaus.groovy.ast.expr.GStringExpression
import org.codehaus.groovy.ast.expr.ListExpression
import org.codehaus.groovy.ast.expr.MethodCallExpression
import org.codehaus.groovy.ast.expr.TupleExpression
import org.codehaus.groovy.ast.stmt.ExpressionStatement
import org.codehaus.groovy.control.SourceUnit
import java.nio.file.Path

/** Stop at Groovy's conversion phase. Never compile, evaluate, resolve imports or run AST transforms. */
internal class Forge1192BuildSyntax(private val text: String) {
    private val module = try {
        SourceUnit.create("build.gradle", text).run {
            parse()
            completePhase()
            nextPhase()
            convert()
            getAST()
        }
    } catch (_: Exception) {
        throw ProjectRefusal("Cannot establish Groovy build structure")
    }
    private val lines = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
    private fun span(node: ASTNode): IntRange {
        val start = lines[node.lineNumber - 1] + node.columnNumber - 1
        val end = lines[node.lastLineNumber - 1] + node.lastColumnNumber - 1
        require(start in text.indices && end in (start + 1)..text.length)
        return start until end
    }

    private fun arguments(call: MethodCallExpression) =
        (call.arguments as? TupleExpression)?.expressions.orEmpty()

    fun accessTransformers(project: Path): Set<Path> {
        val paths = linkedSetOf<Path>()
        val seen = mutableSetOf<Int>()
        fun literal(value: Expression): String {
            val raw = (value as? ConstantExpression)?.value as? String
                ?: throw ProjectRefusal("Dynamic project path refused")
            OwnedPaths.resolve(project, raw)
            return raw
        }
        fun checkRoots(value: Expression) {
            when (value) {
                is ListExpression -> value.expressions.forEach(::checkRoots)
                is TupleExpression -> value.expressions.forEach(::checkRoots)
                else -> literal(value)
            }
        }
        val sourceMethods = setOf("srcDir", "srcDirs", "setSrcDirs")
        module.statementBlock.visit(object : CodeVisitorSupport() {
            override fun visitBinaryExpression(expression: BinaryExpression) {
                val left = expression.leftExpression
                val key = left.text.substringAfterLast('.')
                if (key == "accessTransformer") {
                    val call = expression.rightExpression as? MethodCallExpression
                    if (expression.operation.text != "=" || call == null || !call.isImplicitThis ||
                        call.methodAsString != "file" || arguments(call).size != 1) {
                        throw ProjectRefusal("Expected accessTransformer = file('relative/path')")
                    }
                    val value = literal(arguments(call).single())
                    paths.add(OwnedPaths.resolve(project, value))
                    seen.add(text.lastIndexOf(key, span(left).last))
                } else if (key == "projectDir") {
                    throw ProjectRefusal("Remapped module directories require an explicit project layout")
                } else if (key in sourceMethods) {
                    checkRoots(expression.rightExpression)
                }
                super.visitBinaryExpression(expression)
            }

            override fun visitMethodCallExpression(call: MethodCallExpression) {
                if (call.methodAsString in sourceMethods) checkRoots(call.arguments)
                super.visitMethodCallExpression(call)
            }
        })
        for (match in Regex("""\baccessTransformer\b""").findAll(SourceMask.mask(text))) {
            if (match.range.first !in seen) throw ProjectRefusal("Unproved accessTransformer declaration")
        }
        return paths
    }

    /** Retire only standalone implicit-receiver publishing blocks whose plugins are also retired. */
    fun rewrite(rewriteCode: (String) -> String): String {
        val edits = mutableListOf<Pair<IntRange, String>>()
        val literals = linkedMapOf<String, String>()
        val marker = "__MODPORTER_LITERAL_"
        require(marker !in text)
        val top = module.statementBlock.statements.mapNotNull {
            (it as? ExpressionStatement)?.expression as? MethodCallExpression
        }.filter { it.isImplicitThis }
        val applied = top.filter { it.methodAsString == "apply" }.map { text.substring(span(it)) }
        val remote = applied.any { Regex("""^apply\s+from\s*:\s*['"]https?://""").containsMatchIn(it) }
        val plugins = mutableSetOf<String>()
        for (apply in applied) {
            Regex("""apply\s+plugin\s*:\s*['"]([\w.-]+)['"]""").matchEntire(apply)?.let { plugins += it.groupValues[1] }
        }
        for (call in top.filter { it.methodAsString == "plugins" }) {
            val closure = arguments(call).singleOrNull() as? ClosureExpression ?: continue
            val body = closure.code as? org.codehaus.groovy.ast.stmt.BlockStatement ?: continue
            for (statement in body.statements) {
                val expression = (statement as? ExpressionStatement)?.expression as? MethodCallExpression ?: continue
                val raw = text.substring(span(expression))
                Regex("""id\s*\(?\s*['"]([\w.-]+)['"]\s*\)?(?:\s+version\s+['"][^'"]+['"])?""")
                    .matchEntire(raw)?.let { plugins += it.groupValues[1] }
            }
        }
        val retired = buildSet {
            if ("maven" in plugins) add("uploadArchives")
            if (!remote && "com.modrinth.minotaur" in plugins) add("modrinth")
            if (!remote && ("com.matthewprenger.cursegradle" in plugins || "net.darkhax.curseforgegradle" in plugins)) {
                add("curseforge")
            }
        }
        val blocks = mutableListOf<IntRange>()
        for (call in top) {
            val name = call.methodAsString ?: continue
            if (name !in retired || !call.isImplicitThis || arguments(call).singleOrNull() !is ClosureExpression) continue
            val range = span(call)
            val source = text.substring(range)
            if (!Regex("""^$name[ \t]*\{""").containsMatchIn(source) || !source.endsWith('}')) {
                throw ProjectRefusal("Ambiguous publishing block extent")
            }
            blocks.add(range)
        }
        fun protect(node: ASTNode) {
            val range = span(node)
            val token = marker + literals.size + "__"
            literals[token] = text.substring(range)
            edits.add(range to token)
        }
        val visitor = object : CodeVisitorSupport() {
            override fun visitConstantExpression(expression: ConstantExpression) {
                if (expression.lastLineNumber > expression.lineNumber) protect(expression)
            }
            override fun visitGStringExpression(expression: GStringExpression) {
                if (expression.lastLineNumber > expression.lineNumber) protect(expression)
            }
            override fun visitMethodCallExpression(call: MethodCallExpression) {
                if (call.methodAsString in setOf("uploadArchives", "modrinth", "curseforge") &&
                    arguments(call).any { it is ClosureExpression }) {
                    if (span(call) !in blocks) protect(call)
                    return
                }
                super.visitMethodCallExpression(call)
            }
        }
        module.statementBlock.visit(visitor)
        module.methods.forEach { it.code?.visit(visitor) }
        val changes = (edits + blocks.map { it to "" }).sortedByDescending { it.first.first }
        var end = text.length
        val masked = changes.fold(text) { out, (range, replacement) ->
            if (range.last >= end) throw ProjectRefusal("Ambiguous build edit spans")
            end = range.first
            out.replaceRange(range, replacement)
        }
        var result = rewriteCode(masked)
        for ((token, value) in literals) {
            if (token !in result) throw ProjectRefusal("Build rewrite crossed a protected block or string")
            result = result.replace(token, value)
        }
        if (result != text) Forge1192BuildSyntax(result)
        return result
    }
}
