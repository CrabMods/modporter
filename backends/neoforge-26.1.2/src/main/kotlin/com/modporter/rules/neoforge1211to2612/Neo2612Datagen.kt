package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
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
    companion object {
        internal const val PROMOTED_FIELD_RULE_ID = "neo2612-datagen-promoted-field-read"
    }
    private val needsLookup = linkedMapOf<String, String>()
    private val needsRegistries = mutableSetOf<String>()
    private val directLookupSeeds = mutableSetOf<String>()
    private val dualStackOverloads = linkedSetOf<String>()
    private val recipeProvider = "net.minecraft.data.recipes.RecipeProvider"
    private var itemModels = false
    private var blockStates = false
    /** A model generator unit calls a two-argument `emissivity(blockLight, skyLight)` (generated ElementBuilder light rule). */
    private var emissivity = false
    private var itemEmissive = false
    private var itemLayerRenderType = false
    /** Client face-light mixins are registered for non-exact 1.21.1 block/item face lights. */
    var faceLightMixins = false
    /** Client item-layer force_translucent mixin is registered for translucent item_layers with binary-alpha textures. */
    var itemLayerTranslucentMixin = false
    var legacyItemRendererType: String? = null
    val usesEmissivity get() = blockStates && emissivity
    val usesItemEmissive get() = itemModels && itemEmissive
    val usesItemLayerRenderType get() = itemModels && itemLayerRenderType
    private var generatedResources = false
    private val generators = "net.neoforged.neoforge.client.model.generators"
    private val existingFileHelper = "net.neoforged.neoforge.common.data.ExistingFileHelper"
    private val blockStateTypes = setOf("BlockStateProvider", "BlockModelProvider", "BlockModelBuilder", "ConfiguredModel",
        "VariantBlockStateBuilder", "MultiPartBlockStateBuilder")
    private var cookingHelpers = false
    private var smithingTrimHelpers = false
    private var smithingPatterns: Neo2612TrimPatterns? = null
    private val smithingTrimBuilder = "net.minecraft.data.recipes.SmithingTrimRecipeBuilder"
    private val smithingTransformBuilder = "net.minecraft.data.recipes.SmithingTransformRecipeBuilder"
    private var conditionBuilders = false
    private var identifierSerializer = false
    private var externalRecipeKeys = false
    private val conditionBuilder = "net.neoforged.neoforge.common.conditions.IConditionBuilder"
    private val cookingFactories = setOf("smelting", "blasting")
    private val recipeIdOwners = setOf("net.minecraft.data.recipes.RecipeBuilder", "net.minecraft.data.recipes.RecipeOutput",
        "net.neoforged.neoforge.common.extensions.IRecipeOutputExtension", "net.minecraft.data.recipes.SimpleCookingRecipeBuilder", smithingTrimBuilder, smithingTransformBuilder)
    private lateinit var sourceTypes: TypeSolver
    private val lookupOwners = setOf("net.minecraft.advancements.critereon.ItemPredicate.Builder", "net.minecraft.world.item.crafting.Ingredient",
        "net.minecraft.data.recipes.ShapedRecipeBuilder", "net.minecraft.data.recipes.ShapelessRecipeBuilder", "net.minecraft.data.recipes.SpecialRecipeBuilder",
        "net.minecraft.data.recipes.SimpleCookingRecipeBuilder", smithingTrimBuilder)
    private val callbackLookupCache = java.util.IdentityHashMap<LambdaExpr, Result<String?>>()
    private val callbackLookupFullCache = java.util.IdentityHashMap<LambdaExpr, Result<String?>>()
    private val synchronousJdkCallbackNames = setOf(
        "forEach", "forEachRemaining", "forEachOrdered",
        "map", "flatMap", "mapMulti", "mapToInt", "mapToLong", "mapToDouble", "mapToObj",
        "flatMapToInt", "flatMapToLong", "flatMapToDouble", "mapMultiToInt", "mapMultiToLong", "mapMultiToDouble",
        "filter", "peek", "takeWhile", "dropWhile", "sorted", "min", "max", "anyMatch", "allMatch", "noneMatch",
        "reduce", "collect", "generate", "iterate", "onClose",
        "ifPresent", "ifPresentOrElse", "orElseGet", "orElseThrow", "or",
        "compute", "computeIfAbsent", "computeIfPresent", "merge", "replaceAll", "removeIf",
        "sort", "setAll", "parallelSetAll", "parallelPrefix",
        "comparing", "comparingInt", "comparingLong", "comparingDouble",
        "thenComparing", "thenComparingInt", "thenComparingLong", "thenComparingDouble",
        "groupingBy", "partitioningBy", "toMap", "toCollection", "mapping", "flatMapping", "filtering", "collectingAndThen",
        "andThen", "compose", "and", "negate"
    )

    private fun isDataFixerProductsApply(lambda: LambdaExpr): Boolean {
        val receiver = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (receiver.nameAsString != "apply" || receiver.arguments.size != 2) return false
        val scopeCall = receiver.scope.orElse(null) as? MethodCallExpr ?: return false
        return scopeCall.nameAsString in setOf("group", "and")
    }

    /** Bind the receiver before touching arguments: unrelated List.of(patternVariable) is not a datagen call. */
    private fun mayBelongTo(call: MethodCallExpr, owners: Set<String>): Boolean {
        // An unqualified call reaches only its enclosing types' methods (and static imports).
        val scope = call.scope.orElse(null) ?: return !Neo2612Resolution.cannotBeOwnedBy(call, owners, sourceTypes)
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
        }.getOrNull() ?: Neo2612Resolution.referenceScopeWithErasure(scope, sourceTypes)
            ?.takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
            ?: return true // Unknown owners retain the normal fail-closed source binding below.
        return declaration.qualifiedName in owners || runCatching { declaration.allAncestors.any { it.qualifiedName in owners } }.getOrDefault(true)
    }

    fun modId(project: Path): String {
        return requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "Datagen adapter needs a literal mod_id or rootProject.name" }
    }

    private fun provider(method: MethodDeclaration): Boolean = !method.isStatic &&
        method.resolve().declaringType().allAncestors.any { it.qualifiedName == recipeProvider }

    /**
     * The declaring type of a lookup-relevant factory. Overload resolution can fail on generic lambda arguments
     * (for example a Registrate DataGenContext#get()); a static call through a type name still proves its owner
     * when every method of that name visible on the type is declared by one type.
     */
    private fun declaringOwner(call: MethodCallExpr): String {
        val failure = try { return Neo2612Resolution.method(call, sourceTypes).declaringType().qualifiedName } catch (failure: RuntimeException) { failure }
        val scope = call.scope.orElse(null) ?: throw failure
        val context = JavaParserFactory.getContext(scope, sourceTypes)
        if (scope.isNameExpr && context.solveSymbol(scope.asNameExpr().nameAsString).isSolved) throw failure
        val type = context.solveType(scope.toString())
        if (!type.isSolved || !type.correspondingDeclaration.isReferenceType) throw failure
        val declaration = type.correspondingDeclaration.asReferenceType()
        val candidates = declaration.allMethods.filter { it.name == call.nameAsString }
        val owners = candidates.map { it.declaringType().qualifiedName }.toSet()
        if (candidates.isEmpty() || owners.size != 1 || candidates.any { !it.declaration.isStatic }) throw failure
        return owners.single()
    }

    /**
     * A recipe factory inside a lambda that receives a RecipeProvider runs when that provider generates, so its item
     * lookup must come from that provider; capturing an enclosing method's lookup would be wrong. RecipeProvider#items
     * is protected in 26.1.2, so the provider type has to publish an item lookup: exactly one public no-argument
     * instance method returning HolderLookup/HolderGetter of Item (for example a Registrate provider's itemLookup()).
     * Returns that expression, null outside provider callbacks, and fails when the provider publishes none.
     */
    private fun callbackLookup(call: com.github.javaparser.ast.expr.Expression, fullContext: Boolean = false): String? {
        // Inside a provider's own methods every callback may capture this.items: it is that provider's lookup.
        call.findAncestor(MethodDeclaration::class.java).orElse(null)?.let { if (runCatching { provider(it) }.getOrDefault(false)) return null }
        val innermost = call.findAncestor(LambdaExpr::class.java).orElse(null) ?: return null
        val cache = if (fullContext) callbackLookupFullCache else callbackLookupCache
        cache[innermost]?.let { return it.getOrThrow() }
        val outcome = runCatching {
            var lambda: LambdaExpr? = innermost
            while (lambda != null) {
                val current: LambdaExpr = lambda
                if (current.parameters.isEmpty() || isDataFixerProductsApply(current) || synchronousJdkCallback(current)) {
                    lambda = current.findAncestor(LambdaExpr::class.java).orElse(null)
                    continue
                }
                for ((index, parameter) in current.parameters.withIndex()) {
                    // Only the parameter's class or interface matters here (is it a RecipeProvider, what does it publish), so a
                    // builder chain whose type arguments JavaParser cannot infer still answers through the erasure.
                    val type = lambdaParameterType(current, index) ?: Neo2612Resolution.lambdaParameterErasure(current, index, sourceTypes)
                        ?: throw IllegalArgumentException("Datagen item lookup needs the type of callback parameter ${parameter.nameAsString}: $call")
                    if (!type.isReferenceType) continue
                    val declaration = type.asReferenceType().typeDeclaration.orElse(null) ?: continue
                    if (declaration.qualifiedName == recipeProvider || runCatching { declaration.allAncestors.any { it.qualifiedName == recipeProvider } }.getOrDefault(false)) {
                        val itemLookups = setOf("net.minecraft.core.HolderLookup<net.minecraft.world.item.Item>",
                            "net.minecraft.core.HolderGetter<net.minecraft.world.item.Item>",
                            "net.minecraft.core.HolderLookup.RegistryLookup<net.minecraft.world.item.Item>")
                        fun published(returns: Set<String>) = declaration.allMethods.filter { usage ->
                            val method = usage.declaration
                            !method.isStatic && method.numberOfParams == 0 &&
                                method.accessSpecifier() == com.github.javaparser.ast.AccessSpecifier.PUBLIC &&
                                runCatching { method.returnType.describe() }.getOrNull() in returns
                        }.map { it.name }.distinct()
                        val items = if (fullContext) emptyList() else published(itemLookups)
                        // 26.1.2 RecipeProvider#items is registries.lookupOrThrow(Registries.ITEM); a provider that publishes
                        // only its registries (Registrate MC1.21-1.3.0's getProvider()) gives the same lookup that way.
                        val registries = if (items.isEmpty()) published(setOf("net.minecraft.core.HolderLookup.Provider")) else emptyList()
                        require(items.size == 1 || items.isEmpty() && registries.size == 1) {
                            "Datagen item lookup needed in a provider callback ($parameter); RecipeProvider#items is protected " +
                                "in 26.1.2 and ${declaration.qualifiedName} publishes ${if (items.isEmpty() && registries.isEmpty()) "no" else "an ambiguous"} item lookup: $call"
                        }
                        return@runCatching if (items.size == 1) "${parameter.nameAsString}.${items.single()}()"
                            else "${parameter.nameAsString}.${registries.single()}()" + if (fullContext) "" else ".lookupOrThrow(net.minecraft.core.registries.Registries.ITEM)"
                    }
                }
                lambda = current.findAncestor(LambdaExpr::class.java).orElse(null)
            }
            null
        }
        cache[innermost] = outcome
        return outcome.getOrThrow()
    }

    /** Iteration and stream callbacks of java.lang/java.util run during the enclosing call, so they may capture its lookup. */
    private fun synchronousJdkCallback(lambda: LambdaExpr): Boolean {
        val receiver = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (receiver.nameAsString !in synchronousJdkCallbackNames) return false
        val owner = runCatching { receiver.resolve().declaringType().qualifiedName }.getOrNull()
            ?: receiver.scope.orElse(null)?.let { scope ->
                // A resolved Stream method such as map has a Stream result even when its method reference leaves
                // the type of R unsolved. That nominal receiver is sufficient to identify the next callback.
                val stream = "java.util.stream.Stream"
                val declaration = (scope as? MethodCallExpr)?.let { runCatching { it.resolve() }.getOrNull() }
                val result = runCatching { declaration?.returnType?.asReferenceType()?.qualifiedName }.getOrNull()
                if (result == stream && declaration?.declaringType()?.qualifiedName == stream) stream
                else Neo2612Resolution.erased(scope, sourceTypes)?.qualifiedName
            }
            ?: return false
        return owner == "java.lang.Iterable" || owner.startsWith("java.util.") && !owner.startsWith("java.util.concurrent.")
    }

    /**
     * The type of a lambda parameter: its declared type, or the target type of the functional interface parameter
     * that receives the lambda. Every same-arity overload of the receiving method must agree on that type.
     */
    private fun lambdaParameterType(lambda: LambdaExpr, index: Int): com.github.javaparser.resolution.types.ResolvedType? {
        val parameter = lambda.getParameter(index)
        if (!parameter.type.isUnknownType) return runCatching { parameter.type.resolve() }.getOrNull()
        runCatching {
            JavaParserFactory.getContext(lambda.body, sourceTypes).solveSymbol(parameter.nameAsString)
                .takeIf { it.isSolved }?.correspondingDeclaration?.type
        }.getOrNull()?.let { if (it.isReferenceType) return it }
        val receiver = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return null
        val argument = receiver.arguments.indexOfFirst { it === lambda }
        if (argument < 0) return null
        val scope = receiver.scope.orElse(null) ?: return null
        val owner = runCatching {
            val resolved = scope.calculateResolvedType()
            if (resolved.isReferenceType) resolved.asReferenceType().typeDeclaration.orElse(null) else null
        }.getOrNull() ?: runCatching {
            val solved = JavaParserFactory.getContext(scope, sourceTypes).solveType(scope.toString())
            if (solved.isSolved && solved.correspondingDeclaration.isReferenceType) solved.correspondingDeclaration.asReferenceType() else null
        }.getOrNull() ?: return null
        val candidates = runCatching { owner.allMethods.filter { it.name == receiver.nameAsString && it.declaration.numberOfParams == receiver.arguments.size } }
            .getOrNull().orEmpty()
        if (candidates.isEmpty()) return null
        // JLS 15.12.2.1: a lambda argument is only potentially compatible with a functional interface parameter
        // of the lambda's arity; other overloads (add(Block, LootTable.Builder) next to add(Block, Function)) drop out.
        val compatible = candidates.filter { usage ->
            val target = runCatching { usage.declaration.getParam(argument).type }.getOrNull() ?: return@filter true
            val declaration = if (target.isReferenceType) target.asReferenceType().typeDeclaration.orElse(null) else null
            declaration == null || declaration.isInterface && runCatching {
                declaration.allMethods.filter { it.declaration.isAbstract }.let { abstract ->
                    abstract.isEmpty() || abstract.any { it.declaration.numberOfParams == lambda.parameters.size }
                }
            }.getOrDefault(true)
        }
        if (compatible.isEmpty()) return null
        val types = compatible.map { usage ->
            runCatching {
                val target = usage.declaration.getParam(argument).type
                if (!target.isReferenceType) return@runCatching null
                val functional = target.asReferenceType()
                val sam = functional.typeDeclaration.orElseThrow().allMethods
                    .filter { it.declaration.isAbstract && it.declaration.numberOfParams == lambda.parameters.size }
                    .singleOrNull() ?: return@runCatching null
                val declared = sam.declaration.getParam(index).type
                val ancestor = if (sam.declaringType().qualifiedName == functional.qualifiedName) functional
                    else functional.allAncestors.single { it.qualifiedName == sam.declaringType().qualifiedName }
                functional.useThisTypeParametersOnTheGivenType(ancestor.useThisTypeParametersOnTheGivenType(declared))
            }.getOrNull()
        }
        if (types.any { it == null || !it.isReferenceType }) return null
        val names = types.map { it!!.asReferenceType().qualifiedName }.toSet()
        return if (names.size == 1) types.first() else null
    }

    private fun parameterCount(signature: String): Int {
        val parameters = signature.substringAfter('(').removeSuffix(")")
        if (parameters.isBlank()) return 0
        var depth = 0
        var count = 1
        for (character in parameters) when (character) { '<' -> depth++; '>' -> depth--; ',' -> if (depth == 0) count++ }
        return count
    }

    private fun unresolvedStaticScope(call: MethodCallExpr): Boolean {
        val scope = call.scope.orElse(null) ?: return false
        if (!scope.isNameExpr && !scope.isFieldAccessExpr) return false
        val context = JavaParserFactory.getContext(scope, sourceTypes)
        val root = scope.toString().substringBefore('.')
        if (runCatching { context.solveSymbol(root).isSolved }.getOrDefault(true)) return false
        if (runCatching { context.solveType(scope.toString()).isSolved }.getOrDefault(true)) return false
        val simple = scope.toString().substringAfterLast('.')
        return lookupOwners.none { it.substringAfterLast('.') == simple }
    }
    private fun declaredInProject(project: Path, declaration: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration): Boolean {
        val node = (declaration as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserClassDeclaration)?.wrappedNode
            ?: (declaration as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserInterfaceDeclaration)?.wrappedNode
            ?: return false
        // A parsed declaration without a known file cannot be proven to be platform code.
        val file = node.findCompilationUnit().flatMap { it.storage }.map { it.path }.orElse(null) ?: return true
        return file.toAbsolutePath().normalize().startsWith(project.resolve("src").toAbsolutePath().normalize())
    }

    /**
     * A source recipe provider is constructed only where DataGenerator registers it: as the provider argument of
     * `DataGenerator#addProvider(boolean, T)`, or as the whole body of a one-parameter lambda that is the factory argument
     * of `DataGenerator#addProvider(boolean, DataProvider.Factory<T>)` (directly or through a cast to
     * `DataProvider.Factory<X>`, X the created type) in a call used as a statement. Both overloads exist with the same
     * meaning in 1.21.1 and 26.1.2: the factory form calls `factory.create(packOutput)` once, at registration
     * (DataGenerator#addProvider: `return addProvider(run, factory.create(this.vanillaPackOutput))`). So the factory may
     * create the generated runner instead; a cast of the factory then names `DataProvider.Factory<DataProvider>`, and no
     * caller observes the result type. Returns that cast (or null); anything else fails closed.
     */
    private fun providerRegistration(creation: ObjectCreationExpr, created: String): CastExpr? {
        val failure = { "Recipe provider construction escapes its DataProvider registration: $creation" }
        fun registers(call: MethodCallExpr?, argument: Expression, factory: Boolean): Boolean {
            if (call == null || call.nameAsString != "addProvider" || call.arguments.size != 2 || call.arguments[1] !== argument) return false
            val method = runCatching { call.resolve() }.getOrNull() ?: return false
            if (method.declaringType().qualifiedName != "net.minecraft.data.DataGenerator" || method.numberOfParams != 2) return false
            val parameter = runCatching { method.getParam(1).type }.getOrNull() ?: return false
            val factoryParameter = parameter.isReferenceType && parameter.asReferenceType().qualifiedName == "net.minecraft.data.DataProvider.Factory"
            return factory == factoryParameter && (!factory || call.parentNode.orElse(null) is com.github.javaparser.ast.stmt.ExpressionStmt)
        }
        val parent = creation.parentNode.orElse(null)
        if (parent is MethodCallExpr) {
            require(registers(parent, creation, factory = false), failure)
            return null
        }
        // `output -> new X(...)` or `output -> { return new X(...); }`.
        val lambda = when (parent) {
            is com.github.javaparser.ast.stmt.ExpressionStmt -> parent.parentNode.orElse(null) as? LambdaExpr
            is com.github.javaparser.ast.stmt.ReturnStmt -> (parent.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt)
                ?.takeIf { it.statements.size == 1 }?.parentNode?.orElse(null) as? LambdaExpr
            else -> null
        }
        if (lambda == null || lambda.parameters.size != 1 || (lambda.body !== parent && lambda.body !== parent?.parentNode?.orElse(null))) {
            throw IllegalArgumentException(failure())
        }
        var argument: Expression = lambda
        var cast: CastExpr? = null
        while (true) {
            val outer = argument.parentNode.orElse(null)
            when {
                outer is EnclosedExpr -> argument = outer
                outer is CastExpr && cast == null -> { cast = outer; argument = outer }
                else -> break
            }
        }
        require(registers(argument.parentNode.orElse(null) as? MethodCallExpr, argument, factory = true), failure)
        if (cast != null) {
            val type = runCatching { cast.type.resolve() }.getOrNull()
            val arguments = cast.type.takeIf { it.isClassOrInterfaceType }?.asClassOrInterfaceType()?.typeArguments?.orElse(null)
            require(type != null && type.isReferenceType && type.asReferenceType().qualifiedName == "net.minecraft.data.DataProvider.Factory" &&
                arguments?.size == 1 && runCatching { arguments[0].resolve().describe() }.getOrNull() == created, failure)
        }
        return cast
    }

    private data class ProviderTransport(val output: Int, val registries: Int, val outputName: String, val registriesName: String)

    private val packOutput = "net.minecraft.data.PackOutput"
    private val registryFuture = "java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider>"

    private fun extendsRecipeProvider(type: ClassOrInterfaceDeclaration): Boolean = type.extendedTypes.any { extended ->
        val resolved = extended.resolve().asReferenceType()
        resolved.qualifiedName == recipeProvider || runCatching { resolved.allAncestors.any { it.qualifiedName == recipeProvider } }.getOrDefault(false)
    }

    /**
     * A 26.1.2 RecipeProvider is constructed by its Runner from the resolved registries and the recipe output. A source
     * constructor carries over when it passes its PackOutput and registry future straight to the superclass
     * constructor's PackOutput and registry-future parameters (RecipeProvider's own, or an intermediate's that this
     * rule maps the same way) and otherwise only stores constructor parameters, literals or static final constants in
     * fields. Running it later inside the Runner then observes the same values.
     */
    private fun recipeProviderTransport(constructor: com.github.javaparser.ast.body.ConstructorDeclaration): ProviderTransport {
        val failure = { "Recipe provider constructor has state requiring deferred initialization: $constructor" }
        val types = constructor.parameters.map { it.type.resolve().describe() }
        require(types.count { it == packOutput } == 1 && types.count { it == registryFuture } == 1, failure)
        val output = types.indexOf(packOutput)
        val registries = types.indexOf(registryFuture)
        val outputName = constructor.getParameter(output).nameAsString
        val registriesName = constructor.getParameter(registries).nameAsString
        val statements = constructor.body.statements
        val invocation = statements.firstOrNull() as? ExplicitConstructorInvocationStmt
        require(invocation != null && !invocation.isThis, failure)
        val names = invocation.arguments.map { (it as? NameExpr)?.nameAsString }
        require(names.count { it == outputName } == 1 && names.count { it == registriesName } == 1, failure)
        val target = Neo2612Resolution.constructor(invocation)
        require(target.getParam(names.indexOf(outputName)).type.describe() == packOutput &&
            target.getParam(names.indexOf(registriesName)).type.describe() == registryFuture, failure)
        require(constructor.body.findAll(NameExpr::class.java).count { it.nameAsString == outputName || it.nameAsString == registriesName } == 2, failure)
        val parameters = constructor.parameters.map { it.nameAsString }.toSet() - setOf(outputName, registriesName)
        fun stable(value: Expression): Boolean = when {
            value is LiteralExpr -> true
            value is NameExpr && value.nameAsString in parameters -> true
            value is NameExpr || value is FieldAccessExpr -> runCatching {
                val field = (value as com.github.javaparser.resolution.Resolvable<*>).resolve()
                    as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserFieldDeclaration
                field != null && field.isStatic && field.wrappedNode.isFinal
            }.getOrDefault(false)
            else -> false
        }
        require(invocation.arguments.filterIndexed { index, _ -> names[index] != outputName && names[index] != registriesName }.all(::stable), failure)
        for (statement in statements.drop(1)) {
            val assignment = (statement as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? AssignExpr
            require(assignment != null && assignment.operator == AssignExpr.Operator.ASSIGN && stable(assignment.value) &&
                (assignment.target is FieldAccessExpr && (assignment.target as FieldAccessExpr).scope.isThisExpr ||
                    assignment.target is NameExpr && assignment.target.asNameExpr().nameAsString !in parameters), failure)
        }
        return ProviderTransport(output, registries, outputName, registriesName)
    }


    /**
     * Recipe ids became registry keys. 1.21.1 RecipeBuilder#save(RecipeOutput, ResourceLocation) and
     * RecipeOutput#accept(ResourceLocation, ...) took the raw id; 26.1.2 RecipeBuilder#save(RecipeOutput,
     * ResourceKey<Recipe<?>>) and RecipeOutput#accept(ResourceKey<Recipe<?>>, ...) take the key of that id.
     * Cooking builders lost their implicit book category: the 1.21.1 smelting/blasting factories computed it
     * from the result, so the call moves to a generated helper that keeps that exact computation.
     */
    private fun planRecipeIds(project: Path, unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val recipeKey = "net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.RECIPE, %s)"
        val libraryRecipeKey = "com.modporter.generated.${modId(project)}.v2612.recipes.LegacyRecipeIds.recipeKey(%s)"
        fun isExternalLibraryCall(expr: Expression): Boolean {
            val call = expr as? MethodCallExpr ?: return false
            val owner = runCatching { Neo2612Resolution.method(call, sourceTypes).declaringType() }.getOrNull() ?: return false
            return !declaredInProject(project, owner) && !owner.qualifiedName.startsWith("net.minecraft.")
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            if (!(name == "save" && call.arguments.size == 2 || name == "accept" && call.arguments.size >= 3 ||
                    name in cookingFactories && call.arguments.size == 5 || name == "generic" && call.arguments.size == 7 ||
                    name == "smithingTrim" && call.arguments.size == 4)) continue
            if (!mayBelongTo(call, recipeIdOwners)) continue
            val resolved = Neo2612Resolution.method(call, sourceTypes)
            val owner = resolved.declaringType()
            val parameters = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
            when (name) {
                "save" -> {
                    if (parameters != listOf("net.minecraft.data.recipes.RecipeOutput", "net.minecraft.resources.ResourceLocation")) continue
                    // A project RecipeBuilder subclass with concrete getResult() has its save(RecipeOutput, ResourceLocation)
                    // migrated to ResourceKey<Recipe<?>> by Neo2612ServerAndDatagenContracts; only minimal stubs stay unchanged.
                    val isMigratedProjectBuilder = declaredInProject(project, owner) && run {
                        val builderDecl = owner.allAncestors.firstOrNull { it.qualifiedName == "net.minecraft.data.recipes.RecipeBuilder" }
                            ?.typeDeclaration?.orElse(null)
                        builderDecl != null && builderDecl.declaredMethods.any { it.name == "getResult" && it.numberOfParams == 0 } &&
                            owner.allMethods.any { it.name == "getResult" && it.paramTypes.isEmpty() && !it.declaration.isAbstract }
                    }
                    if (declaredInProject(project, owner) && !isMigratedProjectBuilder) continue
                    if (owner.qualifiedName !in setOf("net.minecraft.data.recipes.RecipeBuilder", smithingTrimBuilder, smithingTransformBuilder) &&
                        owner.allAncestors.none { it.qualifiedName == "net.minecraft.data.recipes.RecipeBuilder" }) continue
                    val template = if (isExternalLibraryCall(call.getArgument(1))) {
                        externalRecipeKeys = true
                        libraryRecipeKey
                    } else recipeKey
                    actions += { call.setArgument(1, StaticJavaParser.parseExpression(template.format(call.getArgument(1)))) }
                }
                "accept" -> {
                    if (owner.qualifiedName !in setOf("net.minecraft.data.recipes.RecipeOutput",
                            "net.neoforged.neoforge.common.extensions.IRecipeOutputExtension")) continue
                    if (parameters.firstOrNull() != "net.minecraft.resources.ResourceLocation") continue
                    val template = if (isExternalLibraryCall(call.getArgument(0))) {
                        externalRecipeKeys = true
                        libraryRecipeKey
                    } else recipeKey
                    actions += {
                        val arg0 = call.getArgument(0)
                        val alreadyKey = (arg0 as? com.github.javaparser.ast.expr.NameExpr)?.let { expr ->
                            call.findAncestor(MethodDeclaration::class.java).orElse(null)?.parameters
                                ?.any { p -> p.nameAsString == expr.nameAsString && "ResourceKey" in p.typeAsString } == true
                        } == true
                        if (!alreadyKey) {
                            call.setArgument(0, StaticJavaParser.parseExpression(template.format(arg0)))
                        }
                    }
                }
                "smithingTrim" -> {
                    if (owner.qualifiedName != smithingTrimBuilder || parameters != listOf(
                            "net.minecraft.world.item.crafting.Ingredient", "net.minecraft.world.item.crafting.Ingredient",
                            "net.minecraft.world.item.crafting.Ingredient", "net.minecraft.data.recipes.RecipeCategory")) continue
                    val scope = call.scope.orElse(null)
                    require(scope == null || scope.toString() in setOf("SmithingTrimRecipeBuilder", smithingTrimBuilder)) {
                        "Smithing trim factory receiver needs a type scope: $call"
                    }
                    val registry = registryContext(call)
                        ?: throw IllegalArgumentException("Smithing trim pattern needs the data run's registry context: $call")
                    smithingTrimHelpers = true
                    if (smithingPatterns == null) smithingPatterns = Neo2612TrimPatterns(
                        listOf(project.resolve("src/main/resources"), project.resolve("src/generated/resources")) + Neo2612CarriedOutputs.roots(project))
                    val helper = "com.modporter.generated.${modId(project)}.v2612.datagen.LegacySmithingTrimRecipes"
                    actions += { call.setScope(StaticJavaParser.parseExpression(helper)); call.arguments.addFirst(StaticJavaParser.parseExpression(registry)) }
                }
                "generic" -> {
                    // 1.21.1 generic(Ingredient, RecipeCategory, ItemLike, float, int, RecipeSerializer<T>, Factory<T>) derived the book
                    // category from the serializer and result (determineRecipeCategory); 26.1.2 takes it explicitly instead of the
                    // serializer. The generated helper keeps that 1.21.1 computation (LegacyCookingRecipes#generic).
                    if (owner.qualifiedName != "net.minecraft.data.recipes.SimpleCookingRecipeBuilder" || parameters.size != 7 ||
                        parameters.take(5) != listOf("net.minecraft.world.item.crafting.Ingredient", "net.minecraft.data.recipes.RecipeCategory",
                            "net.minecraft.world.level.ItemLike", "float", "int") ||
                        !parameters[5].startsWith("net.minecraft.world.item.crafting.RecipeSerializer")) continue
                    val scope = call.scope.orElse(null)
                    require(scope == null || scope.toString() in setOf("SimpleCookingRecipeBuilder", "net.minecraft.data.recipes.SimpleCookingRecipeBuilder")) {
                        "Cooking recipe factory receiver needs a type scope: $call"
                    }
                    cookingHelpers = true
                    val helper = "com.modporter.generated.${modId(project)}.v2612.datagen.LegacyCookingRecipes"
                    val registry = registryContext(call)
                        ?: throw IllegalArgumentException("Cooking category needs the data run's item lookup: $call")
                    actions += { call.setScope(StaticJavaParser.parseExpression(helper)); call.arguments.addFirst(StaticJavaParser.parseExpression(registry)) }
                }
                else -> {
                    if (owner.qualifiedName != "net.minecraft.data.recipes.SimpleCookingRecipeBuilder" || parameters != listOf(
                            "net.minecraft.world.item.crafting.Ingredient", "net.minecraft.data.recipes.RecipeCategory",
                            "net.minecraft.world.level.ItemLike", "float", "int")) continue
                    val scope = call.scope.orElse(null)
                    require(scope == null || scope.toString() in setOf("SimpleCookingRecipeBuilder", "net.minecraft.data.recipes.SimpleCookingRecipeBuilder")) {
                        "Cooking recipe factory receiver needs a type scope: $call"
                    }
                    cookingHelpers = true
                    val helper = "com.modporter.generated.${modId(project)}.v2612.datagen.LegacyCookingRecipes"
                    val registry = if (name == "smelting") {
                        registryContext(call) ?: throw IllegalArgumentException("Cooking category needs the data run's registry context: $call")
                    } else null
                    actions += {
                        call.setScope(StaticJavaParser.parseExpression(helper))
                        registry?.let { call.arguments.addFirst(StaticJavaParser.parseExpression(it)) }
                    }
                }
            }
        }
    }

    /**
     * The item lookup of an instance initializer of a source recipe provider. Instance field initializers and instance
     * initializer blocks run after the superclass constructor returned (JLS 12.5), and the 26.1.2 RecipeProvider
     * constructor assigns `items` first (`this.items = registries.lookupOrThrow(Registries.ITEM)`), so such an
     * initializer reads the provider's own lookup through `this.items`. A lambda keeps `this`; an anonymous class body,
     * a static initializer or any other declaration does not, and has no lookup here.
     */
    private fun initializerLookup(call: com.github.javaparser.ast.expr.Expression): String? {
        var child: com.github.javaparser.ast.Node = call
        var node = call.parentNode.orElse(null)
        while (node != null) {
            when (node) {
                is ObjectCreationExpr -> if (node.anonymousClassBody.orElse(null)?.any { it === child } == true) return null
                is com.github.javaparser.ast.body.FieldDeclaration, is com.github.javaparser.ast.body.InitializerDeclaration -> {
                    val static = (node as? com.github.javaparser.ast.body.FieldDeclaration)?.isStatic
                        ?: (node as com.github.javaparser.ast.body.InitializerDeclaration).isStatic
                    val type = node.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
                    return if (!static && !type.isInterface && runCatching { extendsRecipeProvider(type) }.getOrDefault(false)) "this.items" else null
                }
                is com.github.javaparser.ast.body.BodyDeclaration<*> -> return null
            }
            child = node
            node = node.parentNode.orElse(null)
        }
        return null
    }

    /**
     * NeoForge 1.21.1 `common.data.AdvancementProvider` and its `AdvancementGenerator` are gone in 26.1.2; their type
     * rule maps them onto the generated LegacyAdvancementProvider (the vanilla provider with each generator mapped by
     * `toSubProvider(helper)`, as 1.21.1 did). A generator's `builder.save(saver, id, existingFileHelper)` (NeoForge
     * IAdvancementBuilderExtension, removed with the helper) becomes the generated `save(builder, saver, id, helper)`,
     * which keeps the 1.21.1 parent check and generated-file tracking; receiver and arguments keep their order.
     */
    private fun planAdvancementProviders(project: Path, unit: CompilationUnit, actions: MutableList<() -> Unit>, reprints: MutableList<Expression>) {
        val provider = "net.neoforged.neoforge.common.data.AdvancementProvider"
        if (unit.imports.any { it.nameAsString == provider || it.nameAsString.startsWith("$provider.") } ||
            unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any { it.nameWithScope.startsWith(provider) }) {
            advancementProviders = true
            generatedResources = true
        }
        val helper = "com.modporter.generated.${modId(project)}.v2612.datagen.LegacyAdvancementProvider"
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "save" || call.arguments.size != 3 || !call.scope.isPresent) continue
            if (!mayBelongTo(call, setOf("net.minecraft.advancements.Advancement.Builder", "net.neoforged.neoforge.common.extensions.IAdvancementBuilderExtension"))) continue
            val resolved = Neo2612Resolution.method(call, sourceTypes)
            if (resolved.declaringType().qualifiedName != "net.neoforged.neoforge.common.extensions.IAdvancementBuilderExtension" ||
                resolved.getParam(2).type.describe() != existingFileHelper) continue
            advancementProviders = true
            generatedResources = true
            val replacement = MethodCallExpr(StaticJavaParser.parseExpression(helper), "save")
            actions += {
                val scope = call.scope.get()
                val arguments = call.arguments.toList()
                call.replace(replacement)
                replacement.addArgument(scope)
                arguments.forEach { replacement.addArgument(it) }
            }
            reprints += replacement
        }
    }

    /** The declaration an initializer call sits in, for the fail-closed report: `static field AllAdvancements.TRAIN_TRACK`. */
    private fun initializerOwner(call: com.github.javaparser.ast.expr.Expression): String {
        val declaration = call.findAncestor(com.github.javaparser.ast.body.BodyDeclaration::class.java).orElse(null) ?: return "no declaration"
        val type = (declaration.parentNode.orElse(null) as? com.github.javaparser.ast.body.TypeDeclaration<*>)?.nameAsString ?: "an anonymous or local class"
        return when (declaration) {
            is com.github.javaparser.ast.body.FieldDeclaration -> {
                // The variable whose initializer holds the call (one declaration may declare many).
                val variable = call.findAncestor(com.github.javaparser.ast.body.VariableDeclarator::class.java).orElse(null)
                    ?.takeIf { found -> declaration.variables.any { it === found } }?.nameAsString ?: declaration.variables.joinToString { it.nameAsString }
                "${if (declaration.isStatic) "static " else ""}field $type.$variable"
            }
            is com.github.javaparser.ast.body.InitializerDeclaration -> "${if (declaration.isStatic) "static " else ""}initializer of $type"
            is com.github.javaparser.ast.body.ConstructorDeclaration -> "constructor of $type"
            else -> "a ${declaration.javaClass.simpleName} of $type"
        }
    }

    private fun lookup(method: MethodDeclaration): String {
        val signature = method.resolve().qualifiedSignature
        needsLookup[signature]?.let { return it + if (signature in needsRegistries) ".lookupOrThrow(net.minecraft.core.registries.Registries.ITEM)" else "" }
        return if (provider(method)) "this.items" else providedLookup(method) ?: throw IllegalArgumentException("Datagen lookup has no source transport: $method")
    }

    private fun registryContext(call: Expression): String? = datagenStacks?.constructorContext(call)
        ?: datagenStacks?.fieldContext(call) ?: callbackLookup(call, fullContext = true)
        ?: call.findAncestor(MethodDeclaration::class.java).orElse(null)?.let { method ->
            val signature = method.resolve().qualifiedSignature
            if (signature in needsRegistries) needsLookup[signature]
            else if (provider(method)) "this.registries"
            else providedLookup(method)?.let { lookup ->
                val suffix = ".lookupOrThrow(net.minecraft.core.registries.Registries.ITEM)"
                lookup.takeIf { it.endsWith(suffix) }?.removeSuffix(suffix)
            }
        } ?: if (initializerLookup(call) == "this.items") "this.registries" else null

    private val advancementSubProvider = "net.minecraft.data.advancements.AdvancementSubProvider"
    fun ingredientValueLookup(call: Expression): String? = datagenStacks?.constructorContext(call)?.let { "$it.lookupOrThrow(net.minecraft.core.registries.Registries.ITEM)" }
        ?: callbackLookup(call) ?: call.findAncestor(MethodDeclaration::class.java).orElse(null)?.let { method -> runCatching { lookup(method) }.getOrNull() }
        ?: initializerLookup(call)
    private val advancementGenerator = "net.neoforged.neoforge.common.data.AdvancementProvider.AdvancementGenerator"

    /**
     * The item lookup of an advancement sub-provider's `generate(HolderLookup.Provider registries, ...)`: the vanilla
     * AdvancementProvider#run passes the registries its future completed with to every sub-provider, and NeoForge
     * 1.21.1 AdvancementGenerator#toSubProvider forwards them unchanged; so `registries.lookupOrThrow(Registries.ITEM)`
     * is that data run's item lookup when the parameter is never reassigned.
     */
    private fun providedLookup(method: MethodDeclaration): String? {
        libraryFieldLookup(method)?.let { return it }
        if (method.nameAsString != "generate" || method.isStatic || method.parameters.isEmpty()) return null
        val registries = method.getParameter(0)
        if (runCatching { registries.type.resolve().describe() }.getOrNull() != "net.minecraft.core.HolderLookup.Provider") return null
        val declaring = runCatching { method.resolve().declaringType() }.getOrNull() ?: return null
        val ancestors = runCatching { declaring.allAncestors.map { it.qualifiedName }.toSet() }.getOrDefault(emptySet())
        val overrides = advancementSubProvider in ancestors && method.parameters.size == 2 || advancementGenerator in ancestors && method.parameters.size == 3
        if (!overrides || method.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == registries.nameAsString }) return null
        return "${registries.nameAsString}.lookupOrThrow(net.minecraft.core.registries.Registries.ITEM)"
    }

    /**
     * A library callback whose 26.1.2 signature takes no lookup, while the library hands the data run's registries to the
     * override through a field it assigns before calling it. The override keeps its 26.1.2 signature and reads that lookup.
     *
     * - NeoForge `common.data.GlobalLootModifierProvider#start()`: 26.1.2 declares `protected HolderLookup.Provider registries`
     *   (GlobalLootModifierProvider.java:35) and `protected abstract void start()` (:48); `run(CachedOutput)` composes on the
     *   registries future and `run(CachedOutput, HolderLookup.Provider)` assigns `this.registries = registries` and then calls
     *   `start()` (:51-57). 1.21.1 has the same contract (:40, :61, :64-70). So inside `start()`, `this.registries` is the
     *   provider the data run's future completed with, the same lookup every other provider of that run receives.
     *
     * The field must be the library's own (no project type of the hierarchy declares a field of that name) and nothing in the
     * project may assign it, so it holds the value the library assigned.
     */
    private data class LibraryFieldLookup(val owner: String, val method: String?, val field: String, val finalField: Boolean = false)
    private val libraryFieldLookups = listOf(
        LibraryFieldLookup("net.neoforged.neoforge.common.data.GlobalLootModifierProvider", "start", "registries", finalField = false),
        LibraryFieldLookup("net.minecraft.data.loot.BlockLootSubProvider", null, "registries", finalField = true),
        LibraryFieldLookup("net.minecraft.data.loot.EntityLootSubProvider", null, "registries", finalField = true)
    )

    private fun libraryFieldLookup(method: MethodDeclaration): String? {
        if (method.isStatic) return null
        val declaring = runCatching { method.resolve().declaringType() }.getOrNull() ?: return null
        val ancestors = runCatching { declaring.allAncestors.map { it.qualifiedName }.toSet() }.getOrDefault(emptySet())
        val contract = libraryFieldLookups.firstOrNull {
            it.owner in ancestors && (it.method == null || (it.method == method.nameAsString && method.parameters.isEmpty()))
        } ?: return null
        val fields = runCatching { declaring.allFields.filter { it.name == contract.field } }.getOrNull() ?: return null
        if (fields.size != 1 || runCatching { fields.single().declaringType().qualifiedName }.getOrNull() != contract.owner) return null
        if (!contract.finalField) {
            val assigned = sourceUnits.any { unit -> unit.findAll(AssignExpr::class.java).any { assignment ->
                val target = assignment.target
                (target is NameExpr && target.nameAsString == contract.field || target is FieldAccessExpr && target.nameAsString == contract.field) &&
                    runCatching {
                        val resolved = if (target is NameExpr) target.resolve() else (target as FieldAccessExpr).resolve()
                        resolved.isField && resolved.asField().declaringType().qualifiedName == contract.owner
                    }.getOrDefault(true)
            } }
            if (assigned) return null
        }
        return "this.${contract.field}.lookupOrThrow(net.minecraft.core.registries.Registries.ITEM)"
    }

    private var deferrals: Neo2612DeferredAdvancements? = null
    private var advancementProviders = false
    private var advancementRecorder = false
    private var legacyItemModelGenerators = false

    fun prepare(project: Path, parser: JavaParser, types: TypeSolver) {
        expectedPromotedReads.clear()
        sourceTypes = types
        trims = null
        trimMaterials = emptyMap()
        legacyItemModelGenerators = false
        faceLightMixins = false
        itemLayerTranslucentMixin = false
        emissivity = false
        itemEmissive = false
        itemLayerRenderType = false
        val java = project.resolve("src/main/java")
        if (!java.isDirectory()) return
        val units = Files.walk(java).use { paths -> paths.filter { it.isRegularFile() && it.extension == "java" }.sorted()
            .map { parser.parse(it).result.orElseThrow() }.toList() }
        // Item predicates built while a class initializes and saved only by a data run are deferred into that run.
        sourceUnits = units
        methodsByName = null
        callbackLookupCache.clear()
        callbackLookupFullCache.clear()
        promotableFields.clear()
        promotableByDeclSite.clear()
        activePromotedFields.clear()
        keptPromotedFields.clear()
        fieldSeeds.clear()
        val deferred = Neo2612DeferredAdvancements(project, units, types).also { it.analyze() }
        deferrals = deferred
        // Advancement icons built as ItemStacks become ItemStackTemplates from the source where their flow is proven.
        val icons = Neo2612AdvancementIcons(units, types) { call -> deferred.recorded(call) }.also { it.analyze() }
        advancementIcons = icons
        val builders = Neo2612DualContextRecipeBuilders(project)
        dualContextBuilders = builders
        datagenStacks = Neo2612DatagenStacks(units, types,
            { method -> provider(method) || providedLookup(method) != null }, { call -> callbackLookup(call) != null },
            { creation -> icons.exempt(creation) || builders.handlesAllocation(creation) },
            ClientContracts.isLibrary(project)).also { it.analyze() }
        analyzeBootstrapStacks(units, types) { creation -> icons.exempt(creation) || builders.handlesAllocation(creation) }
        // ItemStacks built while a class initializes, before 26.1.2 binds item components (runtime sub-family).
        val started = System.nanoTime()
        earlyStacks = Neo2612EarlyItemStacks(units, types, ClientContracts.isLibrary(project),
            listOf("src/main/resources", "src/generated/resources").map { project.resolve(it) }, icons::exempt, project).also { it.analyze() }
        // Diagnostics for partial ports, whose report notes are dropped with their errors.
        if (System.getenv("MODPORTER_DEBUG_EARLY_STACKS") != null) earlyStacks?.let { stacks ->
            System.err.println("[early-stacks] analysis took ${(System.nanoTime() - started) / 1_000_000} ms")
            icons.notes().forEach { System.err.println("[icons] PROOF ${it.text}") }
            icons.failures.forEach { System.err.println("[icons] KEPT $it") }
            stacks.notes().forEach { System.err.println("[early-stacks] PROOF ${it.text}") }
            stacks.errors().forEach { System.err.println("[early-stacks] FAIL $it") }
        }
        // 1.21.1 TrimMaterial#create calls and their armour material override parameters (the armour family leaves them to it).
        trims = Neo2612TrimMaterials().also { it.analyze(units, types, project) }
        // This project's 1.21.1 trim materials (the resource pass reports their errors): the vanilla icon mixin and the data run's selects.
        trimMaterials = runCatching {
            Neo2612TrimMaterials().materials(listOf(project.resolve("src/main/resources"), project.resolve("src/generated/resources")) + Neo2612CarriedOutputs.roots(project))
        }.getOrDefault(emptyMap())
        if (deferred.any) advancementRecorder = true
        // A library's tag-ingredient carriers defer their tag to the readers that bring a data run's lookup.
        if (ClientContracts.isLibrary(project)) carriers = Neo2612LookupCarriers(units, types).also { it.analyze() }
        preparePromotableFields(project, units, types)
        fun markOne(method: MethodDeclaration, fullContext: Boolean): Boolean {
            if (fullContext) datagenStacks?.requireMethod(method)
            if (provider(method) || providedLookup(method) != null) return false
            val signature = method.resolve().qualifiedSignature
            val upgraded = fullContext && needsRegistries.add(signature)
            if (signature in needsLookup) return upgraded
            candidateDeclarations[signature] = method
            val names = method.parameters.map { it.nameAsString }.toSet() + method.findAll(NameExpr::class.java).map { it.nameAsString }
            var name = "modporterItems"
            var suffix = 0
            while (name in names) name = "modporterItems${++suffix}"
            needsLookup[signature] = name
            return true
        }
        // An overriding method and the project methods it overrides or is overridden by share one call shape: a call of any of
        // them may dispatch to each, so they all take the lookup together (a library method among them fails closed below).
        fun mark(method: MethodDeclaration, fullContext: Boolean = false): Boolean = family(method).fold(false) { changed, member -> markOne(member, fullContext) || changed }
        for ((expression, method) in datagenStacks?.methodSeeds.orEmpty()) {
            seeds += expression to method
            mark(method, true)
        }
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in setOf("of", "shaped", "shapeless", "smelting", "generic", "fromValues", "smithingTrim")) continue
            if (!mayBelongTo(call, lookupOwners)) continue
            if (builders.tagLookup(call) != null) continue
            val method = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            val promoField = if (method == null) enclosingPromotedField(call) else null
            if (method == null && promoField == null) continue
            val owner = try { declaringOwner(call) } catch (failure: RuntimeException) {
                // A static receiver named by a type that resolves nowhere cannot be a lookup owner, which all resolve.
                if (unresolvedStaticScope(call)) continue else throw failure
            }
            val requires = owner == "net.minecraft.advancements.critereon.ItemPredicate.Builder" && call.nameAsString == "of" ||
                owner in setOf("net.minecraft.data.recipes.ShapedRecipeBuilder", "net.minecraft.data.recipes.ShapelessRecipeBuilder") ||
                owner == "net.minecraft.data.recipes.SimpleCookingRecipeBuilder" &&
                    (call.nameAsString == "smelting" && call.arguments.size == 5 || call.nameAsString == "generic" && call.arguments.size == 7) ||
                owner == smithingTrimBuilder && call.nameAsString == "smithingTrim" && call.arguments.size == 4 ||
                owner == "net.minecraft.world.item.crafting.Ingredient" && call.nameAsString == "fromValues" &&
                    call.findAll(ObjectCreationExpr::class.java).any { it.type.nameAsString == "TagValue" } ||
                owner == "net.minecraft.world.item.crafting.Ingredient" && call.arguments.size == 1 &&
                    Neo2612Resolution.type(call.getArgument(0), sourceTypes).describe().startsWith("net.minecraft.tags.TagKey<")
            val fullContext = (owner == "net.minecraft.data.recipes.SimpleCookingRecipeBuilder" || owner == smithingTrimBuilder) && requires
            if (!requires || callbackLookup(call, fullContext) != null || deferred.covers(call) || carriers?.covers(call) == true) continue
            if (method == null) {
                if (fullContext || call.nameAsString == "fromValues" || (owner == "net.minecraft.world.item.crafting.Ingredient" && inWorldSite(call, deferred))) continue
                val pf = promoField!!
                fieldSeeds += call to pf.key
                activePromotedFields += pf.key
                for (read in pf.reads) {
                    if (callbackLookup(read) != null) continue
                    val enclosing = read.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                    mark(enclosing, false)
                }
                continue
            }
            if (call.nameAsString == "fromValues" && jeiRuntime(method, units) == null) continue
            if (owner == "net.minecraft.world.item.crafting.Ingredient" && inWorldSite(call, deferred)) continue
            if (owner == "net.minecraft.world.item.crafting.Ingredient" && jeiRuntime(method, units) == null) {
                runtimeCandidates[siteKey(call)] = call
                continue
            }
            seeds += call to method
            directLookupSeeds += method.resolve().qualifiedSignature
            mark(method, fullContext)
        }
        // A static has call is inlined with its context's item lookup: a provider callback's, else its method's (threaded like a
        // factory site), else a provider instance initializer's; a static initializer has none.
        for (call in staticHasCalls(units)) {
            if (callbackLookup(call) != null) continue
            val method = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            if (method == null) {
                if (initializerLookup(call) == null) {
                    softErrors += "1.21.1 static RecipeProvider#has at ${siteKey(call)} is evaluated in ${initializerOwner(call)}, which has no data run's item " +
                        "lookup for the 26.1.2 predicate (RecipeProvider#has reads the provider's own `items`, RecipeProvider.java:779-789): $call"
                    skippedSites += siteKey(call)
                }
                continue
            }
            seeds += call to method
            directLookupSeeds += method.resolve().qualifiedSignature
            mark(method)
        }
        // Library-boundary reads: this library's carrier readers and the members a linked library's datagen contract names.
        val boundary = boundaryNames()
        if (boundary.isNotEmpty()) for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in boundary || !boundaryLookup(call)) continue
            val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            if (callbackLookup(call) != null || deferred.covers(call)) continue
            seeds += call to method
            directLookupSeeds += method.resolve().qualifiedSignature
            mark(method)
        }
        var changed: Boolean
        do {
            changed = datagenStacks?.propagate { expression, method ->
                if (seeds.none { it.first === expression }) seeds += expression to method
                mark(method, true)
            } == true
            if (needsLookup.isEmpty()) break
            val names = needsLookup.keys.map { it.substringBefore('(').substringAfterLast('.') }.toSet()
            val owners = needsLookup.keys.map { it.substringBefore('(').substringBeforeLast('.') }.toSet()
            for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in names }) {
                if (!mayBelongTo(call, owners)) continue
                // Only a call with the arity of a marked helper can be that helper.
                val arities = needsLookup.keys.filter { it.substringBefore('(').substringAfterLast('.') == call.nameAsString }
                    .map { parameterCount(it) }
                if (needsLookup.keys.none { it.contains("...") } && call.arguments.size !in arities) continue
                val target = methodOf(call)
                if (target == null) {
                    if (unresolvedReaches.add(siteKey(call))) softErrors += "Cannot resolve `$call` at ${siteKey(call)}, which may call a datagen helper " +
                        "that takes the data run's item lookup (${needsLookup.keys.filter { it.substringBefore('(').substringAfterLast('.') == call.nameAsString }.joinToString()})"
                    continue
                }
                if (target.qualifiedSignature !in needsLookup) continue
                if (callbackLookup(call, target.qualifiedSignature in needsRegistries) != null) continue
                val parent = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                // Initializers outside a recipe provider are no data-run context; the data-run proof below reports them.
                if (parent == null) {
                    if (target.qualifiedSignature in needsRegistries && datagenStacks?.requireConstructor(call) == true) changed = true
                    if (target.qualifiedSignature !in needsRegistries) {
                        enclosingPromotedField(call)?.let { pf ->
                            if (activePromotedFields.add(pf.key)) changed = true
                            for (read in pf.reads) {
                                if (callbackLookup(read) != null) continue
                                val enclosing = read.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                                if (mark(enclosing, false)) changed = true
                            }
                        }
                    }
                    continue
                }
                if (jeiRuntime(parent, units) == null) {
                    runtimeCandidates[siteKey(call)] = call
                    continue
                }
                changed = mark(parent, target.qualifiedSignature in needsRegistries) || changed
            }
            // A reference that names exactly one lookup-taking helper becomes a lambda passing its context's lookup, so the
            // method declaring it needs that lookup just as a call there would.
            for (unit in units) for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier in names }) {
                if (referencedHelper(reference) == null || callbackLookup(reference, referencedSignature(reference) in needsRegistries) != null) continue
                val parent = reference.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
                if (jeiRuntime(parent, units) == null) continue
                changed = mark(parent, referencedSignature(reference) in needsRegistries) || changed
            }
        } while (changed)
        pruneToDataRun(project, units, deferred)
        for (unit in units) for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (reference.identifier in needsLookup.keys.map { it.substringBefore('(').substringAfterLast('.') } && mayNameMarkedHelper(reference)) {
                val helper = referencedHelper(reference)
                val parent = reference.findAncestor(MethodDeclaration::class.java).orElse(null)
                if (helper != null && (callbackLookup(reference) != null || parent != null && runCatching { lookup(parent) }.isSuccess ||
                        parent == null && initializerLookup(reference) != null)) {
                    referenceLambdas[siteKey(reference)] = helper
                    continue
                }
                val reasons = runtimeReasons.filterKeys { it.substringBefore('(').substringAfterLast('.') == reference.identifier }.values
                throw IllegalArgumentException("Datagen helper method reference requires explicit lookup capture: $reference" +
                    if (reasons.isEmpty()) "" else "; runtime tag-ingredient construction is not proven: ${reasons.joinToString("; ")}")
            }
        }
        // Proven after the fixpoint, against the final set of lookup-taking helpers.
        for ((key, call) in runtimeCandidates) {
            if (key in skippedSites) continue
            // A helper the data-run scope dropped (also called outside the data run) is reported there; its runtime site waits.
            val callee = runCatching { Neo2612Resolution.method(call, sourceTypes) }.getOrNull()
            if (callee != null && callee.declaringType().qualifiedName != "net.minecraft.world.item.crafting.Ingredient" && callee.qualifiedSignature !in needsLookup &&
                softErrors.any { callee.qualifiedSignature in it }) {
                skippedSites += key
                continue
            }
            runtimeSites[key] = provenRuntimeSite(call, deferred)
        }
    }

    /** Unresolvable calls that may reach a lookup-taking helper, reported once each. */
    private val unresolvedReaches = HashSet<String>()

    /** The method [call] invokes: resolved, else the single candidate an unqualified call can name ([unqualifiedTarget]). */
    private fun methodOf(call: MethodCallExpr): com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration? =
        runCatching { Neo2612Resolution.method(call, sourceTypes) }.getOrNull() ?: unqualifiedTarget(call)

    /**
     * The method an unqualified call names when overload resolution cannot type its arguments (a lambda parameter of a builder
     * chain): JLS 15.12.1 searches the innermost enclosing type that has a member method of the call's name, and 15.12.2 can only
     * choose among its methods of that name; with exactly one fixed-arity method signature of the call's arity there (and no
     * static import of the name, nor an anonymous or local type on the way, whose members this does not model), the compiled
     * source invokes that method. Its most derived declaration in that type is returned.
     */
    private fun unqualifiedTarget(call: MethodCallExpr): com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration? {
        if (call.scope.isPresent) return null
        val unit = call.findCompilationUnit().orElse(null) ?: return null
        if (unit.imports.any { it.isStatic && (it.isAsterisk || it.name.identifier == call.nameAsString) }) return null
        var node = call.parentNode.orElse(null)
        while (node != null) {
            if (node is ObjectCreationExpr && node.anonymousClassBody.isPresent || node is com.github.javaparser.ast.stmt.LocalClassDeclarationStmt) return null
            val declaration = node as? com.github.javaparser.ast.body.TypeDeclaration<*>
            if (declaration != null) {
                val type = runCatching { declaration.resolve() }.getOrNull() ?: return null
                val named = runCatching { type.allMethods.filter { it.name == call.nameAsString }.map { it.declaration } }.getOrNull() ?: return null
                if (named.isNotEmpty()) {
                    if (named.any { it.hasVariadicParameter() }) return null
                    val candidates = named.filter { it.numberOfParams == call.arguments.size }
                    if (candidates.map { it.signature }.distinct().size != 1) return null
                    return candidates.firstOrNull { runCatching { it.declaringType().qualifiedName == type.qualifiedName }.getOrDefault(false) } ?: candidates.first()
                }
            }
            node = node.parentNode.orElse(null)
        }
        return null
    }

    /** Method references that become lambdas passing their context's lookup, by position: the helper's source arity. */
    private val referenceLambdas = linkedMapOf<String, Int>()

    /**
     * The source arity of the one lookup-taking helper [reference] names, or null. Only `Type::staticHelper` and
     * `this::helper` qualify: neither evaluates a receiver when the function is created, so `(a, ..) -> Type.helper(lookup, a, ..)`
     * (or `this.helper(..)`) evaluates exactly what the reference evaluates when applied, plus the lookup, which is a final
     * value of the context (a threaded parameter, which nothing reassigns, or a recipe provider's final `items`). The type
     * must declare or inherit a single method of that name, so the reference cannot denote another overload.
     */
    private fun referencedHelper(reference: MethodReferenceExpr): Int? = referencedMethod(reference)?.numberOfParams

    private fun referencedSignature(reference: MethodReferenceExpr): String? = referencedMethod(reference)?.qualifiedSignature

    private fun referencedMethod(reference: MethodReferenceExpr): com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration? {
        val scope = reference.scope
        if (scope !is TypeExpr && !(scope is ThisExpr && scope.typeName.isEmpty)) return null
        // A parameterized type is no qualifier of a static call.
        if (scope is TypeExpr && (scope.type as? com.github.javaparser.ast.type.ClassOrInterfaceType)?.typeArguments?.isPresent != false) return null
        val type = runCatching { if (scope is TypeExpr) scope.type.resolve() else Neo2612Resolution.type(scope, sourceTypes) }.getOrNull()
            ?.takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null) ?: return null
        val methods = runCatching { type.allMethods.filter { it.name == reference.identifier }.map { it.declaration }.distinctBy { it.qualifiedSignature } }.getOrNull() ?: return null
        val method = methods.singleOrNull() ?: return null
        if (method.qualifiedSignature !in needsLookup || method.isStatic != (scope is TypeExpr) || method.hasVariadicParameter()) return null
        return method
    }

    // ---- Data-run scope --------------------------------------------------------------------------------------------------

    /** Lookup-requiring factory calls outside provider callbacks, with the method holding them. */
    private val seeds = mutableListOf<Pair<Expression, MethodDeclaration>>()
    private class PromotedField(
        val key: String,
        val ownerQname: String,
        val declSiteKey: String,
        val helperName: String,
        val paramName: String,
        val reads: List<Expression>,
        val readSiteKeys: Set<String>
    )
    private val promotableFields = linkedMapOf<String, PromotedField>()
    private val promotableByDeclSite = linkedMapOf<String, PromotedField>()
    private val activePromotedFields = linkedSetOf<String>()
    private val keptPromotedFields = linkedSetOf<String>()
    private val fieldSeeds = mutableListOf<Pair<Expression, String>>()
    private var datagenStacks: Neo2612DatagenStacks? = null
    private var bootstrapStackSites = emptyMap<String, String>()
    private var bootstrapStacksUsed = false
    private var defaultsRequired = false
    fun requireDefaults() { defaultsRequired = true }
    private var dualContextBuilders: Neo2612DualContextRecipeBuilders? = null
    private val candidateDeclarations = linkedMapOf<String, MethodDeclaration>()
    /** Failures that leave the rest of the pass running, so its other gates stay visible. */
    private val softErrors = mutableListOf<String>()
    /** Lookup sites outside the data run that receive no lookup (reported in [softErrors]). */
    private val skippedSites = HashSet<String>()

    fun errors(): List<String> = softErrors.toList()

    private var earlyStacks: Neo2612EarlyItemStacks? = null
    private var advancementIcons: Neo2612AdvancementIcons? = null
    private var trims: Neo2612TrimMaterials? = null
    private var trimMaterials: Map<String, Neo2612TrimMaterials.Material> = emptyMap()

    /** The generated client mixin that draws this project's trim materials on vanilla armour icons as 1.21.1 did, or null. */
    fun trimCasesMixin(): Neo2612GeneratedMixins.Mixin? = trims?.casesMixin(trimMaterials)

    /** 1.21.1 TrimMaterial#create sites without a proven 26.1.2 transport. */
    fun trimErrors(): List<String> = trims?.errors().orEmpty()

    /** Whether [node] lies in a type the trim material rule rewrites (the armour family skips it). */
    fun trimOwned(node: com.github.javaparser.ast.Node): Boolean = trims?.owns(node) == true

    /** Class initializations that construct ItemStacks with no proven time after item component binding. */
    fun stackTimingErrors(): List<String> = earlyStacks?.errors().orEmpty().let { errors ->
        // Why an advancement icon stayed an ItemStack, beside the construction it leaves unproven.
        val kept = advancementIcons?.failures.orEmpty()
        if (errors.isEmpty() || kept.isEmpty()) errors else errors.map { error ->
            if ("advancement" in error.lowercase()) "$error; advancement icon templates: ${kept.take(3).joinToString("; ")}" else error
        }
    }

    fun notes(): List<com.modporter.core.pipeline.ReportNote> = earlyStacks?.notes().orEmpty() + advancementIcons?.notes().orEmpty() + trims?.notes().orEmpty() +
        inWorldNotes.map { com.modporter.core.pipeline.ReportNote("Runtime tag ingredients", it) } +
        uncalledApiNotes.map { com.modporter.core.pipeline.ReportNote("Datagen lookup threading", it) } +
        carriers?.notes().orEmpty().map { com.modporter.core.pipeline.ReportNote("Library datagen contracts", it) } +
        publicThreaded.values.map { entry -> com.modporter.core.pipeline.ReportNote("Library datagen contracts",
            "${entry.owner}#${entry.method}(${entry.parameters.joinToString()}) takes the caller's data-run item lookup as a new first parameter; " +
                "recorded in ${DatagenContracts.MANIFEST}, which consumer ports link") } +
        (if (blockStates && emissivity) listOf(com.modporter.core.pipeline.ReportNote("Model face light",
            if (faceLightMixins) {
                "Generated model faces with 1.21.1 emissivity(blockLight, skyLight): exact (15, 15) / (0, 0) emit 26.1.2 light_emission; " +
                    "partial or unequal lights emit modporter_block_light/modporter_sky_light and keep 1.21.1 per-component smooth lighting through LegacyQuadLightMixin"
            } else {
                "Generated model faces with 1.21.1 emissivity(blockLight, skyLight) of equal levels 0..15 are written as 26.1.2 neoforge_data " +
                    "light_emission of that level; unequal levels fail when the model is written (ElementBuilder). Platform-wide (11-18 library " +
                    "decision, vanilla 26.1.2 too): 1.21.1 raised the sub-level smooth light per component (IVertexConsumerExtension#applyBakedLighting), " +
                    "26.1.2 truncates the smooth light to whole levels before raising both components (LightCoordsUtil#lightCoordsWithEmission)"
            })) else emptyList())

    // ---- Library boundary -----------------------------------------------------------------------------------------------

    /** Tag-ingredient carriers of this library (library side), null for a mod. */
    private var carriers: Neo2612LookupCarriers? = null
    /** Datagen contracts of the linked libraries (consumer side); set before [prepare]. */
    var linkedContracts: List<DatagenContractEntry> = emptyList()
    /** Whether a unit inherits a linked library's model-generator replicas (Neo2612LinkedDatagenTypes; consumer side). */
    var linkedGenerators: (CompilationUnit) -> Boolean = { false }
    /** Library-side contracts of [Neo2612LibraryDatagen], written to the same manifest, and its generated sources. */
    var libraryContracts: () -> List<DatagenContractEntry> = { emptyList() }
    var libraryFiles: (Path) -> Map<Path, String> = { emptyMap() }
    /** Public library methods whose signature the lookup threading changed, by signature (library side). */
    private val publicThreaded = linkedMapOf<String, DatagenContractEntry>()
    private val boundaryFailures = HashSet<String>()

    /**
     * Contracts visible to this project: linked libraries, this library's public methods whose original signature was
     * threaded during [prepare], and contracts discovered by [Neo2612LibraryDatagen] while main sources are planned.
     * The latter two are live because secondary source sets are planned after main and may consume either contract.
     */
    private fun boundaryContracts(): List<DatagenContractEntry> =
        (linkedContracts + publicThreaded.values + libraryContracts())
            .groupBy { Triple(it.owner, it.method, it.parameters) }
            .map { (signature, entries) ->
                val distinct = entries.distinct()
                require(distinct.size == 1) {
                    "Conflicting datagen contracts for ${signature.first}#${signature.second}(${signature.third.joinToString()}): " +
                        distinct.joinToString()
                }
                distinct.single()
            }

    private fun boundaryNames(): Set<String> =
        carriers?.let { it.entries().filter { entry -> entry.kind == "materialize" }.map { entry -> entry.method } }.orEmpty().toSet() +
            boundaryContracts().map { it.method }

    private fun contract(call: MethodCallExpr): DatagenContractEntry? {
        val contracts = boundaryContracts()
        if (contracts.isEmpty()) return null
        val method = runCatching { Neo2612Resolution.method(call, sourceTypes) }.getOrNull() ?: return null
        val owner = runCatching { method.declaringType().qualifiedName }.getOrNull() ?: return null
        val parameters = (0 until method.numberOfParams).map { method.getParam(it).type.describe() }
        return contracts.firstOrNull { it.owner == owner && it.method == method.name && it.parameters == parameters }
    }

    /** Every type enclosing [method] is visible outside its package (public, or a member of an interface). */
    private fun publicType(method: MethodDeclaration): Boolean {
        var node = method.parentNode.orElse(null)
        while (node != null) {
            if (node is com.github.javaparser.ast.expr.ObjectCreationExpr) return false
            if (node is com.github.javaparser.ast.body.TypeDeclaration<*>) {
                val parent = node.parentNode.orElse(null)
                if (!node.isPublic && !(parent is ClassOrInterfaceDeclaration && parent.isInterface)) return false
            }
            node = node.parentNode.orElse(null)
        }
        return true
    }

    /** The receiver of [call] comes from a factory the contract lists as never holding a deferred value. */
    private fun concreteReceiver(call: MethodCallExpr, entry: DatagenContractEntry): Boolean {
        val receiver = call.scope.orElse(null) as? MethodCallExpr ?: return false
        val factory = runCatching { Neo2612Resolution.method(receiver, sourceTypes) }.getOrNull() ?: return false
        if (!factory.isStatic || runCatching { factory.declaringType().qualifiedName }.getOrNull() != entry.owner) return false
        val parameters = (0 until factory.numberOfParams).map { factory.getParam(it).type.describe() }
        return "${factory.name}(${parameters.joinToString(",")})" in entry.concrete
    }

    /**
     * Whether [call] needs its caller's data-run item lookup across a library boundary: a reader of this library's carriers,
     * a linked member that takes the lookup as a new first parameter, or a linked carrier accessor on a receiver that may hold
     * a deferred tag. A linked reader without a lookup overload on such a receiver fails closed.
     */
    private fun boundaryLookup(call: MethodCallExpr): Boolean {
        if (carriers?.reader(call) != null) return true
        val entry = contract(call) ?: return false
        return when (entry.kind) {
            "lookupParameter" -> true
            // Registries-taking members are passed their registries by Neo2612LibraryDatagen.
            "registriesParameter" -> false
            "materialize" -> !concreteReceiver(call, entry)
            else -> {
                if (!concreteReceiver(call, entry) && boundaryFailures.add(siteKey(call))) softErrors += "Library datagen contract: ${entry.owner}#${entry.method} " +
                    "at ${siteKey(call)} reads a deferred value of its library (materialized only with a data run's item lookup) and has no lookup-taking " +
                    "overload; only receivers from ${entry.concrete.joinToString()} keep the 1.21.1 call: $call"
                false
            }
        }
    }

    /**
     * Only a method the data run reaches may take the item lookup. Threading proposes every method holding a lookup site
     * and every caller of such a method; this keeps a proposed method only when it is referenced, and every reference
     * sits where a data run's lookup exists: a recipe provider's method or callback, a provider instance initializer, a
     * library callback whose lookup the library hands over (see [providedLookup]), another kept method, or a proven
     * runtime site (option A). That least fixpoint is the set of methods reachable only from the data run; a runtime
     * method (an entity's `registerGoals`, a runtime data generator, a public API nothing in the project calls) never
     * becomes a candidate and keeps its signature.
     *
     * What is left is reported without stopping the pass: a helper that both data runs and runtime code call (one
     * signature cannot serve both), and each lookup site in code the data run does not reach, which needs a runtime
     * transport. A kept method that overrides a library method fails closed: a new parameter would detach the override.
     */
    /**
     * [method] and every project method in an override relation with it, transitively: same name and arity, declaring types
     * related by subtyping, and parameter types equal after erasure (a type variable matches any type). Static and private
     * methods override nothing.
     */
    private fun family(method: MethodDeclaration): List<MethodDeclaration> {
        if (method.isStatic || method.isPrivate) return listOf(method)
        fun owner(member: MethodDeclaration) = (member.parentNode.orElse(null) as? com.github.javaparser.ast.body.TypeDeclaration<*>)
            ?.let { runCatching { it.resolve() }.getOrNull() }
        fun parameters(member: MethodDeclaration) = member.parameters.map { parameter ->
            runCatching { parameter.type.resolve().let { if (it.isTypeVariable) null else it.erasure().describe() } }.getOrNull()
        }
        fun related(a: MethodDeclaration, b: MethodDeclaration): Boolean {
            val first = owner(a) ?: return false
            val second = owner(b) ?: return false
            val subtype = runCatching {
                first.qualifiedName != second.qualifiedName && (first.allAncestors.any { it.qualifiedName == second.qualifiedName } ||
                    second.allAncestors.any { it.qualifiedName == first.qualifiedName })
            }.getOrDefault(false)
            return subtype && parameters(a).zip(parameters(b)).all { (x, y) -> x == null || y == null || x == y }
        }
        val byName = methodsByName ?: sourceUnits.flatMap { it.findAll(MethodDeclaration::class.java) }.groupBy { it.nameAsString }.also { methodsByName = it }
        val candidates = byName[method.nameAsString].orEmpty().filter { other ->
            other !== method && !other.isStatic && !other.isPrivate && other.parameters.size == method.parameters.size
        }
        val members = mutableListOf(method)
        var grown = true
        while (grown) {
            grown = false
            for (candidate in candidates) if (members.none { it === candidate } && members.any { related(it, candidate) }) { members += candidate; grown = true }
        }
        return members
    }

    private var methodsByName: Map<String, List<MethodDeclaration>>? = null

    /** Uncalled methods that take the data run's lookup anyway (lead decision 7), for the report. */
    private val uncalledApiNotes = mutableListOf<String>()

    /** Annotations that change nothing about who calls a method. */
    private val inertAnnotations = setOf("Deprecated", "Nullable", "NotNull", "Nonnull", "SuppressWarnings", "SafeVarargs", "Contract",
        "CanIgnoreReturnValue", "ApiStatus.Internal", "ApiStatus.Experimental", "ApiStatus.OverrideOnly", "ApiStatus.AvailableSince", "ParametersAreNonnullByDefault")

    /**
     * `@Generated` annotations whose `@Retention(SOURCE)` drops them from the class file, so no framework can dispatch by them:
     * javax.annotation.Generated (javax.annotation-api-1.3.2.jar sha256 e04ba5195bcd555d, javap) and
     * javax.annotation.processing.Generated (JDK 21.0.8 java.compiler, javap). Registrate's generated re-exports carry the first.
     */
    private val sourceRetainedAnnotations = setOf("javax.annotation.Generated", "javax.annotation.processing.Generated")

    private fun sourceRetained(annotation: AnnotationExpr): Boolean {
        val name = annotation.nameAsString
        if (name.substringAfterLast('.') != "Generated") return false
        val qualified = runCatching { annotation.resolve().qualifiedName }.getOrNull() ?: if ('.' in name) name else annotation.findCompilationUnit().map { unit ->
            unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == name }?.nameAsString
        }.orElse(null)
        return qualified in sourceRetainedAnnotations
    }

    /**
     * Whether a family no project code calls may take the lookup as a new first parameter (lead decision 7): a builder or helper
     * API of the project, which only code outside it could call. None of its methods may override or implement a library
     * method (the library would call it without a lookup) or carry an annotation a framework could dispatch by.
     */
    private fun uncalledApi(project: Path, members: List<MethodDeclaration>): Boolean = members.all { member ->
        libraryOverride(project, member) == null && member.annotations.all { it.nameAsString in inertAnnotations || it.nameAsString.substringAfterLast('.') in inertAnnotations ||
            sourceRetained(it) } &&
            runCatching {
                member.resolve().declaringType().allAncestors.filter { !declaredInProject(project, it.typeDeclaration.get()) }
                    .none { ancestor -> ancestor.typeDeclaration.get().declaredMethods.any { it.name == member.nameAsString && it.numberOfParams == member.parameters.size && !it.isStatic } }
            }.getOrDefault(false)
    }

    private fun pruneToDataRun(project: Path, units: List<CompilationUnit>, deferred: Neo2612DeferredAdvancements) {
        if (needsLookup.isEmpty()) return
        val names = needsLookup.keys.map { it.substringBefore('(').substringAfterLast('.') }.toSet()
        val direct = HashMap<String, MutableList<Expression>>()
        for (unit in units) {
            for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in names }) {
                val signature = methodOf(call)?.qualifiedSignature ?: continue
                if (signature in needsLookup) direct.getOrPut(signature) { mutableListOf() } += call
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier in names }) {
                referencedSignature(reference)?.let { direct.getOrPut(it) { mutableListOf() } += reference }
            }
        }
        // A call of any member of an override family may dispatch to every member: the family is kept or dropped as one.
        val families = HashMap<String, List<String>>()
        for (signature in needsLookup.keys) {
            if (signature in families) continue
            val declaration = candidateDeclarations[signature]
            val members = (declaration?.let { family(it) } ?: emptyList()).mapNotNull { member -> runCatching { member.resolve().qualifiedSignature }.getOrNull() }
                .filter { it in needsLookup }.ifEmpty { listOf(signature) }.let { if (signature in it) it else it + signature }
            members.forEach { families[it] = members }
        }
        val references = needsLookup.keys.associateWith { signature -> families.getValue(signature).flatMap { direct[it].orEmpty() } }
        val kept = HashSet<String>()
        fun dataRun(node: Expression): Boolean {
            if (datagenStacks?.constructorContext(node) != null) return true
            if (runCatching { callbackLookup(node) }.getOrNull() != null) return true
            val parent = node.findAncestor(MethodDeclaration::class.java).orElse(null)
                ?: return initializerLookup(node) != null || (enclosingPromotedField(node)?.key in keptPromotedFields)
            if (runCatching { provider(parent) || providedLookup(parent) != null }.getOrDefault(false)) return true
            return runCatching { parent.resolve().qualifiedSignature }.getOrNull() in kept
        }
        fun accepted(node: Expression) = siteKey(node) in runtimeCandidates || dataRun(node)
        // Families nothing in the project calls: public API of the project, which takes the lookup as callers outside it would.
        for (signature in needsLookup.keys) {
            if (signature in kept || references.getValue(signature).isNotEmpty()) continue
            val members = families.getValue(signature)
            val declarations = members.mapNotNull { candidateDeclarations[it] }
            if (declarations.size != members.size || !uncalledApi(project, declarations)) continue
            kept += members
            for (member in declarations) {
                val exported = member.isPublic && publicType(member) || member.isProtected && publicType(member)
                val kind = if (member.resolve().qualifiedSignature in needsRegistries) "registry context (HolderLookup.Provider)" else "item lookup (HolderGetter<Item>)"
                uncalledApiNotes += "${member.resolve().qualifiedSignature} takes the data run's $kind as a new first parameter " +
                    "although nothing in the project calls it: " + (if (!exported) "it is not visible outside the project, so no caller exists"
                    else if (ClientContracts.isLibrary(project)) "a public library member, recorded in ${DatagenContracts.MANIFEST} for consumer ports"
                    else "public API of a mod (not a library), which only third-party addon code could call")
            }
        }
        val calleesByCaller = HashMap<String, MutableSet<String>>()
        for ((calleeSig, exprs) in direct) for (expr in exprs) {
            val callerSig = expr.findAncestor(MethodDeclaration::class.java).orElse(null)
                ?.let { runCatching { it.resolve().qualifiedSignature }.getOrNull() } ?: continue
            calleesByCaller.getOrPut(callerSig) { HashSet() } += calleeSig
        }
        fun canDualOverloadStackFamily(rootFamily: List<String>): Boolean {
            if (ClientContracts.isLibrary(project) || earlyStacks?.errors()?.isNotEmpty() == true) return false
            val visited = HashSet<String>()
            val queue = java.util.ArrayDeque(rootFamily)
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                if (!visited.add(cur)) continue
                for (calleeSig in calleesByCaller[cur].orEmpty()) {
                    if (calleeSig in needsLookup && calleeSig !in visited) queue.addLast(calleeSig)
                }
                for (sib in families[cur].orEmpty()) {
                    if (sib !in visited) queue.addLast(sib)
                }
            }
            for (sig in visited) {
                if (sig in directLookupSeeds) return false
                val decl = candidateDeclarations[sig] ?: return false
                if (libraryOverride(project, decl) != null) return false
                val ownerNode = decl.parentNode.orElse(null) as? com.github.javaparser.ast.body.TypeDeclaration<*> ?: return false
                if (ownerNode.methods.any { it.nameAsString == decl.nameAsString && it.parameters.size == decl.parameters.size + 1 }) return false
                if (decl.findAll(ObjectCreationExpr::class.java).any { datagenStacks?.constructorContext(it) != null }) return false
                if (sig !in kept) {
                    val famSites = references.getValue(sig)
                    val famOutside = famSites.filterNot { accepted(it) }
                    if (famOutside.any { it is MethodReferenceExpr }) return false
                }
            }
            return true
        }
        do {
            var promoted = false
            do {
                var grown = false
                for (signature in needsLookup.keys) {
                    if (signature in kept) continue
                    val sites = references.getValue(signature)
                    if (sites.isNotEmpty() && sites.all { accepted(it) }) { kept += families.getValue(signature); grown = true }
                }
                for (fieldKey in activePromotedFields) {
                    if (fieldKey in keptPromotedFields) continue
                    val pf = promotableFields.getValue(fieldKey)
                    if (pf.reads.all { accepted(it) }) {
                        keptPromotedFields += fieldKey
                        grown = true
                    }
                }
            } while (grown)
            for (signature in needsLookup.keys) {
                if (signature in kept) continue
                val sites = references.getValue(signature)
                val outside = sites.filterNot { accepted(it) }
                if (sites.any { dataRun(it) } && outside.isNotEmpty() && canDualOverloadStackFamily(families.getValue(signature))) {
                    val members = families.getValue(signature)
                    kept += members
                    dualStackOverloads += members
                    outside.forEach { skippedSites += siteKey(it) }
                    promoted = true
                }
            }
        } while (promoted)
        for (signature in needsLookup.keys.toList()) {
            if (signature in kept) continue
            val sites = references.getValue(signature)
            val outside = sites.filterNot { accepted(it) }
            if (sites.any { dataRun(it) } && outside.isNotEmpty()) {
                val site = outside.first()
                val context = site.findAncestor(MethodDeclaration::class.java).orElse(null)?.let { runCatching { it.resolve().qualifiedSignature }.getOrNull() }
                    ?: initializerOwner(site)
                softErrors += "Datagen helper $signature is called by the data run and outside it (at ${siteKey(site)}, in $context, which the data run does " +
                    "not reach); one signature cannot both take the data run's item lookup and serve that caller" +
                    (runtimeReasons[context]?.let { "; not a proven runtime context: $it" } ?: "") +
                    if (context.contains("field") || context.contains("initializer")) deferredNote(deferred) else ""
                outside.forEach { skippedSites += siteKey(it) }
            }
            needsLookup.remove(signature)
        }
        for ((call, method) in seeds) {
            val signature = runCatching { method.resolve().qualifiedSignature }.getOrNull()
            if (signature in kept || runCatching { provider(method) || providedLookup(method) != null }.getOrDefault(false)) continue
            // A site inside a helper the data run also calls is covered by that helper's report.
            if (references[signature].orEmpty().any { dataRun(it) }) { skippedSites += siteKey(call); continue }
            skippedSites += siteKey(call)
            val reach = libraryOverride(project, method)?.let { "it overrides library method $it, which the library calls with no item lookup this rule pack proves" }
                ?: references[signature].orEmpty().firstOrNull()?.let { caller ->
                    "its callers run outside the data run, as in " + (caller.findAncestor(MethodDeclaration::class.java).orElse(null)
                        ?.let { runCatching { it.resolve().qualifiedSignature }.getOrNull() } ?: initializerOwner(caller)) + deferredNote(deferred)
                } ?: "nothing in the project calls it"
            softErrors += "Item lookup needed outside the data run at ${siteKey(call)} in $signature: the data run does not reach this method " +
                "($reach), so it takes no data-run lookup and keeps its signature; it needs a runtime transport: $call"
        }
        for ((call, fieldKey) in fieldSeeds) {
            if (fieldKey in keptPromotedFields) continue
            skippedSites += siteKey(call)
            softErrors += "Item lookup needed outside the data run at ${siteKey(call)} in static field $fieldKey: " +
                "at least one read runs outside the data run, so the static field cannot be promoted into the data run; it needs a runtime transport: $call"
        }
        for (signature in kept) {
            val method = candidateDeclarations[signature] ?: continue
            // A library's public signature change is never silent: its consumers' ports link it from the datagen manifest.
            if (ClientContracts.isLibrary(project) && method.isPublic && publicType(method)) {
                require(signature !in needsRegistries) { "Exported cooking helper $signature needs a full registry-context contract; an item-only lookupParameter contract cannot express it" }
                val resolved = method.resolve()
                publicThreaded[signature] = DatagenContractEntry(resolved.declaringType().qualifiedName, method.nameAsString,
                    (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }, "lookupParameter")
            }
            val overridden = libraryOverride(project, method)
            require(overridden == null) {
                "Datagen lookup would change the signature of ${method.nameAsString}, which overrides library method $overridden" +
                    if (runtimeReasons.isEmpty()) "" else "; runtime tag-ingredient construction is not proven: ${runtimeReasons.values.joinToString("; ")}"
            }
        }
    }

    /** The library method an `@Override` method overrides (a new parameter would detach it), or null. */
    private fun libraryOverride(project: Path, method: MethodDeclaration): String? {
        if (!method.isAnnotationPresent("Override")) return null
        val resolved = runCatching { method.resolve() }.getOrNull()
        val erasures = resolved?.let { m -> (0 until m.numberOfParams).map { m.getParam(it).type.erasure().describe() } }
        return runCatching { method.resolve().declaringType().allAncestors.filter { !declaredInProject(project, it.typeDeclaration.get()) }
            .flatMap { ancestor -> ancestor.typeDeclaration.get().declaredMethods.filter { m ->
                m.name == method.nameAsString && m.numberOfParams == method.parameters.size &&
                    (erasures == null || (0 until m.numberOfParams).all { i -> m.getParam(i).type.erasure().describe() == erasures[i] })
            } }
            .firstOrNull()?.qualifiedSignature }.getOrNull()
    }

    private fun deferredNote(deferred: Neo2612DeferredAdvancements) =
        if (deferred.failures.isEmpty()) "" else "; deferral into the data run is not proven: ${deferred.failures.joinToString("; ")}"

    private fun planReferenceLambdas(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            val arity = referenceLambdas[siteKey(reference)] ?: continue
            val parent = reference.findAncestor(MethodDeclaration::class.java).orElse(null)
            val registry = (if (referencedSignature(reference) in needsRegistries) registryContext(reference)
                else callbackLookup(reference) ?: parent?.let { lookup(it) } ?: initializerLookup(reference))
                ?: throw IllegalArgumentException("Datagen helper method reference has no lookup in its context: $reference")
            val context = reference.findAncestor(com.github.javaparser.ast.body.BodyDeclaration::class.java).orElse(null)
            val taken = context?.findAll(com.github.javaparser.ast.expr.SimpleName::class.java)?.map { it.identifier }?.toSet() ?: emptySet()
            var prefix = "modporterArg"
            var suffix = 0
            while (taken.any { it.startsWith(prefix) }) prefix = "modporterArg${++suffix}_"
            val parameters = (0 until arity).map { "$prefix$it" }
            val receiver = if (reference.scope is TypeExpr) reference.scope.toString() else "this"
            val lambda = StaticJavaParser.parseExpression<Expression>("(${parameters.joinToString(", ")}) -> $receiver.${reference.identifier}(" +
                (listOf(registry) + parameters).joinToString(", ") + ")")
            actions += { reference.replace(lambda) }
        }
    }

    // ---- Runtime tag ingredients (option A: construct at use) ----------------------------------------------------------

    /** Call sites, by position, that receive the runtime item registry instead of a data-run lookup. */
    private val runtimeSites = linkedMapOf<String, String>()
    private val runtimeCandidates = linkedMapOf<String, MethodCallExpr>()
    /** Why a method that a method reference names is not a proven runtime context, for the fail-closed report. */
    private val runtimeReasons = linkedMapOf<String, String>()
    private val runtimeRegistry = "net.minecraft.core.registries.BuiltInRegistries.ITEM"
    private val jeiPlugin = "mezz.jei.api.IModPlugin"

    private fun siteKey(node: com.github.javaparser.ast.Node): String = node.findCompilationUnit().map { unit ->
        unit.packageDeclaration.map { it.nameAsString }.orElse("") + ":" + (unit.primaryTypeName.orElse(null) ?: unit.types.firstOrNull()?.nameAsString ?: "")
    }.orElse("") + "@" + node.range.get().let { "${it.begin.line}:${it.begin.column}-${it.end.line}:${it.end.column}" }

    /**
     * Null when [method] is a proven runtime context that constructs tag ingredients at use (option A), else why not.
     *
     * 26.1.2 `Ingredient.of(HolderSet)` needs the tag's named set, which `BuiltInRegistries.ITEM` has only after a data load
     * (server load or reload) or a client join bound its tags; 1.21.1 `Ingredient.of(TagKey)` resolved lazily. Construction
     * at use is equal only when it runs after that binding. JEI 26.1.2 proves it for its plugin callbacks: JeiStarter's
     * constructor calls only `onConfigManagerAvailable`, and every `register*` callback and `onRuntimeAvailable` runs in
     * `JeiStarter#start` (PluginLoader), which StartEventObserver runs after `ClientPlayerNetworkEvent.LoggingIn` (fired in
     * the play phase, after `ClientConfigurationPacketListenerImpl#handleConfigurationFinished` bound the client's tags, or
     * after the integrated server's load bound them) and runs again on every `RecipesReceivedEvent`, which a reload sends
     * after the tag update (PlayerList#reloadResources). After the first binding the item registry's tags are only rebound,
     * never unbound (only mod loading unfreezes with cleared tags).
     *
     * So [method] qualifies when it is static or private, is never called directly, and every method reference naming it
     * is evaluated inside such a callback of a JEI plugin (directly or through private instance methods called only from
     * there): the function cannot run before the callback created it. A method callable by other mods must also be unable
     * to complete normally without a client level, as in 1.21.1 (`Minecraft.getInstance().level` dereferenced on every
     * normally completing path), so no other caller could construct the ingredient before the client bound its tags.
     */
    private fun jeiRuntime(method: MethodDeclaration, units: List<CompilationUnit>): String? {
        val signature = runCatching { method.resolve().qualifiedSignature }.getOrNull() ?: return "unresolved method $method"
        return runtimeVerdicts.getOrPut(signature) { java.util.Optional.ofNullable(jeiRuntimeVerdict(method, signature, units)) }.orElse(null)
    }

    private val runtimeVerdicts = HashMap<String, java.util.Optional<String>>()
    private var sourceUnits: List<CompilationUnit> = emptyList()
    private var referencedNames: Set<String>? = null

    private fun jeiRuntimeVerdict(method: MethodDeclaration, signature: String, units: List<CompilationUnit>): String? {
        fun reason(text: String): String = text.also { runtimeReasons[signature] = "${method.nameAsString}: $it" }
        // Only a method that a method reference may name can be a runtime root; everything else keeps the data-run threading.
        val names = referencedNames ?: units.flatMap { unit -> unit.findAll(MethodReferenceExpr::class.java).map { it.identifier } }.toSet().also { referencedNames = it }
        if (method.nameAsString !in names) return "no method reference names it"
        val references = mutableListOf<MethodReferenceExpr>()
        for (unit in units) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != method.nameAsString || call.arguments.size != method.parameters.size) continue
                val target = runCatching { Neo2612Resolution.method(call, sourceTypes).qualifiedSignature }.getOrNull()
                if (target == null || target == signature) return reason("it is called directly at ${siteKey(call)}")
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                if (reference.identifier != method.nameAsString) continue
                val type = runCatching {
                    when (val scope = reference.scope) {
                        is com.github.javaparser.ast.expr.TypeExpr -> scope.type.resolve()
                        else -> Neo2612Resolution.type(scope, sourceTypes)
                    }
                }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
                val named = type == null || runCatching { type.allMethods.any { it.name == method.nameAsString && it.declaration.qualifiedSignature == signature } }.getOrDefault(true)
                if (named) references += reference
            }
        }
        if (references.isEmpty()) return "no method reference names it"
        if (!method.isStatic && !method.isPrivate) return reason("it is overridable")
        for (reference in references) jeiCallback(reference)?.let { return reason("the method reference at ${siteKey(reference)} $it") }
        if (!method.isPrivate && !requiresClientLevel(method)) {
            return reason("other mods may call it, and it completes normally without a client level, before item tags are bound")
        }
        runtimeReasons.remove(signature)
        return null
    }

    private val jeiStartCallbacks = setOf("registerItemSubtypes", "registerFluidSubtypes", "registerIngredients", "registerSlotDisplayInterpreters",
        "registerExtraIngredients", "registerIngredientAliases", "registerAdvancedSearch", "registerModInfo", "registerCategories",
        "registerVanillaCategoryExtensions", "registerRecipes", "registerRecipeTransferHandlers", "registerRecipeCatalysts", "registerGuiHandlers",
        "registerAdvanced", "registerRuntime", "onRuntimeAvailable")

    /** Null when [node] is evaluated only inside a JEI plugin start callback (see [jeiRuntime]), else why not. */
    private fun jeiCallback(node: com.github.javaparser.ast.Node): String? {
        val enclosing = node.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return "is not inside a method"
        val type = enclosing.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return "is inside an anonymous or local type"
        if (!implementsJeiPlugin(type)) return "is not inside a JEI plugin"
        val visited = HashSet<String>()
        fun started(method: MethodDeclaration): String? {
            if (method.isStatic) return "is reached from static method ${method.nameAsString}"
            if (method.nameAsString in jeiStartCallbacks && !method.isPrivate) return null
            if (!method.isPrivate) return "is reached from ${method.nameAsString}, which is no JEI start callback"
            if (!visited.add(method.nameAsString + "/" + method.parameters.size)) return null
            val unit = method.findCompilationUnit().orElse(null) ?: return "has no compilation unit"
            val signature = runCatching { method.resolve().qualifiedSignature }.getOrNull() ?: return "cannot resolve ${method.nameAsString}"
            if (unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == method.nameAsString }) return "escapes through a reference to ${method.nameAsString}"
            val calls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == method.nameAsString && it.arguments.size == method.parameters.size }
                .filter { call -> runCatching { Neo2612Resolution.method(call, sourceTypes).qualifiedSignature }.getOrNull().let { it == null || it == signature } }
            if (calls.isEmpty()) return "is reached from ${method.nameAsString}, which nothing calls"
            for (call in calls) {
                val caller = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return "is reached from an initializer"
                if (caller.parentNode.orElse(null) !== type) return "is reached from outside the plugin type"
                started(caller)?.let { return it }
            }
            return null
        }
        return started(enclosing)
    }

    private fun implementsJeiPlugin(type: ClassOrInterfaceDeclaration): Boolean {
        val resolved = runCatching { type.resolve().allAncestors.any { it.qualifiedName == jeiPlugin } }.getOrNull()
        if (resolved != null) return resolved
        // Without the JEI API on the source classpath, the declared interface's import names it.
        val unit = type.findCompilationUnit().orElse(null) ?: return false
        return type.implementedTypes.any { implemented ->
            implemented.nameWithScope == jeiPlugin || implemented.nameAsString == "IModPlugin" && unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == jeiPlugin }
        }
    }

    /**
     * Whether every normally completing execution of [method] dereferences `Minecraft.getInstance().level`: the access is
     * the receiver of a member access, outside lambdas, conditionals, short-circuit operands, switches and anonymous
     * bodies, in a top-level statement that only straight-line statements precede.
     */
    private fun requiresClientLevel(method: MethodDeclaration): Boolean {
        val statements = method.body.orElse(null)?.statements ?: return false
        for (statement in statements) {
            val dereferenced = statement.findAll(FieldAccessExpr::class.java).any { access ->
                access.nameAsString == "level" &&
                    runCatching { access.resolve().let { it.isField && it.asField().declaringType().qualifiedName == "net.minecraft.client.Minecraft" } }.getOrDefault(false) &&
                    (access.scope as? MethodCallExpr)?.let { it.nameAsString == "getInstance" && it.arguments.isEmpty() } == true &&
                    access.parentNode.orElse(null).let { parent -> parent is MethodCallExpr && parent.scope.orElse(null) === access || parent is FieldAccessExpr && parent.scope === access } &&
                    generateSequence(access.parentNode.orElse(null)) { it.parentNode.orElse(null) }.takeWhile { it !== statement }.none { node ->
                        node is LambdaExpr || node is ConditionalExpr || node is com.github.javaparser.ast.expr.SwitchExpr ||
                            node is BinaryExpr && node.operator in setOf(BinaryExpr.Operator.AND, BinaryExpr.Operator.OR) ||
                            node is ObjectCreationExpr && node.anonymousClassBody.isPresent || node is com.github.javaparser.ast.body.BodyDeclaration<*>
                    }
            }
            if (dereferenced) return true
            if (statement !is com.github.javaparser.ast.stmt.ExpressionStmt) return false
        }
        return false
    }

    /**
     * 1.21.1 `RecipeProvider.has(ItemLike)`, `has(MinMaxBounds.Ints, ItemLike)` and `has(TagKey)` are static and build their
     * predicate without a lookup (`inventoryTrigger(ItemPredicate.Builder.item().of(x))`, with `.withCount(count)` for the counted
     * form; RecipeProvider.java:701-719 of the 1.21.1 NeoForge sources); 26.1.2 declares them as protected instance methods reading the provider's own item lookup (`of(this.items, x)`,
     * RecipeProvider.java:779-789). A call keeps its meaning as that instance call where it is unqualified or `this`/`super`-qualified
     * in an instance method of a recipe provider subclass (outside any anonymous or local class, whose `this` is another object).
     * Every other call (a static helper, a static re-export such as Registrate's) is returned here: it is inlined with the item
     * lookup of its context (lead decision 4, [staticHasInline]); a context the data run does not reach takes no lookup and fails
     * closed through the data-run scope.
     */
    private fun staticHasCalls(units: List<CompilationUnit>): List<MethodCallExpr> {
        val inlined = mutableListOf<MethodCallExpr>()
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "has" || call.arguments.size !in 1..2) continue
            val method = runCatching { Neo2612Resolution.method(call, sourceTypes) }.getOrNull() ?: continue
            if (runCatching { method.declaringType().qualifiedName }.getOrNull() != recipeProvider || !method.isStatic) continue
            val scope = call.scope.orElse(null)
            val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            val owner = enclosing?.parentNode?.orElse(null) as? ClassOrInterfaceDeclaration
            val nested = generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }.takeWhile { it !== enclosing }
                .any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent || it is com.github.javaparser.ast.stmt.LocalClassDeclarationStmt }
            val instance = enclosing != null && !enclosing.isStatic && owner != null && !nested && runCatching { extendsRecipeProvider(owner) }.getOrDefault(false) &&
                (scope == null || scope is ThisExpr || scope is com.github.javaparser.ast.expr.SuperExpr)
            if (instance) continue
            val parameters = (0 until method.numberOfParams).map { runCatching { method.getParam(it).type.erasure().describe() }.getOrNull() }
            if (parameters !in staticHasForms) {
                softErrors += "1.21.1 static RecipeProvider#has at ${siteKey(call)} resolves to an unknown overload (${parameters.joinToString()}): $call"
                continue
            }
            staticHasSites[siteKey(call)] = parameters.size
            inlined += call
        }
        return inlined
    }

    /** The 1.21.1 static RecipeProvider#has overloads, by erased parameter types (RecipeProvider.java, 1.21.1 NeoForge sources). */
    private val staticHasForms = setOf(listOf("net.minecraft.world.level.ItemLike"), listOf("net.minecraft.tags.TagKey"),
        listOf("net.minecraft.advancements.critereon.MinMaxBounds.Ints", "net.minecraft.world.level.ItemLike"))

    /** Static `RecipeProvider.has` calls outside a provider's instance methods, by position: their arity. */
    private val staticHasSites = linkedMapOf<String, Int>()

    /**
     * Inlines a static `has` call at [call] with the item lookup [registry] of its context (lead decision 4): 1.21.1
     * `inventoryTrigger(ItemPredicate.Builder.item().of(x))` becomes 26.1.2
     * `InventoryChangeTrigger.TriggerInstance.hasItems(ItemPredicate.Builder.item().of(lookup, x))`. 26.1.2 `hasItems(Builder...)`
     * and `hasItems(ItemPredicate...)` (InventoryChangeTrigger.java:61-68) have the bodies of RecipeProvider's protected
     * `inventoryTrigger` overloads (RecipeProvider.java:791-799; the same criterion, built from each builder in order), and are
     * public, so the call compiles outside a recipe provider. `of(lookup, x)` is the expression the 26.1.2 instance `has` evaluates
     * with its own `items` (RecipeProvider.java:779-789). The counted form sets the count before the item (`withCount(count).of(..)`):
     * both setters only assign their own field and return the builder (ItemPredicate.java:44-57), so the builder state is
     * `of(..).withCount(..)`'s while the arguments keep their 1.21.1 evaluation order (count, then item). The argument nodes move
     * into the new call, which is reprinted after every rule ran.
     */
    private fun staticHasInline(call: MethodCallExpr, registry: String, reprints: MutableList<Expression>): () -> Unit {
        val counted = call.arguments.size == 2
        val replacement = StaticJavaParser.parseExpression<MethodCallExpr>("net.minecraft.advancements.criterion.InventoryChangeTrigger.TriggerInstance.hasItems(" +
            "net.minecraft.advancements.criterion.ItemPredicate.Builder.item()${if (counted) ".withCount(null)" else ""}.of($registry, null))")
        reprints += replacement
        return {
            val arguments = call.arguments.toList()
            check(call.replace(replacement)) { "cannot inline the static RecipeProvider#has call $call" }
            val of = replacement.getArgument(0) as MethodCallExpr
            of.setArgument(1, arguments.last())
            if (counted) (of.scope.orElseThrow() as MethodCallExpr).setArgument(0, arguments.first())
        }
    }

    /** Report notes of the in-world tag ingredient sites ([inWorldSite]). */
    private val inWorldNotes = mutableListOf<String>()

    /**
     * Whether `Ingredient.of(tag)` at [call] is constructed in a level, after item tags are bound, and becomes
     * `Ingredient.of(BuiltInRegistries.ITEM.getOrThrow(tag))` (lead decision 6). Every path to the site must end at an in-world
     * root of [Neo2612EarlyItemStacks] (an entity or goal callback, a level callback, a running server's event..): a level exists
     * only after a server data load bound the registry's tags (WorldLoader), or on a client after its join bound them, and
     * binding never reverts. The tag must be one every data load defines, so `getOrThrow` cannot fail where 1.21.1 resolved an
     * absent tag lazily to nothing: the project's own data defines it, or the 26.1.2 vanilla data pack does
     * (vanilla-item-tags.json). 1.21.1 `Ingredient.of(TagKey)` resolved the tag when first used and cached the items, while the
     * 26.1.2 ingredient tests the bound named set; vanilla's own tag ingredients (tempt and food goals) changed the same way, so
     * this is a platform change, reported per site. A site proven in a level whose tag is not proven defined fails closed.
     */
    private fun inWorldSite(call: MethodCallExpr, deferred: Neo2612DeferredAdvancements): Boolean {
        val stacks = earlyStacks ?: return false
        if (call.arguments.size != 1 || runCatching { stacks.inWorldOf(call) }.getOrElse { "analysis failed" } != null) return false
        val argument = call.getArgument(0)
        val tag = vanillaItemTag(argument) ?: runCatching { deferred.constantItemTag(argument) }.getOrElse { failure ->
            softErrors += "Runtime tag ingredient at ${siteKey(call)} is constructed in a level, after item tags are bound, but its tag is not " +
                "proven defined in every data load: ${failure.message}: $call"
            skippedSites += siteKey(call)
            return true
        }
        runtimeSites[siteKey(call)] = runtimeRegistry
        inWorldNotes += "`$call` at ${siteKey(call)} is constructed only in a level, after item tags are bound, and becomes " +
            "Ingredient.of($runtimeRegistry.getOrThrow(..)) of #$tag: 1.21.1 resolved the tag when the ingredient was first used and kept " +
            "those items, while 26.1.2 tests the bound tag on each use (as vanilla 26.1.2 tag ingredients of tempt and food goals do)"
        return true
    }

    private val vanillaItemTags: Pair<Map<String, String>, Set<String>> by lazy {
        val document = kotlinx.serialization.json.Json.parseToJsonElement(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/vanilla-item-tags.json"))
            .bufferedReader().use { it.readText() }).let { it as kotlinx.serialization.json.JsonObject }
        val constants = (document.getValue("constants") as kotlinx.serialization.json.JsonObject).mapValues { (it.value as kotlinx.serialization.json.JsonPrimitive).content }
        val defined = (document.getValue("defined") as kotlinx.serialization.json.JsonArray).map { (it as kotlinx.serialization.json.JsonPrimitive).content }.toSet()
        constants to defined
    }

    /** The id of the vanilla `ItemTags` constant [expression] names when the 26.1.2 vanilla data pack defines that tag, else null. */
    private fun vanillaItemTag(expression: Expression): String? {
        val declaration = runCatching {
            when (expression) {
                is FieldAccessExpr -> Neo2612Resolution.field(expression, sourceTypes)
                is NameExpr -> expression.resolve()
                else -> null
            }
        }.getOrNull()?.takeIf { it.isField }?.asField() ?: return null
        if (runCatching { declaration.declaringType().qualifiedName }.getOrNull() != "net.minecraft.tags.ItemTags") return null
        val (constants, defined) = vanillaItemTags
        return constants[declaration.name]?.takeIf { it in defined }
    }

    /**
     * Proves one runtime site and returns its lookup: a direct `Ingredient.of(TagKey)`, or a call of a lookup-taking helper
     * whose only lookup use is `Ingredient.of(TagKey)` over constants or its own never-reassigned parameters. Every tag the
     * site can construct is a constant the project's data defines, so the runtime registry has it bound.
     */
    private fun provenRuntimeSite(call: MethodCallExpr, deferred: Neo2612DeferredAdvancements): String {
        fun fail(detail: String): Nothing = throw IllegalArgumentException("Runtime tag ingredient at ${siteKey(call)} is not proven: $detail: $call")
        val resolved = runCatching { Neo2612Resolution.method(call, sourceTypes) }.getOrNull() ?: fail("unresolved call")
        if (resolved.declaringType().qualifiedName == "net.minecraft.world.item.crafting.Ingredient") {
            runCatching { deferred.constantItemTag(call.getArgument(0)) }.onFailure { fail(it.message ?: "tag") }
            return runtimeRegistry
        }
        if (resolved.qualifiedSignature !in needsLookup) fail("the callee takes no lookup")
        val helper = (resolved as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserMethodDeclaration)?.wrappedNode
            ?: fail("the helper has no project source")
        if (!helper.isStatic && !helper.isPrivate && !helper.isFinal) {
            val owner = resolved.declaringType().qualifiedName
            val overridden = sourceUnits.any { unit -> unit.findAll(MethodDeclaration::class.java).any { other ->
                other !== helper && other.nameAsString == helper.nameAsString && other.parameters.size == helper.parameters.size &&
                    runCatching { other.resolve().declaringType().allAncestors.any { it.qualifiedName == owner } }.getOrDefault(true)
            } }
            if (overridden) fail("the helper ${helper.nameAsString} is overridden")
        }
        if (helper.parameters.any { it.isVarArgs }) fail("the helper has a variable arity")
        var ingredients = 0
        for (inner in helper.findAll(MethodCallExpr::class.java)) {
            if (inner.nameAsString !in setOf("of", "shaped", "shapeless") && inner.nameAsString !in needsLookup.keys.map { it.substringBefore('(').substringAfterLast('.') }) continue
            val target = runCatching { Neo2612Resolution.method(inner, sourceTypes) }.getOrNull() ?: fail("unresolved helper call ${inner.nameAsString}")
            val owner = target.declaringType().qualifiedName
            if (target.qualifiedSignature in needsLookup) fail("the helper passes its lookup on to ${inner.nameAsString}")
            if (owner == "net.minecraft.advancements.critereon.ItemPredicate.Builder" || owner == "net.minecraft.data.recipes.ShapedRecipeBuilder" ||
                owner == "net.minecraft.data.recipes.ShapelessRecipeBuilder") fail("the helper builds a data-run value with its lookup")
            if (owner != "net.minecraft.world.item.crafting.Ingredient" || inner.arguments.size != 1 ||
                runCatching { Neo2612Resolution.type(inner.getArgument(0), sourceTypes).describe() }.getOrNull()?.startsWith("net.minecraft.tags.TagKey<") != true) continue
            ingredients++
            val argument = inner.getArgument(0)
            val parameter = (argument as? NameExpr)?.let { name -> helper.parameters.indexOfFirst { it.nameAsString == name.nameAsString } } ?: -1
            val value = if (parameter >= 0) {
                if (helper.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == (argument as NameExpr).nameAsString }) fail("the helper reassigns its tag parameter")
                call.getArgument(parameter)
            } else argument
            runCatching { deferred.constantItemTag(value) }.onFailure { fail(it.message ?: "tag") }
        }
        if (ingredients == 0) fail("the helper constructs no tag ingredient")
        return runtimeRegistry
    }

    /**
     * Whether a method reference can denote a helper that now takes the item lookup. Only a reference whose receiver type
     * is known and has no method of that name needing the lookup (declared or inherited) is cleared; anything else fails closed.
     */
    private fun mayNameMarkedHelper(reference: MethodReferenceExpr): Boolean {
        val type = runCatching {
            when (val scope = reference.scope) {
                is com.github.javaparser.ast.expr.TypeExpr -> scope.type.resolve()
                else -> Neo2612Resolution.type(scope, sourceTypes)
            }
        }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType() ?: return true
        val declaration = type.typeDeclaration.orElse(null) ?: return true
        val methods = runCatching { declaration.allMethods.filter { it.name == reference.identifier } }.getOrNull() ?: return true
        return methods.any { usage -> runCatching { usage.declaration.qualifiedSignature }.getOrNull().let { it == null || it in needsLookup } }
    }

    /** The 21.1 ModelProvider's compile-time folder constants keep their literal resource path components. */
    private fun planModelFolders(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val modelProvider = "$generators.ModelProvider"
        if (unit.imports.none { it.nameAsString.startsWith(modelProvider) } && !unit.toString().contains(modelProvider)) return
        val folders = mapOf("BLOCK_FOLDER" to "block", "ITEM_FOLDER" to "item")
        val staticImports = unit.imports.filter { it.isStatic && !it.isAsterisk &&
            it.nameAsString.substringBeforeLast('.') == modelProvider && it.nameAsString.substringAfterLast('.') in folders }
        val reads = mutableListOf<Pair<Expression, String>>()
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            val folder = folders[access.nameAsString] ?: continue
            if (access.scope.toString() !in setOf("ModelProvider", modelProvider)) continue
            val field = access.resolve()
            if (!field.isField || field.asField().declaringType().qualifiedName != modelProvider) continue
            require(!JavaParserFactory.getContext(access.scope, sourceTypes).solveSymbol(access.scope.toString().substringBefore('.')).isSolved) {
                "Model folder constant is read through an evaluated receiver: $access"
            }
            reads += access to folder
        }
        if (staticImports.isNotEmpty() || unit.imports.any { it.isStatic && it.isAsterisk && it.nameAsString == modelProvider }) {
            for (name in unit.findAll(NameExpr::class.java)) {
                val folder = folders[name.nameAsString] ?: continue
                val field = name.resolve()
                if (field.isField && field.asField().declaringType().qualifiedName == modelProvider) reads += name to folder
            }
        }
        reads.forEach { (access, folder) -> actions += { check(access.replace(StringLiteralExpr(folder))) } }
        staticImports.forEach { imported -> actions += { imported.remove() } }
        val classImport = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == modelProvider }
        if (classImport != null && reads.isNotEmpty()) actions += {
            if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "ModelProvider" } &&
                unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).none { it.nameAsString == "ModelProvider" }) {
                classImport.remove()
            }
        }
    }

    /** A custom provider that writes JSON directly under the old data-pack recipe directory. */
    private fun planPackOutputRecipePaths(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        fun concatenatedParts(expression: Expression): List<Expression> =
            if (expression is BinaryExpr && expression.operator == BinaryExpr.Operator.PLUS) {
                concatenatedParts(expression.left) + concatenatedParts(expression.right)
            } else listOf(expression)

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "resolve" || call.arguments.size != 1) continue
            val root = call.scope.orElse(null) as? MethodCallExpr ?: continue
            if (root.nameAsString != "getOutputFolder" || root.arguments.isNotEmpty()) continue
            val parts = concatenatedParts(call.getArgument(0))
            if ((parts.firstOrNull() as? StringLiteralExpr)?.asString() != "data/" ||
                (parts.lastOrNull() as? StringLiteralExpr)?.asString() != ".json") continue
            val legacy = parts.filterIsInstance<StringLiteralExpr>().singleOrNull {
                it.asString().startsWith("/recipes/") && it.asString().endsWith("/")
            } ?: continue
            if (runCatching { root.resolve().declaringType().qualifiedName }.getOrNull() != packOutput ||
                runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() != "java.nio.file.Path") continue
            val target = "/recipe/" + legacy.asString().removePrefix("/recipes/")
            actions += { legacy.setValue(target) }
        }
    }

    fun plan(project: Path, unit: CompilationUnit, reprints: MutableList<Expression>,
             earlyFieldReads: MutableList<() -> Unit>, onPromotedRead: (Expression) -> Unit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        planModelFolders(unit, actions)
        planPackOutputRecipePaths(unit, actions)
        // A unit inheriting a linked library's model-generator replicas names that library's (Neo2612LinkedDatagenTypes).
        val isLinked = linkedGenerators(unit)
        val generatorImports = unit.imports.filter { it.nameAsString.startsWith(generators) }.takeUnless { isLinked }.orEmpty()
        val generatorAncestors = if (!isLinked) {
            unit.findAll(ClassOrInterfaceDeclaration::class.java).flatMap { decl ->
                runCatching { decl.resolve().allAncestors.map { it.qualifiedName } }.getOrDefault(emptyList())
            }.toSet()
        } else emptySet()
        val inheritsBlockStates = "$generators.BlockStateProvider" in generatorAncestors
        val inheritsItemModels = "$generators.ItemModelProvider" in generatorAncestors
        if (generatorImports.isNotEmpty() || inheritsBlockStates || inheritsItemModels) itemModels = true
        if (inheritsBlockStates || generatorImports.any { imported -> imported.isAsterisk ||
                imported.nameAsString.removePrefix("$generators.").substringBefore('.') in blockStateTypes }) blockStates = true
        val genWildcards = generatorImports.filter { !it.isStatic && it.isAsterisk &&
            it.nameAsString in setOf(generators, "$generators.loaders") }
        if (genWildcards.isNotEmpty() && !linkedGenerators(unit)) {
            val datagenPkg = "com.modporter.generated.${modId(project)}.v2612.datagen"
            actions += {
                val hasTargetWildcard = unit.imports.any { !it.isStatic && it.isAsterisk && it.nameAsString == datagenPkg }
                genWildcards.forEachIndexed { idx, imp ->
                    if (hasTargetWildcard || idx > 0) imp.remove() else imp.setName(datagenPkg)
                }
            }
        }
        if (generatorImports.isNotEmpty() && unit.findAll(MethodCallExpr::class.java).any { it.nameAsString == "emissivity" && it.arguments.size == 2 }) emissivity = true
        if (generatorImports.isNotEmpty() && unit.findAll(MethodCallExpr::class.java).any { it.nameAsString == "emissive" && it.arguments.size >= 3 }) itemEmissive = true
        if (generatorImports.isNotEmpty() && unit.findAll(MethodCallExpr::class.java).any { it.nameAsString == "renderType" && it.arguments.size >= 2 }) itemLayerRenderType = true
        if (unit.imports.any { it.nameAsString == conditionBuilder || it.isAsterisk && !it.isStatic && it.nameAsString == conditionBuilder.substringBeforeLast('.') }) conditionBuilders = true
        if (unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any { type ->
                type.nameAsString in setOf("ResourceType", "IResourceType") && type.scope.map { it.nameAsString == "ExistingFileHelper" }.orElse(false) } ||
            unit.imports.any { it.nameAsString.startsWith("$existingFileHelper.") }) generatedResources = true
        planExistingFileHelper(project, unit, actions)
        planIdentifierSerializer(project, unit, actions, reprints)
        planAdvancementProviders(project, unit, actions, reprints)
        planDatapackLookupBridge(project, unit, actions)
        planEntityLootKnownTypes(unit, actions)
        val itemModelGenerators = "net.minecraft.data.models.ItemModelGenerators"
        if (!Neo2612EntityRendering.isMixinUnit(unit) && (unit.imports.any {
                it.nameAsString == itemModelGenerators || it.nameAsString.startsWith("$itemModelGenerators.") ||
                    it.isAsterisk && !it.isStatic && it.nameAsString == "net.minecraft.data.models"
            } || unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any {
                it.nameWithScope == itemModelGenerators || it.nameWithScope.startsWith("$itemModelGenerators.")
            } || unit.findAll(FieldAccessExpr::class.java).any { it.toString() == itemModelGenerators || it.toString().startsWith("$itemModelGenerators.") })) {
            legacyItemModelGenerators = true
        }
        deferrals?.let { actions += it.plan(unit, "com.modporter.generated.${modId(project)}.v2612.datagen.LegacyAdvancementRecorder", reprints) }
        advancementIcons?.let { actions += it.plan(unit, "com.modporter.generated.${modId(project)}.v2612.datagen.LegacyIconStack", reprints) }
        earlyStacks?.let { actions += it.plan(unit, reprints) }
        carriers?.let { actions += it.plan(unit, reprints) }
        trims?.let { actions += it.plan(unit, reprints) }
        val boundary = boundaryNames()
        val requiredNames = needsLookup.keys.map { it.substringBefore('(').substringAfterLast('.') }.toSet()
        val owners = lookupOwners + needsLookup.keys.map { it.substringBefore('(').substringBeforeLast('.') }
        for (method in unit.findAll(MethodDeclaration::class.java).filter { it.nameAsString in requiredNames }) {
            val signature = method.resolve().qualifiedSignature
            needsLookup[signature]?.let { name ->
                val registryType = if (signature in needsRegistries) "net.minecraft.core.HolderLookup.Provider" else "net.minecraft.core.HolderGetter<net.minecraft.world.item.Item>"
                val makeDual = signature in dualStackOverloads
                actions += {
                    val forwarder = if (makeDual) {
                        val copy = MethodDeclaration()
                        method.modifiers.forEach { copy.addModifier(it.keyword) }
                        method.typeParameters.forEach { copy.addTypeParameter(it.clone()) }
                        copy.setType(method.type.clone())
                        copy.setName(method.nameAsString)
                        method.parameters.forEach { copy.addParameter(it.clone()) }
                        method.thrownExceptions.forEach { copy.addThrownException(it.clone()) }
                        val callArgs = listOf("($registryType) null") + method.parameters.map { it.nameAsString }
                        val callExpr = "${method.nameAsString}(${callArgs.joinToString(", ")})"
                        val stmt = if (method.type is com.github.javaparser.ast.type.VoidType) "$callExpr;" else "return $callExpr;"
                        copy.setBody(StaticJavaParser.parseBlock("{ $stmt }"))
                        copy
                    } else null
                    method.parameters.add(0, Parameter(StaticJavaParser.parseType(registryType), name))
                    // The lexical printer does not observe renames planned inside a method's return type arguments, and an
                    // equal replacement is no transition for it; pass through a different type to reattach the planned one.
                    val planned = StaticJavaParser.parseType(method.type.toString())
                    method.setType(com.github.javaparser.ast.type.VoidType())
                    method.setType(planned)
                    if (forwarder != null) {
                        (method.parentNode.orElse(null) as? com.github.javaparser.ast.nodeTypes.NodeWithMembers<*>)?.addMember(forwarder)
                    }
                }
            }
        }
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface || !extendsRecipeProvider(type)) continue
            // A provider that is itself a DataProvider keeps its 1.21.1 identity (Neo2612LibraryDatagen, LegacyRecipeProvider).
            if (Neo2612LibraryDatagen.dataProviderIdentity(type.resolve(), project)) continue
            require(type.typeParameters.isEmpty() && type.methods.none { it.nameAsString in setOf("modporterRunner", "getName") }) {
                "Recipe provider has a custom runner identity contract: ${type.nameAsString}"
            }
            val runners = mutableListOf<() -> String>()
            for (constructor in type.constructors) {
                val transport = recipeProviderTransport(constructor)
                val (output, registries) = transport
                actions += {
                    constructor.getParameter(output).setType("net.minecraft.core.HolderLookup.Provider").setName("modporterRegistries")
                    constructor.getParameter(registries).setType("net.minecraft.data.recipes.RecipeOutput").setName("modporterRecipeOutput")
                    val invocation = constructor.body.getStatement(0) as ExplicitConstructorInvocationStmt
                    invocation.arguments.filterIsInstance<NameExpr>().forEach { argument ->
                        if (argument.nameAsString == transport.outputName) argument.setName("modporterRegistries")
                        if (argument.nameAsString == transport.registriesName) argument.setName("modporterRecipeOutput")
                    }
                }
                if (!type.isAbstract) runners += {
                    // Rendered after the type rules ran, so the remaining parameters carry their target types.
                    val parameters = constructor.parameters.mapIndexed { index, parameter ->
                        val declared = when (index) {
                            output -> "net.minecraft.data.PackOutput"
                            registries -> "java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider>"
                            else -> parameter.type.toString()
                        }
                        val name = when (index) { output -> transport.outputName; registries -> transport.registriesName; else -> parameter.nameAsString }
                        "$declared${if (parameter.isVarArgs) "..." else ""} $name"
                    }
                    val arguments = constructor.parameters.mapIndexed { index, parameter ->
                        when (index) { output -> "modporterLookup"; registries -> "modporterRecipes"; else -> parameter.nameAsString }
                    }
                    """
                    public static net.minecraft.data.DataProvider modporterRunner(${parameters.joinToString(", ")}) {
                        return new net.minecraft.data.recipes.RecipeProvider.Runner(${transport.outputName}, ${transport.registriesName}) {
                            @Override protected net.minecraft.data.recipes.RecipeProvider createRecipeProvider(net.minecraft.core.HolderLookup.Provider modporterLookup,
                                    net.minecraft.data.recipes.RecipeOutput modporterRecipes) { return new ${type.nameAsString}(${arguments.joinToString(", ")}); }
                            @Override public String getName() { return "Recipes"; }
                        };
                    }
                    """.trimIndent()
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
            if (!type.isAbstract) {
                require(type.constructors.isNotEmpty()) { "Recipe provider needs an explicit constructor transport: ${type.nameAsString}" }
                actions += { runners.forEach { runner -> type.addMember(StaticJavaParser.parseMethodDeclaration(runner())) } }
            }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            // Establish type ownership without inferring unrelated constructor
            // arguments (notably nested wildcard lambdas in ordinary item code).
            val declaration = try {
                creation.type.resolve().asReferenceType().typeDeclaration.orElseThrow()
            } catch (failure: RuntimeException) {
                val enclosing = creation.scope.orElse(null)
                // The enclosing expression of `outer.new Inner()` and the type qualifier of
                // `new Descendant.Inner()` both look up a member type, including inherited declarations.
                val reference = if (enclosing != null) {
                    runCatching { Neo2612Resolution.type(enclosing, sourceTypes) }.getOrNull()?.takeIf { it.isReferenceType }
                        ?: Neo2612Resolution.referenceScopeWithErasure(enclosing, sourceTypes)?.takeIf { it.isReferenceType }
                } else {
                    val qualifier = creation.type.scope.orElse(null) ?: throw failure
                    runCatching { qualifier.resolve() }.getOrNull()?.takeIf { it.isReferenceType }
                } ?: throw failure
                val owner = reference.asReferenceType().typeDeclaration.orElseThrow { failure }
                val name = creation.type.nameAsString
                owner.internalTypes().singleOrNull { it.name == name } ?: owner.allAncestors
                    .flatMap { ancestor -> ancestor.typeDeclaration.orElseThrow { failure }.internalTypes() }
                    .filter { it.name == name }.distinctBy { it.qualifiedName }.singleOrNull()
                    ?: throw failure
            }
            if (declaration.allAncestors.none { it.qualifiedName == recipeProvider }) continue
            // Only concrete source providers of this project receive the generated runner.
            val source = declaration as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserClassDeclaration ?: continue
            if (!declaredInProject(project, declaration) || source.wrappedNode.isAbstract || creation.anonymousClassBody.isPresent) continue
            if (Neo2612LibraryDatagen.dataProviderIdentity(declaration, project)) continue
            val qualified = declaration.qualifiedName
            val factoryCast = providerRegistration(creation, qualified)
            actions += {
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(qualified), "modporterRunner")
                creation.arguments.forEach { replacement.addArgument(it.clone()) }
                creation.replace(replacement)
                // The factory now creates the runner, a DataProvider, instead of the source provider type.
                factoryCast?.let { cast ->
                    val type = cast.type.asClassOrInterfaceType().clone()
                    type.setTypeArguments(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.data.DataProvider"))
                    cast.setType(type)
                }
            }
            factoryCast?.let { reprints += it }
        }
        if (staticHasSites.isNotEmpty()) for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "has" || siteKey(call) !in staticHasSites || siteKey(call) in skippedSites) continue
            val parent = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            val registry = callbackLookup(call) ?: parent?.let { lookup(it) } ?: initializerLookup(call)
                ?: throw IllegalArgumentException("Static RecipeProvider#has has no item lookup in its context: $call")
            actions += staticHasInline(call, registry, reprints)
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
            val crossing = call.nameAsString in boundary && boundaryLookup(call)
            if (!crossing && call.nameAsString !in requiredNames && call.nameAsString !in setOf("of", "shaped", "shapeless", "special")) continue
            if (!crossing && !mayBelongTo(call, owners)) continue
            // A deferred predicate receives the data run's lookup inside its deferred criterion.
            if (deferrals?.covers(call) == true) continue
            // A carrier's own tag site takes no lookup: the carrier materializes it later (Neo2612LookupCarriers).
            if (carriers?.covers(call) == true) continue
            // Sites the data run does not reach take no data-run lookup (reported by the data-run scope).
            if (siteKey(call) in skippedSites) continue
            // Provider callbacks may sit in field initializers; they carry their own lookup.
            val parent = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            val initializer = if (parent == null) initializerLookup(call) else null
            val constructorContext = datagenStacks?.constructorContext(call)
            val keptFieldParam = if (parent == null) keptFieldParam(call) else null
            fun lookupFor(): String? = runtimeSites[siteKey(call)] ?: constructorContext?.let { "$it.lookupOrThrow(net.minecraft.core.registries.Registries.ITEM)" } ?: callbackLookup(call) ?: parent?.let { lookup(it) } ?: initializer ?: keptFieldParam
            if (crossing) {
                // A library-boundary read passes the caller's data-run lookup first (the one-parameter accessor overload, or the
                // member's new first parameter); without one it fails closed.
                val registry = runCatching { lookupFor() }.getOrNull()
                if (registry == null) {
                    if (boundaryFailures.add(siteKey(call))) softErrors += "Library datagen contract: `$call` at ${siteKey(call)} needs a data run's item lookup " +
                        "across its library boundary, and no data-run lookup reaches it"
                    continue
                }
                actions += { call.arguments.addFirst(StaticJavaParser.parseExpression(registry)) }
                continue
            }
            if (parent == null && initializer == null && constructorContext == null && keptFieldParam == null && !call.findAncestor(LambdaExpr::class.java).isPresent) continue
            val resolved = methodOf(call)
            // Only platform factories may fall back to their static owner; source helpers need their exact signature.
            val owner = resolved?.declaringType()?.qualifiedName ?: declaringOwner(call).also { fallback ->
                require(fallback in lookupOwners || fallback == "net.minecraft.data.recipes.SpecialRecipeBuilder") { "Cannot resolve datagen call: $call" }
            }
            if (resolved != null && resolved.qualifiedSignature in needsLookup) {
                val registry = (if (resolved.qualifiedSignature in needsRegistries) registryContext(call) else lookupFor()) ?: continue
                actions += { call.arguments.addFirst(StaticJavaParser.parseExpression(registry)) }
                reprints += call
            }
            if (owner == "net.minecraft.advancements.critereon.ItemPredicate.Builder" && call.nameAsString == "of" ||
                owner in setOf("net.minecraft.data.recipes.ShapedRecipeBuilder", "net.minecraft.data.recipes.ShapelessRecipeBuilder") && call.nameAsString in setOf("shaped", "shapeless")) {
                val registry = lookupFor() ?: continue
                actions += { call.arguments.addFirst(StaticJavaParser.parseExpression(registry)) }
            }
            if (owner == "net.minecraft.world.item.crafting.Ingredient" && call.nameAsString == "of" && call.arguments.size == 1 &&
                Neo2612Resolution.type(call.getArgument(0), sourceTypes).describe().startsWith("net.minecraft.tags.TagKey<")) {
                val registry = dualContextBuilders?.tagLookup(call) ?: lookupFor() ?: continue
                actions += {
                    val holderSet = MethodCallExpr(StaticJavaParser.parseExpression(registry), "getOrThrow").addArgument(call.getArgument(0).clone())
                    call.setArgument(0, holderSet)
                }
            }
            if (owner == "net.minecraft.data.recipes.SpecialRecipeBuilder" && call.nameAsString == "special" && call.arguments.size == 1) {
                val factory = call.getArgument(0)
                // 1.21.1 special(Function<CraftingBookCategory, Recipe<?>>) applies the factory to MISC in save; 26.1.2
                // special(Supplier<Recipe<?>>) calls get() there. A constructor reference evaluates nothing when created,
                // so creating the same typed function inside the supplier and applying it to MISC is the same call.
                val constructor = factory is com.github.javaparser.ast.expr.MethodReferenceExpr && factory.identifier == "new" &&
                    factory.scope is com.github.javaparser.ast.expr.TypeExpr
                require(constructor || parent != null && factory.isNameExpr && parent.findAll(AssignExpr::class.java).none { it.target.toString() == factory.toString() }) {
                    "Special recipe factory requires single-evaluation supplier capture: $call"
                }
                actions += {
                    if (constructor) {
                        val function = StaticJavaParser.parseClassOrInterfaceType(
                            "java.util.function.Function<net.minecraft.world.item.crafting.CraftingBookCategory, net.minecraft.world.item.crafting.Recipe<?>>")
                        val applied = MethodCallExpr(com.github.javaparser.ast.expr.EnclosedExpr(com.github.javaparser.ast.expr.CastExpr(function, factory.clone())), "apply")
                            .addArgument(StaticJavaParser.parseExpression("net.minecraft.world.item.crafting.CraftingBookCategory.MISC"))
                        call.setArgument(0, LambdaExpr(com.github.javaparser.ast.NodeList(), applied))
                    } else call.setArgument(0, StaticJavaParser.parseExpression("() -> ${factory.clone()}.apply(net.minecraft.world.item.crafting.CraftingBookCategory.MISC)"))
                }
            }
        }
        planReferenceLambdas(unit, actions)
        planPromotedFieldRewrites(unit, earlyFieldReads, actions, onPromotedRead)
        planRecipeIds(project, unit, actions)
        val defaultsHelper = "com.modporter.generated.${modId(project)}.v2612.datagen.LegacyDatagenDefaults"
        actions += datagenStacks?.plan(unit, defaultsHelper, ::registryContext).orEmpty()
        if (bootstrapStackSites.isNotEmpty()) {
            for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
                val kind = bootstrapStackSites[siteKey(creation)] ?: continue
                bootstrapStacksUsed = true
                actions += {
                    if (creation.parentNode.isPresent) {
                        val args = creation.arguments.toList()
                        val replacement = MethodCallExpr(StaticJavaParser.parseExpression(defaultsHelper), kind)
                        creation.replace(replacement)
                        args.forEach { replacement.addArgument(it) }
                        if (args.size == 1) replacement.addArgument("1")
                    }
                }
            }
        }
        actions += dualContextBuilders?.plan(unit).orEmpty()
        return actions
    }

    /**
     * ExistingFileHelper became the gather event's client resource manager. Its 1.21.1 generated-resource
     * tracking survives as a generated per-resource-manager registry that the model shims consult as well;
     * the receiver moves to the first argument, so it is still evaluated before the other arguments.
     */
    private fun planExistingFileHelper(project: Path, unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in setOf("trackGenerated", "exists") || call.arguments.size !in setOf(2, 4) || !call.scope.isPresent) continue
            if (!mayBelongTo(call, setOf(existingFileHelper))) continue
            val resolved = Neo2612Resolution.method(call, sourceTypes)
            if (resolved.declaringType().qualifiedName != existingFileHelper) continue
            val parameters = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
            if (parameters != listOf("net.minecraft.resources.ResourceLocation", "net.minecraft.server.packs.PackType", "java.lang.String", "java.lang.String") &&
                parameters != listOf("net.minecraft.resources.ResourceLocation", "$existingFileHelper.IResourceType")) continue
            generatedResources = true
            actions += {
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(
                    "com.modporter.generated.${modId(project)}.v2612.datagen.LegacyGeneratedResources"), call.nameAsString)
                replacement.addArgument(StaticJavaParser.parseExpression<Expression>(call.scope.orElseThrow().toString()))
                call.arguments.forEach { replacement.addArgument(StaticJavaParser.parseExpression<Expression>(it.toString())) }
                call.replace(replacement)
            }
        }
    }

    /**
     * 1.21.1 ResourceLocation.Serializer (a Gson adapter: parse a location string, write toString()) has no nested
     * counterpart on the 26.1.2 Identifier. A creation of it becomes the generated adapter with the same two
     * methods; any other use of the nested type has no proven transport and fails closed.
     */
    private fun planIdentifierSerializer(project: Path, unit: CompilationUnit, actions: MutableList<() -> Unit>, reprints: MutableList<Expression>) {
        val source = "net.minecraft.resources.ResourceLocation.Serializer"
        require(unit.imports.none { it.nameAsString == source || it.isAsterisk && it.nameAsString == "net.minecraft.resources.ResourceLocation" }) {
            "ResourceLocation.Serializer import needs a source-bound transport"
        }
        for (type in unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java)) {
            if (type.nameAsString != "Serializer" || !type.scope.map { it.nameAsString == "ResourceLocation" }.orElse(false)) continue
            if (type.resolve().asReferenceType().qualifiedName != source) continue
            val creation = type.parentNode.orElse(null) as? ObjectCreationExpr
            require(creation != null && creation.type === type && creation.arguments.isEmpty() && !creation.anonymousClassBody.isPresent) {
                "ResourceLocation.Serializer outside a plain creation needs a source-bound transport: $type"
            }
            identifierSerializer = true
            val target = "com.modporter.generated.${modId(project)}.v2612.datagen.LegacyIdentifierSerializer"
            actions += { creation.replace(StaticJavaParser.parseExpression("new $target()")) }
            // A sibling argument such as ResourceLocation.class is renamed in the same argument list; the printer only
            // observes both changes when the enclosing call is reprinted after all contracts ran.
            (creation.parentNode.orElse(null) as? Expression)?.let { reprints += it }
        }
    }

    fun generated(project: Path): Map<Path, String> {
        val types = (if (itemModels) listOf("LegacyItemModelProvider", "ModelFile", "ModelBuilder", "ItemLayerModelBuilder", "CustomLoaderBuilder", "SeparateTransformsModelBuilder") else emptyList()) +
            (if (itemModels || blockStates) listOf("ElementBuilder") else emptyList()) +
            (if (itemModels || blockStates || generatedResources) listOf("LegacyGeneratedResources") else emptyList()) +
            (if (blockStates) listOf("BlockModelBuilder", "BlockModelProvider", "LegacyCutoutMaterials", "ConfiguredModel", "VariantBlockStateBuilder",
                "MultiPartBlockStateBuilder", "LegacyBlockStateProvider") else emptyList()) +
            (if (cookingHelpers) listOf("LegacyCookingRecipes") else emptyList()) +
            (if (smithingTrimHelpers) listOf("LegacySmithingTrimRecipes") else emptyList()) +
            (if (cookingHelpers || datagenStacks?.used == true || bootstrapStacksUsed || defaultsRequired || dualContextBuilders?.used == true || advancementRecorder) listOf("LegacyDatagenDefaults") else emptyList()) +
            (if (conditionBuilders) listOf("LegacyConditionBuilder") else emptyList()) +
            (if (identifierSerializer) listOf("LegacyIdentifierSerializer") else emptyList()) +
            (if (advancementProviders) listOf("LegacyAdvancementProvider") else emptyList()) +
            (if (legacyItemModelGenerators) listOf("LegacyItemModelGenerators") else emptyList()) +
            (if (advancementRecorder) listOf("LegacyAdvancementRecorder") else emptyList()) +
            (if (advancementIcons?.patches == true) listOf("LegacyIconStack") else emptyList())
        val contracts = carriers?.entries().orEmpty() + publicThreaded.values + libraryContracts()
        val manifest = libraryFiles(project) + if (contracts.isEmpty() || !ClientContracts.isLibrary(project)) emptyMap<Path, String>() else mapOf(
            project.resolve("src/main/resources/${DatagenContracts.MANIFEST}") to DatagenContracts.json.encodeToString(DatagenContractManifest.serializer(),
                DatagenContractManifest(1, "neoforge@1.21.1", "neoforge@26.1.2", modId(project),
                    contracts.sortedWith(compareBy({ it.owner }, { it.method }, { it.parameters.joinToString() }, { it.kind })))) + "\n")
        val extra = if (!externalRecipeKeys) emptyMap() else {
            val recipesPkg = "com.modporter.generated.${modId(project)}.v2612.recipes"
            val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyRecipeIds.java.template"))
                .bufferedReader().use { it.readText() }
                .replace("@PACKAGE@", recipesPkg)
            mapOf(project.resolve("src/main/java/${recipesPkg.replace('.', '/')}/LegacyRecipeIds.java") to template)
        }
        if (types.isEmpty()) return manifest + extra
        val id = modId(project)
        val pkg = "com.modporter.generated.$id.v2612.datagen"
        val validateExisting = listOf("build.gradle", "build.gradle.kts").map { project.resolve(it) }
            .any { it.isRegularFile() && Regex("""['"]--validate['"]""").containsMatchIn(it.readText()) }
        return manifest + extra + types.associate { type ->
            val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$type.java.template"))
                .bufferedReader().use { it.readText() }
                .replace("@PACKAGE@", pkg).replace("@ITEM_VISUAL_CONTRACT@", Neo2612ItemVisuals.DATAGEN_CONTRACT)
                // The data run's trim_type selects use this project's 1.21.1 material indices (Neo2612TrimMaterials#select).
                .replace("@TRIM_MATERIALS@", trimMaterials.values.joinToString(", ") { "\"${it.id}\", ${it.index}F" })
                .replace("@TRIM_PATTERNS@", smithingPatterns?.javaEntries().orEmpty())
                .replace("@FACE_LIGHT_MIXINS@", faceLightMixins.toString())
                .replace("@ITEM_LAYER_TRANSLUCENT_MIXIN@", itemLayerTranslucentMixin.toString())
                .replace("@VALIDATE_EXISTING@", validateExisting.toString())
                .replace("@LEGACY_ITEM_RENDERER_TYPE@", legacyItemRendererType ?: "")
                .replace("@VANILLA_BUILTIN_ITEM_MODELS@", Neo2612VanillaBuiltinItemModels.sameResolutionIds().joinToString(", ") { "\"$it\"" })
            project.resolve("src/main/java/${pkg.replace('.', '/')}/$type.java") to template
        }
    }

    /**
     * MC 26.1.2 removed EntityLootSubProvider#canHaveLootTable(EntityType<?>) (which excluded MobCategory.MISC
     * except the 5 special entity types in 1.21.1) and checks every entry returned by getKnownEntityTypes().
     * Filter EntityLootSubProvider subclasses' getKnownEntityTypes() returns to preserve 1.21.1 eligibility.
     */
    private fun planEntityLootKnownTypes(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val baseLoot = "net.minecraft.data.loot.EntityLootSubProvider"
        val registrateLoot = "com.tterrag.registrate.providers.loot.RegistrateEntityLootTables"
        for (clazz in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (clazz.isInterface) continue
            val resolved = runCatching { clazz.resolve() }.getOrNull() ?: continue
            if (resolved.qualifiedName == registrateLoot) continue
            val isEntityLoot = runCatching {
                resolved.allAncestors.any { it.qualifiedName == baseLoot }
            }.getOrElse {
                clazz.extendedTypes.any { ext ->
                    runCatching { ext.resolve().asReferenceType().qualifiedName == baseLoot }.getOrDefault(false)
                }
            }
            if (!isEntityLoot) continue
            for (method in clazz.methods) {
                if (method.nameAsString != "getKnownEntityTypes" || method.parameters.isNotEmpty() || !method.body.isPresent) continue
                for (ret in method.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java)) {
                    val directOwner = generateSequence(ret.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .firstOrNull {
                            it is LambdaExpr ||
                                it is com.github.javaparser.ast.body.CallableDeclaration<*> ||
                                it is ClassOrInterfaceDeclaration
                        }
                    if (directOwner !== method) continue
                    val expr = ret.expression.orElse(null) ?: continue
                    val text = expr.toString()
                    if ("canHaveLootTable" in text || "MobCategory.MISC" in text) continue
                    val streamFactory = (expr as? MethodCallExpr)?.takeIf { call ->
                        call.scope.isPresent && call.typeArguments.isEmpty &&
                            call.nameAsString in setOf("of", "empty") && runCatching {
                                val method = call.resolve()
                                method.isStatic && method.declaringType().qualifiedName == "java.util.stream.Stream"
                            }.getOrDefault(false)
                    }
                    actions += {
                        val receiver: Expression = if (expr is MethodCallExpr || expr is NameExpr || expr is FieldAccessExpr) {
                            expr.clone()
                        } else {
                            EnclosedExpr(expr.clone())
                        }
                        if (streamFactory != null) {
                            // The appended filter removes the factory's return-context inference.
                            // Bind the element type to the original provider's Stream<EntityType<?>>.
                            receiver.asMethodCallExpr().setTypeArguments(
                                StaticJavaParser.parseType("net.minecraft.world.entity.EntityType<?>")
                            )
                        }
                        val predicate = StaticJavaParser.parseExpression<Expression>(
                            "modporterEntityType -> java.util.Set.of(" +
                                "net.minecraft.world.entity.EntityType.PLAYER, " +
                                "net.minecraft.world.entity.EntityType.ARMOR_STAND, " +
                                "net.minecraft.world.entity.EntityType.IRON_GOLEM, " +
                                "net.minecraft.world.entity.EntityType.SNOW_GOLEM, " +
                                "net.minecraft.world.entity.EntityType.VILLAGER" +
                                ").contains(modporterEntityType) || " +
                                "modporterEntityType.getCategory() != net.minecraft.world.entity.MobCategory.MISC"
                        )
                        ret.setExpression(MethodCallExpr(receiver, "filter").addArgument(predicate))
                    }
                }
            }
        }
    }

    private fun planDatapackLookupBridge(project: Path, unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val candidates = unit.findAll(MethodDeclaration::class.java).filter { method ->
            method.parameters.any { param ->
                val simple = (param.type as? com.github.javaparser.ast.type.ClassOrInterfaceType)?.nameAsString
                simple in setOf("GatherDataEvent", "Client", "Server")
            }
        }
        if (candidates.isEmpty()) return
        val dpBase = "net.neoforged.neoforge.common.data.DatapackBuiltinEntriesProvider"
        for (method in candidates) {
            val eventParam = method.parameters.singleOrNull { param ->
                runCatching { param.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                    ?.let { it == "net.neoforged.neoforge.data.event.GatherDataEvent" || it.startsWith("net.neoforged.neoforge.data.event.GatherDataEvent.") } == true
            } ?: continue
            val body = method.body.orElse(null) ?: continue
            var providerIdx = -1
            var providerStmt: com.github.javaparser.ast.stmt.Statement? = null
            var providerVarName: String? = null
            for (i in body.statements.indices) {
                val stmt = body.statements[i]
                val vde = (stmt as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr ?: continue
                val decl = vde.variables.singleOrNull() ?: continue
                val init = decl.initializer.orElse(null) as? MethodCallExpr ?: continue
                if (init.nameAsString == "getLookupProvider" && init.arguments.isEmpty() &&
                    (init.scope.orElse(null) as? NameExpr)?.nameAsString == eventParam.nameAsString
                ) {
                    providerIdx = i
                    providerStmt = stmt
                    providerVarName = decl.nameAsString
                    break
                }
            }
            if (providerIdx < 0 || providerStmt == null || providerVarName == null) continue
            val binding = providerStmt.asExpressionStmt().expression.asVariableDeclarationExpr().variables.single()
            if (planInlineDatapackLookup(project, method, eventParam, binding, providerIdx, actions)) continue

            actions += {
                if (bootstrapStackSites.isNotEmpty() || defaultsRequired) {
                    val pIdx = body.statements.indexOf(providerStmt)
                    require(pIdx >= 0) { "Cannot locate the shared datagen lookup before registering stack defaults" }
                    val defaultsClass = "com.modporter.generated.${modId(project)}.v2612.datagen.LegacyDatagenDefaults"
                    body.statements.add(pIdx + 1, StaticJavaParser.parseStatement("$defaultsClass.registerFallback($providerVarName);"))
                    bootstrapStacksUsed = true
                }
            }

            var dpIdx = -1
            var dpStmt: com.github.javaparser.ast.stmt.Statement? = null
            var dpVarName: String? = null
            for (i in (providerIdx + 1) until body.statements.size) {
                val stmt = body.statements[i]
                val vde = (stmt as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr ?: continue
                val decl = vde.variables.singleOrNull() ?: continue
                val init = decl.initializer.orElse(null) as? ObjectCreationExpr ?: continue
                if (init.arguments.none { (it as? NameExpr)?.nameAsString == providerVarName }) continue
                val resolved = runCatching { init.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: continue
                val isDp = resolved.qualifiedName == dpBase ||
                    runCatching { resolved.allAncestors.any { it.qualifiedName == dpBase } }.getOrDefault(false)
                if (isDp) {
                    dpIdx = i
                    dpStmt = stmt
                    dpVarName = decl.nameAsString
                    break
                }
            }
            if (dpIdx < 0 || dpStmt == null || dpVarName == null) continue

            val slice = body.statements.subList(providerIdx + 1, dpIdx)
            val reassigned = slice.any { s ->
                s.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == providerVarName }
            }
            if (reassigned) continue

            val preRefs = slice.flatMap { s ->
                s.findAll(NameExpr::class.java).filter { ne ->
                    ne.nameAsString == providerVarName &&
                        (ne.parentNode.orElse(null) is ObjectCreationExpr || ne.parentNode.orElse(null) is MethodCallExpr)
                }
            }
            if (preRefs.isEmpty()) continue

            val used = method.findAll(com.github.javaparser.ast.body.Parameter::class.java).map { it.nameAsString }.toSet() +
                method.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).map { it.nameAsString } +
                method.findAll(NameExpr::class.java).map { it.nameAsString }
            fun pick(base: String): String {
                if (base !in used) return base
                var idx = 2
                while ("$base$idx" in used) idx++
                return "$base$idx"
            }
            val bridgeName = pick("modporterDatapackLookup")
            val pName = pick("modporterProvider")
            val eName = pick("modporterErr")

            actions += {
                val pIdx = body.statements.indexOf(providerStmt)
                val dIdx = body.statements.indexOf(dpStmt)
                if (pIdx >= 0 && dIdx > pIdx) {
                    body.statements.add(
                        pIdx + 1,
                        StaticJavaParser.parseStatement(
                            "java.util.concurrent.CompletableFuture<net.minecraft.core.HolderLookup.Provider> $bridgeName = new java.util.concurrent.CompletableFuture<>();"
                        )
                    )
                    preRefs.forEach { ref ->
                        if (ref.parentNode.isPresent) ref.setName(bridgeName)
                    }
                    val dIdxAfter = body.statements.indexOf(dpStmt)
                    body.statements.add(
                        dIdxAfter + 1,
                        StaticJavaParser.parseStatement(
                            "$dpVarName.getRegistryProvider().whenComplete(($pName, $eName) -> { " +
                                "if ($eName != null) $bridgeName.completeExceptionally($eName); " +
                                "else $bridgeName.complete($pName); });"
                        )
                    )
                }
            }
        }
    }

    /** An inline registry provider must share its completed registry patch with providers registered after it. */
    private fun planInlineDatapackLookup(project: Path, method: MethodDeclaration, event: Parameter,
                                         binding: com.github.javaparser.ast.body.VariableDeclarator, index: Int,
                                         actions: MutableList<() -> Unit>): Boolean {
        val body = method.body.orElseThrow()
        val dpBase = "net.neoforged.neoforge.common.data.DatapackBuiltinEntriesProvider"
        val declaration = binding.parentNode.orElseThrow()
        fun isLookupName(ref: NameExpr): Boolean = ref.nameAsString == binding.nameAsString &&
            runCatching { ref.resolve().toAst().orElse(null) }.getOrNull().let { it === binding || it === declaration }
        for (i in (index + 1) until body.statements.size) {
            val statement = body.statements[i]
            val registration = (statement as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? MethodCallExpr ?: continue
            if (registration.nameAsString != "addProvider" || registration.arguments.size != 2) continue
            val generator = registration.scope.orElse(null) as? NameExpr ?: continue
            if (runCatching { generator.calculateResolvedType().describe() }.getOrNull() != "net.minecraft.data.DataGenerator") continue
            val creation = registration.getArgument(1) as? ObjectCreationExpr ?: continue
            if (creation.anonymousClassBody.isPresent || creation.arguments.filterIsInstance<NameExpr>().none(::isLookupName)) continue
            val provider = runCatching { creation.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: continue
            if (provider.qualifiedName != dpBase && provider.allAncestors.none { it.qualifiedName == dpBase }) continue
            val enabled = registration.getArgument(0)
            if (enabled !is BooleanLiteralExpr && enabled.toString() != "${event.nameAsString}.includeServer()") continue
            val laterReads = body.statements.drop(i + 1).flatMap { it.findAll(NameExpr::class.java) }.filter(::isLookupName)
            if (laterReads.isEmpty()) continue
            require(laterReads.none { (it.parentNode.orElse(null) as? AssignExpr)?.target === it }) {
                "Inline datapack lookup is reassigned later in ${method.nameAsString}"
            }
            val names = method.findAll(SimpleName::class.java).mapTo(mutableSetOf()) { it.identifier }
            fun fresh(base: String): String = generateSequence(base) { "${it}_" }.first(names::add)
            val entriesName = fresh("modporterDatapackEntries")
            val lookupName = fresh("modporterDatapackLookup")
            actions += {
                registration.setArgument(1, NameExpr(entriesName))
                val entry = com.github.javaparser.ast.body.VariableDeclarator(com.github.javaparser.ast.type.VarType(), entriesName, creation)
                val entryStatement = com.github.javaparser.ast.stmt.ExpressionStmt(VariableDeclarationExpr(entry))
                val at = body.statements.indexOf(statement)
                require(at >= 0) { "Inline datapack provider moved in ${method.nameAsString}" }
                body.statements.add(at, entryStatement)
                body.statements.add(at + 2, StaticJavaParser.parseStatement("var $lookupName = $entriesName.getRegistryProvider();"))
                laterReads.forEach { it.setName(lookupName) }
                if (bootstrapStackSites.isNotEmpty() || defaultsRequired) {
                    val defaults = "com.modporter.generated.${modId(project)}.v2612.datagen.LegacyDatagenDefaults"
                    body.statements.add(at + 3, StaticJavaParser.parseStatement("$defaults.registerFallback($lookupName);"))
                    bootstrapStacksUsed = true
                }
            }
            return true
        }
        return false
    }

    private fun analyzeBootstrapStacks(
        units: List<CompilationUnit>,
        types: TypeSolver,
        exempt: (ObjectCreationExpr) -> Boolean
    ) {
        val declarations = linkedMapOf<String, com.github.javaparser.ast.body.CallableDeclaration<*>>()
        val methodsByOwnerName = mutableMapOf<Pair<String, String>, MutableList<Pair<String, MethodDeclaration>>>()
        val methodsBySimpleOwnerName = mutableMapOf<Pair<String, String>, MutableList<Pair<String, MethodDeclaration>>>()
        val sigCache = java.util.IdentityHashMap<com.github.javaparser.ast.body.CallableDeclaration<*>, String>()
        fun sig(d: com.github.javaparser.ast.body.CallableDeclaration<*>): String = sigCache.getOrPut(d) {
            when (d) {
                is MethodDeclaration -> d.resolve().qualifiedSignature
                is com.github.javaparser.ast.body.ConstructorDeclaration -> d.resolve().qualifiedSignature
                else -> error("Unknown callable: $d")
            }
        }
        val seedMethods = mutableListOf<MethodDeclaration>()
        for (unit in units) {
            for (d in unit.findAll(com.github.javaparser.ast.body.CallableDeclaration::class.java)) {
                if (d !is MethodDeclaration && d !is com.github.javaparser.ast.body.ConstructorDeclaration) continue
                runCatching { sig(d) }.getOrNull()?.let { s ->
                    declarations[s] = d
                    if (d is MethodDeclaration) {
                        val ownerType = d.parentNode.orElse(null) as? com.github.javaparser.ast.body.TypeDeclaration<*>
                        ownerType?.fullyQualifiedName?.orElse(null)?.let { ownerFqn ->
                            methodsByOwnerName.getOrPut(ownerFqn to d.nameAsString) { mutableListOf() } += (s to d)
                        }
                        ownerType?.nameAsString?.let { ownerSimple ->
                            methodsBySimpleOwnerName.getOrPut(ownerSimple to d.nameAsString) { mutableListOf() } += (s to d)
                        }
                    }
                }
                if (d is MethodDeclaration && d.parameters.any { p ->
                        (p.type as? com.github.javaparser.ast.type.ClassOrInterfaceType)?.nameAsString == "BootstrapContext"
                    }
                ) {
                    val isBootstrap = d.parameters.any { p ->
                        runCatching { p.type.resolve().asReferenceType().qualifiedName }.getOrNull() == "net.minecraft.data.worldgen.BootstrapContext"
                    }
                    if (isBootstrap) seedMethods += d
                }
            }
        }
        if (seedMethods.isEmpty()) {
            bootstrapStackSites = emptyMap()
            return
        }
        val declaredMethodNames = declarations.values.filterIsInstance<MethodDeclaration>().mapTo(mutableSetOf()) { it.nameAsString }
        val declaredCtorTypeNames = declarations.values.filterIsInstance<com.github.javaparser.ast.body.ConstructorDeclaration>()
            .mapTo(mutableSetOf()) { it.nameAsString }
        val reachable = mutableSetOf<String>()
        val pending = ArrayDeque<String>()
        fun enqueue(targetSig: String?) {
            if (targetSig != null && targetSig in declarations && reachable.add(targetSig)) pending.addLast(targetSig)
        }
        fun arityMatches(m: MethodDeclaration, argCount: Int): Boolean {
            val params = m.parameters
            return if (params.lastOrNull()?.isVarArgs == true) argCount >= params.size - 1
            else params.size == argCount
        }
        for (seed in seedMethods) {
            enqueue(runCatching { sig(seed) }.getOrNull())
        }
        while (pending.isNotEmpty()) {
            val current = declarations[pending.removeFirst()] ?: continue
            for (node in current.findAll(com.github.javaparser.ast.Node::class.java)) {
                when (node) {
                    is MethodCallExpr -> if (node.nameAsString in declaredMethodNames) {
                        val exact = runCatching { Neo2612Resolution.method(node, types).qualifiedSignature }.getOrNull()
                        if (exact != null && exact in declarations) {
                            enqueue(exact)
                        } else if (node.scope.isEmpty) {
                            val ownerFqns = buildSet {
                                generateSequence(current.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                                    .filterIsInstance<com.github.javaparser.ast.body.TypeDeclaration<*>>()
                                    .mapNotNull { it.fullyQualifiedName.orElse(null) }
                                    .forEach(::add)
                                current.findCompilationUnit().orElse(null)?.imports.orEmpty()
                                    .filter { it.isStatic }
                                    .forEach { imp ->
                                        if (imp.isAsterisk) add(imp.nameAsString)
                                        else if (imp.nameAsString.substringAfterLast('.') == node.nameAsString) {
                                            add(imp.nameAsString.substringBeforeLast('.'))
                                        }
                                    }
                            }
                            for (ownerFqn in ownerFqns) {
                                methodsByOwnerName[ownerFqn to node.nameAsString].orEmpty()
                                    .filter { (_, m) -> arityMatches(m, node.arguments.size) }
                                    .forEach { (s, _) -> enqueue(s) }
                            }
                        } else {
                            val scope = node.scope.get()
                            val scopeFqn = runCatching { scope.calculateResolvedType().asReferenceType().qualifiedName }.getOrNull()
                            if (scopeFqn != null) {
                                methodsByOwnerName[scopeFqn to node.nameAsString].orEmpty()
                                    .filter { (_, m) -> arityMatches(m, node.arguments.size) }
                                    .forEach { (s, _) -> enqueue(s) }
                            } else if (scope is NameExpr) {
                                methodsBySimpleOwnerName[scope.nameAsString to node.nameAsString].orEmpty()
                                    .filter { (_, m) -> arityMatches(m, node.arguments.size) }
                                    .forEach { (s, _) -> enqueue(s) }
                            }
                        }
                    }
                    is ObjectCreationExpr -> if (node.type.nameAsString in declaredCtorTypeNames) {
                        enqueue(runCatching { node.resolve().qualifiedSignature }.getOrNull())
                    }
                    is com.github.javaparser.ast.expr.MethodReferenceExpr ->
                        if (node.identifier == "new" || node.identifier in declaredMethodNames) {
                            enqueue(runCatching { node.resolve().qualifiedSignature }.getOrNull())
                        }
                    is com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ->
                        enqueue(runCatching { node.resolve().qualifiedSignature }.getOrNull())
                }
            }
        }
        val result = linkedMapOf<String, String>()
        for (s in reachable) {
            val callable = declarations[s] ?: continue
            for (creation in callable.findAll(ObjectCreationExpr::class.java)) {
                val enclosing = generateSequence(creation.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                    .firstOrNull { it is com.github.javaparser.ast.body.CallableDeclaration<*> }
                if (enclosing !== callable) continue
                val simple = creation.type.nameAsString
                if (simple !in setOf("ItemStack", "FluidStack") || creation.arguments.size !in 1..3) continue
                if (exempt(creation) || datagenStacks?.handles(creation) == true) continue
                val fqn = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                val kind = when (fqn) {
                    "net.minecraft.world.item.ItemStack" -> "stack"
                    "net.neoforged.neoforge.fluids.FluidStack" -> "fluid"
                    else -> null
                } ?: continue
                if (kind == "stack" && creation.arguments.size == 1) {
                    val arg0 = creation.getArgument(0)
                    val field = runCatching {
                        when (arg0) {
                            is FieldAccessExpr -> Neo2612Resolution.field(arg0, types)
                            is NameExpr -> arg0.resolve()
                            else -> null
                        }
                    }.getOrNull()?.takeIf { it.isField }?.asField()
                    if (field != null && field.isStatic && field.name == "AIR" &&
                        runCatching { field.declaringType().qualifiedName }.getOrNull() == "net.minecraft.world.item.Items"
                    ) continue
                }
                result[siteKey(creation)] = kind
            }
        }
        bootstrapStackSites = result
    }

    private fun preparePromotableFields(project: Path, units: List<CompilationUnit>, types: TypeSolver) {
        val library = ClientContracts.isLibrary(project)
        data class Candidate(
            val key: String,
            val owner: ClassOrInterfaceDeclaration,
            val ownerQname: String,
            val declaration: com.github.javaparser.ast.body.FieldDeclaration,
            val variable: com.github.javaparser.ast.body.VariableDeclarator,
            val initializer: Expression
        )
        val candidates = linkedMapOf<String, Candidate>()
        for (unit in units) for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface || cls.isLocalClassDeclaration) continue
            val ownerQname = cls.fullyQualifiedName.orElse(null) ?: continue
            for (field in cls.fields) {
                if (!field.isStatic || field.variables.size != 1) continue
                if (library && (field.isPublic || field.isProtected)) continue
                val variable = field.getVariable(0)
                val initializer = variable.initializer.orElse(null) ?: continue
                if (runCatching { variable.type.resolve() }.isFailure) continue
                val key = "$ownerQname.${variable.nameAsString}"
                candidates[key] = Candidate(key, cls, ownerQname, field, variable, initializer)
            }
        }
        if (candidates.isEmpty()) return
        val candidateNames = candidates.values.map { it.variable.nameAsString }.toSet()
        val reads = linkedMapOf<String, MutableList<Expression>>()
        val invalid = HashSet<String>()
        fun inspectRef(expr: Expression, name: String) {
            if (name !in candidateNames) return
            val resolved = runCatching {
                when (expr) {
                    is NameExpr -> expr.resolve()
                    is FieldAccessExpr -> Neo2612Resolution.field(expr, types)
                    else -> null
                }
            }.getOrNull() ?: return
            if (!resolved.isField) return
            val fieldDecl = resolved.asField()
            val key = "${fieldDecl.declaringType().qualifiedName}.${fieldDecl.name}"
            val candidate = candidates[key] ?: return
            if (expr === candidate.initializer || candidate.initializer.isAncestorOf(expr)) {
                invalid += key
                return
            }
            val parent = expr.parentNode.orElse(null)
            val mutated = (parent is AssignExpr && parent.target === expr) ||
                (parent is UnaryExpr && parent.expression === expr && parent.operator in listOf(
                    UnaryExpr.Operator.PREFIX_INCREMENT,
                    UnaryExpr.Operator.PREFIX_DECREMENT,
                    UnaryExpr.Operator.POSTFIX_INCREMENT,
                    UnaryExpr.Operator.POSTFIX_DECREMENT
                ))
            if (mutated || expr.findAncestor(MethodDeclaration::class.java).isEmpty) {
                invalid += key
                return
            }
            reads.getOrPut(key) { mutableListOf() } += expr
        }
        for (unit in units) {
            for (nameExpr in unit.findAll(NameExpr::class.java)) {
                val parent = nameExpr.parentNode.orElse(null)
                if (parent is FieldAccessExpr && parent.scope !== nameExpr) continue
                inspectRef(nameExpr, nameExpr.nameAsString)
            }
            for (fieldAccess in unit.findAll(FieldAccessExpr::class.java)) {
                inspectRef(fieldAccess, fieldAccess.nameAsString)
            }
        }
        for ((key, candidate) in candidates) {
            if (key in invalid) continue
            val fieldReads = reads[key].orEmpty()
            if (fieldReads.isEmpty()) continue
            val existingMethodNames = runCatching { candidate.owner.resolve().allMethods.map { it.name }.toSet() }
                .getOrDefault(candidate.owner.methods.map { it.nameAsString }.toSet())
            var helperName = "modporterField_${candidate.variable.nameAsString}"
            var helperIdx = 0
            while (helperName in existingMethodNames) helperName = "modporterField_${candidate.variable.nameAsString}${++helperIdx}"
            val usedNames = candidate.initializer.findAll(SimpleName::class.java).map { it.identifier }.toSet()
            var paramName = "modporterItems"
            var paramIdx = 0
            while (paramName in usedNames) paramName = "modporterItems${++paramIdx}"
            val declKey = siteKey(candidate.declaration)
            val promo = PromotedField(
                key = key,
                ownerQname = candidate.ownerQname,
                declSiteKey = declKey,
                helperName = helperName,
                paramName = paramName,
                reads = fieldReads,
                readSiteKeys = fieldReads.map { siteKey(it) }.toSet()
            )
            promotableFields[key] = promo
            promotableByDeclSite[declKey] = promo
        }
    }

    private fun enclosingPromotedField(node: com.github.javaparser.ast.Node): PromotedField? {
        var child: com.github.javaparser.ast.Node = node
        var current = node.parentNode.orElse(null)
        while (current != null) {
            when (current) {
                is MethodDeclaration, is ConstructorDeclaration, is InitializerDeclaration -> return null
                is ObjectCreationExpr -> if (current.anonymousClassBody.orElse(null)?.any { it === child } == true) return null
                is FieldDeclaration -> {
                    if (!current.isStatic || current.variables.size != 1) return null
                    val init = current.getVariable(0).initializer.orElse(null) ?: return null
                    if (node !== init && !init.isAncestorOf(node)) return null
                    return promotableByDeclSite[siteKey(current)]
                }
            }
            child = current
            current = current.parentNode.orElse(null)
        }
        return null
    }

    private fun keptFieldParam(node: com.github.javaparser.ast.Node): String? =
        enclosingPromotedField(node)?.takeIf { it.key in keptPromotedFields }?.paramName

    fun ownsPromotedField(field: FieldDeclaration): Boolean =
        keptPromotedFields.isNotEmpty() && field.range.isPresent &&
            promotableByDeclSite[siteKey(field)]?.key in keptPromotedFields

    private val expectedPromotedReads = java.util.IdentityHashMap<CompilationUnit, MutableMap<String, Int>>()

    fun verifyPromotedReads(unit: CompilationUnit) {
        val expected = expectedPromotedReads[unit] ?: return
        val actual = unit.findAll(MethodCallExpr::class.java).asSequence()
            .filter { it.nameAsString in expected && it.arguments.size == 1 }
            .groupingBy { it.nameAsString }.eachCount()
        require(actual == expected) {
            "Promoted datagen field reads changed after rewriting: expected $expected, retained $actual"
        }
    }

    private fun planPromotedFieldRewrites(unit: CompilationUnit, earlyFieldReads: MutableList<() -> Unit>,
                                          actions: MutableList<() -> Unit>, onPromotedRead: (Expression) -> Unit) {
        if (keptPromotedFields.isEmpty()) return
        val keptByRead = mutableMapOf<String, PromotedField>()
        val keptByDecl = mutableMapOf<String, PromotedField>()
        for (key in keptPromotedFields) {
            val pf = promotableFields.getValue(key)
            pf.readSiteKeys.forEach { keptByRead[it] = pf }
            keptByDecl[pf.declSiteKey] = pf
        }
        fun enclosingHasOwner(node: com.github.javaparser.ast.Node, ownerQname: String): Boolean {
            var cur: com.github.javaparser.ast.Node? = node
            while (cur != null) {
                if (cur is com.github.javaparser.ast.body.TypeDeclaration<*> && cur.fullyQualifiedName.orElse(null) == ownerQname) return true
                cur = cur.parentNode.orElse(null)
            }
            return false
        }
        val rewriteReads = mutableListOf<Pair<Expression, PromotedField>>()
        for (nameExpr in unit.findAll(NameExpr::class.java)) {
            val parent = nameExpr.parentNode.orElse(null)
            if (parent is FieldAccessExpr && parent.scope !== nameExpr) continue
            keptByRead[siteKey(nameExpr)]?.let { rewriteReads += nameExpr to it }
        }
        for (fieldAccess in unit.findAll(FieldAccessExpr::class.java)) {
            keptByRead[siteKey(fieldAccess)]?.let { rewriteReads += fieldAccess to it }
        }
        for ((expr, pf) in rewriteReads) {
            onPromotedRead(expr)
            val parent = expr.findAncestor(MethodDeclaration::class.java).orElse(null)
            val registry = callbackLookup(expr) ?: parent?.let { lookup(it) } ?: initializerLookup(expr)
                ?: throw IllegalArgumentException("Promoted datagen field read has no lookup in its context: $expr")
            val expected = expectedPromotedReads.getOrPut(unit) { linkedMapOf() }
            expected[pf.helperName] = (expected[pf.helperName] ?: 0) + 1
            // Replace the source-bound read before other actions copy or reprint its enclosing expression.
            earlyFieldReads += bindPromotedFieldRead(unit, expr) { read ->
                val scope: Expression? = when {
                    read is FieldAccessExpr -> read.scope.clone()
                    enclosingHasOwner(read, pf.ownerQname) -> null
                    else -> StaticJavaParser.parseExpression(pf.ownerQname)
                }
                MethodCallExpr(scope, pf.helperName).addArgument(StaticJavaParser.parseExpression(registry))
            }
        }
        for (field in unit.findAll(FieldDeclaration::class.java)) {
            val pf = keptByDecl[siteKey(field)] ?: continue
            val fieldName = field.getVariable(0).nameAsString
            actions += {
                promoteDatagenField(unit, pf.ownerQname, fieldName, pf.helperName, pf.paramName)
            }
        }
    }
}

/** Earlier rewrites may replace the field's AST node while retaining its declaration identity. */
internal fun promoteDatagenField(unit: CompilationUnit, ownerName: String, fieldName: String,
                                 helperName: String, parameterName: String) {
    val owner = unit.findAll(ClassOrInterfaceDeclaration::class.java)
        .singleOrNull { it.fullyQualifiedName.orElse(null) == ownerName }
        ?: throw IllegalArgumentException("Cannot rebind promoted datagen field owner $ownerName")
    val field = owner.fields.singleOrNull { it.variables.any { variable -> variable.nameAsString == fieldName } }
        ?: throw IllegalArgumentException("Cannot rebind promoted datagen field $ownerName.$fieldName")
    require(field.isStatic && field.variables.size == 1) {
        "Promoted datagen field $ownerName.$fieldName changed its declaration shape"
    }
    val variable = field.getVariable(0)
    val initializer = variable.initializer.orElseThrow {
        IllegalArgumentException("Promoted datagen field $ownerName.$fieldName lost its initializer")
    }
    val method = MethodDeclaration()
    field.modifiers.filter { it.keyword != com.github.javaparser.ast.Modifier.Keyword.FINAL }
        .forEach { method.addModifier(it.keyword) }
    method.setType(variable.type.clone())
    method.setName(helperName)
    method.addParameter(StaticJavaParser.parseType("net.minecraft.core.HolderGetter<net.minecraft.world.item.Item>"), parameterName)
    val placeholder = NullLiteralExpr()
    method.setBody(com.github.javaparser.ast.stmt.BlockStmt(com.github.javaparser.ast.NodeList.nodeList<com.github.javaparser.ast.stmt.Statement>(
        com.github.javaparser.ast.stmt.ReturnStmt(placeholder)
    )))
    field.comment.ifPresent { method.setComment(it.clone()) }
    field.annotations.forEach { method.addAnnotation(it.clone()) }
    check(placeholder.replace(initializer)) { "Cannot transport the initializer of $ownerName.$fieldName" }
    val location = owner.members.indexOfFirst { it === field }
    check(location >= 0) { "Promoted datagen field $ownerName.$fieldName is no longer a member" }
    owner.members[location] = method
}

/** Preserve a proven field read across an earlier clone or reparse of its enclosing expression. */
internal fun bindPromotedFieldRead(unit: CompilationUnit, original: Expression, replacement: (Expression) -> Expression): () -> Unit {
    val origin = original.range.orElseThrow { IllegalArgumentException("Promoted datagen read has no source range: $original") }
    val method = original.findAncestor(MethodDeclaration::class.java).orElse(null)
    val spelling = original.toString()
    fun methodReads(owner: MethodDeclaration) = owner.findAll(original.javaClass).filter {
        it.toString() == spelling && it.findAncestor(MethodDeclaration::class.java).orElse(null) === owner
    }
    val uniqueSourceRead = method != null && methodReads(method).singleOrNull() === original
    return apply@{
        if (original.findCompilationUnit().orElse(null) === unit && original.replace(replacement(original))) return@apply
        val sameRange = unit.findAll(original.javaClass).filter { it.range.orElse(null) == origin && it.toString() == spelling }
        // A parsed replacement has fresh ranges. Only use an unchanged method
        // identity and a spelling that was unique in the source and target body.
        val candidates = if (sameRange.isEmpty() && uniqueSourceRead && method?.findCompilationUnit()?.orElse(null) === unit) {
            methodReads(requireNotNull(method))
        } else sameRange
        val live = candidates.singleOrNull() ?: throw IllegalArgumentException(
            "Cannot rebind promoted datagen field read '$spelling' at $origin after an earlier edit; found ${candidates.size} matching sites"
        )
        check(live.replace(replacement(live))) { "The rebound datagen read '$live' at $origin is no longer attached" }
    }
}
