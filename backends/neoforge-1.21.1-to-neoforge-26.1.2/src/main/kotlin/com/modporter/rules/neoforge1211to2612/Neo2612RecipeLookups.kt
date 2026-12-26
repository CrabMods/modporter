package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * 1.21.1 recipe manager lookups from levels, the server, and the active client connection.
 *
 * Evidence (1.21.1 = NeoForge 21.1 sourcesAndCompiled; 26.1.2 = minecraft-patched-26.1.2.126 and NeoForge
 * 26.1.2.126 sources):
 *  - 1.21.1 PlayerList#placeNewPlayer and #reloadResources post OnDatapackSyncEvent and then send
 *    ClientboundUpdateRecipesPacket(RecipeManager#getOrderedRecipes()), every recipe grouped by type in server
 *    order; ClientPacketListener#handleUpdateRecipes rebuilds its RecipeManager from it (ClientLevel and
 *    ServerLevel#getRecipeManager return the connection's or the server's manager).
 *  - 26.1.2 sends no recipes to clients unless OnDatapackSyncEvent#sendRecipes requested their types:
 *    PlayerList sends RecipeContentPayload right after ClientboundUpdateRecipesPacket at the same two points, and
 *    ClientPayloadHandler posts RecipesReceivedEvent(types, RecipeMap.create(recipes)) on the main thread. The
 *    payload lists RecipeMap#values() (recipe id order), while the server's RecipeMap#byType was reordered by
 *    NeoForge recipe priorities, so the generated helper also sends the server's per-type order wherever it
 *    differs and reorders the client map with it.
 *  - Query semantics are re-implemented over RecipeMap exactly as 1.21.1 RecipeManager did: getAllRecipesFor =
 *    List.copyOf(byType), getRecipeFor = empty input -> empty, else first match, byKey = key lookup,
 *    getRecipesFor = matches sorted (stable) by the result's 1.21.1 description id, collected to a mutable list.
 *    getRecipes = every recipe in 26.1.2 recipe-id order, a platform-wide order change with a note ([orderNote]).
 */
internal class Neo2612RecipeLookups(private val project: Path, private val units: List<CompilationUnit>,
                                     mixins: Neo2612GeneratedMixins = Neo2612GeneratedMixins(),
                                     private val types: TypeSolver? = null,
                                     private val singleIngredientReplaced: (MethodCallExpr) -> Boolean = { false }) {
    private val results = Neo2612RecipeResults(project, units, mixins)
    private val modId by lazy { Neo2612Datagen().modId(project) }
    private val helperPackage by lazy { "com.modporter.generated.$modId.v2612.recipes" }
    private val sourceTypes = units.flatMap { it.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java) }
        .mapNotNull { it.fullyQualifiedName.orElse(null) }.toSet()
    private val usesLegacyRecipeIds by lazy {
        units.any { u ->
            val pkg = u.packageDeclaration.map { it.nameAsString }.orElse("")
            pkg.startsWith("com.modporter.generated.") && pkg.endsWith(".compat") &&
                u.types.any { it.nameAsString == "LegacyRecipeIds" }
        }
    }
    private val claimedIngredientCalls: Set<MethodCallExpr> by lazy {
        val claimed = java.util.Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
        for (unit in units) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val assign = type.getMethodsByName("assignCompleteRecipe").singleOrNull() ?: continue
                if (!Neo2612LegacyBlueprintIngredients.isBlueprintAssignMethod(assign)) continue
                assign.findAll(MethodCallExpr::class.java).singleOrNull {
                    it.nameAsString == "getIngredients" && it.arguments.isEmpty()
                }?.let { claimed += it }
            }
            if (!usesLegacyRecipeIds) continue
            for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getIngredients" && it.arguments.isEmpty() }) {
                val caller = call.parentNode.orElse(null) as? MethodCallExpr
                if (caller != null && singleIngredientReplaced(caller)) continue
                val method = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                if (method != null && Neo2612LegacyBlueprintIngredients.isBlueprintAssignMethod(method)) continue
                val owner = runCatching {
                    val resolved = types?.let { Neo2612Resolution.method(call, it) } ?: call.resolve()
                    resolved.declaringType().qualifiedName
                }.getOrNull()
                if (owner !in Neo2612RecipeResults.LEGACY_INGREDIENT_OWNERS &&
                    (owner != null || !pinnedIngredientIteration(method, call))) continue
                if (call.scope.orElse(null) is SuperExpr) continue
                claimed += call
            }
        }
        claimed
    }
    fun ownsCall(call: MethodCallExpr): Boolean = call in claimedIngredientCalls
    private val callsByName by lazy { units.flatMap { it.findAll(MethodCallExpr::class.java) }.groupBy { it.nameAsString } }
    private val referencesByName by lazy {
        units.flatMap { it.findAll(MethodReferenceExpr::class.java) }.groupBy { it.identifier }
    }
    private data class LevelDelegate(val method: MethodDeclaration, val owner: ClassOrInterfaceDeclaration, val getter: MethodCallExpr)

    private val sourceLevelOverrides = units.flatMap { unit -> unit.findAll(MethodDeclaration::class.java) }
        .filter { it.nameAsString == "getRecipeManager" && it.parameters.isEmpty() }
        .mapNotNull { method ->
            val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return@mapNotNull null
            val resolved = runCatching { owner.resolve() }.getOrNull() ?: return@mapNotNull null
            (resolved.qualifiedName to method).takeIf { resolved.allAncestors.any { it.qualifiedName == LEVEL } }
        }.toMap()
    private val levelDelegates = sourceLevelOverrides.mapNotNull { (name, method) -> levelDelegate(method)?.let { name to it } }.toMap()
    private val levelOverrides = sourceLevelOverrides.keys - levelDelegates.keys
    private var used = false
    private val unknownLevelSites = mutableListOf<ReportNote>()

    /**
     * The generated helper registers a required play payload, so the mod must be present on both sides. That holds
     * already when the project registers into a registry NeoForge 26.1.2 syncs (NeoForgeRegistriesSetup
     * VANILLA_SYNC_REGISTRIES): registry sync refuses a peer without those entries. A project without such content
     * could join servers or clients that lack it, which the required channel would change.
     */
    private val syncedContent: Boolean = units.any { unit ->
        unit.findAll(MethodCallExpr::class.java).any { call ->
            val owner = { runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() }
            fun syncedKey(argument: Expression?): Boolean {
                val field = argument as? com.github.javaparser.ast.expr.FieldAccessExpr ?: return false
                val holder = runCatching { field.resolve() }.getOrNull()?.takeIf { it.isField }?.asField()?.declaringType()?.qualifiedName
                return field.nameAsString in SYNCED_REGISTRIES && holder in setOf(REGISTRIES, BUILT_IN_REGISTRIES)
            }
            when (call.nameAsString) {
                "createBlocks", "createItems", "createDataComponents" -> owner() == DEFERRED_REGISTER
                "create" -> owner() == DEFERRED_REGISTER && syncedKey(call.arguments.firstOrNull())
                "register" -> call.arguments.size >= 2 && owner() == REGISTER_EVENT && syncedKey(call.getArgument(0))
                else -> false
            }
        }
    }

    /** Lookups whose Level may be an implementation the helper refuses at runtime (neither ServerLevel nor ClientLevel). */
    fun notes(): List<ReportNote> = unknownLevelSites.toList() + orderSites

    private val orderSites = mutableListOf<ReportNote>()

    /**
     * 1.21.1 RecipeManager#getRecipes (RecipeManager 151-153, `byName.values()`) iterated the server's recipes in the
     * order of the HashMap SimpleJsonResourceReloadListener#prepare (29) collected their JSON in, and a client's in the
     * update packet's per-type grouping (RecipeManager#replaceRecipes 166-178). 26.1.2 iterates recipe-id order on both
     * sides (RecipeManager#prepare 70-71 TreeMap, RecipeMap#values 59-61; the client payload lists that map's values),
     * for vanilla and every mod, and the 1.21.1 hash order cannot be rebuilt (it depends on the HashMap's capacity
     * history and the 1.21.1 recipe set). Lead decision 2026-11-22 (option A): the 26.1.2 order, with a platform note.
     */
    private fun orderNote(unit: CompilationUnit, call: MethodCallExpr) {
        val file = unit.storage.map { project.relativize(it.path).toString().replace('\\', '/') }.orElseGet {
            call.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse("?")
        }
        orderSites += ReportNote("Platform semantics", "$file:${call.begin.map { it.line }.orElse(0)}: `$call` iterates the recipes in " +
            "26.1.2 recipe-id order (RecipeManager#prepare TreeMap, RecipeMap#values), as vanilla and every mod do in 26.1.2; 1.21.1 iterated " +
            "the server's recipe JSON HashMap order (SimpleJsonResourceReloadListener#prepare) and the client's per-type packet grouping")
    }

    private data class ClientCollection(val sourceType: String, val manager: MethodCallExpr)

    // 26.1.2's recipe book stores display entries. A mod-owned, single-type search index
    // still needs ordered RecipeHolders from the server, including an id for every lookup.
    private val clientCollection by lazy {
        val candidates = units.filter { u -> u.imports.any { it.nameAsString == OLD_COLLECTION } }
        val creation = candidates.flatMap { it.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java) }
            .singleOrNull { it.type.nameAsString == "RecipeCollection" } ?: return@lazy null
        if (creation.arguments.size != 2 ||
            runCatching { creation.type.resolve().describe() }.getOrNull() != OLD_COLLECTION) return@lazy null
        val handler = creation.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return@lazy null
        val event = handler.parameters.singleOrNull() ?: return@lazy null
        if (runCatching { event.type.resolve().describe() }.getOrNull() != OLD_UPDATE_EVENT) return@lazy null
        val query = handler.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "getAllRecipesFor" && it.arguments.size == 1
        } ?: return@lazy null
        val manager = query.scope.orElse(null) as? MethodCallExpr ?: return@lazy null
        if (manager.nameAsString != "getRecipeManager" || manager.arguments.isNotEmpty() ||
            manager.scope.orElse(null)?.toString() != event.nameAsString) return@lazy null
        val origin = query.parentNode.orElse(null) as? VariableDeclarator ?: return@lazy null
        val singleton = creation.getArgument(1) as? MethodCallExpr ?: return@lazy null
        if (singleton.nameAsString != "of" || singleton.arguments.size != 1 ||
            runCatching { singleton.resolve().declaringType().qualifiedName }.getOrNull() !in
                setOf(Neo2612Resolution.guavaOwner("collect.ImmutableList"), "java.util.List")) return@lazy null
        val mapping = creation.parentNode.orElse(null)?.parentNode?.orElse(null) as? LambdaExpr ?: return@lazy null
        if (mapping.parameters.singleOrNull()?.nameAsString != singleton.getArgument(0).toString()) return@lazy null
        val map = mapping.parentNode.orElse(null) as? MethodCallExpr ?: return@lazy null
        if (map.nameAsString != "map" || map.scope.orElse(null)?.toString() != origin.nameAsString + ".stream()") return@lazy null
        val type = runCatching { query.getArgument(0).calculateResolvedType().asReferenceType() }.getOrNull() ?: return@lazy null
        if (type.qualifiedName != RECIPE_TYPE) return@lazy null
        val recipe = type.typeParametersValues().singleOrNull()?.takeIf { it.isReferenceType }?.asReferenceType() ?: return@lazy null
        if (recipe.qualifiedName !in sourceTypes || !results.covers(recipe.qualifiedName, emptyList())) return@lazy null
        ClientCollection(recipe.qualifiedName, manager)
    }

    private fun clientRecipeIndex(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val imported = unit.imports.singleOrNull { it.nameAsString == OLD_COLLECTION } ?: return
        val collection = clientCollection ?: return
        require(syncedContent) { "The client recipe index needs a synced registry and a server recipe channel" }
        used = true
        actions += { imported.setName("$helperPackage.RecipeCollection") }
        if (collection.manager.findCompilationUnit().orElse(null) !== unit) return
        val eventImport = unit.imports.single { it.nameAsString == OLD_UPDATE_EVENT }
        val handler = collection.manager.findAncestor(MethodDeclaration::class.java).orElseThrow()
        actions += {
            eventImport.setName("net.neoforged.neoforge.client.event.RecipesReceivedEvent")
            handler.getParameter(0).setType("RecipesReceivedEvent")
            check(collection.manager.replace(StaticJavaParser.parseExpression<Expression>(
                "$helperPackage.LegacyClientRecipeLookup.of(net.minecraft.client.Minecraft.getInstance().getConnection())")))
        }
    }

    private fun previewSetter(scope: NameExpr, call: MethodCallExpr): Boolean {
        if (clientCollection == null || call.getArgument(0).toString() != "Minecraft.getInstance().level.registryAccess()") return false
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (owner.extendedTypes.none { runCatching { it.resolve().describe() }.getOrNull() ==
                "net.minecraft.client.gui.components.ImageButton" }) return false
        val param = method.parameters.singleOrNull() ?: return false
        val assignment = call.parentNode.orElse(null) as? com.github.javaparser.ast.expr.AssignExpr ?: return false
        if (assignment.value !== call || assignment.target !is FieldAccessExpr) return false
        val parameterType = runCatching { param.type.resolve().asReferenceType().qualifiedName }.getOrNull()
        val input = when (parameterType) {
            RECIPE -> param.nameAsString
            RECIPE_HOLDER -> param.nameAsString + ".value()"
            else -> return false
        }
        val statements = method.body.orElse(null)?.statements ?: return false
        val i = statements.indexOfFirst { it === assignment.parentNode.orElse(null) }
        val previous = statements.getOrNull(i - 1) as? com.github.javaparser.ast.stmt.ExpressionStmt ?: return false
        val save = previous.expression as? com.github.javaparser.ast.expr.AssignExpr ?: return false
        if (save.target.toString() != "this.$scope" || save.value.toString() != input) return false
        if (parameterType == RECIPE && scope.nameAsString != param.nameAsString) return false
        val widgetField = owner.getFieldByName(scope.nameAsString).orElse(null) ?: return false
        if (runCatching { widgetField.elementType.resolve().asReferenceType().qualifiedName }.getOrNull() != RECIPE) return false
        return method.findAll(MethodCallExpr::class.java).any { it.nameAsString == "setTooltip" }
    }

    fun plan(unit: CompilationUnit, actions: MutableList<() -> Unit>, replaced: (MethodCallExpr) -> Boolean) {
        clientRecipeIndex(unit, actions)
        val delegates = levelDelegates.values.filter { it.method.findCompilationUnit().orElse(null) === unit }
        for (delegate in delegates) actions += {
            delegate.getter.replace(delegate.getter.scope.orElseThrow().clone())
            delegate.method.setName("modporter\$recipeLevel").setType(LEVEL)
        }
        adaptStockKeeperRecipe(unit, actions)
        adaptBlueprintIngredients(unit, actions)
        adaptIngredientLists(unit, actions, replaced)
        resultItems(unit, actions)
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getRecipes" || call.arguments.isNotEmpty()) continue
            if (runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == RECIPE_MANAGER) orderNote(unit, call)
        }
        val names = IdentityHashMap<MethodCallExpr, Pair<String, String>>()
        val plannedHelpers = mutableSetOf<Pair<MethodDeclaration, Int>>()
        val helperCache = mutableMapOf<Pair<MethodDeclaration, Int>, List<Expression>?>()
        val fieldCache = mutableMapOf<VariableDeclarator, FieldCarrier?>()

        fun helperUses(method: MethodDeclaration, paramIndex: Int): List<Expression>? = helperCache.getOrPut(method to paramIndex) {
            if (!method.isPrivate || method.typeParameters.isNotEmpty() || method.body.isEmpty) return@getOrPut null
            val param = method.parameters.getOrNull(paramIndex) ?: return@getOrPut null
            if (runCatching { param.type.resolve().asReferenceType().qualifiedName }.getOrNull() != RECIPE_MANAGER) return@getOrPut null
            val body = method.body.get()
            if (body.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).any {
                (it.target as? NameExpr)?.let { n -> runCatching { n.resolve().toAst().orElse(null) }.getOrNull() === param } == true
            }) return@getOrPut null
            val uses = body.findAll(NameExpr::class.java).filter {
                runCatching { it.resolve().toAst().orElse(null) }.getOrNull() === param
            }
            if (uses.isEmpty() || uses.any { u -> (u.parentNode.orElse(null) as? MethodCallExpr)?.scope?.orElse(null) !== u }) return@getOrPut null
            uses
        }

        fun validHelperCall(arg: Expression): Pair<MethodDeclaration, Int>? {
            val helperCall = arg.parentNode.orElse(null) as? MethodCallExpr ?: return null
            val index = helperCall.arguments.indexOfFirst { it === arg }.takeIf { it >= 0 } ?: return null
            val owner = arg.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
            val target = runCatching { helperCall.resolve().toAst().orElse(null) }.getOrNull() as? MethodDeclaration ?: return null
            if (target.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) !== owner) return null
            helperUses(target, index) ?: return null
            val allCallsOk = owner.findAll(MethodCallExpr::class.java)
                .filter { runCatching { it.resolve().toAst().orElse(null) }.getOrNull() === target }
                .all { callSite ->
                    val argExpr = callSite.arguments.getOrNull(index) ?: return@all false
                    when (argExpr) {
                        is MethodCallExpr -> argExpr.nameAsString == "getRecipeManager" && argExpr.arguments.isEmpty() && runCatching {
                            val b = argExpr.resolve().declaringType().qualifiedName
                            val d = if (b in levelDelegates) LEVEL else b
                            d == LEVEL || d == CLIENT_LEVEL
                        }.getOrDefault(false)
                        is NameExpr -> runCatching {
                            val ast = argExpr.resolve().toAst().orElse(null)
                            val declarator = when (ast) {
                                is VariableDeclarator -> ast
                                is VariableDeclarationExpr -> ast.variables.firstOrNull { it.nameAsString == argExpr.nameAsString }
                                is com.github.javaparser.ast.body.FieldDeclaration -> ast.variables.firstOrNull { it.nameAsString == argExpr.nameAsString }
                                else -> null
                            } ?: return@runCatching false
                            val init = declarator.initializer.orElse(null) as? MethodCallExpr
                            val par = declarator.parentNode.orElse(null)
                            (par is VariableDeclarationExpr && init?.nameAsString == "getRecipeManager" && init.arguments.isEmpty()) ||
                                (par is com.github.javaparser.ast.body.FieldDeclaration && par.isPrivate &&
                                    declarator.type.resolve().asReferenceType().qualifiedName == RECIPE_MANAGER)
                        }.getOrDefault(false)
                        is com.github.javaparser.ast.expr.FieldAccessExpr -> runCatching {
                            val ast = argExpr.resolve().toAst().orElse(null)
                            val declarator = when (ast) {
                                is VariableDeclarator -> ast
                                is com.github.javaparser.ast.body.FieldDeclaration -> ast.variables.firstOrNull { it.nameAsString == argExpr.nameAsString }
                                else -> null
                            }
                            val par = declarator?.parentNode?.orElse(null) as? com.github.javaparser.ast.body.FieldDeclaration
                            par != null && par.isPrivate
                        }.getOrDefault(false)
                        else -> false
                    }
                }
            return if (allCallsOk) (target to index) else null
        }

        fun planHelper(method: MethodDeclaration, paramIndex: Int) {
            if (!plannedHelpers.add(method to paramIndex)) return
            val uses = helperUses(method, paramIndex) ?: return
            for (use in uses) {
                planQuery(unit, use.parentNode.get() as MethodCallExpr, LEVEL, names, actions) { lookup ->
                    val arg = use.clone()
                    use.replace(lookup)
                    lookup.addArgument(arg)
                }
            }
            actions += {
                method.getParameter(paramIndex).setType(StaticJavaParser.parseClassOrInterfaceType(LEVEL))
            }
        }

        fun fieldCarrier(fieldVar: VariableDeclarator): FieldCarrier? = fieldCache.getOrPut(fieldVar) {
            val fieldDecl = fieldVar.parentNode.orElse(null) as? com.github.javaparser.ast.body.FieldDeclaration ?: return@getOrPut null
            if (!fieldDecl.isPrivate || fieldDecl.variables.size != 1) return@getOrPut null
            if (runCatching { fieldVar.type.resolve().asReferenceType().qualifiedName }.getOrNull() != RECIPE_MANAGER) return@getOrPut null
            val owner = fieldDecl.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return@getOrPut null
            val initCalls = mutableListOf<MethodCallExpr>()
            val reads = mutableListOf<Expression>()
            fun isThisField(expr: Expression): Boolean = when (expr) {
                is NameExpr -> expr.nameAsString == fieldVar.nameAsString &&
                    runCatching { expr.resolve().toAst().orElse(null) }.getOrNull().let { it === fieldVar || it === fieldDecl }
                is com.github.javaparser.ast.expr.FieldAccessExpr -> expr.nameAsString == fieldVar.nameAsString &&
                    runCatching { expr.resolve().toAst().orElse(null) }.getOrNull().let { it === fieldVar || it === fieldDecl }
                else -> false
            }
            fun isLevelGetter(expr: Expression): MethodCallExpr? {
                val m = expr as? MethodCallExpr ?: return null
                if (m.nameAsString != "getRecipeManager" || m.arguments.isNotEmpty() || m.scope.isEmpty) return null
                val b = runCatching { m.resolve().declaringType().qualifiedName }.getOrNull() ?: return null
                val d = if (b in levelDelegates) LEVEL else b
                return m.takeIf { d == LEVEL || d == CLIENT_LEVEL }
            }
            if (fieldVar.initializer.isPresent) {
                val init = isLevelGetter(fieldVar.initializer.get()) ?: return@getOrPut null
                initCalls += init
            }
            for (assign in owner.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java)) {
                if (!isThisField(assign.target)) continue
                if (assign.operator != com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN) return@getOrPut null
                val rhs = isLevelGetter(assign.value) ?: return@getOrPut null
                initCalls += rhs
            }
            if (initCalls.isEmpty()) return@getOrPut null
            for (expr in owner.findAll(NameExpr::class.java)) {
                if (expr.nameAsString != fieldVar.nameAsString) continue
                val enclosingFa = expr.parentNode.orElse(null) as? com.github.javaparser.ast.expr.FieldAccessExpr
                val ref: Expression = if (enclosingFa != null && enclosingFa.name === expr.name) enclosingFa else expr
                if (!isThisField(ref)) continue
                val assign = ref.parentNode.orElse(null) as? com.github.javaparser.ast.expr.AssignExpr
                if (assign != null && assign.target === ref) continue
                reads += ref
            }
            if (reads.isEmpty()) return@getOrPut null
            val helperArgs = mutableListOf<Pair<MethodDeclaration, Int>>()
            for (read in reads) {
                val direct = (read.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === read }
                if (direct != null) continue
                val helper = validHelperCall(read) ?: return@getOrPut null
                helperArgs += helper
            }
            FieldCarrier(fieldVar, initCalls, reads, helperArgs)
        }

        fun matchingFieldInitializer(call: MethodCallExpr): FieldCarrier? {
            val assign = call.parentNode.orElse(null) as? com.github.javaparser.ast.expr.AssignExpr
            val refExpr: Expression? = when {
                assign != null && assign.value === call -> assign.target
                else -> null
            }
            val fieldVar = when {
                refExpr != null -> runCatching {
                    val ast = (refExpr as com.github.javaparser.resolution.Resolvable<*>).resolve()
                    (ast as? com.github.javaparser.resolution.declarations.ResolvedValueDeclaration)?.toAst()?.orElse(null)
                }.getOrNull()?.let { node ->
                    when (node) {
                        is VariableDeclarator -> node
                        is com.github.javaparser.ast.body.FieldDeclaration -> node.variables.singleOrNull()
                        else -> null
                    }
                }
                else -> (call.parentNode.orElse(null) as? VariableDeclarator)?.takeIf {
                    it.initializer.orElse(null) === call && it.parentNode.orElse(null) is com.github.javaparser.ast.body.FieldDeclaration
                }
            } ?: return null
            return fieldCarrier(fieldVar)?.takeIf { call in it.initCalls }
        }

        val plannedFields = mutableSetOf<VariableDeclarator>()

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getRecipeManager" || call.arguments.isNotEmpty()) continue
            if (delegates.any { it.getter === call }) continue
            val bound = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() ?: continue
            if (bound == EMI_REGISTRY) {
                val scope = call.scope.orElse(null)
                    ?: throw IllegalArgumentException("EmiRegistry#getRecipeManager needs an explicit receiver: $call")
                val localVar = call.parentNode.orElse(null) as? VariableDeclarator
                if (localVar != null && localVar.initializer.orElse(null) === call && !localVar.type.isVarType) {
                    val enclosing = localVar.findAncestor(MethodDeclaration::class.java).orElse(null)
                    if (enclosing != null) {
                        val reassigned = enclosing.findAll(AssignExpr::class.java).any {
                            (it.target as? NameExpr)?.nameAsString == localVar.nameAsString
                        }
                        require(!reassigned) { "Reassigned RecipeManager local from EmiRegistry#getRecipeManager cannot be retyped: $call" }
                    }
                }
                used = true
                val lookupClass = "$helperPackage.LegacyRecipeLookup"
                actions += {
                    if (localVar != null && localVar.initializer.orElse(null) === call && !localVar.type.isVarType) {
                        localVar.setType(StaticJavaParser.parseClassOrInterfaceType(lookupClass))
                    }
                    call.replace(
                        MethodCallExpr(
                            StaticJavaParser.parseExpression(lookupClass),
                            "of",
                            NodeList(MethodCallExpr(scope.clone(), "getRecipeMap"))
                        )
                    )
                }
                continue
            }
            val declaring = if (bound in levelDelegates) LEVEL else bound
            val either = declaring == LEVEL || declaring == CLIENT_LEVEL
            val connection = declaring == CLIENT_PACKET_LISTENER
            if (!either && !connection && declaring != SERVER_LEVEL && declaring != MINECRAFT_SERVER) continue
            val query = (call.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === call }
            if (connection) {
                val receiver = call.scope.orElse(null) as? MethodCallExpr
                require(receiver?.nameAsString == "getConnection" && receiver.arguments.isEmpty() &&
                    receiver.resolve().declaringType().qualifiedName == "net.minecraft.client.Minecraft" && query != null) {
                    "1.21.1 client recipe lookup needs a direct query on the active Minecraft connection: ${call.parentNode.orElse(call)}"
                }
            } else if (!either) {
                // 26.1.2 RecipeManager keeps getRecipeFor and byKey for the server; only the removed queries move.
                if (query == null || query.nameAsString !in setOf("getAllRecipesFor", "getRecipesFor", "getRemainingItemsFor")) continue
            } else {
                require(levelOverrides.isEmpty()) {
                    "Level subclasses answer getRecipeManager themselves, which a side-dispatching recipe lookup cannot follow: ${levelOverrides.joinToString()}"
                }
                if (query == null) {
                    val fieldCarry = matchingFieldInitializer(call)
                    val directHelper = if (fieldCarry == null) validHelperCall(call) else null
                    val held = if (fieldCarry == null && directHelper == null) heldManager(call, ::validHelperCall) else null
                    val optFlatMap = if (fieldCarry == null && directHelper == null && held == null) optionalFlatMap(call) else null
                    require(fieldCarry != null || directHelper != null || held != null || optFlatMap != null) {
                        "1.21.1 Level#getRecipeManager result escapes the supported recipe lookups: ${call.parentNode.orElse(call)}"
                    }
                    require(call.scope.isPresent) { "Recipe lookup needs an explicit level or server receiver: $call" }
                    if (fieldCarry != null) {
                        if (plannedFields.add(fieldCarry.fieldVar)) {
                            for (read in fieldCarry.reads) {
                                val direct = (read.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === read }
                                if (direct != null) {
                                    planQuery(unit, direct, LEVEL, names, actions) { lookup ->
                                        val arg = read.clone()
                                        read.replace(lookup)
                                        lookup.addArgument(arg)
                                    }
                                }
                            }
                            for ((m, idx) in fieldCarry.helpers) planHelper(m, idx)
                            actions += {
                                fieldCarry.fieldVar.setType(StaticJavaParser.parseClassOrInterfaceType(LEVEL))
                            }
                        }
                        actions += {
                            val receiver = call.scope.orElseThrow()
                            call.replace(receiver)
                        }
                        continue
                    }
                    if (directHelper != null) {
                        planHelper(directHelper.first, directHelper.second)
                        actions += {
                            val receiver = call.scope.orElseThrow()
                            call.replace(receiver)
                        }
                        continue
                    }
                    if (held != null) {
                        val (variable, directUses, helpers) = held
                        val localType = if (helpers.isEmpty()) declaring else LEVEL
                        for (use in directUses) planQuery(unit, use.parentNode.get() as MethodCallExpr, localType, names, actions) { lookup ->
                            // Every query asks the level's current recipes, as the live 1.21.1 manager object did.
                            use.replace(lookup)
                            lookup.addArgument(use)
                        }
                        for ((m, idx) in helpers) planHelper(m, idx)
                        actions += {
                            // The local keeps the level the source asked once; its 1.21.1 manager was that level's live manager.
                            val receiver = call.scope.orElseThrow()
                            variable.setType(StaticJavaParser.parseClassOrInterfaceType(localType))
                            call.replace(receiver)
                        }
                        continue
                    }
                    if (optFlatMap != null) {
                        val (optCall, param, directUses) = optFlatMap
                        for (use in directUses) {
                            val directQuery = use.parentNode.get() as MethodCallExpr
                            planQuery(unit, directQuery, declaring, names, actions, knownReceiverType = RECIPE_MANAGER) { lookup ->
                                use.replace(lookup)
                                lookup.addArgument(use)
                            }
                        }
                        actions += {
                            val receiver = call.scope.orElseThrow()
                            if (optCall.nameAsString == "ofNullable") {
                                optCall.setName("of")
                            }
                            if (!param.type.isUnknownType) {
                                param.setType(StaticJavaParser.parseClassOrInterfaceType(declaring))
                            }
                            call.replace(receiver)
                        }
                        continue
                    }
                }
            }
            query!!
            require(call.scope.isPresent) { "Recipe lookup needs an explicit level or server receiver: $call" }
            planQuery(unit, query, declaring, names, actions) { lookup ->
                val receiver = call.scope.orElseThrow()
                call.replace(lookup)
                lookup.addArgument(receiver)
            }
        }
    }

    private fun levelDelegate(method: MethodDeclaration): LevelDelegate? {
        if (method.isStatic || !method.isPublic || method.typeParameters.isNotEmpty() || method.thrownExceptions.isNotEmpty()) return null
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        if (owner.methods.any { it.nameAsString == "modporter\$recipeLevel" }) return null
        val getter = (method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) as? MethodCallExpr
            ?: return null
        val receiver = getter.scope.orElse(null) as? NameExpr ?: return null
        if (getter.nameAsString != "getRecipeManager" || getter.arguments.isNotEmpty()) return null
        val declaration = runCatching { getter.resolve() }.getOrNull() ?: return null
        if (declaration.returnType.describe() != RECIPE_MANAGER || declaration.declaringType().qualifiedName !in setOf(LEVEL, CLIENT_LEVEL, SERVER_LEVEL)) return null
        val resolved = runCatching { receiver.resolve() }.getOrNull()?.takeIf { it.isField } ?: return null
        val field = when (val node = resolved.toAst().orElse(null)) {
            is FieldDeclaration -> node
            is VariableDeclarator -> node.parentNode.orElse(null) as? FieldDeclaration
            else -> null
        } ?: return null
        if (resolved.asField().declaringType().qualifiedName != owner.resolve().qualifiedName || !field.isFinal || field.isStatic ||
            resolved.type.erasure().describe() != LEVEL) return null
        return LevelDelegate(method, owner, getter)
    }

    fun lateActions(unit: CompilationUnit): List<() -> Unit> = levelDelegates.values.filter { it.owner.findCompilationUnit().orElse(null) === unit }
        .map { delegate -> { delegate.owner.addImplementedType(StaticJavaParser.parseClassOrInterfaceType("$helperPackage.LegacyRecipeLevel")); Unit } }

    fun printed(unit: CompilationUnit, text: String): String = levelDelegates.values.filter { it.owner.findCompilationUnit().orElse(null) === unit }
        .fold(text) { current, delegate -> Neo2612PrintedSource.classHeader(delegate.owner, current) }

    private data class FieldCarrier(
        val fieldVar: VariableDeclarator,
        val initCalls: List<MethodCallExpr>,
        val reads: List<Expression>,
        val helpers: List<Pair<MethodDeclaration, Int>>
    )

    private data class HeldLocal(
        val variable: VariableDeclarator,
        val directUses: List<NameExpr>,
        val helpers: List<Pair<MethodDeclaration, Int>>
    )

    /**
     * `RecipeManager manager = level.getRecipeManager();` as a local that is never reassigned and is used only as
     * the receiver of queries or passed into a qualifying private helper: the variable, query uses, and helpers.
     */
    private fun heldManager(call: MethodCallExpr, validHelper: (Expression) -> Pair<MethodDeclaration, Int>?): HeldLocal? {
        val variable = call.parentNode.orElse(null) as? VariableDeclarator ?: return null
        if (variable.initializer.orElse(null) !== call || variable.parentNode.orElse(null) !is VariableDeclarationExpr) return null
        if (runCatching { variable.type.resolve().asReferenceType().qualifiedName }.getOrNull() != RECIPE_MANAGER) return null
        val body = variable.findAncestor(com.github.javaparser.ast.stmt.BlockStmt::class.java).orElse(null) ?: return null
        val uses = body.findAll(NameExpr::class.java).filter { it.nameAsString == variable.nameAsString }
            .filter { name -> runCatching { name.resolve().toAst().orElse(null) }.getOrNull().let { it === variable || it === variable.parentNode.orElse(null) } }
        if (body.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == variable.nameAsString }) return null
        if (uses.isEmpty()) return null
        val directUses = mutableListOf<NameExpr>()
        val helpers = mutableListOf<Pair<MethodDeclaration, Int>>()
        for (use in uses) {
            val direct = (use.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === use }
            if (direct != null) {
                directUses += use
            } else {
                val helper = validHelper(use) ?: return null
                helpers += helper
            }
        }
        return HeldLocal(variable, directUses, helpers)
    }

    private data class OptionalFlatMap(
        val optCall: MethodCallExpr,
        val param: com.github.javaparser.ast.body.Parameter,
        val directUses: List<NameExpr>
    )

    /**
     * `Optional.of(level.getRecipeManager()).flatMap(manager -> manager.getRecipeFor(...))` or
     * `Optional.ofNullable(level.getRecipeManager()).flatMap(manager -> manager.getRecipeFor(...))`:
     * the lambda parameter is used only as a direct query receiver and never reassigned.
     */
    private fun optionalFlatMap(call: MethodCallExpr): OptionalFlatMap? {
        val optCall = call.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (optCall.nameAsString !in setOf("of", "ofNullable") || optCall.arguments.size != 1 || optCall.arguments[0] !== call) return null
        val optOwner = runCatching {
            types?.let { Neo2612Resolution.method(optCall, it) } ?: optCall.resolve()
        }.getOrNull()?.declaringType()?.qualifiedName
        if (optOwner != "java.util.Optional") return null
        val flatMapCall = optCall.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (flatMapCall.nameAsString != "flatMap" || flatMapCall.scope.orElse(null) !== optCall || flatMapCall.arguments.size != 1) return null
        val lambda = flatMapCall.arguments[0] as? LambdaExpr ?: return null
        val param = lambda.parameters.singleOrNull() ?: return null
        if (!param.type.isUnknownType) {
            val paramType = runCatching { param.type.resolve().describe() }.getOrNull() ?: return null
            if (paramType != RECIPE_MANAGER) return null
        }
        val body = lambda.body ?: return null
        val validBody = when (body) {
            is com.github.javaparser.ast.stmt.ExpressionStmt -> true
            is com.github.javaparser.ast.stmt.BlockStmt -> body.statements.size == 1 && body.statements[0] is ReturnStmt &&
                (body.statements[0] as ReturnStmt).expression.isPresent
            else -> false
        }
        if (!validBody) return null
        fun shadowsParam(node: com.github.javaparser.ast.Node): Boolean {
            var current = node.parentNode.orElse(null)
            while (current != null && current !== lambda) {
                when (current) {
                    is LambdaExpr -> if (current.parameters.any { it.nameAsString == param.nameAsString }) return true
                    is com.github.javaparser.ast.stmt.BlockStmt -> {
                        if (current.statements.any {
                                it is com.github.javaparser.ast.stmt.ExpressionStmt &&
                                    (it.expression as? VariableDeclarationExpr)?.variables?.any { v -> v.nameAsString == param.nameAsString } == true
                            }) {
                            val resolvedAst = runCatching { (node as NameExpr).resolve().toAst().orElse(null) }.getOrNull()
                            if (resolvedAst != null && resolvedAst !== param) return true
                        }
                    }
                }
                current = current.parentNode.orElse(null)
            }
            return false
        }
        val uses = body.findAll(NameExpr::class.java).filter { name ->
            name.nameAsString == param.nameAsString && !shadowsParam(name) &&
                runCatching { name.resolve().toAst().orElse(null) }.getOrNull().let { it === null || it === param }
        }
        if (uses.isEmpty()) return null
        if (body.findAll(AssignExpr::class.java).any { assign ->
                val target = assign.target as? NameExpr
                target != null && target in uses
            }) return null
        val directUses = mutableListOf<NameExpr>()
        for (use in uses) {
            val direct = (use.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === use } ?: return null
            directUses += use
        }
        return OptionalFlatMap(optCall, param, directUses)
    }

    private fun planQuery(unit: CompilationUnit, query: MethodCallExpr, declaring: String, names: IdentityHashMap<MethodCallExpr, Pair<String, String>>,
                          actions: MutableList<() -> Unit>, knownReceiverType: String? = null, attach: (MethodCallExpr) -> Unit) {
        val call = query.scope.orElseThrow()
            // Lambda and fastutil entry arguments are often not inferable; the receiver's unique declaration of
            // that name and arity is then the method the source compiled against.
            val resolved = runCatching { query.resolve() }.getOrNull() ?: runCatching {
                call.calculateResolvedType().asReferenceType().typeDeclaration.orElseThrow().declaredMethods
                    .filter { it.name == query.nameAsString && it.numberOfParams == query.arguments.size }.singleOrNull()
            }.getOrNull() ?: knownReceiverType?.let { qname ->
                runCatching {
                    types?.solveType(qname)?.declaredMethods
                        ?.filter { it.name == query.nameAsString && it.numberOfParams == query.arguments.size }?.singleOrNull()
                }.getOrNull()
            }
            require(resolved != null && resolved.declaringType().qualifiedName == RECIPE_MANAGER) {
                "Recipe lookup has no resolvable 1.21.1 RecipeManager declaration: $query"
            }
            val parameters = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
            val supported = when (query.nameAsString) {
                "getRecipes" -> parameters.isEmpty()
                "getAllRecipesFor" -> parameters.size == 1
                "byKey" -> parameters == listOf(RESOURCE_LOCATION)
                "getRecipeFor", "getRecipesFor", "getRemainingItemsFor" -> parameters.size == 3 && parameters[2] == LEVEL
                else -> false
            }
            require(supported) { "1.21.1 RecipeManager#${query.nameAsString} has no exact recipe-map lookup: $query" }
            val table = query.nameAsString == "getRecipesFor" && tableResult(query)
            if (query.nameAsString == "getRecipesFor") {
                names[query] = fresh(unit, "modporterRecipe") to fresh(unit, "modporterRegistries")
            }
            if (query.nameAsString == "getRemainingItemsFor") {
                requireRemainingItems(query)
                names[query] = fresh(unit, "modporterRecipe") to fresh(unit, "modporterInput")
            }
            require(syncedContent) {
                "Recipe lookups need the server's recipes on the client through a required channel, but the project registers no synced registry content: $query"
            }
            if (declaring == LEVEL) {
                val file = unit.storage.map { project.relativize(it.path).toString().replace('\\', '/') }.orElseGet {
                    query.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse("?")
                }
                unknownLevelSites += ReportNote(UNKNOWN_LEVEL_SECTION, "$file:${query.begin.map { it.line }.orElse(0)}: `$query` stops with " +
                    "IllegalStateException on a Level that is neither a ServerLevel nor a ClientLevel (1.21.1 asked that Level's own getRecipeManager)")
            }
            used = true
            actions += {
                val helper = if (declaring == CLIENT_PACKET_LISTENER) "LegacyClientRecipeLookup" else "LegacyRecipeLookup"
                attach(MethodCallExpr(StaticJavaParser.parseExpression("$helperPackage.$helper"), "of"))
                names[query]?.let { (recipe, second) ->
                    val result = when {
                        query.nameAsString == "getRemainingItemsFor" -> "$recipe.getRemainingItems($second)"
                        // The sort callback receives the holder, whose id the result table may need.
                        table -> "${results.helper}.getResultItem($recipe, $second)"
                        else -> "$recipe.value().getResultItem($second)"
                    }
                    query.addArgument(StaticJavaParser.parseExpression<Expression>("($recipe, $second) -> $result"))
                }
            }
    }

    /**
     * The 1.21.1 sort key is `recipe.getResultItem(level.registryAccess()).getDescriptionId()`. 26.1.2 Recipe has no
     * getResultItem: a recipe class of the queried type keeps its own source declaration, and the crafting recipes
     * (CraftingRecipe and its subtypes) read the generated result table. True when the table answers.
     */
    private fun tableResult(query: MethodCallExpr): Boolean {
        val type = runCatching { query.getArgument(0).calculateResolvedType() }.getOrNull()
        val recipe = type?.takeIf { it.isReferenceType && it.asReferenceType().qualifiedName == RECIPE_TYPE }
            ?.asReferenceType()?.typeParametersValues()?.singleOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()
        if ((recipe == null || recipe.qualifiedName == RECIPE) && registeredRecipeTypeResult(query)) {
            results.use()
            return true
        }
        require(recipe != null) { "Sorted recipe lookup needs a concrete recipe class to read its result: $query" }
        val owners = recipe.typeDeclaration.orElseThrow().allMethods
            .filter { it.name == "getResultItem" && it.paramTypes.size == 1 && it.paramTypes.single().describe() == HOLDER_LOOKUP_PROVIDER }
            .map { it.declaringType().qualifiedName }
        if (owners.any { it in sourceTypes }) return false
        require(covered(recipe)) {
            "Sorted recipe lookup reads 1.21.1 Recipe#getResultItem, which ${recipe.qualifiedName} does not declare in source " +
                "and the recipe result table does not cover: $query"
        }
        results.use()
        return true
    }

    private fun resolveEnumTypeFqn(enumAccess: FieldAccessExpr): String? {
        runCatching { enumAccess.calculateResolvedType().describe() }.getOrNull()?.let { return it }
        runCatching { enumAccess.resolve() }.getOrNull()?.let { sym ->
            if (sym.isEnumConstant) return sym.asEnumConstant().type.describe()
            if (sym.isField) return sym.asField().declaringType().qualifiedName
        }
        val solver = types ?: return null
        val scope = enumAccess.scope
        return runCatching {
            val resolvedScope = com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory.getContext(enumAccess, solver)
                .solveType(scope.toString())
            if (resolvedScope.isSolved) resolvedScope.correspondingDeclaration.qualifiedName else null
        }.getOrNull()
    }

    private fun resolveMethodRefTargetType(ref: MethodReferenceExpr): com.github.javaparser.resolution.types.ResolvedReferenceType? {
        val t = (ref.scope as? com.github.javaparser.ast.expr.TypeExpr)?.type ?: return null
        runCatching { t.resolve() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()?.let { return it }
        val solver = types ?: return null
        return runCatching {
            val solved = com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory.getContext(ref, solver)
                .solveType(t.asString())
            if (solved.isSolved && solved.correspondingDeclaration.isReferenceType) {
                com.github.javaparser.resolution.model.typesystem.ReferenceTypeImpl(solved.correspondingDeclaration.asReferenceType())
            } else null
        }.getOrNull()
    }

    /**
     * Recipe-type enums that register distinct types and factories whose serializers build covered recipe classes
     * (e.g. ProcessingRecipe / SingleItemRecipe) keep their concrete getResultItem in the port.
     */
    private fun registeredRecipeTypeResult(query: MethodCallExpr): Boolean {
        val lookup = query.arguments.firstOrNull() as? MethodCallExpr ?: return false
        if (lookup.nameAsString != "getType" || lookup.arguments.isNotEmpty()) return false
        val constant = lookup.scope.orElse(null) as? FieldAccessExpr ?: return false
        val enumTypeFqn = resolveEnumTypeFqn(constant) ?: return false
        if (enumTypeFqn !in sourceTypes) return false
        val enumDecl = units.flatMap { it.findAll(com.github.javaparser.ast.body.EnumDeclaration::class.java) }
            .firstOrNull { it.fullyQualifiedName.orElse(null) == enumTypeFqn } ?: return false
        val entry = enumDecl.entries.firstOrNull { it.nameAsString == constant.nameAsString } ?: return false
        return entry.arguments.any { arg ->
            arg.findAll(MethodReferenceExpr::class.java).any { ref ->
                val refType = resolveMethodRefTargetType(ref)
                refType != null && results.covers(refType.qualifiedName, refType.allAncestors.map { it.qualifiedName })
            }
        }
    }

    /**
     * 1.21.1 getRemainingItemsFor asked the first match's Recipe#getRemainingItems. 26.1.2 declares it on CraftingRecipe
     * (22-24) only, so the queried recipe class must be a crafting recipe or keep its own source declaration.
     */
    private fun requireRemainingItems(query: MethodCallExpr) {
        val type = runCatching { query.getArgument(0).calculateResolvedType() }.getOrNull()
        val recipe = type?.takeIf { it.isReferenceType && it.asReferenceType().qualifiedName == RECIPE_TYPE }
            ?.asReferenceType()?.typeParametersValues()?.singleOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()
        require(recipe != null) { "Remaining items lookup needs a concrete recipe class: $query" }
        val owners = recipe.typeDeclaration.orElseThrow().allMethods.filter { it.name == "getRemainingItems" && it.paramTypes.size == 1 }
            .map { it.declaringType().qualifiedName }
        require(crafting(recipe) || owners.any { it in sourceTypes }) {
            "1.21.1 Recipe#getRemainingItems of ${recipe.qualifiedName} has no 26.1.2 declaration: $query"
        }
    }

    private fun crafting(type: com.github.javaparser.resolution.types.ResolvedReferenceType): Boolean =
        type.qualifiedName == Neo2612RecipeResults.CRAFTING_RECIPE || type.allAncestors.any { it.qualifiedName == Neo2612RecipeResults.CRAFTING_RECIPE }

    private fun covered(type: com.github.javaparser.resolution.types.ResolvedReferenceType): Boolean =
        results.covers(type.qualifiedName, type.allAncestors.map { it.qualifiedName })

    /**
     * The holder a recipe receiver was read from: `holder.value()`, or a local initialized from it, when neither the
     * local nor the holder variable is ever reassigned in the enclosing body. The holder carries the recipe id that
     * the 26.1.2 TransmuteRecipe entry needs.
     */
    private fun holderOf(scope: Expression?): Expression? {
        fun holderCall(expression: Expression?): Expression? {
            val call = expression as? MethodCallExpr ?: return null
            if (call.nameAsString != "value" || call.arguments.isNotEmpty()) return null
            val holder = call.scope.orElse(null) ?: return null
            val type = runCatching { holder.calculateResolvedType() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType() ?: return null
            return holder.takeIf { type.qualifiedName == RECIPE_HOLDER && it is NameExpr && !reassigned(it) }
        }
        holderCall(scope)?.let { return it }
        val name = scope as? NameExpr ?: return null
        val variable = runCatching { name.resolve().toAst().orElse(null) }.getOrNull() as? VariableDeclarator ?: return null
        if (variable.parentNode.orElse(null) !is VariableDeclarationExpr || reassigned(name)) return null
        return holderCall(variable.initializer.orElse(null))
    }

    private fun reassigned(name: NameExpr): Boolean {
        val body = name.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null) ?: return true
        return body.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == name.nameAsString } ||
            body.findAll(com.github.javaparser.ast.expr.UnaryExpr::class.java).any { it.operator.name.contains("CREMENT") && (it.expression as? NameExpr)?.nameAsString == name.nameAsString }
    }

    /**
     * Whether the receiver [name] of [call] is proven a value of the result table's domain (crafting, cooking and
     * stonecutting recipes) where [call] reads it, although its static type is wider:
     * - a guard: [call] lies in the right operand of a `&&`, the then-branch of a conditional or of an `if`, whose condition
     *   holds only when [name] is such a recipe ([implies]); [name] is a local or parameter ([local]) declared before that
     *   condition and never reassigned in its method, so the condition and [call] read the same value;
     * - provenance: [name] is an unreassigned local initialized with `array[i]` of an unreassigned local array that is only
     *   read ([readOnlyArray]) and was initialized by a call of a project method nothing overrides, whose every return is
     *   `list.toArray(new T[0])` ([freshToArray]) of a local `new java.util.ArrayList<>()` used only by `list.add(value)`
     *   statements each adding a proven value (its static type, or a guard at the add).
     * The table answers each such value as 1.21.1 did, and throws for a runtime class it does not know.
     */
    private fun domainReceiver(name: NameExpr, call: Expression): Boolean = guarded(name, call) || provenance(name)

    private fun unreassigned(name: String, scope: com.github.javaparser.ast.Node): Boolean =
        scope.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString == name } &&
            scope.findAll(com.github.javaparser.ast.expr.UnaryExpr::class.java).none { it.operator.name.contains("CREMENT") && (it.expression as? NameExpr)?.nameAsString == name }

    /**
     * The local variable or parameter [name] denotes where it stands, by Java's scope rules, and the node its scope starts
     * below: a declaration statement earlier in an enclosing block, a for, for-each, resource or catch variable, or a
     * parameter of the enclosing callable or lambda. Null for a field, a pattern variable or a name declared elsewhere, so
     * a guard or provenance proof never reasons about a value other code may change.
     */
    private fun local(name: NameExpr): Pair<com.github.javaparser.ast.Node, com.github.javaparser.ast.Node>? {
        val id = name.nameAsString
        fun declared(expression: Expression?) = (expression as? VariableDeclarationExpr)?.variables?.firstOrNull { it.nameAsString == id }
        var child: com.github.javaparser.ast.Node = name
        var parent = name.parentNode.orElse(null)
        while (parent != null) {
            val current: com.github.javaparser.ast.Node = parent
            val previous = child
            when (current) {
                is com.github.javaparser.ast.stmt.BlockStmt -> {
                    val index = current.statements.indexOfFirst { it === previous }
                    val found = if (index > 0) current.statements.subList(0, index).asReversed().firstNotNullOfOrNull {
                        declared((it as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression)
                    } else null
                    if (found != null) return found to current
                }
                is com.github.javaparser.ast.stmt.ForStmt -> if (current.initialization.none { it === previous }) {
                    val found = current.initialization.firstNotNullOfOrNull { declared(it) }
                    if (found != null) return found to current
                }
                is com.github.javaparser.ast.stmt.ForEachStmt -> if (current.body === previous) {
                    val found = declared(current.variable)
                    if (found != null) return found to current
                }
                is com.github.javaparser.ast.stmt.TryStmt -> if (current.tryBlock === previous) {
                    val found = current.resources.firstNotNullOfOrNull { declared(it) }
                    if (found != null) return found to current
                }
                is com.github.javaparser.ast.stmt.CatchClause -> if (current.body === previous && current.parameter.nameAsString == id) return current.parameter to current
                is com.github.javaparser.ast.expr.LambdaExpr -> {
                    val found = current.parameters.firstOrNull { it.nameAsString == id } ?: return null
                    return found to current
                }
                is com.github.javaparser.ast.body.CallableDeclaration<*> -> {
                    val found = current.parameters.firstOrNull { it.nameAsString == id } ?: return null
                    return found to current
                }
                is com.github.javaparser.ast.body.TypeDeclaration<*> -> return null
                // An anonymous class body declares its own members; a constructor argument reads the enclosing scope.
                is com.github.javaparser.ast.expr.ObjectCreationExpr -> if (current.anonymousClassBody.map { body -> body.any { it === previous } }.orElse(false)) return null
            }
            child = current
            parent = current.parentNode.orElse(null)
        }
        return null
    }

    private fun guarded(name: NameExpr, at: Expression): Boolean {
        val callable = at.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null) ?: return false
        if (!unreassigned(name.nameAsString, callable)) return false
        // Only a guard inside the local's scope (after its declaration) tests the same variable the call reads.
        val scope = local(name)?.second ?: return false
        var child: com.github.javaparser.ast.Node = at
        var parent = at.parentNode.orElse(null)
        while (parent != null && parent !== scope && parent !== callable && parent !is com.github.javaparser.ast.expr.LambdaExpr) {
            val condition = when {
                parent is com.github.javaparser.ast.expr.BinaryExpr && parent.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.AND && parent.right === child -> parent.left
                parent is com.github.javaparser.ast.expr.ConditionalExpr && parent.thenExpr === child -> parent.condition
                parent is com.github.javaparser.ast.stmt.IfStmt && parent.thenStmt === child -> parent.condition
                else -> null
            }
            if (condition != null && implies(condition, name.nameAsString, 0)) return true
            if (parent is com.github.javaparser.ast.stmt.IfStmt && (parent.thenStmt === child || parent.elseStmt.map { it === child }.orElse(false))) {
                if (switchFlagGuarded(name.nameAsString, parent, parent.thenStmt === child, scope)) return true
            }
            child = parent
            parent = parent.parentNode.orElse(null)
        }
        return false
    }

    /**
     * Proves `boolean flag = false; switch (recipe) { case CoveredType x -> ...; default -> flag = true; } if (!flag) { ... }`:
     * when every non-covered switch case unconditionally flips [flag] away from its initial value (or exits) and there is
     * a `default` branch, reaching the branch where `flag` still equals its initial value proves [variable] matched one
     * of the covered pattern types.
     */
    private fun switchFlagGuarded(variable: String, ifStmt: com.github.javaparser.ast.stmt.IfStmt, inThen: Boolean, scope: com.github.javaparser.ast.Node): Boolean {
        val rawCond = ifStmt.condition.let { if (it is com.github.javaparser.ast.expr.EnclosedExpr) it.inner else it }
        val (flagName, negated) = when (rawCond) {
            is NameExpr -> rawCond.nameAsString to false
            is com.github.javaparser.ast.expr.UnaryExpr ->
                if (rawCond.operator == com.github.javaparser.ast.expr.UnaryExpr.Operator.LOGICAL_COMPLEMENT && rawCond.expression is NameExpr)
                    (rawCond.expression as NameExpr).nameAsString to true else return false
            else -> return false
        }
        val expectedFlagValue = if (inThen) !negated else negated
        val block = ifStmt.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt ?: return false
        val ifIndex = block.statements.indexOfFirst { it === ifStmt }
        if (ifIndex < 2) return false
        var declIndex = -1
        var initValue: Boolean? = null
        for (i in 0 until ifIndex) {
            val expr = (block.statements[i] as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? VariableDeclarationExpr ?: continue
            val v = expr.variables.singleOrNull { it.nameAsString == flagName } ?: continue
            val lit = v.initializer.orElse(null) as? com.github.javaparser.ast.expr.BooleanLiteralExpr ?: return false
            declIndex = i
            initValue = lit.value
        }
        if (declIndex < 0 || initValue != expectedFlagValue) return false
        // Find the unique switch on `variable` between declaration and `if`, with no other writes to `flagName`.
        var switchStmt: com.github.javaparser.ast.stmt.SwitchStmt? = null
        for (i in (declIndex + 1) until ifIndex) {
            val stmt = block.statements[i]
            if (stmt is com.github.javaparser.ast.stmt.SwitchStmt &&
                (stmt.selector.let { if (it is com.github.javaparser.ast.expr.EnclosedExpr) it.inner else it } as? NameExpr)?.nameAsString == variable) {
                if (switchStmt != null) return false
                switchStmt = stmt
            } else if (stmt.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == flagName }) {
                return false
            }
        }
        val sw = switchStmt ?: return false
        if (sw.entries.none { it.labels.isEmpty() }) return false // must have default branch
        fun unconditionallySetsOppositeOrExits(stmts: List<com.github.javaparser.ast.stmt.Statement>): Boolean {
            val flat = stmts.flatMap { if (it is com.github.javaparser.ast.stmt.BlockStmt) it.statements else listOf(it) }
            val setsOpposite = flat.any { s ->
                val a = (s as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? com.github.javaparser.ast.expr.AssignExpr
                a != null && a.operator == com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN &&
                    (a.target as? NameExpr)?.nameAsString == flagName &&
                    (a.value as? com.github.javaparser.ast.expr.BooleanLiteralExpr)?.value == !expectedFlagValue
            }
            val exits = flat.lastOrNull()?.let {
                it is com.github.javaparser.ast.stmt.ReturnStmt || it is com.github.javaparser.ast.stmt.ThrowStmt ||
                    it is com.github.javaparser.ast.stmt.ContinueStmt
            } == true
            return setsOpposite || exits
        }
        var coveredCases = 0
        for (entry in sw.entries) {
            if (entry.labels.isEmpty()) {
                if (!unconditionallySetsOppositeOrExits(entry.statements)) return false
            } else {
                val allCovered = entry.labels.all { label ->
                    val pattern = label as? com.github.javaparser.ast.expr.TypePatternExpr ?: return@all false
                    val rt = runCatching { pattern.type.resolve() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType() ?: return@all false
                    covered(rt)
                }
                if (allCovered) {
                    coveredCases++
                } else if (!unconditionallySetsOppositeOrExits(entry.statements)) {
                    return false
                }
            }
        }
        return coveredCases > 0 && scope.isAncestorOf(block) || (coveredCases > 0 && scope === block)
    }

    /** Whether [condition], when true, makes the variable [variable] a recipe of the table's domain. */
    private fun implies(condition: Expression, variable: String, depth: Int): Boolean = when (condition) {
        is com.github.javaparser.ast.expr.EnclosedExpr -> implies(condition.inner, variable, depth)
        is com.github.javaparser.ast.expr.InstanceOfExpr -> (condition.expression as? NameExpr)?.nameAsString == variable &&
            runCatching { condition.type.resolve().asReferenceType() }.getOrNull()?.let { covered(it) } == true
        is com.github.javaparser.ast.expr.BinaryExpr -> when (condition.operator) {
            com.github.javaparser.ast.expr.BinaryExpr.Operator.AND -> implies(condition.left, variable, depth) || implies(condition.right, variable, depth)
            com.github.javaparser.ast.expr.BinaryExpr.Operator.OR -> implies(condition.left, variable, depth) && implies(condition.right, variable, depth)
            else -> false
        }
        is com.github.javaparser.ast.expr.ConditionalExpr -> implies(condition.thenExpr, variable, depth) && implies(condition.elseExpr, variable, depth)
        is MethodCallExpr -> depth < 3 && predicate(condition, variable, depth)
        else -> false
    }

    /**
     * The project's own node of a method the symbol solver bound in its separate parse of the file (same owner type and
     * position), so later resolution runs in the project's units.
     */
    private fun own(method: MethodDeclaration): MethodDeclaration {
        fun key(node: MethodDeclaration) = node.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse("?") +
            "@" + node.range.map { it.begin.toString() }.orElse("?")
        val wanted = key(method)
        return units.asSequence().flatMap { it.findAll(MethodDeclaration::class.java).asSequence() }.firstOrNull { it.nameAsString == method.nameAsString && key(it) == wanted } ?: method
    }

    /**
     * `m(..., variable, ...)` of a project method no subclass can override (static, private or final) whose body is one
     * `return` implying its parameter (never reassigned) is a domain recipe.
     */
    private fun predicate(call: MethodCallExpr, variable: String, depth: Int): Boolean {
        if (call.scope.isPresent && call.scope.get() !is com.github.javaparser.ast.expr.ThisExpr) return false
        val index = call.arguments.indexOfFirst { (it as? NameExpr)?.nameAsString == variable }.takeIf { it >= 0 } ?: return false
        val method = (runCatching { call.resolve().toAst().orElse(null) }.getOrNull() as? MethodDeclaration)?.let { own(it) } ?: return false
        if (!(method.isStatic || method.isPrivate || method.isFinal)) return false
        val parameter = method.parameters.getOrNull(index)?.nameAsString ?: return false
        val returned = (method.body.orElse(null)?.statements?.singleOrNull() as? com.github.javaparser.ast.stmt.ReturnStmt)?.expression?.orElse(null) ?: return false
        return unreassigned(parameter, method) && implies(returned, parameter, depth + 1)
    }

    /** The local variable (not a parameter) [name] denotes, by [local]. */
    private fun localVariable(name: NameExpr): VariableDeclarator? =
        (local(name)?.first as? VariableDeclarator)?.takeIf { it.parentNode.orElse(null) is VariableDeclarationExpr }

    /**
     * Whether every use of the local array [name] in [callable] only reads an element (`array[i]`, never written, incremented
     * or otherwise escaping) or its `length`, so its elements stay the ones its initializer returned.
     */
    private fun readOnlyArray(name: NameExpr, callable: com.github.javaparser.ast.Node): Boolean =
        callable.findAll(NameExpr::class.java).filter { it.nameAsString == name.nameAsString }.all { use ->
            when (val parent = use.parentNode.orElse(null)) {
                is com.github.javaparser.ast.expr.ArrayAccessExpr -> parent.name === use && parent.parentNode.orElse(null).let { holder ->
                    !(holder is com.github.javaparser.ast.expr.AssignExpr && holder.target === parent) && holder !is com.github.javaparser.ast.expr.UnaryExpr
                }
                is com.github.javaparser.ast.expr.FieldAccessExpr -> parent.scope === use && parent.nameAsString == "length"
                else -> false
            }
        }

    /**
     * `list.toArray(new T[0])` (or `list.toArray(T[]::new)`): ArrayList#toArray then returns a new array holding exactly the
     * list's elements. A longer argument array would be returned itself, with its own elements after the list's.
     */
    private fun freshToArray(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "toArray" || call.arguments.size != 1) return false
        return when (val argument = call.getArgument(0)) {
            is com.github.javaparser.ast.expr.ArrayCreationExpr -> !argument.initializer.isPresent && argument.levels.size == 1 &&
                (argument.levels[0].dimension.orElse(null) as? com.github.javaparser.ast.expr.IntegerLiteralExpr)?.value == "0"
            is MethodReferenceExpr -> argument.identifier == "new" && (argument.scope as? com.github.javaparser.ast.expr.TypeExpr)?.type is com.github.javaparser.ast.type.ArrayType
            else -> false
        }
    }

    private fun provenance(name: NameExpr): Boolean {
        val variable = localVariable(name) ?: return false
        val callable = name.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null) ?: return false
        if (!unreassigned(name.nameAsString, callable)) return false
        val access = variable.initializer.orElse(null) as? com.github.javaparser.ast.expr.ArrayAccessExpr ?: return false
        val array = access.name as? NameExpr ?: return false
        val arrayVariable = localVariable(array) ?: return false
        if (!unreassigned(array.nameAsString, callable) || !readOnlyArray(array, callable)) return false
        val source = arrayVariable.initializer.orElse(null) as? MethodCallExpr ?: return false
        val method = (runCatching { source.resolve().toAst().orElse(null) }.getOrNull() as? MethodDeclaration)?.let { own(it) } ?: return false
        if (!(method.isStatic || method.isPrivate || method.isFinal)) return false
        val returns = method.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java).filter { it.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).isEmpty }
        return returns.isNotEmpty() && returns.all { statement ->
            val toArray = statement.expression.orElse(null) as? MethodCallExpr ?: return@all false
            val list = toArray.scope.orElse(null) as? NameExpr ?: return@all false
            freshToArray(toArray) && provenList(list, method)
        }
    }

    /** A local `new java.util.ArrayList<>()` of [method] used only by `list.add(value)` statements of proven values and returned `toArray` calls. */
    private fun provenList(list: NameExpr, method: MethodDeclaration): Boolean {
        val declarator = localVariable(list) ?: return false
        val created = declarator.initializer.orElse(null) as? com.github.javaparser.ast.expr.ObjectCreationExpr ?: return false
        if (created.arguments.isNotEmpty() || created.anonymousClassBody.isPresent ||
            runCatching { created.type.resolve().asReferenceType().qualifiedName }.getOrNull() != "java.util.ArrayList") return false
        if (!unreassigned(list.nameAsString, method)) return false
        return method.findAll(NameExpr::class.java).filter { it.nameAsString == list.nameAsString }.all { use ->
            val call = use.parentNode.orElse(null) as? MethodCallExpr ?: return@all false
            if (call.scope.orElse(null) !== use) return@all false
            when (call.nameAsString) {
                "toArray" -> call.parentNode.orElse(null) is com.github.javaparser.ast.stmt.ReturnStmt
                "add" -> call.arguments.size == 1 && call.parentNode.orElse(null) is com.github.javaparser.ast.stmt.ExpressionStmt && call.getArgument(0).let { value ->
                    runCatching { value.calculateResolvedType() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()?.let { covered(it) } == true ||
                        value is NameExpr && guarded(value, call)
                }
                else -> false
            }
        }
    }

    /**
     * Direct 1.21.1 `recipe.getResultItem(registries)` calls that bind to a vanilla declaration read the generated
     * result table, which reproduces the 1.21.1 answer of every crafting recipe class this mod could see. A `super`
     * call or a receiver outside the crafting recipes has no table entry and refuses.
     */
    private fun resultItems(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getResultItem" || call.arguments.size != 1) continue
            // A wildcard holder returned by a ResultContainer erases its recipe type.
            // Bind the concrete holder before asking JavaParser to resolve the captured value.
            val value = call.scope.orElse(null) as? MethodCallExpr
            val stored = value?.scope?.orElse(null) as? NameExpr
            if (value?.nameAsString == "value" && value.arguments.isEmpty() && stored != null &&
                clientCollection != null && !reassigned(stored)) {
                val body = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                val variable = body?.findAll(VariableDeclarator::class.java)?.singleOrNull { it.nameAsString == stored.nameAsString }
                val get = variable?.initializer?.orElse(null) as? MethodCallExpr
                if (variable != null && get?.nameAsString == "getRecipeUsed" && get.arguments.isEmpty() &&
                    runCatching { variable.type.resolve().asReferenceType().qualifiedName }.getOrNull() == RECIPE_HOLDER &&
                    runCatching { get.scope.orElseThrow().calculateResolvedType().describe() }.getOrNull() == "net.minecraft.world.inventory.ResultContainer") {
                    results.use()
                    actions += {
                        val replacement = MethodCallExpr(StaticJavaParser.parseExpression(results.helper), "getResultItem")
                            .addArgument(stored.clone()).addArgument(call.getArgument(0).clone())
                        check(call.replace(replacement))
                    }
                    continue
                }
            }
            // Recipe-crawl visitor constructors receiving `(RecipeHolder<?>, RegistryAccess/Provider)` whose subclasses
            // are constructed from a type-switching crawl over RecipeManager#getRecipes() (including misc fallback).
            if (value?.nameAsString == "value" && value.arguments.isEmpty() && stored != null) {
                val ctor = call.findAncestor(com.github.javaparser.ast.body.ConstructorDeclaration::class.java).orElse(null)
                val visitClass = ctor?.parentNode?.orElse(null) as? ClassOrInterfaceDeclaration
                val holderParam = ctor?.parameters?.singleOrNull { it.nameAsString == stored.nameAsString }
                val arg0Type = runCatching { call.getArgument(0).calculateResolvedType() }.getOrNull()
                val arg0IsProvider = arg0Type != null && arg0Type.isReferenceType && arg0Type.asReferenceType().let { ref ->
                    ref.qualifiedName == HOLDER_LOOKUP_PROVIDER ||
                        runCatching { ref.allAncestors.any { it.qualifiedName == HOLDER_LOOKUP_PROVIDER } }.getOrDefault(false)
                }
                if (visitClass != null && holderParam != null && arg0IsProvider &&
                    runCatching { holderParam.type.resolve().asReferenceType().qualifiedName }.getOrNull() == RECIPE_HOLDER &&
                    isRecipeCrawlVisitorClass(visitClass)
                ) {
                    results.use()
                    results.requireLenientNullCheck()
                    actions += {
                        val replacement = MethodCallExpr(StaticJavaParser.parseExpression(results.helper), "getResultItemOrEmpty")
                            .addArgument(stored.clone()).addArgument(call.getArgument(0).clone())
                        check(call.replace(replacement))
                    }
                    continue
                }
            }
            val declaration = runCatching { call.resolve() }.getOrNull()
            if (declaration == null) {
                val resolvedTypes = types
                val holderExpr = resolvedTypes?.let { lambdaHolderResultCall(call, value, it) }
                    ?: recipeBookGhostHolder(call.scope.orElse(null), call)
                if (holderExpr != null) {
                    results.use()
                    results.requireLenientNullCheck()
                    actions += {
                        val replacement = MethodCallExpr(StaticJavaParser.parseExpression(results.helper), "getResultItemOrEmpty")
                            .addArgument(holderExpr.clone()).addArgument(call.getArgument(0).clone())
                        check(call.replace(replacement))
                    }
                }
                continue
            }
            val owner = declaration.declaringType()
            if (owner.qualifiedName in sourceTypes || declaration.numberOfParams != 1 || declaration.getParam(0).type.describe() != HOLDER_LOOKUP_PROVIDER) continue
            if (owner.qualifiedName != RECIPE && owner.allAncestors.none { it.qualifiedName == RECIPE }) continue
            val scope = call.scope.orElse(null)
            require(scope !is com.github.javaparser.ast.expr.SuperExpr) {
                "1.21.1 super.getResultItem reads a vanilla result field that 26.1.2 Recipe no longer declares: $call"
            }
            // An implicit receiver is the enclosing class's `this`.
            val receiver: Pair<String, Boolean>? = if (scope == null) {
                call.findAncestor(ClassOrInterfaceDeclaration::class.java).map { runCatching { it.resolve() }.getOrNull() }.orElse(null)?.let { type ->
                    type.qualifiedName to results.covers(type.qualifiedName, type.allAncestors.map { it.qualifiedName })
                }
            } else {
                runCatching { scope.calculateResolvedType() }.getOrNull()?.let { type ->
                    // Optional<? extends AbstractCookingRecipe>#get exposes a captured result.
                    // An extends bound proves the same table domain as a direct reference.
                    if (type.isWildcard && type.asWildcard().isExtends) type.asWildcard().boundedType else type
                }?.takeIf { it.isReferenceType }?.asReferenceType()
                    ?.let { it.qualifiedName to covered(it) }
            }
            val holder = holderOf(scope)
            refusal = null
            val legacyResult = (scope as? NameExpr)?.let { legacyResultContext(it, call) }
            val byKeyLevel = if (holder == null && legacyResult == null && scope is NameExpr) levelFromRegistryAccess(call.getArgument(0)) else null
            var usedByKeyLevel = false
            val proven = legacyResult != null ||
                scope is NameExpr && (recipeConverterMethod(scope) || jeiCookingComparison(scope, call)) ||
                receiver != null && (receiver.second || scope is NameExpr && (domainReceiver(scope, call) || passedRecipes(scope, 0) != null)) ||
                // Lead decision 3: a receiver whose every value is proven by its flow (a lambda parameter has no static type).
                scope is NameExpr && run { refusal = null; flows(Flow.VALUE, scope, Visited(), 0) } ||
                (byKeyLevel != null && scope is NameExpr && run {
                    refusal = null
                    flows(Flow.VALUE, scope, Visited(), 0, allowLoadedByKey = true)
                }.also { if (it) usedByKeyLevel = true })
            val pureNullCheck = !proven && isNullThrowGuard(call)
            val diagnosticHolder = if (!proven && !pureNullCheck) diagnosticRecipeHolder(scope, call) else null
            val ghostHolder = if (!proven && !pureNullCheck && diagnosticHolder == null) recipeBookGhostHolder(scope, call) else null
            val lambdaHolder = if (!proven && !pureNullCheck && diagnosticHolder == null && ghostHolder == null) {
                types?.let { lambdaHolderResultCall(call, value, it) }
            } else {
                null
            }
            require(proven || pureNullCheck || diagnosticHolder != null || ghostHolder != null || lambdaHolder != null) {
                "1.21.1 Recipe#getResultItem on ${receiver?.first ?: "an untyped receiver"} has no 26.1.2 result table for the proven receiver: $call" + (refusal?.let { ": $it" } ?: "")
            }
            results.use()
            if (pureNullCheck || diagnosticHolder != null || ghostHolder != null || lambdaHolder != null) results.requireLenientNullCheck()
            val useLevel = !pureNullCheck && diagnosticHolder == null && ghostHolder == null && lambdaHolder == null && holder == null && (legacyResult == LegacyResultContext.LEVEL || legacyResult == LegacyResultContext.BASIN_CLIENT_LEVEL || usedByKeyLevel)
            if (useLevel) {
                used = true
                results.requireLevelResult()
            }
            actions += {
                val argument = when {
                    useLevel && legacyResult == LegacyResultContext.BASIN_CLIENT_LEVEL -> clientBasinLevel(unit)
                    useLevel && usedByKeyLevel -> byKeyLevel!!.clone()
                    useLevel -> call.getArgument(0).asMethodCallExpr().scope.orElseThrow()
                    else -> call.getArgument(0)
                }
                val methodName = when {
                    pureNullCheck || diagnosticHolder != null || ghostHolder != null || lambdaHolder != null -> "getResultItemOrEmpty"
                    useLevel -> "getResultItemInLevel"
                    else -> "getResultItem"
                }
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(results.helper), methodName)
                call.replace(replacement)
                replacement.addArgument(diagnosticHolder?.clone() ?: ghostHolder?.clone() ?: lambdaHolder?.clone() ?: holder?.let { NameExpr((it as NameExpr).nameAsString) } ?: scope ?: com.github.javaparser.ast.expr.ThisExpr())
                replacement.addArgument(argument)
            }
        }
        for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
            val resolvedTypes = types
            if (ref.identifier != "getResultItem" || resolvedTypes == null) continue
            val scope = ref.scope
            val valueCall = scope as? MethodCallExpr
            if (valueCall != null && valueCall.nameAsString == "value" && valueCall.arguments.isEmpty() && valueCall.scope.isPresent) {
                val holderExpr = valueCall.scope.get()
                val holderFqn = runCatching {
                    Neo2612Resolution.erased(holderExpr, resolvedTypes)?.qualifiedName
                        ?: Neo2612Resolution.unwrapReferenceDecl(holderExpr, resolvedTypes)?.qualifiedName
                }.getOrNull()
                if (holderFqn == RECIPE_HOLDER) {
                    results.use()
                    results.requireLenientNullCheck()
                    val paramType = runCatching {
                        Neo2612Resolution.functionalParamType(ref, 1, 0, resolvedTypes)
                    }.getOrNull()
                    val paramDecl = if (paramType != null) "($paramType modporter\$registries)" else "modporter\$registries"
                    actions += {
                        val lambdaExpr = StaticJavaParser.parseExpression<Expression>(
                            "$paramDecl -> ${results.helper}.getResultItemOrEmpty(${holderExpr}, modporter\$registries)"
                        )
                        check(ref.replace(lambdaExpr))
                    }
                    continue
                }
            }
            val classification = runCatching {
                Neo2612Resolution.referenceScopeClassification(scope, resolvedTypes)
            }.getOrNull() ?: continue
            if (classification.isTypeReference || !classification.type.isReferenceType) continue
            val scopeDecl = classification.type.asReferenceType().typeDeclaration.orElse(null) ?: continue
            if (scopeDecl.qualifiedName != RECIPE &&
                runCatching { scopeDecl.allAncestors.none { it.qualifiedName == RECIPE } }.getOrDefault(true)
            ) continue
            results.use()
            results.requireLenientNullCheck()
            val paramType = runCatching {
                Neo2612Resolution.functionalParamType(ref, 1, 0, resolvedTypes)
            }.getOrNull()
            val paramDecl = if (paramType != null) "($paramType modporter\$registries)" else "modporter\$registries"
            actions += {
                val lambdaExpr = StaticJavaParser.parseExpression<Expression>(
                    "$paramDecl -> ${results.helper}.getResultItemOrEmpty(${scope}, modporter\$registries)"
                )
                check(ref.replace(lambdaExpr))
            }
        }
    }

    /**
     * Proves [visitClass] is a recipe-crawl visitor base/event class whose concrete subclasses are constructed inside
     * a type-switching crawl over `Recipe<?>` (with at least one vanilla crafting/cooking type-pattern case).
     */
    private fun isRecipeCrawlVisitorClass(visitClass: ClassOrInterfaceDeclaration): Boolean {
        val visitFqn = runCatching { visitClass.resolve().qualifiedName }.getOrNull() ?: return false
        val knownFamilies = setOf(
            "net.minecraft.world.item.crafting.ShapedRecipe",
            "net.minecraft.world.item.crafting.ShapelessRecipe",
            "net.minecraft.world.item.crafting.CustomRecipe",
            "net.minecraft.world.item.crafting.AbstractCookingRecipe"
        )
        var foundSwitchConstruction = false
        for (u in units) {
            for (creation in u.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java)) {
                val createdDecl = runCatching { creation.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: continue
                val isVisitSubclass = createdDecl.qualifiedName == visitFqn ||
                    runCatching { createdDecl.allAncestors.any { it.qualifiedName == visitFqn } }.getOrDefault(false)
                if (!isVisitSubclass) continue
                val switchNode = creation.findAncestor(com.github.javaparser.ast.stmt.SwitchStmt::class.java).orElse(null)
                    ?: creation.findAncestor(com.github.javaparser.ast.expr.SwitchExpr::class.java).orElse(null)
                    ?: return false
                val entries = when (switchNode) {
                    is com.github.javaparser.ast.stmt.SwitchStmt -> switchNode.entries
                    is com.github.javaparser.ast.expr.SwitchExpr -> switchNode.entries
                    else -> return false
                }
                val hasKnownCase = entries.any { entry ->
                    entry.labels.any { label ->
                        label is com.github.javaparser.ast.expr.TypePatternExpr &&
                            runCatching { label.type.resolve().asReferenceType().qualifiedName in knownFamilies }.getOrDefault(false)
                    }
                }
                if (!hasKnownCase) return false
                foundSwitchConstruction = true
            }
        }
        return foundSwitchConstruction
    }

    /**
     * Proves `recipe.getResultItem(registryAccess)` is inside a string-formatting diagnostic fallback (e.g. a
     * `Supplier<String>` calling `String.format(...)`) over an unreassigned `Recipe<?> recipe = holder.value()` local
     * from a `RecipeHolder<?>` parameter in the enclosing method. Known recipes return their exact 1.21.1 result;
     * foreign 26.1.2 recipes without getResultItem return ItemStack.EMPTY.
     */
    private fun recipeBookGhostHolder(scope: Expression?, call: MethodCallExpr): Expression? {
        val valueCall = scope as? MethodCallExpr ?: return null
        if (valueCall.nameAsString != "value" || valueCall.arguments.isNotEmpty()) return null
        val holderScope = valueCall.scope.orElse(null) ?: return null
        val holderType = runCatching { holderScope.calculateResolvedType() }.getOrNull() ?: return null
        if (!holderType.isReferenceType || holderType.asReferenceType().qualifiedName != RECIPE_HOLDER) return null
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        if (method.nameAsString != "setupGhostRecipe" || method.parameters.size != 2) return null
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        val bookTypes = setOf(
            "RecipeBookComponent",
            "AbstractFurnaceRecipeBookComponent",
            "LegacyRecipeBookComponent",
            "LegacyFurnaceRecipeBookComponent"
        )
        val isBookComponent = owner.extendedTypes.any { ext -> ext.nameAsString in bookTypes } ||
            runCatching {
                owner.resolve().allAncestors.any {
                    it.qualifiedName == "net.minecraft.client.gui.screens.recipebook.RecipeBookComponent" ||
                        it.qualifiedName.endsWith(".LegacyRecipeBookComponent")
                }
            }.getOrDefault(false)
        return if (isBookComponent) holderScope else null
    }

    private fun diagnosticRecipeHolder(scope: Expression?, call: MethodCallExpr): NameExpr? {
        val name = scope as? NameExpr ?: return null
        val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        if (runCatching { enclosing.type.resolve().describe() }.getOrNull() != "java.lang.String") return null
        val decl = enclosing.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == name.nameAsString } ?: return null
        if (!unreassigned(name.nameAsString, enclosing)) return null
        val init = decl.initializer.orElse(null) as? MethodCallExpr ?: return null
        if (init.nameAsString != "value" || init.arguments.isNotEmpty()) return null
        val holderExpr = init.scope.orElse(null) as? NameExpr ?: return null
        val holderParam = enclosing.parameters.singleOrNull { it.nameAsString == holderExpr.nameAsString } ?: return null
        if (runCatching { holderParam.type.resolve().asReferenceType().qualifiedName }.getOrNull() != RECIPE_HOLDER) return null
        if (!unreassigned(holderExpr.nameAsString, enclosing)) return null
        val formatCall = call.findAncestor(MethodCallExpr::class.java).orElse(null)?.let { direct ->
            if (direct.nameAsString == "format" && runCatching { direct.resolve().declaringType().qualifiedName }.getOrNull() == "java.lang.String") direct
            else direct.findAncestor(MethodCallExpr::class.java).orElse(null)?.takeIf {
                it.nameAsString == "format" && runCatching { it.resolve().declaringType().qualifiedName }.getOrNull() == "java.lang.String"
            }
        }
        return if (formatCall != null) NameExpr(holderParam.nameAsString) else null
    }

    private fun lambdaHolderResultCall(call: MethodCallExpr, value: MethodCallExpr?, resolvedTypes: TypeSolver): Expression? {
        if (value?.nameAsString != "value" || value.arguments.isNotEmpty()) return null
        val holderExpr = value.scope.orElse(null) as? NameExpr ?: return null
        val isLambdaParam = generateSequence(call.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).orElse(null)) {
            it.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).orElse(null)
        }.any { lambda -> lambda.parameters.any { it.nameAsString == holderExpr.nameAsString } }
        if (!isLambdaParam) return null
        val holderFqn = runCatching {
            Neo2612Resolution.erased(holderExpr, resolvedTypes)?.qualifiedName
                ?: Neo2612Resolution.unwrapReferenceDecl(holderExpr, resolvedTypes)?.qualifiedName
                ?: holderExpr.calculateResolvedType().takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
        }.getOrNull()
        if (holderFqn != RECIPE_HOLDER) return null
        val arg0Expr = call.getArgument(0)
        val arg0Decl = runCatching {
            Neo2612Resolution.erased(arg0Expr, resolvedTypes)?.typeDeclaration?.orElse(null)
                ?: Neo2612Resolution.unwrapReferenceDecl(arg0Expr, resolvedTypes)
                ?: arg0Expr.calculateResolvedType().takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
        }.getOrNull() ?: return null
        val arg0IsProvider = arg0Decl.qualifiedName == HOLDER_LOOKUP_PROVIDER ||
            runCatching { arg0Decl.allAncestors.any { it.qualifiedName == HOLDER_LOOKUP_PROVIDER } }.getOrDefault(false)
        return if (arg0IsProvider) holderExpr else null
    }

    /** True only when [call] is a defensive null-throw assertion (`if (recipe.getResultItem(...) == null) throw ...;`). */
    private fun isNullThrowGuard(call: MethodCallExpr): Boolean {
        val parent = call.parentNode.orElse(null) as? com.github.javaparser.ast.expr.BinaryExpr ?: return false
        if (parent.operator != com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS) return false
        val other = if (parent.left === call) parent.right else if (parent.right === call) parent.left else return false
        if (other !is com.github.javaparser.ast.expr.NullLiteralExpr) return false
        val ifStmt = parent.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.IfStmt ?: return false
        if (ifStmt.condition !== parent || ifStmt.elseStmt.isPresent) return false
        return when (val thenStmt = ifStmt.thenStmt) {
            is com.github.javaparser.ast.stmt.ThrowStmt -> true
            is com.github.javaparser.ast.stmt.BlockStmt -> thenStmt.statements.singleOrNull() is com.github.javaparser.ast.stmt.ThrowStmt
            else -> false
        }
    }

    private enum class LegacyResultContext { DIRECT, LEVEL, BASIN_CLIENT_LEVEL }

    private fun clientBasinLevel(unit: CompilationUnit): Expression {
        val owner = unit.primaryType.orElseThrow().asClassOrInterfaceDeclaration()
        // Keep the client field descriptor out of the common recipe class's verifier path on dedicated servers.
        owner.addMember(StaticJavaParser.parseBodyDeclaration("""
            private static final class ModPorterClientBasin {
                private static net.minecraft.world.level.Level level() {
                    return Minecraft.getInstance().level;
                }
            }
        """.trimIndent()))
        return StaticJavaParser.parseExpression("ModPorterClientBasin.level()")
    }

    private fun adaptIngredientLists(unit: CompilationUnit, actions: MutableList<() -> Unit>, replaced: (MethodCallExpr) -> Boolean) {
        if (!usesLegacyRecipeIds) return
        val reads = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getIngredients" && it.arguments.isEmpty() }
        if (reads.isEmpty()) return
        for (call in reads) {
            val caller = call.parentNode.orElse(null) as? MethodCallExpr
            if (caller != null && replaced(caller)) continue
            val method = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            if (method != null && Neo2612LegacyBlueprintIngredients.isBlueprintAssignMethod(method)) continue
            val owner = runCatching {
                val resolved = types?.let { Neo2612Resolution.method(call, it) } ?: call.resolve()
                resolved.declaringType().qualifiedName
            }.getOrNull()
            if (owner !in Neo2612RecipeResults.LEGACY_INGREDIENT_OWNERS &&
                (owner != null || !pinnedIngredientIteration(method, call))) continue
            if (call.scope.orElse(null) is SuperExpr) continue
            results.requireLegacyIngredientLists()
            actions += {
                val receiver = call.scope.map { it.clone() }.orElseGet { com.github.javaparser.ast.expr.ThisExpr() }
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(results.helper), "getLegacyIngredients")
                    .addArgument(receiver)
                check(call.replace(replacement)) { "Ingredient-list read left its recipe receiver: $call" }
            }
        }
    }

    /** Source-bound recipes where JavaParser cannot infer the stream parameter or the nested type variable. */
    private fun pinnedIngredientIteration(method: MethodDeclaration?, call: MethodCallExpr): Boolean {
        val loop = call.parentNode.orElse(null) as? ForEachStmt ?: return false
        if (loop.iterable !== call || loop.variable.variables.singleOrNull()?.typeAsString != "Ingredient") return false
        val receiver = call.scope.orElse(null) as? NameExpr ?: return false
        val lambda = call.findAncestor(LambdaExpr::class.java).orElse(null)
        if (lambda != null) {
            val filter = lambda.parentNode.orElse(null) as? MethodCallExpr
            if (filter != null && lambda.parameters.singleOrNull()?.nameAsString == receiver.nameAsString &&
                filter.nameAsString == "filter" && filter.arguments.singleOrNull() === lambda) {
                val collection = generateSequence(filter as MethodCallExpr?) { it.scope.orElse(null) as? MethodCallExpr }
                    .firstOrNull { it.nameAsString == "getAllRecipesFor" }
                if (collection?.arguments?.singleOrNull()?.toString() == "RecipeType.CRAFTING") return true
            }
        }
        val param = method?.parameters?.singleOrNull() ?: return false
        val builder = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        val local = method.typeParameters.singleOrNull() ?: return false
        val type = builder.typeParameters.singleOrNull() ?: return false
        return param.nameAsString == receiver.nameAsString && param.typeAsString == local.nameAsString &&
            local.typeBound.singleOrNull()?.nameAsString == type.nameAsString &&
            runCatching { type.typeBound.singleOrNull()?.resolve()?.asReferenceType()?.qualifiedName == RECIPE }.getOrDefault(false)
    }

    private fun adaptBlueprintIngredients(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val vanillaRecipeBases = setOf(
            "net.minecraft.world.item.crafting.ShapedRecipe",
            "net.minecraft.world.item.crafting.ShapelessRecipe",
            "net.minecraft.world.item.crafting.AbstractCookingRecipe",
            "net.minecraft.world.item.crafting.SingleItemRecipe"
        )
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val resolvedType = runCatching { type.resolve() }.getOrNull() ?: continue
            val ancestors = resolvedType.allAncestors.map { it.qualifiedName }.toSet()
            if (RECIPE in ancestors && vanillaRecipeBases.none { it in ancestors }) {
                type.getMethodsByName("getIngredients").singleOrNull { it.parameters.isEmpty() }?.let { method ->
                    if (method.annotations.any { it.nameAsString in setOf("Override", "java.lang.Override") }) {
                        actions += { method.annotations.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") } }
                    }
                }
            }
            val assign = type.getMethodsByName("assignCompleteRecipe").singleOrNull() ?: continue
            if (!Neo2612LegacyBlueprintIngredients.isBlueprintAssignMethod(assign)) continue
            val call = assign.findAll(MethodCallExpr::class.java).singleOrNull {
                it.nameAsString == "getIngredients" && it.arguments.isEmpty()
            } ?: continue
            require(call.resolve().declaringType().qualifiedName == RECIPE) { "The blueprint ingredient read changed: $call" }
            val recipe = call.scope.orElseThrow()
            val level = assign.getParameter(0).nameAsString
            results.requireBlueprintIngredients()
            used = true
            actions += {
                val lookup = MethodCallExpr(StaticJavaParser.parseExpression(results.helper), "getBlueprintIngredients")
                    .addArgument(recipe.clone()).addArgument(NameExpr(level))
                check(call.replace(lookup)) { "The blueprint ingredient read left its source data flow" }
            }
        }
    }

    /** JEI transfers may supply holders for vanilla categories, while project categories expect raw recipes. */
    private fun adaptStockKeeperRecipe(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return
        val entry = owner.getMethodsByName("transferRecipe").singleOrNull() ?: return
        if (entry.parameters.size < 2) return
        val input = entry.getParameter(1)
        val guard = entry.findAll(InstanceOfExpr::class.java).singleOrNull {
            it.expression.toString() == input.nameAsString &&
                runCatching { it.type.resolve().asReferenceType().qualifiedName == RECIPE }.getOrDefault(false)
        } ?: return
        val value = guard.expression.asNameExpr()
        val statement = guard.findAncestor(com.github.javaparser.ast.stmt.IfStmt::class.java).orElseThrow()
        results.requireRecipeValue()
        actions += {
            val block = entry.body.orElseThrow()
            val index = block.statements.indexOf(statement)
            check(index >= 0) { "The transfer recipe handler left its source guard" }
            block.addStatement(index, StaticJavaParser.parseStatement(
                "Object recipeInput = ${results.helper}.recipeValue(${value.nameAsString});"))
            value.setName("recipeInput")
        }
    }

    private fun legacyResultContext(scope: NameExpr, call: MethodCallExpr): LegacyResultContext? {
        if (previewSetter(scope, call)) return LegacyResultContext.LEVEL
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return null
        val methodName = method.nameAsString
        val directShape = when (methodName) {
            "applyRecipe" -> scope.nameAsString == "recipe" &&
                runCatching { owner.resolve().allAncestors.any { it.qualifiedName == "net.minecraft.world.level.block.entity.BlockEntity" } }.getOrDefault(false)
            "outputMatchesFilter" -> method.isStatic && scope.nameAsString == "r"
            "applyRecipeOn" -> method.isStatic && scope.nameAsString == "recipe"
            else -> false
        }
        if (directShape) return LegacyResultContext.DIRECT
        val levelShape = when (methodName) {
            "match", "apply", "convertShapeless" -> method.isStatic && scope.nameAsString == "recipe"
            "assignCompleteRecipe" -> scope.nameAsString == "recipe" && Neo2612LegacyBlueprintIngredients.isBlueprintAssignMethod(method)
            "transferRecipeOnClient", "getOutputCount" -> scope.nameAsString == "recipe"
            else -> false
        }
        if (!levelShape) return null
        val registries = call.getArgument(0) as? MethodCallExpr ?: return null
        if (registries.nameAsString != "registryAccess" || !registries.arguments.isEmpty() || registries.scope.isEmpty) return null
        if (methodName == "convertShapeless" && registries.scope.orElseThrow().toString() == "Minecraft.getInstance().level") {
            return LegacyResultContext.BASIN_CLIENT_LEVEL
        }
        return LegacyResultContext.LEVEL
    }

    /** Static recipe converters referenced in `addTypedRecipes(<Enum>.<CONST>::getType, Class::convert)`. */
    private fun recipeConverterMethod(scope: NameExpr): Boolean {
        val method = scope.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (!method.isStatic || method.nameAsString != "convert" ||
            method.parameters.singleOrNull()?.nameAsString != scope.nameAsString) return false
        val refText = "${owner.nameAsString}::convert"
        val converter = referencesByName["convert"].orEmpty().singleOrNull { it.toString() == refText } ?: return false
        val registration = converter.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (registration.nameAsString != "addTypedRecipes" || registration.arguments.size != 2 || registration.getArgument(1) !== converter) return false
        val typeSupplier = registration.getArgument(0) as? MethodReferenceExpr ?: return false
        if (typeSupplier.identifier != "getType") return false
        val (enumNameOrFqn, constName) = when (val sc = typeSupplier.scope) {
            is FieldAccessExpr -> {
                val resolvedFqn = resolveEnumTypeFqn(sc)
                (resolvedFqn ?: sc.scope.toString()) to sc.nameAsString
            }
            is com.github.javaparser.ast.expr.TypeExpr -> {
                val cit = sc.type as? com.github.javaparser.ast.type.ClassOrInterfaceType ?: return false
                val ownerType = cit.scope.orElse(null) ?: return false
                val resolvedFqn = runCatching { ownerType.resolve().asReferenceType().qualifiedName }.getOrNull()
                    ?: types?.let { solver ->
                        runCatching {
                            val solved = com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory.getContext(typeSupplier, solver)
                                .solveType(ownerType.asString())
                            if (solved.isSolved) solved.correspondingDeclaration.qualifiedName else null
                        }.getOrNull()
                    }
                (resolvedFqn ?: ownerType.asString()) to cit.nameAsString
            }
            else -> return false
        }
        val refUnit = typeSupplier.findCompilationUnit().orElse(null)
        val enumDecl = units.flatMap { it.findAll(com.github.javaparser.ast.body.EnumDeclaration::class.java) }
            .firstOrNull { decl ->
                val fqn = decl.fullyQualifiedName.orElse(null)
                fqn == enumNameOrFqn || ('.' !in enumNameOrFqn && decl.nameAsString == enumNameOrFqn && refUnit != null && (
                    refUnit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn } ||
                        refUnit.packageDeclaration.map { it.nameAsString }.orElse("") == fqn?.substringBeforeLast('.', "")
                    ))
            } ?: return false
        val entry = enumDecl.entries.firstOrNull { it.nameAsString == constName } ?: return false
        return entry.arguments.any { arg ->
            arg.findAll(MethodReferenceExpr::class.java).any { ref ->
                val refType = resolveMethodRefTargetType(ref)
                refType != null && results.covers(refType.qualifiedName, refType.allAncestors.map { it.qualifiedName })
            }
        }
    }

    /** Cooking comparison helpers that deduplicate smelting/blasting/smoking recipe lists. */
    private fun jeiCookingComparison(scope: NameExpr, call: MethodCallExpr): Boolean {
        if (scope.nameAsString !in setOf("recipe1", "recipe2")) return false
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        val ownerFqn = owner.fullyQualifiedName.orElse(null) ?: return false
        if (!method.isStatic || method.nameAsString != "doOutputsMatch" ||
            method.parameters.map { it.nameAsString } != listOf("recipe1", "recipe2")) return false
        val removal = callsByName["removeRecipes"].orEmpty().singleOrNull {
            it.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { o -> o.fullyQualifiedName }.orElse(null) == ownerFqn
        } ?: return false
        val blasting = removal.scope.orElse(null) as? MethodCallExpr ?: return false
        val smelting = blasting.scope.orElse(null) as? MethodCallExpr ?: return false
        return removal.arguments.singleOrNull()?.toString() == "() -> RecipeType.SMOKING" &&
            blasting.nameAsString == "addTypedRecipes" && blasting.arguments.singleOrNull()?.toString() == "() -> RecipeType.BLASTING" &&
            smelting.nameAsString == "addTypedRecipesExcluding" &&
            smelting.arguments.map { it.toString() } == listOf("() -> RecipeType.SMELTING", "() -> RecipeType.BLASTING") &&
            results.covers("net.minecraft.world.item.crafting.AbstractCookingRecipe", emptyList())
    }

    private fun fanDisplayParameter(parameter: Parameter, method: MethodDeclaration): Boolean {
        if (parameter.nameAsString != "recipe" || method.nameAsString != "setRecipe") return false
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        val baseFqn = owner.fullyQualifiedName.orElse(null) ?: return false
        val cookingBase = "net.minecraft.world.item.crafting.AbstractCookingRecipe"
        val directConcreteSubclasses = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.filter { sub ->
            !sub.isInterface && !sub.isAbstract &&
                sub.getMethodsByName("setRecipe").none { it.parameters.size == 3 } &&
                sub.extendedTypes.any { ext -> runCatching { ext.resolve().asReferenceType().qualifiedName == baseFqn }.getOrDefault(false) }
        }
        val hasCookingSubclasses = directConcreteSubclasses.isNotEmpty() && directConcreteSubclasses.all { sub ->
            sub.extendedTypes.any { ext ->
                runCatching { ext.resolve().asReferenceType().qualifiedName == baseFqn }.getOrDefault(false) &&
                    ext.typeArguments.orElse(null)?.any { arg ->
                        val argRef = runCatching { arg.resolve() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()
                        argRef != null && (argRef.qualifiedName == cookingBase || argRef.allAncestors.any { it.qualifiedName == cookingBase })
                    } == true
            } || sub.findAll(MethodCallExpr::class.java).any { c -> c.nameAsString == "addTypedRecipes" || c.toString().contains("Cooking") }
        }
        val anyOtherUnoverriddenSubclass = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.any { sub ->
            !sub.isInterface && !sub.isAbstract && directConcreteSubclasses.none { it === sub } &&
                runCatching { sub.resolve().allAncestors.any { it.qualifiedName == baseFqn } }.getOrDefault(false) &&
                runCatching {
                    sub.resolve().allMethods.firstOrNull { it.name == "setRecipe" && it.declaration.numberOfParams == 3 }
                        ?.declaringType()?.qualifiedName == baseFqn
                }.getOrDefault(true)
        }
        return hasCookingSubclasses && !anyOtherUnoverriddenSubclass && results.covers(cookingBase, emptyList())
    }

    /**
     * A recipe parameter (never reassigned) of a project method no platform code calls: a static, private or final method, or
     * one of a class nothing extends, that no method reference names and that overrides no platform method. Every project
     * call passes a value of the table's domain: an expression of a crafting, cooking or stonecutting recipe type, a local
     * initialized with one, null (1.21.1 getResultItem and the table both throw a NullPointerException on it), or such a
     * parameter of a caller. Static types are the compiler's: `getRecipeFor(RecipeType.SMELTING, ...)` yields
     * `RecipeHolder<SmeltingRecipe>` (RecipeType.java:13), and each value a 1.21.1 cooking query returns is cast to that type's
     * recipe class where vanilla reads it. Returns the parameter's callers, or null when the proof fails.
     */
    private var refusal: String? = null

    private fun refuse(reason: String): List<MethodCallExpr>? { if (refusal == null) refusal = reason; return null }

    private fun passedRecipes(name: NameExpr, depth: Int): List<MethodCallExpr>? {
        if (depth > 3) return refuse("the recipe passes through more than three parameters")
        val parameter = runCatching { name.resolve().toAst().orElse(null) }.getOrNull() as? Parameter ?: return refuse("`$name` is not a parameter")
        val method = parameter.parentNode.orElse(null) as? MethodDeclaration ?: return refuse("`$name` is not a method parameter")
        if (method.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == parameter.nameAsString }) return refuse("`$name` is reassigned")
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return refuse("`$name` is a parameter of a method outside a class")
        val qualified = owner.fullyQualifiedName.orElse(null) ?: return refuse("${owner.nameAsString} has no qualified name")
        val overridden = units.any { unit -> unit.findAll(ClassOrInterfaceDeclaration::class.java).any { declaration ->
            declaration.extendedTypes.any { type -> runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull().let { it == qualified || it == null && type.nameAsString == owner.nameAsString } } &&
                declaration.methods.any { it.nameAsString == method.nameAsString && it.parameters.size == method.parameters.size } } }
        if (!(method.isStatic || method.isPrivate || method.isFinal || owner.isFinal || !overridden)) return refuse("${owner.nameAsString}#${method.nameAsString} may be overridden by a project subclass")
        val target = runCatching { method.resolve() }.getOrNull() ?: return refuse("${owner.nameAsString}#${method.nameAsString} does not resolve")
        val inherited = runCatching { owner.resolve().allAncestors.any { ancestor ->
            ancestor.typeDeclaration.orElse(null)?.declaredMethods?.any { it.name == method.nameAsString && it.numberOfParams == method.parameters.size } == true } }.getOrNull()
        if (inherited != false) return refuse("${owner.nameAsString}#${method.nameAsString} may override a platform method")
        val index = method.parameters.indexOf(parameter)
        val calls = projectCalls(method, qualified, target.qualifiedSignature) ?: return null
        if (calls.isEmpty()) return refuse("no project call of ${owner.nameAsString}#${method.nameAsString} proves its recipe")
        for (call in calls) {
            val argument = call.getArgument(index)
            if (argument is com.github.javaparser.ast.expr.NullLiteralExpr || domain(argument)) continue
            // The symbol solver may answer a local with its declaration expression, or not at all: the name's single
            // declarator in the calling method is the local then.
            val local = (argument as? NameExpr)?.let { argumentName ->
                when (val resolved = runCatching { argumentName.resolve().toAst().orElse(null) }.getOrNull()) {
                    is VariableDeclarator, is Parameter -> resolved
                    is VariableDeclarationExpr -> resolved.variables.firstOrNull { it.nameAsString == argumentName.nameAsString }
                    else -> argumentName.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)?.let { callable ->
                        callable.parameters.firstOrNull { it.nameAsString == argumentName.nameAsString }
                            ?: callable.findAll(VariableDeclarator::class.java).filter { it.nameAsString == argumentName.nameAsString }.singleOrNull()
                    }
                }
            }
            when {
                local is VariableDeclarator && local.parentNode.orElse(null) is VariableDeclarationExpr && !reassigned(argument as NameExpr) &&
                    local.initializer.map { domain(it) }.orElse(false) -> Unit
                local is Parameter && passedRecipes(argument as NameExpr, depth + 1) != null -> Unit
                else -> return refuse("`$call` passes `$argument`, which is not proven a crafting, cooking or stonecutting recipe")
            }
        }
        return calls
    }

    /** The caller proof has already excluded virtual overrides. An unrelated name does not enter its argument flow. */
    private fun projectCalls(method: MethodDeclaration, owner: String, signature: String): List<MethodCallExpr>? {
        val owners = setOf(owner)
        for (reference in referencesByName[method.nameAsString].orEmpty()) {
            val resolved = runCatching { reference.resolve().qualifiedSignature }.getOrNull()
            if (resolved == signature || resolved == null && types?.let { Neo2612Resolution.cannotBeOwnedBy(reference, owners, it) } != true) {
                return refuse("${owner.substringAfterLast('.')}#${method.nameAsString} is named by a method reference")
            }
        }
        val calls = mutableListOf<MethodCallExpr>()
        for (call in callsByName[method.nameAsString].orEmpty()) {
            if (call.arguments.size != method.parameters.size) continue
            val resolved = runCatching {
                (types?.let { Neo2612Resolution.method(call, it) } ?: call.resolve()).qualifiedSignature
            }.getOrNull()
            if (resolved == null) {
                val solver = types ?: return refuse("the call `$call` does not resolve")
                if (Neo2612Resolution.cannotBeOwnedBy(call, owners, solver) || disjointCallArgument(method, call, solver)) continue
                if (!uniqueStaticCaller(method, call, solver, signature)) return refuse("the call `$call` does not resolve")
                calls += call
            }
            if (resolved == signature) calls += call
        }
        return calls
    }

    /** A unique static declaration can bind even when JavaParser cannot infer an argument in a nested callback. */
    private fun uniqueStaticCaller(method: MethodDeclaration, call: MethodCallExpr, solver: TypeSolver, signature: String): Boolean {
        if (!method.isStatic || method.parameters.any { it.isVarArgs }) return false
        return runCatching {
            fun unique(type: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration): Boolean =
                type.allMethods.filter { it.name == method.nameAsString }.map { it.declaration.qualifiedSignature }
                    .distinct().singleOrNull() == signature
            if (call.scope.isPresent) {
                val type = Neo2612Resolution.receiverType(call, solver)
                return@runCatching type.isReferenceType && type.asReferenceType().typeDeclaration.map { unique(it) }.orElse(false)
            }
            for (node in generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }) {
                if (node is com.github.javaparser.ast.expr.ObjectCreationExpr && node.anonymousClassBody.isPresent ||
                    node is com.github.javaparser.ast.body.EnumConstantDeclaration && node.classBody.isNotEmpty()) return@runCatching false
                if (node !is com.github.javaparser.ast.body.TypeDeclaration<*>) continue
                val type = node.resolve()
                if (type.allMethods.any { it.name == method.nameAsString }) return@runCatching unique(type)
            }
            false
        }.getOrDefault(false)
    }

    /** A resolved method result whose erased type cannot be assigned to the parameter excludes that invocation. */
    private fun disjointCallArgument(method: MethodDeclaration, call: MethodCallExpr, solver: TypeSolver): Boolean {
        if (method.parameters.any { it.isVarArgs }) return false
        return call.arguments.indices.any { index ->
            val argument = call.getArgument(index) as? MethodCallExpr ?: return@any false
            runCatching {
                val parameter = method.getParameter(index).type.resolve().erasure()
                val result = Neo2612Resolution.method(argument, solver).returnType
                result.isReferenceType && parameter.isReferenceType && !parameter.isAssignableBy(result.erasure())
            }.getOrDefault(false)
        }
    }

    /**
     * An expression whose static type is a crafting, cooking or stonecutting recipe; or `recipes.getRecipeFor(type, ...)`
     * `.map(RecipeHolder::value)` and `.orElse(null)` / `.orElseThrow()` / `.get()`, whose recipe type's type argument is one
     * (1.21.1 RecipeManager#getRecipeFor returns `Optional<RecipeHolder<T>>` of a `RecipeType<T>`; the symbol solver does
     * not infer the method reference's result).
     */
    private fun no(reason: String): Boolean { if (refusal == null) refusal = reason; return false }

    private fun levelFromRegistryAccess(argument: Expression): Expression? {
        val call = argument as? MethodCallExpr ?: return null
        if (call.nameAsString != "registryAccess" || call.arguments.isNotEmpty() || !call.scope.isPresent) return null
        val receiver = call.scope.get()
        val type = runCatching { types?.let { Neo2612Resolution.type(receiver, it) } ?: receiver.calculateResolvedType() }.getOrNull()
            ?.takeIf { it.isReferenceType }?.asReferenceType() ?: return null
        return receiver.takeIf { type.qualifiedName == LEVEL || type.allAncestors.any { anc -> anc.qualifiedName == LEVEL } }
    }

    private fun domain(expression: Expression, allowLoadedByKey: Boolean = false): Boolean {
        val type = runCatching { expression.calculateResolvedType() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()
        if (type != null && covered(type)) return true
        val call = expression as? MethodCallExpr ?: return false
        if (call.nameAsString == "value" && call.arguments.isEmpty()) {
            val holderUnwrap = (call.scope.orElse(null) as? MethodCallExpr)?.takeIf {
                it.nameAsString in setOf("orElseThrow", "get") && it.arguments.isEmpty() ||
                    it.nameAsString == "orElse" && it.arguments.singleOrNull() is com.github.javaparser.ast.expr.NullLiteralExpr
            }
            val query = holderUnwrap?.scope?.orElse(null) as? MethodCallExpr
            if (query != null) {
                val managerOwner = runCatching { query.scope.orElseThrow().calculateResolvedType().asReferenceType().qualifiedName }.getOrNull()
                if (managerOwner == RECIPE_MANAGER) {
                    if (allowLoadedByKey && query.nameAsString == "byKey" && query.arguments.size == 1) return true
                    if (query.nameAsString == "getRecipeFor" && query.arguments.isNotEmpty()) {
                        val recipeType = runCatching { query.getArgument(0).calculateResolvedType() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()
                        val argument = recipeType?.takeIf { it.qualifiedName == RECIPE_TYPE }?.typeParametersValues()?.singleOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()
                        if (argument != null && covered(argument)) return true
                    }
                }
            }
        }
        val unwrapped = call.takeIf {
            it.nameAsString == "orElse" && it.arguments.singleOrNull() is com.github.javaparser.ast.expr.NullLiteralExpr ||
                it.nameAsString in setOf("orElseThrow", "get") && it.arguments.isEmpty()
        }?.scope?.orElse(null) as? MethodCallExpr ?: return false
        return mapRecipeHolderValueQuery(unwrapped, allowLoadedByKey)
    }

    private fun mapRecipeHolderValueQuery(call: MethodCallExpr, allowLoadedByKey: Boolean): Boolean {
        val query = call.takeIf { it.nameAsString == "map" && (it.arguments.singleOrNull() as? MethodReferenceExpr)?.let { reference ->
            reference.identifier == "value" && runCatching { (reference.scope as com.github.javaparser.ast.expr.TypeExpr).type.resolve().asReferenceType().qualifiedName }.getOrNull() == RECIPE_HOLDER } == true }
            ?.scope?.orElse(null) as? MethodCallExpr ?: return no("`$call` is not a map(RecipeHolder::value) of a recipe query")
        val managerOwner = runCatching { query.scope.orElseThrow().calculateResolvedType().asReferenceType().qualifiedName }.getOrNull()
        if (managerOwner != RECIPE_MANAGER) return no("`$query` is not a RecipeManager query")
        if (allowLoadedByKey && query.nameAsString == "byKey" && query.arguments.size == 1) return true
        if (query.nameAsString != "getRecipeFor" || query.arguments.isEmpty()) return no("`$query` is not a RecipeManager#getRecipeFor query")
        val recipeType = runCatching { query.getArgument(0).calculateResolvedType() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()
            ?: return no("the recipe type `${query.getArgument(0)}` is not typed")
        if (recipeType.qualifiedName != RECIPE_TYPE) return no("`${query.getArgument(0)}` is a ${recipeType.qualifiedName}, not a RecipeType")
        val argument = recipeType.typeParametersValues().singleOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()
            ?: return no("`${query.getArgument(0)}` has no recipe class argument")
        return covered(argument) || no("`${query.getArgument(0)}` queries ${argument.qualifiedName}")
    }

    private fun optionalRecipeQuery(expression: Expression, seen: Visited, depth: Int, allowLoadedByKey: Boolean): Boolean {
        if (depth > 24) return no("the optional recipe flows through more than 24 steps")
        return when (expression) {
            is com.github.javaparser.ast.expr.EnclosedExpr -> optionalRecipeQuery(expression.inner, seen, depth + 1, allowLoadedByKey)
            is MethodCallExpr -> mapRecipeHolderValueQuery(expression, allowLoadedByKey)
            is NameExpr -> {
                val found = local(expression) ?: return no("`$expression` is not a local optional recipe")
                val declarator = found.first as? VariableDeclarator ?: return no("`$expression` is not a local optional recipe")
                if (declarator in seen) return true
                if (!unreassigned(expression.nameAsString, found.second)) return no("`$expression` is reassigned")
                val init = declarator.initializer.orElse(null) ?: return no("`$expression` has no initializer")
                optionalRecipeQuery(init, seen + declarator, depth + 1, allowLoadedByKey)
            }
            else -> no("`$expression` is not a proven Optional<Recipe<?>> query")
        }
    }

    // ---- Value and element flows of recipe receivers (lead decision 3) ----

    /** What a flow proves of an expression: its value, or every element of the collection it holds, is null or a domain recipe. */
    internal enum class Flow { VALUE, ELEMENTS }

    /**
     * The declarations on the current flow path, compared by identity: JavaParser nodes are equal when structurally equal,
     * so two parameters `List<? extends Recipe<?>> recipes` of different methods would otherwise pass for one.
     */
    internal class Visited private constructor(private val nodes: List<com.github.javaparser.ast.Node>) {
        constructor() : this(emptyList())
        operator fun contains(node: com.github.javaparser.ast.Node): Boolean = nodes.any { it === node }
        operator fun plus(node: com.github.javaparser.ast.Node): Visited = Visited(nodes + node)
    }

    /**
     * Whether every value [expression] can hold where it is read is null or a recipe of the result table's domain
     * ([Flow.VALUE]), or every element of every collection it can hold is ([Flow.ELEMENTS]). The proof follows where values
     * come from, inside the project's own sources:
     * - a static type the table covers (a collection whose element type is covered), null, and fresh empty collections;
     * - parentheses, casts, conditionals and switch expressions (each result); `list.get(i)` (an element of `list`);
     * - an unreassigned local or for-each variable (its initializer, or an element of what it iterates); a parameter of a
     *   method or constructor no platform code calls (every project call's argument, [arguments]); a private field (its
     *   initializer and every assignment in its top-level class); a call of a project method nothing overrides (every
     *   return); the key extractor's parameter of `Comparator.comparing*` sorting a list (an element of that list); the
     *   value of an entry of a local map iterated by `entrySet()` (every list the map holds, [mapValues]).
     * A collection reachable through a variable whose static type could take any other recipe (`List<Recipe<?>>`) must
     * also never receive one: every use of that variable is a read or removal, an insertion of proven values, or an escape
     * into a type that cannot take new elements (`List<? extends Recipe<?>>`, [aliasUse]). Java's type system then keeps
     * every other alias from adding anything but null, as it guarantees every static type the table already trusts.
     * A value revisited on its own path is the flow's induction hypothesis: values only move around a cycle, so the
     * proof needs every other source. The table still throws for a runtime class it does not know.
     */
    internal fun flows(flow: Flow, expression: Expression, seen: Visited, depth: Int, allowLoadedByKey: Boolean = false): Boolean {
        if (depth > 24) return no("the recipe flows through more than 24 steps")
        when (expression) {
            is com.github.javaparser.ast.expr.EnclosedExpr -> return flows(flow, expression.inner, seen, depth + 1, allowLoadedByKey)
            is com.github.javaparser.ast.expr.CastExpr -> return flows(flow, expression.expression, seen, depth + 1, allowLoadedByKey)
            is com.github.javaparser.ast.expr.NullLiteralExpr -> return true
            is com.github.javaparser.ast.expr.ConditionalExpr ->
                return flows(flow, expression.thenExpr, seen, depth + 1, allowLoadedByKey) && flows(flow, expression.elseExpr, seen, depth + 1, allowLoadedByKey)
            is com.github.javaparser.ast.expr.SwitchExpr -> {
                val branches = switchResults(expression) ?: return no("`$expression` has a switch result that is not an expression")
                return branches.all { flows(flow, it, seen, depth + 1, allowLoadedByKey) }
            }
            else -> Unit
        }
        if (flow == Flow.VALUE && domain(expression, allowLoadedByKey)) return true
        if (flow == Flow.VALUE && expression is NameExpr && guarded(expression, expression)) return true
        if (flow == Flow.ELEMENTS && (coveredElements(expression) || freshCollection(expression))) return true
        return when (expression) {
            is NameExpr -> named(flow, expression, seen, depth, allowLoadedByKey)
            is com.github.javaparser.ast.expr.FieldAccessExpr -> {
                val declarator = fieldOf(expression) ?: return no("`$expression` is not a project field")
                field(flow, declarator, seen, depth, allowLoadedByKey)
            }
            is MethodCallExpr -> when {
                flow == Flow.VALUE && listGet(expression) -> flows(Flow.ELEMENTS, expression.scope.orElseThrow(), seen, depth + 1, allowLoadedByKey)
                flow == Flow.ELEMENTS && jeiTypedRecipeList(expression) -> true
                flow == Flow.ELEMENTS && expression.nameAsString == "getValue" && expression.arguments.isEmpty() ->
                    entryValues(expression, seen, depth, allowLoadedByKey)
                flow == Flow.VALUE && tupleSlot(expression)?.let { (slot, receiver) ->
                    tupleFlow(slot, receiver, seen, depth + 1, allowLoadedByKey)
                } == true -> true
                else -> returned(flow, expression, seen, depth, allowLoadedByKey)
            }
            else -> no("`$expression` is not a proven recipe ${if (flow == Flow.VALUE) "value" else "collection"}")
        }
    }

    /** Static project JEI helpers taking `RecipeType<R>` and returning a freshly queried `List`. */
    private fun jeiTypedRecipeList(call: MethodCallExpr): Boolean {
        if (call.nameAsString !in setOf("getTypedRecipes", "getTypedRecipesExcluding") || call.arguments.isEmpty()) return false
        return runCatching {
            val method = types?.let { Neo2612Resolution.method(call, it) } ?: call.resolve()
            if (!method.isStatic || method.declaringType().qualifiedName !in sourceTypes) return@runCatching false
            val returnType = method.returnType
            if (!returnType.isReferenceType || returnType.asReferenceType().qualifiedName != LIST) return@runCatching false
            val argument = call.getArgument(0)
            val type = types?.let { Neo2612Resolution.type(argument, it) } ?: argument.calculateResolvedType()
            if (!type.isReferenceType || type.asReferenceType().qualifiedName != RECIPE_TYPE) return@runCatching false
            val element = type.asReferenceType().typeParametersValues().singleOrNull() ?: return@runCatching false
            val recipe = if (element.isWildcard && element.asWildcard().isExtends) element.asWildcard().boundedType else element
            recipe.isReferenceType && covered(recipe.asReferenceType())
        }.getOrDefault(false)
    }

    /** The result expressions of a switch expression: arrow cases with an expression, or `yield` in a case block. */
    private fun switchResults(switch: com.github.javaparser.ast.expr.SwitchExpr): List<Expression>? = switch.entries.flatMap { entry ->
        val single = entry.statements.singleOrNull()
        when {
            single is com.github.javaparser.ast.stmt.ExpressionStmt && entry.type == com.github.javaparser.ast.stmt.SwitchEntry.Type.EXPRESSION -> listOf(single.expression)
            single is com.github.javaparser.ast.stmt.ThrowStmt -> emptyList()
            else -> {
                val yields = entry.findAll(com.github.javaparser.ast.stmt.YieldStmt::class.java)
                    .filter { it.findAncestor(com.github.javaparser.ast.expr.SwitchExpr::class.java).orElse(null) === switch }
                if (yields.isEmpty() || entry.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java).isNotEmpty()) return null
                yields.map { it.expression }
            }
        }
    }

    /** `list.get(index)` of java.util.List. */
    private fun listGet(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "get" || call.arguments.size != 1 || !call.scope.isPresent) return false
        val type = runCatching { call.scope.get().calculateResolvedType() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType() ?: return false
        return type.qualifiedName == LIST || type.allAncestors.any { it.qualifiedName == LIST }
    }

    /** The element type of a java.lang.Iterable type, or null. */
    private fun elementType(type: com.github.javaparser.resolution.types.ResolvedType?): com.github.javaparser.resolution.types.ResolvedType? {
        val reference = type?.takeIf { it.isReferenceType }?.asReferenceType() ?: return null
        val iterable = if (reference.qualifiedName == ITERABLE) reference else reference.allAncestors.firstOrNull { it.qualifiedName == ITERABLE } ?: return null
        return iterable.typeParametersValues().singleOrNull()
    }

    /** Whether no element but null can be put into a collection through [type]: its element type is `?`, `? extends X` or covered. */
    private fun noInsert(type: com.github.javaparser.resolution.types.ResolvedType?): Boolean {
        val element = elementType(type) ?: return false
        if (element.isWildcard) return !element.asWildcard().isSuper
        return element.isReferenceType && covered(element.asReferenceType())
    }

    /** Whether [expression]'s static type is a collection whose elements the table covers. */
    private fun coveredElements(expression: Expression): Boolean {
        val element = elementType(runCatching { expression.calculateResolvedType() }.getOrNull()) ?: return false
        val bound = if (element.isWildcard) element.asWildcard().takeIf { it.isExtends }?.boundedType else element
        return bound != null && bound.isReferenceType && covered(bound.asReferenceType())
    }

    /** `new ArrayList<>()` and the like: a java.util collection created empty (no argument, or an initial capacity). */
    private fun freshCollection(expression: Expression): Boolean {
        val creation = expression as? com.github.javaparser.ast.expr.ObjectCreationExpr ?: return false
        if (creation.anonymousClassBody.isPresent || creation.scope.isPresent) return false
        if (creation.arguments.size > 1 || creation.arguments.size == 1 &&
            runCatching { creation.getArgument(0).calculateResolvedType().describe() }.getOrNull() != "int") return false
        val type = runCatching { creation.type.resolve().asReferenceType() }.getOrNull() ?: return false
        return type.qualifiedName.startsWith("java.util.") && (type.qualifiedName == ITERABLE || type.allAncestors.any { it.qualifiedName == ITERABLE })
    }

    /** The project field [access] (`this.f` or `x.f`) names, as its declarator. */
    private fun fieldOf(access: Expression): VariableDeclarator? {
        val resolved = runCatching { (access as com.github.javaparser.resolution.Resolvable<*>).resolve() as com.github.javaparser.resolution.declarations.ResolvedValueDeclaration }
            .getOrNull()?.takeIf { it.isField } ?: return null
        val name = resolved.name
        val declaration = runCatching { resolved.toAst().orElse(null) }.getOrNull() ?: return null
        val declarator = when (declaration) {
            is VariableDeclarator -> declaration
            is com.github.javaparser.ast.body.FieldDeclaration -> declaration.variables.firstOrNull { it.nameAsString == name }
            else -> null
        } ?: return null
        // The solver may answer from its own parse of the file: the project's own declarator of that field.
        val owner = declarator.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse(null) ?: return null
        return units.asSequence().flatMap { it.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).asSequence() }
            .firstOrNull { it.fullyQualifiedName.orElse(null) == owner }?.fields?.flatMap { it.variables }?.firstOrNull { it.nameAsString == name } ?: declarator
    }

    /** A name: a local, for-each, lambda or callable parameter ([local]), else a project field. */
    private fun named(flow: Flow, name: NameExpr, seen: Visited, depth: Int, allowLoadedByKey: Boolean): Boolean {
        val found = local(name) ?: return fieldOf(name)?.let { field(flow, it, seen, depth, allowLoadedByKey) } ?: no("`$name` is not a local, parameter or project field")
        val declaration = found.first
        if (declaration in seen) return true
        val next = seen + declaration
        return when (declaration) {
            is VariableDeclarator -> {
                val holder = declaration.parentNode.orElse(null) as? VariableDeclarationExpr ?: return no("`$name` is not a local variable")
                val scope = found.second
                if (!unreassigned(name.nameAsString, scope)) return no("`$name` is reassigned")
                val loop = holder.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ForEachStmt
                if (loop != null && loop.variable === holder) {
                    if (flow != Flow.VALUE) return no("`$name` iterates collections whose elements are not proven")
                    return flows(Flow.ELEMENTS, loop.iterable, next, depth + 1, allowLoadedByKey)
                }
                val initializer = declaration.initializer.orElse(null) ?: return no("`$name` has no initializer")
                flows(flow, initializer, next, depth + 1, allowLoadedByKey) &&
                    (flow == Flow.VALUE || noInsert(runCatching { declaration.type.resolve() }.getOrNull()) ||
                        uses(name.nameAsString, scope).all { aliasUse(it, next, depth, allowLoadedByKey) })
            }
            is Parameter -> when (val owner = declaration.parentNode.orElse(null)) {
                is com.github.javaparser.ast.expr.LambdaExpr -> flow == Flow.VALUE &&
                    (ifPresentElement(declaration, owner, next, depth, allowLoadedByKey) || sortedElement(declaration, owner, next, depth, allowLoadedByKey))
                is com.github.javaparser.ast.body.CallableDeclaration<*> -> {
                    if (!unreassigned(declaration.nameAsString, owner)) return no("`$name` is reassigned")
                    if (flow == Flow.VALUE && owner is MethodDeclaration && fanDisplayParameter(declaration, owner)) return true
                    val values = arguments(declaration, owner) ?: return false
                    values.all { flows(flow, it, next, depth + 1, allowLoadedByKey) } &&
                        (flow == Flow.VALUE || noInsert(runCatching { declaration.type.resolve() }.getOrNull()) ||
                            uses(declaration.nameAsString, owner).all { aliasUse(it, next, depth, allowLoadedByKey) })
                }
                else -> no("`$name` is a parameter of ${owner?.javaClass?.simpleName}")
            }
            else -> no("`$name` is not a local variable or parameter")
        }
    }

    /** Uses of the local or parameter [name] in [scope] (its scope's names, never a shadowing declaration's). */
    private fun uses(name: String, scope: com.github.javaparser.ast.Node): List<Expression> =
        scope.findAll(NameExpr::class.java).filter { it.nameAsString == name }

    /** A private field: its initializer and every assignment in its top-level class, and its uses if it could take other recipes. */
    private fun field(flow: Flow, field: VariableDeclarator, seen: Visited, depth: Int, allowLoadedByKey: Boolean): Boolean {
        if (field in seen) return true
        val next = seen + field
        val declaration = field.parentNode.orElse(null) as? com.github.javaparser.ast.body.FieldDeclaration ?: return no("`${field.nameAsString}` is not a field")
        val type = runCatching { field.type.resolve() }.getOrNull()
        if (flow == Flow.ELEMENTS && elementType(type)?.let { element ->
                val bound = if (element.isWildcard) element.asWildcard().takeIf { it.isExtends }?.boundedType else element
                bound != null && bound.isReferenceType && covered(bound.asReferenceType()) } == true) return true
        if (!declaration.isPrivate) return no("`${field.nameAsString}` is not private: other classes may assign it")
        val top = generateSequence(declaration.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java).orElse(null) as com.github.javaparser.ast.Node?) {
            it.parentNode.orElse(null)?.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java)?.orElse(null)
        }.lastOrNull() ?: return no("`${field.nameAsString}` has no top-level class")
        val qualified = declaration.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse(null)
        fun names(expression: Expression): Boolean = when (expression) {
            is NameExpr -> expression.nameAsString == field.nameAsString && local(expression) == null &&
                fieldOf(expression)?.let { it === field } == true
            is com.github.javaparser.ast.expr.FieldAccessExpr -> expression.nameAsString == field.nameAsString && fieldOf(expression)?.let { it === field } == true
            else -> false
        }
        val references = top.findAll(Expression::class.java).filter { (it is NameExpr || it is com.github.javaparser.ast.expr.FieldAccessExpr) &&
            (it as com.github.javaparser.ast.nodeTypes.NodeWithSimpleName<*>).nameAsString == field.nameAsString }
        val sources = mutableListOf<Expression>()
        field.initializer.ifPresent { sources += it }
        for (reference in references) {
            val assignment = reference.parentNode.orElse(null) as? com.github.javaparser.ast.expr.AssignExpr
            if (assignment == null || assignment.target !== reference) continue
            if (!names(reference)) {
                // Another variable of that name (a local, a parameter, another class's field); an unresolved target refuses.
                if (fieldOf(reference) == null && (reference !is NameExpr || local(reference) == null)) return no("the assignment `$assignment` does not resolve")
                continue
            }
            if (assignment.operator != com.github.javaparser.ast.expr.AssignExpr.Operator.ASSIGN) return no("`$assignment` is a compound assignment")
            sources += assignment.value
        }
        if (qualified == null) return no("`${field.nameAsString}` has no qualified owner")
        if (!sources.all { flows(flow, it, next, depth + 1, allowLoadedByKey) }) return false
        if (flow == Flow.VALUE || noInsert(type)) return true
        return references.filter { names(it) && (it.parentNode.orElse(null) as? com.github.javaparser.ast.expr.AssignExpr)?.target !== it }
            .all { aliasUse(it, next, depth, allowLoadedByKey) }
    }

    /**
     * A use of a collection alias that could take other recipes: a read or removal, an insertion of proven values, the
     * iterable of a for-each loop, or an escape into a variable, parameter or return type that cannot take new elements.
     */
    private fun aliasUse(use: Expression, seen: Visited, depth: Int, allowLoadedByKey: Boolean): Boolean {
        val parent = use.parentNode.orElse(null)
        if (parent is MethodCallExpr && parent.scope.orElse(null) === use) {
            val arguments = parent.arguments
            return when {
                parent.nameAsString in NO_INSERT -> true
                parent.nameAsString == "add" && arguments.size in 1..2 -> flows(Flow.VALUE, arguments.last(), seen, depth + 1, allowLoadedByKey)
                parent.nameAsString == "set" && arguments.size == 2 -> flows(Flow.VALUE, arguments.last(), seen, depth + 1, allowLoadedByKey)
                parent.nameAsString == "addAll" && arguments.size in 1..2 -> flows(Flow.ELEMENTS, arguments.last(), seen, depth + 1, allowLoadedByKey)
                else -> no("`$parent` may put other recipes into the collection")
            }
        }
        if (parent is com.github.javaparser.ast.stmt.ForEachStmt && parent.iterable === use) return true
        val destination: com.github.javaparser.resolution.types.ResolvedType? = when (parent) {
            is VariableDeclarator -> runCatching { parent.type.resolve() }.getOrNull()
            is com.github.javaparser.ast.expr.AssignExpr -> if (parent.value === use) runCatching { parent.target.calculateResolvedType() }.getOrNull() else null
            is MethodCallExpr -> parent.arguments.indexOfFirst { it === use }.takeIf { it >= 0 }?.let { index ->
                runCatching { parent.resolve() }.getOrNull()?.takeIf { index < it.numberOfParams && !it.hasVariadicParameter() }?.getParam(index)?.type
            }
            is com.github.javaparser.ast.expr.ObjectCreationExpr -> parent.arguments.indexOfFirst { it === use }.takeIf { it >= 0 }?.let { index ->
                runCatching { parent.resolve() }.getOrNull()?.takeIf { index < it.numberOfParams && !it.hasVariadicParameter() }?.getParam(index)?.type
            }
            is com.github.javaparser.ast.stmt.ReturnStmt -> (parent.findAncestor(MethodDeclaration::class.java).orElse(null))?.let { runCatching { it.type.resolve() }.getOrNull() }
            else -> null
        }
        return noInsert(destination) || no("`${parent ?: use}` lets other code put recipes into the collection")
    }

    /**
     * The values a local map holds: a local `new HashMap<>()` (or another empty java.util map) whose every use reads it,
     * creates a value with `computeIfAbsent(key, k -> new ArrayList<>())` (an empty list), puts a proven collection, or
     * iterates `entrySet()`/`values()`; a value alias (the result of computeIfAbsent or get, an entry's getValue, a values
     * loop variable) that could take other recipes is followed by [aliasUse].
     */
    private fun mapValues(map: NameExpr, seen: Visited, depth: Int, allowLoadedByKey: Boolean): Boolean {
        val found = local(map) ?: return no("`$map` is not a local map")
        val declarator = found.first as? VariableDeclarator ?: return no("`$map` is not a local map")
        if (declarator in seen) return true
        val next = seen + declarator
        if (!unreassigned(map.nameAsString, found.second)) return no("`$map` is reassigned")
        val creation = declarator.initializer.orElse(null) as? com.github.javaparser.ast.expr.ObjectCreationExpr ?: return no("`$map` is not created empty")
        val mapType = runCatching { creation.type.resolve().asReferenceType() }.getOrNull()
        if (creation.arguments.isNotEmpty() || creation.anonymousClassBody.isPresent || mapType == null || !mapType.qualifiedName.startsWith("java.util.") ||
            mapType.allAncestors.none { it.qualifiedName == "java.util.Map" }) return no("`$map` is not an empty java.util map")
        val valueType = runCatching { declarator.type.resolve().asReferenceType() }.getOrNull()?.let { type ->
            (if (type.qualifiedName == "java.util.Map") type else type.allAncestors.firstOrNull { it.qualifiedName == "java.util.Map" })?.typeParametersValues()?.getOrNull(1)
        } ?: return no("`$map` has no value type")
        val capable = !noInsert(valueType)
        fun valueAlias(alias: Expression) = !capable || aliasUse(alias, next, depth, allowLoadedByKey)
        for (use in uses(map.nameAsString, found.second)) {
            val call = use.parentNode.orElse(null) as? MethodCallExpr
            if (call == null || call.scope.orElse(null) !== use) return no("`$map` escapes as `${use.parentNode.orElse(use)}`")
            val ok = when (call.nameAsString) {
                "containsKey", "containsValue", "size", "isEmpty", "keySet" -> true
                "computeIfAbsent" -> call.arguments.size == 2 && (call.getArgument(1) as? com.github.javaparser.ast.expr.LambdaExpr)?.let { lambda ->
                    val body = lambda.body
                    val created = (body as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression
                        ?: ((body as? com.github.javaparser.ast.stmt.BlockStmt)?.statements?.singleOrNull() as? com.github.javaparser.ast.stmt.ReturnStmt)?.expression?.orElse(null)
                    created != null && freshCollection(created)
                } == true && valueAlias(call)
                "get" -> call.arguments.size == 1 && valueAlias(call)
                "put" -> call.arguments.size == 2 && flows(Flow.ELEMENTS, call.getArgument(1), next, depth + 1, allowLoadedByKey)
                "entrySet", "values" -> {
                    val loop = (call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ForEachStmt)?.takeIf { it.iterable === call }
                    val variable = loop?.variable?.variables?.singleOrNull()
                    loop != null && variable != null && unreassigned(variable.nameAsString, loop.body) && uses(variable.nameAsString, loop.body).all { entry ->
                        if (call.nameAsString == "values") valueAlias(entry) else {
                            val read = entry.parentNode.orElse(null) as? MethodCallExpr
                            read != null && read.scope.orElse(null) === entry && read.arguments.isEmpty() &&
                                (read.nameAsString == "getKey" || read.nameAsString == "getValue" && valueAlias(read))
                        }
                    }
                }
                else -> false
            }
            if (!ok) return no("`$call` may put other recipes into `$map`")
        }
        return true
    }

    /** `entry.getValue()` of a for-each variable over a local map's `entrySet()`: a list the map holds ([mapValues]). */
    private fun entryValues(call: MethodCallExpr, seen: Visited, depth: Int, allowLoadedByKey: Boolean): Boolean {
        val entry = call.scope.orElse(null) as? NameExpr ?: return no("`$call` is not an entry's value")
        val declarator = local(entry)?.first as? VariableDeclarator ?: return no("`$entry` is not a loop variable")
        val loop = (declarator.parentNode.orElse(null) as? VariableDeclarationExpr)?.parentNode?.orElse(null) as? com.github.javaparser.ast.stmt.ForEachStmt
            ?: return no("`$entry` is not a loop variable")
        val entries = loop.iterable as? MethodCallExpr
        val map = entries?.takeIf { it.nameAsString == "entrySet" && it.arguments.isEmpty() }?.scope?.orElse(null) as? NameExpr
            ?: return no("`$entry` does not iterate a local map's entrySet()")
        if (!unreassigned(entry.nameAsString, loop.body)) return no("`$entry` is reassigned")
        return mapValues(map, seen, depth + 1, allowLoadedByKey)
    }

    /** A call of a project method nothing overrides (static, private, final, or of a final class): every own return. */
    private fun returned(flow: Flow, call: MethodCallExpr, seen: Visited, depth: Int, allowLoadedByKey: Boolean): Boolean {
        val resolvedMethod = runCatching { call.resolve() }.getOrNull() ?: return no("`$call` is not a project method call")
        if (resolvedMethod.declaringType().qualifiedName !in sourceTypes) return no("`$call` is not a project method call")
        val method = (runCatching { resolvedMethod.toAst().orElse(null) }.getOrNull() as? MethodDeclaration)?.let { own(it) }
            ?: return no("`$call` is not a project method call")
        if (method in seen) return true
        if (!(method.isStatic || method.isPrivate || method.isFinal || (method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration)?.isFinal == true))
            return no("${method.nameAsString} may be overridden")
        val body = method.body.orElse(null) ?: return no("${method.nameAsString} has no body")
        val values = body.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java).filter { statement ->
            statement.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).map { !body.isAncestorOf(it) }.orElse(true) &&
                statement.findAncestor(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).map { !body.isAncestorOf(it) }.orElse(true)
        }.map { it.expression.orElse(null) ?: return no("${method.nameAsString} returns no value") }
        return values.isNotEmpty() && values.all { flows(flow, it, seen + method, depth + 1, allowLoadedByKey) }
    }

    /** `optionalRecipe.ifPresent(r -> ...)`: proves `r` comes from an Optional<Recipe<?>> query. */
    private fun ifPresentElement(parameter: Parameter, lambda: LambdaExpr, seen: Visited, depth: Int, allowLoadedByKey: Boolean): Boolean {
        if (lambda.parameters.size != 1 || !unreassigned(parameter.nameAsString, lambda.body)) return false
        val call = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (call.nameAsString != "ifPresent" || call.arguments.singleOrNull() !== lambda || !call.scope.isPresent) return false
        val owner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
        if (owner != "java.util.Optional") return false
        return optionalRecipeQuery(call.scope.get(), seen, depth + 1, allowLoadedByKey)
    }

    private fun tupleSlot(call: MethodCallExpr): Pair<Int, Expression>? {
        if (call.arguments.isNotEmpty() || !call.scope.isPresent) return null
        val slot = when (call.nameAsString) {
            "getA", "getFirst" -> 0
            "getB", "getSecond" -> 1
            else -> return null
        }
        val expectedOwner = if (call.nameAsString in setOf("getA", "getB")) TUPLE else PAIR
        val owner = types?.let { runCatching { Neo2612Resolution.method(call, it).declaringType().qualifiedName }.getOrNull() }
            ?: runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
        if (owner == expectedOwner) return slot to call.scope.get()
        if (owner == null) {
            val scope = call.scope.get() as? NameExpr ?: return null
            val lambdaParam = local(scope)?.first as? Parameter
            val lambda = lambdaParam?.parentNode?.orElse(null) as? LambdaExpr
            val mapCall = lambda?.parentNode?.orElse(null) as? MethodCallExpr
            if (mapCall != null && mapCall.arguments.singleOrNull() === lambda) {
                val streamCol = streamCollectionReceiver(mapCall)
                val elemType = streamCol?.let {
                    runCatching { elementType(types?.let { t -> Neo2612Resolution.type(it, t) } ?: it.calculateResolvedType()) }.getOrNull()
                }?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
                if (elemType == expectedOwner) return slot to scope
            }
        }
        return null
    }

    private fun streamCollectionReceiver(terminalMapCall: MethodCallExpr): Expression? {
        if (terminalMapCall.nameAsString != "map" || !terminalMapCall.scope.isPresent) return null
        var cur: Expression = terminalMapCall.scope.get()
        while (cur is MethodCallExpr && cur.nameAsString == "filter" && cur.arguments.size == 1 && cur.scope.isPresent) {
            cur = cur.scope.get()
        }
        val streamCall = cur as? MethodCallExpr ?: return null
        if (streamCall.nameAsString != "stream" || streamCall.arguments.isNotEmpty() || !streamCall.scope.isPresent) return null
        return streamCall.scope.get()
    }

    private fun tupleFlow(slot: Int, expr: Expression, seen: Visited, depth: Int, allowLoadedByKey: Boolean): Boolean {
        if (depth > 24) return no("the tuple recipe flows through more than 24 steps")
        return when (expr) {
            is com.github.javaparser.ast.expr.EnclosedExpr -> tupleFlow(slot, expr.inner, seen, depth + 1, allowLoadedByKey)
            is com.github.javaparser.ast.expr.CastExpr -> tupleFlow(slot, expr.expression, seen, depth + 1, allowLoadedByKey)
            is com.github.javaparser.ast.expr.ObjectCreationExpr -> {
                if (expr.anonymousClassBody.isPresent || expr.arguments.size != 2) return false
                val qn = runCatching { expr.calculateResolvedType().asReferenceType().qualifiedName }.getOrNull()
                    ?: runCatching { expr.type.resolve().asReferenceType().qualifiedName }.getOrNull()
                (qn == TUPLE || qn == PAIR) && flows(Flow.VALUE, expr.getArgument(slot), seen, depth + 1, allowLoadedByKey)
            }
            is MethodCallExpr -> {
                if (expr.nameAsString == "of" && expr.arguments.size == 2 &&
                    runCatching { expr.resolve().declaringType().qualifiedName }.getOrNull() == PAIR
                ) {
                    flows(Flow.VALUE, expr.getArgument(slot), seen, depth + 1, allowLoadedByKey)
                } else false
            }
            is NameExpr -> {
                val found = local(expr) ?: return false
                val decl = found.first
                if (decl in seen) return true
                val next = seen + decl
                when (decl) {
                    is Parameter -> {
                        val lambda = decl.parentNode.orElse(null) as? LambdaExpr ?: return false
                        if (lambda.parameters.size != 1 || !unreassigned(decl.nameAsString, lambda.body)) return false
                        val mapCall = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return false
                        if (mapCall.arguments.singleOrNull() !== lambda) return false
                        val collExpr = streamCollectionReceiver(mapCall) ?: return false
                        tupleCollectionFlow(slot, collExpr, next, depth + 1, allowLoadedByKey)
                    }
                    is VariableDeclarator -> {
                        val holder = decl.parentNode.orElse(null) as? VariableDeclarationExpr ?: return false
                        if (!unreassigned(expr.nameAsString, found.second)) return false
                        val loop = holder.parentNode.orElse(null) as? ForEachStmt
                        if (loop != null && loop.variable === holder) {
                            return tupleCollectionFlow(slot, loop.iterable, next, depth + 1, allowLoadedByKey)
                        }
                        if (uses(expr.nameAsString, found.second).any { use ->
                                val parentCall = use.parentNode.orElse(null) as? MethodCallExpr
                                parentCall != null && parentCall.scope.orElse(null) === use && parentCall.nameAsString in setOf("setA", "setB")
                            }) return false
                        val init = decl.initializer.orElse(null) ?: return false
                        tupleFlow(slot, init, next, depth + 1, allowLoadedByKey)
                    }
                    else -> false
                }
            }
            else -> false
        }
    }

    private fun tupleCollectionFlow(slot: Int, collExpr: Expression, seen: Visited, depth: Int, allowLoadedByKey: Boolean): Boolean {
        if (depth > 24) return false
        val declarator = when (collExpr) {
            is NameExpr -> fieldOf(collExpr) ?: (local(collExpr)?.first as? VariableDeclarator)
            is FieldAccessExpr -> fieldOf(collExpr)
            else -> null
        } ?: return false
        if (declarator in seen) return true
        val next = seen + declarator
        val init = declarator.initializer.orElse(null) ?: return false
        if (!freshCollection(init)) return false
        val fieldDecl = declarator.parentNode.orElse(null) as? FieldDeclaration
        if (fieldDecl != null) {
            if (!fieldDecl.isPrivate) return false
            val top = generateSequence(fieldDecl.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java).orElse(null) as com.github.javaparser.ast.Node?) {
                it.parentNode.orElse(null)?.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java)?.orElse(null)
            }.lastOrNull() ?: return false
            if (top.findAll(MethodCallExpr::class.java).any {
                    it.nameAsString in setOf("setA", "setB") &&
                        runCatching { it.resolve().declaringType().qualifiedName }.getOrNull() == TUPLE
                }) return false
            fun names(expression: Expression): Boolean = when (expression) {
                is NameExpr -> expression.nameAsString == declarator.nameAsString && local(expression) == null &&
                    fieldOf(expression)?.let { it === declarator } == true
                is FieldAccessExpr -> expression.nameAsString == declarator.nameAsString && fieldOf(expression)?.let { it === declarator } == true
                else -> false
            }
            val references = top.findAll(Expression::class.java).filter {
                (it is NameExpr || it is FieldAccessExpr) &&
                    (it as com.github.javaparser.ast.nodeTypes.NodeWithSimpleName<*>).nameAsString == declarator.nameAsString
            }
            for (ref in references) {
                val assign = ref.parentNode.orElse(null) as? com.github.javaparser.ast.expr.AssignExpr
                if (assign != null && assign.target === ref && names(ref)) return false
                if (!names(ref)) continue
                val parent = ref.parentNode.orElse(null)
                if (parent is ForEachStmt && parent.iterable === ref) continue
                val call = parent as? MethodCallExpr ?: return false
                if (call.scope.orElse(null) !== ref) return false
                when {
                    call.nameAsString in NO_INSERT -> Unit
                    call.nameAsString == "add" && call.arguments.size in 1..2 ->
                        if (!tupleFlow(slot, call.arguments.last(), next, depth + 1, allowLoadedByKey)) return false
                    else -> return false
                }
            }
            return true
        }
        val scope = declarator.findAncestor(com.github.javaparser.ast.stmt.BlockStmt::class.java).orElse(null) ?: return false
        if (!unreassigned(declarator.nameAsString, scope)) return false
        if (scope.findAll(MethodCallExpr::class.java).any {
                it.nameAsString in setOf("setA", "setB") &&
                    runCatching { it.resolve().declaringType().qualifiedName }.getOrNull() == TUPLE
            }) return false
        return uses(declarator.nameAsString, scope).all { use ->
            val parent = use.parentNode.orElse(null)
            if (parent is ForEachStmt && parent.iterable === use) return@all true
            val call = parent as? MethodCallExpr ?: return@all false
            if (call.scope.orElse(null) !== use) return@all false
            when {
                call.nameAsString in NO_INSERT -> true
                call.nameAsString == "add" && call.arguments.size in 1..2 ->
                    tupleFlow(slot, call.arguments.last(), next, depth + 1, allowLoadedByKey)
                else -> false
            }
        }
    }

    /**
     * The key extractor's parameter of `Comparator.comparing*(r -> ...)` passed to `list.sort(...)` (List#sort compares
     * only elements of the list; Comparator#comparing applies the extractor to the two compared values): an element of
     * that list. The parameter has no static type in the source (the symbol solver cannot infer it).
     */
    private fun sortedElement(parameter: Parameter, lambda: com.github.javaparser.ast.expr.LambdaExpr, seen: Visited, depth: Int, allowLoadedByKey: Boolean): Boolean {
        if (lambda.parameters.size != 1 || !unreassigned(parameter.nameAsString, lambda.body)) return no("`$lambda` is not a one-parameter key extractor")
        val comparing = lambda.parentNode.orElse(null) as? MethodCallExpr
        if (comparing == null || comparing.nameAsString !in setOf("comparing", "comparingInt", "comparingLong", "comparingDouble") ||
            comparing.arguments.singleOrNull() !== lambda) return no("`$lambda` is not a Comparator.comparing key extractor")
        val owner = runCatching { comparing.resolve().declaringType().qualifiedName }.getOrNull()
            ?: (comparing.scope.orElse(null) as? NameExpr)?.takeIf { scope -> scope.nameAsString == "Comparator" && "Comparator" !in sourceTypes.map { it.substringAfterLast('.') } &&
                comparing.findCompilationUnit().map { unit -> unit.imports.any { it.nameAsString == "java.util.Comparator" || it.isAsterisk && it.nameAsString == "java.util" } }.orElse(false) }
                ?.let { "java.util.Comparator" }
        if (owner != "java.util.Comparator") return no("`$comparing` is not java.util.Comparator#${comparing.nameAsString}")
        val sort = comparing.parentNode.orElse(null) as? MethodCallExpr
        if (sort == null || sort.nameAsString != "sort" || sort.arguments.singleOrNull() !== comparing || !sort.scope.isPresent) return no("`$comparing` does not sort a list")
        val list = runCatching { sort.scope.get().calculateResolvedType() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()
        if (list == null || list.qualifiedName != LIST && list.allAncestors.none { it.qualifiedName == LIST }) return no("`$sort` does not sort a java.util.List")
        return flows(Flow.ELEMENTS, sort.scope.get(), seen, depth + 1, allowLoadedByKey)
    }

    /**
     * The argument [parameter] receives at every project call of its method or constructor, or null when platform code or
     * an override could call it: a method as for [passedRecipes] (static, private or final, or of a class nothing extends;
     * no method reference; no platform method it overrides); a constructor through every `new` of its class (anonymous
     * subclasses included) and every `this(...)`/`super(...)` that resolves to it.
     */
    private fun arguments(parameter: Parameter, owner: com.github.javaparser.ast.body.CallableDeclaration<*>): List<Expression>? {
        fun stop(reason: String): List<Expression>? { refuse(reason); return null }
        val index = owner.parameters.indexOf(parameter)
        if (owner.parameters.any { it.isVarArgs }) return stop("`${owner.nameAsString}` has variadic parameters")
        val type = owner.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return stop("`${owner.nameAsString}` is not declared in a class")
        val qualified = type.fullyQualifiedName.orElse(null) ?: return stop("${type.nameAsString} has no qualified name")
        val target = runCatching {
            when (owner) {
                is MethodDeclaration -> owner.resolve().qualifiedSignature
                is com.github.javaparser.ast.body.ConstructorDeclaration -> owner.resolve().qualifiedSignature
                else -> null
            }
        }.getOrNull() ?: return stop("${type.nameAsString}#${owner.nameAsString} does not resolve")
        val calls: List<com.github.javaparser.ast.nodeTypes.NodeWithArguments<*>> = if (owner is com.github.javaparser.ast.body.ConstructorDeclaration) {
            val creations = units.flatMap { it.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java) }.filter { creation ->
                creation.arguments.size == owner.parameters.size && creation.type.nameAsString == type.nameAsString
            }
            // `this(...)` in the class itself, `super(...)` in a class that names it as its superclass.
            val explicit = units.flatMap { it.findAll(com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt::class.java) }
                .filter { invocation ->
                    val holder = invocation.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    invocation.arguments.size == owner.parameters.size && holder != null &&
                        (if (invocation.isThis) holder === type else holder.extendedTypes.any { it.nameAsString == type.nameAsString })
                }
            (creations + explicit).filter { call ->
                val signature = runCatching {
                    when (call) {
                        is com.github.javaparser.ast.expr.ObjectCreationExpr -> call.resolve().qualifiedSignature
                        is com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt -> call.resolve().qualifiedSignature
                        else -> null
                    }
                }.getOrNull() ?: return stop("the construction `$call` does not resolve")
                signature == target
            }
        } else {
            val method = owner as MethodDeclaration
            val overridden = units.any { unit -> unit.findAll(ClassOrInterfaceDeclaration::class.java).any { declaration ->
                declaration.extendedTypes.any { extended -> runCatching { extended.resolve().asReferenceType().qualifiedName }.getOrNull().let { it == qualified || it == null && extended.nameAsString == type.nameAsString } } &&
                    declaration.methods.any { it.nameAsString == method.nameAsString && it.parameters.size == method.parameters.size } } }
            if (!(method.isStatic || method.isPrivate || method.isFinal || type.isFinal || !overridden)) return stop("${type.nameAsString}#${method.nameAsString} may be overridden by a project subclass")
            val inherited = runCatching { type.resolve().allAncestors.any { ancestor ->
                ancestor.typeDeclaration.orElse(null)?.declaredMethods?.any { it.name == method.nameAsString && it.numberOfParams == method.parameters.size } == true } }.getOrNull()
            if (inherited != false) return stop("${type.nameAsString}#${method.nameAsString} may override a platform method")
            projectCalls(method, qualified, target) ?: return null
        }
        if (calls.isEmpty()) return stop("no project call of ${type.nameAsString}#${owner.nameAsString} proves its recipe")
        return calls.map { it.arguments[index] }
    }

    private fun fresh(unit: CompilationUnit, base: String): String {
        val used = unit.findAll(SimpleName::class.java).map { it.identifier }.toSet()
        var name = base
        var suffix = 0
        while (name in used) name = base + ++suffix
        return name
    }

    fun generated(): Map<Path, String> = results.generated() + lookupHelpers()

    private fun lookupHelpers(): Map<Path, String> {
        val names = (if (used) listOf("LegacyRecipeLookup", "LegacyClientRecipeLookup") else emptyList()) +
            (if (used && clientCollection != null) listOf("RecipeCollection") else emptyList()) +
            (if (levelDelegates.isEmpty()) emptyList() else listOf("LegacyRecipeLevel"))
        return names.associate { name ->
            val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")) { "Missing recipe lookup template: $name" }
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", helperPackage).replace("@MODID@", modId)
                .replace("@RECIPE_CLASS@", clientCollection?.sourceType.orEmpty())
                .replace(Regex("@LEVEL_DELEGATE@\\r?\\n")) {
                    if (levelDelegates.isEmpty()) "" else
                        "        if (level instanceof LegacyRecipeLevel delegate) return of(delegate.modporter\$recipeLevel());\n"
                }
            project.resolve("src/main/java/${helperPackage.replace('.', '/')}/$name.java") to template
        }
    }

    private companion object {
        const val LEVEL = "net.minecraft.world.level.Level"
        const val CLIENT_LEVEL = "net.minecraft.client.multiplayer.ClientLevel"
        const val CLIENT_PACKET_LISTENER = "net.minecraft.client.multiplayer.ClientPacketListener"
        const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
        const val MINECRAFT_SERVER = "net.minecraft.server.MinecraftServer"
        const val OLD_COLLECTION = "net.minecraft.client.gui.screens.recipebook.RecipeCollection"
        const val OLD_UPDATE_EVENT = "net.neoforged.neoforge.client.event.RecipesUpdatedEvent"
        const val RECIPE_MANAGER = "net.minecraft.world.item.crafting.RecipeManager"
        const val EMI_REGISTRY = "dev.emi.emi.api.EmiRegistry"
        const val RECIPE_TYPE = "net.minecraft.world.item.crafting.RecipeType"
        const val RECIPE = "net.minecraft.world.item.crafting.Recipe"
        const val RECIPE_HOLDER = "net.minecraft.world.item.crafting.RecipeHolder"
        const val RESOURCE_LOCATION = "net.minecraft.resources.ResourceLocation"
        const val HOLDER_LOOKUP_PROVIDER = "net.minecraft.core.HolderLookup.Provider"
        const val DEFERRED_REGISTER = "net.neoforged.neoforge.registries.DeferredRegister"
        const val REGISTER_EVENT = "net.neoforged.neoforge.registries.RegisterEvent"
        const val REGISTRIES = "net.minecraft.core.registries.Registries"
        const val BUILT_IN_REGISTRIES = "net.minecraft.core.registries.BuiltInRegistries"
        const val LIST = "java.util.List"
        const val ITERABLE = "java.lang.Iterable"
        const val TUPLE = "net.minecraft.util.Tuple"
        const val PAIR = "com.mojang.datafixers.util.Pair"
        /** java.util collection calls that put no element into the collection (reads, iteration, sorting, removal). */
        val NO_INSERT = setOf("get", "size", "isEmpty", "contains", "containsAll", "indexOf", "lastIndexOf", "iterator", "stream",
            "forEach", "toArray", "equals", "hashCode", "toString", "getFirst", "getLast", "sort", "clear", "remove", "removeIf",
            "removeAll", "retainAll")
        const val UNKNOWN_LEVEL_SECTION = "Recipe lookups on Level implementations other than ServerLevel and ClientLevel"
        /** NeoForge 26.1.2 NeoForgeRegistriesSetup#VANILLA_SYNC_REGISTRIES. */
        val SYNCED_REGISTRIES = setOf("SOUND_EVENT", "MOB_EFFECT", "BLOCK", "ENTITY_TYPE", "ITEM", "FLUID", "PARTICLE_TYPE",
            "BLOCK_ENTITY_TYPE", "MENU", "COMMAND_ARGUMENT_TYPE", "STAT_TYPE", "VILLAGER_TYPE", "VILLAGER_PROFESSION", "DATA_COMPONENT_TYPE",
            "RECIPE_SERIALIZER", "ATTRIBUTE", "POTION", "NUMBER_FORMAT_TYPE", "CUSTOM_STAT", "POSITION_SOURCE_TYPE", "MAP_DECORATION_TYPE",
            "CONSUME_EFFECT_TYPE", "RECIPE_DISPLAY", "SLOT_DISPLAY", "RECIPE_BOOK_CATEGORY", "RECIPE_TYPE", "POINT_OF_INTEREST_TYPE",
            "GAME_EVENT", "DEBUG_SUBSCRIPTION")
    }
}
