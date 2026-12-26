package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.modporter.rules.neoforge1211to2612.Neo2612LegacyCraftingRecipes
import org.junit.jupiter.api.Test
import kotlin.test.assertTrue

class Neo2612LegacyCraftingRecipesTest {
    @Test fun `deferProcessingOutput parses record member under Java 25 regardless of global StaticJavaParser level`() {
        val unit = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)).parse("""
            package com.example.kinetic.recipe;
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
            val actions = Neo2612LegacyCraftingRecipes().plan(unit)
            actions.forEach { it() }
        } finally {
            StaticJavaParser.getParserConfiguration().setLanguageLevel(previous)
        }

        val printed = unit.toString()
        assertTrue(printed.contains("private record DecodedOutput("), printed)
        val reparsed = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)).parse(printed)
        assertTrue(reparsed.isSuccessful, reparsed.problems.joinToString("\n"))
    }

    @Test fun `processingRegistry is idempotent on already-rewritten getters and widens standalone casts`() {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        val alreadyRewritten = parser.parse("""
            package com.example.content.processing.recipe;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import net.minecraft.world.item.crafting.RecipeType;
            public abstract class BaseProcessingRecipe<T> {
                protected RecipeSerializer<?> serializer;
                protected RecipeType<?> type;
                @Override
                @SuppressWarnings("unchecked")
                public net.minecraft.world.item.crafting.RecipeSerializer<? extends net.minecraft.world.item.crafting.Recipe<T>> getSerializer() {
                    return (net.minecraft.world.item.crafting.RecipeSerializer<? extends net.minecraft.world.item.crafting.Recipe<T>>) (net.minecraft.world.item.crafting.RecipeSerializer<?>) (serializer);
                }
                @Override
                @SuppressWarnings("unchecked")
                public net.minecraft.world.item.crafting.RecipeType<? extends net.minecraft.world.item.crafting.Recipe<T>> getType() {
                    return (net.minecraft.world.item.crafting.RecipeType<? extends net.minecraft.world.item.crafting.Recipe<T>>) (net.minecraft.world.item.crafting.RecipeType<?>) (type);
                }
            }
        """.trimIndent()).result.orElseThrow().also {
            it.setStorage(java.nio.file.Path.of("BaseProcessingRecipe.java"))
        }
        Neo2612LegacyCraftingRecipes().plan(alreadyRewritten).forEach { it() }
        val rewrittenText = alreadyRewritten.toString()
        assertTrue(Regex("""@SuppressWarnings""").findAll(rewrittenText).count() == 2, rewrittenText)
        assertTrue(rewrittenText.contains("(net.minecraft.world.item.crafting.RecipeSerializer<? extends net.minecraft.world.item.crafting.Recipe<T>>) (net.minecraft.world.item.crafting.RecipeSerializer<?>) (serializer)"), rewrittenText)

        // Standalone raw 1.21.1 getters get exactly one @SuppressWarnings and wildcard-widened casts.
        val raw = parser.parse("""
            package com.example.content.processing.recipe;
            import net.minecraft.world.item.crafting.RecipeSerializer;
            import net.minecraft.world.item.crafting.RecipeType;
            public abstract class BaseProcessingRecipe<T> {
                protected RecipeSerializer<?> serializer;
                protected RecipeType<?> type;
                public RecipeSerializer<?> getSerializer() {
                    return serializer;
                }
                public RecipeType<?> getType() {
                    return type;
                }
            }
        """.trimIndent()).result.orElseThrow().also {
            it.setStorage(java.nio.file.Path.of("BaseProcessingRecipe.java"))
        }
        Neo2612LegacyCraftingRecipes().plan(raw).forEach { it() }
        val rawText = raw.toString()
        assertTrue(Regex("""@SuppressWarnings\("unchecked"\)""").findAll(rawText).count() == 2, rawText)
        assertTrue(rawText.contains("(RecipeSerializer<? extends net.minecraft.world.item.crafting.Recipe<T>>) (RecipeSerializer<?>) (serializer)"), rawText)
        assertTrue(rawText.contains("(RecipeType<? extends net.minecraft.world.item.crafting.Recipe<T>>) (RecipeType<?>) (type)"), rawText)
    }
}
