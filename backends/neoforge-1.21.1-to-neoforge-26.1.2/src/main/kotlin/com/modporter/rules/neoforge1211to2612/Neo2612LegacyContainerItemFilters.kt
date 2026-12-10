package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.StringLiteralExpr

/** Shulker stacks expose their normal inventory and unresolved loot as item components. */
internal object Neo2612LegacyContainerItemFilters {
    private const val STACK = "net.minecraft.world.item.ItemStack"
    private const val PROVIDER = "net.minecraft.core.HolderLookup.Provider"

    fun reader(unit: CompilationUnit): MethodDeclaration? {
        for (enumDecl in unit.findAll(EnumDeclaration::class.java)) {
            val hasIsShulker = enumDecl.getMethodsByName("isShulker").any { m ->
                m.toString().contains("ShulkerBoxBlock")
            }
            if (!hasIsShulker || enumDecl.getFieldByName("requiredSize").isEmpty) continue
            val method = enumDecl.getMethodsByName("canApply").singleOrNull { m ->
                m.parameters.size == 2 &&
                    runCatching {
                        m.getParameter(0).type.resolve().describe() == STACK &&
                            m.getParameter(1).type.resolve().describe() == PROVIDER
                    }.getOrDefault(false)
            } ?: continue
            val strings = method.findAll(StringLiteralExpr::class.java).map { it.value }.toSet()
            val loads = method.findAll(MethodCallExpr::class.java).count { it.nameAsString == "loadAllItems" }
            if (loads == 1 && "LootTable" in strings && "Items" in strings) return method
        }
        return null
    }

    fun apply(unit: CompilationUnit, method: MethodDeclaration, helper: String) {
        val stackParam = method.getParameter(0).nameAsString
        val registriesParam = method.getParameter(1).nameAsString
        require(method.findAll(MethodCallExpr::class.java).count { it.nameAsString == "loadAllItems" } == 1)
        method.setBody(StaticJavaParser.parseBlock("""
            {
                if (!isShulker($stackParam) || $stackParam.has(DataComponents.CONTAINER_LOOT))
                    return false;
                CompoundTag data = $helper.blockEntityTag($stackParam);
                if ($helper.contains(data, "LootTable", 8))
                    return false;

                NonNullList<ItemStack> inventory;
                int occupied;
                if ($helper.contains(data, "Items", 9)) {
                    occupied = $helper.getList(data, "Items", 10).size();
                    if (occupied < 27)
                        return requiredSize.test(occupied);
                    inventory = NonNullList.withSize(27, ItemStack.EMPTY);
                    $helper.loadAllItems(data, inventory, $registriesParam, $helper.blockEntityDataVersion($stackParam));
                } else {
                    var contents = $stackParam.get(DataComponents.CONTAINER);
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
