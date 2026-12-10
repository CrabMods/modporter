package com.modporter.routes

import com.modporter.rules.legacy.Forge1710To189WorldPositions
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1710To189WorldPositionsTest {
    @Test fun convertsActualOwnersAndPreservesOneEvaluationOfEachCoordinate() {
        val old = """
            import net.minecraft.world.World;
            import net.minecraft.tileentity.TileEntity;
            class Demo extends TileEntity {
                void port(World world, Fake other) {
                    world.getBlock(x(), y(), z());
                    world.isAirBlock(x(), y(), z());
                    worldObj.markBlockForUpdate(x(), y(), z());
                    getWorldObj().getTileEntity(x(), y(), z());
                    other.getBlock(x(), y(), z());
                    world.getBlock(knownPos);
                }
            }
        """.trimIndent()
        val changed = Forge1710To189WorldPositions.rewrite(old)
        assertEquals(4, changed.edits.size)
        val read = "new net.minecraft.util.BlockPos(x(), y(), z())"
        assertTrue("world.getBlockState($read).getBlock()" in changed.source)
        assertTrue("world.isAirBlock($read)" in changed.source)
        assertTrue("worldObj.markBlockForUpdate($read)" in changed.source)
        assertTrue("getWorld().getTileEntity($read)" in changed.source)
        assertTrue("other.getBlock(x(), y(), z())" in changed.source)
        assertTrue("world.getBlock(knownPos)" in changed.source)
        val repeat = Forge1710To189WorldPositions.rewrite(changed.source)
        assertEquals(changed.source, repeat.source)
        assertTrue(repeat.edits.isEmpty())
    }

    @Test fun readsTargetMetadataWithOneStateLookupAndEachCoordinateOnce() {
        val old = """
            import net.minecraft.world.World;
            class Example {
                int read(World world) {
                    return world.getBlockMetadata(x(), y(), z()) + world.getBlockMetadata(1, 2, 3);
                }
            }
        """.trimIndent()
        val result = Forge1710To189WorldPositions.rewrite(old)
        assertEquals(2, result.edits.size)
        assertTrue("modporterBlockMetadata(world, new net.minecraft.util.BlockPos(x(), y(), z()))" in result.source)
        assertEquals(1, Regex("getBlockState").findAll(result.source).count())
        assertTrue("getMetaFromState(state)" in result.source)
        assertTrue(Forge1710To189WorldPositions.rewrite(result.source).edits.isEmpty())
    }

    @Test fun neverGuessesAgainstShadowAndUnsupportedScopes() {
        val old = """
            import net.minecraft.world.World;
            import net.minecraft.tileentity.TileEntity;
            class Demo extends TileEntity {
                private Fake worldObj;
                Fake getWorldObj() { return worldObj; }
                void port(World world) {
                    worldObj.markBlockForUpdate(1, 2, 3);
                    getWorldObj().markBlockForUpdate(1, 2, 3);
                    world.getTileEntity(1, world.getBlock(1, 2, 3), 3);
                    world.setBlockMetadataWithNotify(1, 2, 3, 4, 5);
                }
            }
        """.trimIndent()
        val unchanged = Forge1710To189WorldPositions.rewrite(old)
        assertEquals(old, unchanged.source)
        assertTrue(unchanged.edits.isEmpty())
    }
}
