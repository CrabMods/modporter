package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612EntityRendering
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.*
import kotlin.test.*

class Neo2612CrossLibraryRenderingTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, name: String, value: String) =
        root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private fun baseApi(): Map<String, String> = mapOf(
        "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack { public void pushPose() {} public void popPose() {} }",
        "com/mojang/blaze3d/vertex/VertexConsumer.java" to "package com.mojang.blaze3d.vertex; public interface VertexConsumer {}",
        "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public static ResourceLocation parse(String s) { return null; } }",
        "net/minecraft/client/renderer/RenderType.java" to """
            package net.minecraft.client.renderer;
            import net.minecraft.resources.ResourceLocation;
            public abstract class RenderType {
                public static RenderType entityCutoutNoCull(ResourceLocation texture) { return null; }
                public static RenderType entityTranslucent(ResourceLocation texture) { return null; }
            }
        """,
        "net/minecraft/client/renderer/MultiBufferSource.java" to "package net.minecraft.client.renderer; public interface MultiBufferSource { com.mojang.blaze3d.vertex.VertexConsumer getBuffer(RenderType type); }",
        "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
        "net/minecraft/world/entity/EntityType.java" to "package net.minecraft.world.entity; public class EntityType<T extends Entity> {}",
        "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity {}",
        "net/minecraft/world/entity/Mob.java" to "package net.minecraft.world.entity; public class Mob extends LivingEntity {}",
        "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.LivingEntity {}",
        "net/minecraft/world/item/ItemDisplayContext.java" to "package net.minecraft.world.item; public enum ItemDisplayContext { THIRD_PERSON_RIGHT_HAND }",
        "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
        "net/minecraft/client/Minecraft.java" to """
            package net.minecraft.client;
            public class Minecraft {
                public static Minecraft getInstance() { return null; }
                public net.minecraft.client.renderer.entity.EntityRenderDispatcher getEntityRenderDispatcher() { return null; }
                public net.minecraft.client.renderer.entity.ItemRenderer getItemRenderer() { return null; }
            }
        """,
        "net/minecraft/client/renderer/entity/ItemRenderer.java" to """
            package net.minecraft.client.renderer.entity;
            public class ItemRenderer {
                public net.minecraft.client.renderer.ItemModelShaper getItemModelShaper() { return null; }
            }
        """,
        "net/minecraft/client/renderer/ItemModelShaper.java" to """
            package net.minecraft.client.renderer;
            public class ItemModelShaper {
                public net.minecraft.client.resources.model.BakedModel getItemModel(net.minecraft.world.item.ItemStack s) { return null; }
            }
        """,
        "net/minecraft/client/resources/model/BakedModel.java" to """
            package net.minecraft.client.resources.model;
            public interface BakedModel { boolean isGui3d(); }
        """,
        "net/minecraft/CrashReportCategory.java" to """
            package net.minecraft;
            public class CrashReportCategory {
                public CrashReportCategory setDetail(String k, Object v) { return this; }
            }
        """,
        "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public interface Component {}",
        "net/minecraft/client/renderer/ItemInHandRenderer.java" to """
            package net.minecraft.client.renderer;
            public class ItemInHandRenderer {
                public void renderItem(net.minecraft.world.entity.LivingEntity e, net.minecraft.world.item.ItemStack s, net.minecraft.world.item.ItemDisplayContext c, boolean l, com.mojang.blaze3d.vertex.PoseStack p, MultiBufferSource b, int light) {}
            }
        """,
        "net/minecraft/client/model/geom/ModelPart.java" to """
            package net.minecraft.client.model.geom;
            public final class ModelPart {
                public float xRot, yRot, zRot;
                public ModelPart getChild(String name) { return this; }
                public void translateAndRotate(com.mojang.blaze3d.vertex.PoseStack pose) {}
                public void render(com.mojang.blaze3d.vertex.PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer buffer, int light, int overlay, int color) {}
            }
        """,
        "net/minecraft/client/model/geom/ModelLayerLocation.java" to "package net.minecraft.client.model.geom; public class ModelLayerLocation {}",
        "net/minecraft/client/model/geom/ModelLayers.java" to """
            package net.minecraft.client.model.geom;
            public class ModelLayers {
                public static final ModelLayerLocation ARMOR_STAND_OUTER_ARMOR = null;
                public static final ModelLayerLocation WANDERING_TRADER = null;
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
                public boolean riding;
                protected EntityModel() { super(null); }
                public abstract void setupAnim(T entity, float a, float b, float c, float d, float e);
            }
        """,
        "net/minecraft/client/model/HumanoidModel.java" to """
            package net.minecraft.client.model;
            import net.minecraft.client.model.geom.ModelPart;
            public class HumanoidModel<T extends net.minecraft.world.entity.LivingEntity> extends EntityModel<T> {
                public final ModelPart head = null, leftArm = null, rightArm = null;
                public HumanoidModel(ModelPart root) {}
                public void setupAnim(T entity, float a, float b, float c, float d, float e) {}
                public void renderToBuffer(com.mojang.blaze3d.vertex.PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer buffer, int light, int overlay, int color) {}
            }
        """,
        "net/minecraft/client/model/VillagerModel.java" to """
            package net.minecraft.client.model;
            import net.minecraft.client.model.geom.ModelPart;
            public class VillagerModel<T extends net.minecraft.world.entity.Entity> extends EntityModel<T> {
                public VillagerModel(ModelPart root) {}
                public void setupAnim(T entity, float a, float b, float c, float d, float e) {}
                public void renderToBuffer(com.mojang.blaze3d.vertex.PoseStack pose, com.mojang.blaze3d.vertex.VertexConsumer buffer, int light, int overlay, int color) {}
            }
        """,
        "net/minecraft/client/renderer/entity/EntityRendererProvider.java" to """
            package net.minecraft.client.renderer.entity;
            public interface EntityRendererProvider<T extends net.minecraft.world.entity.Entity> {
                class Context { public net.minecraft.client.model.geom.ModelPart bakeLayer(net.minecraft.client.model.geom.ModelLayerLocation layer) { return null; } }
            }
        """,
        "net/minecraft/client/renderer/entity/EntityRenderDispatcher.java" to """
            package net.minecraft.client.renderer.entity;
            public class EntityRenderDispatcher {
                public <T extends net.minecraft.world.entity.Entity> EntityRenderer<? super T> getRenderer(T entity) { return null; }
                public net.minecraft.client.renderer.ItemInHandRenderer getItemInHandRenderer() { return null; }
                public org.joml.Quaternionf cameraOrientation() { return null; }
            }
        """,
        "org/joml/Quaternionf.java" to "package org.joml; public class Quaternionf {}",
        "net/minecraft/client/renderer/entity/EntityRenderer.java" to """
            package net.minecraft.client.renderer.entity;
            public abstract class EntityRenderer<T extends net.minecraft.world.entity.Entity> {
                protected final EntityRenderDispatcher entityRenderDispatcher = null;
                protected EntityRenderer(EntityRendererProvider.Context context) {}
                public void render(T entity, float yaw, float partialTick, com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buffers, int light) {}
                protected void renderNameTag(T entity, net.minecraft.network.chat.Component text, com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buffers, int light, float partialTick) {}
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
                public M model;
                protected final java.util.List<net.minecraft.client.renderer.entity.layers.RenderLayer<T, M>> layers = new java.util.ArrayList<>();
                public LivingEntityRenderer(EntityRendererProvider.Context context, M model, float shadow) { super(context); }
                public M getModel() { return model; }
                public static int getOverlayCoords(net.minecraft.world.entity.LivingEntity entity, float u) { return 0; }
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
                public M getParentModel() { return null; }
                public abstract void render(com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.client.renderer.MultiBufferSource buf, int light, T entity, float a, float b, float c, float d, float e, float f);
            }
        """,
        "net/minecraft/client/resources/PlayerSkin.java" to "package net.minecraft.client.resources; public class PlayerSkin { public enum Model { WIDE, SLIM } }",
        "net/minecraft/client/renderer/entity/player/PlayerRenderer.java" to """
            package net.minecraft.client.renderer.entity.player;
            public class PlayerRenderer extends net.minecraft.client.renderer.entity.LivingEntityRenderer<net.minecraft.world.entity.player.Player, net.minecraft.client.model.HumanoidModel<net.minecraft.world.entity.player.Player>> {
                public PlayerRenderer(net.minecraft.client.renderer.entity.EntityRendererProvider.Context ctx) { super(ctx, null, 0.5F); }
                public net.minecraft.resources.ResourceLocation getTextureLocation(net.minecraft.world.entity.player.Player p) { return null; }
            }
        """,
        "net/neoforged/neoforge/client/event/EntityRenderersEvent.java" to """
            package net.neoforged.neoforge.client.event;
            public class EntityRenderersEvent {
                public static class AddLayers {
                    public java.util.Set<net.minecraft.client.resources.PlayerSkin.Model> getSkins() { return null; }
                    public <R extends net.minecraft.client.renderer.entity.EntityRenderer<?>> R getSkin(net.minecraft.client.resources.PlayerSkin.Model m) { return null; }
                    public <T extends net.minecraft.world.entity.Entity, R extends net.minecraft.client.renderer.entity.EntityRenderer<? super T>> R getRenderer(net.minecraft.world.entity.EntityType<T> type) { return null; }
                }
            }
        """,
        "net/neoforged/neoforge/client/event/RenderLivingEvent.java" to """
            package net.neoforged.neoforge.client.event;
            public abstract class RenderLivingEvent<T extends net.minecraft.world.entity.LivingEntity, M extends net.minecraft.client.model.EntityModel<T>> {
                public T getEntity() { return null; }
                public net.minecraft.client.renderer.entity.LivingEntityRenderer<T, M> getRenderer() { return null; }
                public float getPartialTick() { return 0; }
                public com.mojang.blaze3d.vertex.PoseStack getPoseStack() { return null; }
                public net.minecraft.client.renderer.MultiBufferSource getMultiBufferSource() { return null; }
                public int getPackedLight() { return 0; }
                public static class Pre<T extends net.minecraft.world.entity.LivingEntity, M extends net.minecraft.client.model.EntityModel<T>> extends RenderLivingEvent<T, M> {
                    public void setCanceled(boolean c) {}
                }
                public static class Post<T extends net.minecraft.world.entity.LivingEntity, M extends net.minecraft.client.model.EntityModel<T>> extends RenderLivingEvent<T, M> {
                    public Post(T e, net.minecraft.client.renderer.entity.LivingEntityRenderer<T, M> r, float pt, com.mojang.blaze3d.vertex.PoseStack ps, net.minecraft.client.renderer.MultiBufferSource b, int l) {}
                }
            }
        """,
        "net/neoforged/bus/api/IEventBus.java" to "package net.neoforged.bus.api; public interface IEventBus { <T> T post(T event); }",
        "net/neoforged/neoforge/common/NeoForge.java" to "package net.neoforged.neoforge.common; public class NeoForge { public static final net.neoforged.bus.api.IEventBus EVENT_BUS = null; }"
    )

    private fun buildLinkedModelJar(jarName: String, libModId: String, classChain: List<Pair<String, String>>): Path {
        val jar = temp.resolve("$jarName.jar")
        val basePkg = "com.modporter.generated.$libModId.v2612.client.entity"
        val entries = listOf(
            "$basePkg.LegacyModel" to "java.lang.Object",
            "$basePkg.LegacyEntityModel" to "$basePkg.LegacyModel"
        ) + classChain
        ZipOutputStream(jar.outputStream()).use { zip ->
            for ((cls, sup) in entries) {
                val cf = javassist.bytecode.ClassFile(false, cls, sup)
                val bytes = ByteArrayOutputStream().also { cf.write(DataOutputStream(it)) }.toByteArray()
                zip.putNextEntry(ZipEntry(cls.replace('.', '/') + ".class"))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return jar
    }

    private fun runPass(root: Path, apiRoot: Path): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(apiRoot, config))
        solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        return Neo2612ApiTypesPass(context, { config }, { solver }, mixins = Neo2612GeneratedMixins()).apply(root)
    }

    @Test fun `linked library legacy entity models share base package and refuse conflicting libraries`() {
        val libJar = buildLinkedModelJar(
            "animlib", "animlib",
            listOf(
                "example.lib.BasicAnimModel" to "com.modporter.generated.animlib.v2612.client.entity.LegacyEntityModel",
                "example.lib.AdvancedAnimModel" to "example.lib.BasicAnimModel"
            )
        )
        val root = temp.resolve("shared-base").createDirectories()
        val apiRoot = temp.resolve("api-shared-base")
        put(root, "gradle.properties", "mod_id=consumer\n")
        baseApi().forEach { (k, v) -> put(apiRoot, k, v) }
        put(apiRoot, "example/lib/AdvancedAnimModel.java", """
            package example.lib;
            public abstract class AdvancedAnimModel<T extends net.minecraft.world.entity.Entity> extends net.minecraft.client.model.EntityModel<T> {}
        """)
        put(root, "src/main/java/example/Critter.java", "package example; public class Critter extends net.minecraft.world.entity.Mob {}")
        put(root, "src/main/java/example/CritterModel.java", """
            package example;
            public class CritterModel extends example.lib.AdvancedAnimModel<Critter> {
                @Override public void setupAnim(Critter e, float a, float b, float c, float d, float f) {}
                @Override public void renderToBuffer(com.mojang.blaze3d.vertex.PoseStack p, com.mojang.blaze3d.vertex.VertexConsumer v, int l, int o, int col) {}
            }
        """)
        put(root, "src/main/java/example/CritterRenderer.java", """
            package example;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.client.renderer.entity.MobRenderer;
            import net.minecraft.resources.ResourceLocation;
            public class CritterRenderer extends MobRenderer<Critter, CritterModel> {
                public CritterRenderer(EntityRendererProvider.Context ctx) { super(ctx, new CritterModel(), 0.5F); }
                @Override public ResourceLocation getTextureLocation(Critter e) { return null; }
            }
        """)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(apiRoot, config))
        solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val parser = com.github.javaparser.JavaParser(config)
        val units = java.nio.file.Files.walk(root.resolve("src/main/java")).use { s -> s.filter { java.nio.file.Files.isRegularFile(it) && it.extension == "java" }.map { parser.parse(it).result.get() }.toList() }
        val rendering = Neo2612EntityRendering(
            root, units, solver, Neo2612GeneratedMixins(),
            linkedLibraries = listOf(listOf("example.lib.") to libJar)
        )
        assertEquals("com.modporter.generated.animlib.v2612.client.entity", rendering.sharedModelBasePackage)
        units.forEach { rendering.plan(it) }
        val generated = rendering.generated()
        assertFalse(generated.keys.any { it.fileName.toString() == "LegacyEntityModel.java" })
        assertFalse(generated.keys.any { it.fileName.toString() == "LegacyModel.java" })
        val mobRenderer = generated.entries.single { it.key.fileName.toString() == "LegacyMobRenderer.java" }.value
        assertTrue(mobRenderer.contains("import com.modporter.generated.animlib.v2612.client.entity.LegacyEntityModel;"), mobRenderer)

        // Negative: referencing legacy entity models from two distinct linked ported libraries fails closed.
        val libJar2 = buildLinkedModelJar(
            "otherlib", "otherlib",
            listOf("example.other.OtherAnimModel" to "com.modporter.generated.otherlib.v2612.client.entity.LegacyEntityModel")
        )
        put(apiRoot, "example/other/OtherAnimModel.java", """
            package example.other;
            public abstract class OtherAnimModel<T extends net.minecraft.world.entity.Entity> extends net.minecraft.client.model.EntityModel<T> {}
        """)
        put(root, "src/main/java/example/OtherModel.java", """
            package example;
            public class OtherModel extends example.other.OtherAnimModel<Critter> {
                @Override public void setupAnim(Critter e, float a, float b, float c, float d, float f) {}
                @Override public void renderToBuffer(com.mojang.blaze3d.vertex.PoseStack p, com.mojang.blaze3d.vertex.VertexConsumer v, int l, int o, int col) {}
            }
        """)
        val units2 = java.nio.file.Files.walk(root.resolve("src/main/java")).use { s -> s.filter { java.nio.file.Files.isRegularFile(it) && it.extension == "java" }.map { parser.parse(it).result.get() }.toList() }
        assertFailsWith<IllegalArgumentException> {
            Neo2612EntityRendering(
                root, units2, solver, Neo2612GeneratedMixins(),
                linkedLibraries = listOf(listOf("example.lib.") to libJar, listOf("example.other.") to libJar2)
            )
        }
    }

    @Test fun `raw renderers layers villager model armor stand layer local in-hand and subclass static render types migrate cleanly`() {
        val root = temp.resolve("rendering-a2-a8").createDirectories()
        val apiRoot = temp.resolve("api-a2-a8")
        put(root, "gradle.properties", "mod_id=example\n")
        baseApi().forEach { (k, v) -> put(apiRoot, k, v) }
        put(root, "src/main/java/example/Critter.java", "package example; public class Critter extends net.minecraft.world.entity.Mob {}")
        put(root, "src/main/java/example/CustomRT.java", "package example; public abstract class CustomRT extends net.minecraft.client.renderer.RenderType {}")
        val villager = put(root, "src/main/java/example/SittingVillager.java", """
            package example;
            import net.minecraft.client.model.VillagerModel;
            import net.minecraft.client.model.geom.ModelPart;
            import net.minecraft.world.entity.Entity;
            public class SittingVillager extends VillagerModel {
                public SittingVillager(ModelPart part) { super(part); }
                @Override public void setupAnim(Entity e, float a, float b, float c, float d, float f) { super.setupAnim(e, a, b, c, d, f); }
            }
        """)
        val blank = put(root, "src/main/java/example/BlankRenderer.java", """
            package example;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.client.renderer.entity.LivingEntityRenderer;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.Entity;
            public class BlankRenderer extends LivingEntityRenderer {
                public BlankRenderer(EntityRendererProvider.Context ctx) { super(ctx, null, 0); }
                @Override public ResourceLocation getTextureLocation(Entity e) { return null; }
            }
        """)
        val critterRenderer = put(root, "src/main/java/example/CritterRenderer.java", """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.model.EntityModel;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.client.model.geom.ModelLayers;
            import net.minecraft.client.renderer.ItemInHandRenderer;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.client.renderer.entity.LivingEntityRenderer;
            import net.minecraft.client.renderer.entity.MobRenderer;
            import net.minecraft.client.renderer.entity.layers.RenderLayer;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemDisplayContext;
            import net.minecraft.world.item.ItemStack;
            public class CritterRenderer extends MobRenderer<Critter, SittingVillager> {
                private final HumanoidModel armor;
                public CritterRenderer(EntityRendererProvider.Context ctx) {
                    super(ctx, new SittingVillager(ctx.bakeLayer(ModelLayers.WANDERING_TRADER)), 0.5F);
                    this.armor = new HumanoidModel(ctx.bakeLayer(ModelLayers.ARMOR_STAND_OUTER_ARMOR));
                }
                @Override public void render(Critter entity, float yaw, float pt, PoseStack pose, MultiBufferSource buf, int light) {
                    buf.getBuffer(CustomRT.entityCutoutNoCull(ResourceLocation.parse("example:tex")));
                    ItemInHandRenderer inHand = Minecraft.getInstance().getEntityRenderDispatcher().getItemInHandRenderer();
                    inHand.renderItem(entity, new ItemStack(), ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, false, pose, buf, light);
                    for (RenderLayer l : this.layers) {
                        l.render(pose, buf, light, entity, 0, 0, pt, 0, 0, 0);
                    }
                    EntityRenderer pRender = Minecraft.getInstance().getEntityRenderDispatcher().getRenderer((Player) null);
                    if (pRender instanceof LivingEntityRenderer && ((LivingEntityRenderer) pRender).getModel() instanceof HumanoidModel) {
                        ((HumanoidModel) ((LivingEntityRenderer) pRender).getModel()).leftArm.translateAndRotate(pose);
                    }
                    EntityRenderer nullCheck = Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(entity);
                    EntityModel base = null;
                    if (nullCheck instanceof LivingEntityRenderer) {
                        base = ((LivingEntityRenderer) nullCheck).getModel();
                    }
                    if (base != null) {
                        pose.pushPose();
                        pose.popPose();
                    }
                    EntityRenderer legacyCheck = Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(entity);
                    if (legacyCheck instanceof LivingEntityRenderer && ((LivingEntityRenderer) legacyCheck).getModel() instanceof SittingVillager sv) {
                        sv.setupAnim(entity, 0, 0, 0, 0, 0);
                    }
                }
                @Override public ResourceLocation getTextureLocation(Critter e) { return null; }
            }
        """)
        val result = runPass(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertTrue(villager.readText().contains("extends LegacyVillagerModel"), villager.readText())
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity/LegacyVillagerModel.java").exists())
        val blankText = blank.readText()
        assertTrue(blankText.contains("LegacyLivingEntityRenderer<net.minecraft.world.entity.LivingEntity"), blankText)
        assertTrue(blankText.contains("getTextureLocation(net.minecraft.world.entity.LivingEntity e)"), blankText)
        val rendererText = critterRenderer.readText()
        assertTrue(rendererText.contains("RenderTypes.entityCutout("), rendererText)
        assertTrue(rendererText.contains("LegacyArmorStandArmorModel.createBodyLayer(new net.minecraft.client.model.geom.builders.CubeDeformation(1.0F)).bakeRoot()"), rendererText)
        assertTrue(rendererText.contains("LegacyEntityItemRenderer.InHand.fromClient(Minecraft.getInstance())"), rendererText)
        assertTrue(rendererText.contains("for (LegacyRenderLayer l : this.layers)"), rendererText)
        assertTrue(rendererText.contains("net.minecraft.client.model.HumanoidModel<?>"), rendererText)
        assertTrue(rendererText.contains("LivingEntityRenderer<?, ?, ?>) pRender).getModel()"), rendererText)
        assertTrue(rendererText.contains("LivingEntityRenderer<?, ?, ?>) nullCheck).getModel()"), rendererText)
        assertTrue(rendererText.contains("net.minecraft.client.model.EntityModel<?> base = null;"), rendererText)
        assertTrue(rendererText.contains("LegacyLivingEntityRenderer<?, ?>) legacyCheck).legacyModel()"), rendererText)

        // Negative: non-static-type receiver on RenderType static API still fails closed.
        val badRoot = temp.resolve("bad-rt").createDirectories()
        put(badRoot, "gradle.properties", "mod_id=example\n")
        put(badRoot, "src/main/java/example/BadRT.java", """
            package example;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.resources.ResourceLocation;
            public class BadRT {
                static RenderType pick() { return null; }
                static RenderType bad() { return pick().entityCutoutNoCull(ResourceLocation.parse("example:x")); }
            }
        """)
        val badResult = runPass(badRoot, apiRoot)
        assertTrue(badResult.errors.any { "evaluation effects" in it }, badResult.errors.joinToString("\n"))
    }

    @Test fun `dynamic addLayers raw overlay layer and pre-render model swap with postFromPre convert while arbitrary field fails closed`() {
        val root = temp.resolve("layers-events").createDirectories()
        val apiRoot = temp.resolve("api-layers-events")
        put(root, "gradle.properties", "mod_id=example\n")
        baseApi().forEach { (k, v) -> put(apiRoot, k, v) }
        put(root, "src/main/java/example/SittingVillager.java", """
            package example;
            import net.minecraft.client.model.VillagerModel;
            import net.minecraft.client.model.geom.ModelPart;
            public class SittingVillager extends VillagerModel {
                public SittingVillager(ModelPart part) { super(part); }
            }
        """)
        val tintLayer = put(root, "src/main/java/example/TintLayer.java", """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.client.renderer.entity.LivingEntityRenderer;
            import net.minecraft.client.renderer.entity.RenderLayerParent;
            import net.minecraft.client.renderer.entity.layers.RenderLayer;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.LivingEntity;
            public class TintLayer extends RenderLayer {
                private final RenderLayerParent parent;
                public TintLayer(RenderLayerParent parent) {
                    super(parent);
                    this.parent = parent;
                }
                @Override public void render(PoseStack pose, MultiBufferSource buf, int light, Entity entity, float a, float b, float c, float d, float e, float f) {
                    if (entity instanceof LivingEntity) {
                        VertexConsumer vc = buf.getBuffer(RenderType.entityTranslucent(ResourceLocation.parse("example:tint")));
                        this.getParentModel().renderToBuffer(pose, vc, light, LivingEntityRenderer.getOverlayCoords((LivingEntity) entity, 0), -1);
                    }
                }
            }
        """)
        val reg = put(root, "src/main/java/example/LayerReg.java", """
            package example;
            import net.minecraft.client.renderer.entity.LivingEntityRenderer;
            import net.minecraft.client.renderer.entity.player.PlayerRenderer;
            import net.minecraft.client.resources.PlayerSkin;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.entity.LivingEntity;
            import net.neoforged.neoforge.client.event.EntityRenderersEvent;
            public class LayerReg {
                public static void onAdd(EntityRenderersEvent.AddLayers event) {
                    for (PlayerSkin.Model m : event.getSkins()) {
                        PlayerRenderer skin = event.getSkin(m);
                        if (skin != null) skin.addLayer(new TintLayer(skin));
                    }
                }
                private static void addOne(EntityType<? extends LivingEntity> type, EntityRenderersEvent.AddLayers event) {
                    LivingEntityRenderer renderer = null;
                    renderer = (LivingEntityRenderer) event.getRenderer(type);
                    if (renderer != null) {
                        renderer.addLayer(new TintLayer(renderer));
                    }
                }
            }
        """)
        val events = put(root, "src/main/java/example/Events.java", """
            package example;
            import net.minecraft.client.renderer.entity.LivingEntityRenderer;
            import net.neoforged.neoforge.client.event.RenderLivingEvent;
            import net.neoforged.neoforge.common.NeoForge;
            public class Events {
                public void onPre(RenderLivingEvent.Pre event) {
                    if (event.getEntity() == null) {
                        event.setCanceled(true);
                        NeoForge.EVENT_BUS.post(new RenderLivingEvent.Post(event.getEntity(), event.getRenderer(), event.getPartialTick(),
                            event.getPoseStack(), event.getMultiBufferSource(), event.getPackedLight()));
                        return;
                    }
                    if (event.getRenderer() instanceof LivingEntityRenderer living) {
                        if (!(living.model instanceof SittingVillager)) {
                            living.model = new SittingVillager(null);
                        }
                    }
                }
            }
        """)
        val result = runPass(root, apiRoot)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertTrue(tintLayer.readText().contains("extends LegacyRenderLayer<net.minecraft.world.entity.LivingEntity"), tintLayer.readText())
        assertTrue(reg.readText().contains("LegacyVanillaLayers.livingTarget(event, type)"), reg.readText())
        val eventsText = events.readText()
        assertTrue(eventsText.contains("LegacyRenderEvents.postFromPre(event)"), eventsText)
        assertTrue(eventsText.contains("LegacyRenderEvents.swappedModel(living) instanceof SittingVillager"), eventsText)
        assertTrue(eventsText.contains("LegacyRenderEvents.swapModel(living, new SittingVillager(null))"), eventsText)

        // Negative: reading renderer.layers via pattern var in RenderLivingEvent.Pre still fails closed.
        val badRoot = temp.resolve("bad-pre-swap").createDirectories()
        put(badRoot, "gradle.properties", "mod_id=example\n")
        put(badRoot, "src/main/java/example/BadEvents.java", """
            package example;
            import net.minecraft.client.renderer.entity.LivingEntityRenderer;
            import net.neoforged.neoforge.client.event.RenderLivingEvent;
            public class BadEvents {
                public void onPre(RenderLivingEvent.Pre event) {
                    if (event.getRenderer() instanceof LivingEntityRenderer living) {
                        living.getModel();
                    }
                }
            }
        """)
        val badResult = runPass(badRoot, apiRoot)
        assertTrue(badResult.errors.isNotEmpty(), "Expected unproven RenderLivingEvent.Pre renderer pattern use to fail closed")
    }

    @Test fun `dispatcher renderEntity helper item model shaper isGui3d and renderNameTag override convert cleanly while unguarded use fails closed`() {
        val root = temp.resolve("entity-helpers").createDirectories()
        val apiRoot = temp.resolve("api-entity-helpers")
        put(root, "gradle.properties", "mod_id=example\n")
        baseApi().forEach { (k, v) -> put(apiRoot, k, v) }
        put(root, "src/main/java/example/Critter.java", "package example; public class Critter extends net.minecraft.world.entity.Mob {}")
        put(root, "src/main/java/example/CritterModel.java", """
            package example;
            import net.minecraft.client.model.VillagerModel;
            import net.minecraft.client.model.geom.ModelPart;
            public class CritterModel extends VillagerModel<Critter> {
                public CritterModel(ModelPart p) { super(p); }
            }
        """)
        val helperLayer = put(root, "src/main/java/example/CarryLayer.java", """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.CrashReportCategory;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.client.renderer.entity.RenderLayerParent;
            import net.minecraft.client.renderer.entity.layers.RenderLayer;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.item.ItemStack;
            public class CarryLayer extends RenderLayer<Critter, CritterModel> {
                public CarryLayer(RenderLayerParent<Critter, CritterModel> parent) { super(parent); }
                @Override public void render(PoseStack pose, MultiBufferSource buf, int light, Critter e, float a, float b, float c, float d, float f, float g) {
                    if (Minecraft.getInstance().getItemRenderer().getItemModelShaper().getItemModel(new ItemStack()).isGui3d()) {
                        pose.pushPose();
                        pose.popPose();
                    }
                    renderEntity(e, 0, 0, 0, 0, c, pose, buf, light);
                }
                public <E extends Entity> void renderEntity(E entityIn, double x, double y, double z, float yaw, float pt, PoseStack pose, MultiBufferSource buf, int light) {
                    EntityRenderer<? super E> render = null;
                    EntityRenderDispatcher manager = Minecraft.getInstance().getEntityRenderDispatcher();
                    try {
                        render = manager.getRenderer(entityIn);
                        if (render != null) {
                            render.render(entityIn, yaw, pt, pose, buf, light);
                        }
                    } catch (Throwable t) {
                        new CrashReportCategory().setDetail("Assigned renderer", render);
                    }
                }
            }
        """)
        val namedRenderer = put(root, "src/main/java/example/NamedRenderer.java", """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.client.renderer.entity.MobRenderer;
            import net.minecraft.network.chat.Component;
            import net.minecraft.resources.ResourceLocation;
            public class NamedRenderer extends MobRenderer<Critter, CritterModel> {
                public NamedRenderer(EntityRendererProvider.Context ctx) { super(ctx, new CritterModel(null), 0.4F); }
                @Override public ResourceLocation getTextureLocation(Critter e) { return null; }
                @Override protected void renderNameTag(Critter e, Component text, PoseStack pose, MultiBufferSource buf, int light, float pt) {
                    pose.pushPose();
                    this.entityRenderDispatcher.cameraOrientation();
                    super.renderNameTag(e, text, pose, buf, light, pt);
                    pose.popPose();
                }
            }
        """)
        val ok = runPass(root, apiRoot)
        assertTrue(ok.errors.isEmpty(), ok.errors.joinToString("\n"))
        val layerOut = helperLayer.readText()
        assertTrue(layerOut.contains("LegacyEntityItemRenderer.isGui3d(new ItemStack())"), layerOut)
        assertTrue(layerOut.contains("net.minecraft.client.renderer.entity.EntityRenderer<?, ?> render = null;"), layerOut)
        assertTrue(layerOut.contains("LegacyEntityDispatcher.renderRenderer(manager, entityIn, yaw, pt, pose, buf, light)"), layerOut)
        val namedOut = namedRenderer.readText()
        assertTrue(namedOut.contains("LegacyEntityRenderer.cameraOrientation()"), namedOut)
        val livingGen = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity/LegacyMobRenderer.java").readText()
        assertTrue(livingGen.contains("protected void renderNameTag("), livingGen)

        // Negative: unguarded use of dispatcher renderer (getTextureLocation) still fails closed.
        val badRoot = temp.resolve("bad-dispatcher").createDirectories()
        put(badRoot, "gradle.properties", "mod_id=example\n")
        put(badRoot, "src/main/java/example/BadHelper.java", """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.world.entity.Entity;
            public class BadHelper {
                static <E extends Entity> void bad(E e) {
                    EntityRenderer<? super E> r = Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(e);
                    if (r != null) r.getTextureLocation(e);
                }
            }
        """)
        val bad = runPass(badRoot, apiRoot)
        assertTrue(bad.errors.any { "dispatcher renderer is not a legacy entity renderer" in it }, bad.errors.joinToString("\n"))
    }
}
