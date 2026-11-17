package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import java.nio.file.Path
import java.util.IdentityHashMap

/** Preserve the SDK Recipe ABI and source helper methods for explicitly hidden recipes. */
class Neo2612SpecialRecipeContracts(private val project: Path, units: List<CompilationUnit>) {
    private val sdk = "net.minecraft.world.item.crafting.Recipe"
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
                    require(method.findAll(NameExpr::class.java).none { it.nameAsString == registry }) {
                        "Recipe assembly consumes a registry context that the target API no longer provides: $method"
                    }
                    require(type.getMethodsByName("assemble").none { it.parameters.size == 1 && it.getParameter(0).type.resolve().describe() == input }) {
                        "Special recipe target assembly collides with a source overload: ${type.nameAsString}"
                    }
                    plan += {
                        val target = StaticJavaParser.parseMethodDeclaration(method.toString())
                        target.parameters.removeAt(1)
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
