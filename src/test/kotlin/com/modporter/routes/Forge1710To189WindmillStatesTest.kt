package com.modporter.routes

import com.modporter.rules.legacy.Forge1710To189WindmillStates
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class Forge1710To189WindmillStatesTest {
    private val rotor = """
        package com.piepenguin.rfwindmill.blocks;
        class RotorBlock {
            RotorBlock() { GameRegistry.registerBlock(this, ItemBlockRotorBlock.class, "rotor"); }
            @Override public int damageDropped(int pMeta) { return pMeta; }
            @Override public boolean renderAsNormalBlock() { return false; }
            @Override public int getRenderType() { return -1; }
        }
    """.trimIndent()

    @Test fun legacyNibbleAndOriginalInvisibleTesrRouteArePreserved() {
        val modern = Forge1710To189WindmillStates.rewrite(rotor, "RotorBlock")
        assertTrue("PropertyInteger.create(\"packed\", 0, 15)" in modern.source)
        assertTrue("RF_METADATA, meta & 15" in modern.source)
        assertTrue("return state.getValue(RF_METADATA);" in modern.source)
        assertTrue(modern.source.indexOf("setDefaultState") < modern.source.indexOf("registerBlock"))
        assertTrue("isFullCube()" in modern.source)
        assertTrue("getRenderType() { return -1; }" in modern.source)
        assertEquals(emptyList(), Forge1710To189WindmillStates.rewrite(modern.source, "RotorBlock").edits)
    }

    @Test fun refusesUnexpectedOriginalShapeInsteadOfGuessing() {
        for (input in listOf(rotor.replace("return pMeta;", "return 0;"), rotor.replace("rfwindmill", "other"))) {
            assertFailsWith<IllegalArgumentException> {
                Forge1710To189WindmillStates.rewrite(input, "RotorBlock")
            }
        }
    }

    @Test fun tierUpdatePreservesDirectionAndNotificationFlag() {
        val old = """
            package com.piepenguin.rfwindmill.tileentities;
            class TileEntityRotorBlock {
                void setType(int type) {
                    worldObj.setBlockMetadataWithNotify(getPos().getX(), getPos().getY(), getPos().getZ(),
                        (type << 2) + (getBlockMetadata() & 3), 2);
                }
            }
        """.trimIndent()
        val modern = Forge1710To189WindmillStates.rewrite(old, "TileEntityRotorBlock")
        assertEquals(1, modern.edits.size)
        assertTrue("worldObj.setBlockState(getPos()" in modern.source)
        assertTrue("getStateFromMeta((type << 2) + (getBlockMetadata() & 3)), 2)" in modern.source)
        assertEquals(emptyList(), Forge1710To189WindmillStates.rewrite(modern.source, "TileEntityRotorBlock").edits)
    }
}
