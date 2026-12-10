package com.modporter.rules.forge1122to1165

import com.github.javaparser.ast.CompilationUnit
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

    fun inspect(unit: CompilationUnit): Result {
        val edits = mutableListOf<Edit>()
        val refused = mutableListOf<Pair<MethodCallExpr, String>>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val variants = methods[call.nameAsString] ?: continue
            if (variants.keys.none { it.size == call.arguments.size }) continue
            val method = try { call.resolve() } catch (_: RuntimeException) {
                refused += call to "unresolved source owner or signature"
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
                refused += call to "target array setter also accepts List; original expression not independently typed int[]"
                continue
            }
            edits += Edit(call, replacement)
        }
        return Result(edits, refused)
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
