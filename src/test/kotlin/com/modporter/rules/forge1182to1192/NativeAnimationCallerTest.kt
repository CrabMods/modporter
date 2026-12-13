package com.modporter.rules.forge1182to1192

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class NativeAnimationCallerTest {
    private fun verify(root: Path, statement: String, held: Boolean) {
        val source = """
            package sample;

            import java.util.Random;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockState;
            import net.minecraft.world.level.block.state.BlockBehaviour;

            public abstract class Lamp extends Block {
                protected Lamp(BlockBehaviour.Properties settings) { super(settings); }

                @Override
                public void animateTick(BlockState state, Level world, BlockPos pos, Random rng) {
                    rng.nextInt(13);
                }

                public void draw(BlockState at, Level level, BlockPos spot, Preview other) {
                    $statement
                }

                public interface Preview {
                    void animateTick(BlockState state, Level world, BlockPos pos, Random supplied);
                }
            }
        """.trimIndent()
        val file = root.resolve("src/main/java/sample/Lamp.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, source)
        val pass = BlockTickRandomSource()
        val preview = pass.analyze(root)
        assertEquals(source, Files.readString(file))
        assertEquals(if (held) 0 else 1, preview.changeCount)
        if (held) assertTrue(preview.skipped.single().contains("explicit this.animateTick passes java.util.Random"))
        else assertTrue(preview.skipped.isEmpty())
        assertEquals(preview, pass.apply(root))
        val expected = if (held) source else source.replace("Random rng", "net.minecraft.util.RandomSource rng")
        assertEquals(expected, Files.readString(file))
        assertEquals(0, pass.analyze(root).changeCount)
    }

    @Test fun directSeededCallKeepsTheDeclaration(@TempDir root: Path) {
        verify(root, "this.animateTick(at, level, spot, new Random(83L));", true)
    }

    @Test fun directUnseededCallKeepsTheDeclaration(@TempDir root: Path) {
        verify(root, "this.animateTick(at, level, spot, new Random());", true)
    }

    @Test fun unrelatedReceiverDoesNotHoldTheOverride(@TempDir root: Path) {
        verify(root, "other.animateTick(at, level, spot, new Random(83L));", false)
    }

    @Test fun nativeLevelGeneratorStillAllowsTheOverride(@TempDir root: Path) {
        verify(root, "this.animateTick(at, level, spot, level.getRandom());", false)
    }

    @Test fun noCallerStillAllowsTheOverride(@TempDir root: Path) {
        verify(root, "", false)
    }
}
