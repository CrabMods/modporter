package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.*
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/** Source FluidTank ownership, quantity-independent filters and transactional capability boundaries. */
internal class Neo2612FluidStorage(private val projectUnits: List<CompilationUnit>) {
    private var used = false
    private var tankUsed = false
    private var itemPresenceUsed = false
    private var itemHandlerUsed = false
    private var mountedHandlerUsed = false
    private var flowRecomputeUsed = false
    private var worldFloodUsed = false
    private val storage = "net.neoforged.neoforge.fluids.capability.templates.FluidTank"
    private val stack = "net.neoforged.neoforge.fluids.FluidStack"
    private val capability = "net.neoforged.neoforge.capabilities.Capabilities.FluidHandler"
    private val projectUnitIdentities by lazy {
        Collections.newSetFromMap(IdentityHashMap<CompilationUnit, Boolean>()).apply { addAll(projectUnits) }
    }
    private val projectTypeNames by lazy {
        projectUnits.asSequence().flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java).asSequence() }
            .mapNotNull { it.fullyQualifiedName.orElse(null) }.toSet()
    }
    private fun pkg(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.transfer"
    private fun storageOwner(name: String, types: TypeSolver): Boolean = name == storage || runCatching {
        types.solveType(name).allAncestors.any { it.qualifiedName == storage }
    }.getOrDefault(false)

    private fun isPrivatePipeEndpointTank(type: ClassOrInterfaceDeclaration): Boolean {
        if (!type.isPrivate || type.isInterface) return false
        val owner = type.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (type.extendedTypes.singleOrNull()?.let { runCatching { it.resolve().describe() == storage }.getOrDefault(false) } != true) {
            return false
        }
        val field = owner.getFieldByName("fluidHandler").orElse(null) ?: return false
        if (!field.isPrivate) return false
        val fieldType = runCatching { field.getVariable(0).type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: return false
        if (fieldType != type.fullyQualifiedName.orElse(null)) return false
        val provide = owner.getMethodsByName("provideHandler").singleOrNull() ?: return false
        return provide.body.orElse(null)?.statements?.singleOrNull()?.toString() == "return LazyOptional.of(() -> fluidHandler);"
    }

    private fun isCreativeConstantTank(type: ClassOrInterfaceDeclaration, types: TypeSolver): Boolean {
        if (type.isInterface) return false
        val fill = type.getMethodsByName("fill").singleOrNull() ?: return false
        if ((fill.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)?.toString() != "resource.getAmount()") {
            return false
        }
        val drains = type.getMethodsByName("drain")
        if (drains.size != 2 || drains.any { !it.toString().contains("FluidAction.SIMULATE") }) return false
        val setCandidates = type.getMethodsByName("setContainedFluid")
        if (setCandidates.size != 1) return false
        val setMethod = setCandidates.singleOrNull { m ->
            m.parameters.size == 1 && m.body.orElse(null) != null &&
                runCatching { m.getParameter(0).type.resolve().describe() == stack }.getOrDefault(false)
        } ?: return false
        val qname = type.fullyQualifiedName.orElse(null) ?: return false
        return storageOwner(qname, types) && setMethod.body.orElse(null) != null
    }

    private fun isMountedObserverTank(type: ClassOrInterfaceDeclaration): Boolean {
        val outer = type.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (type.extendedTypes.singleOrNull()?.let { runCatching { it.resolve().describe() == storage }.getOrDefault(false) } != true) {
            return false
        }
        val onChange = type.getFieldByName("onChange").orElse(null) ?: return false
        if (!onChange.isPrivate || onChange.isFinal) return false
        if (runCatching { onChange.getVariable(0).type.resolve().describe() == "java.lang.Runnable" }.getOrDefault(false).not()) {
            return false
        }
        val base = outer.extendedTypes.singleOrNull()?.let {
            runCatching { it.resolve().asReferenceType().typeDeclaration.orElse(null)?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration }.getOrNull()
        } ?: return false
        return base.isAbstract && base.getFieldByName("wrapped").map { !it.isStatic && it.isFinal }.orElse(false)
    }

    private fun pureSuperGuardFillOrDrain(member: MethodDeclaration): Boolean {
        val name = member.nameAsString
        if (name !in setOf("fill", "drain") || member.parameters.size != 2) return false
        val body = member.body.orElse(null) ?: return false
        val p0 = member.getParameter(0).nameAsString
        val p1 = member.getParameter(1).nameAsString
        fun isSuperDelegate(expr: Expression?): Boolean {
            val call = expr as? MethodCallExpr ?: return false
            return call.scope.orElse(null) is SuperExpr && call.nameAsString == name &&
                call.arguments.size == 2 &&
                (call.getArgument(0) as? NameExpr)?.nameAsString == p0 &&
                (call.getArgument(1) as? NameExpr)?.nameAsString == p1
        }
        fun isZeroReturn(expr: Expression?): Boolean = when {
            name == "fill" -> (expr as? IntegerLiteralExpr)?.asNumber()?.toInt() == 0
            name == "drain" -> (expr as? FieldAccessExpr)?.let {
                it.nameAsString == "EMPTY" && (it.scope as? NameExpr)?.nameAsString in setOf("FluidStack", "net.neoforged.neoforge.fluids.FluidStack")
            } == true || expr?.toString() == "net.neoforged.neoforge.fluids.FluidStack.EMPTY"
            else -> false
        }
        fun isPureCond(cond: Expression): Boolean {
            if (cond.findAll(AssignExpr::class.java).isNotEmpty()) return false
            if (cond.findAll(UnaryExpr::class.java).any {
                    it.operator in setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT)
                }) return false
            if (cond.findAll(NameExpr::class.java).any { it.nameAsString in setOf("fluid", "capacity", "validator") }) return false
            if (cond.findAll(MethodCallExpr::class.java).any { it.nameAsString in setOf("getAmount", "setFluid", "fill", "drain") }) return false
            return true
        }
        val stmts = body.statements
        if (stmts.size == 1) {
            val expr = (stmts[0] as? ReturnStmt)?.expression?.orElse(null) ?: return false
            if (isSuperDelegate(expr)) return true
            val ret = expr as? ConditionalExpr ?: return false
            return isPureCond(ret.condition) &&
                ((isSuperDelegate(ret.thenExpr) && isZeroReturn(ret.elseExpr)) || (isZeroReturn(ret.thenExpr) && isSuperDelegate(ret.elseExpr)))
        }
        if (stmts.size == 2) {
            val ifs = stmts[0] as? com.github.javaparser.ast.stmt.IfStmt ?: return false
            if (ifs.elseStmt.isPresent) return false
            val thenRet = ((ifs.thenStmt as? ReturnStmt)
                ?: (ifs.thenStmt as? com.github.javaparser.ast.stmt.BlockStmt)?.statements?.singleOrNull() as? ReturnStmt)
                ?.expression?.orElse(null) ?: return false
            val tailRet = (stmts[1] as? ReturnStmt)?.expression?.orElse(null) ?: return false
            return isPureCond(ifs.condition) &&
                ((isZeroReturn(thenRet) && isSuperDelegate(tailRet)) || (isSuperDelegate(thenRet) && isZeroReturn(tailRet)))
        }
        return false
    }

    private fun predicate(parameter: Parameter, body: Node, types: TypeSolver) {
        val allowed = mapOf(
            stack to setOf("isEmpty", "getFluid", "getFluidType", "getComponents", "getComponentsPatch", "get", "getOrDefault", "has", "is", "isSameFluid", "isSameFluidSameComponents"),
            "net.neoforged.neoforge.fluids.FluidType" to setOf("isLighterThanAir"),
            "net.minecraft.world.level.material.Fluid" to setOf("isSame", "getFluidType"),
            "net.minecraft.core.component.DataComponentHolder" to setOf("get", "getOrDefault", "has"),
            "net.minecraft.core.component.DataComponentMap" to setOf("get", "getOrDefault", "has"),
            "java.util.Optional" to setOf("isPresent", "isEmpty", "get", "orElse", "filter", "map", "flatMap", "equals")
        )
        val helperCalls = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MethodCallExpr, Boolean>())
        val verifiedHelpers = mutableSetOf<String>()
        require(body.findAll(AssignExpr::class.java).isEmpty() && body.findAll(ObjectCreationExpr::class.java).isEmpty() &&
            body.findAll(UnaryExpr::class.java).none { it.operator in setOf(UnaryExpr.Operator.PREFIX_INCREMENT,UnaryExpr.Operator.POSTFIX_INCREMENT,UnaryExpr.Operator.PREFIX_DECREMENT,UnaryExpr.Operator.POSTFIX_DECREMENT) }) {
            "Fluid filter needs a pure quantity-independent resource predicate: $body"
        }
        val pureHolderCalls = mapOf(
            "java.util.function.Supplier" to setOf("get"),
            "net.neoforged.neoforge.registries.DeferredHolder" to setOf("get", "value", "getKey", "getId", "is"),
            "net.minecraft.core.Holder" to setOf("value", "is", "unwrapKey"),
            "net.minecraft.util.Tuple" to setOf("getA", "getB"),
            "oshi.util.tuples.Pair" to setOf("getA", "getB"),
            "com.mojang.datafixers.util.Pair" to setOf("getFirst", "getSecond"),
            "org.apache.commons.lang3.tuple.Pair" to setOf("getLeft", "getRight", "getKey", "getValue")
        )
        for (call in body.findAll(MethodCallExpr::class.java)) {
            val method = Neo2612Resolution.method(call, types)
            val owner = method.declaringType().qualifiedName
            if (call.nameAsString in allowed[owner].orEmpty()) continue
            val mentionsParam = call.findAll(NameExpr::class.java).any { it.nameAsString == parameter.nameAsString }
            if (!mentionsParam && (call.nameAsString in pureHolderCalls[owner].orEmpty() ||
                    method.declaringType().allAncestors.any { anc -> call.nameAsString in pureHolderCalls[anc.qualifiedName].orEmpty() })) {
                continue
            }
            if (isResourceOnlyHelper(method, allowed, verifiedHelpers, mutableSetOf(), 0)) {
                helperCalls += call
                continue
            }
            throw IllegalArgumentException("Fluid filter inspects an amount or calls a query without a proven resource-only contract: $call")
        }
        for (name in body.findAll(NameExpr::class.java).filter { it.nameAsString == parameter.nameAsString }) {
            val parent = name.parentNode.orElse(null) as? MethodCallExpr
            val receiver = parent?.scope?.orElse(null) === name
            val sameFluidArgument = parent != null && parent.nameAsString in setOf("isSameFluid", "isSameFluidSameComponents") &&
                Neo2612Resolution.method(parent, types).declaringType().qualifiedName == stack
            val helperArgument = parent != null && parent in helperCalls
            require(receiver || sameFluidArgument || helperArgument) { "Fluid filter lets its stack escape the resource-only queries: $name" }
        }
    }

    private fun extractCtMethod(method: com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration): javassist.CtMethod? {
        var cls: Class<*>? = method.javaClass
        while (cls != null) {
            for (field in cls.declaredFields) {
                if (javassist.CtMethod::class.java.isAssignableFrom(field.type)) {
                    field.isAccessible = true
                    return field.get(method) as? javassist.CtMethod
                }
            }
            cls = cls.superclass
        }
        return null
    }

    private fun safeExternalResourceCall(owner: String, name: String): Boolean = when {
        owner == stack -> name in setOf("isEmpty", "getFluid", "getFluidType", "getFluidHolder", "getComponents", "getComponentsPatch", "get", "getOrDefault", "has", "is", "isSameFluid", "isSameFluidSameComponents")
        owner == "net.neoforged.neoforge.fluids.FluidType" -> name == "isLighterThanAir"
        owner == "net.minecraft.world.level.material.Fluid" -> name in setOf("isSame", "getFluidType", "builtInRegistryHolder", "defaultFluidState")
        owner == "net.minecraft.world.level.material.FluidState" -> name in setOf("getType", "isEmpty", "is")
        owner in setOf("net.minecraft.core.component.DataComponentHolder", "net.minecraft.core.component.DataComponentMap", "net.minecraft.core.component.PatchedDataComponentMap") ->
            name in setOf("get", "getOrDefault", "has")
        owner.startsWith("net.minecraft.core.Holder") -> name in setOf("value", "is", "unwrapKey", "getKey")
        owner.startsWith("net.minecraft.core.Registry") || owner == "net.minecraft.core.MappedRegistry" ->
            name in setOf("get", "getOptional", "getValue", "getKey", "containsKey", "getResourceKey")
        owner in setOf("net.minecraft.resources.ResourceLocation", "net.minecraft.resources.Identifier", "net.minecraft.resources.ResourceKey") -> true
        owner == "net.minecraft.world.item.component.CustomData" -> name in setOf("copyTag", "isEmpty", "contains")
        owner == "net.minecraft.nbt.CompoundTag" -> name in setOf("contains", "getCompound", "getCompoundOrEmpty", "getString", "getStringOr", "getBoolean", "getBooleanOr", "getInt", "getIntOr", "isEmpty", "get", "size", "keySet")
        owner in setOf("net.neoforged.neoforge.registries.DeferredHolder", "net.neoforged.neoforge.registries.RegistryObject", "java.util.function.Supplier") ->
            name in setOf("get", "getId", "getKey")
        owner == "java.util.Optional" || owner == "java.util.Objects" || owner.startsWith("java.lang.") ->
            !name.startsWith("set") && name != "exit" && name != "halt"
        owner == "java.util.Map" || owner == "java.util.concurrent.ConcurrentHashMap" || owner == "java.util.HashMap" ->
            name in setOf("get", "containsKey", "isEmpty", "size")
        else -> false
    }

    private fun isResourceOnlyHelper(
        method: com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration,
        allowed: Map<String, Set<String>>,
        verified: MutableSet<String>,
        visiting: MutableSet<String>,
        depth: Int
    ): Boolean {
        if (depth > 12) return false
        val owner = runCatching { method.declaringType().qualifiedName }.getOrNull() ?: return false
        if (owner.startsWith("net.minecraft.") || owner.startsWith("net.neoforged.")) return false
        val key = runCatching { method.qualifiedSignature }.getOrNull() ?: return false
        if (key in verified) return true
        if (!visiting.add(key)) return false
        try {
            val ast = runCatching { method.toAst().orElse(null) }.getOrNull() as? MethodDeclaration
            if (ast != null) {
                val body = ast.body.orElse(null) ?: return false
                if (body.findAll(AssignExpr::class.java).isNotEmpty()) return false
                if (body.findAll(ObjectCreationExpr::class.java).isNotEmpty()) return false
                if (body.findAll(UnaryExpr::class.java).any {
                        it.operator in setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT)
                    }) return false
                for (call in body.findAll(MethodCallExpr::class.java)) {
                    val callee = runCatching { call.resolve() }.getOrNull() ?: return false
                    val calleeOwner = callee.declaringType().qualifiedName
                    if (callee.name in allowed[calleeOwner].orEmpty() || safeExternalResourceCall(calleeOwner, callee.name)) continue
                    if (!isResourceOnlyHelper(callee, allowed, verified, visiting, depth + 1)) return false
                }
                verified += key
                return true
            }
            val ctMethod = extractCtMethod(method) ?: return false
            val verifiedCt = verifyCtMethodResourceOnly(ctMethod, verified, visiting, depth)
            if (verifiedCt) verified += key
            return verifiedCt
        } finally {
            visiting.remove(key)
        }
    }

    private fun verifyCtMethodResourceOnly(
        ctMethod: javassist.CtMethod,
        verified: MutableSet<String>,
        visiting: MutableSet<String>,
        depth: Int
    ): Boolean {
        if (depth > 12) return false
        val code = ctMethod.methodInfo.codeAttribute ?: return false
        val cp = code.constPool
        val iter = code.iterator()
        while (iter.hasNext()) {
            val pos = iter.next()
            when (val op = iter.byteAt(pos)) {
                javassist.bytecode.Opcode.PUTSTATIC, javassist.bytecode.Opcode.PUTFIELD -> return false
                javassist.bytecode.Opcode.INVOKEVIRTUAL, javassist.bytecode.Opcode.INVOKESPECIAL,
                javassist.bytecode.Opcode.INVOKESTATIC, javassist.bytecode.Opcode.INVOKEINTERFACE -> {
                    val idx = iter.u16bitAt(pos + 1)
                    val owner = (if (op == javassist.bytecode.Opcode.INVOKEINTERFACE) cp.getInterfaceMethodrefClassName(idx) else cp.getMethodrefClassName(idx))
                        ?.replace('/', '.') ?: return false
                    val name = (if (op == javassist.bytecode.Opcode.INVOKEINTERFACE) cp.getInterfaceMethodrefName(idx) else cp.getMethodrefName(idx))
                        ?: return false
                    val desc = (if (op == javassist.bytecode.Opcode.INVOKEINTERFACE) cp.getInterfaceMethodrefType(idx) else cp.getMethodrefType(idx))
                        ?: return false
                    if (safeExternalResourceCall(owner, name)) continue
                    if (op != javassist.bytecode.Opcode.INVOKESTATIC && op != javassist.bytecode.Opcode.INVOKESPECIAL) return false
                    val pool = ctMethod.declaringClass.classPool
                    val targetClass = runCatching { pool.getOrNull(owner) }.getOrNull() ?: return false
                    val target = targetClass.declaredMethods.firstOrNull { it.name == name && it.signature == desc } ?: return false
                    val subKey = "$owner.$name$desc"
                    if (subKey in verified) continue
                    if (!visiting.add(subKey)) return false
                    val ok = try { verifyCtMethodResourceOnly(target, verified, visiting, depth + 1) } finally { visiting.remove(subKey) }
                    if (!ok) return false
                    verified += subKey
                }
            }
        }
        return true
    }
    private fun filter(expression: Expression, types: TypeSolver) {
        if (expression.isNullLiteralExpr) return
        val lambda = expression as? LambdaExpr ?: throw IllegalArgumentException("Fluid validator needs an explicit quantity-independent source lambda: $expression")
        require(lambda.parameters.size == 1) { "Fluid validator needs one stack parameter: $lambda" }
        val value: Node = if (lambda.body is ExpressionStmt) (lambda.body as ExpressionStmt).expression else
            ((lambda.body as? com.github.javaparser.ast.stmt.BlockStmt)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                ?: throw IllegalArgumentException("Fluid validator needs a single pure return: $lambda")
        predicate(lambda.getParameter(0), value, types)
    }

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver, reprints: MutableList<Expression>): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val helper = "${pkg(project)}.LegacyFluidTank"
        val bridge = "${pkg(project)}.LegacyFluidHandler"
        val itemBridge = "${pkg(project)}.LegacyFluidItemHandler"
        val unitOwner = unit.types.singleOrNull()?.fullyQualifiedName?.orElse(null)
        val flowRecompute = Neo2612LegacyFlowingFluidRecompute.plan(unit, "${pkg(project)}.LegacyFlowingFluidRecompute")
        if (flowRecompute.isNotEmpty()) {
            actions += flowRecompute
            flowRecomputeUsed = true
        }
        val consumerPlan = Neo2612FluidItemConsumers.planConsumer(unit, itemBridge, types)
        val compositePlan = Neo2612LegacyCompositeFluids.plan(unit, bridge)
        if (compositePlan.actions.isNotEmpty()) {
            actions += compositePlan.actions
            used = true
            if (compositePlan.mountedUsed) mountedHandlerUsed = true
        }
        val floodPlan = Neo2612LegacyWorldFloodFluids.plan(unit, bridge, "${pkg(project)}.LegacyWorldFloodJournal")
        if (floodPlan.isNotEmpty()) {
            actions += floodPlan
            used = true
            worldFloodUsed = true
        }
        if (unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == storage }) { used = true;tankUsed = true }
        fun projectNode(node: Node?): Boolean {
            if (node == null) return false
            val cu = node.findCompilationUnit().orElse(null) ?: return false
            // The API pass parses text snapshots, whose nodes need not carry a CompilationUnit.Storage.
            if (cu in projectUnitIdentities) return true
            val path = cu.storage.orElse(null)?.path
            if (path != null) return path.toAbsolutePath().normalize().startsWith(project.toAbsolutePath().normalize())
            val owner = (node as? ClassOrInterfaceDeclaration) ?: node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            return owner?.fullyQualifiedName?.orElse(null) in projectTypeNames
        }
        val compositeFluidHandlers = mutableSetOf<String>()
        val compositeBridge = "${pkg(project)}.LegacyFluidHandler"
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val callbacks = Neo2612ItemComponentHandlers.matchCompositeBlockEntityHandler(
                type, "net.neoforged.neoforge.fluids.capability.IFluidHandler", storage, types
            ) ?: continue
            val qname = type.fullyQualifiedName.orElse(null) ?: continue
            compositeFluidHandlers += qname
            actions += { type.addImplementedType(compositeBridge) }
            for (cb in callbacks) {
                actions += { check(cb.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$compositeBridge.afterCommit(() -> $cb)"))) }
            }
            used = true
        }
        val ownershipFailures = mutableListOf<String>()
        val visitedOwnedMethods = mutableSetOf<String>()
        fun owned(value: Expression): Boolean {
            fun deny(reason: String): Boolean { ownershipFailures += "$value: $reason";return false }
            if (value.isNullLiteralExpr) return true
            if (value is EnclosedExpr) return owned(value.inner)
            if (value is ConditionalExpr) return owned(value.thenExpr) && owned(value.elseExpr)
            val result = runCatching { Neo2612Resolution.type(value, types) }
            val type = result.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType() ?: return deny("storage type is not bound (${result.exceptionOrNull()?.message ?: result.getOrNull()?.describe()})")
            if (type.typeDeclaration.orElse(null)?.toAst()?.orElse(null)?.let {
                    it is ClassOrInterfaceDeclaration && isPrivatePipeEndpointTank(it)
                } == true) {
                return deny("the open pipe's private source tank is used by the direct legacy pipe network")
            }
            if (type.qualifiedName == "net.neoforged.neoforge.fluids.capability.IFluidHandler" && value is MethodCallExpr) {
                val resolvedMethod = runCatching { Neo2612Resolution.method(value, types) }.getOrNull()
                val methodDecl = resolvedMethod?.toAst()?.orElse(null) as? MethodDeclaration
                val methodSig = runCatching { resolvedMethod?.qualifiedSignature }.getOrNull()
                if (resolvedMethod != null && methodDecl != null && projectNode(methodDecl) &&
                    !methodDecl.isAbstract && !methodDecl.isNative && methodDecl.body.isPresent &&
                    methodSig != null && visitedOwnedMethods.add(methodSig)
                ) {
                    try {
                        val ownerDecl = methodDecl.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        val overridable = !methodDecl.isFinal && !methodDecl.isPrivate && !methodDecl.isStatic &&
                            ownerDecl?.isFinal != true
                        val hasOverride = if (overridable) {
                            val ownerFqn = runCatching { resolvedMethod.declaringType().qualifiedName }.getOrNull()
                            projectUnits.flatMap { it.findAll(MethodDeclaration::class.java) }.any { other ->
                                other !== methodDecl && !other.isStatic && !other.isPrivate &&
                                    other.nameAsString == methodDecl.nameAsString &&
                                    other.parameters.size == methodDecl.parameters.size &&
                                    runCatching {
                                        val otherOwner = other.resolve().declaringType()
                                        ownerFqn != null && otherOwner.allAncestors.any { it.qualifiedName == ownerFqn }
                                    }.getOrDefault(false)
                            }
                        } else false
                        if (!hasOverride && (!overridable || !ClientContracts.isLibrary(project))) {
                            val methodReturns = methodDecl.body.get().findAll(ReturnStmt::class.java).filter { ret ->
                                generateSequence(ret.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                                    .firstOrNull { it is LambdaExpr || it is CallableDeclaration<*> } === methodDecl
                            }.mapNotNull { it.expression.orElse(null) }
                            if (methodReturns.isNotEmpty() && methodReturns.all(::owned)) {
                                return true
                            }
                        }
                    } finally {
                        visitedOwnedMethods.remove(methodSig)
                    }
                }
            }
            if (type.qualifiedName !in compositeFluidHandlers && !storageOwner(type.qualifiedName, types)) return deny("${type.describe()} is not a FluidTank")
            if (type.qualifiedName != storage && !projectNode(type.typeDeclaration.orElse(null)?.toAst()?.orElse(null))) return deny("storage subclass ${type.qualifiedName} is external")
            val declaration = when (value) {
                is ObjectCreationExpr -> true
                is MethodCallExpr -> runCatching { Neo2612Resolution.method(value, types).toAst().orElse(null) }.getOrNull()
                is FieldAccessExpr -> runCatching { Neo2612Resolution.field(value, types).toAst().orElse(null) }.getOrNull()
                is NameExpr -> runCatching { value.resolve().toAst().orElse(null) }.getOrNull()
                else -> false
            }
            if (declaration == true) return true
            if (declaration is Node && projectNode(declaration)) return true
            return deny("provider declaration is not in the project (${(declaration as? Node)?.javaClass?.simpleName ?: "no source AST"})")
        }
        for (type in unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).filter { it.nameAsString == "FluidTank" }) {
            if (runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() == storage) { used = true;tankUsed = true }
        }
        val creativeContents = unit.findAll(ClassOrInterfaceDeclaration::class.java).firstOrNull {
            isCreativeConstantTank(it, types)
        }?.getMethodsByName("setContainedFluid")?.singleOrNull()
        fun members(members: List<BodyDeclaration<*>>, owner: String, mountedObserver: Boolean = false, creative: Boolean = false) {
            // A private constructor-bound observer is immutable even when the source omitted final.
            // Keep arbitrary subclass state refused; only the explicit Consumer<FluidStack> shape is admitted.
            val observers = members.filterIsInstance<FieldDeclaration>().filter { field ->
                field.isPrivate && field.variables.size == 1 && field.getVariable(0).initializer.isEmpty &&
                    runCatching { field.getVariable(0).type.resolve().describe() }.getOrNull() == "java.util.function.Consumer<$stack>"
            }.filter { field ->
                val variable = field.getVariable(0)
                val constructors = members.filterIsInstance<ConstructorDeclaration>()
                val fieldOwner = variable.resolve().asField().declaringType().qualifiedName
                val writes = projectUnits.flatMap { it.findAll(AssignExpr::class.java) }.filter { assign ->
                    val target = assign.target
                    val declaration = runCatching { when (target) {
                        is FieldAccessExpr -> Neo2612Resolution.field(target, types)
                        is NameExpr -> target.resolve()
                        else -> null
                    } }.getOrNull()
                    declaration?.isField == true && declaration.name == variable.nameAsString && declaration.asField().declaringType().qualifiedName == fieldOwner
                }
                constructors.isNotEmpty() && writes.size == constructors.size && constructors.all { constructor ->
                    writes.count { write -> write.findAncestor(ConstructorDeclaration::class.java).orElse(null) === constructor &&
                        write.parentNode.orElse(null) is ExpressionStmt && write.parentNode.orElse(null)?.parentNode?.orElse(null) === constructor.body &&
                        write.operator == AssignExpr.Operator.ASSIGN && write.value is NameExpr && constructor.parameters.any { parameter ->
                            parameter.nameAsString == (write.value as NameExpr).nameAsString && parameter.type.resolve().describe() == "java.util.function.Consumer<$stack>"
                        }
                    } == 1
                } && members.none { member -> member.findAll(UnaryExpr::class.java).any { unary ->
                    unary.expression.toString() in setOf(variable.nameAsString, "this.${variable.nameAsString}") && unary.operator in setOf(
                        UnaryExpr.Operator.PREFIX_INCREMENT,UnaryExpr.Operator.POSTFIX_INCREMENT,UnaryExpr.Operator.PREFIX_DECREMENT,UnaryExpr.Operator.POSTFIX_DECREMENT)
                } }
            }.map { it.getVariable(0).nameAsString }.toSet()
            for (member in members) when (member) {
                is FieldDeclaration -> {
                    // The audited mounted tank installs its dirty observer once, after constructing the wrapped tank.
                    val configuredCallback = mountedObserver && member.isPrivate && member.variables.singleOrNull()?.nameAsString == "onChange"
                    require(member.isFinal || configuredCallback || member.variables.all { it.nameAsString in observers }) {
                        "Fluid storage $owner has state outside its journal: $member"
                    }
                }
                is ConstructorDeclaration -> for (invoke in member.body.findAll(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java)) {
                    if (invoke.isThis || invoke.arguments.size != 2) continue
                    val called = invoke.resolve()
                    // A project tank can accept a callback. Only the platform FluidTank constructor takes a predicate.
                    if (called.declaringType().qualifiedName == storage) filter(invoke.getArgument(1), types)
                    else require(projectNode(called.toAst().orElse(null))) {
                        "Fluid storage constructor delegates to an unowned tank: $invoke"
                    }
                }
                is MethodDeclaration -> {
                    if (member.isStatic) continue
                    when {
                        creative && member === creativeContents -> {
                            val argument = member.parameters.single().nameAsString
                            actions += {
                                member.setBody(StaticJavaParser.parseBlock("""
                                    {
                                        FluidStack replacement = $argument.copy();
                                        replaceFluidReference(replacement);
                                        if (!$argument.isEmpty()) {
                                            replacement.setAmount(getTankCapacity(0));
                                        }
                                        onContentsChanged();
                                    }
                                """.trimIndent()))
                            }
                        }
                        creative && member.nameAsString in setOf("getFluidAmount", "fill", "drain") -> Unit
                        pureSuperGuardFillOrDrain(member) -> Unit
                        member.nameAsString == "setFluid" && member.parameters.size == 1 && member.getParameter(0).type.resolve().describe() == stack && member.type.isVoidType -> {
                            val statements = member.body.orElseThrow().statements
                            val calls = statements.mapNotNull { (it as? ExpressionStmt)?.expression as? MethodCallExpr }
                            val parameter = member.getParameter(0).nameAsString
                            require(statements.size == 2 && calls.size == 2 && calls[0].scope.orElse(null) is SuperExpr &&
                                calls[0].nameAsString == "setFluid" && calls[0].arguments.singleOrNull()?.toString() == parameter &&
                                calls[1].nameAsString == "accept" && calls[1].arguments.singleOrNull()?.toString() == parameter &&
                                calls[1].scope.orElse(null)?.toString()?.removePrefix("this.") in observers &&
                                storageOwner(Neo2612Resolution.method(calls[0], types).declaringType().qualifiedName, types)) {
                                "Fluid storage setFluid override needs a constructor-bound observer after its superclass write: $member"
                            }
                            val callback = calls[1]
                            actions += {
                                val replacement = StaticJavaParser.parseExpression<Expression>("afterCommit(() -> ${callback})")
                                callback.replace(replacement)
                            }
                        }
                        member.nameAsString == "onContentsChanged" && member.parameters.isEmpty() && member.type.isVoidType && member.body.isPresent -> {
                            for (call in member.findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null) is SuperExpr }) {
                                require(call.nameAsString == "onContentsChanged" && call.arguments.isEmpty() && storageOwner(Neo2612Resolution.method(call, types).declaringType().qualifiedName, types)) {
                                    "Fluid storage notification calls a superclass outside its journal: $call"
                                }
                                actions += { call.setName("onCommittedContentsChanged") }
                            }
                            actions += { member.setName("onCommittedContentsChanged") }
                        }
                        member.nameAsString == "isFluidValid" && member.parameters.size == 1 && member.getParameter(0).type.resolve().describe() == stack && member.type.isPrimitiveType && member.type.asString() == "boolean" -> {
                            val result = (member.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                                ?: throw IllegalArgumentException("Fluid filter needs a single pure return: $member")
                            predicate(member.getParameter(0), result, types)
                        }
                        else -> throw IllegalArgumentException("Fluid storage override needs explicit journal transport: $member")
                    }
                }
                is InitializerDeclaration -> require(member.isStatic) { "Fluid storage initializer needs journal transport: $member" }
                else -> throw IllegalArgumentException("Fluid storage member needs explicit journal transport: $member")
            }
        }
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface || type.resolve().allAncestors.none { it.qualifiedName == storage }) continue
            if (isPrivatePipeEndpointTank(type)) {
                // FlowSource hands this endpoint only to the simulation/execution pipe flow.
                // Do not expose a native resource handler for its immediate world writes.
                actions += { type.extendedTypes[0] = StaticJavaParser.parseClassOrInterfaceType(storage) }
                continue
            }
            val mountedObserver = isMountedObserverTank(type)
            val creative = creativeContents != null && creativeContents.parentNode.orElse(null) === type
            members(type.members.toList(), type.nameAsString, mountedObserver, creative);used = true;tankUsed = true
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val resolved = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (!storageOwner(resolved, types)) continue
            if (resolved != storage && creation.anonymousClassBody.isPresent) throw IllegalArgumentException("Anonymous fluid subclass of a project storage needs an explicit journal contract: $creation")
            if (resolved == storage && creation.arguments.size == 2) filter(creation.getArgument(1), types)
            if (resolved == storage) creation.anonymousClassBody.ifPresent { members(it.toList(), creation.typeAsString) }
            if (creation.anonymousClassBody.isPresent) reprints += creation
            used = true
            tankUsed = true
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "new" }) {
            val type = (reference.scope as? TypeExpr)?.type ?: continue
            require(runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() != storage) {
                "Fluid storage constructor reference needs a source-bound validator contract: $reference"
            }
        }
        for (expression in unit.findAll(Expression::class.java)) {
            val name = when(expression) { is NameExpr -> expression.nameAsString; is FieldAccessExpr -> expression.nameAsString; else -> continue }
            if (name !in setOf("fluid", "capacity", "validator")) continue
            if (creativeContents?.isAncestorOf(expression) == true) continue
            val field = runCatching { if (expression is NameExpr) expression.resolve() else Neo2612Resolution.field(expression as FieldAccessExpr, types) }.getOrNull() ?: continue
            require(!field.isField || field.asField().declaringType().qualifiedName != storage) { "Direct fluid storage field access bypasses its journal: $expression" }
        }
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in setOf("setValidator", "onContentsChanged") }) {
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (!storageOwner(method.declaringType().qualifiedName, types)) continue
            if (call.nameAsString == "setValidator" && call.arguments.size == 1) filter(call.getArgument(0), types)
            if (call.nameAsString == "onContentsChanged" && call.arguments.isEmpty() && call.scope.orElse(null) !is SuperExpr &&
                creativeContents?.isAncestorOf(call) != true) actions += {
                val receiver = call.scope.orElseGet { ThisExpr() }
                call.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper), "contentsChanged").addArgument(receiver))
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "isFluidEqual" && it.arguments.size == 1 }) {
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (method.declaringType().qualifiedName != stack || method.getParam(0).type.describe() != stack) continue
            val receiver = call.scope.orElseGet { ThisExpr() }
            require(receiver !is SuperExpr) { "A super FluidStack comparison has no direct static receiver: $call" }
            actions += {
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(stack), "isSameFluidSameComponents")
                val argument = call.getArgument(0)
                check(call.replace(replacement))
                replacement.addArgument(receiver).addArgument(argument)
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "getCapability" && call.scope.orElse(null) is FieldAccessExpr && call.arguments.isNotEmpty()) {
                val capExpr = call.scope.get().asFieldAccessExpr()
                val capField = runCatching { Neo2612Resolution.field(capExpr, types) }.getOrNull()
                if (capField != null && capField.isField && capField.asField().declaringType().qualifiedName == capability) {
                    val capOwner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                    if (capOwner in setOf(
                            "net.neoforged.neoforge.capabilities.BlockCapability",
                            "net.neoforged.neoforge.capabilities.EntityCapability",
                            "net.neoforged.neoforge.capabilities.ItemCapability"
                        )
                    ) {
                        val fieldName = capField.name
                        actions += {
                            val raw = call.clone()
                            raw.scope.orElseThrow().asFieldAccessExpr().setScope(StaticJavaParser.parseExpression("net.neoforged.neoforge.capabilities.Capabilities.Fluid"))
                            val replacement = MethodCallExpr(StaticJavaParser.parseExpression(bridge), "wrap")
                            check(call.replace(replacement))
                            replacement.addArgument(raw)
                        }
                        used = true
                        continue
                    }
                }
            }
            if (call.nameAsString !in setOf("getCapability", "registerBlockEntity", "registerEntity", "registerItem") || call.arguments.isEmpty()) continue
            val cap = call.getArgument(0)
            val field = when(cap) { is FieldAccessExpr -> Neo2612Resolution.field(cap, types); is NameExpr -> runCatching { cap.resolve() }.getOrNull(); else -> null } ?: continue
            if (!field.isField || field.asField().declaringType().qualifiedName != capability) continue
            val owner = Neo2612Resolution.method(call, types).declaringType().qualifiedName
            val evaluatedQualifier = if (cap is FieldAccessExpr) {
                val scope = cap.scope
                val text = scope.toString()
                val context = JavaParserFactory.getContext(scope, types)
                !((scope is NameExpr || scope is FieldAccessExpr) && !context.solveSymbol(text.substringBefore('.')).isSolved && context.solveType(text).isSolved)
            } else false
            if (call.nameAsString == "registerItem") {
                require(field.name == "ITEM" && !evaluatedQualifier &&
                    owner == "net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent" &&
                    call.arguments.size >= 3 && call.scope.isPresent) {
                    "Fluid item capability provider requires RegisterCapabilitiesEvent#registerItem: $call"
                }
                require(!JavaParserFactory.getContext(call, types).solveSymbol("com").isSolved) {
                    "Fluid item capability helper package is shadowed: $call"
                }
                val provider = call.getArgument(1) as? LambdaExpr
                    ?: throw IllegalArgumentException("Fluid item capability provider needs a source factory lambda: $call")
                require(provider.parameters.size == 2) {
                    "Fluid item capability provider lambda must accept (stack, context): $provider"
                }
                val contextParam = provider.getParameter(1)
                val contextUsed = provider.body.findAll(NameExpr::class.java).any { ref ->
                    ref.nameAsString == contextParam.nameAsString &&
                        runCatching { ref.resolve() }.getOrNull().let { resolved ->
                            resolved == null || (resolved as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserParameterDeclaration)?.wrappedNode === contextParam
                        }
                }
                require(!contextUsed) {
                    "Fluid item capability provider cannot read the removed Void context parameter: $provider"
                }
                val returns = if (provider.body is ExpressionStmt) {
                    listOf((provider.body as ExpressionStmt).expression)
                } else {
                    provider.body.findAll(ReturnStmt::class.java).filter { returned ->
                        generateSequence(returned.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                            .firstOrNull { it is LambdaExpr || it is CallableDeclaration<*> } === provider
                    }.map { returned ->
                        returned.expression.orElseThrow {
                            IllegalArgumentException("Fluid item capability provider must return a handler: $returned")
                        }
                    }
                }
                require(returns.isNotEmpty()) { "Fluid item capability provider has no explicit return: $provider" }
                fun validItemHandlerExpr(expr: Expression): Boolean = when (expr) {
                    is NullLiteralExpr -> true
                    is EnclosedExpr -> validItemHandlerExpr(expr.inner)
                    is ConditionalExpr -> validItemHandlerExpr(expr.thenExpr) && validItemHandlerExpr(expr.elseExpr)
                    else -> {
                        val resolved = runCatching { Neo2612Resolution.type(expr, types) }.getOrNull()
                        resolved != null && resolved.isReferenceType && resolved.asReferenceType().let { ref ->
                            ref.qualifiedName == FLUID_HANDLER_ITEM || ref.allAncestors.any { it.qualifiedName == FLUID_HANDLER_ITEM }
                        }
                    }
                }
                require(returns.all(::validItemHandlerExpr)) {
                    "Fluid item capability provider must return IFluidHandlerItem: $provider"
                }
                val eventScope = call.scope.orElseThrow()
                actions += {
                    val eventArg = eventScope.clone()
                    call.setScope(StaticJavaParser.parseExpression(itemBridge))
                    call.setArgument(0, eventArg)
                    provider.getParameter(1).remove()
                }
                itemHandlerUsed = true
                used = true
                continue
            }
            if (field.name == "ITEM") {
                require(!evaluatedQualifier && owner in ITEM_CAPABILITY_OWNERS &&
                    call.nameAsString == "getCapability" && call.arguments.size == 1 &&
                    call.scope.orElse(null).let { it != null && it !is SuperExpr }) {
                    "Fluid item capability needs ItemAccess and container identity transport: $call"
                }
                val presence = itemPresence(project, call, types)
                if (presence != null) {
                    actions += presence
                    itemPresenceUsed = true
                } else {
                    val entry = requireNotNull(consumerPlan?.access?.get(call)
                        ?: Neo2612FluidItemConsumers.entry(call, Neo2612Datagen().modId(project), types, projectUnits)) {
                        "Fluid item capability needs ItemAccess and container identity transport: $call"
                    }
                    require(!JavaParserFactory.getContext(call, types).solveSymbol("com").isSolved) {
                        "Fluid item capability helper package is shadowed: $call"
                    }
                    actions += {
                        val result = MethodCallExpr(StaticJavaParser.parseExpression(itemBridge), entry)
                            .addArgument(call.scope.orElseThrow().clone())
                        check(call.replace(result)) { "Cannot replace the fluid item capability: $call" }
                    }
                    itemHandlerUsed = true
                    used = true
                }
                continue
            }
            fun targetCap(): Expression = if (evaluatedQualifier) cap else StaticJavaParser.parseExpression("net.neoforged.neoforge.capabilities.Capabilities.Fluid.${field.name}")
            if (call.nameAsString == "getCapability") {
                require(owner in setOf("net.minecraft.world.level.Level", "net.minecraft.world.entity.Entity", "net.neoforged.neoforge.common.extensions.ILevelExtension", "net.neoforged.neoforge.common.extensions.IEntityExtension")) { "Fluid capability consumer owner is not bound: $call" }
                actions += {
                    call.setArgument(0,targetCap())
                    val replacement=MethodCallExpr(StaticJavaParser.parseExpression(bridge),"wrap")
                    call.replace(replacement);replacement.addArgument(call)
                }
            } else {
                require(owner == "net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent" && call.arguments.size == 3) { "Fluid capability registration has an unbound overload: $call" }
                val factory = call.arguments.last() as? LambdaExpr ?: throw IllegalArgumentException("Fluid provider needs its source factory lambda: $call")
                val returns = if(factory.body is ExpressionStmt) listOf((factory.body as ExpressionStmt).expression) else factory.body.findAll(ReturnStmt::class.java).filter { returned ->
                    generateSequence(returned.parentNode.orElse(null)) { it.parentNode.orElse(null) }.firstOrNull { it is LambdaExpr || it is CallableDeclaration<*> } === factory
                }.map { it.expression.orElseThrow() }
                require(returns.isNotEmpty()) { "Fluid capability provider has no explicit return: $factory" }
                val generatedCaps = "com.modporter.generated.${Neo2612Datagen().modId(project)}.compat.LegacyBlockEntityCapabilities"
                val boundGeneratedDispatch = unitOwner == generatedCaps &&
                    call.nameAsString == "registerBlockEntity" && field.name == "BLOCK" &&
                    cap.toString() == "Capabilities.FluidHandler.BLOCK" && call.getArgument(1).toString() == "type" &&
                    factory.parameters.map { it.nameAsString } == listOf("be", "side") &&
                    returns.singleOrNull()?.toString() ==
                        "be instanceof LegacyCapabilityProvider provider ? provider.getCapability(LegacyCapabilities.FLUID_HANDLER, side).orElse(null) : null"
                // This generated first-hop registrar forwards each block entity's own fluid provider with its source sidedness.
                require(boundGeneratedDispatch || returns.all(::owned)) {
                    "Fluid capability provider needs project-owned journaled FluidTank values: $factory (${ownershipFailures.joinToString("; ")})"
                }
                actions += { call.setArgument(0,targetCap()) }
                for(value in returns) actions += {
                    val replacement=MethodCallExpr(StaticJavaParser.parseExpression(bridge),"nativeOf")
                    value.replace(replacement);replacement.addArgument(value)
                }
            }
            used = true
        }
        if (consumerPlan != null) actions += consumerPlan.edits
        return actions
    }

    /** A discarded handler queried only for presence never opens a mutation or supplies a replacement container. */
    private fun itemPresence(project: Path, call: MethodCallExpr, types: TypeSolver): (() -> Unit)? {
        if (call.nameAsString != "getCapability" || call.arguments.size != 1) return null
        val scope = call.scope.orElse(null) ?: return null
        if (scope is SuperExpr) return null
        val compared = generateSequence<Expression>(call) { expression ->
            (expression.parentNode.orElse(null) as? EnclosedExpr)?.takeIf { it.inner === expression }
        }.last()
        val comparison = compared.parentNode.orElse(null) as? BinaryExpr ?: return null
        val absent = comparison.operator == BinaryExpr.Operator.EQUALS
        if (!absent && comparison.operator != BinaryExpr.Operator.NOT_EQUALS) return null
        val other = if (comparison.left === compared) comparison.right else comparison.left
        if (!other.isNullLiteralExpr) return null
        require(!JavaParserFactory.getContext(call, types).solveSymbol("com").isSolved) {
            "Fluid item capability helper package is shadowed: $call"
        }
        val helper = "${pkg(project)}.LegacyFluidItemPresence"
        return {
            val query = MethodCallExpr(StaticJavaParser.parseExpression(helper), "hasCapability")
                .addArgument(call.scope.orElseThrow().clone())
            val replacement = if (absent) UnaryExpr(query, UnaryExpr.Operator.LOGICAL_COMPLEMENT) else query
            check(comparison.replace(replacement)) { "Cannot replace the fluid item capability comparison: $comparison" }
        }
    }

    fun generated(project: Path): Map<Path, String> = buildList {
        if (tankUsed) add("LegacyFluidTank")
        if (used) add("LegacyFluidHandler")
        if (mountedHandlerUsed) add("LegacyMountedFluidHandler")
        if (flowRecomputeUsed) add("LegacyFlowingFluidRecompute")
        if (worldFloodUsed) add("LegacyWorldFloodJournal")
        if (itemPresenceUsed) add("LegacyFluidItemPresence")
        if (itemHandlerUsed) add("LegacyFluidItemHandler")
    }.associate { name ->
        val source=requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")).bufferedReader().use { it.readText() }.replace("@PACKAGE@",pkg(project))
        project.resolve("src/main/java/${pkg(project).replace('.', '/')}/$name.java") to source
    }

    private companion object {
        const val FLUID_HANDLER_ITEM = "net.neoforged.neoforge.fluids.capability.IFluidHandlerItem"
        val ITEM_CAPABILITY_OWNERS = setOf("net.minecraft.world.item.ItemStack",
            "net.neoforged.neoforge.common.extensions.IItemStackExtension")
    }
}
