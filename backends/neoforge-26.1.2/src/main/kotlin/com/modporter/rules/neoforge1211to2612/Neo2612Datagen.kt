package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.*

/** Thread target registry lookups through project helpers instead of using global datagen state. */
class Neo2612Datagen {
    private val needsLookup = linkedMapOf<String, String>()
    private val recipeProvider = "net.minecraft.data.recipes.RecipeProvider"
    private var itemModels = false
    private lateinit var sourceTypes: TypeSolver
    private val lookupOwners = setOf("net.minecraft.advancements.critereon.ItemPredicate.Builder", "net.minecraft.world.item.crafting.Ingredient",
        "net.minecraft.data.recipes.ShapedRecipeBuilder", "net.minecraft.data.recipes.ShapelessRecipeBuilder", "net.minecraft.data.recipes.SpecialRecipeBuilder")

    /** Bind the receiver before touching arguments: unrelated List.of(patternVariable) is not a datagen call. */
    private fun mayBelongTo(call: MethodCallExpr, owners: Set<String>): Boolean {
        val scope = call.scope.orElse(null) ?: return true
        val declaration = runCatching {
            val context = JavaParserFactory.getContext(scope, sourceTypes)
            if (scope.isNameExpr) {
                val value = context.solveSymbol(scope.asNameExpr().nameAsString)
                if (value.isSolved) {
                    val type = value.correspondingDeclaration.type
                    if (!type.isReferenceType) return false
                    type.asReferenceType().typeDeclaration.orElse(null)
                } else {
                    val type = context.solveType(scope.toString())
                    if (type.isSolved && type.correspondingDeclaration.isReferenceType) type.correspondingDeclaration.asReferenceType() else null
                }
            } else {
                val type = context.solveType(scope.toString())
                if (type.isSolved && type.correspondingDeclaration.isReferenceType) type.correspondingDeclaration.asReferenceType()
                else scope.calculateResolvedType().takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
            }
        }.getOrNull() ?: return true // Unknown owners retain the normal fail-closed source binding below.
        return declaration.qualifiedName in owners || runCatching { declaration.allAncestors.any { it.qualifiedName in owners } }.getOrDefault(true)
    }

    fun modId(project: Path): String {
        val properties = Properties().apply { project.resolve("gradle.properties").inputStream().use { load(it) } }
        val id = properties.getProperty("mod_id") ?: properties.getProperty("modid")
        require(id != null && id.matches(Regex("[a-z][a-z0-9_]{1,63}"))) { "Datagen adapter needs a literal mod_id" }
        return id
    }

    private fun provider(method: MethodDeclaration): Boolean = !method.isStatic &&
        method.resolve().declaringType().allAncestors.any { it.qualifiedName == recipeProvider }

    private fun lookup(method: MethodDeclaration): String = needsLookup[method.resolve().qualifiedSignature]
        ?: if (provider(method)) "this.items" else throw IllegalArgumentException("Datagen lookup has no source transport: $method")

    fun prepare(project: Path, parser: JavaParser, types: TypeSolver) {
        sourceTypes = types
        val java = project.resolve("src/main/java")
        if (!java.isDirectory()) return
        val units = Files.walk(java).use { paths -> paths.filter { it.isRegularFile() && it.extension == "java" }.sorted()
            .map { parser.parse(it).result.orElseThrow() }.toList() }
        fun mark(method: MethodDeclaration): Boolean {
            if (provider(method)) return false
            val signature = method.resolve().qualifiedSignature
            if (signature in needsLookup) return false
            val names = method.parameters.map { it.nameAsString }.toSet() + method.findAll(NameExpr::class.java).map { it.nameAsString }
            var name = "modporterItems"
            var suffix = 0
            while (name in names) name = "modporterItems${++suffix}"
            needsLookup[signature] = name
            return true
        }
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in setOf("of", "shaped", "shapeless")) continue
            if (!mayBelongTo(call, lookupOwners)) continue
            val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            val owner = call.resolve().declaringType().qualifiedName
            val requires = owner == "net.minecraft.advancements.critereon.ItemPredicate.Builder" && call.nameAsString == "of" ||
                owner in setOf("net.minecraft.data.recipes.ShapedRecipeBuilder", "net.minecraft.data.recipes.ShapelessRecipeBuilder") ||
                owner == "net.minecraft.world.item.crafting.Ingredient" && call.arguments.size == 1 &&
                    call.getArgument(0).calculateResolvedType().describe().startsWith("net.minecraft.tags.TagKey<")
            if (requires) mark(method)
        }
        var changed: Boolean
        do {
            changed = false
            if (needsLookup.isEmpty()) break
            val names = needsLookup.keys.map { it.substringBefore('(').substringAfterLast('.') }.toSet()
            val owners = needsLookup.keys.map { it.substringBefore('(').substringBeforeLast('.') }.toSet()
            for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in names }) {
                if (!mayBelongTo(call, owners)) continue
                if (call.resolve().qualifiedSignature !in needsLookup) continue
                val parent = call.findAncestor(MethodDeclaration::class.java).orElseThrow {
                    IllegalArgumentException("Datagen lookup reaches a constructor or field initializer: $call")
                }
                changed = mark(parent) || changed
            }
        } while (changed)
        for (unit in units) for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (reference.identifier in needsLookup.keys.map { it.substringBefore('(').substringAfterLast('.') }) {
                throw IllegalArgumentException("Datagen helper method reference requires explicit lookup capture: $reference")
            }
        }
    }

    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        if (unit.imports.any { it.nameAsString.startsWith("net.neoforged.neoforge.client.model.generators") }) itemModels = true
        val requiredNames = needsLookup.keys.map { it.substringBefore('(').substringAfterLast('.') }.toSet()
        val owners = lookupOwners + needsLookup.keys.map { it.substringBefore('(').substringBeforeLast('.') }
        for (method in unit.findAll(MethodDeclaration::class.java).filter { it.nameAsString in requiredNames }) {
            needsLookup[method.resolve().qualifiedSignature]?.let { name ->
                actions += { method.parameters.add(0, Parameter(StaticJavaParser.parseType("net.minecraft.core.HolderGetter<net.minecraft.world.item.Item>"), name)) }
            }
        }
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.extendedTypes.none { it.resolve().asReferenceType().qualifiedName == recipeProvider }) continue
            require(type.typeParameters.isEmpty() && type.methods.none { it.nameAsString in setOf("modporterRunner", "getName") }) {
                "Recipe provider has a custom runner identity contract: ${type.nameAsString}"
            }
            for (constructor in type.constructors) {
                val parameters = constructor.parameters.map { it.type.resolve().describe() }
                require(parameters == listOf("net.minecraft.data.PackOutput", "java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider>") &&
                    constructor.body.statements.size == 1 && constructor.body.getStatement(0) is ExplicitConstructorInvocationStmt) {
                    "Recipe provider constructor has state requiring deferred initialization: $constructor"
                }
                val invocation = constructor.body.getStatement(0) as ExplicitConstructorInvocationStmt
                require(!invocation.isThis && invocation.arguments.size == 2)
                actions += {
                    constructor.getParameter(0).setType("net.minecraft.core.HolderLookup.Provider").setName("modporterRegistries")
                    constructor.getParameter(1).setType("net.minecraft.data.recipes.RecipeOutput").setName("modporterRecipeOutput")
                    invocation.setArguments(com.github.javaparser.ast.NodeList(NameExpr("modporterRegistries"), NameExpr("modporterRecipeOutput")))
                }
            }
            for (method in type.methods.filter { it.nameAsString == "buildRecipes" && it.parameters.size == 1 }) {
                require(method.getParameter(0).type.resolve().describe() == "net.minecraft.data.recipes.RecipeOutput")
                val output = method.getParameter(0).nameAsString
                actions += {
                    method.parameters.clear()
                    method.body.orElseThrow().statements.addFirst(StaticJavaParser.parseStatement("net.minecraft.data.recipes.RecipeOutput $output = this.output;"))
                }
            }
            actions += { type.addMember(StaticJavaParser.parseMethodDeclaration("""
                public static net.minecraft.data.DataProvider modporterRunner(net.minecraft.data.PackOutput output,
                        java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> registries) {
                    return new net.minecraft.data.recipes.RecipeProvider.Runner(output, registries) {
                        @Override protected net.minecraft.data.recipes.RecipeProvider createRecipeProvider(net.minecraft.core.HolderLookup.Provider lookup,
                                net.minecraft.data.recipes.RecipeOutput recipes) { return new ${type.nameAsString}(lookup, recipes); }
                        @Override public String getName() { return "Recipes"; }
                    };
                }
            """.trimIndent())) }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            // Establish type ownership without inferring unrelated constructor
            // arguments (notably nested wildcard lambdas in ordinary item code).
            val declaration = creation.type.resolve().asReferenceType().typeDeclaration.orElseThrow()
            if (declaration.allAncestors.none { it.qualifiedName == recipeProvider }) continue
            val parent = creation.parentNode.orElse(null) as? MethodCallExpr
            require(parent != null && parent.nameAsString == "addProvider" && parent.resolve().declaringType().qualifiedName == "net.minecraft.data.DataGenerator") {
                "Recipe provider construction escapes its DataProvider registration: $creation"
            }
            val qualified = declaration.qualifiedName
            actions += {
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(qualified), "modporterRunner")
                creation.arguments.forEach { replacement.addArgument(it.clone()) }
                creation.replace(replacement)
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString in setOf("includeServer", "includeClient") && call.arguments.isEmpty()) {
                if (call.resolve().declaringType().qualifiedName == "net.neoforged.neoforge.data.event.GatherDataEvent") {
                    val build = listOf("build.gradle", "build.gradle.kts").map { project.resolve(it) }.filter { it.exists() }.joinToString("\n") { it.readText() }
                    require(Regex("""["']--all["']""").containsMatchIn(build) && call.scope.orElse(null) is NameExpr) {
                        "GatherDataEvent mode needs a source-bound client/server run configuration: $call"
                    }
                    actions += { call.replace(BooleanLiteralExpr(true)) }
                }
                continue
            }
            if (call.nameAsString !in requiredNames && call.nameAsString !in setOf("of", "shaped", "shapeless", "special")) continue
            if (!mayBelongTo(call, owners)) continue
            val parent = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            val resolved = call.resolve()
            val owner = resolved.declaringType().qualifiedName
            if (resolved.qualifiedSignature in needsLookup) {
                val registry = lookup(parent)
                actions += { call.arguments.addFirst(StaticJavaParser.parseExpression(registry)) }
            }
            if (owner == "net.minecraft.advancements.critereon.ItemPredicate.Builder" && call.nameAsString == "of" ||
                owner in setOf("net.minecraft.data.recipes.ShapedRecipeBuilder", "net.minecraft.data.recipes.ShapelessRecipeBuilder") && call.nameAsString in setOf("shaped", "shapeless")) {
                val registry = lookup(parent)
                actions += { call.arguments.addFirst(StaticJavaParser.parseExpression(registry)) }
            }
            if (owner == "net.minecraft.world.item.crafting.Ingredient" && call.nameAsString == "of" && call.arguments.size == 1 &&
                call.getArgument(0).calculateResolvedType().describe().startsWith("net.minecraft.tags.TagKey<")) {
                val registry = lookup(parent)
                actions += {
                    val holderSet = MethodCallExpr(StaticJavaParser.parseExpression(registry), "getOrThrow").addArgument(call.getArgument(0).clone())
                    call.setArgument(0, holderSet)
                }
            }
            if (owner == "net.minecraft.data.recipes.SpecialRecipeBuilder" && call.nameAsString == "special" && call.arguments.size == 1) {
                val factory = call.getArgument(0)
                require(factory.isNameExpr && parent.findAll(AssignExpr::class.java).none { it.target.toString() == factory.toString() }) {
                    "Special recipe factory requires single-evaluation supplier capture: $call"
                }
                actions += { call.setArgument(0, StaticJavaParser.parseExpression("() -> ${factory.clone()}.apply(net.minecraft.world.item.crafting.CraftingBookCategory.MISC)")) }
            }
        }
        return actions
    }

    fun generated(project: Path, visuals: Neo2612ItemVisuals?): Map<Path, String> {
        if (!itemModels) return emptyMap()
        val id = modId(project)
        val pkg = "com.modporter.generated.$id.v2612.datagen"
        val values = visuals?.properties.orEmpty().joinToString(", ") { "\"$it\"" }
        return listOf("LegacyItemModelProvider", "ModelFile").associate { type ->
            val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$type.java.template"))
                .bufferedReader().use { it.readText() }
                .replace("@PACKAGE@", pkg).replace("@PROPERTIES@", values).replace("@COLORS@", (visuals?.hasColors == true).toString())
            project.resolve("src/main/java/${pkg.replace('.', '/')}/$type.java") to template
        }
    }
}
