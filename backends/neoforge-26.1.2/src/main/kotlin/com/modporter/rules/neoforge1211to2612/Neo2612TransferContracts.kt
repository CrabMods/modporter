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
    private val createSnapshot = Neo2612CreateSourceSnapshot()
    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val unitOwner = unit.types.singleOrNull()?.fullyQualifiedName?.orElse(null)
        val pinnedCreate = unitOwner in CREATE_LEGACY_CAPABILITY_CLASSES && createSnapshot.matches(project)
        val generatedQuery = Neo2612ModMetadata.modIdOrNull(project)
            ?.let { "com.modporter.generated.$it.compat.LegacyBlockEntityCapabilityQueries" }
        if (pinnedCreate || (unitOwner != null && unitOwner == generatedQuery)) {
            actions += planEnergyDispatches(unit, requireSingle = pinnedCreate)
        }
        if (unitOwner in Neo2612CreateCargoTransfers.storageOwners && createSnapshot.matches(project)) {
            actions += Neo2612CreateCargoTransfers.planExternalStorage(unit, transferPackage(project))
            combinedUsed = true
            used = true
        }
        val old = "net.neoforged.neoforge.items.IItemHandler"
        if (unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "ItemStackHandler" &&
                it.resolve().asReferenceType().qualifiedName == "net.neoforged.neoforge.items.ItemStackHandler" }) used = true
        if (unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "IItemHandler" && it.resolve().asReferenceType().qualifiedName == old }) used = true
        for (type in unit.findAll(EnumDeclaration::class.java)) {
            val sourceType = type.fullyQualifiedName.orElse(null)
            if (sourceType != null && sourceType in Neo2612CreatePackagerTransfers.sourceTypes && createSnapshot.matches(project)) {
                actions += Neo2612CreatePackagerTransfers.plan(type, sourceType, transferPackage(project))
                used = true
            }
        }
        val componentHandlers = unit.findAll(ClassOrInterfaceDeclaration::class.java)
            .mapNotNull { Neo2612ItemComponentHandlers.matchComponentHandler(it, unit) }
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val sourceType = type.fullyQualifiedName.orElse(null)
            if (sourceType != null && sourceType in Neo2612CreateItemSlotTransfers.sourceTypes && createSnapshot.matches(project)) {
                actions += Neo2612CreateItemSlotTransfers.plan(type, sourceType, transferPackage(project))
                used = true
                continue
            }
            if (sourceType != null && sourceType in Neo2612CreateBeltTransfers.sourceTypes && createSnapshot.matches(project)) {
                actions += Neo2612CreateBeltTransfers.plan(type, sourceType, transferPackage(project))
                used = true
                continue
            }
            if (sourceType != null && sourceType in Neo2612CreateDepotTransfers.sourceTypes && createSnapshot.matches(project)) {
                actions += Neo2612CreateDepotTransfers.plan(type, sourceType, transferPackage(project))
                used = true
                continue
            }
            if (sourceType != null && sourceType in Neo2612CreateDeployerTransfers.sourceTypes && createSnapshot.matches(project)) {
                actions += Neo2612CreateDeployerTransfers.plan(type, sourceType, transferPackage(project))
                used = true
                continue
            }
            if (sourceType != null && sourceType in Neo2612CreateTunnelTransfers.sourceTypes && createSnapshot.matches(project)) {
                actions += Neo2612CreateTunnelTransfers.plan(type, sourceType, transferPackage(project))
                used = true
                continue
            }
            if (sourceType != null && sourceType in Neo2612CreatePackagerTransfers.sourceTypes && createSnapshot.matches(project)) {
                actions += Neo2612CreatePackagerTransfers.plan(type, sourceType, transferPackage(project))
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
            if (planSmartInventory(type, project, actions)) continue
            if (sourceType == CREATE_PORTABLE_HANDLER && createSnapshot.matches(project)) {
                require(base?.resolve()?.asReferenceType()?.qualifiedName == "com.simibubi.create.foundation.item.ItemHandlerWrapper")
                val bridge = "${transferPackage(project)}.LegacyItemHandler"
                val observers = listOf("insertItem", "extractItem").map { name ->
                    type.getMethodsByName(name).single().findAll(MethodCallExpr::class.java)
                        .single { it.nameAsString == "onContentTransferred" && it.arguments.isEmpty() }
                }
                // The inherited bridge dispatches through these overrides and their connection checks.
                actions += {
                    for (observer in observers) {
                        check(observer.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$bridge.afterCommit(() -> onContentTransferred())")))
                    }
                }
                used = true
                continue
            }
            if (sourceType == CREATE_MILLSTONE_INVENTORY && createSnapshot.matches(project)) {
                require(base?.resolve()?.asReferenceType()?.qualifiedName == Neo2612ItemHandlerProviders.COMBINED)
                val bridge = "${transferPackage(project)}.LegacyItemHandler"
                // Both children use journaled storage. Dispatch through the legacy overrides to keep recipe
                // filtering and the asymmetric input/output access when the native caller moves a resource.
                actions += { type.addImplementedType(bridge) }
                used = true
                continue
            }
            // This public legacy adapter has no use sites in the verified Create snapshot, including no
            // capability registration. Keep its arbitrary Container behavior on the still-present legacy API.
            if (sourceType == CREATE_LEGACY_CONTAINER_HANDLER && createSnapshot.matches(project)) continue
            // ToolboxEquipPacket constructs this wrapper only for the synchronous legacy helper that returns
            // items to a player. PlayerMainInvWrapper and ItemHandlerHelper.insertItemStacked still ship in 26.1.2.
            if (type.fullyQualifiedName.orElse(null) == "com.simibubi.create.content.equipment.toolbox.ItemReturnInvWrapper" &&
                base?.resolve()?.asReferenceType()?.qualifiedName == "net.neoforged.neoforge.items.wrapper.PlayerMainInvWrapper" &&
                createSnapshot.matches(project)) continue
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
            val versioned = Neo2612CreateVersionedInventory.plan(type) { transferPackage(project) }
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
                for (expression in expressions) actions += {
                    expression.replace(MethodCallExpr(StaticJavaParser.parseExpression(target), "nativeOf").addArgument(expression.clone()))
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
                    "Create's generated energy registration changed its dispatch"
                }
                // The pinned Create snapshot exposes no energy provider for this registrar to forward to.
                ({ check(callStatement.remove()) })
            } else {
                val cast = query.parentNode.orElseThrow() as CastExpr
                val returned = cast.parentNode.orElseThrow() as ReturnStmt
                val block = returned.parentNode.orElseThrow() as BlockStmt
                require(query.nameAsString == "getCapability" && query.scope.orElseThrow().toString() == "level" &&
                    query.arguments.size == 5 && cast.type.asString() == "T" && block.statements.single() === returned) {
                    "Create's generated energy fallback changed its level query"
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

    private fun planSmartInventory(type: ClassOrInterfaceDeclaration, project: Path, actions: MutableList<() -> Unit>): Boolean {
        val name = type.fullyQualifiedName.orElse(null) ?: return false
        if (name !in CREATE_SMART_INVENTORIES || !createSnapshot.matches(project)) return false
        val bridge = "${transferPackage(project)}.LegacyItemHandler"
        when (name) {
            Neo2612ItemStorageContracts.CREATE_SMART_INVENTORY -> actions += { type.addImplementedType(bridge) }
            "com.simibubi.create.content.processing.basin.BasinInventory" -> {
                // All slot mutations go to the same journaled handler. Keep the basin's separate notification, but
                // publish it only when an actual transfer commits, so a canceled output does not wake its machinery.
                val notify = type.getMethodsByName("extractItem").single().findAll(MethodCallExpr::class.java)
                    .single { it.nameAsString == "notifyChangeOfContents" }
                actions += { notify.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$bridge.afterCommit(() -> $notify)")) }
            }
            CREATE_CRAFTER_INVENTORY -> {
                val sound = type.getMethodsByName("insertItem").single().findAll(MethodCallExpr::class.java)
                    .single { it.nameAsString == "playSound" }
                actions += {
                    check(sound.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$bridge.afterCommit(() -> $sound)")))
                }
            }
        }
        // The package-port wrapper only filters packages before forwarding to SmartInventory via ItemHandlerWrapper.
        used = true
        return true
    }

    private fun planMountedStorage(type: ClassOrInterfaceDeclaration, project: Path, actions: MutableList<() -> Unit>): Boolean {
        val name = type.fullyQualifiedName.orElse(null) ?: return false
        if (name !in CREATE_MOUNTED_STORAGE || !createSnapshot.matches(project)) return false
        val bridge = "${transferPackage(project)}.LegacyItemHandler"
        when (name) {
            "$CREATE_STORAGE.MountedItemStorageWrapper" -> {
                val base = type.extendedTypes.single()
                require(base.resolve().asReferenceType().qualifiedName == Neo2612ItemHandlerProviders.COMBINED)
                actions += { base.replace(StaticJavaParser.parseClassOrInterfaceType("${transferPackage(project)}.LegacyCombinedItemHandler")) }
                combinedUsed = true
            }
            "$CREATE_STORAGE.WrapperMountedItemStorage" -> actions += {
                type.addImplementedType(bridge)
                // The source's legacy methods still dispatch through `wrapped`. Native mutations use the same
                // verified child with the original transaction, so add-ons cannot put an unjournaled legacy child
                // behind this public wrapper and expose it to native callers.
                for (operation in listOf("insert", "extract")) {
                    type.addMember(StaticJavaParser.parseMethodDeclaration("""
                        @Override public int $operation(int slot, net.neoforged.neoforge.transfer.item.ItemResource resource,
                            int amount, net.neoforged.neoforge.transfer.transaction.TransactionContext transaction) {
                            return $bridge.nativeOf(this.wrapped).$operation(slot, resource, amount, transaction);
                        }
                    """.trimIndent()))
                }
            }
            "com.simibubi.create.content.logistics.crate.CreativeCrateMountedStorage" -> actions += {
                // The creative crate only produces stack copies and discards insertions. Its filter and cached stack
                // are fixed at construction; neither operation changes its contents.
                type.addImplementedType(bridge)
            }
            Neo2612CreateCargoTransfers.TYPE -> actions += Neo2612CreateCargoTransfers.plan(type, bridge)
        }
        // The abstract base declares the legacy API. The other audited subclasses inherit their journaled
        // delegate from WrapperMountedItemStorage without overriding the inventory operations.
        used = true
        return true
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

    private companion object {
        val CREATE_LEGACY_CAPABILITY_CLASSES = setOf(
            "com.modporter.generated.create.compat.LegacyBlockEntityCapabilities",
            "com.modporter.generated.create.compat.LegacyBlockEntityCapabilityQueries"
        )
        const val CREATE_STORAGE = "com.simibubi.create.api.contraption.storage.item"
        const val CREATE_CRAFTER_INVENTORY = "com.simibubi.create.content.kinetics.crafter.MechanicalCrafterBlockEntity.Inventory"
        const val CREATE_PORTABLE_HANDLER =
            "com.simibubi.create.content.contraptions.actors.psi.PortableItemInterfaceBlockEntity.InterfaceItemHandler"
        const val CREATE_MILLSTONE_INVENTORY = "com.simibubi.create.content.kinetics.millstone.MillstoneBlockEntity.MillstoneInventoryHandler"
        const val CREATE_LEGACY_CONTAINER_HANDLER =
            "com.simibubi.create.content.contraptions.mounted.ItemHandlerModifiableFromIInventory"
        val CREATE_MOUNTED_STORAGE = setOf(
            "$CREATE_STORAGE.MountedItemStorage",
            "$CREATE_STORAGE.MountedItemStorageWrapper",
            Neo2612CreateCargoTransfers.TYPE,
            "$CREATE_STORAGE.WrapperMountedItemStorage",
            "$CREATE_STORAGE.chest.ChestMountedStorage",
            "$CREATE_STORAGE.simple.SimpleMountedStorage",
            "com.simibubi.create.content.contraptions.behaviour.dispenser.storage.DispenserMountedStorage",
            "com.simibubi.create.content.equipment.toolbox.ToolboxMountedStorage",
            "com.simibubi.create.content.logistics.crate.CreativeCrateMountedStorage",
            "com.simibubi.create.content.logistics.depot.storage.DepotMountedStorage",
            "com.simibubi.create.content.logistics.vault.ItemVaultMountedStorage",
            "com.simibubi.create.impl.contraption.storage.FallbackMountedStorage"
        )
        val CREATE_SMART_INVENTORIES = setOf(
            Neo2612ItemStorageContracts.CREATE_SMART_INVENTORY,
            CREATE_CRAFTER_INVENTORY,
            "com.simibubi.create.content.processing.basin.BasinInventory",
            "com.simibubi.create.content.logistics.packagePort.PackagePortAutomationInventoryWrapper"
        )
    }
}
