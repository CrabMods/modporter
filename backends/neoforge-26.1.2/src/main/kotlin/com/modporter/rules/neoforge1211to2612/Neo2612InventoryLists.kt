package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.SynchronizedStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path

/**
 * 1.21.1 `Inventory.armor` / `Inventory.offhand` were public live `NonNullList`s; 26.1.2 keeps those slots in the
 * player's equipment behind `getItem`/`setItem` at the same container indices (`Inventory.EQUIPMENT_SLOT_MAPPING`:
 * FEET..HEAD 36-39, offhand `SLOT_OFFHAND` 40, evidence: 26.1.2 `Inventory.java`). Each access becomes a
 * `NonNullList` backed by those slots (generated `LegacyInventoryLists`), evaluating the receiver once like the
 * field access did. A field's identity (`==`, `!=`, `synchronized`) has no counterpart and fails closed.
 */
class Neo2612InventoryLists {
    private var used = false
    private fun pkg(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.inventory"

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (field in unit.findAll(FieldAccessExpr::class.java)) {
            if (field.nameAsString !in setOf("armor", "offhand")) continue
            val binding = try {
                Neo2612Resolution.field(field, types)
            } catch (failure: RuntimeException) {
                if (isPackagePrefix(field, types)) continue
                val owner = runCatching { Neo2612Resolution.unwrapReferenceDecl(field.scope, types) }.getOrNull()
                if (owner != null && owner.qualifiedName != "net.minecraft.world.entity.player.Inventory" &&
                    runCatching { owner.allAncestors.none { it.qualifiedName == "net.minecraft.world.entity.player.Inventory" } }.getOrDefault(true)) continue
                throw failure
            }
            if (!binding.isField || binding.asField().declaringType().qualifiedName != "net.minecraft.world.entity.player.Inventory") continue
            val parent = field.parentNode.orElseThrow()
            require(!(parent is BinaryExpr && parent.operator in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS)) &&
                !(parent is SynchronizedStmt && parent.expression === field)) {
                "Inventory ${field.nameAsString} list identity has no 26.1.2 counterpart: $parent"
            }
            used = true
            val helper = pkg(project) + ".LegacyInventoryLists"
            actions += { field.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper), field.nameAsString, NodeList(field.scope.clone()))) }
        }
        return actions
    }

    /** A segment of a resolved fully qualified type, such as `example.armor.Backtank`, is not a field read. */
    private fun isPackagePrefix(field: FieldAccessExpr, types: TypeSolver): Boolean = runCatching {
        val prefix = generateSequence<Expression>(field) { (it as? FieldAccessExpr)?.scope }.toList()
        val first = prefix.last() as? NameExpr ?: return@runCatching false
        val context = JavaParserFactory.getContext(field, types)
        if (context.solveSymbol(first.nameAsString).isSolved || context.solveType(first.nameAsString).isSolved ||
            prefix.any { types.tryToSolveType(it.toString()).isSolved }) return@runCatching false
        generateSequence(field) { current ->
            (current.parentNode.orElse(null) as? FieldAccessExpr)?.takeIf { it.scope === current }
        }.drop(1).any { types.tryToSolveType(it.toString()).isSolved }
    }.getOrDefault(false)

    fun generated(project: Path): Map<Path, String> {
        if (!used) return emptyMap()
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyInventoryLists.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg(project))
        return mapOf(project.resolve("src/main/java/${pkg(project).replace('.', '/')}/LegacyInventoryLists.java") to template)
    }
}
