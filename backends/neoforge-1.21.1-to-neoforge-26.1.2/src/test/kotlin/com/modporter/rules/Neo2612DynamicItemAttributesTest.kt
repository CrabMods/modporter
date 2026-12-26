package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612DynamicItemAttributes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612DynamicItemAttributesTest {
    @TempDir lateinit var temp: Path
    private val helper = "com.modporter.generated.example.v2612.item.LegacyDynamicItemAttributes"

    private fun put(root: Path, rel: String, code: String) =
        root.resolve(rel).also { it.parent.createDirectories(); it.writeText(code.trimIndent()) }

    private fun run(source: String): Pair<String, Map<Path, String>> {
        val project = temp.resolve("project-${System.nanoTime()}").createDirectories()
        put(project, "gradle.properties", "mod_id=example\n")
        val api = project.resolve("api")
        put(api, "net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item {}")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack {}")
        put(api, "net/minecraft/world/item/component/ItemAttributeModifiers.java",
            "package net.minecraft.world.item.component; public class ItemAttributeModifiers {}")
        put(project, "src/main/java/example/ExampleSword.java", source)
        val types = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(types))
        types.add(JavaParserTypeSolver(api, config))
        types.add(JavaParserTypeSolver(project.resolve("src/main/java"), config))
        types.add(ReflectionTypeSolver())
        val unit = LexicalPreservingPrinter.setup(JavaParser(config).parse(source.trimIndent()).result.orElseThrow())
        val rule = Neo2612DynamicItemAttributes(project, types)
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

    @Test fun `Item subclass overriding getDefaultAttributeModifiers implements Provider and emits helper`() {
        val (output, files) = run("""
            package example;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.component.ItemAttributeModifiers;
            public class ExampleSword extends Item {
                @Override
                public ItemAttributeModifiers getDefaultAttributeModifiers(ItemStack stack) {
                    return null;
                }
            }
        """)
        assertContains(output, "implements $helper.Provider")
        assertEquals(1, files.size)
        val support = files.values.single()
        assertContains(support, "ItemAttributeModifierEvent")
        assertContains(support, "@EventBusSubscriber(modid = \"example\")")
        assertContains(support, "event.replaceModifier(")
    }

    @Test fun `already implementing Provider from hop 1 is skipped`() {
        val (output, files) = run("""
            package example;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.component.ItemAttributeModifiers;
            public class ExampleSword extends Item implements com.modporter.generated.example.compat.LegacyDynamicItemAttributes.Provider {
                @Override
                public ItemAttributeModifiers getDefaultAttributeModifiers(ItemStack stack) {
                    return null;
                }
            }
        """)
        assertFalse(output.contains(helper))
        assertTrue(files.isEmpty())
    }

    @Test fun `unrelated class or zero-arg getDefaultAttributeModifiers stays untouched`() {
        val (unrelatedOut, unrelatedFiles) = run("""
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.component.ItemAttributeModifiers;
            public class Helper {
                public ItemAttributeModifiers getDefaultAttributeModifiers(ItemStack stack) {
                    return null;
                }
            }
        """)
        assertFalse(unrelatedOut.contains("Provider"))
        assertTrue(unrelatedFiles.isEmpty())

        val (zeroArgOut, zeroArgFiles) = run("""
            package example;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.component.ItemAttributeModifiers;
            public class StaticItem extends Item {
                public ItemAttributeModifiers getDefaultAttributeModifiers() {
                    return null;
                }
            }
        """)
        assertFalse(zeroArgOut.contains("Provider"))
        assertTrue(zeroArgFiles.isEmpty())
    }
}
