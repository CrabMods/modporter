package com.modporter.rules.forge1182to1192

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ReturnedNativeRandomCallerTest {
    private fun placement(call: String) = """
        package sample;

        import java.util.Random;
        import net.minecraft.core.BlockPos;
        import net.minecraft.world.level.levelgen.placement.PlacementContext;
        import net.minecraft.world.level.levelgen.placement.PlacementFilter;

        public abstract class Hillside extends PlacementFilter {
            @Override
            protected boolean shouldPlace(PlacementContext context, Random rng, BlockPos here) {
                return rng.nextInt(17) == 0;
            }

            public boolean preview(PlacementContext ctx, BlockPos pos, Preview other) {
                return $call;
            }

            public interface Preview {
                boolean shouldPlace(PlacementContext context, Random supplied, BlockPos here);
            }
        }
    """.trimIndent()

    private fun blockType(parent: String): String = when (parent) {
        "BlockMatchTest" -> "Block"
        "TagMatchTest" -> "net.minecraft.tags.TagKey<Block>"
        "BlockStateMatchTest" -> "BlockState"
        else -> error("Unexpected test parent: $parent")
    }

    private fun blockMatch(call: String, parent: String = "BlockMatchTest") = """
        package sample;

        import java.util.Random;
        import net.minecraft.world.level.block.Block;
        import net.minecraft.world.level.block.state.BlockState;
        import net.minecraft.world.level.levelgen.structure.templatesystem.$parent;

        public abstract class Masonry extends $parent {
            protected Masonry(${blockType(parent)} block) { super(block); }

            @Override
            public boolean test(BlockState state, Random rng) {
                return super.test(state, rng);
            }

            public boolean preview(BlockState candidate, Preview other) {
                return $call;
            }

            public interface Preview {
                boolean test(BlockState block, Random supplied);
            }
        }
    """.trimIndent()

    private fun verify(root: Path, source: String, type: String, callback: String, held: Boolean) {
        val file = root.resolve("src/main/java/sample/$type.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, source)
        val pass = BlockTickRandomSource()
        val preview = pass.analyze(root)
        assertEquals(source, Files.readString(file))
        assertEquals(if (held) 0 else 1, preview.changeCount)
        if (held) assertTrue(preview.skipped.single().contains("explicit this.$callback passes java.util.Random"))
        else assertTrue(preview.skipped.isEmpty())
        assertEquals(preview, pass.apply(root))
        val expected = if (held) source else source.replace("Random rng", "net.minecraft.util.RandomSource rng")
        assertEquals(expected, Files.readString(file))
        assertEquals(0, pass.analyze(root).changeCount)
    }

    @Test fun placementKeepsDirectSeededCall(@TempDir root: Path) {
        verify(root, placement("this.shouldPlace(ctx, new Random(83L), pos)"), "Hillside", "shouldPlace", true)
    }

    @Test fun placementKeepsDirectUnseededCall(@TempDir root: Path) {
        verify(root, placement("this.shouldPlace(ctx, new Random(), pos)"), "Hillside", "shouldPlace", true)
    }

    @Test fun placementAllowsUnrelatedReceiver(@TempDir root: Path) {
        verify(root, placement("other.shouldPlace(ctx, new Random(83L), pos)"), "Hillside", "shouldPlace", false)
    }

    @Test fun placementAllowsNoCaller(@TempDir root: Path) {
        verify(root, placement("false"), "Hillside", "shouldPlace", false)
    }

    @Test fun blockMatchKeepsDirectSeededCall(@TempDir root: Path) {
        verify(root, blockMatch("this.test(candidate, new Random(83L))"), "Masonry", "test", true)
    }

    @Test fun blockMatchKeepsDirectUnseededCall(@TempDir root: Path) {
        verify(root, blockMatch("this.test(candidate, new Random())"), "Masonry", "test", true)
    }

    @Test fun blockMatchAllowsUnrelatedReceiver(@TempDir root: Path) {
        verify(root, blockMatch("other.test(candidate, new Random(83L))"), "Masonry", "test", false)
    }

    @Test fun blockMatchAllowsNoCaller(@TempDir root: Path) {
        verify(root, blockMatch("false"), "Masonry", "test", false)
    }

    @Test fun tagMatchKeepsDirectSeededCall(@TempDir root: Path) {
        verify(root, blockMatch("this.test(candidate, new Random(83L))", "TagMatchTest"), "Masonry", "test", true)
    }

    @Test fun tagMatchKeepsDirectUnseededCall(@TempDir root: Path) {
        verify(root, blockMatch("this.test(candidate, new Random())", "TagMatchTest"), "Masonry", "test", true)
    }

    @Test fun tagMatchAllowsUnrelatedReceiver(@TempDir root: Path) {
        verify(root, blockMatch("other.test(candidate, new Random(83L))", "TagMatchTest"), "Masonry", "test", false)
    }

    @Test fun tagMatchAllowsNoCaller(@TempDir root: Path) {
        verify(root, blockMatch("false", "TagMatchTest"), "Masonry", "test", false)
    }

    @Test fun stateMatchKeepsDirectSeededCall(@TempDir root: Path) {
        verify(root, blockMatch("this.test(candidate, new Random(83L))", "BlockStateMatchTest"), "Masonry", "test", true)
    }

    @Test fun stateMatchKeepsDirectUnseededCall(@TempDir root: Path) {
        verify(root, blockMatch("this.test(candidate, new Random())", "BlockStateMatchTest"), "Masonry", "test", true)
    }

    @Test fun stateMatchAllowsUnrelatedReceiver(@TempDir root: Path) {
        verify(root, blockMatch("other.test(candidate, new Random(83L))", "BlockStateMatchTest"), "Masonry", "test", false)
    }

    @Test fun stateMatchAllowsNoCaller(@TempDir root: Path) {
        verify(root, blockMatch("false", "BlockStateMatchTest"), "Masonry", "test", false)
    }
}
