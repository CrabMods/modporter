package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/** Lower only a scalar read. In particular, the options and settings objects
 * cannot escape. isDebugWorld() is not this rule: a recorded world property
 * and a live lookup of the overworld generator are not interchangeable. */
internal object Forge1192WorldGenScalars : Pass {
    override val name = "Forge 1.19.2 world generation scalar reads"
    override val order = 31
    const val ID = "forge1192-worldgen-scalars"
    override val registeredRuleIds = setOf(ID)

    private const val data = "net.minecraft.world.level.storage.WorldData"
    private const val server = "net.minecraft.server.MinecraftServer"
    private const val level = "net.minecraft.server.level.ServerLevel"
    private const val helper = "net.minecraft.gametest.framework.GameTestHelper"
    private const val old = "worldGenOptions"
    private const val target = "worldGenSettings"

    private val scalars = setOf("seed", "generateStructures", "generateBonusChest")
    private val roots = setOf(data, server, level, helper)
    private val owners = roots + setOf("net.minecraft.world.level.storage.PrimaryLevelData",
        "net.minecraft.world.level.levelgen.WorldOptions",
        "net.minecraft.world.level.levelgen.WorldGenSettings", "java.lang.AutoCloseable")
    private val names = owners.map { it.substringAfterLast('.') }.toSet()
    private val virtual = scalars + setOf(old, target, "getWorldData", "getServer", "getLevel")
    private data class Plan(val edits: List<Change>, val output: String)

    private fun parser() = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        .setTabSize(1).setPreprocessUnicodeEscapes(true))

    private fun candidate(text: String): Boolean {
        if (old !in text || ("WorldData" !in text && "MinecraftServer" !in text)) return false
        val scan = parser().parse(text)
        if (!scan.isSuccessful || scan.result.isEmpty) return true
        val unit = scan.result.get()
        return unit.imports.any { it.name.identifier in setOf("WorldData", "MinecraftServer") ||
            it.isAsterisk && !it.isStatic && it.nameAsString in roots.map { role -> role.substringBeforeLast('.') } } &&
            (unit.findAll(MethodCallExpr::class.java).any { it.nameAsString == old } ||
                unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == old })
    }

    private fun Node.parent() = parentNode.orElseThrow()
    private fun Expression.call(expected: String): Expression {
        val c = asMethodCallExpr()
        require(c.nameAsString == expected && c.arguments.isEmpty() && c.typeArguments.isEmpty)
        return c.scope.orElseThrow()
    }

    private fun CompilationUnit.imported(type: String): String {
        require(imports.any { it.nameAsString == type })
        return type.substringAfterLast('.')
    }

    private fun MethodDeclaration.parameter(unit: CompilationUnit, id: String, role: String) {
        val p = parameters.single { it.nameAsString == id }
        require(p.typeAsString == unit.imported(role) && !p.isVarArgs && p.annotations.isEmpty())
        require(findAll(Parameter::class.java).single { it.nameAsString == id } === p)
        require(findAll(VariableDeclarator::class.java).none { it.nameAsString == id })
        unmodified(id)
    }

    private fun MethodDeclaration.unmodified(id: String) {
        require(id !in names)
        require(findAll(TypePatternExpr::class.java).none { it.nameAsString == id })
        require(findAll(AssignExpr::class.java).none { a ->
            a.target.findAll(NameExpr::class.java).any { it.nameAsString == id }
        })
    }

    private fun MethodDeclaration.origin(unit: CompilationUnit, id: String, statements: BlockStmt) {
        if (parameters.any { it.nameAsString == id }) {
            parameter(unit, id, server)
            return
        }
        // A server local must be initialized by the native level, at method
        // entry, with no assignments or other bindings of this spelling.
        val v = findAll(VariableDeclarator::class.java).single { it.nameAsString == id }
        val first = statements.statements.first().asExpressionStmt().expression.asVariableDeclarationExpr()
        require(first.variables.single() === v && first.annotations.isEmpty() &&
            v.typeAsString == unit.imported(server))
        require(findAll(Parameter::class.java).none { it.nameAsString == id })
        unmodified(id)
        val source = v.initializer.orElseThrow().call("getServer")
        if (source is NameExpr) parameter(unit, source.nameAsString, level)
        else parameter(unit, source.call("getLevel").asNameExpr().nameAsString, helper)
    }

    private fun owner(unit: CompilationUnit, node: MethodCallExpr) {
        val receiver = node.call(old)
        val output = node.parent() as MethodCallExpr
        require(output.nameAsString in scalars && output.call(output.nameAsString) === node)

        // Nothing can introduce an intervening local/anonymous type or
        // inherited member class to shadow one of the explicit imports.
        val ancestors = generateSequence(node.parent()) { it.parentNode.orElse(null) }.toList()
        val method = ancestors.filterIsInstance<MethodDeclaration>().single()
        require(method.isStatic && method.typeParameters.isEmpty())
        require(ancestors.none { it is LambdaExpr || it is ObjectCreationExpr && it.anonymousClassBody.isPresent })
        val types = ancestors.filterIsInstance<TypeDeclaration<*>>()
        require(types.isNotEmpty() && types.last().parent() === unit)
        require(types.all {
            it is ClassOrInterfaceDeclaration && !it.isInterface && it.typeParameters.isEmpty() &&
                it.extendedTypes.isEmpty() && it.implementedTypes.all { base -> base.asString() == "AutoCloseable" } &&
                (it.parent() === unit || it.isStatic && it.parent() is ClassOrInterfaceDeclaration)
        })
        val body = method.body.orElseThrow()
        if (receiver is NameExpr) {
            val id = receiver.nameAsString
            method.parameter(unit, id, data)
            // Do not change a helpful NPE mentioning a null WorldData call.
            val guard = body.statements.first() as IfStmt
            val check = guard.condition.asBinaryExpr()
            require(check.operator == BinaryExpr.Operator.EQUALS &&
                check.left.asNameExpr().nameAsString == id && check.right.isNullLiteralExpr &&
                guard.thenStmt.isThrowStmt && guard.elseStmt.isEmpty && ancestors.none { it === guard })
        } else {
            method.origin(unit, receiver.call("getWorldData").asNameExpr().nameAsString, body)
        }
    }

    private fun parsed(source: String): CompilationUnit {
        require(source.none(Character::isIdentifierIgnorable))
        val scan = parser().parse(source)
        require(scan.isSuccessful)
        val unit = scan.result.orElseThrow()
        require(unit.findAll(SimpleName::class.java).none { it.identifier.any(Character::isIdentifierIgnorable) })
        return unit
    }

    private fun inspect(file: Path, text: String, unit: CompilationUnit): Plan {
        require("\\u" !in text)
        require(unit.imports.none { it.isAsterisk || it.isStatic } &&
            unit.imports.map { it.name.identifier }.distinct().size == unit.imports.size)
        require(unit.imports.none { it.name.identifier in names && it.nameAsString !in roots })
        require(unit.findAll(TypeParameter::class.java).none { it.nameAsString in names })
        require(unit.findAll(MethodReferenceExpr::class.java).none { it.identifier == old })
        val calls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == old }
        require(calls.isNotEmpty())
        val starts = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
        val edits = calls.map {
            owner(unit, it)
            val start = it.name.begin.orElseThrow()
            val at = starts[start.line - 1] + start.column - 1
            val key = (it.parent() as MethodCallExpr).nameAsString
            require(text.substring(at, at + old.length) == old)
            at to Change(file, start.line, "Read the world generator's scalar without exposing its settings",
                "$old().$key()", "$target().$key()", Confidence.HIGH, ID)
        }.sortedByDescending { it.first }
        val output = edits.fold(text) { source, (at, _) -> source.replaceRange(at, at + old.length, target) }
        calls.forEach { it.name.setIdentifier(target) }
        require(parsed(output) == unit)
        return Plan(edits.map { it.second }.asReversed(), output)
    }

    /** Reuse the actual planner on a preceding, in-memory Java view. No publication here. */
    internal fun preview(root: Path, view: Map<Path, String>): Pair<PassResult, Map<Path, String>> {
        val outputs = linkedMapOf<Path, String>()
        val result = run(root, false, view, outputs)
        return result to outputs.toMap()
    }

    private fun run(
        root: Path, write: Boolean, view: Map<Path, String>? = null,
        outputs: MutableMap<Path, String>? = null
    ): PassResult {
        require(!write || (view == null && outputs == null))
        val main = root.resolve("src/main/java")
        val sources = view?.filterKeys { it.startsWith(main) } ?: Forge1192JavaSources.readSources(root)
        val candidates = sources.filterValues(::candidate)
        if (candidates.isEmpty()) return PassResult(name, emptyList())
        val first = candidates.keys.first()
        fun hold(reason: String) = PassResult(name, emptyList(), refusals = listOf(RuleRefusal(ID, first, 1, reason)))
        val graph = view ?: Forge1192JavaSources.snapshotWithPeers(root) ?: return hold("Need a closed Java world data graph")
        if (candidates.any { (path, text) -> graph[path] != text } ||
            Forge1192NativeOwnerCensus.conflict(root, owners) != null)
            return hold("Unstable source or replaced world data owner")
        val plans = runCatching {
            val units = graph.mapValues { (_, text) -> parsed(text) }
            for (unit in units.values) {
                require(unit.findAll(TypeDeclaration::class.java).none { it.nameAsString in names })
                require(unit.findAll(RecordDeclaration::class.java).none { record ->
                    record.parameters.any { it.nameAsString == old || it.nameAsString == target }
                })
                require(unit.findAll(MethodDeclaration::class.java).none {
                    !it.isStatic && it.parameters.isEmpty() && it.nameAsString in virtual
                })
                require(unit.findAll(AnnotationExpr::class.java).none { a ->
                    a.name.identifier == "Mixin" && names.any { a.toString().contains(it) }
                })
            }
            candidates.mapValues { (file, text) -> inspect(file, text, units.getValue(file)) }
        }.getOrElse { return hold("Unproved WorldData receiver, virtual dispatch or escaping generator settings") }
        if (write && !Forge1192JavaSources.publishMainWithPeers(root, graph, plans.mapValues { it.value.output }))
            return hold("World data sources changed before publication")
        outputs?.putAll(plans.mapValues { it.value.output })
        return PassResult(name, plans.values.flatMap { it.edits })
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
}
