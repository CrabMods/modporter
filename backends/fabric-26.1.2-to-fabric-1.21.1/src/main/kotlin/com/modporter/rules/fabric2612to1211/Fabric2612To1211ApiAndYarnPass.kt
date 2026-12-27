package com.modporter.rules.fabric2612to1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.DoubleLiteralExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.UnknownType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path

/**
 * Pure JavaParser AST + symbol-ownership pass performing:
 *   1. Reversible 26.1.2 -> 1.21.1 semantic transformations (strictly AST/ownership-proven).
 *   2. Explicit refusals (`[NON_LOSSLESS_FEATURE]`, `[AMBIGUOUS_TARGET]`, `[MISSING_TARGET_SDK]`)
 *      for 26.1.2-only / Java 22-25 features without provable lossless 1.21.1 equivalents.
 *   3. Full SDK-backed Official 1.21.1 -> Yarn 1.21.1 class, field, method, override, and Mixin
 *      descriptor normalization joined directly from pinned ProGuard + Intermediary + Yarn artifacts.
 * Zero raw text/regex source rewriting; comments, string literals, shadowed types, and unrelated
 * user methods/types (java.util.Map, java.util.Stack, ModMetadata) are strictly untouched.
 */
internal class Fabric2612To1211ApiAndYarnPass(
    private val sdk: Fabric2612To1211SdkContext,
) : ProjectScopedPass {
    override val name = "Fabric 26.1.2 -> 1.21.1 API & Official->Yarn"
    override val order = 20

    override fun finishProject(projectDir: Path) = Unit

    override val registeredRuleIds = setOf(
        "fabric.b2612.identifier-to-yarn",
        "fabric.b2612.gui-graphics-extractor-to-draw-context",
        "fabric.b2612.matrix3x2f-to-matrix-stack",
        "fabric.b2612.game-rules",
        "fabric.b2612.payload-type-registry",
        "fabric.b2612.sprite-source-registry",
        "fabric.b2612.tooltip-display-hide-tooltip",
        "fabric.b2612.cloth-autoconfig",
        "fabric.b2612.util-platform",
        "fabric.b2612.util-tracing-executor",
        "fabric.b2612.integrated-server-init",
        "fabric.b2612.official-to-yarn-class",
        "fabric.b2612.official-to-yarn-member",
        "fabric.b2612.refuse-unsupported-2612-feature",
    )

    private data class MethodRenameRule(
        val officialName: String,
        val yarnName: String,
        val owners: Set<String>,
        val arities: Set<Int> = emptySet(),
        val requiredArgPrefix: String? = null,
    )

    private data class FieldRenameRule(
        val officialName: String,
        val yarnName: String,
        val owners: Set<String>,
    )

    private data class OverrideRenameRule(
        val officialName: String,
        val yarnName: String,
        val superTypes: Set<String>,
        val arity: Int,
    )

    private val curatedOfficialToYarn = mapOf(
        "net.minecraft.client.Minecraft" to "net.minecraft.client.MinecraftClient",
        "net.minecraft.client.gui.Font" to "net.minecraft.client.font.TextRenderer",
        "net.minecraft.client.gui.GuiGraphics" to "net.minecraft.client.gui.DrawContext",
        "net.minecraft.client.gui.screens.Screen" to "net.minecraft.client.gui.screen.Screen",
        "net.minecraft.client.gui.Gui" to "net.minecraft.client.gui.hud.InGameHud",
        "net.minecraft.client.gui.components.DebugScreenOverlay" to "net.minecraft.client.gui.hud.DebugHud",
        "net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent" to "net.minecraft.client.gui.tooltip.TooltipComponent",
        "net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipPositioner" to "net.minecraft.client.gui.tooltip.TooltipPositioner",
        "net.minecraft.client.renderer.texture.MissingTextureAtlasSprite" to "net.minecraft.client.texture.MissingSprite",
        "com.mojang.blaze3d.platform.NativeImage" to "net.minecraft.client.texture.NativeImage",
        "net.minecraft.client.renderer.texture.SpriteContents" to "net.minecraft.client.texture.SpriteContents",
        "net.minecraft.client.renderer.texture.TextureManager" to "net.minecraft.client.texture.TextureManager",
        "net.minecraft.client.renderer.texture.atlas.SpriteSource" to "net.minecraft.client.texture.atlas.AtlasSource",
        "net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper" to "net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper",
        "net.minecraft.client.renderer.texture.atlas.SpriteSourceType" to "net.minecraft.client.texture.atlas.AtlasSourceType",
        "com.mojang.blaze3d.platform.InputConstants" to "net.minecraft.client.util.InputUtil",
        "com.mojang.blaze3d.platform.Window" to "net.minecraft.client.util.Window",
        "com.mojang.blaze3d.vertex.PoseStack" to "net.minecraft.client.util.math.MatrixStack",
        "net.minecraft.core.component.DataComponents" to "net.minecraft.component.DataComponentTypes",
        "net.minecraft.world.food.FoodProperties" to "net.minecraft.component.type.FoodComponent",
        "net.minecraft.world.effect.MobEffectCategory" to "net.minecraft.entity.effect.StatusEffectCategory",
        "net.minecraft.world.effect.MobEffectInstance" to "net.minecraft.entity.effect.StatusEffectInstance",
        "net.minecraft.world.effect.MobEffects" to "net.minecraft.entity.effect.StatusEffects",
        "net.minecraft.world.food.FoodData" to "net.minecraft.entity.player.HungerManager",
        "net.minecraft.world.entity.player.Player" to "net.minecraft.entity.player.PlayerEntity",
        "net.minecraft.world.item.Item" to "net.minecraft.item.Item",
        "net.minecraft.world.item.Item\$TooltipContext" to "net.minecraft.item.Item\$TooltipContext",
        "net.minecraft.world.item.ItemStack" to "net.minecraft.item.ItemStack",
        "net.minecraft.world.inventory.tooltip.TooltipComponent" to "net.minecraft.item.tooltip.TooltipData",
        "net.minecraft.world.item.TooltipFlag" to "net.minecraft.item.tooltip.TooltipType",
        "net.minecraft.network.Connection" to "net.minecraft.network.ClientConnection",
        "net.minecraft.network.FriendlyByteBuf" to "net.minecraft.network.PacketByteBuf",
        "net.minecraft.network.RegistryFriendlyByteBuf" to "net.minecraft.network.RegistryByteBuf",
        "net.minecraft.network.codec.StreamCodec" to "net.minecraft.network.codec.PacketCodec",
        "net.minecraft.network.codec.ByteBufCodecs" to "net.minecraft.network.codec.PacketCodecs",
        "net.minecraft.network.protocol.common.custom.CustomPacketPayload" to "net.minecraft.network.packet.CustomPayload",
        "net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type" to "net.minecraft.network.packet.CustomPayload.Id",
        "net.minecraft.network.protocol.common.custom.CustomPacketPayload.TypeAndCodec" to "net.minecraft.network.packet.CustomPayload.Type",
        "net.minecraft.server.packs.resources.ResourceManager" to "net.minecraft.resource.ResourceManager",
        "net.minecraft.server.packs.repository.PackRepository" to "net.minecraft.resource.ResourcePackManager",
        "net.minecraft.server.packs.PackType" to "net.minecraft.resource.ResourceType",
        "net.minecraft.server.players.PlayerList" to "net.minecraft.server.PlayerManager",
        "net.minecraft.server.WorldStem" to "net.minecraft.server.SaveLoader",
        "net.minecraft.server.level.progress.ChunkProgressListenerFactory" to "net.minecraft.server.WorldGenerationProgressListenerFactory",
        "net.minecraft.client.server.IntegratedServer" to "net.minecraft.server.integrated.IntegratedServer",
        "net.minecraft.server.network.CommonListenerCookie" to "net.minecraft.server.network.ConnectedClientData",
        "net.minecraft.server.level.ServerPlayer" to "net.minecraft.server.network.ServerPlayerEntity",
        "net.minecraft.util.FormattedCharSink" to "net.minecraft.text.CharacterVisitor",
        "net.minecraft.util.FormattedCharSequence" to "net.minecraft.text.OrderedText",
        "net.minecraft.network.chat.contents.PlainTextContents" to "net.minecraft.text.PlainTextContent",
        "net.minecraft.network.chat.FormattedText" to "net.minecraft.text.StringVisitable",
        "net.minecraft.network.chat.Style" to "net.minecraft.text.Style",
        "net.minecraft.network.chat.Component" to "net.minecraft.text.Text",
        "net.minecraft.network.chat.ComponentContents" to "net.minecraft.text.TextContent",
        "net.minecraft.network.chat.HoverEvent" to "net.minecraft.text.HoverEvent",
        "net.minecraft.network.chat.ClickEvent" to "net.minecraft.text.ClickEvent",
        "net.minecraft.commands.Commands" to "net.minecraft.server.command.CommandManager",
        "net.minecraft.commands.CommandSourceStack" to "net.minecraft.server.command.ServerCommandSource",
        "net.minecraft.WorldVersion" to "net.minecraft.GameVersion",
        "net.minecraft.world.entity.animal.Animal" to "net.minecraft.entity.passive.AnimalEntity",
        "net.minecraft.util.StringDecomposer" to "net.minecraft.text.TextVisitFactory",
        "net.minecraft.server.Services" to "net.minecraft.util.ApiServices",
        "net.minecraft.resources.ResourceLocation" to "net.minecraft.util.Identifier",
        "net.minecraft.util.Util" to "net.minecraft.util.Util",
        "net.minecraft.util.Util.OS" to "net.minecraft.util.Util.OperatingSystem",
        "net.minecraft.util.Util\$OS" to "net.minecraft.util.Util\$OperatingSystem",
        "net.minecraft.util.Mth" to "net.minecraft.util.math.MathHelper",
        "net.minecraft.world.Difficulty" to "net.minecraft.world.Difficulty",
        "net.minecraft.world.level.GameRules" to "net.minecraft.world.GameRules",
        "net.minecraft.world.level.Level" to "net.minecraft.world.World",
        "net.minecraft.world.level.storage.LevelStorageSource" to "net.minecraft.world.level.storage.LevelStorage",
        "net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess" to "net.minecraft.world.level.storage.LevelStorage.Session",
        "net.minecraft.world.level.storage.LevelStorageSource\$LevelStorageAccess" to "net.minecraft.world.level.storage.LevelStorage\$Session",
    )

    private val guiTypes = setOf(
        "net.minecraft.client.gui.GuiGraphicsExtractor",
        "net.minecraft.client.gui.GuiGraphics",
    )

    private val matrixTypes = setOf(
        "org.joml.Matrix3x2fStack",
        "com.mojang.blaze3d.vertex.PoseStack",
    )

    private val officialToYarnMethods by lazy {
        listOf(
            MethodRenameRule("showDebugScreen", "shouldShowDebugHud", setOf("net.minecraft.client.gui.components.DebugScreenOverlay"), setOf(0)),
            MethodRenameRule("getDebugOverlay", "getDebugHud", setOf("net.minecraft.client.Minecraft"), setOf(0)),
            MethodRenameRule("getFoodData", "getHungerManager", setOf("net.minecraft.world.entity.player.Player"), setOf(0)),
            MethodRenameRule("getMainHandItem", "getMainHandStack", setOf("net.minecraft.world.entity.LivingEntity"), setOf(0)),
            MethodRenameRule("getOffhandItem", "getOffHandStack", setOf("net.minecraft.world.entity.LivingEntity"), setOf(0)),
            MethodRenameRule("level", "getWorld", setOf("net.minecraft.world.entity.Entity"), setOf(0)),
            MethodRenameRule("getLevelData", "getLevelProperties", setOf("net.minecraft.world.level.Level"), setOf(0)),
            MethodRenameRule("canEat", "canConsume", setOf("net.minecraft.world.entity.player.Player"), setOf(1)),
            MethodRenameRule("isHurt", "canFoodHeal", setOf("net.minecraft.world.entity.player.Player"), setOf(0)),
            MethodRenameRule("hasEffect", "hasStatusEffect", setOf("net.minecraft.world.entity.LivingEntity"), setOf(1)),
            MethodRenameRule("getEffect", "getEffectType", setOf("net.minecraft.world.effect.MobEffectInstance"), setOf(0)),
            MethodRenameRule("getString", "getText", setOf("net.minecraft.network.chat.Component", "net.minecraft.network.chat.FormattedText"), setOf(0)),
            MethodRenameRule("getContents", "getContent", setOf("net.minecraft.network.chat.Component"), setOf(0)),
            MethodRenameRule("getVisualOrderText", "asOrderedText", setOf("net.minecraft.network.chat.Component"), setOf(0)),
            MethodRenameRule("getUUID", "getUuid", setOf("net.minecraft.world.entity.Entity"), setOf(0)),
            MethodRenameRule("getGuiTicks", "getTicks", setOf("net.minecraft.client.gui.Gui"), setOf(0)),
            MethodRenameRule("has", "contains", setOf("net.minecraft.world.item.ItemStack", "net.minecraft.core.component.DataComponentHolder"), setOf(1), requiredArgPrefix = "DataComponent"),
            MethodRenameRule("getWindow", "getHandle", setOf("com.mojang.blaze3d.platform.Window"), setOf(0)),
            MethodRenameRule("getGuiScaledWidth", "getScaledWidth", setOf("com.mojang.blaze3d.platform.Window"), setOf(0)),
            MethodRenameRule("getGuiScaledHeight", "getScaledHeight", setOf("com.mojang.blaze3d.platform.Window"), setOf(0)),
            MethodRenameRule("drawString", "drawTextWithShadow", guiTypes, setOf(5)),
            MethodRenameRule("drawString", "drawText", guiTypes, setOf(6)),
            MethodRenameRule("blit", "drawTexture", guiTypes),
            MethodRenameRule("blitSprite", "drawGuiTexture", guiTypes),
            MethodRenameRule("pose", "getMatrices", guiTypes, setOf(0)),
            MethodRenameRule("isKeyDown", "isKeyPressed", setOf("com.mojang.blaze3d.platform.InputConstants"), setOf(2)),
            MethodRenameRule("getTooltipLines", "getTooltip", setOf("net.minecraft.world.item.ItemStack"), setOf(3)),
            MethodRenameRule("fromNamespaceAndPath", "of", setOf("net.minecraft.resources.ResourceLocation", "net.minecraft.resources.Identifier"), setOf(2)),
            MethodRenameRule("parse", "of", setOf("net.minecraft.resources.ResourceLocation", "net.minecraft.resources.Identifier"), setOf(1)),
            MethodRenameRule("withDefaultNamespace", "ofVanilla", setOf("net.minecraft.resources.ResourceLocation", "net.minecraft.resources.Identifier"), setOf(1)),
            MethodRenameRule("renderImage", "drawItems", setOf("net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent"), setOf(4)),
            MethodRenameRule("getExhaustionLevel", "getExhaustion", setOf("net.minecraft.world.food.FoodData"), setOf(0)),
            MethodRenameRule("setSaturation", "setSaturationLevel", setOf("net.minecraft.world.food.FoodData"), setOf(1)),
            MethodRenameRule("getTexture", "getOrDefault", setOf("net.minecraft.client.renderer.texture.TextureManager"), setOf(2)),
            MethodRenameRule("getTexture", "getMissingSpriteTexture", setOf("net.minecraft.client.renderer.texture.MissingTextureAtlasSprite"), setOf(0)),
            MethodRenameRule("composite", "tuple", setOf("net.minecraft.network.codec.StreamCodec")),
            MethodRenameRule("iterateFormatted", "visitFormatted", setOf("net.minecraft.util.StringDecomposer")),
            MethodRenameRule("width", "getWidth", setOf("net.minecraft.client.gui.Font"), setOf(1)),
            MethodRenameRule("type", "getId", setOf("net.minecraft.network.protocol.common.custom.CustomPacketPayload"), setOf(0)),
            MethodRenameRule("codec", "codecOf", setOf("net.minecraft.network.protocol.common.custom.CustomPacketPayload"), setOf(2)),
            MethodRenameRule("getPlatform", "getOperatingSystem", setOf("net.minecraft.util.Util"), setOf(0)),
            MethodRenameRule("openFile", "open", setOf("net.minecraft.util.Util.OS", "net.minecraft.util.Util\$OS"), setOf(1)),
            MethodRenameRule("nullToEmpty", "of", setOf("net.minecraft.network.chat.Component"), setOf(1)),
            MethodRenameRule("onResourceManagerReload", "reload", setOf("net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener", "net.minecraft.server.packs.resources.ResourceManagerReloadListener"), setOf(1)),
            MethodRenameRule("registerKeyMapping", "registerKeyBinding", setOf("net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper"), setOf(1)),
            MethodRenameRule("getIdentifier", "getId", setOf("net.minecraft.client.resources.sounds.SoundInstance", "net.minecraft.client.resources.sounds.AbstractSoundInstance"), setOf(0)),
            MethodRenameRule("setTooltipForNextFrame", "drawTooltip", guiTypes, setOf(4)),
            MethodRenameRule("centeredText", "drawCenteredTextWithShadow", guiTypes, setOf(5)),
            MethodRenameRule("extractRenderState", "render", setOf("net.minecraft.client.gui.screens.Screen"), setOf(4)),
            MethodRenameRule("name", "getName", setOf("net.minecraft.WorldVersion", "net.minecraft.GameVersion"), setOf(0)),
        )
    }

    private val officialToYarnFields = listOf(
        FieldRenameRule("gui", "inGameHud", setOf("net.minecraft.client.Minecraft")),
        FieldRenameRule("ON_OSX", "IS_SYSTEM_MAC", setOf("net.minecraft.client.Minecraft")),
        FieldRenameRule("RULE_NATURAL_REGENERATION", "NATURAL_REGENERATION", setOf("net.minecraft.world.level.GameRules")),
        FieldRenameRule("minecraft", "client", setOf("net.minecraft.client.gui.screens.Screen")),
        FieldRenameRule("font", "textRenderer", setOf("net.minecraft.client.gui.screens.Screen")),
        FieldRenameRule("END_LEVEL_TICK", "END_WORLD_TICK", setOf("net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents")),
        FieldRenameRule("START_LEVEL_TICK", "START_WORLD_TICK", setOf("net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents")),
    )

    private val officialToYarnOverrides = listOf(
        OverrideRenameRule("type", "getId", setOf("net.minecraft.network.protocol.common.custom.CustomPacketPayload"), 0),
        OverrideRenameRule("renderImage", "drawItems", setOf("net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent"), 4),
        OverrideRenameRule("onResourceManagerReload", "reload", setOf("net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener", "net.minecraft.server.packs.resources.ResourceManagerReloadListener"), 1),
        OverrideRenameRule("getContents", "getContent", setOf("net.minecraft.network.chat.Component"), 0),
        OverrideRenameRule("getVisualOrderText", "asOrderedText", setOf("net.minecraft.network.chat.Component"), 0),
        OverrideRenameRule("extractRenderState", "render", setOf("net.minecraft.client.gui.screens.Screen"), 4),
    )

    private val mixinTargetMethodRenames = listOf(
        Triple("net.minecraft.client.gui.components.DebugScreenOverlay", "getGameInformation", "getLeftText"),
        Triple("net.minecraft.client.gui.Gui", "extractPlayerHealth", "renderStatusBars"),
        Triple("net.minecraft.client.gui.Gui", "renderPlayerHealth", "renderStatusBars"),
        Triple("net.minecraft.client.gui.Gui", "extractFood", "renderFood"),
        Triple("net.minecraft.client.gui.Gui", "extractHearts", "renderHealthBar"),
        Triple("net.minecraft.client.gui.Gui", "renderHearts", "renderHealthBar"),
        Triple("net.minecraft.server.players.PlayerList", "placeNewPlayer", "onPlayerConnect"),
        Triple("net.minecraft.world.item.ItemStack", "getTooltipLines(", "getTooltip("),
        Triple("net.minecraft.world.item.ItemStack", "getTooltipLines", "getTooltip"),
        Triple("net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent", "create(", "of("),
        Triple("net.minecraft.util.Util", "backgroundExecutor", "getMainWorkerExecutor"),
        Triple("net.minecraft.util.Util", "ioPool", "getIoWorkerExecutor"),
    )

    private val mixinAnnotationNames = setOf(
        "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable",
        "ModifyConstant", "ModifyExpressionValue", "WrapOperation", "WrapWithCondition",
        "At", "Slice", "Accessor", "Invoker",
    )

    private val alwaysUnsupported2612Prefixes = listOf(
        "net.minecraft.world.item.consume_effects.",
    )

    private val alwaysUnsupported2612Types = setOf(
        "net.minecraft.world.item.component.Consumable",
        "java.lang.StableValue",
        "java.lang.ScopedValue",
        "java.lang.IO",
    )

    private val conditionallyReversible2612Types = setOf(
        "net.minecraft.TracingExecutor",
        "net.minecraft.server.level.progress.LevelLoadListener",
    )

    override fun isApplicable(projectDir: Path): Boolean = Fabric2612To1211ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@26.1.2" &&
            context.target.platform == "fabric@1.21.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)
    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun isAlwaysUnsupported2612Type(fqn: String): Boolean {
        val clean = fqn.replace('$', '.')
        return clean in alwaysUnsupported2612Types || alwaysUnsupported2612Prefixes.any { clean.startsWith(it) }
    }

    private fun exprTextNoComments(expr: Expression): String {
        val copy = expr.clone()
        copy.removeComment()
        copy.allContainedComments.forEach { it.remove() }
        return copy.toString().trim()
    }

    private fun isDefaultWhiteTint(expr: Expression): Boolean {
        val s = exprTextNoComments(expr).replace("_", "")
        if (s == "-1" || s.equals("0xFFFFFFFF", ignoreCase = true)) return true
        if (s == "CommonColors.WHITE" || s == "net.minecraft.util.CommonColors.WHITE") return true
        // ARGB.white(1.0F) / ARGB.white(1f) / ARGB.white(1) is provably constant 0xFFFFFFFF
        if (expr is MethodCallExpr && expr.nameAsString == "white" && expr.arguments.size == 1) {
            val sc = expr.scope.map { exprTextNoComments(it) }.orElse("")
            if (sc == "ARGB" || sc == "net.minecraft.util.ARGB") {
                val arg = exprTextNoComments(expr.getArgument(0)).lowercase()
                if (arg in setOf("1", "1f", "1.0f", "1.0", "1d", "1.0d")) return true
            }
        }
        return false
    }

    private fun execute(projectDir: Path, write: Boolean): PassResult =
        sdk.runStage(this, projectDir, write, last = false) { root ->
            val info = Fabric2612To1211ProjectLayout.inspect(root, sdk::readText)
            val changes = mutableListOf<Change>()
            val execution = RuleExecution()
            val refusedFiles = mutableSetOf<Path>()
            val pending = linkedMapOf<Path, String>()

            val parserCfg = ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            val sourceSolver = sdk.createSourceSolver(info)
            if (sourceSolver != null) parserCfg.setSymbolResolver(JavaSymbolSolver(sourceSolver))
            val parser = JavaParser(parserCfg)

            val parsed = linkedMapOf<Path, CompilationUnit>()
            for (file in info.allJavaFiles) {
                val result = parser.parse(sdk.readText(file))
            if (!result.isSuccessful || result.result.isEmpty) {
                val msg = result.problems.joinToString("; ") { it.message }
                refusedFiles.add(file)
                execution.match("fabric.b2612.refuse-unsupported-2612-feature", file, 1).refuse(
                    "[NON_LOSSLESS_FEATURE] Failed to parse Java 21 AST (Java 22-25 syntax such as unnamed variable '_' is unsupported on Java 21): $msg"
                )
                continue
            }
            parsed[file] = result.result.get()
        }

        val table = sdk.mappingTable
        val allTypes = Fabric2612To1211AstResolver.collectProjectTypes(parsed)
        val mergedHierarchy = buildMap<String, Set<String>> {
            putAll(table.sourceHierarchy)
            for ((k, v) in Fabric2612To1211AstResolver.OFFICIAL_HIERARCHY) {
                put(k, (this[k].orEmpty() + v))
            }
        }
        val mergedMethodRets = table.sourceMethodReturnTypes + Fabric2612To1211AstResolver.OFFICIAL_METHOD_RETURNS
        val mergedFieldTypes = table.sourceFieldTypes + Fabric2612To1211AstResolver.OFFICIAL_FIELD_TYPES

        val rawMap = if (table.mojToYarnClass.isNotEmpty()) table.mojToYarnClass + curatedOfficialToYarn else curatedOfficialToYarn
        val fullOfficialToYarn = buildMap<String, String> {
            for ((k, v) in rawMap) put(k.replace('$', '.'), v.replace('$', '.'))
        }
        val official2612To1211 = linkedMapOf(
            "net.minecraft.resources.Identifier" to "net.minecraft.resources.ResourceLocation",
            "net.minecraft.client.gui.GuiGraphicsExtractor" to "net.minecraft.client.gui.GuiGraphics",
            "org.joml.Matrix3x2fStack" to "com.mojang.blaze3d.vertex.PoseStack",
            "net.minecraft.world.level.gamerules.GameRules" to "net.minecraft.world.level.GameRules",
            "net.fabricmc.fabric.api.client.rendering.v1.SpriteSourceRegistry" to "net.fabricmc.fabric.api.client.rendering.v1.AtlasSourceTypeRegistry",
        )
        val knownTypes = buildSet {
            addAll(fullOfficialToYarn.keys)
            addAll(fullOfficialToYarn.values)
            addAll(official2612To1211.keys)
            addAll(official2612To1211.values)
            addAll(alwaysUnsupported2612Types)
            addAll(conditionallyReversible2612Types)
            addAll(table.sourceMinecraftClasses)
            add("net.minecraft.client.KeyMapping.Category")
            add("net.minecraft.client.renderer.RenderPipelines")
            add("net.minecraft.world.item.component.TooltipDisplay")
            add("net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry")
            add("net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents")
            add("net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents")
            add("net.fabricmc.fabric.api.event.player.UseEntityCallback")
            add("net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback")
            add("net.minecraft.network.chat.HoverEvent.ShowText")
            add("net.minecraft.network.chat.ClickEvent.OpenUrl")
            add("net.minecraft.network.chat.ClickEvent.RunCommand")
            add("net.minecraft.network.chat.ClickEvent.SuggestCommand")
            add("net.minecraft.network.chat.ClickEvent.CopyToClipboard")
            add("net.minecraft.network.chat.ClickEvent.ChangePage")
            add("me.shedaniel.autoconfig.AutoConfig")
            add("me.shedaniel.autoconfig.AutoConfigClient")
            addAll(mergedHierarchy.keys)
            addAll(mergedMethodRets.keys.map { it.first })
            addAll(mergedFieldTypes.keys.map { it.first })
        }

        val extraDescMap = linkedMapOf<String, String>()
        extraDescMap["net.minecraft.resources.Identifier"] = "net.minecraft.util.Identifier"
        extraDescMap["net.minecraft.client.gui.GuiGraphicsExtractor"] = "net.minecraft.client.gui.DrawContext"
        extraDescMap["org.joml.Matrix3x2fStack"] = "net.minecraft.client.util.math.MatrixStack"
        for ((o, y) in curatedOfficialToYarn) {
            extraDescMap[o.replace('$', '.')] = y.replace('$', '.')
        }

        for ((file, cu) in parsed) {
            val r = Fabric2612To1211AstResolver(
                cu = cu,
                allTypes = allTypes,
                knownMethodReturnTypes = mergedMethodRets,
                knownFieldTypes = mergedFieldTypes,
                hierarchyParents = mergedHierarchy,
                symbolSolverActive = sourceSolver != null,
                knownTypeFqns = knownTypes,
                typeSolver = sourceSolver,
                functionalSamParams = table.functionalSamParams,
                fabricEventCallbackTypes = table.fabricEventCallbackTypes,
            )
            val projectHierarchy = r.buildProjectHierarchy()
            val hitRules = linkedSetOf<String>()

            fun refuse(ruleId: String, line: Int, reason: String) {
                refusedFiles.add(file)
                execution.match(ruleId, file, line).refuse(reason)
            }

            // === PHASE A0: Reversible @Mixin(Util.class) TracingExecutor & @Mixin(IntegratedServer.class) <init> ===
            val reversedTracingNodes = mutableSetOf<Node>()
            val reversedLevelLoadNodes = mutableSetOf<Node>()
            var reversedTracingInCu = false
            var reversedLevelLoadInCu = false

            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val mixinTargets = r.resolveMixinTargets(td)
                if ("net.minecraft.util.Util" in mixinTargets) {
                    val tracingFields = mapOf(
                        "BACKGROUND_EXECUTOR" to "MAIN_WORKER_EXECUTOR",
                        "IO_POOL" to "IO_WORKER_EXECUTOR",
                    )
                    // Fail closed if the mixin invokes any TracingExecutor-specific methods (.service(), .forName(), etc.)
                    val hasTracingSpecificCalls = td.findAll(MethodCallExpr::class.java).any { mc ->
                        mc.nameAsString in setOf("service", "forName", "named") &&
                            mc.scope.map { sc ->
                                val scFqn = r.resolveExprType(sc)?.replace('$', '.')
                                scFqn == "net.minecraft.TracingExecutor" || (sc is NameExpr && sc.nameAsString in tracingFields)
                            }.orElse(false)
                    }
                    val shadowedRenamedFields = mutableMapOf<String, String>()
                    var utilMutated = false
                    if (!hasTracingSpecificCalls) {
                    for (fd in td.members.filterIsInstance<FieldDeclaration>()) {
                        if (fd.annotations.none { it.nameAsString.substringAfterLast('.') == "Shadow" }) continue
                        for (v in fd.variables) {
                            val yarnField = tracingFields[v.nameAsString] ?: continue
                            val tFqn = r.resolveTypeFqn(v.type)?.replace('$', '.')
                            if (tFqn == "net.minecraft.TracingExecutor") {
                                reversedTracingNodes.add(v.type)
                                v.setType(ClassOrInterfaceType(null, "ExecutorService"))
                                ensureImport(cu, "java.util.concurrent.ExecutorService")
                                shadowedRenamedFields[v.nameAsString] = yarnField
                                v.setName(yarnField)
                                utilMutated = true
                            }
                        }
                    }
                    // Unwrap BACKGROUND_EXECUTOR / IO_POOL = new TracingExecutor(<rhs>)
                    for (ae in td.findAll(AssignExpr::class.java).toList()) {
                        val targetName = (ae.target as? NameExpr)?.nameAsString ?: continue
                        val mappedTarget = shadowedRenamedFields[targetName] ?: continue
                        val rhs = ae.value
                        if (rhs is ObjectCreationExpr &&
                            r.resolveTypeFqn(rhs.type)?.replace('$', '.') == "net.minecraft.TracingExecutor" &&
                            rhs.arguments.size == 1
                        ) {
                            reversedTracingNodes.add(rhs.type)
                            ae.setTarget(NameExpr(mappedTarget))
                            ae.setValue(rhs.getArgument(0).clone())
                            utilMutated = true
                        }
                    }
                    // Rename remaining bare NameExpr references to renamed shadow fields inside mixin
                    if (shadowedRenamedFields.isNotEmpty()) {
                        for (ne in td.findAll(NameExpr::class.java)) {
                            val mapped = shadowedRenamedFields[ne.nameAsString] ?: continue
                            ne.setName(mapped)
                            utilMutated = true
                        }
                    }
                    // Rewrite @Shadow onThreadException -> uncaughtExceptionHandler
                    var renamedOnThreadEx = false
                    for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                        if (md.annotations.any { it.nameAsString.substringAfterLast('.') == "Shadow" } && md.nameAsString == "onThreadException") {
                            md.setName("uncaughtExceptionHandler")
                            renamedOnThreadEx = true
                            utilMutated = true
                        }
                    }
                    if (renamedOnThreadEx) {
                        for (mc in td.findAll(MethodCallExpr::class.java)) {
                            if (mc.scope.isEmpty && mc.nameAsString == "onThreadException") {
                                mc.setName("uncaughtExceptionHandler")
                                utilMutated = true
                            }
                        }
                        for (mr in td.findAll(MethodReferenceExpr::class.java)) {
                            if (mr.identifier == "onThreadException") {
                                mr.setIdentifier("uncaughtExceptionHandler")
                                utilMutated = true
                            }
                        }
                    }
                    // Rewrite @Inject(method = "backgroundExecutor"|"ioPool") CallbackInfoReturnable<TracingExecutor> -> ExecutorService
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
                                if (args.size == 1 && r.resolveTypeFqn(args[0])?.replace('$', '.') == "net.minecraft.TracingExecutor") {
                                    reversedTracingNodes.add(args[0])
                                    args[0] = ClassOrInterfaceType(null, "ExecutorService")
                                    ensureImport(cu, "java.util.concurrent.ExecutorService")
                                    utilMutated = true
                                }
                            }
                        }
                    }
                    if (utilMutated) {
                        reversedTracingInCu = true
                        hitRules.add("fabric.b2612.util-tracing-executor")
                    }
                    }
                }

                if ("net.minecraft.client.server.IntegratedServer" in mixinTargets) {
                    for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                        val isCtorInject = md.annotations.any { ann ->
                            ann.nameAsString.substringAfterLast('.') == "Inject" &&
                                ann.findAll(StringLiteralExpr::class.java).any { it.value == "<init>" }
                        }
                        if (!isCtorInject) continue
                        val params = md.parameters
                        if (params.size == 9 && params[8].typeAsString.substringAfterLast('.') == "CallbackInfo") {
                            val p4 = r.resolveTypeFqn(params[4].type)?.replace('$', '.')
                            val p5 = r.resolveTypeFqn(params[5].type)?.replace('$', '.')
                            val p6 = r.resolveTypeFqn(params[6].type)?.replace('$', '.')
                            val p7 = r.resolveTypeFqn(params[7].type)?.replace('$', '.')
                            if (p4 == "net.minecraft.server.WorldStem" &&
                                p5 == "java.util.Optional" &&
                                p6 == "net.minecraft.server.Services" &&
                                p7 == "net.minecraft.server.level.progress.LevelLoadListener"
                            ) {
                                val grName = params[5].nameAsString
                                val llName = params[7].nameAsString
                                val bodyNames = md.body.map { b -> b.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() }.orElse(emptySet())
                                if (grName in bodyNames || llName in bodyNames) {
                                    refuse(
                                        "fabric.b2612.refuse-unsupported-2612-feature",
                                        md.begin.map { it.line }.orElse(1),
                                        "[NON_LOSSLESS_FEATURE] @Mixin(IntegratedServer) <init> body references 26.1.2-only Optional<GameRules> ('$grName') or LevelLoadListener ('$llName'); no lossless Fabric 1.21.1 equivalent.",
                                    )
                                } else {
                                    reversedLevelLoadNodes.add(params[7].type)
                                    params[7].setType(ClassOrInterfaceType(null, "WorldGenerationProgressListenerFactory"))
                                    params.removeAt(5)
                                    ensureImport(cu, "net.minecraft.server.WorldGenerationProgressListenerFactory")
                                    reversedLevelLoadInCu = true
                                    hitRules.add("fabric.b2612.integrated-server-init")
                                }
                            }
                        }
                    }
                }
            }

            // === PHASE A: Explicit refusals for unsupported 26.1.2-only & Java 25-only features ===
            for (imp in cu.imports) {
                val fqn = imp.nameAsString
                val line = imp.begin.map { it.line }.orElse(1)
                if (isAlwaysUnsupported2612Type(fqn) || (imp.isAsterisk && fqn == "net.minecraft.world.item.consume_effects")) {
                    refuse(
                        "fabric.b2612.refuse-unsupported-2612-feature",
                        line,
                        "[NON_LOSSLESS_FEATURE] 26.1.2/Java 25 API '$fqn' has no provable lossless equivalent on Fabric 1.21.1 (Java 21).",
                    )
                }
            }
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                if (t in reversedTracingNodes || t in reversedLevelLoadNodes) continue
                val fqn = r.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                if (isAlwaysUnsupported2612Type(fqn) || fqn in conditionallyReversible2612Types) {
                    val line = t.begin.map { it.line }.orElse(1)
                    refuse(
                        "fabric.b2612.refuse-unsupported-2612-feature",
                        line,
                        "[NON_LOSSLESS_FEATURE] 26.1.2/Java 25 type '$fqn' has no provable lossless equivalent on Fabric 1.21.1 (Java 21).",
                    )
                }
            }
            // Refuse bare TracingExecutor / LevelLoadListener imports when NOT reversed above
            for (imp in cu.imports) {
                if (imp.isStatic || imp.isAsterisk) continue
                val fqn = imp.nameAsString
                if (fqn == "net.minecraft.TracingExecutor" && !reversedTracingInCu) {
                    refuse(
                        "fabric.b2612.refuse-unsupported-2612-feature",
                        imp.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] 26.1.2 API 'net.minecraft.TracingExecutor' has no provable lossless equivalent on Fabric 1.21.1 outside reversible @Mixin(Util) executor wrapping.",
                    )
                } else if (fqn == "net.minecraft.server.level.progress.LevelLoadListener" && !reversedLevelLoadInCu) {
                    refuse(
                        "fabric.b2612.refuse-unsupported-2612-feature",
                        imp.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] 26.1.2 API 'net.minecraft.server.level.progress.LevelLoadListener' has no provable lossless equivalent on Fabric 1.21.1 outside unused @Mixin(IntegratedServer) <init> parameter.",
                    )
                }
            }

            // Reversible TooltipDisplay check: ONLY `stack.getOrDefault(DataComponents.TOOLTIP_DISPLAY, TooltipDisplay.DEFAULT).hideTooltip()`
            val reversibleTooltipCalls = mutableSetOf<MethodCallExpr>()
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "hideTooltip" || mc.arguments.isNotEmpty()) continue
                val inner = mc.scope.orElse(null) as? MethodCallExpr ?: continue
                if (inner.nameAsString != "getOrDefault" || inner.arguments.size != 2) continue
                val stackExpr = inner.scope.orElse(null) ?: continue
                val stackType = r.resolveExprType(stackExpr) ?: continue
                if (!r.isSubtypeOrEqual(stackType, setOf("net.minecraft.world.item.ItemStack", "net.minecraft.core.component.DataComponentHolder"))) continue
                val arg0 = exprTextNoComments(inner.getArgument(0))
                val arg1 = exprTextNoComments(inner.getArgument(1))
                val isTooltipDisplayKey = arg0 == "DataComponents.TOOLTIP_DISPLAY" || arg0 == "net.minecraft.core.component.DataComponents.TOOLTIP_DISPLAY"
                val isDefaultVal = arg1 == "TooltipDisplay.DEFAULT" || arg1 == "net.minecraft.world.item.component.TooltipDisplay.DEFAULT"
                if (isTooltipDisplayKey && isDefaultVal) {
                    reversibleTooltipCalls.add(mc)
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                val scopeFqn = r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                if (scopeFqn != "net.minecraft.world.item.component.TooltipDisplay") continue
                val parentMc = fa.parentNode.orElse(null) as? MethodCallExpr
                val outerMc = parentMc?.parentNode?.orElse(null) as? MethodCallExpr
                if (outerMc != null && outerMc in reversibleTooltipCalls) continue
                refuse(
                    "fabric.b2612.refuse-unsupported-2612-feature",
                    fa.begin.map { it.line }.orElse(1),
                    "[NON_LOSSLESS_FEATURE] Non-reversible TooltipDisplay.${fa.nameAsString} usage has no lossless Fabric 1.21.1 equivalent.",
                )
            }
            for (mc in reversibleTooltipCalls) {
                val inner = mc.scope.get() as MethodCallExpr
                val stackExpr = inner.scope.get().clone()
                val arg0Str = exprTextNoComments(inner.getArgument(0))
                val dcRef = if (arg0Str.startsWith("net.minecraft.")) "net.minecraft.component.DataComponentTypes" else "DataComponentTypes"
                mc.replace(MethodCallExpr(stackExpr, "contains", NodeList<Expression>(FieldAccessExpr(r.buildQualifiedExpr(dcRef), "HIDE_TOOLTIP"))))
                hitRules.add("fabric.b2612.tooltip-display-hide-tooltip")
            }

            // Refuse non-GUI_TEXTURED RenderPipelines references or blit calls with non-default tint args
            val safePipelineArgs = mutableSetOf<Expression>()
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scopeFqn = mc.scope.map { r.resolveExprType(it) }.orElse(null) ?: continue
                if (!r.isSubtypeOrEqual(scopeFqn, guiTypes)) continue
                when (mc.nameAsString) {
                    "blit" -> {
                        val args = mc.arguments
                        if (args.isNotEmpty() && isGuiTexturedPipelineArg(args[0], r)) {
                            if (args.size == 10) {
                                safePipelineArgs.add(args[0])
                                mc.setArguments(NodeList<Expression>(
                                    args[1].clone(), args[2].clone(), args[3].clone(),
                                    IntegerLiteralExpr("0"),
                                    args[4].clone(), args[5].clone(),
                                    args[6].clone(), args[7].clone(), args[8].clone(), args[9].clone(),
                                ))
                                hitRules.add("fabric.b2612.gui-graphics-extractor-to-draw-context")
                            } else if (args.size == 11) {
                                if (isDefaultWhiteTint(args[10])) {
                                    safePipelineArgs.add(args[0])
                                    mc.setArguments(NodeList<Expression>(
                                        args[1].clone(), args[2].clone(), args[3].clone(),
                                        IntegerLiteralExpr("0"),
                                        args[4].clone(), args[5].clone(),
                                        args[6].clone(), args[7].clone(), args[8].clone(), args[9].clone(),
                                    ))
                                    hitRules.add("fabric.b2612.gui-graphics-extractor-to-draw-context")
                                } else {
                                    refuse(
                                        "fabric.b2612.refuse-unsupported-2612-feature",
                                        mc.begin.map { it.line }.orElse(1),
                                        "[NON_LOSSLESS_FEATURE] GuiGraphicsExtractor.blit with non-default tint argument '${exprTextNoComments(args[10])}' cannot be losslessly reversed to 1.21.1 DrawContext.drawTexture without altering render state.",
                                    )
                                }
                            }
                        }
                    }
                    "blitSprite" -> {
                        val args = mc.arguments
                        if (args.isNotEmpty() && isGuiTexturedPipelineArg(args[0], r)) {
                            if (args.size == 6) {
                                safePipelineArgs.add(args[0])
                                mc.setArguments(NodeList<Expression>(
                                    args[1].clone(), args[2].clone(), args[3].clone(), args[4].clone(), args[5].clone(),
                                ))
                                hitRules.add("fabric.b2612.gui-graphics-extractor-to-draw-context")
                            } else if (args.size == 7 && isDefaultWhiteTint(args[6])) {
                                safePipelineArgs.add(args[0])
                                mc.setArguments(NodeList<Expression>(
                                    args[1].clone(), args[2].clone(), args[3].clone(), args[4].clone(), args[5].clone(),
                                ))
                                hitRules.add("fabric.b2612.gui-graphics-extractor-to-draw-context")
                            } else if (args.size == 7) {
                                refuse(
                                    "fabric.b2612.refuse-unsupported-2612-feature",
                                    mc.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] GuiGraphicsExtractor.blitSprite with non-default tint argument '${exprTextNoComments(args[6])}' cannot be losslessly reversed to 1.21.1.",
                                )
                            }
                        }
                    }
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                if (fa in safePipelineArgs) continue
                val scopeFqn = r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                if (scopeFqn == "net.minecraft.client.renderer.RenderPipelines") {
                    refuse(
                        "fabric.b2612.refuse-unsupported-2612-feature",
                        fa.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] RenderPipelines.${fa.nameAsString} has no lossless Fabric 1.21.1 equivalent outside standard GUI_TEXTURED blit.",
                    )
                }
            }
            if (cu.findAll(MethodCallExpr::class.java).none { it.nameAsString == "blit" || it.nameAsString == "blitSprite" }) {
                if (cu.imports.any { !it.isStatic && it.nameAsString == "net.minecraft.client.renderer.RenderPipelines" }) {
                    refuse(
                        "fabric.b2612.refuse-unsupported-2612-feature",
                        1,
                        "[NON_LOSSLESS_FEATURE] RenderPipelines import is used outside a reversible blit/blitSprite call.",
                    )
                }
            }

            // === PHASE B: Reversible 26.1.2 -> 1.21.1 semantic method rewrites ===
            // 1. Matrix3x2fStack -> PoseStack / MatrixStack
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scopeFqn = mc.scope.map { r.resolveExprType(it) }.orElse(null) ?: continue
                if (!r.isSubtypeOrEqual(scopeFqn, matrixTypes)) continue
                when (mc.nameAsString) {
                    "pushMatrix" -> if (mc.arguments.isEmpty()) {
                        mc.setName("push")
                        hitRules.add("fabric.b2612.matrix3x2f-to-matrix-stack")
                    }
                    "popMatrix" -> if (mc.arguments.isEmpty()) {
                        mc.setName("pop")
                        hitRules.add("fabric.b2612.matrix3x2f-to-matrix-stack")
                    }
                    "translate" -> if (mc.arguments.size == 2) {
                        mc.addArgument(DoubleLiteralExpr("0.0"))
                        hitRules.add("fabric.b2612.matrix3x2f-to-matrix-stack")
                    }
                    "scale" -> if (mc.arguments.size == 2) {
                        mc.addArgument(DoubleLiteralExpr("1.0F"))
                        hitRules.add("fabric.b2612.matrix3x2f-to-matrix-stack")
                    }
                }
            }

            // 2. GuiGraphicsExtractor.text -> drawTextWithShadow (5 args) / drawText (6 args with boolean shadow)
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scopeFqn = mc.scope.map { r.resolveExprType(it) }.orElse(null) ?: continue
                if (!r.isSubtypeOrEqual(scopeFqn, guiTypes)) continue
                if (mc.nameAsString == "text") {
                    if (mc.arguments.size == 6) {
                        mc.setName("drawText")
                    } else {
                        mc.setName("drawTextWithShadow")
                    }
                    hitRules.add("fabric.b2612.gui-graphics-extractor-to-draw-context")
                }
            }

            // 3. PayloadTypeRegistry.clientboundPlay()/serverboundPlay() -> playS2C()/playC2S()
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scopeFqn = mc.scope.map { r.resolveExprType(it) }.orElse(null) ?: continue
                if (scopeFqn == "net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry" && mc.arguments.isEmpty()) {
                    when (mc.nameAsString) {
                        "clientboundPlay" -> {
                            mc.setName("playS2C")
                            hitRules.add("fabric.b2612.payload-type-registry")
                        }
                        "serverboundPlay" -> {
                            mc.setName("playC2S")
                            hitRules.add("fabric.b2612.payload-type-registry")
                        }
                    }
                }
            }

            // 4. GameRules.NATURAL_HEALTH_REGENERATION -> GameRules.NATURAL_REGENERATION without removing the ServerLevel guard
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                val scopeFqn = r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.')
                if (fa.nameAsString == "NATURAL_HEALTH_REGENERATION" &&
                    (scopeFqn == "net.minecraft.world.level.gamerules.GameRules" || scopeFqn == "net.minecraft.world.level.GameRules")
                ) {
                    fa.setName("NATURAL_REGENERATION")
                    hitRules.add("fabric.b2612.game-rules")
                }
            }
            for (ce in cu.findAll(ConditionalExpr::class.java).toList()) {
                val cond = ce.condition as? InstanceOfExpr ?: continue
                val condType = r.resolveTypeFqn(cond.type)?.replace('$', '.') ?: continue
                if (condType != "net.minecraft.server.level.ServerLevel") continue
                val thenCall = ce.thenExpr as? MethodCallExpr ?: continue
                if (thenCall.nameAsString != "get" || thenCall.arguments.size != 1) continue
                val grCall = thenCall.scope.orElse(null) as? MethodCallExpr ?: continue
                if (grCall.nameAsString != "getGameRules" || grCall.arguments.isNotEmpty()) continue
                val receiver = grCall.scope.orElse(null) as? NameExpr
                val binding = cond.pattern.orElse(null) as? com.github.javaparser.ast.expr.TypePatternExpr
                val key = thenCall.getArgument(0) as? FieldAccessExpr
                if (binding == null || receiver?.nameAsString != binding.nameAsString ||
                    key == null || key.nameAsString !in setOf("NATURAL_REGENERATION", "NATURAL_HEALTH_REGENERATION") ||
                    r.resolveStaticTypeExpr(key.scope) !in setOf(
                        "net.minecraft.world.level.gamerules.GameRules", "net.minecraft.world.level.GameRules")
                ) {
                    refuse("fabric.b2612.game-rules", ce.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] Cannot prove guarded ServerLevel receiver and boolean game-rule key.")
                    continue
                }
                // Only rename the terminal call. The condition, binding, receiver, key and fallback stay in place.
                thenCall.setName("getBoolean")
                hitRules.add("fabric.b2612.game-rules")
            }

            // 5. AutoConfigClient.getConfigScreen/getGuiRegistry -> AutoConfig.*
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if ((mc.nameAsString == "getConfigScreen" || mc.nameAsString == "getGuiRegistry") &&
                    mc.scope.map { r.resolveStaticTypeExpr(it)?.replace('$', '.') == "me.shedaniel.autoconfig.AutoConfigClient" }.orElse(false)
                ) {
                    val wasQualified = mc.scope.map { it is FieldAccessExpr }.orElse(false)
                    if (wasQualified || !r.isSimpleNameSafeAt(mc, "AutoConfig", "me.shedaniel.autoconfig.AutoConfig", willImportTarget = true, allowVarCollision = false)) {
                        mc.setScope(r.buildQualifiedExpr("me.shedaniel.autoconfig.AutoConfig"))
                    } else {
                        mc.setScope(NameExpr("AutoConfig"))
                        ensureImport(cu, "me.shedaniel.autoconfig.AutoConfig")
                    }
                    hitRules.add("fabric.b2612.cloth-autoconfig")
                }
            }

            // 6. Reversible MC 26.1.2 KeyMapping.Category -> 1.21.1 String key category
            val keyCatFqns = setOf("net.minecraft.client.KeyMapping.Category")
            val builtinKeyCategories = mapOf(
                "MOVEMENT" to "MOVEMENT_CATEGORY",
                "MISC" to "MISC_CATEGORY",
                "MULTIPLAYER" to "MULTIPLAYER_CATEGORY",
                "GAMEPLAY" to "GAMEPLAY_CATEGORY",
                "INVENTORY" to "INVENTORY_CATEGORY",
                "CREATIVE" to "CREATIVE_CATEGORY",
                "SPECTATOR" to "SPECTATOR_CATEGORY",
            )
            var rewroteKeyCat = false
            var failedKeyCat = false
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "register" || mc.arguments.size != 1) continue
                val sc = mc.scope.orElse(null) ?: continue
                if (r.resolveStaticTypeExpr(sc)?.replace('$', '.') !in keyCatFqns) continue
                val arg = mc.getArgument(0)
                val catKey = extractConstantIdentifierKey(arg, r)
                if (catKey != null) {
                    mc.replace(StringLiteralExpr("key.category.$catKey"))
                    rewroteKeyCat = true
                    hitRules.add("fabric.b2612.official-to-yarn-member")
                } else {
                    failedKeyCat = true
                    refuse(
                        "fabric.b2612.refuse-unsupported-2612-feature",
                        mc.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] Non-constant KeyMapping.Category.register(${exprTextNoComments(arg)}) cannot be losslessly converted to a 1.21.1 String category.",
                    )
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') !in keyCatFqns) continue
                val mappedField = builtinKeyCategories[fa.nameAsString]
                if (mappedField != null) {
                    val kbScope = if (fa.scope is FieldAccessExpr && (fa.scope as FieldAccessExpr).scope is FieldAccessExpr) {
                        r.buildQualifiedExpr("net.minecraft.client.option.KeyBinding")
                    } else {
                        NameExpr("KeyBinding")
                    }
                    fa.replace(FieldAccessExpr(kbScope, mappedField))
                    rewroteKeyCat = true
                    hitRules.add("fabric.b2612.official-to-yarn-member")
                } else {
                    failedKeyCat = true
                    refuse(
                        "fabric.b2612.refuse-unsupported-2612-feature",
                        fa.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] Unsupported KeyMapping.Category.${fa.nameAsString} has no 1.21.1 KeyBinding category constant.",
                    )
                }
            }
            if (rewroteKeyCat && !failedKeyCat) {
                for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                    if (r.resolveTypeFqn(t)?.replace('$', '.') in keyCatFqns) {
                        t.replace(ClassOrInterfaceType(null, "String"))
                    }
                }
            } else {
                for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                    if (r.resolveTypeFqn(t)?.replace('$', '.') in keyCatFqns) {
                        refuse(
                            "fabric.b2612.refuse-unsupported-2612-feature",
                            t.begin.map { it.line }.orElse(1),
                            "[MISSING_TARGET_SDK] 26.1.2 type 'net.minecraft.client.KeyMapping.Category' does not exist in Fabric 1.21.1.",
                        )
                    }
                }
            }

            // 7. Reversible MC 26.1.2 Commands.hasPermission(Commands.LEVEL_*) -> source -> source.hasPermissionLevel(n)
            val commandPermissionLevels = mapOf(
                "LEVEL_ALL" to 0,
                "LEVEL_MODERATORS" to 1,
                "LEVEL_GAMEMASTERS" to 2,
                "LEVEL_ADMINS" to 3,
                "LEVEL_OWNERS" to 4,
            )
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "hasPermission" || mc.arguments.size != 1) continue
                val scopeFqn = mc.scope.map { r.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
                if (scopeFqn != "net.minecraft.commands.Commands") continue
                val arg0 = mc.getArgument(0)
                val levelConst = when (arg0) {
                    is FieldAccessExpr -> if (r.resolveStaticTypeExpr(arg0.scope)?.replace('$', '.') == "net.minecraft.commands.Commands") arg0.nameAsString else null
                    is NameExpr -> arg0.nameAsString
                    else -> null
                }
                val levelInt = levelConst?.let { commandPermissionLevels[it] }
                if (levelInt != null) {
                    val lambda = LambdaExpr(
                        NodeList(com.github.javaparser.ast.body.Parameter(UnknownType(), "source")),
                        ExpressionStmt(
                            MethodCallExpr(
                                NameExpr("source"),
                                "hasPermissionLevel",
                                NodeList<Expression>(IntegerLiteralExpr(levelInt.toString())),
                            )
                        ),
                        false,
                    )
                    mc.replace(lambda)
                    hitRules.add("fabric.b2612.official-to-yarn-member")
                } else {
                    refuse(
                        "fabric.b2612.refuse-unsupported-2612-feature",
                        mc.begin.map { it.line }.orElse(1),
                        "[NON_LOSSLESS_FEATURE] Commands.hasPermission(${exprTextNoComments(arg0)}) cannot be losslessly converted to a 1.21.1 numeric permission level.",
                    )
                }
            }

            // 8. Reversible MC 26.1.2 sealed HoverEvent.* / ClickEvent.* constructors -> 1.21.1 HoverEvent/ClickEvent(Action.*, value)
            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                if (oce.arguments.size != 1) continue
                val tFqn = r.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                when (tFqn) {
                    "net.minecraft.network.chat.HoverEvent.ShowText" -> {
                        val actionExpr = FieldAccessExpr(FieldAccessExpr(NameExpr("HoverEvent"), "Action"), "SHOW_TEXT")
                        val rep = ObjectCreationExpr(null, ClassOrInterfaceType(null, "HoverEvent"), NodeList<Expression>(actionExpr, oce.getArgument(0).clone()))
                        oce.replace(rep)
                        ensureImport(cu, "net.minecraft.network.chat.HoverEvent")
                        hitRules.add("fabric.b2612.official-to-yarn-member")
                    }
                    "net.minecraft.network.chat.ClickEvent.OpenUrl" -> {
                        val actionExpr = FieldAccessExpr(FieldAccessExpr(NameExpr("ClickEvent"), "Action"), "OPEN_URL")
                        val strVal = MethodCallExpr(EnclosedExpr(oce.getArgument(0).clone()), "toString")
                        val rep = ObjectCreationExpr(null, ClassOrInterfaceType(null, "ClickEvent"), NodeList<Expression>(actionExpr, strVal))
                        oce.replace(rep)
                        ensureImport(cu, "net.minecraft.network.chat.ClickEvent")
                        hitRules.add("fabric.b2612.official-to-yarn-member")
                    }
                    "net.minecraft.network.chat.ClickEvent.RunCommand" -> {
                        val actionExpr = FieldAccessExpr(FieldAccessExpr(NameExpr("ClickEvent"), "Action"), "RUN_COMMAND")
                        val rep = ObjectCreationExpr(null, ClassOrInterfaceType(null, "ClickEvent"), NodeList<Expression>(actionExpr, oce.getArgument(0).clone()))
                        oce.replace(rep)
                        ensureImport(cu, "net.minecraft.network.chat.ClickEvent")
                        hitRules.add("fabric.b2612.official-to-yarn-member")
                    }
                    "net.minecraft.network.chat.ClickEvent.SuggestCommand" -> {
                        val actionExpr = FieldAccessExpr(FieldAccessExpr(NameExpr("ClickEvent"), "Action"), "SUGGEST_COMMAND")
                        val rep = ObjectCreationExpr(null, ClassOrInterfaceType(null, "ClickEvent"), NodeList<Expression>(actionExpr, oce.getArgument(0).clone()))
                        oce.replace(rep)
                        ensureImport(cu, "net.minecraft.network.chat.ClickEvent")
                        hitRules.add("fabric.b2612.official-to-yarn-member")
                    }
                    "net.minecraft.network.chat.ClickEvent.CopyToClipboard" -> {
                        val actionExpr = FieldAccessExpr(FieldAccessExpr(NameExpr("ClickEvent"), "Action"), "COPY_TO_CLIPBOARD")
                        val rep = ObjectCreationExpr(null, ClassOrInterfaceType(null, "ClickEvent"), NodeList<Expression>(actionExpr, oce.getArgument(0).clone()))
                        oce.replace(rep)
                        ensureImport(cu, "net.minecraft.network.chat.ClickEvent")
                        hitRules.add("fabric.b2612.official-to-yarn-member")
                    }
                    "net.minecraft.network.chat.ClickEvent.ChangePage" -> {
                        val actionExpr = FieldAccessExpr(FieldAccessExpr(NameExpr("ClickEvent"), "Action"), "CHANGE_PAGE")
                        val strVal = MethodCallExpr(NameExpr("String"), "valueOf", NodeList<Expression>(oce.getArgument(0).clone()))
                        val rep = ObjectCreationExpr(null, ClassOrInterfaceType(null, "ClickEvent"), NodeList<Expression>(actionExpr, strVal))
                        oce.replace(rep)
                        ensureImport(cu, "net.minecraft.network.chat.ClickEvent")
                        hitRules.add("fabric.b2612.official-to-yarn-member")
                    }
                }
            }

            // === PHASE C: Official 1.21.1 -> Yarn 1.21.1 member/field/override/mixin rewrites (Curated + Full SDK Join) ===
            // Collect all renames against the unmutated Official AST first so `var` initializers
            // (e.g. `var repo = server.getPackRepository(); repo.getSelectedPacks();`) never observe
            // half-renamed Yarn method/field names during type resolution.
            val pendingMethodRenames = mutableListOf<Pair<MethodCallExpr, String>>()
            val pendingFieldRenames = mutableListOf<Pair<FieldAccessExpr, String>>()
            val pendingBareFieldRenames = mutableListOf<Pair<NameExpr, String>>()
            val pendingOverrideRenames = mutableListOf<Pair<MethodDeclaration, String>>()

            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scopeOpt = mc.scope
                val ownerFqn = if (scopeOpt.isPresent) {
                    r.resolveExprType(scopeOpt.get())
                } else {
                    val td = mc.findAncestor(TypeDeclaration::class.java).orElse(null)
                    if (td != null) r.resolveMixinTargets(td).firstOrNull() ?: r.resolveTypeName(td.nameAsString, mc) else null
                } ?: continue

                var handled = false
                for (rule in officialToYarnMethods) {
                    if (mc.nameAsString != rule.officialName) continue
                    if (rule.arities.isNotEmpty() && mc.arguments.size !in rule.arities) continue
                    if (rule.requiredArgPrefix != null) {
                        val firstArg = mc.arguments.firstOrNull()?.toString() ?: continue
                        if (!firstArg.startsWith(rule.requiredArgPrefix)) continue
                    }
                    if (r.isSubtypeOrEqual(ownerFqn, rule.owners)) {
                        pendingMethodRenames.add(mc to rule.yarnName)
                        hitRules.add("fabric.b2612.official-to-yarn-member")
                        handled = true
                        break
                    }
                }
                if (!handled && mc.nameAsString == "withStyle" && mc.arguments.size == 1 &&
                    r.isSubtypeOrEqual(ownerFqn, setOf("net.minecraft.network.chat.MutableComponent"))
                ) {
                    val arg0 = mc.getArgument(0)
                    val resolvedYarn = when {
                        arg0 is com.github.javaparser.ast.expr.LambdaExpr -> "styled"
                        else -> {
                            val a0Type = r.resolveExprType(arg0)?.replace('$', '.')
                            when {
                                a0Type == "net.minecraft.ChatFormatting" || a0Type == "net.minecraft.util.Formatting" -> "formatted"
                                a0Type == "net.minecraft.network.chat.Style" || a0Type == "net.minecraft.text.Style" -> "setStyle"
                                a0Type == "java.util.function.UnaryOperator" -> "styled"
                                else -> null
                            }
                        }
                    }
                    if (resolvedYarn != null) {
                        pendingMethodRenames.add(mc to resolvedYarn)
                        hitRules.add("fabric.b2612.official-to-yarn-member")
                        handled = true
                    }
                }
                if (!handled && table.mojToYarnMethod.isNotEmpty()) {
                    when (val res = table.lookupMethod(ownerFqn, mc.nameAsString, mc.arguments.size, projectHierarchy)) {
                        is Fabric2612To1211MappingTable.MemberLookup.Renamed -> {
                            pendingMethodRenames.add(mc to res.yarnName)
                            hitRules.add("fabric.b2612.official-to-yarn-member")
                        }
                        is Fabric2612To1211MappingTable.MemberLookup.Ambiguous -> {
                            refuse(
                                "fabric.b2612.official-to-yarn-member",
                                mc.begin.map { it.line }.orElse(1),
                                "[AMBIGUOUS_TARGET] Ambiguous Official->Yarn overload for '${res.owner}.${res.member}' (arity ${mc.arguments.size}); refusing to guess.",
                            )
                        }
                        else -> Unit
                    }
                }
            }

            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                val ownerFqn = r.resolveExprType(fa.scope) ?: continue
                var handled = false
                for (rule in officialToYarnFields) {
                    if (fa.nameAsString == rule.officialName && r.isSubtypeOrEqual(ownerFqn, rule.owners)) {
                        pendingFieldRenames.add(fa to rule.yarnName)
                        hitRules.add("fabric.b2612.official-to-yarn-member")
                        handled = true
                        break
                    }
                }
                if (!handled && table.mojToYarnField.isNotEmpty()) {
                    when (val res = table.lookupField(ownerFqn, fa.nameAsString, projectHierarchy)) {
                        is Fabric2612To1211MappingTable.MemberLookup.Renamed -> {
                            pendingFieldRenames.add(fa to res.yarnName)
                            hitRules.add("fabric.b2612.official-to-yarn-member")
                        }
                        is Fabric2612To1211MappingTable.MemberLookup.Ambiguous -> {
                            refuse(
                                "fabric.b2612.official-to-yarn-member",
                                fa.begin.map { it.line }.orElse(1),
                                "[AMBIGUOUS_TARGET] Ambiguous Official->Yarn field mapping for '${res.owner}.${res.member}'; refusing to guess.",
                            )
                        }
                        else -> Unit
                    }
                }
            }

            // Bare inherited field NameExpr inside subclasses / @Mixin classes (e.g. `minecraft` -> `client` in Screen subclass)
            for (ne in cu.findAll(NameExpr::class.java).toList()) {
                if (r.resolveStaticTypeExpr(ne) != null) continue
                val superOwner = r.findInheritedFieldOwner(ne, ne.nameAsString) ?: continue
                var handled = false
                for (rule in officialToYarnFields) {
                    if (ne.nameAsString == rule.officialName && r.isSubtypeOrEqual(superOwner, rule.owners)) {
                        pendingBareFieldRenames.add(ne to rule.yarnName)
                        hitRules.add("fabric.b2612.official-to-yarn-member")
                        handled = true
                        break
                    }
                }
                if (!handled && table.mojToYarnField.isNotEmpty()) {
                    when (val res = table.lookupField(superOwner, ne.nameAsString, projectHierarchy)) {
                        is Fabric2612To1211MappingTable.MemberLookup.Renamed -> {
                            pendingBareFieldRenames.add(ne to res.yarnName)
                            hitRules.add("fabric.b2612.official-to-yarn-member")
                        }
                        is Fabric2612To1211MappingTable.MemberLookup.Ambiguous -> {
                            refuse(
                                "fabric.b2612.official-to-yarn-member",
                                ne.begin.map { it.line }.orElse(1),
                                "[AMBIGUOUS_TARGET] Ambiguous Official->Yarn inherited field mapping for '${res.owner}.${res.member}'; refusing to guess.",
                            )
                        }
                        else -> Unit
                    }
                }
            }

            for (md in cu.findAll(MethodDeclaration::class.java).toList()) {
                val td = md.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                var handled = false
                for (rule in officialToYarnOverrides) {
                    if (md.nameAsString == rule.officialName && md.parameters.size == rule.arity && r.hasSuperType(td, rule.superTypes)) {
                        pendingOverrideRenames.add(md to rule.yarnName)
                        hitRules.add("fabric.b2612.official-to-yarn-member")
                        handled = true
                        break
                    }
                }
                if (!handled && table.mojToYarnMethod.isNotEmpty()) {
                    val directSupers = directSuperTypes(td, r)
                    if (directSupers.isNotEmpty()) {
                        when (val res = table.lookupOverride(directSupers, md.nameAsString, md.parameters.size, projectHierarchy)) {
                            is Fabric2612To1211MappingTable.MemberLookup.Renamed -> {
                                pendingOverrideRenames.add(md to res.yarnName)
                                hitRules.add("fabric.b2612.official-to-yarn-member")
                            }
                            is Fabric2612To1211MappingTable.MemberLookup.Ambiguous -> {
                                refuse(
                                    "fabric.b2612.official-to-yarn-member",
                                    md.begin.map { it.line }.orElse(1),
                                    "[AMBIGUOUS_TARGET] Ambiguous Official->Yarn override mapping for '${res.owner}.${res.member}' (arity ${md.parameters.size}); refusing to guess.",
                                )
                            }
                            else -> Unit
                        }
                    }
                }
            }

            // Apply all collected Phase C member renames atomically after analysis completes
            for ((mc, yarn) in pendingMethodRenames) mc.setName(yarn)
            for ((fa, yarn) in pendingFieldRenames) fa.setName(yarn)
            for ((ne, yarn) in pendingBareFieldRenames) ne.setName(yarn)
            for ((md, yarn) in pendingOverrideRenames) md.setName(yarn)

            // Mixin target method & descriptor strings ONLY inside proven @Mixin classes
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val mixinTargets = r.resolveMixinTargets(td)
                if (mixinTargets.isEmpty()) continue
                for (ann in td.findAll(AnnotationExpr::class.java)) {
                    if (ann.nameAsString.substringAfterLast('.') !in mixinAnnotationNames) continue
                    for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                        var v = lit.value
                        val origV = v
                        // 1. Exact descriptor lookup in SDK table BEFORE remapping descriptor types (walks hierarchy!)
                        val parenIdx = v.indexOf('(')
                        val semiIdx = v.indexOf(';')
                        if (v.startsWith("L") && semiIdx > 1 && parenIdx > semiIdx && table.mojMethodExactDesc.isNotEmpty()) {
                            // Qualified Mixin target: Lnet/minecraft/...;methodName(desc)ret
                            val ownerDot = v.substring(1, semiIdx).replace('/', '.').replace('$', '.')
                            val mName = v.substring(semiIdx + 1, parenIdx)
                            val mDesc = v.substring(parenIdx)
                            val exactYarn = table.lookupExactMethod(ownerDot, mName, mDesc, projectHierarchy)
                            if (exactYarn != null) {
                                v = v.substring(0, semiIdx + 1) + exactYarn + mDesc
                            }
                        } else if (parenIdx > 0 && table.mojMethodExactDesc.isNotEmpty()) {
                            val mName = v.substring(0, parenIdx)
                            val mDesc = v.substring(parenIdx)
                            for (tgt in mixinTargets) {
                                val exactYarn = table.lookupExactMethod(tgt, mName, mDesc, projectHierarchy)
                                if (exactYarn != null) {
                                    v = exactYarn + mDesc
                                    break
                                }
                            }
                        }
                        // 2. Curated 26.1.2-specific Mixin method renames
                        for ((targetFqn, oldName, newName) in mixinTargetMethodRenames) {
                            if (targetFqn in mixinTargets) {
                                if (oldName.endsWith("(")) {
                                    if (v.startsWith(oldName)) v = newName + v.substring(oldName.length)
                                } else if (v == oldName) {
                                    v = newName
                                }
                            }
                        }
                        // 3. Bare method name lookup via SDK table walking superclass hierarchy if unambiguous
                        if (v == origV && parenIdx < 0 && !v.contains('/') && !v.contains(':') && !v.contains('<') && table.mojToYarnMethod.isNotEmpty()) {
                            for (tgt in mixinTargets) {
                                val uniqueYarn = table.lookupBareUniqueMethod(tgt, v, projectHierarchy)
                                if (uniqueYarn != null) {
                                    v = uniqueYarn
                                    break
                                }
                            }
                        }
                        // 4. Remap all Lnet/minecraft/...; descriptors via full SDK class table
                        v = table.remapDescriptorString(v, extraDescMap)
                        if (v != origV) {
                            lit.setString(v)
                            hitRules.add("fabric.b2612.official-to-yarn-member")
                        }
                    }
                }
            }

            // === PHASE D: Combined atomic type & import rewrite (26.1.2 -> Official 1.21.1 -> Yarn 1.21.1) ===
            val combinedTypeMap = buildMap<String, String> {
                putAll(fullOfficialToYarn)
                put("net.minecraft.resources.Identifier", "net.minecraft.util.Identifier")
                put("net.minecraft.client.gui.GuiGraphicsExtractor", "net.minecraft.client.gui.DrawContext")
                put("org.joml.Matrix3x2fStack", "net.minecraft.client.util.math.MatrixStack")
                put("net.minecraft.world.level.gamerules.GameRules", "net.minecraft.world.GameRules")
                put("net.fabricmc.fabric.api.client.rendering.v1.SpriteSourceRegistry", "net.fabricmc.fabric.api.client.rendering.v1.AtlasSourceTypeRegistry")
            }
            val importedTargets = linkedSetOf<String>()
            for (imp in cu.imports) {
                if (imp.isStatic) continue
                val fqn = imp.nameAsString
                if (imp.isAsterisk && fqn == "net.minecraft.network.chat") {
                    for ((o, y) in curatedOfficialToYarn) {
                        if (o.startsWith("net.minecraft.network.chat.")) importedTargets.add(y.replace('$', '.'))
                    }
                } else if (!imp.isAsterisk) {
                    val mapped = combinedTypeMap[fqn]
                    importedTargets.add(mapped ?: fqn)
                }
            }
            if (r.rewriteTypeReferences(combinedTypeMap, importedTargets) > 0) {
                hitRules.add("fabric.b2612.official-to-yarn-class")
            }

            for (imp in cu.imports.toList()) {
                if (imp.isStatic) continue
                val fqn = imp.nameAsString
                if (!imp.isAsterisk && fqn == "net.minecraft.TracingExecutor" && reversedTracingInCu &&
                    cu.findAll(ClassOrInterfaceType::class.java).none { r.resolveTypeFqn(it)?.replace('$', '.') == "net.minecraft.TracingExecutor" }
                ) {
                    imp.remove()
                    continue
                }
                if (!imp.isAsterisk && fqn == "net.minecraft.server.level.progress.LevelLoadListener" && reversedLevelLoadInCu &&
                    cu.findAll(ClassOrInterfaceType::class.java).none { r.resolveTypeFqn(it)?.replace('$', '.') == "net.minecraft.server.level.progress.LevelLoadListener" }
                ) {
                    imp.remove()
                    continue
                }
                if (!imp.isAsterisk && fqn == "net.minecraft.world.level.gamerules.GameRules" && reversedLevelLoadInCu &&
                    cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "GameRules" } &&
                    cu.findAll(NameExpr::class.java).none { it.nameAsString == "GameRules" }
                ) {
                    imp.remove()
                    continue
                }
                if (!imp.isAsterisk && (fqn == "net.minecraft.util.ARGB" || fqn == "net.minecraft.util.CommonColors")) {
                    val simple = fqn.substringAfterLast('.')
                    if (cu.findAll(NameExpr::class.java).none { it.nameAsString == simple } &&
                        cu.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == simple }
                    ) {
                        imp.remove()
                        continue
                    }
                }
                if (!imp.isAsterisk && fqn == "net.minecraft.client.renderer.RenderPipelines") {
                    if (cu.findAll(FieldAccessExpr::class.java).none {
                            it !in safePipelineArgs && r.resolveStaticTypeExpr(it.scope)?.replace('$', '.') == "net.minecraft.client.renderer.RenderPipelines"
                        }
                    ) {
                        imp.remove()
                        hitRules.add("fabric.b2612.gui-graphics-extractor-to-draw-context")
                    }
                    continue
                }
                if (!imp.isAsterisk && fqn == "net.minecraft.world.item.component.TooltipDisplay") {
                    if (cu.findAll(FieldAccessExpr::class.java).none {
                            r.resolveStaticTypeExpr(it.scope)?.replace('$', '.') == "net.minecraft.world.item.component.TooltipDisplay"
                        }
                    ) {
                        imp.remove()
                        hitRules.add("fabric.b2612.tooltip-display-hide-tooltip")
                    }
                    continue
                }
                if (!imp.isAsterisk && fqn == "me.shedaniel.autoconfig.AutoConfigClient") {
                    if (cu.findAll(MethodCallExpr::class.java).none {
                            it.scope.map { sc -> r.resolveStaticTypeExpr(sc)?.replace('$', '.') == "me.shedaniel.autoconfig.AutoConfigClient" }.orElse(false)
                        } && cu.findAll(FieldAccessExpr::class.java).none {
                            r.resolveStaticTypeExpr(it.scope)?.replace('$', '.') == "me.shedaniel.autoconfig.AutoConfigClient"
                        }
                    ) {
                        imp.remove()
                        hitRules.add("fabric.b2612.cloth-autoconfig")
                    }
                    continue
                }
                if (imp.isAsterisk && fqn == "net.minecraft.network.chat") {
                    imp.setName("net.minecraft.text")
                    hitRules.add("fabric.b2612.official-to-yarn-class")
                    continue
                }
                if (!imp.isAsterisk) {
                    val mapped = combinedTypeMap[fqn]
                    if (mapped != null && mapped != fqn) {
                        if (cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == mapped }) {
                            imp.remove()
                        } else {
                            imp.setName(mapped)
                        }
                        when (fqn) {
                            "net.minecraft.resources.Identifier" -> hitRules.add("fabric.b2612.identifier-to-yarn")
                            "net.minecraft.client.gui.GuiGraphicsExtractor" -> hitRules.add("fabric.b2612.gui-graphics-extractor-to-draw-context")
                            "org.joml.Matrix3x2fStack" -> hitRules.add("fabric.b2612.matrix3x2f-to-matrix-stack")
                            "net.minecraft.world.level.gamerules.GameRules" -> hitRules.add("fabric.b2612.game-rules")
                            "net.fabricmc.fabric.api.client.rendering.v1.SpriteSourceRegistry" -> hitRules.add("fabric.b2612.sprite-source-registry")
                            else -> hitRules.add("fabric.b2612.official-to-yarn-class")
                        }
                    }
                }
            }

            if (hitRules.isNotEmpty()) {
                for (ruleId in hitRules) {
                    changes.add(Change(file, 1, "Backport 26.1.2 -> 1.21.1 Yarn rule $ruleId", file.fileName.toString(), ruleId, Confidence.HIGH, ruleId))
                    execution.match(ruleId, file, 1).accept()
                }
                if (file !in refusedFiles) pending[file] = cu.toString()
            }
        }
        val result = execution.recordIn(PassResult(name, changes, registeredRuleIds = registeredRuleIds))
        if (result.errorCount != 0) return@runStage result.copy(changes = emptyList(), acceptedMatches = emptyList())
        for ((path, text) in pending) sdk.stageWrite(path, text)
        result
    }

    private fun extractConstantIdentifierKey(expr: Expression, r: Fabric2612To1211AstResolver): String? {
        val mc = expr as? MethodCallExpr ?: return null
        val scopeFqn = mc.scope.map { r.resolveStaticTypeExpr(it)?.replace('$', '.') }.orElse(null)
        if (scopeFqn != "net.minecraft.resources.Identifier" && scopeFqn != "net.minecraft.resources.ResourceLocation" && scopeFqn != "net.minecraft.util.Identifier") {
            return null
        }
        return when {
            (mc.nameAsString == "fromNamespaceAndPath" || mc.nameAsString == "of") && mc.arguments.size == 2 -> {
                val ns = (mc.getArgument(0) as? StringLiteralExpr)?.value ?: return null
                val path = (mc.getArgument(1) as? StringLiteralExpr)?.value ?: return null
                "$ns.$path"
            }
            (mc.nameAsString == "parse" || mc.nameAsString == "of") && mc.arguments.size == 1 -> {
                val raw = (mc.getArgument(0) as? StringLiteralExpr)?.value ?: return null
                if (':' in raw) raw.replace(':', '.') else "minecraft.$raw"
            }
            mc.nameAsString == "withDefaultNamespace" && mc.arguments.size == 1 -> {
                val path = (mc.getArgument(0) as? StringLiteralExpr)?.value ?: return null
                "minecraft.$path"
            }
            else -> null
        }
    }

    private fun directSuperTypes(td: TypeDeclaration<*>, r: Fabric2612To1211AstResolver): List<String> {
        val supers = when (td) {
            is com.github.javaparser.ast.body.ClassOrInterfaceDeclaration -> td.extendedTypes + td.implementedTypes
            is com.github.javaparser.ast.body.RecordDeclaration -> td.implementedTypes.toList()
            is com.github.javaparser.ast.body.EnumDeclaration -> td.implementedTypes.toList()
            else -> emptyList()
        }
        return supers.mapNotNull { r.resolveTypeFqn(it)?.replace('$', '.') }
    }

    private fun isGuiTexturedPipelineArg(expr: Expression, r: Fabric2612To1211AstResolver): Boolean {
        val fa = expr as? FieldAccessExpr ?: return false
        if (fa.nameAsString != "GUI_TEXTURED") return false
        val scopeFqn = r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.')
        return scopeFqn == "net.minecraft.client.renderer.RenderPipelines"
    }

    private fun ensureImport(cu: CompilationUnit, fqn: String) {
        if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }) {
            cu.addImport(fqn)
        }
    }
}
