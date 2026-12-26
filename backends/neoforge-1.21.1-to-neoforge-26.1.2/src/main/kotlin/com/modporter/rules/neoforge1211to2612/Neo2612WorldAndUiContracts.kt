package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.ArrayAccessExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.Name
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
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
    private const val LIQUID_BLOCK_CONTAINER = "net.minecraft.world.level.block.LiquidBlockContainer"
    private const val CAULDRON_INTERACTION = "net.minecraft.core.cauldron.CauldronInteraction"
    private const val CAULDRON_INTERACTIONS = "net.minecraft.core.cauldron.CauldronInteractions"
    private const val BANNER_PATTERN_ITEM = "net.minecraft.world.item.BannerPatternItem"
    private const val DATA_COMPONENTS = "net.minecraft.core.component.DataComponents"
    private const val MOB = "net.minecraft.world.entity.Mob"
    private const val BLOCK_BEHAVIOUR = "net.minecraft.world.level.block.state.BlockBehaviour"
    private const val I_BLOCK_EXTENSION = "net.neoforged.neoforge.common.extensions.IBlockExtension"
    private const val BLOCK_GETTER = "net.minecraft.world.level.BlockGetter"
    private const val LEVEL_READER = "net.minecraft.world.level.LevelReader"
    private const val ITEM = "net.minecraft.world.item.Item"
    private const val I_ITEM_EXTENSION = "net.neoforged.neoforge.common.extensions.IItemExtension"
    private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
    private const val DIMENSION_TYPE = "net.minecraft.world.level.dimension.DimensionType"
    private const val ENTITY = "net.minecraft.world.entity.Entity"
    private const val I_ENTITY_EXTENSION = "net.neoforged.neoforge.common.extensions.IEntityExtension"
    private const val PLAYER = "net.minecraft.world.entity.player.Player"
    private const val LIVING_ENTITY = "net.minecraft.world.entity.LivingEntity"
    private const val BLOCK_STATE_BASE = "net.minecraft.world.level.block.state.BlockBehaviour.BlockStateBase"
    private const val BLOCK_STATE = "net.minecraft.world.level.block.state.BlockState"
    private const val CHUNK_MAP = "net.minecraft.server.level.ChunkMap"
    private const val CHUNK_HOLDER = "net.minecraft.server.level.ChunkHolder"
    private const val MIXIN = "org.spongepowered.asm.mixin.Mixin"
    private const val SHADOW = "org.spongepowered.asm.mixin.Shadow"
    private const val INVOKER = "org.spongepowered.asm.mixin.gen.Invoker"
    private const val ACCESSOR = "org.spongepowered.asm.mixin.gen.Accessor"
    private const val TAG_KEY = "net.minecraft.tags.TagKey"
    private const val WORLD_GETTER = "net.minecraft.world.level.BlockAndTintGetter"
    private const val LIGHT_GETTER = "net.minecraft.world.level.BlockAndLightGetter"
    private const val LEVEL = "net.minecraft.world.level.Level"
    private const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
    private const val BLOCK_POS = "net.minecraft.core.BlockPos"
    private const val BLOCK_STATE_SIMPLE_FQN = "net.minecraft.world.level.block.state.BlockState"
    private const val WATER_EVAPORATES = "net.minecraft.world.attribute.EnvironmentAttributes.WATER_EVAPORATES"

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
        I_ENTITY_EXTENSION,
        BLOCK_STATE_BASE,
        BLOCK_STATE,
        CHUNK_MAP,
        MIXIN,
        "net.minecraft.world.level.FoliageColor",
        "getDefaultColor",
        "getEvergreenColor",
        "getBirchColor",
        "getMangroveColor",
        LIQUID_BLOCK_CONTAINER,
        "canPlaceLiquid",
        "addParticle",
        CAULDRON_INTERACTION,
        "DYED_ITEM",
        BANNER_PATTERN_ITEM,
        "customServerAiStep",
        "pickUpItem",
        "wantsToPickUp",
        "setRemainingPersistentAngerTime",
        "setPersistentAngerTarget",
        "getBurnTime",
        "net.minecraft.util.valueproviders.IntProvider",
        "net.minecraft.world.entity.projectile.Snowball",
        "isInvulnerableTo",
        "shouldDropLoot",
        "causeFallDamage",
        "getOcclusionShape",
        "getLightBlock",
        "getEnchantPowerBonus",
        "onDestroyedByPlayer",
        "clientLevel",
        "setColor",
        "guiOverlay",
        "isEnderMask",
        "getEnchantmentValue",
        "shouldDisplayFluidOverlay",
        "AddReloadListenerEvent",
        "RegisterClientReloadListenersEvent",
        "registerReloadListener",
        "addListener",
        "BubbleColumnBlock",
        "updateColumn"
    )

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver, componentReloads: Neo2612ComponentReloads): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        reloadListeners(project, unit, types, actions, componentReloads)
        chatEvents(unit, types, actions)
        clientTooltipComponents(unit, actions)
        fluidTypes(unit, actions)
        flowingFluids(unit, actions)
        bucketUsers(unit, actions)
        ultraWarm(unit, types, actions)
        entityHooks(unit, types, actions)
        entityInputs(unit, types, actions)
        stateOffsets(unit, types, actions)
        entityMixinHooks(unit, types, actions)
        chunkMapInvokers(unit, types, actions)
        foliageColors(unit, types, actions)
        addParticleCalls(unit, types, actions)
        cauldronInteractions(unit, types, actions)
        bannerPatternItems(unit, actions)
        entityAndBlockOverrideSignatures(unit, types, actions)
        clientParticleAndLevelContracts(unit, types, actions)
        return actions
    }

    /** Restore the default projectile stack and bind calls which formerly
     * obtained their context implicitly from the executing entity. */
    private fun entityInputs(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.type.nameAsString != "Snowball" || creation.arguments.size !in setOf(2, 4)) continue
            val constructor = runCatching { creation.resolve() }.getOrNull() ?: continue
            if (constructor.declaringType().qualifiedName != "net.minecraft.world.entity.projectile.Snowball") continue
            val signature = (0 until constructor.numberOfParams).map { constructor.getParam(it).type.describe() }
            if (signature == listOf(LEVEL, LIVING_ENTITY) || signature == listOf(LEVEL, "double", "double", "double")) {
                actions += creation to {
                    creation.addArgument(StaticJavaParser.parseExpression<Expression>(
                        "new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SNOWBALL)"))
                }
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "updateColumn" && call.arguments.size in setOf(3, 4)) {
                val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
                if (method != null && method.isStatic &&
                    method.declaringType().qualifiedName == "net.minecraft.world.level.block.BubbleColumnBlock"
                ) {
                    val p0 = runCatching { method.getParam(0).type.erasure().describe() }.getOrNull()
                    if (p0 == "net.minecraft.world.level.LevelAccessor") {
                        actions += call to {
                            call.arguments.addFirst(
                                StaticJavaParser.parseExpression("net.minecraft.world.level.block.Blocks.BUBBLE_COLUMN")
                            )
                        }
                    }
                }
            }
            val receiver = call.scope.orElse(null) ?: continue
            when (call.nameAsString) {
                "setRemainingPersistentAngerTime", "setPersistentAngerTarget" -> {
                    if (call.arguments.size != 1 || receiver !is NameExpr ||
                        runCatching { Neo2612Resolution.type(receiver, types).describe() }.getOrNull() != "net.minecraft.world.entity.NeutralMob") continue
                    val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (method.declaringType().qualifiedName != "net.minecraft.world.entity.NeutralMob") continue
                    val arg = call.getArgument(0)
                    if (call.nameAsString == "setRemainingPersistentAngerTime" && method.getParam(0).type.describe() == "int" &&
                        arg.isIntegerLiteralExpr && arg.asIntegerLiteralExpr().value == "0") {
                        // Clearing anger uses the target's no-deadline sentinel, not tick zero.
                        actions += call to {
                            call.setName("setPersistentAngerEndTime")
                            call.setArgument(0, StaticJavaParser.parseExpression("-1L"))
                        }
                    } else if (call.nameAsString == "setPersistentAngerTarget" && arg is MethodCallExpr &&
                        arg.nameAsString == "getUUID" && arg.arguments.isEmpty() && method.getParam(0).type.describe() == "java.util.UUID" &&
                        runCatching { Neo2612Resolution.method(arg, types).declaringType().qualifiedName }.getOrNull() == ENTITY) {
                        actions += call to {
                            val factory = StaticJavaParser.parseExpression<Expression>("net.minecraft.world.entity.EntityReference")
                            call.setArgument(0, MethodCallExpr(factory, "of").addArgument(call.getArgument(0).clone()))
                        }
                    }
                }
                "getBurnTime" -> {
                    if (call.arguments.size != 1 || receiver !is NameExpr || call.getArgument(0).isNullLiteralExpr) continue
                    val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    if (method.declaringType().qualifiedName !in setOf(ITEM_STACK, "net.neoforged.neoforge.common.extensions.IItemStackExtension") ||
                        method.getParam(0).type.erasure().describe() != "net.minecraft.world.item.crafting.RecipeType") continue
                    val body = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                    val local = body.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == receiver.nameAsString } ?: continue
                    val hand = local.initializer.orElse(null) as? MethodCallExpr ?: continue
                    if (hand.nameAsString != "getItemInHand" || hand.arguments.size != 1 ||
                        runCatching { Neo2612Resolution.method(hand, types).declaringType().qualifiedName }.getOrNull() != LIVING_ENTITY) continue
                    val player = hand.scope.orElse(null) as? NameExpr ?: continue
                    val parameter = body.parameters.singleOrNull { it.nameAsString == player.nameAsString } ?: continue
                    if (describe(parameter.type) != "net.minecraft.world.entity.player.Player") continue
                    val start = call.begin.orElse(null) ?: continue
                    if (body.findAll(AssignExpr::class.java).any { assignment ->
                        assignment.begin.map { it.isBefore(start) }.orElse(true) &&
                            (assignment.target as? NameExpr)?.nameAsString in setOf(player.nameAsString, receiver.nameAsString)
                    }) continue
                    actions += call to {
                        call.addArgument(MethodCallExpr(MethodCallExpr(player.clone(), "level"), "fuelValues"))
                    }
                }
                "getType" -> {
                    if (call.arguments.isNotEmpty() ||
                        runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() !=
                        "net.minecraft.util.valueproviders.IntProvider") continue
                    // The target dispatch registry is keyed by MapCodec. Only
                    // comparisons and hashing of the registry identity use it.
                    val use = call.parentNode.orElse(null)
                    val identity = use is com.github.javaparser.ast.expr.BinaryExpr &&
                        use.operator.name in setOf("EQUALS", "NOT_EQUALS") && listOf(use.left, use.right).all { operand ->
                            operand is MethodCallExpr && operand.nameAsString == "getType" && operand.arguments.isEmpty() &&
                                runCatching { Neo2612Resolution.method(operand, types).declaringType().qualifiedName }.getOrNull() ==
                                "net.minecraft.util.valueproviders.IntProvider"
                        }
                    val hash = use is MethodCallExpr && use.nameAsString == "hash" &&
                        runCatching { Neo2612Resolution.method(use, types).declaringType().qualifiedName }.getOrNull() == "java.util.Objects"
                    if (identity || hash) actions += call to { call.setName("codec") }
                }
            }
        }
    }

    private fun clientParticleAndLevelContracts(
        unit: CompilationUnit,
        types: TypeSolver,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (access.nameAsString != "clientLevel") continue
            val resolved = runCatching { access.resolve() }.getOrNull() ?: continue
            if (!resolved.isField || resolved.asField().declaringType().qualifiedName !in setOf(
                    "net.minecraft.client.player.LocalPlayer",
                    "net.minecraft.client.player.AbstractClientPlayer"
                )) continue
            actions += access to {
                val scope = access.scope.clone()
                access.replace(
                    CastExpr(
                        StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.multiplayer.ClientLevel"),
                        MethodCallExpr(scope, "level")
                    )
                )
            }
        }
        val removedRenderTypeUses = mutableListOf<MethodCallExpr>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            when (call.nameAsString) {
                "setColor" -> {
                    if (call.arguments.size != 3 || call.scope.isEmpty) continue
                    val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: continue
                    val scope = call.scope.get()
                    if (scope !is NameExpr && scope !is FieldAccessExpr) continue
                    val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() ?: continue
                    if (owner != "net.minecraft.client.particle.Particle") continue
                    val scopeRef = runCatching { Neo2612Resolution.type(scope, types).asReferenceType() }.getOrNull()
                    if (scopeRef != null) {
                        val isSingleQuad = scopeRef.qualifiedName == "net.minecraft.client.particle.SingleQuadParticle" ||
                            scopeRef.allAncestors.any { it.qualifiedName == "net.minecraft.client.particle.SingleQuadParticle" }
                        val directLegacySubclass = (scopeRef.typeDeclaration.orElse(null)?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration)
                            ?.extendedTypes?.any { ext ->
                                runCatching { ext.resolve().asReferenceType().qualifiedName == "net.minecraft.client.particle.Particle" }.getOrDefault(false)
                            } == true
                        if (isSingleQuad || directLegacySubclass) continue
                    }
                    val varName = uniqueName(usedNames(stmt), "modporterQuad")
                    actions += stmt to {
                        val jp = com.github.javaparser.JavaParser(
                            com.github.javaparser.ParserConfiguration().setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)
                        )
                        val checkExpr = if (scopeRef == null || scopeRef.qualifiedName == "net.minecraft.client.particle.Particle") {
                            scope.clone().toString()
                        } else {
                            "((net.minecraft.client.particle.Particle) ${scope.clone()})"
                        }
                        val ifStmt = jp.parseStatement("if ($checkExpr instanceof net.minecraft.client.particle.SingleQuadParticle $varName) ;").result.orElseThrow().asIfStmt()
                        val bodyCall = MethodCallExpr(NameExpr(varName), "setColor", com.github.javaparser.ast.NodeList(call.arguments.map { it.clone() }))
                        ifStmt.setThenStmt(ExpressionStmt(bodyCall))
                        stmt.replace(ifStmt)
                    }
                }
                "fill" -> {
                    if (call.arguments.size != 6) continue
                    val arg0 = call.getArgument(0) as? MethodCallExpr ?: continue
                    if (arg0.nameAsString != "guiOverlay" || arg0.arguments.isNotEmpty()) continue
                    val guiOwner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() ?: continue
                    if (guiOwner != GUI_GRAPHICS && guiOwner != GUI_GRAPHICS_EXTRACTOR) continue
                    val rtOwner = runCatching { Neo2612Resolution.method(arg0, types).declaringType().qualifiedName }.getOrNull()
                    if (rtOwner != null && rtOwner != "net.minecraft.client.renderer.RenderType") continue
                    removedRenderTypeUses += arg0
                    actions += call to {
                        call.getArgument(0).remove()
                        if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "RenderType" } &&
                            unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "RenderType" }
                        ) {
                            unit.imports.removeIf { !it.isStatic && it.nameAsString == "net.minecraft.client.renderer.RenderType" }
                        }
                    }
                }
            }
        }
    }

    private data class ReloadSpec(val source: String, val target: String, val callName: String)

    private val RELOAD_SPECS = listOf(
        ReloadSpec(ADD_SERVER_RELOAD_SOURCE, ADD_SERVER_RELOAD_TARGET, "addListener"),
        ReloadSpec(ADD_CLIENT_RELOAD_SOURCE, ADD_CLIENT_RELOAD_TARGET, "registerReloadListener")
    )

    private fun reloadListeners(project: Path, unit: CompilationUnit, types: TypeSolver,
                                actions: MutableList<Pair<Node, () -> Unit>>, componentReloads: Neo2612ComponentReloads) {
        val modId = Neo2612ModMetadata.supportOwner(project) ?: "modporter"
        val replacedEventTypes = mutableSetOf<String>()
        val extraEventTypeEdits = mutableListOf<Pair<ClassOrInterfaceType, (ClassOrInterfaceType) -> com.github.javaparser.ast.type.Type>>()
        val methodOwnedParams = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Parameter, Boolean>())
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
                if (spec.source == ADD_SERVER_RELOAD_SOURCE && calls.size == 1 && orderedTopLevel.size == 1 &&
                    componentReloads.match(call.getArgument(0), parameter.nameAsString, types)) {
                    val helper = componentReloads.register(project, modId)
                    actions += call to {
                        call.setScope(StaticJavaParser.parseExpression(helper))
                        call.setName("register")
                        call.arguments.addFirst(StaticJavaParser.parseExpression(idExpr(slug)))
                        call.arguments.addFirst(NameExpr(parameter.nameAsString))
                    }
                    return@forEach
                }
                val lambda = call.getArgument(0) as? com.github.javaparser.ast.expr.LambdaExpr
                actions += call to {
                    if (lambda != null && lambda.parameters.size == 6) {
                        val barrierName = lambda.getParameter(0).nameAsString
                        val rmName = lambda.getParameter(1).nameAsString
                        val bgExecName = lambda.getParameter(4).nameAsString
                        val gameExecName = lambda.getParameter(5).nameAsString
                        val used = lambda.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() +
                            lambda.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).map { it.nameAsString }
                        var sharedName = "modporterSharedState"
                        var suffix = 2
                        while (sharedName in used) sharedName = "modporterSharedState${suffix++}"
                        lambda.setParameters(
                            com.github.javaparser.ast.NodeList(
                                Parameter(com.github.javaparser.ast.type.UnknownType(), sharedName),
                                Parameter(com.github.javaparser.ast.type.UnknownType(), bgExecName),
                                Parameter(com.github.javaparser.ast.type.UnknownType(), barrierName),
                                Parameter(com.github.javaparser.ast.type.UnknownType(), gameExecName)
                            )
                        )
                        lambda.setEnclosingParameters(true)
                        if (lambda.body !is BlockStmt) {
                            val expr = (lambda.body as? ExpressionStmt)?.expression?.clone()
                                ?: StaticJavaParser.parseExpression(lambda.body.toString())
                            lambda.setBody(BlockStmt(com.github.javaparser.ast.NodeList(com.github.javaparser.ast.stmt.ReturnStmt(expr))))
                        }
                        val block = lambda.body as BlockStmt
                        for (w in block.findAll(MethodCallExpr::class.java)) {
                            if (w.nameAsString == "wait" && w.arguments.size == 1 && w.getArgument(0).isNullLiteralExpr &&
                                (w.scope.orElse(null) as? NameExpr)?.nameAsString == barrierName) {
                                w.setTypeArguments(com.github.javaparser.ast.NodeList(StaticJavaParser.parseType("Void")))
                            }
                        }
                        if (block.findAll(NameExpr::class.java).any { it.nameAsString == rmName }) {
                            block.statements.addFirst(
                                StaticJavaParser.parseStatement("final net.minecraft.server.packs.resources.ResourceManager $rmName = $sharedName.resourceManager();")
                            )
                        }
                    }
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
            methodOwnedParams += parameter
        }
        // Also adapt 1-arg addListener/registerReloadListener calls on field or record-component reload event holders (wrapper classes).
        val handledReloadCalls = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MethodCallExpr, Boolean>())
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.parameters.size == 1 && method.getParameter(0) in methodOwnedParams) {
                method.findAll(MethodCallExpr::class.java).forEach { handledReloadCalls += it }
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call in handledReloadCalls || call.arguments.size != 1) continue
            val spec = RELOAD_SPECS.singleOrNull { it.callName == call.nameAsString } ?: continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != spec.source) continue
            replacedEventTypes += spec.source
            val arg = call.getArgument(0)
            val idExpr = if (arg is NameExpr) {
                "net.minecraft.resources.Identifier.fromNamespaceAndPath(\"$modId\", \"listener_\" + java.lang.Integer.toHexString(java.lang.System.identityHashCode(${arg.nameAsString})))"
            } else {
                val slug = listenerSlug(arg, 1)
                "net.minecraft.resources.Identifier.fromNamespaceAndPath(\"$modId\", \"$slug\")"
            }
            actions += call to {
                call.setName("addListener")
                call.arguments.addFirst(StaticJavaParser.parseExpression(idExpr))
            }
        }
        // Rewrite remaining references (e.g. Consumer<AddReloadListenerEvent> casts, wrapper fields, or record components).
        for (cit in unit.findAll(ClassOrInterfaceType::class.java)) {
            val parentParam = cit.parentNode.orElse(null) as? Parameter
            if (parentParam != null && parentParam in methodOwnedParams) continue
            val fqn = runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            val spec = RELOAD_SPECS.singleOrNull { it.source == fqn } ?: continue
            replacedEventTypes += spec.source
            extraEventTypeEdits += cit to { _ -> StaticJavaParser.parseClassOrInterfaceType(spec.target.substringAfterLast('.')) }
        }
        if (extraEventTypeEdits.isNotEmpty()) {
            actions += Neo2612SafeTypeRewriter.planTypeReplacements(unit, extraEventTypeEdits)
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

    private fun runCommandTypeQualifier(qualifier: Expression, types: TypeSolver): Boolean {
        // Through a value, a static enum access still evaluates the receiver. Only a proven
        // type qualifier can be removed without losing evaluation or exception behavior.
        if (qualifier !is NameExpr && qualifier !is FieldAccessExpr) return false
        val first = generateSequence(qualifier) { (it as? FieldAccessExpr)?.scope }.last() as? NameExpr ?: return false
        return runCatching {
            val context = JavaParserFactory.getContext(qualifier, types)
            if (context.solveSymbol(first.nameAsString).isSolved) return@runCatching false
            val resolved = context.solveType(qualifier.toString())
            resolved.isSolved && resolved.correspondingDeclaration.qualifiedName == "$CLICK_EVENT.Action"
        }.getOrDefault(false)
    }

    private fun chatEvents(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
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
                HOVER_EVENT to "SHOW_ITEM" -> "$HOVER_EVENT.ShowItem"
                else -> continue
            }
            val payload = creation.getArgument(1)
            if (recordName == "$CLICK_EVENT.RunCommand") {
                if (!runCommandTypeQualifier(action.scope, types) || !decl.isEnumConstant ||
                    creation.scope.isPresent || creation.typeArguments.isPresent || creation.type.typeArguments.isPresent ||
                    creation.comment.isPresent || creation.tokenRange.orElse(null)?.any { it.category.isComment } != false) continue
                val ctor = runCatching { creation.resolve() }.getOrNull() ?: continue
                if (ctor.declaringType().qualifiedName != CLICK_EVENT || ctor.numberOfParams != 2 ||
                    ctor.getParam(0).type.describe() != "$CLICK_EVENT.Action" ||
                    ctor.getParam(1).type.describe() != "java.lang.String") continue
                val context = JavaParserFactory.getContext(creation, types)
                if (context.solveSymbol("net").isSolved || context.solveType("net").isSolved) continue
                actions += creation to {
                    check(creation.arguments.size == 2 && creation.getArgument(0) === action &&
                        creation.getArgument(1) === payload && creation.findCompilationUnit().orElse(null) === unit) {
                        "The legacy RunCommand constructor changed before migration: $creation"
                    }
                    // Keep the live payload AST so other planned edits can still reach it. Replacing the
                    // entire construction avoids the lexical printer's stale original constructor type.
                    val target = StaticJavaParser.parseExpression<ObjectCreationExpr>("new $recordName(null)")
                    LexicalPreservingPrinter.setup(target)
                    target.setArgument(0, payload)
                    check(creation.replace(target)) { "Cannot replace the legacy RunCommand constructor" }
                }
                continue
            }
            val stackInfo = if (recordName == "$HOVER_EVENT.ShowItem") {
                val info = payload as? ObjectCreationExpr ?: continue
                val infoResolved = runCatching { info.resolve() }.getOrNull() ?: continue
                if (infoResolved.declaringType().qualifiedName != "$HOVER_EVENT.ItemStackInfo" ||
                    infoResolved.numberOfParams != 1 ||
                    runCatching { infoResolved.getParam(0).type.describe() }.getOrNull() != ITEM_STACK
                ) {
                    continue
                }
                info
            } else null
            val payloadType = runCatching { payload.calculateResolvedType().describe() }.getOrNull()
            actions += creation to {
                val cloned = payload.clone()
                val arg = when (recordName) {
                    "$CLICK_EVENT.OpenUrl" -> if (payloadType == "java.net.URI") cloned
                    else MethodCallExpr(StaticJavaParser.parseExpression("java.net.URI"), "create").addArgument(cloned)
                    "$CLICK_EVENT.ChangePage" -> if (payloadType == "int" || payloadType == "java.lang.Integer") cloned
                    else MethodCallExpr(StaticJavaParser.parseExpression("java.lang.Integer"), "parseInt").addArgument(cloned)
                    "$HOVER_EVENT.ShowItem" -> MethodCallExpr(
                        StaticJavaParser.parseExpression("net.minecraft.world.item.ItemStackTemplate"),
                        "fromNonEmptyStack"
                    ).addArgument(requireNotNull(stackInfo).getArgument(0).clone())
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
            for (method in methods.filter { !it.isStatic && it.nameAsString == "renderText" && it.parameters.size == 5 }) {
                val p0 = describe(method.getParameter(0).type)
                val p1 = describe(method.getParameter(1).type)
                val p2 = describe(method.getParameter(2).type)
                val p3 = describe(method.getParameter(3).type)
                val p4 = describe(method.getParameter(4).type)
                if (p0 != "net.minecraft.client.gui.Font" || p1 != "int" || p2 != "int" ||
                    (p3 != "org.joml.Matrix4f" && p3 != "org.joml.Matrix4fc") ||
                    (p4 != "net.minecraft.client.renderer.MultiBufferSource.BufferSource" &&
                        p4 != "net.minecraft.client.renderer.MultiBufferSource")) continue
                val body = method.body.orElse(null) ?: continue
                val fontParam = method.getParameter(0).nameAsString
                val matrixParam = method.getParameter(3).nameAsString
                val bufferParam = method.getParameter(4).nameAsString
                require(!isParamMutated(body, matrixParam) && !isParamMutated(body, bufferParam)) {
                    "ClientTooltipComponent.renderText reassigns matrix or buffer parameter: ${method.declarationAsString}"
                }
                val drawCalls = body.findAll(MethodCallExpr::class.java).filter { call ->
                    call.nameAsString == "drawInBatch" && call.arguments.size == 10 &&
                        (call.scope.orElse(null) as? NameExpr)?.nameAsString == fontParam
                }
                val allowedMatrix = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<NameExpr, Boolean>())
                val allowedBuffer = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<NameExpr, Boolean>())
                for (call in drawCalls) {
                    val mArg = call.getArgument(5) as? NameExpr
                    val bArg = call.getArgument(6) as? NameExpr
                    require(mArg != null && mArg.nameAsString == matrixParam && bArg != null && bArg.nameAsString == bufferParam) {
                        "Font.drawInBatch in renderText must pass the method matrix and buffer parameters: $call"
                    }
                    val displayMode = call.getArgument(7).toString()
                    require(displayMode == "DisplayMode.NORMAL" || displayMode == "Font.DisplayMode.NORMAL" ||
                        displayMode == "net.minecraft.client.gui.Font.DisplayMode.NORMAL") {
                        "Unsupported Font.DisplayMode in ClientTooltipComponent.renderText: $call"
                    }
                    val bg = call.getArgument(8)
                    require(bg is IntegerLiteralExpr && bg.asNumber().toInt() == 0) {
                        "Unsupported backgroundColor in ClientTooltipComponent.renderText: $call"
                    }
                    require(call.parentNode.orElse(null) is ExpressionStmt) {
                        "Font.drawInBatch return value is consumed in ClientTooltipComponent.renderText: $call"
                    }
                    allowedMatrix += mArg
                    allowedBuffer += bArg
                }
                for (use in body.findAll(NameExpr::class.java)) {
                    if (use.nameAsString == matrixParam) {
                        require(allowedMatrix.any { it === use }) {
                            "ClientTooltipComponent.renderText uses matrix parameter outside Font.drawInBatch: ${use.parentNode.orElse(use)}"
                        }
                    } else if (use.nameAsString == bufferParam) {
                        require(allowedBuffer.any { it === use }) {
                            "ClientTooltipComponent.renderText uses buffer parameter outside Font.drawInBatch: ${use.parentNode.orElse(use)}"
                        }
                    }
                }
                val used = usedNames(method).toMutableSet()
                val guiName = uniqueName(used, "guiGraphics").also { used += it }
                val colorSpecs = drawCalls.map { call ->
                    val xExpr = call.getArgument(1)
                    val xInt: Expression = if (runCatching { xExpr.calculateResolvedType().describe() }.getOrNull() == "int") {
                        xExpr.clone()
                    } else {
                        StaticJavaParser.parseExpression<Expression>("(int) (${xExpr})")
                    }
                    val yExpr = call.getArgument(2)
                    val yInt: Expression = if (runCatching { yExpr.calculateResolvedType().describe() }.getOrNull() == "int") {
                        yExpr.clone()
                    } else {
                        StaticJavaParser.parseExpression<Expression>("(int) (${yExpr})")
                    }
                    val colorExpr = call.getArgument(3)
                    val simpleColor = colorExpr is IntegerLiteralExpr || colorExpr is NameExpr ||
                        (colorExpr is UnaryExpr && colorExpr.expression is IntegerLiteralExpr) ||
                        (colorExpr is FieldAccessExpr && (colorExpr.scope is NameExpr || colorExpr.scope is ThisExpr))
                    val colorLocal = if (simpleColor) null else uniqueName(used, "modporterColor").also { used += it }
                    Triple(xInt, yInt, colorLocal)
                }
                val canShortGui = unit.types.none { it.nameAsString == "GuiGraphicsExtractor" } &&
                    unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString != GUI_GRAPHICS_EXTRACTOR &&
                        it.nameAsString.substringAfterLast('.') == "GuiGraphicsExtractor" }
                actions += method to {
                    if (canShortGui) unit.addImport(GUI_GRAPHICS_EXTRACTOR)
                    method.setName("extractText")
                    val guiType = StaticJavaParser.parseClassOrInterfaceType(if (canShortGui) "GuiGraphicsExtractor" else GUI_GRAPHICS_EXTRACTOR)
                    method.parameters.removeAt(4)
                    method.parameters.removeAt(3)
                    method.parameters.add(0, Parameter(guiType, guiName))
                    for ((index, call) in drawCalls.withIndex()) {
                        val (xInt, yInt, colorLocal) = colorSpecs[index]
                        val stmt = call.parentNode.orElseThrow() as ExpressionStmt
                        val colorExpr = call.getArgument(3)
                        val colorSource = colorLocal ?: colorExpr.toString().let {
                            if (colorExpr is IntegerLiteralExpr || colorExpr is NameExpr ||
                                (colorExpr is UnaryExpr && colorExpr.expression is IntegerLiteralExpr)) it else "($it)"
                        }
                        val opaqueColor = StaticJavaParser.parseExpression<Expression>(
                            "(($colorSource & 0xFC000000) == 0 ? ($colorSource | 0xFF000000) : $colorSource)"
                        )
                        val replacement = MethodCallExpr(NameExpr(guiName), "text")
                            .addArgument(call.scope.orElseThrow().clone())
                            .addArgument(call.getArgument(0).clone())
                            .addArgument(xInt)
                            .addArgument(yInt)
                            .addArgument(opaqueColor)
                            .addArgument(call.getArgument(4).clone())
                        if (colorLocal == null) {
                            call.replace(replacement)
                        } else {
                            val colorDecl = StaticJavaParser.parseStatement("final int $colorLocal = $colorExpr;")
                            val callStmt = ExpressionStmt(replacement)
                            val block = stmt.parentNode.orElse(null) as? BlockStmt
                            if (block != null) {
                                val pos = block.statements.indexOf(stmt)
                                block.statements.add(pos, colorDecl)
                                stmt.replace(callStmt)
                            } else {
                                stmt.replace(BlockStmt(com.github.javaparser.ast.NodeList(colorDecl, callStmt)))
                            }
                        }
                    }
                    removeUnusedUiImport(unit, "org.joml.Matrix4f", "Matrix4f")
                    removeUnusedUiImport(unit, "net.minecraft.client.renderer.MultiBufferSource", "MultiBufferSource")
                }
            }
        }
    }

    private fun isParamMutated(root: Node, name: String): Boolean =
        root.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == name } ||
            root.findAll(UnaryExpr::class.java).any {
                (it.operator == UnaryExpr.Operator.PREFIX_INCREMENT || it.operator == UnaryExpr.Operator.PREFIX_DECREMENT ||
                    it.operator == UnaryExpr.Operator.POSTFIX_INCREMENT || it.operator == UnaryExpr.Operator.POSTFIX_DECREMENT) &&
                    (it.expression as? NameExpr)?.nameAsString == name
            }

    private fun removeUnusedUiImport(unit: CompilationUnit, qualified: String, simple: String) {
        val imp = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == qualified } ?: return
        val used = unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple || it.asString() == qualified } ||
            unit.findAll(NameExpr::class.java).any { it.nameAsString == simple }
        if (!used) imp.remove()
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
            val decl = runCatching { type.resolve() }.getOrNull() ?: continue
            val isPickup = implementsOrExtends(decl, BUCKET_PICKUP)
            val isBucket = implementsOrExtends(decl, BUCKET_ITEM)
            val isLiquidContainer = implementsOrExtends(decl, LIQUID_BLOCK_CONTAINER)
            if (!isPickup && !isBucket && !isLiquidContainer) continue
            for (method in type.methods.filter { !it.isStatic }) {
                val match = when (method.nameAsString) {
                    "pickupBlock" -> isPickup && method.parameters.size == 4
                    "emptyContents" -> !type.isInterface && isBucket && method.parameters.size in 4..5
                    "playEmptySound" -> !type.isInterface && isBucket && method.parameters.size == 3
                    "canPlaceLiquid" -> isLiquidContainer && method.parameters.size == 5 && !method.body.isPresent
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

    private fun ultraWarm(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "ultraWarm" || call.arguments.isNotEmpty()) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != DIMENSION_TYPE) continue
            val dimCall = call.scope.orElse(null) as? MethodCallExpr ?: continue
            if (dimCall.nameAsString != "dimensionType" || dimCall.arguments.isNotEmpty()) continue
            val levelExpr = dimCall.scope.orElse(null) ?: continue
            val posExpr = call.findAncestor(MethodDeclaration::class.java).orElse(null)?.let {
                inferBlockPosForLevel(it, call, levelExpr)
            } ?: enclosingPosExpression(call, entityFallback = null) ?: "$BLOCK_POS.ZERO"
            actions += call to {
                val envCall = MethodCallExpr(levelExpr.clone(), "environmentAttributes")
                val replacement = MethodCallExpr(envCall, "getValue")
                    .addArgument(StaticJavaParser.parseExpression(WATER_EVAPORATES))
                    .addArgument(StaticJavaParser.parseExpression(posExpr))
                check(call.replace(replacement)) { "DimensionType#ultraWarm lost its AST parent: $call" }
            }
        }
    }

    private fun inferBlockPosForLevel(method: MethodDeclaration, call: MethodCallExpr, level: Expression): String? {
        val body = method.body.orElse(null) ?: return null
        val enclosingClass = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
        val inScope = mutableSetOf<String>()
        method.parameters.forEach { p ->
            if (describe(p.type) == BLOCK_POS) inScope += p.nameAsString
        }
        enclosingClass?.fields?.forEach { f ->
            f.variables.forEach { v ->
                if (describe(v.type) == BLOCK_POS) inScope += v.nameAsString
            }
        }
        val callPos = call.begin.orElse(null)
        body.findAll(VariableDeclarator::class.java).forEach { v ->
            val vPos = v.begin.orElse(null)
            if (callPos != null && vPos != null && (vPos.line < callPos.line || (vPos.line == callPos.line && vPos.column < callPos.column)) &&
                describe(v.type) == BLOCK_POS) {
                var block: Node? = v.findAncestor(BlockStmt::class.java).orElse(null)
                while (block != null && block !== body) {
                    if (block.isAncestorOf(call)) break
                    block = block.parentNode.orElse(null)
                }
                if (block != null && block.isAncestorOf(call)) inScope += v.nameAsString
            }
        }
        val levelText = level.toString()
        val levelMethods = setOf("getBlockState", "getFluidState", "getBlockEntity", "isLoaded", "setBlock")
        val usedPositions = body.findAll(MethodCallExpr::class.java).mapNotNull { m ->
            if (m.nameAsString in levelMethods && m.scope.orElse(null)?.toString() == levelText && m.arguments.isNotEmpty()) {
                val arg = m.getArgument(0) as? NameExpr
                arg?.nameAsString?.takeIf { it in inScope }
            } else null
        }.distinct()
        return usedPositions.singleOrNull() ?: inScope.singleOrNull()
    }

    private fun entityHooks(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val passedToCanDrown = (call.parentNode.orElse(null) as? MethodCallExpr)?.let { p ->
                p.nameAsString == "canDrownInFluidType" && p.arguments.any { it === call }
            } == true
            if (!passedToCanDrown && call.nameAsString == "getEyeInFluidType" && call.arguments.isEmpty()) {
                val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                if (owner == ENTITY || owner == I_ENTITY_EXTENSION) {
                    actions += call to { call.setName("getFirstEyeInFluidType") }
                    continue
                }
            }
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
        for (field in unit.findAll(FieldAccessExpr::class.java)) {
            if (field.nameAsString != "fallDistance") continue
            val resolved = runCatching { Neo2612Resolution.field(field, types) }.getOrNull() ?: continue
            if (!resolved.isField || resolved.asField().declaringType().qualifiedName != ENTITY) continue
            val parent = field.parentNode.orElse(null)
            if (parent is CastExpr && parent.typeAsString == "float") continue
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

    /** Replaces default `IEntityExtension` `@Shadow` methods on `@Mixin(Entity.class)` and disambiguates `isEyeInFluid(TagKey)`. */
    private fun entityMixinHooks(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        var removedShadow = false
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val targetDecls = mixinTargets(type, types)
            if (targetDecls.none { decl -> decl.qualifiedName == ENTITY || runCatching { decl.allAncestors.any { it.qualifiedName == ENTITY } }.getOrDefault(false) }) continue
            val shadowTargets = mutableMapOf<String, String>()
            for (method in type.methods) {
                if (method.isAbstract && method.parameters.isEmpty() && method.isAnnotationPresent("Shadow")) {
                    val target = when (method.nameAsString) {
                        "getMaxHeightFluidType" -> "getMaxHeightFluidType"
                        "getEyeInFluidType" -> "getFirstEyeInFluidType"
                        else -> null
                    }
                    if (target != null) {
                        shadowTargets[method.nameAsString] = target
                        removedShadow = true
                        actions += method to { check(method.remove()) { "Failed to remove extension @Shadow: ${method.nameAsString}" } }
                    }
                }
                val inject = method.getAnnotationByName("Inject").orElse(null) ?: continue
                val methodExpr = annotationMember(inject, "method") ?: continue
                val firstParamType = method.parameters.firstOrNull()?.let { describe(it.type)?.substringBefore('<') }
                if (firstParamType == TAG_KEY) {
                    for (lit in methodExpr.findAll(StringLiteralExpr::class.java)) {
                        if (lit.asString() == "isEyeInFluid") {
                            actions += lit to { lit.setString("isEyeInFluid(Lnet/minecraft/tags/TagKey;)Z") }
                        }
                    }
                }
            }
            if (shadowTargets.isNotEmpty()) {
                for (method in type.methods) {
                    if (method.isAnnotationPresent("Shadow")) continue
                    for (call in method.findAll(MethodCallExpr::class.java)) {
                        val target = shadowTargets[call.nameAsString] ?: continue
                        if (call.arguments.isNotEmpty()) continue
                        val scope = call.scope.orElse(null)
                        if (scope != null && scope !is ThisExpr) continue
                        actions += call to {
                            val replacement = StaticJavaParser.parseExpression<Expression>("(($ENTITY) (Object) this).$target()")
                            check(call.replace(replacement)) { "Entity extension @Shadow call lost its parent: $call" }
                        }
                    }
                }
            }
        }
        if (removedShadow) actions += unit to {
            if (unit.findAll(com.github.javaparser.ast.expr.AnnotationExpr::class.java).none { it.nameAsString == "Shadow" }) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == SHADOW }.forEach { it.remove() }
            }
        }
    }

    /** Rewrites `@Mixin(ChunkMap.class) @Invoker("getChunks")` to `@Accessor("visibleChunkMap")` and adds `.values()` at call sites. */
    private fun chunkMapInvokers(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        var rewroteInvoker = false
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (!type.isInterface) continue
            if (mixinTargets(type, types).none { it.qualifiedName == CHUNK_MAP }) continue
            for (method in type.methods) {
                if (method.parameters.isNotEmpty() || !isChunkMapGetChunksInvoker(method)) continue
                val invoker = method.getAnnotationByName("Invoker").orElseThrow()
                rewroteInvoker = true
                actions += method to {
                    check(invoker.replace(SingleMemberAnnotationExpr(Name("Accessor"), StringLiteralExpr("visibleChunkMap")))) {
                        "Failed to replace @Invoker(\"getChunks\") with @Accessor"
                    }
                    method.setType("it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<$CHUNK_HOLDER>")
                    if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == ACCESSOR }) {
                        unit.addImport(ACCESSOR)
                    }
                }
            }
        }
        if (rewroteInvoker) actions += unit to {
            if (unit.findAll(com.github.javaparser.ast.expr.AnnotationExpr::class.java).none { it.nameAsString == "Invoker" }) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == INVOKER }.forEach { it.remove() }
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.arguments.isNotEmpty()) continue
            val parent = call.parentNode.orElse(null)
            if (parent is MethodCallExpr && parent.nameAsString == "values" && parent.scope.orElse(null) === call) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val astMethod = runCatching { resolved.toAst().orElse(null) }.getOrNull() as? MethodDeclaration ?: continue
            val enclosing = astMethod.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            if (!enclosing.isInterface || mixinTargets(enclosing, types).none { it.qualifiedName == CHUNK_MAP }) continue
            if (!isChunkMapGetChunksInvokerOrAccessor(astMethod)) continue
            actions += call to {
                val valuesCall = MethodCallExpr(call.clone(), "values")
                check(call.replace(valuesCall)) { "ChunkMap getChunks invoker call lost its parent: $call" }
            }
        }
    }

    private fun isChunkMapGetChunksInvoker(method: MethodDeclaration): Boolean {
        val invoker = method.getAnnotationByName("Invoker").orElse(null) ?: return false
        val value = (annotationMember(invoker, "value") as? StringLiteralExpr)?.asString() ?: return false
        return value == "getChunks"
    }

    private fun isChunkMapGetChunksInvokerOrAccessor(method: MethodDeclaration): Boolean {
        if (isChunkMapGetChunksInvoker(method)) return true
        val accessor = method.getAnnotationByName("Accessor").orElse(null) ?: return false
        val value = (annotationMember(accessor, "value") as? StringLiteralExpr)?.asString() ?: return false
        return value == "visibleChunkMap"
    }

    private fun mixinTargets(type: ClassOrInterfaceDeclaration, types: TypeSolver): List<ResolvedReferenceTypeDeclaration> {
        val mixin = type.getAnnotationByName("Mixin").orElse(null) ?: return emptyList()
        return mixin.findAll(ClassExpr::class.java).mapNotNull { expr ->
            runCatching { expr.type.resolve() }.getOrNull()
                ?.takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
        } + mixin.findAll(StringLiteralExpr::class.java).mapNotNull { expr ->
            runCatching { types.solveType(expr.value.replace('$', '.')) }.getOrNull()
        }
    }

    private fun annotationMember(annotation: com.github.javaparser.ast.expr.AnnotationExpr, name: String): Expression? = when (annotation) {
        is SingleMemberAnnotationExpr -> if (name == "value") annotation.memberValue else null
        is NormalAnnotationExpr -> annotation.pairs.firstOrNull { it.nameAsString == name }?.value
        else -> null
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

    private fun foliageColors(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        val getters = mapOf(
            "getDefaultColor" to "FOLIAGE_DEFAULT",
            "getEvergreenColor" to "FOLIAGE_EVERGREEN",
            "getBirchColor" to "FOLIAGE_BIRCH",
            "getMangroveColor" to "FOLIAGE_MANGROVE"
        )
        val owner = "net.minecraft.world.level.FoliageColor"
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val constant = getters[call.nameAsString] ?: continue
            if (call.arguments.isNotEmpty()) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != owner) continue
            val scope = call.scope.orElse(null)
            require(scope == null || scope.toString() in setOf("FoliageColor", owner)) {
                "Static FoliageColor#${call.nameAsString}() call with instance scope needs explicit evaluation order: $call"
            }
            actions += call to {
                val target = if (scope != null) FieldAccessExpr(scope.clone(), constant) else StaticJavaParser.parseExpression("$owner.$constant")
                call.replace(target)
            }
        }
        for (reference in unit.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java)) {
            val constant = getters[reference.identifier] ?: continue
            val resolved = runCatching { reference.resolve() }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != owner) continue
            actions += reference to {
                reference.replace(StaticJavaParser.parseExpression("() -> $owner.$constant"))
            }
        }
    }

    private fun addParticleCalls(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "addParticle" || call.arguments.size != 8) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != LEVEL) continue
            if (runCatching { resolved.getParam(1).type.describe() }.getOrNull() != "boolean") continue
            actions += call to {
                call.arguments.add(2, com.github.javaparser.ast.expr.BooleanLiteralExpr(false))
            }
        }
    }

    private fun cauldronInteractions(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        val dispatchers = setOf("EMPTY", "WATER", "LAVA", "POWDER_SNOW")
        val methodFields = mapOf(
            "DYED_ITEM" to "dyedItemIteration",
            "BANNER" to "bannerInteraction",
            "SHULKER_BOX" to "shulkerBoxInteraction",
            "FILL_WATER" to "fillWaterInteraction",
            "FILL_LAVA" to "fillLavaInteraction",
            "FILL_POWDER_SNOW" to "fillPowderSnowInteraction"
        )
        val staticMethods = mapOf(
            "fillBucket" to "fillBucket",
            "emptyBucket" to "emptyBucket",
            "bootStrap" to "bootStrap",
            "newInteractionMap" to "newDispatcher"
        )
        val skipped = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Node, Boolean>())

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "map" && call.arguments.isEmpty()) {
                val fieldAccess = call.scope.orElse(null) as? FieldAccessExpr ?: continue
                if (fieldAccess.nameAsString !in dispatchers) continue
                val resolved = runCatching { fieldAccess.resolve() }.getOrNull() ?: continue
                if (!resolved.isField || resolved.asField().declaringType().qualifiedName != CAULDRON_INTERACTION) continue
                skipped.add(fieldAccess)
                val replacement = "$CAULDRON_INTERACTIONS.${fieldAccess.nameAsString}"
                actions += call to { call.replace(StaticJavaParser.parseExpression(replacement)) }
                continue
            }
            val renamed = staticMethods[call.nameAsString] ?: continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (!resolved.isStatic || resolved.declaringType().qualifiedName != CAULDRON_INTERACTION) continue
            actions += call to {
                if (renamed != call.nameAsString) call.setName(renamed)
                call.setScope(StaticJavaParser.parseExpression(CAULDRON_INTERACTIONS))
            }
        }

        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (access in skipped) continue
            val parentRef = access.parentNode.orElse(null) as? com.github.javaparser.ast.expr.MethodReferenceExpr
            if (parentRef != null && parentRef.scope === access && parentRef.identifier == "interact") continue
            val name = access.nameAsString
            if (name !in dispatchers && name !in methodFields) continue
            val resolved = runCatching { access.resolve() }.getOrNull() ?: continue
            if (!resolved.isField || resolved.asField().declaringType().qualifiedName != CAULDRON_INTERACTION) continue
            when {
                name in dispatchers -> {
                    actions += access to { access.replace(StaticJavaParser.parseExpression("$CAULDRON_INTERACTIONS.$name")) }
                }
                name in methodFields -> {
                    val targetMethod = methodFields.getValue(name)
                    actions += access to { access.replace(StaticJavaParser.parseExpression("$CAULDRON_INTERACTIONS::$targetMethod")) }
                }
            }
        }
    }

    private fun bannerPatternItems(unit: CompilationUnit, actions: MutableList<Pair<Node, () -> Unit>>) {
        for (imp in unit.imports) {
            if (imp.nameAsString == BANNER_PATTERN_ITEM) {
                actions += imp to { imp.remove() }
            }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.arguments.size != 2 || creation.anonymousClassBody.isPresent) continue
            val fqn = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (fqn != BANNER_PATTERN_ITEM) continue
            val tagArg = creation.getArgument(0)
            val propsArg = creation.getArgument(1)
            val ctxName = uniqueName(usedNames(creation), "modporterCtx")
            actions += creation to {
                val delayedCall = MethodCallExpr(
                    null,
                    "delayedComponent",
                    com.github.javaparser.ast.NodeList(
                        StaticJavaParser.parseExpression("$DATA_COMPONENTS.PROVIDES_BANNER_PATTERNS"),
                        StaticJavaParser.parseExpression("$ctxName -> $ctxName.getOrThrow(${tagArg.clone()})")
                    )
                )
                creation.setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.item.Item"))
                creation.arguments.removeAt(0)
                creation.setArgument(0, delayedCall)
                delayedCall.setScope(EnclosedExpr(propsArg))
            }
        }
    }

    fun ownsGoalWantsToPickUp(call: MethodCallExpr, types: TypeSolver): Boolean {
        if (call.nameAsString != "wantsToPickUp" || call.arguments.size != 1) return false
        val receiver = call.scope.orElse(null) as? NameExpr ?: return false
        val tick = generateSequence(call as Node) { it.parentNode.orElse(null) }
            .filterIsInstance<MethodDeclaration>()
            .firstOrNull { it.nameAsString == "tick" && !it.isStatic && it.parameters.isEmpty() } ?: return false
        val type = tick.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (type.isInterface || type.annotations.any { it.nameAsString == "Mixin" }) return false
        val decl = runCatching { type.resolve() }.getOrNull() ?: return false
        if (!implementsOrExtends(decl, "net.minecraft.world.entity.ai.goal.Goal")) return false
        val field = type.fields.singleOrNull { it.isFinal && !it.isStatic &&
            it.variables.any { variable -> variable.nameAsString == receiver.nameAsString } } ?: return false
        if (field.variables.size != 1 || !runCatching { receiver.resolve().isField }.getOrDefault(false)) return false
        val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return false
        return method.declaringType().qualifiedName == MOB && method.getParam(0).type.describe() == ITEM_STACK
    }

    private fun entityAndBlockOverrideSignatures(
        unit: CompilationUnit,
        types: TypeSolver,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        val isMixin = unit.findAll(ClassOrInterfaceDeclaration::class.java).any { cls ->
            cls.annotations.any { it.nameAsString == "Mixin" }
        }
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val decl = runCatching { type.resolve() }.getOrNull() ?: continue
            if (!type.isInterface && !isMixin && implementsOrExtends(decl, "net.minecraft.world.entity.ai.goal.Goal")) {
                for (tick in type.getMethodsByName("tick").filter { !it.isStatic && it.parameters.isEmpty() }) {
                    for (call in tick.findAll(MethodCallExpr::class.java)) {
                        if (call.nameAsString != "wantsToPickUp" || call.arguments.size != 1) continue
                        val receiver = call.scope.orElse(null) as? NameExpr ?: continue
                        val field = type.fields.singleOrNull { it.isFinal && !it.isStatic &&
                            it.variables.any { variable -> variable.nameAsString == receiver.nameAsString } } ?: continue
                        if (field.variables.size != 1 || !runCatching { receiver.resolve().isField }.getOrDefault(false)) continue
                        val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                        if (method.declaringType().qualifiedName != MOB || method.getParam(0).type.describe() != ITEM_STACK) continue
                        actions += call to {
                            call.arguments.addFirst(MethodCallExpr("getServerLevel").addArgument(receiver.clone()))
                        }
                    }
                }
            }
            planMemberOverrides(decl, type.methods, type.isInterface, isMixin, types, actions)
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val anonBody = creation.anonymousClassBody.orElse(null) ?: continue
            val decl = runCatching { creation.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: continue
            val methods = anonBody.filterIsInstance<MethodDeclaration>()
            if (methods.isEmpty()) continue
            planMemberOverrides(decl, methods, isInterface = false, isMixin = false, types = types, actions = actions)
        }

        // External / non-super 3-arg BlockBehaviour#getOcclusionShape(state, getter, pos) -> getOcclusionShape(state)
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getOcclusionShape" || call.arguments.size != 3) continue
            if (call.scope.orElse(null) is SuperExpr) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val owner = resolved.declaringType()
            val ownerName = owner.qualifiedName
            val isBlockOwner = ownerName == BLOCK_BEHAVIOUR ||
                runCatching { owner.allAncestors.any { it.qualifiedName == BLOCK_BEHAVIOUR } }.getOrDefault(false)
            if (!isBlockOwner) continue
            val getterArg = call.getArgument(1)
            val posArg = call.getArgument(2)
            fun isPure(expr: com.github.javaparser.ast.expr.Expression): Boolean =
                expr is NameExpr || expr is ThisExpr || expr is com.github.javaparser.ast.expr.FieldAccessExpr ||
                    expr is com.github.javaparser.ast.expr.LiteralExpr
            if (!isPure(getterArg) || !isPure(posArg)) continue
            val ownerDecl = runCatching { resolved.toAst().orElse(null) }.getOrNull() as? MethodDeclaration
            if (ownerDecl != null) {
                val p1 = ownerDecl.getParameter(1)
                val p2 = ownerDecl.getParameter(2)
                val ownerBody = ownerDecl.body.orElse(null)
                if (ownerBody != null && (!onlyUsedInSuper(ownerBody, p1, "getOcclusionShape") || !onlyUsedInSuper(ownerBody, p2, "getOcclusionShape"))) {
                    continue
                }
            }
            actions += call to {
                call.getArgument(2).remove()
                call.getArgument(1).remove()
            }
        }

        // External 6-arg Block#onDestroyedByPlayer(state, level, pos, player, willHarvest, fluid)
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "onDestroyedByPlayer" || call.arguments.size != 6) continue
            if (call.scope.orElse(null) is SuperExpr) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val owner = resolved.declaringType().qualifiedName
            if (owner != I_BLOCK_EXTENSION && owner != BLOCK_BEHAVIOUR) continue
            val playerArg = call.getArgument(3)
            if (playerArg !is NameExpr && playerArg !is FieldAccessExpr) continue
            actions += call to {
                call.arguments.add(4, MethodCallExpr(playerArg.clone(), "getMainHandItem"))
            }
        }

        // External calls to removed/renamed IItemExtension/IItemStackExtension/IBlockStateExtension methods:
        // - Item#getEnchantmentValue(ItemStack) -> DataComponents.ENCHANTABLE read
        // - ItemStack#isEnderMask(Player, EnderMan) / Item#isEnderMask(ItemStack, Player, EnderMan) -> isGazeDisguise(...)
        // - BlockState#shouldDisplayFluidOverlay(level, pos, fluid) when level is mapped from BlockAndTintGetter to BlockGetter
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.scope.orElse(null) is SuperExpr) continue
            when (call.nameAsString) {
                "getEnchantmentValue" -> {
                    if (call.arguments.size != 1) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    val owner = resolved.declaringType().qualifiedName
                    if (owner != ITEM && owner != I_ITEM_EXTENSION) continue
                    val stackArg = call.getArgument(0)
                    actions += call to {
                        val s = stackArg.clone()
                        call.replace(StaticJavaParser.parseExpression(
                            "java.util.Optional.ofNullable(($s).get(net.minecraft.core.component.DataComponents.ENCHANTABLE)).map(net.minecraft.world.item.enchantment.Enchantable::value).orElse(0)"
                        ))
                    }
                }
                "isEnderMask" -> {
                    if (call.arguments.size !in 2..3) continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    val owner = resolved.declaringType().qualifiedName
                    if (owner !in setOf(ITEM, I_ITEM_EXTENSION, ITEM_STACK, "net.neoforged.neoforge.common.extensions.IItemStackExtension")) continue
                    actions += call to { call.setName("isGazeDisguise") }
                }
                "shouldDisplayFluidOverlay" -> {
                    val levelIdx = when (call.arguments.size) {
                        3 -> 0
                        4 -> 1
                        else -> continue
                    }
                    val levelArg = call.getArgument(levelIdx) as? NameExpr ?: continue
                    val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                    if (enclosing.nameAsString == "shouldDisplayFluidOverlay") continue
                    val param = enclosing.parameters.singleOrNull { it.nameAsString == levelArg.nameAsString } ?: continue
                    if (describe(param.type) != "net.minecraft.world.level.BlockAndTintGetter") continue
                    val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                    val owner = resolved.declaringType().qualifiedName
                    if (owner !in setOf(BLOCK_STATE, BLOCK_STATE_BASE, BLOCK_BEHAVIOUR, I_BLOCK_EXTENSION, "net.neoforged.neoforge.common.extensions.IBlockStateExtension")) continue
                    actions += call to {
                        val rewritten = call.clone()
                        rewritten.setArgument(levelIdx, StaticJavaParser.parseExpression("((net.minecraft.world.level.BlockAndLightGetter) ${levelArg.nameAsString})"))
                        call.replace(StaticJavaParser.parseExpression(
                            "(${levelArg.nameAsString} instanceof net.minecraft.world.level.BlockAndLightGetter && $rewritten)"
                        ))
                    }
                }
            }
        }
    }

    private fun planMemberOverrides(
        decl: ResolvedReferenceTypeDeclaration,
        methods: List<MethodDeclaration>,
        isInterface: Boolean,
        isMixin: Boolean,
        types: TypeSolver,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        val isEntity = !isInterface && implementsOrExtends(decl, ENTITY)
        val isLiving = !isInterface && implementsOrExtends(decl, LIVING_ENTITY)
        val isMob = !isInterface && implementsOrExtends(decl, MOB)
        val isBlock = implementsOrExtends(decl, BLOCK_BEHAVIOUR) || implementsOrExtends(decl, I_BLOCK_EXTENSION)
        val isItem = implementsOrExtends(decl, ITEM) || implementsOrExtends(decl, I_ITEM_EXTENSION)
        if (!isEntity && !isBlock && !isItem) return

        for (method in methods.filter { !it.isStatic }) {
            if (method.annotations.any { it.nameAsString in setOf("Inject", "Redirect", "ModifyVariable", "ModifyArg", "ModifyArgs", "WrapOperation") }) {
                continue
            }
            val name = method.nameAsString
            val pCount = method.parameters.size
            when {
                !isMixin && isMob && name == "customServerAiStep" && pCount == 0 -> {
                    val levelName = uniqueName(usedNames(method), "modporterLevel")
                    actions += method to {
                        method.addParameter(SERVER_LEVEL, levelName)
                        rewriteSuperCalls(method, "customServerAiStep", 0) { call ->
                            call.addArgument(NameExpr(levelName))
                        }
                    }
                }
                !isMixin && isMob && name == "wantsToPickUp" && pCount == 1 &&
                    describe(method.getParameter(0).type) == ITEM_STACK && method.type.asString() == "boolean" -> {
                    val levelName = uniqueName(usedNames(method), "modporterLevel")
                    actions += method to {
                        method.parameters.addFirst(Parameter(StaticJavaParser.parseType(SERVER_LEVEL), levelName))
                        rewriteSuperCalls(method, "wantsToPickUp", 1) { call ->
                            call.arguments.addFirst(NameExpr(levelName))
                        }
                    }
                }
                !isMixin && isMob && name == "pickUpItem" && pCount == 1 &&
                    describe(method.getParameter(0).type) == "net.minecraft.world.entity.item.ItemEntity" -> {
                    val levelName = uniqueName(usedNames(method), "modporterLevel")
                    val carriers = method.findAll(MethodCallExpr::class.java).filter { call ->
                        call.nameAsString == "pickUpItem" && call.arguments.size == 3 &&
                            call.getArgument(0) is ThisExpr && call.getArgument(1) is ThisExpr &&
                            runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() ==
                            "net.minecraft.world.entity.npc.InventoryCarrier"
                    }
                    actions += method to {
                        method.parameters.addFirst(Parameter(StaticJavaParser.parseType(SERVER_LEVEL), levelName))
                        carriers.forEach { it.arguments.addFirst(NameExpr(levelName)) }
                        rewriteSuperCalls(method, "pickUpItem", 1) { call ->
                            call.arguments.addFirst(NameExpr(levelName))
                        }
                    }
                }
                !isMixin && isLiving && name == "isInvulnerableTo" && pCount == 1 &&
                    describe(method.getParameter(0).type) == "net.minecraft.world.damagesource.DamageSource" -> {
                    val levelName = uniqueName(usedNames(method), "modporterLevel")
                    actions += method to {
                        method.parameters.addFirst(Parameter(StaticJavaParser.parseType(SERVER_LEVEL), levelName))
                        rewriteSuperCalls(method, "isInvulnerableTo", 1) { call ->
                            call.arguments.addFirst(NameExpr(levelName))
                        }
                    }
                }
                !isMixin && isLiving && name == "shouldDropLoot" && pCount == 0 -> {
                    val levelName = uniqueName(usedNames(method), "modporterLevel")
                    actions += method to {
                        method.addParameter(SERVER_LEVEL, levelName)
                        rewriteSuperCalls(method, "shouldDropLoot", 0) { call ->
                            call.addArgument(NameExpr(levelName))
                        }
                    }
                }
                !isMixin && isEntity && name == "causeFallDamage" && pCount == 3 &&
                    method.getParameter(0).typeAsString == "float" &&
                    method.getParameter(1).typeAsString == "float" &&
                    describe(method.getParameter(2).type) == "net.minecraft.world.damagesource.DamageSource" -> {
                    val param = method.getParameter(0)
                    val origName = param.nameAsString
                    val body = method.body.orElse(null)
                    val doubleParam = uniqueName(usedNames(method), "modporterFallDistance")
                    actions += method to {
                        param.setType("double")
                        param.setName(doubleParam)
                        val nonSuperUses = body?.findAll(NameExpr::class.java)?.filter { use ->
                            use.nameAsString == origName && !isDirectSuperArg(use, "causeFallDamage")
                        }.orEmpty()
                        rewriteSuperCalls(method, "causeFallDamage", 3) { call ->
                            val arg0 = call.getArgument(0)
                            if (arg0 is NameExpr && arg0.nameAsString == origName) {
                                call.setArgument(0, NameExpr(doubleParam))
                            }
                        }
                        if (nonSuperUses.isNotEmpty() && body != null) {
                            body.statements.add(0, StaticJavaParser.parseStatement(
                                "final float $origName = (float) $doubleParam;"))
                        }
                    }
                }
                isBlock && name == "getOcclusionShape" && pCount == 3 &&
                    describe(method.getParameter(0).type) == BLOCK_STATE &&
                    describe(method.getParameter(1).type) == BLOCK_GETTER &&
                    describe(method.getParameter(2).type) == BLOCK_POS -> {
                    val p1 = method.getParameter(1)
                    val p2 = method.getParameter(2)
                    val body = method.body.orElse(null)
                    if (body == null || (onlyUsedInSuper(body, p1, "getOcclusionShape") && onlyUsedInSuper(body, p2, "getOcclusionShape"))) {
                        actions += method to {
                            p2.remove()
                            p1.remove()
                            rewriteSuperCalls(method, "getOcclusionShape", 3) { call ->
                                call.getArgument(2).remove()
                                call.getArgument(1).remove()
                            }
                        }
                    } else {
                        actions += method to {
                            method.annotations.removeIf { it.nameAsString.endsWith("Override") }
                        }
                    }
                }
                isBlock && name == "getLightBlock" && pCount == 3 &&
                    describe(method.getParameter(0).type) == BLOCK_STATE &&
                    describe(method.getParameter(1).type) == BLOCK_GETTER &&
                    describe(method.getParameter(2).type) == BLOCK_POS -> {
                    val p1 = method.getParameter(1)
                    val p2 = method.getParameter(2)
                    val body = method.body.orElse(null)
                    if (body == null || (onlyUsedInSuper(body, p1, "getLightBlock") && onlyUsedInSuper(body, p2, "getLightBlock"))) {
                        actions += method to {
                            method.setName("getLightDampening")
                            p2.remove()
                            p1.remove()
                            rewriteSuperCalls(method, "getLightBlock", 3) { call ->
                                call.setName("getLightDampening")
                                call.getArgument(2).remove()
                                call.getArgument(1).remove()
                            }
                        }
                    }
                }
                isBlock && name == "getEnchantPowerBonus" && pCount == 3 &&
                    describe(method.getParameter(0).type) == BLOCK_STATE &&
                    describe(method.getParameter(1).type) == LEVEL_READER &&
                    describe(method.getParameter(2).type) == BLOCK_POS -> {
                    val p1 = method.getParameter(1)
                    val body = method.body.orElse(null)
                    if (body == null || paramFitsBlockGetter(body, p1)) {
                        actions += p1 to { p1.setType(StaticJavaParser.parseType(BLOCK_GETTER)) }
                    } else {
                        val singleRet = body.statements.singleOrNull() as? com.github.javaparser.ast.stmt.ReturnStmt
                        val retExpr = singleRet?.expression?.orElse(null)
                        if (retExpr != null) {
                            val origName = p1.nameAsString
                            actions += method to {
                                p1.setType(StaticJavaParser.parseType(BLOCK_GETTER))
                                val rewritten = retExpr.clone()
                                for (use in rewritten.findAll(NameExpr::class.java).filter { it.nameAsString == origName }) {
                                    use.replace(StaticJavaParser.parseExpression("(($LEVEL_READER) $origName)"))
                                }
                                singleRet.setExpression(
                                    StaticJavaParser.parseExpression("$origName instanceof $LEVEL_READER ? $rewritten : 0.0F")
                                )
                            }
                        }
                    }
                }
                isItem && isInterface && name == "getBurnTime" && pCount == 2 &&
                    describe(method.getParameter(0).type) == ITEM_STACK &&
                    runCatching { method.getParameter(1).type.resolve().erasure().describe() }.getOrNull() == "net.minecraft.world.item.crafting.RecipeType" -> {
                    val fuelName = uniqueName(usedNames(method), "modporterFuelValues")
                    actions += method to {
                        if (method.parameters.size == 2) {
                            method.addParameter(StaticJavaParser.parseType("net.minecraft.world.level.block.entity.FuelValues"), fuelName)
                            rewriteSuperCalls(method, "getBurnTime", 2) { call ->
                                call.addArgument(NameExpr(fuelName))
                            }
                        }
                    }
                }
                isItem && name == "isEnderMask" && pCount == 3 &&
                    describe(method.getParameter(0).type) == ITEM_STACK &&
                    describe(method.getParameter(1).type) == PLAYER &&
                    describe(method.getParameter(2).type) in setOf("net.minecraft.world.entity.monster.EnderMan", "net.minecraft.world.entity.monster.ender.EnderMan") -> {
                    val p2 = method.getParameter(2)
                    val origName = p2.nameAsString
                    val entityParam = uniqueName(usedNames(method), "modporterEntity")
                    val enderFqn = describe(p2.type) ?: "net.minecraft.world.entity.monster.EnderMan"
                    val body = method.body.orElse(null)
                    actions += method to {
                        method.setName("isGazeDisguise")
                        p2.setType(StaticJavaParser.parseType("net.minecraft.world.entity.LivingEntity"))
                        p2.setName(entityParam)
                        if (body != null) {
                            body.statements.addFirst(StaticJavaParser.parseStatement(
                                "final $enderFqn $origName = ($enderFqn) $entityParam;"
                            ))
                            body.statements.addFirst(StaticJavaParser.parseStatement(
                                "if (!($entityParam instanceof $enderFqn)) return false;"
                            ))
                        }
                    }
                }
                isItem && isInterface && name == "getEnchantmentValue" && pCount == 1 &&
                    describe(method.getParameter(0).type) == ITEM_STACK -> {
                    actions += method to {
                        method.annotations.removeIf { it.nameAsString.endsWith("Override") }
                    }
                }
                isBlock && name == "onDestroyedByPlayer" && pCount == 6 &&
                    describe(method.getParameter(0).type) == BLOCK_STATE &&
                    describe(method.getParameter(1).type) == LEVEL &&
                    describe(method.getParameter(2).type) == BLOCK_POS &&
                    describe(method.getParameter(3).type) == PLAYER &&
                    method.getParameter(4).typeAsString == "boolean" &&
                    describe(method.getParameter(5).type) == "net.minecraft.world.level.material.FluidState" -> {
                    val toolParamName = uniqueName(usedNames(method), "modporterToolStack")
                    actions += method to {
                        method.parameters.add(4, Parameter(StaticJavaParser.parseType(ITEM_STACK), toolParamName))
                        rewriteSuperCalls(method, "onDestroyedByPlayer", 6) { call ->
                            call.arguments.add(4, NameExpr(toolParamName))
                        }
                    }
                }
            }
        }
    }

    private fun rewriteSuperCalls(
        method: MethodDeclaration,
        methodName: String,
        argCount: Int,
        transform: (MethodCallExpr) -> Unit
    ) {
        val body = method.body.orElse(null) ?: return
        for (call in body.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == methodName && call.arguments.size == argCount && call.scope.orElse(null) is SuperExpr) {
                transform(call)
            }
        }
    }

    private fun isDirectSuperArg(use: NameExpr, superName: String): Boolean {
        val parent = use.parentNode.orElse(null) as? MethodCallExpr ?: return false
        return parent.nameAsString == superName && parent.scope.orElse(null) is SuperExpr
    }

    private fun onlyUsedInSuper(body: BlockStmt, param: Parameter, superName: String): Boolean =
        body.findAll(NameExpr::class.java).none { use ->
            use.nameAsString == param.nameAsString &&
                runCatching { use.resolve().toAst().orElse(null) }.getOrNull() === param &&
                !isDirectSuperArg(use, superName)
        }

    private fun paramFitsBlockGetter(body: BlockStmt, param: Parameter): Boolean =
        body.findAll(NameExpr::class.java).none { use ->
            if (use.nameAsString != param.nameAsString) return@none false
            if (runCatching { use.resolve().toAst().orElse(null) }.getOrNull() !== param) return@none false
            if (isDirectSuperArg(use, "getEnchantPowerBonus")) return@none false
            val parent = use.parentNode.orElse(null) as? MethodCallExpr ?: return@none true
            val resolved = runCatching { parent.resolve() }.getOrNull() ?: return@none true
            val owner = resolved.declaringType().qualifiedName
            owner != BLOCK_GETTER && owner != "java.lang.Object"
        }
}
