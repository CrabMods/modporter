package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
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
import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.math.BigDecimal
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.io.path.exists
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
        val maxUses: Int, val xp: Int, val multiplier: BigDecimal)
    private data class Listener(val unit: CompilationUnit, val method: MethodDeclaration, val owner: ClassOrInterfaceDeclaration)

    private val modId by lazy { requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) {
        "Villager trade migration needs one literal project mod id"
    } }
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val definitions = linkedMapOf<Path, String>()
    private val memberships = linkedMapOf<Path, MutableList<String>>()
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
            val trades = parseVillager(listener.method, registry)
            require(trades.isNotEmpty()) { "Villager trade listener adds no supported listings: ${listener.method}" }
            collectedTrades += trades
            plannedListeners += listener
            noteList += ReportNote("Villager trade platform semantics",
                "The migrated listener is registry data in 26.1.2. Vanilla trade-set selection now uses each profession/level trade set's named random sequence, not the villager entity RNG used by 1.21.1. Vanilla requests two level-5 offers for weaponsmith, butcher, and farmer, but three for librarian; the generated entries preserve the owned tuples and per-profession append order, not the old selection stream or cardinality.")
            noteList += ReportNote("Villager trade registry lifecycle",
                "26.1.2 loads villager_trade definitions with worldgen registries at world load. A resource reload can rebind membership tags for already loaded entries, but adding or changing a villager_trade definition requires a world reload.")
            noteList += ReportNote("Required native validation",
                "Validate normal and trade_rebalance membership in a native 26.1.2 world. The 1.21.1 listener appended only to the normal VillagerTrades table; the target trade_rebalance pack replaces librarian/level_5 membership, and static source does not prove the final pack-priority result for the generated append.")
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
            val trades = parseWanderer(listener.method, registry)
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
            renderedResources() // collision and existing-tag refusal precede every removal action
            for (listener in plannedListeners) {
                actions.getOrPut(listener.unit) { mutableListOf() } += removal(listener)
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
        for ((file, content) in result) require(!file.exists() || file.readText() == content) {
            "Generated villager trade resource conflicts with an input file: $file"
        }
        return result
    }

    fun notes(): List<ReportNote> = noteList.toList()

    private fun parseVillager(method: MethodDeclaration, registry: Neo2612RegistryIds): List<Trade> {
        require(method.type.isVoidType && method.parameters.size == 1) { "Villager trade listener signature is not a single-event void method: $method" }
        val event = method.parameters.single().nameAsString
        val body = method.body.orElse(null) ?: throw IllegalArgumentException("Villager trade listener has no body: $method")
        require(body.statements.isNotEmpty() && body.statements.all { it is IfStmt }) {
            "Villager trade listener contains effects outside independent profession if-statements: $method"
        }
        return body.statements.flatMap { statement -> parseIf(statement as IfStmt, event, registry) }
    }

    private fun parseIf(statement: IfStmt, event: String, registry: Neo2612RegistryIds): List<Trade> {
        require(statement.elseStmt.isEmpty) { "Villager trade profession branch has an else path: $statement" }
        val profession = profession(statement.condition, event)
        val block = statement.thenStmt as? BlockStmt
            ?: throw IllegalArgumentException("Villager trade profession branch is not a block: $statement")
        require(block.statements.isNotEmpty()) { "Villager trade branch is not exactly one list alias and one append: $block" }
        val firstDecl = (block.statements[0] as? ExpressionStmt)?.expression as? VariableDeclarationExpr
        if (firstDecl != null) {
            require(block.statements.size >= 2) { "Villager trade branch is not exactly one list alias and one append: $block" }
            require(firstDecl.variables.size == 1) { "Villager trade list alias declares several variables: $firstDecl" }
            val variable = firstDecl.variables.single()
            require(runCatching { variable.type.resolve().describe() }.getOrNull() == TRADE_LIST) {
                "Villager trade alias is not List<VillagerTrades.ItemListing>: $variable"
            }
            val level = tradeLevel(variable.initializer.orElse(null), event)
            val appends = block.statements.drop(1).map { stmt ->
                val append = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr
                    ?: throw IllegalArgumentException("Villager trade branch does not end with a list append: $block")
                require(append.nameAsString == "add" && append.arguments.size == 1 && methodOwner(append) == "java.util.List" &&
                    (append.scope.orElse(null)?.let(::unwrap) as? NameExpr)?.nameAsString == variable.nameAsString) {
                    "Villager trade branch does not append to its local list alias: $append"
                }
                append.getArgument(0)
            }
            require(block.findAll(NameExpr::class.java).count { it.nameAsString == variable.nameAsString } == appends.size) {
                "Villager trade list alias escapes or is used outside list appends: ${variable.nameAsString}"
            }
            return appends.map { parseListing(ProfessionLevel(profession, level), it, registry) }
        }
        return block.statements.map { stmt ->
            val append = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr
                ?: throw IllegalArgumentException("Villager trade branch is not exactly one list alias and one append: $block")
            require(append.nameAsString == "add" && append.arguments.size == 1 && methodOwner(append) == "java.util.List") {
                "Villager trade branch is not exactly one list alias and one append: $block"
            }
            val level = tradeLevel(append.scope.orElse(null), event)
            parseListing(ProfessionLevel(profession, level), append.getArgument(0), registry)
        }
    }

    private fun parseWanderer(method: MethodDeclaration, registry: Neo2612RegistryIds): List<Trade> {
        require(method.type.isVoidType && method.parameters.size == 1) { "Wanderer trade listener signature is not a single-event void method: $method" }
        val event = method.parameters.single().nameAsString
        val body = method.body.orElse(null) ?: throw IllegalArgumentException("Wanderer trade listener has no body: $method")
        require(body.statements.isNotEmpty()) { "Wanderer trade listener has an empty body: $method" }
        val aliases = linkedMapOf<String, String>()
        val aliasUses = linkedMapOf<String, Int>()
        val trades = mutableListOf<Trade>()
        for (stmt in body.statements) {
            val expr = (stmt as? ExpressionStmt)?.expression
                ?: throw IllegalArgumentException("Wanderer trade listener contains non-expression statements: $stmt")
            when (expr) {
                is VariableDeclarationExpr -> {
                    require(expr.variables.size == 1) { "Wanderer trade list alias declares several variables: $expr" }
                    val variable = expr.variables.single()
                    val name = variable.nameAsString
                    require(name !in aliases) { "Wanderer trade list alias redeclared: $name" }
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
                    trades += parseListing(WandererPool(pool), expr.getArgument(0), registry)
                }
                else -> throw IllegalArgumentException("Wanderer trade listener contains unsupported statement: $stmt")
            }
        }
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

    private fun parseListing(target: Target, expression: Expression, registry: Neo2612RegistryIds): Trade {
        val listing = unwrap(expression)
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
                    wants = stack(listing.getArgument(0), registry, listing)
                    additional = optionalStack(listing.getArgument(1), registry, listing)
                    gives = stack(listing.getArgument(2), registry, listing)
                    maxUses = integer(listing.getArgument(3), "max uses")
                    xp = integer(listing.getArgument(4), "villager XP")
                    multiplier = decimal(listing.getArgument(5), "price multiplier")
                }
                5 -> {
                    wants = if (unwrap(listing.getArgument(0)) is IntegerLiteralExpr || unwrap(listing.getArgument(0)) is LongLiteralExpr) {
                        emeraldStack(listing.getArgument(0))
                    } else {
                        stack(listing.getArgument(0), registry, listing)
                    }
                    additional = null
                    gives = stack(listing.getArgument(1), registry, listing)
                    maxUses = integer(listing.getArgument(2), "max uses")
                    xp = integer(listing.getArgument(3), "villager XP")
                    multiplier = decimal(listing.getArgument(4), "price multiplier")
                }
                else -> {
                    wants = emeraldStack(listing.getArgument(0))
                    additional = null
                    gives = stack(listing.getArgument(1), registry, listing)
                    maxUses = integer(listing.getArgument(2), "max uses")
                    xp = integer(listing.getArgument(3), "villager XP")
                    multiplier = BigDecimal("1.0")
                }
            }
            require(maxUses >= 1) { "Villager trade max uses is below one: $listing" }
            require(xp >= 0) { "Villager trade XP is negative: $listing" }
            require(multiplier >= BigDecimal.ZERO) { "Villager trade price multiplier is negative: $listing" }
            return Trade(target, wants, additional, gives, maxUses, xp, multiplier)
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
        val wants = itemCost(offer.getArgument(0), registry, offer)
        val additional: Stack?
        val gives: Stack
        val maxUses: Int
        val xp: Int
        val multiplier: BigDecimal
        if (offer.arguments.size == 5) {
            additional = null
            gives = stack(offer.getArgument(1), registry, offer)
            maxUses = integer(offer.getArgument(2), "max uses")
            xp = integer(offer.getArgument(3), "villager XP")
            multiplier = decimal(offer.getArgument(4), "price multiplier")
        } else {
            additional = optionalItemCost(offer.getArgument(1), registry, offer)
            gives = stack(offer.getArgument(2), registry, offer)
            maxUses = integer(offer.getArgument(3), "max uses")
            xp = integer(offer.getArgument(4), "villager XP")
            multiplier = decimal(offer.getArgument(5), "price multiplier")
        }
        require(maxUses >= 1) { "Villager trade max uses is below one: $offer" }
        require(xp >= 0) { "Villager trade XP is negative: $offer" }
        require(multiplier >= BigDecimal.ZERO) { "Villager trade price multiplier is negative: $offer" }
        return Trade(target, wants, additional, gives, maxUses, xp, multiplier)
    }

    private fun emeraldStack(expression: Expression): Stack {
        val count = integer(expression, "emerald count")
        require(count in 1..64) { "Villager trade emerald count $count exceeds max stack 64: $expression" }
        return Stack(Neo2612RegistryIds.Item("minecraft:emerald", 64), count)
    }

    private fun optionalStack(expression: Expression, registry: Neo2612RegistryIds, where: Any): Stack? {
        val value = unwrap(expression)
        if (value is FieldAccessExpr && value.nameAsString == "EMPTY") {
            val resolved = runCatching { value.resolve() }.getOrNull()
            if (resolved != null && resolved.isField && resolved.asField().isStatic && resolved.asField().declaringType().qualifiedName == ITEM_STACK) {
                return null
            }
        }
        return stack(value, registry, where)
    }

    private fun itemCost(expression: Expression, registry: Neo2612RegistryIds, where: Any): Stack {
        val creation = unwrap(expression) as? ObjectCreationExpr
            ?: throw IllegalArgumentException("MerchantOffer cost is not a direct ItemCost construction: $expression")
        require(runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() == ITEM_COST && creation.arguments.size in 1..2) {
            "MerchantOffer cost is not new ItemCost(item) or new ItemCost(item, literalCount): $creation"
        }
        val item = registry.item(creation.getArgument(0), where)
        val count = if (creation.arguments.size == 1) 1 else integer(creation.getArgument(1), "item count")
        require(count in 1..item.maxStack) {
            "Villager trade count $count exceeds ${item.id}'s source-proven maximum stack ${item.maxStack}: $creation"
        }
        return Stack(item, count)
    }

    private fun optionalItemCost(expression: Expression, registry: Neo2612RegistryIds, where: Any): Stack? {
        val call = unwrap(expression) as? MethodCallExpr
            ?: throw IllegalArgumentException("MerchantOffer optional cost is not Optional.empty()/of(...): $expression")
        require(methodOwner(call) == "java.util.Optional") {
            "MerchantOffer optional cost is not a java.util.Optional factory call: $call"
        }
        return when {
            call.nameAsString == "empty" && call.arguments.isEmpty() -> null
            call.nameAsString == "of" && call.arguments.size == 1 -> itemCost(call.getArgument(0), registry, where)
            else -> throw IllegalArgumentException("MerchantOffer optional cost must be Optional.empty() or Optional.of(ItemCost): $call")
        }
    }

    private fun profession(condition: Expression, event: String): String {
        val binary = condition as? BinaryExpr
            ?: throw IllegalArgumentException("Villager trade profession guard is not an equality: $condition")
        require(binary.operator == BinaryExpr.Operator.EQUALS) { "Villager trade profession guard is not ==: $condition" }
        val leftCall = eventType(binary.left, event)
        val rightCall = eventType(binary.right, event)
        require(leftCall.xor(rightCall)) { "Villager trade profession guard does not compare the event type exactly once: $condition" }
        val constant = if (leftCall) binary.right else binary.left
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

    private fun eventType(expression: Expression, event: String): Boolean {
        val call = (expression as? EnclosedExpr)?.inner ?: expression
        if (call !is MethodCallExpr || call.nameAsString != "getType" || call.arguments.isNotEmpty()) return false
        return (call.scope.orElse(null) as? NameExpr)?.nameAsString == event && methodOwner(call) in EVENTS
    }

    private fun tradeLevel(initializer: Expression?, event: String): Int {
        val get = initializer as? MethodCallExpr
            ?: throw IllegalArgumentException("Villager trade list alias has no level lookup: $initializer")
        val getter = runCatching { get.resolve() }.getOrNull()
        val getterOwner = getter?.declaringType()?.qualifiedName
        val getterParams = getter?.let { method -> (0 until method.numberOfParams).map { method.getParam(it).type.erasure().describe() } }
        require(get.nameAsString == "get" && get.arguments.size == 1 &&
            (getterOwner == "java.util.Map" && getterParams == listOf("java.lang.Object") ||
                getterOwner in setOf("it.unimi.dsi.fastutil.ints.Int2ObjectMap", "it.unimi.dsi.fastutil.ints.Int2ObjectFunction") && getterParams == listOf("int"))) {
            "Villager trade list alias is not a bound object/primitive map get(level): $get"
        }
        val trades = get.scope.orElse(null) as? MethodCallExpr
            ?: throw IllegalArgumentException("Villager trade level lookup does not read event.getTrades(): $get")
        require(trades.nameAsString == "getTrades" && trades.arguments.isEmpty() &&
            (trades.scope.orElse(null) as? NameExpr)?.nameAsString == event && methodOwner(trades) in EVENTS) {
            "Villager trade level lookup does not read the listener event: $get"
        }
        return integer(get.getArgument(0), "villager level").also { require(it in 1..5) { "Villager trade level is outside 1..5: $it" } }
    }

    private fun stack(expression: Expression, registry: Neo2612RegistryIds, where: Any): Stack {
        val creation = unwrap(expression) as? ObjectCreationExpr
            ?: throw IllegalArgumentException("Villager trade operand is not a fresh ItemStack: $expression")
        require(runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() == ITEM_STACK && creation.arguments.size in 1..2) {
            "Villager trade operand is not new ItemStack(item) or new ItemStack(item, literalCount): $creation"
        }
        val item = registry.item(creation.getArgument(0), where)
        val count = if (creation.arguments.size == 1) 1 else integer(creation.getArgument(1), "item count")
        require(count in 1..item.maxStack) {
            "Villager trade count $count exceeds ${item.id}'s source-proven maximum stack ${item.maxStack}: $creation"
        }
        return Stack(item, count)
    }

    private fun integer(expression: Expression, label: String): Int {
        val value = decimal(expression, label)
        return try { value.intValueExact() } catch (_: ArithmeticException) {
            throw IllegalArgumentException("$label is not an exact integer literal: $expression")
        }
    }

    private fun decimal(expression: Expression, label: String): BigDecimal {
        val text = when (expression) {
            is IntegerLiteralExpr, is LongLiteralExpr, is DoubleLiteralExpr -> expression.toString()
            is UnaryExpr -> if (expression.operator == UnaryExpr.Operator.MINUS &&
                expression.expression is LiteralExpr) "-${expression.expression}" else null
            is EnclosedExpr -> return decimal(expression.inner, label)
            else -> null
        } ?: throw IllegalArgumentException("$label is not a numeric literal: $expression")
        val normalized = text.replace("_", "").removeSuffix("f").removeSuffix("F").removeSuffix("d").removeSuffix("D").removeSuffix("l").removeSuffix("L")
        require(normalized.matches(DECIMAL)) { "$label uses a non-decimal or non-finite literal: $expression" }
        return normalized.toBigDecimal()
    }

    private fun rejectEscapes(listeners: List<Listener>) {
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
                        throw IllegalArgumentException("Villager trade handler is referenced reflectively: $call")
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
    }) + "\n"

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

    private fun removal(listener: Listener): () -> Unit = {
        val comments = (listOfNotNull(listener.method.comment.orElse(null)) + listener.method.allContainedComments)
            .filter(java.util.Collections.newSetFromMap(IdentityHashMap<com.github.javaparser.ast.comments.Comment, Boolean>())::add)
            .map { comment ->
                // Its Java method is now registry data. Keep its documentation as ordinary source commentary on the owner.
                val retained = if (comment is com.github.javaparser.ast.comments.LineComment)
                    com.github.javaparser.ast.comments.LineComment(comment.content)
                else com.github.javaparser.ast.comments.BlockComment(comment.content)
                comment.range.ifPresent { retained.setRange(it) }
                retained
            }
        val removedNames = listener.method.findAll(SimpleName::class.java).map { it.identifier }.toMutableSet()
        listener.owner.annotations.filter { annotationName(it) in EVENT_BUS_SUBSCRIBERS }
            .flatMapTo(removedNames) { annotation -> annotation.findAll(SimpleName::class.java).map { it.identifier } }
        val removedImports = listener.unit.imports.filter { !it.isAsterisk && it.name.identifier in removedNames }
            .map { it.nameAsString }.toSet() + REMOVED_IMPORTS
        listener.method.remove()
        comments.forEach(listener.owner::addOrphanComment)
        if (listener.owner.methods.none { annotated(it, SUBSCRIBE_EVENT) }) {
            listener.owner.annotations.removeIf { annotationName(it) in EVENT_BUS_SUBSCRIBERS }
        }
        removeUnusedImports(listener.unit, removedImports)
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
        const val MERCHANT_OFFER = "net.minecraft.world.item.trading.MerchantOffer"
        const val ITEM_COST = "net.minecraft.world.item.trading.ItemCost"
        const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        const val TRADE_LIST = "java.util.List<net.minecraft.world.entity.npc.VillagerTrades.ItemListing>"
        val PROFESSION_OWNERS = setOf("net.minecraft.world.entity.npc.VillagerProfession", "net.minecraft.world.entity.npc.villager.VillagerProfession")
        val PROFESSIONS = setOf("ARMORER", "BUTCHER", "CARTOGRAPHER", "CLERIC", "FARMER", "FISHERMAN", "FLETCHER", "LEATHERWORKER", "LIBRARIAN", "MASON", "SHEPHERD", "TOOLSMITH", "WEAPONSMITH")
        val DECIMAL = Regex("-?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")
        val REMOVED_IMPORTS = setOf(SUBSCRIBE_EVENT, "net.neoforged.fml.common.EventBusSubscriber", "net.neoforged.fml.common.Mod",
            VILLAGER_EVENT, WANDERER_EVENT, BASIC_LISTING, MERCHANT_OFFER, ITEM_COST, "java.util.Optional", ITEM_STACK,
            "net.minecraft.world.entity.npc.VillagerTrades", "java.util.List")
    }
}
