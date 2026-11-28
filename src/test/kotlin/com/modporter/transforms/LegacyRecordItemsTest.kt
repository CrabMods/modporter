// SPDX-License-Identifier: Apache-2.0
package com.modporter.transforms

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.modporter.core.transforms.structural.LegacyRecordItems
import com.modporter.core.transforms.structural.StructuralRefactorPass
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class LegacyRecordItemsTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `immutable five-disc SMC family emits exact 1_21_1 data and typed helper calls`() {
        val fixture = writeForgeFixture(directory.resolve("smc-golden"), "smc", GOLDEN)
        val result = migrate(fixture.project)
        assertTrue(result.gates.isEmpty(), result.gates.joinToString("\n"))
        assertTrue(result.changes.isNotEmpty())
        val migrated = fixture.items.readText()
        val helper = helper(fixture.project, "smc")
        assertTrue(helper.isRegularFile(), helper.toString())
        assertFalse(migrated.contains("new RecordItem("), migrated)
        assertTrue(migrated.contains(COMPAT_SMC), migrated)
        assertTrue(helper.readText().contains("public static Item create("), helper.readText())
        assertTrue(helper.readText().contains("Object soundIdentity"), helper.readText())
        assertFalse(helper.readText().contains("soundIdentity.get("), helper.readText())
        assertFalse(helper.readText().contains("supplier.get("), helper.readText())

        val parser = parser()
        val parsed = parser.parse(migrated)
        assertTrue(parsed.isSuccessful, parsed.problems.joinToString("\n"))
        assertTrue(parser.parse(helper.readText()).isSuccessful, helper.readText())
        val calls = parsed.result.orElseThrow().findAll(MethodCallExpr::class.java)
            .filter { it.nameAsString == "create" && it.scope.map { scope -> scope.toString() }.orElse("") == COMPAT_SMC }
        assertEquals(GOLDEN.size, calls.size, migrated)
        calls.zip(GOLDEN).forEach { (call, disc) ->
            assertEquals(5, call.arguments.size, call.toString())
            assertEquals(disc.comparator, call.getArgument(0).toString())
            assertEquals("SoundRegistry.${disc.soundField}", call.getArgument(1).toString())
            assertEquals("new Item.Properties()", call.getArgument(2).toString())
            assertEquals(disc.ticks, call.getArgument(3).toString())
            val key = call.getArgument(4).toString()
            assertTrue(key.contains("JUKEBOX_SONG"), key)
            assertTrue(key.contains("StarMeowCraft.MODID"), key)
            assertTrue(key.contains("\"${disc.itemPath}\""), key)
        }
        GOLDEN.forEach { disc ->
            assertEquals(
                jukeboxJson("smc", disc.itemPath, "smc:${disc.soundPath}", disc.comparator.toInt(), disc.ticks.toInt()),
                readJson(json(fixture.project, "smc", disc.itemPath)),
                disc.itemPath
            )
        }
        val second = migrate(fixture.project)
        assertTrue(second.gates.isEmpty(), second.gates.joinToString("\n"))
        assertTrue(second.changes.isEmpty(), second.changes.toString())
    }

    @Test
    fun `source resource factory resolves the registered disc sound including a root-locale normalizer`() {
        val disc = GOLDEN.first()
        val fixture = writeForgeFixture(directory.resolve("source-prefix"), "smc", listOf(disc))
        val registry = fixture.sounds
        registry.writeText(registry.readText().replace("new ResourceLocation(StarMeowCraft.MODID, name)", "MusicKeys.prefix(name)"))
        writeJava(fixture.project, "example/MusicKeys.java", """
            package example;
            import java.util.Locale;
            import net.minecraft.resources.ResourceLocation;
            public final class MusicKeys {
                public static ResourceLocation prefix(String name) {
                    return new ResourceLocation(StarMeowCraft.MODID, name.toLowerCase(Locale.ROOT));
                }
            }
        """.trimIndent())
        val result = migrate(fixture.project)
        assertTrue(result.gates.isEmpty(), result.gates.joinToString("\n"))
        val song = readJson(json(fixture.project, "smc", disc.itemPath))
        assertEquals(jukeboxJson("smc", disc.itemPath, "smc:${disc.soundPath}", disc.comparator.toInt(), disc.ticks.toInt()), song)
    }

    @Test
    fun `project without record constructions or mod id is an exact no-op`() {
        val project = directory.resolve("unrelated-no-modid")
        val source = writeJava(project, "example/Plain.java", "package example; final class Plain { int value() { return 1; } }")
        val before = source.readText()
        val result = migrate(project)
        assertTrue(result.changes.isEmpty(), result.changes.toString())
        assertTrue(result.gates.isEmpty(), result.gates.joinToString("\n"))
        assertEquals(before, source.readText())
    }

    @Test
    fun `dry run reports source helper and data without writing any file`() {
        val fixture = writeForgeFixture(directory.resolve("dry-run"), "smc", GOLDEN)
        val before = snapshot(fixture.project)
        val result = migrate(fixture.project, dryRun = true)
        assertTrue(result.gates.isEmpty(), result.gates.joinToString("\n"))
        assertTrue(result.changes.size >= GOLDEN.size + 2, result.changes.toString())
        assertEquals(before, snapshot(fixture.project))
        assertFalse(helper(fixture.project, "smc").exists())
        GOLDEN.forEach { assertFalse(json(fixture.project, "smc", it.itemPath).exists()) }
    }

    @Test
    fun `same data is admitted while a different existing song refuses the whole family`() {
        val same = writeForgeFixture(directory.resolve("same-json"), "smc", listOf(GOLDEN.first()))
        val sameJson = json(same.project, "smc", GOLDEN.first().itemPath)
        sameJson.parent.createDirectories()
        sameJson.writeText(Json { prettyPrint = true }.encodeToString(JsonElement.serializer(), jukeboxJson(
            "smc", GOLDEN.first().itemPath, "smc:${GOLDEN.first().soundPath}", GOLDEN.first().comparator.toInt(), GOLDEN.first().ticks.toInt()
        )) + "\n")
        val admitted = migrate(same.project)
        assertTrue(admitted.gates.isEmpty(), admitted.gates.joinToString("\n"))
        assertTrue(helper(same.project, "smc").isRegularFile())
        assertEquals(
            jukeboxJson("smc", GOLDEN.first().itemPath, "smc:${GOLDEN.first().soundPath}", GOLDEN.first().comparator.toInt(), GOLDEN.first().ticks.toInt()),
            readJson(sameJson)
        )

        val different = writeForgeFixture(directory.resolve("different-json"), "smc", listOf(GOLDEN.first()))
        val conflict = json(different.project, "smc", GOLDEN.first().itemPath)
        conflict.parent.createDirectories()
        conflict.writeText("""
            {"comparator_output":15,"description":{"translate":"item.smc.wrong.desc"},"length_in_seconds":1.0,"sound_event":"smc:wrong"}
        """.trimIndent() + "\n")
        val before = snapshot(different.project)
        val refused = migrate(different.project)
        assertTrue(refused.changes.isEmpty(), refused.changes.toString())
        assertTrue(refused.gates.isNotEmpty(), "conflicting data must gate")
        assertEquals(before, snapshot(different.project))
        assertFalse(helper(different.project, "smc").exists())
    }

    @Test
    fun `one invalid disc refuses multiple candidates atomically`() {
        val specs = listOf(
            Disc("valid_disc", "VALID_DISC", "VALID_SOUND", "valid_sound", "6", "1200"),
            Disc("invalid_disc", "INVALID_DISC", "INVALID_SOUND", "invalid_sound", "16", "400")
        )
        val fixture = writeForgeFixture(directory.resolve("atomic-invalid"), "atomic", specs)
        val before = snapshot(fixture.project)
        val result = migrate(fixture.project)
        assertTrue(result.changes.isEmpty(), result.changes.toString())
        assertTrue(result.gates.any { it.contains("comparator", ignoreCase = true) }, result.gates.joinToString("\n"))
        assertEquals(before, snapshot(fixture.project))
        assertFalse(helper(fixture.project, "atomic").exists())
        specs.forEach { assertFalse(json(fixture.project, "atomic", it.itemPath).exists()) }
    }

    @Test
    fun `constant boundaries are exact and dynamic or lossy values refuse without writes`() {
        val accepted = listOf(
            Disc("constant_god", "CONSTANT_GOD", "CONSTANT_GOD_SOUND", "constant_god_sound", "GOD_COMPARATOR", "GOD_TICKS"),
            Disc("boundary", "BOUNDARY", "BOUNDARY_SOUND", "boundary_sound", "15", "1")
        )
        val constants = """
            private static final int GOD_COMPARATOR = 1 + 1;
            private static final int GOD_TICKS = 20 * 20;
        """.trimIndent()
        val fixture = writeForgeFixture(directory.resolve("constant-boundaries"), "bounds", accepted, itemMembers = constants)
        val result = migrate(fixture.project)
        assertTrue(result.gates.isEmpty(), result.gates.joinToString("\n"))
        assertEquals(jukeboxJson("bounds", "constant_god", "bounds:constant_god_sound", 2, 400), readJson(json(fixture.project, "bounds", "constant_god")))
        assertEquals(jukeboxJson("bounds", "boundary", "bounds:boundary_sound", 15, 1), readJson(json(fixture.project, "bounds", "boundary")))

        val invalid = listOf(
            Triple("negative-comparator", "-1", "20"), Triple("high-comparator", "16", "20"),
            Triple("zero-duration", "1", "0"), Triple("negative-duration", "1", "-20"),
            Triple("dynamic-comparator", "dynamic()", "20"), Triple("dynamic-duration", "1", "dynamic()"),
            Triple("float-roundtrip", "1", "16777217")
        )
        invalid.forEach { (name, comparator, ticks) ->
            val project = directory.resolve(name)
            writeForgeFixture(
                project, "bounds", listOf(Disc("disc", "DISC", "DISC_SOUND", "disc_sound", comparator, ticks)),
                itemMembers = "private static int dynamic() { return 2; }"
            )
            val before = snapshot(project)
            val refused = migrate(project)
            assertTrue(refused.changes.isEmpty(), "$name: ${refused.changes}")
            assertTrue(refused.gates.isNotEmpty(), "$name must gate")
            assertEquals(before, snapshot(project), name)
            assertFalse(helper(project, "bounds").exists(), name)
        }
    }

    @Test
    fun `foreign RecordItem is ignored while shadow ambiguous owner path and sound residuals gate`() {
        val foreign = writeForgeFixture(directory.resolve("foreign"), "foreign", listOf(
            Disc("disc", "DISC", "SOUND", "sound", "4", "200", constructor = "example.foreign.RecordItem")
        ))
        val foreignBefore = snapshot(foreign.project)
        val foreignResult = migrate(foreign.project)
        assertTrue(foreignResult.changes.isEmpty(), foreignResult.changes.toString())
        assertTrue(foreignResult.gates.isEmpty(), foreignResult.gates.joinToString("\n"))
        assertEquals(foreignBefore, snapshot(foreign.project))

        val refusals = linkedMapOf<String, (Fixture) -> Unit>(
            "shadow" to { fixture ->
                writeJava(fixture.project, "net/minecraft/world/item/RecordItem.java", """
                    package net.minecraft.world.item;
                    public class RecordItem extends Item {
                        public RecordItem(int a, Object b, Item.Properties c, int d) { super(c); }
                    }
                """)
            },
            "ambiguous" to { fixture ->
                fixture.items.writeText(fixture.items.readText().replace(
                    "import net.minecraft.world.item.RecordItem;",
                    "import example.first.*;\nimport example.second.*;"
                ))
                writeJava(fixture.project, "example/first/RecordItem.java", "package example.first; public class RecordItem {}")
                writeJava(fixture.project, "example/second/RecordItem.java", "package example.second; public class RecordItem {}")
            },
            "wrong-owner" to { fixture -> fixture.items.writeText(fixture.items.readText().replace("ITEMS.register(\"disc\"", "OTHER.register(\"disc\"")) },
            "dynamic-path" to { fixture -> fixture.items.writeText(fixture.items.readText()
                .replace("ITEMS.register(\"disc\"", "ITEMS.register(path()")
                .replace("final class ItemRegistry {", "final class ItemRegistry {\n    private static String path() { return \"disc\"; }")) },
            "unresolved-sound" to { fixture -> fixture.items.writeText(fixture.items.readText().replace("SoundRegistry.SOUND", "new Object()")) },
            "non-four-arg" to { fixture -> fixture.items.writeText(fixture.items.readText().replace(", 200)", ")")) }
        )
        refusals.forEach { (name, mutate) ->
            val fixture = writeForgeFixture(directory.resolve("refuse-$name"), "refuse", listOf(
                Disc("disc", "DISC", "SOUND", "sound", "4", "200")
            ))
            mutate(fixture)
            val before = snapshot(fixture.project)
            val result = migrate(fixture.project)
            assertTrue(result.changes.isEmpty(), "$name: ${result.changes}")
            assertTrue(result.gates.isNotEmpty(), "$name must leave a visible gate")
            assertEquals(before, snapshot(fixture.project), name)
            assertFalse(helper(fixture.project, "refuse").exists(), name)
            assertFalse(json(fixture.project, "refuse", "disc").exists(), name)
        }
    }

    @Test
    fun `generated helper collision refuses before source or data writes`() {
        val fixture = writeForgeFixture(directory.resolve("helper-collision"), "collision", listOf(
            Disc("disc", "DISC", "SOUND", "sound", "4", "200")
        ))
        val helper = helper(fixture.project, "collision")
        helper.parent.createDirectories()
        helper.writeText("package ${compat("collision")}; public final class LegacyRecordItems { private LegacyRecordItems() {} }\n")
        val before = snapshot(fixture.project)
        val result = migrate(fixture.project)
        assertTrue(result.changes.isEmpty(), result.changes.toString())
        assertTrue(result.gates.isNotEmpty(), "foreign generated helper must gate")
        assertEquals(before, snapshot(fixture.project))
        assertFalse(json(fixture.project, "collision", "disc").exists())
    }

    @Test
    fun `project-stage hook admits normalized DeferredHolder form and uses registration identities`() {
        val project = directory.resolve("normalized-pipeline")
        writeMetadata(project, "metadata_guess")
        writeJava(project, "example/SoundRegistry.java", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.sounds.SoundEvent;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.neoforged.neoforge.registries.DeferredRegister;
            final class SoundRegistry {
                static final DeferredRegister<SoundEvent> SOUNDS = DeferredRegister.create(Registries.SOUND_EVENT, "actualns");
                static final DeferredHolder<SoundEvent, SoundEvent> MISLEADING_FIELD = SOUNDS.register(
                    "resolved_chime",
                    () -> SoundEvent.createVariableRangeEvent(ResourceLocation.fromNamespaceAndPath("actualns", "resolved_chime"))
                );
            }
        """)
        val items = writeJava(project, "example/ItemRegistry.java", """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.RecordItem;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.neoforged.neoforge.registries.DeferredRegister;
            final class ItemRegistry {
                static final DeferredRegister<Item> ITEMS = DeferredRegister.create(Registries.ITEM, "actualns");
                static final DeferredHolder<Item, Item> MISLEADING_ITEM = ITEMS.register(
                    "disc_alias",
                    () -> new RecordItem(4, SoundRegistry.MISLEADING_FIELD, new Item.Properties(), 620)
                );
            }
        """)
        val result = StructuralRefactorPass().apply(project)
        assertTrue(result.errors.none { it.contains("music disc", ignoreCase = true) }, result.errors.joinToString("\n"))
        assertFalse(items.readText().contains("new RecordItem("), items.readText())
        assertTrue(items.readText().contains("${compat("metadata_guess")}.LegacyRecordItems.create"), items.readText())
        assertTrue(helper(project, "metadata_guess").isRegularFile())
        assertEquals(
            jukeboxJson("actualns", "disc_alias", "actualns:resolved_chime", 4, 620),
            readJson(json(project, "actualns", "disc_alias"))
        )
        assertFalse(json(project, "metadata_guess", "disc_alias").exists())
        assertFalse(json(project, "actualns", "misleading_item").exists())
    }

    @Test
    fun `emitted helper preserves admitted evaluation timing identity key and lazy sound holder`() {
        val project = directory.resolve("execution")
        writeForgeFixture(
            project, "runtime",
            listOf(Disc("runtime_disc", "RUNTIME_DISC", "RUNTIME_SOUND", "runtime_sound", "6", "400", properties = "Probe.properties()"))
        )
        writeJava(project, "example/Probe.java", runtimeProbe())
        val result = migrate(project)
        assertTrue(result.gates.isEmpty(), result.gates.joinToString("\n"))
        assertTrue(helper(project, "runtime").isRegularFile())
        writeRuntimeStubs(project)
        assertEquals("passed", compileAndInvoke(project))
    }

    private fun migrate(project: Path, dryRun: Boolean = false): LegacyRecordItems.Result =
        LegacyRecordItems.migrate(StructuralRefactorPass(), project, dryRun)

    private fun parser() = JavaParser(
        ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)
    )

    private fun readJson(path: Path): JsonElement {
        assertTrue(path.isRegularFile(), path.toString())
        return Json.parseToJsonElement(path.readText())
    }

    private fun jukeboxJson(namespace: String, path: String, sound: String, comparator: Int, ticks: Int): JsonElement =
        buildJsonObject {
            put("comparator_output", comparator)
            put("description", buildJsonObject { put("translate", "item.$namespace.$path.desc") })
            put("length_in_seconds", ticks / 20.0)
            put("sound_event", sound)
        }

    private fun snapshot(project: Path): Map<String, String> {
        if (!Files.isDirectory(project)) return emptyMap()
        return Files.walk(project).use { paths ->
            paths.filter(Files::isRegularFile).sorted().toList().associate { project.relativize(it).toString() to it.readText() }
        }
    }

    private fun compat(modId: String): String {
        var sanitized = modId.lowercase().replace(Regex("[^a-z0-9_]"), "_").trim('_')
        if (sanitized.first().isDigit()) sanitized = "m$sanitized"
        return "com.modporter.generated.$sanitized.compat"
    }

    private fun helper(project: Path, modId: String): Path = project.resolve(
        "src/main/java/${compat(modId).replace('.', '/')}/LegacyRecordItems.java"
    )

    private fun json(project: Path, namespace: String, itemPath: String): Path = project.resolve(
        "src/main/resources/data/$namespace/jukebox_song/$itemPath.json"
    )

    private fun writeMetadata(project: Path, modId: String) {
        val metadata = project.resolve("src/main/resources/META-INF/mods.toml")
        metadata.parent.createDirectories()
        metadata.writeText("modLoader=\"javafml\"\nloaderVersion=\"[47,)\"\n[[mods]]\nmodId=\"$modId\"\nversion=\"1\"\n")
    }

    private fun writeJava(project: Path, relative: String, source: String): Path {
        val file = project.resolve("src/main/java").resolve(relative)
        file.parent.createDirectories()
        file.writeText(source.trimIndent() + "\n")
        return file
    }

    private fun writeForgeFixture(project: Path, modId: String, discs: List<Disc>, itemMembers: String = ""): Fixture {
        writeMetadata(project, modId)
        val mod = writeJava(project, "example/StarMeowCraft.java", """
            package example;
            public final class StarMeowCraft { public static final String MODID = "$modId"; }
        """)
        val sounds = writeJava(project, "example/SoundRegistry.java", """
            package example;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegistryObject;
            final class SoundRegistry {
                static final DeferredRegister<SoundEvent> SOUND_EVENTS = DeferredRegister.create(ForgeRegistries.SOUND_EVENTS, StarMeowCraft.MODID);
                ${discs.distinctBy { it.soundField }.joinToString("\n                ") { "static final RegistryObject<SoundEvent> ${it.soundField} = register(\"${it.soundPath}\");" }}
                private static RegistryObject<SoundEvent> register(String name) {
                    return SOUND_EVENTS.register(name, () -> SoundEvent.createVariableRangeEvent(new ResourceLocation(StarMeowCraft.MODID, name)));
                }
            }
        """)
        val items = writeJava(project, "example/ItemRegistry.java", """
            package example;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.RecordItem;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegistryObject;
            final class ItemRegistry {
                static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, StarMeowCraft.MODID);
                $itemMembers
                ${discs.joinToString("\n                ") { disc ->
                    "static final RegistryObject<Item> ${disc.itemField} = ITEMS.register(\"${disc.itemPath}\", () -> new ${disc.constructor}(${disc.comparator}, SoundRegistry.${disc.soundField}, ${disc.properties}, ${disc.ticks}));"
                }}
            }
        """)
        return Fixture(project, mod, sounds, items)
    }

    private fun runtimeProbe() = """
        package example;
        import java.util.function.Supplier;
        import net.minecraft.resources.ResourceKey;
        import net.minecraft.core.registries.Registries;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.item.Item;
        import net.minecraft.world.item.JukeboxSong;
        import ${compat("runtime")}.LegacyRecordItems;

        public final class Probe {
            private static final StringBuilder TRACE = new StringBuilder();
            static Item.Properties lastProperties;
            public static void record(String value) {
                if (TRACE.length() > 0) TRACE.append(',');
                TRACE.append(value);
            }
            static Item.Properties properties() {
                record("properties");
                return lastProperties = new Item.Properties();
            }
            static Object throwingSound() {
                record("sound-throw");
                throw new IllegalStateException("sound");
            }
            static int comparator() { record("comparator"); return 1; }
            static int duration() { record("duration"); return 20; }
            static ResourceKey<JukeboxSong> key(String path) {
                record("key:" + path);
                return ResourceKey.create(Registries.JUKEBOX_SONG, ResourceLocation.fromNamespaceAndPath("runtime", path));
            }
            static void reset() { TRACE.setLength(0); lastProperties = null; }
            static String trace() { return TRACE.toString(); }

            static final class SoundIdentity implements Supplier<Object> {
                int gets;
                @Override public Object get() { gets++; record("sound-get"); return new Object(); }
            }

            public static String verify() {
                reset();
                Item migrated = (Item) ItemRegistry.RUNTIME_DISC.get();
                if (!"properties,jukebox:runtime:runtime_disc,item".equals(trace()))
                    throw new AssertionError("migrated trace=" + trace());
                if (migrated.properties() != lastProperties)
                    throw new AssertionError("properties identity");
                if (!"runtime:runtime_disc".equals(migrated.properties().key().location().toString()))
                    throw new AssertionError("real key=" + migrated.properties().key());
                if (SoundRegistry.RUNTIME_SOUND.calls() != 0)
                    throw new AssertionError("sound holder forced");

                reset();
                SoundIdentity identity = new SoundIdentity();
                Item.Properties directProperties = properties();
                Item direct = LegacyRecordItems.create(1, identity, directProperties, 20, key("direct"));
                if (identity.gets != 0 || direct.properties() != directProperties)
                    throw new AssertionError("direct identity/laziness");
                if (!"properties,key:direct,jukebox:runtime:direct,item".equals(trace()))
                    throw new AssertionError("direct trace=" + trace());

                reset();
                try {
                    LegacyRecordItems.create(1, null, null, 20, key("null-properties"));
                    throw new AssertionError("null properties accepted");
                } catch (NullPointerException expected) {
                    if (!"key:null-properties".equals(trace()))
                        throw new AssertionError("null timing=" + trace());
                }

                reset();
                try {
                    LegacyRecordItems.create(comparator(), throwingSound(), properties(), duration(), key("miss"));
                    throw new AssertionError("throwing sound accepted");
                } catch (IllegalStateException expected) {
                    if (!"comparator,sound-throw".equals(trace()))
                        throw new AssertionError("argument order=" + trace());
                }
                return "passed";
            }
        }
    """

    private fun writeRuntimeStubs(project: Path) {
        val root = project.resolve("runtime-src")
        fun stub(relative: String, source: String) {
            val file = root.resolve(relative)
            file.parent.createDirectories()
            file.writeText(source.trimIndent() + "\n")
        }
        stub("net/minecraft/resources/ResourceLocation.java", """
            package net.minecraft.resources;
            public final class ResourceLocation {
                private final String value;
                public ResourceLocation(String namespace, String path) { this.value = namespace + ":" + path; }
                public static ResourceLocation fromNamespaceAndPath(String namespace, String path) { return new ResourceLocation(namespace, path); }
                public static ResourceLocation parse(String value) {
                    int split = value.indexOf(':');
                    return split < 0 ? new ResourceLocation("minecraft", value) : new ResourceLocation(value.substring(0, split), value.substring(split + 1));
                }
                @Override public String toString() { return value; }
            }
        """)
        stub("net/minecraft/resources/ResourceKey.java", """
            package net.minecraft.resources;
            public final class ResourceKey<T> {
                private final ResourceLocation location;
                private ResourceKey(ResourceLocation location) { this.location = location; }
                public static <T> ResourceKey<T> create(Object registry, ResourceLocation location) { return new ResourceKey<>(location); }
                public ResourceLocation location() { return location; }
                @Override public String toString() { return location.toString(); }
            }
        """)
        stub("net/minecraft/core/registries/Registries.java", """
            package net.minecraft.core.registries;
            public final class Registries { public static final Object JUKEBOX_SONG = new Object(); }
        """)
        stub("net/minecraft/world/item/JukeboxSong.java", "package net.minecraft.world.item; public final class JukeboxSong {}")
        stub("net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            import example.Probe;
            import net.minecraft.resources.ResourceKey;
            public class Item {
                private final Properties properties;
                public Item(Properties properties) { Probe.record("item"); this.properties = properties; }
                public Properties properties() { return properties; }
                public static class Properties {
                    private ResourceKey<JukeboxSong> key;
                    public Properties jukeboxPlayable(ResourceKey<JukeboxSong> key) {
                        Probe.record("jukebox:" + key.location());
                        this.key = key;
                        return this;
                    }
                    public ResourceKey<JukeboxSong> key() { return key; }
                }
            }
        """)
        stub("net/minecraft/world/item/RecordItem.java", """
            package net.minecraft.world.item;
            import java.util.function.Supplier;
            import net.minecraft.sounds.SoundEvent;
            public class RecordItem extends Item {
                public RecordItem(int comparator, Supplier<SoundEvent> sound, Properties properties, int ticks) { super(properties); }
            }
        """)
        stub("net/minecraft/sounds/SoundEvent.java", """
            package net.minecraft.sounds;
            import net.minecraft.resources.ResourceLocation;
            public final class SoundEvent {
                public static SoundEvent createVariableRangeEvent(ResourceLocation id) { return new SoundEvent(); }
            }
        """)
        stub("net/minecraftforge/registries/ForgeRegistries.java", """
            package net.minecraftforge.registries;
            public final class ForgeRegistries {
                public static final Object ITEMS = new Object();
                public static final Object SOUND_EVENTS = new Object();
            }
        """)
        stub("net/minecraftforge/registries/RegistryObject.java", """
            package net.minecraftforge.registries;
            import java.util.function.Supplier;
            public final class RegistryObject<T> implements Supplier<T> {
                private final Supplier<? extends T> supplier;
                private int calls;
                RegistryObject(Supplier<? extends T> supplier) { this.supplier = supplier; }
                @Override public T get() { calls++; return supplier.get(); }
                public int calls() { return calls; }
            }
        """)
        stub("net/minecraftforge/registries/DeferredRegister.java", """
            package net.minecraftforge.registries;
            import java.util.function.Supplier;
            public final class DeferredRegister<T> {
                public static <T> DeferredRegister<T> create(Object registry, String namespace) { return new DeferredRegister<>(); }
                public <I extends T> RegistryObject<I> register(String path, Supplier<? extends I> supplier) { return new RegistryObject<>(supplier); }
            }
        """)
    }

    private fun compileAndInvoke(project: Path): String {
        val classes = project.resolve("classes").also { it.createDirectories() }
        val sources = listOf(project.resolve("src/main/java"), project.resolve("runtime-src"))
            .flatMap { root -> Files.walk(root).use { paths -> paths.filter { it.toString().endsWith(".java") }.sorted().toList() } }
        val diagnostics = ByteArrayOutputStream()
        val compiler = assertNotNull(ToolProvider.getSystemJavaCompiler(), "JDK compiler is required")
        val result = compiler.run(
            null, diagnostics, diagnostics,
            "--release", "17", "-proc:none", "-encoding", "UTF-8", "-d", classes.toString(),
            *sources.map(Path::toString).toTypedArray()
        )
        assertEquals(0, result, diagnostics.toString(Charsets.UTF_8))
        return URLClassLoader(arrayOf(classes.toUri().toURL()), null).use { loader ->
            loader.loadClass("example.Probe").getMethod("verify").invoke(null) as String
        }
    }

    private data class Fixture(val project: Path, val mod: Path, val sounds: Path, val items: Path)

    private data class Disc(
        val itemPath: String,
        val itemField: String,
        val soundField: String,
        val soundPath: String,
        val comparator: String,
        val ticks: String,
        val properties: String = "new Item.Properties()",
        val constructor: String = "RecordItem"
    )

    private companion object {
        const val COMPAT_SMC = "com.modporter.generated.smc.compat.LegacyRecordItems"
        val GOLDEN = listOf(
            Disc("music_disc_laoda", "MUSIC_DISC_LAODA", "MUSIC_DISC_LAODA", "music_disc_laoda", "6", "2420"),
            Disc("music_disc_nyan_cat", "MUSIC_DISC_NYAN_CAT", "MUSIC_DISC_NYAN_CAT", "music_disc_nyan_cat", "6", "4520"),
            Disc("music_disc_bad_apple", "MUSIC_DISC_BAD_APPLE", "MUSIC_DISC_BAD_APPLE", "music_disc_bad_apple", "6", "4640"),
            Disc("music_disc_god_pickaxe", "MUSIC_DISC_GOD_PICKAXE", "MUSIC_DISC_GOD_PICKAXE", "music_disc_god_pickaxe", "2", "400"),
            Disc("music_disc_friends_drink", "MUSIC_DISC_FRIENDS_DRINK", "MUSIC_DISC_FRIENDS_DRINK", "music_disc_friends_drink", "6", "3740")
        )
    }
}
