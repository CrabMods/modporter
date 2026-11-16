package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.*

/** Keep special recipe metadata and custom assembly while adapting the target serializer record. */
class Neo2612Recipes {
    private var helper: String? = null
    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.extendedTypes.none { it.resolve().asReferenceType().qualifiedName == "net.minecraft.world.item.crafting.CustomRecipe" }) continue
            require(type.methods.none { it.nameAsString == "isSpecial" }) { "Custom recipe visibility override needs a target recipe-book placement contract: ${type.nameAsString}" }
            var category = "modporterRecipeCategory"
            var suffix = 0
            while (type.fields.any { it.variables.any { variable -> variable.nameAsString == category } }) category = "modporterRecipeCategory${++suffix}"
            val name = category
            for (constructor in type.constructors) {
                val invocation = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                    ?: throw IllegalArgumentException("Custom recipe constructor has no source category invocation: $constructor")
                if (invocation.isThis) continue
                require(invocation.arguments.size == 1)
                actions += {
                    val value = invocation.getArgument(0).clone()
                    invocation.arguments.clear()
                    constructor.body.statements.add(1, StaticJavaParser.parseStatement("this.$name = $value;"))
                }
            }
            require(type.constructors.isNotEmpty())
            actions += {
                type.addField("net.minecraft.world.item.crafting.CraftingBookCategory", name, Modifier.Keyword.PRIVATE, Modifier.Keyword.FINAL)
                if (type.methods.none { it.nameAsString == "category" && it.parameters.isEmpty() }) {
                    type.addMember(StaticJavaParser.parseMethodDeclaration("@Override public net.minecraft.world.item.crafting.CraftingBookCategory category() { return this.$name; }"))
                }
            }
            type.findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null) is SuperExpr && it.nameAsString == "category" && it.arguments.isEmpty() }
                .forEach { call ->
                    require(call.resolve().declaringType().qualifiedName == "net.minecraft.world.item.crafting.CustomRecipe")
                    actions += { call.replace(StaticJavaParser.parseExpression("this.$name")) }
                }
            for (method in type.methods) {
                if (method.nameAsString == "assemble" && method.parameters.size == 2 &&
                    method.getParameter(1).type.resolve().describe() == "net.minecraft.core.HolderLookup.Provider") {
                    val registry = method.getParameter(1).nameAsString
                    require(method.findAll(NameExpr::class.java).none { it.nameAsString == registry }) {
                        "Recipe assembly consumes a registry context that the target API no longer provides: $method"
                    }
                    actions += {
                        val target = StaticJavaParser.parseMethodDeclaration(method.toString())
                        target.parameters.removeAt(1)
                        if (target.annotations.none { it.nameAsString == "Override" }) target.addAnnotation("Override")
                        method.annotations.removeIf { it.nameAsString == "Override" }
                        method.setBody(StaticJavaParser.parseBlock("{ return assemble(${method.getParameter(0).nameAsString}); }"))
                        type.addMember(target)
                    }
                }
                if (method.nameAsString == "canCraftInDimensions" && method.parameters.size == 2) {
                    // In 1.21.1 this is a recipe-book fit predicate, not part of matching.
                    // CustomRecipe is special in both versions and has no book placement.
                    actions += { method.annotations.removeIf { it.nameAsString == "Override" } }
                }
                if (method.nameAsString == "getSerializer" && method.parameters.isEmpty()) {
                    actions += { method.setType("net.minecraft.world.item.crafting.RecipeSerializer<? extends net.minecraft.world.item.crafting.CustomRecipe>") }
                }
            }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == "SimpleCraftingRecipeSerializer" }) {
            require(creation.resolve().declaringType().qualifiedName == "net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer")
            require(creation.arguments.size == 1 && (creation.getArgument(0).isMethodReferenceExpr || creation.getArgument(0).isLambdaExpr)) {
                "Serializer factory object needs a source functional-interface adapter: $creation"
            }
            val properties = Properties().apply { project.resolve("gradle.properties").inputStream().use { load(it) } }
            val mod = properties.getProperty("mod_id") ?: properties.getProperty("modid")
            require(mod != null && mod.matches(Regex("[a-z][a-z0-9_]{1,63}")))
            helper = "com.modporter.generated.$mod.v2612.recipes.LegacyRecipeSerializers"
            actions += {
                val call = com.github.javaparser.ast.expr.MethodCallExpr(StaticJavaParser.parseExpression(helper), "simple")
                    .addArgument(creation.getArgument(0).clone())
                creation.replace(call)
            }
        }
        return actions
    }

    fun generated(project: Path): Map<Path, String> {
        val qualified = helper ?: return emptyMap()
        val source = """
            // SPDX-License-Identifier: Apache-2.0
            package ${qualified.substringBeforeLast('.')};
            public final class LegacyRecipeSerializers {
                private LegacyRecipeSerializers() {}
                public static <T extends net.minecraft.world.item.crafting.CraftingRecipe> net.minecraft.world.item.crafting.RecipeSerializer<T> simple(
                        java.util.function.Function<net.minecraft.world.item.crafting.CraftingBookCategory, T> factory) {
                    com.mojang.serialization.MapCodec<T> codec = com.mojang.serialization.codecs.RecordCodecBuilder.mapCodec(instance -> instance.group(
                        net.minecraft.world.item.crafting.CraftingBookCategory.CODEC.fieldOf("category").orElse(net.minecraft.world.item.crafting.CraftingBookCategory.MISC)
                            .forGetter(net.minecraft.world.item.crafting.CraftingRecipe::category)).apply(instance, factory));
                    net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf, T> stream = net.minecraft.network.codec.StreamCodec.composite(
                        net.minecraft.world.item.crafting.CraftingBookCategory.STREAM_CODEC, net.minecraft.world.item.crafting.CraftingRecipe::category, factory);
                    return new net.minecraft.world.item.crafting.RecipeSerializer<>(codec, stream);
                }
            }
        """.trimIndent() + "\n"
        return mapOf(project.resolve("src/main/java/${qualified.replace('.', '/')}.java") to source)
    }
}
