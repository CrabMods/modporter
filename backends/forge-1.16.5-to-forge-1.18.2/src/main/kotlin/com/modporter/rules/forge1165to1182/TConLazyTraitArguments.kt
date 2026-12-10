package com.modporter.rules.forge1165to1182

import com.github.javaparser.Range
import com.github.javaparser.ast.AccessSpecifier
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedFieldDeclaration
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration

/**
 * Typed material-trait argument binding for a coordinated static registration migration.
 * The enclosing source pass must authenticate both binary classpaths and stage the identical
 * registration IDs/constructors before trusting any plan. No runtime registry reads, authored
 * override assumptions, filesystem writes, or global RegistryObject substitution are done here.
 */
internal class TConLazyTraitArguments(private val sourceApi: TypeSolver, private val targetApi: TypeSolver) {
    data class Handle(val owner: String, val field: String)
    data class ArgumentEdit(val range: Range, val oldExpression: String, val receiver: String, val handle: Handle)

    data class Plan(val method: String, val explicitScope: String?, val prefixExpressions: List<String>, val edits: List<ArgumentEdit>)

    fun planLegacyCall(call: MethodCallExpr, provenStaticHandles: Set<Handle>): Plan? = runCatching {
        val prefix = prefix(call.nameAsString) ?: return null
        if (!proveProvider(sourceApi, call.nameAsString, prefix, legacyModifier) ||
            !proveProvider(targetApi, call.nameAsString, prefix, lazyModifier) ||
            !hasTargetHandleHierarchy() ||
            !providerCall(call.resolve(), call.nameAsString, prefix, legacyModifier) ||
            call.arguments.size <= prefix.size) return null
        val edits = call.arguments.drop(prefix.size).map { expression ->
            val get = expression as? MethodCallExpr ?: return null
            val m = get.resolve()
            if (m.declaringType().qualifiedName != registryObject || m.name != "get" ||
                m.isStatic || m.numberOfParams != 0 || m.accessSpecifier() != AccessSpecifier.PUBLIC || m.toAst().isPresent ||
                get.arguments.isNotEmpty() || get.typeArguments.isPresent) return null
            val receiver = get.scope.orElse(null) ?: return null
            val field = field(receiver) ?: return null
            if (!field.isStatic || qualified(field) != registryObject) return null
            val key = Handle(field.declaringType().qualifiedName, field.name)
            if (key !in provenStaticHandles) return null
            ArgumentEdit(get.range.orElseThrow(), get.toString(), receiver.toString(), key)
        }
        Plan(call.nameAsString, call.scope.map { it.toString() }.orElse(null),
            call.arguments.take(prefix.size).map { it.toString() }, edits)
    }.getOrNull()

    /** Verify even overload resolution on the staged target tree before any write. */
    fun validateStagedCall(call: MethodCallExpr, plan: Plan): Boolean = runCatching {
        val prefix = prefix(call.nameAsString) ?: return false
        if (plan.edits.isEmpty() || call.arguments.size != prefix.size + plan.edits.size ||
            plan.method != call.nameAsString || plan.explicitScope != call.scope.map { it.toString() }.orElse(null) ||
            call.arguments.take(prefix.size).map { it.toString() } != plan.prefixExpressions ||
            !providerCall(call.resolve(), call.nameAsString, prefix, lazyModifier)) return false
        call.arguments.drop(prefix.size).zip(plan.edits).all { (arg, expected) ->
            val field = field(arg) ?: return@all false
            field.isStatic && qualified(field) == staticModifier &&
                Handle(field.declaringType().qualifiedName, field.name) == expected.handle
        }
    }.getOrDefault(false)

    private fun prefix(name: String): List<String>? = when (name) {
        "addDefaultTraits" -> listOf(material)
        "addTraits" -> listOf(material, stat)
        else -> null
    }

    private fun proveProvider(sdk: TypeSolver, name: String, prefix: List<String>, trait: String): Boolean =
        sdk.solveType(provider).declaredMethods.count { providerCall(it, name, prefix, trait) } == 1

    private fun providerCall(method: ResolvedMethodDeclaration, name: String, prefix: List<String>, trait: String): Boolean =
        method.declaringType().qualifiedName == provider && method.name == name &&
            !method.isStatic && method.toAst().isEmpty && method.accessSpecifier() == AccessSpecifier.PROTECTED && method.returnType.isVoid &&
            method.numberOfParams == prefix.size + 1 &&
            prefix.indices.all { method.getParam(it).type.describe() == prefix[it] } &&
            method.getParam(prefix.size).isVariadic &&
            method.getParam(prefix.size).type.describe() == "$trait[]"

    private fun hasTargetHandleHierarchy(): Boolean =
        targetApi.solveType(staticModifier).allAncestors.any { it.qualifiedName == lazyModifier }

    private fun field(node: Expression): ResolvedFieldDeclaration? = when (node) {
        is NameExpr -> node.resolve().let { if (it.isField) it.asField() else null }
        is FieldAccessExpr -> node.resolve().let { if (it.isField) it.asField() else null }
        else -> null
    }

    private fun qualified(field: ResolvedFieldDeclaration): String? =
        if (field.type.isReferenceType) field.type.asReferenceType().qualifiedName else null

    private companion object {
        const val provider = "slimeknights.tconstruct.library.data.material.AbstractMaterialTraitDataProvider"
        const val material = "slimeknights.tconstruct.library.materials.definition.MaterialId"
        const val stat = "slimeknights.tconstruct.library.materials.stats.MaterialStatsId"
        const val legacyModifier = "slimeknights.tconstruct.library.modifiers.Modifier"
        const val lazyModifier = "slimeknights.tconstruct.library.modifiers.util.LazyModifier"
        const val staticModifier = "slimeknights.tconstruct.library.modifiers.util.StaticModifier"
        const val registryObject = "net.minecraftforge.fml.RegistryObject"
    }
}
