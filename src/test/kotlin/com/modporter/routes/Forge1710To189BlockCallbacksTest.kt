package com.modporter.routes

import com.modporter.rules.legacy.Forge1710To189BlockCallbacks
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1710To189BlockCallbacksTest {
    private val imports = """
        import net.minecraft.block.Block;
        import net.minecraft.world.World;
        import net.minecraft.entity.player.EntityPlayer;
        import net.minecraft.entity.EntityLivingBase;
        import net.minecraft.item.ItemStack;
    """.trimIndent()

    @Test fun usesLiveTargetInputsAndConvertsDirectSuperDelegation() {
        val old = imports + """
            class Example extends Block {
                @Override public void onBlockPlacedBy(World w, int x, int y, int z, EntityLivingBase e, ItemStack s) {
                    observe(x + y + z);
                    super.onBlockPlacedBy(w, x, y, z, e, s);
                }
                @Override public boolean onBlockActivated(World w, int x, int y, int z, EntityPlayer p, int side, float a, float b, float c) {
                    observe(side);
                    return true;
                }
                @Override public void onBlockHarvested(World w, int x, int y, int z, int metadata, EntityPlayer p) {
                    observe(metadata);
                }
            }
        """
        val r = Forge1710To189BlockCallbacks.rewrite(old)
        assertEquals(3, r.edits.size)
        assertTrue("int x = modporterPos.getX();" in r.source)
        assertTrue("super.onBlockPlacedBy(w, modporterPos, modporterState, e, s);" in r.source)
        assertTrue("int side = modporterFacing.getIndex();" in r.source)
        assertTrue("int metadata = getMetaFromState(modporterState2);" in r.source)
        assertTrue(Forge1710To189BlockCallbacks.rewrite(r.source).edits.isEmpty())
    }

    @Test fun refusesNonForwardingLegacySuperAndForeignOverride() {
        val old = imports + """
            class Example extends Block {
                @Override public void onBlockPlacedBy(World w, int x, int y, int z, EntityLivingBase e, ItemStack s) {
                    super.onBlockPlacedBy(w, x + 1, y, z, e, s);
                }
            }
            class Foreign extends Unrelated {
                @Override public void onBlockHarvested(World w, int x, int y, int z, int metadata, EntityPlayer p) {}
            }
        """
        assertTrue(Forge1710To189BlockCallbacks.rewrite(old).edits.isEmpty())
    }
}
