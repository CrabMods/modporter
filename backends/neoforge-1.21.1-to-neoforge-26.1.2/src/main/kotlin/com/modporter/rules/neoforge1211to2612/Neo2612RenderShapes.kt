package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.type.ClassOrInterfaceType

/**
 * 1.21.1 `getRenderShape(BlockState)` bodies choosing ENTITYBLOCK_ANIMATED by state, which 26.1.2 removed (its
 * RenderShape is INVISIBLE or MODEL). When the body reads only its own state's properties and constants, the 1.21.1
 * shape of every state is a pure function of the state: the method becomes the static twin [TWIN] returning the 1.21.1
 * shape's name (its RenderShape constants become their names, the body is otherwise unchanged), and a new
 * `getRenderShape` returns INVISIBLE for the states the twin names INVISIBLE and MODEL for the others. The generated
 * block layer hook makes the ENTITYBLOCK_ANIMATED states particle-only (1.21.1 never meshed them) and the legacy block
 * renderer reads the same twin.
 *
 * A pure body is built only from: return and if statements; the method's own parameter; `state.getValue(CONSTANT)`;
 * zero-argument project getters returning a final field of their own instance; static final fields and enum
 * constants; literals; `==`, `!=`, `&&`, `||`, `!`, conditionals and parentheses. Any other body fails closed.
 */
object Neo2612RenderShapeTwins {
    const val TWIN = "modporter\$legacyRenderShape"
    private const val RENDER_SHAPE = "net.minecraft.world.level.block.RenderShape"
    private const val STATE_HOLDER = "net.minecraft.world.level.block.state.StateHolder"
    private val SHAPES = setOf("INVISIBLE", "MODEL", "ENTITYBLOCK_ANIMATED")

    /** The first node of [method]'s body that is not a read of its own state's properties or of constants, or null. */
    fun impurity(method: MethodDeclaration): Node? {
        val body = method.body.orElse(null) ?: return method
        val parameter = method.parameters.singleOrNull() ?: return method
        return statement(body, parameter)
    }

    private fun statement(statement: Statement, parameter: Parameter): Node? = when (statement) {
        is BlockStmt -> statement.statements.firstNotNullOfOrNull { statement(it, parameter) }
        is ReturnStmt -> statement.expression.orElse(null)?.let { expression(it, parameter) } ?: if (statement.expression.isPresent) null else statement
        is IfStmt -> expression(statement.condition, parameter) ?: statement(statement.thenStmt, parameter)
            ?: statement.elseStmt.orElse(null)?.let { statement(it, parameter) }
        else -> statement
    }

    private fun constant(expression: Expression): Boolean = runCatching {
        val value = when (expression) {
            is NameExpr -> expression.resolve()
            is FieldAccessExpr -> expression.resolve()
            else -> return false
        }
        if (value.isEnumConstant) return true
        if (!value.isField) return false
        val field = value.asField()
        field.isStatic && when (val node = field.toAst().orElse(null)) {
            is FieldDeclaration -> node.isFinal
            is VariableDeclarator -> (node.parentNode.orElse(null) as? FieldDeclaration)?.isFinal == true
            // A library field: static final in its class file.
            else -> Neo2612SerializerContracts.isFinal(field)
        }
    }.getOrDefault(false)

    private fun parameterRead(expression: Expression, parameter: Parameter): Boolean =
        expression is NameExpr && expression.nameAsString == parameter.nameAsString && runCatching { expression.resolve().toAst().orElse(null) }.getOrNull() === parameter

    /** A zero-argument instance method of project source whose body returns a final field of its own instance. */
    private fun getter(call: MethodCallExpr): Boolean = runCatching {
        if (call.arguments.isNonEmpty) return false
        val declaration = call.resolve().toAst().orElse(null) as? MethodDeclaration ?: return false
        if (declaration.isStatic || declaration.parameters.isNonEmpty) return false
        val returned = (declaration.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) ?: return false
        val read = when (returned) {
            is NameExpr -> returned
            is FieldAccessExpr -> if (returned.scope.isThisExpr) returned else return false
            else -> return false
        }
        val field = (if (read is NameExpr) read.resolve() else (read as FieldAccessExpr).resolve()).takeIf { it.isField }?.asField() ?: return false
        val node = field.toAst().orElse(null)
        val final = when (node) {
            is FieldDeclaration -> node.isFinal
            is VariableDeclarator -> (node.parentNode.orElse(null) as? FieldDeclaration)?.isFinal == true
            else -> false
        }
        !field.isStatic && final && field.declaringType().qualifiedName == declaration.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java)
            .orElse(null)?.resolve()?.qualifiedName
    }.getOrDefault(false)

    private fun expression(expression: Expression, parameter: Parameter): Node? = when (expression) {
        is EnclosedExpr -> expression(expression.inner, parameter)
        is BooleanLiteralExpr, is NullLiteralExpr, is IntegerLiteralExpr, is StringLiteralExpr, is CharLiteralExpr, is LongLiteralExpr -> null
        is NameExpr -> if (parameterRead(expression, parameter) || constant(expression)) null else expression
        is FieldAccessExpr -> if (constant(expression)) null else expression
        is BinaryExpr -> if (expression.operator in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS, BinaryExpr.Operator.AND, BinaryExpr.Operator.OR))
            expression(expression.left, parameter) ?: expression(expression.right, parameter) else expression
        is UnaryExpr -> if (expression.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT) expression(expression.expression, parameter) else expression
        is ConditionalExpr -> expression(expression.condition, parameter) ?: expression(expression.thenExpr, parameter) ?: expression(expression.elseExpr, parameter)
        is MethodCallExpr -> {
            val scope = expression.scope.orElse(null)
            val stateRead = expression.nameAsString == "getValue" && expression.arguments.size == 1 && scope != null && parameterRead(scope, parameter) &&
                constant(expression.getArgument(0)) && runCatching { expression.resolve().declaringType().qualifiedName }.getOrNull() == STATE_HOLDER
            when {
                stateRead -> null
                scope != null && getter(expression) -> expression(scope, parameter)
                else -> expression
            }
        }
        else -> expression
    }

    /** The RenderShape constant [expression] names, or null. */
    fun shape(expression: Expression): String? {
        if (expression !is FieldAccessExpr && expression !is NameExpr) return null
        val name = if (expression is FieldAccessExpr) expression.nameAsString else (expression as NameExpr).nameAsString
        if (name !in SHAPES) return null
        val value = runCatching { if (expression is FieldAccessExpr) expression.resolve() else (expression as NameExpr).resolve() }.getOrNull() ?: return null
        val owner = runCatching {
            when {
                value.isEnumConstant -> value.asEnumConstant().type.describe()
                value.isField -> value.asField().declaringType().qualifiedName
                else -> null
            }
        }.getOrNull()
        return name.takeIf { owner == RENDER_SHAPE }
    }

    /**
     * Actions turning [method] into the static twin and adding the 26.1.2 getRenderShape; the twin's owner must be
     * reachable from the generated hook package (a public class, nested only in public static classes).
     */
    fun plan(method: MethodDeclaration): List<() -> Unit> {
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
            ?: throw IllegalArgumentException("ENTITYBLOCK_ANIMATED getRenderShape(BlockState) of an anonymous or local class has no reachable 1.21.1 twin: ${method.declarationAsString}")
        val chain = generateSequence(owner) { it.parentNode.orElse(null) as? ClassOrInterfaceDeclaration }.toList()
        require(chain.all { it.isPublic } && chain.dropLast(1).all { it.isStatic } && chain.last().parentNode.orElse(null) is com.github.javaparser.ast.CompilationUnit) {
            "ENTITYBLOCK_ANIMATED getRenderShape(BlockState) of ${owner.nameAsString} is not reachable from the generated block layer hook (a public class nested only in public static classes)"
        }
        require(owner.methods.none { it.nameAsString == TWIN }) { "${owner.nameAsString} already declares $TWIN" }
        val shapes = method.findAll(Expression::class.java).mapNotNull { node -> shape(node)?.let { node to it } }
        val parameter = method.getParameter(0)
        val modifiers = method.modifiers.filter { it.keyword != Modifier.Keyword.STATIC }.map { it.keyword }
        return listOf({
            val replacement = MethodDeclaration()
            replacement.setModifiers(NodeList(modifiers.map { Modifier(it) }))
            replacement.addMarkerAnnotation("Override")
            replacement.setType(StaticJavaParser.parseClassOrInterfaceType(RENDER_SHAPE))
            replacement.setName("getRenderShape")
            replacement.addParameter(parameter.clone())
            replacement.setBody(StaticJavaParser.parseBlock("{\n        return \"INVISIBLE\".equals($TWIN(${parameter.nameAsString})) ? $RENDER_SHAPE.INVISIBLE : $RENDER_SHAPE.MODEL;\n    }"))
            for ((node, name) in shapes) node.replace(StringLiteralExpr(name))
            method.annotations.filter { it.nameAsString == "Override" || it.nameAsString == "java.lang.Override" }.toList().forEach { it.remove() }
            method.setModifiers(Modifier.Keyword.PUBLIC, Modifier.Keyword.STATIC)
            method.setType(StaticJavaParser.parseClassOrInterfaceType("String"))
            method.setName(TWIN)
            owner.members.addAfter(replacement, method)
        })
    }

    /** The source-qualified (canonical) name of the twin's owner, for a method reference. */
    fun canonical(method: MethodDeclaration): String {
        val owner = method.parentNode.orElse(null) as ClassOrInterfaceDeclaration
        return owner.resolve().qualifiedName
    }

    /** `getRenderShape(BlockState)`, an instance method. */
    fun renderShape(method: MethodDeclaration): Boolean = method.nameAsString == "getRenderShape" && method.parameters.size == 1 && !method.isStatic &&
        runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() == "net.minecraft.world.level.block.state.BlockState"
}

/**
 * Project block classes inheriting their render shape from a vanilla class whose effective shape 26.1.2 changed.
 * 1.21.1 BaseEntityBlock#getRenderShape returned INVISIBLE (BaseEntityBlock.java :23-24); 26.1.2 BaseEntityBlock
 * declares no getRenderShape, so its subclasses inherit BlockBehaviour's MODEL (26.1.2 BlockBehaviour.java :210-212).
 * The vanilla tables (vanilla-block-render-shapes.json `classes` for 1.21.1, `targetClasses` for 26.1.2) give the
 * shape the nearest vanilla class declares on each side. For the topmost project class of such a hierarchy (its
 * superclass is a library class) without its own getRenderShape, a differing INVISIBLE or MODEL 1.21.1 shape is
 * declared on that class, so it and its project subclasses without an override answer as in 1.21.1 everywhere 26.1.2
 * reads the shape (section meshing, falling block, shadow and sprint particle checks). An inherited 1.21.1
 * ENTITYBLOCK_ANIMATED, which 26.1.2 removed, is handed to the block layer family ([animated]), which treats it as a
 * constant ENTITYBLOCK_ANIMATED; an anonymous class of such a hierarchy fails closed.
 */
class Neo2612InheritedRenderShapes(units: List<com.github.javaparser.ast.CompilationUnit>) {
    /** The project's own types, by qualified name: any other superclass is a library class. */
    private val projectTypes = units.flatMap { unit -> unit.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java) }
        .mapNotNull { it.fullyQualifiedName.orElse(null) }.toSet()

    private companion object {
        const val BLOCK_BEHAVIOUR = "net.minecraft.world.level.block.state.BlockBehaviour"
        const val TABLE = "/rules/neoforge1211to2612/vanilla-block-render-shapes.json"
        val tables: Pair<Map<String, String>, Map<String, String>> by lazy {
            val json = requireNotNull(Neo2612InheritedRenderShapes::class.java.getResourceAsStream(TABLE)).bufferedReader().use {
                kotlinx.serialization.json.Json.parseToJsonElement(it.readText()) as kotlinx.serialization.json.JsonObject
            }
            fun table(key: String) = (json.getValue(key) as kotlinx.serialization.json.JsonObject).mapValues {
                (it.value as kotlinx.serialization.json.JsonPrimitive).content
            }
            table("classes") to table("targetClasses")
        }
    }

    /** Topmost project classes inheriting the 1.21.1 ENTITYBLOCK_ANIMATED of a vanilla class (qualified name), with that class. */
    val animated = sortedMapOf<String, String>()

    /** Classes given their 1.21.1 render shape, with the vanilla class they inherited it from and the shape. */
    private val declared = mutableListOf<Triple<com.github.javaparser.ast.CompilationUnit, String, Pair<String, String>>>()

    /** The superclass chain (classes only) from [type] upward, by qualified name, with each declaration. */
    private fun chain(type: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration): List<com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration> {
        val result = mutableListOf(type)
        var current = type
        while (result.size < 64) {
            val next = runCatching { current.ancestors.mapNotNull { it.typeDeclaration.orElse(null) }.firstOrNull { it.isClass } }.getOrNull() ?: break
            result += next
            current = next
        }
        return result
    }

    private fun declares(type: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration) = runCatching {
        type.declaredMethods.any { method ->
            method.name == "getRenderShape" && method.numberOfParams == 1 && !method.isStatic &&
                method.getParam(0).type.describe() == "net.minecraft.world.level.block.state.BlockState"
        }
    }.getOrDefault(false)

    /**
     * The 1.21.1 and 26.1.2 shapes the library superclass chain gives, with the vanilla class 1.21.1 read; null when the
     * chain is no block, or a non-vanilla library class declares getRenderShape (it answers the same on both sides).
     */
    private fun shapes(superclass: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration): Triple<String, String, String>? {
        val chain = chain(superclass)
        if (chain.none { it.qualifiedName == BLOCK_BEHAVIOUR }) return null
        val (source, target) = tables
        var legacy: Pair<String, String>? = null
        for (type in chain) {
            val name = type.qualifiedName
            source[name]?.let { legacy = name to it }
            if (legacy != null) break
            if (!name.startsWith("net.minecraft.") && declares(type)) return null
        }
        val (vanilla, shape) = legacy ?: return null
        val now = chain.firstNotNullOfOrNull { target[it.qualifiedName] } ?: "MODEL"
        return Triple(vanilla, shape, now)
    }

    fun plan(unit: com.github.javaparser.ast.CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (declaration.isInterface || declaration.methods.any(Neo2612RenderShapeTwins::renderShape)) continue
            val extended = declaration.extendedTypes.singleOrNull() ?: continue
            val superclass = runCatching { extended.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: continue
            // A project superclass: the topmost project class of the hierarchy declares the shape for its subclasses.
            if (superclass.qualifiedName in projectTypes) continue
            val (vanilla, shape, now) = shapes(superclass) ?: continue
            if (shape == now) continue
            if (shape == "ENTITYBLOCK_ANIMATED") {
                // 26.1.2 removed the shape: the block layer family gives the class's states particle-only models (1.21.1 never
                // meshed them) under the same entity-scene gates as a constant ENTITYBLOCK_ANIMATED (Neo2612BlockLayers).
                declaration.fullyQualifiedName.orElse(null)?.let { animated[it] = vanilla }
                continue
            }
            declared += Triple(unit, declaration.nameAsString, vanilla to shape)
            actions += {
                val method = StaticJavaParser.parseBodyDeclaration(
                    "@Override\n    protected net.minecraft.world.level.block.RenderShape getRenderShape(net.minecraft.world.level.block.state.BlockState state) {\n" +
                        "        return net.minecraft.world.level.block.RenderShape.$shape;\n    }")
                declaration.addMember(method)
            }
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            val body = creation.anonymousClassBody.orElse(null) ?: continue
            if (body.any { it is MethodDeclaration && Neo2612RenderShapeTwins.renderShape(it) }) continue
            val type = runCatching { creation.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: continue
            if (type.qualifiedName in projectTypes) continue
            val (vanilla, shape, now) = shapes(type) ?: continue
            require(shape == now) {
                "Anonymous ${creation.type.nameAsString} inherits the 1.21.1 render shape $shape of $vanilla, which answers $now on 26.1.2; an anonymous class " +
                    "has no transport declaring it"
            }
        }
        return actions
    }

    fun notes(fileOf: (com.github.javaparser.ast.CompilationUnit) -> String): List<com.modporter.core.pipeline.ReportNote> = declared.map { (unit, name, inherited) ->
        com.modporter.core.pipeline.ReportNote("Block render shapes", "`$name` in `${fileOf(unit)}` inherited the 1.21.1 render shape ${inherited.second} from " +
            "${inherited.first}; 26.1.2 BaseEntityBlock declares no getRenderShape (its subclasses inherit BlockBehaviour's MODEL), so `$name` now " +
            "declares the 1.21.1 shape (section meshing, falling block, shadow and sprint particle checks read it as in 1.21.1)")
    }
}

/**
 * Rewrites direct 1.21.1 `state.getRenderShape() == RenderShape.<CONST>` (and `!=`) comparisons into server-safe
 * calls to `LegacyBlockRenderShapes.is(state, "<CONST>")` so vanilla blocks whose 26.1.2 render shape changed (such as
 * `ChestBlock`, `BedBlock`, `ShulkerBoxBlock`, and `BaseEntityBlock` subclasses) and ported `ENTITYBLOCK_ANIMATED`
 * blocks preserve their 1.21.1 comparison results on 26.1.2.
 */
class Neo2612RenderShapeQueries(
    private val project: java.nio.file.Path,
    private val types: com.github.javaparser.resolution.TypeSolver,
    private val layers: Neo2612BlockLayers
) {
    private var used = false
    private val rewritten = mutableListOf<com.github.javaparser.ast.CompilationUnit>()

    private val supportPkg by lazy {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
            "Block render shape query helper requires an owning mod id or root project name: $project"
        }
        "com.modporter.generated.$owner.v2612.block"
    }

    fun plan(unit: com.github.javaparser.ast.CompilationUnit): List<() -> Unit> {
        val matches = mutableListOf<Triple<BinaryExpr, MethodCallExpr, String>>()
        for (expr in unit.findAll(BinaryExpr::class.java)) {
            if (expr.operator != BinaryExpr.Operator.EQUALS && expr.operator != BinaryExpr.Operator.NOT_EQUALS) continue
            val enclosing = expr.findAncestor(MethodDeclaration::class.java).orElse(null)
            if (enclosing != null && Neo2612RenderShapeTwins.renderShape(enclosing)) continue
            val leftShape = Neo2612RenderShapeTwins.shape(expr.left)
            val rightShape = Neo2612RenderShapeTwins.shape(expr.right)
            val (call, shape) = when {
                rightShape != null && isGetRenderShapeCall(expr.left) -> (expr.left as MethodCallExpr) to rightShape
                leftShape != null && isGetRenderShapeCall(expr.right) -> (expr.right as MethodCallExpr) to leftShape
                else -> continue
            }
            if (call.scope.isEmpty) continue
            matches += Triple(expr, call, shape)
        }
        if (matches.isEmpty()) return emptyList()
        used = true
        rewritten += unit
        val helper = "$supportPkg.LegacyBlockRenderShapes"
        return listOf({
            for ((expr, call, shape) in matches) {
                val scope = call.scope.orElseThrow().clone()
                val invocation = MethodCallExpr(StaticJavaParser.parseExpression(helper), "is").apply {
                    addArgument(scope)
                    addArgument(StringLiteralExpr(shape))
                }
                val replacement: Expression = if (expr.operator == BinaryExpr.Operator.NOT_EQUALS) {
                    UnaryExpr(invocation, UnaryExpr.Operator.LOGICAL_COMPLEMENT)
                } else {
                    invocation
                }
                val placeholder = NullLiteralExpr()
                check(expr.replace(placeholder))
                check(placeholder.replace(replacement))
            }
            if (unit.findAll(NameExpr::class.java).none { it.nameAsString == "RenderShape" } &&
                unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "RenderShape" }) {
                unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == RENDER_SHAPE }.toList().forEach { it.remove() }
            }
        })
    }

    private fun isGetRenderShapeCall(expression: Expression): Boolean {
        val call = expression as? MethodCallExpr ?: return false
        if (call.nameAsString != "getRenderShape" || call.arguments.isNotEmpty()) return false
        val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() ?: return false
        return owner == BLOCK_STATE_BASE || owner == BLOCK_STATE
    }

    fun generated(): Map<java.nio.file.Path, String> {
        if (!used) return emptyMap()
        val shapes = requireNotNull(javaClass.getResourceAsStream(TABLE)).bufferedReader().use {
            kotlinx.serialization.json.Json.parseToJsonElement(it.readText()) as kotlinx.serialization.json.JsonObject
        }
        fun entries(key: String) = (shapes.getValue(key) as kotlinx.serialization.json.JsonObject).entries.joinToString(",\n        ") { (k, v) ->
            "Map.entry(\"$k\", \"${(v as kotlinx.serialization.json.JsonPrimitive).content}\")"
        }
        val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyBlockRenderShapes.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", supportPkg)
            .replace("@VANILLA_SHAPES@", entries("shapes"))
            .replace("@VANILLA_SHAPE_CLASSES@", entries("classes"))
            .replace("@ENTITY_BLOCK_ANIMATED@", layers.animatedEntries())
            .replace("@STATE_RENDER_SHAPES@", layers.stateShapeEntries())
        return mapOf(project.resolve("src/main/java/${supportPkg.replace('.', '/')}/LegacyBlockRenderShapes.java") to text)
    }

    fun notes(): List<com.modporter.core.pipeline.ReportNote> = if (!used) emptyList() else listOf(
        com.modporter.core.pipeline.ReportNote("Block render shapes", "Replaced ${rewritten.size} compilation unit(s) comparing " +
            "`BlockState#getRenderShape()` with `RenderShape` constants by `LegacyBlockRenderShapes.is(...)` to preserve 1.21.1 " +
            "render-shape classification (including removed `ENTITYBLOCK_ANIMATED` and changed vanilla block defaults)")
    )

    companion object {
        private const val TABLE = "/rules/neoforge1211to2612/vanilla-block-render-shapes.json"
        private const val RENDER_SHAPE = "net.minecraft.world.level.block.RenderShape"
        private const val BLOCK_STATE_BASE = "net.minecraft.world.level.block.state.BlockBehaviour.BlockStateBase"
        private const val BLOCK_STATE = "net.minecraft.world.level.block.state.BlockState"

        /** True when [expression] is directly compared to a 0-argument `getRenderShape()` call with `==` or `!=`. */
        fun isComparisonOperand(expression: Expression): Boolean {
            val parent = expression.parentNode.orElse(null) as? BinaryExpr ?: return false
            if (parent.operator != BinaryExpr.Operator.EQUALS && parent.operator != BinaryExpr.Operator.NOT_EQUALS) return false
            val other = if (parent.left === expression) parent.right else parent.left
            return other is MethodCallExpr && other.nameAsString == "getRenderShape" && other.arguments.isEmpty() && other.scope.isPresent
        }
    }
}
