package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.modporter.core.pipeline.ReportNote
import com.modporter.platforms.neoforge.ResolvedSourceModule
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * 1.21.1 baked models (BakedModel, NeoForge BakedModelWrapper, ItemOverrides, BakedQuad, ChunkRenderTypeSet,
 * ModelResourceLocation, ModelData) on 26.1.2, which replaced them with BlockStateModel parts and ItemModel render
 * states. The API type deltas name a generated legacy model runtime (`<owner>.v2612.client.model`); this family
 * emits that runtime and adapts the source shapes the deltas cannot:
 * - `ModelEvent.ModifyBakingResult#getModels()` becomes the live 1.21.1 model map of the 26.1.2 baking result
 *   (LegacyBakedModels.models), whose writes install LegacyBlockModelBridge / LegacyItemModelBridge;
 * - `Minecraft.getInstance().getBlockRenderer().getBlockModel(state)` (and the model shaper's) becomes the 1.21.1
 *   view of the state's 26.1.2 model (LegacyBakedModels.block);
 * - the 1.21.1 level parameter of getModelData overrides becomes the 26.1.2 client BlockAndTintGetter;
 * - the 1.21.1 model types a ModelBaker implementation names become the legacy ModelBaker's nested types.
 * A mod also gets the alpha-binarized cutout sprite copies (LegacyCutoutSprites with its blocks atlas source)
 * and the breaking overlay mixin. Shapes of later rounds (dynamic models, geometry loaders, consumer renderers)
 * fail closed with their 1.21.1 call path.
 */
class Neo2612BakedModels(private val project: Path, private val units: List<CompilationUnit>, private val types: TypeSolver,
                         private val mixins: Neo2612GeneratedMixins = Neo2612GeneratedMixins(),
                         private val transportedStaticItemCalls: Set<MethodCallExpr> = emptySet(),
                         private val linkedGenerators: (CompilationUnit) -> Boolean = { false },
                         sourceModules: () -> List<ResolvedSourceModule> = { emptyList() },
                         targetPonderPinned: Boolean = false) {
    companion object {
        const val BAKED_MODEL = "net.minecraft.client.resources.model.BakedModel"
        const val WRAPPER = "net.neoforged.neoforge.client.model.BakedModelWrapper"
        const val MODEL_BAKER = "net.minecraft.client.resources.model.ModelBaker"
        const val MODEL_BAKER_EXT = "net.neoforged.neoforge.client.extensions.IModelBakerExtension"
        const val MODIFY = "net.neoforged.neoforge.client.event.ModelEvent.ModifyBakingResult"
        const val BAKING_COMPLETED = "net.neoforged.neoforge.client.event.ModelEvent.BakingCompleted"
        const val MINECRAFT = "net.minecraft.client.Minecraft"
        const val DISPATCHER = "net.minecraft.client.renderer.block.BlockRenderDispatcher"
        const val SHAPER = "net.minecraft.client.renderer.block.BlockModelShaper"
        const val GETTER = "net.minecraft.world.level.BlockAndTintGetter"
        /** The 1.21.1 model API types whose methods a legacy model class may override. */
        val MODEL_API = setOf(BAKED_MODEL, WRAPPER, "net.neoforged.neoforge.client.extensions.IBakedModelExtension", "net.neoforged.neoforge.client.model.IDynamicBakedModel")
        const val GEOMETRY_EVENT = "net.neoforged.neoforge.client.event.ModelEvent.RegisterGeometryLoaders"
        const val LEGACY_RENDER_TYPE = "net.minecraft.client.renderer.RenderType"
        /** Model interfaces a `Type.super` call may name, with the generated interface declaring their default methods. */
        val SUPER_TYPES = mapOf(BAKED_MODEL to "LegacyBakedModel", "net.neoforged.neoforge.client.model.IDynamicBakedModel" to "LegacyDynamicBakedModel")
        const val UNBAKED_GEOMETRY = "net.neoforged.neoforge.client.model.geometry.IUnbakedGeometry"
        const val UNBAKED_GEOMETRY_HELPER = "net.neoforged.neoforge.client.model.geometry.UnbakedGeometryHelper"
        const val FACE_BAKERY = "net.minecraft.client.renderer.block.model.FaceBakery"
        const val BLOCK_MODEL_ROTATION = "net.minecraft.client.resources.model.BlockModelRotation"
        /** NeoForge 21.1 custom geometry and the 1.21.1 element types it bakes, which the API type deltas map onto the generated geometry runtime. */
        val GEOMETRY_TYPES = setOf("net.neoforged.neoforge.client.model.IDynamicBakedModel", UNBAKED_GEOMETRY,
            "net.neoforged.neoforge.client.model.geometry.IGeometryLoader", "net.neoforged.neoforge.client.model.geometry.IGeometryBakingContext",
            UNBAKED_GEOMETRY_HELPER, "net.neoforged.neoforge.client.RenderTypeGroup", "net.neoforged.neoforge.client.model.ExtraFaceData",
            "net.neoforged.neoforge.client.model.SimpleModelState", "net.minecraft.client.renderer.block.model.BlockElement",
            "net.minecraft.client.renderer.block.model.BlockElementFace", "net.minecraft.client.renderer.block.model.BlockFaceUV",
            "net.minecraft.client.renderer.block.model.BlockElementRotation", FACE_BAKERY, BLOCK_MODEL_ROTATION)
        private val ROTATIONS = listOf(0, 90, 180, 270).flatMap { x -> listOf(0, 90, 180, 270).map { y -> "X${x}_Y$y" } }
        /** The members of transported 1.21.1 types the generated runtime declares with their 1.21.1 behaviour; others fail closed. */
        val MEMBERS = mapOf(
            UNBAKED_GEOMETRY_HELPER to setOf("bakeElementFace"),
            FACE_BAKERY to setOf("bakeQuad"),
            MODEL_BAKER to setOf("getModelTextureGetter"),
            MODEL_BAKER_EXT to setOf("getModelTextureGetter"),
            GEOMETRY_EVENT to setOf("register"),
            "net.minecraft.client.renderer.block.model.BlockElement" to setOf("from", "to", "faces", "rotation", "shade", "uvsByFace", "getFaceData", "setFaceData"),
            "net.minecraft.client.renderer.block.model.BlockElementFace" to setOf("cullForDirection", "tintIndex", "texture", "uv", "faceData", "parent", "NO_TINT"),
            "net.minecraft.client.renderer.block.model.BlockFaceUV" to setOf("uvs", "rotation", "getU", "getV", "getReverseIndex", "setMissingUv"),
            "net.minecraft.client.renderer.block.model.BlockElementRotation" to setOf("origin", "axis", "angle", "rescale"),
            "net.neoforged.neoforge.client.model.ExtraFaceData" to setOf("color", "blockLight", "skyLight", "ambientOcclusion", "DEFAULT", "CODEC", "read"),
            "net.neoforged.neoforge.client.model.SimpleModelState" to setOf("getRotation", "isUvLocked", "mayApplyArbitraryRotation"),
            BLOCK_MODEL_ROTATION to setOf("by", "getRotation", "isUvLocked", "mayApplyArbitraryRotation", "values", "valueOf", "name", "ordinal") + ROTATIONS,
            "net.neoforged.neoforge.client.RenderTypeGroup" to setOf("block", "entity", "entityFabulous", "isEmpty", "EMPTY"))
        /** IUnbakedGeometry methods 1.21.1 called while loading models, which the legacy geometry types do not call. */
        val GEOMETRY_LOAD_METHODS = setOf("resolveParents", "getConfigurableComponentNames")
        /** Generated geometry runtime (owner package) and its mod registration. */
        val GEOMETRY_RUNTIME = listOf("LegacyGeometryLoader", "LegacyUnbakedGeometry", "LegacyGeometryBakingContext", "LegacyRenderTypeGroup", "LegacyDynamicBakedModel",
            "LegacyExtraFaceData", "LegacyBlockFaceUV", "LegacyBlockElementFace", "LegacyBlockElement", "LegacyBlockElementRotation", "LegacyBlockModelRotation",
            "LegacySimpleModelState", "LegacyModelStates", "LegacyFaceBakery", "LegacyUnbakedGeometryHelper")
        /** The 1.21.1 identifier factories a loader id may be built with. */
        val IDENTIFIER_FACTORIES = setOf("fromNamespaceAndPath", "parse", "withDefaultNamespace")
        const val TARGET_GETTER = "net.minecraft.client.renderer.block.BlockAndTintGetter"
        /** The source types the API type deltas map onto the generated model runtime. */
        val MODEL_TYPES = setOf(BAKED_MODEL, WRAPPER, MODEL_BAKER, "net.minecraft.client.renderer.block.model.BakedQuad",
            "net.minecraft.client.renderer.block.model.ItemOverrides", "net.neoforged.neoforge.client.ChunkRenderTypeSet",
            "net.minecraft.client.resources.model.ModelResourceLocation")
        /** The 1.21.1 model types of ModelBaker signatures, as the legacy ModelBaker's nested types. */
        val BAKER_TYPES = mapOf("net.minecraft.client.resources.model.Material" to "Material",
            "net.minecraft.client.resources.model.ModelState" to "ModelState", "net.minecraft.client.resources.model.UnbakedModel" to "UnbakedModel")
        /** BakedModel and IBakedModelExtension (NeoForge 21.1) methods LegacyBakedModel declares. */
        val MODEL_METHODS = setOf("getQuads", "useAmbientOcclusion", "isGui3d", "usesBlockLight", "isCustomRenderer", "getParticleIcon",
            "getTransforms", "getOverrides", "applyTransform", "getModelData", "getRenderTypes", "getRenderPasses")
        /** Model shapes with no transport in this round, with their 1.21.1 role. */
        /**
         * NeoForge 21.1 quad building and transforming (QuadBakingVertexConsumer, QuadTransformers, IQuadTransformer), which
         * the API type deltas map onto the generated [QUAD_RUNTIME] working on 1.21.1 baked quads.
         */
        val QUAD_TYPES = setOf("net.neoforged.neoforge.client.model.pipeline.QuadBakingVertexConsumer", "net.neoforged.neoforge.client.model.QuadTransformers",
            "net.neoforged.neoforge.client.model.IQuadTransformer")
        val QUAD_RUNTIME = listOf("LegacyQuadBakingVertexConsumer", "LegacyQuadTransformer", "LegacyQuadTransformers")
        const val ITEM_TRANSFORMS = "net.minecraft.client.renderer.block.model.ItemTransforms"
        const val BLOCK_MODEL = "net.minecraft.client.renderer.block.model.BlockModel"
        val PENDING_TYPES = mapOf(
            "net.neoforged.neoforge.client.model.data.MultipartModelData" to "multipart model data, which 26.1.2 NeoForge removed",
            "net.neoforged.neoforge.client.event.RegisterNamedRenderTypesEvent" to "named render type registration, which the legacy geometry context resolves to the vanilla names only",
            "net.neoforged.neoforge.client.model.CompositeModel" to "a NeoForge 21.1 composite model built in code",
            "net.neoforged.neoforge.client.model.geometry.BlockGeometryBakingContext" to "the geometry baking context of a 1.21.1 JSON model",
            "net.neoforged.neoforge.client.model.geometry.StandaloneGeometryBakingContext" to "a standalone geometry baking context",
            "net.neoforged.neoforge.client.model.IModelBuilder" to "a NeoForge 21.1 baked model builder",
            "net.minecraft.client.renderer.block.model.BlockModel" to "a 1.21.1 JSON block model in code",
            "net.minecraft.client.resources.model.SimpleBakedModel" to "a 1.21.1 simple baked model built in code")
        /** NeoForge 21.1 model data package; 26.1.2 moved ModelData and ModelProperty to net.neoforged.neoforge.model.data. */
        const val DATA_PACKAGE = "net.neoforged.neoforge.client.model.data"
        /** Consumer calls on 1.21.1 model renderers with no transport in this round. */
        val PENDING_CALLS = mapOf(
            "$DISPATCHER#renderBatched" to "draws a block model into a buffer")
        private val pendingCallNames = PENDING_CALLS.keys.mapTo(mutableSetOf()) { it.substringAfter('#') }
        const val MODEL_RENDERER = "net.minecraft.client.renderer.block.ModelBlockRenderer"
        const val VERTEX_CONSUMER = "com.mojang.blaze3d.vertex.VertexConsumer"
        const val MODEL_MANAGER = "net.minecraft.client.resources.model.ModelManager"
        const val ITEM_MODEL_SHAPER = "net.minecraft.client.renderer.ItemModelShaper"
        const val ITEM_RENDERER = "net.minecraft.client.renderer.entity.ItemRenderer"
        const val REGISTER_ADDITIONAL = "net.neoforged.neoforge.client.event.ModelEvent.RegisterAdditional"
        const val SHEETS = "net.minecraft.client.renderer.Sheets"
        const val BLOCK_ENTITY_RENDERER = "net.minecraft.client.renderer.blockentity.BlockEntityRenderer"
        private const val RENDERER_CONTEXT = "net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider.Context"
        const val ITEM_STACK_RENDERER = "net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer"
        const val SIMPLE_BAKED_MODEL = "net.minecraft.client.resources.model.SimpleBakedModel"
        const val COMPOSITE_BUILDER = "net.neoforged.neoforge.client.model.generators.loaders.CompositeModelBuilder"
        /** The NeoForge 21.1 model generators package and its block state generator types (Neo2612Datagen's BlockModelBuilder trigger). */
        const val GENERATORS = "net.neoforged.neoforge.client.model.generators"
        val BLOCK_STATE_GENERATORS = setOf("BlockStateProvider", "BlockModelProvider", "BlockModelBuilder", "ConfiguredModel",
            "VariantBlockStateBuilder", "MultiPartBlockStateBuilder")
        const val ITEM_TRANSFORM = "net.minecraft.client.renderer.block.model.ItemTransform"
        const val MODEL_BAKERY = "net.minecraft.client.resources.model.ModelBakery"
        val ITEM_TRANSFORM_FIELDS = setOf("rotation", "translation", "scale", "rightRotation")
        /**
         * 1.21.1 consumers drawing a legacy model into a buffer the caller took from a buffer source: the argument count
         * of each overload and the index of its buffer (LegacyBlockRenderer, which reads the buffer's render type).
         */
        val BUFFER_CONSUMERS = mapOf("$MODEL_RENDERER#tesselateBlock" to mapOf(10 to 5, 12 to 5), "$MODEL_RENDERER#renderModel" to mapOf(9 to 1, 11 to 1),
            "$ITEM_RENDERER#renderQuadList" to mapOf(6 to 1), "$ITEM_RENDERER#renderModelLists" to mapOf(6 to 5))
        /** The 1.21.1 vanilla block render shapes of the legacy block renderer (renderSingleBlock). */
        const val SHAPES_RESOURCE = "/rules/neoforge1211to2612/vanilla-block-render-shapes.json"
        /** NeoForge 21.1 NamedRenderTypeManager names of block render types. */
        val HINTS = mapOf("minecraft:solid" to "SOLID", "minecraft:cutout_mipped" to "CUTOUT_MIPPED", "minecraft:cutout_mipped_all" to "CUTOUT_MIPPED_ALL",
            "minecraft:cutout" to "CUTOUT", "minecraft:translucent" to "TRANSLUCENT", "minecraft:tripwire" to "TRIPWIRE")
        const val LEVEL_RENDERER_SOURCE = "net/minecraft/client/renderer/LevelRenderer.java"
        const val LEVEL_RENDERER_SHA256 = "0dc0f37214f1228f86911674c8f3fb5a9aa34d6e328f1ec730e9208781976a11"
        const val BLOCK_STATE_MODEL_SOURCE = "net/minecraft/client/renderer/block/dispatch/BlockStateModel.java"
        const val BLOCK_STATE_MODEL_SHA256 = "48541a453af496802d59c8a97c978686606fbe06c7745edbe48b38ca4979041c"
        const val CUBOID_ITEM_MODEL_SOURCE = "net/minecraft/client/renderer/item/CuboidItemModelWrapper.java"
        const val CUBOID_ITEM_MODEL_SHA256 = "d6d5f915303d9a29f7b29822e5cdd95bee7f2d21f3bd8afa555700f6c0761656"
        val RUNTIME = listOf("LegacyBakedModel", "LegacyBakedModelWrapper", "LegacyBakedQuad", "LegacyItemOverrides", "LegacyModelBaker",
            "LegacyChunkRenderTypeSet", "LegacyRenderTypes", "LegacyItemTransforms", "LegacyModelResourceLocation", "LegacyLayers")
        val MOD_RUNTIME = listOf("LegacyBakedModels", "LegacyBlockModelBridge", "LegacyItemModelBridge", "LegacyCutoutSprites", "LegacyBlockRenderer")
    }

    var used = false
        private set
    /** Whether the project installs or reads models through the 1.21.1 registry (needs the bridges). */
    private var registry = false
    val usesRegistryBridge: Boolean get() = used && registry
    private var registryUnit: CompilationUnit? = null
    /** Whether the project names NeoForge 21.1 geometry types (needs the generated geometry runtime). */
    private var geometry = false
    /** Whether the project names NeoForge 21.1 quad building or transforming (needs the generated quad runtime). */
    private var quads = false
    /** Whether the project needs the legacy composite loader even if it registers no Java geometry loaders. */
    private var legacyComposites = false
    /** Ids of the 1.21.1 geometry loaders the project registers. */
    private val loaders = sortedSetOf<String>()
    /** Models reaching those loaders, with their 1.21.1 render type hint (empty for none). */
    private val hints = sortedMapOf<String, String>()
    /** Compile-time model ids each 1.21.1 geometry class (binary name) bakes through its ModelBaker, which 26.1.2 must discover first. */
    private val geometryDependencies = sortedMapOf<String, java.util.SortedSet<String>>()
    /** Units building 1.21.1 BlockModels in geometry only to resolve their parents (the generated LegacyBlockModel). */
    private val parentModelUnits = mutableListOf<CompilationUnit>()
    private val actions = mutableMapOf<CompilationUnit, MutableList<() -> Unit>>()
    private val failures = mutableMapOf<CompilationUnit, String>()
    private val viewSites = mutableListOf<Pair<CompilationUnit, String>>()
    /** Sites of the legacy block model consumers (LegacyBlockRenderer), with the 1.21.1 call. */
    private val consumerSites = mutableListOf<Pair<CompilationUnit, String>>()
    /** Sites of tesselateBlock into a VertexConsumer the caller holds (LegacyBlockRenderer), with the 1.21.1 call. */
    private val heldConsumerSites = mutableListOf<Pair<CompilationUnit, String>>()
    /** Sites of 1.21.1 ModelBlockRenderer.enableCaching/clearCache, now BlockModelLighter's. */
    private val cacheSites = mutableListOf<Pair<CompilationUnit, String>>()
    /** 1.21.1 ItemTransforms built in code, which 26.1.2 gives a NO_TRANSFORM ON_SHELF transform. */
    private val itemTransformSites = mutableListOf<Pair<CompilationUnit, String>>()
    /** Sites of 1.21.1 ItemRenderer#render with a legacy model (LegacyBlockRenderer.render), with the 1.21.1 call. */
    private val itemSites = mutableListOf<Pair<CompilationUnit, String>>()
    /** ItemRenderer#getModel sites whose model only reaches ItemRenderer#render, drawn natively for items the project does not own. */
    private val nativeSites = mutableListOf<Pair<CompilationUnit, String>>()

    /**
     * Whether the 1.21.1 model [call] resolves is only passed through to ItemRenderer#render (8 arguments) as its model,
     * directly or through a local variable never assigned again whose every read is such a render argument, a
     * usesBlockLight() read (exact in 26.1.2 ItemStackRenderState#usesBlockLight) or an isGui3d() read (the 26.1.2
     * model depth, the platform change LegacyItemRenderer#getModel already reads; noted per site).
     */
    private fun passThrough(unit: CompilationUnit, call: MethodCallExpr): Boolean {
        fun renderModel(node: Node, parent: Node?) = parent is MethodCallExpr && parent.nameAsString == "render" && parent.arguments.size == 8 &&
            parent.arguments[7] === node && consumerOwner(parent) == ITEM_RENDERER
        val parent = call.parentNode.orElse(null)
        if (renderModel(call, parent)) return true
        val declarator = parent as? com.github.javaparser.ast.body.VariableDeclarator ?: return false
        if (declarator.initializer.orElse(null) !== call || declarator.parentNode.orElse(null) !is com.github.javaparser.ast.expr.VariableDeclarationExpr) return false
        val reads = unit.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).filter { it.nameAsString == declarator.nameAsString && local(it) === declarator }
        return reads.isNotEmpty() && reads.all { read ->
            val use = read.parentNode.orElse(null)
            renderModel(read, use) || use is MethodCallExpr && use.scope.orElse(null) === read && use.nameAsString in setOf("usesBlockLight", "isGui3d") && use.arguments.isEmpty()
        }
    }
    /** Legacy model render types chosen as the 1.21.1 vanilla leaves layer, now by the 26.1.2 cutoutLeaves option. */
    private val leavesSites = mutableListOf<Pair<CompilationUnit, String>>()
    /** Local variables holding Minecraft's 1.21.1 BlockRenderDispatcher whose every use the legacy consumers read. */
    private val held = mutableListOf<com.github.javaparser.ast.body.VariableDeclarator>()
    private val contextDispatchers = mutableSetOf<Pair<String, String>>()
    /** Local variables holding Minecraft's 1.21.1 ItemRenderer whose every use the legacy model consumers read. */
    private val heldItems = mutableListOf<com.github.javaparser.ast.body.VariableDeclarator>()
    /** Local variables holding Minecraft's 1.21.1 ModelBlockRenderer whose every use the legacy block model consumers read. */
    private val heldModelRenderers = mutableListOf<com.github.javaparser.ast.body.VariableDeclarator>()
    /** Expressions whose types this family renames in place, reprinted by the API pass. */
    private val reprints = mutableMapOf<CompilationUnit, MutableList<com.github.javaparser.ast.expr.Expression>>()
    private val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "Legacy baked models need a mod id or rootProject.name" }
    private val modId = Neo2612ModMetadata.modIdOrNull(project)
    private val pkg = "com.modporter.generated.$owner.v2612.client.model"
    private val legacyBlockConsumers = Neo2612LegacyBlockConsumers(sourceModules, targetPonderPinned)
    private val cutoutPipeline by lazy { Neo2612LegacyRenderTypes.cutoutPipeline(project, units) }
    private var simpleModel = false
    private var forwardedLoaderReg = false

    /** Project block classes whose inherited vanilla render shape 26.1.2 changed (1.21.1 BaseEntityBlock INVISIBLE). */
    private val renderShapes = Neo2612InheritedRenderShapes(units)
    /** Topmost project classes inheriting a vanilla 1.21.1 ENTITYBLOCK_ANIMATED, for the block layer family. */
    val inheritedAnimated: Map<String, String> get() = renderShapes.animated

    // BlockEntityRendererProvider.Context now exposes a model resolver. Preserve the
    // context value across method boundaries only when every call supplies a field
    // populated by that exact getter and the callee uses it solely for model draws.
    private val forwardedDispatchers = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Node, Boolean>())
    private val forwardedOwners = mutableSetOf<String>()

    private fun bindForwardedDispatchers() {
        val methods = units.filter { unit -> unit.imports.any { it.nameAsString == DISPATCHER || it.isAsterisk && it.nameAsString == DISPATCHER.substringBeforeLast('.') } }.flatMap { u -> u.findAll(MethodDeclaration::class.java).filter { m ->
            m.parameters.size == 1 && m.getParameter(0).typeAsString.substringAfterLast('.') == "BlockRenderDispatcher" &&
                (m.getParameter(0).type as? ClassOrInterfaceType)?.let(::qualified) == DISPATCHER
        } }
        if (methods.isEmpty()) return
        data class ContextField(val type: ClassOrInterfaceType, val getter: MethodCallExpr)
        val origins = mutableMapOf<Pair<String, String>, ContextField>()
        for (unit in units) for (type in unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()) {
            if (type.fields.none { it.variables.any { v -> v.typeAsString.substringAfterLast('.') == "BlockRenderDispatcher" } }) continue
            if (type.implementedTypes.none { qualified(it) == BLOCK_ENTITY_RENDERER }) continue
            val constructor = type.constructors.singleOrNull() ?: continue
            val context = constructor.parameters.singleOrNull {
                (it.type as? ClassOrInterfaceType)?.let(::qualified) == RENDERER_CONTEXT
            } ?: continue
            for (field in type.fields.filter { it.isFinal && !it.isStatic }) {
                val variable = field.variables.singleOrNull() ?: continue
                val declared = variable.type as? ClassOrInterfaceType ?: continue
                if (variable.initializer.isPresent || qualified(declared) != DISPATCHER) continue
                val id = (type.fullyQualifiedName.orElse(null) ?: continue) to variable.nameAsString
                val write = constructor.body.findAll(AssignExpr::class.java).singleOrNull {
                    it.operator == AssignExpr.Operator.ASSIGN && dispatcherField(it.target) == id
                } ?: continue
                val getter = write.value as? MethodCallExpr ?: continue
                if (getter.nameAsString != "getBlockRenderDispatcher" || getter.arguments.isNotEmpty() ||
                    getter.scope.orElse(null)?.toString() != context.nameAsString || declaringType(getter) != RENDERER_CONTEXT) continue
                origins[id] = ContextField(declared, getter)
            }
        }
        val selected = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ClassOrInterfaceType, Boolean>())
        val getters = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MethodCallExpr, Boolean>())
        for (method in methods) {
            val parameter = method.getParameter(0)
            val refs = method.findAll(NameExpr::class.java).filter { it.nameAsString == parameter.nameAsString }
            if (refs.isEmpty() || refs.any { ref ->
                    val renderer = ref.parentNode.orElse(null) as? MethodCallExpr
                    val draw = renderer?.parentNode?.orElse(null) as? MethodCallExpr
                    renderer == null || renderer.scope.orElse(null) !== ref || renderer.nameAsString != "getModelRenderer" ||
                        renderer.arguments.isNotEmpty() || draw == null || draw.scope.orElse(null) !== renderer ||
                        draw.nameAsString != "renderModel" || draw.arguments.size != 11 || declaringType(draw) != MODEL_RENDERER
                }) continue
            val signature = runCatching { method.resolve().qualifiedSignature }.getOrNull() ?: continue
            val calls = units.flatMap { u -> u.findAll(MethodCallExpr::class.java).filter {
                it.nameAsString == method.nameAsString && it.arguments.size == 1 &&
                    runCatching { it.resolve().qualifiedSignature }.getOrNull() == signature
            } }
            if (calls.isEmpty()) continue
            val sources = calls.map { dispatcherField(it.getArgument(0))?.let(origins::get) }
            if (sources.any { it == null }) continue
            forwardedDispatchers.addAll(refs)
            forwardedOwners += method.resolve().declaringType().qualifiedName
            selected += parameter.type.asClassOrInterfaceType()
            for (source in sources.filterNotNull()) {
                selected += source.type
                getters += source.getter
            }
        }
        for (getter in getters) actions.getOrPut(getter.findCompilationUnit().get()) { mutableListOf() } += {
            getter.setName("blockModelResolver")
        }
        for (declared in selected) {
            val unit = declared.findCompilationUnit().get()
            actions.getOrPut(unit) { mutableListOf() } += {
                declared.replace(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.renderer.block.BlockModelResolver"))
                if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "BlockRenderDispatcher" }) {
                    unit.imports.removeIf { it.nameAsString == DISPATCHER }
                }
            }
        }
    }

    /** A helper may store its buffer and the layer it was acquired with, then iterate
     * a different set of model layers. Keep the capture and the quad filter separate. */
    private fun storedLayer(buffer: Expression): Expression? {
        val id = dispatcherField(buffer) ?: return null
        val type = buffer.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        if (type.fullyQualifiedName.orElse(null) != id.first || !vertexConsumer(buffer)) return null
        fun privateField(name: String) = type.fields.singleOrNull { it.isPrivate && !it.isStatic &&
            it.variables.singleOrNull()?.nameAsString == name && !it.variables.single().initializer.isPresent }
        if (privateField(id.second) == null) return null
        val writes = type.findAll(AssignExpr::class.java)
        val write = writes.singleOrNull { dispatcherField(it.target) == id } ?: return null
        val get = write.value as? MethodCallExpr ?: return null
        if (get.nameAsString != "getBuffer" || get.arguments.size != 1 || !bufferSource(get.scope.orElse(null))) return null
        val layer = get.getArgument(0) as? NameExpr ?: return null
        val setter = write.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        if (setter.parameters.none { it.nameAsString == layer.nameAsString &&
                (it.type as? ClassOrInterfaceType)?.let(::qualified) == "net.minecraft.client.renderer.RenderType" }) return null
        val body = setter.body.orElse(null)?.statements ?: return null
        val index = body.indexOfFirst { it === write.parentNode.orElse(null) }
        val assign = (body.getOrNull(index - 1) as? ExpressionStmt)?.expression as? AssignExpr ?: return null
        val field = assign.target as? FieldAccessExpr ?: return null
        if (field.scope !is ThisExpr || assign.value.toString() != layer.nameAsString || privateField(field.nameAsString) == null ||
            writes.count { dispatcherField(it.target) == (id.first to field.nameAsString) } != 1) return null
        return field.clone()
    }

    init {
        bindForwardedDispatchers()
        for (unit in units) {
            try {
                renderShapes.plan(unit).takeIf { it.isNotEmpty() }?.let { actions.getOrPut(unit) { mutableListOf() } += it }
                bind(unit)
            } catch (failure: IllegalArgumentException) {
                failures[unit] = failure.message ?: failure.toString()
            }
        }
        // LegacyBlockModel resolves parents through the geometry runtime of a mod registering its loaders.
        if (modId == null || loaders.isEmpty()) for (unit in parentModelUnits) failures.putIfAbsent(unit,
            "1.21.1 BlockModel resolving its parents in custom geometry needs the geometry loader registration of a mod (LegacyGeometries), which this project has none of")
        registryUnit?.takeIf { modId == null }?.let { unit ->
            failures.putIfAbsent(unit, "A library installs or reads 1.21.1 baked models through the model registry; " +
                "the 26.1.2 bridges belong to the consuming mod's port and need a linked contract")
        }
        // A project with legacy composite models (per-child render types or order) needs LegacyGeometries and LegacyCompositeModel even when it registers no custom Java geometry loader.
        if (modId != null) try {
            val resources = resourceRoots()
            if (detectLegacyComposites(resources)) {
                legacyComposites = true
                used = true
                registry = true
                geometry = true
            }
        } catch (failure: IllegalArgumentException) {
            val targetUnit = registryUnit ?: units.firstOrNull()
            if (targetUnit != null) failures.putIfAbsent(targetUnit, failure.message ?: failure.toString())
            else throw failure
        }
        // 1.21.1 render type hints of the models reaching the registered geometry or legacy composite, resolved through their parents.
        val spec = geometrySpec
        if (spec != null) try {
            val resources = resourceRoots()
            val geometryResources = Neo2612LegacyGeometryResources()
            for (id in Neo2612LegacyGeometryResources.models(resources)) {
                val loader = Neo2612LegacyGeometryResources.loader(resources, id) ?: continue
                val reaches = loader in loaders || loader == spec.compositeLoader ||
                    (loader == "neoforge:composite" && runCatching { geometryResources.reaches(resources, spec, id) }.getOrDefault(false))
                if (reaches) hints[id] = Neo2612LegacyGeometryResources.hint(resources, id).orEmpty()
            }
        } catch (failure: IllegalArgumentException) {
            val targetUnit = registryUnit ?: units.firstOrNull()
            if (targetUnit != null) failures.putIfAbsent(targetUnit, failure.message ?: failure.toString())
            else throw failure
        }
        // The breaking overlay mixin hands the real level to installed bridges, which only a registry user installs.
        if (used && modId != null && registry && failures.isEmpty()) {
            val template = template("LegacyBakedModelBreakingMixin").replace("@MODEL_PACKAGE@", pkg)
            mixins.register(project, Neo2612GeneratedMixins.Mixin("LegacyBakedModelBreakingMixin", template, "net.minecraft.client.renderer.LevelRenderer",
                LEVEL_RENDERER_SOURCE, LEVEL_RENDERER_SHA256, Neo2612GeneratedMixins.Side.CLIENT, family = "legacy baked models"))
        }
        if (spec != null && failures.isEmpty()) {
            val variantMixin = template("LegacyGeometryVariantRootMixin").replace("@MODEL_PACKAGE@", pkg)
            mixins.register(project, Neo2612GeneratedMixins.Mixin("LegacyGeometryVariantRootMixin", variantMixin,
                "net.minecraft.client.renderer.block.dispatch.BlockStateModel${'$'}SimpleCachedUnbakedRoot",
                BLOCK_STATE_MODEL_SOURCE, BLOCK_STATE_MODEL_SHA256, Neo2612GeneratedMixins.Side.CLIENT, family = "legacy baked models"))
            val itemMixin = template("LegacyGeometryCuboidItemMixin").replace("@MODEL_PACKAGE@", pkg)
            mixins.register(project, Neo2612GeneratedMixins.Mixin("LegacyGeometryCuboidItemMixin", itemMixin,
                "net.minecraft.client.renderer.item.CuboidItemModelWrapper${'$'}Unbaked",
                CUBOID_ITEM_MODEL_SOURCE, CUBOID_ITEM_MODEL_SHA256, Neo2612GeneratedMixins.Side.CLIENT, family = "legacy baked models"))
        }
    }

    private fun detectLegacyComposites(resources: List<Path>): Boolean {
        val mod = modId ?: return false
        val builtins = Neo2612BuiltinModelLoaders()
        val legacyLoader = "$mod:${Neo2612LegacyGeometryResources.LEGACY_COMPOSITE}"
        for (id in Neo2612LegacyGeometryResources.models(resources)) {
            val content = Neo2612LegacyGeometryResources.model(resources, id) ?: continue
            val raw = (content["loader"] as? JsonPrimitive)?.contentOrNull ?: continue
            val loader = Neo2612LegacyGeometryResources.modelId(raw)
            if (loader == legacyLoader) return true
            if (loader == Neo2612BuiltinModelLoaders.COMPOSITE && builtins.compositeDifference(resources, id, content) != null) return true
        }
        return false
    }

    private fun template(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
        .bufferedReader().use { it.readText() }

    private fun qualified(type: ClassOrInterfaceType): String? = runCatching {
        type.resolve().let { if (it.isReferenceType) it.asReferenceType().qualifiedName else null }
    }.getOrNull()

    private fun ancestry(declaration: ResolvedReferenceTypeDeclaration): List<ResolvedReferenceTypeDeclaration> =
        runCatching { declaration.getAllAncestors().mapNotNull { it.typeDeclaration.orElse(null) } }.getOrDefault(emptyList()) + declaration

    private fun declaringType(call: MethodCallExpr): String? = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()

    /** A custom partial-item renderer carrying a foil buffer sheet across face and pass draws. */
    private fun bindPartialItemTarget(unit: CompilationUnit, actions: MutableList<() -> Unit>): Set<MethodCallExpr> {
        val type = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptySet()
        val render = type.getMethodsByName("render").singleOrNull { it.parameters.size == 3 } ?: return emptySet()
        val foil = render.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "getFoilBufferDirect" } ?: return emptySet()
        val buffer = foil.parentNode.orElse(null) as? com.github.javaparser.ast.body.VariableDeclarator ?: return emptySet()
        val direct = render.findAll(com.github.javaparser.ast.stmt.IfStmt::class.java)
            .singleOrNull { it.condition.toString() == "!model.isCustomRenderer()" } ?: return emptySet()
        val draw = type.getMethodsByName("renderBakedItemModel").singleOrNull() ?: return emptySet()
        val drawBuffer = draw.getParameter(3)
        val quads = draw.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "renderQuadList" }
        val dispatch = render.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "renderBakedItemModel" } ?: return emptySet()
        val custom = direct.elseStmt.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt ?: return emptySet()
        val customCall = custom.expression as? MethodCallExpr ?: return emptySet()
        if (declaringType(foil) != ITEM_RENDERER || foil.arguments.size != 4 || foil.getArgument(2).toString() != "true" ||
            buffer.type.resolve().describe() != VERTEX_CONSUMER || local(dispatch.getArgument(3) as? com.github.javaparser.ast.expr.NameExpr ?: return emptySet()) !== buffer ||
            !draw.isPrivate || drawBuffer.type.resolve().describe() != VERTEX_CONSUMER ||
            quads.size != 2 || !quads.all { call -> call.arguments.size == 6 && declaringType(call) == ITEM_RENDERER &&
                call.getArgument(1).asNameExpr().resolve().toAst().orElse(null) === drawBuffer } ||
            customCall.nameAsString != "renderByItem" || declaringType(customCall) != ITEM_STACK_RENDERER) {
            return emptySet()
        }
        val target = "$pkg.LegacyBlockRenderer"
        val arguments = listOf(foil.getArgument(0), foil.getArgument(1), foil.getArgument(3)).joinToString(", ")
        actions += {
            buffer.setType("$target.Target")
            buffer.setInitializer(StaticJavaParser.parseExpression("$target.foiledTarget($arguments)"))
            drawBuffer.setType("$target.Target")
            direct.thenStmt.asBlockStmt().addStatement(StaticJavaParser.parseStatement("${buffer.nameAsString}.finish();"))
            check(custom.replace(StaticJavaParser.parseStatement("$target.customRenderer(stack, transformType, ms, buffer, light, overlay);")))
            unit.imports.filter { it.nameAsString in setOf(VERTEX_CONSUMER, "net.neoforged.neoforge.client.extensions.common.IClientItemExtensions") }
                .forEach { it.remove() }
        }
        return quads.toSet()
    }

    /** A helper returning an 8-argument SimpleBakedModel with empty block/item layers becomes LegacySimpleBakedModel. */
    private fun bindSimpleModelHelper(unit: CompilationUnit, actions: MutableList<() -> Unit>): ClassOrInterfaceType? {
        val creation = unit.findAll(ObjectCreationExpr::class.java).singleOrNull {
            it.type.nameAsString == "SimpleBakedModel" && it.anonymousClassBody.isEmpty && it.scope.isEmpty &&
                it.parentNode.orElse(null) is com.github.javaparser.ast.stmt.ReturnStmt && it.arguments.size == 8
        } ?: return null
        val returned = creation.parentNode.orElseThrow() as com.github.javaparser.ast.stmt.ReturnStmt
        val constructor = runCatching { creation.resolve() }.getOrNull() ?: return null
        if (constructor.declaringType().qualifiedName != SIMPLE_BAKED_MODEL) return null
        val parameters = (0 until constructor.numberOfParams).map { constructor.getParam(it).type.erasure().describe() }
        if (parameters != listOf("java.util.List", "java.util.Map", "boolean", "boolean", "boolean",
                "net.minecraft.client.renderer.texture.TextureAtlasSprite", ITEM_TRANSFORMS, "net.minecraft.client.renderer.block.model.ItemOverrides")) {
            return null
        }
        simpleModel = true
        used = true
        actions += {
            val arguments = creation.arguments.joinToString(", ")
            check(returned.replace(StaticJavaParser.parseStatement("return new $pkg.LegacySimpleBakedModel($arguments);")))
            unit.imports.filter { it.nameAsString == SIMPLE_BAKED_MODEL }.forEach { it.remove() }
        }
        return creation.type
    }

    private fun bind(unit: CompilationUnit) {
        val viewActions = legacyBlockConsumers.planView(unit, pkg) + legacyBlockConsumers.planLighting(unit, types, pkg)
        if (viewActions.isNotEmpty()) actions.getOrPut(unit) { mutableListOf() }.addAll(viewActions)
        val partialActions = legacyBlockConsumers.planPartials(unit, types, pkg)
        if (partialActions.isNotEmpty()) {
            used = true
            actions.getOrPut(unit) { mutableListOf() }.addAll(partialActions)
        }
        val masked = com.modporter.platforms.SourceMask.mask(unit.toString())
        val names = (MODEL_TYPES + PENDING_TYPES.keys + BAKER_TYPES.keys + GEOMETRY_TYPES + QUAD_TYPES +
                listOf(MODIFY, BAKING_COMPLETED, DISPATCHER, SHAPER, GEOMETRY_EVENT, ITEM_TRANSFORM, ITEM_TRANSFORMS)).map { it.substringAfterLast('.') } +
            listOf("ModelData", "ModelProperty", "getModels", "getBlockModel", "renderSingleBlock", "tesselateBlock", "renderModel", "getModel", "getMissingModel", "getItemModel", "renderBatched",
                "renderBreakingTexture", "BLOCK_ATLAS", "identity", "renderQuadList", "translucentCullBlockSheet", "RegisterAdditional", "getParticleIcon", "getBlockRenderer",
                "getItemRenderer", "renderModelLists", "getTransform", "enableCaching", "clearCache", "getModelRenderer", "solidBlockSheet",
                "SimpleBakedModel", "PartialItemModelRenderer", "getFoilBufferDirect", "ModelBakery", "MODEL_LISTER", "MISSING_MODEL_VARIANT")
        val directBufferDraw = "getBuffer" in masked && "RenderType" in masked
        val hasChunkLayers = "chunkBufferLayers" in masked
        val hasBlockEntityRenderType = "getRenderType" in masked && "cutoutMipped" in masked
        if (!directBufferDraw && !hasChunkLayers && !hasBlockEntityRenderType && names.none { Regex("\\b${Regex.escape(it)}\\b").containsMatchIn(masked) }) return
        val unitActions = actions.getOrPut(unit) { mutableListOf() }
        bindContextDispatchers(unit, unitActions)
        val partialItemQuads = bindPartialItemTarget(unit, unitActions)
        val simpleModelType = bindSimpleModelHelper(unit, unitActions)
        // The legacy ModelBaker keeps the 1.21.1 simple name: a single-type import names it and no type node changes;
        // a unit naming it through its package's wildcard import names the legacy type qualified.
        val bakerTypes = unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == "ModelBaker" && qualified(it) == MODEL_BAKER }
        if (bakerTypes.isNotEmpty()) {
            val imported = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == MODEL_BAKER }
            used = true
            if (imported != null && bakerTypes.none { it.scope.isPresent }) unitActions += { imported.setName("$pkg.ModelBaker") }
            else for (type in bakerTypes) { reprint(unit, type); unitActions += { type.replace(StaticJavaParser.parseClassOrInterfaceType("$pkg.ModelBaker")) } }
        }
        // Constants 26.1.2 keeps under another name with the same value or in a helper type.
        for (access in unit.findAll(com.github.javaparser.ast.expr.FieldAccessExpr::class.java)) {
            if (access.nameAsString == "BLOCK_ATLAS") {
                val field = runCatching { access.resolve() }.getOrNull()?.takeIf { it.isField } ?: continue
                // 1.21.1 InventoryMenu.BLOCK_ATLAS is TextureAtlas.LOCATION_BLOCKS (TextureAtlas :27); 26.1.2 keeps only the latter, same id.
                if (field.asField().declaringType().qualifiedName != "net.minecraft.world.inventory.InventoryMenu") continue
                unitActions += { access.replace(StaticJavaParser.parseExpression("net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS")) }
            } else if (access.nameAsString == "MODEL_LISTER" && isModelBakeryScope(access, unit)) {
                unitActions += { access.replace(StaticJavaParser.parseExpression("net.minecraft.resources.FileToIdConverter.json(\"models\")")) }
            } else if (access.nameAsString == "MISSING_MODEL_VARIANT" && isModelBakeryScope(access, unit)) {
                used = true; registry = true; registryUnit = registryUnit ?: unit
                unitActions += { access.replace(StaticJavaParser.parseExpression("$pkg.LegacyModelResourceLocation.MISSING_MODEL_VARIANT")) }
            }
        }
        // 1.21.1 ItemTransform kept its values in public final Vector3f fields; 26.1.2 ItemTransform is a record of the same
        // values (the same JSON deserializer: 1.21.1 ItemTransform.Deserializer :78-90, 26.1.2 :63-72) as read-only Vector3fc
        // components. A field read through x(), y() or z() becomes the component accessor; any other use fails closed.
        for (access in unit.findAll(com.github.javaparser.ast.expr.FieldAccessExpr::class.java)) {
            if (access.nameAsString !in ITEM_TRANSFORM_FIELDS) continue
            val field = runCatching { access.resolve() }.getOrNull()?.takeIf { it.isField } ?: continue
            if (field.asField().declaringType().qualifiedName != ITEM_TRANSFORM) continue
            val read = access.parentNode.orElse(null) as? MethodCallExpr
            require(read != null && read.scope.orElse(null) === access && read.nameAsString in setOf("x", "y", "z") && read.arguments.isEmpty()) {
                "1.21.1 ItemTransform#${access.nameAsString} is a mutable Vector3f field; 26.1.2 keeps the value as a read-only Vector3fc record " +
                    "component, so only its x(), y() and z() reads have a transport: ${read ?: access}"
            }
            used = true
            unitActions += {
                val scope = access.scope
                val accessor = MethodCallExpr(null, access.nameAsString)
                access.replace(accessor)
                accessor.setScope(scope)
            }
        }
        // A model unit names the 1.21.1 model types of ModelBaker signatures as the legacy ModelBaker's nested types.
        var modelUnit = false
        // The API type deltas re-qualify the moved model data types; a wildcard import of their 1.21.1 package names the 26.1.2 one.
        for (imported in unit.imports.filter { it.isAsterisk && !it.isStatic && it.nameAsString == DATA_PACKAGE }) {
            used = true
            unitActions += { imported.setName("net.neoforged.neoforge.model.data") }
        }
        val parents = parentModels(unit)
        if (parents.types.isNotEmpty()) {
            used = true; geometry = true
            parentModelUnits += unit
            for (type in parents.types) { reprint(unit, type); unitActions += { type.replace(StaticJavaParser.parseClassOrInterfaceType("$pkg.LegacyBlockModel")) } }
            unitActions += {
                if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "BlockModel" && !it.scope.isPresent } &&
                    unit.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).none { it.nameAsString == "BlockModel" }) {
                    unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == BLOCK_MODEL }.toList().forEach { it.remove() }
                }
            }
        }
        for (type in unit.findAll(ClassOrInterfaceType::class.java)) {
            val name = if (type.nameAsString in names) qualified(type) ?: continue else continue
            if (name == BLOCK_MODEL && parents.types.any { it === type }) continue
            if (type === simpleModelType) continue
            PENDING_TYPES[name]?.let { role ->
                throw IllegalArgumentException("${type.nameAsString} is $role of the 1.21.1 baked model pipeline, which 26.1.2 replaced; " +
                    "it has no legacy baked model transport in this port yet")
            }
            if (name in MODEL_TYPES) { used = true; modelUnit = true }
            if (name in GEOMETRY_TYPES) { used = true; geometry = true; modelUnit = true }
            if (name in QUAD_TYPES) { used = true; quads = true; modelUnit = true }
            if (name == ITEM_TRANSFORM) used = true
            if (name == GEOMETRY_EVENT) {
                // 1.21.1 RegisterGeometryLoaders fired once while the client mod loader set up model loading, as 26.1.2
                // RegisterLoaders does; its registrations become LegacyGeometries.register calls on that event.
                used = true; geometry = true
                val imported = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == GEOMETRY_EVENT }
                if (!type.scope.isPresent) {
                    require(imported != null) { "1.21.1 RegisterGeometryLoaders is named without its single-type import" }
                    unitActions += { imported.setName("net.neoforged.neoforge.client.event.ModelEvent.RegisterLoaders") }
                }
                reprint(unit, type)
                unitActions += { type.replace(StaticJavaParser.parseClassOrInterfaceType(type.scope.map { "$it.RegisterLoaders" }.orElse("RegisterLoaders"))) }
            }
            if (name == REGISTER_ADDITIONAL) {
                // 1.21.1 RegisterAdditional fired while the model manager gathered the models to load, as 26.1.2
                // RegisterStandalone does; its registrations become LegacyBakedModels.registerStandalone calls.
                used = true; registry = true; registryUnit = registryUnit ?: unit
                val imported = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == REGISTER_ADDITIONAL }
                if (!type.scope.isPresent) {
                    require(imported != null) { "1.21.1 RegisterAdditional is named without its single-type import" }
                    unitActions += { imported.setName("net.neoforged.neoforge.client.event.ModelEvent.RegisterStandalone") }
                }
                reprint(unit, type)
                unitActions += { type.replace(StaticJavaParser.parseClassOrInterfaceType(type.scope.map { "$it.RegisterStandalone" }.orElse("RegisterStandalone"))) }
            }
        }
        // A local BlockRenderDispatcher holding Minecraft's renderer is read through the legacy model consumers; its
        // declaration goes once every use is rewritten (26.1.2 has no BlockRenderDispatcher).
        val dispatchers = heldDispatchers(unit)
        for ((declarator, statement) in dispatchers) {
            used = true; registry = true; registryUnit = registryUnit ?: unit
            held += declarator
            unitActions += { statement.remove() }
        }
        if (dispatchers.isNotEmpty()) unitActions += {
            // 26.1.2 has no BlockRenderDispatcher: an import nothing else names goes.
            if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "BlockRenderDispatcher" && !it.scope.isPresent }) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == DISPATCHER }.toList().forEach { it.remove() }
            }
        }
        // A local ModelBlockRenderer holding Minecraft's model renderer is read only by the legacy block model consumers; its
        // declaration goes once every use is rewritten (26.1.2 Minecraft holds no ModelBlockRenderer).
        for (declarator in unit.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)) {
            val statement = modelRendererHolder(unit, declarator) ?: continue
            used = true; registry = true; registryUnit = registryUnit ?: unit
            heldModelRenderers += declarator
            unitActions += { statement.remove() }
        }
        // Likewise a local ItemRenderer holding Minecraft's item renderer (26.1.2 has no ItemRenderer).
        val itemHolders = heldItemRenderers(unit)
        for ((declarator, statement) in itemHolders) {
            used = true; registry = true; registryUnit = registryUnit ?: unit
            heldItems += declarator
            unitActions += { statement.remove() }
        }
        if (itemHolders.isNotEmpty()) unitActions += {
            if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "ItemRenderer" && !it.scope.isPresent }) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == ITEM_RENDERER }.toList().forEach { it.remove() }
            }
        }
        val bakers = mutableListOf<Node>()
        // A legacy model class may override only the methods LegacyBakedModel declares.
        for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val resolved = runCatching { declaration.resolve() }.getOrNull() ?: continue
            val ancestry = ancestry(resolved)
            val names = ancestry.map { it.qualifiedName }.toSet()
            if (BAKED_MODEL in names) {
                used = true
                checkModel(declaration.nameAsString, ancestry, declaration.methods)
                retypeGetters(declaration.methods, unitActions, declaration)
            }
            if (UNBAKED_GEOMETRY in names) checkGeometry(declaration.nameAsString, declaration.methods, parents)
            if (MODEL_BAKER in names) bakers += declaration
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val body = creation.anonymousClassBody.orElse(null) ?: continue
            val resolved = runCatching { creation.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: continue
            val ancestry = ancestry(resolved)
            val names = ancestry.map { it.qualifiedName }.toSet()
            val methods = body.filterIsInstance<MethodDeclaration>()
            if (BAKED_MODEL in names) {
                used = true
                checkModel(creation.type.nameAsString, ancestry, methods)
                retypeGetters(methods, unitActions)
            }
            if (UNBAKED_GEOMETRY in names) checkGeometry(creation.type.nameAsString, methods, parents)
            if (MODEL_BAKER in names) bakers += creation
        }
        // 1.21.1 NeoForge ItemTransforms(8 transforms[, modded transforms]): 26.1.2 added the ON_SHELF display context
        // (fixedFromBottom) between FIXED and the modded transforms. A 1.21.1 transforms value has no ON_SHELF transform,
        // which 26.1.2 reads as NO_TRANSFORM, as for a 1.21.1 JSON model without an on_shelf display entry.
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.type.nameAsString != "ItemTransforms" || creation.anonymousClassBody.isPresent || qualified(creation.type) != ITEM_TRANSFORMS) continue
            require(creation.arguments.size == 8 || creation.arguments.size == 9) {
                "1.21.1 ItemTransforms copy constructor has no 26.1.2 counterpart (26.1.2 ItemTransforms is a record): $creation"
            }
            used = true
            itemTransformSites += unit to creation.toString()
            unitActions += { creation.arguments.add(8, StaticJavaParser.parseExpression("net.minecraft.client.resources.model.cuboid.ItemTransform.NO_TRANSFORM")) }
            reprints.getOrPut(unit) { mutableListOf() }.let { list -> if (list.none { it === creation }) list += creation }
        }
        // 1.21.1 ItemTransform#apply(leftHand, pose) applied the transform without the trailing translate(-0.5) that the
        // 26.1.2 record's apply adds (LegacyItemTransforms.apply); its equals and hashCode ignored rightRotation, which the
        // 26.1.2 record compares.
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in setOf("apply", "equals", "hashCode", "toString") || declaringType(call) != ITEM_TRANSFORM) continue
            require(call.nameAsString == "apply" && call.arguments.size == 2 && call.scope.isPresent) {
                "1.21.1 ItemTransform#${call.nameAsString} differs from the 26.1.2 ItemTransform record's (1.21.1 compared and printed the rotation, " +
                    "translation and scale only): $call"
            }
            used = true
            unitActions += {
                val scope = call.scope.orElseThrow()
                val (leftHand, pose) = call.getArgument(0) to call.getArgument(1)
                call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyItemTransforms"))
                call.arguments.clear()
                call.addArgument(scope)
                call.addArgument(leftHand)
                call.addArgument(pose)
            }
        }
        retypeBakers(unit, if (modelUnit) listOf(unit) else bakers, unitActions)
        checkMembers(unit)
        // `Interface.super.method(...)` names its direct superinterface, which the type deltas rename in the supertype list.
        for (expression in unit.findAll(com.github.javaparser.ast.expr.SuperExpr::class.java)) {
            val name = expression.typeName.orElse(null)?.asString() ?: continue
            val owner = generateSequence(expression.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                .firstOrNull { it is com.github.javaparser.ast.body.TypeDeclaration<*> || it is ObjectCreationExpr && it.anonymousClassBody.isPresent }
            val supertypes = when (owner) {
                is ClassOrInterfaceDeclaration -> owner.extendedTypes + owner.implementedTypes
                is com.github.javaparser.ast.body.RecordDeclaration -> owner.implementedTypes.toList()
                is com.github.javaparser.ast.body.EnumDeclaration -> owner.implementedTypes.toList()
                is ObjectCreationExpr -> listOf(owner.type)
                else -> emptyList()
            }
            val source = supertypes.firstOrNull { it.nameWithScope == name || it.nameAsString == name }?.let(::qualified) ?: continue
            val target = SUPER_TYPES[source] ?: continue
            unitActions += { expression.setTypeName(StaticJavaParser.parseName("$pkg.$target")) }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            when (call.nameAsString) {
                "register" -> if (call.arguments.size == 2 && declaringType(call) == GEOMETRY_EVENT) {
                    val literalId = identifier(call.getArgument(0))
                    if (literalId != null) {
                        loaders += literalId
                    } else {
                        val forwardedIds = forwardingGeometryLoaderIds(call)
                            ?: throw IllegalArgumentException(
                                "The id of 1.21.1 geometry loader registration $call is not a compile-time identifier; the definitions reaching its models cannot be found"
                            )
                        loaders += forwardedIds
                        forwardedLoaderReg = true
                        geometry = true
                    }
                    used = true; registry = true; registryUnit = registryUnit ?: unit
                    val (event, id, loader) = Triple(call.scope.orElseThrow(), call.getArgument(0), call.getArgument(1))
                    unitActions += { call.replace(StaticJavaParser.parseExpression("$pkg.LegacyGeometries.register($event, $id, $loader)")) }
                } else if (call.arguments.size == 1 && declaringType(call) == REGISTER_ADDITIONAL) {
                    used = true; registry = true; registryUnit = registryUnit ?: unit
                    unitActions += {
                        val event = call.scope.orElseThrow()
                        call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBakedModels"))
                        call.setName("registerStandalone")
                        call.arguments.addFirst(event)
                    }
                }
                "chunkBufferLayers" -> if ((modelUnit || (!Neo2612LibraryClientContracts.isLibrary(project) && hasChunkLayers)) &&
                    call.arguments.isEmpty() && declaringType(call) == LEGACY_RENDER_TYPE) {
                    used = true
                    unitActions += { call.replace(StaticJavaParser.parseExpression("$pkg.LegacyRenderTypes.chunkBufferLayers()")) }
                }
                // Model bridges keep legacy layer identities; buffer-source direct draws also use them when custom block layers exist.
                "solid", "cutoutMipped", "cutout", "translucent", "tripwire" -> {
                    val bufferCall = call.parentNode.orElse(null) as? MethodCallExpr
                    if (call.arguments.isNotEmpty() || bufferCall?.nameAsString == "setRenderLayer") continue
                    val directDraw = !modelUnit && directBufferDraw &&
                        bufferCall != null && bufferCall.nameAsString == "getBuffer" && bufferCall.arguments.singleOrNull() === call &&
                        (call.nameAsString in setOf("solid", "cutoutMipped", "translucent") ||
                            (call.nameAsString == "cutout" && cutoutPipeline != null)) &&
                        declaringType(bufferCall) in setOf(
                            "net.minecraft.client.renderer.MultiBufferSource", "net.minecraft.client.renderer.MultiBufferSource.BufferSource"
                        )
                    val blockEntityLayer = hasBlockEntityRenderType && call.nameAsString == "cutoutMipped" &&
                        (call.parentNode.orElse(null) as? ReturnStmt)?.findAncestor(MethodDeclaration::class.java)
                            ?.orElse(null)?.let { method ->
                                method.nameAsString == "getRenderType" && method.parameters.size == 2 &&
                                    runCatching {
                                        method.getParameter(0).type.resolve().asReferenceType().allAncestors.any {
                                            it.qualifiedName == "net.minecraft.world.level.block.entity.BlockEntity"
                                        } && method.getParameter(1).type.resolve().describe() == "net.minecraft.world.level.block.state.BlockState"
                                    }.getOrDefault(false)
                            } == true
                    val explicitBlockLayer = bufferCall?.nameAsString == "renderSingleBlock" &&
                        bufferCall.arguments.size == 7 && bufferCall.getArgument(6) === call && consumerOwner(bufferCall) == DISPATCHER
                    val helperLayer = forwardedOwners.isNotEmpty() && bufferCall != null && bufferCall.arguments.size == 2 &&
                        bufferCall.getArgument(1) === call && bufferSource(bufferCall.getArgument(0)) && declaringType(bufferCall) in forwardedOwners
                    if ((modelUnit || directDraw || blockEntityLayer || explicitBlockLayer || helperLayer) && declaringType(call) == LEGACY_RENDER_TYPE) {
                        used = true
                        unitActions += { call.replace(StaticJavaParser.parseExpression("$pkg.LegacyRenderTypes.${call.nameAsString}()")) }
                    }
                }
                // 1.21.1 Transformation.identity() returned its IDENTITY constant (Transformation :25-35), which 26.1.2 made public.
                "identity" -> if (call.arguments.isEmpty() && declaringType(call) == "com.mojang.math.Transformation") {
                    val owner = call.scope.orElse(null)?.toString() ?: "com.mojang.math.Transformation"
                    unitActions += { call.replace(StaticJavaParser.parseExpression("$owner.IDENTITY")) }
                }
                "getModels" -> if (call.arguments.isEmpty() && declaringType(call) in setOf(MODIFY, BAKING_COMPLETED)) {
                    used = true; registry = true; registryUnit = registryUnit ?: unit
                    val event = call.scope.orElseThrow()
                    unitActions += { call.replace(StaticJavaParser.parseExpression("$pkg.LegacyBakedModels.models(${event})")) }
                }
                "getBlockModel" -> {
                    val owner = consumerOwner(call)
                    if (owner == DISPATCHER || owner == SHAPER) {
                        require(call.arguments.size == 1 && dispatcherScope(call.scope.orElse(null))) {
                            "1.21.1 $owner#getBlockModel on a held renderer needs the block model consumer transport: $call"
                        }
                        used = true; registry = true; registryUnit = registryUnit ?: unit
                        viewSites += unit to call.toString()
                        unitActions += { call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBakedModels")); call.setName("block") }
                    }
                }
                // 1.21.1 BlockModelShaper#getParticleIcon(state): getBlockModel(state).getParticleIcon(ModelData.EMPTY) (:26-27).
                "getParticleIcon" -> if (call.arguments.size == 1 && consumerOwner(call) == SHAPER) {
                    require(dispatcherScope(call.scope.orElse(null))) { "1.21.1 $SHAPER#getParticleIcon on a held model shaper needs the block model consumer transport: $call" }
                    used = true; registry = true; registryUnit = registryUnit ?: unit
                    viewSites += unit to call.toString()
                    unitActions += { call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBakedModels")); call.setName("particleIcon") }
                }
                "renderSingleBlock" -> if (consumerOwner(call) == DISPATCHER) {
                    require(call.arguments.size == 5 || call.arguments.size == 7) { "1.21.1 $DISPATCHER#renderSingleBlock overload has no legacy transport: $call" }
                    require(dispatcherScope(call.scope.orElse(null))) { "1.21.1 $DISPATCHER#renderSingleBlock on a held renderer needs the block model consumer transport: $call" }
                    used = true; registry = true; registryUnit = registryUnit ?: unit
                    consumerSites += unit to call.toString()
                    unitActions += { call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBlockRenderer")) }
                }
                "renderBreakingTexture" -> if (consumerOwner(call) == DISPATCHER) {
                    require(call.arguments.size == 5 || call.arguments.size == 6) { "1.21.1 $DISPATCHER#renderBreakingTexture overload has no legacy transport: $call" }
                    require(dispatcherScope(call.scope.orElse(null))) { "1.21.1 $DISPATCHER#renderBreakingTexture on a held renderer needs the block model consumer transport: $call" }
                    used = true; registry = true; registryUnit = registryUnit ?: unit
                    consumerSites += unit to call.toString()
                    unitActions += { call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBlockRenderer")) }
                }
                "tesselateBlock", "renderModel", "renderQuadList", "renderModelLists" -> {
                    val owner = consumerOwner(call)
                    val overloads = BUFFER_CONSUMERS["$owner#${call.nameAsString}"]
                    if (overloads != null) {
                        val index = requireNotNull(overloads[call.arguments.size]) { "1.21.1 $owner#${call.nameAsString} overload has no legacy transport: $call" }
                        val scope = call.scope.orElse(null)
                        val minecraft = if (owner == ITEM_RENDERER) itemRendererChain(scope)
                            else scope is MethodCallExpr && scope.nameAsString == "getModelRenderer" && scope.arguments.isEmpty() && dispatcherScope(scope.scope.orElse(null)) ||
                                heldModelRenderer(scope)
                        require(minecraft) { "1.21.1 $owner#${call.nameAsString} on a renderer other than Minecraft's has no legacy model consumer transport: $call" }
                        val buffer = call.getArgument(index) as? MethodCallExpr
                        val fromSource = buffer != null && buffer.nameAsString == "getBuffer" && buffer.arguments.size == 1 && bufferSource(buffer.scope.orElse(null))
                        val modelDraw = owner == MODEL_RENDERER && call.nameAsString == "renderModel" && call.arguments.size == 11
                        val stored = if (modelDraw && !fromSource) storedLayer(call.getArgument(index)) else null
                        val heldModelBuffer = modelDraw && (stored != null || sameHeldLayer(call.getArgument(index), call.getArgument(10)))
                        val fixed = if (heldModelBuffer && stored == null) fixedLayer(call.getArgument(10)) else null
                        // A VertexConsumer the caller holds receives the quads of the layer the caller names (tesselateBlock with
                        // its render type), as 1.21.1 putBulkData wrote them.
                        val heldConsumer = !fromSource && owner == MODEL_RENDERER && call.nameAsString == "tesselateBlock" && call.arguments.size == 12 &&
                            call.getArgument(11) !is com.github.javaparser.ast.expr.NullLiteralExpr && vertexConsumer(call.getArgument(index))
                        require(fromSource || heldConsumer || heldModelBuffer || call in partialItemQuads) {
                            "1.21.1 $owner#${call.nameAsString} draws into a buffer not taken from a buffer source at the call, whose render type the legacy " +
                                "block model consumers read (cutout chunk quads draw alpha-binarized sprite copies); a VertexConsumer the caller holds has a " +
                                "transport only through tesselateBlock with the caller's render type: $call"
                        }
                        if (heldConsumer) bulkDataOverrides(call.getArgument(index)).takeIf { it.isNotEmpty() }?.let { overrides ->
                            unitActions += legacyBlockConsumers.plan(unit, call, overrides, pkg) ?: throw IllegalArgumentException(
                                "1.21.1 $owner#tesselateBlock wrote each quad through VertexConsumer#putBulkData, which " +
                                "${overrides.joinToString()} override${if (overrides.size == 1) "s" else ""}; the 26.1.2 entry point that class's 26.1.2 " +
                                "version takes quads at has no contract in this port: $call")
                        }
                        used = true; registry = true; registryUnit = registryUnit ?: unit
                        if (fromSource || heldModelBuffer || call in partialItemQuads) consumerSites += unit to call.toString()
                        else heldConsumerSites += unit to call.toString()
                        unitActions += {
                            if (fromSource) {
                                val source = buffer!!.scope.orElseThrow()
                                buffer.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBlockRenderer"))
                                buffer.setName("target")
                                buffer.arguments.addFirst(source)
                            } else if (heldModelBuffer) {
                                val wrapped = MethodCallExpr(StaticJavaParser.parseExpression("$pkg.LegacyBlockRenderer"), "held")
                                    .addArgument(call.getArgument(index).clone()).addArgument(stored ?: fixed?.let {
                                        StaticJavaParser.parseExpression<Expression>("$pkg.LegacyRenderTypes.$it()")
                                    } ?: call.getArgument(10).clone())
                                call.setArgument(index, wrapped)
                            }
                            call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBlockRenderer"))
                        }
                    }
                }
                // 1.21.1 ModelManager#getModel(location) and ItemModelShaper#getItemModel(item | stack) of Minecraft's model manager.
                "getMissingModel" -> if (call.arguments.isEmpty() && consumerOwner(call) == MODEL_MANAGER) {
                    require(modelManagerChain(call.scope.orElse(null))) { "Missing-model identity needs Minecraft's model manager: $call" }
                    used = true; registry = true; registryUnit = registryUnit ?: unit
                    viewSites += unit to call.toString()
                    unitActions += { call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBakedModels")); call.setName("missing") }
                }
                "getModel" -> if (call.arguments.size == 1 && consumerOwner(call) == MODEL_MANAGER) {
                    require(modelManagerChain(call.scope.orElse(null))) { "1.21.1 $MODEL_MANAGER#getModel on a held model manager has no legacy model transport: $call" }
                    used = true; registry = true; registryUnit = registryUnit ?: unit
                    viewSites += unit to call.toString()
                    unitActions += { call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBakedModels")); call.setName("model") }
                } else if (call.arguments.size == 4 && consumerOwner(call) == ITEM_RENDERER) {
                    // 1.21.1 ItemRenderer#getModel(stack, level, entity, seed) (:213-226): the item's model resolved by its overrides.
                    // In a block entity or item stack renderer, a result read only for isGui3d() stays with the block entity
                    // renderer family's query (Neo2612BlockEntityRenderers).
                    val parent = call.parentNode.orElse(null) as? MethodCallExpr
                    val gui3d = parent != null && parent.nameAsString == "isGui3d" && parent.scope.orElse(null) === call
                    // An isGui3d() read on another receiver stays with the entity and block entity renderer families.
                    if (!gui3d || itemRendererChain(call.scope.orElse(null)) && !inLegacyRenderer(call)) {
                        require(itemRendererChain(call.scope.orElse(null))) {
                            "1.21.1 $ITEM_RENDERER#getModel on a renderer other than Minecraft's has no legacy model transport: $call"
                        }
                        used = true; registry = true; registryUnit = registryUnit ?: unit
                        viewSites += unit to call.toString()
                        // Render and light/depth reads can use the migrated native item definitions for JSON overrides.
                        val native = passThrough(unit, call)
                        if (native) nativeSites += unit to call.toString()
                        unitActions += { call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBakedModels")); call.setName(if (native) "itemModelForRender" else "itemModel") }
                    }
                }
                "getItemModel" -> if (call.arguments.size == 1 && consumerOwner(call) == ITEM_MODEL_SHAPER) {
                    val parent = call.parentNode.orElse(null) as? MethodCallExpr
                    val entityGui3d = parent != null && parent.nameAsString == "isGui3d" && parent.arguments.isEmpty() &&
                        parent.scope.orElse(null) === call && inLegacyEntityRenderer(call)
                    if (!entityGui3d) {
                        val scope = call.scope.orElse(null)
                        require(scope is MethodCallExpr && scope.nameAsString == "getItemModelShaper" && scope.arguments.isEmpty() && itemRendererChain(scope.scope.orElse(null))) {
                            "1.21.1 $ITEM_MODEL_SHAPER#getItemModel on a held model shaper has no legacy model transport: $call"
                        }
                        used = true; registry = true; registryUnit = registryUnit ?: unit
                        viewSites += unit to call.toString()
                        unitActions += { call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBakedModels")); call.setName("item") }
                    }
                }
                // A legacy model's block render types chosen by the 1.21.1 graphics mode: the vanilla leaves layer
                // (ItemBlockRenderTypes :345-352, renderCutout = useFancyGraphics() set by LevelRenderer.allChanged :727),
                // which 26.1.2 chooses with the cutoutLeaves option (ModelBlockRenderer.forceOpaque :48-50, SectionCompiler :108;
                // the option re-meshes the level as the 1.21.1 graphics mode did).
                "useFancyGraphics" -> if (call.arguments.isEmpty() && declaringType(call) == MINECRAFT) {
                    val method = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val inModel = method != null && method.nameAsString == "getRenderTypes" && method.parameters.size == 3 &&
                        method.parameters[0].type.asString().endsWith("BlockState") && enclosingModel(method)
                    if (inModel) {
                        val conditional = call.parentNode.orElse(null) as? com.github.javaparser.ast.expr.ConditionalExpr
                        fun chunk(expression: com.github.javaparser.ast.expr.Expression, name: String) =
                            expression is MethodCallExpr && expression.nameAsString == name && expression.arguments.isEmpty() && declaringType(expression) == LEGACY_RENDER_TYPE
                        require(conditional != null && conditional.condition === call && chunk(conditional.thenExpr, "cutoutMipped") && chunk(conditional.elseExpr, "solid")) {
                            "1.21.1 graphics mode chooses a legacy model's block render types other than as the vanilla leaves layer " +
                                "(useFancyGraphics() ? cutoutMipped() : solid()); 26.1.2 has no graphics mode: ${conditional ?: call}"
                        }
                        used = true
                        leavesSites += unit to conditional.toString()
                        unitActions += { call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().options.cutoutLeaves().get()")) }
                    }
                }
                // 1.21.1 ItemRenderer#render(stack, context, leftHand, pose, buffers, light, overlay, model) of Minecraft's item
                // renderer: LegacyBlockRenderer.render runs its body (camera transform, render passes, foil, item colours) on
                // the legacy model, drawing into the buffer source the caller passes.
                "render" -> if (call.arguments.size == 8 && consumerOwner(call) == ITEM_RENDERER) {
                    require(itemRendererChain(call.scope.orElse(null))) {
                        "1.21.1 $ITEM_RENDERER#render on a renderer other than Minecraft's has no legacy model consumer transport: $call"
                    }
                    used = true; registry = true; registryUnit = registryUnit ?: unit
                    itemSites += unit to call.toString()
                    unitActions += { call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBlockRenderer")) }
                }
                // 1.21.1 ModelBlockRenderer.enableCaching()/clearCache() enabled and cleared the thread-local light and shade cache
                // of the 1.21.1 block lighter (ModelBlockRenderer :450-456, Cache :1019-1094); 26.1.2 keeps that cache, with the
                // same 100 entries per map and the same enable/disable, as BlockModelLighter's (:279-285, Cache :632-720), which
                // the 26.1.2 block lighter of the legacy tesselateBlock reads on the calling thread.
                "enableCaching", "clearCache" -> if (call.arguments.isEmpty() && declaringType(call) == MODEL_RENDERER) {
                    cacheSites += unit to call.toString()
                    unitActions += { call.setScope(StaticJavaParser.parseExpression("net.minecraft.client.renderer.block.BlockModelLighter")) }
                }
                // These 1.21.1 block atlas sheets keep their original cull and blend choices.
                "translucentCullBlockSheet", "solidBlockSheet" -> if (call.arguments.isEmpty() && declaringType(call) == SHEETS) {
                    used = true
                    unitActions += { call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyRenderTypes")) }
                }
                in pendingCallNames -> PENDING_CALLS["${declaringType(call)}#${call.nameAsString}"]?.let { role ->
                    throw IllegalArgumentException("$call $role through the 1.21.1 baked model pipeline, which 26.1.2 replaced; " +
                        "it has no legacy model consumer transport in this port yet")
                }
            }
        }
    }

    /** `Minecraft.getInstance().getBlockRenderer()` or `….getModelManager().getBlockModelShaper()`/`….getBlockRenderer().getBlockModelShaper()`. */
    private fun minecraftChain(scope: Node?): Boolean {
        val call = scope as? MethodCallExpr ?: return false
        return when (call.nameAsString) {
            "getBlockRenderer", "getModelManager" -> call.arguments.isEmpty() && minecraftInstance(call.scope.orElse(null))
            "getBlockModelShaper" -> call.arguments.isEmpty() && minecraftChain(call.scope.orElse(null))
            else -> false
        }
    }

    /**
     * `Minecraft.getInstance()`, or a variable or field read of type Minecraft: 1.21.1 created one Minecraft (Main), so any
     * Minecraft value is that instance, and reading a variable has no effect.
     */
    private fun minecraftInstance(node: Node?): Boolean = when (node) {
        is MethodCallExpr -> node.nameAsString == "getInstance" && node.arguments.isEmpty() && declaringType(node) == MINECRAFT
        is com.github.javaparser.ast.expr.NameExpr, is com.github.javaparser.ast.expr.FieldAccessExpr ->
            runCatching { (node as com.github.javaparser.ast.expr.Expression).calculateResolvedType().describe() }.getOrNull() == MINECRAFT
        else -> false
    }

    /** Minecraft's renderer or model shaper ([minecraftChain]) or a local variable holding Minecraft's renderer ([heldDispatchers]). */
    private fun dispatcherScope(scope: Node?): Boolean {
        if (scope != null && scope in forwardedDispatchers) return true
        if (minecraftChain(scope)) return true
        if (dispatcherField(scope)?.let { it in contextDispatchers } == true) return true
        if (scope is MethodCallExpr && scope.nameAsString == "getBlockModelShaper" && scope.arguments.isEmpty()) return dispatcherScope(scope.scope.orElse(null))
        val name = scope as? com.github.javaparser.ast.expr.NameExpr ?: return false
        val declarator = local(name) ?: return false
        return held.any { it === declarator }
    }

    private fun dispatcherField(scope: Node?): Pair<String, String>? = runCatching {
        val field = when (scope) {
            is NameExpr -> scope.resolve()
            is FieldAccessExpr -> scope.resolve()
            else -> return@runCatching null
        }
        field.takeIf { it.isField }?.asField()?.let { it.declaringType().qualifiedName to it.name }
    }.getOrNull()

    /** The native renderer registration supplies Minecraft's dispatcher. Only contained model consumers may read the field. */
    private fun bindContextDispatchers(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val entityRendererContext = "net.minecraft.client.renderer.entity.EntityRendererProvider.Context"
        val entityRendererBase = "net.minecraft.client.renderer.entity.EntityRenderer"
        val removed = mutableListOf<FieldDeclaration>()
        for (type in unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()) {
            val owner = type.fullyQualifiedName.orElse(null) ?: continue
            val constructor = type.constructors.singleOrNull() ?: continue
            val context = constructor.parameters.singleOrNull() ?: continue
            val contextType = runCatching { context.type.resolve().describe() }.getOrNull() ?: continue
            val isBlockEntityRenderer = contextType == RENDERER_CONTEXT &&
                type.implementedTypes.any { qualified(it) == BLOCK_ENTITY_RENDERER }
            val isEntityRenderer = contextType == entityRendererContext &&
                runCatching { type.resolve().allAncestors.any { it.qualifiedName == entityRendererBase } }.getOrDefault(false)
            if (!isBlockEntityRenderer && !isEntityRenderer) continue
            val references = units.flatMap { child -> child.findAll(MethodReferenceExpr::class.java) }.filter {
                it.identifier == "new" && (it.scope as? TypeExpr)?.type?.let { ref ->
                    runCatching { ref.resolve().describe() }.getOrNull() == owner
                } == true
            }
            val expectedRegisterMethod = if (isBlockEntityRenderer) "registerBlockEntityRenderer" else "registerEntityRenderer"
            if ((references.isEmpty() && !isEntityRenderer) || references.any {
                    val call = it.parentNode.orElse(null) as? MethodCallExpr
                    call == null || call.nameAsString != expectedRegisterMethod ||
                        declaringType(call) != "net.neoforged.neoforge.client.event.EntityRenderersEvent.RegisterRenderers"
                }) continue
            if (units.any { child -> child.findAll(ObjectCreationExpr::class.java).any {
                    it.type.nameAsString == type.nameAsString && qualified(it.type) == owner
                } }) continue
            for (field in type.fields) {
                val variable = field.variables.singleOrNull() ?: continue
                if (!field.isFinal || field.isStatic || variable.initializer.isPresent ||
                    (variable.type as? ClassOrInterfaceType)?.let(::qualified) != DISPATCHER) continue
                val identity = owner to variable.nameAsString
                val stmts = constructor.body.statements
                val assignment = stmts.singleOrNull()?.let { (it as? ExpressionStmt)?.expression as? AssignExpr }
                    ?: if (isEntityRenderer && stmts.size == 2 && stmts[0] is com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt) {
                        (stmts[1] as? ExpressionStmt)?.expression as? AssignExpr
                    } else null
                if (assignment == null) continue
                val target = assignment.target
                val isThisOrBare = (target is FieldAccessExpr && target.scope is ThisExpr && dispatcherField(target) == identity) ||
                    (isEntityRenderer && target is NameExpr && dispatcherField(target) == identity)
                val getter = assignment.value as? MethodCallExpr ?: continue
                if (assignment.operator != AssignExpr.Operator.ASSIGN || !isThisOrBare ||
                    getter.nameAsString != "getBlockRenderDispatcher" || getter.arguments.isNotEmpty() ||
                    getter.scope.orElse(null)?.toString() != context.nameAsString ||
                    declaringType(getter) != contextType) continue
                val uses = units.flatMap { child ->
                    child.findAll(NameExpr::class.java).filter { it.nameAsString == variable.nameAsString } +
                        child.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == variable.nameAsString }
                }.filter { it !== target && dispatcherField(it) == identity }
                if (uses.isEmpty() || uses.any {
                        val call = it.parentNode.orElse(null) as? MethodCallExpr
                        if (call == null || call.scope.orElse(null) !== it) return@any true
                        when (call.nameAsString) {
                            "getModelRenderer" -> {
                                val draw = call.parentNode.orElse(null) as? MethodCallExpr
                                call.arguments.isNotEmpty() || draw == null || draw.scope.orElse(null) !== call ||
                                    declaringType(call) != DISPATCHER ||
                                    !((draw.nameAsString == "renderModel" && draw.arguments.size == 11) ||
                                        (isEntityRenderer && draw.nameAsString == "tesselateBlock" && draw.arguments.size in setOf(10, 12))) ||
                                    (declaringType(draw) ?: MODEL_RENDERER) != MODEL_RENDERER
                            }
                            "renderSingleBlock" -> !isEntityRenderer || call.arguments.size !in setOf(5, 7) || (declaringType(call) ?: DISPATCHER) != DISPATCHER
                            "getBlockModel" -> !isEntityRenderer || call.arguments.size != 1 || (declaringType(call) ?: DISPATCHER) != DISPATCHER
                            else -> true
                        }
                    }) continue
                contextDispatchers += identity
                removed += field
                actions += {
                    check(assignment.parentNode.orElseThrow().remove())
                    check(field.remove())
                }
            }
        }
        if (removed.isNotEmpty()) actions += {
            if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "BlockRenderDispatcher" }) {
                unit.imports.removeIf { it.nameAsString == DISPATCHER }
            }
        }
    }

    /** The caller has already acquired this exact, unchanged renderer layer. */
    private fun sameHeldLayer(buffer: Expression, renderType: Expression): Boolean {
        val name = buffer as? NameExpr ?: return false
        val heldBuffer = local(name)
        if (heldBuffer != null) {
            val get = heldBuffer.initializer.orElse(null) as? MethodCallExpr ?: return false
            if ((heldBuffer.parentNode.orElse(null) as? VariableDeclarationExpr)?.isFinal != true ||
                get.nameAsString != "getBuffer" || get.arguments.size != 1 || !bufferSource(get.scope.orElse(null))) return false
            return sameLayer(get.getArgument(0), renderType)
        }
        val parameter = runCatching { name.resolve().toAst().orElse(null) }.getOrNull() as? com.github.javaparser.ast.body.Parameter
            ?: return false
        val method = parameter.parentNode.orElse(null) as? MethodDeclaration ?: return false
        if (!parameter.isFinal || !method.isPrivate || parameter.isVarArgs || fixedLayer(renderType) == null) return false
        val unit = method.findCompilationUnit().orElseThrow()
        if (unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == method.nameAsString }) return false
        val index = method.parameters.indexOf(parameter)
        val target = runCatching { method.resolve().qualifiedSignature }.getOrNull() ?: return false
        var found = false
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != method.nameAsString || call.arguments.size != method.parameters.size) continue
            val called = runCatching { call.resolve().qualifiedSignature }.getOrNull() ?: return false
            if (called != target) continue
            // Follow only the first hop. Recursion and forwarding from another parameter cannot prove a buffer origin.
            val argument = call.getArgument(index) as? NameExpr ?: return false
            if (local(argument) == null || !sameHeldLayer(argument, renderType)) return false
            found = true
        }
        return found
    }

    private fun sameLayer(supplied: Expression, requested: Expression): Boolean {
        fun finalLayer(expression: Expression) = (expression as? NameExpr)?.let(::local)?.takeIf {
            (it.parentNode.orElse(null) as? VariableDeclarationExpr)?.isFinal == true
        }
        val from = finalLayer(supplied)
        val to = finalLayer(requested)
        if (from != null && from === to) return true
        val left = fixedLayer(from?.initializer?.orElse(null) ?: supplied)
        val right = fixedLayer(to?.initializer?.orElse(null) ?: requested)
        return left != null && left == right
    }

    /** These 1.21.1 RenderType factories return pre-existing singleton block layers. */
    private fun fixedLayer(expression: Expression): String? {
        val call = expression as? MethodCallExpr ?: return null
        if (call.arguments.isNotEmpty() || call.nameAsString !in setOf("solid", "cutout", "cutoutMipped", "translucent")) return null
        val resolved = runCatching { call.resolve() }.getOrNull() ?: return null
        if (!resolved.isStatic || resolved.declaringType().qualifiedName != "net.minecraft.client.renderer.RenderType") return null
        return call.nameAsString
    }

    /**
     * Whether [node] lies in a class implementing the 1.21.1 BlockEntityRenderer itself or in a (named or anonymous)
     * BlockEntityWithoutLevelRenderer subclass: the bodies Neo2612BlockEntityRenderers migrates.
     */
    private fun inLegacyRenderer(node: Node): Boolean = generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }.any { owner ->
        fun named(type: ClassOrInterfaceType, name: String) = type.nameAsString == name.substringAfterLast('.') && qualified(type) == name
        when (owner) {
            is ClassOrInterfaceDeclaration -> !owner.isInterface && owner.implementedTypes.any { named(it, BLOCK_ENTITY_RENDERER) } ||
                owner.extendedTypes.any { named(it, ITEM_STACK_RENDERER) }
            is ObjectCreationExpr -> owner.anonymousClassBody.isPresent && named(owner.type, ITEM_STACK_RENDERER)
            else -> false
        }
    }

    /** Whether [node] lies in an EntityRenderer or RenderLayer subclass owned by Neo2612EntityRendering. */
    private fun inLegacyEntityRenderer(node: Node): Boolean = generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }.any { owner ->
        val decl = owner as? ClassOrInterfaceDeclaration ?: return@any false
        if (decl.isInterface) return@any false
        val ancestors = runCatching { decl.resolve().allAncestors.map { it.qualifiedName } }.getOrDefault(emptyList())
        "net.minecraft.client.renderer.entity.EntityRenderer" in ancestors ||
            "net.minecraft.client.renderer.entity.layers.RenderLayer" in ancestors
    }

    /** `Minecraft.getInstance().getItemRenderer()` or a local variable holding it ([heldItemRenderers]): 1.21.1 had one ItemRenderer, Minecraft's. */
    private fun itemRendererChain(scope: Node?): Boolean =
        scope is MethodCallExpr && scope.nameAsString == "getItemRenderer" && scope.arguments.isEmpty() && minecraftInstance(scope.scope.orElse(null)) ||
            scope is com.github.javaparser.ast.expr.NameExpr && local(scope)?.let { declarator -> heldItems.any { it === declarator } } == true

    /**
     * Local variables (a declaration statement of one variable) initialized with `Minecraft.getInstance().getItemRenderer()`,
     * never assigned, whose every read is the receiver of a legacy model consumer this family rewrites: render (8
     * arguments), getModel (4), renderQuadList and renderModelLists (6), getItemModelShaper().getItemModel /
     * .getModelManager().getModel. Inside a renderer body the block entity renderer family migrates, the variable is held
     * here only when it is read for render (8) and getModel (4) whose result is not read for isGui3d() directly (that
     * query stays with the block entity renderer family's LegacyItemRenderer); its declaration then goes as elsewhere.
     */
    private fun heldItemRenderers(unit: CompilationUnit): List<Pair<com.github.javaparser.ast.body.VariableDeclarator, com.github.javaparser.ast.stmt.Statement>> {
        val result = mutableListOf<Pair<com.github.javaparser.ast.body.VariableDeclarator, com.github.javaparser.ast.stmt.Statement>>()
        for (declarator in unit.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)) {
            val initializer = declarator.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (initializer.nameAsString != "getItemRenderer" || initializer.arguments.isNonEmpty || !minecraftInstance(initializer.scope.orElse(null))) continue
            val legacyBody = inLegacyRenderer(declarator)
            val declaration = declarator.parentNode.orElse(null) as? com.github.javaparser.ast.expr.VariableDeclarationExpr ?: continue
            val statement = declaration.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt ?: continue
            if (declaration.variables.size != 1) continue
            // A variable with any other read (another family's item rendering, a reassignment) is not held here: this
            // family's consumers on it then fail closed as reads of a renderer other than Minecraft's.
            val reads = unit.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).filter { it.nameAsString == declarator.nameAsString && local(it) === declarator }
            val consumedAll = reads.all { read ->
                val use = read.parentNode.orElse(null) as? MethodCallExpr
                use != null && use.scope.orElse(null) === read && when (use.nameAsString) {
                    "render" -> use.arguments.size == 8
                    "renderStatic" -> use in transportedStaticItemCalls
                    "getModel" -> use.arguments.size == 4 && (!legacyBody ||
                        (use.parentNode.orElse(null) as? MethodCallExpr)?.let { it.nameAsString == "isGui3d" && it.scope.orElse(null) === use } != true)
                    "renderQuadList", "renderModelLists" -> use.arguments.size == 6 && !legacyBody
                    "getItemModelShaper" -> !legacyBody && use.arguments.isEmpty() && (use.parentNode.orElse(null) as? MethodCallExpr)?.let { outer ->
                        outer.scope.orElse(null) === use && outer.nameAsString in setOf("getItemModel", "getModelManager")
                    } == true
                    else -> false
                }
            }
            if (!consumedAll) continue
            result += declarator to statement
        }
        return result
    }

    /** Minecraft's model manager: `Minecraft.getInstance().getModelManager()` or the one its item renderer's or block renderer's shaper holds. */
    private fun modelManagerChain(scope: Node?): Boolean {
        // A local bound to the singleton is safe if its only uses are these two queries.
        // Keep its initializer in place. The missing-model sentinel must come from the
        // same registry as the lookup, including identity comparisons.
        if (scope is com.github.javaparser.ast.expr.NameExpr) {
            val declaration = local(scope) ?: return false
            val init = declaration.initializer.orElse(null) as? MethodCallExpr ?: return false
            if (!modelManagerChain(init)) return false
            val block = declaration.findAncestor(com.github.javaparser.ast.stmt.BlockStmt::class.java).orElse(null) ?: return false
            return block.findAll(com.github.javaparser.ast.expr.NameExpr::class.java)
                .filter { it.nameAsString == declaration.nameAsString }.all { read ->
                    val use = read.parentNode.orElse(null) as? MethodCallExpr
                    use != null && use.scope.orElse(null) === read && local(read) === declaration &&
                        (use.nameAsString == "getModel" && use.arguments.size == 1 ||
                            use.nameAsString == "getMissingModel" && use.arguments.isEmpty())
                }
        }
        val call = scope as? MethodCallExpr ?: return false
        if (call.nameAsString != "getModelManager" || call.arguments.isNotEmpty()) return false
        val owner = call.scope.orElse(null)
        if (minecraftInstance(owner)) return true
        val shaper = owner as? MethodCallExpr ?: return false
        if (shaper.nameAsString != "getItemModelShaper" && shaper.nameAsString != "getBlockModelShaper" || shaper.arguments.isNotEmpty()) return false
        return if (shaper.nameAsString == "getItemModelShaper") itemRendererChain(shaper.scope.orElse(null)) else dispatcherScope(shaper.scope.orElse(null))
    }

    private fun local(name: com.github.javaparser.ast.expr.NameExpr): com.github.javaparser.ast.body.VariableDeclarator? = runCatching {
        when (val node = name.resolve().toAst().orElse(null)) {
            is com.github.javaparser.ast.body.VariableDeclarator -> node
            is com.github.javaparser.ast.expr.VariableDeclarationExpr -> node.variables.singleOrNull { it.nameAsString == name.nameAsString }
            else -> null
        }
    }.getOrNull()?.takeIf { it.parentNode.orElse(null) is com.github.javaparser.ast.expr.VariableDeclarationExpr }

    /**
     * Local variables (a declaration statement of one variable) initialized with `Minecraft.getInstance().getBlockRenderer()`,
     * never assigned, whose every read is the receiver of a legacy block model consumer this family rewrites: getBlockModel,
     * renderSingleBlock, getModelRenderer().tesselateBlock / renderModel, getBlockModelShaper().getBlockModel / getParticleIcon.
     * 1.21.1 had one BlockRenderDispatcher, Minecraft's; each such variable and its declaration statement.
     */
    private fun heldDispatchers(unit: CompilationUnit): List<Pair<com.github.javaparser.ast.body.VariableDeclarator, com.github.javaparser.ast.stmt.Statement>> {
        val result = mutableListOf<Pair<com.github.javaparser.ast.body.VariableDeclarator, com.github.javaparser.ast.stmt.Statement>>()
        for (declarator in unit.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)) {
            val initializer = declarator.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (initializer.nameAsString != "getBlockRenderer" || !minecraftChain(initializer)) continue
            val declaration = declarator.parentNode.orElse(null) as? com.github.javaparser.ast.expr.VariableDeclarationExpr ?: continue
            val statement = declaration.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
            require(statement != null && declaration.variables.size == 1) {
                "1.21.1 BlockRenderDispatcher held in `${declarator.nameAsString}` is declared with other variables or outside a statement: $declaration"
            }
            val reads = unit.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).filter { it.nameAsString == declarator.nameAsString && local(it) === declarator }
            for (read in reads) {
                val parent = read.parentNode.orElse(null)
                require(parent !is com.github.javaparser.ast.expr.AssignExpr || parent.target !== read) {
                    "1.21.1 BlockRenderDispatcher held in `${declarator.nameAsString}` is reassigned: $parent"
                }
                val use = parent as? MethodCallExpr
                val direct = use != null && use.scope.orElse(null) === read
                val consumed = direct && when (use!!.nameAsString) {
                    "getBlockModel" -> use.arguments.size == 1
                    "renderSingleBlock" -> use.arguments.size == 5 || use.arguments.size == 7
                    "getModelRenderer" -> use.arguments.isEmpty() && when (val outer = use.parentNode.orElse(null)) {
                        is MethodCallExpr -> outer.scope.orElse(null) === use && outer.nameAsString in setOf("tesselateBlock", "renderModel")
                        // A local ModelBlockRenderer read only by those consumers ([modelRendererReads]).
                        is com.github.javaparser.ast.body.VariableDeclarator -> outer.initializer.orElse(null) === use && modelRendererReads(unit, outer) != null
                        else -> false
                    }
                    "getBlockModelShaper" -> use.arguments.isEmpty() && (use.parentNode.orElse(null) as? MethodCallExpr)?.let { outer ->
                        outer.scope.orElse(null) === use && outer.arguments.size == 1 && outer.nameAsString in setOf("getBlockModel", "getParticleIcon")
                    } == true
                    else -> false
                }
                require(consumed) {
                    "1.21.1 BlockRenderDispatcher held in `${declarator.nameAsString}` is read as `${parent ?: read}`, which has no legacy block model consumer transport"
                }
            }
            result += declarator to statement
        }
        return result
    }

    /**
     * A local variable (a declaration statement of one variable) initialized with `<renderer>.getModelRenderer()`, never
     * assigned, whose every read is the receiver of tesselateBlock (10 or 12 arguments) or renderModel (9 or 11): its
     * declaration statement, else null.
     */
    private fun modelRendererReads(unit: CompilationUnit, declarator: com.github.javaparser.ast.body.VariableDeclarator): com.github.javaparser.ast.stmt.Statement? {
        val initializer = declarator.initializer.orElse(null) as? MethodCallExpr ?: return null
        if (initializer.nameAsString != "getModelRenderer" || initializer.arguments.isNonEmpty) return null
        val declaration = declarator.parentNode.orElse(null) as? com.github.javaparser.ast.expr.VariableDeclarationExpr ?: return null
        val statement = declaration.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt ?: return null
        if (declaration.variables.size != 1) return null
        val reads = unit.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).filter { it.nameAsString == declarator.nameAsString && local(it) === declarator }
        val consumed = reads.all { read ->
            val use = read.parentNode.orElse(null) as? MethodCallExpr
            use != null && use.scope.orElse(null) === read && when (use.nameAsString) {
                "tesselateBlock" -> use.arguments.size == 10 || use.arguments.size == 12
                "renderModel" -> use.arguments.size == 9 || use.arguments.size == 11
                else -> false
            }
        }
        return statement.takeIf { consumed }
    }

    /**
     * [modelRendererReads] of a variable holding Minecraft's model renderer: 1.21.1 BlockRenderDispatcher#getModelRenderer
     * returned the dispatcher's one ModelBlockRenderer, and Minecraft had one dispatcher ([dispatcherScope]).
     */
    private fun modelRendererHolder(unit: CompilationUnit, declarator: com.github.javaparser.ast.body.VariableDeclarator): com.github.javaparser.ast.stmt.Statement? {
        val statement = modelRendererReads(unit, declarator) ?: return null
        val initializer = declarator.initializer.orElseThrow() as MethodCallExpr
        return statement.takeIf { dispatcherScope(initializer.scope.orElse(null)) }
    }

    /** A read of a local variable holding Minecraft's model renderer ([heldModelRenderers]). */
    private fun heldModelRenderer(scope: Node?): Boolean =
        scope is com.github.javaparser.ast.expr.NameExpr && local(scope)?.let { declarator -> heldModelRenderers.any { it === declarator } } == true

    /** An expression whose 1.21.1 type is a VertexConsumer. */
    private fun vertexConsumer(expression: Node?): Boolean = expression is com.github.javaparser.ast.expr.Expression && runCatching {
        val type = expression.calculateResolvedType().asReferenceType()
        type.qualifiedName == VERTEX_CONSUMER || type.allAncestors.any { it.qualifiedName == VERTEX_CONSUMER }
    }.getOrDefault(false)

    /**
     * The non-vanilla classes of a held VertexConsumer's 1.21.1 type (the type and its ancestors) that declare putBulkData:
     * 1.21.1 ModelBlockRenderer wrote every quad through putBulkData, so such a class saw each quad (a library's shade
     * tracking, for one) at an entry point whose 26.1.2 counterpart in that library's 26.1.2 version needs a contract.
     */
    private fun bulkDataOverrides(expression: com.github.javaparser.ast.expr.Expression): List<String> = runCatching {
        val type = expression.calculateResolvedType().asReferenceType()
        (listOfNotNull(type.typeDeclaration.orElse(null)) + type.allAncestors.mapNotNull { it.typeDeclaration.orElse(null) })
            .filter { declaration -> !declaration.qualifiedName.startsWith("net.minecraft.") && !declaration.qualifiedName.startsWith("com.mojang.") }
            .filter { declaration -> declaration.declaredMethods.any { it.name == "putBulkData" } }
            .map { it.qualifiedName }.distinct()
    }.getOrElse { listOf("${expression} (unresolved type)") }

    /**
     * The 1.21.1 class declaring a consumer call: resolved, or (when its arguments do not resolve, e.g. a `var` loop
     * variable) the class the receiver chain of Minecraft's renderers returns.
     */
    private fun consumerOwner(call: MethodCallExpr): String? = declaringType(call) ?: run {
        val scope = call.scope.orElse(null)
        val chained = scope as? MethodCallExpr
        when {
            chained != null && chained.arguments.isEmpty() && chained.nameAsString == "getModelRenderer" && dispatcherScope(chained.scope.orElse(null)) -> MODEL_RENDERER
            heldModelRenderer(scope) -> MODEL_RENDERER
            chained != null && chained.arguments.isEmpty() && chained.nameAsString == "getBlockModelShaper" && dispatcherScope(chained.scope.orElse(null)) -> SHAPER
            chained != null && chained.arguments.isEmpty() && chained.nameAsString == "getItemModelShaper" && itemRendererChain(chained.scope.orElse(null)) -> ITEM_MODEL_SHAPER
            modelManagerChain(scope) -> MODEL_MANAGER
            itemRendererChain(scope) -> ITEM_RENDERER
            chained != null && chained.nameAsString == "getBlockRenderer" && minecraftChain(chained) -> DISPATCHER
            (scope is NameExpr || scope is FieldAccessExpr) && dispatcherScope(scope) -> DISPATCHER
            else -> null
        }
    }

    /** An expression whose 1.21.1 type is a MultiBufferSource. */
    private fun bufferSource(expression: Node?): Boolean = expression is com.github.javaparser.ast.expr.Expression && runCatching {
        val type = expression.calculateResolvedType().asReferenceType()
        type.qualifiedName == "net.minecraft.client.renderer.MultiBufferSource" || type.allAncestors.any { it.qualifiedName == "net.minecraft.client.renderer.MultiBufferSource" }
    }.getOrDefault(false)

    /** Whether [method] is declared by a class or anonymous class implementing the 1.21.1 BakedModel. */
    private fun enclosingModel(method: MethodDeclaration): Boolean {
        val owner = method.parentNode.orElse(null)
        val resolved = when (owner) {
            is ClassOrInterfaceDeclaration -> runCatching { owner.resolve() }.getOrNull()
            is ObjectCreationExpr -> runCatching { owner.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull()
            else -> null
        } ?: return false
        return ancestry(resolved).any { it.qualifiedName == BAKED_MODEL }
    }

    /**
     * 1.21.1 called these geometry methods while loading models. The legacy geometry types call resolveParents at
     * 26.1.2 dependency discovery (LegacyGeometries.Model) when its body only resolves the parents of BlockModels
     * built for that ([ParentModels]) with its own getter; any other override fails.
     */
    private fun checkGeometry(name: String, methods: List<MethodDeclaration>, parents: ParentModels) {
        for (method in methods) {
            if (method.isStatic || method.nameAsString !in GEOMETRY_LOAD_METHODS) continue
            val body = method.body.orElse(null)
            val resolvesParents = method.nameAsString == "resolveParents" && method.parameters.size == 2 && body != null && body.statements.all { statement ->
                val call = (statement as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? MethodCallExpr
                call != null && parents.reads.any { it === call.scope.orElse(null) }
            }
            require(resolvesParents) {
                "$name overrides IUnbakedGeometry#${method.nameAsString}, which 1.21.1 called while loading models; the legacy geometry transport calls " +
                    "resolveParents only when it resolves the parents of BlockModels built for that with its own getter"
            }
        }
    }

    /** 1.21.1 BlockModel fields of geometry classes used only to resolve their parents: their BlockModel type nodes and their reads. */
    private class ParentModels(val types: List<ClassOrInterfaceType>, val reads: List<com.github.javaparser.ast.expr.Expression>)

    /**
     * 1.21.1 BlockModels custom geometry builds in code only to resolve their parents: a private field of a geometry
     * class initialized by the 7-argument BlockModel constructor with a null GUI light, whose every read is a
     * `field.resolveParents(getter)` statement of the class's resolveParents(getter, context) override with that
     * override's getter. They become the generated LegacyBlockModel; any other BlockModel stays a pending type.
     */
    private fun parentModels(unit: CompilationUnit): ParentModels {
        val types = mutableListOf<ClassOrInterfaceType>()
        val reads = mutableListOf<com.github.javaparser.ast.expr.Expression>()
        for (declaration in unit.findAll(com.github.javaparser.ast.body.FieldDeclaration::class.java)) {
            val type = declaration.elementType as? ClassOrInterfaceType ?: continue
            if (declaration.variables.size != 1 || !declaration.isPrivate || type.nameAsString != "BlockModel" || qualified(type) != BLOCK_MODEL) continue
            val owner = declaration.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
            if (runCatching { ancestry(owner.resolve()).none { it.qualifiedName == UNBAKED_GEOMETRY } }.getOrDefault(true)) continue
            val variable = declaration.variables[0]
            val creation = variable.initializer.orElse(null) as? ObjectCreationExpr ?: continue
            if (creation.anonymousClassBody.isPresent || creation.arguments.size != 7 || qualified(creation.type) != BLOCK_MODEL ||
                creation.getArgument(4) !is com.github.javaparser.ast.expr.NullLiteralExpr) continue
            fun field(node: com.github.javaparser.ast.expr.Expression): Boolean = runCatching {
                val value = when (node) {
                    is com.github.javaparser.ast.expr.NameExpr -> node.resolve()
                    is com.github.javaparser.ast.expr.FieldAccessExpr -> node.resolve()
                    else -> return false
                }
                value.isField && when (val ast = value.asField().toAst().orElse(null)) {
                    is com.github.javaparser.ast.body.VariableDeclarator -> ast === variable
                    is com.github.javaparser.ast.body.FieldDeclaration -> ast === declaration
                    else -> false
                }
            }.getOrDefault(false)
            val named = (unit.findAll(com.github.javaparser.ast.expr.NameExpr::class.java) + unit.findAll(com.github.javaparser.ast.expr.FieldAccessExpr::class.java))
                .filter { (it as? com.github.javaparser.ast.nodeTypes.NodeWithSimpleName<*>)?.nameAsString == variable.nameAsString }
            val uses = named.filter { field(it) }
            // Every name of the field must resolve to it or to something else; an unresolvable one could be a read.
            if (named.any { node -> runCatching { (node as com.github.javaparser.resolution.Resolvable<*>).resolve() }.isFailure }) continue
            val resolving = uses.all { read ->
                val call = read.parentNode.orElse(null) as? MethodCallExpr
                val method = call?.findAncestor(MethodDeclaration::class.java)?.orElse(null)
                call != null && call.scope.orElse(null) === read && call.nameAsString == "resolveParents" && call.arguments.size == 1 &&
                    call.parentNode.orElse(null) is com.github.javaparser.ast.stmt.ExpressionStmt && method != null &&
                    method.nameAsString == "resolveParents" && method.parameters.size == 2 && method.parentNode.orElse(null) === owner &&
                    (call.getArgument(0) as? com.github.javaparser.ast.expr.NameExpr)?.nameAsString == method.getParameter(0).nameAsString
            }
            if (!resolving) continue
            types += type
            creation.type.let { created -> if (types.none { it === created }) types += created }
            reads += uses
        }
        return ParentModels(types, reads)
    }

    /**
     * 1.21.1 ModelBaker#bake(id, state[, sprites]) loaded the model on demand (ModelBakery :146-173, :271-282); 26.1.2
     * bakes only models discovered before baking. The id must be a compile-time identifier baked inside a geometry
     * class, whose models LegacyGeometries marks it as a dependency of.
     */
    private fun bakeDependency(call: MethodCallExpr) {
        val geometryClass = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            ?.takeIf { type -> runCatching { ancestry(type.resolve()).any { it.qualifiedName == UNBAKED_GEOMETRY } }.getOrDefault(false) }
        val id = if (call.arguments.size == 2 || call.arguments.size == 3) identifier(call.getArgument(0)) else null
        require(geometryClass != null && id != null) {
            "1.21.1 ModelBaker#bake loaded its model on demand; 26.1.2 bakes only models discovered before baking, which needs a compile-time model id " +
                "baked inside a geometry class: $call"
        }
        geometryDependencies.getOrPut(binaryName(geometryClass)) { sortedSetOf() } += id
    }

    /** Class.getName() of a named class: nested classes use `$`. */
    private fun binaryName(type: ClassOrInterfaceDeclaration): String {
        var name = type.resolve().qualifiedName
        val nesting = generateSequence(type.parentNode.orElse(null)) { it.parentNode.orElse(null) }.filterIsInstance<ClassOrInterfaceDeclaration>().count()
        repeat(nesting) { val index = name.lastIndexOf('.'); name = name.substring(0, index) + "$" + name.substring(index + 1) }
        return name
    }

    /** Uses of transported 1.21.1 types name only the members their generated counterparts declare. */
    private fun checkMembers(unit: CompilationUnit) {
        fun check(owner: String?, member: String, node: Node) {
            val allowed = MEMBERS[owner ?: return] ?: return
            // A record's implicit equals/hashCode/toString cover the same components in its generated counterpart.
            if (member in setOf("equals", "hashCode", "toString", "getClass")) return
            require(member in allowed) { "1.21.1 $owner#$member has no legacy geometry transport: $node" }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val owner = declaringType(call)
            if ((owner == MODEL_BAKER || owner == MODEL_BAKER_EXT) && call.nameAsString == "bake") bakeDependency(call) else check(owner, call.nameAsString, call)
        }
        for (access in unit.findAll(com.github.javaparser.ast.expr.FieldAccessExpr::class.java)) {
            val value = runCatching { access.resolve() }.getOrNull() ?: continue
            val owner = runCatching {
                when {
                    value.isField -> value.asField().declaringType().qualifiedName
                    value.isEnumConstant -> value.asEnumConstant().type.describe()
                    else -> null
                }
            }.getOrNull()
            check(owner, access.nameAsString, access)
        }
    }

    /** The value of a `static final` field initializer named by [expression]. */
    private fun constant(expression: com.github.javaparser.ast.expr.Expression): com.github.javaparser.ast.expr.Expression? = runCatching {
        val field = when (expression) {
            is com.github.javaparser.ast.expr.NameExpr -> expression.resolve()
            is com.github.javaparser.ast.expr.FieldAccessExpr -> expression.resolve()
            else -> return null
        }
        val declarator = when (val node = field.toAst().orElse(null)) {
            is com.github.javaparser.ast.body.VariableDeclarator -> node
            is com.github.javaparser.ast.body.FieldDeclaration -> node.variables.singleOrNull { it.nameAsString == field.name }
            else -> null
        } ?: return null
        val declaration = declarator.parentNode.orElse(null) as? com.github.javaparser.ast.body.FieldDeclaration ?: return null
        if (declaration.isStatic && declaration.isFinal) declarator.initializer.orElse(null) else null
    }.getOrNull()

    private fun string(expression: com.github.javaparser.ast.expr.Expression): String? = when (expression) {
        is com.github.javaparser.ast.expr.StringLiteralExpr -> expression.asString()
        is com.github.javaparser.ast.expr.EnclosedExpr -> string(expression.inner)
        is com.github.javaparser.ast.expr.BinaryExpr -> if (expression.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.PLUS)
            string(expression.left)?.let { left -> string(expression.right)?.let { left + it } } else null
        else -> constant(expression)?.let(::string)
    }

    /** A compile-time 1.21.1 ResourceLocation: a factory of literal strings or a `static final` field holding one. */
    private fun identifier(expression: com.github.javaparser.ast.expr.Expression): String? = when (expression) {
        is com.github.javaparser.ast.expr.EnclosedExpr -> identifier(expression.inner)
        is MethodCallExpr -> if (expression.nameAsString in IDENTIFIER_FACTORIES && declaringType(expression) == "net.minecraft.resources.ResourceLocation") {
            val values = expression.arguments.map { string(it) }
            if (values.any { it == null }) null else when (expression.nameAsString) {
                "fromNamespaceAndPath" -> values.takeIf { it.size == 2 }?.let { "${it[0]}:${it[1]}" }
                "parse" -> values.singleOrNull()?.let { if (':' in it!!) it else "minecraft:$it" }
                else -> values.singleOrNull()?.let { "minecraft:$it" }
            }
        } else null
        else -> constant(expression)?.let(::identifier)
    }

    /** A legacy model may override only the 1.21.1 model methods LegacyBakedModel declares. */
    private fun checkModel(name: String, ancestry: List<ResolvedReferenceTypeDeclaration>, methods: List<MethodDeclaration>) {
        val api = ancestry.filter { it.qualifiedName in MODEL_API }.flatMap { declaration -> declaration.declaredMethods.map { it.name } }.toSet()
        for (method in methods) {
            if (method.isStatic || method.nameAsString !in api || method.nameAsString in MODEL_METHODS) continue
            throw IllegalArgumentException("$name overrides the 1.21.1 model method ${method.nameAsString}, which the legacy baked model transport does not declare")
        }
    }

    /** getModelData(level, pos, state, data) and private model helpers: 26.1.2 hands the client BlockAndTintGetter. */
    private fun retypeGetters(
        methods: List<MethodDeclaration>,
        unitActions: MutableList<() -> Unit>,
        owner: ClassOrInterfaceDeclaration? = null
    ) {
        val modelDataMethods = methods.filter { it.nameAsString == "getModelData" && it.parameters.size == 4 }
        val modelDataRetyped = modelDataMethods
            .mapNotNull { (it.getParameter(0).type as? ClassOrInterfaceType)?.takeIf { t -> qualified(t) == GETTER } }
        val delegatedHooks = modelDataMethods.flatMap { md ->
            val worldParam = md.getParameter(0).nameAsString
            md.findAll(MethodCallExpr::class.java).filter { call ->
                call.arguments.any { (it as? com.github.javaparser.ast.expr.NameExpr)?.nameAsString == worldParam }
            }.map { it.nameAsString }
        }.toSet()
        val helperRetyped = if (modelDataRetyped.isEmpty()) emptyList() else methods
            .filter { !it.isStatic && (it.isPrivate || (it.isAbstract && it.isProtected && it.nameAsString in delegatedHooks)) }
            .flatMap { it.parameters }
            .mapNotNull { (it.type as? ClassOrInterfaceType)?.takeIf { t -> qualified(t) == GETTER } }
        val nestedRetyped = if (modelDataRetyped.isEmpty() || owner == null) emptyList() else {
            (owner.fields.flatMap { it.variables.map { v -> v.type } } +
                owner.members.filterIsInstance<com.github.javaparser.ast.body.RecordDeclaration>().flatMap { rec ->
                    rec.parameters.map { it.type } + rec.fields.flatMap { it.variables.map { v -> v.type } }
                })
                .mapNotNull { (it as? ClassOrInterfaceType)?.takeIf { t -> qualified(t) == GETTER } }
        }
        val targets = buildList {
            for (t in modelDataRetyped + helperRetyped + nestedRetyped) {
                if (none { it === t }) add(t)
            }
        }
        if (targets.isEmpty()) return
        val unit = targets.first().findCompilationUnit().orElseThrow()
        for (type in targets) unitActions += {
            when (val parent = type.parentNode.orElse(null)) {
                is com.github.javaparser.ast.body.Parameter -> parent.setType(StaticJavaParser.parseClassOrInterfaceType(TARGET_GETTER))
                is com.github.javaparser.ast.body.VariableDeclarator -> parent.setType(StaticJavaParser.parseClassOrInterfaceType(TARGET_GETTER))
                else -> type.replace(StaticJavaParser.parseClassOrInterfaceType(TARGET_GETTER))
            }
        }
        unitActions += {
            // 26.1.2 has no net.minecraft.world.level.BlockAndTintGetter: an import nothing else names goes.
            if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "BlockAndTintGetter" && !it.scope.isPresent }) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == GETTER }.toList().forEach { it.remove() }
            }
        }
    }

    private fun inside(node: Node, ancestor: Node): Boolean = generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }.any { it === ancestor }

    /**
     * The 1.21.1 model types of ModelBaker signatures (Material, ModelState, UnbakedModel) inside [bakers]: the ModelBaker
     * implementations of the unit, or the whole unit when it names the 1.21.1 model or geometry API. When the unit names
     * each only there through a single-type import, the import names the nested legacy type and no type node changes;
     * otherwise each reference is renamed in place.
     */
    private fun retypeBakers(unit: CompilationUnit, bakers: List<Node>, unitActions: MutableList<() -> Unit>) {
        // The 1.21.1 Material is the one legacy client Material of the port (LegacyMaterials, Neo2612ClientFluids); the other
        // ModelBaker signature types are the legacy ModelBaker's nested types.
        fun bakerType(nested: String) = if (nested == "Material") "com.modporter.generated.$owner.v2612.client.render.LegacyMaterials.Material" else "$pkg.ModelBaker.$nested"
        if (bakers.isEmpty()) return
        val references = unit.findAll(ClassOrInterfaceType::class.java).mapNotNull { type -> BAKER_TYPES[qualified(type) ?: return@mapNotNull null]?.let { type to it } }
        for ((source, nested) in BAKER_TYPES) {
            val named = references.filter { it.second == nested }.map { it.first }
            if (named.isEmpty()) continue
            val enclosed = named.all { type -> bakers.any { baker -> inside(type, baker) } }
            val imported = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == source }
            if (enclosed && imported != null && named.all { !it.scope.isPresent }) {
                unitActions += { imported.setName(bakerType(nested)) }
            } else {
                require(named.none { type -> bakers.none { baker -> inside(type, baker) } }) {
                    "1.21.1 $source is named outside a ModelBaker implementation, where it has no legacy model transport"
                }
                for (type in named) { reprint(unit, type); unitActions += { type.replace(StaticJavaParser.parseClassOrInterfaceType(bakerType(nested))) } }
                unitActions += { imported?.let { import -> if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == nested && !it.scope.isPresent }) import.remove() } }
            }
        }
    }

    /**
     * A type renamed in place inside a creation, method reference or class literal is not observed by the lexical
     * printer: the API pass reprints the enclosing expression once every rewrite has run (as for its type deltas).
     */
    private fun reprint(unit: CompilationUnit, type: ClassOrInterfaceType) {
        val list = reprints.getOrPut(unit) { mutableListOf() }
        fun add(expression: com.github.javaparser.ast.expr.Expression?) { if (expression != null && list.none { it === expression }) list += expression }
        add(type.findAncestor(ObjectCreationExpr::class.java).orElse(null)?.takeIf { creation -> creation.type.findAll(ClassOrInterfaceType::class.java).any { it === type } })
        add(type.findAncestor(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).orElse(null))
        add(type.findAncestor(com.github.javaparser.ast.expr.ClassExpr::class.java).orElse(null)?.takeIf { literal -> literal.type.findAll(ClassOrInterfaceType::class.java).any { it === type } })
    }

    fun reprints(unit: CompilationUnit): List<com.github.javaparser.ast.expr.Expression> = if (unit in failures) emptyList() else reprints[unit].orEmpty()
    /**
     * Proves a pure forwarding wrapper class around `ModelEvent.RegisterGeometryLoaders`: a final event field initialized
     * by a 1-arg constructor and a 2-arg `register(id, loader)` method whose body is solely `e.register(id, loader);`.
     * Any in-project call to that wrapper (or its implemented interface) must pass a compile-time identifier.
     */
    private fun forwardingGeometryLoaderIds(call: MethodCallExpr): List<String>? {
        val idArg = (call.getArgument(0) as? NameExpr)?.nameAsString ?: return null
        val loaderArg = (call.getArgument(1) as? NameExpr)?.nameAsString ?: return null
        val stmt = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt ?: return null
        val method = stmt.parentNode.orElse(null)?.parentNode?.orElse(null) as? MethodDeclaration ?: return null
        if (method.body.orElse(null)?.statements?.singleOrNull() !== stmt) return null
        if (method.parameters.size != 2 || method.getParameter(0).nameAsString != idArg || method.getParameter(1).nameAsString != loaderArg) return null
        val scopeName = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: return null
        val ownerClass = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        val hasEventField = ownerClass.fields.any { f ->
            f.isFinal && f.variables.any { v ->
                v.nameAsString == scopeName && runCatching { v.type.resolve().asReferenceType().qualifiedName }.getOrNull() == GEOMETRY_EVENT
            }
        }
        if (!hasEventField) return null
        val hasEventCtor = ownerClass.constructors.any { c ->
            c.parameters.size == 1 && runCatching { c.getParameter(0).type.resolve().asReferenceType().qualifiedName }.getOrNull() == GEOMETRY_EVENT
        }
        if (!hasEventCtor) return null
        val ownerFqn = ownerClass.fullyQualifiedName.orElse(null) ?: return null
        val interfaces = runCatching { ownerClass.resolve().allAncestors.map { it.qualifiedName }.toSet() }.getOrDefault(emptySet())
        val collected = mutableListOf<String>()
        for (scanUnit in units) {
            for (other in scanUnit.findAll(MethodCallExpr::class.java)) {
                if (other === call || other.nameAsString != method.nameAsString || other.arguments.size != 2) continue
                val otherDecl = declaringType(other) ?: continue
                if (otherDecl == ownerFqn || otherDecl in interfaces) {
                    val lit = identifier(other.getArgument(0)) ?: return null
                    collected += lit
                }
            }
        }
        return collected
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        failures[unit]?.let { throw IllegalArgumentException(it) }
        return actions[unit].orEmpty()
    }

    /** 26.1.2 has no 1.21.1 render type registrations of other mods: such a block reads its own 26.1.2 layers. */
    fun notes(fileOf: (CompilationUnit) -> String): List<ReportNote> = renderShapes.notes(fileOf) + viewSites.map { (unit, site) ->
        ReportNote("Legacy baked models", "`$site` in `${fileOf(unit)}`: blocks of this mod and vanilla read their 1.21.1 render types; " +
            "a block of another mod without a linked contract reads the 26.1.2 chunk layers of its own quads")
    } + leavesSites.map { (unit, site) ->
        ReportNote("Legacy baked models", "`$site` in `${fileOf(unit)}`: the 1.21.1 vanilla leaves layer followed the graphics mode; 26.1.2 has no " +
            "graphics mode and lays out vanilla leaves by the cutoutLeaves option, which this model now reads (a platform change of vanilla leaves)")
    } + consumerSites.map { (unit, site) ->
        ReportNote("Legacy baked models", "`$site` in `${fileOf(unit)}` draws the legacy model's 1.21.1 quads into the buffer it names, vertex for vertex as " +
            "1.21.1 putBulkData wrote them; a block meshed with tesselateBlock is lit by the 26.1.2 block lighter (ambient occlusion and flat light " +
            "from the same level, position and faces), which lights every 26.1.2 block; translucent entity-scene blocks under shader transparency " +
            "draw with 26.1.2 Sheets.translucentBlockSheet(), which replaced the item entity translucent sheet")
    } + heldConsumerSites.map { (unit, site) ->
        ReportNote("Legacy baked models", "`$site` in `${fileOf(unit)}` writes the legacy model's quads of the layer its render type names into the " +
            "VertexConsumer it holds through VertexConsumer#putBakedQuad, the 26.1.2 counterpart of the putBulkData 1.21.1 ModelBlockRenderer called " +
            "(pose, quad, per-vertex colour and light, overlay), lit by the 26.1.2 block lighter, which lights every 26.1.2 block; quads of the 1.21.1 " +
            "cutout layer carry the alpha-binarized copies of their sprites, which the 26.1.2 cutout pipeline the caller draws that layer with discards " +
            "as 1.21.1 cutout did at mip 0; a sprite outside the blocks atlas or a null render type fails at the call")
    } + cacheSites.map { (unit, site) ->
        ReportNote("Legacy baked models", "`$site` in `${fileOf(unit)}` toggles the thread-local light and shade cache of the 26.1.2 block lighter " +
            "(BlockModelLighter), the 26.1.2 form of the 1.21.1 ModelBlockRenderer cache (100-entry maps keyed by position, the same enable and " +
            "clear; 26.1.2 caches the packed level brightness under the light computation), read by the legacy tesselateBlock on this thread")
    } + itemTransformSites.map { (unit, site) ->
        ReportNote("Legacy baked models", "`$site` in `${fileOf(unit)}`: 26.1.2 added the ON_SHELF item display context; these 1.21.1 display " +
            "transforms give it NO_TRANSFORM, as 26.1.2 gives every model without an on_shelf display entry (a platform change of vanilla items)")
    } + nativeSites.map { (unit, site) ->
        ReportNote("Legacy baked models", "`$site` in `${fileOf(unit)}`: render, light and depth reads use the 26.1.2 model for vanilla, other mods, " +
            "and this project's items with migrated JSON overrides. Rendering keeps the same stack, display context, level, entity, seed, pose, light and " +
            "overlay into the migrated submission. Other items owned by this project use the 1.21.1 path; " +
            "an isGui3d() read of such an item answers the 26.1.2 model depth (deeper than 1/16, as 26.1.2 ItemEntityRenderer decides it), the platform " +
            "change that replaced the 1.21.1 flat generated model flag")
    } + itemSites.map { (unit, site) ->
        ReportNote("Legacy baked models", "`$site` in `${fileOf(unit)}` runs the 1.21.1 ItemRenderer#render body on the legacy model and draws its " +
            "quads vertex for vertex into the buffer source it names; each 1.21.1 item render type draws with the 26.1.2 render type of the same " +
            "pipeline state, binding the items atlas for sprites 26.1.2 stitches there (1.21.1 had one model atlas), and the enchantment foil " +
            "with the 26.1.2 glint render types (a platform change of vanilla item glint)")
    } + (if (geometry) listOf(ReportNote("Legacy baked models", "1.21.1 model faces this mod bakes in code (FaceBakery, UnbakedGeometryHelper.bakeElementFace) " +
        "are baked by the 26.1.2 FaceBakery from the same element, face, UV, rotation, face data and model state values; vertex positions, UV shrinking, " +
        "UV lock and normals follow the 26.1.2 bakery, as for vanilla models")) else emptyList()) +
        (if (loaders.isNotEmpty()) listOf(ReportNote("Legacy baked models", "Geometry loaders ${loaders.joinToString { "`$it`" }}: their models bake with the " +
            "context of the 26.1.2 parent chain; vanilla parent models (textures, display transforms, ambient occlusion, GUI light) are the 26.1.2 ones")) else emptyList()) +
        geometryDependencies.map { (type, ids) ->
            ReportNote("Legacy baked models", "Geometry `$type` bakes ${ids.joinToString { "`$it`" }} through its 1.21.1 ModelBaker, which loaded them on demand: " +
                "its models mark them as 26.1.2 dependencies, and each bakes as 1.21.1 baked the JSON model (a model naming a parent only when the " +
                "geometry's resolveParents linked its parents in 1.21.1)")
        }

    private fun json(path: Path): JsonObject? = runCatching { Json.parseToJsonElement(path.readText()).jsonObject }.getOrNull()

    private val roots get() = listOf(project.resolve("src/main/resources"), project.resolve("src/generated/resources")).filter { it.isDirectory() }

    /** The resource roots the resources pass migrates (with carried data generator outputs). */
    private fun resourceRoots() = (roots + Neo2612CarriedOutputs.roots(project)).filter { it.isDirectory() }

    /** The mod's registered geometry loaders (or legacy composite loader), whose model definitions the resources pass rewrites ([Neo2612LegacyGeometryResources]). */
    val geometrySpec: Neo2612LegacyGeometryResources.Spec? get() = modId?.takeIf { loaders.isNotEmpty() || legacyComposites }?.let { Neo2612LegacyGeometryResources.Spec(it, loaders.toSet()) }

    /**
     * Blocks of this mod whose block state definition is a variant map (no multipart) of single variants each reaching the
     * registered 1.21.1 custom geometry. Neo2612LegacyGeometryResources rewrites every one of those variants to the legacy
     * geometry type, so every state of the block renders through LegacyBlockModelBridge, which draws its 1.21.1 cutout
     * quads from the alpha-binarized copies of their sprites (exact at mip 0 for any alpha): the static alpha scan of
     * the client layer hook does not apply to them.
     */
    fun geometryBlocks(): Set<String> {
        val spec = geometrySpec ?: return emptySet()
        val resources = resourceRoots()
        val geometry = Neo2612LegacyGeometryResources()
        val result = sortedSetOf<String>()
        for (root in resources) {
            val folder = root.resolve("assets/${spec.modId}/blockstates")
            if (!folder.isDirectory()) continue
            Files.walk(folder).use { files -> files.filter { it.isRegularFile() && it.extension == "json" }.toList() }.forEach { file ->
                val id = "${spec.modId}:" + folder.relativize(file).toString().replace('\\', '/').removeSuffix(".json")
                val document = json(file) ?: return@forEach
                val variants = document["variants"] as? JsonObject ?: return@forEach
                if ("multipart" in document || variants.isEmpty()) return@forEach
                val covered = variants.values.all { value ->
                    val model = ((value as? JsonObject)?.get("model") as? JsonPrimitive)?.contentOrNull
                    model != null && runCatching { geometry.reaches(resources, spec, Neo2612LegacyGeometryResources.modelId(model)) }.getOrDefault(false)
                }
                if (covered) result += id
            }
        }
        return result
    }

    private fun model(id: String): JsonObject? {
        val namespace = id.substringBefore(':', "minecraft"); val path = id.substringAfter(':')
        return roots.map { it.resolve("assets/$namespace/models/$path.json") }.firstOrNull { it.isRegularFile() }?.let(::json)
    }

    private fun modelId(raw: String) = if (':' in raw) raw else "minecraft:$raw"

    /** This mod's item models whose 26.1.2 model JSON bakes into a single quad collection, with the render_type 1.21.1 resolved through parents. */
    private fun itemModels(): Map<String, String> {
        val mod = modId ?: return emptyMap()
        val resources = resourceRoots()
        val builtins = Neo2612BuiltinModelLoaders()
        val result = sortedMapOf<String, String>()
        for (root in roots) {
            val folder = root.resolve("assets/$mod/models/item")
            if (!folder.isDirectory()) continue
            Files.walk(folder).use { files -> files.filter { it.isRegularFile() && it.extension == "json" }.toList() }.forEach { file ->
                val id = "$mod:item/" + folder.relativize(file).toString().replace('\\', '/').removeSuffix(".json")
                var current: String? = id
                var hint: String? = null
                var nearestLoader: Triple<String, String, JsonObject>? = null
                val overrides = model(id)?.get("overrides")?.let { it is JsonArray && it.isNotEmpty() } == true
                var depth = 0
                while (current != null && depth++ < 64) {
                    val content = model(current) ?: break
                    if (nearestLoader == null && "loader" in content) {
                        val raw = (content["loader"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::modelId).orEmpty()
                        nearestLoader = Triple(raw, current, content)
                    }
                    if (hint == null) content["render_type"]?.jsonPrimitive?.content?.let { hint = modelId(it) }
                    current = content["parent"]?.jsonPrimitive?.content?.let(::modelId)
                }
                if (nearestLoader != null) {
                    val (loaderId, ownerId, ownerContent) = nearestLoader
                    val baseObj = ownerContent["base"] as? JsonObject
                    val baseLoader = (baseObj?.get("loader") as? JsonPrimitive)
                        ?.takeIf { it.isString }?.content?.let(::modelId)
                    val perspectives = ownerContent["perspectives"] as? JsonObject
                    val native = loaderId == "neoforge:obj" ||
                        loaderId == "neoforge:empty" ||
                        loaderId == Neo2612BuiltinModelLoaders.ITEM_LAYERS ||
                        (loaderId == Neo2612BuiltinModelLoaders.SEPARATE_TRANSFORMS &&
                            baseObj != null &&
                            perspectives != null && perspectives.isNotEmpty() &&
                            (baseLoader == null || baseLoader in setOf("neoforge:obj", "neoforge:empty", Neo2612BuiltinModelLoaders.ITEM_LAYERS))) ||
                        (loaderId == Neo2612BuiltinModelLoaders.COMPOSITE &&
                            id !in hints &&
                            ownerId !in hints &&
                            builtins.compositeDifference(resources, ownerId, ownerContent) == null)
                    if (!native) return@forEach
                }
                result[id] = (hint?.let { HINTS[it] ?: "UNKNOWN" } ?: "") + if (overrides) ";overrides" else ""
            }
        }
        return result
    }

    /**
     * [customItemRenderers]: the block entity renderer family transports this mod's 1.21.1 item custom renderers
     * (LegacyClientItemExtensions), which LegacyBlockRenderer.render calls for a custom-renderer model.
     */
    fun needsBlockLayers(): Boolean = used && modId != null && registry

    fun generated(layers: Neo2612BlockLayers, colors: Boolean, customItemRenderers: Boolean = false, submissionBuffers: Boolean = false): Map<Path, String> {
        val render = "com.modporter.generated.$owner.v2612.client.render"
        // ENTITYBLOCK_ANIMATED states of this mod drawn in entity scenes through their items' custom renderers.
        val entityScenes = modId != null && customItemRenderers && layers.entityBlockAnimated
        val scenes = (if (!entityScenes) emptyMap() else mapOf(project.resolve("src/main/java/${render.replace('.', '/')}/LegacyEntityBlockModels.java") to
            template("LegacyEntityBlockModels").replace("@PACKAGE@", render).replace("@MODID@", requireNotNull(modId))
                .replace("@ENTITY_SCENE_FAMILIES@", layers.entitySceneFamilies.sorted().joinToString(", ") { "\"$it\"" }))) + compositeBuilder()
        cutoutRuntime = modId != null && (used && registry || layers.generated(project).isNotEmpty() || blockModelBuilderGenerated || linkedBlockGenerators)
        val cutout = if (!cutoutRuntime) emptyMap() else mapOf(
            project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyCutoutSprites.java") to template("LegacyCutoutSprites")
                .replace("@PACKAGE@", pkg).replace("@MODID@", requireNotNull(modId))
                .replace("@LEGACY_COPIES@", ((used && registry) || layers.usesNativeCutoutSprites).toString()),
            project.resolve("src/main/resources/assets/$modId/modporter/cutout-contract.json") to buildJsonObject {
                put("version", 1); put("runtime", "$pkg.LegacyCutoutSprites"); put("source", "$modId:modporter_cutout_copies")
            }.toString() + "\n")
        val flatView = if (legacyBlockConsumers.flatView()) mapOf(
            project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyFlatBlockView.java") to template("LegacyFlatBlockView").replace("@PACKAGE@", pkg)
        ) else emptyMap()
        if (!used) return scenes + cutout + flatView
        val output = linkedMapOf<Path, String>()
        output += scenes + cutout + flatView
        fun file(name: String) = project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java")
        val vanilla = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/vanilla-block-render-layers.json")).bufferedReader().use { it.readText() }
            .let { Json.parseToJsonElement(it).jsonObject }
        require(vanilla["from"]?.jsonPrimitive?.content == "neoforge@1.21.1" && vanilla["to"]?.jsonPrimitive?.content == "neoforge@26.1.2")
        val vanillaLayers = vanilla.getValue("layers").jsonObject.entries.joinToString(",\n        ") { (block, layer) -> "Map.entry(\"$block\", \"${layer.jsonPrimitive.content}\")" }
        val mod = modId
        // This mod's own 1.21.1 block layers come from the generated block layer hook, which exists for a mod with blocks.
        val own = if (mod == null || layers.generated(project).isEmpty()) "" else "\n        if (\"$mod\".equals(id.getNamespace())) {\n" +
            "            var layers = $render.LegacyBlockLayers.perQuadModelLayers(block, id.toString());\n" +
            "            return layers == null ? LegacyChunkRenderTypeSet.of(type($render.LegacyBlockLayers.layer(block, id.toString()).name()))\n" +
            "                : LegacyChunkRenderTypeSet.of(layers.stream().map(layer -> type(layer.name())).toList());\n        }"
        val runtime = (if (mod != null && registry) RUNTIME + MOD_RUNTIME else RUNTIME) + (if (geometry) GEOMETRY_RUNTIME else emptyList()) +
            (if (quads) QUAD_RUNTIME else emptyList()) +
            (if (simpleModel) listOf("LegacySimpleBakedModel") else emptyList()) +
            // The legacy composite (NeoForge 21.1 CompositeModel) reads composites whose children reach this mod's geometry or need legacy composite semantics.
            (if (mod != null && (loaders.isNotEmpty() || legacyComposites || forwardedLoaderReg)) listOf("LegacyGeometries", "LegacyCompositeModel") else emptyList()) +
            (if (mod != null && loaders.isNotEmpty() && parentModelUnits.isNotEmpty()) listOf("LegacyBlockModel") else emptyList())
        for (name in runtime) {
            // The legacy ModelBaker keeps its 1.21.1 simple name (its single-type import is rewritten).
            val fileName = if (name == "LegacyModelBaker") "ModelBaker" else name
            var text = template(name).replace("@PACKAGE@", pkg).replace("@RENDER_PACKAGE@", render).replace("@MODID@", mod ?: owner)
                .replace("@LEGACY_COPIES@", (used && registry).toString())
                .replace("@VANILLA_LAYERS@", vanillaLayers).replace("@OWN_LAYERS@", own)
            if (name == "LegacyRenderTypes") text = text.replace("@CUTOUT_PIPELINE@", cutoutPipeline ?: "RenderPipelines.CUTOUT_BLOCK")
            if (name == "LegacyBakedModels") text = text.replace("@ITEM_MODELS@", itemModels().entries.joinToString(",\n        ") { (id, hint) -> "\"$id\", \"$hint\"" })
            if (name == "LegacyGeometries") text = text.replace("@GEOMETRY_HINTS@", hints.entries.joinToString(",\n        ") { (id, hint) -> "\"$id\", \"$hint\"" })
                .replace("@GEOMETRY_DEPENDENCIES@", geometryDependencies.entries.joinToString(",\n        ") { (type, ids) -> "\"$type\", \"${ids.joinToString(" ")}\"" })
            if (name == "LegacyItemModelBridge") text = text
                .replace("@CUSTOM_RENDERER@", bridgeCustomRenderer(render, customItemRenderers))
                .replace("@ITEM_COLOR@", if (colors) "com.modporter.generated.$owner.v2612.client.LegacyItemVisuals.legacyColor(item, tint)" else "-1")
            if (name == "LegacyBlockRenderer") {
                val shapes = requireNotNull(javaClass.getResourceAsStream(SHAPES_RESOURCE)).bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
                require(shapes["from"]?.jsonPrimitive?.content == "neoforge@1.21.1" && shapes["to"]?.jsonPrimitive?.content == "neoforge@26.1.2")
                fun entries(key: String) = shapes.getValue(key).jsonObject.entries.joinToString(",\n        ") { (id, shape) -> "Map.entry(\"$id\", \"${shape.jsonPrimitive.content}\")" }
                text = text.replace("@VANILLA_SHAPES@", entries("shapes")).replace("@VANILLA_SHAPE_CLASSES@", entries("classes"))
                    .replace("@CUSTOM_ITEM_RENDERER@", customItemRenderer(render, customItemRenderers))
                    .replace("@NATIVE_ITEM_DRAW@", nativeItemDraw(render, submissionBuffers))
                    .replace("@ENTITY_BLOCK_ANIMATED_DRAW@", if (!entityScenes) "" else "if (\"$mod\".equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace())) {\n" +
                        "                $render.LegacyEntityBlockModels.renderByItem(state.getBlock(), poseStack, buffers, light, overlay);\n" +
                        "                return;\n            }")
                    .replace("@ITEM_COLOR@", if (colors) "com.modporter.generated.$owner.v2612.client.LegacyItemVisuals.legacyColor(item, tint)" else "-1")
            }
            output[file(fileName)] = text
        }
        if (mod != null && registry) {
            require(layers.generated(project).isNotEmpty()) { "Legacy baked models of $mod need the generated block layer hook (a block with a blockstate definition)" }
        }
        return output
    }

    /**
     * The native branch of LegacyBlockRenderer.render for an item this project does not own: the stack the model was
     * resolved for, the hand of the display context, and a migrated submission (Neo2612BlockEntityRenderers) are required.
     */
    private fun nativeItemDraw(render: String, transported: Boolean): String {
        val failure = "throw new IllegalStateException(\"1.21.1 ItemRenderer#render drew \" + stack + \" (not an item of this project) with a model \" +\n" +
            "                \"resolved for another stack, another hand than its display context's, or into buffers other than a migrated submission\");"
        if (!transported) return failure.replace("with a model \" +\n                \"resolved for another stack, another hand than its display context's, or into buffers other than a migrated submission",
            "outside a migrated submission, which this project has none of")
        return "if (nativeModel.stack == stack && leftHand == context.leftHand() && buffers instanceof $render.LegacyBlockEntityRenderer.Buffers submission) {\n" +
            "                nativeModel.state(context).submit(poseStack, submission.collector(), light, overlay, submission.outlineColor());\n" +
            "                return;\n" +
            "            }\n" +
            "            " + failure
    }

    /** The custom-renderer branch of LegacyBlockRenderer.render (1.21.1 ItemRenderer :154). */
    private fun customItemRenderer(render: String, transported: Boolean): String {
        val failure = "throw new IllegalStateException(\"1.21.1 ItemRenderer#render drew \" + stack + \" with the vanilla item renderer \" +\n" +
            "            \"(BlockEntityWithoutLevelRenderer), which has no transport in this port\");"
        if (!transported) return failure
        return "if (net.neoforged.neoforge.client.extensions.common.IClientItemExtensions.of(stack) instanceof $render.LegacyClientItemExtensions extensions) {\n" +
            "            $render.LegacyItemStackRenderer renderer = extensions.getCustomRenderer();\n" +
            "            if (renderer != null) {\n" +
            "                renderer.renderByItem(stack, context, poseStack, buffers, light, overlay);\n" +
            "                return;\n" +
            "            }\n" +
            "        }\n" +
            "        " + failure
    }

    /** The custom-renderer branch of LegacyItemModelBridge.update (1.21.1 ItemRenderer :154). */
    private fun bridgeCustomRenderer(render: String, transported: Boolean): String {
        if (!transported) {
            return "throw new IllegalStateException(\"1.21.1 baked model \" + transformed.getClass().getName() + \" of \" + item + \" is a custom renderer; \" +\n" +
                "            \"this port generates no legacy item renderer transport for it\");"
        }
        return "if (net.neoforged.neoforge.client.extensions.common.IClientItemExtensions.of(item) instanceof $render.LegacyClientItemExtensions extensions\n" +
            "                && extensions.getCustomRenderer() != null) {\n" +
            "            ItemStackRenderState.LayerRenderState layer = output.newLayer();\n" +
            "            layer.setUsesBlockLight(resolved.usesBlockLight());\n" +
            "            layer.setParticleMaterial(new Material.Baked(resolved.getParticleIcon(), false));\n" +
            "            layer.setItemTransform(transform);\n" +
            "            $render.LegacyItemRendererModel.setupLayer(layer, item, displayContext);\n" +
            "            return;\n" +
            "        }\n" +
            "        throw new IllegalStateException(\"1.21.1 baked model \" + transformed.getClass().getName() + \" of \" + item + \" is a custom renderer, \" +\n" +
            "            \"and the item has no migrated custom renderer (LegacyClientItemExtensions)\");"
    }

    /**
     * The NeoForge 21.1 composite loader builder of the project's data generators (CompositeModelBuilder, renamed by
     * api-types.json): it writes the 1.21.1 composite JSON with the loader the resource rewrite gives that JSON, which
     * needs this mod's 1.21.1 geometry loader ids.
     */
    private val compositeBuilderUsed = units.any { unit ->
        !linkedGenerators(unit) && (unit.imports.any { !it.isAsterisk && it.nameAsString == COMPOSITE_BUILDER } ||
            unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == COMPOSITE_BUILDER.substringAfterLast('.') && qualified(it) == COMPOSITE_BUILDER })
    }.also { used -> require(!used || modId != null) { "The 1.21.1 composite model builder needs a literal owning mod_id for its generated data generator package" } }

    /**
     * Whether the datagen family generates its BlockModelBuilder, whose customLoader names CompositeModelBuilder: the condition
     * of Neo2612Datagen#plan (a unit importing a block state generator type of the NeoForge 21.1 generators package, or a
     * wildcard of that package or one of its subpackages) over the same source units.
     */
    private val blockModelBuilderGenerated = units.any { unit ->
        !linkedGenerators(unit) && unit.imports.any { imported -> imported.nameAsString.startsWith(GENERATORS) &&
            (imported.isAsterisk || imported.nameAsString.removePrefix("$GENERATORS.").substringBefore('.') in BLOCK_STATE_GENERATORS) }
    }
    private val linkedBlockGenerators = units.any { linkedGenerators(it) }

    /**
     * The generated composite builder: for the project's own use of the 1.21.1 builder, and for the generated BlockModelBuilder,
     * which refers to it in customLoader. Without the project naming the builder no code can create one (the API type deltas
     * rename every reference to it), so that customLoader branch is unreachable and the composite's legacy loader id only needs to
     * be a valid id of this port's owner.
     */
    private fun compositeBuilder(): Map<Path, String> {
        if (!compositeBuilderUsed && !blockModelBuilderGenerated) return emptyMap()
        val id = Neo2612Datagen().modId(project)
        val datagen = "com.modporter.generated.$id.v2612.datagen"
        return mapOf(project.resolve("src/main/java/${datagen.replace('.', '/')}/CompositeModelBuilder.java") to template("CompositeModelBuilder")
            .replace("@PACKAGE@", datagen).replace("@MODID@", if (compositeBuilderUsed) requireNotNull(modId) else modId ?: id)
            .replace("@LEGACY_LOADERS@", loaders.joinToString(", ") { "\"$it\"" }))
    }

    /** The blocks atlas source type of the generated LegacyCutoutSprites, which [Neo2612CutoutAtlas] adds to the atlas definition. */
    private fun isModelBakeryScope(access: FieldAccessExpr, unit: CompilationUnit): Boolean {
        val fieldOwner = runCatching { access.resolve() }.getOrNull()?.takeIf { it.isField }
            ?.asField()?.declaringType()?.qualifiedName
        if (fieldOwner == MODEL_BAKERY) return true
        val sc = access.scope.toString()
        if (sc == MODEL_BAKERY) return true
        return sc == "ModelBakery" && (
            unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == MODEL_BAKERY } ||
                unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == "net.minecraft.client.resources.model" } ||
                unit.packageDeclaration.orElse(null)?.nameAsString == "net.minecraft.client.resources.model"
            )
    }

    private var cutoutRuntime = false
    val cutoutSource: String? get() = modId?.takeIf { cutoutRuntime }?.let { "$it:modporter_cutout_copies" }
}
