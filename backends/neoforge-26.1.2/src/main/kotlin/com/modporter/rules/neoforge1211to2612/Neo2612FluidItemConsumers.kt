// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.resolution.TypeSolver
import java.util.IdentityHashMap

/** Binds handlers whose only consumers are reads or transfers on a detached, single-item container. */
internal object Neo2612FluidItemConsumers {
    private const val ITEM = "net.minecraft.world.item.ItemStack"
    private const val HANDLER = "net.neoforged.neoforge.fluids.capability.IFluidHandlerItem"
    private const val BUCKET = "net.neoforged.neoforge.fluids.capability.wrappers.FluidBucketWrapper"
    private const val CREATE = "com.simibubi.create."
    private const val FILLING = CREATE + "content.fluids.transfer.GenericItemFilling"
    private const val DRAIN = CREATE + "compat.jei.category.ItemDrainCategory"
    private const val SPOUT = CREATE + "compat.jei.category.SpoutCategory"
    val createConsumers = setOf(FILLING, DRAIN, SPOUT)

    class CreatePlan(val access: Map<MethodCallExpr, String>, val edits: List<() -> Unit>)

    /** The pinned Create consumers borrow the source stack for reads and mutate only their own fresh copies. */
    fun createPlan(unit: CompilationUnit, sourceOwner: String, bridge: String, types: TypeSolver): CreatePlan {
        val access = IdentityHashMap<MethodCallExpr, String>()
        fun bind(methodName: String, vararg expected: Pair<String, String>) {
            val method = unit.types.single().getMethodsByName(methodName).single()
            val lookups = method.findAll(MethodCallExpr::class.java).filter { call ->
                call.nameAsString == "getCapability" && call.arguments.singleOrNull()?.toString() == "Capabilities.FluidHandler.ITEM"
            }
            require(lookups.size == expected.size) { "Create fluid item lookups changed in $methodName" }
            lookups.zip(expected).forEach { (lookup, binding) ->
                require(lookup.scope.orElseThrow().toString() == binding.first)
                access[lookup] = binding.second
            }
        }
        val edits = mutableListOf<() -> Unit>()
        when (sourceOwner) {
            DRAIN, SPOUT -> bind("consumeRecipes", "stack" to "read", "copy" to "detachedCopy")
            FILLING -> {
                bind("canItemBeFilled", "stack" to "read")
                bind("getRequiredAmountForItem", "stack" to "simulation")
                bind("fillItem", "split" to "detached")
                val valid = unit.types.single().getMethodsByName("isFluidHandlerValid").single()
                val comparison = valid.findAll(BinaryExpr::class.java).single {
                    it.operator == BinaryExpr.Operator.EQUALS && (it.right as? ClassExpr)?.type?.resolve()?.describe() == BUCKET
                }
                val left = comparison.left.asMethodCallExpr()
                require(left.nameAsString == "getClass" && left.arguments.isEmpty())
                val milk = valid.findAll(InstanceOfExpr::class.java).single {
                    it.type.resolve().describe() == "net.minecraft.world.item.MilkBucketItem"
                }
                val enclosed = milk.parentNode.orElseThrow() as EnclosedExpr
                val rejectedMilk = enclosed.parentNode.orElseThrow() as UnaryExpr
                require(rejectedMilk.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT && milk.expression.toString() == "item")
                val required = unit.types.single().getMethodsByName("getRequiredAmountForItem").single()
                val test = required.findAll(InstanceOfExpr::class.java).single { it.type.resolve().describe() == BUCKET }
                val cast = required.findAll(CastExpr::class.java).single { it.type.resolve().describe() == BUCKET }
                val operation = (cast.parentNode.orElseThrow() as EnclosedExpr).parentNode.orElseThrow() as MethodCallExpr
                require(operation.nameAsString == "getFluid" && operation.arguments.isEmpty() && owner(operation, types) == BUCKET)
                edits += {
                    fun helper(name: String, value: Expression) =
                        MethodCallExpr(StaticJavaParser.parseExpression(bridge), name).addArgument(value.clone())
                    check(comparison.replace(helper("isExactBucketWrapper", left.scope.orElseThrow())))
                    check(test.replace(helper("isBucketWrapper", test.expression)))
                    check(operation.replace(helper("bucketFluid", cast.expression)))
                    check(rejectedMilk.replace(StaticJavaParser.parseExpression("item != Items.MILK_BUCKET")))
                    unit.imports.removeIf {
                        it.nameAsString == BUCKET || it.nameAsString == "net.minecraft.world.item.MilkBucketItem"
                    }
                }
            }
        }
        return CreatePlan(access, edits)
    }

    fun entry(call: MethodCallExpr, modId: String, types: TypeSolver): String? {
        val body = call.findAncestor(MethodDeclaration::class.java).orElse(null)?.body?.orElse(null) ?: return null
        val lazy = "com.modporter.generated.$modId.compat.LazyOptional"
        val optional = call.parentNode.orElse(null) as? MethodCallExpr
        val handlers = if (optional != null && optional.nameAsString == "ofNullable") {
            if (optional.arguments.singleOrNull() !== call || owner(optional, types) != lazy) return null
            val local = initializedBy(optional) ?: return null
            if (!hasType(local, "$lazy<$HANDLER>")) return null
            val aliases = mutableListOf<List<NameExpr>>()
            for (use in uses(body, local) ?: return null) {
                val invocation = memberUse(use) ?: return null
                if (owner(invocation, types) != lazy) return null
                when (invocation.nameAsString) {
                    "isPresent" -> if (invocation.arguments.isNotEmpty()) return null
                    "orElse" -> {
                        if (invocation.arguments.singleOrNull()?.isNullLiteralExpr != true) return null
                        val handler = initializedBy(invocation) ?: return null
                        if (!hasType(handler, HANDLER)) return null
                        aliases += uses(body, handler) ?: return null
                    }
                    "ifPresent" -> {
                        val callback = invocation.arguments.singleOrNull() as? LambdaExpr ?: return null
                        val parameter = callback.parameters.singleOrNull() ?: return null
                        if (!parameter.type.isUnknownType) return null
                        aliases += uses(callback.body, parameter) ?: return null
                    }
                    else -> return null
                }
            }
            aliases.flatten()
        } else {
            val handler = initializedBy(call) ?: return null
            if (!hasType(handler, HANDLER)) return null
            uses(body, handler) ?: return null
        }
        var writesOrReplaces = false
        for (use in handlers) {
            val parent = use.parentNode.orElse(null)
            if (parent is BinaryExpr &&
                parent.operator in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS) &&
                (if (parent.left === use) parent.right else parent.left).isNullLiteralExpr) continue
            val method = memberUse(use) ?: return null
            when (method.nameAsString) {
                "getTanks" -> if (method.arguments.isNotEmpty()) return null
                "getTankCapacity" -> if (method.arguments.size != 1) return null
                "getFluidInTank" -> {
                    // Native resources materialize a stack for the read. Its identity may not escape.
                    val operation = memberUse(method) ?: return null
                    if (method.arguments.size != 1 || operation.arguments.isNotEmpty() ||
                        operation.nameAsString !in setOf("getAmount", "getFluid", "isEmpty")) return null
                }
                "fill", "drain" -> {
                    if (method.arguments.size != 2) return null
                    writesOrReplaces = true
                }
                "getContainer" -> {
                    val copy = memberUse(method) ?: return null
                    if (method.arguments.isNotEmpty() || copy.nameAsString != "copy" || copy.arguments.isNotEmpty()) return null
                    writesOrReplaces = true
                }
                else -> return null
            }
        }
        if (!writesOrReplaces) return "read"
        return if (detachedSingle(call, body, types)) "detached" else null
    }

    private fun detachedSingle(call: MethodCallExpr, body: BlockStmt, types: TypeSolver): Boolean {
        val stack = call.scope.orElse(null) as? NameExpr ?: return false
        val local = declaration(stack) as? VariableDeclarator ?: return false
        if (!hasType(local, ITEM)) return false
        val copy = local.initializer.orElse(null) as? MethodCallExpr ?: return false
        if (copy.nameAsString != "copy" || copy.arguments.isNotEmpty() || owner(copy, types) != ITEM) return false
        val uses = uses(body, local) ?: return false
        if (uses.size != 2 || uses.none { it === stack }) return false
        val setter = memberUse(uses.single { it !== stack }) ?: return false
        val count = setter.arguments.singleOrNull() as? IntegerLiteralExpr ?: return false
        if (setter.nameAsString != "setCount" || count.value != "1" || owner(setter, types) != ITEM) return false
        val initialized = local.findAncestor(ExpressionStmt::class.java).orElse(null) ?: return false
        val initializedIn = initialized.parentNode.orElse(null) as? BlockStmt ?: return false
        val countSet = setter.parentNode.orElse(null) as? ExpressionStmt ?: return false
        val lookup = call.findAncestor(ExpressionStmt::class.java).orElse(null) ?: return false
        if (countSet.parentNode.orElse(null) !== initializedIn || lookup.parentNode.orElse(null) !== initializedIn) return false
        val statements = initializedIn.statements
        val definitionIndex = statements.indexOfFirst { it === initialized }
        val countIndex = statements.indexOfFirst { it === countSet }
        val lookupIndex = statements.indexOfFirst { it === lookup }
        return definitionIndex >= 0 && definitionIndex < countIndex && countIndex < lookupIndex
    }

    private fun initializedBy(expression: Expression): VariableDeclarator? =
        (expression.parentNode.orElse(null) as? VariableDeclarator)?.takeIf {
            it.initializer.orElse(null) === expression && it.parentNode.orElse(null) is VariableDeclarationExpr
        }

    private fun memberUse(receiver: Expression): MethodCallExpr? =
        (receiver.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === receiver }

    private fun hasType(local: VariableDeclarator, type: String): Boolean =
        runCatching { local.type.resolve().describe() == type }.getOrDefault(false)

    private fun owner(call: MethodCallExpr, types: TypeSolver): String? =
        runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()

    private fun declaration(name: NameExpr): Node? = when (val node = runCatching { name.resolve().toAst().orElse(null) }.getOrNull()) {
        is Parameter, is VariableDeclarator -> node
        is VariableDeclarationExpr -> node.variables.singleOrNull { it.nameAsString == name.nameAsString }
        else -> null
    }

    private fun uses(body: Node, variable: Node): List<NameExpr>? {
        val name = when (variable) {
            is VariableDeclarator -> variable.nameAsString
            is Parameter -> variable.nameAsString
            else -> return null
        }
        val references = body.findAll(NameExpr::class.java).filter { it.nameAsString == name }
        return references.takeIf { it.all { use -> declaration(use) === variable } }
    }
}
