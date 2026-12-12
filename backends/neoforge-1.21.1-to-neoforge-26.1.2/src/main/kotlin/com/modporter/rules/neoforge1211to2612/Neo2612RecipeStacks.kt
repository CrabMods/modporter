package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import kotlinx.serialization.json.*
import java.nio.file.Path

/** Source recipe serializers may decode mutable result stacks before native default components are bound. */
internal class Neo2612RecipeStacks(private val project: Path, units: List<CompilationUnit>, private val types: TypeSolver,
                                  private val mixins: Neo2612GeneratedMixins) {
    private val serializerTypes = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.mapNotNull { type ->
        val contract = runCatching {
            type.resolve().allAncestors.singleOrNull { it.qualifiedName == "net.minecraft.world.item.crafting.RecipeSerializer" }
        }.getOrNull() ?: return@mapNotNull null
        val recipe = runCatching { contract.typeParametersValues().singleOrNull()?.asReferenceType()?.qualifiedName }.getOrNull()
        type to recipe
    }
    private val serializers = serializerTypes.mapTo(hashSetOf()) { it.first }
    private val serializedRecipes = serializerTypes.mapNotNullTo(hashSetOf()) { it.second }
    private var used = false
    private val installed = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>())
    private val pkg = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.recipes"
    private val helper = "$pkg.LegacyRecipeStacks"
    private val codecMethods = setOf(
        "decode", "parse", "encode", "encodeStart",
        "fieldOf", "optionalFieldOf", "lenientOptionalFieldOf",
        "listOf", "xmap", "flatXmap", "comapFlatMap", "validate"
    )
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val callScopes = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Expression, Boolean>())
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in codecMethods }) {
            val serializer = codecOwner(call) ?: continue
            val field = call.scope.orElse(null) ?: continue
            val resolved = runCatching {
                when (field) {
                    is FieldAccessExpr -> Neo2612Resolution.field(field, types)
                    is NameExpr -> field.resolve()
                    else -> null
                }
            }.getOrNull() ?: continue
            if (!resolved.isField || resolved.asField().declaringType().qualifiedName != "net.minecraft.world.item.ItemStack" || resolved.name != "CODEC") continue
            require(field is NameExpr || field.toString() in setOf("ItemStack.CODEC", "net.minecraft.world.item.ItemStack.CODEC")) {
                "Recipe ItemStack codec qualifier needs evaluation-preserving transport: $field"
            }
            callScopes.add(field)
            use()
            require(!serializer.isInterface) { "Recipe stack codec needs a concrete source serializer initializer: ${serializer.nameAsString}" }
            if (installed.add(serializer)) actions += { serializer.addStaticInitializer().addStatement(StaticJavaParser.parseStatement("$helper.install();")) }
            actions += { call.setScope(StaticJavaParser.parseExpression("$helper.CODEC")) }
        }
        for (field in unit.findAll(FieldAccessExpr::class.java)) {
            if (field in callScopes) continue
            val serializer = codecOwner(field) ?: continue
            if ((field.parentNode.orElse(null) as? MethodCallExpr)?.scope?.orElse(null) === field) continue
            val resolved = runCatching { Neo2612Resolution.field(field, types) }.getOrNull() ?: continue
            if (!resolved.isField || resolved.asField().declaringType().qualifiedName != "net.minecraft.world.item.ItemStack" || resolved.name != "CODEC") continue
            require(field.toString() in setOf("ItemStack.CODEC", "net.minecraft.world.item.ItemStack.CODEC")) {
                "Recipe ItemStack codec qualifier needs evaluation-preserving transport: $field"
            }
            use()
            require(!serializer.isInterface) { "Recipe stack codec needs a concrete source serializer initializer: ${serializer.nameAsString}" }
            if (installed.add(serializer)) actions += { serializer.addStaticInitializer().addStatement(StaticJavaParser.parseStatement("$helper.install();")) }
            actions += { field.replace(StaticJavaParser.parseExpression("$helper.CODEC")) }
        }
        return actions
    }
    private fun codecOwner(expression: Expression): ClassOrInterfaceDeclaration? {
        expression.ancestorClasses().firstOrNull { it in serializers }?.let { return it }
        val variable = expression.findAncestor(VariableDeclarator::class.java).orElse(null) ?: return null
        val declaration = variable.parentNode.orElse(null) as? FieldDeclaration ?: return null
        if (!declaration.isStatic || !declaration.isFinal) return null
        val owner = declaration.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        if (owner.fullyQualifiedName.orElse(null) !in serializedRecipes) return null
        val type = runCatching { variable.type.resolve().asReferenceType().qualifiedName }.getOrNull()
        return owner.takeIf {
            type in setOf("com.mojang.serialization.Codec", "com.mojang.serialization.MapCodec",
                "net.minecraft.network.codec.StreamCodec")
        }
    }

    private fun com.github.javaparser.ast.Node.ancestorClasses(): Sequence<ClassOrInterfaceDeclaration> = generateSequence(parentNode.orElse(null)) { it.parentNode.orElse(null) }
        .filterIsInstance<ClassOrInterfaceDeclaration>()
    private fun use() {
        if (used) return
        used = true
        val hooks = Json.parseToJsonElement(resource("recipe-stack-hooks.json")).jsonObject
        for ((name, value) in hooks) {
            val contract = value.jsonObject
            mixins.register(project, Neo2612GeneratedMixins.Mixin(name,
                expand(resource("$name.java.template"), "@PACKAGE@", helper, mixins.packageName(project)),
                contract.getValue("target").jsonPrimitive.content, contract.getValue("source").jsonPrimitive.content,
                contract.getValue("sha256").jsonPrimitive.content, family = "recipe stack binding fence"))
        }
    }
    fun generated(): Map<Path, String> = if (!used) emptyMap() else mapOf(
        project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyRecipeStacks.java") to supportSource(project))

    companion object {
        private fun resource(name: String) = requireNotNull(Neo2612RecipeStacks::class.java.getResourceAsStream("/rules/neoforge1211to2612/$name"))
            .bufferedReader().use { it.readText() }
        private fun expand(text: String, pkg: String, helper: String, mixins: String) = text.replace("@PACKAGE@", pkg)
            .replace("@CONSTRUCTOR@", "$mixins.LegacyRecipeStackConstructor").replace("@MAP_ACCESS@", "$mixins.LegacyRecipeComponentMapAccess").replace("@HELPER@", helper)
        fun supportSource(project: Path): String {
            val pkg = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.recipes"
            return expand(resource("LegacyRecipeStacks.java.template"), pkg, "$pkg.LegacyRecipeStacks", Neo2612GeneratedMixins().packageName(project))
        }
    }
}
