package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612PredicateTagIngredientTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, path: String, value: String) = root.resolve(path).also {
        it.parent.createDirectories()
        it.writeText(value.trimIndent())
    }

    private fun api(name: String, includeTagOverload: Boolean): Path {
        val api = temp.resolve(name)
        put(api, "net/minecraft/tags/TagKey.java", """
            package net.minecraft.tags;
            public final class TagKey<T> {
                public final String id;
                public TagKey(String id) { this.id = id; }
            }
        """)
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item {}")
        put(api, "net/minecraft/world/item/ItemStack.java", """
            package net.minecraft.world.item;
            import net.minecraft.tags.TagKey;
            public class ItemStack {
                private final String tagId;
                private final boolean empty;
                public ItemStack(String tagId, boolean empty) { this.tagId = tagId; this.empty = empty; }
                public boolean isEmpty() { return empty; }
                public boolean is(TagKey<Item> tag) { return tag.id.equals(tagId); }
            }
        """)
        put(api, "net/minecraft/world/item/crafting/Ingredient.java", """
            package net.minecraft.world.item.crafting;
            import java.util.function.Predicate;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            public class Ingredient implements Predicate<ItemStack> {
                ${if (includeTagOverload) "public static Ingredient of(TagKey<Item> tag) { return new Ingredient(); }" else ""}
                @Override public boolean test(ItemStack stack) { return false; }
                public ItemStack[] getItems() { return new ItemStack[0]; }
            }
        """)
        put(api, "net/minecraft/world/entity/ai/goal/TemptGoal.java", """
            package net.minecraft.world.entity.ai.goal;
            import java.util.function.Predicate;
            import net.minecraft.world.item.ItemStack;
            public class TemptGoal {
                public final Predicate<ItemStack> items;
                public TemptGoal(Object mob, double speed, Predicate<ItemStack> items, boolean canScare) { this.items = items; }
            }
        """)
        return api
    }

    private fun runPass(source: Path, api: Path): PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(
            MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")),
            allowExperimental = true
        )
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }

    @Test fun `predicate-only direct and cached private Ingredient_of(TagKey) sites migrate cleanly with single tag evaluation`() {
        val source = temp.resolve("pred-ok").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        put(source, "src/main/java/example/MobProbe.java", """
            package example;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.entity.ai.goal.TemptGoal;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.crafting.Ingredient;
            public class MobProbe {
                public static int evalCount = 0;
                private Ingredient cached;

                private TagKey<Item> dynamicTag() {
                    evalCount++;
                    return new TagKey<>("gems");
                }

                public TemptGoal directGoal() {
                    return new TemptGoal(this, 0.6, Ingredient.of(dynamicTag()), false);
                }

                public TemptGoal cachedGoal() {
                    return new TemptGoal(this, 1.2, getCached(), false);
                }

                public boolean isFood(ItemStack stack) {
                    return !stack.isEmpty() && getCached().test(stack);
                }

                private Ingredient getCached() {
                    if (cached == null) {
                        cached = Ingredient.of(new TagKey<Item>("fish"));
                    }
                    return cached;
                }
            }
        """)
        val result = runPass(source, api("pred-ok-1211", includeTagOverload = true))
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val code = source.resolve("src/main/java/example/MobProbe.java").readText()
        assertTrue(code.contains("LegacyTagPredicate.of(dynamicTag())"), code)
        assertTrue(code.contains("LegacyTagPredicate.of(new TagKey<Item>(\"fish\"))"), code)
        assertTrue(code.contains("private java.util.function.Predicate<net.minecraft.world.item.ItemStack> cached;"), code)
        assertTrue(code.contains("private java.util.function.Predicate<net.minecraft.world.item.ItemStack> getCached()"), code)
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/datagen/LegacyTagPredicate.java").exists())

        // Compile against 26.1.2 API (NO Ingredient.of(TagKey)!) and verify runtime semantics.
        val api26 = api("pred-ok-2612", includeTagOverload = false)
        val classes = temp.resolve("pred-ok-classes").createDirectories()
        val files = listOf(api26, source.resolve("src/main/java")).flatMap { dir ->
            java.nio.file.Files.walk(dir).use { s -> s.filter { it.isRegularFile() && it.extension == "java" }.map { it.toFile() }.toList() }
        }
        val compiler = ToolProvider.getSystemJavaCompiler()
        val diag = DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diag, null, null).use { fm ->
            assertTrue(compiler.getTask(null, fm, diag, listOf("-d", classes.toString()), null, fm.getJavaFileObjectsFromFiles(files)).call(),
                diag.diagnostics.joinToString("\n"))
        }
        URLClassLoader(arrayOf(classes.toUri().toURL()), javaClass.classLoader).use { loader ->
            val stackCls = loader.loadClass("net.minecraft.world.item.ItemStack")
            val stackCtor = stackCls.getConstructor(String::class.java, Boolean::class.javaPrimitiveType)
            val gemStack = stackCtor.newInstance("gems", false)
            val emptyGem = stackCtor.newInstance("gems", true)
            val fishStack = stackCtor.newInstance("fish", false)
            val dirtStack = stackCtor.newInstance("dirt", false)
            val probeCls = loader.loadClass("example.MobProbe")
            val probe = probeCls.getDeclaredConstructor().newInstance()
            val goal = probeCls.getMethod("directGoal").invoke(probe)
            @Suppress("UNCHECKED_CAST")
            val pred = goal.javaClass.getField("items").get(goal) as java.util.function.Predicate<Any>
            assertEquals(1, probeCls.getField("evalCount").getInt(null), "dynamicTag() must evaluate exactly once")
            assertTrue(pred.test(gemStack))
            assertFalse(pred.test(emptyGem))
            assertFalse(pred.test(dirtStack))
            assertEquals(1, probeCls.getField("evalCount").getInt(null), "test() must not re-evaluate dynamicTag()")
            assertTrue(probeCls.getMethod("isFood", stackCls).invoke(probe, fishStack) as Boolean)
            assertFalse(probeCls.getMethod("isFood", stackCls).invoke(probe, dirtStack) as Boolean)
        }
    }

    @Test fun `non-predicate Ingredient_of(TagKey) uses (getItems or public getter) fail closed`() {
        fun checkRefused(name: String, body: String, callerBody: String) {
            val source = temp.resolve(name).createDirectories()
            put(source, "gradle.properties", "mod_id=example\n")
            val apiDir = api("$name-api", includeTagOverload = true)
            put(apiDir, "net/minecraft/world/entity/Entity.java", "package net.minecraft.world.entity; public class Entity { public void tick() {} }")
            put(source, "src/main/java/example/BadMob.java", """
                package example;
                import net.minecraft.tags.TagKey;
                import net.minecraft.world.entity.Entity;
                import net.minecraft.world.item.Item;
                import net.minecraft.world.item.ItemStack;
                import net.minecraft.world.item.crafting.Ingredient;
                public class BadMob extends Entity {
                    @Override public void tick() { $callerBody }
                    $body
                }
            """)
            val result = runPass(source, apiDir)
            assertTrue(result.errors.isNotEmpty(), "Expected $name to fail closed")
            assertFalse(source.resolve("src/main/java/com/modporter/generated/example/v2612/datagen/LegacyTagPredicate.java").exists())
        }

        checkRefused("non-pred-getitems", """
            private Ingredient cached;
            private ItemStack[] items() {
                if (cached == null) cached = Ingredient.of(new TagKey<Item>("fish"));
                return cached.getItems();
            }
        """, "items();")
        checkRefused("non-pred-public-getter", """
            private Ingredient cached;
            public Ingredient getCached() {
                if (cached == null) cached = Ingredient.of(new TagKey<Item>("fish"));
                return cached;
            }
        """, "getCached();")
    }
}
