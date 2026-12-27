package com.modporter.core.transforms.structural

import com.modporter.core.transforms.build.BuildSystemPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LegacyUnsupportedApiTest {
    @TempDir
    lateinit var project: Path

    private val pass = LegacyMigrationInventoryPrepass(BuildSystemPass())
    private fun write(name: String, text: String) =
        project.resolve("src/main/java/example").createDirectories().resolve(name).apply { writeText(text) }

    private val widget = """
        package example;
        import net.minecraft.client.gui.components.Checkbox;
        class Toggle extends Checkbox {
            Toggle(Component label) { super(0, 0, 20, 20, label, false); }
        }
    """.trimIndent()

    private val remapper = """
        package example;
        import net.minecraftforge.registries.MissingMappingsEvent;
        class Handler {
            void handle(MissingMappingsEvent changes) {
                for (var entry : changes.getAllMappings(Keys.ITEMS)) {
                    if (entry.getKey().getPath().contains("old")) entry.remap(resolve(entry.getKey()));
                }
            }
        }
    """.trimIndent()

    @Test
    fun reportsBothBeforeAnyWritesInAnalysisAndApply() {
        val files = mapOf(
            write("Toggle.java", widget) to widget,
            write("Handler.java", remapper) to remapper,
            write("Other.java", "package example; class Other {}") to "package example; class Other {}"
        )
        for (result in listOf(pass.analyze(project), pass.apply(project))) {
            assertTrue(result.changes.isEmpty())
            assertTrue(result.skipped.isEmpty())
            val error = result.errors.single()
            assertContains(error, "[NON_LOSSLESS_FEATURE] Toggle.java:")
            assertContains(error, "Checkbox superclass constructor")
            assertContains(error, "MissingMappingsEvent.getAllMappings")
            assertEquals(files, files.mapValues { it.key.readText() })
        }
    }

    @Test
    fun identifiesQualifiedAndWildcardOwnersAndSevenArgumentSuper() {
        for (source in listOf(
            widget.replace("components.Checkbox;", "components.*;"),
            widget.replace("import net.minecraft.client.gui.components.Checkbox;", "")
                .replace("extends Checkbox", "extends net.minecraft.client.gui.components.Checkbox")
                .replace("label, false", "label, false, true")
        )) {
            write("Toggle.java", source)
            assertContains(pass.apply(project).errors.single(), "Checkbox superclass constructor")
        }
    }

    @Test
    fun rejectsDirectRemapEvenBesideAnAliasHelper() {
        val mixed = remapper.replace("if (entry", "rename(entry, \"old\", \"new\"); if (entry")
            .replace("void handle", "void rename(MissingMappingsEvent.Mapping<Item> e, String a, String b) {} void handle")
        val file = write("Handler.java", mixed)
        assertContains(pass.apply(project).errors.single(), "MissingMappingsEvent.getAllMappings")
        assertEquals(mixed, file.readText())
    }

    @Test
    fun leavesForeignNamesCommentsAndUnrelatedCallsAlone() {
        write("Toggle.java", widget.replace("net.minecraft.client.gui.components", "foreign"))
        write("Handler.java", remapper.replace("net.minecraftforge.registries", "foreign"))
        write("Comment.java", """
            package example;
            // class Fake extends net.minecraft.client.gui.components.Checkbox {}
            class Comment { String s = "changes.getAllMappings(Keys.ITEMS)"; }
        """.trimIndent())
        assertTrue(pass.apply(project).errors.isEmpty())
    }

    @Test
    fun preservesSeparateAliasAndBuilderPaths() {
        write("Toggle.java", """
            package example;
            import net.minecraft.client.gui.components.Checkbox;
            class Toggle { Checkbox create() { return Checkbox.builder(label, font).build(); } }
        """.trimIndent())
        write("Native.java", """
            package net.minecraft.client.gui.components;
            class Native extends Checkbox {
                Native() { super(0, 0, 20, label, font, false, callback); }
            }
        """.trimIndent())
        for (source in listOf(
            remapper.replace("getAllMappings(Keys.ITEMS)", "getMappings(Keys.ITEMS, MOD_ID)"),
            remapper.replace("entry.remap(resolve(entry.getKey()))", "rename(entry, \"old\", \"new\")"),
            remapper.replace("changes.getAllMappings", "other.getAllMappings"),
            remapper.replace("entry.remap", "other.remap")
        )) {
            write("Handler.java", source)
            assertTrue(pass.apply(project).errors.isEmpty(), source)
        }
    }
}
