package com.modporter.rules.fabric1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * Pure JavaParser AST + symbol-ownership pass applying verified Official 1.21.1 -> unobfuscated
 * Fabric 26.1.2 semantic transformations grounded in real 26.1.2 Minecraft & Fabric API bytecode.
 * Zero raw text/regex replacements, zero filename checks, zero touching comments or unrelated types.
 */
internal class Fabric2612VanillaAndFabricApiPass(
    private val sdk: Fabric2612SdkContext,
) : Pass {
    override val name = "Fabric 1.21.1 -> 26.1.2 Vanilla & Fabric API"
    override val order = 20

    override val registeredRuleIds = setOf(
        "fabric.h2.resource-location-to-identifier",
        "fabric.h2.mc-class-moves",
        "fabric.h2.gui-graphics-extractor",
        "fabric.h2.gui-tint-state",
        "fabric.h2.client-tooltip-component",
        "fabric.h2.tooltip-display-component",
        "fabric.h2.consumable-effects",
        "fabric.h2.food-data-accessor",
        "fabric.h2.input-constants",
        "fabric.h2.game-rules",
        "fabric.h2.payload-type-registry",
        "fabric.h2.creative-tab-api",
        "fabric.h2.screen-extract-api",
        "fabric.h2.sprite-source-registry",
        "fabric.h2.gui-and-debug-mixins",
        "fabric.h2.render-system-cleanup",
        "fabric.h2.util-platform",
        "fabric.h2.util-tracing-executor",
        "fabric.h2.integrated-server-init",
        "fabric.h2.jei-render-helper-mixin",
        "fabric.h2.cloth-autoconfig-client",
        "fabric.h2.model-mixin-moves",
        "fabric.h2.tooltip-lvt-capture",
        "fabric.h2.entity-value-io-mixin",
    ) + Fabric2612WorldAndItemRules.RULE_IDS + Fabric2612ClientUiAndModelRules.RULE_IDS

    private val removedRenderSystemCalls = setOf(
        "enableBlend", "disableBlend", "defaultBlendFunc",
        "enableDepthTest", "disableDepthTest", "blendFunc", "setShaderTexture",
    )

    override fun isApplicable(projectDir: Path): Boolean = Fabric2612ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.21.1" &&
            context.target.platform == "fabric@26.1.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)
    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric2612ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val accepted = mutableListOf<String>()
        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        val targetSolver = sdk.createTargetSolver(info)
        if (targetSolver != null) parserCfg.setSymbolResolver(JavaSymbolSolver(targetSolver))
        val parser = JavaParser(parserCfg)
        fun parseType(src: String) = parser.parseType(src).result.orElseThrow { IllegalStateException("Failed to parse type: $src") }
        fun parseExpr(src: String): Expression = parser.parseExpression<Expression>(src).result.orElseThrow { IllegalStateException("Failed to parse expr: $src") }
        fun parseStmt(src: String): Statement = parser.parseStatement(src).result.orElseThrow { IllegalStateException("Failed to parse stmt: $src") }
        fun parseBlk(src: String): BlockStmt = parser.parseBlock(src).result.orElseThrow { IllegalStateException("Failed to parse block: $src") }
        fun parseAnn(src: String): AnnotationExpr = parser.parseAnnotation(src).result.orElseThrow { IllegalStateException("Failed to parse ann: $src") }

        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in info.allJavaFiles) {
            val result = parser.parse(file)
            if (!result.isSuccessful || result.result.isEmpty) {
                val msg = result.problems.joinToString("; ") { it.message }
                refusals.add(RuleRefusal("fabric.h2.gui-graphics-extractor", file, 1, "Failed to parse Java AST: $msg"))
                continue
            }
            parsed[file] = result.result.get()
        }

        val mixinPkg = info.mixinDeclarations.firstOrNull { it.required }?.packageName
            ?: parsed.values.mapNotNull { it.packageDeclaration.map { p -> p.nameAsString }.orElse(null) }.minByOrNull { it.length }?.let { "$it.mixin" }
            ?: "com.example.mixin"
        val basePkg = mixinPkg.removeSuffix(".mixin").removeSuffix(".mixins")
        var needFoodDataAccessor = false
        var needGuiTintState = false
        var needFoodEffectsBridge = false
        var needLegacyRenderColors = false
        var needLegacyNbt = false
        var needSavedData = false
        var needLegacyEntityQueries = false
        var needLegacyEntityValueIo = false
        val clientRuleState = Fabric2612ClientUiAndModelRules.ClientRuleState()
        val compatPkg = "$basePkg.modporter_compat"
        val tintFqn = "$compatPkg.GuiTintState"
        val foodBridgeFqn = "$compatPkg.FoodConsumableEffectsBridge"
        val drawCompatFqn = "$compatPkg.GuiDrawCompat"
        val itemVisualsFqn = "$compatPkg.LegacyItemVisuals"
        val renderColorsFqn = "$compatPkg.LegacyRenderColors"
        val legacyNbtFqn = "$compatPkg.LegacyNbt"
        val keyCategoriesFqn = "$compatPkg.LegacyKeyCategories"
        val legacyEntityQueriesFqn = "$compatPkg.LegacyEntityAndServerQueries"
        val legacyEntityValueIoFqn = "$compatPkg.LegacyEntityValueIo"
        val validModId = info.modId?.takeIf { it.matches(Regex("[a-z0-9_.-]+")) }

        val knownOfficialTypes = setOf(
            "net.minecraft.resources.ResourceLocation",
            "net.minecraft.resources.Identifier",
            "net.minecraft.world.ItemInteractionResult",
            "net.minecraft.world.InteractionResult",
            "net.minecraft.world.InteractionResultHolder",
            "net.minecraft.client.gui.GuiGraphics",
            "net.minecraft.client.gui.GuiGraphicsExtractor",
            "com.mojang.blaze3d.vertex.PoseStack",
            "org.joml.Matrix3x2fStack",
            "net.minecraft.world.level.GameRules",
            "net.minecraft.world.level.gamerules.GameRules",
            "net.fabricmc.fabric.api.client.rendering.v1.AtlasSourceTypeRegistry",
            "net.fabricmc.fabric.api.client.rendering.v1.SpriteSourceRegistry",
            "net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents",
            "net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents",
            "net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup",
            "net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab",
            "net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroupEntries",
            "net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTabOutput",
            "net.minecraft.client.gui.screens.Screen",
            "net.minecraft.client.gui.components.AbstractWidget",
            "net.minecraft.client.gui.components.AbstractButton",
            "net.minecraft.client.gui.components.Button",
            "net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry",
            "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking",
            "net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.Context",
            "net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking",
            "net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking.Context",
            "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents",
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents",
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents",
            "net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents",
            "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientWorldEvents",
            "net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents",
            "net.minecraft.core.particles.DustParticleOptions",
            "org.joml.Vector3f",
            "net.minecraft.nbt.CompoundTag",
            "net.minecraft.nbt.ListTag",
            "net.minecraft.nbt.Tag",
            "net.minecraft.client.KeyMapping",
            "net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper",
            "net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper",
            "com.mojang.blaze3d.systems.RenderSystem",
            "me.shedaniel.autoconfig.AutoConfig",
            "me.shedaniel.autoconfig.AutoConfigClient",
            "net.minecraft.client.Minecraft",
            "com.mojang.blaze3d.platform.InputConstants",
            "com.mojang.blaze3d.platform.Window",
            "net.minecraft.world.food.FoodData",
            "net.minecraft.world.food.FoodProperties",
            "net.minecraft.world.food.FoodProperties.PossibleEffect",
            "net.minecraft.world.food.FoodProperties.StatusEffectEntry",
            "net.minecraft.world.item.ItemStack",
            "net.minecraft.core.component.DataComponentHolder",
            "net.minecraft.core.component.DataComponents",
            "net.minecraft.world.item.component.TooltipDisplay",
            "com.mojang.blaze3d.platform.NativeImage",
            "net.minecraft.client.renderer.texture.MissingTextureAtlasSprite",
            "net.minecraft.client.renderer.texture.TextureManager",
            "net.minecraft.client.renderer.texture.SpriteContents",
            "net.minecraft.client.gui.Gui",
            "net.minecraft.client.gui.components.DebugScreenOverlay",
            "net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent",
            "net.minecraft.world.level.Level",
            "net.minecraft.world.level.LevelHeightAccessor",
            "net.minecraft.server.level.ServerLevel",
            "net.minecraft.client.multiplayer.ClientLevel",
            "net.minecraft.world.level.ChunkPos",
            "net.minecraft.world.level.chunk.ChunkAccess",
            "net.minecraft.world.level.storage.WorldData",
            "net.minecraft.world.level.storage.PrimaryLevelData",
            "net.minecraft.server.MinecraftServer",
            "net.minecraft.world.item.Item",
            "net.minecraft.world.item.Item.Properties",
            "net.minecraft.world.level.block.Block",
            "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
            "net.minecraft.world.InteractionResultHolder",
            "net.minecraft.world.InteractionResult",
            "net.minecraft.core.Registry",
            "net.minecraft.core.RegistryAccess",
            "net.minecraft.core.registries.BuiltInRegistries",
            "net.minecraft.core.SectionPos",
            "net.minecraft.resources.ResourceKey",
            "net.minecraft.tags.TagKey",
            "net.minecraft.server.players.PlayerList",
            "net.minecraft.server.level.ServerPlayer",
            "net.minecraft.server.network.ServerGamePacketListenerImpl",
            "net.minecraft.world.entity.Entity",
            "net.minecraft.world.entity.player.Player",
            "com.mojang.authlib.GameProfile",
            "net.minecraft.world.level.storage.LevelData",
            "net.minecraft.world.level.saveddata.SavedData",
            "net.minecraft.world.level.saveddata.SavedData.Factory",
            "net.minecraft.world.level.saveddata.SavedDataType",
            "net.minecraft.world.level.saveddata.maps.MapItemSavedData",
            "net.minecraft.world.level.storage.DimensionDataStorage",
            "net.minecraft.world.level.storage.SavedDataStorage",
            "net.minecraft.world.level.storage.ValueInput",
            "net.minecraft.world.level.storage.ValueOutput",
            "net.minecraft.util.datafix.DataFixTypes",
            "net.minecraft.server.level.Ticket",
            "net.minecraft.network.FriendlyByteBuf",
            "net.minecraft.network.RegistryFriendlyByteBuf",
            "net.minecraft.commands.CommandSourceStack",
            "net.minecraft.commands.SharedSuggestionProvider",
            "net.minecraft.world.entity.RelativeMovement",
            "net.minecraft.world.entity.Relative",
            "net.minecraft.client.model.animal.camel.AdultCamelModel",
            "net.fabricmc.fabric.api.blockrenderlayer.v1.BlockRenderLayerMap",
            "net.fabricmc.fabric.api.loot.v3.LootTableEvents",
            "net.fabricmc.fabric.api.loot.v3.LootTableSource",
            "net.minecraft.world.item.CreativeModeTab",
            "net.minecraft.world.item.CreativeModeTab.Builder",
            "net.minecraft.world.item.CreativeModeTab.Output",
            "net.minecraft.core.HolderLookup",
            "net.minecraft.core.HolderLookup.Provider",
            "net.minecraft.core.HolderLookup.RegistryLookup",
            "net.minecraft.core.HolderGetter",
            "net.minecraft.advancements.criterion.ItemPredicate",
            "net.minecraft.advancements.criterion.ItemPredicate.Builder",
            "net.minecraft.advancements.critereon.ItemPredicate",
            "net.minecraft.advancements.critereon.ItemPredicate.Builder",
            "net.minecraft.world.level.block.state.BlockBehaviour",
            "net.minecraft.world.level.block.Blocks",
            "net.minecraft.client.renderer.RenderType",
            "net.minecraft.client.renderer.rendertype.RenderType",
            "net.minecraft.client.renderer.item.ItemProperties",
            "net.minecraft.client.renderer.item.ClampedItemPropertyFunction",
            "net.minecraft.client.renderer.item.ItemPropertyFunction",
            "net.minecraft.client.gui.components.EditBox",
            "net.minecraft.client.gui.components.AbstractSelectionList",
            "net.minecraft.client.gui.components.ObjectSelectionList",
            "net.minecraft.client.gui.components.AbstractSelectionList.Entry",
            "net.minecraft.client.gui.components.ObjectSelectionList.Entry",
            "net.minecraft.client.gui.components.events.GuiEventListener",
            "net.minecraft.client.gui.components.events.ContainerEventHandler",
            "net.minecraft.util.Util",
            "net.minecraft.TracingExecutor",
            "net.minecraft.client.server.IntegratedServer",
            "net.minecraft.server.level.progress.ChunkProgressListenerFactory",
            "net.minecraft.server.level.progress.LevelLoadListener",
            "net.minecraft.world.level.storage.LevelStorageSource",
            "net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess",
            "net.minecraft.server.packs.repository.PackRepository",
            "net.minecraft.server.WorldStem",
            "net.minecraft.server.Services",
            "org.lwjgl.opengl.GL11",
        ) + Fabric2612Mappings.OFFICIAL_1211_TO_2612_CLASSES.keys + Fabric2612Mappings.OFFICIAL_1211_TO_2612_CLASSES.values
        val allTypes = Fabric2612AstResolver.collectProjectTypes(parsed)
        fun resolverFor(cu: CompilationUnit) = Fabric2612AstResolver(
            cu = cu,
            allTypes = allTypes,
            knownMethodReturnTypes = Fabric2612AstResolver.OFFICIAL_METHOD_RETURNS,
            knownFieldTypes = Fabric2612AstResolver.OFFICIAL_FIELD_TYPES,
            hierarchyParents = Fabric2612AstResolver.OFFICIAL_HIERARCHY,
            symbolSolverActive = targetSolver != null,
            knownTypeFqns = knownOfficialTypes,
            typeSolver = targetSolver,
        )

        // Semantically detect if the project calls RenderSystem/GuiGraphics.setShaderColor(r,g,b,a) (zero filename check!)
        val guiTypes = setOf("net.minecraft.client.gui.GuiGraphics", "net.minecraft.client.gui.GuiGraphicsExtractor")
        val projectUsesTint = parsed.values.any { cu ->
            val r = resolverFor(cu)
            cu.findAll(MethodCallExpr::class.java).any { mc ->
                mc.nameAsString == "setShaderColor" && mc.arguments.size == 4 &&
                    mc.scope.map { sc ->
                        val sf = r.resolveExprType(sc)
                        sf == "com.mojang.blaze3d.systems.RenderSystem" || (sf != null && r.isSubtypeOrEqual(sf, guiTypes))
                    }.orElse(false)
            }
        }

        for ((file, cu) in parsed) {
            val r = resolverFor(cu)
            val hitRules = linkedSetOf<String>()

            // Check which Official 1.21.1 classes are imported in this file (used for target-import safety only)
            val hasAtlasRegistryImport = cu.imports.any { !it.isStatic && it.nameAsString == "net.fabricmc.fabric.api.client.rendering.v1.AtlasSourceTypeRegistry" }

            // 1. Identifier.of / ResourceLocation.of -> fromNamespaceAndPath / parse (strictly scoped to Identifier/ResourceLocation)
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "of") continue
                val scopeFqn = mc.scope.map { r.resolveExprType(it) }.orElse(null)
                if (scopeFqn == "net.minecraft.resources.ResourceLocation" || scopeFqn == "net.minecraft.resources.Identifier") {
                    when (mc.arguments.size) {
                        2 -> {
                            mc.setName("fromNamespaceAndPath")
                            hitRules.add("fabric.h2.resource-location-to-identifier")
                        }
                        1 -> {
                            mc.setName("parse")
                            hitRules.add("fabric.h2.resource-location-to-identifier")
                        }
                    }
                }
            }

            // 2. RenderSystem.setShaderColor(r,g,b,a) / GuiGraphics.setShaderColor(r,g,b,a) -> GuiTintState.setColor(...)
            //    Strictly arity 4 + verified MC receiver so 1-arg user helpers like outline.setShaderColor(context) stay untouched!
            var fileUsesTint = false
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString == "setShaderColor" && mc.arguments.size == 4) {
                    val scopeFqn = mc.scope.map { r.resolveExprType(it) }.orElse(null)
                    val isMcTint = scopeFqn == "com.mojang.blaze3d.systems.RenderSystem" ||
                        (scopeFqn != null && r.isSubtypeOrEqual(scopeFqn, guiTypes))
                    if (isMcTint) {
                        needGuiTintState = true
                        fileUsesTint = true
                        val wasQualified = mc.scope.map { it is FieldAccessExpr }.orElse(false)
                        if (wasQualified || !r.isSimpleNameSafeAt(mc, "GuiTintState", tintFqn, willImportTarget = true, allowVarCollision = false)) {
                            mc.setScope(r.buildQualifiedExpr(tintFqn))
                        } else {
                            mc.setScope(NameExpr("GuiTintState"))
                            ensureImport(cu, tintFqn)
                        }
                        mc.setName("setColor")
                        hitRules.add("fabric.h2.gui-tint-state")
                    }
                }
            }

            // 3. PoseStack -> Matrix3x2fStack method calls (STRICTLY PoseStack/Matrix3x2fStack — NEVER java.util.Stack!)
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scopeFqn = mc.scope.map { r.resolveExprType(it) }.orElse(null) ?: continue
                if (!r.isSubtypeOrEqual(scopeFqn, setOf("com.mojang.blaze3d.vertex.PoseStack", "org.joml.Matrix3x2fStack"))) continue
                when (mc.nameAsString) {
                    "pushPose", "push" -> if (mc.arguments.isEmpty()) {
                        mc.setName("pushMatrix")
                        hitRules.add("fabric.h2.gui-graphics-extractor")
                    }
                    "popPose", "pop" -> if (mc.arguments.isEmpty()) {
                        mc.setName("popMatrix")
                        hitRules.add("fabric.h2.gui-graphics-extractor")
                    }
                    "translate" -> if (mc.arguments.size == 3) {
                        mc.arguments.removeAt(2)
                        hitRules.add("fabric.h2.gui-graphics-extractor")
                    }
                    "scale" -> if (mc.arguments.size == 3) {
                        mc.arguments.removeAt(2)
                        hitRules.add("fabric.h2.gui-graphics-extractor")
                    }
                }
            }

            // 3b. Verified MC 1.21.1 -> 26.1.2 world/chunk/height/item-use + client GUI/input/selection-list/item-properties rules
            //     (runs BEFORE step 4's drawString -> text so value-returning drawString calls route to GuiDrawCompat!)
            Fabric2612WorldAndItemRules.applyFileRules(
                file, cu, r, parser, hitRules, refusals, ::ensureImport,
                renderColorsFqn, { needLegacyRenderColors = true },
                legacyNbtFqn, { needLegacyNbt = true },
                compatPkg, { needSavedData = true },
                info.resourceRoots,
                legacyEntityQueriesFqn, { needLegacyEntityQueries = true },
            )
            Fabric2612ClientUiAndModelRules.applyFileRules(
                file, cu, r, parser, drawCompatFqn, itemVisualsFqn, clientRuleState, hitRules, refusals, ::ensureImport,
                keyCategoriesFqn, validModId,
            )

            // 4. GuiGraphics.drawString / blit / blitSprite (strictly GuiGraphics/GuiGraphicsExtractor!)
            var needPipelineImport = false
            var needTintArgImport = false
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scopeFqn = mc.scope.map { r.resolveExprType(it) }.orElse(null) ?: continue
                if (!r.isSubtypeOrEqual(scopeFqn, setOf("net.minecraft.client.gui.GuiGraphics", "net.minecraft.client.gui.GuiGraphicsExtractor"))) continue
                when (mc.nameAsString) {
                    "drawString" -> {
                        mc.setName("text")
                        hitRules.add("fabric.h2.gui-graphics-extractor")
                    }
                    "renderItem" -> if (mc.arguments.size in 3..5) {
                        mc.setName("item")
                        hitRules.add("fabric.h2.gui-graphics-extractor")
                    }
                    "renderFakeItem" -> if (mc.arguments.size in 3..4) {
                        mc.setName("fakeItem")
                        hitRules.add("fabric.h2.gui-graphics-extractor")
                    }
                    "renderItemDecorations" -> if (mc.arguments.size in 4..5) {
                        mc.setName("itemDecorations")
                        hitRules.add("fabric.h2.gui-graphics-extractor")
                    }
                    "renderComponentTooltip" -> if (mc.arguments.size == 4) {
                        mc.setName("setComponentTooltipForNextFrame")
                        hitRules.add("fabric.h2.gui-graphics-extractor")
                    }
                    "renderTooltip" -> if (mc.arguments.size in 4..5) {
                        mc.setName("setTooltipForNextFrame")
                        hitRules.add("fabric.h2.gui-graphics-extractor")
                    }
                    "blit" -> {
                        val args = mc.arguments.toList()
                        if (args.isNotEmpty() && !args[0].toString().startsWith("RenderPipelines.")) {
                            val newArgs = NodeList<Expression>()
                            when (args.size) {
                                7 -> {
                                    newArgs.add(NameExpr("RenderPipelines.GUI_TEXTURED"))
                                    newArgs.add(args[0].clone())
                                    newArgs.add(args[1].clone())
                                    newArgs.add(args[2].clone())
                                    newArgs.add(CastExpr(parseType("float"), EnclosedExpr(args[3].clone())))
                                    newArgs.add(CastExpr(parseType("float"), EnclosedExpr(args[4].clone())))
                                    newArgs.add(args[5].clone())
                                    newArgs.add(args[6].clone())
                                    newArgs.add(IntegerLiteralExpr("256"))
                                    newArgs.add(IntegerLiteralExpr("256"))
                                    if (projectUsesTint || fileUsesTint) {
                                        newArgs.add(MethodCallExpr(NameExpr("GuiTintState"), "color"))
                                        needTintArgImport = true
                                    }
                                    mc.setArguments(newArgs)
                                    needPipelineImport = true
                                    hitRules.add("fabric.h2.gui-graphics-extractor")
                                }
                                10 -> {
                                    newArgs.add(NameExpr("RenderPipelines.GUI_TEXTURED"))
                                    newArgs.add(args[0].clone())
                                    newArgs.add(args[1].clone())
                                    newArgs.add(args[2].clone())
                                    newArgs.add(CastExpr(parseType("float"), EnclosedExpr(args[4].clone())))
                                    newArgs.add(CastExpr(parseType("float"), EnclosedExpr(args[5].clone())))
                                    newArgs.add(args[6].clone())
                                    newArgs.add(args[7].clone())
                                    newArgs.add(args[8].clone())
                                    newArgs.add(args[9].clone())
                                    if (projectUsesTint || fileUsesTint) {
                                        newArgs.add(MethodCallExpr(NameExpr("GuiTintState"), "color"))
                                        needTintArgImport = true
                                    }
                                    mc.setArguments(newArgs)
                                    needPipelineImport = true
                                    hitRules.add("fabric.h2.gui-graphics-extractor")
                                }
                            }
                        }
                    }
                    "blitSprite" -> {
                        val args = mc.arguments.toList()
                        if (args.isNotEmpty() && !args[0].toString().startsWith("RenderPipelines.")) {
                            val newArgs = NodeList<Expression>()
                            when (args.size) {
                                6 -> {
                                    newArgs.add(NameExpr("RenderPipelines.GUI_TEXTURED"))
                                    newArgs.add(args[0].clone())
                                    newArgs.add(args[1].clone())
                                    newArgs.add(args[2].clone())
                                    newArgs.add(args[4].clone())
                                    newArgs.add(args[5].clone())
                                    if (projectUsesTint || fileUsesTint) {
                                        newArgs.add(MethodCallExpr(NameExpr("GuiTintState"), "color"))
                                        needTintArgImport = true
                                    }
                                    mc.setArguments(newArgs)
                                    needPipelineImport = true
                                    hitRules.add("fabric.h2.gui-graphics-extractor")
                                }
                                5 -> {
                                    newArgs.add(NameExpr("RenderPipelines.GUI_TEXTURED"))
                                    newArgs.add(args[0].clone())
                                    newArgs.add(args[1].clone())
                                    newArgs.add(args[2].clone())
                                    newArgs.add(args[3].clone())
                                    newArgs.add(args[4].clone())
                                    if (projectUsesTint || fileUsesTint) {
                                        newArgs.add(MethodCallExpr(NameExpr("GuiTintState"), "color"))
                                        needTintArgImport = true
                                    }
                                    mc.setArguments(newArgs)
                                    needPipelineImport = true
                                    hitRules.add("fabric.h2.gui-graphics-extractor")
                                }
                            }
                        }
                    }
                }
            }
            if (needPipelineImport) ensureImport(cu, "net.minecraft.client.renderer.RenderPipelines")
            if (needTintArgImport) {
                needGuiTintState = true
                ensureImport(cu, tintFqn)
                hitRules.add("fabric.h2.gui-tint-state")
            }

            // 5. ClientTooltipComponent implementations
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                if (!r.hasSuperType(td, setOf("net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent"))) continue
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    if (md.nameAsString == "getHeight" && md.parameters.isEmpty()) {
                        md.addParameter("Font", "font")
                        hitRules.add("fabric.h2.client-tooltip-component")
                    } else if (md.nameAsString == "renderImage" && md.parameters.size == 4) {
                        val p0 = md.parameters[0].clone()
                        val p1 = md.parameters[1].clone()
                        val p2 = md.parameters[2].clone()
                        val p3 = md.parameters[3].clone()
                        md.setName("extractImage")
                        md.parameters.clear()
                        md.addParameter(p0)
                        md.addParameter(p1)
                        md.addParameter(p2)
                        md.addParameter("int", "width")
                        md.addParameter("int", "height")
                        md.addParameter(p3)
                        hitRules.add("fabric.h2.client-tooltip-component")
                    }
                }
            }

            // 6. FoodProperties.effects() -> DataComponents.CONSUMABLE / ApplyStatusEffectsConsumeEffect
            for (fe in cu.findAll(ForEachStmt::class.java).toList()) {
                val varDecl = fe.variableDeclarator
                val varTypeFqn = r.resolveTypeFqn(varDecl.type)?.replace('$', '.')
                val isEffectEntry = varTypeFqn in setOf(
                    "net.minecraft.world.food.FoodProperties.StatusEffectEntry",
                    "net.minecraft.world.food.FoodProperties.PossibleEffect",
                ) || varDecl.typeAsString in setOf("FoodProperties.StatusEffectEntry", "StatusEffectEntry", "FoodProperties.PossibleEffect", "PossibleEffect")
                if (!isEffectEntry) continue
                val iter = fe.iterable as? MethodCallExpr ?: continue
                if (iter.nameAsString != "effects" || iter.arguments.isNotEmpty()) continue
                val getCall = iter.scope.orElse(null) as? MethodCallExpr ?: continue
                if (getCall.nameAsString != "get" || getCall.arguments.size != 1 || getCall.getArgument(0).toString() != "DataComponents.FOOD") continue
                val stackExpr = getCall.scope.orElse(null)?.clone() ?: continue
                val entryName = varDecl.nameAsString
                val parentBlock = fe.parentNode.orElse(null) as? BlockStmt ?: continue
                val idx = parentBlock.statements.indexOf(fe)
                if (idx < 0) continue

                val bodyClone = fe.body.clone()
                for (call in bodyClone.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString == "effect" && call.arguments.isEmpty() &&
                        call.scope.map { it is NameExpr && it.nameAsString == entryName }.orElse(false)
                    ) {
                        call.replace(NameExpr(entryName))
                    }
                }
                val consumableDecl = parseStmt("Consumable _modporterConsumable = $stackExpr.get(DataComponents.CONSUMABLE);")
                val loopStmt = parseStmt(
                    "if (_modporterConsumable != null) for (ConsumeEffect _modporterCe : _modporterConsumable.onConsumeEffects()) " +
                        "if (_modporterCe instanceof ApplyStatusEffectsConsumeEffect _modporterApply) " +
                        "for (MobEffectInstance $entryName : _modporterApply.effects()) $bodyClone"
                )
                parentBlock.statements.removeAt(idx)
                parentBlock.statements.add(idx, loopStmt)
                parentBlock.statements.add(idx, consumableDecl)
                ensureImport(cu, "net.minecraft.world.item.component.Consumable")
                ensureImport(cu, "net.minecraft.world.item.consume_effects.ApplyStatusEffectsConsumeEffect")
                ensureImport(cu, "net.minecraft.world.item.consume_effects.ConsumeEffect")
                hitRules.add("fabric.h2.consumable-effects")
            }

            // 6b. ItemStack.has(DataComponents.HIDE_TOOLTIP) -> getOrDefault(DataComponents.TOOLTIP_DISPLAY, TooltipDisplay.DEFAULT).hideTooltip()
            val tooltipDisplayFqn = "net.minecraft.world.item.component.TooltipDisplay"
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "has" || mc.arguments.size != 1) continue
                val argStr = mc.getArgument(0).toString()
                if (argStr != "DataComponents.HIDE_TOOLTIP" && argStr != "net.minecraft.core.component.DataComponents.HIDE_TOOLTIP") continue
                val scope = mc.scope.orElse(null) ?: continue
                val scopeFqn = r.resolveExprType(scope) ?: continue
                if (!r.isSubtypeOrEqual(scopeFqn, setOf("net.minecraft.world.item.ItemStack", "net.minecraft.core.component.DataComponentHolder"))) continue
                val dcRef = if (argStr.startsWith("net.minecraft.")) "net.minecraft.core.component.DataComponents" else "DataComponents"
                val tdRef = if (r.isSimpleNameSafeAt(mc, "TooltipDisplay", tooltipDisplayFqn, willImportTarget = true, allowVarCollision = false)) {
                    ensureImport(cu, tooltipDisplayFqn)
                    "TooltipDisplay"
                } else {
                    tooltipDisplayFqn
                }
                mc.replace(parseExpr("$scope.getOrDefault($dcRef.TOOLTIP_DISPLAY, $tdRef.DEFAULT).hideTooltip()"))
                hitRules.add("fabric.h2.tooltip-display-component")
            }

            // 7. FoodData.getExhaustionLevel() / setExhaustion(float) -> generated @Accessor mixin
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scope = mc.scope.orElse(null) ?: continue
                val scopeFqn = r.resolveExprType(scope) ?: continue
                if (scopeFqn != "net.minecraft.world.food.FoodData") continue
                val accessorFqn = "$mixinPkg.FoodDataExhaustionAccessor"
                when (mc.nameAsString) {
                    "getExhaustionLevel" -> if (mc.arguments.isEmpty()) {
                        needFoodDataAccessor = true
                        val cast = EnclosedExpr(CastExpr(parseType(accessorFqn), scope.clone()))
                        mc.replace(MethodCallExpr(cast, "modporter\$getExhaustionLevel"))
                        hitRules.add("fabric.h2.food-data-accessor")
                    }
                    "setExhaustion" -> if (mc.arguments.size == 1) {
                        needFoodDataAccessor = true
                        val cast = EnclosedExpr(CastExpr(parseType(accessorFqn), scope.clone()))
                        mc.replace(MethodCallExpr(cast, "modporter\$setExhaustionLevel", NodeList(mc.getArgument(0).clone())))
                        hitRules.add("fabric.h2.food-data-accessor")
                    }
                }
            }

            // 8. GameRules -> net.minecraft.world.level.gamerules.GameRules + ServerLevel guard (handles both imported & qualified!)
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if ((fa.nameAsString == "RULE_NATURAL_REGENERATION" || fa.nameAsString == "NATURAL_REGENERATION") &&
                    r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') == "net.minecraft.world.level.GameRules"
                ) {
                    fa.setName("NATURAL_HEALTH_REGENERATION")
                    hitRules.add("fabric.h2.game-rules")
                }
            }
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString == "getBoolean" && mc.arguments.size == 1 &&
                    mc.getArgument(0).toString().endsWith("NATURAL_HEALTH_REGENERATION")
                ) {
                    val grCall = mc.scope.orElse(null) as? MethodCallExpr ?: continue
                    if (grCall.nameAsString != "getGameRules" || grCall.arguments.isNotEmpty()) continue
                    val levelExpr = grCall.scope.orElse(null) ?: continue
                    val levelFqn = r.resolveExprType(levelExpr) ?: continue
                    if (!r.isSubtypeOrEqual(levelFqn, setOf("net.minecraft.world.level.Level"))) continue
                    val grArg = mc.getArgument(0).toString()
                    val grExpr = if (grArg.contains("net.minecraft.world.")) {
                        "net.minecraft.world.level.gamerules.GameRules.NATURAL_HEALTH_REGENERATION"
                    } else if (r.isSimpleNameSafeAt(mc, "GameRules", "net.minecraft.world.level.GameRules", willImportTarget = true, allowVarCollision = false)) {
                        "GameRules.NATURAL_HEALTH_REGENERATION"
                    } else {
                        "net.minecraft.world.level.gamerules.GameRules.NATURAL_HEALTH_REGENERATION"
                    }
                    val repl = parseExpr(
                        "($levelExpr instanceof net.minecraft.server.level.ServerLevel _sl ? _sl.getGameRules().get($grExpr) : true)"
                    )
                    mc.replace(repl)
                    hitRules.add("fabric.h2.game-rules")
                }
            }

            // 9. Fabric API PayloadTypeRegistry.playS2C()/playC2S() -> clientboundPlay()/serverboundPlay()
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scopeFqn = mc.scope.map { r.resolveExprType(it) }.orElse(null)
                if (scopeFqn == "net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry" && mc.arguments.isEmpty()) {
                    when (mc.nameAsString) {
                        "playS2C" -> {
                            mc.setName("clientboundPlay")
                            hitRules.add("fabric.h2.payload-type-registry")
                        }
                        "playC2S" -> {
                            mc.setName("serverboundPlay")
                            hitRules.add("fabric.h2.payload-type-registry")
                        }
                    }
                }
            }

            // 9b. Fabric API itemgroup.v1 -> creativetab.v1 (ItemGroupEvents -> CreativeModeTabEvents,
            //     modifyEntriesEvent -> modifyOutputEvent, entries.add -> entries.accept)
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scopeFqn = mc.scope.map { r.resolveExprType(it) }.orElse(null)
                if (scopeFqn == "net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents" ||
                    scopeFqn == "net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents"
                ) {
                    if (mc.nameAsString == "modifyEntriesEvent" && mc.arguments.size == 1) {
                        mc.setName("modifyOutputEvent")
                        hitRules.add("fabric.h2.creative-tab-api")
                    }
                    // Also rewrite lambda parameter calls `entries.add(...)` -> `entries.accept(...)` inside .register(entries -> ...)
                    val parent = mc.parentNode.orElse(null) as? MethodCallExpr
                    if (parent != null && parent.nameAsString == "register" && parent.arguments.size == 1) {
                        val lambda = parent.getArgument(0) as? LambdaExpr
                        val paramName = lambda?.parameters?.singleOrNull()?.nameAsString
                        if (paramName != null) {
                            for (inner in lambda.body.findAll(MethodCallExpr::class.java).toList()) {
                                if (inner.nameAsString == "add" &&
                                    inner.scope.map { it is NameExpr && it.nameAsString == paramName }.orElse(false)
                                ) {
                                    inner.setName("accept")
                                    hitRules.add("fabric.h2.creative-tab-api")
                                }
                            }
                        }
                    }
                }
                if (scopeFqn == "net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroupEntries" ||
                    scopeFqn == "net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTabOutput"
                ) {
                    if (mc.nameAsString == "add" && mc.arguments.size in 1..2) {
                        mc.setName("accept")
                        hitRules.add("fabric.h2.creative-tab-api")
                    }
                }
            }

            // 9c. MC 26.1.2 Screen / AbstractWidget / AbstractButton extract* renames (strictly on proven subclasses)
            val screenTypes = setOf("net.minecraft.client.gui.screens.Screen")
            val buttonTypes = setOf("net.minecraft.client.gui.components.AbstractButton")
            val widgetTypes = setOf("net.minecraft.client.gui.components.AbstractWidget")
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val isScreen = r.hasSuperType(td, screenTypes)
                val isButton = r.hasSuperType(td, buttonTypes)
                val isWidget = !isButton && r.hasSuperType(td, widgetTypes)
                if (!isScreen && !isButton && !isWidget) continue
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    if (isScreen && md.nameAsString == "render" && md.parameters.size == 4) {
                        md.setName("extractRenderState")
                        md.findAll(MethodCallExpr::class.java).forEach { call ->
                            if (call.nameAsString == "render" && call.arguments.size == 4 &&
                                call.scope.map { it is com.github.javaparser.ast.expr.SuperExpr }.orElse(false)
                            ) {
                                call.setName("extractRenderState")
                            }
                        }
                        hitRules.add("fabric.h2.screen-extract-api")
                    } else if (isScreen && md.nameAsString == "renderBackground" && md.parameters.size == 4) {
                        md.setName("extractBackground")
                        md.findAll(MethodCallExpr::class.java).forEach { call ->
                            if (call.nameAsString == "renderBackground" && call.arguments.size == 4 &&
                                call.scope.map { it is com.github.javaparser.ast.expr.SuperExpr }.orElse(false)
                            ) {
                                call.setName("extractBackground")
                            }
                        }
                        hitRules.add("fabric.h2.screen-extract-api")
                    } else if (isButton && md.nameAsString == "renderWidget" && md.parameters.size == 4) {
                        md.setName("extractContents")
                        md.findAll(MethodCallExpr::class.java).forEach { call ->
                            if (call.nameAsString == "renderWidget" && call.arguments.size == 4 &&
                                call.scope.map { it is com.github.javaparser.ast.expr.SuperExpr }.orElse(false)
                            ) {
                                call.setName("extractContents")
                            }
                        }
                        hitRules.add("fabric.h2.screen-extract-api")
                    } else if (isWidget && md.nameAsString == "renderWidget" && md.parameters.size == 4) {
                        md.setName("extractWidgetRenderState")
                        md.findAll(MethodCallExpr::class.java).forEach { call ->
                            if (call.nameAsString == "renderWidget" && call.arguments.size == 4 &&
                                call.scope.map { it is com.github.javaparser.ast.expr.SuperExpr }.orElse(false)
                            ) {
                                call.setName("extractWidgetRenderState")
                            }
                        }
                        hitRules.add("fabric.h2.screen-extract-api")
                    }
                }
            }
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.arguments.size != 4) continue
                if (mc.nameAsString != "render" && mc.nameAsString != "renderBackground") continue
                val scope = mc.scope.orElse(null)
                val onScreen = when (scope) {
                    null, is com.github.javaparser.ast.expr.ThisExpr, is com.github.javaparser.ast.expr.SuperExpr -> {
                        val enclTd = mc.findAncestor(TypeDeclaration::class.java).orElse(null)
                        enclTd != null && r.hasSuperType(enclTd, screenTypes)
                    }
                    else -> r.resolveExprType(scope)?.let { r.isSubtypeOrEqual(it, screenTypes) } == true
                }
                if (onScreen) {
                    mc.setName(if (mc.nameAsString == "render") "extractRenderState" else "extractBackground")
                    hitRules.add("fabric.h2.screen-extract-api")
                }
            }

            // 10. AtlasSourceTypeRegistry -> SpriteSourceRegistry, SpriteSource API, and NativeImage.apply -> ARGB->ABGR loop
            if (hasAtlasRegistryImport || cu.findAll(MethodCallExpr::class.java).any {
                    it.scope.map { s -> r.resolveExprType(s) == "net.fabricmc.fabric.api.client.rendering.v1.AtlasSourceTypeRegistry" }.orElse(false)
                }
            ) {
                cu.imports.firstOrNull { !it.isStatic && it.nameAsString == "net.fabricmc.fabric.api.client.rendering.v1.AtlasSourceTypeRegistry" }
                    ?.setName("net.fabricmc.fabric.api.client.rendering.v1.SpriteSourceRegistry")
                cu.imports.removeIf { !it.isStatic && it.nameAsString == "net.minecraft.client.renderer.texture.atlas.SpriteSourceType" }

                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    val scopeFqn = mc.scope.map { r.resolveExprType(it) }.orElse(null)
                    if (scopeFqn == "net.fabricmc.fabric.api.client.rendering.v1.AtlasSourceTypeRegistry" && mc.nameAsString == "register") {
                        mc.setScope(NameExpr("SpriteSourceRegistry"))
                        if (mc.arguments.size == 2) {
                            val second = mc.getArgument(1)
                            if (second is FieldAccessExpr && second.nameAsString == "TYPE") {
                                second.setName("CODEC")
                            }
                        }
                        hitRules.add("fabric.h2.sprite-source-registry")
                    }
                }
                for (td in cu.findAll(TypeDeclaration::class.java)) {
                    val implementsSpriteSource = td.findAll(ClassOrInterfaceType::class.java).any {
                        it.nameAsString == "SpriteSource"
                    }
                    if (!implementsSpriteSource) continue
                    for (fd in td.members.filterIsInstance<FieldDeclaration>()) {
                        for (v in fd.variables) {
                            if (v.nameAsString == "TYPE" && v.typeAsString in setOf("SpriteSourceType", "AtlasSourceType")) {
                                v.setType("MapCodec<${td.nameAsString}>")
                                v.setName("CODEC")
                                v.setInitializer(parseExpr("MapCodec.unit(new ${td.nameAsString}())"))
                                hitRules.add("fabric.h2.sprite-source-registry")
                            }
                        }
                    }
                    for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                        if (md.nameAsString == "getType" && md.typeAsString in setOf("SpriteSourceType", "AtlasSourceType") && md.parameters.isEmpty()) {
                            md.setType("MapCodec<? extends SpriteSource>")
                            md.setName("codec")
                            md.setBody(parseBlk("{ return CODEC; }"))
                            hitRules.add("fabric.h2.sprite-source-registry")
                        } else if (md.nameAsString == "load" && md.parameters.size == 2 &&
                            (md.parameters[1].typeAsString in setOf("SpriteRegions", "Output") ||
                                r.resolveTypeFqn(md.parameters[1].type)?.replace('$', '.') in setOf(
                                    "net.minecraft.client.renderer.texture.atlas.SpriteSource.SpriteRegions",
                                    "net.minecraft.client.renderer.texture.atlas.SpriteSource.Output",
                                ))
                        ) {
                            val outParam = "output"
                            val oldParam = md.parameters[1].nameAsString
                            md.setName("run")
                            md.parameters[1].setType("Output")
                            md.parameters[1].setName(outParam)
                            md.findAll(MethodCallExpr::class.java).forEach { call ->
                                if (call.nameAsString == "add" && call.scope.map { it is NameExpr && it.nameAsString == oldParam }.orElse(false)) {
                                    call.setScope(NameExpr(outParam))
                                }
                            }
                            hitRules.add("fabric.h2.sprite-source-registry")
                        }
                    }
                }
                // Replace removed TextureManager.getTexture(id, null) + MissingTextureAtlasSprite check inside hasLegacySheet-style method
                for (md in cu.findAll(MethodDeclaration::class.java)) {
                    val body = md.body.orElse(null) ?: continue
                    val callsMissing = body.findAll(MethodCallExpr::class.java).any {
                        it.scope.map { s -> r.resolveExprType(s) == "net.minecraft.client.renderer.texture.MissingTextureAtlasSprite" }.orElse(false)
                    }
                    val callsGetTexture2 = body.findAll(MethodCallExpr::class.java).any {
                        it.nameAsString == "getTexture" && it.arguments.size == 2 &&
                            it.scope.map { s -> r.resolveExprType(s) == "net.minecraft.client.renderer.texture.TextureManager" }.orElse(false)
                    }
                    if (callsMissing && callsGetTexture2) {
                        val idArg = body.findAll(MethodCallExpr::class.java).first {
                            it.nameAsString == "getTexture" && it.arguments.size == 2
                        }.getArgument(0).clone()
                        val stmts = body.statements
                        val removeIdx = stmts.indexOfFirst { s ->
                            s.findAll(MethodCallExpr::class.java).any { it.nameAsString == "getTexture" && it.arguments.size == 2 }
                        }
                        val retIdx = stmts.indexOfFirst { s ->
                            s is ReturnStmt && s.findAll(MethodCallExpr::class.java).any {
                                it.scope.map { sc -> r.resolveExprType(sc) == "net.minecraft.client.renderer.texture.MissingTextureAtlasSprite" }.orElse(false)
                            }
                        }
                        if (removeIdx >= 0 && retIdx >= 0 && retIdx > removeIdx) {
                            stmts[retIdx] = ReturnStmt(parseExpr("Minecraft.getInstance().getResourceManager().getResource($idArg).isPresent()"))
                            stmts.removeAt(removeIdx)
                            hitRules.add("fabric.h2.sprite-source-registry")
                        }
                    }
                }
                // Replace NativeImage.apply(lambda) with explicit ARGB->ABGR pixel loop (only on NativeImage receiver!)
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "apply" || mc.arguments.size != 1) continue
                    val scope = mc.scope.orElse(null) ?: continue
                    val lambda = mc.getArgument(0) as? LambdaExpr ?: continue
                    val scopeFqn = r.resolveExprType(scope) ?: continue
                    if (scopeFqn != "com.mojang.blaze3d.platform.NativeImage") continue
                    val stmt = mc.parentNode.orElse(null) as? ExpressionStmt ?: continue
                    val block = stmt.parentNode.orElse(null) as? BlockStmt ?: continue
                    val idx = block.statements.indexOf(stmt)
                    if (idx < 0) continue
                    val paramName = lambda.parameters.firstOrNull()?.nameAsString ?: continue
                    val bodyExpr = lambda.body.toString().removeSuffix(";").trim()
                    val imgDecl = parseStmt("var img = $scope;")
                    val loopStmt = parseStmt(
                        """for (int py = 0; py < img.getHeight(); py++) {
                            for (int px = 0; px < img.getWidth(); px++) {
                                int argb = img.getPixel(px, py);
                                int $paramName = (argb & 0xFF00FF00) | ((argb & 0xFF) << 16) | ((argb >>> 16) & 0xFF);
                                img.setPixelABGR(px, py, $bodyExpr);
                            }
                        }"""
                    )
                    block.statements.removeAt(idx)
                    block.statements.add(idx, loopStmt)
                    block.statements.add(idx, imgDecl)
                    hitRules.add("fabric.h2.sprite-source-registry")
                }
            }

            // 11. @Mixin(SpriteContents.class) @Accessor("image") -> @Accessor("originalImage")
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val targets = r.resolveMixinTargets(td)
                if ("net.minecraft.client.renderer.texture.SpriteContents" in targets) {
                    for (ann in td.findAll(AnnotationExpr::class.java)) {
                        if (ann.nameAsString.substringAfterLast('.') == "Accessor") {
                            for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                                if (lit.value == "image") {
                                    lit.setString("originalImage")
                                    hitRules.add("fabric.h2.sprite-source-registry")
                                }
                            }
                        }
                    }
                }
                // 12. @Mixin(Gui.class) / @Mixin(Screen.class) / @Mixin(AbstractWidget.class) render* -> extract*
                //     Verified directly against MC 26.1.2 Gui, Screen, AbstractButton, AbstractWidget bytecode.
                //     Handles bare names ("render"), method+desc ("render(L...;)V"), and full owner+method+desc ("Lnet/minecraft/client/gui/Gui;render(...)V").
                val guiMixinRenames = mapOf(
                    "render" to "extractRenderState",
                    "renderBossOverlay" to "extractBossOverlay",
                    "renderCameraOverlays" to "extractCameraOverlays",
                    "renderSleepOverlay" to "extractSleepOverlay",
                    "renderOverlayMessage" to "extractOverlayMessage",
                    "renderTitle" to "extractTitle",
                    "renderChat" to "extractChat",
                    "renderScoreboardSidebar" to "extractScoreboardSidebar",
                    "renderTabList" to "extractTabList",
                    "renderCrosshair" to "extractCrosshair",
                    "renderEffects" to "extractEffects",
                    "renderHotbarAndDecorations" to "extractHotbarAndDecorations",
                    "renderItemHotbar" to "extractItemHotbar",
                    "renderSelectedItemName" to "extractSelectedItemName",
                    "renderDemoOverlay" to "extractDemoOverlay",
                    "renderPlayerHealth" to "extractPlayerHealth",
                    "renderArmor" to "extractArmor",
                    "renderHearts" to "extractHearts",
                    "renderHeart" to "extractHeart",
                    "renderAirBubbles" to "extractAirBubbles",
                    "renderFood" to "extractFood",
                    "renderVehicleHealth" to "extractVehicleHealth",
                    "renderTextureOverlay" to "extractTextureOverlay",
                    "renderSpyglassOverlay" to "extractSpyglassOverlay",
                    "renderVignette" to "extractVignette",
                    "renderPortalOverlay" to "extractPortalOverlay",
                    "renderConfusionOverlay" to "extractConfusionOverlay",
                    "renderSlot" to "extractSlot",
                    "renderSavingIndicator" to "extractSavingIndicator",
                )
                val screenMixinRenames = mapOf(
                    "render" to "extractRenderState",
                    "renderBackground" to "extractBackground",
                )
                fun remapMixinMethodLit(raw: String, table: Map<String, String>, ownerInternal: String?): String {
                    table[raw]?.let { return it }
                    val paren = raw.indexOf('(')
                    if (paren > 0 && !raw.startsWith("L")) {
                        val mName = raw.substring(0, paren)
                        val mapped = table[mName]
                        if (mapped != null) return mapped + raw.substring(paren)
                    }
                    if (ownerInternal != null && raw.startsWith("L$ownerInternal;")) {
                        val rest = raw.removePrefix("L$ownerInternal;")
                        val rParen = rest.indexOf('(')
                        val mName = if (rParen > 0) rest.substring(0, rParen) else rest
                        val mapped = table[mName]
                        if (mapped != null) {
                            return "L$ownerInternal;$mapped" + if (rParen > 0) rest.substring(rParen) else ""
                        }
                    }
                    return raw
                }
                if ("net.minecraft.client.gui.Gui" in targets) {
                    for (ann in td.findAll(AnnotationExpr::class.java)) {
                        for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                            val updated = remapMixinMethodLit(lit.value, guiMixinRenames, "net/minecraft/client/gui/Gui")
                            if (updated != lit.value) {
                                lit.setString(updated)
                                hitRules.add("fabric.h2.gui-and-debug-mixins")
                            }
                        }
                    }
                }
                if (targets.any { r.isSubtypeOrEqual(it, setOf("net.minecraft.client.gui.screens.Screen")) }) {
                    for (ann in td.findAll(AnnotationExpr::class.java)) {
                        for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                            val updated = remapMixinMethodLit(lit.value, screenMixinRenames, "net/minecraft/client/gui/screens/Screen")
                            if (updated != lit.value) {
                                lit.setString(updated)
                                hitRules.add("fabric.h2.gui-and-debug-mixins")
                            }
                        }
                    }
                }
                // Also rewrite explicit Lnet/minecraft/client/gui/Gui;render* @At targets inside ANY mixin
                for (ann in td.findAll(AnnotationExpr::class.java)) {
                    for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                        if (lit.value.startsWith("Lnet/minecraft/client/gui/Gui;")) {
                            val updated = remapMixinMethodLit(lit.value, guiMixinRenames, "net/minecraft/client/gui/Gui")
                            if (updated != lit.value) {
                                lit.setString(updated)
                                hitRules.add("fabric.h2.gui-and-debug-mixins")
                            }
                        }
                    }
                }
                // 13. @Mixin(DebugScreenOverlay.class) getGameInformation -> extractLines
                if ("net.minecraft.client.gui.components.DebugScreenOverlay" in targets) {
                    for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                        val inject = md.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } as? NormalAnnotationExpr ?: continue
                        val methodLit = inject.pairs.firstOrNull { it.nameAsString == "method" }?.value as? StringLiteralExpr ?: continue
                        if (methodLit.value != "getGameInformation") continue
                        val oldCirName = md.parameters.firstOrNull()?.nameAsString ?: "info"
                        inject.pairs.firstOrNull { it.nameAsString == "at" }?.setValue(parseAnn("@At(\"HEAD\")"))
                        methodLit.setString("extractLines")
                        md.setName("extractLeftLines")
                        md.parameters.clear()
                        md.addParameter("GuiGraphicsExtractor", "graphics")
                        md.addParameter("List<String>", "lines")
                        md.addParameter("boolean", "isLeft")
                        md.addParameter("CallbackInfo", "ci")
                        val body = md.body.orElse(null)
                        if (body != null) {
                            body.findAll(MethodCallExpr::class.java).forEach { call ->
                                if (call.nameAsString == "getReturnValue" && call.arguments.isEmpty() &&
                                    call.scope.map { it is NameExpr && it.nameAsString == oldCirName }.orElse(false)
                                ) {
                                    call.replace(NameExpr("lines"))
                                }
                            }
                            body.statements.add(0, parseStmt("if (!isLeft) return;"))
                        }
                        ensureImport(cu, "net.minecraft.client.gui.GuiGraphicsExtractor")
                        ensureImport(cu, "org.spongepowered.asm.mixin.injection.callback.CallbackInfo")
                        hitRules.add("fabric.h2.gui-and-debug-mixins")
                    }
                }
                // 13b. @Mixin(ItemStack.class) @Inject(method = "getTooltipLines...", locals = LocalCapture.*)
                //      In MC 26.1.2, ItemStack.getTooltipLines allocates `TooltipDisplay` BEFORE `List<Component> list`,
                //      shifting LocalCapture LVT by 1 slot. Insert TooltipDisplay parameter right before List<Component>.
                if ("net.minecraft.world.item.ItemStack" in targets) {
                    for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                        val inject = md.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } as? NormalAnnotationExpr ?: continue
                        val targetsTooltipLines = inject.pairs.any { p ->
                            p.nameAsString == "method" && p.value.findAll(StringLiteralExpr::class.java).any { lit ->
                                lit.value == "getTooltipLines" || lit.value.startsWith("getTooltipLines(")
                            }
                        }
                        if (!targetsTooltipLines) continue
                        val hasLocalCapture = inject.pairs.any { p ->
                            p.nameAsString == "locals" && p.value.toString().contains("CAPTURE")
                        }
                        if (!hasLocalCapture) continue
                        val params = md.parameters
                        val cirIdx = params.indexOfFirst { it.typeAsString.substringBefore('<').substringAfterLast('.') == "CallbackInfoReturnable" }
                        if (cirIdx < 0 || cirIdx + 1 >= params.size) continue
                        val nextType = params[cirIdx + 1].typeAsString.substringBefore('<').substringAfterLast('.')
                        if (nextType == "List") {
                            val tdParam = com.github.javaparser.ast.body.Parameter(
                                parseType("net.minecraft.world.item.component.TooltipDisplay"),
                                "modporter\$tooltipDisplay",
                            )
                            params.add(cirIdx + 1, tdParam)
                            hitRules.add("fabric.h2.tooltip-lvt-capture")
                        }
                    }
                }
                // 13c. @Mixin(Entity.class) (or Entity subtype) @Inject saveWithoutId/addAdditionalSaveData/load/readAdditionalSaveData
                //      In MC 26.1.2, Entity persistence migrated from CompoundTag to ValueOutput/ValueInput,
                //      and Entity.saveWithoutId became void saveWithoutId(ValueOutput).
                if (targets.any { r.isSubtypeOrEqual(it, setOf("net.minecraft.world.entity.Entity")) }) {
                    val pureNbtWrites = setOf(
                        "put", "putBoolean", "putByte", "putShort", "putInt", "putLong",
                        "putFloat", "putDouble", "putString", "putByteArray", "putIntArray",
                        "putLongArray", "putUUID",
                    )
                    val nbtMutators = pureNbtWrites + setOf("remove", "merge")
                    for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                        val inject = md.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } as? NormalAnnotationExpr ?: continue
                        val methodLits = inject.pairs.filter { it.nameAsString == "method" }
                            .flatMap { it.value.findAll(StringLiteralExpr::class.java) }
                        if (methodLits.isEmpty()) continue
                        val writeLits = methodLits.filter { lit ->
                            lit.value == "saveWithoutId" || lit.value.startsWith("saveWithoutId(") ||
                                lit.value == "addAdditionalSaveData" || lit.value.startsWith("addAdditionalSaveData(")
                        }
                        val readLits = methodLits.filter { lit ->
                            lit.value == "load" || lit.value.startsWith("load(") ||
                                lit.value == "readAdditionalSaveData" || lit.value.startsWith("readAdditionalSaveData(")
                        }
                        if (writeLits.isEmpty() && readLits.isEmpty()) continue
                        val params = md.parameters
                        if (params.isEmpty()) continue
                        val p0Fqn = r.resolveTypeFqn(params[0].type)?.replace('$', '.')
                        if (p0Fqn != "net.minecraft.nbt.CompoundTag") continue
                        val lineNo = md.begin.map { it.line }.orElse(1)
                        val hasLocals = inject.pairs.any { it.nameAsString == "locals" }
                        val body = md.body.orElse(null)
                        if ((writeLits.isNotEmpty() && readLits.isNotEmpty()) || params.size != 2 || hasLocals || body == null) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.entity-value-io-mixin",
                                    file,
                                    lineNo,
                                    "[NON_LOSSLESS_FEATURE] Entity persistence @Inject '${md.nameAsString}' has unsupported parameter list, LocalCapture, or mixed targets for 26.1.2 ValueInput/ValueOutput.",
                                )
                            )
                            continue
                        }
                        val isSaveWithoutId = writeLits.any { it.value == "saveWithoutId" || it.value.startsWith("saveWithoutId(") }
                        val cbSimple = params[1].typeAsString.substringBefore('<').substringAfterLast('.')
                        val validCb = if (isSaveWithoutId) cbSimple == "CallbackInfoReturnable" else cbSimple == "CallbackInfo"
                        if (!validCb) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.entity-value-io-mixin",
                                    file,
                                    lineNo,
                                    "[NON_LOSSLESS_FEATURE] Entity persistence @Inject '${md.nameAsString}' has unexpected callback type '$cbSimple'.",
                                )
                            )
                            continue
                        }
                        val nbtName = params[0].nameAsString
                        val cbName = params[1].nameAsString
                        val shadowedNbt = body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { it.nameAsString == nbtName } ||
                            body.findAll(com.github.javaparser.ast.body.Parameter::class.java).any { it.nameAsString == nbtName }
                        if (shadowedNbt) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.entity-value-io-mixin",
                                    file,
                                    lineNo,
                                    "[NON_LOSSLESS_FEATURE] Entity persistence @Inject '${md.nameAsString}' shadows CompoundTag parameter '$nbtName'.",
                                )
                            )
                            continue
                        }
                        val origNbtTypeStr = params[0].type.asString()
                        val ioRef = if (r.isSimpleNameSafeAt(md, "LegacyEntityValueIo", legacyEntityValueIoFqn, willImportTarget = true, allowVarCollision = false)) {
                            ensureImport(cu, legacyEntityValueIoFqn)
                            "LegacyEntityValueIo"
                        } else {
                            legacyEntityValueIoFqn
                        }
                        if (writeLits.isNotEmpty()) {
                            if (isSaveWithoutId && body.findAll(NameExpr::class.java).any { it.nameAsString == cbName }) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h2.entity-value-io-mixin",
                                        file,
                                        lineNo,
                                        "[NON_LOSSLESS_FEATURE] Entity.saveWithoutId became void in 26.1.2; handler '${md.nameAsString}' accesses CallbackInfoReturnable '$cbName'.",
                                    )
                                )
                                continue
                            }
                            val nbtRefs = body.findAll(NameExpr::class.java).filter { it.nameAsString == nbtName }
                            val allPureWrites = nbtRefs.all { ne ->
                                val parent = ne.parentNode.orElse(null)
                                parent is MethodCallExpr &&
                                    parent.scope.orElse(null) === ne &&
                                    parent.nameAsString in pureNbtWrites &&
                                    parent.parentNode.orElse(null) is ExpressionStmt
                            }
                            if (!allPureWrites) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h2.entity-value-io-mixin",
                                        file,
                                        lineNo,
                                        "[NON_LOSSLESS_FEATURE] Entity save @Inject '${md.nameAsString}' reads, removes, escapes, or inspects return value of CompoundTag '$nbtName'; cannot losslessly bridge to write-only ValueOutput in 26.1.2.",
                                    )
                                )
                                continue
                            }
                            for (lit in writeLits) {
                                when {
                                    lit.value.startsWith("saveWithoutId(") ->
                                        lit.setString("saveWithoutId(Lnet/minecraft/world/level/storage/ValueOutput;)V")
                                    lit.value.startsWith("addAdditionalSaveData(") ->
                                        lit.setString("addAdditionalSaveData(Lnet/minecraft/world/level/storage/ValueOutput;)V")
                                }
                            }
                            val voFqn = "net.minecraft.world.level.storage.ValueOutput"
                            val voRef = if (r.isSimpleNameSafeAt(md, "ValueOutput", voFqn, willImportTarget = true, allowVarCollision = true)) {
                                ensureImport(cu, voFqn)
                                "ValueOutput"
                            } else {
                                voFqn
                            }
                            params[0].setType(parseType(voRef))
                            params[0].setName("modporter\$output")
                            if (isSaveWithoutId) {
                                val ciFqn = "org.spongepowered.asm.mixin.injection.callback.CallbackInfo"
                                val ciRef = if (r.isSimpleNameSafeAt(md, "CallbackInfo", ciFqn, willImportTarget = true, allowVarCollision = true)) {
                                    ensureImport(cu, ciFqn)
                                    "CallbackInfo"
                                } else {
                                    ciFqn
                                }
                                params[1].setType(parseType(ciRef))
                            }
                            val tryBlock = BlockStmt()
                            for (stmt in body.statements.toList()) {
                                tryBlock.addStatement(stmt.clone())
                            }
                            val finallyBlock = BlockStmt()
                            finallyBlock.addStatement(parseStmt("$ioRef.storeAll(modporter\$output, $nbtName);"))
                            body.statements.clear()
                            body.addStatement(parseStmt("$origNbtTypeStr $nbtName = new $origNbtTypeStr();"))
                            body.addStatement(com.github.javaparser.ast.stmt.TryStmt(tryBlock, NodeList(), finallyBlock))
                            needLegacyEntityValueIo = true
                            hitRules.add("fabric.h2.entity-value-io-mixin")
                        } else {
                            val nbtRefs = body.findAll(NameExpr::class.java).filter { it.nameAsString == nbtName }
                            val hasMutation = nbtRefs.any { ne ->
                                val parent = ne.parentNode.orElse(null)
                                (parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === ne) ||
                                    (parent is MethodCallExpr && parent.scope.orElse(null) === ne && parent.nameAsString in nbtMutators)
                            }
                            if (hasMutation) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h2.entity-value-io-mixin",
                                        file,
                                        lineNo,
                                        "[NON_LOSSLESS_FEATURE] Entity load @Inject '${md.nameAsString}' mutates CompoundTag '$nbtName', which is read-only under ValueInput in 26.1.2.",
                                    )
                                )
                                continue
                            }
                            for (lit in readLits) {
                                when {
                                    lit.value.startsWith("load(") ->
                                        lit.setString("load(Lnet/minecraft/world/level/storage/ValueInput;)V")
                                    lit.value.startsWith("readAdditionalSaveData(") ->
                                        lit.setString("readAdditionalSaveData(Lnet/minecraft/world/level/storage/ValueInput;)V")
                                }
                            }
                            val viFqn = "net.minecraft.world.level.storage.ValueInput"
                            val viRef = if (r.isSimpleNameSafeAt(md, "ValueInput", viFqn, willImportTarget = true, allowVarCollision = true)) {
                                ensureImport(cu, viFqn)
                                "ValueInput"
                            } else {
                                viFqn
                            }
                            params[0].setType(parseType(viRef))
                            params[0].setName("modporter\$input")
                            body.statements.add(0, parseStmt("$origNbtTypeStr $nbtName = $ioRef.readAll(modporter\$input);"))
                            needLegacyEntityValueIo = true
                            hitRules.add("fabric.h2.entity-value-io-mixin")
                        }
                    }
                }
                // 14. @Mixin(mezz.jei.fabric.platform.RenderHelper.class) TooltipPositioner -> ClientTooltipPositioner
                if ("mezz.jei.fabric.platform.RenderHelper" in targets) {
                    cu.imports.firstOrNull { !it.isStatic && it.nameAsString == "net.minecraft.client.gui.tooltip.TooltipPositioner" }
                        ?.setName("net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipPositioner")
                    for (ann in td.findAll(AnnotationExpr::class.java)) {
                        for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                            if (lit.value.contains("Lnet/minecraft/client/gui/tooltip/TooltipPositioner;")) {
                                lit.setString(lit.value.replace("Lnet/minecraft/client/gui/tooltip/TooltipPositioner;", "Lnet/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipPositioner;"))
                                hitRules.add("fabric.h2.jei-render-helper-mixin")
                            }
                        }
                    }
                }
            }

            // 15. InputConstants.isKeyDown(Window, int) & Minecraft.ON_OSX -> (Util.getPlatform() == Util.OS.OSX)
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString == "isKeyDown" && mc.arguments.size == 2 &&
                    mc.scope.map { r.resolveExprType(it) == "com.mojang.blaze3d.platform.InputConstants" }.orElse(false)
                ) {
                    val keyArg = mc.getArgument(0) as? NameExpr ?: continue
                    val enclosing = mc.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                    for (v in enclosing.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)) {
                        if (v.nameAsString == keyArg.nameAsString && v.typeAsString == "long") {
                            val init = v.initializer.orElse(null) as? MethodCallExpr ?: continue
                            if (init.nameAsString == "getWindow" && init.arguments.isEmpty() &&
                                init.scope.map { r.resolveExprType(it) == "com.mojang.blaze3d.platform.Window" }.orElse(false)
                            ) {
                                v.setType("var")
                                v.setInitializer(init.scope.get().clone())
                                hitRules.add("fabric.h2.input-constants")
                            }
                        }
                    }
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString == "ON_OSX" && r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') == "net.minecraft.client.Minecraft") {
                    val wasQualified = fa.scope is FieldAccessExpr
                    val useQualified = wasQualified || !r.isSimpleNameSafeAt(fa, "Util", "net.minecraft.util.Util", willImportTarget = true, allowVarCollision = false)
                    val utilRef = if (useQualified) "net.minecraft.util.Util" else {
                        ensureImport(cu, "net.minecraft.util.Util")
                        "Util"
                    }
                    fa.replace(parseExpr("($utilRef.getPlatform() == $utilRef.OS.OSX)"))
                    hitRules.add("fabric.h2.util-platform")
                }
            }

            // 16. Remove deleted GlStateManager import, RenderSystem state toggles, TextureManager.bindTexture, GL11.glIsEnabled(GL_BLEND)
            if (cu.imports.removeIf { !it.isStatic && it.nameAsString == "com.mojang.blaze3d.platform.GlStateManager" }) {
                hitRules.add("fabric.h2.render-system-cleanup")
            }
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scopeFqn = mc.scope.map { r.resolveExprType(it) }.orElse(null) ?: continue
                val isRemovedRenderSystem = scopeFqn == "com.mojang.blaze3d.systems.RenderSystem" && mc.nameAsString in removedRenderSystemCalls
                val isRemovedBindTexture = scopeFqn == "net.minecraft.client.renderer.texture.TextureManager" && mc.nameAsString == "bindTexture"
                if (isRemovedRenderSystem || isRemovedBindTexture) {
                    val stmt = mc.parentNode.orElse(null) as? ExpressionStmt ?: continue
                    replaceStatementWithNoop(stmt)
                    hitRules.add("fabric.h2.render-system-cleanup")
                } else if (scopeFqn == "org.lwjgl.opengl.GL11" && mc.nameAsString == "glIsEnabled" &&
                    mc.arguments.size == 1 && mc.getArgument(0).toString() == "GL11.GL_BLEND"
                ) {
                    mc.replace(parseExpr("false"))
                    hitRules.add("fabric.h2.render-system-cleanup")
                }
            }

            // 17. Cloth Config 26.1: AutoConfig.getConfigScreen/getGuiRegistry -> AutoConfigClient.*
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if ((mc.nameAsString == "getConfigScreen" || mc.nameAsString == "getGuiRegistry") &&
                    mc.scope.map { r.resolveStaticTypeExpr(it)?.replace('$', '.') == "me.shedaniel.autoconfig.AutoConfig" }.orElse(false)
                ) {
                    val wasQualified = mc.scope.map { it is FieldAccessExpr }.orElse(false)
                    if (wasQualified || !r.isSimpleNameSafeAt(mc, "AutoConfigClient", "me.shedaniel.autoconfig.AutoConfigClient", willImportTarget = true, allowVarCollision = false)) {
                        mc.setScope(r.buildQualifiedExpr("me.shedaniel.autoconfig.AutoConfigClient"))
                    } else {
                        mc.setScope(NameExpr("AutoConfigClient"))
                        ensureImport(cu, "me.shedaniel.autoconfig.AutoConfigClient")
                    }
                    hitRules.add("fabric.h2.cloth-autoconfig-client")
                }
            }

            // 17b. Util TracingExecutor migration (MC 26.1.2 wraps BACKGROUND_EXECUTOR & IO_POOL in net.minecraft.TracingExecutor)
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val mixinTargets = r.resolveMixinTargets(td)
                if ("net.minecraft.util.Util" in mixinTargets) {
                    var utilMutated = false
                    val tracingFields = setOf("BACKGROUND_EXECUTOR", "IO_POOL")
                    for (fd in td.members.filterIsInstance<FieldDeclaration>()) {
                        if (fd.annotations.none { it.nameAsString.substringAfterLast('.') == "Shadow" }) continue
                        for (v in fd.variables) {
                            if (v.nameAsString in tracingFields) {
                                val typeName = v.typeAsString.substringAfterLast('.')
                                if (typeName == "ExecutorService" || typeName == "Executor") {
                                    v.setType(parseType("TracingExecutor"))
                                    utilMutated = true
                                }
                            }
                        }
                    }
                    for (ae in td.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).toList()) {
                        val targetName = (ae.target as? NameExpr)?.nameAsString ?: continue
                        if (targetName !in tracingFields) continue
                        val rhs = ae.value
                        if (rhs is ObjectCreationExpr && rhs.typeAsString.substringAfterLast('.') == "TracingExecutor") continue
                        ae.setValue(parseExpr("new TracingExecutor(${rhs.clone()})"))
                        utilMutated = true
                    }
                    for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                        val targetsTracingGetter = md.annotations.any { ann ->
                            ann.nameAsString.substringAfterLast('.') == "Inject" &&
                                ann.findAll(StringLiteralExpr::class.java).any {
                                    it.value == "backgroundExecutor" || it.value == "ioPool" || it.value == "nonCriticalIoPool"
                                }
                        }
                        if (!targetsTracingGetter) continue
                        for (p in md.parameters) {
                            val pt = p.type as? ClassOrInterfaceType ?: continue
                            if (pt.nameAsString != "CallbackInfoReturnable") continue
                            pt.typeArguments.ifPresent { args ->
                                if (args.size == 1) {
                                    val argStr = args[0].asString().substringAfterLast('.')
                                    if (argStr == "Executor" || argStr == "ExecutorService") {
                                        args[0] = parseType("TracingExecutor")
                                        utilMutated = true
                                    }
                                }
                            }
                        }
                    }
                    if (utilMutated) {
                        ensureImport(cu, "net.minecraft.TracingExecutor")
                        hitRules.add("fabric.h2.util-tracing-executor")
                    }
                }

                // 17c. IntegratedServer.<init> 1.21.1 (7 args) -> 26.1.2 (8 args, adds Optional<GameRules> before Services,
                //      and replaces ChunkProgressListenerFactory with LevelLoadListener)
                if ("net.minecraft.client.server.IntegratedServer" in mixinTargets) {
                    var initMutated = false
                    for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                        val isCtorInject = md.annotations.any { ann ->
                            ann.nameAsString.substringAfterLast('.') == "Inject" &&
                                ann.findAll(StringLiteralExpr::class.java).any { it.value == "<init>" }
                        }
                        if (!isCtorInject) continue
                        val params = md.parameters
                        if (params.size == 8 && params[7].typeAsString.substringAfterLast('.') == "CallbackInfo") {
                            val p4 = r.resolveTypeFqn(params[4].type)?.replace('$', '.')
                            val p5 = r.resolveTypeFqn(params[5].type)?.replace('$', '.')
                            if (p4 == "net.minecraft.server.WorldStem" && p5 == "net.minecraft.server.Services") {
                                val grParam = com.github.javaparser.ast.body.Parameter(
                                    parseType("Optional<GameRules>"),
                                    "modporter\$gameRules",
                                )
                                params.add(5, grParam)
                                ensureImport(cu, "java.util.Optional")
                                ensureImport(cu, "net.minecraft.world.level.gamerules.GameRules")
                                initMutated = true
                            }
                        }
                    }
                    if (initMutated) {
                        hitRules.add("fabric.h2.integrated-server-init")
                    }
                }

                // 17d. MC 26.1.2 CamelModel split: static mesh construction moved from CamelModel.createBodyLayer()
                //      to AdultCamelModel.createBodyMesh() (verified via 26.1.2 AdultCamelModel bytecode).
                if (mixinTargets == setOf("net.minecraft.client.model.CamelModel") ||
                    mixinTargets == setOf("net.minecraft.client.model.animal.camel.CamelModel")
                ) {
                    val injectorAnns = setOf("Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant")
                    val methodInjectors = td.members.filterIsInstance<MethodDeclaration>().flatMap { md ->
                        md.annotations.filter { it.nameAsString.substringAfterLast('.') in injectorAnns }
                    }
                    val hasShadowOrAccessor = td.members.any { m ->
                        m.annotations.any { it.nameAsString.substringAfterLast('.') in setOf("Shadow", "Accessor", "Invoker", "Overwrite") }
                    }
                    val createBodyLayerLits = mutableListOf<StringLiteralExpr>()
                    var hasOtherInjectorTarget = false
                    for (ann in methodInjectors) {
                        val methodLits = when (ann) {
                            is NormalAnnotationExpr -> ann.pairs.filter { it.nameAsString == "method" }
                                .flatMap { it.value.findAll(StringLiteralExpr::class.java) }
                            else -> emptyList()
                        }
                        if (methodLits.isEmpty()) {
                            hasOtherInjectorTarget = true
                        } else {
                            for (lit in methodLits) {
                                if (lit.value == "createBodyLayer" || lit.value.startsWith("createBodyLayer(")) {
                                    createBodyLayerLits.add(lit)
                                } else {
                                    hasOtherInjectorTarget = true
                                }
                            }
                        }
                    }
                    if (createBodyLayerLits.isNotEmpty()) {
                        if (hasOtherInjectorTarget || hasShadowOrAccessor) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.model-mixin-moves",
                                    file,
                                    td.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] @Mixin(CamelModel.class) mixes createBodyLayer (moved to AdultCamelModel.createBodyMesh in 26.1.2) alongside other CamelModel members; cannot split a single mixin across two target classes automatically.",
                                )
                            )
                        } else {
                            val adultFqn = "net.minecraft.client.model.animal.camel.AdultCamelModel"
                            val mixinAnn = td.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" }
                            if (mixinAnn != null) {
                                for (ce in mixinAnn.findAll(ClassExpr::class.java).toList()) {
                                    val ceFqn = r.resolveTypeFqn(ce.type)?.replace('$', '.')
                                    if (ceFqn == "net.minecraft.client.model.CamelModel" || ceFqn == "net.minecraft.client.model.animal.camel.CamelModel") {
                                        val ref = if (r.isSimpleNameSafeAt(ce, "AdultCamelModel", adultFqn, willImportTarget = true, allowVarCollision = true)) {
                                            ensureImport(cu, adultFqn)
                                            "AdultCamelModel"
                                        } else {
                                            adultFqn
                                        }
                                        ce.setType(parseType(ref))
                                    }
                                }
                            }
                            for (lit in createBodyLayerLits) {
                                val targetsCubeBuilder = lit.findAncestor(AnnotationExpr::class.java).map { ann ->
                                    ann.findAll(StringLiteralExpr::class.java).any { it.value.contains("CubeListBuilder") }
                                }.orElse(false)
                                lit.setString(if (targetsCubeBuilder) "createBodyMesh" else "createBodyLayer")
                            }
                            val stillUsesCamelModel = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "CamelModel" } ||
                                cu.findAll(NameExpr::class.java).any { it.nameAsString == "CamelModel" }
                            if (!stillUsesCamelModel) {
                                cu.imports.removeIf {
                                    !it.isStatic && it.nameAsString in setOf(
                                        "net.minecraft.client.model.CamelModel",
                                        "net.minecraft.client.model.animal.camel.CamelModel",
                                    )
                                }
                            }
                            hitRules.add("fabric.h2.model-mixin-moves")
                        }
                    }
                }
            }

            // 18. Rename ALL resolved Official 1.21.1 -> 26.1.2 type/static-type references & imports
            //     (works for BOTH imported AND unimported FQNs, strictly honoring shadowing!)
            val pass2FqnMap = LinkedHashMap(Fabric2612Mappings.OFFICIAL_1211_TO_2612_CLASSES)
            val pass2ImportedTargets = linkedSetOf<String>()
            for (imp in cu.imports) {
                if (imp.isStatic || imp.isAsterisk) continue
                pass2FqnMap[imp.nameAsString]?.let { pass2ImportedTargets.add(it) }
                if (imp.nameAsString in pass2FqnMap.values) pass2ImportedTargets.add(imp.nameAsString)
            }
            if (r.rewriteTypeReferences(pass2FqnMap, pass2ImportedTargets) > 0) {
                hitRules.add("fabric.h2.resource-location-to-identifier")
            }
            // Update Mixin descriptors for ResourceLocation / GuiGraphics inside proven @Mixin types
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                if (r.resolveMixinTargets(td).isEmpty()) continue
                for (ann in td.findAll(AnnotationExpr::class.java)) {
                    for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                        var v = lit.value
                        for ((oldInt, newInt) in Fabric2612Mappings.OFFICIAL_1211_TO_2612_INTERNAL) {
                            v = v.replace("L$oldInt;", "L$newInt;")
                        }
                        if (v != lit.value) {
                            lit.setString(v)
                            hitRules.add("fabric.h2.gui-and-debug-mixins")
                        }
                    }
                }
            }
            for (imp in cu.imports.toList()) {
                if (imp.isStatic) {
                    val fqn = imp.nameAsString
                    if (imp.isAsterisk) {
                        val mapped = pass2FqnMap[fqn]
                        if (mapped != null && mapped != fqn) {
                            imp.setName(mapped)
                            hitRules.add("fabric.h2.mc-class-moves")
                        }
                    } else if ('.' in fqn) {
                        val owner = fqn.substringBeforeLast('.')
                        val member = fqn.substringAfterLast('.')
                        val mappedOwner = pass2FqnMap[owner]
                        if (mappedOwner != null && mappedOwner != owner) {
                            imp.setName("$mappedOwner.$member")
                            hitRules.add("fabric.h2.mc-class-moves")
                        }
                    }
                    continue
                }
                if (imp.isAsterisk) continue
                val newFqn = pass2FqnMap[imp.nameAsString] ?: continue
                val oldFqn = imp.nameAsString
                if (cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == newFqn }) {
                    imp.remove()
                } else {
                    imp.setName(newFqn)
                }
                when (oldFqn) {
                    "net.minecraft.resources.ResourceLocation" -> hitRules.add("fabric.h2.resource-location-to-identifier")
                    "net.minecraft.client.gui.GuiGraphics", "com.mojang.blaze3d.vertex.PoseStack" -> hitRules.add("fabric.h2.gui-graphics-extractor")
                    "net.minecraft.world.level.GameRules" -> hitRules.add("fabric.h2.game-rules")
                    "net.minecraft.server.level.progress.ChunkProgressListenerFactory" -> hitRules.add("fabric.h2.integrated-server-init")
                    "net.fabricmc.fabric.api.client.rendering.v1.AtlasSourceTypeRegistry" -> hitRules.add("fabric.h2.sprite-source-registry")
                    "net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents",
                    "net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup",
                    "net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroupEntries",
                    -> hitRules.add("fabric.h2.creative-tab-api")
                    else -> hitRules.add("fabric.h2.mc-class-moves")
                }
            }

            if (hitRules.isNotEmpty()) {
                for (ruleId in hitRules) {
                    changes.add(Change(file, 1, "Apply 26.1.2 semantic rule $ruleId (AST + symbol ownership)", file.fileName.toString(), ruleId, Confidence.HIGH, ruleId))
                    accepted.add(ruleId)
                }
                if (write) file.writeText(cu.toString())
            }
        }

        // Cross-file Registry.register(BuiltInRegistries.ITEM/BLOCK, id, ...) -> Properties.setId(ResourceKey)
        val regIdTouched = linkedSetOf<Path>()
        val regIdHits = linkedMapOf<Path, MutableSet<String>>()
        Fabric2612WorldAndItemRules.applyRegistryPropertiesIds(
            parsed, allTypes, ::resolverFor, parser, regIdTouched, regIdHits, ::ensureImport,
        )
        for (f in regIdTouched) {
            for (ruleId in regIdHits[f].orEmpty()) {
                changes.add(Change(f, 1, "Inject 26.1.2 Properties.setId(ResourceKey) for registered item/block", f.fileName.toString(), ruleId, Confidence.HIGH, ruleId))
                accepted.add(ruleId)
            }
            if (write) f.writeText(parsed.getValue(f).toString())
        }

        if (clientRuleState.needGuiDrawCompat) {
            sdk.recordGeneratedJava(
                root,
                Fabric2612SdkContext.GeneratedJava(
                    relPath = drawCompatFqn.replace('.', '/') + ".java",
                    source = Fabric2612ClientUiAndModelRules.generateGuiDrawCompatSource(drawCompatFqn),
                    description = "Generate GuiDrawCompat preserving 1.21.1 GuiGraphics.drawString int x-advance return",
                    ruleId = "fabric.h2.gui-draw-compat",
                    clientOnly = true,
                )
            )
        }

        if (clientRuleState.needItemVisuals) {
            val modIdForVisuals = info.modId?.takeIf { it.matches(Regex("[a-z0-9_.-]+")) }
            if (modIdForVisuals == null) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.item-model-properties",
                        info.fabricModJson ?: root,
                        1,
                        "[NON_LOSSLESS_FEATURE] LegacyItemVisuals property registration requires a valid fabric.mod.json mod id matching [a-z0-9_.-]+ (got '${info.modId ?: "<missing>"}'); refusing to invent a fallback namespace.",
                    )
                )
            } else {
                sdk.recordGeneratedJava(
                    root,
                    Fabric2612SdkContext.GeneratedJava(
                        relPath = itemVisualsFqn.replace('.', '/') + ".java",
                        source = Fabric2612ClientUiAndModelRules.generateLegacyItemVisualsSource(itemVisualsFqn, modIdForVisuals),
                        description = "Generate LegacyItemVisuals bridging 1.21.1 ItemProperties to 26.1.2 RangeSelectItemModelProperty",
                        ruleId = "fabric.h2.item-model-properties",
                        clientOnly = true,
                    )
                )
            }
        }

        if (clientRuleState.needKeyCategories) {
            sdk.recordGeneratedJava(
                root,
                Fabric2612SdkContext.GeneratedJava(
                    relPath = keyCategoriesFqn.replace('.', '/') + ".java",
                    source = Fabric2612ClientUiAndModelRules.generateLegacyKeyCategoriesSource(keyCategoriesFqn),
                    description = "Generate LegacyKeyCategories mapping 1.21.1 String keybind categories to 26.1.2 KeyMapping.Category",
                    ruleId = "fabric.h2.key-mapping-api",
                    clientOnly = true,
                )
            )
        }

        if (needLegacyRenderColors) {
            sdk.recordGeneratedJava(
                root,
                Fabric2612SdkContext.GeneratedJava(
                    relPath = renderColorsFqn.replace('.', '/') + ".java",
                    source = Fabric2612WorldAndItemRules.generateLegacyRenderColorsSource(renderColorsFqn),
                    description = "Generate LegacyRenderColors replacing removed 1.21.1 DustParticleOptions(Vector3f, float)",
                    ruleId = "fabric.h2.level-random-and-particles",
                )
            )
        }

        if (needLegacyNbt) {
            sdk.recordGeneratedJava(
                root,
                Fabric2612SdkContext.GeneratedJava(
                    relPath = legacyNbtFqn.replace('.', '/') + ".java",
                    source = Fabric2612WorldAndItemRules.generateLegacyNbtSource(legacyNbtFqn),
                    description = "Generate LegacyNbt replacing removed 1.21.1 CompoundTag.contains(k, type) and getList(k, type)",
                    ruleId = "fabric.h2.nbt-api",
                )
            )
        }

        if (needLegacyEntityQueries) {
            sdk.recordGeneratedJava(
                root,
                Fabric2612SdkContext.GeneratedJava(
                    relPath = legacyEntityQueriesFqn.replace('.', '/') + ".java",
                    source = Fabric2612WorldAndItemRules.generateLegacyEntityAndServerQueriesSource(legacyEntityQueriesFqn),
                    description = "Generate LegacyEntityAndServerQueries preserving 1.21.1 Entity water/bubble queries and CommandSourceStack.hasPermission(int)",
                    ruleId = "fabric.h2.server-and-player-api",
                )
            )
        }

        if (needLegacyEntityValueIo) {
            sdk.recordGeneratedJava(
                root,
                Fabric2612SdkContext.GeneratedJava(
                    relPath = legacyEntityValueIoFqn.replace('.', '/') + ".java",
                    source = """package ${legacyEntityValueIoFqn.substringBeforeLast('.')};

import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.RecordBuilder;
import java.util.Objects;
import java.util.stream.Stream;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * Generated 26.1.2 ValueInput/ValueOutput CompoundTag bridge for Entity saveWithoutId/load
 * and addAdditionalSaveData/readAdditionalSaveData mixins using vanilla MapCodec delegation.
 */
public final class LegacyEntityValueIo {
    private static final MapCodec<CompoundTag> COMPOUND_MAP_CODEC = new MapCodec<CompoundTag>() {
        @Override
        public <T> Stream<T> keys(DynamicOps<T> ops) {
            return Stream.empty();
        }

        @Override
        public <T> DataResult<CompoundTag> decode(DynamicOps<T> ops, MapLike<T> input) {
            CompoundTag out = new CompoundTag();
            input.entries().forEach(pair -> {
                ops.getStringValue(pair.getFirst()).result().ifPresent(key -> {
                    Tag tag = ops.convertTo(NbtOps.INSTANCE, pair.getSecond());
                    if (tag != null) {
                        out.put(key, tag);
                    }
                });
            });
            return DataResult.success(out);
        }

        @Override
        public <T> RecordBuilder<T> encode(CompoundTag value, DynamicOps<T> ops, RecordBuilder<T> prefix) {
            RecordBuilder<T> builder = prefix;
            for (String key : value.keySet()) {
                Tag tag = value.get(key);
                if (tag != null) {
                    builder = builder.add(ops.createString(key), NbtOps.INSTANCE.convertTo(ops, tag));
                }
            }
            return builder;
        }
    };

    private LegacyEntityValueIo() {}

    public static CompoundTag readAll(ValueInput input) {
        Objects.requireNonNull(input, "input");
        return input.read(COMPOUND_MAP_CODEC).orElseGet(CompoundTag::new);
    }

    public static void storeAll(ValueOutput output, CompoundTag tag) {
        Objects.requireNonNull(output, "output");
        if (tag == null || tag.isEmpty()) {
            return;
        }
        output.store(COMPOUND_MAP_CODEC, tag);
    }
}
""",
                    description = "Generate LegacyEntityValueIo bridging 1.21.1 Entity CompoundTag mixins to 26.1.2 ValueInput/ValueOutput",
                    ruleId = "fabric.h2.entity-value-io-mixin",
                )
            )
        }

        if (needSavedData) {
            if (validModId == null) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.saved-data-type",
                        info.fabricModJson ?: root,
                        1,
                        "[NON_LOSSLESS_FEATURE] LegacySavedDataStorage requires a valid fabric.mod.json mod id matching [a-z0-9_.-]+ (got '${info.modId ?: "<missing>"}'); refusing to invent a fallback namespace.",
                    )
                )
            } else {
                sdk.recordGeneratedJava(
                    root,
                    Fabric2612SdkContext.GeneratedJava(
                        relPath = "$compatPkg.LegacyPersistentData".replace('.', '/') + ".java",
                        source = Fabric2612WorldAndItemRules.generateLegacyPersistentDataSource(compatPkg),
                        description = "Generate LegacyPersistentData interface for 1.21.1 SavedData persistence on 26.1.2",
                        ruleId = "fabric.h2.saved-data-type",
                    )
                )
                sdk.recordGeneratedJava(
                    root,
                    Fabric2612SdkContext.GeneratedJava(
                        relPath = "$compatPkg.LegacySavedData".replace('.', '/') + ".java",
                        source = Fabric2612WorldAndItemRules.generateLegacySavedDataSource(compatPkg),
                        description = "Generate LegacySavedData bridging 1.21.1 SavedData & SavedData.Factory onto 26.1.2",
                        ruleId = "fabric.h2.saved-data-type",
                    )
                )
                sdk.recordGeneratedJava(
                    root,
                    Fabric2612SdkContext.GeneratedJava(
                        relPath = "$compatPkg.LegacySavedDataStorage".replace('.', '/') + ".java",
                        source = Fabric2612WorldAndItemRules.generateLegacySavedDataStorageSource(compatPkg, mixinPkg, validModId),
                        description = "Generate LegacySavedDataStorage bridging 1.21.1 DimensionDataStorage onto 26.1.2 SavedDataType",
                        ruleId = "fabric.h2.saved-data-type",
                    )
                )
                sdk.recordGeneratedJava(
                    root,
                    Fabric2612SdkContext.GeneratedJava(
                        relPath = "$mixinPkg.SavedDataStorageRegistriesAccessor".replace('.', '/') + ".java",
                        source = Fabric2612WorldAndItemRules.generateSavedDataStorageAccessorSource(mixinPkg),
                        description = "Generate SavedDataStorage.registries @Accessor mixin for LegacySavedDataStorage",
                        ruleId = "fabric.h2.saved-data-type",
                    )
                )
                sdk.setGeneratedMixinPackage(root, mixinPkg)
                sdk.addCommonMixin(root, "SavedDataStorageRegistriesAccessor")
            }
        }

        // Rule 6c: Non-inline FoodProperties.effects() loops (triggered ONLY when any remain after inline step 6)
        val nonInlineEffectLoops = mutableListOf<Triple<Path, CompilationUnit, ForEachStmt>>()
        for ((file, cu) in parsed) {
            val r = resolverFor(cu)
            for (fe in cu.findAll(ForEachStmt::class.java).toList()) {
                val varDecl = fe.variableDeclarator
                val varTypeFqn = r.resolveTypeFqn(varDecl.type)?.replace('$', '.')
                val isEffectEntry = varTypeFqn in setOf(
                    "net.minecraft.world.food.FoodProperties.StatusEffectEntry",
                    "net.minecraft.world.food.FoodProperties.PossibleEffect",
                ) || varDecl.typeAsString in setOf("FoodProperties.StatusEffectEntry", "StatusEffectEntry", "FoodProperties.PossibleEffect", "PossibleEffect")
                if (!isEffectEntry) continue
                val iter = fe.iterable as? MethodCallExpr ?: continue
                if (iter.nameAsString != "effects" || iter.arguments.isNotEmpty()) continue
                val fpExpr = iter.scope.orElse(null) ?: continue
                val fpType = r.resolveExprType(fpExpr)?.replace('$', '.') ?: continue
                if (fpType != "net.minecraft.world.food.FoodProperties") continue
                nonInlineEffectLoops.add(Triple(file, cu, fe))
            }
        }
        if (nonInlineEffectLoops.isNotEmpty()) {
            needFoodEffectsBridge = true
            val touchedFiles = linkedSetOf<Path>()
            for ((file, cu, fe) in nonInlineEffectLoops) {
                val r = resolverFor(cu)
                val entryName = fe.variableDeclarator.nameAsString
                val fpExpr = (fe.iterable as MethodCallExpr).scope.get().clone()
                val bridgeRef = if (r.isSimpleNameSafeAt(fe, "FoodConsumableEffectsBridge", foodBridgeFqn, willImportTarget = true, allowVarCollision = false)) {
                    ensureImport(cu, foodBridgeFqn)
                    "FoodConsumableEffectsBridge"
                } else {
                    foodBridgeFqn
                }
                val mobEffRef = if (r.isSimpleNameSafeAt(fe, "MobEffectInstance", "net.minecraft.world.effect.MobEffectInstance", willImportTarget = true, allowVarCollision = false)) {
                    ensureImport(cu, "net.minecraft.world.effect.MobEffectInstance")
                    "MobEffectInstance"
                } else {
                    "net.minecraft.world.effect.MobEffectInstance"
                }
                fe.variableDeclarator.setType(parseType(mobEffRef))
                fe.setIterable(parseExpr("$bridgeRef.effects($fpExpr)"))
                for (call in fe.body.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString == "effect" && call.arguments.isEmpty() &&
                        call.scope.map { it is NameExpr && it.nameAsString == entryName }.orElse(false)
                    ) {
                        call.replace(NameExpr(entryName))
                    }
                }
                touchedFiles.add(file)
                changes.add(Change(file, fe.begin.map { it.line }.orElse(1), "Rewrite non-inline FoodProperties.effects() loop via FoodConsumableEffectsBridge", "FoodProperties.effects()", "FoodConsumableEffectsBridge.effects(...)", Confidence.HIGH, "fabric.h2.consumable-effects"))
                accepted.add("fabric.h2.consumable-effects")
            }
            for ((file, cu) in parsed) {
                val r = resolverFor(cu)
                var bridged = false
                for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString != "get" && mc.nameAsString != "getOrDefault") continue
                    val scope = mc.scope.orElse(null) ?: continue
                    if (scope.toString() == "FoodConsumableEffectsBridge" || scope.toString() == foodBridgeFqn) continue
                    val scopeFqn = r.resolveExprType(scope) ?: continue
                    if (!r.isSubtypeOrEqual(scopeFqn, setOf("net.minecraft.world.item.ItemStack", "net.minecraft.core.component.DataComponentHolder"))) continue
                    val arg0 = mc.arguments.firstOrNull()?.toString() ?: continue
                    if (arg0 != "DataComponents.FOOD" && arg0 != "net.minecraft.core.component.DataComponents.FOOD") continue
                    val bridgeRef = if (r.isSimpleNameSafeAt(mc, "FoodConsumableEffectsBridge", foodBridgeFqn, willImportTarget = true, allowVarCollision = false)) {
                        ensureImport(cu, foodBridgeFqn)
                        "FoodConsumableEffectsBridge"
                    } else {
                        foodBridgeFqn
                    }
                    if (mc.nameAsString == "get" && mc.arguments.size == 1) {
                        mc.replace(parseExpr("$bridgeRef.get(${scope.clone()})"))
                        bridged = true
                    } else if (mc.nameAsString == "getOrDefault" && mc.arguments.size == 2) {
                        val fb = mc.getArgument(1).clone()
                        mc.replace(parseExpr("$bridgeRef.getOrDefault(${scope.clone()}, $fb)"))
                        bridged = true
                    }
                }
                if (bridged) {
                    touchedFiles.add(file)
                    changes.add(Change(file, 1, "Record ItemStack DataComponents.CONSUMABLE effects for FoodProperties via FoodConsumableEffectsBridge", "ItemStack.get/getOrDefault(DataComponents.FOOD)", "FoodConsumableEffectsBridge.get/getOrDefault(...)", Confidence.HIGH, "fabric.h2.consumable-effects"))
                    accepted.add("fabric.h2.consumable-effects")
                }
            }
            if (write) {
                for (f in touchedFiles) {
                    f.writeText(parsed.getValue(f).toString())
                }
            }
        }

        if (needFoodEffectsBridge) {
            sdk.recordGeneratedJava(
                root,
                Fabric2612SdkContext.GeneratedJava(
                    relPath = foodBridgeFqn.replace('.', '/') + ".java",
                    source = """package ${foodBridgeFqn.substringBeforeLast('.')};

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.Consumable;
import net.minecraft.world.item.consume_effects.ApplyStatusEffectsConsumeEffect;
import net.minecraft.world.item.consume_effects.ConsumeEffect;

/**
 * Generated 26.1.2 bridge preserving non-inline FoodProperties.effects() queries by capturing
 * DataComponents.CONSUMABLE ApplyStatusEffectsConsumeEffect entries keyed by FoodProperties
 * reference identity (never equals/hashCode) with weak references to prevent leaks.
 */
public final class FoodConsumableEffectsBridge {
    private static final ReferenceQueue<FoodProperties> QUEUE = new ReferenceQueue<>();
    private static final Map<IdentityWeakKey, List<MobEffectInstance>> EFFECTS = new ConcurrentHashMap<>();

    private FoodConsumableEffectsBridge() {}

    public static FoodProperties get(ItemStack stack) {
        if (stack == null) return null;
        FoodProperties fp = stack.get(DataComponents.FOOD);
        if (fp != null) record(stack, fp);
        return fp;
    }

    public static FoodProperties getOrDefault(ItemStack stack, FoodProperties fallback) {
        if (stack == null || !stack.has(DataComponents.FOOD)) return fallback;
        FoodProperties fp = stack.get(DataComponents.FOOD);
        if (fp == null) return fallback;
        record(stack, fp);
        return fp;
    }

    public static List<MobEffectInstance> effects(FoodProperties food) {
        if (food == null) return List.of();
        drain();
        List<MobEffectInstance> list = EFFECTS.get(new IdentityWeakKey(food, null));
        return list == null ? List.of() : list;
    }

    private static void record(ItemStack stack, FoodProperties fp) {
        drain();
        Consumable consumable = stack.get(DataComponents.CONSUMABLE);
        List<MobEffectInstance> collected = new ArrayList<>();
        if (consumable != null) {
            for (ConsumeEffect ce : consumable.onConsumeEffects()) {
                if (ce instanceof ApplyStatusEffectsConsumeEffect apply) {
                    collected.addAll(apply.effects());
                }
            }
        }
        EFFECTS.put(new IdentityWeakKey(fp, QUEUE), List.copyOf(collected));
    }

    private static void drain() {
        IdentityWeakKey stale;
        while ((stale = (IdentityWeakKey) QUEUE.poll()) != null) {
            EFFECTS.remove(stale);
        }
    }

    private static final class IdentityWeakKey extends WeakReference<FoodProperties> {
        private final int hash;

        IdentityWeakKey(FoodProperties referent, ReferenceQueue<FoodProperties> queue) {
            super(referent, queue);
            this.hash = System.identityHashCode(referent);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof IdentityWeakKey other)) return false;
            FoodProperties a = this.get();
            FoodProperties b = other.get();
            return a != null && a == b;
        }
    }
}
""",
                    description = "Generate FoodConsumableEffectsBridge replacing removed FoodProperties.effects() with identity-keyed weak Consumable cache",
                    ruleId = "fabric.h2.consumable-effects",
                )
            )
        }

        if (needFoodDataAccessor) {
            sdk.recordGeneratedJava(
                root,
                Fabric2612SdkContext.GeneratedJava(
                    relPath = mixinPkg.replace('.', '/') + "/FoodDataExhaustionAccessor.java",
                    source = """package $mixinPkg;

import net.minecraft.world.food.FoodData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(FoodData.class)
public interface FoodDataExhaustionAccessor {
    @Accessor("exhaustionLevel")
    float modporter${'$'}getExhaustionLevel();

    @Accessor("exhaustionLevel")
    void modporter${'$'}setExhaustionLevel(float value);
}
""",
                    description = "Generate FoodData.exhaustionLevel @Accessor mixin (getter/setter removed in 26.1.2)",
                    ruleId = "fabric.h2.food-data-accessor",
                )
            )
            sdk.setGeneratedMixinPackage(root, mixinPkg)
            sdk.addCommonMixin(root, "FoodDataExhaustionAccessor")
        }

        if (needGuiTintState) {
            sdk.recordGeneratedJava(
                root,
                Fabric2612SdkContext.GeneratedJava(
                    relPath = tintFqn.replace('.', '/') + ".java",
                    source = """package ${tintFqn.substringBeforeLast('.')};

/** Generated 26.1.2 tint holder replacing removed RenderSystem.setShaderColor for GUI draws. */
public final class GuiTintState {
    private static int currentArgb = 0xFFFFFFFF;

    private GuiTintState() {}

    public static void setColor(float r, float g, float b, float a) {
        int ai = Math.max(0, Math.min(255, Math.round(a * 255.0f)));
        int ri = Math.max(0, Math.min(255, Math.round(r * 255.0f)));
        int gi = Math.max(0, Math.min(255, Math.round(g * 255.0f)));
        int bi = Math.max(0, Math.min(255, Math.round(b * 255.0f)));
        currentArgb = (ai << 24) | (ri << 16) | (gi << 8) | bi;
    }

    public static int color() {
        return currentArgb;
    }
}
""",
                    description = "Generate GuiTintState replacing removed RenderSystem.setShaderColor for 26.1.2 GUI tinting",
                    ruleId = "fabric.h2.gui-tint-state",
                    clientOnly = true,
                )
            )
        }

        return PassResult(name, changes, refusals = refusals, acceptedMatches = accepted, registeredRuleIds = registeredRuleIds)
    }

    private fun replaceStatementWithNoop(stmt: Statement) {
        val parent = stmt.parentNode.orElse(null)
        if (parent is BlockStmt) {
            parent.statements.remove(stmt)
        } else if (parent is IfStmt) {
            stmt.replace(BlockStmt())
        }
    }

    private fun ensureImport(cu: CompilationUnit, fqn: String) {
        if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }) {
            cu.addImport(fqn)
        }
    }
}
