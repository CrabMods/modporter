package com.modporter.rules.fabric1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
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
        "fabric.h2.biome-spawn-settings",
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
        "fabric.h2.server-player-respawn-mixin",
        "fabric.h2.base-command-block-mixin",
        "fabric.h2.player-list-name-and-id-mixin",
        "fabric.h2.distance-manager-ticket-mixin",
        "fabric.h2.block-entity-inside",
        "fabric.h2.removed-minecraft-server-pvp-mixin",
        "fabric.h2.player-tab-overlay-mixin",
        "fabric.h2.boat-mixin",
        "fabric.h2.entity-mixin-superclass-moves",
        "fabric.h2.conventional-tags-v2",
        "fabric.h2.game-renderer-pick-mixin",
        "fabric.h2.panorama-screenshot",
        "fabric.h2.player-ctor-mixin",
        "fabric.h2.entity-interact-shadow",
        "fabric.h2.item-stack-is-redirect",
        "fabric.h2.removed-mc-mixin-targets",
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
        val info = Fabric2612ProjectLayout.inspect(root, sdk)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val accepted = mutableListOf<String>()
        val localWrites = linkedMapOf<Path, String>()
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
            val result = parser.parse(sdk.readText(root, file))
            if (!result.isSuccessful || result.result.isEmpty) {
                val msg = result.problems.joinToString("; ") { it.message }
                refusals.add(RuleRefusal("fabric.h2.gui-graphics-extractor", file, 1, "Failed to parse Java AST: $msg"))
                continue
            }
            parsed[file] = result.result.get()
        }

        val declaredMixinPkgs = info.mixinDeclarations.mapNotNull { it.packageName?.takeIf { p -> p.isNotBlank() } }.toSet()
        fun isInsideAnyMixinPkg(pkg: String): Boolean = declaredMixinPkgs.any { mp -> pkg == mp || pkg.startsWith("$mp.") }
        val mixinPkg = info.mixinDeclarations.firstOrNull { it.required }?.packageName
            ?: parsed.values.mapNotNull { it.packageDeclaration.map { p -> p.nameAsString }.orElse(null) }.minByOrNull { it.length }?.let { "$it.mixin" }
            ?: "com.example.mixin"
        // SpongeMixin forbids loading non-mixin classes from ANY declared mixin package (or subpackage thereof).
        // Always derive compatPkg strictly outside every declared mixin package (e.g. com.foo.mixin.client -> com.foo.modporter_compat).
        val basePkg = run {
            var cand = mixinPkg
            while (isInsideAnyMixinPkg(cand) && '.' in cand) {
                cand = cand.substringBeforeLast('.')
            }
            cand = cand.removeSuffix(".mixin").removeSuffix(".mixins")
            if (isInsideAnyMixinPkg(cand) || cand.isBlank()) {
                parsed.values.mapNotNull { it.packageDeclaration.map { p -> p.nameAsString }.orElse(null) }
                    .filterNot(::isInsideAnyMixinPkg)
                    .minByOrNull { it.length }
                    ?: "modporter_compat_root"
            } else {
                cand
            }
        }
        var needFoodDataAccessor = false
        var needGuiTintState = false
        var needFoodEffectsBridge = false
        var needLegacyRenderColors = false
        var needLegacyNbt = false
        var needSavedData = false
        var needLegacyEntityQueries = false
        var needLegacyEntityValueIo = false
        var needLegacyChatEvents = false
        var needCauldronDispatcherInvoker = false
        val clientRuleState = Fabric2612ClientUiAndModelRules.ClientRuleState()
        val compatPkg = if (isInsideAnyMixinPkg("$basePkg.modporter_compat")) {
            "modporter_compat.$basePkg"
        } else {
            "$basePkg.modporter_compat"
        }
        val tintFqn = "$compatPkg.GuiTintState"
        val foodBridgeFqn = "$compatPkg.FoodConsumableEffectsBridge"
        val drawCompatFqn = "$compatPkg.GuiDrawCompat"
        val itemVisualsFqn = "$compatPkg.LegacyItemVisuals"
        val renderColorsFqn = "$compatPkg.LegacyRenderColors"
        val legacyNbtFqn = "$compatPkg.LegacyNbt"
        val keyCategoriesFqn = "$compatPkg.LegacyKeyCategories"
        val legacyClientLevelFqn = "$compatPkg.LegacyClientLevelCompat"
        val cauldronInvokerFqn = "$mixinPkg.CauldronDispatcherInvoker"
        val legacyEntityQueriesFqn = "$compatPkg.LegacyEntityAndServerQueries"
        val legacyEntityValueIoFqn = "$compatPkg.LegacyEntityValueIo"
        val legacyChatEventsFqn = "$compatPkg.LegacyChatEvents"
        val validModId = info.modId?.takeIf { it.matches(Regex("[a-z0-9_.-]+")) }

        val knownOfficialTypes = setOf(
            "java.lang.Runnable",
            "net.fabricmc.fabric.api.biome.v1.BiomeModifications",
            "net.fabricmc.fabric.api.biome.v1.BiomeModificationContext",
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
            "net.minecraft.network.chat.ClickEvent",
            "net.minecraft.network.chat.ClickEvent.Action",
            "net.minecraft.network.chat.HoverEvent",
            "net.minecraft.network.chat.HoverEvent.Action",
            "net.minecraft.client.multiplayer.MultiPlayerGameMode",
            "net.minecraft.world.entity.npc.VillagerData",
            "net.minecraft.world.entity.npc.VillagerProfession",
            "net.minecraft.world.entity.npc.villager.VillagerData",
            "net.minecraft.world.entity.npc.villager.VillagerProfession",
            "net.minecraft.world.level.storage.loot.predicates.LootItemCondition",
            "net.minecraft.world.level.storage.loot.predicates.LootItemConditionType",
            "net.minecraft.world.level.BaseCommandBlock",
            "net.minecraft.world.level.BaseCommandBlock.CloseableCommandBlockSource",
            "net.minecraft.server.level.DistanceManager",
            "net.minecraft.world.level.TicketStorage",
            "net.minecraft.server.players.NameAndId",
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
            "net.minecraft.world.entity.InsideBlockEffectApplier",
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

        // Semantically detect if the project calls RenderSystem.setShaderColor(r,g,b,a) or GuiGraphics.{setShaderColor|setColor}(r,g,b,a)
        val guiTypes = setOf("net.minecraft.client.gui.GuiGraphics", "net.minecraft.client.gui.GuiGraphicsExtractor")
        val projectUsesTint = parsed.values.any { cu ->
            val r = resolverFor(cu)
            cu.findAll(MethodCallExpr::class.java).any { mc ->
                mc.arguments.size == 4 &&
                    mc.scope.map { sc ->
                        val sf = r.resolveExprType(sc)
                        (mc.nameAsString == "setShaderColor" && sf == "com.mojang.blaze3d.systems.RenderSystem") ||
                            ((mc.nameAsString == "setShaderColor" || mc.nameAsString == "setColor") && sf != null && r.isSubtypeOrEqual(sf, guiTypes))
                    }.orElse(false)
            }
        }

        for ((file, cu) in parsed) {
            val r = resolverFor(cu)
            val hitRules = linkedSetOf<String>()

            for (call in cu.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "getSpawnSettings" || call.arguments.isNotEmpty()) continue
                val receiver = call.scope.orElse(null) ?: continue
                if (r.resolveExprType(receiver) != "net.fabricmc.fabric.api.biome.v1.BiomeModificationContext") continue
                call.setName("getMobSpawnSettings")
                hitRules.add("fabric.h2.biome-spawn-settings")
            }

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

            // 2. RenderSystem.setShaderColor(r,g,b,a) / GuiGraphics.{setShaderColor|setColor}(r,g,b,a) -> GuiTintState.setColor(...)
            //    Strictly arity 4 + verified MC receiver so 1-arg user helpers like outline.setShaderColor(context) stay untouched!
            var fileUsesTint = false
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.arguments.size == 4 && (mc.nameAsString == "setShaderColor" || mc.nameAsString == "setColor")) {
                    val scopeFqn = mc.scope.map { r.resolveExprType(it) }.orElse(null)
                    val isMcTint = (mc.nameAsString == "setShaderColor" && scopeFqn == "com.mojang.blaze3d.systems.RenderSystem") ||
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

            // 3. 2D GuiGraphics.pose() -> Matrix3x2fStack (STRICTLY 2D GUI matrices; 3D PoseStack in EntityRenderer/ItemInHandRenderer stays PoseStack!)
            val poseFqn = "com.mojang.blaze3d.vertex.PoseStack"
            val matrixFqn = "org.joml.Matrix3x2fStack"
            // The resolver snapshots imports. Keep new types fully qualified while resolving
            // uses and aliases, so every lookup goes through the actual lexical declaration.
            val matrixTypes = mutableListOf<ClassOrInterfaceType>()
            fun matrixType() = parseType(matrixFqn).asClassOrInterfaceType().also { matrixTypes.add(it) }
            fun isMatrix2dScope(expr: Expression) = r.resolveExprType(expr) == matrixFqn
            // 3a. @Shadow pose field inside @Mixin(GuiGraphics.class)
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                if (r.resolveMixinTargets(td).any { it in guiTypes }) {
                    for (fd in td.members.filterIsInstance<FieldDeclaration>()) {
                        if (fd.annotations.none { it.nameAsString.substringAfterLast('.') == "Shadow" }) continue
                        for (v in fd.variables) {
                            if (v.nameAsString == "pose" && r.resolveTypeFqn(v.type) == poseFqn) {
                                v.setType(matrixType())
                                hitRules.add("fabric.h2.gui-graphics-extractor")
                            }
                        }
                    }
                }
            }
            // 3b. Local variables initialized from GuiGraphics.pose() (or another Matrix3x2fStack expr)
            for (vd in cu.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).toList()) {
                if (r.resolveTypeFqn(vd.type) != poseFqn) continue
                val init = vd.initializer.orElse(null)
                if (init == null) {
                    // A blank local can receive its pose later. Only accept a direct,
                    // unambiguous assignment in the declaration's own block.
                    val declaration = vd.parentNode.orElse(null) as? VariableDeclarationExpr ?: continue
                    val stmt = declaration.parentNode.orElse(null) as? ExpressionStmt ?: continue
                    val block = stmt.parentNode.orElse(null) as? BlockStmt ?: continue
                    val writes = block.statements.dropWhile { it !== stmt }.flatMap { it.findAll(AssignExpr::class.java) }
                        .filter { (it.target as? NameExpr)?.nameAsString == vd.nameAsString &&
                            it.findAncestor(TypeDeclaration::class.java).orElse(null) === vd.findAncestor(TypeDeclaration::class.java).orElse(null) }
                    if (writes.none { isMatrix2dScope(it.value) }) continue
                    val assignment = writes.singleOrNull()
                    val statement = assignment?.parentNode?.orElse(null) as? ExpressionStmt
                    if (assignment == null || assignment.operator != AssignExpr.Operator.ASSIGN ||
                        statement?.parentNode?.orElse(null) !== block || declaration.variables.size != 1) {
                        refusals.add(RuleRefusal("fabric.h2.gui-graphics-extractor", file, vd.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] Cannot prove a single GUI matrix assignment for " + vd.nameAsString + "."))
                        continue
                    }
                } else if (!isMatrix2dScope(init)) continue
                vd.setType(matrixType())
                hitRules.add("fabric.h2.gui-graphics-extractor")
            }
            // 3c. Only private methods have a closed set of Java callers in this nest.
            // Bind calls to the original signatures before changing any overload.
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val methods = td.members.filterIsInstance<MethodDeclaration>()
                for ((name, overloads) in methods.groupBy { it.nameAsString }) {
                    if (overloads.none { m -> m.parameters.any { r.resolveTypeFqn(it.type) == poseFqn } }) continue
                    val uses = cu.findAll(MethodCallExpr::class.java).filter { it.nameAsString == name }
                    val refs = cu.findAll(MethodReferenceExpr::class.java).any { it.identifier == name }
                    val bindings = uses.map { call ->
                        val receiver = call.scope.orElse(null)
                        val own = if (receiver == null || receiver.isThisExpr) {
                            call.findAncestor(TypeDeclaration::class.java).orElse(null) === td &&
                                call.findAncestor(ObjectCreationExpr::class.java).map { it.anonymousClassBody.isEmpty }.orElse(true)
                        } else {
                            allTypes[r.resolveExprType(receiver)] === td
                        }
                        val args = call.arguments.map { arg -> r.resolveExprType(arg) }
                        val exact = if (own) overloads.singleOrNull { candidate ->
                            candidate.parameters.size == args.size && candidate.parameters.withIndex().all { (i, p) ->
                                val source = if (args[i] == matrixFqn) poseFqn else args[i]
                                source != null && !p.isVarArgs && r.resolveTypeFqn(p.type) == source
                            }
                        } else null
                        Triple(call, args, exact)
                    }
                    for (md in overloads) {
                        for ((idx, param) in md.parameters.withIndex()) {
                            if (r.resolveTypeFqn(param.type) != poseFqn) continue
                            val possible = bindings.filter { (call, _, target) ->
                                call.arguments.size == md.parameters.size && (target == null || target === md)
                            }
                            if (possible.none { (call, args, _) ->
                                    args[idx] == matrixFqn && (call.scope.isEmpty || call.scope.get().isThisExpr ||
                                        allTypes[r.resolveExprType(call.scope.get())] === td) &&
                                        call.findAncestor(TypeDeclaration::class.java).orElse(null) === td
                                }) continue
                            if (!md.isPrivate || md.annotations.isNotEmpty() || refs ||
                                overloads.any { m -> m.parameters.any { it.isVarArgs || r.resolveTypeFqn(it.type) == matrixFqn } } ||
                                possible.any { (_, args, target) -> target !== md || args[idx] != matrixFqn }
                            ) {
                                refusals.add(RuleRefusal("fabric.h2.gui-graphics-extractor", file, param.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] Cannot prove all callers of ${md.signature} use a GUI matrix at parameter $idx."))
                                continue
                            }
                            param.setType(matrixType())
                            hitRules.add("fabric.h2.gui-graphics-extractor")
                        }
                    }
                }
            }
            if (matrixTypes.isNotEmpty()) {
                val stillUsesPoseStack = cu.findAll(ClassOrInterfaceType::class.java).any {
                    it.nameAsString == "PoseStack"
                } || cu.findAll(NameExpr::class.java).any { it.nameAsString == "PoseStack" }
                if (!stillUsesPoseStack) {
                    cu.imports.removeIf { !it.isStatic && it.nameAsString == "com.mojang.blaze3d.vertex.PoseStack" }
                }
            }
            // 3d. Rewrite Matrix3x2fStack method calls (STRICTLY Matrix3x2fStack — NEVER 3D PoseStack or java.util.Stack!)
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scope = mc.scope.orElse(null) ?: continue
                if (!isMatrix2dScope(scope)) continue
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
                        for (idx in 0..1) {
                            val a = mc.getArgument(idx)
                            if (r.resolveExprType(a) == "double") {
                                mc.setArgument(idx, CastExpr(parseType("float"), EnclosedExpr(a.clone())))
                            }
                        }
                        hitRules.add("fabric.h2.gui-graphics-extractor")
                    }
                    "scale" -> if (mc.arguments.size == 3) {
                        mc.arguments.removeAt(2)
                        for (idx in 0..1) {
                            val a = mc.getArgument(idx)
                            if (r.resolveExprType(a) == "double") {
                                mc.setArgument(idx, CastExpr(parseType("float"), EnclosedExpr(a.clone())))
                            }
                        }
                        hitRules.add("fabric.h2.gui-graphics-extractor")
                    }
                    "mulPose" -> if (mc.arguments.size == 1) {
                        val arg = mc.getArgument(0) as? MethodCallExpr
                        val axisFa = arg?.scope?.orElse(null) as? FieldAccessExpr
                        val axisOwner = axisFa?.let { r.resolveStaticTypeExpr(it.scope)?.replace('$', '.') }
                        if (arg != null && arg.arguments.size == 1 &&
                            axisOwner == "com.mojang.math.Axis" &&
                            axisFa.nameAsString in setOf("ZP", "ZN") &&
                            arg.nameAsString in setOf("rotationDegrees", "rotation")
                        ) {
                            val inner = arg.getArgument(0).clone()
                            val radiansExpr = if (arg.nameAsString == "rotationDegrees") {
                                "((float) Math.toRadians($inner))"
                            } else {
                                "($inner)"
                            }
                            val signedExpr = if (axisFa.nameAsString == "ZN") "(-$radiansExpr)" else radiansExpr
                            mc.setName("rotate")
                            mc.setArguments(NodeList(parseExpr(signedExpr)))
                            hitRules.add("fabric.h2.gui-graphics-extractor")
                        }
                    }
                }
            }

            for (type in matrixTypes) {
                if (r.isSimpleNameSafeAt(type, "Matrix3x2fStack", matrixFqn)) {
                    ensureImport(cu, matrixFqn)
                    type.removeScope()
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
                legacyChatEventsFqn, { needLegacyChatEvents = true },
                cauldronInvokerFqn, { needCauldronDispatcherInvoker = true },
            )
            Fabric2612ClientUiAndModelRules.applyFileRules(
                file, cu, r, parser, drawCompatFqn, itemVisualsFqn, clientRuleState, hitRules, refusals, ::ensureImport,
                keyCategoriesFqn, validModId, legacyClientLevelFqn,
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
                                9 -> {
                                    newArgs.add(NameExpr("RenderPipelines.GUI_TEXTURED"))
                                    newArgs.add(args[0].clone())
                                    newArgs.add(args[1].clone())
                                    newArgs.add(args[2].clone())
                                    newArgs.add(CastExpr(parseType("float"), EnclosedExpr(args[3].clone())))
                                    newArgs.add(CastExpr(parseType("float"), EnclosedExpr(args[4].clone())))
                                    newArgs.add(args[5].clone())
                                    newArgs.add(args[6].clone())
                                    newArgs.add(args[7].clone())
                                    newArgs.add(args[8].clone())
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
                                9 -> {
                                    newArgs.add(NameExpr("RenderPipelines.GUI_TEXTURED"))
                                    for (idx in 0 until 9) newArgs.add(args[idx].clone())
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
                    } else if (isButton && md.nameAsString == "onPress" && md.parameters.isEmpty()) {
                        val inputFqn = "net.minecraft.client.input.InputWithModifiers"
                        val inputRef = if (r.isSimpleNameSafeAt(md, "InputWithModifiers", inputFqn, willImportTarget = true, allowVarCollision = true)) {
                            ensureImport(cu, inputFqn)
                            "InputWithModifiers"
                        } else {
                            inputFqn
                        }
                        val usedNames = buildSet {
                            md.body.ifPresent { b -> b.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).forEach { add(it.identifier) } }
                        }
                        var pName = "modporter\$input"
                        var idx = 1
                        while (pName in usedNames) { pName = "modporter\$input_${idx++}" }
                        md.addParameter(com.github.javaparser.ast.body.Parameter(parseType(inputRef), pName))
                        md.body.ifPresent { b ->
                            for (call in b.findAll(MethodCallExpr::class.java)) {
                                if (call.nameAsString == "onPress" && call.arguments.isEmpty() &&
                                    call.scope.map { it is com.github.javaparser.ast.expr.SuperExpr }.orElse(false)
                                ) {
                                    call.addArgument(NameExpr(pName))
                                }
                            }
                        }
                        hitRules.add("fabric.h2.screen-extract-api")
                    } else if (isButton && md.nameAsString == "renderWidget" && md.parameters.size == 4) {
                        md.setName("extractContents")
                        val directSuperFqn = (td as? com.github.javaparser.ast.body.ClassOrInterfaceDeclaration)
                            ?.extendedTypes?.firstOrNull()?.let { r.resolveTypeFqn(it)?.replace('$', '.') }
                        val directAbstractButton = directSuperFqn == "net.minecraft.client.gui.components.AbstractButton"
                        for (call in md.findAll(MethodCallExpr::class.java).toList()) {
                            if (call.nameAsString == "renderWidget" && call.arguments.size == 4 &&
                                call.scope.map { it is com.github.javaparser.ast.expr.SuperExpr }.orElse(false)
                            ) {
                                if (directAbstractButton) {
                                    val exprStmt = call.parentNode.orElse(null) as? ExpressionStmt
                                    if (exprStmt != null) {
                                        val gExpr = call.getArgument(0).clone()
                                        val ggeFqn = "net.minecraft.client.gui.GuiGraphicsExtractor"
                                        val ggeRef = if (r.isSimpleNameSafeAt(call, "GuiGraphicsExtractor", ggeFqn, willImportTarget = true, allowVarCollision = true)) {
                                            ensureImport(cu, ggeFqn)
                                            "GuiGraphicsExtractor"
                                        } else {
                                            ggeFqn
                                        }
                                        val s1 = parseStmt("this.extractDefaultSprite($gExpr);")
                                        val s2 = parseStmt("this.extractDefaultLabel($gExpr.textRendererForWidget(this, $ggeRef.HoveredTextEffects.NONE));")
                                        val parentBlk = exprStmt.parentNode.orElse(null) as? BlockStmt
                                        if (parentBlk != null) {
                                            val pos = parentBlk.statements.indexOf(exprStmt)
                                            if (pos >= 0) {
                                                parentBlk.statements[pos] = s1
                                                parentBlk.statements.add(pos + 1, s2)
                                            }
                                        } else {
                                            val blk = BlockStmt()
                                            blk.addStatement(s1)
                                            blk.addStatement(s2)
                                            exprStmt.replace(blk)
                                        }
                                    } else {
                                        call.setName("extractContents")
                                    }
                                } else {
                                    call.setName("extractContents")
                                }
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
            val renderableTypes = setOf("net.minecraft.client.gui.components.AbstractWidget", "net.minecraft.client.gui.components.Renderable")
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
                val onRenderableWidget = mc.nameAsString == "render" && scope != null &&
                    scope !is com.github.javaparser.ast.expr.ThisExpr &&
                    scope !is com.github.javaparser.ast.expr.SuperExpr &&
                    r.resolveExprType(scope)?.let { r.isSubtypeOrEqual(it, renderableTypes) } == true
                if (onScreen) {
                    mc.setName(if (mc.nameAsString == "render") "extractRenderState" else "extractBackground")
                    hitRules.add("fabric.h2.screen-extract-api")
                } else if (onRenderableWidget) {
                    mc.setName("extractRenderState")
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
                    val owner = td as? ClassOrInterfaceDeclaration ?: continue
                    if (owner.implementedTypes.none {
                            r.resolveTypeFqn(it) == "net.minecraft.client.renderer.texture.atlas.SpriteSource"
                        }) continue
                    var migratedCodec = false
                    for (fd in td.members.filterIsInstance<FieldDeclaration>()) {
                        for (v in fd.variables) {
                            if (v.nameAsString == "TYPE" && v.typeAsString in setOf("SpriteSourceType", "AtlasSourceType")) {
                                v.setType("MapCodec<${td.nameAsString}>")
                                migratedCodec = true
                                v.setName("CODEC")
                                v.setInitializer(parseExpr("MapCodec.unit(new ${td.nameAsString}())"))
                                hitRules.add("fabric.h2.sprite-source-registry")
                            }
                        }
                    }
                    for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                        // The SDK-backed Yarn pass has already normalized getType to type.
                        if (md.nameAsString in setOf("getType", "type") &&
                            md.typeAsString in setOf("SpriteSourceType", "AtlasSourceType") && md.parameters.isEmpty()) {
                            val returned = md.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt
                            if (!migratedCodec || (returned?.expression?.orElse(null) as? NameExpr)?.nameAsString != "TYPE") {
                                refusals.add(RuleRefusal("fabric.h2.sprite-source-registry", file, md.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] Cannot bind the sprite type accessor to its migrated codec."))
                                continue
                            }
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
                    if (mc.nameAsString !in setOf("apply", "applyToAllPixels") || mc.arguments.size != 1) continue
                    val scope = mc.scope.orElse(null) ?: continue
                    val scopeFqn = r.resolveExprType(scope) ?: continue
                    if (scopeFqn != "com.mojang.blaze3d.platform.NativeImage") continue
                    val lambda = mc.getArgument(0) as? LambdaExpr
                    if (lambda == null || lambda.parameters.size != 1 || !lambda.body.isExpressionStmt) {
                        refusals.add(RuleRefusal("fabric.h2.sprite-source-registry", file, mc.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] Native image pixel conversion requires a single expression lambda."))
                        continue
                    }
                    val stmt = mc.parentNode.orElse(null) as? ExpressionStmt
                    val block = stmt?.parentNode?.orElse(null) as? BlockStmt
                    val names = setOf("img", "px", "py", "argb")
                    val method = mc.findAncestor(MethodDeclaration::class.java).orElse(null)
                    if (block == null || method == null || method.findAll(com.github.javaparser.ast.expr.SimpleName::class.java)
                            .any { it.asString() in names }) {
                        refusals.add(RuleRefusal("fabric.h2.sprite-source-registry", file, mc.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] Pixel loop needs a block and unambiguous temporary names."))
                        continue
                    }
                    val idx = block.statements.indexOfFirst { it === stmt }
                    check(idx >= 0)
                    val paramName = lambda.parameters.single().nameAsString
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
                    // Also rewrite @At(target = ...) descriptors for Entity saveWithoutId/addAdditionalSaveData/load/readAdditionalSaveData
                    val entityIoAtRewrites = mapOf(
                        "Lnet/minecraft/world/entity/Entity;addAdditionalSaveData(Lnet/minecraft/nbt/CompoundTag;)V" to
                            "Lnet/minecraft/world/entity/Entity;addAdditionalSaveData(Lnet/minecraft/world/level/storage/ValueOutput;)V",
                        "Lnet/minecraft/world/entity/Entity;readAdditionalSaveData(Lnet/minecraft/nbt/CompoundTag;)V" to
                            "Lnet/minecraft/world/entity/Entity;readAdditionalSaveData(Lnet/minecraft/world/level/storage/ValueInput;)V",
                        "Lnet/minecraft/world/entity/Entity;saveWithoutId(Lnet/minecraft/nbt/CompoundTag;)Lnet/minecraft/nbt/CompoundTag;" to
                            "Lnet/minecraft/world/entity/Entity;saveWithoutId(Lnet/minecraft/world/level/storage/ValueOutput;)V",
                        "Lnet/minecraft/world/entity/Entity;load(Lnet/minecraft/nbt/CompoundTag;)V" to
                            "Lnet/minecraft/world/entity/Entity;load(Lnet/minecraft/world/level/storage/ValueInput;)V",
                    )
                    for (ann in td.findAll(AnnotationExpr::class.java)) {
                        for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                            val mappedTarget = entityIoAtRewrites[lit.value]
                            if (mappedTarget != null) {
                                lit.setString(mappedTarget)
                                hitRules.add("fabric.h2.entity-value-io-mixin")
                            }
                        }
                    }
                }
                // 13d. Explicit fail-closed guards for removed MC 1.21.1 ServerPlayer respawn fields/methods
                //      and PlayerList.loadPlayerData(ServerPlayer -> NameAndId) in MC 26.1.2 bytecode.
                if ("net.minecraft.server.level.ServerPlayer" in targets) {
                    val removedRespawnFields = setOf("respawnDimension", "respawnPosition", "respawnAngle", "respawnForced")
                    val removedRespawnMethods = setOf("getRespawnDimension", "getRespawnPosition", "getRespawnAngle", "isRespawnForced")
                    for (fd in td.members.filterIsInstance<FieldDeclaration>()) {
                        if (fd.annotations.none { it.nameAsString.substringAfterLast('.') == "Shadow" }) continue
                        for (v in fd.variables) {
                            if (v.nameAsString in removedRespawnFields) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h2.server-player-respawn-mixin",
                                        file,
                                        v.begin.map { it.line }.orElse(1),
                                        "[MISSING_TARGET_SDK] ServerPlayer field '${v.nameAsString}' was removed in 26.1.2 (replaced by ServerPlayer.RespawnConfig respawnConfig); cannot losslessly migrate mixin.",
                                    )
                                )
                            }
                        }
                    }
                    for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                        for (ann in md.annotations) {
                            if (ann.nameAsString.substringAfterLast('.') !in setOf("Inject", "Redirect", "ModifyReturnValue", "Overwrite", "Invoker")) continue
                            val lits = (ann as? NormalAnnotationExpr)?.pairs?.filter { it.nameAsString == "method" }
                                ?.flatMap { it.value.findAll(StringLiteralExpr::class.java) }.orEmpty()
                            for (lit in lits) {
                                val mName = lit.value.substringBefore('(')
                                if (mName in removedRespawnMethods) {
                                    refusals.add(
                                        RuleRefusal(
                                            "fabric.h2.server-player-respawn-mixin",
                                            file,
                                            md.begin.map { it.line }.orElse(1),
                                            "[MISSING_TARGET_SDK] ServerPlayer method '$mName' was removed in 26.1.2 (replaced by getRespawnConfig()); cannot losslessly migrate mixin.",
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
                if ("net.minecraft.server.players.PlayerList" in targets) {
                    val nameAndIdFqn = "net.minecraft.server.players.NameAndId"
                    for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                        // @Shadow isOp/op/deop(GameProfile) -> NameAndId (verified via MC 26.1.2 PlayerList bytecode)
                        if (md.annotations.any { it.nameAsString.substringAfterLast('.') == "Shadow" } &&
                            md.nameAsString in setOf("isOp", "op", "deop") &&
                            md.parameters.size == 1 &&
                            r.resolveTypeFqn(md.parameters[0].type)?.replace('$', '.') == "com.mojang.authlib.GameProfile"
                        ) {
                            val nidRef = if (r.isSimpleNameSafeAt(md, "NameAndId", nameAndIdFqn, willImportTarget = true, allowVarCollision = true)) {
                                ensureImport(cu, nameAndIdFqn)
                                "NameAndId"
                            } else {
                                nameAndIdFqn
                            }
                            md.parameters[0].setType(parseType(nidRef))
                            hitRules.add("fabric.h2.player-list-name-and-id-mixin")
                            continue
                        }
                        // @Inject canPlayerLogin(SocketAddress, GameProfile -> NameAndId, CallbackInfoReturnable<Component>)
                        val injectAnn = md.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } as? NormalAnnotationExpr
                        val targetsCanLogin = injectAnn?.pairs?.any { p ->
                            p.nameAsString == "method" && p.value.findAll(StringLiteralExpr::class.java).any { lit ->
                                lit.value == "canPlayerLogin" || lit.value.startsWith("canPlayerLogin(")
                            }
                        } == true
                        if (targetsCanLogin && md.parameters.size == 3 &&
                            r.resolveTypeFqn(md.parameters[1].type)?.replace('$', '.') == "com.mojang.authlib.GameProfile"
                        ) {
                            val gpParam = md.parameters[1]
                            val gpName = gpParam.nameAsString
                            val body = md.body.orElse(null)
                            if (body != null) {
                                // Unwrap any new NameAndId(gpName) created earlier in WorldAndItemRules for this.isOp(gpName)
                                for (oce in body.findAll(ObjectCreationExpr::class.java).toList()) {
                                    if (oce.typeAsString.substringAfterLast('.') == "NameAndId" &&
                                        oce.arguments.size == 1 &&
                                        oce.getArgument(0).let { it is NameExpr && it.nameAsString == gpName }
                                    ) {
                                        oce.replace(NameExpr(gpName))
                                    }
                                }
                                val gpRefs = body.findAll(NameExpr::class.java).filter { it.nameAsString == gpName }
                                val allSupported = gpRefs.all { ne ->
                                    val parent = ne.parentNode.orElse(null)
                                    when {
                                        parent is MethodCallExpr && parent.scope.orElse(null) === ne ->
                                            parent.arguments.isEmpty() && parent.nameAsString in setOf("id", "getId", "name", "getName", "equals", "hashCode", "toString")
                                        parent is MethodCallExpr && parent.arguments.size == 1 && parent.getArgument(0) === ne ->
                                            parent.nameAsString in setOf("isOp", "op", "deop")
                                        else -> false
                                    }
                                }
                                if (!allSupported) {
                                    refusals.add(
                                        RuleRefusal(
                                            "fabric.h2.player-list-name-and-id-mixin",
                                            file,
                                            md.begin.map { it.line }.orElse(1),
                                            "[NON_LOSSLESS_FEATURE] PlayerList.canPlayerLogin changed parameter from GameProfile to NameAndId in 26.1.2; handler '${md.nameAsString}' accesses unsupported GameProfile members or escapes '$gpName'.",
                                        )
                                    )
                                } else {
                                    for (ne in gpRefs) {
                                        val parent = ne.parentNode.orElse(null) as? MethodCallExpr ?: continue
                                        if (parent.scope.orElse(null) === ne && parent.arguments.isEmpty()) {
                                            if (parent.nameAsString == "getId") parent.setName("id")
                                            else if (parent.nameAsString == "getName") parent.setName("name")
                                        }
                                    }
                                    val nidRef = if (r.isSimpleNameSafeAt(md, "NameAndId", nameAndIdFqn, willImportTarget = true, allowVarCollision = true)) {
                                        ensureImport(cu, nameAndIdFqn)
                                        "NameAndId"
                                    } else {
                                        nameAndIdFqn
                                    }
                                    gpParam.setType(parseType(nidRef))
                                    injectAnn?.pairs?.filter { it.nameAsString == "method" }?.flatMap { it.value.findAll(StringLiteralExpr::class.java) }?.forEach { lit ->
                                        if (lit.value.contains("Lcom/mojang/authlib/GameProfile;")) {
                                            lit.setString(lit.value.replace("Lcom/mojang/authlib/GameProfile;", "Lnet/minecraft/server/players/NameAndId;"))
                                        }
                                    }
                                    hitRules.add("fabric.h2.player-list-name-and-id-mixin")
                                }
                            }
                            continue
                        }
                        val targetsLoadPlayerData = md.annotations.any { ann ->
                            ann.nameAsString.substringAfterLast('.') in setOf("Inject", "ModifyReturnValue", "Redirect", "ModifyVariable") &&
                                (ann as? NormalAnnotationExpr)?.pairs?.any { p ->
                                    p.nameAsString == "method" && p.value.findAll(StringLiteralExpr::class.java).any { lit ->
                                        lit.value == "loadPlayerData" || lit.value.startsWith("loadPlayerData(") ||
                                            lit.value == "load" || lit.value.startsWith("load(")
                                    }
                                } == true
                        }
                        if (!targetsLoadPlayerData) continue
                        val hasServerPlayerParam = md.parameters.any { p ->
                            r.resolveTypeFqn(p.type)?.replace('$', '.') == "net.minecraft.server.level.ServerPlayer"
                        }
                        if (hasServerPlayerParam) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.server-player-respawn-mixin",
                                    file,
                                    md.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] PlayerList.loadPlayerData(ServerPlayer) changed to loadPlayerData(NameAndId) in 26.1.2; ServerPlayer instance is no longer available in this hook.",
                                )
                            )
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
            // Any remaining Window.getWindow() (raw GLFW handle, e.g. GLFW.glfwGetKey(client.getWindow().getWindow(), ...)) -> Window.handle()
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString == "getWindow" && mc.arguments.isEmpty() &&
                    mc.scope.map { r.resolveExprType(it)?.replace('$', '.') == "com.mojang.blaze3d.platform.Window" }.orElse(false)
                ) {
                    mc.setName("handle")
                    hitRules.add("fabric.h2.input-constants")
                }
            }
            // Inline InputConstants.isKeyDown(win.handle(), key) -> InputConstants.isKeyDown(win, key)
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString == "isKeyDown" && mc.arguments.size == 2 &&
                    mc.scope.map { r.resolveExprType(it) == "com.mojang.blaze3d.platform.InputConstants" }.orElse(false)
                ) {
                    val arg0 = mc.getArgument(0) as? MethodCallExpr ?: continue
                    if (arg0.nameAsString == "handle" && arg0.arguments.isEmpty() &&
                        arg0.scope.map { r.resolveExprType(it)?.replace('$', '.') == "com.mojang.blaze3d.platform.Window" }.orElse(false)
                    ) {
                        mc.setArgument(0, arg0.scope.get().clone())
                        hitRules.add("fabric.h2.input-constants")
                    }
                }
            }
            // Screen.hasShiftDown() / hasControlDown() / hasAltDown() -> Minecraft.getInstance().has*Down()
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString !in setOf("hasShiftDown", "hasControlDown", "hasAltDown") || mc.arguments.isNotEmpty()) continue
                val isScreenStatic = mc.scope.map { r.resolveStaticTypeExpr(it)?.replace('$', '.') == "net.minecraft.client.gui.screens.Screen" }.orElse(false)
                val isUnqualifiedInScreen = mc.scope.isEmpty && mc.findAncestor(TypeDeclaration::class.java)
                    .map { td -> r.hasSuperType(td, setOf("net.minecraft.client.gui.screens.Screen")) }.orElse(false)
                if (isScreenStatic || isUnqualifiedInScreen) {
                    val mcRef = if (r.isSimpleNameSafeAt(mc, "Minecraft", "net.minecraft.client.Minecraft", willImportTarget = true, allowVarCollision = false)) {
                        ensureImport(cu, "net.minecraft.client.Minecraft")
                        "Minecraft"
                    } else {
                        "net.minecraft.client.Minecraft"
                    }
                    mc.replace(parseExpr("$mcRef.getInstance().${mc.nameAsString}()"))
                    hitRules.add("fabric.h2.screen-extract-api")
                }
            }
            // Minecraft.grabPanoramixScreenshot(dir, 1024, 1024) -> grabPanoramixScreenshot(dir) (fail closed on non-1024 / dynamic dims)
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "grabPanoramixScreenshot" || mc.arguments.size != 3) continue
                val sf = mc.scope.map { r.resolveExprType(it)?.replace('$', '.') }.orElse(null)
                if (sf != "net.minecraft.client.Minecraft") continue
                val wLit = (mc.getArgument(1) as? com.github.javaparser.ast.expr.IntegerLiteralExpr)?.asNumber()?.toInt()
                val hLit = (mc.getArgument(2) as? com.github.javaparser.ast.expr.IntegerLiteralExpr)?.asNumber()?.toInt()
                if (wLit == 1024 && hLit == 1024) {
                    mc.setArguments(NodeList(mc.getArgument(0).clone()))
                    hitRules.add("fabric.h2.panorama-screenshot")
                } else {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h2.panorama-screenshot",
                            file,
                            mc.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] Minecraft.grabPanoramixScreenshot(File) in MC 26.1.2 removed custom width/height parameters (hardcoded 1024x1024); non-1024 arguments (${mc.getArgument(1)}, ${mc.getArgument(2)}) cannot be migrated losslessly.",
                        )
                    )
                }
            }
            // Minecraft.cameraEntity field -> getCameraEntity() / setCameraEntity(e)
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "cameraEntity") continue
                if (r.resolveExprType(fa.scope)?.replace('$', '.') != "net.minecraft.client.Minecraft") continue
                val parent = fa.parentNode.orElse(null)
                if (parent is com.github.javaparser.ast.expr.AssignExpr && parent.target === fa &&
                    parent.operator == com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN &&
                    parent.parentNode.orElse(null) is ExpressionStmt
                ) {
                    parent.replace(MethodCallExpr(fa.scope.clone(), "setCameraEntity", NodeList(parent.value.clone())))
                    hitRules.add("fabric.h2.server-and-player-api")
                } else if (parent !is com.github.javaparser.ast.expr.AssignExpr || parent.target !== fa) {
                    fa.replace(MethodCallExpr(fa.scope.clone(), "getCameraEntity"))
                    hitRules.add("fabric.h2.server-and-player-api")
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

            // 16. Remove deleted GlStateManager import, RenderSystem state toggles, TextureManager.bindTexture, GL11.glIsEnabled(GL_BLEND),
            //     GUI-only RenderSystem.setShader(GameRenderer::getPositionTexShader), and paired getShaderTexture/setShaderTexture save/restore
            if (cu.imports.removeIf { !it.isStatic && it.nameAsString == "com.mojang.blaze3d.platform.GlStateManager" }) {
                hitRules.add("fabric.h2.render-system-cleanup")
            }
            val removedGetShaderCalls = linkedSetOf<MethodCallExpr>()
            for (vde in cu.findAll(com.github.javaparser.ast.expr.VariableDeclarationExpr::class.java).toList()) {
                val exprStmt = vde.parentNode.orElse(null) as? ExpressionStmt ?: continue
                if (vde.variables.size != 1) continue
                val vd = vde.variables[0]
                val initMc = vd.initializer.orElse(null) as? MethodCallExpr ?: continue
                val initScopeFqn = initMc.scope.map { r.resolveExprType(it) }.orElse(null)
                if (initScopeFqn != "com.mojang.blaze3d.systems.RenderSystem" || initMc.nameAsString != "getShaderTexture" || initMc.arguments.size != 1) continue
                val slotStr = initMc.getArgument(0).toString()
                val enclosingCallable = exprStmt.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null) ?: continue
                val vName = vd.nameAsString
                val refs = enclosingCallable.findAll(NameExpr::class.java).filter { it.nameAsString == vName }
                val allPairedRestores = refs.isNotEmpty() && refs.all { ne ->
                    val p = ne.parentNode.orElse(null) as? MethodCallExpr ?: return@all false
                    p.nameAsString == "setShaderTexture" && p.arguments.size == 2 &&
                        p.getArgument(0).toString() == slotStr && p.getArgument(1) === ne &&
                        p.scope.map { r.resolveExprType(it) == "com.mojang.blaze3d.systems.RenderSystem" }.orElse(false)
                }
                if (allPairedRestores) {
                    removedGetShaderCalls.add(initMc)
                    replaceStatementWithNoop(exprStmt)
                    hitRules.add("fabric.h2.render-system-cleanup")
                }
            }
            val usesCustomBufferRender = cu.findAll(ClassOrInterfaceType::class.java).any { t ->
                val f = r.resolveTypeFqn(t)?.replace('$', '.')
                f in setOf("com.mojang.blaze3d.vertex.Tesselator", "com.mojang.blaze3d.vertex.BufferBuilder", "com.mojang.blaze3d.vertex.VertexConsumer")
            }
            var removedGameRendererShaderRef = false
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc in removedGetShaderCalls) continue
                val scopeFqn = mc.scope.map { r.resolveExprType(it) }.orElse(null) ?: continue
                if (scopeFqn == "com.mojang.blaze3d.systems.RenderSystem" && mc.nameAsString == "getShaderTexture") {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h2.render-system-cleanup",
                            file,
                            mc.begin.map { it.line }.orElse(1),
                            "[MISSING_TARGET_SDK] RenderSystem.getShaderTexture() was removed in MC 26.1.2 and has no lossless replacement outside a paired setShaderTexture save/restore: $mc",
                        )
                    )
                    continue
                }
                if (scopeFqn == "com.mojang.blaze3d.systems.RenderSystem" && mc.nameAsString == "setShader" && mc.arguments.size == 1) {
                    val mref = mc.getArgument(0) as? com.github.javaparser.ast.expr.MethodReferenceExpr
                    val mrefOwner = mref?.let { (r.resolveExprType(it.scope) ?: r.resolveStaticTypeExpr(it.scope))?.replace('$', '.') }
                    val isPosTex = mref != null && mref.identifier == "getPositionTexShader" &&
                        mrefOwner == "net.minecraft.client.renderer.GameRenderer"
                    if (isPosTex) {
                        val stmt = mc.parentNode.orElse(null) as? ExpressionStmt
                        if (!usesCustomBufferRender && stmt != null) {
                            replaceStatementWithNoop(stmt)
                            removedGameRendererShaderRef = true
                            hitRules.add("fabric.h2.render-system-cleanup")
                        } else {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.render-system-cleanup",
                                    file,
                                    mc.begin.map { it.line }.orElse(1),
                                    "[MISSING_TARGET_SDK] RenderSystem.setShader(GameRenderer::getPositionTexShader) was removed in MC 26.1.2 and cannot be migrated losslessly for custom BufferBuilder/Tesselator rendering.",
                                )
                            )
                        }
                        continue
                    }
                }
                val isRemovedRenderSystem = scopeFqn == "com.mojang.blaze3d.systems.RenderSystem" && mc.nameAsString in removedRenderSystemCalls
                val isRemovedBindTexture = scopeFqn == "net.minecraft.client.renderer.texture.TextureManager" &&
                    mc.nameAsString in setOf("bindTexture", "bindForSetup") && mc.arguments.size == 1
                val guiBinding = isRemovedBindTexture && mc.findAncestor(MethodDeclaration::class.java)
                    .map { method -> method.parameters.any { r.resolveTypeFqn(it.type) in guiTypes } }.orElse(false)
                if (isRemovedBindTexture && (usesCustomBufferRender || !guiBinding || mc.parentNode.orElse(null) !is ExpressionStmt)) {
                    refusals.add(RuleRefusal("fabric.h2.render-system-cleanup", file, mc.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] Cannot prove an isolated GUI texture binding outside custom buffer rendering."))
                    continue
                }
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
            if (removedGameRendererShaderRef) {
                val stillUsesGameRenderer = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "GameRenderer" } ||
                    cu.findAll(NameExpr::class.java).any { it.nameAsString == "GameRenderer" } ||
                    cu.findAll(com.github.javaparser.ast.expr.TypeExpr::class.java).any { it.typeAsString.substringAfterLast('.') == "GameRenderer" }
                if (!stillUsesGameRenderer) {
                    cu.imports.removeIf { !it.isStatic && it.nameAsString == "net.minecraft.client.renderer.GameRenderer" }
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

            applyMixinAndConventionalTagRules(file, cu, r, parser, hitRules, refusals)

            // 18. Rename ALL resolved Official 1.21.1 -> 26.1.2 type/static-type references & imports
            //     (works for BOTH imported AND unimported FQNs, strictly honoring shadowing, plus SDK-derived unique package moves!)
            val pass2FqnMap = LinkedHashMap<String, String>(sdk.dynamicOfficialClassMoves)
            pass2FqnMap.putAll(Fabric2612Mappings.OFFICIAL_1211_TO_2612_CLASSES)
            val pass2InternalMap = LinkedHashMap<String, String>()
            for ((k, v) in sdk.dynamicOfficialClassMoves) {
                pass2InternalMap[k.replace('.', '/')] = v.replace('.', '/')
            }
            pass2InternalMap.putAll(Fabric2612Mappings.OFFICIAL_1211_TO_2612_INTERNAL)
            val pass2CuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val pass2CollidingSimples = buildSet {
                for (td in cu.types) add(td.nameAsString)
                for (f in allTypes.keys) {
                    if (f.substringBeforeLast('.', "") == pass2CuPkg) add(f.substringAfterLast('.'))
                }
            }
            val pass2ImportedTargets = linkedSetOf<String>()
            for (imp in cu.imports) {
                if (imp.isStatic || imp.isAsterisk) continue
                pass2FqnMap[imp.nameAsString]?.let { tgt ->
                    if (tgt.substringBeforeLast('.', "") == pass2CuPkg || tgt.substringAfterLast('.') !in pass2CollidingSimples) {
                        pass2ImportedTargets.add(tgt)
                    }
                }
                if (imp.nameAsString in pass2FqnMap.values) pass2ImportedTargets.add(imp.nameAsString)
            }
            if (r.rewriteTypeReferences(pass2FqnMap, pass2ImportedTargets) > 0) {
                hitRules.add("fabric.h2.resource-location-to-identifier")
            }
            // Update Mixin descriptors for moved/renamed MC 26.1.2 classes inside proven @Mixin types
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                if (r.resolveMixinTargets(td).isEmpty()) continue
                for (ann in td.findAll(AnnotationExpr::class.java)) {
                    for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                        var v = lit.value
                        for ((oldInt, newInt) in pass2InternalMap) {
                            if (v.contains("L$oldInt;")) {
                                v = v.replace("L$oldInt;", "L$newInt;")
                            }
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
                val simpleCollision = newFqn.substringBeforeLast('.', "") != pass2CuPkg &&
                    newFqn.substringAfterLast('.') in pass2CollidingSimples
                if (simpleCollision || cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == newFqn }) {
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
                localWrites[file] = cu.toString()
            }
        }

        // Cross-file Registry.register(BuiltInRegistries.ITEM/BLOCK, id, ...) -> Properties.setId(ResourceKey)
        val regIdTouched = linkedSetOf<Path>()
        val regIdHits = linkedMapOf<Path, MutableSet<String>>()
        Fabric2612WorldAndItemRules.applyRegistryPropertiesIds(
            parsed, allTypes, ::resolverFor, parser, regIdTouched, regIdHits,
        )
        for (f in regIdTouched) {
            for (ruleId in regIdHits[f].orEmpty()) {
                changes.add(Change(f, 1, "Inject 26.1.2 Properties.setId(ResourceKey) for registered item/block", f.fileName.toString(), ruleId, Confidence.HIGH, ruleId))
                accepted.add(ruleId)
            }
            localWrites[f] = parsed.getValue(f).toString()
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

        if (clientRuleState.needLegacyClientLevelCompat) {
            sdk.recordGeneratedJava(
                root,
                Fabric2612SdkContext.GeneratedJava(
                    relPath = legacyClientLevelFqn.replace('.', '/') + ".java",
                    source = Fabric2612ClientUiAndModelRules.generateLegacyClientLevelCompatSource(legacyClientLevelFqn),
                    description = "Generate LegacyClientLevelCompat preserving 1.21.1 ClientLevel.effects().getCloudHeight() via EnvironmentAttributes",
                    ruleId = "fabric.h2.client-level-cloud-height",
                    clientOnly = true,
                )
            )
        }

        if (needCauldronDispatcherInvoker) {
            sdk.recordGeneratedJava(
                root,
                Fabric2612SdkContext.GeneratedJava(
                    relPath = cauldronInvokerFqn.replace('.', '/') + ".java",
                    source = """package $mixinPkg;

import net.minecraft.core.cauldron.CauldronInteraction;
import net.minecraft.world.item.Item;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(CauldronInteraction.Dispatcher.class)
public interface CauldronDispatcherInvoker {
    @Invoker("put")
    void modporter${'$'}put(Item item, CauldronInteraction interaction);
}
""",
                    description = "Generate CauldronDispatcherInvoker @Invoker mixin for package-private CauldronInteraction.Dispatcher.put",
                    ruleId = "fabric.h2.cauldron-interaction",
                )
            )
            sdk.setGeneratedMixinPackage(root, mixinPkg)
            sdk.addCommonMixin(root, "CauldronDispatcherInvoker")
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

        if (needLegacyChatEvents) {
            sdk.recordGeneratedJava(
                root,
                Fabric2612SdkContext.GeneratedJava(
                    relPath = legacyChatEventsFqn.replace('.', '/') + ".java",
                    source = Fabric2612WorldAndItemRules.generateLegacyChatEventsSource(legacyChatEventsFqn),
                    description = "Generate LegacyChatEvents bridging dynamic ClickEvent(Action, String) to sealed 26.1.2 ClickEvent records",
                    ruleId = "fabric.h2.chat-events-api",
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
            for (f in touchedFiles) {
                localWrites[f] = parsed.getValue(f).toString()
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

        sdk.commitStagedPass(root, localWrites, emptySet(), refusals.isNotEmpty(), write)
        return PassResult(name, changes, refusals = refusals, acceptedMatches = accepted, registeredRuleIds = registeredRuleIds)
    }

    private fun applyMixinAndConventionalTagRules(
        file: Path,
        cu: CompilationUnit,
        r: Fabric2612AstResolver,
        parser: JavaParser,
        hitRules: MutableSet<String>,
        refusals: MutableList<RuleRefusal>,
    ) {
        fun parseType(src: String) = parser.parseType(src).result.orElseThrow { IllegalStateException("Failed to parse type: $src") }
        fun parseExpr(src: String): Expression = parser.parseExpression<Expression>(src).result.orElseThrow { IllegalStateException("Failed to parse expr: $src") }
        fun parseStmt(src: String): Statement = parser.parseStatement(src).result.orElseThrow { IllegalStateException("Failed to parse stmt: $src") }
        fun parseBlk(src: String): BlockStmt = parser.parseBlock(src).result.orElseThrow { IllegalStateException("Failed to parse block: $src") }
        fun parseAnn(src: String): AnnotationExpr = parser.parseAnnotation(src).result.orElseThrow { IllegalStateException("Failed to parse ann: $src") }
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

            // 17e. MC 26.1.2 BaseCommandBlock.sendSystemMessage moved to BaseCommandBlock.CloseableCommandBlockSource
            //      (verified via MC 26.1.2 BaseCommandBlock$CloseableCommandBlockSource bytecode).
            if (mixinTargets == setOf("net.minecraft.world.level.BaseCommandBlock")) {
                val injectorAnns = setOf("Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant")
                val methodInjectors = td.members.filterIsInstance<MethodDeclaration>().flatMap { md ->
                    md.annotations.filter { it.nameAsString.substringAfterLast('.') in injectorAnns }
                }
                val hasShadowOrAccessor = td.members.any { m ->
                    m.annotations.any { it.nameAsString.substringAfterLast('.') in setOf("Shadow", "Accessor", "Invoker", "Overwrite") }
                }
                var hasSendSystemMessage = false
                var hasOtherTarget = false
                for (ann in methodInjectors) {
                    val methodLits = when (ann) {
                        is NormalAnnotationExpr -> ann.pairs.filter { it.nameAsString == "method" }
                            .flatMap { it.value.findAll(StringLiteralExpr::class.java) }
                        else -> emptyList()
                    }
                    if (methodLits.isEmpty()) {
                        hasOtherTarget = true
                    } else {
                        for (lit in methodLits) {
                            if (lit.value == "sendSystemMessage" || lit.value.startsWith("sendSystemMessage(")) {
                                hasSendSystemMessage = true
                            } else {
                                hasOtherTarget = true
                            }
                        }
                    }
                }
                if (hasSendSystemMessage) {
                    if (hasOtherTarget || hasShadowOrAccessor) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h2.base-command-block-mixin",
                                file,
                                td.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] @Mixin(BaseCommandBlock.class) mixes sendSystemMessage (moved to BaseCommandBlock.CloseableCommandBlockSource in 26.1.2) alongside other BaseCommandBlock members; cannot split across two targets automatically.",
                            )
                        )
                    } else {
                        val mixinAnn = td.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" }
                        if (mixinAnn != null) {
                            mixinAnn.replace(parseAnn("""@Mixin(targets = "net.minecraft.world.level.BaseCommandBlock${'$'}CloseableCommandBlockSource")"""))
                        }
                        val stillUsesBcb = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "BaseCommandBlock" } ||
                            cu.findAll(NameExpr::class.java).any { it.nameAsString == "BaseCommandBlock" }
                        if (!stillUsesBcb) {
                            cu.imports.removeIf { !it.isStatic && it.nameAsString == "net.minecraft.world.level.BaseCommandBlock" }
                        }
                        hitRules.add("fabric.h2.base-command-block-mixin")
                    }
                }
            }

            // 17f. MC 26.1.2 DistanceManager.addTicket/removeTicket(long, Ticket) moved to TicketStorage
            //      and changed return type void -> boolean (verified via MC 26.1.2 TicketStorage bytecode).
            if (mixinTargets == setOf("net.minecraft.server.level.DistanceManager")) {
                val injectorAnns = setOf("Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant")
                val methodInjectors = td.members.filterIsInstance<MethodDeclaration>().flatMap { md ->
                    md.annotations.filter { it.nameAsString.substringAfterLast('.') in injectorAnns }.map { md to it }
                }
                val hasShadowOrAccessor = td.members.any { m ->
                    m.annotations.any { it.nameAsString.substringAfterLast('.') in setOf("Shadow", "Accessor", "Invoker", "Overwrite") }
                }
                val ticketInjects = mutableListOf<Pair<MethodDeclaration, NormalAnnotationExpr>>()
                var hasOtherTarget = false
                for ((md, ann) in methodInjectors) {
                    val isInject = ann.nameAsString.substringAfterLast('.') == "Inject" && ann is NormalAnnotationExpr
                    val lits = (ann as? NormalAnnotationExpr)?.pairs?.filter { it.nameAsString == "method" }
                        ?.flatMap { it.value.findAll(StringLiteralExpr::class.java) }.orEmpty()
                    val allTicket = isInject && lits.isNotEmpty() && lits.all { lit ->
                        lit.value == "addTicket" || lit.value == "removeTicket" ||
                            lit.value == "addTicket(JLnet/minecraft/server/level/Ticket;)V" ||
                            lit.value == "removeTicket(JLnet/minecraft/server/level/Ticket;)V"
                    }
                    if (allTicket) ticketInjects.add(md to (ann as NormalAnnotationExpr))
                    else hasOtherTarget = true
                }
                if (ticketInjects.isNotEmpty()) {
                    val anyCallbackUsed = ticketInjects.any { (md, _) ->
                        val params = md.parameters
                        if (params.size != 3) true
                        else {
                            val ciSimple = params[2].typeAsString.substringBefore('<').substringAfterLast('.')
                            val ciName = params[2].nameAsString
                            ciSimple != "CallbackInfo" ||
                                md.body.map { b -> b.findAll(NameExpr::class.java).any { it.nameAsString == ciName } }.orElse(true)
                        }
                    }
                    if (hasOtherTarget || hasShadowOrAccessor || anyCallbackUsed) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h2.distance-manager-ticket-mixin",
                                file,
                                td.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] @Mixin(DistanceManager.class) mixes addTicket/removeTicket (moved to TicketStorage returning boolean in 26.1.2) with other members or uses CallbackInfo.",
                            )
                        )
                    } else {
                        val tsFqn = "net.minecraft.world.level.TicketStorage"
                        val mixinAnn = td.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" }
                        if (mixinAnn != null) {
                            for (ce in mixinAnn.findAll(ClassExpr::class.java).toList()) {
                                if (r.resolveTypeFqn(ce.type)?.replace('$', '.') == "net.minecraft.server.level.DistanceManager") {
                                    val ref = if (r.isSimpleNameSafeAt(ce, "TicketStorage", tsFqn, willImportTarget = true, allowVarCollision = true)) {
                                        ensureImport(cu, tsFqn)
                                        "TicketStorage"
                                    } else {
                                        tsFqn
                                    }
                                    ce.setType(parseType(ref))
                                }
                            }
                        }
                        val cirFqn = "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable"
                        for ((md, ann) in ticketInjects) {
                            ann.pairs.filter { it.nameAsString == "method" }.flatMap { it.value.findAll(StringLiteralExpr::class.java) }.forEach { lit ->
                                if (lit.value == "addTicket(JLnet/minecraft/server/level/Ticket;)V") {
                                    lit.setString("addTicket(JLnet/minecraft/server/level/Ticket;)Z")
                                } else if (lit.value == "removeTicket(JLnet/minecraft/server/level/Ticket;)V") {
                                    lit.setString("removeTicket(JLnet/minecraft/server/level/Ticket;)Z")
                                }
                            }
                            val cirRef = if (r.isSimpleNameSafeAt(md, "CallbackInfoReturnable", cirFqn, willImportTarget = true, allowVarCollision = true)) {
                                ensureImport(cu, cirFqn)
                                "CallbackInfoReturnable<Boolean>"
                            } else {
                                "$cirFqn<Boolean>"
                            }
                            md.parameters[2].setType(parseType(cirRef))
                        }
                        val stillUsesDm = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "DistanceManager" } ||
                            cu.findAll(NameExpr::class.java).any { it.nameAsString == "DistanceManager" }
                        if (!stillUsesDm) {
                            cu.imports.removeIf { !it.isStatic && it.nameAsString == "net.minecraft.server.level.DistanceManager" }
                        }
                        hitRules.add("fabric.h2.distance-manager-ticket-mixin")
                    }
                }
            }

            // 17g. MC 26.1.2 BlockBehaviour.entityInside added (InsideBlockEffectApplier, boolean) parameters
            //      (verified via MC 26.1.2 BlockBehaviour & NetherPortalBlock bytecode).
            val blockBehaviourFqn = "net.minecraft.world.level.block.state.BlockBehaviour"
            val applierFqn = "net.minecraft.world.entity.InsideBlockEffectApplier"
            val oldEntityInsideDesc = "entityInside(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;)V"
            val newEntityInsideDesc = "entityInside(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/InsideBlockEffectApplier;Z)V"
            fun isEntityInsideFourParams(params: List<com.github.javaparser.ast.body.Parameter>): Boolean =
                params.size >= 4 &&
                    r.resolveTypeFqn(params[0].type)?.replace('$', '.') == "net.minecraft.world.level.block.state.BlockState" &&
                    r.resolveTypeFqn(params[1].type)?.replace('$', '.') == "net.minecraft.world.level.Level" &&
                    r.resolveTypeFqn(params[2].type)?.replace('$', '.') == "net.minecraft.core.BlockPos" &&
                    r.resolveTypeFqn(params[3].type)?.replace('$', '.') == "net.minecraft.world.entity.Entity"
            fun uniqueParamName(md: MethodDeclaration, base: String): String {
                val used = buildSet {
                    md.parameters.forEach { add(it.nameAsString) }
                    md.body.ifPresent { b ->
                        b.findAll(com.github.javaparser.ast.expr.SimpleName::class.java).forEach { add(it.identifier) }
                    }
                }
                if (base !in used) return base
                var i = 1
                while ("${base}_$i" in used) i++
                return "${base}_$i"
            }
            if (mixinTargets.isNotEmpty() && mixinTargets.all { r.isSubtypeOrEqual(it, setOf(blockBehaviourFqn)) }) {
                val injectorAnns = setOf("Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant", "Overwrite")
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    for (ann in md.annotations) {
                        val annName = ann.nameAsString.substringAfterLast('.')
                        if (annName !in injectorAnns) continue
                        val lits = (ann as? NormalAnnotationExpr)?.pairs?.filter { it.nameAsString == "method" }
                            ?.flatMap { it.value.findAll(StringLiteralExpr::class.java) }.orEmpty()
                        val targetsEntityInside = (annName == "Overwrite" && md.nameAsString == "entityInside" && md.parameters.size == 4 && isEntityInsideFourParams(md.parameters)) ||
                            lits.any { it.value == "entityInside" || it.value == oldEntityInsideDesc }
                        if (!targetsEntityInside) continue
                        if (annName == "Inject" && ann is NormalAnnotationExpr) {
                            val hasLocalCapture = ann.pairs.any { p ->
                                p.nameAsString == "locals" && !p.value.toString().endsWith("NO_CAPTURE")
                            }
                            val params = md.parameters
                            val alreadyUpdated = params.size == 7 &&
                                isEntityInsideFourParams(params) &&
                                r.resolveTypeFqn(params[4].type)?.replace('$', '.') == applierFqn &&
                                params[5].typeAsString == "boolean"
                            if (alreadyUpdated) continue
                            if (!hasLocalCapture && params.size == 5 &&
                                isEntityInsideFourParams(params) &&
                                params[4].typeAsString.substringBefore('<').substringAfterLast('.') == "CallbackInfo"
                            ) {
                                val applierRef = if (r.isSimpleNameSafeAt(md, "InsideBlockEffectApplier", applierFqn, willImportTarget = true, allowVarCollision = true)) {
                                    ensureImport(cu, applierFqn)
                                    "InsideBlockEffectApplier"
                                } else {
                                    applierFqn
                                }
                                val applierName = uniqueParamName(md, "modporter\$effectApplier")
                                val preciseName = uniqueParamName(md, "modporter\$isPrecise")
                                md.parameters.add(4, com.github.javaparser.ast.body.Parameter(parseType(applierRef), applierName))
                                md.parameters.add(5, com.github.javaparser.ast.body.Parameter(parseType("boolean"), preciseName))
                                lits.forEach { lit ->
                                    if (lit.value == oldEntityInsideDesc) lit.setString(newEntityInsideDesc)
                                }
                                hitRules.add("fabric.h2.block-entity-inside")
                            } else {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h2.block-entity-inside",
                                        file,
                                        md.begin.map { it.line }.orElse(1),
                                        "[NON_LOSSLESS_FEATURE] BlockBehaviour.entityInside added (InsideBlockEffectApplier, boolean) parameters in 26.1.2; @Inject '${md.nameAsString}' uses LocalCapture or non-standard parameters and cannot be rewritten losslessly.",
                                    )
                                )
                            }
                        } else {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.block-entity-inside",
                                    file,
                                    md.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] BlockBehaviour.entityInside added (InsideBlockEffectApplier, boolean) parameters in 26.1.2; @$annName '${md.nameAsString}' cannot be migrated losslessly.",
                                )
                            )
                        }
                    }
                }
            } else if (mixinTargets.isEmpty() && r.hasSuperType(td, setOf(blockBehaviourFqn))) {
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    if (md.nameAsString == "entityInside" && md.type.isVoidType &&
                        md.parameters.size == 4 && isEntityInsideFourParams(md.parameters)
                    ) {
                        val applierRef = if (r.isSimpleNameSafeAt(md, "InsideBlockEffectApplier", applierFqn, willImportTarget = true, allowVarCollision = true)) {
                            ensureImport(cu, applierFqn)
                            "InsideBlockEffectApplier"
                        } else {
                            applierFqn
                        }
                        val applierName = uniqueParamName(md, "modporter\$effectApplier")
                        val preciseName = uniqueParamName(md, "modporter\$isPrecise")
                        md.parameters.add(com.github.javaparser.ast.body.Parameter(parseType(applierRef), applierName))
                        md.parameters.add(com.github.javaparser.ast.body.Parameter(parseType("boolean"), preciseName))
                        md.body.ifPresent { body ->
                            for (mc in body.findAll(MethodCallExpr::class.java)) {
                                if (mc.nameAsString == "entityInside" && mc.arguments.size == 4 &&
                                    mc.scope.map { it is com.github.javaparser.ast.expr.SuperExpr }.orElse(false)
                                ) {
                                    mc.addArgument(NameExpr(applierName))
                                    mc.addArgument(NameExpr(preciseName))
                                }
                            }
                        }
                        hitRules.add("fabric.h2.block-entity-inside")
                    }
                }
            }

            // 17h. MC 26.1.2 removed MinecraftServer.isPvpAllowed()/setPvpAllowed() (replaced by per-level GameRules.PVP)
            //      (verified via MC 26.1.2 MinecraftServer & GameRules bytecode).
            if ("net.minecraft.server.MinecraftServer" in mixinTargets) {
                val pvpAnns = setOf(
                    "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant",
                    "ModifyExpressionValue", "ModifyReturnValue", "ModifyReceiver",
                    "WrapOperation", "WrapWithCondition", "WrapMethod", "Overwrite", "Invoker", "Accessor",
                )
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    for (ann in md.annotations) {
                        val annName = ann.nameAsString.substringAfterLast('.')
                        if (annName !in pvpAnns) continue
                        val lits = ann.findAll(StringLiteralExpr::class.java)
                        val targetsPvp = (annName == "Overwrite" && md.nameAsString in setOf("isPvpAllowed", "setPvpAllowed")) ||
                            lits.any { lit ->
                                val v = lit.value
                                v == "isPvpAllowed" || v.startsWith("isPvpAllowed(") ||
                                    v == "setPvpAllowed" || v.startsWith("setPvpAllowed(")
                            }
                        if (targetsPvp) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.removed-minecraft-server-pvp-mixin",
                                    file,
                                    md.begin.map { it.line }.orElse(1),
                                    "[MISSING_TARGET_SDK] MinecraftServer.isPvpAllowed()/setPvpAllowed() were removed in MC 26.1.2 (replaced by per-level GameRules.PVP); mixin '${md.nameAsString}' cannot be mapped losslessly.",
                                )
                            )
                        }
                    }
                }
            }

            // 17i. MC 26.1.2 @Mixin(PlayerTabOverlay.class): render -> extractRenderState,
            //      PlayerFaceRenderer.draw(7-arg) -> PlayerFaceExtractor.extractRenderState(8-arg + int color),
            //      GuiGraphics.drawString(Font, Component, int, int, int)I -> GuiGraphicsExtractor.text(...)V
            //      (all verified directly against MC 26.1.2 PlayerTabOverlay.extractRenderState bytecode).
            if ("net.minecraft.client.gui.components.PlayerTabOverlay" in mixinTargets) {
                val tabAnns = setOf(
                    "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant",
                    "ModifyExpressionValue", "ModifyReturnValue", "WrapOperation", "WrapWithCondition",
                )
                val oldFaceTargets = setOf(
                    "Lnet/minecraft/client/gui/components/PlayerFaceRenderer;draw(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/resources/ResourceLocation;IIIZZ)V",
                    "Lnet/minecraft/client/gui/components/PlayerFaceExtractor;draw(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/resources/Identifier;IIIZZ)V",
                )
                val newFaceTarget = "Lnet/minecraft/client/gui/components/PlayerFaceExtractor;extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/resources/Identifier;IIIZZI)V"
                val oldDrawStrTargets = setOf(
                    "Lnet/minecraft/client/gui/GuiGraphics;drawString(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)I",
                    "Lnet/minecraft/client/gui/GuiGraphicsExtractor;drawString(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)I",
                )
                val newDrawStrTarget = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;text(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)V"
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    for (ann in md.annotations) {
                        val annName = ann.nameAsString.substringAfterLast('.')
                        if (annName !in tabAnns || ann !is NormalAnnotationExpr) continue
                        ann.pairs.filter { it.nameAsString == "method" }
                            .flatMap { it.value.findAll(StringLiteralExpr::class.java) }
                            .forEach { lit ->
                                when {
                                    lit.value == "render" -> {
                                        lit.setString("extractRenderState")
                                        hitRules.add("fabric.h2.player-tab-overlay-mixin")
                                    }
                                    lit.value == "render(Lnet/minecraft/client/gui/GuiGraphics;ILnet/minecraft/world/scores/Scoreboard;Lnet/minecraft/world/scores/Objective;)V" -> {
                                        lit.setString("extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;ILnet/minecraft/world/scores/Scoreboard;Lnet/minecraft/world/scores/Objective;)V")
                                        hitRules.add("fabric.h2.player-tab-overlay-mixin")
                                    }
                                }
                            }
                        if (annName != "Redirect") continue
                        val atLits = ann.pairs.filter { it.nameAsString == "at" }
                            .flatMap { it.value.findAll(NormalAnnotationExpr::class.java) }
                            .flatMap { it.pairs.filter { p -> p.nameAsString == "target" } }
                            .flatMap { it.value.findAll(StringLiteralExpr::class.java) }
                        for (tLit in atLits) {
                            if (tLit.value in oldFaceTargets) {
                                if (md.parameters.size == 7) {
                                    val colorParam = uniqueParamName(md, "modporter\$color")
                                    md.addParameter(com.github.javaparser.ast.body.Parameter(parseType("int"), colorParam))
                                    tLit.setString(newFaceTarget)
                                    md.body.ifPresent { body ->
                                        for (call in body.findAll(MethodCallExpr::class.java)) {
                                            if (call.nameAsString == "draw" && call.arguments.size == 7) {
                                                val sf = call.scope.map { (r.resolveStaticTypeExpr(it) ?: r.resolveExprType(it))?.replace('$', '.') }.orElse(null)
                                                if (sf in setOf("net.minecraft.client.gui.components.PlayerFaceRenderer", "net.minecraft.client.gui.components.PlayerFaceExtractor")) {
                                                    call.setName("extractRenderState")
                                                    call.addArgument(NameExpr(colorParam))
                                                }
                                            }
                                        }
                                    }
                                    hitRules.add("fabric.h2.player-tab-overlay-mixin")
                                } else {
                                    refusals.add(
                                        RuleRefusal(
                                            "fabric.h2.player-tab-overlay-mixin",
                                            file,
                                            md.begin.map { it.line }.orElse(1),
                                            "[NON_LOSSLESS_FEATURE] PlayerFaceRenderer.draw became 8-arg PlayerFaceExtractor.extractRenderState(..., int color) in 26.1.2; unexpected @Redirect parameter count (${md.parameters.size}) on '${md.nameAsString}'.",
                                        )
                                    )
                                }
                            } else if (tLit.value in oldDrawStrTargets) {
                                val body = md.body.orElse(null)
                                val retStmts = body?.findAll(ReturnStmt::class.java).orEmpty()
                                val isVoidable = body != null && md.typeAsString == "int" && md.parameters.size == 6 && retStmts.size == 1
                                var rewritten = false
                                if (isVoidable) {
                                    val ret = retStmts[0]
                                    val retExpr = ret.expression.orElse(null)
                                    fun isDrawStrCall(mc: MethodCallExpr): Pair<Expression, List<Expression>>? = when {
                                        mc.nameAsString == "drawString" && mc.arguments.size == 6 &&
                                            mc.scope.map { it.toString().substringAfterLast('.') == "GuiDrawCompat" }.orElse(false) ->
                                            mc.getArgument(0) to mc.arguments.subList(1, 6).toList()
                                        mc.nameAsString in setOf("drawString", "text") && mc.arguments.size == 5 &&
                                            mc.scope.isPresent ->
                                            mc.scope.get() to mc.arguments.toList()
                                        else -> null
                                    }
                                    if (retExpr is MethodCallExpr) {
                                        val unpacked = isDrawStrCall(retExpr)
                                        if (unpacked != null) {
                                            val (inst, args) = unpacked
                                            val textCall = MethodCallExpr(inst.clone(), "text", NodeList(args.map { it.clone() }))
                                            ret.replace(ExpressionStmt(textCall))
                                            md.setType(com.github.javaparser.ast.type.VoidType())
                                            tLit.setString(newDrawStrTarget)
                                            rewritten = true
                                        }
                                    } else if (retExpr is NameExpr) {
                                        val varName = retExpr.nameAsString
                                        val allRefs = body.findAll(NameExpr::class.java).filter { it.nameAsString == varName }
                                        val decls = body.findAll(com.github.javaparser.ast.expr.VariableDeclarationExpr::class.java)
                                            .filter { vde -> vde.variables.size == 1 && vde.variables[0].nameAsString == varName }
                                        if (allRefs.size == 1 && decls.size == 1) {
                                            val declStmt = decls[0].parentNode.orElse(null) as? ExpressionStmt
                                            val initMc = decls[0].variables[0].initializer.orElse(null) as? MethodCallExpr
                                            val unpacked = initMc?.let(::isDrawStrCall)
                                            if (declStmt != null && unpacked != null) {
                                                val (inst, args) = unpacked
                                                val textCall = MethodCallExpr(inst.clone(), "text", NodeList(args.map { it.clone() }))
                                                declStmt.replace(ExpressionStmt(textCall))
                                                replaceStatementWithNoop(ret)
                                                md.setType(com.github.javaparser.ast.type.VoidType())
                                                tLit.setString(newDrawStrTarget)
                                                rewritten = true
                                            }
                                        }
                                    }
                                }
                                if (rewritten) {
                                    hitRules.add("fabric.h2.player-tab-overlay-mixin")
                                } else {
                                    refusals.add(
                                        RuleRefusal(
                                            "fabric.h2.player-tab-overlay-mixin",
                                            file,
                                            md.begin.map { it.line }.orElse(1),
                                            "[NON_LOSSLESS_FEATURE] PlayerTabOverlay.extractRenderState uses void GuiGraphicsExtractor.text(...) in 26.1.2; @Redirect '${md.nameAsString}' computes or mutates a non-trivial int return value.",
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 17j. MC 26.1.2 ChatScreen.extractRenderState no longer invokes GuiGraphics.renderTooltip(...)
            //      (chat hover tooltip rendering moved into ChatComponent.extractRenderState; verified via javap).
            if ("net.minecraft.client.gui.screens.ChatScreen" in mixinTargets) {
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    for (ann in md.annotations) {
                        val annName = ann.nameAsString.substringAfterLast('.')
                        if (annName !in setOf("Redirect", "Inject", "WrapOperation", "WrapWithCondition") || ann !is NormalAnnotationExpr) continue
                        val targetsRemovedTooltip = ann.pairs.filter { it.nameAsString == "at" }
                            .flatMap { it.value.findAll(NormalAnnotationExpr::class.java) }
                            .flatMap { it.pairs.filter { p -> p.nameAsString == "target" } }
                            .flatMap { it.value.findAll(StringLiteralExpr::class.java) }
                            .any { lit ->
                                (lit.value.contains("GuiGraphics;renderTooltip(") ||
                                    lit.value.contains("GuiGraphicsExtractor;renderTooltip("))
                            }
                        if (targetsRemovedTooltip) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.gui-and-debug-mixins",
                                    file,
                                    md.begin.map { it.line }.orElse(1),
                                    "[MISSING_TARGET_SDK] ChatScreen.extractRenderState no longer calls GuiGraphics.renderTooltip(...) in MC 26.1.2 (chat tooltip rendering moved into ChatComponent); mixin '${md.nameAsString}' cannot be mapped losslessly.",
                                )
                            )
                        }
                    }
                }
            }

            // 17k. MC 26.1.2 Boat -> AbstractBoat split (checkFallDamage & status field moved to AbstractBoat;
            //      NOTE: AbstractBoat.checkFallDamage in MC 26.1.2 no longer reads field `status` — verified via javap -c -> fail closed!)
            fun evalConstString(expr: Expression): String? = when (expr) {
                is StringLiteralExpr -> expr.value
                is com.github.javaparser.ast.expr.EnclosedExpr -> evalConstString(expr.inner)
                is com.github.javaparser.ast.expr.BinaryExpr -> if (expr.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.PLUS) {
                    val l = evalConstString(expr.left)
                    val rv = evalConstString(expr.right)
                    if (l != null && rv != null) l + rv else null
                } else null
                else -> null
            }
            val boatTargets = setOf("net.minecraft.world.entity.vehicle.Boat", "net.minecraft.world.entity.vehicle.boat.Boat")
            if (mixinTargets.any { it in boatTargets }) {
                val abstractBoatFqn = "net.minecraft.world.entity.vehicle.boat.AbstractBoat"
                var refusedRemovedCheckFallStatus = false
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    for (ann in md.annotations) {
                        val annName = ann.nameAsString.substringAfterLast('.')
                        if (annName !in setOf("Redirect", "Inject", "ModifyVariable", "ModifyExpressionValue", "WrapOperation") || ann !is NormalAnnotationExpr) continue
                        val targetsCheckFall = ann.pairs.any { p ->
                            p.nameAsString == "method" && (
                                evalConstString(p.value)?.let { it == "checkFallDamage" || it.startsWith("checkFallDamage(") } == true ||
                                    p.value.findAll(StringLiteralExpr::class.java).any {
                                        it.value == "checkFallDamage" || it.value.startsWith("checkFallDamage(")
                                    }
                                )
                        }
                        val targetsStatusField = ann.pairs.filter { it.nameAsString == "at" }
                            .flatMap { it.value.findAll(NormalAnnotationExpr::class.java) }
                            .flatMap { it.pairs.filter { p -> p.nameAsString == "target" } }
                            .any { p ->
                                val full = evalConstString(p.value)
                                val combined = full ?: p.value.findAll(StringLiteralExpr::class.java).joinToString("") { it.value }
                                combined.contains("Boat;status:") || combined.contains("Boat;oldStatus:")
                            }
                        if (targetsCheckFall && targetsStatusField) {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.boat-mixin",
                                    file,
                                    md.begin.map { it.line }.orElse(1),
                                    "[MISSING_TARGET_SDK] AbstractBoat.checkFallDamage() in MC 26.1.2 no longer reads field 'status' (verified in MC 26.1.2 bytecode); mixin '${md.nameAsString}' cannot be mapped losslessly.",
                                )
                            )
                            refusedRemovedCheckFallStatus = true
                        }
                    }
                }
                val targetsAbstractBoatMember = !refusedRemovedCheckFallStatus && td.findAll(AnnotationExpr::class.java).any { ann ->
                    ann.findAll(StringLiteralExpr::class.java).any { lit ->
                        lit.value == "checkFallDamage" || lit.value.startsWith("checkFallDamage(") ||
                            lit.value == "getStatus" || lit.value.startsWith("getStatus(") ||
                            lit.value == "isUnderwater" || lit.value.startsWith("isUnderwater(") ||
                            lit.value.contains("Boat;status:") || lit.value.contains("Boat;oldStatus:") ||
                            lit.value.contains("Boat\$Status;")
                    }
                }
                if (targetsAbstractBoatMember) {
                    ensureImport(cu, abstractBoatFqn)
                    for (ann in td.annotations) {
                        if (ann.nameAsString.substringAfterLast('.') != "Mixin") continue
                        for (ce in ann.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java)) {
                            if (ce.typeAsString.substringAfterLast('.') == "Boat") {
                                ce.setType(ClassOrInterfaceType(null, "AbstractBoat"))
                            }
                        }
                    }
                    for (ann in td.findAll(AnnotationExpr::class.java)) {
                        for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                            var v = lit.value
                            v = v.replace("Lnet/minecraft/world/entity/vehicle/Boat;", "Lnet/minecraft/world/entity/vehicle/boat/AbstractBoat;")
                            v = v.replace("Lnet/minecraft/world/entity/vehicle/boat/Boat;", "Lnet/minecraft/world/entity/vehicle/boat/AbstractBoat;")
                            v = v.replace("Lnet/minecraft/world/entity/vehicle/Boat\$Status;", "Lnet/minecraft/world/entity/vehicle/boat/AbstractBoat\$Status;")
                            v = v.replace("Lnet/minecraft/world/entity/vehicle/boat/Boat\$Status;", "Lnet/minecraft/world/entity/vehicle/boat/AbstractBoat\$Status;")
                            if (v != lit.value) lit.setString(v)
                        }
                    }
                    for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                        for (p in md.parameters) {
                            if (p.typeAsString.substringAfterLast('.') == "Boat") {
                                p.setType(ClassOrInterfaceType(null, "AbstractBoat"))
                            }
                        }
                    }
                    for (t in td.findAll(ClassOrInterfaceType::class.java)) {
                        if (t.nameAsString == "Status" && t.scope.map { it.nameAsString == "Boat" }.orElse(false)) {
                            t.setScope(ClassOrInterfaceType(null, "AbstractBoat"))
                        }
                    }
                    for (fa in td.findAll(FieldAccessExpr::class.java)) {
                        val sc = fa.scope as? FieldAccessExpr ?: continue
                        if (sc.nameAsString == "Status" && (sc.scope as? NameExpr)?.nameAsString == "Boat") {
                            sc.setScope(NameExpr("AbstractBoat"))
                        }
                    }
                    cu.imports.removeIf { !it.isStatic && it.nameAsString in boatTargets }
                    hitRules.add("fabric.h2.boat-mixin")
                }
            }

            // 17l. MC 26.1.2 Cow -> AbstractCow superclass split (registerGoals moved from Cow to AbstractCow; verified via javap)
            val cowTargets = setOf("net.minecraft.world.entity.animal.Cow", "net.minecraft.world.entity.animal.cow.Cow")
            if (mixinTargets.any { it in cowTargets }) {
                val abstractCowFqn = "net.minecraft.world.entity.animal.cow.AbstractCow"
                val targetsMovedCowMethod = td.findAll(AnnotationExpr::class.java).any { ann ->
                    ann.findAll(StringLiteralExpr::class.java).any { lit ->
                        lit.value == "registerGoals" || lit.value.startsWith("registerGoals(")
                    }
                }
                if (targetsMovedCowMethod) {
                    ensureImport(cu, abstractCowFqn)
                    for (ann in td.annotations) {
                        if (ann.nameAsString.substringAfterLast('.') != "Mixin") continue
                        for (ce in ann.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java)) {
                            if (ce.typeAsString.substringAfterLast('.') == "Cow") {
                                ce.setType(ClassOrInterfaceType(null, "AbstractCow"))
                            }
                        }
                    }
                    val stillUsesCow = td.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "Cow" } ||
                        td.findAll(NameExpr::class.java).any { it.nameAsString == "Cow" }
                    if (!stillUsesCow) {
                        cu.imports.removeIf { !it.isStatic && it.nameAsString in cowTargets }
                    }
                    hitRules.add("fabric.h2.entity-mixin-superclass-moves")
                }
            }

            // 17n. MC 26.1.2 GameRenderer.pick(Entity, double, double, float) -> private static LocalPlayer.pick(Entity, double, double, float)
            //      Verified via MC 26.1.2 javap -c LocalPlayer.pick: identical bytecode, LVT & injection points; owner moved to LocalPlayer as static.
            val gameRendererFqn = "net.minecraft.client.renderer.GameRenderer"
            if (gameRendererFqn in mixinTargets) {
                val mixinInjectorAnns = setOf("Inject", "Redirect", "ModifyVariable", "ModifyArg", "ModifyArgs", "ModifyConstant", "ModifyExpressionValue", "ModifyReceiver", "ModifyReturnValue", "WrapOperation", "WrapWithCondition")
                val allMixinMethods = td.members.filterIsInstance<MethodDeclaration>().filter { md ->
                    md.annotations.any { it.nameAsString.substringAfterLast('.') in mixinInjectorAnns }
                }
                fun isPick4Target(md: MethodDeclaration): Boolean {
                    val methods = md.annotations.filterIsInstance<NormalAnnotationExpr>()
                        .flatMap { it.pairs.filter { p -> p.nameAsString == "method" } }
                        .flatMap { it.value.findAll(StringLiteralExpr::class.java) }
                        .map { it.value }
                    return methods.any { it == "pick" || it == "pick(Lnet/minecraft/world/entity/Entity;DDF)Lnet/minecraft/world/phys/HitResult;" }
                }
                val pickMethods = allMixinMethods.filter(::isPick4Target)
                if (pickMethods.isNotEmpty()) {
                    val is4ArgPickShape = pickMethods.any { md ->
                        val annStr = md.annotations.joinToString(" ") { it.toString() }
                        annStr.contains("HitResult;") || annStr.contains("ProjectileUtil;getEntityHitResult") ||
                            md.parameters.any { p -> p.typeAsString.substringAfterLast('.') in setOf("HitResult", "EntityHitResult") }
                    }
                    val hasShadows = td.members.any { m ->
                        m.annotations.any { it.nameAsString.substringAfterLast('.') in setOf("Shadow", "Accessor", "Invoker") }
                    }
                    val hasThisOrSuper = pickMethods.any { md ->
                        md.findAll(com.github.javaparser.ast.expr.ThisExpr::class.java).isNotEmpty() ||
                            md.findAll(com.github.javaparser.ast.expr.SuperExpr::class.java).isNotEmpty()
                    }
                    val allFieldsPrivate = td.members.filterIsInstance<com.github.javaparser.ast.body.FieldDeclaration>().all { it.isPrivate }
                    val singleTargetOnlyPick = mixinTargets.size == 1 && allMixinMethods.size == pickMethods.size
                    if (is4ArgPickShape && singleTargetOnlyPick && !hasShadows && !hasThisOrSuper && allFieldsPrivate) {
                        val localPlayerFqn = "net.minecraft.client.player.LocalPlayer"
                        ensureImport(cu, localPlayerFqn)
                        for (ann in td.annotations) {
                            if (ann.nameAsString.substringAfterLast('.') != "Mixin") continue
                            for (ce in ann.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java)) {
                                if (ce.typeAsString.substringAfterLast('.') == "GameRenderer") {
                                    ce.setType(ClassOrInterfaceType(null, "LocalPlayer"))
                                }
                            }
                        }
                        for (fd in td.members.filterIsInstance<com.github.javaparser.ast.body.FieldDeclaration>()) {
                            if (!fd.isStatic) {
                                fd.addModifier(com.github.javaparser.ast.Modifier.Keyword.STATIC)
                            }
                        }
                        for (md in pickMethods) {
                            if (!md.isStatic) {
                                md.addModifier(com.github.javaparser.ast.Modifier.Keyword.STATIC)
                            }
                            for (ann in md.annotations.filterIsInstance<NormalAnnotationExpr>()) {
                                for (pair in ann.pairs) {
                                    if (pair.nameAsString == "method") {
                                        for (lit in pair.value.findAll(StringLiteralExpr::class.java)) {
                                            if (lit.value == "pick") {
                                                lit.setString("pick(Lnet/minecraft/world/entity/Entity;DDF)Lnet/minecraft/world/phys/HitResult;")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        val stillUsesGr = td.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "GameRenderer" } ||
                            td.findAll(NameExpr::class.java).any { it.nameAsString == "GameRenderer" }
                        if (!stillUsesGr) {
                            cu.imports.removeIf { !it.isStatic && it.nameAsString == gameRendererFqn }
                        }
                        hitRules.add("fabric.h2.game-renderer-pick-mixin")
                    } else {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h2.game-renderer-pick-mixin",
                                file,
                                td.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] GameRenderer.pick(...) moved to static LocalPlayer.pick(...) / Minecraft.pick(float) in MC 26.1.2; mixin '${td.nameAsString}' cannot be moved losslessly (mixed targets, @Shadow/this access, non-private fields, or non-4-arg pick).",
                            )
                        )
                    }
                }
            }

            // 17o. MC 26.1.2 @Mixin(Player.class): Player.<init> changed from (Level, BlockPos, float, GameProfile) to (Level, GameProfile).
            //      Verified via MC 26.1.2 javap -p net.minecraft.world.entity.player.Player.
            //      Drop unused (BlockPos, float) params on @Inject("<init>") losslessly; fail closed if referenced or LocalCapture is used.
            val playerFqn = "net.minecraft.world.entity.player.Player"
            if (playerFqn in mixinTargets) {
                val oldInitDesc = "<init>(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;FLcom/mojang/authlib/GameProfile;)V"
                val newInitDesc = "<init>(Lnet/minecraft/world/level/Level;Lcom/mojang/authlib/GameProfile;)V"
                var droppedBlockPosParam = false
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    val injectAnn = md.annotations.filterIsInstance<NormalAnnotationExpr>()
                        .firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } ?: continue
                    val methodLits = injectAnn.pairs.filter { it.nameAsString == "method" }
                        .flatMap { it.value.findAll(StringLiteralExpr::class.java) }
                    if (methodLits.none { it.value == "<init>" || it.value == oldInitDesc }) continue
                    val usesLocalCapture = injectAnn.pairs.any { it.nameAsString == "locals" }
                    val params = md.parameters
                    val matchesOld5 = params.size == 5 &&
                        params[0].typeAsString.substringAfterLast('.') == "Level" &&
                        params[1].typeAsString.substringAfterLast('.') == "BlockPos" &&
                        params[2].typeAsString == "float" &&
                        params[3].typeAsString.substringAfterLast('.') == "GameProfile" &&
                        params[4].typeAsString.substringAfterLast('.') == "CallbackInfo"
                    if (matchesOld5 && !usesLocalCapture) {
                        val posName = params[1].nameAsString
                        val yawName = params[2].nameAsString
                        val body = md.body.orElse(null)
                        val usedRemoved = body != null && body.findAll(NameExpr::class.java).any {
                            it.nameAsString == posName || it.nameAsString == yawName
                        }
                        if (!usedRemoved) {
                            md.parameters.removeAt(2)
                            md.parameters.removeAt(1)
                            for (lit in methodLits) {
                                if (lit.value == oldInitDesc) lit.setString(newInitDesc)
                            }
                            droppedBlockPosParam = true
                            hitRules.add("fabric.h2.player-ctor-mixin")
                        } else {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.player-ctor-mixin",
                                    file,
                                    md.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] Player.<init> removed (BlockPos, float) parameters in MC 26.1.2; @Inject handler '${md.nameAsString}' references '$posName' or '$yawName'.",
                                )
                            )
                        }
                    } else if (usesLocalCapture || params.any { it.typeAsString.substringAfterLast('.') == "BlockPos" }) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h2.player-ctor-mixin",
                                file,
                                md.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] Player.<init> changed to (Level, GameProfile) in MC 26.1.2; cannot losslessly rewrite @Inject handler '${md.nameAsString}'.",
                            )
                        )
                    } else {
                        for (lit in methodLits) {
                            if (lit.value == oldInitDesc) {
                                lit.setString(newInitDesc)
                                hitRules.add("fabric.h2.player-ctor-mixin")
                            }
                        }
                    }
                }
                if (droppedBlockPosParam) {
                    val stillUsesBp = cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "BlockPos" } ||
                        cu.findAll(NameExpr::class.java).any { it.nameAsString == "BlockPos" }
                    if (!stillUsesBp) {
                        cu.imports.removeIf { !it.isStatic && it.nameAsString == "net.minecraft.core.BlockPos" }
                    }
                }
            }

            // 17p. MC 26.1.2 @Mixin(Entity.class): @Shadow interact(Player, InteractionHand) gained 3rd Vec3 parameter.
            //      Verified via MC 26.1.2 javap -p net.minecraft.world.entity.Entity.
            //      Update dead/uncalled @Shadow losslessly; fail closed if invoked/referenced inside the mixin.
            if ("net.minecraft.world.entity.Entity" in mixinTargets) {
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    if (md.nameAsString != "interact" || md.parameters.size != 2) continue
                    val isShadow = md.annotations.any { it.nameAsString.substringAfterLast('.') == "Shadow" }
                    if (!isShadow) continue
                    val p0 = md.parameters[0].typeAsString.substringAfterLast('.')
                    val p1 = md.parameters[1].typeAsString.substringAfterLast('.')
                    if (p0 != "Player" || p1 != "InteractionHand") continue
                    val calledInMixin = td.findAll(MethodCallExpr::class.java).any { call ->
                        call.nameAsString == "interact" &&
                            call.arguments.size == 2 &&
                            (call.scope.isEmpty || call.scope.get() is com.github.javaparser.ast.expr.ThisExpr || call.scope.get() is com.github.javaparser.ast.expr.SuperExpr)
                    } || td.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any { ref ->
                        ref.identifier == "interact"
                    }
                    if (!calledInMixin) {
                        val vec3Fqn = "net.minecraft.world.phys.Vec3"
                        val vec3TypeName = if (r.isSimpleNameSafeAt(md, "Vec3", vec3Fqn, willImportTarget = true, allowVarCollision = true)) {
                            ensureImport(cu, vec3Fqn)
                            "Vec3"
                        } else {
                            vec3Fqn
                        }
                        md.addParameter(vec3TypeName, "modporter${'$'}location")
                        hitRules.add("fabric.h2.entity-interact-shadow")
                    } else {
                        refusals.add(
                            RuleRefusal(
                                "fabric.h2.entity-interact-shadow",
                                file,
                                md.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] Entity.interact(Player, InteractionHand) gained a required Vec3 location parameter in MC 26.1.2; @Shadow interact is called inside '${td.nameAsString}' and cannot invent a click location.",
                            )
                        )
                    }
                }
            }

            // 17q. Fail-closed refusals for removed MC 26.1.2 Mixin target methods (bytecode-verified absent in MC 26.1.2):
            //      - Player.eat(...) (moved to Consumable/FoodProperties.onConsume)
            //      - PauseScreen.onDisconnect() (removed)
            //      - GameRenderer.renderItemActivationAnimation and its four shadow fields.
            //        displayItemActivation still exists, but now delegates to ScreenEffectRenderer.
            val removedMixinTargets = mutableListOf<Triple<String, String, String>>()
            fun annotationOwner(ann: AnnotationExpr): String? =
                if ('.' in ann.nameAsString) ann.nameAsString else r.resolveUnqualifiedType(ann.nameAsString, ann)
            val isMixin = td.annotations.any { annotationOwner(it) == "org.spongepowered.asm.mixin.Mixin" }
            if (isMixin && "net.minecraft.client.gui.screens.ReceivingLevelScreen" in mixinTargets) {
                refusals.add(RuleRefusal("fabric.h2.removed-mc-mixin-targets", file, td.begin.map { it.line }.orElse(1),
                    "[MISSING_TARGET_SDK] ReceivingLevelScreen was removed in MC 26.1.2. " +
                        "LevelLoadingScreen covers additional loading states and is not an equivalent mixin target."))
            }
            if (isMixin && "net.minecraft.client.gui.components.AbstractSelectionList" in mixinTargets) {
                removedMixinTargets.add(Triple(
                    "renderSelection", "AbstractSelectionList.renderSelection(...)",
                    "AbstractSelectionList.renderSelection(...) was replaced by extractSelection(GuiGraphicsExtractor, Entry, int) " +
                        "in MC 26.1.2. The old coordinates and colors are no longer supplied.",
                ))
            }
            if (isMixin) {
                // A successful Java compile cannot validate the invocation descriptor
                // or the positional Args indices used by an injector.
                val oldSprites = setOf(
                    "Lnet/minecraft/client/gui/GuiGraphics;blitSprite(Lnet/minecraft/resources/ResourceLocation;IIII)V",
                    "Lnet/minecraft/client/gui/GuiGraphicsExtractor;blitSprite(Lnet/minecraft/resources/Identifier;IIII)V",
                )
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    for (ann in md.annotations.filterIsInstance<NormalAnnotationExpr>()) {
                        if (annotationOwner(ann) !in setOf("org.spongepowered.asm.mixin.injection.ModifyArgs",
                                "org.spongepowered.asm.mixin.injection.ModifyArg")) continue
                        val legacy = ann.pairs.filter { it.nameAsString == "at" }
                            .flatMap { it.value.findAll(NormalAnnotationExpr::class.java) }
                            .any { at -> annotationOwner(at) == "org.spongepowered.asm.mixin.injection.At" &&
                                at.pairs.any { it.nameAsString == "target" && (it.value as? StringLiteralExpr)?.value in oldSprites } }
                        if (legacy) {
                            refusals.add(RuleRefusal("fabric.h2.removed-mc-mixin-targets", file, md.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] GuiGraphicsExtractor.blitSprite gained a leading RenderPipeline in MC 26.1.2. " +
                                    "Cannot preserve the original argument indices in '${md.nameAsString}'."))
                        }
                    }
                }
            }
            if (isMixin && "net.minecraft.world.entity.player.Inventory" in mixinTargets) {
                removedMixinTargets.add(Triple(
                    "swapPaint", "Inventory.swapPaint(double)",
                    "Inventory.swapPaint(double) was removed in MC 26.1.2. The slot setter does not receive the scroll delta.",
                ))
            }
            if (isMixin && mixinTargets.any { it == "net.minecraft.world.level.GameRules" ||
                    it == "net.minecraft.world.level.gamerules.GameRules" }) {
                // The old BooleanValue factory no longer exists. A successful compilation
                // cannot check the constant-pool reference inside a Mixin selector.
                val factories = setOf("world/level", "world/level/gamerules").map {
                    "Lnet/minecraft/$it/GameRules\$BooleanValue;create("
                }
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    for (ann in md.annotations.filterIsInstance<NormalAnnotationExpr>()) {
                        if (annotationOwner(ann) != "org.spongepowered.asm.mixin.injection.ModifyArg") continue
                        val obsolete = ann.pairs.filter { it.nameAsString == "at" }
                            .flatMap { it.value.findAll(NormalAnnotationExpr::class.java) }
                            .any { at -> annotationOwner(at) == "org.spongepowered.asm.mixin.injection.At" &&
                                at.pairs.any { pair -> pair.nameAsString == "target" &&
                                    (pair.value as? StringLiteralExpr)?.value?.let { target -> factories.any(target::startsWith) } == true } }
                        if (obsolete) {
                            refusals.add(RuleRefusal("fabric.h2.removed-mc-mixin-targets", file, md.begin.map { it.line }.orElse(1),
                                "[MISSING_TARGET_SDK] GameRules.BooleanValue.create was removed in MC 26.1.2. " +
                                    "Cannot preserve the @ModifyArg invocation in '${md.nameAsString}'."))
                        }
                    }
                }
            }
            if (isMixin && mixinTargets.any { it in setOf(
                    "net.minecraft.world.entity.npc.Villager", "net.minecraft.world.entity.npc.AbstractVillager",
                    "net.minecraft.world.entity.npc.villager.Villager", "net.minecraft.world.entity.npc.villager.AbstractVillager",
                ) }) {
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    if (md.parameters.isNotEmpty()) continue
                    val invoker = md.annotations.firstOrNull {
                        annotationOwner(it) == "org.spongepowered.asm.mixin.gen.Invoker"
                    } ?: continue
                    val value = when (invoker) {
                        is SingleMemberAnnotationExpr -> invoker.memberValue
                        is NormalAnnotationExpr -> invoker.pairs.firstOrNull { it.nameAsString == "value" }?.value
                        else -> null
                    }
                    val implicit = value == null || (value as? StringLiteralExpr)?.value == ""
                    if ((value as? StringLiteralExpr)?.value == "updateTrades" ||
                        (implicit && md.nameAsString in setOf("invokeUpdateTrades", "callUpdateTrades"))
                    ) {
                        refusals.add(RuleRefusal("fabric.h2.removed-mc-mixin-targets", file, md.begin.map { it.line }.orElse(1),
                            "[MISSING_TARGET_SDK] Villager.updateTrades() now requires ServerLevel in MC 26.1.2. " +
                                "A zero-argument invoker cannot supply the server level."))
                    }
                }
            }
            // ItemStack.is(Item) is now inherited with an erased Object parameter.
            // mobInteract still has exactly one such invocation, with Items.BRUSH.
            // Other callers can also test non-Item values through the erased descriptor.
            val armadillo = "net.minecraft.world.entity.animal.armadillo.Armadillo"
            if (isMixin && armadillo in mixinTargets) {
                val oldTest = "Lnet/minecraft/world/item/ItemStack;is(Lnet/minecraft/world/item/Item;)Z"
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    for (redirect in md.annotations.filterIsInstance<NormalAnnotationExpr>()) {
                        if (annotationOwner(redirect) != "org.spongepowered.asm.mixin.injection.Redirect") continue
                        val sites = redirect.pairs.filter { it.nameAsString == "at" }
                            .flatMap { it.value.findAll(NormalAnnotationExpr::class.java) }
                            .filter { annotationOwner(it) == "org.spongepowered.asm.mixin.injection.At" }
                        if (sites.none { at -> at.pairs.any { it.nameAsString == "target" &&
                                (it.value as? StringLiteralExpr)?.value == oldTest } }) continue
                        val at = redirect.pairs.singleOrNull { it.nameAsString == "at" }?.value as? NormalAnnotationExpr
                        val selector = redirect.pairs.singleOrNull { it.nameAsString == "method" }?.value as? StringLiteralExpr
                        val params = md.parameters
                        val rule = "fabric.h2.item-stack-is-redirect"
                        if (r.resolveExactMixinTargets(td) == setOf(armadillo) &&
                            selector?.value == "mobInteract" && redirect.pairs.size == 2 &&
                            at != null && sites.singleOrNull() === at && at.pairs.size == 2 &&
                            at.pairs.any { it.nameAsString == "value" && (it.value as? StringLiteralExpr)?.value == "INVOKE" } &&
                            md.annotations.size == 1 && md.isPrivate && !md.isStatic && md.body.isPresent &&
                            md.typeAsString == "boolean" && params.size == 2 &&
                            params.all { it.annotations.isEmpty() && !it.isVarArgs && it.type.annotations.isEmpty() } &&
                            r.resolveTypeFqn(params[0].type) == "net.minecraft.world.item.ItemStack" &&
                            r.resolveTypeFqn(params[1].type) == "net.minecraft.world.item.Item" &&
                            md.findAll(NameExpr::class.java).none { it.nameAsString == params[1].nameAsString }
                        ) {
                            val target = at.pairs.single { it.nameAsString == "target" }.value.asStringLiteralExpr()
                            target.setString("Lnet/minecraft/world/item/ItemStack;is(Ljava/lang/Object;)Z")
                            params[1].setType(parseType("java.lang.Object"))
                            hitRules.add(rule)
                        } else {
                            refusals.add(RuleRefusal(rule, file, md.begin.map { it.line }.orElse(1),
                                "[NON_LOSSLESS_FEATURE] Cannot prove a single Armadillo.mobInteract redirect " +
                                    "with an unused Item argument for the erased ItemStack.is(Object) descriptor."))
                        }
                    }
                }
            }
            // The relative teleport overload now takes PositionMoveRotation and Set<Relative>.
            // Mixin permits a callback-only handler when no original arguments are used.
            if (isMixin && "net.minecraft.server.network.ServerGamePacketListenerImpl" in mixinTargets) {
                val oldTeleport = "teleport(DDDFFLjava/util/Set;)V"
                val newTeleport = "teleport(Lnet/minecraft/world/entity/PositionMoveRotation;Ljava/util/Set;)V"
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    val inject = md.annotations.filterIsInstance<NormalAnnotationExpr>().firstOrNull { ann ->
                        annotationOwner(ann) == "org.spongepowered.asm.mixin.injection.Inject" &&
                            ann.pairs.any { p -> p.nameAsString == "method" &&
                                p.value.findAll(StringLiteralExpr::class.java).any { it.value == oldTeleport } }
                    } ?: continue
                    val selector = inject.pairs.singleOrNull { it.nameAsString == "method" }?.value as? StringLiteralExpr
                    val at = inject.pairs.singleOrNull { it.nameAsString == "at" }?.value as? SingleMemberAnnotationExpr
                    val params = md.parameters
                    val callbackOnly = params.size == 1
                    val unusedArgs = params.size == 7 &&
                        params.take(5).map { it.typeAsString } == listOf("double", "double", "double", "float", "float") &&
                        r.resolveTypeFqn(params[5].type) == "java.util.Set" &&
                        params.take(6).all { p -> p.annotations.isEmpty() && !p.isVarArgs &&
                            md.findAll(NameExpr::class.java).none { it.nameAsString == p.nameAsString } }
                    if (r.resolveExactMixinTargets(td)?.size == 1 && selector?.value == oldTeleport &&
                        at != null && annotationOwner(at) == "org.spongepowered.asm.mixin.injection.At" &&
                        (at.memberValue as? StringLiteralExpr)?.value == "HEAD" &&
                        md.annotations.size == 1 && md.isPrivate && !md.isStatic && md.type.isVoidType && md.body.isPresent &&
                        (callbackOnly || unusedArgs) && r.resolveTypeFqn(params.last().type) ==
                            "org.spongepowered.asm.mixin.injection.callback.CallbackInfo"
                    ) {
                        selector.setString(newTeleport)
                        if (unusedArgs) repeat(6) { params.removeAt(0) }
                        hitRules.add("fabric.h2.server-and-player-api")
                    } else {
                        refusals.add(RuleRefusal("fabric.h2.server-and-player-api", file, md.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] Cannot prove a callback-only HEAD injection for ServerGamePacketListenerImpl.$oldTeleport."))
                    }
                }
            }
            if (isMixin && gameRendererFqn in mixinTargets) {
                val removedFields = setOf("itemActivationItem", "itemActivationTicks", "itemActivationOffX", "itemActivationOffY")
                val shadows = td.members.filterIsInstance<FieldDeclaration>()
                    .filter { fd -> fd.annotations.any { annotationOwner(it) == "org.spongepowered.asm.mixin.Shadow" } }
                    .flatMap { fd -> fd.variables.map { it.nameAsString } }
                    .filter { it in removedFields }
                if (shadows.isNotEmpty()) {
                    refusals.add(RuleRefusal(
                        "fabric.h2.removed-mc-mixin-targets", file, td.begin.map { it.line }.orElse(1),
                        "[MISSING_TARGET_SDK] GameRenderer no longer owns @Shadow fields ${shadows.joinToString()} in MC 26.1.2. " +
                            "Item activation is delegated to ScreenEffectRenderer.",
                    ))
                }
                removedMixinTargets.add(Triple(
                    "renderItemActivationAnimation", "GameRenderer.renderItemActivationAnimation(...)",
                    "GameRenderer.renderItemActivationAnimation(...) was removed in MC 26.1.2. " +
                        "The ScreenEffectRenderer path has no equivalent injection point on GameRenderer.",
                ))
            }
            if (isMixin && "net.minecraft.client.renderer.LevelRenderer" in mixinTargets) {
                removedMixinTargets.add(Triple(
                    "levelEvent", "LevelRenderer.levelEvent(...)",
                    "LevelRenderer.levelEvent(...) moved to LevelEventHandler in MC 26.1.2. " +
                        "The original receiver and access to the private jukebox handlers cannot be preserved.",
                ))
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    val accessor = md.annotations.firstOrNull {
                        annotationOwner(it) == "org.spongepowered.asm.mixin.gen.Accessor"
                    } ?: continue
                    val field = when (accessor) {
                        is SingleMemberAnnotationExpr -> accessor.memberValue
                        is NormalAnnotationExpr -> accessor.pairs.firstOrNull { it.nameAsString == "value" }?.value
                        else -> null
                    }
                    if ((field as? StringLiteralExpr)?.value == "playingJukeboxSongs" ||
                        (field == null && md.nameAsString in setOf("getPlayingJukeboxSongs", "setPlayingJukeboxSongs"))
                    ) {
                        refusals.add(RuleRefusal("fabric.h2.removed-mc-mixin-targets", file, md.begin.map { it.line }.orElse(1),
                            "[MISSING_TARGET_SDK] LevelRenderer.playingJukeboxSongs moved to LevelEventHandler in MC 26.1.2."))
                    }
                }
            }
            // In 26.1.2 tick() also guards Overlay.tick() with this field. An unbounded
            // expression injector can now force a call through a null overlay.
            if (isMixin && "net.minecraft.client.Minecraft" in mixinTargets) {
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    val definition = md.annotations.filterIsInstance<NormalAnnotationExpr>().firstOrNull {
                        annotationOwner(it) == "com.llamalad7.mixinextras.expression.Definition" &&
                            it.pairs.any { p -> p.nameAsString == "field" && (p.value as? StringLiteralExpr)?.value ==
                                "Lnet/minecraft/client/Minecraft;overlay:Lnet/minecraft/client/gui/screens/Overlay;" }
                    } ?: continue
                    val id = (definition.pairs.firstOrNull { it.nameAsString == "id" }?.value as? StringLiteralExpr)?.value ?: continue
                    if (md.annotations.none { ann ->
                            annotationOwner(ann) == "com.llamalad7.mixinextras.expression.Expression" &&
                                ann.findAll(StringLiteralExpr::class.java).any { it.value.filterNot(Char::isWhitespace) == "this.$id==null" }
                        }) continue
                    val affected = md.annotations.filterIsInstance<NormalAnnotationExpr>().any { ann ->
                        annotationOwner(ann) == "com.llamalad7.mixinextras.injector.ModifyExpressionValue" &&
                            ann.pairs.any { p -> p.nameAsString == "method" && p.value.findAll(StringLiteralExpr::class.java)
                                .any { it.value in setOf("tick", "tick()V") } } &&
                            ann.pairs.any { p -> p.nameAsString == "at" && p.value.findAll(StringLiteralExpr::class.java)
                                .any { it.value == "MIXINEXTRAS:EXPRESSION" } }
                    }
                    if (affected) {
                        refusals.add(RuleRefusal("fabric.h2.removed-mc-mixin-targets", file, md.begin.map { it.line }.orElse(1),
                            "[NON_LOSSLESS_FEATURE] Minecraft.tick() overlay null checks also guard Overlay.tick() in MC 26.1.2. " +
                                "Cannot prove the same expression injection point."))
                    }
                }
            }
            if (playerFqn in mixinTargets) {
                removedMixinTargets.add(
                    Triple("eat", "Player.eat(...)", "Player.eat(...) was removed in MC 26.1.2 (moved to Consumable/FoodProperties.onConsume); cannot losslessly migrate @Mixin(Player.class) targeting 'eat'.")
                )
            }
            if ("net.minecraft.client.gui.screens.PauseScreen" in mixinTargets) {
                removedMixinTargets.add(
                    Triple("onDisconnect", "PauseScreen.onDisconnect()", "PauseScreen.onDisconnect() was removed in MC 26.1.2; cannot losslessly migrate @Mixin(PauseScreen.class) targeting 'onDisconnect'.")
                )
            }
            if (removedMixinTargets.isNotEmpty()) {
                val injectorAnns = setOf("Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant", "ModifyExpressionValue", "ModifyReceiver", "ModifyReturnValue", "WrapOperation", "WrapWithCondition")
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    for (ann in md.annotations.filterIsInstance<NormalAnnotationExpr>()) {
                        if (ann.nameAsString.substringAfterLast('.') !in injectorAnns) continue
                        val methodLits = ann.pairs.filter { it.nameAsString == "method" }
                            .flatMap { it.value.findAll(StringLiteralExpr::class.java) }
                            .map { it.value }
                        for ((targetName, _, msg) in removedMixinTargets) {
                            if (targetName in setOf("renderItemActivationAnimation", "levelEvent", "renderSelection", "swapPaint") &&
                                annotationOwner(ann)?.substringBeforeLast('.') !in setOf(
                                    "org.spongepowered.asm.mixin.injection", "com.llamalad7.mixinextras.injector",
                                    "com.llamalad7.mixinextras.injector.v2", "com.llamalad7.mixinextras.injector.wrapoperation",
                                )
                            ) continue
                            if (methodLits.any { it == targetName || it.startsWith("$targetName(") }) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h2.removed-mc-mixin-targets",
                                        file,
                                        md.begin.map { it.line }.orElse(1),
                                        "[MISSING_TARGET_SDK] $msg",
                                    )
                                )
                            }
                        }
                    }
                }
            }

            // 17r. Fail-closed refusals for MC 26.1.2 incompatible BlockStateBase.handleNeighborChanged & BlockBehaviour.updateShape Mixin signatures:
            //      - BlockStateBase.handleNeighborChanged(Level, BlockPos, Block, @Nullable Orientation, boolean) replaced neighbor BlockPos with Orientation.
            //      - BlockBehaviour.updateShape(BlockState, LevelReader, ScheduledTickAccess, BlockPos, Direction, BlockPos, BlockState, RandomSource) changed arity & param types.
            val normalizedMixinTargets = mixinTargets.map { it.replace('$', '.') }.toSet()
            val isBlockStateBaseMixin = "net.minecraft.world.level.block.state.BlockBehaviour.BlockStateBase" in normalizedMixinTargets
            val isBlockBehaviourMixin = normalizedMixinTargets.any {
                r.isSubtypeOrEqual(it, setOf(blockBehaviourFqn)) || it.startsWith("net.minecraft.world.level.block.")
            }
            if (isBlockStateBaseMixin || isBlockBehaviourMixin) {
                val injectorAnns = setOf("Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant", "ModifyExpressionValue", "ModifyReceiver", "ModifyReturnValue", "WrapOperation", "WrapWithCondition")
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    for (ann in md.annotations.filterIsInstance<NormalAnnotationExpr>()) {
                        if (ann.nameAsString.substringAfterLast('.') !in injectorAnns) continue
                        val methodLits = ann.pairs.filter { it.nameAsString == "method" }
                            .flatMap { it.value.findAll(StringLiteralExpr::class.java) }
                            .map { it.value }
                        if (isBlockStateBaseMixin && methodLits.any { it == "handleNeighborChanged" || it.startsWith("handleNeighborChanged(") }) {
                            val paramSimples = md.parameters.map { it.typeAsString.substringAfterLast('.') }
                            val hasLegacyNeighborPos = paramSimples.size >= 5 &&
                                paramSimples[0] == "Level" &&
                                paramSimples[1] == "BlockPos" &&
                                paramSimples[2] == "Block" &&
                                paramSimples[3] == "BlockPos" &&
                                paramSimples[4] == "boolean"
                            if (hasLegacyNeighborPos) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h2.removed-mc-mixin-targets",
                                        file,
                                        md.begin.map { it.line }.orElse(1),
                                        "[NON_LOSSLESS_FEATURE] BlockStateBase.handleNeighborChanged replaced neighbor BlockPos parameter with @Nullable Orientation in MC 26.1.2; cannot losslessly migrate handler '${md.nameAsString}'.",
                                    )
                                )
                            }
                        }
                        if (isBlockBehaviourMixin && methodLits.any { it == "updateShape" || it.startsWith("updateShape(") }) {
                            val paramSimples = md.parameters.map { it.typeAsString.substringAfterLast('.') }
                            val hasLegacyUpdateShape = paramSimples.size >= 6 &&
                                paramSimples[0] == "BlockState" &&
                                paramSimples[1] == "Direction" &&
                                paramSimples[2] == "BlockState" &&
                                paramSimples[3] == "LevelAccessor"
                            if (hasLegacyUpdateShape) {
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.h2.removed-mc-mixin-targets",
                                        file,
                                        md.begin.map { it.line }.orElse(1),
                                        "[NON_LOSSLESS_FEATURE] BlockBehaviour.updateShape changed signature to (BlockState, LevelReader, ScheduledTickAccess, BlockPos, Direction, BlockPos, BlockState, RandomSource) in MC 26.1.2; cannot losslessly migrate handler '${md.nameAsString}'.",
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
        for (mc in cu.findAll(MethodCallExpr::class.java)) {
            if (mc.nameAsString !in setOf("isPvpAllowed", "setPvpAllowed")) continue
            val sf = mc.scope.map { r.resolveExprType(it)?.replace('$', '.') }.orElse(null)
            if (sf != null && r.isSubtypeOrEqual(sf, setOf("net.minecraft.server.MinecraftServer"))) {
                refusals.add(
                    RuleRefusal(
                        "fabric.h2.removed-minecraft-server-pvp-mixin",
                        file,
                        mc.begin.map { it.line }.orElse(1),
                        "[MISSING_TARGET_SDK] MinecraftServer.${mc.nameAsString}() was removed in MC 26.1.2 (replaced by per-level GameRules.PVP) and has no server-wide lossless mapping.",
                    )
                )
            }
        }

        // 17m. Fabric API ConventionalBiomeTags v1 -> v2 (1-to-1 bytecode-verified mapping in fabric-convention-tags-v2; fail closed on unmapped v1 constants)
        val convBiomeV1 = "net.fabricmc.fabric.api.tag.convention.v1.ConventionalBiomeTags"
        val convBiomeV2 = "net.fabricmc.fabric.api.tag.convention.v2.ConventionalBiomeTags"
        val hasConvBiomeV1 = cu.imports.any { it.nameAsString == convBiomeV1 || it.nameAsString.startsWith("$convBiomeV1.") } ||
            cu.toString().contains(convBiomeV1)
        if (hasConvBiomeV1) {
            val biomeTagV1ToV2 = mapOf(
                "IN_OVERWORLD" to "IS_OVERWORLD",
                "IN_NETHER" to "IS_NETHER",
                "IN_THE_END" to "IS_END",
                "VOID" to "IS_VOID",
                "CLIMATE_HOT" to "IS_HOT",
                "CLIMATE_TEMPERATE" to "IS_TEMPERATE",
                "CLIMATE_COLD" to "IS_COLD",
                "CLIMATE_WET" to "IS_WET",
                "CLIMATE_DRY" to "IS_DRY",
                "VEGETATION_SPARSE" to "IS_VEGETATION_SPARSE",
                "VEGETATION_DENSE" to "IS_VEGETATION_DENSE",
                "MOUNTAIN" to "IS_MOUNTAIN",
                "MOUNTAIN_PEAK" to "IS_MOUNTAIN_PEAK",
                "MOUNTAIN_SLOPE" to "IS_MOUNTAIN_SLOPE",
                "PLAINS" to "IS_PLAINS",
                "SNOWY_PLAINS" to "IS_SNOWY_PLAINS",
                "FOREST" to "IS_FOREST",
                "TAIGA" to "IS_TAIGA",
                "JUNGLE" to "IS_JUNGLE",
                "SAVANNA" to "IS_SAVANNA",
                "SWAMP" to "IS_SWAMP",
                "DESERT" to "IS_DESERT",
                "BADLANDS" to "IS_BADLANDS",
                "BEACH" to "IS_BEACH",
                "STONY_SHORES" to "IS_STONY_SHORES",
                "MUSHROOM" to "IS_MUSHROOM",
                "RIVER" to "IS_RIVER",
                "OCEAN" to "IS_OCEAN",
                "DEEP_OCEAN" to "IS_DEEP_OCEAN",
                "SHALLOW_OCEAN" to "IS_SHALLOW_OCEAN",
                "UNDERGROUND" to "IS_UNDERGROUND",
                "CAVES" to "IS_CAVE",
                "DEAD" to "IS_DEAD",
                "FLORAL" to "IS_FLORAL",
                "SNOWY" to "IS_SNOWY",
                "ICY" to "IS_ICY",
                "AQUATIC" to "IS_AQUATIC",
                "AQUATIC_ICY" to "IS_AQUATIC_ICY",
                "NETHER_FORESTS" to "IS_NETHER_FOREST",
                "WASTELAND" to "IS_WASTELAND",
                "MAGICAL" to "IS_MAGICAL",
                "RARE" to "IS_RARE",
                "TREE_SAVANNA" to "IS_SAVANNA_TREE",
                "TREE_JUNGLE" to "IS_JUNGLE_TREE",
                "TREE_DECIDUOUS" to "IS_DECIDUOUS_TREE",
                "WINDSWEPT" to "IS_WINDSWEPT",
                "EXTREME_HILLS" to "IS_HILL",
                "END_ISLANDS" to "IS_OUTER_END_ISLAND",
            )
            var convFailed = false
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') != convBiomeV1) continue
                val mappedField = biomeTagV1ToV2[fa.nameAsString]
                if (mappedField != null) {
                    fa.setName(mappedField)
                    hitRules.add("fabric.h2.conventional-tags-v2")
                } else {
                    refusals.add(
                        RuleRefusal(
                            "fabric.h2.conventional-tags-v2",
                            file,
                            fa.begin.map { it.line }.orElse(1),
                            "[MISSING_TARGET_SDK] Fabric API tag.convention.v1.ConventionalBiomeTags.${fa.nameAsString} has no verified 1-to-1 constant in tag.convention.v2.ConventionalBiomeTags.",
                        )
                    )
                    convFailed = true
                }
            }
            if (!convFailed) {
                for (imp in cu.imports.toList()) {
                    if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == convBiomeV1) {
                        imp.setName(convBiomeV2)
                        hitRules.add("fabric.h2.conventional-tags-v2")
                    } else if (imp.isStatic && !imp.isAsterisk && imp.nameAsString.startsWith("$convBiomeV1.")) {
                        val fld = imp.nameAsString.removePrefix("$convBiomeV1.")
                        val mapped = biomeTagV1ToV2[fld]
                        if (mapped != null) {
                            imp.setName("$convBiomeV2.$mapped")
                            hitRules.add("fabric.h2.conventional-tags-v2")
                        } else {
                            refusals.add(
                                RuleRefusal(
                                    "fabric.h2.conventional-tags-v2",
                                    file,
                                    imp.begin.map { it.line }.orElse(1),
                                    "[MISSING_TARGET_SDK] Static import of unmapped ConventionalBiomeTags v1 constant '$fld'.",
                                )
                            )
                        }
                    }
                }
            }
        }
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
