package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission.OWNER_READ
import java.nio.file.attribute.PosixFilePermission.OWNER_WRITE
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class OrdinaryNativeRandomOutputTest {
    private val unit = Path.of("src/main/java/cultivated/FrostSprout.java")
    private val before = """
        package cultivated;
        import java.util.Random;
        import net.minecraft.core.BlockPos;
        import net.minecraft.server.level.ServerLevel;
        import net.minecraft.world.level.Level;
        import net.minecraft.world.level.block.CropBlock;
        import net.minecraft.world.level.block.state.BlockBehaviour;
        import net.minecraft.world.level.block.state.BlockState;

        public final class FrostSprout extends CropBlock {
            private int last;
            public FrostSprout(BlockBehaviour.Properties properties) { super(properties); }

            public static int check(Level level) {
                Random recorded = level.getRandom();
                return recorded.nextInt(23);
            }

            @Override public void randomTick(BlockState state, ServerLevel level, BlockPos point, Random rng) {
                last = rng.nextInt(13);
            }
        }
    """.trimIndent()
    private val afterFirst = before.replace("Random recorded", "net.minecraft.util.RandomSource recorded")
    private val afterBoth = afterFirst.replace("Random rng", "net.minecraft.util.RandomSource rng")

    private fun pair(options: PipelineOptions): Pair<BlockTickRandomSource, ForgeNativeCropRandom> {
        val route = MigrationRoutes.planner.plan(
            PlatformCoordinate.parse("forge@1.18.2"), PlatformCoordinate.parse("forge@1.19.2")
        )
        val passes = Forge1182ToForge1192RulePackProvider().create(
            MigrationEngine.context(route, allowExperimental = true), options
        )
        val first = passes.filterIsInstance<BlockTickRandomSource>().single()
        val second = passes.filterIsInstance<ForgeNativeCropRandom>().single()
        assertEquals(first.order, second.order)
        assertTrue(passes.indexOf(first) < passes.indexOf(second))
        return first to second
    }

    private fun source(root: Path, text: String, locked: Boolean): Path {
        assumeTrue(Files.getFileStore(root).supportsFileAttributeView("posix"))
        val dir = Files.createDirectory(root.resolve("input"))
        val file = dir.resolve(unit)
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
        Files.setPosixFilePermissions(file, if (locked) setOf(OWNER_READ) else setOf(OWNER_READ, OWNER_WRITE))
        if (locked) assumeFalse(Files.isWritable(file))
        return dir
    }

    private fun sequential(root: Path, locked: Boolean) {
        val src = source(root, before, locked)
        val out = root.resolve("output")
        val permissions = Files.getPosixFilePermissions(src.resolve(unit))
        val options = PipelineOptions()
        val (first, second) = pair(options)
        fun key() = checkNotNull(Files.readAttributes(out.resolve(unit), BasicFileAttributes::class.java).fileKey())
        fun checkText(expected: String) {
            assertEquals(before, Files.readString(src.resolve(unit)))
            assertEquals(expected, Files.readString(out.resolve(unit)))
            assertFalse(Files.isSameFile(src.resolve(unit), out.resolve(unit)))
            for (dir in listOf(src, out)) assertEquals(permissions, Files.getPosixFilePermissions(dir.resolve(unit)))
        }
        options.portOutput.copyForPort(src, out).use {
            val originalKey = key()
            val preview = first.analyze(out)
            assertEquals(1, preview.changeCount)
            checkText(before)
            assertEquals(preview, first.apply(out))
            checkText(afterFirst)
            assertEquals(originalKey, key())
            val next = second.analyze(out)
            assertEquals(1, next.changeCount)
            checkText(afterFirst)
            assertEquals(next, second.apply(out))
            checkText(afterBoth)
            assertEquals(originalKey, key())
            assertEquals(0, first.analyze(out).changeCount)
            assertEquals(0, second.analyze(out).changeCount)
        }
        checkText(afterBoth)
    }

    @Test fun eachWriteReleasesTheReadOnlyCopy(@TempDir root: Path) = sequential(root, true)

    @Test fun normalWritableCopyStillUpdatesInPlace(@TempDir root: Path) = sequential(root, false)

    @Test fun neitherPassCanBorrowOnTheOriginal(@TempDir root: Path) {
        val src = source(root, before, true)
        val options = PipelineOptions()
        val (first, second) = pair(options)
        options.portOutput.copyForPort(src, root.resolve("output")).use {
            for (pass in listOf(first, second)) {
                assertEquals(1, pass.analyze(src).changeCount)
                assertThrows(AccessDeniedException::class.java) { pass.apply(src) }
                assertEquals(before, Files.readString(src.resolve(unit)))
                assertEquals(setOf(OWNER_READ), Files.getPosixFilePermissions(src.resolve(unit)))
            }
        }
    }

    @Test fun unprovedBoundsStayUntouched(@TempDir root: Path) {
        val bad = before.replace("nextInt(23)", "nextInt(0)").replace("nextInt(13)", "nextInt(last)")
        val src = source(root, bad, true)
        val out = root.resolve("output")
        val options = PipelineOptions()
        val (first, second) = pair(options)
        options.portOutput.copyForPort(src, out).use {
            assertTrue(first.analyze(out).skipped.single().contains("bound not proved positive"))
            for (pass in listOf(first, second)) {
                assertEquals(0, pass.apply(out).changeCount)
                assertEquals(bad, Files.readString(out.resolve(unit)))
                assertEquals(setOf(OWNER_READ), Files.getPosixFilePermissions(out.resolve(unit)))
            }
        }
        assertEquals(bad, Files.readString(src.resolve(unit)))
    }
}
