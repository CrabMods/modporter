package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import java.nio.file.Path
import java.util.IdentityHashMap

/** Preserve the SDK Recipe ABI and source helper methods for explicitly hidden recipes. */
class Neo2612SpecialRecipeContracts(private val project: Path, private val units: List<CompilationUnit>) {
    private val sdk = "net.minecraft.world.item.crafting.Recipe"
    private val projectMethods by lazy { units.flatMap { it.findAll(MethodDeclaration::class.java) } }
    private val sourceNames by lazy { units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.mapNotNull { it.fullyQualifiedName.orElse(null) }.toSet() }

    /**
     * Whether parameter [index] of [method] is never read: each use is a direct argument of a call binding a project method
     * whose matching parameter is itself ignored by its body and by every project override, at most four calls deep, and no
     * nested class could shadow the name. 1.21.1 assembly then answered the same for any registry context, so the 26.1.2
     * one-argument assembly (Recipe#assemble(T), Recipe.java 27) passes none (Create's ProcessingRecipe#assemble returns
     * getResultItem(registryAccess), which reads its rollable results only).
     */
    private fun ignored(method: MethodDeclaration, index: Int, depth: Int, visited: MutableSet<String>): Boolean {
        val key = (method.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse("?")) + "#" +
            method.nameAsString + "@" + method.range.map { it.begin.toString() }.orElse("?") + "/" + index
        if (!visited.add(key)) return true
        val body = method.body.orElse(null) ?: return true
        if (body.findAll(ClassOrInterfaceDeclaration::class.java).isNotEmpty() ||
            body.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent }) return false
        val name = method.getParameter(index).nameAsString
        return body.findAll(NameExpr::class.java).filter { it.nameAsString == name }.all { use ->
            val call = use.parentNode.orElse(null) as? com.github.javaparser.ast.expr.MethodCallExpr ?: return@all false
            val position = call.arguments.indexOfFirst { it === use }.takeIf { it >= 0 } ?: return@all false
            if (depth >= 4) return@all false
            val target = runCatching { call.resolve() }.getOrNull() ?: return@all false
            val owner = runCatching { target.declaringType().qualifiedName }.getOrNull()?.takeIf { it in sourceNames } ?: return@all false
            val declared = runCatching { target.toAst().orElse(null) }.getOrNull() as? MethodDeclaration ?: return@all false
            val overrides = projectMethods.filter { candidate ->
                candidate.nameAsString == target.name && candidate.parameters.size == target.numberOfParams && !candidate.isStatic
            }.mapNotNull { candidate ->
                val type = candidate.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return@mapNotNull null
                val ancestors = runCatching { type.resolve().allAncestors.map { it.qualifiedName } }.getOrNull() ?: return@all false
                candidate.takeIf { owner in ancestors }
            }
            (listOf(declared) + overrides).all { ignored(it, position, depth + 1, visited) }
        }
    }
    private fun neverCrafts(
        root: TypeDeclaration<*>,
        inputType: String,
        subtypes: Collection<TypeDeclaration<*>>
    ): Boolean {
        if (root is ClassOrInterfaceDeclaration && root.extendedTypes.isNotEmpty()) return false
        val registry = "net.minecraft.core.HolderLookup.Provider"
        val signatures = mapOf(
            "matches" to listOf(inputType, "net.minecraft.world.level.Level"),
            "canCraftInDimensions" to listOf("int", "int"),
            "assemble" to listOf(inputType, registry),
            "getResultItem" to listOf(registry)
        )
        val shapes = signatures.mapValues { (_, parameters) -> parameters.size }
        val additionalShapes = mapOf("getIngredients" to 0, "isSpecial" to 0, "placementInfo" to 0, "assemble" to 1)
        fun MethodDeclaration.hasShape(signatures: Map<String, Int>) = signatures[nameAsString] == parameters.size
        if (root.methods.any { it.hasShape(additionalShapes) }) return false
        if (subtypes.any { it.methods.any { method -> method.hasShape(shapes) || method.hasShape(additionalShapes) } }) return false

        return signatures.all { (name, parameters) ->
            val method = root.getMethodsByName(name).singleOrNull { method ->
                !method.isStatic && method.parameters.size == parameters.size &&
                    runCatching { method.parameters.map { it.type.resolve().describe() } }.getOrNull() == parameters
            } ?: return@all false
            val statement = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt ?: return@all false
            val value = statement.expression.orElse(null) ?: return@all false
            when (name) {
                // A plain recipe record that unconditionally returns empty item stacks has no crafting result.
                // Its source matches predicate may be a sentinel for a separate block or entity action.
                "matches", "canCraftInDimensions" -> value.isBooleanLiteralExpr &&
                    (!value.asBooleanLiteralExpr().value || root is com.github.javaparser.ast.body.RecordDeclaration)
                else -> value is FieldAccessExpr && value.nameAsString == "EMPTY" &&
                    runCatching { value.resolve().asField().declaringType().qualifiedName }.getOrNull() == "net.minecraft.world.item.ItemStack"
            }
        }
    }

    /**
     * Source recipes with a mod-registered type and the SDK's empty getIngredients have no grid placement.
     * Keep their station lookup, matching and results outside the vanilla placement gate.
     */
    private fun hasNoGridPlacement(root: TypeDeclaration<*>, subtypes: List<TypeDeclaration<*>>): Boolean {
        if (root is ClassOrInterfaceDeclaration && root.extendedTypes.isNotEmpty()) return false
        val controlsPlacement = setOf("getIngredients", "isSpecial", "placementInfo", "recipeBookCategory", "display")
        if (root.methods.any { it.nameAsString in controlsPlacement } ||
            subtypes.any { type -> type.methods.any { it.nameAsString in controlsPlacement || it.nameAsString == "getType" } }) return false
        val candidate = root.getMethodsByName("getType").singleOrNull { it.parameters.isEmpty() } ?: return false
        val returned = (candidate.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
        val get = (returned as? MethodCallExpr)?.takeIf { it.nameAsString == "get" && it.arguments.isEmpty() } ?: return false
        val holder = sourceField(get.scope.orElse(null)) ?: return false
        val declaration = holder.parentNode.orElse(null) as? FieldDeclaration ?: return false
        if (!declaration.isStatic || !declaration.isFinal) return false
        val registered = (holder.initializer.orElse(null) as? MethodCallExpr)?.takeIf {
            it.nameAsString == "register" && it.arguments.size == 2 && it.getArgument(0).isStringLiteralExpr
        } ?: return false
        val registry = sourceField(registered.scope.orElse(null)) ?: return false
        val create = (registry.initializer.orElse(null) as? MethodCallExpr)?.takeIf {
            it.nameAsString == "create" && it.arguments.size == 2
        } ?: return false
        val key = create.getArgument(0) as? FieldAccessExpr ?: return false
        return key.nameAsString == "RECIPE_TYPE" &&
            runCatching { key.resolve().asField().declaringType().qualifiedName }.getOrNull() == "net.minecraft.core.registries.Registries" &&
            runCatching { create.resolve().declaringType().qualifiedName }.getOrNull() == "net.neoforged.neoforge.registries.DeferredRegister" &&
            runCatching { registered.resolve().declaringType().qualifiedName }.getOrNull() == "net.neoforged.neoforge.registries.DeferredRegister"
    }

    private fun sourceField(expression: Expression?): VariableDeclarator? = runCatching {
        val resolved = when (expression) {
            is NameExpr -> expression.resolve()
            is FieldAccessExpr -> expression.resolve()
            else -> return null
        }.takeIf { it.isField } ?: return null
        when (val node = resolved.toAst().orElse(null)) {
            is VariableDeclarator -> node
            is FieldDeclaration -> node.variables.singleOrNull { it.nameAsString == resolved.name }
            else -> null
        }
    }.getOrNull()

    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private var used = false
    private val bridge by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.recipes.LegacySpecialRecipe" }

    init {
        for (unit in units) {
            val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
            val type = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
            if (!pkg.startsWith("com.modporter.generated.") || !pkg.endsWith(".compat") || type.nameAsString != "ModRecipeBookCategories") continue
            val methods = type.methods
            if (methods.any { it.nameAsString !in setOf("register", "registerRecipeCategories", "fromCraftingCategory") }) continue
            val listener = methods.singleOrNull {
                it.nameAsString == "registerRecipeCategories" && it.parameters.size == 1 &&
                    it.getParameter(0).typeAsString.substringAfterLast('.') == "RegisterRecipeBookCategoriesEvent"
            } ?: continue
            val calls = listener.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java)
            val paramName = listener.getParameter(0).nameAsString
            val valid = calls.all {
                it.nameAsString != "registerRecipeCategoryFinder" ||
                    it.scope.orElse(null)?.toString() == paramName
            }
            if (!valid) continue
            val register = methods.singleOrNull { it.nameAsString == "register" && it.parameters.size == 1 } ?: continue
            val plan = actions.getOrPut(unit) { mutableListOf() }
            plan += {
                register.body.ifPresent { body -> body.statements.clear() }
                listener.remove()
                methods.firstOrNull { it.nameAsString == "fromCraftingCategory" }?.remove()
                unit.imports.removeIf { imp ->
                    !imp.isAsterisk && imp.nameAsString in setOf(
                        "net.minecraft.client.RecipeBookCategories",
                        "net.minecraft.world.item.crafting.CraftingBookCategory",
                        "net.neoforged.neoforge.client.event.RegisterRecipeBookCategoriesEvent"
                    )
                }
            }
        }
        fun explicitSpecial(type: ClassOrInterfaceDeclaration): Boolean {
            val method = type.getMethodsByName("isSpecial").singleOrNull { it.parameters.isEmpty() } ?: return false
            val returned = (method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
            return returned?.isBooleanLiteralExpr == true && returned.asBooleanLiteralExpr().value
        }
        val sourceTypes = units.flatMap { unit -> unit.findAll(ClassOrInterfaceDeclaration::class.java).map { unit to it } }
        val roots = sourceTypes.filter { (_, type) ->
            val parents = if (type.isInterface) type.extendedTypes else type.implementedTypes
            explicitSpecial(type) && parents.any {
                it.nameAsString == "Recipe" && runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == sdk
            }
        }
        val owned = roots.associate { (_, type) -> type.resolve().qualifiedName to type }.toMutableMap()
        var changed = true
        while (changed) {
            changed = false
            for ((_, type) in sourceTypes) {
                val qn = runCatching { type.resolve().qualifiedName }.getOrNull() ?: continue
                if (qn in owned) continue
                val parents = type.extendedTypes + type.implementedTypes
                if (parents.none { reference ->
                        reference.nameAsString in owned.values.map { it.nameAsString } &&
                            runCatching { reference.resolve().asReferenceType().qualifiedName }.getOrNull() in owned
                    }) continue
                owned[qn] = type
                changed = true
            }
        }
        for ((unit, type) in sourceTypes.filter { (_, type) -> owned.values.any { it === type } }) {
            val special = type.getMethodsByName("isSpecial").filter { it.parameters.isEmpty() }
            require(special.isEmpty() || explicitSpecial(type)) {
                "Special recipe subtype visibility needs an explicit recipe-book placement contract: ${type.nameAsString}"
            }
            require(type.methods.none { it.nameAsString in setOf("group", "placementInfo", "recipeBookCategory") && it.parameters.isEmpty() }) {
                "Special recipe target metadata collides with a source method: ${type.nameAsString}"
            }
            val ancestor = type.resolve().allAncestors.first { it.qualifiedName == sdk }
            val input = ancestor.typeParametersValues().single().describe()
            val plan = actions.getOrPut(unit) { mutableListOf() }
            for (method in type.methods) {
                if (method.nameAsString == "assemble" && method.parameters.size == 2 &&
                    method.getParameter(0).type.resolve().describe() == input &&
                    method.getParameter(1).type.resolve().describe() == "net.minecraft.core.HolderLookup.Provider" && method.body.isPresent) {
                    val registry = method.getParameter(1).nameAsString
                    require(method.findAll(NameExpr::class.java).none { it.nameAsString == registry } || ignored(method, 1, 0, mutableSetOf())) {
                        "Recipe assembly consumes a registry context that the target API no longer provides: $method"
                    }
                    require(type.getMethodsByName("assemble").none { it.parameters.size == 1 && it.getParameter(0).type.resolve().describe() == input }) {
                        "Special recipe target assembly collides with a source overload: ${type.nameAsString}"
                    }
                    plan += {
                        method.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") }
                        val target = Neo2612PrintedSource.reparseMethod(method)
                        target.parameters.removeAt(1)
                        // Each use only passes the context to a parameter no project body reads ([ignored]): any value answers alike.
                        target.findAll(NameExpr::class.java).filter { it.nameAsString == registry }.forEach {
                            it.replace(com.github.javaparser.ast.expr.CastExpr(StaticJavaParser.parseType("net.minecraft.core.HolderLookup.Provider"),
                                com.github.javaparser.ast.expr.NullLiteralExpr()))
                        }
                        if (target.annotations.none { it.nameAsString in setOf("Override", "java.lang.Override") }) target.addAnnotation("Override")
                        type.addMember(target)
                    }
                }
                if ((method.nameAsString == "canCraftInDimensions" && method.parameters.size == 2) ||
                    (method.nameAsString == "getResultItem" && method.parameters.size == 1) ||
                    (method.nameAsString == "getToastSymbol" && method.parameters.isEmpty()) ||
                    (method.nameAsString == "getIngredients" && method.parameters.isEmpty()) ||
                    (method.nameAsString == "isIncomplete" && method.parameters.isEmpty()) ||
                    (method.nameAsString == "getGroup" && method.parameters.isEmpty())
                ) {
                    plan += { method.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") } }
                }
                if (method.parameters.isEmpty() && method.nameAsString in setOf("getSerializer", "getType")) {
                    val owner = if (method.nameAsString == "getSerializer") "net.minecraft.world.item.crafting.RecipeSerializer" else "net.minecraft.world.item.crafting.RecipeType"
                    require(method.type.resolve().asReferenceType().qualifiedName == owner) { "Special recipe registry return has an unknown source type: $method" }
                    planRegistryGetterRewrite(method, "$owner<? extends $sdk<$input>>", plan)
                }
            }
        }
        for ((unit, type) in roots) {
            val parents = if (type.isInterface) type.extendedTypes else type.implementedTypes
            val source = parents.single { it.nameAsString == "Recipe" && it.resolve().asReferenceType().qualifiedName == sdk }
            val input = source.typeArguments.orElseThrow().single().toString()
            actions.getOrPut(unit) { mutableListOf() } += {
                if (type.isInterface) type.addExtendedType("$bridge<$input>")
                else type.addImplementedType("$bridge<$input>")
            }
            used = true
        }

        // Plain concrete/abstract classes, interfaces, and records directly implementing/extending Recipe<I> (and their subtypes) without explicit isSpecial()
        val handledDecls = java.util.Collections.newSetFromMap(IdentityHashMap<com.github.javaparser.ast.body.TypeDeclaration<*>, Boolean>())
        owned.values.forEach { handledDecls.add(it) }
        val plainRoots = mutableMapOf<String, Pair<CompilationUnit, com.github.javaparser.ast.body.TypeDeclaration<*>>>()
        val allTypes: List<Pair<CompilationUnit, com.github.javaparser.ast.body.TypeDeclaration<*>>> =
            units.flatMap { unit ->
                unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { it !in handledDecls }
                    .map { unit to it as com.github.javaparser.ast.body.TypeDeclaration<*> } +
                    unit.findAll(com.github.javaparser.ast.body.RecordDeclaration::class.java)
                        .map { unit to it as com.github.javaparser.ast.body.TypeDeclaration<*> }
            }
        for ((unit, type) in allTypes) {
            val parents = when (type) {
                is ClassOrInterfaceDeclaration -> if (type.isInterface) type.extendedTypes else type.implementedTypes
                is com.github.javaparser.ast.body.RecordDeclaration -> type.implementedTypes
                else -> continue
            }
            val directRecipe = parents.firstOrNull { cit ->
                cit.nameAsString == "Recipe" && runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull() == sdk
            } ?: continue
            if (type is ClassOrInterfaceDeclaration && explicitSpecial(type)) continue
            if (directRecipe.typeArguments.orElse(null)?.singleOrNull() == null) continue
            val qn = runCatching { type.resolve().qualifiedName }.getOrNull() ?: continue
            plainRoots[qn] = unit to type
        }
        val plainOwned = plainRoots.toMutableMap()
        var plainChanged = true
        while (plainChanged) {
            plainChanged = false
            for ((unit, type) in allTypes) {
                if (type !is ClassOrInterfaceDeclaration) continue
                val qn = runCatching { type.resolve().qualifiedName }.getOrNull() ?: continue
                if (qn in plainOwned) continue
                val parents = type.extendedTypes + type.implementedTypes
                if (parents.none { ref ->
                        val rqn = runCatching { ref.resolve().asReferenceType().qualifiedName }.getOrNull()
                        rqn in plainOwned
                    }) continue
                plainOwned[qn] = unit to type
                plainChanged = true
            }
        }
        for ((qn, pair) in plainOwned) {
            val (unit, type) = pair
            val isRoot = qn in plainRoots
            val parents = when (type) {
                is ClassOrInterfaceDeclaration -> if (type.isInterface) type.extendedTypes else type.implementedTypes
                is com.github.javaparser.ast.body.RecordDeclaration -> type.implementedTypes
                else -> continue
            }
            val resolvedType = runCatching { type.resolve() }.getOrNull() ?: continue
            val sdkAncestor = runCatching { resolvedType.allAncestors.first { it.qualifiedName == sdk } }.getOrNull() ?: continue
            val sdkDecl = sdkAncestor.typeDeclaration.orElse(null) ?: continue
            if (sdkDecl.declaredMethods.none { it.name == "getResultItem" && it.numberOfParams == 1 }) continue
            val directRecipe = parents.firstOrNull { cit ->
                cit.nameAsString == "Recipe" && runCatching { cit.resolve().asReferenceType().qualifiedName }.getOrNull() == sdk
            }
            val input = directRecipe?.typeArguments?.orElse(null)?.singleOrNull()?.toString()
                ?: runCatching { sdkAncestor.typeParametersValues().single().describe() }.getOrNull()
                ?: continue
            val inputDesc = runCatching { sdkAncestor.typeParametersValues().single().describe() }.getOrNull() ?: continue
            val plan = actions.getOrPut(unit) { mutableListOf() }
            for (method in type.methods) {
                if (method.nameAsString == "assemble" && method.parameters.size == 2 &&
                    runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() == inputDesc &&
                    runCatching { method.getParameter(1).type.resolve().describe() }.getOrNull() == "net.minecraft.core.HolderLookup.Provider" &&
                    method.body.isPresent &&
                    type.getMethodsByName("assemble").none { it.parameters.size == 1 && runCatching { it.getParameter(0).type.resolve().describe() }.getOrNull() == inputDesc }
                ) {
                    val registry = method.getParameter(1).nameAsString
                    val readsRegistry = method.findAll(NameExpr::class.java).any { it.nameAsString == registry }
                    val argExpr = if (readsRegistry) {
                        "net.minecraft.core.RegistryAccess.EMPTY"
                    } else {
                        "(net.minecraft.core.HolderLookup.Provider) null"
                    }
                    val p0Type = method.getParameter(0).typeAsString
                    val p0 = method.getParameter(0).nameAsString
                    plan += {
                        method.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") }
                        type.addMember(
                            StaticJavaParser.parseMethodDeclaration(
                                "@Override public net.minecraft.world.item.ItemStack assemble($p0Type $p0) { return this.assemble($p0, $argExpr); }"
                            )
                        )
                    }
                }
                if ((method.nameAsString == "canCraftInDimensions" && method.parameters.size == 2) ||
                    (method.nameAsString == "getResultItem" && method.parameters.size == 1) ||
                    (method.nameAsString == "getToastSymbol" && method.parameters.isEmpty()) ||
                    (method.nameAsString == "getIngredients" && method.parameters.isEmpty()) ||
                    (method.nameAsString == "isIncomplete" && method.parameters.isEmpty()) ||
                    (method.nameAsString == "getGroup" && method.parameters.isEmpty())
                ) {
                    plan += { method.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") } }
                }
                if (method.parameters.isEmpty() && method.nameAsString in setOf("getSerializer", "getType")) {
                    val owner = if (method.nameAsString == "getSerializer") "net.minecraft.world.item.crafting.RecipeSerializer" else "net.minecraft.world.item.crafting.RecipeType"
                    val retFqn = runCatching { method.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                    if (retFqn == owner) {
                        planRegistryGetterRewrite(method, "$owner<? extends $sdk<$input>>", plan)
                    }
                }
            }
            if (isRoot) {
                val subtypes = plainOwned.values.map { it.second }.filter { subtype ->
                    subtype !== type &&
                        runCatching { subtype.resolve().allAncestors.any { it.qualifiedName == qn } }.getOrDefault(true)
                }
                val nonCraftingPolicy = neverCrafts(type, inputDesc, subtypes) || hasNoGridPlacement(type, subtypes)
                val slots = if (nonCraftingPolicy || subtypes.isNotEmpty() || type !is ClassOrInterfaceDeclaration ||
                    type.extendedTypes.isNotEmpty()) null else orderedSlots(type)
                plan += {
                    // The 26.1.2 recipe manager exempts special recipes from crafting-grid placement.
                    // Origin-proven non-grid recipes retain their own station lookup without grid placement.
                    if (nonCraftingPolicy) {
                        type.addMember(StaticJavaParser.parseMethodDeclaration("@Override public boolean isSpecial() { return true; }"))
                    } else if (type.methods.none { it.nameAsString == "placementInfo" && it.parameters.isEmpty() }) {
                        val placement = StaticJavaParser.parseMethodDeclaration(
                            "@Override public net.minecraft.world.item.crafting.PlacementInfo placementInfo() { " +
                                "return net.minecraft.world.item.crafting.PlacementInfo.createFromOptionals(" +
                                (slots ?: "this.getIngredients().stream()") +
                                ".map(modporterIng -> modporterIng.isCustom() && modporterIng.isEmpty() " +
                                "? java.util.Optional.<net.minecraft.world.item.crafting.Ingredient>empty() " +
                                ": java.util.Optional.of(modporterIng)).toList()); }"
                        )
                        type.addMember(placement)
                    }
                    when (type) {
                        is ClassOrInterfaceDeclaration -> {
                            if (type.isInterface) type.addExtendedType("$bridge<$input>")
                            else type.addImplementedType("$bridge<$input>")
                        }
                        is com.github.javaparser.ast.body.RecordDeclaration -> type.addImplementedType("$bridge<$input>")
                    }
                }
                used = true
            }
        }
    }

    /** Some workstation recipes store a fixed array on their station instead of
     * overriding Recipe#getIngredients. Only a complete, ordered match of every
     * slot proves that the same array describes placement. Never hide it as special. */
    private fun orderedSlots(type: ClassOrInterfaceDeclaration): String? {
        if (type.getMethodsByName("getIngredients").isNotEmpty()) return null
        val matches = type.getMethodsByName("matches").singleOrNull { it.parameters.size == 2 } ?: return null
        val statements = matches.body.orElse(null)?.statements ?: return null
        val loop = statements.firstOrNull() as? com.github.javaparser.ast.stmt.ForStmt ?: return null
        if (statements.size != 2 || statements.last().toString() != "return true;" || !loop.body.isBlockStmt) return null
        val start = loop.initialization.singleOrNull() as? com.github.javaparser.ast.expr.VariableDeclarationExpr ?: return null
        val index = start.variables.singleOrNull() ?: return null
        if (index.typeAsString != "int" || index.initializer.orElse(null)?.toString() != "0") return null
        val cursor = index.nameAsString
        val limit = loop.compare.orElse(null) as? com.github.javaparser.ast.expr.BinaryExpr ?: return null
        if (limit.operator != com.github.javaparser.ast.expr.BinaryExpr.Operator.LESS || limit.left.toString() != cursor ||
            loop.update.singleOrNull()?.toString() !in setOf("$cursor++", "++$cursor")) return null
        val size = limit.right.toString().toIntOrNull()?.takeIf { it > 0 } ?: return null
        val body = loop.body.asBlockStmt().statements
        if (body.size != 3) return null
        fun local(i: Int) = (body[i] as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression
            ?.let { it as? com.github.javaparser.ast.expr.VariableDeclarationExpr }?.variables?.singleOrNull()
        val slot = local(0) ?: return null
        val stack = local(1) ?: return null
        val read = slot.initializer.orElse(null) as? com.github.javaparser.ast.expr.ArrayAccessExpr ?: return null
        if (read.index.toString() != cursor ||
            stack.initializer.orElse(null)?.toString() != "${matches.getParameter(0).nameAsString}.getItem($cursor)") return null
        val guard = body[2] as? com.github.javaparser.ast.stmt.IfStmt ?: return null
        if (guard.elseStmt.isPresent || guard.condition.toString() != "!${slot.nameAsString}.test(${stack.nameAsString})") return null
        val reject = guard.thenStmt.let { if (it.isBlockStmt) it.asBlockStmt().statements.singleOrNull() else it }
        if (reject?.toString() != "return false;") return null
        val access = read.name as? FieldAccessExpr ?: return null
        val field = runCatching { access.resolve().asField() }.getOrNull() ?: return null
        if (!field.isStatic || field.type.describe() != "net.minecraft.world.item.crafting.Ingredient[]") return null
        val owner = field.declaringType().qualifiedName
        val declaration = units.asSequence().flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java).asSequence() }
            .singleOrNull { it.fullyQualifiedName.orElse(null) == owner }?.getFieldByName(field.name)?.orElse(null) ?: return null
        if (!declaration.isStatic || !declaration.isFinal || access.scope.toString() !in setOf(owner, owner.substringAfterLast('.'))) return null
        val init = declaration.variables.singleOrNull()?.initializer?.orElse(null)
        val elements = when (init) {
            is com.github.javaparser.ast.expr.ArrayCreationExpr -> init.initializer.orElse(null)
            is com.github.javaparser.ast.expr.ArrayInitializerExpr -> init
            else -> null
        } ?: return null
        if (elements.values.size != size || elements.values.any { it.isNullLiteralExpr }) return null
        return "java.util.Arrays.stream($owner.${field.name})"
    }

    private fun planRegistryGetterRewrite(
        method: MethodDeclaration,
        targetRet: String,
        plan: MutableList<() -> Unit>
    ) {
        plan += {
            method.setType(targetRet)
            val returns = method.findAll(ReturnStmt::class.java).filter { ret ->
                ret.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null) === method &&
                    ret.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).isEmpty &&
                    ret.expression.map { it !is com.github.javaparser.ast.expr.NullLiteralExpr }.orElse(false)
            }
            if (returns.isNotEmpty() && method.annotations.none { it.nameAsString == "SuppressWarnings" }) {
                method.addAnnotation(
                    com.github.javaparser.ast.expr.SingleMemberAnnotationExpr(
                        com.github.javaparser.ast.expr.Name("SuppressWarnings"),
                        com.github.javaparser.ast.expr.StringLiteralExpr("unchecked")
                    )
                )
            }
            val rawOwner = targetRet.substringBefore('<')
            for (ret in returns) {
                val expr = ret.expression.orElseThrow()
                val widened = com.github.javaparser.ast.expr.CastExpr(
                    StaticJavaParser.parseType("$rawOwner<?>"),
                    com.github.javaparser.ast.expr.EnclosedExpr(expr.clone())
                )
                ret.setExpression(
                    com.github.javaparser.ast.expr.CastExpr(
                        StaticJavaParser.parseType(targetRet),
                        widened
                    )
                )
            }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()
    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacySpecialRecipe.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", bridge.substringBeforeLast('.'))
        return mapOf(project.resolve("src/main/java/${bridge.replace('.', '/')}.java") to source)
    }
}
