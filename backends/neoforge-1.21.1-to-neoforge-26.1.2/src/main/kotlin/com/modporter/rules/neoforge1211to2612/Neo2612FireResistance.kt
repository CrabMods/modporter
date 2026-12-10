package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/**
 * 1.21.1 `DataComponents.FIRE_RESISTANT` (a Unit marker set by Item.Properties#fireResistant, read by ItemStack#canBeHurtBy
 * and ItemEntity#fireImmune) has no 26.1.2 component: Item.Properties#fireResistant sets DAMAGE_RESISTANT(#minecraft:is_fire)
 * and FireResistantToDamageResistantComponentFix turns saved markers into it. A read `x.has(DataComponents.FIRE_RESISTANT)`
 * on a component holder or map becomes the generated `LegacyFireResistance.has(x)`, true exactly for DAMAGE_RESISTANT of the
 * named #minecraft:is_fire tag. Writes and other uses would need the registry's tag holder set and refuse.
 */
internal class Neo2612FireResistance(private val helperPackage: String, private val types: TypeSolver?) {
    private var used = false

    fun plan(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val references = unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == "FIRE_RESISTANT" } +
            unit.findAll(NameExpr::class.java).filter { it.nameAsString == "FIRE_RESISTANT" }
        for (reference in references) {
            val field = runCatching { if (reference is FieldAccessExpr) reference.resolve() else (reference as NameExpr).resolve() }.getOrNull() ?: continue
            if (!field.isField || runCatching { field.asField().declaringType().qualifiedName }.getOrNull() != DATA_COMPONENTS) continue
            val call = reference.parentNode.orElse(null) as? MethodCallExpr
            val scope = call?.scope?.orElse(null)
            val read = call?.takeIf { it.nameAsString == "has" && it.arguments.singleOrNull() === reference && scope !is SuperExpr }
            val member = read?.let {
                runCatching { if (types == null) it.resolve() else Neo2612Resolution.method(it, types) }.getOrNull()
            }
            require(read != null && scope != null && member != null && !member.isStatic && member.declaringType().qualifiedName in HOLDERS) {
                "1.21.1 DataComponents.FIRE_RESISTANT is only carried as a read `components.has(FIRE_RESISTANT)`; 26.1.2 keeps fire resistance " +
                    "as DAMAGE_RESISTANT(#minecraft:is_fire), which a write needs the registry's tag for: ${call ?: reference}"
            }
            used = true
            actions += { read.replace(MethodCallExpr(StaticJavaParser.parseExpression("$helperPackage.LegacyFireResistance"), "has", NodeList(scope.clone()))) }
        }
    }

    fun generated(project: Path): Map<Path, String> {
        if (!used) return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyFireResistance.java.template")) { "Missing LegacyFireResistance template" }
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", helperPackage)
        return mapOf(project.resolve("src/main/java/${helperPackage.replace('.', '/')}/LegacyFireResistance.java") to source)
    }

    private companion object {
        const val DATA_COMPONENTS = "net.minecraft.core.component.DataComponents"
        val HOLDERS = setOf("net.minecraft.core.component.DataComponentHolder", "net.minecraft.core.component.DataComponentMap")
    }
}
