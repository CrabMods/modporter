package com.modporter.core.transforms.structural

import com.modporter.core.transforms.build.BuildSystemPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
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

    private fun assertAtomicRefusal(reason: String) {
        fun snapshot() = Files.walk(project).use { files ->
            files.toList().associate { project.relativize(it) to if (Files.isDirectory(it)) null else it.readText() }
        }
        val before = snapshot()
        for (run in listOf(pass::analyze, pass::apply)) {
            val result = run(project)
            assertTrue(result.changes.isEmpty() && result.skipped.isEmpty())
            assertContains(result.errors.single(), "[NON_LOSSLESS_FEATURE]")
            assertContains(result.errors.single(), reason)
            assertEquals(before, snapshot())
        }
    }

    @Test
    fun refusesCheckboxBooleanParameterAndParenthesizedLiteral() {
        for (showLabel in listOf("showLabel", "((true))")) {
            write("Toggle.java", widget.replace("Component label", "Component label, boolean selected, boolean showLabel")
                .replace("label, false", "label, selected, $showLabel"))
            assertAtomicRefusal("Checkbox superclass constructor")
        }
    }

    private val eager = """
        package example;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.world.item.enchantment.Enchantments;
        import net.minecraft.world.item.enchantment.Enchantment;
        import net.minecraft.world.item.enchantment.EnchantmentInstance;
        enum Offers {
            TOOL(make(Enchantments.UNBREAKING, 2));
            Offers(ItemStack item) {}
            private static ItemStack make(Enchantment effect, int level) {
                ItemStack result = create();
                result.enchant(effect, level);
                return result;
            }
        }
    """.trimIndent()

    @Test
    fun refusesEnumFactoriesThatNeedAHolderDuringInitialization() {
        for (input in listOf(eager, eager.replace("result.enchant(effect, level);",
            "createBook(new EnchantmentInstance(effect, level));"))) {
            write("Offers.java", input)
            assertAtomicRefusal("Eager enum enchantment")
        }
    }

    @Test
    fun ignoresUnrelatedFactoriesAndDeferredEnchantmentLookups() {
        for (input in listOf(
            eager.replace("net.minecraft.world.item.enchantment.Enchantments", "other.Enchantments"),
            eager.replace("net.minecraft.world.item.enchantment.Enchantment;", "other.Enchantment;"),
            eager.replace("net.minecraft.world.item.ItemStack", "other.ItemStack"),
            eager.replace("TOOL(make", "TOOL(() -> make")
                .replace("Offers(ItemStack item)", "Offers(java.util.function.Supplier<ItemStack> item)"),
            eager.replace("result.enchant(effect, level);", "log(effect, level);"),
            eager.replace("result.enchant(effect, level);", "result.enchant(another, level);"),
            eager.replace("Offers(ItemStack item) {}",
                "Offers(ItemStack item) {} static class Enchantments {}")
        )) {
            write("Offers.java", input)
            assertTrue(pass.apply(project).errors.isEmpty(), input)
        }
    }

    @Test
    fun refusesWrappedAllNamespaceRemapAtomically() {
        write("Other.java", "package example; class Other {}")
        for (loop in listOf(
            "for (var m : (changes.getAllMappings(key))) { (m).remap(resolve(m)); }",
            "for (var m : (((changes)).getAllMappings(key))) { ((m)).remap(resolve(m)); }",
            "var c = (changes); var all = (c.getAllMappings(key)); for (var m : (all)) { var alias = (m); alias.remap(resolve(m)); }",
            "for (var m : changes.getAllMappings(key)) { Mapping alias; (alias) = (m); alias.remap(resolve(m)); }"
        )) {
            write("Handler.java", """
                package example;
                import net.minecraftforge.registries.MissingMappingsEvent;
                class Handler {
                    void handle(MissingMappingsEvent changes) {
                        for (var entry : changes.getAllMappings(key)) { rename(entry, "old", "new"); }
                        $loop
                    }
                }
            """.trimIndent())
            assertAtomicRefusal("MissingMappingsEvent.getAllMappings")
        }
    }

    @Test
    fun ignoresShadowingEventAndMappingDeclarations() {
        val source = """
            package example;
            import net.minecraftforge.registries.MissingMappingsEvent;
            class Handler {
                void handle(MissingMappingsEvent changes) {
                    class Local {
                        void other(Other changes) {
                            for (var m : (changes.getAllMappings(key))) { (m).remap(resolve(m)); }
                        }
                    }
                    for (var m : ((changes).getAllMappings(key))) {
                        class Inner { void use(Other m) { (m).remap(resolve(m)); } }
                    }
                }
            }
        """.trimIndent()
        val file = write("Handler.java", source)
        assertTrue(pass.apply(project).errors.isEmpty())
        assertEquals(source, file.readText())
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
