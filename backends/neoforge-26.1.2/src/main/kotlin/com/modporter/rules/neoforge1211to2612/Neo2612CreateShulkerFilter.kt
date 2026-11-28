package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr

/** Shulker stacks expose their normal inventory and unresolved loot as item components. */
internal object Neo2612CreateShulkerFilter {
    private const val TYPE = "com.simibubi.create.content.logistics.item.filter.attribute.attributes.ShulkerFillLevelAttribute.ShulkerLevels"

    fun reader(unit: CompilationUnit): MethodDeclaration? =
        unit.findAll(EnumDeclaration::class.java).singleOrNull { it.fullyQualifiedName.orElse(null) == TYPE }
            ?.getMethodsByName("canApply")?.single()

    fun apply(unit: CompilationUnit, method: MethodDeclaration, helper: String) {
        require(method.parameters.map { it.nameAsString } == listOf("testStack", "registries"))
        require(method.findAll(MethodCallExpr::class.java).count { it.nameAsString == "loadAllItems" } == 1)
        method.setBody(StaticJavaParser.parseBlock("""
            {
                if (!isShulker(testStack) || testStack.has(DataComponents.CONTAINER_LOOT))
                    return false;
                CompoundTag data = $helper.blockEntityTag(testStack);
                if ($helper.contains(data, "LootTable", 8))
                    return false;

                NonNullList<ItemStack> inventory;
                int occupied;
                if ($helper.contains(data, "Items", 9)) {
                    occupied = $helper.getList(data, "Items", 10).size();
                    if (occupied < 27)
                        return requiredSize.test(occupied);
                    inventory = NonNullList.withSize(27, ItemStack.EMPTY);
                    $helper.loadAllItems(data, inventory, registries, $helper.blockEntityDataVersion(testStack));
                } else {
                    var contents = testStack.get(DataComponents.CONTAINER);
                    if (contents == null)
                        return requiredSize.test(0);
                    inventory = NonNullList.withSize(27, ItemStack.EMPTY);
                    contents.copyInto(inventory);
                    occupied = (int) inventory.stream().filter(stack -> !stack.isEmpty()).count();
                }
                boolean full = inventory.stream().allMatch(stack ->
                    !stack.isEmpty() && stack.getCount() == modporterLegacyMaxStackSize(stack));
                return requiredSize.test(full ? Integer.MAX_VALUE : occupied);
            }
        """.trimIndent()))
        unit.imports.filter { it.nameAsString == "net.minecraft.world.ContainerHelper" }.forEach { it.remove() }
    }
}
