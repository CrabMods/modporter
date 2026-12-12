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

class Neo2612ItemUseContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, content: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(content.trimIndent()) }
    private fun snapshot(root: Path) = Files.walk(root).use { stream -> stream.filter { it.isRegularFile() }
        .toList().associate { root.relativize(it).toString() to it.readText() } }

    /** 1.21.1 declaration shapes of the use, release and enchanting members. */
    private fun fixture(label: String): Pair<Path, Path> {
        val source = temp.resolve(label).createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api-$label")
        put(api, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public class Level {}")
        put(api, "net/minecraft/world/level/ItemLike.java", "package net.minecraft.world.level; public interface ItemLike {}")
        put(api, "net/minecraft/world/entity/LivingEntity.java", "package net.minecraft.world.entity; public class LivingEntity {}")
        put(api, "net/minecraft/world/item/UseAnim.java", "package net.minecraft.world.item; public enum UseAnim { NONE, EAT, DRINK, BLOCK, BOW, SPEAR, CROSSBOW, SPYGLASS, TOOT_HORN, BRUSH, CUSTOM }")
        put(api, "net/neoforged/neoforge/common/extensions/IItemExtension.java", """
            package net.neoforged.neoforge.common.extensions;
            public interface IItemExtension { default int getEnchantmentValue(net.minecraft.world.item.ItemStack stack) { return 0; } }
        """)
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public final class ItemStack {
                public static final ItemStack EMPTY = new ItemStack();
                public boolean isEnchantable() { return false; }
                public UseAnim getUseAnimation() { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            public class Item implements net.neoforged.neoforge.common.extensions.IItemExtension, net.minecraft.world.level.ItemLike {
                public Item(Properties properties) {}
                public UseAnim getUseAnimation(ItemStack stack) { return UseAnim.NONE; }
                public void releaseUsing(ItemStack stack, net.minecraft.world.level.Level level, net.minecraft.world.entity.LivingEntity entity, int timeLeft) {}
                public boolean isEnchantable(ItemStack stack) { return false; }
                @Deprecated public int getEnchantmentValue() { return 0; }
                public static class Properties { public Properties stacksTo(int size) { return this; } public Properties durability(int uses) { return this; } }
            }
        """)
        put(api, "net/minecraft/world/item/ShieldItem.java", "package net.minecraft.world.item; public class ShieldItem extends Item { public ShieldItem(Properties p) { super(p); } }")
        put(api, "net/minecraft/world/item/ProjectileWeaponItem.java", """
            package net.minecraft.world.item;
            public abstract class ProjectileWeaponItem extends Item { public ProjectileWeaponItem(Properties p) { super(p); } @Override public int getEnchantmentValue() { return 1; } }
        """)
        put(api, "net/minecraft/world/item/BowItem.java", "package net.minecraft.world.item; public class BowItem extends ProjectileWeaponItem { public BowItem(Properties p) { super(p); } }")
        put(api, "net/minecraft/world/item/enchantment/Enchantment.java", "package net.minecraft.world.item.enchantment; public class Enchantment {}")
        put(api, "net/minecraft/world/item/enchantment/EnchantmentInstance.java", """
            package net.minecraft.world.item.enchantment;
            public class EnchantmentInstance { public EnchantmentInstance(Enchantment enchantment, int level) {} }
        """)
        put(api, "net/minecraft/world/item/EnchantedBookItem.java", """
            package net.minecraft.world.item;
            public class EnchantedBookItem extends Item {
                public EnchantedBookItem(Properties p) { super(p); }
                public static ItemStack createForEnchantment(net.minecraft.world.item.enchantment.EnchantmentInstance instance) { return null; }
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

    private val helpers = "src/main/java/com/modporter/generated/example/v2612/items"

    @Test fun `enchantability follows a final vanilla tier alias but not a mutable tier`() {
        for (constant in listOf(true, false)) {
            val (source, api) = fixture("tierAlias$constant")
            put(api, "net/minecraft/world/item/Tiers.java", """
                package net.minecraft.world.item;
                public enum Tiers { IRON; public int getEnchantmentValue() { return 14; } }
            """)
            val item = put(source, "src/main/java/example/Utensil.java", """
                package example;
                import net.minecraft.world.item.Item;
                import net.minecraft.world.item.Tiers;
                public class Utensil extends Item {
                    public static ${if (constant) "final " else ""}Tiers MATERIAL = Tiers.IRON;
                    public Utensil(Item.Properties settings) { super(settings); }
                    @Override public int getEnchantmentValue() { return MATERIAL.getEnchantmentValue(); }
                }
            """)
            val original = item.readText()
            val result = apply(source, api)
            if (constant) {
                assertTrue(result.errors.isEmpty(), result.errors.toString())
                assertContains(item.readText(), "MATERIAL.enchantmentValue()")
                assertContains(source.resolve("$helpers/LegacyEnchantability.java").readText(), "example.Utensil.class")
            } else {
                assertTrue(result.errors.any { "does not answer a constant" in it }, result.errors.toString())
                assertEquals(original, item.readText())
            }
        }
    }

    @Test fun `use animations release and enchanting answers map to their 26_1_2 contracts`() {
        val (source, api) = fixture("mapped")
        val mirror = put(source, "src/main/java/example/Mirror.java", """
            package example;
            import net.minecraft.world.item.*;
            import net.minecraft.world.item.enchantment.EnchantmentInstance;
            public class Mirror extends Item {
                private final int power;
                public Mirror(Item.Properties properties, int power) { super(properties); this.power = power; }
                @Override public UseAnim getUseAnimation(ItemStack stack) { return UseAnim.BOW; }
                @Override public void releaseUsing(ItemStack stack, net.minecraft.world.level.Level level, net.minecraft.world.entity.LivingEntity entity, int timeLeft) {
                    if (timeLeft > 3) { return; }
                    power();
                }
                int power() { return power; }
                @Override public boolean isEnchantable(ItemStack stack) { return true; }
                @Override public int getEnchantmentValue() { return 22; }
                static ItemStack book(net.minecraft.world.item.enchantment.Enchantment enchantment) {
                    return EnchantedBookItem.createForEnchantment(new EnchantmentInstance(enchantment, 1));
                }
            }
            class Spear extends Item {
                Spear(Item.Properties properties) { super(properties); }
                @Override public UseAnim getUseAnimation(ItemStack stack) { return stack.isEnchantable() ? UseAnim.SPEAR : UseAnim.NONE; }
                @Override public void releaseUsing(ItemStack stack, net.minecraft.world.level.Level level, net.minecraft.world.entity.LivingEntity entity, int timeLeft) {
                    throw new IllegalStateException();
                }
            }
            class Guard extends ShieldItem {
                Guard(Item.Properties properties) { super(properties); }
                @Override public UseAnim getUseAnimation(ItemStack stack) { return UseAnim.BLOCK; }
            }
            class Sling extends BowItem {
                Sling(Item.Properties properties) { super(properties); }
            }
            class Charm extends Item {
                private final int level;
                Charm(Item.Properties properties, int level) { super(properties); this.level = level; }
                @Override public int getEnchantmentValue(ItemStack stack) { return this.level; }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = mirror.readText()
        assertTrue("public net.minecraft.world.item.ItemUseAnimation getUseAnimation(ItemStack stack) { return net.minecraft.world.item.ItemUseAnimation.BOW; }" in output, output)
        assertTrue("stack.isEnchantable() ? net.minecraft.world.item.ItemUseAnimation.TRIDENT : net.minecraft.world.item.ItemUseAnimation.NONE" in output, output)
        assertTrue("return net.minecraft.world.item.ItemUseAnimation.BLOCK;" in output, output)
        assertFalse("UseAnim." in output, output)
        assertTrue("public boolean releaseUsing(" in output && "if (timeLeft > 3) { return false; }\n        power();\n        return false;\n    }" in output, output)
        assertTrue("throw new IllegalStateException();\n    }" in output && "IllegalStateException();\n        return false;" !in output, output)
        assertTrue("net.minecraft.world.item.enchantment.EnchantmentHelper.createBook(new EnchantmentInstance(enchantment, 1))" in output, output)
        assertFalse("EnchantedBookItem" in output, output)
        assertTrue("    public boolean isEnchantable(ItemStack stack) { return true; }" in output, output)
        assertTrue("    public int getEnchantmentValue() { return 22; }" in output, output)
        assertTrue("    public int getEnchantmentValue(ItemStack stack) { return this.level; }" in output, output)
        val enchantability = source.resolve("$helpers/LegacyEnchantability.java").readText()
        assertTrue("new Entry(example.Mirror.class, item -> ((example.Mirror) item).isEnchantable(net.minecraft.world.item.ItemStack.EMPTY), null, item -> ((example.Mirror) item).getEnchantmentValue(), false)" in enchantability, enchantability)
        assertTrue("new Entry(example.Sling.class, null, null, item -> 1, false)" in enchantability, enchantability)
        assertTrue("new Entry(example.Charm.class, null, item -> ((example.Charm) item).getEnchantmentValue(net.minecraft.world.item.ItemStack.EMPTY), null, false)" in enchantability, enchantability)
        assertFalse("example.Spear" in enchantability, enchantability)
        // Every class with a mapped use animation runs the 1.21.1 use effects: the topmost one carries the marker.
        assertTrue("public class Mirror extends Item implements com.modporter.generated.example.v2612.items.LegacyUseEffectItem {" in output, output)
        assertTrue("class Guard extends ShieldItem implements com.modporter.generated.example.v2612.items.LegacyUseEffectItem {" in output, output)
        assertTrue(source.resolve("$helpers/LegacyUseEffects.java").readText().contains("public static void trigger(LivingEntity user, ItemStack stack, int count)"))
        val mixins = source.resolve("src/main/java/com/modporter/generated/example/v2612/mixin")
        assertTrue(mixins.resolve("LegacyUseEffectsMixin.java").readText().contains("com.modporter.generated.example.v2612.items.LegacyUseEffects.trigger(self, useItem, 16);"))
        assertTrue(mixins.resolve("LegacyUseEffectsStackMixin.java").exists() && mixins.resolve("LegacyUseEffectsConsumeMixin.java").exists())
        // A ShieldItem BLOCK keeps the 26.1.2 drawing, which equals 1.21.1 for shields.
        assertFalse(mixins.resolve("LegacyBlockUseTransformMixin.java").exists())
        // No project food producer: no item of the project carries a CONSUMABLE, so no runtime guard is generated.
        assertFalse(source.resolve("$helpers/LegacyUseAnimations.java").exists())
    }

    @Test fun `drink eat and block uses run the 1_2_1_1 effects and drawing`() {
        val (source, api) = fixture("effects")
        put(api, "net/minecraft/world/food/FoodProperties.java", "package net.minecraft.world.food; public class FoodProperties {}")
        put(api, "net/minecraft/sounds/SoundEvent.java", "package net.minecraft.sounds; public class SoundEvent {}")
        put(api, "net/minecraft/sounds/SoundEvents.java", "package net.minecraft.sounds; public class SoundEvents { public static final SoundEvent GENERIC_DRINK = new SoundEvent(); }")
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            public class Item implements net.neoforged.neoforge.common.extensions.IItemExtension, net.minecraft.world.level.ItemLike {
                public Item(Properties properties) {}
                public UseAnim getUseAnimation(ItemStack stack) { return UseAnim.NONE; }
                public net.minecraft.sounds.SoundEvent getEatingSound() { return null; }
                public net.minecraft.sounds.SoundEvent getDrinkingSound() { return null; }
                public static class Properties { public Properties food(net.minecraft.world.food.FoodProperties food) { return this; } }
            }
        """)
        val items = put(source, "src/main/java/example/Items.java", """
            package example;
            import net.minecraft.sounds.*;
            import net.minecraft.world.item.*;
            public class Items {
                static Item make(net.minecraft.world.food.FoodProperties food) { return new Snack(new Item.Properties().food(food)); }
                static SoundEvent pick() { return SoundEvents.GENERIC_DRINK; }
            }
            class Snack extends Item {
                Snack(Item.Properties properties) { super(properties); }
                @Override public UseAnim getUseAnimation(ItemStack stack) { return stack == null ? UseAnim.EAT : UseAnim.NONE; }
            }
            class Tea extends Item {
                Tea(Item.Properties properties) { super(properties); }
                @Override public UseAnim getUseAnimation(ItemStack stack) { return UseAnim.DRINK; }
                @Override public SoundEvent getDrinkingSound() { return SoundEvents.GENERIC_DRINK; }
            }
            class Sander extends Item {
                Sander(Item.Properties properties) { super(properties); }
                @Override public UseAnim getUseAnimation(ItemStack stack) { return UseAnim.EAT; }
                @Override public SoundEvent getEatingSound() { return Items.pick(); }
            }
            class Fan extends Item {
                Fan(Item.Properties properties) { super(properties); }
                @Override public UseAnim getUseAnimation(ItemStack stack) { return UseAnim.BLOCK; }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = items.readText()
        assertTrue("stack == null ? net.minecraft.world.item.ItemUseAnimation.EAT : net.minecraft.world.item.ItemUseAnimation.NONE" in output, output)
        assertTrue("public SoundEvent getDrinkingSound() { return com.modporter.generated.example.v2612.items.LegacyUseEffectItem.sound(SoundEvents.GENERIC_DRINK); }" in output, output)
        assertTrue("    public SoundEvent getEatingSound() { return Items.pick(); }" in output, output)
        for (name in listOf("Snack", "Tea", "Sander", "Fan")) {
            assertTrue("class $name extends Item implements com.modporter.generated.example.v2612.items.LegacyUseEffectItem {" in output, output)
        }
        // The non-constant eating sound stays virtual for the use effects; its items are exact only without a CONSUMABLE.
        val guards = source.resolve("$helpers/LegacyUseAnimations.java").readText()
        assertTrue("        example.Sander.class\n    );" in guards, guards)
        val block = source.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyBlockUseTransformMixin.java").readText()
        assertTrue("return original.call(item) || item instanceof com.modporter.generated.example.v2612.items.LegacyUseEffectItem;" in block, block)
    }

    /** Create CustomItemUseEffectsMixin: handlers of the removed 1.21.1 use-effects methods guarded by a project item interface. */
    private fun hookFixture(label: String, should: String, triggerAt: String = "@At(value = \"INVOKE\", target = \"Lnet/minecraft/world/item/ItemStack;getUseAnimation()Lnet/minecraft/world/item/UseAnim;\", ordinal = 0)"): Pair<Path, Path> {
        val (source, api) = fixture(label)
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            public final class ItemStack {
                public static final ItemStack EMPTY = new ItemStack();
                public boolean isEnchantable() { return false; }
                public UseAnim getUseAnimation() { return null; }
                public Item getItem() { return null; }
            }
        """)
        put(api, "net/minecraft/world/entity/LivingEntity.java", "package net.minecraft.world.entity; public class LivingEntity { public net.minecraft.world.item.ItemStack getUseItem() { return null; } }")
        put(api, "org/spongepowered/asm/mixin/Mixin.java", "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; }")
        put(api, "org/spongepowered/asm/mixin/Shadow.java", "package org.spongepowered.asm.mixin; public @interface Shadow {}")
        put(api, "org/spongepowered/asm/mixin/injection/At.java", "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); String target() default \"\"; int ordinal() default -1; }")
        put(api, "org/spongepowered/asm/mixin/injection/Inject.java", "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method(); At[] at(); boolean cancellable() default false; }")
        put(api, "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java", """
            package org.spongepowered.asm.mixin.injection.callback;
            public class CallbackInfo { public CallbackInfo(String name, boolean cancellable) {} public void cancel() {} public boolean isCancelled() { return false; } }
        """)
        put(api, "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable.java", """
            package org.spongepowered.asm.mixin.injection.callback;
            public class CallbackInfoReturnable<R> extends CallbackInfo { public CallbackInfoReturnable(String name, boolean cancellable) { super(name, cancellable); }
                public void setReturnValue(R value) {} public R getReturnValue() { return null; } }
        """)
        put(source, "src/main/java/example/CustomEffects.java", """
            package example;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            public interface CustomEffects {
                default boolean shouldTrigger(ItemStack stack, LivingEntity entity) { return false; }
                boolean trigger(ItemStack stack, LivingEntity entity, int count);
            }
        """)
        put(source, "src/main/java/example/Sander.java", """
            package example;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.*;
            public class Sander extends Item implements CustomEffects {
                public Sander(Item.Properties properties) { super(properties); }
                @Override public boolean trigger(ItemStack stack, LivingEntity entity, int count) { return true; }
                @Override public UseAnim getUseAnimation(ItemStack stack) { return UseAnim.EAT; }
            }
        """)
        put(source, "src/main/resources/example.mixins.json", """{ "required": true, "package": "example.mixin", "mixins": ["EffectsMixin"] }""")
        put(source, "src/main/java/example/mixin/EffectsMixin.java", """
            package example.mixin;
            import example.CustomEffects;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
            @Mixin(LivingEntity.class)
            public abstract class EffectsMixin {
                @Shadow public abstract ItemStack getUseItem();
                @Inject(method = "shouldTriggerItemUseEffects()Z", at = @At("HEAD"), cancellable = true)
                private void example${'$'}should(CallbackInfoReturnable<Boolean> cir) {
                    $should
                }
                @Inject(method = "triggerItemUseEffects(Lnet/minecraft/world/item/ItemStack;I)V", at = $triggerAt, cancellable = true)
                private void example${'$'}trigger(ItemStack stack, int count, CallbackInfo ci) {
                    Item item = stack.getItem();
                    if (item instanceof CustomEffects handler) {
                        if (handler.trigger(stack, (LivingEntity) (Object) this, count)) ci.cancel();
                    }
                }
            }
        """)
        return source to api
    }

    private val guardedShould = """
        ItemStack using = getUseItem();
        Item item = using.getItem();
        if (item instanceof CustomEffects handler) {
            if (handler.shouldTrigger(using, (LivingEntity) (Object) this)) cir.setReturnValue(true);
        }
    """.trimIndent()

    @Test fun `mixin handlers of the removed use-effects methods run from the replica at their 1_21_1 points`() {
        val (source, api) = hookFixture("hooks", guardedShould)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val hooks = "com.modporter.generated.example.v2612.items.LegacyUseEffectHooks"
        val mixin = source.resolve("src/main/java/example/mixin/EffectsMixin.java").readText()
        assertFalse("@Inject" in mixin, mixin)
        val generatedMixin = source.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyUseEffectsMixin.java").readText()
        assertTrue("public abstract class LegacyUseEffectsMixin implements $hooks {" in generatedMixin, generatedMixin)
        assertTrue("public void example\$should(CallbackInfoReturnable<Boolean> cir) {" in mixin && "public void example\$trigger(ItemStack stack, int count, CallbackInfo ci) {" in mixin, mixin)
        val custom = source.resolve("src/main/java/example/CustomEffects.java").readText()
        assertTrue("public interface CustomEffects extends com.modporter.generated.example.v2612.items.LegacyUseEffectItem {" in custom, custom)
        val effects = source.resolve("$helpers/LegacyUseEffects.java").readText()
        val cir = "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable"
        assertTrue("""
            |    public static boolean shouldTrigger(LivingEntity user) {
            |        $cir<Boolean> modporterHook0 = new $cir<>("shouldTriggerItemUseEffects", true);
            |        (($hooks) user).example${'$'}should(modporterHook0);
            |        if (modporterHook0.isCancelled()) {
            |            return modporterHook0.getReturnValue();
            |        }
            |        ItemStack useItem = user.getUseItem();
        """.trimMargin() in effects, effects)
        assertTrue("""
            |        if (!stack.isEmpty() && user.isUsingItem()) {
            |            org.spongepowered.asm.mixin.injection.callback.CallbackInfo modporterHook2 = new org.spongepowered.asm.mixin.injection.callback.CallbackInfo("triggerItemUseEffects", true);
            |            (($hooks) user).example${'$'}trigger(stack, count, modporterHook2);
            |            if (modporterHook2.isCancelled()) {
            |                return;
            |            }
            |            if (stack.getUseAnimation() == ItemUseAnimation.DRINK) {
        """.trimMargin() in effects, effects)
        assertFalse("@TRIGGER_EAT@" in effects || "@TRIGGER_HEAD@" in effects, effects)
        val generated = source.resolve("$helpers/LegacyUseEffectHooks.java").readText()
        assertTrue("    void example\$should($cir<java.lang.Boolean> callback);" in generated, generated)
        assertTrue("    void example\$trigger(net.minecraft.world.item.ItemStack stack, int count, org.spongepowered.asm.mixin.injection.callback.CallbackInfo callback);" in generated, generated)
    }

    @Test fun `unguarded or unmapped use-effects mixin handlers refuse atomically`() {
        val cases = listOf(
            hookFixture("unguarded", "cir.setReturnValue(true);") to "not guarded by the used item's type",
            hookFixture("tail", guardedShould, "@At(\"TAIL\")") to "has no line in the 26.1.2 replica")
        for ((fixture, expected) in cases) {
            val (source, api) = fixture
            val before = snapshot(source)
            val result = apply(source, api)
            assertTrue(result.errors.any { expected in it }, result.errors.joinToString())
            assertEquals(before, snapshot(source))
        }
    }

    @Test fun `an invoker of the private 1_21_1 spawnItemParticles binds its generated replica`() {
        fun invokerFixture(label: String, member: String): Pair<Path, Path> {
            val (source, api) = fixture(label)
            put(api, "org/spongepowered/asm/mixin/Mixin.java", "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; }")
            put(api, "org/spongepowered/asm/mixin/Shadow.java", "package org.spongepowered.asm.mixin; public @interface Shadow {}")
            put(api, "org/spongepowered/asm/mixin/gen/Invoker.java", "package org.spongepowered.asm.mixin.gen; public @interface Invoker { String value() default \"\"; }")
            put(source, "src/main/java/example/mixin/LivingEntityAccessor.java", """
                package example.mixin;
                import net.minecraft.world.entity.LivingEntity;
                import net.minecraft.world.item.ItemStack;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.Shadow;
                import org.spongepowered.asm.mixin.gen.Invoker;
                @Mixin(LivingEntity.class)
                public interface LivingEntityAccessor {
                    $member
                }
            """)
            put(source, "src/main/java/example/Polisher.java", """
                package example;
                import net.minecraft.world.entity.LivingEntity;
                import net.minecraft.world.item.ItemStack;
                public class Polisher { static void polish(LivingEntity entity, ItemStack stack) { ((example.mixin.LivingEntityAccessor) entity).example${'$'}callSpawnItemParticles(stack, 1); } }
            """)
            return source to api
        }
        val (source, api) = invokerFixture("particle-invoker", "@Invoker(\"spawnItemParticles\") void example${'$'}callSpawnItemParticles(ItemStack stack, int count);")
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val accessor = source.resolve("src/main/java/example/mixin/LivingEntityAccessor.java").readText()
        assertTrue("@Invoker(\"modporter\$spawnItemParticles1211\") void example\$callSpawnItemParticles(ItemStack stack, int count);" in accessor, accessor)
        val replica = source.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyItemParticlesMixin.java").readText()
        assertTrue("private void modporter\$spawnItemParticles1211(ItemStack stack, int count) {" in replica, replica)
        assertTrue("Math.random() * 0.1 + 0.1" in replica && "throw new IllegalArgumentException(\"Empty stacks are not allowed\");" in replica, replica)
        assertTrue(result.notes.any { "Mixin invoker retargeted" in it.toString() || "invokes the generated 1.21.1 replica" in it.toString() }, result.notes.joinToString())
        // A shadow of the private 1.21.1 method would bind the 26.1.2 public body.
        val (shadowSource, shadowApi) = invokerFixture("particle-shadow", "@Shadow void spawnItemParticles(ItemStack stack, int count);")
        val before = snapshot(shadowSource)
        val refused = apply(shadowSource, shadowApi)
        assertTrue(refused.errors.any { "@Shadow LivingEntityAccessor#spawnItemParticles binds the 26.1.2 public" in it }, refused.errors.joinToString())
        assertEquals(before, snapshot(shadowSource))
    }

    @Test fun `an entity override of the removed eating sound stays a plain method and a vanilla call reads the 1211 dispatch replica`() {
        val (source, api) = fixture("entity-sound")
        put(api, "net/minecraft/sounds/SoundEvent.java", "package net.minecraft.sounds; public class SoundEvent {}")
        put(source, "src/main/java/example/Kobold.java", """
            package example;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            public class Kobold extends LivingEntity {
                static final SoundEvent MUNCH = new SoundEvent();
                @Override
                public SoundEvent getEatingSound(ItemStack stack) { return MUNCH; }
                SoundEvent munch(ItemStack stack) { return this.getEatingSound(stack); }
            }
        """)
        val result = apply(source, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val kobold = source.resolve("src/main/java/example/Kobold.java").readText()
        assertFalse("@Override" in kobold, kobold)
        assertTrue("public SoundEvent getEatingSound(ItemStack stack) { return MUNCH; }" in kobold && "return this.getEatingSound(stack);" in kobold, kobold)
        assertTrue(result.notes.any { "example.Kobold#getEatingSound(ItemStack)" in it.toString() }, result.notes.joinToString())
        val (callSource, callApi) = fixture("entity-sound-call")
        put(callSource, "src/main/java/example/Sander.java", """
            package example;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            public class Sander { Object sound(LivingEntity entity, ItemStack stack) { return entity.getEatingSound(stack); } }
        """)
        put(callApi, "net/minecraft/sounds/SoundEvent.java", "package net.minecraft.sounds; public class SoundEvent {}")
        put(callSource, "src/main/java/example/Kobold.java", """
            package example;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            public class Kobold extends LivingEntity { @Override public SoundEvent getEatingSound(ItemStack stack) { return null; } }
        """)
        put(callSource, "src/main/java/example/Paper.java", """
            package example;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.world.item.Item;
            public class Paper extends Item {
                static final SoundEvent CRINKLE = new SoundEvent();
                public Paper(Item.Properties p) { super(p); }
                @Override public SoundEvent getEatingSound() { return CRINKLE; }
            }
        """)
        val replaced = apply(callSource, callApi)
        assertTrue(replaced.errors.isEmpty(), replaced.errors.joinToString())
        val sander = callSource.resolve("src/main/java/example/Sander.java").readText()
        assertTrue("return com.modporter.generated.example.v2612.items.LegacyEatingSounds.getEatingSound(entity, stack);" in sander, sander)
        val replica = callSource.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyEatingSounds.java").readText()
        assertTrue("if (entity instanceof example.Kobold source) {\n            return source.getEatingSound(stack);" in replica, replica)
        assertTrue("if (item instanceof example.Paper source) {\n            return source.getEatingSound();" in replica, replica)
        assertTrue(replica.indexOf("example.Kobold source") < replica.indexOf("entity instanceof Armadillo"), replica)
        assertTrue("namespace.equals(\"example\")" in replica && "item == Items.HONEY_BOTTLE ? SoundEvents.HONEY_DRINK.value()" in replica, replica)
        // Another mod's entity answers its 26.1.2 consume-sound override, after this mod's overrides and before vanilla's.
        val foreign = "if (entity instanceof Consumable.OverrideConsumeSound override && !own(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getNamespace())) {\n            return override.getConsumeSound(stack);"
        assertTrue(foreign in replica && replica.indexOf("example.Kobold source") < replica.indexOf(foreign) && replica.indexOf(foreign) < replica.indexOf("entity instanceof Armadillo"), replica)
        assertTrue(replaced.notes.any { "Consumable.OverrideConsumeSound" in it.toString() }, replaced.notes.joinToString())
        assertTrue(replaced.notes.any { "an item of another mod answers its 26.1.2 Consumable sound" in it.toString() }, replaced.notes.joinToString())
        // getDrinkingSound and super calls keep the refusal.
        for ((label, body) in listOf("drink" to "return entity.getDrinkingSound(stack);", "super" to "return super.getEatingSound(stack);")) {
            val (refusedSource, refusedApi) = fixture("entity-sound-$label")
            val owner = if (label == "super") "extends LivingEntity " else ""
            put(refusedSource, "src/main/java/example/Sander.java", """
                package example;
                import net.minecraft.world.entity.LivingEntity;
                import net.minecraft.world.item.ItemStack;
                public class Sander $owner{ Object sound(LivingEntity entity, ItemStack stack) { $body } }
            """)
            val before = snapshot(refusedSource)
            val refused = apply(refusedSource, refusedApi)
            assertTrue(refused.errors.any { "has no 26.1.2 declaration" in it }, "$label: " + refused.errors.joinToString())
            assertEquals(before, snapshot(refusedSource))
        }
    }

    @Test fun `unproven animations and enchanting answers refuse atomically`() {
        val cases = listOf(
            "class A extends Item { A(Item.Properties p) { super(p); } @Override public UseAnim getUseAnimation(ItemStack s) { return UseAnim.CUSTOM; } }" to "UseAnim.CUSTOM",
            "class A extends Item { A(Item.Properties p) { super(p); } @Override public UseAnim getUseAnimation(ItemStack s) { return UseAnim.SPYGLASS; } }" to "UseAnim.SPYGLASS",
            "class A extends Item { A(Item.Properties p) { super(p); } @Override public UseAnim getUseAnimation(ItemStack s) { return super.getUseAnimation(s); } }" to "not a constant choice",
            "class A extends Item { A(Item.Properties p) { super(p); } UseAnim kind = UseAnim.BOW; }" to "outside a getUseAnimation override",
            "class A extends Item { A(Item.Properties p) { super(p); } @Override public boolean isEnchantable(ItemStack s) { return s != null; } }" to "not a constant answer",
            "class A extends Item { int v = 3; A(Item.Properties p) { super(p); } @Override public int getEnchantmentValue() { return v; } }" to "does not answer a constant",
            "class A extends Item { A(Item.Properties p) { super(p); } boolean book(Object o) { return o instanceof EnchantedBookItem; } }" to "EnchantedBookItem has no 26.1.2 class",
        )
        for ((index, case) in cases.withIndex()) {
            val (source, api) = fixture("refuse$index")
            put(source, "src/main/java/example/A.java", "package example;\nimport net.minecraft.world.item.*;\n${case.first}")
            val before = snapshot(source)
            val result = apply(source, api)
            assertTrue(result.errors.any { case.second in it }, "case $index: ${result.errors.joinToString()}")
            assertEquals(before, snapshot(source), "case $index changed the source")
        }
    }
}
