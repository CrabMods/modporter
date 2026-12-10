package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** 1.21.1 IItemExtension#getFoodProperties(ItemStack, LivingEntity) overrides and the six-value FoodProperties constructor. */
class Neo2612DynamicFoodsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, content: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(content.trimIndent()) }
    private fun snapshot(root: Path) = Files.walk(root).use { stream -> stream.filter { it.isRegularFile() }
        .toList().associate { root.relativize(it).toString() to it.readText() } }
    private val items = "com.modporter.generated.example.v2612.items"
    private val mixin = "com.modporter.generated.example.v2612.mixin"

    private fun fixture(label: String): Pair<Path, Path> {
        val source = temp.resolve(label).createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api-$label")
        put(api, "net/minecraft/world/level/ItemLike.java", "package net.minecraft.world.level; public interface ItemLike {}")
        put(api, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public class Level {}")
        put(api, "net/minecraft/world/entity/LivingEntity.java", "package net.minecraft.world.entity; public class LivingEntity {}")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public final class ItemStack {}")
        put(api, "net/minecraft/world/item/UseAnim.java", "package net.minecraft.world.item; public enum UseAnim { NONE, EAT, DRINK, BLOCK, BOW, SPEAR, CUSTOM }")
        put(api, "net/minecraft/sounds/SoundEvent.java", "package net.minecraft.sounds; public class SoundEvent {}")
        put(api, "net/minecraft/world/effect/MobEffectInstance.java", "package net.minecraft.world.effect; public class MobEffectInstance {}")
        put(api, "net/neoforged/neoforge/common/extensions/IItemExtension.java", """
            package net.neoforged.neoforge.common.extensions;
            import net.minecraft.world.item.ItemStack;
            public interface IItemExtension {
                default net.minecraft.world.food.FoodProperties getFoodProperties(ItemStack stack, net.minecraft.world.entity.LivingEntity entity) { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            import net.minecraft.world.entity.LivingEntity;
            public class Item implements net.minecraft.world.level.ItemLike, net.neoforged.neoforge.common.extensions.IItemExtension {
                public Item(Properties properties) {}
                public net.minecraft.sounds.SoundEvent getEatingSound() { return null; }
                public net.minecraft.sounds.SoundEvent getDrinkingSound() { return null; }
                public UseAnim getUseAnimation(ItemStack stack) { return UseAnim.NONE; }
                public int getUseDuration(ItemStack stack, LivingEntity entity) { return 0; }
                public ItemStack finishUsingItem(ItemStack stack, net.minecraft.world.level.Level level, LivingEntity entity) { return stack; }
                public static class Properties { public Properties food(net.minecraft.world.food.FoodProperties food) { return this; } }
            }
        """)
        put(api, "net/minecraft/world/item/LibraryFood.java", """
            package net.minecraft.world.item;
            public class LibraryFood extends Item {
                public LibraryFood(Properties properties) { super(properties); }
                @Override public net.minecraft.world.food.FoodProperties getFoodProperties(ItemStack stack, net.minecraft.world.entity.LivingEntity entity) { return null; }
            }
        """)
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

    private val foodItem = """
        package example;
        import java.util.List;
        import java.util.Optional;
        import java.util.function.Supplier;
        import net.minecraft.sounds.SoundEvent;
        import net.minecraft.world.effect.MobEffectInstance;
        import net.minecraft.world.entity.LivingEntity;
        import net.minecraft.world.food.FoodProperties;
        import net.minecraft.world.item.Item;
        import net.minecraft.world.item.ItemStack;
        public class FoodItem extends Item {
            private final int amount;
            private final List<Supplier<MobEffectInstance>> effects;
            public FoodItem(Item.Properties prop, int amount, int eatTime, List<Supplier<MobEffectInstance>> effects) {
                super(prop.food(new FoodProperties(amount, 0.5F, false, eatTime, Optional.empty(), List.of())));
                this.amount = amount;
                this.effects = effects;
            }
            public int getAmount() { return amount; }
            @Override public SoundEvent getDrinkingSound() { return super.getDrinkingSound(); }
            @Override public FoodProperties getFoodProperties(ItemStack stack, LivingEntity entity) {
                FoodProperties.Builder food = new FoodProperties.Builder().nutrition(getAmount()).saturationModifier(0.5F);
                if (getAmount() > 4) food.fast();
                this.effects.forEach((k) -> food.effect(k, 1.0F));
                return food.build();
            }
            @Override public int getUseDuration(ItemStack stack, LivingEntity entity) { return 32; }
        }
    """

    @Test fun `food hooks become virtual legacy food items asked by generated mixins`() {
        val (source, api) = fixture("hook")
        val food = put(source, "src/main/java/example/FoodItem.java", foodItem)
        val drink = put(source, "src/main/java/example/DrinkItem.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.UseAnim;
            public class DrinkItem extends FoodItem {
                public DrinkItem(Properties prop) { super(prop, 2, 32, java.util.List.of()); }
                @Override public UseAnim getUseAnimation(ItemStack stack) { return UseAnim.DRINK; }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = food.readText().replace(Regex("\\s+"), " ")
        assertTrue(output.contains("public class FoodItem extends Item implements $items.LegacyFoodItem"), output)
        assertTrue(output.contains("super(prop.food(new FoodProperties(amount, 0.5F, false), " +
            "net.minecraft.world.item.component.Consumables.defaultFood().consumeSeconds(eatTime).build()));"), output)
        assertTrue(output.contains("@Override public $items.LegacyFoodProperties getFoodProperties(ItemStack stack, LivingEntity entity) { " +
            "$items.LegacyFoodProperties.Builder food = new $items.LegacyFoodProperties.Builder().nutrition(getAmount()).saturationModifier(0.5F); " +
            "if (getAmount() > 4) food.fast(); this.effects.forEach((k) -> food.effect(k, 1.0F)); return food.build(); }"), output)
        assertTrue(output.contains("@Override public SoundEvent getDrinkingSound() { return $items.LegacyFoodItem.super.getDrinkingSound(); }"), output)
        val drinkOutput = drink.readText().replace(Regex("\\s+"), " ")
        assertTrue(drinkOutput.contains("@Override public net.minecraft.world.item.ItemUseAnimation getUseAnimation(ItemStack stack) { " +
            "return net.minecraft.world.item.ItemUseAnimation.DRINK; }"), drinkOutput)
        assertFalse(drinkOutput.contains("import net.minecraft.world.item.UseAnim;"), drinkOutput)
        val helpers = source.resolve("src/main/java/com/modporter/generated/example/v2612/items")
        assertTrue(helpers.resolve("LegacyFoodProperties.java").readText().contains("FoodConstants.saturationByModifier(this.nutrition, this.saturationModifier)"))
        assertTrue(helpers.resolve("LegacyFoodItem.java").readText().contains("public interface LegacyFoodItem extends LegacyUseEffectItem {"))
        assertTrue(helpers.resolve("LegacyUseEffectItem.java").readText().contains("return SoundEvents.GENERIC_DRINK.value();"))
        assertTrue("gameEvent(GameEvent.EAT);" in helpers.resolve("LegacyFoods.java").readText())
        assertTrue(helpers.resolve("LegacyFoods.java").readText().contains("public static ItemStack finishUsingItem(LegacyFoodItem item"))
        val mixins = source.resolve("src/main/java/com/modporter/generated/example/v2612/mixin")
        val itemMixin = mixins.resolve("LegacyFoodItemMixin.java").readText()
        assertTrue(itemMixin.startsWith("// SPDX-License-Identifier: Apache-2.0\npackage $mixin;") &&
            itemMixin.contains("if ((Object) this instanceof $items.LegacyFoodItem food) {") &&
            itemMixin.contains("callback.setReturnValue($items.LegacyFoods.use(food, player, hand));"), itemMixin)
        assertTrue(mixins.resolve("LegacyFoodFeedMixin.java").readText().contains("@Mixin(TamableAnimal.class)"))
        assertTrue(mixins.resolve("LegacyUseEffectsMixin.java").readText().contains("@Mixin(LivingEntity.class)"))
        assertFalse(mixins.resolve("LegacyFoodUseTickMixin.java").exists())
    }

    @Test fun `a hook reading the stack's food component and its callers keep the 1_2_1_1 value`() {
        val (source, api) = fixture("component")
        put(api, "net/minecraft/core/component/DataComponentType.java", "package net.minecraft.core.component; public class DataComponentType<T> {}")
        put(api, "net/minecraft/core/component/DataComponents.java", """
            package net.minecraft.core.component;
            public class DataComponents { public static final DataComponentType<net.minecraft.world.food.FoodProperties> FOOD = new DataComponentType<>(); }
        """)
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public final class ItemStack { public <T> T get(net.minecraft.core.component.DataComponentType<T> type) { return null; } }
        """)
        put(api, "net/minecraft/world/entity/LivingEntity.java", """
            package net.minecraft.world.entity;
            public class LivingEntity {
                public final net.minecraft.world.item.ItemStack eat(net.minecraft.world.level.Level level, net.minecraft.world.item.ItemStack stack) { return stack; }
                public boolean canEat(boolean always) { return true; }
            }
        """)
        val gummy = put(source, "src/main/java/example/Gummy.java", """
            package example;
            import net.minecraft.core.component.DataComponents;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.food.FoodProperties;
            import net.minecraft.world.item.*;
            import net.minecraft.world.level.Level;
            public class Gummy extends Item {
                public Gummy(Properties p) { super(p.food(new FoodProperties.Builder().fast().nutrition(20).saturationModifier(0.9F).build())); }
                public boolean edible() { return true; }
                public boolean start(ItemStack stack, LivingEntity user) {
                    FoodProperties food = this.getFoodProperties(stack, user);
                    return food != null && user.canEat(food.canAlwaysEat());
                }
                @Override public ItemStack finishUsingItem(ItemStack stack, Level level, LivingEntity user) {
                    return user.eat(level, stack);
                }
                @Override public FoodProperties getFoodProperties(ItemStack stack, LivingEntity entity) {
                    return this.edible() ? stack.get(DataComponents.FOOD) : null;
                }
            }
        """)
        put(api, "test/Registry.java", "package test; public class Registry {public Object register(String name,java.util.function.Supplier<net.minecraft.world.item.Item> factory){return null;}}")
        put(source, "src/main/java/example/Items.java", """
            package example;
            public class Items {
                public static final Object GUMMY=new test.Registry().register("gummy",()->new Gummy(new net.minecraft.world.item.Item.Properties()));
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = gummy.readText().replace(Regex("\\s+"), " ")
        assertTrue("return this.edible() ? $items.LegacyFoodProperties.component(stack) : null;" in output, output)
        assertTrue("FoodProperties food = $items.LegacyFoodValues.food(this, stack, user);" in output, output)
        assertTrue("return $items.LegacyEntityEats.eat(user, level, stack);" in output, output)
        val helpers = source.resolve("src/main/java/com/modporter/generated/example/v2612/items")
        assertTrue("public static @Nullable LegacyFoodProperties component(ItemStack stack)" in helpers.resolve("LegacyFoodProperties.java").readText())
        assertTrue("public static ItemStack eat(LivingEntity entity, Level level, ItemStack stack)" in helpers.resolve("LegacyEntityEats.java").readText())
    }

    @Test fun `food hook shapes without an exact transport refuse atomically`() {
        val probe = "package example; import net.minecraft.world.entity.LivingEntity; import net.minecraft.world.food.FoodProperties; " +
            "import net.minecraft.world.item.*; public class Probe extends Item { public Probe(Properties p) { super(p); } "
        val cases = listOf(
            probe + "static FoodProperties F; @Override public FoodProperties getFoodProperties(ItemStack s, LivingEntity e) { return F; } }"
                to "is not a 1.21.1 builder food",
            probe + "@Override public FoodProperties getFoodProperties(ItemStack s, LivingEntity e) { return new FoodProperties.Builder().usingConvertsTo(this).build(); } }"
                to "food conversion has no LegacyFoodProperties counterpart",
            probe + "@Override public FoodProperties getFoodProperties(ItemStack s, LivingEntity e) { return new FoodProperties.Builder().build(); } " +
                "Object ask(ItemStack s) { return this.getFoodProperties(s, null); } }" to "no bounded 26.1.2 value transport",
            probe + "@Override public FoodProperties getFoodProperties(ItemStack s, LivingEntity e) { return new FoodProperties.Builder().build(); } " +
                "@Override public UseAnim getUseAnimation(ItemStack s) { return UseAnim.BOW; } }" to "UseAnim.BOW of a dynamic food item",
            "package example; import net.minecraft.world.item.*; public class Probe extends LibraryFood { public Probe(Properties p) { super(p); } " +
                "@Override public net.minecraft.world.food.FoodProperties getFoodProperties(ItemStack s, net.minecraft.world.entity.LivingEntity e) { return null; } }"
                to "whose 26.1.2 port has no visible food registry",
            probe + "Object m(Properties p) { return p.food(new FoodProperties(1, 1.0F, false, 1.6F, java.util.Optional.of(new ItemStack()), java.util.List.of())); } }"
                to "has no 26.1.2 record",
            probe + "@Override public FoodProperties getFoodProperties(ItemStack s, LivingEntity e) { return new FoodProperties.Builder().build(); } " +
                "Object ask(ItemStack s) { FoodProperties f = this.getFoodProperties(s, null); return f.usingConvertsTo(); } }" to "usingConvertsTo has no static food value transport",
        )
        for ((index, case) in cases.withIndex()) {
            val (source, api) = fixture("hook-refused$index")
            put(source, "src/main/java/example/Probe.java", case.first)
            val before = snapshot(source)
            val result = apply(source, api)
            assertTrue(result.errors.any { case.second in it }, "case $index: " + result.errors.joinToString())
            assertEquals(before, snapshot(source))
        }
    }
}
