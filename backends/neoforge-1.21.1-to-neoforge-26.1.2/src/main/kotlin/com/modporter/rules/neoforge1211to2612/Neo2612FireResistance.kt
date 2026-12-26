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
            if (read != null && scope != null && member != null && !member.isStatic && member.declaringType().qualifiedName in HOLDERS) {
                used = true
                actions += { read.replace(MethodCallExpr(StaticJavaParser.parseExpression("$helperPackage.LegacyFireResistance"), "has", NodeList(scope.clone()))) }
                continue
            }
            // Generic component-wrapper read (e.g. `_has(DataComponents.FIRE_RESISTANT)` alongside `_get(DataComponentType<U>)`).
            if (call != null && call.arguments.singleOrNull() === reference && call.nameAsString in setOf("_has", "has")) {
                val enclosingType = call.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java).orElse(null)
                val getterName = if (call.nameAsString == "_has") "_get" else "get"
                val hasMatchingGetter = enclosingType?.methods?.any { m ->
                    m.nameAsString == getterName && m.parameters.size == 1 &&
                        runCatching { m.getParameter(0).type.resolve().erasure().describe() }.getOrNull() == DATA_COMPONENT_TYPE
                } == true
                if (hasMatchingGetter) {
                    used = true
                    actions += {
                        val damageResistant = StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>("$DATA_COMPONENTS.DAMAGE_RESISTANT")
                        val getCall = MethodCallExpr(call.scope.map { it.clone() }.orElse(null), getterName, NodeList(damageResistant))
                        call.replace(MethodCallExpr(StaticJavaParser.parseExpression("$helperPackage.LegacyFireResistance"), "isFireResistant", NodeList(getCall)))
                    }
                    continue
                }
            }
            // Exact Unit.INSTANCE write (`set(..., FIRE_RESISTANT, Unit.INSTANCE)` / `_with(FIRE_RESISTANT, Unit.INSTANCE)` / `setComponent(item, FIRE_RESISTANT, Unit.INSTANCE)`).
            val refIndex = call?.arguments?.indexOfFirst { it === reference } ?: -1
            if (call != null && refIndex >= 0 && refIndex + 1 == call.arguments.lastIndex) {
                val valueArg = call.getArgument(refIndex + 1)
                val isUnitInstance = runCatching {
                    val resolved = when (valueArg) {
                        is FieldAccessExpr -> valueArg.resolve()
                        is NameExpr -> valueArg.resolve()
                        else -> null
                    }
                    resolved != null && resolved.name == "INSTANCE" && (
                        (resolved.isEnumConstant && resolved.asEnumConstant().type.asReferenceType().qualifiedName == UNIT) ||
                        (resolved.isField && resolved.asField().declaringType().qualifiedName == UNIT)
                    )
                }.getOrDefault(false)
                if (isUnitInstance) {
                    used = true
                    actions += {
                        reference.replace(StaticJavaParser.parseExpression("$DATA_COMPONENTS.DAMAGE_RESISTANT"))
                        valueArg.replace(MethodCallExpr(StaticJavaParser.parseExpression("$helperPackage.LegacyFireResistance"), "component"))
                    }
                    continue
                }
            }
            // Exact removal (`remove(..., FIRE_RESISTANT)` / `_without(FIRE_RESISTANT)` / `without(..., FIRE_RESISTANT)`).
            if (call != null && refIndex >= 0 && refIndex == call.arguments.lastIndex &&
                call.nameAsString in setOf("remove", "_without", "without", "unset")) {
                actions += {
                    reference.replace(StaticJavaParser.parseExpression("$DATA_COMPONENTS.DAMAGE_RESISTANT"))
                }
                continue
            }
            throw IllegalArgumentException(
                "1.21.1 DataComponents.FIRE_RESISTANT is only carried as a read `components.has(FIRE_RESISTANT)`; 26.1.2 keeps fire resistance " +
                    "as DAMAGE_RESISTANT(#minecraft:is_fire), which a write needs the registry's tag for: ${call ?: reference}"
            )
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
        const val DATA_COMPONENT_TYPE = "net.minecraft.core.component.DataComponentType"
        const val UNIT = "net.minecraft.util.Unit"
        val HOLDERS = setOf("net.minecraft.core.component.DataComponentHolder", "net.minecraft.core.component.DataComponentMap")
    }
}
