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
private data class TypeDelta(val from: String, val to: String, val targetSource: String, val targetSourceSha256: String)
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

/** Rewrites resolved type references. A value or inherited field named like a type keeps its identity. */
class Neo2612ApiTypesPass(
    context: MigrationContext,
    private val configuration: () -> ParserConfiguration,
    private val types: () -> TypeSolver,
    private val visuals: Neo2612ItemVisuals? = null,
    private val recipes: Neo2612Recipes = Neo2612Recipes(),
    private val nbt: Neo2612NbtContracts = Neo2612NbtContracts()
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
        Files.walk(source).use { files ->
            files.filter { it.isRegularFile() && it.extension == "java" }.sorted().forEach { file ->
                val before = file.readText()
                try {
                    val result = parser.parse(before)
                    require(result.isSuccessful) { "Cannot bind source syntax: ${result.problems}" }
                    val unit = LexicalPreservingPrinter.setup(result.result.orElseThrow())
                    val actions = mutableListOf<() -> Unit>()
                    val variableTypes = mutableListOf<VariableTypeProjection>()
                    for (rule in delta.types) {
                        val simple = rule.from.substringAfterLast('.')
                        val newSimple = rule.to.substringAfterLast('.')
                        val relevant = unit.imports.any { it.nameAsString == rule.from || it.nameAsString.startsWith(rule.from + ".") ||
                            (it.isAsterisk && !it.isStatic && it.nameAsString == rule.from.substringBeforeLast('.')) } ||
                            SourceMask.mask(before).contains(rule.from)
                        if (!relevant) continue
                        val unitCollision = unit.imports.any { !it.isStatic && it.nameAsString.substringAfterLast('.') == newSimple && it.nameAsString != rule.to } ||
                            unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == newSimple } ||
                            unit.findAll(TypeParameter::class.java).any { it.nameAsString == newSimple }
                        fun needsQualification(node: Node, expression: Boolean = false): Boolean {
                            if (unitCollision) return true
                            val scope = JavaParserFactory.getContext(node, types())
                            if (expression && scope.solveSymbol(newSimple).isSolved) return true
                            val existing = scope.solveType(newSimple)
                            return existing.isSolved && existing.correspondingDeclaration.qualifiedName != rule.to
                        }
                        unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == simple }.forEach { node ->
                            val resolved = node.resolve()
                            if (resolved.isReferenceType && resolved.asReferenceType().qualifiedName == rule.from) {
                                val qualified = node.nameWithScope == rule.from || needsQualification(node)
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
                                } else actions += {
                                    node.setName(newSimple)
                                    if (qualified) node.setScope(StaticJavaParser.parseClassOrInterfaceType(rule.to.substringBeforeLast('.')))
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
                    actions += Neo2612Registrations.plan(unit)
                    actions += Neo2612ScreenContracts.plan(unit)
                    val itemActions = Neo2612ItemContracts.plan(unit)
                    actions += itemActions
                    val recipeActions = recipes.plan(project, unit)
                    actions += recipeActions
                    actions += nbt.plan(project, unit)
                    val visualActions = visuals?.plan(project, unit).orEmpty()
                    actions += visualActions
                    actions.forEach { it() }
                    if (actions.isNotEmpty()) {
                        val printed = LexicalPreservingPrinter.print(unit)
                        val reparsed = targetParser.parse(printed)
                        require(reparsed.isSuccessful) { "Printed target does not parse as Java 25" }
                        // Normalize constructor defaults through the independent pretty printer.
                        // Empty optional AST containers can differ while representing identical Java.
                        val planned = targetParser.parse(unit.toString())
                        require(planned.isSuccessful && planned.result.orElseThrow() == reparsed.result.orElseThrow()) {
                            val expected = unit.toString().lines()
                            val actual = reparsed.result.orElseThrow().toString().lines()
                            val index = (0 until maxOf(expected.size, actual.size)).firstOrNull { expected.getOrNull(it) != actual.getOrNull(it) }
                            "Printed target differs from the planned AST; source was not changed. " +
                                "First canonical difference at ${index?.plus(1)}: expected=${index?.let { expected.getOrNull(it) }}; printed=${index?.let { actual.getOrNull(it) }}"
                        }
                        if (printed != before) {
                            updates[file] = printed
                            changes += Change(file, 1, "Migrate source-resolved Java contracts", before, printed,
                                if (visualActions.isEmpty() && itemActions.isEmpty() && recipeActions.isEmpty()) Confidence.HIGH else Confidence.MEDIUM,
                                if (visualActions.isEmpty()) "neo2612-resolved-api-types" else "neo2612-legacy-item-visuals")
                        }
                    }
                } catch (failure: Exception) {
                    errors += "Cannot prove API type ownership in $file: ${failure.message}"
                }
            }
        }
        if (errors.isEmpty()) for ((file, content) in visuals?.generated(project).orEmpty() + recipes.generated(project) + nbt.generated(project)) {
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
                    "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent", "net.minecraft.world.InteractionResultHolder",
                    "net.minecraft.world.item.Item", "net.minecraft.world.level.Level", "net.minecraft.world.item.crafting.CustomRecipe",
                    "net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer")).distinct()
                .map { Regex("\\b${Regex.escape(it.substringAfterLast('.'))}\\b") }
            return Files.walk(source).use { files -> files.filter { it.isRegularFile() && it.extension == "java" }
                .anyMatch { file -> val active = SourceMask.mask(file.readText()); names.any { it.containsMatchIn(active) } } }
        }
    }
}
