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
    private val listeners = mutableSetOf<Path>()
    private val listener = "net.minecraft.world.ContainerListener"
    private val container = "net.minecraft.world.SimpleContainer"
    private fun pkg(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.inventory"

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver, mixins: Neo2612GeneratedMixins): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        if (unit.imports.any { it.nameAsString == listener } ||
            unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any {
                it.nameAsString == "ContainerListener" && runCatching { it.resolve().describe() }.getOrNull() == listener
            }) listeners.add(project)
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in setOf("addListener", "removeListener") || call.arguments.size != 1) continue
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (method.declaringType().qualifiedName != container || method.numberOfParams != 1 ||
                method.getParam(0).type.describe() != listener) continue
            val receiver = call.scope.orElse(null)
            require(receiver !is SuperExpr || receiver.typeName.isEmpty) { "Qualified super listener call: $call" }
            listeners.add(project)
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                name = "LegacyContainerListenerMixin",
                source = template(project, "LegacyContainerListenerMixin").replace("@INVENTORY@", pkg(project)),
                target = container, targetSource = "net/minecraft/world/SimpleContainer.java",
                targetSourceSha256 = "9a1faca8a4aa7fb724816e9a747ba6de4c0249a7d161aec0597b0ea6296e38b7",
                family = "SimpleContainer change listeners"))
            actions += {
                val scope = call.scope.orElse(null)
                call.setScope(StaticJavaParser.parseExpression(pkg(project) + ".LegacyContainerListener"))
                call.arguments.add(0, if (scope == null || scope is SuperExpr) ThisExpr() else scope)
            }
        }
        for (field in unit.findAll(FieldAccessExpr::class.java)) {
            if (field.nameAsString !in setOf("armor", "offhand")) continue
            val binding = try {
                Neo2612Resolution.field(field, types)
            } catch (failure: RuntimeException) {
                if (isPackagePrefix(field, types)) continue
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

    private fun template(project: Path, name: String) =
        requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@ID@", Neo2612Datagen().modId(project).replace(Regex("[^a-zA-Z0-9_]"), "_"))

    fun generated(project: Path): Map<Path, String> = buildMap {
        fun emit(name: String) {
            val target = project.resolve("src/main/java/${pkg(project).replace('.', '/')}/$name.java")
            put(target, template(project, name).replace("@PACKAGE@", pkg(project)))
        }
        if (used) emit("LegacyInventoryLists")
        if (project in listeners) emit("LegacyContainerListener")
    }
}
