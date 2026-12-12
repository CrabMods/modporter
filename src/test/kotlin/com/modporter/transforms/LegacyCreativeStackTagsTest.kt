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
    fun `JEI receives only the proven distinct creative stack variants`() {
        val source = """
            import example.Items;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.nbt.ListTag;
            import net.minecraft.nbt.StringTag;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.item.CreativeModeTab;
            class Variants {
                void add(CreativeModeTab.Output output) {
                    output.accept(Items.SPECIAL.get());
                    ItemStack special = new ItemStack(Items.SPECIAL.get());
                    CompoundTag root = new CompoundTag();
                    root.putBoolean("Unbreakable", true);
                    ListTag lore = new ListTag();
                    lore.add(StringTag.valueOf("{\"translate\":\"item.example.special\"}"));
                    CompoundTag display = new CompoundTag();
                    display.put("Lore", lore);
                    root.put("display", display);
                    special.setTag(root);
                    output.accept(special);
                }

                void painting(CreativeModeTab.Output output, String variant) {
                    ItemStack picture = new ItemStack(Items.PAINTING.get());
                    CompoundTag child = picture.getOrCreateTagElement("EntityTag");
                    child.putString("variant", variant);
                    output.accept(picture);
                }
            }
        """.trimIndent()
        val variants = linkedSetOf<LegacyCreativeStackTags.JeiVariant>()
        LegacyCreativeStackTags.migrate(source, variants)
        assertEquals(setOf(
            LegacyCreativeStackTags.JeiVariant("example.Items.SPECIAL.get()", LegacyCreativeStackTags.VariantKind.UNBREAKABLE),
            LegacyCreativeStackTags.JeiVariant("example.Items.PAINTING.get()", LegacyCreativeStackTags.VariantKind.ENTITY_VARIANT)
        ), variants)
        val samePackage = source.replace("import example.Items;", "package example;")
        val registry = """
            package example;
            public class Items {
                public static final RegistryObject<Item> SPECIAL = register("special");
                public static final RegistryObject<Item> PAINTING = register("painting");
            }
        """.trimIndent()
        fun collected(input: String, sibling: String): Set<LegacyCreativeStackTags.JeiVariant> {
            val result = linkedSetOf<LegacyCreativeStackTags.JeiVariant>()
            LegacyCreativeStackTags.migrate(input, result) { owner -> sibling.takeIf { owner == "Items" } }
            return result
        }
        assertEquals(variants, collected(samePackage, registry))
        assertEquals(emptySet(), collected(samePackage, registry.replace("package example;", "package other;")))
        assertEquals(emptySet(), collected(samePackage, registry.replace("public static", "private static")))
        assertEquals(emptySet(), collected(samePackage.replace("class Variants {", "class Variants { Object Items;"), registry))
        val plugin = """
            import mezz.jei.api.JeiPlugin;
            import mezz.jei.api.IModPlugin;
            @JeiPlugin class Integration implements IModPlugin {}
        """.trimIndent()
        val registered = LegacyCreativeStackTags.withJeiSubtypes(plugin, variants)
        assertContains(registered, "registerSubtypeInterpreter(example.Items.SPECIAL.get()")
        assertContains(registered, "registerSubtypeInterpreter(example.Items.PAINTING.get()")
        assertContains(registered, "stack.has(net.minecraft.core.component.DataComponents.UNBREAKABLE)")
        assertContains(registered, ".getCompound(\"EntityTag\").getString(\"variant\")")
        assertEquals(registered, LegacyCreativeStackTags.withJeiSubtypes(registered, variants))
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
