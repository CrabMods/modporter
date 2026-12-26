package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.PackageDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.math.BigDecimal
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.readText

/**
 * Transports pure 1.21.1 `VillagerTradesEvent` and `WandererTradesEvent` listeners into 26.1.2's villager-trade
 * registry and membership tags. Accepts `BasicItemListing` constructions and pure `(entity, random) -> new MerchantOffer(...)`
 * lambdas. The complete project is proved before any Java mutation is returned, so resource refusal cannot strand a removed handler.
 */
internal class Neo2612VillagerTrades(private val project: Path, private val units: List<CompilationUnit>) {
    private sealed interface Target {
        val subPath: String
    }

    private data class ProfessionLevel(val profession: String, val level: Int) : Target {
        override val subPath: String = "$profession/level_$level"
    }

    private data class WandererPool(val pool: String) : Target {
        override val subPath: String = "wandering_trader/$pool"
    }

    private data class Stack(val item: Neo2612RegistryIds.Item, val count: Int)
    private data class Trade(val target: Target, val wants: Stack, val additional: Stack?, val gives: Stack,
        val maxUses: Int, val xp: Int, val multiplier: BigDecimal, val guardId: Int? = null)
    private data class Listener(val unit: CompilationUnit, val method: MethodDeclaration, val owner: ClassOrInterfaceDeclaration)
    private data class GuardSpec(val id: Int, val owner: ClassOrInterfaceDeclaration, val methodName: String,
        val clauses: List<Pair<Boolean, Expression>>)

    private val modId by lazy { requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) {
        "Villager trade migration needs one literal project mod id"
    } }
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val definitions = linkedMapOf<Path, String>()
    private val memberships = linkedMapOf<Path, MutableList<String>>()
    private val guards = mutableListOf<GuardSpec>()
    private val consumedHelpers = mutableListOf<Listener>()
    private val consumedHelperSet = Collections.newSetFromMap(IdentityHashMap<MethodDeclaration, Boolean>())
    private var usedGetPathProfessionMatch = false
    private val noteList = mutableListOf<ReportNote>()
    private val pretty = Json { prettyPrint = true }

    init {
        val registry by lazy { Neo2612RegistryIds(project, units) }
        val collectedTrades = mutableListOf<Trade>()
        val plannedListeners = mutableListOf<Listener>()

        val villagerListeners = subscribedListeners("VillagerTradesEvent", setOf(VILLAGER_EVENT),
            "Cannot bind the VillagerTradesEvent parameter before planning its listener",
            "Several VillagerTradesEvent listeners have platform-dependent relative append order")
        if (villagerListeners.isNotEmpty()) {
            val listener = validatedListener(villagerListeners.single(), "Villager trade")
            val trades = parseVillager(listener, registry)
            require(trades.isNotEmpty()) { "Villager trade listener adds no supported listings: ${listener.method}" }
            collectedTrades += trades
            plannedListeners += listener
            noteList += ReportNote("Villager trade platform semantics",
                "The migrated listener is registry data in 26.1.2. Vanilla trade-set selection now uses each profession/level trade set's named random sequence, not the villager entity RNG used by 1.21.1. Vanilla requests two level-5 offers for weaponsmith, butcher, and farmer, but three for librarian; the generated entries preserve the owned tuples and per-profession append order, not the old selection stream or cardinality.")
            noteList += ReportNote("Villager trade registry lifecycle",
                "26.1.2 loads villager_trade definitions with worldgen registries at world load. A resource reload can rebind membership tags for already loaded entries, but adding or changing a villager_trade definition requires a world reload.")
            noteList += ReportNote("Required native validation",
                "Validate normal and trade_rebalance membership in a native 26.1.2 world. The 1.21.1 listener appended only to the normal VillagerTrades table; the target trade_rebalance pack replaces librarian/level_5 membership, and static source does not prove the final pack-priority result for the generated append.")
            if (usedGetPathProfessionMatch) {
                noteList += ReportNote("Villager profession key path matching",
                    "Villager trade listener matched VillagerProfession registry key path against vanilla profession name(s); migrated into minecraft:<profession> trade tags.")
            }
        } else {
            val unresolved = unsubscribedMethods("VillagerTradesEvent", setOf(VILLAGER_EVENT),
                "Cannot bind the VillagerTradesEvent parameter before planning its listener")
                .flatMap { it.findAll(MethodCallExpr::class.java) }
                .any { methodOwner(it) == VILLAGER_EVENT && it.nameAsString in setOf("getTrades", "getType") }
            require(!unresolved) { "VillagerTradesEvent access exists outside a bound @SubscribeEvent listener" }
        }

        val wandererListeners = subscribedListeners("WandererTradesEvent", setOf(WANDERER_EVENT),
            "Cannot bind the WandererTradesEvent parameter before planning its listener",
            "Several WandererTradesEvent listeners have platform-dependent relative append order")
        if (wandererListeners.isNotEmpty()) {
            val listener = validatedListener(wandererListeners.single(), "Wanderer trade")
            val trades = parseWanderer(listener, registry)
            require(trades.isNotEmpty()) { "Wanderer trade listener adds no supported listings: ${listener.method}" }
            collectedTrades += trades
            plannedListeners += listener
            noteList += ReportNote("Wandering trader trade-set selection",
                "The migrated WandererTradesEvent listener is registry data in minecraft:villager_trade/wandering_trader/common and uncommon tags. 26.1.2 WanderingTrader loads offers from vanilla TradeSets (5 common, 2 uncommon) using worldgen registries and data-pack tags.")
        } else {
            val unresolved = unsubscribedMethods("WandererTradesEvent", setOf(WANDERER_EVENT),
                "Cannot bind the WandererTradesEvent parameter before planning its listener")
                .flatMap { it.findAll(MethodCallExpr::class.java) }
                .any { methodOwner(it) == WANDERER_EVENT && it.nameAsString in setOf("getGenericTrades", "getRareTrades", "getRegistryAccess") }
            require(!unresolved) { "WandererTradesEvent access exists outside a bound @SubscribeEvent listener" }
        }

        if (plannedListeners.isNotEmpty()) {
            rejectEscapes(plannedListeners)
            planResources(collectedTrades)
            if (guards.isNotEmpty()) {
                val guardFile = project.resolve("src/main/java/com/modporter/generated/$modId/v2612/villagertrades/LegacyVillagerTradeGuards.java")
                definitions[guardFile] = guardHelperSource()
            }
            renderedResources() // collision and existing-tag refusal precede every removal action
            val byUnit = IdentityHashMap<CompilationUnit, MutableList<Listener>>()
            for (item in plannedListeners + consumedHelpers) {
                byUnit.getOrPut(item.unit) { mutableListOf() } += item
            }
            val guardsByUnit = IdentityHashMap<CompilationUnit, MutableList<GuardSpec>>()
            for (guard in guards) {
                val unit = guard.owner.findCompilationUnit().orElseThrow()
                guardsByUnit.getOrPut(unit) { mutableListOf() } += guard
            }
            for ((unit, toRemove) in byUnit) {
                actions.getOrPut(unit) { mutableListOf() } += unitMigrationAction(unit, toRemove, guardsByUnit[unit].orEmpty())
            }
        }
    }

    private fun subscribedListeners(simpleEventName: String, expectedTypes: Set<String>, unboundMessage: String, duplicateMessage: String): List<Pair<CompilationUnit, MethodDeclaration>> {
        val methods = units.flatMap { unit -> unit.findAll(MethodDeclaration::class.java).map { unit to it } }
            .filter { (_, method) -> method.parameters.size == 1 && method.parameters.single().type.asString().substringAfterLast('.') == simpleEventName }
        methods.forEach { (_, method) ->
            require(typeName(method.parameters.single().type) in expectedTypes) { "$unboundMessage: ${method.parameters.single()}" }
        }
        val subscribed = methods.filter { (_, method) -> annotated(method, SUBSCRIBE_EVENT) }
        if (subscribed.size > 1) {
            throw IllegalArgumentException("$duplicateMessage: ${subscribed.joinToString { it.second.nameAsString }}")
        }
        return subscribed
    }

    private fun unsubscribedMethods(simpleEventName: String, expectedTypes: Set<String>, unboundMessage: String): List<MethodDeclaration> =
        units.flatMap { unit -> unit.findAll(MethodDeclaration::class.java) }
            .filter { method -> method.parameters.size == 1 && method.parameters.single().type.asString().substringAfterLast('.') == simpleEventName }
            .onEach { method -> require(typeName(method.parameters.single().type) in expectedTypes) { "$unboundMessage: ${method.parameters.single()}" } }
            .filterNot { annotated(it, SUBSCRIBE_EVENT) }

    private fun validatedListener(pair: Pair<CompilationUnit, MethodDeclaration>, label: String): Listener {
        val (unit, method) = pair
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            ?: throw IllegalArgumentException("$label listener is not enclosed by a class: $method")
        require(method.isStatic && annotated(owner, EVENT_BUS_SUBSCRIBERS)) {
            "$label listener is not a static @SubscribeEvent method of an @EventBusSubscriber class: $method"
        }
        return Listener(unit, method, owner)
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()

    fun generated(): Map<Path, String> = renderedResources()

    private fun renderedResources(): Map<Path, String> {
        val result = linkedMapOf<Path, String>()
        result.putAll(definitions)
        for ((file, values) in memberships) result[file] = tag(file, values)
        for ((file, content) in result) {
            if (file.extension == "json") {
                require(!file.exists() || file.readText() == content) {
                    "Generated villager trade resource conflicts with an input file: $file"
                }
            }
        }
        return result
    }

    fun notes(): List<ReportNote> = noteList.toList()

    private fun registerGuard(owner: ClassOrInterfaceDeclaration, clauses: List<Pair<Boolean, Expression>>): Int? {
        if (clauses.isEmpty()) return null
        val ownerQname = owner.fullyQualifiedName.orElse(null)
            ?: throw IllegalArgumentException("Villager trade guard owner has no qualified name: ${owner.nameAsString}")
        require(ownerQname.isNotBlank()) { "Villager trade guard owner cannot be in the default package" }
        guards.firstOrNull {
            it.owner === owner && it.clauses.size == clauses.size &&
                it.clauses.zip(clauses).all { (a, b) -> a.first == b.first && a.second.toString() == b.second.toString() }
        }?.let { return it.id }
        val existingMethods = runCatching { owner.resolve().allMethods.map { it.name }.toSet() }
            .getOrDefault(owner.methods.map { it.nameAsString }.toSet())
        val id = guards.size
        var methodName = "modporterVillagerTradeGuard_$id"
        var suffix = 0
        while (methodName in existingMethods || guards.any { it.owner === owner && it.methodName == methodName }) {
            methodName = "modporterVillagerTradeGuard_${id}_${++suffix}"
        }
        guards += GuardSpec(id, owner, methodName, clauses)
        return id
    }

    private fun isEmptyVoidReturn(stmt: Statement): Boolean {
        val single = when (stmt) {
            is ReturnStmt -> stmt
            is BlockStmt -> stmt.statements.singleOrNull() as? ReturnStmt
            else -> null
        } ?: return false
        return single.expression.isEmpty
    }

    private fun negatedClause(condition: Expression): Pair<Boolean, Expression> {
        val inner = unwrap(condition)
        return if (inner is UnaryExpr && inner.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT) {
            false to unwrap(inner.expression)
        } else {
            true to inner
        }
    }

    private fun isPureRuntimeGuard(expr: Expression, localNames: Set<String>): Boolean {
        val value = unwrap(expr)
        if (value is BooleanLiteralExpr) return true
        if (value is UnaryExpr && value.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT) {
            return isPureRuntimeGuard(value.expression, localNames)
        }
        if (value is BinaryExpr) {
            return when (value.operator) {
                BinaryExpr.Operator.AND, BinaryExpr.Operator.OR ->
                    isPureRuntimeGuard(value.left, localNames) && isPureRuntimeGuard(value.right, localNames)
                BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS ->
                    isPureScalarOperand(value.left, localNames) && isPureScalarOperand(value.right, localNames)
                else -> false
            }
        }
        return isPureBooleanSource(value, localNames)
    }

    private fun isPureScalarOperand(expr: Expression, localNames: Set<String>): Boolean {
        val value = unwrap(expr)
        return when (value) {
            is LiteralExpr -> true
            is NameExpr -> value.nameAsString !in localNames && runCatching {
                val resolved = value.resolve()
                resolved.isField && resolved.asField().isStatic && resolved.asField().declaringType().qualifiedName !in EVENTS
            }.getOrDefault(false)
            is FieldAccessExpr -> value.findAll(NameExpr::class.java).none { it.nameAsString in localNames } && runCatching {
                val resolved = value.resolve()
                resolved.isField && resolved.asField().isStatic && resolved.asField().declaringType().qualifiedName !in EVENTS
            }.getOrDefault(false)
            else -> isPureBooleanSource(value, localNames)
        }
    }

    private fun isPureBooleanSource(expr: Expression, localNames: Set<String>): Boolean {
        val value = unwrap(expr)
        if (value.findAll(NameExpr::class.java).any { it.nameAsString in localNames }) return false
        when (value) {
            is NameExpr, is FieldAccessExpr -> {
                val resolved = runCatching {
                    if (value is NameExpr) value.resolve() else (value as FieldAccessExpr).resolve()
                }.getOrNull() ?: return false
                if (!resolved.isField || !resolved.asField().isStatic) return false
                val typeDesc = runCatching { resolved.asField().type.describe() }.getOrNull() ?: return false
                return typeDesc in BOOLEAN_TYPES
            }
            is MethodCallExpr -> {
                if (value.arguments.isNotEmpty() || value.nameAsString in RNG_METHOD_NAMES) return false
                val scope = value.scope.orElse(null)
                if (scope != null && !isPureStaticReceiver(scope, localNames)) return false
                val resolved = runCatching { value.resolve() }.getOrNull() ?: return false
                val owner = runCatching { resolved.declaringType().qualifiedName }.getOrNull()
                if (owner in EVENTS || owner in RNG_OWNERS) return false
                val exprType = runCatching { value.calculateResolvedType().describe() }.getOrNull()
                val retType = runCatching { resolved.returnType.describe() }.getOrNull()
                return (exprType ?: retType) in BOOLEAN_TYPES
            }
            else -> return false
        }
    }

    private fun isPureStaticReceiver(expr: Expression, localNames: Set<String>): Boolean {
        val value = unwrap(expr)
        if (value is TypeExpr) return true
        if (value !is NameExpr && value !is FieldAccessExpr) return false
        if (value.findAll(NameExpr::class.java).any { it.nameAsString in localNames }) return false
        val field = runCatching { if (value is NameExpr) value.resolve() else (value as FieldAccessExpr).resolve() }.getOrNull()
        if (field != null && field.isField) {
            if (!field.asField().isStatic) return false
            val owner = runCatching { field.asField().declaringType().qualifiedName }.getOrNull()
            if (owner in EVENTS || owner in RNG_OWNERS) return false
            val scope = (value as? FieldAccessExpr)?.scope
            return scope == null || isPureStaticReceiver(scope, localNames)
        }
        val asType = runCatching { value.calculateResolvedType() }.getOrNull()
        if (asType != null) return true
        // When static class NameExpr cannot resolve directly as a value, verify it is not a local/event/instance field.
        if (value is FieldAccessExpr) return isPureStaticReceiver(value.scope, localNames)
        return field == null
    }

    private fun methodMutatesLocal(method: MethodDeclaration, name: String): Boolean =
        method.findAll(AssignExpr::class.java).any {
            val t = unwrap(it.target)
            t is NameExpr && t.nameAsString == name
        } || method.findAll(UnaryExpr::class.java).any {
            val t = unwrap(it.expression)
            t is NameExpr && t.nameAsString == name && it.operator in setOf(
                UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
                UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT
            )
        }

    private fun nullCheckedAlias(condition: Expression, aliases: Set<String>, wantNull: Boolean): NameExpr? {
        val binary = unwrap(condition) as? BinaryExpr ?: return null
        val expectedOp = if (wantNull) BinaryExpr.Operator.EQUALS else BinaryExpr.Operator.NOT_EQUALS
        if (binary.operator != expectedOp) return null
        val left = unwrap(binary.left)
        val right = unwrap(binary.right)
        return when {
            left is NullLiteralExpr && right is NameExpr && right.nameAsString in aliases -> right
            right is NullLiteralExpr && left is NameExpr && left.nameAsString in aliases -> left
            else -> null
        }
    }

    private fun parseVillager(listener: Listener, registry: Neo2612RegistryIds): List<Trade> {
        val method = listener.method
        require(method.type.isVoidType && method.parameters.size == 1) { "Villager trade listener signature is not a single-event void method: $method" }
        val event = method.parameters.single().nameAsString
        val body = method.body.orElse(null) ?: throw IllegalArgumentException("Villager trade listener has no body: $method")
        val tradesAliases = linkedSetOf<String>()
        val professionAliases = linkedSetOf<String>()
        val keyAliases = linkedSetOf<String>()
        val consumedTradesRefs = Collections.newSetFromMap(IdentityHashMap<NameExpr, Boolean>())
        val consumedProfRefs = Collections.newSetFromMap(IdentityHashMap<NameExpr, Boolean>())
        val consumedKeyRefs = Collections.newSetFromMap(IdentityHashMap<NameExpr, Boolean>())
        val result = mutableListOf<Trade>()

        fun allLocalNames(): Set<String> = tradesAliases + professionAliases + keyAliases + event

        fun walkBlock(statements: List<Statement>, initialGuards: List<Pair<Boolean, Expression>>, topLevel: Boolean) {
            var activeGuards = initialGuards
            for (idx in statements.indices) {
                val stmt = statements[idx]
                when (stmt) {
                    is ExpressionStmt -> {
                        val decl = stmt.expression as? VariableDeclarationExpr
                        if (decl != null && decl.variables.size == 1) {
                            val variable = decl.variables.single()
                            val name = variable.nameAsString
                            val init = variable.initializer.orElse(null)?.let(::unwrap)
                            require(name !in allLocalNames() && !methodMutatesLocal(method, name)) {
                                "Villager trade listener redeclares or mutates local $name: $method"
                            }
                            if (init is MethodCallExpr && init.nameAsString == "getTrades" && init.arguments.isEmpty() &&
                                (init.scope.orElse(null)?.let(::unwrap) as? NameExpr)?.nameAsString == event &&
                                methodOwner(init) in EVENTS &&
                                runCatching { variable.type.resolve().describe() }.getOrNull() == TRADE_MAP) {
                                tradesAliases += name
                                continue
                            }
                            if (eventType(init, event, professionAliases, consumedProfRefs) &&
                                runCatching { variable.type.resolve().describe() }.getOrNull() in PROFESSION_OWNERS) {
                                professionAliases += name
                                continue
                            }
                            if (init != null && isProfessionRegistryKeyLookup(init, event, professionAliases, consumedProfRefs) &&
                                runCatching { variable.type.resolve().describe() }.getOrNull() in RESOURCE_LOCATION_TYPES) {
                                keyAliases += name
                                continue
                            }
                        }
                        throw IllegalArgumentException("Villager trade listener contains effects outside independent profession if-statements: $method")
                    }
                    is IfStmt -> {
                        if (stmt.elseStmt.isPresent) {
                            throw IllegalArgumentException("Villager trade profession branch has an else path: $stmt")
                        }
                        val nullChecked = nullCheckedAlias(stmt.condition, professionAliases + keyAliases, wantNull = true)
                        if (nullChecked != null && isEmptyVoidReturn(stmt.thenStmt)) {
                            if (nullChecked.nameAsString in keyAliases) consumedKeyRefs += nullChecked
                            else consumedProfRefs += nullChecked
                            continue
                        }
                        val nonNullChecked = nullCheckedAlias(stmt.condition, professionAliases + keyAliases, wantNull = false)
                        if (nonNullChecked != null) {
                            if (nonNullChecked.nameAsString in keyAliases) consumedKeyRefs += nonNullChecked
                            else consumedProfRefs += nonNullChecked
                            val inner = stmt.thenStmt as? BlockStmt
                                ?: throw IllegalArgumentException("Villager trade null-guard branch is not a block: $stmt")
                            walkBlock(inner.statements, activeGuards, topLevel = false)
                            continue
                        }
                        if (isEmptyVoidReturn(stmt.thenStmt)) {
                            require(isPureRuntimeGuard(stmt.condition, allLocalNames())) {
                                "Villager trade listener contains effects outside independent profession if-statements: $method"
                            }
                            require(idx < statements.lastIndex) {
                                "Villager trade listener has trailing early-return guard with no trades: $stmt"
                            }
                            activeGuards = activeGuards + negatedClause(stmt.condition)
                            continue
                        }
                        if (isPureRuntimeGuard(stmt.condition, allLocalNames())) {
                            val inner = stmt.thenStmt as? BlockStmt
                                ?: throw IllegalArgumentException("Villager trade guard branch is not a block: $stmt")
                            walkBlock(inner.statements, activeGuards + (false to unwrap(stmt.condition)), topLevel = false)
                            continue
                        }
                        result += parseIf(
                            stmt, event, registry, listener.owner, tradesAliases, consumedTradesRefs,
                            professionAliases, consumedProfRefs, keyAliases, consumedKeyRefs,
                            activeGuards, allLocalNames()
                        )
                    }
                    else -> throw IllegalArgumentException("Villager trade listener contains effects outside independent profession if-statements: $method")
                }
            }
            if (topLevel) {
                require(result.isNotEmpty()) {
                    "Villager trade listener contains effects outside independent profession if-statements: $method"
                }
            }
        }
        require(body.statements.isNotEmpty()) {
            "Villager trade listener contains effects outside independent profession if-statements: $method"
        }
        walkBlock(body.statements, emptyList(), topLevel = true)
        require(body.findAll(NameExpr::class.java).filter { it.nameAsString in tradesAliases }.all { it in consumedTradesRefs }) {
            "Villager trade map alias escapes or is used outside level lookups: $method"
        }
        require(body.findAll(NameExpr::class.java).filter { it.nameAsString in professionAliases }.all { it in consumedProfRefs }) {
            "Villager trade profession alias escapes or is used outside profession checks: $method"
        }
        require(body.findAll(NameExpr::class.java).filter { it.nameAsString in keyAliases }.all { it in consumedKeyRefs }) {
            "Villager trade profession key alias escapes or is used outside key checks: $method"
        }
        return result
    }

    private fun parseIf(
        statement: IfStmt,
        event: String,
        registry: Neo2612RegistryIds,
        owner: ClassOrInterfaceDeclaration,
        tradesAliases: Set<String>,
        consumedTradesRefs: MutableSet<NameExpr>,
        professionAliases: Set<String>,
        consumedProfRefs: MutableSet<NameExpr>,
        keyAliases: Set<String>,
        consumedKeyRefs: MutableSet<NameExpr>,
        activeGuards: List<Pair<Boolean, Expression>>,
        localNames: Set<String>
    ): List<Trade> {
        require(statement.elseStmt.isEmpty) { "Villager trade profession branch has an else path: $statement" }
        val profession = profession(statement.condition, event, professionAliases, consumedProfRefs, keyAliases, consumedKeyRefs)
        val block = statement.thenStmt as? BlockStmt
            ?: throw IllegalArgumentException("Villager trade profession branch is not a block: $statement")
        require(block.statements.isNotEmpty()) { "Villager trade branch is not exactly one list alias and one append: $block" }
        return parseProfessionStatements(block.statements, profession, event, registry, owner, tradesAliases, consumedTradesRefs, activeGuards, localNames)
    }

    private fun parseProfessionStatements(
        statements: List<Statement>,
        profession: String,
        event: String,
        registry: Neo2612RegistryIds,
        owner: ClassOrInterfaceDeclaration,
        tradesAliases: Set<String>,
        consumedTradesRefs: MutableSet<NameExpr>,
        activeGuards: List<Pair<Boolean, Expression>>,
        localNames: Set<String>
    ): List<Trade> {
        val firstDecl = (statements[0] as? ExpressionStmt)?.expression as? VariableDeclarationExpr
        if (firstDecl != null) {
            require(statements.size >= 2) { "Villager trade branch is not exactly one list alias and one append: $statements" }
            require(firstDecl.variables.size == 1) { "Villager trade list alias declares several variables: $firstDecl" }
            val variable = firstDecl.variables.single()
            require(runCatching { variable.type.resolve().describe() }.getOrNull() == TRADE_LIST) {
                "Villager trade alias is not List<VillagerTrades.ItemListing>: $variable"
            }
            val level = tradeLevel(variable.initializer.orElse(null), event, tradesAliases, consumedTradesRefs)
            val guardId = registerGuard(owner, activeGuards)
            val appends = statements.drop(1).map { stmt ->
                val append = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr
                    ?: throw IllegalArgumentException("Villager trade branch does not end with a list append: $statements")
                require(append.nameAsString == "add" && append.arguments.size == 1 && methodOwner(append) == "java.util.List" &&
                    (append.scope.orElse(null)?.let(::unwrap) as? NameExpr)?.nameAsString == variable.nameAsString) {
                    "Villager trade branch does not append to its local list alias: $append"
                }
                append.getArgument(0)
            }
            require(statements.sumOf { s -> s.findAll(NameExpr::class.java).count { it.nameAsString == variable.nameAsString } } == appends.size) {
                "Villager trade list alias escapes or is used outside list appends: ${variable.nameAsString}"
            }
            return appends.map { parseListing(ProfessionLevel(profession, level), it, registry, guardId = guardId) }
        }
        val trades = mutableListOf<Trade>()
        var currentGuards = activeGuards
        for (idx in statements.indices) {
            val stmt = statements[idx]
            if (stmt is IfStmt) {
                require(stmt.elseStmt.isEmpty) { "Villager trade guard inside profession branch has an else path: $stmt" }
                if (isEmptyVoidReturn(stmt.thenStmt)) {
                    require(isPureRuntimeGuard(stmt.condition, localNames) && idx < statements.lastIndex) {
                        "Villager trade guard inside profession branch is not a valid early return: $stmt"
                    }
                    currentGuards = currentGuards + negatedClause(stmt.condition)
                    continue
                }
                require(isPureRuntimeGuard(stmt.condition, localNames)) {
                    "Villager trade nested condition is not a pure runtime guard: $stmt"
                }
                val inner = stmt.thenStmt as? BlockStmt
                    ?: throw IllegalArgumentException("Villager trade guard branch is not a block: $stmt")
                trades += parseProfessionStatements(inner.statements, profession, event, registry, owner, tradesAliases, consumedTradesRefs, currentGuards + (false to unwrap(stmt.condition)), localNames)
                continue
            }
            val append = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr
                ?: throw IllegalArgumentException("Villager trade branch is not exactly one list alias and one append: $stmt")
            require(append.nameAsString == "add" && append.arguments.size == 1 && methodOwner(append) == "java.util.List") {
                "Villager trade branch is not exactly one list alias and one append: $stmt"
            }
            val level = tradeLevel(append.scope.orElse(null), event, tradesAliases, consumedTradesRefs)
            val guardId = registerGuard(owner, currentGuards)
            trades += parseListing(ProfessionLevel(profession, level), append.getArgument(0), registry, guardId = guardId)
        }
        return trades
    }

    private fun parseWanderer(listener: Listener, registry: Neo2612RegistryIds): List<Trade> {
        val method = listener.method
        require(method.type.isVoidType && method.parameters.size == 1) { "Wanderer trade listener signature is not a single-event void method: $method" }
        val event = method.parameters.single().nameAsString
        val body = method.body.orElse(null) ?: throw IllegalArgumentException("Wanderer trade listener has no body: $method")
        require(body.statements.isNotEmpty()) { "Wanderer trade listener has an empty body: $method" }
        val aliases = linkedMapOf<String, String>()
        val aliasUses = linkedMapOf<String, Int>()
        val trades = mutableListOf<Trade>()
        fun walkWanderer(statements: List<Statement>, initialGuards: List<Pair<Boolean, Expression>>) {
            var currentGuards = initialGuards
            for (idx in statements.indices) {
                val stmt = statements[idx]
                if (stmt is IfStmt) {
                    require(stmt.elseStmt.isEmpty) { "Wanderer trade guard branch has an else path: $stmt" }
                    if (isEmptyVoidReturn(stmt.thenStmt)) {
                        require(isPureRuntimeGuard(stmt.condition, aliases.keys + event) && idx < statements.lastIndex) {
                            "Wanderer trade listener contains unsupported statement: $stmt"
                        }
                        currentGuards = currentGuards + negatedClause(stmt.condition)
                        continue
                    }
                    require(isPureRuntimeGuard(stmt.condition, aliases.keys + event)) {
                        "Wanderer trade listener contains unsupported statement: $stmt"
                    }
                    val inner = stmt.thenStmt as? BlockStmt
                        ?: throw IllegalArgumentException("Wanderer trade guard branch is not a block: $stmt")
                    walkWanderer(inner.statements, currentGuards + (false to unwrap(stmt.condition)))
                    continue
                }
                val expr = (stmt as? ExpressionStmt)?.expression
                    ?: throw IllegalArgumentException("Wanderer trade listener contains non-expression statements: $stmt")
                when (expr) {
                    is VariableDeclarationExpr -> {
                        require(expr.variables.size == 1) { "Wanderer trade list alias declares several variables: $expr" }
                        val variable = expr.variables.single()
                        val name = variable.nameAsString
                        require(name !in aliases && name != event && !methodMutatesLocal(method, name)) {
                            "Wanderer trade list alias redeclared or mutated: $name"
                        }
                        require(runCatching { variable.type.resolve().describe() }.getOrNull() == TRADE_LIST) {
                            "Wanderer trade alias is not List<VillagerTrades.ItemListing>: $variable"
                        }
                        aliases[name] = wandererPool(variable.initializer.orElse(null), event)
                        aliasUses[name] = 0
                    }
                    is MethodCallExpr -> {
                        require(expr.nameAsString == "add" && expr.arguments.size == 1 && methodOwner(expr) == "java.util.List") {
                            "Wanderer trade statement is not a list append: $expr"
                        }
                        val scope = expr.scope.orElse(null)?.let(::unwrap)
                        val pool = if (scope is NameExpr && scope.nameAsString in aliases) {
                            aliasUses[scope.nameAsString] = aliasUses.getValue(scope.nameAsString) + 1
                            aliases.getValue(scope.nameAsString)
                        } else {
                            wandererPool(scope, event)
                        }
                        val guardId = registerGuard(listener.owner, currentGuards)
                        trades += parseListing(WandererPool(pool), expr.getArgument(0), registry, guardId = guardId)
                    }
                    else -> throw IllegalArgumentException("Wanderer trade listener contains unsupported statement: $stmt")
                }
            }
        }
        walkWanderer(body.statements, emptyList())
        for ((name, uses) in aliasUses) {
            require(uses >= 1 && body.findAll(NameExpr::class.java).count { it.nameAsString == name } == uses) {
                "Wanderer trade list alias escapes or is unused: $name"
            }
        }
        return trades
    }

    private fun wandererPool(expression: Expression?, event: String): String {
        val call = expression?.let(::unwrap) as? MethodCallExpr
            ?: throw IllegalArgumentException("Wanderer trade target does not call event pool getter: $expression")
        require(call.arguments.isEmpty() && (call.scope.orElse(null)?.let(::unwrap) as? NameExpr)?.nameAsString == event && methodOwner(call) == WANDERER_EVENT) {
            "Wanderer trade target does not read the listener event: $call"
        }
        return when (call.nameAsString) {
            "getGenericTrades" -> "common"
            "getRareTrades" -> "uncommon"
            else -> throw IllegalArgumentException("Wanderer trade target is neither getGenericTrades() nor getRareTrades(): $call")
        }
    }

    private fun resolveEnv(expression: Expression, env: Map<String, Expression>): Expression {
        val value = unwrap(expression)
        return if (value is NameExpr && value.nameAsString in env) env.getValue(value.nameAsString) else value
    }

    private fun sourceListingHelper(call: MethodCallExpr): MethodDeclaration? {
        runCatching { call.resolve().toAst().orElse(null) as? MethodDeclaration }.getOrNull()?.let { resolved ->
            if (resolved.findAncestor(CompilationUnit::class.java).orElse(null) in units) return resolved
            return null
        }
        if (call.scope.isPresent) return null
        val owner = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        return owner.methods.filter {
            it.isStatic && it.nameAsString == call.nameAsString && it.parameters.none { p -> p.isVarArgs } && it.parameters.size == call.arguments.size
        }.singleOrNull()
    }

    private fun parseListing(target: Target, expression: Expression, registry: Neo2612RegistryIds,
                             env: Map<String, Expression> = emptyMap(), depth: Int = 0, guardId: Int? = null): Trade {
        val listing = resolveEnv(expression, env)
        if (listing is ObjectCreationExpr) {
            val type = runCatching { listing.type.resolve().asReferenceType().qualifiedName }.getOrNull()
            require(type == BASIC_LISTING && listing.arguments.size in 4..6) {
                "Villager trade append is not a supported BasicItemListing construction: $listing"
            }
            val wants: Stack
            val additional: Stack?
            val gives: Stack
            val maxUses: Int
            val xp: Int
            val multiplier: BigDecimal
            when (listing.arguments.size) {
                6 -> {
                    wants = stack(listing.getArgument(0), registry, listing, env)
                    additional = optionalStack(listing.getArgument(1), registry, listing, env)
                    gives = stack(listing.getArgument(2), registry, listing, env)
                    maxUses = integer(listing.getArgument(3), "max uses", env)
                    xp = integer(listing.getArgument(4), "villager XP", env)
                    multiplier = decimal(listing.getArgument(5), "price multiplier", env)
                }
                5 -> {
                    val a0 = resolveEnv(listing.getArgument(0), env)
                    wants = if (a0 is IntegerLiteralExpr || a0 is LongLiteralExpr) {
                        emeraldStack(a0, env)
                    } else {
                        stack(a0, registry, listing, env)
                    }
                    additional = null
                    gives = stack(listing.getArgument(1), registry, listing, env)
                    maxUses = integer(listing.getArgument(2), "max uses", env)
                    xp = integer(listing.getArgument(3), "villager XP", env)
                    multiplier = decimal(listing.getArgument(4), "price multiplier", env)
                }
                else -> {
                    wants = emeraldStack(listing.getArgument(0), env)
                    additional = null
                    gives = stack(listing.getArgument(1), registry, listing, env)
                    maxUses = integer(listing.getArgument(2), "max uses", env)
                    xp = integer(listing.getArgument(3), "villager XP", env)
                    multiplier = BigDecimal("1.0")
                }
            }
            require(maxUses >= 1) { "Villager trade max uses is below one: $listing" }
            require(xp >= 0) { "Villager trade XP is negative: $listing" }
            require(multiplier >= BigDecimal.ZERO) { "Villager trade price multiplier is negative: $listing" }
            return Trade(target, wants, additional, gives, maxUses, xp, multiplier, guardId)
        }
        if (listing is MethodCallExpr) {
            require(depth < 4) { "Villager trade helper nesting exceeds maximum depth: $listing" }
            val helper = sourceListingHelper(listing)
                ?: throw IllegalArgumentException("Villager trade append is neither BasicItemListing nor pure MerchantOffer lambda: $listing")
            require(helper.isStatic && helper.parameters.none { it.isVarArgs } && helper.parameters.size == listing.arguments.size) {
                "Villager trade helper is not a static fixed-arity method: $helper"
            }
            val retType = runCatching { helper.type.resolve().describe() }.getOrNull()
            require(retType == BASIC_LISTING || retType == ITEM_LISTING) {
                "Villager trade helper does not return BasicItemListing or ItemListing: $helper"
            }
            require(!Neo2612LibraryClientContracts.isLibrary(project) || (!helper.isPublic && !helper.isProtected)) {
                "Public library villager trade helper cannot be removed: $helper"
            }
            for (param in helper.parameters) {
                require(!methodMutatesLocal(helper, param.nameAsString)) {
                    "Villager trade helper mutates parameter ${param.nameAsString}: $helper"
                }
            }
            val retExpr = (helper.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                ?: throw IllegalArgumentException("Villager trade helper body is not a single return expression: $helper")
            if (consumedHelperSet.add(helper)) {
                val unit = helper.findCompilationUnit().orElseThrow()
                val owner = helper.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
                consumedHelpers += Listener(unit, helper, owner)
            }
            val nextEnv = helper.parameters.mapIndexed { idx, param ->
                param.nameAsString to resolveEnv(listing.getArgument(idx), env)
            }.toMap()
            return parseListing(target, retExpr, registry, nextEnv, depth + 1, guardId)
        }
        val lambda = listing as? LambdaExpr
            ?: throw IllegalArgumentException("Villager trade append is neither BasicItemListing nor pure MerchantOffer lambda: $listing")
        require(lambda.parameters.size == 2) { "Villager trade lambda does not take 2 ItemListing parameters: $lambda" }
        val paramNames = lambda.parameters.map { it.nameAsString }.toSet()
        val rawBodyExpr = when (val body = lambda.body) {
            is ExpressionStmt -> body.expression
            is BlockStmt -> (body.statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
            else -> null
        } ?: throw IllegalArgumentException("Villager trade lambda body is not a single MerchantOffer return expression: $lambda")
        require(rawBodyExpr.findAll(SimpleName::class.java).none { it.identifier in paramNames }) {
            "Villager trade lambda uses runtime entity/random parameters and is not data-driven: $lambda"
        }
        val offer = unwrap(rawBodyExpr) as? ObjectCreationExpr
            ?: throw IllegalArgumentException("Villager trade lambda does not construct a MerchantOffer: $lambda")
        require(runCatching { offer.type.resolve().asReferenceType().qualifiedName }.getOrNull() == MERCHANT_OFFER && offer.arguments.size in 5..6) {
            "Villager trade lambda is not a 5- or 6-argument MerchantOffer construction: $offer"
        }
        val wants = itemCost(offer.getArgument(0), registry, offer, env)
        val additional: Stack?
        val gives: Stack
        val maxUses: Int
        val xp: Int
        val multiplier: BigDecimal
        if (offer.arguments.size == 5) {
            additional = null
            gives = stack(offer.getArgument(1), registry, offer, env)
            maxUses = integer(offer.getArgument(2), "max uses", env)
            xp = integer(offer.getArgument(3), "villager XP", env)
            multiplier = decimal(offer.getArgument(4), "price multiplier", env)
        } else {
            additional = optionalItemCost(offer.getArgument(1), registry, offer, env)
            gives = stack(offer.getArgument(2), registry, offer, env)
            maxUses = integer(offer.getArgument(3), "max uses", env)
            xp = integer(offer.getArgument(4), "villager XP", env)
            multiplier = decimal(offer.getArgument(5), "price multiplier", env)
        }
        require(maxUses >= 1) { "Villager trade max uses is below one: $offer" }
        require(xp >= 0) { "Villager trade XP is negative: $offer" }
        require(multiplier >= BigDecimal.ZERO) { "Villager trade price multiplier is negative: $offer" }
        return Trade(target, wants, additional, gives, maxUses, xp, multiplier, guardId)
    }

    private fun emeraldStack(expression: Expression, env: Map<String, Expression> = emptyMap()): Stack {
        val count = integer(expression, "emerald count", env)
        require(count in 1..64) { "Villager trade emerald count $count exceeds max stack 64: $expression" }
        return Stack(Neo2612RegistryIds.Item("minecraft:emerald", 64), count)
    }

    private fun optionalStack(expression: Expression, registry: Neo2612RegistryIds, where: Any, env: Map<String, Expression> = emptyMap()): Stack? {
        val value = resolveEnv(expression, env)
        if (value is FieldAccessExpr && value.nameAsString == "EMPTY") {
            val resolved = runCatching { value.resolve() }.getOrNull()
            if (resolved != null && resolved.isField && resolved.asField().isStatic && resolved.asField().declaringType().qualifiedName == ITEM_STACK) {
                return null
            }
        }
        return stack(value, registry, where, env)
    }

    private fun itemCost(expression: Expression, registry: Neo2612RegistryIds, where: Any, env: Map<String, Expression> = emptyMap()): Stack {
        val creation = resolveEnv(expression, env) as? ObjectCreationExpr
            ?: throw IllegalArgumentException("MerchantOffer cost is not a direct ItemCost construction: $expression")
        require(runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() == ITEM_COST && creation.arguments.size in 1..2) {
            "MerchantOffer cost is not new ItemCost(item) or new ItemCost(item, literalCount): $creation"
        }
        val item = registry.item(resolveEnv(creation.getArgument(0), env), where)
        val count = if (creation.arguments.size == 1) 1 else integer(creation.getArgument(1), "item count", env)
        require(count in 1..item.maxStack) {
            "Villager trade count $count exceeds ${item.id}'s source-proven maximum stack ${item.maxStack}: $creation"
        }
        return Stack(item, count)
    }

    private fun optionalItemCost(expression: Expression, registry: Neo2612RegistryIds, where: Any, env: Map<String, Expression> = emptyMap()): Stack? {
        val call = resolveEnv(expression, env) as? MethodCallExpr
            ?: throw IllegalArgumentException("MerchantOffer optional cost is not Optional.empty()/of(...): $expression")
        require(methodOwner(call) == "java.util.Optional") {
            "MerchantOffer optional cost is not a java.util.Optional factory call: $call"
        }
        return when {
            call.nameAsString == "empty" && call.arguments.isEmpty() -> null
            call.nameAsString == "of" && call.arguments.size == 1 -> itemCost(call.getArgument(0), registry, where, env)
            else -> throw IllegalArgumentException("MerchantOffer optional cost must be Optional.empty() or Optional.of(ItemCost): $call")
        }
    }

    private fun isProfessionRegistryKeyLookup(
        expression: Expression?,
        event: String,
        professionAliases: Set<String>,
        consumedProfRefs: MutableSet<NameExpr>
    ): Boolean {
        val call = expression?.let(::unwrap) as? MethodCallExpr ?: return false
        if (call.nameAsString != "getKey" || call.arguments.size != 1) return false
        val scope = call.scope.orElse(null)?.let(::unwrap) ?: return false
        val resolvedField = when (scope) {
            is NameExpr -> runCatching { scope.resolve() }.getOrNull()
            is FieldAccessExpr -> runCatching { scope.resolve() }.getOrNull()
            else -> null
        }
        if (resolvedField == null || !resolvedField.isField || !resolvedField.asField().isStatic) return false
        val owner = "${resolvedField.asField().declaringType().qualifiedName}.${resolvedField.name}"
        if (owner != "$BUILT_IN_REGISTRIES.VILLAGER_PROFESSION") return false
        return eventType(call.getArgument(0), event, professionAliases, consumedProfRefs)
    }

    private fun professionKeyExpr(
        expression: Expression?,
        event: String,
        professionAliases: Set<String>,
        consumedProfRefs: MutableSet<NameExpr>,
        keyAliases: Set<String>,
        consumedKeyRefs: MutableSet<NameExpr>
    ): Boolean {
        val value = expression?.let(::unwrap) ?: return false
        if (value is NameExpr && value.nameAsString in keyAliases) {
            consumedKeyRefs += value
            return true
        }
        return isProfessionRegistryKeyLookup(value, event, professionAliases, consumedProfRefs)
    }

    private fun vanillaResourceLocationPath(expression: Expression): String? {
        val call = unwrap(expression) as? MethodCallExpr ?: return null
        if (methodOwner(call) !in RESOURCE_LOCATION_TYPES) return null
        val path = when {
            call.nameAsString == "withDefaultNamespace" && call.arguments.size == 1 ->
                (unwrap(call.getArgument(0)) as? StringLiteralExpr)?.asString()
            call.nameAsString == "fromNamespaceAndPath" && call.arguments.size == 2 -> {
                val ns = (unwrap(call.getArgument(0)) as? StringLiteralExpr)?.asString()
                val p = (unwrap(call.getArgument(1)) as? StringLiteralExpr)?.asString()
                if (ns == "minecraft") p else null
            }
            call.nameAsString == "parse" && call.arguments.size == 1 -> {
                val raw = (unwrap(call.getArgument(0)) as? StringLiteralExpr)?.asString() ?: return null
                if (':' in raw) raw.substringAfter(':').takeIf { raw.substringBefore(':') == "minecraft" } else raw
            }
            else -> null
        } ?: return null
        return path.takeIf { it.uppercase() in PROFESSIONS }
    }

    private fun profession(
        condition: Expression,
        event: String,
        professionAliases: Set<String>,
        consumedProfRefs: MutableSet<NameExpr>,
        keyAliases: Set<String>,
        consumedKeyRefs: MutableSet<NameExpr>
    ): String {
        val cond = unwrap(condition)
        if (cond is MethodCallExpr && cond.nameAsString == "equals" && cond.arguments.size == 1 && cond.scope.isPresent) {
            val receiver = unwrap(cond.scope.get())
            val arg = unwrap(cond.getArgument(0))
            fun matchGetPathEquals(first: Expression, second: Expression): String? {
                val pathCall = first as? MethodCallExpr ?: return null
                val lit = second as? StringLiteralExpr ?: return null
                if (pathCall.nameAsString != "getPath" || pathCall.arguments.isNotEmpty() || !pathCall.scope.isPresent) return null
                if (methodOwner(pathCall) !in RESOURCE_LOCATION_TYPES) return null
                if (!professionKeyExpr(pathCall.scope.get(), event, professionAliases, consumedProfRefs, keyAliases, consumedKeyRefs)) return null
                val name = lit.asString()
                require(name.uppercase() in PROFESSIONS) {
                    "Villager trade guard has non-vanilla profession path: $name"
                }
                usedGetPathProfessionMatch = true
                return name
            }
            matchGetPathEquals(receiver, arg)?.let { return it }
            matchGetPathEquals(arg, receiver)?.let { return it }

            fun matchLocEquals(keySide: Expression, locSide: Expression): String? {
                val path = vanillaResourceLocationPath(locSide) ?: return null
                if (!professionKeyExpr(keySide, event, professionAliases, consumedProfRefs, keyAliases, consumedKeyRefs)) return null
                return path
            }
            matchLocEquals(receiver, arg)?.let { return it }
            matchLocEquals(arg, receiver)?.let { return it }
        }
        val binary = cond as? BinaryExpr
            ?: throw IllegalArgumentException("Villager trade profession guard is not an equality: $condition")
        require(binary.operator == BinaryExpr.Operator.EQUALS) { "Villager trade profession guard is not ==: $condition" }
        val leftCall = eventType(binary.left, event, professionAliases, consumedProfRefs)
        val rightCall = eventType(binary.right, event, professionAliases, consumedProfRefs)
        require(leftCall.xor(rightCall)) { "Villager trade profession guard does not compare the event type exactly once: $condition" }
        val constant = unwrap(if (leftCall) binary.right else binary.left)
        val resolved = when (constant) {
            is NameExpr -> runCatching { constant.resolve() }.getOrNull()
            is FieldAccessExpr -> runCatching { constant.resolve() }.getOrNull()
            else -> null
        }
        require(resolved != null && resolved.isField && resolved.asField().isStatic &&
            resolved.asField().declaringType().qualifiedName in PROFESSION_OWNERS && resolved.name in PROFESSIONS) {
            "Villager trade guard has no bound vanilla profession constant: $constant"
        }
        return resolved.name.lowercase()
    }

    private fun eventType(
        expression: Expression?,
        event: String,
        professionAliases: Set<String> = emptySet(),
        consumedProfRefs: MutableSet<NameExpr> = mutableSetOf()
    ): Boolean {
        val value = expression?.let(::unwrap) ?: return false
        if (value is NameExpr && value.nameAsString in professionAliases) {
            consumedProfRefs += value
            return true
        }
        if (value !is MethodCallExpr || value.nameAsString != "getType" || value.arguments.isNotEmpty()) return false
        return (value.scope.orElse(null)?.let(::unwrap) as? NameExpr)?.nameAsString == event && methodOwner(value) in EVENTS
    }

    private fun tradeLevel(
        initializer: Expression?,
        event: String,
        tradesAliases: Set<String> = emptySet(),
        consumedTradesRefs: MutableSet<NameExpr> = mutableSetOf()
    ): Int {
        val get = initializer?.let(::unwrap) as? MethodCallExpr
            ?: throw IllegalArgumentException("Villager trade list alias has no level lookup: $initializer")
        val getter = runCatching { get.resolve() }.getOrNull()
        val getterOwner = getter?.declaringType()?.qualifiedName
        val getterParams = getter?.let { method -> (0 until method.numberOfParams).map { method.getParam(it).type.erasure().describe() } }
        require(get.nameAsString == "get" && get.arguments.size == 1 &&
            (getterOwner == "java.util.Map" && getterParams == listOf("java.lang.Object") ||
                getterOwner in setOf("it.unimi.dsi.fastutil.ints.Int2ObjectMap", "it.unimi.dsi.fastutil.ints.Int2ObjectFunction") && getterParams == listOf("int"))) {
            "Villager trade list alias is not a bound object/primitive map get(level): $get"
        }
        val scope = get.scope.orElse(null)?.let(::unwrap)
        if (scope is NameExpr && scope.nameAsString in tradesAliases) {
            consumedTradesRefs += scope
        } else {
            val trades = scope as? MethodCallExpr
                ?: throw IllegalArgumentException("Villager trade level lookup does not read event.getTrades(): $get")
            require(trades.nameAsString == "getTrades" && trades.arguments.isEmpty() &&
                (trades.scope.orElse(null)?.let(::unwrap) as? NameExpr)?.nameAsString == event && methodOwner(trades) in EVENTS) {
                "Villager trade level lookup does not read the listener event: $get"
            }
        }
        return integer(get.getArgument(0), "villager level").also { require(it in 1..5) { "Villager trade level is outside 1..5: $it" } }
    }

    private fun stack(expression: Expression, registry: Neo2612RegistryIds, where: Any, env: Map<String, Expression> = emptyMap()): Stack {
        val creation = resolveEnv(expression, env) as? ObjectCreationExpr
            ?: throw IllegalArgumentException("Villager trade operand is not a fresh ItemStack: $expression")
        require(runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() == ITEM_STACK && creation.arguments.size in 1..2) {
            "Villager trade operand is not new ItemStack(item) or new ItemStack(item, literalCount): $creation"
        }
        val item = registry.item(resolveEnv(creation.getArgument(0), env), where)
        val count = if (creation.arguments.size == 1) 1 else integer(creation.getArgument(1), "item count", env)
        require(count in 1..item.maxStack) {
            "Villager trade count $count exceeds ${item.id}'s source-proven maximum stack ${item.maxStack}: $creation"
        }
        return Stack(item, count)
    }

    private fun integer(expression: Expression, label: String, env: Map<String, Expression> = emptyMap()): Int {
        val value = decimal(expression, label, env)
        return try { value.intValueExact() } catch (_: ArithmeticException) {
            throw IllegalArgumentException("$label is not an exact integer literal: $expression")
        }
    }

    private fun decimal(expression: Expression, label: String, env: Map<String, Expression> = emptyMap()): BigDecimal {
        val value = resolveEnv(expression, env)
        val text = when (value) {
            is IntegerLiteralExpr, is LongLiteralExpr, is DoubleLiteralExpr -> value.toString()
            is UnaryExpr -> if (value.operator == UnaryExpr.Operator.MINUS &&
                value.expression is LiteralExpr) "-${value.expression}" else null
            is EnclosedExpr -> return decimal(value.inner, label, env)
            else -> null
        } ?: throw IllegalArgumentException("$label is not a numeric literal: $expression")
        val normalized = text.replace("_", "").removeSuffix("f").removeSuffix("F").removeSuffix("d").removeSuffix("D").removeSuffix("l").removeSuffix("L")
        require(normalized.matches(DECIMAL)) { "$label uses a non-decimal or non-finite literal: $expression" }
        return normalized.toBigDecimal()
    }

    private fun rejectEscapes(listeners: List<Listener>) {
        val keptMethods = Collections.newSetFromMap(IdentityHashMap<MethodDeclaration, Boolean>()).apply {
            listeners.forEach { add(it.method) }
            consumedHelpers.forEach { add(it.method) }
        }
        val handlerMethods = listeners.mapTo(Collections.newSetFromMap(IdentityHashMap())) { it.method }
        val ownerMap = listeners.associate { it.owner.fullyQualifiedName.orElse(it.owner.nameAsString) to it.owner }
        for (listener in listeners) {
            val handler = listener.method
            val handlerOwner = listener.owner.fullyQualifiedName.orElse(listener.owner.nameAsString)
            for (unit in units) {
                for (call in unit.findAll(MethodCallExpr::class.java)) {
                    if (call.findAncestor(MethodDeclaration::class.java).orElse(null) === handler) continue
                    val resolved = runCatching { call.resolve() }.getOrNull()
                    require(resolved == null || resolved.declaringType().qualifiedName != handlerOwner || resolved.name != handler.nameAsString || resolved.numberOfParams != 1) {
                        "Villager trade handler is called directly instead of only by the event bus: $call"
                    }
                    if (call.nameAsString in setOf("getMethod", "getDeclaredMethod") && call.arguments.any { it is StringLiteralExpr && it.asString() == handler.nameAsString }) {
                        throw IllegalArgumentException("Villager trade handler is referenced reflectively: $call" )
                    }
                }
                for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                    val resolved = runCatching { reference.resolve() }.getOrNull()
                    require(resolved == null || resolved.declaringType().qualifiedName != handlerOwner || resolved.name != handler.nameAsString || resolved.numberOfParams != 1) {
                        "Villager trade handler has a method reference outside the event bus: $reference"
                    }
                }
            }
        }
        for (helper in consumedHelpers) {
            val helperMethod = helper.method
            val helperOwner = helper.owner.fullyQualifiedName.orElse(helper.owner.nameAsString)
            val arity = helperMethod.parameters.size
            for (unit in units) {
                for (call in unit.findAll(MethodCallExpr::class.java)) {
                    if (call.findAncestor(MethodDeclaration::class.java).orElse(null) in keptMethods) continue
                    val resolved = runCatching { call.resolve() }.getOrNull()
                    require(resolved == null || resolved.declaringType().qualifiedName != helperOwner || resolved.name != helperMethod.nameAsString || resolved.numberOfParams != arity) {
                        "Villager trade helper is called outside the planned pure trade listeners: $call"
                    }
                    if (call.nameAsString in setOf("getMethod", "getDeclaredMethod") && call.arguments.any { it is StringLiteralExpr && it.asString() == helperMethod.nameAsString }) {
                        throw IllegalArgumentException("Villager trade helper is referenced reflectively: $call")
                    }
                }
                for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                    val resolved = runCatching { reference.resolve() }.getOrNull()
                    require(resolved == null || resolved.declaringType().qualifiedName != helperOwner || resolved.name != helperMethod.nameAsString || resolved.numberOfParams != arity) {
                        "Villager trade helper has a method reference outside the planned pure trade listeners: $reference"
                    }
                }
            }
        }
        for (unit in units) {
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "register" && call.arguments.any { argument ->
                        argument is ClassExpr && runCatching { argument.type.resolve().asReferenceType().qualifiedName }.getOrNull() in ownerMap
                    }) throw IllegalArgumentException("@EventBusSubscriber trade handler is also registered manually: $call")
                val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                if (enclosing != null && enclosing in handlerMethods) continue
                val owner = methodOwner(call)
                if ((owner == VILLAGER_EVENT && call.nameAsString == "getTrades") ||
                    (owner == WANDERER_EVENT && call.nameAsString in setOf("getGenericTrades", "getRareTrades"))) {
                    throw IllegalArgumentException("Trade event trades are also changed outside the planned pure handler: $call")
                }
            }
        }
    }

    private fun planResources(trades: List<Trade>) {
        val occurrences = mutableMapOf<Pair<String, String>, Int>()
        for (trade in trades) {
            val resultPath = trade.gives.item.id.substringAfter(':')
            val key = Pair(trade.target.subPath, resultPath)
            val occurrence = occurrences.merge(key, 1, Int::plus)!!
            val suffix = if (occurrence == 1) "" else "__$occurrence"
            val path = "modporter/legacy_villager_trade/${trade.target.subPath}/$resultPath$suffix"
            val file = project.resolve("src/main/resources/data/$modId/villager_trade/$path.json")
            val id = "$modId:$path"
            val content = definition(trade)
            require(definitions.put(file, content) == null) { "Generated villager trade path collides: $file" }
            val tag = project.resolve("src/main/resources/data/minecraft/tags/villager_trade/${trade.target.subPath}.json")
            memberships.getOrPut(tag) { mutableListOf() } += id
        }
    }

    private fun definition(trade: Trade): String = pretty.encodeToString(JsonObject.serializer(), buildJsonObject {
        put("wants", cost(trade.wants))
        trade.additional?.let { put("additional_wants", cost(it)) }
        putJsonObject("gives") { put("id", trade.gives.item.id); put("count", trade.gives.count) }
        put("max_uses", JsonPrimitive(BigDecimal("${trade.maxUses}.0")))
        put("xp", JsonPrimitive(BigDecimal("${trade.xp}.0")))
        put("reputation_discount", JsonPrimitive(decimalText(trade.multiplier)))
        trade.guardId?.let { id ->
            putJsonObject("merchant_predicate") {
                put("condition", "$modId:modporter_legacy_villager_trade_guard")
                put("guard", id)
            }
        }
    }) + "\n"

    private fun guardHelperSource(): String = buildString {
        appendLine("// SPDX-License-Identifier: Apache-2.0")
        appendLine("package com.modporter.generated.$modId.v2612.villagertrades;")
        appendLine()
        appendLine("import com.mojang.serialization.Codec;")
        appendLine("import com.mojang.serialization.MapCodec;")
        appendLine("import net.minecraft.core.registries.Registries;")
        appendLine("import net.minecraft.resources.Identifier;")
        appendLine("import net.minecraft.world.level.storage.loot.LootContext;")
        appendLine("import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;")
        appendLine("import net.neoforged.bus.api.SubscribeEvent;")
        appendLine("import net.neoforged.fml.common.EventBusSubscriber;")
        appendLine("import net.neoforged.neoforge.registries.RegisterEvent;")
        appendLine()
        appendLine("@EventBusSubscriber(modid = \"$modId\")")
        appendLine("public final class LegacyVillagerTradeGuards implements LootItemCondition {")
        appendLine("    public static final MapCodec<LegacyVillagerTradeGuards> CODEC =")
        appendLine("        Codec.INT.fieldOf(\"guard\").xmap(LegacyVillagerTradeGuards::new, LegacyVillagerTradeGuards::guard);")
        appendLine("    private final int guard;")
        appendLine()
        appendLine("    public LegacyVillagerTradeGuards(int guard) {")
        appendLine("        this.guard = guard;")
        appendLine("    }")
        appendLine()
        appendLine("    public int guard() {")
        appendLine("        return this.guard;")
        appendLine("    }")
        appendLine()
        appendLine("    @Override")
        appendLine("    public MapCodec<? extends LootItemCondition> codec() {")
        appendLine("        return CODEC;")
        appendLine("    }")
        appendLine()
        appendLine("    @Override")
        appendLine("    public boolean test(LootContext context) {")
        appendLine("        switch (this.guard) {")
        for (guard in guards) {
            val ownerFqn = guard.owner.fullyQualifiedName.orElseThrow()
            appendLine("            case ${guard.id}:")
            appendLine("                return $ownerFqn.${guard.methodName}();")
        }
        appendLine("            default:")
        appendLine("                return false;")
        appendLine("        }")
        appendLine("    }")
        appendLine()
        appendLine("    @SubscribeEvent")
        appendLine("    public static void register(RegisterEvent event) {")
        appendLine("        if (!event.getRegistryKey().equals(Registries.LOOT_CONDITION_TYPE)) {")
        appendLine("            return;")
        appendLine("        }")
        appendLine("        event.register(")
        appendLine("            Registries.LOOT_CONDITION_TYPE,")
        appendLine("            Identifier.fromNamespaceAndPath(\"$modId\", \"modporter_legacy_villager_trade_guard\"),")
        appendLine("            () -> CODEC")
        appendLine("        );")
        appendLine("    }")
        appendLine("}")
    }

    private fun cost(stack: Stack): JsonObject = buildJsonObject {
        put("id", stack.item.id)
        put("count", JsonPrimitive(BigDecimal("${stack.count}.0")))
    }

    private fun decimalText(value: BigDecimal): BigDecimal =
        if (value.stripTrailingZeros().scale() <= 0) BigDecimal("${value.toBigIntegerExact()}.0") else value.stripTrailingZeros()

    private fun tag(file: Path, generated: List<String>): String {
        val existing = if (!file.exists()) emptyList() else {
            val root = runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrElse {
                throw IllegalArgumentException("Existing villager trade tag is not JSON: $file")
            }
            require(root.keys.all { it in setOf("replace", "values") } && root["replace"]?.jsonPrimitive?.booleanOrNull != true) {
                "Existing villager trade tag cannot be appended with replace=false: $file"
            }
            root["values"]?.jsonArray?.map { value ->
                require(value is JsonPrimitive && value.isString) { "Existing villager trade tag has a non-string value: $file" }
                value.content
            }.orEmpty()
        }
        val values = existing + generated.filterNot { it in existing }
        return pretty.encodeToString(JsonObject.serializer(), buildJsonObject {
            put("replace", false)
            putJsonArray("values") { values.forEach { add(it) } }
        }) + "\n"
    }

    private fun unitMigrationAction(
        unit: CompilationUnit,
        toRemove: List<Listener>,
        unitGuards: List<GuardSpec>
    ): () -> Unit = {
        for (guard in unitGuards) {
            val exprText = guard.clauses.joinToString(" && ") { (neg, expr) ->
                if (neg) "!Boolean.TRUE.equals($expr)" else "Boolean.TRUE.equals($expr)"
            }
            val methodDecl = StaticJavaParser.parseMethodDeclaration(
                "public static boolean ${guard.methodName}() { return $exprText; }"
            )
            guard.owner.addMember(methodDecl)
            var current: Node? = guard.owner
            while (current is ClassOrInterfaceDeclaration) {
                if (!current.isPublic) current.addModifier(Modifier.Keyword.PUBLIC)
                current = current.parentNode.orElse(null)
            }
        }
        val removedNames = mutableSetOf<String>()
        val owners = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>())
        for (item in toRemove) {
            val comments = (listOfNotNull(item.method.comment.orElse(null)) + item.method.allContainedComments)
                .filter(Collections.newSetFromMap(IdentityHashMap<com.github.javaparser.ast.comments.Comment, Boolean>())::add)
                .map { comment ->
                    // Its Java method is now registry data. Keep its documentation as ordinary source commentary on the owner.
                    val retained = if (comment is com.github.javaparser.ast.comments.LineComment)
                        com.github.javaparser.ast.comments.LineComment(comment.content)
                    else com.github.javaparser.ast.comments.BlockComment(comment.content)
                    comment.range.ifPresent { retained.setRange(it) }
                    retained
                }
            item.method.findAll(SimpleName::class.java).mapTo(removedNames) { it.identifier }
            item.owner.annotations.filter { annotationName(it) in EVENT_BUS_SUBSCRIBERS }
                .flatMapTo(removedNames) { annotation -> annotation.findAll(SimpleName::class.java).map { it.identifier } }
            item.method.remove()
            comments.forEach(item.owner::addOrphanComment)
            owners += item.owner
        }
        for (owner in owners) {
            if (owner.methods.none { annotated(it, SUBSCRIBE_EVENT) }) {
                owner.annotations.removeIf { annotationName(it) in EVENT_BUS_SUBSCRIBERS }
            }
        }
        val removedImports = unit.imports.filter { !it.isAsterisk && it.name.identifier in removedNames }
            .map { it.nameAsString }.toSet() + REMOVED_IMPORTS
        removeUnusedImports(unit, removedImports)
    }

    private fun removeUnusedImports(unit: CompilationUnit, candidates: Set<String>) {
        unit.imports.removeIf { imported ->
            if (imported.isAsterisk || imported.nameAsString !in candidates) return@removeIf false
            val simple = imported.name.identifier
            val usedInSimple = unit.findAll(SimpleName::class.java).any { name ->
                name.identifier == simple && name.findAncestor(ImportDeclaration::class.java).isEmpty
            }
            val usedInUnqualifiedName = unit.findAll(Name::class.java).any { name ->
                name.qualifier.isEmpty && name.identifier == simple &&
                    name.findAncestor(ImportDeclaration::class.java).isEmpty &&
                    name.findAncestor(PackageDeclaration::class.java).isEmpty
            }
            !usedInSimple && !usedInUnqualifiedName
        }
    }

    private fun typeName(type: com.github.javaparser.ast.type.Type): String? =
        runCatching { type.resolve().describe() }.getOrNull()

    private fun unwrap(expression: Expression): Expression =
        if (expression is EnclosedExpr) unwrap(expression.inner) else expression

    private fun methodOwner(call: MethodCallExpr): String? =
        runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()

    private fun annotated(node: com.github.javaparser.ast.nodeTypes.NodeWithAnnotations<*>, qualified: String): Boolean =
        node.annotations.any { annotationName(it) == qualified }

    private fun annotated(node: com.github.javaparser.ast.nodeTypes.NodeWithAnnotations<*>, qualified: Set<String>): Boolean =
        node.annotations.any { annotationName(it) in qualified }

    private fun annotationName(annotation: AnnotationExpr): String? {
        runCatching { annotation.resolve().qualifiedName }.getOrNull()?.let { return it }
        val written = annotation.nameAsString
        if (written.startsWith("net.")) return written
        return annotation.findCompilationUnit().map { unit ->
            val head = written.substringBefore('.')
            val imported = unit.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == head }?.nameAsString
            if (imported == null) null else imported + written.removePrefix(head)
        }.orElse(null)
    }

    private companion object {
        const val SUBSCRIBE_EVENT = "net.neoforged.bus.api.SubscribeEvent"
        val EVENT_BUS_SUBSCRIBERS = setOf("net.neoforged.fml.common.EventBusSubscriber", "net.neoforged.fml.common.Mod.EventBusSubscriber")
        const val VILLAGER_EVENT = "net.neoforged.neoforge.event.village.VillagerTradesEvent"
        const val WANDERER_EVENT = "net.neoforged.neoforge.event.village.WandererTradesEvent"
        val EVENTS = setOf(VILLAGER_EVENT)
        const val BASIC_LISTING = "net.neoforged.neoforge.common.BasicItemListing"
        const val ITEM_LISTING = "net.minecraft.world.entity.npc.VillagerTrades.ItemListing"
        const val MERCHANT_OFFER = "net.minecraft.world.item.trading.MerchantOffer"
        const val ITEM_COST = "net.minecraft.world.item.trading.ItemCost"
        const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        const val TRADE_LIST = "java.util.List<net.minecraft.world.entity.npc.VillagerTrades.ItemListing>"
        const val TRADE_MAP = "it.unimi.dsi.fastutil.ints.Int2ObjectMap<java.util.List<net.minecraft.world.entity.npc.VillagerTrades.ItemListing>>"
        const val BUILT_IN_REGISTRIES = "net.minecraft.core.registries.BuiltInRegistries"
        val RESOURCE_LOCATION_TYPES = setOf("net.minecraft.resources.ResourceLocation", "net.minecraft.resources.Identifier")
        val PROFESSION_OWNERS = setOf("net.minecraft.world.entity.npc.VillagerProfession", "net.minecraft.world.entity.npc.villager.VillagerProfession")
        val PROFESSIONS = setOf("ARMORER", "BUTCHER", "CARTOGRAPHER", "CLERIC", "FARMER", "FISHERMAN", "FLETCHER", "LEATHERWORKER", "LIBRARIAN", "MASON", "SHEPHERD", "TOOLSMITH", "WEAPONSMITH")
        val BOOLEAN_TYPES = setOf("boolean", "java.lang.Boolean")
        val RNG_METHOD_NAMES = setOf("nextInt", "nextBoolean", "nextFloat", "nextDouble", "nextLong")
        val RNG_OWNERS = setOf("net.minecraft.util.RandomSource", "java.util.Random", "java.util.concurrent.ThreadLocalRandom")
        val DECIMAL = Regex("-?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")
        val REMOVED_IMPORTS = setOf(SUBSCRIBE_EVENT, "net.neoforged.fml.common.EventBusSubscriber", "net.neoforged.fml.common.Mod",
            VILLAGER_EVENT, WANDERER_EVENT, BASIC_LISTING, MERCHANT_OFFER, ITEM_COST, "java.util.Optional", ITEM_STACK,
            "net.minecraft.world.entity.npc.VillagerTrades", "net.minecraft.world.entity.npc.VillagerProfession",
            "net.minecraft.world.entity.npc.villager.VillagerProfession", "net.minecraft.core.registries.BuiltInRegistries",
            "net.minecraft.resources.ResourceLocation", "net.minecraft.world.level.ItemLike",
            "it.unimi.dsi.fastutil.ints.Int2ObjectMap", "java.util.List")
    }
}
