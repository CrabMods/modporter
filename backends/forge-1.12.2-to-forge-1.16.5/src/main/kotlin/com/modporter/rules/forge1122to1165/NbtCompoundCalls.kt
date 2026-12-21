package com.modporter.rules.forge1122to1165

import com.github.javaparser.ast.AccessSpecifier
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.stmt.ExpressionStmt

/** Maps only proved old native NBT compound methods; tag keys and values are never edited. */
internal object NbtCompoundCalls {
    const val OWNER = "net.minecraft.nbt.NBTTagCompound"
    const val RULE = "forge1122-1165.nbt-compound-access"
    private const val STRING = "java.lang.String"
    private const val BASE = "net.minecraft.nbt.NBTBase"
    private val methods = mapOf(
        "hasKey" to mapOf(listOf(STRING) to "contains", listOf(STRING, "int") to "contains"),
        "getCompoundTag" to mapOf(listOf(STRING) to "getCompound"),
        "removeTag" to mapOf(listOf(STRING) to "remove"),
        "setTag" to mapOf(listOf(STRING, BASE) to "put"),
        "setByteArray" to mapOf(listOf(STRING, "byte[]") to "putByteArray"),
        "setIntArray" to mapOf(listOf(STRING, "int[]") to "putIntArray"),
        "getInteger" to mapOf(listOf(STRING) to "getInt"),
        "getTag" to mapOf(listOf(STRING) to "get"),
        "getKeySet" to mapOf(emptyList<String>() to "keySet"),
        "setByte" to mapOf(listOf(STRING, "byte") to "putByte"),
        "setShort" to mapOf(listOf(STRING, "short") to "putShort"),
        "setInteger" to mapOf(listOf(STRING, "int") to "putInt"),
        "setLong" to mapOf(listOf(STRING, "long") to "putLong"),
        "setFloat" to mapOf(listOf(STRING, "float") to "putFloat"),
        "setDouble" to mapOf(listOf(STRING, "double") to "putDouble"),
        "setBoolean" to mapOf(listOf(STRING, "boolean") to "putBoolean"),
    )
    data class Edit(val call: MethodCallExpr, val replacement: String)
    data class Result(val edits: List<Edit>, val refused: List<Pair<MethodCallExpr, String>>)

    /** Retain rejected native receivers, not unbound names on unrelated authored objects. */
    fun touchesNativeOwner(call: MethodCallExpr): Boolean =
        runCatching { call.scope.orElse(null)?.calculateResolvedType()?.describe() == OWNER }.getOrDefault(false) ||
            runCatching { call.resolve().declaringType().qualifiedName == OWNER }.getOrDefault(false)

    fun inspect(unit: CompilationUnit): Result = inspect(unit) { false }

    fun inspect(unit: CompilationUnit, verifiedCloneTarget: () -> Boolean): Result {
        val edits = mutableListOf<Edit>()
        val refused = mutableListOf<Pair<MethodCallExpr, String>>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val variants = methods[call.nameAsString] ?: continue
            if (variants.keys.none { it.size == call.arguments.size }) continue
            val method = try { call.resolve() } catch (_: RuntimeException) {
                val clone = provedPrimitiveCloneSetter(call)
                if (clone != null) {
                    if (verifiedCloneTarget()) edits += Edit(call, clone)
                    else refused += call to "native primitive array clone setter held: missing authenticated target ABI"
                } else refused += call to "unresolved source owner or signature"
                continue
            }
            if (method.isStatic || method.declaringType().qualifiedName != OWNER) continue
            val signature = (0 until method.numberOfParams).map { method.getParam(it).type.describe() }
            val replacement = variants[signature] ?: continue
            val receiver = call.scope.orElse(null)
            if (receiver == null || runCatching { receiver.calculateResolvedType().describe() }.getOrNull() != OWNER) {
                refused += call to "qualified native receiver not proved; inherited declarations need their own type migration"
                continue
            }
            // The old setter returned void. New put returns previous INBT; expression lambda overload resolution can change.
            val parent = call.parentNode.orElse(null)
            if (call.nameAsString == "setTag" &&
                (parent !is ExpressionStmt || parent.parentNode.orElse(null) is LambdaExpr)) {
                refused += call to "old void setter requires an ordinary expression statement"
                continue
            }
            if (call.nameAsString == "setIntArray" && !provedIntArray(call.getArgument(1))) {
                val clone = provedPrimitiveCloneSetter(call)
                if (clone != null && verifiedCloneTarget()) edits += Edit(call, clone)
                else refused += call to "target array setter also accepts List; original expression not independently typed int[]"
                continue
            }
            edits += Edit(call, replacement)
        }
        return Result(edits, refused)
    }

    /**
     * Array clone has language-defined covariant return, independent of any invocation context.
     * JavaParser's reflection-style method model may miss that synthetic member. Never remove
     * the original clone: its fresh copy is the value intentionally stored by both natives.
     */
    private fun provedPrimitiveCloneSetter(call: MethodCallExpr): String? {
        val type = when (call.nameAsString) {
            "setIntArray" -> "int[]"
            "setByteArray" -> "byte[]"
            else -> return null
        }
        if (call.arguments.size != 2 || call.typeArguments.isPresent) return null
        fun unparen(expression: Expression): Expression =
            if (expression.isEnclosedExpr) unparen(expression.asEnclosedExpr().inner) else expression
        val value = unparen(call.getArgument(1)) as? MethodCallExpr ?: return null
        if (value.nameAsString != "clone" || value.arguments.isNotEmpty() || value.typeArguments.isPresent) return null
        val arr = value.scope.orElse(null)?.let(::unparen)?.takeIf { it.isNameExpr }?.asNameExpr() ?: return null
        val key = unparen(call.getArgument(0))
        if (!(key.isNameExpr || key.isFieldAccessExpr || key.isStringLiteralExpr)) return null
        val receiver = call.scope.orElse(null) ?: return null

        return runCatching {
            val binding = arr.resolve().toAst().orElse(null)
            if (binding !is VariableDeclarator && binding !is VariableDeclarationExpr && binding !is Parameter) return null
            if (arr.calculateResolvedType().describe() != type || key.calculateResolvedType().describe() != STRING) return null
            val exact = receiver.calculateResolvedType()
            if (!exact.isReferenceType || exact.describe() != OWNER) return null
            val owner = exact.asReferenceType().typeDeclaration.orElse(null) ?: return null
            // Require the uniquely declared native 2-arg overload; no inherited/custom-owner guess.
            val method = owner.declaredMethods.singleOrNull {
                it.name == call.nameAsString && it.numberOfParams == 2
            } ?: return null
            if (owner.qualifiedName != OWNER || method.declaringType().qualifiedName != OWNER || method.isStatic ||
                method.accessSpecifier() != AccessSpecifier.PUBLIC || method.returnType.describe() != "void" ||
                method.getParam(0).type.describe() != STRING || method.getParam(1).type.describe() != type) return null
            methods.getValue(call.nameAsString).getValue(listOf(STRING, type))
        }.getOrNull()
    }

    private fun provedIntArray(expr: Expression): Boolean {
        if (expr.isEnclosedExpr) return provedIntArray(expr.asEnclosedExpr().inner)
        // These declarations carry a type without target invocation context; no poly-expression guesses.
        return runCatching {
            if (expr.isMethodCallExpr) {
                expr.asMethodCallExpr().resolve().returnType.describe() == "int[]"
            } else {
                (expr.isNameExpr || expr.isFieldAccessExpr || expr.isArrayAccessExpr ||
                    expr.isArrayCreationExpr || expr.isCastExpr) &&
                    expr.calculateResolvedType().describe() == "int[]"
            }
        }.getOrDefault(false)
    }
}
