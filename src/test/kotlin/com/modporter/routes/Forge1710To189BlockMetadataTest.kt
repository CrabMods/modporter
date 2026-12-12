package com.modporter.routes

import com.modporter.rules.legacy.Forge1710To189BlockMetadata
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1710To189BlockMetadataTest {
    @Test fun carriesTheLegacyNibbleAndDelegatesToTheOriginalDropDecision() {
        val legacy = """
            import net.minecraft.block.Block;
            import net.minecraft.block.material.Material;
            class Example extends Block {
                static final Example INSTANCE = new Example();
                Example() { super(Material.rock); }
                @Override public int damageDropped(int meta) { return meta & 7; }
            }
        """.trimIndent()
        val changed = Forge1710To189BlockMetadata.rewrite(legacy)
        assertEquals(1, changed.edits.size)
        assertTrue("PropertyInteger.create(\"legacy_metadata\", 0, 15)" in changed.source)
        assertTrue(changed.source.indexOf("PropertyInteger.create(") < changed.source.indexOf("INSTANCE ="))
        assertTrue("withProperty(MODPORTER_LEGACY_METADATA, metadata & 15)" in changed.source)
        assertTrue("return state.getValue(MODPORTER_LEGACY_METADATA);" in changed.source)
        assertTrue("damageDropped(int meta) { return meta & 7; }" in changed.source)
        assertTrue("return damageDropped(getMetaFromState(state));" in changed.source)
        assertTrue(Forge1710To189BlockMetadata.rewrite(changed.source).edits.isEmpty())
    }

    @Test fun onlyInfersStateWhenTheFrameworkOwnerAndOldCallbackAreKnown() {
        val legacy = """
            import net.minecraft.block.BlockContainer;
            import net.minecraft.util.IIcon;
            class Device extends BlockContainer {
                @Override public IIcon getIcon(int face, int variant) { return colors[variant]; }
            }
            class Owned extends BlockContainer {
                @Override public IIcon getIcon(int face, int variant) { return colors[variant]; }
                public IBlockState getStateFromMeta(int variant) { return storage[variant]; }
            }
            class Foreign {
                @Override public IIcon getIcon(int face, int variant) { return other[variant]; }
            }
        """.trimIndent()
        val changed = Forge1710To189BlockMetadata.rewrite(legacy)
        assertEquals(listOf("Device"), changed.edits.map { it.owner })
        assertTrue("return storage[variant];" in changed.source)
        assertTrue("return other[variant];" in changed.source)
        assertTrue("return colors[variant];" in changed.source)
    }
}
