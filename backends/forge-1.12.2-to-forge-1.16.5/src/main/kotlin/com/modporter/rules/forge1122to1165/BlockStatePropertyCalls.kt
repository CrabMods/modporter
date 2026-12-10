package com.modporter.rules.forge1122to1165

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.resolution.UnsolvedSymbolException
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration

/** Only accepts a compilation unit carrying the exact Forge 1.12.2 source symbol resolver. */
internal object BlockStatePropertyCalls {
    private const val OLD_OWNER = "net.minecraft.block.state.IBlockState"
    private const val OLD_PROPERTY = "net.minecraft.block.properties.IProperty"
    private const val OLD_UNLISTED_OWNER = "net.minecraftforge.common.property.IExtendedBlockState"
    private const val OLD_UNLISTED_PROPERTY = "net.minecraftforge.common.property.IUnlistedProperty"
    const val RULE_ID = "forge1122-1165.block-state-property-calls"

    data class Edit(val call: MethodCallExpr, val replacement: String)
    data class Result(val edits: List<Edit>, val unresolved: List<MethodCallExpr>, val unlisted: List<MethodCallExpr>)

    fun inspect(unit: CompilationUnit): Result {
        val edits = mutableListOf<Edit>()
        val unresolved = mutableListOf<MethodCallExpr>()
        val unlisted = mutableListOf<MethodCallExpr>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val replacement = when (call.nameAsString to call.arguments.size) {
                "getValue" to 1 -> "get"
                "withProperty" to 2 -> "with"
                else -> continue
            }
            val method = try {
                call.resolve()
            } catch (_: UnsolvedSymbolException) {
                unresolved += call
                continue
            } catch (_: UnsupportedOperationException) {
                unresolved += call
                continue
            } catch (_: IllegalStateException) {
                unresolved += call
                continue
            }
            if (isExactSourceMethod(method, call.nameAsString, call.arguments.size, OLD_OWNER, OLD_PROPERTY)) {
                edits += Edit(call, replacement)
            } else if (isExactSourceMethod(method, call.nameAsString, call.arguments.size, OLD_UNLISTED_OWNER, OLD_UNLISTED_PROPERTY)) {
                unlisted += call
            }
        }
        return Result(edits, unresolved, unlisted)
    }

    fun apply(result: Result) {
        // Resolve all source facts before changing even one receiver or name.
        for ((call, replacement) in result.edits) call.setName(replacement)
    }

    private fun isExactSourceMethod(method: ResolvedMethodDeclaration, name: String, arity: Int, owner: String, propertyName: String): Boolean {
        if (method.isStatic || method.name != name || method.numberOfParams != arity) return false
        if (method.declaringType().qualifiedName != owner) return false
        val property = method.getParam(0).type
        return property.isReferenceType && property.asReferenceType().qualifiedName == propertyName
    }
}
