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
                public Properties stacksTo(int value) { return this; }
                public Properties durability(int value) { return this; }
            } }
        """)
        put(api, "net/minecraft/world/level/block/state/BlockBehaviour.java", """
            package net.minecraft.world.level.block.state;
            public class BlockBehaviour {
                public static <B extends net.minecraft.world.level.block.Block> java.util.function.Function<Properties,B> simpleCodec(java.util.function.Function<Properties,B> factory) { return factory; }
                public static class Properties {
                public static Properties of() { return new Properties(); }
                public static Properties ofFullCopy(Object block) { return new Properties(); }
                public Properties marker(int value) { return this; }
                public Properties strength(float value) { return this; }
                public Properties lightLevel(java.util.function.ToIntFunction<Object> level) { return this; }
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
    private fun run(libraries: List<Pair<List<String>, Path>> = emptyList()): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(
            PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        if (libraries.isEmpty()) return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        val nbt = com.modporter.rules.neoforge1211to2612.Neo2612NbtContracts().apply { this.libraries = libraries }
        return Neo2612ApiTypesPass(context, { config }, { solver }, nbt = nbt).apply(source)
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
                    public Properties stacksTo(int value) { marker += value; return this; }
                    public Properties durability(int value) { marker += value * 100; return this; }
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
                public static Properties ofFullCopy(Object block) { return new Properties(); }
                public Properties marker(int value) { marker = value; return this; }
                public Properties strength(float value) { marker += (int) value; return this; }
                public Properties lightLevel(java.util.function.ToIntFunction<Object> level) { marker += level.applyAsInt(null); return this; }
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
        // Constructor delegation inside an enum (nested in a class) or a record never constructs a registered Item.
        input("Kinds", """
            package example;
            class Kinds {
                enum Shade { DARK, LIGHT(2); final int level; Shade() { this(1); } Shade(int level) { this.level = level; } }
                record Pair(int a, int b) { Pair(int a) { this(a, a); } }
            }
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

    @Test fun `a property codec constructor named through an inherited member type over an on-demand import binds as javac binds it`() {
        // javac binds `Properties` to the inherited BlockBehaviour.Properties (JLS 6.4.1); JavaParser binds java.util.Properties.
        prepare("static Block LOG = BLOCKS.register(\"log\", () -> new Log());")
        input("Log", """
            package example;
            import java.util.*;
            class Log extends net.minecraft.world.level.block.Block {
                static final java.util.function.Function<net.minecraft.world.level.block.state.BlockBehaviour.Properties,Log> CODEC = simpleCodec(Log::new);
                Log(Properties properties) { super(properties); }
                Log() { super(net.minecraft.world.level.block.state.BlockBehaviour.Properties.of().marker(31)); }
            }
        """)
        val result = run()
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        execute("""
            if (!Registrations.LOG.key.equals("log") || Registrations.LOG.marker != 31) throw new AssertionError("registration");
        """)
        // The registered constructor is the codec's own and takes the inherited Properties: the id goes on the Properties at the
        // registration site, as vanilla Blocks#register does, and the constructor keeps its signature for the codec.
        prepare("static Block LOG = BLOCKS.register(\"log\", () -> new Log(net.minecraft.world.level.block.state.BlockBehaviour.Properties.of().marker(31)));")
        input("Log", """
            package example;
            import java.util.*;
            class Log extends net.minecraft.world.level.block.Block {
                static final java.util.function.Function<net.minecraft.world.level.block.state.BlockBehaviour.Properties,Log> CODEC = simpleCodec(Log::new);
                Log(Properties properties) { super(properties); }
            }
        """)
        val shared = run()
        assertTrue(shared.errors.isEmpty(), shared.errors.joinToString())
        assertTrue(source.resolve("src/main/java/example/Log.java").readText().contains("Log(Properties properties) { super(properties); }"))
        execute("""
            if (!Registrations.LOG.key.equals("log") || Registrations.LOG.marker != 31) throw new AssertionError("registration");
        """)
    }

    @Test fun `a registered codec constructor keeps its signature when its properties reach the platform constructor as the same object`() {
        // TwilightForest's shape: a Properties object shared by two registrations, a codec constructor that is also registered,
        // and a superclass that passes the Properties on through builder calls that return `this`.
        prepare("static final net.minecraft.world.level.block.state.BlockBehaviour.Properties PROPS = net.minecraft.world.level.block.state.BlockBehaviour.Properties.of().marker(5);",
            "static Block PLAIN = BLOCKS.register(\"plain\", () -> new Plain(PROPS));",
            "static Block CORE = BLOCKS.register(\"core\", () -> new Core(PROPS));",
            "static Item WAND = ITEMS.register(\"wand\", () -> new Wand(new Item.Properties().marker(2)));")
        input("Plain", """
            package example;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            class Plain extends net.minecraft.world.level.block.Block {
                static final java.util.function.Function<BlockBehaviour.Properties,Plain> CODEC = simpleCodec(Plain::new);
                Plain(BlockBehaviour.Properties properties) { super(properties); }
            }
        """)
        input("Magic", """
            package example;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            abstract class Magic extends net.minecraft.world.level.block.Block {
                protected Magic(BlockBehaviour.Properties properties) { super(properties.strength(2.0F).lightLevel((state) -> 15)); }
            }
        """)
        val core = """
            package example;
            import java.util.*;
            class Core extends Magic {
                static final java.util.function.Function<net.minecraft.world.level.block.state.BlockBehaviour.Properties,Core> CODEC = simpleCodec(Core::new);
                Core(Properties properties) { super(properties); }
            }
        """
        input("Core", core)
        input("Wand", """
            package example;
            class Wand extends net.minecraft.world.item.Item { Wand(Properties properties) { super(properties.stacksTo(1)); } }
        """)
        val result = run()
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(source.resolve("src/main/java/example/Core.java").readText().contains("Core(Properties properties) { super(properties); }"))
        assertTrue(result.notes.any { it.section == "26.1.2 registry constructor identities" && "`Core.java:4` `simpleCodec(Core::new)`" in it.text &&
            "platform-wide" in it.text && "This constructor is also the registered one" in it.text &&
            "Core(Properties) passes `properties` to Magic(BlockBehaviour.Properties), which passes `properties` through strength(...), lightLevel(...)" in it.text &&
            "to the platform constructor Block (as the 1.21.1 source names it)" in it.text }, result.notes.joinToString())
        assertTrue(result.notes.any { "`Plain.java:4` `simpleCodec(Plain::new)`" in it.text && "platform-wide" in it.text }, result.notes.joinToString())
        execute("""
            if (!Registrations.PLAIN.key.equals("plain") || !Registrations.CORE.key.equals("core")) throw new AssertionError("shared properties lost an ID");
            if (Registrations.PLAIN.marker != 5 || Registrations.CORE.marker != 22) throw new AssertionError("builder mutations changed");
            if (!Registrations.WAND.key.equals("wand") || Registrations.WAND.marker != 3) throw new AssertionError("item");
            var p = net.minecraft.world.level.block.state.BlockBehaviour.Properties.of().setId(
                net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.BLOCK, new net.minecraft.resources.Identifier("codec")));
            if (!Core.CODEC.apply(p).key.equals("codec")) throw new AssertionError("codec constructor changed");
        """)
        // A chain that copies the Properties, or calls a builder the 26.1.2 bytecode does not prove returns `this`, fails closed.
        for ((body, reason) in listOf(
            "super(net.minecraft.world.level.block.state.BlockBehaviour.Properties.ofFullCopy(null));" to "does not pass `properties` to",
            "super(properties.marker(3));" to "`marker` with 1 argument(s) is not a BlockBehaviour.Properties method the 26.1.2 bytecode proves returns the same object")) {
            prepare("static Block CORE = BLOCKS.register(\"core\", () -> new Core(net.minecraft.world.level.block.state.BlockBehaviour.Properties.of()));")
            input("Core", core.replace("super(properties);", body).replace("extends Magic", "extends net.minecraft.world.level.block.Block"))
            val before = snapshot()
            val refused = run()
            assertTrue(refused.errors.any { "Registered constructor properties are not proven to reach the 26.1.2 platform constructor as the same object" in it &&
                "Core(Properties)" in it && reason in it }, refused.errors.joinToString())
            assertEquals(before, snapshot())
        }
    }

    @Test fun `every registered constructor proves its properties reach the platform constructor through static helpers and Optional choices`() {
        // Aether AetherArmorMaterials / Create AllArmorMaterials#withDurability shape: `lookup(m).map(l -> p.durability(..)).orElse(p)`.
        val tables = """
            package example;
            import net.minecraft.world.item.Item;
            import java.util.Optional;
            final class Tables {
                enum Kind { HEAVY, LIGHT }
                private static Optional<Integer> durability(Kind kind) { return kind == Kind.HEAVY ? Optional.of(7) : Optional.empty(); }
                static Item.Properties withDurability(Item.Properties properties, Kind kind) {
                    return durability(kind).map(value -> properties.durability(value)).orElse(properties);
                }
                static Item.Properties single(Item.Properties properties, boolean stack) {
                    if (!stack) return properties;
                    return stack ? properties.stacksTo(1) : (properties);
                }
            }
        """
        val plate = """
            package example;
            import net.minecraft.world.item.Item;
            class Plate extends Item {
                Plate(Tables.Kind kind, Item.Properties properties) { super(Tables.single(Tables.withDurability(properties, kind), true)); }
            }
        """
        fun registrations() = prepare("static Item PLATE = ITEMS.register(\"plate\", () -> new Plate(Tables.Kind.HEAVY, new Item.Properties().marker(1)));",
            "static Item CLOTH = ITEMS.register(\"cloth\", () -> new Plate(Tables.Kind.LIGHT, new Item.Properties().marker(2)));")
        registrations()
        input("Tables", tables)
        input("Plate", plate)
        val result = run()
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(source.resolve("src/main/java/example/Plate.java").readText().contains(
            "Plate(Tables.Kind kind, Item.Properties properties) { super(Tables.single(Tables.withDurability(properties, kind), true)); }"))
        execute("""
            if (!Registrations.PLATE.key.equals("plate") || Registrations.PLATE.marker != 702) throw new AssertionError("helper chain");
            if (!Registrations.CLOTH.key.equals("cloth") || Registrations.CLOTH.marker != 3) throw new AssertionError("empty optional");
        """)
        // A helper that may return another object, a mapper result the 26.1.2 bytecode does not prove, or a reassigned parameter fails closed.
        for ((edited, reason) in listOf(
            tables.replace(".orElse(properties)", ".orElse(new Item.Properties())") to "and `new Item.Properties()` is not `properties`",
            tables.replace("properties.durability(value)", "properties.marker(value)") to
                "and `marker` with 1 argument(s) is not a Item.Properties method the 26.1.2 bytecode proves returns the same object",
            tables.replace("if (!stack) return properties;", "if (!stack) properties = new Item.Properties();") to
                "and the project helper Tables.single(Item.Properties, boolean) assigns its parameter `properties`")) {
            registrations()
            input("Tables", edited)
            input("Plate", plate)
            val before = snapshot()
            val refused = run()
            assertTrue(refused.errors.any { "Registered constructor properties are not proven to reach the 26.1.2 platform constructor as the same object" in it &&
                "Plate(Tables.Kind, Item.Properties)" in it && reason in it }, refused.errors.joinToString())
            assertEquals(before, snapshot())
        }
    }

    @Test fun `a linked library superclass constructor passes the registered properties on only in its exact bytecode shape`() {
        val props = "Lnet/minecraft/world/level/block/state/BlockBehaviour\$Properties;"
        // A ported library class as javac compiles `BaseHorizon(Properties p) { super(p); ... }` (MMLib 1.3.16 BaseHorizonBlock),
        // or one that builds its own Properties.
        fun library(name: String, exact: Boolean): Path {
            val file = javassist.bytecode.ClassFile(false, "example.lib.BaseHorizon", "net.minecraft.world.level.block.Block")
            file.addMethod(javassist.bytecode.MethodInfo(file.constPool, "<init>", "($props)V").also { info ->
                info.accessFlags = javassist.bytecode.AccessFlag.PUBLIC
                info.codeAttribute = javassist.bytecode.Bytecode(file.constPool, 2, 2).apply {
                    addAload(0)
                    if (exact) addAload(1) else addInvokestatic("net.minecraft.world.level.block.state.BlockBehaviour\$Properties", "of", "()$props")
                    addInvokespecial("net.minecraft.world.level.block.Block", "<init>", "($props)V")
                    addOpcode(javassist.bytecode.Opcode.RETURN)
                }.toCodeAttribute()
            })
            val bytes = java.io.ByteArrayOutputStream().also { file.write(java.io.DataOutputStream(it)) }.toByteArray()
            val jar = temp.resolve("$name-lib.jar")
            java.util.zip.ZipOutputStream(jar.outputStream()).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("example/lib/BaseHorizon.class")); zip.write(bytes); zip.closeEntry()
            }
            return jar
        }
        for ((name, exact) in listOf("exact" to true, "own" to false)) {
            prepare("static Block TATAMI = BLOCKS.register(\"tatami\", () -> new Tatami(net.minecraft.world.level.block.state.BlockBehaviour.Properties.of()));")
            put(api, "example/lib/BaseHorizon.java", """
                package example.lib;
                public class BaseHorizon extends net.minecraft.world.level.block.Block {
                    public BaseHorizon(net.minecraft.world.level.block.state.BlockBehaviour.Properties properties) { super(properties); }
                }
            """)
            input("Tatami", """
                package example;
                class Tatami extends example.lib.BaseHorizon {
                    static final java.util.function.Function<Properties,Tatami> CODEC = simpleCodec(Tatami::new);
                    Tatami(Properties prop) { super(prop.strength(1.0F)); }
                }
            """)
            val result = run(listOf(listOf("example.lib.") to library(name, exact)))
            if (exact) {
                assertTrue(result.errors.isEmpty(), result.errors.joinToString())
                assertTrue(result.notes.any { "Tatami(Properties) passes `prop` through strength(...)" in it.text &&
                    "to the linked library constructors example.lib.BaseHorizon (exact-lib.jar: aload_0, aload 1, invokespecial net.minecraft.world.level.block.Block.<init>($props)V)" in it.text &&
                    "which pass it unchanged to the 26.1.2 platform constructor Block" in it.text }, result.notes.joinToString())
            } else assertTrue(result.errors.any { "Registered constructor properties are not proven to reach the 26.1.2 platform constructor as the same object" in it &&
                "does not begin by passing its Properties parameter unchanged to its superclass constructor taking only it" in it }, result.errors.joinToString())
        }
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

    @Test fun `a public supplier wrapper whose callers are all in its unit takes the registry id with them`() {
        prepare(
            "public static <T extends Block> T register(String name, java.util.function.Supplier<T> block) { return BLOCKS.register(name, block); }",
            "static Block STONE = register(\"stone\", () -> new Block(net.minecraft.world.level.block.state.BlockBehaviour.Properties.of()));")
        val result = run()
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = source.resolve("src/main/java/example/Registrations.java").readText()
        assertTrue(output.contains("java.util.function.Function<net.minecraft.resources.Identifier, T> block"), output)
    }

    @Test fun `a supplier wrapper nothing calls keeps no 1_21_1 effect and takes the registry id`() {
        prepare("private static <T extends Block> T unused(String name, java.util.function.Supplier<T> block) { return BLOCKS.register(name, block); }")
        val result = run()
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = source.resolve("src/main/java/example/Registrations.java").readText()
        assertTrue(output.contains("java.util.function.Function<net.minecraft.resources.Identifier, T> block"), output)
    }

    @Test fun `a public supplier wrapper with a caller in another unit fails closed`() {
        prepare(
            "public static <T extends Block> T register(String name, java.util.function.Supplier<T> block) { return BLOCKS.register(name, block); }",
            "static Block STONE = register(\"stone\", () -> new Block(net.minecraft.world.level.block.state.BlockBehaviour.Properties.of()));")
        input("Other", """
            package example;
            import net.minecraft.world.level.block.Block;
            class Other { static Block DIRT = Registrations.register("dirt", () -> new Block(net.minecraft.world.level.block.state.BlockBehaviour.Properties.of())); }
        """)
        val failed = run()
        assertTrue(failed.errors.any { "Registry supplier wrapper needs private static source ownership" in it }, failed.errors.joinToString() +
            source.resolve("src/main/java/example/Registrations.java").readText() + source.resolve("src/main/java/example/Other.java").readText())
    }

    @Test fun `inherited Block Properties type resolves constructor identity cleanly`() {
        prepare()
        put(source, "src/main/java/example/Registrations.java", """
            package example;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            import net.neoforged.neoforge.registries.DeferredRegister;
            class Registrations {
                static DeferredRegister<Block> BLOCKS = new DeferredRegister<>();
                static Block DOOR = registerDoor();
                static Block registerDoor() {
                    final Block.Properties props = BlockBehaviour.Properties.of().strength(1.0F);
                    return BLOCKS.register("door", () -> new Block(props));
                }
            }
        """)
        val result = run()
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val out = source.resolve("src/main/java/example/Registrations.java").readText()
        assertTrue(out.contains("setId("), out)
    }

    @Test fun `simpleCodec zero-arg block lambda synthesizes private properties constructor and refuses stateful ctor`() {
        prepare("static Block PEEL = BLOCKS.register(\"peel\", () -> new Peel());")
        input("Peel", """
            package example;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            class Peel extends Block {
                static final java.util.function.Function<BlockBehaviour.Properties, Peel> CODEC = simpleCodec(p -> new Peel());
                Peel() { super(BlockBehaviour.Properties.of().strength(0.2F)); }
            }
        """)
        val accepted = run()
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        val peelOut = source.resolve("src/main/java/example/Peel.java").readText()
        assertTrue(peelOut.contains("simpleCodec(p -> new Peel(p))"), peelOut)
        assertTrue(peelOut.contains("private Peel(net.minecraft.world.level.block.state.BlockBehaviour.Properties modporterCodecProperties)"), peelOut)
        assertTrue(accepted.notes.any { it.section == "26.1.2 registry constructor identities" && "private (Properties) constructor" in it.text },
            accepted.notes.joinToString())

        source.resolve("src/main/java/example/Peel.java").deleteIfExists()
        prepare("static Block ANCHOR = BLOCKS.register(\"anchor\", () -> new Anchored());")
        input("Anchored", """
            package example;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            class Anchored extends Block {
                static final java.util.function.Function<BlockBehaviour.Properties, Anchored> CODEC = simpleCodec(p -> new Anchored());
                protected void registerDefaultState(Object s) {}
                Anchored() {
                    super(BlockBehaviour.Properties.of().strength(1.0F));
                    this.registerDefaultState(null);
                }
            }
        """)
        val anchoredRes = run()
        assertTrue(anchoredRes.errors.isEmpty(), anchoredRes.errors.joinToString())
        val anchoredOut = source.resolve("src/main/java/example/Anchored.java").readText()
        assertTrue(anchoredOut.contains("simpleCodec(p -> new Anchored(p))"), anchoredOut)
        assertTrue(anchoredOut.contains("private Anchored(net.minecraft.world.level.block.state.BlockBehaviour.Properties modporterCodecProperties)"), anchoredOut)
        assertTrue(anchoredOut.substringAfter("modporterCodecProperties").contains("this.registerDefaultState(null);"), anchoredOut)

        source.resolve("src/main/java/example/Anchored.java").deleteIfExists()
        prepare("static Block SAIL = BLOCKS.register(\"sail\", () -> new Sail(false));")
        input("Sail", """
            package example;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            class Sail extends Block {
                static final java.util.function.Function<BlockBehaviour.Properties, Sail> CODEC = simpleCodec(p -> new Sail(false));
                protected void registerDefaultState(Object s) {}
                Sail(boolean spectre) {
                    super(BlockBehaviour.Properties.of().strength(0.4F));
                    this.registerDefaultState(null);
                }
            }
        """)
        val sailRes = run()
        assertTrue(sailRes.errors.isEmpty(), sailRes.errors.joinToString())
        val sailOut = source.resolve("src/main/java/example/Sail.java").readText()
        assertTrue(sailOut.contains("simpleCodec(p -> new Sail(p))"), sailOut)
        assertTrue(sailOut.contains("private Sail(net.minecraft.world.level.block.state.BlockBehaviour.Properties modporterCodecProperties)"), sailOut)

        source.resolve("src/main/java/example/Sail.java").deleteIfExists()
        prepare("static Block STATEFUL = BLOCKS.register(\"stateful\", () -> new Stateful());")
        input("Stateful", """
            package example;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            class Stateful extends Block {
                int flag;
                static final java.util.function.Function<BlockBehaviour.Properties, Stateful> CODEC = simpleCodec(p -> new Stateful());
                Stateful() { super(BlockBehaviour.Properties.of()); this.flag = 1; }
            }
        """)
        val refused = run()
        assertTrue(refused.errors.any { "escapes registration identity" in it }, refused.errors.joinToString())
    }
}
