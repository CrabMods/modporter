package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.resolution.TypeSolver

/** Component-backed ItemStackHandler subclasses and composite list-backed BlockEntity handlers. */
internal object Neo2612ItemComponentHandlers {
    private const val ITEM_STACK_HANDLER = "net.neoforged.neoforge.items.ItemStackHandler"
    private const val FLUID_TANK = "net.neoforged.neoforge.fluids.capability.templates.FluidTank"
    private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
    private const val ITEM_HANDLER_CAP = "net.neoforged.neoforge.capabilities.Capabilities.ItemHandler"
    private const val BLOCK_ENTITY = "net.minecraft.world.level.block.entity.BlockEntity"
    private const val ITEM_CONTAINER_CONTENTS = "net.minecraft.world.item.component.ItemContainerContents"
    private const val ITEM_ACCESS = "net.neoforged.neoforge.transfer.access.ItemAccess"
    private const val ITEM_ACCESS_HANDLER = "net.neoforged.neoforge.transfer.item.ItemAccessItemHandler"
    private const val ITEM_RESOURCE = "net.neoforged.neoforge.transfer.item.ItemResource"

    data class ComponentHandlerMatch(
        val type: ClassOrInterfaceDeclaration,
        val qualifiedName: String,
        val fieldName: String,
        val componentExpr: Expression,
        val ctor: ConstructorDeclaration,
        val onContentsChanged: MethodDeclaration,
        val hasIsItemValid: Boolean,
        val hasGetSlotLimit: Boolean
    )

    fun matchComponentHandler(
        type: ClassOrInterfaceDeclaration,
        unit: CompilationUnit,
        types: TypeSolver? = null
    ): ComponentHandlerMatch? {
        if (!type.isPrivate || !type.isStatic || type.isInterface || type.implementedTypes.isNotEmpty()) return null
        val qname = type.fullyQualifiedName.orElse(null) ?: return null
        val base = type.extendedTypes.singleOrNull() ?: return null
        if (runCatching { base.resolve().asReferenceType().qualifiedName }.getOrNull() != ITEM_STACK_HANDLER) return null
        if (type.members.any { it is InitializerDeclaration || it is TypeDeclaration<*> }) return null

        val fields = type.fields
        if (fields.size != 1) return null
        val fieldDecl = fields.single()
        val fieldVar = fieldDecl.variables.singleOrNull() ?: return null
        if (!fieldDecl.isPrivate || !fieldDecl.isFinal || fieldDecl.isStatic || fieldVar.initializer.isPresent) return null
        if (runCatching { fieldVar.type.resolve().describe() }.getOrNull() != ITEM_STACK) return null
        val fieldName = fieldVar.nameAsString

        val ctor = type.constructors.singleOrNull() ?: return null
        if (ctor.parameters.size != 2) return null
        if (runCatching { ctor.getParameter(0).type.resolve().describe() }.getOrNull() != ITEM_STACK ||
            ctor.getParameter(1).type.asString() != "int") return null
        val stackParam = ctor.getParameter(0).nameAsString
        val sizeParam = ctor.getParameter(1).nameAsString
        val ctorStmts = ctor.body.statements
        if (ctorStmts.size != 3) return null
        val superStmt = ctorStmts[0] as? ExplicitConstructorInvocationStmt ?: return null
        if (superStmt.isThis || superStmt.arguments.singleOrNull()?.toString() != sizeParam) return null
        val assignStmt = (ctorStmts[1] as? ExpressionStmt)?.expression as? AssignExpr ?: return null
        if (assignStmt.operator != AssignExpr.Operator.ASSIGN ||
            assignStmt.target.toString() !in setOf(fieldName, "this.$fieldName") ||
            assignStmt.value.toString() != stackParam) return null
        val copyCall = (ctorStmts[2] as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
        if (copyCall.nameAsString != "copyInto" || copyCall.arguments.size != 1 ||
            copyCall.getArgument(0).toString() !in setOf("stacks", "this.stacks")) return null
        val getOrDefault = copyCall.scope.orElse(null) as? MethodCallExpr ?: return null
        if (getOrDefault.nameAsString != "getOrDefault" || getOrDefault.arguments.size != 2 ||
            getOrDefault.scope.orElse(null)?.toString() !in setOf(stackParam, fieldName, "this.$fieldName")) return null
        if (runCatching { types?.let { Neo2612Resolution.type(getOrDefault.getArgument(1), it) }?.describe() ?: getOrDefault.getArgument(1).calculateResolvedType().describe() }.getOrNull() != ITEM_CONTAINER_CONTENTS &&
            !getOrDefault.getArgument(1).toString().endsWith("ItemContainerContents.EMPTY")) return null
        val compExpr = getOrDefault.getArgument(0)

        val notify = type.methods.singleOrNull { it.nameAsString == "onContentsChanged" } ?: return null
        if (notify.isStatic || notify.parameters.size != 1 || notify.getParameter(0).type.asString() != "int" || notify.body.isEmpty) return null
        val notifyStmt = (notify.body.get().statements.singleOrNull() as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
        if (notifyStmt.nameAsString != "set" || notifyStmt.arguments.size != 2 ||
            notifyStmt.scope.orElse(null)?.toString() !in setOf(fieldName, "this.$fieldName") ||
            notifyStmt.getArgument(0).toString() != compExpr.toString()) return null
        val fromItems = notifyStmt.getArgument(1) as? MethodCallExpr ?: return null
        if (fromItems.nameAsString != "fromItems" || fromItems.arguments.size != 1 ||
            fromItems.getArgument(0).toString() !in setOf("stacks", "this.stacks") ||
            runCatching { (types?.let { Neo2612Resolution.method(fromItems, it) } ?: fromItems.resolve()).declaringType().qualifiedName }.getOrNull() != ITEM_CONTAINER_CONTENTS) return null

        var hasValid = false
        var hasLimit = false
        for (method in type.methods) {
            if (method === notify) continue
            if (method.isStatic || method.body.isEmpty) return null
            val sig = method.nameAsString to method.parameters.map { runCatching { it.type.resolve().describe() }.getOrNull() }
            when (sig) {
                "isItemValid" to listOf("int", ITEM_STACK) -> hasValid = true
                "getSlotLimit" to listOf("int") -> hasLimit = true
                else -> return null
            }
            if (method.findAll(AssignExpr::class.java).isNotEmpty()) return null
            if (method.findAll(NameExpr::class.java).any { it.nameAsString in setOf(fieldName, "stacks") } ||
                method.findAll(FieldAccessExpr::class.java).any { it.nameAsString in setOf(fieldName, "stacks") }) return null
        }

        val creations = unit.findAll(ObjectCreationExpr::class.java).filter {
            !it.anonymousClassBody.isPresent &&
                runCatching { it.type.resolve().asReferenceType().qualifiedName }.getOrNull() == qname
        }
        if (creations.isEmpty()) return null
        val validCreations = creations.all { creation -> isComponentRegisterItemLambda(creation, types) != null }
        if (!validCreations) return null

        return ComponentHandlerMatch(type, qname, fieldName, compExpr, ctor, notify, hasValid, hasLimit)
    }

    /** Returns enclosing registerItem lambda when [creation] is its sole return `(stack, ctx) -> new H(stack, size)`. */
    fun isComponentRegisterItemLambda(creation: ObjectCreationExpr, types: TypeSolver? = null): LambdaExpr? {
        if (creation.arguments.size != 2) return null
        val exprStmt = creation.parentNode.orElse(null) as? ExpressionStmt ?: return null
        val lambda = (exprStmt.parentNode.orElse(null) as? LambdaExpr)
            ?.takeIf { exprStmt === it.body }
            ?: return null
        if (lambda.parameters.size != 2) return null
        val stackArg = creation.getArgument(0) as? NameExpr ?: return null
        if (stackArg.nameAsString != lambda.getParameter(0).nameAsString) return null
        val call = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (call.nameAsString != "registerItem" || call.arguments.size < 3 || call.getArgument(1) !== lambda) return null
        val cap = call.getArgument(0) as? FieldAccessExpr ?: return null
        val resolved = runCatching { types?.let { Neo2612Resolution.field(cap, it) } ?: cap.resolve() }.getOrNull() ?: return null
        if (!resolved.isField || resolved.name != "ITEM" ||
            resolved.asField().declaringType().qualifiedName != ITEM_HANDLER_CAP) return null
        return lambda
    }

    fun applyComponentHandlerEdits(match: ComponentHandlerMatch): () -> Unit = {
        val type = match.type
        type.extendedTypes[0] = StaticJavaParser.parseClassOrInterfaceType(ITEM_ACCESS_HANDLER)
        type.fields.single().remove()
        val sizeParam = match.ctor.getParameter(1).nameAsString
        match.ctor.setParameter(0, com.github.javaparser.ast.body.Parameter(
            StaticJavaParser.parseType(ITEM_ACCESS), "access"
        ))
        match.ctor.setBody(StaticJavaParser.parseBlock("{ super(access, ${match.componentExpr}, $sizeParam); }"))
        match.onContentsChanged.remove()
        if (match.hasIsItemValid) {
            type.getMethodsByName("isItemValid").forEach { m ->
                m.annotations.removeIf { it.nameAsString.endsWith("Override") }
            }
            type.addMember(StaticJavaParser.parseBodyDeclaration(
                "@Override public boolean isValid(int slot, $ITEM_RESOURCE resource) { return super.isValid(slot, resource) && isItemValid(slot, resource.toStack()); }"
            ))
        }
        if (match.hasGetSlotLimit) {
            type.getMethodsByName("getSlotLimit").forEach { m ->
                m.annotations.removeIf { it.nameAsString.endsWith("Override") }
            }
            type.addMember(StaticJavaParser.parseBodyDeclaration(
                "@Override protected int getCapacity(int index, $ITEM_RESOURCE resource) { return Math.min(getSlotLimit(index), super.getCapacity(index, resource)); }"
            ))
        }
    }

    /** Matches an inner BlockEntity composite handler backed by `List<Elem>` whose elements hold journaled storage. */
    fun matchCompositeBlockEntityHandler(
        type: ClassOrInterfaceDeclaration,
        interfaceFqn: String,
        elemFieldTypeFqn: String,
        types: TypeSolver? = null
    ): List<MethodCallExpr>? {
        if (type.isStatic || type.isInterface || type.extendedTypes.isNotEmpty() ||
            type.fields.isNotEmpty() || type.constructors.any { it.parameters.isNotEmpty() || !it.body.statements.isEmpty() } ||
            type.members.any { it is InitializerDeclaration || it is TypeDeclaration<*> }) return null
        val impls = type.implementedTypes.mapNotNull { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
        if (impls != listOf(interfaceFqn)) return null
        val be = type.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        val beDecl = runCatching { be.resolve() }.getOrNull() ?: return null
        if (beDecl.allAncestors.none { it.qualifiedName == BLOCK_ENTITY }) return null

        val listField = be.fields.firstNotNullOfOrNull { f ->
            if (!f.isFinal || f.isStatic) return@firstNotNullOfOrNull null
            val v = f.variables.singleOrNull() ?: return@firstNotNullOfOrNull null
            val resolved = runCatching { v.type.resolve().asReferenceType() }.getOrNull() ?: return@firstNotNullOfOrNull null
            if (resolved.qualifiedName != "java.util.List") return@firstNotNullOfOrNull null
            val elemType = resolved.typeParametersValues().singleOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()
                ?: return@firstNotNullOfOrNull null
            val elemAst = elemType.typeDeclaration.orElse(null)?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration
                ?: return@firstNotNullOfOrNull null
            val childField = elemAst.fields.flatMap { it.variables }.firstOrNull { cv ->
                runCatching { cv.type.resolve().asReferenceType().qualifiedName }.getOrNull() == elemFieldTypeFqn
            } ?: return@firstNotNullOfOrNull null
            val childFieldDecl = childField.parentNode.orElse(null) as? FieldDeclaration ?: return@firstNotNullOfOrNull null
            if (!childFieldDecl.isFinal) {
                val elemQname = elemType.qualifiedName
                val outsideCtorWrite = elemAst.findAll(AssignExpr::class.java).any { assign ->
                    val targetName = when (val t = assign.target) {
                        is NameExpr -> t.nameAsString
                        is FieldAccessExpr -> if (t.scope is ThisExpr) t.nameAsString else null
                        else -> null
                    }
                    targetName == childField.nameAsString &&
                        !assign.findAncestor(ConstructorDeclaration::class.java).map { it.parentNode.orElse(null) === elemAst }.orElse(false)
                }
                if (outsideCtorWrite || elemQname.isEmpty()) return@firstNotNullOfOrNull null
            }
            Triple(v.nameAsString, elemType.qualifiedName, childField.nameAsString)
        } ?: return null

        val listName = listField.first
        val childFieldName = listField.third
        val beCallbacks = mutableListOf<MethodCallExpr>()
        val isItem = interfaceFqn == "net.neoforged.neoforge.items.IItemHandler"
        val allowedMethods = if (isItem) {
            setOf("getSlots", "getStackInSlot", "insertItem", "extractItem", "getSlotLimit", "isItemValid")
        } else {
            setOf("getTanks", "getFluidInTank", "getTankCapacity", "isFluidValid", "fill", "drain")
        }
        val sizeMethod = if (isItem) "getSlots" else "getTanks"
        val mutationMethods = if (isItem) setOf("insertItem", "extractItem") else setOf("fill", "drain")

        for (method in type.methods) {
            if (method.isStatic || method.body.isEmpty || method.nameAsString !in allowedMethods) return null
            if (method.nameAsString == sizeMethod) {
                val ret = (method.body.get().statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) as? MethodCallExpr
                    ?: return null
                if (ret.nameAsString != "size" || ret.arguments.isNotEmpty() || ret.scope.orElse(null)?.toString() != listName) return null
                continue
            }
            if (method.findAll(AssignExpr::class.java).any { assign ->
                    val resolved = runCatching {
                        when (val t = assign.target) {
                            is NameExpr -> t.resolve()
                            is FieldAccessExpr -> types?.let { Neo2612Resolution.field(t, it) } ?: t.resolve()
                            else -> null
                        }
                    }.getOrNull()
                    resolved?.isField == true
                }) return null
            if (method.findAll(UnaryExpr::class.java).any { unary ->
                    unary.operator in setOf(
                        UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_INCREMENT,
                        UnaryExpr.Operator.PREFIX_DECREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT
                    ) && runCatching {
                        val r = when (val e = unary.expression) {
                            is NameExpr -> e.resolve()
                            is FieldAccessExpr -> types?.let { Neo2612Resolution.field(e, it) } ?: e.resolve()
                            else -> null
                        }
                        r?.isField == true
                    }.getOrDefault(true)
                }) return null

            val isMutation = method.nameAsString in mutationMethods
            val guardParam = if (isMutation) method.parameters.lastOrNull()?.nameAsString else null
            for (call in method.findAll(MethodCallExpr::class.java)) {
                val scope = call.scope.orElse(null)
                if (scope == null || scope is ThisExpr) {
                    val m = be.methods.singleOrNull {
                        it.nameAsString == call.nameAsString && it.parameters.isEmpty() && it.type.isVoidType
                    } ?: return null
                    if (!isMutation || guardParam == null) return null
                    if (!insideExecuteGuard(call, guardParam, isItem)) return null
                    beCallbacks += call
                } else if (call.nameAsString in mutationMethods) {
                    val f = scope as? FieldAccessExpr ?: return null
                    if (f.nameAsString != childFieldName) return null
                }
            }
        }
        return beCallbacks
    }

    private fun insideExecuteGuard(call: MethodCallExpr, guardParam: String, simulateNegated: Boolean): Boolean {
        var node: com.github.javaparser.ast.Node? = call.parentNode.orElse(null)
        while (node != null && node !is MethodDeclaration) {
            if (node is IfStmt && node.thenStmt.isAncestorOf(call)) {
                val cond = node.condition.toString().replace(" ", "")
                if (simulateNegated && cond == "!$guardParam") return true
                if (!simulateNegated && cond == "$guardParam.execute()") return true
            }
            node = node.parentNode.orElse(null)
        }
        return false
    }
}
