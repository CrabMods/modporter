package com.modporter.rules.fabric1211toneoforge1211

import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType

/** Resolve parameter.field.method() where the parameter has a class type variable as its type.
 * Java looks the field up on the bound. The method belongs to the field's declared type.
 */
internal object Fabric1211BoundFieldCall {
    const val RULE = "f2n.1211.mapping.bound-field-call"

    sealed interface Decision
    data class Rename(val field: FieldAccessExpr, val fieldName: String, val methodName: String) : Decision
    data class Refuse(val reason: String) : Decision

    fun inspect(
        call: MethodCallExpr,
        tables: FabricToNeoForge1211SdkContext.MappingTables,
        targetHasMethod: (String, String, String) -> Boolean,
    ): Decision? {
        val field = call.scope.orElse(null) as? FieldAccessExpr ?: return null
        val receiver = field.scope as? NameExpr ?: return null
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        val param = method.parameters.singleOrNull { it.nameAsString == receiver.nameAsString } ?: return null
        val type = param.type as? ClassOrInterfaceType ?: return null
        if (param.isVarArgs || type.scope.isPresent || type.typeArguments.isPresent) return null
        if (method.typeParameters.any { it.nameAsString == type.nameAsString }) return null
        val variable = owner.typeParameters.singleOrNull { it.nameAsString == type.nameAsString } ?: return null
        val cu = owner.findCompilationUnit().orElse(null) ?: return null
        val bound = variable.typeBound.firstOrNull() ?: return null
        val boundName = if (bound.scope.isPresent) bound.nameWithScope else {
            cu.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == bound.nameAsString }
                ?.nameAsString ?: return null
        }
        val key = boundName to field.nameAsString
        if (tables.resolveClass(boundName) == null || key !in tables.yarnFieldAll) return null
        val label = "$boundName#${field.nameAsString}.${call.nameAsString}"
        if (variable.typeBound.size != 1 || bound.typeArguments.isPresent ||
            cu.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).any { it.nameAsString == bound.nameAsString } ||
            owner.typeParameters.any { it.nameAsString == bound.nameAsString }
        ) return Refuse("Conflicting type bounds for $label")
        val mappedField = tables.yarnFieldAll.getValue(key).singleOrNull()
            ?: return Refuse("Ambiguous field for $label")
        val fieldType = tables.yarnFieldTypes[key] ?: return Refuse("Missing declared field type for $label")
        val methodKey = fieldType to call.nameAsString
        val signatures = tables.yarnMethodsByOwner[fieldType]?.get(call.nameAsString) ?: return null
        val desc = tables.yarnDeclaredMethodDescs[methodKey].orEmpty().singleOrNull {
            FabricToNeoForge1211SdkContext.parseMethodDescParams(it).size == call.arguments.size
        } ?: return Refuse("Missing or ambiguous declared source method for $label")
        val signature = signatures.singleOrNull { it.yarnDesc == desc }
            ?: return Refuse("Missing or ambiguous mapping for $label$desc")
        val targetOwner = tables.resolveBinaryClass(fieldType) ?: return Refuse("Missing owner for $label")
        if (!targetHasMethod(targetOwner, signature.mojangName, tables.remapJvmDescriptor(desc))) {
            return Refuse("Missing target method for $label$desc")
        }
        return Rename(field, mappedField, signature.mojangName)
    }
}
