package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertContains

class Neo2612RecipeBookContractsTest {
    @TempDir lateinit var project: Path

    @Test fun `server discovery reads use the holder key and retain the legacy null check`() {
        project.resolve("gradle.properties").writeText("mod_id=example\n")
        val sdk = project.resolve("sdk")
        fun source(path: String, text: String) = sdk.resolve(path).also {
            it.parent.createDirectories()
            it.writeText(text)
        }
        source("net/minecraft/world/item/crafting/RecipeHolder.java",
            "package net.minecraft.world.item.crafting; public class RecipeHolder<T> {}")
        source("net/minecraft/stats/RecipeBook.java", """
            package net.minecraft.stats;
            public class RecipeBook {
                public boolean contains(net.minecraft.world.item.crafting.RecipeHolder<?> holder) { return false; }
            }
        """.trimIndent())
        source("net/minecraft/stats/ServerRecipeBook.java", "package net.minecraft.stats; public class ServerRecipeBook extends RecipeBook {}")
        val types = CombinedTypeSolver(JavaParserTypeSolver(sdk), ReflectionTypeSolver())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25)
            .setSymbolResolver(JavaSymbolSolver(types)))
        val unit = LexicalPreservingPrinter.setup(parser.parse("""
            package example;
            import net.minecraft.stats.ServerRecipeBook;
            import net.minecraft.world.item.crafting.RecipeHolder;
            class Probe {
                boolean known(ServerRecipeBook book, RecipeHolder<?> holder) { return book.contains(holder); }
            }
        """.trimIndent()).result.orElseThrow())
        val rule = Neo2612RecipeBookContracts(project, listOf(unit))
        rule.plan(unit, types).forEach { it() }
        val output = Neo2612PrintedSource.printVerified(unit, parser) { LexicalPreservingPrinter.print(unit) }.source
        assertContains(output, "LegacyRecipeBookKeys.contains(book, holder)")
        val helper = rule.generated().values.single()
        assertContains(helper, "Objects.requireNonNull(book);")
        assertContains(helper, "return holder != null && book.contains(holder.id());")
    }
}
