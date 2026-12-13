package com.modporter.rules.forge1182to1192

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeNativeCropBoundTest {
    @TempDir lateinit var project: Path

    @Test fun sameJavaIntKeepsTheExactDrawAndComments() {
        for (bound in listOf("127", "((0x7f))", "(/* old bound */ 0x7F)", "0177", "0b111_1111", "1_27")) {
            verify("rng.nextInt($bound)", 1)
        }
    }

    @Test fun zeroSignedHexAndExpressionsAreNotProvenPositiveLiterals() {
        for (bound in listOf("0", "((0))", "-7", "0xffffffff", "(0x80000000)", "last", "1 + 1", "+127")) {
            verify("rng.nextInt($bound)", 0)
        }
    }

    @Test fun onlyTheExistingSingleBoundedCallbackMayChange() {
        verify("rng.nextInt()", 0)
        verify("rng.nextInt((0x7f)) + rng.nextInt(1)", 0)
        verify("rng.nextInt((0x7f))", 0, "local.CropBlock")
    }

    private fun verify(draw: String, expected: Int, parent: String = "net.minecraft.world.level.block.CropBlock") {
        val file = project.resolve("src/main/java/field/Seedling.java")
        Files.createDirectories(file.parent)
        val original = """
            package field;

            import java.util.Random;
            import net.minecraft.core.BlockPos;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            import net.minecraft.world.level.block.state.BlockState;
            import $parent;

            public final class Seedling extends CropBlock {
                private int last;
                public Seedling(BlockBehaviour.Properties properties) { super(properties); }

                @Override
                public void randomTick(BlockState state, ServerLevel level, BlockPos point, Random rng) {
                    last = $draw;
                }
            }
        """.trimIndent()
        Files.writeString(file, original)
        val pass = ForgeNativeCropRandom()
        val preview = pass.analyze(project)
        assertEquals(expected, preview.changeCount, draw)
        assertEquals(original, Files.readString(file))
        assertEquals(preview, pass.apply(project))
        val after = if (expected == 0) original else original.replace("Random rng", "net.minecraft.util.RandomSource rng")
        assertEquals(after, Files.readString(file))
        assertEquals(0, pass.analyze(project).changeCount)
    }
}
