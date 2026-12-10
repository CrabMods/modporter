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
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserClassDeclaration
import java.nio.file.Path

/** A dual-context recipe builder belongs to its data run or to the game, while its fluent methods serve both. */
internal class Neo2612DualContextRecipeBuilders(private val project: Path) {
    private val defaults by lazy {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
            "Dual-context recipe builders require a mod_id or rootProject.name"
        }
        "com.modporter.generated.$owner.v2612.datagen.LegacyDatagenDefaults"
    }
    var used = false
        private set

    private companion object {
        const val PROVIDER = "net.minecraft.core.HolderLookup.Provider"
        const val RECIPE_PROVIDER = "net.minecraft.data.recipes.RecipeProvider"
        const val CONTEXT = "modporterOutputRegistries"
    }

    private fun isProcessingBuilder(owner: ClassOrInterfaceDeclaration): Boolean {
        val ctor = owner.constructors.singleOrNull() ?: return false
        if (ctor.parameters.size != 2 || ctor.parameters[1].typeAsString != "ResourceLocation") return false
        if (!hasTagIngredientRequire(owner)) return false
        val allocations = owner.findAll(ObjectCreationExpr::class.java).mapNotNull { processingAllocationKind(it) }
        return allocations.toSet() == setOf("stack", "fluid") && allocations.size == 2
    }

    private fun isSequencedBuilder(owner: ClassOrInterfaceDeclaration): Boolean {
        val ctor = owner.constructors.singleOrNull() ?: return false
        if (ctor.parameters.size != 1 || ctor.parameters[0].typeAsString != "ResourceLocation") return false
        if (!hasTagIngredientRequire(owner)) return false
        val addStep = owner.getMethodsByName("addStep").singleOrNull() ?: return false
        val createsProcessing = addStep.findAll(ObjectCreationExpr::class.java).any { creation ->
            creation.arguments.size == 2 &&
                (runCatching { creation.type.resolve().asReferenceType().typeDeclaration.orElse(null) }
                    .getOrNull() as? JavaParserClassDeclaration)?.wrappedNode?.let(::isProcessingBuilder) == true
        }
        if (!createsProcessing) return false
        val allocations = owner.findAll(ObjectCreationExpr::class.java).mapNotNull { sequencedAllocationKind(it) }
        return allocations.size == 2
    }

    private fun isMechanicalBuilder(owner: ClassOrInterfaceDeclaration): Boolean {
        val build = owner.getMethodsByName("build").singleOrNull {
            it.parameters.map(Any::toString) == listOf("RecipeOutput out", "ResourceLocation id")
        } ?: return false
        return build.findAll(ObjectCreationExpr::class.java).any {
            it.toString() == "new net.minecraft.world.item.ItemStack(result, count)"
        }
    }

    private fun hasTagIngredientRequire(owner: ClassOrInterfaceDeclaration): Boolean =
        owner.getMethodsByName("require").any { method ->
            val tag = method.parameters.singleOrNull() ?: return@any false
            tag.typeAsString == "TagKey<Item>" && method.findAll(MethodCallExpr::class.java).any { call ->
                call.nameAsString == "of" && call.scope.orElse(null)?.toString() == "Ingredient" &&
                    (call.arguments.singleOrNull() as? NameExpr)?.nameAsString == tag.nameAsString
            }
        }

    private fun processingAllocationKind(creation: ObjectCreationExpr): String? {
        if (creation.type.nameAsString !in setOf("ItemStack", "FluidStack")) return null
        val method = creation.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        return when (method.nameAsString to creation.toString()) {
            "output" to "new ItemStack(item, amount)" -> "stack"
            "output" to "new FluidStack(fluid, amount)" -> "fluid"
            else -> null
        }
    }

    private fun sequencedAllocationKind(creation: ObjectCreationExpr): String? {
        if (creation.type.nameAsString != "ItemStack") return null
        val method = creation.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        return if (method.nameAsString to creation.toString() in setOf(
                "transitionTo" to "new ItemStack(item)",
                "addOutput" to "new ItemStack(item)"
            )) "stack" else null
    }

    private fun allocationKind(creation: ObjectCreationExpr): String? {
        val owner = creation.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        return when {
            isProcessingBuilder(owner) -> processingAllocationKind(creation)
            isSequencedBuilder(owner) -> sequencedAllocationKind(creation)
            else -> null
        }
    }

    /** A JEI fake-recipe factory using dual-context recipe builders runs after item components are bound. */
    fun handlesAllocation(creation: ObjectCreationExpr): Boolean {
        if (creation.type.nameAsString !in setOf("ItemStack", "FluidStack")) return false
        if (allocationKind(creation) != null) return true
        if (creation.toString() != "new ItemStack(Items.IRON_AXE)") return false
        val method = creation.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (method.nameAsString != "createRecipes") return false
        val unit = creation.findCompilationUnit().orElse(null) ?: return false
        return unit.findAll(ObjectCreationExpr::class.java).any { created ->
            (runCatching { created.type.resolve().asReferenceType().typeDeclaration.orElse(null) }
                .getOrNull() as? JavaParserClassDeclaration)?.wrappedNode?.let(::isProcessingBuilder) == true
        }
    }

    /** The fluent tag overload already has the context of its recipe provider, or the live game registry. */
    fun tagLookup(call: MethodCallExpr): String? {
        if (call.nameAsString != "of" || call.scope.orElse(null)?.toString() != "Ingredient") return null
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val tag = method.parameters.singleOrNull() ?: return null
        if (method.nameAsString != "require" || tag.typeAsString != "TagKey<Item>" ||
            (call.arguments.singleOrNull() as? NameExpr)?.nameAsString != tag.nameAsString) return null
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        if (!isProcessingBuilder(owner) && !isSequencedBuilder(owner)) return null
        return "(this.$CONTEXT == null ? net.minecraft.core.registries.BuiltInRegistries.ITEM : " +
            "this.$CONTEXT.lookupOrThrow(net.minecraft.core.registries.Registries.ITEM))"
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (isProcessingBuilder(owner)) {
            used = true
            return recipeBuilder(owner, assembly = false)
        }
        if (isSequencedBuilder(owner)) {
            used = true
            return recipeBuilder(owner, assembly = true)
        }
        if (isMechanicalBuilder(owner)) {
            used = true
            return listOf(mechanicalBuild(owner))
        }
        val isRecipeProvider = runCatching {
            owner.resolve().allAncestors.any { it.qualifiedName == RECIPE_PROVIDER }
        }.getOrDefault(false)
        if (!isRecipeProvider) return emptyList()

        val processingCreations = owner.findAll(ObjectCreationExpr::class.java).filter { creation ->
            creation.arguments.size == 2 && creation.findAncestor(LambdaExpr::class.java).isPresent &&
                (runCatching { creation.type.resolve().asReferenceType().typeDeclaration.orElse(null) }
                    .getOrNull() as? JavaParserClassDeclaration)?.wrappedNode?.let(::isProcessingBuilder) == true
        }
        if (processingCreations.isNotEmpty()) {
            used = true
            return providerBuilders(owner, processingCreations)
        }

        val sequencedCreations = owner.findAll(ObjectCreationExpr::class.java).filter { creation ->
            creation.arguments.size == 1 && creation.findAncestor(LambdaExpr::class.java).isPresent &&
                (runCatching { creation.type.resolve().asReferenceType().typeDeclaration.orElse(null) }
                    .getOrNull() as? JavaParserClassDeclaration)?.wrappedNode?.let(::isSequencedBuilder) == true
        }
        if (sequencedCreations.isNotEmpty()) {
            used = true
            return providerBuilders(owner, sequencedCreations)
        }

        val mechanicalBuildCall = owner.findAll(MethodCallExpr::class.java).singleOrNull { call ->
            call.nameAsString == "build" && call.arguments.size == 2 &&
                call.findAncestor(LambdaExpr::class.java).isPresent &&
                runCatching {
                    val decl = call.scope.orElse(null)?.calculateResolvedType()?.takeIf { it.isReferenceType }
                        ?.asReferenceType()?.typeDeclaration?.orElse(null) as? JavaParserClassDeclaration
                    decl != null && isMechanicalBuilder(decl.wrappedNode)
                }.getOrDefault(false)
        }
        if (mechanicalBuildCall != null) {
            used = true
            return listOf(mechanicalProvider(owner, mechanicalBuildCall))
        }

        return emptyList()
    }

    private fun mechanicalProvider(owner: ClassOrInterfaceDeclaration, build: MethodCallExpr): () -> Unit {
        val context = if (Neo2612LibraryDatagen.dataProviderIdentity(owner.resolve(), project)) {
            "${owner.nameAsString}.this.modporterCurrentRegistries()"
        } else {
            "${owner.nameAsString}.this.registries"
        }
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

    private fun providerBuilders(owner: ClassOrInterfaceDeclaration, builders: List<ObjectCreationExpr>): List<() -> Unit> {
        val context = if (Neo2612LibraryDatagen.dataProviderIdentity(owner.resolve(), project)) {
            "this.modporterCurrentRegistries()"
        } else {
            "this.registries"
        }
        return builders.map { builder -> { builder.addArgument(StaticJavaParser.parseExpression(context)); Unit } }
    }

    private fun recipeBuilder(owner: ClassOrInterfaceDeclaration, assembly: Boolean): List<() -> Unit> {
        val constructor = owner.constructors.single()
        val allocations = owner.findAll(ObjectCreationExpr::class.java).mapNotNull { creation ->
            allocationKind(creation)?.let { creation to it }
        }
        val nested = if (assembly) {
            owner.getMethodsByName("addStep").single().findAll(ObjectCreationExpr::class.java).single { creation ->
                creation.arguments.size == 2 &&
                    (runCatching { creation.type.resolve().asReferenceType().typeDeclaration.orElse(null) }
                        .getOrNull() as? JavaParserClassDeclaration)?.wrappedNode?.let(::isProcessingBuilder) == true
            }
        } else null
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
