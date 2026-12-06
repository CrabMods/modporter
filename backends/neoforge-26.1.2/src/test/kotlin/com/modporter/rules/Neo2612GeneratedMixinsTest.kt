package com.modporter.rules

import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

/** The shared generated-mixin configuration: its own `[[mixins]]` entry, sponge-mixin 0.17.4 JAVA_25, provenance notes. */
class Neo2612GeneratedMixinsTest {
    @TempDir lateinit var temp: Path

    private fun context() = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
    private val sha = "045d64d5626213716ae83f0e8c2ef11f3832e9b4a9388b91025151540c8b8127"
    private fun mixin(name: String, body: String = "") = Neo2612GeneratedMixins.Mixin(name, "package @PACKAGE@;\npublic abstract class $name {$body}\n",
        "net.minecraft.world.level.chunk.LevelChunk", "net/minecraft/world/level/chunk/LevelChunk.java", sha, family = "block removal")
    private fun project(toml: String? = """
        modLoader="javafml"
        loaderVersion="[4,)"
        license="MIT"
        [[mods]]
        modId="example"
        version="1.0"
        [[mixins]]
        config="example.mixins.json"
    """.trimIndent(), template: Boolean = false): Path {
        val root = temp.resolve("mod")
        root.resolve("src/main/resources").createDirectories()
        root.resolve("gradle.properties").writeText("mod_id=example\n")
        if (toml != null) root.resolve(if (template) "src/main/templates/META-INF/neoforge.mods.toml" else "src/main/resources/META-INF/neoforge.mods.toml")
            .also { it.parent.createDirectories() }.writeText(toml)
        return root
    }

    @Test fun `generated mixins get their own configuration entry beside the project's own mixins`() {
        val root = project()
        val mixins = Neo2612GeneratedMixins()
        assertEquals("com.modporter.generated.example.v2612.mixin.LegacyBlockRemovalMixin", mixins.register(root, mixin("LegacyBlockRemovalMixin")))
        val result = Neo2612ResourcesPass(context(), mixins = mixins).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val toml = root.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText()
        assertTrue(toml.contains("[[mixins]]\nconfig=\"example.mixins.json\""), toml)
        assertTrue(toml.endsWith("\n\n[[mixins]]\n    config = \"example.modporter.mixins.json\"\n"), toml)
        assertEquals(2, Regex("""\[\[mixins]]""").findAll(toml).count(), toml)
        val config = Json.parseToJsonElement(root.resolve("src/main/resources/example.modporter.mixins.json").readText()).jsonObject
        assertEquals(true, config.getValue("required").jsonPrimitive.boolean)
        assertEquals("0.8", config.getValue("minVersion").jsonPrimitive.content)
        assertEquals("com.modporter.generated.example.v2612.mixin", config.getValue("package").jsonPrimitive.content)
        // sponge-mixin 0.17.4 (NeoForge 26.1.2) compiles against class version 69.
        assertEquals("JAVA_25", config.getValue("compatibilityLevel").jsonPrimitive.content)
        assertEquals(listOf("LegacyBlockRemovalMixin"), config.getValue("mixins").jsonArray.map { it.jsonPrimitive.content })
        assertTrue(config.getValue("client").jsonArray.isEmpty() && config.getValue("server").jsonArray.isEmpty())
        assertEquals(1, config.getValue("injectors").jsonObject.getValue("defaultRequire").jsonPrimitive.int)
        val note = result.notes.single { it.section == "Generated mixins" }
        assertTrue(note.text.contains("net.minecraft.world.level.chunk.LevelChunk") && note.text.contains(sha) && note.text.contains("example.modporter.mixins.json"), note.text)
        val (file, source) = mixins.javaSources(root).entries.single()
        assertEquals(root.resolve("src/main/java/com/modporter/generated/example/v2612/mixin/LegacyBlockRemovalMixin.java"), file)
        assertTrue(source.startsWith("package com.modporter.generated.example.v2612.mixin;\n"), source)
        // A second run keeps the one generated entry.
        val again = Neo2612ResourcesPass(context(), mixins = mixins).apply(root)
        assertTrue(again.errors.isEmpty(), again.errors.joinToString())
        assertEquals(toml, root.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText())
    }

    @Test fun `a processed mods toml template declares the generated configuration`() {
        val root = project(template = true)
        val mixins = Neo2612GeneratedMixins()
        mixins.register(root, mixin("LegacyBlockRemovalMixin"))
        val result = Neo2612ResourcesPass(context(), mixins = mixins).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(root.resolve("src/main/templates/META-INF/neoforge.mods.toml").readText().contains("config = \"example.modporter.mixins.json\""))
        assertTrue(root.resolve("src/main/resources/example.modporter.mixins.json").exists())
    }

    @Test fun `generated mixins without a mods toml to declare them fail closed`() {
        val root = project(toml = null)
        val mixins = Neo2612GeneratedMixins()
        mixins.register(root, mixin("LegacyBlockRemovalMixin"))
        val result = Neo2612ResourcesPass(context(), mixins = mixins).apply(root)
        assertTrue(result.errors.any { "need a neoforge.mods.toml to declare example.modporter.mixins.json" in it }, result.errors.joinToString())
        assertFalse(root.resolve("src/main/resources/example.modporter.mixins.json").exists())
    }

    @Test fun `without generated mixins the mods toml gets no generated entry`() {
        val root = project()
        val result = Neo2612ResourcesPass(context(), mixins = Neo2612GeneratedMixins()).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertEquals(1, Regex("""\[\[mixins]]""").findAll(root.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText()).count())
        assertFalse(root.resolve("src/main/resources/example.modporter.mixins.json").exists())
        assertTrue(result.notes.isEmpty())
    }

    @Test fun `one mixin class registered with different contents fails and a reset forgets the project's mixins`() {
        val root = project()
        val mixins = Neo2612GeneratedMixins()
        mixins.register(root, mixin("LegacyBlockRemovalMixin"))
        mixins.register(root, mixin("LegacyBlockRemovalMixin"))
        assertFailsWith<IllegalArgumentException> { mixins.register(root, mixin("LegacyBlockRemovalMixin", " int changed; ")) }
        assertFailsWith<IllegalArgumentException> { mixins.register(root, mixin("not.a.SimpleName")) }
        mixins.reset(root)
        assertTrue(mixins.registered(root).isEmpty())
        assertNull(mixins.configuration(root))
    }

    @Test fun `pre-existing hop1 modporter mixin config triggers v2612 generated mixin config name and is idempotent`() {
        val hop1Config = """
            {
              "required": true,
              "minVersion": "0.8",
              "package": "example.util.modporter.mixin",
              "compatibilityLevel": "JAVA_21",
              "mixins": ["ModPorterLivingEntityInvoker"]
            }
        """.trimIndent()
        val root = project("""
            modLoader="javafml"
            loaderVersion="[4,)"
            license="MIT"
            [[mods]]
            modId="example"
            version="1.0"
            [[mixins]]
            config="example.mixins.json"
            [[mixins]]
            config="example.modporter.mixins.json"
        """.trimIndent())
        root.resolve("src/main/resources/example.modporter.mixins.json").writeText(hop1Config)
        val mixins = Neo2612GeneratedMixins()
        assertEquals("example.v2612.modporter.mixins.json", mixins.configName(root))
        mixins.register(root, mixin("LegacyBlockRemovalMixin"))
        val first = Neo2612ResourcesPass(context(), mixins = mixins).apply(root)
        assertTrue(first.errors.isEmpty(), first.errors.joinToString())
        assertEquals(hop1Config, root.resolve("src/main/resources/example.modporter.mixins.json").readText())
        assertTrue(root.resolve("src/main/resources/example.v2612.modporter.mixins.json").exists())
        val toml = root.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText()
        assertTrue(toml.contains("config=\"example.modporter.mixins.json\""), toml)
        assertTrue(toml.contains("config = \"example.v2612.modporter.mixins.json\""), toml)
        // Idempotent second run keeps both configs without error.
        val second = Neo2612ResourcesPass(context(), mixins = mixins).apply(root)
        assertTrue(second.errors.isEmpty(), second.errors.joinToString())
        assertEquals(toml, root.resolve("src/main/resources/META-INF/neoforge.mods.toml").readText())
    }
}
