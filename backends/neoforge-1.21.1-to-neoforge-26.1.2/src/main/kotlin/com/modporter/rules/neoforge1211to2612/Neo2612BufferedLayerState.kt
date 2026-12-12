package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.*
import com.github.javaparser.resolution.TypeSolver

/**
 * In a 1.21.1 RenderLayer, getBuffer acquires the builder (and may end a
 * previous batch). Model.renderToBuffer writes vertices. Only endBatch
 * submits them, at which time ShaderInstance reads the global modulator.
 * A reset before that submission must not also tint the packed vertex color.
 */
internal class Neo2612BufferedLayerState(
    private val types: TypeSolver,
    private val sources: Map<String, ClassOrInterfaceDeclaration>
) {
    private val system = "com.mojang.blaze3d.systems.RenderSystem"
    private val renderType = "net.minecraft.client.renderer.RenderType"
    private fun owner(call: MethodCallExpr) = runCatching {
        Neo2612Resolution.method(call, types).declaringType().qualifiedName
    }.getOrNull()

    private fun source(call: MethodCallExpr): MethodDeclaration? =
        owner(call)?.let(sources::get)?.getMethodsByName(call.nameAsString)?.singleOrNull { it.parameters.size == call.arguments.size }

    private fun returned(body: BlockStmt?) = (body?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
    private fun fieldRead(call: MethodCallExpr): Boolean {
        val method = source(call) ?: return false
        val value = returned(method.body.orElse(null))
        return call.arguments.isEmpty() && (value is NameExpr || value is FieldAccessExpr && value.scope is ThisExpr)
    }

    private fun nativeTranslucent(call: MethodCallExpr) =
        call.nameAsString in setOf("entityTranslucent", "entityTranslucentCull") && owner(call) == renderType

    /** A project render-type factory must select a translucent pipeline on every return. */
    private fun translucent(call: MethodCallExpr): Boolean {
        if (nativeTranslucent(call)) return true
        val method = source(call)?.takeIf { it.isStatic } ?: return false
        val returns = method.findAll(ReturnStmt::class.java)
        return returns.isNotEmpty() && returns.all { statement ->
            val value = statement.expression.orElse(null) as? MethodCallExpr ?: return@all false
            if (nativeTranslucent(value)) return@all true
            if (value.nameAsString != "create" || value.arguments.size != 7) return@all false
            val composite = value.arguments.last() as? MethodCallExpr ?: return@all false
            val calls = composite.findAll(MethodCallExpr::class.java)
            fun single(name: String) = calls.singleOrNull { it.nameAsString == name }?.arguments?.singleOrNull()?.toString()
            composite.nameAsString == "createCompositeState" &&
                single("setShaderState") == "RENDERTYPE_ENTITY_TRANSLUCENT_SHADER" &&
                single("setTransparencyState") == "TRANSLUCENT_TRANSPARENCY" && calls.none { it.nameAsString == "setDepthTestState" }
        }
    }

    private fun pipeline(expression: Expression, guard: Expression?): Boolean {
        val factory = expression as? MethodCallExpr ?: return false
        if (guard == null) return translucent(factory)
        if (guard is NameExpr) {
            return runCatching { guard.resolve().isParameter && guard.resolve().type.describe() == "boolean" }.getOrDefault(false) &&
                translucent(factory)
        }
        val condition = guard as? BinaryExpr ?: return false
        if (condition.operator != BinaryExpr.Operator.EQUALS) return false
        val getter = condition.left as? MethodCallExpr ?: return false
        val variant = condition.right as? FieldAccessExpr ?: return false
        if (!fieldRead(getter) || getter.scope.orElse(null) !is NameExpr ||
            !runCatching { variant.resolve().isEnumConstant }.getOrDefault(false)) return false
        val selectorIndex = factory.arguments.indexOf(getter)
        val selection = source(factory)?.takeIf { it.isStatic } ?: return false
        if (selectorIndex < 0) return false
        val switch = selection.body.orElse(null)?.statements?.singleOrNull() as? SwitchStmt ?: return false
        if (switch.selector.toString() != selection.getParameter(selectorIndex).nameAsString) return false
        val branch = switch.entries.singleOrNull { entry -> entry.labels.any { it.toString() == variant.nameAsString } } ?: return false
        val result = (branch.statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) as? MethodCallExpr ?: return false
        return translucent(result)
    }

    private fun cpuOnly(call: MethodCallExpr): Boolean {
        if (call.nameAsString in setOf("x", "y", "z") && owner(call) in setOf("org.joml.Vector3f", "org.joml.Vector3fc")) return true
        if (call.nameAsString in setOf("fromRGB24", "toVector3f") && owner(call) == "net.minecraft.world.phys.Vec3") return true
        if (fieldRead(call)) return true
        val method = source(call) ?: return false
        return call.nameAsString == "setColor" && method.parameters.size == 3 &&
            method.body.orElse(null)?.statements?.all { statement ->
                val set = (statement as? ExpressionStmt)?.expression as? AssignExpr
                set != null && (set.target as? FieldAccessExpr)?.scope is ThisExpr && set.value is NameExpr
            } == true
    }

    private fun statement(call: MethodCallExpr) = call.parentNode.orElse(null) as? ExpressionStmt
    private fun guard(call: MethodCallExpr): IfStmt? {
        val body = statement(call)?.parentNode?.orElse(null) as? BlockStmt ?: return null
        return (body.parentNode.orElse(null) as? IfStmt)?.takeIf { it.thenStmt === body && it.elseStmt.isEmpty }
    }

    fun plan(unit: CompilationUnit, layer: ClassOrInterfaceDeclaration, actions: MutableList<() -> Unit>,
             notes: MutableList<Pair<CompilationUnit, String>>) {
        for (method in layer.methods) {
            val calls = method.findAll(MethodCallExpr::class.java)
            if (calls.none { it.nameAsString == "enableBlend" }) continue
            val flags = calls.filter { it.scope.orElse(null)?.toString() in setOf("RenderSystem", system) && owner(it) == system }
            val depth = flags.any { it.nameAsString == "enableDepthTest" }
            val names = if (depth) listOf("enableBlend", "enableDepthTest", "setShaderColor", "disableBlend", "disableDepthTest", "setShaderColor")
                        else listOf("enableBlend", "setShaderColor", "disableBlend", "setShaderColor")
            if (flags.map { it.nameAsString } != names || flags.any { statement(it) == null }) continue
            val split = flags.size / 2
            fun rgba(call: MethodCallExpr) = call.arguments.map { (it as? DoubleLiteralExpr)?.asDouble() }
            if (rgba(flags[split - 1]) != listOf(1.0, 1.0, 1.0, 0.5) || rgba(flags.last()) != List(4) { 1.0 }) continue
            val draw = calls.singleOrNull { it.nameAsString == "renderToBuffer" && it.arguments.size == 5 } ?: continue
            val drawStatement = statement(draw) ?: continue
            val block = drawStatement.parentNode.orElse(null) as? BlockStmt ?: continue
            val buffer = draw.getArgument(1) as? NameExpr ?: continue
            val local = method.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == buffer.nameAsString } ?: continue
            val acquire = local.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (acquire.nameAsString != "getBuffer" || acquire.arguments.size != 1 ||
                owner(acquire) != "net.minecraft.client.renderer.MultiBufferSource" ||
                method.findAll(NameExpr::class.java).count { it.nameAsString == buffer.nameAsString } != 1) continue
            val raw = acquire.getArgument(0)
            val render = if (raw is NameExpr) {
                val variable = method.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == raw.nameAsString } ?: continue
                if ((variable.parentNode.orElse(null) as? VariableDeclarationExpr)?.isFinal != true) continue
                variable.initializer.orElse(null) ?: continue
            } else raw
            val opening = guard(flags.first())?.takeIf { it.parentNode.orElse(null) === block }
            val closing = guard(flags.last())?.takeIf { it.parentNode.orElse(null) === block }
            if ((opening == null) != (closing == null) || opening?.condition != closing?.condition ||
                !pipeline(render, opening?.condition)) continue
            val before = flags.take(split).map { statement(it)!! }
            val after = flags.drop(split).map { statement(it)!! }
            if (opening != null && (opening.thenStmt.asBlockStmt().statements.toList() != before ||
                    closing!!.thenStmt.asBlockStmt().statements.toList() != after)) continue
            val start = block.statements.indexOfFirst { it === (opening ?: before.first()) }
            val end = block.statements.indexOfFirst { it === (closing ?: after.last()) }
            val drawIndex = block.statements.indexOfFirst { it === drawStatement }
            val acquired = block.statements.indexOfFirst { it.isAncestorOf(acquire) }
            if (acquired < 0 || start <= acquired || drawIndex <= start || end <= drawIndex) continue
            if (opening == null && block.statements.subList(start, end + 1).toList() != before + drawStatement + after) continue
            if (opening != null && block.statements.subList(start + 1, end).any { step ->
                    step !== drawStatement && (step.findAll(MethodCallExpr::class.java).any { !cpuOnly(it) } ||
                        step.findAll(ObjectCreationExpr::class.java).isNotEmpty() ||
                        step.findAll(Statement::class.java).any { it !is IfStmt && it !is BlockStmt && it !is ExpressionStmt })
                }) continue
            // The model may change the packed tint, but may not flush the buffer or read global state.
            val renderer = source(draw)
            if (renderer != null) {
                val delegate = renderer.findAll(MethodCallExpr::class.java).singleOrNull() ?: continue
                if (delegate.scope.orElse(null) !is SuperExpr || delegate.nameAsString != "renderToBuffer") continue
            } else if (owner(draw) !in setOf("net.minecraft.client.model.Model", "net.minecraft.client.model.EntityModel")) continue
            if (draw.findAll(MethodCallExpr::class.java).any {
                it !== draw && it.nameAsString !in setOf("getParentModel", "getOverlayCoords")
            }) continue
            notes += unit to ":${draw.begin.map { it.line }.orElse(0)}: deferred model emission retains `${draw.getArgument(4)}` and the " +
                "translucent pipeline. The 1.21.1 shader modulator reset precedes endBatch (MultiBufferSource.java:91-99, " +
                "RenderType.java:1143-1147, ShaderInstance.java:446). Applying it to vertex alpha again would change the layer."
            actions += {
                if (opening != null) {
                    check(opening.remove())
                    check(closing!!.remove())
                } else (before + after).forEach { if (it.parentNode.isPresent) check(it.remove()) }
            }
        }
    }
}
