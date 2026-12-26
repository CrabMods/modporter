package com.modporter.transforms

import com.modporter.core.transforms.structural.CopiedCustomDataWrites
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class CopiedCustomDataWritesEarlyExitTest {
    @Test fun `early return after tag put emits writeback before returning`() {
        val input = """
            package example;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            class ExampleItem {
                boolean apply(ItemStack stack, boolean ok) {
                    CompoundTag tag = stack.getOrDefault(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.EMPTY).copyTag();
                    if (ok) {
                        tag.putString("stored", "a");
                        return true;
                    }
                    return false;
                }
            }
        """.trimIndent()
        val output = CopiedCustomDataWrites.migrate(input)
        val putIdx = output.indexOf("tag.putString(\"stored\", \"a\");")
        val setIdx = output.indexOf("stack.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(tag));")
        val retIdx = output.indexOf("return true;")
        assertContains(output, "stack.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(tag));")
        assert(putIdx in 0 until setIdx && setIdx < retIdx) { output }
    }

    @Test fun `braceless conditional mutation wraps safely with writeback`() {
        val input = """
            package example;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            class ExampleItem {
                boolean apply(ItemStack stack, boolean ok) {
                    CompoundTag tag = stack.getOrDefault(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.EMPTY).copyTag();
                    if (ok) tag.putBoolean("flag", true);
                    if (!ok) return false;
                    return tag.getBoolean("flag");
                }
            }
        """.trimIndent()
        val output = CopiedCustomDataWrites.migrate(input)
        assertContains(
            output,
            "{ tag.putBoolean(\"flag\", true); stack.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(tag)); }"
        )
    }

    @Test fun `multiple early return branches each receive writeback`() {
        val input = """
            package example;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            class ExampleItem {
                int apply(ItemStack stack, int mode) {
                    CompoundTag tag = stack.getOrDefault(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.EMPTY).copyTag();
                    if (mode == 1) {
                        tag.putInt("m", 1);
                        return 1;
                    }
                    if (mode == 2) {
                        tag.remove("m");
                        return 2;
                    }
                    return 0;
                }
            }
        """.trimIndent()
        val output = CopiedCustomDataWrites.migrate(input)
        val count = output.split("stack.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(tag));").size - 1
        assertEquals(2, count, output)
    }

    @Test fun `manual custom data set or reassigned tag stays untouched`() {
        val manual = """
            package example;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            class ExampleItem {
                boolean apply(ItemStack stack) {
                    CompoundTag tag = stack.getOrDefault(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.EMPTY).copyTag();
                    tag.putInt("k", 1);
                    stack.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(tag));
                    return true;
                }
            }
        """.trimIndent()
        assertEquals(manual, CopiedCustomDataWrites.migrate(manual))

        val reassigned = """
            package example;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            class ExampleItem {
                boolean apply(ItemStack stack) {
                    CompoundTag tag = stack.getOrDefault(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.EMPTY).copyTag();
                    tag = new CompoundTag();
                    tag.putInt("k", 1);
                    return true;
                }
            }
        """.trimIndent()
        val out = CopiedCustomDataWrites.migrate(reassigned)
        assertFalse(out.contains("stack.set("), out)
    }
}
