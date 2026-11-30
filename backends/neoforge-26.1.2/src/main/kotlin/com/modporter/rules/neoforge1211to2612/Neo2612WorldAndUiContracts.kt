package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import java.nio.file.Path

/** General 1.21.1 -> 26.1.2 contracts across reload listeners, chat events, tooltips, fluids, and entity/block hooks. */
internal object Neo2612WorldAndUiContracts {
    private const val ADD_SERVER_RELOAD_SOURCE = "net.neoforged.neoforge.event.AddReloadListenerEvent"
    private const val ADD_SERVER_RELOAD_TARGET = "net.neoforged.neoforge.event.AddServerReloadListenersEvent"
    private const val ADD_CLIENT_RELOAD_SOURCE = "net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent"
    private const val ADD_CLIENT_RELOAD_TARGET = "net.neoforged.neoforge.client.event.AddClientReloadListenersEvent"
    private const val CLICK_EVENT = "net.minecraft.network.chat.ClickEvent"
    private const val HOVER_EVENT = "net.minecraft.network.chat.HoverEvent"
    private const val CLIENT_TOOLTIP = "net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent"
    private const val GUI_GRAPHICS = "net.minecraft.client.gui.GuiGraphics"
    private const val GUI_GRAPHICS_EXTRACTOR = "net.minecraft.client.gui.GuiGraphicsExtractor"
    private const val FLUID_TYPE = "net.neoforged.neoforge.fluids.FluidType"
    private const val FLOWING_FLUID = "net.minecraft.world.level.material.FlowingFluid"
    private const val BUCKET_PICKUP = "net.minecraft.world.level.block.BucketPickup"
    private const val BUCKET_ITEM = "net.minecraft.world.item.BucketItem"
    private const val DIMENSION_TYPE = "net.minecraft.world.level.dimension.DimensionType"
    private const val ENTITY = "net.minecraft.world.entity.Entity"
    private const val PLAYER = "net.minecraft.world.entity.player.Player"
    private const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
    private const val BLOCK_STATE_BASE = "net.minecraft.world.level.block.state.BlockBehaviour.BlockStateBase"
    private const val BLOCK_STATE = "net.minecraft.world.level.block.state.BlockState"
    private const val WORLD_GETTER = "net.minecraft.world.level.BlockAndTintGetter"
    private const val LIGHT_GETTER = "net.minecraft.world.level.BlockAndLightGetter"
    private const val LEVEL = "net.minecraft.world.level.Level"
    private const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
    private const val BLOCK_POS = "net.minecraft.core.BlockPos"
    private const val BLOCK_STATE_SIMPLE_FQN = "net.minecraft.world.level.block.state.BlockState"
    private const val WATER_EVAPORATES = "net.minecraft.world.attribute.EnvironmentAttributes.WATER_EVAPORATES"

    private val CREATE_RELOAD_OWNERS = setOf(
        "com.simibubi.create.foundation.events.ClientEvents",
        "com.simibubi.create.foundation.events.CommonEvents"
    )
    private val CREATE_CHAT_OWNERS = setOf(
        "com.simibubi.create.CreateClient",
        "com.simibubi.create.infrastructure.command.DumpRailwaysCommand",
        "com.simibubi.create.content.schematics.cannon.MaterialChecklist"
    )
    private val CREATE_DIMENSION_OWNERS = setOf(
        "com.simibubi.create.foundation.utility.BlockHelper",
        "com.simibubi.create.content.fluids.OpenEndedPipe",
        "com.simibubi.create.content.fluids.transfer.FluidFillingBehaviour"
    )
    private val FLUID_TYPE_GETTER_METHODS = mapOf(
        "getLightLevel" to 1,
        "getDensity" to 1,
        "getTemperature" to 1,
        "getViscosity" to 1,
        "getBlockForFluidState" to 0,
        "getStateForPlacement" to 0,
        "canBePlacedInLevel" to 0
    )

    val names: List<String> = listOf(
        ADD_SERVER_RELOAD_SOURCE,
        ADD_CLIENT_RELOAD_SOURCE,
        CLICK_EVENT,
        HOVER_EVENT,
        CLIENT_TOOLTIP,
        FLUID_TYPE,
        FLOWING_FLUID,
        BUCKET_PICKUP,
        BUCKET_ITEM,
        DIMENSION_TYPE,
        ENTITY,
        BLOCK_STATE_BASE,
        BLOCK_STATE
    )

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        val primaryFqn = unit.primaryType.flatMap { it.fullyQualifiedName }.orElse("")
        val primarySimple = unit.primaryType.map { it.nameAsString }.orElse("")
        reloadListeners(project, unit, primaryFqn, types, actions)
        chatEvents(unit, primaryFqn, actions)
        clientTooltipComponents(unit, actions)
        fluidTypes(unit, actions)
        flowingFluids(unit, actions)
        bucketUsers(unit, actions)
        ultraWarm(unit, primaryFqn, types, actions)
        entityHooks(unit, primarySimple, types, actions)
        stateOffsets(unit, types, actions)
        return actions
    }

    private data class ReloadSpec(val source: String, val target: String, val callName: String)

    private val RELOAD_SPECS = listOf(
        ReloadSpec(ADD_SERVER_RELOAD_SOURCE, ADD_SERVER_RELOAD_TARGET, "addListener"),
        ReloadSpec(ADD_CLIENT_RELOAD_SOURCE, ADD_CLIENT_RELOAD_TARGET, "registerReloadListener")
    )

    private fun reloadListeners(project: Path, unit: CompilationUnit, ownerFqn: String, types: TypeSolver,
                                actions: MutableList<Pair<Node, () -> Unit>>) {
        if (ownerFqn in CREATE_RELOAD_OWNERS) return
        val modId = Neo2612ModMetadata.supportOwner(project) ?: "modporter"
        val replacedEventTypes = mutableSetOf<String>()
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.parameters.size != 1) continue
            val parameter = method.getParameter(0)
            val paramType = describe(parameter.type) ?: continue
            val spec = RELOAD_SPECS.singleOrNull { it.source == paramType } ?: continue
            val calls = method.findAll(MethodCallExpr::class.java).filter { call ->
                call.arguments.size == 1 && call.nameAsString == spec.callName &&
                    call.scope.orElse(null)?.toString() == parameter.nameAsString &&
                    runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() == spec.source
            }
            val usedSlugs = linkedSetOf<String>()
            val slugs = calls.mapIndexed { index, call ->
                val base = listenerSlug(call.getArgument(0), index + 1)
                var candidate = base
                var suffix = 2
                while (!usedSlugs.add(candidate)) candidate = "${base}_${suffix++}"
                candidate
            }
            val orderedTopLevel = method.body.map { body ->
                body.statements.mapNotNull { stmt ->
                    val expr = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr ?: return@mapNotNull null
                    val idx = calls.indexOfFirst { it === expr }
                    if (idx >= 0) slugs[idx] else null
                }
            }.orElse(emptyList())
            replacedEventTypes += spec.source
            val hasSingleImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == spec.source }
            fun idExpr(slug: String) = "net.minecraft.resources.Identifier.fromNamespaceAndPath(\"$modId\", \"$slug\")"
            calls.zip(slugs).forEach { (call, slug) ->
                actions += call to {
                    call.setName("addListener")
                    call.arguments.addFirst(StaticJavaParser.parseExpression(idExpr(slug)))
                }
            }
            actions += parameter to {
                parameter.setType(if (hasSingleImport) spec.target.substringAfterLast('.') else spec.target)
                if (orderedTopLevel.size > 1) {
                    val body = method.body.orElseThrow()
                    for ((before, after) in orderedTopLevel.zipWithNext()) {
                        body.addStatement(StaticJavaParser.parseStatement(
                            "${parameter.nameAsString}.addDependency(${idExpr(before)}, ${idExpr(after)});"))
                    }
                }
            }
        }
        if (replacedEventTypes.isNotEmpty()) actions += unit to {
            for (source in replacedEventTypes) {
                val target = RELOAD_SPECS.single { it.source == source }.target
                val simple = source.substringAfterLast('.')
                val stillReferenced = unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple && !it.scope.isPresent } ||
                    unit.findAll(NameExpr::class.java).any { it.nameAsString == simple }
                if (!stillReferenced) {
                    unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == source }
                        .forEach { it.setName(target) }
                }
            }
        }
    }

    private fun listenerSlug(arg: Expression, ordinal: Int): String {
        val raw = when (arg) {
            is NameExpr -> arg.nameAsString
            is ObjectCreationExpr -> arg.type.nameAsString
            is MethodCallExpr -> arg.nameAsString
            is FieldAccessExpr -> arg.nameAsString
            else -> "listener_$ordinal"
        }
        val snake = raw.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2")
            .lowercase()
            .replace(Regex("[^a-z0-9_.-]+"), "_")
            .trim('_')
        return snake.ifEmpty { "listener_$ordinal" }
    }

    private fun chatEvents(unit: CompilationUnit, ownerFqn: String, actions: MutableList<Pair<Node, () -> Unit>>) {
        if (ownerFqn in CREATE_CHAT_OWNERS) return
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.arguments.size != 2 || creation.anonymousClassBody.isPresent) continue
            val simple = creation.type.nameAsString
            if (simple != "ClickEvent" && simple != "HoverEvent") continue
            val source = describe(creation.type) ?: continue
            if (source != CLICK_EVENT && source != HOVER_EVENT) continue
            val action = creation.getArgument(0) as? FieldAccessExpr ?: continue
            val decl = runCatching { action.resolve() }.getOrNull() ?: continue
            val actionOwner = when {
                decl.isEnumConstant -> decl.type.describe()
                decl.isField && decl.asField().isStatic -> decl.asField().declaringType().qualifiedName
                else -> null
            }
            if (actionOwner != "$source.Action") continue
            val recordName = when (source to action.nameAsString) {
                CLICK_EVENT to "OPEN_URL" -> "$CLICK_EVENT.OpenUrl"
                CLICK_EVENT to "OPEN_FILE" -> "$CLICK_EVENT.OpenFile"
                CLICK_EVENT to "RUN_COMMAND" -> "$CLICK_EVENT.RunCommand"
                CLICK_EVENT to "SUGGEST_COMMAND" -> "$CLICK_EVENT.SuggestCommand"
                CLICK_EVENT to "CHANGE_PAGE" -> "$CLICK_EVENT.ChangePage"
                CLICK_EVENT to "COPY_TO_CLIPBOARD" -> "$CLICK_EVENT.CopyToClipboard"
                HOVER_EVENT to "SHOW_TEXT" -> "$HOVER_EVENT.ShowText"
                else -> continue
            }
            val payload = creation.getArgument(1)
            val payloadType = runCatching { payload.calculateResolvedType().describe() }.getOrNull()
            actions += creation to {
                val cloned = payload.clone()
                val arg = when (recordName) {
                    "$CLICK_EVENT.OpenUrl" -> if (payloadType == "java.net.URI") cloned
                    else MethodCallExpr(StaticJavaParser.parseExpression("java.net.URI"), "create").addArgument(cloned)
                    "$CLICK_EVENT.ChangePage" -> if (payloadType == "int" || payloadType == "java.lang.Integer") cloned
                    else MethodCallExpr(StaticJavaParser.parseExpression("java.lang.Integer"), "parseInt").addArgument(cloned)
                    else -> cloned
                }
                creation.setType(recordName)
                creation.setArguments(com.github.javaparser.ast.NodeList(arg))
            }
        }
    }

    private fun clientTooltipComponents(unit: CompilationUnit, actions: MutableList<Pair<Node, () -> Unit>>) {
        for ((owner, methods) in typeBodies(unit) { decl -> implementsOrExtends(decl, CLIENT_TOOLTIP) }) {
            val hasZeroHeight = methods.singleOrNull { it.nameAsString == "getHeight" && it.parameters.isEmpty() && !it.isStatic }
            val hasFontHeight = methods.any {
                it.nameAsString == "getHeight" && it.parameters.size == 1 &&
                    describe(it.getParameter(0).type) == "net.minecraft.client.gui.Font"
            }
            if (hasZeroHeight != null && !hasFontHeight) {
                val fontParam = uniqueName(usedNames(hasZeroHeight), "modporterFont")
                actions += hasZeroHeight to {
                    hasZeroHeight.annotations.removeIf { it.nameAsString == "Override" }
                    owner(StaticJavaParser.parseMethodDeclaration(
                        "@Override public int getHeight(net.minecraft.client.gui.Font $fontParam) { return this.getHeight(); }"))
                }
            }
            for (method in methods.filter { !it.isStatic && it.nameAsString == "renderImage" && it.parameters.size == 4 }) {
                val p0 = describe(method.getParameter(0).type)
                val p3 = describe(method.getParameter(3).type)
                if (p0 != "net.minecraft.client.gui.Font" || (p3 != GUI_GRAPHICS && p3 != GUI_GRAPHICS_EXTRACTOR)) continue
                val names = usedNames(method)
                val widthName = uniqueName(names, "modporterWidth")
                val heightName = uniqueName(names + widthName, "modporterHeight")
                actions += method to {
                    method.setName("extractImage")
                    method.parameters.add(3, Parameter(com.github.javaparser.ast.type.PrimitiveType.intType(), widthName))
                    method.parameters.add(4, Parameter(com.github.javaparser.ast.type.PrimitiveType.intType(), heightName))
                }
            }
        }
    }

    private fun fluidTypes(unit: CompilationUnit, actions: MutableList<Pair<Node, () -> Unit>>) {
        var retypedGetter = false
        for ((_, methods) in typeBodies(unit) { decl -> implementsOrExtends(decl, FLUID_TYPE) }) {
            for (method in methods.filter { !it.isStatic }) {
                val expectedPos = FLUID_TYPE_GETTER_METHODS[method.nameAsString]
                if (expectedPos != null && method.parameters.size == 3) {
                    val param = method.getParameter(expectedPos)
                    val type = param.type as? ClassOrInterfaceType
                    if (type != null && describe(type) == WORLD_GETTER) {
                        retypedGetter = true
                        actions += type to { param.setType(StaticJavaParser.parseClassOrInterfaceType(LIGHT_GETTER)) }
                    }
                } else if (method.isPrivate) {
                    for (param in method.parameters) {
                        val type = param.type as? ClassOrInterfaceType ?: continue
                        if (describe(type) == WORLD_GETTER) {
                            retypedGetter = true
                            actions += type to { param.setType(StaticJavaParser.parseClassOrInterfaceType(LIGHT_GETTER)) }
                        }
                    }
                }
                if (method.nameAsString == "getSound" && method.parameters.size == 4 && describe(method.getParameter(0).type) == PLAYER) {
                    retypePlayerToLivingEntity(method, actions)
                }
            }
        }
        if (retypedGetter) actions += unit to {
            if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "BlockAndTintGetter" && !it.scope.isPresent }) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == WORLD_GETTER }.forEach { it.remove() }
            }
        }
    }

    private fun flowingFluids(unit: CompilationUnit, actions: MutableList<Pair<Node, () -> Unit>>) {
        for ((_, methods) in typeBodies(unit) { decl -> implementsOrExtends(decl, FLOWING_FLUID) }) {
            for (method in methods.filter { !it.isStatic }) {
                if (method.nameAsString == "getNewLiquid" && method.parameters.size == 3 &&
                    describe(method.getParameter(0).type) == LEVEL &&
                    describe(method.getParameter(1).type) == BLOCK_POS &&
                    describe(method.getParameter(2).type) == BLOCK_STATE_SIMPLE_FQN) {
                    val levelParam = method.getParameter(0)
                    actions += levelParam to { levelParam.setType(StaticJavaParser.parseClassOrInterfaceType(SERVER_LEVEL)) }
                } else if (method.nameAsString == "tick" && method.parameters.size == 3 &&
                    describe(method.getParameter(0).type) == LEVEL &&
                    describe(method.getParameter(1).type) == BLOCK_POS &&
                    describe(method.getParameter(2).type) == "net.minecraft.world.level.material.FluidState") {
                    val levelParam = method.getParameter(0)
                    val stateParamName = uniqueName(usedNames(method), "modporterBlockState")
                    val superCalls = method.findAll(MethodCallExpr::class.java).filter {
                        it.scope.orElse(null) is SuperExpr && it.nameAsString == "tick" && it.arguments.size == 3
                    }
                    superCalls.forEach { call ->
                        actions += call to { call.arguments.add(2, NameExpr(stateParamName)) }
                    }
                    actions += method to {
                        levelParam.setType(StaticJavaParser.parseClassOrInterfaceType(SERVER_LEVEL))
                        method.parameters.add(2, Parameter(StaticJavaParser.parseClassOrInterfaceType(BLOCK_STATE_SIMPLE_FQN), stateParamName))
                    }
                }
            }
        }
    }

    private fun bucketUsers(unit: CompilationUnit, actions: MutableList<Pair<Node, () -> Unit>>) {
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface) continue
            val decl = runCatching { type.resolve() }.getOrNull() ?: continue
            val isPickup = implementsOrExtends(decl, BUCKET_PICKUP)
            val isBucket = implementsOrExtends(decl, BUCKET_ITEM)
            if (!isPickup && !isBucket) continue
            for (method in type.methods.filter { !it.isStatic }) {
                val match = when (method.nameAsString) {
                    "pickupBlock" -> isPickup && method.parameters.size == 4
                    "emptyContents" -> isBucket && method.parameters.size in 4..5
                    "playEmptySound" -> isBucket && method.parameters.size == 3
                    else -> false
                }
                if (match && describe(method.getParameter(0).type) == PLAYER) {
                    retypePlayerToLivingEntity(method, actions)
                }
            }
        }
    }

    private fun retypePlayerToLivingEntity(method: MethodDeclaration, actions: MutableList<Pair<Node, () -> Unit>>) {
        val param = method.getParameter(0)
        val origName = param.nameAsString
        val names = usedNames(method)
        val userParam = uniqueName(names, "modporterUser")
        val body = method.body.orElse(null)
        val referenced = body != null && body.findAll(NameExpr::class.java).any { use ->
            use.nameAsString == origName && runCatching { use.resolve().toAst().orElse(null) }.getOrNull() === param
        }
        actions += param to {
            param.setType(StaticJavaParser.parseClassOrInterfaceType(LIVING_ENTITY))
            param.setName(userParam)
            if (referenced && body != null) {
                body.statements.add(0, StaticJavaParser.parseStatement(
                    "final $PLAYER $origName = $userParam instanceof $PLAYER ? ($PLAYER) $userParam : null;"))
            }
        }
    }

    private fun ultraWarm(unit: CompilationUnit, ownerFqn: String, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        if (ownerFqn in CREATE_DIMENSION_OWNERS) return
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "ultraWarm" || call.arguments.isNotEmpty()) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != DIMENSION_TYPE) continue
            val dimCall = call.scope.orElse(null) as? MethodCallExpr ?: continue
            if (dimCall.nameAsString != "dimensionType" || dimCall.arguments.isNotEmpty()) continue
            val levelExpr = dimCall.scope.orElse(null) ?: continue
            val posExpr = enclosingPosExpression(call, entityFallback = null) ?: "$BLOCK_POS.ZERO"
            actions += call to {
                val envCall = MethodCallExpr(levelExpr.clone(), "environmentAttributes")
                val replacement = MethodCallExpr(envCall, "getValue")
                    .addArgument(StaticJavaParser.parseExpression(WATER_EVAPORATES))
                    .addArgument(StaticJavaParser.parseExpression(posExpr))
                check(call.replace(replacement)) { "DimensionType#ultraWarm lost its AST parent: $call" }
            }
        }
    }

    private fun entityHooks(unit: CompilationUnit, ownerSimple: String, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "onAboveBubbleCol" || call.arguments.size != 1) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != ENTITY) continue
            val posExpr = enclosingPosExpression(call, entityFallback = call.scope.orElse(null)?.toString())
                ?: continue
            actions += call to {
                call.setName("onAboveBubbleColumn")
                call.addArgument(StaticJavaParser.parseExpression(posExpr))
            }
        }
        if (ownerSimple == "ShadowSteelItem") return
        for (field in unit.findAll(FieldAccessExpr::class.java)) {
            if (field.nameAsString != "fallDistance") continue
            val resolved = runCatching { Neo2612Resolution.field(field, types) }.getOrNull() ?: continue
            if (!resolved.isField || resolved.asField().declaringType().qualifiedName != ENTITY) continue
            val parent = field.parentNode.orElse(null)
            if (parent is AssignExpr && parent.target === field) continue
            if (parent is UnaryExpr && parent.operator in setOf(
                    UnaryExpr.Operator.PREFIX_INCREMENT,
                    UnaryExpr.Operator.PREFIX_DECREMENT,
                    UnaryExpr.Operator.POSTFIX_INCREMENT,
                    UnaryExpr.Operator.POSTFIX_DECREMENT
                )) continue
            actions += field to {
                val cast = StaticJavaParser.parseExpression<Expression>("((float) $field)")
                check(field.replace(cast)) { "Entity.fallDistance read lost its AST parent: $field" }
            }
        }
    }

    private fun stateOffsets(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getOffset" || call.arguments.size != 2) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val owner = resolved.declaringType().qualifiedName
            if (owner != BLOCK_STATE_BASE && owner != BLOCK_STATE) continue
            val arg0 = call.getArgument(0)
            if (!effectFreeScope(arg0)) continue
            actions += call to { call.arguments.removeAt(0) }
        }
    }

    private fun effectFreeScope(expr: Expression): Boolean = when (expr) {
        is NameExpr, is ThisExpr -> true
        is FieldAccessExpr -> effectFreeScope(expr.scope)
        is EnclosedExpr -> effectFreeScope(expr.inner)
        else -> false
    }

    private fun enclosingPosExpression(node: Node, entityFallback: String?): String? {
        val callable = generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .filterIsInstance<CallableDeclaration<*>>()
            .firstOrNull()
        val posParams = callable?.parameters?.filter { describe(it.type) == BLOCK_POS }.orEmpty()
        if (posParams.size == 1) return posParams.single().nameAsString
        val entityParams = callable?.parameters?.filter {
            val fqn = describe(it.type) ?: return@filter false
            fqn == ENTITY || fqn == PLAYER || fqn == LIVING_ENTITY
        }.orEmpty()
        if (entityParams.size == 1) return "${entityParams.single().nameAsString}.blockPosition()"
        return entityFallback?.let { "$it.blockPosition()" }
    }

    private data class TypeBody(
        val addMember: (com.github.javaparser.ast.body.BodyDeclaration<*>) -> Unit,
        val methods: List<MethodDeclaration>
    )

    private fun typeBodies(unit: CompilationUnit, predicate: (ResolvedReferenceTypeDeclaration) -> Boolean): List<TypeBody> {
        val out = mutableListOf<TypeBody>()
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface) continue
            val decl = runCatching { type.resolve() }.getOrNull() ?: continue
            if (predicate(decl)) out += TypeBody({ member -> type.addMember(member) }, type.methods)
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val body = creation.anonymousClassBody.orElse(null) ?: continue
            val decl = runCatching { creation.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: continue
            if (predicate(decl)) out += TypeBody({ member -> body.add(member) }, body.filterIsInstance<MethodDeclaration>())
        }
        return out
    }

    private fun implementsOrExtends(decl: ResolvedReferenceTypeDeclaration, targetFqn: String): Boolean =
        decl.qualifiedName == targetFqn ||
            runCatching { decl.allAncestors.any { it.qualifiedName == targetFqn } }.getOrDefault(false)

    private fun describe(type: com.github.javaparser.ast.type.Type): String? =
        runCatching { type.resolve().describe() }.getOrNull()

    private fun usedNames(node: Node): Set<String> =
        node.findAll(Parameter::class.java).map { it.nameAsString }.toSet() +
            node.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).map { it.nameAsString } +
            node.findAll(NameExpr::class.java).map { it.nameAsString }

    private fun uniqueName(used: Set<String>, base: String): String {
        if (base !in used) return base
        var idx = 2
        while ("$base$idx" in used) idx++
        return "$base$idx"
    }
}
