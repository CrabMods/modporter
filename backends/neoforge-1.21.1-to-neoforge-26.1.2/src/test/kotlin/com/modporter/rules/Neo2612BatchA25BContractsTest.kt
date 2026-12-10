package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612ItemVisuals
import com.modporter.rules.neoforge1211to2612.Neo2612NoiseSettings
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BatchA25BContractsTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, name: String, text: String) =
        root.resolve(name).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }

    private fun runPass(project: Path, api: Map<String, String>) {
        val stubs = temp.resolve("stubs-${project.fileName}").createDirectories()
        api.forEach { (k, v) -> put(stubs, k, v) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(stubs, config))
        solver.add(JavaParserTypeSolver(project.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val result = Neo2612ApiTypesPass(context, { config }, { solver }, visuals = Neo2612ItemVisuals()).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
    }

    private fun stubs(): Map<String, String> = mapOf(
        "com/mojang/blaze3d/platform/GlStateManager.java" to """
            package com.mojang.blaze3d.platform;
            public class GlStateManager {
                public enum SourceFactor { SRC_ALPHA }
                public enum DestFactor { ONE_MINUS_SRC_ALPHA }
            }
        """,
        "com/mojang/blaze3d/systems/RenderSystem.java" to """
            package com.mojang.blaze3d.systems;
            public class RenderSystem {
                public static void enableBlend() {}
                public static void disableBlend() {}
                public static void defaultBlendFunc() {}
                public static void enableDepthTest() {}
                public static void disableDepthTest() {}
                public static void disableCull() {}
                public static void enableCull() {}
                public static void depthMask(boolean b) {}
                public static void applyModelViewMatrix() {}
                public static void blendFunc(com.mojang.blaze3d.platform.GlStateManager.SourceFactor s, com.mojang.blaze3d.platform.GlStateManager.DestFactor d) {}
                public static void setShaderColor(float r, float g, float b, float a) {}
                public static void setShader(java.util.function.Supplier<?> s) {}
                public static void setShaderTexture(int i, net.minecraft.resources.ResourceLocation id) {}
                public static void clear(int mask, boolean checkError) {}
            }
        """,
        "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack {}",
        "com/mojang/blaze3d/vertex/VertexConsumer.java" to "package com.mojang.blaze3d.vertex; public interface VertexConsumer {}",
        "com/mojang/blaze3d/vertex/VertexFormat.java" to "package com.mojang.blaze3d.vertex; public class VertexFormat { public enum Mode { QUADS } }",
        "com/mojang/blaze3d/vertex/DefaultVertexFormat.java" to "package com.mojang.blaze3d.vertex; public class DefaultVertexFormat { public static final Object PARTICLE = new Object(); }",
        "com/mojang/blaze3d/vertex/MeshData.java" to "package com.mojang.blaze3d.vertex; public class MeshData {}",
        "com/mojang/blaze3d/vertex/BufferBuilder.java" to "package com.mojang.blaze3d.vertex; public class BufferBuilder { public MeshData buildOrThrow() { return null; } }",
        "com/mojang/blaze3d/vertex/Tesselator.java" to "package com.mojang.blaze3d.vertex; public class Tesselator { public static Tesselator getInstance() { return new Tesselator(); } public BufferBuilder begin(VertexFormat.Mode m, Object f) { return new BufferBuilder(); } }",
        "com/mojang/blaze3d/vertex/BufferUploader.java" to "package com.mojang.blaze3d.vertex; public class BufferUploader { public static void drawWithShader(MeshData m) {} }",
        "com/mojang/serialization/DynamicOps.java" to "package com.mojang.serialization; public class DynamicOps<T> {}",
        "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public static ResourceLocation parse(String s) { return null; } }",
        "net/minecraft/resources/Identifier.java" to "package net.minecraft.resources; public class Identifier { public static Identifier parse(String s) { return null; } }",
        "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public interface Component { static Component literal(String s) { return null; } }",
        "net/minecraft/client/Camera.java" to "package net.minecraft.client; public class Camera {}",
        "net/minecraft/client/DeltaTracker.java" to "package net.minecraft.client; public interface DeltaTracker { float getGameTimeDeltaPartialTick(boolean runs); }",
        "net/minecraft/client/renderer/LightTexture.java" to "package net.minecraft.client.renderer; public class LightTexture { public void turnOnLightLayer() {} public void turnOffLightLayer() {} }",
        "net/minecraft/client/renderer/GameRenderer.java" to "package net.minecraft.client.renderer; public class GameRenderer { public LightTexture lightTexture() { return null; } public static Object getParticleShader() { return null; } public Object getProjectionMatrix(double fov) { return null; } public void resetProjectionMatrix(Object m) {} }",
        "net/minecraft/client/renderer/LevelRenderer.java" to "package net.minecraft.client.renderer; public class LevelRenderer { public static void renderLineBox(com.mojang.blaze3d.vertex.PoseStack p, com.mojang.blaze3d.vertex.VertexConsumer c, double x0, double y0, double z0, double x1, double y1, double z1, float r, float g, float b, float a, float r2, float g2, float b2) {} }",
        "net/minecraft/client/renderer/MultiBufferSource.java" to "package net.minecraft.client.renderer; public interface MultiBufferSource { com.mojang.blaze3d.vertex.VertexConsumer getBuffer(RenderType rt); }",
        "net/minecraft/client/renderer/RenderType.java" to "package net.minecraft.client.renderer; public class RenderType { public static RenderType entitySolid(net.minecraft.resources.ResourceLocation tex) { return null; } }",
        "net/minecraft/client/renderer/texture/TextureAtlasSprite.java" to "package net.minecraft.client.renderer.texture; public class TextureAtlasSprite {}",
        "net/minecraft/client/Minecraft.java" to "package net.minecraft.client; public class Minecraft { public static final boolean ON_OSX = false; public static boolean useFancyGraphics() { return true; } public static Minecraft getInstance() { return null; } public net.minecraft.client.renderer.GameRenderer gameRenderer; }",
        "net/minecraft/client/gui/Font.java" to "package net.minecraft.client.gui; public class Font {}",
        "net/minecraft/client/gui/GuiGraphics.java" to "package net.minecraft.client.gui; public class GuiGraphics { public void setColor(float r, float g, float b, float a) {} public void blit(net.minecraft.resources.ResourceLocation tex, int x, int y, float u, float v, int w, int h, int tw, int th) {} public void blit(net.minecraft.resources.ResourceLocation tex, int x, int y, int w, int h, float u, float v, int uw, int vh, int tw, int th) {} }",
        "net/minecraft/client/gui/screens/Screen.java" to "package net.minecraft.client.gui.screens; public class Screen { protected Screen(net.minecraft.network.chat.Component c) {} public void render(net.minecraft.client.gui.GuiGraphics g, int mx, int my, float pt) {} }",
        "net/minecraft/client/model/Model.java" to "package net.minecraft.client.model; public class Model { public void renderToBuffer(com.mojang.blaze3d.vertex.PoseStack p, com.mojang.blaze3d.vertex.VertexConsumer c, int l, int o) {} }",
        "net/minecraft/client/model/EntityModel.java" to "package net.minecraft.client.model; public class EntityModel<T> extends Model {}",
        "net/minecraft/client/model/AgeableListModel.java" to "package net.minecraft.client.model; public class AgeableListModel<T> extends EntityModel<T> {}",
        "net/minecraft/client/model/HumanoidModel.java" to "package net.minecraft.client.model; public class HumanoidModel<T> extends AgeableListModel<T> { public void prepareMobModel(T e, float a, float b, float c) {} }",
        "net/minecraft/client/model/PlayerModel.java" to "package net.minecraft.client.model; public class PlayerModel<T> extends HumanoidModel<T> {}",
        "net/minecraft/client/renderer/entity/EntityRendererProvider.java" to "package net.minecraft.client.renderer.entity; public class EntityRendererProvider { public static class Context {} }",
        "net/minecraft/client/renderer/entity/LivingEntityRenderer.java" to "package net.minecraft.client.renderer.entity; public class LivingEntityRenderer<T, M> { public LivingEntityRenderer(EntityRendererProvider.Context c, M m, float s) {} }",
        "net/minecraft/client/renderer/entity/player/PlayerRenderer.java" to "package net.minecraft.client.renderer.entity.player; public class PlayerRenderer extends net.minecraft.client.renderer.entity.LivingEntityRenderer<net.minecraft.client.player.AbstractClientPlayer, net.minecraft.client.model.PlayerModel<net.minecraft.client.player.AbstractClientPlayer>> { public PlayerRenderer(net.minecraft.client.renderer.entity.EntityRendererProvider.Context c, boolean slim) { super(c, null, 0.5F); } }",
        "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity { public net.minecraft.world.level.Level level() { return null; } public net.minecraft.server.MinecraftServer getServer() { return null; } }",
        "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity {}",
        "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.LivingEntity {}",
        "net/minecraft/client/player/AbstractClientPlayer.java" to "package net.minecraft.client.player; public class AbstractClientPlayer extends net.minecraft.world.entity.player.Player { public final net.minecraft.client.multiplayer.ClientLevel clientLevel = null; }",
        "net/minecraft/client/player/LocalPlayer.java" to "package net.minecraft.client.player; public class LocalPlayer extends AbstractClientPlayer {}",
        "net/minecraft/world/entity/ai/gossip/GossipContainer.java" to "package net.minecraft.world.entity.ai.gossip; public class GossipContainer { public <T> T store(com.mojang.serialization.DynamicOps<T> ops) { return null; } }",
        "net/minecraft/world/entity/ai/targeting/TargetingConditions.java" to "package net.minecraft.world.entity.ai.targeting; public class TargetingConditions { public static TargetingConditions forNonCombat() { return new TargetingConditions(); } public TargetingConditions selector(java.util.function.Predicate<net.minecraft.world.entity.LivingEntity> p) { return this; } }",
        "net/minecraft/world/entity/ai/goal/target/NearestAttackableTargetGoal.java" to "package net.minecraft.world.entity.ai.goal.target; public class NearestAttackableTargetGoal {}",
        "net/minecraft/world/phys/AABB.java" to "package net.minecraft.world.phys; public class AABB {}",
        "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level { public java.util.List<net.minecraft.world.entity.player.Player> getNearbyPlayers(net.minecraft.world.entity.ai.targeting.TargetingConditions t, net.minecraft.world.entity.LivingEntity e, net.minecraft.world.phys.AABB a) { return java.util.List.of(); } }",
        "net/minecraft/client/multiplayer/ClientLevel.java" to "package net.minecraft.client.multiplayer; public class ClientLevel extends net.minecraft.world.level.Level {}",
        "net/minecraft/nbt/NbtOps.java" to "package net.minecraft.nbt; public class NbtOps { public static final com.mojang.serialization.DynamicOps<Object> INSTANCE = new com.mojang.serialization.DynamicOps<>(); }",
        "net/minecraft/server/players/GameProfileCache.java" to "package net.minecraft.server.players; public class GameProfileCache {}",
        "net/minecraft/server/MinecraftServer.java" to "package net.minecraft.server; public class MinecraftServer { public net.minecraft.server.players.GameProfileCache getProfileCache() { return null; } }",
        "net/minecraft/server/level/ServerPlayer.java" to "package net.minecraft.server.level; public class ServerPlayer extends net.minecraft.world.entity.player.Player {}",
        "net/neoforged/bus/api/SubscribeEvent.java" to "package net.neoforged.bus.api; public @interface SubscribeEvent {}",
        "net/neoforged/neoforge/client/event/RenderLevelStageEvent.java" to """
            package net.neoforged.neoforge.client.event;
            public class RenderLevelStageEvent {
                public static class Stage {
                    public static final Stage AFTER_WEATHER = new Stage();
                    public static final Stage AFTER_LEVEL = new Stage();
                    public static final Stage AFTER_ENTITIES = new Stage();
                }
                public Stage getStage() { return null; }
                public net.minecraft.client.Camera getCamera() { return null; }
                public net.minecraft.client.DeltaTracker getPartialTick() { return null; }
                public com.mojang.blaze3d.vertex.PoseStack getPoseStack() { return null; }
            }
        """,
        "net/neoforged/neoforge/client/event/RenderGuiLayerEvent.java" to """
            package net.neoforged.neoforge.client.event;
            public class RenderGuiLayerEvent {
                public static class Pre extends RenderGuiLayerEvent {}
                public net.minecraft.client.gui.GuiGraphics getGuiGraphics() { return null; }
                public net.minecraft.client.DeltaTracker getPartialTick() { return null; }
            }
        """,
        "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item { public Item(Properties p) {} public static class Properties { public Properties stacksTo(int n) { return this; } } }",
        "net/minecraft/world/level/block/state/BlockBehaviour.java" to "package net.minecraft.world.level.block.state; public class BlockBehaviour { public static class Properties { public static Properties of() { return new Properties(); } } }",
        "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block extends net.minecraft.world.level.block.state.BlockBehaviour { public Block(Properties p) {} }",
        "net/minecraft/world/item/BlockItem.java" to "package net.minecraft.world.item; public class BlockItem extends Item { public BlockItem(net.minecraft.world.level.block.Block b, Properties p) { super(p); } }",
        "net/neoforged/neoforge/registries/DeferredHolder.java" to "package net.neoforged.neoforge.registries; public class DeferredHolder<R, T extends R> implements java.util.function.Supplier<T> { public T get() { return null; } }",
        "net/neoforged/neoforge/registries/DeferredRegister.java" to "package net.neoforged.neoforge.registries; public class DeferredRegister<T> { public static <T> DeferredRegister<T> create(Object reg, String modid) { return new DeferredRegister<>(); } public <I extends T> DeferredHolder<T, I> register(String name, java.util.function.Supplier<? extends I> sup) { return new DeferredHolder<>(); } }",
        "net/minecraft/core/registries/Registries.java" to "package net.minecraft.core.registries; public class Registries { public static final Object BLOCK = new Object(); public static final Object ITEM = new Object(); }",
        "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public ItemStack(Item i) {} }",
        "net/neoforged/fml/event/lifecycle/FMLCommonSetupEvent.java" to "package net.neoforged.fml.event.lifecycle; public class FMLCommonSetupEvent { public void enqueueWork(Runnable r) {} }",
        "net/neoforged/neoforge/client/event/RegisterMenuScreensEvent.java" to "package net.neoforged.neoforge.client.event; public class RegisterMenuScreensEvent {}",
        "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; }",
        "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); }",
        "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method() default {}; At[] at() default {}; }",
        "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo {}"
    )

    @Test fun `batch A25B migrates GUI tinting, mixins, weather and multi-stage render, and live server AST moves`() {
        val project = temp.resolve("proj-a25b").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        put(project, "src/main/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\nloaderVersion=\"[1,)\"\nlicense=\"MIT\"\n[[mods]]\nmodId=\"example\"\n")

        put(project, "src/main/java/test/TintScreen.java", """
            package test;
            import com.mojang.blaze3d.platform.GlStateManager;
            import com.mojang.blaze3d.systems.RenderSystem;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.screens.Screen;
            import net.minecraft.network.chat.Component;
            import net.minecraft.resources.ResourceLocation;
            public class TintScreen extends Screen {
                private static final ResourceLocation TEX = ResourceLocation.parse("example:gui");
                public TintScreen() { super(Component.literal("t")); }
                private int nextX() { return 4; }
                @Override public void render(GuiGraphics gg, int mx, int my, float pt) {
                    RenderSystem.enableBlend();
                    RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
                    RenderSystem.setShaderColor(0.5F, 0.25F, 1.0F, 0.8F);
                    gg.setColor(1.0F, 1.0F, 1.0F, 1.0F);
                    gg.blit(TEX, nextX(), 0, 0.0F, 0.0F, 16, 16, 16, 16);
                    gg.blit(TEX, nextX(), 0, 16, 16, 0.0F, 0.0F, 16, 16, 32, 32);
                    RenderSystem.disableBlend();
                }
            }
        """)

        put(project, "src/main/java/test/RenderHooks.java", """
            package test;
            import com.mojang.blaze3d.systems.RenderSystem;
            import com.mojang.blaze3d.vertex.*;
            import net.minecraft.client.Camera;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.player.LocalPlayer;
            import net.minecraft.client.renderer.GameRenderer;
            import net.minecraft.client.renderer.LevelRenderer;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.resources.ResourceLocation;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
            public class RenderHooks {
                private static final ResourceLocation RAIN = ResourceLocation.parse("example:rain");
                @SubscribeEvent
                public static void onWeather(RenderLevelStageEvent event) {
                    if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_WEATHER) {
                        return;
                    }
                    Camera cam = event.getCamera();
                    float pt = event.getPartialTick().getGameTimeDeltaPartialTick(false);
                    Minecraft mc = Minecraft.getInstance();
                    mc.gameRenderer.lightTexture().turnOnLightLayer();
                    RenderSystem.disableCull();
                    RenderSystem.enableBlend();
                    int dist = Minecraft.useFancyGraphics() ? 10 : 5;
                    RenderSystem.depthMask(false);
                    RenderSystem.setShader(GameRenderer::getParticleShader);
                    RenderSystem.setShaderTexture(0, RAIN);
                    BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.PARTICLE);
                    BufferUploader.drawWithShader(bb.buildOrThrow());
                    RenderSystem.enableCull();
                    RenderSystem.disableBlend();
                    mc.gameRenderer.lightTexture().turnOffLightLayer();
                }
                @SubscribeEvent
                public static void onWorldStages(RenderLevelStageEvent event) {
                    if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL) {
                        RenderSystem.clear(256, Minecraft.ON_OSX);
                        Minecraft.getInstance().gameRenderer.resetProjectionMatrix(Minecraft.getInstance().gameRenderer.getProjectionMatrix(70));
                    }
                    if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
                        Camera cam = event.getCamera();
                    }
                    LevelRenderer.renderLineBox(event.getPoseStack(), null, 0, 0, 0, 1, 1, 1, 1, 0, 0, 1, 1, 0, 0);
                }
                public static void handAndLevel(MultiBufferSource buf, ResourceLocation tex, LocalPlayer p) {
                    var cl = p.clientLevel;
                    RenderSystem.setShaderTexture(0, tex);
                    buf.getBuffer(RenderType.entitySolid(tex));
                }
            }
        """)

        put(project, "src/main/java/test/PlayerRenderMixin.java", """
            package test;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.model.PlayerModel;
            import net.minecraft.client.player.AbstractClientPlayer;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.client.renderer.entity.LivingEntityRenderer;
            import net.minecraft.client.renderer.entity.player.PlayerRenderer;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(PlayerRenderer.class)
            public abstract class PlayerRenderMixin extends LivingEntityRenderer<AbstractClientPlayer, PlayerModel<AbstractClientPlayer>> {
                public PlayerRenderMixin(EntityRendererProvider.Context c, PlayerModel<AbstractClientPlayer> m, float s) { super(c, m, s); }
                @Inject(method = "setupRotations", at = @At("HEAD"))
                protected void rot(AbstractClientPlayer entity, PoseStack pose, float age, float yaw, float pt, float scale, CallbackInfo ci) {}
            }
        """)

        put(project, "src/main/java/test/HumanoidMixin.java", """
            package test;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(HumanoidModel.class)
            public abstract class HumanoidMixin<T extends LivingEntity> {
                @Inject(method = "setupAnim", at = @At("HEAD"))
                private void prep(T entity, float a, float b, float c, float d, float e, CallbackInfo ci) {}
            }
        """)

        put(project, "src/main/java/test/ServerCalls.java", """
            package test;
            import net.minecraft.nbt.NbtOps;
            import net.minecraft.server.level.ServerPlayer;
            import net.minecraft.server.players.GameProfileCache;
            import net.minecraft.world.entity.ai.gossip.GossipContainer;
            import net.minecraft.world.entity.ai.targeting.TargetingConditions;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.phys.AABB;
            import java.util.List;
            public class ServerCalls {
                public Object gossip(GossipContainer c) {
                    return c.store(NbtOps.INSTANCE);
                }
                public GameProfileCache cache(ServerPlayer sp) {
                    return sp.getServer().getProfileCache();
                }
                public List<Player> nearby(Level level, Player player, AABB box) {
                    return level.getNearbyPlayers(TargetingConditions.forNonCombat().selector(e -> e.level() == level), player, box);
                }
            }
        """)

        put(project, "src/main/java/test/SharedPropsRegs.java", """
            package test;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.world.item.BlockItem;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class SharedPropsRegs {
                private static final DeferredRegister<Block> BLOCKS = DeferredRegister.create(Registries.BLOCK, "example");
                private static final DeferredRegister<Item> ITEMS = DeferredRegister.create(Registries.ITEM, "example");
                private static final Item.Properties SHARED = new Item.Properties();
                public static final DeferredHolder<Block, Block> MY_BLOCK = BLOCKS.register("my_block", () -> new Block(BlockBehaviour.Properties.of()));
                public static final DeferredHolder<Item, Item> MY_BLOCK_ITEM = ITEMS.register("my_block", () -> new BlockItem(MY_BLOCK.get(), SHARED));
                public static final DeferredHolder<Item, Item> MY_ITEM = ITEMS.register("my_item", () -> new Item(SHARED));
                public static final DeferredHolder<Item, Item> FRESH_ITEM = ITEMS.register("fresh_item", () -> new Item(new Item.Properties()));
            }
        """)

        put(project, "src/main/java/test/SetupLifecycle.java", """
            package test;
            import java.util.HashMap;
            import java.util.Map;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
            import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
            public class SetupLifecycle {
                public static final Map<String, ItemStack> CACHE = new HashMap<>();
                public static void firstInit() {}
                public static void secondInitWithStacks(Item item) {
                    CACHE.put("a", new ItemStack(item));
                }
                public static void clientFollowUp() {
                    CACHE.get("a");
                }
                public void setup(FMLCommonSetupEvent event) {
                    event.enqueueWork(() -> {
                        firstInit();
                        secondInitWithStacks(null);
                        loadEnumClass(DataHolder.class);
                    });
                }
                public static void initScreens(RegisterMenuScreensEvent event) {
                    clientFollowUp();
                }
                public enum EnumStacks {
                    ONE(new ItemStack((Item) null));
                    EnumStacks(ItemStack s) {}
                }
                public static class DataHolder {
                    public EnumStacks field;
                }
                public static void loadEnumClass(Class<?> c) {}
            }
        """)

        runPass(project, stubs())

        val tintScreen = project.resolve("src/main/java/test/TintScreen.java").readText()
        assertFalse(tintScreen.contains("RenderSystem.enableBlend"), tintScreen)
        assertFalse(tintScreen.contains("RenderSystem.blendFunc"), tintScreen)
        assertFalse(tintScreen.contains("import com.mojang.blaze3d.systems.RenderSystem"), tintScreen)
        assertTrue(tintScreen.contains("LegacyGuiTint.setColor(0.5F, 0.25F, 1.0F, 0.8F)"), tintScreen)
        assertTrue(tintScreen.contains("LegacyGuiTint.reset()"), tintScreen)
        assertTrue(tintScreen.contains("RenderPipelines.GUI_TEXTURED"), tintScreen)
        assertTrue(tintScreen.contains("LegacyGuiTint.currentColor()"), tintScreen)
        assertTrue(tintScreen.contains("LegacyGuiCalls.blitRegion"), tintScreen)
        val guiCalls = project.resolve("src/main/java/com/modporter/generated/example/v2612/client/gui/LegacyGuiCalls.java").readText()
        assertTrue(guiCalls.contains("LegacyGuiTint.currentColor()"), guiCalls)
        assertFalse(guiCalls.contains("@TINT_COLOR_ARG@"), guiCalls)
        assertTrue(project.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyGuiTint.java").exists())

        val renderHooks = project.resolve("src/main/java/test/RenderHooks.java").readText()
        assertTrue(renderHooks.contains("RenderLevelStageEvent.AfterWeather"), renderHooks)
        assertTrue(renderHooks.contains("LegacyWorldGeometry.drawWeatherQuads"), renderHooks)
        assertTrue(renderHooks.contains("modporterStage == net.neoforged.neoforge.client.event.RenderLevelStageEvent.AfterLevel.class"), renderHooks)
        assertTrue(renderHooks.contains("modporterStage == net.neoforged.neoforge.client.event.RenderLevelStageEvent.AfterOpaqueFeatures.class"), renderHooks)
        assertTrue(renderHooks.contains("modporter\$onWorldStages_AfterLevel"), renderHooks)
        assertTrue(renderHooks.contains("LegacyWorldGeometry.clearDepth()"), renderHooks)
        assertTrue(renderHooks.contains("LegacyWorldGeometry.resetProjectionMatrix(70)"), renderHooks)
        assertTrue(renderHooks.contains("LegacyWorldGeometry.renderLineBox("), renderHooks)
        assertTrue(renderHooks.contains("(net.minecraft.client.multiplayer.ClientLevel) p.level()"), renderHooks)
        assertFalse(renderHooks.contains("Minecraft.ON_OSX"), renderHooks)
        assertFalse(renderHooks.contains("Minecraft.useFancyGraphics"), renderHooks)
        assertFalse(renderHooks.contains("lightTexture"), renderHooks)
        assertFalse(renderHooks.contains("setShaderTexture"), renderHooks)

        val playerMixin = project.resolve("src/main/java/test/PlayerRenderMixin.java").readText()
        assertTrue(playerMixin.contains("AvatarRenderer.class"), playerMixin)
        assertTrue(playerMixin.contains("setupRotations(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;FF)V"), playerMixin)
        assertFalse(playerMixin.contains("extends LivingEntityRenderer"), playerMixin)

        val humanoidMixin = project.resolve("src/main/java/test/HumanoidMixin.java").readText()
        assertTrue(humanoidMixin.contains("(T) modporterLiving"), humanoidMixin)

        val legacyServerCompat = project.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyServerCompat.java").readText()
        assertTrue(legacyServerCompat.contains("public static <T> T storeGossips"), legacyServerCompat)

        val serverCalls = project.resolve("src/main/java/test/ServerCalls.java").readText()
        assertTrue(serverCalls.contains("LegacyServerCompat.getProfileCache(") && !serverCalls.contains("sp.getServer()"), serverCalls)
        assertTrue(serverCalls.contains("LegacyTargetSelectors.selector("), serverCalls)

        val sharedRegs = project.resolve("src/main/java/test/SharedPropsRegs.java").readText()
        assertTrue(sharedRegs.contains("useItemDescriptionPrefix().overrideDescription(MY_BLOCK.get().getDescriptionId())"), sharedRegs)
        assertTrue(sharedRegs.contains("new Item(SHARED.setId(") && sharedRegs.contains(").useItemDescriptionPrefix())"), sharedRegs)
        assertTrue(sharedRegs.substringAfter("FRESH_ITEM").contains("new Item.Properties().setId("), sharedRegs)
        assertFalse(sharedRegs.substringAfter("FRESH_ITEM").contains("useItemDescriptionPrefix"), sharedRegs)

        val setupLifecycle = project.resolve("src/main/java/test/SetupLifecycle.java").readText().replace(Regex("\\s+"), " ")
        assertFalse(setupLifecycle.contains("LegacyDeferredSetup.defer(0, () -> { firstInit();"), setupLifecycle)
        assertTrue(setupLifecycle.contains("LegacyDeferredSetup.defer(0, () -> { secondInitWithStacks(null); });"), setupLifecycle)
        assertTrue(setupLifecycle.contains("LegacyDeferredSetup.defer(0, () -> { loadEnumClass(DataHolder.class); });"), setupLifecycle)
        assertTrue(setupLifecycle.contains("LegacyDeferredSetup.defer(1, () -> { clientFollowUp(); });"), setupLifecycle)
        assertTrue(project.resolve("src/main/java/com/modporter/generated/example/v2612/lifecycle/LegacyDeferredSetup.java").exists())
    }

    @Test
    fun `migrates noise_settings initial_density_without_jaggedness to preliminary_surface_level`() {
        val project = temp.resolve("noise-settings")
        put(project, "src/main/resources/META-INF/neoforge.mods.toml", """
            modLoader="javafml"
            loaderVersion="[4,)"
            license="Apache-2.0"
            [[mods]]
            modId="example"
            version="1.0.0"
        """)
        put(project, "src/main/resources/data/example/worldgen/noise_settings/nether_like.json", """
            {
              "noise": { "min_y": 0, "height": 128, "size_horizontal": 1, "size_vertical": 2 },
              "noise_router": {
                "barrier": 0,
                "initial_density_without_jaggedness": 0,
                "final_density": 0
              }
            }
        """)
        put(project, "src/main/resources/data/example/worldgen/noise_settings/surface_like.json", """
            {
              "noise": { "min_y": -64, "height": 384, "size_horizontal": 1, "size_vertical": 2 },
              "noise_router": {
                "barrier": 0,
                "initial_density_without_jaggedness": {
                  "type": "minecraft:y_clamped_gradient",
                  "from_y": -64,
                  "to_y": 320,
                  "from_value": 1.0,
                  "to_value": -1.0
                },
                "final_density": 0
              }
            }
        """)

        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val result = Neo2612ResourcesPass(context).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        assertTrue(result.changes.any { it.ruleId == Neo2612NoiseSettings.RULE })

        val netherRouter = Json.parseToJsonElement(
            project.resolve("src/main/resources/data/example/worldgen/noise_settings/nether_like.json").readText()
        ).jsonObject.getValue("noise_router").jsonObject
        assertFalse("initial_density_without_jaggedness" in netherRouter)
        assertEquals(0.0, netherRouter.getValue("preliminary_surface_level").jsonPrimitive.double)

        val surfaceRouter = Json.parseToJsonElement(
            project.resolve("src/main/resources/data/example/worldgen/noise_settings/surface_like.json").readText()
        ).jsonObject.getValue("noise_router").jsonObject
        assertFalse("initial_density_without_jaggedness" in surfaceRouter)
        val prelim = surfaceRouter.getValue("preliminary_surface_level").jsonObject
        assertEquals("minecraft:find_top_surface", prelim.getValue("type").jsonPrimitive.content)
        assertEquals(320.0, prelim.getValue("upper_bound").jsonPrimitive.double)
        assertEquals(-64, prelim.getValue("lower_bound").jsonPrimitive.int)
        assertEquals(8, prelim.getValue("cell_height").jsonPrimitive.int)
        val density = prelim.getValue("density").jsonObject
        assertEquals("minecraft:add", density.getValue("type").jsonPrimitive.content)
        assertEquals(-0.390625, density.getValue("argument1").jsonPrimitive.double)
    }
}
