package com.modporter.rules.forge1182to1192

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class NativeCropDirectCallerTest {
    private val body = """
        package sample;
        import java.util.Random;
        import net.minecraft.core.BlockPos;
        import net.minecraft.server.level.ServerLevel;
        import net.minecraft.world.level.block.CropBlock;
        import net.minecraft.world.level.block.state.BlockBehaviour;
        import net.minecraft.world.level.block.state.BlockState;

        public final class Plant extends CropBlock {
            private int last;
            public Plant(BlockBehaviour.Properties properties) { super(properties); }

            @Override
            public void randomTick(BlockState state, ServerLevel level, BlockPos pos, Random rng) {
                last = rng.nextInt(31);
            }

            public void inspect(BlockState state, ServerLevel level, BlockPos pos) {
                this.randomTick(state, level, pos, new java.util.Random(77L));
            }
        }
    """.trimIndent()

    private fun check(root: Path, src: String, expected: String, held: Boolean, callback: String = "randomTick") {
        val file = root.resolve("src/main/java/sample/Plant.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, src)
        val pass = ForgeNativeCropRandom()
        val preview = pass.analyze(root)
        assertEquals(src, Files.readString(file))
        assertEquals(if (src == expected) 0 else 1, preview.changeCount)
        if (held) {
            assertTrue(preview.skipped.single().contains("this.$callback passes java.util.Random"))
        } else {
            assertTrue(preview.skipped.isEmpty())
        }
        assertEquals(preview, pass.apply(root))
        assertEquals(expected, Files.readString(file))
        assertEquals(0, pass.analyze(root).changeCount)
    }

    @Test fun explicitLegacyConstructorRetainsTheDeclaration(@TempDir root: Path) {
        check(root, body, body, true)
    }

    @Test fun importedLegacyConstructorRetainsTheDeclaration(@TempDir root: Path) {
        val src = body.replace("new java.util.Random(77L)", "new Random()")
        check(root, src, src, true)
    }

    @Test fun worldGetterStillUsesTheNativeCallback(@TempDir root: Path) {
        val src = body.replace("new java.util.Random(77L)", "level.getRandom()")
        check(root, src, src.replace("Random rng", "net.minecraft.util.RandomSource rng"), false)
    }

    @Test fun separateReceiverDoesNotHoldTheLocalCallback(@TempDir root: Path) {
        val src = body.replace("public void inspect", """
            static final class Neighbor {
                void randomTick(BlockState s, ServerLevel l, BlockPos p, Random r) { r.nextInt(7); }
            }
            public void inspect
        """.trimIndent()).replace("inspect(BlockState", "inspect(Neighbor peer, BlockState")
            .replace("this.randomTick", "peer.randomTick")
        check(root, src, src.replace("Random rng", "net.minecraft.util.RandomSource rng"), false)
    }

    @Test fun independentBonemealDecisionIsStillUpdated(@TempDir root: Path) {
        val src = body.replace("public void inspect", """
            @Override
            public boolean isBonemealSuccess(net.minecraft.world.level.Level level, Random roll, BlockPos pos, BlockState state) {
                return true;
            }
            public void inspect
        """.trimIndent())
        check(root, src, src.replace("Random roll", "net.minecraft.util.RandomSource roll"), true)
    }

    private val decision = """
        package sample;
        import java.util.Random;
        import net.minecraft.core.BlockPos;
        import net.minecraft.world.level.Level;
        import net.minecraft.world.level.block.CropBlock;
        import net.minecraft.world.level.block.state.BlockBehaviour;
        import net.minecraft.world.level.block.state.BlockState;

        public final class Plant extends CropBlock {
            public Plant(BlockBehaviour.Properties properties) { super(properties); }

            @Override
            public boolean isBonemealSuccess(Level level, Random roll, BlockPos pos, BlockState state) {
                return true;
            }

            public boolean inspect(Level level, BlockPos pos, BlockState state) {
                return this.isBonemealSuccess(level, new java.util.Random(81L), pos, state);
            }
        }
    """.trimIndent()

    @Test fun returnedDecisionWithExplicitConstructorRetainsTheDeclaration(@TempDir root: Path) {
        check(root, decision, decision, true, "isBonemealSuccess")
    }

    @Test fun returnedDecisionWithImportedConstructorRetainsTheDeclaration(@TempDir root: Path) {
        val src = decision.replace("new java.util.Random(81L)", "new Random()")
        check(root, src, src, true, "isBonemealSuccess")
    }

    @Test fun returnedDecisionWithWorldGetterUsesTheNativeCallback(@TempDir root: Path) {
        val src = decision.replace("new java.util.Random(81L)", "level.getRandom()")
        check(root, src, src.replace("Random roll", "net.minecraft.util.RandomSource roll"), false)
    }

    @Test fun anotherReceiversDecisionDoesNotHoldTheLocalCallback(@TempDir root: Path) {
        val src = decision.replace("public boolean inspect", """
            static final class Neighbor {
                boolean isBonemealSuccess(Level l, Random old, BlockPos p, BlockState s) { return old.nextBoolean(); }
            }
            public boolean inspect
        """.trimIndent()).replace("inspect(Level", "inspect(Neighbor peer, Level")
            .replace("this.isBonemealSuccess", "peer.isBonemealSuccess")
        check(root, src, src.replace("Random roll", "net.minecraft.util.RandomSource roll"), false)
    }

    @Test fun independentBoundedTickIsStillUpdated(@TempDir root: Path) {
        val src = decision.replace("public boolean inspect", """
            @Override
            public void randomTick(BlockState state, net.minecraft.server.level.ServerLevel level, BlockPos pos, Random rng) {
                rng.nextInt(31);
            }
            public boolean inspect
        """.trimIndent())
        check(root, src, src.replace("Random rng", "net.minecraft.util.RandomSource rng"), true, "isBonemealSuccess")
    }
}
