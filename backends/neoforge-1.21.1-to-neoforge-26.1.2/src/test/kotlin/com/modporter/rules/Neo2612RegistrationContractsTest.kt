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
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612RegistrationContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also {
        it.parent.createDirectories(); it.writeText(value)
    }
    private fun run(body: String): Pair<com.modporter.core.pipeline.PassResult, Path> {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            public class Item { public Item(Properties properties) {} public static class Properties {} }
        """.trimIndent())
        put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", """
            package net.neoforged.neoforge.registries;
            public class DeferredRegister<T> {
                public <I extends T> I register(String name, java.util.function.Supplier<I> factory) { return null; }
                public <I extends T> I register(String name, java.util.function.Function<Object,I> factory) { return null; }
            }
        """.trimIndent())
        val file = put(source, "src/main/java/example/Items.java", """
            package example;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.registries.DeferredRegister;
            import java.util.function.Supplier;
            class Items {
                static DeferredRegister<Item> ITEMS;
                $body
            }
        """.trimIndent())
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source) to file
    }

    @Test fun `private supplier wrappers and branched factories carry their actual registration identifier`() {
        val (result, file) = run("""
            static Item FIRST = register("first", () -> normal(true));
            static Item SECOND = register("second", () -> normal(false));
            private static <V extends Item> V register(String name, Supplier<V> supplier) {
                return ITEMS.register(name, supplier);
            }
            private static Item normal(boolean choose) {
                if (choose) return new Item(new Item.Properties());
                return fallback();
            }
            private static Item fallback() { return new Item(new Item.Properties()); }
        """.trimIndent())
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("Function<net.minecraft.resources.Identifier, V>"), output)
        assertTrue(output.contains("net.minecraft.resources.Identifier modporterRegistrationId"), output)
        assertEquals(2, Regex("\\.setId\\(").findAll(output).count(), output)
        assertFalse(output.contains("() -> normal"), output)
        assertFalse(output.contains("return fallback();"), output)
    }

    @Test fun `a helper used outside registration is refused without partial source edits`() {
        val body = """
            static Item FIRST = ITEMS.register("first", () -> normal());
            static Item OUTSIDE = normal();
            private static Item normal() { return new Item(new Item.Properties()); }
        """.trimIndent()
        val (result, file) = run(body)
        assertTrue(result.errors.any { "escapes the registration call graph" in it }, result.errors.joinToString())
        assertTrue(file.readText().contains("static Item OUTSIDE = normal();"))
        assertFalse(file.readText().contains(".setId("))
        assertFalse(file.readText().contains("net.minecraft.resources.Identifier"))
    }

    @Test fun `external and mutable supplier factories remain unsupported`() {
        val (result, file) = run("""
            static Supplier<Item> supplier = () -> new Item(new Item.Properties());
            static Item FIRST = ITEMS.register("first", supplier);
        """.trimIndent())
        assertTrue(result.errors.any { "source helper parameter" in it }, result.errors.joinToString())
        assertFalse(file.readText().contains(".setId("))
    }

    @Test fun `unique private factories bind before enum map lambda arguments are inferred`() {
        val (result, file) = run("""
            enum Material { WOOD; String getName() { return name(); } }
            static java.util.Map<Material, Item> ALL = mapOfKeys(Material.class,
                material -> register(material.getName(), () -> normal(material.getName())));
            private static <E extends Enum<E>, V> java.util.Map<E,V> mapOfKeys(
                    Class<E> type, java.util.function.Function<E,V> factory) { return null; }
            private static <V extends Item> V register(String name, Supplier<V> supplier) {
                return ITEMS.register(name, supplier);
            }
            private static Item normal(String name) { return new Item(new Item.Properties()); }
        """.trimIndent())
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(file.readText().contains("material.getName()"))
        assertTrue(file.readText().contains(".setId("))
        assertTrue(file.readText().contains("Function<net.minecraft.resources.Identifier, V>"))
    }

    @Test fun `private static factory method references carry the registration identifier`() {
        val (result, file) = run("""
            static Item FIRST = register("first", Items::normal);
            static Item SECOND = register("second", Items::normal);
            private static <V extends Item> V register(String name, Supplier<V> supplier) {
                return ITEMS.register(name, supplier);
            }
            private static Item normal() { return new Item(new Item.Properties()); }
        """.trimIndent())
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertFalse(file.readText().contains("Items::normal"))
        assertTrue(file.readText().contains("Items.normal(modporterRegistrationId"))
        assertTrue(file.readText().contains(".setId("))
    }

    @Test fun `nested static supplier wrappers and higher-order Function helpers carry registration ids`() {
        val (result, file) = run("""
            static Item FIRST = register("first", () -> new Item(new Item.Properties()));
            static Item SECOND = baseRegister("second", () -> new Item(new Item.Properties()), Items::wrapItem);
            private static <V extends Item> V baseRegister(
                    String name,
                    Supplier<V> item,
                    java.util.function.Function<V, Supplier<? extends Item>> derived) {
                V registered = ITEMS.register(name, item);
                ITEMS.register(name + "_derived", derived.apply(registered));
                return registered;
            }
            private static Item register(String name, Supplier<Item> item) {
                return baseRegister(name, item, Items::wrapItem);
            }
            private static <B extends Item> Supplier<Item> wrapItem(final B target) {
                return () -> new Item(new Item.Properties());
            }
        """.trimIndent())
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertTrue(output.contains("Function<net.minecraft.resources.Identifier, V>"), output)
        assertTrue(output.contains("Function<net.minecraft.resources.Identifier, Item>"), output)
        assertTrue(output.contains("Function<V, java.util.function.Function<net.minecraft.resources.Identifier, ? extends Item>>"), output)
        assertEquals(3, Regex("\\.setId\\(").findAll(output).count(), output)
    }
}
