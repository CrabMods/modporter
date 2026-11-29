package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import java.nio.file.Path

/** A Create builder belongs to its data run or to the game, while its fluent method signatures serve both. */
internal class Neo2612CreateDatagenBuilders(private val project: Path) {
    private val source = Neo2612CreateSourceSnapshot()
    private val defaults by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.datagen.LegacyDatagenDefaults" }
    var used = false
        private set

    private companion object {
        const val CREATE = "com.simibubi.create."
        const val PROCESSING_BUILDER = CREATE + "content.processing.recipe.ProcessingRecipeBuilder"
        const val ASSEMBLY_BUILDER = CREATE + "content.processing.sequenced.SequencedAssemblyRecipeBuilder"
        const val PROCESSING_PROVIDER = CREATE + "api.data.recipe.ProcessingRecipeGen"
        const val ASSEMBLY_PROVIDER = CREATE + "api.data.recipe.SequencedAssemblyRecipeGen"
        const val MECHANICAL_BUILDER = CREATE + "api.data.recipe.MechanicalCraftingRecipeBuilder"
        const val MECHANICAL_PROVIDER = CREATE + "api.data.recipe.MechanicalCraftingRecipeGen"
        const val FAKE_STRIPPING = CREATE + "foundation.data.recipe.LogStrippingFakeRecipes"
        const val PROVIDER = "net.minecraft.core.HolderLookup.Provider"
        const val CONTEXT = "modporterOutputRegistries"
    }

    private fun allocationKind(creation: ObjectCreationExpr): String? {
        if (creation.type.nameAsString !in setOf("ItemStack", "FluidStack")) return null
        val method = creation.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse(null)
        val label = method.nameAsString to creation.toString()
        return when (owner) {
            PROCESSING_BUILDER -> when (label) {
                "output" to "new ItemStack(item, amount)" -> "stack"
                "output" to "new FluidStack(fluid, amount)" -> "fluid"
                else -> null
            }
            ASSEMBLY_BUILDER -> if (label in setOf("transitionTo" to "new ItemStack(item)", "addOutput" to "new ItemStack(item)")) "stack" else null
            else -> null
        }
    }

    /** The exact fake recipe factory is a JEI recipe supplier. It runs after item components are bound. */
    fun handlesAllocation(creation: ObjectCreationExpr): Boolean {
        if (creation.type.nameAsString !in setOf("ItemStack", "FluidStack")) return false
        if (allocationKind(creation) != null) return source.matches(project)
        if (creation.toString() != "new ItemStack(Items.IRON_AXE)") return false
        val method = creation.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        return method.nameAsString == "createRecipes" && method.findAncestor(ClassOrInterfaceDeclaration::class.java)
            .flatMap { it.fullyQualifiedName }.orElse(null) == FAKE_STRIPPING && source.matches(project)
    }

    /** The fluent tag overload already has the context of its recipe provider, or the live game registry. */
    fun tagLookup(call: MethodCallExpr): String? {
        if (call.nameAsString != "of" || call.scope.orElse(null)?.toString() != "Ingredient") return null
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val tag = method.parameters.singleOrNull() ?: return null
        if (method.nameAsString != "require" || tag.typeAsString != "TagKey<Item>" ||
            (call.arguments.singleOrNull() as? NameExpr)?.nameAsString != tag.nameAsString) return null
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java)
            .flatMap { it.fullyQualifiedName }.orElse(null)
        if (owner !in setOf(PROCESSING_BUILDER, ASSEMBLY_BUILDER) || !source.matches(project)) return null
        return "(this.$CONTEXT == null ? net.minecraft.core.registries.BuiltInRegistries.ITEM : " +
            "this.$CONTEXT.lookupOrThrow(net.minecraft.core.registries.Registries.ITEM))"
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        val type = owner.fullyQualifiedName.orElse(null)
        if (type !in setOf(PROCESSING_BUILDER, ASSEMBLY_BUILDER, PROCESSING_PROVIDER, ASSEMBLY_PROVIDER, MECHANICAL_BUILDER, MECHANICAL_PROVIDER) ||
            !source.matches(project)) return emptyList()

        used = true
        return when (type) {
            PROCESSING_PROVIDER -> providerBuilders(owner, "ProcessingRecipeBuilder", 2)
            ASSEMBLY_PROVIDER -> providerBuilders(owner, "SequencedAssemblyRecipeBuilder", 1)
            MECHANICAL_PROVIDER -> listOf(mechanicalProvider(owner))
            MECHANICAL_BUILDER -> listOf(mechanicalBuild(owner))
            else -> recipeBuilder(owner, type == ASSEMBLY_BUILDER)
        }
    }

    private fun mechanicalProvider(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val build = owner.findAll(MethodCallExpr::class.java).single { it.toString() == "b.build(consumer, location)" }
        require(build.findAncestor(LambdaExpr::class.java).isPresent)
        val context = if (Neo2612LibraryDatagen.dataProviderIdentity(owner.resolve(), project))
            "MechanicalCraftingRecipeGen.this.modporterCurrentRegistries()" else "MechanicalCraftingRecipeGen.this.registries"
        return { build.addArgument(StaticJavaParser.parseExpression(context)) }
    }

    private fun mechanicalBuild(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val build = owner.getMethodsByName("build").single {
            it.parameters.map(Any::toString) == listOf("RecipeOutput out", "ResourceLocation id")
        }
        val result = build.findAll(ObjectCreationExpr::class.java).single {
            it.toString() == "new net.minecraft.world.item.ItemStack(result, count)"
        }
        val game = StaticJavaParser.parseMethodDeclaration("""
            public void build(RecipeOutput out, net.minecraft.resources.Identifier id) {
                this.build(out, id, null);
            }
        """.trimIndent())
        return {
            build.addParameter(PROVIDER, CONTEXT)
            check(result.replace(StaticJavaParser.parseExpression("$CONTEXT == null ? $result : $defaults.stack($CONTEXT, result, count)")))
            owner.addMember(game)
        }
    }

    private fun providerBuilders(owner: ClassOrInterfaceDeclaration, builderName: String, expected: Int): List<() -> Unit> {
        val builders = owner.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString == builderName }
        require(builders.size == expected && builders.all { it.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).isPresent }) {
            "The Create recipe provider no longer captures the data run at each $builderName factory"
        }
        val context = if (Neo2612LibraryDatagen.dataProviderIdentity(owner.resolve(), project))
            "this.modporterCurrentRegistries()" else "this.registries"
        return builders.map { builder -> { builder.addArgument(StaticJavaParser.parseExpression(context)); Unit } }
    }

    private fun recipeBuilder(owner: ClassOrInterfaceDeclaration, assembly: Boolean): List<() -> Unit> {
        val constructor = owner.constructors.single()
        require(constructor.parameters.size == if (assembly) 1 else 2)
        val allocations = owner.findAll(ObjectCreationExpr::class.java).mapNotNull { creation ->
            allocationKind(creation)?.let { creation to it }
        }
        require(allocations.size == 2) { "The Create builder's two context-owned allocations changed" }
        val nested = if (assembly) owner.getMethodsByName("addStep").single().findAll(ObjectCreationExpr::class.java)
            .single { it.type.nameAsString == "ProcessingRecipeBuilder" } else null
        return listOf({
            val gameConstructor = constructor.clone()
            val arguments = NodeList<Expression>(constructor.parameters.map { NameExpr(it.nameAsString) } + NullLiteralExpr())
            val delegate = ExplicitConstructorInvocationStmt().setThis(true).setArguments(arguments)
            gameConstructor.setBody(BlockStmt().addStatement(delegate))
            // Give the second constructor independent tokens before changing the original constructor.
            val gameDeclaration = StaticJavaParser.parseBodyDeclaration(gameConstructor.toString()).asConstructorDeclaration()
            constructor.addParameter(PROVIDER, CONTEXT)
            constructor.body.addStatement("this.$CONTEXT = $CONTEXT;")
            owner.members.addFirst(StaticJavaParser.parseBodyDeclaration("private final $PROVIDER $CONTEXT;"))
            owner.addMember(LexicalPreservingPrinter.setup(gameDeclaration))
            nested?.addArgument(StaticJavaParser.parseExpression("this.$CONTEXT"))
            for ((creation, kind) in allocations) {
                val args = creation.arguments.joinToString(", ") + if (creation.arguments.size == 1) ", 1" else ""
                check(creation.replace(StaticJavaParser.parseExpression(
                    "this.$CONTEXT == null ? $creation : $defaults.$kind(this.$CONTEXT, $args)"
                )))
            }
        })
    }
}
