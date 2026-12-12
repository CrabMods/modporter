package com.modporter.routes

import com.modporter.rules.legacy.Forge1710To189TileEntities
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1710To189TileEntitiesTest {
    @Test fun migratesActualTileCallbackAndSinglePacketPosition() {
        val legacy = """
            import net.minecraft.tileentity.TileEntity;
            import net.minecraft.network.play.server.S35PacketUpdateTileEntity;
            class Engine extends TileEntity implements EngineData {
                @Override public void updateEntity() {
                    super.updateEntity();
                    sample(this.xCoord + yCoord + zCoord);
                }
                Object packet() { return new S35PacketUpdateTileEntity(xCoord, yCoord, zCoord, 7, payload()); }
            }
        """.trimIndent()
        val changed = Forge1710To189TileEntities.rewrite(legacy)
        assertTrue("EngineData, net.minecraft.util.ITickable" in changed.source)
        assertTrue("public void update()" in changed.source)
        assertTrue("super.updateEntity" !in changed.source)
        assertTrue("sample(getPos().getX() + getPos().getY() + getPos().getZ())" in changed.source)
        assertTrue("new S35PacketUpdateTileEntity(getPos(), 7, payload())" in changed.source)
        assertEquals(7, changed.edits.size)
        val rerun = Forge1710To189TileEntities.rewrite(changed.source)
        assertEquals(changed.source, rerun.source)
        assertTrue(rerun.edits.isEmpty())
    }

    @Test fun avoidsDerivedOverridesCustomCanUpdateAndShadowedFields() {
        val legacy = """
            import net.minecraft.tileentity.TileEntity;
            class Engine extends OtherEngine {
                @Override public void updateEntity() { super.updateEntity(); }
            }
            class Limited extends TileEntity {
                int yCoord;
                @Override public boolean canUpdate() { return false; }
                @Override public void updateEntity() { sample(yCoord); }
            }
        """.trimIndent()
        val unchanged = Forge1710To189TileEntities.rewrite(legacy)
        assertEquals(legacy, unchanged.source)
        assertTrue(unchanged.edits.isEmpty())
    }
}
