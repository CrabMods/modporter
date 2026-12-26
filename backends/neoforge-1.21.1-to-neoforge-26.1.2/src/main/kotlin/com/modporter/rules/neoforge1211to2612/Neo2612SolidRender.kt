package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.ReportNote

/**
 * `BlockStateBase#isSolidRender(BlockGetter, BlockPos)` became `isSolidRender()`.
 *
 * 1.21.1 (BlockBehaviour.java:628-635, sha256 410ae028d36585b6c210e853720ea3fb973154a4d7800a082d541293cf355014) returns
 * `cache.solidRender` when the state has a cache, which BlockBehaviour.java:906 set to `canOcclude &&
 * isShapeFullBlock(getOcclusionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO))`; a dynamic-shape block has no cache
 * (:487) and computes `canOcclude && isShapeFullBlock(getOcclusionShape(level, pos))` at the given level and position.
 * 26.1.2 (BlockBehaviour.java:654-656, sha256 d737175c80c05a80276f994249b7a494c129d8c2e8cbd41317a7a640e422a663) returns
 * the field `solidRender`, which initCache (:490-499) sets to `isShapeFullBlock(canOcclude ? getOcclusionShape(state) :
 * empty)`. 26.1.2 removed the level and position from the occlusion API for every block, vanilla included, so the
 * dynamic-shape difference is platform semantics (lead decision); each rewritten site gets a report note naming it.
 *
 * The field holds the initCache value only after initCache ran for the state: Blocks.<clinit> (Blocks.java:7221-7228, sha256
 * 4b26b7c9abb7bdc7510c45ccf538bba5edebc502ac5d80ae227059f63d86e5be) for vanilla blocks and NeoForgeRegistryCallbacks
 * .BlockCallbacks#onBake (:48-56, sha256 44a44896a69a06d49d784c184b042ee47b64daed15172348833113353a4c1a3f) for every
 * block added to the registry, on registry bake; before that it reads false, where 1.21.1 still computed it. So a site
 * is rewritten only where its state is read from a live level (`LevelReader#getBlockState`, directly or through an
 * unreassigned local initialized by it) and the level argument is a live level too: a level exists only once the block
 * registry is baked, and a level holds only registered states. Both arguments must be plain names (their 1.21.1
 * evaluation can neither throw nor have an effect, so dropping them is exact). Any other site fails closed.
 */
internal object Neo2612SolidRender {
    private const val STATE_BASE = "net.minecraft.world.level.block.state.BlockBehaviour.BlockStateBase"
    private const val READER = "net.minecraft.world.level.LevelReader"
    private const val BLOCK_POS = "net.minecraft.core.BlockPos"
    private val PURE_POS_METHODS = setOf("offset", "above", "below", "north", "south", "east", "west")

    fun plan(
        unit: CompilationUnit,
        types: TypeSolver,
        notes: MutableList<ReportNote>,
        file: String,
        units: List<CompilationUnit> = emptyList()
    ): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "isSolidRender" || call.arguments.size != 2) continue
            val target = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (target.declaringType().qualifiedName != STATE_BASE) continue
            val scope = call.scope.orElse(null)
            val arg0Ok = plainArg(call.getArgument(0))
            val arg1Ok = plainArg(call.getArgument(1)) || sameRepeatablePos(call.getArgument(1), scope, types)
            require(arg0Ok && arg1Ok) {
                "BlockStateBase#isSolidRender(BlockGetter, BlockPos) lost its level and position in 26.1.2; dropping an argument " +
                    "that is not a plain name could drop an effect of its 1.21.1 evaluation: $call"
            }
            val placement = scope != null && placementRead(call, scope, types, units)
            require(placement || liveLevel(call.getArgument(0), types)) {
                "BlockStateBase#isSolidRender(BlockGetter, BlockPos) became isSolidRender(), which reads the value 26.1.2 computes " +
                    "when the block registry is baked; the level argument is not a live level, so the call may run before that: $call"
            }
            require(placement || scope != null && levelState(scope, types)) {
                "BlockStateBase#isSolidRender(BlockGetter, BlockPos) became isSolidRender(), which reads the value 26.1.2 computes " +
                    "when the block registry is baked; the state is not read from a live level, so it may not be registered or baked: $call"
            }
            val line = call.begin.map { it.line }.orElse(0)
            notes += ReportNote("Block occlusion reads", "$file:$line `$call` -> `isSolidRender()`: 1.21.1 computed a dynamic-shape " +
                "block's value from getOcclusionShape at this level and position (BlockBehaviour.java:628-635); 26.1.2 uses the " +
                "level-free occlusion shape computed by initCache (BlockBehaviour.java:490-499), for vanilla blocks too (platform semantics)")
            actions += { call.arguments.clear() }
        }
        return actions
    }

    private fun plainArg(arg: Expression): Boolean =
        arg is NameExpr || arg is ThisExpr || (arg is FieldAccessExpr && arg.scope is ThisExpr)

    private fun purePosArg(arg: Expression): Boolean = when (arg) {
        is IntegerLiteralExpr, is NameExpr -> true
        is UnaryExpr -> arg.operator in setOf(UnaryExpr.Operator.MINUS, UnaryExpr.Operator.PLUS) &&
            (arg.expression is IntegerLiteralExpr || arg.expression is NameExpr)
        else -> false
    }

    private fun isPureBlockPosCall(expr: Expression, types: TypeSolver): Boolean {
        if (expr !is MethodCallExpr || expr.nameAsString !in PURE_POS_METHODS) return false
        val receiver = expr.scope.orElse(null) ?: return false
        if (!(plainArg(receiver) || isPureBlockPosCall(receiver, types))) return false
        val receiverType = runCatching { Neo2612Resolution.type(receiver, types) }.getOrNull() ?: return false
        if (!receiverType.isReferenceType || receiverType.asReferenceType().qualifiedName != BLOCK_POS) return false
        val resolved = runCatching { Neo2612Resolution.method(expr, types) }.getOrNull() ?: return false
        if (resolved.declaringType().qualifiedName != BLOCK_POS) return false
        return expr.arguments.all(::purePosArg)
    }

    private fun sameRepeatablePos(arg: Expression, scope: Expression?, types: TypeSolver): Boolean {
        if (scope !is MethodCallExpr || scope.nameAsString != "getBlockState" || scope.arguments.size != 1) return false
        return arg == scope.getArgument(0) && isPureBlockPosCall(arg, types)
    }

    /** BushBlock.canSurvive passes its LevelReader, below position and the state
     * read from that position to mayPlaceOn. The hook declares only BlockGetter.
     * A custom canSurvive must still supply a live level and an observed state. */
    private fun placementRead(
        call: MethodCallExpr,
        state: Expression,
        types: TypeSolver,
        units: List<CompilationUnit>
    ): Boolean {
        val hook = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
        if (hook.nameAsString != "mayPlaceOn" || !hook.isProtected || hook.isStatic || hook.parameters.size != 3 ||
            !hook.type.isPrimitiveType || hook.type.asString() != "boolean") return false
        val owner = hook.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        val base = owner.extendedTypes.singleOrNull() ?: return false
        if (runCatching { base.resolve().asReferenceType().qualifiedName }.getOrNull() != "net.minecraft.world.level.block.BushBlock") return false
        val expected = listOf("net.minecraft.world.level.block.state.BlockState", "net.minecraft.world.level.BlockGetter",
            "net.minecraft.core.BlockPos")
        if (runCatching { hook.parameters.map { it.type.resolve().describe() } }.getOrNull() != expected) return false
        val arguments = listOf(state, call.getArgument(0), call.getArgument(1))
        if (arguments.indices.any { (arguments[it] as? NameExpr)?.nameAsString != hook.getParameter(it).nameAsString } ||
            hook.body.orElse(null)?.statements?.singleOrNull()?.let {
                (it as? com.github.javaparser.ast.stmt.ReturnStmt)?.expression?.orElse(null)
            } !== call) return false
        if (owner.findAll(MethodReferenceExpr::class.java).any { it.identifier == "mayPlaceOn" }) return false
        val sites = owner.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "mayPlaceOn" }
        val canSurviveExpected = listOf("net.minecraft.world.level.block.state.BlockState", "net.minecraft.world.level.LevelReader",
            "net.minecraft.core.BlockPos")
        if (sites.isEmpty() && owner.getMethodsByName("canSurvive").isNotEmpty()) {
            val overridesCanSurvive = owner.getMethodsByName("canSurvive").any { m ->
                !m.isStatic && m.type.isPrimitiveType && m.type.asString() == "boolean" &&
                    runCatching { m.parameters.map { it.type.resolve().describe() } }.getOrNull() == canSurviveExpected
            }
            if (!overridesCanSurvive) return false
            val ownerQName = runCatching { owner.resolve().qualifiedName }.getOrNull() ?: return false
            fun isOwnerOrSubtype(decl: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration): Boolean =
                decl.qualifiedName == ownerQName || runCatching { decl.allAncestors.any { it.qualifiedName == ownerQName } }.getOrDefault(false)
            for (source in units) {
                if (source.findAll(MethodReferenceExpr::class.java).any { it.identifier == "mayPlaceOn" }) return false
                for (site in source.findAll(MethodCallExpr::class.java)) {
                    if (site.nameAsString != "mayPlaceOn") continue
                    val targetDecl = runCatching { Neo2612Resolution.method(site, types).declaringType() }.getOrNull() ?: return false
                    if (!isOwnerOrSubtype(targetDecl)) continue
                    val ok = site.arguments.size == 3 && site.scope.map { it is ThisExpr }.orElse(true) &&
                        site.findAncestor(MethodDeclaration::class.java).orElse(null)?.nameAsString == "canSurvive" &&
                        levelState(site.getArgument(0), types) && liveLevel(site.getArgument(1), types)
                    if (!ok) return false
                }
            }
            return true
        }
        return sites.all { site ->
            site.arguments.size == 3 && site.scope.map { it is ThisExpr }.orElse(true) &&
                site.findAncestor(MethodDeclaration::class.java).orElse(null)?.nameAsString == "canSurvive" &&
                levelState(site.getArgument(0), types) && liveLevel(site.getArgument(1), types)
        }
    }

    private fun isReader(expression: Expression, types: TypeSolver): Boolean = runCatching {
        val type = Neo2612Resolution.type(expression, types)
        type.isReferenceType && type.asReferenceType().let { it.qualifiedName == READER || it.allAncestors.any { ancestor -> ancestor.qualifiedName == READER } }
    }.getOrDefault(false)

    private fun liveLevel(argument: Expression, types: TypeSolver) =
        (argument is NameExpr || (argument is FieldAccessExpr && argument.scope is ThisExpr)) && isReader(argument, types)

    private fun levelState(expression: Expression, types: TypeSolver): Boolean = when (expression) {
        is EnclosedExpr -> levelState(expression.inner, types)
        is MethodCallExpr -> expression.nameAsString == "getBlockState" && expression.arguments.size == 1 &&
            expression.scope.map { isReader(it, types) }.orElse(false)
        is NameExpr -> {
            val declaration = runCatching { expression.resolve().toAst().orElse(null) }.getOrNull()
            val variable = when (declaration) {
                is VariableDeclarator -> declaration
                is VariableDeclarationExpr -> declaration.variables.singleOrNull { it.nameAsString == expression.nameAsString }
                else -> null
            }
            val method = expression.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
            variable != null && variable.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null) === method &&
                variable.initializer.map { levelState(it, types) }.orElse(false) && method != null &&
                method.findAll(AssignExpr::class.java).none { it.target is NameExpr && (it.target as NameExpr).nameAsString == expression.nameAsString }
        }
        else -> false
    }
}
