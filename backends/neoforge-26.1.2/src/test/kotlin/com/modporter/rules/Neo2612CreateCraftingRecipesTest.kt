package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.modporter.rules.neoforge1211to2612.Neo2612CreateCraftingRecipes
import org.junit.jupiter.api.Test
import kotlin.test.assertTrue

class Neo2612CreateCraftingRecipesTest {
    @Test fun `deferProcessingOutput parses record member under Java 25 regardless of global StaticJavaParser level`() {
        val unit = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)).parse("""
            package com.simibubi.create.content.processing.recipe;
            import com.google.gson.JsonElement;
            import net.minecraft.world.item.ItemStack;
            public class ProcessingOutput {
                private final ItemStack stack;
                private final float chance;
                public ProcessingOutput(ItemStack stack, float chance) {
                    this.stack = stack;
                    this.chance = chance;
                }
                public ProcessingOutput(int emptyTag) {
                    this.stack = ItemStack.EMPTY;
                    this.chance = 1;
                }
                public ItemStack getStack() { return stack; }
                public ItemStack rollOutput() { return stack; }
                public JsonElement serialize() { return null; }
                public static ProcessingOutput deserialize(JsonElement je) {
                    ItemStack itemstack = ItemStack.EMPTY;
                    float chance = 1;
                    return new ProcessingOutput(itemstack, chance);
                }
            }
        """.trimIndent()).result.orElseThrow().also {
            it.setStorage(java.nio.file.Path.of("ProcessingOutput.java"))
        }

        val previous = StaticJavaParser.getParserConfiguration().languageLevel
        StaticJavaParser.getParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_11)
        try {
            val actions = Neo2612CreateCraftingRecipes(enabled = true).plan(unit)
            actions.forEach { it() }
        } finally {
            StaticJavaParser.getParserConfiguration().setLanguageLevel(previous)
        }

        val printed = unit.toString()
        assertTrue(printed.contains("private record DecodedOutput("), printed)
        val reparsed = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)).parse(printed)
        assertTrue(reparsed.isSuccessful, reparsed.problems.joinToString("\n"))
    }
}
