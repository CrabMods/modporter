package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import java.nio.file.Path
import java.util.IdentityHashMap

/** Preserve the SDK Recipe ABI and source helper methods for explicitly hidden recipes. */
class Neo2612SpecialRecipeContracts(private val project: Path, private val units: List<CompilationUnit>) {
    private val sdk = "net.minecraft.world.item.crafting.Recipe"
    private val projectMethods by lazy { units.flatMap { it.findAll(MethodDeclaration::class.java) } }
    private val sourceNames by lazy { units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.mapNotNull { it.fullyQualifiedName.orElse(null) }.toSet() }

    /**
     * Whether parameter [index] of [method] is never read: each use is a direct argument of a call binding a project method
     * whose matching parameter is itself ignored by its body and by every project override, at most four calls deep, and no
     * nested class could shadow the name. 1.21.1 assembly then answered the same for any registry context, so the 26.1.2
     * one-argument assembly (Recipe#assemble(T), Recipe.java 27) passes none (Create's ProcessingRecipe#assemble returns
     * getResultItem(registryAccess), which reads its rollable results only).
     */
    private fun ignored(method: MethodDeclaration, index: Int, depth: Int, visited: MutableSet<String>): Boolean {
        val key = (method.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse("?")) + "#" +
            method.nameAsString + "@" + method.range.map { it.begin.toString() }.orElse("?") + "/" + index
        if (!visited.add(key)) return true
        val body = method.body.orElse(null) ?: return true
        if (body.findAll(ClassOrInterfaceDeclaration::class.java).isNotEmpty() ||
            body.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent }) return false
        val name = method.getParameter(index).nameAsString
        return body.findAll(NameExpr::class.java).filter { it.nameAsString == name }.all { use ->
            val call = use.parentNode.orElse(null) as? com.github.javaparser.ast.expr.MethodCallExpr ?: return@all false
            val position = call.arguments.indexOfFirst { it === use }.takeIf { it >= 0 } ?: return@all false
            if (depth >= 4) return@all false
            val target = runCatching { call.resolve() }.getOrNull() ?: return@all false
            val owner = runCatching { target.declaringType().qualifiedName }.getOrNull()?.takeIf { it in sourceNames } ?: return@all false
            val declared = runCatching { target.toAst().orElse(null) }.getOrNull() as? MethodDeclaration ?: return@all false
            val overrides = projectMethods.filter { candidate ->
                candidate.nameAsString == target.name && candidate.parameters.size == target.numberOfParams && !candidate.isStatic
            }.mapNotNull { candidate ->
                val type = candidate.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return@mapNotNull null
                val ancestors = runCatching { type.resolve().allAncestors.map { it.qualifiedName } }.getOrNull() ?: return@all false
                candidate.takeIf { owner in ancestors }
            }
            (listOf(declared) + overrides).all { ignored(it, position, depth + 1, visited) }
        }
    }
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private var used = false
    private val bridge by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.recipes.LegacySpecialRecipe" }

    init {
        fun explicitSpecial(type: ClassOrInterfaceDeclaration): Boolean {
            val method = type.getMethodsByName("isSpecial").singleOrNull { it.parameters.isEmpty() } ?: return false
            val returned = (method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
            return returned?.isBooleanLiteralExpr == true && returned.asBooleanLiteralExpr().value
        }
        val sourceTypes = units.flatMap { unit -> unit.findAll(ClassOrInterfaceDeclaration::class.java).map { unit to it } }
        val roots = sourceTypes.filter { (_, type) -> explicitSpecial(type) && type.implementedTypes.any {
            it.nameAsString == "Recipe" && it.resolve().asReferenceType().qualifiedName == sdk
        } }
        val owned = roots.associate { (_, type) -> type.resolve().qualifiedName to type }.toMutableMap()
        var changed = true
        while (changed) {
            changed = false
            for ((_, type) in sourceTypes) {
                if (type.nameAsString in owned.values.map { it.nameAsString } && type.resolve().qualifiedName in owned) continue
                if (type.extendedTypes.none { reference -> reference.nameAsString in owned.values.map { it.nameAsString } &&
                        reference.resolve().asReferenceType().qualifiedName in owned }) continue
                owned[type.resolve().qualifiedName] = type
                changed = true
            }
        }
        for ((unit, type) in sourceTypes.filter { (_, type) -> owned.values.any { it === type } }) {
            val special = type.getMethodsByName("isSpecial").filter { it.parameters.isEmpty() }
            require(special.isEmpty() || explicitSpecial(type)) {
                "Special recipe subtype visibility needs an explicit recipe-book placement contract: ${type.nameAsString}"
            }
            require(type.methods.none { it.nameAsString in setOf("group", "placementInfo", "recipeBookCategory") && it.parameters.isEmpty() }) {
                "Special recipe target metadata collides with a source method: ${type.nameAsString}"
            }
            val ancestor = type.resolve().allAncestors.first { it.qualifiedName == sdk }
            val input = ancestor.typeParametersValues().single().describe()
            val plan = actions.getOrPut(unit) { mutableListOf() }
            for (method in type.methods) {
                if (method.nameAsString == "assemble" && method.parameters.size == 2 &&
                    method.getParameter(0).type.resolve().describe() == input &&
                    method.getParameter(1).type.resolve().describe() == "net.minecraft.core.HolderLookup.Provider" && method.body.isPresent) {
                    val registry = method.getParameter(1).nameAsString
                    require(method.findAll(NameExpr::class.java).none { it.nameAsString == registry } || ignored(method, 1, 0, mutableSetOf())) {
                        "Recipe assembly consumes a registry context that the target API no longer provides: $method"
                    }
                    require(type.getMethodsByName("assemble").none { it.parameters.size == 1 && it.getParameter(0).type.resolve().describe() == input }) {
                        "Special recipe target assembly collides with a source overload: ${type.nameAsString}"
                    }
                    plan += {
                        val target = Neo2612PrintedSource.reparseMethod(method)
                        target.parameters.removeAt(1)
                        // Each use only passes the context to a parameter no project body reads ([ignored]): any value answers alike.
                        target.findAll(NameExpr::class.java).filter { it.nameAsString == registry }.forEach {
                            it.replace(com.github.javaparser.ast.expr.CastExpr(StaticJavaParser.parseType("net.minecraft.core.HolderLookup.Provider"),
                                com.github.javaparser.ast.expr.NullLiteralExpr()))
                        }
                        if (target.annotations.none { it.nameAsString in setOf("Override", "java.lang.Override") }) target.addAnnotation("Override")
                        type.addMember(target)
                    }
                }
                if (method.parameters.isEmpty() && method.nameAsString in setOf("getSerializer", "getType")) {
                    val owner = if (method.nameAsString == "getSerializer") "net.minecraft.world.item.crafting.RecipeSerializer" else "net.minecraft.world.item.crafting.RecipeType"
                    require(method.type.resolve().asReferenceType().qualifiedName == owner) { "Special recipe registry return has an unknown source type: $method" }
                    plan += { method.setType("$owner<? extends $sdk<$input>>") }
                }
            }
        }
        for ((unit, type) in roots) {
            val source = type.implementedTypes.single { it.nameAsString == "Recipe" && it.resolve().asReferenceType().qualifiedName == sdk }
            val input = source.typeArguments.orElseThrow().single().toString()
            actions.getOrPut(unit) { mutableListOf() } += { type.addImplementedType("$bridge<$input>") }
            used = true
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()
    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacySpecialRecipe.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", bridge.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${bridge.replace('.', '/')}.java") to source)
    }
}
