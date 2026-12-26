package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612EntityRenderingContractsTest {
    @TempDir lateinit var temp: Path
    @Test fun `only the unshaded partial block path receives the solid entity sheet attributes`() {
        val buffers = com.modporter.rules.neoforge1211to2612.Neo2612LegacyCachedBuffers(temp, true)
        fun selected(factory: String, lighting: String, layer: String): Boolean {
            val unit = com.github.javaparser.StaticJavaParser.parse("""
                class Preview { void render() {
                    SuperByteBuffer sbb = $factory;
                    sbb.$lighting.renderInto(pose, buffers.getBuffer($layer));
                } }
            """.trimIndent())
            return unit.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java).any(buffers::requiresEntityQuad)
        }
        val factory = "CachedBuffers.partial(model, state)"
        val light = "disableDiffuse().light(packed)"
        val sheet = "Sheets.solidBlockSheet()"
        assertTrue(selected(factory, light, sheet))
        assertFalse(selected("other.partial(model, state)", light, sheet))
        assertFalse(selected(factory, "light(packed)", sheet))
        assertFalse(selected(factory, light, "Sheets.translucentBlockSheet()"))
        assertFalse(selected(factory, "disableDiffuse().overlay(overlay).light(packed)", sheet))
    }

    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private val api = mapOf(
        "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack { public void pushPose() {} public void popPose() {} public void translate(double x, double y, double z) {} public void mulPose(org.joml.Quaternionf q) {} }",
        "com/mojang/blaze3d/vertex/VertexConsumer.java" to "package com.mojang.blaze3d.vertex; public interface VertexConsumer {}",
        "org/joml/Quaternionf.java" to "package org.joml; public class Quaternionf {}",
        "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public static ResourceLocation fromNamespaceAndPath(String a, String b) { return null; } }",
        "net/minecraft/client/renderer/RenderType.java" to """
            package net.minecraft.client.renderer;
            import net.minecraft.resources.ResourceLocation;
            public abstract class RenderType {
                public static RenderType entityCutoutNoCull(ResourceLocation texture) { return null; }
                public static RenderType entityCutoutNoCull(ResourceLocation texture, boolean outline) { return null; }
                public static RenderType entityTranslucent(ResourceLocation texture) { return null; }
                public static RenderType entityTranslucent(ResourceLocation texture, boolean outline) { return null; }
            }
        """,
        "net/minecraft/client/renderer/MultiBufferSource.java" to "package net.minecraft.client.renderer; public interface MultiBufferSource { com.mojang.blaze3d.vertex.VertexConsumer getBuffer(RenderType type); }",
        "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity { public int tickCount; }",
        "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity {}",
        "net/minecraft/world/entity/Mob.java" to "package net.minecraft.world.entity; public class Mob extends LivingEntity {}",
        "net/minecraft/client/Camera.java" to "package net.minecraft.client; public class Camera { public float getYRot() { return 0; } }",
        "net/minecraft/client/model/geom/PartPose.java" to "package net.minecraft.client.model.geom; public class PartPose { public final float x = 0, y = 0, z = 0, xRot = 0, yRot = 0, zRot = 0; }",
        "net/minecraft/client/model/geom/ModelPart.java" to """
            package net.minecraft.client.model.geom;
            public final class ModelPart {
                public float x, xRot;
                public void copyFrom(ModelPart other) {}
                public PartPose storePose() { return null; }
                public void render(com.mojang.blaze3d.vertex.PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer buffer, int light, int overlay, int color) {}
            }
        """,
        "net/minecraft/client/model/Model.java" to """
            package net.minecraft.client.model;
            public abstract class Model {
                public Model(java.util.function.Function<net.minecraft.resources.ResourceLocation, net.minecraft.client.renderer.RenderType> renderType) {}
                public abstract void renderToBuffer(com.mojang.blaze3d.vertex.PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer buffer, int light, int overlay, int color);
            }
        """,
        "net/minecraft/client/model/EntityModel.java" to """
            package net.minecraft.client.model;
            public abstract class EntityModel<T extends net.minecraft.world.entity.Entity> extends Model {
                public float attackTime;
                protected EntityModel() { super(null); }
                protected EntityModel(java.util.function.Function<net.minecraft.resources.ResourceLocation, net.minecraft.client.renderer.RenderType> renderType) { super(renderType); }
                public abstract void setupAnim(T entity, float a, float b, float c, float d, float e);
            }
        """,
        "net/minecraft/client/model/HumanoidModel.java" to """
            package net.minecraft.client.model;
            public class HumanoidModel<T extends net.minecraft.world.entity.LivingEntity> extends EntityModel<T> {
                public final net.minecraft.client.model.geom.ModelPart rightArm = null, leftArm = null;
                public HumanoidModel.ArmPose rightArmPose = HumanoidModel.ArmPose.EMPTY;
                public HumanoidModel() {}
                public HumanoidModel(net.minecraft.client.model.geom.ModelPart root) {}
                public void setupAnim(T entity, float a, float b, float c, float d, float e) {}
                public void renderToBuffer(com.mojang.blaze3d.vertex.PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer buffer, int light, int overlay, int color) {}
                public static enum ArmPose { EMPTY, ITEM, THROW_SPEAR }
            }
        """,
        "net/minecraft/client/model/PlayerModel.java" to """
            package net.minecraft.client.model;
            public class PlayerModel<T extends net.minecraft.world.entity.LivingEntity> extends HumanoidModel<T> {}
        """,
        "net/minecraft/client/model/IllagerModel.java" to """
            package net.minecraft.client.model;
            public class IllagerModel<T extends net.minecraft.world.entity.LivingEntity> extends HumanoidModel<T> {}
        """,
        "net/minecraft/client/model/AnimationUtils.java" to """
            package net.minecraft.client.model;
            public class AnimationUtils {
                public static void animateZombieArms(net.minecraft.client.model.geom.ModelPart left, net.minecraft.client.model.geom.ModelPart right,
                    boolean aggressive, float attackTime, float ageInTicks) {}
            }
        """,
        "net/minecraft/client/renderer/entity/HumanoidMobRenderer.java" to """
            package net.minecraft.client.renderer.entity;
            public abstract class HumanoidMobRenderer<T extends net.minecraft.world.entity.Mob, M extends net.minecraft.client.model.HumanoidModel<T>> extends MobRenderer<T, M> {
                public HumanoidMobRenderer(EntityRendererProvider.Context context, M model, float shadow) { super(context, model, shadow); }
                public HumanoidMobRenderer(EntityRendererProvider.Context context, M model, float shadow, float x, float y, float z) { super(context, model, shadow); }
            }
        """,
        "net/minecraft/client/renderer/entity/layers/ItemInHandLayer.java" to """
            package net.minecraft.client.renderer.entity.layers;
            public class ItemInHandLayer<T extends net.minecraft.world.entity.LivingEntity, M extends net.minecraft.client.model.EntityModel<T>> extends RenderLayer<T, M> {
                public ItemInHandLayer(net.minecraft.client.renderer.entity.RenderLayerParent<T, M> parent, Object renderer) { super(parent); }
            }
        """,
        "net/minecraft/client/model/PigModel.java" to """
            package net.minecraft.client.model;
            public class PigModel<T extends net.minecraft.world.entity.Entity> extends EntityModel<T> {
                public PigModel(net.minecraft.client.model.geom.ModelPart root) {}
                public void setupAnim(T entity, float a, float b, float c, float d, float e) {}
                public void renderToBuffer(com.mojang.blaze3d.vertex.PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer buffer, int light, int overlay, int color) {}
            }
        """,
        "net/minecraft/client/model/SlimeModel.java" to """
            package net.minecraft.client.model;
            public class SlimeModel<T extends net.minecraft.world.entity.Entity> extends EntityModel<T> {
                public static Object createOuterBodyLayer() { return null; }
                public void setupAnim(T entity, float a, float b, float c, float d, float e) {}
                public void renderToBuffer(com.mojang.blaze3d.vertex.PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer buffer, int light, int overlay, int color) {}
            }
        """,
        "net/minecraft/client/model/RabbitModel.java" to """
            package net.minecraft.client.model;
            public class RabbitModel<T extends net.minecraft.world.entity.Entity> extends EntityModel<T> {
                public RabbitModel(net.minecraft.client.model.geom.ModelPart root) {}
                public void setupAnim(T entity, float a, float b, float c, float d, float e) {}
                public void renderToBuffer(com.mojang.blaze3d.vertex.PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer buffer, int light, int overlay, int color) {}
            }
        """,
        "net/minecraft/client/model/geom/ModelLayerLocation.java" to "package net.minecraft.client.model.geom; public class ModelLayerLocation {}",
        "net/minecraft/client/model/geom/ModelLayers.java" to
            "package net.minecraft.client.model.geom; public class ModelLayers { public static final ModelLayerLocation RABBIT = null, TURTLE = null; }",
        "net/minecraft/client/renderer/entity/EntityRendererProvider.java" to """
            package net.minecraft.client.renderer.entity;
            public interface EntityRendererProvider<T extends net.minecraft.world.entity.Entity> {
                class Context { public net.minecraft.client.model.geom.ModelPart bakeLayer(net.minecraft.client.model.geom.ModelLayerLocation layer) { return null; } }
            }
        """,
        "net/minecraft/client/renderer/entity/EntityRenderDispatcher.java" to """
            package net.minecraft.client.renderer.entity;
            public class EntityRenderDispatcher {
                public net.minecraft.client.Camera camera;
                public <T extends net.minecraft.world.entity.Entity> EntityRenderer<? super T> getRenderer(T entity) { return null; }
                public org.joml.Quaternionf cameraOrientation() { return null; }
                public <E extends net.minecraft.world.entity.Entity> void render(E entity, double x, double y, double z, float yaw, float partialTick,
                    com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buffers, int light) {}
            }
        """,
        "net/minecraft/client/renderer/entity/EntityRenderer.java" to """
            package net.minecraft.client.renderer.entity;
            public abstract class EntityRenderer<T extends net.minecraft.world.entity.Entity> {
                protected final EntityRenderDispatcher entityRenderDispatcher = null;
                protected EntityRenderer(EntityRendererProvider.Context context) {}
                public void render(T entity, float yaw, float partialTick, com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buffers, int light) {}
                public abstract net.minecraft.resources.ResourceLocation getTextureLocation(T entity);
            }
        """,
        "net/minecraft/client/renderer/entity/RenderLayerParent.java" to """
            package net.minecraft.client.renderer.entity;
            public interface RenderLayerParent<T extends net.minecraft.world.entity.Entity, M extends net.minecraft.client.model.EntityModel<T>> { M getModel(); }
        """,
        "net/minecraft/client/renderer/entity/LivingEntityRenderer.java" to """
            package net.minecraft.client.renderer.entity;
            public abstract class LivingEntityRenderer<T extends net.minecraft.world.entity.LivingEntity, M extends net.minecraft.client.model.EntityModel<T>>
                extends EntityRenderer<T> implements RenderLayerParent<T, M> {
                public LivingEntityRenderer(EntityRendererProvider.Context context, M model, float shadow) { super(context); }
                public M getModel() { return null; }
                public final boolean addLayer(net.minecraft.client.renderer.entity.layers.RenderLayer<T, M> layer) { return true; }
            }
        """,
        "net/minecraft/client/renderer/entity/MobRenderer.java" to """
            package net.minecraft.client.renderer.entity;
            public abstract class MobRenderer<T extends net.minecraft.world.entity.Mob, M extends net.minecraft.client.model.EntityModel<T>> extends LivingEntityRenderer<T, M> {
                public MobRenderer(EntityRendererProvider.Context context, M model, float shadow) { super(context, model, shadow); }
            }
        """,
        "net/minecraft/client/renderer/entity/layers/RenderLayer.java" to """
            package net.minecraft.client.renderer.entity.layers;
            public abstract class RenderLayer<T extends net.minecraft.world.entity.Entity, M extends net.minecraft.client.model.EntityModel<T>> {
                public RenderLayer(net.minecraft.client.renderer.entity.RenderLayerParent<T, M> parent) {}
            }
        """,
        "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); }"
    )

    private val model = """
        package example;
        import com.mojang.blaze3d.vertex.PoseStack;
        import com.mojang.blaze3d.vertex.VertexConsumer;
        import net.minecraft.client.model.EntityModel;
        import net.minecraft.client.model.geom.ModelPart;
        import net.minecraft.client.renderer.RenderType;
        public class OrbModel<T extends Orb> extends EntityModel<T> {
            private final ModelPart body;
            public OrbModel(ModelPart root) { super(RenderType::entityTranslucent); this.body = root; }
            @Override
            public void setupAnim(T orb, float limbSwing, float limbSwingAmount, float ageInTicks, float netHeadYaw, float headPitch) {
                this.body.x = this.body.storePose().x + ageInTicks;
            }
            @Override
            public void renderToBuffer(PoseStack pose, VertexConsumer buffer, int light, int overlay, int color) { body.render(pose, buffer, light, overlay, color); }
            public void copy(ModelPart other) { this.body.copyFrom(other); }
        }
    """

    private val renderer = """
        package example;
        import com.mojang.blaze3d.vertex.PoseStack;
        import net.minecraft.client.renderer.MultiBufferSource;
        import net.minecraft.client.renderer.RenderType;
        import net.minecraft.client.renderer.entity.EntityRenderer;
        import net.minecraft.client.renderer.entity.EntityRendererProvider;
        import net.minecraft.resources.ResourceLocation;
        public class OrbRenderer extends EntityRenderer<Orb> {
            private static final ResourceLocation TEXTURE = ResourceLocation.fromNamespaceAndPath("example", "textures/orb.png");
            private final OrbModel<Orb> model = null;
            public OrbRenderer(EntityRendererProvider.Context context) { super(context); }
            static boolean active(net.minecraft.client.renderer.entity.EntityRenderDispatcher dispatcher, Orb orb) {
                return dispatcher.getRenderer(orb) instanceof OrbRenderer renderer && renderer.model != null;
            }
            @Override
            public void render(Orb orb, float yaw, float partialTicks, PoseStack pose, MultiBufferSource buffers, int light) {
                pose.pushPose();
                pose.mulPose(this.entityRenderDispatcher.cameraOrientation());
                float facing = -this.entityRenderDispatcher.camera.getYRot();
                model.renderToBuffer(pose, buffers.getBuffer(RenderType.entityCutoutNoCull(TEXTURE)), light, 0, -1);
                pose.popPose();
                super.render(orb, yaw, partialTicks, pose, buffers, light);
            }
            @Override
            public ResourceLocation getTextureLocation(Orb orb) { return TEXTURE; }
        }
    """

    private val mob = """
        package example;
        import net.minecraft.client.renderer.entity.EntityRendererProvider;
        import net.minecraft.client.renderer.entity.MobRenderer;
        import net.minecraft.client.renderer.entity.RenderLayerParent;
        import net.minecraft.client.renderer.entity.layers.RenderLayer;
        import net.minecraft.resources.ResourceLocation;
        public class GolemRenderer extends MobRenderer<Golem, OrbModel<Golem>> {
            public GolemRenderer(EntityRendererProvider.Context context) { super(context, null, 0.5F); this.addLayer(new Glow(this)); }
            @Override
            public ResourceLocation getTextureLocation(Golem golem) { return null; }
            static class Glow extends RenderLayer<Golem, OrbModel<Golem>> {
                Glow(RenderLayerParent<Golem, OrbModel<Golem>> parent) { super(parent); }
            }
        }
    """

    private fun fixture(name: String, files: Map<String, String>): Pair<Path, Path> {
        val root = temp.resolve(name).createDirectories(); val apiRoot = temp.resolve("api-$name")
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/main/java/example/Orb.java", "package example; public class Orb extends net.minecraft.world.entity.Entity {}")
        put(root, "src/main/java/example/Golem.java", "package example; public class Golem extends net.minecraft.world.entity.Mob {}")
        files.forEach { (path, code) -> put(root, "src/main/java/example/$path", code) }
        api.forEach { (path, code) -> put(apiRoot, path, code) }
        return root to apiRoot
    }

    private fun run(root: Path, apiRoot: Path): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(apiRoot, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(root)
    }

    @Test fun `buffered model layers keep vertex alpha and reject state spanning a flush or different pipeline`() {
        val (root, sdk) = fixture("deferred-state", emptyMap())
        put(sdk, "com/mojang/blaze3d/systems/RenderSystem.java", """
            package com.mojang.blaze3d.systems;
            public class RenderSystem {
                public static void enableBlend() {}
                public static void disableBlend() {}
                public static void enableDepthTest() {}
                public static void disableDepthTest() {}
                public static void setShaderColor(float r, float g, float b, float a) {}
            }
        """)
        put(sdk, "net/minecraft/client/renderer/RenderType.java", """
            package net.minecraft.client.renderer;
            public class RenderType {
                public static RenderType entityTranslucent(String path) {return null;}
                public static RenderType entityCutout(String path) {return null;}
            }
        """)
        put(sdk, "net/minecraft/client/renderer/MultiBufferSource.java", """
            package net.minecraft.client.renderer;
            public interface MultiBufferSource {
                com.mojang.blaze3d.vertex.VertexConsumer getBuffer(RenderType type);
                void endBatch();
            }
        """)
        put(sdk, "net/minecraft/client/model/Model.java", """
            package net.minecraft.client.model;
            public class Model {
                public void renderToBuffer(Object pose, com.mojang.blaze3d.vertex.VertexConsumer out, int light, int overlay, int color) {}
            }
        """)
        val example = """
            package example;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.client.renderer.MultiBufferSource;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            import com.mojang.blaze3d.systems.RenderSystem;
            import net.minecraft.client.model.Model;
            class Layer {
                void draw(Model model, MultiBufferSource buffers, boolean translucent) {
                    final VertexConsumer out = buffers.getBuffer(RenderType.entityTranslucent("cracks"));
                    RenderSystem.enableBlend();
                    RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 0.5F);
                    model.renderToBuffer(null, out, 1, 0, 0x80FFFFFF);
                    RenderSystem.disableBlend();
                    RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
                }
            }
        """.trimIndent()
        fun apply(text: String): String {
            val file = put(root, "src/main/java/example/Layer.java", text)
            val solver = CombinedTypeSolver(JavaParserTypeSolver(sdk), JavaParserTypeSolver(root.resolve("src/main/java")), ReflectionTypeSolver())
            val parser = com.github.javaparser.JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(solver)))
            val unit = parser.parse(file).result.orElseThrow()
            val layer = unit.getClassByName("Layer").orElseThrow()
            val actions = mutableListOf<() -> Unit>()
            val notes = mutableListOf<Pair<com.github.javaparser.ast.CompilationUnit, String>>()
            com.modporter.rules.neoforge1211to2612.Neo2612BufferedLayerState(solver, mapOf("example.Layer" to layer))
                .plan(unit, layer, actions, notes)
            actions.forEach { it() }
            assertEquals(actions.size, notes.size)
            return unit.toString()
        }
        val result = apply(example)
        assertContains(result, "RenderType.entityTranslucent")
        assertContains(result, "model.renderToBuffer(null, out, 1, 0, 0x80FFFFFF)")
        assertFalse("RenderSystem.enableBlend()" in result, result)
        val guarded = example.replace("RenderSystem.enableBlend();", "if (translucent) { RenderSystem.enableBlend(); RenderSystem.enableDepthTest();")
            .replace("0.5F);", "0.5F); }")
            .replace("RenderSystem.disableBlend();", "if (translucent) { RenderSystem.disableBlend(); RenderSystem.disableDepthTest();")
            .replace("1.0F, 1.0F, 1.0F, 1.0F);", "1.0F, 1.0F, 1.0F, 1.0F); }")
        assertFalse("RenderSystem.enableBlend()" in apply(guarded))
        for (other in listOf(example.replace("entityTranslucent", "entityCutout"),
            example.replace("RenderSystem.disableBlend()", "buffers.endBatch(); RenderSystem.disableBlend()"),
            guarded.replace("model.renderToBuffer", "buffers.endBatch(); model.renderToBuffer"),
            guarded.replace("if (translucent)", "if (Boolean.getBoolean(\"state\"))"),
            guarded.replace("if (translucent) { RenderSystem.disableBlend", "if (!translucent) { RenderSystem.disableBlend"),
            example.replace("0.5F", "0.2F"))) {
            assertContains(apply(other), "RenderSystem.enableBlend()")
        }
    }

    @Test fun `native arm pose uses the entity captured during extraction and rejects model escapes`() {
        val pose = """
            package example;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.world.entity.HumanoidArm;
            import net.minecraft.world.entity.LivingEntity;
            import net.neoforged.neoforge.client.IArmPoseTransformer;
            class Gesture implements IArmPoseTransformer {
                @Override public void applyTransform(HumanoidModel<?> model, LivingEntity who, HumanoidArm arm) {
                    if (who != null) model.leftArm.xRot = 1.0F;
                }
            }
        """.trimIndent()
        val (root, sdk) = fixture("arm-transformer", mapOf("Gesture.java" to pose,
            "Unused.java" to "package example; import net.neoforged.neoforge.client.IArmPoseTransformer; class Unused {}"))
        put(sdk, "net/minecraft/world/entity/HumanoidArm.java", "package net.minecraft.world.entity; public enum HumanoidArm { LEFT, RIGHT }")
        put(sdk, "net/neoforged/neoforge/client/IArmPoseTransformer.java", """
            package net.neoforged.neoforge.client;
            public interface IArmPoseTransformer {
                void applyTransform(net.minecraft.client.model.HumanoidModel<?> model, net.minecraft.world.entity.LivingEntity entity, net.minecraft.world.entity.HumanoidArm arm);
            }
        """)
        val file = root.resolve("src/main/java/example/Gesture.java")
        val escape = pose.replace("model.leftArm.xRot = 1.0F", "System.out.println(model)")
        file.writeText(escape)
        val refused = run(root, sdk)
        assertTrue(refused.errors.any { "model escapes native arm access" in it }, refused.errors.joinToString())
        assertEquals(escape, file.readText())
        file.writeText(pose)
        val result = run(root, sdk)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertContains(output, "implements com.modporter.generated.example.v2612.client.entity.LegacyArmPoseTransformer")
        assertContains(output, "HumanoidModel<?> model, LivingEntity who, HumanoidArm arm")
        assertFalse("LegacyHumanoidModel" in output, output)
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity")
        assertContains(generated.resolve("LegacyArmPoseTransformer.java").readText(), "state.getRenderData(LegacyArmorWearer.WEARER)")
        assertContains(generated.resolve("LegacyArmorWearer.java").readText(), "state.setRenderData(WEARER, entity)")
    }

    @Test fun `source models renderers and layers move onto the generated 1_21_1 contracts`() {
        val (root, apiRoot) = fixture("accepted", mapOf("OrbModel.java" to model, "OrbRenderer.java" to renderer, "GolemRenderer.java" to mob,
            "RendererAccessor.java" to """
                package example;
                import net.minecraft.client.renderer.entity.EntityRenderer;
                import org.spongepowered.asm.mixin.Mixin;
                @Mixin(EntityRenderer.class)
                public interface RendererAccessor {}
            """))
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.client.entity"
        val modelOut = root.resolve("src/main/java/example/OrbModel.java").readText()
        assertTrue(modelOut.contains("import $pkg.LegacyEntityModel;"), modelOut)
        assertTrue(modelOut.contains("extends LegacyEntityModel<T>"), modelOut)
        assertTrue(modelOut.contains("super(net.minecraft.client.renderer.rendertype.RenderTypes::entityTranslucent)"), modelOut)
        assertTrue(modelOut.contains("this.body.storePose().x() + ageInTicks"), modelOut)
        assertTrue(modelOut.contains("this.body.x = "), modelOut)
        assertTrue(modelOut.contains("$pkg.LegacyModelParts.copyFrom(this.body, other);"), modelOut)
        val rendererOut = root.resolve("src/main/java/example/OrbRenderer.java").readText()
        assertTrue(rendererOut.contains("extends LegacyEntityRenderer<Orb>"), rendererOut)
        assertTrue(rendererOut.contains("dispatcher.getRenderer(orb) instanceof OrbRenderer renderer"), rendererOut)
        assertTrue(rendererOut.contains("pose.mulPose($pkg.LegacyEntityRenderer.cameraOrientation());"), rendererOut)
        assertTrue(rendererOut.contains("this.entityRenderDispatcher.camera.yRot()"), rendererOut)
        assertTrue(rendererOut.contains("RenderTypes.entityCutout(TEXTURE)"), rendererOut)
        assertTrue(rendererOut.contains("super.render(orb, yaw, partialTicks, pose, buffers, light);"), rendererOut)
        val mobOut = root.resolve("src/main/java/example/GolemRenderer.java").readText()
        assertTrue(mobOut.contains("extends LegacyMobRenderer<Golem, OrbModel<Golem>>"), mobOut)
        assertTrue(mobOut.contains("extends LegacyRenderLayer<Golem, OrbModel<Golem>>"), mobOut)
        assertTrue(mobOut.contains("LegacyRenderLayerParent<Golem, OrbModel<Golem>> parent"), mobOut)
        // A mixin targets the vanilla class, which stays a 26.1.2 class.
        assertTrue(root.resolve("src/main/java/example/RendererAccessor.java").readText().contains("@Mixin(EntityRenderer.class)"))
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity")
        for (name in listOf("LegacyModel", "LegacyEntityModel", "LegacyModelParts", "LegacyEntityRenderer", "LegacyLivingEntityRenderer",
                "LegacyMobRenderer", "LegacyRenderLayer", "LegacyRenderLayerParent", "LegacyEyesLayer", "LegacyEntityBuffers")) {
            assertTrue(generated.resolve("$name.java").exists(), name)
        }
        assertTrue(generated.resolve("LegacyLivingEntityRenderer.java").readText().contains("poseStack.translate(0.0F, -1.501F, 0.0F);"))
    }

    @Test fun `custom iron golem models retain separate arm preparation and head and leg animation`() {
        val (root, apiRoot) = fixture("golem", mapOf("CustomModel.java" to """
            package example;
            import net.minecraft.client.model.IronGolemModel;
            import net.minecraft.client.model.geom.ModelPart;
            import net.minecraft.world.entity.animal.IronGolem;
            public class CustomModel<T extends IronGolem> extends IronGolemModel<T> {
                public CustomModel(ModelPart root) { super(root); }
                public ModelPart arm() { return getFlowerHoldingArm(); }
            }
        """))
        put(apiRoot, "net/minecraft/world/entity/animal/IronGolem.java",
            "package net.minecraft.world.entity.animal; public class IronGolem extends net.minecraft.world.entity.Mob {}")
        put(apiRoot, "net/minecraft/client/model/IronGolemModel.java", """
            package net.minecraft.client.model;
            import net.minecraft.client.model.geom.ModelPart;
            public class IronGolemModel<T extends net.minecraft.world.entity.animal.IronGolem> extends EntityModel<T> {
                public IronGolemModel(ModelPart root) { super(null); }
                public ModelPart getFlowerHoldingArm() { return null; }
            }
        """)
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val source = root.resolve("src/main/java/example/CustomModel.java").readText()
        assertTrue(source.contains("LegacyIronGolemModel<T>") && source.contains("return getFlowerHoldingArm();"), source)
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity/LegacyIronGolemModel.java").readText()
        assertTrue(generated.contains("new IronGolemModel(reference)") && generated.contains("animator.setupAnim(state);"), generated)
        assertFalse(generated.contains("new IronGolemModel(root)"), generated)
    }

    @Test fun `a legacy renderer bound to a vanilla model without a legacy transport fails closed`() {
        val (root, apiRoot) = fixture("humanoid", mapOf("ZombieRenderer.java" to """
            package example;
            import net.minecraft.client.model.IllagerModel;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.client.renderer.entity.MobRenderer;
            public class ZombieRenderer extends MobRenderer<Golem, ZombieModel> {
                public ZombieRenderer(EntityRendererProvider.Context context) { super(context, null, 0.5F); }
                public net.minecraft.resources.ResourceLocation getTextureLocation(Golem golem) { return null; }
            }
            class ZombieModel extends IllagerModel<Golem> {}
        """))
        val before = root.resolve("src/main/java/example/ZombieRenderer.java").readText()
        val result = run(root, apiRoot)
        assertTrue(result.errors.any { it.contains("example.ZombieModel extends net.minecraft.client.model.IllagerModel") && it.contains("has no 26.1.2 legacy model transport") },
            result.errors.joinToString())
        assertEquals(before, root.resolve("src/main/java/example/ZombieRenderer.java").readText())
    }

    @Test fun `a source model on a vanilla entity model without a legacy transport fails closed`() {
        val (root, apiRoot) = fixture("armor", mapOf("ArmorModel.java" to """
            package example;
            import net.minecraft.client.model.IllagerModel;
            public class ArmorModel extends IllagerModel<net.minecraft.world.entity.LivingEntity> {}
        """))
        val before = root.resolve("src/main/java/example/ArmorModel.java").readText()
        val result = run(root, apiRoot)
        assertTrue(result.errors.any { it.contains("Source model ArmorModel extends the 1.21.1 vanilla entity model net.minecraft.client.model.IllagerModel") },
            result.errors.joinToString())
        assertEquals(before, root.resolve("src/main/java/example/ArmorModel.java").readText())
    }

    @Test fun `humanoid models and mob renderers move onto the 1_21_1 humanoid transport`() {
        val knight = """
            package example;
            import net.minecraft.client.model.AnimationUtils;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.client.model.geom.ModelPart;
            public class KnightModel extends HumanoidModel<Golem> {
                public KnightModel(ModelPart root) { super(root); }
                @Override
                public void setupAnim(Golem golem, float limbSwing, float limbSwingAmount, float ageInTicks, float netHeadYaw, float headPitch) {
                    super.setupAnim(golem, limbSwing, limbSwingAmount, ageInTicks, netHeadYaw, headPitch);
                    if (this.rightArmPose == HumanoidModel.ArmPose.THROW_SPEAR) this.rightArm.xRot = 0.0F;
                    AnimationUtils.animateZombieArms(this.leftArm, this.rightArm, true, this.attackTime, ageInTicks);
                }
            }
        """
        fun renderer(scale: String, layer: String = "") = """
            package example;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
            public class KnightRenderer extends HumanoidMobRenderer<Golem, KnightModel> {
                public KnightRenderer(EntityRendererProvider.Context context) { super(context, new KnightModel(null), 0.5F$scale); $layer }
                public net.minecraft.resources.ResourceLocation getTextureLocation(Golem golem) { return null; }
            }
        """
        val (root, apiRoot) = fixture("humanoid-transport", mapOf("KnightModel.java" to knight, "KnightRenderer.java" to renderer(", 1.2F, 1.0F, 1.2F")))
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val model = root.resolve("src/main/java/example/KnightModel.java").readText()
        assertTrue(model.contains("public class KnightModel extends LegacyHumanoidModel<Golem>"), model)
        // HumanoidModel.ArmPose stays the 26.1.2 enum of the unchanged owner; THROW_SPEAR is its THROW_TRIDENT.
        assertTrue(model.contains("this.rightArmPose == net.minecraft.client.model.HumanoidModel.ArmPose.THROW_TRIDENT"), model)
        assertTrue(model.contains("LegacyAnimationUtils.animateZombieArms(this.leftArm, this.rightArm, true, this.attackTime, ageInTicks)"), model)
        val renderer = root.resolve("src/main/java/example/KnightRenderer.java").readText()
        assertTrue(renderer.contains("public class KnightRenderer extends LegacyHumanoidMobRenderer<Golem, KnightModel>"), renderer)
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity")
        val humanoid = generated.resolve("LegacyHumanoidMobRenderer.java").readText()
        assertTrue(humanoid.contains("extends HumanoidMobRenderer<T, LegacyHumanoidState<T>, LegacyHumanoidModelHandle<T>>"), humanoid)
        assertTrue(humanoid.contains("M extends LegacyHumanoidModel<T>"), humanoid)
        assertTrue(humanoid.contains("LegacyHumanoidModelHandle.headTransforms(scaleX, scaleY, scaleZ)"), humanoid)
        assertFalse(generated.resolve("LegacyMobRenderer.java").readText().contains("@CONSTRUCTORS@"))
        for (name in listOf("LegacyHumanoidModel", "LegacyArmedModel", "LegacyAnimationUtils", "LegacyHumanoidState", "LegacyHumanoidModelHandle")) {
            assertTrue(generated.resolve("$name.java").exists(), name)
        }

        // A head item scale 26.1.2 cannot carry, and a 1.21.1 vanilla layer without a legacy class, fail closed.
        val (scaled, scaledApi) = fixture("humanoid-scale", mapOf("KnightModel.java" to knight, "KnightRenderer.java" to renderer(", 1.2F, 0.9F, 1.2F")))
        assertTrue(run(scaled, scaledApi).errors.any { it.contains("humanoid head item scale has no 26.1.2 transform") })
        val (layered, layeredApi) = fixture("humanoid-layer", mapOf("KnightModel.java" to knight,
            "KnightRenderer.java" to renderer("", "Object layer = new net.minecraft.client.renderer.entity.layers.ItemInHandLayer<>(this, null);")))
        assertTrue(run(layered, layeredApi).errors.any { it.contains("The 1.21.1 vanilla layer ItemInHandLayer has no 26.1.2 legacy layer transport") })
    }

    @Test fun `legacy render bodies only run inside their own submission`() {
        val direct = """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.MultiBufferSource;
            public class Twin {
                void draw(OrbRenderer renderer, Orb orb, PoseStack pose, MultiBufferSource buffers) { renderer.render(orb, 0F, 0F, pose, buffers, 0); }
            }
        """
        val (root, apiRoot) = fixture("direct", mapOf("OrbModel.java" to model, "OrbRenderer.java" to renderer, "Twin.java" to direct))
        assertTrue(run(root, apiRoot).errors.any { it.contains("outside the renderer's own render body has no submission") })
        // The name tag light follows the light passed to super.render, as in 1.21.1; the partial tick may not change.
        val bright = renderer.replace("super.render(orb, yaw, partialTicks, pose, buffers, light);", "super.render(orb, yaw, partialTicks, pose, buffers, 15728880);")
        val (lit, litApi) = fixture("bright", mapOf("OrbModel.java" to model, "OrbRenderer.java" to bright))
        val accepted = run(lit, litApi)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        val late = renderer.replace("super.render(orb, yaw, partialTicks, pose, buffers, light);", "super.render(orb, yaw, 1.0F, pose, buffers, light);")
        val (other, otherApi) = fixture("late", mapOf("OrbModel.java" to model, "OrbRenderer.java" to late))
        assertTrue(run(other, otherApi).errors.any { it.contains("Legacy super render must pass the render body's own entity, partial tick and buffers") })

        val genericRenderer = """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.resources.ResourceLocation;
            public class GenericOrbRenderer<T extends Orb> extends EntityRenderer<T> {
                public GenericOrbRenderer(EntityRendererProvider.Context context) { super(context); }
                @Override
                public void render(Orb orb, float yaw, float partialTicks, PoseStack pose, MultiBufferSource buffers, int light) {
                    super.render((T) orb, yaw, partialTicks, pose, buffers, light);
                }
                @Override
                public ResourceLocation getTextureLocation(T orb) { return null; }
            }
        """
        val (genRoot, genApi) = fixture("generic-super-cast", mapOf("GenericOrbRenderer.java" to genericRenderer))
        val genResult = run(genRoot, genApi)
        assertTrue(genResult.errors.isEmpty(), genResult.errors.joinToString())

        val subOrb = "package example; public class SubOrb extends Orb {}"
        val narrowingRenderer = genericRenderer
            .replace("super.render((T) orb,", "super.render((SubOrb) orb,")
        val (narrowRoot, narrowApi) = fixture("narrow-super-cast", mapOf("SubOrb.java" to subOrb, "GenericOrbRenderer.java" to narrowingRenderer))
        assertTrue(run(narrowRoot, narrowApi).errors.any { it.contains("Legacy super render must pass the render body's own entity, partial tick and buffers") })
    }

    @Test fun `legacy item rendering submits into the entity submission through private helpers`() {
        val thrown = """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.ItemInHandRenderer;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.client.renderer.entity.ItemRenderer;
            import net.minecraft.world.item.ItemDisplayContext;
            import net.minecraft.world.item.ItemStack;
            public class ThrownRenderer extends EntityRenderer<Orb> {
                public ThrownRenderer(EntityRendererProvider.Context context) { super(context); }
                @Override
                public void render(Orb orb, float yaw, float partialTicks, PoseStack pose, MultiBufferSource buffers, int light) {
                    this.drawItem(pose, buffers, light);
                }
                private void drawItem(PoseStack pose, MultiBufferSource buffer, int light) {
                    ItemRenderer items = Minecraft.getInstance().getItemRenderer();
                    items.renderStatic(new ItemStack(), ItemDisplayContext.GROUND, light, 0, pose, buffer, null, 0);
                    com.mojang.blaze3d.vertex.VertexConsumer glint = ItemRenderer.getArmorFoilBuffer(buffer, null, true);
                    ItemInHandRenderer hands = new ItemInHandRenderer(Minecraft.getInstance(), null, Minecraft.getInstance().getItemRenderer());
                    hands.renderItem(null, new ItemStack(), ItemDisplayContext.GROUND, false, pose, buffer, light);
                    Minecraft.getInstance().getEntityRenderDispatcher().getItemInHandRenderer().renderItem(null, new ItemStack(), ItemDisplayContext.GROUND, false, pose, buffer, light);
                }
                @Override
                public net.minecraft.resources.ResourceLocation getTextureLocation(Orb orb) { return null; }
            }
        """
        val (root, apiRoot) = fixture("thrown", mapOf("ThrownRenderer.java" to thrown))
        put(apiRoot, "net/minecraft/client/renderer/entity/EntityRenderDispatcher.java", """
            package net.minecraft.client.renderer.entity;
            public class EntityRenderDispatcher {
                public net.minecraft.client.renderer.ItemInHandRenderer getItemInHandRenderer() { return null; }
            }
        """)
        mapOf(
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/item/ItemDisplayContext.java" to "package net.minecraft.world.item; public enum ItemDisplayContext { NONE, GROUND }",
            "net/minecraft/client/Minecraft.java" to """
                package net.minecraft.client;
                public class Minecraft {
                    public static Minecraft getInstance() { return null; }
                    public net.minecraft.client.renderer.entity.ItemRenderer getItemRenderer() { return null; }
                    public net.minecraft.client.renderer.entity.EntityRenderDispatcher getEntityRenderDispatcher() { return null; }
                }
            """,
            "net/minecraft/client/renderer/entity/ItemRenderer.java" to """
                package net.minecraft.client.renderer.entity;
                import net.minecraft.world.item.*;
                public class ItemRenderer {
                    public void renderStatic(ItemStack stack, ItemDisplayContext context, int light, int overlay, com.mojang.blaze3d.vertex.PoseStack pose,
                        net.minecraft.client.renderer.MultiBufferSource buffers, net.minecraft.world.level.Level level, int seed) {}
                    public static com.mojang.blaze3d.vertex.VertexConsumer getArmorFoilBuffer(net.minecraft.client.renderer.MultiBufferSource buffers,
                        net.minecraft.client.renderer.RenderType type, boolean foil) { return null; }
                }
            """,
            "net/minecraft/client/renderer/ItemInHandRenderer.java" to """
                package net.minecraft.client.renderer;
                import net.minecraft.world.item.*;
                public class ItemInHandRenderer {
                    public ItemInHandRenderer(net.minecraft.client.Minecraft minecraft, net.minecraft.client.renderer.entity.EntityRenderDispatcher dispatcher,
                        net.minecraft.client.renderer.entity.ItemRenderer items) {}
                    public void renderItem(net.minecraft.world.entity.LivingEntity holder, ItemStack stack, ItemDisplayContext context, boolean leftHand,
                        com.mojang.blaze3d.vertex.PoseStack pose, MultiBufferSource buffers, int light) {}
                }
            """
        ).forEach { (path, code) -> put(apiRoot, path, code) }
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/ThrownRenderer.java").readText()
        val target = "com.modporter.generated.example.v2612.client.entity.LegacyEntityItemRenderer"
        assertTrue(output.contains("$target items = $target.instance();"), output)
        assertTrue(output.contains("items.renderStatic(new ItemStack(), ItemDisplayContext.GROUND, light, 0, pose, buffer, null, 0);"), output)
        assertTrue(output.contains("glint = $target.getArmorFoilBuffer(buffer, null, true);"), output)
        assertTrue(output.contains("$target.InHand hands = new $target.InHand(Minecraft.getInstance(), null, $target.instance());"), output)
        assertContains(output, "$target.InHand.fromClient(Minecraft.getInstance()).renderItem(null, new ItemStack(), ItemDisplayContext.GROUND, false, pose, buffer, light)")
        assertFalse(output.contains("import net.minecraft.client.renderer.ItemInHandRenderer;"), output)
        assertFalse(output.contains("import net.minecraft.client.renderer.entity.ItemRenderer;"), output)
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity/LegacyEntityItemRenderer.java").exists())
    }

    @Test fun `a legacy layer keeping the renderer context's item in hand renderer in a field holds the legacy InHand`() {
        fun holder(extra: String = "", creation: String = "context.getItemInHandRenderer()") = """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.ItemInHandRenderer;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.client.renderer.entity.MobRenderer;
            import net.minecraft.client.renderer.entity.RenderLayerParent;
            import net.minecraft.client.renderer.entity.layers.RenderLayer;
            import net.minecraft.world.item.ItemDisplayContext;
            import net.minecraft.world.item.ItemStack;
            public class HolderRenderer extends MobRenderer<Golem, OrbModel<Golem>> {
                public HolderRenderer(EntityRendererProvider.Context context) { super(context, null, 0.5F); this.addLayer(new Held(this, $creation)); }
                public net.minecraft.resources.ResourceLocation getTextureLocation(Golem golem) { return null; }
                static class Held extends RenderLayer<Golem, OrbModel<Golem>> {
                    private final ItemInHandRenderer handRenderer;
                    Held(RenderLayerParent<Golem, OrbModel<Golem>> parent, ItemInHandRenderer handRenderer) { super(parent); this.handRenderer = handRenderer; }
                    public void render(PoseStack pose, MultiBufferSource buffers, int light, Golem golem, float a, float b, float c, float d, float e, float f) {
                        this.drawItem(pose, buffers, light);
                    }
                    private void drawItem(PoseStack pose, MultiBufferSource buffers, int light) {
                        this.handRenderer.renderItem(null, new ItemStack(), ItemDisplayContext.GROUND, false, pose, buffers, light);
                    }
                    $extra
                }
            }
        """
        val itemApi = mapOf(
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/item/ItemDisplayContext.java" to "package net.minecraft.world.item; public enum ItemDisplayContext { NONE, GROUND }",
            "net/minecraft/client/renderer/entity/EntityRendererProvider.java" to """
                package net.minecraft.client.renderer.entity;
                public interface EntityRendererProvider<T extends net.minecraft.world.entity.Entity> {
                    class Context {
                        public net.minecraft.client.model.geom.ModelPart bakeLayer(net.minecraft.client.model.geom.ModelLayerLocation layer) { return null; }
                        public net.minecraft.client.renderer.ItemInHandRenderer getItemInHandRenderer() { return null; }
                    }
                }
            """,
            "net/minecraft/client/renderer/ItemInHandRenderer.java" to """
                package net.minecraft.client.renderer;
                import net.minecraft.world.item.*;
                public class ItemInHandRenderer {
                    public void renderItem(net.minecraft.world.entity.LivingEntity holder, ItemStack stack, ItemDisplayContext context, boolean leftHand,
                        com.mojang.blaze3d.vertex.PoseStack pose, MultiBufferSource buffers, int light) {}
                }
            """)
        fun port(name: String, source: String): Pair<Path, com.modporter.core.pipeline.PassResult> {
            val (root, apiRoot) = fixture(name, mapOf("OrbModel.java" to model, "HolderRenderer.java" to source))
            itemApi.forEach { (path, code) -> put(apiRoot, path, code) }
            return root to run(root, apiRoot)
        }
        val (root, result) = port("held-field", holder())
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/HolderRenderer.java").readText()
        val target = "com.modporter.generated.example.v2612.client.entity.LegacyEntityItemRenderer"
        assertTrue(output.contains("private final $target.InHand handRenderer;"), output)
        assertTrue(output.contains("Held(LegacyRenderLayerParent<Golem, OrbModel<Golem>> parent, $target.InHand handRenderer)"), output)
        assertTrue(output.contains("this.addLayer(new Held(this, $target.InHand.of(context)));"), output)
        assertTrue(output.contains("this.handRenderer.renderItem(null, new ItemStack(), ItemDisplayContext.GROUND, false, pose, buffers, light);"), output)
        assertFalse(output.contains("import net.minecraft.client.renderer.ItemInHandRenderer;"), output)
        assertTrue(result.notes.any { it.section == "Legacy entity item rendering" && it.text.contains("HolderRenderer.java") &&
            it.text.contains("`Held.handRenderer` keeps the 1.21.1 renderer context's ItemInHandRenderer") }, result.notes.joinToString { it.text })
        val template = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity/LegacyEntityItemRenderer.java").readText()
        assertTrue(template.contains("public static InHand of(net.minecraft.client.renderer.entity.EntityRendererProvider.Context context)"), template)

        // Another renderer handed to a creation, or the field read for more than renderItem, has no proven transport.
        val (_, other) = port("held-other", holder(creation = "null"))
        assertTrue(other.errors.any { it.contains("Held.handRenderer is created with another renderer than the renderer context's item in hand renderer") },
            other.errors.joinToString())
        val (_, read) = port("held-read", holder(extra = "Object hands() { return this.handRenderer; }"))
        assertTrue(read.errors.any { it.contains("Held.handRenderer is used other than as the receiver of renderItem(7 arguments)") }, read.errors.joinToString())
    }

    @Test fun `legacy living renderers keep the legacy model behind the 26_1_2 model slot`() {
        val accessor = """
            package example;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.client.renderer.entity.LivingEntityRenderer;
            import net.minecraft.client.renderer.entity.MobRenderer;
            public class StatueRenderer extends MobRenderer<Golem, OrbModel<Golem>> {
                public StatueRenderer(EntityRendererProvider.Context context) { super(context, null, 0.5F); }
                public net.minecraft.resources.ResourceLocation getTextureLocation(Golem golem) { return null; }
                float attack() { return this.getModel().attackTime + (LivingEntityRenderer.isEntityUpsideDown(null) ? 1 : 0); }
            }
        """
        val (root, apiRoot) = fixture("slot", mapOf("OrbModel.java" to model, "StatueRenderer.java" to accessor))
        put(apiRoot, "net/minecraft/client/renderer/entity/LivingEntityRenderer.java", """
            package net.minecraft.client.renderer.entity;
            public abstract class LivingEntityRenderer<T extends net.minecraft.world.entity.LivingEntity, M extends net.minecraft.client.model.EntityModel<T>>
                extends EntityRenderer<T> implements RenderLayerParent<T, M> {
                public LivingEntityRenderer(EntityRendererProvider.Context context, M model, float shadow) { super(context); }
                public M getModel() { return null; }
                public static boolean isEntityUpsideDown(net.minecraft.world.entity.LivingEntity entity) { return false; }
            }
        """)
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/StatueRenderer.java").readText()
        assertTrue(output.contains("this.legacyModel().attackTime"), output)
        assertTrue(output.contains("com.modporter.generated.example.v2612.client.entity.LegacyLivingValues.isEntityUpsideDown(null)"), output)
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity")
        assertTrue(generated.resolve("LegacyMobRenderer.java").readText().contains("extends MobRenderer<T, LegacyLivingState<T>, LegacyModelHandle<T>>"))
        assertTrue(generated.resolve("LegacyLivingEntityRenderer.java").readText().contains("new RenderLivingEvent.Pre<>(state, this"))
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/entity/LegacyCulling.java").exists())

        // A 1.21.1 getModel() override (a renderer choosing its model per frame) overrides the legacy model hook and keeps
        // its writes to the model field, which the render draws.
        val overriding = accessor.replace("float attack()", """
            @Override
            public OrbModel<Golem> getModel() { return super.getModel(); }
            public void render(Golem golem, float yaw, float partialTicks, com.mojang.blaze3d.vertex.PoseStack pose,
                    net.minecraft.client.renderer.MultiBufferSource buffers, int light) {
                this.model = this.getModel();
                super.render(golem, yaw, partialTicks, pose, buffers, light);
            }
            float attack()""".trimIndent())
        val (other, otherApi) = fixture("override", mapOf("OrbModel.java" to model, "StatueRenderer.java" to overriding))
        put(otherApi, "net/minecraft/client/renderer/entity/LivingEntityRenderer.java", """
            package net.minecraft.client.renderer.entity;
            public abstract class LivingEntityRenderer<T extends net.minecraft.world.entity.LivingEntity, M extends net.minecraft.client.model.EntityModel<T>>
                extends EntityRenderer<T> implements RenderLayerParent<T, M> {
                protected M model;
                public LivingEntityRenderer(EntityRendererProvider.Context context, M model, float shadow) { super(context); }
                public M getModel() { return null; }
                public static boolean isEntityUpsideDown(net.minecraft.world.entity.LivingEntity entity) { return false; }
            }
        """)
        val overridden = run(other, otherApi)
        assertTrue(overridden.errors.isEmpty(), overridden.errors.joinToString())
        val hook = other.resolve("src/main/java/example/StatueRenderer.java").readText()
        assertTrue(hook.contains("public OrbModel<Golem> legacyModel() { return super.legacyModel(); }"), hook)
        assertTrue(hook.contains("this.model = this.legacyModel();"), hook)
    }

    @Test fun `entity culling contracts move onto the source entity`() {
        val entities = mapOf(
            "Serpent.java" to """
                package example;
                public class Serpent extends net.minecraft.world.entity.Mob {
                    public Serpent() { this.noCulling = true; }
                    @Override
                    public net.minecraft.world.phys.AABB getBoundingBoxForCulling() { return super.getBoundingBoxForCulling().inflate(3.0); }
                }
            """,
            "Hatchling.java" to "package example; public class Hatchling extends Serpent { void wake() { noCulling = false; } }")
        val (root, apiRoot) = fixture("culling", entities)
        put(apiRoot, "net/minecraft/world/phys/AABB.java", "package net.minecraft.world.phys; public class AABB { public AABB inflate(double value) { return this; } }")
        put(apiRoot, "net/minecraft/world/entity/Entity.java", """
            package net.minecraft.world.entity;
            public class Entity {
                public int tickCount;
                public boolean noCulling;
                public net.minecraft.world.phys.AABB getBoundingBoxForCulling() { return null; }
            }
        """)
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val serpent = root.resolve("src/main/java/example/Serpent.java").readText()
        val contract = "com.modporter.generated.example.v2612.entity.LegacyCulling"
        assertTrue(serpent.contains("implements $contract"), serpent)
        assertTrue(serpent.contains("public boolean noCulling;"), serpent)
        assertTrue(serpent.contains("return this.noCulling;"), serpent)
        assertTrue(serpent.contains("return this.getBoundingBoxForCulling();"), serpent)
        assertTrue(serpent.contains("$contract.vanillaCullingBox(this).inflate(3.0)"), serpent)
        assertFalse(serpent.contains("@Override\n    public net.minecraft.world.phys.AABB getBoundingBoxForCulling()"), serpent)
        val hatchling = root.resolve("src/main/java/example/Hatchling.java").readText()
        assertFalse(hatchling.contains("implements"), hatchling)
        assertFalse(hatchling.contains("public boolean noCulling;"), hatchling)
    }

    @Test fun `trident poses foil buffers and animation states follow their 26_1_2 counterparts`() {
        val pose = """
            package example;
            import net.minecraft.client.model.HumanoidModel;
            public class Poses {
                int lift(HumanoidModel.ArmPose pose) {
                    switch (pose) { case THROW_SPEAR: return 1; default: return pose == HumanoidModel.ArmPose.THROW_SPEAR ? 2 : 0; }
                }
            }
        """
        val foil = """
            package example;
            import net.minecraft.client.renderer.entity.ItemRenderer;
            public class Foil {
                com.mojang.blaze3d.vertex.VertexConsumer foil(net.minecraft.client.renderer.MultiBufferSource buffers, net.minecraft.client.renderer.RenderType type) {
                    return ItemRenderer.getFoilBufferDirect(buffers, type, false, true);
                }
            }
        """
        val animated = """
            package example;
            import net.minecraft.world.entity.AnimationState;
            public class Dancer extends net.minecraft.world.entity.Mob {
                public final AnimationState dance = new AnimationState();
                void tick() { this.dance.startIfStopped(this.tickCount); }
            }
        """
        val (root, apiRoot) = fixture("counterparts", mapOf("Poses.java" to pose, "Foil.java" to foil, "Dancer.java" to animated))
        put(apiRoot, "net/minecraft/client/model/HumanoidModel.java", """
            package net.minecraft.client.model;
            public class HumanoidModel<T extends net.minecraft.world.entity.LivingEntity> {
                public static enum ArmPose { EMPTY, THROW_SPEAR }
            }
        """)
        put(apiRoot, "net/minecraft/client/renderer/entity/ItemRenderer.java", """
            package net.minecraft.client.renderer.entity;
            public class ItemRenderer {
                public static com.mojang.blaze3d.vertex.VertexConsumer getFoilBufferDirect(net.minecraft.client.renderer.MultiBufferSource buffers,
                    net.minecraft.client.renderer.RenderType type, boolean noEntity, boolean glint) { return null; }
            }
        """)
        put(apiRoot, "net/minecraft/world/entity/AnimationState.java", "package net.minecraft.world.entity; public class AnimationState { public void startIfStopped(int tick) {} }")
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val poses = root.resolve("src/main/java/example/Poses.java").readText()
        assertTrue(poses.contains("case THROW_TRIDENT:") && poses.contains("HumanoidModel.ArmPose.THROW_TRIDENT"), poses)
        // A kept member type is named through its unchanged owner, whose import now names the legacy model.
        assertTrue(poses.contains("int lift(net.minecraft.client.model.HumanoidModel.ArmPose pose)"), poses)
        val foiled = root.resolve("src/main/java/example/Foil.java").readText()
        assertTrue(foiled.contains("net.minecraft.client.renderer.feature.ItemFeatureRenderer.getFoilBuffer(buffers, type, false, true)"), foiled)
        assertFalse(foiled.contains("import net.minecraft.client.renderer.entity.ItemRenderer;"), foiled)
        val dancer = root.resolve("src/main/java/example/Dancer.java").readText()
        assertTrue(dancer.contains("LegacyAnimationState dance = new"), dancer)
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/entity/LegacyAnimationState.java").readText()
            .contains("this.accumulatedTime + (long) ((float) (now - this.lastTime) * speed)"))
    }

    @Test fun `vanilla 1_21_1 models a project names are generated with their 1_21_1 meshes`() {
        val (root, apiRoot) = fixture("vanilla-models", mapOf(
            "PigLikeRenderer.java" to """
                package example;
                import net.minecraft.client.model.PigModel;
                import net.minecraft.client.renderer.entity.EntityRendererProvider;
                import net.minecraft.client.renderer.entity.MobRenderer;
                public class PigLikeRenderer extends MobRenderer<Golem, PigModel<Golem>> {
                    public PigLikeRenderer(EntityRendererProvider.Context context) { super(context, new PigModel<>(null), 0.7F); }
                    public net.minecraft.resources.ResourceLocation getTextureLocation(Golem golem) { return null; }
                }
            """,
            // A layer definition factory names its model only through the import of a static receiver.
            "Layers.java" to """
                package example;
                import net.minecraft.client.model.SlimeModel;
                public class Layers {
                    public static Object slime() { return SlimeModel.createOuterBodyLayer(); }
                }
            """,
            // The 26.1.2 RABBIT layer is a regrouped 26.1.2 mesh: the 1.21.1 one comes from the legacy factory.
            "BunnyRenderer.java" to """
                package example;
                import net.minecraft.client.model.RabbitModel;
                import net.minecraft.client.model.geom.ModelLayers;
                import net.minecraft.client.renderer.entity.EntityRendererProvider;
                import net.minecraft.client.renderer.entity.MobRenderer;
                public class BunnyRenderer extends MobRenderer<Golem, RabbitModel<Golem>> {
                    public BunnyRenderer(EntityRendererProvider.Context context) { super(context, new RabbitModel<>(context.bakeLayer(ModelLayers.RABBIT)), 0.45F); }
                    public net.minecraft.resources.ResourceLocation getTextureLocation(Golem golem) { return null; }
                }
            """))
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.client.entity"
        val renderer = root.resolve("src/main/java/example/PigLikeRenderer.java").readText()
        assertTrue(renderer.contains("extends LegacyMobRenderer<Golem, LegacyPigModel<Golem>>"), renderer)
        assertTrue(renderer.contains("new LegacyPigModel<>(null)"), renderer)
        val layers = root.resolve("src/main/java/example/Layers.java").readText()
        assertTrue(layers.contains("LegacySlimeModel.createOuterBodyLayer()"), layers)
        val bunny = root.resolve("src/main/java/example/BunnyRenderer.java").readText()
        assertTrue(bunny.contains("new LegacyRabbitModel<>($pkg.LegacyRabbitModel.createBodyLayer().bakeRoot())"), bunny)
        // Each re-pointed vanilla layer is reported: a third-party replacement of its vanilla definition would not apply.
        val layerNotes = result.notes.filter { it.section == "Vanilla entity model layers" }
        assertEquals(1, layerNotes.size, layerNotes.toString())
        assertTrue(layerNotes.single().text.startsWith("src/main/java/example/BunnyRenderer.java:7: "), layerNotes.toString())
        assertTrue(layerNotes.single().text.contains("`ModelLayers.RABBIT` bakes its 1.21.1 vanilla definition `LegacyRabbitModel.createBodyLayer()`; " +
            "a third-party replacement of that vanilla layer definition"), layerNotes.toString())
        assertTrue(bunny.contains("extends LegacyMobRenderer<Golem, LegacyRabbitModel<Golem>>"), bunny)
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity")
        for (name in listOf("LegacyPigModel", "LegacyQuadrupedModel", "LegacySlimeModel", "LegacyRabbitModel")) assertTrue(generated.resolve("$name.java").exists(), name)
        // Only the vanilla models the project names are generated.
        for (name in listOf("LegacyCowModel", "LegacyCodModel")) assertFalse(generated.resolve("$name.java").exists(), name)
        assertTrue(generated.resolve("LegacyPigModel.java").readText().contains(".texOffs(16, 16).addBox(-2.0F, 0.0F, -9.0F, 4.0F, 3.0F, 1.0F, deformation)"))
    }

    @Test fun `a legacy vanilla model baked from a 26_1_2 layer without a 1_21_1 mesh fails closed`() {
        val (root, apiRoot) = fixture("vanilla-layer", mapOf("ShellRenderer.java" to """
            package example;
            import net.minecraft.client.model.RabbitModel;
            import net.minecraft.client.model.geom.ModelLayers;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.client.renderer.entity.MobRenderer;
            public class ShellRenderer extends MobRenderer<Golem, RabbitModel<Golem>> {
                public ShellRenderer(EntityRendererProvider.Context context) { super(context, new RabbitModel<>(context.bakeLayer(ModelLayers.TURTLE)), 0.45F); }
                public net.minecraft.resources.ResourceLocation getTextureLocation(Golem golem) { return null; }
            }
        """))
        val before = root.resolve("src/main/java/example/ShellRenderer.java").readText()
        val result = run(root, apiRoot)
        assertTrue(result.errors.any { it.contains("baked from the 26.1.2 vanilla layer ModelLayers.TURTLE has no 1.21.1 mesh") }, result.errors.joinToString())
        assertEquals(before, root.resolve("src/main/java/example/ShellRenderer.java").readText())
    }

    /** 1.21.1 stubs of the sheep, zombie, skeleton and armor classes and the provider context members they use. */
    private fun armorApi(apiRoot: Path) {
        put(apiRoot, "net/minecraft/client/model/geom/ModelLayers.java", "package net.minecraft.client.model.geom; public class ModelLayers { " +
            "public static final ModelLayerLocation RABBIT = null, TURTLE = null, SHEEP_FUR = null, ZOMBIE_INNER_ARMOR = null, PLAYER_OUTER_ARMOR = null; }")
        put(apiRoot, "net/minecraft/client/model/geom/EntityModelSet.java", "package net.minecraft.client.model.geom; public class EntityModelSet {}")
        put(apiRoot, "net/minecraft/client/resources/model/ModelManager.java", "package net.minecraft.client.resources.model; public class ModelManager {}")
        put(apiRoot, "net/minecraft/client/Minecraft.java", "package net.minecraft.client; public class Minecraft { " +
            "public static Minecraft getInstance() { return null; } public net.minecraft.client.resources.model.ModelManager getModelManager() { return null; } }")
        put(apiRoot, "net/minecraft/client/renderer/entity/EntityRendererProvider.java", """
            package net.minecraft.client.renderer.entity;
            public interface EntityRendererProvider<T extends net.minecraft.world.entity.Entity> {
                class Context {
                    public net.minecraft.client.model.geom.ModelPart bakeLayer(net.minecraft.client.model.geom.ModelLayerLocation layer) { return null; }
                    public net.minecraft.client.model.geom.EntityModelSet getModelSet() { return null; }
                    public net.minecraft.client.resources.model.ModelManager getModelManager() { return null; }
                }
            }
        """)
        put(apiRoot, "net/minecraft/world/entity/animal/Sheep.java", "package net.minecraft.world.entity.animal; public class Sheep extends net.minecraft.world.entity.Mob {}")
        put(apiRoot, "net/minecraft/client/model/SheepModel.java", """
            package net.minecraft.client.model;
            public class SheepModel<T extends net.minecraft.world.entity.animal.Sheep> extends EntityModel<T> {
                public SheepModel(net.minecraft.client.model.geom.ModelPart root) {}
                public void setupAnim(T entity, float a, float b, float c, float d, float e) {}
                public void renderToBuffer(com.mojang.blaze3d.vertex.PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer buffer, int light, int overlay, int color) {}
            }
        """)
        put(apiRoot, "net/minecraft/client/model/ZombieModel.java", """
            package net.minecraft.client.model;
            public class ZombieModel<T extends net.minecraft.world.entity.Mob> extends HumanoidModel<T> {
                public ZombieModel(net.minecraft.client.model.geom.ModelPart root) {}
            }
        """)
        put(apiRoot, "net/minecraft/client/renderer/entity/SheepRenderer.java", """
            package net.minecraft.client.renderer.entity;
            public class SheepRenderer extends MobRenderer<net.minecraft.world.entity.animal.Sheep, net.minecraft.client.model.SheepModel<net.minecraft.world.entity.animal.Sheep>> {
                public SheepRenderer(EntityRendererProvider.Context context) { super(context, null, 0.7F); }
                public net.minecraft.resources.ResourceLocation getTextureLocation(net.minecraft.world.entity.animal.Sheep sheep) { return null; }
            }
        """)
        put(apiRoot, "net/minecraft/client/model/QuadrupedModel.java", """
            package net.minecraft.client.model;
            public class QuadrupedModel<T extends net.minecraft.world.entity.Entity> extends EntityModel<T> {
                protected final net.minecraft.client.model.geom.ModelPart head = null;
                public void setupAnim(T entity, float a, float b, float c, float d, float e) {}
                public void renderToBuffer(com.mojang.blaze3d.vertex.PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer buffer, int light, int overlay, int color) {}
            }
        """)
        put(apiRoot, "net/minecraft/client/renderer/entity/BoatRenderer.java", """
            package net.minecraft.client.renderer.entity;
            public class BoatRenderer extends EntityRenderer<net.minecraft.world.entity.Entity> {
                public BoatRenderer(EntityRendererProvider.Context context, boolean chest) { super(context); }
                public net.minecraft.resources.ResourceLocation getTextureLocation(net.minecraft.world.entity.Entity boat) { return null; }
            }
        """)
        put(apiRoot, "net/minecraft/client/renderer/entity/SpiderRenderer.java", """
            package net.minecraft.client.renderer.entity;
            public class SpiderRenderer<T extends net.minecraft.world.entity.Mob> extends MobRenderer<T, net.minecraft.client.model.PigModel<T>> {
                public SpiderRenderer(EntityRendererProvider.Context context) { super(context, null, 0.8F); }
                public net.minecraft.resources.ResourceLocation getTextureLocation(T spider) { return null; }
            }
        """)
        put(apiRoot, "net/minecraft/client/renderer/entity/layers/SheepFurLayer.java", """
            package net.minecraft.client.renderer.entity.layers;
            import net.minecraft.world.entity.animal.Sheep;
            public class SheepFurLayer extends RenderLayer<Sheep, net.minecraft.client.model.SheepModel<Sheep>> {
                public SheepFurLayer(net.minecraft.client.renderer.entity.RenderLayerParent<Sheep, net.minecraft.client.model.SheepModel<Sheep>> parent,
                    net.minecraft.client.model.geom.EntityModelSet models) { super(parent); }
            }
        """)
        put(apiRoot, "net/minecraft/client/renderer/entity/layers/HumanoidArmorLayer.java", """
            package net.minecraft.client.renderer.entity.layers;
            public class HumanoidArmorLayer<T extends net.minecraft.world.entity.LivingEntity, M extends net.minecraft.client.model.HumanoidModel<T>,
                A extends net.minecraft.client.model.HumanoidModel<T>> extends RenderLayer<T, M> {
                public HumanoidArmorLayer(net.minecraft.client.renderer.entity.RenderLayerParent<T, M> parent, A inner, A outer,
                    net.minecraft.client.resources.model.ModelManager manager) { super(parent); }
            }
        """)
    }

    @Test fun `sheep zombie and armor vanilla classes move onto their 1_21_1 legacy transports`() {
        val (root, apiRoot) = fixture("armor", mapOf(
            "FlockModel.java" to """
                package example;
                public class FlockModel<T extends net.minecraft.world.entity.animal.Sheep> extends net.minecraft.client.model.SheepModel<T> {
                    public FlockModel(net.minecraft.client.model.geom.ModelPart root) { super(root); }
                }
            """,
            "RiserModel.java" to """
                package example;
                public class RiserModel extends net.minecraft.client.model.ZombieModel<Golem> {
                    public RiserModel(net.minecraft.client.model.geom.ModelPart root) { super(root); }
                }
            """,
            "GuardRenderer.java" to """
                package example;
                import net.minecraft.client.model.HumanoidModel;
                import net.minecraft.client.model.geom.ModelLayers;
                import net.minecraft.client.renderer.entity.EntityRendererProvider;
                import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
                import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
                public class GuardRenderer extends HumanoidMobRenderer<Golem, RiserModel> {
                    public GuardRenderer(EntityRendererProvider.Context context) {
                        super(context, new RiserModel(null), 0.5F);
                        this.addLayer(new HumanoidArmorLayer<>(this, new HumanoidModel<>(context.bakeLayer(ModelLayers.ZOMBIE_INNER_ARMOR)),
                            new HumanoidModel<>(context.bakeLayer(ModelLayers.PLAYER_OUTER_ARMOR)), context.getModelManager()));
                    }
                    public net.minecraft.resources.ResourceLocation getTextureLocation(Golem golem) { return null; }
                }
            """,
            "WebRenderer.java" to """
                package example;
                public class WebRenderer extends net.minecraft.client.renderer.entity.SpiderRenderer<Golem> {
                    public WebRenderer(net.minecraft.client.renderer.entity.EntityRendererProvider.Context context) { super(context); }
                }
            """,
            "HeadAccessor.java" to """
                package example;
                @org.spongepowered.asm.mixin.Mixin(net.minecraft.client.model.QuadrupedModel.class)
                public interface HeadAccessor { @Accessor("head") net.minecraft.client.model.geom.ModelPart example${'$'}getHead(); }
            """,
            "HeadPeek.java" to """
                package example;
                public class HeadPeek { static Object head(FlockModel<?> model) { return ((HeadAccessor) model).example${'$'}getHead(); } }
            """,
            "RamRenderer.java" to """
                package example;
                import net.minecraft.client.renderer.entity.EntityRendererProvider;
                import net.minecraft.client.renderer.entity.SheepRenderer;
                import net.minecraft.client.renderer.entity.layers.SheepFurLayer;
                public class RamRenderer extends SheepRenderer {
                    public RamRenderer(EntityRendererProvider.Context context) { super(context); this.addLayer(new SheepFurLayer(this, context.getModelSet())); }
                }
            """))
        armorApi(apiRoot)
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.client.entity"
        val flock = root.resolve("src/main/java/example/FlockModel.java").readText()
        assertTrue(flock.contains("LegacySheepModel<T> {"), flock)
        val riser = root.resolve("src/main/java/example/RiserModel.java").readText()
        assertTrue(riser.contains("LegacyZombieModel<Golem> {"), riser)
        val guard = root.resolve("src/main/java/example/GuardRenderer.java").readText()
        assertTrue(guard.contains("new LegacyHumanoidArmorLayer<>(this, new LegacyHumanoidModel<>(net.minecraft.client.model.geom.builders.LayerDefinition.create(" +
            "$pkg.LegacyHumanoidArmorModel.createBodyLayer(new net.minecraft.client.model.geom.builders.CubeDeformation(0.5F)), 64, 32).bakeRoot())"), guard)
        assertTrue(guard.contains("CubeDeformation(1.0F)), 64, 32).bakeRoot()), context));"), guard)
        val ram = root.resolve("src/main/java/example/RamRenderer.java").readText()
        assertTrue(ram.contains("extends LegacySheepRenderer") && ram.contains("new LegacySheepFurLayer(this, context.getModelSet())"), ram)
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity")
        for (name in listOf("LegacySheepModel", "LegacySheepFurModel", "LegacySheepRenderer", "LegacySheepFurLayer", "LegacyZombieModel",
                "LegacyAbstractZombieModel", "LegacyHumanoidModel", "LegacyHumanoidArmorModel", "LegacyHumanoidArmorLayer", "LegacyAnimationUtils")) {
            assertTrue(generated.resolve("$name.java").exists(), name)
        }
        assertFalse(generated.resolve("LegacySkeletonModel.java").exists())
        // Without the armour family's young-wearer helper the adapter unwraps nothing; both draw forms are generated.
        val adapter = generated.resolve("LegacyArmorModelAdapter.java").readText()
        assertTrue(!adapter.contains("@YOUNG_ORIGINAL@") && !adapter.contains("LegacyBabyArmor.Young young") &&
            adapter.contains("public static LegacyArmorModelAdapter drawing(") && adapter.contains("this.legacy.renderToBuffer(poseStack, buffer, lightCoords, overlayCoords, color);"), adapter)
        // The legacy armor layer makes the drawn entity the wearer its armour hooks read; the wearer contract is the mod's own.
        assertTrue(generated.resolve("LegacyHumanoidArmorLayer.java").readText().contains("LegacyArmorWearer.call(entity, () -> {"))
        val wearer = generated.resolve("LegacyArmorWearer.java").readText()
        assertTrue(wearer.contains("@EventBusSubscriber(modid = \"example\", value = Dist.CLIENT)") &&
            wearer.contains("Identifier.fromNamespaceAndPath(\"example\", \"modporter_armor_wearer\")") && !wearer.contains("@MODID@"), wearer)
        val web = root.resolve("src/main/java/example/WebRenderer.java").readText()
        assertTrue(web.contains("LegacySpiderRenderer<Golem> {"), web)
        for (name in listOf("LegacySpiderModel", "LegacySpiderEyesLayer")) assertTrue(generated.resolve("$name.java").exists(), name)
        // A mixin accessor of a 1.21.1 member the legacy class copies is implemented on the legacy class.
        val quadruped = generated.resolve("LegacyQuadrupedModel.java").readText()
        assertTrue(quadruped.contains("extends LegacyAgeableListModel<T> implements example.HeadAccessor {"), quadruped)
        assertTrue(quadruped.contains("@Override public ModelPart example${'$'}getHead() { return this.head; }"), quadruped)
        // Each vanilla layer definition baked in place of the 26.1.2 one is reported per site.
        val notes = result.notes.filter { it.section == "Vanilla entity model layers" }.map { it.text }
        assertTrue(notes.any { it.startsWith("src/main/java/example/GuardRenderer.java:10: `ModelLayers.ZOMBIE_INNER_ARMOR`") }, notes.toString())
        assertTrue(notes.any { it.startsWith("src/main/java/example/RamRenderer.java:") && it.contains("`ModelLayers.SHEEP`, `ModelLayers.SHEEP_FUR`") }, notes.toString())
    }

    @Test fun `the armour wearer contract is generated when the armour family asks for it`() {
        val root = temp.resolve("wearer").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val rendering = com.modporter.rules.neoforge1211to2612.Neo2612EntityRendering(root, emptyList(), ReflectionTypeSolver())
        assertTrue(rendering.generated().keys.none { it.fileName.toString() == "LegacyArmorWearer.java" })
        assertEquals("com.modporter.generated.example.v2612.client.entity.LegacyArmorWearer", rendering.armorWearer())
        val generated = rendering.generated().entries.single { it.key.fileName.toString() == "LegacyArmorWearer.java" }
        assertEquals(root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity/LegacyArmorWearer.java"), generated.key)
        // Pre opens a wearer frame before every other listener (also when cancelled), Post closes it after them.
        assertTrue(generated.value.contains("@SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)") &&
            generated.value.contains("@SubscribeEvent(priority = EventPriority.LOWEST)") && generated.value.contains("state.setRenderData(WEARER, entity)"), generated.value)
    }

    @Test fun `the armour adapter unwraps the armour family's young-wearer original`() {
        val root = temp.resolve("young").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/main/java/example/Boy.java", "package example; public class Boy extends net.minecraft.client.model.HumanoidModel<net.minecraft.world.entity.Mob> {}")
        val solver = CombinedTypeSolver(ReflectionTypeSolver())
        val units = listOf(com.github.javaparser.StaticJavaParser.parse(root.resolve("src/main/java/example/Boy.java")))
        val rendering = com.modporter.rules.neoforge1211to2612.Neo2612EntityRendering(root, units, solver)
        rendering.armour(emptySet(), emptyMap(), "com.modporter.generated.example.v2612.items.LegacyBabyArmor")
        val adapter = rendering.generated().entries.single { it.key.fileName.toString() == "LegacyArmorModelAdapter.java" }.value
        assertTrue(adapter.contains("if (original instanceof com.modporter.generated.example.v2612.items.LegacyBabyArmor.Young young) {\n" +
            "            return young.adult();\n        }") && !adapter.contains("@YOUNG_ORIGINAL@"), adapter)
    }

    @Test fun `armor layers vanilla renderer bases and mixin instances without a legacy transport fail closed`() {
        val (root, apiRoot) = fixture("armor-gates", mapOf(
            "KnightRenderer.java" to """
                package example;
                import net.minecraft.client.model.HumanoidModel;
                import net.minecraft.client.renderer.entity.EntityRendererProvider;
                import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
                import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
                public class KnightRenderer extends HumanoidMobRenderer<Golem, HumanoidModel<Golem>> {
                    public KnightRenderer(EntityRendererProvider.Context context) {
                        super(context, new HumanoidModel<>(null), 0.5F);
                        this.addLayer(new HumanoidArmorLayer<>(this, new HumanoidModel<>(null), new HumanoidModel<>(null), context.getModelManager()));
                    }
                    public net.minecraft.resources.ResourceLocation getTextureLocation(Golem golem) { return null; }
                }
            """,
            "SquireRenderer.java" to """
                package example;
                import net.minecraft.client.model.HumanoidModel;
                import net.minecraft.client.renderer.entity.EntityRendererProvider;
                import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
                import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
                public class SquireRenderer extends HumanoidMobRenderer<Golem, HumanoidModel<Golem>> {
                    public SquireRenderer(EntityRendererProvider.Context context) {
                        super(context, new HumanoidModel<>(null), 0.5F);
                        this.addLayer(new HumanoidArmorLayer<>(this, new HumanoidModel<>(null), new HumanoidModel<>(null),
                            net.minecraft.client.Minecraft.getInstance().getModelManager()));
                    }
                    public net.minecraft.resources.ResourceLocation getTextureLocation(Golem golem) { return null; }
                }
            """,
            "CaveRenderer.java" to """
                package example;
                public class CaveRenderer extends net.minecraft.client.renderer.entity.BoatRenderer {
                    public CaveRenderer(net.minecraft.client.renderer.entity.EntityRendererProvider.Context context) { super(context, false); }
                }
            """,
            "ArmorHooks.java" to """
                package example;
                public interface ArmorHooks { void piece(net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer<?, ?, ?> layer); }
            """,
            "LayerAccessor.java" to """
                package example;
                @org.spongepowered.asm.mixin.Mixin(net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer.class)
                public interface LayerAccessor { @Accessor("innerModel") Object example${'$'}inner(); }
            """,
            "Peek.java" to """
                package example;
                public class Peek { static Object peek(Object layer) { return (LayerAccessor) layer; } }
            """,
            "ArmorLayerMixin.java" to """
                package example;
                import org.spongepowered.asm.mixin.Mixin;
                import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
                @Mixin(HumanoidArmorLayer.class)
                public class ArmorLayerMixin {
                    void hand(ArmorHooks hooks) { hooks.piece((HumanoidArmorLayer<?, ?, ?>) (Object) this); }
                }
            """))
        armorApi(apiRoot)
        val errors = run(root, apiRoot).errors
        assertFalse(errors.any { it.contains("KnightRenderer.java") }, errors.joinToString())
        assertTrue(errors.any { it.contains("SquireRenderer.java") && it.contains("effect-free EntityRendererProvider.Context#getModelManager()") }, errors.joinToString())
        assertTrue(errors.any { it.contains("BoatRenderer subclass CaveRenderer keeps the 1.21.1 variant model lookup") }, errors.joinToString())
        assertTrue(errors.any { it.contains("ArmorHooks.java") && it.contains("receives the 26.1.2 vanilla instances that mixin ArmorLayerMixin") }, errors.joinToString())
        assertTrue(errors.any { it.contains("Peek.java") && it.contains("Mixin interface LayerAccessor applies to the 26.1.2 vanilla HumanoidArmorLayer") && it.contains("returns Object") }, errors.joinToString())
        // Without the failing units the armor layer takes the provider context (no project armour material is worn).
        val again = temp.resolve("armor-gates-assets")
        root.toFile().copyRecursively(again.toFile())
        listOf("SquireRenderer.java", "CaveRenderer.java", "ArmorHooks.java", "ArmorLayerMixin.java", "LayerAccessor.java", "Peek.java").forEach { again.resolve("src/main/java/example/$it").toFile().delete() }
        val passed = run(again, apiRoot)
        assertTrue(passed.errors.isEmpty(), passed.errors.joinToString())
        assertTrue(again.resolve("src/main/java/example/KnightRenderer.java").readText().contains("new LegacyHumanoidModel<>(null), context));"))
    }

    @Test fun `vanilla layers a humanoid renderer adds again or removes and the slime outer layer keep their 1_21_1 effect`() {
        val (root, apiRoot) = fixture("humanoid-layers", mapOf(
            "KnightRenderer.java" to """
                package example;
                import net.minecraft.client.model.HumanoidModel;
                import net.minecraft.client.renderer.entity.EntityRendererProvider;
                import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
                import net.minecraft.client.renderer.entity.layers.CustomHeadLayer;
                import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
                public class KnightRenderer extends HumanoidMobRenderer<Golem, HumanoidModel<Golem>> {
                    public KnightRenderer(EntityRendererProvider.Context context) {
                        super(context, new HumanoidModel<>(null), 0.5F);
                        this.addLayer(new ItemInHandLayer<>(this, context.getItemInHandRenderer()));
                        this.addLayer(new CustomHeadLayer<>(this, context.getModelSet(), context.getItemInHandRenderer()));
                    }
                    public net.minecraft.resources.ResourceLocation getTextureLocation(Golem golem) { return null; }
                }
            """,
            "SquireRenderer.java" to """
                package example;
                import net.minecraft.client.renderer.entity.EntityRendererProvider;
                import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
                public class SquireRenderer extends KnightRenderer {
                    public SquireRenderer(EntityRendererProvider.Context context) { super(context); this.layers.removeIf(r -> r instanceof ItemInHandLayer); }
                }
            """,
            "BlobRenderer.java" to """
                package example;
                import net.minecraft.client.model.SlimeModel;
                import net.minecraft.client.renderer.entity.EntityRendererProvider;
                import net.minecraft.client.renderer.entity.MobRenderer;
                import net.minecraft.client.renderer.entity.layers.SlimeOuterLayer;
                public class BlobRenderer extends MobRenderer<Golem, SlimeModel<Golem>> {
                    public BlobRenderer(EntityRendererProvider.Context context) { super(context, null, 0.25F); this.addLayer(new SlimeOuterLayer<>(this, context.getModelSet())); }
                    public net.minecraft.resources.ResourceLocation getTextureLocation(Golem golem) { return null; }
                }
            """,
            "HeadRenderer.java" to """
                package example;
                import net.minecraft.client.renderer.entity.EntityRendererProvider;
                import net.minecraft.client.renderer.entity.MobRenderer;
                import net.minecraft.client.renderer.entity.layers.CustomHeadLayer;
                public class HeadRenderer extends MobRenderer<Golem, net.minecraft.client.model.PigModel<Golem>> {
                    public HeadRenderer(EntityRendererProvider.Context context) {
                        super(context, null, 0.5F);
                        this.addLayer(new CustomHeadLayer<>(this, context.getModelSet(), context.getItemInHandRenderer()));
                    }
                    public net.minecraft.resources.ResourceLocation getTextureLocation(Golem golem) { return null; }
                }
            """))
        armorApi(apiRoot)
        put(apiRoot, "net/minecraft/client/renderer/entity/EntityRendererProvider.java", """
            package net.minecraft.client.renderer.entity;
            public interface EntityRendererProvider<T extends net.minecraft.world.entity.Entity> {
                class Context {
                    public net.minecraft.client.model.geom.EntityModelSet getModelSet() { return null; }
                    public Object getItemInHandRenderer() { return null; }
                }
            }
        """)
        put(apiRoot, "net/minecraft/client/renderer/entity/LivingEntityRenderer.java", """
            package net.minecraft.client.renderer.entity;
            public abstract class LivingEntityRenderer<T extends net.minecraft.world.entity.LivingEntity, M extends net.minecraft.client.model.EntityModel<T>>
                extends EntityRenderer<T> implements RenderLayerParent<T, M> {
                protected final java.util.List<net.minecraft.client.renderer.entity.layers.RenderLayer<T, M>> layers = null;
                public LivingEntityRenderer(EntityRendererProvider.Context context, M model, float shadow) { super(context); }
                public M getModel() { return null; }
                public final boolean addLayer(net.minecraft.client.renderer.entity.layers.RenderLayer<T, M> layer) { return true; }
            }
        """)
        put(apiRoot, "net/minecraft/client/renderer/entity/layers/CustomHeadLayer.java", """
            package net.minecraft.client.renderer.entity.layers;
            public class CustomHeadLayer<T extends net.minecraft.world.entity.LivingEntity, M extends net.minecraft.client.model.EntityModel<T>> extends RenderLayer<T, M> {
                public CustomHeadLayer(net.minecraft.client.renderer.entity.RenderLayerParent<T, M> parent, net.minecraft.client.model.geom.EntityModelSet models, Object renderer) { super(parent); }
            }
        """)
        put(apiRoot, "net/minecraft/client/renderer/entity/layers/SlimeOuterLayer.java", """
            package net.minecraft.client.renderer.entity.layers;
            public class SlimeOuterLayer<T extends net.minecraft.world.entity.LivingEntity> extends RenderLayer<T, net.minecraft.client.model.SlimeModel<T>> {
                public SlimeOuterLayer(net.minecraft.client.renderer.entity.RenderLayerParent<T, net.minecraft.client.model.SlimeModel<T>> parent,
                    net.minecraft.client.model.geom.EntityModelSet models) { super(parent); }
            }
        """)
        val errors = run(root, apiRoot).errors
        // A custom head layer on a renderer whose model slot is no 26.1.2 headed model stays fail-closed.
        assertTrue(errors.size == 1 && errors.single().contains("HeadRenderer.java") && errors.single().contains("vanilla layer CustomHeadLayer"), errors.joinToString())
        root.resolve("src/main/java/example/HeadRenderer.java").toFile().delete()
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val knight = root.resolve("src/main/java/example/KnightRenderer.java").readText()
        assertTrue(knight.contains("this.addLayer(new net.minecraft.client.renderer.entity.layers.ItemInHandLayer<>(this));"), knight)
        assertTrue(knight.contains("this.addLayer(new net.minecraft.client.renderer.entity.layers.CustomHeadLayer<>(this, context.getModelSet(), context.getPlayerSkinRenderCache()));"), knight)
        val squire = root.resolve("src/main/java/example/SquireRenderer.java").readText()
        assertTrue(squire.contains("this.removeLayers(r -> r instanceof ItemInHandLayer);"), squire)
        val blob = root.resolve("src/main/java/example/BlobRenderer.java").readText()
        assertTrue(blob.contains("new LegacySlimeOuterLayer<>(this, context.getModelSet())") && blob.contains("LegacyMobRenderer<Golem, LegacySlimeModel<Golem>>"), blob)
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity/LegacySlimeOuterLayer.java").exists())
        assertTrue(result.notes.any { it.text.startsWith("src/main/java/example/BlobRenderer.java:") && it.text.contains("`ModelLayers.SLIME_OUTER`") }, result.notes.toString())
    }

    @Test fun `a static method reference binds only a type-scoped target`() {
        val (root, apiRoot) = fixture("reference", mapOf("Keys.java" to """
            package example;
            public class Keys {
                java.util.function.BooleanSupplier shift = net.minecraft.client.gui.screens.Screen::hasShiftDown;
            }
        """))
        put(apiRoot, "net/minecraft/client/gui/screens/Screen.java", "package net.minecraft.client.gui.screens; public class Screen { public static boolean hasShiftDown() { return false; } }")
        // Screen.hasShiftDown moves to an instance call on Minecraft.getInstance(): a reference would capture that receiver once.
        assertTrue(run(root, apiRoot).errors.any { it.contains("Static API method reference has no single argument-preserving target") })
    }

    @Test fun `an inherited unqualified static call moves to the bound target scope`() {
        val (root, apiRoot) = fixture("inherited-static", mapOf("Keys.java" to """
            package example;
            import net.minecraft.client.gui.screens.Screen;
            public class Keys extends Screen {
                boolean shift() { return hasShiftDown(); }
            }
            class Unrelated {
                static boolean hasShiftDown() { return false; }
                boolean shift() { return hasShiftDown(); }
            }
        """))
        put(apiRoot, "net/minecraft/client/gui/screens/Screen.java", "package net.minecraft.client.gui.screens; public class Screen { public static boolean hasShiftDown() { return false; } }")
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = root.resolve("src/main/java/example/Keys.java").readText()
        assertContains(text, "return net.minecraft.client.Minecraft.getInstance().hasShiftDown();")
        assertContains(text.substringAfter("class Unrelated"), "return hasShiftDown();")
    }

    @Test fun `camera orientation outside a legacy render method fails closed`() {
        val helper = """
            package example;
            public class Facing {
                static org.joml.Quaternionf facing(net.minecraft.client.renderer.entity.EntityRenderDispatcher dispatcher) { return dispatcher.cameraOrientation(); }
            }
        """
        val (root, apiRoot) = fixture("facing", mapOf("Facing.java" to helper))
        assertTrue(run(root, apiRoot).errors.any { it.contains("only bound inside an instance method of a legacy entity renderer or layer") })
    }

    private val boatApi = mapOf(
        "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
        "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block {}",
        "net/minecraft/world/level/block/Blocks.java" to "package net.minecraft.world.level.block; public class Blocks { public static final Block GOLD_BLOCK = null; }",
        "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item { public static class Properties {} }",
        "net/minecraft/world/entity/EntityType.java" to "package net.minecraft.world.entity; public class EntityType<T extends Entity> {}",
        "net/minecraft/world/entity/vehicle/Boat.java" to """
            package net.minecraft.world.entity.vehicle;
            public class Boat extends net.minecraft.world.entity.Entity {
                public Boat(net.minecraft.world.entity.EntityType<? extends Boat> type, net.minecraft.world.level.Level level) {}
                public net.minecraft.world.item.Item getDropItem() { return null; }
                public Type getVariant() { return null; }
                public void setVariant(Type type) {}
                public enum Type { OAK; public static Type byName(String name) { return OAK; } }
                public enum Status { ON_LAND }
            }
        """,
        "net/minecraft/world/entity/vehicle/ChestBoat.java" to """
            package net.minecraft.world.entity.vehicle;
            public class ChestBoat extends Boat {
                public ChestBoat(net.minecraft.world.entity.EntityType<? extends Boat> type, net.minecraft.world.level.Level level) { super(type, level); }
            }
        """,
        "net/minecraft/world/item/BoatItem.java" to """
            package net.minecraft.world.item;
            public class BoatItem extends Item {
                public BoatItem(boolean chest, net.minecraft.world.entity.vehicle.Boat.Type type, Item.Properties properties) {}
            }
        """)

    private fun boatFixture(name: String, files: Map<String, String>): Pair<Path, Path> {
        val (root, apiRoot) = fixture(name, files)
        boatApi.forEach { (path, code) -> put(apiRoot, path, code) }
        return root to apiRoot
    }

    private val typeExtension = """
        package example;
        import net.minecraft.world.entity.vehicle.Boat;
        import net.minecraft.world.level.block.Block;
        import net.minecraft.world.level.block.Blocks;
        import org.spongepowered.asm.mixin.Mixin;
        import org.spongepowered.asm.mixin.Shadow;
        import org.spongepowered.asm.mixin.gen.Invoker;
        import java.util.ArrayList;
        import java.util.Arrays;
        import java.util.List;
        @Mixin(value = Boat.Type.class)
        public class BoatTypeMixin {
            @Shadow private static Boat.Type[] ${'$'}VALUES;
            @Invoker("<init>")
            public static Boat.Type invokeInit(String enumName, int internalId, Block wood, String name) { throw new AssertionError(); }
            private static final Boat.Type GOLDEN = addType("GOLDEN", Blocks.GOLD_BLOCK, "golden");
            private static Boat.Type addType(String enumName, Block wood, String name) {
                List<Boat.Type> variants = new ArrayList<>(Arrays.asList(BoatTypeMixin.${'$'}VALUES));
                Boat.Type type = BoatTypeMixin.invokeInit(enumName, variants.get(variants.size() - 1).ordinal() + 1, wood, name);
                variants.add(type);
                BoatTypeMixin.${'$'}VALUES = variants.toArray(new Boat.Type[0]);
                return type;
            }
        }
    """

    @Test fun `project boats variants items and a Boat_Type extension move onto the legacy boats`() {
        val (root, apiRoot) = boatFixture("boats", mapOf(
            "Canoe.java" to """
                package example;
                import net.minecraft.world.entity.EntityType;
                import net.minecraft.world.entity.vehicle.Boat;
                import net.minecraft.world.item.Item;
                import net.minecraft.world.level.Level;
                public class Canoe extends Boat {
                    public Canoe(EntityType<? extends Boat> type, Level level) { super(type, level); }
                    @Override public Item getDropItem() { return null; }
                    Item drop() { return this.getDropItem(); }
                    boolean oak() { return this.getVariant() == Boat.Type.OAK; }
                }
            """,
            "Items.java" to """
                package example;
                import net.minecraft.world.entity.vehicle.Boat;
                import net.minecraft.world.item.BoatItem;
                import net.minecraft.world.item.Item;
                public class Items {
                    static Item golden() { return new BoatItem(true, Boat.Type.byName("golden"), new Item.Properties()); }
                    static boolean golden(Boat boat) { return boat.getVariant() == Boat.Type.byName("golden"); }
                    static Boat.Status landed() { return Boat.Status.ON_LAND; }
                }
            """,
            "BoatTypeMixin.java" to typeExtension,
            "BoatMixin.java" to """
                package example;
                import net.minecraft.world.entity.vehicle.Boat;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.Shadow;
                import org.spongepowered.asm.mixin.injection.At;
                import org.spongepowered.asm.mixin.injection.Inject;
                import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                import net.minecraft.world.item.Item;
                @Mixin(value = Boat.class)
                public abstract class BoatMixin {
                    private static final Boat.Type GOLDEN = Boat.Type.byName("golden");
                    @Shadow public abstract Boat.Type getVariant();
                    @Inject(method = "tick()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/vehicle/Boat;floatBoat()V"))
                    private void sink(Object info) {
                        Boat self = (Boat) (Object) this;
                        if (this.getVariant() != GOLDEN || self.getVariant() != GOLDEN) return;
                    }
                    @Inject(at = {@At(value = "RETURN")}, method = {"getDropItem"}, cancellable = true)
                    public void getDropItem(CallbackInfoReturnable<Item> cir) {
                        if (this.getVariant() == GOLDEN) {
                            cir.setReturnValue(Drops.GOLDEN);
                        }
                    }
                }
            """,
            "Drops.java" to "package example; public class Drops { public static final net.minecraft.world.item.Item GOLDEN = null; }",
            "ChestBoatMixin.java" to """
                package example;
                import net.minecraft.world.entity.EntityType;
                import net.minecraft.world.entity.vehicle.Boat;
                import net.minecraft.world.entity.vehicle.ChestBoat;
                import net.minecraft.world.level.Level;
                import org.spongepowered.asm.mixin.Mixin;
                @Mixin(ChestBoat.class)
                public abstract class ChestBoatMixin extends Boat {
                    public ChestBoatMixin(EntityType<? extends Boat> type, Level level) { super(type, level); }
                }
            """))
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val entity = "com.modporter.generated.example.v2612.entity"
        val canoe = root.resolve("src/main/java/example/Canoe.java").readText()
        assertTrue(canoe.contains("public class Canoe extends $entity.LegacyBoat"), canoe)
        assertTrue(canoe.contains("EntityType<? extends AbstractBoat> type"), canoe)
        assertTrue(canoe.contains("public Item legacyDropItem()") && canoe.contains("return this.legacyDropItem();"), canoe)
        assertTrue(canoe.contains("this.getVariant() == $entity.LegacyBoat.Type.OAK"), canoe)
        val items = root.resolve("src/main/java/example/Items.java").readText()
        assertTrue(items.contains("new BoatItem($entity.LegacyBoatTypes.of($entity.LegacyBoat.Type.byName(\"golden\"), true), new Item.Properties())"), items)
        assertTrue(items.contains("$entity.LegacyBoat.variantOf(boat) == $entity.LegacyBoat.Type.byName(\"golden\")"), items)
        assertTrue(items.contains("AbstractBoat.Status.ON_LAND"), items)
        // The extension's variants are generated; the mixin keeps its configuration entry and adds nothing.
        val extension = root.resolve("src/main/java/example/BoatTypeMixin.java").readText()
        assertFalse(extension.contains("addType"), extension)
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612/entity")
        assertTrue(generated.resolve("LegacyBoat.java").readText().contains("GOLDEN(net.minecraft.world.level.block.Blocks.GOLD_BLOCK, \"golden\");"))
        assertTrue(generated.resolve("LegacyBoatTypes.java").readText().contains("List.of(LegacyBoat.Type.GOLDEN)"))
        assertTrue(generated.resolve("LegacyChestBoat.java").exists())
        val fix = root.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyBoatSplitFix.java").readText()
        assertTrue(fix.contains("case \"golden\" -> result.setReturnValue(\"example:golden_boat\");"), fix)
        assertTrue(fix.contains("case \"golden\" -> result.setReturnValue(\"example:golden_chest_boat\");"), fix)
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity/LegacyBoatRenderer.java").exists())
        val tag = root.resolve("src/main/resources/data/minecraft/tags/entity_type/boat.json").readText()
        assertTrue(tag.contains("\"replace\": false") && tag.contains("\"example:golden_boat\""), tag)
        assertTrue(result.notes.any { it.section == "Legacy boats" && it.text.contains("`Canoe` extends the generated `LegacyBoat`") }, result.notes.toString())
        val mixin = root.resolve("src/main/java/example/BoatMixin.java").readText()
        assertTrue(mixin.contains("@Mixin(value = AbstractBoat.class)"), mixin)
        assertTrue(mixin.contains("private static final $entity.LegacyBoat.Type GOLDEN = $entity.LegacyBoat.Type.byName(\"golden\");"), mixin)
        assertFalse(mixin.contains("@Shadow"), mixin)
        assertTrue(mixin.contains("target = \"Lnet/minecraft/world/entity/vehicle/boat/AbstractBoat;floatBoat()V\""), mixin)
        assertTrue(mixin.contains("if ($entity.LegacyBoat.variantOf((net.minecraft.world.entity.vehicle.boat.AbstractBoat) (Object) this) != GOLDEN || " +
            "$entity.LegacyBoat.variantOf(self) != GOLDEN) return;"), mixin)
        // The extended variant's drop item handler moves to the legacy copy of Boat#getDropItem.
        assertFalse(mixin.contains("getDropItem"), mixin)
        val drops = root.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyBoatDropItems.java").readText()
        assertTrue(drops.contains("@Mixin(LegacyBoat.class)") && drops.contains("@Inject(method = \"legacyDropItem\", at = @At(\"RETURN\"), cancellable = true)"), drops)
        assertTrue(drops.contains("if (variant == LegacyBoat.Type.GOLDEN) {\n            cir.setReturnValue(example.Drops.GOLDEN);"), drops)
        val chest = root.resolve("src/main/java/example/ChestBoatMixin.java").readText()
        assertTrue(chest.contains("public abstract class ChestBoatMixin extends AbstractBoat"), chest)
        assertTrue(chest.contains("super(type, level, () -> {"), chest)
    }

    @Test fun `boat mixins touching what 26_1_2 AbstractBoat does not keep fail closed`() {
        fun failure(name: String, code: String): String {
            val (root, apiRoot) = boatFixture(name, mapOf("BoatMixin.java" to code))
            return run(root, apiRoot).errors.joinToString()
        }
        val accessor = failure("lerp", """
            package example;
            import net.minecraft.world.entity.vehicle.Boat;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            @Mixin(Boat.class)
            public interface BoatMixin { @Accessor("lastYd") void setLastYd(double value); @Accessor("lerpSteps") int getLerpSteps(); }
        """)
        assertTrue(accessor.contains("@Accessor(\"lerpSteps\") of 1.21.1 Boat is not a 26.1.2 AbstractBoat field"), accessor)
        val drop = failure("drop", """
            package example;
            import net.minecraft.world.entity.vehicle.Boat;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.Inject;
            @Mixin(Boat.class)
            public abstract class BoatMixin { @Inject(method = "getDropItem", at = @At("RETURN")) void drop(Object info) {} }
        """)
        assertTrue(drop.contains("@Inject into 1.21.1 Boat#getDropItem has no exact 26.1.2 target"), drop)
    }

    private val saddleApi = mapOf(
        "net/minecraft/world/entity/Saddleable.java" to """
            package net.minecraft.world.entity;
            public interface Saddleable {
                boolean isSaddleable();
                void equipSaddle(net.minecraft.world.item.ItemStack stack, net.minecraft.sounds.SoundSource source);
                default Object getSaddleSoundEvent() { return null; }
                boolean isSaddled();
            }
        """,
        "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
        "net/minecraft/sounds/SoundSource.java" to "package net.minecraft.sounds; public enum SoundSource { NEUTRAL }",
        "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.LivingEntity {}",
        "net/minecraft/resources/ResourceLocation.java" to """
            package net.minecraft.resources;
            public class ResourceLocation {
                public static ResourceLocation fromNamespaceAndPath(String a, String b) { return null; }
                public static ResourceLocation parse(String id) { return null; }
            }
        """,
        "net/minecraft/client/model/geom/builders/CubeDeformation.java" to
            "package net.minecraft.client.model.geom.builders; public class CubeDeformation { public CubeDeformation(float grow) {} }",
        "net/minecraft/client/model/geom/builders/LayerDefinition.java" to "package net.minecraft.client.model.geom.builders; public class LayerDefinition {}",
        "net/minecraft/client/model/PigModel.java" to """
            package net.minecraft.client.model;
            public class PigModel<T extends net.minecraft.world.entity.Entity> extends EntityModel<T> {
                public PigModel(net.minecraft.client.model.geom.ModelPart root) {}
                public static net.minecraft.client.model.geom.builders.LayerDefinition createBodyLayer(net.minecraft.client.model.geom.builders.CubeDeformation deformation) { return null; }
                public void setupAnim(T entity, float a, float b, float c, float d, float e) {}
                public void renderToBuffer(com.mojang.blaze3d.vertex.PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer buffer, int light, int overlay, int color) {}
            }
        """,
        "net/minecraft/client/renderer/entity/layers/SaddleLayer.java" to """
            package net.minecraft.client.renderer.entity.layers;
            public class SaddleLayer<T extends net.minecraft.world.entity.Entity & net.minecraft.world.entity.Saddleable, M extends net.minecraft.client.model.EntityModel<T>> extends RenderLayer<T, M> {
                public SaddleLayer(net.minecraft.client.renderer.entity.RenderLayerParent<T, M> parent, M model, net.minecraft.resources.ResourceLocation texture) { super(parent); }
            }
        """,
        "net/neoforged/neoforge/client/event/EntityRenderersEvent.java" to """
            package net.neoforged.neoforge.client.event;
            public abstract class EntityRenderersEvent {
                public static class RegisterLayerDefinitions extends EntityRenderersEvent {
                    public void registerLayerDefinition(net.minecraft.client.model.geom.ModelLayerLocation layer,
                        java.util.function.Supplier<net.minecraft.client.model.geom.builders.LayerDefinition> supplier) {}
                }
            }
        """)

    private fun saddleFixture(name: String, files: Map<String, String>): Pair<Path, Path> {
        val (root, apiRoot) = fixture(name, files)
        saddleApi.forEach { (path, code) -> put(apiRoot, path, code) }
        return root to apiRoot
    }

    private val mount = """
        package example;
        import net.minecraft.sounds.SoundSource;
        import net.minecraft.world.entity.*;
        import net.minecraft.world.item.ItemStack;
        public abstract class Mount extends Mob implements Saddleable {
            private boolean saddled;
            @Override public void equipSaddle(ItemStack stack, SoundSource source) { this.saddled = true; }
            @Override public boolean isSaddleable() { return true; }
            @Override public boolean isSaddled() { return this.saddled; }
        }
    """
    private val hogLayers = """
        package example;
        import net.minecraft.client.model.PigModel;
        import net.minecraft.client.model.geom.ModelLayerLocation;
        import net.minecraft.client.model.geom.builders.CubeDeformation;
        import net.neoforged.neoforge.client.event.EntityRenderersEvent;
        public class HogLayers {
            public static final ModelLayerLocation HOG_SADDLE = null;
            static void register(EntityRenderersEvent.RegisterLayerDefinitions event) {
                event.registerLayerDefinition(HOG_SADDLE, () -> PigModel.createBodyLayer(new CubeDeformation(0.5F)));
            }
        }
    """
    private fun hogRenderer(texture: String, extra: String = "") = """
        package example;
        import net.minecraft.client.model.PigModel;
        import net.minecraft.client.renderer.entity.EntityRendererProvider;
        import net.minecraft.client.renderer.entity.MobRenderer;
        import net.minecraft.client.renderer.entity.layers.SaddleLayer;
        import net.minecraft.resources.ResourceLocation;
        public class HogRenderer extends MobRenderer<Hog, PigModel<Hog>> {
            public HogRenderer(EntityRendererProvider.Context context) {
                super(context, new PigModel<>(null), 0.7F);
                this.addLayer(new SaddleLayer<>(this, new PigModel<>(context.bakeLayer(HogLayers.HOG_SADDLE)), $texture));
                $extra
            }
            @Override public ResourceLocation getTextureLocation(Hog hog) { return null; }
        }
    """

    @Test fun `project saddleables saddle layers and saddled tests move onto the legacy saddles`() {
        val (root, apiRoot) = saddleFixture("saddles", mapOf(
            "Mount.java" to mount,
            "Hog.java" to "package example; public class Hog extends Mount {}",
            "HogLayers.java" to hogLayers,
            "HogRenderer.java" to hogRenderer("ResourceLocation.parse(\"textures/entity/pig/pig_saddle.png\")"),
            "FallMixin.java" to """
                package example;
                import net.minecraft.world.entity.Entity;
                import net.minecraft.world.entity.Saddleable;
                import net.minecraft.world.entity.player.Player;
                import org.spongepowered.asm.mixin.Mixin;
                @Mixin(Entity.class)
                public class FallMixin {
                    private static boolean keeps(Entity entity) {
                        return entity instanceof Player || (entity instanceof Saddleable) && ((Saddleable) entity).isSaddled();
                    }
                }
            """))
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val entity = "com.modporter.generated.example.v2612.entity"
        val mountOut = root.resolve("src/main/java/example/Mount.java").readText()
        assertTrue(mountOut.contains("implements $entity.LegacySaddleable"), mountOut)
        val renderer = root.resolve("src/main/java/example/HogRenderer.java").readText()
        assertTrue(renderer.contains("new LegacySaddleLayer<>(this, new LegacyPigModel<>(context.bakeLayer(HogLayers.HOG_SADDLE)), " +
            "Identifier.parse(\"textures/entity/equipment/pig_saddle/saddle.png\"))") ||
            renderer.contains("\"textures/entity/equipment/pig_saddle/saddle.png\"") && renderer.contains("LegacySaddleLayer<>"), renderer)
        // The printed unit carries the 26.1.2 texture literal (the lexical printer ignores an in-place literal edit).
        assertFalse(renderer.contains("pig/pig_saddle.png"), renderer)
        val layers = root.resolve("src/main/java/example/HogLayers.java").readText()
        assertTrue(layers.contains("createBodyLayer(new CubeDeformation(0.5F), 64)"), layers)
        val fall = root.resolve("src/main/java/example/FallMixin.java").readText()
        assertTrue(fall.contains("return entity instanceof Player || $entity.LegacySaddleable.legacySaddled(entity);"), fall)
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612")
        assertTrue(generated.resolve("entity/LegacySaddleable.java").readText().contains("static boolean legacySaddled(Entity entity)"))
        assertTrue(generated.resolve("client/entity/LegacySaddleLayer.java").exists())
        assertTrue(generated.resolve("client/entity/LegacyPigModel.java").readText().contains("createBodyLayer(CubeDeformation deformation, int textureHeight)"))
        for (mixin in listOf("LegacySaddleInteraction", "LegacySaddleDispense", "LegacySaddleEquipment")) {
            val text = generated.resolve("mixin/$mixin.java").readText()
            assertTrue(text.contains("import $entity.LegacySaddleable;") && text.contains("package com.modporter.generated.example.v2612.mixin;"), text)
        }
        val notes = result.notes.filter { it.section == "Legacy saddles" }.map { it.text }
        assertTrue(notes.any { it.contains("is the generated `LegacySaddleLayer`") }, notes.toString())
        assertTrue(notes.any { it.contains("baked at texture height 64") && it.contains("HOG_SADDLE") }, notes.toString())
        assertTrue(notes.any { it.contains("LegacySaddleable.legacySaddled") }, notes.toString())
    }

    @Test fun `saddle tests textures and bakes without an exact 26_1_2 counterpart fail closed`() {
        fun failure(name: String, files: Map<String, String>): String {
            val (root, apiRoot) = saddleFixture(name, mapOf("Mount.java" to mount, "Hog.java" to "package example; public class Hog extends Mount {}") + files)
            return run(root, apiRoot).errors.joinToString()
        }
        val equip = failure("equip", mapOf("Equip.java" to """
            package example;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.Saddleable;
            public class Equip { static void equip(Entity entity) { if (entity instanceof Saddleable s) s.equipSaddle(null, null); } }
        """))
        assertTrue(equip.contains("A 1.21.1 Saddleable test also matched vanilla Pig, Strider and AbstractHorse"), equip)
        val baked = failure("baked", mapOf("HogLayers.java" to hogLayers,
            "HogRenderer.java" to hogRenderer("ResourceLocation.parse(\"textures/entity/pig/pig_saddle.png\")",
                "new PigModel<>(context.bakeLayer(HogLayers.HOG_SADDLE));")))
        assertTrue(baked.contains("is baked at texture height 64 for the 26.1.2 pig saddle texture, and also baked elsewhere"), baked)
        val vanilla = failure("vanilla", mapOf("HogLayers.java" to hogLayers,
            "HogRenderer.java" to hogRenderer("ResourceLocation.parse(\"textures/entity/pig/pig.png\")")))
        assertTrue(vanilla.contains("is a 1.21.1 vanilla texture absent in 26.1.2 without a saddle texture rule"), vanilla)
    }

    /** A fixture with the 1.21.1 player renderer, skin model and AddLayers event. */
    private fun playerLayerFixture(name: String, files: Map<String, String>): Pair<Path, Path> {
        val (root, apiRoot) = fixture(name, files)
        put(apiRoot, "net/minecraft/client/player/AbstractClientPlayer.java", "package net.minecraft.client.player; public class AbstractClientPlayer extends net.minecraft.world.entity.LivingEntity {}")
        put(apiRoot, "net/minecraft/client/model/geom/ModelLayers.java", "package net.minecraft.client.model.geom; public class ModelLayers { " +
            "public static final ModelLayerLocation RABBIT = null, TURTLE = null, PLAYER = null, PLAYER_SLIM = null; }")
        put(apiRoot, "net/minecraft/client/resources/PlayerSkin.java", "package net.minecraft.client.resources; public record PlayerSkin(Object texture) { public enum Model { SLIM, WIDE } }")
        put(apiRoot, "net/minecraft/client/renderer/entity/player/PlayerRenderer.java", """
            package net.minecraft.client.renderer.entity.player;
            public class PlayerRenderer extends net.minecraft.client.renderer.entity.LivingEntityRenderer<net.minecraft.client.player.AbstractClientPlayer,
                net.minecraft.client.model.PlayerModel<net.minecraft.client.player.AbstractClientPlayer>> {
                public PlayerRenderer() { super(null, null, 0.5F); }
                public net.minecraft.resources.ResourceLocation getTextureLocation(net.minecraft.client.player.AbstractClientPlayer player) { return null; }
            }
        """)
        put(apiRoot, "net/neoforged/neoforge/client/event/EntityRenderersEvent.java", """
            package net.neoforged.neoforge.client.event;
            public abstract class EntityRenderersEvent {
                public static class AddLayers extends EntityRenderersEvent {
                    public java.util.Set<net.minecraft.client.resources.PlayerSkin.Model> getSkins() { return null; }
                    public <R extends net.minecraft.client.renderer.entity.LivingEntityRenderer<? extends net.minecraft.world.entity.LivingEntity, ? extends net.minecraft.client.model.EntityModel<? extends net.minecraft.world.entity.LivingEntity>>> R getSkin(net.minecraft.client.resources.PlayerSkin.Model model) { return null; }
                    public java.util.Set<net.minecraft.world.entity.EntityType<?>> getEntityTypes() { return null; }
                    public <T extends net.minecraft.world.entity.Entity, R extends net.minecraft.client.renderer.entity.EntityRenderer<T>> R getRenderer(net.minecraft.world.entity.EntityType<? extends T> type) { return null; }
                }
            }
        """)
        return root to apiRoot
    }

    private val glowLayer = """
        package example;
        import com.mojang.blaze3d.vertex.PoseStack;
        import net.minecraft.client.model.PlayerModel;
        import net.minecraft.client.renderer.MultiBufferSource;
        import net.minecraft.client.renderer.entity.RenderLayerParent;
        import net.minecraft.client.renderer.entity.layers.RenderLayer;
        import net.minecraft.world.entity.LivingEntity;
        public class GlowLayer<T extends LivingEntity, M extends PlayerModel<T>> extends RenderLayer<T, M> {
            public GlowLayer(RenderLayerParent<T, M> parent) { super(parent); }
            public void render(PoseStack pose, MultiBufferSource buffers, int light, T entity, float a, float b, float c, float d, float e, float f) {}
        }
    """

    @Test fun `layers added to vanilla player renderers run on the legacy layer adapter`() {
        val (root, apiRoot) = playerLayerFixture("vanilla-player-layers", mapOf("GlowLayer.java" to glowLayer,
            // The 1.21.1 vanilla player layers bake the 1.21.1 player mesh (1.21.1 LayerDefinitions L237/L241).
            "Arms.java" to """
                package example;
                import net.minecraft.client.model.PlayerModel;
                import net.minecraft.client.model.geom.ModelLayers;
                import net.minecraft.client.renderer.entity.EntityRendererProvider;
                public class Arms {
                    public final PlayerModel<net.minecraft.world.entity.LivingEntity> slim;
                    public Arms(EntityRendererProvider.Context context) { this.slim = new PlayerModel<>(context.bakeLayer(ModelLayers.PLAYER_SLIM), true); }
                }
            """,
            "DirtLayer.java" to """
                package example;
                import com.mojang.blaze3d.vertex.PoseStack;
                import net.minecraft.client.model.PlayerModel;
                import net.minecraft.client.player.AbstractClientPlayer;
                import net.minecraft.client.renderer.MultiBufferSource;
                import net.minecraft.client.renderer.entity.layers.RenderLayer;
                import net.minecraft.client.renderer.entity.player.PlayerRenderer;
                public class DirtLayer extends RenderLayer<AbstractClientPlayer, PlayerModel<AbstractClientPlayer>> {
                    public DirtLayer(PlayerRenderer renderer) { super(renderer); }
                    public void render(PoseStack pose, MultiBufferSource buffers, int light, AbstractClientPlayer player, float a, float b, float c, float d, float e, float f) {}
                }
            """,
            "Layers.java" to """
                package example;
                import net.minecraft.client.renderer.entity.player.PlayerRenderer;
                import net.minecraft.client.resources.PlayerSkin;
                import net.neoforged.neoforge.client.event.EntityRenderersEvent;
                public class Layers {
                    public static void add(EntityRenderersEvent.AddLayers event) {
                        for (PlayerSkin.Model type : event.getSkins()) {
                            PlayerRenderer renderer = event.getSkin(type);
                            if (renderer != null) {
                                renderer.addLayer(new GlowLayer<>(renderer));
                            }
                        }
                        PlayerRenderer wide = event.getSkin(PlayerSkin.Model.WIDE);
                        if (wide != null) {
                            wide.addLayer(new DirtLayer(wide));
                        }
                    }
                }
            """))
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.client.entity"
        val layers = root.resolve("src/main/java/example/Layers.java").readText()
        assertTrue(layers.contains("for (net.minecraft.world.entity.player.PlayerModelType type : event.getSkins())"), layers)
        assertTrue(layers.contains("net.minecraft.client.renderer.entity.player.AvatarRenderer<net.minecraft.client.player.AbstractClientPlayer> renderer = " +
            "$pkg.LegacyVanillaLayers.playerRenderer(event, type);"), layers)
        assertTrue(layers.contains("$pkg.LegacyVanillaLayers.addLayer(renderer, new GlowLayer<>($pkg.LegacyVanillaLayers.player(renderer)));"), layers)
        assertTrue(layers.contains("$pkg.LegacyVanillaLayers.playerRenderer(event, net.minecraft.world.entity.player.PlayerModelType.WIDE);"), layers)
        assertTrue(layers.contains("$pkg.LegacyVanillaLayers.addLayer(wide, new DirtLayer($pkg.LegacyVanillaLayers.player(wide)));"), layers)
        assertFalse(layers.contains("import net.minecraft.client.renderer.entity.player.PlayerRenderer;"), layers)
        assertFalse(layers.contains("import net.minecraft.client.resources.PlayerSkin;"), layers)
        val dirt = root.resolve("src/main/java/example/DirtLayer.java").readText()
        assertTrue(dirt.contains("extends LegacyRenderLayer<AbstractClientPlayer, LegacyPlayerModel<AbstractClientPlayer>>"), dirt)
        assertTrue(dirt.contains("public DirtLayer($pkg.LegacyRenderLayerParent<AbstractClientPlayer, LegacyPlayerModel<AbstractClientPlayer>> renderer)"), dirt)
        assertTrue(root.resolve("src/main/java/example/GlowLayer.java").readText().contains("M extends LegacyPlayerModel<T>"))
        val arms = root.resolve("src/main/java/example/Arms.java").readText()
        assertTrue(arms.contains("new LegacyPlayerModel<>(net.minecraft.client.model.geom.builders.LayerDefinition.create(" +
            "$pkg.LegacyPlayerModel.createMesh(net.minecraft.client.model.geom.builders.CubeDeformation.NONE, true), 64, 64).bakeRoot(), true)"), arms)
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity")
        for (name in listOf("LegacyVanillaLayers", "LegacyPlayerModel", "LegacyHumanoidModel", "LegacyRenderLayer", "LegacyLivingValues")) {
            assertTrue(generated.resolve("$name.java").exists(), name)
        }
        assertTrue(generated.resolve("LegacyPlayerModel.java").readText().contains("PartPose.offset(5.0F, 2.5F, 0.0F)"))
        val notes = result.notes.filter { it.section == "Layers on vanilla renderers" }
        assertEquals(2, notes.size, notes.toString())
        assertTrue(notes.all { it.text.startsWith("src/main/java/example/Layers.java:") && it.text.contains("wrapped as a 26.1.2 layer (LegacyVanillaLayers)") },
            notes.toString())
    }

    /** The player layer fixture with the 1.21.1 StuckInBodyLayer and the dispatcher's immediate render. */
    private fun stuckLayerFixture(name: String, stuckItem: String): Pair<Path, Path> {
        val (root, apiRoot) = playerLayerFixture(name, mapOf("PinLayer.java" to """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.model.PlayerModel;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
            import net.minecraft.client.renderer.entity.LivingEntityRenderer;
            import net.minecraft.client.renderer.entity.layers.StuckInBodyLayer;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.LivingEntity;
            public class PinLayer<T extends LivingEntity, M extends PlayerModel<T>> extends StuckInBodyLayer<T, M> {
                private final EntityRenderDispatcher dispatcher;
                public PinLayer(EntityRenderDispatcher dispatcher, LivingEntityRenderer<T, M> renderer) { super(renderer); this.dispatcher = dispatcher; }
                protected int numStuck(T entity) { return 1; }
                protected void renderStuckItem(PoseStack pose, MultiBufferSource buffers, int light, Entity entity, float x, float y, float z, float partialTick) { $stuckItem }
                static void outside(EntityRenderDispatcher dispatcher, Entity entity, PoseStack pose, MultiBufferSource buffers) {}
            }
        """, "Layers.java" to """
            package example;
            import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
            import net.minecraft.client.renderer.entity.player.PlayerRenderer;
            import net.minecraft.client.resources.PlayerSkin;
            import net.neoforged.neoforge.client.event.EntityRenderersEvent;
            public class Layers {
                public static void add(EntityRenderersEvent.AddLayers event, EntityRenderDispatcher dispatcher) {
                    for (PlayerSkin.Model type : event.getSkins()) {
                        PlayerRenderer renderer = event.getSkin(type);
                        if (renderer != null) {
                            renderer.addLayer(new PinLayer<>(dispatcher, renderer));
                        }
                    }
                }
            }
        """))
        put(apiRoot, "net/minecraft/client/renderer/entity/layers/StuckInBodyLayer.java", """
            package net.minecraft.client.renderer.entity.layers;
            public abstract class StuckInBodyLayer<T extends net.minecraft.world.entity.LivingEntity, M extends net.minecraft.client.model.PlayerModel<T>> extends RenderLayer<T, M> {
                public StuckInBodyLayer(net.minecraft.client.renderer.entity.LivingEntityRenderer<T, M> renderer) { super(renderer); }
                protected abstract int numStuck(T entity);
                protected abstract void renderStuckItem(com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buffers, int light,
                    net.minecraft.world.entity.Entity entity, float x, float y, float z, float partialTick);
                public void render(com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buffers, int light, T entity,
                    float a, float b, float c, float d, float e, float f) {}
            }
        """)
        put(apiRoot, "net/minecraft/client/renderer/entity/EntityRenderDispatcher.java", """
            package net.minecraft.client.renderer.entity;
            public class EntityRenderDispatcher {
                public <E extends net.minecraft.world.entity.Entity> void render(E entity, double x, double y, double z, float yRot, float partialTick,
                    com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buffers, int light) {}
            }
        """)
        return root to apiRoot
    }

    @Test fun `a stuck-in-body player layer dispatching entities runs its legacy renderer in the running submission`() {
        val (root, apiRoot) = stuckLayerFixture("stuck-dispatch", "this.dispatcher.render(entity, 0.0, 0.0, 0.0, 0.0F, partialTick, pose, buffers, light);")
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.client.entity"
        val pin = root.resolve("src/main/java/example/PinLayer.java").readText()
        assertTrue(pin.contains("extends LegacyStuckInBodyLayer<T, M>") && pin.contains("M extends LegacyPlayerModel<T>"), pin)
        assertTrue(pin.contains("public PinLayer(EntityRenderDispatcher dispatcher, $pkg.LegacyRenderLayerParent<T, M> renderer)"), pin)
        assertTrue(pin.contains("$pkg.LegacyEntityDispatcher.render(this.dispatcher, entity, 0.0, 0.0, 0.0, 0.0F, partialTick, pose, buffers, light);"), pin)
        val layers = root.resolve("src/main/java/example/Layers.java").readText()
        assertTrue(layers.contains("$pkg.LegacyVanillaLayers.addLayer(renderer, new PinLayer<>(dispatcher, $pkg.LegacyVanillaLayers.player(renderer)));"), layers)
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity")
        for (name in listOf("LegacyStuckInBodyLayer", "LegacyEntityDispatcher", "LegacyPlayerModel")) assertTrue(generated.resolve("$name.java").exists(), name)
        val dispatcher = generated.resolve("LegacyEntityDispatcher.java").readText()
        assertTrue(dispatcher.contains("DebugScreenEntries.ENTITY_HITBOXES") && dispatcher.contains(".setLight(240)") &&
            dispatcher.contains("submitShadow(poseStack, state.shadowRadius, state.shadowPieces)"), dispatcher)
        // Decision 1: no shadow inside a GUI entity render, told by the camera state LivingEntityRenderer#submit received.
        assertTrue(dispatcher.contains("boolean gui = submitted != null && !submitted.initialized;") && dispatcher.contains("if (!gui && "), dispatcher)
        // A vanilla living renderer (its 1.21.1 counterpart never read the yaw) draws a dispatched vanilla entity; another mod's fails.
        assertTrue(dispatcher.contains("!LegacyVanillaLayers.vanillaLiving(renderer, entity)"), dispatcher)
        val camera = root.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyLivingSubmitCamera.java")
        assertTrue(camera.exists() && camera.readText().contains("import $pkg.LegacySubmissions;") &&
            camera.readText().contains("@Mixin(LivingEntityRenderer.class)"), camera.toString())
        assertTrue(generated.resolve("LegacyLivingState.java").readText().contains("implements LegacySubmissions.Yawed"))
        val notes = result.notes.filter { it.section == "Dispatcher renderers" }.map { it.text }
        assertEquals(1, notes.size, notes.toString())
        assertTrue(notes.single().startsWith("src/main/java/example/PinLayer.java:") && notes.single().contains("LegacyEntityDispatcher"), notes.toString())
        // A dispatcher render with no running legacy submission keeps the gate.
        val (outsideRoot, outsideApi) = stuckLayerFixture("stuck-dispatch-outside", "outside(this.dispatcher, entity, pose, buffers);")
        val pinFile = outsideRoot.resolve("src/main/java/example/PinLayer.java")
        pinFile.writeText(pinFile.readText().replace("static void outside(EntityRenderDispatcher dispatcher, Entity entity, PoseStack pose, MultiBufferSource buffers) {}",
            "static void outside(EntityRenderDispatcher dispatcher, Entity entity, PoseStack pose, MultiBufferSource buffers) { " +
                "dispatcher.render(entity, 0.0, 0.0, 0.0, 0.0F, 1.0F, pose, buffers, 0); }"))
        val outside = run(outsideRoot, outsideApi)
        assertTrue(outside.errors.joinToString().contains("has a legacy submission only inside a legacy entity renderer or layer"), outside.errors.joinToString())
    }

    @Test fun `vanilla player renderer layers without an exact adapter transport fail closed`() {
        fun failure(name: String, files: Map<String, String>): String {
            val (root, apiRoot) = playerLayerFixture(name, files)
            val result = run(root, apiRoot)
            assertTrue(result.errors.isNotEmpty(), name)
            return result.errors.joinToString()
        }
        fun site(body: String) = """
            package example;
            import net.minecraft.client.renderer.entity.player.PlayerRenderer;
            import net.minecraft.client.resources.PlayerSkin;
            import net.neoforged.neoforge.client.event.EntityRenderersEvent;
            public class Layers {
                public static void add(EntityRenderersEvent.AddLayers event) {
                    PlayerRenderer renderer = event.getSkin(PlayerSkin.Model.SLIM);
                    $body
                }
            }
        """
        val model = failure("vanilla-player-model", mapOf("GlowLayer.java" to glowLayer, "Layers.java" to site("renderer.getModel();")))
        assertTrue(model.contains("The 26.1.2 player renderer is no 1.21.1 PlayerRenderer; this use has no transport: renderer.getModel()") ||
            model.contains("The model of a 26.1.2 vanilla renderer is not a legacy model"), model)
        val camera = failure("vanilla-player-camera", mapOf("Layers.java" to site("renderer.addLayer(new LookLayer<>(renderer));"),
            "LookLayer.java" to glowLayer.replace("GlowLayer", "LookLayer").replace("float f) {}",
                "float f) { net.minecraft.client.Minecraft.getInstance().getEntityRenderDispatcher().cameraOrientation(); }")))
        assertTrue(camera.contains("whose layers receive no camera state, and reads the dispatcher camera"), camera)
        val stored = failure("vanilla-player-stored", mapOf("Layers.java" to site("renderer.addLayer(new KeptLayer(renderer));"), "KeptLayer.java" to """
            package example;
            import net.minecraft.client.model.PlayerModel;
            import net.minecraft.client.player.AbstractClientPlayer;
            import net.minecraft.client.renderer.entity.layers.RenderLayer;
            import net.minecraft.client.renderer.entity.player.PlayerRenderer;
            public class KeptLayer extends RenderLayer<AbstractClientPlayer, PlayerModel<AbstractClientPlayer>> {
                private final PlayerRenderer kept;
                public KeptLayer(PlayerRenderer renderer) { super(renderer); this.kept = renderer; }
            }
        """))
        assertTrue(stored.contains("The layer's parent parameter must reach only RenderLayer's constructor"), stored)
    }

    /** The player layer fixture with 1.21.1 entity types, the armor stand and its model. */
    private fun livingLayerFixture(name: String, files: Map<String, String>): Pair<Path, Path> {
        val (root, apiRoot) = playerLayerFixture(name, files)
        put(apiRoot, "net/minecraft/world/entity/EntityType.java", "package net.minecraft.world.entity; public class EntityType<T extends Entity> { " +
            "public static final EntityType<net.minecraft.world.entity.decoration.ArmorStand> ARMOR_STAND = null; public static final EntityType<Entity> ITEM = null; }")
        put(apiRoot, "net/minecraft/world/entity/decoration/ArmorStand.java", "package net.minecraft.world.entity.decoration; public class ArmorStand extends net.minecraft.world.entity.LivingEntity {}")
        put(apiRoot, "net/minecraft/client/model/ArmorStandModel.java", "package net.minecraft.client.model; public class ArmorStandModel extends EntityModel<net.minecraft.world.entity.decoration.ArmorStand> {}")
        return root to apiRoot
    }

    /** A layer whose render body is [body], over any living entity and model. */
    private fun livingLayer(name: String, body: String) = """
        package example;
        import com.mojang.blaze3d.vertex.PoseStack;
        import net.minecraft.client.model.EntityModel;
        import net.minecraft.client.renderer.MultiBufferSource;
        import net.minecraft.client.renderer.entity.RenderLayerParent;
        import net.minecraft.client.renderer.entity.layers.RenderLayer;
        import net.minecraft.world.entity.LivingEntity;
        public class $name<T extends LivingEntity, M extends EntityModel<T>> extends RenderLayer<T, M> {
            public $name(RenderLayerParent<T, M> parent) { super(parent); }
            public void render(PoseStack pose, MultiBufferSource buffers, int light, T entity, float a, float b, float c, float d, float e, float f) { $body }
        }
    """

    private val bookModel = """
        package example;
        public class BookModel<T extends net.minecraft.world.entity.LivingEntity> extends net.minecraft.client.model.EntityModel<T> {
            public void setupAnim(T entity, float a, float b, float c, float d, float e) {}
        }
    """

    /** An AddLayers listener giving every living renderer and the player renderers to a private helper adding [layer]. */
    private fun everyRenderer(layer: String, helper: String = "private static") = """
        package example;
        import java.util.Objects;
        import net.minecraft.client.model.ArmorStandModel;
        import net.minecraft.client.model.EntityModel;
        import net.minecraft.client.renderer.entity.LivingEntityRenderer;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.entity.LivingEntity;
        import net.minecraft.world.entity.decoration.ArmorStand;
        import net.neoforged.neoforge.client.event.EntityRenderersEvent;
        public class Layers {
            public static void add(EntityRenderersEvent.AddLayers event) {
                event.getSkins().forEach(skin -> {
                    LivingEntityRenderer<LivingEntity, EntityModel<LivingEntity>> renderer = event.getSkin(skin);
                    attach(Objects.requireNonNull(renderer));
                });
                event.getEntityTypes().stream().map(event::getRenderer).
                    filter(LivingEntityRenderer.class::isInstance).map(LivingEntityRenderer.class::cast).forEach(Layers::attach);
                LivingEntityRenderer<ArmorStand, ArmorStandModel> stand = event.getRenderer(EntityType.ARMOR_STAND);
                if (stand != null) {
                    stand.addLayer(new CapeLayer(stand));
                }
            }
            $helper <T extends LivingEntity, M extends EntityModel<T>> void attach(LivingEntityRenderer<T, M> renderer) {
                renderer.addLayer(new $layer<>(renderer));
            }
        }
    """

    private val capeLayer = """
        package example;
        import com.mojang.blaze3d.vertex.PoseStack;
        import net.minecraft.client.model.ArmorStandModel;
        import net.minecraft.client.renderer.MultiBufferSource;
        import net.minecraft.client.renderer.entity.RenderLayerParent;
        import net.minecraft.client.renderer.entity.layers.RenderLayer;
        import net.minecraft.world.entity.decoration.ArmorStand;
        public class CapeLayer extends RenderLayer<ArmorStand, ArmorStandModel> {
            public CapeLayer(RenderLayerParent<ArmorStand, ArmorStandModel> parent) { super(parent); }
            public void render(PoseStack pose, MultiBufferSource buffers, int light, ArmorStand stand, float a, float b, float c, float d, float e, float f) {}
        }
    """

    @Test fun `layers added to every living renderer and to vanilla types run on layer targets`() {
        val (root, apiRoot) = livingLayerFixture("living-layers", mapOf("BookModel.java" to bookModel, "CapeLayer.java" to capeLayer,
            "FrostLayer.java" to livingLayer("FrostLayer", "float lift = this.getParentModel() instanceof BookModel ? 1.0F : 0.0F;"),
            "Layers.java" to everyRenderer("FrostLayer")))
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.client.entity"
        val layers = root.resolve("src/main/java/example/Layers.java").readText()
        assertTrue(layers.contains("$pkg.LegacyVanillaLayers.livingTargets(event).forEach(Layers::attach);"), layers)
        assertTrue(layers.contains("$pkg.LegacyVanillaLayers.playerTarget(event, skin);"), layers)
        assertTrue(layers.contains("$pkg.LegacyVanillaLayers.vanillaTarget(event, EntityType.ARMOR_STAND);"), layers)
        assertTrue(layers.contains("void attach($pkg.LegacyRenderLayerParent.Target<T, M> renderer)"), layers)
        assertTrue(layers.contains("$pkg.LegacyRenderLayerParent.Target<ArmorStand, LegacyArmorStandModel> stand"), layers)
        assertTrue(layers.contains("renderer.addLayer(new FrostLayer<>(renderer));") && layers.contains("stand.addLayer(new CapeLayer(stand));"), layers)
        assertFalse(layers.contains("LivingEntityRenderer.class"), layers)
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity")
        for (name in listOf("LegacyVanillaLayers", "LegacyArmorStandModel", "LegacyArmorStandArmorModel", "LegacyRenderLayerParent")) {
            assertTrue(generated.resolve("$name.java").exists(), name)
        }
        assertTrue(generated.resolve("LegacyVanillaLayers.java").readText().contains("entry(map, EntityType.CHICKEN, Kind.CHICKEN"))
        val notes = result.notes.filter { it.section == "Layers on vanilla renderers" }.map { it.text }
        assertEquals(3, notes.size, notes.toString())
        assertTrue(notes.any { it.contains("adds `FrostLayer` to every living renderer of AddLayers") && it.contains("camel husk") }, notes.toString())
        assertTrue(notes.any { it.contains("`CapeLayer` is added to the 26.1.2 renderer of `EntityType.ARMOR_STAND`") &&
            it.contains("1.21.1 armor stand model posed by the 1.21.1 code") }, notes.toString())
        // Decision 1: the stream reaches other mods' living renderers at their 26.1.2 layer pose, with a cross-mod note per site.
        val crossMod = result.notes.filter { it.section == "Layers on other mods' renderers" }.map { it.text }
        assertEquals(1, crossMod.size, crossMod.toString())
        assertTrue(crossMod.single().contains("adds `FrostLayer` to every living renderer of AddLayers") &&
            crossMod.single().contains("state's ageInTicks as the bob"), crossMod.toString())
        val adapter = generated.resolve("LegacyVanillaLayers.java").readText()
        assertTrue(adapter.contains("parent.crossMod ? state.ageInTicks") && adapter.contains("}, null, true));"), adapter)
    }

    @Test fun `layers on living renderer targets without an exact transport fail closed`() {
        fun failure(name: String, files: Map<String, String>): String {
            val (root, apiRoot) = livingLayerFixture(name, mapOf("BookModel.java" to bookModel, "CapeLayer.java" to capeLayer) + files)
            val result = run(root, apiRoot)
            assertTrue(result.errors.isNotEmpty(), name)
            return result.errors.joinToString()
        }
        val geometry = failure("living-geometry", mapOf("PeekLayer.java" to livingLayer("PeekLayer", "this.getParentModel().setupAnim(entity, a, b, c, d, e);"),
            "Layers.java" to everyRenderer("PeekLayer")))
        assertTrue(geometry.contains("without a 1.21.1 model view and reads their parent model other than in a type test"), geometry)
        val texture = failure("living-texture", mapOf("SkinLayer.java" to livingLayer("SkinLayer", "this.getTextureLocation(entity);"),
            "Layers.java" to everyRenderer("SkinLayer")))
        assertTrue(texture.contains("whose 26.1.2 textures are not the 1.21.1 ones, and asks for its texture"), texture)
        for ((input, read) in listOf("limb swing" to "float swing = a;", "head pitch" to "pose.translate(0.0F, f, 0.0F);")) {
            val crossMod = failure("living-cross-mod-${input.replace(' ', '-')}", mapOf("SwayLayer.java" to livingLayer("SwayLayer", read),
                "Layers.java" to everyRenderer("SwayLayer")))
            assertTrue(crossMod.contains("including other mods'") && crossMod.contains("reads the $input its 1.21.1 renderer computed"), crossMod)
        }
        val public = failure("living-public-helper", mapOf("FrostLayer.java" to livingLayer("FrostLayer", ""),
            "Layers.java" to everyRenderer("FrostLayer", "public static")))
        assertTrue(public.contains("must be a private one-parameter method"), public)
        val item = failure("living-item", mapOf("Layers.java" to """
            package example;
            import net.minecraft.client.model.ArmorStandModel;
            import net.minecraft.client.renderer.entity.LivingEntityRenderer;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.entity.decoration.ArmorStand;
            import net.neoforged.neoforge.client.event.EntityRenderersEvent;
            public class Layers {
                public static void add(EntityRenderersEvent.AddLayers event) {
                    LivingEntityRenderer<ArmorStand, ArmorStandModel> item = event.getRenderer(EntityType.ITEM);
                    item.addLayer(new CapeLayer(item));
                }
            }
        """))
        assertTrue(item.contains("is no 1.21.1 vanilla living renderer"), item)
    }

    @Test fun `a dispatcher renderer tested as living with an unread model argument stays the 26_1_2 renderer`() {
        fun site(effectBody: String): Pair<Path, Path> {
            val (root, apiRoot) = livingLayerFixture("dispatcher-living-${effectBody.length}", mapOf(
                "Effects.java" to """
                    package example;
                    import net.minecraft.client.model.EntityModel;
                    import net.minecraft.world.entity.LivingEntity;
                    public enum Effects {
                        GLOW {
                            public void render(LivingEntity entity, EntityModel<? extends LivingEntity> model, float partialTick) { $effectBody }
                        };
                        public void render(LivingEntity entity, EntityModel<? extends LivingEntity> model, float partialTick) {}
                    }
                """,
                "Hud.java" to """
                    package example;
                    import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
                    import net.minecraft.client.renderer.entity.EntityRenderer;
                    import net.minecraft.client.renderer.entity.LivingEntityRenderer;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.entity.LivingEntity;
                    public class Hud {
                        static void draw(EntityRenderDispatcher dispatcher, LivingEntity entity, float partialTick) {
                            EntityRenderer<? extends Entity> renderer = dispatcher.getRenderer(entity);
                            if (renderer instanceof LivingEntityRenderer<?, ?>) {
                                for (Effects effect : Effects.values()) {
                                    effect.render(entity, ((LivingEntityRenderer<?, ?>) renderer).getModel(), partialTick);
                                }
                            }
                        }
                    }
                """))
            put(apiRoot, "net/minecraft/client/renderer/entity/EntityRenderDispatcher.java", """
                package net.minecraft.client.renderer.entity;
                public class EntityRenderDispatcher {
                    public <T extends net.minecraft.world.entity.Entity> EntityRenderer<? super T> getRenderer(T entity) { return null; }
                }
            """)
            return root to apiRoot
        }
        val (root, apiRoot) = site("float time = partialTick;")
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val hud = root.resolve("src/main/java/example/Hud.java").readText()
        assertTrue(hud.contains("net.minecraft.client.renderer.entity.EntityRenderer<?, ?> renderer = dispatcher.getRenderer(entity);"), hud)
        assertTrue(hud.contains("renderer instanceof net.minecraft.client.renderer.entity.LivingEntityRenderer<?, ?, ?>"), hud)
        assertTrue(hud.contains("effect.render(entity, null, partialTick);"), hud)
        assertEquals(1, result.notes.count { it.section == "Dispatcher renderers" }, result.notes.toString())
        val (readRoot, readApi) = site("Object read = model;")
        val read = run(readRoot, readApi)
        assertTrue(read.errors.isNotEmpty(), "a read model argument keeps the dispatcher gates")
    }

    /** The living layer fixture with the Curios 9.2.3 client API, items, and the vanilla types of a curio layer loop. */
    private fun curiosFixture(name: String, files: Map<String, String>): Pair<Path, Path> {
        val (root, apiRoot) = livingLayerFixture(name, files)
        put(apiRoot, "net/minecraft/world/entity/EntityType.java", "package net.minecraft.world.entity; public class EntityType<T extends Entity> { " +
            "public static final EntityType<net.minecraft.world.entity.decoration.ArmorStand> ARMOR_STAND = null; public static final EntityType<Mob> ZOMBIE = null, " +
            "PIGLIN = null, COW = null; public static final EntityType<Entity> ITEM = null; }")
        put(apiRoot, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item {}")
        put(apiRoot, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack { public Item getItem() { return null; } }")
        put(apiRoot, "top/theillusivec4/curios/api/SlotContext.java", "package top.theillusivec4.curios.api; " +
            "public record SlotContext(String identifier, net.minecraft.world.entity.LivingEntity entity, int index, boolean cosmetic, boolean visible) {}")
        put(apiRoot, "top/theillusivec4/curios/api/client/ICurioRenderer.java", """
            package top.theillusivec4.curios.api.client;
            import net.minecraft.world.entity.LivingEntity;
            public interface ICurioRenderer {
                <T extends LivingEntity, M extends net.minecraft.client.model.EntityModel<T>> void render(net.minecraft.world.item.ItemStack stack,
                    top.theillusivec4.curios.api.SlotContext slotContext, com.mojang.blaze3d.vertex.PoseStack poseStack,
                    net.minecraft.client.renderer.entity.RenderLayerParent<T, M> parent, net.minecraft.client.renderer.MultiBufferSource buffers, int light,
                    float limbSwing, float limbSwingAmount, float partialTicks, float ageInTicks, float netHeadYaw, float headPitch);
                @SafeVarargs static void followBodyRotations(LivingEntity entity, net.minecraft.client.model.HumanoidModel<LivingEntity>... models) {}
            }
        """)
        put(apiRoot, "top/theillusivec4/curios/api/client/CuriosRendererRegistry.java", """
            package top.theillusivec4.curios.api.client;
            public class CuriosRendererRegistry {
                public static void register(net.minecraft.world.item.Item item, java.util.function.Supplier<ICurioRenderer> renderer) {}
                public static java.util.Optional<ICurioRenderer> getRenderer(net.minecraft.world.item.Item item) { return null; }
                public static void load() {}
            }
        """)
        put(apiRoot, "top/theillusivec4/curios/client/render/CuriosLayer.java", """
            package top.theillusivec4.curios.client.render;
            public class CuriosLayer<T extends net.minecraft.world.entity.LivingEntity, M extends net.minecraft.client.model.EntityModel<T>>
                extends net.minecraft.client.renderer.entity.layers.RenderLayer<T, M> {
                public CuriosLayer(net.minecraft.client.renderer.entity.RenderLayerParent<T, M> parent) { super(parent); }
                public void render(com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buffers, int light, T entity,
                    float a, float b, float c, float d, float e, float f) {}
            }
        """)
        return root to apiRoot
    }

    private fun runCurios(root: Path, apiRoot: Path, version: String? = "9.2.3+1.21.1"): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(apiRoot, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val modules = listOfNotNull(version?.let { com.modporter.platforms.neoforge.ResolvedSourceModule("top.theillusivec4.curios", "curios-neoforge", it,
            apiRoot.resolve("curios.jar"), "compileClasspath") })
        return Neo2612ApiTypesPass(context, { config }, { solver }, sourceModules = { modules }).apply(root)
    }

    private val pendantModel = """
        package example;
        public class PendantModel extends net.minecraft.client.model.HumanoidModel<net.minecraft.world.entity.LivingEntity> {
            public PendantModel(net.minecraft.client.model.geom.ModelPart root) { super(root); }
        }
    """

    private val pendantRenderer = """
        package example;
        import com.mojang.blaze3d.vertex.PoseStack;
        import net.minecraft.client.model.EntityModel;
        import net.minecraft.client.model.PlayerModel;
        import net.minecraft.client.renderer.MultiBufferSource;
        import net.minecraft.client.renderer.entity.RenderLayerParent;
        import net.minecraft.world.entity.LivingEntity;
        import net.minecraft.world.item.ItemStack;
        import top.theillusivec4.curios.api.SlotContext;
        import top.theillusivec4.curios.api.client.ICurioRenderer;
        public class PendantRenderer implements ICurioRenderer {
            private final PendantModel model = new PendantModel(null);
            @Override
            public <T extends LivingEntity, M extends EntityModel<T>> void render(ItemStack stack, SlotContext slotContext, PoseStack poseStack,
                RenderLayerParent<T, M> renderLayerParent, MultiBufferSource buffer, int light, float limbSwing, float limbSwingAmount,
                float partialTicks, float ageInTicks, float netHeadYaw, float headPitch) {
                ICurioRenderer.followBodyRotations(slotContext.entity(), this.model);
                boolean wide = renderLayerParent.getModel() instanceof PlayerModel<?>;
            }
        }
    """

    /** A CuriosLayer subclass copying Curios' layer for its own accessories; [body] is its render body. */
    private fun accessoryLayer(body: String = """
        ItemStack stack = new ItemStack();
        SlotContext slotContext = new SlotContext("necklace", entity, 0, false, true);
        CuriosRendererRegistry.getRenderer(stack.getItem()).ifPresent(renderer -> renderer.render(stack, slotContext, poseStack, this.renderLayerParent,
            buffer, light, limbSwing, limbSwingAmount, partialTicks, ageInTicks, netHeadYaw, headPitch));
    """) = """
        package example;
        import com.mojang.blaze3d.vertex.PoseStack;
        import net.minecraft.client.model.EntityModel;
        import net.minecraft.client.renderer.MultiBufferSource;
        import net.minecraft.client.renderer.entity.RenderLayerParent;
        import net.minecraft.world.entity.LivingEntity;
        import net.minecraft.world.item.ItemStack;
        import top.theillusivec4.curios.api.SlotContext;
        import top.theillusivec4.curios.api.client.CuriosRendererRegistry;
        import top.theillusivec4.curios.client.render.CuriosLayer;
        public class AccessoryLayer extends CuriosLayer<LivingEntity, EntityModel<LivingEntity>> {
            private final RenderLayerParent<LivingEntity, EntityModel<LivingEntity>> renderLayerParent;
            public AccessoryLayer(RenderLayerParent<LivingEntity, EntityModel<LivingEntity>> renderer) {
                super(renderer);
                this.renderLayerParent = renderer;
            }
            @Override
            public void render(PoseStack poseStack, MultiBufferSource buffer, int light, LivingEntity entity, float limbSwing, float limbSwingAmount,
                float partialTicks, float ageInTicks, float netHeadYaw, float headPitch) {
                $body
            }
        }
    """

    /** Curio registrations and an AddLayers loop over a list of vanilla [types] adding the accessory layer. */
    private fun curioRenderers(types: String = "EntityType.ZOMBIE, EntityType.PIGLIN, EntityType.ARMOR_STAND") = """
        package example;
        import java.util.List;
        import net.minecraft.client.model.EntityModel;
        import net.minecraft.client.renderer.entity.LivingEntityRenderer;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.entity.LivingEntity;
        import net.minecraft.world.item.Item;
        import net.neoforged.neoforge.client.event.EntityRenderersEvent;
        import top.theillusivec4.curios.api.client.CuriosRendererRegistry;
        public class Renderers {
            public static void register(Item pendant) {
                CuriosRendererRegistry.register(pendant, PendantRenderer::new);
            }
            public static void addLayers(EntityRenderersEvent.AddLayers event) {
                List<EntityType<? extends LivingEntity>> entities = List.of($types);
                for (EntityType<? extends LivingEntity> entityType : entities) {
                    LivingEntityRenderer<LivingEntity, EntityModel<LivingEntity>> renderer = event.getRenderer(entityType);
                    if (renderer != null) {
                        renderer.addLayer(new AccessoryLayer(renderer));
                    }
                }
            }
        }
    """

    @Test fun `curio renderers registries and curio layers move onto the Curios 15 bridge`() {
        val (root, apiRoot) = curiosFixture("curios-bridge", mapOf("PendantModel.java" to pendantModel, "PendantRenderer.java" to pendantRenderer,
            "AccessoryLayer.java" to accessoryLayer(), "Renderers.java" to curioRenderers()))
        val result = runCurios(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.client.entity"
        val renderer = root.resolve("src/main/java/example/PendantRenderer.java").readText()
        assertTrue(renderer.contains("implements $pkg.LegacyCurioRenderer"), renderer)
        assertTrue(renderer.contains("$pkg.LegacyCurioRenderer.followBodyRotations(slotContext.entity(), this.model);"), renderer)
        assertTrue(renderer.contains("renderLayerParent.legacyModel() instanceof LegacyPlayerModel<?>"), renderer)
        assertFalse(renderer.contains("top.theillusivec4.curios.api.client"), renderer)
        val layer = root.resolve("src/main/java/example/AccessoryLayer.java").readText()
        assertTrue(layer.contains("extends $pkg.LegacyRenderLayer<LivingEntity, LegacyEntityModel<LivingEntity>>"), layer)
        assertTrue(layer.contains("$pkg.LegacyCuriosRendererRegistry.getRenderer(stack.getItem()).ifPresent("), layer)
        assertFalse(layer.contains("top.theillusivec4.curios.client.render") || layer.contains("top.theillusivec4.curios.api.client"), layer)
        val renderers = root.resolve("src/main/java/example/Renderers.java").readText()
        assertTrue(renderers.contains("$pkg.LegacyCuriosRendererRegistry.register(pendant, PendantRenderer::new);"), renderers)
        assertTrue(renderers.contains("$pkg.LegacyVanillaLayers.vanillaTarget(event, entityType);"), renderers)
        assertTrue(renderers.contains("$pkg.LegacyRenderLayerParent.Target<LivingEntity, LegacyEntityModel<LivingEntity>> renderer"), renderers)
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity")
        for (name in listOf("LegacyCurioRenderer", "LegacyCuriosRendererRegistry", "LegacyVanillaLayers", "LegacyZombieModel", "LegacySkeletonModel",
            "LegacyZombieVillagerModel", "LegacyPiglinModel", "LegacyPlayerModel", "LegacyArmorStandModel")) {
            assertTrue(generated.resolve("$name.java").exists(), name)
        }
        val curioNotes = result.notes.filter { it.section == "Curios renderers" }.map { it.text }
        assertTrue(curioNotes.any { it.contains("`PendantRenderer` is a Curios 9.2.3 curio renderer") } &&
            curioNotes.any { it.contains("`AccessoryLayer` extends the Curios 9.2.3 CuriosLayer") }, curioNotes.toString())
        // Another mod's Curios 15 renderer reached at a getRenderer site submits through its Curios 15 render (cross-mod note).
        assertTrue(curioNotes.any { it.contains("answers a renderer another mod registered for the item") }, curioNotes.toString())
        val registry = generated.resolve("LegacyCuriosRendererRegistry.java").readText()
        assertTrue(registry.contains("return Optional.of(new Foreign(renderer));") &&
            registry.contains("this.renderer.render(stack, slotContext, poseStack, active.collector(), light, state, parent, rendererContext, netHeadYaw, headPitch);") &&
            registry.contains("RendererContext.current"), registry)
        assertTrue(registry.contains(Regex(
            """@EventBusSubscriber\(modid = "example", value = Dist.CLIENT\)\s+public static final class RendererContext"""
        )), registry)
        val layerNotes = result.notes.filter { it.section == "Layers on vanilla renderers" }.map { it.text }
        assertTrue(layerNotes.any { it.contains("each type of the loop") && it.contains("1.21.1 ZombieModel, SkeletonModel") }, layerNotes.toString())
        assertTrue(layerNotes.any { it.contains("each type of the loop") && it.contains("1.21.1 armor stand model posed by the 1.21.1 code") }, layerNotes.toString())
    }

    /** The 1.21.1 first-person hand API of PlayerRenderer, the mixin annotations and MixinExtras' WrapMethod. */
    private fun firstPersonApi(apiRoot: Path) {
        put(apiRoot, "net/minecraft/client/renderer/entity/player/PlayerRenderer.java", """
            package net.minecraft.client.renderer.entity.player;
            public class PlayerRenderer extends net.minecraft.client.renderer.entity.LivingEntityRenderer<net.minecraft.client.player.AbstractClientPlayer,
                net.minecraft.client.model.PlayerModel<net.minecraft.client.player.AbstractClientPlayer>> {
                public PlayerRenderer() { super(null, null, 0.5F); }
                public net.minecraft.resources.ResourceLocation getTextureLocation(net.minecraft.client.player.AbstractClientPlayer player) { return null; }
                public void render(net.minecraft.client.player.AbstractClientPlayer entity, float yaw, float partialTicks, com.mojang.blaze3d.vertex.PoseStack pose,
                    net.minecraft.client.renderer.MultiBufferSource buffers, int light) {}
                public void renderRightHand(com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buffers, int light,
                    net.minecraft.client.player.AbstractClientPlayer player) {}
                public void renderLeftHand(com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buffers, int light,
                    net.minecraft.client.player.AbstractClientPlayer player) {}
                private void renderHand(com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buffers, int light,
                    net.minecraft.client.player.AbstractClientPlayer player, net.minecraft.client.model.geom.ModelPart arm, net.minecraft.client.model.geom.ModelPart sleeve) {}
            }
        """)
        put(apiRoot, "net/minecraft/world/entity/HumanoidArm.java", "package net.minecraft.world.entity; public enum HumanoidArm { LEFT, RIGHT }")
        put(apiRoot, "org/spongepowered/asm/mixin/Unique.java", "package org.spongepowered.asm.mixin; public @interface Unique {}")
        put(apiRoot, "org/spongepowered/asm/mixin/Shadow.java", "package org.spongepowered.asm.mixin; public @interface Shadow {}")
        put(apiRoot, "org/spongepowered/asm/mixin/gen/Accessor.java", "package org.spongepowered.asm.mixin.gen; public @interface Accessor { String value(); }")
        put(apiRoot, "org/spongepowered/asm/mixin/injection/At.java", "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); }")
        put(apiRoot, "org/spongepowered/asm/mixin/injection/Inject.java", "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method(); At[] at(); }")
        put(apiRoot, "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java", "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo {}")
        put(apiRoot, "com/llamalad7/mixinextras/injector/wrapmethod/WrapMethod.java", "package com.llamalad7.mixinextras.injector.wrapmethod; public @interface WrapMethod { String[] method(); }")
        put(apiRoot, "com/llamalad7/mixinextras/injector/wrapoperation/Operation.java", "package com.llamalad7.mixinextras.injector.wrapoperation; public interface Operation<R> { R call(Object... args); }")
    }

    private val firstPersonRendering = """
        package example;
        public interface FirstPersonRendering {
            <M extends net.minecraft.world.entity.LivingEntity> void renderOnFirstPerson(net.minecraft.world.entity.HumanoidArm arm, net.minecraft.world.item.ItemStack stack,
                net.minecraft.world.entity.LivingEntity livingEntity, com.mojang.blaze3d.vertex.PoseStack matrices, net.minecraft.client.model.EntityModel<M> model,
                net.minecraft.client.renderer.MultiBufferSource buffers, int light);
        }
    """

    private val slimAccessor = """
        package example;
        @org.spongepowered.asm.mixin.Mixin(net.minecraft.client.model.PlayerModel.class)
        public interface SlimAccessor {
            @org.spongepowered.asm.mixin.gen.Accessor("slim")
            boolean example${'$'}getSlim();
        }
    """

    /** A curio renderer that also draws in first person, reading [read] of the player model it is handed. */
    private fun gloveRenderer(read: String = "ModelPart playerArm = arm == HumanoidArm.RIGHT ? playerModel.rightArm : playerModel.leftArm;") = """
        package example;
        import com.mojang.blaze3d.vertex.PoseStack;
        import net.minecraft.client.model.EntityModel;
        import net.minecraft.client.model.PlayerModel;
        import net.minecraft.client.model.geom.ModelPart;
        import net.minecraft.client.player.AbstractClientPlayer;
        import net.minecraft.client.renderer.MultiBufferSource;
        import net.minecraft.client.renderer.entity.RenderLayerParent;
        import net.minecraft.world.entity.HumanoidArm;
        import net.minecraft.world.entity.LivingEntity;
        import net.minecraft.world.item.ItemStack;
        import top.theillusivec4.curios.api.SlotContext;
        import top.theillusivec4.curios.api.client.ICurioRenderer;
        public class GloveRenderer implements ICurioRenderer, FirstPersonRendering {
            @Override
            public <T extends LivingEntity, M extends EntityModel<T>> void render(ItemStack stack, SlotContext slotContext, PoseStack poseStack,
                RenderLayerParent<T, M> renderLayerParent, MultiBufferSource buffer, int light, float limbSwing, float limbSwingAmount,
                float partialTicks, float ageInTicks, float netHeadYaw, float headPitch) {
            }
            @Override
            public <M extends LivingEntity> void renderOnFirstPerson(HumanoidArm arm, ItemStack stack, LivingEntity livingEntity, PoseStack matrices,
                EntityModel<M> model, MultiBufferSource buffers, int light) {
                if (livingEntity instanceof AbstractClientPlayer player && model instanceof PlayerModel<M> playerModel) {
                    this.renderFirstPerson(stack, matrices, buffers, light, player, playerModel, arm);
                }
            }
            public void renderFirstPerson(ItemStack stack, PoseStack poseStack, MultiBufferSource buffer, int light, AbstractClientPlayer player,
                PlayerModel<?> playerModel, HumanoidArm arm) {
                $read
                boolean slim = ((SlimAccessor) playerModel).example${'$'}getSlim();
            }
        }
    """

    /** A mixin drawing first-person accessories after the 1.21.1 arm; [extra] goes after the original call. */
    private fun handMixin(extra: String = "") = """
        package example;
        import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
        import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
        import com.mojang.blaze3d.vertex.PoseStack;
        import net.minecraft.client.model.PlayerModel;
        import net.minecraft.client.model.geom.ModelPart;
        import net.minecraft.client.player.AbstractClientPlayer;
        import net.minecraft.client.renderer.MultiBufferSource;
        import net.minecraft.client.renderer.entity.player.PlayerRenderer;
        import net.minecraft.world.entity.HumanoidArm;
        import net.minecraft.world.item.ItemStack;
        import org.spongepowered.asm.mixin.Mixin;
        import org.spongepowered.asm.mixin.Shadow;
        import org.spongepowered.asm.mixin.Unique;
        import org.spongepowered.asm.mixin.injection.At;
        import org.spongepowered.asm.mixin.injection.Inject;
        import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
        import top.theillusivec4.curios.api.client.CuriosRendererRegistry;
        @Mixin(PlayerRenderer.class)
        public abstract class HandMixin {
            @Unique
            private static HumanoidArm currentArm = null;
            @Inject(method = "renderRightHand", at = @At("HEAD"))
            private void right(PoseStack poseStack, MultiBufferSource buffer, int combinedLight, AbstractClientPlayer player, CallbackInfo ci) {
                currentArm = HumanoidArm.RIGHT;
            }
            @Inject(method = "renderLeftHand", at = @At("HEAD"))
            private void left(PoseStack poseStack, MultiBufferSource buffer, int combinedLight, AbstractClientPlayer player, CallbackInfo ci) {
                currentArm = HumanoidArm.LEFT;
            }
            @WrapMethod(method = "renderHand(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/client/player/AbstractClientPlayer;Lnet/minecraft/client/model/geom/ModelPart;Lnet/minecraft/client/model/geom/ModelPart;)V")
            private void renderHand(PoseStack poseStack, MultiBufferSource buffer, int combinedLight, AbstractClientPlayer player, ModelPart rendererArm,
                ModelPart rendererArmwear, Operation<Void> original) {
                PlayerModel<AbstractClientPlayer> playerModel = ((PlayerRenderer) (Object) this).getModel();
                original.call(poseStack, buffer, combinedLight, player, rendererArm, rendererArmwear);
                $extra
                if (currentArm != null) {
                    ItemStack itemStack = new ItemStack();
                    CuriosRendererRegistry.getRenderer(itemStack.getItem()).ifPresent((renderer) -> {
                        if (renderer instanceof FirstPersonRendering firstPersonRendering) {
                            poseStack.pushPose();
                            firstPersonRendering.renderOnFirstPerson(currentArm, itemStack, player, poseStack, playerModel, buffer, combinedLight);
                            poseStack.popPose();
                        }
                    });
                }
                currentArm = null;
            }
            @Shadow
            public abstract void render(AbstractClientPlayer entity, float entityYaw, float partialTicks, PoseStack poseStack, MultiBufferSource buffer, int packedLight);
        }
    """

    @Test fun `first-person hand mixins move onto the 26_1_2 hand path with their own logic`() {
        val (root, apiRoot) = curiosFixture("first-person", mapOf("FirstPersonRendering.java" to firstPersonRendering, "SlimAccessor.java" to slimAccessor,
            "GloveRenderer.java" to gloveRenderer(), "HandMixin.java" to handMixin()))
        firstPersonApi(apiRoot)
        val result = runCurios(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.client.entity"
        val mixin = root.resolve("src/main/java/example/HandMixin.java").readText()
        assertTrue(mixin.contains("@Mixin(net.minecraft.client.renderer.entity.player.AvatarRenderer.class)"), mixin)
        assertTrue(mixin.contains("@Inject(method = \"renderRightHand(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;" +
            "ILnet/minecraft/resources/Identifier;ZLnet/minecraft/client/player/AbstractClientPlayer;)V\", at = @At(\"HEAD\"))"), mixin)
        assertTrue(mixin.contains("private void left(PoseStack poseStack, net.minecraft.client.renderer.SubmitNodeCollector buffer, int combinedLight, " +
            "net.minecraft.resources.Identifier modporter\$skinTexture, boolean modporter\$hasSleeve, AbstractClientPlayer player, CallbackInfo ci)"), mixin)
        assertTrue(mixin.contains("@WrapMethod(method = \"renderHand(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;" +
            "ILnet/minecraft/resources/Identifier;Lnet/minecraft/client/model/geom/ModelPart;Z)V\")"), mixin)
        assertTrue(mixin.contains("net.minecraft.client.player.AbstractClientPlayer player = $pkg.LegacyVanillaLayers.firstPersonPlayer();"), mixin)
        assertTrue(mixin.contains("net.minecraft.client.renderer.MultiBufferSource buffer = $pkg.LegacyVanillaLayers.firstPersonBuffers();"), mixin)
        assertTrue(mixin.contains("$pkg.LegacyPlayerModel<AbstractClientPlayer> playerModel = $pkg.LegacyVanillaLayers.firstPersonModel(" +
            "(net.minecraft.client.renderer.entity.player.AvatarRenderer<net.minecraft.client.player.AbstractClientPlayer>) (Object) this);"), mixin)
        assertTrue(mixin.contains("original.call(poseStack, modporter\$collector, combinedLight, modporter\$skinTexture, rendererArm, modporter\$hasSleeve);"), mixin)
        assertTrue(mixin.contains("$pkg.LegacyCuriosRendererRegistry.getRenderer(itemStack.getItem())"), mixin)
        assertFalse(mixin.contains("@Shadow") || mixin.contains("import net.minecraft.client.renderer.entity.player.PlayerRenderer;") ||
            mixin.contains("import net.minecraft.client.model.PlayerModel;") || mixin.contains("top.theillusivec4.curios.api.client"), mixin)
        val generated = root.resolve("src/main/java").toFile().walk().filter { it.name == "LegacyFirstPersonHands.java" }.toList()
        assertEquals(1, generated.size, "generated first-person mixin")
        assertTrue(generated.single().readText().contains("LegacyVanillaLayers.openFirstPersonHand(player, collector);"))
        val layers = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity/LegacyVanillaLayers.java").readText()
        assertTrue(layers.contains("public static void viewFirstPerson(AvatarRenderer<AbstractClientPlayer> renderer)"), layers)
        assertTrue(result.notes.any { it.section == "First-person hand mixins" && "retargeted to 26.1.2 AvatarRenderer" in it.text }, result.notes.joinToString())
        // The sleeve part read outside the original call, and a model read beyond the mirrored parts, fail closed.
        val (sleeveRoot, sleeveApi) = curiosFixture("first-person-sleeve", mapOf("FirstPersonRendering.java" to firstPersonRendering,
            "SlimAccessor.java" to slimAccessor, "GloveRenderer.java" to gloveRenderer(), "HandMixin.java" to handMixin("rendererArmwear.xRot = 0.0F;")))
        firstPersonApi(sleeveApi)
        val sleeve = runCurios(sleeveRoot, sleeveApi).errors.joinToString()
        assertTrue(sleeve.contains("reads the 1.21.1 rendererArmwear part"), sleeve)
        val (poseRoot, poseApi) = curiosFixture("first-person-pose", mapOf("FirstPersonRendering.java" to firstPersonRendering,
            "SlimAccessor.java" to slimAccessor, "GloveRenderer.java" to gloveRenderer("Object pose = playerModel.rightArmPose;"), "HandMixin.java" to handMixin()))
        firstPersonApi(poseApi)
        val pose = runCurios(poseRoot, poseApi).errors.joinToString()
        assertTrue(pose.contains("read other than for its mirrored parts"), pose)
    }

    /** The 1.21.1 NeoForge render events. */
    private fun renderEventApi(apiRoot: Path) {
        put(apiRoot, "net/neoforged/bus/api/SubscribeEvent.java", "package net.neoforged.bus.api; public @interface SubscribeEvent {}")
        put(apiRoot, "net/minecraft/world/entity/player/Player.java", "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.LivingEntity {}")
        put(apiRoot, "net/neoforged/neoforge/client/event/RenderLivingEvent.java", """
            package net.neoforged.neoforge.client.event;
            public abstract class RenderLivingEvent<T extends net.minecraft.world.entity.LivingEntity, M extends net.minecraft.client.model.EntityModel<T>> {
                public T getEntity() { return null; }
                public net.minecraft.client.renderer.entity.LivingEntityRenderer<T, M> getRenderer() { return null; }
                public float getPartialTick() { return 0; }
                public com.mojang.blaze3d.vertex.PoseStack getPoseStack() { return null; }
                public net.minecraft.client.renderer.MultiBufferSource getMultiBufferSource() { return null; }
                public int getPackedLight() { return 0; }
                public boolean isCanceled() { return false; }
                public void setCanceled(boolean canceled) {}
                public static class Pre<T extends net.minecraft.world.entity.LivingEntity, M extends net.minecraft.client.model.EntityModel<T>> extends RenderLivingEvent<T, M> {}
                public static class Post<T extends net.minecraft.world.entity.LivingEntity, M extends net.minecraft.client.model.EntityModel<T>> extends RenderLivingEvent<T, M> {}
            }
        """)
        put(apiRoot, "net/neoforged/neoforge/client/event/RenderPlayerEvent.java", """
            package net.neoforged.neoforge.client.event;
            public abstract class RenderPlayerEvent extends RenderLivingEvent<net.minecraft.world.entity.player.Player,
                net.minecraft.client.model.PlayerModel<net.minecraft.world.entity.player.Player>> {
                public static class Pre extends RenderPlayerEvent {}
                public static class Post extends RenderPlayerEvent {}
            }
        """)
    }

    private fun renderListeners(extra: String = "") = """
        package example;
        import net.minecraft.world.entity.player.Player;
        import net.neoforged.bus.api.SubscribeEvent;
        import net.neoforged.neoforge.client.event.RenderLivingEvent;
        import net.neoforged.neoforge.client.event.RenderPlayerEvent;
        public class Listeners {
            @SubscribeEvent
            public static void hidePlayer(RenderPlayerEvent.Pre event) {
                Player player = event.getEntity();
                if (!event.isCanceled() && player.tickCount > 5) {
                    event.setCanceled(true);
                }
            }
            @SubscribeEvent
            public static void living(RenderLivingEvent.Pre<?, ?> event) {
                int age = event.getEntity().tickCount;
                float partialTick = event.getPartialTick();
                $extra
            }
        }
    """

    @Test fun `render event listeners run on the 26_1_2 events for the entities 1_21_1 posted them for`() {
        val (root, apiRoot) = fixture("render-events", mapOf("Listeners.java" to renderListeners()))
        renderEventApi(apiRoot)
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.client.entity"
        val listeners = root.resolve("src/main/java/example/Listeners.java").readText()
        assertTrue(listeners.contains("Player player = $pkg.LegacyRenderEvents.entity(event);"), listeners)
        assertTrue(listeners.contains("int age = $pkg.LegacyRenderEvents.entity(event).tickCount;"), listeners)
        assertTrue(listeners.contains("public static void living(RenderLivingEvent.Pre<?, ?, ?> event)"), listeners)
        assertTrue(listeners.contains("public static void hidePlayer(RenderPlayerEvent.Pre event)"), listeners)
        assertEquals(2, Regex(Regex.escape("if (!$pkg.LegacyRenderEvents.legacy(event))") + "\\s*return;").findAll(listeners).count(), listeners)
        val helper = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity/LegacyRenderEvents.java")
        assertTrue(helper.exists() && helper.readText().contains("EntityType.MANNEQUIN"))
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity/LegacyVanillaLayers.java").exists())
        assertTrue(result.notes.any { it.section == "Render event listeners" && "players only" in it.text }, result.notes.joinToString())
        // Buffers and light: legacy buffers of the event's collector for the body, the state's light.
        val (drawRoot, drawApi) = fixture("render-events-buffers", mapOf("Listeners.java" to renderListeners(
            "Object buffers = event.getMultiBufferSource(); int light = event.getPackedLight(); if (light == 0) return;")))
        renderEventApi(drawApi)
        val draw = run(drawRoot, drawApi)
        assertTrue(draw.errors.isEmpty(), draw.errors.joinToString())
        val drawn = drawRoot.resolve("src/main/java/example/Listeners.java").readText()
        assertTrue(drawn.contains("try ($pkg.LegacyRenderEvents.Body modporter\$body = $pkg.LegacyRenderEvents.open(event)) {"), drawn)
        assertTrue(drawn.contains("Object buffers = modporter\$body.buffers();") && drawn.contains("int light = $pkg.LegacyRenderEvents.light(event);"), drawn)
        // The 1.21.1 renderer of the event has no transport.
        val (refusedRoot, refusedApi) = fixture("render-events-renderer", mapOf("Listeners.java" to renderListeners("Object renderer = event.getRenderer();")))
        renderEventApi(refusedApi)
        val refused = run(refusedRoot, refusedApi).errors.joinToString()
        assertTrue(refused.contains("render event member getRenderer"), refused)

        // Head/hat visibility reads on Pre via getRenderer().getModel() instanceof HeadedModel / HumanoidModel<?> reuse LegacyRenderEvents.modelForVisibility.
        val visBody = """
            if (event.getRenderer().getModel() instanceof net.minecraft.client.model.HeadedModel headed) {
                headed.getHead().visible = false;
                if (event.getRenderer().getModel() instanceof net.minecraft.client.model.HumanoidModel<?> humanoid) {
                    humanoid.hat.visible = false;
                }
            }
        """.trimIndent()
        val (visRoot, visApi) = fixture("render-events-visibility", mapOf("Listeners.java" to renderListeners(visBody)))
        renderEventApi(visApi)
        put(visApi, "net/minecraft/client/model/HeadedModel.java", """
            package net.minecraft.client.model;
            public interface HeadedModel { net.minecraft.client.model.geom.ModelPart getHead(); }
        """)
        put(visApi, "net/minecraft/client/model/HumanoidModel.java", """
            package net.minecraft.client.model;
            public class HumanoidModel<T extends net.minecraft.world.entity.LivingEntity> extends EntityModel<T> implements HeadedModel {
                public net.minecraft.client.model.geom.ModelPart head = new net.minecraft.client.model.geom.ModelPart();
                public net.minecraft.client.model.geom.ModelPart hat = new net.minecraft.client.model.geom.ModelPart();
                public net.minecraft.client.model.geom.ModelPart getHead() { return head; }
            }
        """)
        val visResult = run(visRoot, visApi)
        assertTrue(visResult.errors.isEmpty(), visResult.errors.joinToString())
        val visOut = visRoot.resolve("src/main/java/example/Listeners.java").readText()
        assertTrue(visOut.contains("$pkg.LegacyRenderEvents.modelForVisibility(event) instanceof net.minecraft.client.model.HeadedModel headed"), visOut)
        assertTrue(visOut.contains("$pkg.LegacyRenderEvents.modelForVisibility(event) instanceof $pkg.LegacyHumanoidModel<?> humanoid"), visOut)
        val visMixin = visRoot.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyModelVisibility.java")
        assertTrue(visMixin.exists() && visMixin.readText().contains("@Mixin(ModelFeatureRenderer.class)"), visMixin.toString())
        val visHelper = visRoot.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity/LegacyRenderEvents.java").readText()
        assertTrue(visHelper.contains("existing.targetModel() == model") && visHelper.contains("restoreLegacyVisibility"), visHelper)
    }

    private fun renderBodies(extra: String = "") = """
        package example;
        import net.minecraft.client.renderer.MultiBufferSource;
        import net.minecraft.client.renderer.entity.LivingEntityRenderer;
        import net.minecraft.world.entity.LivingEntity;
        import net.minecraft.world.entity.player.Player;
        import net.neoforged.bus.api.SubscribeEvent;
        import net.neoforged.neoforge.client.event.RenderArmEvent;
        import net.neoforged.neoforge.client.event.RenderLivingEvent;
        import net.neoforged.neoforge.client.event.RenderPlayerEvent;
        public class Bodies {
            static LivingEntityRenderer<LivingEntity, ?> transformed;
            static net.minecraft.client.renderer.entity.EntityRenderDispatcher dispatcher;
            static Object kept;
            static void consume(Object value) {}
            @SubscribeEvent
            public static <T extends LivingEntity, M extends net.minecraft.client.model.EntityModel<T>> void typed(RenderLivingEvent.Pre<T, M> event) {
                consume(event.getEntity());
            }
            @SubscribeEvent
            public static void transform(RenderPlayerEvent.Pre event) {
                Player player = event.getEntity();
                if (event.isCanceled()) return;
                event.setCanceled(true);
                transformed.render(player, 0.0F, event.getPartialTick(), event.getPoseStack(), event.getMultiBufferSource(), event.getPackedLight());
                dispatcher.render(player, 0.0, 1.0, 0.0, 0.0F, event.getPartialTick(), event.getPoseStack(), event.getMultiBufferSource(), event.getPackedLight());
                if (event instanceof RenderPlayerEvent.Pre) consume(event.getPoseStack());
            }
            @SubscribeEvent
            public static void arm(RenderArmEvent event) {
                MultiBufferSource buffers = event.getMultiBufferSource();
                consume(buffers);
                event.setCanceled(true);
            }
            $extra
        }
    """

    @Test fun `render event bodies keep their own type tests drop event-only type parameters and draw into legacy buffers`() {
        fun port(name: String, source: String): Pair<Path, com.modporter.core.pipeline.PassResult> {
            val (root, apiRoot) = fixture(name, mapOf("Bodies.java" to source))
            renderEventApi(apiRoot)
            put(apiRoot, "net/neoforged/neoforge/client/event/RenderArmEvent.java", """
                package net.neoforged.neoforge.client.event;
                public class RenderArmEvent {
                    public com.mojang.blaze3d.vertex.PoseStack getPoseStack() { return null; }
                    public net.minecraft.client.renderer.MultiBufferSource getMultiBufferSource() { return null; }
                    public int getPackedLight() { return 0; }
                    public boolean isCanceled() { return false; }
                    public void setCanceled(boolean canceled) {}
                }
            """)
            return root to run(root, apiRoot)
        }
        val (root, result) = port("render-bodies", renderBodies())
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.client.entity"
        val bodies = root.resolve("src/main/java/example/Bodies.java").readText()
        assertTrue(bodies.contains("public static void typed(RenderLivingEvent.Pre<?, ?, ?> event)") && !bodies.contains("<T extends LivingEntity"), bodies)
        assertTrue(bodies.contains("try ($pkg.LegacyRenderEvents.Body modporter\$body = $pkg.LegacyRenderEvents.open(event)) {"), bodies)
        assertTrue(bodies.contains("$pkg.LegacyRenderEvents.render(transformed, player, 0.0F, event.getPartialTick(), event.getPoseStack(), " +
            "modporter\$body.buffers(), $pkg.LegacyRenderEvents.light(event));"), bodies)
        assertTrue(bodies.contains("$pkg.LegacyEntityDispatcher.render(dispatcher, player, 0.0, 1.0, 0.0, 0.0F, event.getPartialTick(), event.getPoseStack(), " +
            "modporter\$body.buffers(), $pkg.LegacyRenderEvents.light(event));"), bodies)
        assertTrue(bodies.contains("if (event instanceof RenderPlayerEvent.Pre)"), bodies)
        assertTrue(bodies.contains("try ($pkg.LegacyRenderEvents.FirstPerson modporter\$body = $pkg.LegacyRenderEvents.open(event)) {") &&
            bodies.contains("MultiBufferSource buffers = modporter\$body.buffers();"), bodies)
        val mixins = root.resolve("src/main/java/com/modporter/generated/example/v2612/mixin")
        assertTrue(mixins.resolve("LegacyLivingSubmitCamera.java").exists(), "living submit camera")
        val avatar = mixins.resolve("LegacyAvatarSubmitCamera.java")
        assertTrue(avatar.exists() && avatar.readText().contains("@Mixin(AvatarRenderer.class)") && avatar.readText().contains("import $pkg.LegacySubmissions;"),
            avatar.toString())
        val helper = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity/LegacyRenderEvents.java").readText()
        assertTrue(helper.contains("LegacySubmissions.livingCamera()") && helper.contains("public static FirstPerson open(RenderArmEvent event)"), helper)
        assertTrue(result.notes.any { it.section == "Legacy renderer values" && "LegacyRenderEvents" !in it.text && "legacy renderer's own 1.21.1 render" in it.text },
            result.notes.joinToString { it.text })

        // A type parameter used beyond the event's arguments stays (its entity is the helper's inferred type).
        val (keptRoot, kept) = port("render-bodies-kept", renderBodies("@SubscribeEvent public static <T extends LivingEntity, M extends " +
            "net.minecraft.client.model.EntityModel<T>> void kept(RenderLivingEvent.Post<T, M> event) { T entity = event.getEntity(); consume(entity); }"))
        assertTrue(kept.errors.isEmpty(), kept.errors.joinToString())
        val keptOut = keptRoot.resolve("src/main/java/example/Bodies.java").readText()
        assertTrue(keptOut.contains("public static <T extends LivingEntity> void kept(RenderLivingEvent.Post<?, ?, ?> event)") &&
            keptOut.contains("T entity = $pkg.LegacyRenderEvents.entity(event);"), keptOut)
        // Buffers that may escape the body, and first-person buffers outside a listener, have no transport.
        val (_, escape) = port("render-bodies-escape", renderBodies("@SubscribeEvent public static void escape(RenderLivingEvent.Post<?, ?> event) { kept = event.getMultiBufferSource(); }"))
        assertTrue(escape.errors.any { it.contains("buffers of escape may escape the listener body") }, escape.errors.joinToString())
        val (_, helperUse) = port("render-bodies-helper", renderBodies("static void helper(RenderArmEvent event, int x) { consume(event.getMultiBufferSource()); }"))
        assertTrue(helperUse.errors.any { it.contains("RenderArmEvent#getMultiBufferSource has a 26.1.2 transport only in a one-parameter listener body") },
            helperUse.errors.joinToString())
    }

    @Test fun `a project renderer lookup on AddLayers holds the legacy renderer the project registers`() {
        fun setup(registration: String) = """
            package example;
            import java.util.HashMap;
            import java.util.Map;
            import net.minecraft.client.renderer.entity.LivingEntityRenderer;
            import net.minecraft.world.entity.LivingEntity;
            import net.neoforged.neoforge.client.event.EntityRenderersEvent;
            public class Setup {
                public static final Map<String, LivingEntityRenderer<LivingEntity, ?>> MORE = new HashMap<>();
                public static void register(EntityRenderersEvent.RegisterRenderers event) { $registration }
                public static void layers(EntityRenderersEvent.AddLayers event) { MORE.put("golem", event.getRenderer(Types.GOLEM)); }
            }
        """
        fun port(name: String, registration: String): Pair<Path, com.modporter.core.pipeline.PassResult> {
            val (root, apiRoot) = fixture(name, mapOf("OrbModel.java" to model, "GolemRenderer.java" to mob, "Setup.java" to setup(registration),
                "Types.java" to "package example; public class Types { public static final net.minecraft.world.entity.EntityType<Golem> GOLEM = null; }"))
            put(apiRoot, "net/minecraft/world/entity/EntityType.java", "package net.minecraft.world.entity; public class EntityType<T extends Entity> {}")
            put(apiRoot, "net/neoforged/neoforge/client/event/EntityRenderersEvent.java", """
                package net.neoforged.neoforge.client.event;
                public abstract class EntityRenderersEvent {
                    public static class RegisterRenderers extends EntityRenderersEvent {
                        public <T extends net.minecraft.world.entity.Entity> void registerEntityRenderer(net.minecraft.world.entity.EntityType<? extends T> type,
                            net.minecraft.client.renderer.entity.EntityRendererProvider<T> provider) {}
                    }
                    public static class AddLayers extends EntityRenderersEvent {
                        public <T extends net.minecraft.world.entity.Entity, R extends net.minecraft.client.renderer.entity.EntityRenderer<T>> R getRenderer(
                            net.minecraft.world.entity.EntityType<? extends T> type) { return null; }
                    }
                }
            """)
            put(apiRoot, "net/minecraft/client/renderer/entity/EntityRendererProvider.java", """
                package net.minecraft.client.renderer.entity;
                public interface EntityRendererProvider<T extends net.minecraft.world.entity.Entity> {
                    EntityRenderer<T> create(Context context);
                    class Context { public net.minecraft.client.model.geom.ModelPart bakeLayer(net.minecraft.client.model.geom.ModelLayerLocation layer) { return null; } }
                }
            """)
            return root to run(root, apiRoot)
        }
        val (root, result) = port("renderer-lookup", "event.registerEntityRenderer(Types.GOLEM, GolemRenderer::new);")
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val setup = root.resolve("src/main/java/example/Setup.java").readText()
        assertTrue(setup.contains("MORE.put(\"golem\", event.getRenderer(Types.GOLEM));"), setup)
        assertTrue(result.notes.any { it.section == "Legacy renderer values" && "answers `GolemRenderer`" in it.text }, result.notes.joinToString { it.text })
        // No registration of a project renderer for that type proves the value a legacy renderer.
        val (_, missing) = port("renderer-lookup-missing", "")
        assertTrue(missing.errors.any { it.contains("AddLayers#getRenderer(Types.GOLEM) answers the renderer registered for that type") }, missing.errors.joinToString())
    }

    /** A library builder holding an entity renderer factory, as Registrate's EntityBuilder does; [extra] goes into its body. */
    private fun entityRendererBuilder(extra: String = "") = """
        package example;
        import java.util.function.Function;
        import java.util.function.Supplier;
        import net.minecraft.client.renderer.entity.EntityRenderer;
        import net.minecraft.client.renderer.entity.EntityRendererProvider;
        public class EntityRendererBuilder<T extends net.minecraft.world.entity.Entity> {
            /** The renderer factory. */
            private Supplier<Function<EntityRendererProvider.Context, EntityRenderer<? super T>>> renderer;
            public EntityRendererBuilder<T> renderer(Supplier<Function<EntityRendererProvider.Context, EntityRenderer<? super T>>> renderer) {
                this.renderer = renderer;
                return this;
            }
            $extra
        }
    """

    @Test fun `entity renderer factory values of a library builder take any 26_1_2 renderer of their entity`() {
        val (root, apiRoot) = fixture("renderer-factory", mapOf("EntityRendererBuilder.java" to entityRendererBuilder(), "Registrations.java" to """
            package example;
            public class Registrations {
                static void register(EntityRendererBuilder<TestPig> builder) {
                    builder.renderer(() -> net.minecraft.client.renderer.entity.PigRenderer::new);
                }
            }
            class TestPig extends net.minecraft.world.entity.animal.Pig {}
        """))
        put(apiRoot, "net/minecraft/world/entity/animal/Pig.java", "package net.minecraft.world.entity.animal; public class Pig extends net.minecraft.world.entity.Mob {}")
        put(apiRoot, "net/minecraft/client/renderer/entity/PigRenderer.java", """
            package net.minecraft.client.renderer.entity;
            public class PigRenderer extends MobRenderer<net.minecraft.world.entity.animal.Pig, net.minecraft.client.model.PigModel<net.minecraft.world.entity.animal.Pig>> {
                public PigRenderer(EntityRendererProvider.Context context) { super(context, null, 0.7F); }
                public net.minecraft.resources.ResourceLocation getTextureLocation(net.minecraft.world.entity.animal.Pig pig) { return null; }
            }
        """)
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val builder = root.resolve("src/main/java/example/EntityRendererBuilder.java").readText()
        assertTrue(builder.contains("private Supplier<Function<EntityRendererProvider.Context, net.minecraft.client.renderer.entity.EntityRenderer<? super T, ?>>> renderer;"), builder)
        assertTrue(builder.contains("renderer(Supplier<Function<EntityRendererProvider.Context, net.minecraft.client.renderer.entity.EntityRenderer<? super T, ?>>> renderer)"), builder)
        assertTrue(builder.contains("/** The renderer factory. */"), builder)
        val registrations = root.resolve("src/main/java/example/Registrations.java").readText()
        assertTrue(registrations.contains("builder.renderer(() -> net.minecraft.client.renderer.entity.PigRenderer::new);"), registrations)
        assertTrue(result.notes.any { it.section == "Renderer factory values" }, result.notes.joinToString())
        // A 1.21.1 renderer member called on a factory's renderer has no 26.1.2 counterpart.
        val (refusedRoot, refusedApi) = fixture("renderer-factory-call", mapOf("EntityRendererBuilder.java" to entityRendererBuilder(
            "void draw(EntityRendererProvider.Context context, T entity) { EntityRenderer<? super T> made = renderer.get().apply(context); " +
                "made.render(entity, 0.0F, 0.0F, null, null, 0); }")))
        val refused = run(refusedRoot, refusedApi).errors.joinToString()
        assertTrue(refused.contains("EntityRenderer member called on a renderer value of a factory unit"), refused)
    }

    @Test fun `Curios client sites without an exact Curios 15 transport fail closed`() {
        fun failure(name: String, version: String?, files: Map<String, String>): String {
            val (root, apiRoot) = curiosFixture(name, mapOf("PendantModel.java" to pendantModel, "PendantRenderer.java" to pendantRenderer) + files)
            val result = runCurios(root, apiRoot, version)
            assertTrue(result.errors.isNotEmpty(), name)
            return result.errors.joinToString()
        }
        val bridge = mapOf("AccessoryLayer.java" to accessoryLayer(), "Renderers.java" to curioRenderers())
        val unresolved = failure("curios-no-module", null, bridge)
        assertTrue(unresolved.contains("Curios client API without a contract") && unresolved.contains("has no top.theillusivec4.curios:curios-neoforge"), unresolved)
        val version = failure("curios-other-version", "9.1.0+1.21.1", bridge)
        assertTrue(version.contains("derived from top.theillusivec4.curios:curios-neoforge 9.2.3+1.21.1"), version)
        val superRender = failure("curios-super-render", "9.2.3+1.21.1", mapOf("AccessoryLayer.java" to accessoryLayer(
            "super.render(poseStack, buffer, light, entity, limbSwing, limbSwingAmount, partialTicks, ageInTicks, netHeadYaw, headPitch);"),
            "Renderers.java" to curioRenderers()))
        assertTrue(superRender.contains("calls the Curios 9.2.3 layer render"), superRender)
        val opaque = failure("curios-opaque", "9.2.3+1.21.1", mapOf("AccessoryLayer.java" to accessoryLayer(), "Renderers.java" to curioRenderers("EntityType.COW")))
        assertTrue(opaque.contains("hands its parent to curio renderers"), opaque)
        val load = failure("curios-load", "9.2.3+1.21.1", mapOf("Loader.java" to """
            package example;
            public class Loader { static void load() { top.theillusivec4.curios.api.client.CuriosRendererRegistry.load(); } }
        """))
        assertTrue(load.contains("No public 1.21.1 CuriosRendererRegistry member for project code"), load)
    }

    @Test fun `pure AddLayers forwarding wrapper is accepted without unproven callers and fails closed when called on an unregistered entity`() {
        fun addLayersApi(apiRoot: Path) {
            put(apiRoot, "net/minecraft/world/entity/EntityType.java", "package net.minecraft.world.entity; public class EntityType<T extends Entity> {}")
            put(apiRoot, "net/neoforged/neoforge/client/event/EntityRenderersEvent.java", """
                package net.neoforged.neoforge.client.event;
                public abstract class EntityRenderersEvent {
                    public static class AddLayers extends EntityRenderersEvent {
                        public <T extends net.minecraft.world.entity.Entity, R extends net.minecraft.client.renderer.entity.EntityRenderer<T>> R getRenderer(
                            net.minecraft.world.entity.EntityType<? extends T> type) { return null; }
                    }
                }
            """)
        }
        val wrapperSrc = """
            package example;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.EntityType;
            import net.neoforged.neoforge.client.event.EntityRenderersEvent;
            public record LayersWrapper(EntityRenderersEvent.AddLayers e) {
                public <T extends Entity, R extends EntityRenderer<T>> R getRenderer(EntityType<? extends T> entityType) {
                    return e.getRenderer(entityType);
                }
            }
        """
        val (root, apiRoot) = fixture("add-layers-wrapper", mapOf("LayersWrapper.java" to wrapperSrc))
        addLayersApi(apiRoot)
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())

        val callerSrc = """
            package example;
            import net.minecraft.world.entity.EntityType;
            public class Caller {
                static final EntityType<Golem> UNKNOWN = null;
                static Object bad(LayersWrapper w) { return w.getRenderer(UNKNOWN); }
            }
        """
        val (badRoot, badApi) = fixture("add-layers-wrapper-called", mapOf("LayersWrapper.java" to wrapperSrc, "Caller.java" to callerSrc))
        addLayersApi(badApi)
        val failed = run(badRoot, badApi)
        assertTrue(failed.errors.any { it.contains("AddLayers#getRenderer") }, failed.errors.joinToString())
    }

    @Test fun `pure RenderLivingEvent and RenderPlayerEvent wrapper classes transport with paired class literals and fail closed on stray literals`() {
        fun wrapperApi(apiRoot: Path) {
            renderEventApi(apiRoot)
            put(apiRoot, "net/minecraft/client/renderer/entity/player/PlayerRenderer.java", """
                package net.minecraft.client.renderer.entity.player;
                public class PlayerRenderer extends net.minecraft.client.renderer.entity.LivingEntityRenderer<net.minecraft.world.entity.player.Player,
                    net.minecraft.client.model.PlayerModel<net.minecraft.world.entity.player.Player>> {}
            """)
            put(apiRoot, "net/neoforged/neoforge/client/event/RenderPlayerEvent.java", """
                package net.neoforged.neoforge.client.event;
                public abstract class RenderPlayerEvent extends RenderLivingEvent<net.minecraft.world.entity.player.Player,
                    net.minecraft.client.model.PlayerModel<net.minecraft.world.entity.player.Player>> {
                    public net.minecraft.client.renderer.entity.player.PlayerRenderer getRenderer() { return null; }
                    public static class Pre extends RenderPlayerEvent {}
                    public static class Post extends RenderPlayerEvent {}
                }
            """)
        }
        val files = mapOf(
            "PlayerEventApi.java" to """
                package example;
                import net.minecraft.client.renderer.entity.player.PlayerRenderer;
                public interface PlayerEventApi {
                    PlayerRenderer getRenderer();
                }
            """,
            "LivingWrapper.java" to """
                package example;
                import com.mojang.blaze3d.vertex.PoseStack;
                import net.minecraft.client.renderer.MultiBufferSource;
                import net.minecraft.world.entity.LivingEntity;
                import net.neoforged.neoforge.client.event.RenderLivingEvent;
                public class LivingWrapper {
                    private final RenderLivingEvent<?, ?> e;
                    public LivingWrapper(RenderLivingEvent<?, ?> e) { this.e = e; }
                    public LivingEntity getEntity() { return e.getEntity(); }
                    public PoseStack getPoseStack() { return e.getPoseStack(); }
                    public MultiBufferSource getMultiBufferSource() { return e.getMultiBufferSource(); }
                    public int getPackedLight() { return e.getPackedLight(); }
                    public void setCanceled(boolean canceled) { e.setCanceled(canceled); }
                    public static class Pre extends LivingWrapper { public Pre(RenderLivingEvent.Pre<?, ?> e) { super(e); } }
                    public static class Post extends LivingWrapper { public Post(RenderLivingEvent.Post<?, ?> e) { super(e); } }
                }
            """,
            "PlayerWrapper.java" to """
                package example;
                import net.minecraft.client.renderer.entity.player.PlayerRenderer;
                import net.minecraft.world.entity.player.Player;
                import net.neoforged.neoforge.client.event.RenderPlayerEvent;
                public class PlayerWrapper implements PlayerEventApi {
                    private final RenderPlayerEvent e;
                    public PlayerWrapper(RenderPlayerEvent e) { this.e = e; }
                    public Player getEntity() { return e.getEntity(); }
                    @Override public PlayerRenderer getRenderer() { return e.getRenderer(); }
                    public static class Pre extends PlayerWrapper { public Pre(RenderPlayerEvent.Pre e) { super(e); } }
                }
            """,
            "Registrar.java" to """
                package example;
                import java.util.function.Function;
                import net.neoforged.neoforge.client.event.RenderLivingEvent;
                import net.neoforged.neoforge.client.event.RenderPlayerEvent;
                public class Registrar {
                    static <E, W> void map(Class<E> cls, Function<E, W> ctor) {}
                    static void init() {
                        map(RenderLivingEvent.Pre.class, LivingWrapper.Pre::new);
                        map(RenderLivingEvent.Post.class, LivingWrapper.Post::new);
                        map(RenderPlayerEvent.Pre.class, PlayerWrapper.Pre::new);
                    }
                }
            """
        )
        val (root, apiRoot) = fixture("render-event-wrappers", files)
        wrapperApi(apiRoot)
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val pkg = "com.modporter.generated.example.v2612.client.entity"
        val living = root.resolve("src/main/java/example/LivingWrapper.java").readText()
        assertTrue(living.contains("RenderLivingEvent<?, ?, ?> e;"), living)
        assertTrue(living.contains("public Pre(RenderLivingEvent.Pre<?, ?, ?> e)"), living)
        assertTrue(living.contains("return $pkg.LegacyRenderEvents.entity(e);"), living)
        assertTrue(living.contains("return $pkg.LegacyRenderEvents.light(e);"), living)
        assertTrue(living.contains("return $pkg.LegacyRenderEvents.wrapperBuffers(e);"), living)
        assertTrue(living.contains("e.setCanceled(canceled);"), living)
        val player = root.resolve("src/main/java/example/PlayerWrapper.java").readText()
        assertTrue(player.contains("net.minecraft.client.renderer.entity.player.AvatarRenderer<?> getRenderer()"), player)
        val iface = root.resolve("src/main/java/example/PlayerEventApi.java").readText()
        assertTrue(iface.contains("net.minecraft.client.renderer.entity.player.AvatarRenderer<?> getRenderer()"), iface)
        val helper = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity/LegacyRenderEvents.java").readText()
        assertTrue(helper.contains("wrapperBuffers("), helper)

        // Stray RenderLivingEvent.Post.class without a paired wrapper constructor ref still fails closed.
        val (badRoot, badApi) = fixture("render-event-stray-literal", mapOf(
            "Stray.java" to """
                package example;
                import net.neoforged.neoforge.client.event.RenderLivingEvent;
                public class Stray { static Class<?> c() { return RenderLivingEvent.Post.class; } }
            """
        ))
        wrapperApi(badApi)
        assertFalse(run(badRoot, badApi).errors.isEmpty())
    }

    @Test fun `wildcard type arguments inside method type parameter bounds project cleanly`() {
        val files = mapOf(
            "AddLayersApi.java" to """
                package example;
                import net.minecraft.client.model.EntityModel;
                import net.minecraft.client.renderer.entity.LivingEntityRenderer;
                import net.minecraft.world.entity.EntityType;
                import net.minecraft.world.entity.LivingEntity;
                public interface AddLayersApi {
                    <T extends LivingEntity, R extends LivingEntityRenderer<T, ? extends EntityModel<T>>> R getRenderer(EntityType<? extends T> entityType);
                }
            """,
            "AddLayersWrapper.java" to """
                package example;
                import net.minecraft.client.model.EntityModel;
                import net.minecraft.client.renderer.entity.LivingEntityRenderer;
                import net.minecraft.world.entity.EntityType;
                import net.minecraft.world.entity.LivingEntity;
                import net.neoforged.neoforge.client.event.EntityRenderersEvent;
                public record AddLayersWrapper(EntityRenderersEvent.AddLayers e) implements AddLayersApi {
                    @Override
                    public <T extends LivingEntity, R extends LivingEntityRenderer<T, ? extends EntityModel<T>>> R getRenderer(EntityType<? extends T> entityType) {
                        return e.getRenderer(entityType);
                    }
                }
            """
        )
        val (root, apiRoot) = fixture("wildcard-type-param-bound", files)
        put(apiRoot, "net/minecraft/client/renderer/entity/LivingEntityRenderer.java", """
            package net.minecraft.client.renderer.entity;
            public abstract class LivingEntityRenderer<T extends net.minecraft.world.entity.LivingEntity, M extends net.minecraft.client.model.EntityModel<T>>
                extends EntityRenderer<T> implements RenderLayerParent<T, M> {
                public LivingEntityRenderer(EntityRendererProvider.Context context, M model, float shadow) { super(context); }
            }
        """)
        put(apiRoot, "net/minecraft/world/entity/EntityType.java", "package net.minecraft.world.entity; public class EntityType<T> {}")
        put(apiRoot, "net/neoforged/neoforge/client/event/EntityRenderersEvent.java", """
            package net.neoforged.neoforge.client.event;
            public class EntityRenderersEvent {
                public static class AddLayers {
                    public <T extends net.minecraft.world.entity.LivingEntity, R extends net.minecraft.client.renderer.entity.LivingEntityRenderer<T, ? extends net.minecraft.client.model.EntityModel<T>>> R getRenderer(net.minecraft.world.entity.EntityType<? extends T> type) { return null; }
                }
            }
        """)
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val apiText = root.resolve("src/main/java/example/AddLayersApi.java").readText()
        val wrapperText = root.resolve("src/main/java/example/AddLayersWrapper.java").readText()
        assertTrue(apiText.contains("<T extends LivingEntity, R extends "), apiText)
        assertTrue(wrapperText.contains("<T extends LivingEntity, R extends "), wrapperText)
        assertTrue(apiText.contains("LegacyEntityModel<T>"), apiText)
        assertTrue(wrapperText.contains("LegacyEntityModel<T>"), wrapperText)
    }

    @Test fun `non-humanoid MobRenderer ItemInHandLayer and FallingBlockRenderer migrate to legacy templates`() {
        val files = mapOf(
            "ArmedMobRenderer.java" to """
                package example;
                import net.minecraft.client.model.HumanoidModel;
                import net.minecraft.client.renderer.entity.EntityRendererProvider;
                import net.minecraft.client.renderer.entity.MobRenderer;
                import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
                import net.minecraft.resources.ResourceLocation;
                public class ArmedMobRenderer extends MobRenderer<Golem, HumanoidModel<Golem>> {
                    public ArmedMobRenderer(EntityRendererProvider.Context context) {
                        super(context, new HumanoidModel<>(null), 0.5F);
                        this.addLayer(new ItemInHandLayer<>(this, context.getItemInHandRenderer()));
                    }
                    public ResourceLocation getTextureLocation(Golem golem) { return null; }
                }
            """,
            "CustomFallingRenderer.java" to """
                package example;
                import com.mojang.blaze3d.vertex.PoseStack;
                import net.minecraft.client.renderer.MultiBufferSource;
                import net.minecraft.client.renderer.entity.EntityRendererProvider;
                import net.minecraft.client.renderer.entity.FallingBlockRenderer;
                import net.minecraft.world.entity.item.FallingBlockEntity;
                public class CustomFallingRenderer extends FallingBlockRenderer {
                    public CustomFallingRenderer(EntityRendererProvider.Context context) { super(context); }
                    @Override
                    public void render(FallingBlockEntity entity, float yaw, float partialTicks, PoseStack pose, MultiBufferSource buffers, int light) {
                        super.render(entity, yaw, partialTicks, pose, buffers, light);
                    }
                }
            """
        )
        val (root, apiRoot) = fixture("item-in-hand-and-falling", files)
        put(apiRoot, "net/minecraft/client/model/ArmedModel.java", "package net.minecraft.client.model; public interface ArmedModel {}")
        put(apiRoot, "net/minecraft/client/model/HumanoidModel.java", """
            package net.minecraft.client.model;
            public class HumanoidModel<T> extends EntityModel<T> implements ArmedModel {
                public HumanoidModel(net.minecraft.client.model.geom.ModelPart root) {}
            }
        """)
        put(apiRoot, "net/minecraft/world/entity/item/FallingBlockEntity.java", "package net.minecraft.world.entity.item; public class FallingBlockEntity extends net.minecraft.world.entity.Entity {}")
        put(apiRoot, "net/minecraft/client/renderer/entity/FallingBlockRenderer.java", """
            package net.minecraft.client.renderer.entity;
            public class FallingBlockRenderer extends EntityRenderer<net.minecraft.world.entity.item.FallingBlockEntity> {
                public FallingBlockRenderer(EntityRendererProvider.Context context) { super(context); }
            }
        """)
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val armedOut = root.resolve("src/main/java/example/ArmedMobRenderer.java").readText()
        assertTrue(armedOut.contains("LegacyItemInHandLayer<>(this)"), armedOut)
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity/LegacyItemInHandLayer.java").toFile().exists())
        val fallingOut = root.resolve("src/main/java/example/CustomFallingRenderer.java").readText()
        assertTrue(fallingOut.contains("LegacyFallingBlockRenderer"), fallingOut)
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity/LegacyFallingBlockRenderer.java").toFile().exists())
    }

    @Test fun `bindNativeHumanoidCarriers excludes RenderLayer instanceof against legacy EntityModel while keeping plain carrier native`() {
        val files = mapOf(
            "PoseMixin.java" to """
                package example;
                import net.minecraft.client.model.HumanoidModel;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.injection.At;
                import org.spongepowered.asm.mixin.injection.Inject;
                import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                @Mixin(HumanoidModel.class)
                public abstract class PoseMixin {
                    @Inject(method = "poseRightArm", at = @At("HEAD"))
                    private void modporter${'$'}pose(Object entity, CallbackInfo ci) {
                        NativePoseHelper.adjust((HumanoidModel<?>) (Object) this);
                    }
                }
            """,
            "NativePoseHelper.java" to """
                package example;
                import net.minecraft.client.model.HumanoidModel;
                public class NativePoseHelper {
                    public static void adjust(HumanoidModel<?> model) {
                        model.body.x = 1.0F;
                    }
                }
            """,
            "BackLayer.java" to """
                package example;
                import com.mojang.blaze3d.vertex.PoseStack;
                import net.minecraft.client.model.EntityModel;
                import net.minecraft.client.model.HumanoidModel;
                import net.minecraft.client.renderer.MultiBufferSource;
                import net.minecraft.client.renderer.entity.RenderLayerParent;
                import net.minecraft.client.renderer.entity.layers.RenderLayer;
                import net.minecraft.world.entity.LivingEntity;
                public class BackLayer<T extends LivingEntity, M extends EntityModel<T>> extends RenderLayer<T, M> {
                    public BackLayer(RenderLayerParent<T, M> parent) { super(parent); }
                    @Override
                    public void render(PoseStack ms, MultiBufferSource buf, int light, T entity, float a, float b, float c, float d, float e, float f) {
                        M entityModel = getParentModel();
                        if (!(entityModel instanceof HumanoidModel<?> model)) return;
                        model.body.x = 2.0F;
                    }
                }
            """
        )
        val (root, apiRoot) = fixture("native-carrier-vs-legacy-layer", files)
        put(apiRoot, "net/minecraft/client/model/HumanoidModel.java", """
            package net.minecraft.client.model;
            public class HumanoidModel<T extends net.minecraft.world.entity.LivingEntity> extends EntityModel<T> {
                public final net.minecraft.client.model.geom.ModelPart head = null, hat = null, body = null, rightArm = null, leftArm = null, rightLeg = null, leftLeg = null;
                public HumanoidModel() {}
                public HumanoidModel(net.minecraft.client.model.geom.ModelPart root) {}
                public void setupAnim(T entity, float a, float b, float c, float d, float e) {}
                public void renderToBuffer(com.mojang.blaze3d.vertex.PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer buffer, int light, int overlay, int color) {}
            }
        """)
        put(apiRoot, "net/minecraft/client/renderer/entity/layers/RenderLayer.java", """
            package net.minecraft.client.renderer.entity.layers;
            public abstract class RenderLayer<T extends net.minecraft.world.entity.Entity, M extends net.minecraft.client.model.EntityModel<T>> {
                public RenderLayer(net.minecraft.client.renderer.entity.RenderLayerParent<T, M> parent) {}
                public M getParentModel() { return null; }
                public abstract void render(com.mojang.blaze3d.vertex.PoseStack ms, net.minecraft.client.renderer.MultiBufferSource buf, int light, T entity, float a, float b, float c, float d, float e, float f);
            }
        """)
        put(apiRoot, "org/spongepowered/asm/mixin/injection/At.java", "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); }")
        put(apiRoot, "org/spongepowered/asm/mixin/injection/Inject.java", "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method(); At[] at(); }")
        put(apiRoot, "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java", "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo {}")
        val result = run(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val layerOut = root.resolve("src/main/java/example/BackLayer.java").readText()
        assertTrue(layerOut.contains("LegacyEntityModel<T>"), layerOut)
        assertTrue(layerOut.contains("instanceof LegacyHumanoidModel<?> model"), layerOut)
        val helperOut = root.resolve("src/main/java/example/NativePoseHelper.java").readText()
        assertTrue(helperOut.contains("HumanoidModel<?> model"), helperOut)
        assertFalse(helperOut.contains("LegacyHumanoidModel"), helperOut)
    }
}
