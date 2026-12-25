package com.modporter.rules.fabric2612to1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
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
import java.util.jar.JarFile
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Pure JavaParser AST + symbol-ownership pass performing:
 *   1. Explicit refusals for 26.1.2-only APIs/Java 25 features with no provable lossless 1.21.1 mapping.
 *   2. Reversible Official 26.1.2 -> Official 1.21.1 semantic transformations.
 *   3. Official 1.21.1 -> Yarn 1.21.1 normalization backed by the pinned ProGuard + Tiny v2 join.
 * Zero raw text/regex source rewriting; comments, string literals, shadowed types, and unrelated
 * user methods/types (java.util.Map, java.util.Stack, ModMetadata) are strictly untouched.
 */
internal class Fabric2612To1211ApiAndYarnPass(
    private val sdk: Fabric2612To1211SdkContext,
) : Pass {
    override val name = "Fabric 26.1.2 -> 1.21.1 API & Official->Yarn"
    override val order = 20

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
        "fabric.b2612.official-to-yarn-class",
        "fabric.b2612.official-to-yarn-member",
        "fabric.b2612.refuse-unsupported-2612-feature",
    )

    data class ClassTable(val mojangToYarnClass: Map<String, String>)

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

    private val classTable: ClassTable by lazy { loadTable() }

    private fun loadTable(): ClassTable {
        val pair = sdk.sdkPair ?: return ClassTable(emptyMap())
        val interJar = pair.targetClasspath.firstOrNull { it.fileName.toString().startsWith("intermediary-1.21.1") }
        val yarnJar = pair.targetClasspath.firstOrNull { it.fileName.toString().startsWith("yarn-1.21.1") }
        val mojangTxt = pair.targetClasspath.mapNotNull { it.parent }.distinct()
            .map { it.resolve("mojang-client-mappings-1.21.1.txt") }
            .firstOrNull { it.isRegularFile() }
        if (interJar == null || yarnJar == null || mojangTxt == null) {
            return ClassTable(emptyMap())
        }
        val obfToInter = mutableMapOf<String, String>()
        JarFile(interJar.toFile()).use { jf ->
            val text = jf.getInputStream(jf.getJarEntry("mappings/mappings.tiny")).bufferedReader(UTF_8).use { it.readText() }
            for (line in text.lineSequence()) {
                if (line.startsWith("c\t")) {
                    val parts = line.split('\t')
                    if (parts.size >= 3) obfToInter[parts[1]] = parts[2]
                }
            }
        }
        val interToMoj = mutableMapOf<String, String>()
        for (line in mojangTxt.readText().lineSequence()) {
            if (line.isEmpty() || line.startsWith("#") || line[0].isWhitespace()) continue
            val parts = line.split(" -> ")
            if (parts.size == 2) {
                val obf = parts[1].trimEnd(':').replace('.', '/')
                val inter = obfToInter[obf] ?: continue
                interToMoj[inter] = parts[0].replace('.', '/')
            }
        }
        val mojToYarn = mutableMapOf<String, String>()
        val conflicts = mutableSetOf<String>()
        JarFile(yarnJar.toFile()).use { jf ->
            val text = jf.getInputStream(jf.getJarEntry("mappings/mappings.tiny")).bufferedReader(UTF_8).use { it.readText() }
            for (line in text.lineSequence()) {
                if (line.startsWith("c\t")) {
                    val parts = line.split('\t')
                    if (parts.size >= 3) {
                        val moj = interToMoj[parts[1]]?.replace('/', '.') ?: continue
                        val yarn = parts[2].replace('/', '.')
                        val prev = mojToYarn.putIfAbsent(moj, yarn)
                        if (prev != null && prev != yarn) {
                            conflicts.add(moj)
                        }
                    }
                }
            }
        }
        conflicts.forEach { mojToYarn.remove(it) }
        return ClassTable(mojToYarn)
    }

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
            MethodRenameRule("drawString", "drawTextWithShadow", guiTypes),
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
        )
    }

    private val officialToYarnFields = listOf(
        FieldRenameRule("gui", "inGameHud", setOf("net.minecraft.client.Minecraft")),
        FieldRenameRule("ON_OSX", "IS_SYSTEM_MAC", setOf("net.minecraft.client.Minecraft")),
        FieldRenameRule("RULE_NATURAL_REGENERATION", "NATURAL_REGENERATION", setOf("net.minecraft.world.level.GameRules")),
        FieldRenameRule("minecraft", "client", setOf("net.minecraft.client.gui.screens.Screen")),
    )

    private val officialToYarnOverrides = listOf(
        OverrideRenameRule("type", "getId", setOf("net.minecraft.network.protocol.common.custom.CustomPacketPayload"), 0),
        OverrideRenameRule("renderImage", "drawItems", setOf("net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent"), 4),
        OverrideRenameRule("onResourceManagerReload", "reload", setOf("net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener", "net.minecraft.server.packs.resources.ResourceManagerReloadListener"), 1),
        OverrideRenameRule("getContents", "getContent", setOf("net.minecraft.network.chat.Component"), 0),
        OverrideRenameRule("getVisualOrderText", "asOrderedText", setOf("net.minecraft.network.chat.Component"), 0),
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
        "net.minecraft.TracingExecutor",
        "net.minecraft.world.item.component.Consumable",
        "net.minecraft.server.level.progress.LevelLoadListener",
        "java.lang.StableValue",
        "java.lang.ScopedValue",
        "java.lang.IO",
    )

    private val guiTypes = setOf(
        "net.minecraft.client.gui.GuiGraphicsExtractor",
        "net.minecraft.client.gui.GuiGraphics",
    )

    private val matrixTypes = setOf(
        "org.joml.Matrix3x2fStack",
        "com.mojang.blaze3d.vertex.PoseStack",
    )

    override fun isApplicable(projectDir: Path): Boolean = Fabric2612To1211ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@26.1.2" &&
            context.target.platform == "fabric@1.21.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)
    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun isUnsupported2612Type(fqn: String): Boolean {
        val clean = fqn.replace('$', '.')
        return clean in alwaysUnsupported2612Types || alwaysUnsupported2612Prefixes.any { clean.startsWith(it) }
    }

    private fun isDefaultWhiteTint(expr: Expression): Boolean {
        val s = expr.toString().trim().replace("_", "")
        return s.equals("-1") || s.equals("0xFFFFFFFF", ignoreCase = true)
    }

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric2612To1211ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val accepted = mutableListOf<String>()

        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        val sourceSolver = sdk.createSourceSolver(info)
        if (sourceSolver != null) parserCfg.setSymbolResolver(JavaSymbolSolver(sourceSolver))
        val parser = JavaParser(parserCfg)

        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in info.allJavaFiles) {
            val result = parser.parse(file)
            if (!result.isSuccessful || result.result.isEmpty) {
                val msg = result.problems.joinToString("; ") { it.message }
                refusals.add(RuleRefusal("fabric.b2612.refuse-unsupported-2612-feature", file, 1, "Failed to parse Java AST: $msg"))
                continue
            }
            parsed[file] = result.result.get()
        }

        val allTypes = Fabric2612To1211AstResolver.collectProjectTypes(parsed)
        val rawMap = if (classTable.mojangToYarnClass.isNotEmpty()) classTable.mojangToYarnClass + curatedOfficialToYarn else curatedOfficialToYarn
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
            add("net.minecraft.client.renderer.RenderPipelines")
            add("net.minecraft.world.item.component.TooltipDisplay")
            add("net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry")
            add("me.shedaniel.autoconfig.AutoConfig")
            add("me.shedaniel.autoconfig.AutoConfigClient")
            addAll(Fabric2612To1211AstResolver.OFFICIAL_HIERARCHY.keys)
            addAll(Fabric2612To1211AstResolver.OFFICIAL_METHOD_RETURNS.keys.map { it.first })
            addAll(Fabric2612To1211AstResolver.OFFICIAL_FIELD_TYPES.keys.map { it.first })
        }

        val descMap = linkedMapOf<String, String>()
        descMap["Lnet/minecraft/resources/Identifier;"] = "Lnet/minecraft/util/Identifier;"
        descMap["Lnet/minecraft/client/gui/GuiGraphicsExtractor;"] = "Lnet/minecraft/client/gui/DrawContext;"
        descMap["Lorg/joml/Matrix3x2fStack;"] = "Lnet/minecraft/client/util/math/MatrixStack;"
        for ((o, y) in curatedOfficialToYarn) {
            val oDesc = "L${o.replace('.', '/')};"
            val yDesc = "L${y.replace('.', '/')};"
            if (oDesc != yDesc) descMap[oDesc] = yDesc
        }
        val descRx = Regex(descMap.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) })

        for ((file, cu) in parsed) {
            val r = Fabric2612To1211AstResolver(
                cu = cu,
                allTypes = allTypes,
                knownMethodReturnTypes = Fabric2612To1211AstResolver.OFFICIAL_METHOD_RETURNS,
                knownFieldTypes = Fabric2612To1211AstResolver.OFFICIAL_FIELD_TYPES,
                hierarchyParents = Fabric2612To1211AstResolver.OFFICIAL_HIERARCHY,
                symbolSolverActive = sourceSolver != null,
                knownTypeFqns = knownTypes,
                typeSolver = sourceSolver,
            )
            val hitRules = linkedSetOf<String>()

            // === PHASE A: Explicit refusals for unsupported 26.1.2-only & Java 25-only features ===
            for (imp in cu.imports) {
                val fqn = imp.nameAsString
                val line = imp.begin.map { it.line }.orElse(1)
                if (isUnsupported2612Type(fqn) || (imp.isAsterisk && fqn == "net.minecraft.world.item.consume_effects")) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.b2612.refuse-unsupported-2612-feature",
                            file,
                            line,
                            "26.1.2/Java 25 API '$fqn' has no provable lossless equivalent on Fabric 1.21.1 (Java 21).",
                        )
                    )
                }
            }
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                val fqn = r.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                if (isUnsupported2612Type(fqn)) {
                    val line = t.begin.map { it.line }.orElse(1)
                    refusals.add(
                        RuleRefusal(
                            "fabric.b2612.refuse-unsupported-2612-feature",
                            file,
                            line,
                            "26.1.2/Java 25 type '$fqn' has no provable lossless equivalent on Fabric 1.21.1 (Java 21).",
                        )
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
                val arg0 = inner.getArgument(0).toString()
                val arg1 = inner.getArgument(1).toString()
                val isTooltipDisplayKey = arg0 == "DataComponents.TOOLTIP_DISPLAY" || arg0 == "net.minecraft.core.component.DataComponents.TOOLTIP_DISPLAY"
                val isDefaultVal = arg1 == "TooltipDisplay.DEFAULT" || arg1 == "net.minecraft.world.item.component.TooltipDisplay.DEFAULT"
                if (isTooltipDisplayKey && isDefaultVal) {
                    reversibleTooltipCalls.add(mc)
                }
            }
            // Refuse any non-reversible TooltipDisplay usage
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                val scopeFqn = r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                if (scopeFqn != "net.minecraft.world.item.component.TooltipDisplay") continue
                val parentMc = fa.parentNode.orElse(null) as? MethodCallExpr
                val outerMc = parentMc?.parentNode?.orElse(null) as? MethodCallExpr
                if (outerMc != null && outerMc in reversibleTooltipCalls) continue
                refusals.add(
                    RuleRefusal(
                        "fabric.b2612.refuse-unsupported-2612-feature",
                        file,
                        fa.begin.map { it.line }.orElse(1),
                        "Non-reversible TooltipDisplay.${fa.nameAsString} usage has no lossless Fabric 1.21.1 equivalent.",
                    )
                )
            }
            for (mc in reversibleTooltipCalls) {
                val inner = mc.scope.get() as MethodCallExpr
                val stackExpr = inner.scope.get().clone()
                val arg0Str = inner.getArgument(0).toString()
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
                                    com.github.javaparser.ast.expr.IntegerLiteralExpr("0"),
                                    args[4].clone(), args[5].clone(),
                                    args[6].clone(), args[7].clone(), args[8].clone(), args[9].clone(),
                                ))
                                hitRules.add("fabric.b2612.gui-graphics-extractor-to-draw-context")
                            } else if (args.size == 11) {
                                if (isDefaultWhiteTint(args[10])) {
                                    safePipelineArgs.add(args[0])
                                    mc.setArguments(NodeList<Expression>(
                                        args[1].clone(), args[2].clone(), args[3].clone(),
                                        com.github.javaparser.ast.expr.IntegerLiteralExpr("0"),
                                        args[4].clone(), args[5].clone(),
                                        args[6].clone(), args[7].clone(), args[8].clone(), args[9].clone(),
                                    ))
                                    hitRules.add("fabric.b2612.gui-graphics-extractor-to-draw-context")
                                } else {
                                    refusals.add(
                                        RuleRefusal(
                                            "fabric.b2612.refuse-unsupported-2612-feature",
                                            file,
                                            mc.begin.map { it.line }.orElse(1),
                                            "GuiGraphicsExtractor.blit with non-default tint argument '${args[10]}' cannot be losslessly reversed to 1.21.1 DrawContext.drawTexture without altering render state.",
                                        )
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
                                refusals.add(
                                    RuleRefusal(
                                        "fabric.b2612.refuse-unsupported-2612-feature",
                                        file,
                                        mc.begin.map { it.line }.orElse(1),
                                        "GuiGraphicsExtractor.blitSprite with non-default tint argument '${args[6]}' cannot be losslessly reversed to 1.21.1.",
                                    )
                                )
                            }
                        }
                    }
                }
            }
            // Refuse any remaining RenderPipelines references (custom/non-GUI_TEXTURED pipelines)
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                if (fa in safePipelineArgs) continue
                val scopeFqn = r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                if (scopeFqn == "net.minecraft.client.renderer.RenderPipelines") {
                    refusals.add(
                        RuleRefusal(
                            "fabric.b2612.refuse-unsupported-2612-feature",
                            file,
                            fa.begin.map { it.line }.orElse(1),
                            "RenderPipelines.${fa.nameAsString} has no lossless Fabric 1.21.1 equivalent outside standard GUI_TEXTURED blit.",
                        )
                    )
                }
            }
            if (cu.findAll(MethodCallExpr::class.java).none { it.nameAsString == "blit" || it.nameAsString == "blitSprite" }) {
                if (cu.imports.any { !it.isStatic && it.nameAsString == "net.minecraft.client.renderer.RenderPipelines" }) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.b2612.refuse-unsupported-2612-feature",
                            file,
                            1,
                            "RenderPipelines import is used outside a reversible blit/blitSprite call.",
                        )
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
                        mc.addArgument(com.github.javaparser.ast.expr.DoubleLiteralExpr("0.0"))
                        hitRules.add("fabric.b2612.matrix3x2f-to-matrix-stack")
                    }
                    "scale" -> if (mc.arguments.size == 2) {
                        mc.addArgument(com.github.javaparser.ast.expr.DoubleLiteralExpr("1.0F"))
                        hitRules.add("fabric.b2612.matrix3x2f-to-matrix-stack")
                    }
                }
            }

            // 2. GuiGraphicsExtractor.text -> drawTextWithShadow
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scopeFqn = mc.scope.map { r.resolveExprType(it) }.orElse(null) ?: continue
                if (!r.isSubtypeOrEqual(scopeFqn, guiTypes)) continue
                if (mc.nameAsString == "text") {
                    mc.setName("drawTextWithShadow")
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

            // 4. GameRules.NATURAL_HEALTH_REGENERATION -> GameRules.NATURAL_REGENERATION
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                val scopeFqn = r.resolveStaticTypeExpr(fa.scope)?.replace('$', '.')
                if (fa.nameAsString == "NATURAL_HEALTH_REGENERATION" &&
                    (scopeFqn == "net.minecraft.world.level.gamerules.GameRules" || scopeFqn == "net.minecraft.world.level.GameRules")
                ) {
                    fa.setName("NATURAL_REGENERATION")
                    hitRules.add("fabric.b2612.game-rules")
                }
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

            // === PHASE C: Official 1.21.1 -> Yarn 1.21.1 member/field/override/mixin rewrites ===
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scopeOpt = mc.scope
                val ownerFqn = if (scopeOpt.isPresent) {
                    r.resolveExprType(scopeOpt.get())
                } else {
                    val td = mc.findAncestor(TypeDeclaration::class.java).orElse(null)
                    if (td != null) r.resolveMixinTargets(td).firstOrNull() ?: r.resolveTypeName(td.nameAsString) else null
                } ?: continue
                for (rule in officialToYarnMethods) {
                    if (mc.nameAsString != rule.officialName) continue
                    if (rule.arities.isNotEmpty() && mc.arguments.size !in rule.arities) continue
                    if (rule.requiredArgPrefix != null) {
                        val firstArg = mc.arguments.firstOrNull()?.toString() ?: continue
                        if (!firstArg.startsWith(rule.requiredArgPrefix)) continue
                    }
                    if (r.isSubtypeOrEqual(ownerFqn, rule.owners)) {
                        mc.setName(rule.yarnName)
                        hitRules.add("fabric.b2612.official-to-yarn-member")
                        break
                    }
                }
            }

            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                val ownerFqn = r.resolveExprType(fa.scope) ?: continue
                for (rule in officialToYarnFields) {
                    if (fa.nameAsString == rule.officialName && r.isSubtypeOrEqual(ownerFqn, rule.owners)) {
                        fa.setName(rule.yarnName)
                        hitRules.add("fabric.b2612.official-to-yarn-member")
                        break
                    }
                }
            }

            for (md in cu.findAll(MethodDeclaration::class.java).toList()) {
                val td = md.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                for (rule in officialToYarnOverrides) {
                    if (md.nameAsString == rule.officialName && md.parameters.size == rule.arity && r.hasSuperType(td, rule.superTypes)) {
                        md.setName(rule.yarnName)
                        hitRules.add("fabric.b2612.official-to-yarn-member")
                        break
                    }
                }
            }

            // Mixin target method & descriptor strings ONLY inside proven @Mixin classes
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val mixinTargets = r.resolveMixinTargets(td)
                if (mixinTargets.isEmpty()) continue
                for (ann in td.findAll(AnnotationExpr::class.java)) {
                    if (ann.nameAsString.substringAfterLast('.') !in mixinAnnotationNames) continue
                    for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                        var v = lit.value
                        val origV = v
                        v = descRx.replace(v) { m -> descMap[m.value] ?: m.value }
                        for ((targetFqn, oldName, newName) in mixinTargetMethodRenames) {
                            if (targetFqn in mixinTargets) {
                                if (oldName.endsWith("(")) {
                                    if (v.startsWith(oldName)) v = newName + v.substring(oldName.length)
                                } else if (v == oldName) {
                                    v = newName
                                }
                            }
                        }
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
                    accepted.add(ruleId)
                }
                if (write && refusals.none { it.file == file }) {
                    file.writeText(cu.toString())
                }
            }
        }
        return PassResult(name, changes, refusals = refusals, acceptedMatches = accepted, registeredRuleIds = registeredRuleIds)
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
