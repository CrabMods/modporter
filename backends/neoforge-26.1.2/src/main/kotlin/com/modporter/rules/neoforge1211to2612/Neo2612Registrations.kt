package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.UnknownType
import java.util.Collections
import java.util.IdentityHashMap
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory

/** Registration factories receive their real registry identifier before constructing properties. */
internal object Neo2612Registrations {
    fun plan(unit: CompilationUnit, constructors: Neo2612ConstructorIdentities, types: TypeSolver, units: List<CompilationUnit> = listOf(unit)): List<() -> Unit> =
        Planner(unit, constructors, types, units).plan()

    private class Planner(private val unit: CompilationUnit, private val constructors: Neo2612ConstructorIdentities, private val types: TypeSolver,
                          private val units: List<CompilationUnit>) {
        val actions = mutableListOf<() -> Unit>()
        private val usedNames = (unit.findAll(NameExpr::class.java).map { it.nameAsString } +
            unit.findAll(Parameter::class.java).map { it.nameAsString }).toMutableSet()
        private val allCalls = unit.findAll(MethodCallExpr::class.java)
        private val visitedFactories = IdentityHashMap<Expression, String>()
        private val helpers = linkedMapOf<String, Pair<MethodDeclaration, String>>()
        private val helperCalls = Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
        private val helperReferences = Collections.newSetFromMap(IdentityHashMap<MethodReferenceExpr, Boolean>())
        private val wrappers = mutableMapOf<Pair<String, Int>, String>()
        private val helperRegistries = mutableMapOf<String, String>()

        fun plan(): List<() -> Unit> {
            for (call in allCalls.filter { it.nameAsString == "register" && it.arguments.size == 2 && it.scope.isPresent }) {
                val registry = registryKind(call.scope.orElseThrow()) ?: continue
                require(call.getArgument(0).calculateResolvedType().describe() == "java.lang.String") {
                    "Registry identity needs a string name: $call"
                }
                factory(call.getArgument(1), registry)
            }
            for ((signature, entry) in helpers) {
                require(callsTo(entry.first).all { it in helperCalls }) {
                    "Registry helper also escapes the registration call graph: $signature"
                }
                require(unit.findAll(MethodReferenceExpr::class.java).none { it.identifier == entry.first.nameAsString && it !in helperReferences }) {
                    "Registry helper method reference needs explicit identity capture: $signature"
                }
            }
            return actions
        }

        private fun registryKind(scope: Expression): String? {
            val reference = runCatching { scope.calculateResolvedType() }.getOrNull() ?: return null
            if (!reference.isReferenceType) return null
            val type = reference.asReferenceType()
            return when (type.qualifiedName) {
                "net.neoforged.neoforge.registries.DeferredRegister.Items" -> "ITEM"
                "net.neoforged.neoforge.registries.DeferredRegister.Blocks" -> "BLOCK"
                "net.neoforged.neoforge.registries.DeferredRegister" -> when (type.typeParametersValues().singleOrNull()?.describe()) {
                    "net.minecraft.world.item.Item" -> "ITEM"
                    "net.minecraft.world.level.block.Block" -> "BLOCK"
                    else -> null
                }
                else -> null
            }
        }

        private fun freshName(): String {
            var value = "modporterRegistrationId"
            var suffix = 0
            while (value in usedNames) value = "modporterRegistrationId${++suffix}"
            usedNames += value
            return value
        }

        private fun factory(expression: Expression, registry: String) {
            visitedFactories[expression]?.let {
                require(it == registry) { "A factory is shared between item and block registries" }
                return
            }
            visitedFactories[expression] = registry
            if (expression is NameExpr) {
                wrapper(expression, registry)
                return
            }
            if (expression is MethodReferenceExpr && expression.identifier == "new") {
                actions += constructors.reference(expression, registry, freshName())
                return
            }
            if (expression is MethodReferenceExpr) {
                factoryReference(expression, registry)
                return
            }
            require(expression is LambdaExpr && expression.parameters.size <= 1) {
                "Registry factory needs an explicit constructor/properties contract: $expression"
            }
            val id = expression.parameters.firstOrNull()?.nameAsString ?: freshName()
            if (expression.parameters.isEmpty()) actions += {
                expression.setParameters(NodeList(Parameter(UnknownType(), id)))
                expression.setEnclosingParameters(false)
            }
            val returnValues = if (expression.body is ExpressionStmt) listOf((expression.body as ExpressionStmt).expression)
                else expression.body.findAll(ReturnStmt::class.java).filter {
                    it.findAncestor(LambdaExpr::class.java).orElse(null) === expression
                }.map { it.expression.orElseThrow() }
            require(returnValues.isNotEmpty()) { "Registry factory has no explicit return: $expression" }
            returnValues.forEach { returned(it, registry, id) }
        }

        private fun returned(expression: Expression, registry: String, id: String) {
            when {
                expression.isEnclosedExpr -> returned(expression.asEnclosedExpr().inner, registry, id)
                expression.isConditionalExpr -> {
                    returned(expression.asConditionalExpr().thenExpr, registry, id)
                    returned(expression.asConditionalExpr().elseExpr, registry, id)
                }
                expression is ObjectCreationExpr -> {
                    actions += constructors.creation(expression, registry, id)
                }
                expression is MethodCallExpr && constructors.platformFactory(expression) -> actions += constructors.factory(expression, registry, id)
                expression is MethodCallExpr -> helper(expression, registry, id)
                else -> throw IllegalArgumentException("Indirect registry factory needs source identity transport: $expression")
            }
        }

        private fun sourceMethod(call: MethodCallExpr): MethodDeclaration {
            return bindMethod(call)
                ?.takeIf { it.isPrivate && it.isStatic && it.body.isPresent && it.parameters.none { p -> p.isVarArgs } }
                ?: throw IllegalArgumentException("Registry helper needs a private static source-owned implementation in this unit: $call")
        }

        private fun bindMethod(call: MethodCallExpr): MethodDeclaration? {
            // A unique source member with no inherited/imported overload can be
            // bound before generic lambda arguments are inferred. JavaParser
            // otherwise erases enum-map lambda arguments to Object.
            if (call.scope.isEmpty) {
                val owner = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val candidates = owner?.methods.orEmpty().filter {
                    it.nameAsString == call.nameAsString && it.parameters.size == call.arguments.size &&
                        it.parameters.none { parameter -> parameter.isVarArgs }
                }
                val imported = unit.imports.any { it.isStatic && (it.isAsterisk || it.name.identifier == call.nameAsString) }
                if (candidates.size == 1 && !imported && owner!!.resolve().allAncestors.none { ancestor ->
                        ancestor.typeDeclaration.orElseThrow().declaredMethods.any {
                            it.name == call.nameAsString && it.numberOfParams == call.arguments.size
                        }
                    }) return candidates.single()
            }
            val signature = call.resolve().qualifiedSignature
            return unit.findAll(MethodDeclaration::class.java).singleOrNull { it.resolve().qualifiedSignature == signature }
        }

        private fun callsTo(method: MethodDeclaration): List<MethodCallExpr> {
            val signature = method.resolve().qualifiedSignature
            return allCalls.filter { call ->
                if (call.nameAsString != method.nameAsString) return@filter false
                if (call.scope.isPresent && registryKind(call.scope.orElseThrow()) != null) return@filter false
                bindMethod(call)?.resolve()?.qualifiedSignature == signature
            }
        }

        private fun wrapper(expression: NameExpr, registry: String) {
            val method = expression.findAncestor(MethodDeclaration::class.java).orElseThrow {
                IllegalArgumentException("Registry supplier is not a source helper parameter: $expression")
            }
            require(method.isStatic && method.parameters.none { it.isVarArgs } && (method.isPrivate || unitOwned(method))) {
                "Registry supplier wrapper needs private static source ownership: $method"
            }
            val index = method.parameters.indexOfFirst { it.nameAsString == expression.nameAsString }
            require(index >= 0) { "Registry supplier is not a source helper parameter: $expression" }
            val parameter = method.getParameter(index)
            require(parameter.type.resolve().asReferenceType().qualifiedName == "java.util.function.Supplier") {
                "Registry supplier wrapper has an unsupported functional contract: $parameter"
            }
            require(method.body.orElseThrow().findAll(NameExpr::class.java)
                .filter { it.nameAsString == parameter.nameAsString }.all { use ->
                    val parent = use.parentNode.orElse(null) as? MethodCallExpr
                    parent != null && parent.nameAsString == "register" && parent.arguments.size == 2 &&
                        parent.getArgument(1) === use && parent.scope.isPresent && registryKind(parent.scope.orElseThrow()) == registry
                }) { "Registry supplier parameter escapes its registration-only contract: $parameter" }
            val signature = method.resolve().qualifiedSignature
            val wrapperKey = signature to index
            wrappers[wrapperKey]?.let { require(it == registry); return }
            wrappers[wrapperKey] = registry
            val result = parameter.type.asClassOrInterfaceType().typeArguments.orElseThrow().single()
            actions += { parameter.setType(StaticJavaParser.parseType("java.util.function.Function<net.minecraft.resources.Identifier, $result>")) }
            val callers = callsTo(method)
            // A wrapper nothing calls never ran in 1.21.1; its parameter changes with its (absent) callers. A method
            // reference would call it unseen.
            require(callers.isNotEmpty() || unit.findAll(MethodReferenceExpr::class.java).none { it.identifier == method.nameAsString }) {
                "Registry supplier wrapper has no source callers: $signature"
            }
            for (caller in callers) factory(caller.getArgument(index), registry)
        }

        /**
         * A non-private static wrapper all of whose project callers are in this unit: no other project unit calls it (qualified
         * by its class, through a static import, or from a subclass) or names it in a method reference. Its parameter can then
         * change with its callers. A caller outside the project could not keep its 1.21.1 Supplier either: a 26.1.2 block or
         * item needs its registry id in the properties it is constructed with (BlockBehaviour.Properties#setId,
         * Item.Properties#setId), so a factory that does not receive the id has no 26.1.2 form.
         */
        private fun unitOwned(method: MethodDeclaration): Boolean {
            val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
            val qualified = owner.fullyQualifiedName.orElse(null) ?: return false
            val signature = runCatching { method.resolve().qualifiedSignature }.getOrNull() ?: return false
            return units.filter { it !== unit }.none { other ->
                val imported = other.imports.any { it.isStatic && (it.isAsterisk && it.nameAsString == qualified || it.nameAsString == "$qualified.${method.nameAsString}") }
                val extending = other.findAll(ClassOrInterfaceDeclaration::class.java).any { declaration -> declaration.extendedTypes.any { it.nameAsString == owner.nameAsString } }
                other.findAll(MethodReferenceExpr::class.java).any { it.identifier == method.nameAsString && it.scope.toString().substringAfterLast('.') == owner.nameAsString } ||
                    other.findAll(MethodCallExpr::class.java).any { call ->
                        call.nameAsString == method.nameAsString && call.arguments.size == method.parameters.size && when (val scope = call.scope.orElse(null)) {
                            null -> imported || extending
                            else -> scope.toString().substringAfterLast('.') == owner.nameAsString
                        } && runCatching { call.resolve().qualifiedSignature }.getOrNull().let { it == null || it == signature }
                    }
            }
        }

        private fun helper(call: MethodCallExpr, registry: String, callerId: String) {
            val method = sourceMethod(call)
            if (!helperCalls.add(call)) return
            actions += { call.arguments.add(0, NameExpr(callerId)) }
            ensureHelper(method, registry)
        }

        private fun factoryReference(reference: MethodReferenceExpr, registry: String) {
            require(reference.scope.isTypeExpr) { "Registry factory method reference needs an explicit source type: $reference" }
            val scope = reference.scope.asTypeExpr().type
            val text = scope.toString()
            require(!JavaParserFactory.getContext(reference.scope, types).solveSymbol(text.substringBefore('.')).isSolved) {
                "Registry factory method reference scope is a value: $reference"
            }
            val qualified = scope.resolve().asReferenceType().qualifiedName
            val owner = unit.findAll(ClassOrInterfaceDeclaration::class.java).singleOrNull { it.fullyQualifiedName.orElse(null) == qualified }
                ?: throw IllegalArgumentException("Registry factory method reference lacks source ownership in this unit: $reference")
            val method = owner.methods.singleOrNull { it.nameAsString == reference.identifier && it.parameters.isEmpty() && it.isPrivate && it.isStatic && it.body.isPresent }
                ?: throw IllegalArgumentException("Registry factory method reference needs a unique private static zero-argument source method: $reference")
            require(owner.resolve().allAncestors.none { ancestor -> ancestor.typeDeclaration.orElseThrow().declaredMethods.any {
                it.name == reference.identifier && it.numberOfParams == 0
            } } && owner.methods.none { it.nameAsString == reference.identifier && it.parameters.size == 1 &&
                it.getParameter(0).type.resolve().describe() in setOf("net.minecraft.resources.ResourceLocation", "java.lang.Object") }) {
                "Registry factory method reference has unresolved inherited or functional overloads: $reference"
            }
            helperReferences += reference
            ensureHelper(method, registry)
            val id = freshName()
            actions += {
                val call = MethodCallExpr(StaticJavaParser.parseExpression(text), reference.identifier).addArgument(NameExpr(id))
                reference.typeArguments.ifPresent { arguments -> call.setTypeArguments(NodeList(arguments.map { it.clone() })) }
                reference.replace(LambdaExpr(NodeList(Parameter(UnknownType(), id)), call).setEnclosingParameters(false))
            }
        }

        private fun ensureHelper(method: MethodDeclaration, registry: String) {
            val signature = method.resolve().qualifiedSignature
            helperRegistries[signature]?.let { require(it == registry) { "Registry helper is shared across different registry kinds: $signature" } }
            helperRegistries[signature] = registry
            val known = helpers[signature]
            val id = known?.second ?: freshName()
            if (known != null) return
            helpers[signature] = method to id
            actions += { method.parameters.add(0, Parameter(StaticJavaParser.parseType("net.minecraft.resources.Identifier"), id)) }
            val returns = method.body.orElseThrow().findAll(ReturnStmt::class.java).filter {
                it.findAncestor(MethodDeclaration::class.java).orElse(null) === method && it.findAncestor(LambdaExpr::class.java).isEmpty
            }
            require(returns.isNotEmpty()) { "Registry helper has no explicit return: $method" }
            for (statement in returns) {
                returned(statement.expression.orElseThrow(), registry, id)
            }
        }
    }
}
