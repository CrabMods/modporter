package com.modporter.rules.forge1165to1182

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1165StockFacingWaterloggedTest {
    @TempDir lateinit var root: Path

    private fun pass(inverse: Boolean = false): Forge1165StockBlockStatePass {
        val source = System.getProperty("modporter.stockFacingWaterlogged.source")
        val target = System.getProperty("modporter.stockFacingWaterlogged.target")
        assumeTrue(source != null && target != null, "Requires pinned Forge inputs")
        val marker = root.resolve("inputs")
        val roles = if (inverse) "$target\n$source" else "$source\n$target"
        Files.writeString(marker, "${Forge1165StockBlockStatePass.facingWaterloggedProfile}\n$roles\n")
        return Forge1165StockBlockStatePass(marker, exactFacingWaterlogged = true)
    }

    private val facing = """
        String a(){return Blocks.END_ROD.defaultBlockState()
            .setValue(BlockStateProperties.FACING,Direction.UP)
            .getValue(BlockStateProperties.FACING).name();}
    """.trimIndent()
    private val wet = """
        boolean b(boolean wet){return Blocks.OAK_STAIRS.defaultBlockState()
            .setValue(BlockStateProperties.WATERLOGGED,wet)
            .getValue(BlockStateProperties.WATERLOGGED);}
    """.trimIndent()

    private fun source(body: String): Path {
        val path = root.resolve("src/main/java/Trial.java")
        Files.createDirectories(path.parent)
        Files.writeString(path, """
            import net.minecraft.block.Blocks;
            import net.minecraft.state.properties.BlockStateProperties;
            import net.minecraft.util.Direction;
            class Trial { $body }
        """.trimIndent())
        return path
    }

    @Test fun exactTwoPropertiesAreMovedWithoutChangingOperands() {
        val file = source(facing + wet)
        val before = Files.readString(file)
        val p = pass()
        assertEquals(1, p.analyze(root).changes.size)
        assertEquals(before, Files.readString(file))
        assertEquals(1, p.apply(root).changes.size)
        val after = Files.readString(file)
        assertTrue("net.minecraft.core.Direction.UP" in after)
        assertTrue("BlockStateProperties.WATERLOGGED,wet" in after)
    }

    @Test fun sameSerializedNameDoesNotAuthorizeAnotherProperty() {
        val file = source(facing.replace("FACING", "HORIZONTAL_FACING") + wet)
        val before = Files.readString(file)
        val result = pass().apply(root)
        assertTrue(result.changes.isEmpty() && result.skipped.isNotEmpty())
        assertEquals(before, Files.readString(file))
    }

    @Test fun directionCannotEscapeThroughAnOpenReturnType() {
        val file = source(facing.replace("String a()", "Direction a()").replace(".name()", ""))
        val before = Files.readString(file)
        val result = pass().apply(root)
        assertTrue(result.changes.isEmpty() && result.skipped.isNotEmpty())
        assertEquals(before, Files.readString(file))
    }

    @Test fun inverseRolesWriteNothing() {
        val file = source(wet)
        val before = Files.readString(file)
        val result = pass(inverse = true).apply(root)
        assertTrue(result.changes.isEmpty() && result.errors.isNotEmpty())
        assertEquals(before, Files.readString(file))
    }
}
