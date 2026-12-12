package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/** Tag#getAsString was raw string data for StringTag, otherwise the old compact SNBT visitor. */
internal class Neo2612NbtStrings(private val project:Path) {
    private var used=false
    private val pkg get()="com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.nbt"
    fun plan(unit:CompilationUnit,types:TypeSolver):List<()->Unit> {
        val actions=mutableListOf<()->Unit>()
        for(call in unit.findAll(MethodCallExpr::class.java)) {
            if(call.nameAsString!="getAsString"||call.arguments.isNotEmpty())continue
            val owner = try {
                Neo2612Resolution.method(call,types).declaringType().qualifiedName
            } catch (failure: RuntimeException) {
                // Implicit lambda / var receivers can defeat JavaParser. Only a typed Tag or
                // JsonElement can compile against the two overloads in the generated adapter.
                if (call.scope.isEmpty) throw failure
                val usesGson = unit.imports.any { it.nameAsString == "com.google.gson" ||
                    it.nameAsString.startsWith("com.google.gson.") } ||
                    unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java)
                        .any { it.nameWithScope.startsWith("com.google.gson.") }
                if (!usesGson) throw failure
                null
            }
            if (owner != null && owner !in setOf("net.minecraft.nbt.Tag","net.minecraft.nbt.StringTag")) continue
            val receiver=call.scope.orElseThrow{IllegalArgumentException("Unqualified tag text read needs an explicit source receiver: $call")}
            used=true
            actions += {call.setName("getAsString");call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyTagStrings"));call.addArgument(receiver)}
        }
        for(reference in unit.findAll(MethodReferenceExpr::class.java).filter{it.identifier=="getAsString"}) {
            val resolved=reference.resolve()
            require(resolved.declaringType().qualifiedName !in setOf("net.minecraft.nbt.Tag","net.minecraft.nbt.StringTag")) {
                "Tag text method reference needs captured-receiver transport: $reference"
            }
        }
        return actions
    }
    fun generated():Map<Path,String> = if(!used)emptyMap() else mapOf(
        project.resolve("src/main/java/${pkg.replace('.','/')}/LegacyTagStrings.java") to requireNotNull(javaClass.getResourceAsStream(
            "/rules/neoforge1211to2612/LegacyTagStrings.java.template")).bufferedReader().use{it.readText()}.replace("@PACKAGE@",pkg))
}
