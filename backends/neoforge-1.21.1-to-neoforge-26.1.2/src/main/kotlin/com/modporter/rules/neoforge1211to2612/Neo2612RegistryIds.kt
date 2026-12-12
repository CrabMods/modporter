package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/** Source-bound registry ids and item stack limits used by data-driven 26.1.2 migrations. */
internal class Neo2612RegistryIds(private val project: Path, private val units: List<CompilationUnit>) {
    data class Item(val id: String, val maxStack: Int)

    private data class Registration(val id: String, val factory: Expression)

    private val modId = requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) {
        "Registry-backed migration needs one literal project mod id"
    }
    private val registrations = linkedMapOf<String, Registration>()
    private val vanilla: Map<String, String> by lazy {
        val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/vanilla-item-ids.json"))
            .bufferedReader().use { it.readText() }
        Json.parseToJsonElement(text).jsonObject.getValue("items").jsonObject.mapValues { it.value.jsonPrimitive.content }
    }

    init {
        scanRegistrations()
    }

    fun item(expression: Expression, where: Any): Item {
        val value = unwrap(expression)
        if (value is NameExpr || value is FieldAccessExpr) {
            val field = qualifiedField(value)
            if (field != null && field.startsWith("$ITEMS.")) {
                val constant = field.substringAfterLast('.')
                val id = vanilla[constant]
                    ?: throw IllegalArgumentException("Vanilla trade item has no pinned 1.21.1/26.1.2 id: $value ($where)")
                val max = VANILLA_MAX_STACKS[constant]
                    ?: throw IllegalArgumentException("Vanilla trade item has no source-proven maximum stack size: $value ($where)")
                return Item(id, max)
            }
        }
        val call = value as? MethodCallExpr
        require(call != null && call.nameAsString == "get" && call.arguments.isEmpty()) {
            "Trade item is neither a pinned vanilla field nor a source DeferredHolder#get: $value ($where)"
        }
        val holder = call.scope.orElse(null)?.let(::qualifiedField)?.let(registrations::get)
            ?: throw IllegalArgumentException("Trade item holder has no literal source registration: $value ($where)")
        require(holder.id.substringBefore(':') == modId) {
            "Trade item ${holder.id} is not owned by the migrated mod $modId ($where)"
        }
        return Item(holder.id, maxStack(holder.factory, where))
    }

    private fun scanRegistrations() {
        val registers = linkedMapOf<String, String>()
        for (unit in units) for (variable in unit.findAll(VariableDeclarator::class.java)) {
            val call = variable.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (call.nameAsString != "create" || call.arguments.size != 2 || methodOwner(call) != DEFERRED_REGISTER) continue
            val registry = qualifiedField(call.getArgument(0))
            if (registry != "$REGISTRIES.ITEM") continue
            val namespace = stringValue(call.getArgument(1)) ?: continue
            require(namespace == modId) { "Item DeferredRegister namespace $namespace is not the project mod id $modId: $call" }
            val owner = variable.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse(null) ?: continue
            registers["$owner.${variable.nameAsString}"] = namespace
        }
        for (unit in units) for (variable in unit.findAll(VariableDeclarator::class.java)) {
            val call = variable.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (call.arguments.size != 2) continue
            val namespace = registerNamespace(call, registers) ?: continue
            val path = stringValue(call.getArgument(0)) ?: continue
            require(path.matches(PATH)) { "Item registration path is not a literal resource path: $path" }
            val lambda = call.getArgument(1) as? LambdaExpr
                ?: throw IllegalArgumentException("Item registration factory is not a lambda: $call")
            val factory = when (val body = lambda.body) {
                is ExpressionStmt -> body.expression
                else -> throw IllegalArgumentException("Item registration factory is not one expression: $call")
            }
            val owner = variable.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse(null)
                ?: continue
            val key = "$owner.${variable.nameAsString}"
            require(registrations.put(key, Registration("$namespace:$path", factory)) == null) {
                "Item holder has more than one source registration: $key"
            }
        }
    }

    private fun registerNamespace(call: MethodCallExpr, registers: Map<String, String>): String? {
        fun direct(registration: MethodCallExpr): String? =
            if (registration.nameAsString == "register" && registration.arguments.size == 2) {
                registration.scope.orElse(null)?.let(::qualifiedField)?.let(registers::get)
            } else null
        direct(call)?.let { return it }

        val wrapper = sourceMethod(call) ?: return null
        if (!wrapper.isStatic || wrapper.parameters.size != 2) return null
        val statements = wrapper.body.orElse(null)?.statements ?: return null
        val returned = (statements.lastOrNull() as? ReturnStmt)?.expression?.orElse(null)?.let(::unwrap)
        val forwarded = when (returned) {
            is MethodCallExpr -> returned.takeIf { statements.size == 1 }
            is NameExpr -> {
                val assignment = (statements.firstOrNull() as? ExpressionStmt)?.expression as? VariableDeclarationExpr
                val variable = assignment?.variables?.singleOrNull() ?: return null
                if (variable.nameAsString != returned.nameAsString || statements.size !in 2..3) return null
                if (statements.size == 3) {
                    val add = (statements[1] as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
                    val receiver = add.scope.orElse(null)?.let(::qualifiedField) ?: return null
                    val owner = wrapper.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        ?.fullyQualifiedName?.orElse(null) ?: return null
                    if (!receiver.startsWith("$owner.") || add.nameAsString != "add" ||
                        (add.arguments.singleOrNull() as? NameExpr)?.nameAsString != variable.nameAsString) return null
                    val type = runCatching { add.resolve().declaringType().qualifiedName }.getOrNull()
                    if (type !in SET_ADD_OWNERS) return null
                }
                variable.initializer.orElse(null) as? MethodCallExpr
            }
            else -> null
        } ?: return null
        if (forwarded.arguments.map { (unwrap(it) as? NameExpr)?.nameAsString } !=
            wrapper.parameters.map { it.nameAsString }) return null
        return direct(forwarded)
    }

    private fun maxStack(factory: Expression, where: Any): Int {
        val creation = unwrap(factory) as? ObjectCreationExpr
            ?: throw IllegalArgumentException("Trade item factory is not a direct item construction: $factory ($where)")
        val properties = creation.arguments.filter(::isItemPropertiesOperand)
        require(properties.size == 1) {
            "Trade item construction does not expose exactly one bound Item.Properties operand: $creation ($where)"
        }
        return propertiesMax(properties.single(), Collections.newSetFromMap(IdentityHashMap()), where)
    }

    private fun isItemPropertiesOperand(expression: Expression): Boolean {
        val value = unwrap(expression)
        if (runCatching { value.calculateResolvedType().describe() }.getOrNull() == ITEM_PROPERTIES) return true
        val helper = (value as? MethodCallExpr)?.let(::sourceMethod) ?: return false
        // Generic register-lambda inference can hide the expression type. The source declaration still proves
        // the exact return type; propertiesMax subsequently proves its one-return-expression body.
        return runCatching { helper.type.resolve().describe() }.getOrNull() == ITEM_PROPERTIES
    }

    private fun propertiesMax(
        expression: Expression,
        visited: MutableSet<MethodDeclaration>,
        where: Any,
        values: Map<String, Int?> = emptyMap()
    ): Int {
        val value = unwrap(expression)
        if (value is ObjectCreationExpr) {
            require(runCatching { value.type.resolve().asReferenceType().qualifiedName }.getOrNull() == ITEM_PROPERTIES && value.arguments.isEmpty()) {
                "Trade item properties do not start from new Item.Properties(): $value ($where)"
            }
            return 64
        }
        val call = value as? MethodCallExpr
            ?: throw IllegalArgumentException("Trade item properties have no source-proven stack limit: $value ($where)")
        val owner = methodOwner(call)
        if (owner == ITEM_PROPERTIES) {
            val scope = call.scope.orElse(null)
                ?: throw IllegalArgumentException("Item.Properties call has no receiver: $call ($where)")
            val inherited = propertiesMax(scope, visited, where, values)
            return when (call.nameAsString) {
                "stacksTo" -> {
                    require(call.arguments.size == 1) { "Item.Properties#stacksTo has dynamic arguments: $call ($where)" }
                    literalPositiveInt(call.getArgument(0), "item maximum stack size", values, 99)
                }
                "durability" -> {
                    require(call.arguments.size == 1) { "Item.Properties#durability has dynamic arguments: $call ($where)" }
                    literalPositiveInt(call.getArgument(0), "item durability", values)
                    1
                }
                in STACK_NEUTRAL_PROPERTIES -> inherited
                else -> throw IllegalArgumentException("Item.Properties#${call.nameAsString} has no audited stack-size contract: $call ($where)")
            }
        }
        val method = sourceMethod(call)
            ?: throw IllegalArgumentException("Trade item properties helper cannot be bound to source: $call ($where)")
        require(method.isStatic && visited.add(method)) { "Trade item properties helper is recursive or non-static: $call ($where)" }
        val returned = (method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
            ?: throw IllegalArgumentException("Trade item properties helper is not one return expression: $method ($where)")
        val arguments = method.parameters.zip(call.arguments).associate { (parameter, argument) ->
            parameter.nameAsString to intValue(argument, values)
        }
        return propertiesMax(returned, visited, where, arguments).also { visited.remove(method) }
    }

    private fun intValue(expression: Expression, values: Map<String, Int?>): Int? = when (val value = unwrap(expression)) {
        is IntegerLiteralExpr -> value.asNumber().toInt()
        is NameExpr -> values[value.nameAsString]
        else -> null
    }

    private fun literalPositiveInt(expression: Expression, label: String, values: Map<String, Int?>, maximum: Int? = null): Int {
        val value = intValue(expression, values)
            ?: throw IllegalArgumentException("$label is not a decimal integer literal: $expression")
        require(value >= 1 && (maximum == null || value <= maximum)) {
            if (maximum == null) "$label is not positive: $value" else "$label is outside 1..$maximum: $value"
        }
        return value
    }

    private fun stringValue(expression: Expression): String? = when (val value = unwrap(expression)) {
        is StringLiteralExpr -> value.asString()
        is BinaryExpr -> if (value.operator == BinaryExpr.Operator.PLUS) stringValue(value.left)?.let { left -> stringValue(value.right)?.let { left + it } } else null
        is NameExpr, is FieldAccessExpr -> runCatching {
            val field = if (value is NameExpr) value.resolve() else (value as FieldAccessExpr).resolve()
            val declarator = when (val node = field.toAst().orElse(null)) {
                is VariableDeclarator -> node
                is FieldDeclaration -> node.variables.singleOrNull { it.nameAsString == field.name }
                else -> null
            }
            val declaration = declarator?.parentNode?.orElse(null) as? FieldDeclaration
            if (declaration != null && declaration.isStatic && declaration.isFinal) declarator.initializer.map(::stringValue).orElse(null) else null
        }.getOrNull()
        else -> null
    }

    private fun sourceMethod(call: MethodCallExpr): MethodDeclaration? {
        runCatching { call.resolve().toAst().orElse(null) as? MethodDeclaration }.getOrNull()?.let { return it }
        // Generic lambda inference can hide the call binding. Require a unique lexical source declaration.
        if (call.scope.isPresent) return null
        val owner = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        return owner.methods.filter { it.nameAsString == call.nameAsString && it.parameters.size == call.arguments.size }.singleOrNull()
    }

    private fun methodOwner(call: MethodCallExpr): String? =
        runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()

    private fun qualifiedField(expression: Expression): String? = runCatching {
        val resolved = when (val value = unwrap(expression)) {
            is NameExpr -> value.resolve()
            is FieldAccessExpr -> value.resolve()
            else -> return null
        }
        if (!resolved.isField || !resolved.asField().isStatic) null
        else "${resolved.asField().declaringType().qualifiedName}.${resolved.name}"
    }.getOrNull()

    private fun unwrap(expression: Expression): Expression =
        if (expression is EnclosedExpr) unwrap(expression.inner) else expression

    private companion object {
        const val DEFERRED_REGISTER = "net.neoforged.neoforge.registries.DeferredRegister"
        const val REGISTRIES = "net.minecraft.core.registries.Registries"
        const val ITEMS = "net.minecraft.world.item.Items"
        const val ITEM_PROPERTIES = "net.minecraft.world.item.Item.Properties"
        val PATH = Regex("[a-z0-9/._-]+")
        val STACK_NEUTRAL_PROPERTIES = setOf("food", "rarity", "fireResistant", "craftRemainder", "requiredFeatures", "jukeboxPlayable", "component", "attributes")
        val SET_ADD_OWNERS = setOf("java.util.Set", "java.util.HashSet", "java.util.LinkedHashSet", "java.util.SequencedSet")

        /** 1.21.1 Items.java registers EMERALD with new Item(new Item.Properties()); target keeps the same default 64. */
        val VANILLA_MAX_STACKS = mapOf("EMERALD" to 64)
    }
}
