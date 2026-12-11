package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165NativeVoxelBoxTest {
    @TempDir lateinit var tmp: Path

    private fun run(body: String, target: Boolean = true): Pair<com.modporter.core.pipeline.PassResult, String> {
        val pins = listOf("old", "target", "tsrg", "moj")
            .map { System.getProperty("modporter.native.namespace.$it") }
        assumeTrue(pins.all { it != null }, "Supply independently pinned official Forge inputs")
        val source = Files.createDirectories(tmp.resolve("src/main/java"))
        val input = Files.writeString(source.resolve("Example.java"), body)
        val marker = Files.writeString(tmp.resolve("profile.marker"),
            (listOf(Forge1165NativeNamespacePass.voxelProfile) + pins).joinToString("\n", postfix = "\n"))
        val pass = requireNotNull(Forge1165NativeNamespacePass.optIn(marker, selectVoxelBoxes = true))
        val result = if (target) pass.apply(tmp) else pass.analyze(tmp)
        return result to Files.readString(input)
    }

    @Test fun qualifiedFiniteOrderedLiteralsKeepTheirExactArguments() {
        val source = """
            import net.minecraft.block.Block;
            import net.minecraft.util.math.shapes.VoxelShape;
            class Example {
                VoxelShape shapes(){ return Block.makeCuboidShape(0, 0.1D, -1.25, 16, 24.0D, 16); }
            }
        """.trimIndent()
        val (result, after) = run(source)
        assertEquals(0, result.errorCount, result.toString())
        assertEquals(1, result.changeCount, result.toString())
        assertTrue("net.minecraft.world.phys.shapes.VoxelShape shapes()" in after, after)
        assertTrue("net.minecraft.world.level.block.Block.box(0, 0.1D, -1.25, 16, 24.0D, 16)" in after, after)
        assertFalse("import net.minecraft." in after, after)
    }

    @Test fun realInvertedLiteralShapesNormalizeAndKeepCommentPositions() {
        val source = """
            import net.minecraft.block.Block;
            import net.minecraft.util.math.shapes.VoxelShape;
            class Example {
                VoxelShape palm(){ return Block.makeCuboidShape(10.0D /* west slot */, 0.0D, 10.0D, /* east slot */ 6.0D, 7.0D, 6.0D); }
                VoxelShape candle(){ return Block.makeCuboidShape(3.2, /* bottom slot */ 3.2, 4.8, 12.8, 0.8 /* top slot */, 16); }
            }
        """.trimIndent()
        val (result, after) = run(source)
        assertEquals(1, result.changeCount, result.toString())
        assertEquals(0, result.errorCount, result.toString())
        assertTrue("Block.box(6.0D /* west slot */, 0.0D, 6.0D, /* east slot */ 10.0D, 7.0D, 10.0D)" in after, after)
        assertTrue("Block.box(3.2, /* bottom slot */ 0.8, 4.8, 12.8, 3.2 /* top slot */, 16)" in after, after)
    }

    @Test fun swappedAnnotatedOrAbstractExpressionsAndSignedZeroStayIntact() {
        val source = """
            class Example {
                Object annotated() { return net.minecraft.block.Block.makeCuboidShape(10, 0, 10, (/* geometric origin */ 6), 7, 6); }
                Object negativeZero() { return net.minecraft.block.Block.makeCuboidShape(0, 0, 0, -0.0, 16, 16); }
                Object dynamic(double x) { return net.minecraft.block.Block.makeCuboidShape(16, 0, 0, --x, 16, 16); }
            }
        """.trimIndent()
        val (result, after) = run(source)
        assertEquals(0, result.changeCount, result.toString())
        assertTrue(result.errors.isEmpty(), result.toString())
        assertEquals(3, result.refusals.size, result.toString())
        assertEquals(source, after)
    }

    @Test fun thinOrDynamicArgumentsRemainExplicitlyRefused() {
        val source = """
            class Example {
                Object thin(){ return net.minecraft.block.Block.makeCuboidShape(0, 0, 0, 1e-7, 1, 1); }
                Object dynamic(double a){ return net.minecraft.block.Block.makeCuboidShape(0, 0, 0, ++a, 1, 1); }
            }
        """.trimIndent()
        val (result, after) = run(source)
        assertEquals(0, result.changeCount, result.toString())
        assertTrue(result.errors.isEmpty(), result.toString())
        assertEquals(2, result.refusals.size, result.toString())
        assertEquals(source, after)
    }

    @Test fun subtleNativeQuantizationDriftIsNotRoundedAway() {
        val source = """
            class Example {
                Object near(){ return net.minecraft.block.Block.makeCuboidShape(1.9999999, 0, 0, 8, 16, 16); }
            }
        """.trimIndent()
        val (result, after) = run(source)
        assertEquals(0, result.changeCount, result.toString())
        assertTrue(result.errors.isEmpty(), result.toString())
        assertEquals(1, result.refusals.size, result.toString())
        assertEquals(source, after)
    }

    @Test fun selectorFromInstanceOrUnverifiedStaticReferenceNeverDropsEvaluation() {
        val source = """
            import net.minecraft.block.Block;
            import net.minecraft.util.math.shapes.VoxelShape;
            class Example {
                interface Maker { VoxelShape make(double a, double b, double c, double d, double e, double f); }
                Block released;
                Block instance(){ return released; }
                VoxelShape unsafe(){ return instance().makeCuboidShape(0, 0, 0, 16, 16, 16); }
                Maker ref(){ return Block::makeCuboidShape; }
            }
        """.trimIndent()
        val (result, after) = run(source)
        assertEquals(0, result.changeCount, result.toString())
        assertTrue(result.errors.isEmpty(), result.toString())
        assertEquals(2, result.refusals.size, result.toString())
        assertEquals(source, after)
    }

    @Test fun unrelatedOwnerIsNotACandidate() {
        val source = """
            class Example {
                static class Block { static Object makeCuboidShape(double a,double b,double c,double d,double e,double f) { return null; } }
                Object safe(){ return Block.makeCuboidShape(0, 0, 0, 16, 16, 16); }
            }
        """.trimIndent()
        val (result, after) = run(source, target = false)
        assertEquals(0, result.changeCount, result.toString())
        assertEquals(0, result.errorCount, result.toString())
        assertTrue(result.refusals.isEmpty(), result.toString())
        assertEquals(source, after)
    }
}
