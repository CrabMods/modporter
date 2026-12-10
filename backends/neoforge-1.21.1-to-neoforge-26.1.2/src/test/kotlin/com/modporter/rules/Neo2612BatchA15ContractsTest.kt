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
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BatchA15ContractsTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, rel: String, text: String): Path =
        root.resolve(rel).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }

    private fun runApiPass(root: Path, api: Path): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        return Neo2612ApiTypesPass(context, { config }, { solver }, mixins = Neo2612GeneratedMixins()).apply(root)
    }

    @Test
    fun `recipe getIngredients on target RecipeHolder, ShapedRecipe serializer cast, and ThrowableProjectile escape warning migrate cleanly`() {
        val root = temp.resolve("recipe-werror").createDirectories()
        val api = temp.resolve("recipe-api").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(api, "net/minecraft/core/NonNullList.java", "package net.minecraft.core; public class NonNullList<E> extends java.util.AbstractList<E> { public E get(int i) { return null; } public int size() { return 0; } }")
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", "package net.minecraft.world.item.crafting; public class Ingredient {}")
        // 26.1.2 Recipe<?> has NO getIngredients()
        put(api, "net/minecraft/world/item/crafting/Recipe.java", "package net.minecraft.world.item.crafting; public interface Recipe<T> {}")
        put(api, "net/minecraft/world/item/crafting/RecipeHolder.java", "package net.minecraft.world.item.crafting; public record RecipeHolder<T extends Recipe<?>>(Object id, T value) {}")
        put(api, "net/minecraft/world/item/crafting/RecipeSerializer.java", "package net.minecraft.world.item.crafting; public interface RecipeSerializer<T> {}")
        put(api, "net/minecraft/world/item/crafting/ShapedRecipe.java", "package net.minecraft.world.item.crafting; public class ShapedRecipe implements Recipe<Object> { public ShapedRecipe(Object a, Object b, Object c, Object d) {} public RecipeSerializer<? extends ShapedRecipe> getSerializer() { return null; } }")
        put(api, "net/minecraft/world/entity/EntityType.java", "package net.minecraft.world.entity; public class EntityType<T> {}")
        put(api, "net/minecraft/world/entity/LivingEntity.java", "package net.minecraft.world.entity; public class LivingEntity { public double getX() { return 0; } public double getEyeY() { return 0; } public double getZ() { return 0; } }")
        put(api, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public class Level {}")
        put(api, "net/minecraft/world/entity/projectile/ThrowableProjectile.java", "package net.minecraft.world.entity.projectile; public class ThrowableProjectile { protected ThrowableProjectile(net.minecraft.world.entity.EntityType<?> t, double x, double y, double z, net.minecraft.world.level.Level l) {} public void setOwner(net.minecraft.world.entity.LivingEntity e) {} }")

        val book = put(root, "src/main/java/example/MyBook.java", """
            package example;
            import net.minecraft.world.item.crafting.*;
            public class MyBook {
                public Ingredient first(RecipeHolder<?> holder) {
                    return holder.value().getIngredients().get(0);
                }
            }
        """)
        val shaped = put(root, "src/main/java/example/MyShaped.java", """
            package example;
            import net.minecraft.world.item.crafting.*;
            public class MyShaped extends ShapedRecipe {
                static final RecipeSerializer<MyShaped> SERIALIZER = null;
                public MyShaped(Object a, Object b, Object c, Object d) { super(a, b, c, d); }
                @Override public RecipeSerializer<?> getSerializer() { return SERIALIZER; }
            }
        """)
        val proj = put(root, "src/main/java/example/MyProj.java", """
            package example;
            import net.minecraft.world.entity.*;
            import net.minecraft.world.entity.projectile.ThrowableProjectile;
            import net.minecraft.world.level.Level;
            public class MyProj extends ThrowableProjectile {
                public MyProj(EntityType<? extends MyProj> t, LivingEntity owner, Level l) {
                    super(t, owner, l);
                }
            }
        """)

        val res = runApiPass(root, api)
        assertTrue(res.errors.isEmpty(), res.errors.joinToString())
        assertTrue("LegacyRecipeCompat.getIngredients(holder.value()).get(0)" in book.readText(), book.readText())
        assertTrue("LegacyRecipeCompat.asShapedSerializer(SERIALIZER)" in shaped.readText(), shaped.readText())
        assertTrue("@SuppressWarnings(\"this-escape\")" in proj.readText(), proj.readText())
    }

    @Test
    fun `project GUI PoseStack forwarding, chained alias, scale 0 over blit, and quad helpers migrate cleanly`() {
        val root = temp.resolve("gui-forwarding").createDirectories()
        val api = temp.resolve("gui-api").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation {}")
        put(api, "com/mojang/blaze3d/vertex/PoseStack.java", """
            package com.mojang.blaze3d.vertex;
            public class PoseStack {
                public void pushPose() {} public void popPose() {}
                public void translate(float x, float y, float z) {} public void translate(double x, double y, double z) {}
                public void scale(float x, float y, float z) {}
                public Pose last() { return new Pose(); }
                public static class Pose { public org.joml.Matrix4f pose() { return null; } }
            }
        """)
        put(api, "org/joml/Matrix4f.java", "package org.joml; public class Matrix4f {}")
        put(api, "com/mojang/blaze3d/systems/RenderSystem.java", "package com.mojang.blaze3d.systems; public class RenderSystem { public static void setShader(Object s) {} public static void setShaderTexture(int i, Object t) {} public static void enableBlend() {} public static void defaultBlendFunc() {} public static void disableBlend() {} }")
        put(api, "net/minecraft/client/renderer/GameRenderer.java", "package net.minecraft.client.renderer; public class GameRenderer { public static Object getPositionColorShader() { return null; } }")
        put(api, "com/mojang/blaze3d/vertex/VertexFormat.java", "package com.mojang.blaze3d.vertex; public class VertexFormat { public enum Mode { QUADS } }")
        put(api, "com/mojang/blaze3d/vertex/DefaultVertexFormat.java", "package com.mojang.blaze3d.vertex; public class DefaultVertexFormat { public static final Object POSITION_COLOR = null; public static final Object POSITION_TEX = null; }")
        put(api, "com/mojang/blaze3d/vertex/VertexConsumer.java", "package com.mojang.blaze3d.vertex; public interface VertexConsumer { VertexConsumer setColor(float r, float g, float b, float a); VertexConsumer setUv(float u, float v); }")
        put(api, "com/mojang/blaze3d/vertex/BufferBuilder.java", "package com.mojang.blaze3d.vertex; public class BufferBuilder { public BufferBuilder addVertex(org.joml.Matrix4f m, float x, float y, float z) { return this; } public BufferBuilder setColor(float r, float g, float b, float a) { return this; } public BufferBuilder setUv(float u, float v) { return this; } public Object buildOrThrow() { return null; } }")
        put(api, "com/mojang/blaze3d/vertex/Tesselator.java", "package com.mojang.blaze3d.vertex; public class Tesselator { public static Tesselator getInstance() { return null; } public BufferBuilder begin(Object a, Object b) { return null; } }")
        put(api, "com/mojang/blaze3d/vertex/BufferUploader.java", "package com.mojang.blaze3d.vertex; public class BufferUploader { public static void drawWithShader(Object m) {} }")
        put(api, "net/minecraft/client/gui/GuiGraphics.java", """
            package net.minecraft.client.gui;
            public class GuiGraphics {
                public com.mojang.blaze3d.vertex.PoseStack pose() { return null; }
                public void blit(net.minecraft.resources.ResourceLocation tex, int x, int y, float u, float v, int w, int h, int tw, int th) {}
            }
        """)

        val elem = put(root, "src/main/java/example/Element.java", """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.gui.GuiGraphics;
            public abstract class Element {
                public abstract void render(PoseStack poseStack, GuiGraphics graphics, int color);
            }
        """)
        val child = put(root, "src/main/java/example/ChildElement.java", """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.gui.GuiGraphics;
            public class ChildElement extends Element {
                @Override
                public void render(PoseStack poseStack, GuiGraphics graphics, int color) {
                    poseStack.pushPose();
                    poseStack.translate(0, 7, 100);
                    poseStack.popPose();
                }
            }
        """)
        val util = put(root, "src/main/java/example/QuadUtil.java", """
            package example;
            import com.mojang.blaze3d.systems.RenderSystem;
            import com.mojang.blaze3d.vertex.*;
            import net.minecraft.client.renderer.GameRenderer;
            import net.minecraft.resources.ResourceLocation;
            import org.joml.Matrix4f;
            public class QuadUtil {
                public static void innerFill(Matrix4f pMatrix, int minX, int minY, int maxX, int maxY, int color) {
                    RenderSystem.enableBlend();
                    RenderSystem.setShader(GameRenderer::getPositionColorShader);
                    BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
                    bb.addVertex(pMatrix, minX, maxY, 0.0F).setColor(1, 1, 1, 1);
                    BufferUploader.drawWithShader(bb.buildOrThrow());
                    RenderSystem.disableBlend();
                }
                public static void blit(ResourceLocation tex, float x, float y, float w, float h, float u, float v, float uw, float vh, int tw, int th, PoseStack poseStack) {
                    innerBlit(tex, x, x + w, y, y + h, 0, u / tw, (u + uw) / tw, v / th, (v + vh) / th, poseStack);
                }
                static void innerBlit(ResourceLocation tex, float x1, float x2, float y1, float y2, int z, float minU, float maxU, float minV, float maxV, PoseStack poseStack) {
                    Matrix4f m = poseStack.last().pose();
                    BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
                    bb.addVertex(m, x1, y1, z).setUv(minU, minV);
                    BufferUploader.drawWithShader(bb.buildOrThrow());
                }
            }
        """)
        val screen = put(root, "src/main/java/example/MyScreen.java", """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.resources.ResourceLocation;
            import org.joml.Matrix4f;
            public class MyScreen {
                ResourceLocation TEX;
                Element element;
                void draw(GuiGraphics gfx, boolean hover) {
                    PoseStack pose = gfx.pose();
                    pose.pushPose();
                    pose.translate(0, 0, 10);
                    Matrix4f m = pose.last().pose();
                    QuadUtil.innerFill(m, 0, 0, 10, 10, 0xFF000000);
                    PoseStack alias = pose;
                    alias.pushPose();
                    if (hover) {
                        alias.scale(1.1F, 1.1F, 0);
                    }
                    gfx.blit(TEX, 0, 0, 0, 0, 16, 16, 16, 16);
                    alias.popPose();
                    element.render(pose, gfx, -1);
                    QuadUtil.blit(TEX, 0, 0, 16, 16, 0, 0, 16, 16, 16, 16, pose);
                    pose.popPose();
                }
            }
        """)

        val res = runApiPass(root, api)
        assertTrue(res.errors.isEmpty(), res.errors.joinToString())
        assertTrue("Matrix3x2fStack" in elem.readText(), elem.readText())
        assertTrue("poseStack.pushMatrix();" in child.readText() && "poseStack.translate(0, 7);" in child.readText(), child.readText())
        assertTrue("LegacyGuiQuads.fillQuad(pMatrix" in util.readText() && "LegacyGuiQuads.blitQuad(poseStack" in util.readText(), util.readText())
        val screenText = screen.readText()
        assertTrue("QuadUtil.innerFill(gfx, 0, 0, 10, 10, 0xFF000000);" in screenText, screenText)
        assertTrue("alias.scale(1.1F, 1.1F);" in screenText, screenText)
        assertTrue("QuadUtil.blit(TEX, 0, 0, 16, 16, 0, 0, 16, 16, 16, 16, gfx);" in screenText, screenText)
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/gui/LegacyGuiQuads.java").exists())
    }

    @Test
    fun `playerRenderers, PlayerRenderer casts and static getArmPose, and PlayerSkin members migrate generally`() {
        val root = temp.resolve("player-renderer").createDirectories()
        val api = temp.resolve("player-api").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation {}")
        put(api, "com/mojang/blaze3d/vertex/PoseStack.java", "package com.mojang.blaze3d.vertex; public class PoseStack {}")
        put(api, "com/mojang/blaze3d/systems/RenderSystem.java", "package com.mojang.blaze3d.systems; public class RenderSystem { public static void setShaderTexture(int i, Object o) {} }")
        put(api, "net/minecraft/client/renderer/MultiBufferSource.java", "package net.minecraft.client.renderer; public interface MultiBufferSource {}")
        put(api, "net/minecraft/world/InteractionHand.java", "package net.minecraft.world; public enum InteractionHand { MAIN_HAND }")
        put(api, "net/minecraft/client/model/HumanoidModel.java", "package net.minecraft.client.model; public class HumanoidModel<T> { public enum ArmPose { EMPTY } }")
        put(api, "net/minecraft/client/model/geom/ModelPart.java", "package net.minecraft.client.model.geom; public class ModelPart {}")
        put(api, "net/minecraft/client/model/PlayerModel.java", "package net.minecraft.client.model; public class PlayerModel<T> { public net.minecraft.client.model.geom.ModelPart rightArm; public net.minecraft.client.model.geom.ModelPart rightSleeve; }")
        put(api, "net/minecraft/client/resources/PlayerSkin.java", "package net.minecraft.client.resources; public class PlayerSkin { public enum Model { WIDE, SLIM; public String id() { return \"wide\"; } } public net.minecraft.resources.ResourceLocation texture() { return null; } public Model model() { return Model.WIDE; } }")
        put(api, "net/minecraft/world/entity/player/Player.java", "package net.minecraft.world.entity.player; public class Player {}")
        put(api, "net/minecraft/client/player/AbstractClientPlayer.java", "package net.minecraft.client.player; public class AbstractClientPlayer extends net.minecraft.world.entity.player.Player { public net.minecraft.client.resources.PlayerSkin getSkin() { return null; } }")
        put(api, "net/minecraft/client/renderer/entity/EntityRenderer.java", "package net.minecraft.client.renderer.entity; public class EntityRenderer<T> {}")
        put(api, "net/minecraft/client/renderer/entity/player/PlayerRenderer.java", """
            package net.minecraft.client.renderer.entity.player;
            public class PlayerRenderer extends net.minecraft.client.renderer.entity.EntityRenderer<net.minecraft.client.player.AbstractClientPlayer> {
                public net.minecraft.client.model.PlayerModel<net.minecraft.client.player.AbstractClientPlayer> getModel() { return null; }
                public void renderHand(com.mojang.blaze3d.vertex.PoseStack p, net.minecraft.client.renderer.MultiBufferSource b, int l, net.minecraft.client.player.AbstractClientPlayer pl, net.minecraft.client.model.geom.ModelPart arm, net.minecraft.client.model.geom.ModelPart sl) {}
                public static net.minecraft.client.model.HumanoidModel.ArmPose getArmPose(net.minecraft.client.player.AbstractClientPlayer pl, net.minecraft.world.InteractionHand h) { return null; }
            }
        """)
        put(api, "net/minecraft/client/renderer/entity/EntityRenderDispatcher.java", """
            package net.minecraft.client.renderer.entity;
            public class EntityRenderDispatcher {
                public java.util.Map<net.minecraft.client.resources.PlayerSkin.Model, EntityRenderer<? extends net.minecraft.world.entity.player.Player>> playerRenderers;
                public EntityRenderer<?> getRenderer(Object entity) { return null; }
            }
        """)

        val clientHelper = put(root, "src/main/java/example/ClientHelper.java", """
            package example;
            import com.mojang.blaze3d.systems.RenderSystem;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.client.model.PlayerModel;
            import net.minecraft.client.player.AbstractClientPlayer;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.client.renderer.entity.player.PlayerRenderer;
            import net.minecraft.client.resources.PlayerSkin;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.InteractionHand;
            import net.minecraft.world.entity.player.Player;
            public class ClientHelper {
                void init(EntityRenderDispatcher dispatcher) {
                    EntityRenderer<? extends Player> wide = dispatcher.playerRenderers.get(PlayerSkin.Model.WIDE);
                    if (wide instanceof PlayerRenderer pr) {
                        PlayerModel<?> pm = pr.getModel();
                    }
                }
                void arm(EntityRenderDispatcher dispatcher, AbstractClientPlayer player, PoseStack pose, MultiBufferSource buf, int light) {
                    RenderSystem.setShaderTexture(0, player.getSkin().texture());
                    PlayerRenderer renderer = (PlayerRenderer) dispatcher.getRenderer(player);
                    String id = player.getSkin().model().id();
                    ResourceLocation tex = player.getSkin().texture();
                    PlayerModel<AbstractClientPlayer> m = renderer.getModel();
                    renderer.renderHand(pose, buf, light, player, m.rightArm, m.rightSleeve);
                    HumanoidModel.ArmPose pose2 = PlayerRenderer.getArmPose(player, InteractionHand.MAIN_HAND);
                }
            }
        """)

        val res = runApiPass(root, api)
        assertTrue(res.errors.isEmpty(), res.errors.joinToString())
        val out = clientHelper.readText()
        assertTrue("dispatcher.getPlayerRenderers().get(net.minecraft.world.entity.player.PlayerModelType.WIDE)" in out, out)
        assertTrue("wide instanceof net.minecraft.client.renderer.entity.player.AvatarRenderer<?> pr" in out, out)
        assertTrue("dispatcher.getPlayerRenderer(player)" in out, out)
        assertTrue("LegacyVanillaLayers.firstPersonModel(renderer)" in out, out)
        assertTrue("LegacyVanillaLayers.renderPlayerHand(renderer, pose, buf, light, player, m.rightArm, m.rightSleeve)" in out, out)
        assertTrue("LegacyVanillaLayers.getPlayerArmPose(player, InteractionHand.MAIN_HAND)" in out, out)
        assertTrue("player.getSkin().model().getSerializedName()" in out, out)
        assertTrue("player.getSkin().body().texturePath()" in out, out)
        assertFalse("RenderSystem.setShaderTexture" in out, out)
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity/LegacyVanillaLayers.java").exists())
    }
}
