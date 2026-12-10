package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/**
 * Methods that only toggle 1.21.1 global blend and cull state (lead decision 2, client round 15).
 *
 * 1.21.1 RenderSystem#enableBlend/disableBlend/enableCull/disableCull/blendFunc/blendFuncSeparate/defaultBlendFunc set
 * process-wide GL state; 26.1.2 RenderSystem has none of them (minecraft-patched-26.1.2.126 RenderSystem.java: a draw's
 * RenderPipeline carries its blend and cull). A method whose body is straight-line code made only of such toggles and of
 * operations on a fresh local PoseStack (arguments: constants, parameters, locals and proven queries) writes no vertex and
 * touches no buffer; when every blend and cull toggle is set back on its single path (alternating pairs ending in the
 * state 1.21.1 RenderStateShard clears to: blend disabled, cull enabled; RenderStateShard.java:28-90, 409-419), its only
 * lingering 1.21.1 effect is the blend function it left. Every 1.21.1 RenderStateShard transparency state either disables
 * blending or sets its own function (RenderStateShard.java:35, 44, 54, 67, 80) and clears to defaultBlendFunc, and 26.1.2
 * has no global blend state, so the body becomes empty with a platform note. The toggles also asserted the render thread
 * (1.21.1 RenderSystem.java:117-121), so every project call of such a method must sit in a client render event listener.
 * Anything else is not this shape and keeps its other contracts; a matching method called elsewhere fails closed.
 */
class Neo2612RenderStateToggles {
    companion object {
        private const val RENDER_SYSTEM = "com.mojang.blaze3d.systems.RenderSystem"
        private const val POSE_STACK = "com.mojang.blaze3d.vertex.PoseStack"
        /** Boolean global state: the call that leaves 1.21.1 RenderStateShard's cleared state, and the call that leaves it changed. */
        private val STATES = mapOf("blend" to ("disableBlend" to "enableBlend"), "cull" to ("enableCull" to "disableCull"))
        private val BLEND_FUNCTIONS = setOf("blendFunc", "blendFuncSeparate", "defaultBlendFunc")
        private val TOGGLES = STATES.values.flatMap { listOf(it.first, it.second) }.toSet() + BLEND_FUNCTIONS
        /** PoseStack members that only change the stack's own pose list (1.21.1 PoseStack.java). */
        private val POSE_OPERATIONS = setOf("pushPose", "popPose", "translate", "mulPose", "scale", "setIdentity")
        /** Client render events NeoForge 1.21.1 posts on the render thread. */
        private const val RENDER_EVENTS = "net.neoforged.neoforge.client.event.Render"
    }

    private val notes = mutableListOf<ReportNote>()
    fun notes(): List<ReportNote> = notes.toList()

    private fun location(project: Path, node: Node): String = node.findCompilationUnit().flatMap { it.storage }
        .map { runCatching { project.toAbsolutePath().normalize().relativize(it.path.toAbsolutePath().normalize()) }.getOrDefault(it.path).toString().replace('\\', '/') }
        .orElse("<source>") + node.range.map { ":${it.begin.line}" }.orElse("")

    private fun renderSystem(call: MethodCallExpr): String? =
        runCatching { call.resolve() }.getOrNull()?.takeIf { runCatching { it.declaringType().qualifiedName }.getOrNull() == RENDER_SYSTEM }?.name

    private fun key(call: MethodCallExpr): String? = runCatching {
        val resolved = call.resolve()
        "${resolved.declaringType().qualifiedName}#${resolved.name}(" + (0 until resolved.numberOfParams).joinToString(", ") { resolved.getParam(it).type.describe() } + ")"
    }.getOrNull()

    /** An argument whose evaluation writes nothing: constants, parameters, non-PoseStack locals, field reads, arithmetic, proven queries. */
    private fun pure(expression: Expression, poses: Set<String>): Boolean = when (expression) {
        is LiteralExpr -> true
        is NameExpr -> expression.nameAsString !in poses
        is FieldAccessExpr -> expression.scope.let { it is NameExpr || it is FieldAccessExpr || it is TypeExpr } && (expression.scope !is NameExpr || pure(expression.scope, poses))
        is EnclosedExpr -> pure(expression.inner, poses)
        is CastExpr -> pure(expression.expression, poses)
        is BinaryExpr -> pure(expression.left, poses) && pure(expression.right, poses)
        is UnaryExpr -> expression.operator !in Neo2612ViewportEvents.INCREMENTS && pure(expression.expression, poses)
        is ConditionalExpr -> pure(expression.condition, poses) && pure(expression.thenExpr, poses) && pure(expression.elseExpr, poses)
        is MethodCallExpr -> key(expression).let { it != null && it in Neo2612ViewportEvents.QUERY_MEMBERS } &&
            expression.scope.map { pure(it, poses) }.orElse(true) && expression.arguments.all { pure(it, poses) }
        else -> false
    }

    /** Why [method] is not a straight-line blend/cull toggle body over a fresh local PoseStack, or null with the toggles it makes. */
    private fun shape(method: MethodDeclaration, toggles: MutableList<String>): String? {
        val poses = mutableSetOf<String>()
        val sequence = linkedMapOf<String, MutableList<String>>()
        var depth = 0
        for (statement in method.body.orElseThrow().statements) {
            val expression = (statement as? ExpressionStmt)?.expression ?: return "`$statement` is not a plain statement"
            if (expression is VariableDeclarationExpr) {
                val variable = expression.variables.singleOrNull() ?: return "`$expression` declares several locals"
                val creation = variable.initializer.orElse(null) as? ObjectCreationExpr
                val type = creation?.let { runCatching { it.calculateResolvedType().describe() }.getOrNull() }
                if (type != POSE_STACK || creation.arguments.isNotEmpty() || creation.anonymousClassBody.isPresent) return "`$expression` declares a local other than a fresh PoseStack"
                poses += variable.nameAsString
                continue
            }
            val call = expression as? MethodCallExpr ?: return "`$expression` is not a call"
            val scope = call.scope.orElse(null)
            val name = renderSystem(call)
            when {
                name in BLEND_FUNCTIONS -> {
                    if (!call.arguments.all { pure(it, poses) }) return "`$call` computes its blend factors with an unproven call"
                    toggles += call.toString()
                }
                name != null -> {
                    val state = STATES.entries.firstOrNull { name == it.value.first || name == it.value.second }?.key
                        ?: return "`$call` (RenderSystem#$name) is not a blend or cull toggle"
                    sequence.getOrPut(state) { mutableListOf() } += name
                    toggles += call.toString()
                }
                scope is NameExpr && scope.nameAsString in poses -> {
                    if (call.nameAsString !in POSE_OPERATIONS) return "`$call` is not a pose operation of the local PoseStack"
                    if (call.nameAsString == "pushPose") depth++
                    if (call.nameAsString == "popPose" && --depth < 0) return "`$call` pops a pose the local PoseStack never pushed"
                    if (!call.arguments.all { pure(it, poses) }) return "`$call` passes an argument that is not a constant, parameter, local or proven query"
                }
                else -> return "`$call` is neither a RenderSystem blend or cull toggle nor an operation on a fresh local PoseStack"
            }
        }
        if (sequence.isEmpty()) return "no blend or cull toggle"
        for ((state, calls) in sequence) {
            val (cleared, changed) = STATES.getValue(state)
            val alternating = calls.withIndex().all { (index, call) -> call == if (index % 2 == 0) changed else cleared }
            if (!alternating || calls.size % 2 != 0) {
                return "its $state toggles (${calls.joinToString()}) are not set back to the 1.21.1 RenderStateShard cleared state ($cleared) on its path"
            }
        }
        return null
    }

    fun plan(project: Path, unit: CompilationUnit, units: Collection<CompilationUnit>): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            val body = method.body.orElse(null) ?: continue
            if (body.findAll(MethodCallExpr::class.java).none { it.nameAsString in TOGGLES && renderSystem(it) in TOGGLES }) continue
            val toggles = mutableListOf<String>()
            // Other shapes (draws, buffers, branches) are not a pure state toggle: their other contracts apply.
            if (shape(method, toggles) != null) continue
            val where = "`${location(project, method)}` ${method.declarationAsString}"
            val owner = method.findAncestor(TypeDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse(null)
                ?: throw IllegalArgumentException("$where toggles only 1.21.1 global blend and cull state, but its owner type has no name")
            val parameters = runCatching { method.parameters.map { it.type.resolve().describe() } }.getOrNull()
                ?: throw IllegalArgumentException("$where toggles only 1.21.1 global blend and cull state, but its parameter types do not resolve")
            for (other in units) {
                other.findAll(MethodReferenceExpr::class.java).firstOrNull { it.identifier == method.nameAsString }?.let { reference ->
                    val target = runCatching { reference.resolve() }.getOrNull()
                    if (target == null || target.declaringType().qualifiedName == owner) throw IllegalArgumentException("$where toggles only 1.21.1 " +
                        "global blend and cull state, and `${location(project, reference)}` `$reference` refers to it where its render thread caller is unproven")
                }
                for (call in other.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString != method.nameAsString || call.arguments.size != method.parameters.size) continue
                    val resolved = runCatching { call.resolve() }.getOrNull()
                    val same = resolved == null || resolved.declaringType().qualifiedName == owner &&
                        (0 until resolved.numberOfParams).map { runCatching { resolved.getParam(it).type.describe() }.getOrNull() } == parameters
                    if (!same) continue
                    val listener = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val rendering = listener != null && listener.annotations.any { it.nameAsString.substringAfterLast('.') == "SubscribeEvent" } &&
                        listener.parameters.any { parameter ->
                            runCatching { parameter.type.resolve().let { if (it.isReferenceType) it.asReferenceType().qualifiedName else null } }.getOrNull()
                                ?.startsWith(RENDER_EVENTS) == true
                        }
                    require(rendering) {
                        "$where toggles only 1.21.1 global blend and cull state (its 26.1.2 body would be empty), but `${location(project, call)}` `$call` " +
                            "calls it outside a client render event listener: 1.21.1 asserted the render thread there (RenderSystem.java:117-121), which is unproven"
                    }
                }
            }
            notes += ReportNote("Render state", "$where only toggled 1.21.1 global render state (${toggles.joinToString("; ")}) around operations on a fresh " +
                "local PoseStack and drew nothing; 26.1.2 has no global blend or cull state (a draw's RenderPipeline carries both), so its body is empty. " +
                "Every blend and cull toggle was set back on its path (1.21.1 RenderStateShard clears to blend disabled and cull enabled). Platform: the " +
                "blend function the 1.21.1 body left set lingered only for later draws that set none; every 1.21.1 RenderStateShard transparency state " +
                "disables blending or sets its own function (RenderStateShard.java:28-90), and 26.1.2 has no global blend state")
            actions += { method.setBody(BlockStmt()) }
        }
        return actions
    }
}
