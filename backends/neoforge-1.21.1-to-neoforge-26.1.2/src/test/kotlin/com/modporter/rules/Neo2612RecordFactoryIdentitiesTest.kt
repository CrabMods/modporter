// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.core.pipeline.PassResult
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612ConstructorIdentities
import com.modporter.rules.neoforge1211to2612.Neo2612Registrations
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612RecordFactoryIdentitiesTest {
    @TempDir lateinit var temp: Path

    private data class Fixture(
        val source: Path,
        val units: List<CompilationUnit>,
        val records: CompilationUnit,
        val constructors: Neo2612ConstructorIdentities,
        val types: CombinedTypeSolver
    )

    private fun put(root: Path, name: String, text: String): Path = root.resolve(name).also {
        it.parent.createDirectories()
        it.writeText(text.trimIndent() + "\n")
    }

    private fun helper(
        secondType: String = "Object",
        body: String = "return new Item(properties.jukeboxPlayable(key));",
        packageName: String = "com.modporter.generated.example.compat",
        className: String = "LegacyRecordItems"
    ) = """
        package $packageName;
        import net.minecraft.resources.ResourceKey;
        import net.minecraft.world.item.Item;
        import net.minecraft.world.item.JukeboxSong;
        public final class $className {
            private $className() {}
            public static Item create(int comparatorOutput, $secondType soundIdentity, Item.Properties properties,
                                      int durationTicks, ResourceKey<JukeboxSong> key) {
                $body
            }
        }
    """

    private fun records(factory: String = "LegacyRecordItems", sound: String = "new Object()", extra: String = "") = """
        package example;
        import com.modporter.generated.example.compat.$factory;
        import net.minecraft.resources.ResourceKey;
        import net.minecraft.world.item.Item;
        import net.minecraft.world.item.JukeboxSong;
        import net.neoforged.neoforge.registries.DeferredRegister;
        final class Records {
            static final DeferredRegister<Item> ITEMS = new DeferredRegister<>();
            static final ResourceKey<JukeboxSong> SONG_A = null;
            static final ResourceKey<JukeboxSong> SONG_B = null;
            static final Item FIRST = ITEMS.register("first", () ->
                $factory.create(2, $sound, new Item.Properties(), 400, SONG_A));
            static final Item SECOND = ITEMS.register("second", () ->
                $factory.create(6, $sound, new Item.Properties(), 2420, SONG_B));
            $extra
        }
    """

    private fun fixture(
        name: String,
        recordsSource: String = records(),
        helperSource: String = helper(),
        helperOwned: Boolean = true,
        helperPath: String = "com/modporter/generated/example/compat/LegacyRecordItems.java",
        extraSources: Map<String, String> = emptyMap()
    ): Fixture {
        val root = temp.resolve(name)
        val api = root.resolve("api")
        val source = root.resolve("src/main/java")
        put(api, "net/minecraft/resources/ResourceLocation.java", """
            package net.minecraft.resources;
            public record ResourceLocation(String path) {}
        """)
        put(api, "net/minecraft/resources/ResourceKey.java", """
            package net.minecraft.resources;
            public record ResourceKey<T>(String path) {
                public static <T> ResourceKey<T> create(Object registry, ResourceLocation id) {
                    return new ResourceKey<T>(id.path());
                }
            }
        """)
        put(api, "net/minecraft/core/registries/Registries.java", """
            package net.minecraft.core.registries;
            public final class Registries {
                public static final Object ITEM = new Object();
                public static final Object JUKEBOX_SONG = new Object();
            }
        """)
        put(api, "net/minecraft/world/item/JukeboxSong.java", "package net.minecraft.world.item; public final class JukeboxSong {}")
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            import net.minecraft.resources.ResourceKey;
            public class Item {
                public Item(Properties properties) {}
                public static class Properties {
                    public Properties jukeboxPlayable(ResourceKey<JukeboxSong> key) { return this; }
                    public Properties setId(ResourceKey<Item> key) { return this; }
                }
            }
        """)
        put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", """
            package net.neoforged.neoforge.registries;
            public class DeferredRegister<T> {
                public <I extends T> I register(String name, java.util.function.Supplier<I> factory) {
                    return factory.get();
                }
            }
        """)
        if (helperOwned) put(source, helperPath, helperSource) else put(api, helperPath, helperSource)
        put(source, "example/Records.java", recordsSource)
        extraSources.forEach { (path, value) -> put(source, path, value) }

        val types = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types))
        types.add(JavaParserTypeSolver(api, config))
        types.add(JavaParserTypeSolver(source, config))
        types.add(ReflectionTypeSolver())
        val parser = JavaParser(config)
        val units = Files.walk(source).use { paths ->
            paths.filter { it.extension == "java" }.sorted().toList().map { path ->
                parser.parse(path).result.orElseThrow()
            }
        }
        val recordUnit = units.single { it.getClassByName("Records").isPresent }
        return Fixture(source, units, recordUnit, Neo2612ConstructorIdentities(units), types)
    }

    private fun plan(fixture: Fixture): List<() -> Unit> =
        Neo2612Registrations.plan(fixture.records, fixture.constructors, fixture.types, fixture.units)

    private fun legacyCalls(unit: CompilationUnit): List<MethodCallExpr> = unit.findAll(MethodCallExpr::class.java)
        .filter { it.nameAsString == "create" && it.scope.map { scope -> scope.toString() == "LegacyRecordItems" }.orElse(false) }

    @Test fun `reviewed source helper keeps five-argument ABI and each shared call receives its own item identity`() {
        val fixture = fixture("admitted")
        val helperMethod = fixture.units.single { it.getClassByName("LegacyRecordItems").isPresent }
            .findAll(MethodDeclaration::class.java).single { it.nameAsString == "create" }
        val helperBefore = helperMethod.toString()
        assertEquals(
            listOf("int", "java.lang.Object", "net.minecraft.world.item.Item.Properties", "int",
                "net.minecraft.resources.ResourceKey<net.minecraft.world.item.JukeboxSong>"),
            helperMethod.parameters.map { it.type.resolve().describe() }
        )
        val calls = legacyCalls(fixture.records)
        assertEquals(2, calls.size)
        val before = calls.map { call -> call.arguments.map { it.toString() } }

        plan(fixture).forEach { it() }
        fixture.constructors.validate()

        val lambdas = fixture.records.findAll(LambdaExpr::class.java)
        assertEquals(2, lambdas.size)
        val ids = lambdas.map { it.parameters.single().nameAsString }
        assertEquals(2, ids.distinct().size)
        calls.forEachIndexed { index, call ->
            assertEquals(5, call.arguments.size)
            assertEquals(before[index][0], call.getArgument(0).toString())
            assertEquals(before[index][1], call.getArgument(1).toString())
            assertEquals(before[index][3], call.getArgument(3).toString())
            assertEquals(before[index][4], call.getArgument(4).toString())
            val identified = call.getArgument(2).asMethodCallExpr()
            assertEquals("setId", identified.nameAsString)
            assertEquals(before[index][2], identified.scope.orElseThrow().toString())
            assertEquals(
                "net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.ITEM, ${ids[index]})",
                identified.getArgument(0).toString()
            )
        }
        assertEquals(helperBefore, helperMethod.toString())
        assertFalse(helperMethod.toString().contains(".get()"))
    }

    @Test fun `malformed generated helpers and unreviewed cross-unit factories fail closed before edits`() {
        val cases = listOf(
            Triple("body", helper(body = "return new Item(properties);"), records()),
            Triple("signature", helper(secondType = "String"), records(sound = "\"sound\"")),
            Triple("ordinary", helper(packageName = "com.modporter.generated.example.compat", className = "OrdinaryFactory"),
                records(factory = "OrdinaryFactory"))
        )
        cases.forEach { (name, helperSource, recordsSource) ->
            val fixture = fixture(name, recordsSource, helperSource,
                helperPath = "com/modporter/generated/example/compat/${if (name == "ordinary") "OrdinaryFactory" else "LegacyRecordItems"}.java")
            val before = fixture.units.map { it.toString() }
            assertFailsWith<IllegalArgumentException> { plan(fixture) }
            assertEquals(before, fixture.units.map { it.toString() }, name)
        }

        val unowned = fixture("unowned", helperOwned = false)
        val before = unowned.units.map { it.toString() }
        val error = assertFailsWith<IllegalArgumentException> { plan(unowned) }
        assertContains(error.message.orEmpty(), "not source-owned")
        assertEquals(before, unowned.units.map { it.toString() })
    }

    @Test fun `validation rejects an exact generated factory call outside registration`() {
        val source = """
            package example;
            import com.modporter.generated.example.compat.LegacyRecordItems;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.JukeboxSong;
            final class Records {
                static Item loose(ResourceKey<JukeboxSong> key) {
                    return LegacyRecordItems.create(2, new Object(), new Item.Properties(), 400, key);
                }
            }
        """
        val fixture = fixture("outside", source)
        val before = fixture.units.map { it.toString() }
        val error = assertFailsWith<IllegalArgumentException> { fixture.constructors.validate() }
        assertContains(error.message.orEmpty(), "outside a registry factory")
        assertEquals(before, fixture.units.map { it.toString() })
    }

    @Test fun `actual rewritten calls preserve metadata evaluation and pass caller and song keys separately`() {
        val runtimeRecords = """
            package example;
            import com.modporter.generated.example.compat.LegacyRecordItems;
            import net.minecraft.world.item.Item;
            import net.neoforged.neoforge.registries.DeferredRegister;
            final class Records {
                static final DeferredRegister<Item> ITEMS = new DeferredRegister<>();
                static final Item FIRST = ITEMS.register("first", () -> LegacyRecordItems.create(
                    Probe.comparator("first"), Probe.sound("first"), Probe.properties("first"),
                    Probe.duration("first"), Probe.song("first")));
                static final Item SECOND = ITEMS.register("second", () -> LegacyRecordItems.create(
                    Probe.comparator("second"), Probe.sound("second"), Probe.properties("second"),
                    Probe.duration("second"), Probe.song("second")));
            }
        """
        val probe = """
            package example;
            import java.util.ArrayList;
            import java.util.List;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.JukeboxSong;
            public final class Probe {
                public static final List<String> EVENTS = new ArrayList<>();
                public static int forces;
                public static void event(String value) { EVENTS.add(value); }
                public static int comparator(String tag) { event("comparator:" + tag); return 2; }
                public static Object sound(String tag) { event("sound:" + tag); return new SoundIdentity(); }
                public static Item.Properties properties(String tag) { event("properties:" + tag); return new Item.Properties(tag); }
                public static int duration(String tag) { event("duration:" + tag); return 400; }
                public static ResourceKey<JukeboxSong> song(String tag) {
                    event("song:" + tag);
                    return ResourceKey.create(Registries.JUKEBOX_SONG, new ResourceLocation("song_" + tag));
                }
                public static final class SoundIdentity {
                    public Object get() { forces++; throw new AssertionError("sound identity was forced"); }
                }
            }
        """
        val fixture = fixture("runtime", runtimeRecords, extraSources = mapOf("example/Probe.java" to probe))
        plan(fixture).forEach { it() }
        fixture.constructors.validate()
        fixture.units.forEach { unit -> unit.storage.orElseThrow().path.writeText(unit.toString() + "\n") }
        execute(fixture.source)
    }

    private fun execute(source: Path) {
        val target = temp.resolve("runtime-target")
        put(target, "net/minecraft/resources/ResourceLocation.java", """
            package net.minecraft.resources;
            public record ResourceLocation(String path) {}
        """)
        put(target, "net/minecraft/resources/ResourceKey.java", """
            package net.minecraft.resources;
            public record ResourceKey<T>(String path) {
                public static <T> ResourceKey<T> create(Object registry, ResourceLocation id) {
                    return new ResourceKey<T>(id.path());
                }
            }
        """)
        put(target, "net/minecraft/core/registries/Registries.java", """
            package net.minecraft.core.registries;
            public final class Registries {
                public static final Object ITEM = new Object();
                public static final Object JUKEBOX_SONG = new Object();
            }
        """)
        put(target, "net/minecraft/world/item/JukeboxSong.java", "package net.minecraft.world.item; public final class JukeboxSong {}")
        put(target, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            import net.minecraft.resources.ResourceKey;
            public class Item {
                public final String tag, id, song;
                public Item(Properties properties) {
                    tag = properties.tag;
                    id = properties.id.path();
                    song = properties.song.path();
                    example.Probe.event("item:" + tag + ":" + id + ":" + song);
                }
                public static class Properties {
                    public final String tag;
                    public ResourceKey<Item> id;
                    public ResourceKey<JukeboxSong> song;
                    public Properties(String tag) { this.tag = tag; }
                    public Properties setId(ResourceKey<Item> key) {
                        id = key; example.Probe.event("setId:" + tag + ":" + key.path()); return this;
                    }
                    public Properties jukeboxPlayable(ResourceKey<JukeboxSong> key) {
                        song = key; example.Probe.event("jukebox:" + tag + ":" + key.path()); return this;
                    }
                    public Properties useItemDescriptionPrefix() { return this; }
                }
            }
        """)
        put(target, "net/neoforged/neoforge/registries/DeferredRegister.java", """
            package net.neoforged.neoforge.registries;
            public class DeferredRegister<T> {
                public <I extends T> I register(String name,
                        java.util.function.Function<net.minecraft.resources.ResourceLocation, I> factory) {
                    return factory.apply(new net.minecraft.resources.ResourceLocation(name));
                }
            }
        """)
        put(target, "example/Driver.java", """
            package example;
            public final class Driver {
                public static void verify() {
                    if (!Records.FIRST.tag.equals("first") || !Records.FIRST.id.equals("first") ||
                            !Records.FIRST.song.equals("song_first")) throw new AssertionError("first identity");
                    if (!Records.SECOND.tag.equals("second") || !Records.SECOND.id.equals("second") ||
                            !Records.SECOND.song.equals("song_second")) throw new AssertionError("second identity");
                    if (Probe.forces != 0) throw new AssertionError("sound forced " + Probe.forces);
                    String actual = String.join(",", Probe.EVENTS);
                    String expected = "comparator:first,sound:first,properties:first,setId:first:first,duration:first,song:first," +
                        "jukebox:first:song_first,item:first:first:song_first," +
                        "comparator:second,sound:second,properties:second,setId:second:second,duration:second,song:second," +
                        "jukebox:second:song_second,item:second:second:song_second";
                    if (!actual.equals(expected)) throw new AssertionError(actual);
                }
            }
        """)
        val classes = temp.resolve("runtime-classes").createDirectories()
        val sources = listOf(target, source).flatMap { root ->
            Files.walk(root).use { paths -> paths.filter { it.extension == "java" }.sorted().map { it.toString() }.toList() }
        }
        val output = ByteArrayOutputStream()
        val compiler = assertNotNull(ToolProvider.getSystemJavaCompiler())
        val exit = compiler.run(null, output, output,
            *(listOf("--release", "17", "-proc:none", "-encoding", "UTF-8", "-d", classes.toString()) + sources).toTypedArray())
        assertEquals(0, exit, output.toString())
        URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            loader.loadClass("example.Driver").getMethod("verify").invoke(null)
        }
    }

    @Test fun `Neo2612ApiTypesPass includes first-hop compat LegacyRecordItems while excluding v2612 helpers`() {
        val root = temp.resolve("api-types-compat-helper").createDirectories()
        val api = root.resolve("api")
        val source = root.resolve("mod")
        put(source, "gradle.properties", "mod_id=example\n")
        put(api, "net/minecraft/resources/ResourceLocation.java", "package net.minecraft.resources; public record ResourceLocation(String path) {}")
        put(api, "net/minecraft/resources/ResourceKey.java", """
            package net.minecraft.resources;
            public record ResourceKey<T>(String path) {
                public static <T> ResourceKey<T> create(Object registry, ResourceLocation id) {
                    return new ResourceKey<T>(id.path());
                }
            }
        """)
        put(api, "net/minecraft/core/registries/Registries.java", """
            package net.minecraft.core.registries;
            public final class Registries {
                public static final Object ITEM = new Object();
                public static final Object JUKEBOX_SONG = new Object();
            }
        """)
        put(api, "net/minecraft/world/item/JukeboxSong.java", "package net.minecraft.world.item; public final class JukeboxSong {}")
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            import net.minecraft.resources.ResourceKey;
            public class Item {
                public Item(Properties properties) {}
                public static class Properties {
                    public Properties jukeboxPlayable(ResourceKey<JukeboxSong> key) { return this; }
                    public Properties setId(ResourceKey<Item> key) { return this; }
                }
            }
        """)
        put(api, "net/neoforged/neoforge/registries/DeferredRegister.java", """
            package net.neoforged.neoforge.registries;
            public class DeferredRegister<T> {
                public <I extends T> I register(String name, java.util.function.Supplier<I> factory) {
                    return factory.get();
                }
            }
        """)
        val helperFile = put(source, "src/main/java/com/modporter/generated/example/compat/LegacyRecordItems.java", helper())
        val v2612Text = """
            package com.modporter.generated.example.v2612.items;
            public final class ExistingV2612Helper {}
        """.trimIndent() + "\n"
        val v2612File = put(source, "src/main/java/com/modporter/generated/example/v2612/items/ExistingV2612Helper.java", v2612Text)
        val recordsFile = put(source, "src/main/java/example/Records.java", records())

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
        val result: PassResult = Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertEquals(v2612Text, v2612File.readText())
        assertTrue(helperFile.readText().contains("public final class LegacyRecordItems"))
        assertTrue(recordsFile.readText().contains(".setId("), recordsFile.readText())
    }
}
