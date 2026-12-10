package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612RecipeData
import com.modporter.rules.neoforge1211to2612.Neo2612RecipeJsonFields
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** Tiered items, food builders, stack-sensitive crafting remainders, ingredient values and custom recipe JSON keys. */
class Neo2612ItemFamilyContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, content: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(content.trimIndent()) }
    private fun snapshot(root: Path) = Files.walk(root).use { stream -> stream.filter { it.isRegularFile() }
        .toList().associate { root.relativize(it).toString() to it.readText() } }
    private val items = "com.modporter.generated.example.v2612.items"

    private fun fixture(label: String): Pair<Path, Path> {
        val source = temp.resolve(label).createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api-$label")
        put(api, "net/minecraft/world/level/ItemLike.java", "package net.minecraft.world.level; public interface ItemLike {}")
        put(api, "net/minecraft/world/level/block/Block.java", "package net.minecraft.world.level.block; public class Block implements net.minecraft.world.level.ItemLike {}")
        put(api, "net/minecraft/tags/TagKey.java", "package net.minecraft.tags; public class TagKey<T> {}")
        put(api, "net/minecraft/tags/BlockTags.java", "package net.minecraft.tags; public class BlockTags { public static final TagKey<net.minecraft.world.level.block.Block> NEEDS_IRON_TOOL = null; }")
        put(api, "net/minecraft/tags/ItemTags.java", "package net.minecraft.tags; public class ItemTags { public static final TagKey<net.minecraft.world.item.Item> PLANKS = null; }")
        put(api, "net/neoforged/neoforge/common/extensions/IItemExtension.java", """
            package net.neoforged.neoforge.common.extensions;
            import net.minecraft.world.item.ItemStack;
            public interface IItemExtension {
                default boolean hasCraftingRemainingItem(ItemStack stack) { return false; }
                default ItemStack getCraftingRemainingItem(ItemStack stack) { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public final class ItemStack { public static final ItemStack EMPTY = null; public ItemStack(net.minecraft.world.level.ItemLike item) {} }
        """)
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            public class Item implements net.minecraft.world.level.ItemLike, net.neoforged.neoforge.common.extensions.IItemExtension {
                public Item(Properties properties) {}
                public net.minecraft.sounds.SoundEvent getEatingSound() { return null; }
                public static class Properties { public Properties food(net.minecraft.world.food.FoodProperties food) { return this; } }
            }
        """)
        put(api, "net/minecraft/sounds/SoundEvent.java", "package net.minecraft.sounds; public class SoundEvent {}")
        put(api, "net/minecraft/sounds/SoundEvents.java", "package net.minecraft.sounds; public class SoundEvents { public static final SoundEvent GENERIC_DRINK = null; }")
        put(api, "net/minecraft/world/item/BlockItem.java", "package net.minecraft.world.item; public class BlockItem extends Item { public BlockItem(net.minecraft.world.level.block.Block block, Item.Properties p) { super(p); } }")
        put(api, "net/minecraft/resources/ResourceKey.java", "package net.minecraft.resources; public final class ResourceKey<T> {}")
        put(api, "net/minecraft/core/Registry.java", "package net.minecraft.core; public interface Registry<T> {}")
        put(api, "net/minecraft/core/registries/Registries.java", """
            package net.minecraft.core.registries;
            public final class Registries {
                public static final net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<net.minecraft.world.level.block.Block>> BLOCK = null;
                public static final net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<net.minecraft.world.item.Item>> ITEM = null;
            }
        """)
        put(api, "net/neoforged/neoforge/registries/DeferredHolder.java", "package net.neoforged.neoforge.registries; public class DeferredHolder<R, T extends R> { public T get() { return null; } }")
        put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", """
            package net.neoforged.neoforge.registries;
            public class DeferredRegister<T> {
                public static <T> DeferredRegister<T> create(net.minecraft.resources.ResourceKey<? extends net.minecraft.core.Registry<T>> key, String namespace) { return null; }
                public <I extends T> DeferredHolder<T, I> register(String name, java.util.function.Supplier<? extends I> factory) { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/Items.java", "package net.minecraft.world.item; public class Items { public static final Item IRON_INGOT = null; public static final Item CHAIN = null; }")
        put(api, "net/minecraft/world/item/Tier.java", """
            package net.minecraft.world.item;
            public interface Tier {
                int getUses(); float getSpeed(); float getAttackDamageBonus(); int getEnchantmentValue();
                net.minecraft.tags.TagKey<net.minecraft.world.level.block.Block> getIncorrectBlocksForDrops();
                net.minecraft.world.item.crafting.Ingredient getRepairIngredient();
            }
        """)
        put(api, "net/minecraft/world/item/TieredItem.java", "package net.minecraft.world.item; public class TieredItem extends Item { public TieredItem(Tier tier, Item.Properties properties) { super(properties); } }")
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            public final class Ingredient {
                public static Ingredient of(net.minecraft.world.level.ItemLike... items) { return null; }
                public static Ingredient fromValues(java.util.stream.Stream<? extends Value> values) { return null; }
                public interface Value {}
                public record TagValue(net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) implements Value {}
                public record ItemValue(net.minecraft.world.item.ItemStack item) implements Value {}
                public Value[] getValues() { return null; }
                public boolean isCustom() { return false; }
            }
        """)
        put(api, "net/minecraft/world/effect/MobEffectInstance.java", "package net.minecraft.world.effect; public class MobEffectInstance { public MobEffectInstance(Object effect, int duration, int amplifier) {} }")
        put(api, "net/minecraft/world/effect/MobEffects.java", "package net.minecraft.world.effect; public class MobEffects { public static final Object HASTE = null; public static final Object CONFUSION = null; }")
        put(api, "net/minecraft/world/food/FoodProperties.java", """
            package net.minecraft.world.food;
            public record FoodProperties(int nutrition, float saturation, boolean canAlwaysEat, float eatSeconds,
                    java.util.Optional<net.minecraft.world.item.ItemStack> usingConvertsTo, java.util.List<Object> effects) {
                public static class Builder {
                    public Builder nutrition(int value) { return this; }
                    public Builder saturationModifier(float value) { return this; }
                    public Builder alwaysEdible() { return this; }
                    public Builder fast() { return this; }
                    public Builder effect(java.util.function.Supplier<net.minecraft.world.effect.MobEffectInstance> effect, float probability) { return this; }
                    public Builder usingConvertsTo(net.minecraft.world.level.ItemLike item) { return this; }
                    public FoodProperties build() { return null; }
                }
            }
        """)
        return source to api
    }

    private fun apply(source: Path, api: Path) = run {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    @Test fun `block item super arguments evaluate the block before properties exactly once`() {
        val (source, api) = fixture("block-item-captured-super")
        val item = put(source, "src/main/java/example/ChosenItem.java", """
            package example;
            import net.minecraft.world.item.BlockItem;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.block.Block;
            public class ChosenItem extends BlockItem {
                public ChosenItem(int tier) {
                    super(choose(tier), properties(tier));
                }
                private static Block choose(int tier) { return null; }
                private static Item.Properties properties(int tier) { return new Item.Properties(); }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = item.readText().replace(Regex("""\s+"""), " ")
        assertContains(text, "final net.minecraft.world.level.block.Block modporterBlock = choose(tier);", message = text)
        assertContains(text, "super(modporterBlock, properties(tier).overrideDescription(modporterBlock.getDescriptionId()));", message = text)
        assertEquals(1, Regex("""choose\(tier\)""").findAll(text).count())
    }

    @Test fun `tiered items keep the tier's durability repair and enchantability and a cached stateless tier`() {
        val (source, api) = fixture("tiered")
        val hammer = put(source, "src/main/java/example/Hammer.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.item.crafting.Ingredient;
            public class Hammer extends TieredItem {
                private static HammerTier tier;
                public Hammer(Properties properties) { super(makeTier(), properties); }
                private static Tier makeTier() {
                    if (tier == null) { tier = new HammerTier(); }
                    return tier;
                }
                private static class HammerTier implements Tier {
                    @Override public int getUses() { return 300; }
                    @Override public float getSpeed() { return 8.0F; }
                    @Override public float getAttackDamageBonus() { return 3.0F; }
                    @Override public net.minecraft.tags.TagKey<net.minecraft.world.level.block.Block> getIncorrectBlocksForDrops() { return net.minecraft.tags.BlockTags.NEEDS_IRON_TOOL; }
                    @Override public int getEnchantmentValue() { return 10; }
                    @Override public Ingredient getRepairIngredient() { return Ingredient.of(Items.IRON_INGOT); }
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = hammer.readText()
        assertTrue(output.contains("extends $items.LegacyTieredItem"), output)
        assertTrue(output.contains("private static net.minecraft.world.item.ToolMaterial tier;"), output)
        assertTrue(output.contains("tier = HammerTier.MODPORTER_MATERIAL;"), output)
        assertTrue(output.contains("super(makeTier(), properties, $items.LegacyTieredItem.TieredProperties.APPLY);"), output)
        val tag = source.resolve("src/main/resources/data/example/tags/item/modporter/repair/hammertier.json").readText()
        assertTrue(tag.contains("\"minecraft:iron_ingot\""), tag)
        val helper = source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyTieredItem.java").readText()
        assertTrue(helper.contains("super(enchantable(properties.durability(tier.durability()).repairable(tier.repairItems()), tier.enchantmentValue()));") &&
            helper.contains("return value > 0 ? properties.enchantable(value) : properties;"), helper)
    }

    @Test fun `a builder-registered repair item takes its derived id with a registration check`() {
        val (source, api) = fixture("builder")
        put(api, "com/tterrag/registrate/util/entry/ItemEntry.java", """
            package com.tterrag.registrate.util.entry;
            public class ItemEntry<T extends net.minecraft.world.item.Item> implements java.util.function.Supplier<T>, net.minecraft.world.level.ItemLike {
                public T get() { return null; } public net.minecraft.world.item.Item asItem() { return get(); }
            }
        """)
        put(api, "com/tterrag/registrate/builders/ItemBuilder.java", """
            package com.tterrag.registrate.builders;
            public class ItemBuilder<T extends net.minecraft.world.item.Item> {
                public ItemBuilder<T> lang(String name) { return this; }
                public com.tterrag.registrate.util.entry.ItemEntry<T> register() { return null; }
            }
        """)
        put(api, "com/tterrag/registrate/AbstractRegistrate.java", """
            package com.tterrag.registrate;
            public abstract class AbstractRegistrate<S extends AbstractRegistrate<S>> {
                protected AbstractRegistrate(String modid) {}
                public <T extends net.minecraft.world.item.Item> com.tterrag.registrate.builders.ItemBuilder<T> item(String name,
                    java.util.function.Function<net.minecraft.world.item.Item.Properties, T> factory) { return null; }
                public S tab(String tab) { return null; }
            }
        """)
        put(source, "src/main/java/example/ModRegistrate.java", """
            package example;
            public class ModRegistrate extends com.tterrag.registrate.AbstractRegistrate<ModRegistrate> {
                protected ModRegistrate(String modid) { super(modid); }
                public static ModRegistrate create(String modid) { ModRegistrate registrate = new ModRegistrate(modid); return registrate; }
            }
        """)
        put(source, "src/main/java/example/Mod.java", """
            package example;
            public class Mod {
                public static final String ID = "example";
                private static final ModRegistrate REGISTRATE = ModRegistrate.create(ID).tab("base");
                public static ModRegistrate registrate() { if (ID.isEmpty()) throw new IllegalStateException(); return REGISTRATE; }
            }
        """)
        put(source, "src/main/java/example/ModItems.java", """
            package example;
            import com.tterrag.registrate.util.entry.ItemEntry;
            import net.minecraft.world.item.Item;
            public class ModItems {
                private static final ModRegistrate REGISTRATE = Mod.registrate();
                public static final ItemEntry<Item> PLATE = REGISTRATE.item("plate", Item::new).lang("Plate").register();
            }
        """)
        put(source, "src/main/java/example/PlateTier.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.item.crafting.Ingredient;
            public class PlateTier implements Tier {
                @Override public int getUses() { return 10; }
                @Override public float getSpeed() { return 1.0F; }
                @Override public float getAttackDamageBonus() { return 2.0F; }
                @Override public net.minecraft.tags.TagKey<net.minecraft.world.level.block.Block> getIncorrectBlocksForDrops() { return net.minecraft.tags.BlockTags.NEEDS_IRON_TOOL; }
                @Override public int getEnchantmentValue() { return 1; }
                @Override public Ingredient getRepairIngredient() { return Ingredient.of(ModItems.PLATE.asItem()); }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val tag = source.resolve("src/main/resources/data/example/tags/item/modporter/repair/platetier.json")
        assertTrue(tag.exists() && "\"example:plate\"" in tag.readText(), source.toFile().walk().joinToString { it.name })
        val check = source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyRegisteredIds.java").readText()
        assertTrue("check(BuiltInRegistries.ITEM.getKey(example.ModItems.PLATE.get()), \"example:plate\");" in check, check)
    }

    @Test fun `food builders move eating time and effects into the consumable component`() {
        val (source, api) = fixture("food")
        val foods = put(source, "src/main/java/example/Foods.java", """
            package example;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.food.FoodProperties;
            import net.minecraft.world.effect.*;
            class Foods {
                static Item.Properties spicy() {
                    return new Item.Properties().food((new FoodProperties.Builder()).nutrition(2).saturationModifier(0.5F).fast()
                        .effect(() -> new MobEffectInstance(MobEffects.HASTE, 200, 0), 0.5F).alwaysEdible().build());
                }
                static Item.Properties plain() { return new Item.Properties().food(new FoodProperties.Builder().nutrition(4).build()); }
                public static final FoodProperties DRINK = (new FoodProperties.Builder()).nutrition(6).effect(() -> new MobEffectInstance(MobEffects.CONFUSION, 20 * 10, 1), 1.0F).build();
                static Item.Properties drink() { return new Item.Properties().food(DRINK); }
                static Item.Properties stew() { return new Item.Properties().food(new FoodProperties.Builder().nutrition(6).usingConvertsTo(net.minecraft.world.item.Items.IRON_INGOT).build()); }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = foods.readText().replace(Regex("\\s+"), " ")
        assertTrue(output.contains("food((new FoodProperties.Builder()).nutrition(2).saturationModifier(0.5F).alwaysEdible().build(), " +
            "net.minecraft.world.item.component.Consumables.defaultFood().consumeSeconds(0.8F).onConsume(new net.minecraft.world.item.consume_effects.ApplyStatusEffectsConsumeEffect(" +
            "new MobEffectInstance(MobEffects.HASTE, 200, 0), 0.5F)).build())"), output)
        assertTrue(output.contains("food(new FoodProperties.Builder().nutrition(4).build())"), output)
        assertTrue(output.contains("public static final FoodProperties DRINK = (new FoodProperties.Builder()).nutrition(6).build(); " +
            "public static final net.minecraft.world.item.component.Consumable DRINK_MODPORTER_CONSUMABLE = net.minecraft.world.item.component.Consumables.defaultFood()" +
            ".onConsume(new net.minecraft.world.item.consume_effects.ApplyStatusEffectsConsumeEffect(new MobEffectInstance(MobEffects.NAUSEA, 20 * 10, 1), 1.0F)).build();"), output)
        assertTrue(output.contains("food(DRINK, example.Foods.DRINK_MODPORTER_CONSUMABLE)"), output)
        assertTrue(output.contains("return new Item.Properties().food(new FoodProperties.Builder().nutrition(6).build()).usingConvertsTo(net.minecraft.world.item.Items.IRON_INGOT);"), output)
    }

    @Test fun `constant eating sounds move into the consumable and block helper registrations name repair items`() {
        val (source, api) = fixture("sounds")
        val coffee = put(source, "src/main/java/example/Coffee.java", """
            package example;
            import net.minecraft.sounds.*;
            public class Coffee extends net.minecraft.world.item.Item {
                public Coffee(Properties properties) { super(properties); }
                @Override public SoundEvent getEatingSound() { return SoundEvents.GENERIC_DRINK; }
            }
        """)
        put(source, "src/main/java/example/Blocks.java", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.block.Block;
            import net.neoforged.neoforge.registries.*;
            public class Blocks {
                public static final DeferredRegister<Block> BLOCKS = DeferredRegister.create(Registries.BLOCK, "example");
                public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(Registries.ITEM, "example");
                public static final DeferredHolder<Block, Block> GIANT = register("giant_cobblestone", Block::new);
                private static <T extends Block> DeferredHolder<Block, T> register(String name, java.util.function.Supplier<T> block) {
                    DeferredHolder<Block, T> ret = BLOCKS.register(name, block);
                    ITEMS.register(name, () -> new BlockItem(ret.get(), new Item.Properties()));
                    return ret;
                }
            }
        """)
        put(source, "src/main/java/example/Tiers.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.item.crafting.Ingredient;
            class GiantTier implements Tier {
                public int getUses() { return 1024; } public float getSpeed() { return 4.0F; } public float getAttackDamageBonus() { return 1.0F; }
                public int getEnchantmentValue() { return 5; }
                public net.minecraft.tags.TagKey<net.minecraft.world.level.block.Block> getIncorrectBlocksForDrops() { return net.minecraft.tags.BlockTags.NEEDS_IRON_TOOL; }
                public Ingredient getRepairIngredient() { return Ingredient.of(Blocks.GIANT.get()); }
            }
        """)
        // Other families refuse this fixture's block registration; the tier's repair item must still bind.
        val bound = apply(source, api)
        assertTrue(bound.errors.none { "Repair item" in it || "Repair ingredient" in it }, bound.errors.joinToString())
        source.resolve("src/main/java/example/Blocks.java").deleteExisting(); source.resolve("src/main/java/example/Tiers.java").deleteExisting()
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertFalse(coffee.readText().contains("@Override"), coffee.readText())
        val sounds = source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyConsumableSounds.java").readText()
        assertTrue(sounds.contains("new Sounds(example.Coffee.class, () -> holder(net.minecraft.sounds.SoundEvents.GENERIC_DRINK), null)") &&
            sounds.contains("@EventBusSubscriber(modid = \"example\")"), sounds)
    }

    @Test fun `vanilla registry renames backed by a data fixer rename qualified and statically imported reads`() {
        val (source, api) = fixture("chain")
        val recipe = put(source, "src/main/java/example/Chains.java", """
            package example;
            import net.minecraft.world.item.Items;
            class Chains { static Object chain() { return Items.CHAIN; } }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(recipe.readText().contains("return Items.IRON_CHAIN;"), recipe.readText())
        val (imported, importedApi) = fixture("chain-import")
        val importedFile = put(imported, "src/main/java/example/Chains.java", """
            package example;
            import static net.minecraft.world.item.Items.CHAIN;
            public class Chains { public static Object chain() { return CHAIN; } }
        """)
        val migrated = apply(imported, importedApi)
        assertTrue(migrated.errors.isEmpty(), migrated.errors.joinToString())
        val printed = importedFile.readText()
        assertFalse(printed.contains("import static net.minecraft.world.item.Items.CHAIN;"), printed)
        assertTrue(printed.contains("return net.minecraft.world.item.Items.IRON_CHAIN;"), printed)
        // An obsolete source import must not survive: compile and execute the printed source against the target field alone.
        val targetApi = put(temp.resolve("chain-target-api"), "net/minecraft/world/item/Items.java",
            "package net.minecraft.world.item; public class Items { public static final Object IRON_CHAIN = new Object(); }")
        val classes = temp.resolve("chain-target-classes").createDirectories()
        val diagnostics = java.io.ByteArrayOutputStream()
        assertEquals(0, assertNotNull(javax.tools.ToolProvider.getSystemJavaCompiler()).run(null, diagnostics, diagnostics,
            "-proc:none", "-d", classes.toString(), targetApi.toString(), importedFile.toString()), diagnostics.toString())
        java.net.URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            assertSame(loader.loadClass("net.minecraft.world.item.Items").getField("IRON_CHAIN").get(null),
                loader.loadClass("example.Chains").getMethod("chain").invoke(null))
        }
    }
    @Test fun `registered sound holders move into the consumable as their registered value`() {
        val (source, api) = fixture("holder-sounds")
        put(source, "src/main/java/example/Sounds.java", """
            package example;
            import net.minecraft.sounds.SoundEvent;
            import net.neoforged.neoforge.registries.DeferredHolder;
            public class Sounds { public static final DeferredHolder<SoundEvent, SoundEvent> TEA = null; }
        """)
        val tea = put(source, "src/main/java/example/Tea.java", """
            package example;
            import net.minecraft.sounds.SoundEvent;
            public class Tea extends net.minecraft.world.item.Item {
                public Tea(Properties properties) { super(properties); }
                public SoundEvent getEatingSound() { return Sounds.TEA.get(); }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(tea.readText().contains("public SoundEvent getEatingSound() { return Sounds.TEA.get(); }"), tea.readText())
        val sounds = source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyConsumableSounds.java").readText()
        assertTrue(sounds.contains("new Sounds(example.Tea.class, () -> holder(example.Sounds.TEA.get()), null)"), sounds)
    }

    @Test fun `food shapes without a component transport refuse atomically`() {
        val cases = listOf(
            "package example; class Probe { Object m() { return new net.minecraft.world.food.FoodProperties(1, 1.0F, false, 1.6F, java.util.Optional.empty(), java.util.List.of()); } }" to "has no 26.1.2 record",
            "package example; class Probe { static Object make() { return null; } Object m(net.minecraft.world.food.FoodProperties.Builder b) { return b.effect(() -> (net.minecraft.world.effect.MobEffectInstance) make(), 1.0F); } }" to "FoodProperties.Builder#effect",
            "package example; public class Probe extends net.minecraft.world.item.Item { public Probe(Properties p) { super(p); } @Override public net.minecraft.sounds.SoundEvent getEatingSound() { return null; } }" to "Item#getEatingSound",
        )
        for ((index, case) in cases.withIndex()) {
            val (source, api) = fixture("food-refused$index")
            put(source, "src/main/java/example/Probe.java", case.first)
            val before = snapshot(source)
            val result = apply(source, api)
            assertTrue(result.errors.any { case.second in it }, result.errors.joinToString())
            assertEquals(before, snapshot(source))
        }
    }

    @Test fun `stack sensitive crafting remainders read the target item remainder`() {
        val (source, api) = fixture("remainder")
        val bowl = put(source, "src/main/java/example/Bowl.java", """
            package example;
            import net.minecraft.world.item.*;
            public class Bowl extends Item {
                public Bowl(Properties properties) { super(properties); }
                ItemStack rest(ItemStack stack) { return hasCraftingRemainingItem(stack) ? this.getCraftingRemainingItem(stack) : ItemStack.EMPTY; }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = bowl.readText()
        assertTrue(output.contains("return (getCraftingRemainder(stack) != null) ? java.util.Optional.ofNullable(this.getCraftingRemainder(stack))" +
            ".map(net.minecraft.world.item.ItemStackTemplate::create).orElse(net.minecraft.world.item.ItemStack.EMPTY) : ItemStack.EMPTY;"), output)
    }

    @Test fun `ingredient value unions become compound ingredients and other value uses refuse`() {
        val (source, api) = fixture("values")
        put(api, "net/minecraft/world/item/DyeItem.java", """
            package net.minecraft.world.item;
            public class DyeItem extends Item { public DyeItem(Properties properties) { super(properties); } }
        """)
        val recipes = put(source, "src/main/java/example/Recipes.java", """
            package example;
            import java.util.stream.Stream;
            import net.minecraft.world.item.*;
            import net.minecraft.world.item.crafting.Ingredient;
            class Recipes {
                Ingredient fish() { return Ingredient.fromValues(Stream.of(new Ingredient.TagValue(net.minecraft.tags.ItemTags.PLANKS), new Ingredient.ItemValue(new ItemStack(Items.IRON_INGOT)))); }
                Ingredient colored(DyeItem dye) {
                    ItemStack dyeStack = new ItemStack(dye);
                    var colorTag = net.minecraft.tags.ItemTags.PLANKS;
                    Ingredient.Value dyeValue = new Ingredient.ItemValue(dyeStack);
                    Ingredient.Value colorValue = new Ingredient.TagValue(colorTag);
                    Stream<Ingredient.Value> values = Stream.of(dyeValue, colorValue);
                    return Ingredient.fromValues(values);
                }
                Ingredient concat(Ingredient first, Ingredient second) {
                    return Ingredient.fromValues(Stream.of(first, second).filter(part -> !part.isCustom())
                        .flatMap(part -> java.util.Arrays.stream(part.getValues())));
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(recipes.readText().contains("return com.modporter.generated.example.v2612.recipes.LegacyEmptyIngredient.union(" +
            "net.minecraft.world.item.crafting.Ingredient.of(modporterItems.getOrThrow(net.minecraft.tags.ItemTags.PLANKS)), " +
            "net.minecraft.world.item.crafting.Ingredient.of(Items.IRON_INGOT));"), recipes.readText())
        assertTrue(recipes.readText().contains("return com.modporter.generated.example.v2612.recipes.LegacyEmptyIngredient.union(" +
            "net.minecraft.world.item.crafting.Ingredient.of(dyeStack.getItem()), " +
            "net.minecraft.world.item.crafting.Ingredient.of(net.minecraft.core.registries.BuiltInRegistries.ITEM.getOrThrow(colorTag)));"), recipes.readText())
        assertTrue(recipes.readText().contains("return com.modporter.generated.example.v2612.recipes.LegacyEmptyIngredient.unionVanillaValues(Stream.of(first, second));"), recipes.readText())
        assertFalse(recipes.readText().contains("Ingredient.Value"), recipes.readText())
        val (refused, refusedApi) = fixture("values-refused")
        put(refused, "src/main/java/example/Probe.java", "package example; class Probe { boolean m(Object value) { return value instanceof net.minecraft.world.item.crafting.Ingredient.TagValue; } }")
        put(refused, "src/main/java/example/Escapes.java", """
            package example;
            import java.util.stream.Stream;
            import net.minecraft.world.item.crafting.Ingredient;
            class Escapes {
                Ingredient recipe() {
                    Stream<Ingredient.Value> values = Stream.of(new Ingredient.TagValue(net.minecraft.tags.ItemTags.PLANKS));
                    inspect(values);
                    return Ingredient.fromValues(values);
                }
                private void inspect(Object value) {}
            }
        """)
        val before = snapshot(refused)
        val refusal = apply(refused, refusedApi)
        assertTrue(refusal.errors.any { "TagValue has no 26.1.2 ingredient value class" in it }, refusal.errors.joinToString())
        assertTrue(refusal.errors.any { "exclusively owned value creations" in it }, refusal.errors.joinToString())
        assertEquals(before, snapshot(refused))
    }

    @Test fun `custom gson recipe types bind their ingredient keys from the serializer and recipe sources`() {
        val project = temp.resolve("gson").createDirectories()
        put(project, "src/main/java/example/Mod.java", "package example; public class Mod { public static final String MODID = \"example\"; }")
        put(project, "src/main/java/example/Serializers.java", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class Serializers {
                public static final DeferredRegister<Object> SERIALIZERS = DeferredRegister.create(Registries.RECIPE_SERIALIZER, Mod.MODID);
                public static final Object COOKING = SERIALIZERS.register("cooking", () -> new GsonSerializer<Cooking>(Cooking.class));
                public static final Object OTHER = SERIALIZERS.register("other", Object::new);
                public static final Object BAKING = SERIALIZERS.register("baking", () -> new GsonSerializer<Cooking>(Cooking.class).modporterNativeSerializer());
            }
        """)
        put(project, "src/main/java/example/GsonSerializer.java", """
            package example;
            import com.google.gson.*;
            import com.google.gson.reflect.TypeToken;
            import com.mojang.serialization.JsonOps;
            import net.minecraft.core.NonNullList;
            import net.minecraft.world.item.crafting.Ingredient;
            public class GsonSerializer<T> {
                private final Gson gson;
                public GsonSerializer(Class<T> recipeClass) {
                    gson = new GsonBuilder().excludeFieldsWithoutExposeAnnotation()
                        .registerTypeHierarchyAdapter(Ingredient.class, new IngredientAdapter())
                        .registerTypeAdapter(new TypeToken<NonNullList<Ingredient>>(){}.getType(), new ListAdapter()).create();
                }
                private static class IngredientAdapter implements JsonDeserializer<Ingredient> {
                    public Ingredient deserialize(JsonElement json, java.lang.reflect.Type type, JsonDeserializationContext context) {
                        return Ingredient.CODEC.decode(JsonOps.INSTANCE, json).result().map(com.mojang.datafixers.util.Pair::getFirst).orElseThrow();
                    }
                }
                private static class ListAdapter implements JsonDeserializer<NonNullList<Ingredient>> {
                    public NonNullList<Ingredient> deserialize(JsonElement json, java.lang.reflect.Type type, JsonDeserializationContext context) {
                        NonNullList<Ingredient> list = NonNullList.create();
                        for (JsonElement element : json.getAsJsonArray()) list.add(context.deserialize(element, Ingredient.class));
                        return list;
                    }
                }
            }
        """)
        put(project, "src/main/java/example/Base.java", """
            package example;
            import com.google.gson.annotations.Expose;
            import net.minecraft.world.item.crafting.Ingredient;
            public abstract class Base { @Expose public Ingredient tool; public Ingredient hidden; }
        """)
        put(project, "src/main/java/example/Cooking.java", """
            package example;
            import com.google.gson.annotations.*;
            import net.minecraft.core.NonNullList;
            import net.minecraft.world.item.crafting.Ingredient;
            public class Cooking extends Base { @Expose @SerializedName("ingredients") public NonNullList<Ingredient> inputs; @Expose public int time; }
        """)
        val fields = Neo2612RecipeJsonFields(project)
        assertEquals(Neo2612RecipeJsonFields.Contract(listOf("tool"), listOf("ingredients")), fields.contracts["example:cooking"])
        assertTrue("example:other" in fields.unbound)
        // The serializer contract's native adapter call keeps the registration bound (the resources pass reads migrated source).
        assertEquals(fields.contracts["example:cooking"], fields.contracts["example:baking"])
        val recipe = Json.parseToJsonElement("""{"type":"example:cooking","ingredients":[{"tag":"c:raw_beef"},[{"item":"minecraft:cod"},{"item":"minecraft:salmon"}]],"tool":{"item":"minecraft:iron_axe"},"time":5}""").jsonObject
        val migrated = Neo2612RecipeData.migrate(recipe, "cooking.json", fields)!!
        assertEquals(Json.parseToJsonElement(
            """["#c:raw_beef",{"neoforge:ingredient_type":"neoforge:compound","children":["minecraft:cod","minecraft:salmon"]}]"""),
            migrated["ingredients"])
        assertEquals(JsonPrimitive("minecraft:iron_axe"), migrated["tool"])
        // A carried, condition-gated output converts like any other recipe; the condition stays as written.
        val carried = Json.parseToJsonElement("""{"neoforge:conditions":[{"type":"neoforge:mod_loaded","modid":"farmersdelight"}],"type":"example:cooking","tool":{"tag":"c:knives"}}""").jsonObject
        val carriedMigrated = Neo2612RecipeData.migrate(carried, "carried.json", fields)!!
        assertEquals(JsonPrimitive("#c:knives"), carriedMigrated["tool"])
        assertEquals(carried["neoforge:conditions"], carriedMigrated["neoforge:conditions"])
        val other = Json.parseToJsonElement("""{"type":"example:other","input":{"tag":"c:ingots"}}""").jsonObject
        assertFailsWith<IllegalArgumentException> { Neo2612RecipeData.migrate(other, "other.json", fields) }
    }

    @Test fun `food helper calls, wrapper overloads, component patch writes, and effect maps migrate cleanly`() {
        val (source, api) = fixture("food-helpers-and-maps")
        put(api, "net/minecraft/core/component/DataComponents.java",
            "package net.minecraft.core.component; public final class DataComponents { public static final Object FOOD = null; }")
        put(api, "net/minecraft/core/component/DataComponentPatch.java",
            "package net.minecraft.core.component; public final class DataComponentPatch { public static class Builder { public <T> Builder set(Object component, T value) { return this; } } }")
        put(api, "net/neoforged/neoforge/event/ModifyDefaultComponentsEvent.java", """
            package net.neoforged.neoforge.event;
            public class ModifyDefaultComponentsEvent {
                public void modify(net.minecraft.world.level.ItemLike item,
                        java.util.function.Consumer<net.minecraft.core.component.DataComponentPatch.Builder> patch) {}
            }
        """)
        put(api, "net/minecraft/world/food/FoodProperties.java", """
            package net.minecraft.world.food;
            public record FoodProperties(int nutrition, float saturation, boolean canAlwaysEat, float eatSeconds,
                    java.util.Optional<net.minecraft.world.item.ItemStack> usingConvertsTo, java.util.List<PossibleEffect> effects) {
                public static class PossibleEffect {
                    public net.minecraft.world.effect.MobEffectInstance effect() { return null; }
                    public float probability() { return 0F; }
                }
                public static class Builder {
                    public Builder nutrition(int value) { return this; }
                    public Builder saturationModifier(float value) { return this; }
                    public Builder alwaysEdible() { return this; }
                    public Builder fast() { return this; }
                    public Builder effect(java.util.function.Supplier<net.minecraft.world.effect.MobEffectInstance> effect, float probability) { return this; }
                    public Builder usingConvertsTo(net.minecraft.world.level.ItemLike item) { return this; }
                    public FoodProperties build() { return null; }
                }
            }
        """)
        val foodValues = put(source, "src/main/java/example/FoodValues.java", """
            package example;
            import java.util.Map;
            import net.minecraft.world.effect.*;
            import net.minecraft.world.food.FoodProperties;
            import net.minecraft.world.item.*;
            public class FoodValues {
                public static MobEffectInstance nourish(int duration) { return new MobEffectInstance(MobEffects.HASTE, duration, 0); }
                public static final FoodProperties STEW = (new FoodProperties.Builder()).nutrition(6)
                    .effect(() -> nourish(200), 1.0F).usingConvertsTo(Items.IRON_INGOT).build();
                public static final Map<Item, FoodProperties> SOUP_EFFECTS = Map.of(
                    Items.IRON_INGOT, (new FoodProperties.Builder()).nutrition(4)
                        .effect(() -> new MobEffectInstance(MobEffects.HASTE, 100, 0), 1.0F).build()
                );
            }
        """)
        val itemsFile = put(source, "src/main/java/example/ModItems.java", """
            package example;
            import net.minecraft.world.food.FoodProperties;
            import net.minecraft.world.item.Item;
            public class ModItems {
                public static Item.Properties foodItem(FoodProperties food) { return new Item.Properties().food(food); }
                static Item.Properties stew() { return foodItem(FoodValues.STEW); }
            }
        """)
        val eventsFile = put(source, "src/main/java/example/FoodEvents.java", """
            package example;
            import java.util.*;
            import net.minecraft.core.component.DataComponents;
            import net.minecraft.world.effect.MobEffectInstance;
            import net.minecraft.world.food.FoodProperties;
            import net.minecraft.world.item.*;
            import net.neoforged.neoforge.event.ModifyDefaultComponentsEvent;
            public class FoodEvents {
                static void modifyComponents(ModifyDefaultComponentsEvent event) {
                    event.modify(Items.IRON_INGOT, builder -> builder.set(DataComponents.FOOD, FoodValues.STEW));
                }
                static void inspectEffects(Item item, List<MobEffectInstance> out) {
                    FoodProperties food = FoodValues.SOUP_EFFECTS.get(item);
                    if (food != null) {
                        for (FoodProperties.PossibleEffect entry : food.effects()) {
                            out.add(entry.effect());
                        }
                    }
                }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val foodValuesText = foodValues.readText().replace(Regex("\\s+"), " ")
        assertTrue(foodValuesText.contains("STEW_MODPORTER_CONSUMABLE = net.minecraft.world.item.component.Consumables.defaultFood()" +
            ".onConsume(new net.minecraft.world.item.consume_effects.ApplyStatusEffectsConsumeEffect(example.FoodValues.nourish(200), 1.0F)).build()"),
            foodValuesText)
        assertTrue(foodValuesText.contains("Map<Item, com.modporter.generated.example.v2612.items.LegacyFoodProperties> SOUP_EFFECTS"), foodValuesText)
        assertTrue(foodValuesText.contains("new com.modporter.generated.example.v2612.items.LegacyFoodProperties.Builder()"), foodValuesText)
        val itemsText = itemsFile.readText().replace(Regex("\\s+"), " ")
        assertTrue(itemsText.contains("foodItem(FoodProperties food, net.minecraft.world.item.component.Consumable modporterConsumable) { " +
            "return new Item.Properties().food(food, modporterConsumable); }"), itemsText)
        assertTrue(itemsText.contains("return foodItem(FoodValues.STEW, example.FoodValues.STEW_MODPORTER_CONSUMABLE)" +
            ".usingConvertsTo(net.minecraft.world.item.Items.IRON_INGOT);"), itemsText)
        val eventsText = eventsFile.readText().replace(Regex("\\s+"), " ")
        assertTrue(eventsText.contains("builder.set(DataComponents.FOOD, FoodValues.STEW)" +
            ".set(net.minecraft.core.component.DataComponents.CONSUMABLE, example.FoodValues.STEW_MODPORTER_CONSUMABLE)" +
            ".set(net.minecraft.core.component.DataComponents.USE_REMAINDER, new net.minecraft.world.item.component.UseRemainder(" +
            "new net.minecraft.world.item.ItemStackTemplate(net.minecraft.world.item.Items.IRON_INGOT)))"), eventsText)
        assertTrue(eventsText.contains("com.modporter.generated.example.v2612.items.LegacyFoodProperties food = FoodValues.SOUP_EFFECTS.get(item);"),
            eventsText)
        assertTrue(eventsText.contains("for (com.modporter.generated.example.v2612.items.LegacyFoodProperties.PossibleEffect entry : food.effects())"),
            eventsText)
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyFoodProperties.java").isRegularFile())
    }

    @Test fun `deferred-backed supplier block fields satisfy block item description idempotence while lambda suppliers refuse`() {
        val (source, api) = fixture("supplier-block-item")
        put(api, "net/minecraft/world/level/block/state/BlockBehaviour.java", """
            package net.minecraft.world.level.block.state;
            public class BlockBehaviour {
                public static class Properties { public static Properties of() { return new Properties(); } }
            }
        """)
        put(api, "net/minecraft/world/level/block/Block.java", """
            package net.minecraft.world.level.block;
            public class Block extends net.minecraft.world.level.block.state.BlockBehaviour implements net.minecraft.world.level.ItemLike {
                public Block(Properties properties) {}
            }
        """)
        put(api, "net/minecraft/world/level/block/Blocks.java",
            "package net.minecraft.world.level.block; public class Blocks { public static final Block STONE = null; }")
        val itemsFile = put(source, "src/main/java/example/ModBlocksAndItems.java", """
            package example;
            import java.util.function.Supplier;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class ModBlocksAndItems {
                public static final DeferredRegister<Block> BLOCKS = DeferredRegister.create(Registries.BLOCK, "example");
                public static final Supplier<Block> STOVE = BLOCKS.register("stove", () -> new Block(BlockBehaviour.Properties.of()));
                public static final Supplier<Block> ALIAS = STOVE;
                public static BlockItem stoveItem() { return new BlockItem(STOVE.get(), new Item.Properties()); }
                public static BlockItem aliasItem() { return new BlockItem(ALIAS.get(), new Item.Properties()); }
            }
        """)
        val ok = apply(source, api)
        assertTrue(ok.errors.isEmpty(), ok.errors.joinToString())
        val text = itemsFile.readText().replace(Regex("\\s+"), " ")
        assertTrue(text.contains("new BlockItem(STOVE.get(), new Item.Properties().overrideDescription(STOVE.get().getDescriptionId()))"), text)
        assertTrue(text.contains("new BlockItem(ALIAS.get(), new Item.Properties().overrideDescription(ALIAS.get().getDescriptionId()))"), text)

        val (bad, badApi) = fixture("lambda-supplier-refused")
        put(badApi, "net/minecraft/world/level/block/state/BlockBehaviour.java", """
            package net.minecraft.world.level.block.state;
            public class BlockBehaviour {
                public static class Properties { public static Properties of() { return new Properties(); } }
            }
        """)
        put(badApi, "net/minecraft/world/level/block/Block.java", """
            package net.minecraft.world.level.block;
            public class Block extends net.minecraft.world.level.block.state.BlockBehaviour implements net.minecraft.world.level.ItemLike {
                public Block(Properties properties) {}
            }
        """)
        put(badApi, "net/minecraft/world/level/block/Blocks.java",
            "package net.minecraft.world.level.block; public class Blocks { public static final Block STONE = null; }")
        put(bad, "src/main/java/example/BadBlockItem.java", """
            package example;
            import java.util.function.Supplier;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.block.*;
            public class BadBlockItem {
                public static final Supplier<Block> LAZY = () -> Blocks.STONE;
                public static BlockItem bad() { return new BlockItem(LAZY.get(), new Item.Properties()); }
            }
        """)
        val refused = apply(bad, badApi)
        assertTrue(refused.errors.any { "BlockItem description would evaluate its block operand twice" in it }, refused.errors.joinToString())
    }
}
