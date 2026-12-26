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
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612Wave2GenericContractsTest {
    @TempDir
    lateinit var temp: Path

    private fun put(root: Path, relative: String, source: String): Path =
        root.resolve(relative).also { it.parent.createDirectories(); it.writeText(source.trimIndent()) }

    private fun migrate(sources: Map<String, String>): Pair<Path, Map<String, String>> {
        val id = temp.toFile().list()?.size ?: 0
        val work = temp.resolve("case-$id")
        val api = work.resolve("api")
        apiStubs().forEach { (k, v) -> put(api, k, v) }
        val project = work.resolve("project")
        put(project, "gradle.properties", "mod_id=example\n")
        val files = sources.mapValues { (rel, text) -> put(project, "src/main/java/$rel", text) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(project.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val route = MigrationRoutes.planner.plan(
            PlatformCoordinate("neoforge", "1.21.1"),
            PlatformCoordinate("neoforge", "26.1.2")
        )
        val result = Neo2612ApiTypesPass(MigrationEngine.context(route, allowExperimental = true), { config }, { solver }).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        return project to files.mapValues { (_, p) -> p.readText() }
    }

    private fun apiStubs(): Map<String, String> = mapOf(
        "com/google/common/collect/Lists.java" to "package com.google.common.collect; import java.util.List; import java.util.function.Function; public class Lists { public static <F, T> List<T> transform(List<F> from, Function<? super F, ? extends T> fn) { return null; } }",
        "com/mojang/datafixers/util/Pair.java" to "package com.mojang.datafixers.util; public class Pair<F, S> { public F getFirst() { return null; } public S getSecond() { return null; } }",
        "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
        "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> { public static <T> ResourceKey<T> create(ResourceKey<? extends net.minecraft.core.Registry<T>> r, ResourceLocation l) { return null; } }",
        "net/minecraft/tags/TagKey.java" to "package net.minecraft.tags; import net.minecraft.resources.ResourceLocation; public class TagKey<T> { public ResourceLocation location() { return null; } }",
        "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
        "net/minecraft/core/Holder.java" to "package net.minecraft.core; public interface Holder<T> { T value(); class Reference<T> implements Holder<T> { public T value() { return null; } } }",
        "net/minecraft/core/HolderSet.java" to "package net.minecraft.core; import net.minecraft.tags.TagKey; public interface HolderSet<T> { class Named<T> implements HolderSet<T> {} }",
        "net/minecraft/core/HolderGetter.java" to "package net.minecraft.core; public interface HolderGetter<T> {}",
        "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; import java.util.Optional; import java.util.stream.Stream; import net.minecraft.resources.ResourceKey; public interface HolderLookup<T> extends HolderGetter<T> { interface RegistryLookup<T> extends HolderLookup<T> {} interface Provider { Stream<ResourceKey<? extends Registry<?>>> listRegistries(); <T> Optional<RegistryLookup<T>> lookup(ResourceKey<? extends Registry<? extends T>> key); <T> RegistryLookup<T> lookupOrThrow(ResourceKey<? extends Registry<? extends T>> key); } }",
        "net/minecraft/core/RegistryAccess.java" to "package net.minecraft.core; import java.util.Optional; import java.util.stream.Stream; import net.minecraft.resources.ResourceKey; public interface RegistryAccess extends HolderLookup.Provider { default Stream<ResourceKey<? extends Registry<?>>> listRegistries() { return Stream.empty(); } default <T> Optional<Registry<T>> registry(ResourceKey<? extends Registry<? extends T>> key) { return Optional.empty(); } default <T> Optional<HolderLookup.RegistryLookup<T>> lookup(ResourceKey<? extends Registry<? extends T>> key) { return Optional.empty(); } }",
        "net/minecraft/core/Registry.java" to "package net.minecraft.core; import com.mojang.datafixers.util.Pair; import java.util.stream.Stream; import net.minecraft.resources.ResourceKey; import net.minecraft.tags.TagKey; public interface Registry<T> extends HolderLookup.RegistryLookup<T> { ResourceKey<? extends Registry<T>> key(); Holder.Reference<T> getHolderOrThrow(ResourceKey<T> key); Stream<Pair<TagKey<T>, HolderSet.Named<T>>> getTags(); default HolderLookup.RegistryLookup<T> asTagAddingLookup() { return this; } }",
        "net/minecraft/core/NonNullList.java" to "package net.minecraft.core; import java.util.AbstractList; public class NonNullList<E> extends AbstractList<E> { public static <E> NonNullList<E> create() { return new NonNullList<>(); } public E get(int i) { return null; } public int size() { return 0; } }",
        "net/minecraft/nbt/CompoundTag.java" to "package net.minecraft.nbt; public class CompoundTag {}",
        "net/minecraft/commands/CommandSourceStack.java" to "package net.minecraft.commands; public class CommandSourceStack {}",
        "net/minecraft/sounds/SoundSource.java" to "package net.minecraft.sounds; public enum SoundSource { NEUTRAL }",
        "net/minecraft/world/damagesource/DamageSource.java" to "package net.minecraft.world.damagesource; public class DamageSource {}",
        "net/minecraft/world/level/block/Block.java" to "package net.minecraft.world.level.block; public class Block {}",
        "net/minecraft/world/level/block/entity/BannerPattern.java" to "package net.minecraft.world.level.block.entity; public class BannerPattern {}",
        "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
        "net/minecraft/world/item/ProjectileWeaponItem.java" to "package net.minecraft.world.item; public class ProjectileWeaponItem extends Item {}",
        "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
        "net/minecraft/world/item/crafting/RecipeInput.java" to "package net.minecraft.world.item.crafting; public interface RecipeInput {}",
        "net/minecraft/world/item/crafting/CraftingInput.java" to "package net.minecraft.world.item.crafting; public class CraftingInput implements RecipeInput {}",
        "net/minecraft/world/item/crafting/Ingredient.java" to "package net.minecraft.world.item.crafting; public class Ingredient {}",
        "net/minecraft/world/item/crafting/RecipeType.java" to "package net.minecraft.world.item.crafting; public interface RecipeType<T extends Recipe<?>> {}",
        "net/minecraft/world/item/crafting/RecipeSerializer.java" to "package net.minecraft.world.item.crafting; public interface RecipeSerializer<T extends Recipe<?>> {}",
        "net/minecraft/world/item/crafting/CookingBookCategory.java" to "package net.minecraft.world.item.crafting; public enum CookingBookCategory { MISC }",
        "net/minecraft/world/item/crafting/CraftingBookCategory.java" to "package net.minecraft.world.item.crafting; public enum CraftingBookCategory { MISC }",
        "net/minecraft/world/item/crafting/ShapedRecipePattern.java" to "package net.minecraft.world.item.crafting; public class ShapedRecipePattern {}",
        "net/minecraft/world/item/crafting/Recipe.java" to "package net.minecraft.world.item.crafting; import net.minecraft.core.HolderLookup; import net.minecraft.core.NonNullList; import net.minecraft.world.item.ItemStack; public interface Recipe<T extends RecipeInput> { ItemStack getResultItem(HolderLookup.Provider reg); default String getGroup() { return \"\"; } default ItemStack getToastSymbol() { return null; } NonNullList<Ingredient> getIngredients(); RecipeSerializer<?> getSerializer(); }",
        "net/minecraft/world/item/crafting/RecipeHolder.java" to "package net.minecraft.world.item.crafting; public record RecipeHolder<T extends Recipe<?>>(Object id, T value) {}",
        "net/minecraft/world/item/crafting/CraftingRecipe.java" to "package net.minecraft.world.item.crafting; public interface CraftingRecipe extends Recipe<CraftingInput> {}",
        "net/minecraft/world/item/crafting/AbstractCookingRecipe.java" to "package net.minecraft.world.item.crafting; import net.minecraft.world.item.ItemStack; public abstract class AbstractCookingRecipe implements Recipe<RecipeInput> { public interface Factory<T extends AbstractCookingRecipe> { T create(String g, CookingBookCategory c, Ingredient i, ItemStack r, float e, int ct); } public AbstractCookingRecipe(RecipeType<?> t, String g, CookingBookCategory c, Ingredient i, ItemStack r, float e, int ct) {} }",
        "net/minecraft/data/recipes/SimpleCookingRecipeBuilder.java" to "package net.minecraft.data.recipes; import net.minecraft.world.item.crafting.*; public class SimpleCookingRecipeBuilder { public static <T extends AbstractCookingRecipe> SimpleCookingRecipeBuilder generic(Ingredient i, String cat, Object res, float xp, int time, RecipeSerializer<T> ser, AbstractCookingRecipe.Factory<T> factory) { return null; } }",
        "net/minecraft/world/item/crafting/BlastingRecipe.java" to "package net.minecraft.world.item.crafting; import net.minecraft.world.item.ItemStack; public class BlastingRecipe extends AbstractCookingRecipe { public BlastingRecipe(String g, CookingBookCategory c, Ingredient i, ItemStack r, float e, int ct) { super(null, g, c, i, r, e, ct); } public RecipeSerializer<?> getSerializer() { return null; } public net.minecraft.core.NonNullList<Ingredient> getIngredients() { return null; } public ItemStack getResultItem(net.minecraft.core.HolderLookup.Provider p) { return null; } }",
        "net/minecraft/world/item/crafting/CampfireCookingRecipe.java" to "package net.minecraft.world.item.crafting; import net.minecraft.world.item.ItemStack; public class CampfireCookingRecipe extends AbstractCookingRecipe { public CampfireCookingRecipe(String g, CookingBookCategory c, Ingredient i, ItemStack r, float e, int ct) { super(null, g, c, i, r, e, ct); } public RecipeSerializer<?> getSerializer() { return null; } public net.minecraft.core.NonNullList<Ingredient> getIngredients() { return null; } public ItemStack getResultItem(net.minecraft.core.HolderLookup.Provider p) { return null; } }",
        "net/minecraft/world/item/crafting/SmeltingRecipe.java" to "package net.minecraft.world.item.crafting; import net.minecraft.world.item.ItemStack; public class SmeltingRecipe extends AbstractCookingRecipe { public SmeltingRecipe(String g, CookingBookCategory c, Ingredient i, ItemStack r, float e, int ct) { super(null, g, c, i, r, e, ct); } public RecipeSerializer<?> getSerializer() { return null; } public net.minecraft.core.NonNullList<Ingredient> getIngredients() { return null; } public ItemStack getResultItem(net.minecraft.core.HolderLookup.Provider p) { return null; } }",
        "net/minecraft/world/item/crafting/SmokingRecipe.java" to "package net.minecraft.world.item.crafting; import net.minecraft.world.item.ItemStack; public class SmokingRecipe extends AbstractCookingRecipe { public SmokingRecipe(String g, CookingBookCategory c, Ingredient i, ItemStack r, float e, int ct) { super(null, g, c, i, r, e, ct); } public RecipeSerializer<?> getSerializer() { return null; } public net.minecraft.core.NonNullList<Ingredient> getIngredients() { return null; } public ItemStack getResultItem(net.minecraft.core.HolderLookup.Provider p) { return null; } }",
        "net/minecraft/world/item/crafting/StonecutterRecipe.java" to "package net.minecraft.world.item.crafting; import net.minecraft.core.HolderLookup; import net.minecraft.core.NonNullList; import net.minecraft.world.item.ItemStack; public class StonecutterRecipe implements Recipe<RecipeInput> { public StonecutterRecipe(String g, Ingredient i, ItemStack r) {} public String getGroup() { return \"\"; } public NonNullList<Ingredient> getIngredients() { return null; } public ItemStack getResultItem(HolderLookup.Provider p) { return null; } public RecipeSerializer<?> getSerializer() { return null; } }",
        "net/minecraft/world/item/crafting/ShapedRecipe.java" to "package net.minecraft.world.item.crafting; import net.minecraft.core.HolderLookup; import net.minecraft.core.NonNullList; import net.minecraft.world.item.ItemStack; public class ShapedRecipe implements CraftingRecipe { public ShapedRecipe(String g, CraftingBookCategory c, ShapedRecipePattern p, ItemStack r) {} public NonNullList<Ingredient> getIngredients() { return null; } public ItemStack getResultItem(HolderLookup.Provider p) { return null; } public RecipeSerializer<? extends ShapedRecipe> getSerializer() { return null; } }",
        "net/minecraft/world/item/crafting/ShapelessRecipe.java" to "package net.minecraft.world.item.crafting; import net.minecraft.core.HolderLookup; import net.minecraft.core.NonNullList; import net.minecraft.world.item.ItemStack; public class ShapelessRecipe implements CraftingRecipe { public ShapelessRecipe(String g, CraftingBookCategory c, ItemStack r, NonNullList<Ingredient> i) {} public NonNullList<Ingredient> getIngredients() { return null; } public ItemStack getResultItem(HolderLookup.Provider p) { return null; } public RecipeSerializer<? extends ShapelessRecipe> getSerializer() { return null; } }",
        "net/minecraft/world/item/crafting/SmithingTransformRecipe.java" to "package net.minecraft.world.item.crafting; import net.minecraft.core.HolderLookup; import net.minecraft.core.NonNullList; import net.minecraft.world.item.ItemStack; public class SmithingTransformRecipe implements Recipe<RecipeInput> { public SmithingTransformRecipe(Ingredient t, Ingredient b, Ingredient a, ItemStack r) {} public NonNullList<Ingredient> getIngredients() { return null; } public ItemStack getResultItem(HolderLookup.Provider p) { return null; } public RecipeSerializer<?> getSerializer() { return null; } }",
        "net/minecraft/advancements/critereon/BlockPredicate.java" to "package net.minecraft.advancements.critereon; import java.util.Collection; import net.minecraft.tags.TagKey; import net.minecraft.world.level.block.Block; public class BlockPredicate { public static class Builder { public static Builder block() { return new Builder(); } public Builder of(Block... blocks) { return this; } public Builder of(Collection<Block> blocks) { return this; } public Builder of(TagKey<Block> tag) { return this; } public BlockPredicate build() { return null; } } }",
        "net/minecraft/world/item/AdventureModePredicate.java" to "package net.minecraft.world.item; import java.util.List; import net.minecraft.advancements.critereon.BlockPredicate; public class AdventureModePredicate { public AdventureModePredicate(List<BlockPredicate> p, boolean s) {} }",
        "net/minecraft/world/item/component/Tool.java" to "package net.minecraft.world.item.component; import java.util.List; import net.minecraft.tags.TagKey; import net.minecraft.world.level.block.Block; public record Tool(List<Rule> rules, float speed, int dmg) { public record Rule() { public static Rule overrideSpeed(List<Block> b, float s) { return null; } public static Rule overrideSpeed(TagKey<Block> t, float s) { return null; } public static Rule deniesDrops(TagKey<Block> t) { return null; } public static Rule minesAndDrops(TagKey<Block> t, float s) { return null; } } }",
        "net/minecraft/advancements/critereon/EntityPredicate.java" to "package net.minecraft.advancements.critereon; import net.minecraft.tags.TagKey; import net.minecraft.world.entity.EntityType; public class EntityPredicate { public static class Builder { public static Builder entity() { return new Builder(); } public Builder of(EntityType<?> t) { return this; } public Builder of(TagKey<EntityType<?>> t) { return this; } } }",
        "net/minecraft/advancements/critereon/EntityEquipmentPredicate.java" to "package net.minecraft.advancements.critereon; import net.minecraft.core.HolderLookup; import net.minecraft.world.level.block.entity.BannerPattern; public class EntityEquipmentPredicate { public static EntityEquipmentPredicate captainPredicate(HolderLookup.RegistryLookup<BannerPattern> p) { return null; } }",
        "net/minecraft/core/cauldron/CauldronInteraction.java" to "package net.minecraft.core.cauldron; public interface CauldronInteraction { Object interact(Object state, Object level, Object pos, Object player, Object hand, Object stack); CauldronInteraction FILL_WATER = null; CauldronInteraction FILL_LAVA = null; CauldronInteraction FILL_POWDER_SNOW = null; }",
        "net/minecraft/server/MinecraftServer.java" to "package net.minecraft.server; import net.minecraft.server.level.ServerLevel; public abstract class MinecraftServer { public boolean areNpcsEnabled() { return true; } public boolean isSpawningAnimals() { return true; } public boolean isSpawningMonsters() { return true; } public boolean isPvpAllowed() { return true; } public void setPvpAllowed(boolean b) {} public boolean isFlightAllowed() { return false; } public void setFlightAllowed(boolean b) {} public abstract boolean isCommandBlockEnabled(); public abstract int getOperatorUserPermissionLevel(); public int getSpawnProtectionRadius() { return 16; } public int getSpawnRadius(ServerLevel l) { return 10; } }",
        "net/minecraft/world/level/border/WorldBorder.java" to "package net.minecraft.world.level.border; public class WorldBorder { public record Settings() {} }",
        "net/minecraft/world/level/storage/LevelData.java" to "package net.minecraft.world.level.storage; public interface LevelData { long getDayTime(); }",
        "net/minecraft/world/level/storage/WritableLevelData.java" to "package net.minecraft.world.level.storage; import net.minecraft.core.BlockPos; public interface WritableLevelData extends LevelData { void setSpawn(BlockPos pos, float angle); }",
        "net/minecraft/world/level/storage/ServerLevelData.java" to "package net.minecraft.world.level.storage; import net.minecraft.world.level.border.WorldBorder; public interface ServerLevelData extends WritableLevelData { void setDayTime(long t); int getClearWeatherTime(); void setClearWeatherTime(int t); int getRainTime(); void setRainTime(int t); int getThunderTime(); void setThunderTime(int t); int getWanderingTraderSpawnDelay(); void setWanderingTraderSpawnDelay(int d); int getWanderingTraderSpawnChance(); void setWanderingTraderSpawnChance(int c); WorldBorder.Settings getWorldBorder(); void setWorldBorder(WorldBorder.Settings s); }",
        "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; import net.minecraft.world.level.storage.LevelData; public abstract class Level { public LevelData getLevelData() { return null; } }",
        "net/minecraft/server/level/ServerLevel.java" to "package net.minecraft.server.level; import net.minecraft.world.level.Level; public class ServerLevel extends Level {}",
        "net/minecraft/world/level/Explosion.java" to "package net.minecraft.world.level; import java.util.List; import java.util.Map; import net.minecraft.core.BlockPos; import net.minecraft.world.entity.Entity; import net.minecraft.world.entity.player.Player; public class Explosion { public enum BlockInteraction { KEEP, DESTROY } public Explosion(Level l, Entity e, double x, double y, double z, float s, boolean f, BlockInteraction m) {} public void explode() {} public void finalizeExplosion(boolean p) {} public Map<Player, Object> getHitPlayers() { return null; } public List<BlockPos> getToBlow() { return null; } public void clearToBlow() {} }",
        "com/blamejared/crafttweaker_annotations/annotations/NativeTypeRegistration.java" to "package com.blamejared.crafttweaker_annotations.annotations; public @interface NativeTypeRegistration { Class<?> value(); String zenCodeName(); NativeConstructor[] constructors() default {}; }",
        "com/blamejared/crafttweaker_annotations/annotations/NativeConstructor.java" to "package com.blamejared.crafttweaker_annotations.annotations; public @interface NativeConstructor { ConstructorParameter[] value(); @interface ConstructorParameter { Class<?> type(); String name(); String description() default \"\"; String examples() default \"\"; } }",
        "org/openzen/zencode/java/ZenCodeType.java" to "package org.openzen.zencode.java; import java.lang.annotation.*; public class ZenCodeType { public @interface StaticExpansionMethod {} @Target(ElementType.TYPE_USE) public @interface Nullable {} }",
        "net/minecraft/world/entity/EntityType.java" to "package net.minecraft.world.entity; public class EntityType<T> {}",
        "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; import net.minecraft.commands.CommandSourceStack; import net.minecraft.world.damagesource.DamageSource; public abstract class Entity { public CommandSourceStack createCommandSourceStack() { return null; } public boolean isInvulnerableTo(DamageSource s) { return false; } }",
        "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; import net.minecraft.world.item.ItemStack; public abstract class LivingEntity extends Entity { public Iterable<ItemStack> getAllSlots() { return null; } public boolean canTakeItem(ItemStack s) { return false; } }",
        "net/minecraft/world/entity/decoration/ArmorStand.java" to "package net.minecraft.world.entity.decoration; import net.minecraft.world.entity.LivingEntity; public class ArmorStand extends LivingEntity {}",
        "net/minecraft/world/entity/Mob.java" to "package net.minecraft.world.entity; import net.minecraft.world.item.ItemStack; import net.minecraft.world.item.ProjectileWeaponItem; public abstract class Mob extends LivingEntity { public boolean canFireProjectileWeapon(ProjectileWeaponItem w) { return false; } public ItemStack equipItemIfPossible(ItemStack s) { return null; } public boolean wantsToPickUp(ItemStack s) { return false; } }",
        "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; import net.minecraft.nbt.CompoundTag; import net.minecraft.world.entity.LivingEntity; public abstract class Player extends LivingEntity { public CompoundTag getShoulderEntityLeft() { return null; } public CompoundTag getShoulderEntityRight() { return null; } public boolean setEntityOnShoulder(CompoundTag t) { return false; } public void sweepAttack() {} public void respawn() {} }",
        "net/minecraft/server/level/ServerPlayer.java" to "package net.minecraft.server.level; import net.minecraft.world.entity.player.Player; public class ServerPlayer extends Player {}",
        "net/minecraft/client/player/LocalPlayer.java" to "package net.minecraft.client.player; import net.minecraft.world.entity.player.Player; public class LocalPlayer extends Player {}",
        "net/minecraft/world/effect/MobEffect.java" to "package net.minecraft.world.effect; import net.minecraft.world.entity.LivingEntity; public class MobEffect { public boolean applyEffectTick(LivingEntity e, int amp) { return false; } }",
        "net/minecraft/world/effect/MobEffectInstance.java" to "package net.minecraft.world.effect; import net.minecraft.world.entity.LivingEntity; public class MobEffectInstance { public boolean tick(LivingEntity e, Runnable r) { return false; } }",
        "net/minecraft/world/entity/Shearable.java" to "package net.minecraft.world.entity; import net.minecraft.sounds.SoundSource; public interface Shearable { void shear(SoundSource s); }",
        "net/minecraft/world/level/storage/loot/IntRange.java" to "package net.minecraft.world.level.storage.loot; public class IntRange {}",
        "net/minecraft/world/level/storage/loot/predicates/TimeCheck.java" to "package net.minecraft.world.level.storage.loot.predicates; import net.minecraft.world.level.storage.loot.IntRange; public class TimeCheck { public static class Builder {} public static Builder time(IntRange r) { return null; } }"
    )

    @Test
    fun `Wave 2 vanilla recipe constructors, references, subclasses, and getResultItem adapters migrate without reflection`() {
        val sample = """
            package example;
            import java.util.Collection;
            import java.util.List;
            import java.util.function.Function;
            import java.util.function.Supplier;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.core.NonNullList;
            import net.minecraft.core.RegistryAccess;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.*;

            public class Wave2Recipes {
                interface CookingFactory<T extends AbstractCookingRecipe> {
                    T create(String g, CookingBookCategory c, Ingredient i, ItemStack r, float e, int t);
                }

                static class CustomShapeless extends ShapelessRecipe {
                    public CustomShapeless(CraftingBookCategory c, ItemStack res, NonNullList<Ingredient> ing) {
                        super("grp", c, res, ing);
                    }
                    @Override public NonNullList<Ingredient> getIngredients() { return NonNullList.create(); }
                    @Override public ItemStack getResultItem(HolderLookup.Provider p) { return null; }
                    @Override public RecipeSerializer<CustomShapeless> getSerializer() { return null; }
                }

                static <T> T withAccess(Function<RegistryAccess, T> fn) { return null; }

                static void exercise(
                    CookingBookCategory cCat, CraftingBookCategory crCat, Ingredient ing,
                    ItemStack stack, ShapedRecipePattern pat, NonNullList<Ingredient> ings,
                    ShapedRecipe shaped, ShapelessRecipe shapeless, StonecutterRecipe stone,
                    Recipe<?> anyRecipe, Collection<RecipeHolder<?>> holders
                ) {
                    BlastingRecipe br = new BlastingRecipe("", cCat, ing, stack, 1.0f, 100);
                    CampfireCookingRecipe ccr = new CampfireCookingRecipe("", cCat, ing, stack, 1.0f, 100);
                    SmeltingRecipe sr = new SmeltingRecipe("", cCat, ing, stack, 1.0f, 200);
                    SmokingRecipe smr = new SmokingRecipe("", cCat, ing, stack, 1.0f, 100);
                    StonecutterRecipe st = new StonecutterRecipe("", ing, stack);
                    ShapedRecipe shd = new ShapedRecipe("g", crCat, pat, stack);
                    ShapelessRecipe shl = new ShapelessRecipe("g", crCat, stack, ings);
                    SmithingTransformRecipe tr = new SmithingTransformRecipe(ing, ing, ing, stack);
                    CookingFactory<BlastingRecipe> bf = BlastingRecipe::new;
                    CookingFactory<CampfireCookingRecipe> cf = CampfireCookingRecipe::new;
                    CookingFactory<SmeltingRecipe> sf = SmeltingRecipe::new;
                    CookingFactory<SmokingRecipe> smf = SmokingRecipe::new;
                    String g1 = shaped.getGroup();
                    String g2 = shapeless.getGroup();
                    String g3 = stone.getGroup();
                    ItemStack icon = anyRecipe.getToastSymbol();
                    ItemStack r1 = withAccess(anyRecipe::getResultItem);
                    var r2 = holders.stream().map(h -> withAccess(h.value()::getResultItem)).toList();
                    var r3 = withAccess(ra -> holders.stream().map(h -> h.value().getResultItem(ra)).toList());
                }
            }
        """
        val (project, migrated) = migrate(mapOf("example/Wave2Recipes.java" to sample))
        val out = migrated.getValue("example/Wave2Recipes.java")
        assertContains(out, "super(new net.minecraft.world.item.crafting.Recipe.CommonInfo(true), new net.minecraft.world.item.crafting.CraftingRecipe.CraftingBookInfo(c, \"grp\")")
        assertContains(out, "public net.minecraft.world.item.crafting.RecipeSerializer<net.minecraft.world.item.crafting.ShapelessRecipe> getSerializer()")
        assertContains(out, "LegacyRecipeCompat.asShapelessSerializer(null)")
        assertContains(out, "new BlastingRecipe(new net.minecraft.world.item.crafting.Recipe.CommonInfo(true), new net.minecraft.world.item.crafting.AbstractCookingRecipe.CookingBookInfo(cCat, \"\")")
        assertContains(out, "new StonecutterRecipe(new net.minecraft.world.item.crafting.Recipe.CommonInfo(true), ing")
        assertContains(out, "new ShapedRecipe(new net.minecraft.world.item.crafting.Recipe.CommonInfo(true), new net.minecraft.world.item.crafting.CraftingRecipe.CraftingBookInfo(crCat, \"g\")")
        assertContains(out, "new ShapelessRecipe(new net.minecraft.world.item.crafting.Recipe.CommonInfo(true), new net.minecraft.world.item.crafting.CraftingRecipe.CraftingBookInfo(crCat, \"g\")")
        assertContains(out, "LegacyRecipeCompat.createSmithingTransformRecipe(ing, ing, ing, stack)")
        assertContains(out, "LegacyRecipeCompat::newBlastingRecipe")
        assertContains(out, "LegacyRecipeCompat::newCampfireCookingRecipe")
        assertContains(out, "LegacyRecipeCompat::newSmeltingRecipe")
        assertContains(out, "LegacyRecipeCompat::newSmokingRecipe")
        assertContains(out, "shaped.group()")
        assertContains(out, "shapeless.group()")
        assertContains(out, "stone.group()")
        assertContains(out, "LegacyRecipeCompat.getToastSymbol(anyRecipe)")
        assertContains(out, "(net.minecraft.core.RegistryAccess modporter\$registries) -> com.modporter.generated.example.v2612.recipes.LegacyRecipeResults.getResultItemOrEmpty(anyRecipe, modporter\$registries)")
        assertContains(out, "(net.minecraft.core.RegistryAccess modporter\$registries) -> com.modporter.generated.example.v2612.recipes.LegacyRecipeResults.getResultItemOrEmpty(h, modporter\$registries)")
        assertContains(out, "LegacyRecipeResults.getResultItemOrEmpty(h, ra)")

        val genCompat = project.resolve("src/main/java/com/modporter/generated/example/v2612/recipes/LegacyRecipeCompat.java")
        assertTrue(genCompat.isRegularFile(), "Missing generated $genCompat")
        val compatTxt = genCompat.readText()
        assertFalse("java.lang.reflect" in compatTxt, "Reflection leaked in $genCompat")
        assertFalse("net.neoforged" in compatTxt, "NeoForge import leaked in $genCompat")
    }

    @Test
    fun `cooking constructor references targeting AbstractCookingRecipe Factory stay native while custom 1_21_1 factories use compat`() {
        val sample = """
            package example;
            import net.minecraft.data.recipes.SimpleCookingRecipeBuilder;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.*;

            public class CookingFactoryTargets {
                interface Factory<T extends AbstractCookingRecipe> {
                    T create(String g, CookingBookCategory c, Ingredient i, ItemStack r, float e, int t);
                }
                interface SubFactory<T extends AbstractCookingRecipe> extends AbstractCookingRecipe.Factory<T> {}

                static <T extends AbstractCookingRecipe> void helper(String name, RecipeSerializer<T> ser, AbstractCookingRecipe.Factory<T> factory, int time) {}
                static <T extends AbstractCookingRecipe> void subHelper(SubFactory<T> factory) {}
                static <T extends AbstractCookingRecipe> void customHelper(Factory<T> factory) {}
                static AbstractCookingRecipe.Factory<SmeltingRecipe> makeNative() { return SmeltingRecipe::new; }
                static Factory<SmeltingRecipe> makeCustom() { return SmeltingRecipe::new; }

                static void exercise(Ingredient ing, RecipeSerializer<SmeltingRecipe> ser, RecipeSerializer<SmokingRecipe> smokeSer, boolean flag) {
                    helper("smelted", ser, SmeltingRecipe::new, 200);
                    helper("smoked", smokeSer, SmokingRecipe::new, 100);
                    helper("campfired", null, CampfireCookingRecipe::new, 600);
                    helper("blasted", null, BlastingRecipe::new, 100);
                    SimpleCookingRecipeBuilder.generic(ing, "FOOD", null, 0.3f, 100, smokeSer, SmokingRecipe::new);
                    AbstractCookingRecipe.Factory<SmeltingRecipe> nativeVar = SmeltingRecipe::new;
                    AbstractCookingRecipe.Factory<BlastingRecipe> condVar = flag ? BlastingRecipe::new : (BlastingRecipe::new);
                    subHelper(SmokingRecipe::new);
                    customHelper(SmeltingRecipe::new);
                    Factory<BlastingRecipe> customVar = BlastingRecipe::new;
                }
            }
        """
        val (_, migrated) = migrate(mapOf("example/CookingFactoryTargets.java" to sample))
        val out = migrated.getValue("example/CookingFactoryTargets.java")
        assertContains(out, "helper(\"smelted\", ser, SmeltingRecipe::new, 200);")
        assertContains(out, "helper(\"smoked\", smokeSer, SmokingRecipe::new, 100);")
        assertContains(out, "helper(\"campfired\", null, CampfireCookingRecipe::new, 600);")
        assertContains(out, "helper(\"blasted\", null, BlastingRecipe::new, 100);")
        assertContains(out, "SimpleCookingRecipeBuilder.generic(ing, \"FOOD\", null, 0.3f, 100, smokeSer, SmokingRecipe::new);")
        assertContains(out, "AbstractCookingRecipe.Factory<SmeltingRecipe> nativeVar = SmeltingRecipe::new;")
        assertContains(out, "flag ? BlastingRecipe::new : (BlastingRecipe::new);")
        assertContains(out, "subHelper(SmokingRecipe::new);")
        assertContains(out, "static AbstractCookingRecipe.Factory<SmeltingRecipe> makeNative() { return SmeltingRecipe::new; }")
        assertContains(out, "customHelper(com.modporter.generated.example.v2612.recipes.LegacyRecipeCompat::newSmeltingRecipe);")
        assertContains(out, "Factory<BlastingRecipe> customVar = com.modporter.generated.example.v2612.recipes.LegacyRecipeCompat::newBlastingRecipe;")
        assertContains(out, "static Factory<SmeltingRecipe> makeCustom() { return com.modporter.generated.example.v2612.recipes.LegacyRecipeCompat::newSmeltingRecipe; }")
    }

    @Test
    fun `Wave 2 predicate, Tool Rule, Registry, HolderLookup, and Cauldron contracts migrate without reflection`() {
        val sample = """
            package example;
            import com.google.common.collect.Lists;
            import com.mojang.datafixers.util.Pair;
            import java.util.List;
            import java.util.Optional;
            import java.util.stream.Stream;
            import net.minecraft.advancements.critereon.*;
            import net.minecraft.core.*;
            import net.minecraft.core.cauldron.CauldronInteraction;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.item.AdventureModePredicate;
            import net.minecraft.world.item.component.Tool;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.entity.BannerPattern;

            public class Wave2PredicatesAndRegistries {
                interface InteractionFn {
                    Object apply(Object a, Object b, Object c, Object d, Object e, Object f);
                }

                static class CustomLookup implements HolderLookup.Provider {
                    private final RegistryAccess delegate = null;
                    @Override public Stream<ResourceKey<? extends Registry<?>>> listRegistries() { return delegate.listRegistries(); }
                    @Override public <T> Optional<HolderLookup.RegistryLookup<T>> lookup(ResourceKey<? extends Registry<? extends T>> key) { return delegate.lookup(key).map(Registry::asTagAddingLookup); }
                    @Override public <T> HolderLookup.RegistryLookup<T> lookupOrThrow(ResourceKey<? extends Registry<? extends T>> key) { return null; }
                }

                static <T> T uncheck(Object o) { return (T) o; }

                static void exercise(
                    List<Block> blocks, TagKey<Block> blockTag, Block[] blockArr,
                    EntityType<?> entityType, TagKey<EntityType<?>> entityTag,
                    HolderLookup.RegistryLookup<BannerPattern> patterns,
                    Registry<Block> reg, ResourceKey<Registry<Block>> regKey, ResourceLocation id
                ) {
                    var a1 = new AdventureModePredicate(Lists.transform(blocks, b -> BlockPredicate.Builder.block().of(b).build()), true);
                    var b1 = BlockPredicate.Builder.block().of(blockTag);
                    var b2 = BlockPredicate.Builder.block().of(blockArr);
                    var r1 = Tool.Rule.overrideSpeed(blocks, 4.0f);
                    var r2 = Tool.Rule.overrideSpeed(blockTag, 4.0f);
                    var r3 = Tool.Rule.deniesDrops(blockTag);
                    var r4 = Tool.Rule.minesAndDrops(blockTag, 2.0f);
                    var e1 = EntityPredicate.Builder.entity().of(entityType);
                    var e2 = EntityPredicate.Builder.entity().of(entityTag);
                    var cap = EntityEquipmentPredicate.captainPredicate(patterns);
                    var tags = reg.getTags().map(Pair::getFirst).toList();
                    Holder.Reference<?> h = reg.getHolderOrThrow(uncheck(ResourceKey.create(regKey, id)));
                    InteractionFn w = CauldronInteraction.FILL_WATER::interact;
                    InteractionFn l = CauldronInteraction.FILL_LAVA::interact;
                    InteractionFn p = CauldronInteraction.FILL_POWDER_SNOW::interact;
                }
            }
        """
        val (project, migrated) = migrate(mapOf("example/Wave2PredicatesAndRegistries.java" to sample))
        val out = migrated.getValue("example/Wave2PredicatesAndRegistries.java")
        assertContains(out, "new AdventureModePredicate(Lists.transform(blocks, b -> com.modporter.generated.example.v2612.compat.LegacyVanillaAdapters.blockPredicateOf(net.minecraft.advancements.criterion.BlockPredicate.Builder.block(), b).build()))")
        assertContains(out, "LegacyVanillaAdapters.blockPredicateOf(net.minecraft.advancements.criterion.BlockPredicate.Builder.block(), blockTag)")
        assertContains(out, "LegacyVanillaAdapters.blockPredicateOf(net.minecraft.advancements.criterion.BlockPredicate.Builder.block(), blockArr)")
        assertContains(out, "LegacyVanillaAdapters.toolRuleOverrideSpeed(blocks, 4.0f)")
        assertContains(out, "LegacyVanillaAdapters.toolRuleOverrideSpeed(blockTag, 4.0f)")
        assertContains(out, "LegacyVanillaAdapters.toolRuleDeniesDrops(blockTag)")
        assertContains(out, "LegacyVanillaAdapters.toolRuleMinesAndDrops(blockTag, 2.0f)")
        assertContains(out, "LegacyVanillaAdapters.entityPredicateOf(net.minecraft.advancements.criterion.EntityPredicate.Builder.entity(), entityType)")
        assertContains(out, "LegacyVanillaAdapters.entityPredicateOf(net.minecraft.advancements.criterion.EntityPredicate.Builder.entity(), entityTag)")
        assertContains(out, "LegacyVanillaAdapters.captainPredicate(patterns)")
        assertContains(out, "listRegistryKeys()")
        assertContains(out, "LegacyVanillaAdapters::asTagAddingLookup")
        assertContains(out, "LegacyVanillaAdapters.getTagsAsPairs(reg)")
        assertContains(out, "LegacyVanillaAdapters.getHolderOrThrow(reg, uncheck(ResourceKey.create(regKey, id)))")
        assertContains(out, "CauldronInteractions::fillWaterInteraction")
        assertContains(out, "CauldronInteractions::fillLavaInteraction")
        assertContains(out, "CauldronInteractions::fillPowderSnowInteraction")

        val genAdapters = project.resolve("src/main/java/com/modporter/generated/example/v2612/compat/LegacyVanillaAdapters.java")
        assertTrue(genAdapters.isRegularFile(), "Missing generated $genAdapters")
        val txt = genAdapters.readText()
        assertFalse("java.lang.reflect" in txt, "Reflection leaked in $genAdapters")
        assertFalse("net.neoforged" in txt, "NeoForge import leaked in common helper $genAdapters")
        assertFalse("toolRuleDeniesDrops(List<Block>" in txt, "Ambiguous toolRuleDeniesDrops(List<Block>) overload leaked")
    }

    @Test
    fun `Wave 2 server, LevelData, Explosion, Entity, Player, Effect, and TimeCheck adapters preserve collision guards without reflection`() {
        val sample = """
            package example;
            import net.minecraft.client.player.LocalPlayer;
            import net.minecraft.core.BlockPos;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.server.level.ServerPlayer;
            import net.minecraft.sounds.SoundSource;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.effect.MobEffect;
            import net.minecraft.world.effect.MobEffectInstance;
            import net.minecraft.world.entity.*;
            import net.minecraft.world.entity.decoration.ArmorStand;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.ProjectileWeaponItem;
            import net.minecraft.world.level.Explosion;
            import net.minecraft.world.level.border.WorldBorder;
            import net.minecraft.world.level.storage.LevelData;
            import net.minecraft.world.level.storage.ServerLevelData;
            import net.minecraft.world.level.storage.WritableLevelData;
            import net.minecraft.world.level.storage.loot.IntRange;
            import net.minecraft.world.level.storage.loot.predicates.TimeCheck;

            public class Wave2ServerAndEntity {
                static void exercise(
                    MinecraftServer server, ServerLevel serverLevel,
                    LevelData ld, WritableLevelData wld, ServerLevelData sld,
                    BlockPos pos, WorldBorder.Settings border, Explosion exp,
                    Entity entity, LivingEntity living, Mob mob, Player player,
                    ServerPlayer sp, LocalPlayer lp, ArmorStand stand,
                    DamageSource dmg, ItemStack stack, ProjectileWeaponItem weapon,
                    MobEffect effect, MobEffectInstance effectInst, Shearable shearable,
                    IntRange range
                ) {
                    boolean b1 = server.areNpcsEnabled();
                    boolean b2 = server.isSpawningAnimals();
                    boolean b3 = server.isSpawningMonsters();
                    boolean b4 = server.isPvpAllowed();
                    server.setPvpAllowed(true);
                    boolean b5 = server.isFlightAllowed();
                    server.setFlightAllowed(true);
                    boolean b6 = server.isCommandBlockEnabled();
                    int perm = server.getOperatorUserPermissionLevel();
                    int spr = server.getSpawnProtectionRadius();
                    int sr = server.getSpawnRadius(serverLevel);

                    long dt = ld.getDayTime();
                    sld.setDayTime(100L);
                    int cw = sld.getClearWeatherTime();
                    sld.setClearWeatherTime(10);
                    int rt = sld.getRainTime();
                    sld.setRainTime(20);
                    int tt = sld.getThunderTime();
                    sld.setThunderTime(30);
                    int wtd = sld.getWanderingTraderSpawnDelay();
                    sld.setWanderingTraderSpawnDelay(40);
                    int wtc = sld.getWanderingTraderSpawnChance();
                    sld.setWanderingTraderSpawnChance(50);
                    WorldBorder.Settings wb = sld.getWorldBorder();
                    sld.setWorldBorder(border);
                    wld.setSpawn(pos, 15.0f);
                    int levelRain = ((ServerLevelData) serverLevel.getLevelData()).getRainTime();

                    exp.explode();
                    exp.finalizeExplosion(true);
                    var hp = exp.getHitPlayers();
                    var tb = exp.getToBlow();
                    exp.clearToBlow();

                    var cs1 = entity.createCommandSourceStack();
                    var cs2 = sp.createCommandSourceStack();
                    boolean inv = entity.isInvulnerableTo(dmg);
                    var slots1 = living.getAllSlots();
                    var slots2 = stand.getAllSlots();
                    boolean take = living.canTakeItem(stack);
                    boolean fire = mob.canFireProjectileWeapon(weapon);
                    ItemStack eq = mob.equipItemIfPossible(stack);
                    boolean pick = mob.wantsToPickUp(stack);
                    CompoundTag sl = player.getShoulderEntityLeft();
                    CompoundTag srr = player.getShoulderEntityRight();
                    boolean sat = player.setEntityOnShoulder(sl);
                    CompoundTag spLeft = sp.getShoulderEntityLeft();
                    player.sweepAttack();
                    player.respawn();
                    lp.respawn();
                    boolean eff1 = effect.applyEffectTick(living, 1);
                    boolean eff2 = effectInst.tick(living, () -> {});
                    shearable.shear(SoundSource.NEUTRAL);
                    var tc = TimeCheck.time(range);
                }
            }
        """
        val (project, migrated) = migrate(mapOf("example/Wave2ServerAndEntity.java" to sample))
        val out = migrated.getValue("example/Wave2ServerAndEntity.java")
        val helper = "com.modporter.generated.example.v2612.server.LegacyServerAndEntityAdapters"
        assertContains(out, "$helper.areNpcsEnabled(server)")
        assertContains(out, "$helper.isSpawningAnimals(server)")
        assertContains(out, "$helper.isSpawningMonsters(server)")
        assertContains(out, "$helper.isPvpAllowed(server)")
        assertContains(out, "$helper.setPvpAllowed(server, true)")
        assertContains(out, "$helper.isFlightAllowed(server)")
        assertContains(out, "$helper.setFlightAllowed(server, true)")
        assertContains(out, "$helper.isCommandBlockEnabled(server)")
        assertContains(out, "$helper.getOperatorUserPermissionLevel(server)")
        assertContains(out, "$helper.getSpawnProtectionRadius(server)")
        assertContains(out, "$helper.getSpawnRadius(server, serverLevel)")
        assertContains(out, "$helper.getDayTime(ld)")
        assertContains(out, "$helper.setDayTime(sld, 100L)")
        assertContains(out, "$helper.getClearWeatherTime(sld)")
        assertContains(out, "com.modporter.generated.example.v2612.server.LegacyServerApis.setClearWeatherTime(sld, 10)")
        assertContains(out, "$helper.getRainTime(sld)")
        assertContains(out, "com.modporter.generated.example.v2612.server.LegacyServerApis.setRainTime(sld, 20)")
        assertContains(out, "$helper.getThunderTime(sld)")
        assertContains(out, "com.modporter.generated.example.v2612.server.LegacyServerApis.setThunderTime(sld, 30)")
        assertContains(out, "$helper.getWanderingTraderSpawnDelay(sld)")
        assertContains(out, "$helper.setWanderingTraderSpawnDelay(sld, 40)")
        assertContains(out, "$helper.getWanderingTraderSpawnChance(sld)")
        assertContains(out, "$helper.setWanderingTraderSpawnChance(sld, 50)")
        assertContains(out, "$helper.getWorldBorder(sld)")
        assertContains(out, "$helper.setWorldBorder(sld, border)")
        assertContains(out, "$helper.setSpawn(wld, pos, 15.0f)")
        assertContains(out, "LegacyLevelWeather.getRainTime(serverLevel)")
        assertContains(out, "$helper.explode(exp)")
        assertContains(out, "$helper.finalizeExplosion(exp, true)")
        assertContains(out, "$helper.getHitPlayers(exp)")
        assertContains(out, "$helper.getToBlow(exp)")
        assertContains(out, "$helper.clearToBlow(exp)")
        assertContains(out, "$helper.createCommandSourceStack(entity)")
        assertContains(out, "sp.createCommandSourceStack()")
        assertContains(out, "$helper.isInvulnerableTo(entity, dmg)")
        assertContains(out, "$helper.getAllSlots(living)")
        assertContains(out, ".map(stand::getItemBySlot)")
        assertFalse("$helper.getAllSlots(stand)" in out, out)
        assertContains(out, "$helper.canTakeItem(living, stack)")
        assertContains(out, "$helper.canFireProjectileWeapon(mob, weapon)")
        assertContains(out, "$helper.equipItemIfPossible(mob, stack)")
        assertContains(out, "$helper.wantsToPickUp(mob, stack)")
        assertContains(out, "$helper.getShoulderEntityLeft(player)")
        assertContains(out, "$helper.getShoulderEntityRight(player)")
        assertContains(out, "$helper.setEntityOnShoulder(player, sl)")
        assertContains(out, "sp.getShoulderEntityLeft()")
        assertContains(out, "$helper.sweepAttack(player)")
        assertContains(out, "$helper.respawn(player)")
        assertContains(out, "lp.respawn()")
        assertContains(out, "$helper.applyEffectTick(effect, living, 1)")
        assertContains(out, "$helper.tickMobEffectInstance(effectInst, living")
        assertContains(out, "$helper.shear(shearable, SoundSource.NEUTRAL)")
        assertContains(out, "$helper.timeCheck(range)")

        val genAdapters = project.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyServerAndEntityAdapters.java")
        assertTrue(genAdapters.isRegularFile(), "Missing generated $genAdapters")
        val txt = genAdapters.readText()
        assertFalse("java.lang.reflect" in txt, "Reflection leaked in $genAdapters")
        assertContains(txt, "level.getRandom().nextFloat()")
        assertFalse("level.random" in txt, "Protected level.random leaked in $genAdapters")
        assertContains(txt, "living.isInvulnerableTo(serverLevel, source)")
        assertFalse("entity.isInvulnerableTo(serverLevel, source)" in txt, "Invalid Entity.isInvulnerableTo(ServerLevel, DamageSource) leaked in $genAdapters")
    }

    @Test
    fun `Wave 6e Explosion 8-arg constructor and NativeTypeRegistration NativeConstructor migrate without reflection`() {
        val sample = """
            package example;
            import com.blamejared.crafttweaker_annotations.annotations.NativeConstructor;
            import com.blamejared.crafttweaker_annotations.annotations.NativeTypeRegistration;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Explosion;
            import net.minecraft.world.level.Level;
            import org.openzen.zencode.java.ZenCodeType;

            @NativeTypeRegistration(value = Explosion.class, zenCodeName = "example.Explosion",
                constructors = {
                    @NativeConstructor({
                        @NativeConstructor.ConstructorParameter(name = "level", type = Level.class),
                        @NativeConstructor.ConstructorParameter(name = "entity", type = Entity.class),
                        @NativeConstructor.ConstructorParameter(name = "x", type = double.class),
                        @NativeConstructor.ConstructorParameter(name = "y", type = double.class),
                        @NativeConstructor.ConstructorParameter(name = "z", type = double.class),
                        @NativeConstructor.ConstructorParameter(name = "size", type = float.class),
                        @NativeConstructor.ConstructorParameter(name = "causesFire", type = boolean.class),
                        @NativeConstructor.ConstructorParameter(name = "mode", type = Explosion.BlockInteraction.class)
                    })
                })
            public class ExpandExplosionSample {
                public static Explosion make(Level level, Entity entity, double x, double y, double z, float size, boolean fire, Explosion.BlockInteraction mode) {
                    return new Explosion(level, entity, x, y, z, size, fire, mode);
                }
            }
        """
        val (project, migrated) = migrate(mapOf("example/ExpandExplosionSample.java" to sample))
        val out = migrated.getValue("example/ExpandExplosionSample.java")
        val helper = "com.modporter.generated.example.v2612.server.LegacyServerAndEntityAdapters"
        assertFalse("@NativeConstructor" in out, out)
        assertFalse("import com.blamejared.crafttweaker_annotations.annotations.NativeConstructor;" in out, out)
        assertFalse("constructors" in out, out)
        assertFalse("new Explosion(" in out, out)
        assertContains(out, "$helper.createExplosion(level, entity, x, y, z, size, fire, mode)")
        assertContains(out, "StaticExpansionMethod")
        assertContains(out, "create(net.minecraft.world.level.Level level")
        assertContains(out, "net.minecraft.world.entity.@org.openzen.zencode.java.ZenCodeType.Nullable Entity entity")

        val genAdapters = project.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyServerAndEntityAdapters.java")
        assertTrue(genAdapters.isRegularFile(), "Missing generated $genAdapters")
        val txt = genAdapters.readText()
        assertFalse("java.lang.reflect" in txt, "Reflection leaked in $genAdapters")
        assertContains(txt, "createExplosion(")
        assertContains(txt, "new ServerExplosion(")
    }
}
