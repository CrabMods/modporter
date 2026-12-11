package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeInventoryNullSlotBoundaryPassTest {
    @TempDir lateinit var root: Path

    private fun checkSource(source: String, refused: Boolean) {
        val file = root.resolve("Fixture.java")
        Files.writeString(file, source)
        val pass = ForgeInventoryNullSlotBoundaryPass()
        for (result in listOf(pass.analyze(root), pass.apply(root))) {
            assertTrue(result.changes.isEmpty())
            assertEquals(refused, result.refusals.isNotEmpty())
            assertEquals(source, Files.readString(file))
        }
    }

    @Test fun nativeCraftingAndPlayerCuesHold() {
        checkSource("""
            import net.minecraft.inventory.InventoryCrafting;
            class Fixture {
                void f(InventoryCrafting inv) {
                    for (int i=0; i<4; i++) inv.setInventorySlotContents(i, (null));
                }
            }
        """.trimIndent(), true)
        checkSource("""
            import net.minecraft.entity.player.EntityPlayer;
            class Fixture {
                void f(EntityPlayer from) {
                    EntityPlayer player = (EntityPlayer) from;
                    player.inventory.setInventorySlotContents(0, null);
                }
            }
        """.trimIndent(), true)
    }

    @Test fun foreignAndNonNullVariantsDoNotBlock() {
        checkSource("""
            import net.minecraft.inventory.InventoryCrafting;
            import net.minecraft.item.ItemStack;
            class Fixture {
                static class Foreign extends InventoryCrafting {}
                void f(InventoryCrafting inv, ItemStack value) {
                    inv.setInventorySlotContents(0, value);
                    InventoryCrafting custom = new Foreign();
                    custom.setInventorySlotContents(0, null);
                }
            }
        """.trimIndent(), false)
        checkSource("""
            class Fixture {
                static class InventoryCrafting { void setInventorySlotContents(int i, Object value) {} }
                void f(InventoryCrafting inv) { inv.setInventorySlotContents(0, null); }
            }
        """.trimIndent(), false)
    }
}
