package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.LocalClassDeclarationStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.stmt.SwitchEntry
import com.github.javaparser.ast.stmt.SwitchStmt
import com.github.javaparser.ast.stmt.ThrowStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.types.ResolvedType
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import java.nio.file.Path

/**
 * ItemInteractionResult folds into the sealed 26.1.2 InteractionResult.
 *
 * 1.21.1 consumers read three properties of a returned constant: consumption, a swing on the side that returned it
 * (Minecraft#startUseItem on the client, ServerGamePacketListenerImpl#handleUseItemOn on the server, both through
 * shouldSwing), and item use (ItemStack#useOn and the item-used trigger, through indicateItemUse). The 26.1.2 consumers
 * read consumesAction, Success#swingSource (CLIENT on the client, SERVER on the server) and Success#wasItemInteraction.
 * A legacy swinging success therefore becomes SUCCESS on the logical client and SUCCESS_SERVER on the logical server;
 * the side is the interaction's own level, so a constant is only rewritten where that level is bound and unchanged.
 */
class Neo2612InteractionResults {
    private var helper: String? = null
    private var assertionViews = false

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver, skip: (Node) -> Boolean = { false }): List<() -> Unit> =
        Planner(project, unit, types, skip).plan()

    fun generated(project: Path): Map<Path, String> {
        val qualified = helper ?: return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyInteractionResults.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", qualified.substringBeforeLast('.'))
            .replace("@ASSERTION_VIEWS@", if (assertionViews) """
    public static Legacy nullableOf(InteractionResult result) { return result == null ? null : of(result); }
    public static LegacyItem nullableItem(InteractionResult result) { return result == null ? null : item(result); }

""" else "")
        return mapOf(project.resolve("src/main/java/${qualified.replace('.', '/')}.java") to source)
    }

    /**
     * Side-aware results for 1.21.1 InteractionResultHolder producers (Neo2612ItemContracts). The holder's result
     * is consumed exactly like a returned InteractionResult (MultiPlayerGameMode#useItem and
     * ServerPlayerGameMode#useItem return holder.getResult()), so it uses the same level evidence.
     */
    inner class ItemUse internal constructor(project: Path, unit: CompilationUnit, types: TypeSolver) {
        private val planner = Planner(project, unit, types, { false })
        /** The target swinging success for a legacy SUCCESS produced at [at]. */
        fun success(at: Expression): String = planner.swingingSuccess(at)
        /** Builds the target of a legacy `flag ? SUCCESS : CONSUME` at [at] from the flag as it reads when applied. */
        fun sided(at: Expression, flag: Expression): (Expression) -> Expression = planner.sidedChoice(at, flag)
    }

    fun itemUse(project: Path, unit: CompilationUnit, types: TypeSolver) = ItemUse(project, unit, types)

    private enum class Side { CLIENT, SERVER }

    /** A level whose logical side is the side the enclosing interaction runs on. */
    private sealed interface LevelSource {
        val name: String
        fun clientFlag(): String
        data class LevelParameter(override val name: String) : LevelSource { override fun clientFlag() = "$name.isClientSide()" }
        data class CapturedLevel(override val name: String) : LevelSource { override fun clientFlag() = "$name.isClientSide()" }
        data class EntityParameter(override val name: String) : LevelSource { override fun clientFlag() = "$name.level().isClientSide()" }
        data class ContextParameter(override val name: String) : LevelSource { override fun clientFlag() = "$name.getLevel().isClientSide()" }
        data object ThisEntity : LevelSource { override val name = "this"; override fun clientFlag() = "this.level().isClientSide()" }
        data class BlockEntitySide(override val name: String, val guard: IfStmt, val original: Expression) : LevelSource {
            override fun clientFlag() = name
        }
    }

    private inner class Planner(
        private val project: Path,
        private val unit: CompilationUnit,
        private val types: TypeSolver,
        private val skip: (Node) -> Boolean
    ) {
        private val actions = mutableListOf<() -> Unit>()
        private val capturedSides = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<IfStmt, Boolean>())

        fun plan(): List<() -> Unit> {
            val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
            if (pkg.startsWith("com.modporter.generated.") && ".v2612." in pkg) return emptyList()
            val masked = com.modporter.platforms.SourceMask.mask(unit.toString())
            if (!masked.contains("InteractionResult")) return emptyList()
            val consumers = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Expression, Boolean>())
            for (switch in unit.findAll(SwitchExpr::class.java)) if (!skip(switch)) switchSelector(switch.selector, switch.entries, consumers)
            for (switch in unit.findAll(SwitchStmt::class.java)) if (!skip(switch)) switchSelector(switch.selector, switch.entries, consumers)
            for (call in unit.findAll(MethodCallExpr::class.java)) if (!skip(call)) legacyEqualityAssertion(call, consumers)
            for (binary in unit.findAll(BinaryExpr::class.java)) {
                if (skip(binary)) continue
                if (binary.operator != BinaryExpr.Operator.EQUALS && binary.operator != BinaryExpr.Operator.NOT_EQUALS) continue
                val left = constant(binary.left)
                val right = constant(binary.right)
                if (left == null && right == null) {
                    // Identity of two legacy-typed values is not preserved by the record results.
                    if (binary.left is LiteralExpr || binary.right is LiteralExpr) continue
                    require(!(binary.left is NameExpr || binary.left is MethodCallExpr || binary.left is FieldAccessExpr) || !legacyTyped(binary.left)) {
                        "Legacy interaction result identity comparison needs a constant: $binary"
                    }
                    continue
                }
                require(left == null || right == null) { "Legacy interaction result comparison of two constants: $binary" }
                val (value, legacy) = if (left != null) binary.right to left else binary.left to right!!
                require(value !is NullLiteralExpr) { "Legacy interaction result null comparison needs a value: $binary" }
                consumers += if (left != null) binary.left else binary.right
                val negate = binary.operator == BinaryExpr.Operator.NOT_EQUALS
                val helperType = helper()
                val valueOnRight = left != null
                actions += {
                    // Earlier contracts may have replaced the operand; read it from the comparison now.
                    val current = if (valueOnRight) binary.right else binary.left
                    val test = MethodCallExpr(StaticJavaParser.parseExpression(helperType), if (legacy.item) "isItem" else "is")
                    check(binary.replace(if (negate) UnaryExpr(test, UnaryExpr.Operator.LOGICAL_COMPLEMENT) else test))
                    test.addArgument(current)
                    test.addArgument(StaticJavaParser.parseExpression("$helperType.${if (legacy.item) "LegacyItem" else "Legacy"}.${legacy.name}"))
                }
            }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (skip(call)) continue
                if (call.nameAsString == "sidedSuccess" && call.arguments.size == 1) {
                    val declaring = call.resolve().declaringType().qualifiedName
                    if (declaring == OLD || declaring == ITEM) producer(call, declaring, "sidedSuccess")
                    continue
                }
                if (call.nameAsString !in INSTANCE_CALLS) continue
                val scope = call.scope.orElse(null) ?: continue
                if (scope is SuperExpr || scope is ThisExpr) continue
                val owner = legacyOwner(runCatching { scope.calculateResolvedType() }.getOrNull()) ?: continue
                when (call.nameAsString) {
                    "consumesAction" -> require(call.arguments.isEmpty()) { "Legacy interaction result call is not bound: $call" }
                    "equals" -> {
                        val legacy = call.arguments.singleOrNull()?.let(::constant)
                            ?: throw IllegalArgumentException("Legacy interaction result equality needs a constant: $call")
                        consumers += call.getArgument(0)
                        val helperType = helper()
                        actions += {
                            val current = call.scope.orElseThrow()
                            val input = MethodCallExpr(StaticJavaParser.parseExpression(helperType), if (legacy.item) "item" else "of")
                            val test = BinaryExpr(input,
                                StaticJavaParser.parseExpression("$helperType.${if (legacy.item) "LegacyItem" else "Legacy"}.${legacy.name}"), BinaryExpr.Operator.EQUALS)
                            check(call.replace(EnclosedExpr(test)))
                            input.addArgument(current)
                        }
                    }
                    "result" -> {
                        require(owner == ITEM && call.arguments.isEmpty()) { "Legacy interaction result call is not bound: $call" }
                        delegate(call, "result")
                    }
                    "shouldSwing", "indicateItemUse" -> {
                        require(owner == OLD && call.arguments.isEmpty()) { "Legacy interaction result call is not bound: $call" }
                        delegate(call, call.nameAsString)
                    }
                    else -> throw IllegalArgumentException("Legacy interaction result enum member has no record equivalent: $call")
                }
            }
            for (expression in candidates()) {
                if (skip(expression) || expression in consumers) continue
                val legacy = constant(expression) ?: continue
                producer(expression, legacy.owner, legacy.name)
            }
            return actions
        }

        /** Keep a project assertion's enum equality and diagnostic names through the target result record. */
        private fun legacyEqualityAssertion(call: MethodCallExpr, consumers: MutableSet<Expression>) {
            if (call.nameAsString != "assertEquals" || call.arguments.size != 3) return
            val expected = call.getArgument(0)
            val legacy = constant(expected) ?: return
            val actual = call.getArgument(1)
            if (legacyOwner(runCatching { actual.calculateResolvedType() }.getOrNull()) != legacy.owner) return
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return
            val method = resolved.toAst().orElse(null) as? MethodDeclaration ?: return
            if (!method.isPrivate || !method.isStatic || !method.type.isVoidType ||
                (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() } !=
                listOf("java.lang.Object", "java.lang.Object", "java.lang.String")) return
            val statement = method.body.orElse(null)?.statements?.singleOrNull() as? ExpressionStmt ?: return
            val assertion = statement.expression as? MethodCallExpr ?: return
            if (assertion.nameAsString != "assertTrue" || assertion.arguments.size != 2) return
            val comparison = assertion.getArgument(0) as? ConditionalExpr ?: return
            val (left, right, message) = method.parameters.map { it.nameAsString }
            fun nullTest(node: Expression, name: String): Boolean {
                val test = node as? BinaryExpr ?: return false
                return test.operator == BinaryExpr.Operator.EQUALS &&
                    (test.left as? NameExpr)?.nameAsString == name && test.right is NullLiteralExpr
            }
            if (!nullTest(comparison.condition, left) || !nullTest(comparison.thenExpr, right)) return
            val equals = comparison.elseExpr as? MethodCallExpr ?: return
            if (equals.nameAsString != "equals" || equals.arguments.size != 1 ||
                (equals.scope.orElse(null) as? NameExpr)?.nameAsString != left ||
                (equals.getArgument(0) as? NameExpr)?.nameAsString != right) return
            val diagnostic = assertion.getArgument(1)
            if (diagnostic.findAll(Expression::class.java).any { node ->
                    when (node) {
                        is StringLiteralExpr, is EnclosedExpr -> false
                        is BinaryExpr -> node.operator != BinaryExpr.Operator.PLUS
                        is NameExpr -> node.nameAsString !in setOf(left, right, message)
                        else -> true
                    }
                }) return

            consumers += expected
            assertionViews = true
            val support = helper()
            val enum = if (legacy.item) "LegacyItem" else "Legacy"
            val convert = if (legacy.item) "nullableItem" else "nullableOf"
            actions += {
                call.setArgument(0, StaticJavaParser.parseExpression("(java.lang.Object) $support.$enum.${legacy.name}"))
                val value = MethodCallExpr(StaticJavaParser.parseExpression(support), convert)
                    .addArgument(call.getArgument(1).clone())
                call.setArgument(1, CastExpr(StaticJavaParser.parseType("java.lang.Object"), value))
            }
        }

        private fun delegate(call: MethodCallExpr, name: String) {
            val helperType = helper()
            actions += {
                val current = call.scope.orElseThrow()
                val wrapper = MethodCallExpr(StaticJavaParser.parseExpression(helperType), name)
                check(call.replace(wrapper))
                wrapper.addArgument(current)
            }
        }

        private fun helper(): String {
            val qualified = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.world.LegacyInteractionResults"
            helper = qualified
            return qualified
        }

        private fun switchSelector(selector: Expression, entries: List<SwitchEntry>, consumers: MutableSet<Expression>) {
            val labels = entries.flatMap { it.labels }
            if (labels.none { it is NameExpr && it.nameAsString in OLD_NAMES + ITEM_NAMES ||
                    it is FieldAccessExpr && it.nameAsString in OLD_NAMES + ITEM_NAMES }) return
            // An unresolved selector keeps its legacy labels, which the target compiler rejects.
            val owner = legacyOwner(runCatching { selector.calculateResolvedType() }.getOrNull()) ?: return
            require(entries.none { it.labels.any { label -> label !is NameExpr && label !is FieldAccessExpr } }) {
                "Legacy interaction result switch needs constant labels: $selector"
            }
            val helperType = helper()
            labels.forEach { consumers += it }
            val parent = selector.parentNode.orElseThrow()
            actions += {
                val current = when (parent) {
                    is SwitchExpr -> parent.selector
                    is SwitchStmt -> parent.selector
                    else -> selector
                }
                val wrapper = MethodCallExpr(StaticJavaParser.parseExpression(helperType), if (owner == ITEM) "item" else "of")
                check(current.replace(wrapper))
                wrapper.addArgument(current)
            }
            for (label in labels.filterIsInstance<FieldAccessExpr>()) {
                require(label.nameAsString in (if (owner == ITEM) ITEM_NAMES else OLD_NAMES)) { "Unknown legacy interaction result label: $label" }
                actions += { label.replace(NameExpr(label.nameAsString)) }
            }
        }

        /** Every syntactic reference that may name a legacy constant. */
        private fun candidates(): List<Expression> {
            val staticImports = unit.imports.filter { it.isStatic && (it.nameAsString.startsWith("$OLD.") || it.nameAsString.startsWith("$ITEM.") ||
                it.isAsterisk && it.nameAsString in setOf(OLD, ITEM)) }
            val names = unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString in OLD_NAMES + ITEM_NAMES && it.scope.toString().endsWith("InteractionResult") }
            val simple = if (staticImports.isEmpty()) emptyList() else unit.findAll(NameExpr::class.java).filter { name ->
                name.nameAsString in OLD_NAMES + ITEM_NAMES && name.parentNode.orElse(null) !is SwitchEntry
            }
            return names + simple
        }

        private inner class Constant(val owner: String, val name: String) { val item get() = owner == ITEM }

        private fun constant(expression: Expression): Constant? {
            val inner = if (expression is EnclosedExpr) expression.inner else expression
            val name = when (inner) {
                is FieldAccessExpr -> inner.nameAsString
                is NameExpr -> inner.nameAsString
                else -> return null
            }
            if (name !in OLD_NAMES + ITEM_NAMES) return null
            if (inner is FieldAccessExpr && !inner.scope.toString().endsWith("InteractionResult")) return null
            if (inner is NameExpr && unit.imports.none { it.isStatic && (it.nameAsString == "$OLD.$name" || it.nameAsString == "$ITEM.$name" ||
                    it.isAsterisk && it.nameAsString in setOf(OLD, ITEM)) }) return null
            val resolved = when (inner) {
                is FieldAccessExpr -> inner.resolve()
                else -> (inner as NameExpr).resolve()
            }
            val owner = when {
                resolved.isEnumConstant -> resolved.asEnumConstant().type.describe()
                resolved.isField -> resolved.asField().declaringType().qualifiedName
                else -> return null
            }
            return if (owner == OLD && name in OLD_NAMES || owner == ITEM && name in ITEM_NAMES) Constant(owner, name) else null
        }

        private fun legacyOwner(type: ResolvedType?): String? {
            if (type == null || !type.isReferenceType) return null
            return type.asReferenceType().qualifiedName.takeIf { it == OLD || it == ITEM }
        }

        private fun legacyTyped(expression: Expression) = legacyOwner(runCatching { expression.calculateResolvedType() }.getOrNull()) != null

        private fun producer(expression: Expression, owner: String, name: String) {
            val result = resultType(expression)
            if (name == "sidedSuccess") {
                val call = expression as MethodCallExpr
                val choice = sidedChoice(expression, call.getArgument(0))
                val parent = call.parentNode.orElse(null)
                // Ternaries and enum constants are not Java statement expressions. An identity invocation also
                // keeps expression lambdas both value-compatible and void-compatible, as the original call was.
                val statement = parent is ExpressionStmt || parent is ForStmt &&
                    (parent.update.any { it === call } || parent.initialization.any { it === call })
                val statementHelper = if (statement) helper() else null
                require(!statement || call.scope.isEmpty || call.scope.orElseThrow().toString() in setOf("InteractionResult", "ItemInteractionResult", OLD, ITEM)) {
                    "Discarded interaction factory qualifier needs evaluation-preserving transport: $call"
                }
                // The flag is read from the call after earlier contracts ran.
                actions += {
                    val value = choice(call.getArgument(0))
                    expression.replace(if (statementHelper == null) value else MethodCallExpr(StaticJavaParser.parseExpression(statementHelper), "statementValue").addArgument(value))
                }
                return
            }
            val replacement = when (name) {
                "SUCCESS" -> success(expression, result, levelSource(expression)
                    ?: throw IllegalArgumentException("Interaction result side needs the interaction's level in scope: $expression"))
                "SUCCESS_NO_ITEM_USED" -> success(expression, result, levelSource(expression)
                    ?: throw IllegalArgumentException("Interaction result side needs the interaction's level in scope: $expression")) + ".withoutItem()"
                "CONSUME" -> "$result.CONSUME"
                "CONSUME_PARTIAL" -> "$result.CONSUME.withoutItem()"
                "PASS" -> "$result.PASS"
                "FAIL" -> "$result.FAIL"
                "PASS_TO_DEFAULT_BLOCK_INTERACTION" -> "$result.TRY_WITH_EMPTY_HAND"
                "SKIP_DEFAULT_BLOCK_INTERACTION" -> "$result.PASS"
                else -> throw IllegalArgumentException("Unknown legacy interaction result: $expression")
            }
            if (owner == OLD && name in setOf("CONSUME", "PASS", "FAIL")) return
            actions += { expression.replace(StaticJavaParser.parseExpression(replacement)) }
        }

        fun swingingSuccess(at: Expression): String = success(at, resultType(at), levelSource(at)
            ?: throw IllegalArgumentException("Interaction result side needs the interaction's level in scope: $at"))

        /** Legacy `flag ? SUCCESS : CONSUME`; the returned builder keeps the flag's single evaluation. */
        fun sidedChoice(at: Expression, flag: Expression): (Expression) -> Expression {
            val result = resultType(at)
            val source = levelSource(at)
            val sideFlag = (source != null && isSide(flag, source, at)) ||
                isStandaloneClientSideRead(flag) || isPureSidedSuccessWrapper(at, flag)
            val side = if (source != null && isSide(flag, source, at)) knownSide(at, source) else null
            // A swinging success still belongs to the interaction's side unless the flag is that side.
            val success = if (sideFlag) "$result.SUCCESS" else success(at, result, source
                ?: throw IllegalArgumentException("Interaction result side needs the interaction's level in scope: $at"))
            return { current ->
                when (side) {
                    Side.CLIENT -> StaticJavaParser.parseExpression<Expression>("$result.SUCCESS")
                    Side.SERVER -> StaticJavaParser.parseExpression<Expression>("$result.CONSUME")
                    null -> EnclosedExpr(ConditionalExpr(current.clone(),
                        StaticJavaParser.parseExpression(success), StaticJavaParser.parseExpression("$result.CONSUME")))
                }
            }
        }

        /** `<levelExpr>.isClientSide` or `<levelExpr>.isClientSide()` is itself the client-side flag of 1.21.1 sidedSuccess. */
        private fun isStandaloneClientSideRead(flag: Expression): Boolean {
            val inner = generateSequence(flag) { (it as? EnclosedExpr)?.inner }.last()
            return when (inner) {
                is FieldAccessExpr -> inner.nameAsString == "isClientSide" && runCatching {
                    val f = Neo2612Resolution.field(inner, types)
                    f.isField && f.asField().declaringType().qualifiedName == "net.minecraft.world.level.Level"
                }.getOrDefault(false)
                is MethodCallExpr -> inner.nameAsString == "isClientSide" && inner.arguments.isEmpty() && runCatching {
                    val levelTypes = setOf(
                        "net.minecraft.world.level.Level",
                        "net.minecraft.world.level.LevelReader",
                        "net.minecraft.world.level.LevelAccessor",
                        "net.minecraft.world.level.CommonLevelAccessor"
                    )
                    val owner = Neo2612Resolution.method(inner, types).declaringType()
                    owner.qualifiedName in levelTypes || owner.allAncestors.any { it.qualifiedName in levelTypes }
                }.getOrDefault(false)
                else -> false
            }
        }

        /** Pure delegator `static [Item]InteractionResult m(boolean p) { return [Item]InteractionResult.sidedSuccess(p); }`. */
        private fun isPureSidedSuccessWrapper(at: Expression, flag: Expression): Boolean {
            val ret = at.parentNode.orElse(null) as? ReturnStmt ?: return false
            if (ret.expression.orElse(null) !== at) return false
            val body = ret.parentNode.orElse(null) as? BlockStmt ?: return false
            if (body.statements.size != 1) return false
            val method = body.parentNode.orElse(null) as? MethodDeclaration ?: return false
            if (!method.isStatic || method.parameters.size != 1) return false
            val param = method.getParameter(0)
            val paramType = runCatching { param.type.resolve().describe() }.getOrNull()
            if (paramType != "boolean") return false
            val name = generateSequence(flag) { (it as? EnclosedExpr)?.inner }.last() as? NameExpr ?: return false
            return name.nameAsString == param.nameAsString
        }

        private fun success(expression: Expression, result: String, source: LevelSource): String = when (knownSide(expression, source)) {
            Side.CLIENT -> "$result.SUCCESS"
            Side.SERVER -> "$result.SUCCESS_SERVER"
            null -> {
                if (source is LevelSource.BlockEntitySide && capturedSides.add(source.guard)) actions += { captureBlockSide(source) }
                "(${source.clientFlag()} ? $result.SUCCESS : $result.SUCCESS_SERVER)"
            }
        }

        /** The simple target name when it is bound to the target type at this position, otherwise its qualified name. */
        private fun resultType(node: Node): String {
            val imported = unit.imports.any { !it.isStatic && (it.nameAsString == OLD || it.nameAsString == ITEM ||
                it.isAsterisk && it.nameAsString == "net.minecraft.world") } ||
                unit.packageDeclaration.map { it.nameAsString == "net.minecraft.world" }.orElse(false)
            val collision = unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == "InteractionResult" } ||
                unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == "InteractionResult" && it.nameAsString != OLD }
            if (!imported || collision) return OLD
            val scope = JavaParserFactory.getContext(node, types)
            return if (scope.solveSymbol("InteractionResult").isSolved) OLD else "InteractionResult"
        }

        private fun cauldronLambda(lambda: LambdaExpr): Parameter? {
            if (lambda.parameters.size != 6) return null
            val type = runCatching { lambda.calculateResolvedType() }.getOrNull()?.takeIf { it.isReferenceType }
                ?.asReferenceType()?.qualifiedName
            if (type != "net.minecraft.core.cauldron.CauldronInteraction") return null
            val level = lambda.getParameter(1)
            val unchanged = lambda.findAll(AssignExpr::class.java).none {
                it.target is NameExpr && (it.target as NameExpr).nameAsString == level.nameAsString
            } && lambda.findAll(UnaryExpr::class.java).none {
                it.expression is NameExpr && (it.expression as NameExpr).nameAsString == level.nameAsString
            }
            return level.takeIf { unchanged }
        }

        private fun interactionScope(node: Node): Node? {
            var current: Node? = node.parentNode.orElse(null)
            while (current != null && current !is MethodDeclaration) {
                if (current is LambdaExpr) {
                    if (cauldronLambda(current) != null) return current
                    if (!synchronous(current)) return null
                } else if (current is ObjectCreationExpr && current.anonymousClassBody.isPresent ||
                    current is LocalClassDeclarationStmt || current is ConstructorDeclaration || current is TypeDeclaration<*>) {
                    return null
                }
                current = current.parentNode.orElse(null)
            }
            return current as? MethodDeclaration
        }

        /** The unique interaction level of the enclosing method or CauldronInteraction lambda; other lambdas may run on another side. */
        private fun levelSource(node: Node): LevelSource? {
            val scope = interactionScope(node) ?: return null
            if (scope is LambdaExpr) {
                return cauldronLambda(scope)?.let { LevelSource.LevelParameter(it.nameAsString) }
            }
            val method = scope as MethodDeclaration
            fun assignable(parameter: Parameter, target: String): Boolean {
                val type = runCatching { parameter.type.resolve() }.getOrNull() ?: return false
                if (!type.isReferenceType) return false
                val reference = type.asReferenceType()
                return reference.qualifiedName == target || runCatching { reference.allAncestors.any { it.qualifiedName == target } }.getOrDefault(false)
            }
            fun unchanged(parameter: Parameter) = method.findAll(AssignExpr::class.java).none {
                it.target is NameExpr && (it.target as NameExpr).nameAsString == parameter.nameAsString
            } && method.findAll(UnaryExpr::class.java).none { it.expression is NameExpr && (it.expression as NameExpr).nameAsString == parameter.nameAsString }
            fun single(target: String): Parameter? =
                method.parameters.filter { assignable(it, target) }.singleOrNull()?.takeIf(::unchanged)
            val levels = method.parameters.filter { assignable(it, "net.minecraft.world.level.LevelReader") }
            if (levels.isNotEmpty()) return single("net.minecraft.world.level.LevelReader")?.let { LevelSource.LevelParameter(it.nameAsString) }
            single("net.minecraft.world.entity.player.Player")?.let { return LevelSource.EntityParameter(it.nameAsString) }
            val useContext = "net.minecraft.world.item.context.UseOnContext"
            single(useContext)?.let { return LevelSource.ContextParameter(it.nameAsString) }
            method.parameters.filter { assignable(it, useContext) }.singleOrNull()?.let { parameter ->
                capturedContextLevel(method, parameter, node)?.let { return it }
            }
            // A cancelled interaction event's result is consumed by the interaction on the event's own side
            // (ServerPlayerGameMode#useItemOn, MultiPlayerGameMode#performUseItemOn); PlayerInteractEvent#getLevel names it.
            single("net.neoforged.neoforge.event.entity.player.PlayerInteractEvent")?.let { return LevelSource.ContextParameter(it.nameAsString) }
            single("net.minecraft.world.entity.Entity")?.let { return LevelSource.EntityParameter(it.nameAsString) }
            if (!method.isStatic) {
                val owner = method.resolve().declaringType()
                if (owner.qualifiedName == "net.minecraft.world.entity.Entity" || owner.allAncestors.any { it.qualifiedName == "net.minecraft.world.entity.Entity" }) {
                    return LevelSource.ThisEntity
                }
                if (owner.allAncestors.any { it.qualifiedName == BLOCK_ENTITY }) return blockEntitySide(method, node)
            }
            val hasInteractionParameter = method.parameters.any { parameter ->
                assignable(parameter, "net.minecraft.world.level.LevelReader") ||
                    assignable(parameter, "net.minecraft.world.entity.player.Player") ||
                    assignable(parameter, useContext) ||
                    assignable(parameter, "net.neoforged.neoforge.event.entity.player.PlayerInteractEvent") ||
                    assignable(parameter, "net.minecraft.world.entity.Entity")
            }
            if (!hasInteractionParameter) return dominatingLocalLevel(method, node)
            return null
        }

        /**
         * A unique, effectively-final, unshadowed local LevelReader dominating [at] (for methods taking a custom event
         * or context wrapper with no direct Level/Entity/UseOnContext/PlayerInteractEvent parameter) whose non-nullness
         * is proven before [at] by a dominating dereference or null guard.
         */
        private fun dominatingLocalLevel(method: MethodDeclaration, at: Node): LevelSource.CapturedLevel? {
            val body = method.body.orElse(null) ?: return null
            val chain = mutableListOf<Pair<BlockStmt, Statement>>()
            var cursor: Node = at
            while (cursor !== body) {
                val parent = cursor.parentNode.orElse(null) ?: return null
                if (parent is LambdaExpr || parent is LocalClassDeclarationStmt ||
                    (parent is ObjectCreationExpr && parent.anonymousClassBody.isPresent)) return null
                if (parent is BlockStmt && cursor is Statement) chain += parent to cursor
                cursor = parent
            }
            if (chain.isEmpty()) return null
            val reassigned = method.findAll(AssignExpr::class.java).mapNotNull { (it.target as? NameExpr)?.nameAsString }.toSet() +
                method.findAll(UnaryExpr::class.java).mapNotNull { (it.expression as? NameExpr)?.nameAsString }.toSet()
            val paramNames = method.parameters.map { it.nameAsString }.toSet()
            val candidates = linkedSetOf<String>()
            for ((blockPos, pair) in chain.withIndex()) {
                val (block, childStmt) = pair
                val childIdx = block.statements.indexOfFirst { it === childStmt }
                if (childIdx <= 0) continue
                for (declIdx in 0 until childIdx) {
                    val expr = (block.statements[declIdx] as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: continue
                    for (local in expr.variables) {
                        val init = local.initializer.orElse(null) ?: continue
                        if (init is NullLiteralExpr) continue
                        val type = runCatching { local.type.resolve() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType() ?: continue
                        if (type.qualifiedName != "net.minecraft.world.level.LevelReader" &&
                            runCatching { type.allAncestors.none { it.qualifiedName == "net.minecraft.world.level.LevelReader" } }.getOrDefault(true)) continue
                        val name = local.nameAsString
                        if (name in reassigned || name in paramNames ||
                            method.findAll(VariableDeclarator::class.java).any { it !== local && it.nameAsString == name } ||
                            method.findAll(Parameter::class.java).any { it.nameAsString == name } ||
                            method.findAll(TypePatternExpr::class.java).any { it.nameAsString == name }) continue
                        if (init.findAll(NameExpr::class.java).any { it.nameAsString in reassigned }) continue
                        if (!nonNullProven(name, chain, blockPos, declIdx, at)) continue
                        candidates += name
                    }
                }
            }
            return candidates.singleOrNull()?.let { LevelSource.CapturedLevel(it) }
        }

        private fun nonNullProven(name: String, chain: List<Pair<BlockStmt, Statement>>, declChainIndex: Int, declStmtIndex: Int, at: Node): Boolean {
            fun isNullTest(expr: Expression, equals: Boolean): Boolean {
                val inner = if (expr is EnclosedExpr) expr.inner else expr
                if (inner !is BinaryExpr) return false
                val op = if (equals) BinaryExpr.Operator.EQUALS else BinaryExpr.Operator.NOT_EQUALS
                if (inner.operator != op) return false
                return ((inner.left as? NameExpr)?.nameAsString == name && inner.right is NullLiteralExpr) ||
                    ((inner.right as? NameExpr)?.nameAsString == name && inner.left is NullLiteralExpr)
            }
            fun dereferencesUnconditionally(expr: Expression): Boolean = when (expr) {
                is EnclosedExpr -> dereferencesUnconditionally(expr.inner)
                is CastExpr -> dereferencesUnconditionally(expr.expression)
                is UnaryExpr -> dereferencesUnconditionally(expr.expression)
                is FieldAccessExpr -> (expr.scope as? NameExpr)?.nameAsString == name || dereferencesUnconditionally(expr.scope)
                is MethodCallExpr -> (expr.scope.orElse(null) as? NameExpr)?.nameAsString == name ||
                    expr.scope.map(::dereferencesUnconditionally).orElse(false) ||
                    expr.arguments.any(::dereferencesUnconditionally)
                is BinaryExpr -> if (expr.operator in setOf(BinaryExpr.Operator.AND, BinaryExpr.Operator.OR)) {
                    dereferencesUnconditionally(expr.left)
                } else dereferencesUnconditionally(expr.left) || dereferencesUnconditionally(expr.right)
                is ConditionalExpr -> dereferencesUnconditionally(expr.condition)
                is VariableDeclarationExpr -> expr.variables.any { it.initializer.map(::dereferencesUnconditionally).orElse(false) }
                is AssignExpr -> dereferencesUnconditionally(expr.target) || dereferencesUnconditionally(expr.value)
                is ObjectCreationExpr -> expr.scope.map(::dereferencesUnconditionally).orElse(false) || expr.arguments.any(::dereferencesUnconditionally)
                else -> false
            }
            fun statementProvesNonNull(stmt: Statement): Boolean = when (stmt) {
                is ExpressionStmt -> dereferencesUnconditionally(stmt.expression)
                is IfStmt -> dereferencesUnconditionally(stmt.condition) ||
                    (stmt.elseStmt.isEmpty && exits(stmt.thenStmt) && disjuncts(stmt.condition).any { isNullTest(it, equals = true) })
                is ReturnStmt -> stmt.expression.map(::dereferencesUnconditionally).orElse(false)
                else -> false
            }
            for (pos in declChainIndex downTo 0) {
                val (block, childStmt) = chain[pos]
                val endIdx = block.statements.indexOfFirst { it === childStmt }
                val startIdx = if (pos == declChainIndex) declStmtIndex + 1 else 0
                for (i in startIdx until endIdx) {
                    if (statementProvesNonNull(block.statements[i])) return true
                }
            }
            var child: Node = at
            var parent: Node? = at.parentNode.orElse(null)
            val stopBlock = chain[declChainIndex].first
            while (parent != null && parent !== stopBlock) {
                if (parent is IfStmt && (
                        (parent.thenStmt === child && conjuncts(parent.condition).any { dereferencesUnconditionally(it) || isNullTest(it, equals = false) }) ||
                        (parent.elseStmt.map { it === child }.orElse(false) && dereferencesUnconditionally(parent.condition))
                    )) return true
                child = parent
                parent = parent.parentNode.orElse(null)
            }
            return false
        }

        /** Reuse a dominating read of this block entity's level side without a later world access or a second evaluation. */
        private fun blockEntitySide(method: MethodDeclaration, at: Node): LevelSource.BlockEntitySide? {
            val body = method.body.orElse(null) ?: return null
            val statement = generateSequence(at) { it.parentNode.orElse(null) }.firstOrNull { it.parentNode.orElse(null) === body } ?: return null
            val index = body.statements.indexOfFirst { it === statement }
            val guards = body.statements.take(index + 1).filterIsInstance<IfStmt>().mapNotNull { guard ->
                val side = leadingOperand(guard.condition)
                val level = when (side) {
                    is MethodCallExpr -> side.scope.orElse(null).takeIf { side.nameAsString == "isClientSide" && side.arguments.isEmpty() }
                    is FieldAccessExpr -> side.scope.takeIf { side.nameAsString == "isClientSide" }
                    else -> null
                }
                val declaration = runCatching {
                    when (level) {
                        is NameExpr -> level.resolve()
                        is FieldAccessExpr -> if (level.scope is ThisExpr && (level.scope as ThisExpr).typeName.isEmpty) level.resolve() else null
                        else -> null
                    }
                }.getOrNull()
                if (declaration?.isField != true || declaration.name != "level" || declaration.asField().declaringType().qualifiedName != BLOCK_ENTITY) return@mapNotNull null
                guard to side
            }
            val (guard, side) = guards.singleOrNull() ?: return null
            val suffix = body.statements.indexOfFirst { it === guard }
            val names = method.findAll(SimpleName::class.java).map { it.identifier }.toSet()
            val base = "modporterLevelIsClient$suffix"
            val name = generateSequence(base) { it + "_" }.first { it !in names }
            return LevelSource.BlockEntitySide(name, guard, side)
        }

        private tailrec fun leadingOperand(expression: Expression): Expression = when {
            expression is EnclosedExpr -> leadingOperand(expression.inner)
            expression is BinaryExpr && expression.operator in setOf(BinaryExpr.Operator.AND, BinaryExpr.Operator.OR) -> leadingOperand(expression.left)
            else -> expression
        }

        private fun captureBlockSide(source: LevelSource.BlockEntitySide) {
            val side = leadingOperand(source.guard.condition)
            val body = source.guard.parentNode.orElseThrow() as BlockStmt
            val index = body.statements.indexOfFirst { it === source.guard }
            val declaration = StaticJavaParser.parseStatement("final boolean ${source.name} = $side;")
            side.replace(NameExpr(source.name))
            body.addStatement(index, declaration)
        }

        /** A direct local capture can survive replacement of the placement context later in the method. */
        private fun capturedContextLevel(method: MethodDeclaration, context: Parameter, at: Node): LevelSource.CapturedLevel? {
            val body = method.body.orElse(null) ?: return null
            fun statementIndex(node: Node): Int {
                val statement = generateSequence(node) { it.parentNode.orElse(null) }
                    .firstOrNull { it.parentNode.orElse(null) === body } ?: return -1
                return body.statements.indexOfFirst { it === statement }
            }
            val contextName = context.nameAsString
            if (method.findAll(VariableDeclarator::class.java).any { it.nameAsString == contextName } ||
                method.findAll(Parameter::class.java).any { it !== context && it.nameAsString == contextName }) return null
            val writes = method.findAll(AssignExpr::class.java).filter {
                (it.target as? NameExpr)?.nameAsString == contextName
            }.map(::statementIndex)
            val atIndex = statementIndex(at)
            return body.statements.withIndex().mapNotNull { (index, statement) ->
                if (index >= atIndex || writes.any { it <= index }) return@mapNotNull null
                val locals = (statement as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: return@mapNotNull null
                val local = locals.variables.singleOrNull() ?: return@mapNotNull null
                val initializer = local.initializer.orElse(null) as? MethodCallExpr ?: return@mapNotNull null
                if (initializer.nameAsString != "getLevel" || initializer.arguments.isNotEmpty() ||
                    (initializer.scope.orElse(null) as? NameExpr)?.nameAsString != contextName ||
                    runCatching { Neo2612Resolution.method(initializer, types).declaringType().qualifiedName }.getOrNull() !=
                    "net.minecraft.world.item.context.UseOnContext") return@mapNotNull null
                val type = runCatching { local.type.resolve().asReferenceType() }.getOrNull() ?: return@mapNotNull null
                if (type.qualifiedName != "net.minecraft.world.level.LevelReader" &&
                    runCatching { type.allAncestors.none { it.qualifiedName == "net.minecraft.world.level.LevelReader" } }.getOrDefault(true)) return@mapNotNull null
                val name = local.nameAsString
                if (method.findAll(VariableDeclarator::class.java).any { it !== local && it.nameAsString == name } ||
                    method.findAll(Parameter::class.java).any { it.nameAsString == name } ||
                    method.findAll(TypePatternExpr::class.java).any { it.nameAsString == name } ||
                    method.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == name }) return@mapNotNull null
                LevelSource.CapturedLevel(name)
            }.singleOrNull()
        }

        /**
         * A lambda runs inside the enclosing interaction, on its thread, when it is an argument of a java.util.Optional
         * method that applies it before returning, or of a source method whose matching parameter is only applied that
         * way or invoked directly as a java.util.function interface (never stored, returned or captured).
         */
        private fun synchronous(lambda: LambdaExpr): Boolean {
            val call = lambda.parentNode.orElse(null) as? MethodCallExpr ?: return false
            val index = call.arguments.indexOfFirst { it === lambda }
            if (index < 0) return false
            val target = runCatching { call.resolve() }.getOrNull() ?: return false
            if (target.declaringType().qualifiedName == "java.util.Optional") return target.name in OPTIONAL_APPLIED
            val declaration = runCatching { target.toAst().orElse(null) }.getOrNull() as? MethodDeclaration ?: return false
            val parameter = declaration.parameters.getOrNull(index)?.takeIf { !it.isVarArgs }?.nameAsString ?: return false
            val body = declaration.body.orElse(null) ?: return false
            if (body.findAll(VariableDeclarator::class.java).any { it.nameAsString == parameter } ||
                body.findAll(LambdaExpr::class.java).any { nested -> nested.parameters.any { it.nameAsString == parameter } }) return false
            val uses = body.findAll(NameExpr::class.java).filter { it.nameAsString == parameter }
            return uses.isNotEmpty() && uses.all { use ->
                if (use.findAncestor(LambdaExpr::class.java).map { body.isAncestorOf(it) }.orElse(false)) return@all false
                val applied = use.parentNode.orElse(null) as? MethodCallExpr ?: return@all false
                val invoked = runCatching { applied.resolve() }.getOrNull() ?: return@all false
                if (applied.scope.orElse(null) === use) invoked.declaringType().qualifiedName.startsWith("java.util.function.")
                else applied.arguments.any { it === use } && invoked.declaringType().qualifiedName == "java.util.Optional" && invoked.name in OPTIONAL_APPLIED
            }
        }

        /** Whether [expression] is a level of the interaction's own side. */
        private fun isLevel(expression: Expression, source: LevelSource, scope: Node): Boolean {
            val value = if (expression is EnclosedExpr) expression.inner else expression
            when (source) {
                is LevelSource.LevelParameter -> if (value is NameExpr && value.nameAsString == source.name && !shadowed(value, source.name, scope)) return true
                is LevelSource.CapturedLevel -> if (value is NameExpr && value.nameAsString == source.name) return true
                is LevelSource.EntityParameter -> if (value is MethodCallExpr && value.nameAsString == "level" && value.arguments.isEmpty() &&
                    value.scope.orElse(null).let { it is NameExpr && it.nameAsString == source.name && !shadowed(it, source.name, scope) }) return true
                is LevelSource.ContextParameter -> if (value is MethodCallExpr && value.nameAsString == "getLevel" && value.arguments.isEmpty() &&
                    value.scope.orElse(null).let { it is NameExpr && it.nameAsString == source.name && !shadowed(it, source.name, scope) }) return true
                LevelSource.ThisEntity -> if (value is MethodCallExpr && value.nameAsString == "level" && value.arguments.isEmpty() &&
                    value.scope.map { it is ThisExpr }.orElse(true)) return true
                is LevelSource.BlockEntitySide -> return false
            }
            // An effectively final local initialized from the interaction level.
            if (value is NameExpr) {
                val declaration = scope.findAll(VariableDeclarator::class.java).filter { it.nameAsString == value.nameAsString }
                val local = declaration.singleOrNull() ?: return false
                if (local.findAncestor(LambdaExpr::class.java).map { it !== scope && scope.isAncestorOf(it) }.orElse(false)) return false
                val initializer = local.initializer.orElse(null) ?: return false
                if (scope.findAll(AssignExpr::class.java).any { it.target is NameExpr && (it.target as NameExpr).nameAsString == value.nameAsString }) return false
                val params = when (scope) {
                    is MethodDeclaration -> scope.parameters
                    is LambdaExpr -> scope.parameters
                    else -> emptyList<Parameter>()
                }
                if (params.any { it.nameAsString == value.nameAsString }) return false
                return isLevel(initializer, source, scope)
            }
            return false
        }

        private fun shadowed(name: NameExpr, identifier: String, scope: Node) =
            scope.findAll(VariableDeclarator::class.java).any { it.nameAsString == identifier } ||
                (scope is MethodDeclaration && scope.findAll(Parameter::class.java).count { it.nameAsString == identifier } > 1) ||
                (scope is LambdaExpr && scope.parameters.count { it.nameAsString == identifier } > 1) ||
                name.findAncestor(LambdaExpr::class.java).map { lambda ->
                    lambda !== scope && scope.isAncestorOf(lambda) && lambda.parameters.any { it.nameAsString == identifier }
                }.orElse(false)

        /** Whether [expression] evaluates to the interaction level's client flag. */
        private fun isSide(expression: Expression, source: LevelSource, at: Node): Boolean {
            val scope = interactionScope(at) ?: return false
            val value = if (expression is EnclosedExpr) expression.inner else expression
            if (source is LevelSource.BlockEntitySide) return value === source.original
            return when (value) {
                is MethodCallExpr -> value.nameAsString == "isClientSide" && value.arguments.isEmpty() && value.scope.map { isLevel(it, source, scope) }.orElse(false)
                is FieldAccessExpr -> value.nameAsString == "isClientSide" && isLevel(value.scope, source, scope) &&
                    value.resolve().let { it.isField && it.asField().declaringType().qualifiedName == "net.minecraft.world.level.Level" }
                else -> false
            }
        }

        /** The side implied by an enclosing branch or a preceding exiting guard on the interaction level. */
        private fun knownSide(node: Node, source: LevelSource): Side? {
            val stop = interactionScope(node)
            var child: Node = node
            var parent: Node? = node.parentNode.orElse(null)
            while (parent != null && parent !== stop && parent !is MethodDeclaration) {
                when (parent) {
                    is IfStmt -> {
                        val inThen = parent.thenStmt === child
                        val inElse = parent.elseStmt.map { it === child }.orElse(false)
                        implied(parent.condition, source, node, inThen, inElse)?.let { return it }
                    }
                    is ConditionalExpr -> {
                        implied(parent.condition, source, node, parent.thenExpr === child, parent.elseExpr === child)?.let { return it }
                    }
                    is BlockStmt -> {
                        val index = parent.statements.indexOfFirst { it === child }
                        for (previous in parent.statements.take(maxOf(index, 0))) {
                            val guard = previous as? IfStmt ?: continue
                            if (guard.elseStmt.isPresent || !exits(guard.thenStmt)) continue
                            // After `if (C) exit;`, C is false. A disjunct of C is therefore false as well.
                            disjuncts(guard.condition).forEach { term ->
                                if (isSide(term, source, node)) return Side.SERVER
                                if (term is UnaryExpr && term.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT && isSide(term.expression, source, node)) return Side.CLIENT
                            }
                        }
                    }
                }
                child = parent
                parent = parent.parentNode.orElse(null)
            }
            return null
        }

        private fun implied(condition: Expression, source: LevelSource, at: Node, inThen: Boolean, inElse: Boolean): Side? {
            if (inThen) for (term in conjuncts(condition)) {
                if (isSide(term, source, at)) return Side.CLIENT
                if (term is UnaryExpr && term.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT && isSide(term.expression, source, at)) return Side.SERVER
            }
            if (inElse) for (term in disjuncts(condition)) {
                if (isSide(term, source, at)) return Side.SERVER
                if (term is UnaryExpr && term.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT && isSide(term.expression, source, at)) return Side.CLIENT
            }
            return null
        }

        private fun conjuncts(expression: Expression): List<Expression> {
            val value = if (expression is EnclosedExpr) expression.inner else expression
            return if (value is BinaryExpr && value.operator == BinaryExpr.Operator.AND) conjuncts(value.left) + conjuncts(value.right) else listOf(value)
        }

        private fun disjuncts(expression: Expression): List<Expression> {
            val value = if (expression is EnclosedExpr) expression.inner else expression
            return if (value is BinaryExpr && value.operator == BinaryExpr.Operator.OR) disjuncts(value.left) + disjuncts(value.right) else listOf(value)
        }

        private fun exits(statement: Statement): Boolean = when (statement) {
            is ReturnStmt, is ThrowStmt -> true
            is BlockStmt -> statement.statements.lastOrNull()?.let(::exits) ?: false
            else -> false
        }
    }

    companion object {
        private const val OLD = "net.minecraft.world.InteractionResult"
        private const val ITEM = "net.minecraft.world.ItemInteractionResult"
        private const val BLOCK_ENTITY = "net.minecraft.world.level.block.entity.BlockEntity"
        private val OLD_NAMES = setOf("SUCCESS", "SUCCESS_NO_ITEM_USED", "CONSUME", "CONSUME_PARTIAL", "PASS", "FAIL")
        private val ITEM_NAMES = setOf("SUCCESS", "CONSUME", "CONSUME_PARTIAL", "PASS_TO_DEFAULT_BLOCK_INTERACTION", "SKIP_DEFAULT_BLOCK_INTERACTION", "FAIL")
        /** java.util.Optional methods that apply their function argument before they return. */
        private val OPTIONAL_APPLIED = setOf("map", "flatMap", "filter", "ifPresent", "ifPresentOrElse", "orElseGet", "or")
        private val INSTANCE_CALLS = setOf("consumesAction", "result", "shouldSwing", "indicateItemUse", "equals", "name", "ordinal", "compareTo", "describeConstable", "getDeclaringClass")
    }
}
