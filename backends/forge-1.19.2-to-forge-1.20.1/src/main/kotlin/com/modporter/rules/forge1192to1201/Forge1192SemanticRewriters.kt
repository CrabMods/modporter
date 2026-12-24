package com.modporter.rules.forge1192to1201

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.UnknownType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Path

internal object Forge1192SemanticRewriters {
    const val RULE_CLASS_RENAMES = "forge1192-1201.class-renames"
    const val RULE_ENTITY_LEVEL = "forge1192-1201.entity-level"
    const val RULE_MATERIALS = "forge1192-1201.materials"
    const val RULE_CREATIVE_TABS = "forge1192-1201.creative-tabs"
    const val RULE_SOUND_AND_REGISTRIES = "forge1192-1201.sound-and-registries"
    const val RULE_DAMAGE_SOURCES = "forge1192-1201.damage-sources"
    const val RULE_GUI_GRAPHICS = "forge1192-1201.gui-graphics"
    const val RULE_SDK_MAPPINGS = "forge1192-1201.sdk-mappings"
    const val RULE_BLOCK_SET_TYPES = "forge1192-1201.block-set-types"
    const val RULE_ATLAS_SPRITES = "forge1192-1201.atlas-sprites"
    const val RULE_MIXIN_DESCRIPTORS = "forge1192-1201.mixin-descriptors"
    const val RULE_ENTITY_1201_APIS = "forge1192-1201.entity-1201-apis"
    const val RULE_CONTAINER_AND_ITEMS = "forge1192-1201.container-and-items"
    const val RULE_RENDER_AND_SPRITES = "forge1192-1201.render-and-sprites"
    const val RULE_CAPABILITIES = "forge1192-1201.capabilities"
    const val RULE_BLOCK_OVERRIDES = "forge1192-1201.block-overrides"
    const val RULE_LOOT_APIS = "forge1192-1201.loot-apis"
    const val RULE_DATA_PROVIDERS = "forge1192-1201.data-providers"
    const val RULE_GECKOLIB4 = "forge1192-1201.geckolib-3-to-4"

    val ALL_RULE_IDS = setOf(
        RULE_CLASS_RENAMES,
        RULE_ENTITY_LEVEL,
        RULE_MATERIALS,
        RULE_CREATIVE_TABS,
        RULE_SOUND_AND_REGISTRIES,
        RULE_DAMAGE_SOURCES,
        RULE_GUI_GRAPHICS,
        RULE_SDK_MAPPINGS,
        RULE_BLOCK_SET_TYPES,
        RULE_ATLAS_SPRITES,
        RULE_MIXIN_DESCRIPTORS,
        RULE_ENTITY_1201_APIS,
        RULE_CONTAINER_AND_ITEMS,
        RULE_RENDER_AND_SPRITES,
        RULE_CAPABILITIES,
        RULE_BLOCK_OVERRIDES,
        RULE_LOOT_APIS,
        RULE_DATA_PROVIDERS,
        RULE_GECKOLIB4,
    )

    internal data class ConvertedTabInfo(
        val accessExpr: String,
        val keySlug: String,
    )

    internal data class PropsTabBinding(
        val localTabExpr: String,
        val fqnTabExpr: String,
        val isKey: Boolean,
    )

    internal data class ItemRegisterForwarder(
        val ownerFqn: String,
        val ownerSimple: String,
        val methodName: String,
        val arity: Int,
        val nameParamIdx: Int,
        val supplierParamIdx: Int,
        val returnsRegistryObject: Boolean,
        val visibility: String,
    )

    internal data class PendingVoidForwarderRewrite(
        val call: MethodCallExpr,
        val forwarder: ItemRegisterForwarder,
        val trackerFieldName: String,
        val ownerCuCtx: FileRewriteContext,
    )

    private val prettyJson = Json { prettyPrint = true }

    internal class FileRewriteContext(
        val project: Path,
        val file: Path,
        val cu: CompilationUnit,
        val sdkContext: Forge1192SdkContext,
        val defaultModId: String?,
        val sourceHierarchy: Map<String, List<String>>,
        val sourceFieldTypes: Map<Pair<String, String>, String>,
        val sourceMethodReturnTypes: Map<Pair<String, String>, String>,
        val sourceClassFqns: Set<String>,
        val changes: MutableList<Change>,
        val accepted: MutableList<String>,
        val guiGraphicsTargets: Map<Triple<String, String, Int>, Int> = emptyMap(),
        val sourcePoseStackParams: Map<Triple<String, String, Int>, Set<Int>> = emptyMap(),
        val sourceResourceLocationFields: Map<String, List<Pair<String, Boolean>>> = emptyMap(),
        val propsTabHelpers: Map<Pair<String, String>, PropsTabBinding> = emptyMap(),
        val propsTabFields: Map<Pair<String, String>, PropsTabBinding> = emptyMap(),
        val itemRegisterForwarders: Map<Triple<String, String, Int>, ItemRegisterForwarder> = emptyMap(),
    ) {
        val impMap: MutableMap<String, String> = buildImportMap(cu)
        val remappedSimpleTypes: MutableMap<String, String> = linkedMapOf()
        val importsToAdd: MutableSet<String> = linkedSetOf()
        val importsToRemove: MutableSet<String> = linkedSetOf()
        val convertedCreativeTabs: MutableList<ConvertedTabInfo> = mutableListOf()
        val pendingCustomItemTabs: MutableList<Triple<String, String, Boolean>> = mutableListOf()
        val pendingVoidForwarderRewrites: MutableList<PendingVoidForwarderRewrite> = mutableListOf()
        var modified: Boolean = false

        fun lineOf(node: Node): Int = node.begin.map { it.line }.orElse(1)

        fun record(
            line: Int,
            description: String,
            before: String,
            after: String,
            ruleId: String,
            confidence: Confidence = Confidence.HIGH,
        ) {
            if (before == after) return
            modified = true
            changes += Change(
                file = file,
                line = line,
                description = description,
                before = before,
                after = after,
                confidence = confidence,
                ruleId = ruleId,
            )
        }

        fun addImport(fqn: String) {
            importsToAdd += fqn
            impMap[fqn.substringAfterLast('.')] = fqn
        }

        fun removeImport(fqn: String) {
            importsToRemove += fqn
        }
    }

    private data class MaterialProfile(
        val mapColor: String,
        val liquid: Boolean = false,
        val noCollission: Boolean = false,
        val replaceable: Boolean = false,
        val ignitedByLava: Boolean = false,
        val forceSolidOff: Boolean = false,
        val pushReaction: String? = null,
    )

    private val MATERIAL_PROFILES = mapOf(
        "AIR" to MaterialProfile("NONE", noCollission = true, replaceable = true),
        "STRUCTURAL_AIR" to MaterialProfile("NONE", noCollission = true, replaceable = true),
        "PORTAL" to MaterialProfile("NONE", noCollission = true, pushReaction = "BLOCK"),
        "CLOTH_DECORATION" to MaterialProfile("WOOL", noCollission = true, ignitedByLava = true, pushReaction = "DESTROY"),
        "PLANT" to MaterialProfile("PLANT", noCollission = true, ignitedByLava = true, pushReaction = "DESTROY"),
        "WATER_PLANT" to MaterialProfile("WATER", noCollission = true, pushReaction = "DESTROY"),
        "REPLACEABLE_PLANT" to MaterialProfile("PLANT", noCollission = true, replaceable = true, ignitedByLava = true, pushReaction = "DESTROY"),
        "REPLACEABLE_FIREPROOF_PLANT" to MaterialProfile("PLANT", noCollission = true, replaceable = true, pushReaction = "DESTROY"),
        "REPLACEABLE_WATER_PLANT" to MaterialProfile("WATER", noCollission = true, replaceable = true, pushReaction = "DESTROY"),
        "WATER" to MaterialProfile("WATER", liquid = true, noCollission = true, replaceable = true, pushReaction = "DESTROY"),
        "BUBBLE_COLUMN" to MaterialProfile("WATER", liquid = true, noCollission = true, replaceable = true, pushReaction = "DESTROY"),
        "LAVA" to MaterialProfile("FIRE", liquid = true, noCollission = true, replaceable = true, pushReaction = "DESTROY"),
        "TOP_SNOW" to MaterialProfile("SNOW", noCollission = true, replaceable = true, pushReaction = "DESTROY"),
        "FIRE" to MaterialProfile("FIRE", noCollission = true, replaceable = true, pushReaction = "DESTROY"),
        "DECORATION" to MaterialProfile("NONE", noCollission = true, pushReaction = "DESTROY"),
        "WEB" to MaterialProfile("WOOL", noCollission = true, ignitedByLava = true, pushReaction = "DESTROY"),
        "SCULK" to MaterialProfile("COLOR_BLACK"),
        "BUILDABLE_GLASS" to MaterialProfile("NONE"),
        "CLAY" to MaterialProfile("CLAY"),
        "DIRT" to MaterialProfile("DIRT"),
        "GRASS" to MaterialProfile("GRASS"),
        "ICE_SOLID" to MaterialProfile("ICE"),
        "SAND" to MaterialProfile("SAND"),
        "SPONGE" to MaterialProfile("COLOR_YELLOW"),
        "SHULKER_SHELL" to MaterialProfile("COLOR_PURPLE"),
        "WOOD" to MaterialProfile("WOOD", ignitedByLava = true),
        "NETHER_WOOD" to MaterialProfile("WOOD"),
        "BAMBOO_SAPLING" to MaterialProfile("WOOD", noCollission = true, ignitedByLava = true, pushReaction = "DESTROY"),
        "BAMBOO" to MaterialProfile("WOOD", ignitedByLava = true, pushReaction = "DESTROY"),
        "WOOL" to MaterialProfile("WOOL", ignitedByLava = true),
        "EXPLOSIVE" to MaterialProfile("FIRE", ignitedByLava = true),
        "LEAVES" to MaterialProfile("PLANT", ignitedByLava = true, pushReaction = "DESTROY"),
        "GLASS" to MaterialProfile("NONE"),
        "ICE" to MaterialProfile("ICE"),
        "CACTUS" to MaterialProfile("PLANT", pushReaction = "DESTROY"),
        "STONE" to MaterialProfile("STONE"),
        "METAL" to MaterialProfile("METAL"),
        "SNOW" to MaterialProfile("SNOW"),
        "HEAVY_METAL" to MaterialProfile("METAL", pushReaction = "BLOCK"),
        "BARRIER" to MaterialProfile("NONE", pushReaction = "BLOCK"),
        "PISTON" to MaterialProfile("STONE", pushReaction = "BLOCK"),
        "MOSS" to MaterialProfile("PLANT", pushReaction = "DESTROY"),
        "VEGETABLE" to MaterialProfile("PLANT", pushReaction = "DESTROY"),
        "EGG" to MaterialProfile("PLANT", pushReaction = "DESTROY"),
        "CAKE" to MaterialProfile("NONE", ignitedByLava = true, pushReaction = "DESTROY"),
        "POWDER_SNOW" to MaterialProfile("SNOW", noCollission = true, pushReaction = "DESTROY"),
        "FROGSPAWN" to MaterialProfile("WATER", noCollission = true, pushReaction = "DESTROY"),
        "FROGLIGHT" to MaterialProfile("NONE"),
        "AMETHYST" to MaterialProfile("COLOR_PURPLE"),
    )

    private val CREATIVE_TAB_FIELD_RENAMES = mapOf(
        "TAB_BUILDING_BLOCKS" to "BUILDING_BLOCKS",
        "TAB_DECORATIONS" to "NATURAL_BLOCKS",
        "TAB_REDSTONE" to "REDSTONE_BLOCKS",
        "TAB_TRANSPORTATION" to "FUNCTIONAL_BLOCKS",
        "TAB_MISC" to "INGREDIENTS",
        "TAB_MATERIALS" to "INGREDIENTS",
        "TAB_FOOD" to "FOOD_AND_DRINKS",
        "TAB_TOOLS" to "TOOLS_AND_UTILITIES",
        "TAB_COMBAT" to "COMBAT",
        "TAB_BREWING" to "FOOD_AND_DRINKS",
    )

    private val DAMAGE_SOURCE_STATIC_FIELDS = mapOf(
        "IN_FIRE" to "inFire()",
        "LIGHTNING_BOLT" to "lightningBolt()",
        "ON_FIRE" to "onFire()",
        "LAVA" to "lava()",
        "HOT_FLOOR" to "hotFloor()",
        "IN_WALL" to "inWall()",
        "CRAMMING" to "cramming()",
        "DROWN" to "drown()",
        "STARVE" to "starve()",
        "CACTUS" to "cactus()",
        "FALL" to "fall()",
        "FLY_INTO_WALL" to "flyIntoWall()",
        "OUT_OF_WORLD" to "fellOutOfWorld()",
        "GENERIC" to "generic()",
        "MAGIC" to "magic()",
        "WITHER" to "wither()",
        "ANVIL" to "fallingBlock(null)",
        "FALLING_BLOCK" to "fallingBlock(null)",
        "DRAGON_BREATH" to "dragonBreath()",
        "DRY_OUT" to "dryOut()",
        "SWEET_BERRY_BUSH" to "sweetBerryBush()",
        "FREEZE" to "freeze()",
        "STALAGMITE" to "stalagmite()",
        "FALLING_STALACTITE" to "fallingStalactite(null)",
    )

    private val DAMAGE_SOURCE_STATIC_METHODS = mapOf(
        "mobAttack" to "mobAttack",
        "playerAttack" to "playerAttack",
        "arrow" to "arrow",
        "thrown" to "thrown",
        "indirectMagic" to "indirectMagic",
        "indirectMobAttack" to "mobProjectile",
        "thorns" to "thorns",
        "sting" to "sting",
        "explosion" to "explosion",
    )

    private val DAMAGE_SOURCE_FLAG_TAGS = mapOf(
        "isBypassArmor" to "BYPASSES_ARMOR",
        "isBypassInvul" to "BYPASSES_INVULNERABILITY",
        "isBypassMagic" to "BYPASSES_EFFECTS",
        "isMagic" to "WITCH_RESISTANT_TO",
        "isFire" to "IS_FIRE",
        "isProjectile" to "IS_PROJECTILE",
        "isExplosion" to "IS_EXPLOSION",
        "isFall" to "IS_FALL",
    )

    internal val GUI_GRAPHICS_SCREEN_METHODS = mapOf(
        "render" to 0,
        "renderBackground" to 0,
        "renderBg" to 0,
        "renderLabels" to 0,
        "renderTooltip" to 0,
        "renderToolTip" to 0,
        "renderComponentTooltip" to 0,
        "renderButton" to 0,
        "renderWidget" to 0,
        "renderSelection" to 0,
    )

    internal val GUI_DRAW_HELPER_NAMES = setOf(
        "blit", "fill", "fillGradient", "draw", "drawShadow", "drawString",
        "drawCenteredString", "hLine", "vLine", "renderTooltip", "renderToolTip",
        "renderComponentTooltip", "renderBg", "renderLabels", "renderBackground",
    )

    internal val ITEM_RENDERER_METHOD_NAMES = setOf(
        "renderAndDecorateItem", "renderAndDecorateFakeItem", "renderGuiItem", "renderGuiItemDecorations",
    )

    internal val RENDER_GUI_EVENT_BASES = setOf(
        "net.minecraftforge.client.event.RenderGuiOverlayEvent",
        "net.minecraftforge.client.event.RenderGuiEvent",
        "net.minecraftforge.client.event.CustomizeGuiOverlayEvent",
        "net.minecraftforge.client.event.ScreenEvent.Render",
        "net.minecraftforge.client.event.ContainerScreenEvent.Render",
    )

    private fun isRenderGuiEventType(recvType: String, ctx: FileRewriteContext): Boolean {
        val norm = recvType.replace('$', '.')
        return RENDER_GUI_EVENT_BASES.any { base ->
            val baseNorm = base.replace('$', '.')
            norm == baseNorm || norm.startsWith("$baseNorm.") ||
                isSubtypeOf(recvType, base, ctx) ||
                isSubtypeOf(recvType, base.replace(".Render", "\$Render"), ctx)
        }
    }

    private val VECTOR_AXIS_CONSTANTS = mapOf(
        "XP" to "XP",
        "YP" to "YP",
        "ZP" to "ZP",
        "XN" to "XN",
        "YN" to "YN",
        "ZN" to "ZN",
    )

    fun buildImportMap(cu: CompilationUnit): MutableMap<String, String> {
        val map = linkedMapOf<String, String>()
        for (imp in cu.imports) {
            if (!imp.isAsterisk && !imp.isStatic) {
                val fqn = imp.nameAsString
                map[fqn.substringAfterLast('.')] = fqn
            }
        }
        return map
    }

    fun typeFqn(cu: CompilationUnit, td: TypeDeclaration<*>): String {
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val outerChain = mutableListOf<String>()
        var cur: Node? = td
        while (cur is TypeDeclaration<*>) {
            outerChain.add(0, cur.nameAsString)
            cur = cur.parentNode.orElse(null)
        }
        val nested = outerChain.joinToString(".")
        return if (pkg.isNotEmpty()) "$pkg.$nested" else nested
    }

    fun rewriteFile(ctx: FileRewriteContext) {
        Forge1192GeckoLibRewriters.rewriteFile(ctx)
        Forge1192EntityAndApiRewriters.rewriteMixinAnnotationDescriptors(ctx)
        Forge1192EntityAndApiRewriters.rewriteRemovedRenderSystemCalls(ctx)
        rewriteEntityLevelFieldAccess(ctx)
        Forge1192EntityAndApiRewriters.rewriteEntity1201Apis(ctx)
        rewriteMaterialUsages(ctx)
        rewriteCreativeModeTabs(ctx)
        rewriteSoundEventAndRegistries(ctx)
        rewriteDamageSources(ctx)
        Forge1192EntityAndApiRewriters.rewriteIndirectDamageSource(ctx)
        rewriteGuiGraphicsAndWidgets(ctx)
        rewriteMathAxesAndVectorConstructors(ctx)
        rewriteBlockSetConstructors(ctx)
        Forge1192BlockLootRecipeRewriters.rewrite(ctx)
        Forge1192EntityAndApiRewriters.rewriteContainerRecipeCapabilitiesAndBlockPos(ctx)
        Forge1192EntityAndApiRewriters.rewriteRenderAndSpriteApis(ctx)
        Forge1192EntityAndApiRewriters.rewriteModelEventBakingCompleted(ctx)
        Forge1192EntityAndApiRewriters.rewriteLivingSetAttackTargetEvent(ctx)
        Forge1192EntityAndApiRewriters.rewriteWave4Core1201Apis(ctx)
        Forge1192EntityAndApiRewriters.rewriteWave4BGuiCompatAndMixins(ctx)
        Forge1192EntityAndApiRewriters.rewriteWorldAndEntity1201Apis(ctx)
        Forge1192EntityAndApiRewriters.rewriteWave4F1201Apis(ctx)
        rewriteTextureStitchAtlas(ctx)
        rewriteClassAndImportRenames(ctx)
        rewriteSdkFieldAndMethodRenames(ctx)
        applyImportEdits(ctx)
    }

    private fun rewriteEntityLevelFieldAccess(ctx: FileRewriteContext) {
        for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString != "level") continue
            val parent = fa.parentNode.orElse(null)
            if (parent is MethodCallExpr && parent.nameAsString == "level" && parent.arguments.isEmpty()) continue
            val scopeType = resolveExprType(fa.scope, ctx) ?: continue
            if (!isSubtypeOf(scopeType, "net.minecraft.world.entity.Entity", ctx)) continue
            val before = fa.toString()
            val call = MethodCallExpr(fa.scope.clone(), "level")
            fa.replace(call)
            ctx.record(ctx.lineOf(call), "Migrate 1.19.2 Entity#level field access to Entity#level()", before, call.toString(), RULE_ENTITY_LEVEL)
        }

        // Also catch unqualified `level` inside classes extending Entity when not shadowed by a local/parameter/own field
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val fqn = typeFqn(ctx.cu, td)
            if (!isSubtypeOf(fqn, "net.minecraft.world.entity.Entity", ctx)) continue
            val ownFieldNames = td.fields.flatMap { f -> f.variables.map { it.nameAsString } }.toSet()
            if ("level" in ownFieldNames) continue
            for (ne in td.findAll(NameExpr::class.java).toList()) {
                if (ne.nameAsString != "level") continue
                val p = ne.parentNode.orElse(null)
                if (p is FieldAccessExpr && p.name == ne.name) continue
                if (p is MethodCallExpr && p.name == ne.name && p.scope.isEmpty) continue
                if (isLocalOrParamNamed(ne, "level")) continue
                val before = ne.toString()
                val call = MethodCallExpr(null, "level")
                ne.replace(call)
                ctx.record(ctx.lineOf(call), "Migrate unqualified Entity#level field access to level()", before, call.toString(), RULE_ENTITY_LEVEL)
            }
        }
    }

    internal fun isLocalOrParamNamed(node: Node, name: String): Boolean {
        val nodeLine = node.begin.map { it.line }.orElse(0)
        var cur: Node? = node
        while (cur != null) {
            when (cur) {
                is LambdaExpr -> {
                    if (cur.parameters.any { it.nameAsString == name }) return true
                }
                is ForEachStmt -> {
                    if (cur.variable.variables.any { it.nameAsString == name }) return true
                }
                is ForStmt -> {
                    if (cur.initialization.any { init ->
                            init is com.github.javaparser.ast.expr.VariableDeclarationExpr &&
                                init.variables.any { it.nameAsString == name }
                        }
                    ) return true
                }
                is MethodDeclaration -> {
                    if (cur.parameters.any { it.nameAsString == name }) return true
                    if (cur.findAll(VariableDeclarator::class.java).any {
                            it.nameAsString == name && it.begin.map { b -> b.line }.orElse(Int.MAX_VALUE) <= nodeLine
                        }
                    ) return true
                    if (cur.findAll(TypePatternExpr::class.java).any {
                            it.nameAsString == name && it.begin.map { b -> b.line }.orElse(Int.MAX_VALUE) <= nodeLine
                        }
                    ) return true
                    break
                }
                is ConstructorDeclaration -> {
                    if (cur.parameters.any { it.nameAsString == name }) return true
                    if (cur.findAll(VariableDeclarator::class.java).any {
                            it.nameAsString == name && it.begin.map { b -> b.line }.orElse(Int.MAX_VALUE) <= nodeLine
                        }
                    ) return true
                    if (cur.findAll(TypePatternExpr::class.java).any {
                            it.nameAsString == name && it.begin.map { b -> b.line }.orElse(Int.MAX_VALUE) <= nodeLine
                        }
                    ) return true
                    break
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun rewriteMaterialUsages(ctx: FileRewriteContext) {
        // 1. BlockState#getMaterial().isLiquid() / isSolid() / blocksMotion() / isReplaceable() -> BlockState methods
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            val scope = mc.scope.orElse(null) as? MethodCallExpr ?: continue
            if (scope.nameAsString != "getMaterial" || scope.arguments.isNotEmpty()) continue
            val receiver = scope.scope.orElse(null) ?: continue
            val replacementName = when {
                mc.nameAsString == "isLiquid" && mc.arguments.isEmpty() -> "liquid"
                mc.nameAsString == "isSolid" && mc.arguments.isEmpty() -> "isSolid"
                mc.nameAsString == "blocksMotion" && mc.arguments.isEmpty() -> "blocksMotion"
                mc.nameAsString == "isReplaceable" && mc.arguments.isEmpty() -> "canBeReplaced"
                mc.nameAsString == "isFlammable" && mc.arguments.isEmpty() -> "ignitedByLava"
                else -> null
            } ?: continue
            val before = mc.toString()
            val call = MethodCallExpr(receiver.clone(), replacementName)
            mc.replace(call)
            ctx.record(ctx.lineOf(call), "Migrate BlockState.getMaterial().${mc.nameAsString}() to $replacementName()", before, call.toString(), RULE_MATERIALS)
        }

        // 1b. Inline single-use local `Material m = state.getMaterial();` before step 2
        val materialResolved = ctx.impMap["Material"] == "net.minecraft.world.level.material.Material"
        val targetIndex = ctx.sdkContext.targetIndex
        if (materialResolved) {
            for (block in ctx.cu.findAll(BlockStmt::class.java).toList()) {
                for (stmt in block.statements.toList()) {
                    val exprStmt = stmt as? ExpressionStmt ?: continue
                    val vde = exprStmt.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr ?: continue
                    if (vde.variables.size != 1) continue
                    val v = vde.variables[0]
                    if (v.type.asString().substringAfterLast('.') != "Material") continue
                    val init = v.initializer.orElse(null) as? MethodCallExpr ?: continue
                    if (init.nameAsString != "getMaterial" || init.arguments.isNotEmpty()) continue
                    val stateExpr = init.scope.orElse(null) ?: continue
                    val localName = v.nameAsString
                    val isReassigned = block.findAll(AssignExpr::class.java).any {
                        (it.target as? NameExpr)?.nameAsString == localName
                    }
                    if (isReassigned) continue

                    for (mc in block.findAll(MethodCallExpr::class.java).toList()) {
                        val sc = mc.scope.orElse(null) as? NameExpr ?: continue
                        if (sc.nameAsString != localName) continue
                        val replacementName = when {
                            mc.nameAsString == "isLiquid" && mc.arguments.isEmpty() -> "liquid"
                            mc.nameAsString == "isSolid" && mc.arguments.isEmpty() -> "isSolid"
                            mc.nameAsString == "blocksMotion" && mc.arguments.isEmpty() -> "blocksMotion"
                            mc.nameAsString == "isReplaceable" && mc.arguments.isEmpty() -> "canBeReplaced"
                            mc.nameAsString == "isFlammable" && mc.arguments.isEmpty() -> "ignitedByLava"
                            else -> null
                        } ?: continue
                        val before = mc.toString()
                        val call = MethodCallExpr(stateExpr.clone(), replacementName)
                        mc.replace(call)
                        ctx.record(ctx.lineOf(call), "Inline local Material.$localName.${mc.nameAsString}() to $replacementName()", before, call.toString(), RULE_MATERIALS)
                    }

                    for (bin in block.findAll(BinaryExpr::class.java).toList()) {
                        if (bin.operator != BinaryExpr.Operator.EQUALS && bin.operator != BinaryExpr.Operator.NOT_EQUALS) continue
                        val matConst = when {
                            (bin.left as? NameExpr)?.nameAsString == localName &&
                                (bin.right as? FieldAccessExpr)?.scope?.toString()?.endsWith("Material") == true ->
                                (bin.right as FieldAccessExpr).nameAsString
                            (bin.right as? NameExpr)?.nameAsString == localName &&
                                (bin.left as? FieldAccessExpr)?.scope?.toString()?.endsWith("Material") == true ->
                                (bin.left as FieldAccessExpr).nameAsString
                            else -> null
                        } ?: continue
                        val baseCall = materialStatePredicateExpr(stateExpr, matConst, targetIndex, ctx) ?: continue
                        val finalExpr: Expression = if (bin.operator == BinaryExpr.Operator.NOT_EQUALS) {
                            UnaryExpr(baseCall, UnaryExpr.Operator.LOGICAL_COMPLEMENT)
                        } else baseCall
                        val before = bin.toString()
                        bin.replace(finalExpr)
                        ctx.record(ctx.lineOf(finalExpr), "Inline local Material $localName comparison against Material.$matConst", before, finalExpr.toString(), RULE_MATERIALS)
                    }

                    val stillUsed = block.findAll(NameExpr::class.java).any { ne ->
                        ne.nameAsString == localName &&
                            !(ne.parentNode.orElse(null) is FieldAccessExpr && (ne.parentNode.get() as FieldAccessExpr).nameAsString == localName)
                    }
                    if (!stillUsed) {
                        val before = exprStmt.toString().trim()
                        val line = ctx.lineOf(exprStmt)
                        exprStmt.remove()
                        ctx.record(line, "Remove unused local Material variable $localName after 1.20.1 migration", before, "", RULE_MATERIALS)
                    }
                }
            }
        }

        // 2. state.getMaterial() == Material.AIR / != Material.AIR / == Material.WATER / == Material.LAVA / == Material.LEAVES / == Material.PORTAL
        for (bin in ctx.cu.findAll(BinaryExpr::class.java).toList()) {
            if (bin.operator != BinaryExpr.Operator.EQUALS && bin.operator != BinaryExpr.Operator.NOT_EQUALS) continue
            val pair = matchGetMaterialAndConstant(bin.left, bin.right) ?: matchGetMaterialAndConstant(bin.right, bin.left) ?: continue
            val (stateExpr, matConst) = pair
            val matScopeStr = (if (bin.left is MethodCallExpr) bin.right else bin.left).let { (it as? FieldAccessExpr)?.scope?.toString() }
            if (matScopeStr != "net.minecraft.world.level.material.Material" && !materialResolved) continue
            val baseCall = materialStatePredicateExpr(stateExpr, matConst, targetIndex, ctx) ?: continue
            val finalExpr: Expression = if (bin.operator == BinaryExpr.Operator.NOT_EQUALS) {
                UnaryExpr(baseCall, UnaryExpr.Operator.LOGICAL_COMPLEMENT)
            } else baseCall
            val before = bin.toString()
            bin.replace(finalExpr)
            ctx.record(ctx.lineOf(finalExpr), "Migrate getMaterial() == Material.$matConst comparison", before, finalExpr.toString(), RULE_MATERIALS)
        }

        // 2b. Deleted 1.19.2 BlockMaterialPredicate.forMaterial(Material.*) -> BlockState predicate lambda
        val hasTargetBmp = targetIndex?.has("net.minecraft.world.level.block.state.predicate.BlockMaterialPredicate") == true
        if (!hasTargetBmp) {
            val bmpResolved = ctx.impMap["BlockMaterialPredicate"] == "net.minecraft.world.level.block.state.predicate.BlockMaterialPredicate"
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "forMaterial" || mc.arguments.size != 1) continue
                val scopeStr = mc.scope.orElse(null)?.toString() ?: continue
                val isBmp = scopeStr == "net.minecraft.world.level.block.state.predicate.BlockMaterialPredicate" ||
                    (scopeStr == "BlockMaterialPredicate" && bmpResolved)
                if (!isBmp) continue
                val matArg = mc.arguments[0] as? FieldAccessExpr ?: continue
                val matScope = matArg.scope.toString()
                if (matScope != "net.minecraft.world.level.material.Material" && !(matScope == "Material" && materialResolved)) continue
                val stateRef = NameExpr("state")
                val body = materialStatePredicateExpr(stateRef, matArg.nameAsString, targetIndex, ctx) ?: continue
                val before = mc.toString()
                val lambda = LambdaExpr(NodeList(Parameter(UnknownType(), "state")), body)
                mc.replace(lambda)
                ctx.record(ctx.lineOf(lambda), "Migrate deleted BlockMaterialPredicate.forMaterial(Material.${matArg.nameAsString}) to state predicate", before, lambda.toString(), RULE_MATERIALS)
            }
            if (bmpResolved) {
                val bmpRemaining = ctx.cu.findAll(NameExpr::class.java).any { it.nameAsString == "BlockMaterialPredicate" } ||
                    ctx.cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "BlockMaterialPredicate" }
                if (!bmpRemaining) {
                    ctx.removeImport("net.minecraft.world.level.block.state.predicate.BlockMaterialPredicate")
                }
            }
        }

        // 3. BlockBehaviour.Properties.of(Material.*[, color]) -> BlockBehaviour.Properties.of().mapColor(...)...
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "of" || mc.arguments.size !in 1..2) continue
            val scopeExpr = mc.scope.orElse(null)?.toString() ?: continue
            if (!scopeExpr.endsWith("BlockBehaviour.Properties") && scopeExpr != "Properties" && !scopeExpr.endsWith("Block.Properties")) continue
            val firstArg = mc.arguments[0]
            val matName = when (firstArg) {
                is FieldAccessExpr -> if (firstArg.scope.toString().endsWith("Material")) firstArg.nameAsString else null
                else -> null
            } ?: continue
            val profile = MATERIAL_PROFILES[matName] ?: MaterialProfile("STONE")
            val before = mc.toString()
            var chain: Expression = MethodCallExpr(mc.scope.get().clone(), "of")
            if (mc.arguments.size == 2) {
                val colorArg = mc.arguments[1].clone()
                chain = MethodCallExpr(chain, "mapColor", com.github.javaparser.ast.NodeList(colorArg))
            } else {
                ctx.addImport("net.minecraft.world.level.material.MapColor")
                chain = MethodCallExpr(chain, "mapColor", com.github.javaparser.ast.NodeList.nodeList(StaticJavaParser.parseExpression<Expression>("MapColor.${profile.mapColor}")))
            }
            if (profile.noCollission) chain = MethodCallExpr(chain, "noCollission")
            if (profile.liquid) chain = MethodCallExpr(chain, "liquid")
            if (profile.replaceable) chain = MethodCallExpr(chain, "replaceable")
            if (profile.ignitedByLava) chain = MethodCallExpr(chain, "ignitedByLava")
            if (profile.pushReaction != null) {
                ctx.addImport("net.minecraft.world.level.material.PushReaction")
                chain = MethodCallExpr(chain, "pushReaction", com.github.javaparser.ast.NodeList.nodeList(StaticJavaParser.parseExpression<Expression>("PushReaction.${profile.pushReaction}")))
            }
            mc.replace(chain)
            ctx.record(ctx.lineOf(chain), "Migrate BlockBehaviour.Properties.of(Material.$matName) to 1.20.1 property builders", before, chain.toString(), RULE_MATERIALS)
        }

        // 4. BlockBehaviour.Properties#color(...) -> mapColor(...)
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "color" || mc.arguments.size != 1) continue
            val scope = mc.scope.orElse(null) ?: continue
            val scopeType = resolveExprType(scope, ctx)
            val looksLikeProps = (scopeType != null && ("BlockBehaviour\$Properties" in scopeType || "BlockBehaviour.Properties" in scopeType)) ||
                "Properties.of" in scope.toString()
            if (!looksLikeProps) continue
            val before = mc.toString()
            mc.setName("mapColor")
            ctx.record(ctx.lineOf(mc), "Migrate BlockBehaviour.Properties#color(...) to mapColor(...)", before, mc.toString(), RULE_MATERIALS)
        }

        // 5. Clean up Material import if no references remain in the compilation unit
        if (ctx.impMap["Material"] == "net.minecraft.world.level.material.Material") {
            val remaining = ctx.cu.findAll(FieldAccessExpr::class.java).any { it.scope.toString().endsWith("Material") } ||
                ctx.cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "Material" }
            if (!remaining) {
                ctx.removeImport("net.minecraft.world.level.material.Material")
            }
        }
    }

    private fun materialStatePredicateExpr(
        stateExpr: Expression,
        matConst: String,
        targetIndex: Forge1192SdkIndex?,
        ctx: FileRewriteContext,
    ): Expression? {
        return when (matConst) {
            "AIR", "STRUCTURAL_AIR" -> MethodCallExpr(stateExpr.clone(), "isAir")
            "WATER" -> {
                if (targetIndex != null && !targetIndex.has("net.minecraft.tags.FluidTags")) return null
                ctx.addImport("net.minecraft.tags.FluidTags")
                MethodCallExpr(
                    MethodCallExpr(stateExpr.clone(), "getFluidState"),
                    "is",
                    NodeList.nodeList(StaticJavaParser.parseExpression<Expression>("FluidTags.WATER")),
                )
            }
            "LAVA" -> {
                if (targetIndex != null && !targetIndex.has("net.minecraft.tags.FluidTags")) return null
                ctx.addImport("net.minecraft.tags.FluidTags")
                MethodCallExpr(
                    MethodCallExpr(stateExpr.clone(), "getFluidState"),
                    "is",
                    NodeList.nodeList(StaticJavaParser.parseExpression<Expression>("FluidTags.LAVA")),
                )
            }
            "LEAVES" -> {
                if (targetIndex != null && targetIndex.findField("net.minecraft.tags.BlockTags", "LEAVES") == null) return null
                ctx.addImport("net.minecraft.tags.BlockTags")
                MethodCallExpr(
                    stateExpr.clone(),
                    "is",
                    NodeList.nodeList(StaticJavaParser.parseExpression<Expression>("BlockTags.LEAVES")),
                )
            }
            "PORTAL" -> {
                if (targetIndex != null && targetIndex.findField("net.minecraft.tags.BlockTags", "PORTALS") == null) return null
                ctx.addImport("net.minecraft.tags.BlockTags")
                MethodCallExpr(
                    stateExpr.clone(),
                    "is",
                    NodeList.nodeList(StaticJavaParser.parseExpression<Expression>("BlockTags.PORTALS")),
                )
            }
            "PLANT", "VEGETABLE" -> {
                if (targetIndex != null && targetIndex.findField("net.minecraft.tags.BlockTags", "SWORD_EFFICIENT") == null) return null
                ctx.addImport("net.minecraft.tags.BlockTags")
                MethodCallExpr(
                    stateExpr.clone(),
                    "is",
                    NodeList.nodeList(StaticJavaParser.parseExpression<Expression>("BlockTags.SWORD_EFFICIENT")),
                )
            }
            "REPLACEABLE_PLANT" -> {
                if (targetIndex != null && targetIndex.findField("net.minecraft.tags.BlockTags", "REPLACEABLE") != null) {
                    ctx.addImport("net.minecraft.tags.BlockTags")
                    MethodCallExpr(
                        stateExpr.clone(),
                        "is",
                        NodeList.nodeList(StaticJavaParser.parseExpression<Expression>("BlockTags.REPLACEABLE")),
                    )
                } else {
                    MethodCallExpr(stateExpr.clone(), "canBeReplaced")
                }
            }
            "FIRE" -> {
                if (targetIndex != null && targetIndex.findField("net.minecraft.tags.BlockTags", "FIRE") == null) return null
                ctx.addImport("net.minecraft.tags.BlockTags")
                MethodCallExpr(
                    stateExpr.clone(),
                    "is",
                    NodeList.nodeList(StaticJavaParser.parseExpression<Expression>("BlockTags.FIRE")),
                )
            }
            "ICE" -> {
                if (targetIndex != null && targetIndex.findField("net.minecraft.tags.BlockTags", "ICE") == null) return null
                ctx.addImport("net.minecraft.tags.BlockTags")
                MethodCallExpr(
                    stateExpr.clone(),
                    "is",
                    NodeList.nodeList(StaticJavaParser.parseExpression<Expression>("BlockTags.ICE")),
                )
            }
            "SNOW" -> {
                if (targetIndex != null && targetIndex.findField("net.minecraft.tags.BlockTags", "SNOW") == null) return null
                ctx.addImport("net.minecraft.tags.BlockTags")
                MethodCallExpr(
                    stateExpr.clone(),
                    "is",
                    NodeList.nodeList(StaticJavaParser.parseExpression<Expression>("BlockTags.SNOW")),
                )
            }
            "SAND" -> {
                if (targetIndex != null && targetIndex.findField("net.minecraft.tags.BlockTags", "SAND") == null) return null
                ctx.addImport("net.minecraft.tags.BlockTags")
                MethodCallExpr(
                    stateExpr.clone(),
                    "is",
                    NodeList.nodeList(StaticJavaParser.parseExpression<Expression>("BlockTags.SAND")),
                )
            }
            "WOOL" -> {
                if (targetIndex != null && targetIndex.findField("net.minecraft.tags.BlockTags", "WOOL") == null) return null
                ctx.addImport("net.minecraft.tags.BlockTags")
                MethodCallExpr(
                    stateExpr.clone(),
                    "is",
                    NodeList.nodeList(StaticJavaParser.parseExpression<Expression>("BlockTags.WOOL")),
                )
            }
            else -> null
        }
    }

    private fun matchGetMaterialAndConstant(left: Expression, right: Expression): Pair<Expression, String>? {
        val getMat = left as? MethodCallExpr ?: return null
        if (getMat.nameAsString != "getMaterial" || getMat.arguments.isNotEmpty()) return null
        val receiver = getMat.scope.orElse(null) ?: return null
        val matField = right as? FieldAccessExpr ?: return null
        if (!matField.scope.toString().endsWith("Material")) return null
        return receiver to matField.nameAsString
    }

    private fun rewriteCreativeModeTabs(ctx: FileRewriteContext) {
        val hasCreativeModeTabImport = ctx.impMap.values.any { it == "net.minecraft.world.item.CreativeModeTab" }
        var usedCreativeModeTabs = false

        // 0. Migrate deleted 1.19.2 CreativeModeTab.TABS / TAB_INVENTORY / getSelectedTab() / isTopRow() / getColumn()
        // MUST run BEFORE CreativeModeTab.TAB_* -> CreativeModeTabs.* field rename, because CreativeModeTabs.INVENTORY
        // is a ResourceKey<CreativeModeTab> in 1.20.1, NOT a CreativeModeTab!
        val targetIndex = ctx.sdkContext.targetIndex
        if (targetIndex != null &&
            targetIndex.findField("net.minecraft.world.item.CreativeModeTab", "TABS") == null &&
            targetIndex.findMethodByArity("net.minecraft.world.item.CreativeModeTabs", "allTabs", 0).isNotEmpty() &&
            targetIndex.findField("net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen", "selectedTab") != null
        ) {
            fun recordSelectedTabAt() {
                ctx.sdkContext.mappings.srgField(
                    "net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen",
                    "selectedTab",
                    targetIndex,
                )?.let { srg ->
                    ctx.sdkContext.recordAtEntry(
                        ctx.project,
                        "public net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen $srg",
                    )
                }
            }

            fun isCreativeTabInventoryRef(expr: Expression): Boolean {
                val fa = expr as? FieldAccessExpr ?: return false
                return fa.nameAsString == "TAB_INVENTORY" && fa.scope.toString().endsWith("CreativeModeTab")
            }

            fun isCreativeTabInventoryIdCall(expr: Expression): Boolean {
                val mc = expr as? MethodCallExpr ?: return false
                val sc = mc.scope.orElse(null) ?: return false
                return mc.nameAsString == "getId" && mc.arguments.isEmpty() && isCreativeTabInventoryRef(sc)
            }

            fun isCreativeScreenGetSelectedTab(expr: Expression): Boolean {
                val mc = expr as? MethodCallExpr ?: return false
                if (mc.nameAsString != "getSelectedTab" || mc.arguments.isNotEmpty()) return false
                val sc = mc.scope.orElse(null) ?: return false
                val t = resolveExprType(sc, ctx) ?: return false
                return isSubtypeOf(t, "net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen", ctx)
            }

            // 0a. screen.getSelectedTab() == CreativeModeTab.TAB_INVENTORY.getId() (and !=, either order)
            for (bin in ctx.cu.findAll(BinaryExpr::class.java).toList()) {
                if (bin.operator != BinaryExpr.Operator.EQUALS && bin.operator != BinaryExpr.Operator.NOT_EQUALS) continue
                val matchesSelectedInv =
                    (isCreativeScreenGetSelectedTab(bin.left) && isCreativeTabInventoryIdCall(bin.right)) ||
                        (isCreativeTabInventoryIdCall(bin.left) && isCreativeScreenGetSelectedTab(bin.right))
                if (matchesSelectedInv) {
                    val before = bin.toString()
                    ctx.addImport("net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen")
                    ctx.addImport("net.minecraft.world.item.CreativeModeTab")
                    recordSelectedTabAt()
                    val replStr = if (bin.operator == BinaryExpr.Operator.EQUALS) {
                        "(CreativeModeInventoryScreen.selectedTab != null && CreativeModeInventoryScreen.selectedTab.getType() == CreativeModeTab.Type.INVENTORY)"
                    } else {
                        "(CreativeModeInventoryScreen.selectedTab == null || CreativeModeInventoryScreen.selectedTab.getType() != CreativeModeTab.Type.INVENTORY)"
                    }
                    val repl = StaticJavaParser.parseExpression<Expression>(replStr)
                    bin.replace(repl)
                    ctx.record(ctx.lineOf(repl), "Migrate getSelectedTab() == CreativeModeTab.TAB_INVENTORY.getId() to selectedTab.getType()", before, repl.toString(), RULE_CREATIVE_TABS)
                    continue
                }
                // 0b. tab == CreativeModeTab.TAB_INVENTORY (and !=, either order)
                val tabExpr = when {
                    isCreativeTabInventoryRef(bin.right) -> bin.left
                    isCreativeTabInventoryRef(bin.left) -> bin.right
                    else -> null
                } ?: continue
                val tabType = resolveExprType(tabExpr, ctx) ?: continue
                if (!isSubtypeOf(tabType, "net.minecraft.world.item.CreativeModeTab", ctx)) continue
                val before = bin.toString()
                ctx.addImport("net.minecraft.world.item.CreativeModeTab")
                val tClone = tabExpr.toString()
                val replStr = if (bin.operator == BinaryExpr.Operator.EQUALS) {
                    "($tClone != null && $tClone.getType() == CreativeModeTab.Type.INVENTORY)"
                } else {
                    "($tClone == null || $tClone.getType() != CreativeModeTab.Type.INVENTORY)"
                }
                val repl = StaticJavaParser.parseExpression<Expression>(replStr)
                bin.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate tab == CreativeModeTab.TAB_INVENTORY to getType() == CreativeModeTab.Type.INVENTORY", before, repl.toString(), RULE_CREATIVE_TABS)
            }

            // 0c. CreativeModeTab.TABS[screen.getSelectedTab()] -> CreativeModeInventoryScreen.selectedTab
            //     and remaining CreativeModeTab.TABS[idx] -> CreativeModeTabs.allTabs().get(idx)
            for (aa in ctx.cu.findAll(com.github.javaparser.ast.expr.ArrayAccessExpr::class.java).toList()) {
                val fa = aa.name as? FieldAccessExpr ?: continue
                if (fa.nameAsString != "TABS" || !fa.scope.toString().endsWith("CreativeModeTab")) continue
                val before = aa.toString()
                if (isCreativeScreenGetSelectedTab(aa.index)) {
                    ctx.addImport("net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen")
                    recordSelectedTabAt()
                    val repl = StaticJavaParser.parseExpression<Expression>("CreativeModeInventoryScreen.selectedTab")
                    aa.replace(repl)
                    ctx.record(ctx.lineOf(repl), "Migrate CreativeModeTab.TABS[screen.getSelectedTab()] to CreativeModeInventoryScreen.selectedTab", before, repl.toString(), RULE_CREATIVE_TABS)
                } else {
                    ctx.addImport("net.minecraft.world.item.CreativeModeTabs")
                    usedCreativeModeTabs = true
                    val repl = MethodCallExpr(
                        MethodCallExpr(NameExpr("CreativeModeTabs"), "allTabs"),
                        "get",
                        NodeList.nodeList(aa.index.clone()),
                    )
                    aa.replace(repl)
                    ctx.record(ctx.lineOf(repl), "Migrate CreativeModeTab.TABS[i] to CreativeModeTabs.allTabs().get(i)", before, repl.toString(), RULE_CREATIVE_TABS)
                }
            }

            // 0d. CreativeModeTab.TABS.length -> CreativeModeTabs.allTabs().size()
            for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "length") continue
                val inner = fa.scope as? FieldAccessExpr ?: continue
                if (inner.nameAsString != "TABS" || !inner.scope.toString().endsWith("CreativeModeTab")) continue
                val before = fa.toString()
                ctx.addImport("net.minecraft.world.item.CreativeModeTabs")
                usedCreativeModeTabs = true
                val repl = StaticJavaParser.parseExpression<Expression>("CreativeModeTabs.allTabs().size()")
                fa.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate CreativeModeTab.TABS.length to CreativeModeTabs.allTabs().size()", before, repl.toString(), RULE_CREATIVE_TABS)
            }

            // 0e. Remaining screen.getSelectedTab(), tab.isTopRow(), tab.getColumn()
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                val sc = mc.scope.orElse(null) ?: continue
                if (mc.arguments.isNotEmpty()) continue
                when (mc.nameAsString) {
                    "getSelectedTab" -> {
                        val t = resolveExprType(sc, ctx) ?: continue
                        if (!isSubtypeOf(t, "net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen", ctx)) continue
                        val before = mc.toString()
                        ctx.addImport("net.minecraft.world.item.CreativeModeTabs")
                        ctx.addImport("net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen")
                        usedCreativeModeTabs = true
                        recordSelectedTabAt()
                        val repl = StaticJavaParser.parseExpression<Expression>("CreativeModeTabs.allTabs().indexOf(CreativeModeInventoryScreen.selectedTab)")
                        mc.replace(repl)
                        ctx.record(ctx.lineOf(repl), "Migrate CreativeModeInventoryScreen#getSelectedTab() to CreativeModeTabs.allTabs().indexOf(selectedTab)", before, repl.toString(), RULE_CREATIVE_TABS)
                    }
                    "isTopRow" -> {
                        val t = resolveExprType(sc, ctx) ?: continue
                        if (!isSubtypeOf(t, "net.minecraft.world.item.CreativeModeTab", ctx)) continue
                        val before = mc.toString()
                        ctx.addImport("net.minecraft.world.item.CreativeModeTab")
                        val repl = StaticJavaParser.parseExpression<Expression>("($sc.row() == CreativeModeTab.Row.TOP)")
                        mc.replace(repl)
                        ctx.record(ctx.lineOf(repl), "Migrate CreativeModeTab#isTopRow() to row() == CreativeModeTab.Row.TOP", before, repl.toString(), RULE_CREATIVE_TABS)
                    }
                    "getColumn" -> {
                        val t = resolveExprType(sc, ctx) ?: continue
                        if (!isSubtypeOf(t, "net.minecraft.world.item.CreativeModeTab", ctx)) continue
                        val before = mc.toString()
                        mc.setName("column")
                        ctx.record(ctx.lineOf(mc), "Migrate CreativeModeTab#getColumn() to column()", before, mc.toString(), RULE_CREATIVE_TABS)
                    }
                }
            }
        }

        // Map CreativeModeTab.TAB_* -> CreativeModeTabs.* anywhere it appears
        for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (!fa.scope.toString().endsWith("CreativeModeTab")) continue
            val renamed = CREATIVE_TAB_FIELD_RENAMES[fa.nameAsString] ?: continue
            val before = fa.toString()
            val replacement = FieldAccessExpr(NameExpr("CreativeModeTabs"), renamed)
            fa.replace(replacement)
            ctx.addImport("net.minecraft.world.item.CreativeModeTabs")
            usedCreativeModeTabs = true
            ctx.record(ctx.lineOf(replacement), "Migrate CreativeModeTab.${fa.nameAsString} to CreativeModeTabs.$renamed", before, replacement.toString(), RULE_CREATIVE_TABS)
        }

        // Convert top-level `class X extends CreativeModeTab` with super(label) + makeIcon() -> super(CreativeModeTab.builder().title(...).icon(...))
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java).toList()) {
            if (td.isInterface) continue
            val extendsTab = td.extendedTypes.any {
                val r = resolveTypeName(it.nameWithScope, ctx)
                r == "net.minecraft.world.item.CreativeModeTab" || it.nameAsString == "CreativeModeTab"
            }
            if (!extendsTab) continue
            val makeIcon = td.methods.firstOrNull {
                it.nameAsString == "makeIcon" && it.parameters.isEmpty() && it.body.isPresent
            } ?: continue
            val ctor = td.constructors.firstOrNull { c ->
                c.body.statements.firstOrNull()?.let { it is com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt && !it.isThis } == true
            } ?: continue
            val superStmt = ctor.body.statements[0] as com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
            if (superStmt.arguments.size !in 1..2) continue
            val iconBody = makeIcon.body.get()
            val iconLambda: Expression = if (iconBody.statements.size == 1 && iconBody.statements[0] is ReturnStmt) {
                val retExpr = (iconBody.statements[0] as ReturnStmt).expression.orElse(null) ?: continue
                StaticJavaParser.parseExpression("() -> $retExpr")
            } else {
                LambdaExpr(NodeList(), iconBody.clone(), true)
            }
            val labelArg = superStmt.arguments.last()
            val titleKeyArg = if (labelArg is com.github.javaparser.ast.expr.StringLiteralExpr) {
                "\"itemGroup.${labelArg.asString().replace("\\", "\\\\").replace("\"", "\\\"")}\""
            } else {
                "\"itemGroup.\" + ($labelArg)"
            }
            val mods = StringBuilder()
            for (m in td.methods.toList()) {
                val mText = m.body.map { it.toString().replace(Regex("\\s+"), "") }.orElse("")
                when (m.nameAsString) {
                    "hasSearchBar" -> if (mText == "{returntrue;}") { mods.append(".withSearchBar()"); m.remove() }
                    "canScroll" -> if (mText == "{returnfalse;}") { mods.append(".noScrollBar()"); m.remove() }
                    "hideTitle" -> if (mText == "{returntrue;}") { mods.append(".hideTitle()"); m.remove() }
                }
            }
            val before = superStmt.toString()
            ctx.addImport("net.minecraft.network.chat.Component")
            val builderExpr = StaticJavaParser.parseExpression<Expression>(
                "CreativeModeTab.builder().title(Component.translatable($titleKeyArg)).icon($iconLambda)$mods"
            )
            superStmt.setArguments(NodeList(builderExpr))
            makeIcon.remove()
            ctx.record(ctx.lineOf(superStmt), "Migrate CreativeModeTab subclass ${td.nameAsString} constructor and makeIcon() to 1.20.1 CreativeModeTab.Builder", before, superStmt.toString(), RULE_CREATIVE_TABS)
        }

        // Convert anonymous new CreativeModeTab(label) { public ItemStack makeIcon() { ... } } -> CreativeModeTab.builder()...build()
        val allowedTabOverrides = setOf("makeIcon", "hasSearchBar", "hideTitle", "canScroll", "getDisplayName", "fillItemList")
        for (oce in ctx.cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.type.nameAsString != "CreativeModeTab" || !oce.anonymousClassBody.isPresent) continue
            if (oce.arguments.size !in 1..2) continue
            val resolved = resolveTypeName(oce.type.nameWithScope, ctx)
            if (resolved != null && resolved != "net.minecraft.world.item.CreativeModeTab") continue
            val bodyDecls = oce.anonymousClassBody.get()
            if (bodyDecls.any { it !is MethodDeclaration || it.nameAsString !in allowedTabOverrides }) continue
            val makeIcon = bodyDecls.filterIsInstance<MethodDeclaration>().firstOrNull {
                it.nameAsString == "makeIcon" && it.parameters.isEmpty() && it.body.isPresent
            } ?: continue
            val iconBody = makeIcon.body.get()
            val iconLambda: Expression = if (iconBody.statements.size == 1 && iconBody.statements[0] is ReturnStmt) {
                val retExpr = (iconBody.statements[0] as ReturnStmt).expression.orElse(null) ?: continue
                StaticJavaParser.parseExpression("() -> $retExpr")
            } else {
                LambdaExpr(NodeList(), iconBody.clone(), true)
            }

            val labelArg = oce.arguments.last()
            val titleKeyArg = if (labelArg is com.github.javaparser.ast.expr.StringLiteralExpr) {
                "\"itemGroup.${labelArg.asString().replace("\\", "\\\\").replace("\"", "\\\"")}\""
            } else {
                "\"itemGroup.\" + ($labelArg)"
            }
            val mods = StringBuilder()
            for (m in bodyDecls.filterIsInstance<MethodDeclaration>()) {
                val mText = m.body.map { it.toString().replace(Regex("\\s+"), "") }.orElse("")
                when (m.nameAsString) {
                    "hasSearchBar" -> if (mText == "{returntrue;}") mods.append(".withSearchBar()")
                    "canScroll" -> if (mText == "{returnfalse;}") mods.append(".noScrollBar()")
                    "hideTitle" -> if (mText == "{returntrue;}") mods.append(".hideTitle()")
                    "fillItemList" -> if (m.parameters.size == 1 && m.body.isPresent) {
                        val pName = m.parameters[0].nameAsString
                        val clonedBody = m.body.get().clone()
                        for (st in clonedBody.statements.toList()) {
                            val es = st as? ExpressionStmt ?: continue
                            val mc = es.expression as? MethodCallExpr ?: continue
                            if (mc.nameAsString == "fillItemList" && mc.scope.orElse(null)?.toString() == "super") {
                                st.remove()
                            }
                        }
                        val stmtsText = clonedBody.statements.joinToString(" ") { it.toString() }
                        ctx.addImport("net.minecraft.core.NonNullList")
                        ctx.addImport("net.minecraft.world.item.ItemStack")
                        mods.append(".displayItems((_mpParams, _mpOutput) -> { NonNullList<ItemStack> $pName = NonNullList.create(); $stmtsText _mpOutput.acceptAll($pName); })")
                    }
                }
            }
            val ownerClass = oce.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            val ownerFqn = ownerClass?.let { typeFqn(ctx.cu, it) }
            val fieldDecl = oce.findAncestor(FieldDeclaration::class.java).orElse(null)
            val varDecl = oce.findAncestor(VariableDeclarator::class.java).orElse(null)
            val enclosingMethod = oce.findAncestor(MethodDeclaration::class.java).orElse(null)
            val regInfo: ConvertedTabInfo? = when {
                ownerFqn != null && fieldDecl != null && varDecl != null && fieldDecl.isStatic && !fieldDecl.isPrivate -> {
                    val key = if (labelArg is com.github.javaparser.ast.expr.StringLiteralExpr) {
                        labelArg.asString().lowercase().replace(Regex("[^a-z0-9_./-]"), "_").ifBlank { "tab" }
                    } else {
                        varDecl.nameAsString.lowercase().replace(Regex("[^a-z0-9_./-]"), "_").ifBlank { "tab" }
                    }
                    ConvertedTabInfo("$ownerFqn.${varDecl.nameAsString}", key)
                }
                ownerFqn != null && enclosingMethod != null && enclosingMethod.isStatic && !enclosingMethod.isPrivate &&
                    enclosingMethod.parameters.isEmpty() &&
                    enclosingMethod.type.asString().substringAfterLast('.') == "CreativeModeTab" -> {
                    val key = if (labelArg is com.github.javaparser.ast.expr.StringLiteralExpr) {
                        labelArg.asString().lowercase().replace(Regex("[^a-z0-9_./-]"), "_").ifBlank { "tab" }
                    } else {
                        "tab"
                    }
                    ConvertedTabInfo("$ownerFqn.${enclosingMethod.nameAsString}()", key)
                }
                else -> null
            }

            val before = oce.toString()
            ctx.addImport("net.minecraft.network.chat.Component")
            val iconExpr = iconLambda.clone()
            if (ownerClass != null && fieldDecl != null && fieldDecl.isStatic) {
                val staticFieldNames = ownerClass.fields
                    .filter { it.isStatic }
                    .flatMap { fd -> fd.variables.map { it.nameAsString } }
                    .toSet()
                for (ne in iconExpr.findAll(NameExpr::class.java).toList()) {
                    val nm = ne.nameAsString
                    if (nm !in staticFieldNames) continue
                    val p = ne.parentNode.orElse(null)
                    if (p is FieldAccessExpr && p.nameAsString == nm) continue
                    if (p is MethodCallExpr && p.nameAsString == nm && p.scope.isEmpty) continue
                    ne.replace(FieldAccessExpr(NameExpr(ownerClass.nameAsString), nm))
                }
            }
            val repl = StaticJavaParser.parseExpression<Expression>(
                "CreativeModeTab.builder().title(Component.translatable($titleKeyArg)).icon($iconExpr)$mods.build()"
            )
            oce.replace(repl)
            if (regInfo != null) {
                ctx.convertedCreativeTabs += regInfo
            }
            ctx.record(ctx.lineOf(repl), "Migrate 1.19.2 new CreativeModeTab(...) to CreativeModeTab.builder()...build()", before, repl.toString(), RULE_CREATIVE_TABS)
        }

        // Strip deleted 1.20.1 CreativeModeTab#setEnchantmentCategories(...)
        val tabTargetIdx = ctx.sdkContext.targetIndex
        if (tabTargetIdx != null && tabTargetIdx.findMethodByArity("net.minecraft.world.item.CreativeModeTab", "setEnchantmentCategories", 1).isEmpty()) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "setEnchantmentCategories") continue
                val scope = mc.scope.orElse(null) ?: continue
                val scopeStr = scope.toString()
                val isTab = resolveExprType(scope, ctx) == "net.minecraft.world.item.CreativeModeTab" ||
                    scopeStr.startsWith("CreativeModeTab.builder()")
                if (!isTab) continue
                val before = mc.toString()
                val stripped = scope.clone()
                mc.replace(stripped)
                ctx.record(ctx.lineOf(stripped), "Strip deleted 1.20.1 CreativeModeTab#setEnchantmentCategories(...)", before, stripped.toString(), RULE_CREATIVE_TABS)
            }
        }

        // Remove .tab(...) from Item.Properties chains; record item -> tab expressions ONLY for provable RegistryObject/DeferredRegister/forwarder registrations
        val primaryClass = ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java).firstOrNull()
        val hasExistingTabListener = ctx.cu.findAll(MethodDeclaration::class.java).any { md ->
            md.parameters.any { it.type.asString().substringAfterLast('.') == "BuildCreativeModeTabContentsEvent" }
        }
        val itemTabs = mutableListOf<Triple<String, String, Boolean>>()
        val itemTabKeys = mutableMapOf<Pair<String, Boolean>, String>() // (canonicalKey, isKey) -> displayExpr
        val staticCapturedCalls = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MethodCallExpr, Boolean>())
        val wrappedCalls = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MethodCallExpr, Boolean>())
        val trackedTabLists = linkedMapOf<Pair<String, Boolean>, String>() // (canonicalKey, isKey) -> MODPORTER_TAB_ITEMS_N
        val trackedTabDisplay = linkedMapOf<Pair<String, Boolean>, String>() // (canonicalKey, isKey) -> displayExpr
        val pendingDirectWraps = mutableListOf<Triple<MethodCallExpr, Pair<String, Boolean>, String>>() // call, (canon,isKey), displayExpr
        val pendingDirectVoidForwarders = mutableListOf<Triple<MethodCallExpr, ItemRegisterForwarder, Triple<String, Boolean, String>>>()

        fun ensureTrackerField(canonicalTab: String, isKey: Boolean, displayExpr: String): String {
            val k = canonicalTab to isKey
            trackedTabLists[k]?.let { return it }
            val name = "MODPORTER_TAB_ITEMS_${trackedTabLists.size}"
            trackedTabLists[k] = name
            trackedTabDisplay.putIfAbsent(k, displayExpr)
            return name
        }

        fun enclosingTabConflict(boundary: Node, expectedCanon: String, expectedIsKey: Boolean, primary: ClassOrInterfaceDeclaration?): Boolean {
            val tabs = boundary.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "tab" && it.arguments.size == 1 }
            if (tabs.size <= 1) return false
            for (other in tabs) {
                val enc = other.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val qOther = qualifyTabExpr(other.arguments[0], enc, primary, ctx, forCrossClassUse = true) ?: return true
                if (qOther.first != expectedCanon || qOther.second != expectedIsKey) return true
            }
            return false
        }

        val mcList = ctx.cu.findAll(MethodCallExpr::class.java).toList()
        val tabsToStrip = mutableListOf<MethodCallExpr>()
        for (mc in mcList) {
            if (mc.nameAsString != "tab" || mc.arguments.size != 1) continue
            val scope = mc.scope.orElse(null) ?: continue
            val scopeType = resolveExprType(scope, ctx)
            val enclosingCls = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            val inItemSubclass = enclosingCls != null && isSubtypeOf(typeFqn(ctx.cu, enclosingCls), "net.minecraft.world.item.Item", ctx)
            val scopeIsParamProps = inItemSubclass && scope is NameExpr &&
                mc.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java)
                    .map { c -> c.parameters.any { p -> p.nameAsString == scope.nameAsString && p.type.asString().substringAfterLast('.') == "Properties" } }
                    .orElse(false)
            val looksLikeItemProps = (scopeType != null && ("Item\$Properties" in scopeType || "Item.Properties" in scopeType)) ||
                scopeIsParamProps ||
                "Item.Properties" in mc.toString() ||
                mc.findAncestor(FieldDeclaration::class.java).map { fd ->
                    val ts = fd.elementType.asString()
                    "RegistryObject<Item>" in ts || "RegistryObject<BlockItem>" in ts || "Item>" in ts
                }.orElse(false)
            if (!looksLikeItemProps) continue
            val localTab = qualifyTabExpr(mc.arguments[0], enclosingCls, primaryClass, ctx, forCrossClassUse = false)
            val canonTab = qualifyTabExpr(mc.arguments[0], enclosingCls, primaryClass, ctx, forCrossClassUse = true)
            val targetFields = collectTabTargetFields(mc, primaryClass)
            if (targetFields.isNotEmpty() && localTab != null && canonTab != null) {
                val (qualifiedTab, isKey) = localTab
                val canonKey = canonTab.first to isKey
                itemTabKeys.putIfAbsent(canonKey, qualifiedTab)
                targetFields.forEach { targetField ->
                    val entry = Triple(canonTab.first, targetField, isKey)
                    if (entry !in itemTabs) {
                        itemTabs += entry
                    }
                }
                // Record static-field-captured call so Pattern B/C won't duplicate it
                val directFieldDecl = mc.findAncestor(FieldDeclaration::class.java).orElse(null)
                if (directFieldDecl != null) {
                    val elemType = directFieldDecl.elementType.asString().substringAfterLast('.')
                    if (elemType == "Properties" || elemType.endsWith("Item.Properties")) {
                        val propsVar = mc.findAncestor(VariableDeclarator::class.java).orElse(null)?.nameAsString
                        if (propsVar != null && enclosingCls != null) {
                            for (fd in enclosingCls.fields) {
                                val ts = fd.elementType.asString()
                                if ("RegistryObject<Item>" !in ts && "RegistryObject<BlockItem>" !in ts) continue
                                for (vd in fd.variables) {
                                    val init = vd.initializer.orElse(null) as? MethodCallExpr ?: continue
                                    if (init.findAll(NameExpr::class.java).any { it.nameAsString == propsVar }) {
                                        staticCapturedCalls.add(init)
                                    }
                                }
                            }
                        }
                    } else {
                        mc.findAncestor(VariableDeclarator::class.java).ifPresent { vd ->
                            (vd.initializer.orElse(null) as? MethodCallExpr)?.let { staticCapturedCalls.add(it) }
                        }
                    }
                }
            } else if (!hasExistingTabListener && targetFields.isEmpty() && primaryClass != null && localTab != null && canonTab != null) {
                // Pattern A: uncaptured DeferredRegister<...Item...>.register(name, supplier) (bare stmt, local var, map.put, etc.)
                val regCall = findEnclosingMethodCall(mc) { call ->
                    call.nameAsString == "register" &&
                        call.arguments.size == 2 &&
                        isDescendantOf(mc, call.arguments[1]) &&
                        call.scope.orElse(null)?.let { isItemDeferredRegister(it, call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null), ctx) } == true
                }
                if (regCall != null) {
                    val supArg = regCall.arguments[1]
                    if (isUnconditionalInside(mc, supArg) && !enclosingTabConflict(supArg, canonTab.first, canonTab.second, primaryClass)) {
                        pendingDirectWraps += Triple(regCall, canonTab.first to canonTab.second, localTab.first)
                    }
                } else {
                    // Pattern C (direct .tab(...) inside a proven ItemRegisterForwarder call)
                    val fwdMatch = findEnclosingForwarderCall(mc, enclosingCls, ctx)
                    if (fwdMatch != null) {
                        val (fwdCall, fwd) = fwdMatch
                        val supArg = fwdCall.arguments[fwd.supplierParamIdx]
                        if (!isStaticRegistryObjectFieldInit(fwdCall) &&
                            isUnconditionalInside(mc, supArg) &&
                            !enclosingTabConflict(supArg, canonTab.first, canonTab.second, primaryClass)
                        ) {
                            if (fwd.returnsRegistryObject) {
                                pendingDirectWraps += Triple(fwdCall, canonTab.first to canonTab.second, localTab.first)
                            } else {
                                pendingDirectVoidForwarders += Triple(fwdCall, fwd, Triple(canonTab.first, canonTab.second, localTab.first))
                            }
                        }
                    }
                }
            }
            tabsToStrip += mc
        }

        // Strip collected .tab(...) calls deepest-first so chained .tab(A).tab(B) removes every call cleanly
        fun astDepth(n: Node): Int {
            var d = 0
            var c: Node? = n.parentNode.orElse(null)
            while (c != null) {
                d++
                c = c.parentNode.orElse(null)
            }
            return d
        }
        for (mc in tabsToStrip.sortedByDescending(::astDepth)) {
            val scope = mc.scope.orElse(null) ?: continue
            val before = mc.toString()
            val stripped = scope.clone()
            mc.replace(stripped)
            ctx.record(ctx.lineOf(stripped), "Remove deprecated Item.Properties#tab(...) for 1.20.1 BuildCreativeModeTabContentsEvent", before, stripped.toString(), RULE_CREATIVE_TABS)
        }

        // Apply Pattern A & direct Pattern C wraps (only when no existing listener prevents wiring)
        if (!hasExistingTabListener && primaryClass != null) {
            for ((call, tabKey, displayExpr) in pendingDirectWraps) {
                if (call in staticCapturedCalls || !wrappedCalls.add(call)) continue
                if (call.parentNode.isEmpty) continue
                val listName = ensureTrackerField(tabKey.first, tabKey.second, displayExpr)
                val before = call.toString()
                val wrapped = StaticJavaParser.parseExpression<Expression>("modporterTrackTabItem($listName, $before)")
                call.replace(wrapped)
                ctx.record(ctx.lineOf(wrapped), "Track registered item for 1.20.1 BuildCreativeModeTabContentsEvent ($displayExpr)", before, wrapped.toString(), RULE_CREATIVE_TABS)
            }
            for ((fwdCall, fwd, tabTriple) in pendingDirectVoidForwarders) {
                if (fwdCall in staticCapturedCalls || !wrappedCalls.add(fwdCall)) continue
                if (fwdCall.parentNode.isEmpty) continue
                val listName = ensureTrackerField(tabTriple.first, tabTriple.second, tabTriple.third)
                ctx.pendingVoidForwarderRewrites += PendingVoidForwarderRewrite(fwdCall, fwd, listName, ctx)
            }

            // Pattern B/C: scan for calls to DeferredRegister<Item>.register or ItemRegisterForwarder whose supplier uses a proven PropsTabHelper or PropsTabField
            if (ctx.propsTabHelpers.isNotEmpty() || ctx.propsTabFields.isNotEmpty()) {
                for (call in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (call in staticCapturedCalls || call in wrappedCalls) continue
                    if (call.parentNode.isEmpty) continue
                    if (isStaticRegistryObjectFieldInit(call)) continue
                    val encCls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val fwd = resolveItemRegisterForwarder(call, encCls, ctx)
                    val isDirectItemReg = fwd == null &&
                        call.nameAsString == "register" &&
                        call.arguments.size == 2 &&
                        call.scope.orElse(null)?.let { isItemDeferredRegister(it, encCls, ctx) } == true
                    if (fwd == null && !isDirectItemReg) continue
                    val supArg = if (fwd != null) call.arguments[fwd.supplierParamIdx] else call.arguments[1]
                    val binding = resolveUniqueUnconditionalPropsTabBinding(supArg, encCls, primaryClass, ctx) ?: continue
                    // If the supplier itself had a conflicting .tab(...) stripped earlier, it would already be in wrappedCalls/pendingDirectWraps;
                    // still skip if any earlier direct wrap targeted this call.
                    val listName = ensureTrackerField(binding.fqnTabExpr, binding.isKey, binding.localTabExpr)
                    if (fwd != null && !fwd.returnsRegistryObject) {
                        wrappedCalls.add(call)
                        ctx.pendingVoidForwarderRewrites += PendingVoidForwarderRewrite(call, fwd, listName, ctx)
                    } else {
                        wrappedCalls.add(call)
                        val before = call.toString()
                        val wrapped = StaticJavaParser.parseExpression<Expression>("modporterTrackTabItem($listName, $before)")
                        call.replace(wrapped)
                        ctx.record(ctx.lineOf(wrapped), "Track registered item via properties helper/field for 1.20.1 BuildCreativeModeTabContentsEvent (${binding.localTabExpr})", before, wrapped.toString(), RULE_CREATIVE_TABS)
                    }
                }
            }
        }

        // Emit MODPORTER_TAB_ITEMS_N fields (at index 0 so static initializers see them non-null!) and modporterTrackTabItem helper
        val hasTrackedLists = trackedTabLists.isNotEmpty()
        if (hasTrackedLists && primaryClass != null && !hasExistingTabListener) {
            ensureTrackItemHelperOnClass(primaryClass)
            val entries = trackedTabLists.entries.toList().asReversed()
            for ((_, listName) in entries) {
                val alreadyHasField = primaryClass.fields.any { fd -> fd.variables.any { it.nameAsString == listName } }
                if (!alreadyHasField) {
                    val fieldDecl = StaticJavaParser.parseBodyDeclaration(
                        "private static final java.util.List<net.minecraftforge.registries.RegistryObject<? extends net.minecraft.world.item.Item>> $listName = new java.util.ArrayList<>();"
                    )
                    primaryClass.members.add(0, fieldDecl)
                }
            }
        }

        // If this class owns static RegistryObject<Item> fields or tracked tab lists whose .tab(...) used CreativeModeTabs.* or custom tab
        if ((itemTabs.isNotEmpty() || hasTrackedLists) && primaryClass != null && !hasExistingTabListener) {
            val hasCtorToWire = primaryClass.constructors.any { ctor ->
                findModBusExprInConstructor(ctor) != null || "FMLJavaModLoadingContext.get().getModEventBus()" in ctor.body.toString()
            }
            val staticByTab = itemTabs.groupBy({ it.first to it.third }, { it.second })
            val allTabKeys = (staticByTab.keys + trackedTabLists.keys).distinct()
            val sb = StringBuilder()
            for ((idx, tabKeyPair) in allTabKeys.withIndex()) {
                val (canonTab, isKey) = tabKeyPair
                val tabExpr = itemTabKeys[tabKeyPair] ?: trackedTabDisplay[tabKeyPair] ?: canonTab
                if (idx > 0) sb.append(" else ")
                val cmp = if (isKey) "event.getTabKey() == $tabExpr" else "event.getTab() == $tabExpr"
                sb.append("if (").append(cmp).append(") {\n")
                for (fieldName in staticByTab[tabKeyPair].orEmpty().distinct()) {
                    sb.append("    event.accept(").append(fieldName).append(");\n")
                }
                val listName = trackedTabLists[tabKeyPair]
                if (listName != null) {
                    sb.append("    for (net.minecraftforge.registries.RegistryObject<? extends net.minecraft.world.item.Item> _mpItem : ")
                        .append(listName)
                        .append(") {\n")
                    sb.append("        event.accept(_mpItem.get());\n")
                    sb.append("    }\n")
                }
                sb.append("}")
            }
            val visibility = if (hasCtorToWire) "private" else "public"
            val listenerMethod = StaticJavaParser.parseMethodDeclaration(
                "$visibility static void addCreativeTabContents(BuildCreativeModeTabContentsEvent event) {\n$sb\n}"
            )
            primaryClass.addMember(listenerMethod)
            ctx.addImport("net.minecraftforge.event.BuildCreativeModeTabContentsEvent")
            var wiredLocally = false
            for (ctor in primaryClass.constructors) {
                val ctorText = ctor.body.toString()
                val busExpr = findModBusExprInConstructor(ctor)
                if (busExpr != null) {
                    ctor.body.addStatement(StaticJavaParser.parseStatement("$busExpr.addListener(${primaryClass.nameAsString}::addCreativeTabContents);"))
                    wiredLocally = true
                    break
                } else if ("FMLJavaModLoadingContext.get().getModEventBus()" in ctorText) {
                    ctor.body.addStatement(StaticJavaParser.parseStatement("FMLJavaModLoadingContext.get().getModEventBus().addListener(${primaryClass.nameAsString}::addCreativeTabContents);"))
                    wiredLocally = true
                    break
                }
            }
            if (!wiredLocally) {
                ctx.pendingCustomItemTabs += Triple("${typeFqn(ctx.cu, primaryClass)}::addCreativeTabContents", "", false)
            }
            ctx.record(
                ctx.lineOf(primaryClass),
                "Add BuildCreativeModeTabContentsEvent subscriber for migrated Item.Properties#tab items",
                "",
                "addCreativeTabContents",
                RULE_CREATIVE_TABS,
            )
        }

        if (hasCreativeModeTabImport && usedCreativeModeTabs) {
            val stillUsesCreativeModeTab = ctx.cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "CreativeModeTab" } ||
                ctx.cu.findAll(ObjectCreationExpr::class.java).any { it.type.nameAsString == "CreativeModeTab" } ||
                ctx.cu.findAll(FieldAccessExpr::class.java).any { it.scope.toString().endsWith("CreativeModeTab") }
            if (!stillUsesCreativeModeTab) {
                ctx.removeImport("net.minecraft.world.item.CreativeModeTab")
            }
        }
    }

    private fun rewriteSoundEventAndRegistries(ctx: FileRewriteContext) {
        // 1. new SoundEvent(rl) -> SoundEvent.createVariableRangeEvent(rl)
        for (oce in ctx.cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.type.nameAsString != "SoundEvent" || oce.arguments.size != 1 || oce.anonymousClassBody.isPresent) continue
            val resolved = resolveTypeName(oce.type.nameWithScope, ctx)
            if (resolved != null && resolved != "net.minecraft.sounds.SoundEvent") continue
            val before = oce.toString()
            val call = MethodCallExpr(NameExpr("SoundEvent"), "createVariableRangeEvent", com.github.javaparser.ast.NodeList(oce.arguments[0].clone()))
            oce.replace(call)
            ctx.record(ctx.lineOf(call), "Migrate new SoundEvent(rl) to SoundEvent.createVariableRangeEvent(rl)", before, call.toString(), RULE_SOUND_AND_REGISTRIES)
        }

        // 1b. SoundEvent.CODEC -> SoundEvent.DIRECT_CODEC when target SDK added DIRECT_CODEC
        val targetIndexForSound = ctx.sdkContext.targetIndex
        val sourceIndexForSound = ctx.sdkContext.sourceIndex
        if (targetIndexForSound != null &&
            targetIndexForSound.findField("net.minecraft.sounds.SoundEvent", "DIRECT_CODEC") != null &&
            sourceIndexForSound?.findField("net.minecraft.sounds.SoundEvent", "DIRECT_CODEC") == null
        ) {
            for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "CODEC") continue
                val sc = fa.scope.toString()
                val isSoundEvent = sc == "net.minecraft.sounds.SoundEvent" ||
                    (sc == "SoundEvent" && ctx.impMap["SoundEvent"] == "net.minecraft.sounds.SoundEvent") ||
                    resolveExprType(fa.scope, ctx) == "net.minecraft.sounds.SoundEvent"
                if (!isSoundEvent) continue
                val before = fa.toString()
                fa.setName("DIRECT_CODEC")
                ctx.record(ctx.lineOf(fa), "Migrate SoundEvent.CODEC to 1.20.1 SoundEvent.DIRECT_CODEC", before, fa.toString(), RULE_SOUND_AND_REGISTRIES)
            }
        }

        // 2. Registry.<FIELD> -> BuiltInRegistries.<FIELD> or Registries.<KEY> (verified against 1.20.1 SDK index)
        val targetIdx = ctx.sdkContext.targetIndex
        if (ctx.impMap["Registry"] == "net.minecraft.core.Registry" || "net.minecraft.core.Registry" in ctx.cu.toString()) {
            var keepRegistryImport = false
            for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
                val scopeStr = fa.scope.toString()
                if (scopeStr != "Registry" && scopeStr != "net.minecraft.core.Registry") continue
                val fieldName = fa.nameAsString
                val legacyBuiltInAlias = when (fieldName) {
                    "STRUCTURE_TYPES" -> "STRUCTURE_TYPE"
                    "PLACEMENT_MODIFIERS" -> "PLACEMENT_MODIFIER_TYPE"
                    else -> null
                }
                val inBuiltIn = targetIdx?.findField("net.minecraft.core.registries.BuiltInRegistries", fieldName) != null
                val inBuiltInAlias = legacyBuiltInAlias != null &&
                    targetIdx?.findField("net.minecraft.core.registries.BuiltInRegistries", legacyBuiltInAlias) != null
                val keyName = when (fieldName) {
                    "LOOT_ITEM_REGISTRY" -> "LOOT_CONDITION_TYPE"
                    else -> fieldName.removeSuffix("_REGISTRY")
                }
                val inRegistries = fieldName.endsWith("_REGISTRY") && targetIdx?.findField("net.minecraft.core.registries.Registries", keyName) != null
                when {
                    inBuiltIn -> {
                        val before = fa.toString()
                        val repl = FieldAccessExpr(NameExpr("BuiltInRegistries"), fieldName)
                        fa.replace(repl)
                        ctx.addImport("net.minecraft.core.registries.BuiltInRegistries")
                        ctx.record(ctx.lineOf(repl), "Migrate Registry.$fieldName to BuiltInRegistries.$fieldName", before, repl.toString(), RULE_SOUND_AND_REGISTRIES)
                    }
                    inBuiltInAlias && legacyBuiltInAlias != null -> {
                        val before = fa.toString()
                        val repl = FieldAccessExpr(NameExpr("BuiltInRegistries"), legacyBuiltInAlias)
                        fa.replace(repl)
                        ctx.addImport("net.minecraft.core.registries.BuiltInRegistries")
                        ctx.record(ctx.lineOf(repl), "Migrate Registry.$fieldName to BuiltInRegistries.$legacyBuiltInAlias", before, repl.toString(), RULE_SOUND_AND_REGISTRIES)
                    }
                    inRegistries -> {
                        val before = fa.toString()
                        val repl = FieldAccessExpr(NameExpr("Registries"), keyName)
                        fa.replace(repl)
                        ctx.addImport("net.minecraft.core.registries.Registries")
                        ctx.record(ctx.lineOf(repl), "Migrate Registry.$fieldName to Registries.$keyName", before, repl.toString(), RULE_SOUND_AND_REGISTRIES)
                    }
                    else -> keepRegistryImport = true
                }
            }
            if (!keepRegistryImport && ctx.cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "Registry" } &&
                ctx.cu.findAll(FieldAccessExpr::class.java).none { it.scope.toString() == "Registry" } &&
                ctx.cu.findAll(MethodCallExpr::class.java).none { it.scope.orElse(null)?.toString() == "Registry" }
            ) {
                ctx.removeImport("net.minecraft.core.Registry")
            }
        }
    }

    private fun rewriteDamageSources(ctx: FileRewriteContext) {
        val dmgTargetIdx = ctx.sdkContext.targetIndex
        // 0. Rewrite `source == DamageSource.ON_FIRE` / `source != DamageSource.MAGIC` -> `source.is(DamageTypes.ON_FIRE)` / `!source.is(DamageTypes.MAGIC)`
        val hasDamageSourceIsKey = dmgTargetIdx == null ||
            dmgTargetIdx.findMethod("net.minecraft.world.damagesource.DamageSource", "is", "(Lnet/minecraft/resources/ResourceKey;)").let { it != null } ||
            dmgTargetIdx.findMethodByArity("net.minecraft.world.damagesource.DamageSource", "is", 1).isNotEmpty()
        if (hasDamageSourceIsKey) {
            for (be in ctx.cu.findAll(BinaryExpr::class.java).toList()) {
                if (be.operator != BinaryExpr.Operator.EQUALS && be.operator != BinaryExpr.Operator.NOT_EQUALS) continue
                val (dsField, other) = when {
                    be.right is FieldAccessExpr && (be.right as FieldAccessExpr).scope.toString().endsWith("DamageSource") ->
                        (be.right as FieldAccessExpr) to be.left
                    be.left is FieldAccessExpr && (be.left as FieldAccessExpr).scope.toString().endsWith("DamageSource") ->
                        (be.left as FieldAccessExpr) to be.right
                    else -> continue
                }
                val fieldName = dsField.nameAsString
                if (fieldName !in DAMAGE_SOURCE_STATIC_FIELDS) continue
                val hasKey = dmgTargetIdx == null || dmgTargetIdx.findField("net.minecraft.world.damagesource.DamageTypes", fieldName) != null
                if (!hasKey) continue
                val otherType = resolveExprType(other, ctx)
                if (otherType != null && !isSubtypeOf(otherType, "net.minecraft.world.damagesource.DamageSource", ctx)) continue
                val before = be.toString()
                val neg = if (be.operator == BinaryExpr.Operator.NOT_EQUALS) "!" else ""
                ctx.addImport("net.minecraft.world.damagesource.DamageTypes")
                val repl = StaticJavaParser.parseExpression<Expression>("$neg$other.is(DamageTypes.$fieldName)")
                be.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate DamageSource.$fieldName equality check to DamageTypes.$fieldName", before, repl.toString(), RULE_DAMAGE_SOURCES)
            }
        }

        // 1. DamageSource static fields/factories inside an expression where a Level or Entity source can be inferred (e.g. entity.hurt(DamageSource.GENERIC, amt))
        for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (!fa.scope.toString().endsWith("DamageSource")) continue
            val factoryCall = DAMAGE_SOURCE_STATIC_FIELDS[fa.nameAsString] ?: continue
            val ownerExpr = inferDamageSourcesOwner(fa, ctx) ?: continue
            val safeOwner = wrapDamageSourcesReceiver(ownerExpr)
            val before = fa.toString()
            val replacement = StaticJavaParser.parseExpression<Expression>("$safeOwner.damageSources().$factoryCall")
            fa.replace(replacement)
            ctx.record(ctx.lineOf(replacement), "Migrate DamageSource.${fa.nameAsString} to damageSources().$factoryCall", before, replacement.toString(), RULE_DAMAGE_SOURCES)
        }

        val remapExplosionEntity = dmgTargetIdx != null &&
            dmgTargetIdx.findMethod("net.minecraft.world.damagesource.DamageSources", "explosion", "(Lnet/minecraft/world/entity/LivingEntity;)") == null &&
            dmgTargetIdx.findMethod("net.minecraft.world.damagesource.DamageSources", "explosion", "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity;)") != null
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            val scope = mc.scope.orElse(null)?.toString() ?: continue
            if (!scope.endsWith("DamageSource")) continue
            val method = DAMAGE_SOURCE_STATIC_METHODS[mc.nameAsString] ?: continue
            val ownerExpr = inferDamageSourcesOwner(mc, ctx) ?: continue
            val safeOwner = wrapDamageSourcesReceiver(ownerExpr)
            val before = mc.toString()
            val argsText = if (remapExplosionEntity && mc.nameAsString == "explosion" && mc.arguments.size == 1) {
                val arg0Type = resolveExprType(mc.arguments[0], ctx)
                if (arg0Type != null &&
                    isSubtypeOf(arg0Type, "net.minecraft.world.entity.Entity", ctx) &&
                    !arg0Type.endsWith(".Explosion")
                ) {
                    "null, ${mc.arguments[0]}"
                } else {
                    mc.arguments.joinToString(", ") { it.toString() }
                }
            } else {
                mc.arguments.joinToString(", ") { it.toString() }
            }
            val replacement = StaticJavaParser.parseExpression<Expression>("$safeOwner.damageSources().$method($argsText)")
            mc.replace(replacement)
            ctx.record(ctx.lineOf(replacement), "Migrate DamageSource.${mc.nameAsString}(...) to damageSources().$method(...)", before, replacement.toString(), RULE_DAMAGE_SOURCES)
        }

        // 2. Boolean flag methods on DamageSource -> DamageTypeTags checks
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.arguments.isNotEmpty()) continue
            val tagName = DAMAGE_SOURCE_FLAG_TAGS[mc.nameAsString] ?: continue
            val recv = mc.scope.orElse(null) ?: continue
            val recvType = resolveExprType(recv, ctx) ?: continue
            if (!isSubtypeOf(recvType, "net.minecraft.world.damagesource.DamageSource", ctx)) continue
            val before = mc.toString()
            ctx.addImport("net.minecraft.tags.DamageTypeTags")
            val replacement = StaticJavaParser.parseExpression<Expression>("$recv.is(DamageTypeTags.$tagName)")
            mc.replace(replacement)
            ctx.record(ctx.lineOf(replacement), "Migrate DamageSource#${mc.nameAsString}() to DamageTypeTags.$tagName", before, replacement.toString(), RULE_DAMAGE_SOURCES)
        }
    }

    private fun wrapDamageSourcesReceiver(ownerExpr: String): String {
        val parsed = runCatching { StaticJavaParser.parseExpression<Expression>(ownerExpr) }.getOrNull()
        return when (parsed) {
            is CastExpr, is com.github.javaparser.ast.expr.ConditionalExpr, is BinaryExpr, is AssignExpr -> "($ownerExpr)"
            else -> ownerExpr
        }
    }

    private fun inferDamageSourcesOwner(node: Expression, ctx: FileRewriteContext): String? {
        // Case A: direct argument to <entity>.hurt(DamageSource.X, ...)
        val parent = node.parentNode.orElse(null)
        if (parent is MethodCallExpr && parent.nameAsString == "hurt") {
            val recv = parent.scope.orElse(null)
            if (recv != null) return recv.toString()
            val enclosingClass = node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            if (enclosingClass != null && isSubtypeOf(typeFqn(ctx.cu, enclosingClass), "net.minecraft.world.entity.Entity", ctx)) {
                return "this"
            }
        }
        // Case A2: DamageSource.<factory>(entityArg, ...) where arg0 resolves to Entity (e.g. inside an AI Goal)
        if (node is MethodCallExpr && node.arguments.isNotEmpty()) {
            val arg0 = node.arguments[0]
            val arg0Type = resolveExprType(arg0, ctx)
            if (arg0Type != null && isSubtypeOf(arg0Type, "net.minecraft.world.entity.Entity", ctx)) {
                return arg0.toString()
            }
        }
        // Case B: check enclosing method parameters for Entity or Level
        val method = node.findAncestor(MethodDeclaration::class.java).orElse(null)
        if (method != null) {
            for (param in method.parameters) {
                val pt = resolveTypeName(param.type.asString(), ctx) ?: continue
                if (isSubtypeOf(pt, "net.minecraft.world.level.Level", ctx) || isSubtypeOf(pt, "net.minecraft.world.entity.Entity", ctx)) {
                    return param.nameAsString
                }
            }
        }
        val td = node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
        if (td != null) {
            val clsFqn = typeFqn(ctx.cu, td)
            if (isSubtypeOf(clsFqn, "net.minecraft.world.entity.Entity", ctx)) return "this"
            if (isSubtypeOf(clsFqn, "net.minecraft.world.level.block.entity.BlockEntity", ctx)) return "level"
        }
        return null
    }

    internal fun isGuiClassFqn(fqn: String, ctx: FileRewriteContext): Boolean =
        isSubtypeOf(fqn, "net.minecraft.client.gui.screens.Screen", ctx) ||
            isSubtypeOf(fqn, "net.minecraft.client.gui.components.AbstractWidget", ctx) ||
            isSubtypeOf(fqn, "net.minecraft.client.gui.components.AbstractSelectionList", ctx) ||
            isSubtypeOf(fqn, "net.minecraft.client.gui.components.AbstractSelectionList\$Entry", ctx) ||
            isSubtypeOf(fqn, "net.minecraft.client.gui.GuiComponent", ctx)

    internal fun isScreenOrGuiReceiver(scopeExpr: Expression, ctx: FileRewriteContext): Boolean {
        val t = resolveExprType(scopeExpr, ctx) ?: return false
        return isSubtypeOf(t, "net.minecraft.client.gui.screens.Screen", ctx) ||
            isSubtypeOf(t, "net.minecraft.client.gui.GuiComponent", ctx)
    }

    private fun isLocalDirectGuiDrawMethod(
        md: MethodDeclaration,
        inGuiClass: Boolean,
        pIdx: Int,
        ctx: FileRewriteContext,
    ): Boolean {
        if (md.parameters.size <= pIdx) return false
        val pName = md.parameters[pIdx].nameAsString
        return md.findAll(MethodCallExpr::class.java).any { call ->
            val n = call.nameAsString
            val scopeExpr = call.scope.orElse(null)
            val scopeStr = scopeExpr?.toString()
            val isScreenOrGuiScope = scopeExpr != null && isScreenOrGuiReceiver(scopeExpr, ctx)
            when {
                (scopeStr == "GuiComponent" || scopeStr == "net.minecraft.client.gui.GuiComponent" || scopeStr == "Screen" || isScreenOrGuiScope) &&
                    call.arguments.firstOrNull()?.toString() == pName &&
                    n in setOf("blit", "fill", "fillGradient", "drawString", "drawCenteredString", "hLine", "vLine", "renderTooltip", "renderToolTip", "renderComponentTooltip") -> true
                (n == "draw" || n == "drawShadow") &&
                    call.arguments.size == 5 &&
                    call.arguments[0].toString() == pName &&
                    scopeExpr != null &&
                    (scopeStr == "font" || scopeStr?.endsWith(".font") == true || resolveExprType(scopeExpr, ctx) == "net.minecraft.client.gui.Font") -> true
                scopeStr == pName && n in setOf("blit", "fill", "fillGradient", "drawString", "drawCenteredString", "hLine", "vLine", "renderItem", "renderFakeItem", "renderItemDecorations", "renderTooltip", "renderToolTip", "renderComponentTooltip") -> true
                inGuiClass && (scopeStr == null || scopeStr == "this" || scopeStr == "super") &&
                    call.arguments.firstOrNull()?.toString() == pName &&
                    n in GUI_DRAW_HELPER_NAMES -> true
                else -> false
            }
        }
    }

    private fun rewriteGuiGraphicsAndWidgets(ctx: FileRewriteContext) {
        val migratedMethods = linkedSetOf<MethodDeclaration>()
        val localMigratedGfxScopes = mutableListOf<Triple<MethodDeclaration, ClassOrInterfaceDeclaration, String>>()
        // 1. Update GUI / cross-class PoseStack -> GuiGraphics methods (project-wide fixpoint + single-file fallback)
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val ownerFqn = typeFqn(ctx.cu, td)
            val inGuiClass = isGuiClassFqn(ownerFqn, ctx)
            val isWidget = isSubtypeOf(ownerFqn, "net.minecraft.client.gui.components.AbstractWidget", ctx)
            for (md in td.methods) {
                val targetParamIdx: Int? = ctx.guiGraphicsTargets[Triple(ownerFqn, md.nameAsString, md.parameters.size)]
                    ?: run {
                        val knownIdx = GUI_GRAPHICS_SCREEN_METHODS[md.nameAsString]
                        val matchesGuiRenderArity = md.nameAsString != "render" ||
                            md.parameters.size == 4 ||
                            (md.parameters.size == 10 && isSubtypeOf(ownerFqn, "net.minecraft.client.gui.components.AbstractSelectionList\$Entry", ctx))
                        val inRenderLayer = isSubtypeOf(ownerFqn, "net.minecraft.client.renderer.entity.layers.RenderLayer", ctx)
                        if (knownIdx != null && matchesGuiRenderArity && !inRenderLayer && md.parameters.size > knownIdx &&
                            md.parameters[knownIdx].type.asString().substringAfterLast('.') == "PoseStack" &&
                            (inGuiClass || md.annotations.any { it.nameAsString == "Override" })
                        ) {
                            knownIdx
                        } else {
                            md.parameters.indexOfFirst { it.type.asString().substringAfterLast('.') == "PoseStack" }
                                .takeIf { it >= 0 && isLocalDirectGuiDrawMethod(md, inGuiClass, it, ctx) }
                        }
                    }
                if (targetParamIdx != null && md.parameters.size > targetParamIdx &&
                    md.parameters[targetParamIdx].type.asString().substringAfterLast('.') == "PoseStack"
                ) {
                    val param = md.parameters[targetParamIdx]
                    val pName = param.nameAsString
                    val beforeSig = md.declarationAsString
                    param.setType("GuiGraphics")
                    ctx.addImport("net.minecraft.client.gui.GuiGraphics")
                    val isAbstractWidgetOverride = md.nameAsString == "renderButton" &&
                        isWidget &&
                        md.parameters.size == 4 &&
                        !md.isPrivate
                    if (isAbstractWidgetOverride) {
                        md.setName("renderWidget")
                    }
                    md.body.ifPresent { body -> rewriteGuiGraphicsBodyCalls(body, pName, td, md, ctx) }
                    migratedMethods += md
                    ctx.record(ctx.lineOf(md), "Migrate ${md.nameAsString}(PoseStack -> GuiGraphics) for 1.20.1", beforeSig, md.declarationAsString, RULE_GUI_GRAPHICS)
                }
            }

            // Remove deleted AbstractWidget @Override annotations (renderBg(4) and renderToolTip(3)),
            // rename updateNarration -> updateWidgetNarration, and fix super.renderButton / abstract super.renderWidget
            if (isWidget) {
                val directSuper = td.extendedTypes.firstOrNull()?.let { resolveTypeName(it.nameWithScope, ctx) }
                for (md in td.methods) {
                    if ((md.nameAsString == "renderBg" && md.parameters.size == 4) ||
                        (md.nameAsString == "renderToolTip" && md.parameters.size == 3)
                    ) {
                        val ov = md.annotations.firstOrNull { it.nameAsString == "Override" }
                        if (ov != null) {
                            val decl = md.declarationAsString
                            ov.remove()
                            ctx.record(ctx.lineOf(md), "Remove @Override from deleted 1.20.1 AbstractWidget#${md.nameAsString}", "@Override $decl", decl, RULE_GUI_GRAPHICS)
                        }
                    }
                    if (md.nameAsString == "updateNarration" && md.parameters.size == 1 &&
                        md.parameters[0].type.asString().substringAfterLast('.') == "NarrationElementOutput"
                    ) {
                        val beforeSig = md.declarationAsString
                        md.setName("updateWidgetNarration")
                        md.body.ifPresent { body ->
                            for (sc in body.findAll(MethodCallExpr::class.java)) {
                                if (sc.nameAsString == "updateNarration" && sc.arguments.size == 1 &&
                                    sc.scope.orElse(null)?.toString() == "super"
                                ) {
                                    sc.setName("updateWidgetNarration")
                                }
                            }
                        }
                        ctx.record(ctx.lineOf(md), "Migrate AbstractWidget#updateNarration to updateWidgetNarration", beforeSig, md.declarationAsString, RULE_GUI_GRAPHICS)
                    }
                    md.body.ifPresent { body ->
                        for (stmt in body.findAll(ExpressionStmt::class.java).toList()) {
                            val sc = stmt.expression as? MethodCallExpr ?: continue
                            if (sc.scope.orElse(null)?.toString() != "super" || sc.arguments.size != 4) continue
                            if (sc.nameAsString == "renderButton" || sc.nameAsString == "renderWidget") {
                                if (directSuper == "net.minecraft.client.gui.components.AbstractWidget") {
                                    val before = stmt.toString().trim()
                                    stmt.remove()
                                    ctx.record(ctx.lineOf(stmt), "Remove abstract super.${sc.nameAsString}(...) call in direct AbstractWidget subclass", before, "", RULE_GUI_GRAPHICS)
                                } else if (sc.nameAsString == "renderButton") {
                                    val before = sc.toString()
                                    sc.setName("renderWidget")
                                    ctx.record(ctx.lineOf(sc), "Rename super.renderButton(...) to super.renderWidget(...)", before, sc.toString(), RULE_GUI_GRAPHICS)
                                }
                            }
                        }
                    }
                }
            }

            // In 1.20.1 AbstractWidget#renderWidget is abstract; if an abstract direct subclass completely replaces
            // render(...) without calling super.render(...), provide an empty renderWidget override for its subclasses.
            if (isWidget && td.isAbstract && !td.isInterface) {
                val directSuper = td.extendedTypes.firstOrNull()?.let { resolveTypeName(it.nameWithScope, ctx) }
                if (directSuper == "net.minecraft.client.gui.components.AbstractWidget") {
                    val renderMd = td.methods.firstOrNull { m ->
                        m.nameAsString == "render" && m.parameters.size == 4 &&
                            m.parameters[0].type.asString().substringAfterLast('.') in setOf("GuiGraphics", "PoseStack")
                    }
                    val callsSuperRender = renderMd?.body?.map { b ->
                        b.findAll(MethodCallExpr::class.java).any { sc ->
                            sc.scope.orElse(null)?.toString() == "super" && sc.nameAsString == "render"
                        }
                    }?.orElse(true) ?: true
                    val hasRenderWidget = td.methods.any { m ->
                        m.nameAsString in setOf("renderWidget", "renderButton") && m.parameters.size == 4
                    }
                    if (renderMd != null && !callsSuperRender && !hasRenderWidget) {
                        ctx.addImport("net.minecraft.client.gui.GuiGraphics")
                        val stub = StaticJavaParser.parseMethodDeclaration(
                            "@Override protected void renderWidget(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {}"
                        )
                        td.addMember(stub)
                        ctx.record(
                            ctx.lineOf(stub),
                            "Add empty renderWidget override for abstract AbstractWidget subclass replacing render()",
                            "",
                            stub.declarationAsString,
                            RULE_GUI_GRAPHICS,
                        )
                    }
                }
            }

            // EditBox subclasses: unqualified setFocus(boolean) -> setFocused(boolean)
            if (isSubtypeOf(ownerFqn, "net.minecraft.client.gui.components.EditBox", ctx)) {
                for (mc in td.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null)?.toString()
                    if (mc.nameAsString == "setFocus" && mc.arguments.size == 1 && (sc == null || sc == "this" || sc == "super")) {
                        val before = mc.toString()
                        mc.setName("setFocused")
                        ctx.record(ctx.lineOf(mc), "Migrate EditBox#setFocus(boolean) to setFocused(boolean)", before, mc.toString(), RULE_GUI_GRAPHICS)
                    }
                }
            }

            // AbstractWidget subclasses: deleted onFocusedChanged(boolean) -> setFocused(boolean)
            val tIdx = ctx.sdkContext.targetIndex
            if (isWidget && tIdx != null &&
                tIdx.findMethodByArity("net.minecraft.client.gui.components.AbstractWidget", "onFocusedChanged", 1).isEmpty() &&
                tIdx.findMethodByArity("net.minecraft.client.gui.components.AbstractWidget", "setFocused", 1).isNotEmpty()
            ) {
                for (md in td.methods) {
                    if (md.nameAsString == "onFocusedChanged" && md.parameters.size == 1 &&
                        md.parameters[0].type.asString() == "boolean"
                    ) {
                        val beforeSig = md.declarationAsString
                        md.setName("setFocused")
                        md.removeModifier(com.github.javaparser.ast.Modifier.Keyword.PROTECTED)
                        md.addModifier(com.github.javaparser.ast.Modifier.Keyword.PUBLIC)
                        md.body.ifPresent { body ->
                            for (sc in body.findAll(MethodCallExpr::class.java)) {
                                if (sc.nameAsString == "onFocusedChanged" && sc.arguments.size == 1 && sc.scope.orElse(null)?.toString() == "super") {
                                    sc.setName("setFocused")
                                }
                            }
                        }
                        ctx.record(ctx.lineOf(md), "Migrate deleted AbstractWidget#onFocusedChanged(boolean) override to setFocused(boolean)", beforeSig, md.declarationAsString, RULE_GUI_GRAPHICS)
                    }
                }
            }
        }

        // Handle local PoseStack vars initialized from RenderGuiOverlayEvent / ScreenEvent.Render getPoseStack() -> getGuiGraphics()
        for (md in ctx.cu.findAll(MethodDeclaration::class.java)) {
            val td = md.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            val body = md.body.orElse(null) ?: continue
            for (vd in body.findAll(VariableDeclarator::class.java).toList()) {
                if (vd.type.asString().substringAfterLast('.') != "PoseStack") continue
                val init = vd.initializer.orElse(null) as? MethodCallExpr ?: continue
                if (init.nameAsString != "getPoseStack" || init.arguments.isNotEmpty()) continue
                val recv = init.scope.orElse(null) ?: continue
                val recvType = resolveExprType(recv, ctx) ?: continue
                if (!isRenderGuiEventType(recvType, ctx)) continue
                val before = vd.toString()
                init.setName("getGuiGraphics")
                vd.setType("GuiGraphics")
                ctx.addImport("net.minecraft.client.gui.GuiGraphics")
                ctx.record(ctx.lineOf(vd), "Migrate $recv.getPoseStack() local to GuiGraphics ${vd.nameAsString}", before, vd.toString(), RULE_GUI_GRAPHICS)
                rewriteGuiGraphicsBodyCalls(body, vd.nameAsString, td, md, ctx)
                if (td != null) {
                    localMigratedGfxScopes += Triple(md, td, vd.nameAsString)
                }
            }
        }

        // Handle remaining inline event.getPoseStack() calls on RenderGuiOverlayEvent / ScreenEvent.Render
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "getPoseStack" || mc.arguments.isNotEmpty()) continue
            val recv = mc.scope.orElse(null) ?: continue
            val recvType = resolveExprType(recv, ctx) ?: continue
            if (!isRenderGuiEventType(recvType, ctx)) continue
            val parentCall = mc.parentNode.orElse(null) as? MethodCallExpr
            if (parentCall != null && (parentCall.nameAsString == "draw" || parentCall.nameAsString == "drawShadow") &&
                parentCall.arguments.size == 5 && parentCall.arguments[0] === mc
            ) {
                val fontScope = parentCall.scope.orElse(null)
                val fontScopeStr = fontScope?.toString()
                val isFont = fontScope != null && (
                    fontScopeStr == "font" || fontScopeStr?.endsWith(".font") == true ||
                        resolveExprType(fontScope, ctx) == "net.minecraft.client.gui.Font"
                    )
                if (isFont) {
                    val before = parentCall.toString()
                    val shadow = parentCall.nameAsString == "drawShadow"
                    val repl = MethodCallExpr(
                        MethodCallExpr(recv.clone(), "getGuiGraphics"),
                        "drawString",
                        NodeList.nodeList(
                            fontScope.clone(),
                            parentCall.arguments[1].clone(),
                            parentCall.arguments[2].clone(),
                            parentCall.arguments[3].clone(),
                            parentCall.arguments[4].clone(),
                            BooleanLiteralExpr(shadow),
                        ),
                    )
                    parentCall.replace(repl)
                    ctx.record(ctx.lineOf(repl), "Migrate font.${parentCall.nameAsString}($recv.getPoseStack(), ...) to getGuiGraphics().drawString(...)", before, repl.toString(), RULE_GUI_GRAPHICS)
                    continue
                }
            }
            val staticDrawMethods = setOf("blit", "fill", "fillGradient", "drawString", "drawCenteredString", "hLine", "vLine")
            if (parentCall != null && parentCall.nameAsString in staticDrawMethods && parentCall.arguments.firstOrNull() === mc) {
                val parentScope = parentCall.scope.orElse(null)
                val parentScopeStr = parentScope?.toString()
                val isGuiStatic = parentScopeStr in setOf(
                    "Screen",
                    "GuiComponent",
                    "net.minecraft.client.gui.screens.Screen",
                    "net.minecraft.client.gui.GuiComponent",
                ) || (parentScope != null && isScreenOrGuiReceiver(parentScope, ctx))
                if (isGuiStatic) {
                    val remainingArgs = parentCall.arguments.drop(1).map { it.clone() }.toMutableList()
                    var canRewrite = true
                    if (parentCall.nameAsString == "blit" && remainingArgs.size in setOf(6, 8, 9, 10)) {
                        val lastType = resolveExprType(remainingArgs.last(), ctx)
                        if (lastType == null || !lastType.endsWith("TextureAtlasSprite")) {
                            val block = parentCall.findAncestor(BlockStmt::class.java).orElse(null)
                            val md = parentCall.findAncestor(MethodDeclaration::class.java).orElse(null)
                            val td = parentCall.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                            val texExpr = if (block != null) findPrecedingShaderTexture(block, parentCall, md, td, ctx) else null
                            if (texExpr == null) {
                                canRewrite = false
                            } else {
                                remainingArgs.add(0, texExpr.clone())
                            }
                        }
                    }
                    if (canRewrite) {
                        val before = parentCall.toString()
                        val repl = MethodCallExpr(
                            MethodCallExpr(recv.clone(), "getGuiGraphics"),
                            parentCall.nameAsString,
                            NodeList(remainingArgs),
                        )
                        parentCall.replace(repl)
                        ctx.record(ctx.lineOf(repl), "Migrate ${parentScopeStr ?: ""}.${parentCall.nameAsString}($recv.getPoseStack(), ...) to getGuiGraphics().${parentCall.nameAsString}(...)", before, repl.toString(), RULE_GUI_GRAPHICS)
                        continue
                    }
                }
            }
            val passesToGuiTarget = if (parentCall != null) {
                val argIdx = parentCall.arguments.indexOfFirst { it === mc }
                if (argIdx >= 0) {
                    val pScope = parentCall.scope.orElse(null)
                    val pOwner = pScope?.let { resolveExprType(it, ctx) }
                        ?: parentCall.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { typeFqn(ctx.cu, it) }
                    pOwner != null && ctx.guiGraphicsTargets[Triple(pOwner, parentCall.nameAsString, parentCall.arguments.size)] == argIdx
                } else false
            } else false
            val before = mc.toString()
            mc.setName("getGuiGraphics")
            if (passesToGuiTarget) {
                ctx.record(ctx.lineOf(mc), "Migrate inline event.getPoseStack() argument to getGuiGraphics()", before, mc.toString(), RULE_GUI_GRAPHICS)
            } else {
                val wrapped = MethodCallExpr(mc.clone(), "pose")
                mc.replace(wrapped)
                ctx.record(ctx.lineOf(wrapped), "Migrate inline event.getPoseStack() to getGuiGraphics().pose()", before, wrapped.toString(), RULE_GUI_GRAPHICS)
            }
        }

        // Rewrite calls from migrated GuiGraphics methods/locals to helpers (same-class, cross-class, OR SDK) whose param i expects PoseStack
        val migratedGfxScopes = mutableListOf<Triple<MethodDeclaration, ClassOrInterfaceDeclaration, String>>()
        for (md in migratedMethods) {
            val td = md.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val gfxParam = md.parameters.firstOrNull { it.type.asString().substringAfterLast('.') == "GuiGraphics" }?.nameAsString ?: continue
            migratedGfxScopes += Triple(md, td, gfxParam)
        }
        migratedGfxScopes += localMigratedGfxScopes
        val sdkTargetIdx = ctx.sdkContext.targetIndex
        for ((md, td, gfxParam) in migratedGfxScopes) {
            val enclosingOwner = typeFqn(ctx.cu, td)
            val body = md.body.orElse(null) ?: continue
            for (call in body.findAll(MethodCallExpr::class.java).toList()) {
                val callScope = call.scope.orElse(null)
                val targetKeyOwner = when (callScope) {
                    null, is ThisExpr -> enclosingOwner
                    is SuperExpr -> ctx.sourceHierarchy[enclosingOwner]?.firstOrNull()
                    else -> resolveExprType(callScope, ctx)
                }
                if (callScope == null || callScope is ThisExpr) {
                    val sameClassHelper = td.methods.firstOrNull { m ->
                        m.nameAsString == call.nameAsString && m.parameters.size == call.arguments.size
                    }
                    if (sameClassHelper != null) {
                        if (sameClassHelper in migratedMethods) continue
                        var matchedSameClass = false
                        for ((i, param) in sameClassHelper.parameters.withIndex()) {
                            if (param.type.asString().substringAfterLast('.') == "PoseStack" && call.arguments[i].toString() == gfxParam) {
                                val before = call.toString()
                                call.setArgument(i, MethodCallExpr(NameExpr(gfxParam), "pose"))
                                ctx.record(ctx.lineOf(call), "Pass $gfxParam.pose() to PoseStack helper ${call.nameAsString}", before, call.toString(), RULE_GUI_GRAPHICS)
                                matchedSameClass = true
                            }
                        }
                        if (matchedSameClass) continue
                    }
                }
                if (targetKeyOwner != null) {
                    val migratedInHierarchy = run {
                        val visited = linkedSetOf<String>()
                        val q = ArrayDeque(listOf(targetKeyOwner))
                        var found = false
                        while (q.isNotEmpty()) {
                            val next = q.removeFirst()
                            if (!visited.add(next)) continue
                            if (Triple(next, call.nameAsString, call.arguments.size) in ctx.guiGraphicsTargets) {
                                found = true
                                break
                            }
                            ctx.sourceHierarchy[next]?.let(q::addAll)
                        }
                        found
                    }
                    if (!migratedInHierarchy) {
                        var poseIndices = lookupSourcePoseStackParams(targetKeyOwner, call.nameAsString, call.arguments.size, ctx)
                        if (poseIndices.isEmpty() && sdkTargetIdx != null) {
                            val targetBin = sdkTargetIdx.resolveBinaryName(targetKeyOwner) ?: targetKeyOwner
                            val sdkOverloads = sdkTargetIdx.findMethodByArity(targetBin, call.nameAsString, call.arguments.size)
                            if (sdkOverloads.isNotEmpty()) {
                                val parsedLists = sdkOverloads.mapNotNull { Forge1192SdkIndex.parseParamDescriptors(it.desc) }
                                if (parsedLists.size == sdkOverloads.size) {
                                    poseIndices = (0 until call.arguments.size).filter { idx ->
                                        parsedLists.all { it[idx] == "Lcom/mojang/blaze3d/vertex/PoseStack;" }
                                    }.toSet()
                                }
                            }
                        }
                        for (i in poseIndices) {
                            if (i < call.arguments.size && call.arguments[i].toString() == gfxParam) {
                                val before = call.toString()
                                call.setArgument(i, MethodCallExpr(NameExpr(gfxParam), "pose"))
                                ctx.record(ctx.lineOf(call), "Pass $gfxParam.pose() to cross-class PoseStack helper ${call.nameAsString}", before, call.toString(), RULE_GUI_GRAPHICS)
                            }
                        }
                    }
                }
            }
        }

        // 2. Clean up GuiComponent static calls ONLY when arg0 resolves to GuiGraphics
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            val scopeStr = mc.scope.orElse(null)?.toString() ?: continue
            if (scopeStr != "GuiComponent" && scopeStr != "net.minecraft.client.gui.GuiComponent") continue
            if (mc.nameAsString in setOf("blit", "fill", "fillGradient", "drawString", "drawCenteredString", "hLine", "vLine") && mc.arguments.isNotEmpty()) {
                val first = mc.arguments[0]
                val firstType = resolveExprType(first, ctx)
                if (firstType?.replace('$', '.') != "net.minecraft.client.gui.GuiGraphics") continue
                val rest = mc.arguments.drop(1).map { it.clone() }
                val before = mc.toString()
                val repl = MethodCallExpr(first.clone(), mc.nameAsString, NodeList(rest))
                mc.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate GuiComponent.${mc.nameAsString}(guiGraphics, ...) to instance call", before, repl.toString(), RULE_GUI_GRAPHICS)
            }
        }

        // 3. Migrate AbstractWidget#x and AbstractWidget#y field accesses (qualified and unqualified) -> getX()/setX(...) / getY()/setY(...)
        for (assign in ctx.cu.findAll(AssignExpr::class.java).toList()) {
            val fa = assign.target as? FieldAccessExpr ?: continue
            val coord = fa.nameAsString
            if (coord != "x" && coord != "y") continue
            val recvType = resolveExprType(fa.scope, ctx) ?: continue
            if (!isSubtypeOf(recvType, "net.minecraft.client.gui.components.AbstractWidget", ctx)) continue
            val getter = if (coord == "x") "getX" else "getY"
            val setter = if (coord == "x") "setX" else "setY"
            val valueExpr = when (assign.operator) {
                AssignExpr.Operator.ASSIGN -> assign.value.clone()
                AssignExpr.Operator.PLUS -> StaticJavaParser.parseExpression<Expression>("(int) (${fa.scope}.$getter() + (${assign.value}))")
                AssignExpr.Operator.MINUS -> StaticJavaParser.parseExpression<Expression>("(int) (${fa.scope}.$getter() - (${assign.value}))")
                else -> continue
            }
            val before = assign.toString()
            val call = MethodCallExpr(fa.scope.clone(), setter, NodeList.nodeList(valueExpr))
            assign.replace(call)
            ctx.record(ctx.lineOf(call), "Migrate private 1.20.1 AbstractWidget#$coord assignment to $setter(...)", before, call.toString(), RULE_GUI_GRAPHICS)
        }
        for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
            val coord = fa.nameAsString
            if (coord != "x" && coord != "y") continue
            val parent = fa.parentNode.orElse(null)
            if (parent is AssignExpr && parent.target === fa) continue
            val recvType = resolveExprType(fa.scope, ctx) ?: continue
            if (!isSubtypeOf(recvType, "net.minecraft.client.gui.components.AbstractWidget", ctx)) continue
            val getter = if (coord == "x") "getX" else "getY"
            val before = fa.toString()
            val call = MethodCallExpr(fa.scope.clone(), getter)
            fa.replace(call)
            ctx.record(ctx.lineOf(call), "Migrate private 1.20.1 AbstractWidget#$coord read to $getter()", before, call.toString(), RULE_GUI_GRAPHICS)
        }
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (td.isInterface) continue
            val fqn = typeFqn(ctx.cu, td)
            if (!isSubtypeOf(fqn, "net.minecraft.client.gui.components.AbstractWidget", ctx)) continue
            val ownFields = td.fields.flatMap { f -> f.variables.map { it.nameAsString } }.toSet()
            for (coord in listOf("x", "y")) {
                if (coord in ownFields) continue
                val getter = if (coord == "x") "getX" else "getY"
                val setter = if (coord == "x") "setX" else "setY"
                for (assign in td.findAll(AssignExpr::class.java).toList()) {
                    val ne = assign.target as? NameExpr ?: continue
                    if (ne.nameAsString != coord || isLocalOrParamNamed(ne, coord)) continue
                    val valueExpr = when (assign.operator) {
                        AssignExpr.Operator.ASSIGN -> assign.value.clone()
                        AssignExpr.Operator.PLUS -> StaticJavaParser.parseExpression<Expression>("(int) (this.$getter() + (${assign.value}))")
                        AssignExpr.Operator.MINUS -> StaticJavaParser.parseExpression<Expression>("(int) (this.$getter() - (${assign.value}))")
                        else -> continue
                    }
                    val before = assign.toString()
                    val call = MethodCallExpr(ThisExpr(), setter, NodeList.nodeList(valueExpr))
                    assign.replace(call)
                    ctx.record(ctx.lineOf(call), "Migrate unqualified AbstractWidget#$coord assignment to this.$setter(...)", before, call.toString(), RULE_GUI_GRAPHICS)
                }
                for (ne in td.findAll(NameExpr::class.java).toList()) {
                    if (ne.nameAsString != coord) continue
                    val p = ne.parentNode.orElse(null)
                    if (p is FieldAccessExpr && p.nameAsString == coord) continue
                    if (p is MethodCallExpr && p.nameAsString == coord && p.scope.isEmpty) continue
                    if (p is AssignExpr && p.target === ne) continue
                    if (isLocalOrParamNamed(ne, coord)) continue
                    val before = ne.toString()
                    val call = MethodCallExpr(ThisExpr(), getter)
                    ne.replace(call)
                    ctx.record(ctx.lineOf(call), "Migrate unqualified AbstractWidget#$coord read to this.$getter()", before, call.toString(), RULE_GUI_GRAPHICS)
                }
            }
        }

        // 3b. Migrate deleted 1.20.1 Screen/GuiComponent/ItemRenderer fields and helpers
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (td.isInterface) continue
            val fqn = typeFqn(ctx.cu, td)
            val isScreen = isSubtypeOf(fqn, "net.minecraft.client.gui.screens.Screen", ctx)
            val isScreenOrGui = isScreen || isSubtypeOf(fqn, "net.minecraft.client.gui.GuiComponent", ctx)
            val ownFields = td.fields.flatMap { f -> f.variables.map { it.nameAsString } }.toSet()

            if (isScreen) {
                if ("itemRenderer" !in ownFields) {
                    for (fa in td.findAll(FieldAccessExpr::class.java).toList()) {
                        if (fa.nameAsString == "itemRenderer" && fa.scope is ThisExpr) {
                            val before = fa.toString()
                            ctx.addImport("net.minecraft.client.Minecraft")
                            val repl = StaticJavaParser.parseExpression<Expression>("Minecraft.getInstance().getItemRenderer()")
                            fa.replace(repl)
                            ctx.record(ctx.lineOf(repl), "Migrate Screen#itemRenderer field access to Minecraft.getInstance().getItemRenderer()", before, repl.toString(), RULE_GUI_GRAPHICS)
                        }
                    }
                    for (ne in td.findAll(NameExpr::class.java).toList()) {
                        if (ne.nameAsString != "itemRenderer") continue
                        val p = ne.parentNode.orElse(null)
                        if (p is FieldAccessExpr && p.nameAsString == "itemRenderer") continue
                        if (p is MethodCallExpr && p.nameAsString == "itemRenderer" && p.scope.isEmpty) continue
                        if (isLocalOrParamNamed(ne, "itemRenderer")) continue
                        val before = ne.toString()
                        ctx.addImport("net.minecraft.client.Minecraft")
                        val repl = StaticJavaParser.parseExpression<Expression>("Minecraft.getInstance().getItemRenderer()")
                        ne.replace(repl)
                        ctx.record(ctx.lineOf(repl), "Migrate unqualified Screen#itemRenderer to Minecraft.getInstance().getItemRenderer()", before, repl.toString(), RULE_GUI_GRAPHICS)
                    }
                }
                for (mc in td.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString == "getTooltipFromItem" && mc.arguments.size == 1) {
                        val sc = mc.scope.orElse(null)
                        if (sc == null || sc is ThisExpr || sc.toString() == "Screen" || sc.toString() == "net.minecraft.client.gui.screens.Screen") {
                            val before = mc.toString()
                            ctx.addImport("net.minecraft.client.Minecraft")
                            ctx.addImport("net.minecraft.client.gui.screens.Screen")
                            val repl = MethodCallExpr(
                                NameExpr("Screen"),
                                "getTooltipFromItem",
                                NodeList.nodeList(StaticJavaParser.parseExpression<Expression>("Minecraft.getInstance()"), mc.arguments[0].clone()),
                            )
                            mc.replace(repl)
                            ctx.record(ctx.lineOf(repl), "Migrate 1-arg getTooltipFromItem(stack) to Screen.getTooltipFromItem(Minecraft.getInstance(), stack)", before, repl.toString(), RULE_GUI_GRAPHICS)
                        }
                    }
                }
            }

            if (isScreenOrGui) {
                for (stmt in td.findAll(ExpressionStmt::class.java).toList()) {
                    val mc = stmt.expression as? MethodCallExpr ?: continue
                    val sc = mc.scope.orElse(null)
                    if (mc.nameAsString == "setBlitOffset" && mc.arguments.size == 1 && (sc == null || sc is ThisExpr)) {
                        val before = stmt.toString().trim()
                        stmt.remove()
                        ctx.record(ctx.lineOf(stmt), "Remove deleted 1.20.1 setBlitOffset(...) statement", before, "", RULE_GUI_GRAPHICS)
                    }
                }
                for (mc in td.findAll(MethodCallExpr::class.java).toList()) {
                    val sc = mc.scope.orElse(null)
                    if (mc.nameAsString == "getBlitOffset" && mc.arguments.isEmpty() && (sc == null || sc is ThisExpr)) {
                        val before = mc.toString()
                        val repl = StaticJavaParser.parseExpression<Expression>("0")
                        mc.replace(repl)
                        ctx.record(ctx.lineOf(repl), "Migrate deleted 1.20.1 getBlitOffset() to 0", before, "0", RULE_GUI_GRAPHICS)
                    }
                }
            }
        }

        // Remove ItemRenderer#blitOffset assignments and replace reads with 0.0F anywhere
        for (stmt in ctx.cu.findAll(ExpressionStmt::class.java).toList()) {
            val assign = stmt.expression as? AssignExpr ?: continue
            val fa = assign.target as? FieldAccessExpr ?: continue
            if (fa.nameAsString != "blitOffset") continue
            val recvType = resolveExprType(fa.scope, ctx) ?: continue
            if (!isSubtypeOf(recvType, "net.minecraft.client.renderer.entity.ItemRenderer", ctx)) continue
            val before = stmt.toString().trim()
            stmt.remove()
            ctx.record(ctx.lineOf(stmt), "Remove deleted 1.20.1 ItemRenderer#blitOffset assignment", before, "", RULE_GUI_GRAPHICS)
        }
        for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString != "blitOffset") continue
            val p = fa.parentNode.orElse(null)
            if (p is AssignExpr && p.target === fa) continue
            val recvType = resolveExprType(fa.scope, ctx) ?: continue
            if (!isSubtypeOf(recvType, "net.minecraft.client.renderer.entity.ItemRenderer", ctx)) continue
            val before = fa.toString()
            val repl = StaticJavaParser.parseExpression<Expression>("0.0F")
            fa.replace(repl)
            ctx.record(ctx.lineOf(repl), "Replace deleted 1.20.1 ItemRenderer#blitOffset read with 0.0F", before, "0.0F", RULE_GUI_GRAPHICS)
        }

        // 4. Migrate legacy 1.19.2 Button constructor new Button(x, y, w, h, msg, onPress[, tooltip]) -> Button.builder(msg, onPress).bounds(x, y, w, h).build()
        for (oce in ctx.cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.type.nameAsString != "Button" || oce.anonymousClassBody.isPresent) continue
            val resolved = resolveTypeName(oce.type.nameWithScope, ctx)
            if (resolved != null && resolved != "net.minecraft.client.gui.components.Button") continue
            if (oce.arguments.size !in 6..7) continue
            val x = oce.arguments[0]
            val y = oce.arguments[1]
            val w = oce.arguments[2]
            val h = oce.arguments[3]
            val msg = oce.arguments[4]
            val onPress = oce.arguments[5]
            val before = oce.toString()
            val built = StaticJavaParser.parseExpression<Expression>(
                "Button.builder($msg, $onPress).bounds($x, $y, $w, $h).build()"
            )
            oce.replace(built)
            ctx.record(ctx.lineOf(built), "Migrate 1.19.2 Button constructor to Button.builder(...).bounds(...).build()", before, built.toString(), RULE_GUI_GRAPHICS)
        }

        // If PoseStack is no longer referenced in file, remove import cleanly
        if (ctx.impMap["PoseStack"] == "com.mojang.blaze3d.vertex.PoseStack") {
            val stillUsesPoseStack = ctx.cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "PoseStack" }
            if (!stillUsesPoseStack) {
                ctx.removeImport("com.mojang.blaze3d.vertex.PoseStack")
            }
        }
    }

    internal fun rewriteGuiGraphicsBodyCalls(
        body: BlockStmt,
        gfxParam: String,
        td: ClassOrInterfaceDeclaration?,
        md: MethodDeclaration?,
        ctx: FileRewriteContext,
    ) {
        val guiMethods = setOf("blit", "fill", "fillGradient", "drawString", "drawCenteredString", "hLine", "vLine")
        val poseMethods = setOf("pushPose", "popPose", "translate", "scale", "mulPose", "last", "setIdentity")
        val inScreen = td != null && isSubtypeOf(typeFqn(ctx.cu, td), "net.minecraft.client.gui.screens.Screen", ctx)
        val isStatic = md?.isStatic == true
        fun fontExpr(): Expression {
            return if (inScreen && !isStatic) {
                StaticJavaParser.parseExpression("this.font")
            } else {
                ctx.addImport("net.minecraft.client.Minecraft")
                StaticJavaParser.parseExpression("Minecraft.getInstance().font")
            }
        }
        for (call in body.findAll(MethodCallExpr::class.java).toList()) {
            val scopeExpr = call.scope.orElse(null)
            val scopeStr = scopeExpr?.toString()
            if (scopeStr == gfxParam && call.nameAsString in poseMethods) {
                val before = call.toString()
                call.setScope(MethodCallExpr(NameExpr(gfxParam), "pose"))
                ctx.record(ctx.lineOf(call), "Route PoseStack#${call.nameAsString} through $gfxParam.pose()", before, call.toString(), RULE_GUI_GRAPHICS)
                continue
            }
            if ((call.nameAsString == "draw" || call.nameAsString == "drawShadow") &&
                call.arguments.size == 5 &&
                call.arguments[0].toString() == gfxParam &&
                scopeExpr != null &&
                (scopeStr == "font" || scopeStr?.endsWith(".font") == true || resolveExprType(scopeExpr, ctx) == "net.minecraft.client.gui.Font")
            ) {
                val shadow = call.nameAsString == "drawShadow"
                val textArg = call.arguments[1].clone()
                val textType = resolveExprType(call.arguments[1], ctx)
                val needsIntCoords = textType != null && "Component" in textType && "String" !in textType && "FormattedCharSequence" !in textType
                val xArg = maybeCastIntCoord(call.arguments[2], needsIntCoords, ctx)
                val yArg = maybeCastIntCoord(call.arguments[3], needsIntCoords, ctx)
                val colorArg = call.arguments[4].clone()
                val before = call.toString()
                val repl = MethodCallExpr(
                    NameExpr(gfxParam),
                    "drawString",
                    NodeList.nodeList(scopeExpr.clone(), textArg, xArg, yArg, colorArg, BooleanLiteralExpr(shadow)),
                )
                call.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate font.${call.nameAsString}($gfxParam, ...) to $gfxParam.drawString(...)", before, repl.toString(), RULE_GUI_GRAPHICS)
                continue
            }
            if (call.nameAsString == "drawWordWrap" &&
                call.arguments.size == 5 &&
                scopeExpr != null &&
                (scopeStr == "font" || scopeStr?.endsWith(".font") == true || resolveExprType(scopeExpr, ctx) == "net.minecraft.client.gui.Font") &&
                ctx.sdkContext.targetIndex?.findMethodByArity("net.minecraft.client.gui.Font", "drawWordWrap", 5)?.isEmpty() == true &&
                ctx.sdkContext.targetIndex?.findMethodByArity("net.minecraft.client.gui.GuiGraphics", "drawWordWrap", 6)?.isNotEmpty() == true
            ) {
                val before = call.toString()
                val repl = MethodCallExpr(
                    NameExpr(gfxParam),
                    "drawWordWrap",
                    NodeList.nodeList(
                        scopeExpr.clone(),
                        call.arguments[0].clone(),
                        call.arguments[1].clone(),
                        call.arguments[2].clone(),
                        call.arguments[3].clone(),
                        call.arguments[4].clone(),
                    ),
                )
                call.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate font.drawWordWrap(...) to $gfxParam.drawWordWrap(font, ...)", before, repl.toString(), RULE_GUI_GRAPHICS)
                continue
            }
            if ((call.nameAsString == "renderTooltip" || call.nameAsString == "renderToolTip" || call.nameAsString == "renderComponentTooltip") &&
                (scopeStr == null || scopeStr == "this" || scopeStr?.endsWith(".this") == true || scopeStr == "super" || scopeStr == "Screen" || (scopeExpr != null && isScreenOrGuiReceiver(scopeExpr, ctx))) &&
                call.arguments.isNotEmpty() &&
                call.arguments[0].toString() == gfxParam
            ) {
                if ((call.nameAsString == "renderTooltip" || call.nameAsString == "renderToolTip") && call.arguments.size in 4..6) {
                    val before = call.toString()
                    val argsAfterGfx = call.arguments.drop(1).map { it.clone() }
                    val arg1Text = argsAfterGfx[0].toString()
                    val arg1AstType = findDeclaredAstType(argsAfterGfx[0])?.asString() ?: ""
                    val looksLikeComponentList = argsAfterGfx.size == 3 &&
                        "FormattedCharSequence" !in arg1Text &&
                        "getVisualOrderText" !in arg1Text &&
                        ("toFlatList" in arg1Text || "List<Component" in arg1AstType)
                    val targetMethod = if (looksLikeComponentList) "renderComponentTooltip" else "renderTooltip"
                    val repl = MethodCallExpr(
                        NameExpr(gfxParam),
                        targetMethod,
                        NodeList(listOf(fontExpr()) + argsAfterGfx),
                    )
                    call.replace(repl)
                    ctx.record(ctx.lineOf(repl), "Migrate Screen#${call.nameAsString}($gfxParam, ...) to $gfxParam.$targetMethod(...)", before, repl.toString(), RULE_GUI_GRAPHICS)
                    continue
                } else if (call.nameAsString == "renderComponentTooltip" && call.arguments.size in 4..5) {
                    val before = call.toString()
                    val argsAfterGfx = call.arguments.drop(1).map { it.clone() }
                    val repl = MethodCallExpr(
                        NameExpr(gfxParam),
                        "renderComponentTooltip",
                        NodeList(listOf(fontExpr()) + argsAfterGfx),
                    )
                    call.replace(repl)
                    ctx.record(ctx.lineOf(repl), "Migrate Screen#renderComponentTooltip($gfxParam, ...) to $gfxParam.renderComponentTooltip(...)", before, repl.toString(), RULE_GUI_GRAPHICS)
                    continue
                }
            }
            if (call.nameAsString in ITEM_RENDERER_METHOD_NAMES && scopeExpr != null) {
                val scopeType = resolveExprType(scopeExpr, ctx)
                val looksLikeItemRenderer = (scopeType != null && isSubtypeOf(scopeType, "net.minecraft.client.renderer.entity.ItemRenderer", ctx)) ||
                    scopeStr == "itemRenderer" ||
                    scopeStr == "itemrenderer" ||
                    scopeStr?.endsWith(".itemRenderer") == true ||
                    scopeStr?.endsWith("getItemRenderer()") == true
                if (looksLikeItemRenderer) {
                    val mapped = when (call.nameAsString) {
                        "renderAndDecorateItem", "renderGuiItem" -> "renderItem"
                        "renderAndDecorateFakeItem" -> "renderFakeItem"
                        "renderGuiItemDecorations" -> "renderItemDecorations"
                        else -> null
                    }
                    if (mapped != null) {
                        val before = call.toString()
                        val repl = MethodCallExpr(NameExpr(gfxParam), mapped, NodeList(call.arguments.map { it.clone() }))
                        call.replace(repl)
                        ctx.record(ctx.lineOf(repl), "Migrate ItemRenderer#${call.nameAsString} to $gfxParam.$mapped", before, repl.toString(), RULE_GUI_GRAPHICS)
                        continue
                    }
                }
            }
            if (call.nameAsString == "renderDirtBackground" && call.arguments.size == 1 &&
                (scopeStr == null || scopeStr == "this" || scopeStr == "super") &&
                call.arguments[0] is com.github.javaparser.ast.expr.IntegerLiteralExpr
            ) {
                val before = call.toString()
                call.setArgument(0, NameExpr(gfxParam))
                ctx.record(ctx.lineOf(call), "Migrate renderDirtBackground(int) to renderDirtBackground($gfxParam)", before, call.toString(), RULE_GUI_GRAPHICS)
                continue
            }
            if (call.nameAsString in guiMethods && call.arguments.isNotEmpty() && call.arguments[0].toString() == gfxParam) {
                val isScreenOrGuiScope = scopeExpr != null && isScreenOrGuiReceiver(scopeExpr, ctx)
                if (scopeStr == null || scopeStr == "this" || scopeStr?.endsWith(".this") == true || scopeStr == "super" || scopeStr == "GuiComponent" || scopeStr == "Screen" || isScreenOrGuiScope) {
                    val before = call.toString()
                    val remainingArgs = call.arguments.drop(1).map { it.clone() }.toMutableList()
                    if (call.nameAsString == "blit" && remainingArgs.size in setOf(6, 8, 9, 10)) {
                        val lastType = resolveExprType(remainingArgs.last(), ctx)
                        if (lastType == null || !lastType.endsWith("TextureAtlasSprite")) {
                            findPrecedingShaderTexture(body, call, md, td, ctx)?.let { texExpr ->
                                remainingArgs.add(0, texExpr.clone())
                            }
                        }
                    }
                    val repl = MethodCallExpr(NameExpr(gfxParam), call.nameAsString, NodeList(remainingArgs))
                    call.replace(repl)
                    ctx.record(ctx.lineOf(repl), "Rewrite ${call.nameAsString}($gfxParam, ...) to $gfxParam.${call.nameAsString}(...)", before, repl.toString(), RULE_GUI_GRAPHICS)
                }
            }
        }
    }

    private fun maybeCastIntCoord(expr: Expression, needsInt: Boolean, ctx: FileRewriteContext): Expression {
        if (!needsInt) return expr.clone()
        if (expr is CastExpr && expr.type.asString() == "int") return expr.clone()
        val s = expr.toString()
        val resolvedType = resolveExprType(expr, ctx)
        val looksFloat = '.' in s ||
            Regex("""[fFdD]\b""").containsMatchIn(s) ||
            (expr is CastExpr && expr.type.asString() in setOf("float", "double")) ||
            resolvedType in setOf("float", "double", "java.lang.Float", "java.lang.Double")
        return if (looksFloat) StaticJavaParser.parseExpression("(int) ($s)") else expr.clone()
    }

    internal fun findPrecedingShaderTexture(
        body: BlockStmt,
        call: MethodCallExpr,
        md: MethodDeclaration?,
        td: ClassOrInterfaceDeclaration?,
        ctx: FileRewriteContext,
    ): Expression? {
        val targetLine = ctxLine(call)
        fun scanBlock(b: BlockStmt, maxLine: Int): Expression? {
            var localBest: Pair<Int, Expression>? = null
            for (mc in b.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString != "setShaderTexture" || mc.arguments.size != 2) continue
                val sc = mc.scope.orElse(null)?.toString() ?: continue
                if (sc != "RenderSystem" && sc != "com.mojang.blaze3d.systems.RenderSystem") continue
                val mcLine = ctxLine(mc)
                if (mcLine <= maxLine && (localBest == null || mcLine >= localBest.first)) {
                    localBest = mcLine to mc.arguments[1]
                }
            }
            return localBest?.second
        }
        scanBlock(body, targetLine)?.let { return it }
        if (td != null) {
            val ownFields = td.fields.flatMap { f -> f.variables.map { it.nameAsString } }.toSet()
            fun isClassOrStaticTexture(e: Expression): Boolean =
                e is FieldAccessExpr || (e is NameExpr && e.nameAsString in ownFields)
            if (md != null) {
                for (caller in td.methods) {
                    if (caller === md) continue
                    val callerBody = caller.body.orElse(null) ?: continue
                    for (callerCall in callerBody.findAll(MethodCallExpr::class.java)) {
                        if (callerCall.nameAsString == md.nameAsString && callerCall.arguments.size == md.parameters.size) {
                            val tex = scanBlock(callerBody, ctxLine(callerCall))
                            if (tex != null && isClassOrStaticTexture(tex)) return tex
                        }
                    }
                }
            }
            val classTextures = td.findAll(MethodCallExpr::class.java)
                .filter { mc ->
                    mc.nameAsString == "setShaderTexture" && mc.arguments.size == 2 &&
                        (mc.scope.orElse(null)?.toString() in setOf("RenderSystem", "com.mojang.blaze3d.systems.RenderSystem")) &&
                        isClassOrStaticTexture(mc.arguments[1])
                }
                .map { it.arguments[1] }
                .distinctBy { it.toString() }
            if (classTextures.size == 1) return classTextures.single()
            val rlFields = td.fields.filter { fd ->
                fd.isStatic && fd.isFinal && fd.elementType.asString().substringAfterLast('.') == "ResourceLocation"
            }.flatMap { it.variables }
            if (rlFields.size == 1) return NameExpr(rlFields.single().nameAsString)

            // Walk project sourceHierarchy ancestors for an inherited accessible ResourceLocation field
            val methodStatic = md?.isStatic == true
            val visited = linkedSetOf<String>()
            val q = ArrayDeque<String>()
            ctx.sourceHierarchy[typeFqn(ctx.cu, td)]?.let(q::addAll)
            while (q.isNotEmpty()) {
                val anc = q.removeFirst()
                if (!visited.add(anc)) continue
                if (!anc.startsWith("net.minecraft.") && !anc.startsWith("net.minecraftforge.") && !anc.startsWith("java.")) {
                    val fields = ctx.sourceResourceLocationFields[anc].orEmpty()
                        .filter { (_, fStatic) -> fStatic || !methodStatic }
                    if (fields.size == 1) {
                        return NameExpr(fields.single().first)
                    }
                }
                ctx.sourceHierarchy[anc]?.let(q::addAll)
            }
        }
        return null
    }

    private fun lookupSourcePoseStackParams(
        ownerFqn: String,
        methodName: String,
        arity: Int,
        ctx: FileRewriteContext,
    ): Set<Int> {
        val visited = linkedSetOf<String>()
        val q = ArrayDeque(listOf(ownerFqn))
        while (q.isNotEmpty()) {
            val next = q.removeFirst()
            if (!visited.add(next)) continue
            ctx.sourcePoseStackParams[Triple(next, methodName, arity)]?.let { return it }
            ctx.sourceHierarchy[next]?.let(q::addAll)
        }
        return emptySet()
    }

    private fun ctxLine(node: Node): Int = node.begin.map { it.line }.orElse(Int.MAX_VALUE)

    internal fun ensureTrackItemHelperOnClass(cls: ClassOrInterfaceDeclaration) {
        if (cls.methods.any { it.nameAsString == "modporterTrackTabItem" }) return
        val helper = StaticJavaParser.parseMethodDeclaration(
            "private static <T extends net.minecraft.world.item.Item> net.minecraftforge.registries.RegistryObject<T> modporterTrackTabItem(java.util.List<net.minecraftforge.registries.RegistryObject<? extends net.minecraft.world.item.Item>> list, net.minecraftforge.registries.RegistryObject<T> obj) {\n" +
                "    if (obj != null && !list.contains(obj)) {\n" +
                "        list.add(obj);\n" +
                "    }\n" +
                "    return obj;\n" +
                "}"
        )
        cls.addMember(helper)
    }

    internal fun qualifyTabExpr(
        tabExpr: Expression,
        enclosingCls: ClassOrInterfaceDeclaration?,
        primaryClass: ClassOrInterfaceDeclaration?,
        ctx: FileRewriteContext,
        forCrossClassUse: Boolean = false,
    ): Pair<String, Boolean>? {
        if (tabExpr is com.github.javaparser.ast.expr.ConditionalExpr) return null
        if (tabExpr is EnclosedExpr) {
            return qualifyTabExpr(tabExpr.inner, enclosingCls, primaryClass, ctx, forCrossClassUse)
        }
        // Reject if any bare NameExpr references a parameter or local variable of an enclosing callable/lambda
        val localNames = mutableSetOf<String>()
        var anc: Node? = tabExpr.parentNode.orElse(null)
        while (anc != null) {
            if (anc is CallableDeclaration<*>) {
                anc.parameters.forEach { localNames += it.nameAsString }
            } else if (anc is LambdaExpr) {
                anc.parameters.forEach { localNames += it.nameAsString }
            } else if (anc is BlockStmt) {
                anc.statements.filterIsInstance<ExpressionStmt>()
                    .mapNotNull { it.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr }
                    .forEach { vde -> vde.variables.forEach { localNames += it.nameAsString } }
            }
            if (anc is ClassOrInterfaceDeclaration) break
            anc = anc.parentNode.orElse(null)
        }
        for (ne in tabExpr.findAll(NameExpr::class.java)) {
            if (ne.nameAsString in localNames) return null
        }

        fun classChainRelativeToPrimary(target: ClassOrInterfaceDeclaration): String {
            if (forCrossClassUse) return typeFqn(ctx.cu, target)
            if (primaryClass == null) return target.nameAsString
            val relChain = mutableListOf<String>()
            var c2: ClassOrInterfaceDeclaration? = target
            while (c2 != null) {
                relChain.add(0, c2.nameAsString)
                if (c2 === primaryClass) break
                c2 = c2.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
            }
            return relChain.joinToString(".")
        }

        fun isResolvableFqn(fqn: String): Boolean {
            return fqn in ctx.sourceClassFqns ||
                ctx.sdkContext.sourceIndex?.has(fqn) == true ||
                ctx.sdkContext.targetIndex?.has(fqn) == true ||
                ctx.sourceFieldTypes.keys.any { it.first == fqn } ||
                ctx.sourceMethodReturnTypes.keys.any { it.first == fqn }
        }

        when (tabExpr) {
            is FieldAccessExpr -> {
                val scopeStr = tabExpr.scope.toString()
                val fieldName = tabExpr.nameAsString
                if (scopeStr == "CreativeModeTabs" || scopeStr == "net.minecraft.world.item.CreativeModeTabs") {
                    val out = if (forCrossClassUse) "net.minecraft.world.item.CreativeModeTabs.$fieldName" else "CreativeModeTabs.$fieldName"
                    return out to true
                }
                if (scopeStr == "CreativeModeTab" || scopeStr == "net.minecraft.world.item.CreativeModeTab") {
                    val renamed = CREATIVE_TAB_FIELD_RENAMES[fieldName] ?: return null
                    val out = if (forCrossClassUse) "net.minecraft.world.item.CreativeModeTabs.$renamed" else "CreativeModeTabs.$renamed"
                    return out to true
                }
                if (tabExpr.scope is ThisExpr || tabExpr.scope is SuperExpr) return null
                val ownerFqn = resolveOwnerTypeWithNested(scopeStr, enclosingCls, primaryClass, ctx)
                if (forCrossClassUse) {
                    if (ownerFqn == null || !isResolvableFqn(ownerFqn)) return null
                    return "$ownerFqn.$fieldName" to false
                }
                return tabExpr.toString() to false
            }
            is NameExpr -> {
                val name = tabExpr.nameAsString
                val staticImp = ctx.cu.imports.firstOrNull { imp ->
                    imp.isStatic && !imp.isAsterisk && imp.nameAsString.endsWith(".$name")
                }
                if (staticImp != null) {
                    val ownerFqn = staticImp.nameAsString.substringBeforeLast('.')
                    if (ownerFqn == "net.minecraft.world.item.CreativeModeTabs") {
                        val out = if (forCrossClassUse) "net.minecraft.world.item.CreativeModeTabs.$name" else "CreativeModeTabs.$name"
                        return out to true
                    }
                    if (ownerFqn == "net.minecraft.world.item.CreativeModeTab") {
                        val renamed = CREATIVE_TAB_FIELD_RENAMES[name] ?: return null
                        val out = if (forCrossClassUse) "net.minecraft.world.item.CreativeModeTabs.$renamed" else "CreativeModeTabs.$renamed"
                        return out to true
                    }
                    if (forCrossClassUse) return "$ownerFqn.$name" to false
                    val ownerSimple = ownerFqn.substringAfterLast('.')
                    ctx.addImport(ownerFqn)
                    return "$ownerSimple.$name" to false
                }
                for (imp in ctx.cu.imports) {
                    if (!imp.isStatic || !imp.isAsterisk) continue
                    val ownerFqn = imp.nameAsString
                    if ((ownerFqn to name) in ctx.sourceFieldTypes) {
                        if (forCrossClassUse) return "$ownerFqn.$name" to false
                        val ownerSimple = ownerFqn.substringAfterLast('.')
                        ctx.addImport(ownerFqn)
                        return "$ownerSimple.$name" to false
                    }
                }
                var cur: ClassOrInterfaceDeclaration? = enclosingCls
                while (cur != null) {
                    val ownsField = cur.fields.any { fd -> fd.isStatic && fd.variables.any { it.nameAsString == name } }
                    if (ownsField) {
                        return "${classChainRelativeToPrimary(cur)}.$name" to false
                    }
                    if (cur === primaryClass) break
                    cur = cur.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
                }
                return null
            }
            is MethodCallExpr -> {
                if (tabExpr.arguments.isNotEmpty()) return null
                val mName = tabExpr.nameAsString
                val scope = tabExpr.scope.orElse(null)
                if (scope == null) {
                    val staticImp = ctx.cu.imports.firstOrNull { imp ->
                        imp.isStatic && !imp.isAsterisk && imp.nameAsString.endsWith(".$mName")
                    }
                    if (staticImp != null) {
                        val ownerFqn = staticImp.nameAsString.substringBeforeLast('.')
                        if (forCrossClassUse) return "$ownerFqn.$mName()" to false
                        val ownerSimple = ownerFqn.substringAfterLast('.')
                        ctx.addImport(ownerFqn)
                        return "$ownerSimple.$mName()" to false
                    }
                    var cur: ClassOrInterfaceDeclaration? = enclosingCls
                    while (cur != null) {
                        val ownsStaticMethod = cur.methods.any { md -> md.isStatic && md.parameters.isEmpty() && md.nameAsString == mName }
                        if (ownsStaticMethod) {
                            return "${classChainRelativeToPrimary(cur)}.$mName()" to false
                        }
                        if (cur === primaryClass) break
                        cur = cur.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
                    }
                    return null
                }
                if (scope is ThisExpr || scope is SuperExpr) return null
                val scopeStr = scope.toString()
                val ownerFqn = resolveOwnerTypeWithNested(scopeStr, enclosingCls, primaryClass, ctx)
                if (forCrossClassUse) {
                    if (ownerFqn == null || !isResolvableFqn(ownerFqn)) return null
                    return "$ownerFqn.$mName()" to false
                }
                return tabExpr.toString() to false
            }
            else -> return null
        }
    }

    internal fun resolveOwnerTypeWithNested(
        raw: String,
        enclosingCls: ClassOrInterfaceDeclaration?,
        primaryClass: ClassOrInterfaceDeclaration?,
        ctx: FileRewriteContext,
    ): String? {
        val clean = raw.substringBefore('<').trim()
        // Check nested types of enclosing classes and primaryClass first
        var cur: ClassOrInterfaceDeclaration? = enclosingCls
        while (cur != null) {
            if (cur.nameAsString == clean) return typeFqn(ctx.cu, cur)
            cur.members.filterIsInstance<ClassOrInterfaceDeclaration>()
                .firstOrNull { it.nameAsString == clean }
                ?.let { return typeFqn(ctx.cu, it) }
            if (cur === primaryClass) break
            cur = cur.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
        }
        primaryClass?.members?.filterIsInstance<ClassOrInterfaceDeclaration>()
            ?.firstOrNull { it.nameAsString == clean }
            ?.let { return typeFqn(ctx.cu, it) }
        if ('.' in clean) {
            val first = clean.substringBefore('.')
            val rest = clean.substringAfter('.')
            if (primaryClass != null && first == primaryClass.nameAsString) {
                return "${typeFqn(ctx.cu, primaryClass)}.$rest"
            }
            ctx.impMap[first]?.let { return "$it.$rest" }
            if (clean in ctx.sourceClassFqns) return clean
        }
        return resolveTypeName(clean, ctx)
    }

    private fun isDescendantOf(node: Node, ancestor: Node): Boolean {
        var cur: Node? = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur === ancestor) return true
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    internal fun isUnconditionalInside(node: Node, boundary: Node): Boolean {
        var cur: Node? = node.parentNode.orElse(null)
        while (cur != null && cur !== boundary) {
            when (cur) {
                is com.github.javaparser.ast.stmt.IfStmt,
                is com.github.javaparser.ast.expr.ConditionalExpr,
                is com.github.javaparser.ast.stmt.SwitchStmt,
                is com.github.javaparser.ast.stmt.SwitchEntry,
                is com.github.javaparser.ast.stmt.TryStmt,
                is com.github.javaparser.ast.stmt.CatchClause,
                is MethodDeclaration,
                is ClassOrInterfaceDeclaration,
                -> return false
            }
            cur = cur.parentNode.orElse(null)
        }
        return cur === boundary
    }

    private fun findEnclosingMethodCall(node: Node, predicate: (MethodCallExpr) -> Boolean): MethodCallExpr? {
        var cur: Node? = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur is MethodCallExpr && predicate(cur)) return cur
            if (cur is MethodDeclaration || cur is ConstructorDeclaration) return null
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun isStaticRegistryObjectFieldInit(call: MethodCallExpr): Boolean {
        val vd = call.parentNode.orElse(null) as? VariableDeclarator ?: return false
        val fd = vd.parentNode.orElse(null) as? FieldDeclaration ?: return false
        if (!fd.isStatic) return false
        val ts = fd.elementType.asString()
        return "RegistryObject<Item>" in ts || "RegistryObject<BlockItem>" in ts || "RegistryObject<" in ts && "Item" in ts
    }

    internal fun isItemDeferredRegister(
        scope: Expression,
        enclosingCls: ClassOrInterfaceDeclaration?,
        ctx: FileRewriteContext,
    ): Boolean {
        var rawType: String? = null
        when (scope) {
            is NameExpr -> {
                val nm = scope.nameAsString
                var cur: ClassOrInterfaceDeclaration? = enclosingCls
                while (cur != null) {
                    val fd = cur.fields.firstOrNull { f -> f.variables.any { it.nameAsString == nm } }
                    if (fd != null) {
                        rawType = fd.elementType.asString()
                        break
                    }
                    cur = cur.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
                }
                if (rawType == null && enclosingCls != null) {
                    rawType = lookupSourceFieldType(typeFqn(ctx.cu, enclosingCls), nm, ctx)
                }
                if (rawType == null) {
                    val staticImp = ctx.cu.imports.firstOrNull { it.isStatic && !it.isAsterisk && it.nameAsString.endsWith(".$nm") }
                    if (staticImp != null) {
                        val owner = staticImp.nameAsString.substringBeforeLast('.')
                        rawType = lookupSourceFieldType(owner, nm, ctx)
                    }
                }
            }
            is FieldAccessExpr -> {
                val ownerFqn = resolveOwnerTypeWithNested(scope.scope.toString(), enclosingCls, ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java).firstOrNull(), ctx)
                if (ownerFqn != null) {
                    rawType = lookupSourceFieldType(ownerFqn, scope.nameAsString, ctx)
                }
            }
        }
        if (rawType == null) {
            rawType = resolveExprType(scope, ctx)
        }
        if (rawType == null) return false
        if (!rawType.contains("DeferredRegister<")) return false
        val typeArg = rawType.substringAfter("DeferredRegister<").substringBeforeLast('>').trim()
            .removePrefix("? extends ").trim()
        if (typeArg == "Item" || typeArg == "net.minecraft.world.item.Item" ||
            typeArg == "BlockItem" || typeArg == "net.minecraft.world.item.BlockItem" ||
            typeArg == "ForgeSpawnEggItem" || typeArg == "net.minecraftforge.common.ForgeSpawnEggItem"
        ) {
            return true
        }
        val resolvedArg = resolveTypeName(typeArg, ctx) ?: return false
        return resolvedArg == "net.minecraft.world.item.Item" || isSubtypeOf(resolvedArg, "net.minecraft.world.item.Item", ctx)
    }

    private fun resolveItemRegisterForwarder(
        call: MethodCallExpr,
        enclosingCls: ClassOrInterfaceDeclaration?,
        ctx: FileRewriteContext,
    ): ItemRegisterForwarder? {
        val mName = call.nameAsString
        val arity = call.arguments.size
        val primaryClass = ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java).firstOrNull()
        val scope = call.scope.orElse(null)
        if (scope != null) {
            if (scope is ThisExpr || scope is SuperExpr) return null
            val ownerFqn = resolveOwnerTypeWithNested(scope.toString(), enclosingCls, primaryClass, ctx) ?: return null
            return ctx.itemRegisterForwarders[Triple(ownerFqn, mName, arity)]
        }
        val staticImp = ctx.cu.imports.firstOrNull { it.isStatic && !it.isAsterisk && it.nameAsString.endsWith(".$mName") }
        if (staticImp != null) {
            val ownerFqn = staticImp.nameAsString.substringBeforeLast('.')
            ctx.itemRegisterForwarders[Triple(ownerFqn, mName, arity)]?.let { return it }
        }
        var cur: ClassOrInterfaceDeclaration? = enclosingCls
        while (cur != null) {
            val fqn = typeFqn(ctx.cu, cur)
            ctx.itemRegisterForwarders[Triple(fqn, mName, arity)]?.let { return it }
            if (cur === primaryClass) break
            cur = cur.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
        }
        return null
    }

    private fun findEnclosingForwarderCall(
        mc: MethodCallExpr,
        enclosingCls: ClassOrInterfaceDeclaration?,
        ctx: FileRewriteContext,
    ): Pair<MethodCallExpr, ItemRegisterForwarder>? {
        var cur: Node? = mc.parentNode.orElse(null)
        while (cur != null) {
            if (cur is MethodCallExpr) {
                val enc = cur.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(enclosingCls)
                val fwd = resolveItemRegisterForwarder(cur, enc, ctx)
                if (fwd != null && fwd.supplierParamIdx < cur.arguments.size && isDescendantOf(mc, cur.arguments[fwd.supplierParamIdx])) {
                    return cur to fwd
                }
            }
            if (cur is MethodDeclaration || cur is ConstructorDeclaration) return null
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun resolveUniqueUnconditionalPropsTabBinding(
        supArg: Expression,
        enclosingCls: ClassOrInterfaceDeclaration?,
        primaryClass: ClassOrInterfaceDeclaration?,
        ctx: FileRewriteContext,
    ): PropsTabBinding? {
        val matches = mutableListOf<PropsTabBinding>()
        // 1. Check 0-arg static PropsTabHelper calls inside supArg
        for (mc in supArg.findAll(MethodCallExpr::class.java)) {
            if (mc.arguments.isNotEmpty()) continue
            val mName = mc.nameAsString
            val sc = mc.scope.orElse(null)
            val ownerFqn: String? = if (sc != null) {
                if (sc is ThisExpr || sc is SuperExpr) null
                else resolveOwnerTypeWithNested(sc.toString(), enclosingCls, primaryClass, ctx)
            } else {
                val staticImp = ctx.cu.imports.firstOrNull { it.isStatic && !it.isAsterisk && it.nameAsString.endsWith(".$mName") }
                staticImp?.nameAsString?.substringBeforeLast('.')
                    ?: enclosingCls?.let { c ->
                        var cur: ClassOrInterfaceDeclaration? = c
                        var found: String? = null
                        while (true) {
                            val curCls = cur ?: break
                            val cand = typeFqn(ctx.cu, curCls)
                            if ((cand to mName) in ctx.propsTabHelpers) { found = cand; break }
                            if (curCls === primaryClass) break
                            cur = curCls.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
                        }
                        found
                    }
            }
            if (ownerFqn != null) {
                ctx.propsTabHelpers[ownerFqn to mName]?.let { binding ->
                    if (!isUnconditionalInside(mc, supArg)) return null
                    matches += binding
                }
            }
        }
        // 2. Check static final PropsTabField references inside supArg
        for (ne in supArg.findAll(NameExpr::class.java)) {
            val p = ne.parentNode.orElse(null)
            if (p is FieldAccessExpr && p.scope === ne) continue
            if (p is MethodCallExpr && p.scope.orElse(null) === ne) continue
            val nm = ne.nameAsString
            val ownerFqn: String? = ctx.cu.imports.firstOrNull { it.isStatic && !it.isAsterisk && it.nameAsString.endsWith(".$nm") }
                ?.nameAsString?.substringBeforeLast('.')
                ?: enclosingCls?.let { c ->
                    var cur: ClassOrInterfaceDeclaration? = c
                    var found: String? = null
                    while (true) {
                        val curCls = cur ?: break
                        val cand = typeFqn(ctx.cu, curCls)
                        if ((cand to nm) in ctx.propsTabFields) { found = cand; break }
                        if (curCls === primaryClass) break
                        cur = curCls.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
                    }
                    found
                }
            if (ownerFqn != null) {
                ctx.propsTabFields[ownerFqn to nm]?.let { binding ->
                    if (!isUnconditionalInside(ne, supArg)) return null
                    matches += binding
                }
            }
        }
        for (fa in supArg.findAll(FieldAccessExpr::class.java)) {
            val ownerFqn = resolveOwnerTypeWithNested(fa.scope.toString(), enclosingCls, primaryClass, ctx) ?: continue
            ctx.propsTabFields[ownerFqn to fa.nameAsString]?.let { binding ->
                if (!isUnconditionalInside(fa, supArg)) return null
                matches += binding
            }
        }
        if (matches.isEmpty()) return null
        val distinct = matches.map { it.fqnTabExpr to it.isKey }.distinct()
        if (distinct.size != 1) return null
        return matches.first()
    }

    private fun collectTabTargetFields(mc: MethodCallExpr, primaryClass: ClassOrInterfaceDeclaration?): List<String> {
        val out = mutableListOf<String>()
        fun qualifyField(enclosing: ClassOrInterfaceDeclaration?, fieldName: String): String {
            if (enclosing == null || primaryClass == null || enclosing === primaryClass) return fieldName
            return "${enclosing.nameAsString}.$fieldName"
        }

        val enclosingClass = mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
        val directField = mc.findAncestor(FieldDeclaration::class.java).orElse(null)
        if (directField != null) {
            val elemType = directField.elementType.asString().substringAfterLast('.')
            if (elemType == "Properties" || elemType.endsWith("Item.Properties")) {
                val propsVar = mc.findAncestor(VariableDeclarator::class.java).orElse(null)?.nameAsString
                if (propsVar != null && enclosingClass != null) {
                    for (fd in enclosingClass.fields) {
                        val ts = fd.elementType.asString()
                        if ("RegistryObject<Item>" !in ts && "RegistryObject<BlockItem>" !in ts) continue
                        for (vd in fd.variables) {
                            val init = vd.initializer.orElse(null) ?: continue
                            if (init.findAll(NameExpr::class.java).any { it.nameAsString == propsVar }) {
                                out += qualifyField(enclosingClass, vd.nameAsString)
                            }
                        }
                    }
                }
                return out
            }
            mc.findAncestor(VariableDeclarator::class.java).ifPresent { vd ->
                out += qualifyField(enclosingClass, vd.nameAsString)
            }
            return out
        }

        val assign = mc.findAncestor(AssignExpr::class.java).orElse(null)
        if (assign != null && mc.findAncestor(VariableDeclarator::class.java).isEmpty) {
            val targetName = (assign.target as? NameExpr)?.nameAsString
                ?: (assign.target as? FieldAccessExpr)?.nameAsString
            if (targetName != null && enclosingClass?.fields?.any { f -> f.variables.any { it.nameAsString == targetName } } == true) {
                out += qualifyField(enclosingClass, targetName)
                return out
            }
        }

        val localVar = mc.findAncestor(VariableDeclarator::class.java).orElse(null)
        val enclosingBlock = mc.findAncestor(BlockStmt::class.java).orElse(null)
        if (localVar != null && enclosingBlock != null && enclosingClass != null) {
            val localName = localVar.nameAsString
            val ownFields = enclosingClass.fields.flatMap { f -> f.variables.map { it.nameAsString } }.toSet()
            for (stmtAssign in enclosingBlock.findAll(AssignExpr::class.java)) {
                val rhs = stmtAssign.value
                val refMatch = rhs.findAll(NameExpr::class.java).any { it.nameAsString == localName }
                if (!refMatch) continue
                val fieldName = (stmtAssign.target as? NameExpr)?.nameAsString
                    ?: (stmtAssign.target as? FieldAccessExpr)?.nameAsString
                    ?: continue
                if (fieldName in ownFields) {
                    out += qualifyField(enclosingClass, fieldName)
                }
            }
        }
        return out
    }

    internal fun findModBusExprInConstructor(ctor: ConstructorDeclaration): String? {
        val body = ctor.body
        for (v in body.findAll(VariableDeclarator::class.java)) {
            if ("getModEventBus" in v.initializer.map { it.toString() }.orElse("")) {
                return v.nameAsString
            }
        }
        for (mc in body.findAll(MethodCallExpr::class.java)) {
            if (mc.nameAsString == "register" && mc.arguments.size == 1) {
                val argStr = mc.arguments[0].toString()
                if (argStr != "this" && ("bus" in argStr.lowercase() || "modEventBus" in argStr)) {
                    return argStr
                }
            }
        }
        val text = body.toString()
        return when {
            "modEventBus" in text -> "modEventBus"
            else -> null
        }
    }

    private fun rewriteMathAxesAndVectorConstructors(ctx: FileRewriteContext) {
        // Rewrite Vector3f.XP / YP / ZP / XN / YN / ZN -> Axis.XP / ... before Vector3f gets mapped to org.joml.Vector3f
        for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
            val scopeStr = fa.scope.toString()
            if (scopeStr != "Vector3f" && scopeStr != "com.mojang.math.Vector3f") continue
            val axisConst = VECTOR_AXIS_CONSTANTS[fa.nameAsString] ?: continue
            val before = fa.toString()
            val repl = FieldAccessExpr(NameExpr("Axis"), axisConst)
            fa.replace(repl)
            ctx.addImport("com.mojang.math.Axis")
            ctx.record(ctx.lineOf(repl), "Migrate Vector3f.$axisConst to com.mojang.math.Axis.$axisConst", before, repl.toString(), RULE_CLASS_RENAMES)
        }

        // Update enum fields/ctors/getters whose constants now pass com.mojang.math.Axis.*
        val mathTargetIdx = ctx.sdkContext.targetIndex
        if (mathTargetIdx?.has("com.mojang.math.Axis") == true) {
            for (ed in ctx.cu.findAll(com.github.javaparser.ast.body.EnumDeclaration::class.java)) {
                val maxArgs = ed.entries.maxOfOrNull { it.arguments.size } ?: 0
                if (maxArgs == 0) continue
                val axisArgIndices = (0 until maxArgs).filter { idx ->
                    val withIdx = ed.entries.filter { it.arguments.size > idx }
                    withIdx.isNotEmpty() && withIdx.all { entry ->
                        val a = entry.arguments[idx]
                        a is FieldAccessExpr && (a.scope.toString() == "Axis" || a.scope.toString() == "com.mojang.math.Axis")
                    }
                }.toSet()
                if (axisArgIndices.isEmpty()) continue
                val updatedFields = linkedSetOf<String>()
                for (ctor in ed.constructors) {
                    for (idx in axisArgIndices) {
                        if (idx >= ctor.parameters.size) continue
                        val p = ctor.parameters[idx]
                        if (p.type.asString().substringAfterLast('.') != "Vector3f") continue
                        val before = p.toString()
                        p.setType("Axis")
                        ctx.addImport("com.mojang.math.Axis")
                        ctx.record(ctx.lineOf(p), "Migrate enum constructor param ${p.nameAsString} from Vector3f to Axis", before, p.toString(), RULE_CLASS_RENAMES)
                        for (assign in ctor.findAll(AssignExpr::class.java)) {
                            if (assign.value.toString() != p.nameAsString) continue
                            val targetField = when (val t = assign.target) {
                                is FieldAccessExpr -> if (t.scope is ThisExpr) t.nameAsString else null
                                is NameExpr -> t.nameAsString
                                else -> null
                            }
                            if (targetField != null) updatedFields += targetField
                        }
                    }
                }
                if (updatedFields.isNotEmpty()) {
                    for (fd in ed.fields) {
                        if (fd.commonType.asString().substringAfterLast('.') != "Vector3f") continue
                        if (fd.variables.all { it.nameAsString in updatedFields }) {
                            val before = fd.toString().trim()
                            fd.variables.forEach { it.setType("Axis") }
                            ctx.record(ctx.lineOf(fd), "Migrate enum field from Vector3f to Axis", before, fd.toString().trim(), RULE_CLASS_RENAMES)
                        }
                    }
                    for (md in ed.methods) {
                        if (md.parameters.isNotEmpty() || md.type.asString().substringAfterLast('.') != "Vector3f") continue
                        val retExpr = md.body.orElse(null)?.statements?.singleOrNull()?.let { (it as? ReturnStmt)?.expression?.orElse(null) } ?: continue
                        val retField = when (retExpr) {
                            is FieldAccessExpr -> if (retExpr.scope is ThisExpr) retExpr.nameAsString else null
                            is NameExpr -> retExpr.nameAsString
                            else -> null
                        }
                        if (retField != null && retField in updatedFields) {
                            val beforeSig = md.declarationAsString
                            md.setType("Axis")
                            ctx.record(ctx.lineOf(md), "Migrate enum getter ${md.nameAsString}() return type from Vector3f to Axis", beforeSig, md.declarationAsString, RULE_CLASS_RENAMES)
                        }
                    }
                }
            }
        }

        // JOML Matrix4f.createScaleMatrix(x, y, z) -> new Matrix4f().scaling(x, y, z)
        if (mathTargetIdx != null && mathTargetIdx.has("org.joml.Matrix4f")) {
            if (mathTargetIdx.findMethodByArity("org.joml.Matrix4f", "createScaleMatrix", 3).isEmpty()) {
                for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "createScaleMatrix" || mc.arguments.size != 3) continue
                    val sc = mc.scope.orElse(null)?.toString() ?: continue
                    if (sc !in setOf("Matrix4f", "com.mojang.math.Matrix4f", "org.joml.Matrix4f")) continue
                    val before = mc.toString()
                    ctx.addImport("org.joml.Matrix4f")
                    val repl = MethodCallExpr(
                        ObjectCreationExpr(null, StaticJavaParser.parseClassOrInterfaceType("Matrix4f"), NodeList()),
                        "scaling",
                        NodeList(mc.arguments.map { it.clone() }),
                    )
                    mc.replace(repl)
                    ctx.record(ctx.lineOf(repl), "Migrate Matrix4f.createScaleMatrix to new Matrix4f().scaling(...)", before, repl.toString(), RULE_CLASS_RENAMES)
                }
            }
            if (mathTargetIdx.findMethodByArity("org.joml.Matrix4f", "multiply", 1).isEmpty()) {
                for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "multiply" || mc.arguments.size != 1) continue
                    val sc = mc.scope.orElse(null) ?: continue
                    val scType = resolveExprType(sc, ctx)
                    val isMatrix4f = scType in setOf("com.mojang.math.Matrix4f", "org.joml.Matrix4f") ||
                        (sc is MethodCallExpr && sc.nameAsString == "pose" && sc.arguments.isEmpty())
                    if (!isMatrix4f) continue
                    val arg0 = mc.arguments[0]
                    val arg0Type = resolveExprType(arg0, ctx)
                    val newName = when {
                        arg0Type in setOf("float", "double", "java.lang.Float", "java.lang.Double") ||
                            arg0 is com.github.javaparser.ast.expr.DoubleLiteralExpr -> "scale"
                        arg0Type in setOf("com.mojang.math.Matrix4f", "org.joml.Matrix4f", "org.joml.Matrix4fc") -> "mul"
                        else -> null
                    } ?: continue
                    val before = mc.toString()
                    mc.setName(newName)
                    ctx.record(ctx.lineOf(mc), "Migrate Matrix4f#multiply to JOML Matrix4f#$newName", before, mc.toString(), RULE_CLASS_RENAMES)
                }
            }
        }

        // Rewrite 1.19.2 com.mojang.math.Quaternion Euler/axis-angle constructors to JOML Quaternionf
        for (oce in ctx.cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.anonymousClassBody.isPresent) continue
            val typeSimple = oce.type.nameAsString
            if (typeSimple != "Quaternion" && typeSimple != "Quaternionf") continue
            val resolved = resolveTypeName(oce.type.nameWithScope, ctx)
            if (resolved != null && resolved != "com.mojang.math.Quaternion" && resolved != "org.joml.Quaternionf") continue
            if (oce.arguments.size == 4 && oce.arguments[3] is BooleanLiteralExpr) {
                val deg = (oce.arguments[3] as BooleanLiteralExpr).value
                val x = oce.arguments[0]
                val y = oce.arguments[1]
                val z = oce.arguments[2]
                val before = oce.toString()
                ctx.addImport("org.joml.Quaternionf")
                val repl = if (deg) {
                    StaticJavaParser.parseExpression<Expression>(
                        "new Quaternionf().rotationXYZ((float) Math.toRadians($x), (float) Math.toRadians($y), (float) Math.toRadians($z))"
                    )
                } else {
                    StaticJavaParser.parseExpression<Expression>(
                        "new Quaternionf().rotationXYZ($x, $y, $z)"
                    )
                }
                oce.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate Quaternion(x, y, z, $deg) to JOML Quaternionf.rotationXYZ(...)", before, repl.toString(), RULE_CLASS_RENAMES)
            } else if (oce.arguments.size == 3 && oce.arguments[2] is BooleanLiteralExpr) {
                val deg = (oce.arguments[2] as BooleanLiteralExpr).value
                val axis = oce.arguments[0]
                val angle = oce.arguments[1]
                val before = oce.toString()
                ctx.addImport("org.joml.Quaternionf")
                val helper = if (deg) "fromAxisAngleDeg" else "fromAxisAngleRad"
                val repl = StaticJavaParser.parseExpression<Expression>("new Quaternionf().$helper($axis, $angle)")
                oce.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate Quaternion(axis, angle, $deg) to JOML Quaternionf.$helper(...)", before, repl.toString(), RULE_CLASS_RENAMES)
            }
        }

        // Rewrite new Vector3f(Vec3) -> vec.toVector3f()
        for (oce in ctx.cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.anonymousClassBody.isPresent || oce.arguments.size != 1) continue
            if (oce.type.nameAsString != "Vector3f") continue
            val resolved = resolveTypeName(oce.type.nameWithScope, ctx)
            if (resolved != "com.mojang.math.Vector3f" && resolved != "org.joml.Vector3f") continue
            val arg0 = oce.arguments[0]
            val argType = resolveExprType(arg0, ctx) ?: continue
            if (!isSubtypeOf(argType, "net.minecraft.world.phys.Vec3", ctx)) continue
            val before = oce.toString()
            val repl = MethodCallExpr(arg0.clone(), "toVector3f")
            oce.replace(repl)
            ctx.record(ctx.lineOf(repl), "Migrate new Vector3f(Vec3) to vec.toVector3f()", before, repl.toString(), RULE_CLASS_RENAMES)
        }

        // Rewrite Vector3f#transform(Quaternion/Quaternionf) -> rotate(...) and Vector3f/Vector4f#transform(Matrix3f/Matrix4f) -> mul(...)
        val hasVec3Mul = mathTargetIdx != null && mathTargetIdx.findMethodByArity("org.joml.Vector3f", "mul", 1).isNotEmpty()
        val hasVec4Mul = mathTargetIdx != null && mathTargetIdx.findMethodByArity("org.joml.Vector4f", "mul", 1).isNotEmpty()
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "transform" || mc.arguments.size != 1) continue
            val recv = mc.scope.orElse(null) ?: continue
            val recvType = resolveExprType(recv, ctx) ?: continue
            val arg0 = mc.arguments[0]
            val argType = resolveExprType(arg0, ctx)
            val isVec3 = recvType == "com.mojang.math.Vector3f" || recvType == "org.joml.Vector3f"
            val isVec4 = recvType == "com.mojang.math.Vector4f" || recvType == "org.joml.Vector4f"
            if (!isVec3 && !isVec4) continue
            val isQuat = (argType != null && (argType == "com.mojang.math.Quaternion" || argType == "org.joml.Quaternionf" || argType == "org.joml.Quaternionfc")) ||
                "Quaternion" in arg0.toString()
            val isMat = argType in setOf(
                "com.mojang.math.Matrix3f", "org.joml.Matrix3f", "org.joml.Matrix3fc",
                "com.mojang.math.Matrix4f", "org.joml.Matrix4f", "org.joml.Matrix4fc", "org.joml.Matrix4x3fc",
            )
            if (isVec3 && isQuat) {
                val before = mc.toString()
                mc.setName("rotate")
                ctx.record(ctx.lineOf(mc), "Migrate Vector3f#transform(Quaternion) to JOML Vector3f#rotate(...)", before, mc.toString(), RULE_CLASS_RENAMES)
            } else if ((isVec3 && isMat && hasVec3Mul) || (isVec4 && isMat && hasVec4Mul)) {
                val before = mc.toString()
                mc.setName("mul")
                ctx.record(ctx.lineOf(mc), "Migrate ${recvType.substringAfterLast('.')}#transform(Matrix) to JOML mul(...)", before, mc.toString(), RULE_CLASS_RENAMES)
            }
        }
    }

    private fun rewriteBlockSetConstructors(ctx: FileRewriteContext) {
        // Add BlockSetType / WoodType to DoorBlock, TrapDoorBlock, FenceGateBlock if using 1.19.2 arity (both new and super(...))
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (td.isInterface) continue
            val directSuper = td.extendedTypes.firstOrNull()?.let { resolveTypeName(it.nameWithScope, ctx) } ?: continue
            val argToAdd = when (directSuper) {
                "net.minecraft.world.level.block.DoorBlock",
                "net.minecraft.world.level.block.TrapDoorBlock" -> "BlockSetType.OAK" to "net.minecraft.world.level.block.state.properties.BlockSetType"
                "net.minecraft.world.level.block.FenceGateBlock" -> "WoodType.OAK" to "net.minecraft.world.level.block.state.properties.WoodType"
                else -> null
            } ?: continue
            for (ctor in td.constructors) {
                for (eci in ctor.findAll(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java)) {
                    if (eci.isThis || eci.arguments.size != 1) continue
                    val before = eci.toString()
                    ctx.addImport(argToAdd.second)
                    eci.addArgument(StaticJavaParser.parseExpression(argToAdd.first))
                    ctx.record(ctx.lineOf(eci), "Add 1.20.1 ${argToAdd.first} argument to super(...) in ${directSuper.substringAfterLast('.')} subclass", before, eci.toString(), RULE_BLOCK_SET_TYPES)
                }
            }
        }
        val targetIdx = ctx.sdkContext.targetIndex
        for (oce in ctx.cu.findAll(ObjectCreationExpr::class.java).toList()) {
            val resolved = resolveTypeName(oce.type.nameWithScope, ctx) ?: continue
            when (resolved) {
                "net.minecraft.world.level.block.DoorBlock" -> if (oce.arguments.size == 1) {
                    val argFqn = "net.minecraft.world.level.block.state.properties.BlockSetType"
                    if (targetIdx != null && !targetIdx.hasSourceOrBinary(argFqn)) continue
                    ctx.addImport(argFqn)
                    val before = oce.toString()
                    oce.addArgument(StaticJavaParser.parseExpression("BlockSetType.OAK"))
                    ctx.record(ctx.lineOf(oce), "Add 1.20.1 BlockSetType argument to DoorBlock constructor", before, oce.toString(), RULE_BLOCK_SET_TYPES)
                }
                "net.minecraft.world.level.block.TrapDoorBlock" -> if (oce.arguments.size == 1) {
                    val argFqn = "net.minecraft.world.level.block.state.properties.BlockSetType"
                    if (targetIdx != null && !targetIdx.hasSourceOrBinary(argFqn)) continue
                    ctx.addImport(argFqn)
                    val before = oce.toString()
                    oce.addArgument(StaticJavaParser.parseExpression("BlockSetType.OAK"))
                    ctx.record(ctx.lineOf(oce), "Add 1.20.1 BlockSetType argument to TrapDoorBlock constructor", before, oce.toString(), RULE_BLOCK_SET_TYPES)
                }
                "net.minecraft.world.level.block.FenceGateBlock" -> if (oce.arguments.size == 1) {
                    val argFqn = "net.minecraft.world.level.block.state.properties.WoodType"
                    if (targetIdx != null && !targetIdx.hasSourceOrBinary(argFqn)) continue
                    ctx.addImport(argFqn)
                    val before = oce.toString()
                    oce.addArgument(StaticJavaParser.parseExpression("WoodType.OAK"))
                    ctx.record(ctx.lineOf(oce), "Add 1.20.1 WoodType argument to FenceGateBlock constructor", before, oce.toString(), RULE_BLOCK_SET_TYPES)
                }
            }
        }
    }

    private fun rewriteTextureStitchAtlas(ctx: FileRewriteContext) {
        val modId = ctx.defaultModId ?: return
        for (md in ctx.cu.findAll(MethodDeclaration::class.java).toList()) {
            val isStitchPre = md.parameters.any { p ->
                val pt = p.type.asString()
                pt == "TextureStitchEvent.Pre" || pt.endsWith(".TextureStitchEvent.Pre")
            }
            if (!isStitchPre) continue
            val sprites = mutableListOf<String>()
            val enclosingTd = md.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            val rlRegex = Regex("""new\s+ResourceLocation\s*\(\s*([^,]+)\s*,\s*"([^"]+)"\s*\)""")
            fun extractSprite(exprStr: String): String? {
                val m = rlRegex.find(exprStr) ?: return null
                val ns = m.groupValues[1].trim().removeSurrounding("\"").let { if (it.endsWith("MODID") || it.endsWith("MOD_ID")) modId else it }
                return "$ns:${m.groupValues[2]}"
            }
            for (mc in md.findAll(MethodCallExpr::class.java)) {
                if (mc.nameAsString == "addSprite" && mc.arguments.size == 1) {
                    val arg = mc.arguments[0]
                    val sprite = extractSprite(arg.toString()) ?: (arg as? NameExpr)?.let { ne ->
                        enclosingTd?.fields?.firstNotNullOfOrNull { fd ->
                            fd.variables.firstOrNull { it.nameAsString == ne.nameAsString }
                                ?.initializer?.orElse(null)?.toString()?.let(::extractSprite)
                        }
                    }
                    if (sprite != null) {
                        sprites += sprite
                    }
                }
            }
            if (sprites.isNotEmpty()) {
                val atlasJson = buildJsonObject {
                    put("sources", buildJsonArray {
                        for (s in sprites.distinct()) {
                            add(buildJsonObject {
                                put("type", "single")
                                put("resource", s)
                            })
                        }
                    })
                }
                val body = prettyJson.encodeToString(atlasJson) + "\n"
                ctx.sdkContext.recordGeneratedJson(
                    ctx.project,
                    Forge1192SdkContext.JsonEmission(
                        relPath = "assets/$modId/atlases/blocks.json",
                        jsonBody = body,
                        description = "Generate 1.20.1 atlas sprite sources from TextureStitchEvent.Pre",
                    ),
                )
            }
            // Clear body & annotations so removed TextureStitchEvent.Pre does not break compile
            if (enclosingTd != null) {
                ctx.sdkContext.recordRemovedStitchListener(ctx.project, typeFqn(ctx.cu, enclosingTd), md.nameAsString)
            }
            val before = md.toString()
            md.remove()
            ctx.record(ctx.lineOf(md), "Remove deleted TextureStitchEvent.Pre subscriber (atlas JSON generated)", before, "", RULE_ATLAS_SPRITES)
            ctx.removeImport("net.minecraftforge.client.event.TextureStitchEvent")
        }
    }

    private fun rewriteClassAndImportRenames(ctx: FileRewriteContext) {
        val mappings = ctx.sdkContext.mappings
        val targetIdx = ctx.sdkContext.targetIndex ?: return
        val pkg = ctx.cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val localDeclaredSimpleNames = ctx.cu.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
        val samePkgSimpleNames = ctx.sourceClassFqns.mapNotNull { fqn ->
            val fqnPkg = fqn.substringBeforeLast('.', "")
            if (fqnPkg == pkg) fqn.substringAfterLast('.') else null
        }.toSet()
        val existingSingleImports = ctx.cu.imports
            .filter { !it.isAsterisk && !it.isStatic }
            .associate { it.nameAsString.substringAfterLast('.') to it.nameAsString }
            .toMutableMap()

        for (imp in ctx.cu.imports.toList()) {
            if (imp.isAsterisk || imp.isStatic) continue
            val fqn = imp.nameAsString
            val mapped = mappings.mapClassName(fqn, targetIdx, dotInner = true)
            if (mapped == fqn) continue
            if (!targetIdx.hasSourceOrBinary(mapped)) continue
            val oldSimple = fqn.substringAfterLast('.')
            val newSimple = mapped.substringAfterLast('.')
            if (oldSimple in localDeclaredSimpleNames || oldSimple in samePkgSimpleNames) continue
            if (oldSimple != newSimple) {
                if (newSimple in localDeclaredSimpleNames || newSimple in samePkgSimpleNames) continue
                val existingMapped = existingSingleImports[newSimple]
                if (existingMapped != null && existingMapped != mapped) continue
            }
            val before = fqn
            imp.setName(mapped)
            existingSingleImports[newSimple] = mapped
            ctx.impMap[newSimple] = mapped
            if (oldSimple != newSimple) {
                ctx.remappedSimpleTypes[oldSimple] = newSimple
            }
            ctx.record(ctx.lineOf(imp), "Remap class import $before -> $mapped", before, mapped, RULE_CLASS_RENAMES)
        }

        // Also handle renamed classes resolved via wildcard package imports (e.g. import net.minecraft.world.level.material.*;)
        val asteriskImports = ctx.cu.imports
            .filter { it.isAsterisk && !it.isStatic }
            .map { it.nameAsString }
            .toSet()
        if (asteriskImports.isNotEmpty()) {
            val referencedSimpleNames = buildSet {
                ctx.cu.findAll(ClassOrInterfaceType::class.java).forEach { if (it.scope.isEmpty) add(it.nameAsString) }
                ctx.cu.findAll(FieldAccessExpr::class.java).forEach { (it.scope as? NameExpr)?.let { n -> add(n.nameAsString) } }
                ctx.cu.findAll(MethodCallExpr::class.java).forEach { (it.scope.orElse(null) as? NameExpr)?.let { n -> add(n.nameAsString) } }
            }
            for ((oldFqn, rawNewFqn) in mappings.classRenames) {
                val newFqn = rawNewFqn.replace('$', '.')
                val oldPkg = oldFqn.substringBeforeLast('.', "")
                val oldSimple = oldFqn.substringAfterLast('.')
                val newPkg = newFqn.substringBeforeLast('.', "")
                val newSimple = newFqn.substringAfterLast('.')
                if (oldPkg !in asteriskImports || oldSimple !in referencedSimpleNames) continue
                if (oldSimple in existingSingleImports || oldSimple in localDeclaredSimpleNames || oldSimple in samePkgSimpleNames) continue
                if (!targetIdx.hasSourceOrBinary(newFqn)) continue
                if (oldSimple != newSimple) {
                    if (newSimple in localDeclaredSimpleNames || newSimple in samePkgSimpleNames) continue
                    val existingMapped = existingSingleImports[newSimple]
                    if (existingMapped != null && existingMapped != newFqn) continue
                    ctx.remappedSimpleTypes[oldSimple] = newSimple
                }
                if (newPkg !in asteriskImports) {
                    ctx.addImport(newFqn)
                }
                existingSingleImports[newSimple] = newFqn
                ctx.impMap[newSimple] = newFqn
            }
        }
        if (ctx.remappedSimpleTypes.isNotEmpty()) {
            for (t in ctx.cu.findAll(ClassOrInterfaceType::class.java)) {
                val newName = ctx.remappedSimpleTypes[t.nameAsString] ?: continue
                if (t.scope.isEmpty) {
                    val before = t.toString()
                    t.setName(newName)
                    ctx.record(ctx.lineOf(t), "Remap type reference $before -> $newName", before, t.toString(), RULE_CLASS_RENAMES)
                }
            }
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java)) {
                val scope = mc.scope.orElse(null) as? NameExpr ?: continue
                val oldSimple = scope.nameAsString
                val newName = ctx.remappedSimpleTypes[oldSimple] ?: continue
                if (isLocalOrParamNamed(scope, oldSimple)) continue
                val shadowedByField = scope.findAncestor(TypeDeclaration::class.java)
                    .map { td -> td.fields.any { f -> f.variables.any { it.nameAsString == oldSimple } } }
                    .orElse(false)
                if (shadowedByField) continue
                val before = mc.toString()
                scope.setName(newName)
                ctx.record(ctx.lineOf(mc), "Remap static call qualifier ${before.substringBefore('.')} -> $newName", before, mc.toString(), RULE_CLASS_RENAMES)
            }
            for (fa in ctx.cu.findAll(FieldAccessExpr::class.java)) {
                val scope = fa.scope as? NameExpr ?: continue
                val oldSimple = scope.nameAsString
                val newName = ctx.remappedSimpleTypes[oldSimple] ?: continue
                if (isLocalOrParamNamed(scope, oldSimple)) continue
                val shadowedByField = scope.findAncestor(TypeDeclaration::class.java)
                    .map { td -> td.fields.any { f -> f.variables.any { it.nameAsString == oldSimple } } }
                    .orElse(false)
                if (shadowedByField) continue
                val before = fa.toString()
                scope.setName(newName)
                ctx.record(ctx.lineOf(fa), "Remap static field qualifier ${before.substringBefore('.')} -> $newName", before, fa.toString(), RULE_CLASS_RENAMES)
            }
        }
    }

    private fun rewriteSdkFieldAndMethodRenames(ctx: FileRewriteContext) {
        val mappings = ctx.sdkContext.mappings
        val targetIdx = ctx.sdkContext.targetIndex ?: return

        for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
            val ownerType = resolveExprType(fa.scope, ctx) ?: continue
            val mappedOwner = mappings.mapClassName(ownerType, targetIdx)
            val targetField = mappings.mapField(mappedOwner, fa.nameAsString, targetIdx) ?: continue
            if (targetField.mojName == fa.nameAsString) continue
            val before = fa.toString()
            fa.setName(targetField.mojName)
            ctx.record(ctx.lineOf(fa), "Rename field ${fa.nameAsString} -> ${targetField.mojName} on $mappedOwner", before, fa.toString(), RULE_SDK_MAPPINGS)
        }

        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            val scope = mc.scope.orElse(null) ?: continue
            val ownerType = resolveExprType(scope, ctx) ?: continue
            val mappedOwner = mappings.mapClassName(ownerType, targetIdx)
            val cands = mappings.mapMethod(mappedOwner, mc.nameAsString, mc.arguments.size, targetIdx)
            if (cands.isEmpty()) continue
            val distinctNames = cands.map { it.mojName }.distinct()
            if (distinctNames.size != 1) continue
            val oldName = mc.nameAsString
            val targetName = distinctNames.single()
            if (targetName == oldName) continue
            val before = mc.toString()
            mc.setName(targetName)
            ctx.record(ctx.lineOf(mc), "Rename method $oldName -> $targetName on $mappedOwner", before, mc.toString(), RULE_SDK_MAPPINGS)
        }
    }

    internal fun applyImportEdits(ctx: FileRewriteContext) {
        for (imp in ctx.cu.imports.toList()) {
            if (!imp.isAsterisk && !imp.isStatic && imp.nameAsString in ctx.importsToRemove) {
                imp.remove()
                ctx.modified = true
            }
        }
        val existing = ctx.cu.imports.filter { !it.isAsterisk && !it.isStatic }.map { it.nameAsString }.toSet()
        for (fqn in ctx.importsToAdd) {
            if (fqn !in existing && fqn !in ctx.importsToRemove) {
                ctx.cu.addImport(fqn)
                ctx.modified = true
            }
        }
    }

    internal fun resolveTypeName(raw: String, ctx: FileRewriteContext): String? {
        val clean = raw.substringBefore('<').trim()
        if ('.' in clean) {
            val first = clean.substringBefore('.')
            ctx.impMap[first]?.let { return "$it.${clean.substringAfter('.')}" }
            if (clean.count { it == '.' } >= 2) return clean
        }
        ctx.impMap[clean]?.let { return it }
        val pkg = ctx.cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val samePkg = if (pkg.isNotEmpty()) "$pkg.$clean" else clean
        if (samePkg in ctx.sourceClassFqns) return samePkg
        for (imp in ctx.cu.imports) {
            if (!imp.isAsterisk || imp.isStatic) continue
            val cand = "${imp.nameAsString}.$clean"
            if (cand in ctx.sourceClassFqns) return cand
            ctx.sdkContext.sourceIndex?.resolveBinaryName(cand)?.let { return it.replace('$', '.') }
            ctx.sdkContext.targetIndex?.resolveBinaryName(cand)?.let { return it.replace('$', '.') }
        }
        return ctx.sdkContext.sourceIndex?.resolveBinaryName(clean)
            ?: ctx.sdkContext.targetIndex?.resolveBinaryName(clean)
    }

    private fun lookupSourceFieldType(ownerFqn: String, fieldName: String, ctx: FileRewriteContext): String? {
        val visited = linkedSetOf<String>()
        val queue = ArrayDeque(listOf(ownerFqn))
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            if (!visited.add(next)) continue
            ctx.sourceFieldTypes[next to fieldName]?.let { return it }
            ctx.sourceHierarchy[next]?.let { queue.addAll(it) }
        }
        return null
    }

    private fun lookupSourceMethodReturnType(ownerFqn: String, methodName: String, ctx: FileRewriteContext): String? {
        val visited = linkedSetOf<String>()
        val queue = ArrayDeque(listOf(ownerFqn))
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            if (!visited.add(next)) continue
            ctx.sourceMethodReturnTypes[next to methodName]?.let { return it }
            ctx.sourceHierarchy[next]?.let { queue.addAll(it) }
        }
        return null
    }

    internal fun resolveExprType(expr: Expression, ctx: FileRewriteContext): String? {
        if (expr is CastExpr) return resolveTypeName(expr.type.asString(), ctx)
        if (expr is ThisExpr) {
            val qual = expr.typeName.orElse(null)?.asString()
            if (qual != null) {
                resolveTypeName(qual, ctx)?.let { return it }
            }
            return expr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { typeFqn(ctx.cu, it) }
        }
        runCatching { expr.calculateResolvedType() }.getOrNull()?.let { rt ->
            if (rt.isReferenceType) return rt.asReferenceType().qualifiedName
            if (rt.isPrimitive) return rt.asPrimitive().describe()
        }
        val callable = expr.findAncestor(CallableDeclaration::class.java).orElse(null)
        fun resolveParamOrTypeVar(typeStr: String): String? {
            val clean = typeStr.substringBefore('<').trim()
            callable?.typeParameters?.firstOrNull { it.nameAsString == clean }?.typeBound?.firstOrNull()?.let { bound ->
                return resolveTypeName(bound.nameWithScope, ctx)
            }
            val td = expr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            if (td != null) {
                td.typeParameters.firstOrNull { it.nameAsString == clean }?.typeBound?.firstOrNull()?.let { bound ->
                    return resolveTypeName(bound.nameWithScope, ctx)
                }
            }
            return resolveTypeName(typeStr, ctx)
        }
        fun resolveFieldTypeBound(ft: String): String {
            val simpleFt = ft.substringBefore('<').trim().substringAfterLast('.')
            if (simpleFt.length == 1 && simpleFt[0].isUpperCase()) {
                val encTd = expr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                encTd?.typeParameters?.firstOrNull { it.nameAsString == simpleFt }
                    ?.typeBound?.firstOrNull()
                    ?.let { b -> resolveTypeName(b.nameWithScope, ctx)?.let { return it } }
            }
            return ft
        }
        when (expr) {
            is NameExpr -> {
                val n = expr.nameAsString
                ctx.impMap[n]?.let { return it }
                inferLambdaParamType(expr, n, ctx)?.let { return it }
                if (callable != null) {
                    callable.parameters.firstOrNull { it.nameAsString == n }?.let {
                        return if (it.type.isPrimitiveType) it.type.asString() else resolveParamOrTypeVar(it.type.asString())
                    }
                    callable.findAll(VariableDeclarator::class.java).firstOrNull { it.nameAsString == n }?.let {
                        return if (it.type.isPrimitiveType) it.type.asString() else resolveParamOrTypeVar(it.type.asString())
                    }
                    callable.findAll(TypePatternExpr::class.java).firstOrNull { it.nameAsString == n }?.let {
                        return if (it.type.isPrimitiveType) it.type.asString() else resolveParamOrTypeVar(it.type.asString())
                    }
                }
                val td = expr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                if (td != null) {
                    lookupSourceFieldType(typeFqn(ctx.cu, td), n, ctx)?.let { return resolveFieldTypeBound(it) }
                }
            }
            is FieldAccessExpr -> {
                val recv = resolveExprType(expr.scope, ctx)
                if (recv != null) {
                    lookupSourceFieldType(recv, expr.nameAsString, ctx)?.let { return resolveFieldTypeBound(it) }
                    lookupSdkFieldType(recv, expr.nameAsString, ctx)?.let { return it }
                }
            }
            is MethodCallExpr -> {
                val recv = expr.scope.orElse(null)?.let { resolveExprType(it, ctx) }
                    ?: expr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { typeFqn(ctx.cu, it) }
                if (recv != null) {
                    lookupSourceMethodReturnType(recv, expr.nameAsString, ctx)?.let { return it }
                    lookupSdkMethodReturnType(recv, expr.nameAsString, expr.arguments.size, ctx)?.let { return it }
                }
            }
        }
        return null
    }

    private fun inferLambdaParamType(expr: NameExpr, name: String, ctx: FileRewriteContext): String? {
        var cur: Node? = expr
        while (cur != null) {
            if (cur is LambdaExpr) {
                val matched = cur.parameters.firstOrNull { it.nameAsString == name }
                if (matched != null) {
                    if (matched.type !is UnknownType) {
                        return resolveTypeName(matched.type.asString(), ctx)
                    }
                    val parentCall = cur.parentNode.orElse(null) as? MethodCallExpr ?: return null
                    val callName = parentCall.nameAsString
                    val firstClassArg = parentCall.arguments.firstOrNull() as? com.github.javaparser.ast.expr.ClassExpr
                    if (firstClassArg != null) {
                        return resolveTypeName(firstClassArg.type.asString(), ctx)
                    }
                    if (callName in setOf("forEach", "removeIf", "anyMatch", "allMatch", "noneMatch", "filter", "map", "flatMap", "ifPresent")) {
                        var targetExpr = parentCall.scope.orElse(null)
                        while (targetExpr is MethodCallExpr && targetExpr.nameAsString == "stream" && targetExpr.arguments.isEmpty()) {
                            targetExpr = targetExpr.scope.orElse(null)
                        }
                        if (targetExpr != null) {
                            findDeclaredAstType(targetExpr)?.let { astType ->
                                if (astType is ClassOrInterfaceType) {
                                    val firstArg = astType.typeArguments.orElse(null)?.firstOrNull()
                                    if (firstArg is ClassOrInterfaceType) {
                                        return resolveTypeName(firstArg.nameWithScope, ctx)
                                    }
                                }
                            }
                        }
                    }
                    return null
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return null
    }

    private fun findDeclaredAstType(expr: Expression): com.github.javaparser.ast.type.Type? {
        return when (expr) {
            is NameExpr -> {
                val n = expr.nameAsString
                val callable = expr.findAncestor(CallableDeclaration::class.java).orElse(null)
                callable?.parameters?.firstOrNull { it.nameAsString == n }?.type
                    ?: callable?.findAll(VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == n }?.type
                    ?: expr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        ?.fields?.flatMap { it.variables }?.firstOrNull { it.nameAsString == n }?.type
            }
            is FieldAccessExpr -> {
                expr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    ?.fields?.flatMap { it.variables }?.firstOrNull { it.nameAsString == expr.nameAsString }?.type
            }
            is MethodCallExpr -> {
                expr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    ?.methods?.firstOrNull { it.nameAsString == expr.nameAsString && it.parameters.size == expr.arguments.size }?.type
            }
            else -> null
        }
    }

    private fun jvmDescriptorToTypeName(desc: String): String? = when {
        desc == "V" || desc.startsWith("[") -> null
        desc == "Z" -> "boolean"
        desc == "B" -> "byte"
        desc == "S" -> "short"
        desc == "C" -> "char"
        desc == "I" -> "int"
        desc == "J" -> "long"
        desc == "F" -> "float"
        desc == "D" -> "double"
        desc.startsWith("L") && desc.endsWith(";") -> desc.substring(1, desc.length - 1).replace('/', '.')
        else -> null
    }

    private fun lookupSdkMethodReturnType(
        ownerFqn: String,
        methodName: String,
        arity: Int,
        ctx: FileRewriteContext,
    ): String? {
        for (idx in listOfNotNull(ctx.sdkContext.sourceIndex, ctx.sdkContext.targetIndex)) {
            val visited = linkedSetOf<String>()
            val queue = ArrayDeque(listOf(ownerFqn))
            while (queue.isNotEmpty()) {
                val next = queue.removeFirst()
                if (!visited.add(next)) continue
                val bin = idx.resolveBinaryName(next)
                if (bin != null) {
                    val types = idx.findMethodByArity(bin, methodName, arity)
                        .mapNotNull { jvmDescriptorToTypeName(it.returnType) }
                        .distinct()
                    if (types.size == 1) return types.single()
                }
                ctx.sourceHierarchy[next]?.let { queue.addAll(it) }
            }
        }
        return null
    }

    private fun lookupSdkFieldType(
        ownerFqn: String,
        fieldName: String,
        ctx: FileRewriteContext,
    ): String? {
        for (idx in listOfNotNull(ctx.sdkContext.sourceIndex, ctx.sdkContext.targetIndex)) {
            val visited = linkedSetOf<String>()
            val queue = ArrayDeque(listOf(ownerFqn))
            while (queue.isNotEmpty()) {
                val next = queue.removeFirst()
                if (!visited.add(next)) continue
                val bin = idx.resolveBinaryName(next)
                if (bin != null) {
                    idx.findField(bin, fieldName)?.let { return jvmDescriptorToTypeName(it.desc) }
                }
                ctx.sourceHierarchy[next]?.let { queue.addAll(it) }
            }
        }
        return null
    }

    internal fun isSubtypeOf(typeFqn: String, ancestorFqn: String, ctx: FileRewriteContext): Boolean {
        val normType = typeFqn.replace('$', '.')
        val normAnc = ancestorFqn.replace('$', '.')
        if (normType == normAnc) return true
        val ancSrcBin = ctx.sdkContext.sourceIndex?.resolveBinaryName(ancestorFqn)
        val ancTgtBin = ctx.sdkContext.targetIndex?.resolveBinaryName(ancestorFqn)
        val visited = linkedSetOf<String>()
        val queue = ArrayDeque(listOf(typeFqn))
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            if (!visited.add(next)) continue
            if (next.replace('$', '.') == normAnc) return true
            ctx.sourceHierarchy[next]?.let { queue.addAll(it) }
            val bin = ctx.sdkContext.sourceIndex?.resolveBinaryName(next)
                ?: ctx.sdkContext.targetIndex?.resolveBinaryName(next)
            if (bin != null) {
                if (ancSrcBin != null && ctx.sdkContext.sourceIndex?.isSubtype(bin, ancSrcBin) == true) return true
                if (ancTgtBin != null && ctx.sdkContext.targetIndex?.isSubtype(bin, ancTgtBin) == true) return true
            }
        }
        return false
    }
}
