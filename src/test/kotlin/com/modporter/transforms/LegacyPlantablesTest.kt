package com.modporter.transforms

import com.modporter.core.transforms.structural.LegacySourceContractsPass
import com.modporter.core.transforms.structural.StructuralRefactorPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LegacyPlantablesTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `plain plants and native bush subclasses retain their soil fallback`() {
        val root = directory.resolve("src/main/java/example").createDirectories()
        val plain = root.resolve("PlainPlant.java")
        val bush = root.resolve("Bush.java")
        val imports = """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Direction;
            import net.minecraft.world.level.BlockGetter;
            import net.minecraft.world.level.LevelReader;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.BushBlock;
            import net.minecraft.world.level.block.state.BlockState;
        """.trimIndent()
        val plainSource = """
            $imports
            import net.minecraftforge.common.IPlantable;
            import net.minecraftforge.common.PlantType;
            class PlainPlant extends Block implements net.minecraftforge.common.IPlantable {
                @Override public BlockState getPlant(BlockGetter level, BlockPos pos) { return defaultBlockState(); }
                @Override public PlantType getPlantType(BlockGetter level, BlockPos pos) { return PlantType.PLAINS; }
                @Override public boolean canSurvive(BlockState state, LevelReader level, BlockPos pos) {
                    BlockState soil = level.getBlockState(pos.below());
                    return soil.canSustainPlant(level, pos.below(), Direction.UP, this);
                }
            }
        """.trimIndent()
        plain.writeText(plainSource)
        bush.writeText("""
            $imports
            class Bush extends BushBlock {
                @Override public boolean canSurvive(BlockState state, LevelReader level, BlockPos pos) {
                    return level.getBlockState(pos.below()).canSustainPlant(level, pos.below(), Direction.UP, this);
                }
            }
        """.trimIndent())

        val pass = LegacySourceContractsPass()
        val analysis = pass.analyze(directory)
        assertTrue(analysis.errors.isEmpty(), analysis.errors.joinToString("\n"))
        assertEquals(2, analysis.changes.size)
        assertEquals(plainSource, plain.readText())

        val result = pass.apply(directory)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        assertEquals(analysis.changes, result.changes)
        assertTrue(plain.readText().contains("soil.canSustainPlant(level, pos, facing, getPlant(level, pos.relative(facing)))"))
        assertTrue(!plain.readText().contains("IPlantable"))
        assertTrue(!plain.readText().contains("getPlantType"))
        assertTrue(bush.readText().contains("return mayPlaceOn(soil, level, pos) ||"))
        assertTrue(pass.apply(directory).changes.isEmpty())
    }

    @Test
    fun `arbitrary legacy plant behavior is reported and left byte-for-byte unchanged`() {
        val file = directory.resolve("src/main/java/example/Plants.java")
        file.parent.createDirectories()
        val original = """
            package example;
            import net.minecraftforge.common.IPlantable;
            class Plants {
                Object state(Object block, Object level, Object pos) {
                    if (block instanceof IPlantable)
                        return ((IPlantable) block).getPlant(level, pos);
                    return block;
                }
            }
        """.trimIndent()
        file.writeText(original)

        val receipt = StructuralRefactorPass().apply(directory)

        assertTrue(
            receipt.errors.any {
                it.contains("Lossless IPlantable migration is unavailable") &&
                    it.contains("source left unchanged")
            },
            receipt.errors.joinToString("\n")
        )
        assertEquals(original, file.readText())
    }

    @Test
    fun `a project-owned same-name interface is not treated as Forge IPlantable`() {
        val root = directory.resolve("src/main/java/example").createDirectories()
        root.resolve("IPlantable.java").writeText("""
            package example;
            interface IPlantable {
                Object plant();
            }
        """.trimIndent())
        val use = root.resolve("Use.java")
        val original = """
            package example;
            class Use {
                Object plant(IPlantable value) {
                    return value.plant();
                }
            }
        """.trimIndent()
        use.writeText(original)

        val receipt = StructuralRefactorPass().apply(directory)

        assertTrue(
            receipt.errors.none { it.contains("Lossless IPlantable migration is unavailable") },
            receipt.errors.joinToString("\n")
        )
        assertEquals(original, use.readText())
    }
}
