package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*

/** Bind the source's legacy stack alias reader and native ItemStack.CODEC writer, without guessing recipe field names. */
internal object Neo2612RecipeStackFields {
    private val shapes by lazy {
        val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyItemStackJsonAdapter.java.contract"))
            .bufferedReader().use { it.readText() }
        StaticJavaParser.parse(text).findAll(MethodDeclaration::class.java).associateBy { it.nameAsString }
    }

    fun binds(serializer: ClassOrInterfaceDeclaration, adapter: ClassOrInterfaceDeclaration,
              jsonOps: (Expression) -> Boolean, codecBridge: String? = null): Boolean {
        val serialize = adapter.getMethodsByName("serialize").singleOrNull { it.parameters.size == 3 } ?: return false
        val deserialize = adapter.getMethodsByName("deserialize").singleOrNull { it.parameters.size == 3 } ?: return false
        val decodeCall = deserialize.body.orElse(null)?.statements?.singleOrNull()?.let { it as? com.github.javaparser.ast.stmt.ReturnStmt }
            ?.expression?.orElse(null) as? MethodCallExpr ?: return false
        if (decodeCall.scope.isPresent || decodeCall.arguments.size != 2) return false
        val decode = serializer.getMethodsByName(decodeCall.nameAsString).singleOrNull { it.parameters.size == 2 } ?: return false
        val normalization = decode.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
            .singleOrNull { it.nameAsString == "normalized" }?.initializer?.orElse(null) as? MethodCallExpr ?: return false
        if (normalization.scope.isPresent) return false
        val normalize = serializer.getMethodsByName(normalization.nameAsString).singleOrNull { it.parameters.size == 1 } ?: return false
        val copies = normalize.findAll(MethodCallExpr::class.java).filter { it.scope.isEmpty && it.arguments.size == 3 }
        val copyName = copies.map { it.nameAsString }.distinct().singleOrNull() ?: return false
        val copy = serializer.getMethodsByName(copyName).singleOrNull { it.parameters.size == 3 } ?: return false
        val aliases = mapOf(decode.nameAsString to "decode", normalize.nameAsString to "normalize", copy.nameAsString to "copy")
        fun body(method: MethodDeclaration, expected: String): String? {
            val clone = method.clone()
            val standard = shapes.getValue(expected)
            val names = method.parameters.take(standard.parameters.size).mapIndexed { i, parameter -> parameter.nameAsString to standard.getParameter(i).nameAsString }.toMap()
            clone.findAll(NameExpr::class.java).forEach { value -> names[value.nameAsString]?.let { value.setName(it) } }
            if (codecBridge != null) for (field in clone.findAll(FieldAccessExpr::class.java).toList()) {
                if (field.toString() == "$codecBridge.CODEC") field.replace(StaticJavaParser.parseExpression("ItemStack.CODEC"))
            }
            for (call in clone.findAll(MethodCallExpr::class.java).toList()) {
                if (call.scope.isEmpty) aliases[call.nameAsString]?.let { call.setName(it) }
                if (jsonOps(call)) call.replace(StaticJavaParser.parseExpression("JsonOps.INSTANCE"))
            }
            return clone.body.orElse(null)?.toString()
        }
        return listOf(serialize to "serialize", deserialize to "deserialize", decode to "decode", normalize to "normalize", copy to "copy").all {
            body(it.first, it.second) == shapes.getValue(it.second).body.orElseThrow().toString()
        }
    }
}
