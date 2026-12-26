package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612CreativeTabDisplay
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612CreativeTabDisplayTest {
    @TempDir lateinit var temp: Path
    private val helper = "com.modporter.generated.example.v2612.item.LegacyCreativeTabDisplay"

    private fun put(root: Path, rel: String, code: String) =
        root.resolve(rel).also { it.parent.createDirectories(); it.writeText(code.trimIndent()) }

    private fun run(source: String): Pair<String, Map<Path, String>> {
        val project = temp.resolve("project-${System.nanoTime()}").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        val api = project.resolve("api")
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item {}")
        put(api, "net/minecraft/world/item/CreativeModeTab.java", """
            package net.minecraft.world.item;
            import java.util.Collection;
            public class CreativeModeTab {
                public static Builder builder() { return new Builder(); }
                public interface Output { void accept(Item item); }
                public interface DisplayItemsGenerator { void accept(Object params, Output output); }
                public static class Builder {
                    public Builder title(Object title) { return this; }
                    public Builder displayItems(DisplayItemsGenerator generator) { return this; }
                    public Builder displayItems(Collection<Item> items) { return this; }
                    public CreativeModeTab build() { return new CreativeModeTab(); }
                }
            }
        """)
        put(project, "src/main/java/example/Tabs.java", source)
        val types = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types))
        types.add(JavaParserTypeSolver(api, config))
        types.add(JavaParserTypeSolver(project.resolve("src/main/java"), config))
        types.add(ReflectionTypeSolver())
        val unit = LexicalPreservingPrinter.setup(JavaParser(config).parse(source.trimIndent()).result.orElseThrow())
        val rule = Neo2612CreativeTabDisplay(project, types)
        rule.plan(unit).forEach { it() }
        rule.lateActions(unit).forEach { it() }
        val printed = LexicalPreservingPrinter.print(unit)
        assertEquals(
            JavaParser().parse(unit.toString()).result.orElseThrow(),
            JavaParser().parse(printed).result.orElseThrow(),
            printed
        )
        return printed to rule.generated()
    }

    @Test fun `CreativeModeTab Builder displayItems generator wraps in LegacyCreativeTabDisplay`() {
        val (output, files) = run("""
            package example;
            import net.minecraft.world.item.CreativeModeTab;
            import net.minecraft.world.item.Item;
            class Tabs {
                CreativeModeTab make(Item a) {
                    return CreativeModeTab.builder()
                        .title("Example")
                        .displayItems((parameters, output) -> {
                            output.accept(a);
                            output.accept(a);
                        })
                        .build();
                }
            }
        """)
        assertContains(output, ".displayItems($helper.wrap((parameters, output) -> {")
        assertEquals(1, files.size)
        val support = files.values.single()
        assertContains(support, "ItemStackLinkedSet.createTypeAndComponentsSet()")
        assertContains(support, "public static CreativeModeTab.DisplayItemsGenerator wrap(")
    }

    @Test fun `collection overload and unrelated displayItems receivers stay untouched`() {
        val (output, files) = run("""
            package example;
            import java.util.List;
            import net.minecraft.world.item.CreativeModeTab;
            import net.minecraft.world.item.Item;
            class Other {
                Other displayItems(java.util.function.BiConsumer<Object, Object> fn) { return this; }
            }
            class Tabs {
                CreativeModeTab makeCollection(List<Item> items) {
                    return CreativeModeTab.builder().displayItems(items).build();
                }
                Other makeOther() {
                    return new Other().displayItems((a, b) -> {});
                }
            }
        """)
        assertFalse(output.contains("$helper."), output)
        assertTrue(files.isEmpty())
    }
}
