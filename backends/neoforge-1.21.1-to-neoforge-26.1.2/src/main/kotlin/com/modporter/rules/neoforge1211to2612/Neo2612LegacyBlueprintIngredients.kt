// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.NameExpr

/** Keep blueprint item, tag, and list filters when `Ingredient.Value` is no longer available. */
internal object Neo2612LegacyBlueprintIngredients {
    fun isBlueprintAssignMethod(method: MethodDeclaration): Boolean {
        if (method.nameAsString != "assignCompleteRecipe" || method.parameters.size < 2) return false
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        return owner.getMethodsByName("convertIngredientToFilter").isNotEmpty() &&
            owner.getMethodsByName("convertIItemListToFilter").isNotEmpty()
    }

    fun matches(unit: CompilationUnit): Boolean {
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        return type.getMethodsByName("assignCompleteRecipe").any(::isBlueprintAssignMethod) &&
            type.getMethodsByName("convertIngredientToFilter").singleOrNull() != null &&
            type.getMethodsByName("convertIItemListToFilter").singleOrNull() != null
    }

    fun plan(unit: CompilationUnit, modId: String): () -> Unit {
        val type = unit.types.single()
        val convert = type.getMethodsByName("convertIngredientToFilter").single()
        val entry = type.getMethodsByName("convertIItemListToFilter").single()
        val helpers = "com.modporter.generated.$modId.v2612"
        val filterDecl = requireNotNull(convert.findAll(VariableDeclarator::class.java)
            .firstOrNull { it.typeAsString == "ItemStack" && it.initializer.isPresent }) {
            "Missing filter ItemStack declarator in ${type.nameAsString}.convertIngredientToFilter"
        }
        val origFilterName = filterDecl.nameAsString
        val slotsDecl = requireNotNull(convert.findAll(VariableDeclarator::class.java)
            .firstOrNull { it.typeAsString == "ItemStackHandler" && it.initializer.isPresent }) {
            "Missing ItemStackHandler declarator in ${type.nameAsString}.convertIngredientToFilter"
        }
        val attrFilterInit = requireNotNull(entry.findAll(VariableDeclarator::class.java)
            .firstOrNull { it.typeAsString == "ItemStack" && it.initializer.isPresent }?.initializer?.orElse(null)) {
            "Missing filter ItemStack declarator in ${type.nameAsString}.convertIItemListToFilter"
        }.toString()
        return {
            val filterInit = filterDecl.initializer.orElseThrow().toString()
            val slotsExpr = slotsDecl.initializer.orElseThrow().clone()
            if (origFilterName != "filter") {
                slotsExpr.findAll(NameExpr::class.java).filter { it.nameAsString == origFilterName }
                    .forEach { it.setName("filter") }
            }
            val slotsInit = slotsExpr.toString()
            convert.setBody(StaticJavaParser.parseBlock("""
                {
                    var values = $helpers.recipes.LegacyEmptyIngredient.vanillaValueGroups(ingredient);
                    if (values.isEmpty() || values.size() > 18)
                        return ItemStack.EMPTY;
                    if (values.size() == 1)
                        return convertIItemListToFilter(values.getFirst());

                    ItemStack filter = $filterInit;
                    ItemStackHandler slots = $slotsInit;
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

                    ItemStack filter = $attrFilterInit;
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
