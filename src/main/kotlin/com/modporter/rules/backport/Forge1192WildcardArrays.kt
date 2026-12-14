package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.ArrayCreationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.Name
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.ast.type.WildcardType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * T<?>[] is reifiable. When the declared array already has this type,
 * a raw T[] initializer can use the same component without affecting
 * array stores or field evaluation. Do not retarget poly expressions.
 */
internal object Forge1192WildcardArrays : Pass {
    override val name = "Forge 1.19.2 reifiable array components"
    override val order = 101
    private const val ID = "forge1192-reifiable-field-array"
    override val registeredRuleIds = setOf(ID)

    override fun analyze(projectDir: Path) = inspect(projectDir, false)
    override fun apply(projectDir: Path) = inspect(projectDir, true)

    private data class Source(val file: Path, val unit: CompilationUnit, val pkg: String)
    private data class Edit(val at: Int, val change: Change)

    /** A reference must be a simple name in the same package. Include peer
     * source sets when rejecting duplicate or shadowing declarations. */
    private class Scope(private val main: Path, private val peers: List<Source>) {
        fun owner(name: String): ClassOrInterfaceDeclaration? {
            val (source, declaration) = peers.flatMap { s ->
                s.unit.types.filter { it.nameAsString == name }.map { s to it }
            }.singleOrNull() ?: return null
            if (!source.file.startsWith(main)) return null
            return declaration as? ClassOrInterfaceDeclaration
        }

        fun direct(unit: CompilationUnit, name: String): Boolean =
            unit.findAll(SimpleName::class.java).none { it.identifier.any(Character::isIdentifierIgnorable) } &&
                unit.findAll(Name::class.java).none { it.identifier.any(Character::isIdentifierIgnorable) } &&
                unit.imports.none { it.isAsterisk || it.isStatic || it.name.identifier == name } &&
                unit.findAll(TypeParameter::class.java).none { it.nameAsString == name } &&
                unit.findAll(TypeDeclaration::class.java).none { it.nameAsString == name && it.parentNode.orElse(null) !is CompilationUnit }

        fun implementation(type: ClassOrInterfaceType, target: String): Boolean {
            if (type.scope.isPresent || type.annotations.isNotEmpty()) return false
            val cls = owner(type.nameAsString) ?: return false
            val unit = cls.findCompilationUnit().orElse(null) ?: return false
            if (cls.isInterface || !direct(unit, target)) return false
            val arguments = type.typeArguments.orElse(null)
            if (cls.typeParameters.isEmpty()) {
                if (arguments != null) return false
            } else if (cls.typeParameters.size != 1 ||
                arguments?.singleOrNull() !is ClassOrInterfaceType) return false
            val edge = cls.implementedTypes.singleOrNull() ?: return false
            if (edge.scope.isPresent || edge.nameAsString != target ||
                edge.typeArguments.orElse(null)?.singleOrNull() !is ClassOrInterfaceType) return false
            if (cls.extendedTypes.isEmpty()) return true
            val parent = cls.extendedTypes.singleOrNull() ?: return false
            if (parent.scope.isPresent || !direct(unit, parent.nameAsString)) return false
            val base = owner(parent.nameAsString) ?: return false
            return !base.isInterface && base.extendedTypes.isEmpty() && base.implementedTypes.isEmpty() &&
                base.typeParameters.size == (parent.typeArguments.orElse(null)?.size ?: 0)
        }
    }

    private data class Match(val name: String, val type: ClassOrInterfaceType)

    private fun match(
        constructor: ConstructorDeclaration, fields: Map<String, VariableDeclarator>, scope: Scope,
        unit: CompilationUnit, assignment: AssignExpr,
    ): Match? {
        if (assignment.operator != AssignExpr.Operator.ASSIGN) return null
        val left = when (val target = assignment.target) {
            is NameExpr -> target.nameAsString
            is FieldAccessExpr -> {
                // Only the direct constructor receiver can use the host's field table.
                val receiver = target.scope as? ThisExpr ?: return null
                if (receiver.typeName.isPresent || target.typeArguments.isPresent) return null
                target.nameAsString
            }
            else -> return null
        }
        val field = fields[left] ?: return null
        if (field.initializer.isPresent || !field.type.isArrayType) return null
        val lhs = field.type.asArrayType()
        val element = lhs.componentType as? ClassOrInterfaceType ?: return null
        val name = element.nameAsString
        if (element.scope.isPresent || element.annotations.isNotEmpty() || lhs.annotations.isNotEmpty()) return null
        val wildcard = element.typeArguments.orElse(null)?.singleOrNull() as? WildcardType ?: return null
        if (wildcard.annotations.isNotEmpty() || wildcard.extendedType.isPresent || wildcard.superType.isPresent) return null

        val array = assignment.value as? ArrayCreationExpr ?: return null
        val raw = array.elementType as? ClassOrInterfaceType ?: return null
        val level = array.levels.singleOrNull() ?: return null
        if (level.dimension.isPresent || level.annotations.isNotEmpty() || raw.nameAsString != name ||
            raw.scope.isPresent || raw.typeArguments.isPresent || raw.annotations.isNotEmpty()) return null
        val items = array.initializer.orElse(null)?.values ?: return null
        if (items.isEmpty() || items.any { it !is NameExpr }) return null
        val names = items.mapTo(mutableSetOf()) { it.asNameExpr().nameAsString }
        if (left in names) return null

        val references = names + left
        if (constructor.findAll(Parameter::class.java).any { it.nameAsString in references } ||
            constructor.findAll(VariableDeclarator::class.java).any { it.nameAsString in references } ||
            constructor.findAll(TypePatternExpr::class.java).any { it.nameAsString in references }) return null

        val owner = scope.owner(name) ?: return null
        val variable = owner.typeParameters.singleOrNull() ?: return null
        if (!owner.isInterface || variable.typeBound.isNotEmpty() || owner.extendedTypes.isNotEmpty() ||
            !scope.direct(unit, name)) return null
        for (item in names) {
            val value = fields[item]?.type as? ClassOrInterfaceType ?: return null
            if (!scope.direct(unit, value.nameAsString) || !scope.implementation(value, name)) return null
        }
        return Match(name, raw)
    }

    private fun plan(source: Source, scope: Scope, text: String): List<Edit> {
        val host = source.unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (host.isInterface || host.extendedTypes.isNotEmpty() || host.implementedTypes.isNotEmpty() ||
            host.typeParameters.isNotEmpty() || scope.owner(host.nameAsString) !== host) return emptyList()
        val values = host.fields.flatMap { it.variables }
        if (values.map { it.nameAsString }.distinct().size != values.size) return emptyList()
        val fields = host.fields.filter { !it.isStatic && it.isFinal }
            .mapNotNull { it.variables.singleOrNull() }.associateBy { it.nameAsString }
        val offsets = mutableListOf(0)
        for ((i, c) in text.withIndex()) if (c == '\n') offsets += i + 1
        val edits = mutableListOf<Edit>()
        for (constructor in host.constructors) {
            for (stmt in constructor.body.statements.filterIsInstance<ExpressionStmt>()) {
                val assignment = stmt.expression as? AssignExpr ?: continue
                val hit = match(constructor, fields, scope, source.unit, assignment) ?: continue
                val pos = hit.type.name.begin.orElse(null) ?: continue
                val offset = (offsets.getOrNull(pos.line - 1) ?: continue) + pos.column - 1
                if (!text.startsWith(hit.name, offset)) continue
                edits += Edit(offset, Change(source.file, pos.line, "Use the declared reifiable array component",
                    hit.name, hit.name + "<?>", Confidence.HIGH, ID))
            }
        }
        return edits
    }

    private fun inspect(root: Path, write: Boolean): PassResult {
        val none = PassResult(name, emptyList())
        val graph = Forge1192JavaSources.snapshotWithPeers(root) ?: return none
        val main = root.resolve("src/main/java")
        val possible = graph.filter { (file, text) ->
            file.startsWith(main) && '?' in text && "new" in text && '[' in text && ']' in text &&
                "\\u" !in text && !Regex("""\r(?!\n)""").containsMatchIn(text)
        }
        if (possible.isEmpty()) return none

        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1).setPreprocessUnicodeEscapes(true))
        fun parse(file: Path): Source? {
            val result = parser.parse(graph.getValue(file))
            if (!result.isSuccessful) return null
            val unit = result.result.orElse(null) ?: return null
            val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: ""
            if (pkg.any(Character::isIdentifierIgnorable) ||
                unit.types.any { it.nameAsString.any(Character::isIdentifierIgnorable) }) return null
            return Source(file, unit, pkg)
        }

        val candidates = possible.keys.map { parse(it) ?: return none }.filter { it.pkg.isNotEmpty() }
        if (candidates.isEmpty()) return none
        val packages = candidates.mapTo(mutableSetOf()) { it.pkg }
        val peers = candidates.toMutableList()
        for (file in graph.keys) {
            if (file in possible) continue
            val source = parse(file) ?: return none
            if (source.pkg in packages) peers += source
        }
        val scopes = peers.groupBy { it.pkg }.mapValues { (_, units) -> Scope(main, units) }
        val plans = candidates.associate { source ->
            source.file to plan(source, scopes.getValue(source.pkg), graph.getValue(source.file))
        }.filterValues { it.isNotEmpty() }
        if (plans.isEmpty()) return none
        val output = plans.mapValues { (file, edits) ->
            val result = StringBuilder(graph.getValue(file))
            for ((offset, change) in edits.sortedByDescending { it.at })
                result.insert(offset + change.before.length, "<?>")
            result.toString()
        }
        if (write && !Forge1192JavaSources.publishMainWithPeers(root, graph, output))
            return PassResult(name, emptyList(), refusals = listOf(RuleRefusal(ID, plans.keys.first(), 1,
                "Array component source graph changed before publication")))
        return PassResult(name, plans.values.flatten().map { it.change })
    }
}
