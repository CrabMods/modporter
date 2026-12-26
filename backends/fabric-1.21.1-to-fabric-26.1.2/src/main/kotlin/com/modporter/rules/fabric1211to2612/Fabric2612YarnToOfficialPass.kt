package com.modporter.rules.fabric1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import java.util.jar.JarFile
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Pure JavaParser AST + symbol-ownership pass normalizing native Yarn 1.21.1 sources
 * to Official Mojang 1.21.1 symbols using the Tiny v2 + ProGuard mapping join.
 * Comments, non-Mixin string literals, unrelated user methods, and non-MC objects
 * (e.g. java.util.Map, java.util.Stack, ModMetadata) are strictly never modified.
 * Native Official Mojang-mapped 1.21.1 inputs pass through untouched (no-op).
 */
internal class Fabric2612YarnToOfficialPass(
    private val sdk: Fabric2612SdkContext,
) : Pass {
    override val name = "Fabric 1.21.1 Yarn -> Official Normalization"
    override val order = 10

    override val registeredRuleIds = setOf(
        "fabric.h2.yarn-to-official-class",
        "fabric.h2.yarn-to-official-member",
    )

    data class ClassTable(
        val yarnToMojangClass: Map<String, String>,
    )

    private data class MethodRenameRule(
        val yarnName: String,
        val officialName: String,
        val owners: Set<String>,
        val arities: Set<Int> = emptySet(), // empty = any arity
        val requiredArgPrefix: String? = null,
    )

    private data class FieldRenameRule(
        val yarnName: String,
        val officialName: String,
        val owners: Set<String>,
    )

    private data class OverrideRenameRule(
        val yarnName: String,
        val officialName: String,
        val superTypes: Set<String>,
        val arity: Int,
    )

    private val mappings: Fabric2612Mappings get() = sdk.mappings

    private val curatedCoreTypes = mapOf(
        "net.minecraft.block.Block" to "net.minecraft.world.level.block.Block",
        "net.minecraft.block.Blocks" to "net.minecraft.world.level.block.Blocks",
        "net.minecraft.block.AbstractBlock" to "net.minecraft.world.level.block.state.BlockBehaviour",
        "net.minecraft.block.AbstractBlock\$Settings" to "net.minecraft.world.level.block.state.BlockBehaviour\$Properties",
        "net.minecraft.block.AbstractBlock.Settings" to "net.minecraft.world.level.block.state.BlockBehaviour.Properties",
        "net.minecraft.client.render.RenderLayer" to "net.minecraft.client.renderer.RenderType",
        "net.minecraft.client.MinecraftClient" to "net.minecraft.client.Minecraft",
        "net.minecraft.client.font.TextRenderer" to "net.minecraft.client.gui.Font",
        "net.minecraft.client.gui.DrawContext" to "net.minecraft.client.gui.GuiGraphics",
        "net.minecraft.client.gui.screen.Screen" to "net.minecraft.client.gui.screens.Screen",
        "net.minecraft.client.gui.hud.InGameHud" to "net.minecraft.client.gui.Gui",
        "net.minecraft.client.gui.hud.DebugHud" to "net.minecraft.client.gui.components.DebugScreenOverlay",
        "net.minecraft.client.gui.tooltip.TooltipComponent" to "net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent",
        "net.minecraft.client.gui.tooltip.TooltipPositioner" to "net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipPositioner",
        "net.minecraft.client.texture.MissingSprite" to "net.minecraft.client.renderer.texture.MissingTextureAtlasSprite",
        "net.minecraft.client.texture.NativeImage" to "com.mojang.blaze3d.platform.NativeImage",
        "net.minecraft.client.texture.SpriteContents" to "net.minecraft.client.renderer.texture.SpriteContents",
        "net.minecraft.client.texture.TextureManager" to "net.minecraft.client.renderer.texture.TextureManager",
        "net.minecraft.client.texture.atlas.AtlasSource" to "net.minecraft.client.renderer.texture.atlas.SpriteSource",
        "net.minecraft.client.texture.atlas.AtlasSourceType" to "net.minecraft.client.renderer.texture.atlas.SpriteSourceType",
        "net.minecraft.client.util.InputUtil" to "com.mojang.blaze3d.platform.InputConstants",
        "net.minecraft.client.util.Window" to "com.mojang.blaze3d.platform.Window",
        "net.minecraft.client.util.math.MatrixStack" to "com.mojang.blaze3d.vertex.PoseStack",
        "net.minecraft.component.DataComponentTypes" to "net.minecraft.core.component.DataComponents",
        "net.minecraft.component.type.FoodComponent" to "net.minecraft.world.food.FoodProperties",
        "net.minecraft.entity.effect.StatusEffectCategory" to "net.minecraft.world.effect.MobEffectCategory",
        "net.minecraft.entity.effect.StatusEffectInstance" to "net.minecraft.world.effect.MobEffectInstance",
        "net.minecraft.entity.effect.StatusEffects" to "net.minecraft.world.effect.MobEffects",
        "net.minecraft.entity.player.HungerManager" to "net.minecraft.world.food.FoodData",
        "net.minecraft.entity.player.PlayerEntity" to "net.minecraft.world.entity.player.Player",
        "net.minecraft.entity.vehicle.BoatEntity" to "net.minecraft.world.entity.vehicle.Boat",
        "net.minecraft.entity.vehicle.BoatEntity.Location" to "net.minecraft.world.entity.vehicle.Boat.Status",
        "net.minecraft.entity.vehicle.BoatEntity\$Location" to "net.minecraft.world.entity.vehicle.Boat\$Status",
        "net.minecraft.entity.ItemEntity" to "net.minecraft.world.entity.item.ItemEntity",
        "net.minecraft.item.Item" to "net.minecraft.world.item.Item",
        "net.minecraft.item.Item\$Settings" to "net.minecraft.world.item.Item\$Properties",
        "net.minecraft.item.Item.Settings" to "net.minecraft.world.item.Item.Properties",
        "net.minecraft.item.ItemGroup" to "net.minecraft.world.item.CreativeModeTab",
        "net.minecraft.item.ItemGroup.Builder" to "net.minecraft.world.item.CreativeModeTab.Builder",
        "net.minecraft.item.ItemGroup.Entries" to "net.minecraft.world.item.CreativeModeTab.Output",
        "net.minecraft.registry.RegistryWrapper" to "net.minecraft.core.HolderLookup",
        "net.minecraft.registry.RegistryWrapper.WrapperLookup" to "net.minecraft.core.HolderLookup.Provider",
        "net.minecraft.registry.RegistryWrapper.Impl" to "net.minecraft.core.HolderLookup.RegistryLookup",
        "net.minecraft.item.Item\$TooltipContext" to "net.minecraft.world.item.Item\$TooltipContext",
        "net.minecraft.item.ItemStack" to "net.minecraft.world.item.ItemStack",
        "net.minecraft.item.tooltip.TooltipData" to "net.minecraft.world.inventory.tooltip.TooltipComponent",
        "net.minecraft.item.tooltip.TooltipType" to "net.minecraft.world.item.TooltipFlag",
        "net.minecraft.network.ClientConnection" to "net.minecraft.network.Connection",
        "net.minecraft.network.PacketByteBuf" to "net.minecraft.network.FriendlyByteBuf",
        "net.minecraft.network.RegistryByteBuf" to "net.minecraft.network.RegistryFriendlyByteBuf",
        "net.minecraft.network.codec.PacketCodec" to "net.minecraft.network.codec.StreamCodec",
        "net.minecraft.network.codec.PacketCodecs" to "net.minecraft.network.codec.ByteBufCodecs",
        "net.minecraft.network.packet.CustomPayload" to "net.minecraft.network.protocol.common.custom.CustomPacketPayload",
        "net.minecraft.network.packet.CustomPayload.Id" to "net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type",
        "net.minecraft.network.packet.CustomPayload.Type" to "net.minecraft.network.protocol.common.custom.CustomPacketPayload.TypeAndCodec",
        "net.minecraft.registry.entry.RegistryEntry" to "net.minecraft.core.Holder",
        "net.minecraft.registry.Registries" to "net.minecraft.core.registries.BuiltInRegistries",
        "net.minecraft.registry.Registry" to "net.minecraft.core.Registry",
        "net.minecraft.registry.RegistryKeys" to "net.minecraft.core.registries.Registries",
        "net.minecraft.registry.tag.TagKey" to "net.minecraft.tags.TagKey",
        "net.minecraft.resource.ResourceManager" to "net.minecraft.server.packs.resources.ResourceManager",
        "net.minecraft.resource.ResourcePackManager" to "net.minecraft.server.packs.repository.PackRepository",
        "net.minecraft.resource.ResourcePackProfile" to "net.minecraft.server.packs.repository.Pack",
        "net.minecraft.resource.ResourceType" to "net.minecraft.server.packs.PackType",
        "net.minecraft.server.PlayerManager" to "net.minecraft.server.players.PlayerList",
        "net.minecraft.server.command.ServerCommandSource" to "net.minecraft.commands.CommandSourceStack",
        "net.minecraft.server.SaveLoader" to "net.minecraft.server.WorldStem",
        "net.minecraft.server.WorldGenerationProgressListenerFactory" to "net.minecraft.server.level.progress.ChunkProgressListenerFactory",
        "net.minecraft.server.integrated.IntegratedServer" to "net.minecraft.client.server.IntegratedServer",
        "net.minecraft.server.network.ConnectedClientData" to "net.minecraft.server.network.CommonListenerCookie",
        "net.minecraft.server.network.ServerPlayerEntity" to "net.minecraft.server.level.ServerPlayer",
        "net.minecraft.text.CharacterVisitor" to "net.minecraft.util.FormattedCharSink",
        "net.minecraft.text.OrderedText" to "net.minecraft.util.FormattedCharSequence",
        "net.minecraft.text.PlainTextContent" to "net.minecraft.network.chat.contents.PlainTextContents",
        "net.minecraft.text.StringVisitable" to "net.minecraft.network.chat.FormattedText",
        "net.minecraft.text.Style" to "net.minecraft.network.chat.Style",
        "net.minecraft.text.Text" to "net.minecraft.network.chat.Component",
        "net.minecraft.text.TextContent" to "net.minecraft.network.chat.ComponentContents",
        "net.minecraft.text.TextVisitFactory" to "net.minecraft.util.StringDecomposer",
        "net.minecraft.util.ApiServices" to "net.minecraft.server.Services",
        "net.minecraft.client.resource.language.I18n" to "net.minecraft.client.resources.language.I18n",
        "net.minecraft.util.TypedActionResult" to "net.minecraft.world.InteractionResultHolder",
        "net.minecraft.util.Identifier" to "net.minecraft.resources.ResourceLocation",
        "net.minecraft.util.Util" to "net.minecraft.util.Util",
        "net.minecraft.util.Util.OperatingSystem" to "net.minecraft.util.Util.OS",
        "net.minecraft.util.Util\$OperatingSystem" to "net.minecraft.util.Util\$OS",
        "net.minecraft.util.math.ChunkSectionPos" to "net.minecraft.core.SectionPos",
        "net.minecraft.util.math.MathHelper" to "net.minecraft.util.Mth",
        "net.minecraft.world.Difficulty" to "net.minecraft.world.Difficulty",
        "net.minecraft.world.GameRules" to "net.minecraft.world.level.GameRules",
        "net.minecraft.world.World" to "net.minecraft.world.level.Level",
        "net.minecraft.world.level.storage.LevelStorage" to "net.minecraft.world.level.storage.LevelStorageSource",
        "net.minecraft.world.level.storage.LevelStorage.Session" to "net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess",
        "net.minecraft.world.level.storage.LevelStorage\$Session" to "net.minecraft.world.level.storage.LevelStorageSource\$LevelStorageAccess",
    )

    private val methodRenameRules = listOf(
        MethodRenameRule("shouldShowDebugHud", "showDebugScreen", setOf("net.minecraft.client.gui.hud.DebugHud"), setOf(0)),
        MethodRenameRule("getDebugHud", "getDebugOverlay", setOf("net.minecraft.client.MinecraftClient"), setOf(0)),
        MethodRenameRule("getHungerManager", "getFoodData", setOf("net.minecraft.entity.player.PlayerEntity"), setOf(0)),
        MethodRenameRule("getMainHandStack", "getMainHandItem", setOf("net.minecraft.entity.LivingEntity"), setOf(0)),
        MethodRenameRule("getOffHandStack", "getOffhandItem", setOf("net.minecraft.entity.LivingEntity"), setOf(0)),
        MethodRenameRule("getEntityWorld", "level", setOf("net.minecraft.entity.Entity"), setOf(0)),
        MethodRenameRule("getWorld", "level", setOf("net.minecraft.entity.Entity"), setOf(0)),
        MethodRenameRule("getLevelProperties", "getLevelData", setOf("net.minecraft.world.World"), setOf(0)),
        MethodRenameRule("canConsume", "canEat", setOf("net.minecraft.entity.player.PlayerEntity"), setOf(1)),
        MethodRenameRule("canFoodHeal", "isHurt", setOf("net.minecraft.entity.player.PlayerEntity"), setOf(0)),
        MethodRenameRule("hasStatusEffect", "hasEffect", setOf("net.minecraft.entity.LivingEntity"), setOf(1)),
        MethodRenameRule("getEffectType", "getEffect", setOf("net.minecraft.entity.effect.StatusEffectInstance"), setOf(0)),
        MethodRenameRule("getText", "getString", setOf("net.minecraft.text.Text", "net.minecraft.text.StringVisitable"), setOf(0)),
        MethodRenameRule("getContent", "getContents", setOf("net.minecraft.text.Text"), setOf(0)),
        MethodRenameRule("asOrderedText", "getVisualOrderText", setOf("net.minecraft.text.Text"), setOf(0)),
        MethodRenameRule("getUuid", "getUUID", setOf("net.minecraft.entity.Entity"), setOf(0)),
        MethodRenameRule("getTicks", "getGuiTicks", setOf("net.minecraft.client.gui.hud.InGameHud"), setOf(0)),
        MethodRenameRule("contains", "has", setOf("net.minecraft.item.ItemStack", "net.minecraft.component.ComponentHolder"), setOf(1)),
        MethodRenameRule("getHandle", "getWindow", setOf("net.minecraft.client.util.Window"), setOf(0)),
        MethodRenameRule("getScaledWidth", "getGuiScaledWidth", setOf("net.minecraft.client.util.Window"), setOf(0)),
        MethodRenameRule("getScaledHeight", "getGuiScaledHeight", setOf("net.minecraft.client.util.Window"), setOf(0)),
        MethodRenameRule("drawTextWithShadow", "drawString", setOf("net.minecraft.client.gui.DrawContext")),
        MethodRenameRule("drawTexture", "blit", setOf("net.minecraft.client.gui.DrawContext")),
        MethodRenameRule("drawGuiTexture", "blitSprite", setOf("net.minecraft.client.gui.DrawContext")),
        MethodRenameRule("getMatrices", "pose", setOf("net.minecraft.client.gui.DrawContext"), setOf(0)),
        MethodRenameRule("isKeyPressed", "isKeyDown", setOf("net.minecraft.client.util.InputUtil"), setOf(2)),
        MethodRenameRule("getTooltip", "getTooltipLines", setOf("net.minecraft.item.ItemStack"), setOf(3)),
        MethodRenameRule("ofVanilla", "withDefaultNamespace", setOf("net.minecraft.util.Identifier"), setOf(1)),
        MethodRenameRule("drawItems", "renderImage", setOf("net.minecraft.client.gui.tooltip.TooltipComponent"), setOf(4)),
        MethodRenameRule("getExhaustion", "getExhaustionLevel", setOf("net.minecraft.entity.player.HungerManager"), setOf(0)),
        MethodRenameRule("setSaturationLevel", "setSaturation", setOf("net.minecraft.entity.player.HungerManager"), setOf(1)),
        MethodRenameRule("getOrDefault", "getTexture", setOf("net.minecraft.client.texture.TextureManager"), setOf(2)),
        MethodRenameRule("getMissingSpriteTexture", "getTexture", setOf("net.minecraft.client.texture.MissingSprite"), setOf(0)),
        MethodRenameRule("tuple", "composite", setOf("net.minecraft.network.codec.PacketCodec")),
        MethodRenameRule("visitFormatted", "iterateFormatted", setOf("net.minecraft.text.TextVisitFactory")),
        MethodRenameRule("getWidth", "width", setOf("net.minecraft.client.font.TextRenderer"), setOf(1)),
        MethodRenameRule("getId", "type", setOf("net.minecraft.network.packet.CustomPayload"), setOf(0)),
        MethodRenameRule("codecOf", "codec", setOf("net.minecraft.network.packet.CustomPayload"), setOf(2)),
        MethodRenameRule("getOperatingSystem", "getPlatform", setOf("net.minecraft.util.Util"), setOf(0)),
        MethodRenameRule("open", "openFile", setOf("net.minecraft.util.Util.OperatingSystem", "net.minecraft.util.Util\$OperatingSystem", "net.minecraft.util.Util.OS", "net.minecraft.util.Util\$OS"), setOf(1)),
        MethodRenameRule("of", "nullToEmpty", setOf("net.minecraft.text.Text"), setOf(1)),
        MethodRenameRule("id", "location", setOf("net.minecraft.registry.tag.TagKey"), setOf(0)),
        MethodRenameRule("getRawId", "getId", setOf("net.minecraft.util.collection.IndexedIterable", "net.minecraft.registry.Registry"), setOf(1)),
        MethodRenameRule("getSectionCoord", "blockToSectionCoord", setOf("net.minecraft.util.math.ChunkSectionPos"), setOf(1)),
        MethodRenameRule("reload", "onResourceManagerReload", setOf("net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener", "net.minecraft.resource.SynchronousResourceReloadListener"), setOf(1)),
        MethodRenameRule("create", "readMetaAndCreate", setOf("net.minecraft.resource.ResourcePackProfile"), setOf(4)),
        MethodRenameRule("displayName", "title", setOf("net.minecraft.item.ItemGroup.Builder"), setOf(1)),
        MethodRenameRule("entries", "displayItems", setOf("net.minecraft.item.ItemGroup.Builder"), setOf(1)),
        MethodRenameRule("add", "accept", setOf("net.minecraft.item.ItemGroup.Entries"), setOf(1, 2)),
        MethodRenameRule("getWrapperOrThrow", "lookupOrThrow", setOf("net.minecraft.registry.RegistryWrapper.WrapperLookup"), setOf(1)),
        MethodRenameRule("getOptionalWrapper", "lookup", setOf("net.minecraft.registry.RegistryWrapper.WrapperLookup"), setOf(1)),
        MethodRenameRule("create", "of", setOf("net.minecraft.block.AbstractBlock.Settings"), setOf(0)),
        MethodRenameRule("getCutout", "cutout", setOf("net.minecraft.client.render.RenderLayer"), setOf(0)),
        MethodRenameRule("getCutoutMipped", "cutoutMipped", setOf("net.minecraft.client.render.RenderLayer"), setOf(0)),
        MethodRenameRule("isClient", "isClientSide", setOf("net.minecraft.world.World"), setOf(0)),
        MethodRenameRule("getAttackCooldownProgress", "getAttackStrengthScale", setOf("net.minecraft.entity.player.PlayerEntity"), setOf(1)),
        MethodRenameRule("hasPermissionLevel", "hasPermission", setOf("net.minecraft.server.command.ServerCommandSource"), setOf(1)),
        MethodRenameRule("getWorld", "getLevel", setOf("net.minecraft.server.command.ServerCommandSource"), setOf(0)),
        MethodRenameRule("nextBetween", "nextInt", setOf("net.minecraft.util.math.MathHelper"), setOf(3)),
        MethodRenameRule("getOps", "createSerializationContext", setOf("net.minecraft.registry.DynamicRegistryManager", "net.minecraft.registry.RegistryWrapper.WrapperLookup"), setOf(1)),
        MethodRenameRule("getRegistryManager", "registryAccess", setOf("net.minecraft.entity.Entity", "net.minecraft.world.World"), setOf(0)),
        MethodRenameRule("getUuid", "getUUID", setOf("net.minecraft.entity.Entity"), setOf(0)),
        MethodRenameRule("sendMessage", "displayClientMessage", setOf("net.minecraft.entity.player.PlayerEntity", "net.minecraft.client.network.ClientPlayerEntity", "net.minecraft.server.network.ServerPlayerEntity"), setOf(2)),
        MethodRenameRule("registerListener", "addListener", setOf("net.minecraft.client.sound.SoundManager"), setOf(1)),
        MethodRenameRule("getInputStream", "open", setOf("net.minecraft.resource.Resource"), setOf(0)),
        MethodRenameRule("withUnderline", "withUnderlined", setOf("net.minecraft.text.Style"), setOf(1)),
    )

    private val fieldRenameRules = listOf(
        FieldRenameRule("inGameHud", "gui", setOf("net.minecraft.client.MinecraftClient")),
        FieldRenameRule("IS_SYSTEM_MAC", "ON_OSX", setOf("net.minecraft.client.MinecraftClient")),
        FieldRenameRule("NATURAL_REGENERATION", "RULE_NATURAL_REGENERATION", setOf("net.minecraft.world.GameRules")),
        FieldRenameRule("client", "minecraft", setOf("net.minecraft.client.gui.screen.Screen", "net.minecraft.client.network.ClientCommonNetworkHandler")),
        FieldRenameRule("textRenderer", "font", setOf("net.minecraft.client.gui.screen.Screen")),
        FieldRenameRule("itemAge", "age", setOf("net.minecraft.entity.ItemEntity")),
        FieldRenameRule("matrices", "pose", setOf("net.minecraft.client.gui.DrawContext")),
    )

    private val overrideRenameRules = listOf(
        OverrideRenameRule("getId", "type", setOf("net.minecraft.network.packet.CustomPayload"), 0),
        OverrideRenameRule("drawItems", "renderImage", setOf("net.minecraft.client.gui.tooltip.TooltipComponent"), 4),
        OverrideRenameRule("reload", "onResourceManagerReload", setOf("net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener", "net.minecraft.resource.SynchronousResourceReloadListener"), 1),
        OverrideRenameRule("getContent", "getContents", setOf("net.minecraft.text.Text"), 0),
        OverrideRenameRule("asOrderedText", "getVisualOrderText", setOf("net.minecraft.text.Text"), 0),
    )

    private val mixinTargetMethodRenames = listOf(
        Triple("net.minecraft.client.gui.hud.DebugHud", "getLeftText", "getGameInformation"),
        Triple("net.minecraft.client.gui.hud.InGameHud", "renderStatusBars", "renderPlayerHealth"),
        Triple("net.minecraft.client.gui.hud.InGameHud", "renderHealthBar", "renderHearts"),
        Triple("net.minecraft.server.PlayerManager", "onPlayerConnect", "placeNewPlayer"),
        Triple("net.minecraft.item.ItemStack", "getTooltip(", "getTooltipLines("),
        Triple("net.minecraft.item.ItemStack", "getTooltip", "getTooltipLines"),
        Triple("net.minecraft.client.gui.tooltip.TooltipComponent", "of(", "create("),
        Triple("net.minecraft.util.Util", "getMainWorkerExecutor", "backgroundExecutor"),
        Triple("net.minecraft.util.Util", "getIoWorkerExecutor", "ioPool"),
    )

    private val mixinMethodTargetAnnotations = setOf(
        "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable",
        "ModifyConstant", "ModifyExpressionValue", "ModifyReturnValue", "ModifyReceiver",
        "WrapOperation", "WrapWithCondition", "WrapMethod",
    )

    private val mixinAnnotationNames = mixinMethodTargetAnnotations + setOf(
        "At", "Slice", "Accessor", "Invoker",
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
        if (sdk.deferFlush) sdk.resetProjectState(root)
        val info = Fabric2612ProjectLayout.inspect(root, sdk)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val accepted = mutableListOf<String>()
        val localWrites = linkedMapOf<Path, String>()

        if (info.mappingMode == Fabric2612ProjectLayout.MappingMode.AMBIGUOUS) {
            refusals.add(RuleRefusal("fabric.h2.yarn-to-official-class", root.resolve("build.gradle"), 1, "Ambiguous mapping mode: both Yarn and Official declared."))
            sdk.commitStagedPass(root, emptyMap(), emptySet(), passHasRefusals = true, write = write)
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }
        if (info.mappingMode == Fabric2612ProjectLayout.MappingMode.OFFICIAL) {
            return PassResult(
                name, emptyList(),
                notes = listOf(ReportNote("Mappings", "Input uses Official Mojang mappings; Yarn->Official pass is a clean no-op.")),
                registeredRuleIds = registeredRuleIds,
            )
        }

        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        val sourceSolver = sdk.createSourceSolver(info)
        if (sourceSolver != null) parserCfg.setSymbolResolver(JavaSymbolSolver(sourceSolver))
        val parser = JavaParser(parserCfg)

        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in info.allJavaFiles) {
            val result = parser.parse(sdk.readText(root, file))
            if (!result.isSuccessful || result.result.isEmpty) {
                val msg = result.problems.joinToString("; ") { it.message }
                refusals.add(RuleRefusal("fabric.h2.yarn-to-official-class", file, 1, "Failed to parse Java AST: $msg"))
                continue
            }
            parsed[file] = result.result.get()
        }

        val allTypes = Fabric2612AstResolver.collectProjectTypes(parsed)
        val rawMap = if (mappings.isLoaded) mappings.yarnToOfficialClass + curatedCoreTypes else curatedCoreTypes
        val fullMap = buildMap<String, String> {
            for ((k, v) in rawMap) {
                val dk = k.replace('$', '.')
                val dv = v.replace('$', '.')
                put(dk, dv)
            }
        }
        val knownYarnTypes = buildSet {
            addAll(fullMap.keys)
            addAll(fullMap.values)
            addAll(Fabric2612AstResolver.YARN_HIERARCHY.keys)
            addAll(Fabric2612AstResolver.YARN_METHOD_RETURNS.keys.map { it.first })
            addAll(Fabric2612AstResolver.YARN_FIELD_TYPES.keys.map { it.first })
        }
        val curatedInternal = linkedMapOf<String, String>()
        val descMap = linkedMapOf<String, String>()
        for ((y, o) in curatedCoreTypes) {
            val yi = y.replace('.', '/')
            val oi = o.replace('.', '/')
            if (yi != oi) {
                curatedInternal[yi] = oi
                descMap["L$yi;"] = "L$oi;"
            }
        }
        val descRx = Regex(descMap.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) })

        // Project-wide two-phase Yarn -> Official migration:
        // Phase 1 resolves ALL member/override renames across ALL files while every CompilationUnit in `parsed`
        // still has pure unmodified Yarn 1.21.1 types & imports (prevents cross-file type-name skew when
        // File A's static field type is queried while migrating File B!).
        // Phase 2 applies member renames, mixin renames, type reference rewrites, and import updates.
        data class PlannedFileWork(
            val file: Path,
            val cu: CompilationUnit,
            val resolver: Fabric2612AstResolver,
            val importedTargets: Set<String>,
            val wildcardImportReplacements: Map<com.github.javaparser.ast.ImportDeclaration, Set<String>>,
            val methodRenames: List<Pair<MethodCallExpr, String>>,
            val methodRefRenames: List<Pair<MethodReferenceExpr, String>>,
            val fieldRenames: List<Pair<FieldAccessExpr, String>>,
            val inheritedNameRenames: List<Pair<NameExpr, String>>,
            val overrideRenames: List<Pair<MethodDeclaration, String>>,
        )
        val plannedFiles = mutableListOf<PlannedFileWork>()

        for ((file, cu) in parsed) {
            val resolver = Fabric2612AstResolver(
                cu = cu,
                allTypes = allTypes,
                knownMethodReturnTypes = Fabric2612AstResolver.YARN_METHOD_RETURNS,
                knownFieldTypes = Fabric2612AstResolver.YARN_FIELD_TYPES,
                hierarchyParents = Fabric2612AstResolver.YARN_HIERARCHY,
                symbolSolverActive = sourceSolver != null,
                knownTypeFqns = knownYarnTypes,
                typeSolver = sourceSolver,
                mappings = mappings,
            )

            // Collect which Official target FQNs will be imported after Step 6 so Step 5 knows when simple names are safe.
            // Also expand ANY Yarn wildcard import (e.g. import net.minecraft.block.*; import net.minecraft.item.*;) to
            // the exact Official top-level/target classes actually referenced in this CompilationUnit.
            val importedTargets = linkedSetOf<String>()
            val yarnWildcardImports = cu.imports.filter { imp ->
                !imp.isStatic && imp.isAsterisk && (imp.nameAsString.startsWith("net.minecraft.") || imp.nameAsString.startsWith("com.mojang."))
            }
            val wildcardImportReplacements = linkedMapOf<com.github.javaparser.ast.ImportDeclaration, MutableSet<String>>()
            for (wImp in yarnWildcardImports) {
                wildcardImportReplacements[wImp] = linkedSetOf()
            }
            if (yarnWildcardImports.isNotEmpty()) {
                val referencedYarnFqns = linkedSetOf<String>()
                for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                    resolver.resolveTypeFqn(t)?.replace('$', '.')?.let { referencedYarnFqns.add(it) }
                }
                for (ne in cu.findAll(NameExpr::class.java)) {
                    resolver.resolveStaticTypeExpr(ne)?.replace('$', '.')?.let { referencedYarnFqns.add(it) }
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                    resolver.resolveStaticTypeExpr(fa)?.replace('$', '.')?.let { referencedYarnFqns.add(it) }
                }
                for (yFqn in referencedYarnFqns) {
                    val mapped = fullMap[yFqn] ?: continue
                    for (wImp in yarnWildcardImports) {
                        val pkgPrefix = "${wImp.nameAsString}."
                        if (yFqn.startsWith(pkgPrefix)) {
                            // Import the mapped class (and if it's a nested class whose outer was also in pkgPrefix, import outer too)
                            val rem = yFqn.removePrefix(pkgPrefix)
                            if ('.' in rem) {
                                val outerYarn = "$pkgPrefix${rem.substringBefore('.')}"
                                val outerOff = fullMap[outerYarn]
                                if (outerOff != null) {
                                    wildcardImportReplacements.getValue(wImp).add(outerOff)
                                    importedTargets.add(outerOff)
                                }
                            }
                            wildcardImportReplacements.getValue(wImp).add(mapped)
                            importedTargets.add(mapped)
                        }
                    }
                }
            }
            val cuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val collidingSimpleNames = buildSet {
                for (td in cu.types) add(td.nameAsString)
                for (f in allTypes.keys) {
                    val pkg = f.substringBeforeLast('.', "")
                    if (pkg == cuPkg) add(f.substringAfterLast('.'))
                }
            }
            fun isImportSafe(targetFqn: String): Boolean {
                val targetPkg = targetFqn.substringBeforeLast('.', "")
                if (targetPkg == cuPkg) return true
                return targetFqn.substringAfterLast('.') !in collidingSimpleNames
            }
            for (imp in cu.imports) {
                if (imp.isStatic) continue
                val fqn = imp.nameAsString
                if (imp.isAsterisk && fqn == "net.minecraft.text") {
                    for (t in listOf(
                        "net.minecraft.network.chat.contents.PlainTextContents",
                        "net.minecraft.util.FormattedCharSequence",
                        "net.minecraft.util.FormattedCharSink",
                    )) {
                        if (isImportSafe(t)) importedTargets.add(t)
                    }
                    for ((y, o) in curatedCoreTypes) {
                        val t = o.replace('$', '.')
                        if (y.startsWith("net.minecraft.text.") && isImportSafe(t)) importedTargets.add(t)
                    }
                } else if (!imp.isAsterisk) {
                    val mapped = fullMap[fqn]
                    if (mapped != null) {
                        if (isImportSafe(mapped)) importedTargets.add(mapped)
                    } else importedTargets.add(fqn)
                }
            }

            // 1. Resolve MethodCallExpr & MethodReferenceExpr renames against pure unmodified Yarn 1.21.1 project AST
            val pendingMethodRenames = mutableListOf<Pair<MethodCallExpr, String>>()
            val pendingMethodRefRenames = mutableListOf<Pair<MethodReferenceExpr, String>>()
            val pendingFieldRenames = mutableListOf<Pair<FieldAccessExpr, String>>()
            val pendingInheritedNameRenames = mutableListOf<Pair<NameExpr, String>>()
            val pendingOverrideRenames = mutableListOf<Pair<MethodDeclaration, String>>()
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                val scopeOpt = mc.scope
                val ownerFqn = if (scopeOpt.isPresent) {
                    resolver.resolveExprType(scopeOpt.get())
                } else {
                    val td = mc.findAncestor(TypeDeclaration::class.java).orElse(null)
                    if (td != null) resolver.resolveMixinTargets(td).firstOrNull() ?: resolver.resolveTypeName(td.nameAsString) else null
                } ?: continue
                var matched: String? = null
                for (rule in methodRenameRules) {
                    if (mc.nameAsString != rule.yarnName) continue
                    if (rule.arities.isNotEmpty() && mc.arguments.size !in rule.arities) continue
                    if (rule.requiredArgPrefix != null) {
                        val firstArg = mc.arguments.firstOrNull()?.toString() ?: continue
                        if (!firstArg.startsWith(rule.requiredArgPrefix)) continue
                    }
                    if (resolver.isSubtypeOrEqual(ownerFqn, rule.owners)) {
                        matched = rule.officialName
                        break
                    }
                }
                if (matched == null && mappings.isLoaded) {
                    val cleanOwner = Fabric2612AstResolver.stripGenerics(ownerFqn).replace('$', '.')
                    val parents = resolver.superTypesOf(cleanOwner)
                    val isMcOwned = cleanOwner.startsWith("net.minecraft.") ||
                        cleanOwner.startsWith("com.mojang.") ||
                        parents.any { it.startsWith("net.minecraft.") || it.startsWith("com.mojang.") }
                    if (isMcOwned) {
                        val argTypes = mc.arguments.map { resolver.resolveExprType(it) }
                        matched = mappings.lookupMethod(
                            ownerFqn = cleanOwner,
                            yarnMethodName = mc.nameAsString,
                            arity = mc.arguments.size,
                            parentsOf = { resolver.superTypesOf(it) },
                            argTypes = argTypes,
                            isSubtypeOf = { sub, sup -> resolver.isSubtypeOrEqual(sub, setOf(sup)) },
                        )
                        // Disambiguate Yarn Registry.getEntry(RegistryKey/Identifier/int) -> getHolder(...)
                        // when arg is Optional<RegistryKey>.get() whose generic T isn't resolved by erased lookup
                        if (matched == null && mc.nameAsString == "getEntry" && mc.arguments.size == 1 &&
                            resolver.isSubtypeOrEqual(cleanOwner, setOf("net.minecraft.registry.Registry"))
                        ) {
                            val arg0 = mc.getArgument(0)
                            val argType0 = argTypes[0]?.replace('$', '.')
                            val isKeyLookup = argType0 in setOf("net.minecraft.registry.RegistryKey", "net.minecraft.util.Identifier", "int", "java.lang.Integer") ||
                                (arg0 is MethodCallExpr && arg0.nameAsString == "get" && arg0.arguments.isEmpty() &&
                                    arg0.scope.map { sc ->
                                        (sc is MethodCallExpr && sc.nameAsString == "getKey" && sc.arguments.size == 1) ||
                                            sc.toString().contains("getKey(") ||
                                            isOptionalOfRegistryKey(sc, cu)
                                    }.orElse(false))
                            if (isKeyLookup) matched = "getHolder"
                        }
                    }
                }
                if (matched != null && matched != mc.nameAsString) {
                    pendingMethodRenames.add(mc to matched)
                }
            }

            // 1b. Resolve MethodReferenceExpr renames (e.g., Registries.ENTITY_TYPE::getRawId -> ::getId)
            for (mr in cu.findAll(MethodReferenceExpr::class.java).toList()) {
                val id = mr.identifier
                if (id == "new") continue
                val ownerFqn = resolver.resolveExprType(mr.scope) ?: continue
                var matched: String? = null
                val matchingRules = methodRenameRules.filter { rule ->
                    rule.yarnName == id && rule.requiredArgPrefix == null && resolver.isSubtypeOrEqual(ownerFqn, rule.owners)
                }.map { it.officialName }.distinct()
                if (matchingRules.size == 1) matched = matchingRules.single()
                if (matched == null && mappings.isLoaded) {
                    val cleanOwner = Fabric2612AstResolver.stripGenerics(ownerFqn).replace('$', '.')
                    val parents = resolver.superTypesOf(cleanOwner)
                    val isMcOwned = cleanOwner.startsWith("net.minecraft.") ||
                        cleanOwner.startsWith("com.mojang.") ||
                        parents.any { it.startsWith("net.minecraft.") || it.startsWith("com.mojang.") }
                    if (isMcOwned) {
                        matched = mappings.lookupMethodNameUnambiguous(cleanOwner, id) { resolver.superTypesOf(it) }
                    }
                }
                if (matched != null && matched != id) {
                    pendingMethodRefRenames.add(mr to matched)
                }
            }

            // 2. Resolve FieldAccessExpr renames (strictly respecting own-field shadowing!)
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                val ownerFqn = resolver.resolveExprType(fa.scope) ?: continue
                val cleanOwner = Fabric2612AstResolver.stripGenerics(ownerFqn).replace('$', '.')
                // If a project subclass declares its OWN field with this name (e.g. TransparentTextField.textRenderer),
                // NEVER rename it to a superclass MC field (e.g. EditBox.font which may even be private!).
                if (resolver.declaresOwnField(cleanOwner, fa.nameAsString)) continue
                var matched: String? = null
                for (rule in fieldRenameRules) {
                    if (fa.nameAsString == rule.yarnName && resolver.isSubtypeOrEqual(ownerFqn, rule.owners)) {
                        matched = rule.officialName
                        break
                    }
                }
                if (matched == null && mappings.isLoaded) {
                    val parents = resolver.superTypesOf(cleanOwner)
                    val isMcOwned = cleanOwner.startsWith("net.minecraft.") ||
                        cleanOwner.startsWith("com.mojang.") ||
                        parents.any { it.startsWith("net.minecraft.") || it.startsWith("com.mojang.") }
                    if (isMcOwned) {
                        matched = mappings.lookupField(cleanOwner, fa.nameAsString) { resolver.superTypesOf(it) }
                    }
                }
                if (matched != null && matched != fa.nameAsString) {
                    pendingFieldRenames.add(fa to matched)
                }
            }

            // 2b. Resolve unqualified inherited MC field NameExprs (e.g., `client`, `textRenderer` inside Screen subclasses),
            //     strictly excluding local variables, parameters, own declared fields, and static type references!
            for (ne in cu.findAll(NameExpr::class.java).toList()) {
                val name = ne.nameAsString
                if (resolver.isLocalOrParamOrOwnField(ne, name)) continue
                if (resolver.isStaticTypeRef(ne)) continue
                var matched: String? = null
                for (encOwner in resolver.enclosingClassChain(ne)) {
                    if (resolver.declaresOwnField(encOwner, name)) break
                    for (rule in fieldRenameRules) {
                        if (name == rule.yarnName && resolver.isSubtypeOrEqual(encOwner, rule.owners)) {
                            matched = rule.officialName
                            break
                        }
                    }
                    if (matched == null && mappings.isLoaded) {
                        val parents = resolver.superTypesOf(encOwner)
                        val isMcOwned = encOwner.startsWith("net.minecraft.") ||
                            encOwner.startsWith("com.mojang.") ||
                            parents.any { it.startsWith("net.minecraft.") || it.startsWith("com.mojang.") }
                        if (isMcOwned) {
                            matched = mappings.lookupField(encOwner, name) { resolver.superTypesOf(it) }
                        }
                    }
                    if (matched != null) break
                }
                if (matched != null && matched != name) {
                    pendingInheritedNameRenames.add(ne to matched)
                }
            }

            // 2c. Resolve Override MethodDeclaration renames gated strictly by proven superclass/interface
            for (md in cu.findAll(MethodDeclaration::class.java).toList()) {
                val td = md.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                var matched: String? = null
                for (rule in overrideRenameRules) {
                    if (md.nameAsString == rule.yarnName && md.parameters.size == rule.arity && resolver.hasSuperType(td, rule.superTypes)) {
                        matched = rule.officialName
                        break
                    }
                }
                if (matched == null && mappings.isLoaded && md.annotations.any { it.nameAsString.substringAfterLast('.') == "Override" }) {
                    val tdFqn = resolver.resolveTypeName(td.nameAsString, td)
                    if (tdFqn != null) {
                        val mcParents = resolver.superTypesOf(tdFqn).filter {
                            it.startsWith("net.minecraft.") || it.startsWith("com.mojang.")
                        }
                        val found = mcParents.mapNotNull { sup ->
                            mappings.lookupMethod(sup, md.nameAsString, md.parameters.size) { resolver.superTypesOf(it) }
                        }.distinct()
                        if (found.size == 1) matched = found.single()
                    }
                }
                if (matched != null && matched != md.nameAsString) {
                    pendingOverrideRenames.add(md to matched)
                }
            }

            plannedFiles.add(
                PlannedFileWork(
                    file, cu, resolver, importedTargets, wildcardImportReplacements,
                    pendingMethodRenames, pendingMethodRefRenames, pendingFieldRenames, pendingInheritedNameRenames, pendingOverrideRenames,
                )
            )
        }

        // Phase 2: apply all planned member renames, mixin rewrites, type rewrites, and import updates
        for (plan in plannedFiles) {
            val file = plan.file
            val cu = plan.cu
            val resolver = plan.resolver
            var fileChanged = false

            // 3. Apply resolved method, method-ref, field & override renames
            for ((mc, officialName) in plan.methodRenames) {
                mc.setName(officialName)
                fileChanged = true
                accepted.add("fabric.h2.yarn-to-official-member")
            }
            for ((mr, officialName) in plan.methodRefRenames) {
                mr.setIdentifier(officialName)
                fileChanged = true
                accepted.add("fabric.h2.yarn-to-official-member")
            }
            for ((fa, officialName) in plan.fieldRenames) {
                fa.setName(officialName)
                fileChanged = true
                accepted.add("fabric.h2.yarn-to-official-member")
            }
            for ((ne, officialName) in plan.inheritedNameRenames) {
                ne.setName(officialName)
                fileChanged = true
                accepted.add("fabric.h2.yarn-to-official-member")
            }
            for ((md, officialName) in plan.overrideRenames) {
                md.setName(officialName)
                fileChanged = true
                accepted.add("fabric.h2.yarn-to-official-member")
            }

            // 4. Mixin annotation string literals & verified @Shadow member renames ONLY inside proven @Mixin types
            val utilShadowFields = mapOf(
                "MAIN_WORKER_EXECUTOR" to "BACKGROUND_EXECUTOR",
                "IO_WORKER_EXECUTOR" to "IO_POOL",
            )
            val utilShadowMethods = mapOf(
                "uncaughtExceptionHandler" to "onThreadException",
            )
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val mixinTargets = resolver.resolveMixinTargets(td)
                if (mixinTargets.isEmpty()) continue
                val renamedShadowFields = linkedMapOf<String, String>()
                val renamedShadowMethods = linkedMapOf<String, String>()
                for (fd in td.members.filterIsInstance<com.github.javaparser.ast.body.FieldDeclaration>()) {
                    if (fd.annotations.none { it.nameAsString.substringAfterLast('.') == "Shadow" }) continue
                    for (v in fd.variables) {
                        val oldName = v.nameAsString
                        val mappedNames = mixinTargets.mapNotNull { tgt ->
                            (if (tgt == "net.minecraft.util.Util") utilShadowFields[oldName] else null)
                                ?: fieldRenameRules.firstOrNull { it.yarnName == oldName && resolver.isSubtypeOrEqual(tgt, it.owners) }?.officialName
                                ?: if (mappings.isLoaded) mappings.lookupField(tgt, oldName) { resolver.superTypesOf(it) } else null
                        }.distinct()
                        val newName = mappedNames.singleOrNull()?.takeIf { it != oldName } ?: continue
                        renamedShadowFields[oldName] = newName
                        v.setName(newName)
                        fileChanged = true
                        accepted.add("fabric.h2.yarn-to-official-member")
                    }
                }
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    if (md.annotations.none { it.nameAsString.substringAfterLast('.') == "Shadow" }) continue
                    val oldName = md.nameAsString
                    val mappedNames = mixinTargets.mapNotNull { tgt ->
                        (if (tgt == "net.minecraft.util.Util") utilShadowMethods[oldName] else null)
                            ?: methodRenameRules.firstOrNull { it.yarnName == oldName && (it.arities.isEmpty() || md.parameters.size in it.arities) && resolver.isSubtypeOrEqual(tgt, it.owners) }?.officialName
                            ?: if (mappings.isLoaded) mappings.lookupMethod(tgt, oldName, md.parameters.size) { resolver.superTypesOf(it) } else null
                    }.distinct()
                    val newName = mappedNames.singleOrNull()?.takeIf { it != oldName } ?: continue
                    renamedShadowMethods[oldName] = newName
                    md.setName(newName)
                    fileChanged = true
                    accepted.add("fabric.h2.yarn-to-official-member")
                }
                if (renamedShadowFields.isNotEmpty()) {
                    for (ne in td.findAll(NameExpr::class.java)) {
                        val repl = renamedShadowFields[ne.nameAsString] ?: continue
                        // Skip local variables / parameters with the same name
                        val enclCallable = ne.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
                        if (enclCallable != null && enclCallable.parameters.any { it.nameAsString == ne.nameAsString }) continue
                        ne.setName(repl)
                        fileChanged = true
                    }
                    for (fa in td.findAll(FieldAccessExpr::class.java)) {
                        if (fa.scope is com.github.javaparser.ast.expr.ThisExpr) {
                            val repl = renamedShadowFields[fa.nameAsString] ?: continue
                            fa.setName(repl)
                            fileChanged = true
                        }
                    }
                }
                if (renamedShadowMethods.isNotEmpty()) {
                    for (mc in td.findAll(MethodCallExpr::class.java)) {
                        if (mc.scope.isEmpty || mc.scope.orElse(null) is com.github.javaparser.ast.expr.ThisExpr) {
                            val repl = renamedShadowMethods[mc.nameAsString] ?: continue
                            mc.setName(repl)
                            fileChanged = true
                        }
                    }
                    for (mr in td.findAll(MethodReferenceExpr::class.java)) {
                        val repl = renamedShadowMethods[mr.identifier] ?: continue
                        mr.setIdentifier(repl)
                        fileChanged = true
                    }
                }
                val alreadyRemappedAnns = mutableSetOf<AnnotationExpr>()
                for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                    for (ann in md.annotations.toList()) {
                        val annSimple = ann.nameAsString.substringAfterLast('.')
                        if (annSimple != "Accessor" && annSimple != "Invoker") continue
                        val isBare = ann is com.github.javaparser.ast.expr.MarkerAnnotationExpr ||
                            (ann is com.github.javaparser.ast.expr.NormalAnnotationExpr && ann.pairs.isEmpty())
                        if (!isBare) continue
                        val mName = md.nameAsString
                        val inferred = if (annSimple == "Accessor") {
                            inferMixinAccessorFieldName(mName)
                        } else {
                            inferMixinInvokerMethodName(mName)
                        } ?: continue
                        val mappedNames = mixinTargets.mapNotNull { tgt ->
                            if (annSimple == "Accessor") {
                                fieldRenameRules.firstOrNull { it.yarnName == inferred && resolver.isSubtypeOrEqual(tgt, it.owners) }?.officialName
                                    ?: if (mappings.isLoaded) mappings.lookupField(tgt, inferred) { resolver.superTypesOf(it) } else null
                            } else {
                                methodRenameRules.firstOrNull { it.yarnName == inferred && (it.arities.isEmpty() || md.parameters.size in it.arities) && resolver.isSubtypeOrEqual(tgt, it.owners) }?.officialName
                                    ?: if (mappings.isLoaded) mappings.lookupMethod(tgt, inferred, md.parameters.size) { resolver.superTypesOf(it) } else null
                            }
                        }.distinct()
                        if (mappedNames.size == 1 && mappedNames.single() != inferred) {
                            val replAnn = com.github.javaparser.ast.expr.SingleMemberAnnotationExpr(ann.name.clone(), StringLiteralExpr(mappedNames.single()))
                            ann.replace(replAnn)
                            alreadyRemappedAnns.add(replAnn)
                            fileChanged = true
                            accepted.add("fabric.h2.yarn-to-official-member")
                        }
                    }
                }
                fun evalConstStringConcat(expr: com.github.javaparser.ast.expr.Expression): String? = when (expr) {
                    is StringLiteralExpr -> expr.value
                    is com.github.javaparser.ast.expr.EnclosedExpr -> evalConstStringConcat(expr.inner)
                    is com.github.javaparser.ast.expr.BinaryExpr -> if (expr.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.PLUS) {
                        val l = evalConstStringConcat(expr.left)
                        val r = evalConstStringConcat(expr.right)
                        if (l != null && r != null) l + r else null
                    } else null
                    else -> null
                }
                for (ann in td.findAll(AnnotationExpr::class.java)) {
                    if (ann in alreadyRemappedAnns) continue
                    val annSimple = ann.nameAsString.substringAfterLast('.')
                    if (annSimple !in mixinAnnotationNames) continue
                    // Fold compile-time string concatenations ("Lfoo;" + "bar:Lb;") inside Mixin annotation attributes
                    // so full owner+member descriptors remap cleanly in one piece.
                    for (be in ann.findAll(com.github.javaparser.ast.expr.BinaryExpr::class.java).toList()) {
                        if (be.parentNode.orElse(null) is com.github.javaparser.ast.expr.BinaryExpr) continue
                        val folded = evalConstStringConcat(be) ?: continue
                        if (folded.contains("Lnet/minecraft/") || folded.contains("Lcom/mojang/")) {
                            be.replace(StringLiteralExpr(folded))
                            fileChanged = true
                        }
                    }
                    for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                        val origV = lit.value
                        val pairName = lit.findAncestor(com.github.javaparser.ast.expr.MemberValuePair::class.java)
                            .map { it.nameAsString }.orElse(null)
                        val isAccessor = annSimple == "Accessor" && (pairName == null || pairName == "value")
                        val isMethodAttr = (annSimple == "Invoker" && (pairName == null || pairName == "value")) ||
                            (annSimple in mixinMethodTargetAnnotations && pairName == "method")
                        var v = if (mappings.isLoaded) {
                            mappings.remapMixinTargetString(
                                raw = origV,
                                mixinTargetsDot = mixinTargets,
                                isAccessor = isAccessor,
                                isMethodAttr = isMethodAttr,
                                parentsOf = { resolver.superTypesOf(it) },
                                fallbackClassInternal = curatedInternal,
                                declaredMethodDescsOf = { tgt, mName ->
                                    resolver.declaredMethodDescriptorsOn(tgt, mName) { mappings.dotToYarnInternal(it) }
                                },
                            )
                        } else {
                            descRx.replace(origV) { m -> descMap[m.value] ?: m.value }
                        }
                        if (v.substringBefore('(') == origV.substringBefore('(')) {
                            for ((targetFqn, oldName, newName) in mixinTargetMethodRenames) {
                                if (targetFqn in mixinTargets) {
                                    if (oldName.endsWith("(")) {
                                        if (v.startsWith(oldName)) v = newName + v.substring(oldName.length)
                                    } else if (v == oldName) {
                                        v = newName
                                    }
                                }
                            }
                        }
                        if (v != origV) {
                            lit.setString(v)
                            fileChanged = true
                            accepted.add("fabric.h2.yarn-to-official-member")
                        }
                    }
                }
            }

            // 5. Rewrite ALL resolved Yarn type/static-type references atomically in one bottom-up pass
            //    (handles CustomPayload.Id -> CustomPacketPayload.Type without double-renaming, generic type args,
            //     both imported & unimported FQNs, JLS lexical shadowing, nested classes, and target-name collisions)
            if (resolver.rewriteTypeReferences(fullMap, plan.importedTargets) > 0) {
                fileChanged = true
            }

            // 6. Rewrite ImportDeclaration AST nodes (expand Yarn wildcards like net.minecraft.block.*, net.minecraft.item.*, net.minecraft.text.*, and remap static imports + static Yarn fields)
            val cuPkgForImports = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val collidingSimples = buildSet {
                for (td in cu.types) add(td.nameAsString)
                for (f in allTypes.keys) {
                    if (f.substringBeforeLast('.', "") == cuPkgForImports) add(f.substringAfterLast('.'))
                }
            }
            for (imp in cu.imports.toList()) {
                val fqn = imp.nameAsString
                if (imp.isStatic) {
                    if (imp.isAsterisk) {
                        val mapped = fullMap[fqn]
                        if (mapped != null && mapped != fqn) {
                            imp.setName(mapped)
                            fileChanged = true
                        }
                    } else if ('.' in fqn) {
                        val owner = fqn.substringBeforeLast('.')
                        val member = fqn.substringAfterLast('.')
                        val mappedOwner = fullMap[owner] ?: owner
                        val mappedMember = fieldRenameRules.firstOrNull {
                            it.yarnName == member && resolver.isSubtypeOrEqual(owner, it.owners)
                        }?.officialName
                            ?: (if (mappings.isLoaded) mappings.lookupField(owner, member) { resolver.superTypesOf(it) } else null)
                            ?: member
                        if (mappedOwner != owner || mappedMember != member) {
                            imp.setName("$mappedOwner.$mappedMember")
                            if (mappedMember != member) {
                                for (ne in cu.findAll(NameExpr::class.java).toList()) {
                                    if (ne.nameAsString == member && !resolver.isLocalOrParamOrOwnField(ne, member)) {
                                        ne.setName(mappedMember)
                                    }
                                }
                                accepted.add("fabric.h2.yarn-to-official-member")
                            }
                            fileChanged = true
                        }
                    }
                    continue
                }
                if (imp.isAsterisk && fqn == "net.minecraft.text") {
                    imp.setName("net.minecraft.network.chat")
                    for (t in listOf(
                        "net.minecraft.network.chat.contents.PlainTextContents",
                        "net.minecraft.util.FormattedCharSequence",
                        "net.minecraft.util.FormattedCharSink",
                    )) {
                        if (t.substringAfterLast('.') !in collidingSimples) cu.addImport(t)
                    }
                    fileChanged = true
                } else if (imp.isAsterisk && imp in plan.wildcardImportReplacements) {
                    val expanded = plan.wildcardImportReplacements.getValue(imp)
                    val pkgMoved = fullMap.entries.any { (y, o) -> y.startsWith("$fqn.") && o.substringBeforeLast('.') != fqn }
                    if (expanded.isNotEmpty() || pkgMoved) {
                        imp.remove()
                        for (targetFqn in expanded) {
                            val simple = targetFqn.substringAfterLast('.')
                            if (simple !in collidingSimples && cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == targetFqn }) {
                                cu.addImport(targetFqn)
                            }
                        }
                        fileChanged = true
                    }
                } else if (!imp.isAsterisk) {
                    val mapped = fullMap[fqn]
                    if (mapped != null && mapped != fqn) {
                        val simple = mapped.substringAfterLast('.')
                        val targetPkg = mapped.substringBeforeLast('.', "")
                        if (targetPkg != cuPkgForImports && simple in collidingSimples) {
                            imp.remove()
                        } else if (cu.imports.any { !it.isStatic && !it.isAsterisk && it !== imp && it.nameAsString == mapped }) {
                            imp.remove()
                        } else {
                            imp.setName(mapped)
                        }
                        fileChanged = true
                    }
                }
            }

            if (fileChanged) {
                changes.add(Change(file, 1, "Normalize Yarn 1.21.1 symbols to Official 1.21.1 (AST + symbol ownership)", "Yarn 1.21.1", "Official 1.21.1", Confidence.HIGH, "fabric.h2.yarn-to-official-class"))
                accepted.add("fabric.h2.yarn-to-official-class")
                localWrites[file] = cu.toString()
            }
        }
        sdk.commitStagedPass(root, localWrites, emptySet(), refusals.isNotEmpty(), write)
        return PassResult(name, changes, refusals = refusals, acceptedMatches = accepted, registeredRuleIds = registeredRuleIds)
    }

    private fun inferMixinAccessorFieldName(methodName: String): String? {
        val stripped = when {
            methodName.startsWith("get") && methodName.length > 3 && methodName[3].isUpperCase() -> methodName.substring(3)
            methodName.startsWith("set") && methodName.length > 3 && methodName[3].isUpperCase() -> methodName.substring(3)
            methodName.startsWith("is") && methodName.length > 2 && methodName[2].isUpperCase() -> methodName.substring(2)
            else -> return null
        }
        return stripped[0].lowercaseChar() + stripped.substring(1)
    }

    private fun inferMixinInvokerMethodName(methodName: String): String? {
        val stripped = when {
            methodName.startsWith("invoke") && methodName.length > 6 && methodName[6].isUpperCase() -> methodName.substring(6)
            methodName.startsWith("call") && methodName.length > 4 && methodName[4].isUpperCase() -> methodName.substring(4)
            else -> return null
        }
        return stripped[0].lowercaseChar() + stripped.substring(1)
    }

    private fun isOptionalOfRegistryKey(expr: com.github.javaparser.ast.expr.Expression, cu: CompilationUnit): Boolean {
        val name = (expr as? NameExpr)?.nameAsString ?: return false
        for (vd in cu.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)) {
            if (vd.nameAsString == name) {
                val ts = vd.typeAsString
                if (ts.contains("RegistryKey") || ts.contains("ResourceKey")) return true
            }
        }
        return false
    }
}
