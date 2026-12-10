package com.modporter.routes

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.rules.RulePacks
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class Forge1182ToForge1192RouteTest {
    @TempDir
    lateinit var workspace: Path

    private val sourceMetadata = """{ "pack" : {"pack_format" : 8, "description":"8 example"} }""" + "\n"
    private val plan get() = MigrationRoutes.planner.plan(
        PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2")
    )

    @Test
    fun independentNamespacesArePreviewedAndAppliedWithoutEditingTranslations() {
        assertFailsWith<IllegalArgumentException> { MigrationEngine.context(plan) }
        val context = MigrationEngine.context(plan, allowExperimental = true)
        assertEquals(8, context.source.resourcePackFormat)
        assertEquals(9, context.target.resourcePackFormat)
        assertEquals(9, context.source.dataPackFormat)
        assertEquals(10, context.target.dataPackFormat)
        assertFailsWith<IllegalArgumentException> {
            RulePacks.create("forge1201-neoforge1211", context, PipelineOptions())
        }

        for (namespace in listOf("unrelated_fixture", "arbitrary.namespace")) {
            val fixture = workspace.resolve(namespace)
            val metadata = resource(fixture, "pack.mcmeta", sourceMetadata)
            val language = resource(fixture, "assets/$namespace/lang/en_us.json", """{"sample":"Translation"}""")
            val expectedLanguage = Files.readString(language)
            val opts = PipelineOptions(offline = true)
            val preview = MigrationEngine.run(fixture, context, opts, dryRun = true)
            assertEquals(1, preview.totalChanges)
            assertEquals(sourceMetadata, Files.readString(metadata))
            val applied = MigrationEngine.run(fixture, context, opts)
            assertEquals(1, applied.totalChanges)
            assertEquals(sourceMetadata.replaceFirst(" : 8,", " : 9,"), Files.readString(metadata))
            assertEquals(expectedLanguage, Files.readString(language))
            assertEquals(0, MigrationEngine.run(fixture, context, opts).totalChanges)
        }
    }

    @Test
    fun rejectsMixedPayloadAndAmbiguousMetadata() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        for ((i, name) in listOf("data/untied/recipes/sample.json", "assets/untied/models/example.json",
            "assets/untied/lang/de_de.json").withIndex()) {
            val root = workspace.resolve("negative-$i")
            val metadata = resource(root, "pack.mcmeta", sourceMetadata)
            resource(root, "assets/untied/lang/en_us.json", """{"sample":"Translation"}""")
            resource(root, name, """{"field":42}""")
            val applied = MigrationEngine.run(root, context, PipelineOptions(offline = true))
            assertEquals(0, applied.totalChanges)
            assertEquals(1, applied.totalSkipped)
            assertEquals(sourceMetadata, Files.readString(metadata))
        }
        val root = workspace.resolve("duplicate")
        resource(root, "assets/untied/lang/en_us.json", """{"sample":"Translation"}""")
        val invalid = sourceMetadata.replaceFirst(
            """"pack_format" : 8""", """"pack_format" : 7, "pack_format" : 8"""
        )
        val metadata = resource(root, "pack.mcmeta", invalid)
        val result = MigrationEngine.run(root, context, PipelineOptions(offline = true))
        assertEquals(0, result.totalChanges)
        assertEquals(1, result.totalSkipped)
        assertEquals(invalid, Files.readString(metadata))
    }

    @Test
    fun migratesBothChatFactoriesWithoutChangingArgumentsCommentsOrFormatting() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val original = """
            package distinct.owners;
            import net.minecraft.network.chat.TextComponent;
            import net.minecraft.network.chat.TranslatableComponent;
            class Demo {
                Object make() {
                    // new TextComponent("leave this comment")
                    return new TranslatableComponent("key", new TextComponent("hello")).withStyle(x -> x);
                }
            }
        """.trimIndent().replace("    ", "\t").replace("\n", "\r\n") + "\r\n"
        val src = java(workspace, "positive", original)
        val planner = MigrationEngine.run(workspace.resolve("positive"), context, PipelineOptions(offline = true), dryRun = true)
        assertEquals(2, planner.totalChanges)
        assertEquals(original, Files.readString(src))
        val applied = MigrationEngine.run(workspace.resolve("positive"), context, PipelineOptions(offline = true))
        assertEquals(2, applied.totalChanges)
        val expected = original
            .replace("import net.minecraft.network.chat.TextComponent;", "import net.minecraft.network.chat.Component;")
            .replace("import net.minecraft.network.chat.TranslatableComponent;", "")
            .replace("""new TextComponent("hello")""", """Component.literal("hello")""")
            .replace("""new TranslatableComponent("key",""", """Component.translatable("key",""")
        assertEquals(expected, Files.readString(src))
        assertEquals(0, MigrationEngine.run(workspace.resolve("positive"), context, PipelineOptions(offline = true)).totalChanges)
    }

    @Test
    fun preservesUnsupportedChatShapesAndUnrelatedSameSpelling() {
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val input = listOf(
            "import something.else.TextComponent; class Demo { Object run() { return new TextComponent(\"x\"); } }",
            "import net.minecraft.network.chat.*; class Demo { Object run() { return new TextComponent(\"x\"); } }",
            "import net.minecraft.network.chat.TextComponent; class Demo { TextComponent field = new TextComponent(\"x\"); }",
            "import net.minecraft.network.chat.TextComponent; class Demo { Object run() { var field = new TextComponent(\"x\"); return field; } }",
            "import net.minecraft.network.chat.TextComponent; class Demo { Object run() { return new TextComponent(\"x\").getContents(); } }",
            "import net.minecraft.network.chat.TextComponent; import other.Component; class Demo { Object run() { return new TextComponent(\"x\"); } }",
            "import net.minecraft.network.chat.TextComponent; class Demo { Object run() { Object Component = null; return new TextComponent(\"x\"); } }",
            "import net.minecraft.network.chat.TextComponent; class Demo { Object run() { return new /* important */ TextComponent(\"x\"); } }",
            "import net.minecraft.network.chat.TextComponent; class Demo { Object run() { return new TextComponent(\"x\") {}; } }",
            "import net.minecraft.network.chat.TextComponent; class Demo { java.util.function.Function<String,Object> f = TextComponent::new; }",
            "import net.minecraft.network.chat.TextComponent; class Demo { Object f = new TextComponent(\"x\"); static class TextComponent {} }",
        )
        for ((i, original) in input.withIndex()) {
            val name = "chat-negative-$i"
            val src = java(workspace, name, original)
            val result = MigrationEngine.run(workspace.resolve(name), context, PipelineOptions(offline = true))
            assertEquals(0, result.totalChanges, name)
            assertEquals(original, Files.readString(src), name)
        }
    }

    private fun java(root: Path, sourceSet: String, body: String): Path =
        root.resolve(sourceSet).resolve("src/main/java/demo/Demo.java").also {
            Files.createDirectories(it.parent)
            Files.writeString(it, body)
        }

    private fun resource(project: Path, name: String, body: String): Path =
        project.resolve("src/main/resources").resolve(name).also {
            Files.createDirectories(it.parent)
            Files.writeString(it, body)
        }
}
