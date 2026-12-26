// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612DatagenRegistries
import com.modporter.rules.neoforge1211to2612.Neo2612PrintedSource
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.*
import kotlin.test.*

class Neo2612JukeboxDatagenTest {
    @TempDir lateinit var temp: Path

    private fun put(root: Path, name: String, text: String): Path = root.resolve(name).also {
        it.parent.createDirectories()
        it.writeText(text.trimIndent() + "\n")
    }

    private data class Fixture(
        val root: Path,
        val parser: JavaParser,
        val units: List<CompilationUnit>,
        val byPath: Map<String, CompilationUnit>
    )

    private fun fixture(
        name: String,
        sources: Map<String, String> = positiveSources(),
        songs: Map<String, String> = canonicalSongs(),
        patterns: Map<String, String> = emptyMap()
    ): Fixture {
        val root = temp.resolve(name).createDirectories()
        put(root, "gradle.properties", "mod_id=example")
        val api = root.resolve("api")
        plannerApi().forEach { (path, text) -> put(api, path, text) }
        sources.forEach { (path, text) -> put(root.resolve("src/main/java"), path, text) }
        songs.forEach { (path, text) -> put(root, path, text) }
        patterns.forEach { (path, text) -> put(root, path, text) }
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config))
        solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config))
        solver.add(ReflectionTypeSolver())
        val parser = JavaParser(config)
        val byPath = sources.mapValues { (path, _) ->
            parser.parse(root.resolve("src/main/java").resolve(path)).result.orElseThrow().also(LexicalPreservingPrinter::setup)
        }
        return Fixture(root, parser, byPath.values.toList(), byPath)
    }

    private fun plannerApi() = mapOf(
        "net/minecraft/core/Registry.java" to "package net.minecraft.core; public interface Registry<T> {}",
        "net/minecraft/resources/Identifier.java" to """
            package net.minecraft.resources;
            public final class Identifier {
                public static Identifier parse(String value) { return null; }
                public static Identifier fromNamespaceAndPath(String namespace, String path) { return null; }
                public static Identifier withDefaultNamespace(String path) { return null; }
            }
        """,
        "net/minecraft/resources/ResourceLocation.java" to """
            package net.minecraft.resources;
            public final class ResourceLocation {
                public static ResourceLocation parse(String value) { return null; }
                public static ResourceLocation fromNamespaceAndPath(String namespace, String path) { return null; }
                public static ResourceLocation withDefaultNamespace(String path) { return null; }
            }
        """,
        "net/minecraft/resources/ResourceKey.java" to """
            package net.minecraft.resources;
            public final class ResourceKey<T> {
                public static <T> ResourceKey<T> create(
                    ResourceKey<? extends net.minecraft.core.Registry<T>> registry, Object id
                ) { return null; }
            }
        """,
        "net/minecraft/core/registries/Registries.java" to """
            package net.minecraft.core.registries;
            public final class Registries {
                public static final net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<net.minecraft.world.item.JukeboxSong>> JUKEBOX_SONG = null;
            }
        """,
        "net/minecraft/world/item/JukeboxSong.java" to "package net.minecraft.world.item; public final class JukeboxSong {}",
        "net/minecraft/world/item/Item.java" to """
            package net.minecraft.world.item;
            public class Item {
                public static class Properties {
                    public Properties jukeboxPlayable(net.minecraft.resources.ResourceKey<JukeboxSong> song) { return this; }
                }
            }
        """,
        "net/minecraft/world/item/crafting/Ingredient.java" to
            "package net.minecraft.world.item.crafting; public final class Ingredient {}",
        "net/minecraft/data/recipes/RecipeCategory.java" to
            "package net.minecraft.data.recipes; public enum RecipeCategory { TOOLS }",
        "net/minecraft/data/recipes/SmithingTrimRecipeBuilder.java" to """
            package net.minecraft.data.recipes;
            public final class SmithingTrimRecipeBuilder {
                public static SmithingTrimRecipeBuilder smithingTrim(
                    net.minecraft.world.item.crafting.Ingredient template,
                    net.minecraft.world.item.crafting.Ingredient base,
                    net.minecraft.world.item.crafting.Ingredient addition,
                    RecipeCategory category
                ) { return new SmithingTrimRecipeBuilder(); }
            }
        """,
        "net/minecraft/core/HolderLookup.java" to "package net.minecraft.core; public final class HolderLookup { public static final class Provider {} }",
        "net/minecraft/core/RegistrySetBuilder.java" to """
            package net.minecraft.core;
            public final class RegistrySetBuilder {
                public <T> RegistrySetBuilder add(net.minecraft.resources.ResourceKey<? extends Registry<T>> key, Object bootstrap) { return this; }
            }
        """,
        "net/neoforged/neoforge/data/event/GatherDataEvent.java" to """
            package net.neoforged.neoforge.data.event;
            public class GatherDataEvent {
                public java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> getLookupProvider() { return null; }
                public void createDatapackRegistryObjects(net.minecraft.core.RegistrySetBuilder builder, java.util.Set<String> namespaces) {}
                public static class Client extends GatherDataEvent {}
                public static class Server extends GatherDataEvent {}
            }
        """
    )
    private fun positiveSources(dataSource: String = DATA_SOURCE) = linkedMapOf(
        "example/Songs.java" to """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.Identifier;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.JukeboxSong;
            import com.modporter.generated.example.compat.LegacyRecordItems;
            final class Songs {
                static final String NAMESPACE = "exam" + "ple";
                static final String PREFIX = NAMESPACE + ":";
                static final ResourceKey<JukeboxSong> TWO = ResourceKey.create(
                    Registries.JUKEBOX_SONG, Identifier.fromNamespaceAndPath("example", "genuine2"));
                static final ResourceKey<JukeboxSong> THREE = ResourceKey.create(
                    Registries.JUKEBOX_SONG, ResourceLocation.parse(PREFIX + "genuine3"));
                static final ResourceKey<JukeboxSong> FOUR = ResourceKey.create(
                    Registries.JUKEBOX_SONG, Identifier.parse(NAMESPACE + ":" + "genuine4"));
                static final ResourceKey<JukeboxSong> FIVE = ResourceKey.create(
                    Registries.JUKEBOX_SONG, Identifier.fromNamespaceAndPath(NAMESPACE, "genuine5"));
                static final Item.Properties DIRECT = new Item.Properties().jukeboxPlayable(
                    ResourceKey.create(Registries.JUKEBOX_SONG, Identifier.parse("example:genuine1")));
                static final Object RECORD_TWO = LegacyRecordItems.create(4, new Object(), new Item.Properties(), 425, TWO);
                static final Object RECORD_THREE = LegacyRecordItems.create(7, new Object(), new Item.Properties(), 640, THREE);
                static final Object RECORD_FOUR = LegacyRecordItems.create(11, new Object(), new Item.Properties(), 875, FOUR);
                static final Object RECORD_FIVE = LegacyRecordItems.create(15, new Object(), new Item.Properties(), 1083, FIVE);
            }
        """,
        "com/modporter/generated/example/compat/LegacyRecordItems.java" to """
            package com.modporter.generated.example.compat;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.JukeboxSong;
            public final class LegacyRecordItems {
                public static Object create(
                    int comparator, Object sound, Item.Properties properties, int ticks,
                    ResourceKey<JukeboxSong> song
                ) {
                    return properties.jukeboxPlayable(song);
                }
            }
        """,
        "example/Data.java" to dataSource
    )

    private fun canonicalSongs(root: String = "src/main/resources", count: Int = 5): Map<String, String> {
        val values = listOf(
            Triple("genuine1", "10.5", 1),
            Triple("genuine2", "21.25", 4),
            Triple("genuine3", "32", 7),
            Triple("genuine4", "43.75", 11),
            Triple("genuine5", "54.125", 15)
        )
        return values.take(count).associate { (id, seconds, comparator) ->
            "$root/data/example/jukebox_song/$id.json" to """
                {
                  "sound_event": "example:music.$id",
                  "description": { "translate": "jukebox_song.example.$id" },
                  "length_in_seconds": $seconds,
                  "comparator_output": $comparator
                }
            """
        }
    }

    private fun canonicalTrimPattern() = mapOf(
        "src/main/resources/data/example/trim_pattern/genuine.json" to """
            {
              "asset_id": "example:visual_genuine",
              "template_item": "example:genuine_template",
              "description": { "translate": "trim_pattern.example.genuine" },
              "decal": true
            }
        """
    )

    private fun trimRecipeSource() = mapOf(
        "example/Recipes.java" to """
            package example;
            import net.minecraft.data.recipes.RecipeCategory;
            import net.minecraft.data.recipes.SmithingTrimRecipeBuilder;
            import net.minecraft.world.item.crafting.Ingredient;
            final class Recipes {
                static void build(Ingredient template, Ingredient base, Ingredient addition) {
                    SmithingTrimRecipeBuilder.smithingTrim(template, base, addition, RecipeCategory.TOOLS);
                }
            }
        """
    )
    @Test fun `planner inserts one shared patched lookup before every direct consumer and replays idempotently`() {
        val fixture = fixture("positive")
        val data = fixture.byPath.getValue("example/Data.java")
        val method = data.findFirst(MethodDeclaration::class.java) { it.nameAsString == "gather" }.orElseThrow()
        val body = method.body.orElseThrow()
        val originalStatements = body.statements.toList()
        val before = fixture.units.map(LexicalPreservingPrinter::print)

        val planner = Neo2612DatagenRegistries(fixture.root, fixture.units)
        assertEquals(before, fixture.units.map(LexicalPreservingPrinter::print), "planning must not mutate source")
        val plans = fixture.units.associateWith(planner::plan)
        assertEquals(1, plans.values.sumOf { it.size })
        assertEquals(1, plans.getValue(data).size)
        plans.values.flatten().forEach { it() }

        assertSame(body, method.body.orElseThrow())
        assertEquals(originalStatements.size + 1, body.statements.size)
        assertSame(originalStatements[0], body.getStatement(0))
        originalStatements.drop(1).forEachIndexed { index, statement ->
            assertSame(statement, body.getStatement(index + 2))
        }
        assertEquals(
            "java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> modporterDatagenLookup = " +
                "com.modporter.generated.example.v2612.datagen.LegacyDatagenRegistries.enrich(event.getLookupProvider());",
            body.getStatement(1).toString()
        )
        assertTrue(body.getStatement(2).toString().contains("shared = modporterDatagenLookup"))
        assertEquals("consume(modporterDatagenLookup);", body.getStatement(3).toString())
        assertEquals(1, method.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java)
            .count { it.nameAsString == "getLookupProvider" })

        val printed = Neo2612PrintedSource.restoreLostComments(
            data, LexicalPreservingPrinter.print(data), fixture.parser
        ).first
        Neo2612PrintedSource.verify(data, printed, fixture.parser)
        assertTrue(printed.contains("The lookup future is shared by both native initializers."), printed)
        assertTrue(printed.indexOf("LegacyDatagenRegistries.enrich(event.getLookupProvider())") <
            printed.indexOf("shared = modporterDatagenLookup"))
        assertTrue(printed.contains("consume(modporterDatagenLookup);"), printed)
        assertTrue(printed.contains("consume(shared);"), printed)
        assertTrue(printed.contains("System.out.println(\"after\");"), printed)

        val expectedPath = fixture.root.resolve(
            "src/main/java/com/modporter/generated/example/v2612/datagen/LegacyDatagenRegistries.java"
        )
        val generated = planner.generated()
        assertEquals(setOf(expectedPath), generated.keys)
        val helper = generated.getValue(expectedPath)
        val entries = listOf(
            "registerJukeboxSong(context, \"example:genuine1\", \"example:music.genuine1\", \"jukebox_song.example.genuine1\", 10.5F, 1);",
            "registerJukeboxSong(context, \"example:genuine2\", \"example:music.genuine2\", \"jukebox_song.example.genuine2\", 21.25F, 4);",
            "registerJukeboxSong(context, \"example:genuine3\", \"example:music.genuine3\", \"jukebox_song.example.genuine3\", 32.0F, 7);",
            "registerJukeboxSong(context, \"example:genuine4\", \"example:music.genuine4\", \"jukebox_song.example.genuine4\", 43.75F, 11);",
            "registerJukeboxSong(context, \"example:genuine5\", \"example:music.genuine5\", \"jukebox_song.example.genuine5\", 54.125F, 15);"
        )
        entries.forEach { assertTrue(helper.contains(it), helper) }
        assertEquals(entries.map(helper::indexOf), entries.map(helper::indexOf).sorted())
        assertTrue(helper.contains("RegistrySetBuilder builder = new RegistrySetBuilder();"), helper)
        assertTrue(helper.contains("builder.add(net.minecraft.core.registries.Registries.JUKEBOX_SONG, " +
            "LegacyDatagenRegistries::bootstrapJukeboxSongs);"), helper)
        assertTrue(helper.contains("private static void bootstrapJukeboxSongs("), helper)
        assertTrue(helper.contains("private static void registerJukeboxSong("), helper)
        assertTrue(helper.contains("RegistryPatchGenerator.createLookup("), helper)
        assertTrue(helper.contains(", builder)"), helper)
        assertTrue(helper.contains("thenApply(RegistrySetBuilder.PatchedRegistries::full)"), helper)
        assertFalse(helper.contains("createDatapackRegistryObjects"), helper)
        assertFalse(helper.contains("GatherDataEvent"), helper)
        assertFalse(helper.contains("DataProvider"), helper)
        assertTrue(helper.contains("sounds.getOrThrow(sound)"), helper)
        val notes = planner.notes().associateBy { it.section }
        assertEquals(setOf("Jukebox-song datagen lookup", "Shared datagen registry lookup"), notes.keys)
        assertTrue(notes.getValue("Jukebox-song datagen lookup").text.contains("real sound-event holders"))
        assertTrue(notes.getValue("Shared datagen registry lookup").text.contains("one native registry lookup future"))

        val replay = Neo2612DatagenRegistries(fixture.root, fixture.units)
        assertTrue(fixture.units.all { replay.plan(it).isEmpty() })
        assertEquals(generated, replay.generated())

        val reparsed = fixture("positive-reparsed", positiveSources(printed))
        val printedReplay = Neo2612DatagenRegistries(reparsed.root, reparsed.units)
        assertTrue(reparsed.units.all { printedReplay.plan(it).isEmpty() })
        assertEquals(helper, printedReplay.generated().values.single())
    }

    @Test fun `lookup local avoids source names and every direct getter uses the suffixed future`() {
        val source = """
            package example;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.neoforged.neoforge.data.event.GatherDataEvent;
            final class Data {
                static void gather(GatherDataEvent event) {
                    int modporterDatagenLookup = 7;
                    CompletableFuture<HolderLookup.Provider> first = event.getLookupProvider();
                    consume(event.getLookupProvider());
                    if (modporterDatagenLookup != 7) throw new AssertionError();
                }
                static void consume(CompletableFuture<HolderLookup.Provider> lookup) {}
            }
        """
        val fixture = fixture("lookup-name-collision", positiveSources(source))
        val data = fixture.byPath.getValue("example/Data.java")
        val planner = Neo2612DatagenRegistries(fixture.root, fixture.units)
        fixture.units.associateWith(planner::plan).values.flatten().forEach { it() }
        val printed = Neo2612PrintedSource.restoreLostComments(
            data, LexicalPreservingPrinter.print(data), fixture.parser
        ).first
        Neo2612PrintedSource.verify(data, printed, fixture.parser)
        assertTrue(printed.contains("modporterDatagenLookup1 = com.modporter.generated.example.v2612.datagen." +
            "LegacyDatagenRegistries.enrich(event.getLookupProvider())"), printed)
        assertTrue(printed.contains("first = modporterDatagenLookup1"), printed)
        assertTrue(printed.contains("consume(modporterDatagenLookup1);"), printed)
        assertTrue(printed.contains("modporterDatagenLookup != 7"), printed)
        assertEquals(1, data.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java)
            .count { it.nameAsString == "getLookupProvider" })
    }

    @Test fun `runtime pack song keys need no static registry bootstrap`() {
        val source = mapOf("example/Discs.java" to """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.Item;

            class Discs {
                record Disc(ResourceLocation song) {}
                static Item.Properties create(Disc disc) {
                    return new Item.Properties().jukeboxPlayable(ResourceKey.create(Registries.JUKEBOX_SONG, disc.song()));
                }
            }
        """)
        val f = fixture("runtime-pack-song", sources = source, songs = emptyMap())
        val family = com.modporter.rules.neoforge1211to2612.Neo2612JukeboxDatagen(f.root, f.units)
        assertNull(family.bootstrap())
        assertContains(LexicalPreservingPrinter.print(f.units.single()), "Registries.JUKEBOX_SONG, disc.song()")
    }

    @Test fun `unreferenced projects and unmatched library keys are no-ops without generated ownership`() {
        val plain = fixture(
            "plain",
            mapOf("example/Plain.java" to "package example; final class Plain { int value = 1; }"),
            emptyMap()
        )
        Files.delete(plain.root.resolve("gradle.properties"))
        val first = Neo2612DatagenRegistries(plain.root, plain.units)
        assertTrue(plain.units.all { first.plan(it).isEmpty() })
        assertTrue(first.generated().isEmpty())
        assertTrue(first.notes().isEmpty())

        val library = fixture(
            "library",
            mapOf("example/LibraryUse.java" to """
                package example;
                import net.minecraft.core.registries.Registries;
                import net.minecraft.resources.Identifier;
                import net.minecraft.resources.ResourceKey;
                import net.minecraft.world.item.Item;
                final class LibraryUse {
                    static final Item.Properties VALUE = new Item.Properties().jukeboxPlayable(
                        ResourceKey.create(Registries.JUKEBOX_SONG, Identifier.parse("othermod:library_song")));
                }
            """),
            emptyMap()
        )
        val second = Neo2612DatagenRegistries(library.root, library.units)
        assertTrue(library.units.all { second.plan(it).isEmpty() })
        assertTrue(second.generated().isEmpty())
        assertTrue(second.notes().isEmpty())
    }

    private fun assertRefuses(fixture: Fixture, message: String, action: (Fixture) -> Unit = {
        Neo2612DatagenRegistries(it.root, it.units)
    }) {
        val before = fixture.units.map(LexicalPreservingPrinter::print)
        val failure = assertFailsWith<IllegalArgumentException> { action(fixture) }
        assertTrue(failure.message.orEmpty().contains(message, ignoreCase = true), failure.message)
        assertEquals(before, fixture.units.map(LexicalPreservingPrinter::print), "refusal must preserve every source unit")
    }

    @Test fun `ambiguous resources bridges and lookup wiring refuse without source mutation`() {
        assertRefuses(fixture("missing", songs = canonicalSongs(count = 4)), "no canonical")

        fixture("malformed").also { f ->
            put(f.root, "src/main/resources/data/example/jukebox_song/genuine3.json", "{")
            assertRefuses(f, "JSON object")
        }
        fixture("extra-field").also { f ->
            put(f.root, "src/main/resources/data/example/jukebox_song/genuine3.json", """
                {
                  "sound_event": "example:music.genuine3",
                  "description": { "translate": "jukebox_song.example.genuine3" },
                  "length_in_seconds": 32,
                  "comparator_output": 7,
                  "neoforge:conditions": []
                }
            """)
            assertRefuses(f, "unrecognized fields")
        }
        fixture("complex-description").also { f ->
            put(f.root, "src/main/resources/data/example/jukebox_song/genuine3.json", """
                {
                  "sound_event": "example:music.genuine3",
                  "description": { "translate": "jukebox_song.example.genuine3", "fallback": "Genuine" },
                  "length_in_seconds": 32,
                  "comparator_output": 7
                }
            """)
            assertRefuses(f, "description")
        }
        fixture("duplicate").also { f ->
            put(
                f.root,
                "src/generated/resources/data/example/jukebox_song/genuine1.json",
                canonicalSongs().getValue("src/main/resources/data/example/jukebox_song/genuine1.json")
            )
            assertRefuses(f, "more than one resource root")
        }
        val splitSongs = canonicalSongs(count = 2) + canonicalSongs("src/generated/resources")
            .filterKeys { it.endsWith("genuine3.json") || it.endsWith("genuine4.json") || it.endsWith("genuine5.json") }
        assertRefuses(fixture("split", songs = splitSongs), "src/generated")
        assertRefuses(fixture("generated-only", songs = canonicalSongs("src/generated/resources")), "src/generated")

        // A project whose own RegistrySetBuilder registers Registries.JUKEBOX_SONG into src/generated/resources owns that bootstrap natively.
        val nativeProviderSources = linkedMapOf(
            "example/DynamicDisc.java" to """
                package example;
                import net.minecraft.resources.ResourceKey;
                import net.minecraft.world.item.Item;
                import net.minecraft.world.item.JukeboxSong;
                public class DynamicDisc {
                    public static Item.Properties apply(Item.Properties properties, ResourceKey<JukeboxSong> song) {
                        return properties.jukeboxPlayable(song);
                    }
                }
            """,
            "example/OwnDatapack.java" to """
                package example;
                import net.minecraft.core.RegistrySetBuilder;
                import net.minecraft.core.registries.Registries;
                public class OwnDatapack {
                    private static final RegistrySetBuilder BUILDER = new RegistrySetBuilder()
                        .add(Registries.JUKEBOX_SONG, new Object());
                }
            """
        )
        val nativeOwned = fixture(
            "native-datagen-owned",
            sources = nativeProviderSources,
            songs = canonicalSongs("src/generated/resources", count = 2)
        )
        val nativePlanner = Neo2612DatagenRegistries(nativeOwned.root, nativeOwned.units)
        assertTrue(nativePlanner.generated().isEmpty())
        assertTrue(nativeOwned.units.all { nativePlanner.plan(it).isEmpty() })

        // Mixed main + generated songs still refuse even when a RegistrySetBuilder exists.
        assertRefuses(
            fixture("native-plus-main-split", sources = nativeProviderSources, songs = splitSongs),
            "Jukebox song key"
        )

        val directOnly = positiveSources().filterKeys { !it.endsWith("LegacyRecordItems.java") }
        val orphanBridge = directOnly + (
            "com/modporter/generated/example/compat/LegacyRecordItems.java" to positiveSources()
                .getValue("com/modporter/generated/example/compat/LegacyRecordItems.java")
        )
        assertRefuses(fixture("orphan-bridge", sources = orphanBridge.filterKeys { !it.endsWith("Songs.java") } + mapOf(
            "example/Songs.java" to """
                package example;
                import net.minecraft.core.registries.Registries;
                import net.minecraft.resources.Identifier;
                import net.minecraft.resources.ResourceKey;
                import net.minecraft.world.item.Item;
                final class Songs {
                    static final Item.Properties DIRECT = new Item.Properties().jukeboxPlayable(
                        ResourceKey.create(Registries.JUKEBOX_SONG, Identifier.parse("example:genuine1")));
                }
            """
        ), songs = canonicalSongs(count = 1)), "no bound create call sites")

        assertRefuses(fixture("no-handler", sources = positiveSources("""
            package example;
            import net.neoforged.neoforge.data.event.GatherDataEvent;
            final class Data {
                static void gather(GatherDataEvent event) {}
            }
        """)), "no GatherData handler")
        val runtimeOnlySongs = fixture(
            "runtime-only-jukebox-no-datagen",
            sources = mapOf(
                "example/Discs.java" to """
                    package example;
                    import net.minecraft.core.registries.Registries;
                    import net.minecraft.resources.Identifier;
                    import net.minecraft.resources.ResourceKey;
                    import net.minecraft.world.item.Item;
                    final class Discs {
                        static final Item.Properties DISC = new Item.Properties().jukeboxPlayable(
                            ResourceKey.create(Registries.JUKEBOX_SONG, Identifier.parse("example:genuine1")));
                    }
                """
            ),
            songs = canonicalSongs(count = 1)
        )
        val runtimeOnlyPlanner = Neo2612DatagenRegistries(runtimeOnlySongs.root, runtimeOnlySongs.units)
        assertTrue(runtimeOnlySongs.units.all { runtimeOnlyPlanner.plan(it).isEmpty() })
        assertTrue(runtimeOnlyPlanner.generated().isEmpty())
        assertTrue(runtimeOnlyPlanner.notes().isEmpty())
        assertRefuses(fixture("native-composition", sources = positiveSources("""
            package example;
            import net.neoforged.neoforge.data.event.GatherDataEvent;
            final class Data {
                static void gather(GatherDataEvent event) {
                    event.createDatapackRegistryObjects(new net.minecraft.core.RegistrySetBuilder(), java.util.Set.of());
                    event.getLookupProvider();
                }
            }
        """)), "already composes")
        assertRefuses(fixture("deferred", sources = positiveSources("""
            package example;
            import net.neoforged.neoforge.data.event.GatherDataEvent;
            final class Data {
                static void gather(GatherDataEvent event) {
                    Runnable later = () -> event.getLookupProvider();
                }
            }
        """)), "deferred")
        assertRefuses(fixture("mixed-enrichment", sources = positiveSources("""
            package example;
            import net.neoforged.neoforge.data.event.GatherDataEvent;
            final class Data {
                static void gather(GatherDataEvent event) {
                    java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> modporterDatagenLookup =
                        com.modporter.generated.example.v2612.datagen.LegacyDatagenRegistries.enrich(event.getLookupProvider());
                    consume(event.getLookupProvider());
                }
                static void consume(java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> lookup) {}
            }
        """)), "lookup")
        assertRefuses(fixture("old-event-helper-abi", sources = positiveSources("""
            package example;
            import net.neoforged.neoforge.data.event.GatherDataEvent;
            final class Data {
                static void gather(GatherDataEvent event) {
                    com.modporter.generated.example.v2612.datagen.LegacyDatagenRegistries.enrich(event);
                    event.getLookupProvider();
                }
            }
        """)), "enrich")
        assertRefuses(fixture("shadow", sources = positiveSources("""
            package example;
            import net.neoforged.neoforge.data.event.GatherDataEvent;
            final class Data {
                static void gather(GatherDataEvent event) {
                    int com = 0;
                    event.getLookupProvider();
                }
            }
        """)), "shadowed")

        fixture("generated-collision").also { f ->
            val planner = Neo2612DatagenRegistries(f.root, f.units)
            put(
                f.root,
                "src/main/java/com/modporter/generated/example/v2612/datagen/LegacyDatagenRegistries.java",
                "package com.modporter.generated.example.v2612.datagen; final class LegacyDatagenRegistries {}"
            )
            assertRefuses(f, "collides") { planner.generated() }
        }
    }
    @Test fun `combined patched lookup preserves providers and shares genuine jukebox and trim holders`() {
        val runtimeData = """
            package example;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.neoforged.neoforge.data.event.GatherDataEvent;
            public final class Data {
                public static CompletableFuture<HolderLookup.Provider> first;
                public static CompletableFuture<HolderLookup.Provider> second;
                public static void gather(GatherDataEvent event) {
                    first = event.getLookupProvider();
                    second = event.getLookupProvider();
                }
            }
        """
        val fixture = fixture("execution", positiveSources(runtimeData) + trimRecipeSource(), patterns = canonicalTrimPattern())
        val data = fixture.byPath.getValue("example/Data.java")
        val planner = Neo2612DatagenRegistries(fixture.root, fixture.units)
        fixture.units.associateWith(planner::plan).values.flatten().forEach { it() }
        val printedData = Neo2612PrintedSource.restoreLostComments(
            data, LexicalPreservingPrinter.print(data), fixture.parser
        ).first
        Neo2612PrintedSource.verify(data, printedData, fixture.parser)
        val helper = planner.generated().values.single()
        assertTrue(helper.contains("RegistryPatchGenerator.createLookup("), helper)
        assertTrue(helper.contains(", builder)"), helper)
        assertTrue(helper.contains("thenApply(RegistrySetBuilder.PatchedRegistries::full)"), helper)
        assertFalse(helper.contains("createDatapackRegistryObjects"), helper)
        val jukeboxRegistration = "builder.add(net.minecraft.core.registries.Registries.JUKEBOX_SONG, " +
            "LegacyDatagenRegistries::bootstrapJukeboxSongs);"
        val trimRegistration = "builder.add(net.minecraft.core.registries.Registries.TRIM_PATTERN, " +
            "LegacyDatagenRegistries::bootstrapTrimPatterns);"
        assertTrue(helper.contains(jukeboxRegistration), helper)
        assertTrue(helper.contains(trimRegistration), helper)
        assertTrue(helper.indexOf(jukeboxRegistration) < helper.indexOf(trimRegistration), helper)
        assertTrue(helper.contains("net.minecraft.resources.Identifier.parse(\"example:genuine\")"), helper)
        assertTrue(helper.contains("net.minecraft.resources.Identifier.parse(\"example:visual_genuine\")"), helper)
        assertTrue(helper.contains("net.minecraft.network.chat.Component.translatable(\"trim_pattern.example.genuine\")"), helper)
        assertTrue(helper.contains("                        true));"), helper)
        assertFalse(helper.contains("createStandAlone"), helper)
        assertFalse(helper.contains("example:genuine_template"), "template_item is source evidence, not a 26.1.2 TrimPattern field\n$helper")
        assertEquals(
            setOf("Jukebox-song datagen lookup", "Trim pattern datagen registry", "Shared datagen registry lookup"),
            planner.notes().mapTo(linkedSetOf()) { it.section }
        )

        val runtime = fixture.root.resolve("execution-src").createDirectories()
        executionApi().forEach { (path, source) -> put(runtime, path, source) }
        put(runtime, "example/Data.java", printedData)
        put(runtime, "com/modporter/generated/example/v2612/datagen/LegacyDatagenRegistries.java", helper)
        put(runtime, "example/NativeInitializer.java", """
            package example;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.Holder;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.world.item.JukeboxSong;
            import net.minecraft.world.item.equipment.trim.TrimPattern;
            public final class NativeInitializer {
                public static Holder<JukeboxSong> query(
                    CompletableFuture<HolderLookup.Provider> lookup, ResourceKey<JukeboxSong> key
                ) {
                    return lookup.join().lookupOrThrow(Registries.JUKEBOX_SONG).getOrThrow(key);
                }
                public static Holder<TrimPattern> queryTrim(
                    CompletableFuture<HolderLookup.Provider> lookup, ResourceKey<TrimPattern> key
                ) {
                    return lookup.join().lookupOrThrow(Registries.TRIM_PATTERN).getOrThrow(key);
                }
            }
        """)
        put(runtime, "example/Driver.java", """
            package example;
            import java.util.List;
            import java.util.concurrent.CompletableFuture;
            import java.util.concurrent.CompletionException;
            import com.modporter.generated.example.v2612.datagen.LegacyDatagenRegistries;
            import net.minecraft.core.Holder;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.Identifier;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.world.item.JukeboxSong;
            import net.minecraft.world.item.equipment.trim.TrimPattern;
            import net.neoforged.neoforge.data.event.GatherDataEvent;
            public final class Driver {
                private static final String[] IDS = {"genuine1", "genuine2", "genuine3", "genuine4", "genuine5"};
                private static final String[] SOUNDS = {"music.genuine1", "music.genuine2", "music.genuine3", "music.genuine4", "music.genuine5"};
                private static final float[] LENGTHS = {10.5F, 21.25F, 32.0F, 43.75F, 54.125F};
                private static final int[] COMPARATORS = {1, 4, 7, 11, 15};
                private static ResourceKey<JukeboxSong> key(String id) {
                    return ResourceKey.create(Registries.JUKEBOX_SONG, Identifier.parse("example:" + id));
                }
                private static ResourceKey<TrimPattern> trimKey() {
                    return ResourceKey.create(Registries.TRIM_PATTERN, Identifier.parse("example:genuine"));
                }
                public static void verify() {
                    GatherDataEvent event = new GatherDataEvent(List.of(SOUNDS));
                    int providers = event.providerCount();
                    int outputs = event.outputRequests();
                    Data.gather(event);
                    if (Data.first != Data.second) throw new AssertionError("lookup future was not shared");
                    if (event.providerCount() != providers || providers != 1 || !event.hasProvider("Registries"))
                        throw new AssertionError("original provider changed");
                    if (event.outputRequests() != outputs || outputs != 1)
                        throw new AssertionError("original worldgen output request changed");
                    Holder<String> original = Data.first.join().lookupOrThrow(Registries.ORIGINAL)
                        .getOrThrow(GatherDataEvent.originalKey());
                    if (original != event.originalHolder()) throw new AssertionError("parent registry entry replaced");
                    for (int i = 0; i < IDS.length; i++) {
                        Holder<JukeboxSong> holder = NativeInitializer.query(Data.first, key(IDS[i]));
                        if (holder != NativeInitializer.query(Data.second, key(IDS[i])))
                            throw new AssertionError("holder identity " + IDS[i]);
                        JukeboxSong song = holder.value();
                        if (song.sound() != event.soundHolder("example:" + SOUNDS[i]))
                            throw new AssertionError("placeholder sound " + IDS[i]);
                        if (!song.description().value().equals("jukebox_song.example." + IDS[i]))
                            throw new AssertionError("description " + IDS[i]);
                        if (Float.compare(song.lengthInSeconds(), LENGTHS[i]) != 0)
                            throw new AssertionError("length " + IDS[i]);
                        if (song.comparatorOutput() != COMPARATORS[i])
                            throw new AssertionError("comparator " + IDS[i]);
                    }
                    Holder<TrimPattern> trim = NativeInitializer.queryTrim(Data.first, trimKey());
                    if (trim != NativeInitializer.queryTrim(Data.second, trimKey()))
                        throw new AssertionError("trim holder identity");
                    if (!trim.value().assetId().value().equals("example:visual_genuine"))
                        throw new AssertionError("trim asset id");
                    if (!trim.value().description().value().equals("trim_pattern.example.genuine"))
                        throw new AssertionError("trim description");
                    if (!trim.value().decal()) throw new AssertionError("trim decal");
                    GatherDataEvent missing = new GatherDataEvent(List.of(
                        "music.genuine1", "music.genuine2", "music.genuine3", "music.genuine4"));
                    CompletableFuture<HolderLookup.Provider> failed = LegacyDatagenRegistries.enrich(missing.getLookupProvider());
                    try {
                        failed.join();
                        throw new AssertionError("missing sound accepted");
                    } catch (CompletionException expected) {
                        Throwable cause = expected.getCause();
                        if (!(cause instanceof IllegalStateException) ||
                            !cause.getMessage().contains("missing value example:music.genuine5"))
                            throw expected;
                    }
                    if (missing.soundCount() != 4) throw new AssertionError("placeholder holder created");
                    if (missing.providerCount() != 1 || missing.outputRequests() != 1)
                        throw new AssertionError("failed patch changed data providers");
                }
            }
        """)
        val classes = fixture.root.resolve("execution-classes").createDirectories()
        val files = Files.walk(runtime).use { stream ->
            stream.filter { it.extension == "java" }.sorted().map(Path::toString).toList()
        }
        val diagnostics = ByteArrayOutputStream()
        val compiler = assertNotNull(ToolProvider.getSystemJavaCompiler())
        val exit = compiler.run(
            null, diagnostics, diagnostics,
            *(listOf("--release", "17", "-proc:none", "-encoding", "UTF-8", "-d", classes.toString()) + files).toTypedArray()
        )
        assertEquals(0, exit, diagnostics.toString(Charsets.UTF_8))
        URLClassLoader(arrayOf(classes.toUri().toURL()), ClassLoader.getPlatformClassLoader()).use { loader ->
            loader.loadClass("example.Driver").getMethod("verify").invoke(null)
        }
    }
    private fun executionApi() = mapOf(
        "net/minecraft/core/Registry.java" to "package net.minecraft.core; public interface Registry<T> {}",
        "net/minecraft/resources/Identifier.java" to """
            package net.minecraft.resources;
            public record Identifier(String value) {
                public static Identifier parse(String value) { return new Identifier(value); }
            }
        """,
        "net/minecraft/resources/ResourceKey.java" to """
            package net.minecraft.resources;
            import net.minecraft.core.Registry;
            public record ResourceKey<T>(Object registry, Identifier location) {
                public static <T> ResourceKey<T> create(ResourceKey<? extends Registry<T>> registry, Identifier id) {
                    return new ResourceKey<>(registry, id);
                }
            }
        """,
        "net/minecraft/core/registries/Registries.java" to """
            package net.minecraft.core.registries;
            import net.minecraft.core.Registry;
            import net.minecraft.resources.Identifier;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.world.item.JukeboxSong;
            import net.minecraft.world.item.equipment.trim.TrimPattern;
            public final class Registries {
                public static final ResourceKey<Registry<JukeboxSong>> JUKEBOX_SONG =
                    new ResourceKey<>("root", Identifier.parse("minecraft:jukebox_song"));
                public static final ResourceKey<Registry<TrimPattern>> TRIM_PATTERN =
                    new ResourceKey<>("root", Identifier.parse("minecraft:trim_pattern"));
                public static final ResourceKey<Registry<SoundEvent>> SOUND_EVENT =
                    new ResourceKey<>("root", Identifier.parse("minecraft:sound_event"));
                public static final ResourceKey<Registry<String>> ORIGINAL =
                    new ResourceKey<>("root", Identifier.parse("example:original"));
            }
        """,
        "net/minecraft/core/Holder.java" to "package net.minecraft.core; public record Holder<T>(T value) {}",
        "net/minecraft/core/HolderGetter.java" to """
            package net.minecraft.core;
            import net.minecraft.resources.ResourceKey;
            public interface HolderGetter<T> { Holder<T> getOrThrow(ResourceKey<T> key); }
        """,
        "net/minecraft/core/HolderLookup.java" to """
            package net.minecraft.core;
            import java.util.Map;
            import net.minecraft.resources.ResourceKey;
            public final class HolderLookup {
                public static final class Provider {
                    private final Map<ResourceKey<?>, Map<ResourceKey<?>, Holder<?>>> registries;
                    public Provider(Map<ResourceKey<?>, Map<ResourceKey<?>, Holder<?>>> registries) {
                        this.registries = registries;
                    }
                    public Map<ResourceKey<?>, Map<ResourceKey<?>, Holder<?>>> registries() { return registries; }
                    @SuppressWarnings("unchecked")
                    public <T> RegistryLookup<T> lookupOrThrow(ResourceKey<? extends Registry<T>> registry) {
                        Map<ResourceKey<?>, Holder<?>> values = registries.get(registry);
                        if (values == null) throw new IllegalStateException("missing registry " + registry);
                        return new RegistryLookup<>(values);
                    }
                }
                public static final class RegistryLookup<T> implements HolderGetter<T> {
                    private final Map<ResourceKey<?>, Holder<?>> values;
                    RegistryLookup(Map<ResourceKey<?>, Holder<?>> values) { this.values = values; }
                    @Override @SuppressWarnings("unchecked")
                    public Holder<T> getOrThrow(ResourceKey<T> key) {
                        Holder<?> value = values.get(key);
                        if (value == null) throw new IllegalStateException("missing value " + key.location().value());
                        return (Holder<T>) value;
                    }
                }
            }
        """,
        "net/minecraft/sounds/SoundEvent.java" to "package net.minecraft.sounds; public record SoundEvent(String id) {}",
        "net/minecraft/network/chat/Component.java" to """
            package net.minecraft.network.chat;
            public record Component(String value) {
                public static Component translatable(String value) { return new Component(value); }
                public static Component literal(String value) { return new Component(value); }
            }
        """,
        "net/minecraft/world/item/JukeboxSong.java" to """
            package net.minecraft.world.item;
            import net.minecraft.core.Holder;
            import net.minecraft.network.chat.Component;
            import net.minecraft.sounds.SoundEvent;
            public record JukeboxSong(Holder<SoundEvent> sound, Component description, float lengthInSeconds, int comparatorOutput) {}
        """,
        "net/minecraft/world/item/equipment/trim/TrimPattern.java" to """
            package net.minecraft.world.item.equipment.trim;
            import net.minecraft.network.chat.Component;
            import net.minecraft.resources.Identifier;
            public record TrimPattern(Identifier assetId, Component description, boolean decal) {}
        """,
        "net/minecraft/data/worldgen/BootstrapContext.java" to """
            package net.minecraft.data.worldgen;
            import net.minecraft.core.HolderGetter;
            import net.minecraft.core.Registry;
            import net.minecraft.resources.ResourceKey;
            public interface BootstrapContext<T> {
                <S> HolderGetter<S> lookup(ResourceKey<? extends Registry<S>> registry);
                void register(ResourceKey<T> key, T value);
            }
        """,
        "net/minecraft/core/RegistrySetBuilder.java" to """
            package net.minecraft.core;
            import java.util.LinkedHashMap;
            import java.util.Map;
            import net.minecraft.data.worldgen.BootstrapContext;
            import net.minecraft.resources.ResourceKey;
            public final class RegistrySetBuilder {
                public interface RegistryBootstrap<T> { void run(BootstrapContext<T> context); }
                private final Map<ResourceKey<?>, RegistryBootstrap<?>> bootstraps = new LinkedHashMap<>();
                public <T> RegistrySetBuilder add(
                    ResourceKey<? extends Registry<T>> registry, RegistryBootstrap<T> bootstrap
                ) {
                    if (bootstraps.putIfAbsent(registry, bootstrap) != null)
                        throw new IllegalStateException("duplicate bootstrap " + registry);
                    return this;
                }
                public PatchedRegistries buildPatch(HolderLookup.Provider parent) {
                    Map<ResourceKey<?>, Map<ResourceKey<?>, Holder<?>>> merged = new LinkedHashMap<>(parent.registries());
                    Map<ResourceKey<?>, Map<ResourceKey<?>, Holder<?>>> patches = new LinkedHashMap<>();
                    for (Map.Entry<ResourceKey<?>, RegistryBootstrap<?>> entry : bootstraps.entrySet())
                        apply(entry.getKey(), entry.getValue(), parent, merged, patches);
                    return new PatchedRegistries(new HolderLookup.Provider(merged), new HolderLookup.Provider(patches));
                }
                @SuppressWarnings({"rawtypes", "unchecked"})
                private static <T> void apply(
                    ResourceKey<?> rawRegistry,
                    RegistryBootstrap<?> rawBootstrap,
                    HolderLookup.Provider parent,
                    Map<ResourceKey<?>, Map<ResourceKey<?>, Holder<?>>> merged,
                    Map<ResourceKey<?>, Map<ResourceKey<?>, Holder<?>>> patches
                ) {
                    ResourceKey<? extends Registry<T>> registry = (ResourceKey) rawRegistry;
                    RegistryBootstrap<T> bootstrap = (RegistryBootstrap) rawBootstrap;
                    Map<ResourceKey<?>, Holder<?>> values = new LinkedHashMap<>();
                    bootstrap.run(new BootstrapContext<T>() {
                        @Override public <S> HolderGetter<S> lookup(ResourceKey<? extends Registry<S>> requested) {
                            return parent.lookupOrThrow(requested);
                        }
                        @Override public void register(ResourceKey<T> key, T value) {
                            values.put(key, new Holder<>(value));
                        }
                    });
                    merged.put(registry, values);
                    patches.put(registry, values);
                }
                public record PatchedRegistries(HolderLookup.Provider full, HolderLookup.Provider patches) {}
            }
        """,
        // 26.1.2.126 source: createLookup(parent, builder) returns a future of PatchedRegistries;
        // the generated helper selects RegistrySetBuilder.PatchedRegistries::full.
        "net/minecraft/data/registries/RegistryPatchGenerator.java" to """
            package net.minecraft.data.registries;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.core.RegistrySetBuilder;
            public final class RegistryPatchGenerator {
                public static CompletableFuture<RegistrySetBuilder.PatchedRegistries> createLookup(
                    CompletableFuture<HolderLookup.Provider> parent, RegistrySetBuilder builder
                ) {
                    return parent.thenApply(builder::buildPatch);
                }
            }
        """,
        "net/neoforged/neoforge/data/event/GatherDataEvent.java" to """
            package net.neoforged.neoforge.data.event;
            import java.util.LinkedHashMap;
            import java.util.LinkedHashSet;
            import java.util.List;
            import java.util.Map;
            import java.util.Set;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.Holder;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.core.RegistrySetBuilder;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.Identifier;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.sounds.SoundEvent;
            public final class GatherDataEvent {
                private static final ResourceKey<String> ORIGINAL_KEY =
                    ResourceKey.create(Registries.ORIGINAL, Identifier.parse("example:kept"));
                private final Map<ResourceKey<SoundEvent>, Holder<SoundEvent>> sounds = new LinkedHashMap<>();
                private final Holder<String> original = new Holder<>("kept-parent-value");
                private final Set<String> providers = new LinkedHashSet<>();
                private final CompletableFuture<HolderLookup.Provider> lookup;
                private int outputRequests;
                public GatherDataEvent(List<String> soundPaths) {
                    providers.add("Registries");
                    outputRequests++;
                    for (String path : soundPaths) {
                        String id = path.indexOf(':') >= 0 ? path : "example:" + path;
                        ResourceKey<SoundEvent> key = ResourceKey.create(Registries.SOUND_EVENT, Identifier.parse(id));
                        sounds.put(key, new Holder<>(new SoundEvent(id)));
                    }
                    Map<ResourceKey<?>, Holder<?>> soundValues = new LinkedHashMap<>();
                    soundValues.putAll(sounds);
                    Map<ResourceKey<?>, Holder<?>> originalValues = new LinkedHashMap<>();
                    originalValues.put(ORIGINAL_KEY, original);
                    Map<ResourceKey<?>, Map<ResourceKey<?>, Holder<?>>> registries = new LinkedHashMap<>();
                    registries.put(Registries.SOUND_EVENT, soundValues);
                    registries.put(Registries.ORIGINAL, originalValues);
                    lookup = CompletableFuture.completedFuture(new HolderLookup.Provider(registries));
                }
                public CompletableFuture<HolderLookup.Provider> getLookupProvider() { return lookup; }
                public void createDatapackRegistryObjects(RegistrySetBuilder builder, Set<String> namespaces) {
                    if (!providers.add("Registries")) throw new IllegalStateException("Duplicate provider: Registries");
                    outputRequests++;
                }
                public int providerCount() { return providers.size(); }
                public boolean hasProvider(String name) { return providers.contains(name); }
                public int outputRequests() { return outputRequests; }
                public int soundCount() { return sounds.size(); }
                public Holder<SoundEvent> soundHolder(String id) {
                    return sounds.get(ResourceKey.create(Registries.SOUND_EVENT, Identifier.parse(id)));
                }
                public Holder<String> originalHolder() { return original; }
                public static ResourceKey<String> originalKey() { return ORIGINAL_KEY; }
            }
        """
    )

    private companion object {
        val DATA_SOURCE = """
            package example;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.neoforged.neoforge.data.event.GatherDataEvent;
            final class Data {
                static void gather(GatherDataEvent.Client event) {
                    System.out.println("before");
                    // The lookup future is shared by both native initializers.
                    CompletableFuture<HolderLookup.Provider> shared = event.getLookupProvider();
                    consume(event.getLookupProvider());
                    consume(shared);
                    System.out.println("after");
                }
                static void consume(CompletableFuture<HolderLookup.Provider> lookup) {}
            }
        """
    }
}
