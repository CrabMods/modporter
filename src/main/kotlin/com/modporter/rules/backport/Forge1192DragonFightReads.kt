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
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/** ServerLevel can replace its dragon fight on the source platform, whereas
 * the target slot is final. Map the read protocol only. In particular, never
 * cache consecutive reads, synthesize a fight, drop a setter, or skip a tick. */
internal object Forge1192DragonFightReads : Pass {
    override val name = "Forge 1.19.2 level dragon fight reads"
    override val order = 32
    const val ID = "forge1192-dragon-fight-reads"
    override val registeredRuleIds = setOf(ID)

    private const val level = "net.minecraft.server.level.ServerLevel"
    private const val fight = "net.minecraft.world.level.dimension.end.EndDragonFight"
    private const val old = "getDragonFight"
    private const val target = "dragonFight"
    private val roots = setOf(level, fight, "net.minecraft.world.level.Level",
        "net.minecraft.server.level.ServerPlayer", "net.minecraftforge.common.util.FakePlayer")
    private val owners = roots + "java.lang.AutoCloseable"
    private val names = owners.map { it.substringAfterLast('.') }.toSet()
    private val hooks = setOf(old, target)
    private data class Plan(val edits: List<Change>, val output: String)

    private fun parser() = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        .setTabSize(1).setPreprocessUnicodeEscapes(true))

    private fun candidate(text: String): Boolean {
        if (old !in text || "ServerLevel" !in text) return false
        val scan = parser().parse(text)
        if (!scan.isSuccessful || scan.result.isEmpty) return true
        val unit = scan.result.get()
        return unit.imports.any { it.name.identifier == "ServerLevel" ||
            it.isAsterisk && it.nameAsString == level.substringBeforeLast('.') } &&
            (unit.findAll(MethodCallExpr::class.java).any { it.nameAsString == old } ||
                unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == old })
    }

    private fun Node.parent() = parentNode.orElseThrow()

    private fun MethodCallExpr.read(id: String, key: String = old) =
        nameAsString == key && arguments.isEmpty() && typeArguments.isEmpty &&
            (scope.orElse(null) as? NameExpr)?.nameAsString == id

    private fun CompilationUnit.role(actual: String, role: String) =
        actual == role.substringAfterLast('.') && imports.any { it.nameAsString == role }

    private fun receiver(unit: CompilationUnit, method: MethodDeclaration, owner: ClassOrInterfaceDeclaration, id: String) {
        require(id !in names && method.parent() === owner && method.typeParameters.isEmpty())
        require(method.findAll(VariableDeclarator::class.java).none { it.nameAsString == id })
        require(method.findAll(TypePatternExpr::class.java).none { it.nameAsString == id })
        require(method.findAll(AssignExpr::class.java).none { assignment ->
            assignment.target.findAll(NameExpr::class.java).any { it.nameAsString == id }
        })
        val bindings = method.findAll(Parameter::class.java).filter { it.nameAsString == id }
        val field = owner.fields.filter { f -> f.variables.any { it.nameAsString == id } }
        if (bindings.isNotEmpty()) {
            val p = bindings.single()
            require(p.parent() === method && !p.isVarArgs && p.annotations.isEmpty() &&
                field.isEmpty() && unit.role(p.typeAsString, level))
        } else {
            val f = field.single()
            require(!method.isStatic && method.isPrivate && f.isPrivate && f.isFinal &&
                !f.isStatic && f.annotations.isEmpty() && unit.role(f.variables.single().typeAsString, level))
        }
    }

    // Null receivers would change helpful-NPE text. The first statement must
    // either exit on null or already dereference exactly the same stable slot.
    private fun guarded(body: BlockStmt, id: String, ancestors: List<Node>) {
        val gate = body.statements.first() as IfStmt
        val check = gate.condition.asBinaryExpr()
        if (check.operator == BinaryExpr.Operator.EQUALS) {
            require(check.left.asNameExpr().nameAsString == id && check.right.isNullLiteralExpr &&
                gate.elseStmt.isEmpty && ancestors.none { it === gate })
            val exit = if (gate.thenStmt.isBlockStmt) gate.thenStmt.asBlockStmt().statements.single() else gate.thenStmt
            require(exit.isThrowStmt || exit.isReturnStmt)
        } else {
            var start = check
            while (start.operator == BinaryExpr.Operator.OR) start = start.left.asBinaryExpr()
            require(start.operator == BinaryExpr.Operator.NOT_EQUALS &&
                start.left.asMethodCallExpr().read(id, "dimension") && start.right.toString() == "Level.END")
        }
    }

    // Both invocations must remain distinct. For a chained boss-bar call
    // require an immediate true branch, no intervening actions or calls in
    // argument position, and the same tested slot. Never lower a raw dereference.
    private fun guardedConsumer(unit: CompilationUnit, method: MethodDeclaration, id: String,
                                outer: MethodCallExpr, call: MethodCallExpr) {
        require(outer.scope.orElse(null) === call && outer.nameAsString in setOf("addPlayer", "removePlayer") &&
            outer.arguments.single() is NameExpr && outer.typeArguments.isEmpty)
        val player = outer.arguments.single().asNameExpr().nameAsString
        val declaration = method.parent() as ClassOrInterfaceDeclaration
        val fields = declaration.fields.flatMap { it.variables }.filter { it.nameAsString == player }
        val params = method.parameters.filter { it.nameAsString == player && !it.isVarArgs }
        val binding = (fields.map { it.typeAsString } + params.map { it.typeAsString }).single()
        require(unit.role(binding, "net.minecraft.server.level.ServerPlayer") ||
            unit.role(binding, "net.minecraftforge.common.util.FakePlayer"))
        require(method.findAll(VariableDeclarator::class.java).none { it.nameAsString == player } &&
            method.findAll(TypePatternExpr::class.java).none { it.nameAsString == player })
        val stmt = outer.parent() as ExpressionStmt
        val branch = stmt.parent() as BlockStmt
        require(branch.statements.single() === stmt)
        val gate = branch.parent() as IfStmt
        val test = gate.condition.asBinaryExpr()
        require(gate.thenStmt === branch && gate.elseStmt.isEmpty && test.operator == BinaryExpr.Operator.NOT_EQUALS &&
            test.left.asMethodCallExpr().read(id) && test.right.isNullLiteralExpr)
    }

    private fun owner(unit: CompilationUnit, node: MethodCallExpr) {
        val id = node.scope.orElseThrow().asNameExpr().nameAsString
        require(node.read(id))
        val ancestors = generateSequence(node.parent()) { it.parentNode.orElse(null) }.toList()
        val method = ancestors.filterIsInstance<MethodDeclaration>().single()
        require(ancestors.none { it is LambdaExpr || it is ObjectCreationExpr && it.anonymousClassBody.isPresent })
        val types = ancestors.filterIsInstance<TypeDeclaration<*>>()
        require(types.isNotEmpty() && types.last().parent() === unit)
        require(types.all {
            it is ClassOrInterfaceDeclaration && !it.isInterface && it.isFinal && it.typeParameters.isEmpty() &&
                it.extendedTypes.isEmpty() && it.implementedTypes.all { base -> base.asString() == "AutoCloseable" } &&
                (it.parent() === unit || it.isStatic && it.parent() is ClassOrInterfaceDeclaration)
        })
        receiver(unit, method, types.first() as ClassOrInterfaceDeclaration, id)
        require(method.findAll(MethodCallExpr::class.java).none { it.nameAsString in setOf("setDragonFight", target) })
        val body = method.body.orElseThrow()
        if (body.statements.first().asIfStmt().condition.asBinaryExpr().operator == BinaryExpr.Operator.OR)
            require(unit.role("Level", "net.minecraft.world.level.Level"))
        guarded(body, id, ancestors)
        when (val usage = node.parent()) {
            is ReturnStmt -> require(unit.role(method.typeAsString, fight))
            is BinaryExpr -> require(usage.left === node && usage.right.isNullLiteralExpr &&
                usage.operator in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS))
            is VariableDeclarator -> require(usage.initializer.orElse(null) === node &&
                unit.role(usage.typeAsString, fight) && usage.parent() is VariableDeclarationExpr)
            is MethodCallExpr -> guardedConsumer(unit, method, id, usage, node)
            else -> error("Escaping or unguarded dragon fight access")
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
            require(text.substring(at, at + old.length) == old)
            at to Change(file, start.line, "Read the native level's current dragon fight without caching it",
                "$old()", "$target()", Confidence.HIGH, ID)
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
        val graph = view ?: Forge1192JavaSources.snapshotWithPeers(root) ?: return hold("Need a closed Java source graph for a level accessor")
        if (candidates.any { (path, text) -> graph[path] != text } ||
            Forge1192NativeOwnerCensus.conflict(root, owners) != null)
            return hold("Unstable source or replaced dragon fight owner")
        val plans = runCatching {
            val units = graph.mapValues { (_, text) -> parsed(text) }
            for (unit in units.values) {
                require(unit.findAll(TypeDeclaration::class.java).none { it.nameAsString in names })
                require(unit.findAll(RecordDeclaration::class.java).none { record ->
                    record.parameters.any { it.nameAsString == old || it.nameAsString == target }
                })
                require(unit.findAll(MethodDeclaration::class.java).none {
                    !it.isStatic && it.parameters.isEmpty() && it.nameAsString in hooks
                })
                require(unit.findAll(AnnotationExpr::class.java).none { a ->
                    a.name.identifier == "Mixin" && (
                        !a.isSingleMemberAnnotationExpr || !a.asSingleMemberAnnotationExpr().memberValue.isClassExpr ||
                        a.findAll(SimpleName::class.java).any { it.identifier in names } ||
                        hooks.any { it in unit.toString() }
                    )
                })
            }
            candidates.mapValues { (file, text) -> inspect(file, text, units.getValue(file)) }
        }.getOrElse { return hold("Unproved ServerLevel binding, nullable dispatch or modified fight") }
        if (write && !Forge1192JavaSources.publishMainWithPeers(root, graph, plans.mapValues { it.value.output }))
            return hold("Level sources changed before publication")
        outputs?.putAll(plans.mapValues { it.value.output })
        return PassResult(name, plans.values.flatMap { it.edits })
    }

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
}
