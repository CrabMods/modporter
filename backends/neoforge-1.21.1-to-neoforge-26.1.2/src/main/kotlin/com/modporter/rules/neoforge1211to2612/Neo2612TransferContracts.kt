package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import java.nio.file.Path

/** Consumer-side item handlers use a transactional adapter; provider implementations need their own transport. */
class Neo2612TransferContracts {
    private var used = false
    private var combinedUsed = false
    private var versionedUsed = false
    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> = plan(project, unit, Neo2612OwnedContainers(listOf(unit)))

    internal fun plan(project: Path, unit: CompilationUnit, containers: Neo2612OwnedContainers): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val unitOwner = unit.types.singleOrNull()?.fullyQualifiedName?.orElse(null)
        val compatPrefix = Neo2612ModMetadata.modIdOrNull(project)?.let { "com.modporter.generated.$it.compat." }
        val generatedCaps = compatPrefix?.let { "${it}LegacyBlockEntityCapabilities" }
        val generatedQuery = compatPrefix?.let { "${it}LegacyBlockEntityCapabilityQueries" }
        if (unitOwner != null && (unitOwner == generatedCaps || unitOwner == generatedQuery)) {
            actions += planEnergyDispatches(unit, requireSingle = false)
        }
        Neo2612LegacyCargoTransfers.planExternalStorage(unit, transferPackage(project))?.let {
            actions += it
            combinedUsed = true
            used = true
        }
        val old = "net.neoforged.neoforge.items.IItemHandler"
        if (unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "ItemStackHandler" &&
                it.resolve().asReferenceType().qualifiedName == "net.neoforged.neoforge.items.ItemStackHandler" }) used = true
        if (unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "IItemHandler" && it.resolve().asReferenceType().qualifiedName == old }) used = true
        for (type in unit.findAll(EnumDeclaration::class.java)) {
            Neo2612LegacyPackagerTransfers.planEnum(type, transferPackage(project))?.let {
                actions += it
                used = true
            }
        }
        val componentHandlers = unit.findAll(ClassOrInterfaceDeclaration::class.java)
            .mapNotNull { Neo2612ItemComponentHandlers.matchComponentHandler(it, unit) }
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val pkg = transferPackage(project)
            val specialized = Neo2612LegacyItemSlotTransfers.plan(type, pkg)
                ?: Neo2612LegacyBeltTransfers.plan(type, pkg)
                ?: Neo2612LegacyDepotTransfers.plan(type, pkg)
                ?: Neo2612LegacyDeployerTransfers.plan(type, pkg)
                ?: Neo2612LegacyTunnelTransfers.plan(type, pkg)
                ?: Neo2612LegacyPackagerTransfers.planClass(type, pkg)
            if (specialized != null) {
                actions += specialized
                used = true
                continue
            }
            if (type.resolve().allAncestors.none { it.qualifiedName == old }) continue
            val compMatch = componentHandlers.firstOrNull { it.type === type }
            if (compMatch != null) {
                actions += Neo2612ItemComponentHandlers.applyComponentHandlerEdits(compMatch)
                continue
            }
            // A named ItemStackHandler subclass is journaled storage itself (Neo2612ItemStorageContracts rebases it on the
            // generated LegacyItemStackHandler, a native resource handler): no provider delegate to verify.
            if (Neo2612ItemStorageContracts.storageSubclass(type, project)) continue
            val base = type.extendedTypes.singleOrNull()
            if (base?.nameAsString == "InvWrapper" && containers.planSubclass(type, base, pkg, actions)) {
                used = true
                continue
            }
            val baseDecl = base?.let {
                runCatching { it.resolve().asReferenceType().typeDeclaration.orElse(null)?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration }.getOrNull()
            }
            if (planSmartInventory(type, baseDecl, project, actions)) continue
            if (baseDecl != null && isDelegatingItemHandlerWrapper(baseDecl)) {
                val bridge = "${transferPackage(project)}.LegacyItemHandler"
                val insertObs = type.getMethodsByName("insertItem").singleOrNull()?.findAll(MethodCallExpr::class.java)
                    ?.singleOrNull { it.nameAsString == "onContentTransferred" && it.arguments.isEmpty() }
                val extractObs = type.getMethodsByName("extractItem").singleOrNull()?.findAll(MethodCallExpr::class.java)
                    ?.singleOrNull { it.nameAsString == "onContentTransferred" && it.arguments.isEmpty() }
                if (insertObs != null && extractObs != null) {
                    actions += {
                        for (observer in listOf(insertObs, extractObs)) {
                            check(observer.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$bridge.afterCommit(() -> onContentTransferred())")))
                        }
                    }
                    used = true
                    continue
                }
            }
            if (isCombinedChildFilterHandler(type, base)) {
                val bridge = "${transferPackage(project)}.LegacyItemHandler"
                // Both children use journaled storage. Dispatch through the legacy overrides to keep recipe
                // filtering and the asymmetric input/output access when the native caller moves a resource.
                actions += { type.addImplementedType(bridge) }
                used = true
                continue
            }
            if (isContainerModifiableAdapter(type)) continue
            if (isHotbarRestrictedPlayerWrapper(type, base)) continue
            if (planMountedStorage(type, project, actions)) continue
            if (base != null && Neo2612ItemHandlerProviders.combinedIndexOnly(type, base)) {
                val combined = "${transferPackage(project)}.LegacyCombinedItemHandler"
                actions += { base.replace(StaticJavaParser.parseClassOrInterfaceType(combined)) }
                for (creation in type.findAll(ObjectCreationExpr::class.java)) {
                    if (creation.anonymousClassBody.isPresent || creation.scope.isPresent || creation.typeArguments.isPresent ||
                        creation.type.nameAsString != "CombinedInvWrapper") continue
                    if (creation.type.resolve().asReferenceType().qualifiedName != Neo2612ItemHandlerProviders.COMBINED) continue
                    actions += {
                        val updated = ObjectCreationExpr().setType(StaticJavaParser.parseClassOrInterfaceType(combined))
                        val arguments = creation.arguments.toList()
                        creation.setArguments(NodeList())
                        updated.setArguments(NodeList(arguments))
                        creation.replace(updated)
                    }
                }
                combinedUsed = true
                used = true
                continue
            }
            val versioned = Neo2612LegacyVersionedInventory.plan(type) { transferPackage(project) }
            if (versioned != null) {
                actions += versioned
                versionedUsed = true
                used = true
                continue
            }
            val compositeCallbacks = Neo2612ItemComponentHandlers.matchCompositeBlockEntityHandler(
                type, old, "net.neoforged.neoforge.items.ItemStackHandler"
            )
            if (compositeCallbacks != null) {
                val bridge = "${transferPackage(project)}.LegacyItemHandler"
                actions += { type.addImplementedType(bridge) }
                for (cb in compositeCallbacks) {
                    actions += { check(cb.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$bridge.afterCommit(() -> $cb)"))) }
                }
                used = true
                continue
            }
            val delegateType = type.implementedTypes.map { it.resolve().asReferenceType().qualifiedName }
                .singleOrNull { it == old || it == Neo2612ItemHandlerProviders.MODIFIABLE }
            require(!type.isInterface && delegateType != null) {
                "Item handler provider needs transactional snapshot ownership: ${type.nameAsString}; custom interface or subclass transport is not yet bound"
            }
            val delegate = Neo2612ItemHandlerProviders.verify(type, delegateType)
            val bridge = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.transfer.LegacyItemHandler"
            actions += {
                type.addImplementedType(bridge)
                type.constructors.single().body.addStatement("$bridge.nativeOf(this.$delegate);")
            }
            used = true
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "create" && call.arguments.isNotEmpty()) {
                val argument = call.getArgument(0) as? FieldAccessExpr ?: continue
                val field = runCatching { argument.resolve() }.getOrNull() ?: continue
                if (!field.isField || field.asField().declaringType().qualifiedName != "net.neoforged.neoforge.capabilities.Capabilities.ItemHandler") continue
                val owner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() ?: continue
                if (owner != "net.neoforged.neoforge.capabilities.BlockCapabilityCache") continue
                val target = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.transfer.LegacyItemHandler"
                used = true
                val parentQuery = (call.parentNode.orElse(null) as? MethodCallExpr)
                    ?.takeIf { it.nameAsString == "getCapability" && it.arguments.isEmpty() && it.scope.orElse(null) === call }
                actions += {
                    argument.setScope(StaticJavaParser.parseExpression("net.neoforged.neoforge.capabilities.Capabilities.Item"))
                    if (parentQuery != null) {
                        val inner = parentQuery.clone()
                        parentQuery.replace(MethodCallExpr(StaticJavaParser.parseExpression(target), "wrap").addArgument(inner))
                    }
                }
                continue
            }
            if (call.nameAsString == "getCapability" && call.arguments.isEmpty() && call.scope.isPresent) {
                val scope = call.scope.get()
                if (scope !is MethodCallExpr || scope.nameAsString != "create") {
                    val scopeType = runCatching { scope.calculateResolvedType().describe() }.getOrNull() ?: continue
                    if (scopeType.startsWith("net.neoforged.neoforge.capabilities.BlockCapabilityCache<net.neoforged.neoforge.items.IItemHandler")) {
                        val target = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.transfer.LegacyItemHandler"
                        used = true
                        actions += {
                            val inner = call.clone()
                            call.replace(MethodCallExpr(StaticJavaParser.parseExpression(target), "wrap").addArgument(inner))
                        }
                        continue
                    }
                }
            }
            if (call.nameAsString == "getCapability" && call.scope.orElse(null) is FieldAccessExpr && call.arguments.isNotEmpty()) {
                val capExpr = call.scope.get().asFieldAccessExpr()
                val field = runCatching { capExpr.resolve() }.getOrNull()
                if (field != null && field.isField && field.asField().declaringType().qualifiedName == "net.neoforged.neoforge.capabilities.Capabilities.ItemHandler") {
                    val owner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
                    if (owner in setOf(
                            "net.neoforged.neoforge.capabilities.BlockCapability",
                            "net.neoforged.neoforge.capabilities.EntityCapability",
                            "net.neoforged.neoforge.capabilities.ItemCapability"
                        )
                    ) {
                        val target = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.transfer.LegacyItemHandler"
                        used = true
                        actions += {
                            when {
                                field.name == "BLOCK" && call.arguments.size in setOf(3, 5) -> {
                                    val replaced = MethodCallExpr(StaticJavaParser.parseExpression(target), "block")
                                    call.arguments.forEach { replaced.addArgument(it.clone()) }
                                    call.replace(replaced)
                                }
                                field.name == "ENTITY" && call.arguments.size in setOf(1, 2) -> {
                                    val replaced = MethodCallExpr(StaticJavaParser.parseExpression(target), "entity")
                                    call.arguments.forEach { replaced.addArgument(it.clone()) }
                                    call.replace(replaced)
                                }
                                field.name == "ENTITY_AUTOMATION" && call.arguments.size == 2 -> {
                                    val replaced = MethodCallExpr(StaticJavaParser.parseExpression(target), "entityAutomation")
                                    call.arguments.forEach { replaced.addArgument(it.clone()) }
                                    call.replace(replaced)
                                }
                                field.name == "ITEM" && call.arguments.size == 1 -> {
                                    call.replace(MethodCallExpr(StaticJavaParser.parseExpression(target), "of").addArgument(call.getArgument(0).clone()))
                                }
                                else -> {
                                    val raw = call.clone()
                                    raw.scope.orElseThrow().asFieldAccessExpr().setScope(StaticJavaParser.parseExpression("net.neoforged.neoforge.capabilities.Capabilities.Item"))
                                    call.replace(MethodCallExpr(StaticJavaParser.parseExpression(target), "wrap").addArgument(raw))
                                }
                            }
                        }
                        continue
                    }
                }
            }
            if (call.nameAsString !in setOf("getCapability", "registerBlockEntity", "registerEntity", "registerItem") || call.arguments.isEmpty()) continue
            val argument = call.getArgument(0) as? FieldAccessExpr ?: continue
            val field = argument.resolve()
            if (!field.isField || field.asField().declaringType().qualifiedName != "net.neoforged.neoforge.capabilities.Capabilities.ItemHandler") continue
            val target = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.transfer.LegacyItemHandler"
            used = true
            val owner = call.resolve().declaringType().qualifiedName
            if (call.nameAsString == "getCapability" && call.arguments.size == 1 && argument.nameAsString == "ITEM") {
                require(owner in setOf("net.minecraft.world.item.ItemStack", "net.neoforged.neoforge.common.extensions.IItemStackExtension")) {
                    "Item handler capability needs a source-bound ItemStack receiver: $call"
                }
                val scope = call.scope.orElseThrow()
                actions += { call.replace(MethodCallExpr(StaticJavaParser.parseExpression(target), "of").addArgument(scope.clone())) }
            } else if (call.nameAsString == "getCapability") {
                require(owner in setOf("net.neoforged.neoforge.common.extensions.ILevelExtension", "net.neoforged.neoforge.common.extensions.IEntityExtension",
                    "net.minecraft.world.level.Level", "net.minecraft.world.entity.Entity")) { "Item capability query has an unknown source receiver: $call" }
                actions += {
                    val receiver = call.scope.map { it.clone() }.orElseGet { ThisExpr() }
                    when {
                        argument.nameAsString == "BLOCK" && call.arguments.size in setOf(3, 5) -> {
                            val replaced = MethodCallExpr(StaticJavaParser.parseExpression(target), "block")
                            replaced.addArgument(receiver)
                            call.arguments.drop(1).forEach { replaced.addArgument(it.clone()) }
                            call.replace(replaced)
                        }
                        argument.nameAsString == "ENTITY" && call.arguments.size in setOf(1, 2) -> {
                            val replaced = MethodCallExpr(StaticJavaParser.parseExpression(target), "entity")
                            replaced.addArgument(receiver)
                            call.arguments.drop(1).forEach { replaced.addArgument(it.clone()) }
                            call.replace(replaced)
                        }
                        argument.nameAsString == "ENTITY_AUTOMATION" && call.arguments.size == 2 -> {
                            val replaced = MethodCallExpr(StaticJavaParser.parseExpression(target), "entityAutomation")
                            replaced.addArgument(receiver)
                            call.arguments.drop(1).forEach { replaced.addArgument(it.clone()) }
                            call.replace(replaced)
                        }
                        else -> {
                            val raw = call.clone()
                            raw.getArgument(0).asFieldAccessExpr().setScope(StaticJavaParser.parseExpression("net.neoforged.neoforge.capabilities.Capabilities.Item"))
                            call.replace(MethodCallExpr(StaticJavaParser.parseExpression(target), "wrap").addArgument(raw))
                        }
                    }
                }
            } else {
                require(owner == "net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent") { "Capability registration owner is not bound: $call" }
                if (call.nameAsString == "registerItem") {
                    val factory = (if (call.arguments.size >= 3) call.getArgument(1) else null) as? LambdaExpr
                    val creation = (factory?.body as? ExpressionStmt)?.expression as? ObjectCreationExpr
                    val compMatch = creation?.takeIf {
                        Neo2612ItemComponentHandlers.isComponentRegisterItemLambda(it) === factory
                    }?.let { expr ->
                        val fqn = runCatching { expr.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                        componentHandlers.firstOrNull { it.qualifiedName == fqn }
                    }
                    require(compMatch != null && creation != null && factory != null) {
                        "Item capability provider needs explicit ItemAccess context transport: $call"
                    }
                    val accessParam = factory.getParameter(1).nameAsString
                    actions += {
                        argument.setScope(StaticJavaParser.parseExpression("net.neoforged.neoforge.capabilities.Capabilities.Item"))
                        creation.setArgument(0, com.github.javaparser.ast.expr.NameExpr(accessParam))
                    }
                    continue
                }
                require(call.arguments.size == 3) { "Capability registration has an unknown source overload: $call" }
                val factory = call.arguments.last() as? LambdaExpr
                    ?: throw IllegalArgumentException("Item capability provider needs an explicit source lambda: $call")
                val expressions = if (factory.body is ExpressionStmt) listOf((factory.body as ExpressionStmt).expression)
                    else factory.body.findAll(ReturnStmt::class.java).filter { returned ->
                        generateSequence(returned.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                            .firstOrNull { it is LambdaExpr || it is com.github.javaparser.ast.body.CallableDeclaration<*> } === factory
                    }
                        .map { it.expression.orElseThrow() }
                require(expressions.isNotEmpty()) { "Item capability provider has no explicit return: $factory" }
                actions += { argument.setScope(StaticJavaParser.parseExpression("net.neoforged.neoforge.capabilities.Capabilities.Item")) }
                for (expression in expressions) {
                    if (expression is ObjectCreationExpr && expression.type.nameAsString == "InvWrapper" &&
                        expression.type.resolve().asReferenceType().qualifiedName == Neo2612OwnedContainers.WRAPPER) {
                        require(containers.ownedFactory(expression) != null && expression.anonymousClassBody.isEmpty) {
                            "InvWrapper needs a verified slot-owning container: $expression"
                        }
                        actions += {
                            val wrapper = "net.neoforged.neoforge.transfer.item.VanillaContainerWrapper"
                            expression.replace(MethodCallExpr(StaticJavaParser.parseExpression(wrapper), "of").addArgument(expression.getArgument(0).clone()))
                        }
                    } else actions += {
                        expression.replace(MethodCallExpr(StaticJavaParser.parseExpression(target), "nativeOf").addArgument(expression.clone()))
                    }
                }
            }
        }
        return actions
    }

    private fun planEnergyDispatches(unit: CompilationUnit, requireSingle: Boolean): List<() -> Unit> {
        val capabilities = unit.findAll(FieldAccessExpr::class.java).filter {
            it.toString() == "Capabilities.EnergyStorage.BLOCK" &&
                it.resolve().asField().declaringType().qualifiedName ==
                    "net.neoforged.neoforge.capabilities.Capabilities.EnergyStorage"
        }
        val queryCalls = capabilities.mapNotNull { it.parentNode.orElse(null) as? MethodCallExpr }
        if (requireSingle) {
            require(queryCalls.size == 1) { "Expected a single generated energy capability dispatch in ${unit.types.singleOrNull()?.fullyQualifiedName}" }
        }
        return capabilities.map { capability ->
            val parent = capability.parentNode.orElse(null)
            if (parent !is MethodCallExpr) {
                return@map ({ capability.replace(StaticJavaParser.parseExpression("Capabilities.Energy.BLOCK")) })
            }
            val query = parent
            if (query.nameAsString == "registerBlockEntity") {
                val callStatement = query.parentNode.orElseThrow() as ExpressionStmt
                require(query.arguments.size == 3 && query.getArgument(1).toString() == "type" &&
                    query.getArgument(2).toString() ==
                        "(be, side) -> be instanceof LegacyCapabilityProvider provider ? provider.getCapability(LegacyCapabilities.ENERGY, side).orElse(null) : null") {
                    "Generated energy registration changed its dispatch"
                }
                ({ check(callStatement.remove()) })
            } else {
                val cast = query.parentNode.orElseThrow() as CastExpr
                val returned = cast.parentNode.orElseThrow() as ReturnStmt
                val block = returned.parentNode.orElseThrow() as BlockStmt
                require(query.nameAsString == "getCapability" && query.scope.orElseThrow().toString() == "level" &&
                    query.arguments.size == 5 && cast.type.asString() == "T" && block.statements.single() === returned) {
                    "Generated energy fallback changed its level query"
                }
                ({
                    val target = query.clone()
                    target.setArgument(0, StaticJavaParser.parseExpression("Capabilities.Energy.BLOCK"))
                    block.addStatement(0, StaticJavaParser.parseStatement("var energy = $target;"))
                    returned.setExpression(StaticJavaParser.parseExpression(
                        "energy == null ? null : (T) net.neoforged.neoforge.energy.IEnergyStorage.of(energy)"))
                })
            }
        }
    }

    private fun isDelegatingItemHandlerWrapper(type: ClassOrInterfaceDeclaration): Boolean {
        if (type.isInterface || type.extendedTypes.isNotEmpty()) return false
        val impls = type.implementedTypes.mapNotNull { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
        if (impls != listOf(Neo2612ItemHandlerProviders.MODIFIABLE)) return false
        val wrapped = type.fields.singleOrNull()?.variables?.singleOrNull() ?: return false
        return wrapped.nameAsString == "wrapped" &&
            runCatching { wrapped.type.resolve().describe() == Neo2612ItemHandlerProviders.MODIFIABLE }.getOrDefault(false) &&
            type.getMethodsByName("insertItem").singleOrNull()?.toString()?.contains("wrapped.insertItem(") == true &&
            type.getMethodsByName("extractItem").singleOrNull()?.toString()?.contains("wrapped.extractItem(") == true
    }

    private fun isCombinedChildFilterHandler(type: ClassOrInterfaceDeclaration, base: ClassOrInterfaceType?): Boolean {
        if (type.isInterface || type.fields.isNotEmpty() || base == null) return false
        if (runCatching { base.resolve().asReferenceType().qualifiedName != Neo2612ItemHandlerProviders.COMBINED }.getOrDefault(true)) {
            return false
        }
        val outer = type.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        val isBe = runCatching {
            outer.resolve().allAncestors.any { it.qualifiedName == "net.minecraft.world.level.block.entity.BlockEntity" }
        }.getOrDefault(false)
        if (!isBe) return false
        val ctor = type.constructors.singleOrNull() ?: return false
        val superCall = ctor.body.statements.singleOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ?: return false
        if (superCall.isThis || superCall.arguments.isEmpty()) return false
        val childrenOwned = superCall.arguments.all { arg ->
            val name = (arg as? com.github.javaparser.ast.expr.NameExpr)?.nameAsString ?: return@all false
            outer.getFieldByName(name).map { f ->
                runCatching { f.getVariable(0).type.resolve().asReferenceType().qualifiedName == "net.neoforged.neoforge.items.ItemStackHandler" }.getOrDefault(false)
            }.orElse(false)
        }
        return childrenOwned && type.getMethodsByName("insertItem").singleOrNull()?.toString()?.contains("super.insertItem(") == true &&
            type.getMethodsByName("extractItem").singleOrNull()?.toString()?.contains("super.extractItem(") == true
    }

    private fun isContainerModifiableAdapter(type: ClassOrInterfaceDeclaration): Boolean {
        if (type.isInterface || type.extendedTypes.isNotEmpty() || type.fields.size != 1) return false
        val impls = type.implementedTypes.mapNotNull { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
        if (impls != listOf(Neo2612ItemHandlerProviders.MODIFIABLE)) return false
        val field = type.fields.single()
        if (!field.isPrivate || !field.isFinal || field.isStatic || field.variables.size != 1) return false
        if (runCatching { field.getVariable(0).type.resolve().describe() == "net.minecraft.world.Container" }.getOrDefault(false).not()) {
            return false
        }
        val invName = field.getVariable(0).nameAsString
        return type.getMethodsByName("setStackInSlot").singleOrNull()?.toString()?.contains("$invName.setItem(") == true
    }

    private fun isHotbarRestrictedPlayerWrapper(type: ClassOrInterfaceDeclaration, base: ClassOrInterfaceType?): Boolean {
        if (type.isInterface || type.fields.isNotEmpty() || base == null) return false
        if (runCatching { base.resolve().asReferenceType().qualifiedName != "net.neoforged.neoforge.items.wrapper.PlayerMainInvWrapper" }.getOrDefault(true)) {
            return false
        }
        val method = type.methods.singleOrNull() ?: return false
        return method.nameAsString == "insertItem" && method.toString().contains("super.insertItem(")
    }

    private fun planSmartInventory(
        type: ClassOrInterfaceDeclaration,
        baseDecl: ClassOrInterfaceDeclaration?,
        project: Path,
        actions: MutableList<() -> Unit>
    ): Boolean {
        val bridge = "${transferPackage(project)}.LegacyItemHandler"
        if (Neo2612ItemStorageContracts.isSmartDelegatingInventory(type)) {
            actions += { type.addImplementedType(bridge) }
            used = true
            return true
        }
        if (baseDecl != null && Neo2612ItemStorageContracts.isSmartDelegatingInventory(baseDecl)) {
            val notify = type.getMethodsByName("extractItem").singleOrNull()?.findAll(MethodCallExpr::class.java)
                ?.singleOrNull { it.nameAsString == "notifyChangeOfContents" }
            if (notify != null) {
                actions += { notify.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$bridge.afterCommit(() -> $notify)")) }
            }
            val sound = type.getMethodsByName("insertItem").singleOrNull()?.findAll(MethodCallExpr::class.java)
                ?.singleOrNull { it.nameAsString == "playSound" }
            if (sound != null) {
                actions += { check(sound.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$bridge.afterCommit(() -> $sound)"))) }
            }
            used = true
            return true
        }
        if (baseDecl != null && isDelegatingItemHandlerWrapper(baseDecl)) {
            val insertHasSuper = type.getMethodsByName("insertItem").singleOrNull()?.toString()?.contains("super.insertItem(") == true
            val extractHasSuper = type.getMethodsByName("extractItem").singleOrNull()?.toString()?.contains("super.extractItem(") == true
            val hasTransferCallback = type.findAll(MethodCallExpr::class.java).any { it.nameAsString == "onContentTransferred" }
            if (insertHasSuper && extractHasSuper && !hasTransferCallback) {
                used = true
                return true
            }
        }
        return false
    }

    private fun isMountedStorageBase(type: ClassOrInterfaceDeclaration): Boolean {
        if (!type.isAbstract || type.extendedTypes.isNotEmpty()) return false
        val impls = type.implementedTypes.mapNotNull { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
        if (impls != listOf(Neo2612ItemHandlerProviders.MODIFIABLE)) return false
        return type.getMethodsByName("unmount").any { it.isAbstract } &&
            listOf("insertItem", "extractItem", "setStackInSlot", "getSlots", "getStackInSlot").all {
                type.getMethodsByName(it).isEmpty()
            }
    }

    private fun isWrapperMountedStorage(type: ClassOrInterfaceDeclaration): Boolean {
        if (!type.isAbstract) return false
        val base = type.extendedTypes.singleOrNull()?.let {
            runCatching { it.resolve().asReferenceType().typeDeclaration.orElse(null)?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration }.getOrNull()
        } ?: return false
        if (!isMountedStorageBase(base)) return false
        val wrapped = type.getFieldByName("wrapped").orElse(null) ?: return false
        return !wrapped.isStatic && wrapped.isFinal &&
            type.getMethodsByName("insertItem").singleOrNull()?.toString()?.contains("this.wrapped.insertItem(") == true &&
            type.getMethodsByName("extractItem").singleOrNull()?.toString()?.contains("this.wrapped.extractItem(") == true
    }

    private fun isReadOnlyCreativeMountedStorage(type: ClassOrInterfaceDeclaration): Boolean {
        val base = type.extendedTypes.singleOrNull()?.let {
            runCatching { it.resolve().asReferenceType().typeDeclaration.orElse(null)?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration }.getOrNull()
        } ?: return false
        if (!isMountedStorageBase(base)) return false
        if (type.fields.any { !it.isFinal && !it.isStatic }) return false
        val setSlot = type.getMethodsByName("setStackInSlot").singleOrNull()
        val insert = type.getMethodsByName("insertItem").singleOrNull()
        return setSlot?.body?.orElse(null)?.statements?.isEmpty() == true &&
            (insert?.body?.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)?.toString() == "ItemStack.EMPTY"
    }

    private fun planMountedStorage(type: ClassOrInterfaceDeclaration, project: Path, actions: MutableList<() -> Unit>): Boolean {
        val bridge = "${transferPackage(project)}.LegacyItemHandler"
        Neo2612LegacyCargoTransfers.plan(type, bridge)?.let {
            actions += it
            used = true
            return true
        }
        val base = type.extendedTypes.singleOrNull()
        val baseQname = base?.let { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
        if (baseQname == Neo2612ItemHandlerProviders.COMBINED &&
            type.getFieldByName("storages").isPresent &&
            listOf("insertItem", "extractItem", "setStackInSlot", "getSlots", "getStackInSlot").all { type.getMethodsByName(it).isEmpty() }
        ) {
            actions += { base.replace(StaticJavaParser.parseClassOrInterfaceType("${transferPackage(project)}.LegacyCombinedItemHandler")) }
            combinedUsed = true
            used = true
            return true
        }
        if (isWrapperMountedStorage(type)) {
            actions += {
                type.addImplementedType(bridge)
                for (operation in listOf("insert", "extract")) {
                    type.addMember(StaticJavaParser.parseMethodDeclaration("""
                        @Override public int $operation(int slot, net.neoforged.neoforge.transfer.item.ItemResource resource,
                            int amount, net.neoforged.neoforge.transfer.transaction.TransactionContext transaction) {
                            return $bridge.nativeOf(this.wrapped).$operation(slot, resource, amount, transaction);
                        }
                    """.trimIndent()))
                }
            }
            used = true
            return true
        }
        if (isMountedStorageBase(type)) {
            used = true
            return true
        }
        if (isReadOnlyCreativeMountedStorage(type)) {
            actions += { type.addImplementedType(bridge) }
            used = true
            return true
        }
        val inheritsWrapper = runCatching {
            type.resolve().allAncestors.any { anc ->
                val decl = anc.typeDeclaration.orElse(null)?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration
                decl != null && isWrapperMountedStorage(decl)
            }
        }.getOrDefault(false)
        if (inheritsWrapper && listOf("insertItem", "extractItem", "setStackInSlot").all { type.getMethodsByName(it).isEmpty() }) {
            used = true
            return true
        }
        return false
    }

    fun generated(project: Path): Map<Path, String> {
        if (!used) return emptyMap()
        val pkg = transferPackage(project)
        val names = buildList {
            add("LegacyItemHandler")
            if (combinedUsed) add("LegacyCombinedItemHandler")
            if (versionedUsed) add("LegacyInventoryVersion")
        }
        return names.associate { name ->
            val content = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
            project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java") to content
        }
    }

    private fun transferPackage(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.transfer"
}
