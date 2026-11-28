package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.math.BigDecimal
import java.nio.file.Path
import java.util.IdentityHashMap
import kotlin.io.path.exists
import kotlin.io.path.readText

/**
 * Transports a pure 1.21.1 `VillagerTradesEvent` listener into 26.1.2's villager-trade registry and membership tags.
 * Only the six-argument `BasicItemListing` shape is accepted. The complete project is proved before a Java mutation is
 * returned, so resource refusal cannot strand a removed handler.
 */
internal class Neo2612VillagerTrades(private val project: Path, private val units: List<CompilationUnit>) {
    private data class Stack(val item: Neo2612RegistryIds.Item, val count: Int)
    private data class Trade(val profession: String, val level: Int, val wants: Stack, val additional: Stack, val gives: Stack,
        val maxUses: Int, val xp: Int, val multiplier: BigDecimal)
    private data class Listener(val unit: CompilationUnit, val method: MethodDeclaration, val owner: ClassOrInterfaceDeclaration)

    private val modId by lazy { requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) {
        "Villager trade migration needs one literal project mod id"
    } }
    private val actions = IdentityHashMap<CompilationUnit, List<() -> Unit>>()
    private val definitions = linkedMapOf<Path, String>()
    private val memberships = linkedMapOf<Path, MutableList<String>>()
    private val noteList = mutableListOf<ReportNote>()
    private val pretty = Json { prettyPrint = true }

    init {
        val possibleEventMethods = units.flatMap { unit -> unit.findAll(MethodDeclaration::class.java).map { unit to it } }
            .filter { (_, method) -> method.parameters.size == 1 && method.parameters.single().type.asString().substringAfterLast('.') == "VillagerTradesEvent" }
        possibleEventMethods.forEach { (_, method) -> require(typeName(method.parameters.single().type) in EVENTS) {
            "Cannot bind the VillagerTradesEvent parameter before planning its listener: ${method.parameters.single()}"
        } }
        val eventMethods = possibleEventMethods
        val subscribed = eventMethods.filter { (_, method) -> annotated(method, SUBSCRIBE_EVENT) }
        if (subscribed.isNotEmpty()) {
            val registry = Neo2612RegistryIds(project, units)
            require(subscribed.size == 1) {
                "Several VillagerTradesEvent listeners have platform-dependent relative append order: ${subscribed.joinToString { it.second.nameAsString }}"
            }
            val (unit, method) = subscribed.single()
            val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                ?: throw IllegalArgumentException("Villager trade listener is not enclosed by a class: $method")
            require(method.isStatic && annotated(owner, EVENT_BUS_SUBSCRIBERS)) {
                "Villager trade listener is not a static @SubscribeEvent method of an @EventBusSubscriber class: $method"
            }
            val trades = parse(method, registry)
            require(trades.isNotEmpty()) { "Villager trade listener adds no supported listings: $method" }
            rejectEscapes(method, owner)
            planResources(trades)
            renderedResources() // collision and existing-tag refusal precede every removal action
            actions[unit] = listOf(removal(Listener(unit, method, owner)))
            noteList += ReportNote("Villager trade platform semantics",
                "The migrated listener is registry data in 26.1.2. Vanilla trade-set selection now uses each profession/level trade set's named random sequence, not the villager entity RNG used by 1.21.1. Vanilla requests two level-5 offers for weaponsmith, butcher, and farmer, but three for librarian; the generated entries preserve the owned tuples and per-profession append order, not the old selection stream or cardinality.")
            noteList += ReportNote("Villager trade registry lifecycle",
                "26.1.2 loads villager_trade definitions with worldgen registries at world load. A resource reload can rebind membership tags for already loaded entries, but adding or changing a villager_trade definition requires a world reload.")
            noteList += ReportNote("Required native validation",
                "Validate normal and trade_rebalance membership in a native 26.1.2 world. The 1.21.1 listener appended only to the normal VillagerTrades table; the target trade_rebalance pack replaces librarian/level_5 membership, and static source does not prove the final pack-priority result for the generated append.")
        } else {
            val unresolved = eventMethods.filterNot { (_, method) -> annotated(method, SUBSCRIBE_EVENT) }
                .flatMap { (_, method) -> method.findAll(MethodCallExpr::class.java) }
                .any { methodOwner(it) in EVENTS && it.nameAsString in setOf("getTrades", "getType") }
            require(!unresolved) { "VillagerTradesEvent access exists outside a bound @SubscribeEvent listener" }
        }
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

    private fun parse(method: MethodDeclaration, registry: Neo2612RegistryIds): List<Trade> {
        require(method.type.isVoidType && method.parameters.size == 1) { "Villager trade listener signature is not a single-event void method: $method" }
        val event = method.parameters.single().nameAsString
        val body = method.body.orElse(null) ?: throw IllegalArgumentException("Villager trade listener has no body: $method")
        require(body.statements.isNotEmpty() && body.statements.all { it is IfStmt }) {
            "Villager trade listener contains effects outside independent profession if-statements: $method"
        }
        return body.statements.map { statement -> parseIf(statement as IfStmt, event, registry) }
    }

    private fun parseIf(statement: IfStmt, event: String, registry: Neo2612RegistryIds): Trade {
        require(statement.elseStmt.isEmpty) { "Villager trade profession branch has an else path: $statement" }
        val profession = profession(statement.condition, event)
        val block = statement.thenStmt as? BlockStmt
            ?: throw IllegalArgumentException("Villager trade profession branch is not a block: $statement")
        require(block.statements.size == 2) { "Villager trade branch is not exactly one list alias and one append: $block" }
        val declaration = (block.statements[0] as? ExpressionStmt)?.expression as? VariableDeclarationExpr
            ?: throw IllegalArgumentException("Villager trade branch does not start with a local list alias: $block")
        require(declaration.variables.size == 1) { "Villager trade list alias declares several variables: $declaration" }
        val variable = declaration.variables.single()
        require(runCatching { variable.type.resolve().describe() }.getOrNull() == TRADE_LIST) {
            "Villager trade alias is not List<VillagerTrades.ItemListing>: $variable"
        }
        val level = tradeLevel(variable.initializer.orElse(null), event)
        val append = (block.statements[1] as? ExpressionStmt)?.expression as? MethodCallExpr
            ?: throw IllegalArgumentException("Villager trade branch does not end with a list append: $block")
        require(append.nameAsString == "add" && append.arguments.size == 1 && methodOwner(append) == "java.util.List" &&
            (append.scope.orElse(null) as? NameExpr)?.nameAsString == variable.nameAsString) {
            "Villager trade branch does not append to its local list alias: $append"
        }
        require(block.findAll(NameExpr::class.java).count { it.nameAsString == variable.nameAsString } == 1) {
            "Villager trade list alias escapes or is used more than once: ${variable.nameAsString}"
        }
        val listing = append.getArgument(0) as? ObjectCreationExpr
            ?: throw IllegalArgumentException("Villager trade append is not a BasicItemListing construction: $append")
        require(runCatching { listing.type.resolve().asReferenceType().qualifiedName }.getOrNull() == BASIC_LISTING && listing.arguments.size == 6) {
            "Villager trade append is not the six-argument BasicItemListing: $listing"
        }
        val wants = stack(listing.getArgument(0), registry, listing)
        val additional = stack(listing.getArgument(1), registry, listing)
        val gives = stack(listing.getArgument(2), registry, listing)
        val maxUses = integer(listing.getArgument(3), "max uses")
        val xp = integer(listing.getArgument(4), "villager XP")
        val multiplier = decimal(listing.getArgument(5), "price multiplier")
        require(maxUses >= 1) { "Villager trade max uses is below one: $listing" }
        require(xp >= 0) { "Villager trade XP is negative: $listing" }
        require(multiplier >= BigDecimal.ZERO) { "Villager trade price multiplier is negative: $listing" }
        return Trade(profession, level, wants, additional, gives, maxUses, xp, multiplier)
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
        val creation = expression as? ObjectCreationExpr
            ?: throw IllegalArgumentException("Villager trade operand is not a fresh ItemStack: $expression")
        require(runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() == ITEM_STACK && creation.arguments.size == 2) {
            "Villager trade operand is not new ItemStack(item, literalCount): $creation"
        }
        val item = registry.item(creation.getArgument(0), where)
        val count = integer(creation.getArgument(1), "item count")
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

    private fun rejectEscapes(handler: MethodDeclaration, owner: ClassOrInterfaceDeclaration) {
        val handlerOwner = owner.fullyQualifiedName.orElse(owner.nameAsString)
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
                if (call.nameAsString == "register" && call.arguments.any { argument ->
                        argument is ClassExpr && runCatching { argument.type.resolve().asReferenceType().qualifiedName }.getOrNull() == handlerOwner
                    }) throw IllegalArgumentException("@EventBusSubscriber trade handler is also registered manually: $call")
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                val resolved = runCatching { reference.resolve() }.getOrNull()
                require(resolved == null || resolved.declaringType().qualifiedName != handlerOwner || resolved.name != handler.nameAsString || resolved.numberOfParams != 1) {
                    "Villager trade handler has a method reference outside the event bus: $reference"
                }
            }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (methodOwner(call) in EVENTS && call.nameAsString == "getTrades") {
                    require(call.findAncestor(MethodDeclaration::class.java).orElse(null) === handler) {
                        "VillagerTradesEvent trades are also changed outside the planned pure handler: $call"
                    }
                }
            }
        }
    }

    private fun planResources(trades: List<Trade>) {
        val occurrences = mutableMapOf<Triple<String, Int, String>, Int>()
        for (trade in trades) {
            val resultPath = trade.gives.item.id.substringAfter(':')
            val key = Triple(trade.profession, trade.level, resultPath)
            val occurrence = occurrences.merge(key, 1, Int::plus)!!
            val suffix = if (occurrence == 1) "" else "__$occurrence"
            val path = "modporter/legacy_villager_trade/${trade.profession}/level_${trade.level}/$resultPath$suffix"
            val file = project.resolve("src/main/resources/data/$modId/villager_trade/$path.json")
            val id = "$modId:$path"
            val content = definition(trade)
            require(definitions.put(file, content) == null) { "Generated villager trade path collides: $file" }
            val tag = project.resolve("src/main/resources/data/minecraft/tags/villager_trade/${trade.profession}/level_${trade.level}.json")
            memberships.getOrPut(tag) { mutableListOf() } += id
        }
    }

    private fun definition(trade: Trade): String = pretty.encodeToString(JsonObject.serializer(), buildJsonObject {
        put("wants", cost(trade.wants))
        put("additional_wants", cost(trade.additional))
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
        val removedImports = listener.unit.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier in removedNames }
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
            if (imported.isAsterisk || imported.isStatic || imported.nameAsString !in candidates) return@removeIf false
            val simple = imported.name.identifier
            unit.findAll(SimpleName::class.java).none { name ->
                name.identifier == simple && name.findAncestor(ImportDeclaration::class.java).isEmpty
            }
        }
    }

    private fun typeName(type: com.github.javaparser.ast.type.Type): String? =
        runCatching { type.resolve().describe() }.getOrNull()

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
        val EVENTS = setOf("net.neoforged.neoforge.event.village.VillagerTradesEvent")
        const val BASIC_LISTING = "net.neoforged.neoforge.common.BasicItemListing"
        const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        const val TRADE_LIST = "java.util.List<net.minecraft.world.entity.npc.VillagerTrades.ItemListing>"
        val PROFESSION_OWNERS = setOf("net.minecraft.world.entity.npc.VillagerProfession", "net.minecraft.world.entity.npc.villager.VillagerProfession")
        val PROFESSIONS = setOf("ARMORER", "BUTCHER", "CARTOGRAPHER", "CLERIC", "FARMER", "FISHERMAN", "FLETCHER", "LEATHERWORKER", "LIBRARIAN", "MASON", "SHEPHERD", "TOOLSMITH", "WEAPONSMITH")
        val DECIMAL = Regex("-?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")
        val REMOVED_IMPORTS = setOf(SUBSCRIBE_EVENT, "net.neoforged.fml.common.EventBusSubscriber", "net.neoforged.fml.common.Mod",
            EVENTS.single(), BASIC_LISTING, ITEM_STACK, "net.minecraft.world.entity.npc.VillagerTrades", "java.util.List")
    }
}
