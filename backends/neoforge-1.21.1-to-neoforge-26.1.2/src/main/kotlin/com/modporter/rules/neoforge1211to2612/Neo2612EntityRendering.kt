package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.resolution.types.ResolvedType
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * 1.21.1 entity models, entity renderers and render layers on 26.1.2.
 *
 * The 1.21.1 model, renderer and layer classes that source code names become generated legacy
 * classes with the 1.21.1 contract (api-types.json type deltas, outside mixin units). A legacy
 * renderer is a 26.1.2 extract/submit renderer whose state keeps the live entity: the client loop
 * ticks before it extracts a frame and submits that frame before the next tick, so the source
 * render body still reads the entity 1.21.1 rendered. The living render path, layers and models
 * keep their 1.21.1 arithmetic and order.
 *
 * A legacy living or mob renderer is the 26.1.2 LivingEntityRenderer/MobRenderer itself (so
 * RenderLivingEvent, render state modifiers and AddLayers apply); it keeps the 1.21.1 computation
 * only where the mod's model, animation code or hooks cannot run on the 26.1.2 code, and its 26.1.2
 * model slot holds a handle of the legacy model, so source getModel() calls become legacyModel().
 *
 * This family binds what a type delta cannot: the dispatcher camera orientation inside a legacy
 * render body, ModelPart.copyFrom, getModel(), the static isEntityUpsideDown, the trident arm pose,
 * item rendering inside legacy bodies, the removed entity culling members, bakes of 1.21.1 vanilla
 * layers whose models have a generated legacy class, the provider context of the legacy armor layer, the wearer that
 * 1.21.1 armour hooks received (LegacyArmorWearer, for the armour family),
 * the humanoid layers a source humanoid renderer adds again or removes, and the 1.21.1 layers that
 * AddLayers adds to 26.1.2 vanilla renderers (Neo2612LegacyVanillaLayers). It fails closed when
 * a legacy renderer or layer would bind a model without a legacy transport, when a source model
 * extends a 1.21.1 vanilla entity model without one, when source code names a 1.21.1 vanilla layer
 * without one or implements IArmPoseTransformer, when a source renderer extends a 1.21.1
 * vanilla renderer without one, when code outside a mixin types the vanilla instances a mixin hands out
 * as a renamed type, when the armor layer would draw project armor materials without equipment assets,
 * when a humanoid head item scale has no 26.1.2 transform, when a legacy render
 * body would run outside its own submission (direct render calls, dispatcher rendering, a super
 * render with another entity, partial tick or buffers), when a renderer overrides the removed name
 * tag draw or getModel(), and when a noCulling access has no source field.
 */
class Neo2612EntityRendering(private val project: Path, units: List<CompilationUnit>, private val types: TypeSolver,
                             /** Generated mixins of the project (the legacy boats' BoatSplitFix mixin, the legacy saddle mixins). */
                             private val mixins: Neo2612GeneratedMixins? = null,
                             /** The resolved 1.21.1 modules: library client contracts (Curios) are keyed by their coordinates. */
                             modules: List<com.modporter.platforms.neoforge.ResolvedSourceModule> = emptyList(),
                             private val blockCameraOrientations: Set<MethodCallExpr> = emptySet(),
                             private val nativeAvatarModelClaims: Set<Node> = emptySet(),
                             private val nativeAvatarModelUnit: (CompilationUnit) -> Boolean = { false },
                             linkedLibraries: List<Pair<List<String>, Path>> = emptyList()) {
    companion object {
        const val DISPATCHER = "net.minecraft.client.renderer.entity.EntityRenderDispatcher"
        const val MODEL_PART = "net.minecraft.client.model.geom.ModelPart"
        const val PART_POSE = "net.minecraft.client.model.geom.PartPose"
        private val POSE_FIELDS = setOf("x", "y", "z", "xRot", "yRot", "zRot")
        const val ENTITY_RENDERER = "net.minecraft.client.renderer.entity.EntityRenderer"
        const val RENDER_LAYER = "net.minecraft.client.renderer.entity.layers.RenderLayer"
        const val HIERARCHICAL_MODEL = "net.minecraft.client.model.HierarchicalModel"
        private const val MULTI_BUFFER_SOURCE = "net.minecraft.client.renderer.MultiBufferSource"
        private const val POSE_STACK = "com.mojang.blaze3d.vertex.PoseStack"
        private const val ITEM_RENDERER = "net.minecraft.client.renderer.entity.ItemRenderer"
        /**
         * Public 1.21.1 ItemRenderer methods; inside a legacy body the 8- and 10-argument renderStatic have a target
         * contract, and getFoilBuffer/getFoilBufferDirect are api-types.json deltas to the 26.1.2 foil buffer.
         * renderQuadList is the legacy baked model family's consumer (Neo2612BakedModels, LegacyBlockRenderer).
         */
        private val ITEM_RENDERER_METHODS = mapOf("getItemModelShaper" to setOf(0), "renderModelLists" to setOf(6), "render" to setOf(8),
            "getArmorFoilBuffer" to setOf(3), "getCompassFoilBuffer" to setOf(3), "getModel" to setOf(4),
            "renderStatic" to setOf(8, 10), "getBlockEntityRenderer" to setOf(0))
        private val FOIL_BUFFERS = setOf("getFoilBuffer", "getFoilBufferDirect")
        /** 1.21.1 ItemRenderer.getArmorFoilBuffer(MultiBufferSource, RenderType, boolean): LegacyEntityItemRenderer.getArmorFoilBuffer. */
        private val ARMOR_FOIL_BUFFER = listOf(MULTI_BUFFER_SOURCE, "net.minecraft.client.renderer.RenderType", "boolean")
        private const val IN_HAND_RENDERER = "net.minecraft.client.renderer.ItemInHandRenderer"
        private val ITEM_RENDERER_OWNERS = setOf("net.minecraft.client.Minecraft", "net.minecraft.client.renderer.entity.EntityRendererProvider.Context")
        private val RENDER_STATIC = listOf("net.minecraft.world.item.ItemStack", "net.minecraft.world.item.ItemDisplayContext", "int", "int",
            POSE_STACK, MULTI_BUFFER_SOURCE, "net.minecraft.world.level.Level", "int")
        private val RENDER_STATIC_HELD = listOf("net.minecraft.world.entity.LivingEntity", "net.minecraft.world.item.ItemStack",
            "net.minecraft.world.item.ItemDisplayContext", "boolean", POSE_STACK, MULTI_BUFFER_SOURCE, "net.minecraft.world.level.Level", "int", "int", "int")
        /** 1.21.1 model bases with a generated legacy class (api-types.json type deltas). */
        val MODELS = linkedMapOf(
            "net.minecraft.client.model.Model" to "LegacyModel",
            "net.minecraft.client.model.EntityModel" to "LegacyEntityModel",
            HIERARCHICAL_MODEL to "LegacyHierarchicalModel",
            "net.minecraft.client.model.ListModel" to "LegacyListModel",
            "net.minecraft.client.model.AgeableListModel" to "LegacyAgeableListModel",
            "net.minecraft.client.model.QuadrupedModel" to "LegacyQuadrupedModel") + VANILLA_MODELS
        /**
         * Concrete 1.21.1 vanilla models a mod renderer instantiates or extends: their 1.21.1 meshes and animations are
         * generated only for a project naming them (26.1.2 replaced them with render-state models of other meshes).
         */
        private val VANILLA_MODELS: Map<String, String> get() = linkedMapOf(
            "net.minecraft.client.model.PigModel" to "LegacyPigModel",
            "net.minecraft.client.model.CowModel" to "LegacyCowModel",
            "net.minecraft.client.model.SlimeModel" to "LegacySlimeModel",
            "net.minecraft.client.model.SilverfishModel" to "LegacySilverfishModel",
            "net.minecraft.client.model.CodModel" to "LegacyCodModel",
            "net.minecraft.client.model.RabbitModel" to "LegacyRabbitModel",
            HUMANOID_MODEL to "LegacyHumanoidModel",
            "net.minecraft.client.model.SheepModel" to "LegacySheepModel",
            "net.minecraft.client.model.SheepFurModel" to "LegacySheepFurModel",
            "net.minecraft.client.model.AbstractZombieModel" to "LegacyAbstractZombieModel",
            "net.minecraft.client.model.ZombieModel" to "LegacyZombieModel",
            "net.minecraft.client.model.SkeletonModel" to "LegacySkeletonModel",
            "net.minecraft.client.model.HumanoidArmorModel" to "LegacyHumanoidArmorModel",
            "net.minecraft.client.model.IronGolemModel" to "LegacyIronGolemModel",
            "net.minecraft.client.model.SpiderModel" to "LegacySpiderModel",
            "net.minecraft.client.model.PlayerModel" to "LegacyPlayerModel",
            "net.minecraft.client.model.BoatModel" to "LegacyBoatModel",
            "net.minecraft.client.model.ChestBoatModel" to "LegacyChestBoatModel",
            "net.minecraft.client.model.ArmorStandArmorModel" to "LegacyArmorStandArmorModel",
            "net.minecraft.client.model.ArmorStandModel" to "LegacyArmorStandModel",
            "net.minecraft.client.model.VillagerModel" to "LegacyVillagerModel")
        /**
         * Concrete 1.21.1 vanilla renderers and layers with a generated 1.21.1-exact legacy class, generated for a project
         * naming them: 26.1.2 replaced them with render-state classes of other models (SheepFurLayer is the 26.1.2
         * SheepWoolLayer of the 26.1.2 sheep mesh, HumanoidArmorLayer draws 26.1.2 armor models).
         */
        private val VANILLA_RENDERERS: Map<String, String> get() = linkedMapOf(
            "net.minecraft.client.renderer.entity.SheepRenderer" to "LegacySheepRenderer",
            "net.minecraft.client.renderer.entity.SpiderRenderer" to "LegacySpiderRenderer",
            "net.minecraft.client.renderer.entity.FallingBlockRenderer" to "LegacyFallingBlockRenderer",
            "net.minecraft.client.renderer.entity.layers.SpiderEyesLayer" to "LegacySpiderEyesLayer",
            "net.minecraft.client.renderer.entity.layers.SheepFurLayer" to "LegacySheepFurLayer",
            "net.minecraft.client.renderer.entity.layers.SlimeOuterLayer" to "LegacySlimeOuterLayer",
            HUMANOID_ARMOR_LAYER to "LegacyHumanoidArmorLayer",
            "net.minecraft.client.renderer.entity.layers.StuckInBodyLayer" to "LegacyStuckInBodyLayer",
            Neo2612LegacyBoats.BOAT_RENDERER to "LegacyBoatRenderer",
            Neo2612LegacySaddles.SADDLE_LAYER to "LegacySaddleLayer")
        private const val HUMANOID_ARMOR_LAYER = "net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer"
        /** The 1.21.1 vanilla layer definitions a generated vanilla renderer or layer bakes itself (as 1.21.1 baked them). */
        private val RENDERER_LAYERS = mapOf("LegacySheepRenderer" to listOf("SHEEP", "SHEEP_FUR"), "LegacySheepFurLayer" to listOf("SHEEP_FUR"),
            "LegacySlimeOuterLayer" to listOf("SLIME_OUTER"), "LegacySpiderRenderer" to listOf("SPIDER", "CAVE_SPIDER"))
        const val HUMANOID_MODEL = "net.minecraft.client.model.HumanoidModel"
        const val HUMANOID_MOB_RENDERER = "net.minecraft.client.renderer.entity.HumanoidMobRenderer"
        private const val ARMED_MODEL = "net.minecraft.client.model.ArmedModel"
        private const val HEADED_MODEL = "net.minecraft.client.model.HeadedModel"
        /** 1.21.1 model helpers with a generated legacy class: generated for a project naming them, as the vanilla models. */
        private val MODEL_SUPPORT: Map<String, String> get() = linkedMapOf(
            ARMED_MODEL to "LegacyArmedModel",
            "net.minecraft.client.model.AnimationUtils" to "LegacyAnimationUtils",
            "net.minecraft.client.model.WaterPatchModel" to "LegacyWaterPatchModel",
            "net.minecraft.client.model.VillagerHeadModel" to "LegacyVillagerHeadModel")
        /** Generated classes another generated class names (closed transitively). */
        private val TEMPLATE_DEPENDENCIES = mapOf(
            "LegacyHumanoidModel" to listOf("LegacyArmedModel", "LegacyAnimationUtils", "LegacyArmorModelAdapter"),
            "LegacyAbstractZombieModel" to listOf("LegacyHumanoidModel"),
            "LegacyZombieModel" to listOf("LegacyAbstractZombieModel"),
            "LegacySkeletonModel" to listOf("LegacyHumanoidModel"),
            "LegacyHumanoidArmorModel" to listOf("LegacyHumanoidModel"),
            "LegacyPlayerModel" to listOf("LegacyHumanoidModel"),
            "LegacyVanillaLayers" to listOf("LegacyPlayerModel", "LegacyArmorStandModel", "LegacyZombieModel", "LegacySkeletonModel",
                "LegacyZombieVillagerModel", "LegacyPiglinModel", "LegacyAdditionalHumanoidModels"),
            "LegacyZombieVillagerModel" to listOf("LegacyHumanoidModel"),
            "LegacyPiglinModel" to listOf("LegacyPlayerModel"),
            "LegacyCurioRenderer" to listOf("LegacyVanillaLayers", "LegacyHumanoidModel"),
            "LegacyCuriosRendererRegistry" to listOf("LegacyCurioRenderer", "LegacyVanillaLayers"),
            "LegacyArmorStandModel" to listOf("LegacyArmorStandArmorModel"),
            "LegacyArmorStandArmorModel" to listOf("LegacyHumanoidModel"),
            "LegacyRenderEvents" to listOf("LegacyVanillaLayers", "LegacyHumanoidModel"),
            "LegacySheepRenderer" to listOf("LegacySheepModel", "LegacySheepFurLayer"),
            "LegacySheepFurLayer" to listOf("LegacySheepModel", "LegacySheepFurModel"),
            "LegacySlimeOuterLayer" to listOf("LegacySlimeModel"),
            "LegacySpiderRenderer" to listOf("LegacySpiderModel", "LegacySpiderEyesLayer"),
            "LegacyVillagerProfessionLayer" to listOf("LegacyVillagerHeadModel"),
            "LegacyItemInHandLayer" to listOf("LegacyArmedModel"),
            "LegacyVillagerModel" to listOf("LegacyVillagerHeadModel"),
            "LegacySpiderEyesLayer" to listOf("LegacySpiderModel"),
            "LegacyHumanoidArmorLayer" to listOf("LegacyHumanoidModel", "LegacyArmorWearer"),
            "LegacyStuckInBodyLayer" to listOf("LegacyPlayerModel"),
            "LegacyBoatModel" to listOf("LegacyWaterPatchModel"),
            "LegacyChestBoatModel" to listOf("LegacyBoatModel"),
            "LegacyBoatRenderer" to listOf("LegacyBoatModel", "LegacyChestBoatModel", "LegacyWaterPatchModel"))

        /**
         * Gives the single local of a declaration [type]. The type delta has already renamed the declared type by replacement,
         * and the lexical printer drops the declarator when a local's type is replaced a second time, so the declaration is
         * replaced whole by a fresh one with its modifiers, annotations and initializer.
         */
        fun retypeLocal(declarator: com.github.javaparser.ast.body.VariableDeclarator, type: ClassOrInterfaceType) {
            val old = declarator.parentNode.orElse(null) as? VariableDeclarationExpr
            check(old != null && old.variables.size == 1) { "A retyped local must be the only variable of its declaration: $declarator" }
            val initializer = declarator.initializer.orElse(null)
            val fresh = VariableDeclarationExpr(type, declarator.nameAsString)
            fresh.setModifiers(old.modifiers)
            fresh.setAnnotations(old.annotations)
            check(old.replace(fresh)) { "The declaration of $declarator cannot be replaced" }
            if (initializer != null) fresh.getVariable(0).setInitializer(initializer)
        }

        private fun withDependencies(names: Collection<String>): List<String> {
            val result = linkedSetOf<String>()
            fun add(name: String) {
                if (result.add(name)) TEMPLATE_DEPENDENCIES[name].orEmpty().forEach(::add)
            }
            names.forEach(::add)
            return result.toList()
        }
        private const val LAYERS_PACKAGE = "net.minecraft.client.renderer.entity.layers."
        private const val ARM_POSE_TRANSFORMER = "net.neoforged.neoforge.client.IArmPoseTransformer"
        private const val MODEL_LAYERS = "net.minecraft.client.model.geom.ModelLayers"
        const val LAYER_NOTES = "Vanilla entity model layers"
        const val DISPATCHER_NOTES = "Dispatcher renderers"
        const val ITEM_NOTES = "Legacy entity item rendering"
        const val RENDERER_NOTES = "Legacy renderer values"
        private const val DEFORMATION = "net.minecraft.client.model.geom.builders.CubeDeformation"
        private const val LAYER_DEFINITION = "net.minecraft.client.model.geom.builders.LayerDefinition"
        /** 1.21.1 LayerDefinitions L121: the 64x64 humanoid layer. */
        private val HUMANOID_LAYER = "LegacyHumanoidModel" to "$LAYER_DEFINITION.create(@C@.createMesh($DEFORMATION.NONE, 0.0F), 64, 64)"
        /** 1.21.1 LayerDefinitions L116-124: 64x32 armor layers of deformation 1.0 (outer), 1.02 (piglin outer) and 0.5 (inner). */
        private fun armorLayer(deformation: String) = "LegacyHumanoidArmorModel" to
            "$LAYER_DEFINITION.create(@C@.createBodyLayer(new $DEFORMATION($deformation)), 64, 32)"
        private val OUTER_ARMOR = armorLayer("1.0F")
        private val PIGLIN_OUTER_ARMOR = armorLayer("1.02F")
        private val INNER_ARMOR = armorLayer("0.5F")
        /** 1.21.1 LayerDefinitions L137: the skeleton layer. */
        private val SKELETON_LAYER = "LegacySkeletonModel" to "@C@.createBodyLayer()"
        /**
         * 1.21.1 vanilla layers of the models above, as 1.21.1 LayerDefinitions.createRoots built them (COD L167,
         * COW L129/L173, MOOSHROOM L221, PIG L227, PIG_SADDLE L228, RABBIT L249, SLIME L263, SLIME_OUTER L264, SHEEP
         * L252, SHEEP_FUR L253, the humanoid, armor and skeleton layers L154-L312). The 26.1.2 layers of these names
         * hold 26.1.2 meshes (a 64x64 cow, a rabbit regrouped under body and head, armor sets of other parts) or are
         * gone, so a 1.21.1 source baking one gets the 1.21.1 mesh from the legacy model's own factory ({@code @C@}).
         */
        private val LEGACY_LAYERS = mapOf(
            "COD" to ("LegacyCodModel" to "@C@.createBodyLayer()"),
            "COW" to ("LegacyCowModel" to "@C@.createBodyLayer()"),
            "MOOSHROOM" to ("LegacyCowModel" to "@C@.createBodyLayer()"),
            "PIG" to ("LegacyPigModel" to "@C@.createBodyLayer($DEFORMATION.NONE)"),
            "PIG_SADDLE" to ("LegacyPigModel" to "@C@.createBodyLayer(new $DEFORMATION(0.5F))"),
            "RABBIT" to ("LegacyRabbitModel" to "@C@.createBodyLayer()"),
            "SLIME" to ("LegacySlimeModel" to "@C@.createInnerBodyLayer()"),
            "SLIME_OUTER" to ("LegacySlimeModel" to "@C@.createOuterBodyLayer()"),
            "SILVERFISH" to ("LegacySilverfishModel" to "@C@.createBodyLayer()"),
            "IRON_GOLEM" to ("LegacyIronGolemModel" to "@C@.createBodyLayer()"),
            "SHEEP" to ("LegacySheepModel" to "@C@.createBodyLayer()"),
            "SHEEP_FUR" to ("LegacySheepFurModel" to "@C@.createFurLayer()"),
            "SPIDER" to ("LegacySpiderModel" to "@C@.createSpiderBodyLayer()"), "CAVE_SPIDER" to ("LegacySpiderModel" to "@C@.createSpiderBodyLayer()"),
            "ZOMBIE" to HUMANOID_LAYER, "HUSK" to HUMANOID_LAYER, "GIANT" to HUMANOID_LAYER,
            // 1.21.1 LayerDefinitions L237/L241: the 64x64 player layers (26.1.2 nests the overlay parts and has no ears or cloak).
            "PLAYER" to ("LegacyPlayerModel" to "$LAYER_DEFINITION.create(@C@.createMesh($DEFORMATION.NONE, false), 64, 64)"),
            "PLAYER_SLIM" to ("LegacyPlayerModel" to "$LAYER_DEFINITION.create(@C@.createMesh($DEFORMATION.NONE, true), 64, 64)"),
            "SKELETON" to SKELETON_LAYER, "STRAY" to SKELETON_LAYER, "WITHER_SKELETON" to SKELETON_LAYER,
            "STRAY_OUTER_LAYER" to ("LegacyHumanoidModel" to "$LAYER_DEFINITION.create(@C@.createMesh(new $DEFORMATION(0.25F), 0.0F), 64, 32)"),
            "BOGGED_OUTER_LAYER" to ("LegacyHumanoidModel" to "$LAYER_DEFINITION.create(@C@.createMesh(new $DEFORMATION(0.2F), 0.0F), 64, 32)"),
            "BOGGED_INNER_ARMOR" to INNER_ARMOR, "BOGGED_OUTER_ARMOR" to OUTER_ARMOR,
            "DROWNED_INNER_ARMOR" to INNER_ARMOR, "DROWNED_OUTER_ARMOR" to INNER_ARMOR,
            "GIANT_INNER_ARMOR" to INNER_ARMOR, "GIANT_OUTER_ARMOR" to OUTER_ARMOR,
            "HUSK_INNER_ARMOR" to INNER_ARMOR, "HUSK_OUTER_ARMOR" to OUTER_ARMOR,
            "PIGLIN_INNER_ARMOR" to INNER_ARMOR, "PIGLIN_OUTER_ARMOR" to PIGLIN_OUTER_ARMOR,
            "PIGLIN_BRUTE_INNER_ARMOR" to INNER_ARMOR, "PIGLIN_BRUTE_OUTER_ARMOR" to PIGLIN_OUTER_ARMOR,
            "PLAYER_INNER_ARMOR" to INNER_ARMOR, "PLAYER_OUTER_ARMOR" to OUTER_ARMOR,
            "PLAYER_SLIM_INNER_ARMOR" to INNER_ARMOR, "PLAYER_SLIM_OUTER_ARMOR" to OUTER_ARMOR,
            "SKELETON_INNER_ARMOR" to INNER_ARMOR, "SKELETON_OUTER_ARMOR" to OUTER_ARMOR,
            "STRAY_INNER_ARMOR" to INNER_ARMOR, "STRAY_OUTER_ARMOR" to OUTER_ARMOR,
            "WITHER_SKELETON_INNER_ARMOR" to INNER_ARMOR, "WITHER_SKELETON_OUTER_ARMOR" to OUTER_ARMOR,
            "ZOMBIE_INNER_ARMOR" to INNER_ARMOR, "ZOMBIE_OUTER_ARMOR" to OUTER_ARMOR,
            "ZOMBIFIED_PIGLIN_INNER_ARMOR" to INNER_ARMOR, "ZOMBIFIED_PIGLIN_OUTER_ARMOR" to PIGLIN_OUTER_ARMOR,
            "ARMOR_STAND_INNER_ARMOR" to ("LegacyArmorStandArmorModel" to "@C@.createBodyLayer(new $DEFORMATION(0.5F))"),
            "ARMOR_STAND_OUTER_ARMOR" to ("LegacyArmorStandArmorModel" to "@C@.createBodyLayer(new $DEFORMATION(1.0F))"),
            "VILLAGER" to ("LegacyVillagerModel" to "$LAYER_DEFINITION.create(@C@.createBodyModel(), 64, 64)"),
            "WANDERING_TRADER" to ("LegacyVillagerModel" to "$LAYER_DEFINITION.create(@C@.createBodyModel(), 64, 64)"))
        const val LIVING_RENDERER = "net.minecraft.client.renderer.entity.LivingEntityRenderer"
        const val RENDER_LAYER_PARENT = "net.minecraft.client.renderer.entity.RenderLayerParent"
        const val ENTITY = "net.minecraft.world.entity.Entity"
        const val ANIMATION_STATE = "net.minecraft.world.entity.AnimationState"
        const val ARM_POSE = "net.minecraft.client.model.HumanoidModel.ArmPose"
        /** 1.21.1 renderer and layer bases with a generated legacy class (api-types.json type deltas). */
        val RENDERERS = linkedMapOf(
            ENTITY_RENDERER to "LegacyEntityRenderer",
            LIVING_RENDERER to "LegacyLivingEntityRenderer",
            "net.minecraft.client.renderer.entity.MobRenderer" to "LegacyMobRenderer",
            "net.minecraft.client.renderer.entity.ArrowRenderer" to "LegacyArrowRenderer",
            RENDER_LAYER_PARENT to "LegacyRenderLayerParent",
            RENDER_LAYER to "LegacyRenderLayer",
            "net.minecraft.client.renderer.entity.layers.EyesLayer" to "LegacyEyesLayer",
            HUMANOID_MOB_RENDERER to "LegacyHumanoidMobRenderer")
        /** Legacy renderer and layer types whose second type argument is the entity model. */
        private val MODEL_ARGUMENT = RENDERERS.keys - ENTITY_RENDERER - "net.minecraft.client.renderer.entity.ArrowRenderer"
        private val MODEL_TEMPLATES = listOf("LegacyModel", "LegacyEntityModel", "LegacyHierarchicalModel", "LegacyListModel",
            "LegacyAgeableListModel", "LegacyQuadrupedModel", "LegacyModelParts", "LegacyKeyframeAnimations")
        private val RENDERER_TEMPLATES = listOf("LegacyEntityBuffers", "LegacySubmissions", "LegacyEntityRenderer", "LegacyLivingState",
            "LegacyModelHandle", "LegacyLivingValues", "LegacyRenderLayerParent", "LegacyRenderLayer", "LegacyEyesLayer", "LegacyArrowRenderer")
        /** Generated living renderers: one template, each extending its 26.1.2 counterpart. */
        private val LIVING_RENDERERS = mapOf("LegacyLivingEntityRenderer" to ("LivingEntityRenderer" to "LivingEntity"),
            "LegacyMobRenderer" to ("MobRenderer" to "Mob"))
        /** Template line the humanoid mob renderer replaces with its 1.21.1 head-item-scale constructor. */
        private val CONSTRUCTORS = Regex("[ \\t]*// @CONSTRUCTORS@\\r?\\n")
        private val HUMANOID_CONSTRUCTORS = """
            |    /** The 1.21.1 head item scale: 26.1.2 carries a horizontal one (CustomHeadLayer.Transforms); the port proves the arguments. */
            |    public LegacyHumanoidMobRenderer(EntityRendererProvider.Context context, M model, float shadowRadius, float scaleX, float scaleY, float scaleZ) {
            |        this(context, new LegacyHumanoidModelHandle<>(model), model, shadowRadius, LegacyHumanoidModelHandle.headTransforms(scaleX, scaleY, scaleZ));
            |    }
            |
            |    private LegacyHumanoidMobRenderer(EntityRendererProvider.Context context, LegacyHumanoidModelHandle<T> handle, M model, float shadowRadius,
            |                                      net.minecraft.client.renderer.entity.layers.CustomHeadLayer.Transforms transforms) {
            |        super(context, handle, handle, shadowRadius, transforms);
            |        this.model = model;
            |        this.getModel().bind(this::replayPose);
            |    }
            |""".trimMargin() + "\n"
        private val RENDER = listOf("float", "float", POSE_STACK, MULTI_BUFFER_SOURCE, "int")
        /** Types this family binds besides its api-types.json deltas, for the pass's textual gate. */
        val names = listOf(DISPATCHER, MODEL_PART, PART_POSE, "net.minecraft.client.model.HumanoidModel",
            "$ENTITY.noCulling", "$ENTITY.getBoundingBoxForCulling")

        /** A unit declaring a mixin keeps the 1.21.1 vanilla types it targets: they stay vanilla classes on 26.1.2. */
        fun isMixinUnit(unit: CompilationUnit): Boolean = unit.types.any { type ->
            type.annotations.any { annotation ->
                annotation.nameAsString == "org.spongepowered.asm.mixin.Mixin" || annotation.nameAsString == "Mixin" &&
                    unit.imports.any { !it.isStatic && (it.nameAsString == "org.spongepowered.asm.mixin.Mixin" ||
                        it.isAsterisk && it.nameAsString == "org.spongepowered.asm.mixin") }
            }
        }
    }

    private val modId by lazy { Neo2612Datagen().modId(project) }
    private val pkg by lazy { "com.modporter.generated.$modId.v2612.client.entity" }
    private val entityPkg by lazy { "com.modporter.generated.$modId.v2612.entity" }
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val failures = IdentityHashMap<CompilationUnit, String>()
    private val sourceUnits = units
    private val sourceTypes = units.flatMap { unit -> unit.findAll(ClassOrInterfaceDeclaration::class.java) }
        .mapNotNull { it.fullyQualifiedName.orElse(null) }.toSet()
    private val declarations = units.flatMap { unit -> unit.findAll(ClassOrInterfaceDeclaration::class.java) }
        .mapNotNull { declaration -> declaration.fullyQualifiedName.orElse(null)?.let { it to declaration } }.toMap()
    private var models = false
    private var renderers = false
    private var items = false
    private var animations = false
    private var culling = false
    private var humanoidRenderers = false
    private var wearer = false
    private val nativePoseUnits = java.util.Collections.newSetFromMap(IdentityHashMap<CompilationUnit, Boolean>())
    fun ownsNativePoseModel(unit: CompilationUnit) = unit in nativePoseUnits
    /** A 1.21.1 dispatcher render inside a legacy render body: the generated LegacyEntityDispatcher. */
    private var dispatches = false
    private val vanillaModels = linkedSetOf<String>()
    private val vanillaRenderers = linkedSetOf<String>()
    /** Mixin interfaces this project casts legacy instances to, implemented on their generated legacy class. */
    private val implementedAccessors = linkedMapOf<String, Any>()
    private val layerNotes = mutableListOf<Pair<CompilationUnit, String>>()
    /**
     * Nodes another family re-expresses whole (the armour family's layered armour drawing, Neo2612ArmorMaterials#layeredClaims):
     * their types and mixin-interface casts are not bound here, since that family writes their 26.1.2 form itself.
     */
    private val claimedNodes = java.util.Collections.newSetFromMap(IdentityHashMap<com.github.javaparser.ast.Node, Boolean>())
    private val avatarClaims = java.util.Collections.newSetFromMap(IdentityHashMap<com.github.javaparser.ast.Node, Boolean>())
    private val avatarPatternTests = java.util.Collections.newSetFromMap(IdentityHashMap<InstanceOfExpr, Boolean>())
    private var playerRenderHelpersUsed = false
    private val claimableUnits = units
    /** A Curios renderer may store its own HumanoidModel instance constructed from a layer part. */
    /** Claims [nodes] and binds their units again (this family bound every unit when it was built, before the claiming family existed). */
    fun claim(nodes: Collection<com.github.javaparser.ast.Node>) {
        if (nodes.isEmpty()) return
        claimedNodes += nodes
        val cullingWriters = cullingFieldOwners(claimableUnits)
        for (unit in claimableUnits.filter { unit -> nodes.any { it.findCompilationUnit().orElse(null) === unit } }) {
            failures.remove(unit)
            actions.remove(unit)
            try {
                bindPoses(unit)
                bindCulling(unit, cullingWriters)
                if (isMixinUnit(unit)) bindHumanoidArmPoseMixins(unit) else bind(unit)
            } catch (failure: IllegalArgumentException) {
                failures[unit] = failure.message ?: failure.toString()
            }
        }
    }
    private fun claimed(node: com.github.javaparser.ast.Node) = generateSequence(node) { it.parentNode.orElse(null) }.any { it in claimedNodes || it in avatarClaims }
    /** Family-renamed vanilla types a mixin of this project hands out as its own 26.1.2 instance ((X) (Object) this). */
    private val mixinInstances: Map<String, String> = units.filter(::isMixinUnit).flatMap { unit ->
        unit.findAll(CastExpr::class.java).filter { cast ->
            val inner = (cast.expression as? EnclosedExpr)?.inner ?: cast.expression
            inner is ThisExpr || inner is CastExpr && inner.expression.let { (it as? EnclosedExpr)?.inner ?: it } is ThisExpr
        }.mapNotNull { cast ->
            val name = runCatching { cast.type.resolve().takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName }.getOrNull()
            name?.takeIf { it in MODELS || it in RENDERERS || it in VANILLA_RENDERERS }?.let { it to "${unit.types.firstOrNull()?.nameAsString ?: "?"}: $cast" }
        }
    }.toMap()
    /** Mixin interfaces (accessors, invokers) of this project targeting a family-renamed vanilla type, by interface. */
    private val mixinInterfaces: Map<String, String> = units.filter(::isMixinUnit).flatMap { unit ->
        unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { it.isInterface }.mapNotNull { declaration ->
            val mixin = declaration.annotations.firstOrNull { it.nameAsString == "Mixin" || it.nameAsString == "org.spongepowered.asm.mixin.Mixin" }
                ?: return@mapNotNull null
            val target = mixin.findAll(ClassExpr::class.java).mapNotNull { runCatching { it.type.resolve().asReferenceType().qualifiedName }.getOrNull() }
                .firstOrNull { it in MODELS || it in RENDERERS || it in VANILLA_RENDERERS } ?: return@mapNotNull null
            declaration.fullyQualifiedName.orElse(null)?.let { it to target }
        }
    }.toMap()
    private val mixinInterfaceDeclarations = units.filter(::isMixinUnit).flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
        .filter { it.isInterface }.mapNotNull { declaration -> declaration.fullyQualifiedName.orElse(null)?.let { it to declaration } }.toMap()

    /** A mixin interface implemented on the generated legacy class: the class and the member implementations. */
    private class AccessorImplementation(val generated: String, val members: List<String>)

    /**
     * Mixin interfaces of family-renamed vanilla types whose methods are plain @Accessor getters/setters and @Invoker calls
     * of members the generated legacy class declares itself (its 1.21.1 copy of the vanilla member: same name, same type,
     * a setter only for a non-final field). Such an interface is implemented on the legacy class too; any other is a reason.
     */
    private val accessorImplementations: Map<String, Any> by lazy {
        mixinInterfaces.mapValues { (name, target) -> runCatching { implementAccessor(mixinInterfaceDeclarations.getValue(name), target) }
            .getOrElse { failure -> failure.message ?: failure.toString() } }
    }

    private fun templateSource(generated: String): String {
        val template = if (generated in LIVING_RENDERERS || generated == "LegacyHumanoidMobRenderer") "LegacyLivingRenderer" else generated
        return requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$template.java.template")) { "no template $template" }
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg).replace("@ENTITY_PACKAGE@", entityPkg).replace("@CLASS@", generated)
            .replace("@SUPER@", "Object").replace("@ENTITY@", "Object")
    }

    private fun implementAccessor(declaration: ClassOrInterfaceDeclaration, target: String): AccessorImplementation {
        val generated = (MODELS + RENDERERS + VANILLA_RENDERERS).getValue(target)
        val parser = com.github.javaparser.JavaParser(com.github.javaparser.ParserConfiguration()
            .setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21))
        val legacy = parser.parse(templateSource(generated)).result.orElseThrow().findAll(ClassOrInterfaceDeclaration::class.java)
            .first { it.nameAsString == generated }
        fun simple(type: Type) = type.toString().replace(Regex("\\b[a-z][\\w]*\\."), "")
        fun value(method: MethodDeclaration, annotation: String) = method.getAnnotationByName(annotation).orElse(null)?.let { found ->
            ((found as? SingleMemberAnnotationExpr)?.memberValue as? StringLiteralExpr)?.asString()
                ?: throw IllegalArgumentException("@$annotation without an explicit member name: ${method.declarationAsString}")
        }
        val members = declaration.methods.map { method ->
            require(!method.isStatic && !method.isDefault && method.body.isEmpty) { "${method.nameAsString} is not an abstract accessor method" }
            val field = value(method, "Accessor")
            val invoked = value(method, "Invoker")
            when {
                field != null -> {
                    val inheritedFloat = generated == "LegacyEntityRenderer" && field in setOf("shadowRadius", "shadowStrength")
                    val declared = legacy.getFieldByName(field).orElse(null)
                    require(declared != null || inheritedFloat) {
                        "$generated does not declare a 1.21.1 copy of the field $field (@Accessor ${method.nameAsString})"
                    }
                    val type = declared?.elementType ?: com.github.javaparser.ast.type.PrimitiveType.floatType()
                    val finalField = declared?.isFinal ?: false
                    if (method.parameters.isEmpty()) {
                        require(simple(method.type) == simple(type)) { "@Accessor ${method.nameAsString} returns ${method.type}, $generated.$field is $type" }
                        "@Override public $type ${method.nameAsString}() { return this.$field; }"
                    } else {
                        require(method.parameters.size == 1 && method.type.isVoidType && simple(method.getParameter(0).type) == simple(type) && !finalField) {
                            "@Accessor ${method.nameAsString} is no setter of the non-final $generated.$field ($type)" }
                        "@Override public void ${method.nameAsString}($type value) { this.$field = value; }"
                    }
                }
                invoked != null -> {
                    val callee = legacy.getMethodsByName(invoked).singleOrNull { candidate ->
                        !candidate.isStatic && candidate.parameters.size == method.parameters.size && simple(candidate.type) == simple(method.type) &&
                            candidate.parameters.zip(method.parameters).all { (a, b) -> simple(a.type) == simple(b.type) }
                    } ?: throw IllegalArgumentException("$generated does not declare a 1.21.1 copy of the method $invoked (@Invoker ${method.nameAsString})")
                    val parameters = callee.parameters.joinToString { "${it.type} ${it.nameAsString}" }
                    val arguments = callee.parameters.joinToString { it.nameAsString }
                    "@Override public ${callee.type} ${method.nameAsString}($parameters) { ${if (callee.type.isVoidType) "" else "return "}this.$invoked($arguments); }"
                }
                else -> throw IllegalArgumentException("${method.nameAsString} is neither a plain @Accessor nor an @Invoker")
            }
        }
        return AccessorImplementation(generated, members)
    }

    /** One note per vanilla layer bake re-pointed at its 1.21.1 definition, located by [fileOf]. */
    fun notes(fileOf: (CompilationUnit) -> String): List<com.modporter.core.pipeline.ReportNote> =
        layerNotes.map { (unit, text) -> com.modporter.core.pipeline.ReportNote(LAYER_NOTES, fileOf(unit) + text) } + boats.notes(fileOf) +
            saddles.notes(fileOf) + vanillaLayers.notes(fileOf) + curios.notes(fileOf) + firstPerson.notes(fileOf) + renderEvents.notes(fileOf) + factoryValues.notes(fileOf) +
            dispatcherNotes.filter { (unit, _) -> unit !in failures }.map { (unit, text) -> com.modporter.core.pipeline.ReportNote(DISPATCHER_NOTES, fileOf(unit) + text) } +
            itemNotes.filter { (unit, _) -> unit !in failures }.map { (unit, text) -> com.modporter.core.pipeline.ReportNote(ITEM_NOTES, fileOf(unit) + text) } +
            rendererNotes.filter { (unit, _) -> unit !in failures }.map { (unit, text) -> com.modporter.core.pipeline.ReportNote(RENDERER_NOTES, fileOf(unit) + text) }

    /** Report notes of dispatcher renderer living tests (bindDispatcherLivingTests). */
    private val dispatcherNotes = mutableListOf<Pair<CompilationUnit, String>>()
    /** Report notes of legacy item rendering transports (bindInHandFields). */
    private val itemNotes = mutableListOf<Pair<CompilationUnit, String>>()
    /** Report notes of legacy renderer values: project renderer lookups and renderer renders in render event bodies. */
    private val rendererNotes = mutableListOf<Pair<CompilationUnit, String>>()
    /** 1.21.1 ItemRenderer.getArmorFoilBuffer calls of legacy bodies, bound to LegacyEntityItemRenderer.getArmorFoilBuffer. */
    private val armorFoilCalls = java.util.Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())

    /** Whether a source living renderer overrides the 1.21.1 getModel() (a call of it could then have effects). */
    private val sourceGetModel = units.any { unit -> unit.findAll(MethodDeclaration::class.java).any { method ->
        method.nameAsString == "getModel" && method.parameters.isEmpty() && !method.isStatic &&
            method.findAncestor(ClassOrInterfaceDeclaration::class.java).map { owner ->
                runCatching { owner.resolve().getAllAncestors().any { it.qualifiedName == LIVING_RENDERER } }.getOrDefault(true) }.orElse(false)
    } }

    /**
     * 1.21.1 `EntityRenderer<...> r = dispatcher.getRenderer(entity)` used only as the condition `r instanceof LivingEntityRenderer`
     * of an if statement and, in its then-branch, as `((LivingEntityRenderer<...>) r).getModel()` handed to a source method
     * none of whose implementations reads that parameter. The 26.1.2 dispatcher answers 26.1.2 renderers, which are living
     * renderers exactly for the entity types 1.21.1 drew with one (the vanilla EntityRenderers registrations of both versions
     * agree on every type both have; a project living renderer is a 26.1.2 living renderer), and the model value is never read
     * (getModel() is a plain getter, no source renderer overrides it): r becomes the 26.1.2 renderer, the test the 26.1.2
     * LivingEntityRenderer, and the argument null. Any other use leaves the site to the gates below.
     */
    private data class LinkedModelLibrary(val basePackage: String, val legacyEntityModels: Set<String>)

    private val linkedModelLibrary: LinkedModelLibrary? = discoverLinkedModelLibrary(units, linkedLibraries)
    /** Shared LegacyModel / LegacyEntityModel package of a linked ported library whose entity models this project extends or names. */
    val sharedModelBasePackage: String? = linkedModelLibrary?.basePackage
    private val linkedLegacyEntityModels: Set<String> = linkedModelLibrary?.legacyEntityModels.orEmpty()
    private val modelBasePkg: String get() = sharedModelBasePackage ?: pkg

    private fun discoverLinkedModelLibrary(
        units: List<CompilationUnit>,
        linkedLibraries: List<Pair<List<String>, Path>>
    ): LinkedModelLibrary? {
        if (linkedLibraries.isEmpty()) return null
        val entityModelEntryRegex = Regex("""^(com/modporter/generated/[a-z][a-z0-9_]{1,63}/v2612/client/entity)/LegacyEntityModel\.class$""")
        val matched = mutableListOf<LinkedModelLibrary>()
        for ((prefixes, jar) in linkedLibraries) {
            if (!java.nio.file.Files.isRegularFile(jar)) continue
            val candidate = runCatching {
                java.util.zip.ZipFile(jar.toFile()).use { zip ->
                    val entries = zip.entries().asSequence().toList()
                    val baseInternal = entries.mapNotNull { entityModelEntryRegex.matchEntire(it.name)?.groupValues?.get(1) }.singleOrNull()
                        ?: return@use null
                    if (zip.getEntry("$baseInternal/LegacyModel.class") == null) return@use null
                    val basePkg = baseInternal.replace('/', '.')
                    val targetSuper = "$basePkg.LegacyEntityModel"
                    val superMap = HashMap<String, String>()
                    for (entry in entries) {
                        if (!entry.name.endsWith(".class") || '$' in entry.name) continue
                        val qn = entry.name.removeSuffix(".class").replace('/', '.')
                        if (prefixes.isNotEmpty() && prefixes.none { qn.startsWith(it) }) continue
                        zip.getInputStream(entry).use { input ->
                            val cf = javassist.bytecode.ClassFile(java.io.DataInputStream(input))
                            cf.superclass?.let { superMap[qn] = it }
                        }
                    }
                    val legacyModels = HashSet<String>()
                    fun reachesLegacyEntityModel(qn: String): Boolean {
                        if (qn == targetSuper || qn in legacyModels) return true
                        val visited = HashSet<String>()
                        var cur: String? = qn
                        while (cur != null && visited.add(cur)) {
                            val sup = superMap[cur] ?: return false
                            if (sup == targetSuper || sup in legacyModels) {
                                legacyModels += visited
                                return true
                            }
                            cur = sup
                        }
                        return false
                    }
                    for (qn in superMap.keys) reachesLegacyEntityModel(qn)
                    if (legacyModels.isEmpty()) return@use null
                    val simpleNames = legacyModels.map { it.substringAfterLast('.') }.toSet()
                    val referenced = units.any { unit ->
                        unit.imports.any { !it.isStatic && (it.nameAsString in legacyModels || (it.isAsterisk && legacyModels.any { m -> m.startsWith(it.nameAsString + ".") })) } ||
                            unit.findAll(ClassOrInterfaceType::class.java).any { t ->
                                t.nameAsString in simpleNames &&
                                    runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull() in legacyModels
                            }
                    }
                    if (referenced) LinkedModelLibrary(basePkg, legacyModels) else null
                }
            }.getOrNull()
            if (candidate != null) matched += candidate
        }
        val distinct = matched.distinctBy { it.basePackage }
        require(distinct.size <= 1) {
            "Conflicting linked ported libraries export LegacyEntityModel base classes: ${distinct.joinToString { it.basePackage }}"
        }
        return distinct.singleOrNull()
    }

    private fun bindDispatcherLivingTests(unit: CompilationUnit, unitActions: MutableList<() -> Unit>) {
        val nativeHumanoidParts = setOf("head", "hat", "body", "rightArm", "leftArm", "rightLeg", "leftLeg")
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getRenderer" || call.arguments.size != 1 || owner(call, setOf(DISPATCHER)) != DISPATCHER) continue
            val declarator = call.parentNode.orElse(null) as? com.github.javaparser.ast.body.VariableDeclarator ?: continue
            if (declarator.initializer.orElse(null) !== call || sourceGetModel) continue
            val method = call.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null) ?: continue
            val uses = method.findAll(NameExpr::class.java).filter { it.nameAsString == declarator.nameAsString }
            if (uses.any { use -> runCatching { (use.resolve() as? com.github.javaparser.resolution.declarations.AssociableToAST)?.toAst()?.orElse(null) }
                    .getOrNull().let { it !== declarator && it !== declarator.parentNode.orElse(null) } }) continue
            fun isGuardedLiving(node: Node): Boolean {
                fun isLivingCheck(expr: Expression): Boolean = when (expr) {
                    is EnclosedExpr -> isLivingCheck(expr.inner)
                    is InstanceOfExpr -> (expr.expression as? NameExpr)?.nameAsString == declarator.nameAsString && livingRenderer(expr.type)
                    is BinaryExpr -> expr.operator == BinaryExpr.Operator.AND && (isLivingCheck(expr.left) || isLivingCheck(expr.right))
                    else -> false
                }
                return generateSequence(node) { it.parentNode.orElse(null) }.zipWithNext().any { (child, parent) ->
                    (parent is com.github.javaparser.ast.stmt.IfStmt && parent.thenStmt === child && isLivingCheck(parent.condition)) ||
                        (parent is BinaryExpr && parent.operator == BinaryExpr.Operator.AND && parent.right === child && isLivingCheck(parent.left))
                }
            }
            val tests = mutableListOf<InstanceOfExpr>()
            val livingCasts = mutableListOf<CastExpr>()
            val unreadModels = mutableListOf<Pair<MethodCallExpr, Parameter>>()
            val nullCheckedModelLocals = mutableListOf<com.github.javaparser.ast.body.VariableDeclarator>()
            val nativeHumanoidTests = mutableListOf<InstanceOfExpr>()
            val nativeHumanoidCasts = mutableListOf<CastExpr>()
            val nativeModelCalls = mutableListOf<MethodCallExpr>()
            val legacyModelCalls = mutableListOf<MethodCallExpr>()
            val all = uses.all { use ->
                val parent = use.parentNode.orElse(null)
                if (parent is InstanceOfExpr && parent.expression === use && !parent.pattern.isPresent && livingRenderer(parent.type)) {
                    val host = parent.parentNode.orElse(null)
                    if ((host is com.github.javaparser.ast.stmt.IfStmt && host.condition === parent) ||
                        (host is BinaryExpr && host.operator == BinaryExpr.Operator.AND && host.left === parent)) {
                        tests += parent
                        return@all true
                    }
                }
                val cast = parent as? CastExpr
                val getModel = (cast?.parentNode?.orElse(null) as? EnclosedExpr)?.parentNode?.orElse(null) as? MethodCallExpr
                if (getModel == null || getModel.nameAsString != "getModel" || getModel.arguments.isNotEmpty() ||
                    cast!!.expression !== use || !livingRenderer(cast.type) || !isGuardedLiving(getModel)) {
                    return@all false
                }
                val gmParent = getModel.parentNode.orElse(null)
                // Case 1: passed to a method parameter that no implementation reads.
                if (gmParent is MethodCallExpr) {
                    val parameter = unreadParameter(gmParent, gmParent.arguments.indexOfFirst { it === getModel })
                    if (parameter != null) {
                        unreadModels += getModel to parameter
                        return@all true
                    }
                }
                // Case 2: assigned to a local EntityModel only tested for null/non-null.
                if (gmParent is AssignExpr && gmParent.value === getModel && gmParent.operator == AssignExpr.Operator.ASSIGN && gmParent.target is NameExpr) {
                    val targetName = gmParent.target.asNameExpr().nameAsString
                    val localDecl = method.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                        .singleOrNull { it.nameAsString == targetName }
                    val localType = localDecl?.let { runCatching { it.type.resolve().asReferenceType().qualifiedName }.getOrNull() }
                    val localUses = if (localDecl != null) method.findAll(NameExpr::class.java).filter { it.nameAsString == targetName } else emptyList()
                    val onlyNullChecks = localDecl != null && localType == "net.minecraft.client.model.EntityModel" &&
                        localDecl.initializer.map { it is NullLiteralExpr }.orElse(true) &&
                        localUses.all { lu ->
                            val lp = lu.parentNode.orElse(null)
                            lp === gmParent || (lp is BinaryExpr &&
                                (lp.operator == BinaryExpr.Operator.EQUALS || lp.operator == BinaryExpr.Operator.NOT_EQUALS) &&
                                (lp.left is NullLiteralExpr || lp.right is NullLiteralExpr))
                        }
                    if (onlyNullChecks) {
                        livingCasts += cast
                        nativeModelCalls += getModel
                        if (localDecl!! !in nullCheckedModelLocals) nullCheckedModelLocals += localDecl
                        return@all true
                    }
                }
                // Case 3: tested against HumanoidModel / cast to HumanoidModel solely to read native ModelPart fields.
                if (gmParent is InstanceOfExpr && gmParent.expression === getModel && !gmParent.pattern.isPresent &&
                    runCatching { gmParent.type.resolve().asReferenceType().qualifiedName }.getOrNull() == HUMANOID_MODEL) {
                    livingCasts += cast
                    nativeModelCalls += getModel
                    nativeHumanoidTests += gmParent
                    return@all true
                }
                if (gmParent is CastExpr && gmParent.expression === getModel &&
                    runCatching { gmParent.type.resolve().asReferenceType().qualifiedName }.getOrNull() == HUMANOID_MODEL) {
                    val partAccess = (gmParent.parentNode.orElse(null) as? EnclosedExpr)?.parentNode?.orElse(null) as? FieldAccessExpr
                    if (partAccess != null && partAccess.nameAsString in nativeHumanoidParts) {
                        livingCasts += cast
                        nativeModelCalls += getModel
                        nativeHumanoidCasts += gmParent
                        return@all true
                    }
                }
                // Case 4: tested against a proven legacy entity model (project or linked-library model).
                if (gmParent is InstanceOfExpr && gmParent.expression === getModel) {
                    val tested = runCatching { gmParent.type.resolve() }.getOrNull()
                    if (tested != null && isLegacyModelType(tested)) {
                        livingCasts += cast
                        legacyModelCalls += getModel
                        return@all true
                    }
                }
                false
            }
            if (!all || tests.isEmpty()) continue
            val isLegacyMode = legacyModelCalls.isNotEmpty()
            if (isLegacyMode && (unreadModels.isNotEmpty() || nullCheckedModelLocals.isNotEmpty() || nativeHumanoidTests.isNotEmpty() || nativeHumanoidCasts.isNotEmpty())) {
                continue
            }
            renderers = true
            claimedNodes += declarator.type
            claimedNodes += call
            tests.forEach { claimedNodes += it.type }
            livingCasts.forEach { claimedNodes += it.type }
            unreadModels.forEach { claimedNodes += it.first }
            nullCheckedModelLocals.forEach { claimedNodes += it.type }
            nativeHumanoidTests.forEach { claimedNodes += it.type }
            nativeHumanoidCasts.forEach { claimedNodes += it.type }
            nativeModelCalls.forEach { claimedNodes += it }
            legacyModelCalls.forEach { claimedNodes += it }
            dispatcherNotes += unit to (":${call.begin.map { it.line }.orElse(0)}: `${declarator.nameAsString}` is the 26.1.2 dispatcher renderer" +
                when {
                    isLegacyMode -> ", tested against LegacyLivingEntityRenderer and read through legacyModel()"
                    nativeHumanoidTests.isNotEmpty() || nativeHumanoidCasts.isNotEmpty() -> ", tested against 26.1.2 LivingEntityRenderer and native HumanoidModel parts"
                    nullCheckedModelLocals.isNotEmpty() -> ", tested against 26.1.2 LivingEntityRenderer for non-null model presence"
                    else -> ", tested against the 26.1.2 LivingEntityRenderer (living exactly for the entity types 1.21.1 drew with a living renderer), and the model it handed to ${unreadModels.joinToString { "`${(it.first.parentNode.get() as MethodCallExpr).nameAsString}`" }.ifEmpty { "no method" }}, which no implementation reads, is null"
                })
            unitActions += {
                retypeLocal(declarator, StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.renderer.entity.EntityRenderer<?, ?>"))
                val targetLiving = if (isLegacyMode) "$pkg.LegacyLivingEntityRenderer<?, ?>" else "net.minecraft.client.renderer.entity.LivingEntityRenderer<?, ?, ?>"
                tests.forEach { it.setType(StaticJavaParser.parseClassOrInterfaceType(targetLiving)) }
                livingCasts.forEach { it.setType(StaticJavaParser.parseClassOrInterfaceType(targetLiving)) }
                // The method has no other overload of its arity (unreadParameter): a plain null selects it.
                unreadModels.forEach { (getModel, _) -> getModel.replace(NullLiteralExpr()) }
                nullCheckedModelLocals.forEach { retypeLocal(it, StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.model.EntityModel<?>")) }
                nativeHumanoidTests.forEach { it.setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.model.HumanoidModel<?>")) }
                nativeHumanoidCasts.forEach { it.setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.model.HumanoidModel<?>")) }
                legacyModelCalls.forEach { it.setName("legacyModel") }
            }
        }
    }

    private fun livingRenderer(type: Type) =
        runCatching { type.resolve().takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName }.getOrNull() == LIVING_RENDERER

    /**
     * The parameter at [index] of the source method [call] invokes when no implementation of it reads that parameter: the
     * method of an enum and its constant bodies' overrides, or a static, private or final method (no other override exists).
     */
    private fun unreadParameter(call: MethodCallExpr, index: Int): Parameter? {
        if (index < 0) return null
        val declaration = runCatching { (Neo2612Resolution.method(call, types) as? com.github.javaparser.resolution.declarations.AssociableToAST)
            ?.toAst()?.orElse(null) as? MethodDeclaration }.getOrNull() ?: return null
        val owner = declaration.parentNode.orElse(null)
        val overloads = (owner as? com.github.javaparser.ast.body.TypeDeclaration<*>)?.methods
            ?.count { it.nameAsString == declaration.nameAsString && it.parameters.size == declaration.parameters.size }
        if (overloads != 1 || declaration.getParameter(index).type.isPrimitiveType) return null
        val implementations = when {
            owner is com.github.javaparser.ast.body.EnumDeclaration -> listOf(declaration) + owner.entries.flatMap { entry ->
                entry.classBody.filterIsInstance<MethodDeclaration>().filter { it.nameAsString == declaration.nameAsString &&
                    it.parameters.size == declaration.parameters.size } }
            declaration.isStatic || declaration.isPrivate || declaration.isFinal ||
                (owner as? ClassOrInterfaceDeclaration)?.let { it.isFinal && !it.isInterface } == true -> listOf(declaration)
            else -> return null
        }
        val unread = implementations.all { implementation ->
            val name = implementation.getParameter(index).nameAsString
            implementation.body.map { body -> body.findAll(NameExpr::class.java).none { it.nameAsString == name } }.orElse(true)
        }
        return if (unread) declaration.getParameter(index) else null
    }

    /**
     * Source fields and methods whose declared type mentions PartPose. In 1.21.1 a PartPose value only comes from
     * PartPose itself, ModelPart.storePose/getInitialPose, or such a source member, so a unit naming none of them
     * holds no PartPose value and its x/y/z field reads are not pose reads.
     */
    private val poseHolders = units.flatMap { unit ->
        unit.findAll(com.github.javaparser.ast.body.FieldDeclaration::class.java).filter { it.elementType.toString().contains("PartPose") }
            .flatMap { field -> field.variables.map { it.nameAsString } } +
            unit.findAll(MethodDeclaration::class.java).filter { it.type.toString().contains("PartPose") }.map { it.nameAsString } +
            unit.findAll(com.github.javaparser.ast.body.RecordDeclaration::class.java).flatMap { record ->
                record.parameters.filter { it.type.toString().contains("PartPose") }.map { it.nameAsString } }
    }.toSet() + setOf("PartPose", "storePose", "getInitialPose")

    /** Legacy armor layer sites per unit; the armour family's worn materials must have their equipment assets. */
    private val armorSites = IdentityHashMap<CompilationUnit, MutableList<String>>()
    private var armorMissing: List<String>? = null

    /**
     * The armour family's materials that project armour items wear and the equipment asset planned for each
     * (assets/<ns>/equipment/<path>.json of the 1.21.1 armor_material registry id): the legacy armor layer draws worn
     * armor through those assets, so a worn material without one fails its armor layer sites.
     */
    fun armour(worn: Set<String>, assets: Map<String, Path>, babyArmor: String? = null) {
        armorMissing = worn.filter { it !in assets }
        youngOriginal = babyArmor?.let { "if (original instanceof $it.Young young) {\n            return young.adult();\n        }" } ?: ""
    }

    /**
     * The armour family's young-wearer original (its generated LegacyBabyArmor.Young, which folds the 1.21.1 young transform
     * into an adult armour model), unwrapped by LegacyArmorModelAdapter to the adult model it poses.
     */
    private var youngOriginal = ""

    /**
     * The generated LegacyArmorWearer, whose static current() answers the living entity of the running living render (or
     * null outside one): the wearer a 1.21.1 IClientItemExtensions armour hook received, which the 26.1.2 hooks no longer
     * pass. The armour family's ported hooks read it; asking for it generates the class.
     */
    fun armorWearer(): String {
        wearer = true
        return "$pkg.LegacyArmorWearer"
    }

    private var livingRootHead: Pair<String, String>? = null
    private var livingRootBeforeModel: Pair<String, String>? = null

    /** The source base-render HEAD callback also runs when a legacy override explicitly calls this base body. */
    fun livingRenderHead(callbackInterface: String, method: String) {
        val callback = callbackInterface to method
        require(livingRootHead == null || livingRootHead == callback) { "Several living render HEAD callback contracts disagree" }
        livingRootHead = callback
        armorWearer()
    }

    /** The source pre-model-render callback also runs right before model.renderToBuffer in LegacyLivingRenderer. */
    fun livingRenderBeforeModel(callbackInterface: String, method: String) {
        val callback = callbackInterface to method
        require(livingRootBeforeModel == null || livingRootBeforeModel == callback) { "Several living render pre-model callback contracts disagree" }
        livingRootBeforeModel = callback
        armorWearer()
    }

    /** 1.21.1 boats: the legacy boat classes, the Boat.Type extension and their bindings (outside and inside mixins). */
    private val boats = Neo2612LegacyBoats(project, units, types, { entityPkg }, { modId }, mixins)

    /** 1.21.1 saddles: LegacySaddleable, its saddle mixins, saddled tests of any entity and saddle layer textures and bakes. */
    private val saddles = Neo2612LegacySaddles(project, units, types, { entityPkg }, mixins)

    /** 1.21.1 layers that AddLayers adds to 26.1.2 vanilla renderers: the LegacyVanillaLayers adapter and its sites. */
    /** Project mixins on the 1.21.1 first-person hand path, retargeted to the 26.1.2 one (their Curios calls bind in the contract below). */
    private val firstPerson = Neo2612FirstPersonHands(units, types, { pkg }) { name -> playerModelAccessor(name) }
    /** A pattern consumed or diagnosed whole by the legacy-saddle family. */
    fun ownsPattern(test: InstanceOfExpr): Boolean = test in avatarPatternTests || saddles.ownsPattern(test) ||
        renderEvents.ownsModelSwapPattern(test) ||
        (test.findAncestor(MethodDeclaration::class.java).orElse(null)?.nameAsString == "registerOn" &&
            (legacyBacktankLayer.retargetsPattern(test) || legacyHatLayer?.retargetsPattern(test) == true))
    /** A model-view pattern proved safe for the api-types pass's existing deferred type retarget. */
    fun retargetsPattern(test: InstanceOfExpr): Boolean = renderEvents.ownsVisibilityPattern(test) ||
        firstPerson.retargetsPattern(test) ||
        legacyBacktankLayer.retargetsPattern(test) || legacyHatLayer?.retargetsPattern(test) == true ||
        retargetsLegacyModelPattern(test)

    private fun retargetsLegacyModelPattern(test: InstanceOfExpr): Boolean {
        if (!test.pattern.isPresent) return false
        val target = runCatching { test.type.resolve() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType() ?: return false
        val targetName = target.qualifiedName
        val isLegacyModelTarget = targetName in MODELS || targetName in linkedLegacyEntityModels || run {
            var current: ResolvedReferenceTypeDeclaration? = target.typeDeclaration.orElse(null)
            while (current != null && current.qualifiedName in sourceTypes) {
                val c = current
                val sup = runCatching { c.asClass().superClass.orElse(null) }.getOrNull() ?: break
                if (sup.qualifiedName in MODELS || sup.qualifiedName in linkedLegacyEntityModels) return@run true
                current = sup.typeDeclaration.orElse(null)
            }
            current?.qualifiedName in linkedLegacyEntityModels
        }
        if (!isLegacyModelTarget) return false
        val expr = test.expression
        if (expr is MethodCallExpr && expr.nameAsString == "getModel" && expr.arguments.isEmpty()) {
            val scope = expr.scope.orElse(null)
            if ((scope == null || scope is ThisExpr || scope is SuperExpr) && insideLegacyRenderMethod(expr)) return true
            val ownerType = scope?.let { runCatching { Neo2612Resolution.type(it, types) }.getOrNull() }
                ?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
            if (ownerType != null && (ownerType == RENDER_LAYER_PARENT || ownerType in sourceTypes)) return true
        }
        val exprType = runCatching { Neo2612Resolution.type(expr, types) }.getOrNull() ?: return false
        return isLegacyModelType(exprType)
    }

    private fun isLegacyModelType(type: ResolvedType): Boolean = when {
        type.isTypeVariable -> type.asTypeParameter().bounds.any { isLegacyModelType(it.type) }
        type.isWildcard -> type.asWildcard().let { it.isExtends && isLegacyModelType(it.boundedType) }
        type.isReferenceType -> {
            val name = type.asReferenceType().qualifiedName
            if (name in MODELS || name == ARMED_MODEL || name == HEADED_MODEL || name in linkedLegacyEntityModels) true
            else {
                var current: ResolvedReferenceTypeDeclaration? = type.asReferenceType().typeDeclaration.orElse(null)
                while (current != null && current.qualifiedName in sourceTypes) {
                    val c = current
                    val sup = runCatching { c.asClass().superClass.orElse(null) }.getOrNull() ?: break
                    if (sup.qualifiedName in MODELS || sup.qualifiedName in linkedLegacyEntityModels) break
                    current = sup.typeDeclaration.orElse(null)
                }
                val supName = current?.let { runCatching { it.asClass().superClass.orElse(null)?.qualifiedName }.getOrNull() }
                current?.qualifiedName in linkedLegacyEntityModels || (supName != null && (supName in MODELS || supName in linkedLegacyEntityModels))
            }
        }
        else -> false
    }

    /** Ensures LegacySubmissions / LegacyEntityBuffers / LegacyEntityRenderer are emitted (e.g., for BER dispatch). */
    fun requireSubmissions() {
        renderers = true
    }

    fun patternOperandRewrites(unit: CompilationUnit): Map<InstanceOfExpr, String> = renderEvents.patternOperandRewrites(unit)

    fun retiresLegacyHatAccessor(unit: CompilationUnit): Boolean = legacyHatLayer?.retires(unit) == true
    /** The Curios client renderer API on its Curios 15 transport, when the project's Curios coordinates have a contract. */
    private val curios = Neo2612CuriosClientContracts(units, types, modules, { pkg }, firstPerson::retargets)

    private val shadowHelpers: ShadowHelpers by lazy { detectShadowHelpers(claimableUnits) }
    private class ShadowHelpers(
        val params: Map<String, Set<Int>>,
        val claims: Set<com.github.javaparser.ast.Node>,
        val actions: Map<CompilationUnit, List<() -> Unit>>
    )
    private fun isShadowMixinInterface(accessorFqn: String): Boolean {
        if (mixinInterfaces[accessorFqn] != ENTITY_RENDERER) return false
        val decl = mixinInterfaceDeclarations[accessorFqn] ?: return false
        return decl.methods.isNotEmpty() && decl.methods.all { method ->
            val ann = method.getAnnotationByName("Accessor").orElse(null) as? SingleMemberAnnotationExpr
            val fieldName = (ann?.memberValue as? StringLiteralExpr)?.asString()
            fieldName in setOf("shadowRadius", "shadowStrength")
        }
    }
    private fun detectShadowHelpers(units: List<CompilationUnit>): ShadowHelpers {
        val params = mutableMapOf<String, MutableSet<Int>>()
        val claims = java.util.Collections.newSetFromMap(IdentityHashMap<com.github.javaparser.ast.Node, Boolean>())
        val helperActions = mutableMapOf<CompilationUnit, MutableList<() -> Unit>>()
        for (unit in units) {
            if (isMixinUnit(unit)) continue
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                if (!method.isStatic || method.body.isEmpty) continue
                val body = method.body.get()
                val sig = runCatching { method.resolve().qualifiedSignature }.getOrNull() ?: continue
                for ((idx, param) in method.parameters.withIndex()) {
                    val pType = param.type as? ClassOrInterfaceType ?: continue
                    val pFqn = runCatching { pType.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
                    if (pFqn != ENTITY_RENDERER) continue
                    val shadowed = body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                        .any { it.nameAsString == param.nameAsString }
                    if (shadowed) continue
                    val uses = body.findAll(NameExpr::class.java).filter { it.nameAsString == param.nameAsString }
                    if (uses.isEmpty()) continue
                    val casts = mutableListOf<CastExpr>()
                    val allShadowCasts = uses.all { use ->
                        val unwrapped = generateSequence<Expression>(use) { e ->
                            (e.parentNode.orElse(null) as? EnclosedExpr)?.takeIf { it.inner === e }
                        }.last()
                        val cast = unwrapped.parentNode.orElse(null) as? CastExpr ?: return@all false
                        if (cast.expression !== unwrapped) return@all false
                        val accessorFqn = runCatching { cast.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                            ?: return@all false
                        if (!isShadowMixinInterface(accessorFqn)) return@all false
                        casts += cast
                        true
                    }
                    if (!allShadowCasts) continue
                    params.getOrPut(sig) { mutableSetOf() } += idx
                    claims += pType
                    claims += pType.findAll(com.github.javaparser.ast.Node::class.java)
                    claims += casts
                    helperActions.getOrPut(unit) { mutableListOf() } += {
                        param.setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.renderer.entity.EntityRenderer<?, ?>"))
                    }
                }
            }
        }
        return ShadowHelpers(params, claims, helperActions)
    }
    fun isShadowHelperCall(call: MethodCallExpr, argument: Expression): Boolean {
        val pos = call.arguments.indexOfFirst { it === argument }.takeIf { it >= 0 } ?: return false
        val sig = runCatching { Neo2612Resolution.method(call, types).qualifiedSignature }.getOrNull() ?: return false
        return pos in shadowHelpers.params[sig].orEmpty()
    }
    private val legacyHandRenderers = Neo2612LegacyHandRenderers(project, units) { pkg }
    private val legacyBacktankLayer = Neo2612LegacyBacktankLayer(project, units) { pkg }
    private val legacyHatLayer = mixins?.let { Neo2612LegacyHatLayer(project, units, { pkg }, it) }
    /** 1.21.1 render listeners of the project on the 26.1.2 events (the generated LegacyRenderEvents). */
    private val renderEvents = Neo2612RenderEventListeners(units, legacyHandRenderers.nativeListeners, ::isShadowHelperCall) { pkg }
    /** 1.21.1 EntityRenderer factory value types (library builders) as 26.1.2 EntityRenderer<A, ?>. */
    private val factoryValues = Neo2612RendererFactoryValues(units, types)

    /** A project mixin interface on the 1.21.1 PlayerModel that the generated LegacyPlayerModel implements with its own members. */
    private fun playerModelAccessor(name: String): Boolean =
        mixinInterfaces[name] == "net.minecraft.client.model.PlayerModel" && accessorImplementations[name] is AccessorImplementation
    private val vanillaLayers = Neo2612LegacyVanillaLayers(units, types, { pkg }, curios, { modelBasePkg })

    init {
        if (vanillaLayers.used || curios.used || firstPerson.used || renderEvents.used || legacyBacktankLayer.used || legacyHatLayer?.used == true) {
            models = true
            renderers = true
        }
        // A retargeted first-person hand mixin reads the player, buffers and model view the generated LegacyFirstPersonHands mixin records.
        if (firstPerson.used) {
            val registry = mixins
            if (registry == null) {
                units.filter(firstPerson::retargets).forEach { firstPerson.failures.putIfAbsent(it, "A first-person hand mixin needs the generated LegacyFirstPersonHands mixin") }
            } else {
                val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyFirstPersonHands.java.template")) { "no template LegacyFirstPersonHands" }
                    .bufferedReader().use { it.readText() }.replace("@CLIENT_PACKAGE@", pkg)
                registry.register(project, Neo2612GeneratedMixins.Mixin("LegacyFirstPersonHands", source, Neo2612FirstPersonHands.AVATAR_RENDERER,
                    "net/minecraft/client/renderer/entity/player/AvatarRenderer.java", "2cb94bed47c1d4ee83e4213e0adebab20eb0b61de031f91317f7183eaf66f7ee",
                    Neo2612GeneratedMixins.Side.CLIENT, family = "first-person hand mixins"))
            }
        }
        // A native-avatar identity claim is bound before first planning (not a late permissive rebind).
        claimedNodes += nativeAvatarModelClaims
        // The layer target sites are re-expressed whole by the vanilla layer adapter (their renderer types included).
        claimedNodes += vanillaLayers.claims
        claimedNodes += legacyHandRenderers.claims
        claimedNodes += renderEvents.claims
        claimedNodes += shadowHelpers.claims
        // The entity types of a Boat.Type extension's variants draw with the legacy boat renderer.
        if (boats.extended.isNotEmpty()) {
            models = true
            renderers = true
            vanillaRenderers += "LegacyBoatRenderer"
        }
        val cullingWriters = cullingFieldOwners(units)
        for (unit in units) {
            try {
                bindPoses(unit)
                bindCulling(unit, cullingWriters)
                if (isMixinUnit(unit)) bindHumanoidArmPoseMixins(unit) else bind(unit)
            } catch (failure: IllegalArgumentException) {
                failures[unit] = failure.message ?: failure.toString()
            }
        }
        // The legacy dispatcher render skips the shadow inside a GUI entity render (lead decision 1, option B): it reads the camera
        // state of the running LivingEntityRenderer#submit, which the generated LegacyLivingSubmitCamera mixin records.
        // A render event body drawing into the event's buffers opens a legacy submission with the camera state of the posting submit.
        if (dispatches || renderEvents.livingSubmissions) {
            val registry = mixins
            if (registry == null) {
                (dispatcherNotes.map { it.first } + renderEvents.submissionUnits()).distinct()
                    .forEach { failures.putIfAbsent(it, "The legacy dispatcher render needs the generated submit camera mixin") }
            } else {
                val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyLivingSubmitCamera.java.template")) { "no template LegacyLivingSubmitCamera" }
                    .bufferedReader().use { it.readText() }.replace("@CLIENT_PACKAGE@", pkg)
                registry.register(project, Neo2612GeneratedMixins.Mixin("LegacyLivingSubmitCamera", source, LIVING_RENDERER,
                    "net/minecraft/client/renderer/entity/LivingEntityRenderer.java", "6a289c0a2fd141aeb726b3f0d8b2d5601eae7b9d9ed302cc0bbd28eb722feedc",
                    Neo2612GeneratedMixins.Side.CLIENT, family = "entity dispatcher renders"))
            }
        }
        // 26.1.2 AvatarRenderer#submit posts RenderPlayerEvent outside its LivingEntityRenderer#submit: its camera state is recorded too.
        if (renderEvents.playerSubmissions) {
            val registry = mixins
            if (registry == null) {
                renderEvents.submissionUnits().forEach { failures.putIfAbsent(it, "A render player event body needs the generated avatar submit camera mixin") }
            } else {
                val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyAvatarSubmitCamera.java.template")) { "no template LegacyAvatarSubmitCamera" }
                    .bufferedReader().use { it.readText() }.replace("@CLIENT_PACKAGE@", pkg)
                registry.register(project, Neo2612GeneratedMixins.Mixin("LegacyAvatarSubmitCamera", source, Neo2612FirstPersonHands.AVATAR_RENDERER,
                    "net/minecraft/client/renderer/entity/player/AvatarRenderer.java", "2cb94bed47c1d4ee83e4213e0adebab20eb0b61de031f91317f7183eaf66f7ee",
                    Neo2612GeneratedMixins.Side.CLIENT, family = "render event listeners"))
            }
        }
        if (renderEvents.visibilityMixins) {
            val registry = mixins
            if (registry == null) {
                renderEvents.visibilityUnits().forEach { failures.putIfAbsent(it, "A render living event head/hat visibility listener needs the generated LegacyModelVisibility mixin") }
            } else {
                val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyModelVisibility.java.template")) { "no template LegacyModelVisibility" }
                    .bufferedReader().use { it.readText() }.replace("@CLIENT_PACKAGE@", pkg)
                registry.register(project, Neo2612GeneratedMixins.Mixin("LegacyModelVisibility", source,
                    "net.minecraft.client.renderer.feature.ModelFeatureRenderer",
                    "net/minecraft/client/renderer/feature/ModelFeatureRenderer.java",
                    "3e0c529d3189c4d80c9d5395bd70bfc2d183e2936aa248530bb0f1000a1a10f3",
                    Neo2612GeneratedMixins.Side.CLIENT, family = "render event listeners"))
            }
        }
    }

    /** 1.21.1 PartPose public final fields are 26.1.2 record components: a read becomes the accessor call. */
    private fun bindPoses(unit: CompilationUnit) {
        // Only identifiers can carry a pose value. Inspect them without printing each whole compilation unit.
        if (unit.findFirst(SimpleName::class.java) { it.identifier in poseHolders }.isEmpty &&
            unit.findFirst(Name::class.java) { it.identifier in poseHolders }.isEmpty &&
            unit.findFirst(MethodReferenceExpr::class.java) { it.identifier in poseHolders }.isEmpty) return
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (access.nameAsString !in POSE_FIELDS) continue
            // 1.21.1 PartPose fields are final: an assigned field is never a pose field.
            if ((access.parentNode.orElse(null) as? AssignExpr)?.target === access) continue
            val owner = try {
                val field = Neo2612Resolution.field(access, types)
                if (field.isField) field.asField().declaringType().qualifiedName else null
            } catch (failure: RuntimeException) {
                runCatching { Neo2612Resolution.type(access.scope, types) }.getOrNull()
                    ?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
                    ?: throw IllegalArgumentException("Cannot type the receiver of $access in a unit holding PartPose values; 26.1.2 PartPose fields are record accessors")
            }
            if (owner != PART_POSE) continue
            actions.getOrPut(unit) { mutableListOf() } += {
                // Move the receiver so later contracts still reach its nodes.
                val receiver = access.scope
                val accessor = MethodCallExpr(access.nameAsString)
                access.replace(accessor)
                accessor.setScope(receiver)
            }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        // A layer target site the adapter could not bind leaves its renderer types unclaimed: its own reason comes first.
        firstPerson.failures[unit]?.let { throw IllegalArgumentException(it) }
        renderEvents.failures[unit]?.let { throw IllegalArgumentException(it) }
        factoryValues.failures[unit]?.let { throw IllegalArgumentException(it) }
        curios.failures[unit]?.let { throw IllegalArgumentException(it) }
        vanillaLayers.failures[unit]?.let { throw IllegalArgumentException(it) }
        failures[unit]?.let { throw IllegalArgumentException(it) }
        val boatActions = boats.plan(unit)
        val saddleActions = saddles.plan(unit)
        val layerActions = vanillaLayers.plan(unit)
        armorSites[unit]?.let { sites ->
            val missing = requireNotNull(armorMissing) { "The legacy armor layer needs the armour family's equipment assets: ${sites.first()}" }
            require(missing.isEmpty()) {
                "The legacy armor layer draws worn armor through 26.1.2 equipment assets, and the armour materials ${missing.joinToString()} " +
                    "that this project's items wear have no equipment asset: ${sites.first()}"
            }
        }
        // The Curios renames come first: later retypes copy the types they name. A first-person hand mixin is retargeted last.
        return curios.plan(unit) + shadowHelpers.actions[unit].orEmpty() + actions[unit].orEmpty() + boatActions + saddleActions + layerActions + firstPerson.plan(unit) +
            legacyHandRenderers.plan(unit) + legacyBacktankLayer.plan(unit) + legacyHatLayer?.plan(unit).orEmpty() + renderEvents.plan(unit) +
            factoryValues.plan(unit) +
            Neo2612SmithingPreview.plan(unit, "$pkg.LegacyVanillaLayers".takeIf { vanillaLayers.used })
    }

    /**
     * The legacy model classes when a model base is named, the renderer classes when a renderer or layer base is,
     * and the common entity classes (animation state, culling contract) the client classes or source entities use.
     */
    fun generated(): Map<Path, String> {
        fun sharedClientImports(text: String): String = sharedModelBasePackage?.let { shared ->
            text.replaceFirst(
                "package $pkg;",
                "package $pkg;\nimport $shared.LegacyModel;\nimport $shared.LegacyEntityModel;"
            )
        } ?: text
        fun template(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg).replace("@ENTITY_PACKAGE@", entityPkg).replace("@MODID@", modId)
            .replace("@YOUNG_ORIGINAL@", youngOriginal).replace("/* @LIVING_ROOT_HEAD@ */", livingRootHead?.let { (callback, method) ->
                "if ((Object)this instanceof $callback modporterRootHead) {\n" +
                    "            modporterRootHead.$method(entity, partialTick, poseStack);\n" +
                    "        }"
            } ?: "").replace("/* @LIVING_ROOT_BEFORE_MODEL@ */", livingRootBeforeModel?.let { (callback, method) ->
                "if ((Object)this instanceof $callback modporterRootBeforeModel) {\n" +
                    "            modporterRootBeforeModel.$method(entity, partialTick, poseStack);\n" +
                    "        }"
            } ?: "").let(boats::fill)
        fun clientTemplate(name: String) = sharedClientImports(template(name))
        fun client(name: String) = project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java")
        fun common(name: String) = project.resolve("src/main/java/${entityPkg.replace('.', '/')}/$name.java")
        val output = linkedMapOf<Path, String>()
        val modelSet = models || renderers
        // The legacy dispatcher render tells the 26.1.2 vanilla living renderers apart with LegacyVanillaLayers' type table.
        val modelClasses = withDependencies(vanillaModels + vanillaRenderers +
            listOfNotNull("LegacyVanillaLayers".takeIf { vanillaLayers.used || dispatches || firstPerson.used || renderEvents.used || legacyBacktankLayer.used || legacyHatLayer?.used == true || playerRenderHelpersUsed },
                "LegacyRenderEvents".takeIf { renderEvents.used }) +
            (if (curios.used) listOf("LegacyCurioRenderer", "LegacyCuriosRendererRegistry") else emptyList()))
        val emittedBaseModels = if (sharedModelBasePackage != null) MODEL_TEMPLATES - setOf("LegacyModel", "LegacyEntityModel") else MODEL_TEMPLATES
        if (modelSet) (emittedBaseModels + modelClasses).forEach { output[client(it)] = clientTemplate(it) }
        if (renderers) {
            RENDERER_TEMPLATES.forEach { output[client(it)] = clientTemplate(it) }
            for ((name, base) in LIVING_RENDERERS) {
                output[client(name)] = clientTemplate("LegacyLivingRenderer").replace("@CLASS@", name).replace("@SUPER@", base.first)
                    .replace("@ENTITY@", base.second).replace(CONSTRUCTORS, "")
            }
        }
        // The humanoid mob renderer is the living renderer on a 26.1.2 HumanoidMobRenderer, its humanoid state and model handle.
        if (humanoidRenderers) {
            output[client("LegacyHumanoidMobRenderer")] = clientTemplate("LegacyLivingRenderer").replace("@CLASS@", "LegacyHumanoidMobRenderer")
                .replace("@SUPER@", "HumanoidMobRenderer").replace("@ENTITY@", "Mob").replace("LegacyLivingState", "LegacyHumanoidState")
                .replace("LegacyModelHandle", "LegacyHumanoidModelHandle").replace("M extends LegacyEntityModel<T>", "M extends LegacyHumanoidModel<T>")
                .replace(CONSTRUCTORS, Regex.escapeReplacement(HUMANOID_CONSTRUCTORS))
            output[client("LegacyHumanoidState")] = clientTemplate("LegacyHumanoidState")
            output[client("LegacyHumanoidModelHandle")] = clientTemplate("LegacyHumanoidModelHandle")
        }
        if (items) output[client("LegacyEntityItemRenderer")] = clientTemplate("LegacyEntityItemRenderer")
        if (wearer) output[client("LegacyArmorWearer")] = clientTemplate("LegacyArmorWearer")
        if (nativePoseUnits.isNotEmpty()) output[client("LegacyArmPoseTransformer")] = clientTemplate("LegacyArmPoseTransformer")
        if (dispatches) output[client("LegacyEntityDispatcher")] = clientTemplate("LegacyEntityDispatcher")
        // A mirrored mixin interface: the legacy class implements it with its own 1.21.1 members.
        for ((name, value) in implementedAccessors) {
            val implementation = value as AccessorImplementation
            val path = client(implementation.generated)
            val text = requireNotNull(output[path]) { "Mixin interface $name needs the generated ${implementation.generated}" }
            val header = Regex("(public (?:abstract |final )?class ${implementation.generated}\\b[^{]*?)\\s*\\{").find(text)
                ?: throw IllegalStateException("No class header in ${implementation.generated}")
            val clause = header.groupValues[1].let { if (Regex("\\bimplements\\b").containsMatchIn(it)) "$it, $name" else "$it implements $name" }
            val body = text.substring(0, header.range.first) + clause + " {" + text.substring(header.range.last + 1)
            val end = body.lastIndexOf('}')
            output[path] = body.substring(0, end) + implementation.members.joinToString("") { "\n    $it\n" } + body.substring(end)
        }
        if (boats.used || "LegacyBoatRenderer" in modelClasses) {
            listOf("LegacyBoat", "LegacyChestBoat", "LegacyBoatTypes").forEach { output[common(it)] = template(it) }
            output += boats.generatedData()
        }
        // The legacy saddle layer's entity bound and the renamed Saddleable references name the generated LegacySaddleable.
        if (saddles.used || "LegacySaddleLayer" in modelClasses) output[common("LegacySaddleable")] = template("LegacySaddleable")
        if (modelSet || animations) output[common("LegacyAnimationState")] = template("LegacyAnimationState")
        if (renderers || culling) output[common("LegacyCulling")] = template("LegacyCulling")
        output += legacyHatLayer?.generated().orEmpty()
        return output
    }

    private fun ancestors(declaration: ResolvedReferenceTypeDeclaration): Set<String> =
        runCatching { declaration.getAllAncestors().map { it.qualifiedName }.toSet() }.getOrDefault(emptySet()) + declaration.qualifiedName

    /** A private final HumanoidModel initialized directly from new HumanoidModel<>(part) has no vanilla-origin alias. */
    private fun privateFinalSingleCtorHumanoidModel(unit: CompilationUnit, type: ClassOrInterfaceType): Boolean {
        val owner = type.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        val field = owner.fields.firstOrNull { it.variables.any { v -> v.type === type } } ?: return false
        val varName = field.variables.singleOrNull()?.nameAsString ?: return false
        return field.isPrivate && field.isFinal && owner.constructors.size == 1 &&
            owner.constructors.single().body.statements.singleOrNull()?.toString()
                ?.let { it.startsWith("this.$varName = new HumanoidModel<>(") || it.startsWith("$varName = new HumanoidModel<>(") } == true
    }

    private fun bindAvatarRenderers(unit: CompilationUnit, unitActions: MutableList<() -> Unit>) {
        val playerRendererFqn = Neo2612LegacyVanillaLayers.PLAYER_RENDERER
        val avatarRendererFqn = Neo2612FirstPersonHands.AVATAR_RENDERER
        val playerSkinFqn = Neo2612LegacyVanillaLayers.PLAYER_SKIN
        val playerModelTypeFqn = "net.minecraft.world.entity.player.PlayerModelType"
        val playerTypes = setOf(
            "net.minecraft.client.player.AbstractClientPlayer",
            "net.minecraft.client.player.LocalPlayer",
            "net.minecraft.client.player.RemotePlayer",
            "net.minecraft.world.entity.player.Player"
        )
        fun isPlayerArg(expr: Expression): Boolean = runCatching {
            Neo2612Resolution.type(expr, types)
        }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()?.let { ref ->
            ref.qualifiedName in playerTypes ||
                runCatching { ref.typeDeclaration.orElse(null)?.allAncestors?.any { it.qualifiedName in playerTypes } == true }.getOrDefault(false)
        } == true

        var touched = false
        var removedSetShaderTexture = false
        val replacedTextureCalls = java.util.Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())

        // 1. dispatcher.playerRenderers -> dispatcher.getPlayerRenderers() and PlayerSkin.Model.{WIDE,SLIM} -> PlayerModelType.{WIDE,SLIM}
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (claimed(access)) continue
            if (access.nameAsString == "playerRenderers") {
                val scopeFqn = runCatching { Neo2612Resolution.type(access.scope, types).describe() }.getOrNull()
                if (scopeFqn == DISPATCHER) {
                    touched = true
                    val decl = access.findAncestor(com.github.javaparser.ast.body.VariableDeclarator::class.java).orElse(null)
                    if (decl != null && decl.initializer.map { it.isAncestorOf(access) || it === access }.orElse(false)) {
                        val declTypeFqn = runCatching { decl.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                        if (declTypeFqn == ENTITY_RENDERER) {
                            avatarClaims += decl.type
                            unitActions += {
                                retypeLocal(decl, StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.renderer.entity.EntityRenderer<? extends net.minecraft.world.entity.Avatar, ?>"))
                            }
                        }
                    }
                    unitActions += {
                        val recv = access.scope
                        val mc = MethodCallExpr("getPlayerRenderers")
                        access.replace(mc)
                        mc.setScope(recv)
                    }
                }
            } else if (access.nameAsString in setOf("WIDE", "SLIM")) {
                val resolved = runCatching { Neo2612Resolution.field(access, types) }.getOrNull()
                val ownerFqn = resolved?.takeIf { it.isField }?.asField()?.declaringType()?.qualifiedName
                    ?: resolved?.takeIf { it.isEnumConstant }?.asEnumConstant()?.type?.describe()
                if (ownerFqn == "$playerSkinFqn.Model") {
                    touched = true
                    val constName = access.nameAsString
                    unitActions += {
                        access.replace(StaticJavaParser.parseExpression("$playerModelTypeFqn.$constName"))
                    }
                }
            }
        }

        // 2. Pattern instanceof: `x instanceof PlayerRenderer r` -> `x instanceof AvatarRenderer<?> r` + `r.getModel()` -> LegacyVanillaLayers.firstPersonModel(r)
        for (test in unit.findAll(InstanceOfExpr::class.java)) {
            if (claimed(test) || !test.pattern.isPresent) continue
            val targetFqn = runCatching { test.type.resolve().asReferenceType().qualifiedName }.getOrNull()
            if (targetFqn != playerRendererFqn) continue
            val varName = (test.pattern.get() as? com.github.javaparser.ast.expr.TypePatternExpr)?.nameAsString
                ?: test.pattern.get().toString().substringAfterLast(' ').trim()
            val scopeContainer = test.findAncestor(com.github.javaparser.ast.stmt.Statement::class.java).orElse(null)
                ?.parentNode?.orElse(null) ?: test.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            avatarPatternTests += test
            avatarClaims += test
            touched = true
            models = true
            renderers = true
            playerRenderHelpersUsed = true
            for (getModel in scopeContainer.findAll(MethodCallExpr::class.java)) {
                if (getModel.nameAsString == "getModel" && getModel.arguments.isEmpty() &&
                    (getModel.scope.orElse(null) as? NameExpr)?.nameAsString == varName
                ) {
                    avatarClaims += getModel
                    unitActions += {
                        getModel.replace(StaticJavaParser.parseExpression("$pkg.LegacyVanillaLayers.firstPersonModel($varName)"))
                    }
                }
            }
            unitActions += {
                val parser = com.github.javaparser.JavaParser(
                    com.github.javaparser.ParserConfiguration().setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_25)
                )
                val parsed = parser.parseExpression<Expression>("${test.expression} instanceof $avatarRendererFqn<?> $varName")
                check(parsed.isSuccessful) { parsed.problems.joinToString("\n") }
                check(test.replace(com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.setup(parsed.result.orElseThrow())))
            }
        }

        // 3. `(PlayerRenderer) dispatcher.getRenderer(player)` -> `dispatcher.getPlayerRenderer(player)` + `PlayerRenderer` local vars & aliases
        val rendererVars = linkedMapOf<com.github.javaparser.ast.body.VariableDeclarator, MethodDeclaration>()
        for (cast in unit.findAll(CastExpr::class.java)) {
            if (claimed(cast)) continue
            val castFqn = runCatching { cast.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (castFqn != playerRendererFqn) continue
            val call = generateSequence(cast.expression) { (it as? EnclosedExpr)?.inner }.lastOrNull() as? MethodCallExpr ?: continue
            if (call.nameAsString != "getRenderer" || call.arguments.size != 1 || owner(call, setOf(DISPATCHER)) != DISPATCHER) continue
            val playerArg = call.getArgument(0)
            if (!isPlayerArg(playerArg)) continue
            val dispatcherScope = call.scope.orElse(null) ?: continue
            avatarClaims += call
            avatarClaims += cast
            touched = true
            models = true
            renderers = true
            playerRenderHelpersUsed = true

            val enclosing = cast.findAncestor(MethodDeclaration::class.java).orElse(null)
            val directDecl = cast.parentNode.orElse(null) as? com.github.javaparser.ast.body.VariableDeclarator
            if (directDecl != null && directDecl.initializer.orElse(null) === cast && enclosing != null) {
                rendererVars[directDecl] = enclosing
            }
            unitActions += {
                val replacement = MethodCallExpr(dispatcherScope.clone(), "getPlayerRenderer", NodeList(playerArg.clone()))
                cast.replace(replacement)
            }
        }
        if (rendererVars.isNotEmpty()) {
            // Collect local aliases like `PlayerRenderer pr = playerrenderer;`
            var added = true
            while (added) {
                added = false
                for (method in rendererVars.values.toSet()) {
                    val knownNames = rendererVars.filterValues { it === method }.keys.map { it.nameAsString }.toSet()
                    for (v in method.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)) {
                        if (v in rendererVars) continue
                        val initName = (v.initializer.orElse(null) as? NameExpr)?.nameAsString ?: continue
                        if (initName !in knownNames) continue
                        val vFqn = runCatching { v.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                        if (vFqn == playerRendererFqn) {
                            rendererVars[v] = method
                            added = true
                        }
                    }
                }
            }
            for ((v, method) in rendererVars) {
                val varName = v.nameAsString
                avatarClaims += v.type
                for (c in method.findAll(MethodCallExpr::class.java)) {
                    if ((c.scope.orElse(null) as? NameExpr)?.nameAsString != varName) continue
                    if (c.nameAsString == "getModel" && c.arguments.isEmpty()) {
                        avatarClaims += c
                        unitActions += {
                            c.replace(StaticJavaParser.parseExpression("$pkg.LegacyVanillaLayers.firstPersonModel($varName)"))
                        }
                    } else if (c.nameAsString == "renderHand" && c.arguments.size == 6) {
                        avatarClaims += c
                        unitActions += {
                            val args = NodeList<Expression>(NameExpr(varName))
                            c.arguments.forEach { args.add(it.clone()) }
                            c.replace(MethodCallExpr(StaticJavaParser.parseExpression("$pkg.LegacyVanillaLayers"), "renderPlayerHand", args))
                        }
                        val block = c.findAncestor(com.github.javaparser.ast.stmt.BlockStmt::class.java).orElse(null)
                        if (block != null) {
                            val methodBlock = method.body.orElse(null)
                            val searchRoot = methodBlock ?: block
                            for (stmt in searchRoot.findAll(com.github.javaparser.ast.stmt.ExpressionStmt::class.java)) {
                                val tc = stmt.expression as? MethodCallExpr ?: continue
                                if (tc !in replacedTextureCalls && tc.nameAsString == "setShaderTexture" && tc.arguments.size == 2 &&
                                    tc.scope.orElse(null)?.toString()?.endsWith("RenderSystem") == true &&
                                    tc.getArgument(1).toString().contains("getSkin()")
                                ) {
                                    replacedTextureCalls += tc
                                    removedSetShaderTexture = true
                                    unitActions += { stmt.remove() }
                                }
                            }
                        }
                    }
                }
            }
            // Retype after cast replacements so cloned initializer already has getPlayerRenderer(...)
            for (v in rendererVars.keys) {
                unitActions += {
                    retypeLocal(v, StaticJavaParser.parseClassOrInterfaceType("$avatarRendererFqn<net.minecraft.client.player.AbstractClientPlayer>"))
                }
            }
        }

        // 4. Static PlayerRenderer.getArmPose(player, hand)
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (claimed(call) || call.nameAsString != "getArmPose" || call.arguments.size != 2) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (!resolved.isStatic || resolved.declaringType().qualifiedName != playerRendererFqn) continue
            touched = true
            models = true
            renderers = true
            playerRenderHelpersUsed = true
            unitActions += {
                val rep = MethodCallExpr(
                    StaticJavaParser.parseExpression("$pkg.LegacyVanillaLayers"),
                    "getPlayerArmPose",
                    NodeList(call.getArgument(0).clone(), call.getArgument(1).clone())
                )
                call.replace(rep)
            }
        }

        if (touched) {
            unitActions += {
                val toRemove = mutableSetOf<String>()
                if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "PlayerRenderer" } &&
                    unit.findAll(NameExpr::class.java).none { it.nameAsString == "PlayerRenderer" }
                ) {
                    toRemove += playerRendererFqn
                }
                if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "PlayerSkin" } &&
                    unit.findAll(NameExpr::class.java).none { it.nameAsString == "PlayerSkin" }
                ) {
                    toRemove += playerSkinFqn
                }
                if (removedSetShaderTexture &&
                    unit.findAll(NameExpr::class.java).none { it.nameAsString == "RenderSystem" } &&
                    unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "RenderSystem" }
                ) {
                    toRemove += "com.mojang.blaze3d.systems.RenderSystem"
                }
                if (toRemove.isNotEmpty()) {
                    unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString in toRemove }
                }
            }
        }
    }

    /** Only a direct, source-owned transformer can keep the native model.
     * Its parameter must never escape to a migrated legacy model consumer. */
    private fun bindNativeArmPoses(unit: CompilationUnit, edits: MutableList<() -> Unit>) {
        val references = unit.findAll(ClassOrInterfaceType::class.java).filter { type ->
            if (type.nameAsString != "IArmPoseTransformer") return@filter false
            val resolved = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()
            require(resolved != null) { "Unresolved IArmPoseTransformer type: $type" }
            resolved == ARM_POSE_TRANSFORMER
        }
        if (references.isEmpty()) return
        val models = java.util.Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceType, Boolean>())
        for (reference in references) {
            val owner = reference.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
            require(owner != null && !owner.isInterface && owner.implementedTypes.any { it === reference }) {
                "IArmPoseTransformer must be implemented by a named source class: $reference"
            }
            val method = owner.getMethodsByName("applyTransform").singleOrNull()
            require(method != null && method.isPublic && !method.isStatic && method.type.isVoidType &&
                method.body.isPresent && method.parameters.size == 3 &&
                method.parameters.map { it.type.resolve().erasure().describe() } == listOf(
                    HUMANOID_MODEL, "net.minecraft.world.entity.LivingEntity", "net.minecraft.world.entity.HumanoidArm")) {
                "IArmPoseTransformer requires the original applyTransform signature: ${owner.nameAsString}"
            }
            val model = method.getParameter(0)
            val type = model.type.asClassOrInterfaceType()
            val wildcard = type.typeArguments.orElse(null)?.singleOrNull()?.takeIf { it.isWildcardType }?.asWildcardType()
            require(wildcard != null && wildcard.extendedType.isEmpty && wildcard.superType.isEmpty &&
                method.findAll(NameExpr::class.java).filter { it.nameAsString == model.nameAsString }.all { use ->
                    val field = use.parentNode.orElse(null) as? FieldAccessExpr
                    field != null && field.scope === use && field.nameAsString in setOf("leftArm", "rightArm")
                }) { "IArmPoseTransformer model escapes native arm access: ${owner.nameAsString}" }
            models += type
        }
        require(unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == "HumanoidModel" }.all {
            it in models || (it.parentNode.orElse(null) as? ClassOrInterfaceType)?.nameAsString == "ArmPose"
        }) { "IArmPoseTransformer shares a unit with a legacy humanoid model" }
        wearer = true
        nativePoseUnits += unit
        claimedNodes.addAll(models)
        for (reference in references) edits += {
            reference.replace(StaticJavaParser.parseClassOrInterfaceType("$pkg.LegacyArmPoseTransformer"))
        }
    }

    private fun bindHumanoidArmPoseMixins(unit: CompilationUnit) {
        val decl = unit.findAll(ClassOrInterfaceDeclaration::class.java).firstOrNull { cls ->
            cls.annotations.any { ann ->
                (ann.nameAsString == "Mixin" || ann.nameAsString == "org.spongepowered.asm.mixin.Mixin") &&
                    ann.findAll(ClassExpr::class.java).any { ce ->
                        runCatching { ce.type.resolve().asReferenceType().qualifiedName }.getOrNull() == HUMANOID_MODEL ||
                            ce.type.asString().substringAfterLast('.') == "HumanoidModel"
                    }
            }
        } ?: return
        val armHooks = decl.methods.filter { method ->
            method.body.isPresent && method.parameters.size == 2 &&
                runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() == "net.minecraft.world.entity.LivingEntity" &&
                method.getParameter(1).type.asString().substringAfterLast('.') == "CallbackInfo" &&
                method.annotations.any { ann ->
                    (ann.nameAsString == "Inject" || ann.nameAsString == "org.spongepowered.asm.mixin.injection.Inject") &&
                        ann.findAll(StringLiteralExpr::class.java).any { it.asString() in setOf("poseRightArm", "poseLeftArm") }
                }
        }
        if (armHooks.isEmpty()) return
        val unitActions = actions.getOrPut(unit) { mutableListOf() }
        val wearerHelper = armorWearer()
        for (hook in armHooks) {
            val origName = hook.getParameter(0).nameAsString
            val stateName = if (origName == "modporterState") "modporterRenderState" else "modporterState"
            unitActions += {
                hook.getParameter(0).setType(StaticJavaParser.parseType("net.minecraft.client.renderer.entity.state.HumanoidRenderState"))
                    .setName(stateName)
                val body = hook.body.orElseThrow()
                body.addStatement(0, StaticJavaParser.parseStatement(
                    "if ($origName == null) { return; }"
                ))
                body.addStatement(0, StaticJavaParser.parseStatement(
                    "net.minecraft.world.entity.LivingEntity $origName = $stateName.getRenderData($wearerHelper.WEARER);"
                ))
            }
        }
    }

    /**
     * When a project mixin hands out native 26.1.2 `HumanoidModel` instances (e.g. from `poseRightArm`/`poseLeftArm`),
     * units that only store, pass, or return `HumanoidModel` or access native 26.1.2 `ModelPart` fields (`leftArm`,
     * `rightArm`, `head`, `hat`, `body`, `leftLeg`, `rightLeg`, `getArm`) without constructing, subclassing, or calling
     * removed 1.21.1 `HumanoidModel` methods keep native `net.minecraft.client.model.HumanoidModel`.
     */
    private fun isLegacyModelNarrowing(type: ClassOrInterfaceType): Boolean {
        if (legacyBacktankLayer.legacyParentModel(type) || legacyHatLayer?.legacyParentModel(type) == true) return true
        val instanceOf = type.findAncestor(InstanceOfExpr::class.java).orElse(null)
        if (instanceOf != null && (instanceOf.type === type || instanceOf.pattern.map { it.type === type }.orElse(false))) {
            if (retargetsPattern(instanceOf)) return true
            val opType = runCatching { Neo2612Resolution.type(instanceOf.expression, types) }.getOrNull()
            if (opType != null && isLegacyModelType(opType)) return true
        }
        val cast = type.parentNode.orElse(null) as? CastExpr
        if (cast != null && cast.type === type) {
            val opType = runCatching { Neo2612Resolution.type(cast.expression, types) }.getOrNull()
            if (opType != null && isLegacyModelType(opType)) return true
        }
        return false
    }

    private fun bindNativeHumanoidCarriers(unit: CompilationUnit) {
        if (HUMANOID_MODEL !in mixinInstances || ownsNativePoseModel(unit)) return
        val humanoidTypes = unit.findAll(ClassOrInterfaceType::class.java).filter { type ->
            !claimed(type) && type.nameAsString == "HumanoidModel" &&
                runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() == HUMANOID_MODEL
        }
        if (humanoidTypes.isEmpty()) return
        val nativeParts = setOf("head", "hat", "body", "rightArm", "leftArm", "rightLeg", "leftLeg")
        for (type in humanoidTypes) {
            val parent = type.parentNode.orElse(null)
            if (parent is ObjectCreationExpr && parent.type === type) return
            if (parent is ClassOrInterfaceDeclaration) return
            if (isLegacyModelNarrowing(type)) return
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val scope = call.scope.orElse(null) ?: continue
            val owner = runCatching { Neo2612Resolution.type(scope, types).asReferenceType().qualifiedName }.getOrNull()
            if (owner == HUMANOID_MODEL && call.nameAsString != "getArm") return
        }
        for (fa in unit.findAll(FieldAccessExpr::class.java)) {
            val owner = runCatching { Neo2612Resolution.type(fa.scope, types).asReferenceType().qualifiedName }.getOrNull()
            if (owner == HUMANOID_MODEL && fa.nameAsString !in nativeParts) return
        }
        nativePoseUnits += unit
        claimedNodes.addAll(humanoidTypes)
    }

    private fun bindBookModels(unit: CompilationUnit, unitActions: MutableList<() -> Unit>) {
        val oldBook = "net.minecraft.client.model.BookModel"
        val newBook = "net.minecraft.client.model.object.book.BookModel"
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in setOf("setupAnim", "render")) continue
            val scope = call.scope.orElse(null) ?: continue
            val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                ?: runCatching { Neo2612Resolution.type(scope, types).asReferenceType().qualifiedName }.getOrNull()
            if (owner != oldBook && owner != newBook) continue
            when {
                call.nameAsString == "setupAnim" && call.arguments.size == 4 -> {
                    unitActions += {
                        val args = call.arguments.map { it.clone() }
                        val stateCall = MethodCallExpr(
                            StaticJavaParser.parseExpression("$newBook.State"),
                            "forAnimation",
                            NodeList(args)
                        )
                        call.setArguments(NodeList<Expression>(stateCall))
                    }
                }
                call.nameAsString == "render" && call.arguments.size in setOf(4, 5) -> {
                    unitActions += { call.setName("renderToBuffer") }
                }
            }
        }
    }

    private fun bind(unit: CompilationUnit) {
        val unitActions = actions.getOrPut(unit) { mutableListOf() }
        bindNativeArmPoses(unit, unitActions)
        bindNativeHumanoidCarriers(unit)
        bindBookModels(unit, unitActions)
        val simpleNames = (MODELS.keys + RENDERERS.keys + VANILLA_RENDERERS.keys + MODEL_SUPPORT.keys + ANIMATION_STATE).map { it.substringAfterLast('.') }.toSet()
        bindAvatarRenderers(unit, unitActions)
        bindVanillaLayers(unit, unitActions)
        bindDispatcherLivingTests(unit, unitActions)
        // A static factory call (PigModel.createBodyLayer) names its model through the import or qualified name only.
        val masked = com.modporter.platforms.SourceMask.mask(unit.toString())
        for ((vanilla, generated) in VANILLA_MODELS + MODEL_SUPPORT) {
            if (vanilla == HUMANOID_MODEL && ownsNativePoseModel(unit)) continue
            if (vanilla == Neo2612AvatarModelFlow.PLAYER_MODEL && nativeAvatarModelUnit(unit)) continue
            if (unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == vanilla } || masked.contains(vanilla)) {
                models = true
                vanillaModels += generated
            }
        }
        bindMixinInterfaces(unit)
        bindVanillaLayerTypes(unit, masked, bindHumanoidLayers(unit, unitActions) + bindLegacyMiscVanillaLayers(unit, unitActions))
        bindVanillaRendererBases(unit)
        bindArmorLayers(unit, unitActions)
        bindHumanoidHeadScale(unit)
        // 1.21.1 BakedModel implementations are the legacy baked model family's (Neo2612BakedModels).
        for (type in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (type.nameAsString !in simpleNames || claimed(type)) continue
            val name = runCatching { type.resolve() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName ?: continue
            // A mixin's own vanilla instance typed outside the mixin would reach code that now names the legacy class.
            val parent = type.parentNode.orElse(null)
            val createdOrExtended = parent is ObjectCreationExpr && parent.type === type || parent is ClassOrInterfaceDeclaration
            if (!createdOrExtended) mixinInstances[name]?.let { site ->
                require(privateFinalSingleCtorHumanoidModel(unit, type) || legacyBacktankLayer.legacyParentModel(type) ||
                    legacyHatLayer?.legacyParentModel(type) == true || isLegacyModelNarrowing(type)) {
                    "${type.nameAsString} receives the 26.1.2 vanilla instances that mixin $site hands out, " +
                        "which are not the generated legacy ${name.substringAfterLast('.')}: $type"
                }
            }
            if (name in MODELS) models = true
            (VANILLA_MODELS[name] ?: MODEL_SUPPORT[name])?.let { vanillaModels += it }
            VANILLA_RENDERERS[name]?.let { generated ->
                models = true
                renderers = true
                if (vanillaRenderers.add(generated) || layerNotes.none { it.first === unit && it.second.contains("`$generated`") }) {
                    RENDERER_LAYERS[generated]?.let { fields ->
                        layerNotes += unit to ":${type.begin.map { it.line }.orElse(0)}: `${type.nameAsString}` is the generated `$generated`, " +
                            "which bakes the 1.21.1 vanilla definitions of ${fields.joinToString { "`ModelLayers.$it`" }}; a third-party " +
                            "replacement of those vanilla layer definitions (EntityRenderersEvent.RegisterLayerDefinitions) would not apply"
                    }
                }
                if (name == HUMANOID_ARMOR_LAYER) {
                    val arguments = type.typeArguments.orElse(null)
                    if (arguments != null && arguments.isNotEmpty()) {
                        require(arguments.size == 3) { "HumanoidArmorLayer needs its entity, parent model and armor model type arguments: $type" }
                        requireLegacyModel(arguments[1], type)
                        requireLegacyModel(arguments[2], type)
                    }
                }
            }
            if (name == HUMANOID_MOB_RENDERER) {
                humanoidRenderers = true
                vanillaModels += "LegacyHumanoidModel"
            }
            if (name in RENDERERS) renderers = true
            if (name == ANIMATION_STATE) animations = true
            if (name !in MODEL_ARGUMENT) continue
            val arguments = type.typeArguments.orElse(null)
            if (arguments == null && name == RENDER_LAYER) {
                val loop = type.findAncestor(com.github.javaparser.ast.stmt.ForEachStmt::class.java).orElse(null)
                val ownerCls = loop?.findAncestor(ClassOrInterfaceDeclaration::class.java)?.orElse(null)
                val iteratesLayers = loop != null && loop.variable.elementType === type &&
                    (loop.iterable.toString() == "this.layers" || loop.iterable.toString() == "layers") &&
                    ownerCls != null && runCatching { LIVING_RENDERER in ancestors(ownerCls.resolve()) }.getOrDefault(false)
                if (iteratesLayers) continue
            }
            if (arguments == null && name == LIVING_RENDERER &&
                parent is ClassOrInterfaceDeclaration && !parent.isInterface && parent.extendedTypes.any { it === type }) {
                val ctorCallsOk = parent.constructors.all { ctor ->
                    val sup = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
                    sup == null || sup.isThis || sup.arguments.size != 3 || sup.getArgument(1) is NullLiteralExpr ||
                        runCatching { isLegacyModelType(Neo2612Resolution.type(sup.getArgument(1), types)) }.getOrDefault(false)
                }
                if (ctorCallsOk) {
                    val extIdx = parent.extendedTypes.indexOfFirst { it === type }
                    val texMethod = parent.methods.singleOrNull { m ->
                        m.nameAsString == "getTextureLocation" && m.parameters.size == 1 && !m.isStatic &&
                            runCatching { m.getParameter(0).type.resolve().describe() }.getOrNull() == ENTITY
                    }
                    unitActions += {
                        parent.extendedTypes[extIdx].setTypeArguments(
                            StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.entity.LivingEntity"),
                            StaticJavaParser.parseClassOrInterfaceType("$modelBasePkg.LegacyEntityModel<net.minecraft.world.entity.LivingEntity>")
                        )
                        texMethod?.getParameter(0)?.setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.entity.LivingEntity"))
                    }
                    continue
                }
            }
            require(arguments != null && arguments.size == 2) {
                "Raw ${type.nameAsString} needs its entity and model type arguments for a legacy transport: $type"
            }
            requireLegacyModel(arguments[1], type)
        }
        // A source entity model whose 1.21.1 vanilla base has no legacy class would extend the 26.1.2 render-state model.
        for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (declaration.isInterface) continue
            val superclass = declaration.extendedTypes.firstOrNull() ?: continue
            val base = runCatching { superclass.resolve().asReferenceType() }.getOrNull() ?: continue
            if (!base.qualifiedName.startsWith("net.minecraft.client.model.") || base.qualifiedName in MODELS) continue
            val entityModel = runCatching { base.allAncestors.any { it.qualifiedName == "net.minecraft.client.model.EntityModel" } }.getOrDefault(false)
            require(!entityModel) {
                "Source model ${declaration.nameAsString} extends the 1.21.1 vanilla entity model ${base.qualifiedName}, which has no 26.1.2 legacy model transport"
            }
        }
        val renderBodies = mutableListOf<MethodDeclaration>()
        val legacyClasses = java.util.Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>())
        // Buffers parameters of legacy render and layer bodies: the submission buffers of the running render.
        val submissionBuffers = java.util.Collections.newSetFromMap(IdentityHashMap<Parameter, Boolean>())
        for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (declaration.isInterface) continue
            val resolved = runCatching { declaration.resolve() }.getOrNull() ?: continue
            val chain = ancestors(resolved)
            if (RENDER_LAYER in chain) {
                legacyClasses += declaration
                Neo2612BufferedLayerState(types, declarations).plan(unit, declaration, unitActions, rendererNotes)
                declaration.methods.filter(::isLayerRender).forEach { method ->
                    if (!reassigned(method, method.getParameter(1))) submissionBuffers += method.getParameter(1)
                }
            }
            // A legacy living renderer is a 26.1.2 LivingEntityRenderer whose getModel() answers the 26.1.2 model slot. A source
            // override of the 1.21.1 getModel() overrides the legacy model hook: 1.21.1 render read the model field and layers
            // called getModel(), as the bridge draws the field and legacy layers call legacyModel().
            if (LIVING_RENDERER in chain || RENDER_LAYER_PARENT in chain) {
                declaration.methods.filter { it.nameAsString == "getModel" && it.parameters.isEmpty() && !it.isStatic }.forEach { method ->
                    unitActions += { method.setName("legacyModel") }
                }
            }
            // A Curios 9.2.3 curio renderer draws into the buffers of the running submission (Neo2612CuriosClientContracts).
            if (declaration in curios.renderers) {
                legacyClasses += declaration
                declaration.methods.filter { it.nameAsString == "render" && it.parameters.size == 12 && !it.isStatic }.forEach { method ->
                    if (!reassigned(method, method.getParameter(4))) submissionBuffers += method.getParameter(4)
                }
            }
            if (ENTITY_RENDERER !in chain) continue
            legacyClasses += declaration
            for (method in declaration.methods) {
                if (method.nameAsString == "renderNameTag" && method.parameters.size == 6 && !method.isStatic) {
                    val tailTypes = method.parameters.drop(1).map { runCatching { it.type.resolve().describe() }.getOrNull() }
                    require(tailTypes == listOf("net.minecraft.network.chat.Component", POSE_STACK, MULTI_BUFFER_SOURCE, "int", "float")) {
                        "Entity renderer overrides renderNameTag with an unexpected 6-argument signature: ${declaration.nameAsString}.${method.declarationAsString}"
                    }
                    renderers = true
                    if (!reassigned(method, method.getParameter(3))) submissionBuffers += method.getParameter(3)
                }
                if (isLegacyRender(method)) {
                    requireOwnSuperRender(method)
                    renderBodies += method
                    if (!reassigned(method, method.getParameter(4))) submissionBuffers += method.getParameter(4)
                }
            }
        }
        bindItemRendering(unit, unitActions, legacyClasses, submissionBuffers)
        val handledDirectRendererCalls = bindDirectDispatcherRendererCalls(unit, unitActions)
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call in handledDirectRendererCalls) continue
            when (call.nameAsString) {
                "cameraOrientation" -> {
                    if (call in blockCameraOrientations) continue
                    if (call.arguments.isNonEmpty || !call.scope.isPresent || owner(call, setOf(DISPATCHER)) != DISPATCHER) continue
                    require(effectFree(call.scope.get())) { "Dispatcher camera orientation receiver has evaluation effects that need a separate rule: $call" }
                    if (insideLegacyRenderMethod(call)) {
                        renderers = true
                        unitActions += { call.replace(StaticJavaParser.parseExpression("$pkg.LegacyEntityRenderer.cameraOrientation()")) }
                    } else if (isMinecraftDispatcherBillboardMulPose(call)) {
                        unitActions += { call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera().rotation()")) }
                    } else {
                        throw IllegalArgumentException("Dispatcher camera orientation is only bound inside an instance method of a legacy entity renderer or layer: $call")
                    }
                }
                "copyFrom" -> {
                    if (call.arguments.size != 1 || !call.scope.isPresent || call.scope.get() is SuperExpr) continue
                    val resolved = try { Neo2612Resolution.method(call, types) } catch (failure: RuntimeException) {
                        if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(MODEL_PART), types)) continue else throw failure
                    }
                    if (resolved.declaringType().qualifiedName != MODEL_PART || resolved.getParam(0).type.describe() != MODEL_PART) continue
                    models = true
                    unitActions += {
                        val target = call.scope.get()
                        val source = call.getArgument(0)
                        val replacement = MethodCallExpr(StaticJavaParser.parseExpression("$pkg.LegacyModelParts"), "copyFrom")
                        call.replace(replacement)
                        replacement.addArgument(target)
                        replacement.addArgument(source)
                    }
                }
                "render" -> {
                    if (call.arguments.size != 6 && call.arguments.size != 9) continue
                    if (claimed(call)) continue
                    val owner = owner(call, setOf(DISPATCHER, ENTITY_RENDERER)) ?: continue
                    if (owner == DISPATCHER) {
                        bindDispatcherRender(call, unitActions)
                        continue
                    }
                    if (call.arguments.size != 6) continue
                    val enclosingMethod = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val inOwnBody = call.scope.map { it is SuperExpr }.orElse(false) && enclosingMethod != null && (
                        renderBodies.any { body -> enclosingMethod === body } ||
                            isProvenPrivateRenderHelperSuperCall(enclosingMethod, call, renderBodies)
                    )
                    if (!inOwnBody && renderEvents.inSubmission(call)) {
                        bindRendererRender(call, unitActions)
                        continue
                    }
                    require(inOwnBody) { "Legacy entity rendering outside the renderer's own render body has no submission: $call" }
                }
                "getRenderer" -> {
                    if (call.arguments.size == 1 && !claimed(call) && owner(call, setOf(DISPATCHER)) == DISPATCHER) {
                        // A direct project renderer still extends the native EntityRenderer
                        // through LegacyEntityRenderer. The pattern tests that very instance,
                        // without assuming any vanilla renderer implements our bridge.
                        val test = call.parentNode.orElse(null) as? InstanceOfExpr
                        if (test != null && test.expression === call) {
                            val target = runCatching { test.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                            val declaration = target?.let { declarations[it] }
                            val parent = declaration?.extendedTypes?.singleOrNull()
                            if (parent != null && runCatching { parent.resolve().asReferenceType().qualifiedName }.getOrNull() == ENTITY_RENDERER) continue
                        }
                        throw IllegalArgumentException("A 26.1.2 dispatcher renderer is not a legacy entity renderer: $call")
                    }
                    if (call.arguments.size == 1 && !claimed(call)) requireProjectRenderer(call)
                }
                "getModel" -> {
                    if (call.arguments.isNonEmpty || claimed(call) || owner(call, setOf(LIVING_RENDERER, RENDER_LAYER_PARENT)) == null) continue
                    // Only a receiver that is (or becomes) a legacy renderer has the legacy accessor.
                    val receiver = call.scope.orElse(null)
                    val receiverType = if (receiver == null || receiver is ThisExpr || receiver is SuperExpr) null
                        else runCatching { Neo2612Resolution.type(receiver, types) }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()
                    require(receiverType == null || receiverType.qualifiedName in sourceTypes || receiverType.qualifiedName in RENDERERS) {
                        "The model of a 26.1.2 vanilla renderer is not a legacy model: $call"
                    }
                    renderers = true
                    unitActions += { call.setName("legacyModel") }
                }
                "isEntityUpsideDown" -> {
                    if (call.arguments.size != 1 || owner(call, setOf(LIVING_RENDERER)) == null) continue
                    val resolved = Neo2612Resolution.method(call, types)
                    if (!resolved.isStatic) continue
                    renderers = true
                    unitActions += {
                        val argument = call.getArgument(0)
                        val replacement = MethodCallExpr(StaticJavaParser.parseExpression("$pkg.LegacyLivingValues"), "isEntityUpsideDown")
                        call.replace(replacement)
                        replacement.addArgument(argument)
                    }
                }
            }
        }
        bindArmPoses(unit, unitActions)
    }

    /**
     * 1.21.1 HumanoidModel.ArmPose.THROW_SPEAR is the 26.1.2 THROW_TRIDENT: the trident throw pose (1.21.1 UseAnim.SPEAR,
     * 26.1.2 ItemUseAnimation.TRIDENT), with the same arm rotation in both HumanoidModel versions.
     */
    private fun bindArmPoses(unit: CompilationUnit, unitActions: MutableList<() -> Unit>) {
        fun armPose(type: ResolvedType?) = type != null && type.isReferenceType && type.asReferenceType().qualifiedName == ARM_POSE
        for (name in unit.findAll(NameExpr::class.java)) {
            if (name.nameAsString != "THROW_SPEAR") continue
            val entry = name.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.SwitchEntry
            val selector = entry?.parentNode?.orElse(null)?.let { owner ->
                (owner as? com.github.javaparser.ast.stmt.SwitchStmt)?.selector ?: (owner as? SwitchExpr)?.selector
            }
            val typed = if (selector != null) runCatching { Neo2612Resolution.type(selector, types) }.getOrNull()
                else runCatching { name.resolve().type }.getOrNull()
            if (!armPose(typed)) continue
            unitActions += { name.setName("THROW_TRIDENT") }
        }
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (access.nameAsString != "THROW_SPEAR") continue
            val field = runCatching { Neo2612Resolution.field(access, types) }.getOrNull() ?: continue
            if (!armPose(runCatching { field.type }.getOrNull())) continue
            unitActions += { access.setName("THROW_TRIDENT") }
        }
    }

    /**
     * Source entity classes that write the 1.21.1 Entity.noCulling field, which 26.1.2 removed: the outermost source
     * class of each hierarchy that writes it declares the field and answers the legacy culling contract.
     */
    private fun cullingFieldOwners(units: List<CompilationUnit>): Set<String> {
        val writers = linkedSetOf<String>()
        for (unit in units) for (expression in unit.findAll(Expression::class.java)) {
            if (!(expression is NameExpr && expression.nameAsString == "noCulling" ||
                    expression is FieldAccessExpr && expression.nameAsString == "noCulling" && expression.scope is ThisExpr)) continue
            val owner = expression.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            if (!isEntityField(expression)) continue
            owner.fullyQualifiedName.ifPresent { writers += it }
        }
        // A writer whose source superclass also writes inherits that field.
        return writers.filter { writer -> sourceSuperclasses(writer).none { it in writers } }.toSet()
    }

    private fun isEntityField(expression: Expression): Boolean = runCatching {
        val resolved = when (expression) {
            is NameExpr -> expression.resolve()
            is FieldAccessExpr -> Neo2612Resolution.field(expression, types)
            else -> return false
        }
        resolved.isField && resolved.asField().declaringType().qualifiedName == ENTITY
    }.getOrDefault(false)

    private fun sourceSuperclasses(name: String): List<String> {
        val result = mutableListOf<String>()
        var current: ResolvedReferenceTypeDeclaration? = declarations[name]?.let { runCatching { it.resolve() }.getOrNull() }
        while (current != null) {
            val declaration: ResolvedReferenceTypeDeclaration = current
            val superclass = runCatching { declaration.asClass().superClass.orElse(null) }.getOrNull() ?: break
            if (superclass.qualifiedName !in sourceTypes) break
            result += superclass.qualifiedName
            current = superclass.typeDeclaration.orElse(null)
        }
        return result
    }

    /**
     * A 1.21.1 vanilla render layer other than RenderLayer and EyesLayer (HumanoidArmorLayer, ItemInHandLayer,
     * CustomHeadLayer, SaddleLayer, ...) reads its parent through the 1.21.1 model and entity; it has no legacy class yet.
     */
    private fun bindVanillaLayerTypes(unit: CompilationUnit, masked: String, bound: Set<ClassOrInterfaceType>) {
        if (!masked.contains(LAYERS_PACKAGE) && unit.imports.none { it.nameAsString.startsWith(LAYERS_PACKAGE) }) return
        for (type in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (!type.nameAsString.endsWith("Layer") || type in bound) continue
            val name = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            require(!name.startsWith(LAYERS_PACKAGE) || name in RENDERERS || name in VANILLA_RENDERERS) {
                "The 1.21.1 vanilla layer ${name.substringAfterLast('.')} has no 26.1.2 legacy layer transport: ${type.findAncestor(Expression::class.java).orElse(null) ?: type}"
            }
        }
    }

    /**
     * The 26.1.2 HumanoidMobRenderer constructor adds the CustomHeadLayer, WingsLayer and ItemInHandLayer that the 1.21.1 one
     * added (CustomHeadLayer, ElytraLayer, ItemInHandLayer), as 26.1.2 layers of the legacy humanoid mob renderer. In a source
     * humanoid mob renderer's constructor, this.addLayer(new ItemInHandLayer<>(this, renderer)) or this.addLayer(new
     * CustomHeadLayer<>(this, context.getModelSet(), renderer)) added a second such layer that drew again: it becomes the same
     * 26.1.2 layer added again. A source layers.removeIf(predicate) of a legacy living renderer removes from the source
     * layers and the 26.1.2 layers both (the 1.21.1 list held both); its instanceof tests of these two layers test the
     * 26.1.2 classes of the same names that the 26.1.2 superclass added. Returns the layer type nodes these contracts bind.
     */
    private fun bindHumanoidLayers(unit: CompilationUnit, unitActions: MutableList<() -> Unit>): Set<ClassOrInterfaceType> {
        val bound = java.util.Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceType, Boolean>())
        fun chainOf(node: Node) = node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            ?.let { runCatching { it.resolve() }.getOrNull() }?.let(::ancestors).orEmpty()
        val itemInHand = LAYERS_PACKAGE + "ItemInHandLayer"
        val customHead = LAYERS_PACKAGE + "CustomHeadLayer"
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val name = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull()
            if (name != itemInHand && name != customHead) continue
            val add = creation.parentNode.orElse(null) as? MethodCallExpr ?: continue
            if (add.nameAsString != "addLayer" || add.arguments.size != 1 || add.scope.map { it !is ThisExpr }.orElse(false)) continue
            if (creation.anonymousClassBody.isPresent || creation.arguments.firstOrNull() !is ThisExpr) continue
            if (!creation.findAncestor(ConstructorDeclaration::class.java).isPresent || HUMANOID_MOB_RENDERER !in chainOf(creation)) continue
            val type = "$name<>"
            when {
                name == itemInHand && creation.arguments.size == 2 -> {
                    bound += creation.type
                    unitActions += { creation.replace(StaticJavaParser.parseExpression("new $type(this)")) }
                }
                name == customHead && creation.arguments.size == 3 -> {
                    val models = creation.getArgument(1) as? MethodCallExpr ?: continue
                    val context = models.takeIf { it.nameAsString == "getModelSet" && it.arguments.isEmpty() }?.scope?.orElse(null) ?: continue
                    val contextType = runCatching { Neo2612Resolution.type(context, types) }.getOrNull()
                        ?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
                    if (!effectFree(context) || contextType != "net.minecraft.client.renderer.entity.EntityRendererProvider.Context") continue
                    bound += creation.type
                    unitActions += { creation.replace(StaticJavaParser.parseExpression("new $type(this, $context.getModelSet(), $context.getPlayerSkinRenderCache())")) }
                }
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "removeIf" || call.arguments.size != 1) continue
            val scope = call.scope.orElse(null) ?: continue
            val field = when (scope) {
                is FieldAccessExpr -> if (scope.scope is ThisExpr && scope.nameAsString == "layers") runCatching { Neo2612Resolution.field(scope, types) }.getOrNull() else null
                is NameExpr -> if (scope.nameAsString == "layers") runCatching { scope.resolve() }.getOrNull() else null
                else -> null
            } ?: continue
            if (!field.isField || field.asField().declaringType().qualifiedName != LIVING_RENDERER) continue
            val predicate = call.getArgument(0)
            for (test in predicate.findAll(InstanceOfExpr::class.java)) {
                val tested = test.type as? ClassOrInterfaceType ?: continue
                val testedName = runCatching { tested.resolve().asReferenceType().qualifiedName }.getOrNull()
                if (testedName == itemInHand || testedName == customHead) bound += tested
            }
            renderers = true
            unitActions += {
                val replacement = MethodCallExpr(ThisExpr(), "removeLayers")
                call.replace(replacement)
                replacement.addArgument(predicate)
            }
        }
        return bound
    }

    private fun bindLegacyMiscVanillaLayers(unit: CompilationUnit, unitActions: MutableList<() -> Unit>): Set<ClassOrInterfaceType> {
        val bound = java.util.Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceType, Boolean>())
        val customHead = LAYERS_PACKAGE + "CustomHeadLayer"
        val villagerProfession = LAYERS_PACKAGE + "VillagerProfessionLayer"
        val crossedArms = LAYERS_PACKAGE + "CrossedArmsItemLayer"
        val itemInHand = LAYERS_PACKAGE + "ItemInHandLayer"
        fun isPureHandRenderer(expr: Expression) = effectFree(expr) ||
            (expr is MethodCallExpr && expr.nameAsString == "getItemInHandRenderer" && expr.arguments.isEmpty() &&
                expr.scope.map { effectFree(it) }.orElse(true))
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.anonymousClassBody.isPresent || creation.arguments.firstOrNull() !is ThisExpr) continue
            val name = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: continue
            if (name != customHead && name != villagerProfession && name != crossedArms && name != itemInHand) continue
            val enclosing = creation.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val decl = runCatching { enclosing.resolve() }.getOrNull() ?: continue
            val chain = ancestors(decl)
            if (LIVING_RENDERER !in chain || HUMANOID_MOB_RENDERER in chain) continue
            var current: com.github.javaparser.resolution.types.ResolvedReferenceType? =
                com.github.javaparser.resolution.model.typesystem.ReferenceTypeImpl(decl)
            var livingAncestor: com.github.javaparser.resolution.types.ResolvedReferenceType? = null
            while (current != null) {
                if (current.qualifiedName == LIVING_RENDERER) { livingAncestor = current; break }
                val cls = current.typeDeclaration.orElse(null) as? com.github.javaparser.resolution.declarations.ResolvedClassDeclaration ?: break
                val sup = runCatching { cls.superClass.orElse(null) }.getOrNull() ?: break
                current = current.useThisTypeParametersOnTheGivenType(sup).takeIf { it.isReferenceType }?.asReferenceType()
            }
            val typeArgs = livingAncestor?.typeParametersValues() ?: continue
            if (typeArgs.size != 2 || !typeArgs[0].isReferenceType || !typeArgs[1].isReferenceType) continue
            val entityAncestors = ancestors(typeArgs[0].asReferenceType().typeDeclaration.orElse(null) ?: continue)
            val modelAncestors = ancestors(typeArgs[1].asReferenceType().typeDeclaration.orElse(null) ?: continue)
            when (name) {
                customHead -> {
                    if (HEADED_MODEL !in modelAncestors || creation.arguments.size !in setOf(3, 6)) continue
                    if (!isPureHandRenderer(creation.arguments.last())) continue
                    bound += creation.type
                    vanillaRenderers += "LegacyCustomHeadLayer"
                    items = true
                    renderers = true
                    unitActions += {
                        val args = creation.arguments.map { it.clone() }
                        val replacement = if (args.size == 3) {
                            "new $pkg.LegacyCustomHeadLayer<>(${args[0]}, ${args[1]})"
                        } else {
                            "new $pkg.LegacyCustomHeadLayer<>(${args[0]}, ${args[1]}, ${args[2]}, ${args[3]}, ${args[4]})"
                        }
                        creation.replace(StaticJavaParser.parseExpression(replacement))
                    }
                }
                villagerProfession -> {
                    if ("net.minecraft.world.entity.npc.VillagerDataHolder" !in entityAncestors ||
                        "net.minecraft.client.model.VillagerHeadModel" !in modelAncestors ||
                        creation.arguments.size != 3) continue
                    bound += creation.type
                    vanillaRenderers += "LegacyVillagerProfessionLayer"
                    vanillaModels += "LegacyVillagerHeadModel"
                    renderers = true
                    unitActions += {
                        val args = creation.arguments.map { it.clone() }
                        creation.replace(StaticJavaParser.parseExpression("new $pkg.LegacyVillagerProfessionLayer<>(${args[0]}, ${args[1]}, ${args[2]})"))
                    }
                }
                crossedArms -> {
                    if (creation.arguments.size != 2 || !isPureHandRenderer(creation.getArgument(1))) continue
                    bound += creation.type
                    vanillaRenderers += "LegacyCrossedArmsItemLayer"
                    items = true
                    renderers = true
                    unitActions += {
                        val arg0 = creation.getArgument(0).clone()
                        creation.replace(StaticJavaParser.parseExpression("new $pkg.LegacyCrossedArmsItemLayer<>($arg0)"))
                    }
                }
                itemInHand -> {
                    if (ARMED_MODEL !in modelAncestors || creation.arguments.size != 2 || !isPureHandRenderer(creation.getArgument(1))) continue
                    bound += creation.type
                    vanillaRenderers += "LegacyItemInHandLayer"
                    items = true
                    renderers = true
                    unitActions += {
                        val arg0 = creation.getArgument(0).clone()
                        creation.replace(StaticJavaParser.parseExpression("new $pkg.LegacyItemInHandLayer<>($arg0)"))
                    }
                }
            }
        }
        return bound
    }

    /**
     * A mixin interface of a 1.21.1 vanilla model, renderer or layer is applied to the 26.1.2 vanilla class; outside
     * mixins that type is the generated legacy class, which does not carry the mixin, so a cast to (or test for) the
     * interface would fail on the legacy instance.
     */
    private fun bindMixinInterfaces(unit: CompilationUnit) {
        if (mixinInterfaces.isEmpty()) return
        val tests = unit.findAll(CastExpr::class.java).map { it.type to it as Expression } +
            unit.findAll(InstanceOfExpr::class.java).map { it.type to it as Expression }
        for ((type, expression) in tests) {
            if (claimed(expression) || legacyHatLayer?.retiresAccessorCall(expression) == true) continue
            val name = runCatching { type.resolve().takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName }.getOrNull() ?: continue
            val target = mixinInterfaces[name] ?: continue
            val implementation = accessorImplementations.getValue(name)
            if (implementation is AccessorImplementation) {
                implementedAccessors[name] = implementation
                continue
            }
            throw IllegalArgumentException("Mixin interface ${name.substringAfterLast('.')} applies to the 26.1.2 vanilla ${target.substringAfterLast('.')}, " +
                "not to the generated legacy ${target.substringAfterLast('.')} this code holds, which mirrors none of it ($implementation): $expression")
        }
    }

    /**
     * A source entity renderer extending a concrete 1.21.1 vanilla renderer (SpiderRenderer, BoatRenderer, ...) overrides
     * 1.21.1 hooks of a class that 26.1.2 rebuilt on render states; only the renderers with a legacy class carry them.
     */
    private fun bindVanillaRendererBases(unit: CompilationUnit) {
        for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (declaration.isInterface) continue
            val superclass = declaration.extendedTypes.firstOrNull() ?: continue
            if (!superclass.nameAsString.endsWith("Renderer")) continue
            val base = runCatching { superclass.resolve().asReferenceType() }.getOrNull() ?: continue
            val name = base.qualifiedName
            if (!name.startsWith(ENTITY_RENDERER.substringBeforeLast('.') + ".") || name.startsWith(LAYERS_PACKAGE) ||
                name in RENDERERS || name in VANILLA_RENDERERS) continue
            val entityRenderer = runCatching { base.allAncestors.any { it.qualifiedName == ENTITY_RENDERER } }.getOrDefault(false)
            require(!entityRenderer) {
                "Source renderer ${declaration.nameAsString} extends the 1.21.1 vanilla renderer ${name.substringAfterLast('.')}, which has no 26.1.2 legacy renderer transport"
            }
        }
    }

    /**
     * 1.21.1 HumanoidArmorLayer(parent, inner, outer, context.getModelManager()) becomes the legacy armor layer with the
     * provider context (the 1.21.1 model manager only supplied the trim atlas; 26.1.2 equipment assets and the trim atlas
     * come from the context). The legacy layer draws armor through the 26.1.2 equipment assets, so a project declaring
     * its own armor materials needs their equipment assets in the port.
     */
    private fun bindArmorLayers(unit: CompilationUnit, unitActions: MutableList<() -> Unit>) {
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (creation.type.nameAsString != HUMANOID_ARMOR_LAYER.substringAfterLast('.')) continue
            if (runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() != HUMANOID_ARMOR_LAYER) continue
            require(creation.arguments.size == 4 && !creation.anonymousClassBody.isPresent) {
                "Only the 1.21.1 four-argument HumanoidArmorLayer constructor has a legacy layer transport: $creation"
            }
            val manager = creation.getArgument(3) as? MethodCallExpr
            val context = manager?.takeIf { it.nameAsString == "getModelManager" && it.arguments.isEmpty() }?.scope?.orElse(null)
            val contextType = context?.let { runCatching { Neo2612Resolution.type(it, types) }.getOrNull() }
                ?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
            require(context != null && effectFree(context) && contextType == "net.minecraft.client.renderer.entity.EntityRendererProvider.Context") {
                "The legacy armor layer takes the 26.1.2 equipment assets and trim atlas from the provider context; " +
                    "its model manager argument must be an effect-free EntityRendererProvider.Context#getModelManager(): $creation"
            }
            armorSites.getOrPut(unit) { mutableListOf() } += creation.toString()
            unitActions += { manager.replace(context) }
        }
        for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val superclass = declaration.extendedTypes.firstOrNull() ?: continue
            if (superclass.nameAsString != HUMANOID_ARMOR_LAYER.substringAfterLast('.')) continue
            require(runCatching { superclass.resolve().asReferenceType().qualifiedName }.getOrNull() != HUMANOID_ARMOR_LAYER) {
                "A source subclass of the 1.21.1 HumanoidArmorLayer has no legacy armor layer transport: ${declaration.nameAsString}"
            }
        }
    }

    /**
     * The 1.21.1 HumanoidMobRenderer(context, model, shadow, scaleX, scaleY, scaleZ) scales a head item; 26.1.2 scales it
     * horizontally only (CustomHeadLayer.Transforms.horizontalScale), so the scale must be a literal with y 1 and x equal to z.
     */
    private fun bindHumanoidHeadScale(unit: CompilationUnit) {
        for (call in unit.findAll(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java)) {
            if (call.isThis || call.arguments.size != 6) continue
            val declaration = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
            val superclass = declaration.extendedTypes.firstOrNull() ?: continue
            if (runCatching { superclass.resolve().asReferenceType().qualifiedName }.getOrNull() != HUMANOID_MOB_RENDERER) continue
            val scale = call.arguments.drop(3).map { argument ->
                when (argument) {
                    is DoubleLiteralExpr -> argument.asDouble()
                    is IntegerLiteralExpr -> argument.asNumber().toDouble()
                    else -> null
                }
            }
            require(scale.none { it == null } && scale[1] == 1.0 && scale[0] == scale[2]) {
                "A 1.21.1 humanoid head item scale has no 26.1.2 transform unless it is literal with y 1 and x equal to z: $call"
            }
        }
    }

    /**
     * A bake of a 1.21.1 vanilla layer with a legacy model definition (ModelLayers.RABBIT through
     * EntityRendererProvider.Context or EntityModelSet) bakes that 1.21.1 definition instead. Another vanilla layer
     * handed straight to a legacy vanilla model fails closed: its 26.1.2 mesh is not the one the model was made for.
     */
    private fun bindVanillaLayers(unit: CompilationUnit, unitActions: MutableList<() -> Unit>) {
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "bakeLayer" || call.arguments.size != 1) continue
            val argument = call.arguments[0]
            val field = (argument as? FieldAccessExpr)?.nameAsString ?: (argument as? NameExpr)?.nameAsString ?: continue
            val resolved = runCatching {
                when (argument) {
                    is FieldAccessExpr -> Neo2612Resolution.field(argument, types)
                    else -> argument.asNameExpr().resolve()
                }
            }.getOrNull()
            val vanilla = if (resolved != null) resolved.isField && resolved.asField().declaringType().qualifiedName == MODEL_LAYERS
                else (argument as? FieldAccessExpr)?.scope?.toString()?.let { it == MODEL_LAYERS ||
                    it == "ModelLayers" && unit.imports.any { import -> !import.isStatic && import.nameAsString == MODEL_LAYERS } } == true
            if (!vanilla) continue
            val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
            require(owner in setOf(
                "net.minecraft.client.renderer.entity.EntityRendererProvider.Context",
                "net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider.Context",
                "net.minecraft.client.model.geom.EntityModelSet"
            )) {
                "Cannot prove that $call bakes the vanilla layer registry"
            }
            val legacy = LEGACY_LAYERS[field]
            if (legacy == null) {
                val created = (call.parentNode.orElse(null) as? ObjectCreationExpr)?.takeIf { creation -> creation.arguments.any { it === call } }
                val model = created?.let { runCatching { it.type.resolve().asReferenceType().qualifiedName }.getOrNull() }
                require(model == null || model !in VANILLA_MODELS) {
                    "A 1.21.1 vanilla model baked from the 26.1.2 vanilla layer ModelLayers.$field has no 1.21.1 mesh: $created"
                }
                continue
            }
            require(call.scope.map(::effectFree).orElse(true)) { "Vanilla layer bake receiver has evaluation effects that need a separate rule: $call" }
            models = true
            vanillaModels += legacy.first
            // A pig saddle drawing the 26.1.2 pig saddle texture (64 high, its top the 1.21.1 image) bakes at texture height 64.
            val definition = if (call in saddles.tallVanillaBakes && field == Neo2612LegacySaddles.PIG_SADDLE_LAYER)
                legacy.second.removeSuffix(")") + ", 64)" else legacy.second
            layerNotes += unit to ":${call.begin.map { it.line }.orElse(0)}: `ModelLayers.$field` " +
                "bakes its 1.21.1 vanilla definition `${definition.replace("@C@", legacy.first)}`; a third-party replacement of that vanilla " +
                "layer definition (EntityRenderersEvent.RegisterLayerDefinitions) would not apply"
            unitActions += { call.replace(StaticJavaParser.parseExpression(definition.replace("@C@", "$pkg.${legacy.first}") + ".bakeRoot()")) }
        }
        // Delegating this(ctx, ModelLayers.X, ...) constructors whose target constructor only passes ctx.bakeLayer(param) to super(...)
        for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            for (ctor in cls.constructors) {
                val inv = ctor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ?: continue
                if (!inv.isThis || ctor.body.statements.size != 1) continue
                val layerArgs = inv.arguments.mapIndexedNotNull { idx, arg ->
                    val field = (arg as? FieldAccessExpr)?.nameAsString ?: (arg as? NameExpr)?.nameAsString ?: return@mapIndexedNotNull null
                    val legacy = LEGACY_LAYERS[field] ?: return@mapIndexedNotNull null
                    val resolved = runCatching {
                        when (arg) {
                            is FieldAccessExpr -> Neo2612Resolution.field(arg, types)
                            else -> arg.asNameExpr().resolve()
                        }
                    }.getOrNull()
                    val vanilla = if (resolved != null) resolved.isField && resolved.asField().declaringType().qualifiedName == MODEL_LAYERS
                    else (arg as? FieldAccessExpr)?.scope?.toString()?.let {
                        it == MODEL_LAYERS || (it == "ModelLayers" && unit.imports.any { imp -> !imp.isStatic && imp.nameAsString == MODEL_LAYERS })
                    } == true
                    if (vanilla) idx to (field to legacy) else null
                }
                if (layerArgs.isEmpty()) continue
                val targetCtor = cls.constructors.singleOrNull { it !== ctor && it.parameters.size == inv.arguments.size } ?: continue
                val targetSuper = targetCtor.body.statements.singleOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ?: continue
                if (targetSuper.isThis) continue
                val layerByParam = layerArgs.associate { (idx, pair) -> targetCtor.getParameter(idx).nameAsString to pair }
                val paramMap = targetCtor.parameters.mapIndexed { idx, p -> p.nameAsString to inv.getArgument(idx) }.toMap()
                val ctxParamNames = targetCtor.parameters.filter { p ->
                    runCatching { p.type.resolve().describe() }.getOrNull() in setOf(
                        "net.minecraft.client.renderer.entity.EntityRendererProvider.Context",
                        "net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider.Context",
                        "net.minecraft.client.model.geom.EntityModelSet"
                    )
                }.map { it.nameAsString }.toSet()
                val bakeCalls = targetSuper.findAll(MethodCallExpr::class.java).filter { call ->
                    call.nameAsString == "bakeLayer" && call.arguments.size == 1 &&
                        (call.getArgument(0) as? NameExpr)?.nameAsString in layerByParam &&
                        (call.scope.orElse(null) as? NameExpr)?.nameAsString in ctxParamNames
                }
                if (bakeCalls.size != layerByParam.size) continue
                val allUsesAreBake = targetSuper.findAll(NameExpr::class.java).filter { it.nameAsString in layerByParam }
                    .all { use -> bakeCalls.any { it.getArgument(0) === use } }
                if (!allUsesAreBake) continue
                val ctxArgOk = bakeCalls.all { call ->
                    val ctxName = (call.scope.get() as NameExpr).nameAsString
                    paramMap[ctxName]?.let(::effectFree) == true
                }
                if (!ctxArgOk) continue
                models = true
                layerArgs.forEach { (_, pair) ->
                    val (field, legacy) = pair
                    vanillaModels += legacy.first
                    layerNotes += unit to ":${inv.begin.map { it.line }.orElse(0)}: `ModelLayers.$field` " +
                        "bakes its 1.21.1 vanilla definition `${legacy.second.replace("@C@", legacy.first)}`; delegated constructor inlined"
                }
                val newSuper = targetSuper.clone()
                for (call in newSuper.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString == "bakeLayer" && call.arguments.size == 1 &&
                        (call.getArgument(0) as? NameExpr)?.nameAsString in layerByParam &&
                        (call.scope.orElse(null) as? NameExpr)?.nameAsString in ctxParamNames
                    ) {
                        val (_, legacy) = layerByParam.getValue((call.getArgument(0) as NameExpr).nameAsString)
                        call.replace(StaticJavaParser.parseExpression(legacy.second.replace("@C@", "$pkg.${legacy.first}") + ".bakeRoot()"))
                    }
                }
                for (use in newSuper.findAll(NameExpr::class.java).toList()) {
                    val replacementArg = paramMap[use.nameAsString] ?: continue
                    if (use.parentNode.isPresent && (use.parentNode.orElse(null) as? FieldAccessExpr)?.name !== use.name) {
                        use.replace(replacementArg.clone())
                    }
                }
                unitActions += {
                    inv.replace(newSuper)
                }
            }
        }
    }

    /**
     * 1.21.1 Entity culling on 26.1.2: the removed noCulling field becomes a field of its outermost source writer, an
     * override of the removed getBoundingBoxForCulling() stays a source method, and both answer {@code LegacyCulling},
     * which legacy renderers consult. A super call of the removed method takes its 1.21.1 vanilla default; any other
     * caller asks the contract. A noCulling access on a receiver without such a field has no 26.1.2 counterpart.
     */
    private fun bindCulling(unit: CompilationUnit, owners: Set<String>) {
        val unitActions = actions.getOrPut(unit) { mutableListOf() }
        val contract = "$entityPkg.LegacyCulling"
        for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val name = declaration.fullyQualifiedName.orElse(null) ?: continue
            val field = name in owners
            val box = declaration.methods.firstOrNull { it.nameAsString == "getBoundingBoxForCulling" && it.parameters.isEmpty() && !it.isStatic }
                ?.takeIf { _ -> runCatching { declaration.resolve().getAllAncestors().any { it.qualifiedName == ENTITY } }.getOrDefault(false) }
            if (!field && box == null) continue
            culling = true
            val inherited = sourceSuperclasses(name).any { superclass ->
                superclass in owners || declarations[superclass]?.methods?.any { it.nameAsString == "getBoundingBoxForCulling" && it.parameters.isEmpty() } == true
            }
            unitActions += {
                if (field) {
                    declaration.members.addFirst(StaticJavaParser.parseBodyDeclaration("public boolean noCulling;"))
                    declaration.addMember(StaticJavaParser.parseBodyDeclaration("@Override public boolean modporterNoCulling() { return this.noCulling; }"))
                }
                if (box != null) {
                    box.annotations.filter { it.nameAsString in setOf("Override", "java.lang.Override") }.forEach { it.remove() }
                    if (!inherited) declaration.addMember(StaticJavaParser.parseBodyDeclaration(
                        "@Override public net.minecraft.world.phys.AABB modporterCullingBox() { return this.getBoundingBoxForCulling(); }"))
                }
                // The lexical printer loses the clause spacing when members are added after an implemented type.
                if (!inherited) declaration.addImplementedType(contract)
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getBoundingBoxForCulling" || call.arguments.isNonEmpty) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName !in setOf(ENTITY, "net.minecraft.world.entity.LivingEntity")) continue
            culling = true
            val scope = call.scope.orElse(null)
            unitActions += {
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(contract),
                    if (scope is SuperExpr) "vanillaCullingBox" else "cullingBox")
                call.replace(replacement)
                replacement.addArgument(if (scope == null || scope is SuperExpr) ThisExpr() else scope)
            }
        }
        for (expression in unit.findAll(Expression::class.java)) {
            if (!(expression is NameExpr && expression.nameAsString == "noCulling" || expression is FieldAccessExpr && expression.nameAsString == "noCulling")) continue
            if (!isEntityField(expression)) continue
            val owner = when (expression) {
                is FieldAccessExpr -> if (expression.scope is ThisExpr) expression.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.fullyQualifiedName?.orElse(null)
                    else runCatching { Neo2612Resolution.type(expression.scope, types) }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
                else -> expression.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.fullyQualifiedName?.orElse(null)
            }
            require(owner != null && (owner in owners || sourceSuperclasses(owner).any { it in owners })) {
                "Entity noCulling of a type without a source noCulling field has no 26.1.2 counterpart: $expression"
            }
        }
    }

    /**
     * 1.21.1 item rendering inside a legacy entity renderer or layer: the renderer's ItemRenderer (from the provider
     * context or Minecraft) becomes the generated entity item renderer, whose renderStatic submits into the running
     * entity submission. Only the 8-argument renderStatic into the body's own buffers has that contract.
     */
    private fun bindItemRendering(unit: CompilationUnit, unitActions: MutableList<() -> Unit>,
                                  legacyClasses: Set<ClassOrInterfaceDeclaration>, submissionBuffers: Set<Parameter>) {
        fun inLegacy(node: Node) = node.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { it in legacyClasses } == true
        val target = "$pkg.LegacyEntityItemRenderer"
        // A private helper's buffers parameter is the submission's when every call of the helper passes proven buffers.
        val proven = java.util.Collections.newSetFromMap(IdentityHashMap<Parameter, Boolean>()).apply { addAll(submissionBuffers) }
        fun parameterOf(expression: Expression): Parameter? = (expression as? NameExpr)?.let { name ->
            runCatching { name.resolve().toAst().orElse(null) }.getOrNull() as? Parameter
        }
        val helpers = legacyClasses.flatMap { type -> type.methods.filter { it.isPrivate && !isLegacyRender(it) && !isLayerRender(it) } }
        val referenced = unit.findAll(MethodReferenceExpr::class.java).map { it.identifier }.toSet()
        val calls = unit.findAll(MethodCallExpr::class.java)
        var changed = true
        while (changed) {
            changed = false
            for (helper in helpers) {
                if (helper.nameAsString in referenced) continue
                val named = calls.filter { it.nameAsString == helper.nameAsString }
                val bound = named.map { call -> call to runCatching { call.resolve().toAst().orElse(null) }.getOrNull() }
                // An unresolved call of the same name may be a hidden site; the helper then stays unproven.
                if (bound.any { it.second == null }) continue
                val sites = bound.filter { it.second === helper }.map { it.first }
                if (sites.isEmpty()) continue
                for ((index, parameter) in helper.parameters.withIndex()) {
                    if (parameter in proven || reassigned(helper, parameter) ||
                        runCatching { parameter.type.resolve().describe() }.getOrNull() != MULTI_BUFFER_SOURCE) continue
                    if (sites.all { site -> site.arguments.size == helper.parameters.size && parameterOf(site.getArgument(index)) in proven }) {
                        proven += parameter
                        changed = true
                    }
                }
            }
        }
        val gui3dHandled = java.util.Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (!inLegacy(call) || call.nameAsString != "isGui3d" || call.arguments.isNotEmpty()) continue
            val getItemModel = call.scope.orElse(null) as? MethodCallExpr ?: continue
            if (getItemModel.nameAsString != "getItemModel" || getItemModel.arguments.size != 1 ||
                owner(getItemModel, setOf("net.minecraft.client.renderer.ItemModelShaper")) == null) continue
            val argType = runCatching { Neo2612Resolution.type(getItemModel.getArgument(0), types).describe() }.getOrNull()
            if (argType != "net.minecraft.world.item.ItemStack") continue
            val getShaper = getItemModel.scope.orElse(null) as? MethodCallExpr ?: continue
            if (getShaper.nameAsString != "getItemModelShaper" || getShaper.arguments.isNotEmpty() ||
                owner(getShaper, setOf(ITEM_RENDERER)) != ITEM_RENDERER) continue
            val getRenderer = getShaper.scope.orElse(null) as? MethodCallExpr ?: continue
            if (getRenderer.nameAsString != "getItemRenderer" || getRenderer.arguments.isNotEmpty() ||
                owner(getRenderer, ITEM_RENDERER_OWNERS) == null) continue
            if (!getRenderer.scope.map(::effectFree).orElse(true)) continue
            gui3dHandled += getRenderer
            gui3dHandled += getShaper
            renderers = true
            items = true
            unitActions += {
                val stackArg = getItemModel.getArgument(0).clone()
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(target), "isGui3d").addArgument(stackArg)
                call.replace(replacement)
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call in gui3dHandled) continue
            // 1.21.1 ItemRenderer.getArmorFoilBuffer is a pure static helper over any MultiBufferSource; bind it even outside legacy renderers (e.g. RenderLivingEvent listeners).
            if (call.nameAsString == "getArmorFoilBuffer" && call.arguments.size == 3 && owner(call, setOf(ITEM_RENDERER)) == ITEM_RENDERER) {
                val resolved = Neo2612Resolution.method(call, types)
                val signature = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
                if (signature == ARMOR_FOIL_BUFFER && resolved.isStatic) {
                    renderers = true
                    items = true
                    armorFoilCalls += call
                    unitActions += {
                        val arguments = call.arguments.toList()
                        val replacement = MethodCallExpr(StaticJavaParser.parseExpression(target), "getArmorFoilBuffer")
                        call.replace(replacement)
                        arguments.forEach { replacement.addArgument(it) }
                    }
                    continue
                }
            }
            if (!inLegacy(call)) continue
            when (call.nameAsString) {
                "getItemInHandRenderer" -> {
                    if (call.arguments.isNotEmpty() || owner(call, setOf(DISPATCHER)) != DISPATCHER) continue
                    val dispatcher = call.scope.orElse(null) as? MethodCallExpr ?: continue
                    val minecraft = dispatcher.scope.orElse(null) as? MethodCallExpr ?: continue
                    if (dispatcher.nameAsString != "getEntityRenderDispatcher" || dispatcher.arguments.isNotEmpty() ||
                        minecraft.nameAsString != "getInstance" || minecraft.arguments.isNotEmpty() ||
                        owner(dispatcher, setOf("net.minecraft.client.Minecraft")) == null ||
                        owner(minecraft, setOf("net.minecraft.client.Minecraft")) == null) continue
                    val render = call.parentNode.orElse(null) as? MethodCallExpr ?: continue
                    if (render.nameAsString != "renderItem" || render.arguments.size != 7 || render.scope.orElse(null) !== call ||
                        owner(render, setOf(IN_HAND_RENDERER)) == null) continue
                    require(parameterOf(render.getArgument(5)) in proven) {
                        "A legacy in-hand draw must use the current render submission's buffers: $render"
                    }
                    renderers = true
                    items = true
                    unitActions += {
                        val factory = MethodCallExpr(StaticJavaParser.parseExpression("$target.InHand"), "fromClient")
                        check(call.replace(factory.addArgument(minecraft.clone())))
                    }
                }
                "getItemRenderer" -> {
                    if (call.arguments.isNonEmpty || owner(call, ITEM_RENDERER_OWNERS) == null) continue
                    require(call.scope.map(::effectFree).orElse(true)) {
                        "Item renderer receiver has evaluation effects that need a separate rule: $call"
                    }
                    renderers = true
                    items = true
                    unitActions += { call.replace(StaticJavaParser.parseExpression("$target.instance()")) }
                }
                in ITEM_RENDERER_METHODS.keys -> {
                    if (call.arguments.size !in ITEM_RENDERER_METHODS.getValue(call.nameAsString) || owner(call, setOf(ITEM_RENDERER)) != ITEM_RENDERER) continue
                    val resolved = Neo2612Resolution.method(call, types)
                    val signature = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
                    // 1.21.1 ItemRenderer.getArmorFoilBuffer (a static helper over any buffers) is LegacyEntityItemRenderer's copy.
                    if (call.nameAsString == "getArmorFoilBuffer" && signature == ARMOR_FOIL_BUFFER && resolved.isStatic) {
                        renderers = true
                        items = true
                        armorFoilCalls += call
                        unitActions += {
                            val arguments = call.arguments.toList()
                            val replacement = MethodCallExpr(StaticJavaParser.parseExpression(target), "getArmorFoilBuffer")
                            call.replace(replacement)
                            arguments.forEach { replacement.addArgument(it) }
                        }
                        continue
                    }
                    require(call.nameAsString == "renderStatic" && (signature == RENDER_STATIC || signature == RENDER_STATIC_HELD)) {
                        "Legacy entity item rendering has no 26.1.2 contract for ItemRenderer.${call.nameAsString}: $call"
                    }
                    val buffers = parameterOf(call.getArgument(5))
                    require(buffers != null && buffers in proven) {
                        "Legacy entity item rendering needs the render body's own submission buffers: $call"
                    }
                    items = true
                }
            }
        }
        val inHandFields = bindInHandFields(unit, unitActions, ::inLegacy, target)
        // A 1.21.1 ItemInHandRenderer a legacy body makes in a local only to call renderItem(7) on it: LegacyEntityItemRenderer.InHand.
        for (type in unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == IN_HAND_RENDERER.substringAfterLast('.') }) {
            if (type in inHandFields) continue
            if (!inLegacy(type) || runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() != IN_HAND_RENDERER) continue
            // The created type of a bound local is bound with its declaration.
            val made = type.parentNode.orElse(null) as? ObjectCreationExpr
            if (made != null && made.type === type && (made.parentNode.orElse(null) as? com.github.javaparser.ast.body.VariableDeclarator)
                    ?.let { owner -> owner.initializer.orElse(null) === made && owner.type is ClassOrInterfaceType &&
                        (owner.type as ClassOrInterfaceType).nameAsString == type.nameAsString } == true) continue
            val declarator = type.parentNode.orElse(null) as? com.github.javaparser.ast.body.VariableDeclarator
            val initExpr = declarator?.initializer?.orElse(null)
            val creation = initExpr as? ObjectCreationExpr
            val dispatcherInHandCall = (initExpr as? MethodCallExpr)?.takeIf { c ->
                c.nameAsString == "getItemInHandRenderer" && c.arguments.isEmpty() && owner(c, setOf(DISPATCHER)) == DISPATCHER &&
                    (c.scope.orElse(null) as? MethodCallExpr)?.let { disp ->
                        disp.nameAsString == "getEntityRenderDispatcher" && disp.arguments.isEmpty() &&
                            owner(disp, setOf("net.minecraft.client.Minecraft")) != null &&
                            (disp.scope.orElse(null) as? MethodCallExpr)?.let { mc ->
                                mc.nameAsString == "getInstance" && mc.arguments.isEmpty() &&
                                    owner(mc, setOf("net.minecraft.client.Minecraft")) != null
                            } == true
                    } == true
            }
            val method = declarator?.findAncestor(MethodDeclaration::class.java)?.orElse(null)
            val uses = method?.findAll(NameExpr::class.java)?.filter { it.nameAsString == declarator.nameAsString }.orEmpty()
            val allRenderItem7 = uses.isNotEmpty() && uses.all { use ->
                (use.parentNode.orElse(null) as? MethodCallExpr)?.let {
                    it.scope.orElse(null) === use && it.nameAsString == "renderItem" && it.arguments.size == 7
                } == true
            }
            if (declarator != null && declarator.type === type && dispatcherInHandCall != null && method != null && allRenderItem7) {
                val allProvenBuffers = uses.all { use ->
                    val render = use.parentNode.get() as MethodCallExpr
                    parameterOf(render.getArgument(5)) in proven
                }
                require(allProvenBuffers) {
                    "A legacy in-hand draw must use the current render submission's buffers: $declarator"
                }
                val minecraft = (dispatcherInHandCall.scope.get() as MethodCallExpr).scope.get() as MethodCallExpr
                renderers = true
                items = true
                unitActions += {
                    retypeLocal(declarator, StaticJavaParser.parseClassOrInterfaceType("$target.InHand"))
                    val factory = MethodCallExpr(StaticJavaParser.parseExpression("$target.InHand"), "fromClient")
                        .addArgument(minecraft.clone())
                    check(dispatcherInHandCall.replace(factory)) { "ItemInHandRenderer dispatcher call left its declaration: $dispatcherInHandCall" }
                }
                unit.imports.filter { it.nameAsString == IN_HAND_RENDERER }.forEach { imported -> unitActions += { imported.remove() } }
                continue
            }
            require(declarator != null && declarator.type === type && creation != null && creation.arguments.size == 3 &&
                !creation.anonymousClassBody.isPresent && method != null && allRenderItem7) {
                "A 1.21.1 ItemInHandRenderer in a legacy render body has a 26.1.2 transport only as a local made with its 3-argument " +
                    "constructor and used only for renderItem(7 arguments), or as a private final field of the renderer context's " +
                    "item in hand renderer: ${type.parentNode.orElse(type)}"
            }
            renderers = true
            items = true
            unitActions += {
                // The lexical printer does not observe a creation's type token: the creation is made anew with its arguments.
                val arguments = creation.arguments.toList()
                retypeLocal(declarator, StaticJavaParser.parseClassOrInterfaceType("$target.InHand"))
                val fresh = ObjectCreationExpr(null, StaticJavaParser.parseClassOrInterfaceType("$target.InHand"),
                    com.github.javaparser.ast.NodeList(arguments))
                check(creation.replace(fresh)) { "ItemInHandRenderer creation left its declaration: $creation" }
            }
            unit.imports.filter { it.nameAsString == IN_HAND_RENDERER }.forEach { imported -> unitActions += { imported.remove() } }
        }
        var retained = false
        var rewritten = false
        for (reference in unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == ITEM_RENDERER.substringAfterLast('.') }) {
            if (runCatching { reference.resolve().asReferenceType().qualifiedName }.getOrNull() != ITEM_RENDERER) continue
            if (!inLegacy(reference)) { retained = true; continue }
            rewritten = true
            renderers = true
            items = true
            // Variable, parameter and return types may be lexical phantoms; replace them through their owner.
            val variable = reference.findAncestor(com.github.javaparser.ast.body.VariableDeclarator::class.java).orElse(null)?.takeIf { it.type === reference }
            val parameter = (reference.parentNode.orElse(null) as? Parameter)?.takeIf { it.type === reference }
            val method = (reference.parentNode.orElse(null) as? MethodDeclaration)?.takeIf { it.type === reference }
            unitActions += {
                when {
                    variable != null -> variable.setType(StaticJavaParser.parseClassOrInterfaceType(target))
                    parameter != null -> parameter.setType(StaticJavaParser.parseClassOrInterfaceType(target))
                    method != null -> method.setType(StaticJavaParser.parseClassOrInterfaceType(target))
                    else -> reference.replace(StaticJavaParser.parseClassOrInterfaceType(target))
                }
            }
        }
        // 26.1.2 has no ItemRenderer: its import goes once every use is rewritten, the foil buffer calls by their
        // api-types.json delta to ItemFeatureRenderer.getFoilBuffer.
        val names = unit.findAll(NameExpr::class.java).filter { it.nameAsString == ITEM_RENDERER.substringAfterLast('.') }
        val foil = names.filter { name ->
            (name.parentNode.orElse(null) as? MethodCallExpr)?.let { it.scope.orElse(null) === name &&
                (it.nameAsString in FOIL_BUFFERS || it in armorFoilCalls) } == true
        }
        if ((rewritten || foil.isNotEmpty()) && !retained && names.size == foil.size) {
            unit.imports.filter { it.nameAsString == ITEM_RENDERER }.forEach { imported -> unitActions += { imported.remove() } }
        }
    }

    /**
     * A 1.21.1 ItemInHandRenderer a legacy class keeps in a private final field only to call renderItem(7) on it, assigned once
     * in each constructor from a constructor parameter used for nothing else, where every creation of the class (all in this
     * file; no subclass, no constructor reference) passes `context.getItemInHandRenderer()` of an EntityRendererProvider.Context.
     * 1.21.1 Context#getItemInHandRenderer answered the dispatcher's ItemInHandRenderer (EntityRendererProvider.java:60; the
     * only Context, EntityRenderDispatcher.java:476, hands the one made at :94 with Minecraft's item renderer, Minecraft.java:551),
     * and 1.21.1 renderItem (ItemInHandRenderer.java:125) reads no instance state but that item renderer: it is
     * LegacyEntityItemRenderer.InHand over the legacy item renderer. Field and parameter take that type and the argument becomes
     * LegacyEntityItemRenderer.InHand.of(context) (the receiver is still evaluated once). Returns the bound type nodes.
     */
    private fun bindInHandFields(unit: CompilationUnit, unitActions: MutableList<() -> Unit>, inLegacy: (Node) -> Boolean,
                                 target: String): Set<ClassOrInterfaceType> {
        val bound = java.util.Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceType, Boolean>())
        fun declarationOf(expression: Expression): Node? = runCatching {
            when (expression) {
                is NameExpr -> expression.resolve().toAst().orElse(null)
                is FieldAccessExpr -> expression.resolve().toAst().orElse(null)
                else -> null
            }
        }.getOrNull()
        fun inHand(type: Type) = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() == IN_HAND_RENDERER
        for (field in unit.findAll(com.github.javaparser.ast.body.FieldDeclaration::class.java)) {
            val variable = field.variables.singleOrNull() ?: continue
            val type = variable.type as? ClassOrInterfaceType ?: continue
            if (type.nameAsString != IN_HAND_RENDERER.substringAfterLast('.') || !inLegacy(type) || !inHand(type)) continue
            val owner = field.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
            val site = "${owner.nameAsString}.${variable.nameAsString}"
            fun refuse(reason: String): Nothing = throw IllegalArgumentException("A 1.21.1 ItemInHandRenderer field of a legacy class has a " +
                "26.1.2 transport only as a private final field holding the renderer context's item in hand renderer for renderItem(7 " +
                "arguments): $site $reason")
            if (!field.isPrivate || !field.isFinal || field.isStatic || variable.initializer.isPresent) refuse("is not a private final instance field without initializer")
            val qualified = owner.fullyQualifiedName.orElse(null) ?: refuse("has no qualified owner")
            val parameters = IdentityHashMap<ConstructorDeclaration, Parameter>()
            for (reference in unit.findAll(Expression::class.java)) {
                val named = reference is NameExpr && reference.nameAsString == variable.nameAsString ||
                    reference is FieldAccessExpr && reference.nameAsString == variable.nameAsString
                if (!named) continue
                val declared = declarationOf(reference) ?: refuse("has a reference that does not resolve: ${reference.parentNode.orElse(reference)}")
                if (declared !== field && declared !== variable) continue
                val parent = reference.parentNode.orElse(null)
                if (parent is MethodCallExpr && parent.scope.orElse(null) === reference && parent.nameAsString == "renderItem" && parent.arguments.size == 7) continue
                val assignment = parent as? AssignExpr
                val constructor = assignment?.parentNode?.orElse(null)?.parentNode?.orElse(null)?.parentNode?.orElse(null) as? ConstructorDeclaration
                val value = assignment?.value as? NameExpr
                val parameter = value?.let { declarationOf(it) } as? Parameter
                val ok = assignment != null && assignment.target === reference && assignment.operator == AssignExpr.Operator.ASSIGN &&
                    assignment.parentNode.orElse(null) is com.github.javaparser.ast.stmt.ExpressionStmt && constructor != null &&
                    constructor.parentNode.orElse(null) === owner && constructor.body === assignment.parentNode.get().parentNode.orElse(null) &&
                    parameter != null && parameter.parentNode.orElse(null) === constructor && inHand(parameter.type) && constructor !in parameters
                if (!ok) refuse("is used other than as the receiver of renderItem(7 arguments) and one constructor assignment from its parameter: ${parent ?: reference}")
                parameters[constructor!!] = parameter!!
            }
            if (owner.constructors.isEmpty() || owner.constructors.any { it !in parameters }) refuse("is not assigned from a parameter in every constructor")
            for ((constructor, parameter) in parameters) {
                val uses = constructor.findAll(NameExpr::class.java).filter { it.nameAsString == parameter.nameAsString && declarationOf(it) === parameter }
                if (uses.size != 1) refuse("takes constructor parameter ${parameter.nameAsString}, which is used for more than the field: ${constructor.declarationAsString}")
            }
            // Every creation of the class, in every source file, passes the renderer context's item in hand renderer.
            val arguments = mutableListOf<MethodCallExpr>()
            for (other in sourceUnits) {
                for (declaration in other.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    if (declaration.extendedTypes.any { superType -> superType.nameAsString == owner.nameAsString &&
                            runCatching { superType.resolve().asReferenceType().qualifiedName }.getOrDefault(qualified) == qualified }) {
                        refuse("has a subclass, whose constructors may pass another renderer: ${declaration.nameAsString}")
                    }
                }
                for (reference in other.findAll(MethodReferenceExpr::class.java)) {
                    if (reference.identifier != "new" || !reference.scope.toString().endsWith(owner.nameAsString)) continue
                    refuse("has a constructor reference: $reference")
                }
                for (creation in other.findAll(ObjectCreationExpr::class.java)) {
                    if (creation.type.nameAsString != owner.nameAsString) continue
                    val created = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                        ?: refuse("has a creation whose type does not resolve: $creation")
                    if (created != qualified) continue
                    if (other !== unit || creation.anonymousClassBody.isPresent) refuse("is created outside its own file or as an anonymous subclass: $creation")
                    // A class with one constructor of the creation's arity (no varargs) can only be created through it.
                    val constructor = runCatching { creation.resolve().toAst().orElse(null) }.getOrNull() as? ConstructorDeclaration
                        ?: owner.constructors.singleOrNull()?.takeIf { only -> only.parameters.size == creation.arguments.size &&
                            only.parameters.none { it.isVarArgs } }
                    val parameter = constructor?.let { parameters[it] } ?: refuse("has a creation whose constructor does not resolve: $creation")
                    val argument = creation.arguments.getOrNull(constructor.parameters.indexOf(parameter)) as? MethodCallExpr
                    val context = argument?.takeIf { it.nameAsString == "getItemInHandRenderer" && it.arguments.isEmpty() && it.scope.isPresent &&
                        effectFree(it.scope.get()) }?.let { runCatching { it.resolve().declaringType().qualifiedName }.getOrNull() }
                    if (context != "net.minecraft.client.renderer.entity.EntityRendererProvider.Context") {
                        refuse("is created with another renderer than the renderer context's item in hand renderer: $creation")
                    }
                    arguments += argument!!
                }
            }
            renderers = true
            items = true
            bound += type
            parameters.values.forEach { bound += it.type as ClassOrInterfaceType }
            itemNotes += unit to ":${field.begin.map { it.line }.orElse(0)}: `$site` keeps the 1.21.1 renderer context's ItemInHandRenderer " +
                "only to call renderItem, which in 1.21.1 drew with Minecraft's item renderer alone: field and constructor parameter are " +
                "`LegacyEntityItemRenderer.InHand` over the legacy item renderer, so the constructor of `${owner.nameAsString}` takes that " +
                "type (another mod creating this class would pass it too)"
            unitActions += {
                variable.setType(StaticJavaParser.parseClassOrInterfaceType("$target.InHand"))
                parameters.values.forEach { it.setType(StaticJavaParser.parseClassOrInterfaceType("$target.InHand")) }
                for (argument in arguments) {
                    val receiver = argument.scope.get()
                    val replacement = MethodCallExpr(StaticJavaParser.parseExpression("$target.InHand"), "of")
                    argument.replace(replacement)
                    replacement.addArgument(receiver)
                }
            }
        }
        // The import goes when no use outside a legacy class keeps the 1.21.1 type (legacy uses are bound or refused).
        if (bound.isNotEmpty() && unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == IN_HAND_RENDERER.substringAfterLast('.') }
                .all { it in bound || inLegacy(it) }) {
            unit.imports.filter { it.nameAsString == IN_HAND_RENDERER }.forEach { imported -> unitActions += { imported.remove() } }
        }
        return bound
    }

    private fun isLayerRender(method: MethodDeclaration): Boolean =
        method.nameAsString == "render" && !method.isStatic && method.parameters.size == 10 &&
            runCatching { method.parameters.map { it.type.resolve().describe() } }.getOrNull()?.let { types ->
                types.take(3) == listOf(POSE_STACK, MULTI_BUFFER_SOURCE, "int") && types.drop(4).all { it == "float" }
            } == true

    /** The first of [owners] that declares [call] or is inherited by its declaring type; null when the call is provably none of theirs. */
    private fun owner(call: MethodCallExpr, owners: Set<String>): String? {
        val resolved = try { Neo2612Resolution.method(call, types) } catch (failure: RuntimeException) {
            if (Neo2612Resolution.cannotBeOwnedBy(call, owners, types)) return null
            throw IllegalArgumentException("Cannot prove whether ${call.nameAsString} belongs to ${owners.joinToString { it.substringAfterLast('.') }}: $call (${failure.message})")
        }
        val declaring = ancestors(resolved.declaringType())
        return owners.firstOrNull { it in declaring }
    }

    private fun isLegacyRender(method: MethodDeclaration): Boolean =
        method.nameAsString == "render" && !method.isStatic && method.parameters.size == 6 &&
            runCatching { method.parameters.drop(1).map { it.type.resolve().describe() } }.getOrNull() == RENDER

    /**
     * A super render in a legacy render body draws this submission's leash and name tag from the extracted entity, at
     * the extracted partial tick, into the submission buffers: those inputs must be the body's own. The yaw (unused by
     * 1.21.1 EntityRenderer.render), the pose and the light (the name tag light, as in 1.21.1) may differ.
     */
    private fun requireOwnSuperRender(method: MethodDeclaration) {
        fun unwrapOwnArgument(expr: Expression, index: Int, parameter: com.github.javaparser.ast.body.Parameter): Expression {
            var current = expr
            while (true) {
                when (val node = current) {
                    is EnclosedExpr -> current = node.inner
                    is CastExpr -> {
                        if (index != 0) return node
                        val castType = runCatching { node.type.resolve() }.getOrNull() ?: return node
                        val paramType = runCatching { parameter.type.resolve() }.getOrNull() ?: return node
                        val safe = runCatching { castType.isAssignableBy(paramType) }.getOrDefault(false) ||
                            (castType.isTypeVariable && runCatching { castType.erasure().isAssignableBy(paramType) }.getOrDefault(false))
                        if (!safe) return node
                        current = node.expression
                    }
                    else -> return node
                }
            }
        }
        for (call in method.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "render" || call.arguments.size != 6 || !call.scope.map { it is SuperExpr }.orElse(false)) continue
            val own = listOf(0, 2, 4).all { index ->
                val parameter = method.getParameter(index)
                val argument = unwrapOwnArgument(call.getArgument(index), index, parameter)
                argument is NameExpr && argument.nameAsString == parameter.nameAsString &&
                    runCatching { argument.resolve().toAst().orElse(null) }.getOrNull() === parameter && !reassigned(method, parameter)
            }
            require(own) { "Legacy super render must pass the render body's own entity, partial tick and buffers: $call" }
        }
    }

    /**
     * Proves that `super.render(entity, yaw, partialTick, pose, buffers, light)` inside a private instance helper
     * method of a legacy entity renderer only executes from that renderer's own `render` body with the body's own
     * entity, partial tick, and buffers (allowing a null-guarded private record carrier whose null call sites return
     * before reaching `super.render`).
     */
    private fun isProvenPrivateRenderHelperSuperCall(
        helper: MethodDeclaration,
        superCall: MethodCallExpr,
        renderBodies: List<MethodDeclaration>
    ): Boolean {
        if (!helper.isPrivate || helper.isStatic) return false
        val ownerClass = helper.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        val body = helper.body.orElse(null) ?: return false
        val ownRenderBodies = renderBodies.filter { it.parentNode.orElse(null) === ownerClass }
        if (ownRenderBodies.isEmpty()) return false
        if (ownerClass.findAll(MethodReferenceExpr::class.java).any { it.identifier == helper.nameAsString }) return false

        fun paramIndexOf(expr: Expression): Int? {
            val name = expr as? NameExpr ?: return null
            val idx = helper.parameters.indexOfFirst { it.nameAsString == name.nameAsString }
            if (idx < 0 || reassigned(helper, helper.getParameter(idx))) return null
            return idx
        }
        val entityParamIdx = paramIndexOf(superCall.getArgument(0)) ?: return false
        val tickParamIdx = paramIndexOf(superCall.getArgument(2)) ?: return false

        // Buffers argument: either a direct parameter of helper or a local read from a null-guarded private record carrier.
        data class CarrierBinding(val paramIdx: Int, val recordName: String, val componentIdx: Int)
        val directBufParamIdx = paramIndexOf(superCall.getArgument(4))
        val carrier: CarrierBinding? = if (directBufParamIdx != null) null else run {
            val bufName = (superCall.getArgument(4) as? NameExpr)?.nameAsString ?: return@run null
            if (body.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == bufName }) return@run null
            val decl = body.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == bufName } ?: return@run null
            val init = decl.initializer.orElse(null) as? MethodCallExpr ?: return@run null
            if (init.arguments.isNotEmpty()) return@run null
            val carrierParamIdx = paramIndexOf(init.scope.orElse(null) ?: return@run null) ?: return@run null
            val carrierParam = helper.getParameter(carrierParamIdx)
            val recordDecl = ownerClass.members.filterIsInstance<com.github.javaparser.ast.body.RecordDeclaration>()
                .singleOrNull { it.nameAsString == carrierParam.typeAsString.substringAfterLast('.') } ?: return@run null
            val compIdx = recordDecl.parameters.indexOfFirst { it.nameAsString == init.nameAsString }
            if (compIdx < 0) return@run null
            CarrierBinding(carrierParamIdx, recordDecl.nameAsString, compIdx)
        }
        if (directBufParamIdx == null && carrier == null) return false

        fun hasDominatingNullReturn(carrierName: String): Boolean {
            val stmts = body.statements
            val callStmtIdx = stmts.indexOfFirst { it.isAncestorOf(superCall) }
            if (callStmtIdx <= 0) return false
            return stmts.take(callStmtIdx).any { stmt ->
                val ifStmt = stmt as? com.github.javaparser.ast.stmt.IfStmt ?: return@any false
                if (ifStmt.elseStmt.isPresent) return@any false
                val cond = ifStmt.condition as? com.github.javaparser.ast.expr.BinaryExpr ?: return@any false
                val isNullCheck = cond.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS &&
                    ((cond.left is NameExpr && (cond.left as NameExpr).nameAsString == carrierName && cond.right is com.github.javaparser.ast.expr.NullLiteralExpr) ||
                        (cond.right is NameExpr && (cond.right as NameExpr).nameAsString == carrierName && cond.left is com.github.javaparser.ast.expr.NullLiteralExpr))
                val returnsDirectly = when (val thenStmt = ifStmt.thenStmt) {
                    is com.github.javaparser.ast.stmt.ReturnStmt -> true
                    is com.github.javaparser.ast.stmt.BlockStmt -> thenStmt.statements.lastOrNull() is com.github.javaparser.ast.stmt.ReturnStmt
                    else -> false
                }
                isNullCheck && returnsDirectly
            }
        }

        val callsToHelper = ownerClass.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == helper.nameAsString && it.arguments.size == helper.parameters.size
        }
        if (callsToHelper.isEmpty()) return false
        var hasRenderBodyCall = false
        for (site in callsToHelper) {
            if (carrier != null && site.getArgument(carrier.paramIdx) is com.github.javaparser.ast.expr.NullLiteralExpr) {
                if (!hasDominatingNullReturn(helper.getParameter(carrier.paramIdx).nameAsString)) return false
                continue
            }
            val caller = site.findAncestor(MethodDeclaration::class.java).orElse(null)
            val renderBody = ownRenderBodies.singleOrNull { it === caller } ?: return false
            fun isOwnRenderArg(expr: Expression, renderParamIdx: Int): Boolean {
                val p = renderBody.getParameter(renderParamIdx)
                return expr is NameExpr && expr.nameAsString == p.nameAsString && !reassigned(renderBody, p)
            }
            if (!isOwnRenderArg(site.getArgument(entityParamIdx), 0)) return false
            if (!isOwnRenderArg(site.getArgument(tickParamIdx), 2)) return false
            if (directBufParamIdx != null) {
                if (!isOwnRenderArg(site.getArgument(directBufParamIdx), 4)) return false
            } else {
                val creation = site.getArgument(carrier!!.paramIdx) as? ObjectCreationExpr ?: return false
                if (creation.type.nameAsString != carrier.recordName || creation.arguments.size <= carrier.componentIdx) return false
                if (!isOwnRenderArg(creation.getArgument(carrier.componentIdx), 4)) return false
            }
            hasRenderBodyCall = true
        }
        return hasRenderBodyCall
    }

    /**
     * Binds `dispatcher.getRenderer(entity).render(entity, yaw, pt, pose, buffers, light)` (direct chain or single-use
     * local variable initialized right before the render call) to `LegacyEntityDispatcher.renderRenderer(...)`.
     */
    private fun bindDirectDispatcherRendererCalls(
        unit: CompilationUnit,
        unitActions: MutableList<() -> Unit>
    ): Set<MethodCallExpr> {
        val handled = java.util.Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
        for (getCall in unit.findAll(MethodCallExpr::class.java)) {
            if (getCall.nameAsString != "getRenderer" || getCall.arguments.size != 1 || !getCall.scope.isPresent || claimed(getCall)) continue
            if (owner(getCall, setOf(DISPATCHER)) != DISPATCHER) continue
            val entityArg = getCall.getArgument(0)
            if (!effectFree(entityArg)) continue

            // Case 1: chained dispatcher.getRenderer(entity).render(entity, yaw, pt, pose, buffers, light)
            val chainedParent = getCall.parentNode.orElse(null) as? MethodCallExpr
            if (chainedParent != null && chainedParent.scope.orElse(null) === getCall &&
                chainedParent.nameAsString == "render" && chainedParent.arguments.size == 6 &&
                chainedParent.getArgument(0).toString() == entityArg.toString() &&
                (insideLegacyRenderMethod(chainedParent) || renderEvents.inSubmission(chainedParent) ||
                    insideLegacyBlockEntityRender(chainedParent) || isStandaloneBufferSource(chainedParent.getArgument(4)))
            ) {
                handled += getCall
                handled += chainedParent
                renderers = true
                dispatches = true
                unitActions += {
                    val dispatcherExpr = getCall.scope.get().clone()
                    val args = chainedParent.arguments.map { it.clone() }
                    val replacement = MethodCallExpr(StaticJavaParser.parseExpression("$pkg.LegacyEntityDispatcher"), "renderRenderer")
                    replacement.addArgument(dispatcherExpr)
                    args.forEach { replacement.addArgument(it) }
                    chainedParent.replace(replacement)
                }
                continue
            }

            // Case 2: var r = dispatcher.getRenderer(entity); r.render(entity, yaw, pt, pose, buffers, light);
            val decl = getCall.parentNode.orElse(null) as? VariableDeclarator
            if (decl != null && decl.initializer.orElse(null) === getCall) {
                val declExpr = decl.parentNode.orElse(null) as? VariableDeclarationExpr
                val declStmt = declExpr?.takeIf { it.variables.size == 1 }?.parentNode?.orElse(null) as? ExpressionStmt
                val block = declStmt?.parentNode?.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt
                val declIdx = block?.statements?.indexOfFirst { it === declStmt } ?: -1
                val nextStmt = if (declIdx >= 0 && declIdx + 1 < block!!.statements.size) block.statements[declIdx + 1] as? ExpressionStmt else null
                val renderCall = nextStmt?.expression as? MethodCallExpr
                val varName = decl.nameAsString
                val uses = block?.findAll(NameExpr::class.java)?.filter { it.nameAsString == varName }.orEmpty()
                if (renderCall != null && renderCall.nameAsString == "render" && renderCall.arguments.size == 6 &&
                    (renderCall.scope.orElse(null) as? NameExpr)?.nameAsString == varName &&
                    renderCall.getArgument(0).toString() == entityArg.toString() &&
                    uses.size == 1 && uses.single() === renderCall.scope.orElse(null) &&
                    block!!.findAll(AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString == varName } &&
                    (insideLegacyRenderMethod(renderCall) || renderEvents.inSubmission(renderCall) ||
                        insideLegacyBlockEntityRender(renderCall) || isStandaloneBufferSource(renderCall.getArgument(4)))
                ) {
                    handled += getCall
                    handled += renderCall
                    renderers = true
                    dispatches = true
                    unitActions += {
                        val dispatcherExpr = getCall.scope.get().clone()
                        val args = renderCall.arguments.map { it.clone() }
                        val replacement = MethodCallExpr(StaticJavaParser.parseExpression("$pkg.LegacyEntityDispatcher"), "renderRenderer")
                        replacement.addArgument(dispatcherExpr)
                        args.forEach { replacement.addArgument(it) }
                        renderCall.replace(replacement)
                        declStmt.remove()
                    }
                    continue
                }
            }

            // Case 3: EntityRenderer<...> r = null; ... r = dispatcher.getRenderer(entity); if (r != null) { r.render(6); } ... crashCategory.setDetail(..., r);
            val assign = (getCall.parentNode.orElse(null) as? AssignExpr)?.takeIf {
                it.value === getCall && it.operator == AssignExpr.Operator.ASSIGN && it.target is NameExpr
            }
            val localDecl = when {
                assign != null -> {
                    val targetName = assign.target.asNameExpr().nameAsString
                    val method = getCall.findAncestor(MethodDeclaration::class.java).orElse(null)
                    method?.findAll(VariableDeclarator::class.java)?.singleOrNull { it.nameAsString == targetName }
                        ?.takeIf { it.initializer.map { init -> init is NullLiteralExpr }.orElse(true) }
                }
                decl != null && decl.initializer.orElse(null) === getCall -> decl
                else -> null
            } ?: continue
            val method = getCall.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            val dispatcherExpr = getCall.scope.get()
            if (!effectFree(dispatcherExpr)) continue
            val localType = runCatching { localDecl.type.resolve().takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName }.getOrNull()
            if (localType != ENTITY_RENDERER) continue
            val varName = localDecl.nameAsString
            if (method.findAll(VariableDeclarator::class.java).count { it.nameAsString == varName } != 1 ||
                method.findAll(Parameter::class.java).any { it.nameAsString == varName }) continue
            val uses = method.findAll(NameExpr::class.java).filter { it.nameAsString == varName }
            val renderCalls = mutableListOf<MethodCallExpr>()
            val allOk = uses.all { use ->
                val parent = use.parentNode.orElse(null)
                when {
                    assign != null && parent === assign && assign.target === use -> true
                    parent is BinaryExpr && (parent.operator == BinaryExpr.Operator.EQUALS || parent.operator == BinaryExpr.Operator.NOT_EQUALS) &&
                        (parent.left is NullLiteralExpr || parent.right is NullLiteralExpr) -> true
                    parent is MethodCallExpr && parent.scope.orElse(null) === use &&
                        parent.nameAsString == "render" && parent.arguments.size == 6 &&
                        parent.getArgument(0).toString() == entityArg.toString() -> {
                        renderCalls += parent
                        true
                    }
                    parent is MethodCallExpr && parent.nameAsString == "setDetail" && parent.arguments.size == 2 &&
                        parent.getArgument(1) === use &&
                        owner(parent, setOf("net.minecraft.CrashReportCategory")) != null -> true
                    else -> false
                }
            }
            if (!allOk || renderCalls.isEmpty()) continue
            handled += getCall
            claimedNodes += getCall
            claimedNodes += localDecl.type
            renderCalls.forEach { handled += it }
            renderers = true
            dispatches = true
            unitActions += {
                retypeLocal(localDecl, StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.renderer.entity.EntityRenderer<?, ?>"))
                for (renderCall in renderCalls) {
                    val args = renderCall.arguments.map { it.clone() }
                    val replacement = MethodCallExpr(StaticJavaParser.parseExpression("$pkg.LegacyEntityDispatcher"), "renderRenderer")
                    replacement.addArgument(dispatcherExpr.clone())
                    args.forEach { replacement.addArgument(it) }
                    renderCall.replace(replacement)
                }
            }
        }
        return handled
    }

    private fun reassigned(method: MethodDeclaration, parameter: Parameter) =
        method.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == parameter.nameAsString } ||
            method.findAll(UnaryExpr::class.java).any { (it.expression as? NameExpr)?.nameAsString == parameter.nameAsString &&
                it.operator.name.contains("CREMENT") }

    /** An instance method (no constructor, initializer or anonymous class in between) of a legacy renderer or layer class. */
    /**
     * 1.21.1 `dispatcher.render(entity, x, y, z, yRot, partialTick, poseStack, buffers, light)` inside an instance method of
     * a legacy renderer or layer (a legacy submission runs there) is LegacyEntityDispatcher.render(dispatcher, ...): the
     * entity's legacy renderer runs its 1.21.1 render body into the running submission with the given yaw and light, with the
     * 1.21.1 fire, shadow and hitbox draws (the generated class checks that the buffers are that submission's). The receiver
     * becomes the first argument, so it is still evaluated before the arguments. Elsewhere no submission runs.
     */
    private fun bindDispatcherRender(call: MethodCallExpr, unitActions: MutableList<() -> Unit>) {
        // A render event listener body drawing into the event's buffers, a legacy BER method, or a standalone BufferSource
        // also runs (or forwards through its own standalone collector).
        require(call.arguments.size == 9 && call.scope.isPresent && call.scope.get() !is SuperExpr &&
            (insideLegacyRenderMethod(call) || renderEvents.inSubmission(call) || insideLegacyBlockEntityRender(call) || isStandaloneBufferSource(call.getArgument(7)))) {
            "Entity rendering through the 1.21.1 dispatcher has a legacy submission only inside a legacy entity renderer or layer: $call"
        }
        renderers = true
        dispatches = true
        dispatcherNotes += call.findAncestor(CompilationUnit::class.java).get() to ":${call.begin.map { it.line }.orElse(0)}: `$call` runs the " +
            "entity's legacy renderer into the running legacy submission (LegacyEntityDispatcher), as 1.21.1 EntityRenderDispatcher#render did: " +
            "its 1.21.1 render body with the given yaw and light, the 1.21.1 fire overlay, the shadow and the F3+B hitbox lines, with the main " +
            "camera of the frame; inside a GUI entity render (the running LivingEntityRenderer#submit got a camera state no level frame " +
            "extracted, GuiEntityRenderer) it draws no shadow, as 1.21.1 inventory renders turned dispatcher shadows off (the generated " +
            "LegacyLivingSubmitCamera mixin records that camera state); an entity drawn by a 26.1.2 vanilla living renderer (a vanilla mob or " +
            "player) is submitted through that renderer as 26.1.2 vanilla draws it, with the given light (its 1.21.1 LivingEntityRenderer never " +
            "read the yaw argument); an entity drawn by another mod's (non-legacy) renderer stops with an error, since that renderer's 26.1.2 " +
            "extraction takes no yaw"
        unitActions += {
            val receiver = call.scope.get()
            val arguments = call.arguments.toList()
            val replacement = MethodCallExpr(StaticJavaParser.parseExpression("$pkg.LegacyEntityDispatcher"), "render")
            call.replace(replacement)
            replacement.addArgument(receiver)
            arguments.forEach { replacement.addArgument(it) }
        }
    }

    /**
     * 1.21.1 `renderer.render(entity, yaw, partialTick, poseStack, buffers, light)` directly in a render event listener body that
     * draws into the event's buffers, on a receiver typed as a legacy renderer (a source renderer, or a renderer base the family
     * renames to its legacy class): 1.21.1 ran that renderer's own render (no dispatcher extras) into the event's buffers; here
     * LegacyRenderEvents#render runs its 1.21.1 render body into the body's submission. The receiver is still evaluated first.
     */
    private fun bindRendererRender(call: MethodCallExpr, unitActions: MutableList<() -> Unit>) {
        val receiver = call.scope.orElse(null)
        val type = receiver?.takeIf { it !is SuperExpr && it !is ThisExpr }?.let { runCatching { Neo2612Resolution.type(it, types) }.getOrNull() }
            ?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
        require(type != null && (type in sourceTypes || type in RENDERERS)) {
            "A 1.21.1 renderer render in a render event body has a legacy transport only on a receiver typed as a legacy renderer: $call"
        }
        renderers = true
        rendererNotes += call.findCompilationUnit().get() to ":${call.begin.map { it.line }.orElse(0)}: `$call` in a render event body runs " +
            "the legacy renderer's own 1.21.1 render (as 1.21.1 EntityRenderer#render did: no render offset, fire, shadow or hitbox) into " +
            "the body's legacy submission, with the given yaw and light and the camera state of the submit that posted the event; a " +
            "renderer that is no legacy renderer stops with an error"
        unitActions += {
            val arguments = call.arguments.toList()
            val replacement = MethodCallExpr(StaticJavaParser.parseExpression("$pkg.LegacyRenderEvents"), "render")
            call.replace(replacement)
            replacement.addArgument(receiver!!)
            arguments.forEach { replacement.addArgument(it) }
        }
    }

    /**
     * 1.21.1 AddLayers#getRenderer(type) of a project entity type answers the renderer registered for that type: the project's one
     * registration `registerEntityRenderer(type, X::new)` (the same type expression) of a source renderer X, which the port makes
     * a legacy renderer, so the legacy renderer type the value is held as holds it as the 1.21.1 type did. A vanilla renderer
     * registration, none or several fail closed. Vanilla type constants and loops over entity types are the layer adapter's sites.
     */
    private fun requireProjectRenderer(call: MethodCallExpr) {
        // By resolution, else by the declared type of a plain receiver (generic calls in argument position may not resolve).
        fun owner(call: MethodCallExpr): String? = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
            ?: (call.scope.orElse(null) as? NameExpr)?.let { receiver -> runCatching { Neo2612Resolution.type(receiver, types) }.getOrNull() }
                ?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
        if (owner(call) != Neo2612LegacyVanillaLayers.ADD_LAYERS) return
        val argument = call.getArgument(0)
        if (argument is FieldAccessExpr && runCatching { Neo2612Resolution.field(argument, types).let { it.isField &&
                it.asField().declaringType().qualifiedName == "net.minecraft.world.entity.EntityType" } }.getOrDefault(false)) return
        // The innermost enclosing for-each declaring the name declares it (Java locals do not shadow each other).
        val loop = (argument as? NameExpr)?.let { name ->
            generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }.filterIsInstance<com.github.javaparser.ast.stmt.ForEachStmt>()
                .firstOrNull { loop -> loop.variable.variables.any { it.nameAsString == name.nameAsString } }
        }
        if (loop != null && runCatching { loop.variable.elementType.resolve().asReferenceType().qualifiedName }.getOrNull() == "net.minecraft.world.entity.EntityType") return
        // Pure forwarding wrapper class/record around EntityRenderersEvent.AddLayers: `return e.getRenderer(entityType);`
        if (isAddLayersForwardingWrapper(call)) {
            rendererNotes += call.findCompilationUnit().get() to ":${call.begin.map { it.line }.orElse(0)}: `$call` forwards `EntityRenderersEvent.AddLayers#getRenderer` from a wrapper class/record"
            return
        }
        val text = argument.toString()
        val registrations = sourceUnits.flatMap { it.findAll(MethodCallExpr::class.java) }.filter { registration ->
            registration.nameAsString == "registerEntityRenderer" && registration.arguments.size == 2 && registration.getArgument(0).toString() == text
        }
        val factory = registrations.singleOrNull()?.takeIf { owner(it) == "net.neoforged.neoforge.client.event.EntityRenderersEvent.RegisterRenderers" }
            ?.getArgument(1)
        val created = when (factory) {
            is MethodReferenceExpr -> if (factory.identifier == "new") (factory.scope as? TypeExpr)?.type else null
            is LambdaExpr -> (((factory.body as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression) as? ObjectCreationExpr)
                ?.takeIf { !it.anonymousClassBody.isPresent }?.type
            else -> null
        }
        val name = created?.let { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
        val legacy = name != null && name in sourceTypes &&
            declarations[name]?.let { runCatching { ancestors(it.resolve()) }.getOrNull() }?.contains(ENTITY_RENDERER) == true
        require(legacy) {
            "AddLayers#getRenderer($text) answers the renderer registered for that type, and no single project registration " +
                "registerEntityRenderer($text, <project renderer>) proves it a legacy renderer: $call"
        }
        renderers = true
        rendererNotes += call.findCompilationUnit().get() to ":${call.begin.map { it.line }.orElse(0)}: `$call` answers `${name!!.substringAfterLast('.')}`, " +
            "the legacy renderer this project registers for `$text`, as in 1.21.1; another mod replacing that registration with a renderer " +
            "that is no legacy renderer would fail where the value is used"
    }

    /**
     * Proves a pure forwarding wrapper class/record holding `EntityRenderersEvent.AddLayers` in a final field or record
     * component whose `getRenderer(EntityType<? extends T> entityType)` method consists solely of `return e.getRenderer(entityType);`
     * and has no unproven in-project callers.
     */
    private fun isAddLayersForwardingWrapper(call: MethodCallExpr): Boolean {
        val paramName = (call.getArgument(0) as? NameExpr)?.nameAsString ?: return false
        val ret = call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ReturnStmt ?: return false
        if (ret.expression.orElse(null) !== call) return false
        val method = ret.parentNode.orElse(null)?.parentNode?.orElse(null) as? MethodDeclaration ?: return false
        if (method.body.orElse(null)?.statements?.singleOrNull() !== ret) return false
        if (method.parameters.size != 1 || method.getParameter(0).nameAsString != paramName) return false
        val scopeName = (call.scope.orElse(null) as? NameExpr)?.nameAsString ?: return false
        val ownerType = method.parentNode.orElse(null)
        val hasAddLayersField = when (ownerType) {
            is com.github.javaparser.ast.body.RecordDeclaration -> ownerType.parameters.any { p ->
                p.nameAsString == scopeName && runCatching { p.type.resolve().asReferenceType().qualifiedName }.getOrNull() == Neo2612LegacyVanillaLayers.ADD_LAYERS
            }
            is ClassOrInterfaceDeclaration -> ownerType.fields.any { f ->
                f.isFinal && f.variables.any { v ->
                    v.nameAsString == scopeName && runCatching { v.type.resolve().asReferenceType().qualifiedName }.getOrNull() == Neo2612LegacyVanillaLayers.ADD_LAYERS
                }
            }
            else -> false
        }
        if (!hasAddLayersField) return false
        // Verify no in-project caller invokes this wrapper's getRenderer with an unproven entity type.
        val resolvedMethod = runCatching { method.resolve() }.getOrNull() ?: return true
        val wrapperOwnerFqn = resolvedMethod.declaringType().qualifiedName
        val wrapperInterfaces = runCatching { resolvedMethod.declaringType().allAncestors.map { it.qualifiedName }.toSet() }.getOrDefault(emptySet())
        for (scanUnit in sourceUnits) {
            for (other in scanUnit.findAll(MethodCallExpr::class.java)) {
                if (other === call || other.nameAsString != method.nameAsString || other.arguments.size != 1) continue
                val otherDecl = runCatching { Neo2612Resolution.method(other, types).declaringType().qualifiedName }.getOrNull() ?: continue
                if (otherDecl == wrapperOwnerFqn || otherDecl in wrapperInterfaces) return false
            }
        }
        return true
    }

    private fun insideLegacyBlockEntityRender(call: MethodCallExpr): Boolean {
        var current: Node? = call.parentNode.orElse(null)
        while (current != null) {
            when (current) {
                is ConstructorDeclaration, is InitializerDeclaration -> return false
                is ObjectCreationExpr -> if (current.anonymousClassBody.isPresent) return false
                is MethodDeclaration -> {
                    if (current.isStatic) return false
                    val owner = current.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
                    val chain = runCatching { owner.resolve() }.getOrNull()?.let(::ancestors) ?: return false
                    return "net.minecraft.client.renderer.blockentity.BlockEntityRenderer" in chain
                }
            }
            current = current.parentNode.orElse(null)
        }
        return false
    }

    private fun isStandaloneBufferSource(expression: Expression): Boolean {
        val type = runCatching { Neo2612Resolution.type(expression, types) }.getOrNull()
            ?: runCatching { expression.calculateResolvedType() }.getOrNull() ?: return false
        return type.isReferenceType && type.asReferenceType().qualifiedName == "net.minecraft.client.renderer.MultiBufferSource.BufferSource"
    }

    private fun isMinecraftDispatcherBillboardMulPose(call: MethodCallExpr): Boolean {
        val parent = call.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (parent.nameAsString != "mulPose" || parent.arguments.size != 1 || parent.getArgument(0) !== call) return false
        val poseOwner = parent.scope.orElse(null)?.let { runCatching { Neo2612Resolution.type(it, types).describe() }.getOrNull() }
        if (poseOwner != POSE_STACK) return false
        fun isMcDispatcherCall(expr: Expression): Boolean {
            val mc = expr as? MethodCallExpr ?: return false
            if (mc.nameAsString != "getEntityRenderDispatcher" || mc.arguments.isNonEmpty) return false
            val sc = mc.scope.orElse(null) ?: return false
            return runCatching { Neo2612Resolution.type(sc, types).describe() }.getOrNull() == "net.minecraft.client.Minecraft"
        }
        val scope = call.scope.orElse(null) ?: return false
        if (isMcDispatcherCall(scope)) return true
        val localName = (scope as? NameExpr)?.nameAsString ?: return false
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val body = method.body.orElse(null) ?: return false
        if (body.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == localName }) return false
        val decl = body.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == localName } ?: return false
        return decl.initializer.map(::isMcDispatcherCall).orElse(false)
    }

    private fun insideLegacyRenderMethod(call: MethodCallExpr): Boolean {
        var current: Node? = call.parentNode.orElse(null)
        while (current != null) {
            when (current) {
                is ConstructorDeclaration, is InitializerDeclaration -> return false
                is ObjectCreationExpr -> if (current.anonymousClassBody.isPresent) return false
                is MethodDeclaration -> {
                    if (current.isStatic) return false
                    val owner = current.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
                    val chain = runCatching { owner.resolve() }.getOrNull()?.let(::ancestors) ?: return false
                    return ENTITY_RENDERER in chain || RENDER_LAYER in chain
                }
            }
            current = current.parentNode.orElse(null)
        }
        return false
    }

    private fun effectFree(expression: Expression): Boolean = when (expression) {
        is NameExpr, is ThisExpr -> true
        is FieldAccessExpr -> effectFree(expression.scope)
        is EnclosedExpr -> effectFree(expression.inner)
        // 1.21.1 Minecraft getters returning a field (Minecraft.java:2632 getEntityRenderDispatcher, :2864 getEntityModels).
        is MethodCallExpr -> expression.toString() in setOf("Minecraft.getInstance()", "net.minecraft.client.Minecraft.getInstance()",
            "Minecraft.getInstance().getEntityRenderDispatcher()", "net.minecraft.client.Minecraft.getInstance().getEntityRenderDispatcher()",
            "Minecraft.getInstance().getEntityModels()", "net.minecraft.client.Minecraft.getInstance().getEntityModels()")
        else -> false
    }

    /** The model argument of a legacy renderer or layer must be a legacy model base or a source model whose vanilla base has one. */
    private fun requireLegacyModel(argument: Type, owner: ClassOrInterfaceType) {
        val resolved = runCatching { argument.resolve() }.getOrElse {
            throw IllegalArgumentException("Cannot type the entity model argument of $owner: ${it.message}")
        }
        requireLegacyModel(resolved, owner)
    }

    private fun requireLegacyModel(type: ResolvedType, owner: ClassOrInterfaceType) {
        when {
            type.isTypeVariable -> {
                val bounds = type.asTypeParameter().bounds
                require(bounds.isNotEmpty()) { "Unbounded entity model type variable has no legacy transport: $owner" }
                bounds.forEach { requireLegacyModel(it.type, owner) }
            }
            type.isWildcard -> {
                val wildcard = type.asWildcard()
                // An unbounded `?` captures a fresh type variable bounded by the class's own model parameter bound (JLS 5.1.10), and
                // every legacy class of a model argument (MODEL_ARGUMENT, HumanoidArmorLayer) bounds it by a legacy model
                // (LegacyEntityModel<T>, LegacyHumanoidModel<T>): `?` stays "the renderer's own model", as in 1.21.1.
                if (!wildcard.isBounded) return
                require(wildcard.isExtends) { "Entity model wildcard needs an upper model bound for a legacy transport: $owner" }
                requireLegacyModel(wildcard.boundedType, owner)
            }
            type.isReferenceType -> {
                val name = type.asReferenceType().qualifiedName
                // The 1.21.1 hand and head interfaces of a model bound are legacy model contracts (LegacyArmedModel, HeadedModel).
                if (name in MODELS || name == ARMED_MODEL || name == HEADED_MODEL || name in linkedLegacyEntityModels) return
                var declaration = type.asReferenceType().typeDeclaration.orElse(null)
                    ?: throw IllegalArgumentException("Cannot type entity model $name of $owner")
                val path = mutableListOf(declaration.qualifiedName)
                while (declaration.qualifiedName in sourceTypes) {
                    val superclass = runCatching { declaration.asClass().superClass.orElse(null) }.getOrNull()
                        ?: throw IllegalArgumentException("Entity model ${path.first()} of $owner is not a 1.21.1 entity model")
                    if (superclass.qualifiedName in MODELS || superclass.qualifiedName in linkedLegacyEntityModels) return
                    declaration = superclass.typeDeclaration.orElse(null)
                        ?: throw IllegalArgumentException("Cannot type entity model ${superclass.qualifiedName} of $owner")
                    path += declaration.qualifiedName
                }
                if (declaration.qualifiedName in linkedLegacyEntityModels) return
                throw IllegalArgumentException("Entity model ${path.joinToString(" extends ")} of $owner has no 26.1.2 legacy model transport")
            }
            else -> throw IllegalArgumentException("Entity model argument of $owner is not a model type: $type")
        }
    }
}
