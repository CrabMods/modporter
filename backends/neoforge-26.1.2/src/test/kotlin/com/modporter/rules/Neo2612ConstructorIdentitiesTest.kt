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
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612ConstructorIdentitiesTest {
    @TempDir lateinit var temp: Path
    private val source get() = temp.resolve("input")
    private val api get() = temp.resolve("source-api")
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also {
        it.parent.createDirectories(); it.writeText(value.trimIndent())
    }
    private fun input(name: String, value: String) = put(source, "src/main/java/example/$name.java", value)
    private fun prepare(vararg registrations: String) {
        put(source, "gradle.properties", "mod_id=example\n")
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public class ResourceLocation {}")
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            public class Item { public Item(Properties p) {} public static class Properties {
                public Properties marker(int value) { return this; }
            } }
        """)
        put(api, "net/minecraft/world/level/block/state/BlockBehaviour.java", """
            package net.minecraft.world.level.block.state;
            public class BlockBehaviour {
                public static <B extends net.minecraft.world.level.block.Block> java.util.function.Function<Properties,B> simpleCodec(java.util.function.Function<Properties,B> factory) { return factory; }
                public static class Properties {
                public static Properties of() { return new Properties(); }
                public Properties marker(int value) { return this; }
            } }
        """)
        put(api, "net/minecraft/world/level/block/Block.java", """
            package net.minecraft.world.level.block;
            import net.minecraft.world.level.block.state.BlockBehaviour.Properties;
            public class Block extends net.minecraft.world.level.block.state.BlockBehaviour {
                public Block(Properties properties) {}
            }
        """)
        put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", """
            package net.neoforged.neoforge.registries;
            public class DeferredRegister<T> {
                public <I extends T> I register(String name, java.util.function.Supplier<I> factory) { return null; }
                public <I extends T> I register(String name, java.util.function.Function<net.minecraft.resources.ResourceLocation,I> factory) { return null; }
            }
        """)
        input("Registrations", """
            package example;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.block.Block;
            import net.neoforged.neoforge.registries.DeferredRegister;
            class Registrations {
                static DeferredRegister<Item> ITEMS = new DeferredRegister<>();
                static DeferredRegister<Block> BLOCKS = new DeferredRegister<>();
                ${registrations.joinToString("\n")}
            }
        """)
    }
    private fun run(): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
    }
    private fun snapshot() = Files.walk(source).use { paths -> paths.filter { it.isRegularFile() }
        .toList().associate { source.relativize(it).toString() to it.readText() } }

    private fun execute(driver: String) {
        val target = temp.resolve("target-api")
        put(target, "net/minecraft/resources/Identifier.java", "package net.minecraft.resources; public record Identifier(String path) {}")
        put(target, "net/minecraft/resources/ResourceKey.java", """
            package net.minecraft.resources;
            public record ResourceKey<T>(Identifier id) {
                public static <T> ResourceKey<T> create(Object registry, Identifier id) { return new ResourceKey<T>(id); }
            }
        """)
        put(target, "net/minecraft/core/registries/Registries.java", """
            package net.minecraft.core.registries;
            public class Registries { public static final Object ITEM = new Object(), BLOCK = new Object(); }
        """)
        put(target, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            public class Item {
                public final String key; public final int marker;
                public Item(Properties p) { if (p.id == null) throw new AssertionError("missing item ID"); key = p.id.id().path(); marker = p.marker; }
                public static class Properties {
                    net.minecraft.resources.ResourceKey<Item> id; int marker;
                    public Properties marker(int value) { marker = value; return this; }
                    public Properties setId(net.minecraft.resources.ResourceKey<Item> id) { this.id = id; return this; }
                }
            }
        """)
        put(target, "net/minecraft/world/level/block/state/BlockBehaviour.java", """
            package net.minecraft.world.level.block.state;
            public class BlockBehaviour {
                public static <B extends net.minecraft.world.level.block.Block> java.util.function.Function<Properties,B> simpleCodec(java.util.function.Function<Properties,B> factory) { return factory; }
                public static class Properties {
                public net.minecraft.resources.ResourceKey<net.minecraft.world.level.block.Block> id;
                public int marker;
                public static Properties of() { return new Properties(); }
                public Properties marker(int value) { marker = value; return this; }
                public Properties setId(net.minecraft.resources.ResourceKey<net.minecraft.world.level.block.Block> id) { this.id = id; return this; }
            } }
        """)
        put(target, "net/minecraft/world/level/block/Block.java", """
            package net.minecraft.world.level.block;
            import net.minecraft.world.level.block.state.BlockBehaviour.Properties;
            public class Block extends net.minecraft.world.level.block.state.BlockBehaviour {
                public final String key; public final int marker;
                public Block(Properties p) { if (p.id == null) throw new AssertionError("missing block ID"); key = p.id.id().path(); marker = p.marker; }
            }
        """)
        put(target, "net/neoforged/neoforge/registries/DeferredRegister.java", """
            package net.neoforged.neoforge.registries;
            public class DeferredRegister<T> {
                public <I extends T> I register(String name, java.util.function.Supplier<I> factory) { throw new AssertionError("untransported supplier"); }
                public <I extends T> I register(String name, java.util.function.Function<net.minecraft.resources.Identifier,I> factory) {
                    return factory.apply(new net.minecraft.resources.Identifier(name));
                }
            }
        """)
        put(target, "example/Driver.java", "package example; public class Driver { public static void verify() { $driver } }")
        val classes = temp.resolve("classes").createDirectories()
        val files = listOf(target, source.resolve("src/main/java")).flatMap { root ->
            Files.walk(root).use { it.filter { p -> p.extension == "java" }.map { p -> p.toString() }.toList() }
        }
        val compiler = assertNotNull(ToolProvider.getSystemJavaCompiler())
        val output = java.io.ByteArrayOutputStream()
        val exit = compiler.run(null, output, output, *(listOf("-d", classes.toString(), "-proc:none") + files).toTypedArray())
        assertEquals(0, exit, output.toString())
        URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            loader.loadClass("example.Driver").getMethod("verify").invoke(null)
        }
    }

    @Test fun `shared constructor references carry distinct IDs through this and super source chains`() {
        prepare("static Item FIRST = ITEMS.register(\"first\", Trinket::new);",
            "static Item SECOND = ITEMS.register(\"second\", Trinket::new);")
        input("BaseTrinket", """
            package example;
            import net.minecraft.world.item.Item;
            class BaseTrinket extends Item { BaseTrinket() { super(new Item.Properties().marker(17)); } }
        """)
        input("Trinket", """
            package example;
            class Trinket extends BaseTrinket {
                final int observed;
                Trinket() { this(4); }
                private Trinket(int value) { super(); observed = value; }
            }
        """)
        input("Arrays", """
            package example;
            class Arrays { Object[] values(java.util.stream.Stream<String> stream) { return stream.toArray(String[]::new); } }
        """)
        val result = run()
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        execute("""
            if (!Registrations.FIRST.key.equals("first") || !Registrations.SECOND.key.equals("second")) throw new AssertionError("shared ID");
            if (Registrations.FIRST.marker != 17 || ((Trinket)Registrations.FIRST).observed != 4) throw new AssertionError("changed constructor behavior");
        """)
    }

    @Test fun `native property codec constructor remains separate from the registered default constructor`() {
        prepare("static Block TIMBER = BLOCKS.register(\"timber\", () -> new Timber());")
        input("Timber", """
            package example;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockBehaviour.Properties;
            class Timber extends Block {
                static final java.util.function.Function<Properties,Timber> CODEC = simpleCodec(Timber::new);
                Timber(Properties properties) { super(properties); }
                Timber() { super(Properties.of().marker(23)); }
            }
        """)
        val result = run()
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        execute("""
            if (!Registrations.TIMBER.key.equals("timber") || Registrations.TIMBER.marker != 23) throw new AssertionError("registration");
            var p = net.minecraft.world.level.block.state.BlockBehaviour.Properties.of().marker(29).setId(
                net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.BLOCK, new net.minecraft.resources.Identifier("codec")));
            var decoded = Timber.CODEC.apply(p);
            if (!decoded.key.equals("codec") || decoded.marker != 29) throw new AssertionError("codec constructor changed");
        """)
    }

    @Test fun `unregistered constructor callers and references refuse the entire project before writes`() {
        for (outside in listOf("static Object OUTSIDE = new Trinket();", "static java.util.function.Supplier<Trinket> OUTSIDE = Trinket::new;")) {
            prepare("static Item FIRST = ITEMS.register(\"first\", Trinket::new);")
            input("Trinket", """
                package example;
                class Trinket extends net.minecraft.world.item.Item { Trinket() { super(new Properties()); } }
            """)
            input("Outside", "package example; class Outside { $outside }")
            val before = snapshot()
            val result = run()
            assertTrue(result.errors.any { "escapes registration identity" in it }, result.errors.joinToString())
            assertEquals(before, snapshot())
        }
    }

    @Test fun `identity parameter collision is refused without partial edits`() {
        prepare("static Item FIRST = ITEMS.register(\"first\", () -> new Trinket());")
        input("Trinket", """
            package example;
            import net.minecraft.resources.ResourceLocation;
            class Trinket extends net.minecraft.world.item.Item {
                Trinket() { super(new Properties()); }
                Trinket(ResourceLocation id) { super(new Properties()); }
            }
        """)
        val before = snapshot()
        val result = run()
        assertTrue(result.errors.any { "collide" in it }, result.errors.joinToString())
        assertEquals(before, snapshot())
    }
}
