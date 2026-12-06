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
import com.modporter.rules.neoforge1211to2612.Neo2612DimensionTypes
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612BatchA14ContractsTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, rel: String, text: String): Path =
        root.resolve(rel).also { it.parent.createDirectories(); it.writeText(text.trimIndent()) }

    private fun runPasses(
        root: Path,
        api: Path,
        dimTypes: Neo2612DimensionTypes = Neo2612DimensionTypes()
    ): com.modporter.core.pipeline.PassResult {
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
        val mixins = Neo2612GeneratedMixins()
        val apiResult = Neo2612ApiTypesPass(context, { config }, { solver }, mixins = mixins, dimensionTypes = dimTypes).apply(root)
        if (apiResult.errors.isEmpty()) {
            val res = Neo2612ResourcesPass(context, mixins = mixins, dimensionTypes = dimTypes).apply(root)
            assertTrue(res.errors.isEmpty(), res.errors.joinToString())
        }
        return apiResult
    }

    @Test
    fun `non fixed custom DimensionSpecialEffects with sunrise and overworld fog delegate migrates`() {
        val root = temp.resolve("dim-custom").createDirectories()
        val api = temp.resolve("dim-api").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/main/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\nloaderVersion=\"[1,)\"\n[[mods]]\nmodId=\"example\"\n")
        put(root, "src/generated/resources/data/example/dimension_type/sky.json", """
            {
              "ambient_light": 0.0,
              "bed_works": true,
              "coordinate_scale": 1.0,
              "effects": "example:sky",
              "has_ceiling": false,
              "has_raids": true,
              "has_skylight": true,
              "height": 256,
              "infiniburn": "#minecraft:infiniburn_overworld",
              "logical_height": 256,
              "min_y": 0,
              "monster_spawn_block_light_limit": 0,
              "monster_spawn_light_level": { "type": "minecraft:uniform", "min_inclusive": 0, "max_inclusive": 7 },
              "natural": true,
              "piglin_safe": false,
              "respawn_anchor_works": false,
              "ultrawarm": false
            }
        """)
        put(api, "net/minecraft/resources/ResourceLocation.java", """
            package net.minecraft.resources;
            public class ResourceLocation {
                public static ResourceLocation fromNamespaceAndPath(String n, String p) { return new ResourceLocation(); }
            }
        """)
        put(api, "net/minecraft/resources/ResourceKey.java", """
            package net.minecraft.resources;
            public class ResourceKey<T> {
                public static <T> ResourceKey<T> create(Object reg, ResourceLocation id) { return new ResourceKey<>(); }
            }
        """)
        put(api, "net/minecraft/core/registries/Registries.java", "package net.minecraft.core.registries; public class Registries { public static final Object DIMENSION_TYPE = new Object(); }")
        put(api, "net/minecraft/core/HolderGetter.java", "package net.minecraft.core; public interface HolderGetter<T> {}")
        put(api, "net/minecraft/tags/BlockTags.java", "package net.minecraft.tags; public class BlockTags { public static final Object INFINIBURN_OVERWORLD = new Object(); }")
        put(api, "net/minecraft/util/valueproviders/UniformInt.java", "package net.minecraft.util.valueproviders; public class UniformInt { public static UniformInt of(int a, int b) { return new UniformInt(); } }")
        put(api, "net/minecraft/data/worldgen/BootstrapContext.java", "package net.minecraft.data.worldgen; public interface BootstrapContext<T> { void register(net.minecraft.resources.ResourceKey<T> k, T v); net.minecraft.core.HolderGetter<T> lookup(Object r); }")
        put(api, "net/minecraft/world/level/dimension/DimensionType.java", """
            package net.minecraft.world.level.dimension;
            public record DimensionType(java.util.OptionalLong fixedTime, boolean hasSkyLight, boolean hasCeiling, boolean ultraWarm, boolean natural, double coordinateScale, boolean bedWorks, boolean respawnAnchorWorks, int minY, int height, int logicalHeight, Object infiniburn, net.minecraft.resources.ResourceLocation effectsLocation, float ambientLight, MonsterSettings monsterSettings) {
                public record MonsterSettings(boolean piglinSafe, boolean hasRaids, Object monsterSpawnLightTest, int monsterSpawnBlockLightLimit) {}
            }
        """)
        put(api, "net/minecraft/world/phys/Vec3.java", "package net.minecraft.world.phys; public class Vec3 {}")
        put(api, "net/minecraft/client/renderer/DimensionSpecialEffects.java", """
            package net.minecraft.client.renderer;
            import net.minecraft.world.phys.Vec3;
            public abstract class DimensionSpecialEffects {
                public enum SkyType { NONE, NORMAL, END }
                public DimensionSpecialEffects(float cloudLevel, boolean hasGround, SkyType skyType, boolean forceBrightLightmap, boolean constantAmbientLight) {}
                public float[] getSunriseColor(float t, float pt) { return null; }
                public Vec3 getBrightnessDependentFogColor(Vec3 color, float b) { return color; }
                public boolean isFoggyAt(int x, int z) { return false; }
                public static class OverworldEffects extends DimensionSpecialEffects {
                    public OverworldEffects() { super(192.0F, true, SkyType.NORMAL, false, false); }
                }
            }
        """)
        put(api, "net/neoforged/neoforge/client/event/RegisterDimensionSpecialEffectsEvent.java", """
            package net.neoforged.neoforge.client.event;
            public class RegisterDimensionSpecialEffectsEvent {
                public boolean register(net.minecraft.resources.ResourceLocation id, net.minecraft.client.renderer.DimensionSpecialEffects effects) { return true; }
            }
        """)
        put(root, "src/main/java/example/SkyFx.java", """
            package example;
            import net.minecraft.client.renderer.DimensionSpecialEffects;
            import net.minecraft.world.phys.Vec3;
            public class SkyFx extends DimensionSpecialEffects {
                private final DimensionSpecialEffects OVERWORLD = new DimensionSpecialEffects.OverworldEffects();
                public SkyFx() { super(9.5F, true, SkyType.NORMAL, false, false); }
                @Override public float[] getSunriseColor(float t, float pt) { return new float[] { 1.0F, 0.5F, 0.2F, 1.0F }; }
                @Override public Vec3 getBrightnessDependentFogColor(Vec3 color, float b) { return OVERWORLD.getBrightnessDependentFogColor(color, b); }
                @Override public boolean isFoggyAt(int x, int z) { return OVERWORLD.isFoggyAt(x, z); }
            }
        """)
        put(root, "src/main/java/example/Reg.java", """
            package example;
            import net.minecraft.resources.ResourceLocation;
            import net.neoforged.neoforge.client.event.RegisterDimensionSpecialEffectsEvent;
            public class Reg {
                public static void onReg(RegisterDimensionSpecialEffectsEvent event) {
                    event.register(ResourceLocation.fromNamespaceAndPath("example", "sky"), new SkyFx());
                }
            }
        """)
        put(root, "src/main/java/example/Dims.java", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.data.worldgen.BootstrapContext;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.util.valueproviders.UniformInt;
            import net.minecraft.world.level.dimension.DimensionType;
            import java.util.OptionalLong;
            public class Dims {
                public static final ResourceKey<DimensionType> KEY = ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath("example", "sky"));
                public static void bootstrap(BootstrapContext<DimensionType> ctx) {
                    ctx.register(KEY, new DimensionType(OptionalLong.empty(), true, false, false, true, 1.0, true, false, 0, 256, 256, BlockTags.INFINIBURN_OVERWORLD, ResourceLocation.fromNamespaceAndPath("example", "sky"), 0.0F, new DimensionType.MonsterSettings(false, false, UniformInt.of(0, 7), 0)));
                }
            }
        """)
        val result = runPasses(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
    }

    @Test
    fun `recipe book setupGhostRecipe and chained fluid LazyOptional migrate without error`() {
        val root = temp.resolve("rb-fluid").createDirectories()
        val api = temp.resolve("rb-api").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(api, "net/minecraft/world/inventory/Slot.java", "package net.minecraft.world.inventory; public class Slot {}")
        put(api, "net/minecraft/world/item/crafting/RecipeHolder.java", "package net.minecraft.world.item.crafting; public class RecipeHolder<T> {}")
        put(api, "net/minecraft/client/gui/screens/recipebook/RecipeBookComponent.java", """
            package net.minecraft.client.gui.screens.recipebook;
            public class RecipeBookComponent {
                public void setupGhostRecipe(net.minecraft.world.item.crafting.RecipeHolder<?> r, java.util.List<net.minecraft.world.inventory.Slot> s) {}
            }
        """)
        put(api, "net/neoforged/neoforge/fluids/FluidStack.java", "package net.neoforged.neoforge.fluids; public class FluidStack { public int getAmount() { return 0; } }")
        put(api, "net/neoforged/neoforge/fluids/capability/IFluidHandlerItem.java", "package net.neoforged.neoforge.fluids.capability; public interface IFluidHandlerItem { net.neoforged.neoforge.fluids.FluidStack getFluidInTank(int tank); }")
        put(api, "net/neoforged/neoforge/capabilities/Capabilities.java", "package net.neoforged.neoforge.capabilities; public class Capabilities { public static class FluidHandler { public static final Object ITEM = new Object(); } }")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack { public <T> T getCapability(Object cap) { return null; } }")
        put(root, "src/main/java/com/modporter/generated/example/compat/LazyOptional.java", """
            package com.modporter.generated.example.compat;
            public final class LazyOptional<T> {
                private final T value;
                private LazyOptional(T v) { this.value = v; }
                public static <T> LazyOptional<T> ofNullable(T v) { return new LazyOptional<>(v); }
                public void ifPresent(java.util.function.Consumer<? super T> c) { if (value != null) c.accept(value); }
            }
        """)
        put(root, "src/main/java/example/MyBook.java", """
            package example;
            import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
            import net.minecraft.world.inventory.Slot;
            import net.minecraft.world.item.crafting.RecipeHolder;
            import java.util.List;
            public class MyBook extends RecipeBookComponent {
                @Override
                public void setupGhostRecipe(RecipeHolder<?> recipe, List<Slot> slots) {}
            }
        """)
        put(root, "src/main/java/example/BottleReader.java", """
            package example;
            import com.modporter.generated.example.compat.LazyOptional;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.neoforge.capabilities.Capabilities;
            public class BottleReader {
                static void check(ItemStack stack) {
                    LazyOptional.ofNullable(stack.getCapability(Capabilities.FluidHandler.ITEM)).ifPresent(c -> {
                        int a = c.getFluidInTank(0).getAmount();
                    });
                }
            }
        """)
        val result = runPasses(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertFalse(root.resolve("src/main/java/example/MyBook.java").readText().contains("@Override"))
        val reader = root.resolve("src/main/java/example/BottleReader.java").readText()
        assertFalse(reader.contains("Capabilities.FluidHandler.ITEM"), reader)
    }

    @Test
    fun `StandingAndWall subclass, MobEffect applyEffectTick, reload lambda, getMapRenderer, and addParticle migrate`() {
        val root = temp.resolve("misc-a14").createDirectories()
        val api = temp.resolve("misc-api").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(api, "net/minecraft/core/Direction.java", "package net.minecraft.core; public enum Direction { DOWN }")
        put(api, "net/minecraft/world/level/block/Block.java", "package net.minecraft.world.level.block; public class Block {}")
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item { public static class Properties {} public void verifyComponentsAfterLoad(ItemStack s) {} }")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack {}")
        put(api, "net/minecraft/world/item/StandingAndWallBlockItem.java", """
            package net.minecraft.world.item;
            public class StandingAndWallBlockItem extends Item {
                public StandingAndWallBlockItem(net.minecraft.world.level.block.Block a, net.minecraft.world.level.block.Block b, Item.Properties p, net.minecraft.core.Direction d) {}
            }
        """)
        put(api, "net/minecraft/world/entity/LivingEntity.java", "package net.minecraft.world.entity; public class LivingEntity {}")
        put(api, "net/minecraft/world/effect/MobEffect.java", "package net.minecraft.world.effect; public class MobEffect { public boolean applyEffectTick(net.minecraft.world.entity.LivingEntity e, int amp) { return false; } }")
        put(api, "net/minecraft/server/packs/resources/ResourceManager.java", "package net.minecraft.server.packs.resources; public interface ResourceManager {}")
        put(api, "net/minecraft/server/packs/resources/PreparableReloadListener.java", "package net.minecraft.server.packs.resources; public interface PreparableReloadListener { interface PreparationBarrier { <T> java.util.concurrent.CompletableFuture<T> wait(T t); } }")
        put(api, "net/neoforged/neoforge/event/AddReloadListenerEvent.java", """
            package net.neoforged.neoforge.event;
            public class AddReloadListenerEvent {
                public void addListener(net.minecraft.server.packs.resources.PreparableReloadListener l) {}
            }
        """)
        put(api, "net/minecraft/core/particles/ParticleOptions.java", "package net.minecraft.core.particles; public interface ParticleOptions {}")
        put(api, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public class Level { public void addParticle(net.minecraft.core.particles.ParticleOptions o, boolean b, double x, double y, double z, double dx, double dy, double dz) {} }")
        put(api, "net/minecraft/client/gui/MapRenderer.java", "package net.minecraft.client.gui; public class MapRenderer { public void update(Object id, Object data) {} }")
        put(api, "net/minecraft/client/renderer/GameRenderer.java", "package net.minecraft.client.renderer; public class GameRenderer { public net.minecraft.client.gui.MapRenderer getMapRenderer() { return null; } }")
        put(api, "net/minecraft/client/Minecraft.java", "package net.minecraft.client; public class Minecraft { public final net.minecraft.client.renderer.GameRenderer gameRenderer = new net.minecraft.client.renderer.GameRenderer(); public static Minecraft getInstance() { return new Minecraft(); } }")

        put(root, "src/main/java/example/SubItem.java", """
            package example;
            import net.minecraft.core.Direction;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.StandingAndWallBlockItem;
            import net.minecraft.world.level.block.Block;
            public class SubItem extends StandingAndWallBlockItem {
                public SubItem(Block a, Block b, Properties p) { super(a, b, p, Direction.DOWN); }
                @Override public void verifyComponentsAfterLoad(ItemStack s) { super.verifyComponentsAfterLoad(s); }
            }
        """)
        put(root, "src/main/java/example/Frost.java", """
            package example;
            import net.minecraft.world.effect.MobEffect;
            import net.minecraft.world.entity.LivingEntity;
            public class Frost extends MobEffect {
                @Override public boolean applyEffectTick(LivingEntity e, int amp) { return super.applyEffectTick(e, amp); }
            }
        """)
        put(root, "src/main/java/example/Reloads.java", """
            package example;
            import net.neoforged.neoforge.event.AddReloadListenerEvent;
            public class Reloads {
                public static void onReload(AddReloadListenerEvent event) {
                    event.addListener((stage, rm, p1, p2, bg, game) -> stage.wait(null).thenRun(() -> {}));
                }
            }
        """)
        put(root, "src/main/java/example/ClientHooks.java", """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.MapRenderer;
            import net.minecraft.core.particles.ParticleOptions;
            import net.minecraft.world.level.Level;
            public class ClientHooks {
                static void map(Object id, Object data, Level lvl, ParticleOptions opt) {
                    MapRenderer mr = Minecraft.getInstance().gameRenderer.getMapRenderer();
                    mr.update(id, data);
                    lvl.addParticle(opt, true, 1.0, 2.0, 3.0, 0.0, 0.0, 0.0);
                }
            }
        """)
        val result = runPasses(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val sub = root.resolve("src/main/java/example/SubItem.java").readText()
        assertTrue(sub.contains("super(a, b, Direction.DOWN, p)"), sub)
        assertFalse(sub.contains("super.verifyComponentsAfterLoad"), sub)
        val frost = root.resolve("src/main/java/example/Frost.java").readText()
        assertTrue(frost.contains("ServerLevel modporterServerLevel, LivingEntity e, int amp"), frost)
        assertTrue(frost.contains("super.applyEffectTick(modporterServerLevel, e, amp)"), frost)
        val reload = root.resolve("src/main/java/example/Reloads.java").readText()
        val reloadCompact = reload.replace(Regex("\\s+"), " ").replace("( ", "(")
        assertTrue(reloadCompact.contains("(modporterSharedState, bg, stage, game)"), reload)
        assertTrue(reload.contains("stage.<Void>wait(null)"), reload)
        val hooks = root.resolve("src/main/java/example/ClientHooks.java").readText()
        assertTrue(hooks.contains("MapTextureManager mr = Minecraft.getInstance().getMapTextureManager()"), hooks)
        assertTrue(hooks.contains("addParticle(opt, true, false, 1.0"), hooks)
    }

    @Test
    fun `inline RenderLivingEvent Pre and Post in LivingEntityRenderer render are retired cleanly`() {
        val root = temp.resolve("living-evt").createDirectories()
        val api = temp.resolve("le-api").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(api, "com/mojang/blaze3d/vertex/PoseStack.java", "package com.mojang.blaze3d.vertex; public class PoseStack { public void pushPose() {} public void popPose() {} }")
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation {}")
        put(api, "net/minecraft/world/entity/Entity.java", "package net.minecraft.world.entity; public class Entity {}")
        put(api, "net/minecraft/world/entity/LivingEntity.java", "package net.minecraft.world.entity; public class LivingEntity extends Entity {}")
        put(api, "net/minecraft/client/model/EntityModel.java", "package net.minecraft.client.model; public class EntityModel<T> {}")
        put(api, "net/minecraft/client/renderer/MultiBufferSource.java", "package net.minecraft.client.renderer; public interface MultiBufferSource {}")
        put(api, "net/minecraft/client/renderer/entity/EntityRendererProvider.java", "package net.minecraft.client.renderer.entity; public interface EntityRendererProvider<T> { class Context {} }")
        put(api, "net/minecraft/client/renderer/entity/EntityRenderer.java", "package net.minecraft.client.renderer.entity; public abstract class EntityRenderer<T> { public EntityRenderer(EntityRendererProvider.Context c) {} }")
        put(api, "net/minecraft/client/renderer/entity/LivingEntityRenderer.java", "package net.minecraft.client.renderer.entity; public abstract class LivingEntityRenderer<T extends net.minecraft.world.entity.LivingEntity, M extends net.minecraft.client.model.EntityModel<T>> extends EntityRenderer<T> { public LivingEntityRenderer(EntityRendererProvider.Context c, M m, float f) { super(c); } public void render(T e, float y, float pt, com.mojang.blaze3d.vertex.PoseStack ps, net.minecraft.client.renderer.MultiBufferSource b, int l) {} }")
        put(api, "net/neoforged/bus/api/Event.java", "package net.neoforged.bus.api; public class Event { public boolean isCanceled() { return false; } }")
        put(api, "net/neoforged/bus/api/IEventBus.java", "package net.neoforged.bus.api; public interface IEventBus { default <T extends Event> T post(T e) { return e; } }")
        put(api, "net/neoforged/neoforge/common/NeoForge.java", "package net.neoforged.neoforge.common; public class NeoForge { public static final net.neoforged.bus.api.IEventBus EVENT_BUS = new net.neoforged.bus.api.IEventBus() {}; }")
        put(api, "net/neoforged/neoforge/client/event/RenderLivingEvent.java", """
            package net.neoforged.neoforge.client.event;
            public abstract class RenderLivingEvent<T, M> extends net.neoforged.bus.api.Event {
                public static class Pre<T, M> extends RenderLivingEvent<T, M> {
                    public Pre(T e, net.minecraft.client.renderer.entity.LivingEntityRenderer<?, ?> r, float pt, com.mojang.blaze3d.vertex.PoseStack ps, net.minecraft.client.renderer.MultiBufferSource b, int l) {}
                }
                public static class Post<T, M> extends RenderLivingEvent<T, M> {
                    public Post(T e, net.minecraft.client.renderer.entity.LivingEntityRenderer<?, ?> r, float pt, com.mojang.blaze3d.vertex.PoseStack ps, net.minecraft.client.renderer.MultiBufferSource b, int l) {}
                }
            }
        """)
        put(root, "src/main/java/example/MyRenderer.java", """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.model.EntityModel;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.client.renderer.entity.LivingEntityRenderer;
            import net.minecraft.world.entity.LivingEntity;
            import net.neoforged.neoforge.client.event.RenderLivingEvent;
            import net.neoforged.neoforge.common.NeoForge;
            public class MyRenderer extends LivingEntityRenderer<LivingEntity, EntityModel<LivingEntity>> {
                public MyRenderer(EntityRendererProvider.Context c) { super(c, new EntityModel<>(), 0.5F); }
                @Override
                public void render(LivingEntity e, float y, float pt, PoseStack ps, MultiBufferSource b, int l) {
                    ps.pushPose();
                    if (NeoForge.EVENT_BUS.post(new RenderLivingEvent.Pre<>(e, this, pt, ps, b, l)).isCanceled()) return;
                    NeoForge.EVENT_BUS.post(new RenderLivingEvent.Post<>(e, this, pt, ps, b, l));
                    ps.popPose();
                }
            }
        """)
        val result = runPasses(root, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = root.resolve("src/main/java/example/MyRenderer.java").readText()
        assertFalse(out.contains("RenderLivingEvent"), out)
    }
}
