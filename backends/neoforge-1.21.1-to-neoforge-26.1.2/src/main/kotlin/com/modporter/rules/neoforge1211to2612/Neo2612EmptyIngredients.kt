package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path
import java.util.IdentityHashMap

/** Keep the 1.21.1 explicitly empty ingredient distinct from an accidentally empty tag. */
internal class Neo2612EmptyIngredients(private val project: Path, units: List<CompilationUnit>, private val types: TypeSolver,
                                     required: Boolean = false) {
    private val owner = "net.minecraft.world.item.crafting.Ingredient"
    private val customIngredientInterface = "net.neoforged.neoforge.common.crafting.ICustomIngredient"
    private val actions = IdentityHashMap<CompilationUnit, MutableList<Pair<Node, () -> Unit>>>()
    private val claimedCalls = java.util.Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
    private var used = required
    private var stacksUsed = false
    val usesStacks: Boolean get() = stacksUsed
    fun requireEmpty() { used = true }
    fun ownsCall(call: MethodCallExpr): Boolean = call in claimedCalls
    private val removedCodecFields = setOf("CODEC_NONEMPTY", "MAP_CODEC_NONEMPTY", "LIST_CODEC", "LIST_CODEC_NONEMPTY")
    private val codecFields = removedCodecFields + setOf("CODEC", "CONTENTS_STREAM_CODEC")
    private val emptyAndCodecFields = codecFields + "EMPTY"
    private val target by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.recipes.LegacyEmptyIngredient" }
    private val stackAdapter by lazy { "${target.substringBeforeLast('.')}.LegacyIngredientStacks" }
    private val customIngredientOwners = mutableListOf<String>()

    init {
        for (unit in units) {
            for (declaration in unit.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java)) {
                if (declaration is ClassOrInterfaceDeclaration && declaration.isInterface) continue
                if (declaration !is ClassOrInterfaceDeclaration && declaration !is com.github.javaparser.ast.body.RecordDeclaration) continue
                val implementedTypes = when (declaration) {
                    is ClassOrInterfaceDeclaration -> declaration.implementedTypes
                    is com.github.javaparser.ast.body.RecordDeclaration -> declaration.implementedTypes
                    else -> emptyList()
                }
                val implementsCustom = implementedTypes.any {
                    it.toString() == customIngredientInterface || it.nameAsString == "ICustomIngredient"
                } || runCatching {
                    declaration.resolve().allAncestors.any { it.qualifiedName == customIngredientInterface }
                }.getOrDefault(false)
                if (!implementsCustom) continue
                val stacks = declaration.getMethodsByName("getItems").singleOrNull {
                    it.parameters.isEmpty() && (it.typeAsString.endsWith("Stream<ItemStack>") ||
                        it.typeAsString == "java.util.stream.Stream<net.minecraft.world.item.ItemStack>")
                } ?: continue
                if (declaration.getMethodsByName("items").isNotEmpty()) continue
                if (declaration.isPublic) {
                    declaration.fullyQualifiedName.orElse(null)?.let { customIngredientOwners += it }
                }
                planCustomIngredientStacks(unit, declaration, stacks)
            }
        }
        val preserveStacks = customIngredientOwners.isNotEmpty() || required
        if (preserveStacks) for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "of" && call.arguments.size == 1 &&
                call.scope.map { it.toString() == "Ingredient" || it.toString() == owner }.orElse(false) &&
                typeScope(call.scope.orElseThrow())) {
                val factory = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
                if (factory?.declaringType()?.qualifiedName == owner && factory.numberOfParams == 1 &&
                    factory.getParam(0).type.describe() == "net.minecraft.world.item.ItemStack[]" &&
                    Neo2612Resolution.type(call.getArgument(0), types).describe() == "net.minecraft.world.item.ItemStack") {
                    stacksUsed = true
                    used = true
                    claimedCalls += call
                    actions.getOrPut(unit) { mutableListOf() } += call to {
                        call.setScope(StaticJavaParser.parseExpression(stackAdapter))
                    }
                }
            }
            if (call.nameAsString != "getItems" || call.arguments.isNotEmpty() || call.scope.isEmpty) continue
            if (Neo2612CookingAndIngredientTemplates.isDeferredRepairStackCall(call, types)) continue
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (method.declaringType().qualifiedName != owner) continue
            stacksUsed = true
            used = true
            claimedCalls += call
            actions.getOrPut(unit) { mutableListOf() } += call to {
                val receiver = call.scope.orElseThrow()
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(stackAdapter), "getItems")
                check(call.replace(replacement)) { "Ingredient stack lookup left its receiver: $call" }
                replacement.addArgument(receiver)
            }
        }
        for (unit in units) for (value in unit.findAll(Expression::class.java)) {
            val name = when (value) { is NameExpr -> value.nameAsString; is FieldAccessExpr -> value.nameAsString; else -> continue }
            if (name != "EMPTY") continue
            if (value is FieldAccessExpr && !ingredientScope(value.scope)) continue
            if (value is NameExpr && unit.imports.none { it.isStatic && (it.nameAsString == "$owner.EMPTY" || it.isAsterisk && it.nameAsString == owner) }) continue
            val field = if (value is NameExpr) value.resolve() else Neo2612Resolution.field(value as FieldAccessExpr, types)
            if (!field.isField || field.asField().declaringType().qualifiedName != owner) continue
            planField(unit, value, name); used = true
        }
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "of" && it.arguments.isEmpty() }) {
            if (call.scope.isPresent && !ingredientScope(call.scope.orElseThrow())) continue
            if (call.scope.isEmpty && unit.imports.none { it.isStatic && (it.nameAsString == "$owner.of" || it.isAsterisk && it.nameAsString == owner) }) continue
            val method = Neo2612Resolution.method(call, types)
            if (method.declaringType().qualifiedName != owner) continue
            require(method.isStatic) { "Empty ingredient factory is not the source static method: $call" }
            val scope = call.scope.orElse(null)
            val evaluateScope = scope != null && !typeScope(scope)
            actions.getOrPut(unit) { mutableListOf() } += call to {
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(target), "empty")
                if (evaluateScope) replacement.addArgument(call.scope.orElseThrow().clone())
                call.replace(replacement)
            }
            used = true
        }
        for (unit in units) for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "of" }) {
            val method = try {
                reference.resolve()
            } catch (failure: RuntimeException) {
                // A generic stream can obscure overload selection for an unrelated ::of. Its resolved qualifier
                // and ancestry still prove whether it could reach an Ingredient factory.
                if (Neo2612Resolution.cannotBeOwnedBy(reference, setOf(owner), types)) continue
                throw failure
            }
            if (method.declaringType().qualifiedName != owner || method.numberOfParams != 0) continue
            require(typeScope(reference.scope)) { "Legacy empty ingredient factory reference needs a source type qualifier: $reference" }
            actions.getOrPut(unit) { mutableListOf() } += reference to {
                reference.setScope(TypeExpr(StaticJavaParser.parseClassOrInterfaceType(target))).setIdentifier("empty")
            }
            used = true
        }
        val referenceFields = units.flatMap { unit -> unit.findAll(MethodReferenceExpr::class.java).mapNotNull { reference ->
            referenceField(reference)?.let { Triple(unit, reference, it) }
        } }
        if (units.any { unit -> unit.findAll(MethodCallExpr::class.java).any { call ->
                call.nameAsString == "fromValues" && runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() == owner
            } }) used = true
        val codecExprs = mutableListOf<Triple<CompilationUnit, Expression, String>>()
        for (unit in units) for (value in unit.findAll(Expression::class.java)) {
            val name = when (value) { is NameExpr -> value.nameAsString; is FieldAccessExpr -> value.nameAsString; else -> continue }
            if (name !in codecFields) continue
            if (value is FieldAccessExpr && !ingredientScope(value.scope)) continue
            if (value is NameExpr && unit.imports.none { it.isStatic && (it.nameAsString == "$owner.$name" || it.isAsterisk && it.nameAsString == owner) }) continue
            val field = if (value is NameExpr) value.resolve() else Neo2612Resolution.field(value as FieldAccessExpr, types)
            if (field.isField && field.asField().declaringType().qualifiedName == owner) {
                codecExprs += Triple(unit, value, name)
                if (name in removedCodecFields) used = true
            }
        }
        if (referenceFields.any { it.third.first == "EMPTY" || it.third.first in removedCodecFields }) used = true
        if (used) {
            require(!Neo2612GeneratedMixins().isLibrary(project)) { "A library's legacy empty ingredient needs a consuming mod to own its native ingredient type registration" }
            for ((unit, reference, field) in referenceFields) {
                require(field.first == "EMPTY" || field.second == null) { "Legacy ingredient codec reference has an effectful qualifier: $reference" }
                actions.getOrPut(unit) { mutableListOf() } += reference to {
                    val scope = field.second?.let { MethodCallExpr(StaticJavaParser.parseExpression(target), "empty").addArgument(it.clone()) }
                        ?: StaticJavaParser.parseExpression<Expression>("$target.${field.first}")
                    reference.setScope(scope)
                }
            }
            for ((unit, value, name) in codecExprs) planField(unit, value, name)
            for (unit in units) {
                for (call in unit.findAll(MethodCallExpr::class.java).filter { it.arguments.isEmpty() && it.nameAsString in setOf("isEmpty", "isCustom", "getCustomIngredient") }) {
                    if (call.scope.isEmpty || !ingredientScope(call.scope.orElseThrow())) continue
                    if (Neo2612Resolution.method(call, types).declaringType().qualifiedName != owner) continue
                    call.scope.orElseThrow { IllegalArgumentException("Legacy ingredient metadata query needs an explicit source receiver: $call") }
                    val method = call.nameAsString
                    actions.getOrPut(unit) { mutableListOf() } += call to {
                        val receiver = call.scope.orElseThrow()
                        val replacement = MethodCallExpr(StaticJavaParser.parseExpression(target), method)
                        check(call.replace(replacement)) { "Bound ingredient metadata query was detached: $call" }
                        // A later recipe rule can still own an ingredient-list read inside this receiver.
                        replacement.addArgument(receiver)
                    }
                }
                for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier in setOf("isEmpty", "isCustom", "getCustomIngredient") }) {
                    val method = metadataReference(reference) ?: continue
                    if (method.declaringType().qualifiedName != owner || method.numberOfParams != 0) continue
                    val unbound = typeScope(reference.scope)
                    actions.getOrPut(unit) { mutableListOf() } += reference to {
                        val scope: Expression = if (unbound) TypeExpr(StaticJavaParser.parseClassOrInterfaceType(target))
                            else ObjectCreationExpr().setType("$target.Bound").addArgument(reference.scope.let {
                                if (it is TypeExpr) StaticJavaParser.parseExpression<Expression>(it.toString()) else it.clone()
                            })
                        reference.setScope(scope)
                    }
                }
                for (imported in unit.imports.filter { it.isStatic && !it.isAsterisk &&
                        it.nameAsString in emptyAndCodecFields.map { name -> "$owner.$name" } }) {
                    actions.getOrPut(unit) { mutableListOf() } += imported to { imported.remove() }
                }
            }
            for ((_, edits) in actions) for ((node, _) in edits) if (node is Expression) require(!JavaParserFactory.getContext(node, types).solveSymbol("com").isSolved) {
                "Legacy empty ingredient target package is shadowed by a source value: $node"
            }
        }
    }

    private fun planCustomIngredientStacks(
        unit: CompilationUnit,
        declaration: com.github.javaparser.ast.body.TypeDeclaration<*>,
        stacks: com.github.javaparser.ast.body.MethodDeclaration
    ) {
        val tagLookups = declaration.findAll(MethodCallExpr::class.java).filter { call ->
            call.nameAsString == "getOrCreateTag" &&
                call.scope.map { it.toString().endsWith("BuiltInRegistries.BLOCK") }.orElse(false) &&
                call.arguments.size == 1
        }
        val override = stacks.getAnnotationByName("Override").orElse(null)
        actions.getOrPut(unit) { mutableListOf() } += declaration to {
            tagLookups.forEach { it.setName("getTagOrEmpty") }
            override?.let { check(it.remove()) }
            declaration.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override
                public java.util.stream.Stream<net.minecraft.core.Holder<net.minecraft.world.item.Item>> items() {
                    return getItems().map(net.minecraft.world.item.ItemStack::typeHolder);
                }
            """.trimIndent()))
        }
    }

    private fun ingredientScope(scope: Expression): Boolean {
        if (typeScope(scope)) return true
        val type = runCatching { Neo2612Resolution.referenceScope(scope, types) }.getOrNull() ?: return false
        return type.isReferenceType && type.asReferenceType().qualifiedName == owner
    }

    private fun metadataReference(reference: MethodReferenceExpr): ResolvedMethodDeclaration? {
        val resolved = runCatching { reference.resolve() }
        if (resolved.isSuccess) return resolved.getOrThrow()
        val scope = Neo2612Resolution.referenceScope(reference.scope, types)
        if (!scope.isReferenceType || scope.asReferenceType().qualifiedName != owner) return null
        return scope.asReferenceType().typeDeclaration.orElseThrow().declaredMethods.singleOrNull {
            it.name == reference.identifier && it.numberOfParams == 0 && !it.isStatic
        } ?: throw resolved.exceptionOrNull()!!
    }
    private fun referenceField(reference: MethodReferenceExpr): Pair<String, Expression?>? {
        val scope = (reference.scope as? TypeExpr)?.type as? com.github.javaparser.ast.type.ClassOrInterfaceType ?: return null
        if (scope.nameAsString !in emptyAndCodecFields || scope.scope.isEmpty) return null
        val prefix = TypeExpr(scope.scope.orElseThrow().clone()).also { it.setParentNode(reference) }
        val type = Neo2612Resolution.referenceScope(prefix, types)
        if (!type.isReferenceType || type.asReferenceType().qualifiedName != owner) return null
        return scope.nameAsString to if (typeScope(prefix)) null else StaticJavaParser.parseExpression<Expression>(prefix.toString())
    }

    private fun typeScope(scope: Expression): Boolean {
        val text = scope.toString()
        if (scope !is NameExpr && scope !is FieldAccessExpr && scope !is TypeExpr) return false
        val context = JavaParserFactory.getContext(scope, types)
        if (context.solveSymbol(text.substringBefore('.')).isSolved) return false
        val type = context.solveType(text)
        return type.isSolved && type.correspondingDeclaration.qualifiedName == owner
    }
    private fun planField(unit: CompilationUnit, value: Expression, name: String) {
        val scope = (value as? FieldAccessExpr)?.scope
        val evaluated = scope?.takeUnless { typeScope(it) }
        require(name == "EMPTY" || evaluated == null) { "Legacy ingredient codec field has an effectful qualifier that needs explicit transport: $value" }
        actions.getOrPut(unit) { mutableListOf() } += value to {
            value.replace(if (evaluated != null) MethodCallExpr(StaticJavaParser.parseExpression(target), "empty").addArgument((value as FieldAccessExpr).scope.clone())
                else StaticJavaParser.parseExpression<Expression>("$target.$name"))
        }
    }
    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty().sortedByDescending { (node, _) ->
        generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }.count()
    }.map { it.second }
    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val mod = Neo2612Datagen().modId(project)
        val helpers = if (stacksUsed) listOf(target, stackAdapter) else listOf(target)
        return helpers.associate { qualified ->
            val name = qualified.substringAfterLast('.')
            val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
                .bufferedReader().use { it.readText() }
                .replace("@PACKAGE@", qualified.substringBeforeLast('.'))
                .replace("@DATAGEN_PACKAGE@", "com.modporter.generated.$mod.v2612.datagen")
                .replace("@MODID@", mod)
            val customCases = customIngredientOwners.joinToString("\n            ") { owner ->
                "case $owner customStacks -> customStacks.getItems();"
            }
            project.resolve("src/main/java/${qualified.replace('.', '/')}.java") to
                source.replace("@CUSTOM_INGREDIENT_STACK_CASES@", customCases)
        }
    }
}
