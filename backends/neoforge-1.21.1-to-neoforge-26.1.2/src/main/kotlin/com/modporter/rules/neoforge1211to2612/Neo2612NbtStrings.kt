package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.VarType
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/** Tag#getAsString was raw string data for StringTag, otherwise the old compact SNBT visitor. */
internal class Neo2612NbtStrings(private val project:Path) {
    private var used=false
    private val pkg get()="com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.nbt"
    private val gsonTypeSimpleNames = setOf("JsonElement", "JsonObject", "JsonArray", "JsonPrimitive", "JsonNull")

    fun plan(unit:CompilationUnit,types:TypeSolver):List<()->Unit> {
        val actions=mutableListOf<()->Unit>()
        for(call in unit.findAll(MethodCallExpr::class.java)) {
            if(call.nameAsString!="getAsString"||call.arguments.isNotEmpty())continue
            var knownGson = false
            val owner = try {
                Neo2612Resolution.method(call,types).declaringType().qualifiedName
            } catch (failure: RuntimeException) {
                // Implicit lambda / var receivers can defeat JavaParser. Only a typed Tag or
                // JsonElement can compile against the two overloads in the generated adapter.
                if (call.scope.isEmpty) throw failure
                val usesGson = unit.imports.any { it.nameAsString == "com.google.gson" ||
                    it.nameAsString.startsWith("com.google.gson.") } ||
                    unit.findAll(ClassOrInterfaceType::class.java)
                        .any { it.nameWithScope.startsWith("com.google.gson.") }
                if (!usesGson) throw failure
                if (isProvablyGsonReceiver(call.scope.get(), unit, types)) {
                    knownGson = true
                }
                null
            }
            if (knownGson) continue
            if (owner != null && owner !in setOf("net.minecraft.nbt.Tag","net.minecraft.nbt.StringTag")) continue
            val receiver=call.scope.orElseThrow{IllegalArgumentException("Unqualified tag text read needs an explicit source receiver: $call")}
            used=true
            actions += {call.setName("getAsString");call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyTagStrings"));call.addArgument(receiver)}
        }
        for(reference in unit.findAll(MethodReferenceExpr::class.java).filter{it.identifier=="getAsString"}) {
            val resolved=reference.resolve()
            if (resolved.declaringType().qualifiedName !in setOf("net.minecraft.nbt.Tag","net.minecraft.nbt.StringTag")) continue
            val classified = runCatching { Neo2612Resolution.referenceScopeClassification(reference.scope, types) }.getOrNull()
            require(classified?.isTypeReference == true) {
                "Tag text method reference needs captured-receiver transport: $reference"
            }
            used = true
            actions += {
                reference.replace(StaticJavaParser.parseExpression<MethodReferenceExpr>("$pkg.LegacyTagStrings::tagAsString"))
            }
        }
        return actions
    }

    private fun isGsonType(type: Type): Boolean =
        type is ClassOrInterfaceType && (type.nameAsString in gsonTypeSimpleNames || type.nameWithScope.startsWith("com.google.gson."))

    private fun isProvablyGsonReceiver(expr: Expression, unit: CompilationUnit, types: TypeSolver, depth: Int = 0): Boolean {
        if (depth > 8) return false
        when (expr) {
            is EnclosedExpr -> return isProvablyGsonReceiver(expr.inner, unit, types, depth + 1)
            is CastExpr -> return isGsonType(expr.type)
        }
        val described = runCatching { Neo2612Resolution.type(expr, types).describe() }.getOrNull()
        if (described != null) {
            return described.startsWith("com.google.gson.")
        }
        return when (expr) {
            is ObjectCreationExpr -> expr.type.nameAsString in gsonTypeSimpleNames
            is MethodCallExpr -> when (expr.nameAsString) {
                "getAsJsonObject", "getAsJsonArray", "getAsJsonPrimitive", "getAsJsonNull" ->
                    expr.arguments.size <= 1
                "parseString", "parseReader", "parse" ->
                    expr.scope.orElse(null)?.toString()?.substringAfterLast('.') == "JsonParser"
                "get" -> expr.arguments.size == 1 && expr.scope.isPresent &&
                    isProvablyGsonReceiver(expr.scope.get(), unit, types, depth + 1)
                else -> false
            }
            is NameExpr -> isProvablyGsonName(expr, unit, types, depth)
            else -> false
        }
    }

    private fun isProvablyGsonName(nameExpr: NameExpr, unit: CompilationUnit, types: TypeSolver, depth: Int): Boolean {
        val targetName = nameExpr.nameAsString
        val scope: Node = nameExpr.findAncestor(LambdaExpr::class.java).orElse(null)
            ?: nameExpr.findAncestor(CallableDeclaration::class.java).orElse(null)
            ?: nameExpr.findAncestor(InitializerDeclaration::class.java).orElse(null)
            ?: unit

        val matchingLocal = scope.findAll(VariableDeclarator::class.java)
            .filter { vd ->
                vd.nameAsString == targetName &&
                    !isAncestorOf(vd, nameExpr) &&
                    precedesInSource(vd, nameExpr)
            }
            .lastOrNull()
        if (matchingLocal != null) {
            val declType = matchingLocal.type
            if (isGsonType(declType)) return true
            if (declType is VarType || declType.asString() == "var") {
                val init = matchingLocal.initializer.orElse(null)
                if (init != null) return isProvablyGsonReceiver(init, unit, types, depth + 1)
                val vde = matchingLocal.parentNode.orElse(null) as? VariableDeclarationExpr
                val forEach = vde?.parentNode?.orElse(null) as? ForEachStmt
                if (forEach != null && forEach.variable === vde) {
                    return isProvablyGsonReceiver(forEach.iterable, unit, types, depth + 1)
                }
            }
            return false
        }

        val matchingParam = scope.findAll(Parameter::class.java)
            .lastOrNull { it.nameAsString == targetName }
        if (matchingParam != null) return isGsonType(matchingParam.type)

        val ownerClass = nameExpr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
        val matchingField = ownerClass?.findAll(FieldDeclaration::class.java)
            ?.flatMap { it.variables }
            ?.firstOrNull { it.nameAsString == targetName }
        if (matchingField != null) return isGsonType(matchingField.type)

        return false
    }

    private fun isAncestorOf(potentialAncestor: Node, node: Node): Boolean {
        var cur: Node? = node
        while (cur != null) {
            if (cur === potentialAncestor) return true
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun precedesInSource(before: Node, after: Node): Boolean {
        val r1 = before.range.orElse(null) ?: return true
        val r2 = after.range.orElse(null) ?: return true
        return r1.begin.isBefore(r2.begin)
    }

    fun generated():Map<Path,String> = if(!used)emptyMap() else mapOf(
        project.resolve("src/main/java/${pkg.replace('.','/')}/LegacyTagStrings.java") to requireNotNull(javaClass.getResourceAsStream(
            "/rules/neoforge1211to2612/LegacyTagStrings.java.template")).bufferedReader().use{it.readText()}.replace("@PACKAGE@",pkg))
}
