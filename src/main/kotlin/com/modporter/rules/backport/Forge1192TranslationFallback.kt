package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * Both native translation factories select the ordinary key lookup when the
 * fallback is null. The no-args and Object... overloads correspond separately.
 * Remove just the literal and its leading comma: the key and any argument
 * expressions (including an explicitly supplied array) stay exactly in place.
 * A computed fallback is evaluated even if the translation is available.
 */
internal object Forge1192TranslationFallback : Pass {
    override val name = "Forge 1.19.2 translation fallbacks"
    override val order = 109
    private const val ID = "forge1192-null-translation-fallback"
    override val registeredRuleIds = setOf(ID)

    private const val CHAT = "net.minecraft.network.chat"
    private const val COMPONENT = "$CHAT.Component"
    private const val FACTORY = "translatableWithFallback"
    private const val TARGET = "translatable"
    private const val VALUE = "Forge 1.19.2 has no fallback translation overload; preserve the fallback expression and its evaluation"
    private const val SHADOW = "A project declaration or extension may change the translation factory binding"
    private const val OWNER = "Translation factory owner, arguments or invocation shape cannot be proven"
    private const val GRAPH = "Complete Java context is required for translation factory binding"
    private const val TRIVIA = "Cannot remove the literal fallback without disturbing source trivia"
    private val native = setOf(
        COMPONENT, "$CHAT.MutableComponent", "$CHAT.ComponentContents",
        "$CHAT.contents.TranslatableContents", "net.minecraft.locale.Language"
    )
    private val heads = setOf("net", "Component")
    private val removable = Regex("""[ \t]*,[ \t]*null""")

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private data class Site(val line: Int, val reason: String? = null, val call: MethodCallExpr? = null)
    private data class Edit(val at: Int, val old: String, val new: String, val line: Int)

    private fun line(node: Node) = node.begin.orElse(null)?.line ?: 1

    private fun spelling(scope: Expression): String? = when (scope) {
        is NameExpr -> scope.nameAsString
        is FieldAccessExpr -> spelling(scope.scope)?.let { it + "." + scope.nameAsString }
        is TypeExpr -> (scope.type as? ClassOrInterfaceType)?.nameWithScope
        else -> null
    }

    private fun sites(unit: CompilationUnit): List<Site> {
        val named = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == COMPONENT }
        val star = unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == CHAT }
        val staticStar = unit.imports.any { it.isStatic && it.isAsterisk && it.nameAsString == COMPONENT }
        fun plausible(owner: String?) = owner == COMPONENT || (owner == "Component" && (named || star))
        val found = mutableListOf<Site>()
        for (entry in unit.imports) {
            if (entry.isStatic && !entry.isAsterisk && entry.nameAsString == "$COMPONENT.$FACTORY") {
                found += Site(line(entry), OWNER)
            }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (reference.identifier == FACTORY && plausible(spelling(reference.scope))) {
                found += Site(line(reference), OWNER)
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != FACTORY) continue
            val scope = call.scope.orElse(null)
            if (scope == null) {
                if (staticStar) found += Site(line(call), OWNER)
                continue
            }
            val owner = spelling(scope)
            if (!plausible(owner)) continue
            val problem = when {
                call.typeArguments.isPresent || call.arguments.size < 2 -> OWNER
                call.arguments[1] !is NullLiteralExpr -> VALUE
                owner == "Component" && !named -> OWNER
                else -> null
            }
            found += Site(line(call), problem, call)
        }
        return found
    }

    private fun ambiguous(unit: CompilationUnit): Boolean =
        unit.imports.any { !it.isAsterisk && it.name.identifier in heads && it.nameAsString != COMPONENT } ||
            unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in heads } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in heads } ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString in heads } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString in heads } ||
            unit.findAll(TypePatternExpr::class.java).any { it.nameAsString in heads }

    private fun direct(unit: CompilationUnit): Boolean {
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        return !type.isInterface && type.extendedTypes.isEmpty() && type.implementedTypes.isEmpty() &&
            unit.imports.none { it.isStatic || it.isAsterisk } &&
            unit.findAll(TypeDeclaration::class.java).size == 1 &&
            unit.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent }
    }

    private fun shadowed(units: Collection<CompilationUnit>, packages: Set<String>): Boolean =
        units.any { unit ->
            val pkg = unit.packageDeclaration.orElse(null)?.nameAsString.orEmpty()
            (pkg in packages && unit.types.any { it.nameAsString in heads }) ||
                unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" }
        }

    private fun edits(text: String, calls: List<Site>): List<Edit>? {
        val starts = mutableListOf(0)
        for ((i, ch) in text.withIndex()) if (ch == '\n') starts += i + 1
        fun offset(node: Node, end: Boolean = false): Int? {
            val pos = (if (end) node.end else node.begin).orElse(null) ?: return null
            val base = starts.getOrNull(pos.line - 1) ?: return null
            return (base + pos.column - if (end) 0 else 1).takeIf { it in 0..text.length }
        }
        val result = mutableListOf<Edit>()
        for (site in calls) {
            val call = site.call ?: return null
            val nameAt = offset(call.name) ?: return null
            if (!text.startsWith(FACTORY, nameAt)) return null
            val start = offset(call.arguments[0], true) ?: return null
            val stop = offset(call.arguments[1], true) ?: return null
            if (start >= stop) return null
            val old = text.substring(start, stop)
            if (!removable.matches(old)) return null
            result += Edit(nameAt, FACTORY, TARGET, line(call.name))
            result += Edit(start, old, "", line(call.arguments[1]))
        }
        return result.sortedByDescending { it.at }
    }

    private fun run(root: Path, write: Boolean): PassResult {
        val input = Forge1192JavaSources.readSources(root)
        fun failure(file: Path, line: Int, why: String) =
            PassResult(name, emptyList(), refusals = listOf(RuleRefusal(ID, file, line, why)))
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1).setPreprocessUnicodeEscapes(true))
        fun parse(text: String): CompilationUnit? {
            val result = parser.parse(text)
            return if (result.isSuccessful) result.result.orElse(null) else null
        }
        val parsed = linkedMapOf<Path, CompilationUnit>()
        val planned = linkedMapOf<Path, List<Site>>()
        val refusals = mutableListOf<RuleRefusal>()
        for ((file, text) in input) {
            val encoded = "\\u" in text || text.any(Character::isIdentifierIgnorable)
            if (FACTORY !in text && !encoded) continue
            val unit = parse(text)
            if (unit == null) {
                if (FACTORY in text) return failure(file, 1, GRAPH)
                continue
            }
            val sites = sites(unit)
            if (sites.isEmpty()) continue
            val first = sites.first()
            val problem = sites.firstOrNull { it.reason != null }
            val why = when {
                problem != null -> problem.reason
                encoded -> OWNER
                ambiguous(unit) -> SHADOW
                !direct(unit) -> OWNER
                else -> null
            }
            if (why != null) {
                refusals += RuleRefusal(ID, file, problem?.line ?: first.line, why)
                continue
            }
            parsed[file] = unit
            planned[file] = sites
        }
        if (planned.isEmpty()) return PassResult(name, emptyList(), refusals = refusals)
        val first = planned.entries.first()
        fun block(why: String) = failure(first.key, first.value.first().line, why)
        val standard = Forge1192JavaSources.snapshotWithPeers(root)
        val nested = if (standard == null) Forge1192JavaSources.coordinateWitness(root) else null
        val graph = standard ?: nested?.java ?: return block(GRAPH)
        if (graph.filterKeys { it.startsWith(root.resolve("src/main/java")) } != input) return block(GRAPH)
        val packages = parsed.values.map { it.packageDeclaration.orElse(null)?.nameAsString.orEmpty() }.toSet()
        for ((file, text) in graph) {
            if (file !in parsed) parsed[file] = parse(text) ?: return block(GRAPH)
        }
        if (shadowed(parsed.values, packages) ||
            Forge1192NativeOwnerCensus.conflict(root, native) != null) return block(SHADOW)

        val after = linkedMapOf<Path, String>()
        val changes = mutableListOf<Change>()
        for ((file, sites) in planned) {
            val text = input.getValue(file)
            val edits = edits(text, sites)
            if (edits == null) {
                refusals += RuleRefusal(ID, file, sites.first().line, TRIVIA)
                continue
            }
            val out = StringBuilder(text)
            var limit = text.length
            for (edit in edits) {
                if (edit.at + edit.old.length > limit) return block(TRIVIA)
                out.replace(edit.at, edit.at + edit.old.length, edit.new)
                changes += Change(file, edit.line, "Use ordinary translation for literal null fallback",
                    edit.old, edit.new, Confidence.HIGH, ID)
                limit = edit.at
            }
            val rendered = out.toString()
            if (parse(rendered) == null) return block(GRAPH)
            after[file] = rendered
        }
        if (write && after.isNotEmpty()) {
            val published = if (nested == null) Forge1192JavaSources.publishMainWithPeers(root, graph, after)
                else Forge1192JavaSources.publishCoordinates(root, nested, after)
            if (!published) return block(GRAPH)
        }
        return PassResult(name, changes, refusals = refusals)
    }
}
