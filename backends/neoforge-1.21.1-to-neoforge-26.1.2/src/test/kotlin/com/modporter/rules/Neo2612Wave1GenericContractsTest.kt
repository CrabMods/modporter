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
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612Wave1GenericContractsTest {
    @TempDir
    lateinit var temp: Path

    private fun put(root: Path, relative: String, source: String): Path =
        root.resolve(relative).also { it.parent.createDirectories(); it.writeText(source.trimIndent()) }

    private fun migrate(sources: Map<String, String>): Pair<Path, Map<String, String>> {
        val api = temp.resolve("api")
        apiStubs().forEach { (k, v) -> put(api, k, v) }
        val project = temp.resolve("project")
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
        "com/mojang/datafixers/util/Either.java" to "package com.mojang.datafixers.util; import java.util.function.Function; public abstract class Either<L, R> { public abstract <T> T map(Function<? super L, ? extends T> l, Function<? super R, ? extends T> r); }",
        "org/joml/Matrix3f.java" to "package org.joml; public class Matrix3f {}",
        "com/mojang/math/OctahedralGroup.java" to "package com.mojang.math; import org.joml.Matrix3f; public enum OctahedralGroup { IDENTITY; public Matrix3f transformation() { return null; } }",
        "com/mojang/serialization/Codec.java" to "package com.mojang.serialization; public interface Codec<A> {}",
        "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
        "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
        "net/minecraft/tags/TagKey.java" to "package net.minecraft.tags; public class TagKey<T> {}",
        "net/minecraft/util/Unit.java" to "package net.minecraft.util; public enum Unit { INSTANCE }",
        "net/minecraft/core/ClientAsset.java" to "package net.minecraft.core; public interface ClientAsset {}",
        "net/minecraft/core/Holder.java" to "package net.minecraft.core; public interface Holder<T> { T value(); interface Reference<T> extends Holder<T> {} }",
        "net/minecraft/core/HolderSet.java" to "package net.minecraft.core; public interface HolderSet<T> { static <T> HolderSet<T> direct(T... v) { return null; } }",
        "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public interface HolderLookup { interface Provider {} }",
        "net/minecraft/nbt/Tag.java" to "package net.minecraft.nbt; public interface Tag { byte TAG_COMPOUND = 10; }",
        "net/minecraft/nbt/ByteTag.java" to "package net.minecraft.nbt; public final class ByteTag implements Tag { public static ByteTag valueOf(byte b) { return null; } }",
        "net/minecraft/nbt/IntTag.java" to "package net.minecraft.nbt; public final class IntTag implements Tag { public static IntTag valueOf(int i) { return null; } }",
        "net/minecraft/nbt/LongTag.java" to "package net.minecraft.nbt; public final class LongTag implements Tag { public static LongTag valueOf(long l) { return null; } }",
        "net/minecraft/nbt/CompoundTag.java" to "package net.minecraft.nbt; public class CompoundTag implements Tag { public int size() { return 0; } }",
        "net/minecraft/nbt/CollectionTag.java" to "package net.minecraft.nbt; import java.util.AbstractList; public abstract class CollectionTag<T extends Tag> extends AbstractList<T> implements Tag { public abstract byte getElementType(); public boolean addTag(int index, Tag tag) { return false; } }",
        "net/minecraft/nbt/ListTag.java" to "package net.minecraft.nbt; public class ListTag extends CollectionTag<Tag> { public byte getElementType() { return 0; } public Tag get(int i) { return null; } public int size() { return 0; } }",
        "net/minecraft/nbt/ByteArrayTag.java" to "package net.minecraft.nbt; public class ByteArrayTag extends CollectionTag<ByteTag> { public byte getElementType() { return 1; } public ByteTag get(int i) { return null; } public int size() { return 0; } }",
        "net/minecraft/nbt/IntArrayTag.java" to "package net.minecraft.nbt; public class IntArrayTag extends CollectionTag<IntTag> { public byte getElementType() { return 3; } public IntTag get(int i) { return null; } public int size() { return 0; } }",
        "net/minecraft/nbt/LongArrayTag.java" to "package net.minecraft.nbt; public class LongArrayTag extends CollectionTag<LongTag> { public byte getElementType() { return 4; } public LongTag get(int i) { return null; } public int size() { return 0; } }",
        "net/minecraft/core/component/DataComponentType.java" to "package net.minecraft.core.component; public interface DataComponentType<T> {}",
        "net/minecraft/core/component/DataComponentPatch.java" to "package net.minecraft.core.component; import java.util.Optional; public class DataComponentPatch { public <T> Optional<? extends T> get(DataComponentType<? extends T> t) { return null; } }",
        "net/minecraft/core/component/DataComponentPredicate.java" to "package net.minecraft.core.component; public class DataComponentPredicate { public static final DataComponentPredicate EMPTY = new DataComponentPredicate(); public static DataComponentPredicate.Builder builder() { return null; } public static class Builder {} }",
        "net/minecraft/world/item/component/CustomData.java" to "package net.minecraft.world.item.component; import net.minecraft.nbt.CompoundTag; public class CustomData { public static CustomData of(CompoundTag tag) { return null; } public CompoundTag getUnsafe() { return null; } public int size() { return 0; } }",
        "net/minecraft/world/item/component/WrittenBookContent.java" to "package net.minecraft.world.item.component; public record WrittenBookContent() { public WrittenBookContent tryCraftCopy() { return null; } }",
        "net/minecraft/world/item/component/ResolvableProfile.java" to "package net.minecraft.world.item.component; import java.util.Optional; import java.util.UUID; public record ResolvableProfile() { public Optional<UUID> id() { return Optional.empty(); } }",
        "net/minecraft/world/item/component/CustomModelData.java" to "package net.minecraft.world.item.component; public record CustomModelData(int value) {}",
        "net/minecraft/world/item/component/Tool.java" to "package net.minecraft.world.item.component; import java.util.List; public record Tool(List<Rule> rules, float speed, int dmg) { public record Rule() {} }",
        "net/minecraft/world/item/alchemy/Potion.java" to "package net.minecraft.world.item.alchemy; import java.util.Optional; import net.minecraft.core.Holder; public class Potion { public static String getName(Optional<Holder<Potion>> p, String s) { return s; } }",
        "net/minecraft/world/item/alchemy/PotionContents.java" to "package net.minecraft.world.item.alchemy; import java.util.List; import java.util.Optional; import net.minecraft.core.Holder; public record PotionContents(Optional<Holder<Potion>> potion, Optional<Integer> color, List<Object> effects) {}",
        "net/minecraft/advancements/critereon/BlockPredicate.java" to "package net.minecraft.advancements.critereon; public class BlockPredicate {}",
        "net/minecraft/world/item/AdventureModePredicate.java" to "package net.minecraft.world.item; import java.util.List; import net.minecraft.advancements.critereon.BlockPredicate; public class AdventureModePredicate { public AdventureModePredicate(List<BlockPredicate> p, boolean s) {} public boolean showInTooltip() { return true; } public AdventureModePredicate withTooltip(boolean b) { return this; } }",
        "net/minecraft/world/item/component/ItemAttributeModifiers.java" to "package net.minecraft.world.item.component; import java.util.List; public record ItemAttributeModifiers(List<Entry> modifiers, boolean showInTooltip) { public record Entry() {} public ItemAttributeModifiers withTooltip(boolean b) { return this; } }",
        "net/minecraft/world/item/component/DyedItemColor.java" to "package net.minecraft.world.item.component; public record DyedItemColor(int rgb, boolean showInTooltip) { public DyedItemColor withTooltip(boolean b) { return this; } }",
        "net/minecraft/world/item/enchantment/ItemEnchantments.java" to "package net.minecraft.world.item.enchantment; public class ItemEnchantments { public ItemEnchantments withTooltip(boolean b) { return this; } }",
        "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; import net.minecraft.core.component.DataComponentType; public class ItemStack { public <T> T get(DataComponentType<? extends T> t) { return null; } public <T> T set(DataComponentType<? super T> t, T v) { return null; } public boolean has(DataComponentType<?> t) { return false; } }",
        "net/minecraft/world/item/component/ChargedProjectiles.java" to "package net.minecraft.world.item.component; import java.util.List; import net.minecraft.world.item.ItemStack; public class ChargedProjectiles { public static ChargedProjectiles of(ItemStack s) { return null; } public static ChargedProjectiles of(List<ItemStack> s) { return null; } public List<ItemStack> getItems() { return List.of(); } }",
        "net/minecraft/world/item/component/BundleContents.java" to "package net.minecraft.world.item.component; import java.util.List; import net.minecraft.world.item.ItemStack; public class BundleContents { public BundleContents(List<ItemStack> items) {} public Iterable<ItemStack> itemsCopy() { return List.of(); } }",
        "net/minecraft/world/item/component/ItemContainerContents.java" to "package net.minecraft.world.item.component; import java.util.List; import java.util.stream.Stream; import net.minecraft.world.item.ItemStack; public class ItemContainerContents { public Stream<ItemStack> stream() { return Stream.empty(); } public Iterable<ItemStack> nonEmptyItemsCopy() { return List.of(); } }",
        "net/minecraft/world/LockCode.java" to "package net.minecraft.world; public record LockCode(String key) {}",
        "net/minecraft/world/item/Instrument.java" to "package net.minecraft.world.item; public record Instrument(int useDuration) {}",
        "net/minecraft/world/entity/EntityType.java" to "package net.minecraft.world.entity; public class EntityType<T> {}",
        "net/minecraft/world/level/block/entity/BlockEntityType.java" to "package net.minecraft.world.level.block.entity; public class BlockEntityType<T> {}",
        "net/minecraft/world/level/block/entity/BeehiveBlockEntity.java" to "package net.minecraft.world.level.block.entity; import net.minecraft.world.item.component.CustomData; public class BeehiveBlockEntity { public record Occupant(CustomData entityData) {} }",
        "net/minecraft/world/item/crafting/Recipe.java" to "package net.minecraft.world.item.crafting; public interface Recipe<I> {}",
        "net/minecraft/core/component/DataComponents.java" to """
            package net.minecraft.core.component;
            import java.util.List;
            import net.minecraft.core.Holder;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.util.Unit;
            import net.minecraft.world.item.Instrument;
            import net.minecraft.world.item.component.CustomData;
            import net.minecraft.world.level.block.entity.BeehiveBlockEntity;
            public class DataComponents {
                public static final DataComponentType<Unit> HIDE_TOOLTIP = null;
                public static final DataComponentType<Unit> HIDE_ADDITIONAL_TOOLTIP = null;
                public static final DataComponentType<CustomData> ENTITY_DATA = null;
                public static final DataComponentType<CustomData> BLOCK_ENTITY_DATA = null;
                public static final DataComponentType<Holder<Instrument>> INSTRUMENT = null;
                public static final DataComponentType<Integer> OMINOUS_BOTTLE_AMPLIFIER = null;
                public static final DataComponentType<List<ResourceLocation>> RECIPES = null;
                public static final DataComponentType<List<BeehiveBlockEntity.Occupant>> BEES = null;
            }
        """,
        "net/minecraft/world/level/storage/loot/parameters/LootContextParam.java" to "package net.minecraft.world.level.storage.loot.parameters; import net.minecraft.resources.ResourceLocation; public class LootContextParam<T> { public ResourceLocation getName() { return null; } }",
        "net/minecraft/world/level/storage/loot/parameters/LootContextParams.java" to "package net.minecraft.world.level.storage.loot.parameters; import net.minecraft.world.item.ItemStack; public class LootContextParams { public static final LootContextParam<ItemStack> TOOL = null; }",
        "net/minecraft/world/level/storage/loot/LootParams.java" to "package net.minecraft.world.level.storage.loot; import net.minecraft.world.level.storage.loot.parameters.LootContextParam; public class LootParams { public boolean hasParam(LootContextParam<?> p) { return false; } public <T> T getParameter(LootContextParam<T> p) { return null; } public <T> T getOptionalParameter(LootContextParam<T> p) { return null; } public <T> T getParamOrNull(LootContextParam<T> p) { return null; } }",
        "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; import java.util.Optional; public interface Component { static MutableComponent selector(String p, Optional<Component> sep) { return null; } }",
        "net/minecraft/network/chat/MutableComponent.java" to "package net.minecraft.network.chat; public class MutableComponent implements Component {}",
        "net/minecraft/network/chat/ComponentSerialization.java" to "package net.minecraft.network.chat; import com.mojang.serialization.Codec; public class ComponentSerialization { public static final Codec<Component> FLAT_CODEC = null; }",
        "net/minecraft/network/chat/contents/ScoreContents.java" to "package net.minecraft.network.chat.contents; public class ScoreContents { public String getName() { return \"\"; } public String getObjective() { return \"\"; } }",
        "net/minecraft/network/chat/contents/SelectorContents.java" to "package net.minecraft.network.chat.contents; import java.util.Optional; import net.minecraft.network.chat.Component; public class SelectorContents { public String getPattern() { return \"\"; } public Optional<Component> getSeparator() { return Optional.empty(); } }",
        "net/minecraft/network/chat/contents/NbtContents.java" to "package net.minecraft.network.chat.contents; import java.util.Optional; import net.minecraft.network.chat.Component; public class NbtContents { public String getNbtPath() { return \"\"; } public Optional<Component> getSeparator() { return Optional.empty(); } public boolean isInterpreting() { return false; } }",
        "net/minecraft/network/chat/Style.java" to "package net.minecraft.network.chat; import net.minecraft.resources.ResourceLocation; public class Style { public ResourceLocation getFont() { return null; } }",
        "net/minecraft/util/valueproviders/ConstantInt.java" to "package net.minecraft.util.valueproviders; public class ConstantInt { public int getValue() { return 0; } }",
        "net/minecraft/util/valueproviders/FloatProvider.java" to "package net.minecraft.util.valueproviders; public abstract class FloatProvider { public abstract float getMinValue(); public abstract float getMaxValue(); }",
        "net/minecraft/world/Difficulty.java" to "package net.minecraft.world; public enum Difficulty { EASY; public String getKey() { return \"easy\"; } }",
        "net/minecraft/world/entity/HumanoidArm.java" to "package net.minecraft.world.entity; public enum HumanoidArm { LEFT; public String getKey() { return \"left\"; } }",
        "net/minecraft/world/entity/player/Player.java" to "package net.minecraft.world.entity.player; import net.minecraft.network.chat.Component; public class Player { public enum BedSleepingProblem { OTHER; public Component getMessage() { return null; } } }",
        "net/minecraft/world/level/BaseSpawner.java" to "package net.minecraft.world.level; public class BaseSpawner { public double getoSpin() { return 0; } }",
        "net/minecraft/world/level/BlockGetter.java" to "package net.minecraft.world.level; public interface BlockGetter { default int getMaxLightLevel() { return 15; } }",
        "net/minecraft/world/level/block/entity/DecoratedPotBlockEntity.java" to "package net.minecraft.world.level.block.entity; import net.minecraft.world.item.ItemStack; public class DecoratedPotBlockEntity { public ItemStack getPotAsItem() { return null; } }",
        "net/minecraft/server/level/ServerPlayer.java" to "package net.minecraft.server.level; public class ServerPlayer {}",
        "net/minecraft/server/PlayerAdvancements.java" to "package net.minecraft.server; import net.minecraft.server.level.ServerPlayer; public class PlayerAdvancements { public void flushDirty(ServerPlayer p) {} }",
        "net/minecraft/world/entity/npc/VillagerProfession.java" to "package net.minecraft.world.entity.npc; public record VillagerProfession(String name) {}",
        "net/minecraft/advancements/DisplayInfo.java" to "package net.minecraft.advancements; import java.util.Optional; import net.minecraft.resources.ResourceLocation; public class DisplayInfo { public Optional<ResourceLocation> getBackground() { return Optional.empty(); } }",
        "net/minecraft/advancements/AdvancementRewards.java" to "package net.minecraft.advancements; import java.util.List; import net.minecraft.resources.ResourceLocation; public record AdvancementRewards(List<ResourceLocation> recipes) {}",
        "net/minecraft/advancements/critereon/PlayerPredicate.java" to "package net.minecraft.advancements.critereon; import net.minecraft.resources.ResourceLocation; public class PlayerPredicate { public static class Builder { public Builder addRecipe(ResourceLocation r, boolean b) { return this; } } }",
        "net/minecraft/advancements/critereon/EntityTypePredicate.java" to "package net.minecraft.advancements.critereon; import net.minecraft.world.entity.EntityType; public class EntityTypePredicate { public boolean matches(EntityType<?> t) { return false; } }",
        "net/minecraft/advancements/critereon/EntitySubPredicates.java" to "package net.minecraft.advancements.critereon; import net.minecraft.core.HolderSet; public class EntitySubPredicates { public interface EntityHolderVariantPredicateType<V> { Object createPredicate(HolderSet<V> variants); } public static final EntityHolderVariantPredicateType<Object> PAINTING = null; public static final EntityHolderVariantPredicateType<Object> CAT = null; public static final EntityHolderVariantPredicateType<Object> FROG = null; public static final EntityHolderVariantPredicateType<Object> WOLF = null; }",
        "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; import net.minecraft.world.item.component.ItemAttributeModifiers; public class Item { public Item getCraftingRemainingItem() { return null; } public ItemAttributeModifiers getDefaultAttributeModifiers() { return null; } }",
        "net/minecraft/world/entity/player/Inventory.java" to "package net.minecraft.world.entity.player; import net.minecraft.world.item.ItemStack; public class Inventory { public ItemStack getArmor(int i) { return null; } public void setPickedItem(ItemStack s) {} public int findSlotMatchingUnusedItem(ItemStack s) { return -1; } }",
        "net/minecraft/world/entity/ai/attributes/AttributeModifier.java" to "package net.minecraft.world.entity.ai.attributes; import net.minecraft.nbt.CompoundTag; public class AttributeModifier { public CompoundTag save() { return null; } }",
        "net/minecraft/world/item/armortrim/TrimPattern.java" to "package net.minecraft.world.item.armortrim; import net.minecraft.core.Holder; import net.minecraft.world.item.Item; public record TrimPattern(Holder<Item> templateItem) {}",
        "net/minecraft/world/level/biome/Biome.java" to "package net.minecraft.world.level.biome; public class Biome { public int getWaterFogColor() { return 0; } }",
        "net/minecraft/world/food/FoodData.java" to "package net.minecraft.world.food; public class FoodData { public int getLastFoodLevel() { return 0; } }",
        "net/minecraft/world/level/block/entity/BlockEntity.java" to "package net.minecraft.world.level.block.entity; import net.minecraft.core.HolderLookup; import net.minecraft.nbt.CompoundTag; public class BlockEntity { public final CompoundTag saveWithoutMetadata(HolderLookup.Provider r) { return null; } }"
    )

    @Test
    fun `only the Minecraft Tool constructor receives a single creative flag in the full pass`() {
        val sample = """
            package example;
            import java.util.List;
            import net.minecraft.world.item.component.Tool;
            class ToolInputs {
                static class Other {
                    static class Tool {
                        Tool(int a, float b, int c) {}
                    }
                }
                Object make(List<Tool.Rule> rules) {
                    var unrelated = new Other.Tool(1, 1.0F, 1);
                    var explicit = new Tool(rules, 2.0F, 2, false);
                    return new Tool(rules, 1.0F, 1);
                }
            }
        """
        val (_, migrated) = migrate(mapOf("example/ToolInputs.java" to sample))
        val out = migrated.getValue("example/ToolInputs.java")
        assertContains(out, "return new Tool(rules, 1.0F, 1, true);")
        assertContains(out, "new Tool(rules, 2.0F, 2, false)")
        assertContains(out, "new Other.Tool(1, 1.0F, 1)")
        assertFalse("true, true" in out, out)
    }

    @Test
    fun `NBT collections and DataComponent contracts migrate cleanly without reflection`() {
        val sample = """
            package example;
            import com.google.common.collect.Lists;
            import java.util.List;
            import net.minecraft.core.Holder;
            import net.minecraft.core.component.*;
            import net.minecraft.nbt.*;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.util.Unit;
            import net.minecraft.world.LockCode;
            import net.minecraft.world.advancement.BlockPredicate;
            import net.minecraft.world.item.*;
            import net.minecraft.world.item.alchemy.*;
            import net.minecraft.world.item.component.*;
            import net.minecraft.world.item.enchantment.ItemEnchantments;
            import net.minecraft.world.level.block.entity.BeehiveBlockEntity;

            public class Wave1ComponentsAndNbt {
                interface CompAccess<T> {
                    <U> U _get(DataComponentType<? extends U> componentType);
                    <U> T _with(DataComponentType<U> componentType, U value);
                    <U> boolean _has(DataComponentType<U> componentType);
                }
                static boolean nbtCheck(Tag raw, ListTag list, ByteArrayTag bytes, IntArrayTag ints, LongArrayTag longs, CollectionTag<Tag> coll) {
                    if (raw instanceof CollectionTag<?> c) {
                        coll.add(bytes);
                        byte bt = c.getElementType();
                        byte lt = list.getElementType();
                        List<String> bs = Lists.transform(bytes, b -> b.toString());
                        for (ByteTag b : bytes) { bs.add(b.toString()); }
                        for (IntTag i : ints) { bs.add(i.toString()); }
                        for (LongTag l : longs) { bs.add(l.toString()); }
                        return bt == lt && bytes.contains(ByteTag.valueOf((byte) 1)) && ints.contains(IntTag.valueOf(1)) && longs.contains(LongTag.valueOf(1L));
                    }
                    return false;
                }
                static Object components(
                    CompAccess<?> acc, ItemStack stack, DataComponentPatch patch, CustomData customData,
                    WrittenBookContent book, ResolvableProfile profile, AdventureModePredicate adv,
                    ItemAttributeModifiers attrs, DyedItemColor dye, ItemEnchantments ench,
                    BundleContents bundle, ItemContainerContents container, LockCode lock,
                    BeehiveBlockEntity.Occupant bee, List<Tool.Rule> rules, Holder<Potion> potion,
                    Holder<Instrument> inst, List<ResourceLocation> recipes, List<BeehiveBlockEntity.Occupant> bees,
                    int cmdDynamic
                ) {
                    var predEmpty = DataComponentPredicate.EMPTY;
                    Tool t = new Tool(rules, 1.0F, 1);
                    PotionContents pc = new PotionContents(java.util.Optional.of(potion), java.util.Optional.empty(), List.of());
                    AdventureModePredicate amp = new AdventureModePredicate(List.of(), true);
                    ItemAttributeModifiers iam = new ItemAttributeModifiers(List.of(), false);
                    boolean s1 = adv.showInTooltip();
                    var s2 = adv.withTooltip(true);
                    var s3 = attrs.withTooltip(false);
                    var s4 = dye.withTooltip(true);
                    var s5 = ench.withTooltip(true);
                    CompoundTag unsafe = customData.getUnsafe();
                    int cdSize = customData.size();
                    WrittenBookContent copy = book.tryCraftCopy();
                    var pid = profile.id();
                    var cmd = new CustomModelData(cmdDynamic);
                    var pget = patch.get(DataComponents.ENTITY_DATA);
                    ChargedProjectiles cp1 = ChargedProjectiles.of(stack);
                    ChargedProjectiles cp2 = ChargedProjectiles.of(List.of(stack));
                    List<ItemStack> cpItems = cp1.getItems();
                    BundleContents b2 = new BundleContents(List.of(stack));
                    Iterable<ItemStack> bCopy = bundle.itemsCopy();
                    var contStream = container.stream();
                    var contCopy = container.nonEmptyItemsCopy();
                    LockCode lk = new LockCode("secret");
                    String lkey = lock.key();
                    CustomData beeData = bee.entityData();
                    boolean h1 = acc._has(DataComponents.HIDE_TOOLTIP);
                    var h2 = acc._with(DataComponents.HIDE_TOOLTIP, Unit.INSTANCE);
                    var h3 = acc._with(DataComponents.HIDE_ADDITIONAL_TOOLTIP, Unit.INSTANCE);
                    boolean h4 = stack.has(DataComponents.HIDE_TOOLTIP);
                    CustomData ed = acc._get(DataComponents.ENTITY_DATA);
                    acc._with(DataComponents.ENTITY_DATA, customData);
                    acc._with(DataComponents.BLOCK_ENTITY_DATA, customData);
                    acc._with(DataComponents.INSTRUMENT, inst);
                    acc._with(DataComponents.OMINOUS_BOTTLE_AMPLIFIER, 2);
                    acc._with(DataComponents.RECIPES, recipes);
                    acc._with(DataComponents.BEES, bees);
                    return predEmpty;
                }
            }
        """
        val (project, migrated) = migrate(mapOf("example/Wave1ComponentsAndNbt.java" to sample))
        val out = migrated.getValue("example/Wave1ComponentsAndNbt.java")
        assertFalse("CollectionTag<?>" in out, out)
        assertContains(out, "LegacyNbtCollections.getElementType(")
        assertContains(out, "LegacyNbtCollections.add(")
        assertContains(out, "LegacyNbtCollections.asList(")
        assertContains(out, "LegacyNbtCollections.contains(")
        assertContains(out, "DataComponentExactPredicate.EMPTY")
        assertContains(out, "new Tool(rules, 1.0F, 1, true)")
        assertContains(out, "java.util.Optional.empty())")
        assertContains(out, "new AdventureModePredicate(List.of())")
        assertContains(out, "new ItemAttributeModifiers(List.of())")
        assertContains(out, "customData.copyTag()")
        assertContains(out, "customData.copyTag().size()")
        assertContains(out, "LegacyDataComponents.withTooltip(")
        assertContains(out, "LegacyDataComponents.tryCraftCopy(book)")
        assertContains(out, "LegacyDataComponents.profileId(profile)")
        assertContains(out, "LegacyDataComponents.customModelData(cmdDynamic)")
        assertContains(out, "patch.getPatch(DataComponents.ENTITY_DATA)")
        assertContains(out, "LegacyDataComponents.chargedProjectileOf(stack)")
        assertContains(out, "LegacyDataComponents.chargedProjectilesOf(List.of(stack))")
        assertContains(out, "cp1.itemCopies()")
        assertContains(out, "LegacyDataComponents.bundleContentsOf(List.of(stack))")
        assertContains(out, "LegacyDataComponents.bundleItemsCopy(bundle)")
        assertContains(out, "container.allItemsCopyStream()")
        assertContains(out, "LegacyDataComponents.containerNonEmptyItemsCopy(container)")
        assertContains(out, "LegacyDataComponents.lockCode(\"secret\")")
        assertContains(out, "LegacyDataComponents.lockCodeKey(lock)")
        assertContains(out, "LegacyDataComponents.fromTypedEntityData(bee.entityData())")
        assertContains(out, "DataComponents.TOOLTIP_DISPLAY")
        assertContains(out, "LegacyDataComponents.hideTooltipDisplay()")
        assertContains(out, "LegacyDataComponents.hideAdditionalTooltipDisplay()")
        assertContains(out, "LegacyDataComponents.hasHideTooltip(stack)")
        assertContains(out, "LegacyDataComponents.fromTypedEntityData(acc._get(DataComponents.ENTITY_DATA))")
        assertContains(out, "LegacyDataComponents.toEntityData(customData)")
        assertContains(out, "LegacyDataComponents.toBlockEntityData(customData)")
        assertContains(out, "LegacyDataComponents.toInstrument(inst)")
        assertContains(out, "LegacyDataComponents.toOminousBottleAmplifier(2)")
        assertContains(out, "LegacyDataComponents.toRecipeKeys(recipes)")
        assertContains(out, "LegacyDataComponents.toBees(bees)")

        val genNbt = project.resolve("src/main/java/com/modporter/generated/example/v2612/nbt/LegacyNbtCollections.java")
        val genComp = project.resolve("src/main/java/com/modporter/generated/example/v2612/components/LegacyDataComponents.java")
        assertTrue(genNbt.isRegularFile(), "Missing generated $genNbt")
        assertTrue(genComp.isRegularFile(), "Missing generated $genComp")
        for (genFile in listOf(genNbt, genComp)) {
            val txt = genFile.readText()
            assertFalse("java.lang.reflect" in txt, "Reflection leaked in $genFile")
            assertFalse("net.neoforged" in txt, "NeoForge import in common-compatible helper $genFile")
        }
    }

    @Test
    fun `Vanilla value, context, predicate, item, and BlockEntity adapters migrate cleanly without reflection`() {
        val sample = """
            package example;
            import com.mojang.math.OctahedralGroup;
            import java.util.List;
            import java.util.Optional;
            import java.util.function.Function;
            import net.minecraft.advancements.*;
            import net.minecraft.advancements.critereon.*;
            import net.minecraft.core.*;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.network.chat.*;
            import net.minecraft.network.chat.contents.*;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.server.PlayerAdvancements;
            import net.minecraft.server.level.ServerPlayer;
            import net.minecraft.util.valueproviders.*;
            import net.minecraft.world.*;
            import net.minecraft.world.entity.*;
            import net.minecraft.world.entity.ai.attributes.AttributeModifier;
            import net.minecraft.world.entity.npc.VillagerProfession;
            import net.minecraft.world.entity.player.*;
            import net.minecraft.world.food.FoodData;
            import net.minecraft.world.item.*;
            import net.minecraft.world.item.alchemy.Potion;
            import net.minecraft.world.item.armortrim.TrimPattern;
            import net.minecraft.world.item.component.ItemAttributeModifiers;
            import net.minecraft.world.level.*;
            import net.minecraft.world.level.biome.Biome;
            import net.minecraft.world.level.block.entity.*;
            import net.minecraft.world.level.storage.loot.LootParams;
            import net.minecraft.world.level.storage.loot.parameters.*;
            import org.joml.Matrix3f;

            public class Wave1VanillaAdapters {
                static <T> T withAccess(Function<HolderLookup.Provider, T> fn) { return null; }
                static LootContextParam<ItemStack> toolKey() {
                    return LootContextParams.TOOL;
                }
                static void exercise(
                    LootContextParam<?> param, LootParams lootParams, ScoreContents score,
                    SelectorContents selector, NbtContents nbt, Component comp, Style style,
                    ConstantInt ci, FloatProvider fp, Difficulty diff, HumanoidArm arm,
                    Player.BedSleepingProblem bed, BaseSpawner spawner, BlockGetter bg,
                    DecoratedPotBlockEntity pot, OctahedralGroup group, Instrument inst,
                    VillagerProfession prof, DisplayInfo disp, AdvancementRewards rewards,
                    PlayerPredicate.Builder ppBuilder, EntityTypePredicate etPred, EntityType<?> et,
                    HolderSet<Object> variants, Item item, Inventory inv, ItemStack stack,
                    AttributeModifier mod, Optional<Holder<Potion>> optPot, TrimPattern trim,
                    Biome biome, FoodData food, PlayerAdvancements advs, ServerPlayer sp,
                    BlockEntity be, ResourceLocation id
                ) {
                    var cName = param.getName();
                    boolean lp1 = lootParams.hasParam(param);
                    var lp2 = lootParams.getParameter(param);
                    var lp3 = lootParams.getOptionalParameter(param);
                    var lp4 = lootParams.getParamOrNull(param);
                    String sn = score.getName();
                    String so = score.getObjective();
                    String selP = selector.getPattern();
                    var selS = selector.getSeparator();
                    String nbtP = nbt.getNbtPath();
                    var nbtS = nbt.getSeparator();
                    boolean nbtI = nbt.isInterpreting();
                    var selC = Component.selector("@p", Optional.of(comp));
                    var flat = ComponentSerialization.FLAT_CODEC;
                    int iv = ci.getValue();
                    float fmin = fp.getMinValue();
                    float fmax = fp.getMaxValue();
                    String dk = diff.getKey();
                    String ak = arm.getKey();
                    Component bm = bed.getMessage();
                    double os = spawner.getoSpin();
                    int ml = bg.getMaxLightLevel();
                    ItemStack potItem = pot.getPotAsItem();
                    Matrix3f mat = group.transformation();
                    int dur = inst.useDuration();
                    String vname = prof.name();
                    ResourceLocation bgId = disp.getBackground().orElse(null);
                    ResourceLocation font = style.getFont();
                    List<ResourceLocation> rids = rewards.recipes();
                    ppBuilder.addRecipe(id, true);
                    boolean m = etPred.matches(et);
                    var p1 = EntitySubPredicates.PAINTING.createPredicate(variants);
                    var p2 = EntitySubPredicates.CAT.createPredicate(variants);
                    var p3 = EntitySubPredicates.FROG.createPredicate(variants);
                    var p4 = EntitySubPredicates.WOLF.createPredicate(variants);
                    Item rem = item.getCraftingRemainingItem();
                    ItemAttributeModifiers defs = item.getDefaultAttributeModifiers();
                    ItemStack armStack = inv.getArmor(0);
                    inv.setPickedItem(stack);
                    int unused = inv.findSlotMatchingUnusedItem(stack);
                    CompoundTag savedMod = mod.save();
                    String pn = Potion.getName(optPot, "effect.");
                    Holder<Item> tmpl = trim.templateItem();
                    int wfc = biome.getWaterFogColor();
                    int fl = food.getLastFoodLevel();
                    advs.flushDirty(sp);
                    CompoundTag beTag = withAccess(be::saveWithoutMetadata);
                }
            }
        """
        val (project, migrated) = migrate(mapOf("example/Wave1VanillaAdapters.java" to sample))
        val out = migrated.getValue("example/Wave1VanillaAdapters.java")
        assertContains(out, "LegacyVanillaAdapters.toolContextKey()")
        assertContains(out, "param.name()")
        assertContains(out, "lootParams.contextMap().has(param)")
        assertContains(out, "lootParams.contextMap().getOrThrow(param)")
        assertContains(out, "lootParams.contextMap().getOptional(param)")
        assertContains(out, "LegacyVanillaAdapters.scoreContentsName(score)")
        assertContains(out, "score.objective()")
        assertContains(out, "selector.selector().source()")
        assertContains(out, "selector.separator()")
        assertContains(out, "nbt.nbtPath().source()")
        assertContains(out, "nbt.separator()")
        assertContains(out, "nbt.interpreting()")
        assertContains(out, "LegacyVanillaAdapters.selectorComponent(\"@p\", Optional.of(comp))")
        assertContains(out, "ComponentSerialization.CODEC")
        assertContains(out, "ci.value()")
        assertContains(out, "fp.min()")
        assertContains(out, "fp.max()")
        assertContains(out, "diff.getSerializedName()")
        assertContains(out, "arm.getSerializedName()")
        assertContains(out, "bed.message()")
        assertContains(out, "spawner.getOSpin()")
        assertContains(out, "LegacyVanillaAdapters.maxLightLevel(bg)")
        assertContains(out, "DecoratedPotBlockEntity.createDecoratedPotInstance(pot.getDecorations())")
        assertContains(out, "LegacyVanillaAdapters.transformationMatrix(group)")
        assertContains(out, "LegacyVanillaAdapters.instrumentUseDurationTicks(inst)")
        assertContains(out, "LegacyVanillaAdapters.villagerProfessionName(prof)")
        assertContains(out, ".map(net.minecraft.core.ClientAsset::id).orElse(null)")
        assertContains(out, "LegacyVanillaAdapters.styleFontId(style)")
        assertContains(out, "LegacyVanillaAdapters.recipeKeysToIds(rewards.recipes())")
        assertContains(out, "ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, id)")
        assertContains(out, "et.builtInRegistryHolder()")
        assertContains(out, "LegacyVanillaAdapters.variantSubPredicate(net.minecraft.core.component.DataComponents.PAINTING_VARIANT, variants)")
        assertContains(out, "LegacyVanillaAdapters.variantSubPredicate(net.minecraft.core.component.DataComponents.CAT_VARIANT, variants)")
        assertContains(out, "LegacyVanillaAdapters.variantSubPredicate(net.minecraft.core.component.DataComponents.FROG_VARIANT, variants)")
        assertContains(out, "LegacyVanillaAdapters.variantSubPredicate(net.minecraft.core.component.DataComponents.WOLF_VARIANT, variants)")
        assertContains(out, "LegacyVanillaAdapters.getCraftingRemainingItem(item)")
        assertContains(out, "LegacyVanillaAdapters.defaultAttributeModifiers(item)")
        assertContains(out, "LegacyVanillaAdapters.getArmor(inv, 0)")
        assertContains(out, "LegacyVanillaAdapters.setPickedItem(inv, stack)")
        assertContains(out, "LegacyVanillaAdapters.findSlotMatchingUnusedItem(inv, stack)")
        assertContains(out, "LegacyVanillaAdapters.saveAttributeModifier(mod)")
        assertContains(out, "LegacyVanillaAdapters.potionName(optPot, \"effect.\")")
        assertContains(out, "LegacyVanillaAdapters.trimPatternTemplateItem(trim)")
        assertContains(out, "LegacyVanillaAdapters.waterFogColor(biome)")
        assertContains(out, "food.getFoodLevel()")
        assertContains(out, "advs.flushDirty(sp, true)")
        assertContains(out, "(net.minecraft.core.HolderLookup.Provider modporter\$registries) -> be.saveWithoutMetadata(modporter\$registries)")

        val genAdapters = project.resolve("src/main/java/com/modporter/generated/example/v2612/compat/LegacyVanillaAdapters.java")
        assertTrue(genAdapters.isRegularFile(), "Missing generated $genAdapters")
        val txt = genAdapters.readText()
        assertFalse("java.lang.reflect" in txt, "Reflection leaked in $genAdapters")
        assertFalse("net.neoforged" in txt, "NeoForge import in common-compatible helper $genAdapters")
    }

    @Test
    fun `Unrelated getValue-as-scope and Either-map-stream pass cleanly while ConstantInt getValue and ItemContainerContents stream still rewrite`() {
        val sample = """
            package example;
            import com.mojang.datafixers.util.Either;
            import java.util.Collection;
            import java.util.List;
            import java.util.Map;
            import java.util.stream.Stream;
            import net.minecraft.util.valueproviders.ConstantInt;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.component.ItemContainerContents;

            public class UnrelatedResolutionProofs {
                record Handle(Object validator) {}
                record Wrapper(Map<String, Handle> entries) {}
                interface Meta { List<String> values(); }

                static boolean filterHandles(Map<String, Wrapper> data) {
                    return data.values().stream()
                        .map(Wrapper::entries)
                        .map(Map::entrySet)
                        .flatMap(Collection::stream)
                        .anyMatch(it -> it.getValue().validator() != null);
                }

                @SuppressWarnings("unchecked")
                static long countDeps(Either<Meta, Map<String, Object>> data) {
                    return data.map(a -> List.of(a.values()), m -> (List<String>) m.getOrDefault("k", List.of()))
                        .stream()
                        .count();
                }

                static int genuineConstant(ConstantInt ci) {
                    return ci.getValue();
                }

                static Stream<ItemStack> genuineStream(ItemContainerContents c) {
                    return c.stream();
                }
            }
        """
        val (_, migrated) = migrate(mapOf("example/UnrelatedResolutionProofs.java" to sample))
        val out = migrated.getValue("example/UnrelatedResolutionProofs.java")
        assertContains(out, "it.getValue().validator() != null")
        assertContains(out, "data.map(a -> List.of(a.values()), m -> (List<String>) m.getOrDefault(\"k\", List.of()))\n            .stream()")
        assertContains(out, "return ci.value();")
        assertContains(out, "return c.allItemsCopyStream();")
    }

    @Test
    fun `ItemStack BLOCK_ENTITY_DATA setters defer to LegacyServerCompat without double-wrapping fromTypedBlockEntityData`() {
        val sample = """
            package example;
            import net.minecraft.core.component.DataComponents;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.component.CustomData;

            public class BlockEntityComponentUses {
                static void writeStatement(ItemStack stack, CompoundTag tag) {
                    stack.set(DataComponents.BLOCK_ENTITY_DATA, CustomData.of(tag));
                }

                static CustomData writeAndReadPrevious(ItemStack stack, CustomData data) {
                    return stack.set(DataComponents.BLOCK_ENTITY_DATA, data);
                }

                static CustomData readOnly(ItemStack stack) {
                    return stack.get(DataComponents.BLOCK_ENTITY_DATA);
                }
            }
        """
        val (project, migrated) = migrate(mapOf("example/BlockEntityComponentUses.java" to sample))
        val out = migrated.getValue("example/BlockEntityComponentUses.java")
        assertContains(out, "com.modporter.generated.example.v2612.server.LegacyServerCompat.setBlockEntityCustomData(stack, tag);")
        assertContains(out, "return com.modporter.generated.example.v2612.server.LegacyServerCompat.setBlockEntityData(stack, data);")
        assertContains(out, "return com.modporter.generated.example.v2612.components.LegacyDataComponents.fromTypedBlockEntityData(stack.get(DataComponents.BLOCK_ENTITY_DATA));")
        assertFalse("fromTypedBlockEntityData(com.modporter.generated.example.v2612.server.LegacyServerCompat" in out, out)
        assertFalse("toBlockEntityData" in out, out)

        val compat = project.resolve("src/main/java/com/modporter/generated/example/v2612/server/LegacyServerCompat.java").readText()
        assertContains(compat, "public static net.minecraft.world.item.component.@Nullable CustomData setBlockEntityCustomData(")
        assertContains(compat, "public static net.minecraft.world.item.component.@Nullable CustomData setBlockEntityData(ItemStack stack, net.minecraft.world.item.component.@Nullable CustomData data)")
    }
}
