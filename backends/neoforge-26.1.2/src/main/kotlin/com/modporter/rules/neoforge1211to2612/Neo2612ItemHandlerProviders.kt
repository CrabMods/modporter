package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.InitializerDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.*

/** Only immutable selectors may reuse legacy methods inside a native transaction. */
internal object Neo2612ItemHandlerProviders {
    private const val OLD = "net.neoforged.neoforge.items.IItemHandler"
    private const val STACK = "net.minecraft.world.item.ItemStack"
    private val signatures = mapOf(
        "getSlots" to (emptyList<String>() to "int"),
        "getStackInSlot" to (listOf("int") to STACK),
        "getSlotLimit" to (listOf("int") to "int"),
        "isItemValid" to (listOf("int", STACK) to "boolean"),
        "insertItem" to (listOf("int", STACK, "boolean") to STACK),
        "extractItem" to (listOf("int", "int", "boolean") to STACK)
    )

    fun verify(type: ClassOrInterfaceDeclaration) {
        fun requireOwned(condition: Boolean, reason: String) = require(condition) {
            "Item handler provider needs transactional snapshot ownership: ${type.nameAsString}; $reason"
        }
        val owner = type.resolve().qualifiedName
        val fields = type.fields.flatMap { field -> field.variables.map { it to field } }
        fun ownField(expression: Expression, name: String): Boolean {
            val resolved = when (expression) {
                is NameExpr -> expression.resolve()
                is FieldAccessExpr -> if (expression.scope.isThisExpr) expression.resolve() else return false
                else -> return false
            }
            return resolved.isField && resolved.asField().declaringType().qualifiedName == owner && resolved.name == name
        }
        val constantFields = fields.filter { (variable, field) -> field.isStatic && field.isFinal && variable.type.resolve().isPrimitive }
            .associate { it.first.nameAsString to it.first }
        fun constant(expression: Expression, visited: Set<String> = emptySet()): Boolean = when (expression) {
            is LiteralExpr -> true
            is EnclosedExpr -> constant(expression.inner, visited)
            is BinaryExpr -> constant(expression.left, visited) && constant(expression.right, visited)
            is UnaryExpr -> expression.operator in setOf(UnaryExpr.Operator.LOGICAL_COMPLEMENT, UnaryExpr.Operator.BITWISE_COMPLEMENT,
                UnaryExpr.Operator.PLUS, UnaryExpr.Operator.MINUS) && constant(expression.expression, visited)
            is NameExpr -> {
                val field = constantFields[expression.nameAsString]
                field != null && field.nameAsString !in visited && ownField(expression, field.nameAsString) &&
                    field.initializer.isPresent && constant(field.initializer.orElseThrow(), visited + field.nameAsString)
            }
            else -> false
        }
        val delegates = fields.filter { (variable, field) ->
            field.isFinal && !field.isStatic && variable.type.resolve().describe() == OLD && variable.initializer.isEmpty
        }
        requireOwned(delegates.size == 1, "expected one final transactional delegate")
        val delegate = delegates.single().first.nameAsString
        requireOwned(type.extendedTypes.isEmpty() && type.members.none { it is InitializerDeclaration },
            "custom superclass or initializer is not an immutable selector")
        val instanceFields = mutableMapOf<String, String>()
        val constants = mutableSetOf<String>()
        for ((variable, field) in fields) {
            if (variable.nameAsString == delegate) { instanceFields[delegate] = OLD; continue }
            val resolved = variable.type.resolve()
            val immutable = resolved.isPrimitive || (resolved.isReferenceType && resolved.asReferenceType().typeDeclaration.orElseThrow().isEnum)
            requireOwned(field.isFinal && immutable, "selector state is mutable or not a primitive/enum")
            if (field.isStatic) {
                requireOwned(resolved.isPrimitive && variable.initializer.isPresent &&
                    constant(variable.initializer.orElseThrow(), setOf(variable.nameAsString)), "selector constant has effects")
                constants += variable.nameAsString
            } else {
                requireOwned(variable.initializer.isEmpty, "selector field has a custom initializer")
                instanceFields[variable.nameAsString] = resolved.describe()
            }
        }
        requireOwned(type.constructors.size == 1, "selector construction has multiple paths")
        val constructor = type.constructors.single()
        requireOwned(constructor.parameters.size == instanceFields.size && constructor.body.statements.size == instanceFields.size,
            "selector construction has work beyond final field assignment")
        val assigned = mutableSetOf<String>()
        for (statement in constructor.body.statements) {
            val assignment = (statement as? ExpressionStmt)?.expression as? AssignExpr
            requireOwned(assignment != null && assignment.operator == AssignExpr.Operator.ASSIGN && assignment.target.isFieldAccessExpr &&
                assignment.target.asFieldAccessExpr().scope.isThisExpr && assignment.value.isNameExpr, "selector constructor mutates other state")
            val value = requireNotNull(assignment)
            val name = value.target.asFieldAccessExpr().nameAsString
            val parameter = constructor.parameters.singleOrNull { it.nameAsString == value.value.asNameExpr().nameAsString }
            requireOwned(assigned.add(name) && parameter != null && instanceFields[name] == parameter.type.resolve().describe(),
                "selector field is not assigned its matching immutable parameter")
        }
        requireOwned(assigned == instanceFields.keys, "selector construction does not cover every field")
        requireOwned(type.methods.size == signatures.size && type.methods.map { it.nameAsString }.toSet() == signatures.keys,
            "extra or missing provider methods need a state transport")

        fun unwrap(expression: Expression): Expression = if (expression.isEnclosedExpr) unwrap(expression.asEnclosedExpr().inner) else expression
        fun delegates(call: MethodCallExpr, method: MethodDeclaration): Boolean = call.nameAsString == method.nameAsString &&
            call.scope.isPresent && ownField(call.scope.orElseThrow(), delegate) &&
            call.arguments.map { unwrap(it).toString() } == method.parameters.map { it.nameAsString } &&
            call.resolve().declaringType().qualifiedName == OLD

        for (method in type.methods) {
            val signature = signatures.getValue(method.nameAsString)
            requireOwned(!method.isStatic && method.body.isPresent && method.parameters.map { it.type.resolve().describe() } == signature.first &&
                method.type.resolve().describe() == signature.second, "provider signature is not the legacy SDK contract")
            if (method.nameAsString !in setOf("insertItem", "extractItem")) {
                val returned = method.body.orElseThrow().statements.singleOrNull() as? ReturnStmt
                val call = returned?.expression?.orElse(null) as? MethodCallExpr
                requireOwned(call != null && delegates(call, method), "provider query does not directly delegate")
                continue
            }
            val parameters = method.parameters.map { it.nameAsString }.toSet()
            fun pure(expression: Expression): Boolean = when (val value = unwrap(expression)) {
                is LiteralExpr -> true
                is NameExpr -> value.nameAsString in parameters || (instanceFields.keys + constants).any { ownField(value, it) }
                is FieldAccessExpr -> (instanceFields.keys + constants).any { ownField(value, it) } ||
                    value.resolve().isEnumConstant
                is BinaryExpr -> pure(value.left) && pure(value.right)
                is UnaryExpr -> value.operator in setOf(UnaryExpr.Operator.LOGICAL_COMPLEMENT, UnaryExpr.Operator.BITWISE_COMPLEMENT,
                    UnaryExpr.Operator.PLUS, UnaryExpr.Operator.MINUS) && pure(value.expression)
                is MethodCallExpr -> value.nameAsString == "equals" && value.arguments.size == 1 && value.scope.isPresent &&
                    pure(value.scope.orElseThrow()) && pure(value.getArgument(0)) &&
                    value.resolve().declaringType().qualifiedName == "java.lang.Enum"
                else -> false
            }
            fun returns(expression: Expression): Boolean = when (val value = unwrap(expression)) {
                is ConditionalExpr -> pure(value.condition) && returns(value.thenExpr) && returns(value.elseExpr)
                is MethodCallExpr -> delegates(value, method)
                is NameExpr -> method.nameAsString == "insertItem" && value.nameAsString == method.getParameter(1).nameAsString
                is FieldAccessExpr -> method.nameAsString == "extractItem" && value.nameAsString == "EMPTY" &&
                    value.scope.toString() in setOf("ItemStack", STACK) && value.resolve().isField &&
                    value.resolve().asField().declaringType().qualifiedName == STACK
                else -> false
            }
            fun selector(statement: Statement): Boolean = when (statement) {
                is BlockStmt -> statement.statements.all { selector(it) }
                is IfStmt -> pure(statement.condition) && selector(statement.thenStmt) && statement.elseStmt.map { selector(it) }.orElse(true)
                is ReturnStmt -> statement.expression.isPresent && returns(statement.expression.orElseThrow())
                else -> false
            }
            requireOwned(selector(method.body.orElseThrow()), "provider writes state or escapes the transactional delegate")
        }
    }
}
