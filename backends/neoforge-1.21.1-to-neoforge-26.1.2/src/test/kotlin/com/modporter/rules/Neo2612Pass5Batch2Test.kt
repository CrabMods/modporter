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

class Neo2612Pass5Batch2Test {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, name: String, value: String) =
        root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }

    private fun runPass(
        apiStubs: Map<String, String>,
        projectFiles: Map<String, String>,
        subDir: String
    ): Pair<Path, com.modporter.core.pipeline.PassResult> {
        val caseDir = temp.resolve(subDir)
        val sdk = caseDir.resolve("sdk")
        val proj = caseDir.resolve("proj")
        put(proj, "gradle.properties", "mod_id=example\n")
        put(proj, "src/main/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\n[[mods]]\nmodId=\"example\"\n")
        apiStubs.forEach { (k, v) -> put(sdk, k, v) }
        projectFiles.forEach { (k, v) -> put(proj, k, v) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(sdk, config))
        solver.add(JavaParserTypeSolver(proj.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val pass = Neo2612ApiTypesPass(
            context = context,
            configuration = { config },
            types = { solver },
            mixins = Neo2612GeneratedMixins()
        )
        return proj to pass.apply(proj)
    }

    @Test
    fun `LegacyRenderStateShard template provides 26_1_2 shaders, targets, depth tests, and MultiTextureStateShard`() {
        val shard = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyRenderStateShard.java.template"))
            .bufferedReader().use { it.readText() }
        assertTrue(shard.contains("RENDERTYPE_ENTITY_TRANSLUCENT_CULL_SHADER"))
        assertTrue(shard.contains("RENDERTYPE_EYES_SHADER"))
        assertTrue(shard.contains("RENDERTYPE_ITEM_ENTITY_TRANSLUCENT_CULL_SHADER"))
        assertTrue(shard.contains("RENDERTYPE_ENTITY_GLINT_SHADER"))
        assertTrue(shard.contains("TRANSLUCENT_TARGET"))
        assertTrue(shard.contains("ITEM_ENTITY_TARGET"))
        assertTrue(shard.contains("EQUAL_DEPTH_TEST"))
        assertTrue(shard.contains("CompareOp.EQUAL"))
        assertTrue(shard.contains("public static class MultiTextureStateShard extends TextureStateShard"))
        assertTrue(shard.contains("boundTexCount <= 1 && samplers.contains(\"Sampler1\")"))
    }

    @Test
    fun `rewrites GlStateManager blend enums to top-level platform enums and emits zero-reflection LegacyRenderSystem overloads`() {
        val api = mapOf(
            "com/mojang/blaze3d/platform/GlStateManager.java" to """
                package com.mojang.blaze3d.platform;
                public class GlStateManager {
                    public enum SourceFactor { SRC_ALPHA, ONE }
                    public enum DestFactor { ONE, ONE_MINUS_SRC_ALPHA }
                }
            """,
            "com/mojang/blaze3d/systems/RenderSystem.java" to """
                package com.mojang.blaze3d.systems;
                import com.mojang.blaze3d.platform.GlStateManager;
                public class RenderSystem {
                    public static void enableBlend() {}
                    public static void blendFunc(GlStateManager.SourceFactor s, GlStateManager.DestFactor d) {}
                    public static void blendFuncSeparate(GlStateManager.SourceFactor s, GlStateManager.DestFactor d, GlStateManager.SourceFactor sa, GlStateManager.DestFactor da) {}
                }
            """
        )
        val (proj, res) = runPass(
            api,
            mapOf(
                "src/main/java/com/example/BlendUser.java" to """
                    package com.example;
                    import com.mojang.blaze3d.platform.GlStateManager;
                    import com.mojang.blaze3d.systems.RenderSystem;
                    public class BlendUser {
                        public enum LocalHolder {;
                            public enum SourceFactor { CUSTOM }
                        }
                        public void setup() {
                            RenderSystem.enableBlend();
                            RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
                            RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA, GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
                        }
                        public LocalHolder.SourceFactor localOnly() {
                            return LocalHolder.SourceFactor.CUSTOM;
                        }
                    }
                """
            ),
            "gl-blend-enums"
        )
        assertTrue(res.errors.isEmpty(), res.errors.toString())
        val out = proj.resolve("src/main/java/com/example/BlendUser.java").readText()
        assertFalse(out.contains("GlStateManager.SourceFactor"), out)
        assertFalse(out.contains("GlStateManager.DestFactor"), out)
        assertTrue(out.contains("com.mojang.blaze3d.platform.SourceFactor.SRC_ALPHA"), out)
        assertTrue(out.contains("com.mojang.blaze3d.platform.DestFactor.ONE_MINUS_SRC_ALPHA"), out)
        assertTrue(out.contains("LocalHolder.SourceFactor.CUSTOM"), out)
        val rs = proj.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyRenderSystem.java").readText()
        assertTrue(rs.contains("com.mojang.blaze3d.platform.SourceFactor srcRgb"), rs)
        assertTrue(rs.contains("com.mojang.blaze3d.platform.DestFactor dstAlpha"), rs)
        assertFalse(rs.contains("java.lang.reflect"), rs)
    }

    @Test
    fun `bridges LiquidBlockRenderer subclass and BlockRenderDispatcher liquidBlockRenderer swaps without reflection`() {
        val api = mapOf(
            "com/mojang/blaze3d/vertex/VertexConsumer.java" to "package com.mojang.blaze3d.vertex; public interface VertexConsumer {}",
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
            "net/minecraft/world/level/BlockAndTintGetter.java" to "package net.minecraft.world.level; public interface BlockAndTintGetter {}",
            "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
            "net/minecraft/world/level/material/FluidState.java" to "package net.minecraft.world.level.material; public class FluidState {}",
            "net/minecraft/client/renderer/block/LiquidBlockRenderer.java" to """
                package net.minecraft.client.renderer.block;
                import com.mojang.blaze3d.vertex.VertexConsumer;
                import net.minecraft.core.BlockPos;
                import net.minecraft.world.level.BlockAndTintGetter;
                import net.minecraft.world.level.block.state.BlockState;
                import net.minecraft.world.level.material.FluidState;
                public class LiquidBlockRenderer {
                    public void tesselate(BlockAndTintGetter l, BlockPos p, VertexConsumer c, BlockState b, FluidState f) {}
                }
            """,
            "net/minecraft/client/renderer/block/BlockRenderDispatcher.java" to """
                package net.minecraft.client.renderer.block;
                public class BlockRenderDispatcher {
                    public LiquidBlockRenderer liquidBlockRenderer;
                }
            """,
            "net/minecraft/client/Minecraft.java" to """
                package net.minecraft.client;
                import net.minecraft.client.renderer.block.BlockRenderDispatcher;
                public class Minecraft {
                    public static Minecraft getInstance() { return null; }
                    public BlockRenderDispatcher getBlockRenderer() { return null; }
                }
            """
        )
        val (proj, res) = runPass(
            api,
            mapOf(
                "src/main/java/com/example/CustomFluidRenderer.java" to """
                    package com.example;
                    import com.mojang.blaze3d.vertex.VertexConsumer;
                    import net.minecraft.client.renderer.block.LiquidBlockRenderer;
                    import net.minecraft.core.BlockPos;
                    import net.minecraft.world.level.BlockAndTintGetter;
                    import net.minecraft.world.level.block.state.BlockState;
                    import net.minecraft.world.level.material.FluidState;
                    public class CustomFluidRenderer extends LiquidBlockRenderer {
                        @Override
                        public void tesselate(BlockAndTintGetter l, BlockPos p, VertexConsumer c, BlockState b, FluidState f) {
                            super.tesselate(l, p, c, b, f);
                        }
                    }
                """,
                "src/main/java/com/example/FluidSwapper.java" to """
                    package com.example;
                    import net.minecraft.client.Minecraft;
                    import net.minecraft.client.renderer.block.LiquidBlockRenderer;
                    public class FluidSwapper {
                        private LiquidBlockRenderer prev;
                        public void swap(boolean custom) {
                            if (custom) {
                                prev = Minecraft.getInstance().getBlockRenderer().liquidBlockRenderer;
                                Minecraft.getInstance().getBlockRenderer().liquidBlockRenderer = new CustomFluidRenderer();
                            } else if (prev != null) {
                                Minecraft.getInstance().getBlockRenderer().liquidBlockRenderer = prev;
                            }
                        }
                    }
                """
            ),
            "liquid-block-renderer"
        )
        assertTrue(res.errors.isEmpty(), res.errors.toString())
        val rendererOut = proj.resolve("src/main/java/com/example/CustomFluidRenderer.java").readText()
        val swapperOut = proj.resolve("src/main/java/com/example/FluidSwapper.java").readText()
        assertTrue(rendererOut.contains("LegacyLiquidBlockRenderer"), rendererOut)
        assertFalse(swapperOut.contains(".liquidBlockRenderer"), swapperOut)
        assertTrue(swapperOut.contains("LegacyLiquidBlockRenderer.current()"), swapperOut)
        assertTrue(swapperOut.contains("LegacyLiquidBlockRenderer.setCurrent(new CustomFluidRenderer())"), swapperOut)
        assertTrue(swapperOut.contains("LegacyLiquidBlockRenderer.setCurrent(prev)"), swapperOut)
        val bridge = proj.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyLiquidBlockRenderer.java")
        assertTrue(bridge.exists())
        assertFalse(bridge.readText().contains("java.lang.reflect"))
    }

    @Test
    fun `bridges GameRenderer post-effect calls and leaves unrelated loadEffect calls intact`() {
        val api = mapOf(
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
            "net/minecraft/client/renderer/PostChain.java" to "package net.minecraft.client.renderer; public class PostChain { public String getName() { return \"\"; } }",
            "net/minecraft/client/renderer/GameRenderer.java" to """
                package net.minecraft.client.renderer;
                import net.minecraft.resources.ResourceLocation;
                public class GameRenderer {
                    public void loadEffect(ResourceLocation id) {}
                    public PostChain currentEffect() { return null; }
                    public void shutdownEffect() {}
                }
            """
        )
        val (proj, res) = runPass(
            api,
            mapOf(
                "src/main/java/com/example/PostUser.java" to """
                    package com.example;
                    import net.minecraft.client.renderer.GameRenderer;
                    import net.minecraft.resources.ResourceLocation;
                    public class PostUser {
                        public void loadEffect(ResourceLocation id) {}
                        public void toggle(GameRenderer gr, ResourceLocation loc) {
                            gr.loadEffect(loc);
                            if (gr.currentEffect() != null && gr.currentEffect().getName().equals("x")) {
                                gr.shutdownEffect();
                            }
                            this.loadEffect(loc);
                        }
                    }
                """
            ),
            "post-effects"
        )
        assertTrue(res.errors.isEmpty(), res.errors.toString())
        val out = proj.resolve("src/main/java/com/example/PostUser.java").readText()
        assertTrue(out.contains("LegacyPostEffects.loadEffect(gr, loc)"), out)
        assertTrue(out.contains("LegacyPostEffects.currentEffect(gr)"), out)
        assertTrue(out.contains("gr.clearPostEffect()"), out)
        assertTrue(out.contains("this.loadEffect(loc)"), out)
        assertTrue(proj.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyPostEffects.java").exists())
    }

    @Test
    fun `rewrites RenderNameTagEvent CanRender listeners and 7-arg constructors while preserving DoRender-like listeners`() {
        val api = mapOf(
            "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack {}",
            "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public interface Component {}",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity { public Component getDisplayName() { return null; } }",
            "net/minecraft/client/renderer/MultiBufferSource.java" to "package net.minecraft.client.renderer; public interface MultiBufferSource {}",
            "net/minecraft/client/renderer/entity/EntityRenderer.java" to "package net.minecraft.client.renderer.entity; public class EntityRenderer<T> {}",
            "net/neoforged/bus/api/SubscribeEvent.java" to "package net.neoforged.bus.api; public @interface SubscribeEvent {}",
            "net/neoforged/neoforge/common/util/TriState.java" to "package net.neoforged.neoforge.common.util; public enum TriState { TRUE, FALSE, DEFAULT }",
            "net/neoforged/neoforge/client/event/RenderNameTagEvent.java" to """
                package net.neoforged.neoforge.client.event;
                import com.mojang.blaze3d.vertex.PoseStack;
                import net.minecraft.client.renderer.MultiBufferSource;
                import net.minecraft.client.renderer.entity.EntityRenderer;
                import net.minecraft.network.chat.Component;
                import net.minecraft.world.entity.Entity;
                import net.neoforged.neoforge.common.util.TriState;
                public class RenderNameTagEvent {
                    public RenderNameTagEvent(Entity e, Component c, EntityRenderer<?> r, PoseStack p, MultiBufferSource b, int l, float pt) {}
                    public Entity getEntity() { return null; }
                    public void setCanRender(TriState s) {}
                    public PoseStack getPoseStack() { return null; }
                }
            """
        )
        val (proj, res) = runPass(
            api,
            mapOf(
                "src/main/java/com/example/NameTagCases.java" to """
                    package com.example;
                    import com.mojang.blaze3d.vertex.PoseStack;
                    import net.minecraft.client.renderer.MultiBufferSource;
                    import net.minecraft.client.renderer.entity.EntityRenderer;
                    import net.minecraft.world.entity.Entity;
                    import net.neoforged.bus.api.SubscribeEvent;
                    import net.neoforged.neoforge.client.event.RenderNameTagEvent;
                    import net.neoforged.neoforge.common.util.TriState;
                    public class NameTagCases {
                        @SubscribeEvent
                        public void onCanRender(RenderNameTagEvent event) {
                            if (event.getEntity() != null) {
                                event.setCanRender(TriState.FALSE);
                            }
                        }
                        public void usesPoseStack(RenderNameTagEvent event) {
                            PoseStack ps = event.getPoseStack();
                        }
                        public void fire(Entity e, EntityRenderer<?> r, PoseStack ps, MultiBufferSource buf, int light, float pt) {
                            RenderNameTagEvent ev = new RenderNameTagEvent(e, e.getDisplayName(), r, ps, buf, light, pt);
                        }
                    }
                """
            ),
            "render-nametag"
        )
        assertTrue(res.errors.isEmpty(), res.errors.toString())
        val out = proj.resolve("src/main/java/com/example/NameTagCases.java").readText()
        assertTrue(out.contains("public void onCanRender(net.neoforged.neoforge.client.event.RenderNameTagEvent.CanRender event)"), out)
        assertTrue(out.contains("public void usesPoseStack(RenderNameTagEvent event)"), out)
        assertTrue(out.contains("new net.neoforged.neoforge.client.event.RenderNameTagEvent.CanRender(e, r.createRenderState(), e.getDisplayName(), r, pt)"), out)
    }

    @Test
    fun `bridges elytraRotX Y Z, Entity walkDist and walkDistO, TextureSheetParticle pickSprite, and LlamaSpitModel type args`() {
        val api = mapOf(
            "net/minecraft/world/entity/Entity.java" to """
                package net.minecraft.world.entity;
                public class Entity {
                    public float walkDist;
                    public float walkDistO;
                }
            """,
            "net/minecraft/client/player/AbstractClientPlayer.java" to """
                package net.minecraft.client.player;
                import net.minecraft.world.entity.Entity;
                public class AbstractClientPlayer extends Entity {
                    public float elytraRotX;
                    public float elytraRotY;
                    public float elytraRotZ;
                }
            """,
            "net/minecraft/util/RandomSource.java" to "package net.minecraft.util; public interface RandomSource {}",
            "net/minecraft/client/particle/SpriteSet.java" to "package net.minecraft.client.particle; import net.minecraft.util.RandomSource; public interface SpriteSet { Object get(RandomSource r); }",
            "net/minecraft/client/particle/TextureSheetParticle.java" to """
                package net.minecraft.client.particle;
                import net.minecraft.util.RandomSource;
                public class TextureSheetParticle {
                    protected RandomSource random;
                    public void pickSprite(SpriteSet sprites) {}
                    public void setSprite(Object s) {}
                }
            """,
            "net/minecraft/client/particle/SimpleAnimatedParticle.java" to """
                package net.minecraft.client.particle;
                public class SimpleAnimatedParticle extends TextureSheetParticle {}
            """,
            "net/minecraft/client/model/LlamaSpitModel.java" to "package net.minecraft.client.model; public class LlamaSpitModel<T> { public LlamaSpitModel(Object root) {} }",
            "net/minecraft/world/entity/projectile/LlamaSpit.java" to "package net.minecraft.world.entity.projectile; public class LlamaSpit {}"
        )
        val (proj, res) = runPass(
            api,
            mapOf(
                "src/main/java/com/example/ClientCases.java" to """
                    package com.example;
                    import net.minecraft.client.model.LlamaSpitModel;
                    import net.minecraft.client.particle.SpriteSet;
                    import net.minecraft.client.particle.TextureSheetParticle;
                    import net.minecraft.client.player.AbstractClientPlayer;
                    import net.minecraft.world.entity.Entity;
                    import net.minecraft.world.entity.projectile.LlamaSpit;
                    public class ClientCases {
                        private final LlamaSpitModel<LlamaSpit> model = new LlamaSpitModel<>(null);
                        public float fakeWalkDist(FakeHolder h) { return h.walkDist; }
                        public static class FakeHolder { public float walkDist; }
                        public float read(AbstractClientPlayer p) {
                            p.elytraRotX = p.elytraRotX + 0.1F;
                            return p.elytraRotX + p.walkDist + p.walkDistO;
                        }
                        public static class SubEntity extends Entity {
                            public float both() { return walkDist + walkDistO; }
                        }
                        public static class MyParticle extends net.minecraft.client.particle.SimpleAnimatedParticle {
                            public void init(SpriteSet sprites) {
                                this.pickSprite(sprites);
                            }
                            public static void initExternal(MyParticle particle, SpriteSet sprites) {
                                particle.pickSprite(sprites);
                            }
                        }
                    }
                """
            ),
            "client-misc-batch2"
        )
        assertTrue(res.errors.isEmpty(), res.errors.toString())
        val out = proj.resolve("src/main/java/com/example/ClientCases.java").readText()
        assertTrue(out.contains("net.minecraft.client.model.animal.llama.LlamaSpitModel"), out)
        assertFalse(out.contains("LlamaSpitModel<"), out)
        assertTrue(out.contains("LegacyElytraRotations.setRotX(p, com.modporter.generated.example.v2612.client.LegacyElytraRotations.getRotX(p) + 0.1F)"), out)
        assertTrue(out.contains("p.moveDist"), out)
        assertTrue(out.contains("LegacyEntityWalkDist.walkDistO(p)"), out)
        assertTrue(out.contains("return moveDist + com.modporter.generated.example.v2612.compat.LegacyEntityWalkDist.walkDistO(this);"), out)
        assertTrue(out.contains("return h.walkDist;"), out)
        assertTrue(out.contains("this.setSprite(sprites.get(this.random))"), out)
        assertTrue(out.contains("particle.setSprite(sprites.get(net.minecraft.util.RandomSource.create()))"), out)
    }

    @Test
    fun `rewrites ItemRenderer getArmorFoilBuffer even outside legacy entity renderers`() {
        val api = mapOf(
            "net/minecraft/client/renderer/MultiBufferSource.java" to "package net.minecraft.client.renderer; public interface MultiBufferSource {}",
            "net/minecraft/client/renderer/RenderType.java" to "package net.minecraft.client.renderer; public class RenderType {}",
            "com/mojang/blaze3d/vertex/VertexConsumer.java" to "package com.mojang.blaze3d.vertex; public interface VertexConsumer {}",
            "net/minecraft/client/renderer/entity/ItemRenderer.java" to """
                package net.minecraft.client.renderer.entity;
                import com.mojang.blaze3d.vertex.VertexConsumer;
                import net.minecraft.client.renderer.MultiBufferSource;
                import net.minecraft.client.renderer.RenderType;
                public class ItemRenderer {
                    public static VertexConsumer getArmorFoilBuffer(MultiBufferSource b, RenderType t, boolean foil) { return null; }
                }
            """
        )
        val (proj, res) = runPass(
            api,
            mapOf(
                "src/main/java/com/example/EventArmorOverlay.java" to """
                    package com.example;
                    import com.mojang.blaze3d.vertex.VertexConsumer;
                    import net.minecraft.client.renderer.MultiBufferSource;
                    import net.minecraft.client.renderer.RenderType;
                    import net.minecraft.client.renderer.entity.ItemRenderer;
                    public class EventArmorOverlay {
                        public VertexConsumer buffer(MultiBufferSource src, RenderType type, boolean foil) {
                            return ItemRenderer.getArmorFoilBuffer(src, type, foil);
                        }
                    }
                """
            ),
            "armor-foil-outside-renderer"
        )
        assertTrue(res.errors.isEmpty(), res.errors.toString())
        val out = proj.resolve("src/main/java/com/example/EventArmorOverlay.java").readText()
        assertTrue(out.contains("LegacyEntityItemRenderer.getArmorFoilBuffer(src, type, foil)"), out)
        assertFalse(out.contains("import net.minecraft.client.renderer.entity.ItemRenderer;"), out)
    }
}
