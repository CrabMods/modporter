package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/**
 * RandomizableContainer's 1.21.1 compound methods, not the new ValueInput defaults: an absent/wrong-typed table
 * leaves existing state untouched; only a LongTag is a seed. The new loader clears state and accepts other numbers.
 * Source RandomizableContainer.java sha256: 1491e695bbc27914168ac7dc136fff8791352915618be5ed076b63688a601475.
 */
internal class Neo2612LootTables(private val project: Path, private val units: List<CompilationUnit>, private val types: TypeSolver) {
    private val owner = "net.minecraft.world.RandomizableContainer"
    private val tag = "net.minecraft.nbt.CompoundTag"
    private val names = setOf("tryLoadLootTable", "trySaveLootTable")
    private val pkg get() = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.storage"
    private var used = false
    private var checked = false
    private fun sourceMethod(method: com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration) =
        method.name in names && method.numberOfParams == 1 && method.getParam(0).type.describe() == tag &&
            (method.declaringType().qualifiedName == owner || method.declaringType().allAncestors.any { it.qualifiedName == owner })

    private fun overrides() {
        if (checked) return
        checked = true
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString !in names || method.parameters.size != 1 || method.isStatic) continue
            require(!sourceMethod(method.resolve())) { "Source loot-table override needs a virtual compound hook transport: $method" }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in names || call.arguments.size != 1) continue
            val method = Neo2612Resolution.method(call, types)
            if (!sourceMethod(method)) continue
            overrides()
            require(method.declaringType().qualifiedName == owner) { "Loot-table call does not bind the source default body: $call" }
            val scope = call.scope.orElse(null)
            val receiver = when (scope) {
                null, is SuperExpr -> {
                    require(scope !is SuperExpr || scope.typeName.isEmpty) { "Qualified super loot-table call needs its enclosing receiver: $call" }
                    require(generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .takeWhile { it !is ClassOrInterfaceDeclaration }.none { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) {
                        "Implicit outer loot-table call inside an anonymous class needs a qualified receiver: $call"
                    }
                    val enclosing = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow().resolve()
                    require(enclosing.qualifiedName == owner || enclosing.allAncestors.any { it.qualifiedName == owner }) {
                        "Implicit outer loot-table call needs a qualified receiver: $call"
                    }
                    ThisExpr()
                }
                else -> scope
            }
            used = true
            actions += { call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyLootTables")); call.arguments.addFirst(receiver) }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (reference.identifier !in names) continue
            require(!sourceMethod(reference.resolve())) { "Loot-table method reference needs captured-receiver transport: $reference" }
        }
        return actions
    }

    fun generated(): Map<Path, String> = if (!used) emptyMap() else mapOf(
        project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyLootTables.java") to requireNotNull(javaClass.getResourceAsStream(
            "/rules/neoforge1211to2612/LegacyLootTables.java.template")).bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg))
}
