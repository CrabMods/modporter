package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path

/** LivingEntity#getSlotForHand also accepted null (OFFHAND); InteractionHand#asEquipmentSlot cannot. */
internal class Neo2612HandSlots {
    private var used = false
    private val owner = "net.minecraft.world.entity.LivingEntity"
    private val method = "getSlotForHand"
    private fun target(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.entity.LegacyHandSlots"

    private fun typeScope(scope: Expression, types: TypeSolver): Boolean {
        if (scope !is NameExpr && scope !is FieldAccessExpr && scope !is TypeExpr) return false
        val context = JavaParserFactory.getContext(scope, types)
        val text = scope.toString()
        return !context.solveSymbol(text.substringBefore('.')).isSolved && context.solveType(text).isSolved
    }

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == method && it.arguments.size == 1 }) {
            val declaration = try { Neo2612Resolution.method(call, types) } catch (failure: RuntimeException) {
                if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(owner), types)) continue else throw failure
            }
            if (declaration.declaringType().qualifiedName != owner || !declaration.isStatic ||
                declaration.getParam(0).type.describe() != "net.minecraft.world.InteractionHand") continue
            require(!JavaParserFactory.getContext(call, types).solveSymbol("com").isSolved) { "Hand slot helper package is shadowed by a source value: $call" }
            val evaluateScope = call.scope.map { it !is SuperExpr && !typeScope(it, types) }.orElse(false)
            val helper = target(project)
            actions += call to {
                val qualifier = call.scope.orElse(null)
                call.removeScope()
                if (evaluateScope) call.arguments.addFirst(qualifier!!)
                call.setScope(StaticJavaParser.parseExpression(helper))
            }
            used = true
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == method }) {
            val declaration = reference.resolve()
            if (declaration.declaringType().qualifiedName != owner || !declaration.isStatic || declaration.numberOfParams != 1 ||
                declaration.getParam(0).type.describe() != "net.minecraft.world.InteractionHand") continue
            require(typeScope(reference.scope, types)) { "Static hand slot reference needs a source type qualifier: $reference" }
            require(!JavaParserFactory.getContext(reference, types).solveSymbol("com").isSolved) { "Hand slot helper package is shadowed by a source value: $reference" }
            val helper = target(project)
            actions += reference to { reference.setScope(TypeExpr(StaticJavaParser.parseClassOrInterfaceType(helper))) }
            used = true
        }
        if (actions.isNotEmpty()) for (imported in unit.imports.filter { it.isStatic && !it.isAsterisk && it.nameAsString.endsWith(".$method") }) {
            val importedOwner = runCatching { types.solveType(imported.nameAsString.substringBeforeLast('.')) }.getOrNull() ?: continue
            if (importedOwner.qualifiedName == owner || importedOwner.allAncestors.any { it.qualifiedName == owner }) actions += imported to { imported.remove() }
        }
        return actions
    }

    fun generated(project: Path): Map<Path, String> {
        if (!used) return emptyMap()
        val helper = target(project)
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyHandSlots.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", helper.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${helper.replace('.', '/')}.java") to source)
    }

    companion object { val names = listOf("net.minecraft.world.entity.LivingEntity", "getSlotForHand") }
}
