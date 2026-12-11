package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Retains the 1.21.1 player-only ContainerOpenersCounter contract.
 *
 * The target counter owns private count/range state and its increment API evaluates a supplied range before entering the
 * counter. Moving Player#blockInteractionRange ahead of the source callbacks changes observable ordering, while using the
 * target state would make source rechecks include non-player ContainerUsers and exclude spectators. A generated base owns
 * the transported state and source order; the project field deliberately remains ContainerOpenersCounter.
 */
internal class Neo2612ContainerOpenersContracts(
    private val project: Path,
    units: List<CompilationUnit>,
    private val types: TypeSolver
) {
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val reprints = IdentityHashMap<CompilationUnit, MutableList<Expression>>()
    private var used = false
    private val helper by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.container.LegacyContainerOpenersCounter" }

    init {
        for (unit in units) for (field in unit.findAll(VariableDeclarator::class.java)) {
            if (runCatching { field.type.resolve().describe() }.getOrNull() != COUNTER) continue
            val declaration = field.findAncestor(com.github.javaparser.ast.body.FieldDeclaration::class.java).orElse(null) ?: continue
            val owner = field.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            if (!owned(field, owner)) continue

            val assignments = owner.findAll(AssignExpr::class.java).filter { owned(it, owner) && fieldReference(it.target, field, owner) }
            val initializer = field.initializer.orElse(null)
            val creations = buildList {
                if (initializer is ObjectCreationExpr) add(initializer)
                assignments.mapNotNullTo(this) { it.value as? ObjectCreationExpr }
            }
            val migrated = creations.singleOrNull()?.typeAsString?.endsWith(".LegacyContainerOpenersCounter") == true
            if (migrated) {
                used = true
                continue
            }
            val sourceCreations = creations.filter { creation ->
                runCatching { creation.type.resolve().describe() }.getOrNull() == COUNTER && creation.anonymousClassBody.isPresent
            }
            if (sourceCreations.isEmpty()) continue

            require(declaration.isPrivate && declaration.variables.size == 1) {
                "Legacy ContainerOpenersCounter must be one private field: ${field.nameAsString}"
            }
            val fromFieldInit = initializer is ObjectCreationExpr && assignments.isEmpty()
            if (!declaration.isFinal) {
                val nest = generateSequence<Node>(owner) { it.parentNode.orElse(null) }.filterIsInstance<TypeDeclaration<*>>().last()
                require(fromFieldInit && nest.findAll(Expression::class.java).none {
                    !owned(it, owner) && fieldReference(it, field, owner)
                }) {
                    "A non-final ContainerOpenersCounter needs one field allocation and no unowned references: ${field.nameAsString}"
                }
            }
            val fromCtorAssign = initializer == null && assignments.size == 1
            require((fromFieldInit || fromCtorAssign) && sourceCreations.size == 1 && creations.size == 1) {
                "Legacy ContainerOpenersCounter needs one constructor or field-initializer allocation and no reassignment: ${field.nameAsString}"
            }
            val creation = sourceCreations.single()
            require(fromFieldInit || creation.findAncestor(com.github.javaparser.ast.body.ConstructorDeclaration::class.java).isPresent) {
                "Legacy ContainerOpenersCounter allocation must be constructor-owned: $creation"
            }

            val body = creation.anonymousClassBody.orElseThrow()
            require(body.all { it is MethodDeclaration }) { "Legacy ContainerOpenersCounter anonymous body has unsupported members: $creation" }
            val methods = body.map { it as MethodDeclaration }
            val onOpen = unique(methods, "onOpen", listOf(LEVEL, BLOCK_POS, BLOCK_STATE), "void")
            val onClose = unique(methods, "onClose", listOf(LEVEL, BLOCK_POS, BLOCK_STATE), "void")
            val changed = unique(methods, "openerCountChanged", listOf(LEVEL, BLOCK_POS, BLOCK_STATE, "int", "int"), "void")
            val own = unique(methods, "isOwnContainer", listOf(PLAYER), "boolean")
            require(methods.toSet() == setOf(onOpen, onClose, changed, own)) {
                "Legacy ContainerOpenersCounter overrides transported state methods or has an unknown callback: $creation"
            }

            val references = owner.findAll(Expression::class.java).filter { owned(it, owner) && fieldReference(it, field, owner) }
            val calls = mutableListOf<MethodCallExpr>()
            for (reference in references) {
                if (assignments.any { reference === it.target }) continue
                val call = reference.parentNode.orElse(null) as? MethodCallExpr
                require(call != null && call.scope.orElse(null) === reference) {
                    "Legacy ContainerOpenersCounter escapes its owned calls: $reference"
                }
                require(call.nameAsString in setOf("incrementOpeners", "decrementOpeners", "recheckOpeners")) {
                    "Legacy ContainerOpenersCounter uses unsupported member ${call.nameAsString}: $call"
                }
                val expected = when (call.nameAsString) {
                    "incrementOpeners", "decrementOpeners" -> listOf(PLAYER, LEVEL, BLOCK_POS, BLOCK_STATE)
                    "recheckOpeners" -> listOf(LEVEL, BLOCK_POS, BLOCK_STATE)
                    else -> emptyList()
                }
                require(call.arguments.size == expected.size && call.arguments.zip(expected).all { (argument, type) -> isA(argument, type) }) {
                    "Legacy ContainerOpenersCounter call has an untransported overload: $call"
                }
                calls += call
            }
            require(owner.findAll(MethodReferenceExpr::class.java).none { reference -> owned(reference, owner) &&
                reference.identifier in setOf("incrementOpeners", "decrementOpeners", "recheckOpeners", "getOpenerCount", "getEntitiesWithContainerOpen") &&
                fieldReference(reference.scope, field, owner)
            }) { "Legacy ContainerOpenersCounter method references have no evaluation-order-preserving transport: ${field.nameAsString}" }
            require(!JavaParserFactory.getContext(creation, types).solveSymbol("com").isSolved) {
                "Generated ContainerOpenersCounter package is shadowed at $creation"
            }

            used = true
            reprints.getOrPut(unit) { mutableListOf() }.let { list -> if (list.none { it === creation }) list += creation }
            add(unit) {
                creation.setType(StaticJavaParser.parseClassOrInterfaceType(helper))
                own.setPrivate(false).setProtected(false).setPublic(true)
                for (call in calls.filter { it.nameAsString == "incrementOpeners" }) {
                    val receiver = call.scope.orElseThrow()
                    call.removeScope()
                    call.setScope(StaticJavaParser.parseExpression(helper))
                    call.arguments.addFirst(receiver)
                }
            }
        }
    }

    private fun add(unit: CompilationUnit, action: () -> Unit) {
        actions.getOrPut(unit) { mutableListOf() } += action
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()

    fun reprints(unit: CompilationUnit): List<Expression> = reprints[unit].orEmpty()

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyContainerOpenersCounter.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", helper.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${helper.replace('.', '/')}.java") to source)
    }

    fun notes(): List<ReportNote> = if (!used) emptyList() else listOf(ReportNote(
        "Legacy container opener sequence",
        "ContainerOpenersCounter keeps the 1.21.1 player-only count, callback/event ordering, spectator predicate, search radius, " +
            "and post-callback Player#blockInteractionRange read. The declared field remains the native target type; an unexpected target " +
            "five-argument increment fails fast instead of splitting state."
    ))

    private fun unique(methods: List<MethodDeclaration>, name: String, parameters: List<String>, result: String): MethodDeclaration {
        val matches = methods.filter { method -> method.nameAsString == name && parameterTypes(method) == parameters &&
            runCatching { method.type.resolve().describe() }.getOrElse { method.typeAsString } == result }
        require(matches.size == 1) { "Legacy ContainerOpenersCounter needs exactly one $name$parameters callback" }
        return matches.single()
    }

    private fun parameterTypes(method: MethodDeclaration): List<String> = method.parameters.map { parameter ->
        runCatching { parameter.type.resolve().describe() }.getOrElse { parameter.typeAsString }
    }

    private fun fieldReference(expression: Expression, field: VariableDeclarator, owner: ClassOrInterfaceDeclaration): Boolean {
        val name = when (expression) {
            is NameExpr -> expression.nameAsString
            is FieldAccessExpr -> expression.nameAsString
            else -> return false
        }
        if (name != field.nameAsString) return false
        val resolved = runCatching {
            when (expression) {
                is NameExpr -> expression.resolve()
                is FieldAccessExpr -> expression.resolve()
                else -> error("unreachable")
            }
        }.getOrElse { throw IllegalArgumentException("Cannot resolve possible ContainerOpenersCounter field reference $expression", it) }
        if (!resolved.isField || resolved.name != field.nameAsString) return false
        val declaring = runCatching { resolved.asField().declaringType().qualifiedName }
            .getOrElse { throw IllegalArgumentException("Cannot resolve ContainerOpenersCounter field owner for $expression", it) }
        val expected = runCatching { owner.resolve().qualifiedName }
            .getOrElse { throw IllegalArgumentException("Cannot resolve ContainerOpenersCounter owner ${owner.nameAsString}", it) }
        return declaring == expected
    }

    private fun isA(expression: Expression, qualified: String): Boolean {
        val type = runCatching { expression.calculateResolvedType() }
            .getOrElse { throw IllegalArgumentException("Cannot resolve argument type for $expression", it) }
        if (!type.isReferenceType) return false
        val reference = type.asReferenceType()
        return reference.qualifiedName == qualified || reference.allAncestors.any { it.qualifiedName == qualified }
    }

    private fun owned(node: Node, owner: ClassOrInterfaceDeclaration): Boolean {
        var current: Node? = node
        while (current != null && current !== owner) {
            if (current !== node && (current is TypeDeclaration<*> || current is ObjectCreationExpr && current.anonymousClassBody.isPresent)) return false
            current = current.parentNode.orElse(null)
        }
        return current === owner
    }

    companion object {
        private const val COUNTER = "net.minecraft.world.level.block.entity.ContainerOpenersCounter"
        private const val LEVEL = "net.minecraft.world.level.Level"
        private const val BLOCK_POS = "net.minecraft.core.BlockPos"
        private const val BLOCK_STATE = "net.minecraft.world.level.block.state.BlockState"
        private const val PLAYER = "net.minecraft.world.entity.player.Player"
        val names = listOf(COUNTER, "incrementOpeners", "decrementOpeners", "recheckOpeners")
    }
}
