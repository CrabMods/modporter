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
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612CrossModBatchBTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, relative: String, content: String): Path =
        root.resolve(relative).also { it.parent.createDirectories(); it.writeText(content.trimIndent()) }

    private fun baseApi(api: Path) {
        mapOf(
            "net/minecraft/resources/ResourceLocation.java" to """
                package net.minecraft.resources;
                public final class ResourceLocation {
                    public static ResourceLocation fromNamespaceAndPath(String ns, String path) { return new ResourceLocation(); }
                    public static ResourceLocation parse(String s) { return new ResourceLocation(); }
                    @Override public String toString() { return ""; }
                }
            """,
            "net/minecraft/core/registries/Registries.java" to """
                package net.minecraft.core.registries;
                public class Registries {
                    public static final Object ENTITY_TYPE = new Object();
                }
            """,
            "net/minecraft/nbt/Tag.java" to "package net.minecraft.nbt; public interface Tag { String getAsString(); }",
            "net/minecraft/nbt/StringTag.java" to "package net.minecraft.nbt; public class StringTag implements Tag { public String getAsString() { return \"\"; } }",
            "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public interface Component {}",
            "net/minecraft/world/entity/player/Player.java" to """
                package net.minecraft.world.entity.player;
                import net.minecraft.network.chat.Component;
                public abstract class Player {
                    public void displayClientMessage(Component msg, boolean overlay) {}
                    public net.minecraft.world.level.Level level() { return null; }
                }
            """,
            "net/minecraft/world/entity/LivingEntity.java" to """
                package net.minecraft.world.entity;
                import net.minecraft.world.item.ItemStack;
                public abstract class LivingEntity {
                    public Iterable<ItemStack> getArmorSlots() { return java.util.List.of(); }
                }
            """,
            "net/minecraft/world/entity/EntityType.java" to """
                package net.minecraft.world.entity;
                public class EntityType<T> {
                    public static class Builder<T> {
                        public static <T> Builder<T> of(Object f, Object c) { return new Builder<>(); }
                        public EntityType<T> build(String name) { return new EntityType<>(); }
                    }
                }
            """,
            "net/minecraft/world/level/LevelReader.java" to "package net.minecraft.world.level; public interface LevelReader { boolean isClientSide(); }",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public abstract class Level implements LevelReader { public boolean isClientSide; public long getDayTime() { return 0; } }",
            "net/minecraft/world/InteractionResult.java" to """
                package net.minecraft.world;
                public enum InteractionResult {
                    SUCCESS, CONSUME, PASS, FAIL;
                    public static InteractionResult sidedSuccess(boolean isClientSide) { return isClientSide ? SUCCESS : CONSUME; }
                }
            """,
            "net/minecraft/world/ItemInteractionResult.java" to """
                package net.minecraft.world;
                public enum ItemInteractionResult {
                    SUCCESS, CONSUME, PASS_TO_DEFAULT_BLOCK_INTERACTION;
                    public static ItemInteractionResult sidedSuccess(boolean isClientSide) { return isClientSide ? SUCCESS : CONSUME; }
                }
            """,
            "net/minecraft/util/Unit.java" to "package net.minecraft.util; public enum Unit { INSTANCE; }",
            "net/minecraft/core/component/DataComponentType.java" to "package net.minecraft.core.component; public class DataComponentType<T> {}",
            "net/minecraft/core/component/DataComponents.java" to """
                package net.minecraft.core.component;
                import net.minecraft.util.Unit;
                public class DataComponents {
                    public static final DataComponentType<Unit> FIRE_RESISTANT = new DataComponentType<>();
                }
            """,
            "net/minecraft/tags/TagKey.java" to "package net.minecraft.tags; public class TagKey<T> { public net.minecraft.resources.ResourceLocation location() { return null; } }",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
            "net/minecraft/world/item/TieredItem.java" to "package net.minecraft.world.item; public class TieredItem extends Item {}",
            "net/minecraft/world/item/SwordItem.java" to "package net.minecraft.world.item; public class SwordItem extends TieredItem {}",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public boolean isEmpty() { return false; } }",
            "net/minecraft/world/item/crafting/Ingredient.java" to """
                package net.minecraft.world.item.crafting;
                import java.util.*;
                import java.util.stream.Stream;
                import net.minecraft.tags.TagKey;
                import net.minecraft.world.item.*;
                public class Ingredient {
                    public interface Value { Collection<ItemStack> getItems(); }
                    public record ItemValue(ItemStack item) implements Value { public Collection<ItemStack> getItems() { return List.of(item); } }
                    public record TagValue(TagKey<Item> tag) implements Value { public Collection<ItemStack> getItems() { return List.of(); } }
                    public static Ingredient fromValues(Stream<? extends Value> s) { return new Ingredient(); }
                }
            """,
            "net/minecraft/world/effect/MobEffectInstance.java" to "package net.minecraft.world.effect; public class MobEffectInstance {}",
            "net/minecraft/world/food/FoodProperties.java" to """
                package net.minecraft.world.food;
                import java.util.*;
                import java.util.function.Supplier;
                import net.minecraft.world.effect.MobEffectInstance;
                import net.minecraft.world.item.ItemStack;
                public record FoodProperties(int nutrition, float saturation, boolean canAlwaysEat, float eatSeconds, Optional<ItemStack> usingConvertsTo, List<PossibleEffect> effects) {
                    public record PossibleEffect(Supplier<MobEffectInstance> effectSupplier, float probability) {
                        public MobEffectInstance effect() { return effectSupplier.get(); }
                    }
                    public static class Builder {
                        public Builder nutrition(int n) { return this; }
                        public Builder fast() { return this; }
                        public Builder effect(MobEffectInstance e, float p) { return this; }
                        public FoodProperties build() { return null; }
                    }
                }
            """,
            "net/minecraft/world/item/crafting/Recipe.java" to "package net.minecraft.world.item.crafting; public interface Recipe<T> { Object getType(); }",
            "net/minecraft/world/item/crafting/RecipeHolder.java" to "package net.minecraft.world.item.crafting; public record RecipeHolder<T extends Recipe<?>>(Object id, T value) {}",
            "net/neoforged/neoforge/common/util/TriState.java" to "package net.neoforged.neoforge.common.util; public enum TriState { TRUE, FALSE, DEFAULT; public boolean isTrue() { return this == TRUE; } }",
            "net/neoforged/neoforge/data/event/GatherDataEvent.java" to "package net.neoforged.neoforge.data.event; public class GatherDataEvent { public boolean includeServer() { return true; } }",
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); }",
            "org/spongepowered/asm/mixin/Shadow.java" to "package org.spongepowered.asm.mixin; public @interface Shadow {}",
            "org/spongepowered/asm/mixin/Final.java" to "package org.spongepowered.asm.mixin; public @interface Final {}",
            "org/spongepowered/asm/mixin/gen/Accessor.java" to "package org.spongepowered.asm.mixin.gen; public @interface Accessor { String value(); }",
            "org/spongepowered/asm/mixin/gen/Invoker.java" to "package org.spongepowered.asm.mixin.gen; public @interface Invoker { String value(); }",
            "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); }",
            "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method(); At at(); boolean cancellable() default false; }",
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfoReturnable<R> { public void setReturnValue(R v) {} }"
        ).forEach { (rel, text) -> put(api, rel, text) }
    }

    private fun runApiPass(project: Path, api: Path) = run {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(project.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        Neo2612ApiTypesPass(context, { config }, { solver }).apply(project)
    }

    @Test fun `vanilla sounds json migration updates renamed 1_21_1 paths and preserves custom or event entries`() {
        val project = temp.resolve("sounds-project").createDirectories()
        val sounds = put(project, "src/main/resources/assets/samplemod/sounds.json", """
            {
              "rope.set": {
                "sounds": [
                  "entity/leashknot/place1",
                  "minecraft:entity/leashknot/place2",
                  "entity/leashknot/break1",
                  "entity/leashknot/break2",
                  { "name": "mob/wolf/bark1", "volume": 0.5 },
                  { "name": "entity/leashknot/place3", "type": "event" },
                  "samplemod:entity/leashknot/place1"
                ]
              }
            }
        """)
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val result = Neo2612ResourcesPass(context).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = sounds.readText()
        assertContains(text, "\"entity/leashknot/leash1\"")
        assertContains(text, "\"minecraft:entity/leashknot/leash2\"")
        assertContains(text, "\"entity/leashknot/break\"")
        assertContains(text, "\"mob/wolf/classic/bark1\"")
        assertContains(text, "\"samplemod:entity/leashknot/place1\"")
        // type=event stays untouched
        assertContains(text, "\"entity/leashknot/place3\"")
    }

    @Test fun `cross-mod batch B transports dynamic player message, tag method ref, sidedSuccess, fire resistance, entity keys, non-mixin annotations, ingredient values, and food facade`() {
        val project = temp.resolve("batch-b").createDirectories()
        val api = temp.resolve("batch-b-api").createDirectories()
        baseApi(api)
        put(project, "gradle.properties", "mod_id=example\n")
        put(project, "build.gradle.kts", "neoForge { runs { register(\"client\") { client() } } }\n")
        put(project, "src/main/resources/example.mixins.json", """
            {"package":"example.mixin","mixins":["AccessIngredient","MixinTagValue"]}
        """)
        put(project, "src/main/java/example/Meta.java", """
            package example;
            public @interface Meta { Class<?> value() default Object.class; String name() default ""; }
        """)
        val accessMixin = put(project, "src/main/java/example/mixin/AccessIngredient.java", """
            package example.mixin;
            import java.util.stream.Stream;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Ingredient;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            import org.spongepowered.asm.mixin.gen.Invoker;
            @Mixin(Ingredient.class)
            public interface AccessIngredient {
                @Invoker("fromValues") static Ingredient callFromValues(Stream<? extends Ingredient.Value> s) { throw new UnsupportedOperationException(); }
                @Accessor("values") Ingredient.Value[] getValues();
                @Accessor("itemStacks") void setItemStacks(ItemStack[] stacks);
            }
        """)
        val tagMixin = put(project, "src/main/java/example/mixin/MixinTagValue.java", """
            package example.mixin;
            import java.util.Collection;
            import java.util.List;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Ingredient;
            import org.spongepowered.asm.mixin.Final;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
            @Mixin(Ingredient.TagValue.class)
            public class MixinTagValue {
                @Shadow @Final private TagKey<Item> tag;
                @Inject(method = "getItems", at = @At("HEAD"), cancellable = true)
                public void injectTags(CallbackInfoReturnable<Collection<ItemStack>> cir) {
                    if (this.tag != null) cir.setReturnValue(List.of());
                }
            }
        """)
        val consumer = put(project, "src/main/java/example/BatchBSample.java", """
            package example;
            import example.mixin.AccessIngredient;
            import java.util.*;
            import java.util.function.Function;
            import java.util.stream.Stream;
            import net.minecraft.core.component.DataComponentType;
            import net.minecraft.core.component.DataComponents;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.nbt.Tag;
            import net.minecraft.network.chat.Component;
            import net.minecraft.util.Unit;
            import net.minecraft.world.InteractionResult;
            import net.minecraft.world.ItemInteractionResult;
            import net.minecraft.world.effect.MobEffectInstance;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.food.FoodProperties;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.SwordItem;
            import net.minecraft.world.item.TieredItem;
            import net.minecraft.world.item.crafting.Ingredient;
            import net.minecraft.world.item.crafting.RecipeHolder;
            import net.minecraft.world.level.Level;
            import net.neoforged.neoforge.common.util.TriState;
            import net.neoforged.neoforge.data.event.GatherDataEvent;

            @Meta(value = TriState.class, name = "levelData")
            public class BatchBSample {
                @Meta(value = SwordItem.class) public static class SwordBind {}
                @Meta(value = TieredItem.class) public static class TieredBind {}

                static Object recipeType(RecipeHolder<?> holder) { return holder.value().getType(); }
                static long dayTime(Level level) { return level.getDayTime(); }
                static void gather(GatherDataEvent event) { if (event.includeServer()) {} }
                static Function<Tag, String> tagToString() { return Tag::getAsString; }
                static void tell(Player player, Component msg, boolean actionBar) { player.displayClientMessage(msg, actionBar); }
                static Iterable<ItemStack> armor(LivingEntity entity) { return entity.getArmorSlots(); }
                static InteractionResult wrapSide(boolean flag) { return InteractionResult.sidedSuccess(flag); }
                static ItemInteractionResult wrapItemSide(boolean flag) { return ItemInteractionResult.sidedSuccess(flag); }
                static InteractionResult playerSide(Player p) { return InteractionResult.sidedSuccess(p.level().isClientSide); }

                <U> boolean _has(DataComponentType<U> t) { return false; }
                <U> U _get(DataComponentType<U> t) { return null; }
                <U> void _with(DataComponentType<U> t, U v) {}
                <U> void _without(DataComponentType<U> t) {}
                boolean isFire() { return _has(DataComponents.FIRE_RESISTANT); }
                void setFire() { _with(DataComponents.FIRE_RESISTANT, Unit.INSTANCE); }
                void clearFire() { _without(DataComponents.FIRE_RESISTANT); }

                static Ingredient.Value[] inspectIngredient(Ingredient ing) {
                    ((AccessIngredient) (Object) ing).setItemStacks(null);
                    return ((AccessIngredient) (Object) ing).getValues();
                }
                static boolean isTag(Ingredient.Value v) { return v instanceof Ingredient.TagValue; }
                static Stream<Ingredient.Value> toValues(List<ItemStack> list) { return list.stream().map(Ingredient.ItemValue::new); }

                static FoodProperties makeFood(int n, float s, boolean a, float e, Optional<ItemStack> c, List<FoodProperties.PossibleEffect> fx) {
                    return new FoodProperties(n, s, a, e, c, fx);
                }
                static float readEat(FoodProperties f) { return f.eatSeconds(); }
                static class BuilderWrap {
                    static FoodProperties.Builder start() { return new FoodProperties.Builder(); }
                    static FoodProperties.Builder fast(FoodProperties.Builder b) { return b.fast(); }
                    static FoodProperties.Builder eff(FoodProperties.Builder b, MobEffectInstance e, float p) { return b.effect(e, p); }
                    static FoodProperties done(FoodProperties.Builder b) { return b.build(); }
                }

                interface DynReg { void register(Object obj, String name, Object reg); }
                static void regEntity(DynReg reg) {
                    EntityType<Object> e = EntityType.Builder.of(null, null).build("my_mob");
                    reg.register(e, "my_mob", Registries.ENTITY_TYPE);
                }
            }
        """)
        val result = runApiPass(project, api)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val out = consumer.readText()
        assertContains(out, "LegacyTagStrings::tagAsString")
        assertContains(out, "LegacyPlayerMessages.displayClientMessage(player, msg, actionBar)")
        assertContains(out, "LegacyArmorSlots.getArmorSlots(entity)")
        assertContains(out, "LegacyFireResistance.isFireResistant(_get(net.minecraft.core.component.DataComponents.DAMAGE_RESISTANT))")
        assertContains(out, "LegacyFireResistance.component()")
        assertContains(out, "LegacyIngredientValues.valuesOf(ing)")
        assertContains(out, "LegacyIngredientValues.clearCache(ing)")
        assertContains(out, "LegacyIngredientValues.ItemValue::new")
        assertContains(out, "LegacyFoodPropertiesBridge.create(n, s, a, e, c, fx)")
        assertContains(out, "LegacyFoodPropertiesBridge.eatSeconds(f)")
        assertContains(out, "LegacyFoodPropertiesBridge.Builder")
        assertContains(out, "Identifier.fromNamespaceAndPath(\"example\", \"my_mob\")")
        assertContains(out, "if (true)")
        assertFalse(accessMixin.readText().contains("@Mixin"), accessMixin.readText())
        assertFalse(tagMixin.readText().contains("@Mixin"), tagMixin.readText())
        assertTrue(project.resolve("src/main/java/com/modporter/generated/example/v2612/items/LegacyIngredientTagHook.java").exists())
        assertTrue(project.resolve("src/main/java/com/modporter/generated/example/v2612/player/LegacyPlayerMessages.java").exists())
    }

    @Test fun `Neo2612FoodFacade skips PossibleEffect nodes owned by another food rule`() {
        val api = temp.resolve("ff-own-api").createDirectories()
        put(api, "net/minecraft/world/food/FoodProperties.java", """
            package net.minecraft.world.food;
            import java.util.List;
            public record FoodProperties(int n, float s, boolean a, float e, Object c, List<PossibleEffect> effects) {
                public record PossibleEffect(Object eff, float p) {}
                public float eatSeconds() { return e; }
            }
        """.trimIndent())
        val root = temp.resolve("ff-own-proj").createDirectories()
        val solver = com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver(
            com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver(api),
            com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver()
        )
        val parser = com.github.javaparser.JavaParser(
            com.github.javaparser.ParserConfiguration()
                .setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)
                .setSymbolResolver(com.github.javaparser.symbolsolver.JavaSymbolSolver(solver))
        )
        val facadeUnit = parser.parse("""
            package example;
            import net.minecraft.world.food.FoodProperties;
            class Facade {
                static FoodProperties mk(int n, float s, boolean a, float e, Object c, java.util.List<FoodProperties.PossibleEffect> fx) {
                    return new FoodProperties(n, s, a, e, c, fx);
                }
                static float eat(FoodProperties f) { return f.eatSeconds(); }
            }
        """.trimIndent()).result.orElseThrow()
        val sampleUnit = parser.parse("""
            package example;
            import net.minecraft.world.food.FoodProperties;
            class Sample {
                FoodProperties.PossibleEffect owned;
                FoodProperties.PossibleEffect free;
            }
        """.trimIndent()).result.orElseThrow()
        val types = sampleUnit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).filter { it.nameAsString == "PossibleEffect" }
        kotlin.test.assertEquals(2, types.size)
        val ownedType = types[0]
        val facade = com.modporter.rules.neoforge1211to2612.Neo2612FoodFacade(
            root, listOf(facadeUnit, sampleUnit), "com.modporter.generated.example.v2612.items"
        )
        val actions = mutableListOf<() -> Unit>()
        facade.plan(sampleUnit, actions) { it === ownedType }
        actions.forEach { it() }
        val out = sampleUnit.toString()
        assertTrue(out.contains("FoodProperties.PossibleEffect owned;"), out)
        assertTrue(out.contains("LegacyFoodPropertiesBridge.PossibleEffect free;"), out)
    }

    @Test fun `negative cases continue to fail closed`() {
        val project = temp.resolve("batch-b-neg").createDirectories()
        val api = temp.resolve("batch-b-neg-api").createDirectories()
        baseApi(api)
        put(project, "gradle.properties", "mod_id=example\n")
        put(project, "src/main/java/example/RefusedTriState.java", """
            package example;
            import net.neoforged.neoforge.common.util.TriState;
            public class RefusedTriState {
                static Class<?> tri() { return TriState.class; }
            }
        """)
        put(project, "src/main/java/example/RefusedTagRef.java", """
            package example;
            public class RefusedTagRef {
                static String boundTag(net.minecraft.nbt.Tag t) { java.util.function.Supplier<String> s = t::getAsString; return s.get(); }
            }
        """)
        val result = runApiPass(project, api)
        assertTrue(result.errors.any { "TriState constant order differs" in it }, result.errors.joinToString())
        assertTrue(result.errors.any { "captured-receiver transport" in it }, result.errors.joinToString())
    }
}
