package com.modporter.rules.forge189to1122

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.NameExpr

/**
 * Recognizes a direct, explicitly imported native callback formal. The caller still checks
 * authored hierarchy, nested/anonymous boundaries, overrides and the actual member descriptor.
 */
internal object Forge189TypedCallbackScope {
    fun bindsNativeFormal(unit: CompilationUnit, declaration: MethodDeclaration,
        expression: Node?, nativeBinaryName: String): Boolean {
        val actor = (expression as? NameExpr)?.nameAsString ?: return false
        val formal = declaration.parameters.singleOrNull { it.nameAsString == actor } ?: return false
        val simpleName = nativeBinaryName.substringAfterLast('.')
        if (formal.isVarArgs || formal.type.asString() != simpleName ||
            declaration.findAll(VariableDeclarator::class.java).any { it.nameAsString == actor } ||
            declaration.findAll(Parameter::class.java).count { it.nameAsString == actor } != 1)
            return false
        val explicit = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == simpleName }
        return explicit.singleOrNull()?.nameAsString == nativeBinaryName
    }
}
