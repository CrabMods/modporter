package com.modporter.routes

import com.modporter.rules.legacy.Forge1710To189VanillaMembers
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1710To189VanillaMembersTest {
    @Test fun rewritesBoundStackReadsAndStatementWritesButLeavesUnrelatedMembers() {
        val input = """
            import net.minecraft.item.ItemStack;
            import net.minecraft.nbt.NBTTagCompound;
            class Inventory {
                Object get(ItemStack value, Other foreign) {
                    value.stackTagCompound = new NBTTagCompound();
                    foreign.stackTagCompound = null;
                    return value.stackTagCompound;
                }
            }
        """.trimIndent()
        val result = Forge1710To189VanillaMembers.rewrite(input)
        assertTrue(result.refused.isEmpty())
        assertEquals(2, result.edits.size)
        assertTrue("value.setTagCompound(new NBTTagCompound());" in result.source)
        assertTrue("foreign.stackTagCompound = null;" in result.source)
        assertTrue("return value.getTagCompound();" in result.source)
        assertTrue(Forge1710To189VanillaMembers.rewrite(result.source).edits.isEmpty())
    }

    @Test fun rejectsAnAssignmentWhoseResultIsUsed() {
        val input = "import net.minecraft.item.ItemStack; class Demo { " +
            "Object keep(ItemStack i) { return i.stackTagCompound = null; } }"
        val result = Forge1710To189VanillaMembers.rewrite(input)
        assertTrue(result.refused.isNotEmpty())
        assertEquals(input, result.source)
    }

    @Test fun usesTheStableMcpNameForTheTilePacketNbtGetter() {
        val input = """
            import net.minecraft.network.play.server.S35PacketUpdateTileEntity;
            class Handler {
                void read(S35PacketUpdateTileEntity inbound, OtherPacket unrelated) {
                    consume(inbound.func_148857_g());
                    consume(unrelated.func_148857_g());
                }
            }
        """.trimIndent()
        val result = Forge1710To189VanillaMembers.rewrite(input)
        assertTrue(result.refused.isEmpty())
        assertEquals(1, result.edits.size)
        assertTrue("consume(inbound.getNbtCompound());" in result.source)
        assertTrue("consume(unrelated.func_148857_g());" in result.source)
    }

    @Test fun renamesOnlyTheVanillaBlockSetter() {
        val input = """
            import net.minecraft.block.Block;
            class Device extends Block {
                Device() { this.setBlockName("value"); }
            }
            class Local {
                void configure() { setBlockName("value"); }
                void setBlockName(String ignored) {}
            }
        """.trimIndent()
        val result = Forge1710To189VanillaMembers.rewrite(input)
        assertTrue(result.refused.isEmpty())
        assertEquals(1, result.edits.size)
        assertTrue("this.setUnlocalizedName(\"value\");" in result.source)
        assertTrue("void configure() { setBlockName(\"value\"); }" in result.source)
    }
}
