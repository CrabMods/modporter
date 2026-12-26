package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ArrayAccessExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import com.github.javaparser.ast.Node
import java.util.Collections
import java.util.IdentityHashMap

/**
 * 26.1.2 expands the old integer custom-model selector into one float channel; this is also
 * the native CustomModelDataExpandFix's conversion of saved values. Both signed endpoints of
 * [-2^24, 2^24] are exactly representable. Arbitrary producers and old .value() reads are not
 * owned here: float storage alone cannot round-trip every int or distinguish all payloads.
 */
internal object Neo2612ExactCustomModelData {
    internal const val OWNER = "net.minecraft.world.item.component.CustomModelData"
    private const val LIMIT = 16_777_216L

    data class ExactPlan(val actions: List<() -> Unit>, val claimedNodes: Set<Node>)

    fun plan(unit: CompilationUnit, types: TypeSolver, project: List<CompilationUnit>): List<() -> Unit> =
        planWithClaims(unit, types, project).actions

    fun isStaticOutOfRange(expression: Expression): Boolean {
        val value = integer(unwrap(expression)) ?: return false
        return value !in -LIMIT..LIMIT
    }

    fun planWithClaims(unit: CompilationUnit, types: TypeSolver, project: List<CompilationUnit>): ExactPlan {
        val claimed = Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
        val creationActions = unit.findAll(ObjectCreationExpr::class.java).mapNotNull { creation ->
            if (creation.type.nameAsString != "CustomModelData" ||
                creation.arguments.size != 1 || creation.scope.isPresent || creation.anonymousClassBody.isPresent) return@mapNotNull null
            val constructor = runCatching { creation.resolve() }.getOrNull() ?: return@mapNotNull null
            if (constructor.declaringType().qualifiedName != OWNER || constructor.numberOfParams != 1 ||
                constructor.getParam(0).type.describe() != "int") return@mapNotNull null
            val value = creation.getArgument(0)
            if (creation.comment.isPresent || creation.allContainedComments.isNotEmpty() ||
                !exactInteger(value) && !exactArrayRead(value) && !registeredSelector(value, project)) return@mapNotNull null
            // Fully-qualified package names must not name a local value or a nested source type.
            val context = JavaParserFactory.getContext(creation, types)
            if (listOf("java", "net").any { context.solveSymbol(it).isSolved || context.solveType(it).isSolved })
                return@mapNotNull null
            claimed.add(creation)
            val template = construction(value.toString())
            val action: () -> Unit = {
                check(creation.arguments.singleOrNull() === value && creation.findCompilationUnit().orElse(null) === unit &&
                    construction(value.toString()) == template) {
                    "CustomModelData source changed before transport: $creation"
                }
                val replacement = StaticJavaParser.parseExpression<ObjectCreationExpr>(template)
                check(creation.replace(LexicalPreservingPrinter.setup(replacement))) {
                    "Cannot print the exact CustomModelData transport"
                }
            }
            action
        }
        val assertionActions = assertedSelectors(unit, project, claimed)
        return ExactPlan(creationActions + assertionActions, claimed)
    }

    fun construction(value: String) =
        "new $OWNER(java.util.List.of((float) ($value)), java.util.List.of(), java.util.List.of(), java.util.List.of())"

    /** Trace an immutable int property back to a private registration factory and every literal
     * in the source registry. A constructor call elsewhere or an override invalidates that proof. */
    private fun registeredSelector(expression: Expression, project: List<CompilationUnit>): Boolean {
        val read = expression as? MethodCallExpr ?: return false
        if (read.arguments.isNotEmpty()) return false
        val getter = runCatching { read.resolve() }.getOrNull() ?: return false
        if (getter.returnType.describe() != "int") return false
        val name = getter.declaringType().qualifiedName
        val record = project.asSequence().flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java).asSequence() }
            .singleOrNull { it.nameAsString == name.substringAfterLast('.') && it.fullyQualifiedName.orElse(null) == name } ?: return false
        val method = record.getMethodsByName(read.nameAsString).singleOrNull { it.parameters.isEmpty() } ?: return false
        val body = method.body.orElse(null)?.statements?.singleOrNull() as? com.github.javaparser.ast.stmt.ReturnStmt ?: return false
        val field = (body.expression.orElse(null) as? NameExpr)?.nameAsString ?: return false
        val property = record.getFieldByName(field).orElse(null) ?: return false
        if (!property.isPrivate || !property.isFinal || property.isStatic || property.variables.singleOrNull()?.typeAsString != "int") return false
        val constructor = record.constructors.singleOrNull() ?: return false
        val write = constructor.body.findAll(AssignExpr::class.java).singleOrNull {
            it.operator == AssignExpr.Operator.ASSIGN && it.target.toString() == "this.$field"
        } ?: return false
        val parameter = (write.value as? NameExpr)?.nameAsString ?: return false
        val index = constructor.parameters.indexOfFirst { it.nameAsString == parameter && it.typeAsString == "int" }
        if (index < 0 || constructor.body.findAll(NameExpr::class.java).count { it.nameAsString == parameter } != 1) return false
        val label = record.nameAsString
        if (project.any { u -> u.findAll(ClassOrInterfaceDeclaration::class.java).any { type ->
                type.extendedTypes.any { it.nameAsString == label }
            } || u.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any {
                it.identifier == "new" && it.scope.toString().substringAfterLast('.') == label
            } }) return false
        val creation = project.asSequence().flatMap { it.findAll(ObjectCreationExpr::class.java).asSequence() }
            .singleOrNull { it.type.nameAsString == label } ?: return false
        if (creation.anonymousClassBody.isPresent || creation.arguments.size != constructor.parameters.size ||
            runCatching { creation.resolve().declaringType().qualifiedName }.getOrNull() != name) return false
        val supplied = creation.getArgument(index) as? NameExpr ?: return false
        val factory = creation.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (!factory.isPrivate || !factory.isStatic || factory.parameters.any { it.isVarArgs }) return false
        val arg = factory.parameters.indexOfFirst { it.nameAsString == supplied.nameAsString && it.typeAsString == "int" }
        if (arg < 0 || factory.findAll(NameExpr::class.java).count { it.nameAsString == supplied.nameAsString } != 1) return false
        val owner = factory.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (owner.getMethodsByName(factory.nameAsString).size != 1 ||
            owner.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any { it.identifier == factory.nameAsString }) return false
        val calls = owner.findAll(MethodCallExpr::class.java).filter { it.nameAsString == factory.nameAsString }
        return calls.isNotEmpty() && calls.all { site ->
            !site.scope.isPresent && site.arguments.size == factory.parameters.size && exactInteger(site.getArgument(arg))
        }
    }

    /** Compare the first native float channel exactly. Fractional and out-of-range data fail the
     * original assertion instead of truncating to an apparently correct integer. */
    private fun assertedSelectors(
        unit: CompilationUnit,
        project: List<CompilationUnit>,
        claimed: MutableSet<Node>
    ): List<() -> Unit> {
        if (unit.imports.none { it.nameAsString == OWNER }) return emptyList()
        return unit.findAll(MethodCallExpr::class.java).mapNotNull { call ->
            if (call.nameAsString != "value" || call.arguments.isNotEmpty()) return@mapNotNull null
            val value = call.scope.orElse(null) as? NameExpr ?: return@mapNotNull null
            val check = call.parentNode.orElse(null) as? MethodCallExpr ?: return@mapNotNull null
            if (check.nameAsString != "assertEquals" || check.arguments.size !in 2..3 || check.getArgument(1) !== call ||
                runCatching { value.calculateResolvedType().asReferenceType().qualifiedName }.getOrNull() != OWNER ||
                !registeredSelector(check.getArgument(0), project)) return@mapNotNull null
            claimed.add(call)
            val replacement = StaticJavaParser.parseExpression<Expression>(
                "new java.math.BigDecimal((double) $value.floats().get(0)).intValueExact()")
            val edit: () -> Unit = { kotlin.check(call.replace(replacement)) }
            edit
        }
    }

    private fun exactInteger(expression: Expression): Boolean {
        val value = integer(unwrap(expression)) ?: return false
        return value in -LIMIT..LIMIT
    }

    private fun integer(
        expression: Expression,
        visited: MutableSet<VariableDeclarator> = Collections.newSetFromMap(IdentityHashMap())
    ): Long? = when (expression) {
        is IntegerLiteralExpr -> runCatching { expression.asNumber().toInt().toLong() }.getOrNull()
        is UnaryExpr -> {
            val value = integer(unwrap(expression.expression), visited)
            when (expression.operator) {
                UnaryExpr.Operator.MINUS -> value?.let { (-it.toInt()).toLong() }
                UnaryExpr.Operator.PLUS -> value
                else -> null
            }
        }
        is NameExpr -> resolveConstantIntVariable(expression, visited)
        is FieldAccessExpr -> resolveStaticConstantIntField(expression, visited)
        else -> null
    }

    private fun resolveConstantIntVariable(expression: NameExpr, visited: MutableSet<VariableDeclarator>): Long? {
        val binding = runCatching { expression.resolve() }.getOrNull() ?: return null
        val node = runCatching { binding.toAst().orElse(null) }.getOrNull() ?: return null
        return when {
            binding.isField -> resolveStaticFinalIntDecl(node, expression.nameAsString, visited)
            binding.isVariable -> {
                val decl = when (node) {
                    is VariableDeclarator -> node
                    is VariableDeclarationExpr -> node.variables.singleOrNull { it.nameAsString == expression.nameAsString }
                    else -> null
                } ?: return null
                val varExpr = decl.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
                if (!varExpr.isFinal || decl.typeAsString != "int" || !visited.add(decl)) return null
                decl.initializer.orElse(null)?.let { integer(unwrap(it), visited) }
            }
            else -> null
        }
    }

    private fun resolveStaticConstantIntField(expression: FieldAccessExpr, visited: MutableSet<VariableDeclarator>): Long? {
        if (!isStaticTypeQualifier(expression.scope)) return null
        val scopeAsValue = (unwrap(expression.scope) as? NameExpr)?.let { scopeName ->
            runCatching { scopeName.resolve() }.getOrNull()?.let { it.isVariable || it.isParameter || it.isField }
        } == true
        if (scopeAsValue) return null
        val binding = runCatching { expression.resolve() }.getOrNull() ?: return null
        if (!binding.isField) return null
        val node = runCatching { binding.toAst().orElse(null) }.getOrNull() ?: return null
        return resolveStaticFinalIntDecl(node, expression.nameAsString, visited)
    }

    private fun resolveStaticFinalIntDecl(
        node: com.github.javaparser.ast.Node,
        name: String,
        visited: MutableSet<VariableDeclarator>
    ): Long? {
        val (field, decl) = when (node) {
            is FieldDeclaration -> node to node.variables.singleOrNull { it.nameAsString == name }
            is VariableDeclarator -> (node.parentNode.orElse(null) as? FieldDeclaration) to node
            else -> null to null
        }
        if (field == null || decl == null || !field.isStatic || !field.isFinal || decl.typeAsString != "int") return null
        if (!visited.add(decl)) return null
        return decl.initializer.orElse(null)?.let { integer(unwrap(it), visited) }
    }

    private tailrec fun isStaticTypeQualifier(expression: Expression): Boolean = when (expression) {
        is NameExpr -> true
        is FieldAccessExpr -> isStaticTypeQualifier(expression.scope)
        else -> false
    }

    /** Direct sibling declaration and a single read of the fresh array; no aliases/writes/captures. */
    private fun exactArrayRead(expression: Expression): Boolean {
        val read = unwrap(expression) as? ArrayAccessExpr ?: return false
        val array = unwrap(read.name) as? NameExpr ?: return false
        val binding = runCatching { array.resolve() }.getOrNull() ?: return false
        if (!binding.isVariable) return false
        val node = runCatching { binding.toAst().orElse(null) }.getOrNull() ?: return false
        val local = when (node) {
            is VariableDeclarator -> node
            is VariableDeclarationExpr -> node.variables.singleOrNull()
            else -> null
        } ?: return false
        if (local.nameAsString != array.nameAsString) return false
        val declaration = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: return false
        val earlier = declaration.parentNode.orElse(null) as? ExpressionStmt ?: return false
        val block = earlier.parentNode.orElse(null) as? BlockStmt ?: return false
        if (declaration.variables.size != 1 || !local.type.isArrayType ||
            local.type.asArrayType().componentType.asString() != "int") return false
        val initial = local.initializer.orElse(null) as? ArrayInitializerExpr ?: return false
        if (initial.values.isEmpty() || !initial.values.all(::exactInteger)) return false
        // Keeping scope adjacent also excludes delayed reads in captured expressions, callbacks and nested bodies.
        val index = block.statements.indexOfFirst { it === earlier }
        if (index < 0) return false
        val next = block.statements.getOrNull(index + 1) as? ExpressionStmt ?: return false
        if (!next.isAncestorOf(read)) return false
        val path = generateSequence(read.parentNode.orElse(null)) { it.parentNode.orElse(null) }.takeWhile { it !== next }
        if (path.any { it is com.github.javaparser.ast.expr.LambdaExpr ||
                        it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) return false
        return block.findAll(NameExpr::class.java).none { it !== array && it.nameAsString == array.nameAsString }
    }

    private tailrec fun unwrap(expression: Expression): Expression =
        if (expression is EnclosedExpr) unwrap(expression.inner) else expression
}
