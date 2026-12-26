package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Ensures Item subclasses overriding `getDefaultAttributeModifiers(ItemStack)` receive unconditional
 * per-stack dispatch via `ItemAttributeModifierEvent` even when `DataComponents.ATTRIBUTE_MODIFIERS`
 * is already non-empty (swords, tools, armor).
 */
internal class Neo2612DynamicItemAttributes(
    private val project: Path,
    private val types: TypeSolver
) {
    private val modId = Neo2612Datagen().modId(project)
    private val pkg = "com.modporter.generated.$modId.v2612.item"
    private val helper = "$pkg.LegacyDynamicItemAttributes"
    private val marker = "$helper.Provider"
    private val matched = IdentityHashMap<CompilationUnit, MutableList<ClassOrInterfaceDeclaration>>()
    private var used = false

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val pkgName = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        if (pkgName.startsWith("com.modporter.generated.")) return emptyList()
        for (decl in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (decl.isInterface) continue
            if (decl.implementedTypes.any { it.toString().endsWith("LegacyDynamicItemAttributes.Provider") }) continue
            val hasOverride = decl.methods.any { method ->
                method.nameAsString == "getDefaultAttributeModifiers" &&
                    method.parameters.size == 1 &&
                    isItemStackParam(method.parameters[0].typeAsString, method.parameters[0])
            }
            if (!hasOverride) continue
            if (!isItemSubtype(decl)) continue
            matched.getOrPut(unit) { mutableListOf() } += decl
            used = true
        }
        return emptyList()
    }

    fun hasLateEdit(unit: CompilationUnit): Boolean = !matched[unit].isNullOrEmpty()

    fun lateActions(unit: CompilationUnit): List<() -> Unit> =
        matched[unit].orEmpty().map { decl ->
            {
                if (decl.implementedTypes.none { it.toString().endsWith("LegacyDynamicItemAttributes.Provider") }) {
                    decl.addImplementedType(StaticJavaParser.parseClassOrInterfaceType(marker))
                }
            }
        }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val template = requireNotNull(
            Neo2612DynamicItemAttributes::class.java.getResourceAsStream("/rules/neoforge1211to2612/LegacyDynamicItemAttributes.java.template")
        ).bufferedReader().use { it.readText() }
        return mapOf(
            project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyDynamicItemAttributes.java") to
                template.replace("@PACKAGE@", pkg).replace("@MODID@", modId)
        )
    }

    private fun isItemStackParam(rawType: String, param: com.github.javaparser.ast.body.Parameter): Boolean {
        val resolved = runCatching { param.type.resolve().asReferenceType().qualifiedName }.getOrNull()
        if (resolved != null) return resolved == "net.minecraft.world.item.ItemStack"
        return rawType == "ItemStack" || rawType == "net.minecraft.world.item.ItemStack"
    }

    private fun isItemSubtype(decl: ClassOrInterfaceDeclaration): Boolean {
        val resolved = runCatching { decl.resolve() }.getOrNull()
        if (resolved != null) {
            if (runCatching {
                    resolved.allAncestors.any { it.qualifiedName == "net.minecraft.world.item.Item" }
                }.getOrDefault(false)
            ) return true
        }
        return decl.extendedTypes.any { ext ->
            val name = ext.nameAsString
            name in KNOWN_ITEM_BASES ||
                runCatching {
                    ext.resolve().asReferenceType().allAncestors.any { it.qualifiedName == "net.minecraft.world.item.Item" }
                }.getOrDefault(false)
        }
    }

    companion object {
        private val KNOWN_ITEM_BASES = setOf(
            "Item", "SwordItem", "LegacySwordItem", "TieredItem", "LegacyTieredItem",
            "DiggerItem", "LegacyDiggerItem", "PickaxeItem", "LegacyPickaxeItem",
            "AxeItem", "ShovelItem", "HoeItem", "ArmorItem", "LegacyArmorItem",
            "BowItem", "CrossbowItem", "TridentItem", "ShieldItem", "MaceItem"
        )
        val names = listOf("getDefaultAttributeModifiers", "ItemAttributeModifierEvent")
    }
}
