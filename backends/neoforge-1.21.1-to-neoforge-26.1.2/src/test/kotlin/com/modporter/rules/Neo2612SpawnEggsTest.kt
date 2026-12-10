package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612ItemVisuals
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import com.modporter.rules.neoforge1211to2612.Neo2612SpawnEggs
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.*
import kotlin.test.*

/** 1.21.1 spawn eggs (DeferredSpawnEggItem, template_spawn_egg models) on 26.1.2. */
class Neo2612SpawnEggsTest {
    @TempDir lateinit var temp: Path
    private val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }
    private fun snapshot(root: Path) = Files.walk(root).use { it.filter { p -> p.isRegularFile() }.toList().associate { p -> root.relativize(p).toString() to p.readText(Charsets.ISO_8859_1) } }
    private val egg = "com.modporter.generated.example.v2612.item.LegacySpawnEggItem"

    private fun api(): Path = temp.resolve("api").also { api ->
        if (api.exists()) return@also
        mapOf(
            "net/minecraft/world/entity/Entity.java" to "package net.minecraft.world.entity; public class Entity {}",
            "net/minecraft/world/entity/Mob.java" to "package net.minecraft.world.entity; public class Mob extends Entity {}",
            "net/minecraft/world/entity/EntityType.java" to "package net.minecraft.world.entity; public class EntityType<T extends Entity> {}",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item { public Item(Properties p) {} public static class Properties {} }",
            "net/minecraft/world/item/SpawnEggItem.java" to "package net.minecraft.world.item; import net.minecraft.world.entity.*; public class SpawnEggItem extends Item { public SpawnEggItem(EntityType<? extends Mob> t, int b, int h, Item.Properties p) { super(p); } public int getColor(int i) { return 0; } public static SpawnEggItem byId(EntityType<?> t) { return null; } }",
            "net/neoforged/neoforge/common/DeferredSpawnEggItem.java" to "package net.neoforged.neoforge.common; import net.minecraft.world.entity.*; import net.minecraft.world.item.*; import java.util.function.Supplier; public class DeferredSpawnEggItem extends SpawnEggItem { public DeferredSpawnEggItem(Supplier<? extends EntityType<? extends Mob>> t, int b, int h, Item.Properties p) { super(null, b, h, p); } protected EntityType<?> getDefaultType() { return null; } }"
        ).forEach { (path, code) -> put(api, path, code) }
    }

    private fun run(root: Path, visuals: Neo2612ItemVisuals): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api(), config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        return Neo2612ApiTypesPass(context, { config }, { solver }, visuals = visuals).apply(root)
    }

    private fun project(name: String, code: String): Path = temp.resolve(name).createDirectories().also { root ->
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/main/java/example/Eggs.java", code)
    }

    private val eggs = """
        package example;
        import java.util.function.Supplier;
        import net.minecraft.world.entity.*;
        import net.minecraft.world.item.*;
        import net.neoforged.neoforge.common.DeferredSpawnEggItem;
        public class Eggs {
            static EntityType<Mob> type() { return null; }
            static final Supplier<DeferredSpawnEggItem> DEFERRED = () -> new DeferredSpawnEggItem(Eggs::type, 0x112233, 0x445566, new Item.Properties());
            static final Supplier<SpawnEggItem> DIRECT = () -> new SpawnEggItem(type(), 0xFFFFFF, -1546072, new Item.Properties());
            static class Slider extends DeferredSpawnEggItem {
                Slider(Supplier<? extends EntityType<? extends Mob>> type, int background, int highlight, Item.Properties properties) { super(type, background, highlight, properties); }
            }
        }
    """

    @Test fun `1_21_1 spawn egg lookups by entity type keep the egg or null`() {
        val root = project("lookup", """
            package example;
            import net.minecraft.world.entity.*;
            import net.minecraft.world.item.*;
            public class Eggs {
                SpawnEggItem find(EntityType<?> type) {
                    SpawnEggItem egg = SpawnEggItem.byId(type);
                    return egg;
                }
            }
        """)
        val result = run(root, Neo2612ItemVisuals())
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Eggs.java").readText()
        assertTrue(output.contains("SpawnEggItem egg = com.modporter.generated.example.v2612.item.LegacySpawnEggs.byId(type);"), output)
        val item = "src/main/java/com/modporter/generated/example/v2612/item"
        assertTrue(root.resolve("$item/LegacySpawnEggs.java").readText().contains("public static @Nullable SpawnEggItem byId(@Nullable EntityType<?> type)"))
        assertFalse(root.resolve("$item/LegacySpawnEggItem.java").exists())
    }

    @Test fun `deferred and direct spawn eggs become the generated egg with 1_21_1 colours`() {        val root = project("accepted", eggs)
        val visuals = Neo2612ItemVisuals()
        val result = run(root, visuals)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Eggs.java").readText()
        assertFalse(output.contains("DeferredSpawnEggItem"), output)
        assertTrue(output.contains("Supplier<$egg> DEFERRED = () -> new $egg(Eggs::type, 0x112233, 0x445566, new Item.Properties())"), output)
        assertTrue(output.contains("new $egg($egg.constructed(type()), 0xFFFFFF, -1546072, new Item.Properties())"), output)
        assertTrue(output.contains("static class Slider extends $egg"), output)
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612/item/LegacySpawnEggItem.java").readText()
        assertTrue(generated.contains("properties.delayedComponent(DataComponents.ENTITY_DATA") && generated.contains("properties.component(DataComponents.ENTITY_DATA, null)"), generated)
        assertTrue(generated.contains("return tintIndex == 0 ? this.backgroundColor : this.highlightColor;"), generated)
        assertTrue(visuals.spawnEggs && visuals.hasColors)
        val tint = root.resolve("src/main/java/com/modporter/generated/example/v2612/client/LegacyItemVisuals.java").readText()
        assertTrue(tint.contains("if (function == null && stack.getItem() instanceof $egg egg) return net.minecraft.util.ARGB.opaque(egg.getColor(layer));"), tint)
    }

    @Test fun `egg forms without a 26_1_2 counterpart refuse atomically`() {
        val refused = mapOf(
            "default-type" to eggs.replace("{ super(type, background, highlight, properties); }",
                "{ super(type, background, highlight, properties); }\n        @Override protected EntityType<?> getDefaultType() { return null; }"),
            "vanilla-subclass" to eggs.replace("static class Slider extends DeferredSpawnEggItem", "static class Slider extends SpawnEggItem")
                .replace("super(type, background, highlight, properties);", "super(type.get(), background, highlight, properties);"))
        for ((name, code) in refused) {
            val root = project("refused-$name", code)
            val before = snapshot(root)
            val result = run(root, Neo2612ItemVisuals())
            assertTrue(result.errors.isNotEmpty(), "unproven spawn egg accepted: $name")
            assertTrue(result.errors.any { if (name == "default-type") "getDefaultType" in it else "SpawnEggItem(type, background, highlight, properties)" in it }, result.errors.joinToString())
            assertEquals(before, snapshot(root), name)
        }
    }

    @Test fun librarySpawnEggAssetsAndModelCodecsBelongToTheConsumingSourceSet() {
        val root = temp.resolve("library").createDirectories()
        put(root, "settings.gradle", "rootProject.name = 'shared'")
        val library = put(root, "src/main/java/com/tterrag/registrate/builders/EntityBuilder.java", """
            package com.tterrag.registrate.builders;
            import net.neoforged.neoforge.common.DeferredSpawnEggItem;
            import net.minecraft.world.item.Item;
            public class EntityBuilder {
                public EntityBuilder defaultSpawnEgg(int first, int second) { spawnEgg(first, second); return this; }
                public Item spawnEgg(int first, int second) {
                    return new DeferredSpawnEggItem(() -> null, first, second, new Item.Properties());
                }
            }
        """)
        val test = put(root, "src/test/java/example/TestMod.java", """
            package example;
            import com.tterrag.registrate.builders.EntityBuilder;
            public class TestMod { void register(EntityBuilder builder) { builder.defaultSpawnEgg(1, 2); } }
        """)
        put(root, "src/test/resources/META-INF/neoforge.mods.toml", "[[mods]]\nmodId=\"testmod\"")
        val solver = CombinedTypeSolver(JavaParserTypeSolver(api()), JavaParserTypeSolver(root.resolve("src/main/java")), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(solver)))
        val eggs = Neo2612SpawnEggs()
        eggs.plan(root, parser.parse(library).result.orElseThrow(), null)
        eggs.observeLibraryUse(root, parser.parse(test).result.orElseThrow(), solver)
        val result = Neo2612ResourcesPass(context, spawnEggs = eggs).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val assets = root.resolve("src/test/resources/assets/testmod/textures/item")
        assertTrue(assets.resolve("modporter_spawn_egg.png").isRegularFile())
        assertTrue(assets.resolve("modporter_spawn_egg_overlay.png").isRegularFile())
        val codecs = root.resolve("src/test/java/com/modporter/generated/testmod/v2612/models")
        assertTrue(codecs.resolve("LegacyRegisteredItemModel.java").readText().contains("\"testmod\", \"modporter_legacy_registered_item\""))
        assertFalse(root.resolve("src/main/resources/assets").exists())
        assertEquals(0, Neo2612ResourcesPass(context, spawnEggs = eggs).apply(root).changeCount)
    }

    @Test fun `template spawn egg models take item generated with the copied 1_21_1 textures and two legacy tints`() {
        val root = temp.resolve("resources").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, "src/generated/resources/assets/example/models/item/moa_spawn_egg.json", """{"parent": "minecraft:item/template_spawn_egg"}""")
        put(root, "src/main/resources/assets/example/models/item/painted_egg.json", """{"parent": "item/template_spawn_egg", "textures": {"layer1": "example:item/spots"}}""")
        val visuals = Neo2612ItemVisuals().also { it.spawnEggs(root, egg) }
        val result = Neo2612ResourcesPass(context, visuals).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val moa = Json.parseToJsonElement(root.resolve("src/generated/resources/assets/example/models/item/moa_spawn_egg.json").readText()).jsonObject
        assertEquals("minecraft:item/generated", moa["parent"]?.jsonPrimitive?.content)
        assertEquals(mapOf("layer0" to "example:item/modporter_spawn_egg", "layer1" to "example:item/modporter_spawn_egg_overlay"),
            moa.getValue("textures").jsonObject.mapValues { it.value.jsonPrimitive.content })
        val painted = Json.parseToJsonElement(root.resolve("src/main/resources/assets/example/models/item/painted_egg.json").readText()).jsonObject
        assertEquals("example:item/spots", painted.getValue("textures").jsonObject["layer1"]?.jsonPrimitive?.content)
        assertEquals("example:item/modporter_spawn_egg", painted.getValue("textures").jsonObject["layer0"]?.jsonPrimitive?.content)
        val definition = Json.parseToJsonElement(root.resolve("src/generated/resources/assets/example/items/moa_spawn_egg.json").readText()).jsonObject
        val tints = legacyItemModelChild(definition, "example:moa_spawn_egg").getValue("tints").jsonArray.map { it.jsonObject }
        assertEquals(listOf(0, 1), tints.map { it.getValue("layer").jsonPrimitive.int })
        assertTrue(tints.all { it.getValue("type").jsonPrimitive.content == "example:modporter_legacy_tint" })
        fun sha(file: Path) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        val textures = root.resolve("src/main/resources/assets/example/textures/item")
        assertEquals("f6b985a0094408770f4b0ba919c2cb6365c6e8b65080334b33617518be2089c1", sha(textures.resolve("modporter_spawn_egg.png")))
        assertEquals("df0075d5081a1f49f0f4de1e1f004764446ecb3233416f7cd027c58823190747", sha(textures.resolve("modporter_spawn_egg_overlay.png")))
        assertTrue(result.changes.any { it.ruleId == "neo2612-spawn-egg-textures" && "499f6897d1837516680f3114072d8106e11c9adcd933fe5cf051b551089b0c99" in it.description })
        // Without a 1.21.1 spawn egg in the project the template's colours have no source.
        val orphan = temp.resolve("orphan").createDirectories()
        put(orphan, "gradle.properties", "mod_id=example\n")
        put(orphan, "src/main/resources/assets/example/models/item/moa_spawn_egg.json", """{"parent": "minecraft:item/template_spawn_egg"}""")
        val before = snapshot(orphan)
        val refused = Neo2612ResourcesPass(context, Neo2612ItemVisuals()).apply(orphan)
        assertTrue(refused.errors.any { "template_spawn_egg" in it && "no 1.21.1 spawn egg" in it }, refused.errors.joinToString())
        assertEquals(before, snapshot(orphan))
    }
}
