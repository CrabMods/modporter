package com.modporter.transforms

import com.modporter.core.transforms.structural.LegacyCreativeStackTags
import com.modporter.core.transforms.structural.StructuralRefactorPass
import com.modporter.core.transforms.structural.migrateLegacyTagElementWriteChains
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class LegacyCreativeStackTagsTest {
    @Test
    fun `fresh stack display data uses native unbreakable and lore components`() {
        val source = """
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.nbt.ListTag;
            import net.minecraft.nbt.StringTag;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.Item;
            class Variants {
                ItemStack create(Item item) {
                    ItemStack special = new ItemStack(item);
                    CompoundTag tag = new CompoundTag();
                    tag.putBoolean("Unbreakable", true);
                    ListTag lore = new ListTag();
                    lore.add(StringTag.valueOf("{\"translate\":\"item.example.special\",\"italic\":false,\"color\":\"gray\"}"));
                    // A second line was intentionally left out of this variant.
                    CompoundTag display = new CompoundTag();
                    display.put("Lore", lore);
                    tag.put("display", display);
                    special.setTag(tag);
                    return special;
                }
            }
        """.trimIndent()
        val result = LegacyCreativeStackTags.migrate(source)
        assertContains(result, "DataComponents.UNBREAKABLE, new net.minecraft.world.item.component.Unbreakable(true)")
        assertContains(result, "DataComponents.LORE, new net.minecraft.world.item.component.ItemLore")
        assertContains(result, "Component.translatable(\"item.example.special\").withStyle(net.minecraft.ChatFormatting.GRAY)")
        assertContains(result, "style.withItalic(false)")
        assertContains(result, "// A second line was intentionally left out of this variant.")
        assertFalse(result.contains(".setTag("))
        assertEquals(result, LegacyCreativeStackTags.migrate(result))
    }

    @Test
    fun `one local tag alias keeps a write through to its item stack`() {
        val source = """
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.item.ItemStack;
            class Variants {
                void set(ItemStack stack, String id) {
                    CompoundTag child = stack.getOrCreateTagElement("EntityTag");
                    child.putString("variant", id);
                }
            }
        """.trimIndent()
        val normalized = LegacyCreativeStackTags.migrate(source)
        assertContains(normalized, "stack.getOrCreateTagElement(\"EntityTag\").putString(\"variant\", id);")
        val result = StructuralRefactorPass().migrateLegacyTagElementWriteChains(normalized)
        assertContains(result, "net.minecraft.world.item.component.CustomData.update")
        assertContains(result, ".putString(\"variant\", id)")
        assertFalse(result.contains("getOrCreateTagElement"))
        val escaped = source.replace("child.putString(\"variant\", id);", "child.putString(\"variant\", id); use(child);")
        assertEquals(escaped, LegacyCreativeStackTags.migrate(escaped))
    }
}
