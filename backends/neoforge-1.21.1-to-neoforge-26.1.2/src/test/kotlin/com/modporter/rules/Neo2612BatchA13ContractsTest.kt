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
import com.modporter.rules.neoforge1211to2612.Neo2612Resolution
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BatchA13ContractsTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, rel: String, text: String): Path =
        root.resolve(rel).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }

    private fun runPasses(root: Path, api: Path): com.modporter.core.pipeline.PassResult {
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
        val mixins = com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins()
        val apiResult = Neo2612ApiTypesPass(context, { config }, { solver }, mixins = mixins).apply(root)
        if (apiResult.errors.isEmpty()) {
            val res = Neo2612ResourcesPass(context, mixins = mixins).apply(root)
            assertTrue(res.errors.isEmpty(), res.errors.joinToString())
        }
        return apiResult
    }

    @Test
    fun `enum constant list lambda resolves lambda parameter without raw reflection`() {
        val root = temp.resolve("enum-lambda").createDirectories()
        val api = temp.resolve("enum-api").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/main/java/example/TimerObj.java", "package example; public class TimerObj { public int value() { return 1; } }")
        val enumPath = put(root, "src/main/java/example/Mode.java", """
            package example;
            import java.util.List;
            import java.util.function.BiConsumer;
            public enum Mode {
                FIRST(List.of((s, t) -> { int v = t.value(); }));
                Mode(List<BiConsumer<String, TimerObj>> actions) {}
            }
        """)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val cu = com.github.javaparser.JavaParser(config).parse(enumPath).result.orElseThrow()
        val call = cu.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java).single { it.nameAsString == "value" }
        val resolved = Neo2612Resolution.method(call, solver)
        assertEquals("example.TimerObj", resolved.declaringType().qualifiedName)
    }

    @Test
    fun `negative HUD blitOffset accepted while screen or positive blitOffset refused`() {
        val root = temp.resolve("hud-blit").createDirectories()
        val api = temp.resolve("hud-api").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation {}")
        put(api, "com/mojang/blaze3d/systems/RenderSystem.java", "package com.mojang.blaze3d.systems; public class RenderSystem { public static void disableDepthTest() {} public static void enableDepthTest() {} }")
        put(api, "net/minecraft/client/gui/GuiGraphics.java", """
            package net.minecraft.client.gui;
            import net.minecraft.resources.ResourceLocation;
            public class GuiGraphics {
                public void blit(ResourceLocation t, int x, int y, int z, float u, float v, int w, int h, int tw, int th) {}
            }
        """)
        put(root, "src/main/java/example/Hud.java", """
            package example;
            import com.mojang.blaze3d.systems.RenderSystem;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.resources.ResourceLocation;
            public class Hud {
                public static void onBossBar(GuiGraphics gg, ResourceLocation tex) {
                    draw(gg, tex);
                }
                public static void draw(GuiGraphics gg, ResourceLocation tex) {
                    gg.blit(tex, 0, 0, -90, 0, 0, 10, 10, 16, 16);
                }
                public static void overlay(GuiGraphics gg, ResourceLocation tex) {
                    RenderSystem.disableDepthTest();
                    gg.blit(tex, 0, 0, -90, 0, 0, 10, 10, 16, 16);
                    RenderSystem.enableDepthTest();
                }
            }
        """)
        val result = runPasses(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = root.resolve("src/main/java/example/Hud.java").readText()
        assertFalse(out.contains("-90"), out)
    }

    @Test
    fun `component backed item stack handler rebases onto ItemAccessItemHandler`() {
        val root = temp.resolve("comp-item").createDirectories()
        val api = temp.resolve("comp-api").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(api, "net/minecraft/core/component/DataComponentType.java", "package net.minecraft.core.component; public class DataComponentType<T> {}")
        put(api, "net/minecraft/core/component/DataComponents.java", "package net.minecraft.core.component; public class DataComponents { public static final DataComponentType<net.minecraft.world.item.component.ItemContainerContents> CONTAINER = new DataComponentType<>(); }")
        put(api, "net/minecraft/world/item/component/ItemContainerContents.java", "package net.minecraft.world.item.component; public class ItemContainerContents { public static final ItemContainerContents EMPTY = new ItemContainerContents(); public void copyInto(Object o) {} public static ItemContainerContents fromItems(Object o) { return EMPTY; } }")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack { public <T> T getOrDefault(net.minecraft.core.component.DataComponentType<T> c, T d) { return d; } public <T> void set(net.minecraft.core.component.DataComponentType<T> c, T v) {} }")
        put(api, "net/minecraft/world/level/ItemLike.java", "package net.minecraft.world.level; public interface ItemLike {}")
        put(api, "net/neoforged/neoforge/items/IItemHandler.java", "package net.neoforged.neoforge.items; public interface IItemHandler {}")
        put(api, "net/neoforged/neoforge/items/ItemStackHandler.java", "package net.neoforged.neoforge.items; public class ItemStackHandler implements IItemHandler { protected Object stacks; public ItemStackHandler(int size) {} protected void onContentsChanged(int slot) {} }")
        put(api, "net/neoforged/neoforge/capabilities/Capabilities.java", "package net.neoforged.neoforge.capabilities; public class Capabilities { public static class ItemHandler { public static final Object ITEM = new Object(); } }")
        put(api, "net/neoforged/neoforge/capabilities/RegisterCapabilitiesEvent.java", "package net.neoforged.neoforge.capabilities; public class RegisterCapabilitiesEvent { public interface ICap<T, C> { Object apply(T o, C c); } public <T, C> void registerItem(Object cap, ICap<T, C> cb, net.minecraft.world.level.ItemLike... items) {} }")
        put(root, "src/main/java/example/PouchItem.java", """
            package example;
            import net.minecraft.core.component.DataComponents;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.component.ItemContainerContents;
            import net.minecraft.world.level.ItemLike;
            import net.neoforged.neoforge.capabilities.Capabilities;
            import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
            import net.neoforged.neoforge.items.ItemStackHandler;
            public class PouchItem {
                public static void register(RegisterCapabilitiesEvent event, ItemLike item) {
                    event.registerItem(Capabilities.ItemHandler.ITEM, (stack, context) -> new PouchHandler(stack, 9), item);
                }
                private static class PouchHandler extends ItemStackHandler {
                    private final ItemStack container;
                    public PouchHandler(ItemStack container, int size) {
                        super(size);
                        this.container = container;
                        container.getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY).copyInto(stacks);
                    }
                    @Override
                    protected void onContentsChanged(int slot) {
                        container.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(stacks));
                    }
                }
            }
        """)
        val result = runPasses(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = root.resolve("src/main/java/example/PouchItem.java").readText()
        assertTrue(out.contains("Capabilities.Item.ITEM"), out)
        assertTrue(out.contains("new PouchHandler(context, 9)"), out)
        assertTrue(out.contains("extends net.neoforged.neoforge.transfer.item.ItemAccessItemHandler"), out)
        assertTrue(out.contains("ItemAccess access"), out)
        assertFalse(out.contains("onContentsChanged"), out)
    }

    @Test
    fun `block colors accessor retires cleanly and direct getColor routes to LegacyBlockTints`() {
        val root = temp.resolve("block-colors").createDirectories()
        val api = temp.resolve("bc-api").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/main/resources/example.mixins.json", """{"required":true,"package":"example.mixin","client":["BlockColorsAccessor"]}""")
        put(api, "org/spongepowered/asm/mixin/Mixin.java", "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?> value(); }")
        put(api, "org/spongepowered/asm/mixin/gen/Accessor.java", "package org.spongepowered.asm.mixin.gen; public @interface Accessor { String value(); }")
        put(api, "net/minecraft/core/BlockPos.java", "package net.minecraft.core; public class BlockPos {}")
        put(api, "net/minecraft/world/level/BlockAndTintGetter.java", "package net.minecraft.world.level; public interface BlockAndTintGetter {}")
        put(api, "net/minecraft/world/level/block/state/BlockState.java", "package net.minecraft.world.level.block.state; public class BlockState {}")
        put(api, "net/minecraft/world/level/block/Block.java", "package net.minecraft.world.level.block; public class Block { public net.minecraft.world.level.block.state.BlockState defaultBlockState() { return null; } }")
        put(api, "net/minecraft/client/color/block/BlockColor.java", "package net.minecraft.client.color.block; public interface BlockColor { int getColor(net.minecraft.world.level.block.state.BlockState s, net.minecraft.world.level.BlockAndTintGetter l, net.minecraft.core.BlockPos p, int i); }")
        put(api, "net/minecraft/client/color/block/BlockColors.java", "package net.minecraft.client.color.block; public class BlockColors { public int getColor(net.minecraft.world.level.block.state.BlockState s, net.minecraft.world.level.BlockAndTintGetter l, net.minecraft.core.BlockPos p, int i) { return 0; } }")
        put(api, "net/neoforged/neoforge/client/event/RegisterColorHandlersEvent.java", "package net.neoforged.neoforge.client.event; import net.minecraft.client.color.block.*; import net.minecraft.world.level.block.Block; public class RegisterColorHandlersEvent { public static class Block { public BlockColors getBlockColors() { return null; } public void register(BlockColor c, net.minecraft.world.level.block.Block... b) {} } }")
        put(root, "src/main/java/example/mixin/BlockColorsAccessor.java", """
            package example.mixin;
            import java.util.Map;
            import net.minecraft.client.color.block.BlockColor;
            import net.minecraft.client.color.block.BlockColors;
            import net.minecraft.world.level.block.Block;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            @Mixin(BlockColors.class)
            public interface BlockColorsAccessor {
                @Accessor("blockColors")
                Map<Block, BlockColor> getBlockColorsMap();
            }
        """)
        put(root, "src/main/java/example/Colors.java", """
            package example;
            import example.mixin.BlockColorsAccessor;
            import java.util.Map;
            import net.minecraft.client.color.block.BlockColor;
            import net.minecraft.world.level.BlockAndTintGetter;
            import net.minecraft.world.level.block.Block;
            import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;
            public class Colors {
                public static Block TARGET;
                public static void register(RegisterColorHandlersEvent.Block event) {
                    Map<Block, BlockColor> existing = ((BlockColorsAccessor) event.getBlockColors()).getBlockColorsMap();
                    BlockColor orig = existing.get(TARGET);
                    event.register((s, l, p, t) -> orig.getColor(s, l, p, t), TARGET);
                }
                public static int sample(net.minecraft.client.color.block.BlockColors colors, net.minecraft.world.level.block.state.BlockState s, BlockAndTintGetter l, net.minecraft.core.BlockPos p) {
                    return colors.getColor(s, l, p, 0);
                }
                public static int itemSample(net.minecraft.client.color.block.BlockColors colors, net.minecraft.world.level.block.state.BlockState s) {
                    return colors.getColor(s, (BlockAndTintGetter) null, null, 0);
                }
            }
        """)
        val result = runPasses(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertFalse(root.resolve("src/main/java/example/mixin/BlockColorsAccessor.java").exists())
        val mixinsJson = root.resolve("src/main/resources/example.mixins.json").readText()
        assertFalse(mixinsJson.contains("BlockColorsAccessor"), mixinsJson)
        val out = root.resolve("src/main/java/example/Colors.java").readText()
        assertTrue(out.contains("LegacyBlockTints.blockColorsView(event)"), out)
        assertTrue(out.contains("LegacyBlockTints.getColor(colors, s, l, p, 0)"), out)
        assertFalse(out.contains("LegacyBlockTints.getColor(colors, s, (BlockAndTintGetter) null"), out)
    }

    @Test
    fun `effect rendering inventory screen rebases cleanly`() {
        val root = temp.resolve("effect-screen").createDirectories()
        val api = temp.resolve("es-api").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(api, "net/minecraft/network/chat/Component.java", "package net.minecraft.network.chat; public class Component {}")
        put(api, "net/minecraft/world/entity/player/Inventory.java", "package net.minecraft.world.entity.player; public class Inventory {}")
        put(api, "net/minecraft/world/inventory/AbstractContainerMenu.java", "package net.minecraft.world.inventory; public class AbstractContainerMenu {}")
        put(api, "net/minecraft/client/gui/GuiGraphics.java", "package net.minecraft.client.gui; public class GuiGraphics {}")
        put(api, "net/minecraft/client/gui/screens/Screen.java", "package net.minecraft.client.gui.screens; public class Screen { public void render(net.minecraft.client.gui.GuiGraphics g, int x, int y, float p) {} public void renderBackground(net.minecraft.client.gui.GuiGraphics g, int x, int y, float p) {} }")
        put(api, "net/minecraft/client/gui/screens/inventory/AbstractContainerScreen.java", "package net.minecraft.client.gui.screens.inventory; public abstract class AbstractContainerScreen<T> extends net.minecraft.client.gui.screens.Screen { public AbstractContainerScreen(T m, net.minecraft.world.entity.player.Inventory i, net.minecraft.network.chat.Component c) {} protected abstract void renderBg(net.minecraft.client.gui.GuiGraphics g, float p, int x, int y); }")
        put(api, "net/minecraft/client/gui/screens/inventory/EffectRenderingInventoryScreen.java", "package net.minecraft.client.gui.screens.inventory; public abstract class EffectRenderingInventoryScreen<T> extends AbstractContainerScreen<T> { public EffectRenderingInventoryScreen(T m, net.minecraft.world.entity.player.Inventory i, net.minecraft.network.chat.Component c) { super(m, i, c); } }")
        put(root, "src/main/java/example/MyMenu.java", "package example; public class MyMenu extends net.minecraft.world.inventory.AbstractContainerMenu {}")
        put(root, "src/main/java/example/MyScreen.java", """
            package example;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.screens.inventory.EffectRenderingInventoryScreen;
            import net.minecraft.network.chat.Component;
            import net.minecraft.world.entity.player.Inventory;
            public class MyScreen extends EffectRenderingInventoryScreen<MyMenu> {
                public MyScreen(MyMenu m, Inventory inv, Component c) { super(m, inv, c); }
                @Override protected void renderBg(GuiGraphics g, float p, int x, int y) {}
            }
        """)
        val result = runPasses(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = root.resolve("src/main/java/example/MyScreen.java").readText()
        assertTrue(out.contains("LegacyEffectRenderingInventoryScreen<MyMenu>"), out)
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/client/gui/LegacyEffectRenderingInventoryScreen.java").exists())
    }

    @Test
    fun `shadowRadius accessor helper and HeadedModel CustomHeadLayer pass cleanly`() {
        val root = temp.resolve("shadow-head").createDirectories()
        val api = temp.resolve("sh-api").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(api, "org/spongepowered/asm/mixin/Mixin.java", "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?> value(); }")
        put(api, "org/spongepowered/asm/mixin/gen/Accessor.java", "package org.spongepowered.asm.mixin.gen; public @interface Accessor { String value(); }")
        put(api, "net/minecraft/world/entity/Entity.java", "package net.minecraft.world.entity; public class Entity {}")
        put(api, "net/minecraft/world/entity/LivingEntity.java", "package net.minecraft.world.entity; public class LivingEntity extends Entity {}")
        put(api, "net/minecraft/world/entity/Mob.java", "package net.minecraft.world.entity; public class Mob extends LivingEntity {}")
        put(api, "net/minecraft/world/entity/player/Player.java", "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.LivingEntity {}")
        put(api, "net/minecraft/client/model/geom/ModelPart.java", "package net.minecraft.client.model.geom; public class ModelPart {}")
        put(api, "net/minecraft/client/model/geom/EntityModelSet.java", "package net.minecraft.client.model.geom; public class EntityModelSet {}")
        put(api, "net/minecraft/client/model/EntityModel.java", "package net.minecraft.client.model; public abstract class EntityModel<T extends net.minecraft.world.entity.Entity> {}")
        put(api, "net/minecraft/client/model/HeadedModel.java", "package net.minecraft.client.model; public interface HeadedModel { net.minecraft.client.model.geom.ModelPart getHead(); }")
        put(api, "net/minecraft/client/renderer/ItemInHandRenderer.java", "package net.minecraft.client.renderer; public class ItemInHandRenderer {}")
        put(api, "net/minecraft/client/renderer/entity/RenderLayerParent.java", "package net.minecraft.client.renderer.entity; public interface RenderLayerParent<T, M> {}")
        put(api, "net/minecraft/client/renderer/entity/EntityRenderer.java", "package net.minecraft.client.renderer.entity; public abstract class EntityRenderer<T> { protected float shadowRadius; }")
        put(api, "net/minecraft/client/renderer/entity/EntityRendererProvider.java", "package net.minecraft.client.renderer.entity; public interface EntityRendererProvider<T> { class Context { public net.minecraft.client.model.geom.EntityModelSet getModelSet() { return null; } public net.minecraft.client.renderer.ItemInHandRenderer getItemInHandRenderer() { return null; } } }")
        put(api, "net/minecraft/client/renderer/entity/LivingEntityRenderer.java", "package net.minecraft.client.renderer.entity; public abstract class LivingEntityRenderer<T extends net.minecraft.world.entity.LivingEntity, M extends net.minecraft.client.model.EntityModel<T>> extends EntityRenderer<T> implements RenderLayerParent<T, M> { public LivingEntityRenderer(EntityRendererProvider.Context c, M m, float f) {} protected void addLayer(Object l) {} }")
        put(api, "net/minecraft/client/renderer/entity/MobRenderer.java", "package net.minecraft.client.renderer.entity; public abstract class MobRenderer<T extends net.minecraft.world.entity.Mob, M extends net.minecraft.client.model.EntityModel<T>> extends LivingEntityRenderer<T, M> { public MobRenderer(EntityRendererProvider.Context c, M m, float f) { super(c, m, f); } }")
        put(api, "net/minecraft/client/renderer/entity/player/PlayerRenderer.java", "package net.minecraft.client.renderer.entity.player; public class PlayerRenderer extends net.minecraft.client.renderer.entity.LivingEntityRenderer<net.minecraft.world.entity.player.Player, net.minecraft.client.model.EntityModel<net.minecraft.world.entity.player.Player>> { public PlayerRenderer() { super(null, null, 0.5F); } }")
        put(api, "net/minecraft/client/renderer/entity/layers/RenderLayer.java", "package net.minecraft.client.renderer.entity.layers; public abstract class RenderLayer<T, M> { public RenderLayer(net.minecraft.client.renderer.entity.RenderLayerParent<T, M> p) {} }")
        put(api, "net/minecraft/client/renderer/entity/layers/CustomHeadLayer.java", "package net.minecraft.client.renderer.entity.layers; public class CustomHeadLayer<T, M> extends RenderLayer<T, M> { public CustomHeadLayer(net.minecraft.client.renderer.entity.RenderLayerParent<T, M> p, net.minecraft.client.model.geom.EntityModelSet s, net.minecraft.client.renderer.ItemInHandRenderer r) { super(p); } }")
        put(api, "net/neoforged/neoforge/client/event/RenderPlayerEvent.java", "package net.neoforged.neoforge.client.event; public class RenderPlayerEvent { public static class Pre { public net.minecraft.client.renderer.entity.player.PlayerRenderer getRenderer() { return null; } } }")
        put(root, "src/main/java/example/EntityRendererAccessor.java", """
            package example;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            @Mixin(EntityRenderer.class)
            public interface EntityRendererAccessor {
                @Accessor("shadowRadius")
                void setShadow(float r);
            }
        """)
        put(root, "src/main/java/example/ShadowHooks.java", """
            package example;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.client.renderer.entity.player.PlayerRenderer;
            import net.neoforged.neoforge.client.event.RenderPlayerEvent;
            public class ShadowHooks {
                public static void adjust(EntityRenderer<?> r) { ((EntityRendererAccessor) r).setShadow(0.0F); }
                public static void onPlayer(RenderPlayerEvent.Pre event) {
                    PlayerRenderer r = event.getRenderer();
                    adjust(r);
                }
            }
        """)
        put(root, "src/main/java/example/HeadedModelMob.java", """
            package example;
            import net.minecraft.client.model.EntityModel;
            import net.minecraft.client.model.HeadedModel;
            import net.minecraft.client.model.geom.ModelPart;
            import net.minecraft.world.entity.Mob;
            public class HeadedModelMob extends EntityModel<Mob> implements HeadedModel {
                @Override public ModelPart getHead() { return null; }
            }
        """)
        put(root, "src/main/java/example/HeadMobRenderer.java", """
            package example;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.client.renderer.entity.MobRenderer;
            import net.minecraft.client.renderer.entity.layers.CustomHeadLayer;
            import net.minecraft.world.entity.Mob;
            public class HeadMobRenderer extends MobRenderer<Mob, HeadedModelMob> {
                public HeadMobRenderer(EntityRendererProvider.Context ctx, HeadedModelMob m) {
                    super(ctx, m, 0.5F);
                    this.addLayer(new CustomHeadLayer<>(this, ctx.getModelSet(), ctx.getItemInHandRenderer()));
                }
            }
        """)
        val result = runPasses(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/client/entity/LegacyCustomHeadLayer.java").exists())
        val listener = root.resolve("src/main/java/example/ShadowHooks.java").readText()
        assertTrue(listener.contains("EntityRenderer<?, ?> r"), listener)
        assertFalse(listener.contains("PlayerRenderer r"), listener)
    }

    @Test
    fun `block colors getColor with unresolved var argument still routes via receiver type and stays idempotent`() {
        val root = temp.resolve("block-colors-var-arg").createDirectories()
        val api = temp.resolve("bc-var-api").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(api, "net/minecraft/core/BlockPos.java", "package net.minecraft.core; public class BlockPos {}")
        put(api, "net/minecraft/world/level/BlockAndTintGetter.java", "package net.minecraft.world.level; public interface BlockAndTintGetter {}")
        put(api, "net/minecraft/client/multiplayer/ClientLevel.java", "package net.minecraft.client.multiplayer; public class ClientLevel implements net.minecraft.world.level.BlockAndTintGetter {}")
        put(api, "net/minecraft/world/level/block/state/BlockState.java", "package net.minecraft.world.level.block.state; public class BlockState {}")
        put(api, "net/minecraft/client/color/block/BlockColors.java", "package net.minecraft.client.color.block; public class BlockColors { public int getColor(net.minecraft.world.level.block.state.BlockState s, net.minecraft.world.level.BlockAndTintGetter l, net.minecraft.core.BlockPos p, int i) { return 0; } }")
        put(api, "net/minecraft/client/Minecraft.java", "package net.minecraft.client; public class Minecraft { public static Minecraft getInstance() { return null; } public net.minecraft.client.color.block.BlockColors getBlockColors() { return null; } }")
        put(root, "src/main/java/example/Material.java", """
            package example;
            import net.minecraft.world.level.block.state.BlockState;
            public record Material(int tintIndex) {
                public static Material sample(BlockState state) { return new Material(0); }
            }
        """)
        put(root, "src/main/java/example/OtherColors.java", """
            package example;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.state.BlockState;
            public class OtherColors {
                public int getColor(BlockState s, ClientLevel l, BlockPos p, int i) { return 0; }
            }
        """)
        put(root, "src/main/java/example/TintSampler.java", """
            package example;
            import java.util.Map;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.state.BlockState;
            public class TintSampler {
                public static int sample(Map<BlockState, Material> cache, BlockState state, ClientLevel level, BlockPos pos, OtherColors other) {
                    var material = cache.computeIfAbsent(state, Material::sample);
                    int a = Minecraft.getInstance().getBlockColors().getColor(state, level, pos, material.tintIndex());
                    int b = other.getColor(state, level, pos, material.tintIndex());
                    return a + b;
                }
            }
        """)
        val first = runPasses(root, api)
        assertTrue(first.errors.isEmpty(), first.errors.joinToString())
        val out = root.resolve("src/main/java/example/TintSampler.java").readText()
        assertTrue(out.contains("LegacyBlockTints.getColor(Minecraft.getInstance().getBlockColors(), state, level, pos, material.tintIndex())"), out)
        assertTrue(out.contains("other.getColor(state, level, pos, material.tintIndex())"), out)
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyBlockTints.java").exists())
        put(api, "org/jspecify/annotations/Nullable.java", "package org.jspecify.annotations; public @interface Nullable {}")
        put(api, "net/minecraft/world/level/BlockAndLightGetter.java", "package net.minecraft.world.level; public interface BlockAndLightGetter {}")
        put(api, "net/minecraft/client/renderer/block/BlockAndTintGetter.java", "package net.minecraft.client.renderer.block; public interface BlockAndTintGetter {}")
        put(api, "net/minecraft/client/color/block/BlockTintSource.java", "package net.minecraft.client.color.block; import net.minecraft.core.BlockPos; import net.minecraft.world.level.block.state.BlockState; public interface BlockTintSource { int color(BlockState s); int colorInWorld(BlockState s, net.minecraft.client.renderer.block.BlockAndTintGetter l, BlockPos p); }")
        put(api, "net/minecraft/client/color/block/BlockColors.java", "package net.minecraft.client.color.block; public class BlockColors { public int getColor(net.minecraft.world.level.block.state.BlockState s, net.minecraft.world.level.BlockAndTintGetter l, net.minecraft.core.BlockPos p, int i) { return 0; } public BlockTintSource getTintSource(net.minecraft.world.level.block.state.BlockState s, int i) { return null; } public java.util.List<BlockTintSource> getTintSources(net.minecraft.world.level.block.state.BlockState s) { return java.util.List.of(); } }")
        put(api, "net/minecraft/world/level/block/Block.java", "package net.minecraft.world.level.block; public class Block { public net.minecraft.world.level.block.state.BlockState defaultBlockState() { return null; } }")
        put(api, "net/neoforged/neoforge/client/event/RegisterColorHandlersEvent.java", "package net.neoforged.neoforge.client.event; public class RegisterColorHandlersEvent { public static class BlockTintSources { public net.minecraft.client.color.block.BlockColors getBlockColors() { return null; } } }")
        val second = runPasses(root, api)
        assertTrue(second.errors.isEmpty(), second.errors.joinToString())
        assertEquals(out, root.resolve("src/main/java/example/TintSampler.java").readText())
    }
}
