package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.*

/** Preserve the old numeric tag sentinel and single evaluation of the receiver/key/type. */
class Neo2612NbtContracts {
    private var helper: String? = null
    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        val actions = mutableListOf<Pair<MethodCallExpr, () -> Unit>>()
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in setOf("contains", "getList", "loadAllItems", "saveAllItems", "parse", "parseOptional", "save", "saveOptional", "copyTag") }) {
            if (call.nameAsString in setOf("contains", "getList") && call.arguments.size != 2) continue
            val resolution = runCatching { call.resolve() }
            val owner = resolution.getOrNull()?.declaringType()?.qualifiedName ?: run {
                // Stream generic inference can erase the lambda argument to Object. A static,
                // uniquely shaped source API is still identifiable without guessing an overload.
                val scope = call.scope.orElse(null) ?: throw resolution.exceptionOrNull()!!
                val text = scope.toString()
                val candidates = listOf("net.minecraft.world.item.ItemStack", "net.minecraft.world.ContainerHelper")
                val expected = candidates.singleOrNull { text == it || text == it.substringAfterLast('.') }
                    ?: throw resolution.exceptionOrNull()!!
                val context = JavaParserFactory.getContext(scope, types)
                require(!context.solveSymbol(text.substringBefore('.')).isSolved) { "Static serialization scope is a value: $scope" }
                val declaration = context.solveType(text).correspondingDeclaration.asReferenceType()
                require(declaration.qualifiedName == expected)
                require(declaration.declaredMethods.count { it.name == call.nameAsString && it.numberOfParams == call.arguments.size } == 1) {
                    "Serialization overload is ambiguous: $call"
                }
                expected
            }
            val instance = owner == "net.minecraft.nbt.CompoundTag" && call.nameAsString in setOf("contains", "getList") ||
                owner == "net.minecraft.world.item.ItemStack" && call.nameAsString in setOf("save", "saveOptional")
            val static = owner == "net.minecraft.world.ContainerHelper" && call.nameAsString in setOf("loadAllItems", "saveAllItems") ||
                owner == "net.minecraft.world.item.ItemStack" && call.nameAsString in setOf("parse", "parseOptional")
            var blockEntityStack: com.github.javaparser.ast.expr.Expression? = null
            if (owner == "net.minecraft.world.item.component.CustomData" && call.nameAsString == "copyTag" && call.scope.orElse(null) is MethodCallExpr) {
                val component = call.scope.orElseThrow() as MethodCallExpr
                if (component.nameAsString == "getOrDefault" && component.arguments.size == 2 && component.scope.isPresent &&
                    field(component.getArgument(0), "net.minecraft.core.component.DataComponents", "BLOCK_ENTITY_DATA") &&
                    field(component.getArgument(1), "net.minecraft.world.item.component.CustomData", "EMPTY") &&
                    component.scope.orElseThrow().calculateResolvedType().asReferenceType().qualifiedName == "net.minecraft.world.item.ItemStack" &&
                    component.resolve().declaringType().qualifiedName in setOf("net.minecraft.world.item.ItemStack", "net.minecraft.core.component.DataComponentHolder")) {
                    blockEntityStack = component.scope.orElseThrow()
                }
            }
            if (!instance && !static && blockEntityStack == null) continue
            require(call.scope.isPresent)
            if (static) require(call.scope.orElseThrow().toString() in setOf(owner, owner.substringAfterLast('.'))) {
                "Static NBT adapter has a receiver expression with evaluation effects: $call"
            }
            val properties = Properties().apply { project.resolve("gradle.properties").inputStream().use { load(it) } }
            val mod = properties.getProperty("mod_id") ?: properties.getProperty("modid")
            require(mod != null && mod.matches(Regex("[a-z][a-z0-9_]{1,63}")))
            helper = "com.modporter.generated.$mod.v2612.nbt.LegacyNbt"
            val stack = blockEntityStack
            val target = when {
                stack != null -> "blockEntityTag"
                owner == "net.minecraft.world.item.ItemStack" -> when (call.nameAsString) {
                    "save" -> "saveItem"
                    "saveOptional" -> "saveOptionalItem"
                    "parse" -> "parseItem"
                    else -> "parseOptionalItem"
                }
                else -> call.nameAsString
            }
            actions += call to {
                val arguments = NodeList<com.github.javaparser.ast.expr.Expression>()
                if (stack != null) arguments.add(stack.clone())
                else {
                    if (instance) arguments.add(call.scope.orElseThrow().clone())
                    call.arguments.forEach { arguments.add(it.clone()) }
                }
                call.setScope(StaticJavaParser.parseExpression(helper))
                call.setName(target)
                call.setArguments(arguments)
            }
        }
        return actions.sortedByDescending { (call, _) -> call.ancestorsDepth() }.map { it.second }
    }
    private fun MethodCallExpr.ancestorsDepth(): Int {
        var node: com.github.javaparser.ast.Node? = this
        var depth = 0
        while (node != null) { depth++; node = node.parentNode.orElse(null) }
        return depth
    }
    private fun field(expression: com.github.javaparser.ast.expr.Expression, owner: String, name: String): Boolean {
        val declaration = when (expression) {
            is com.github.javaparser.ast.expr.FieldAccessExpr -> expression.resolve()
            is com.github.javaparser.ast.expr.NameExpr -> expression.resolve()
            else -> return false
        }
        return declaration.isField && declaration.name == name && declaration.asField().declaringType().qualifiedName == owner
    }
    fun generated(project: Path): Map<Path, String> {
        val qualified = helper ?: return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyNbt.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", qualified.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${qualified.replace('.', '/')}.java") to source)
    }
}
