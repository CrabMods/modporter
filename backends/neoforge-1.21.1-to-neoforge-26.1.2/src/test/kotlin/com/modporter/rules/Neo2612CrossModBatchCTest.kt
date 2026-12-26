package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612AccessTransformerPass
import com.modporter.rules.neoforge1211to2612.Neo2612AccessWidenings
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612BuildPass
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

class Neo2612CrossModBatchCTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, relative: String, content: String): Path =
        root.resolve(relative).also { it.parent.createDirectories(); it.writeText(content.trimIndent()) }

    private fun setupApi(api: Path) {
        mapOf(
            "net/minecraft/tags/TagKey.java" to "package net.minecraft.tags; public record TagKey<T>() {}",
            "net/minecraft/world/level/ItemLike.java" to "package net.minecraft.world.level; public interface ItemLike {}",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
            "net/minecraft/network/chat/Component.java" to "package net.minecraft.network.chat; public interface Component {}",
            "net/minecraft/world/entity/player/Player.java" to """
                package net.minecraft.world.entity.player;
                import net.minecraft.network.chat.Component;
                public class Player extends net.minecraft.world.entity.LivingEntity {
                    public void displayClientMessage(Component msg, boolean overlay) {}
                }
            """,
            "net/minecraft/world/entity/LivingEntity.java" to """
                package net.minecraft.world.entity;
                import net.minecraft.world.item.ItemStack;
                import net.minecraft.world.level.Level;
                import net.minecraft.world.food.FoodProperties;
                public class LivingEntity {
                    public final ItemStack eat(Level level, ItemStack stack) { return stack; }
                    protected ItemStack eat(Level level, ItemStack stack, FoodProperties food) { return stack; }
                }
            """,
            "net/minecraft/world/food/FoodProperties.java" to "package net.minecraft.world.food; public record FoodProperties(int nutrition, float saturation, boolean canAlwaysEat) {}",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item implements net.minecraft.world.level.ItemLike {}",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/advancements/critereon/ItemPredicate.java" to """
                package net.minecraft.advancements.critereon;
                import net.minecraft.tags.TagKey;
                import net.minecraft.world.item.Item;
                import net.minecraft.world.level.ItemLike;
                public class ItemPredicate {
                    public static class Builder {
                        public static Builder item() { return new Builder(); }
                        public Builder of(ItemLike... items) { return this; }
                        public Builder of(TagKey<Item> tag) { return this; }
                        public ItemPredicate build() { return new ItemPredicate(); }
                    }
                }
            """
        ).forEach { (k, v) -> put(api, k, v) }
    }

    private fun runApiPass(project: Path, api: Path, extraRoots: List<Path> = emptyList()) = run {
        val solver = CombinedTypeSolver()
        val cfg = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, cfg))
        solver.add(JavaParserTypeSolver(project.resolve("src/main/java"), cfg))
        extraRoots.forEach { solver.add(JavaParserTypeSolver(it, cfg)) }
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        Neo2612ApiTypesPass(
            context = context,
            configuration = { cfg },
            types = { solver },
            javaRoots = { listOf(project.resolve("src/main/java")) + extraRoots }
        ).apply(project)
    }

    @Test
    fun `item predicate builder generic tag key instance call resolves owner and adds registry`() {
        val workspace = temp.resolve("generic-tag-pred")
        val commonJava = workspace.resolve("common/src/main/java")
        val neoforgeRoot = workspace.resolve("neoforge")
        val api = temp.resolve("generic-tag-pred-api")
        setupApi(api)
        put(neoforgeRoot, "gradle.properties", "mod_id=samplemod\n")
        put(neoforgeRoot, "src/main/java/sample/NeoPlaceholder.java", "package sample; public final class NeoPlaceholder {}")
        put(commonJava, "sample/TagHolder.java", """
            package sample;
            import net.minecraft.tags.TagKey;
            public interface TagHolder<T> {
                TagKey<T> getTagKey();
            }
        """)
        val predFile = put(commonJava, "sample/PredicateAdapters.java", """
            package sample;
            import net.minecraft.advancements.critereon.ItemPredicate;
            import net.minecraft.world.item.Item;
            public final class PredicateAdapters {
                public static ItemPredicate.Builder create() {
                    return ItemPredicate.Builder.item();
                }
                public static ItemPredicate.Builder fromLocal(ItemPredicate.Builder builder, TagHolder<Item> holder) {
                    return builder.of(holder.getTagKey());
                }
                public static ItemPredicate.Builder fromChained(TagHolder<Item> holder) {
                    return create().of(holder.getTagKey());
                }
            }
        """)
        val result = runApiPass(neoforgeRoot, api, extraRoots = listOf(commonJava))
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val out = predFile.readText()
        assertContains(out, "builder.of(net.minecraft.core.registries.BuiltInRegistries.ITEM, holder.getTagKey())")
        assertContains(out, "create().of(net.minecraft.core.registries.BuiltInRegistries.ITEM, holder.getTagKey())")
    }

    @Test
    fun `general living entity eat outside Item finishUsingItem delegates to eatGeneral and relocates common helpers`() {
        val workspace = temp.resolve("multiloader")
        val commonJava = workspace.resolve("common/src/main/java")
        val neoforgeRoot = workspace.resolve("neoforge")
        val api = temp.resolve("multiloader-api")
        setupApi(api)
        put(neoforgeRoot, "gradle.properties", "mod_id=samplemod\n")
        val commonActions = put(commonJava, "sample/CommonActions.java", """
            package sample;
            import net.minecraft.network.chat.Component;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.player.Player;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            public final class CommonActions {
                public static ItemStack eatFood(LivingEntity entity, Level level, ItemStack stack) {
                    return entity.eat(level, stack);
                }
                public static void notifyPlayer(Player player, Component msg, boolean actionBar) {
                    player.displayClientMessage(msg, actionBar);
                }
            }
        """)
        put(neoforgeRoot, "src/main/java/sample/NeoOnly.java", """
            package sample;
            public final class NeoOnly {}
        """)

        val result = runApiPass(neoforgeRoot, api, extraRoots = listOf(commonJava))
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val out = commonActions.readText()
        assertContains(out, "LegacyEntityEats.eatGeneral(entity, level, stack)")
        assertContains(out, "LegacyPlayerMessages.displayClientMessage(player, msg, actionBar)")

        val commonEats = commonJava.resolve("com/modporter/generated/samplemod/v2612/items/LegacyEntityEats.java")
        val commonValues = commonJava.resolve("com/modporter/generated/samplemod/v2612/items/LegacyFoodValues.java")
        val commonProps = commonJava.resolve("com/modporter/generated/samplemod/v2612/items/LegacyFoodProperties.java")
        val commonSounds = commonJava.resolve("com/modporter/generated/samplemod/v2612/items/LegacyEatingSounds.java")
        val commonMessages = commonJava.resolve("com/modporter/generated/samplemod/v2612/player/LegacyPlayerMessages.java")
        assertTrue(commonEats.exists(), "LegacyEntityEats should relocate to common/src/main/java")
        assertTrue(commonValues.exists(), "Transitive LegacyFoodValues should relocate to common/src/main/java")
        assertTrue(commonProps.exists(), "Transitive LegacyFoodProperties should relocate to common/src/main/java")
        assertTrue(commonSounds.exists(), "Transitive LegacyEatingSounds should relocate to common/src/main/java")
        assertTrue(commonMessages.exists(), "LegacyPlayerMessages should relocate to common/src/main/java")
        assertFalse(neoforgeRoot.resolve("src/main/java/com/modporter/generated/samplemod/v2612/items/LegacyEntityEats.java").exists())
        assertFalse(neoforgeRoot.resolve("src/main/java/com/modporter/generated/samplemod/v2612/player/LegacyPlayerMessages.java").exists())
        val eatsSrc = commonEats.readText()
        assertContains(eatsSrc, "consumable.onConsume(level, entity, stack)")
        assertContains(eatsSrc, "remainder.convertIntoRemainder")
        assertFalse("java.lang.reflect" in eatsSrc)
        assertFalse("net.neoforged." in eatsSrc)
    }

    @Test
    fun `general living entity eat refuses super eat and project three-arg eat overrides`() {
        val superRoot = temp.resolve("refuse-super-eat")
        val api = temp.resolve("refuse-eat-api")
        setupApi(api)
        put(superRoot, "gradle.properties", "mod_id=samplemod\n")
        put(superRoot, "src/main/java/sample/CustomMob.java", """
            package sample;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            public class CustomMob extends LivingEntity {
                public ItemStack consume(Level level, ItemStack stack) {
                    return super.eat(level, stack);
                }
            }
        """)
        val superResult = runApiPass(superRoot, api)
        assertTrue(superResult.errors.any { "super LivingEntity#eat" in it }, "Expected super refusal, got: ${superResult.errors}")

        val overrideRoot = temp.resolve("refuse-override-eat")
        put(overrideRoot, "gradle.properties", "mod_id=samplemod\n")
        put(overrideRoot, "src/main/java/sample/OverridingMob.java", """
            package sample;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.food.FoodProperties;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            public class OverridingMob extends LivingEntity {
                @Override
                protected ItemStack eat(Level level, ItemStack stack, FoodProperties food) {
                    return stack;
                }
            }
        """)
        put(overrideRoot, "src/main/java/sample/Caller.java", """
            package sample;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.Level;
            public final class Caller {
                public static ItemStack callEat(LivingEntity entity, Level level, ItemStack stack) {
                    return entity.eat(level, stack);
                }
            }
        """)
        val overrideResult = runApiPass(overrideRoot, api)
        assertTrue(overrideResult.errors.any { "three-argument" in it || "LivingEntity#eat(Level, ItemStack, FoodProperties)" in it },
            "Expected 3-arg override refusal, got: ${overrideResult.errors}")
    }

    @Test
    fun `shouldersurfing plugin json migrates legacy entrypoint to entrypoints array and preserves native schema`() {
        val project = temp.resolve("shouldersurfing-res").createDirectories()
        val pluginJson = put(project, "src/main/resources/shouldersurfing_plugin.json", """
            {
              "entrypoint": "com.example.compat.CameraPlugin"
            }
        """)
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val result = Neo2612ResourcesPass(context).apply(project)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val migrated = pluginJson.readText()
        assertContains(migrated, "\"entrypoints\"")
        assertContains(migrated, "\"com.example.compat.CameraPlugin\"")
        assertFalse("\"entrypoint\":" in migrated, migrated)

        // Already-migrated native schema stays untouched
        val nativeProject = temp.resolve("shouldersurfing-native").createDirectories()
        val nativeJson = put(nativeProject, "src/main/resources/shouldersurfing_plugin.json", """
            {
              "entrypoints": ["com.example.compat.CameraPlugin"]
            }
        """)
        val before = nativeJson.readText()
        val nativeResult = Neo2612ResourcesPass(context).apply(nativeProject)
        assertTrue(nativeResult.errors.isEmpty(), nativeResult.errors.joinToString())
        assertTrue(nativeJson.readText() == before)
    }

    @Test
    fun `shaped recipe subclass returning singleton custom serializer composes wrapper with registered holder`() {
        val workspace = temp.resolve("shaped-singleton-ser")
        val commonJava = workspace.resolve("common/src/main/java")
        val neoforgeRoot = workspace.resolve("neoforge")
        val api = temp.resolve("shaped-singleton-ser-api")
        setupApi(api)
        mapOf(
            "com/mojang/serialization/MapCodec.java" to "package com.mojang.serialization; public class MapCodec<T> {}",
            "net/minecraft/network/RegistryFriendlyByteBuf.java" to "package net.minecraft.network; public class RegistryFriendlyByteBuf {}",
            "net/minecraft/network/codec/StreamCodec.java" to "package net.minecraft.network.codec; public class StreamCodec<B, V> {}",
            "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
            "net/minecraft/core/Registry.java" to "package net.minecraft.core; public interface Registry<T> {}",
            "net/minecraft/core/registries/Registries.java" to """
                package net.minecraft.core.registries;
                public final class Registries {
                    public static final Object RECIPE_SERIALIZER = new Object();
                }
            """,
            "net/neoforged/neoforge/registries/RegisterEvent.java" to """
                package net.neoforged.neoforge.registries;
                import net.minecraft.world.item.crafting.RecipeSerializer;
                public class RegisterEvent {
                    public interface RegisterHelper { void register(String id, RecipeSerializer<?> value); }
                    public void register(Object key, java.util.function.Consumer<RegisterHelper> action) {}
                }
            """,
            "net/minecraft/world/item/crafting/CraftingBookCategory.java" to "package net.minecraft.world.item.crafting; public enum CraftingBookCategory { MISC }",
            "net/minecraft/world/item/crafting/ShapedRecipePattern.java" to "package net.minecraft.world.item.crafting; public class ShapedRecipePattern {}",
            "net/minecraft/world/item/crafting/Recipe.java" to "package net.minecraft.world.item.crafting; public interface Recipe<I> { RecipeSerializer<?> getSerializer(); }",
            "net/minecraft/world/item/crafting/CraftingInput.java" to "package net.minecraft.world.item.crafting; public class CraftingInput {}",
            "net/minecraft/world/item/crafting/CraftingRecipe.java" to "package net.minecraft.world.item.crafting; public interface CraftingRecipe extends Recipe<CraftingInput> {}",
            "net/minecraft/world/item/crafting/ShapedRecipe.java" to """
                package net.minecraft.world.item.crafting;
                import net.minecraft.world.item.ItemStack;
                public class ShapedRecipe implements CraftingRecipe {
                    public ShapedRecipe(String group, CraftingBookCategory category, ShapedRecipePattern pattern, ItemStack result) {}
                    @Override public RecipeSerializer<?> getSerializer() { return null; }
                }
            """,
            "net/minecraft/world/item/crafting/RecipeSerializer.java" to """
                package net.minecraft.world.item.crafting;
                import com.mojang.serialization.MapCodec;
                import net.minecraft.network.RegistryFriendlyByteBuf;
                import net.minecraft.network.codec.StreamCodec;
                public interface RecipeSerializer<T extends Recipe<?>> {
                    MapCodec<T> codec();
                    StreamCodec<RegistryFriendlyByteBuf, T> streamCodec();
                }
            """
        ).forEach { (k, v) -> put(api, k, v) }
        put(neoforgeRoot, "gradle.properties", "mod_id=samplemod\n")
        val serializerFile = put(commonJava, "sample/CustomShapedSerializer.java", """
            package sample;
            import com.mojang.serialization.MapCodec;
            import net.minecraft.network.RegistryFriendlyByteBuf;
            import net.minecraft.network.codec.StreamCodec;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            public class CustomShapedSerializer implements RecipeSerializer<CustomShapedRecipe> {
                public static final CustomShapedSerializer INSTANCE = new CustomShapedSerializer();
                public static final MapCodec<CustomShapedRecipe> CODEC = new MapCodec<>();
                public static final StreamCodec<RegistryFriendlyByteBuf, CustomShapedRecipe> STREAM_CODEC = new StreamCodec<>();
                private CustomShapedSerializer() {}
                @Override public MapCodec<CustomShapedRecipe> codec() { return CODEC; }
                @Override public StreamCodec<RegistryFriendlyByteBuf, CustomShapedRecipe> streamCodec() { return STREAM_CODEC; }
            }
        """)
        val recipeFile = put(commonJava, "sample/CustomShapedRecipe.java", """
            package sample;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.CraftingBookCategory;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import net.minecraft.world.item.crafting.ShapedRecipe;
            import net.minecraft.world.item.crafting.ShapedRecipePattern;
            public class CustomShapedRecipe extends ShapedRecipe {
                public CustomShapedRecipe(CraftingBookCategory category, ShapedRecipePattern pattern, ItemStack result) {
                    super("", category, pattern, result);
                }
                @Override
                public RecipeSerializer<CustomShapedRecipe> getSerializer() {
                    return CustomShapedSerializer.INSTANCE;
                }
            }
        """)
        val regFile = put(neoforgeRoot, "src/main/java/sample/CustomRegistryInit.java", """
            package sample;
            import net.minecraft.core.registries.Registries;
            import net.neoforged.neoforge.registries.RegisterEvent;
            public final class CustomRegistryInit {
                public static void register(RegisterEvent event) {
                    event.register(Registries.RECIPE_SERIALIZER, helper -> {
                        helper.register("custom_shaped", CustomShapedSerializer.INSTANCE);
                    });
                }
            }
        """)
        val result = runApiPass(neoforgeRoot, api, extraRoots = listOf(commonJava))
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val recipeOut = recipeFile.readText()
        assertContains(recipeOut, "LegacyRecipeCompat.asShapedSerializer(CustomShapedSerializer.ModPorterRegisteredSerializer.VALUE)")
        assertContains(regFile.readText(), "CustomShapedSerializer.ModPorterRegisteredSerializer.VALUE")
        assertContains(serializerFile.readText(), "class ModPorterRegisteredSerializer")
        assertTrue(commonJava.resolve("com/modporter/generated/samplemod/v2612/recipes/LegacyRecipeCompat.java").exists())
    }

    @Test
    fun `kotlin dsl buildSrc conventions shared moddev localOnlyRuntime and shared module access transformers migrate cleanly`() {
        val workspace = temp.resolve("kotlin-dsl-multiloader")
        put(workspace, "settings.gradle.kts", """
            rootProject.name = "sample"
            include("common")
            include("fabric")
            include("neoforge")
        """)
        put(workspace, "gradle/wrapper/gradle-wrapper.properties", "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.8-bin.zip\n")
        val rootBuild = put(workspace, "build.gradle.kts", """
            plugins {
                java
                id("net.neoforged.moddev") version ("0.1.126") apply false
            }
        """)
        val versionsKt = put(workspace, "buildSrc/src/main/kotlin/sample/gradle/Versions.kt", """
            package sample.gradle
            object Versions {
                const val MINECRAFT = "1.21.1"
                const val NEO_FORGE = "21.1.40"
                const val MOD_JAVA = "21"
                const val SUB_JAVA = "8"
                const val NEO_FORM = "1.21.1-20240808.144430"
                const val JEI = "19.8.4.113"
            }
        """)
        val subConvention = put(workspace, "buildSrc/src/main/kotlin/sample.sub-conventions.gradle.kts", """
            import sample.gradle.Versions
            import gradle.kotlin.dsl.accessors._8347e3f88f0262002bff02c22a2fad22.base
            import gradle.kotlin.dsl.accessors._8347e3f88f0262002bff02c22a2fad22.java
            plugins {
                base
                `java-library`
            }
            java {
                toolchain.languageVersion.set(JavaLanguageVersion.of(Versions.SUB_JAVA))
            }
        """)
        val javaConvention = put(workspace, "buildSrc/src/main/kotlin/sample.java-conventions.gradle.kts", """
            import sample.gradle.Versions
            plugins { `java-library` }
            java {
                toolchain.languageVersion.set(JavaLanguageVersion.of(JavaVersion.VERSION_21.majorVersion))
            }
            tasks.named<JavaCompile>("compileJava").configure {
                options.release.set(Versions.MOD_JAVA.toInt())
            }
        """)
        val commonBuild = put(workspace, "common/build.gradle.kts", """
            import sample.gradle.Versions
            plugins {
                id("sample.java-conventions")
                id("net.neoforged.moddev")
            }
            neoForge {
                neoFormVersion = Versions.NEO_FORM
                parchment {
                    minecraftVersion = "1.21"
                    mappingsVersion = "2024.06.23"
                }
            }
        """)
        val neoBuild = put(workspace, "neoforge/build.gradle.kts", """
            import sample.gradle.Versions
            plugins {
                id("sample.java-conventions")
                id("net.neoforged.moddev")
            }
            neoForge {
                version = Versions.NEO_FORGE
            }
            dependencies {
                localOnlyRuntime("mezz.jei:jei-${'$'}{Versions.MINECRAFT}-neoforge:${'$'}{Versions.JEI}")
            }
        """)
        put(workspace, "neoforge/src/main/resources/META-INF/neoforge.mods.toml", "[[mods]]\nmodId=\"sample\"\n")
        val commonJava = workspace.resolve("common/src/main/java")
        val neoJava = workspace.resolve("neoforge/src/main/java")
        put(commonJava, "sample/CommonUse.java", """
            package sample;
            import com.modporter.generated.sample.v2612.items.LegacyIngredientValues;
            public final class CommonUse {
                public static boolean check(Object o) { return o instanceof LegacyIngredientValues.TagValue; }
            }
        """)
        put(neoJava, "sample/NeoUse.java", "package sample; public final class NeoUse {}")
        // Unmigrated sibling loader module still mentioning removed 1.21.1 class must NOT block common AT migration.
        put(workspace, "fabric/src/main/java/sample/FabricOnly.java", """
            package sample;
            import net.minecraft.world.item.crafting.Ingredient;
            public final class FabricOnly { Class<?> c = Ingredient.TagValue.class; }
        """)
        val commonAt = put(workspace, "common/src/main/resources/META-INF/accesstransformer.cfg", """
            public net.minecraft.world.item.crafting.Ingredient${'$'}TagValue
            public net.minecraft.world.item.crafting.Ingredient${'$'}ItemValue
        """)

        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val buildResult = Neo2612BuildPass(
            context = context,
            sourceLoaderVersion = { "21.1.40" },
            sourceJavaRoots = { listOf(neoJava, commonJava) }
        ).apply(workspace)
        assertTrue(buildResult.errors.isEmpty(), "Build pass errors: ${buildResult.errors}")
        assertContains(rootBuild.readText(), "id(\"net.neoforged.moddev\") version (\"2.0.148\")")
        val versionsOut = versionsKt.readText()
        assertContains(versionsOut, "const val MINECRAFT = \"26.1.2\"")
        assertContains(versionsOut, "const val NEO_FORGE = \"26.1.2.126\"")
        assertContains(versionsOut, "const val MOD_JAVA = \"25\"")
        assertContains(versionsOut, "const val SUB_JAVA = \"8\"")
        assertFalse("gradle.kotlin.dsl.accessors._" in subConvention.readText(), subConvention.readText())
        assertContains(javaConvention.readText(), "JavaVersion.VERSION_25")
        val commonOut = commonBuild.readText()
        assertContains(commonOut, "version = \"26.1.2.126\"")
        assertFalse("parchment" in commonOut, commonOut)
        assertContains(commonOut, "tasks.named<org.gradle.api.tasks.compile.JavaCompile>(\"compileJava\")")
        assertContains(neoBuild.readText(), "mezz.jei:jei-26.1.2-neoforge:29.53.0.115")

        val atResult = Neo2612AccessTransformerPass(
            sourceJavaRoots = { listOf(neoJava, commonJava) }
        ).apply(workspace)
        assertTrue(atResult.errors.isEmpty(), "AT pass errors: ${atResult.errors}")
        assertTrue(commonAt.readText().lines().all { it.isBlank() || it.trimStart().startsWith("#") }, commonAt.readText())
    }

    @Test
    fun `gradle 9 project exec rewrites to providers exec while leaving providers exec and declarations untouched`() {
        val workspace = temp.resolve("gradle9-exec")
        put(workspace, "gradle/wrapper/gradle-wrapper.properties", "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.8-bin.zip\n")
        val rootBuild = put(workspace, "build.gradle.kts", """
            plugins {
                java
                id("net.neoforged.moddev") version "2.0.148"
            }
            tasks.register("checkout") {
                doFirst {
                    exec {
                        commandLine("git", "status")
                    }
                    project.javaexec {
                        mainClass.set("example.Main")
                    }
                    providers.exec {
                        commandLine("echo", "ok")
                    }.result.get()
                }
            }
            fun exec(block: () -> Unit) { block() }
        """)
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        val result = Neo2612BuildPass(context).apply(workspace)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val out = rootBuild.readText()
        assertContains(out, "project.providers.exec {\n            commandLine(\"git\", \"status\")\n        }.result.get().assertNormalExitValue()")
        assertContains(out, "project.providers.javaexec {\n            mainClass.set(\"example.Main\")\n        }.result.get().assertNormalExitValue()")
        assertContains(out, "providers.exec {\n            commandLine(\"echo\", \"ok\")\n        }.result.get()")
        assertContains(out, "fun exec(block: () -> Unit)")
    }

    @Test
    fun `villager trades built-in listings and static tables migrate to LegacyVillagerTrades and retire AT entries`() {
        val workspace = temp.resolve("villager-trades-mirror")
        val commonJava = workspace.resolve("common/src/main/java")
        val neoRoot = workspace.resolve("neoforge")
        val api = temp.resolve("villager-trades-api")
        setupApi(api)
        mapOf(
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); }",
            "org/spongepowered/asm/mixin/gen/Accessor.java" to "package org.spongepowered.asm.mixin.gen; public @interface Accessor { String value(); }",
            "it/unimi/dsi/fastutil/ints/Int2ObjectMap.java" to "package it.unimi.dsi.fastutil.ints; public interface Int2ObjectMap<V> {}",
            "net/minecraft/world/entity/npc/VillagerProfession.java" to "package net.minecraft.world.entity.npc; public record VillagerProfession() {}",
            "net/minecraft/world/item/trading/ItemCost.java" to "package net.minecraft.world.item.trading; public record ItemCost() {}",
            "net/minecraft/world/entity/npc/VillagerTrades.java" to """
                package net.minecraft.world.entity.npc;
                import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
                import java.util.Map;
                import net.minecraft.world.item.trading.ItemCost;
                public class VillagerTrades {
                    public static Map<VillagerProfession, Int2ObjectMap<ItemListing[]>> TRADES;
                    public static Int2ObjectMap<ItemListing[]> WANDERING_TRADER_TRADES;
                    public interface ItemListing {}
                    public static class EmeraldForItems implements ItemListing {
                        private ItemCost itemStack;
                    }
                }
            """
        ).forEach { (k, v) -> put(api, k, v) }
        put(neoRoot, "gradle.properties", "mod_id=samplemod\n")
        put(neoRoot, "src/main/java/sample/NeoStub.java", "package sample; public final class NeoStub {}")
        val accessor = put(commonJava, "sample/AccessEmerald.java", """
            package sample;
            import net.minecraft.world.entity.npc.VillagerTrades;
            import net.minecraft.world.item.trading.ItemCost;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            @Mixin(VillagerTrades.EmeraldForItems.class)
            public interface AccessEmerald {
                @Accessor("itemStack")
                ItemCost getItemStack();
            }
        """)
        val helper = put(commonJava, "sample/TradeHelper.java", """
            package sample;
            import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
            import net.minecraft.world.entity.npc.VillagerProfession;
            import net.minecraft.world.entity.npc.VillagerTrades;
            public final class TradeHelper {
                public static boolean isEmerald(VillagerTrades.ItemListing listing) {
                    return listing instanceof VillagerTrades.EmeraldForItems;
                }
                public static Int2ObjectMap<VillagerTrades.ItemListing[]> forProfession(VillagerProfession prof) {
                    return VillagerTrades.TRADES.get(prof);
                }
                public static Int2ObjectMap<VillagerTrades.ItemListing[]> wandering() {
                    return VillagerTrades.WANDERING_TRADER_TRADES;
                }
            }
        """)
        val docAnnotated = put(commonJava, "sample/DocOnly.java", """
            package sample;
            @interface Doc { String value(); }
            @Doc("vanilla/api/villager/trade/type/EmeraldForItems")
            public final class DocOnly {}
        """)
        val uncompiledGametest = put(workspace, "common/src/gametest/java/sample/UnusedGameTest.java", """
            package sample;
            import net.minecraft.world.entity.npc.VillagerTrades;
            public final class UnusedGameTest {
                Class<?> c = VillagerTrades.EmeraldForItems.class;
            }
        """)
        val commonAt = put(workspace, "common/src/main/resources/META-INF/accesstransformer.cfg", """
            public net.minecraft.world.entity.npc.VillagerTrades${'$'}EmeraldForItems
        """)

        val apiResult = runApiPass(neoRoot, api, extraRoots = listOf(commonJava))
        assertTrue(apiResult.errors.isEmpty(), "API errors: ${apiResult.errors}")
        assertContains(accessor.readText(), "@Mixin(com.modporter.generated.samplemod.v2612.server.LegacyVillagerTrades.EmeraldForItems.class)")
        val helperOut = helper.readText()
        assertContains(helperOut, "LegacyVillagerTrades.EmeraldForItems")
        assertContains(helperOut, "LegacyVillagerTrades.TRADES.get(prof)")
        assertContains(helperOut, "LegacyVillagerTrades.WANDERING_TRADER_TRADES")
        assertTrue(docAnnotated.toFile().exists() && uncompiledGametest.toFile().exists())

        val atResult = Neo2612AccessTransformerPass(
            sourceJavaRoots = { listOf(neoRoot.resolve("src/main/java"), commonJava) }
        ).apply(workspace)
        assertTrue(atResult.errors.isEmpty(), "AT errors: ${atResult.errors}")
        assertTrue(commonAt.readText().lines().all { it.isBlank() || it.trimStart().startsWith("#") }, commonAt.readText())

        // Negative guard: a Mixin string target naming the vanished class MUST still block retirement.
        put(commonJava, "sample/RawTargetMixin.java", """
            package sample;
            import org.spongepowered.asm.mixin.Mixin;
            @Mixin(targets = "net.minecraft.world.entity.npc.VillagerTrades${'$'}EmeraldForItems")
            public class RawTargetMixin {}
        """)
        commonAt.toFile().writeText("public net.minecraft.world.entity.npc.VillagerTrades${'$'}EmeraldForItems\n")
        val blockedAt = Neo2612AccessTransformerPass(
            sourceJavaRoots = { listOf(neoRoot.resolve("src/main/java"), commonJava) }
        ).apply(workspace)
        assertTrue(blockedAt.errors.isNotEmpty(), "Mixin target string should still block AT retirement")
    }

    @Test
    fun `pure 2d gui pose helpers direct 2d gui meshes and 3d world depth draws migrate safely with fail closed guards`(@TempDir temp: Path) {
        val root = temp.resolve("mod")
        val api = temp.resolve("api")
        mapOf(
            "com/mojang/blaze3d/systems/RenderSystem.java" to """
                package com.mojang.blaze3d.systems;
                import java.util.function.Supplier;
                public class RenderSystem {
                    public static void enableDepthTest() {}
                    public static void disableDepthTest() {}
                    public static void setShader(Supplier<?> s) {}
                    public static void setShaderTexture(int u, Object t) {}
                    public static void setShaderTexture(int u, int t) {}
                }
            """,
            "com/mojang/blaze3d/vertex/PoseStack.java" to """
                package com.mojang.blaze3d.vertex;
                import org.joml.Matrix4f;
                public class PoseStack {
                    public static class Pose { public Matrix4f pose() { return new Matrix4f(); } }
                    public void pushPose() {}
                    public void popPose() {}
                    public void translate(float x, float y, float z) {}
                    public void scale(float x, float y, float z) {}
                    public Pose last() { return new Pose(); }
                }
            """,
            "com/mojang/blaze3d/vertex/VertexFormat.java" to "package com.mojang.blaze3d.vertex; public class VertexFormat { public enum Mode { QUADS } }",
            "com/mojang/blaze3d/vertex/DefaultVertexFormat.java" to "package com.mojang.blaze3d.vertex; public class DefaultVertexFormat { public static final VertexFormat POSITION_TEX = new VertexFormat(); public static final VertexFormat POSITION_TEX_COLOR = new VertexFormat(); }",
            "com/mojang/blaze3d/vertex/MeshData.java" to "package com.mojang.blaze3d.vertex; public class MeshData {}",
            "com/mojang/blaze3d/vertex/BufferBuilder.java" to """
                package com.mojang.blaze3d.vertex;
                import org.joml.Matrix4f;
                public class BufferBuilder {
                    public BufferBuilder addVertex(Matrix4f m, float x, float y, float z) { return this; }
                    public BufferBuilder setUv(float u, float v) { return this; }
                    public BufferBuilder setColor(int c) { return this; }
                    public MeshData buildOrThrow() { return new MeshData(); }
                }
            """,
            "com/mojang/blaze3d/vertex/Tesselator.java" to """
                package com.mojang.blaze3d.vertex;
                public class Tesselator {
                    public static Tesselator getInstance() { return new Tesselator(); }
                    public BufferBuilder begin(VertexFormat.Mode m, VertexFormat f) { return new BufferBuilder(); }
                }
            """,
            "com/mojang/blaze3d/vertex/BufferUploader.java" to "package com.mojang.blaze3d.vertex; public class BufferUploader { public static void drawWithShader(MeshData m) {} }",
            "org/joml/Matrix4f.java" to "package org.joml; public class Matrix4f {}",
            "org/lwjgl/opengl/GL11.java" to "package org.lwjgl.opengl; public class GL11 { public static final int GL_TEXTURE_2D = 1; public static final int GL_TEXTURE_WRAP_S = 2; public static final int GL_REPEAT = 3; public static void glTexParameteri(int a, int b, int c) {} }",
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public static ResourceLocation parse(String s) { return new ResourceLocation(); } }",
            "net/minecraft/client/renderer/texture/AbstractTexture.java" to "package net.minecraft.client.renderer.texture; public abstract class AbstractTexture { public int getId() { return 0; } }",
            "net/minecraft/client/renderer/texture/DynamicTexture.java" to "package net.minecraft.client.renderer.texture; public class DynamicTexture extends AbstractTexture {}",
            "net/minecraft/client/gui/GuiGraphics.java" to """
                package net.minecraft.client.gui;
                import com.mojang.blaze3d.vertex.PoseStack;
                public class GuiGraphics {
                    public PoseStack pose() { return new PoseStack(); }
                    public void fill(int a, int b, int c, int d, int color) {}
                }
            """
        ).forEach { (k, v) -> put(api, k, v) }
        put(root, "gradle.properties", "mod_id=samplemod\n")
        val hud = put(root, "src/main/java/sample/SampleHud.java", """
            package sample;
            import com.mojang.blaze3d.systems.RenderSystem;
            import com.mojang.blaze3d.vertex.*;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.renderer.texture.DynamicTexture;
            import net.minecraft.resources.ResourceLocation;
            import org.joml.Matrix4f;
            import org.lwjgl.opengl.GL11;
            public final class SampleHud {
                public static void render(GuiGraphics graphics, ResourceLocation tex, DynamicTexture dyn) {
                    push2D(graphics.pose(), 10f, 20f, 2f);
                    try {
                        graphics.fill(0, 0, 10, 10, -1);
                        var matrix = graphics.pose().last().pose();
                        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
                        RenderSystem.setShaderTexture(0, tex);
                        var b = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
                        b.addVertex(matrix, 0f, 0f, 0).setUv(0f, 0f).setColor(-1);
                        b.addVertex(matrix, 0f, 8f, 0).setUv(0f, 1f).setColor(-1);
                        b.addVertex(matrix, 8f, 8f, 0).setUv(1f, 1f).setColor(-1);
                        b.addVertex(matrix, 8f, 0f, 0).setUv(1f, 0f).setColor(-1);
                        BufferUploader.drawWithShader(b.buildOrThrow());

                        RenderSystem.setShaderTexture(0, dyn.getId());
                        var b2 = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
                        emitVertex(b2, matrix, 0f, 0f);
                        emitVertex(b2, matrix, 0f, 8f);
                        emitVertex(b2, matrix, 8f, 8f);
                        emitVertex(b2, matrix, 8f, 0f);
                        BufferUploader.drawWithShader(b2.buildOrThrow());
                    } finally {
                        graphics.pose().popPose();
                    }
                }
                private static void push2D(PoseStack pose, float x, float y, float scale) {
                    pose.pushPose();
                    pose.translate(x, y, 0.0f);
                    pose.scale(scale, scale, 1.0f);
                }
                private static void emitVertex(BufferBuilder b, Matrix4f m, float x, float y) {
                    b.addVertex(m, x, y, 0).setUv(0f, 0f);
                }
            }
        """)
        val worldDraw = put(root, "src/main/java/sample/WorldBillboard.java", """
            package sample;
            import com.mojang.blaze3d.systems.RenderSystem;
            public final class WorldBillboard {
                private static void draw(int count) {
                    try {
                        RenderSystem.enableDepthTest();
                    } finally {
                        RenderSystem.enableDepthTest();
                    }
                }
            }
        """)

        val res = runApiPass(root, api)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")
        val hudOut = hud.readText()
        assertContains(hudOut, "private static void push2D(org.joml.Matrix3x2fStack pose")
        assertContains(hudOut, "pose.pushMatrix();")
        assertContains(hudOut, "pose.translate(x, y);")
        assertContains(hudOut, "pose.scale(scale, scale);")
        assertContains(hudOut, "LegacyGuiQuads.pose4f(graphics.pose())")
        assertContains(hudOut, "LegacyGuiQuads.submitGuiMesh(graphics, b.buildOrThrow(), tex, true)")
        assertContains(hudOut, "LegacyGuiQuads.submitGuiMesh(graphics, b2.buildOrThrow(), dyn, false)")
        // Non-GUI 3D draw(...) with multiple enableDepthTest calls must NOT crash or be touched by LegacyGuiFinish.
        assertContains(worldDraw.readText(), "RenderSystem.enableDepthTest();")

        // Negative guard: non-zero z in direct GUI mesh must fail closed.
        val badRoot = temp.resolve("bad")
        put(badRoot, "gradle.properties", "mod_id=samplemod\n")
        put(badRoot, "src/main/java/sample/BadHud.java", """
            package sample;
            import com.mojang.blaze3d.systems.RenderSystem;
            import com.mojang.blaze3d.vertex.*;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.resources.ResourceLocation;
            public final class BadHud {
                public static void render(GuiGraphics graphics, ResourceLocation tex) {
                    var matrix = graphics.pose().last().pose();
                    RenderSystem.setShaderTexture(0, tex);
                    var b = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
                    b.addVertex(matrix, 0f, 0f, 5f).setUv(0f, 0f);
                    BufferUploader.drawWithShader(b.buildOrThrow());
                }
            }
        """)
        val badRes = runApiPass(badRoot, api)
        assertTrue(badRes.errors.isNotEmpty(), "Non-zero z GUI mesh must fail closed")
    }

    @Test
    fun `private entity renderer helper super render and standalone dispatcher getRenderer render migrate with fail closed guards`(@TempDir temp: Path) {
        val root = temp.resolve("mod")
        val api = temp.resolve("api")
        mapOf(
            "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; public class PoseStack {}",
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
            "net/minecraft/client/renderer/MultiBufferSource.java" to "package net.minecraft.client.renderer; public interface MultiBufferSource { class BufferSource implements MultiBufferSource {} }",
            "net/minecraft/client/renderer/RenderBuffers.java" to "package net.minecraft.client.renderer; public class RenderBuffers { public MultiBufferSource.BufferSource bufferSource() { return new MultiBufferSource.BufferSource(); } }",
            "net/minecraft/client/renderer/entity/EntityRendererProvider.java" to "package net.minecraft.client.renderer.entity; public interface EntityRendererProvider { class Context {} }",
            "net/minecraft/client/renderer/entity/EntityRenderer.java" to """
                package net.minecraft.client.renderer.entity;
                import com.mojang.blaze3d.vertex.PoseStack;
                import net.minecraft.client.renderer.MultiBufferSource;
                import net.minecraft.resources.ResourceLocation;
                import net.minecraft.world.entity.Entity;
                public abstract class EntityRenderer<T extends Entity> {
                    protected EntityRenderer(EntityRendererProvider.Context ctx) {}
                    public void render(T entity, float yaw, float pt, PoseStack pose, MultiBufferSource buf, int light) {}
                    public abstract ResourceLocation getTextureLocation(T entity);
                }
            """,
            "net/minecraft/client/renderer/entity/EntityRenderDispatcher.java" to """
                package net.minecraft.client.renderer.entity;
                import net.minecraft.world.entity.Entity;
                public class EntityRenderDispatcher {
                    @SuppressWarnings("unchecked")
                    public <T extends Entity> EntityRenderer<? super T> getRenderer(T entity) { return null; }
                }
            """,
            "net/minecraft/client/Minecraft.java" to """
                package net.minecraft.client;
                import net.minecraft.client.renderer.RenderBuffers;
                import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
                public class Minecraft {
                    public static Minecraft getInstance() { return new Minecraft(); }
                    public EntityRenderDispatcher getEntityRenderDispatcher() { return new EntityRenderDispatcher(); }
                    public RenderBuffers renderBuffers() { return new RenderBuffers(); }
                }
            """
        ).forEach { (k, v) -> put(api, k, v) }
        put(root, "gradle.properties", "mod_id=samplemod\n")
        val renderer = put(root, "src/main/java/sample/SampleRenderer.java", """
            package sample;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.Entity;
            public class SampleRenderer extends EntityRenderer<Entity> {
                private record Submission(PoseStack pose, MultiBufferSource buffers, int light) {}
                public SampleRenderer(EntityRendererProvider.Context ctx) { super(ctx); }
                @Override
                public void render(Entity entity, float yaw, float pt, PoseStack pose, MultiBufferSource buf, int light) {
                    renderInternal(entity, yaw, pt, new Submission(pose, buf, light));
                }
                public void preUpdate(Entity entity, float yaw, float pt) {
                    renderInternal(entity, yaw, pt, null);
                }
                private void renderInternal(Entity entity, float yaw, float pt, Submission sub) {
                    if (sub == null) return;
                    PoseStack pose = sub.pose();
                    MultiBufferSource buf = sub.buffers();
                    int light = sub.light();
                    super.render(entity, yaw, pt, pose, buf, light);
                }
                @Override
                public ResourceLocation getTextureLocation(Entity entity) { return null; }
            }
        """)
        val replay = put(root, "src/main/java/sample/SampleReplay.java", """
            package sample;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.Minecraft;
            import net.minecraft.world.entity.Entity;
            public final class SampleReplay {
                public static void replay(Entity entity) {
                    var mc = Minecraft.getInstance();
                    var r = mc.getEntityRenderDispatcher().getRenderer(entity);
                    r.render(entity, 0f, 0f, new PoseStack(), mc.renderBuffers().bufferSource(), 0);
                }
            }
        """)

        val res = runApiPass(root, api)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")
        assertContains(renderer.readText(), "super.render(entity, yaw, pt, pose, buf, light);")
        assertContains(replay.readText(), "LegacyEntityDispatcher.renderRenderer(mc.getEntityRenderDispatcher(), entity, 0f, 0f, new PoseStack(), mc.renderBuffers().bufferSource(), 0)")

        // Negative guard: escaping getRenderer() result without immediate single render must fail closed.
        val badRoot = temp.resolve("bad-renderer")
        put(badRoot, "gradle.properties", "mod_id=samplemod\n")
        put(badRoot, "src/main/java/sample/EscapingRenderer.java", """
            package sample;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.world.entity.Entity;
            public final class EscapingRenderer {
                public static EntityRenderer<?> leak(Entity e) {
                    return Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(e);
                }
            }
        """)
        val badRes = runApiPass(badRoot, api)
        assertTrue(badRes.errors.isNotEmpty(), "Escaping getRenderer must fail closed")
    }

    @Test fun `gui terminal positive raise, pure math uniform scale, planar z mesh, and generalized inventory entity migrate with fail-closed guards`(@TempDir temp: Path) {
        val root = temp.resolve("gui-ext")
        val api = temp.resolve("api-gui-ext")
        mapOf(
            "com/mojang/blaze3d/vertex/PoseStack.java" to """
                package com.mojang.blaze3d.vertex;
                import org.joml.Matrix4f;
                import org.joml.Quaternionf;
                public class PoseStack {
                    public static class Pose { public Matrix4f pose() { return new Matrix4f(); } }
                    public void pushPose() {}
                    public void popPose() {}
                    public void translate(double x, double y, double z) {}
                    public void translate(float x, float y, float z) {}
                    public void scale(float x, float y, float z) {}
                    public void mulPose(Matrix4f m) {}
                    public void mulPose(Quaternionf q) {}
                    public Pose last() { return new Pose(); }
                }
            """,
            "com/mojang/blaze3d/vertex/VertexFormat.java" to "package com.mojang.blaze3d.vertex; public class VertexFormat { public enum Mode { QUADS } }",
            "com/mojang/blaze3d/vertex/DefaultVertexFormat.java" to "package com.mojang.blaze3d.vertex; public class DefaultVertexFormat { public static final VertexFormat POSITION_TEX_COLOR = new VertexFormat(); }",
            "com/mojang/blaze3d/vertex/MeshData.java" to "package com.mojang.blaze3d.vertex; public class MeshData {}",
            "com/mojang/blaze3d/vertex/BufferBuilder.java" to """
                package com.mojang.blaze3d.vertex;
                import org.joml.Matrix4f;
                public class BufferBuilder {
                    public BufferBuilder addVertex(Matrix4f m, float x, float y, float z) { return this; }
                    public BufferBuilder setUv(float u, float v) { return this; }
                    public BufferBuilder setColor(int r, int g, int b, int a) { return this; }
                    public MeshData buildOrThrow() { return new MeshData(); }
                }
            """,
            "com/mojang/blaze3d/vertex/Tesselator.java" to """
                package com.mojang.blaze3d.vertex;
                public class Tesselator {
                    public static Tesselator getInstance() { return new Tesselator(); }
                    public BufferBuilder begin(VertexFormat.Mode m, VertexFormat f) { return new BufferBuilder(); }
                }
            """,
            "com/mojang/blaze3d/vertex/BufferUploader.java" to "package com.mojang.blaze3d.vertex; public class BufferUploader { public static void drawWithShader(MeshData m) {} }",
            "com/mojang/blaze3d/systems/RenderSystem.java" to """
                package com.mojang.blaze3d.systems;
                import net.minecraft.resources.ResourceLocation;
                import org.joml.Vector3f;
                public class RenderSystem {
                    public static void setShaderTexture(int unit, ResourceLocation loc) {}
                    public static void setShaderLights(Vector3f a, Vector3f b) {}
                    public static void runAsFancy(Runnable r) { r.run(); }
                }
            """,
            "com/mojang/blaze3d/platform/Lighting.java" to "package com.mojang.blaze3d.platform; public class Lighting { public static void setupFor3DItems() {} }",
            "com/mojang/math/Axis.java" to """
                package com.mojang.math;
                import org.joml.Quaternionf;
                @FunctionalInterface
                public interface Axis {
                    Axis XP = a -> new Quaternionf();
                    Axis YP = a -> new Quaternionf();
                    Axis ZP = a -> new Quaternionf();
                    Quaternionf rotation(float a);
                    default Quaternionf rotationDegrees(float d) { return rotation(d * (float) (Math.PI / 180.0)); }
                }
            """,
            "org/joml/Matrix4f.java" to "package org.joml; public class Matrix4f { public Matrix4f scaling(float x, float y, float z) { return this; } }",
            "org/joml/Vector3f.java" to "package org.joml; public class Vector3f { public Vector3f(float x, float y, float z) {} public Vector3f normalize() { return this; } }",
            "org/joml/Quaternionf.java" to "package org.joml; public class Quaternionf { public Quaternionf mul(Quaternionf o) { return this; } public Quaternionf conjugate() { return this; } }",
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
            "net/minecraft/client/gui/Font.java" to "package net.minecraft.client.gui; public class Font {}",
            "net/minecraft/client/renderer/MultiBufferSource.java" to "package net.minecraft.client.renderer; public interface MultiBufferSource { interface BufferSource extends MultiBufferSource {} }",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/client/gui/GuiGraphics.java" to """
                package net.minecraft.client.gui;
                import com.mojang.blaze3d.vertex.PoseStack;
                import java.util.List;
                import net.minecraft.client.renderer.MultiBufferSource;
                import net.minecraft.world.item.ItemStack;
                public class GuiGraphics {
                    public PoseStack pose() { return new PoseStack(); }
                    public MultiBufferSource.BufferSource bufferSource() { return null; }
                    public void drawCenteredString(Font f, String s, int x, int y, int c) {}
                    public void renderItem(ItemStack s, int x, int y) {}
                    public void renderTooltip(Font f, List<String> lines, int x, int y) {}
                    public void flush() {}
                }
            """,
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity { public void setYRot(float y) {} }",
            "net/minecraft/client/renderer/entity/EntityRenderDispatcher.java" to """
                package net.minecraft.client.renderer.entity;
                import com.mojang.blaze3d.vertex.PoseStack;
                import net.minecraft.client.renderer.MultiBufferSource;
                import net.minecraft.world.entity.Entity;
                import org.joml.Quaternionf;
                public class EntityRenderDispatcher {
                    public void overrideCameraOrientation(Quaternionf q) {}
                    public void setRenderShadow(boolean b) {}
                    public void render(Entity e, double x, double y, double z, float yaw, float pt, PoseStack p, MultiBufferSource buf, int light) {}
                }
            """,
            "net/minecraft/client/Minecraft.java" to """
                package net.minecraft.client;
                import net.minecraft.client.gui.Font;
                import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
                public class Minecraft {
                    public Font font;
                    public static Minecraft getInstance() { return new Minecraft(); }
                    public EntityRenderDispatcher getEntityRenderDispatcher() { return new EntityRenderDispatcher(); }
                }
            """
        ).forEach { (k, v) -> put(api, k, v) }
        put(root, "gradle.properties", "mod_id=samplemod\n")
        val screen = put(root, "src/main/java/sample/SampleGui.java", """
            package sample;
            import com.mojang.blaze3d.platform.Lighting;
            import com.mojang.blaze3d.systems.RenderSystem;
            import com.mojang.blaze3d.vertex.*;
            import com.mojang.math.Axis;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.renderer.MultiBufferSource;
            import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.Entity;
            import org.joml.Matrix4f;
            import org.joml.Quaternionf;
            import org.joml.Vector3f;
            public final class SampleGui {
                public static void banner(GuiGraphics g, boolean over, float hue) {
                    g.drawCenteredString(Minecraft.getInstance().font, "PLAY", 0, 0, 0xFFFFFF);
                    if (over) {
                        g.pose().pushPose();
                        g.pose().translate(100, 50, 150);
                        g.pose().scale(3 + (float) Math.sin(hue * Math.PI) * 0.4F, 3 + (float) Math.sin(hue * Math.PI) * 0.4F, 3 + (float) Math.sin(hue * Math.PI) * 0.4F);
                        g.pose().mulPose(Axis.ZP.rotationDegrees((float) Math.sin(hue * Math.PI) * 10));
                        g.drawCenteredString(Minecraft.getInstance().font, "DONE", 0, 0, 0xFFFFFF);
                        g.pose().popPose();
                    }
                }
                public static void blitPlane(GuiGraphics g, ResourceLocation tex, int x0, int x1, int y0, int y1, int zLevel) {
                    RenderSystem.setShaderTexture(0, tex);
                    Matrix4f m = g.pose().last().pose();
                    BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
                    bb.addVertex(m, (float) x0, (float) y0, (float) zLevel).setUv(0f, 0f).setColor(255, 255, 255, 255);
                    bb.addVertex(m, (float) x0, (float) y1, (float) zLevel).setUv(0f, 1f).setColor(255, 255, 255, 255);
                    bb.addVertex(m, (float) x1, (float) y1, (float) zLevel).setUv(1f, 1f).setColor(255, 255, 255, 255);
                    bb.addVertex(m, (float) x1, (float) y0, (float) zLevel).setUv(1f, 0f).setColor(255, 255, 255, 255);
                    BufferUploader.drawWithShader(bb.buildOrThrow());
                }
                public static void previewEntity(GuiGraphics g, MultiBufferSource buf, int px, int py, float scale, Entity entity) {
                    g.pose().pushPose();
                    g.pose().translate(px, py, 50.0D);
                    g.pose().mulPose((new Matrix4f()).scaling(scale, scale, -scale));
                    Quaternionf q = Axis.ZP.rotationDegrees(180F);
                    Quaternionf cam = Axis.XP.rotationDegrees(10F);
                    q.mul(cam);
                    g.pose().mulPose(q);
                    Vector3f l0 = new Vector3f(1, -1, -1).normalize();
                    Vector3f l1 = new Vector3f(-1, 1, 1).normalize();
                    RenderSystem.setShaderLights(l0, l1);
                    EntityRenderDispatcher d = Minecraft.getInstance().getEntityRenderDispatcher();
                    cam.conjugate();
                    d.overrideCameraOrientation(cam);
                    d.setRenderShadow(false);
                    RenderSystem.runAsFancy(() -> d.render(entity, 0.0D, 0.0D, 0.0D, 0.0F, 1.0F, g.pose(), buf, 240));
                    d.setRenderShadow(true);
                    entity.setYRot(0);
                    g.flush();
                    g.pose().popPose();
                    Lighting.setupFor3DItems();
                }
                public static void recipeItems(GuiGraphics g, net.minecraft.world.item.ItemStack[] inputs, net.minecraft.world.item.ItemStack out, float scale, int k, int l) {
                    for (int i = 0; i < inputs.length; i++) {
                        g.pose().pushPose();
                        g.pose().translate(k, l, 32.0F);
                        g.pose().translate(i * 20, 0, 0);
                        g.pose().scale(scale, scale, scale);
                        g.renderItem(inputs[i], 0, 0);
                        g.pose().popPose();
                    }
                    g.pose().pushPose();
                    g.pose().translate(k, l, 32.0F);
                    float fin = scale * 1.5F;
                    g.pose().scale(fin, fin, fin);
                    g.pose().translate(0.0F, 0.0F, 100.0F);
                    g.renderItem(out, 0, 0);
                    g.pose().popPose();
                }
                private static void drawBody(GuiGraphics g) { g.drawCenteredString(Minecraft.getInstance().font, "BODY", 0, 0, 0xFFFFFF); }
                public static void withTerminalTooltip(GuiGraphics g, java.util.List<String> tip, int x, int y) {
                    drawBody(g);
                    if (tip != null) {
                        g.pose().pushPose();
                        g.pose().translate(0, 0, 550);
                        g.renderTooltip(Minecraft.getInstance().font, tip, x, y);
                        g.pose().popPose();
                    }
                }
            }
        """)
        val res = runApiPass(root, api)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")
        val out = screen.readText()
        assertContains(out, "g.pose().translate(100, 50);")
        assertContains(out, "g.pose().translate(k, l);")
        assertContains(out, "g.pose().scale(fin, fin);")
        assertContains(out, "g.pose().translate(0, 0);")
        assertContains(out, "LegacyGuiQuads.submitGuiMesh(g, bb.buildOrThrow(), tex, false)")
        assertContains(out, "LegacyGuiQuads.renderEntityInInventory(g, (float) px, (float) py, (float) scale, q, cam, entity)")
        assertContains(out, "entity.setYRot(0);")

        // Negative guard: non-terminal positive-z raise (followed by another GUI draw) must fail closed.
        val badRoot = temp.resolve("gui-nonterminal")
        put(badRoot, "gradle.properties", "mod_id=samplemod\n")
        put(badRoot, "src/main/java/sample/NonTerminalRaise.java", """
            package sample;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.GuiGraphics;
            public final class NonTerminalRaise {
                public static void draw(GuiGraphics g) {
                    g.pose().pushPose();
                    g.pose().translate(10, 10, 150);
                    g.drawCenteredString(Minecraft.getInstance().font, "A", 0, 0, 0xFFFFFF);
                    g.pose().popPose();
                    g.drawCenteredString(Minecraft.getInstance().font, "B", 0, 0, 0xFFFFFF);
                }
            }
        """)
        val badRes = runApiPass(badRoot, api)
        assertTrue(badRes.errors.any { "raises GUI geometry" in it }, "Non-terminal positive-z raise must fail closed: ${badRes.errors}")

        // Negative guard: standalone positive-z raise with no preceding GUI draw in the method must fail closed.
        val orphanRoot = temp.resolve("gui-orphan-raise")
        put(orphanRoot, "gradle.properties", "mod_id=samplemod\n")
        put(orphanRoot, "src/main/java/sample/OrphanRaise.java", """
            package sample;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.GuiGraphics;
            public final class OrphanRaise {
                public static void draw(GuiGraphics g) {
                    g.pose().pushPose();
                    g.pose().translate(10, 10, 150);
                    g.drawCenteredString(Minecraft.getInstance().font, "A", 0, 0, 0xFFFFFF);
                    g.pose().popPose();
                }
            }
        """)
        val orphanRes = runApiPass(orphanRoot, api)
        assertTrue(orphanRes.errors.any { "raises GUI geometry" in it }, "Standalone positive-z raise without preceding draws must fail closed: ${orphanRes.errors}")

        // Negative guard: raised item followed by a flat GUI draw in the same method must fail closed.
        val raisedItemBeforeFlatRoot = temp.resolve("gui-raised-item-before-flat")
        put(raisedItemBeforeFlatRoot, "gradle.properties", "mod_id=samplemod\n")
        put(raisedItemBeforeFlatRoot, "src/main/java/sample/RaisedItemBeforeFlat.java", """
            package sample;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.world.item.ItemStack;
            public final class RaisedItemBeforeFlat {
                public static void draw(GuiGraphics g, ItemStack stack) {
                    g.pose().pushPose();
                    g.pose().translate(0, 0, 100.0F);
                    g.renderItem(stack, 0, 0);
                    g.pose().popPose();
                    g.drawCenteredString(Minecraft.getInstance().font, "AFTER", 0, 0, 0xFFFFFF);
                }
            }
        """)
        val raisedItemBeforeFlatRes = runApiPass(raisedItemBeforeFlatRoot, api)
        assertTrue(raisedItemBeforeFlatRes.errors.any { "raises GUI geometry" in it }, "Raised item followed by flat draw must fail closed: ${raisedItemBeforeFlatRes.errors}")
    }

    @Test fun `BookModel, BlockEntityRenderer bakeLayer, billboard cameraOrientation, HumanoidModel pose mixin, and Codec unit ItemStack migrate with fail-closed guards`(@TempDir temp: Path) {
        val root = temp.resolve("client-ext")
        val api = temp.resolve("api-client-ext")
        mapOf(
            "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; import org.joml.Quaternionf; public class PoseStack { public void mulPose(Quaternionf q) {} }",
            "com/mojang/blaze3d/vertex/VertexConsumer.java" to "package com.mojang.blaze3d.vertex; public interface VertexConsumer {}",
            "org/joml/Quaternionf.java" to "package org.joml; public class Quaternionf {}",
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
            "net/minecraft/client/renderer/RenderType.java" to "package net.minecraft.client.renderer; public class RenderType {}",
            "net/minecraft/client/model/geom/ModelPart.java" to "package net.minecraft.client.model.geom; public class ModelPart { public float xRot; }",
            "net/minecraft/client/model/geom/ModelLayerLocation.java" to "package net.minecraft.client.model.geom; public class ModelLayerLocation {}",
            "net/minecraft/client/model/geom/ModelLayers.java" to "package net.minecraft.client.model.geom; public class ModelLayers { public static final ModelLayerLocation BOOK = new ModelLayerLocation(); }",
            "net/minecraft/client/model/Model.java" to "package net.minecraft.client.model; import java.util.function.Function; import net.minecraft.resources.ResourceLocation; import net.minecraft.client.renderer.RenderType; public abstract class Model { public Model(Function<ResourceLocation, RenderType> fn) {} }",
            "net/minecraft/client/model/BookModel.java" to "package net.minecraft.client.model; import com.mojang.blaze3d.vertex.*; import net.minecraft.client.model.geom.ModelPart; public class BookModel { public BookModel(ModelPart p) {} public void setupAnim(float a, float b, float c, float d) {} public void render(PoseStack p, VertexConsumer vc, int light, int ov, int col) {} }",
            "net/minecraft/client/model/HumanoidModel.java" to "package net.minecraft.client.model; import net.minecraft.client.model.geom.ModelPart; import net.minecraft.world.entity.LivingEntity; public class HumanoidModel<T extends LivingEntity> extends Model { public ModelPart rightArm; public ModelPart leftArm; public HumanoidModel() { super(null); } private void poseRightArm(T entity) {} public void setupAnim(T entity, float a, float b, float c, float d, float e) {} }",
            "net/minecraft/client/renderer/blockentity/BlockEntityRendererProvider.java" to "package net.minecraft.client.renderer.blockentity; import net.minecraft.client.model.geom.*; public interface BlockEntityRendererProvider<T> { class Context { public ModelPart bakeLayer(ModelLayerLocation loc) { return null; } } }",
            "net/minecraft/client/renderer/entity/EntityRenderDispatcher.java" to "package net.minecraft.client.renderer.entity; import org.joml.Quaternionf; public class EntityRenderDispatcher { public Quaternionf cameraOrientation() { return new Quaternionf(); } }",
            "net/minecraft/client/Minecraft.java" to "package net.minecraft.client; import net.minecraft.client.renderer.entity.EntityRenderDispatcher; public class Minecraft { public static Minecraft getInstance() { return new Minecraft(); } public EntityRenderDispatcher getEntityRenderDispatcher() { return new EntityRenderDispatcher(); } }",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity {}",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
            "net/minecraft/world/item/Items.java" to "package net.minecraft.world.item; public class Items { public static final Item BARRIER = new Item(); }",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack { public ItemStack(Item i) {} }",
            "com/mojang/serialization/Codec.java" to "package com.mojang.serialization; import java.util.function.Supplier; public interface Codec<A> { static <A> Codec<A> unit(A val) { return null; } static <A> Codec<A> unit(Supplier<A> sup) { return null; } }",
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; }",
            "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); }",
            "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method() default {}; At[] at() default {}; boolean cancellable() default false; }",
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo { public void cancel() {} }"
        ).forEach { (k, v) -> put(api, k, v) }
        put(root, "gradle.properties", "mod_id=samplemod\n")
        val bookFile = put(root, "src/main/java/sample/SampleBook.java", """
            package sample;
            import com.mojang.blaze3d.vertex.*;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.model.BookModel;
            import net.minecraft.client.model.geom.ModelLayers;
            import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
            import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
            public final class SampleBook {
                private final BookModel book;
                public SampleBook(BlockEntityRendererProvider.Context ctx) {
                    this.book = new BookModel(ctx.bakeLayer(ModelLayers.BOOK));
                }
                public void draw(PoseStack pose, VertexConsumer vc) {
                    EntityRenderDispatcher erm = Minecraft.getInstance().getEntityRenderDispatcher();
                    pose.mulPose(erm.cameraOrientation());
                    book.setupAnim(0.0F, 0.1F, 0.9F, 1.2F);
                    book.render(pose, vc, 15, 0, -1);
                }
            }
        """)
        val eventFile = put(root, "src/main/java/sample/SampleArmEvent.java", """
            package sample;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.world.entity.LivingEntity;
            public final class SampleArmEvent {
                private final LivingEntity entity;
                private final HumanoidModel model;
                public SampleArmEvent(LivingEntity entity, HumanoidModel model) { this.entity = entity; this.model = model; }
                public HumanoidModel getModel() { return model; }
            }
        """)
        val mixinFile = put(root, "src/main/java/sample/SampleHumanoidMixin.java", """
            package sample;
            import java.util.function.Function;
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.client.model.Model;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(HumanoidModel.class)
            public abstract class SampleHumanoidMixin extends Model {
                public SampleHumanoidMixin(Function<ResourceLocation, RenderType> fn) { super(fn); }
                @Inject(method = "poseRightArm", at = @At("HEAD"), cancellable = true)
                private void onPoseRight(LivingEntity entity, CallbackInfo ci) {
                    SampleArmEvent ev = new SampleArmEvent(entity, (HumanoidModel) ((Model) this));
                    ev.getModel().rightArm.xRot = 1.0F;
                }
            }
        """)
        val codecFile = put(root, "src/main/java/sample/SampleCodec.java", """
            package sample;
            import com.mojang.serialization.Codec;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Items;
            public final class SampleCodec {
                public static final Codec<ItemStack> FALLBACK = Codec.unit(new ItemStack(Items.BARRIER));
            }
        """)
        val res = runApiPass(root, api)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")
        val bookOut = bookFile.readText()
        assertContains(bookOut, "net.minecraft.client.model.object.book.BookModel")
        assertContains(bookOut, "BookModel.State.forAnimation(0.0F, 0.1F, 0.9F, 1.2F)")
        assertContains(bookOut, "book.renderToBuffer(pose, vc, 15, 0, -1)")
        assertContains(bookOut, "net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera().rotation()")
        val eventOut = eventFile.readText()
        assertContains(eventOut, "import net.minecraft.client.model.HumanoidModel;")
        val mixinOut = mixinFile.readText()
        assertContains(mixinOut, "HumanoidRenderState modporterState")
        assertContains(mixinOut, "LegacyArmorWearer.WEARER")
        assertContains(mixinOut, "super(arg0, arg1);")
        val codecOut = codecFile.readText()
        assertContains(codecOut, "Codec.unit(() -> new ItemStack(Items.BARRIER))")
    }

    @Test fun `moddev module without AT provisions default accesstransformer and declares it in mods toml`(@TempDir temp: Path) {
        val modRoot = temp.resolve("moddev-at")
        put(modRoot, "build.gradle", "plugins { id 'net.neoforged.moddev' version '2.0.148' }\nneoForge { version = '26.1.2.126' }\n")
        val toml = put(modRoot, "src/main/templates/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\n#[[accessTransformers]]\n#file=\"META-INF/accesstransformer.cfg\"\n")
        val widenings = Neo2612AccessWidenings()
        widenings.record(modRoot, Neo2612AccessWidenings.Entry("public net.minecraft.world.entity.player.Inventory selected", "Inventory.selected narrowed in 26.1.2"))
        val res = Neo2612AccessTransformerPass(widenings = widenings).apply(modRoot)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")
        val atFile = modRoot.resolve("src/main/resources/META-INF/accesstransformer.cfg")
        assertTrue(atFile.exists(), "Default AT file should be provisioned")
        assertContains(atFile.readText(), "public net.minecraft.world.entity.player.Inventory selected")
        assertContains(toml.readText(), "\n[[accessTransformers]]\nfile=\"META-INF/accesstransformer.cfg\"")
    }

    @Test fun `cauldron dispatcher, float provider, item sub-predicates, server level init mixin, unbreakable, holder, tag manager, and block tint class literal migrate cleanly`(@TempDir temp: Path) {
        val root = temp.resolve("data-tags")
        val api = temp.resolve("api-data-tags")
        mapOf(
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
            "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
            "net/minecraft/core/Holder.java" to "package net.minecraft.core; public interface Holder<T> {}",
            "net/minecraft/core/Registry.java" to "package net.minecraft.core; public interface Registry<T> {}",
            "net/minecraft/core/RegistryAccess.java" to "package net.minecraft.core; public interface RegistryAccess {}",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/InteractionResult.java" to "package net.minecraft.world; public enum InteractionResult { SUCCESS, CONSUME, PASS, FAIL }",
            "net/minecraft/world/InteractionResultHolder.java" to """
                package net.minecraft.world;
                public class InteractionResultHolder<T> {
                    public InteractionResult getResult() { return null; }
                    public T getObject() { return null; }
                    public static <T> InteractionResultHolder<T> success(T o) { return null; }
                    public static <T> InteractionResultHolder<T> fail(T o) { return null; }
                }
            """,
            "net/minecraft/core/component/DataComponentType.java" to "package net.minecraft.core.component; public interface DataComponentType<T> {}",
            "net/minecraft/core/component/DataComponents.java" to "package net.minecraft.core.component; import net.minecraft.world.item.component.Unbreakable; public class DataComponents { public static final DataComponentType<Unbreakable> UNBREAKABLE = null; }",
            "net/minecraft/world/item/component/Unbreakable.java" to "package net.minecraft.world.item.component; public record Unbreakable(boolean showInTooltip) { public Unbreakable withTooltip(boolean b) { return new Unbreakable(b); } }",
            "net/minecraft/core/cauldron/CauldronInteraction.java" to """
                package net.minecraft.core.cauldron;
                import java.util.Map;
                import net.minecraft.world.item.Item;
                public interface CauldronInteraction {
                    record InteractionMap(String name, Map<Item, CauldronInteraction> map) {}
                }
            """,
            "net/minecraft/util/valueproviders/FloatProviderType.java" to "package net.minecraft.util.valueproviders; public interface FloatProviderType<P> {}",
            "net/minecraft/advancements/criterion/ItemSubPredicates.java" to "package net.minecraft.advancements.criterion; public class ItemSubPredicates { public static final Object DAMAGE = null; }",
            "net/minecraft/advancements/criterion/ItemDamagePredicate.java" to "package net.minecraft.advancements.criterion; public class ItemDamagePredicate { public static ItemDamagePredicate durability(Object d) { return null; } }",
            "net/minecraft/advancements/criterion/ItemPredicate.java" to "package net.minecraft.advancements.criterion; public class ItemPredicate { public static class Builder { public Builder withSubPredicate(Object t, Object p) { return this; } } }",
            "net/minecraft/world/level/BlockAndTintGetter.java" to "package net.minecraft.world.level; public interface BlockAndTintGetter {}",
            "net/minecraft/world/entity/projectile/ThrownEnderpearl.java" to "package net.minecraft.world.entity.projectile; public class ThrownEnderpearl {}",
            "net/minecraft/world/entity/projectile/WitherSkull.java" to "package net.minecraft.world.entity.projectile; public class WitherSkull {}",
            "net/minecraft/server/MinecraftServer.java" to "package net.minecraft.server; public class MinecraftServer {}",
            "net/minecraft/server/ReloadableServerResources.java" to "package net.minecraft.server; public class ReloadableServerResources {}",
            "net/minecraft/server/level/ServerLevel.java" to "package net.minecraft.server.level; public class ServerLevel {}",
            "net/minecraft/server/level/progress/ChunkProgressListener.java" to "package net.minecraft.server.level.progress; public interface ChunkProgressListener {}",
            "net/minecraft/world/RandomSequences.java" to "package net.minecraft.world; public class RandomSequences {}",
            "net/minecraft/tags/TagManager.java" to """
                package net.minecraft.tags;
                import java.util.*;
                import net.minecraft.core.*;
                import net.minecraft.resources.*;
                public class TagManager {
                    public record LoadResult<T>(ResourceKey<? extends Registry<T>> key, Map<ResourceLocation, Collection<Holder<T>>> tags) {}
                    public List<LoadResult<?>> getResult() { return List.of(); }
                }
            """,
            "net/minecraft/tags/TagNetworkSerialization.java" to """
                package net.minecraft.tags;
                import java.util.List;
                import net.minecraft.core.*;
                import net.minecraft.resources.ResourceKey;
                public class TagNetworkSerialization {
                    public static class NetworkPayload {}
                    public interface TagOutput<T> { void accept(Object k, List<Holder<T>> h); }
                }
            """,
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value() default {}; }",
            "org/spongepowered/asm/mixin/Shadow.java" to "package org.spongepowered.asm.mixin; public @interface Shadow {}",
            "org/spongepowered/asm/mixin/Final.java" to "package org.spongepowered.asm.mixin; public @interface Final {}",
            "org/spongepowered/asm/mixin/gen/Accessor.java" to "package org.spongepowered.asm.mixin.gen; public @interface Accessor { String value() default \"\"; }",
            "org/spongepowered/asm/mixin/gen/Invoker.java" to "package org.spongepowered.asm.mixin.gen; public @interface Invoker { String value() default \"\"; }",
            "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); String target() default \"\"; }",
            "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method() default {}; At[] at() default {}; }",
            "org/spongepowered/asm/mixin/injection/ModifyArg.java" to "package org.spongepowered.asm.mixin.injection; public @interface ModifyArg { String[] method() default {}; At at(); }",
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo {}"
        ).forEach { (k, v) -> put(api, k, v) }
        put(root, "gradle.properties", "mod_id=samplemod\n")
        val cauldronFile = put(root, "src/main/java/sample/SampleCauldron.java", """
            package sample;
            import net.minecraft.core.cauldron.CauldronInteraction;
            import net.minecraft.world.item.Item;
            public final class SampleCauldron {
                public static CauldronInteraction put(CauldronInteraction.InteractionMap map, Item item, CauldronInteraction fn) {
                    return map.map().put(item, fn);
                }
            }
        """)
        val predFile = put(root, "src/main/java/sample/SamplePreds.java", """
            package sample;
            import net.minecraft.advancements.criterion.ItemDamagePredicate;
            import net.minecraft.advancements.criterion.ItemPredicate;
            import net.minecraft.advancements.criterion.ItemSubPredicates;
            import net.minecraft.util.valueproviders.FloatProviderType;
            import net.minecraft.world.entity.projectile.ThrownEnderpearl;
            import net.minecraft.world.entity.projectile.WitherSkull;
            import net.minecraft.world.level.BlockAndTintGetter;
            public final class SamplePreds {
                public static final Class<?> TINT = BlockAndTintGetter.class;
                public static final Class<?> PEARL = ThrownEnderpearl.class;
                public static final Class<?> SKULL = WitherSkull.class;
                public static FloatProviderType<?> fp(FloatProviderType<?> t) { return t; }
                public static ItemPredicate.Builder dmg(ItemPredicate.Builder b, Object d) {
                    return b.withSubPredicate(ItemSubPredicates.DAMAGE, ItemDamagePredicate.durability(d));
                }
            }
        """)
        val unbrkFile = put(root, "src/main/java/sample/SampleUnbreakable.java", """
            package sample;
            import net.minecraft.core.component.DataComponentType;
            import net.minecraft.core.component.DataComponents;
            import net.minecraft.world.item.component.Unbreakable;
            public final class SampleUnbreakable {
                static <T> T _get(DataComponentType<T> t) { return null; }
                static <T> void _with(DataComponentType<T> t, T v) {}
                public static Unbreakable get() { return _get(DataComponents.UNBREAKABLE); }
                public static void put(Unbreakable u) { _with(DataComponents.UNBREAKABLE, u); }
                public static Unbreakable of(boolean s) { return new Unbreakable(s).withTooltip(s); }
            }
        """)
        val holderFile = put(root, "src/main/java/sample/SampleHolder.java", """
            package sample;
            import net.minecraft.world.InteractionResult;
            import net.minecraft.world.InteractionResultHolder;
            public final class SampleHolder {
                public static InteractionResult res(InteractionResultHolder<?> h) { return h.getResult(); }
                public static <T> InteractionResultHolder<T> ok(T v) { return InteractionResultHolder.success(v); }
            }
        """)
        val serverLevelMixin = put(root, "src/main/java/sample/SampleServerLevelMixin.java", """
            package sample;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.server.level.progress.ChunkProgressListener;
            import net.minecraft.world.RandomSequences;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(ServerLevel.class)
            public class SampleServerLevelMixin {
                @Inject(method = "<init>", at = @At("TAIL"))
                public void onInit(MinecraftServer a, Object b, Object c, Object d, Object e, Object f, ChunkProgressListener g, boolean h, long i, Object j, boolean k, RandomSequences l, CallbackInfo ci) {
                    int x = 1;
                }
            }
        """)
        val accessReloadable = put(root, "src/main/java/sample/AccessReloadable.java", """
            package sample;
            import net.minecraft.server.ReloadableServerResources;
            import net.minecraft.tags.TagManager;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            @Mixin(ReloadableServerResources.class)
            public interface AccessReloadable {
                @Accessor("tagManager")
                TagManager getTagManager();
            }
        """)
        val accessTagMgr = put(root, "src/main/java/sample/AccessTagMgr.java", """
            package sample;
            import net.minecraft.core.RegistryAccess;
            import net.minecraft.tags.TagManager;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            @Mixin(TagManager.class)
            public interface AccessTagMgr {
                @Accessor("registryAccess")
                RegistryAccess getRegAccess();
            }
        """)
        val accessNetTags = put(root, "src/main/java/sample/AccessNetTags.java", """
            package sample;
            import net.minecraft.core.Registry;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.tags.TagNetworkSerialization;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Invoker;
            @Mixin(TagNetworkSerialization.class)
            public interface AccessNetTags {
                @Invoker("deserializeTagsFromNetwork")
                static <T> void callDeser(ResourceKey<? extends Registry<T>> k, Registry<T> r, TagNetworkSerialization.NetworkPayload p, TagNetworkSerialization.TagOutput<T> o) {}
            }
        """)
        val tagUser = put(root, "src/main/java/sample/TagUser.java", """
            package sample;
            import net.minecraft.core.RegistryAccess;
            import net.minecraft.tags.TagManager;
            import java.util.List;
            public final class TagUser {
                public static RegistryAccess reg(TagManager tm) { return ((AccessTagMgr) tm).getRegAccess(); }
                public static List<TagManager.LoadResult<?>> list(TagManager tm) { return tm.getResult(); }
            }
        """)
        val res = runApiPass(root, api)
        assertTrue(res.errors.isEmpty(), "Unexpected errors: ${res.errors}")
        assertContains(cauldronFile.readText(), "CauldronInteraction.Dispatcher map")
        assertContains(cauldronFile.readText(), "LegacyCauldronDispatcherAccessor")
        val predOut = predFile.readText()
        assertContains(predOut, "net.minecraft.world.level.BlockAndLightGetter")
        assertContains(predOut, "net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl")
        assertContains(predOut, "net.minecraft.world.entity.projectile.hurtingprojectile.WitherSkull")
        assertContains(predOut, "com.mojang.serialization.MapCodec<? extends net.minecraft.util.valueproviders.FloatProvider>")
        assertContains(predOut, "LegacyItemPredicates.withSubPredicate(b, DataComponentPredicates.DAMAGE, DamagePredicate.durability(d))")
        val unbrkOut = unbrkFile.readText()
        assertContains(unbrkOut, "LegacyUnbreakable.fromUnit(_get(DataComponents.UNBREAKABLE))")
        assertContains(unbrkOut, "_with(DataComponents.UNBREAKABLE, com.modporter.generated.samplemod.v2612.compat.LegacyUnbreakable.toUnit(u))")
        assertContains(holderFile.readText(), "LegacyInteractionResultHolder")
        val slOut = serverLevelMixin.readText()
        assertFalse("ChunkProgressListener" in slOut, slOut)
        assertFalse("RandomSequences" in slOut, slOut)
        assertFalse("@Mixin" in accessReloadable.readText(), accessReloadable.readText())
        assertContains(accessReloadable.readText(), "LegacyTagManager getTagManager();")
        assertFalse("@Mixin" in accessTagMgr.readText(), accessTagMgr.readText())
        assertContains(accessNetTags.readText(), "LegacyTagManager.deserializeTagsFromNetwork(k, r, p, o);")
        assertContains(tagUser.readText(), "tm.modporter\$registryAccess()")
        assertContains(tagUser.readText(), "List<LegacyTagManager.LoadResult<?>>")
        val legacyTagMgrText = root.resolve("src/main/java/com/modporter/generated/samplemod/v2612/compat/LegacyTagManager.java").readText()
        assertContains(legacyTagMgrText, "pending.contents().forEach")
        assertContains(legacyTagMgrText, "if (!named.isBound())")
        assertContains(legacyTagMgrText, "if (this.reloadHooksRan)")
        assertFalse("pending.lookup().listTags()" in legacyTagMgrText, legacyTagMgrText)
        val reloadableMixinText = root.resolve("src/main/java/com/modporter/generated/samplemod/v2612/mixin/LegacyReloadableServerResourcesTagsMixin.java").readText()
        assertTrue(reloadableMixinText.split("runReloadHooks()").size - 1 >= 2, reloadableMixinText)

        // Negative guard: ServerLevel <init> mixin reading removed ChunkProgressListener must fail closed.
        val badRoot = temp.resolve("bad-server-level")
        put(badRoot, "gradle.properties", "mod_id=samplemod\n")
        put(badRoot, "src/main/java/sample/BadServerLevelMixin.java", """
            package sample;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.server.level.progress.ChunkProgressListener;
            import net.minecraft.world.RandomSequences;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(ServerLevel.class)
            public class BadServerLevelMixin {
                @Inject(method = "<init>", at = @At("TAIL"))
                public void onInit(MinecraftServer a, Object b, Object c, Object d, Object e, Object f, ChunkProgressListener g, boolean h, long i, Object j, boolean k, RandomSequences l, CallbackInfo ci) {
                    Object used = g;
                }
            }
        """)
        val badRes = runApiPass(badRoot, api)
        assertTrue(badRes.errors.any { "reads removed ChunkProgressListener" in it }, "Reading removed ChunkProgressListener must fail closed: ${badRes.errors}")
    }

    @Test fun `recipe byKey get value through non-overridden protected helper migrates and overridden subclass fails closed`(@TempDir temp: Path) {
        val api = temp.resolve("api-recipe-book")
        mapOf(
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation {}",
            "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
            "net/minecraft/core/Registry.java" to "package net.minecraft.core; public interface Registry<T> {}",
            "net/minecraft/core/registries/Registries.java" to "package net.minecraft.core.registries; import net.minecraft.core.Registry; import net.minecraft.resources.ResourceKey; import net.minecraft.world.item.Item; public class Registries { public static final ResourceKey<Registry<Item>> ITEM = null; }",
            "net/neoforged/neoforge/registries/DeferredRegister.java" to "package net.neoforged.neoforge.registries; import net.minecraft.core.Registry; import net.minecraft.resources.ResourceKey; public class DeferredRegister<T> { public static <T> DeferredRegister<T> create(ResourceKey<? extends Registry<T>> k, String id) { return null; } }",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
            "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public interface HolderLookup { interface Provider {} }",
            "net/minecraft/core/RegistryAccess.java" to "package net.minecraft.core; public interface RegistryAccess extends HolderLookup.Provider {}",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; public class ItemStack {}",
            "net/minecraft/world/item/crafting/Recipe.java" to "package net.minecraft.world.item.crafting; import net.minecraft.core.HolderLookup; import net.minecraft.world.item.ItemStack; public interface Recipe<T> { ItemStack getResultItem(HolderLookup.Provider reg); }",
            "net/minecraft/world/item/crafting/RecipeHolder.java" to "package net.minecraft.world.item.crafting; public record RecipeHolder<T extends Recipe<?>>(net.minecraft.resources.ResourceLocation id, T value) {}",
            "net/minecraft/world/item/crafting/RecipeManager.java" to "package net.minecraft.world.item.crafting; import java.util.Optional; import net.minecraft.resources.ResourceLocation; public class RecipeManager { public Optional<RecipeHolder<?>> byKey(ResourceLocation id) { return Optional.empty(); } }",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; import net.minecraft.core.RegistryAccess; import net.minecraft.world.item.crafting.RecipeManager; public class Level { public RecipeManager getRecipeManager() { return null; } public RegistryAccess registryAccess() { return null; } }",
            "net/minecraft/client/Minecraft.java" to "package net.minecraft.client; import net.minecraft.world.level.Level; public class Minecraft { public Level level; public static Minecraft getInstance() { return null; } }"
        ).forEach { (k, v) -> put(api, k, v) }

        val regSource = """
            package sample;
            import net.minecraft.core.registries.Registries;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class Regs { public static final DeferredRegister<net.minecraft.world.item.Item> ITEMS = DeferredRegister.create(Registries.ITEM, "samplemod"); }
        """
        val okRoot = temp.resolve("recipe-non-override")
        put(okRoot, "gradle.properties", "mod_id=samplemod\n")
        put(okRoot, "src/main/java/sample/Regs.java", regSource)
        val baseSrc = """
            package sample;
            import net.minecraft.client.Minecraft;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Recipe;
            import net.minecraft.world.item.crafting.RecipeManager;
            public abstract class BaseGuide {
                private Recipe getByName(ResourceLocation id) {
                    RecipeManager mgr = Minecraft.getInstance().level.getRecipeManager();
                    if (mgr.byKey(id).isPresent()) {
                        return mgr.byKey(id).get().value();
                    }
                    return null;
                }
                public void show(ResourceLocation id) {
                    Recipe r = getByName(id);
                    if (r != null) renderRecipe(r);
                }
                protected void renderRecipe(Recipe recipe) {
                    ItemStack out = recipe.getResultItem(Minecraft.getInstance().level.registryAccess());
                }
            }
        """
        val baseFile = put(okRoot, "src/main/java/sample/BaseGuide.java", baseSrc)
        put(okRoot, "src/main/java/sample/SubGuide.java", """
            package sample;
            public class SubGuide extends BaseGuide {
                public String title() { return "Sub"; }
            }
        """)
        val okRes = runApiPass(okRoot, api)
        assertTrue(okRes.errors.isEmpty(), "Non-overriding subclass should pass: ${okRes.errors}")
        assertContains(baseFile.readText(), "LegacyRecipeResults.getResultItemInLevel(recipe, Minecraft.getInstance().level)")

        val badRoot = temp.resolve("recipe-override")
        put(badRoot, "gradle.properties", "mod_id=samplemod\n")
        put(badRoot, "src/main/java/sample/Regs.java", regSource)
        put(badRoot, "src/main/java/sample/BaseGuide.java", baseSrc)
        put(badRoot, "src/main/java/sample/OverridingSubGuide.java", """
            package sample;
            import net.minecraft.world.item.crafting.Recipe;
            public class OverridingSubGuide extends BaseGuide {
                @Override protected void renderRecipe(Recipe recipe) {}
            }
        """)
        val badRes = runApiPass(badRoot, api)
        assertTrue(badRes.errors.any { "may be overridden by a project subclass" in it }, "Overriding subclass must fail closed: ${badRes.errors}")
    }

    @Test fun `client extras migrate tooltip color, mob effect textures, post chain, textures, metadata serializer, level reader, mixins, and stage delegation with fail closed guard`(@TempDir temp: Path) {
        val api = temp.resolve("api-client-extras")
        mapOf(
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public static ResourceLocation parse(String s) { return null; } }",
            "net/minecraft/resources/ResourceKey.java" to "package net.minecraft.resources; public class ResourceKey<T> {}",
            "net/minecraft/core/Registry.java" to "package net.minecraft.core; public interface Registry<T> {}",
            "net/minecraft/core/Holder.java" to "package net.minecraft.core; public interface Holder<T> { T value(); }",
            "net/minecraft/core/registries/Registries.java" to "package net.minecraft.core.registries; import net.minecraft.core.Registry; import net.minecraft.resources.ResourceKey; import net.minecraft.world.item.Item; public class Registries { public static final ResourceKey<Registry<Item>> ITEM = null; }",
            "net/neoforged/neoforge/registries/DeferredRegister.java" to "package net.neoforged.neoforge.registries; import net.minecraft.core.Registry; import net.minecraft.resources.ResourceKey; public class DeferredRegister<T> { public static <T> DeferredRegister<T> create(ResourceKey<? extends Registry<T>> k, String id) { return null; } }",
            "net/neoforged/bus/api/SubscribeEvent.java" to "package net.neoforged.bus.api; public @interface SubscribeEvent {}",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item {}",
            "net/minecraft/world/item/ItemDisplayContext.java" to "package net.minecraft.world.item; public enum ItemDisplayContext { GUI }",
            "net/minecraft/world/item/ItemStack.java" to "package net.minecraft.world.item; import net.minecraft.core.Holder; import com.mojang.serialization.Codec; public class ItemStack { public static final Codec<Holder<Item>> ITEM_NON_AIR_CODEC = null; public ItemStack(Holder<Item> h) {} public Holder<Item> getItemHolder() { return null; } }",
            "com/mojang/serialization/Codec.java" to "package com.mojang.serialization; import java.util.function.Function; public interface Codec<A> { default <S> Codec<S> xmap(Function<A, S> to, Function<S, A> from) { return null; } }",
            "net/minecraft/client/renderer/block/model/ItemTransforms.java" to "package net.minecraft.client.renderer.block.model; import net.minecraft.world.item.ItemDisplayContext; public class ItemTransforms { public boolean hasTransform(ItemDisplayContext c) { return false; } public ItemTransform getTransform(ItemDisplayContext c) { return null; } }",
            "net/minecraft/client/renderer/block/model/ItemTransform.java" to "package net.minecraft.client.renderer.block.model; public class ItemTransform { public static final ItemTransform NO_TRANSFORM = new ItemTransform(); }",
            "net/minecraft/client/renderer/block/model/ItemOverride.java" to "package net.minecraft.client.renderer.block.model; public class ItemOverride { public static class Deserializer {} }",
            "net/neoforged/neoforge/client/event/RenderTooltipEvent.java" to "package net.neoforged.neoforge.client.event; import net.minecraft.world.item.ItemStack; public abstract class RenderTooltipEvent { public ItemStack getItemStack() { return null; } public static class Color extends RenderTooltipEvent { public int getBackgroundStart() { return 0; } } }",
            "net/minecraft/world/effect/MobEffect.java" to "package net.minecraft.world.effect; public class MobEffect {}",
            "net/minecraft/client/resources/MobEffectTextureManager.java" to "package net.minecraft.client.resources; import net.minecraft.core.Holder; import net.minecraft.world.effect.MobEffect; public class MobEffectTextureManager { public Object get(Holder<MobEffect> e) { return null; } }",
            "net/minecraft/client/Minecraft.java" to "package net.minecraft.client; import net.minecraft.client.resources.MobEffectTextureManager; import net.minecraft.client.renderer.texture.TextureManager; public class Minecraft { public static Minecraft getInstance() { return null; } public MobEffectTextureManager getMobEffectTextures() { return null; } public TextureManager getTextureManager() { return null; } }",
            "com/mojang/blaze3d/systems/RenderSystem.java" to "package com.mojang.blaze3d.systems; public class RenderSystem { public static void runAsFancy(Runnable r) {} }",
            "net/minecraft/network/protocol/game/DebugPackets.java" to "package net.minecraft.network.protocol.game; public class DebugPackets { public static void sendPathFindingPacket(Object a, Object b, Object c, float d) {} }",
            "net/minecraft/core/Direction.java" to "package net.minecraft.core; public enum Direction { UP }",
            "net/minecraft/world/level/LevelReader.java" to "package net.minecraft.world.level; import net.minecraft.core.Direction; public interface LevelReader { float getShade(Direction d, boolean b); }",
            "net/minecraft/client/renderer/texture/AbstractTexture.java" to "package net.minecraft.client.renderer.texture; public abstract class AbstractTexture { public int getId() { return 0; } public void bind() {} }",
            "net/minecraft/client/renderer/texture/MissingTextureAtlasSprite.java" to "package net.minecraft.client.renderer.texture; public class MissingTextureAtlasSprite { public static AbstractTexture getTexture() { return null; } }",
            "net/minecraft/client/renderer/texture/TextureManager.java" to "package net.minecraft.client.renderer.texture; import net.minecraft.resources.ResourceLocation; public class TextureManager { public AbstractTexture getTexture(ResourceLocation id, AbstractTexture def) { return def; } public void register(ResourceLocation id, AbstractTexture tex) {} }",
            "net/minecraft/client/renderer/texture/SimpleTexture.java" to "package net.minecraft.client.renderer.texture; import net.minecraft.resources.ResourceLocation; import net.minecraft.server.packs.resources.ResourceManager; public class SimpleTexture extends AbstractTexture { protected final ResourceLocation location; public SimpleTexture(ResourceLocation loc) { this.location = loc; } public void load(ResourceManager rm) {} }",
            "net/minecraft/server/packs/resources/ResourceManager.java" to "package net.minecraft.server.packs.resources; public interface ResourceManager {}",
            "net/minecraft/server/packs/metadata/MetadataSectionSerializer.java" to "package net.minecraft.server.packs.metadata; public interface MetadataSectionSerializer<T> { T fromJson(Object json); String getMetadataSectionName(); }",
            "net/minecraft/server/packs/resources/ResourceMetadata.java" to "package net.minecraft.server.packs.resources; import java.util.Optional; import net.minecraft.server.packs.metadata.MetadataSectionSerializer; public interface ResourceMetadata { <T> Optional<T> getSection(MetadataSectionSerializer<T> s); }",
            "com/mojang/blaze3d/platform/NativeImage.java" to "package com.mojang.blaze3d.platform; public class NativeImage { public int getWidth() { return 1; } public int getHeight() { return 1; } public void upload(int a, int b, int c, boolean d) {} }",
            "com/mojang/blaze3d/platform/TextureUtil.java" to "package com.mojang.blaze3d.platform; public class TextureUtil { public static void prepareImage(int id, int w, int h) {} }",
            "net/minecraft/client/renderer/texture/DynamicTexture.java" to "package net.minecraft.client.renderer.texture; import com.mojang.blaze3d.platform.NativeImage; public class DynamicTexture extends AbstractTexture { public DynamicTexture(NativeImage img) {} public NativeImage getPixels() { return null; } public void setPixels(NativeImage img) {} public void upload() {} }",
            "net/neoforged/neoforge/client/event/RenderLevelStageEvent.java" to "package net.neoforged.neoforge.client.event; public class RenderLevelStageEvent { public static class Stage { public static final Stage AFTER_CUTOUT_MIPPED_BLOCKS_BLOCKS = new Stage(); public static final Stage AFTER_TRIPWIRE_BLOCKS = new Stage(); } public Stage getStage() { return null; } public Object getPartialTick() { return null; } }"
        ).forEach { (k, v) -> put(api, k, v) }

        val regSource = """
            package sample;
            import net.minecraft.core.registries.Registries;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class Regs { public static final DeferredRegister<net.minecraft.world.item.Item> ITEMS = DeferredRegister.create(Registries.ITEM, "samplemod"); }
        """
        val root = temp.resolve("client-extras-ok")
        put(root, "gradle.properties", "mod_id=samplemod\n")
        put(root, "src/main/java/sample/Regs.java", regSource)
        val okFile = put(root, "src/main/java/sample/ClientExtrasSample.java", """
            package sample;
            import com.mojang.blaze3d.platform.NativeImage;
            import com.mojang.blaze3d.platform.TextureUtil;
            import com.mojang.blaze3d.systems.RenderSystem;
            import com.mojang.serialization.Codec;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.block.model.ItemOverride;
            import net.minecraft.client.renderer.block.model.ItemTransforms;
            import net.minecraft.client.renderer.texture.*;
            import net.minecraft.client.resources.MobEffectTextureManager;
            import net.minecraft.core.Direction;
            import net.minecraft.network.protocol.game.DebugPackets;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.server.packs.metadata.MetadataSectionSerializer;
            import net.minecraft.server.packs.resources.ResourceManager;
            import net.minecraft.server.packs.resources.ResourceMetadata;
            import net.minecraft.world.item.ItemDisplayContext;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.LevelReader;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
            import net.neoforged.neoforge.client.event.RenderTooltipEvent;
            public class ClientExtrasSample {
                public static final Codec<ItemStack> C = ItemStack.ITEM_NON_AIR_CODEC.xmap(ItemStack::new, ItemStack::getItemHolder);
                public boolean hasGui(ItemTransforms t) { return t.hasTransform(ItemDisplayContext.GUI); }
                public ItemOverride.Deserializer ov() { return new ItemOverride.Deserializer(); }
                @SubscribeEvent public void onTooltip(RenderTooltipEvent.Color e) { ItemStack s = e.getItemStack(); }
                public Object eff() {
                    MobEffectTextureManager m = Minecraft.getInstance().getMobEffectTextures();
                    RenderSystem.runAsFancy(() -> DebugPackets.sendPathFindingPacket(null, null, null, 1f));
                    AbstractTexture t = Minecraft.getInstance().getTextureManager().getTexture(ResourceLocation.parse("a:b"), MissingTextureAtlasSprite.getTexture());
                    return m;
                }
                @SubscribeEvent public void onStage(RenderLevelStageEvent event) { handleStage(event); }
                @SubscribeEvent public void emptyStage(RenderLevelStageEvent event) {}
                private void handleStage(RenderLevelStageEvent event) {
                    Object pt = event.getPartialTick();
                    if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_CUTOUT_MIPPED_BLOCKS_BLOCKS) {}
                    else if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_TRIPWIRE_BLOCKS) {}
                }
                public static class MyDyn extends DynamicTexture {
                    public MyDyn(NativeImage img) { super(img); }
                    @Override public void setPixels(NativeImage img) {
                        super.setPixels(img);
                        TextureUtil.prepareImage(this.getId(), img.getWidth(), img.getHeight());
                    }
                }
                public static class MySimple extends SimpleTexture {
                    public MySimple(ResourceLocation loc) { super(loc); }
                    public void load(ResourceManager rm) {
                        ResourceLocation id = location;
                        NativeImage img = null;
                        TextureUtil.prepareImage(this.getId(), img.getWidth(), img.getHeight());
                        this.bind();
                        img.upload(0, 0, 0, false);
                    }
                }
                public static class MyMeta implements MetadataSectionSerializer<String> {
                    public String fromJson(Object json) { return ""; }
                    public String getMetadataSectionName() { return "my"; }
                    public void read(ResourceMetadata m) { m.getSection(this); }
                }
                public static class MyReader implements LevelReader {
                    @Override public float getShade(Direction d, boolean b) { return 0f; }
                }
            }
        """)
        val res = runApiPass(root, api)
        assertTrue(res.errors.isEmpty(), "Client extras should pass cleanly: ${res.errors}")
        val out = okFile.readText()
        assertContains(out, "net.minecraft.world.item.Item.CODEC")
        assertContains(out, "ItemStack::typeHolder")
        assertContains(out, "ItemTransform.NO_TRANSFORM")
        assertContains(out, "LegacyItemOverride")
        assertContains(out, "RenderTooltipEvent.Pre")
        assertContains(out, "LegacyMobEffectTextures.INSTANCE")
        assertContains(out, "LegacyRenderSystem.runAsFancy")
        assertContains(out, "LegacyDebugPackets.sendPathFindingPacket")
        assertContains(out, "LegacyTextures.getTexture(")
        assertContains(out, "LegacyTextures.missingTexture()")
        assertContains(out, "LegacyTextures.prepareDynamic(this)")
        assertContains(out, "this.resourceId()")
        assertContains(out, "this.doLoad(img)")
        assertContains(out, "LegacyMetadataSectionSerializer")
        assertContains(out, "this.modporter\$asType()")
        assertContains(out, "EnvironmentAttributeReader.EMPTY")
        assertContains(out, "RenderLevelStageEvent.AfterOpaqueBlocks")
        assertContains(out, "RenderLevelStageEvent.AfterTranslucentBlocks")
        assertContains(out, "getDeltaTracker()")
        assertFalse(out.contains("@SubscribeEvent\n    public void emptyStage") || out.contains("@SubscribeEvent public void emptyStage"), out)

        val badRoot = temp.resolve("client-extras-bad-tooltip")
        put(badRoot, "gradle.properties", "mod_id=samplemod\n")
        put(badRoot, "src/main/java/sample/Regs.java", regSource)
        put(badRoot, "src/main/java/sample/BadTooltip.java", """
            package sample;
            import net.neoforged.bus.api.SubscribeEvent;
            import net.neoforged.neoforge.client.event.RenderTooltipEvent;
            public class BadTooltip {
                @SubscribeEvent public void onTooltip(RenderTooltipEvent.Color e) { int c = e.getBackgroundStart(); }
            }
        """)
        val badRes = runApiPass(badRoot, api)
        assertTrue(badRes.errors.any { "removed tooltip color member getBackgroundStart" in it }, "Mutating/reading removed tooltip color must fail closed: ${badRes.errors}")
    }

    @Test
    fun `wave 1 client render system, entity ally, vector3 data, texture target, and LevelReader shade contracts`() {
        val api = temp.resolve("wave1-api")
        mapOf(
            "org/joml/Vector3f.java" to "package org.joml; public class Vector3f implements Vector3fc { public float x() { return 0; } }",
            "org/joml/Vector3fc.java" to "package org.joml; public interface Vector3fc { float x(); }",
            "org/joml/Matrix4f.java" to "package org.joml; public class Matrix4f {}",
            "com/mojang/blaze3d/vertex/VertexSorting.java" to "package com.mojang.blaze3d.vertex; public interface VertexSorting { VertexSorting DISTANCE_TO_ORIGIN = null; }",
            "com/mojang/blaze3d/buffers/GpuBufferSlice.java" to "package com.mojang.blaze3d.buffers; public class GpuBufferSlice {}",
            "com/mojang/blaze3d/systems/RenderSystem.java" to "package com.mojang.blaze3d.systems; import org.joml.Matrix4f; import com.mojang.blaze3d.vertex.VertexSorting; import java.util.function.Supplier; public class RenderSystem { public static void enableBlend() {} public static void disableCull() {} public static void setShaderColor(float r, float g, float b, float a) {} public static float[] getShaderColor() { return new float[4]; } public static void setShader(Supplier<?> s) {} public static Object getShader() { return null; } public static void setProjectionMatrix(Matrix4f m, VertexSorting s) {} public static void setProjectionMatrix(com.mojang.blaze3d.buffers.GpuBufferSlice b, Object p) {} }",
            "com/mojang/blaze3d/vertex/BufferUploader.java" to "package com.mojang.blaze3d.vertex; public class BufferUploader { public static void drawWithShader(Object m) {} }",
            "com/mojang/blaze3d/pipeline/RenderTarget.java" to "package com.mojang.blaze3d.pipeline; public abstract class RenderTarget { public void bindWrite(boolean b) {} public void clear(boolean b) {} public void setClearColor(float r, float g, float b, float a) {} public int getColorTextureId() { return 0; } public int getDepthTextureId() { return 0; } }",
            "com/mojang/blaze3d/pipeline/TextureTarget.java" to "package com.mojang.blaze3d.pipeline; public class TextureTarget extends RenderTarget { public TextureTarget(int w, int h, boolean d, boolean o) {} }",
            "com/mojang/blaze3d/platform/NativeImage.java" to "package com.mojang.blaze3d.platform; public class NativeImage { public void downloadTexture(int l, boolean r) {} public void flipY() {} }",
            "net/minecraft/client/renderer/texture/AbstractTexture.java" to "package net.minecraft.client.renderer.texture; public abstract class AbstractTexture { public void bind() {} public void setFilter(boolean b, boolean m) {} }",
            "net/minecraft/client/renderer/GameRenderer.java" to "package net.minecraft.client.renderer; public class GameRenderer { public static Object getPositionColorShader() { return null; } public float getDepthFar() { return 1f; } }",
            "net/minecraft/client/renderer/LevelRenderer.java" to "package net.minecraft.client.renderer; public class LevelRenderer { public Object getFrustum() { return null; } }",
            "net/minecraft/client/renderer/RenderType.java" to "package net.minecraft.client.renderer; import net.minecraft.resources.ResourceLocation; public class RenderType { public static RenderType entityTranslucentEmissive(ResourceLocation rl) { return null; } }",
            "net/minecraft/client/Options.java" to "package net.minecraft.client; public class Options { public Object invertYMouse() { return null; } }",
            "net/minecraft/client/Screenshot.java" to "package net.minecraft.client; import java.io.File; import java.util.function.Consumer; import com.mojang.blaze3d.pipeline.RenderTarget; public class Screenshot { public static void grab(File d, String n, RenderTarget t, Consumer<Object> c) {} }",
            "net/minecraft/client/multiplayer/MultiPlayerGameMode.java" to "package net.minecraft.client.multiplayer; import net.minecraft.world.entity.Entity; public class MultiPlayerGameMode { public Object interact(Object p, Entity e, Object h) { return null; } }",
            "net/minecraft/client/renderer/entity/EntityRenderDispatcher.java" to "package net.minecraft.client.renderer.entity; public class EntityRenderDispatcher { public void prepare(Object l, Object c, Object e) {} }",
            "net/minecraft/client/player/Input.java" to "package net.minecraft.client.player; public class Input { public boolean shiftKeyDown; }",
            "net/minecraft/client/sounds/SoundManager.java" to "package net.minecraft.client.sounds; public class SoundManager { public void updateSourceVolume(Object s, float v) {} }",
            "net/minecraft/world/level/material/MapColor.java" to "package net.minecraft.world.level.material; public class MapColor { public int calculateRGBColor(Object b) { return 0; } }",
            "net/minecraft/world/item/JukeboxSong.java" to "package net.minecraft.world.item; public class JukeboxSong { public static Object fromStack(Object r, Object s) { return null; } }",
            "net/minecraft/network/protocol/game/ServerboundMoveVehiclePacket.java" to "package net.minecraft.network.protocol.game; public class ServerboundMoveVehiclePacket { public double getX() { return 0; } public double getY() { return 0; } public double getZ() { return 0; } }",
            "net/minecraft/network/protocol/game/ClientboundSetEntityMotionPacket.java" to "package net.minecraft.network.protocol.game; public class ClientboundSetEntityMotionPacket { public double getXa() { return 0; } public double getYa() { return 0; } public double getZa() { return 0; } }",
            "net/minecraft/network/syncher/EntityDataAccessor.java" to "package net.minecraft.network.syncher; public class EntityDataAccessor<T> {}",
            "net/minecraft/network/syncher/EntityDataSerializers.java" to "package net.minecraft.network.syncher; import org.joml.Vector3f; public class EntityDataSerializers { public static final Object VECTOR3 = new Object(); }",
            "net/minecraft/network/syncher/SynchedEntityData.java" to "package net.minecraft.network.syncher; public class SynchedEntityData { public static <T> EntityDataAccessor<T> defineId(Class<?> c, Object s) { return null; } public <T> T get(EntityDataAccessor<T> k) { return null; } }",
            "net/minecraft/world/scores/Team.java" to "package net.minecraft.world.scores; public class Team {}",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; import net.minecraft.world.scores.Team; public class Entity { public boolean isAlliedTo(Entity other) { return false; } public boolean isAlliedTo(Team team) { return false; } }",
            "net/minecraft/core/Direction.java" to "package net.minecraft.core; public enum Direction { UP }",
            "net/minecraft/world/level/BlockAndTintGetter.java" to "package net.minecraft.world.level; import net.minecraft.core.Direction; public interface BlockAndTintGetter { float getShade(Direction d, boolean b); }",
            "net/minecraft/world/level/LevelReader.java" to "package net.minecraft.world.level; public interface LevelReader extends BlockAndTintGetter {}",
            "net/minecraft/resources/ResourceLocation.java" to "package net.minecraft.resources; public class ResourceLocation { public static ResourceLocation parse(String s) { return null; } }",
            "net/neoforged/neoforge/client/event/RenderLevelStageEvent.java" to "package net.neoforged.neoforge.client.event; public class RenderLevelStageEvent { public Object getProjectionMatrix() { return null; } public Object getFrustum() { return null; } public Object getCamera() { return null; } }"
        ).forEach { (k, v) -> put(api, k, v) }

        val root = temp.resolve("wave1-ok")
        put(root, "gradle.properties", "mod_id=samplemod\n")
        val file = put(root, "src/main/java/sample/Wave1Sample.java", """
            package sample;
            import com.mojang.blaze3d.buffers.GpuBufferSlice;
            import com.mojang.blaze3d.pipeline.TextureTarget;
            import com.mojang.blaze3d.platform.NativeImage;
            import com.mojang.blaze3d.systems.RenderSystem;
            import com.mojang.blaze3d.vertex.BufferUploader;
            import com.mojang.blaze3d.vertex.VertexSorting;
            import net.minecraft.client.Options;
            import net.minecraft.client.Screenshot;
            import net.minecraft.client.multiplayer.MultiPlayerGameMode;
            import net.minecraft.client.player.Input;
            import net.minecraft.client.renderer.GameRenderer;
            import net.minecraft.client.renderer.LevelRenderer;
            import net.minecraft.client.renderer.RenderType;
            import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
            import net.minecraft.client.renderer.texture.AbstractTexture;
            import net.minecraft.client.sounds.SoundManager;
            import net.minecraft.core.Direction;
            import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
            import net.minecraft.network.protocol.game.ServerboundMoveVehiclePacket;
            import net.minecraft.network.syncher.EntityDataAccessor;
            import net.minecraft.network.syncher.EntityDataSerializers;
            import net.minecraft.network.syncher.SynchedEntityData;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.item.JukeboxSong;
            import net.minecraft.world.level.LevelReader;
            import net.minecraft.world.level.material.MapColor;
            import net.minecraft.world.scores.Team;
            import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
            import org.joml.Matrix4f;
            import org.joml.Vector3f;
            public class Wave1Sample extends Entity {
                private static final EntityDataAccessor<Vector3f> AIM = SynchedEntityData.defineId(Wave1Sample.class, EntityDataSerializers.VECTOR3);
                public Vector3f readAim(SynchedEntityData data) { return data.get(AIM); }
                @Override public boolean isAlliedTo(Entity other) { return super.isAlliedTo(other); }
                @Override public boolean isAlliedTo(Team team) { return super.isAlliedTo(team); }
                public void clientOps(TextureTarget tt, NativeImage img, AbstractTexture tex, Options opts, MultiPlayerGameMode gm, EntityRenderDispatcher erd, Input inp, SoundManager sm, MapColor mc, GameRenderer gr, LevelRenderer lr, RenderLevelStageEvent ev, ServerboundMoveVehiclePacket svp, ClientboundSetEntityMotionPacket csm, GpuBufferSlice gpuSlice) {
                    TextureTarget t2 = new TextureTarget(64, 64, true, false);
                    tt.setClearColor(0f, 0f, 0f, 1f);
                    tt.clear(false);
                    tt.bindWrite(true);
                    int c = tt.getColorTextureId() + tt.getDepthTextureId();
                    img.downloadTexture(0, false);
                    img.flipY();
                    tex.bind();
                    tex.setFilter(true, false);
                    Object inv = opts.invertYMouse();
                    JukeboxSong.fromStack(null, null);
                    Screenshot.grab(null, "a", tt, msg -> {});
                    double sum = svp.getX() + svp.getY() + svp.getZ() + csm.getXa() + csm.getYa() + csm.getZa();
                    gm.interact(null, this, null);
                    erd.prepare(null, null, this);
                    boolean sh = inp.shiftKeyDown;
                    int col = mc.calculateRGBColor(null);
                    sm.updateSourceVolume(null, 1f);
                    float far = gr.getDepthFar();
                    Object f1 = lr.getFrustum();
                    Object f2 = ev.getFrustum();
                    Object pm = ev.getProjectionMatrix();
                    Object cam = ev.getCamera();
                    RenderType rt = RenderType.entityTranslucentEmissive(ResourceLocation.parse("a:b"));
                    RenderSystem.enableBlend();
                    RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
                    RenderSystem.setShader(GameRenderer::getPositionColorShader);
                    RenderSystem.setProjectionMatrix(new Matrix4f(), VertexSorting.DISTANCE_TO_ORIGIN);
                    RenderSystem.setProjectionMatrix(gpuSlice, null);
                    BufferUploader.drawWithShader(null);
                }
                public static class MyChunkCache implements LevelReader {
                    @Override public float getShade(Direction d, boolean b) { return 1f; }
                }
            }
        """)
        val res = runApiPass(root, api)
        assertTrue(res.errors.isEmpty(), "Wave 1 rules should pass cleanly: ${res.errors}")
        val out = file.readText()
        assertContains(out, "EntityDataAccessor<org.joml.Vector3fc>")
        assertContains(out, "new org.joml.Vector3f(data.get(AIM))")
        assertContains(out, "boolean considersEntityAsAlly(Entity other)")
        assertContains(out, "super.considersEntityAsAlly(other)")
        assertContains(out, "boolean isAlliedTo(Team team)")
        assertContains(out, "new TextureTarget(\"modporter\", 64, 64, true)")
        assertContains(out, "LegacyRenderTarget.setClearColor(tt, 0f, 0f, 0f, 1f)")
        assertContains(out, "LegacyRenderTarget.depthTextureId(tt)")
        assertContains(out, "LegacyTextures.downloadTexture(img, 0, false)")
        assertContains(out, "LegacyTextures.flipY(img)")
        assertContains(out, "LegacyTextures.bind(tex)")
        assertContains(out, "LegacyTextures.setFilter(tex, true, false)")
        assertContains(out, "opts.invertMouseY()")
        assertContains(out, "JukeboxSong.fromStack(null)")
        assertContains(out, "Screenshot.grab(null, \"a\", tt, 1, msg -> {")
        assertContains(out, "svp.position().x()")
        assertContains(out, "csm.movement().z()")
        assertContains(out, "new net.minecraft.world.phys.EntityHitResult(this)")
        assertContains(out, "erd.prepare(null, this)")
        assertContains(out, "inp.keyPresses.shift()")
        assertContains(out, "mc.calculateARGBColor(null)")
        assertContains(out, "sm.updateCategoryVolume(null, 1f)")
        assertContains(out, "cameraRenderState.depthFar")
        assertContains(out, "cameraRenderState.cullFrustum")
        assertContains(out, "cameraRenderState.projectionMatrix")
        assertContains(out, "getMainCamera()")
        assertContains(out, "RenderTypes.entityTranslucentEmissive(")
        assertContains(out, "LegacyRenderSystem.enableBlend()")
        assertContains(out, "LegacyRenderSystem::getPositionColorShader")
        assertContains(out, "LegacyRenderSystem.setProjectionMatrix(new Matrix4f(), VertexSorting.DISTANCE_TO_ORIGIN)")
        assertContains(out, "RenderSystem.setProjectionMatrix(gpuSlice, null)")
        assertContains(out, "LegacyShaderInstance.drawMesh(null)")
        // LevelReader inheriting BlockAndTintGetter in 1.21.1 must still strip stale @Override on getShade
        assertFalse(out.contains("@Override\n        public float getShade") || out.contains("@Override public float getShade"), out)
    }

    @Test
    fun `generic 26_1_2 mixin target adaptations migrate save-data, level shadow, server tick, tickTime, smithing, starBrightness, and splash`() {
        val api = temp.resolve("mixin-targets-api")
        mapOf(
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); }",
            "org/spongepowered/asm/mixin/Shadow.java" to "package org.spongepowered.asm.mixin; public @interface Shadow {}",
            "org/spongepowered/asm/mixin/Final.java" to "package org.spongepowered.asm.mixin; public @interface Final {}",
            "org/spongepowered/asm/mixin/Mutable.java" to "package org.spongepowered.asm.mixin; public @interface Mutable {}",
            "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); String target() default \"\"; Shift shift() default Shift.BEFORE; enum Shift { BEFORE, AFTER } }",
            "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method(); At[] at(); boolean cancellable() default false; }",
            "org/spongepowered/asm/mixin/injection/Constant.java" to "package org.spongepowered.asm.mixin.injection; public @interface Constant { long longValue() default 0L; int intValue() default 0; }",
            "org/spongepowered/asm/mixin/injection/ModifyConstant.java" to "package org.spongepowered.asm.mixin.injection; public @interface ModifyConstant { String[] method(); Constant[] constant(); int expect() default 1; }",
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo {}",
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfoReturnable<R> { public R getReturnValue() { return null; } public void setReturnValue(R v) {} }",
            "com/llamalad7/mixinextras/injector/ModifyExpressionValue.java" to "package com.llamalad7.mixinextras.injector; import org.spongepowered.asm.mixin.injection.At; public @interface ModifyExpressionValue { String[] method(); At[] at(); }",
            "net/minecraft/nbt/CompoundTag.java" to "package net.minecraft.nbt; public class CompoundTag { public void put(String k, CompoundTag v) {} public boolean contains(String k) { return false; } public CompoundTag getCompound(String k) { return this; } }",
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity {}",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
            "net/minecraft/server/MinecraftServer.java" to "package net.minecraft.server; public class MinecraftServer {}",
            "net/minecraft/server/level/ServerLevel.java" to "package net.minecraft.server.level; public class ServerLevel {}",
            "net/minecraft/client/multiplayer/ClientLevel.java" to "package net.minecraft.client.multiplayer; public class ClientLevel {}",
            "net/minecraft/world/inventory/SmithingMenu.java" to "package net.minecraft.world.inventory; public class SmithingMenu {}",
            "net/minecraft/world/item/crafting/RecipeHolder.java" to "package net.minecraft.world.item.crafting; public class RecipeHolder<T> {}",
            "net/minecraft/world/item/crafting/SmithingRecipe.java" to "package net.minecraft.world.item.crafting; public interface SmithingRecipe {}",
            "net/minecraft/client/gui/Font.java" to "package net.minecraft.client.gui; public class Font {}",
            "net/minecraft/client/gui/GuiGraphics.java" to "package net.minecraft.client.gui; public class GuiGraphics {}",
            "net/minecraft/client/gui/components/SplashRenderer.java" to "package net.minecraft.client.gui.components; public class SplashRenderer {}"
        ).forEach { (k, v) -> put(api, k, v) }

        val root = temp.resolve("mixin-targets-ok")
        put(root, "gradle.properties", "mod_id=samplemod\n")
        val fLiving = put(root, "src/main/java/sample/MixLiving.java", """
            package sample;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(LivingEntity.class)
            public class MixLiving {
                @Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
                private void w(CompoundTag tag, CallbackInfo ci) { tag.put("K", new CompoundTag()); }
                @Inject(method = "readAdditionalSaveData", at = @At("TAIL"))
                private void r(CompoundTag tag, CallbackInfo ci) { if (tag.contains("K")) tag.getCompound("K"); }
            }
        """)
        val fOther = put(root, "src/main/java/sample/MixOthers.java", """
            package sample;
            import java.util.List;
            import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
            import net.minecraft.client.gui.Font;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.gui.components.SplashRenderer;
            import net.minecraft.client.multiplayer.ClientLevel;
            import net.minecraft.server.MinecraftServer;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.inventory.SmithingMenu;
            import net.minecraft.world.item.crafting.RecipeHolder;
            import net.minecraft.world.item.crafting.SmithingRecipe;
            import net.minecraft.world.level.Level;
            import org.spongepowered.asm.mixin.*;
            import org.spongepowered.asm.mixin.injection.*;
            import org.spongepowered.asm.mixin.injection.callback.*;
            public class MixOthers {
                @Mixin(Level.class) public static class ML { @Shadow @Final public boolean isClientSide; }
                @Mixin(MinecraftServer.class) public static class MS {
                    @Inject(method = "runServer", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;startMetricsRecordingTick()V"))
                    private void t(CallbackInfo ci) {}
                }
                @Mixin(ServerLevel.class) public static class MSL {
                    @ModifyConstant(method = "tickTime", constant = @Constant(longValue = 1L), expect = 2)
                    private long inc(long v) { return v; }
                }
                @Mixin(SmithingMenu.class) public static class MSM {
                    @ModifyExpressionValue(method = "createResult", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/crafting/RecipeManager;getRecipesFor(Lnet/minecraft/world/item/crafting/RecipeType;Lnet/minecraft/world/item/crafting/RecipeInput;Lnet/minecraft/world/level/Level;)Ljava/util/List;"))
                    private List<RecipeHolder<SmithingRecipe>> add(List<RecipeHolder<SmithingRecipe>> orig) { return orig; }
                }
                @Mixin(ClientLevel.class) public static class MCL {
                    @Inject(method = "getStarBrightness", at = @At("RETURN"), cancellable = true)
                    private void star(float pt, CallbackInfoReturnable<Float> cir) { cir.setReturnValue(1.0F); }
                }
                @Mixin(SplashRenderer.class) public static class MSP {
                    @Mutable @Shadow @Final private String splash;
                    private int col = -1;
                    @Inject(method = "render(Lnet/minecraft/client/gui/GuiGraphics;ILnet/minecraft/client/gui/Font;I)V", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;mulPose(Lorg/joml/Quaternionf;)V"))
                    protected void pre(GuiGraphics g, int w, Font f, int p, CallbackInfo ci) { String s = splash; splash = s; }
                    @ModifyConstant(method = "render(Lnet/minecraft/client/gui/GuiGraphics;ILnet/minecraft/client/gui/Font;I)V", constant = @Constant(intValue = 16776960))
                    private int c(int v) { return col == -1 ? v : col; }
                }
            }
        """)
        val res = runApiPass(root, api)
        assertTrue(res.errors.isEmpty(), "Mixin target adaptations should pass cleanly: ${res.errors}")
        val outL = fLiving.readText()
        assertContains(outL, "ValueOutput modporter\$valueOut")
        assertContains(outL, "LegacyEntityValueIo.writeTag(modporter\$valueOut, tag)")
        assertContains(outL, "ValueInput modporter\$valueIn")
        assertContains(outL, "LegacyEntityValueIo.readTag(modporter\$valueIn)")
        val outO = fOther.readText()
        assertContains(outO, "private boolean isClientSide")
        assertContains(outO, "createProfiler()Lnet/minecraft/util/profiling/ProfilerFiller;")
        assertContains(outO, "expect = 1")
        assertContains(outO, "RecipeManager;getRecipeFor(")
        assertContains(outO, "LegacyStarBrightnessHook.setHandler(")
        assertContains(outO, "private net.minecraft.network.chat.Component splash")
        assertContains(outO, "extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;ILnet/minecraft/client/gui/Font;F)V")
        assertContains(outO, "ModifyArg")
        assertContains(outO, "ActiveTextCollector;accept(")
        assertTrue(root.resolve("src/main/java/com/modporter/generated/samplemod/v2612/mixin/LegacyStarBrightnessMixin.java").exists())
    }

    @Test
    fun `foreign entity mixin SynchedEntityData converts to synced AttachmentType plus ServerEntity, EntityType create, BlockColors, GameRenderer, VertexBuffer`() {
        val api = temp.resolve("mixin-sync-api")
        mapOf(
            "org/spongepowered/asm/mixin/Mixin.java" to "package org.spongepowered.asm.mixin; public @interface Mixin { Class<?>[] value(); boolean remap() default true; }",
            "org/spongepowered/asm/mixin/injection/At.java" to "package org.spongepowered.asm.mixin.injection; public @interface At { String value(); String target() default \"\"; }",
            "org/spongepowered/asm/mixin/injection/Inject.java" to "package org.spongepowered.asm.mixin.injection; public @interface Inject { String[] method(); At[] at(); }",
            "org/spongepowered/asm/mixin/injection/Redirect.java" to "package org.spongepowered.asm.mixin.injection; public @interface Redirect { String[] method(); At[] at(); }",
            "org/spongepowered/asm/mixin/injection/callback/CallbackInfo.java" to "package org.spongepowered.asm.mixin.injection.callback; public class CallbackInfo {}",
            "net/minecraft/nbt/CompoundTag.java" to "package net.minecraft.nbt; public class CompoundTag {}",
            "net/minecraft/network/syncher/EntityDataAccessor.java" to "package net.minecraft.network.syncher; public class EntityDataAccessor<T> {}",
            "net/minecraft/network/syncher/EntityDataSerializer.java" to "package net.minecraft.network.syncher; public interface EntityDataSerializer<T> {}",
            "net/minecraft/network/syncher/EntityDataSerializers.java" to "package net.minecraft.network.syncher; import net.minecraft.nbt.CompoundTag; public class EntityDataSerializers { public static final EntityDataSerializer<CompoundTag> COMPOUND_TAG = null; }",
            "net/minecraft/network/syncher/SynchedEntityData.java" to "package net.minecraft.network.syncher; public class SynchedEntityData { public static <T> EntityDataAccessor<T> defineId(Class<?> c, EntityDataSerializer<T> s) { return null; } public <T> T get(EntityDataAccessor<T> k) { return null; } public <T> void set(EntityDataAccessor<T> k, T v) {} public static class Builder { public <T> Builder define(EntityDataAccessor<T> k, T v) { return this; } } }",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; import net.minecraft.network.syncher.SynchedEntityData; public class Entity { protected SynchedEntityData entityData; }",
            "net/minecraft/world/entity/LivingEntity.java" to "package net.minecraft.world.entity; public class LivingEntity extends Entity {}",
            "net/minecraft/world/entity/EntityType.java" to "package net.minecraft.world.entity; import java.util.Optional; import net.minecraft.nbt.CompoundTag; import net.minecraft.world.level.Level; public class EntityType<T> { public static Optional<Entity> create(CompoundTag t, Level l) { return Optional.empty(); } }",
            "net/minecraft/world/level/Level.java" to "package net.minecraft.world.level; public class Level {}",
            "net/minecraft/server/level/ServerEntity.java" to "package net.minecraft.server.level; import java.util.function.Consumer; public class ServerEntity { public ServerEntity(Object l, Object e, int i, boolean b, Consumer<Object> c) {} }",
            "net/neoforged/neoforge/network/bundle/PacketAndPayloadAcceptor.java" to "package net.neoforged.neoforge.network.bundle; import java.util.function.Consumer; public class PacketAndPayloadAcceptor<T> { public PacketAndPayloadAcceptor(Consumer<T> c) {} }",
            "net/minecraft/client/color/block/BlockColors.java" to "package net.minecraft.client.color.block; public class BlockColors { public int getColor(Object s, Object l, Object p, int i) { return -1; } }",
            "net/minecraft/client/renderer/GameRenderer.java" to "package net.minecraft.client.renderer; public class GameRenderer {}",
            "net/minecraft/client/renderer/LevelRenderer.java" to "package net.minecraft.client.renderer; public class LevelRenderer { public void renderLevel(Object a, boolean b, Object c, Object d, Object e, Object f, Object g) {} }",
            "net/minecraft/client/renderer/LightTexture.java" to "package net.minecraft.client.renderer; public class LightTexture {}",
            "net/minecraft/client/Camera.java" to "package net.minecraft.client; public class Camera {}",
            "net/minecraft/client/DeltaTracker.java" to "package net.minecraft.client; public class DeltaTracker {}",
            "org/joml/Matrix4f.java" to "package org.joml; public class Matrix4f {}",
            "com/mojang/blaze3d/vertex/VertexBuffer.java" to "package com.mojang.blaze3d.vertex; public class VertexBuffer {}"
        ).forEach { (k, v) -> put(api, k, v) }

        val root = temp.resolve("mixin-sync-ok")
        put(root, "gradle.properties", "mod_id=samplemod\n")
        val fSync = put(root, "src/main/java/sample/MixSync.java", """
            package sample;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.network.syncher.EntityDataAccessor;
            import net.minecraft.network.syncher.EntityDataSerializers;
            import net.minecraft.network.syncher.SynchedEntityData;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            @Mixin(LivingEntity.class)
            public abstract class MixSync extends Entity {
                private static final EntityDataAccessor<CompoundTag> CUSTOM = SynchedEntityData.defineId(LivingEntity.class, EntityDataSerializers.COMPOUND_TAG);
                @Inject(method = "defineSynchedData", at = @At("TAIL"))
                private void reg(SynchedEntityData.Builder builder, CallbackInfo ci) { builder.define(CUSTOM, new CompoundTag()); }
                public CompoundTag getCustom() { return entityData.get(CUSTOM); }
                public void setCustom(CompoundTag tag) { entityData.set(CUSTOM, tag); }
            }
        """)
        val fMisc = put(root, "src/main/java/sample/MiscAdapters.java", """
            package sample;
            import com.mojang.blaze3d.vertex.VertexBuffer;
            import java.util.function.Consumer;
            import net.minecraft.client.Camera;
            import net.minecraft.client.DeltaTracker;
            import net.minecraft.client.color.block.BlockColors;
            import net.minecraft.client.renderer.GameRenderer;
            import net.minecraft.client.renderer.LevelRenderer;
            import net.minecraft.client.renderer.LightTexture;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.server.level.ServerEntity;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.level.Level;
            import net.neoforged.neoforge.network.bundle.PacketAndPayloadAcceptor;
            import org.joml.Matrix4f;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.Redirect;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
            public class MiscAdapters {
                public void ops(Level lvl, CompoundTag tag, BlockColors bc, Consumer<Object> cons) {
                    EntityType.create(tag, lvl);
                    new ServerEntity(lvl, null, 3, true, p -> {});
                    Object acc = new PacketAndPayloadAcceptor<>(cons);
                    bc.getColor(null, null, null, 0);
                }
                @Mixin(GameRenderer.class) public static class MGR {
                    @Redirect(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;renderLevel(Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/GameRenderer;Lnet/minecraft/client/renderer/LightTexture;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V"))
                    private void r(LevelRenderer lr, DeltaTracker dt, boolean o, Camera c, GameRenderer g, LightTexture lt, Matrix4f v, Matrix4f p) {
                        lr.renderLevel(dt, o, c, g, lt, v, p);
                    }
                }
                @Mixin(value = VertexBuffer.class, remap = false) public static class MVB {
                    @Inject(method = "draw", at = @At("HEAD"))
                    private void d(CallbackInfo ci) {}
                }
            }
        """)
        val res = runApiPass(root, api)
        assertTrue(res.errors.isEmpty(), "Synced data attachment + misc adapters should pass: ${res.errors}")
        val outSync = fSync.readText()
        assertFalse(outSync.contains("SynchedEntityData.defineId"), outSync)
        assertContains(outSync, "LegacyMixinSyncedData.get(")
        assertContains(outSync, "LegacyMixinSyncedData.set(")
        val genSync = root.resolve("src/main/java/com/modporter/generated/samplemod/v2612/compat/LegacyMixinSyncedData.java")
        assertTrue(genSync.exists(), "LegacyMixinSyncedData should be generated")
        val genSyncTxt = genSync.readText()
        assertContains(genSyncTxt, "AttachmentType.<net.minecraft.nbt.CompoundTag>builder")
        assertContains(genSyncTxt, "LegacyEntityDataSerializers.COMPOUND_TAG.codec()")
        assertContains(genSyncTxt, "NeoForgeRegistries.Keys.ATTACHMENT_TYPES")
        val outMisc = fMisc.readText()
        assertContains(outMisc, "LegacyPersistence.createEntity(tag, lvl)")
        assertContains(outMisc, "LegacyServerEntity.synchronizer(")
        assertContains(outMisc, "LegacyTextures.blockTintColor(bc")
        assertContains(outMisc, "ChunkSectionsToRender;)V")
        assertContains(outMisc, "targets = \"com.mojang.blaze3d.opengl.GlCommandEncoder\"")
        assertContains(outMisc, "@org.spongepowered.asm.mixin.injection.Coerce Object modporter\$pass")
        assertContains(outMisc, "drawFromBuffers")
    }

    @Test fun `gui pose inventory entity accepts numeric casts without overrideCameraOrientation and rejects shadowed Matrix4f`() {
        val api = temp.resolve("gui-cast-api")
        val stubs = mapOf(
            "com/mojang/blaze3d/platform/Lighting.java" to "package com.mojang.blaze3d.platform; public class Lighting { public static void setupForEntityInInventory() {} public static void setupFor3DItems() {} }",
            "com/mojang/blaze3d/systems/RenderSystem.java" to "package com.mojang.blaze3d.systems; public class RenderSystem { public static void runAsFancy(Runnable r) { r.run(); } }",
            "com/mojang/blaze3d/vertex/PoseStack.java" to "package com.mojang.blaze3d.vertex; import org.joml.Matrix4f; import org.joml.Quaternionf; public class PoseStack { public void pushPose() {} public void popPose() {} public void translate(double x, double y, double z) {} public void mulPose(Matrix4f m) {} public void mulPose(Quaternionf q) {} }",
            "org/joml/Matrix4f.java" to "package org.joml; public class Matrix4f { public Matrix4f scaling(float x, float y, float z) { return this; } }",
            "org/joml/Quaternionf.java" to "package org.joml; public class Quaternionf { public Quaternionf rotateZ(float a) { return this; } public Quaternionf rotateY(float a) { return this; } public Quaternionf mul(Quaternionf o) { return this; } }",
            "net/minecraft/client/renderer/MultiBufferSource.java" to "package net.minecraft.client.renderer; public interface MultiBufferSource { interface BufferSource extends MultiBufferSource {} }",
            "net/minecraft/client/gui/GuiGraphics.java" to "package net.minecraft.client.gui; import com.mojang.blaze3d.vertex.PoseStack; import net.minecraft.client.renderer.MultiBufferSource; public class GuiGraphics { public PoseStack pose() { return new PoseStack(); } public MultiBufferSource.BufferSource bufferSource() { return null; } public void flush() {} }",
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
            "net/minecraft/client/renderer/entity/EntityRenderDispatcher.java" to "package net.minecraft.client.renderer.entity; import com.mojang.blaze3d.vertex.PoseStack; import net.minecraft.client.renderer.MultiBufferSource; import net.minecraft.world.entity.Entity; public class EntityRenderDispatcher { public void setRenderShadow(boolean b) {} public void render(Entity e, double x, double y, double z, float yaw, float pt, PoseStack p, MultiBufferSource buf, int light) {} }",
            "net/minecraft/client/Minecraft.java" to "package net.minecraft.client; import net.minecraft.client.renderer.entity.EntityRenderDispatcher; public class Minecraft { public static Minecraft getInstance() { return new Minecraft(); } public EntityRenderDispatcher getEntityRenderDispatcher() { return new EntityRenderDispatcher(); } }"
        )
        stubs.forEach { (rel, src) -> put(api, rel, src) }

        val posRoot = temp.resolve("gui-cast-pos")
        put(posRoot, "gradle.properties", "mod_id=samplemod\n")
        val posFile = put(posRoot, "src/main/java/sample/CastPreview.java", """
            package sample;
            import com.mojang.blaze3d.platform.Lighting;
            import com.mojang.blaze3d.systems.RenderSystem;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
            import net.minecraft.world.entity.Entity;
            import org.joml.Matrix4f;
            import org.joml.Quaternionf;
            public final class CastPreview {
                public static void draw(GuiGraphics g, int px, int py, int pScale, Entity entity) {
                    Quaternionf pPose = new Quaternionf().rotateZ((float) Math.PI);
                    Quaternionf pCam = new Quaternionf().rotateY(90);
                    pPose.mul(pCam);
                    g.pose().pushPose();
                    g.pose().translate((double) px, (double) py, 50.0D);
                    g.pose().mulPose((new Matrix4f()).scaling((float) pScale, (float) pScale, (float) (-pScale)));
                    g.pose().mulPose(pPose);
                    Lighting.setupForEntityInInventory();
                    EntityRenderDispatcher d = Minecraft.getInstance().getEntityRenderDispatcher();
                    d.setRenderShadow(false);
                    RenderSystem.runAsFancy(() -> d.render(entity, 0.0D, 0.0D, 0.0D, 0.0F, 1.0F, g.pose(), g.bufferSource(), 15728880));
                    g.flush();
                    d.setRenderShadow(true);
                    g.pose().popPose();
                    Lighting.setupFor3DItems();
                }
            }
        """)
        val posRes = runApiPass(posRoot, api)
        assertTrue(posRes.errors.isEmpty(), "Expected cast scaling without overrideCameraOrientation to migrate: ${posRes.errors}")
        val posOut = posFile.readText()
        assertContains(posOut, "LegacyGuiQuads.renderEntityInInventory(g, (float) px, (float) py, (float) pScale, pPose, null, entity)")

        // Negative: non-uniform scaling must not match.
        val negRoot = temp.resolve("gui-cast-nonuniform")
        put(negRoot, "gradle.properties", "mod_id=samplemod\n")
        val negFile = put(negRoot, "src/main/java/sample/NonUniform.java", posFile.readText().takeIf { false } ?: """
            package sample;
            import com.mojang.blaze3d.platform.Lighting;
            import com.mojang.blaze3d.systems.RenderSystem;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
            import net.minecraft.world.entity.Entity;
            import org.joml.Matrix4f;
            import org.joml.Quaternionf;
            public final class NonUniform {
                public static void draw(GuiGraphics g, int px, int py, int pScale, Entity entity) {
                    Quaternionf pPose = new Quaternionf().rotateZ((float) Math.PI);
                    g.pose().pushPose();
                    g.pose().translate((double) px, (double) py, 50.0D);
                    g.pose().mulPose((new Matrix4f()).scaling((float) pScale, (float) (pScale + 1), (float) (-pScale)));
                    g.pose().mulPose(pPose);
                    Lighting.setupForEntityInInventory();
                    EntityRenderDispatcher d = Minecraft.getInstance().getEntityRenderDispatcher();
                    d.setRenderShadow(false);
                    RenderSystem.runAsFancy(() -> d.render(entity, 0.0D, 0.0D, 0.0D, 0.0F, 1.0F, g.pose(), g.bufferSource(), 15728880));
                    g.flush();
                    d.setRenderShadow(true);
                    g.pose().popPose();
                    Lighting.setupFor3DItems();
                }
            }
        """)
        val negRes = runApiPass(negRoot, api)
        assertFalse(negFile.readText().contains("LegacyGuiQuads.renderEntityInInventory"), "Non-uniform scaling must not rewrite")
        assertTrue(negRes.errors.isNotEmpty() || !negFile.readText().contains("LegacyGuiQuads.renderEntityInInventory"))

        // Negative: shadowed custom Matrix4f must not match.
        val shApi = temp.resolve("gui-cast-shadow-api")
        stubs.forEach { (rel, src) -> put(shApi, rel, src) }
        put(shApi, "custom/Matrix4f.java", "package custom; public class Matrix4f { public Matrix4f scaling(float x, float y, float z) { return this; } }")
        put(shApi, "com/mojang/blaze3d/vertex/PoseStack.java", "package com.mojang.blaze3d.vertex; import org.joml.Quaternionf; public class PoseStack { public void pushPose() {} public void popPose() {} public void translate(double x, double y, double z) {} public void mulPose(custom.Matrix4f m) {} public void mulPose(Quaternionf q) {} }")
        val shRoot = temp.resolve("gui-cast-shadow")
        put(shRoot, "gradle.properties", "mod_id=samplemod\n")
        val shFile = put(shRoot, "src/main/java/sample/ShadowedMatrix.java", """
            package sample;
            import com.mojang.blaze3d.platform.Lighting;
            import com.mojang.blaze3d.systems.RenderSystem;
            import custom.Matrix4f;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.GuiGraphics;
            import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
            import net.minecraft.world.entity.Entity;
            import org.joml.Quaternionf;
            public final class ShadowedMatrix {
                public static void draw(GuiGraphics g, int px, int py, int pScale, Entity entity) {
                    Quaternionf pPose = new Quaternionf().rotateZ((float) Math.PI);
                    g.pose().pushPose();
                    g.pose().translate((double) px, (double) py, 50.0D);
                    g.pose().mulPose((new Matrix4f()).scaling((float) pScale, (float) pScale, (float) (-pScale)));
                    g.pose().mulPose(pPose);
                    Lighting.setupForEntityInInventory();
                    EntityRenderDispatcher d = Minecraft.getInstance().getEntityRenderDispatcher();
                    d.setRenderShadow(false);
                    RenderSystem.runAsFancy(() -> d.render(entity, 0.0D, 0.0D, 0.0D, 0.0F, 1.0F, g.pose(), g.bufferSource(), 15728880));
                    g.flush();
                    d.setRenderShadow(true);
                    g.pose().popPose();
                    Lighting.setupFor3DItems();
                }
            }
        """)
        runApiPass(shRoot, shApi)
        assertFalse(shFile.readText().contains("LegacyGuiQuads.renderEntityInInventory"), "Shadowed custom Matrix4f must not rewrite")
    }
}
