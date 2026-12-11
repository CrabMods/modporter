package com.modporter.rules.forge189to1122

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeSlotNullBoundaryPassTest {
    @TempDir lateinit var root: Path

    private fun checkSource(source: String, count: Int) {
        val file = root.resolve("Fixture.java")
        Files.writeString(file, source)
        val pass = ForgeInventoryNullSlotBoundaryPass()
        for (result in listOf(pass.analyze(root), pass.apply(root))) {
            assertTrue(result.changes.isEmpty())
            assertTrue(result.errors.isEmpty())
            assertEquals(count, result.refusals.size)
            assertEquals(source, Files.readString(file))
        }
    }

    @Test fun onlyExplicitNativeNullWriteIsReported() {
        checkSource("""
            import net.minecraft.inventory.Slot;
            import net.minecraft.item.ItemStack;
            class Fixture {
                void f(Slot inv, ItemStack content) {
                    if (inv.getHasStack()) inv.putStack(content);
                    inv.putStack((null));
                }
            }
        """.trimIndent(), 1)
    }

    @Test fun nativeTypedNullCastIsReportedButNotAnEvaluatedValue() {
        checkSource("""
            import net.minecraft.inventory.Slot;
            import net.minecraft.item.ItemStack;
            class Fixture {
                void f(Slot slot, ItemStack stack) {
                    slot.putStack((ItemStack)null);
                    slot.putStack(((net.minecraft.item.ItemStack)(null)));
                    slot.putStack((ItemStack)stack);
                }
            }
        """.trimIndent(), 2)
        checkSource("""
            import net.minecraft.inventory.Slot;
            class Fixture {
                static class ItemStack {}
                void f(Slot slot) { slot.putStack((ItemStack)null); }
            }
        """.trimIndent(), 0)
    }

    @Test fun directSlotOverrideHasInventorySentinelCue() {
        checkSource("""
            import net.minecraft.inventory.Slot;
            import net.minecraft.item.ItemStack;
            class Fixture extends Slot {
                @Override public ItemStack getStack() { return this.inventory.getStackInSlot(0); }
                @Override public boolean getHasStack() { return null != this.getStack(); }
            }
        """.trimIndent(), 1)
    }

    @Test fun foreignSlotAndIndependentOverrideRemainUntouched() {
        checkSource("""
            import net.minecraft.inventory.Slot;
            import net.minecraft.item.ItemStack;
            class Fixture extends Slot {
                @Override public ItemStack getStack() { return null; }
                @Override public boolean getHasStack() { return this.getStack() != null; }
                static class CustomSlot { void putStack(Object ignored) {} }
                void f(CustomSlot inv) { inv.putStack(null); }
            }
        """.trimIndent(), 0)
    }
}
