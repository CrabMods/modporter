package com.modporter.rules

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612GlobalLootResourcesTest {
    @TempDir lateinit var temp: Path
    private val main = "src/main/resources/"
    private val list = "data/neoforge/loot_modifiers/global_loot_modifiers.json"
    private val archive = "META-INF/modporter/neoforge-26.1.2/"
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value) }
    private fun fixture(name: String, selection: String = """{"replace":false,"entries":["example:z","example:a","example:m"]}"""): Path {
        val root = temp.resolve(name).createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        put(root, main + list, selection)
        for (id in listOf("z", "a", "m", "unused")) put(root, main + "data/example/loot_modifiers/$id.json", """{"type":"example:ordering_probe","conditions":[],"label":"$id"}""")
        return root
    }
    private fun pass() = Neo2612ResourcesPass(MigrationEngine.context(MigrationRoutes.planner.plan(
        PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true))
    private fun tree(root: Path) = Files.walk(root).use { files -> files.filter { it.isRegularFile() }.toList().associate { root.relativize(it).toString() to it.readBytes().toList() } }
    @Test fun `ordered source selection gets distinct native priorities and unselected definitions stay inactive`() {
        val root = fixture("normal")
        val original = root.resolve(main + list).readBytes().toList()
        val unused = root.resolve(main + "data/example/loot_modifiers/unused.json").readText()
        val before = tree(root)
        val preview = pass().analyze(root)
        assertTrue(preview.errors.isEmpty(), preview.errors.toString()); assertEquals(before, tree(root))
        val result = pass().apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        assertFalse(root.resolve(main + list).exists())
        assertEquals(original, root.resolve(main + archive + "legacy-global-loot-modifiers.json").readBytes().toList())
        for ((id, priority) in listOf("z" to 1002, "a" to 1001, "m" to 1000)) {
            val json = Json.parseToJsonElement(root.resolve(main + "data/example/loot_modifiers/$id.json").readText()).jsonObject
            assertEquals(priority, json.getValue("priority").jsonPrimitive.int)
            assertEquals(id, json.getValue("label").jsonPrimitive.content)
            assertEquals(JsonArray(emptyList()), json["conditions"])
        }
        assertFalse(root.resolve(main + "data/example/loot_modifiers/unused.json").exists())
        assertEquals(unused, root.resolve(main + archive + "disabled-loot-modifiers/example/unused.json").readText())
        val again = pass().apply(root)
        assertTrue(again.errors.isEmpty(), again.errors.toString()); assertTrue(again.changes.isEmpty(), again.changes.toString())
    }
    @Test fun `cross pack control foreign ids duplicate selections and authored priorities refuse atomically`() {
        val selections = listOf(
            """{"replace":true,"entries":["example:z"]}""",
            """{"replace":false,"entries":["foreign:z"]}""",
            """{"replace":false,"entries":["example:z","example:z"]}""",
            """{"replace":false,"entries":["example:missing"]}""")
        for ((i, source) in selections.withIndex()) {
            val root = fixture("refused$i", source); val before = tree(root)
            assertTrue(pass().apply(root).errors.isNotEmpty()); assertEquals(before, tree(root))
        }
        val root = fixture("priority")
        put(root, main + "data/example/loot_modifiers/z.json", """{"type":"example:ordering_probe","conditions":[],"priority":7}""")
        val before = tree(root)
        assertTrue(pass().apply(root).errors.any { "Authored priority" in it }); assertEquals(before, tree(root))
    }
    @Test fun `a source data generator that could overwrite priority output needs explicit source id transport`() {
        val root = fixture("generator")
        put(root, "src/main/java/example/Provider.java", """
            package example;
            import net.neoforged.neoforge.common.data.GlobalLootModifierProvider;
            abstract class Provider extends GlobalLootModifierProvider { void start() { add("z", null); } }
        """.trimIndent())
        val before = tree(root)
        assertTrue(pass().apply(root).errors.any { "datagen priority transport" in it }); assertEquals(before, tree(root))
    }
    @Test fun `generated global list inputs cannot be silently erased by the native generator cache`() {
        val root = fixture("generated")
        val old = root.resolve(main + list)
        val target = root.resolve("src/generated/resources/$list"); target.parent.createDirectories(); Files.move(old, target)
        val before = tree(root)
        assertTrue(pass().apply(root).errors.any { "datagen priority transport" in it }); assertEquals(before, tree(root))
    }
}
