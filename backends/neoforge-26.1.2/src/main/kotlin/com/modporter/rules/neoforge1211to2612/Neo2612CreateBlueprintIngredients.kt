// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit

/** Keep the blueprint's item, tag and list filters when Ingredient.Value is no longer available. */
internal object Neo2612CreateBlueprintIngredients {
    const val OWNER = "com.simibubi.create.content.equipment.blueprint.BlueprintItem"

    /** The caller verifies the Create source snapshot before admitting the two private converters. */
    fun plan(unit: CompilationUnit, modId: String): () -> Unit {
        val type = unit.types.single()
        val convert = type.getMethodsByName("convertIngredientToFilter").single()
        val entry = type.getMethodsByName("convertIItemListToFilter").single()
        val helpers = "com.modporter.generated.$modId.v2612"
        return {
            convert.setBody(StaticJavaParser.parseBlock("""
                {
                    var values = $helpers.recipes.LegacyEmptyIngredient.vanillaValueGroups(ingredient);
                    if (values.isEmpty() || values.size() > 18)
                        return ItemStack.EMPTY;
                    if (values.size() == 1)
                        return convertIItemListToFilter(values.getFirst());

                    ItemStack filter = AllItems.FILTER.asStack();
                    ItemStackHandler slots = AllItems.FILTER.get().getFilterItemHandler(filter, registries);
                    for (int index = 0; index < values.size(); index++)
                        slots.setStackInSlot(index, convertIItemListToFilter(values.get(index)));
                    CompoundTag data = filter.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
                    data.put("Items", $helpers.transfer.LegacyItemStackHandler.serializeNBT(slots, registries));
                    filter.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
                    return filter;
                }
            """.trimIndent()))
            entry.getParameter(0).setType("net.minecraft.core.HolderSet<Item>").setName("group")
            entry.parameters.removeLast()
            entry.setBody(StaticJavaParser.parseBlock("""
                {
                    var tag = group.unwrapKey();
                    if (tag.isEmpty())
                        return new ItemStack(group.get(0));

                    ItemStack filter = AllItems.ATTRIBUTE_FILTER.asStack();
                    CompoundTag data = filter.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
                    data.putInt("WhitelistMode", WhitelistMode.WHITELIST_DISJ.ordinal());
                    CompoundTag attribute = ItemAttribute.saveStatic(new InTagAttribute(tag.orElseThrow()));
                    attribute.putBoolean("Inverted", false);
                    ListTag attributes = new ListTag();
                    attributes.add(attribute);
                    data.put("MatchedAttributes", attributes);
                    filter.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
                    return filter;
                }
            """.trimIndent()))
            unit.imports.removeIf { it.nameAsString in setOf("java.util.Collection", "net.minecraft.tags.ItemTags",
                "net.minecraft.resources.ResourceLocation", "net.minecraft.resources.Identifier",
                "net.minecraft.world.item.crafting.Ingredient.ItemValue", "net.minecraft.world.item.crafting.Ingredient.TagValue",
                "net.minecraft.world.item.crafting.Ingredient.Value") }
        }
    }
}
