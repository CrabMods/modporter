package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.type.TypeParameter
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.*
import com.modporter.platforms.SourceMask
import com.modporter.routes.MigrationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.util.IdentityHashMap
import kotlin.io.path.*

@Serializable
private data class TypeDelta(val from: String, val to: String, val targetSource: String, val targetSourceSha256: String,
    val targetTypeArguments: List<String> = emptyList())
@Serializable
private data class MethodDelta(val owner: String, val name: String, val parameters: List<String>, val targetName: String,
    val appendArguments: List<String> = emptyList(), val targetScope: String? = null,
    val bundleType: String? = null, val bundleExtraArguments: List<String> = emptyList(), val variadic: Boolean = false)
@Serializable
private data class FieldDelta(val owner: String, val name: String, val getter: String)
@Serializable
private data class ApiTypes(val from: String, val to: String, val targetLoaderVersion: String,
    val types: List<TypeDelta>, val methods: List<MethodDelta> = emptyList(), val fields: List<FieldDelta> = emptyList())
private data class VariableTypeProjection(val variable: VariableDeclarator, val replacement: Type,
    val references: IdentityHashMap<ClassOrInterfaceType, ClassOrInterfaceType>)
private data class BoundJavaUnit(val file: Path, val before: String,
    val unit: com.github.javaparser.ast.CompilationUnit, val actions: List<() -> Unit>,
    val reprints: List<com.github.javaparser.ast.expr.Expression>,
    val semanticTransport: Boolean, val visualTransport: Boolean)

/** Rewrites resolved type references. A value or inherited field named like a type keeps its identity. */
class Neo2612ApiTypesPass(
    context: MigrationContext,
    private val configuration: () -> ParserConfiguration,
    private val types: () -> TypeSolver,
    private val visuals: Neo2612ItemVisuals? = null,
    private val recipes: Neo2612Recipes = Neo2612Recipes(),
    private val nbt: Neo2612NbtContracts = Neo2612NbtContracts(),
    private val datagen: Neo2612Datagen = Neo2612Datagen(),
    private val transfers: Neo2612TransferContracts = Neo2612TransferContracts(),
    private val outlines: Neo2612BlockOutlines = Neo2612BlockOutlines(),
    private val tags: Neo2612TagProviderContracts = Neo2612TagProviderContracts(),
    private val storage: Neo2612ItemStorageContracts = Neo2612ItemStorageContracts()
) : ProjectScopedPass {
    override val name = "NeoForge 26.1.2 API types"
    override val order = 1
    private val delta = loadDelta().also {
        require(it.from == context.source.platform && it.to == context.target.platform && it.targetLoaderVersion == context.target.loaderVersion)
    }
    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    private fun process(project: Path, write: Boolean): PassResult {
        if (!needsSymbols(project)) return PassResult(name, emptyList())
        val source = project.resolve("src/main/java")
        val parser = JavaParser(configuration())
        val targetParser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val updates = linkedMapOf<Path, String>()
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()
        val sourceUnits = linkedMapOf<Path, Pair<String, com.github.javaparser.ast.CompilationUnit>>()
        val boundUnits = mutableListOf<BoundJavaUnit>()
        try { datagen.prepare(project, parser, types()) } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove datagen lookup transport: ${failure.message}"))
        }
        Files.walk(source).use { files ->
            files.filter { it.isRegularFile() && it.extension == "java" }.sorted().forEach { file ->
                val before = file.readText()
                try {
                    val result = parser.parse(before)
                    require(result.isSuccessful) { "Cannot bind source syntax: ${result.problems}" }
                    sourceUnits[file] = before to LexicalPreservingPrinter.setup(result.result.orElseThrow())
                } catch (failure: Exception) {
                    errors += "Cannot bind source syntax in $file: ${failure.message}"
                }
            }
        }
        if (errors.isNotEmpty()) return PassResult(name, emptyList(), errors)
        val constructorIds = Neo2612ConstructorIdentities(sourceUnits.values.map { it.second })
        val serializers = try { Neo2612SerializerContracts(project, sourceUnits.values.map { it.second }) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove custom serializer registration: ${failure.message}"))
        }
        val specialRecipes = try { Neo2612SpecialRecipeContracts(project, sourceUnits.values.map { it.second }) }
        catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Cannot prove special recipe contracts: ${failure.message}"))
        }
        for ((file, input) in sourceUnits) {
                val (before, unit) = input
                try {
                    val actions = mutableListOf<() -> Unit>()
                    val reprintExpressions = mutableListOf<com.github.javaparser.ast.expr.Expression>()
                    val variableTypes = mutableListOf<VariableTypeProjection>()
                    for (specification in delta.types) {
                        val simple = specification.from.substringAfterLast('.')
                        val relevant = unit.imports.any { it.nameAsString == specification.from || it.nameAsString == specification.from.substringBeforeLast('.') || it.nameAsString.startsWith(specification.from + ".") ||
                            (it.isAsterisk && !it.isStatic && it.nameAsString == specification.from.substringBeforeLast('.')) } ||
                            SourceMask.mask(before).contains(specification.from) ||
                            unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple }
                        if (!relevant) continue
                        val rule = if (specification.to.contains("@MODID@")) specification.copy(to = specification.to.replace("@MODID@", datagen.modId(project))) else specification
                        val newSimple = rule.to.substringAfterLast('.')
                        val unitCollision = unit.imports.any { !it.isStatic && it.nameAsString.substringAfterLast('.') == newSimple && it.nameAsString !in setOf(rule.to, rule.from) } ||
                            unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == newSimple } ||
                            unit.findAll(TypeParameter::class.java).any { it.nameAsString == newSimple }
                        fun needsQualification(node: Node, expression: Boolean = false): Boolean {
                            if (unitCollision) return true
                            val scope = JavaParserFactory.getContext(node, types())
                            if (expression && scope.solveSymbol(newSimple).isSolved) return true
                            val existing = scope.solveType(newSimple)
                            return existing.isSolved && existing.correspondingDeclaration.qualifiedName != rule.to
                        }
                        unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == simple }.forEach typeLoop@{ node ->
                            val referenceScope = (node.parentNode.orElse(null) as? com.github.javaparser.ast.expr.TypeExpr)?.let { expression ->
                                (expression.parentNode.orElse(null) as? com.github.javaparser.ast.expr.MethodReferenceExpr)?.takeIf { it.scope === expression }
                            }
                            val scope = JavaParserFactory.getContext(node, types())
                            if (referenceScope != null && node.typeArguments.isEmpty && scope.solveSymbol(node.nameWithScope.substringBefore('.')).isSolved) return@typeLoop
                            val resolved = node.resolve()
                            if (resolved.isReferenceType && resolved.asReferenceType().qualifiedName == rule.from) {
                                if (rule.targetTypeArguments.isNotEmpty()) {
                                    val parent = node.parentNode.orElse(null)
                                    val identityTypes = listOf(
                                        node.findAncestor(com.github.javaparser.ast.expr.ClassExpr::class.java).orElse(null)?.type,
                                        node.findAncestor(com.github.javaparser.ast.expr.CastExpr::class.java).orElse(null)?.type,
                                        node.findAncestor(com.github.javaparser.ast.expr.InstanceOfExpr::class.java).orElse(null)?.type)
                                    require(parent !is com.github.javaparser.ast.expr.ClassExpr &&
                                        parent !is com.github.javaparser.ast.expr.CastExpr &&
                                        parent !is com.github.javaparser.ast.expr.TypePatternExpr &&
                                        parent !is com.github.javaparser.ast.expr.InstanceOfExpr &&
                                        parent !is com.github.javaparser.ast.expr.ObjectCreationExpr &&
                                        !(parent is com.github.javaparser.ast.body.ClassOrInterfaceDeclaration && parent.extendedTypes.any { it === node }) &&
                                        identityTypes.filterNotNull().none { type -> type.findAll(ClassOrInterfaceType::class.java).any { it === node } }) {
                                        "Specialized property runtime identity needs a separate target contract: $node"
                                    }
                                    require(referenceScope?.identifier !in setOf("new", "create")) {
                                        "Specialized property factory references need explicit argument transport: $referenceScope"
                                    }
                                }
                                val genericArguments = if (rule.targetTypeArguments.isEmpty()) null else targetArguments(rule,
                                    node.typeArguments.orElseGet { com.github.javaparser.ast.NodeList() }.map { projectTypeArgument(it, project) })
                                val qualified = node.scope.isPresent || needsQualification(node, expression = referenceScope != null)
                                if (referenceScope != null && qualified) require(!scope.solveSymbol(rule.to.substringBefore('.')).isSolved) {
                                    "Method reference target package is shadowed by a value: $referenceScope"
                                }
                                (node.parentNode.orElse(null) as? com.github.javaparser.ast.expr.ObjectCreationExpr)
                                    ?.takeIf { it.type === node && node.scope.isPresent }?.let { reprintExpressions += it }
                                node.findAncestor(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).ifPresent { reprintExpressions += it }
                                val variable = node.findAncestor(VariableDeclarator::class.java).orElse(null)
                                    ?.takeIf { owner -> owner.type.findAll(ClassOrInterfaceType::class.java).any { it === node } }
                                if (variable != null) {
                                    // VariableDeclarator types may be lexical phantom nodes shared by a field.
                                    // Replace the owning type so the printer receives a real TYPE transition.
                                    val projection = variableTypes.firstOrNull { it.variable === variable } ?: run {
                                        val copy = variable.type.clone()
                                        val references = IdentityHashMap<ClassOrInterfaceType, ClassOrInterfaceType>()
                                        variable.type.findAll(ClassOrInterfaceType::class.java)
                                            .zip(copy.findAll(ClassOrInterfaceType::class.java)).forEach { (original, cloned) -> references[original] = cloned }
                                        VariableTypeProjection(variable, copy, references).also { variableTypes += it }
                                    }
                                    val target = requireNotNull(projection.references[node])
                                    target.setName(newSimple)
                                    if (qualified) target.setScope(StaticJavaParser.parseClassOrInterfaceType(rule.to.substringBeforeLast('.')))
                                    if (genericArguments != null) target.setTypeArguments(genericArguments)
                                } else actions += {
                                    val replacement = node.clone().setName(newSimple)
                                    if (qualified) replacement.setScope(StaticJavaParser.parseClassOrInterfaceType(rule.to.substringBeforeLast('.')))
                                    if (genericArguments != null) replacement.setTypeArguments(genericArguments)
                                    // Clones retain lexical token data. Reparse the changed type before attaching it.
                                    node.replace(StaticJavaParser.parseClassOrInterfaceType(replacement.toString()))
                                }
                            }
                        }
                        unit.findAll(NameExpr::class.java).filter { it.nameAsString == simple }.forEach { node ->
                            val scope = JavaParserFactory.getContext(node, types())
                            if (!scope.solveSymbol(simple).isSolved) {
                                val resolved = scope.solveType(simple)
                                if (resolved.isSolved && resolved.correspondingDeclaration.isReferenceType &&
                                    resolved.correspondingDeclaration.asReferenceType().qualifiedName == rule.from) {
                                    val qualified = needsQualification(node, expression = true)
                                    actions += {
                                        if (qualified) node.replace(StaticJavaParser.parseExpression(rule.to))
                                        else node.setName(newSimple)
                                    }
                                }
                            }
                        }
                        unit.findAll(FieldAccessExpr::class.java).filter { it.toString() == rule.from }.forEach { node ->
                            val scope = JavaParserFactory.getContext(node, types())
                            if (!scope.solveSymbol(rule.from.substringBefore('.')).isSolved) {
                                val resolved = scope.solveType(rule.from)
                                if (resolved.isSolved && resolved.correspondingDeclaration.isReferenceType &&
                                    resolved.correspondingDeclaration.asReferenceType().qualifiedName == rule.from) {
                                    actions += { node.replace(StaticJavaParser.parseExpression(rule.to)) }
                                }
                            }
                        }
                        unit.imports.filter { it.nameAsString == rule.from || (it.isStatic && it.nameAsString.startsWith(rule.from + ".")) }
                            .forEach { imported ->
                                val replacement = rule.to + imported.nameAsString.removePrefix(rule.from)
                                actions += {
                                    if (unitCollision && !imported.isStatic) imported.remove()
                                    else imported.setName(replacement)
                                }
                            }
                    }
                    for (call in unit.findAll(MethodCallExpr::class.java)) {
                        val possible = delta.methods.filter { it.name == call.nameAsString &&
                            if (it.variadic) call.arguments.size >= it.parameters.size - 1 else it.parameters.size == call.arguments.size }
                        if (possible.isEmpty()) continue
                        val resolved = call.resolve()
                        val owner = resolved.declaringType().qualifiedName
                        val parameters = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
                        val method = possible.singleOrNull { it.owner == owner && it.parameters == parameters } ?: continue
                        if (method.targetScope != null) {
                            val scope = call.scope.orElseThrow { IllegalArgumentException("Static API migration needs an explicit type scope: $call") }
                            val scopeText = scope.toString()
                            require(scopeText == method.owner || scopeText == method.owner.substringAfterLast('.')) {
                                "Static API receiver has evaluation effects that need a separate rule: $call"
                            }
                        }
                        actions += {
                            call.setName(method.targetName)
                            method.targetScope?.let { call.setScope(StaticJavaParser.parseExpression(it)) }
                            method.bundleType?.let { type ->
                                val bundle = com.github.javaparser.ast.expr.ObjectCreationExpr()
                                    .setType(StaticJavaParser.parseClassOrInterfaceType(type))
                                call.arguments.forEach { bundle.addArgument(it.clone()) }
                                method.bundleExtraArguments.forEach { bundle.addArgument(StaticJavaParser.parseExpression(it)) }
                                call.setArguments(com.github.javaparser.ast.NodeList(bundle))
                            }
                            method.appendArguments.forEach { call.addArgument(StaticJavaParser.parseExpression(it)) }
                        }
                    }
                    for (field in unit.findAll(FieldAccessExpr::class.java)) {
                        val candidates = delta.fields.filter { it.name == field.nameAsString }
                        if (candidates.isEmpty()) continue
                        val resolved = field.resolve()
                        if (!resolved.isField) continue
                        val contract = candidates.singleOrNull { it.owner == resolved.asField().declaringType().qualifiedName } ?: continue
                        actions += { field.replace(MethodCallExpr(field.scope.clone(), contract.getter)) }
                    }
                    variableTypes.forEach { projection -> actions += { projection.variable.setType(projection.replacement) } }
                    val apiActionCount = actions.size
                    actions += Neo2612PropertyContracts.plan(unit, types())
                    actions += Neo2612Registrations.plan(unit, constructorIds, types())
                    actions += Neo2612ScreenContracts.plan(unit)
                    actions += Neo2612InputContracts.plan(unit)
                    actions += Neo2612PlayerContracts.plan(unit)
                    actions += Neo2612RepairContracts.plan(unit)
                    val itemActions = Neo2612ItemContracts.plan(unit)
                    actions += itemActions
                    val recipeActions = recipes.plan(project, unit)
                    actions += recipeActions
                    actions += serializers.plan(unit)
                    actions += specialRecipes.plan(unit)
                    actions += datagen.plan(project, unit)
                    actions += tags.plan(project, unit)
                    actions += nbt.plan(project, unit, types())
                    actions += transfers.plan(project, unit)
                    actions += storage.plan(project, unit, reprintExpressions)
                    actions += outlines.plan(project, unit)
                    val visualActions = visuals?.plan(project, unit).orEmpty()
                    actions += visualActions
                    actions += Neo2612ClientBoundaries.plan(unit, delta.types.filter { it.from != it.to }.map { it.from }.toSet())
                    val semanticTransport = actions.size > apiActionCount
                    boundUnits += BoundJavaUnit(file, before, unit, actions, reprintExpressions,
                        semanticTransport, visualActions.isNotEmpty())
                } catch (failure: Exception) {
                    errors += "Cannot prove API type ownership in $file: ${failure.message}"
                }
        }
        try { constructorIds.validate() } catch (failure: Exception) {
            errors += "Cannot prove registry constructor identities: ${failure.message}"
        }
        // Bind the complete project before mutating any unit. Cross-file source
        // contracts can now refer to the same canonical AST nodes as local ones.
        if (errors.isEmpty()) for (bound in boundUnits) {
            try { bound.actions.forEach { it() } } catch (failure: Exception) {
                errors += "Cannot apply bound API contracts in ${bound.file}: ${failure.message}"
            }
        }
        if (errors.isEmpty()) for (bound in boundUnits) {
            try { constructorIds.actions(bound.unit).forEach { it() } } catch (failure: Exception) {
                errors += "Cannot apply source constructor identities in ${bound.file}: ${failure.message}"
            }
        }
        if (errors.isEmpty()) for (bound in boundUnits) {
            val unit = bound.unit
            try {
                    // Constructor and method-reference type tokens are not always observed by the lexical printer.
                    // Reattach the complete, now-planned expression after all child rewrites have run.
                    bound.reprints.forEach { creation ->
                        if (creation.findCompilationUnit().orElse(null) !== unit) return@forEach
                        val planned = StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>(creation.toString())
                        val placeholder = com.github.javaparser.ast.expr.NullLiteralExpr()
                        // An equal-node replacement suppresses the observer event; make the transition explicit.
                        check(creation.replace(placeholder))
                        check(placeholder.replace(planned))
                    }
                    if (bound.actions.isNotEmpty() || constructorIds.actions(unit).isNotEmpty()) {
                        val printed = LexicalPreservingPrinter.print(unit)
                        Neo2612PrintedSource.verify(unit, printed, targetParser)
                        if (printed != bound.before) {
                            updates[bound.file] = printed
                            changes += Change(bound.file, 1, "Migrate source-resolved Java contracts", bound.before, printed,
                                if (bound.semanticTransport || constructorIds.actions(unit).isNotEmpty()) Confidence.MEDIUM else Confidence.HIGH,
                                if (!bound.visualTransport) "neo2612-resolved-api-types" else "neo2612-legacy-item-visuals")
                        }
                    }
                } catch (failure: Exception) {
                    errors += "Cannot print bound API contracts in ${bound.file}: ${failure.message}"
                }
        }
        if (errors.isEmpty()) for ((file, content) in visuals?.generated(project).orEmpty() + recipes.generated(project) + serializers.generated() + specialRecipes.generated() + nbt.generated(project) + datagen.generated(project, visuals) + tags.generated(project) + transfers.generated(project) + storage.generated(project) + outlines.generated(project)) {
            require(!file.exists() || file.readText() == content) { "Generated item visual helper conflicts with an input file: $file" }
            require(targetParser.parse(content).isSuccessful)
            if (!file.exists()) {
                updates[file] = content
                changes += Change(file, 1, "Generate target API compatibility helper", "", content, Confidence.MEDIUM,
                    if (file.name == "LegacyItemVisuals.java") "neo2612-legacy-item-visuals" else "neo2612-special-recipe")
            }
        }
        if (write && errors.isEmpty()) updates.forEach { (file, after) -> file.parent.createDirectories(); file.writeText(after) }
        return PassResult(name, if (errors.isEmpty()) changes else emptyList(), errors)
    }

    private fun targetArguments(rule: TypeDelta, arguments: List<Type>): com.github.javaparser.ast.NodeList<Type> =
        com.github.javaparser.ast.NodeList(rule.targetTypeArguments.map { template ->
            val target = Regex("@(\\d+)@").replace(template) { match ->
                requireNotNull(arguments.getOrNull(match.groupValues[1].toInt())) {
                    "Generic target projection needs a source argument: ${rule.from}"
                }.toString()
            }
            StaticJavaParser.parseType(target)
        })

    /** Project nested source arguments before a specialization creates its new generic containers. */
    private fun projectTypeArgument(source: Type, project: Path): Type {
        val copy = source.clone()
        val pairs = source.findAll(ClassOrInterfaceType::class.java).zip(copy.findAll(ClassOrInterfaceType::class.java))
        for ((original, target) in pairs.asReversed()) {
            val candidates = delta.types.filter { it.from.substringAfterLast('.') == original.nameAsString }
            if (candidates.isEmpty()) continue
            val resolved = original.resolve()
            if (!resolved.isReferenceType) continue
            val raw = candidates.singleOrNull { it.from == resolved.asReferenceType().qualifiedName } ?: continue
            val rule = if (raw.to.contains("@MODID@")) raw.copy(to = raw.to.replace("@MODID@", datagen.modId(project))) else raw
            target.setName(rule.to.substringAfterLast('.'))
            target.setScope(StaticJavaParser.parseClassOrInterfaceType(rule.to.substringBeforeLast('.')))
            if (rule.targetTypeArguments.isNotEmpty()) target.setTypeArguments(targetArguments(rule,
                target.typeArguments.orElseGet { com.github.javaparser.ast.NodeList() }.toList()))
        }
        return copy
    }

    companion object {
        private fun loadDelta() = Json.decodeFromString<ApiTypes>(requireNotNull(
            Neo2612ApiTypesPass::class.java.getResourceAsStream("/rules/neoforge1211to2612/api-types.json")
        ).bufferedReader().use { it.readText() })

        fun needsSymbols(project: Path): Boolean {
            val source = project.resolve("src/main/java")
            if (!source.isDirectory()) return false
            val delta = loadDelta()
            val names = (delta.types.map { it.from } + delta.methods.map { it.owner } + delta.fields.map { it.owner } +
                listOf("net.neoforged.neoforge.registries.DeferredRegister", "net.minecraft.client.renderer.item.ItemProperties",
                    "net.neoforged.neoforge.items.IItemHandler",
                    "net.neoforged.neoforge.items.ItemStackHandler",
                    "net.neoforged.neoforge.client.event.RenderHighlightEvent",
                    "net.neoforged.api.distmarker.OnlyIn",
                    "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent", "net.minecraft.world.InteractionResultHolder",
                    "net.minecraft.world.item.Item", "net.minecraft.world.level.Level", "net.minecraft.world.item.crafting.CustomRecipe",
                    "net.minecraft.world.item.crafting.RecipeSerializer",
                    "net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer")).distinct()
                .map { Regex("\\b${Regex.escape(it.substringAfterLast('.'))}\\b") }
            return Files.walk(source).use { files -> files.filter { it.isRegularFile() && it.extension == "java" }
                .anyMatch { file -> val active = SourceMask.mask(file.readText()); names.any { it.containsMatchIn(active) } } }
        }
    }
}
