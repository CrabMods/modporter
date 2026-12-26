package com.modporter.rules.forge1182to1165

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ConditionalExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.VoidType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import java.nio.file.Path

/**
 * Strictly provably-lossless, whole-project backport of Forge 1.18.2 `EntityBlock#getTicker(...)` /
 * `BlockEntityTicker<T>` to Forge 1.16.5 `ITickableTileEntity#tick()`.
 *
 * Guarantees:
 * - Only accepts unconditional or `level.isClientSide`-gated tickers targeting a project-local
 *   `BlockEntity` subclass with a verified static 4-arg or instance 0-arg/3-arg tick callback.
 * - Verifies cross-file project consistency (rejects conflicting tickers for the same `BlockEntity`).
 * - Strictly fails closed (`[NON_LOSSLESS_FEATURE]`) on state-dependent tickers, external/unknown
 *   `BlockEntity` classes, stored/passed `BlockEntityTicker` values, or any unrewritten reference.
 */
internal object Forge1182BlockEntityTickerBackport {
    const val RULE_BLOCK_ENTITY_TICKER = "forge1182-1165.api.block-entity-ticker-backport"

    private const val TICKER_FQN = "net.minecraft.world.level.block.entity.BlockEntityTicker"
    private const val ENTITY_BLOCK_FQN = "net.minecraft.world.level.block.EntityBlock"
    private const val BASE_ENTITY_BLOCK_FQN = "net.minecraft.world.level.block.BaseEntityBlock"
    private const val BLOCK_ENTITY_FQN = "net.minecraft.world.level.block.entity.BlockEntity"
    private const val ITICKABLE_1165_FQN = "net.minecraft.tileentity.ITickableTileEntity"

    internal sealed class TickCallback {
        abstract val beFqn: String

        data class Static4(
            override val beFqn: String,
            val simpleClassName: String,
            val methodName: String,
        ) : TickCallback()

        data class Instance0(
            override val beFqn: String,
            val methodName: String,
        ) : TickCallback()

        data class Instance3(
            override val beFqn: String,
            val methodName: String,
        ) : TickCallback()
    }

    internal data class PlannedBeTick(
        val beFqn: String,
        val serverCb: TickCallback?,
        val clientCb: TickCallback?,
        val alreadyHasPublicZeroArgTick: Boolean,
    )

    internal data class ProjectTickerPlan(
        val removableGetTickers: Set<MethodDeclaration>,
        val beTickPlans: Map<String, PlannedBeTick>,
        val fileErrors: Map<Path, List<String>>,
    ) {
        companion object {
            val EMPTY = ProjectTickerPlan(emptySet(), emptyMap(), emptyMap())
        }
    }

    fun planProjectTickers(
        parsedFiles: List<Triple<Path, Path, CompilationUnit>>,
        targetIndex: Forge1182BackportSdkIndex,
        ancestorsOf: (String) -> List<String>,
        typeFqn: (CompilationUnit, ClassOrInterfaceDeclaration) -> String,
        resolveTypeFqnInCu: (CompilationUnit, ClassOrInterfaceType?) -> String?,
    ): ProjectTickerPlan {
        val targetReady = targetIndex.has(ITICKABLE_1165_FQN) &&
            targetIndex.findMethodByArity(ITICKABLE_1165_FQN, "tick", 0).isNotEmpty() &&
            targetIndex.findField("net.minecraft.tileentity.TileEntity", "world") != null &&
            targetIndex.findField("net.minecraft.tileentity.TileEntity", "pos") != null &&
            targetIndex.findMethodByArity("net.minecraft.tileentity.TileEntity", "getBlockState", 0).isNotEmpty()

        // Index all project-declared BlockEntity subclasses
        val projectBlockEntities = LinkedHashMap<String, ClassOrInterfaceDeclaration>()
        for ((_, _, cu) in parsedFiles) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val fqn = typeFqn(cu, cls)
                if (BLOCK_ENTITY_FQN in ancestorsOf(fqn)) {
                    projectBlockEntities[fqn] = cls
                }
            }
        }

        val removableGetTickers = LinkedHashSet<MethodDeclaration>()
        val beTickPlans = LinkedHashMap<String, PlannedBeTick>()
        val fileErrors = LinkedHashMap<Path, MutableList<String>>()

        fun addErr(rel: Path, msg: String) {
            fileErrors.getOrPut(rel) { mutableListOf() } += msg
        }

        for ((_, rel, cu) in parsedFiles) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val clsFqn = typeFqn(cu, cls)
                val ancs = ancestorsOf(clsFqn)
                val isEntityBlock = ENTITY_BLOCK_FQN in ancs || BASE_ENTITY_BLOCK_FQN in ancs
                if (!isEntityBlock) continue

                // Infer default BE class from this Block's `newBlockEntity(pos, state)` if unique
                val blockNewBeFqn: String? = cls.methods
                    .filter { it.nameAsString == "newBlockEntity" && it.parameters.size == 2 }
                    .flatMap { it.findAll(ObjectCreationExpr::class.java) }
                    .mapNotNull { resolveTypeFqnInCu(cu, it.type) }
                    .filter { it in projectBlockEntities }
                    .distinct()
                    .singleOrNull()

                for (md in cls.methods) {
                    if (md.nameAsString != "getTicker" || md.parameters.size != 3) continue
                    val retSimple = md.typeAsString.substringBefore('<').substringAfterLast('.')
                    if (retSimple != "BlockEntityTicker") continue
                    val line = md.begin.map { it.line }.orElse(1)

                    if (!targetReady) {
                        addErr(rel, "$rel:$line: [MISSING_TARGET_SDK] BlockEntityTicker backport requires 1.16.5 ITickableTileEntity and TileEntity fields")
                        continue
                    }

                    val body = md.body.orElse(null)
                    if (body == null) {
                        addErr(rel, "$rel:$line: [NON_LOSSLESS_FEATURE] abstract/empty getTicker has no lossless 1.16.5 ITickableTileEntity equivalent")
                        continue
                    }

                    val levelParam = md.parameters[0].nameAsString
                    val stateParam = md.parameters[1].nameAsString
                    val typeParam = md.parameters[2].nameAsString

                    // Fail closed if ticker logic inspects BlockState (cannot be represented as static ITickableTileEntity)
                    if (body.findAll(NameExpr::class.java).any { it.nameAsString == stateParam }) {
                        addErr(rel, "$rel:$line: [NON_LOSSLESS_FEATURE] state-dependent BlockEntityTicker in getTicker cannot be losslessly backported to 1.16.5 ITickableTileEntity")
                        continue
                    }

                    val branches = extractSideBranches(body, levelParam, typeParam)
                    if (branches == null) {
                        addErr(rel, "$rel:$line: [NON_LOSSLESS_FEATURE] complex BlockEntityTicker getTicker body cannot be losslessly backported to 1.16.5 ITickableTileEntity")
                        continue
                    }

                    val (clientExpr, serverExpr) = branches
                    val clientCb = if (clientExpr == null || clientExpr is NullLiteralExpr) {
                        null
                    } else {
                        extractCallback(clientExpr, typeParam, cu, blockNewBeFqn, projectBlockEntities, resolveTypeFqnInCu)
                    }
                    if (clientExpr != null && clientExpr !is NullLiteralExpr && clientCb == null) {
                        addErr(rel, "$rel:$line: [NON_LOSSLESS_FEATURE] unsupported client BlockEntityTicker expression '$clientExpr' cannot be losslessly backported to 1.16.5 ITickableTileEntity")
                        continue
                    }

                    val serverCb = if (serverExpr == null || serverExpr is NullLiteralExpr) {
                        null
                    } else {
                        extractCallback(serverExpr, typeParam, cu, blockNewBeFqn, projectBlockEntities, resolveTypeFqnInCu)
                    }
                    if (serverExpr != null && serverExpr !is NullLiteralExpr && serverCb == null) {
                        addErr(rel, "$rel:$line: [NON_LOSSLESS_FEATURE] unsupported server BlockEntityTicker expression '$serverExpr' cannot be losslessly backported to 1.16.5 ITickableTileEntity")
                        continue
                    }

                    if (clientCb == null && serverCb == null) {
                        // Trivial `return null;` getTicker -> cleanly removable
                        removableGetTickers += md
                        continue
                    }

                    val targetBeFqn = when {
                        clientCb != null && serverCb != null -> {
                            if (clientCb.beFqn != serverCb.beFqn) {
                                addErr(rel, "$rel:$line: [NON_LOSSLESS_FEATURE] getTicker targets conflicting BlockEntity classes '${clientCb.beFqn}' and '${serverCb.beFqn}'")
                                continue
                            }
                            serverCb.beFqn
                        }
                        serverCb != null -> serverCb.beFqn
                        else -> clientCb!!.beFqn
                    }

                    val beCls = projectBlockEntities[targetBeFqn]
                    if (beCls == null) {
                        addErr(rel, "$rel:$line: [NON_LOSSLESS_FEATURE] BlockEntityTicker target '$targetBeFqn' is not a project-local BlockEntity class")
                        continue
                    }

                    // Check existing 0-arg tick() method conflict on the BlockEntity class
                    val existingTick0 = beCls.methods.firstOrNull { it.nameAsString == "tick" && it.parameters.isEmpty() }
                    val alreadySatisfied = existingTick0 != null &&
                        existingTick0.isPublic && !existingTick0.isStatic &&
                        clientCb == serverCb &&
                        serverCb is TickCallback.Instance0 &&
                        serverCb.methodName == "tick"
                    if (existingTick0 != null && !alreadySatisfied) {
                        addErr(rel, "$rel:$line: [NON_LOSSLESS_FEATURE] BlockEntity '$targetBeFqn' already declares a 0-arg tick() method incompatible with ITickableTileEntity backport")
                        continue
                    }

                    val planned = PlannedBeTick(
                        beFqn = targetBeFqn,
                        serverCb = serverCb,
                        clientCb = clientCb,
                        alreadyHasPublicZeroArgTick = alreadySatisfied,
                    )
                    val prev = beTickPlans[targetBeFqn]
                    if (prev != null && prev != planned) {
                        addErr(rel, "$rel:$line: [NON_LOSSLESS_FEATURE] conflicting BlockEntityTicker policies registered for '$targetBeFqn' across multiple blocks")
                        continue
                    }
                    beTickPlans[targetBeFqn] = planned
                    removableGetTickers += md
                }
            }
        }

        // Cross-check: fail closed if another EntityBlock instantiates a ticked BlockEntity WITHOUT any getTicker
        if (beTickPlans.isNotEmpty()) {
            for ((_, rel, cu) in parsedFiles) {
                for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val clsFqn = typeFqn(cu, cls)
                    val ancs = ancestorsOf(clsFqn)
                    if (ENTITY_BLOCK_FQN !in ancs && BASE_ENTITY_BLOCK_FQN !in ancs) continue
                    val hasAnyGetTicker = cls.methods.any { it.nameAsString == "getTicker" && it.parameters.size == 3 }
                    if (hasAnyGetTicker) continue
                    for (md in cls.methods) {
                        if (md.nameAsString != "newBlockEntity" || md.parameters.size != 2) continue
                        for (oce in md.findAll(ObjectCreationExpr::class.java)) {
                            val createdFqn = resolveTypeFqnInCu(cu, oce.type) ?: continue
                            if (createdFqn in beTickPlans) {
                                val line = oce.begin.map { it.line }.orElse(1)
                                addErr(rel, "$rel:$line: [NON_LOSSLESS_FEATURE] Block '$clsFqn' creates '$createdFqn' without ticking, conflicting with ITickableTileEntity backport")
                            }
                        }
                    }
                }
            }
        }

        return ProjectTickerPlan(removableGetTickers, beTickPlans, fileErrors)
    }

    /**
     * Phase 2b (pre-import): removes verified `getTicker(...)` methods, cleans `BlockEntityTicker` import
     * when cleanly consumed, and fails closed on ANY remaining unrewritten `BlockEntityTicker` reference.
     */
    fun rewriteBlockFile(
        cu: CompilationUnit,
        rel: Path,
        plan: ProjectTickerPlan,
        simpleToOldFqn: Map<String, String>,
        changes: MutableList<Change>,
        errors: MutableList<String>,
    ) {
        val preErrors = plan.fileErrors[rel].orEmpty()
        errors += preErrors

        var removedAny = false
        for (md in cu.findAll(MethodDeclaration::class.java).toList()) {
            if (md in plan.removableGetTickers) {
                val line = md.begin.map { it.line }.orElse(1)
                md.remove()
                removedAny = true
                changes += Change(
                    rel,
                    line,
                    "Backport EntityBlock#getTicker(...) to 1.16.5 ITickableTileEntity#tick() on target BlockEntity",
                    "getTicker(...)",
                    "ITickableTileEntity#tick()",
                    Confidence.HIGH,
                    RULE_BLOCK_ENTITY_TICKER,
                )
            }
        }

        val hasTickerImport = simpleToOldFqn["BlockEntityTicker"] == TICKER_FQN ||
            cu.imports.any { !it.isAsterisk && it.nameAsString == TICKER_FQN }
        val mentionsTickerType = cu.findAll(ClassOrInterfaceType::class.java).any { cit ->
            val full = cit.toString().substringBefore('<')
            full == TICKER_FQN || (cit.nameAsString == "BlockEntityTicker" && hasTickerImport)
        } || cu.findAll(NameExpr::class.java).any { ne ->
            ne.nameAsString == "BlockEntityTicker" && hasTickerImport
        }

        if (preErrors.isNotEmpty()) return

        if (mentionsTickerType) {
            errors += "$rel:1: [NON_LOSSLESS_FEATURE] unsupported 1.17/1.18 API '$TICKER_FQN': remaining BlockEntityTicker usage has no lossless 1.16.5 ITickableTileEntity equivalent"
            return
        }

        if (hasTickerImport) {
            if (!removedAny) {
                errors += "$rel:1: [NON_LOSSLESS_FEATURE] unsupported 1.17/1.18 API '$TICKER_FQN': 1.18.2 BlockEntityTicker functional ticker API has no drop-in 1.16.5 equivalent (ITickableTileEntity uses no-arg tick())"
                return
            }
            for (imp in cu.imports.toList()) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == TICKER_FQN) {
                    imp.remove()
                }
            }
        }
    }

    /**
     * Post-rename phase: injects `implements ITickableTileEntity` and `@Override public void tick()`
     * onto target `BlockEntity` subclasses using verified 1.16.5 `TileEntity` fields (`this.world`, `this.pos`, `this.getBlockState()`).
     */
    fun applyBlockEntityTicks(
        cu: CompilationUnit,
        rel: Path,
        plan: ProjectTickerPlan,
        typeFqn: (CompilationUnit, ClassOrInterfaceDeclaration) -> String,
        changes: MutableList<Change>,
    ) {
        if (plan.beTickPlans.isEmpty()) return
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val fqn = typeFqn(cu, cls)
            val tickPlan = plan.beTickPlans[fqn] ?: continue
            val line = cls.begin.map { it.line }.orElse(1)

            if (cls.implementedTypes.none { it.nameAsString == "ITickableTileEntity" }) {
                cls.addImplementedType("ITickableTileEntity")
            }
            if (cu.imports.none { !it.isAsterisk && !it.isStatic && it.nameAsString == ITICKABLE_1165_FQN }) {
                cu.addImport(ITICKABLE_1165_FQN)
            }

            if (!tickPlan.alreadyHasPublicZeroArgTick) {
                val tickMethod = MethodDeclaration()
                tickMethod.addAnnotation("Override")
                tickMethod.modifiers = NodeList(Modifier.publicModifier())
                tickMethod.type = VoidType()
                tickMethod.setName("tick")
                val body = BlockStmt()
                body.addStatement(StaticJavaParser.parseStatement("if (this.world == null) return;"))

                val serverCb = tickPlan.serverCb
                val clientCb = tickPlan.clientCb
                when {
                    serverCb != null && clientCb != null && serverCb == clientCb -> {
                        body.addStatement(StaticJavaParser.parseStatement(renderInvocation(serverCb)))
                    }
                    serverCb != null && clientCb == null -> {
                        body.addStatement(StaticJavaParser.parseStatement("if (this.world.isRemote) return;"))
                        body.addStatement(StaticJavaParser.parseStatement(renderInvocation(serverCb)))
                    }
                    serverCb == null && clientCb != null -> {
                        body.addStatement(StaticJavaParser.parseStatement("if (!this.world.isRemote) return;"))
                        body.addStatement(StaticJavaParser.parseStatement(renderInvocation(clientCb)))
                    }
                    serverCb != null && clientCb != null -> {
                        body.addStatement(
                            StaticJavaParser.parseStatement(
                                "if (this.world.isRemote) { ${renderInvocation(clientCb)} } else { ${renderInvocation(serverCb)} }",
                            ),
                        )
                    }
                }
                tickMethod.setBody(body)
                cls.addMember(tickMethod)
            }

            changes += Change(
                rel,
                line,
                "Implement 1.16.5 ITickableTileEntity#tick() on ${cls.nameAsString} for backported BlockEntityTicker",
                cls.nameAsString,
                "${cls.nameAsString} implements ITickableTileEntity",
                Confidence.HIGH,
                RULE_BLOCK_ENTITY_TICKER,
            )
        }
    }

    private fun renderInvocation(cb: TickCallback): String = when (cb) {
        is TickCallback.Static4 -> "${cb.simpleClassName}.${cb.methodName}(this.world, this.pos, this.getBlockState(), this);"
        is TickCallback.Instance0 -> "this.${cb.methodName}();"
        is TickCallback.Instance3 -> "this.${cb.methodName}(this.world, this.pos, this.getBlockState());"
    }

    private fun unwrapParensAndCast(expr: Expression): Expression {
        var cur = expr
        while (true) {
            cur = when (cur) {
                is EnclosedExpr -> cur.inner
                is CastExpr -> cur.expression
                else -> return cur
            }
        }
    }

    private fun isClientSideCheck(expr: Expression, levelParam: String): Boolean {
        val e = unwrapParensAndCast(expr)
        if (e is FieldAccessExpr && e.nameAsString == "isClientSide" && e.scope.toString() == levelParam) return true
        if (e is MethodCallExpr && e.nameAsString == "isClientSide" && e.arguments.isEmpty() && e.scope.map { it.toString() == levelParam }.orElse(false)) return true
        return false
    }

    private fun isNotClientSideCheck(expr: Expression, levelParam: String): Boolean {
        val e = unwrapParensAndCast(expr)
        return e is UnaryExpr && e.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT && isClientSideCheck(e.expression, levelParam)
    }

    /** Returns (clientExpr, serverExpr) or null if the body shape is not provably lossless. */
    private fun extractSideBranches(body: BlockStmt, levelParam: String, typeParam: String): Pair<Expression?, Expression?>? {
        val stmts = body.statements
        if (stmts.size == 1 && stmts[0] is ReturnStmt) {
            val retExpr = (stmts[0] as ReturnStmt).expression.orElse(null)?.let(::unwrapParensAndCast) ?: return null
            if (retExpr is ConditionalExpr) {
                val cond = retExpr.condition
                if (isClientSideCheck(cond, levelParam)) return retExpr.thenExpr to retExpr.elseExpr
                if (isNotClientSideCheck(cond, levelParam)) return retExpr.elseExpr to retExpr.thenExpr
            }
            return retExpr to retExpr
        }
        if (stmts.size == 2 && stmts[0] is IfStmt && stmts[1] is ReturnStmt) {
            val ifStmt = stmts[0] as IfStmt
            val secondRet = (stmts[1] as ReturnStmt).expression.orElse(null)?.let(::unwrapParensAndCast) ?: return null
            if (ifStmt.elseStmt.isPresent) return null
            val firstRet = extractSingleReturnExpr(ifStmt.thenStmt) ?: return null
            if (isClientSideCheck(ifStmt.condition, levelParam)) return firstRet to secondRet
            if (isNotClientSideCheck(ifStmt.condition, levelParam)) return secondRet to firstRet
            // Guard `if (type != MY_TYPE) return null; return ...;`
            val cond = unwrapParensAndCast(ifStmt.condition)
            if (cond is BinaryExpr && cond.operator == BinaryExpr.Operator.NOT_EQUALS &&
                (cond.left.toString() == typeParam || cond.right.toString() == typeParam) &&
                firstRet is NullLiteralExpr
            ) {
                if (secondRet is ConditionalExpr) {
                    if (isClientSideCheck(secondRet.condition, levelParam)) return secondRet.thenExpr to secondRet.elseExpr
                    if (isNotClientSideCheck(secondRet.condition, levelParam)) return secondRet.elseExpr to secondRet.thenExpr
                }
                return secondRet to secondRet
            }
        }
        return null
    }

    private fun extractSingleReturnExpr(stmt: com.github.javaparser.ast.stmt.Statement): Expression? = when (stmt) {
        is ReturnStmt -> stmt.expression.orElse(null)?.let(::unwrapParensAndCast)
        is BlockStmt -> if (stmt.statements.size == 1 && stmt.statements[0] is ReturnStmt) {
            (stmt.statements[0] as ReturnStmt).expression.orElse(null)?.let(::unwrapParensAndCast)
        } else {
            null
        }
        else -> null
    }

    private fun extractCallback(
        rawExpr: Expression,
        typeParam: String,
        cu: CompilationUnit,
        blockNewBeFqn: String?,
        projectBlockEntities: Map<String, ClassOrInterfaceDeclaration>,
        resolveTypeFqnInCu: (CompilationUnit, ClassOrInterfaceType?) -> String?,
    ): TickCallback? {
        var expr = unwrapParensAndCast(rawExpr)

        // Unwrap `createTickerHelper(type, expectedType, cb)`
        if (expr is MethodCallExpr && expr.nameAsString == "createTickerHelper" && expr.arguments.size == 3) {
            if (expr.arguments[0].toString() != typeParam) return null
            expr = unwrapParensAndCast(expr.arguments[2])
        } else if (expr is ConditionalExpr) {
            val cond = unwrapParensAndCast(expr.condition)
            if (cond is BinaryExpr && cond.operator == BinaryExpr.Operator.EQUALS &&
                (cond.left.toString() == typeParam || cond.right.toString() == typeParam) &&
                unwrapParensAndCast(expr.elseExpr) is NullLiteralExpr
            ) {
                expr = unwrapParensAndCast(expr.thenExpr)
            } else if (cond is BinaryExpr && cond.operator == BinaryExpr.Operator.NOT_EQUALS &&
                (cond.left.toString() == typeParam || cond.right.toString() == typeParam) &&
                unwrapParensAndCast(expr.thenExpr) is NullLiteralExpr
            ) {
                expr = unwrapParensAndCast(expr.elseExpr)
            } else {
                return null
            }
        }

        // Form A: Static method reference `MyBE::tick`
        if (expr is MethodReferenceExpr) {
            val scopeType = when (val s = expr.scope) {
                is TypeExpr -> s.type as? ClassOrInterfaceType
                is NameExpr -> ClassOrInterfaceType(null, s.nameAsString)
                else -> null
            } ?: return null
            val beFqn = resolveTypeFqnInCu(cu, scopeType) ?: return null
            val beCls = projectBlockEntities[beFqn] ?: return null
            val methodName = expr.identifier
            val hasStatic4 = beCls.methods.any { it.nameAsString == methodName && it.isStatic && it.parameters.size == 4 }
            if (!hasStatic4) return null
            return TickCallback.Static4(beFqn, beCls.nameAsString, methodName)
        }

        // Form B: 4-parameter lambda `(lvl, pos, st, be) -> ...` (direct call or `if (be instanceof TargetBE [v]) ...`)
        if (expr is LambdaExpr && expr.parameters.size == 4) {
            val p0 = expr.parameters[0].nameAsString
            val p1 = expr.parameters[1].nameAsString
            val p2 = expr.parameters[2].nameAsString
            val p3 = expr.parameters[3].nameAsString
            val topStmt = when (val body = expr.body) {
                is ExpressionStmt -> body
                is BlockStmt -> body.statements.singleOrNull()
                else -> null
            } ?: return null

            var guardedType: ClassOrInterfaceType? = null
            var boundBeName = p3
            val call: MethodCallExpr = when (topStmt) {
                is ExpressionStmt -> topStmt.expression as? MethodCallExpr
                is IfStmt -> {
                    if (topStmt.elseStmt.isPresent) return null
                    val ioe = unwrapParensAndCast(topStmt.condition) as? InstanceOfExpr ?: return null
                    if (unwrapParensAndCast(ioe.expression).toString() != p3) return null
                    val pat = ioe.pattern.orElse(null) as? TypePatternExpr
                    guardedType = (pat?.type ?: ioe.type) as? ClassOrInterfaceType ?: return null
                    boundBeName = pat?.nameAsString ?: p3
                    when (val thenS = topStmt.thenStmt) {
                        is ExpressionStmt -> thenS.expression as? MethodCallExpr
                        is BlockStmt -> (thenS.statements.singleOrNull() as? ExpressionStmt)?.expression as? MethodCallExpr
                        else -> null
                    }
                }
                else -> null
            } ?: return null

            val guardedFqn = guardedType?.let { resolveTypeFqnInCu(cu, it) }
            if (guardedType != null && guardedFqn == null) return null

            val scope = call.scope.orElse(null) ?: return null
            val unwrappedScope = unwrapParensAndCast(scope)

            // Static 4-arg call `MyBE.tick(lvl, pos, st, be)`
            if (call.arguments.size == 4 &&
                call.arguments[0].toString() == p0 &&
                call.arguments[1].toString() == p1 &&
                call.arguments[2].toString() == p2 &&
                unwrapParensAndCast(call.arguments[3]).toString() == boundBeName
            ) {
                val scopeType = when (unwrappedScope) {
                    is NameExpr -> ClassOrInterfaceType(null, unwrappedScope.nameAsString)
                    else -> null
                } ?: return null
                val beFqn = resolveTypeFqnInCu(cu, scopeType) ?: return null
                if (guardedFqn != null && guardedFqn != beFqn) return null
                val beCls = projectBlockEntities[beFqn] ?: return null
                val hasStatic4 = beCls.methods.any { it.nameAsString == call.nameAsString && it.isStatic && it.parameters.size == 4 }
                if (!hasStatic4) return null
                return TickCallback.Static4(beFqn, beCls.nameAsString, call.nameAsString)
            }

            // Instance call on `be`, `((MyBE) be)`, or pattern-bound `v`
            if (unwrappedScope.toString() == boundBeName) {
                val explicitCastType = (scope as? EnclosedExpr)?.inner?.let { (it as? CastExpr)?.type as? ClassOrInterfaceType }
                    ?: (scope as? CastExpr)?.type as? ClassOrInterfaceType
                val explicitCastFqn = explicitCastType?.let { resolveTypeFqnInCu(cu, it) }
                if (explicitCastType != null && explicitCastFqn == null) return null
                if (explicitCastFqn != null && guardedFqn != null && explicitCastFqn != guardedFqn) return null
                val explicitParamType = expr.parameters[3].type as? ClassOrInterfaceType
                val beFqn = explicitCastFqn
                    ?: guardedFqn
                    ?: explicitParamType?.let { resolveTypeFqnInCu(cu, it) }
                    ?: blockNewBeFqn
                    ?: return null
                val beCls = projectBlockEntities[beFqn] ?: return null
                if (call.arguments.isEmpty() && beCls.methods.any { it.nameAsString == call.nameAsString && !it.isStatic && it.parameters.isEmpty() }) {
                    return TickCallback.Instance0(beFqn, call.nameAsString)
                }
                if (call.arguments.size == 3 &&
                    call.arguments[0].toString() == p0 &&
                    call.arguments[1].toString() == p1 &&
                    call.arguments[2].toString() == p2 &&
                    beCls.methods.any { it.nameAsString == call.nameAsString && !it.isStatic && it.parameters.size == 3 }
                ) {
                    return TickCallback.Instance3(beFqn, call.nameAsString)
                }
            }
        }

        return null
    }
}
