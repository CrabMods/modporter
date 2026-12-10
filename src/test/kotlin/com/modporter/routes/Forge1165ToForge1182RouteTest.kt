package com.modporter.routes

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.rules.RulePackProvider
import com.modporter.rules.RulePacks
import java.nio.file.Files
import java.nio.file.Path
import java.util.ServiceLoader
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class Forge1165ToForge1182RouteTest {
    @TempDir
    lateinit var stage: Path

    private val plan get() = MigrationRoutes.planner.plan(
        PlatformCoordinate("forge", "1.16.5"), PlatformCoordinate("forge", "1.18.2")
    )
    private val pristine = """{"note":true,"pack":{"pack_format":6,"description":{"text":"Demo"}}}"""

    @Test
    fun experimentalProviderMigratesTranslationOnlyMetadata() {
        assertFailsWith<IllegalArgumentException> { MigrationEngine.context(plan) }
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val providers = ServiceLoader.load(RulePackProvider::class.java)
        assertEquals(1, providers.count { it.id == "forge1165-forge1182" })
        assertEquals(1, providers.count { it.id == "forge1201-neoforge1211" })
        assertEquals(1, providers.count { it.id == "neoforge1211-neoforge2612" })
        assertFailsWith<IllegalArgumentException> {
            RulePacks.create("forge1201-neoforge1211", context, PipelineOptions())
        }
        for ((from, to) in listOf("forge@1.20.1" to "neoforge@1.21.1", "neoforge@1.21.1" to "neoforge@26.1.2")) {
            val original = MigrationRoutes.planner.plan(PlatformCoordinate.parse(from), PlatformCoordinate.parse(to))
            assertEquals(1, original.steps.size)
            val originalContext = MigrationEngine.context(original, allowExperimental = true)
            assertFailsWith<IllegalArgumentException> {
                RulePacks.create("forge1165-forge1182", originalContext, PipelineOptions())
            }
        }
        for (namespace in listOf("sample_alpha", "unrelated.beta")) {
            val root = stage.resolve(namespace)
            val metadata = write(root, "pack.mcmeta", pristine)
            val translations = write(root, "assets/$namespace/lang/en_us.json", """{"item.example":"Test"}""")
            val originalTranslations = Files.readString(translations)
            val options = PipelineOptions(offline = true)
            val preview = MigrationEngine.run(root, context, options, dryRun = true)
            assertEquals(1, preview.totalChanges)
            assertEquals(pristine, Files.readString(metadata))
            val result = MigrationEngine.run(root, context, options)
            assertEquals(1, result.totalChanges)
            assertEquals(0, result.totalErrors)
            val document = Json.parseToJsonElement(Files.readString(metadata)).jsonObject
            val pack = document.getValue("pack").jsonObject
            assertEquals("8", pack.getValue("pack_format").jsonPrimitive.content)
            assertEquals("Demo", pack.getValue("description").jsonObject.getValue("text").jsonPrimitive.content)
            assertEquals("true", document.getValue("note").jsonPrimitive.content)
            assertEquals(originalTranslations, Files.readString(translations))
            assertEquals(0, MigrationEngine.run(root, context, options).totalChanges)
        }
    }

    @Test
    fun declinesMixedUnsupportedAndMalformedPayloads() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        for ((index, extra) in listOf(
            "data/x/recipes/example.json" to "{}",
            "assets/x/models/item/example.json" to "{}",
            "assets/x/lang/fr_fr.json" to """{"example":42}""",
            "assets/x/lang/fr_fr.json" to "{truncated"
        ).withIndex()) {
            val root = stage.resolve(index.toString())
            val metadata = write(root, "pack.mcmeta", pristine)
            write(root, "assets/x/lang/en_us.json", """{"example":"Text"}""")
            write(root, extra.first, extra.second)
            val result = MigrationEngine.run(root, context, PipelineOptions(offline = true))
            assertEquals(0, result.totalChanges)
            assertEquals(1, result.totalSkipped)
            assertEquals(pristine, Files.readString(metadata))
        }
        assertFalse(MigrationRoutes.all.any { it.id == context.route.id && it.status == RouteStatus.AVAILABLE })
    }

    private fun write(project: Path, relative: String, content: String): Path =
        project.resolve("src/main/resources").resolve(relative).also {
            Files.createDirectories(it.parent)
            Files.writeString(it, content)
        }
}
