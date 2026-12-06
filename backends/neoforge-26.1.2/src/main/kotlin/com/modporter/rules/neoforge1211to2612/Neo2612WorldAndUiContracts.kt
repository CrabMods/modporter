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
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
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
import com.github.javaparser.ast.stmt.ForEachStmt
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
    private const val OPEN_ENDED_PIPE = "com.simibubi.create.content.fluids.OpenEndedPipe"
    private const val FLOW_SOURCE = "com.simibubi.create.content.fluids.FlowSource"
    private const val CREATE_FLUID_INGREDIENT = "com.simibubi.create.foundation.fluid.FluidIngredient"
    private const val SIZED_FLUID_INGREDIENT = "net.neoforged.neoforge.fluids.crafting.SizedFluidIngredient"
    private const val PROCESSING_RECIPE = "com.simibubi.create.content.processing.recipe.ProcessingRecipe"
    private const val BLOCK_CAPABILITY_CACHE = "net.neoforged.neoforge.capabilities.BlockCapabilityCache"
    private const val CREATE_CAPABILITY_PROVIDER = "com.simibubi.create.foundation.ICapabilityProvider"
    private const val CREATE_LAZY_OPTIONAL = "com.modporter.generated.create.compat.LazyOptional"
    private const val HOLDER_LOOKUP_PROVIDER = "net.minecraft.core.HolderLookup.Provider"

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
        I_ENTITY_EXTENSION,
        BLOCK_STATE_BASE,
        BLOCK_STATE,
        CHUNK_MAP,
        MIXIN,
        OPEN_ENDED_PIPE,
        FLOW_SOURCE,
        CREATE_FLUID_INGREDIENT,
        SIZED_FLUID_INGREDIENT,
        PROCESSING_RECIPE,
        BLOCK_CAPABILITY_CACHE,
        CREATE_CAPABILITY_PROVIDER,
        "getFluidIngredients",
        "manageSource",
        "provideHandler",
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
        "isInvulnerableTo",
        "shouldDropLoot",
        "causeFallDamage",
        "getOcclusionShape",
        "getLightBlock",
        "getEnchantPowerBonus",
        "onDestroyedByPlayer",
        "clientLevel",
        "setColor",
        "guiOverlay"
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
        entityHooks(unit, primaryFqn, primarySimple, types, actions)
        stateOffsets(unit, types, actions)
        entityMixinHooks(unit, types, actions)
        chunkMapInvokers(unit, types, actions)
        createPortInterop(unit, types, actions)
        foliageColors(unit, types, actions)
        addParticleCalls(unit, types, actions)
        cauldronInteractions(unit, types, actions)
        bannerPatternItems(unit, actions)
        entityAndBlockOverrideSignatures(unit, types, actions)
        clientParticleAndLevelContracts(unit, types, actions)
        return actions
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
                    val varName = uniqueName(usedNames(stmt), "modporterQuad")
                    actions += stmt to {
                        val jp = com.github.javaparser.JavaParser(
                            com.github.javaparser.ParserConfiguration().setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)
                        )
                        val ifStmt = jp.parseStatement("if (${scope.clone()} instanceof net.minecraft.client.particle.SingleQuadParticle $varName) ;").result.orElseThrow().asIfStmt()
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

    private fun reloadListeners(project: Path, unit: CompilationUnit, ownerFqn: String, types: TypeSolver,
                                actions: MutableList<Pair<Node, () -> Unit>>) {
        if (ownerFqn in CREATE_RELOAD_OWNERS) return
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
        // Rewrite remaining references (e.g. Consumer<AddReloadListenerEvent> casts or type args) not already rewritten on a listener method parameter.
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

    private fun entityHooks(unit: CompilationUnit, ownerFqn: String, ownerSimple: String, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        val skipEyeFluid = ownerFqn == "com.simibubi.create.content.equipment.armor.RemainingAirOverlay"
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (!skipEyeFluid && call.nameAsString == "getEyeInFluidType" && call.arguments.isEmpty()) {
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

    private fun createPortInterop(unit: CompilationUnit, types: TypeSolver, actions: MutableList<Pair<Node, () -> Unit>>) {
        var rewroteFluidType = false
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "fromNBT" && call.arguments.size == 3) {
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
                if (resolved != null && resolved.declaringType().qualifiedName == OPEN_ENDED_PIPE && resolved.numberOfParams == 3) {
                    val p1 = runCatching { resolved.getParam(1).type.describe() }.getOrNull()
                    val p2 = runCatching { resolved.getParam(2).type.describe() }.getOrNull()
                    val arg2Type = runCatching { call.getArgument(2).calculateResolvedType().describe() }.getOrNull()
                    if (isHolderLookupProvider(p1) && p2 == BLOCK_POS && isHolderLookupProviderExpr(call.getArgument(1), types) && arg2Type == BLOCK_POS) {
                        actions += call to {
                            val registries = call.getArgument(1).clone()
                            val pos = call.getArgument(2).clone()
                            call.setArgument(1, pos)
                            call.setArgument(2, registries)
                        }
                    }
                }
            }
            if (call.nameAsString == "manageSource" && call.arguments.size == 2) {
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
                val owner = resolved?.declaringType()?.qualifiedName
                if ((owner == OPEN_ENDED_PIPE || owner == FLOW_SOURCE) && resolved.numberOfParams == 2) {
                    actions += call to { call.getArgument(1).remove() }
                }
            }
            if (call.nameAsString == "getCapability" && call.arguments.isEmpty() && call.scope.isPresent) {
                val receiver = call.scope.get()
                val receiverType = runCatching { receiver.calculateResolvedType().describe() }.getOrNull()
                val methodOwner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                val fromCreateCall = receiverType?.startsWith(CREATE_LAZY_OPTIONAL) == true ||
                    methodOwner?.startsWith(CREATE_LAZY_OPTIONAL) == true ||
                    receiverType?.startsWith(CREATE_CAPABILITY_PROVIDER) == true ||
                    methodOwner == CREATE_CAPABILITY_PROVIDER ||
                    ((receiverType?.startsWith(BLOCK_CAPABILITY_CACHE) == true || methodOwner == BLOCK_CAPABILITY_CACHE || methodOwner == null) &&
                        isCreateCallResult(receiver, types, mutableSetOf()))
                if (fromCreateCall) {
                    actions += call to {
                        call.setName("orElse")
                        call.addArgument(StaticJavaParser.parseExpression("null"))
                    }
                }
            }
            if (call.nameAsString == "amount" && call.arguments.isEmpty() && call.scope.isPresent) {
                val receiver = call.scope.get()
                val receiverType = runCatching { receiver.calculateResolvedType().describe() }.getOrNull()
                val methodOwner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                val isDirectCreateFluid = receiverType == CREATE_FLUID_INGREDIENT || methodOwner == CREATE_FLUID_INGREDIENT
                val isSizedFromCreate = (receiverType == SIZED_FLUID_INGREDIENT || methodOwner == SIZED_FLUID_INGREDIENT || methodOwner == null) &&
                    isCreateFluidIngredientElement(receiver, types, mutableSetOf())
                if (isDirectCreateFluid || isSizedFromCreate) {
                    actions += call to { call.setName("getRequiredAmount") }
                }
            }
        }
        for (decl in unit.findAll(VariableDeclarator::class.java)) {
            val loop = enclosingForEachHeader(decl)
            val fromCreate = if (loop != null) {
                isCreateFluidIngredientCollection(loop.iterable, types, mutableSetOf())
            } else {
                val init = decl.initializer.orElse(null) ?: continue
                isCreateFluidIngredientElement(init, types, mutableSetOf()) ||
                    isCreateFluidIngredientCollection(init, types, mutableSetOf())
            }
            if (!fromCreate) continue
            for (typeNode in decl.type.findAll(ClassOrInterfaceType::class.java)) {
                val fqn = describe(typeNode)
                if (fqn == SIZED_FLUID_INGREDIENT) {
                    rewroteFluidType = true
                    actions += typeNode to {
                        typeNode.replace(StaticJavaParser.parseClassOrInterfaceType("FluidIngredient"))
                        if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == CREATE_FLUID_INGREDIENT }) {
                            unit.addImport(CREATE_FLUID_INGREDIENT)
                        }
                    }
                }
            }
        }
        if (rewroteFluidType) actions += unit to {
            val stillUsesSized = unit.findAll(ClassOrInterfaceType::class.java).any { describe(it) == SIZED_FLUID_INGREDIENT }
            if (!stillUsesSized) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == SIZED_FLUID_INGREDIENT }.forEach { it.remove() }
            }
        }
    }

    private fun isHolderLookupProvider(name: String?): Boolean =
        name == HOLDER_LOOKUP_PROVIDER || name == "net.minecraft.core.HolderLookup\$Provider"

    private fun isHolderLookupProviderExpr(expr: Expression, types: TypeSolver): Boolean {
        val resolved = runCatching { expr.calculateResolvedType() }.getOrNull()
            ?: (unwrapExpr(expr) as? MethodCallExpr)?.let { call ->
                runCatching { Neo2612Resolution.method(call, types).returnType }.getOrNull()
            }
            ?: return false
        if (!resolved.isReferenceType) return false
        val decl = resolved.asReferenceType().typeDeclaration.orElse(null) ?: return false
        return decl.qualifiedName != BLOCK_POS && (
            implementsOrExtends(decl, HOLDER_LOOKUP_PROVIDER) ||
                decl.qualifiedName == "net.minecraft.core.RegistryAccess" ||
                decl.qualifiedName == "net.minecraft.core.RegistryAccess.Frozen"
            )
    }

    private fun unwrapExpr(expr: Expression): Expression = when (expr) {
        is EnclosedExpr -> unwrapExpr(expr.inner)
        is CastExpr -> unwrapExpr(expr.expression)
        else -> expr
    }

    private fun isCreateCallResult(expr: Expression, types: TypeSolver, visited: MutableSet<String>): Boolean {
        val inner = unwrapExpr(expr)
        if (inner is MethodCallExpr) {
            val owner = runCatching { Neo2612Resolution.method(inner, types).declaringType().qualifiedName }.getOrNull()
            if (owner != null && owner.startsWith("com.simibubi.create.")) return true
        }
        if (inner is NameExpr) {
            val name = inner.nameAsString
            if (!visited.add(name)) return false
            val decl = findLocalVariable(inner, name) ?: return false
            val init = decl.initializer.orElse(null) ?: return false
            return isCreateCallResult(init, types, visited)
        }
        return false
    }

    private fun isCreateFluidIngredientsCall(expr: Expression, types: TypeSolver): Boolean {
        val inner = unwrapExpr(expr) as? MethodCallExpr ?: return false
        if (inner.nameAsString != "getFluidIngredients" || inner.arguments.isNotEmpty()) return false
        val resolved = runCatching { Neo2612Resolution.method(inner, types) }.getOrNull() ?: return false
        return resolved.declaringType().qualifiedName.startsWith("com.simibubi.create.")
    }

    private fun isCreateFluidIngredientCollection(expr: Expression, types: TypeSolver, visited: MutableSet<String>): Boolean {
        val inner = unwrapExpr(expr)
        if (isCreateFluidIngredientsCall(inner, types)) return true
        if (inner is NameExpr) {
            val name = inner.nameAsString
            if (!visited.add(name)) return false
            val decl = findLocalVariable(inner, name) ?: return false
            val init = decl.initializer.orElse(null) ?: return false
            return isCreateFluidIngredientCollection(init, types, visited)
        }
        return false
    }

    private fun isCreateFluidIngredientElement(expr: Expression, types: TypeSolver, visited: MutableSet<String>): Boolean {
        val inner = unwrapExpr(expr)
        val resolved = runCatching { inner.calculateResolvedType().describe() }.getOrNull()
        if (resolved == CREATE_FLUID_INGREDIENT) return true
        if (inner is MethodCallExpr && inner.nameAsString in setOf("get", "getFirst", "getLast", "remove", "removeFirst")) {
            val scope = inner.scope.orElse(null) ?: return false
            if (isCreateFluidIngredientCollection(scope, types, visited)) return true
        }
        if (inner is ArrayAccessExpr && isCreateFluidIngredientCollection(inner.name, types, visited)) return true
        if (inner is NameExpr) {
            val name = inner.nameAsString
            if (!visited.add(name)) return false
            val decl = findLocalVariable(inner, name) ?: return false
            val loop = enclosingForEachHeader(decl)
            if (loop != null && isCreateFluidIngredientCollection(loop.iterable, types, visited)) return true
            val init = decl.initializer.orElse(null) ?: return false
            return isCreateFluidIngredientElement(init, types, visited)
        }
        return false
    }

    private fun enclosingForEachHeader(decl: VariableDeclarator): ForEachStmt? {
        val varExpr = decl.parentNode.orElse(null) ?: return null
        val loop = varExpr.parentNode.orElse(null) as? ForEachStmt ?: return null
        return loop.takeIf { it.variable === varExpr }
    }

    private fun findLocalVariable(anchor: Node, name: String): VariableDeclarator? {
        val scope: Node = anchor.findAncestor(CallableDeclaration::class.java).orElse(null)
            ?: anchor.findAncestor(BlockStmt::class.java).orElse(null)
            ?: return null
        return scope.findAll(VariableDeclarator::class.java).firstOrNull {
            it.nameAsString == name &&
                it.range.map { r -> r.begin }.orElse(null)?.let { pos ->
                    anchor.range.map { ar -> ar.begin }.orElse(null)?.let { aPos -> pos.isBefore(aPos) } ?: true
                } ?: true
        }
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
            val name = access.nameAsString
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

    private fun entityAndBlockOverrideSignatures(
        unit: CompilationUnit,
        types: TypeSolver,
        actions: MutableList<Pair<Node, () -> Unit>>
    ) {
        val isMixin = unit.findAll(ClassOrInterfaceDeclaration::class.java).any { cls ->
            cls.annotations.any { it.nameAsString == "Mixin" }
        }
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface) continue
            val decl = runCatching { type.resolve() }.getOrNull() ?: continue
            val isEntity = implementsOrExtends(decl, ENTITY)
            val isLiving = implementsOrExtends(decl, LIVING_ENTITY)
            val isMob = implementsOrExtends(decl, MOB)
            val isBlock = implementsOrExtends(decl, BLOCK_BEHAVIOUR) || implementsOrExtends(decl, I_BLOCK_EXTENSION)
            if (!isEntity && !isBlock) continue

            for (method in type.methods.filter { !it.isStatic }) {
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
                    !isMixin && isMob && name == "pickUpItem" && pCount == 1 &&
                        describe(method.getParameter(0).type) == "net.minecraft.world.entity.item.ItemEntity" -> {
                        val levelName = uniqueName(usedNames(method), "modporterLevel")
                        actions += method to {
                            method.parameters.addFirst(Parameter(StaticJavaParser.parseType(SERVER_LEVEL), levelName))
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
