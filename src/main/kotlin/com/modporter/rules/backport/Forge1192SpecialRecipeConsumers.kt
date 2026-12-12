package com.modporter.rules.backport

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path

/**
 * A local SimpleCraftingRecipeSerializer can also be the input of a different
 * Java file. Lowering the declaration alone strands the old provider signature.
 * Never infer the binding merely from a serializer spelling in the consumer.
 */
internal object Forge1192SpecialRecipeConsumers {
    private const val dataBuilder = "net.minecraft.data.recipes.SpecialRecipeBuilder"
    private const val factory = "net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer"
    private const val targetFactory = "net.minecraft.world.item.crafting.SimpleRecipeSerializer"
    private const val recipeType = "net.minecraft.world.item.crafting.RecipeSerializer"
    private const val forge = "net.minecraftforge.registries.ForgeRegistries"
    private const val register = "net.minecraftforge.registries.RegisterEvent"
    private val observed = setOf("category", "assemble", "getResultItem")

    fun closedCallbacks(type: ClassOrInterfaceDeclaration): Boolean =
        type.methods.none { it.nameAsString in setOf("category", "isSpecial", "showNotification", "getResultItem") } &&
            type.findAll(MethodCallExpr::class.java).none { it.nameAsString in observed } &&
            type.findAll(MethodReferenceExpr::class.java).none { it.identifier in observed }

    fun plan(root: Path, files: Map<Path, String>, file: Path, unit: CompilationUnit,
             type: ClassOrInterfaceDeclaration, field: VariableDeclarator): Map<Path, String>? {
        val name = type.nameAsString
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return null
        val owner = "$pkg.$name"
        val id = field.nameAsString
        val declaration = type.fields.singleOrNull { it.variables.singleOrNull() === field } ?: return null
        if (!declaration.isStatic || !declaration.isFinal) return null
        val reads = type.findAll(NameExpr::class.java).filter { it.nameAsString == id }
        val getter = type.getMethodsByName("getSerializer")
        if (getter.isNotEmpty() || reads.isNotEmpty()) {
            val accessor = getter.singleOrNull() ?: return null
            val ret = accessor.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return null
            if (accessor.isStatic || accessor.parameters.isNotEmpty() || accessor.type.asString() != "RecipeSerializer<?>" ||
                unit.imports.count { !it.isAsterisk && !it.isStatic && it.nameAsString == recipeType } != 1 ||
                reads.size != 1 || ret.expression.orElse(null) !== reads.single()) return null
        }
        if (type.findAll(FieldAccessExpr::class.java).any { it.nameAsString == id }) return null

        val java = root.resolve("src/main/java")
        var provider: Path? = null
        var registration: Path? = null
        for ((path, text) in files) {
            if (file == path) continue
            if ("\\u" in text) return null
            val possibleWriter = "SimpleCraftingRecipeSerializer" in text && "SpecialRecipeBuilder" in text
            if (name !in text && !possibleWriter) continue
            val other = runCatching { StaticJavaParser.parse(text) }.getOrNull() ?: return null
            val uses = other.findAll(com.github.javaparser.ast.expr.SimpleName::class.java)
                .filter { it.identifier == name }
            if (uses.isEmpty() && other.imports.none { it.nameAsString == owner || it.nameAsString.startsWith("$owner.") }) {
                if (possibleWriter && other.imports.any { it.nameAsString == factory } &&
                    other.imports.any { it.nameAsString == dataBuilder }) return null
                continue
            }
            val ref = soleField(other, owner, id) ?: return null
            if (isRegistration(other, ref)) {
                if (registration != null || possibleWriter) return null
                registration = path
                continue
            }
            if (provider != null || other.imports.none { it.nameAsString == dataBuilder }) return null
            provider = path
        }
        if (provider == null) return emptyMap()
        if (registration != null && getter.isNotEmpty() && "ShapedRecipeBuilder" in files.getValue(provider)) {
            if (file != java.resolve(owner.replace('.', '/') + ".java")) return null
            return runCatching {
                Forge1192MixedRecipeData.plan(root, files, provider, registration, owner, id)
            }.getOrNull()
        }
        if (getter.isEmpty() || files.size != (if (registration == null) 3 else 4) || file != java.resolve(owner.replace('.', '/') + ".java") ||
            type.isPublic || !type.isFinal || !Forge1192SpecialRecipeData.closedRoot(root)) return null
        val pair = files.filterKeys { it != file && it != registration }
        val edge = Forge1192RecipeProviderEdge.close(java, pair, setOf(dataBuilder, factory), owner,
            privateHelper = true) ?: return null
        val (leaf, callback, consumer) = edge
        if (leaf.file != provider || leaf.fqn == owner || name in setOf("RecipeProvider", "SpecialRecipeBuilder",
                "Consumer", "SimpleCraftingRecipeSerializer", "SimpleRecipeSerializer", "FinishedRecipe")) return null
        val ref = soleField(leaf.unit, owner, id) ?: return null
        val helper = leaf.type.methods.singleOrNull { it !== callback } ?: return null
        if (!helper.isPrivate || !helper.type.isVoidType || helper.annotations.isNotEmpty() ||
            helper.nameAsString in setOf("modporterSpecial", "buildCraftingRecipes", "buildRecipes") ||
            helper.typeParameters.isNotEmpty() || helper.thrownExceptions.isNotEmpty() ||
            helper.parameters.map { it.type.asString() } != listOf("Consumer<FinishedRecipe>", "SimpleCraftingRecipeSerializer<?>") ||
            helper.parameters.any { it.isVarArgs || it.annotations.isNotEmpty() }) return null
        val call = soleCall(callback) ?: return null
        if (call.scope.isPresent || call.typeArguments.isPresent || call.nameAsString != helper.nameAsString ||
            call.arguments.size != 2 || call.arguments[1] !== ref ||
            (call.arguments[0] as? NameExpr)?.nameAsString != consumer.nameAsString) return null
        val save = soleCall(helper) ?: return null
        if (save.nameAsString != "save" || save.typeArguments.isPresent || save.arguments.size != 2) return null
        val output = save.arguments[0] as? NameExpr ?: return null
        val key = save.arguments[1] as? StringLiteralExpr ?: return null
        if (output.nameAsString != helper.parameters[0].nameAsString ||
            !Forge1192SpecialRecipeData.acceptedId(key.value)) return null
        val start = save.scope.orElse(null) as? MethodCallExpr ?: return null
        if (start.nameAsString != "special" || start.typeArguments.isPresent ||
            (start.scope.orElse(null) as? NameExpr)?.nameAsString != "SpecialRecipeBuilder" ||
            (start.arguments.singleOrNull() as? NameExpr)?.nameAsString != helper.parameters[1].nameAsString) return null
        val edits = listOf<Pair<Node, String>>(
            leaf.unit.imports.single { it.nameAsString == factory }.name to targetFactory,
            helper.parameters[1].type.asClassOrInterfaceType().name to "SimpleRecipeSerializer",
            callback.annotations.single() to Forge1192SpecialRecipeData.adapter(leaf.text, qualifySerializer = true),
            output to "modporterSpecial($output)")
        return Forge1192RecipeProviderEdge.emit(java, edge, leaf, edits)
    }

    private fun soleCall(method: MethodDeclaration): MethodCallExpr? {
        val statement = method.body.orElse(null)?.statements?.singleOrNull() as? ExpressionStmt ?: return null
        return statement.expression as? MethodCallExpr
    }

    fun soleField(unit: CompilationUnit, owner: String, id: String): FieldAccessExpr? {
        val name = owner.substringAfterLast('.')
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return null
        if (unit.imports.any { it.isAsterisk || it.isStatic }) return null
        val imports = unit.imports.filter { it.name.identifier == name }
        if (imports.isEmpty()) {
            if (pkg != owner.substringBeforeLast('.')) return null
        } else if (imports.singleOrNull()?.nameAsString != owner) return null
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == name } ||
            unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == name } ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString == name } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString == name } ||
            unit.findAll(FieldAccessExpr::class.java).any { it.nameAsString == name }) return null
        val receiver = unit.findAll(NameExpr::class.java).singleOrNull { it.nameAsString == name } ?: return null
        val read = receiver.parentNode.orElse(null) as? FieldAccessExpr ?: return null
        return read.takeIf { it.scope === receiver && it.nameAsString == id }
    }

    private fun isRegistration(unit: CompilationUnit, field: FieldAccessExpr): Boolean {
        val inner = field.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (inner.nameAsString != "register" || inner.arguments.size != 2 || inner.arguments[1] !== field ||
            !inner.arguments[0].isStringLiteralExpr || inner.typeArguments.isPresent) return false
        val helper = inner.findAncestor(LambdaExpr::class.java).orElse(null) ?: return false
        val outer = helper.parentNode.orElse(null) as? MethodCallExpr ?: return false
        val event = outer.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val parameter = event.parameters.singleOrNull() ?: return false
        val lambda = helper.parameters.singleOrNull() ?: return false
        val reserved = setOf("RegisterEvent", "ForgeRegistries")
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in reserved } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString in reserved } ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString in reserved } ||
            listOf(forge, register).any { f -> unit.imports.singleOrNull { it.name.identifier == f.substringAfterLast('.') }?.nameAsString != f } ||
            parameter.typeAsString != "RegisterEvent" || !lambda.type.isUnknownType ||
            (outer.scope.orElse(null) as? NameExpr)?.nameAsString != parameter.nameAsString ||
            (inner.scope.orElse(null) as? NameExpr)?.nameAsString != lambda.nameAsString ||
            outer.nameAsString != "register" || outer.typeArguments.isPresent || outer.arguments.size != 2 ||
            outer.arguments[1] !== helper || outer.arguments[0].toString() != "ForgeRegistries.Keys.RECIPE_SERIALIZERS") return false
        val statement = if (helper.body.isBlockStmt) helper.body.asBlockStmt().statements.singleOrNull() else helper.body
        return (statement as? ExpressionStmt)?.expression === inner && soleCall(event) === outer
    }
}
