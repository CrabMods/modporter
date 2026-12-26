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
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612WeightedRandomAndWorldgenTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, name: String, content: String) =
        root.resolve(name).also { it.parent.createDirectories(); it.writeText(content) }

    private fun fixture(): Pair<Path, Path> {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\nminecraft_version=1.21.1\n")
        val api = temp.resolve("api")

        put(api, "com/mojang/serialization/Codec.java", "package com.mojang.serialization; public interface Codec<A> { static Codec<Integer> INT = null; <S> Codec<java.util.List<A>> listOf(); }")
        put(api, "com/mojang/serialization/MapCodec.java", "package com.mojang.serialization; public class MapCodec<A> {}")
        put(api, "net/minecraft/util/RandomSource.java", "package net.minecraft.util; public interface RandomSource {}")
        put(api, "net/minecraft/util/LazyLoadedValue.java", "package net.minecraft.util; public class LazyLoadedValue<T> { public LazyLoadedValue(java.util.function.Supplier<T> s) {} public T get() { return null; } }")
        put(api, "net/minecraft/util/random/Weight.java", "package net.minecraft.util.random; public class Weight { public static final com.mojang.serialization.Codec<Weight> CODEC = null; public static Weight of(int w) { return new Weight(); } public int asInt() { return 0; } }")
        put(api, "net/minecraft/util/random/WeightedEntry.java", """
            package net.minecraft.util.random;
            import com.mojang.serialization.Codec;
            public interface WeightedEntry {
                Weight getWeight();
                static <T> Wrapper<T> wrap(T data, int weight) { return new Wrapper<>(data, Weight.of(weight)); }
                class IntrusiveBase implements WeightedEntry { public IntrusiveBase(int w) {} public IntrusiveBase(Weight w) {} public Weight getWeight() { return null; } }
                record Wrapper<T>(T data, Weight weight) implements WeightedEntry {
                    public Weight getWeight() { return weight; }
                    public T getData() { return data; }
                    public static <E> Codec<Wrapper<E>> codec(Codec<E> c) { return null; }
                }
            }
        """.trimIndent())
        put(api, "net/minecraft/util/random/WeightedRandomList.java", """
            package net.minecraft.util.random;
            import com.mojang.serialization.Codec;
            import java.util.*;
            public class WeightedRandomList<E extends WeightedEntry> {
                public static <E extends WeightedEntry> WeightedRandomList<E> create() { return new WeightedRandomList<>(); }
                @SafeVarargs public static <E extends WeightedEntry> WeightedRandomList<E> create(E... items) { return new WeightedRandomList<>(); }
                public static <E extends WeightedEntry> WeightedRandomList<E> create(List<E> items) { return new WeightedRandomList<>(); }
                public Optional<E> getRandom(net.minecraft.util.RandomSource r) { return Optional.empty(); }
                public static <E extends WeightedEntry> Codec<WeightedRandomList<E>> codec(Codec<E> c) { return null; }
            }
        """.trimIndent())
        put(api, "net/minecraft/util/random/SimpleWeightedRandomList.java", """
            package net.minecraft.util.random;
            import java.util.Optional;
            public class SimpleWeightedRandomList<E> {
                public static <E> SimpleWeightedRandomList<E> empty() { return new SimpleWeightedRandomList<>(); }
                public static <E> SimpleWeightedRandomList<E> single(E v) { return new SimpleWeightedRandomList<>(); }
                public static <E> Builder<E> builder() { return new Builder<>(); }
                public Optional<E> getRandomValue(net.minecraft.util.RandomSource r) { return Optional.empty(); }
                public static class Builder<E> {
                    public Builder<E> add(E v, int w) { return this; }
                    public SimpleWeightedRandomList<E> build() { return new SimpleWeightedRandomList<>(); }
                }
            }
        """.trimIndent())

        put(api, "net/minecraft/core/BlockPos.java", "package net.minecraft.core; public class BlockPos { public static class MutableBlockPos extends BlockPos {} }")
        put(api, "net/minecraft/core/Holder.java", "package net.minecraft.core; public interface Holder<T> {}")
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation {}")
        put(api, "net/minecraft/tags/TagKey.java", "package net.minecraft.tags; public class TagKey<T> {}")
        put(api, "net/minecraft/core/component/DataComponents.java", "package net.minecraft.core.component; public class DataComponents {}")
        put(api, "net/minecraft/core/cauldron/CauldronInteraction.java", """
            package net.minecraft.core.cauldron;
            import java.util.*;
            public interface CauldronInteraction {
                record InteractionMap(String name, Map<net.minecraft.world.item.Item, CauldronInteraction> map) {}
                InteractionMap WATER = new InteractionMap("water", new HashMap<>());
                CauldronInteraction DYED_ITEM = (s, l, p, pl, h, st) -> null;
                Object interact(Object s, Object l, Object p, Object pl, Object h, Object st);
            }
        """.trimIndent())
        put(api, "net/minecraft/core/particles/ParticleOptions.java", "package net.minecraft.core.particles; public interface ParticleOptions {}")
        put(api, "net/minecraft/world/level/BlockGetter.java", "package net.minecraft.world.level; public interface BlockGetter { Object getBlockState(net.minecraft.core.BlockPos p); }")
        put(api, "net/minecraft/world/level/LevelReader.java", "package net.minecraft.world.level; public interface LevelReader extends BlockGetter { int getMaxLocalRawBrightness(net.minecraft.core.BlockPos p); }")
        put(api, "net/minecraft/world/level/LevelAccessor.java", "package net.minecraft.world.level; public interface LevelAccessor extends LevelReader {}")
        put(api, "net/minecraft/world/level/LevelSimulatedReader.java", "package net.minecraft.world.level; public interface LevelSimulatedReader {}")
        put(api, "net/minecraft/world/level/WorldGenLevel.java", "package net.minecraft.world.level; public interface WorldGenLevel extends LevelAccessor, LevelSimulatedReader {}")
        put(api, "net/minecraft/world/level/Level.java", """
            package net.minecraft.world.level;
            public abstract class Level implements LevelAccessor {
                public void addParticle(net.minecraft.core.particles.ParticleOptions p, boolean force, double x, double y, double z, double xd, double yd, double zd) {}
            }
        """.trimIndent())
        put(api, "net/minecraft/server/level/ServerLevel.java", "package net.minecraft.server.level; public class ServerLevel extends net.minecraft.world.level.Level {}")
        put(api, "net/minecraft/world/level/material/Fluid.java", "package net.minecraft.world.level.material; public class Fluid {}")
        put(api, "net/minecraft/world/level/material/FluidState.java", "package net.minecraft.world.level.material; public class FluidState {}")
        put(api, "net/minecraft/world/phys/shapes/VoxelShape.java", "package net.minecraft.world.phys.shapes; public class VoxelShape {}")
        put(api, "net/minecraft/world/damagesource/DamageSource.java", "package net.minecraft.world.damagesource; public class DamageSource {}")
        put(api, "net/minecraft/world/entity/EntityType.java", "package net.minecraft.world.entity; public class EntityType<T> {}")
        put(api, "net/minecraft/world/entity/MobCategory.java", "package net.minecraft.world.entity; public enum MobCategory { MONSTER }")
        put(api, "net/minecraft/world/entity/Entity.java", "package net.minecraft.world.entity; public class Entity { public boolean causeFallDamage(float dist, float mul, net.minecraft.world.damagesource.DamageSource src) { return false; } }")
        put(api, "net/minecraft/world/entity/LivingEntity.java", "package net.minecraft.world.entity; public class LivingEntity extends Entity { public boolean isInvulnerableTo(net.minecraft.world.damagesource.DamageSource src) { return false; } protected boolean shouldDropLoot() { return true; } }")
        put(api, "net/minecraft/world/entity/item/ItemEntity.java", "package net.minecraft.world.entity.item; public class ItemEntity {}")
        put(api, "net/minecraft/world/entity/Mob.java", "package net.minecraft.world.entity; public class Mob extends LivingEntity { protected void customServerAiStep() {} protected void pickUpItem(net.minecraft.world.entity.item.ItemEntity e) {} public boolean wantsToPickUp(net.minecraft.world.item.ItemStack stack) { return true; } }")
        put(api, "net/minecraft/world/entity/ai/goal/Goal.java", "package net.minecraft.world.entity.ai.goal; public class Goal { public void tick() {} }")
        put(api, "net/minecraft/world/entity/npc/InventoryCarrier.java", """
            package net.minecraft.world.entity.npc;
            public interface InventoryCarrier {
                static void pickUpItem(net.minecraft.world.entity.Mob mob, InventoryCarrier storage, net.minecraft.world.entity.item.ItemEntity item) {}
            }
        """)
        put(api, "net/minecraft/world/entity/player/Player.java", "package net.minecraft.world.entity.player; public class Player extends net.minecraft.world.entity.LivingEntity { public net.minecraft.world.item.ItemStack getMainHandItem() { return null; } }")
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item { public static class Properties { public <T> Properties delayedComponent(Object d, Object f) { return this; } } public Item(Properties p) {} }")
        put(api, "net/minecraft/world/item/BannerPatternItem.java", "package net.minecraft.world.item; public class BannerPatternItem extends Item { public BannerPatternItem(net.minecraft.tags.TagKey<?> tag, Properties p) { super(p); } }")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack {}")
        put(api, "net/minecraft/world/level/block/Block.java", "package net.minecraft.world.level.block; public class Block extends net.minecraft.world.level.block.state.BlockBehaviour {}")
        put(api, "net/minecraft/world/level/block/Blocks.java", "package net.minecraft.world.level.block; public class Blocks { public static Block DIRT = new Block(); }")
        put(api, "net/minecraft/world/level/block/LiquidBlockContainer.java", "package net.minecraft.world.level.block; public interface LiquidBlockContainer { boolean canPlaceLiquid(net.minecraft.world.entity.player.Player p, net.minecraft.world.level.BlockGetter g, net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState s, net.minecraft.world.level.material.Fluid f); }")
        put(api, "net/minecraft/world/level/block/state/BlockBehaviour.java", """
            package net.minecraft.world.level.block.state;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.level.*;
            import net.minecraft.world.level.material.FluidState;
            import net.minecraft.world.phys.shapes.VoxelShape;
            public class BlockBehaviour {
                protected VoxelShape getOcclusionShape(BlockState s, BlockGetter g, BlockPos p) { return null; }
                protected int getLightBlock(BlockState s, BlockGetter g, BlockPos p) { return 0; }
                public float getEnchantPowerBonus(BlockState s, LevelReader r, BlockPos p) { return 0; }
                public boolean onDestroyedByPlayer(BlockState s, Level l, BlockPos p, Player pl, boolean wh, FluidState fs) { return true; }
            }
        """.trimIndent())
        put(api, "net/minecraft/world/level/block/state/BlockState.java", "package net.minecraft.world.level.block.state; public class BlockState {}")

        put(api, "net/minecraft/world/level/biome/Biome.java", "package net.minecraft.world.level.biome; public class Biome {}")
        put(api, "net/minecraft/world/level/biome/MobSpawnSettings.java", """
            package net.minecraft.world.level.biome;
            import net.minecraft.util.random.*;
            import net.minecraft.world.entity.*;
            public class MobSpawnSettings {
                public static class SpawnerData extends WeightedEntry.IntrusiveBase {
                    public SpawnerData(EntityType<?> t, int w, int min, int max) { super(w); }
                }
                public static class Builder {
                    public Builder addSpawn(MobCategory c, SpawnerData s) { return this; }
                }
            }
        """.trimIndent())
        put(api, "net/minecraft/world/level/StructureManager.java", "package net.minecraft.world.level; public class StructureManager {}")
        put(api, "net/minecraft/world/level/levelgen/structure/StructureSpawnOverride.java", """
            package net.minecraft.world.level.levelgen.structure;
            import net.minecraft.util.random.WeightedRandomList;
            import net.minecraft.world.level.biome.MobSpawnSettings;
            public class StructureSpawnOverride {
                public enum BoundingBoxType { STRUCTURE }
                public StructureSpawnOverride(BoundingBoxType b, WeightedRandomList<MobSpawnSettings.SpawnerData> s) {}
            }
        """.trimIndent())
        put(api, "net/minecraft/world/level/chunk/ChunkGenerator.java", """
            package net.minecraft.world.level.chunk;
            import net.minecraft.core.*;
            import net.minecraft.util.random.WeightedRandomList;
            import net.minecraft.world.entity.MobCategory;
            import net.minecraft.world.level.StructureManager;
            import net.minecraft.world.level.biome.*;
            public class ChunkGenerator {
                public WeightedRandomList<MobSpawnSettings.SpawnerData> getMobsAt(Holder<Biome> b, StructureManager s, MobCategory c, BlockPos p) { return WeightedRandomList.create(); }
            }
        """.trimIndent())

        put(api, "net/minecraft/world/level/levelgen/feature/Feature.java", "package net.minecraft.world.level.levelgen.feature; public class Feature<FC> { public static final Feature<Object> SIMPLE_BLOCK = new Feature<>(); }")
        put(api, "net/minecraft/world/level/levelgen/feature/configurations/FeatureConfiguration.java", "package net.minecraft.world.level.levelgen.feature.configurations; public interface FeatureConfiguration {}")
        put(api, "net/minecraft/world/level/levelgen/feature/configurations/RandomPatchConfiguration.java", "package net.minecraft.world.level.levelgen.feature.configurations; public class RandomPatchConfiguration {}")
        put(api, "net/minecraft/data/worldgen/features/FeatureUtils.java", """
            package net.minecraft.data.worldgen.features;
            import net.minecraft.core.Holder;
            import net.minecraft.world.level.levelgen.feature.Feature;
            import net.minecraft.world.level.levelgen.feature.configurations.RandomPatchConfiguration;
            public class FeatureUtils {
                public static <FC, F extends Feature<FC>> RandomPatchConfiguration simplePatchConfiguration(F f, FC c) { return null; }
                public static RandomPatchConfiguration simpleRandomPatchConfiguration(int t, Holder<?> h) { return null; }
            }
        """.trimIndent())
        put(api, "net/minecraft/world/level/levelgen/feature/stateproviders/BlockStateProvider.java", """
            package net.minecraft.world.level.levelgen.feature.stateproviders;
            import net.minecraft.core.BlockPos;
            import net.minecraft.util.RandomSource;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            public abstract class BlockStateProvider {
                public static BlockStateProvider simple(Block b) { return null; }
                public abstract BlockState getState(RandomSource r, BlockPos p);
            }
        """.trimIndent())
        put(api, "net/minecraft/world/level/levelgen/feature/stateproviders/RuleBasedBlockStateProvider.java", """
            package net.minecraft.world.level.levelgen.feature.stateproviders;
            import net.minecraft.world.level.block.Block;
            public class RuleBasedBlockStateProvider extends BlockStateProvider {
                public static RuleBasedBlockStateProvider simple(Block b) { return null; }
                public net.minecraft.world.level.block.state.BlockState getState(net.minecraft.util.RandomSource r, net.minecraft.core.BlockPos p) { return null; }
            }
        """.trimIndent())
        put(api, "net/minecraft/world/level/levelgen/feature/configurations/TreeConfiguration.java", "package net.minecraft.world.level.levelgen.feature.configurations; public class TreeConfiguration { public static class TreeConfigurationBuilder { public TreeConfigurationBuilder forceDirt() { return this; } } }")
        put(api, "net/minecraft/world/level/levelgen/feature/configurations/HugeMushroomFeatureConfiguration.java", """
            package net.minecraft.world.level.levelgen.feature.configurations;
            import net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider;
            public class HugeMushroomFeatureConfiguration {
                public BlockStateProvider stemProvider;
                public HugeMushroomFeatureConfiguration(BlockStateProvider cap, BlockStateProvider stem, int radius) {}
            }
        """.trimIndent())
        put(api, "net/minecraft/world/level/levelgen/feature/AbstractHugeMushroomFeature.java", """
            package net.minecraft.world.level.levelgen.feature;
            import net.minecraft.core.BlockPos;
            import net.minecraft.util.RandomSource;
            import net.minecraft.world.level.LevelAccessor;
            import net.minecraft.world.level.levelgen.feature.configurations.HugeMushroomFeatureConfiguration;
            public abstract class AbstractHugeMushroomFeature extends Feature<HugeMushroomFeatureConfiguration> {
                protected void placeTrunk(LevelAccessor l, RandomSource r, BlockPos p, HugeMushroomFeatureConfiguration c, int h, BlockPos.MutableBlockPos mp) {}
                protected boolean isValidPosition(LevelAccessor l, BlockPos p, int h, BlockPos.MutableBlockPos mp, HugeMushroomFeatureConfiguration c) { return true; }
                protected abstract void makeCap(LevelAccessor l, RandomSource r, BlockPos p, int h, BlockPos.MutableBlockPos mp, HugeMushroomFeatureConfiguration c);
            }
        """.trimIndent())
        put(api, "net/minecraft/world/level/levelgen/feature/trunkplacers/TrunkPlacer.java", """
            package net.minecraft.world.level.levelgen.feature.trunkplacers;
            import java.util.*;
            import java.util.function.BiConsumer;
            import net.minecraft.core.BlockPos;
            import net.minecraft.util.RandomSource;
            import net.minecraft.world.level.LevelSimulatedReader;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
            public abstract class TrunkPlacer {
                protected static boolean placeLog(LevelSimulatedReader l, BiConsumer<BlockPos, BlockState> c, RandomSource r, BlockPos p, TreeConfiguration cfg) { return true; }
                public abstract List<Object> placeTrunk(LevelSimulatedReader l, BiConsumer<BlockPos, BlockState> c, RandomSource r, int h, BlockPos p, TreeConfiguration cfg);
            }
        """.trimIndent())

        put(api, "net/minecraft/world/level/storage/loot/functions/LootItemFunction.java", "package net.minecraft.world.level.storage.loot.functions; public interface LootItemFunction { LootItemFunctionType<? extends LootItemFunction> getType(); }")
        put(api, "net/minecraft/world/level/storage/loot/functions/LootItemFunctionType.java", "package net.minecraft.world.level.storage.loot.functions; public class LootItemFunctionType<T extends LootItemFunction> { public LootItemFunctionType(com.mojang.serialization.MapCodec<T> c) {} }")
        put(api, "net/minecraft/world/level/storage/loot/predicates/LootItemCondition.java", "package net.minecraft.world.level.storage.loot.predicates; public interface LootItemCondition { LootItemConditionType getType(); }")
        put(api, "net/minecraft/world/level/storage/loot/predicates/LootItemConditionType.java", "package net.minecraft.world.level.storage.loot.predicates; public class LootItemConditionType { public LootItemConditionType(com.mojang.serialization.MapCodec<? extends LootItemCondition> c) {} }")
        put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", "package net.neoforged.neoforge.registries; public class DeferredRegister<T> { public <I extends T> DeferredHolder<T, I> register(String n, java.util.function.Supplier<I> s) { return null; } }")
        put(api, "net/neoforged/neoforge/registries/DeferredHolder.java", "package net.neoforged.neoforge.registries; public class DeferredHolder<R, T extends R> { public T get() { return null; } }")

        put(api, "net/minecraft/client/gui/GuiGraphics.java", "package net.minecraft.client.gui; public class GuiGraphics {}")
        put(api, "net/minecraft/client/gui/components/toasts/ToastComponent.java", "package net.minecraft.client.gui.components.toasts; public class ToastComponent {}")
        put(api, "net/minecraft/client/gui/components/toasts/Toast.java", """
            package net.minecraft.client.gui.components.toasts;
            import net.minecraft.client.gui.GuiGraphics;
            public interface Toast {
                enum Visibility { SHOW, HIDE }
                Visibility render(GuiGraphics g, ToastComponent c, long t);
            }
        """.trimIndent())

        return source to api
    }

    private fun apply(source: Path, api: Path) = run {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    @Test
    fun `weighted random loot worldgen cauldron toast and override contracts rewrite cleanly`() {
        val (source, api) = fixture()
        val weightedFile = put(source, "src/main/java/example/WeightedUsage.java", """
            package example;
            import java.util.HashMap;
            import java.util.List;
            import java.util.Map;
            import com.mojang.serialization.Codec;
            import net.minecraft.core.*;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.util.LazyLoadedValue;
            import net.minecraft.util.RandomSource;
            import net.minecraft.util.random.*;
            import net.minecraft.world.entity.*;
            import net.minecraft.world.level.StructureManager;
            import net.minecraft.world.level.biome.*;
            import net.minecraft.world.level.chunk.ChunkGenerator;
            import net.minecraft.world.level.levelgen.structure.StructureSpawnOverride;
            public class WeightedUsage extends ChunkGenerator {
                private static final Map<ResourceLocation, LazyLoadedValue<String>> renderers = new HashMap<>();
                private static final Map<ResourceLocation, WeightedRandomList<WeightedEntry.Wrapper<String>>> nestedMap = new HashMap<>();
                private static final LazyLoadedValue<ResourceLocation> directLazy = new LazyLoadedValue<>(() -> null);
                private final LazyLoadedValue<String> lazy = new LazyLoadedValue<>(() -> "ok");
                public static final Codec<WeightedRandomList<WeightedEntry.Wrapper<String>>> CODEC =
                    WeightedRandomList.codec(WeightedEntry.Wrapper.codec(Codec.INT.listOf().xmap(Object::toString, s -> List.of())));
                public SimpleWeightedRandomList<String> simple() {
                    return SimpleWeightedRandomList.<String>builder().add("a", 1).build();
                }
                public WeightedRandomList<WeightedEntry.Wrapper<List<String>>> swizzle() {
                    WeightedEntry.Wrapper<List<String>> common = // 50% chance
                            WeightedEntry.wrap(List.of("a"), 8);
                    return WeightedRandomList.create(common);
                }
                public void addSpawns(MobSpawnSettings.Builder b, EntityType<?> et) {
                    b.addSpawn(MobCategory.MONSTER, new MobSpawnSettings.SpawnerData(et, 10, 1, 2));
                }
                public StructureSpawnOverride emptyOverride() {
                    return new StructureSpawnOverride(StructureSpawnOverride.BoundingBoxType.STRUCTURE, WeightedRandomList.create());
                }
                @Override
                public WeightedRandomList<MobSpawnSettings.SpawnerData> getMobsAt(Holder<Biome> b, StructureManager s, MobCategory c, BlockPos p) {
                    List<MobSpawnSettings.SpawnerData> entries = List.of(new MobSpawnSettings.SpawnerData(null, Weight.of(5), 1, 2));
                    if (!entries.isEmpty()) return WeightedRandomList.create(entries);
                    return super.getMobsAt(b, s, c, p);
                }
            }
        """.trimIndent())

        val worldgenFile = put(source, "src/main/java/example/WorldgenUsage.java", """
            package example;
            import java.util.*;
            import java.util.function.BiConsumer;
            import com.mojang.serialization.MapCodec;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.components.toasts.*;
            import net.minecraft.core.BlockPos;
            import net.minecraft.data.worldgen.features.FeatureUtils;
            import net.minecraft.util.RandomSource;
            import net.minecraft.world.level.*;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.levelgen.feature.*;
            import net.minecraft.world.level.levelgen.feature.configurations.*;
            import net.minecraft.world.level.levelgen.feature.stateproviders.RuleBasedBlockStateProvider;
            import net.minecraft.world.level.levelgen.feature.trunkplacers.TrunkPlacer;
            import net.minecraft.world.level.storage.loot.predicates.*;
            import net.neoforged.neoforge.registries.*;
            public class WorldgenUsage {
                public static DeferredRegister<LootItemConditionType> CONDS;
                public static final DeferredHolder<LootItemConditionType, LootItemConditionType> COND =
                    CONDS.register("c", () -> new LootItemConditionType(null));
                public Object patch(Block b, TreeConfiguration.TreeConfigurationBuilder tb) {
                    tb.forceDirt();
                    Object rb = RuleBasedBlockStateProvider.simple(b);
                    Object hm = new HugeMushroomFeatureConfiguration(null, null, 2);
                    return FeatureUtils.simplePatchConfiguration(Feature.SIMPLE_BLOCK, hm);
                }
                public static record MyToast() implements Toast {
                    @Override public Visibility render(GuiGraphics g, ToastComponent c, long t) { return Visibility.SHOW; }
                }
                public static class MyCond implements LootItemCondition {
                    @Override public LootItemConditionType getType() { return COND.get(); }
                }
                public static class MyTrunk extends TrunkPlacer {
                    @Override
                    public List<Object> placeTrunk(LevelSimulatedReader l, BiConsumer<BlockPos, BlockState> c, RandomSource r, int h, BlockPos p, TreeConfiguration cfg) {
                        helper(l, c, r, p, cfg);
                        return List.of();
                    }
                    private void helper(LevelSimulatedReader reader, BiConsumer<BlockPos, BlockState> c, RandomSource r, BlockPos p, TreeConfiguration cfg) {
                        placeLog(reader, c, r, p, cfg);
                    }
                }
                public static class MyShroom extends AbstractHugeMushroomFeature {
                    @Override protected void makeCap(LevelAccessor l, RandomSource r, BlockPos p, int h, BlockPos.MutableBlockPos mp, HugeMushroomFeatureConfiguration c) {
                        c.stemProvider.getState(r, p);
                    }
                }
            }
        """.trimIndent())

        val blockEntityUiFile = put(source, "src/main/java/example/BlockAndEntityUsage.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.cauldron.CauldronInteraction;
            import net.minecraft.core.particles.ParticleOptions;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.Mob;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.*;
            import net.minecraft.world.level.block.*;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.material.*;
            public class BlockAndEntityUsage {
                public static Item banner(TagKey<?> tag) {
                    return new BannerPatternItem(tag, new Item.Properties());
                }
                public static void registerCauldron(Item item, Level level, ParticleOptions opts) {
                    CauldronInteraction.WATER.map().put(item, CauldronInteraction.DYED_ITEM);
                    level.addParticle(opts, true, 0, 1, 2, 0, 0, 0);
                }
                public interface LiquidCheck extends LiquidBlockContainer {
                    @Override boolean canPlaceLiquid(Player p, BlockGetter g, BlockPos pos, BlockState s, Fluid f);
                }
                public static class MyMob extends Mob implements net.minecraft.world.entity.npc.InventoryCarrier {
                    @Override public boolean wantsToPickUp(net.minecraft.world.item.ItemStack stack) { return super.wantsToPickUp(stack); }
                    @Override protected void pickUpItem(net.minecraft.world.entity.item.ItemEntity item) {
                        net.minecraft.world.entity.npc.InventoryCarrier.pickUpItem(this, this, item);
                    }
                    @Override protected void customServerAiStep() { super.customServerAiStep(); }
                    @Override public boolean isInvulnerableTo(DamageSource src) { return super.isInvulnerableTo(src); }
                }
                public static class Fetch extends net.minecraft.world.entity.ai.goal.Goal {
                    final Mob subject = null;
                    @Override public void tick() { subject.wantsToPickUp(null); }
                }
                public static class MyBlock extends Block {
                    @Override public int getLightBlock(BlockState s, BlockGetter g, BlockPos p) { return 15; }
                    @Override public float getEnchantPowerBonus(BlockState s, LevelReader r, BlockPos p) { return 1.0F; }
                    @Override public boolean onDestroyedByPlayer(BlockState s, Level l, BlockPos p, Player pl, boolean wh, FluidState fs) {
                        return super.onDestroyedByPlayer(s, l, p, pl, wh, fs);
                    }
                }
            }
        """.trimIndent())

        val report = apply(source, api)
        assertTrue(report.errors.isEmpty(), "Expected no migration errors: ${report.errors}")

        val wText = weightedFile.readText()
        assertTrue(wText.contains("WeightedList"), wText)
        assertFalse(wText.contains("SimpleWeightedRandomList"), wText)
        assertTrue(wText.contains("addSpawn(MobCategory.MONSTER, 10, new net.minecraft.world.level.biome.MobSpawnSettings.SpawnerData(et, 1, 2))"), wText)
        assertTrue(wText.contains("new StructureSpawnOverride(StructureSpawnOverride.BoundingBoxType.STRUCTURE, net.minecraft.util.random.WeightedList.of())"), wText)
        assertTrue(wText.contains("Map<Identifier, LegacyLazyLoadedValue<String>> renderers = new HashMap<>()"), wText)
        assertTrue(wText.contains("Map<Identifier, LegacyWeightedRandomList<LegacyWeightedEntry.Wrapper<String>>> nestedMap = new HashMap<>()"), wText)
        assertTrue(wText.contains("LegacyLazyLoadedValue<Identifier> directLazy = new LegacyLazyLoadedValue<>(() -> null)"), wText)
        assertTrue(wText.contains("LegacyLazyLoadedValue<String> lazy = new LegacyLazyLoadedValue<>(() -> \"ok\")"), wText)
        assertTrue(wText.contains("LegacyWeightedEntry.Wrapper<List<String>>"), wText)
        assertTrue(wText.contains("common = LegacyWeightedEntry.wrap"), wText)
        assertTrue(wText.contains("WeightedList<net.minecraft.world.level.biome.MobSpawnSettings.SpawnerData> getMobsAt("), wText)
        assertTrue(wText.contains("LegacySpawnerData.toVanillaWeightedList(entries)"), wText)

        val gText = worldgenFile.readText()
        assertTrue(gText.contains("LegacyFeatureUtils.simplePatchConfiguration"), gText)
        assertTrue(gText.contains("implements LegacyToast"), gText)
        assertTrue(gText.contains("import com.modporter.generated.example.v2612.client.LegacyToast;"), gText)
        assertTrue(gText.contains("MapCodec<? extends net.minecraft.world.level.storage.loot.predicates.LootItemCondition>"), gText)
        assertTrue(gText.contains("public com.mojang.serialization.MapCodec<? extends net.minecraft.world.level.storage.loot.predicates.LootItemCondition> codec()"), gText)
        assertTrue(gText.contains("belowTrunkProvider(net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider.simple(net.minecraft.world.level.block.Blocks.DIRT))"), gText)
        assertTrue(gText.contains("new net.minecraft.world.level.levelgen.feature.stateproviders.RuleBasedStateProvider("), gText)
        assertTrue(gText.contains("placeTrunk(net.minecraft.world.level.WorldGenLevel l"), gText)
        assertTrue(gText.contains("helper(net.minecraft.world.level.WorldGenLevel reader"), gText)
        assertTrue(gText.contains("makeCap(net.minecraft.world.level.WorldGenLevel l"), gText)
        assertTrue(gText.contains("c.stemProvider().getState(l, r, p)"), gText)

        val bText = blockEntityUiFile.readText()
        assertTrue(bText.contains("DataComponents.PROVIDES_BANNER_PATTERNS"), bText)
        assertTrue(bText.contains("CauldronInteractions.WATER.put(item, net.minecraft.core.cauldron.CauldronInteractions::dyedItemIteration)"), bText)
        assertTrue(bText.contains("addParticle(opts, true, false, 0, 1, 2, 0, 0, 0)"), bText)
        assertTrue(bText.contains("canPlaceLiquid(net.minecraft.world.entity.LivingEntity"), bText)
        assertTrue(bText.contains("customServerAiStep(net.minecraft.server.level.ServerLevel modporterLevel)"), bText)
        assertContains(bText, "super.wantsToPickUp(modporterLevel, stack)")
        assertContains(bText, "InventoryCarrier.pickUpItem(modporterLevel, this, this, item)")
        assertContains(bText, "subject.wantsToPickUp(getServerLevel(subject), null)")
        assertTrue(bText.contains("isInvulnerableTo(net.minecraft.server.level.ServerLevel modporterLevel, DamageSource src)"), bText)
        assertTrue(bText.contains("getLightDampening(BlockState s)"), bText)
        assertTrue(bText.contains("getEnchantPowerBonus(BlockState s, net.minecraft.world.level.BlockGetter r, BlockPos p)"), bText)
        assertTrue(bText.contains("onDestroyedByPlayer(BlockState s, Level l, BlockPos p, Player pl, net.minecraft.world.item.ItemStack modporterToolStack, boolean wh, FluidState fs)"), bText)

        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/util/LegacySpawnerData.java").exists())
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/worldgen/LegacyFeatureUtils.java").exists())
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/worldgen/LegacyRandomPatchConfiguration.java").exists())
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyToast.java").exists())
        for (rel in listOf(
            "util/LegacyWeight.java",
            "util/LegacyWeightedEntry.java",
            "util/LegacyWeightedRandomList.java",
            "util/LegacySpawnerData.java",
            "util/LegacyLazyLoadedValue.java",
            "worldgen/LegacyFeatureUtils.java",
            "client/LegacyToast.java"
        )) {
            val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612/$rel")
            assertTrue(generated.exists(), "Missing generated helper: $generated")
            assertTrue(generated.readText().contains("SPDX-License-Identifier: Apache-2.0"), "Missing SPDX header in $generated")
        }
    }

    @Test
    fun `LegacySpawnerData spawnerList mutates WeightedList Builder with unmodifiable getList without reflection`() {
        val (source, api) = fixture()
        put(
            api,
            "net/neoforged/neoforge/common/world/MobSpawnSettingsBuilder.java",
            """
            package net.neoforged.neoforge.common.world;
            import java.util.List;
            import net.minecraft.world.entity.MobCategory;
            import net.minecraft.world.level.biome.MobSpawnSettings;
            public class MobSpawnSettingsBuilder {
                public List<MobSpawnSettings.SpawnerData> getSpawner(MobCategory c) { return null; }
            }
            """.trimIndent()
        )
        put(
            source,
            "src/main/java/example/SpawnModifier.java",
            """
            package example;
            import java.util.List;
            import net.minecraft.world.entity.MobCategory;
            import net.minecraft.world.level.biome.MobSpawnSettings;
            import net.neoforged.neoforge.common.world.MobSpawnSettingsBuilder;
            public class SpawnModifier {
                public static List<MobSpawnSettings.SpawnerData> spawns(MobSpawnSettingsBuilder builder) {
                    return builder.getSpawner(MobCategory.MONSTER);
                }
            }
            """.trimIndent()
        )
        val report = apply(source, api)
        assertTrue(report.errors.isEmpty(), "Expected no migration errors: ${report.errors}")

        val utilDir = source.resolve("src/main/java/com/modporter/generated/example/v2612/util")
        val spawnerJava = utilDir.resolve("LegacySpawnerData.java")
        assertTrue(spawnerJava.exists(), "Expected generated LegacySpawnerData.java")
        val spawnerSrc = spawnerJava.readText()
        assertFalse("java.lang.reflect" in spawnerSrc, spawnerSrc)
        assertFalse("setAccessible" in spawnerSrc, spawnerSrc)
        assertFalse("getDeclared" in spawnerSrc, spawnerSrc)
        assertFalse("Class.forName" in spawnerSrc, spawnerSrc)
        assertFalse("MethodHandles" in spawnerSrc, spawnerSrc)

        val execDir = temp.resolve("spawner-exec")
        val stubFiles = listOf(
            put(
                execDir,
                "com/mojang/serialization/DataResult.java",
                """
                package com.mojang.serialization;
                import java.util.function.Supplier;
                public interface DataResult<R> {
                    static <R> DataResult<R> success(R r) { return new DataResult<>() {}; }
                    static <R> DataResult<R> error(Supplier<String> msg) { return new DataResult<>() {}; }
                }
                """.trimIndent()
            ),
            put(
                execDir,
                "com/mojang/serialization/MapCodec.java",
                """
                package com.mojang.serialization;
                import com.mojang.serialization.codecs.RecordCodecBuilder;
                import java.util.function.Function;
                public class MapCodec<A> {
                    public <O> RecordCodecBuilder.App<O, A> forGetter(Function<O, A> getter) { return new RecordCodecBuilder.App<>(); }
                    public Codec<A> codec() { return new Codec<>() {}; }
                }
                """.trimIndent()
            ),
            put(
                execDir,
                "com/mojang/serialization/Codec.java",
                """
                package com.mojang.serialization;
                import java.util.List;
                import java.util.function.Function;
                public interface Codec<A> {
                    Codec<Integer> INT = new Codec<>() {};
                    default MapCodec<A> fieldOf(String name) { return new MapCodec<>(); }
                    default Codec<List<A>> listOf() { return new Codec<>() {}; }
                    default <S> Codec<S> flatXmap(Function<? super A, ? extends DataResult<? extends S>> to, Function<? super S, ? extends DataResult<? extends A>> from) { return new Codec<>() {}; }
                    default <S> Codec<S> xmap(Function<? super A, ? extends S> to, Function<? super S, ? extends A> from) { return new Codec<>() {}; }
                }
                """.trimIndent()
            ),
            put(
                execDir,
                "com/mojang/serialization/codecs/RecordCodecBuilder.java",
                """
                package com.mojang.serialization.codecs;
                import com.mojang.serialization.Codec;
                import com.mojang.serialization.MapCodec;
                import java.util.function.BiFunction;
                import java.util.function.Function;
                public class RecordCodecBuilder<O, P> {
                    public static final class App<O, A> {}
                    public static <O> Codec<O> create(Function<Instance<O>, App<O, O>> f) { return new Codec<>() {}; }
                    public static <O> MapCodec<O> mapCodec(Function<Instance<O>, App<O, O>> f) { return new MapCodec<>(); }
                    public static final class Instance<O> {
                        public <A, B> Group2<O, A, B> group(App<O, A> a, App<O, B> b) { return new Group2<>(); }
                        public <A, B, C, D> Group4<O, A, B, C, D> group(App<O, A> a, App<O, B> b, App<O, C> c, App<O, D> d) { return new Group4<>(); }
                    }
                    public interface Func4<A, B, C, D, R> { R apply(A a, B b, C c, D d); }
                    public static final class Group2<O, A, B> {
                        public App<O, O> apply(Instance<O> inst, BiFunction<A, B, O> f) { return new App<>(); }
                    }
                    public static final class Group4<O, A, B, C, D> {
                        public App<O, O> apply(Instance<O> inst, Func4<A, B, C, D, O> f) { return new App<>(); }
                    }
                }
                """.trimIndent()
            ),
            put(
                execDir,
                "net/minecraft/util/ExtraCodecs.java",
                "package net.minecraft.util; import com.mojang.serialization.Codec; public class ExtraCodecs { public static final Codec<Integer> POSITIVE_INT = Codec.INT; }"
            ),
            put(
                execDir,
                "net/minecraft/util/RandomSource.java",
                "package net.minecraft.util; public interface RandomSource {}"
            ),
            put(
                execDir,
                "net/minecraft/world/entity/EntityType.java",
                """
                package net.minecraft.world.entity;
                import com.mojang.serialization.Codec;
                public class EntityType<T> {
                    private final String id;
                    public EntityType(String id) { this.id = id; }
                    public static String getKey(EntityType<?> type) { return type == null ? "null" : type.id; }
                    public Codec<EntityType<?>> byNameCodec() { return new Codec<>() {}; }
                    @Override public String toString() { return this.id; }
                }
                """.trimIndent()
            ),
            put(
                execDir,
                "net/minecraft/core/registries/BuiltInRegistries.java",
                """
                package net.minecraft.core.registries;
                import com.mojang.serialization.Codec;
                import net.minecraft.world.entity.EntityType;
                public class BuiltInRegistries {
                    public static final EntityType<Object> ENTITY_TYPE = new EntityType<>("stub:registry");
                }
                """.trimIndent()
            ),
            put(
                execDir,
                "net/minecraft/util/random/Weighted.java",
                "package net.minecraft.util.random; public record Weighted<T>(T value, int weight) {}"
            ),
            put(
                execDir,
                "net/minecraft/util/random/WeightedList.java",
                """
                package net.minecraft.util.random;
                import java.util.ArrayList;
                import java.util.Collection;
                import java.util.Collections;
                import java.util.List;
                import java.util.Optional;
                import java.util.function.Predicate;
                import net.minecraft.util.RandomSource;
                public class WeightedList<E> {
                    private final List<Weighted<E>> items;
                    public WeightedList(List<Weighted<E>> items) { this.items = List.copyOf(items); }
                    public static <E> Builder<E> builder() { return new Builder<>(); }
                    public List<Weighted<E>> unwrap() { return this.items; }
                    public Optional<E> getRandom(RandomSource random) { return this.items.isEmpty() ? Optional.empty() : Optional.of(this.items.get(0).value()); }
                    public static class Builder<E> {
                        private final List<Weighted<E>> result = new ArrayList<>();
                        public Builder<E> add(E val) { this.result.add(new Weighted<>(val, 1)); return this; }
                        public Builder<E> add(E val, int weight) { this.result.add(new Weighted<>(val, weight)); return this; }
                        public Builder<E> add(Weighted<E> weighted) { this.result.add(weighted); return this; }
                        public Builder<E> addAll(WeightedList<E> other) { this.result.addAll(other.unwrap()); return this; }
                        public Builder<E> addAll(Collection<Weighted<E>> other) { this.result.addAll(other); return this; }
                        public Builder<E> remove(Weighted<E> weighted) { this.result.remove(weighted); return this; }
                        public Builder<E> remove(E val) { this.result.removeIf(w -> java.util.Objects.equals(w.value(), val)); return this; }
                        public Builder<E> removeIf(Predicate<Weighted<E>> pred) { this.result.removeIf(pred); return this; }
                        public List<Weighted<E>> getList() { return Collections.unmodifiableList(this.result); }
                        public WeightedList<E> build() { return new WeightedList<>(this.result); }
                    }
                }
                """.trimIndent()
            ),
            put(
                execDir,
                "net/minecraft/world/level/biome/MobSpawnSettings.java",
                """
                package net.minecraft.world.level.biome;
                import net.minecraft.world.entity.EntityType;
                public class MobSpawnSettings {
                    public record SpawnerData(EntityType<?> type, int minCount, int maxCount) {}
                }
                """.trimIndent()
            ),
            put(
                execDir,
                "example/SpawnerListProbe.java",
                """
                package example;
                import com.modporter.generated.example.v2612.util.LegacySpawnerData;
                import java.util.Iterator;
                import java.util.List;
                import net.minecraft.util.random.Weighted;
                import net.minecraft.util.random.WeightedList;
                import net.minecraft.world.entity.EntityType;
                import net.minecraft.world.level.biome.MobSpawnSettings;
                public class SpawnerListProbe {
                    private static void check(boolean cond, String msg) {
                        if (!cond) throw new AssertionError(msg);
                    }
                    public static void main(String[] args) {
                        EntityType<?> tA = new EntityType<>("test:a");
                        EntityType<?> tB = new EntityType<>("test:b");
                        EntityType<?> tB2 = new EntityType<>("test:b2");
                        EntityType<?> tC = new EntityType<>("test:c");
                        LegacySpawnerData a = new LegacySpawnerData(tA, 10, 1, 2);
                        LegacySpawnerData b = new LegacySpawnerData(tB, 20, 2, 3);
                        LegacySpawnerData b2 = new LegacySpawnerData(tB2, 25, 2, 4);
                        LegacySpawnerData c = new LegacySpawnerData(tC, 30, 3, 5);

                        WeightedList.Builder<MobSpawnSettings.SpawnerData> builder = WeightedList.builder();
                        List<LegacySpawnerData> view = LegacySpawnerData.spawnerList(builder);
                        check(view.isEmpty(), "initially empty");

                        // Append fast path
                        check(view.add(a), "append a");
                        check(view.add(c), "append c");
                        check(view.size() == 2, "size 2");
                        check(builder.getList().size() == 2, "builder size 2");
                        check(builder.getList().get(0).weight() == 10 && builder.getList().get(1).weight() == 30, "weights preserved");

                        // Mid-list insert
                        view.add(1, b);
                        check(view.equals(List.of(a, b, c)), "order [a, b, c]");

                        // Replace via set
                        LegacySpawnerData prev = view.set(1, b2);
                        check(prev.equals(b), "set returned prev b");
                        check(view.equals(List.of(a, b2, c)), "order [a, b2, c]");

                        // Remove by index
                        LegacySpawnerData rem = view.remove(0);
                        check(rem.equals(a), "removed a");
                        check(view.equals(List.of(b2, c)), "order [b2, c]");

                        // Iterator remove + removeIf
                        Iterator<LegacySpawnerData> it = view.iterator();
                        check(it.next().equals(b2), "iter first b2");
                        it.remove();
                        check(view.equals(List.of(c)), "order [c]");
                        check(view.add(a), "re-add a");
                        check(view.removeIf(e -> e.type() == tC), "removeIf c");
                        check(view.equals(List.of(a)), "order [a]");

                        // Atomic out-of-bounds checks leave builder unchanged
                        List<Weighted<MobSpawnSettings.SpawnerData>> snapshot = List.copyOf(builder.getList());
                        for (Runnable bad : List.<Runnable>of(
                            () -> view.add(-1, b),
                            () -> view.add(view.size() + 1, b),
                            () -> view.set(99, b),
                            () -> view.remove(99)
                        )) {
                            boolean threw = false;
                            try {
                                bad.run();
                            } catch (IndexOutOfBoundsException expected) {
                                threw = true;
                            }
                            check(threw, "expected IndexOutOfBoundsException");
                            check(builder.getList().equals(snapshot), "builder unchanged after OOB");
                        }

                        // Clear
                        view.clear();
                        check(view.isEmpty() && builder.getList().isEmpty(), "cleared");
                    }
                }
                """.trimIndent()
            )
        )
        val generatedUtilFiles = listOf(
            utilDir.resolve("LegacyWeight.java"),
            utilDir.resolve("LegacyWeightedEntry.java"),
            utilDir.resolve("LegacyWeightedRandomList.java"),
            spawnerJava
        )
        val classesDir = execDir.resolve("classes").createDirectories()
        val diagnostics = java.io.ByteArrayOutputStream()
        val javacArgs = listOf("-proc:none", "-d", classesDir.toString()) +
            (stubFiles + generatedUtilFiles).map { it.toString() }
        val compiler = kotlin.test.assertNotNull(javax.tools.ToolProvider.getSystemJavaCompiler())
        val rc = compiler.run(null, diagnostics, diagnostics, *javacArgs.toTypedArray())
        assertEquals(0, rc, "Expected zero javac errors:\n${diagnostics.toString("UTF-8")}")

        val javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val proc = ProcessBuilder(javaBin, "-cp", classesDir.toString(), "example.SpawnerListProbe")
            .redirectErrorStream(true)
            .start()
        val output = proc.inputStream.bufferedReader().readText()
        val exit = proc.waitFor()
        assertEquals(0, exit, "SpawnerListProbe failed (exit=$exit):\n$output")
    }
}
