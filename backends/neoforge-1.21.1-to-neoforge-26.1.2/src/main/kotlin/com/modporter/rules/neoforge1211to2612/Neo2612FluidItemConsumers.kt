// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.TypeSolver
import java.util.IdentityHashMap

/** Binds handlers whose only consumers are reads or transfers on a detached, single-item container. */
internal object Neo2612FluidItemConsumers {
    private const val ITEM = "net.minecraft.world.item.ItemStack"
    private const val HANDLER = "net.neoforged.neoforge.fluids.capability.IFluidHandlerItem"
    private const val FLUID_STACK = "net.neoforged.neoforge.fluids.FluidStack"
    private const val BUCKET = "net.neoforged.neoforge.fluids.capability.wrappers.FluidBucketWrapper"
    private const val IN_PLACE_TEMPLATE = "net.neoforged.neoforge.fluids.capability.templates.FluidHandlerItemStack"
    private const val CAP = "Capabilities.FluidHandler.ITEM"

    class ConsumerPlan(val access: Map<MethodCallExpr, String>, val edits: List<() -> Unit>)

    /** Consumers matching a read-only probe plus fresh-copy or detached-split mutation need no in-place stack writeback. */
    fun planConsumer(unit: CompilationUnit, bridge: String, types: TypeSolver): ConsumerPlan? {
        val owner = unit.types.singleOrNull() as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration ?: return null
        val access = IdentityHashMap<MethodCallExpr, String>()
        fun fluidLookups(method: MethodDeclaration) = method.findAll(MethodCallExpr::class.java).filter { call ->
            call.nameAsString == "getCapability" && call.arguments.singleOrNull()?.toString() == CAP
        }
        fun bind(methodName: String, vararg expected: Pair<String, String>) {
            val method = owner.getMethodsByName(methodName).single()
            val lookups = fluidLookups(method)
            require(lookups.size == expected.size) { "Fluid item lookups changed in $methodName" }
            lookups.zip(expected).forEach { (lookup, binding) ->
                require(lookup.scope.orElseThrow().toString() == binding.first)
                access[lookup] = binding.second
            }
        }
        val edits = mutableListOf<() -> Unit>()
        val consume = owner.getMethodsByName("consumeRecipes").singleOrNull()
        if (consume != null) {
            val lookups = fluidLookups(consume)
            if (lookups.size != 2) return null
            val firstScope = lookups[0].scope.orElse(null) as? NameExpr ?: return null
            val secondScope = lookups[1].scope.orElse(null) as? NameExpr ?: return null
            val secondDecl = declaration(secondScope) as? VariableDeclarator ?: return null
            val copyInit = secondDecl.initializer.orElse(null) as? MethodCallExpr ?: return null
            if (copyInit.nameAsString != "copy" || copyInit.arguments.isNotEmpty() ||
                (copyInit.scope.orElse(null) as? NameExpr)?.nameAsString != firstScope.nameAsString) return null
            access[lookups[0]] = "read"
            access[lookups[1]] = "detachedCopy"
            return ConsumerPlan(access, edits)
        }
        val valid = owner.getMethodsByName("isFluidHandlerValid").singleOrNull() ?: return null
        val canFill = owner.getMethodsByName("canItemBeFilled").singleOrNull() ?: return null
        val required = owner.getMethodsByName("getRequiredAmountForItem").singleOrNull() ?: return null
        val fill = owner.getMethodsByName("fillItem").singleOrNull() ?: return null
        val comparison = valid.findAll(BinaryExpr::class.java).singleOrNull {
            it.operator == BinaryExpr.Operator.EQUALS &&
                runCatching { (it.right as? ClassExpr)?.type?.resolve()?.describe() == BUCKET }.getOrDefault(false)
        } ?: return null
        val left = comparison.left as? MethodCallExpr ?: return null
        if (left.nameAsString != "getClass" || left.arguments.isNotEmpty()) return null
        val milk = valid.findAll(InstanceOfExpr::class.java).singleOrNull {
            runCatching { it.type.resolve().describe() == "net.minecraft.world.item.MilkBucketItem" }.getOrDefault(false)
        } ?: return null
        val enclosed = milk.parentNode.orElse(null) as? EnclosedExpr ?: return null
        val rejectedMilk = enclosed.parentNode.orElse(null) as? UnaryExpr ?: return null
        if (rejectedMilk.operator != UnaryExpr.Operator.LOGICAL_COMPLEMENT || milk.expression.toString() != "item") return null
        val test = required.findAll(InstanceOfExpr::class.java).singleOrNull {
            runCatching { it.type.resolve().describe() == BUCKET }.getOrDefault(false)
        } ?: return null
        val cast = required.findAll(CastExpr::class.java).singleOrNull {
            runCatching { it.type.resolve().describe() == BUCKET }.getOrDefault(false)
        } ?: return null
        val operation = ((cast.parentNode.orElse(null) as? EnclosedExpr)?.parentNode?.orElse(null) as? MethodCallExpr)
            ?.takeIf { it.nameAsString == "getFluid" && it.arguments.isEmpty() && owner(it, types) == BUCKET }
            ?: return null
        if (fluidLookups(canFill).singleOrNull()?.scope?.orElse(null)?.toString() != "stack" ||
            fluidLookups(required).singleOrNull()?.scope?.orElse(null)?.toString() != "stack" ||
            fluidLookups(fill).singleOrNull()?.scope?.orElse(null)?.toString() != "split") return null
        bind("canItemBeFilled", "stack" to "read")
        bind("getRequiredAmountForItem", "stack" to "simulation")
        bind("fillItem", "split" to "detached")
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
        return ConsumerPlan(access, edits)
    }

    fun entry(call: MethodCallExpr, modId: String, types: TypeSolver, projectUnits: List<CompilationUnit> = emptyList()): String? {
        privateHelperEntry(call, types)?.let { return it }
        val body = call.findAncestor(MethodDeclaration::class.java).orElse(null)?.body?.orElse(null)
            ?: call.findAncestor(com.github.javaparser.ast.body.ConstructorDeclaration::class.java).orElse(null)?.body
            ?: return if (isFreshStackExpr(call.scope.orElse(null), types)) "open" else null
        val lazy = "com.modporter.generated.$modId.compat.LazyOptional"
        val optional = call.parentNode.orElse(null) as? MethodCallExpr
        val handlers = if (optional != null && optional.nameAsString == "ofNullable") {
            if (optional.arguments.singleOrNull() !== call || owner(optional, types) != lazy) return null
            val direct = memberUse(optional)
            if (direct != null && owner(direct, types) == lazy) {
                when (direct.nameAsString) {
                    "ifPresent" -> {
                        val callback = direct.arguments.singleOrNull() as? LambdaExpr ?: return null
                        val parameter = callback.parameters.singleOrNull() ?: return null
                        if (!parameter.type.isUnknownType && !runCatching { parameter.type.resolve().describe() == HANDLER }.getOrDefault(false)) return null
                        uses(callback.body, parameter) ?: return null
                    }
                    "orElse" -> {
                        if (direct.arguments.singleOrNull()?.isNullLiteralExpr != true) return null
                        val handler = initializedBy(direct) ?: return if (isFreshStackExpr(call.scope.orElse(null), types)) "open" else null
                        if (!hasType(handler, HANDLER)) return null
                        uses(body, handler) ?: return null
                    }
                    else -> return null
                }
            } else {
                val local = initializedBy(optional) ?: return if (isFreshStackExpr(call.scope.orElse(null), types)) "open" else null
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
            }
        } else {
            val handler = initializedBy(call)
                ?: return if (isFreshStackExpr(call.scope.orElse(null), types)) "open" else null
            if (!hasType(handler, HANDLER)) return null
            uses(body, handler) ?: return null
        }
        val classification = classifyHandlerUses(handlers, body, types)
        if (classification == UseKind.READ_ONLY) return "read"
        if (classification == UseKind.MUTATES) {
            if (detachedSingle(call, body, types)) return "detached"
            if (isFreshStackExpr(call.scope.orElse(null), types)) return "open"
        }
        if (projectHasOnlyInPlaceFluidItems(projectUnits, types) && !detachedLocalReturningScope(call, body, types)) {
            return "inPlace"
        }
        return null
    }

    private enum class UseKind { READ_ONLY, MUTATES, ESCAPES }

    private fun classifyHandlerUses(handlers: List<NameExpr>, body: Node, types: TypeSolver, allowFluidStackArg: Boolean = false): UseKind {
        var writesOrReplaces = false
        for (use in handlers) {
            val parent = use.parentNode.orElse(null)
            if (parent is BinaryExpr &&
                parent.operator in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS) &&
                (if (parent.left === use) parent.right else parent.left).isNullLiteralExpr) continue
            if (parent is InstanceOfExpr && parent.expression === use) continue
            val method = memberUse(use) ?: return UseKind.ESCAPES
            when (method.nameAsString) {
                "getTanks" -> if (method.arguments.isNotEmpty()) return UseKind.ESCAPES
                "getTankCapacity" -> if (method.arguments.size != 1) return UseKind.ESCAPES
                "isFluidValid" -> if (method.arguments.size != 2) return UseKind.ESCAPES
                "getFluidInTank" -> {
                    if (method.arguments.size != 1) return UseKind.ESCAPES
                    val operation = memberUse(method)
                    if (operation != null) {
                        if (operation.arguments.isNotEmpty() || operation.nameAsString !in setOf("getAmount", "getFluid", "isEmpty")) {
                            return UseKind.ESCAPES
                        }
                    } else {
                        val localFluid = initializedBy(method)
                        val asCallArg = (method.parentNode.orElse(null) as? MethodCallExpr)?.arguments?.any { it === method } == true
                        if (localFluid != null) {
                            if (!pureFluidStackReads(body, localFluid, types)) return UseKind.ESCAPES
                        } else if (!allowFluidStackArg && !asCallArg) {
                            return UseKind.ESCAPES
                        }
                    }
                }
                "fill", "drain" -> {
                    if (method.arguments.size != 2) return UseKind.ESCAPES
                    if (!isSimulateAction(method.getArgument(1))) writesOrReplaces = true
                }
                "getContainer" -> {
                    val copy = memberUse(method)
                    if (method.arguments.isEmpty() && copy != null && copy.nameAsString == "copy" && copy.arguments.isEmpty()) {
                        writesOrReplaces = true
                    } else if (method.arguments.isEmpty()) {
                        writesOrReplaces = true
                    } else {
                        return UseKind.ESCAPES
                    }
                }
                else -> return UseKind.ESCAPES
            }
        }
        return if (writesOrReplaces) UseKind.MUTATES else UseKind.READ_ONLY
    }

    private fun pureFluidStackReads(body: Node, local: VariableDeclarator, types: TypeSolver): Boolean {
        if (!hasType(local, FLUID_STACK)) return false
        val stackUses = uses(body, local) ?: return false
        val readMethods = setOf("getAmount", "getFluid", "isEmpty", "copy", "getComponents", "getComponentsPatch", "getOrDefault", "has", "is")
        for (use in stackUses) {
            val member = memberUse(use)
            if (member != null) {
                if (member.nameAsString !in readMethods) return false
                continue
            }
            val parent = use.parentNode.orElse(null)
            if (parent is MethodCallExpr && parent.nameAsString in setOf("isSameFluidSameComponents", "isSameFluid") &&
                owner(parent, types) == FLUID_STACK) continue
            if (parent is BinaryExpr && parent.operator in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS) &&
                (if (parent.left === use) parent.right else parent.left).isNullLiteralExpr) continue
            return false
        }
        return true
    }

    private fun isSimulateAction(expression: Expression): Boolean {
        val unwrapped = generateSequence(expression) { (it as? EnclosedExpr)?.inner }.last()
        return when (unwrapped) {
            is FieldAccessExpr -> unwrapped.nameAsString == "SIMULATE"
            is NameExpr -> unwrapped.nameAsString == "SIMULATE"
            else -> false
        }
    }

    private fun isFreshStackExpr(expression: Expression?, types: TypeSolver): Boolean {
        if (expression == null) return false
        val unwrapped = generateSequence(expression) { (it as? EnclosedExpr)?.inner }.last()
        return when (unwrapped) {
            is ObjectCreationExpr -> runCatching { unwrapped.type.resolve().describe() == ITEM }.getOrDefault(false)
            is MethodCallExpr -> when (unwrapped.nameAsString) {
                "copy", "copyWithCount", "split" -> owner(unwrapped, types) == ITEM
                "getContainer" -> unwrapped.arguments.isEmpty() && owner(unwrapped, types) == HANDLER
                else -> false
            }
            else -> false
        }
    }

    private fun privateHelperEntry(call: MethodCallExpr, types: TypeSolver): String? {
        val scope = call.scope.orElse(null) as? NameExpr ?: return null
        val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        if (!enclosing.isPrivate || enclosing.parameters.size != 1) return null
        val param = enclosing.getParameter(0)
        if ((runCatching { scope.resolve() }.getOrNull() as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserParameterDeclaration)?.wrappedNode !== param &&
            declaration(scope) !== param) return null
        if (runCatching { param.type.resolve().describe() != ITEM || enclosing.type.resolve().describe() != HANDLER }.getOrDefault(true)) {
            return null
        }
        val body = enclosing.body.orElse(null) ?: return null
        if (!isSimpleHandlerReturnBody(call, body, param)) return null
        val topType = generateSequence<TypeDeclaration<*>>(enclosing.findAncestor(TypeDeclaration::class.java).orElse(null)) { t ->
            t.parentNode.orElse(null) as? TypeDeclaration<*>
        }.lastOrNull() ?: return null
        val sig = runCatching { enclosing.resolve().qualifiedSignature }.getOrNull()
        val hasMethodRef = topType.findAll(MethodReferenceExpr::class.java).any { it.identifier == enclosing.nameAsString }
        if (hasMethodRef) return null
        val calls = topType.findAll(MethodCallExpr::class.java).filter { c ->
            c.nameAsString == enclosing.nameAsString && c.arguments.size == 1 &&
                (sig == null || runCatching { c.resolve().qualifiedSignature }.getOrElse { sig } == sig)
        }
        if (calls.isEmpty()) return null
        for (site in calls) {
            val arg = site.getArgument(0)
            if (isFreshStackExpr(arg, types)) continue
            val siteMethod = site.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
            val siteBody = siteMethod.body.orElse(null) ?: return null
            val argName = arg as? NameExpr
            if (argName != null && unusedAfter(argName, site, siteBody)) continue
            val boundLocal = initializedBy(site)
            if (boundLocal != null && hasType(boundLocal, HANDLER)) {
                val siteUses = uses(siteBody, boundLocal)
                if (siteUses != null && classifyHandlerUses(siteUses, siteBody, types, allowFluidStackArg = true) == UseKind.READ_ONLY) continue
            }
            return null
        }
        return "open"
    }

    private fun isSimpleHandlerReturnBody(call: MethodCallExpr, body: BlockStmt, param: Parameter): Boolean {
        val paramUses = body.findAll(NameExpr::class.java).filter {
            it.nameAsString == param.nameAsString && declaration(it) === param
        }
        if (paramUses.size != 1 || paramUses.single() !== call.scope.orElse(null)) return false
        val directReturn = (call.parentNode.orElse(null) as? ReturnStmt)?.expression?.orElse(null) === call
        if (directReturn && body.statements.size == 1) return true
        val local = initializedBy(call) ?: return false
        val localUses = uses(body, local) ?: return false
        return localUses.all { u ->
            val p = u.parentNode.orElse(null)
            (p is ReturnStmt && p.expression.orElse(null) === u) ||
                (p is BinaryExpr && p.operator in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS) &&
                    (if (p.left === u) p.right else p.left).isNullLiteralExpr)
        }
    }

    private fun unusedAfter(arg: NameExpr, callSite: MethodCallExpr, body: BlockStmt): Boolean {
        val decl = declaration(arg) as? VariableDeclarator ?: return false
        val varUses = uses(body, decl) ?: return false
        val pos = callSite.begin.orElse(null) ?: return false
        return varUses.all { u ->
            u === arg || (u.begin.orElse(null)?.let { it.line < pos.line || (it.line == pos.line && it.column <= pos.column) } == true)
        }
    }

    private fun projectHasOnlyInPlaceFluidItems(units: List<CompilationUnit>, types: TypeSolver): Boolean {
        if (units.isEmpty()) return false
        var hasInPlace = false
        for (u in units) {
            for (creation in u.findAll(ObjectCreationExpr::class.java)) {
                val resolved = runCatching { Neo2612Resolution.type(creation, types).asReferenceType().qualifiedName }.getOrNull() ?: continue
                if (resolved == IN_PLACE_TEMPLATE) hasInPlace = true
                if (resolved == BUCKET || runCatching { types.solveType(resolved).allAncestors.any { it.qualifiedName == BUCKET } }.getOrDefault(false)) {
                    return false
                }
            }
        }
        return hasInPlace
    }

    private fun detachedLocalReturningScope(call: MethodCallExpr, body: BlockStmt, types: TypeSolver): Boolean {
        val scope = call.scope.orElse(null) as? NameExpr ?: return false
        val local = declaration(scope) as? VariableDeclarator ?: return false
        val init = local.initializer.orElse(null) as? MethodCallExpr ?: return false
        if (init.nameAsString != "copy" || owner(init, types) != ITEM) return false
        val varUses = uses(body, local) ?: return true
        return varUses.any { u -> u.parentNode.orElse(null) is ReturnStmt }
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
        local.type.isVarType || runCatching { local.type.resolve().describe() == type }.getOrDefault(false)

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
