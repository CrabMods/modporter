// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo2612ToolComponentConstructorsTest {
    @TempDir
    lateinit var temp: Path

    private fun stubWorld(src: Path) {
        fun write(rel: String, content: String) {
            val f = src.resolve(rel)
            f.parent.createDirectories()
            f.writeText(content.trimIndent())
        }
        write(
            "net/minecraft/tags/TagKey.java",
            "package net.minecraft.tags; public record TagKey<T>(String id) {}"
        )
        write(
            "net/minecraft/core/HolderSet.java",
            "package net.minecraft.core; public interface HolderSet<T> {}"
        )
        write(
            "net/minecraft/world/level/block/Block.java",
            "package net.minecraft.world.level.block; public class Block {}"
        )
        write(
            "net/minecraft/world/item/component/Tool.java",
            """
            package net.minecraft.world.item.component;
            import java.util.List;
            import net.minecraft.core.HolderSet;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.level.block.Block;
            public record Tool(List<Rule> rules, float defaultMiningSpeed, int damagePerBlock) {
                public record Rule(HolderSet<Block> blocks, float speed) {
                    public static Rule minesAndDrops(TagKey<Block> blocks, float speed) { return null; }
                    public static Rule deniesDrops(TagKey<Block> blocks) { return null; }
                    public static Rule overrideSpeed(TagKey<Block> blocks, float speed) { return null; }
                    public static Rule minesAndDrops(HolderSet<Block> blocks, float speed) { return null; }
                }
            }
            """
        )
        write(
            "com/example/OtherTool.java",
            """
            package com.example;
            import java.util.List;
            public record OtherTool(List<Object> rules, float speed, int damage) {}
            """
        )
    }

    @Test
    fun `rewrites 3-arg Tool ctor and TagKey Tool Rule factories while ignoring unrelated types`() {
        val stubs = temp.resolve("stubs").createDirectories()
        stubWorld(stubs)
        val solver = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(stubs))
        val parser = JavaParser(
            ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
                .setSymbolResolver(JavaSymbolSolver(solver))
        )
        val sample = parser.parse(
            """
            package com.example;
            import java.util.List;
            import net.minecraft.core.HolderSet;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.component.Tool;
            import net.minecraft.world.level.block.Block;
            public class MyItem {
                public static Tool make(TagKey<Block> tag, HolderSet<Block> hs) {
                    var r1 = Tool.Rule.minesAndDrops(tag, 5.0F);
                    var r2 = Tool.Rule.deniesDrops(tag);
                    var r3 = Tool.Rule.overrideSpeed(tag, 2.0F);
                    var r4 = Tool.Rule.minesAndDrops(hs, 3.0F);
                    var other = new OtherTool(List.of(), 1.0F, 1);
                    return new Tool(List.of(r1, r2, r3, r4), 1.0F, 1);
                }
            }
            """.trimIndent()
        ).result.orElseThrow()

        val rule = Neo2612ToolComponentConstructors(listOf(sample), solver)
        rule.plan(sample).forEach { it() }
        val out = sample.toString()

        assertTrue("new Tool(List.of(r1, r2, r3, r4), 1.0F, 1, true)" in out, out)
        assertTrue("Tool.Rule.minesAndDrops(net.minecraft.core.registries.BuiltInRegistries.acquireBootstrapRegistrationLookup(net.minecraft.core.registries.BuiltInRegistries.BLOCK).getOrThrow(tag), 5.0F)" in out, out)
        assertTrue("Tool.Rule.deniesDrops(net.minecraft.core.registries.BuiltInRegistries.acquireBootstrapRegistrationLookup(net.minecraft.core.registries.BuiltInRegistries.BLOCK).getOrThrow(tag))" in out, out)
        assertTrue("Tool.Rule.overrideSpeed(net.minecraft.core.registries.BuiltInRegistries.acquireBootstrapRegistrationLookup(net.minecraft.core.registries.BuiltInRegistries.BLOCK).getOrThrow(tag), 2.0F)" in out, out)
        assertTrue("Tool.Rule.minesAndDrops(hs, 3.0F)" in out, out)
        assertFalse("new OtherTool(List.of(), 1.0F, 1, true)" in out, out)
        assertEquals(1, rule.notes().size)
    }

    @Test
    fun `rewrites Tool with poly List of empty and inline Rule factory even under 2612 4-arg stub`() {
        val stubs = temp.resolve("stubs2612").createDirectories()
        fun write(rel: String, content: String) {
            val f = stubs.resolve(rel)
            f.parent.createDirectories()
            f.writeText(content.trimIndent())
        }
        write("net/minecraft/tags/TagKey.java", "package net.minecraft.tags; public record TagKey<T>(String id) {}")
        write("net/minecraft/core/HolderSet.java", "package net.minecraft.core; public interface HolderSet<T> {}")
        write("net/minecraft/world/level/block/Block.java", "package net.minecraft.world.level.block; public class Block {}")
        write(
            "net/minecraft/world/item/component/Tool.java",
            """
            package net.minecraft.world.item.component;
            import java.util.List;
            import net.minecraft.core.HolderSet;
            import net.minecraft.world.level.block.Block;
            public record Tool(List<Rule> rules, float defaultMiningSpeed, int damagePerBlock, boolean canDestroyBlocksInCreative) {
                public record Rule(HolderSet<Block> blocks, float speed) {
                    public static Rule minesAndDrops(HolderSet<Block> blocks, float speed) { return null; }
                }
            }
            """
        )
        val solver = CombinedTypeSolver(ReflectionTypeSolver(), JavaParserTypeSolver(stubs))
        val parser = JavaParser(
            ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
                .setSymbolResolver(JavaSymbolSolver(solver))
        )
        val sample = parser.parse(
            """
            package com.example;
            import java.util.List;
            import net.minecraft.core.HolderSet;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.component.Tool;
            import net.minecraft.world.level.block.Block;
            public class CowToolsSample {
                private static final TagKey<Block> TAG = new TagKey<>("x");
                public static Tool empty() {
                    return new Tool(List.of(), 1.0F, 1);
                }
                public static Tool tagged() {
                    return new Tool(List.of(Tool.Rule.minesAndDrops(TAG, 5.0F)), 1.0F, 1);
                }
                public static Tool already(HolderSet<Block> hs) {
                    return new Tool(List.of(Tool.Rule.minesAndDrops(hs, 2.0F)), 1.0F, 1, false);
                }
            }
            """.trimIndent()
        ).result.orElseThrow()

        val rule = Neo2612ToolComponentConstructors(listOf(sample), solver)
        rule.plan(sample).forEach { it() }
        val out = sample.toString()

        assertTrue("new Tool(List.of(), 1.0F, 1, true)" in out, out)
        assertTrue("acquireBootstrapRegistrationLookup(net.minecraft.core.registries.BuiltInRegistries.BLOCK).getOrThrow(TAG)" in out, out)
        assertTrue("new Tool(List.of(Tool.Rule.minesAndDrops(hs, 2.0F)), 1.0F, 1, false)" in out, out)
    }
}
