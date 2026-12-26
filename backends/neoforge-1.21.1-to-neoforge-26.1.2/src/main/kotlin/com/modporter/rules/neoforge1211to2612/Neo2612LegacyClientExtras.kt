package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.BodyDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MarkerAnnotationExpr
import com.github.javaparser.ast.expr.MemberValuePair
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.stmt.ThrowStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.UnknownType
import com.github.javaparser.ast.type.VarType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.types.ResolvedReferenceType
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Generic 1.21.1 -> 26.1.2 client, texture, model, mixin, and world-reader contracts (zero reflection):
 * - ItemStack.ITEM_NON_AIR_CODEC -> Item.CODEC, ItemStack::getItemHolder / getItemHolder() -> typeHolder.
 * - ItemTransforms#hasTransform(ItemDisplayContext) and ItemOverride / ItemOverride.Deserializer.
 * - RenderTooltipEvent.Color listeners reading only base RenderTooltipEvent properties -> RenderTooltipEvent.Pre.
 * - Minecraft#getMobEffectTextures() & MobEffectTextureManager -> LegacyMobEffectTextures (Gui + AtlasIds.GUI).
 * - RenderSystem.runAsFancy(Runnable) -> LegacyRenderSystem.runAsFancy(Runnable).
 * - PostChain (4-arg 1.21.1 constructor) & RenderTarget#bindWrite/clear(boolean)/blitToScreen(int,int,boolean).
 * - MissingTextureAtlasSprite.getTexture(), TextureManager#getTexture(id, fallback), DynamicTexture#prepareImage,
 *   SimpleTexture#load(ResourceManager), and MetadataSectionSerializer implementations.
 * - Direct GUI quad helper classes (RenderSystem.setShaderTexture + private BufferUploader.drawWithShader helpers)
 *   and redundant RenderSystem GL state calls in migrated GUI / non-drawing Tesselator helpers.
 * - DebugPackets no-op compatibility facade.
 * - Non-Level LevelReader implementations: default environmentAttributes() & stale BlockAndTintGetter#getShade @Override.
 * - @Mixin(ItemBlockRenderTypes.class) getRenderLayer(FluidState) -> @Mixin(FluidRenderer.class) @ModifyExpressionValue.
 * - @Mixin(LevelRenderer.class): 1.21.1 renderLevel unused-param injections, Entity#getTeamColor redirect -> EntityRenderer,
 *   and obsolete renderSky getTimeOfDay redirect.
 * - Delegating RenderLevelStageEvent listeners (getStage / getPartialTick + concrete 26.1.2 sub-event forwarders).
 */
internal class Neo2612LegacyClientExtras(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val types: TypeSolver,
    private val mixins: Neo2612GeneratedMixins,
    private val onGuiQuadsUsed: () -> Unit = {},
    private val onShaderUsed: () -> Unit = {},
    private val onLightTextureUsed: () -> Unit = {},
    private val onVboAndSkyCloudsUsed: () -> Unit = {}
) {
    private val modId by lazy { Neo2612ModMetadata.supportOwner(project) ?: Neo2612Datagen().modId(project) }
    private val clientPkg by lazy { "com.modporter.generated.$modId.v2612.client" }
    private val modelPkg by lazy { "com.modporter.generated.$modId.v2612.client.model" }
    private val guiPkg by lazy { "com.modporter.generated.$modId.v2612.gui" }
    private val compatPkg by lazy { "com.modporter.generated.$modId.v2612.compat" }

    private data class MixinSyncedAttachment(
        val constName: String,
        val regPath: String,
        val valueTypeFqn: String,
        var defaultSupplierExpr: String,
        var serializerExpr: String
    )

    private var itemOverrideUsed = false
    private var mobEffectTexturesUsed = false
    private var renderSystemUsed = false
    private var renderSystemShaderUsed = false
    private var postChainUsed = false
    private var renderTargetUsed = false
    private var texturesUsed = false
    private var textureManagerAccessorUsed = false
    private var dynamicTextureInvokerUsed = false
    private var loadableSimpleTextureUsed = false
    private var loadableAbstractTextureUsed = false
    private var metadataSerializerUsed = false
    private var debugPacketsUsed = false
    private var fluidLayerBridgeUsed = false
    private var entityOutlineColorHookUsed = false
    private var entityValueIoUsed = false
    private var starBrightnessHookUsed = false
    private var cameraProjectionHookUsed = false
    private var serverEntityHelperUsed = false
    private var liquidBlockRendererUsed = false
    private var postEffectsUsed = false
    private var elytraRotationsUsed = false
    private var entityWalkDistUsed = false
    private val mixinSyncedAttachments = mutableListOf<MixinSyncedAttachment>()
    private val lateEditedUnits = mutableSetOf<CompilationUnit>()
    private val particleOwnersWithPickSprite: Set<String> by lazy {
        val seeds = setOf("net.minecraft.client.particle.TextureSheetParticle") + Neo2612ParticleContracts.SPRITE_BASES.keys
        val sourceTypes = units.flatMap { unit -> unit.findAll(ClassOrInterfaceDeclaration::class.java) }
        val owned = mutableSetOf<String>()
        fun declFqn(type: ClassOrInterfaceDeclaration): String? =
            runCatching { type.resolve().qualifiedName }.getOrNull() ?: type.fullyQualifiedName.orElse(null)
        for (type in sourceTypes) {
            val extendsSeed = type.extendedTypes.any { ext ->
                runCatching { ext.resolve().asReferenceType().qualifiedName }.getOrNull() in seeds
            }
            if (extendsSeed) declFqn(type)?.let { owned += it }
        }
        var changed = true
        while (changed) {
            changed = false
            for (type in sourceTypes) {
                val fqn = declFqn(type) ?: continue
                if (fqn in owned) continue
                val extendsOwned = type.extendedTypes.any { ext ->
                    runCatching { ext.resolve().asReferenceType().qualifiedName }.getOrNull() in owned
                }
                if (extendsOwned) {
                    owned += fqn
                    changed = true
                }
            }
        }
        owned
    }

    fun hasLateEdit(unit: CompilationUnit): Boolean = unit in lateEditedUnits

    companion object {
        private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        private const val ITEM_TRANSFORMS = "net.minecraft.client.renderer.block.model.ItemTransforms"
        private const val ITEM_OVERRIDE = "net.minecraft.client.renderer.block.model.ItemOverride"
        private const val RENDER_TOOLTIP_COLOR = "net.neoforged.neoforge.client.event.RenderTooltipEvent.Color"
        private const val MOB_EFFECT_TEXTURES = "net.minecraft.client.resources.MobEffectTextureManager"
        private const val RENDER_SYSTEM = "com.mojang.blaze3d.systems.RenderSystem"
        private const val POST_CHAIN = "net.minecraft.client.renderer.PostChain"
        private const val RENDER_TARGET = "com.mojang.blaze3d.pipeline.RenderTarget"
        private const val TEXTURE_TARGET = "com.mojang.blaze3d.pipeline.TextureTarget"
        private const val MAIN_TARGET = "com.mojang.blaze3d.pipeline.MainTarget"
        private const val MISSING_SPRITE = "net.minecraft.client.renderer.texture.MissingTextureAtlasSprite"
        private const val TEXTURE_MANAGER = "net.minecraft.client.renderer.texture.TextureManager"
        private const val SIMPLE_TEXTURE = "net.minecraft.client.renderer.texture.SimpleTexture"
        private const val RELOADABLE_TEXTURE = "net.minecraft.client.renderer.texture.ReloadableTexture"
        private const val DYNAMIC_TEXTURE = "net.minecraft.client.renderer.texture.DynamicTexture"
        private const val ABSTRACT_TEXTURE = "net.minecraft.client.renderer.texture.AbstractTexture"
        private const val COMMON_PACKET_LISTENER = "net.neoforged.neoforge.common.extensions.ICommonPacketListener"
        private const val SERVER_COMMON_PACKET_LISTENER = "net.minecraft.network.protocol.common.ServerCommonPacketListener"
        private const val CLIENT_COMMON_PACKET_LISTENER = "net.minecraft.network.protocol.common.ClientCommonPacketListener"
        private const val METADATA_SERIALIZER = "net.minecraft.server.packs.metadata.MetadataSectionSerializer"
        private const val DEBUG_PACKETS = "net.minecraft.network.protocol.game.DebugPackets"
        private const val LEVEL_READER = "net.minecraft.world.level.LevelReader"
        private const val LEVEL = "net.minecraft.world.level.Level"
        private const val BLOCK_AND_TINT = "net.minecraft.world.level.BlockAndTintGetter"
        private const val ITEM_BLOCK_RENDER_TYPES = "net.minecraft.client.renderer.ItemBlockRenderTypes"
        private const val LEVEL_RENDERER = "net.minecraft.client.renderer.LevelRenderer"
        private const val GAME_RENDERER = "net.minecraft.client.renderer.GameRenderer"
        private const val RENDER_LEVEL_STAGE = "net.neoforged.neoforge.client.event.RenderLevelStageEvent"
        private const val ENTITY = "net.minecraft.world.entity.Entity"

        private val LEGACY_RENDER_SYSTEM_METHODS = setOf(
            "enableBlend", "disableBlend", "defaultBlendFunc", "blendFunc", "blendFuncSeparate", "blendEquation",
            "enableCull", "disableCull", "enableDepthTest", "disableDepthTest", "depthMask", "depthFunc",
            "polygonOffset", "enablePolygonOffset", "disablePolygonOffset",
            "enableScissor", "disableScissor", "clearColor", "clear", "viewport",
            "setShaderColor", "getShaderColor", "setShaderTexture", "getShaderTexture",
            "setShaderFogStart", "getShaderFogStart", "setShaderFogEnd", "getShaderFogEnd",
            "setShaderFogColor", "getShaderFogColor", "bindTexture", "activeTexture",
            "getProjectionMatrix", "getVertexSorting", "runAsFancy"
        )
        private val LEGACY_RENDER_SYSTEM_SHADER_METHODS = setOf("getShader", "setShader")
        private val LEGACY_GAME_RENDERER_SHADERS = setOf(
            "getPositionColorShader", "getPositionTexShader", "getPositionTexColorShader",
            "getParticleShader", "getPositionShader"
        )

        private const val TEXTURE_MANAGER_SHA256 = "5cc592c78d6cdc08e69b000041654bb1af9f97aeef307e45284940c0ad1ff9bd"
        private const val DYNAMIC_TEXTURE_SHA256 = "96512c2d6e57789909a2ff57b5867ed1b7c71a5bbe48a2b1de40464058667975"
        private const val ENTITY_RENDERER_SHA256 = "5bb0512861212b5dd8f1ec82ab581787308f187e87063e595540a23b85ff3d2e"
        private const val SKY_RENDERER_SHA256 = "0dbcdd4cfeb197819b2c5ed5db0b7457d60413985c919f774c2feb3b2696fe63"
        private const val CAMERA_SHA256 = "7cdf0c619b91061bb72dda1e79546b741183d1189fa92a204c1a18e46aab7395"

        private val BASE_TOOLTIP_METHODS = setOf("getItemStack", "getGraphics", "getComponents", "getX", "getY", "getFont")

        private val STAGE_TO_SUBEVENT = mapOf(
            "AFTER_SKY" to "AfterSky",
            "AFTER_SOLID_BLOCKS" to "AfterOpaqueBlocks",
            "AFTER_CUTOUT_MIPPED_BLOCKS_BLOCKS" to "AfterOpaqueBlocks",
            "AFTER_CUTOUT_BLOCKS" to "AfterOpaqueBlocks",
            "AFTER_ENTITIES" to "AfterOpaqueFeatures",
            "AFTER_BLOCK_ENTITIES" to "AfterOpaqueFeatures",
            "AFTER_TRANSLUCENT_BLOCKS" to "AfterTranslucentBlocks",
            "AFTER_TRIPWIRE_BLOCKS" to "AfterTranslucentBlocks",
            "AFTER_PARTICLES" to "AfterTranslucentParticles",
            "AFTER_WEATHER" to "AfterWeather",
            "AFTER_LEVEL" to "AfterLevel"
        )

        val names = listOf(
            "ITEM_NON_AIR_CODEC",
            "getItemHolder",
            "hasTransform",
            "ItemOverride",
            "RenderTooltipEvent",
            "MobEffectTextureManager",
            "getMobEffectTextures",
            "runAsFancy",
            "PostChain",
            "bindWrite",
            "blitToScreen",
            "MissingTextureAtlasSprite",
            "SimpleTexture",
            "MetadataSectionSerializer",
            "DebugPackets",
            "LevelReader",
            "ItemBlockRenderTypes",
            "LevelRenderer",
            "RenderLevelStageEvent",
            "setShaderTexture",
            "bindForSetup",
            "getPositionColorShader",
            "getPositionTexColorShader",
            "BufferUploader",
            "getLookVector",
            "getPixelsRGBA",
            "asByteArray",
            "getTags",
            "ClientboundMoveVehiclePacket",
            "lerpMotion",
            "registerSimpleItem",
            "assertOnRenderThreadOrInit",
            "getColorTextureId",
            "getDepthTextureId",
            "setClearColor",
            "TextureTarget",
            "CustomModelData",
            "EntityDataSerializers",
            "isAlliedTo",
            "invertYMouse",
            "JukeboxSong",
            "Screenshot",
            "ServerboundMoveVehiclePacket",
            "ClientboundSetEntityMotionPacket",
            "MultiPlayerGameMode",
            "EntityRenderDispatcher",
            "calculateRGBColor",
            "updateSourceVolume",
            "getDepthFar",
            "getFrustum",
            "getProjectionMatrix",
            "getCamera",
            "entityTranslucentEmissive",
            "downloadTexture",
            "flipY",
            "setFilter",
            "getParticleShader",
            "getPositionTexShader",
            "getPositionShader",
            "enableBlend",
            "disableCull",
            "enableDepthTest",
            "getShaderTexture",
            "getShaderColor",
            "getShaderFogStart",
            "setShaderFogStart",
            "setProjectionMatrix",
            "addAdditionalSaveData",
            "readAdditionalSaveData",
            "startMetricsRecordingTick",
            "tickTime",
            "SmithingMenu",
            "getStarBrightness",
            "SplashRenderer",
            "isClientSide",
            "defineSynchedData",
            "ServerEntity",
            "PacketAndPayloadAcceptor",
            "BlockColors",
            "EntityType",
            "VertexBuffer",
            "polygonOffset",
            "enablePolygonOffset",
            "disablePolygonOffset",
            "enableScissor",
            "disableScissor",
            "clearColor",
            "clear",
            "viewport",
            "getMainThreadEventLoop",
            "AbstractTexture",
            "Vector3fc",
            "Quaternionfc",
            "VertexConsumer"
        )
    }

    private val stageCalleeSubEvents: Map<String, Set<String>> by lazy {
        val map = linkedMapOf<String, MutableSet<String>>()
        for (u in units) {
            for (m in u.findAll(MethodDeclaration::class.java)) {
                val param = m.parameters.singleOrNull { p ->
                    p.type.asString().substringAfterLast('.') == "RenderLevelStageEvent"
                } ?: continue
                val body = m.body.orElse(null) ?: continue
                val stages = findStageSubEvents(body, param.nameAsString)
                if (stages.isNotEmpty()) {
                    val owner = m.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val key = "${owner?.fullyQualifiedName?.orElse(owner.nameAsString).orEmpty()}#${m.nameAsString}"
                    map.getOrPut(key) { linkedSetOf() } += stages
                    map.getOrPut("*#${m.nameAsString}") { linkedSetOf() } += stages
                }
            }
        }
        map
    }

    private fun findStageSubEvents(body: BlockStmt, eventParam: String): Set<String> {
        val found = linkedSetOf<String>()
        for (bin in body.findAll(BinaryExpr::class.java)) {
            if (bin.operator != BinaryExpr.Operator.EQUALS && bin.operator != BinaryExpr.Operator.NOT_EQUALS) continue
            val stageName = extractStageComparison(bin, eventParam)?.second ?: continue
            STAGE_TO_SUBEVENT[stageName]?.let { found += it }
        }
        return found
    }

    private fun extractStageComparison(bin: BinaryExpr, eventParam: String? = null): Pair<Expression, String>? {
        fun isGetStage(e: Expression): Expression? {
            val mc = e as? MethodCallExpr ?: return null
            if (mc.nameAsString != "getStage" || mc.arguments.isNotEmpty()) return null
            val sc = mc.scope.orElse(null) ?: return null
            if (eventParam != null && sc.toString() != eventParam) return null
            return sc
        }
        fun stageConstant(e: Expression): String? {
            val name = when (e) {
                is FieldAccessExpr -> e.nameAsString
                is NameExpr -> e.nameAsString
                else -> return null
            }
            return name.takeIf { it in STAGE_TO_SUBEVENT }
        }
        isGetStage(bin.left)?.let { ev -> stageConstant(bin.right)?.let { st -> return ev to st } }
        isGetStage(bin.right)?.let { ev -> stageConstant(bin.left)?.let { st -> return ev to st } }
        return null
    }

    private fun isGeneratedCompatUnit(unit: CompilationUnit): Boolean {
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return false
        return pkg.startsWith("com.modporter.generated.") && ".v2612" in pkg
    }

    fun planEarly(unit: CompilationUnit): List<() -> Unit> {
        if (isGeneratedCompatUnit(unit)) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        planItemStackAndTransforms(unit, actions)
        planItemOverride(unit, actions)
        planTooltipColorListener(unit, actions)
        planMobEffectTextures(unit, actions)
        planDebugPackets(unit, actions)
        planLevelReaderImpls(unit, actions)
        planItemBlockRenderTypesMixin(unit, actions)
        planLevelRendererMixin(unit, actions)
        planDynamicAndSimpleTextures(unit, actions)
        planMetadataSectionSerializer(unit, actions)
        planPostChainAndRenderTarget(unit, actions)
        planRenderLevelStageDelegation(unit, actions)
        planDirectGuiHelpersAndLegacyGl(unit, actions)
        planEntityAndDataContracts(unit, actions)
        planSharedVanillaRenames(unit, actions)
        planGlStateManagerBlendEnums(unit, actions)
        planLiquidBlockRenderer(unit, actions)
        planGameRendererPostEffects(unit, actions)
        planRenderNameTagEvent(unit, actions)
        planElytraRotations(unit, actions)
        planEntityWalkDist(unit, actions)
        planParticlePickSprite(unit, actions)
        planVertexConsumerMissingMethods(unit, actions)
        return actions
    }

    private fun isRenderTargetReceiver(call: MethodCallExpr): Boolean {
        val sc = call.scope.orElse(null) ?: return false
        val resolved = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType() }.getOrNull()
        if (resolved != null) {
            if (resolved.qualifiedName in setOf(RENDER_TARGET, TEXTURE_TARGET, MAIN_TARGET)) return true
            return runCatching { resolved.allAncestors.any { it.qualifiedName == RENDER_TARGET } }.getOrDefault(false)
        }
        val text = sc.toString()
        return text.contains("MainRenderTarget") || text.contains("RenderTarget")
    }

    private fun isAbstractTextureReceiver(call: MethodCallExpr): Boolean {
        val resolved = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType() }.getOrNull() ?: return false
        if (resolved.qualifiedName == ABSTRACT_TEXTURE) return true
        return runCatching { resolved.allAncestors.any { it.qualifiedName == ABSTRACT_TEXTURE } }.getOrDefault(false)
    }

    private fun planEntityAndDataContracts(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        // 1. EntityDataSerializers.VECTOR3 (Vector3f -> Vector3fc) and QUATERNION (Quaternionf -> Quaternionfc)
        val vector3Fields = mutableSetOf<String>()
        val quatFields = mutableSetOf<String>()
        for (vd in unit.findAll(VariableDeclarator::class.java)) {
            val init = vd.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (init.nameAsString != "defineId" || init.arguments.size != 2) continue
            val ser = init.getArgument(1) as? FieldAccessExpr ?: continue
            val isVec3 = ser.nameAsString == "VECTOR3" && ser.scope.toString().substringAfterLast('.') == "EntityDataSerializers"
            val isQuat = ser.nameAsString == "QUATERNION" && ser.scope.toString().substringAfterLast('.') == "EntityDataSerializers"
            if (!isVec3 && !isQuat) continue
            val type = vd.type as? ClassOrInterfaceType ?: continue
            val typeArgs = type.typeArguments.orElse(null) ?: continue
            if (type.nameAsString != "EntityDataAccessor" || typeArgs.size != 1) continue
            val argType = typeArgs[0] as? ClassOrInterfaceType ?: continue
            if (isVec3 && argType.nameAsString == "Vector3f") {
                vector3Fields += vd.nameAsString
                actions += {
                    argType.setScope(StaticJavaParser.parseClassOrInterfaceType("org.joml"))
                    argType.setName("Vector3fc")
                }
            } else if (isQuat && argType.nameAsString == "Quaternionf") {
                quatFields += vd.nameAsString
                actions += {
                    argType.setScope(StaticJavaParser.parseClassOrInterfaceType("org.joml"))
                    argType.setName("Quaternionfc")
                }
            }
        }
        if (vector3Fields.isNotEmpty() || quatFields.isNotEmpty()) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "get" || call.arguments.size != 1) continue
                val keyName = when (val a0 = call.getArgument(0)) {
                    is NameExpr -> a0.nameAsString
                    is FieldAccessExpr -> a0.nameAsString
                    else -> continue
                }
                val isVec = keyName in vector3Fields
                val isQuat = keyName in quatFields
                if (!isVec && !isQuat) continue
                val expectedMutable = if (isVec) "Vector3f" else "Quaternionf"
                val wrapperType = if (isVec) "org.joml.Vector3f" else "org.joml.Quaternionf"
                val parent = call.parentNode.orElse(null)
                val needsMutableCopy = when (parent) {
                    is VariableDeclarator -> {
                        if (parent.type is VarType || parent.type.asString() == "var") {
                            val allowed = if (isVec) setOf("x", "y", "z") else setOf("x", "y", "z", "w")
                            val scopeNode: Node? = parent.findAncestor(BlockStmt::class.java).orElse(null)
                                ?: parent.findAncestor(MethodDeclaration::class.java).orElse(null)
                            val refs = scopeNode?.findAll(NameExpr::class.java)?.filter { ne ->
                                ne.nameAsString == parent.nameAsString && !isShadowedLocal(ne, parent, scopeNode)
                            }.orEmpty()
                            val readOnlyComponentAccesses = mutableListOf<FieldAccessExpr>()
                            val allReadOnly = refs.isNotEmpty() && refs.all { ne ->
                                val fa = ne.parentNode.orElse(null) as? FieldAccessExpr
                                val ok = fa != null && fa.scope === ne && fa.nameAsString in allowed && !isMutationTarget(fa)
                                if (ok && fa != null) readOnlyComponentAccesses += fa
                                ok
                            }
                            if (allReadOnly) {
                                for (fa in readOnlyComponentAccesses) {
                                    actions += {
                                        val sc = fa.scope.clone()
                                        val mc = MethodCallExpr(sc, fa.nameAsString)
                                        fa.replace(mc)
                                    }
                                }
                                false
                            } else {
                                true
                            }
                        } else {
                            (parent.type as? ClassOrInterfaceType)?.nameAsString == expectedMutable
                        }
                    }
                    is AssignExpr -> parent.value === call && runCatching {
                        Neo2612Resolution.type(parent.target, types).describe().substringAfterLast('.') == expectedMutable
                    }.getOrDefault(false)
                    is ReturnStmt -> call.findAncestor(MethodDeclaration::class.java).orElse(null)?.type?.asString()?.substringAfterLast('.') == expectedMutable
                    is FieldAccessExpr -> {
                        val allowed = if (isVec) setOf("x", "y", "z") else setOf("x", "y", "z", "w")
                        if (parent.scope === call && parent.nameAsString in allowed && !isMutationTarget(parent)) {
                            actions += {
                                val sc = parent.scope.clone()
                                parent.replace(MethodCallExpr(sc, parent.nameAsString))
                            }
                            false
                        } else {
                            false
                        }
                    }
                    else -> false
                }
                if (needsMutableCopy) {
                    actions += {
                        val orig = call.clone()
                        call.replace(StaticJavaParser.parseExpression("new $wrapperType($orig)"))
                    }
                }
            }
        }
        // Rewrite read-only .x/.y/.z(/.w) field accesses on already-resolved Vector3fc / Quaternionfc expressions
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            val fname = fa.nameAsString
            if (fname !in setOf("x", "y", "z", "w")) continue
            if (isMutationTarget(fa)) continue
            val scType = runCatching { Neo2612Resolution.type(fa.scope, types).asReferenceType().qualifiedName }.getOrNull() ?: continue
            val valid = (scType == "org.joml.Vector3fc" && fname in setOf("x", "y", "z")) ||
                (scType == "org.joml.Quaternionfc" && fname in setOf("x", "y", "z", "w"))
            if (valid) {
                actions += {
                    val sc = fa.scope.clone()
                    fa.replace(MethodCallExpr(sc, fname))
                }
            }
        }

        // 2. Entity#isAlliedTo(Entity) became final in 26.1.2 and delegates to considersEntityAsAlly(Entity)
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val isEntity = runCatching {
                cls.resolve().allAncestors.any { it.qualifiedName == ENTITY }
            }.getOrDefault(false)
            if (!isEntity) continue
            for (m in cls.methods) {
                if (m.nameAsString != "isAlliedTo" || m.parameters.size != 1) continue
                val pType = m.getParameter(0).type
                val pFqn = runCatching { pType.resolve().asReferenceType().qualifiedName }.getOrNull()
                if (pFqn != ENTITY && pType.asString().substringAfterLast('.') != "Entity") continue
                actions += { m.setName("considersEntityAsAlly") }
                m.body.ifPresent { body ->
                    for (sc in body.findAll(MethodCallExpr::class.java)) {
                        if (sc.nameAsString == "isAlliedTo" && sc.arguments.size == 1 && sc.scope.orElse(null) is SuperExpr) {
                            actions += { sc.setName("considersEntityAsAlly") }
                        }
                    }
                }
            }
        }
    }

    private fun planSharedVanillaRenames(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val texHelper = "$clientPkg.LegacyTextures"
        val rtHelper = "$clientPkg.LegacyRenderTarget"
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.arguments.size == 1 && creation.type.nameAsString == "ClientboundMoveVehiclePacket") {
                val fqn = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                if (fqn == "net.minecraft.network.protocol.game.ClientboundMoveVehiclePacket") {
                    val arg = creation.getArgument(0)
                    actions += {
                        creation.replace(
                            MethodCallExpr(
                                StaticJavaParser.parseExpression("net.minecraft.network.protocol.game.ClientboundMoveVehiclePacket"),
                                "fromEntity",
                                NodeList(arg.clone())
                            )
                        )
                    }
                }
            } else if (creation.arguments.size == 4 && creation.type.nameAsString == "TextureTarget") {
                val fqn = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                val arg0Type = runCatching { Neo2612Resolution.type(creation.getArgument(0), types).describe() }.getOrNull()
                if ((fqn == TEXTURE_TARGET || unit.imports.any { it.nameAsString == TEXTURE_TARGET }) && arg0Type != "java.lang.String") {
                    actions += {
                        creation.arguments.removeLast()
                        creation.arguments.addFirst(StringLiteralExpr("modporter"))
                    }
                }
            } else if (creation.arguments.size == 5 && creation.type.nameAsString == "ServerEntity") {
                val fqn = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                if (fqn == "net.minecraft.server.level.ServerEntity" || unit.imports.any { it.nameAsString == "net.minecraft.server.level.ServerEntity" }) {
                    val arg4 = creation.getArgument(4)
                    val arg4Type = runCatching { Neo2612Resolution.type(arg4, types).describe() }.getOrNull()
                    if (arg4 is com.github.javaparser.ast.expr.LambdaExpr || arg4 is MethodReferenceExpr ||
                        (arg4Type != null && arg4Type.startsWith("java.util.function.Consumer"))
                    ) {
                        serverEntityHelperUsed = true
                        val helper = "$compatPkg.LegacyServerEntity"
                        actions += {
                            creation.setArgument(4, StaticJavaParser.parseExpression("$helper.synchronizer(${arg4.clone()})"))
                        }
                    }
                }
            } else if (creation.arguments.size == 1 && creation.type.nameAsString == "PacketAndPayloadAcceptor") {
                val arg0 = creation.getArgument(0)
                actions += {
                    creation.replace(arg0.clone())
                }
            }
        }
        for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
            val scType = (ref.scope as? TypeExpr)?.type ?: continue
            val fqn = resolveTypeFqn(scType, unit)
            if (fqn == "com.mojang.blaze3d.platform.NativeImage") {
                when (ref.identifier) {
                    "getPixelsRGBA" -> actions += { ref.setIdentifier("getPixelsABGR") }
                    "asByteArray" -> {
                        texturesUsed = true
                        actions += {
                            ref.setScope(TypeExpr(StaticJavaParser.parseClassOrInterfaceType(texHelper)))
                            ref.setIdentifier("asPngByteArray")
                        }
                    }
                    "flipY" -> {
                        texturesUsed = true
                        actions += {
                            ref.setScope(TypeExpr(StaticJavaParser.parseClassOrInterfaceType(texHelper)))
                        }
                    }
                }
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val sc = call.scope.orElse(null)
            when {
                call.nameAsString == "getLookVector" && call.arguments.isEmpty() && sc != null -> {
                    val recv = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
                    if (recv == "net.minecraft.client.Camera") {
                        actions += {
                            call.setName("forwardVector")
                            val orig = call.clone()
                            call.replace(StaticJavaParser.parseExpression("new org.joml.Vector3f($orig)"))
                        }
                    }
                }
                call.nameAsString == "getPixelsRGBA" && call.arguments.isEmpty() && sc != null -> {
                    if (isNativeImageReceiver(call, sc, unit)) {
                        actions += { call.setName("getPixelsABGR") }
                    }
                }
                call.nameAsString == "asByteArray" && call.arguments.isEmpty() && sc != null -> {
                    if (isNativeImageReceiver(call, sc, unit)) {
                        texturesUsed = true
                        actions += {
                            call.setName("asPngByteArray")
                            call.setScope(StaticJavaParser.parseExpression(texHelper))
                            call.arguments.addFirst(sc)
                        }
                    }
                }
                call.nameAsString == "downloadTexture" && call.arguments.size == 2 && sc != null -> {
                    if (isNativeImageReceiver(call, sc, unit)) {
                        texturesUsed = true
                        actions += {
                            call.setScope(StaticJavaParser.parseExpression(texHelper))
                            call.arguments.addFirst(sc)
                        }
                    }
                }
                call.nameAsString == "flipY" && call.arguments.isEmpty() && sc != null -> {
                    if (isNativeImageReceiver(call, sc, unit)) {
                        texturesUsed = true
                        actions += {
                            call.setScope(StaticJavaParser.parseExpression(texHelper))
                            call.arguments.addFirst(sc)
                        }
                    }
                }
                call.nameAsString == "getMainThreadEventLoop" && call.arguments.isEmpty() && sc != null -> {
                    val resolved = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType() }.getOrNull()
                    val isListener = resolved != null && (
                        resolved.qualifiedName in setOf(COMMON_PACKET_LISTENER, SERVER_COMMON_PACKET_LISTENER, CLIENT_COMMON_PACKET_LISTENER) ||
                            runCatching {
                                resolved.allAncestors.any {
                                    it.qualifiedName in setOf(COMMON_PACKET_LISTENER, SERVER_COMMON_PACKET_LISTENER, CLIENT_COMMON_PACKET_LISTENER)
                                }
                            }.getOrDefault(false)
                        )
                    if (isListener) {
                        val parentCall = call.parentNode.orElse(null) as? MethodCallExpr
                        if (parentCall != null && parentCall.scope.orElse(null) === call) {
                            when {
                                parentCall.nameAsString == "isSameThread" && parentCall.arguments.isEmpty() -> {
                                    actions += { call.setName("getPacketProcessor") }
                                }
                                parentCall.nameAsString == "execute" && parentCall.arguments.size == 1 -> {
                                    actions += {
                                        call.setName("getPacketProcessor")
                                        parentCall.setName("scheduleIfPossible")
                                    }
                                }
                            }
                        }
                    }
                }
                call.nameAsString == "flush" && call.arguments.isEmpty() && sc != null -> {
                    val recv = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
                    if (recv == "net.minecraft.client.gui.GuiGraphics") {
                        actions += { call.setName("nextStratum") }
                    }
                }
                call.nameAsString == "getTags" && call.arguments.isEmpty() -> {
                    val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                    if (owner == ENTITY) {
                        actions += { call.setName("entityTags") }
                    }
                }
                call.nameAsString == "lerpMotion" && call.arguments.size == 3 -> {
                    val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                    if (owner == ENTITY) {
                        val x = call.getArgument(0)
                        val y = call.getArgument(1)
                        val z = call.getArgument(2)
                        actions += {
                            val vec = StaticJavaParser.parseExpression<Expression>("new net.minecraft.world.phys.Vec3(${x.clone()}, ${y.clone()}, ${z.clone()})")
                            call.arguments.clear()
                            call.addArgument(vec)
                        }
                    }
                }
                call.nameAsString == "registerSimpleItem" && call.arguments.size == 2 && sc != null -> {
                    val recv = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
                    val arg1Type = runCatching { Neo2612Resolution.type(call.getArgument(1), types).describe() }.getOrNull()
                    if (recv == "net.neoforged.neoforge.registries.DeferredRegister.Items" && arg1Type == "net.minecraft.world.item.Item.Properties") {
                        val propArg = call.getArgument(1)
                        actions += {
                            call.setArgument(1, StaticJavaParser.parseExpression("() -> ${propArg.clone()}"))
                        }
                    }
                }
                call.nameAsString == "assertOnRenderThreadOrInit" && call.arguments.isEmpty() && sc != null -> {
                    if (sc.toString() == "RenderSystem" || sc.toString() == RENDER_SYSTEM) {
                        actions += { call.setName("assertOnRenderThread") }
                    }
                }
                call.nameAsString == "getColorTextureId" && call.arguments.isEmpty() && sc != null -> {
                    if (isRenderTargetReceiver(call)) {
                        renderTargetUsed = true
                        actions += {
                            call.setName("colorTextureId")
                            call.setScope(StaticJavaParser.parseExpression(rtHelper))
                            call.arguments.addFirst(sc)
                        }
                    }
                }
                call.nameAsString == "getDepthTextureId" && call.arguments.isEmpty() && sc != null -> {
                    if (isRenderTargetReceiver(call)) {
                        renderTargetUsed = true
                        actions += {
                            call.setName("depthTextureId")
                            call.setScope(StaticJavaParser.parseExpression(rtHelper))
                            call.arguments.addFirst(sc)
                        }
                    }
                }
                call.nameAsString == "setClearColor" && call.arguments.size == 4 && sc != null -> {
                    if (isRenderTargetReceiver(call)) {
                        renderTargetUsed = true
                        actions += {
                            call.setScope(StaticJavaParser.parseExpression(rtHelper))
                            call.arguments.addFirst(sc)
                        }
                    }
                }
                call.nameAsString == "getId" && call.arguments.isEmpty() && sc != null -> {
                    val parentCall = call.parentNode.orElse(null) as? MethodCallExpr
                    if (parentCall != null && parentCall.nameAsString in setOf("prepareImage", "setShaderTexture")) continue
                    val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                    if (owner == ABSTRACT_TEXTURE) {
                        texturesUsed = true
                        actions += {
                            call.setName("glId")
                            call.setScope(StaticJavaParser.parseExpression(texHelper))
                            call.arguments.addFirst(sc)
                        }
                    }
                }
                call.nameAsString == "bind" && call.arguments.isEmpty() && sc != null -> {
                    val insideSimpleLoad = sc is ThisExpr && call.findAncestor(ClassOrInterfaceDeclaration::class.java)
                        .map { isSimpleTextureLoadSubclass(it) }.orElse(false)
                    if (!insideSimpleLoad && isAbstractTextureReceiver(call)) {
                        texturesUsed = true
                        actions += {
                            call.setScope(StaticJavaParser.parseExpression(texHelper))
                            call.arguments.addFirst(sc)
                        }
                    }
                }
                call.nameAsString == "setFilter" && call.arguments.size == 2 && sc != null -> {
                    if (isAbstractTextureReceiver(call)) {
                        texturesUsed = true
                        actions += {
                            call.setScope(StaticJavaParser.parseExpression(texHelper))
                            call.arguments.addFirst(sc)
                        }
                    }
                }
                call.nameAsString == "invertYMouse" && call.arguments.isEmpty() && sc != null -> {
                    val recv = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
                    if (recv == "net.minecraft.client.Options") {
                        actions += { call.setName("invertMouseY") }
                    }
                }
                call.nameAsString == "fromStack" && call.arguments.size == 2 && sc != null -> {
                    if (sc.toString() == "JukeboxSong" || sc.toString() == "net.minecraft.world.item.JukeboxSong") {
                        actions += { call.arguments.removeFirst() }
                    }
                }
                call.nameAsString == "grab" && call.arguments.size == 4 && sc != null -> {
                    if (sc.toString() == "Screenshot" || sc.toString() == "net.minecraft.client.Screenshot") {
                        actions += { call.arguments.add(3, StaticJavaParser.parseExpression("1")) }
                    }
                }
                call.nameAsString in setOf("getX", "getY", "getZ") && call.arguments.isEmpty() && sc != null -> {
                    val recv = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
                    if (recv == "net.minecraft.network.protocol.game.ServerboundMoveVehiclePacket") {
                        val axis = call.nameAsString.removePrefix("get").lowercase()
                        actions += { call.replace(StaticJavaParser.parseExpression("${sc.clone()}.position().$axis()")) }
                    }
                }
                call.nameAsString in setOf("getXa", "getYa", "getZa") && call.arguments.isEmpty() && sc != null -> {
                    val recv = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
                    if (recv == "net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket") {
                        val axis = call.nameAsString.removePrefix("get").removeSuffix("a").lowercase()
                        actions += { call.replace(StaticJavaParser.parseExpression("${sc.clone()}.movement().$axis()")) }
                    }
                }
                call.nameAsString == "interact" && call.arguments.size == 3 && sc != null -> {
                    val recv = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
                    if (recv == "net.minecraft.client.multiplayer.MultiPlayerGameMode") {
                        val entityArg = call.getArgument(1)
                        actions += {
                            call.arguments.add(2, StaticJavaParser.parseExpression("new net.minecraft.world.phys.EntityHitResult(${entityArg.clone()})"))
                        }
                    }
                }
                call.nameAsString == "prepare" && call.arguments.size == 3 && sc != null -> {
                    val recv = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
                    if (recv == "net.minecraft.client.renderer.entity.EntityRenderDispatcher") {
                        actions += { call.arguments.removeFirst() }
                    }
                }
                call.nameAsString == "calculateRGBColor" && call.arguments.size == 1 && sc != null -> {
                    val recv = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
                    if (recv == "net.minecraft.world.level.material.MapColor") {
                        actions += { call.setName("calculateARGBColor") }
                    }
                }
                call.nameAsString == "updateSourceVolume" && call.arguments.size == 2 && sc != null -> {
                    val recv = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
                    if (recv == "net.minecraft.client.sounds.SoundManager") {
                        actions += { call.setName("updateCategoryVolume") }
                    }
                }
                call.nameAsString == "getDepthFar" && call.arguments.isEmpty() && sc != null -> {
                    val recv = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
                    if (recv == GAME_RENDERER) {
                        actions += {
                            call.replace(StaticJavaParser.parseExpression("${sc.clone()}.getGameRenderState().levelRenderState.cameraRenderState.depthFar"))
                        }
                    }
                }
                call.nameAsString == "getFrustum" && call.arguments.isEmpty() && sc != null -> {
                    val recv = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
                    if (recv == LEVEL_RENDERER) {
                        actions += {
                            call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().gameRenderer.getGameRenderState().levelRenderState.cameraRenderState.cullFrustum"))
                        }
                    } else if (recv == RENDER_LEVEL_STAGE || recv?.startsWith("$RENDER_LEVEL_STAGE.") == true) {
                        actions += {
                            call.replace(StaticJavaParser.parseExpression("${sc.clone()}.getLevelRenderState().cameraRenderState.cullFrustum"))
                        }
                    }
                }
                call.nameAsString == "getProjectionMatrix" && call.arguments.isEmpty() && sc != null -> {
                    val recv = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
                    if (recv == RENDER_LEVEL_STAGE || recv?.startsWith("$RENDER_LEVEL_STAGE.") == true) {
                        actions += {
                            call.replace(StaticJavaParser.parseExpression("${sc.clone()}.getLevelRenderState().cameraRenderState.projectionMatrix"))
                        }
                    }
                }
                call.nameAsString == "getCamera" && call.arguments.isEmpty() && sc != null -> {
                    val recv = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
                    if (recv == RENDER_LEVEL_STAGE || recv?.startsWith("$RENDER_LEVEL_STAGE.") == true) {
                        actions += {
                            call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera()"))
                        }
                    }
                }
                call.nameAsString == "entityTranslucentEmissive" && sc != null -> {
                    if (sc.toString() == "RenderType" || sc.toString() == "net.minecraft.client.renderer.RenderType") {
                        actions += {
                            call.setScope(StaticJavaParser.parseExpression("net.minecraft.client.renderer.rendertype.RenderTypes"))
                        }
                    }
                }
                call.nameAsString == "getColor" && call.arguments.size == 4 && sc != null -> {
                    fun isNullArg(expression: Expression): Boolean = when (expression) {
                        is com.github.javaparser.ast.expr.NullLiteralExpr -> true
                        is com.github.javaparser.ast.expr.CastExpr -> isNullArg(expression.expression)
                        is EnclosedExpr -> isNullArg(expression.inner)
                        else -> false
                    }
                    if (isNullArg(call.getArgument(1)) && isNullArg(call.getArgument(2))) {
                        val enclosingMethod = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                        val inColorListener = enclosingMethod != null && enclosingMethod.parameters.size == 1 &&
                            resolveTypeFqn(enclosingMethod.getParameter(0).type, unit) in setOf(
                                "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item",
                                "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Block"
                            )
                        if (!inColorListener) {
                            val recv = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
                            if (recv == "net.minecraft.client.color.block.BlockColors") {
                                texturesUsed = true
                                actions += {
                                    if (call.parentNode.isPresent && call.nameAsString == "getColor" && call.arguments.size == 4) {
                                        call.setName("blockTintColor")
                                        call.setScope(StaticJavaParser.parseExpression(texHelper))
                                        call.arguments.addFirst(sc)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Post-action cleanup after all specialized GUI / Particle / RenderContracts passes have applied:
     * redirects any still-surviving removed 1.21.1 RenderSystem, GameRenderer shader getters, and
     * BufferUploader.drawWithShader calls to zero-reflection LegacyRenderSystem / LegacyShaderInstance.
     */
    fun lateActions(unit: CompilationUnit): List<() -> Unit> {
        if (isGeneratedCompatUnit(unit)) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        val rsHelper = "$clientPkg.LegacyRenderSystem"
        val shaderHelper = "$clientPkg.LegacyShaderInstance"
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val sc = call.scope.orElse(null)?.toString() ?: continue
            when {
                sc == "RenderSystem" || sc == RENDER_SYSTEM -> {
                    val name = call.nameAsString
                    if (name in LEGACY_RENDER_SYSTEM_METHODS) {
                        renderSystemUsed = true
                        actions += { call.setScope(StaticJavaParser.parseExpression(rsHelper)) }
                    } else if (name in LEGACY_RENDER_SYSTEM_SHADER_METHODS) {
                        renderSystemUsed = true
                        renderSystemShaderUsed = true
                        onShaderUsed()
                        actions += { call.setScope(StaticJavaParser.parseExpression(rsHelper)) }
                    } else if (name == "setProjectionMatrix" && call.arguments.size == 2) {
                        val a0 = call.getArgument(0).toString()
                        if (!a0.contains("Buffer") && !a0.contains("Slice")) {
                            renderSystemUsed = true
                            actions += { call.setScope(StaticJavaParser.parseExpression(rsHelper)) }
                        }
                    }
                }
                (sc == "GameRenderer" || sc == GAME_RENDERER) && call.arguments.isEmpty() && call.nameAsString in LEGACY_GAME_RENDERER_SHADERS -> {
                    renderSystemUsed = true
                    renderSystemShaderUsed = true
                    onShaderUsed()
                    actions += { call.setScope(StaticJavaParser.parseExpression(rsHelper)) }
                }
                (sc == "BufferUploader" || sc == "com.mojang.blaze3d.vertex.BufferUploader") &&
                    call.nameAsString in setOf("drawWithShader", "draw") && call.arguments.size == 1 -> {
                    onShaderUsed()
                    actions += {
                        call.setScope(StaticJavaParser.parseExpression(shaderHelper))
                        call.setName("drawMesh")
                    }
                }
            }
        }
        for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
            val sc = (ref.scope as? TypeExpr)?.type?.asString() ?: continue
            if ((sc == "GameRenderer" || sc == GAME_RENDERER) && ref.identifier in LEGACY_GAME_RENDERER_SHADERS) {
                renderSystemUsed = true
                renderSystemShaderUsed = true
                onShaderUsed()
                actions += { ref.setScope(TypeExpr(StaticJavaParser.parseClassOrInterfaceType(rsHelper))) }
            }
        }
        // Remap any surviving 1.21.1 ResourceLocation JVM descriptors inside @Mixin member annotations.
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.annotations.none { it.nameAsString.substringAfterLast('.') == "Mixin" }) continue
            val memberAnns = cls.methods.flatMap { it.annotations } + cls.fields.flatMap { it.annotations }
            for (ann in memberAnns) {
                for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                    if ("Lnet/minecraft/resources/ResourceLocation;" in lit.asString()) {
                        actions += {
                            lit.setString(lit.asString().replace("Lnet/minecraft/resources/ResourceLocation;", "Lnet/minecraft/resources/Identifier;"))
                        }
                    }
                }
            }
        }
        if (actions.isNotEmpty()) {
            lateEditedUnits += unit
            actions += {
                val codeText = unit.types.joinToString("\n") { it.toString() }
                unit.imports.removeIf { imp ->
                    !imp.isStatic && !imp.isAsterisk && imp.nameAsString in setOf(
                        "com.mojang.blaze3d.vertex.BufferUploader",
                        GAME_RENDERER,
                        RENDER_SYSTEM
                    ) && !Regex("\\b${Regex.escape(imp.name.identifier)}\\b").containsMatchIn(codeText)
                }
            }
        }
        return actions
    }

    fun planLate(unit: CompilationUnit): List<() -> Unit> {
        if (isGeneratedCompatUnit(unit)) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        planAdditionalMixins(unit, actions)
        planMixinSynchedDataToAttachments(unit, actions)
        planRenderSystemRunAsFancy(unit, actions)
        planLateRenderLevelStageFixes(unit, actions)
        planLateUnusedImports(unit, actions)
        return actions
    }

    private fun qualifyFromUnitImports(expr: Expression, unit: CompilationUnit): String {
        val clone = expr.clone()
        val importMap = unit.imports.filter { !it.isStatic && !it.isAsterisk }
            .associate { it.name.identifier to it.nameAsString }
        for (cit in clone.findAll(ClassOrInterfaceType::class.java)) {
            if (!cit.scope.isPresent) {
                val fqn = importMap[cit.nameAsString]
                if (fqn != null && fqn.contains('.')) {
                    cit.setScope(StaticJavaParser.parseClassOrInterfaceType(fqn.substringBeforeLast('.')))
                }
            }
        }
        for (ne in clone.findAll(NameExpr::class.java)) {
            val fqn = importMap[ne.nameAsString]
            if (fqn != null && fqn.contains('.')) {
                ne.replace(StaticJavaParser.parseExpression(fqn))
            }
        }
        return clone.toString()
    }

    private fun qualifyTypeFromUnit(typeText: String, unit: CompilationUnit): String {
        if ('.' in typeText || typeText in setOf("boolean", "byte", "short", "int", "long", "float", "double", "char")) return typeText
        if (typeText in setOf("Boolean", "Byte", "Short", "Integer", "Long", "Float", "Double", "Character", "String", "Object")) return "java.lang.$typeText"
        val imp = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == typeText }
        return imp?.nameAsString ?: typeText
    }

    /**
     * NeoForge 26.1.2 enforces CommonHooks.verifyEntityDataAccessorRegistration and throws IllegalStateException
     * whenever a @Mixin registers an EntityDataAccessor on a foreign/vanilla entity class.
     * Migrate self-contained foreign-entity mixin EntityDataAccessor fields to native NeoForge synced AttachmentType
     * registered on NeoForgeRegistries.Keys.ATTACHMENT_TYPES with .sync(serializer.codec()).
     */
    private fun planMixinSynchedDataToAttachments(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val foreignEntityTargets = setOf(
            "Entity", "LivingEntity", "Mob", "Player", "ServerPlayer", "AbstractClientPlayer",
            "PathfinderMob", "Animal", "AgeableMob", "TamableAnimal", "AbstractHorse", "Villager", "Zombie", "Skeleton"
        )
        val helperFqn = "$compatPkg.LegacyMixinSyncedData"
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val mixinAnn = cls.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: continue
            val simpleTargets = mixinAnn.findAll(ClassExpr::class.java).map { it.type.asString().substringAfterLast('.') }.toSet()
            if (simpleTargets.none { it in foreignEntityTargets }) continue

            val defineMethods = cls.methods.filter { m ->
                m.annotations.any { ann ->
                    ann.nameAsString.substringAfterLast('.') == "Inject" &&
                        ann.findAll(StringLiteralExpr::class.java).any {
                            it.asString() == "defineSynchedData" || it.asString().startsWith("defineSynchedData(")
                        }
                }
            }
            if (defineMethods.isEmpty()) continue

            for (field in cls.fields.toList()) {
                if (!field.isStatic || field.variables.size != 1) continue
                val vd = field.variables[0]
                val fType = vd.type as? ClassOrInterfaceType ?: continue
                if (fType.nameAsString != "EntityDataAccessor") continue
                val typeArg = fType.typeArguments.orElse(null)?.singleOrNull() ?: continue
                val init = vd.initializer.orElse(null) as? MethodCallExpr ?: continue
                if (init.nameAsString != "defineId" || init.arguments.size != 2) continue
                val fieldName = vd.nameAsString

                // Locate builder.define(FIELD, defaultExpr) statement
                var defineStmt: Statement? = null
                var defineMethod: MethodDeclaration? = null
                var defaultExprNode: Expression? = null
                for (dm in defineMethods) {
                    val body = dm.body.orElse(null) ?: continue
                    for (st in body.statements) {
                        val mc = (st as? ExpressionStmt)?.expression as? MethodCallExpr ?: continue
                        if (mc.nameAsString == "define" && mc.arguments.size == 2 &&
                            (mc.getArgument(0) as? NameExpr)?.nameAsString == fieldName
                        ) {
                            defineStmt = st
                            defineMethod = dm
                            defaultExprNode = mc.getArgument(1)
                            break
                        }
                    }
                    if (defineStmt != null) break
                }
                if (defineStmt == null || defaultExprNode == null) continue

                // Collect every reference to fieldName in the class; ensure all are define/get/set (fail-closed otherwise)
                val allRefs = cls.findAll(NameExpr::class.java).filter { it.nameAsString == fieldName }
                val getCalls = mutableListOf<MethodCallExpr>()
                val setCalls = mutableListOf<MethodCallExpr>()
                var allCovered = true
                for (ref in allRefs) {
                    val parentCall = ref.parentNode.orElse(null) as? MethodCallExpr
                    if (parentCall == null) { allCovered = false; break }
                    when {
                        parentCall.nameAsString == "define" && parentCall.arguments.size == 2 && parentCall.getArgument(0) === ref -> Unit
                        parentCall.nameAsString == "get" && parentCall.arguments.size == 1 && parentCall.getArgument(0) === ref &&
                            parentCall.scope.orElse(null)?.toString()?.endsWith("entityData") == true -> getCalls += parentCall
                        parentCall.nameAsString == "set" && parentCall.arguments.size == 2 && parentCall.getArgument(0) === ref &&
                            parentCall.scope.orElse(null)?.toString()?.endsWith("entityData") == true -> setCalls += parentCall
                        else -> { allCovered = false; break }
                    }
                }
                if (!allCovered) continue

                val idx = mixinSyncedAttachments.size
                val constName = "${cls.nameAsString.uppercase()}_${fieldName.uppercase()}".replace(Regex("[^A-Z0-9_]"), "_")
                val regPath = "legacy_mixin_data_$idx"
                val valueTypeFqn = runCatching { typeArg.resolve().describe() }.getOrNull()
                    ?: qualifyTypeFromUnit(typeArg.asString(), unit)
                val slot = MixinSyncedAttachment(
                    constName = constName,
                    regPath = regPath,
                    valueTypeFqn = valueTypeFqn,
                    defaultSupplierExpr = qualifyFromUnitImports(defaultExprNode, unit),
                    serializerExpr = qualifyFromUnitImports(init.getArgument(1), unit)
                )
                mixinSyncedAttachments += slot
                val capturedInit = init
                val capturedDefault = defaultExprNode
                val capturedDefineStmt = defineStmt
                val capturedDefineMethod = defineMethod!!
                actions += {
                    // Re-read post-mutation serializer/default after Neo2612NbtContracts has rewritten EntityDataSerializers.COMPOUND_TAG
                    slot.serializerExpr = qualifyFromUnitImports(capturedInit.getArgument(1), unit)
                    slot.defaultSupplierExpr = qualifyFromUnitImports(capturedDefault, unit)
                    for (gc in getCalls) {
                        gc.replace(StaticJavaParser.parseExpression("$helperFqn.get((net.minecraft.world.entity.Entity) (Object) this, $helperFqn.$constName)"))
                    }
                    for (sc in setCalls) {
                        val valArg = sc.getArgument(1)
                        sc.replace(StaticJavaParser.parseExpression("$helperFqn.set((net.minecraft.world.entity.Entity) (Object) this, $helperFqn.$constName, ${valArg.clone()})"))
                    }
                    if (capturedDefineStmt.parentNode.isPresent) capturedDefineStmt.remove()
                    if (capturedDefineMethod.body.map { it.statements.isEmpty() }.orElse(false) && capturedDefineMethod.parentNode.isPresent) {
                        capturedDefineMethod.remove()
                    }
                    if (field.parentNode.isPresent) field.remove()
                }
            }
        }
    }

    /**
     * Generic 1.21.1 -> 26.1.2 Mixin target adaptations (zero reflection):
     * - Entity/LivingEntity/Mob/Player @Inject on addAdditionalSaveData/readAdditionalSaveData(CompoundTag, CallbackInfo) -> ValueOutput/ValueInput.
     * - @Mixin(Level.class) @Shadow public boolean isClientSide -> private (26.1.2 narrowed visibility).
     * - @Mixin(MinecraftServer.class) @Inject(runServer, INVOKE startMetricsRecordingTick) -> createProfiler.
     * - @Mixin(ServerLevel/ClientLevel) @ModifyConstant(tickTime, longValue = 1L, expect = 2) -> expect = 1.
     * - @Mixin(SmithingMenu.class) @ModifyExpressionValue(createResult, RecipeManager#getRecipesFor) -> getRecipeFor(Optional).
     * - @Mixin(ClientLevel.class) @Inject(getStarBrightness, RETURN) -> SkyRenderer#extractRenderState hook.
     * - @Mixin(SplashRenderer.class) String splash -> Component splash, render -> extractRenderState, 16776960 color -> @ModifyArg on ActiveTextCollector.accept.
     */
    private fun planAdditionalMixins(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val mixinAnn = cls.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: continue
            val targets = mixinAnn.findAll(ClassExpr::class.java).mapNotNull { ce ->
                runCatching { ce.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                    ?: ce.type.asString()
            }.toSet()
            val simpleTargets = targets.map { it.substringAfterLast('.') }.toSet()

            // 1. Entity / LivingEntity / Mob / Player save-data @Inject(CompoundTag, CallbackInfo) -> ValueOutput / ValueInput
            if (simpleTargets.any { it in setOf("Entity", "LivingEntity", "Mob", "Player", "ServerPlayer", "PathfinderMob") }) {
                val helper = "$compatPkg.LegacyEntityValueIo"
                for (m in cls.methods) {
                    val inj = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } ?: continue
                    val methodStrings = inj.findAll(StringLiteralExpr::class.java).map { it.asString() }
                    val isWrite = methodStrings.any { it == "addAdditionalSaveData" || it.startsWith("addAdditionalSaveData(") }
                    val isRead = methodStrings.any { it == "readAdditionalSaveData" || it.startsWith("readAdditionalSaveData(") }
                    if (!isWrite && !isRead) continue
                    if (m.parameters.size != 2) continue
                    val p0 = m.getParameter(0)
                    val p1 = m.getParameter(1)
                    if (p0.type.asString().substringAfterLast('.') != "CompoundTag" ||
                        p1.type.asString().substringBefore('<').substringAfterLast('.') != "CallbackInfo"
                    ) continue
                    val body = m.body.orElse(null) ?: continue
                    entityValueIoUsed = true
                    val origParamName = p0.nameAsString
                    actions += {
                        for (lit in inj.findAll(StringLiteralExpr::class.java)) {
                            if (isWrite && "Lnet/minecraft/nbt/CompoundTag;" in lit.asString()) {
                                lit.setString(lit.asString().replace("Lnet/minecraft/nbt/CompoundTag;", "Lnet/minecraft/world/level/storage/ValueOutput;"))
                            } else if (isRead && "Lnet/minecraft/nbt/CompoundTag;" in lit.asString()) {
                                lit.setString(lit.asString().replace("Lnet/minecraft/nbt/CompoundTag;", "Lnet/minecraft/world/level/storage/ValueInput;"))
                            }
                        }
                        if (isWrite) {
                            p0.setType(StaticJavaParser.parseType("net.minecraft.world.level.storage.ValueOutput"))
                            p0.setName("modporter\$valueOut")
                            val origStmts = body.statements.map { it.clone() }
                            val wrapped = BlockStmt()
                            wrapped.addStatement(StaticJavaParser.parseStatement("net.minecraft.nbt.CompoundTag $origParamName = new net.minecraft.nbt.CompoundTag();"))
                            val tryStmt = StaticJavaParser.parseStatement("try {} finally { $helper.writeTag(modporter\$valueOut, $origParamName); }").asTryStmt()
                            val inner = BlockStmt()
                            origStmts.forEach { inner.addStatement(it) }
                            tryStmt.setTryBlock(inner)
                            wrapped.addStatement(tryStmt)
                            m.setBody(wrapped)
                        } else {
                            p0.setType(StaticJavaParser.parseType("net.minecraft.world.level.storage.ValueInput"))
                            p0.setName("modporter\$valueIn")
                            val origStmts = body.statements.map { it.clone() }
                            val wrapped = BlockStmt()
                            wrapped.addStatement(StaticJavaParser.parseStatement("net.minecraft.nbt.CompoundTag $origParamName = $helper.readTag(modporter\$valueIn);"))
                            origStmts.forEach { wrapped.addStatement(it) }
                            m.setBody(wrapped)
                        }
                    }
                }
            }

            // 2. @Mixin(Level.class): @Shadow public boolean isClientSide -> private
            if ("Level" in simpleTargets) {
                for (field in cls.fields) {
                    if (field.annotations.none { it.nameAsString.substringAfterLast('.') == "Shadow" }) continue
                    if (field.variables.any { it.nameAsString == "isClientSide" } && field.isPublic) {
                        actions += {
                            field.removeModifier(Modifier.Keyword.PUBLIC)
                            field.addModifier(Modifier.Keyword.PRIVATE)
                        }
                    }
                }
            }

            // 3. @Mixin(MinecraftServer.class): startMetricsRecordingTick()V -> createProfiler()Lnet/minecraft/util/profiling/ProfilerFiller;
            if ("MinecraftServer" in simpleTargets) {
                for (m in cls.methods) {
                    for (ann in m.annotations) {
                        for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                            if (lit.asString() == "Lnet/minecraft/server/MinecraftServer;startMetricsRecordingTick()V") {
                                actions += {
                                    lit.setString("Lnet/minecraft/server/MinecraftServer;createProfiler()Lnet/minecraft/util/profiling/ProfilerFiller;")
                                }
                            }
                        }
                    }
                }
            }

            // 4. @Mixin(ServerLevel.class / ClientLevel.class): tickTime @ModifyConstant(longValue = 1L, expect = 2) -> expect = 1
            if ("ServerLevel" in simpleTargets || "ClientLevel" in simpleTargets) {
                for (m in cls.methods) {
                    val mc = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "ModifyConstant" } as? NormalAnnotationExpr ?: continue
                    val isTickTime = mc.pairs.any { p ->
                        p.nameAsString == "method" && p.value.findAll(StringLiteralExpr::class.java).any {
                            it.asString() == "tickTime" || it.asString().startsWith("tickTime(")
                        }
                    }
                    val hasLongOne = mc.pairs.any { p ->
                        p.nameAsString == "constant" && p.value.toString().contains("longValue") && p.value.toString().contains("1L")
                    }
                    if (!isTickTime || !hasLongOne) continue
                    val expectPair = mc.pairs.firstOrNull { it.nameAsString == "expect" && it.value.toString() == "2" } ?: continue
                    actions += { expectPair.setValue(StaticJavaParser.parseExpression("1")) }
                }
            }

            // 5. @Mixin(SmithingMenu.class): @ModifyExpressionValue createResult RecipeManager#getRecipesFor -> getRecipeFor(Optional)
            if ("SmithingMenu" in simpleTargets) {
                for (m in cls.methods) {
                    val mev = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "ModifyExpressionValue" } ?: continue
                    val targetLit = mev.findAll(StringLiteralExpr::class.java).firstOrNull {
                        "RecipeManager;getRecipesFor(" in it.asString() && "Ljava/util/List;" in it.asString()
                    } ?: continue
                    if (m.parameters.isEmpty()) continue
                    val p0 = m.getParameter(0)
                    val p0TypeText = p0.type.asString()
                    if (!p0TypeText.startsWith("List<") && !p0TypeText.startsWith("java.util.List<")) continue
                    val body = m.body.orElse(null) ?: continue
                    val origName = p0.nameAsString
                    val elemType = p0TypeText.substringAfter('<').substringBeforeLast('>')
                    actions += {
                        targetLit.setString("Lnet/minecraft/world/item/crafting/RecipeManager;getRecipeFor(Lnet/minecraft/world/item/crafting/RecipeType;Lnet/minecraft/world/item/crafting/RecipeInput;Lnet/minecraft/world/level/Level;)Ljava/util/Optional;")
                        m.setType(StaticJavaParser.parseType("java.util.Optional<$elemType>"))
                        p0.setType(StaticJavaParser.parseType("java.util.Optional<$elemType>"))
                        p0.setName("modporter\$opt")
                        val returns = body.findAll(ReturnStmt::class.java)
                        for (ret in returns) {
                            val expr = ret.expression.orElse(null) ?: continue
                            val helperExpr = "((java.util.function.Function<java.util.List<$elemType>, java.util.Optional<$elemType>>) modporter\$list -> modporter\$list == null || modporter\$list.isEmpty() ? java.util.Optional.empty() : java.util.Optional.of(modporter\$list.get(0))).apply(${expr.clone()})"
                            ret.setExpression(StaticJavaParser.parseExpression(helperExpr))
                        }
                        val origStmts = body.statements.map { it.clone() }
                        val wrapped = BlockStmt()
                        wrapped.addStatement(StaticJavaParser.parseStatement("java.util.List<$elemType> $origName = modporter\$opt.map(java.util.List::of).orElse(java.util.List.of());"))
                        origStmts.forEach { wrapped.addStatement(it) }
                        m.setBody(wrapped)
                    }
                }
            }

            // 6. @Mixin(ClientLevel.class): @Inject(getStarBrightness, RETURN) -> SkyRenderer#extractRenderState hook
            if ("ClientLevel" in simpleTargets) {
                for (m in cls.methods) {
                    val inj = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } ?: continue
                    val isStar = inj.findAll(StringLiteralExpr::class.java).any {
                        it.asString() == "getStarBrightness" || it.asString().startsWith("getStarBrightness(")
                    }
                    if (!isStar || m.parameters.size != 2) continue
                    val p0 = m.getParameter(0)
                    val p1 = m.getParameter(1)
                    if (p0.type.asString() != "float" || p1.type.asString().substringBefore('<').substringAfterLast('.') != "CallbackInfoReturnable") continue
                    val body = m.body.orElse(null) ?: continue
                    starBrightnessHookUsed = true
                    registerStarBrightnessMixin()
                    val hook = "$clientPkg.LegacyStarBrightnessHook"
                    val ptName = p0.nameAsString
                    val cirName = p1.nameAsString
                    actions += {
                        val bodyClone = body.clone()
                        for (ce in bodyClone.findAll(com.github.javaparser.ast.expr.CastExpr::class.java)) {
                            if (ce.type.asString().substringAfterLast('.') == "ClientLevel" && ce.expression.toString().contains("this")) {
                                ce.replace(NameExpr("modporter\$level"))
                            }
                        }
                        for (te in bodyClone.findAll(ThisExpr::class.java)) {
                            te.replace(NameExpr("modporter\$level"))
                        }
                        inj.replace(
                            StaticJavaParser.parseAnnotation(
                                "@org.spongepowered.asm.mixin.injection.Inject(method = \"tickTime\", at = @org.spongepowered.asm.mixin.injection.At(\"HEAD\"))"
                            )
                        )
                        m.parameters.clear()
                        m.addParameter(StaticJavaParser.parseParameter("org.spongepowered.asm.mixin.injection.callback.CallbackInfo modporter\$ci"))
                        val regBody = BlockStmt()
                        regBody.addStatement(
                            StaticJavaParser.parseStatement(
                                """$hook.setHandler((net.minecraft.client.multiplayer.ClientLevel modporter${'$'}level, float $ptName, float modporter${'$'}orig) -> {
                                    org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Float> $cirName = new org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<>("getStarBrightness", true, modporter${'$'}orig);
                                    $bodyClone
                                    return $cirName.isCancelled() ? $cirName.getReturnValue() : modporter${'$'}orig;
                                });""".trimIndent()
                            )
                        )
                        m.setBody(regBody)
                    }
                }
            }

            // 7. @Mixin(SplashRenderer.class): splash String -> Component, render -> extractRenderState, 16776960 color -> @ModifyArg
            if ("SplashRenderer" in simpleTargets) {
                var rewroteSplashField = false
                for (field in cls.fields) {
                    if (field.annotations.none { it.nameAsString.substringAfterLast('.') == "Shadow" }) continue
                    val v = field.variables.firstOrNull { it.nameAsString == "splash" && it.type.asString().substringAfterLast('.') == "String" } ?: continue
                    rewroteSplashField = true
                    actions += { v.setType(StaticJavaParser.parseType("net.minecraft.network.chat.Component")) }
                }
                for (m in cls.methods) {
                    val body = m.body.orElse(null)
                    if (rewroteSplashField && body != null) {
                        for (assign in body.findAll(AssignExpr::class.java)) {
                            val targetStr = assign.target.toString()
                            if (targetStr == "splash" || targetStr == "this.splash") {
                                val rhs = assign.value
                                actions += {
                                    assign.setValue(StaticJavaParser.parseExpression("net.minecraft.network.chat.Component.literal(${rhs.clone()})"))
                                }
                            }
                        }
                        for (ne in body.findAll(NameExpr::class.java)) {
                            if (ne.nameAsString != "splash") continue
                            val p = ne.parentNode.orElse(null)
                            if (p is AssignExpr && p.target === ne) continue
                            if (p is FieldAccessExpr && p.scope === ne) continue
                            actions += {
                                ne.replace(StaticJavaParser.parseExpression("(this.splash == null ? \"\" : this.splash.getString())"))
                            }
                        }
                    }
                    val inj = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" }
                    if (inj != null && inj.findAll(StringLiteralExpr::class.java).any { "render(Lnet/minecraft/client/gui/GuiGraphics;ILnet/minecraft/client/gui/Font;I)V" in it.asString() || it.asString() == "render" }) {
                        actions += {
                            for (lit in inj.findAll(StringLiteralExpr::class.java)) {
                                if ("render(Lnet/minecraft/client/gui/GuiGraphics;ILnet/minecraft/client/gui/Font;I)V" in lit.asString() || lit.asString() == "render") {
                                    lit.setString("extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;ILnet/minecraft/client/gui/Font;F)V")
                                }
                            }
                            for (atAnn in inj.findAll(AnnotationExpr::class.java).filter { it.nameAsString.substringAfterLast('.') == "At" }) {
                                val atText = atAnn.toString()
                                if ("mulPose" in atText) {
                                    atAnn.replace(StaticJavaParser.parseAnnotation("@org.spongepowered.asm.mixin.injection.At(\"HEAD\")"))
                                } else if ("drawCenteredString" in atText) {
                                    atAnn.replace(StaticJavaParser.parseAnnotation("@org.spongepowered.asm.mixin.injection.At(\"TAIL\")"))
                                }
                            }
                            if (m.parameters.size >= 4 && m.getParameter(3).type.asString() == "int") {
                                m.getParameter(3).setType(StaticJavaParser.parseType("float"))
                            }
                        }
                    }
                    val modConst = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "ModifyConstant" }
                    if (modConst != null && modConst.toString().contains("16776960") && m.parameters.size == 1 && m.type.asString() == "int" && body != null) {
                        val origParam = m.getParameter(0).nameAsString
                        val helperName = "modporter\$${m.nameAsString}_color"
                        actions += {
                            val helper = StaticJavaParser.parseMethodDeclaration("@org.spongepowered.asm.mixin.Unique private int $helperName(int $origParam) ${body.clone()}")
                            cls.addMember(helper)
                            modConst.replace(
                                StaticJavaParser.parseAnnotation(
                                    "@org.spongepowered.asm.mixin.injection.ModifyArg(method = \"extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;ILnet/minecraft/client/gui/Font;F)V\", at = @org.spongepowered.asm.mixin.injection.At(value = \"INVOKE\", target = \"Lnet/minecraft/client/gui/ActiveTextCollector;accept(Lnet/minecraft/client/gui/TextAlignment;IILnet/minecraft/client/gui/ActiveTextCollector\$Parameters;Lnet/minecraft/network/chat/Component;)V\"), index = 4)"
                                )
                            )
                            m.setType(StaticJavaParser.parseType("net.minecraft.network.chat.Component"))
                            m.getParameter(0).setType(StaticJavaParser.parseType("net.minecraft.network.chat.Component"))
                            m.getParameter(0).setName("modporter\$comp")
                            val newBody = BlockStmt()
                            newBody.addStatement(StaticJavaParser.parseStatement("int modporter\$c = $helperName(16776960);"))
                            newBody.addStatement(StaticJavaParser.parseStatement("return modporter\$c == 16776960 ? modporter\$comp : modporter\$comp.copy().withColor(modporter\$c);"))
                            m.setBody(newBody)
                        }
                    }
                }
            }

            // 8. @Mixin(GameRenderer.class): @Redirect(renderLevel, LevelRenderer#renderLevel 7-param) -> 26.1.2 9-param
            if ("GameRenderer" in simpleTargets) {
                val lightHelper = "$clientPkg.LegacyLightTexture"
                for (m in cls.methods) {
                    val redir = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Redirect" } ?: continue
                    val targetLit = redir.findAll(StringLiteralExpr::class.java).firstOrNull {
                        "LevelRenderer;renderLevel(Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/GameRenderer;Lnet/minecraft/client/renderer/LightTexture;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V" in it.asString()
                    } ?: continue
                    if (m.parameters.size != 8) continue
                    val body = m.body.orElse(null) ?: continue
                    onLightTextureUsed()
                    val rendererParam = m.getParameter(0).nameAsString
                    val deltaParam = m.getParameter(1).nameAsString
                    val outlineParam = m.getParameter(2).nameAsString
                    val camParam = m.getParameter(3).nameAsString
                    val gameParam = m.getParameter(4).nameAsString
                    val lightParam = m.getParameter(5).nameAsString
                    val viewParam = m.getParameter(6).nameAsString
                    val projParam = m.getParameter(7).nameAsString
                    actions += {
                        targetLit.setString("Lnet/minecraft/client/renderer/LevelRenderer;renderLevel(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;ZLnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;)V")
                        m.parameters.clear()
                        m.addParameter(StaticJavaParser.parseParameter("net.minecraft.client.renderer.LevelRenderer $rendererParam"))
                        m.addParameter(StaticJavaParser.parseParameter("com.mojang.blaze3d.resource.GraphicsResourceAllocator modporter\$alloc"))
                        m.addParameter(StaticJavaParser.parseParameter("net.minecraft.client.DeltaTracker $deltaParam"))
                        m.addParameter(StaticJavaParser.parseParameter("boolean $outlineParam"))
                        m.addParameter(StaticJavaParser.parseParameter("net.minecraft.client.renderer.state.level.CameraRenderState modporter\$camState"))
                        m.addParameter(StaticJavaParser.parseParameter("org.joml.Matrix4fc modporter\$frustumMat"))
                        m.addParameter(StaticJavaParser.parseParameter("com.mojang.blaze3d.buffers.GpuBufferSlice modporter\$fog"))
                        m.addParameter(StaticJavaParser.parseParameter("org.joml.Vector4f modporter\$fogColor"))
                        m.addParameter(StaticJavaParser.parseParameter("boolean modporter\$renderSky"))
                        m.addParameter(StaticJavaParser.parseParameter("net.minecraft.client.renderer.chunk.ChunkSectionsToRender modporter\$chunks"))
                        for (mc in body.findAll(MethodCallExpr::class.java)) {
                            if (mc.nameAsString == "renderLevel" && mc.arguments.size == 7 &&
                                mc.scope.orElse(null)?.toString() == rendererParam
                            ) {
                                mc.arguments.clear()
                                listOf("modporter\$alloc", deltaParam, outlineParam, "modporter\$camState", "modporter\$frustumMat", "modporter\$fog", "modporter\$fogColor", "modporter\$renderSky", "modporter\$chunks")
                                    .forEach { mc.addArgument(StaticJavaParser.parseExpression(it)) }
                            }
                        }
                        val origStmts = body.statements.map { it.clone() }
                        val wrapped = BlockStmt()
                        wrapped.addStatement(StaticJavaParser.parseStatement("net.minecraft.client.renderer.GameRenderer $gameParam = (net.minecraft.client.renderer.GameRenderer) (Object) this;"))
                        wrapped.addStatement(StaticJavaParser.parseStatement("net.minecraft.client.Camera $camParam = $gameParam.getMainCamera();"))
                        wrapped.addStatement(StaticJavaParser.parseStatement("$lightHelper $lightParam = $lightHelper.INSTANCE;"))
                        wrapped.addStatement(StaticJavaParser.parseStatement("org.joml.Matrix4f $viewParam = new org.joml.Matrix4f(modporter\$frustumMat);"))
                        wrapped.addStatement(StaticJavaParser.parseStatement("org.joml.Matrix4f $projParam = new org.joml.Matrix4f(modporter\$camState.projectionMatrix);"))
                        origStmts.forEach { wrapped.addStatement(it) }
                        m.setBody(wrapped)
                    }
                }
            }

            // 9. @Mixin(VertexBuffer.class): @Inject(method = "draw", at = @At("HEAD")) -> GlCommandEncoder#drawFromBuffers
            if ("VertexBuffer" in simpleTargets) {
                val drawInjects = cls.methods.filter { m ->
                    m.parameters.size == 1 &&
                        m.getParameter(0).type.asString().substringAfterLast('.') == "CallbackInfo" &&
                        m.annotations.any { ann ->
                            ann.nameAsString.substringAfterLast('.') == "Inject" &&
                                ann.findAll(StringLiteralExpr::class.java).any { it.asString() == "draw" || it.asString().startsWith("draw(") }
                        }
                }
                if (drawInjects.isNotEmpty()) {
                    actions += {
                        unit.imports.removeIf { it.nameAsString == "com.mojang.blaze3d.vertex.VertexBuffer" || it.nameAsString.endsWith(".LegacyVertexBuffer") }
                        rewriteVertexBufferMixinTarget(mixinAnn, "com.mojang.blaze3d.opengl.GlCommandEncoder")
                        for (m in drawInjects) {
                            val inj = m.annotations.first { it.nameAsString.substringAfterLast('.') == "Inject" }
                            for (lit in inj.findAll(StringLiteralExpr::class.java)) {
                                if (lit.asString() == "draw" || lit.asString().startsWith("draw(")) {
                                    lit.setString("drawFromBuffers")
                                }
                            }
                            val ciParam = m.getParameter(0).clone()
                            m.parameters.clear()
                            m.addParameter(StaticJavaParser.parseParameter("@org.spongepowered.asm.mixin.injection.Coerce Object modporter\$pass"))
                            m.addParameter(StaticJavaParser.parseParameter("int modporter\$baseVertex"))
                            m.addParameter(StaticJavaParser.parseParameter("int modporter\$firstIndex"))
                            m.addParameter(StaticJavaParser.parseParameter("int modporter\$indexCount"))
                            m.addParameter(StaticJavaParser.parseParameter("com.mojang.blaze3d.vertex.VertexFormat.IndexType modporter\$indexType"))
                            m.addParameter(StaticJavaParser.parseParameter("com.mojang.blaze3d.opengl.GlRenderPipeline modporter\$pipeline"))
                            m.addParameter(StaticJavaParser.parseParameter("int modporter\$instanceCount"))
                            m.addParameter(ciParam)
                        }
                    }
                }
            }

            // 10. @Mixin(Connection.class): send(..., PacketSendListener, ...) -> ChannelFutureListener
            if ("Connection" in simpleTargets) {
                val matchedMethods = mutableListOf<Pair<MethodDeclaration, AnnotationExpr>>()
                for (m in cls.methods) {
                    val ann = m.annotations.firstOrNull {
                        it.nameAsString.substringAfterLast('.') in setOf(
                            "Inject", "Redirect", "ModifyArg", "ModifyVariable", "WrapOperation", "WrapMethod", "WrapWithCondition"
                        ) && it.findAll(StringLiteralExpr::class.java).any { lit ->
                            "Lnet/minecraft/network/PacketSendListener;" in lit.asString()
                        }
                    } ?: continue
                    val pslParams = m.parameters.filter { it.typeAsString.substringAfterLast('.') == "PacketSendListener" }
                    val callsRemovedApi = m.body.orElse(null)?.let { b ->
                        val pslNames = pslParams.map { it.nameAsString }.toSet()
                        b.findAll(MethodCallExpr::class.java).any { c ->
                            c.scope.orElse(null)?.toString() in pslNames && c.nameAsString in setOf("onSuccess", "onFailure")
                        }
                    } ?: false
                    if (!callsRemovedApi) matchedMethods += m to ann
                }
                if (matchedMethods.isNotEmpty()) {
                    actions += {
                        for ((m, ann) in matchedMethods) {
                            for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                                if ("Lnet/minecraft/network/PacketSendListener;" in lit.asString()) {
                                    lit.setString(lit.asString().replace("Lnet/minecraft/network/PacketSendListener;", "Lio/netty/channel/ChannelFutureListener;"))
                                }
                            }
                            for (p in m.parameters) {
                                if (p.typeAsString.substringAfterLast('.') == "PacketSendListener") {
                                    p.setType(StaticJavaParser.parseType("io.netty.channel.ChannelFutureListener"))
                                }
                            }
                        }
                        pruneUnusedImports(unit, "net.minecraft.network.PacketSendListener")
                    }
                }
            }

            // 11. @Mixin(Camera.class): @Inject(setup, HEAD|TAIL|RETURN) -> alignWithEntity(F)V
            if ("Camera" in simpleTargets) {
                for (m in cls.methods) {
                    if (m.isStatic || !m.type.isVoidType || m.parameters.size != 6) continue
                    val pTypes = m.parameters.map { it.typeAsString.substringBefore('<').substringAfterLast('.') }
                    if (pTypes != listOf("BlockGetter", "Entity", "boolean", "boolean", "float", "CallbackInfo")) continue
                    val inj = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } ?: continue
                    val methodLits = annotationStringPairValues(inj, "method").filter {
                        it.asString() == "setup" || it.asString() == "setup(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/world/entity/Entity;ZZF)V"
                    }
                    if (methodLits.isEmpty()) continue
                    val atAnn = singleInjectAtAnnotation(inj) ?: continue
                    val atKind = extractAtValueString(atAnn) ?: continue
                    if (atKind !in setOf("HEAD", "TAIL", "RETURN")) continue
                    val body = m.body.orElse(null) ?: continue
                    val levelName = m.getParameter(0).nameAsString
                    val entityName = m.getParameter(1).nameAsString
                    val detachedName = m.getParameter(2).nameAsString
                    val reversedName = m.getParameter(3).nameAsString
                    actions += {
                        methodLits.forEach { it.setString("alignWithEntity(F)V") }
                        val usedNames = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                        for (idx in 3 downTo 0) m.getParameter(idx).remove()
                        val prepends = mutableListOf<String>()
                        if (levelName in usedNames) {
                            prepends += "net.minecraft.world.level.BlockGetter $levelName = net.minecraft.client.Minecraft.getInstance().level;"
                        }
                        if (entityName in usedNames) {
                            prepends += "net.minecraft.world.entity.Entity $entityName = ((net.minecraft.client.Camera) (Object) this).entity();"
                        }
                        if (detachedName in usedNames) {
                            prepends += "boolean $detachedName = ((net.minecraft.client.Camera) (Object) this).isDetached();"
                        }
                        if (reversedName in usedNames) {
                            prepends += "boolean $reversedName = net.minecraft.client.Minecraft.getInstance().options.getCameraType().isMirrored();"
                        }
                        for (stmt in prepends.asReversed()) {
                            body.addStatement(0, StaticJavaParser.parseStatement(stmt))
                        }
                        pruneUnusedImports(unit, "net.minecraft.world.level.BlockGetter", "net.minecraft.world.entity.Entity")
                    }
                }
            }

            // 12. @Mixin(SoundEngine / SoundManager): play(SoundInstance) void -> SoundEngine.PlayResult
            if ("SoundEngine" in simpleTargets || "SoundManager" in simpleTargets) {
                for (m in cls.methods) {
                    for (ann in m.annotations) {
                        for (lit in ann.findAll(StringLiteralExpr::class.java)) {
                            if (lit.asString() == "play(Lnet/minecraft/client/resources/sounds/SoundInstance;)V") {
                                actions += {
                                    lit.setString("play(Lnet/minecraft/client/resources/sounds/SoundInstance;)Lnet/minecraft/client/sounds/SoundEngine\$PlayResult;")
                                }
                            }
                        }
                    }
                    val wrapMethod = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "WrapMethod" } ?: continue
                    val targetsPlay = annotationStringPairValues(wrapMethod, "method").any {
                        it.asString() == "play" || it.asString().startsWith("play(Lnet/minecraft/client/resources/sounds/SoundInstance;)")
                    }
                    if (!targetsPlay || !m.type.isVoidType || m.parameters.size != 2) continue
                    val p0Simple = m.getParameter(0).typeAsString.substringAfterLast('.')
                    val p1TypeStr = m.getParameter(1).typeAsString
                    val isOpVoid = p1TypeStr.substringBefore('<').substringAfterLast('.') == "Operation" &&
                        (m.getParameter(1).type as? ClassOrInterfaceType)?.typeArguments?.orElse(null)?.singleOrNull()?.asString() == "Void"
                    if (p0Simple != "SoundInstance" || !isOpVoid) continue
                    val body = m.body.orElse(null) ?: continue
                    val opName = m.getParameter(1).nameAsString
                    val opTypePrefix = if ('.' in p1TypeStr.substringBefore('<')) "com.llamalad7.mixinextras.injector.wrapoperation.Operation" else "Operation"
                    actions += {
                        m.setType(StaticJavaParser.parseType("net.minecraft.client.sounds.SoundEngine.PlayResult"))
                        m.getParameter(1).setType(StaticJavaParser.parseType("$opTypePrefix<net.minecraft.client.sounds.SoundEngine.PlayResult>"))
                        val opCalls = body.findAll(MethodCallExpr::class.java).filter {
                            it.scope.orElse(null)?.toString() == opName && it.nameAsString == "call"
                        }
                        for (call in opCalls) {
                            val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: continue
                            val assigned = StaticJavaParser.parseStatement("modporter\$playResult[0] = ${call.clone()};")
                            val parent = stmt.parentNode.orElse(null)
                            if (parent is LambdaExpr && parent.body === stmt) {
                                val block = BlockStmt()
                                block.addStatement(assigned)
                                stmt.replace(block)
                            } else {
                                stmt.replace(assigned)
                            }
                        }
                        for (ret in body.findAll(ReturnStmt::class.java)) {
                            if (ret.expression.isEmpty && isDirectReturnOfCallable(ret, m)) {
                                ret.setExpression(StaticJavaParser.parseExpression("modporter\$playResult[0]"))
                            }
                        }
                        body.addStatement(0, StaticJavaParser.parseStatement(
                            "final net.minecraft.client.sounds.SoundEngine.PlayResult[] modporter\$playResult = { net.minecraft.client.sounds.SoundEngine.PlayResult.NOT_STARTED };"
                        ))
                        val last = body.statements.lastOrNull()
                        if (last !is ReturnStmt && last !is ThrowStmt) {
                            body.addStatement(StaticJavaParser.parseStatement("return modporter\$playResult[0];"))
                        }
                    }
                }
            }

            // 13. @Mixin(KeyboardHandler.class): keyPress -> KeyEvent, charTyped -> CharacterEvent
            if ("KeyboardHandler" in simpleTargets) {
                for (m in cls.methods.toList()) {
                    val invAnn = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Invoker" }
                    if (invAnn != null && m.type.isVoidType && m.parameters.size == 5 &&
                        m.parameters.map { it.typeAsString } == listOf("long", "int", "int", "int", "int")
                    ) {
                        val targetName = (invAnn as? SingleMemberAnnotationExpr)?.let { (it.memberValue as? StringLiteralExpr)?.asString() }
                            ?: annotationStringPairValues(invAnn, "value").firstOrNull()?.asString()
                            ?: invokerDerivedName(m.nameAsString)
                        if (targetName == "keyPress") {
                            val pNames = m.parameters.map { it.nameAsString }
                            val delegateName = "modporter\$invokeKeyPress"
                            actions += {
                                invAnn.remove()
                                if (m.annotations.none { it.nameAsString.substringAfterLast('.') == "Unique" }) {
                                    m.addAnnotation(StaticJavaParser.parseAnnotation("@org.spongepowered.asm.mixin.Unique"))
                                }
                                m.removeModifier(Modifier.Keyword.ABSTRACT)
                                if (cls.isInterface) {
                                    m.addModifier(Modifier.Keyword.DEFAULT)
                                }
                                val bodyBlock = BlockStmt()
                                bodyBlock.addStatement(StaticJavaParser.parseStatement(
                                    "this.$delegateName(${pNames[0]}, ${pNames[3]}, new net.minecraft.client.input.KeyEvent(${pNames[1]}, ${pNames[2]}, ${pNames[4]}));"
                                ))
                                m.setBody(bodyBlock)
                                if (cls.methods.none { it.nameAsString == delegateName }) {
                                    val decl = if (cls.isInterface) {
                                        """
                                        @org.spongepowered.asm.mixin.gen.Invoker("keyPress")
                                        void $delegateName(long window, int action, net.minecraft.client.input.KeyEvent event);
                                        """.trimIndent()
                                    } else {
                                        """
                                        @org.spongepowered.asm.mixin.gen.Invoker("keyPress")
                                        protected abstract void $delegateName(long window, int action, net.minecraft.client.input.KeyEvent event);
                                        """.trimIndent()
                                    }
                                    cls.addMember(StaticJavaParser.parseBodyDeclaration(decl))
                                }
                            }
                            continue
                        }
                    }

                    val inj = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } ?: continue
                    val pTypes = m.parameters.map { it.typeAsString.substringBefore('<').substringAfterLast('.') }
                    val keyLits = annotationStringPairValues(inj, "method").filter {
                        it.asString() == "keyPress" || it.asString() == "keyPress(JIIII)V"
                    }
                    if (keyLits.isNotEmpty() && m.type.isVoidType && !m.isStatic &&
                        pTypes == listOf("long", "int", "int", "int", "int", "CallbackInfo")
                    ) {
                        val body = m.body.orElse(null) ?: continue
                        val windowP = m.getParameter(0).clone()
                        val keyName = m.getParameter(1).nameAsString
                        val scanName = m.getParameter(2).nameAsString
                        val actionP = m.getParameter(3).clone()
                        val modName = m.getParameter(4).nameAsString
                        val ciP = m.getParameter(5).clone()
                        actions += {
                            keyLits.forEach { it.setString("keyPress(JILnet/minecraft/client/input/KeyEvent;)V") }
                            m.parameters.clear()
                            m.addParameter(windowP)
                            m.addParameter(actionP)
                            m.addParameter(StaticJavaParser.parseParameter("net.minecraft.client.input.KeyEvent modporter\$keyEvent"))
                            m.addParameter(ciP)
                            val usedNames = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                            val prepends = mutableListOf<String>()
                            if (keyName in usedNames) prepends += "int $keyName = modporter\$keyEvent.key();"
                            if (scanName in usedNames) prepends += "int $scanName = modporter\$keyEvent.scancode();"
                            if (modName in usedNames) prepends += "int $modName = modporter\$keyEvent.modifiers();"
                            for (stmt in prepends.asReversed()) body.addStatement(0, StaticJavaParser.parseStatement(stmt))
                        }
                        continue
                    }

                    val charLits = annotationStringPairValues(inj, "method").filter {
                        it.asString() == "charTyped" || it.asString() == "charTyped(JII)V"
                    }
                    if (charLits.isNotEmpty() && m.type.isVoidType && !m.isStatic &&
                        pTypes == listOf("long", "int", "int", "CallbackInfo")
                    ) {
                        val body = m.body.orElse(null) ?: continue
                        val windowP = m.getParameter(0).clone()
                        val cpName = m.getParameter(1).nameAsString
                        val modName = m.getParameter(2).nameAsString
                        val ciP = m.getParameter(3).clone()
                        actions += {
                            charLits.forEach { it.setString("charTyped(JLnet/minecraft/client/input/CharacterEvent;)V") }
                            m.parameters.clear()
                            m.addParameter(windowP)
                            m.addParameter(StaticJavaParser.parseParameter("net.minecraft.client.input.CharacterEvent modporter\$charEvent"))
                            m.addParameter(ciP)
                            val usedNames = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                            val prepends = mutableListOf<String>()
                            if (cpName in usedNames) prepends += "int $cpName = modporter\$charEvent.codepoint();"
                            if (modName in usedNames) prepends += "int $modName = 0;"
                            for (stmt in prepends.asReversed()) body.addStatement(0, StaticJavaParser.parseStatement(stmt))
                        }
                    }
                }
            }

            // 14. @Mixin(MouseHandler.class): onPress -> onButton(long, MouseButtonInfo, int)
            if ("MouseHandler" in simpleTargets) {
                for (m in cls.methods) {
                    if (m.isStatic || !m.type.isVoidType || m.parameters.size != 5) continue
                    val pTypes = m.parameters.map { it.typeAsString.substringBefore('<').substringAfterLast('.') }
                    if (pTypes != listOf("long", "int", "int", "int", "CallbackInfo")) continue
                    val inj = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } ?: continue
                    val pressLits = annotationStringPairValues(inj, "method").filter {
                        it.asString() == "onPress" || it.asString() == "onPress(JIII)V"
                    }
                    if (pressLits.isEmpty()) continue
                    val body = m.body.orElse(null) ?: continue
                    val windowP = m.getParameter(0).clone()
                    val btnName = m.getParameter(1).nameAsString
                    val actionP = m.getParameter(2).clone()
                    val modName = m.getParameter(3).nameAsString
                    val ciP = m.getParameter(4).clone()
                    actions += {
                        pressLits.forEach { it.setString("onButton(JLnet/minecraft/client/input/MouseButtonInfo;I)V") }
                        m.parameters.clear()
                        m.addParameter(windowP)
                        m.addParameter(StaticJavaParser.parseParameter("net.minecraft.client.input.MouseButtonInfo modporter\$buttonInfo"))
                        m.addParameter(actionP)
                        m.addParameter(ciP)
                        val usedNames = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                        val prepends = mutableListOf<String>()
                        if (btnName in usedNames) prepends += "int $btnName = modporter\$buttonInfo.button();"
                        if (modName in usedNames) prepends += "int $modName = modporter\$buttonInfo.modifiers();"
                        for (stmt in prepends.asReversed()) body.addStatement(0, StaticJavaParser.parseStatement(stmt))
                    }
                }
            }

            // 15. @Mixin(GameRenderer.class): getProjectionMatrix -> Camera#setupPerspective/extractRenderState hooks
            if ("GameRenderer" in simpleTargets) {
                val projMethodNames = setOf(
                    "getProjectionMatrix",
                    "getProjectionMatrix(D)Lorg/joml/Matrix4f;",
                    "getProjectionMatrix(F)Lorg/joml/Matrix4f;"
                )
                val nearPlaneHandlers = mutableListOf<Pair<MethodDeclaration, AnnotationExpr>>()
                val projectionObservers = mutableListOf<Pair<MethodDeclaration, AnnotationExpr>>()
                for (m in cls.methods) {
                    val modArg = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "ModifyArg" }
                    if (modArg != null &&
                        annotationStringPairValues(modArg, "method").any { it.asString() in projMethodNames } &&
                        m.typeAsString == "float" && m.parameters.size == 1 && m.getParameter(0).typeAsString == "float"
                    ) {
                        val atAnn = singleInjectAtAnnotation(modArg)
                        val indexVal = (modArg as? NormalAnnotationExpr)?.pairs?.firstOrNull { it.nameAsString == "index" }?.value?.toString()
                        if (atAnn != null && extractAtValueString(atAnn) == "INVOKE" && indexVal == "2" &&
                            atAnn.findAll(StringLiteralExpr::class.java).any { it.asString() == "Lorg/joml/Matrix4f;perspective(FFFF)Lorg/joml/Matrix4f;" }
                        ) {
                            nearPlaneHandlers += m to modArg
                        }
                    }
                    val inj = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" }
                    if (inj != null &&
                        annotationStringPairValues(inj, "method").any { it.asString() in projMethodNames } &&
                        m.type.isVoidType && m.parameters.size == 2 &&
                        m.getParameter(0).typeAsString in setOf("double", "float") &&
                        m.getParameter(1).typeAsString.substringBefore('<').substringAfterLast('.') == "CallbackInfoReturnable"
                    ) {
                        val atAnn = singleInjectAtAnnotation(inj)
                        if (atAnn != null && extractAtValueString(atAnn) == "RETURN") {
                            projectionObservers += m to inj
                        }
                    }
                }
                if (nearPlaneHandlers.isNotEmpty() || projectionObservers.isNotEmpty()) {
                    cameraProjectionHookUsed = true
                    registerCameraProjectionMixin()
                    val hook = "$clientPkg.LegacyCameraProjectionHook"
                    actions += {
                        val statements = mutableListOf<String>()
                        for ((m, ann) in nearPlaneHandlers) {
                            ann.remove()
                            if (m.annotations.none { it.nameAsString.substringAfterLast('.') == "Unique" }) {
                                m.addAnnotation(StaticJavaParser.parseAnnotation("@org.spongepowered.asm.mixin.Unique"))
                            }
                            val callPrefix = if (m.isStatic) m.nameAsString else "this.${m.nameAsString}"
                            statements += "$hook.putNearPlaneModifier(\"${cls.nameAsString}#${m.nameAsString}\", modporter\$zNear -> $callPrefix(modporter\$zNear));"
                        }
                        for ((m, ann) in projectionObservers) {
                            ann.remove()
                            if (m.annotations.none { it.nameAsString.substringAfterLast('.') == "Unique" }) {
                                m.addAnnotation(StaticJavaParser.parseAnnotation("@org.spongepowered.asm.mixin.Unique"))
                            }
                            val callPrefix = if (m.isStatic) m.nameAsString else "this.${m.nameAsString}"
                            val fovExpr = if (m.getParameter(0).typeAsString == "float") "(float) modporter\$fov" else "modporter\$fov"
                            statements += """
                                $hook.putProjectionObserver("${cls.nameAsString}#${m.nameAsString}", (modporter${'$'}fov, modporter${'$'}mat) -> {
                                    org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<org.joml.Matrix4f> modporter${'$'}cir =
                                        new org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<>("getProjectionMatrix", true, modporter${'$'}mat);
                                    $callPrefix($fovExpr, modporter${'$'}cir);
                                    if (modporter${'$'}cir.isCancelled() && modporter${'$'}cir.getReturnValue() != null && modporter${'$'}cir.getReturnValue() != modporter${'$'}mat) {
                                        modporter${'$'}mat.set(modporter${'$'}cir.getReturnValue());
                                    }
                                });
                            """.trimIndent()
                        }
                        val regName = "modporter\$registerCameraProjectionHooks"
                        if (cls.methods.none { it.nameAsString == regName }) {
                            cls.addMember(StaticJavaParser.parseBodyDeclaration("""
                                @org.spongepowered.asm.mixin.injection.Inject(
                                    method = "<init>(Lnet/minecraft/client/Minecraft;Lnet/minecraft/client/renderer/ItemInHandRenderer;Lnet/minecraft/client/renderer/RenderBuffers;Lnet/minecraft/client/resources/model/ModelManager;)V",
                                    at = @org.spongepowered.asm.mixin.injection.At("TAIL")
                                )
                                private void $regName(
                                    net.minecraft.client.Minecraft modporter${'$'}mc,
                                    net.minecraft.client.renderer.ItemInHandRenderer modporter${'$'}hand,
                                    net.minecraft.client.renderer.RenderBuffers modporter${'$'}buffers,
                                    net.minecraft.client.resources.model.ModelManager modporter${'$'}models,
                                    org.spongepowered.asm.mixin.injection.callback.CallbackInfo modporter${'$'}ci
                                ) {
                                    ${statements.joinToString("\n")}
                                }
                            """.trimIndent()))
                        }
                        pruneUnusedImports(unit, "org.spongepowered.asm.mixin.injection.ModifyArg")
                    }
                }
            }

            // 16. @Mixin(EntityRenderDispatcher.class): cancellable @Inject(render, HEAD) -> shouldRender
            if ("EntityRenderDispatcher" in simpleTargets) {
                for (m in cls.methods) {
                    if (m.isStatic || !m.type.isVoidType || m.parameters.size != 10) continue
                    val tailTypes = m.parameters.drop(1).map { it.typeAsString.substringBefore('<').substringAfterLast('.') }
                    if (tailTypes != listOf("double", "double", "double", "float", "float", "PoseStack", "MultiBufferSource", "int", "CallbackInfo")) continue
                    val inj = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } ?: continue
                    val renderLits = annotationStringPairValues(inj, "method").filter {
                        it.asString() == "render" ||
                            it.asString() == "render(Lnet/minecraft/world/entity/Entity;DDDFFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V"
                    }
                    if (renderLits.isEmpty()) continue
                    val atAnn = singleInjectAtAnnotation(inj) ?: continue
                    if (extractAtValueString(atAnn) != "HEAD") continue
                    val isCancellable = (inj as? NormalAnnotationExpr)?.pairs
                        ?.firstOrNull { it.nameAsString == "cancellable" }
                        ?.let { (it.value as? BooleanLiteralExpr)?.value == true } == true
                    if (!isCancellable) continue
                    val body = m.body.orElse(null) ?: continue
                    val ignoredParamNames = (1..8).map { m.getParameter(it).nameAsString }.toSet()
                    if (body.findAll(NameExpr::class.java).any { it.nameAsString in ignoredParamNames }) continue
                    val ciName = m.getParameter(9).nameAsString
                    val badCiUse = body.findAll(NameExpr::class.java).any { ne ->
                        ne.nameAsString == ciName &&
                            ((ne.parentNode.orElse(null) as? MethodCallExpr)?.let { c ->
                                c.scope.orElse(null) === ne && c.nameAsString in setOf("cancel", "isCancelled")
                            } != true)
                    }
                    if (badCiUse) continue
                    actions += {
                        renderLits.forEach {
                            it.setString("shouldRender(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDD)Z")
                        }
                        for (call in body.findAll(MethodCallExpr::class.java)) {
                            if (call.scope.orElse(null)?.toString() == ciName && call.nameAsString == "cancel" && call.arguments.isEmpty()) {
                                call.setName("setReturnValue")
                                call.addArgument(BooleanLiteralExpr(false))
                            }
                        }
                        for (idx in 8 downTo 4) m.getParameter(idx).remove()
                        m.parameters.add(1, StaticJavaParser.parseParameter("net.minecraft.client.renderer.culling.Frustum modporter\$frustum"))
                        m.getParameter(m.parameters.size - 1).setType(
                            StaticJavaParser.parseType("org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean>")
                        )
                        pruneUnusedImports(
                            unit,
                            "com.mojang.blaze3d.vertex.PoseStack",
                            "net.minecraft.client.renderer.MultiBufferSource",
                            "org.spongepowered.asm.mixin.injection.callback.CallbackInfo"
                        )
                    }
                }
            }

            // 17. @Mixin(RenderSystem.class): flipFrame + glfwSwapBuffers -> GlDevice#presentFrame
            if ("RenderSystem" in simpleTargets && targets.size == 1) {
                val mixinMembers = cls.methods.filter { m ->
                    m.annotations.any {
                        it.nameAsString.substringAfterLast('.') in setOf(
                            "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant",
                            "WrapOperation", "WrapMethod", "WrapWithCondition", "Shadow", "Accessor", "Invoker"
                        )
                    }
                }
                val hasMixinFields = cls.fields.any { f ->
                    f.annotations.any { it.nameAsString.substringAfterLast('.') in setOf("Shadow", "Accessor") }
                }
                val flipHandlers = mixinMembers.mapNotNull { m ->
                    val ann = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') in setOf("Redirect", "WrapOperation") }
                        ?: return@mapNotNull null
                    val flipLits = annotationStringPairValues(ann, "method").filter {
                        it.asString() == "flipFrame" || it.asString() == "flipFrame(J)V"
                    }
                    val hasSwapTarget = ann.findAll(StringLiteralExpr::class.java).any {
                        it.asString() == "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V"
                    }
                    if (flipLits.isNotEmpty() && hasSwapTarget) Triple(m, ann, flipLits) else null
                }
                if (!hasMixinFields && mixinMembers.isNotEmpty() && flipHandlers.size == mixinMembers.size) {
                    actions += {
                        rewriteVertexBufferMixinTarget(mixinAnn, "com.mojang.blaze3d.opengl.GlDevice", setOf("RenderSystem"), forceRemapFalse = true)
                        for ((m, _, flipLits) in flipHandlers) {
                            flipLits.forEach { it.setString("presentFrame") }
                            m.removeModifier(Modifier.Keyword.STATIC)
                        }
                        pruneUnusedImports(unit, RENDER_SYSTEM)
                    }
                }
            }

            // 18. @Mixin(StructureUtils.class): @Inject(encaseStructure, HEAD) -> TestInstanceBlockEntity#encaseStructure
            if ("StructureUtils" in simpleTargets && targets.size == 1) {
                val mixinMembers = cls.methods.filter { m ->
                    m.annotations.any {
                        it.nameAsString.substringAfterLast('.') in setOf(
                            "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant",
                            "WrapOperation", "WrapMethod", "WrapWithCondition", "Shadow", "Accessor", "Invoker"
                        )
                    }
                }
                val hasMixinFields = cls.fields.any { f ->
                    f.annotations.any { it.nameAsString.substringAfterLast('.') in setOf("Shadow", "Accessor") }
                }
                val encaseHandlers = mixinMembers.mapNotNull { m ->
                    val inj = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" }
                        ?: return@mapNotNull null
                    val encaseLits = annotationStringPairValues(inj, "method").filter {
                        it.asString() == "encaseStructure" ||
                            it.asString() == "encaseStructure(Lnet/minecraft/world/phys/AABB;Lnet/minecraft/server/level/ServerLevel;Z)V"
                    }
                    val atAnn = singleInjectAtAnnotation(inj) ?: return@mapNotNull null
                    val pTypes = m.parameters.map { it.typeAsString.substringBefore('<').substringAfterLast('.') }
                    if (encaseLits.isNotEmpty() && extractAtValueString(atAnn) == "HEAD" &&
                        m.type.isVoidType && m.parameters.size == 4 &&
                        pTypes == listOf("AABB", "ServerLevel", "boolean", "CallbackInfo") &&
                        m.body.isPresent
                    ) {
                        Triple(m, encaseLits, m.body.get())
                    } else {
                        null
                    }
                }
                if (!hasMixinFields && mixinMembers.isNotEmpty() && encaseHandlers.size == mixinMembers.size) {
                    actions += {
                        for (ce in mixinAnn.findAll(ClassExpr::class.java)) {
                            if (ce.type.asString().substringAfterLast('.') == "StructureUtils") {
                                ce.setType(StaticJavaParser.parseType("net.minecraft.world.level.block.entity.TestInstanceBlockEntity"))
                            }
                        }
                        for ((m, encaseLits, body) in encaseHandlers) {
                            encaseLits.forEach {
                                if (it.asString() != "encaseStructure") it.setString("encaseStructure()V")
                            }
                            m.removeModifier(Modifier.Keyword.STATIC)
                            val boundsName = m.getParameter(0).nameAsString
                            val levelName = m.getParameter(1).nameAsString
                            val roofName = m.getParameter(2).nameAsString
                            val usedNames = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                            for (idx in 2 downTo 0) m.getParameter(idx).remove()
                            val prepends = mutableListOf<String>()
                            if (boundsName in usedNames) {
                                prepends += "net.minecraft.world.phys.AABB $boundsName = ((net.minecraft.world.level.block.entity.TestInstanceBlockEntity) (Object) this).getStructureBounds();"
                            }
                            if (levelName in usedNames) {
                                prepends += "net.minecraft.server.level.ServerLevel $levelName = (net.minecraft.server.level.ServerLevel) ((net.minecraft.world.level.block.entity.TestInstanceBlockEntity) (Object) this).getLevel();"
                            }
                            if (roofName in usedNames) {
                                prepends += "boolean $roofName = !((net.minecraft.world.level.block.entity.TestInstanceBlockEntity) (Object) this).getTestHolder().map(h -> h.value().skyAccess()).orElse(false);"
                            }
                            for (stmt in prepends.asReversed()) body.addStatement(0, StaticJavaParser.parseStatement(stmt))
                        }
                        pruneUnusedImports(
                            unit,
                            "net.minecraft.gametest.framework.StructureUtils",
                            "net.minecraft.world.phys.AABB",
                            "net.minecraft.server.level.ServerLevel"
                        )
                    }
                }
            }
        }
    }

    private fun planItemStackAndTransforms(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            if (fa.nameAsString != "ITEM_NON_AIR_CODEC") continue
            val sc = fa.scope.toString()
            if (sc == "ItemStack" || sc == ITEM_STACK) {
                actions += { fa.replace(StaticJavaParser.parseExpression("net.minecraft.world.item.Item.CODEC")) }
            }
        }
        for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
            if (ref.identifier != "getItemHolder") continue
            val sc = (ref.scope as? TypeExpr)?.type?.asString()?.substringAfterLast('.')
            if (sc == "ItemStack") {
                actions += { ref.setIdentifier("typeHolder") }
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "getItemHolder" && call.arguments.isEmpty() && call.scope.isPresent) {
                val recv = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
                if (recv == ITEM_STACK) {
                    actions += { call.setName("typeHolder") }
                }
            } else if (call.nameAsString == "hasTransform" && call.arguments.size == 1 && call.scope.isPresent) {
                val recv = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
                if (recv == ITEM_TRANSFORMS || recv == "net.minecraft.client.resources.model.cuboid.ItemTransforms") {
                    val sc = call.scope.get()
                    val arg = call.getArgument(0)
                    actions += {
                        val replacement = StaticJavaParser.parseExpression<Expression>(
                            "(${sc.clone()}.getTransform(${arg.clone()}) != net.minecraft.client.resources.model.cuboid.ItemTransform.NO_TRANSFORM)"
                        )
                        call.replace(replacement)
                    }
                }
            }
        }
    }

    private fun planItemOverride(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val hasImport = unit.imports.any {
            it.nameAsString == ITEM_OVERRIDE || it.nameAsString.startsWith("$ITEM_OVERRIDE.") ||
                (it.isAsterisk && it.nameAsString == "net.minecraft.client.renderer.block.model")
        }
        val usesType = unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "ItemOverride" } ||
            unit.findAll(NameExpr::class.java).any { it.nameAsString == "ItemOverride" }
        if (!hasImport || !usesType) return
        val target = "$modelPkg.LegacyItemOverride"
        itemOverrideUsed = true
        for (imp in unit.imports.toList()) {
            if (imp.nameAsString == ITEM_OVERRIDE) {
                actions += { imp.setName(target) }
            } else if (imp.nameAsString.startsWith("$ITEM_OVERRIDE.")) {
                actions += { imp.setName(target + imp.nameAsString.removePrefix(ITEM_OVERRIDE)) }
            }
        }
        for (cit in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (cit.nameAsString != "ItemOverride") continue
            val qn = runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull()
            if (qn == null || qn == ITEM_OVERRIDE) {
                actions += {
                    cit.setScope(StaticJavaParser.parseClassOrInterfaceType(modelPkg))
                    cit.setName("LegacyItemOverride")
                }
            }
        }
        for (ce in unit.findAll(ClassExpr::class.java)) {
            val t = ce.type as? ClassOrInterfaceType ?: continue
            if (t.nameAsString == "ItemOverride") {
                actions += {
                    t.setScope(StaticJavaParser.parseClassOrInterfaceType(modelPkg))
                    t.setName("LegacyItemOverride")
                }
            }
        }
    }

    private fun planTooltipColorListener(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (m in unit.findAll(MethodDeclaration::class.java)) {
            if (m.annotations.none { it.nameAsString.substringAfterLast('.') == "SubscribeEvent" }) continue
            val param = m.parameters.singleOrNull() ?: continue
            val pType = param.type as? ClassOrInterfaceType ?: continue
            val pFqn = runCatching { pType.resolve().asReferenceType().qualifiedName }.getOrNull()
            if (pFqn != RENDER_TOOLTIP_COLOR && pType.asString() != "RenderTooltipEvent.Color") continue
            val body = m.body.orElse(null) ?: continue
            val evName = param.nameAsString
            val calls = body.findAll(MethodCallExpr::class.java)
                .filter { (it.scope.orElse(null) as? NameExpr)?.nameAsString == evName }
            val unsupported = calls.firstOrNull { it.nameAsString !in BASE_TOOLTIP_METHODS }
            require(unsupported == null) {
                "RenderTooltipEvent.Color listener in ${m.nameAsString} calls removed tooltip color member ${unsupported!!.nameAsString}, which 26.1.2 removed"
            }
            actions += {
                param.setType(StaticJavaParser.parseType("net.neoforged.neoforge.client.event.RenderTooltipEvent.Pre"))
            }
        }
    }

    private fun planMobEffectTextures(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val hasRef = unit.imports.any { it.nameAsString == MOB_EFFECT_TEXTURES } ||
            unit.findAll(MethodCallExpr::class.java).any { it.nameAsString == "getMobEffectTextures" && it.arguments.isEmpty() }
        if (!hasRef) return
        val helper = "$clientPkg.LegacyMobEffectTextures"
        mobEffectTexturesUsed = true
        for (imp in unit.imports.toList()) {
            if (imp.nameAsString == MOB_EFFECT_TEXTURES) {
                actions += { imp.setName(helper) }
            }
        }
        for (cit in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (cit.nameAsString == "MobEffectTextureManager") {
                actions += {
                    cit.setScope(StaticJavaParser.parseClassOrInterfaceType(clientPkg))
                    cit.setName("LegacyMobEffectTextures")
                }
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "getMobEffectTextures" && call.arguments.isEmpty()) {
                val recv = call.scope.orElse(null)?.let { runCatching { Neo2612Resolution.type(it, types).describe() }.getOrNull() }
                if (recv == null || recv == "net.minecraft.client.Minecraft") {
                    actions += { call.replace(StaticJavaParser.parseExpression("$helper.INSTANCE")) }
                }
            }
        }
    }

    private fun planRenderSystemRunAsFancy(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val helper = "$clientPkg.LegacyRenderSystem"
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "runAsFancy" || call.arguments.size != 1) continue
            val sc = call.scope.orElse(null)?.toString() ?: continue
            if (sc != "RenderSystem" && sc != RENDER_SYSTEM) continue
            renderSystemUsed = true
            actions += { call.setScope(StaticJavaParser.parseExpression(helper)) }
        }
    }

    private fun planDebugPackets(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val hasImport = unit.imports.any { it.nameAsString == DEBUG_PACKETS }
        if (!hasImport && unit.findAll(NameExpr::class.java).none { it.nameAsString == "DebugPackets" }) return
        val helper = "$compatPkg.LegacyDebugPackets"
        debugPacketsUsed = true
        for (imp in unit.imports.toList()) {
            if (imp.nameAsString == DEBUG_PACKETS) {
                actions += { imp.setName(helper) }
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val sc = call.scope.orElse(null)?.toString() ?: continue
            if (sc == "DebugPackets" || sc == DEBUG_PACKETS) {
                actions += { call.setScope(StaticJavaParser.parseExpression(helper)) }
            }
        }
    }

    private fun planLevelReaderImpls(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface || cls.isAbstract) continue
            val resolved = runCatching { cls.resolve() }.getOrNull() ?: continue
            val ancestors = runCatching { resolved.allAncestors.map { it.qualifiedName }.toSet() }.getOrDefault(emptySet())
            if (LEVEL_READER !in ancestors || LEVEL in ancestors) continue
            val hasEnvAttr = cls.methods.any { it.nameAsString == "environmentAttributes" && it.parameters.isEmpty() }
            if (!hasEnvAttr) {
                actions += {
                    cls.addMember(
                        StaticJavaParser.parseBodyDeclaration(
                            "@Override public net.minecraft.world.attribute.EnvironmentAttributeReader environmentAttributes() { return net.minecraft.world.attribute.EnvironmentAttributeReader.EMPTY; }"
                        )
                    )
                }
            }
            val implementsClientTint = cls.implementedTypes.any { it.nameAsString == "BlockAndTintGetter" } ||
                cls.extendedTypes.any { it.nameAsString == "BlockAndTintGetter" }
            if (!implementsClientTint) {
                for (m in cls.methods) {
                    if (m.nameAsString == "getShade" && m.parameters.size == 2) {
                        val ov = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Override" } ?: continue
                        actions += { ov.remove() }
                    }
                }
            }
        }
    }

    private fun planItemBlockRenderTypesMixin(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val mixinAnn = cls.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: continue
            val targetsItemBlock = mixinAnn.findAll(ClassExpr::class.java).any { ce ->
                runCatching { ce.type.resolve().asReferenceType().qualifiedName }.getOrNull() == ITEM_BLOCK_RENDER_TYPES ||
                    ce.type.asString().substringAfterLast('.') == "ItemBlockRenderTypes"
            }
            if (!targetsItemBlock) continue
            val fluidInjects = cls.methods.filter { m ->
                val inj = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } ?: return@filter false
                inj.findAll(StringLiteralExpr::class.java).any { it.asString().startsWith("getRenderLayer") } &&
                    m.parameters.size == 2 &&
                    m.getParameter(0).type.asString().substringAfterLast('.') == "FluidState" &&
                    m.getParameter(1).type.asString().substringBefore('<').substringAfterLast('.') == "CallbackInfoReturnable"
            }
            if (fluidInjects.isEmpty()) continue
            fluidLayerBridgeUsed = true
            val bridge = "$clientPkg.LegacyFluidLayerBridge"
            for (imp in unit.imports.toList()) {
                if (imp.nameAsString == ITEM_BLOCK_RENDER_TYPES) {
                    actions += { imp.setName("net.minecraft.client.renderer.block.FluidRenderer") }
                }
            }
            for (ce in mixinAnn.findAll(ClassExpr::class.java)) {
                if (ce.type.asString().substringAfterLast('.') == "ItemBlockRenderTypes") {
                    actions += { ce.setType(StaticJavaParser.parseType("net.minecraft.client.renderer.block.FluidRenderer")) }
                }
            }
            for (m in fluidInjects) {
                val inj = m.annotations.first { it.nameAsString.substringAfterLast('.') == "Inject" }
                val fluidParam = m.getParameter(0)
                val cirParam = m.getParameter(1)
                val body = m.body.orElse(null) ?: continue
                actions += {
                    inj.replace(
                        StaticJavaParser.parseAnnotation(
                            "@com.llamalad7.mixinextras.injector.ModifyExpressionValue(" +
                                "method = \"tesselate\", " +
                                "at = @org.spongepowered.asm.mixin.injection.At(value = \"INVOKE\", target = \"Lnet/minecraft/client/renderer/block/FluidModel;layer()Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;\"))"
                        )
                    )
                    m.setStatic(false)
                    m.setType(StaticJavaParser.parseType("net.minecraft.client.renderer.chunk.ChunkSectionLayer"))
                    val originalBodyStmts = body.statements.map { it.clone() }
                    val fluidName = fluidParam.nameAsString
                    val cirName = cirParam.nameAsString
                    m.parameters.clear()
                    m.addParameter(StaticJavaParser.parseParameter("net.minecraft.client.renderer.chunk.ChunkSectionLayer modporter\$original"))
                    m.addParameter(
                        StaticJavaParser.parseParameter(
                            "@com.llamalad7.mixinextras.sugar.Local(argsOnly = true) net.minecraft.world.level.material.FluidState $fluidName"
                        )
                    )
                    val newBody = BlockStmt()
                    newBody.addStatement(
                        StaticJavaParser.parseStatement(
                            "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<net.minecraft.client.renderer.rendertype.RenderType> $cirName = " +
                                "new org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<>(\"getRenderLayer\", true, $bridge.toRenderType(modporter\$original));"
                        )
                    )
                    originalBodyStmts.forEach { newBody.addStatement(it) }
                    newBody.addStatement(
                        StaticJavaParser.parseStatement(
                            "return $cirName.isCancelled() ? $bridge.toChunkLayer($cirName.getReturnValue(), modporter\$original) : modporter\$original;"
                        )
                    )
                    m.setBody(newBody)
                }
            }
        }
    }

    private fun planLevelRendererMixin(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val mixinAnn = cls.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: continue
            val targetsLR = mixinAnn.findAll(ClassExpr::class.java).any { ce ->
                runCatching { ce.type.resolve().asReferenceType().qualifiedName }.getOrNull() == LEVEL_RENDERER ||
                    ce.type.asString().substringAfterLast('.') == "LevelRenderer"
            }
            if (!targetsLR) continue
            for (m in cls.methods.toList()) {
                val inj = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" }
                if (inj != null && inj.findAll(StringLiteralExpr::class.java).any { it.asString() == "renderLevel" } && m.parameters.size == 8) {
                    val lastType = m.parameters.last().type.asString().substringAfterLast('.')
                    if (lastType == "CallbackInfo") {
                        val legacyParamNames = m.parameters.dropLast(1).map { it.nameAsString }.toSet()
                        val body = m.body.orElse(null)
                        val readsLegacyParam = body?.findAll(NameExpr::class.java)?.any { it.nameAsString in legacyParamNames } == true
                        if (!readsLegacyParam) {
                            val ciParam = m.parameters.last().clone()
                            val atTarget = inj.findAll(NormalAnnotationExpr::class.java)
                                .firstOrNull { it.nameAsString.substringAfterLast('.') == "At" }
                                ?.pairs?.firstOrNull { it.nameAsString == "target" }
                                ?.value?.let { (it as? StringLiteralExpr)?.asString() }
                            actions += {
                                m.parameters.clear()
                                listOf(
                                    "com.mojang.blaze3d.resource.GraphicsResourceAllocator modporter\$alloc",
                                    "net.minecraft.client.DeltaTracker modporter\$delta",
                                    "boolean modporter\$outline",
                                    "net.minecraft.client.renderer.state.level.CameraRenderState modporter\$cam",
                                    "org.joml.Matrix4fc modporter\$frustum",
                                    "com.mojang.blaze3d.buffers.GpuBufferSlice modporter\$fog",
                                    "org.joml.Vector4f modporter\$fogColor",
                                    "boolean modporter\$renderSky",
                                    "net.minecraft.client.renderer.chunk.ChunkSectionsToRender modporter\$chunks"
                                ).forEach { m.addParameter(StaticJavaParser.parseParameter(it)) }
                                m.addParameter(ciParam)
                                if (atTarget != null) {
                                    when {
                                        "RenderBuffers;bufferSource()" in atTarget -> {
                                            inj.replace(
                                                StaticJavaParser.parseAnnotation(
                                                    "@org.spongepowered.asm.mixin.injection.Inject(method = \"renderLevel\", at = @org.spongepowered.asm.mixin.injection.At(\"HEAD\"))"
                                                )
                                            )
                                        }
                                        "OutlineBufferSource;endOutlineBatch()V" in atTarget -> {
                                            inj.replace(
                                                StaticJavaParser.parseAnnotation(
                                                    "@org.spongepowered.asm.mixin.injection.Inject(method = \"renderLevel\", at = @org.spongepowered.asm.mixin.injection.At(value = \"INVOKE\", target = \"Lnet/minecraft/client/renderer/LevelRenderer;addMainPass(Lcom/mojang/blaze3d/framegraph/FrameGraphBuilder;Lnet/minecraft/client/renderer/culling/Frustum;Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;ZLnet/minecraft/client/renderer/state/level/LevelRenderState;Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/util/profiling/ProfilerFiller;Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;)V\", shift = org.spongepowered.asm.mixin.injection.At.Shift.AFTER))"
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                val redir = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Redirect" }
                if (redir != null) {
                    val isRenderLevelTeamColor = redir.findAll(StringLiteralExpr::class.java).any { it.asString() == "renderLevel" } &&
                        redir.findAll(StringLiteralExpr::class.java).any { it.asString() == "Lnet/minecraft/world/entity/Entity;getTeamColor()I" } &&
                        m.parameters.size == 1 && m.type.asString() == "int"
                    if (isRenderLevelTeamColor) {
                        val body = m.body.orElse(null)
                        val usesThis = body?.findAll(ThisExpr::class.java)?.isNotEmpty() == true
                        if (body != null && !usesThis) {
                            entityOutlineColorHookUsed = true
                            val hook = "$clientPkg.LegacyEntityOutlineColorHook"
                            registerEntityOutlineColorMixin()
                            val pName = m.getParameter(0).nameAsString
                            actions += {
                                val origBody = body.clone()
                                redir.replace(
                                    StaticJavaParser.parseAnnotation(
                                        "@org.spongepowered.asm.mixin.injection.Inject(method = \"initOutline\", at = @org.spongepowered.asm.mixin.injection.At(\"HEAD\"))"
                                    )
                                )
                                m.setType(StaticJavaParser.parseType("void"))
                                m.parameters.clear()
                                m.addParameter(StaticJavaParser.parseParameter("org.spongepowered.asm.mixin.injection.callback.CallbackInfo modporter\$ci"))
                                val newBody = BlockStmt()
                                newBody.addStatement(
                                    StaticJavaParser.parseStatement(
                                        "$hook.setHandler((net.minecraft.world.entity.Entity $pName) -> $origBody);"
                                    )
                                )
                                m.setBody(newBody)
                            }
                        }
                    }
                    val isRenderSkyTimeOfDay = redir.findAll(StringLiteralExpr::class.java).any { it.asString() == "renderSky" } &&
                        redir.findAll(StringLiteralExpr::class.java).any { it.asString() == "Lnet/minecraft/client/multiplayer/ClientLevel;getTimeOfDay(F)F" }
                    if (isRenderSkyTimeOfDay) {
                        actions += { if (m.parentNode.isPresent) m.remove() }
                    }
                }
            }
            // Cancellable @Inject(method = "renderSky" / "renderClouds", at = @At("HEAD"), cancellable = true)
            val skyInject = cls.methods.singleOrNull { m ->
                val inj = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } ?: return@singleOrNull false
                inj.findAll(StringLiteralExpr::class.java).any { it.asString() == "renderSky" } &&
                    m.parameters.size == 7 && m.parameters.last().type.asString().substringAfterLast('.') == "CallbackInfo"
            }
            val cloudsInject = cls.methods.singleOrNull { m ->
                val inj = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Inject" } ?: return@singleOrNull false
                inj.findAll(StringLiteralExpr::class.java).any { it.asString() == "renderClouds" } &&
                    m.parameters.size == 8 && m.parameters.last().type.asString().substringAfterLast('.') == "CallbackInfo"
            }
            if (skyInject != null || cloudsInject != null) {
                val allowedVanillaShadows = setOf(
                    "level", "ticks", "minecraft", "levelRenderState", "skyRenderer", "cloudRenderer",
                    "targets", "renderBuffers", "viewArea", "weatherEffectRenderer", "worldBorderRenderer"
                )
                val migratedFieldShadows = setOf(
                    "prevCloudX", "prevCloudY", "prevCloudZ", "prevCloudsType", "prevCloudColor",
                    "generateClouds", "cloudBuffer", "starBuffer", "skyBuffer", "darkBuffer", "SNOW_LOCATION"
                )
                val migratedMethodShadows = setOf("buildClouds", "doesMobEffectBlockSky")
                for (f in cls.fields) {
                    if (f.annotations.none { it.nameAsString.substringAfterLast('.') == "Shadow" }) continue
                    for (v in f.variables) {
                        require(v.nameAsString in allowedVanillaShadows || v.nameAsString in migratedFieldShadows) {
                            "Unsupported @Shadow field on LevelRenderer sky/cloud mixin ${cls.nameAsString}: ${v.nameAsString}"
                        }
                    }
                }
                for (m in cls.methods) {
                    if (m.annotations.none { it.nameAsString.substringAfterLast('.') == "Shadow" }) continue
                    require(m.nameAsString in migratedMethodShadows) {
                        "Unsupported @Shadow method on LevelRenderer sky/cloud mixin ${cls.nameAsString}: ${m.nameAsString}"
                    }
                }
                val vboHelper = "$clientPkg.LegacyVertexBuffer"
                val skyCloudsHelper = "$clientPkg.LegacySkyCloudsCompat"
                onVboAndSkyCloudsUsed()
                actions += {
                    // Check if SNOW_LOCATION is referenced outside its own declaration
                    val snowField = cls.fields.firstOrNull { f -> f.variables.any { it.nameAsString == "SNOW_LOCATION" } }
                    val snowUsed = cls.findAll(NameExpr::class.java).any { it.nameAsString == "SNOW_LOCATION" }
                    if (snowField != null && !snowUsed) {
                        snowField.remove()
                    } else if (snowField != null) {
                        snowField.replace(
                            StaticJavaParser.parseBodyDeclaration(
                                "@org.spongepowered.asm.mixin.Unique private static final net.minecraft.resources.Identifier SNOW_LOCATION = net.minecraft.resources.Identifier.withDefaultNamespace(\"textures/environment/snow.png\");"
                            )
                        )
                    }
                    // Migrate removed @Shadow fields
                    for (f in cls.fields.toList()) {
                        if (f.annotations.none { it.nameAsString.substringAfterLast('.') == "Shadow" }) continue
                        val vName = f.variables.singleOrNull()?.nameAsString ?: continue
                        when (vName) {
                            "prevCloudX", "prevCloudY", "prevCloudZ" -> f.replace(
                                StaticJavaParser.parseBodyDeclaration("@org.spongepowered.asm.mixin.Unique private int $vName = Integer.MIN_VALUE;")
                            )
                            "prevCloudsType" -> f.replace(
                                StaticJavaParser.parseBodyDeclaration("@org.spongepowered.asm.mixin.Unique private net.minecraft.client.CloudStatus prevCloudsType;")
                            )
                            "prevCloudColor" -> f.replace(
                                StaticJavaParser.parseBodyDeclaration("@org.spongepowered.asm.mixin.Unique private net.minecraft.world.phys.Vec3 prevCloudColor = net.minecraft.world.phys.Vec3.ZERO;")
                            )
                            "generateClouds" -> f.replace(
                                StaticJavaParser.parseBodyDeclaration("@org.spongepowered.asm.mixin.Unique private boolean generateClouds = true;")
                            )
                            "cloudBuffer" -> f.replace(
                                StaticJavaParser.parseBodyDeclaration("@org.spongepowered.asm.mixin.Unique private $vboHelper cloudBuffer;")
                            )
                            "skyBuffer", "darkBuffer", "starBuffer" -> f.remove()
                        }
                    }
                    // Migrate removed @Shadow abstract methods
                    for (m in cls.methods.toList()) {
                        if (m.annotations.none { it.nameAsString.substringAfterLast('.') == "Shadow" }) continue
                        when (m.nameAsString) {
                            "buildClouds" -> m.replace(
                                StaticJavaParser.parseBodyDeclaration(
                                    "@org.spongepowered.asm.mixin.Unique private com.mojang.blaze3d.vertex.MeshData buildClouds(com.mojang.blaze3d.vertex.Tesselator t, double x, double y, double z, net.minecraft.world.phys.Vec3 color) { return $skyCloudsHelper.buildClouds(t, x, y, z, color); }"
                                )
                            )
                            "doesMobEffectBlockSky" -> m.replace(
                                StaticJavaParser.parseBodyDeclaration(
                                    "@org.spongepowered.asm.mixin.Unique private boolean doesMobEffectBlockSky(net.minecraft.client.Camera camera) { net.minecraft.world.entity.Entity modporter\$entity = camera.entity(); return modporter\$entity instanceof net.minecraft.world.entity.LivingEntity && (((net.minecraft.world.entity.LivingEntity) modporter\$entity).hasEffect(net.minecraft.world.effect.MobEffects.BLINDNESS) || ((net.minecraft.world.entity.LivingEntity) modporter\$entity).hasEffect(net.minecraft.world.effect.MobEffects.DARKNESS)); }"
                                )
                            )
                        }
                    }
                    // Rewrite reads of skyBuffer/darkBuffer/starBuffer to helper calls
                    for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
                        if (fa.scope !is ThisExpr) continue
                        val replacementText = when (fa.nameAsString) {
                            "skyBuffer" -> "$vboHelper.sky((net.minecraft.client.renderer.LevelRenderer) (Object) this)"
                            "darkBuffer" -> "$vboHelper.dark((net.minecraft.client.renderer.LevelRenderer) (Object) this)"
                            "starBuffer" -> "$skyCloudsHelper.getStarBuffer((net.minecraft.client.renderer.LevelRenderer) (Object) this)"
                            else -> continue
                        }
                        require((fa.parentNode.orElse(null) as? AssignExpr)?.target !== fa) {
                            "LevelRenderer#${fa.nameAsString} is read-only under LegacyVertexBuffer: $fa"
                        }
                        fa.replace(StaticJavaParser.parseExpression(replacementText))
                    }
                    // Rewrite VertexBuffer type references and VertexBuffer.unbind()
                    for (t in cls.findAll(ClassOrInterfaceType::class.java).toList()) {
                        if (t.nameAsString == "VertexBuffer") {
                            t.replace(StaticJavaParser.parseClassOrInterfaceType(vboHelper))
                        }
                    }
                    for (ne in cls.findAll(NameExpr::class.java).toList()) {
                        if (ne.nameAsString == "VertexBuffer") {
                            ne.replace(StaticJavaParser.parseExpression(vboHelper))
                        }
                    }
                    // Ensure levelRenderState shadow exists
                    if (cls.fields.none { f -> f.variables.any { it.nameAsString == "levelRenderState" } }) {
                        cls.addMember(
                            StaticJavaParser.parseBodyDeclaration(
                                "@org.spongepowered.asm.mixin.Shadow @org.spongepowered.asm.mixin.Final private net.minecraft.client.renderer.state.level.LevelRenderState levelRenderState;"
                            )
                        )
                    }
                    fun convertCancellableHead(m: MethodDeclaration): String {
                        val ciParam = m.parameters.last().nameAsString
                        val legacyName = "${m.nameAsString}\$modporterLegacy"
                        m.annotations.removeIf { it.nameAsString.substringAfterLast('.') == "Inject" }
                        if (m.annotations.none { it.nameAsString.substringAfterLast('.') == "Unique" }) {
                            m.addAnnotation("org.spongepowered.asm.mixin.Unique")
                        }
                        m.setName(legacyName)
                        m.setType(StaticJavaParser.parseType("boolean"))
                        m.parameters.removeLast()
                        val body = m.body.orElseThrow()
                        for (stmt in body.findAll(ExpressionStmt::class.java).toList()) {
                            val mc = stmt.expression as? MethodCallExpr ?: continue
                            if (mc.nameAsString == "cancel" && mc.arguments.isEmpty() && mc.scope.orElse(null)?.toString() == ciParam) {
                                stmt.replace(StaticJavaParser.parseStatement("modporter\$cancelled = true;"))
                            }
                        }
                        for (ret in body.findAll(ReturnStmt::class.java).toList()) {
                            if (ret.findAncestor(LambdaExpr::class.java).isPresent ||
                                ret.findAncestor(ObjectCreationExpr::class.java).filter { it.anonymousClassBody.isPresent }.isPresent
                            ) continue
                            if (ret.expression.isEmpty) {
                                ret.setExpression(NameExpr("modporter\$cancelled"))
                            }
                        }
                        body.addStatement(0, StaticJavaParser.parseStatement("boolean modporter\$cancelled = false;"))
                        val lastStmt = body.statements.lastOrNull()
                        if (lastStmt !is ReturnStmt && lastStmt !is ThrowStmt) {
                            body.statements.add(StaticJavaParser.parseStatement("return modporter\$cancelled;"))
                        }
                        return legacyName
                    }
                    if (skyInject != null) {
                        val legacySky = convertCancellableHead(skyInject)
                        cls.addMember(
                            StaticJavaParser.parseBodyDeclaration(
                                """
                                @org.spongepowered.asm.mixin.injection.Inject(
                                    method = "addSkyPass(Lcom/mojang/blaze3d/framegraph/FrameGraphBuilder;Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Matrix4fc;)V",
                                    at = @org.spongepowered.asm.mixin.injection.At("HEAD")
                                )
                                private void modporter${'$'}wrapCustomSkybox(
                                    com.mojang.blaze3d.framegraph.FrameGraphBuilder frame,
                                    net.minecraft.client.renderer.state.level.CameraRenderState cameraState,
                                    com.mojang.blaze3d.buffers.GpuBufferSlice skyFog,
                                    org.joml.Matrix4fc modelViewMatrix,
                                    org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci
                                ) {
                                    this.levelRenderState.customSkyboxRenderer = $skyCloudsHelper.wrapSkybox(this.levelRenderState.customSkyboxRenderer, this::$legacySky);
                                }
                                """.trimIndent()
                            )
                        )
                    }
                    if (cloudsInject != null) {
                        val legacyClouds = convertCancellableHead(cloudsInject)
                        cls.addMember(
                            StaticJavaParser.parseBodyDeclaration(
                                """
                                @org.spongepowered.asm.mixin.injection.Inject(
                                    method = "addCloudsPass(Lcom/mojang/blaze3d/framegraph/FrameGraphBuilder;Lnet/minecraft/client/CloudStatus;Lnet/minecraft/world/phys/Vec3;JFIFILorg/joml/Matrix4fc;)V",
                                    at = @org.spongepowered.asm.mixin.injection.At("HEAD")
                                )
                                private void modporter${'$'}wrapCustomClouds(
                                    com.mojang.blaze3d.framegraph.FrameGraphBuilder frame,
                                    net.minecraft.client.CloudStatus cloudStatus,
                                    net.minecraft.world.phys.Vec3 cameraPosition,
                                    long gameTime,
                                    float partialTicks,
                                    int cloudColor,
                                    float cloudHeight,
                                    int cloudRange,
                                    org.joml.Matrix4fc modelViewMatrix,
                                    org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci
                                ) {
                                    this.levelRenderState.customCloudsRenderer = $skyCloudsHelper.wrapClouds(this.levelRenderState.customCloudsRenderer, this::$legacyClouds);
                                }
                                """.trimIndent()
                            )
                        )
                    }
                    unit.imports.removeIf { imp ->
                        !imp.isStatic && !imp.isAsterisk && imp.nameAsString in setOf(
                            "com.mojang.blaze3d.vertex.VertexBuffer",
                            "com.mojang.blaze3d.vertex.BufferUploader"
                        )
                    }
                }
            }
        }
    }

    private fun planDynamicAndSimpleTextures(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val helper = "$clientPkg.LegacyTextures"
        // 1. MissingTextureAtlasSprite.getTexture() & TextureManager#getTexture(id, fallback)
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "getTexture" && call.arguments.isEmpty() &&
                call.scope.orElse(null)?.toString()?.substringAfterLast('.') == "MissingTextureAtlasSprite"
            ) {
                texturesUsed = true
                registerTextureManagerAccessor()
                actions += { call.replace(StaticJavaParser.parseExpression("$helper.missingTexture()")) }
            } else if (call.nameAsString == "getTexture" && call.arguments.size == 2 && call.scope.isPresent) {
                val recv = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
                if (recv == TEXTURE_MANAGER) {
                    texturesUsed = true
                    registerTextureManagerAccessor()
                    val sc = call.scope.get()
                    actions += {
                        call.setScope(StaticJavaParser.parseExpression(helper))
                        call.arguments.addFirst(sc)
                    }
                }
            } else if (call.nameAsString == "register" && call.arguments.size == 2 && call.scope.isPresent) {
                val recv = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
                val arg1Ref = runCatching { Neo2612Resolution.type(call.getArgument(1), types).asReferenceType() }.getOrNull()
                val arg1Type = arg1Ref?.qualifiedName
                val isDynamic = arg1Ref != null && (
                    arg1Type == DYNAMIC_TEXTURE ||
                        runCatching { arg1Ref.allAncestors.any { it.qualifiedName == DYNAMIC_TEXTURE } }.getOrDefault(false)
                    )
                if (recv == TEXTURE_MANAGER && !isDynamic) {
                    val hasSimpleTextureLoadable = units.any { u ->
                        u.findAll(ClassOrInterfaceDeclaration::class.java).any { c -> isSimpleTextureLoadSubclass(c) }
                    }
                    val hasAbstractTextureLoadable = units.any { u ->
                        u.findAll(ClassOrInterfaceDeclaration::class.java).any { c -> isAbstractTextureLoadSubclass(c) } ||
                            u.findAll(ObjectCreationExpr::class.java).any { oce -> isAbstractTextureLoadAnon(oce) }
                    }
                    val isReloadableOrAbstract = arg1Type in setOf(SIMPLE_TEXTURE, RELOADABLE_TEXTURE, ABSTRACT_TEXTURE)
                    if (hasSimpleTextureLoadable || hasAbstractTextureLoadable || isReloadableOrAbstract) {
                        texturesUsed = true
                        if (hasSimpleTextureLoadable) loadableSimpleTextureUsed = true
                        if (hasAbstractTextureLoadable) loadableAbstractTextureUsed = true
                        registerTextureManagerAccessor()
                        val sc = call.scope.get()
                        actions += {
                            call.setScope(StaticJavaParser.parseExpression(helper))
                            call.arguments.addFirst(sc)
                        }
                    }
                }
            }
        }

        // 1b. Named and anonymous AbstractTexture subclasses declaring load(ResourceManager)
        val loadableAbstractBase = "$clientPkg.LegacyLoadableAbstractTexture"
        for (oce in unit.findAll(ObjectCreationExpr::class.java)) {
            if (!isAbstractTextureLoadAnon(oce)) continue
            loadableAbstractTextureUsed = true
            texturesUsed = true
            registerTextureManagerAccessor()
            actions += {
                oce.setType(StaticJavaParser.parseClassOrInterfaceType(loadableAbstractBase))
            }
        }
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (!isAbstractTextureLoadSubclass(cls)) continue
            loadableAbstractTextureUsed = true
            texturesUsed = true
            registerTextureManagerAccessor()
            actions += {
                cls.extendedTypes.firstOrNull {
                    it.nameAsString == "AbstractTexture" ||
                        runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == ABSTRACT_TEXTURE
                }?.replace(StaticJavaParser.parseClassOrInterfaceType(loadableAbstractBase))
            }
        }

        // 2. DynamicTexture subclass calling TextureUtil.prepareImage(this.getId(), w, h)
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val ancestors = runCatching { cls.resolve().allAncestors.map { it.qualifiedName }.toSet() }.getOrDefault(emptySet())
            if (DYNAMIC_TEXTURE in ancestors) {
                for (stmt in cls.findAll(ExpressionStmt::class.java)) {
                    val mc = stmt.expression as? MethodCallExpr ?: continue
                    if (mc.nameAsString == "prepareImage" && mc.arguments.size == 3 &&
                        mc.scope.orElse(null)?.toString()?.substringAfterLast('.') == "TextureUtil" &&
                        mc.getArgument(0).toString() in setOf("this.getId()", "getId()")
                    ) {
                        texturesUsed = true
                        dynamicTextureInvokerUsed = true
                        registerDynamicTextureInvoker()
                        actions += {
                            stmt.replace(StaticJavaParser.parseStatement("$helper.prepareDynamic(this);"))
                        }
                    }
                }
            }

            // 3. SimpleTexture subclass declaring load(ResourceManager)
            if (isSimpleTextureLoadSubclass(cls)) {
                loadableSimpleTextureUsed = true
                val iface = "$clientPkg.LegacyLoadableSimpleTexture"
                actions += {
                    cls.addImplementedType(StaticJavaParser.parseClassOrInterfaceType(iface))
                    cls.addMember(
                        StaticJavaParser.parseBodyDeclaration(
                            "@Override public void modporter\$load(net.minecraft.server.packs.resources.ResourceManager resourceManager) { this.load(resourceManager); }"
                        )
                    )
                }
                val loadMethod = cls.methods.first { it.nameAsString == "load" && it.parameters.size == 1 }
                val body = loadMethod.body.orElse(null) ?: continue
                for (ne in body.findAll(NameExpr::class.java)) {
                    if (ne.nameAsString != "location") continue
                    val isLocal = loadMethod.parameters.any { it.nameAsString == "location" } ||
                        cls.fields.any { f -> f.variables.any { it.nameAsString == "location" } }
                    if (!isLocal) {
                        actions += { ne.replace(StaticJavaParser.parseExpression("this.resourceId()")) }
                    }
                }
                for (fa in body.findAll(FieldAccessExpr::class.java)) {
                    if (fa.nameAsString == "location" && fa.scope is ThisExpr) {
                        actions += { fa.replace(StaticJavaParser.parseExpression("this.resourceId()")) }
                    }
                }
                for (block in body.findAll(BlockStmt::class.java)) {
                    val stmts = block.statements
                    for (i in 0 until stmts.size - 2) {
                        val s0 = (stmts[i] as? ExpressionStmt)?.expression as? MethodCallExpr ?: continue
                        val s1 = (stmts[i + 1] as? ExpressionStmt)?.expression as? MethodCallExpr ?: continue
                        val s2 = (stmts[i + 2] as? ExpressionStmt)?.expression as? MethodCallExpr ?: continue
                        if (s0.nameAsString == "prepareImage" && s0.scope.orElse(null)?.toString()?.substringAfterLast('.') == "TextureUtil" &&
                            s1.nameAsString == "bind" && s1.arguments.isEmpty() &&
                            s2.nameAsString == "upload" && s2.arguments.size == 4 && s2.scope.isPresent
                        ) {
                            val imgExpr = s2.scope.get()
                            val st0 = stmts[i]
                            val st1 = stmts[i + 1]
                            val st2 = stmts[i + 2]
                            actions += {
                                st0.replace(StaticJavaParser.parseStatement("this.doLoad(${imgExpr.clone()});"))
                                if (st1.parentNode.isPresent) st1.remove()
                                if (st2.parentNode.isPresent) st2.remove()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun isSimpleTextureLoadSubclass(cls: ClassOrInterfaceDeclaration): Boolean {
        if (cls.isInterface) return false
        val extendsSimple = cls.extendedTypes.any { it.nameAsString == "SimpleTexture" } ||
            runCatching { cls.resolve().allAncestors.any { it.qualifiedName == SIMPLE_TEXTURE } }.getOrDefault(false)
        if (!extendsSimple) return false
        return cls.methods.any { m ->
            m.nameAsString == "load" && m.parameters.size == 1 &&
                m.getParameter(0).type.asString().substringAfterLast('.') == "ResourceManager"
        }
    }

    private fun isAbstractTextureLoadSubclass(cls: ClassOrInterfaceDeclaration): Boolean {
        if (cls.isInterface) return false
        val extendsAbstract = cls.extendedTypes.any {
            it.nameAsString == "AbstractTexture" ||
                runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == ABSTRACT_TEXTURE
        }
        if (!extendsAbstract) return false
        return cls.methods.any { m ->
            m.nameAsString == "load" && m.parameters.size == 1 &&
                m.getParameter(0).type.asString().substringAfterLast('.') == "ResourceManager"
        }
    }

    private fun isAbstractTextureLoadAnon(oce: ObjectCreationExpr): Boolean {
        val body = oce.anonymousClassBody.orElse(null) ?: return false
        val typeOk = oce.type.nameAsString == "AbstractTexture" ||
            runCatching { oce.type.resolve().asReferenceType().qualifiedName }.getOrNull() == ABSTRACT_TEXTURE
        if (!typeOk) return false
        return body.filterIsInstance<MethodDeclaration>().any { m ->
            m.nameAsString == "load" && m.parameters.size == 1 &&
                m.getParameter(0).type.asString().substringAfterLast('.') == "ResourceManager"
        }
    }

    private fun planMetadataSectionSerializer(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val implClasses = unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { cls ->
            cls.implementedTypes.any { t ->
                t.nameAsString == "MetadataSectionSerializer" ||
                    runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull() == METADATA_SERIALIZER
            }
        }
        val helper = "$clientPkg.LegacyMetadataSectionSerializer"
        if (implClasses.isNotEmpty()) {
            metadataSerializerUsed = true
            for (imp in unit.imports.toList()) {
                if (imp.nameAsString == METADATA_SERIALIZER) {
                    actions += { imp.setName(helper) }
                }
            }
            for (cls in implClasses) {
                for (implType in cls.implementedTypes) {
                    if (implType.nameAsString == "MetadataSectionSerializer") {
                        actions += {
                            implType.setScope(StaticJavaParser.parseClassOrInterfaceType(clientPkg))
                            implType.setName("LegacyMetadataSectionSerializer")
                        }
                    }
                }
            }
        }
        val implSimpleNames = implClasses.map { it.nameAsString }.toSet()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getSection" || call.arguments.size != 1) continue
            val arg = call.getArgument(0)
            val resolvedType = runCatching { Neo2612Resolution.type(arg, types) }.getOrNull()
            val argType = resolvedType?.describe()
            val implementsLegacy = resolvedType != null && resolvedType.isReferenceType && runCatching {
                val ref = resolvedType.asReferenceType()
                val qn = ref.qualifiedName
                when {
                    qn == METADATA_SERIALIZER -> implClasses.isNotEmpty()
                    qn.startsWith("net.minecraft.") -> false
                    else -> ref.allAncestors.any { it.qualifiedName == METADATA_SERIALIZER }
                }
            }.getOrDefault(false)
            val matches = implementsLegacy || (argType != null && (
                (implClasses.isNotEmpty() && argType.substringBefore('<') == METADATA_SERIALIZER) ||
                implSimpleNames.any { argType.endsWith(".$it") || argType == it }
            ))
            if (matches) {
                metadataSerializerUsed = true
                actions += {
                    if (arg is ThisExpr) {
                        call.setArgument(0, MethodCallExpr(arg.clone(), "modporter\$asType"))
                    } else {
                        call.setArgument(0, MethodCallExpr(StaticJavaParser.parseExpression(helper), "asType", NodeList(arg.clone())))
                    }
                }
            }
        }
    }

    private fun planPostChainAndRenderTarget(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val hasLegacyPostChainCtor = unit.findAll(ObjectCreationExpr::class.java).any { c ->
            c.type.nameAsString == "PostChain" && c.arguments.size == 4 &&
                (runCatching { c.type.resolve().asReferenceType().qualifiedName }.getOrNull() == POST_CHAIN ||
                    unit.imports.any { it.nameAsString == POST_CHAIN })
        }
        if (hasLegacyPostChainCtor) {
            postChainUsed = true
            val helper = "$clientPkg.LegacyPostChain"
            for (imp in unit.imports.toList()) {
                if (imp.nameAsString == POST_CHAIN) {
                    actions += { imp.setName(helper) }
                }
            }
            for (cit in unit.findAll(ClassOrInterfaceType::class.java)) {
                if (cit.nameAsString == "PostChain") {
                    actions += {
                        cit.setScope(StaticJavaParser.parseClassOrInterfaceType(clientPkg))
                        cit.setName("LegacyPostChain")
                    }
                }
            }
        }
        val rtHelper = "$clientPkg.LegacyRenderTarget"
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val sc = call.scope.orElse(null) ?: continue
            val name = call.nameAsString
            val candidate = (name == "bindWrite" && call.arguments.size == 1) ||
                (name == "clear" && call.arguments.size == 1) ||
                (name == "blitToScreen" && call.arguments.size == 3)
            if (!candidate) continue
            if (!isRenderTargetReceiver(call)) continue
            renderTargetUsed = true
            actions += {
                call.setScope(StaticJavaParser.parseExpression(rtHelper))
                call.arguments.addFirst(sc)
            }
        }
    }

    private fun planRenderLevelStageDelegation(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        // 1. Rewrite event.getPartialTick() and event.getStage() == Stage.X in methods taking RenderLevelStageEvent
        for (m in unit.findAll(MethodDeclaration::class.java)) {
            val evParam = m.parameters.singleOrNull { p ->
                p.type.asString().substringAfterLast('.') == "RenderLevelStageEvent"
            } ?: continue
            val body = m.body.orElse(null) ?: continue
            val evName = evParam.nameAsString

            for (call in body.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "getPartialTick" && call.arguments.isEmpty() &&
                    call.scope.orElse(null)?.toString() == evName
                ) {
                    actions += {
                        call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().getDeltaTracker()"))
                    }
                }
            }

            for (bin in body.findAll(BinaryExpr::class.java)) {
                if (bin.operator != BinaryExpr.Operator.EQUALS && bin.operator != BinaryExpr.Operator.NOT_EQUALS) continue
                val (evExpr, stageName) = extractStageComparison(bin, evName) ?: continue
                val subEvent = STAGE_TO_SUBEVENT[stageName] ?: continue
                val negated = bin.operator == BinaryExpr.Operator.NOT_EQUALS
                actions += {
                    val exprText = if (negated) {
                        "!(${evExpr.clone()} instanceof $RENDER_LEVEL_STAGE.$subEvent)"
                    } else {
                        "(${evExpr.clone()} instanceof $RENDER_LEVEL_STAGE.$subEvent)"
                    }
                    bin.replace(StaticJavaParser.parseExpression(exprText))
                }
            }

            // 2. If this method is @SubscribeEvent on abstract RenderLevelStageEvent (and not a simple single-guard AFTER_PARTICLES handled by LegacyStageListeners)
            val subAnn = m.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "SubscribeEvent" } ?: continue
            if (body.statements.isEmpty()) {
                actions += { subAnn.remove() }
                continue
            }
            val firstStmt = body.statements.firstOrNull()
            if (firstStmt is com.github.javaparser.ast.stmt.IfStmt &&
                firstStmt.condition.toString() == "$evName.getStage() != Stage.AFTER_PARTICLES"
            ) continue
            val subEvents = linkedSetOf<String>()
            subEvents += findStageSubEvents(body, evName)
            for (call in body.findAll(MethodCallExpr::class.java)) {
                if (call.arguments.any { it.toString() == evName }) {
                    val resolvedOwner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                    if (resolvedOwner != null) {
                        stageCalleeSubEvents["$resolvedOwner#${call.nameAsString}"]?.let { subEvents += it }
                    }
                    stageCalleeSubEvents["*#${call.nameAsString}"]?.let { subEvents += it }
                }
            }
            if (subEvents.isEmpty()) continue
            val owner = m.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val isStatic = m.isStatic
            val methodName = m.nameAsString
            actions += {
                if (subAnn.parentNode.isPresent && m.parameters.size == 1) {
                    subAnn.remove()
                    for (sub in subEvents) {
                        val fwdName = "modporter\$${methodName}_$sub"
                        if (owner.methods.any { it.nameAsString == fwdName }) continue
                        val mod = if (isStatic) "public static" else "public"
                        val forwarder = StaticJavaParser.parseMethodDeclaration(
                            "@net.neoforged.bus.api.SubscribeEvent $mod void $fwdName($RENDER_LEVEL_STAGE.$sub event) { $methodName(event); }"
                        )
                        owner.addMember(forwarder)
                    }
                }
            }
        }
    }

    private fun planLateRenderLevelStageFixes(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        // Catch any getStage() == LegacySkyCloudsCompat.Stage.X rewritten by earlier passes
        for (bin in unit.findAll(BinaryExpr::class.java)) {
            if (bin.operator != BinaryExpr.Operator.EQUALS && bin.operator != BinaryExpr.Operator.NOT_EQUALS) continue
            val (evExpr, stageName) = extractStageComparison(bin) ?: continue
            val subEvent = STAGE_TO_SUBEVENT[stageName] ?: continue
            val negated = bin.operator == BinaryExpr.Operator.NOT_EQUALS
            actions += {
                val exprText = if (negated) {
                    "!(${evExpr.clone()} instanceof $RENDER_LEVEL_STAGE.$subEvent)"
                } else {
                    "(${evExpr.clone()} instanceof $RENDER_LEVEL_STAGE.$subEvent)"
                }
                bin.replace(StaticJavaParser.parseExpression(exprText))
            }
        }
    }

    private fun planDirectGuiHelpersAndLegacyGl(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val hasBufferUploaderDraw = unit.findAll(MethodCallExpr::class.java).any {
            it.nameAsString == "drawWithShader" && it.scope.orElse(null)?.toString()?.substringAfterLast('.') == "BufferUploader"
        }

        // Case A: Class with GuiGraphics render method setting RenderSystem.setShaderTexture(0, tex) and private helpers calling BufferUploader.drawWithShader
        if (hasBufferUploaderDraw) {
            for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val gfxMethods = cls.methods.filter { m ->
                    m.parameters.any { p -> p.type.asString().substringAfterLast('.') in setOf("GuiGraphics", "GuiGraphicsExtractor") } &&
                        m.body.orElse(null)?.findAll(MethodCallExpr::class.java)?.any {
                            it.nameAsString == "setShaderTexture" && it.arguments.size == 2 &&
                                it.scope.orElse(null)?.toString()?.substringAfterLast('.') == "RenderSystem"
                        } == true
                }
                val privateDrawHelpers = cls.methods.filter { m ->
                    m.isPrivate &&
                        m.body.orElse(null)?.findAll(MethodCallExpr::class.java)?.any {
                            it.nameAsString == "drawWithShader" && it.arguments.size == 1 &&
                                it.scope.orElse(null)?.toString()?.substringAfterLast('.') == "BufferUploader"
                        } == true
                }
                if (gfxMethods.isNotEmpty() && privateDrawHelpers.isNotEmpty()) {
                    onGuiQuadsUsed()
                    val quadHelper = "$guiPkg.LegacyGuiQuads"
                    for (gm in gfxMethods) {
                        val gfxParam = gm.parameters.first { p -> p.type.asString().substringAfterLast('.') in setOf("GuiGraphics", "GuiGraphicsExtractor") }.nameAsString
                        val body = gm.body.orElse(null) ?: continue
                        for (mc in body.findAll(MethodCallExpr::class.java)) {
                            if (mc.nameAsString == "setShaderTexture" && mc.arguments.size == 2 &&
                                mc.scope.orElse(null)?.toString()?.substringAfterLast('.') == "RenderSystem"
                            ) {
                                val unitArg = mc.getArgument(0)
                                val texArg = mc.getArgument(1)
                                val texType = runCatching { Neo2612Resolution.type(texArg, types).describe() }.getOrNull()
                                if (texType == "int" || texType == "java.lang.Integer") {
                                    renderSystemUsed = true
                                    actions += {
                                        mc.replace(StaticJavaParser.parseExpression("$clientPkg.LegacyRenderSystem.setShaderTexture(${unitArg.clone()}, ${texArg.clone()})"))
                                    }
                                } else {
                                    actions += {
                                        mc.replace(StaticJavaParser.parseExpression("$quadHelper.setActiveTexture(${texArg.clone()})"))
                                    }
                                }
                            }
                        }
                        actions += {
                            val stmts = body.statements.toList()
                            body.statements.clear()
                            val wrapped = BlockStmt()
                            val inner = BlockStmt()
                            stmts.forEach { inner.addStatement(it) }
                            val tryStmt = StaticJavaParser.parseStatement("try ($quadHelper.ActiveScope modporter\$guiScope = $quadHelper.beginActive($gfxParam)) {}")
                                .asTryStmt()
                            tryStmt.setTryBlock(inner)
                            wrapped.addStatement(tryStmt)
                            gm.setBody(wrapped)
                        }
                    }
                    for (hm in privateDrawHelpers) {
                        val body = hm.body.orElse(null) ?: continue
                        for (mc in body.findAll(MethodCallExpr::class.java)) {
                            if (mc.nameAsString == "drawWithShader" && mc.arguments.size == 1 &&
                                mc.scope.orElse(null)?.toString()?.substringAfterLast('.') == "BufferUploader"
                            ) {
                                val meshArg = mc.getArgument(0)
                                actions += {
                                    mc.replace(StaticJavaParser.parseExpression("$quadHelper.drawActiveGuiMesh(${meshArg.clone()})"))
                                }
                            }
                        }
                    }
                }
            }
        }

        // Case B: Redundant RenderSystem.setShaderTexture(0, tex) inside GuiGraphics methods calling blit(...) when no BufferUploader draw exists
        if (!hasBufferUploaderDraw) {
            for (m in unit.findAll(MethodDeclaration::class.java)) {
                val hasGfx = m.parameters.any { p -> p.type.asString().substringAfterLast('.') in setOf("GuiGraphics", "GuiGraphicsExtractor") }
                val body = m.body.orElse(null) ?: continue
                if (hasGfx && body.findAll(MethodCallExpr::class.java).any { it.nameAsString in setOf("blit", "blitSprite") }) {
                    for (st in body.findAll(ExpressionStmt::class.java)) {
                        val mc = st.expression as? MethodCallExpr ?: continue
                        if (mc.nameAsString == "setShaderTexture" && mc.arguments.size == 2 &&
                            mc.scope.orElse(null)?.toString()?.substringAfterLast('.') == "RenderSystem"
                        ) {
                            actions += { if (st.parentNode.isPresent) st.remove() }
                        }
                    }
                }
            }

            // Case C: Removed legacy GL global-state calls in PostChain / non-drawing Tesselator helper methods
            val hasPostChain = unit.imports.any { it.nameAsString == POST_CHAIN || it.nameAsString.endsWith(".LegacyPostChain") }
            for (m in unit.findAll(MethodDeclaration::class.java)) {
                val body = m.body.orElse(null) ?: continue
                val hasTesselatorBegin = body.findAll(MethodCallExpr::class.java).any {
                    it.nameAsString == "begin" && it.scope.orElse(null)?.toString()?.contains("Tesselator") == true
                }
                val hasDrawCall = body.findAll(MethodCallExpr::class.java).any {
                    it.nameAsString in setOf("drawWithShader", "draw", "build", "buildOrThrow")
                }
                val isNonDrawingTesselatorHelper = hasTesselatorBegin && !hasDrawCall
                if (!hasPostChain && !isNonDrawingTesselatorHelper) continue
                for (st in body.findAll(ExpressionStmt::class.java)) {
                    val mc = st.expression as? MethodCallExpr ?: continue
                    val sc = mc.scope.orElse(null)?.toString() ?: continue
                    val remove = when {
                        sc == "RenderSystem" || sc == RENDER_SYSTEM -> mc.nameAsString in setOf(
                            "enableBlend", "disableBlend", "defaultBlendFunc", "blendFuncSeparate",
                            "enableDepthTest", "disableDepthTest", "setShader", "setShaderTexture", "setShaderColor"
                        )
                        mc.nameAsString == "bindForSetup" && mc.arguments.size == 1 -> true
                        else -> false
                    }
                    if (remove) {
                        actions += { if (st.parentNode.isPresent) st.remove() }
                    }
                }
            }
        }
    }

    private fun planLateUnusedImports(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        actions += {
            val codeText = unit.types.joinToString("\n") { it.toString() }
            unit.imports.removeIf { imp ->
                !imp.isStatic && !imp.isAsterisk && imp.nameAsString in setOf(
                    "com.mojang.blaze3d.opengl.GlStateManager",
                    "com.mojang.blaze3d.platform.GlStateManager",
                    "com.mojang.blaze3d.vertex.BufferUploader",
                    "net.minecraft.client.renderer.GameRenderer"
                ) && !Regex("\\b${Regex.escape(imp.name.identifier)}\\b").containsMatchIn(codeText)
            }
        }
    }

    private fun registerTextureManagerAccessor() {
        textureManagerAccessorUsed = true
        val mixinPkg = mixins.packageName(project)
        val source = """
            // SPDX-License-Identifier: Apache-2.0
            package $mixinPkg;

            import java.util.Map;
            import net.minecraft.client.renderer.texture.AbstractTexture;
            import net.minecraft.client.renderer.texture.TextureManager;
            import net.minecraft.resources.Identifier;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;

            @Mixin(TextureManager.class)
            public interface LegacyTextureManagerAccessor {
                @Accessor("byPath")
                Map<Identifier, AbstractTexture> modporter${'$'}byPath();
            }
        """.trimIndent() + "\n"
        mixins.register(
            project,
            Neo2612GeneratedMixins.Mixin(
                "LegacyTextureManagerAccessor",
                source,
                TEXTURE_MANAGER,
                "net/minecraft/client/renderer/texture/TextureManager.java",
                TEXTURE_MANAGER_SHA256,
                side = Neo2612GeneratedMixins.Side.CLIENT,
                family = "1.21.1 TextureManager fallback lookup"
            )
        )
    }

    private fun registerDynamicTextureInvoker() {
        val mixinPkg = mixins.packageName(project)
        val source = """
            // SPDX-License-Identifier: Apache-2.0
            package $mixinPkg;

            import net.minecraft.client.renderer.texture.DynamicTexture;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Invoker;

            @Mixin(DynamicTexture.class)
            public interface LegacyDynamicTextureInvoker {
                @Invoker("createTexture")
                void modporter${'$'}createTexture(String label);
            }
        """.trimIndent() + "\n"
        mixins.register(
            project,
            Neo2612GeneratedMixins.Mixin(
                "LegacyDynamicTextureInvoker",
                source,
                DYNAMIC_TEXTURE,
                "net/minecraft/client/renderer/texture/DynamicTexture.java",
                DYNAMIC_TEXTURE_SHA256,
                side = Neo2612GeneratedMixins.Side.CLIENT,
                family = "1.21.1 DynamicTexture reallocation"
            )
        )
    }

    private fun registerEntityOutlineColorMixin() {
        val mixinPkg = mixins.packageName(project)
        val source = """
            // SPDX-License-Identifier: Apache-2.0
            package $mixinPkg;

            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.world.entity.Entity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Redirect;

            @Mixin(EntityRenderer.class)
            public abstract class LegacyEntityOutlineColorMixin {
                @Redirect(
                    method = "extractRenderState(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/entity/state/EntityRenderState;F)V",
                    at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;getTeamColor()I")
                )
                private int modporter${'$'}redirectTeamColor(Entity entity) {
                    return $clientPkg.LegacyEntityOutlineColorHook.apply(entity);
                }
            }
        """.trimIndent() + "\n"
        mixins.register(
            project,
            Neo2612GeneratedMixins.Mixin(
                "LegacyEntityOutlineColorMixin",
                source,
                "net.minecraft.client.renderer.entity.EntityRenderer",
                "net/minecraft/client/renderer/entity/EntityRenderer.java",
                ENTITY_RENDERER_SHA256,
                side = Neo2612GeneratedMixins.Side.CLIENT,
                family = "1.21.1 entity outline team color redirect"
            )
        )
    }

    private fun registerStarBrightnessMixin() {
        val mixinPkg = mixins.packageName(project)
        val source = """
            // SPDX-License-Identifier: Apache-2.0
            package $mixinPkg;

            import net.minecraft.client.Camera;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.client.renderer.SkyRenderer;
            import net.minecraft.client.renderer.state.level.SkyRenderState;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

            @Mixin(SkyRenderer.class)
            public abstract class LegacyStarBrightnessMixin {
                @Inject(
                    method = "extractRenderState(Lnet/minecraft/client/multiplayer/ClientLevel;FLnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/state/level/SkyRenderState;)V",
                    at = @At("TAIL")
                )
                private void modporter${'$'}applyStarBrightness(ClientLevel level, float partialTicks, Camera camera, SkyRenderState state, CallbackInfo ci) {
                    state.starBrightness = $clientPkg.LegacyStarBrightnessHook.apply(level, partialTicks, state.starBrightness);
                }
            }
        """.trimIndent() + "\n"
        mixins.register(
            project,
            Neo2612GeneratedMixins.Mixin(
                "LegacyStarBrightnessMixin",
                source,
                "net.minecraft.client.renderer.SkyRenderer",
                "net/minecraft/client/renderer/SkyRenderer.java",
                SKY_RENDERER_SHA256,
                side = Neo2612GeneratedMixins.Side.CLIENT,
                family = "1.21.1 ClientLevel.getStarBrightness hook via SkyRenderer"
            )
        )
    }

    private fun registerCameraProjectionMixin() {
        val mixinPkg = mixins.packageName(project)
        val source = """
            // SPDX-License-Identifier: Apache-2.0
            package $mixinPkg;

            import net.minecraft.client.Camera;
            import net.minecraft.client.renderer.state.level.CameraRenderState;
            import org.joml.Matrix4f;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.ModifyArg;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

            @Mixin(Camera.class)
            public abstract class LegacyCameraProjectionMixin {
                @ModifyArg(
                    method = "update(Lnet/minecraft/client/DeltaTracker;)V",
                    at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;setupPerspective(FFFFF)V"),
                    index = 0
                )
                private float modporter${'$'}modifyPerspectiveNearPlane(float zNear) {
                    return $clientPkg.LegacyCameraProjectionHook.applyNearPlane(zNear);
                }

                @ModifyArg(
                    method = "createProjectionMatrixForCulling()Lorg/joml/Matrix4f;",
                    at = @At(value = "INVOKE", target = "Lorg/joml/Matrix4f;perspective(FFFFZ)Lorg/joml/Matrix4f;"),
                    index = 2
                )
                private float modporter${'$'}modifyCullingNearPlane(float zNear) {
                    return $clientPkg.LegacyCameraProjectionHook.applyNearPlane(zNear);
                }

                @Inject(
                    method = "extractRenderState(Lnet/minecraft/client/renderer/state/level/CameraRenderState;F)V",
                    at = @At("TAIL")
                )
                private void modporter${'$'}observeProjection(CameraRenderState cameraState, float partialTicks, CallbackInfo ci) {
                    Matrix4f matrix = cameraState.projectionMatrix;
                    $clientPkg.LegacyCameraProjectionHook.notifyProjection((double) ((Camera) (Object) this).getFov(), matrix);
                }
            }
        """.trimIndent() + "\n"
        mixins.register(
            project,
            Neo2612GeneratedMixins.Mixin(
                "LegacyCameraProjectionMixin",
                source,
                "net.minecraft.client.Camera",
                "net/minecraft/client/Camera.java",
                CAMERA_SHA256,
                side = Neo2612GeneratedMixins.Side.CLIENT,
                family = "1.21.1 GameRenderer.getProjectionMatrix hook via Camera"
            )
        )
    }

    fun generated(): Map<Path, String> {
        val out = linkedMapOf<Path, String>()
        val clientDir = project.resolve("src/main/java/${clientPkg.replace('.', '/')}")
        val modelDir = project.resolve("src/main/java/${modelPkg.replace('.', '/')}")
        val compatDir = project.resolve("src/main/java/${compatPkg.replace('.', '/')}")
        val mixinPkg = mixins.packageName(project)

        if (itemOverrideUsed) {
            val tpl = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyItemOverride.java.template"))
                .bufferedReader().use { it.readText() }
            out[modelDir.resolve("LegacyItemOverride.java")] = tpl.replace("@PACKAGE@", modelPkg)
        }

        if (mobEffectTexturesUsed) {
            out[clientDir.resolve("LegacyMobEffectTextures.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $clientPkg;

                import net.minecraft.client.Minecraft;
                import net.minecraft.client.gui.Gui;
                import net.minecraft.client.renderer.texture.TextureAtlasSprite;
                import net.minecraft.core.Holder;
                import net.minecraft.data.AtlasIds;
                import net.minecraft.world.effect.MobEffect;

                /** 1.21.1 MobEffectTextureManager mapped to 26.1.2 GUI atlas and Gui.getMobEffectSprite. */
                public final class LegacyMobEffectTextures {
                    public static final LegacyMobEffectTextures INSTANCE = new LegacyMobEffectTextures();

                    private LegacyMobEffectTextures() {}

                    public TextureAtlasSprite get(Holder<MobEffect> effect) {
                        return Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(AtlasIds.GUI).getSprite(Gui.getMobEffectSprite(effect));
                    }
                }
            """.trimIndent() + "\n"
        }

        if (renderSystemUsed) {
            val shaderPart = if (renderSystemShaderUsed) """
                    private static final LegacyShaderInstance POSITION_COLOR_SHADER = new LegacyShaderInstance("position_color");
                    private static final LegacyShaderInstance POSITION_TEX_SHADER = new LegacyShaderInstance("position_tex");
                    private static final LegacyShaderInstance POSITION_TEX_COLOR_SHADER = new LegacyShaderInstance("position_tex_color");
                    private static final LegacyShaderInstance PARTICLE_SHADER = new LegacyShaderInstance("particle");
                    private static final LegacyShaderInstance POSITION_SHADER = new LegacyShaderInstance("position");

                    public static LegacyShaderInstance getPositionColorShader() { return POSITION_COLOR_SHADER; }
                    public static LegacyShaderInstance getPositionTexShader() { return POSITION_TEX_SHADER; }
                    public static LegacyShaderInstance getPositionTexColorShader() { return POSITION_TEX_COLOR_SHADER; }
                    public static LegacyShaderInstance getParticleShader() { return PARTICLE_SHADER; }
                    public static LegacyShaderInstance getPositionShader() { return POSITION_SHADER; }

                    public static LegacyShaderInstance getShader() {
                        return LegacyShaderInstance.current();
                    }

                    public static void setShader(java.util.function.Supplier<? extends LegacyShaderInstance> supplier) {
                        LegacyShaderInstance.setCurrent(supplier);
                    }
            """.trimIndent() else ""
            out[clientDir.resolve("LegacyRenderSystem.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $clientPkg;

                import com.mojang.blaze3d.opengl.GlStateManager;
                import com.mojang.blaze3d.opengl.GlTexture;
                import com.mojang.blaze3d.vertex.VertexSorting;
                import net.minecraft.client.Minecraft;
                import net.minecraft.client.renderer.texture.AbstractTexture;
                import net.minecraft.resources.Identifier;
                import org.joml.Matrix4f;
                import org.joml.Matrix4fc;

                /** 1.21.1 RenderSystem legacy GL/shader/fog/color/texture compatibility facade on 26.1.2. */
                public final class LegacyRenderSystem {
                    private static final float[] SHADER_COLOR = new float[] { 1.0F, 1.0F, 1.0F, 1.0F };
                    private static final float[] SHADER_FOG_COLOR = new float[] { 0.0F, 0.0F, 0.0F, 1.0F };
                    private static final int[] SHADER_TEXTURES = new int[12];
                    private static float shaderFogStart = 0.0F;
                    private static float shaderFogEnd = 1.0F;
                    private static Matrix4f projectionMatrix = new Matrix4f();
                    private static VertexSorting vertexSorting = VertexSorting.DISTANCE_TO_ORIGIN;

                    private LegacyRenderSystem() {}

                    public static void runAsFancy(Runnable task) {
                        if (task != null) {
                            task.run();
                        }
                    }

                    public static void enableBlend() { GlStateManager._enableBlend(); }
                    public static void disableBlend() { GlStateManager._disableBlend(); }
                    public static void defaultBlendFunc() { GlStateManager._blendFuncSeparate(770, 771, 1, 0); }
                    public static void blendFunc(int src, int dst) { GlStateManager._blendFuncSeparate(src, dst, src, dst); }
                    public static void blendFunc(com.mojang.blaze3d.platform.SourceFactor src, com.mojang.blaze3d.platform.DestFactor dst) {
                        int s = glSourceFactor(src);
                        int d = glDestFactor(dst);
                        GlStateManager._blendFuncSeparate(s, d, s, d);
                    }
                    public static void blendFuncSeparate(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
                        GlStateManager._blendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
                    }
                    public static void blendFuncSeparate(
                        com.mojang.blaze3d.platform.SourceFactor srcRgb,
                        com.mojang.blaze3d.platform.DestFactor dstRgb,
                        com.mojang.blaze3d.platform.SourceFactor srcAlpha,
                        com.mojang.blaze3d.platform.DestFactor dstAlpha
                    ) {
                        GlStateManager._blendFuncSeparate(glSourceFactor(srcRgb), glDestFactor(dstRgb), glSourceFactor(srcAlpha), glDestFactor(dstAlpha));
                    }
                    private static int glSourceFactor(com.mojang.blaze3d.platform.SourceFactor f) {
                        return switch (f) {
                            case ZERO -> 0;
                            case ONE -> 1;
                            case SRC_COLOR -> 768;
                            case ONE_MINUS_SRC_COLOR -> 769;
                            case SRC_ALPHA -> 770;
                            case ONE_MINUS_SRC_ALPHA -> 771;
                            case DST_ALPHA -> 772;
                            case ONE_MINUS_DST_ALPHA -> 773;
                            case DST_COLOR -> 774;
                            case ONE_MINUS_DST_COLOR -> 775;
                            case SRC_ALPHA_SATURATE -> 776;
                            case CONSTANT_COLOR -> 32769;
                            case ONE_MINUS_CONSTANT_COLOR -> 32770;
                            case CONSTANT_ALPHA -> 32771;
                            case ONE_MINUS_CONSTANT_ALPHA -> 32772;
                        };
                    }
                    private static int glDestFactor(com.mojang.blaze3d.platform.DestFactor f) {
                        return switch (f) {
                            case ZERO -> 0;
                            case ONE -> 1;
                            case SRC_COLOR -> 768;
                            case ONE_MINUS_SRC_COLOR -> 769;
                            case SRC_ALPHA -> 770;
                            case ONE_MINUS_SRC_ALPHA -> 771;
                            case DST_ALPHA -> 772;
                            case ONE_MINUS_DST_ALPHA -> 773;
                            case DST_COLOR -> 774;
                            case ONE_MINUS_DST_COLOR -> 775;
                            case CONSTANT_COLOR -> 32769;
                            case ONE_MINUS_CONSTANT_COLOR -> 32770;
                            case CONSTANT_ALPHA -> 32771;
                            case ONE_MINUS_CONSTANT_ALPHA -> 32772;
                        };
                    }
                    public static void blendEquation(int mode) { org.lwjgl.opengl.GL14.glBlendEquation(mode); }
                    public static void enableCull() { GlStateManager._enableCull(); }
                    public static void disableCull() { GlStateManager._disableCull(); }
                    public static void enableDepthTest() { GlStateManager._enableDepthTest(); }
                    public static void disableDepthTest() { GlStateManager._disableDepthTest(); }
                    public static void depthMask(boolean flag) { GlStateManager._depthMask(flag); }
                    public static void depthFunc(int func) { GlStateManager._depthFunc(func); }
                    public static void activeTexture(int texture) { GlStateManager._activeTexture(texture); }
                    public static void bindTexture(int id) { GlStateManager._bindTexture(id); }
                    public static void polygonOffset(float factor, float units) { GlStateManager._polygonOffset(factor, units); }
                    public static void enablePolygonOffset() { GlStateManager._enablePolygonOffset(); }
                    public static void disablePolygonOffset() { GlStateManager._disablePolygonOffset(); }
                    public static void enableScissor(int x, int y, int width, int height) {
                        GlStateManager._enableScissorTest();
                        GlStateManager._scissorBox(x, y, width, height);
                    }
                    public static void disableScissor() { GlStateManager._disableScissorTest(); }
                    public static void clearColor(float r, float g, float b, float a) { org.lwjgl.opengl.GL11.glClearColor(r, g, b, a); }
                    public static void clear(int mask, boolean checkError) { GlStateManager._clear(mask); }
                    public static void clear(int mask) { GlStateManager._clear(mask); }
                    public static void viewport(int x, int y, int width, int height) { GlStateManager._viewport(x, y, width, height); }

                    public static void setShaderColor(float r, float g, float b, float a) {
                        SHADER_COLOR[0] = r;
                        SHADER_COLOR[1] = g;
                        SHADER_COLOR[2] = b;
                        SHADER_COLOR[3] = a;
                    }

                    public static float[] getShaderColor() {
                        return SHADER_COLOR;
                    }

                    public static void setShaderTexture(int unit, int glId) {
                        if (unit >= 0 && unit < SHADER_TEXTURES.length) {
                            SHADER_TEXTURES[unit] = glId;
                        }
                    }

                    public static void setShaderTexture(int unit, Identifier id) {
                        int glId = 0;
                        if (id != null) {
                            Minecraft mc = Minecraft.getInstance();
                            if (mc != null && mc.getTextureManager() != null) {
                                AbstractTexture tex = mc.getTextureManager().getTexture(id);
                                if (tex != null && tex.getTexture() instanceof GlTexture glTex) {
                                    glId = glTex.glId();
                                }
                            }
                        }
                        setShaderTexture(unit, glId);
                    }

                    public static int getShaderTexture(int unit) {
                        return unit >= 0 && unit < SHADER_TEXTURES.length ? SHADER_TEXTURES[unit] : 0;
                    }

                    public static void setShaderFogStart(float start) { shaderFogStart = start; }
                    public static float getShaderFogStart() { return shaderFogStart; }
                    public static void setShaderFogEnd(float end) { shaderFogEnd = end; }
                    public static float getShaderFogEnd() { return shaderFogEnd; }

                    public static void setShaderFogColor(float r, float g, float b) {
                        setShaderFogColor(r, g, b, 1.0F);
                    }

                    public static void setShaderFogColor(float r, float g, float b, float a) {
                        SHADER_FOG_COLOR[0] = r;
                        SHADER_FOG_COLOR[1] = g;
                        SHADER_FOG_COLOR[2] = b;
                        SHADER_FOG_COLOR[3] = a;
                    }

                    public static float[] getShaderFogColor() {
                        return SHADER_FOG_COLOR;
                    }

                    public static Matrix4f getProjectionMatrix() {
                        return new Matrix4f(projectionMatrix);
                    }

                    public static void setProjectionMatrix(Matrix4fc matrix, VertexSorting sorting) {
                        if (matrix != null) {
                            projectionMatrix = new Matrix4f(matrix);
                        }
                        if (sorting != null) {
                            vertexSorting = sorting;
                        }
                    }

                    public static VertexSorting getVertexSorting() {
                        return vertexSorting;
                    }

                $shaderPart
                }
            """.trimIndent() + "\n"
        }

        if (postChainUsed) {
            out[clientDir.resolve("LegacyPostChain.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $clientPkg;

                import com.mojang.blaze3d.pipeline.RenderTarget;
                import com.mojang.blaze3d.pipeline.TextureTarget;
                import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
                import java.io.IOException;
                import java.util.HashMap;
                import java.util.Map;
                import java.util.Set;
                import net.minecraft.client.Minecraft;
                import net.minecraft.client.renderer.PostChain;
                import net.minecraft.client.renderer.texture.TextureManager;
                import net.minecraft.resources.Identifier;
                import net.minecraft.server.packs.resources.ResourceManager;
                import org.jspecify.annotations.Nullable;

                /** 1.21.1 PostChain facade backed by 26.1.2 ShaderManager and TextureTarget. */
                public final class LegacyPostChain implements AutoCloseable {
                    private final Identifier id;
                    private final RenderTarget mainTarget;
                    private final Map<String, TextureTarget> tempTargets = new HashMap<>();
                    private int width;
                    private int height;

                    public LegacyPostChain(TextureManager textureManager, ResourceManager resourceManager, RenderTarget mainTarget, Identifier id) throws IOException {
                        this.id = id;
                        this.mainTarget = mainTarget;
                        this.width = Math.max(1, mainTarget.width);
                        this.height = Math.max(1, mainTarget.height);
                    }

                    public void resize(int width, int height) {
                        this.width = Math.max(1, width);
                        this.height = Math.max(1, height);
                        for (TextureTarget target : this.tempTargets.values()) {
                            target.resize(this.width, this.height);
                        }
                    }

                    public @Nullable RenderTarget getTempTarget(String name) {
                        if (name == null) {
                            return null;
                        }
                        return this.tempTargets.computeIfAbsent(name, key -> new TextureTarget(this.id + ":" + key, this.width, this.height, true));
                    }

                    public void process(float partialTick) {
                        PostChain chain = Minecraft.getInstance().getShaderManager().getPostChain(this.id, Set.of(PostChain.MAIN_TARGET_ID));
                        if (chain != null) {
                            chain.process(this.mainTarget, GraphicsResourceAllocator.UNPOOLED);
                        }
                    }

                    @Override
                    public void close() {
                        for (TextureTarget target : this.tempTargets.values()) {
                            target.destroyBuffers();
                        }
                        this.tempTargets.clear();
                    }
                }
            """.trimIndent() + "\n"
        }

        if (renderTargetUsed) {
            out[clientDir.resolve("LegacyRenderTarget.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $clientPkg;

                import com.mojang.blaze3d.pipeline.RenderTarget;
                import com.mojang.blaze3d.systems.RenderSystem;
                import java.util.Collections;
                import java.util.Map;
                import java.util.WeakHashMap;
                import net.minecraft.client.Minecraft;

                /** 1.21.1 RenderTarget legacy bindWrite/clear/setClearColor/blitToScreen helpers on 26.1.2. */
                public final class LegacyRenderTarget {
                    private static final Map<RenderTarget, Integer> CLEAR_COLORS = Collections.synchronizedMap(new WeakHashMap<>());

                    private LegacyRenderTarget() {}

                    public static void bindWrite(RenderTarget target, boolean setViewport) {
                        // 26.1.2 binds render targets per RenderPass through CommandEncoder.
                    }

                    public static void setClearColor(RenderTarget target, float r, float g, float b, float a) {
                        if (target == null) {
                            return;
                        }
                        int ri = Math.max(0, Math.min(255, Math.round(r * 255.0F)));
                        int gi = Math.max(0, Math.min(255, Math.round(g * 255.0F)));
                        int bi = Math.max(0, Math.min(255, Math.round(b * 255.0F)));
                        int ai = Math.max(0, Math.min(255, Math.round(a * 255.0F)));
                        CLEAR_COLORS.put(target, (ai << 24) | (ri << 16) | (gi << 8) | bi);
                    }

                    public static void clear(RenderTarget target, boolean onOsx) {
                        if (target == null || target.getColorTexture() == null) {
                            return;
                        }
                        int color = CLEAR_COLORS.getOrDefault(target, 0);
                        if (target.useDepth && target.getDepthTexture() != null) {
                            RenderSystem.getDevice().createCommandEncoder()
                                .clearColorAndDepthTextures(target.getColorTexture(), color, target.getDepthTexture(), 1.0);
                        } else {
                            RenderSystem.getDevice().createCommandEncoder()
                                .clearColorTexture(target.getColorTexture(), color);
                        }
                    }

                    public static void blitToScreen(RenderTarget target, int width, int height, boolean disableBlend) {
                        if (target == null || target.getColorTextureView() == null) {
                            return;
                        }
                        if (disableBlend) {
                            target.blitToScreen();
                        } else {
                            RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
                            if (main != null && main.getColorTextureView() != null) {
                                target.blitAndBlendToTexture(main.getColorTextureView());
                            } else {
                                target.blitToScreen();
                            }
                        }
                    }

                    public static int colorTextureId(RenderTarget target) {
                        if (target != null && target.getColorTexture() instanceof com.mojang.blaze3d.opengl.GlTexture glTex) {
                            return glTex.glId();
                        }
                        return 0;
                    }

                    public static int depthTextureId(RenderTarget target) {
                        if (target != null && target.getDepthTexture() instanceof com.mojang.blaze3d.opengl.GlTexture glTex) {
                            return glTex.glId();
                        }
                        return 0;
                    }
                }
            """.trimIndent() + "\n"
        }

        if (loadableSimpleTextureUsed) {
            out[clientDir.resolve("LegacyLoadableSimpleTexture.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $clientPkg;

                import net.minecraft.server.packs.resources.ResourceManager;

                /** Marker interface for 1.21.1 SimpleTexture subclasses implementing load(ResourceManager). */
                public interface LegacyLoadableSimpleTexture {
                    void modporter${'$'}load(ResourceManager resourceManager);
                }
            """.trimIndent() + "\n"
        }

        if (loadableAbstractTextureUsed) {
            out[clientDir.resolve("LegacyLoadableAbstractTexture.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $clientPkg;

                import java.io.IOException;
                import net.minecraft.client.renderer.texture.AbstractTexture;
                import net.minecraft.server.packs.resources.ResourceManager;

                /** 1.21.1 AbstractTexture subclass base preserving load(ResourceManager) throws IOException on 26.1.2. */
                public abstract class LegacyLoadableAbstractTexture extends AbstractTexture {
                    public abstract void load(ResourceManager resourceManager) throws IOException;
                }
            """.trimIndent() + "\n"
        }

        if (texturesUsed) {
            val dynamicPart = if (dynamicTextureInvokerUsed) """
                    public static void prepareDynamic(net.minecraft.client.renderer.texture.DynamicTexture texture) {
                        if (texture != null) {
                            (($mixinPkg.LegacyDynamicTextureInvoker) (Object) texture).modporter${'$'}createTexture("dynamic");
                        }
                    }
            """.trimIndent() else ""
            val loadableAbstractPart = if (loadableAbstractTextureUsed) """
                        if (texture instanceof LegacyLoadableAbstractTexture loadable) {
                            try {
                                loadable.load(Minecraft.getInstance().getResourceManager());
                            } catch (java.io.IOException e) {
                                manager.register(id, missingTexture());
                                return;
                            }
                        }
            """.trimIndent() else ""
            val loadablePart = if (loadableSimpleTextureUsed) """
                        if (texture instanceof LegacyLoadableSimpleTexture loadable) {
                            loadable.modporter${'$'}load(Minecraft.getInstance().getResourceManager());
                            manager.register(id, texture);
                            return;
                        }
            """.trimIndent() else ""
            val getTexturePart = if (textureManagerAccessorUsed) """
                    public static AbstractTexture getTexture(TextureManager manager, Identifier id, AbstractTexture fallback) {
                        return (($mixinPkg.LegacyTextureManagerAccessor) manager).modporter${'$'}byPath().getOrDefault(id, fallback);
                    }
            """.trimIndent() else ""
            out[clientDir.resolve("LegacyTextures.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $clientPkg;

                import net.minecraft.client.Minecraft;
                import net.minecraft.client.renderer.texture.AbstractTexture;
                import net.minecraft.client.renderer.texture.TextureManager;
                import net.minecraft.resources.Identifier;

                /** 1.21.1 TextureManager fallback lookup, SimpleTexture load registration, and DynamicTexture/NativeImage helpers. */
                public final class LegacyTextures {
                    private static AbstractTexture MISSING_SENTINEL;

                    private LegacyTextures() {}

                    public static AbstractTexture missingTexture() {
                        if (MISSING_SENTINEL == null) {
                            MISSING_SENTINEL = new net.minecraft.client.renderer.texture.DynamicTexture(
                                () -> "missingno",
                                net.minecraft.client.renderer.texture.MissingTextureAtlasSprite.generateMissingImage()
                            ) {
                                @Override
                                public void close() {}
                            };
                        }
                        return MISSING_SENTINEL;
                    }

                $getTexturePart

                    public static void register(TextureManager manager, Identifier id, AbstractTexture texture) {
                $loadablePart
                $loadableAbstractPart
                        if (texture instanceof net.minecraft.client.renderer.texture.ReloadableTexture reloadable) {
                            manager.registerAndLoad(id, reloadable);
                            return;
                        }
                        manager.register(id, texture);
                    }

                    public static int glId(AbstractTexture texture) {
                        if (texture != null && texture.getTexture() instanceof com.mojang.blaze3d.opengl.GlTexture glTex) {
                            return glTex.glId();
                        }
                        return 0;
                    }

                    public static void bind(AbstractTexture texture) {
                        int id = glId(texture);
                        if (id != 0) {
                            com.mojang.blaze3d.opengl.GlStateManager._bindTexture(id);
                        }
                    }

                    public static void setFilter(AbstractTexture texture, boolean blur, boolean mipmap) {
                        int id = glId(texture);
                        if (id != 0) {
                            com.mojang.blaze3d.opengl.GlStateManager._bindTexture(id);
                            int minFilter = blur ? (mipmap ? 9987 : 9729) : (mipmap ? 9986 : 9728);
                            int magFilter = blur ? 9729 : 9728;
                            org.lwjgl.opengl.GL11.glTexParameteri(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, org.lwjgl.opengl.GL11.GL_TEXTURE_MIN_FILTER, minFilter);
                            org.lwjgl.opengl.GL11.glTexParameteri(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, org.lwjgl.opengl.GL11.GL_TEXTURE_MAG_FILTER, magFilter);
                        }
                    }

                    public static byte[] asPngByteArray(com.mojang.blaze3d.platform.NativeImage image) throws java.io.IOException {
                        java.nio.file.Path temp = java.nio.file.Files.createTempFile("modporter-img-", ".png");
                        try {
                            image.writeToFile(temp);
                            return java.nio.file.Files.readAllBytes(temp);
                        } finally {
                            java.nio.file.Files.deleteIfExists(temp);
                        }
                    }

                    public static void downloadTexture(com.mojang.blaze3d.platform.NativeImage image, int level, boolean removeAlpha) {
                        if (image == null) {
                            return;
                        }
                        int w = image.getWidth();
                        int h = image.getHeight();
                        java.nio.ByteBuffer buf = org.lwjgl.system.MemoryUtil.memAlloc(w * h * 4);
                        try {
                            org.lwjgl.opengl.GL11.glPixelStorei(org.lwjgl.opengl.GL11.GL_PACK_ALIGNMENT, 1);
                            org.lwjgl.opengl.GL11.glGetTexImage(
                                org.lwjgl.opengl.GL11.GL_TEXTURE_2D,
                                level,
                                org.lwjgl.opengl.GL11.GL_RGBA,
                                org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE,
                                buf
                            );
                            for (int y = 0; y < h; y++) {
                                for (int x = 0; x < w; x++) {
                                    int idx = (y * w + x) * 4;
                                    int r = buf.get(idx) & 0xFF;
                                    int g = buf.get(idx + 1) & 0xFF;
                                    int b = buf.get(idx + 2) & 0xFF;
                                    int a = removeAlpha ? 0xFF : (buf.get(idx + 3) & 0xFF);
                                    image.setPixelABGR(x, y, (a << 24) | (b << 16) | (g << 8) | r);
                                }
                            }
                        } finally {
                            org.lwjgl.system.MemoryUtil.memFree(buf);
                        }
                    }

                    public static void flipY(com.mojang.blaze3d.platform.NativeImage image) {
                        if (image == null) {
                            return;
                        }
                        int w = image.getWidth();
                        int h = image.getHeight();
                        for (int y = 0; y < h / 2; y++) {
                            int other = h - 1 - y;
                            for (int x = 0; x < w; x++) {
                                int top = image.getPixel(x, y);
                                int bottom = image.getPixel(x, other);
                                image.setPixel(x, y, bottom);
                                image.setPixel(x, other, top);
                            }
                        }
                    }

                    public static int blockTintColor(
                        net.minecraft.client.color.block.BlockColors colors,
                        net.minecraft.world.level.block.state.BlockState state,
                        net.minecraft.client.renderer.block.BlockAndTintGetter level,
                        net.minecraft.core.BlockPos pos,
                        int tintIndex
                    ) {
                        if (colors == null || state == null || tintIndex < 0) {
                            return -1;
                        }
                        net.minecraft.client.color.block.BlockTintSource src = colors.getTintSource(state, tintIndex);
                        if (src == null) {
                            return -1;
                        }
                        return level != null && pos != null ? src.colorInWorld(state, level, pos) : src.color(state);
                    }

                $dynamicPart
                }
            """.trimIndent() + "\n"
        }

        if (metadataSerializerUsed) {
            out[clientDir.resolve("LegacyMetadataSectionSerializer.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $clientPkg;

                import com.google.gson.JsonElement;
                import com.google.gson.JsonObject;
                import com.mojang.serialization.Codec;
                import com.mojang.serialization.DataResult;
                import com.mojang.serialization.Dynamic;
                import com.mojang.serialization.JsonOps;
                import net.minecraft.server.packs.metadata.MetadataSectionType;

                /** 1.21.1 MetadataSectionSerializer interface bridged to 26.1.2 MetadataSectionType record. */
                public interface LegacyMetadataSectionSerializer<T> {
                    T fromJson(JsonObject json);

                    String getMetadataSectionName();

                    static <T> MetadataSectionType<T> asType(LegacyMetadataSectionSerializer<T> serializer) {
                        return serializer.modporter${'$'}asType();
                    }

                    default MetadataSectionType<T> modporter${'$'}asType() {
                        Codec<T> codec = Codec.PASSTHROUGH.comapFlatMap(
                            dyn -> {
                                JsonElement element = dyn.convert(JsonOps.INSTANCE).getValue();
                                if (!element.isJsonObject()) {
                                    return DataResult.error(() -> "Expected JsonObject for metadata section " + getMetadataSectionName());
                                }
                                return DataResult.success(fromJson(element.getAsJsonObject()));
                            },
                            value -> new Dynamic<>(JsonOps.INSTANCE, new JsonObject())
                        );
                        return new MetadataSectionType<>(getMetadataSectionName(), codec);
                    }
                }
            """.trimIndent() + "\n"
        }

        if (debugPacketsUsed) {
            out[compatDir.resolve("LegacyDebugPackets.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $compatPkg;

                /** 1.21.1 vanilla DebugPackets no-op compatibility facade (removed in 26.1.2). */
                public final class LegacyDebugPackets {
                    private LegacyDebugPackets() {}

                    public static void sendPathFindingPacket(Object level, Object mob, Object path, float maxDistance) {}
                    public static void sendNeighborsUpdatePacket(Object level, Object pos) {}
                    public static void sendGoalSelector(Object level, Object mob, Object goalSelector) {}
                    public static void sendEntityBrain(Object entity) {}
                    public static void sendPoiAddedPacket(Object level, Object pos) {}
                    public static void sendPoiRemovedPacket(Object level, Object pos) {}
                    public static void sendPoiTicketCountPacket(Object level, Object pos) {}
                    public static void sendVillageSectionsPacket(Object level, Object pos) {}
                    public static void sendStructurePacket(Object level, Object start) {}
                    public static void sendRaids(Object level, Object raids) {}
                    public static void sendBeeInfo(Object bee) {}
                    public static void sendHiveInfo(Object level, Object pos, Object state, Object hive) {}
                    public static void sendGameTestAddMarker(Object level, Object pos, String text, int color, int lifetime) {}
                    public static void sendGameTestClearPacket(Object level) {}
                }
            """.trimIndent() + "\n"
        }

        if (fluidLayerBridgeUsed) {
            out[clientDir.resolve("LegacyFluidLayerBridge.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $clientPkg;

                import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
                import net.minecraft.client.renderer.rendertype.RenderType;
                import net.minecraft.client.renderer.rendertype.RenderTypes;

                /** Converts between 26.1.2 ChunkSectionLayer and 1.21.1 fluid RenderType values. */
                public final class LegacyFluidLayerBridge {
                    private LegacyFluidLayerBridge() {}

                    public static RenderType toRenderType(ChunkSectionLayer layer) {
                        if (layer == ChunkSectionLayer.TRANSLUCENT) {
                            return RenderTypes.translucentMovingBlock();
                        }
                        if (layer == ChunkSectionLayer.CUTOUT) {
                            return RenderTypes.cutoutMovingBlock();
                        }
                        return RenderTypes.solidMovingBlock();
                    }

                    public static ChunkSectionLayer toChunkLayer(RenderType renderType, ChunkSectionLayer fallback) {
                        if (renderType == null) {
                            return fallback;
                        }
                        if (renderType.equals(RenderTypes.translucentMovingBlock())) {
                            return ChunkSectionLayer.TRANSLUCENT;
                        }
                        if (renderType.equals(RenderTypes.cutoutMovingBlock())) {
                            return ChunkSectionLayer.CUTOUT;
                        }
                        if (renderType.equals(RenderTypes.solidMovingBlock())) {
                            return ChunkSectionLayer.SOLID;
                        }
                        return fallback;
                    }
                }
            """.trimIndent() + "\n"
        }

        if (entityOutlineColorHookUsed) {
            out[clientDir.resolve("LegacyEntityOutlineColorHook.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $clientPkg;

                import java.util.function.ToIntFunction;
                import net.minecraft.world.entity.Entity;

                /** Dispatches migrated 1.21.1 LevelRenderer Entity#getTeamColor redirects during 26.1.2 EntityRenderer extraction. */
                public final class LegacyEntityOutlineColorHook {
                    private static volatile ToIntFunction<Entity> handler = Entity::getTeamColor;

                    private LegacyEntityOutlineColorHook() {}

                    public static void setHandler(ToIntFunction<Entity> fn) {
                        handler = fn != null ? fn : Entity::getTeamColor;
                    }

                    public static int apply(Entity entity) {
                        return handler.applyAsInt(entity);
                    }
                }
            """.trimIndent() + "\n"
        }

        if (entityValueIoUsed) {
            out[compatDir.resolve("LegacyEntityValueIo.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $compatPkg;

                import net.minecraft.nbt.CompoundTag;
                import net.minecraft.nbt.Tag;
                import net.minecraft.util.ExtraCodecs;
                import net.minecraft.world.level.storage.TagValueInput;
                import net.minecraft.world.level.storage.TagValueOutput;
                import net.minecraft.world.level.storage.ValueInput;
                import net.minecraft.world.level.storage.ValueOutput;

                /** Bridges 1.21.1 CompoundTag entity save/load mixin injections to 26.1.2 ValueOutput/ValueInput. */
                public final class LegacyEntityValueIo {
                    private LegacyEntityValueIo() {}

                    public static void writeTag(ValueOutput output, CompoundTag tag) {
                        if (output == null || tag == null || tag.isEmpty()) {
                            return;
                        }
                        if (output instanceof TagValueOutput tvo) {
                            tvo.store(tag);
                            return;
                        }
                        for (String key : tag.keySet()) {
                            Tag entry = tag.get(key);
                            if (entry != null) {
                                output.store(key, ExtraCodecs.NBT, entry);
                            }
                        }
                    }

                    public static CompoundTag readTag(ValueInput input) {
                        CompoundTag tag = new CompoundTag();
                        if (input instanceof TagValueInput tvi) {
                            for (String key : tvi.keySet()) {
                                input.read(key, ExtraCodecs.NBT).ifPresent(entry -> tag.put(key, entry));
                            }
                        }
                        return tag;
                    }
                }
            """.trimIndent() + "\n"
        }

        if (starBrightnessHookUsed) {
            out[clientDir.resolve("LegacyStarBrightnessHook.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $clientPkg;

                import net.minecraft.client.multiplayer.ClientLevel;

                /** Dispatches migrated 1.21.1 ClientLevel#getStarBrightness mixins during 26.1.2 SkyRenderer extraction. */
                public final class LegacyStarBrightnessHook {
                    @FunctionalInterface
                    public interface Handler {
                        float apply(ClientLevel level, float partialTicks, float original);
                    }

                    private static volatile Handler handler = (level, partialTicks, original) -> original;

                    private LegacyStarBrightnessHook() {}

                    public static void setHandler(Handler h) {
                        handler = h != null ? h : (level, partialTicks, original) -> original;
                    }

                    public static float apply(ClientLevel level, float partialTicks, float original) {
                        return handler.apply(level, partialTicks, original);
                    }
                }
            """.trimIndent() + "\n"
        }

        if (cameraProjectionHookUsed) {
            out[clientDir.resolve("LegacyCameraProjectionHook.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $clientPkg;

                import java.util.ArrayList;
                import java.util.LinkedHashMap;
                import java.util.List;
                import java.util.Map;
                import org.joml.Matrix4f;

                /** Dispatches migrated 1.21.1 GameRenderer#getProjectionMatrix near-plane and return hooks during 26.1.2 Camera projection updates. */
                public final class LegacyCameraProjectionHook {
                    @FunctionalInterface
                    public interface NearPlaneModifier {
                        float apply(float zNear);
                    }

                    @FunctionalInterface
                    public interface ProjectionObserver {
                        void accept(double fov, Matrix4f projection);
                    }

                    private static final Map<String, NearPlaneModifier> NEAR_PLANE_MODIFIERS = new LinkedHashMap<>();
                    private static final Map<String, ProjectionObserver> PROJECTION_OBSERVERS = new LinkedHashMap<>();

                    private LegacyCameraProjectionHook() {}

                    public static synchronized void putNearPlaneModifier(String key, NearPlaneModifier modifier) {
                        if (modifier == null) {
                            NEAR_PLANE_MODIFIERS.remove(key);
                        } else {
                            NEAR_PLANE_MODIFIERS.put(key, modifier);
                        }
                    }

                    public static float applyNearPlane(float zNear) {
                        List<NearPlaneModifier> snapshot;
                        synchronized (LegacyCameraProjectionHook.class) {
                            snapshot = NEAR_PLANE_MODIFIERS.isEmpty() ? List.of() : new ArrayList<>(NEAR_PLANE_MODIFIERS.values());
                        }
                        float current = zNear;
                        for (NearPlaneModifier modifier : snapshot) {
                            current = modifier.apply(current);
                        }
                        return current;
                    }

                    public static synchronized void putProjectionObserver(String key, ProjectionObserver observer) {
                        if (observer == null) {
                            PROJECTION_OBSERVERS.remove(key);
                        } else {
                            PROJECTION_OBSERVERS.put(key, observer);
                        }
                    }

                    public static void notifyProjection(double fov, Matrix4f projection) {
                        List<ProjectionObserver> snapshot;
                        synchronized (LegacyCameraProjectionHook.class) {
                            snapshot = PROJECTION_OBSERVERS.isEmpty() ? List.of() : new ArrayList<>(PROJECTION_OBSERVERS.values());
                        }
                        for (ProjectionObserver observer : snapshot) {
                            observer.accept(fov, projection);
                        }
                    }
                }
            """.trimIndent() + "\n"
        }

        if (serverEntityHelperUsed) {
            out[compatDir.resolve("LegacyServerEntity.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $compatPkg;

                import java.util.function.Consumer;
                import java.util.function.Predicate;
                import net.minecraft.network.protocol.Packet;
                import net.minecraft.network.protocol.game.ClientGamePacketListener;
                import net.minecraft.server.level.ServerEntity;
                import net.minecraft.server.level.ServerPlayer;

                /** Adapts 1.21.1 ServerEntity packet Consumer to 26.1.2 ServerEntity.Synchronizer. */
                public final class LegacyServerEntity {
                    private LegacyServerEntity() {}

                    public static ServerEntity.Synchronizer synchronizer(Consumer<Packet<? super ClientGamePacketListener>> broadcast) {
                        return new ServerEntity.Synchronizer() {
                            @Override
                            public void sendToTrackingPlayers(Packet<? super ClientGamePacketListener> packet) {
                                if (broadcast != null) {
                                    broadcast.accept(packet);
                                }
                            }

                            @Override
                            public void sendToTrackingPlayersAndSelf(Packet<? super ClientGamePacketListener> packet) {
                                if (broadcast != null) {
                                    broadcast.accept(packet);
                                }
                            }

                            @Override
                            public void sendToTrackingPlayersFiltered(Packet<? super ClientGamePacketListener> packet, Predicate<ServerPlayer> predicate) {
                                if (broadcast != null) {
                                    broadcast.accept(packet);
                                }
                            }
                        };
                    }
                }
            """.trimIndent() + "\n"
        }

        if (mixinSyncedAttachments.isNotEmpty()) {
            val fieldDecls = mixinSyncedAttachments.joinToString("\n") { slot ->
                """    public static final AttachmentType<${slot.valueTypeFqn}> ${slot.constName} = AttachmentType.<${slot.valueTypeFqn}>builder(() -> ${slot.defaultSupplierExpr}).sync(${slot.serializerExpr}.codec()).build();"""
            }
            val regDecls = mixinSyncedAttachments.joinToString("\n") { slot ->
                """            helper.register(ResourceKey.create(NeoForgeRegistries.Keys.ATTACHMENT_TYPES, Identifier.fromNamespaceAndPath("$modId", "${slot.regPath}")), ${slot.constName});"""
            }
            out[compatDir.resolve("LegacyMixinSyncedData.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $compatPkg;

                import net.minecraft.resources.Identifier;
                import net.minecraft.resources.ResourceKey;
                import net.minecraft.world.entity.Entity;
                import net.neoforged.bus.api.SubscribeEvent;
                import net.neoforged.fml.common.EventBusSubscriber;
                import net.neoforged.neoforge.attachment.AttachmentType;
                import net.neoforged.neoforge.registries.NeoForgeRegistries;
                import net.neoforged.neoforge.registries.RegisterEvent;

                /** Native NeoForge 26.1.2 synced data attachments replacing forbidden foreign-entity Mixin SynchedEntityData accessors. */
                @EventBusSubscriber(modid = "$modId")
                public final class LegacyMixinSyncedData {
                $fieldDecls

                    private LegacyMixinSyncedData() {}

                    public static <T> T get(Entity entity, AttachmentType<T> type) {
                        return entity.getData(type);
                    }

                    public static <T> void set(Entity entity, AttachmentType<T> type, T value) {
                        if (value == null) {
                            entity.removeData(type);
                        } else {
                            entity.setData(type, value);
                        }
                    }

                    @SubscribeEvent
                    static void register(RegisterEvent event) {
                        event.register(NeoForgeRegistries.Keys.ATTACHMENT_TYPES, helper -> {
                $regDecls
                        });
                    }
                }
            """.trimIndent() + "\n"
        }

        if (liquidBlockRendererUsed) {
            out[clientDir.resolve("LegacyLiquidBlockRenderer.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $clientPkg;

                import com.mojang.blaze3d.vertex.VertexConsumer;
                import net.minecraft.client.renderer.block.BlockAndTintGetter;
                import net.minecraft.client.renderer.block.FluidRenderer;
                import net.minecraft.core.BlockPos;
                import net.minecraft.world.level.block.state.BlockState;
                import net.minecraft.world.level.material.FluidState;

                /** 1.21.1 LiquidBlockRenderer subclass and active-renderer swap bridge on 26.1.2 FluidRenderer. */
                public class LegacyLiquidBlockRenderer {
                    public static final LegacyLiquidBlockRenderer DEFAULT = new LegacyLiquidBlockRenderer();
                    private static volatile LegacyLiquidBlockRenderer active = DEFAULT;
                    private static final ThreadLocal<FluidRenderer> CURRENT_RENDERER = new ThreadLocal<>();
                    private static final ThreadLocal<Boolean> IN_VANILLA_SUPER = ThreadLocal.withInitial(() -> Boolean.FALSE);

                    public static LegacyLiquidBlockRenderer current() {
                        return active;
                    }

                    public static void setCurrent(LegacyLiquidBlockRenderer renderer) {
                        active = renderer == null ? DEFAULT : renderer;
                    }

                    public void tesselate(
                        BlockAndTintGetter level,
                        BlockPos pos,
                        VertexConsumer consumer,
                        BlockState blockState,
                        FluidState fluidState
                    ) {
                        FluidRenderer renderer = CURRENT_RENDERER.get();
                        if (renderer == null) {
                            return;
                        }
                        boolean prev = IN_VANILLA_SUPER.get();
                        IN_VANILLA_SUPER.set(Boolean.TRUE);
                        try {
                            renderer.tesselate(level, pos, layer -> consumer, blockState, fluidState);
                        } finally {
                            IN_VANILLA_SUPER.set(prev);
                        }
                    }

                    public static boolean dispatch(
                        FluidRenderer vanilla,
                        BlockAndTintGetter level,
                        BlockPos pos,
                        VertexConsumer builder,
                        BlockState blockState,
                        FluidState fluidState
                    ) {
                        LegacyLiquidBlockRenderer current = active;
                        if (current == DEFAULT || IN_VANILLA_SUPER.get()) {
                            return false;
                        }
                        FluidRenderer prev = CURRENT_RENDERER.get();
                        CURRENT_RENDERER.set(vanilla);
                        try {
                            current.tesselate(level, pos, builder, blockState, fluidState);
                            return true;
                        } finally {
                            if (prev == null) {
                                CURRENT_RENDERER.remove();
                            } else {
                                CURRENT_RENDERER.set(prev);
                            }
                        }
                    }
                }
            """.trimIndent() + "\n"
        }

        if (postEffectsUsed) {
            out[clientDir.resolve("LegacyPostEffects.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $clientPkg;

                import net.minecraft.client.renderer.GameRenderer;
                import net.minecraft.resources.Identifier;
                import org.jspecify.annotations.Nullable;

                /** 1.21.1 GameRenderer#loadEffect / currentEffect / shutdownEffect bridge on 26.1.2 post effects. */
                public final class LegacyPostEffects {
                    private LegacyPostEffects() {}

                    public static final class Handle {
                        private final Identifier id;

                        public Handle(Identifier id) {
                            this.id = id;
                        }

                        public String getName() {
                            return this.id.getNamespace() + ":shaders/post/" + this.id.getPath() + ".json";
                        }
                    }

                    public static void loadEffect(GameRenderer renderer, Identifier location) {
                        if (renderer == null || location == null) {
                            return;
                        }
                        String path = location.getPath();
                        if (path.startsWith("shaders/post/")) {
                            path = path.substring("shaders/post/".length());
                        }
                        if (path.endsWith(".json")) {
                            path = path.substring(0, path.length() - ".json".length());
                        }
                        renderer.setPostEffect(Identifier.fromNamespaceAndPath(location.getNamespace(), path));
                    }

                    public static @Nullable Handle currentEffect(GameRenderer renderer) {
                        if (renderer == null) {
                            return null;
                        }
                        Identifier id = renderer.currentPostEffect();
                        return id == null ? null : new Handle(id);
                    }
                }
            """.trimIndent() + "\n"
        }

        if (elytraRotationsUsed) {
            val mixinPkg = mixins.packageName(project)
            out[clientDir.resolve("LegacyElytraRotations.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $clientPkg;

                import net.minecraft.world.entity.LivingEntity;

                /** 1.21.1 AbstractClientPlayer#elytraRotX/Y/Z state backed by 26.1.2 LivingEntity#elytraAnimationState. */
                public final class LegacyElytraRotations {
                    private LegacyElytraRotations() {}

                    public static float getRotX(LivingEntity entity) {
                        return (($mixinPkg.LegacyElytraAnimationAccessor) (Object) entity.elytraAnimationState).modporter${'$'}getRotX();
                    }

                    public static float setRotX(LivingEntity entity, float value) {
                        (($mixinPkg.LegacyElytraAnimationAccessor) (Object) entity.elytraAnimationState).modporter${'$'}setRotX(value);
                        return value;
                    }

                    public static float getRotY(LivingEntity entity) {
                        return (($mixinPkg.LegacyElytraAnimationAccessor) (Object) entity.elytraAnimationState).modporter${'$'}getRotY();
                    }

                    public static float setRotY(LivingEntity entity, float value) {
                        (($mixinPkg.LegacyElytraAnimationAccessor) (Object) entity.elytraAnimationState).modporter${'$'}setRotY(value);
                        return value;
                    }

                    public static float getRotZ(LivingEntity entity) {
                        return (($mixinPkg.LegacyElytraAnimationAccessor) (Object) entity.elytraAnimationState).modporter${'$'}getRotZ();
                    }

                    public static float setRotZ(LivingEntity entity, float value) {
                        (($mixinPkg.LegacyElytraAnimationAccessor) (Object) entity.elytraAnimationState).modporter${'$'}setRotZ(value);
                        return value;
                    }
                }
            """.trimIndent() + "\n"
        }

        if (entityWalkDistUsed) {
            out[compatDir.resolve("LegacyEntityWalkDist.java")] = """
                // SPDX-License-Identifier: Apache-2.0
                package $compatPkg;

                import net.minecraft.world.entity.Entity;

                /** 1.21.1 Entity#walkDistO previous-tick distance tracked from 26.1.2 Entity#moveDist. */
                public final class LegacyEntityWalkDist {
                    public interface Holder {
                        float modporter${'$'}walkDistO();
                    }

                    private LegacyEntityWalkDist() {}

                    public static float walkDistO(Entity entity) {
                        return entity instanceof Holder holder ? holder.modporter${'$'}walkDistO() : entity.moveDist;
                    }
                }
            """.trimIndent() + "\n"
        }

        return out
    }

    private fun planGlStateManagerBlendEnums(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val glStateManagerTouched = mutableListOf<Boolean>()
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            val sc = fa.scope as? FieldAccessExpr ?: continue
            val enumName = sc.nameAsString
            if (enumName != "SourceFactor" && enumName != "DestFactor") continue
            val outer = sc.scope.toString()
            if (outer != "GlStateManager" && outer != "com.mojang.blaze3d.platform.GlStateManager" && outer != "com.mojang.blaze3d.opengl.GlStateManager") continue
            glStateManagerTouched += true
            actions += {
                if (sc.parentNode.isPresent) {
                    sc.replace(StaticJavaParser.parseExpression("com.mojang.blaze3d.platform.$enumName"))
                }
            }
        }
        if (glStateManagerTouched.isNotEmpty()) {
            actions += {
                val codeText = unit.types.joinToString("\n") { it.toString() }
                if (!Regex("\\bGlStateManager\\b").containsMatchIn(codeText)) {
                    unit.imports.removeIf { imp ->
                        !imp.isStatic && !imp.isAsterisk && imp.nameAsString in setOf(
                            "com.mojang.blaze3d.platform.GlStateManager",
                            "com.mojang.blaze3d.opengl.GlStateManager"
                        )
                    }
                }
            }
        }
    }

    private fun planLiquidBlockRenderer(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val liquidFqn = "net.minecraft.client.renderer.block.LiquidBlockRenderer"
        val dispatcherFqn = "net.minecraft.client.renderer.block.BlockRenderDispatcher"
        val helper = "$clientPkg.LegacyLiquidBlockRenderer"
        var touched = false
        for (imp in unit.imports) {
            if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == liquidFqn) {
                touched = true
                actions += { imp.setName(helper) }
            }
        }
        for (cit in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (cit.nameAsString != "LiquidBlockRenderer") continue
            val qn = runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull()
            if (qn == liquidFqn || (qn == null && unit.imports.any { it.nameAsString == liquidFqn })) {
                touched = true
                actions += {
                    if (cit.parentNode.isPresent) {
                        cit.setScope(StaticJavaParser.parseClassOrInterfaceType(clientPkg))
                        cit.setName("LegacyLiquidBlockRenderer")
                    }
                }
            }
        }
        val handledFieldAccesses = Collections.newSetFromMap(IdentityHashMap<FieldAccessExpr, Boolean>())
        fun isDispatcherLiquidField(fa: FieldAccessExpr): Boolean {
            if (fa.nameAsString != "liquidBlockRenderer") return false
            val scType = runCatching { Neo2612Resolution.type(fa.scope, types).describe() }.getOrNull()
            if (scType == dispatcherFqn) return true
            val scCall = fa.scope as? MethodCallExpr
            return scCall != null && scCall.nameAsString == "getBlockRenderer" && scCall.arguments.isEmpty()
        }
        for (assign in unit.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java)) {
            if (assign.operator != com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN) continue
            val target = assign.target as? FieldAccessExpr ?: continue
            if (!isDispatcherLiquidField(target)) continue
            handledFieldAccesses += target
            touched = true
            actions += {
                if (assign.parentNode.isPresent) {
                    val liveValue = assign.value
                    val call = MethodCallExpr(StaticJavaParser.parseExpression(helper), "setCurrent")
                    assign.replace(call)
                    call.addArgument(liveValue)
                }
            }
        }
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            if (fa in handledFieldAccesses || !isDispatcherLiquidField(fa)) continue
            touched = true
            actions += {
                if (fa.parentNode.isPresent) {
                    fa.replace(StaticJavaParser.parseExpression("$helper.current()"))
                }
            }
        }
        if (touched) {
            liquidBlockRendererUsed = true
            mixins.register(
                project,
                Neo2612GeneratedMixins.Mixin(
                    name = "LegacyLiquidBlockRendererMixin",
                    source = """
                        // SPDX-License-Identifier: Apache-2.0
                        package @PACKAGE@;

                        import com.llamalad7.mixinextras.sugar.Local;
                        import com.mojang.blaze3d.vertex.VertexConsumer;
                        import net.minecraft.client.renderer.block.BlockAndTintGetter;
                        import net.minecraft.client.renderer.block.FluidRenderer;
                        import net.minecraft.core.BlockPos;
                        import net.minecraft.world.level.block.state.BlockState;
                        import net.minecraft.world.level.material.FluidState;
                        import org.spongepowered.asm.mixin.Mixin;
                        import org.spongepowered.asm.mixin.injection.At;
                        import org.spongepowered.asm.mixin.injection.Inject;
                        import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

                        @Mixin(FluidRenderer.class)
                        public abstract class LegacyLiquidBlockRendererMixin {
                            @Inject(
                                method = "tesselate",
                                at = @At(
                                    value = "INVOKE_ASSIGN",
                                    target = "Lnet/minecraft/client/renderer/block/FluidRenderer${'$'}Output;getBuilder(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;)Lcom/mojang/blaze3d/vertex/VertexConsumer;"
                                ),
                                cancellable = true
                            )
                            private void modporter${'$'}delegateLiquidBlockRenderer(
                                BlockAndTintGetter level,
                                BlockPos pos,
                                FluidRenderer.Output output,
                                BlockState blockState,
                                FluidState fluidState,
                                CallbackInfo ci,
                                @Local VertexConsumer builder
                            ) {
                                if ($helper.dispatch((FluidRenderer) (Object) this, level, pos, builder, blockState, fluidState)) {
                                    ci.cancel();
                                }
                            }
                        }
                    """.trimIndent() + "\n",
                    target = "net.minecraft.client.renderer.block.FluidRenderer",
                    targetSource = "net/minecraft/client/renderer/block/FluidRenderer.java",
                    targetSourceSha256 = "5a272611631a5b247b3cb584135399c8daff35aec70647e7e31e822a4308d217",
                    side = Neo2612GeneratedMixins.Side.CLIENT,
                    family = "legacy liquid block renderer"
                )
            )
        }
    }

    private fun planGameRendererPostEffects(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val helper = "$clientPkg.LegacyPostEffects"
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            if (name !in setOf("loadEffect", "currentEffect", "shutdownEffect")) continue
            val expectedArgs = if (name == "loadEffect") 1 else 0
            if (call.arguments.size != expectedArgs || call.scope.isEmpty) continue
            val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                ?: runCatching { Neo2612Resolution.type(call.scope.get(), types).describe() }.getOrNull()
            if (owner != GAME_RENDERER) continue
            when (name) {
                "shutdownEffect" -> actions += {
                    if (call.parentNode.isPresent) call.setName("clearPostEffect")
                }
                "loadEffect" -> {
                    postEffectsUsed = true
                    actions += {
                        if (call.parentNode.isPresent) {
                            val liveScope = call.scope.get()
                            val liveArg = call.getArgument(0)
                            val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), "loadEffect")
                            call.replace(replacement)
                            replacement.addArgument(liveScope)
                            replacement.addArgument(liveArg)
                        }
                    }
                }
                "currentEffect" -> {
                    postEffectsUsed = true
                    actions += {
                        if (call.parentNode.isPresent) {
                            val liveScope = call.scope.get()
                            val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), "currentEffect")
                            call.replace(replacement)
                            replacement.addArgument(liveScope)
                        }
                    }
                }
            }
        }
    }

    private fun planRenderNameTagEvent(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val eventFqn = "net.neoforged.neoforge.client.event.RenderNameTagEvent"
        val canRenderFqn = "$eventFqn.CanRender"
        val canRenderMethods = setOf(
            "getEntity", "getContent", "setContent", "getOriginalContent",
            "canRender", "setCanRender", "getEntityRenderer", "getEntityRenderState", "getPartialTick"
        )
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.parameters.size != 1) continue
            val param = method.getParameter(0)
            if (param.type.asString().substringAfterLast('.') != "RenderNameTagEvent") continue
            val paramFqn = runCatching { param.type.resolve().asReferenceType().qualifiedName }.getOrNull()
            if (paramFqn != eventFqn) continue
            val body = method.body.orElse(null) ?: continue
            val paramName = param.nameAsString
            val callsOnEvent = body.findAll(MethodCallExpr::class.java).filter {
                (it.scope.orElse(null) as? NameExpr)?.nameAsString == paramName
            }
            if (callsOnEvent.all { it.nameAsString in canRenderMethods }) {
                actions += { param.setType(StaticJavaParser.parseClassOrInterfaceType(canRenderFqn)) }
            }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.arguments.size != 7 || creation.type.nameAsString != "RenderNameTagEvent") continue
            val qn = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull()
            if (qn != eventFqn) continue
            val decl = creation.parentNode.orElse(null) as? VariableDeclarator
            actions += {
                if (creation.parentNode.isPresent) {
                    val entityArg = creation.getArgument(0)
                    val contentArg = creation.getArgument(1)
                    val rendererArg = creation.getArgument(2)
                    val partialTickArg = creation.getArgument(6)
                    val stateCall = MethodCallExpr(rendererArg.clone(), "createRenderState")
                    val replacement = ObjectCreationExpr(
                        null,
                        StaticJavaParser.parseClassOrInterfaceType(canRenderFqn),
                        NodeList()
                    )
                    creation.replace(replacement)
                    replacement.addArgument(entityArg)
                    replacement.addArgument(stateCall)
                    replacement.addArgument(contentArg)
                    replacement.addArgument(rendererArg)
                    replacement.addArgument(partialTickArg)
                    if (decl != null && decl.type.asString().substringAfterLast('.') == "RenderNameTagEvent") {
                        decl.setType(StaticJavaParser.parseClassOrInterfaceType(canRenderFqn))
                    }
                }
            }
        }
    }

    private fun planElytraRotations(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val playerFqn = "net.minecraft.client.player.AbstractClientPlayer"
        val helper = "$clientPkg.LegacyElytraRotations"
        val fieldToAxis = mapOf("elytraRotX" to "RotX", "elytraRotY" to "RotY", "elytraRotZ" to "RotZ")
        fun isPlayerElytraField(fa: FieldAccessExpr): String? {
            val axis = fieldToAxis[fa.nameAsString] ?: return null
            val scType = runCatching { Neo2612Resolution.type(fa.scope, types) }.getOrNull() ?: return null
            if (!scType.isReferenceType) return null
            val ref = scType.asReferenceType()
            val ok = ref.qualifiedName == playerFqn ||
                runCatching { ref.allAncestors.any { it.qualifiedName == playerFqn } }.getOrDefault(false)
            return if (ok) axis else null
        }
        val writes = mutableListOf<Triple<com.github.javaparser.ast.expr.AssignExpr, FieldAccessExpr, String>>()
        val lhsSet = Collections.newSetFromMap(IdentityHashMap<FieldAccessExpr, Boolean>())
        for (assign in unit.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java)) {
            val target = assign.target as? FieldAccessExpr ?: continue
            val axis = isPlayerElytraField(target) ?: continue
            if (assign.operator == com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN) {
                lhsSet += target
                writes += Triple(assign, target, axis)
            }
        }
        val reads = mutableListOf<Pair<FieldAccessExpr, String>>()
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            if (fa in lhsSet) continue
            val axis = isPlayerElytraField(fa) ?: continue
            reads += fa to axis
        }
        if (reads.isEmpty() && writes.isEmpty()) return
        elytraRotationsUsed = true
        mixins.register(
            project,
            Neo2612GeneratedMixins.Mixin(
                name = "LegacyElytraAnimationAccessor",
                source = """
                    // SPDX-License-Identifier: Apache-2.0
                    package @PACKAGE@;

                    import net.minecraft.world.entity.ElytraAnimationState;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Accessor;

                    @Mixin(ElytraAnimationState.class)
                    public interface LegacyElytraAnimationAccessor {
                        @Accessor("rotX")
                        float modporter${'$'}getRotX();

                        @Accessor("rotX")
                        void modporter${'$'}setRotX(float value);

                        @Accessor("rotY")
                        float modporter${'$'}getRotY();

                        @Accessor("rotY")
                        void modporter${'$'}setRotY(float value);

                        @Accessor("rotZ")
                        float modporter${'$'}getRotZ();

                        @Accessor("rotZ")
                        void modporter${'$'}setRotZ(float value);
                    }
                """.trimIndent() + "\n",
                target = "net.minecraft.world.entity.ElytraAnimationState",
                targetSource = "net/minecraft/world/entity/ElytraAnimationState.java",
                targetSourceSha256 = "f5d207c14fbbf27bdaba917953aca0425d5427f063c375dcfe3c9bddd45ad318",
                side = Neo2612GeneratedMixins.Side.COMMON,
                family = "legacy elytra animation rotations"
            )
        )
        // Rewrite inner reads first so live rhs nodes moved into setRot* already contain rewritten reads.
        for ((fa, axis) in reads) {
            actions += {
                if (fa.parentNode.isPresent) {
                    val liveScope = fa.scope
                    val call = MethodCallExpr(StaticJavaParser.parseExpression(helper), "get$axis")
                    fa.replace(call)
                    call.addArgument(liveScope)
                }
            }
        }
        for ((assign, target, axis) in writes) {
            actions += {
                if (assign.parentNode.isPresent) {
                    val liveScope = target.scope
                    val liveValue = assign.value
                    val call = MethodCallExpr(StaticJavaParser.parseExpression(helper), "set$axis")
                    assign.replace(call)
                    call.addArgument(liveScope)
                    call.addArgument(liveValue)
                }
            }
        }
    }

    private fun planEntityWalkDist(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val entityFqn = "net.minecraft.world.entity.Entity"
        val helper = "$compatPkg.LegacyEntityWalkDist"
        var needsWalkDistO = false
        fun isEntityType(expr: Expression): Boolean {
            val t = runCatching { Neo2612Resolution.type(expr, types) }.getOrNull() ?: return false
            if (!t.isReferenceType) return false
            val ref = t.asReferenceType()
            return ref.qualifiedName == entityFqn ||
                runCatching { ref.allAncestors.any { it.qualifiedName == entityFqn } }.getOrDefault(false)
        }
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            val name = fa.nameAsString
            if (name != "walkDist" && name != "walkDistO") continue
            if (!isEntityType(fa.scope)) continue
            if (name == "walkDist") {
                actions += { if (fa.parentNode.isPresent) fa.setName("moveDist") }
            } else {
                needsWalkDistO = true
                actions += {
                    if (fa.parentNode.isPresent) {
                        val liveScope = fa.scope
                        val call = MethodCallExpr(StaticJavaParser.parseExpression(helper), "walkDistO")
                        fa.replace(call)
                        call.addArgument(liveScope)
                    }
                }
            }
        }
        for (ne in unit.findAll(NameExpr::class.java)) {
            val name = ne.nameAsString
            if (name != "walkDist" && name != "walkDistO") continue
            val resolved = runCatching { ne.resolve() }.getOrNull() ?: continue
            if (!resolved.isField || resolved.asField().declaringType().qualifiedName != entityFqn) continue
            if (name == "walkDist") {
                actions += { if (ne.parentNode.isPresent) ne.setName("moveDist") }
            } else {
                needsWalkDistO = true
                actions += {
                    if (ne.parentNode.isPresent) {
                        ne.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper), "walkDistO", NodeList(com.github.javaparser.ast.expr.ThisExpr())))
                    }
                }
            }
        }
        if (needsWalkDistO) {
            entityWalkDistUsed = true
            mixins.register(
                project,
                Neo2612GeneratedMixins.Mixin(
                    name = "LegacyEntityWalkDistMixin",
                    source = """
                        // SPDX-License-Identifier: Apache-2.0
                        package @PACKAGE@;

                        import net.minecraft.world.entity.Entity;
                        import org.spongepowered.asm.mixin.Mixin;
                        import org.spongepowered.asm.mixin.Shadow;
                        import org.spongepowered.asm.mixin.Unique;
                        import org.spongepowered.asm.mixin.injection.At;
                        import org.spongepowered.asm.mixin.injection.Inject;
                        import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

                        @Mixin(Entity.class)
                        public abstract class LegacyEntityWalkDistMixin implements $helper.Holder {
                            @Shadow
                            public float moveDist;

                            @Unique
                            private float modporter${'$'}walkDistO;

                            @Inject(method = "baseTick", at = @At("HEAD"))
                            private void modporter${'$'}captureWalkDistO(CallbackInfo ci) {
                                this.modporter${'$'}walkDistO = this.moveDist;
                            }

                            @Override
                            public float modporter${'$'}walkDistO() {
                                return this.modporter${'$'}walkDistO;
                            }
                        }
                    """.trimIndent() + "\n",
                    target = entityFqn,
                    targetSource = "net/minecraft/world/entity/Entity.java",
                    targetSourceSha256 = "f03d8ba41fc253b97855aea7f39e058e003c76eabd22df41229d95f0c3b7e1cd",
                    side = Neo2612GeneratedMixins.Side.COMMON,
                    family = "legacy entity walkDistO"
                )
            )
        }
    }

    private fun planParticlePickSprite(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val tspFqn = "net.minecraft.client.particle.TextureSheetParticle"
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "pickSprite" || call.arguments.size != 1) continue
            val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
            if (owner != tspFqn) continue
            val receiverFqn = if (call.scope.isEmpty || call.scope.get() is ThisExpr) {
                val anon = call.findAncestor(ObjectCreationExpr::class.java).orElse(null)?.takeIf { it.anonymousClassBody.isPresent }
                val cls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                if (anon != null && (cls == null || cls.isAncestorOf(anon))) {
                    runCatching { anon.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                } else {
                    cls?.let { runCatching { it.resolve().qualifiedName }.getOrNull() ?: it.fullyQualifiedName.orElse(null) }
                }
            } else {
                runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
            }
            if (receiverFqn != null && receiverFqn in particleOwnersWithPickSprite) continue
            val useThisRandom = call.scope.isEmpty || call.scope.get() is ThisExpr
            actions += {
                if (call.parentNode.isPresent) {
                    val liveSprites = call.getArgument(0)
                    val randomExpr: Expression = StaticJavaParser.parseExpression(
                        if (useThisRandom) "this.random" else "net.minecraft.util.RandomSource.create()"
                    )
                    val getSprite = MethodCallExpr(null, "get", NodeList(randomExpr))
                    call.setName("setSprite")
                    call.setArgument(0, getSprite)
                    getSprite.setScope(liveSprites)
                }
            }
        }
    }

    private fun resolveTypeFqn(type: com.github.javaparser.ast.type.Type, unit: CompilationUnit): String? {
        runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()?.let { return it }
        val cit = type as? ClassOrInterfaceType ?: return null
        if (cit.scope.isPresent) return "${cit.scope.get()}.${cit.nameAsString}"
        val simple = cit.nameAsString
        unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == simple }?.let { return it.nameAsString }
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString
        unit.findAll(RecordDeclaration::class.java).firstOrNull { it.nameAsString == simple }?.let { rec ->
            return rec.fullyQualifiedName.orElse(if (pkg != null) "$pkg.$simple" else simple)
        }
        unit.findAll(ClassOrInterfaceDeclaration::class.java).firstOrNull { it.nameAsString == simple }?.let { cls ->
            return cls.fullyQualifiedName.orElse(if (pkg != null) "$pkg.$simple" else simple)
        }
        return null
    }

    private fun resolveZeroArgMemberReturnFqn(ownerFqn: String, memberName: String, unit: CompilationUnit): String? {
        for (rec in unit.findAll(RecordDeclaration::class.java)) {
            val recFqn = rec.fullyQualifiedName.orElse(null)
            if (recFqn == ownerFqn || rec.nameAsString == ownerFqn.substringAfterLast('.')) {
                val p = rec.parameters.firstOrNull { it.nameAsString == memberName }
                if (p != null) return resolveTypeFqn(p.type, unit)
            }
        }
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val clsFqn = cls.fullyQualifiedName.orElse(null)
            if (clsFqn == ownerFqn || cls.nameAsString == ownerFqn.substringAfterLast('.')) {
                val m = cls.getMethodsByName(memberName).singleOrNull { it.parameters.isEmpty() }
                if (m != null) return resolveTypeFqn(m.type, unit)
            }
        }
        val solved = runCatching { types.tryToSolveType(ownerFqn) }.getOrNull()
        if (solved != null && solved.isSolved) {
            val m = solved.correspondingDeclaration.allMethods.map { it.declaration }
                .firstOrNull { it.name == memberName && it.numberOfParams == 0 }
            if (m != null && m.returnType.isReferenceType) {
                return m.returnType.asReferenceType().qualifiedName
            }
        }
        return null
    }

    private fun isNativeImageReceiver(call: MethodCallExpr, sc: Expression, unit: CompilationUnit): Boolean {
        val resolved = runCatching { Neo2612Resolution.receiverType(call, types).asReferenceType().qualifiedName }.getOrNull()
        if (resolved == "com.mojang.blaze3d.platform.NativeImage") return true
        return inferDiamondLambdaReceiverFqn(sc, unit, types) == "com.mojang.blaze3d.platform.NativeImage"
    }

    private fun inferDiamondLambdaReceiverFqn(
        sc: Expression,
        unit: CompilationUnit,
        types: TypeSolver,
        depth: Int = 0
    ): String? {
        if (depth > 8) return null
        return when (sc) {
            is EnclosedExpr -> inferDiamondLambdaReceiverFqn(sc.inner, unit, types, depth + 1)
            is MethodCallExpr -> {
                if (sc.arguments.isNotEmpty()) return null
                val recv = sc.scope.orElse(null) ?: return null
                inferDiamondLambdaReceiverFqn(recv, unit, types, depth + 1)
                    ?.let { resolveZeroArgMemberReturnFqn(it, sc.nameAsString, unit) }
                    ?.let { return it }
                val ownerFqn = runCatching { Neo2612Resolution.receiverType(sc, types).asReferenceType().qualifiedName }.getOrNull()
                    ?: return null
                resolveZeroArgMemberReturnFqn(ownerFqn, sc.nameAsString, unit)
            }
            is NameExpr -> {
                var cur: Node? = sc.parentNode.orElse(null)
                while (cur != null) {
                    if (cur is BlockStmt) {
                        val vd = cur.findAll(VariableDeclarator::class.java).firstOrNull {
                            it.nameAsString == sc.nameAsString &&
                                (it.type is VarType || it.type.asString() == "var") &&
                                it.initializer.isPresent &&
                                !isNodeAncestor(sc, it.initializer.get())
                        }
                        if (vd != null) {
                            val init = vd.initializer.get()
                            val direct = runCatching { Neo2612Resolution.type(init, types).asReferenceType().qualifiedName }.getOrNull()
                            if (direct != null && direct !in setOf("java.lang.Object", "java.lang.AutoCloseable")) {
                                return direct
                            }
                            inferDiamondLambdaReceiverFqn(init, unit, types, depth + 1)?.let { return it }
                        }
                    }
                    if (cur is LambdaExpr) {
                        val paramIdx = cur.parameters.indexOfFirst { it.nameAsString == sc.nameAsString }
                        if (paramIdx >= 0) {
                            val paramType = cur.getParameter(paramIdx).type
                            if (paramType !is UnknownType && !paramType.isUnknownType) {
                                return resolveTypeFqn(paramType, unit)
                            }
                            val oce = cur.parentNode.orElse(null) as? ObjectCreationExpr ?: return null
                            if (!oce.type.isUsingDiamondOperator) return null
                            val argIdx = oce.arguments.indexOfFirst { it === cur }
                            if (argIdx < 0) return null
                            val targetRef: ResolvedReferenceType = when (val parent = oce.parentNode.orElse(null)) {
                                is AssignExpr -> if (parent.value === oce) {
                                    runCatching { Neo2612Resolution.type(parent.target, types).asReferenceType() }.getOrNull()
                                } else null
                                is VariableDeclarator -> if (parent.initializer.orElse(null) === oce) {
                                    runCatching { parent.type.resolve().asReferenceType() }.getOrNull()
                                } else null
                                is ReturnStmt -> oce.findAncestor(MethodDeclaration::class.java).orElse(null)?.let { md ->
                                    runCatching { md.type.resolve().asReferenceType() }.getOrNull()
                                }
                                else -> null
                            } ?: return null
                            val targetDecl = targetRef.typeDeclaration.orElse(null) ?: return null
                            val ctor = targetDecl.constructors.singleOrNull { it.numberOfParams == oce.arguments.size } ?: return null
                            if (argIdx >= ctor.numberOfParams) return null
                            val boundParam = targetRef.useThisTypeParametersOnTheGivenType(ctor.getParam(argIdx).type)
                            val fiType = boundParam.takeIf { it.isReferenceType }?.asReferenceType() ?: return null
                            val fiDecl = fiType.typeDeclaration.orElse(null) ?: return null
                            val targetValues = targetRef.typeParametersValues()
                            val targetTypeParams = targetDecl.typeParameters
                            val rawFiArgs = fiType.typeParametersValues()
                            val fiTypeArgs = if (rawFiArgs.any { it.isTypeVariable } && targetTypeParams.size == targetValues.size) {
                                rawFiArgs.map { arg ->
                                    if (arg.isTypeVariable) {
                                        val tpIdx = targetTypeParams.indexOfFirst { it.name == arg.asTypeParameter().name }
                                        if (tpIdx in targetValues.indices) targetValues[tpIdx] else arg
                                    } else arg
                                }
                            } else rawFiArgs
                            val lambdaParamCount = cur.parameters.size
                            val sam = fiDecl.allMethods.map { it.declaration }
                                .filter { it.isAbstract && it.numberOfParams == lambdaParamCount && it.declaringType().qualifiedName != "java.lang.Object" }
                                .distinctBy { it.name to it.numberOfParams }
                                .singleOrNull() ?: return null
                            var resolvedParam = fiType.useThisTypeParametersOnTheGivenType(sam.getParam(paramIdx).type)
                            if (resolvedParam.isTypeVariable) {
                                val tpName = resolvedParam.asTypeParameter().name
                                val fiTpIdx = fiDecl.typeParameters.indexOfFirst { it.name == tpName }
                                if (fiTpIdx in fiTypeArgs.indices) {
                                    resolvedParam = fiTypeArgs[fiTpIdx]
                                } else {
                                    val tgtTpIdx = targetTypeParams.indexOfFirst { it.name == tpName }
                                    if (tgtTpIdx in targetValues.indices) {
                                        resolvedParam = targetValues[tgtTpIdx]
                                    }
                                }
                            }
                            if (resolvedParam.isWildcard && resolvedParam.asWildcard().isBounded) {
                                resolvedParam = resolvedParam.asWildcard().boundedType
                            }
                            return if (resolvedParam.isReferenceType) resolvedParam.asReferenceType().qualifiedName else null
                        }
                    }
                    cur = cur.parentNode.orElse(null)
                }
                null
            }
            else -> null
        }
    }

    private fun isNodeAncestor(node: Node, candidateAncestor: Node): Boolean {
        var cur: Node? = node
        while (cur != null) {
            if (cur === candidateAncestor) return true
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun isShadowedLocal(ne: NameExpr, decl: VariableDeclarator, scopeNode: Node): Boolean {
        runCatching { ne.resolve().toAst().orElse(null) }.getOrNull()?.let { resolved ->
            return resolved !== decl && resolved !== decl.parentNode.orElse(null)
        }
        var cur: Node? = ne.parentNode.orElse(null)
        while (cur != null && cur !== scopeNode) {
            if (cur is BlockStmt) {
                val inner = cur.findAll(VariableDeclarator::class.java).any {
                    it !== decl && it.nameAsString == decl.nameAsString
                }
                if (inner) return true
            }
            if (cur is LambdaExpr && cur.parameters.any { it.nameAsString == decl.nameAsString }) {
                return true
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun isMutationTarget(fa: FieldAccessExpr): Boolean {
        val parent = fa.parentNode.orElse(null)
        if (parent is AssignExpr && parent.target === fa) return true
        if (parent is UnaryExpr && parent.expression === fa &&
            parent.operator in setOf(
                UnaryExpr.Operator.PREFIX_INCREMENT,
                UnaryExpr.Operator.POSTFIX_INCREMENT,
                UnaryExpr.Operator.PREFIX_DECREMENT,
                UnaryExpr.Operator.POSTFIX_DECREMENT
            )
        ) {
            return true
        }
        return false
    }

    private fun pruneUnusedImports(unit: CompilationUnit, vararg candidateFqns: String) {
        val codeText = unit.types.joinToString("\n") { it.toString() }
        val targetSet = candidateFqns.toSet()
        unit.imports.removeIf { imp ->
            !imp.isStatic && !imp.isAsterisk && imp.nameAsString in targetSet &&
                !Regex("\\b${Regex.escape(imp.name.identifier)}\\b").containsMatchIn(codeText)
        }
    }

    private fun annotationStringPairValues(ann: AnnotationExpr, key: String): List<StringLiteralExpr> {
        val valueExpr = when (ann) {
            is SingleMemberAnnotationExpr -> if (key == "value") ann.memberValue else return emptyList()
            is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == key }?.value ?: return emptyList()
            else -> return emptyList()
        }
        return when (valueExpr) {
            is StringLiteralExpr -> listOf(valueExpr)
            is ArrayInitializerExpr -> valueExpr.values.mapNotNull { it as? StringLiteralExpr }
            else -> emptyList()
        }
    }

    private fun singleInjectAtAnnotation(ann: AnnotationExpr): AnnotationExpr? {
        val expr = (ann as? NormalAnnotationExpr)?.pairs?.firstOrNull { it.nameAsString == "at" }?.value ?: return null
        return when (expr) {
            is AnnotationExpr -> expr
            is ArrayInitializerExpr -> expr.values.singleOrNull() as? AnnotationExpr
            else -> null
        }
    }

    private fun extractAtValueString(atAnn: AnnotationExpr): String? = when (atAnn) {
        is SingleMemberAnnotationExpr -> (atAnn.memberValue as? StringLiteralExpr)?.asString()
        is NormalAnnotationExpr -> (atAnn.pairs.firstOrNull { it.nameAsString == "value" }?.value as? StringLiteralExpr)?.asString()
        else -> null
    }

    private fun invokerDerivedName(methodName: String): String? = when {
        methodName.startsWith("invoke") && methodName.length > 6 -> methodName[6].lowercaseChar() + methodName.substring(7)
        methodName.startsWith("call") && methodName.length > 4 -> methodName[4].lowercaseChar() + methodName.substring(5)
        else -> null
    }

    private fun isDirectReturnOfCallable(ret: ReturnStmt, ownerMethod: MethodDeclaration): Boolean {
        var cur: Node? = ret.parentNode.orElse(null)
        while (cur != null) {
            if (cur === ownerMethod) return true
            if (cur is LambdaExpr || cur is ObjectCreationExpr || cur is com.github.javaparser.ast.body.CallableDeclaration<*>) {
                return false
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun rewriteVertexBufferMixinTarget(
        mixinAnn: AnnotationExpr,
        targetClassFqn: String,
        matchedSimpleNames: Set<String> = setOf("VertexBuffer", "LegacyVertexBuffer"),
        forceRemapFalse: Boolean = false
    ) {
        when (mixinAnn) {
            is SingleMemberAnnotationExpr -> {
                val suffix = if (forceRemapFalse) ", remap = false" else ""
                mixinAnn.replace(StaticJavaParser.parseAnnotation("@${mixinAnn.nameAsString}(targets = \"$targetClassFqn\"$suffix)"))
            }
            is NormalAnnotationExpr -> {
                val valuePair = mixinAnn.pairs.firstOrNull { it.nameAsString == "value" }
                if (valuePair != null) {
                    when (val v = valuePair.value) {
                        is ClassExpr -> {
                            valuePair.setName("targets")
                            valuePair.setValue(StringLiteralExpr(targetClassFqn))
                        }
                        is ArrayInitializerExpr -> {
                            val remaining = v.values.filter { elem ->
                                (elem as? ClassExpr)?.type?.asString()?.substringAfterLast('.') !in matchedSimpleNames
                            }
                            if (remaining.isEmpty()) {
                                valuePair.setName("targets")
                                valuePair.setValue(StringLiteralExpr(targetClassFqn))
                            } else {
                                v.values.clear()
                                remaining.forEach { v.values.add(it) }
                                val targetsPair = mixinAnn.pairs.firstOrNull { it.nameAsString == "targets" }
                                if (targetsPair == null) {
                                    mixinAnn.pairs.add(MemberValuePair("targets", StringLiteralExpr(targetClassFqn)))
                                }
                            }
                        }
                    }
                }
                if (forceRemapFalse) {
                    val remapPair = mixinAnn.pairs.firstOrNull { it.nameAsString == "remap" }
                    if (remapPair != null) {
                        remapPair.setValue(BooleanLiteralExpr(false))
                    } else {
                        mixinAnn.pairs.add(MemberValuePair("remap", BooleanLiteralExpr(false)))
                    }
                }
            }
        }
    }

    private fun planVertexConsumerMissingMethods(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        fun isVertexConsumerType(type: ClassOrInterfaceType): Boolean {
            val described = runCatching { type.resolve().describe() }.getOrNull()
            if (described != null) return described == "com.mojang.blaze3d.vertex.VertexConsumer"
            if (type.nameWithScope == "com.mojang.blaze3d.vertex.VertexConsumer") return true
            return type.nameAsString == "VertexConsumer" && unit.imports.any { imp ->
                !imp.isStatic && (imp.nameAsString == "com.mojang.blaze3d.vertex.VertexConsumer" ||
                    (imp.isAsterisk && imp.nameAsString == "com.mojang.blaze3d.vertex"))
            }
        }

        fun hasMethodSignature(members: List<BodyDeclaration<*>>, name: String, paramType: String): Boolean =
            members.filterIsInstance<MethodDeclaration>().any { method ->
                method.nameAsString == name &&
                    method.parameters.size == 1 &&
                    method.parameters[0].type.asString() == paramType
            }

        val lineWidthImplSource =
            "@Override public com.mojang.blaze3d.vertex.VertexConsumer setLineWidth(float width) { return this; }"
        val setColorImplSource =
            "@Override public com.mojang.blaze3d.vertex.VertexConsumer setColor(int color) { return this.setColor((color >> 16) & 0xFF, (color >> 8) & 0xFF, color & 0xFF, (color >>> 24) & 0xFF); }"

        fun addMissingMethods(members: com.github.javaparser.ast.NodeList<BodyDeclaration<*>>) {
            if (!hasMethodSignature(members, "setLineWidth", "float")) {
                actions += {
                    members.add(StaticJavaParser.parseBodyDeclaration(lineWidthImplSource))
                }
            }
            if (!hasMethodSignature(members, "setColor", "int")) {
                actions += {
                    members.add(StaticJavaParser.parseBodyDeclaration(setColorImplSource))
                }
            }
        }

        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface || cls.isAbstract || cls.extendedTypes.isNotEmpty()) continue
            if (cls.implementedTypes.none { isVertexConsumerType(it) }) continue
            addMissingMethods(cls.members)
        }

        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val body = creation.anonymousClassBody.orElse(null) ?: continue
            if (!isVertexConsumerType(creation.type)) continue
            addMissingMethods(body)
        }
    }
}
