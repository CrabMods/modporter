// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Files
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * The old living-entity key is not an Optional unwrap: player types still had derived keys, Mob had an override,
 * and Sheep selected its colour before rolling. Only a closed local ID -> immediate native loot roll is supported.
 * Its table lookup also needs an old view of the vanilla sheep tables, whose pool split changed in the target.
 */
internal class Neo2612EntityLootQueries(
    private val project: Path, private val units: List<CompilationUnit>, private val types: TypeSolver,
    private val mixins: Neo2612GeneratedMixins
) {
    private val plans = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val defaultLootOwners = IdentityHashMap<CompilationUnit, MutableList<ClassOrInterfaceDeclaration>>()
    private val transportedDefaultLootClasses = java.util.Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>())
    private val owner by lazy { requireNotNull(Neo2612ModMetadata.supportOwner(project)) }
    private val pkg by lazy { "com.modporter.generated.$owner.v2612.entityloot" }
    private val prefix by lazy { "modporter\$${owner.replace(Regex("[^A-Za-z0-9_]"), "_")}\$entityLoot\$" }
    private val helper get() = "$pkg.LegacyEntityLoot"
    private var count = 0

    init {
        if (types.tryToSolveType(LIVING).isSolved) for (unit in units) {
            for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "getLootTable" }) {
                val resolution = runCatching { reference.resolve() }
                if (resolution.isFailure) {
                    val scope = runCatching { Neo2612Resolution.referenceScope(reference.scope, types) }.getOrNull()
                    val living = scope?.isReferenceType == true && scope.asReferenceType().let { it.qualifiedName == LIVING || it.allAncestors.any { ancestor -> ancestor.qualifiedName == LIVING } }
                    require(!living) {
                        "Cannot bind possible old entity loot method reference: $reference"
                    }
                } else require(!legacy(resolution.getOrThrow())) { "Entity loot method references need creation-time transport: $reference" }
            }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "getLootTable" || call.arguments.isNotEmpty()) continue
                if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(LIVING), types)) continue
                val resolution = runCatching { Neo2612Resolution.method(call, types) }
                if (resolution.isFailure) {
                    require(unrelatedRegistrateEntry(call)) {
                        "Cannot bind possible old entity loot call: $call"
                    }
                    continue
                }
                val method = resolution.getOrThrow()
                if (!legacy(method)) continue
                require(method.declaringType().qualifiedName in setOf(LIVING, MOB)) { "Linked entity loot override needs virtual transport: $call" }
                val receiver = call.scope.orElse(null)
                require(receiver != null && receiver !is SuperExpr) { "Entity loot query needs explicit ordinary dispatch: $call" }
                require(!JavaParserFactory.getContext(call, types).solveSymbol("com").isSolved) { "Entity loot support package is shadowed by a value named com" }
                val id = call.parentNode.orElse(null) as? MethodCallExpr
                if (id != null && id.scope.orElse(null) === call && id.arguments.isEmpty() && id.nameAsString == "location" &&
                    Neo2612Resolution.method(id, types).declaringType().qualifiedName == KEY
                ) {
                    val parent = id.parentNode.orElse(null)
                    if (parent is com.github.javaparser.ast.stmt.ReturnStmt && parent.expression.orElse(null) === id) {
                        plans.getOrPut(unit) { mutableListOf() } += {
                            val mapped = MethodCallExpr(call.clone(), "map")
                                .addArgument(StaticJavaParser.parseExpression<Expression>("net.minecraft.resources.ResourceKey::identifier"))
                            val replacement = MethodCallExpr(mapped, "orElse")
                                .addArgument(StaticJavaParser.parseExpression<Expression>("net.minecraft.resources.Identifier.withDefaultNamespace(\"empty\")"))
                            check(id.replace(replacement))
                        }
                        continue
                    }
                    val local = id.parentNode.orElse(null) as? VariableDeclarator
                    require(local != null && local.initializer.orElse(null) === id && local.parentNode.orElse(null) is VariableDeclarationExpr) {
                        "Entity loot ID must initialize a method-local variable: $id"
                    }
                    val enclosing = local.findAncestor(MethodDeclaration::class.java).orElseThrow()
                    require(enclosing.findAll(VariableDeclarator::class.java).count { it.nameAsString == local.nameAsString } == 1 &&
                        enclosing.findAll(com.github.javaparser.ast.body.Parameter::class.java).none { it.nameAsString == local.nameAsString }) {
                        "Entity loot local has a shadowed binding: ${local.nameAsString}"
                    }
                    val uses = enclosing.findAll(NameExpr::class.java).filter { it.nameAsString == local.nameAsString }
                    require(uses.isNotEmpty()) { "Unused entity loot keys need a separate key-only contract" }
                    for (use in uses) {
                        require(generateSequence(use.parentNode.orElse(null)) { it.parentNode.orElse(null) }.takeWhile { it !== enclosing }
                            .none { it is LambdaExpr || it is ClassOrInterfaceDeclaration || it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) {
                            "Entity loot key is captured across a deferred boundary: $use"
                        }
                        val key = use.parentNode.orElse(null) as? MethodCallExpr
                        require(key != null && key.nameAsString == "create" && key.arguments.size == 2 && key.getArgument(1) === use &&
                            Neo2612Resolution.method(key, types).let { it.isStatic && it.declaringType().qualifiedName == KEY } &&
                            (key.getArgument(0) as? FieldAccessExpr)?.let { it.nameAsString == "LOOT_TABLE" &&
                                runCatching { it.resolve().asField().declaringType().qualifiedName }.getOrNull() == REGISTRIES } == true) {
                            "Entity loot ID escapes its native loot-key reconstruction: $use"
                        }
                        val lookup = key.parentNode.orElse(null) as? MethodCallExpr
                        require(lookup != null && lookup.nameAsString == "getLootTable" && lookup.arguments.size == 1 && lookup.getArgument(0) === key &&
                            Neo2612Resolution.method(lookup, types).declaringType().qualifiedName == TABLES && lookup.scope.isPresent) {
                            "Entity loot key escapes its native table lookup: $key"
                        }
                        val roll = lookup.parentNode.orElse(null) as? MethodCallExpr
                        require(roll != null && roll.scope.orElse(null) === lookup && roll.nameAsString == "getRandomItems" &&
                            Neo2612Resolution.method(roll, types).let { it.declaringType().qualifiedName == TABLE &&
                                it.numberOfParams > 0 && it.getParam(0).type.erasure().describe() == PARAMS }) {
                            "Entity loot table must be rolled immediately with native LootParams: $lookup"
                        }
                        val scope = lookup.scope.orElseThrow()
                        plans.getOrPut(unit) { mutableListOf() } += {
                            lookup.setScope(StaticJavaParser.parseExpression(helper)); lookup.arguments.addFirst(scope)
                        }
                    }
                    plans.getOrPut(unit) { mutableListOf() } += {
                        call.setScope(StaticJavaParser.parseExpression(helper)); call.arguments.addFirst(receiver)
                    }
                    count++
                } else {
                    val directLookup = call.parentNode.orElse(null) as? MethodCallExpr
                    require(directLookup != null && directLookup.nameAsString == "getLootTable" && directLookup.arguments.size == 1 &&
                        directLookup.getArgument(0) === call &&
                        Neo2612Resolution.method(directLookup, types).declaringType().qualifiedName == TABLES &&
                        directLookup.scope.isPresent) {
                        "Entity loot key escapes its closed ID consumer: $call"
                    }
                    verifyClosedTableLookup(directLookup)
                    val scope = directLookup.scope.orElseThrow()
                    plans.getOrPut(unit) { mutableListOf() } += {
                        call.setScope(StaticJavaParser.parseExpression(helper)); call.arguments.addFirst(receiver)
                        directLookup.setScope(StaticJavaParser.parseExpression(helper)); directLookup.arguments.addFirst(scope)
                    }
                    count++
                }
            }
        }
        if (types.tryToSolveType(MOB).isSolved) {
            val defaultLootCandidates = units.filterNot(Neo2612EntityRendering::isMixinUnit).flatMap { unit ->
                unit.findAll(ClassOrInterfaceDeclaration::class.java).mapNotNull { ownerClass ->
                    if (ownerClass.isInterface) return@mapNotNull null
                    val method = ownerClass.methods.singleOrNull {
                        it.nameAsString == "getDefaultLootTable" && it.parameters.isEmpty() && !it.isStatic && !it.isPrivate
                    } ?: return@mapNotNull null
                    val resolvedOwner = runCatching { ownerClass.resolve() }.getOrNull() ?: return@mapNotNull null
                    if (resolvedOwner.qualifiedName == MOB || resolvedOwner.allAncestors.none { it.qualifiedName == MOB }) return@mapNotNull null
                    val resolvedMethod = runCatching { method.resolve() }.getOrNull() ?: return@mapNotNull null
                    if (resolvedMethod.returnType.describe() != "$KEY<$TABLE>") return@mapNotNull null
                    Triple(unit, ownerClass, method) to resolvedOwner
                }
            }
            val candidateNames = defaultLootCandidates.map { it.second.qualifiedName }.toSet()
            for ((entry, resolvedOwner) in defaultLootCandidates) {
                val (unit, ownerClass, method) = entry
                val hasProjectOverrideAncestor = resolvedOwner.allAncestors.any { it.qualifiedName in candidateNames }
                transportedDefaultLootClasses += ownerClass
                val superCalls = if (!hasProjectOverrideAncestor) method.findAll(MethodCallExpr::class.java).filter { call ->
                    call.nameAsString == "getDefaultLootTable" && call.arguments.isEmpty() &&
                        call.scope.orElse(null).let { it is SuperExpr && it.typeName.isEmpty }
                } else emptyList()
                val isSheep = resolvedOwner.allAncestors.any { it.qualifiedName == "net.minecraft.world.entity.animal.Sheep" }
                val superReplacement = if (isSheep) {
                    "(!this.isSheared() ? net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.LOOT_TABLE, net.minecraft.resources.Identifier.withDefaultNamespace(\"entities/sheep/\" + this.getColor().getName())) : this.getType().getDefaultLootTable().orElse(null))"
                } else {
                    "this.getType().getDefaultLootTable().orElse(null)"
                }
                if (!hasProjectOverrideAncestor) {
                    defaultLootOwners.getOrPut(unit) { mutableListOf() } += ownerClass
                }
                plans.getOrPut(unit) { mutableListOf() } += {
                    if (!hasProjectOverrideAncestor) {
                        method.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") }
                    }
                    superCalls.forEach { superCall ->
                        check(superCall.replace(StaticJavaParser.parseExpression(superReplacement)))
                    }
                    if (!hasProjectOverrideAncestor && ownerClass.getMethodsByName("${prefix}defaultLootTable").isEmpty()) {
                        ownerClass.addMember(StaticJavaParser.parseBodyDeclaration(
                            "@Override public $KEY<$TABLE> ${prefix}defaultLootTable() { return this.getDefaultLootTable(); }"))
                    }
                }
            }
        }
        if (types.tryToSolveType(ENTITY_TYPE).isSolved) for (unit in units) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "getDefaultLootTable" || call.arguments.isNotEmpty()) continue
                if (call.scope.orElse(null) is SuperExpr) continue
                if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(ENTITY_TYPE), types)) continue
                val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
                if (method.isStatic || method.declaringType().qualifiedName != ENTITY_TYPE) continue
                if (method.returnType.describe() != "$KEY<$TABLE>") continue
                val parent = call.parentNode.orElse(null)
                if (parent is MethodCallExpr && parent.scope.orElse(null) === call &&
                    parent.nameAsString in setOf("orElse", "orElseThrow", "orElseGet", "isPresent", "isEmpty", "map", "flatMap", "filter", "or", "ifPresent", "stream")
                ) continue
                if (parent is com.github.javaparser.ast.stmt.ExpressionStmt) continue
                plans.getOrPut(unit) { mutableListOf() } += {
                    val replacement = MethodCallExpr(call.clone(), "orElse").addArgument(NullLiteralExpr())
                    check(call.replace(replacement))
                }
            }
        }
        if (count > 0 || defaultLootOwners.isNotEmpty()) {
            validateProject()
            val required = if (count > 0) SUPPORT else listOf("LegacyEntityLootMobAccess")
            for (name in required) require(!Files.exists(project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java"))) {
                "Entity loot support collides with source: $name"
            }
            if (count > 0) {
                register("LegacyEntityLootTypeMixin", ENTITY_TYPE, "c7c91de97d8f40e5a1056facebf3a1c26ec2d2d5f48163a26664775f9c974e56")
                register("LegacyEntityLootMobMixin", MOB, "e212c6b65898750bcfbd7dd357b762343fa93b87c01329b8e9ce7296ae22ce56")
                register("LegacyEntityLootTableMixin", TABLE, "55e74f515a477a1af9a2023dee2c045e8ab5f14f1988ba90d8ade2767e6ca7a1")
            }
            if (defaultLootOwners.isNotEmpty()) {
                register("LegacyEntityLootDefaultMobMixin", MOB, "e212c6b65898750bcfbd7dd357b762343fa93b87c01329b8e9ce7296ae22ce56")
            }
        }
    }

    private fun verifyClosedTableLookup(lookup: MethodCallExpr) {
        val roll = lookup.parentNode.orElse(null) as? MethodCallExpr
        if (roll != null && roll.scope.orElse(null) === lookup && roll.nameAsString == "getRandomItems" &&
            Neo2612Resolution.method(roll, types).let {
                it.declaringType().qualifiedName == TABLE && it.numberOfParams > 0 && it.getParam(0).type.erasure().describe() == PARAMS
            }
        ) return
        val local = lookup.parentNode.orElse(null) as? VariableDeclarator
        require(local != null && local.initializer.orElse(null) === lookup && local.parentNode.orElse(null) is VariableDeclarationExpr) {
            "Entity loot table must be rolled immediately or held by a closed local variable: $lookup"
        }
        val enclosing = local.findAncestor(MethodDeclaration::class.java).orElseThrow()
        require(enclosing.findAll(VariableDeclarator::class.java).count { it.nameAsString == local.nameAsString } == 1 &&
            enclosing.findAll(com.github.javaparser.ast.body.Parameter::class.java).none { it.nameAsString == local.nameAsString } &&
            enclosing.findAll(AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString == local.nameAsString }) {
            "Entity loot table local has a shadowed or reassigned binding: ${local.nameAsString}"
        }
        verifyClosedTableBinding(enclosing, local.nameAsString, mutableSetOf(), 0)
    }

    private fun verifyClosedTableBinding(
        enclosing: MethodDeclaration,
        bindingName: String,
        visiting: MutableSet<String>,
        depth: Int
    ) {
        require(depth <= 4) { "Entity loot table helper recursion depth exceeded for $bindingName" }
        val uses = enclosing.findAll(NameExpr::class.java).filter { it.nameAsString == bindingName }
        require(uses.isNotEmpty()) { "Entity loot table local is never rolled: $bindingName" }
        for (use in uses) {
            require(generateSequence(use.parentNode.orElse(null)) { it.parentNode.orElse(null) }.takeWhile { it !== enclosing }
                .none { it is LambdaExpr || it is ClassOrInterfaceDeclaration || it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) {
                "Entity loot table is captured across a deferred boundary: $use"
            }
            val call = use.parentNode.orElse(null) as? MethodCallExpr
                ?: throw IllegalArgumentException("Entity loot table escapes its closed consumer: $use")
            if (call.scope.orElse(null) === use) {
                val resolved = Neo2612Resolution.method(call, types)
                val validRoll = resolved.declaringType().qualifiedName == TABLE &&
                    ((call.nameAsString == "getRandomItems" && resolved.numberOfParams > 0 && resolved.getParam(0).type.erasure().describe() == PARAMS) ||
                        call.nameAsString == "shuffleAndSplitItems" ||
                        (call.nameAsString == "fill" && resolved.numberOfParams == 3 && resolved.getParam(1).type.erasure().describe() == PARAMS))
                require(validRoll) { "Entity loot table escapes into unsupported operation: $call" }
            } else {
                val argIndex = call.arguments.indexOfFirst { it === use }
                require(argIndex >= 0) { "Entity loot table escapes its closed consumer: $call" }
                val helperMethod = Neo2612Resolution.method(call, types)
                val helperDecl = helperMethod.toAst().orElse(null) as? MethodDeclaration
                val helperSig = helperMethod.qualifiedSignature
                val helperCu = helperDecl?.findCompilationUnit()?.orElse(null)
                val helperPath = helperCu?.storage?.orElse(null)?.path
                val projectOwned = helperDecl != null && helperDecl.body.isPresent && !helperDecl.isAbstract && !helperDecl.isNative &&
                    (units.any { it === helperCu } || helperPath != null &&
                        helperPath.toAbsolutePath().normalize().startsWith(project.toAbsolutePath().normalize()))
                require(projectOwned) { "Entity loot table escapes to external helper: $call" }
                val ownerType = helperDecl!!.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val overridable = !helperDecl.isStatic && !helperDecl.isPrivate && !helperDecl.isFinal && ownerType?.isFinal != true
                val hasOverride = overridable && run {
                    val ownerFqn = runCatching { helperMethod.declaringType().qualifiedName }.getOrNull()
                    units.flatMap { it.findAll(MethodDeclaration::class.java) }.any { other ->
                        other !== helperDecl && !other.isStatic && !other.isPrivate &&
                            other.nameAsString == helperDecl.nameAsString &&
                            other.parameters.size == helperDecl.parameters.size &&
                            runCatching {
                                ownerFqn != null && other.resolve().declaringType().allAncestors.any { it.qualifiedName == ownerFqn }
                            }.getOrDefault(false)
                    }
                }
                require(!hasOverride && (!overridable || !ClientContracts.isLibrary(project))) {
                    "Entity loot table helper is overridable: $call"
                }
                if (visiting.add(helperSig)) {
                    try {
                        val paramName = helperDecl.getParameter(argIndex).nameAsString
                        require(helperDecl.findAll(AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString == paramName }) {
                            "Entity loot table helper parameter is reassigned: $paramName"
                        }
                        verifyClosedTableBinding(helperDecl, paramName, visiting, depth + 1)
                    } finally {
                        visiting.remove(helperSig)
                    }
                }
            }
        }
    }

    private fun legacy(method: ResolvedMethodDeclaration) = !method.isStatic && method.name == "getLootTable" && method.numberOfParams == 0 &&
        method.returnType.describe() == "$KEY<$TABLE>" && (method.declaringType().qualifiedName == LIVING || method.declaringType().allAncestors.any { it.qualifiedName == LIVING })

    private fun validateProject() {
        for (unit in units) {
            for (method in unit.findAll(MethodDeclaration::class.java)) {
                val invocationHooks = method.annotations.flatMap { it.findAll(StringLiteralExpr::class.java) }.any { selector ->
                    val normalized = normalize(selector.value)
                    listOf(LIVING, MOB, TABLES).any { normalized.startsWith("L$it;getLootTable(") } ||
                        normalized.startsWith("L$ENTITY_TYPE;getDefaultLootTable(")
                }
                require(!invocationHooks) { "Source injection at an old entity loot invocation needs a combined transport: ${method.nameAsString}" }
                require(!method.nameAsString.startsWith(prefix)) { "Entity loot bridge collision: ${method.nameAsString}" }
                if (method.nameAsString !in setOf("getLootTable", "getDefaultLootTable") || method.parameters.isNotEmpty() || method.isStatic || method.isPrivate) continue
                val parentOwner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
                if (method.nameAsString == "getDefaultLootTable" && parentOwner != null && parentOwner in transportedDefaultLootClasses) continue
                val declaration = method.resolve().declaringType()
                require(declaration.qualifiedName !in setOf(LIVING, MOB, ENTITY_TYPE) && declaration.allAncestors.none { it.qualifiedName in setOf(LIVING, ENTITY_TYPE) }) {
                    "Source entity loot override needs virtual transport: ${method.declarationAsString}"
                }
            }
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                require(type.fullyQualifiedName.orElse("") !in NATIVE_TYPES) { "Project shadows a native entity loot type" }
                val mixin = type.annotations.singleOrNull { it.name.identifier == "Mixin" } ?: continue
                for (annotation in type.methods.flatMap { it.annotations }.flatMap { it.findAll(NormalAnnotationExpr::class.java) }.filter { it.name.identifier == "At" }) {
                    require(annotation.pairs.filter { it.nameAsString == "target" }.all { selectorLiteral(it.value) }) {
                        "Cannot classify a source mixin invocation target while transporting entity loot calls: ${type.nameAsString}"
                    }
                }
                val targetValues = when (mixin) {
                    is NormalAnnotationExpr -> mixin.pairs.filter { it.nameAsString in setOf("value", "targets") }.map { it.value }
                    is SingleMemberAnnotationExpr -> listOf(mixin.memberValue)
                    else -> emptyList()
                }
                require(targetValues.isNotEmpty() && targetValues.all { targetLiteral(it) }) {
                    "Cannot classify constant or computed entity-loot mixin target: ${type.nameAsString}"
                }
                val native = mixin.findAll(ClassExpr::class.java).any { runCatching { it.type.resolve().describe() }.getOrNull() in NATIVE_TYPES } ||
                    mixin.findAll(StringLiteralExpr::class.java).any { normalize(it.value) in NATIVE_TYPES }
                if (native) {
                    val hooks = setOf("getLootTable", "getDefaultLootTable", "lootTable", "pools", "lookup")
                    for (field in type.fields) {
                        for (annotation in field.annotations.filter { it.name.identifier == "Shadow" }) {
                            val values = (annotation as? NormalAnnotationExpr)?.pairs?.filter { it.nameAsString in setOf("prefix", "aliases") }?.map { it.value }.orEmpty()
                            require(values.all { selectorLiteral(it) }) { "Cannot classify native entity loot field alias: $field" }
                        }
                        require(field.variables.none { it.nameAsString.substringAfterLast('$') in hooks } &&
                            field.annotations.flatMap { it.findAll(StringLiteralExpr::class.java) }.none { it.value in hooks }) {
                            "Source field shadows native entity loot state: ${type.nameAsString}#$field"
                        }
                    }
                    for (method in type.methods) {
                        for (annotation in method.annotations.flatMap { it.findAll(AnnotationExpr::class.java) }.filter { it.name.identifier in HOOK_ANNOTATIONS }) {
                            val selected = when (annotation) {
                                is NormalAnnotationExpr -> annotation.pairs.filter { it.nameAsString in setOf("method", "target", "value", "prefix", "aliases") }.map { it.value }
                                is SingleMemberAnnotationExpr -> listOf(annotation.memberValue)
                                else -> emptyList()
                            }
                            require(selected.all { selectorLiteral(it) }) {
                                "Cannot classify native entity loot hook selector: ${type.nameAsString}#${method.nameAsString}"
                            }
                        }
                        val selectors = method.annotations.flatMap { it.findAll(StringLiteralExpr::class.java) }.map { it.value }
                        val inferred = method.annotations.any { it.name.identifier in setOf("Accessor", "Invoker") } &&
                            listOf("get", "set", "is", "call", "invoke").any { prefix -> method.nameAsString.startsWith(prefix) &&
                                method.nameAsString.removePrefix(prefix).replaceFirstChar(Char::lowercaseChar) in hooks }
                        val shadow = method.annotations.filter { it.name.identifier == "Shadow" }.any { annotation ->
                            val prefix = (annotation as? NormalAnnotationExpr)?.pairs?.singleOrNull { it.nameAsString == "prefix" }
                                ?.value?.asStringLiteralExpr()?.value ?: "shadow\$"
                            method.nameAsString.startsWith(prefix) && method.nameAsString.removePrefix(prefix) in hooks
                        }
                        require(!inferred && !shadow && method.nameAsString !in hooks && selectors.none { selector -> hooks.any { selector == it || selector.startsWith("$it(") || normalize(selector).contains(";$it(") } }) {
                            "Source mixin of a native entity loot hook needs a reviewed combined transport: ${type.nameAsString}#${method.nameAsString}"
                        }
                    }
                }
            }
        }
        val resources = project.resolve("src/main/resources/data/minecraft/loot_table/entities")
        require(!Files.exists(resources.resolve("sheep.json")) && !Files.exists(resources.resolve("sheep"))) {
            "Source-owned sheep loot data needs an explicit source-data transport"
        }
    }

    /**
     * Registrate's Builder<R, T> supplies DataGenContext<R, T> to setData. JavaParser can leave T as an
     * inference variable in a nested generic loot callback, but a concrete registry class R still closes the
     * question: T extends R cannot be a LivingEntity when R and LivingEntity are unrelated classes.
     */
    private fun unrelatedRegistrateEntry(call: MethodCallExpr): Boolean = runCatching {
        val entry = call.scope.orElse(null) as? MethodCallExpr ?: return@runCatching false
        if (entry.nameAsString != "getEntry" || entry.arguments.isNotEmpty()) return@runCatching false
        val name = entry.scope.orElse(null) as? NameExpr ?: return@runCatching false
        var node = name.parentNode.orElse(null)
        var lambda: LambdaExpr? = null
        while (node != null && lambda == null) {
            if (node is LambdaExpr) {
                val index = node.parameters.indexOfFirst { it.nameAsString == name.nameAsString }
                if (index >= 0) {
                    if (index != 0) return@runCatching false
                    lambda = node
                } else node = node.parentNode.orElse(null)
            } else node = node.parentNode.orElse(null)
        }
        val callback = lambda ?: return@runCatching false
        val setData = callback.parentNode.orElse(null) as? MethodCallExpr ?: return@runCatching false
        if (setData.scope.isPresent || setData.nameAsString != "setData" ||
            setData.arguments.indexOfFirst { it === callback } != 1) return@runCatching false
        val enclosing = name.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.resolve()
            ?: return@runCatching false
        val declarations = enclosing.allMethods.map { it.declaration }
            .filter { it.name == "setData" && it.numberOfParams == 2 }
            .distinctBy { "${it.declaringType().qualifiedName}#${it.signature}" }
        val declaration = declarations.singleOrNull()
            ?.takeIf { it.declaringType().qualifiedName == REGISTRATE_BUILDER } ?: return@runCatching false
        val builder = enclosing.allAncestors.filter { it.qualifiedName == REGISTRATE_BUILDER }
            .distinctBy { it.describe() }.singleOrNull() ?: return@runCatching false
        if (callback.parameters.size != 2) return@runCatching false
        val callbackType = builder.useThisTypeParametersOnTheGivenType(declaration.getParam(1).type)
            .takeIf { it.isReferenceType }?.asReferenceType()
            ?.takeIf { it.qualifiedName == REGISTRATE_BICONSUMER } ?: return@runCatching false
        val context = callbackType.typeParametersValues().firstOrNull()
            ?.takeIf { it.isReferenceType && it.asReferenceType().qualifiedName == REGISTRATE_DATA_CONTEXT }
            ?.asReferenceType() ?: return@runCatching false
        val registry = context.typeParametersValues().firstOrNull()?.erasure()
            ?.takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
            ?.takeIf { it.isClass } ?: return@runCatching false
        val living = types.tryToSolveType(LIVING).takeIf { it.isSolved }?.correspondingDeclaration
            ?: return@runCatching false
        fun isA(type: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration,
                target: String) = type.qualifiedName == target || type.allAncestors.any { it.qualifiedName == target }
        !isA(registry, living.qualifiedName) && !isA(living, registry.qualifiedName)
    }.getOrDefault(false)

    private fun normalize(value: String) = value.replace('/', '.').replace('$', '.')
    private fun targetLiteral(value: Expression): Boolean = value is StringLiteralExpr || value is ClassExpr ||
        value is ArrayInitializerExpr && value.values.all { targetLiteral(it) }
    private fun selectorLiteral(value: Expression): Boolean = value is StringLiteralExpr ||
        value is ArrayInitializerExpr && value.values.all { selectorLiteral(it) }

    private fun register(name: String, target: String, hash: String) = mixins.register(project, Neo2612GeneratedMixins.Mixin(
        name, render(name), target, target.replace('.', '/') + ".java", hash, family = "closed legacy entity loot queries"))
    fun plan(unit: CompilationUnit): List<() -> Unit> = plans[unit].orEmpty()
    fun lateActions(unit: CompilationUnit): List<() -> Unit> = defaultLootOwners[unit].orEmpty().map { ownerClass ->
        { ownerClass.addImplementedType(StaticJavaParser.parseClassOrInterfaceType("$pkg.LegacyEntityLootMobAccess.DefaultOwner")); Unit }
    }
    fun printed(unit: CompilationUnit, text: String): String = defaultLootOwners[unit].orEmpty().fold(text) { current, ownerClass ->
        Neo2612PrintedSource.classHeader(ownerClass, current)
    }
    fun generated(): Map<Path, String> = when {
        count > 0 -> SUPPORT
        defaultLootOwners.isNotEmpty() -> listOf("LegacyEntityLootMobAccess")
        else -> emptyList()
    }.associate {
        project.resolve("src/main/java/${pkg.replace('.', '/')}/$it.java") to render(it).replace("@PACKAGE@", pkg)
    }
    private fun render(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
        .bufferedReader().use { it.readText() }.replace("@SUPPORT@", pkg).replace("@PREFIX@", prefix)
    fun notes(): List<ReportNote> = if (count == 0) emptyList() else listOf(ReportNote("Closed entity loot queries",
        "Migrated $count living-entity loot key capture(s) and their immediate native rolls. Retains Mob's explicit override, the old per-type " +
            "lazy derived key (including player types), Sheep's capture-time colour/sheared dispatch, and original receiver/argument evaluation. " +
            "A per-call sheep table view restores wool-before-mutton pools and root random sequence/global modifier ID only when the loaded table " +
            "equals its pinned target vanilla definition. Custom target tables remain unchanged. Source sheep data, old virtual overrides, " +
            "escaping keys/tables and conflicting source mixins require separate transports. Native Mixin/codec/RNG equivalence remains a runtime gate."))

    companion object {
        private const val LIVING = "net.minecraft.world.entity.LivingEntity"
        private const val REGISTRATE_BUILDER = "com.tterrag.registrate.builders.Builder"
        private const val REGISTRATE_BICONSUMER = "com.tterrag.registrate.util.nullness.NonNullBiConsumer"
        private const val REGISTRATE_DATA_CONTEXT = "com.tterrag.registrate.providers.DataGenContext"
        private const val MOB = "net.minecraft.world.entity.Mob"
        private const val ENTITY_TYPE = "net.minecraft.world.entity.EntityType"
        private const val KEY = "net.minecraft.resources.ResourceKey"
        private const val REGISTRIES = "net.minecraft.core.registries.Registries"
        private const val TABLES = "net.minecraft.server.ReloadableServerRegistries.Holder"
        private const val TABLE = "net.minecraft.world.level.storage.loot.LootTable"
        private const val PARAMS = "net.minecraft.world.level.storage.loot.LootParams"
        private val NATIVE_TYPES = setOf(LIVING, MOB, ENTITY_TYPE, TABLE, TABLES, "net.minecraft.world.entity.animal.Sheep")
        private val HOOK_ANNOTATIONS = setOf("Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant", "ModifyReturnValue",
            "ModifyExpressionValue", "WrapOperation", "WrapWithCondition", "WrapMethod", "Accessor", "Invoker", "Shadow", "Overwrite", "At")
        private val SUPPORT = listOf("LegacyEntityLoot", "LegacyEntityLootTypeAccess", "LegacyEntityLootMobAccess", "LegacyEntityLootTableAccess")
        val names = listOf(LIVING, MOB, ENTITY_TYPE, "getLootTable", "getDefaultLootTable")
    }
}
