package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.Statement

/** Fully bound immediate GUI operations whose target is an extractor command. */
internal object Neo2612GuiPrimitives {
    private const val GRAPHICS = "net.minecraft.client.gui.GuiGraphics"
    private const val RENDER = "com.mojang.blaze3d.systems.RenderSystem"
    private const val GAME = "net.minecraft.client.renderer.GameRenderer"
    private const val VERTEX = "com.mojang.blaze3d.vertex."
    private const val TESSELATOR = VERTEX + "Tesselator"
    private fun owner(call: MethodCallExpr) = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
    private fun statement(call: MethodCallExpr) = (call.parentNode.orElse(null) as? ExpressionStmt)?.takeIf { it.expression === call }
    private fun call(stmt: Statement?) = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr
    private fun method(call: MethodCallExpr) = call.findAncestor(MethodDeclaration::class.java).orElse(null)
    private fun graphics(method: MethodDeclaration) = method.parameters.singleOrNull {
        it.type.asString().substringAfterLast('.') == "GuiGraphics" && runCatching { it.type.resolve().describe() }.getOrNull() == GRAPHICS
    }?.nameAsString
    private fun simple(expr: Expression): Expression = if (expr is EnclosedExpr) simple(expr.inner) else expr
    private fun matchesShader(call: MethodCallExpr?, name: String): Boolean {
        if (call == null || call.nameAsString != "setShader" || owner(call) != RENDER) return false
        val ref = call.arguments.singleOrNull() as? MethodReferenceExpr ?: return false
        return ref.identifier == name && runCatching { ref.resolve().declaringType().qualifiedName }.getOrNull() == GAME
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (unit.imports.none { it.nameAsString == RENDER || it.nameAsString == "com.mojang.blaze3d.systems" }) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        val calls = unit.findAll(MethodCallExpr::class.java)
        for (candidate in calls) when (candidate.nameAsString) {
            "enableScissor" -> scissor(candidate)?.let { actions += it }
            "drawWithShader" -> quads(unit, calls, candidate)?.let { actions += it }
            "setShaderTexture" -> texturedBlit(candidate)?.let { actions += it }
        }
        return actions
    }

    /** Invert the source's GUI-to-window scale and bottom-left Y conversion.
     * Never reinterpret arbitrary window coordinates as GUI coordinates. */
    private fun scissor(start: MethodCallExpr): (() -> Unit)? {
        if (start.arguments.size != 4 || owner(start) != RENDER) return null
        val parent = method(start) ?: return null
        val gui = graphics(parent) ?: return null
        val block = parent.body.orElse(null) ?: return null
        val at = block.statements.indexOfFirst { it === statement(start) }
        if (at <= 0) return null
        val end = call(block.statements.last()) ?: return null
        if (end.nameAsString != "disableScissor" || end.arguments.isNotEmpty() || owner(end) != RENDER ||
            block.findAll(MethodCallExpr::class.java).count { it.nameAsString in setOf("enableScissor","disableScissor") } != 2) return null
        val scale = ((block.statements[at - 1] as? ExpressionStmt)?.expression as? VariableDeclarationExpr)?.variables?.singleOrNull() ?: return null
        val value = scale.initializer.orElse(null) as? MethodCallExpr ?: return null
        if (value.nameAsString != "getGuiScale" || owner(value) != "com.mojang.blaze3d.platform.Window") return null
        fun scaled(arg: Expression): Expression? {
            val cast = arg as? CastExpr ?: return null
            if (cast.type.asString() != "int") return null
            val product = simple(cast.expression) as? BinaryExpr ?: return null
            if (product.operator != BinaryExpr.Operator.MULTIPLY || product.left.toString() != scale.nameAsString) return null
            return simple(product.right)
        }
        val x = scaled(start.getArgument(0)) as? NameExpr ?: return null
        val width = scaled(start.getArgument(2)) as? NameExpr ?: return null
        val height = scaled(start.getArgument(3)) as? NameExpr ?: return null
        val offset = scaled(start.getArgument(1)) as? BinaryExpr ?: return null
        val bottom = simple(offset.left) as? BinaryExpr ?: return null
        val screen = bottom.left as? MethodCallExpr ?: return null
        val y = offset.right as? NameExpr ?: return null
        if (offset.operator != BinaryExpr.Operator.MINUS || bottom.operator != BinaryExpr.Operator.MINUS ||
            bottom.right != height || screen.nameAsString != "getGuiScaledHeight" || screen.scope != value.scope ||
            owner(screen) != "com.mojang.blaze3d.platform.Window") return null
        if (listOf(x,y,width,height).any { runCatching { it.calculateResolvedType().describe() }.getOrNull() != "int" }) return null
        return {
            start.replace(StaticJavaParser.parseExpression<Expression>("$gui.enableScissor($x, $y, $x + $width, $y + $height)"))
            end.setScope(NameExpr(gui))
        }
    }

    /** A texture explicitly bound and immediately supplied to the same GuiGraphics.blit. */
    private fun texturedBlit(bind: MethodCallExpr): (() -> Unit)? {
        if (bind.arguments.size != 2 || bind.getArgument(0).toString() != "0" || owner(bind) != RENDER) return null
        val tex = bind.getArgument(1) as? FieldAccessExpr ?: return null
        if (tex.scope !is NameExpr) return null
        val field = runCatching { tex.resolve().asField() }.getOrNull() ?: return null
        if (!field.isStatic || field.type.describe() != "net.minecraft.resources.ResourceLocation") return null
        val fieldAst = field.toAst().orElse(null) ?: return null
        val declaration = (if (fieldAst is VariableDeclarator) fieldAst.parentNode.orElse(null) else fieldAst)
            as? com.github.javaparser.ast.body.FieldDeclaration ?: return null
        if (!declaration.isFinal || field.declaringType().name != tex.scope.toString()) return null
        val block = statement(bind)?.parentNode?.orElse(null) as? BlockStmt ?: return null
        val at = block.statements.indexOfFirst { it === statement(bind) }
        if (at < 2) return null
        val select = call(block.statements[at - 2]) ?: return null
        val tint = call(block.statements[at - 1]) ?: return null
        if (!matchesShader(select, "getPositionTexShader") || tint.nameAsString != "setShaderColor" ||
            owner(tint) != RENDER || tint.arguments.size != 4 || tint.arguments.any { it !is DoubleLiteralExpr || it.asDouble() != 1.0 }) return null
        val next = (block.statements.getOrNull(at + 1) as? ExpressionStmt)?.expression ?: return null
        val skipFlag = next is VariableDeclarationExpr && next.variables.singleOrNull()?.typeAsString == "boolean"
        val blit = call(block.statements.getOrNull(at + if (skipFlag) 2 else 1)) ?: return null
        if (blit.nameAsString != "blit" || blit.arguments.firstOrNull() != tex || owner(blit) != GRAPHICS) return null
        val selectStmt = statement(select) ?: return null
        val bindStmt = statement(bind) ?: return null
        return { selectStmt.remove(); bindStmt.remove(); Unit }
    }

    private data class Point(val x: Expression, val y: Expression, val argb: Int)
    private fun point(stmt: Statement, variable: String): Point? {
        val color = call(stmt) ?: return null
        val vertex = color.scope.orElse(null) as? MethodCallExpr ?: return null
        if (color.nameAsString != "setColor" || color.arguments.size != 4 || vertex.nameAsString != "addVertex" ||
            vertex.scope.orElse(null)?.toString() != variable || vertex.arguments.size != 3 || vertex.getArgument(2).toString() != "0") return null
        if (owner(vertex) !in setOf(VERTEX + "VertexConsumer", VERTEX + "BufferBuilder") || owner(color) != VERTEX + "VertexConsumer") return null
        val rgba = color.arguments.map { (it as? IntegerLiteralExpr)?.asNumber()?.toInt()?.takeIf { c -> c in 0..255 } ?: return null }
        fun stable(expr: Expression): Boolean = when (expr) {
            is IntegerLiteralExpr -> true
            is NameExpr -> runCatching { expr.calculateResolvedType().describe() == "int" }.getOrDefault(false)
            is BinaryExpr -> expr.operator in setOf(BinaryExpr.Operator.PLUS, BinaryExpr.Operator.MINUS) && stable(expr.left) && stable(expr.right)
            else -> false
        }
        val x = vertex.getArgument(0)
        val y = vertex.getArgument(1)
        if (!stable(x) || !stable(y)) return null
        return Point(x, y, (rgba[3] shl 24) or (rgba[0] shl 16) or (rgba[1] shl 8) or rgba[2])
    }

    /** A private helper gets its caller's extractor instead of the singleton tessellator.
     * Consume only a contiguous list of solid, integer-coordinate, axis-aligned quads. */
    private fun quads(unit: CompilationUnit, calls: List<MethodCallExpr>, draw: MethodCallExpr): (() -> Unit)? {
        if (draw.arguments.size != 1 || owner(draw) != BUFFER_UPLOADER) return null
        val helper = method(draw) ?: return null
        val parameter = helper.parameters.singleOrNull() ?: return null
        if (!helper.isPrivate || !helper.type.isVoidType || parameter.typeAsString.substringAfterLast('.') != "Tesselator" ||
            runCatching { parameter.type.resolve().describe() }.getOrNull() != TESSELATOR) return null
        val block = statement(draw)?.parentNode?.orElse(null) as? BlockStmt ?: return null
        val finish = draw.getArgument(0) as? MethodCallExpr ?: return null
        if (finish.nameAsString != "buildOrThrow" || finish.arguments.isNotEmpty()) return null
        val buffer = finish.scope.orElse(null) as? NameExpr ?: return null
        val variables = helper.findAll(VariableDeclarator::class.java)
        val local = variables.singleOrNull { it.nameAsString == buffer.nameAsString } ?: return null
        val begin = local.initializer.orElse(null) as? MethodCallExpr ?: return null
        if (begin.nameAsString != "begin" || begin.scope.orElse(null)?.toString() != parameter.nameAsString ||
            begin.arguments.size != 2 || owner(begin) != TESSELATOR || begin.getArgument(0).toString() != "VertexFormat.Mode.QUADS" ||
            begin.getArgument(1).toString() != "DefaultVertexFormat.POSITION_COLOR") return null
        if (helper.findAll(NameExpr::class.java).count { it.nameAsString == parameter.nameAsString } != 1) return null
        val stmts = block.statements
        val start = stmts.indexOfFirst { it.isAncestorOf(local) }
        val end = stmts.indexOfFirst { it === statement(draw) }
        if (start < 0 || end <= start + 1 || (end - start - 1) % 4 != 0 ||
            local.typeAsString != "BufferBuilder" || runCatching { local.type.resolve().describe() }.getOrNull() != VERTEX + "BufferBuilder" ||
            (local.parentNode.orElse(null) as? VariableDeclarationExpr)?.variables?.size != 1) return null
        if (helper.findAll(NameExpr::class.java).count { it.nameAsString == buffer.nameAsString } != end - start) return null
        val input = stmts.subList(start + 1, end).map { point(it, buffer.nameAsString) ?: return null }
        val name = generateSequence("modporterGraphics") { it + "_" }.first { it !in helper.toString() }
        val fills = input.chunked(4).map { points ->
            val (a,b,c,d) = points
            if (points.any { it.argb != a.argb } || a.x != d.x || b.x != c.x || a.y != b.y || c.y != d.y) return null
            StaticJavaParser.parseStatement("$name.fill(${a.x}, ${d.y}, ${b.x}, ${a.y}, 0x${a.argb.toUInt().toString(16).padStart(8,'0')});")
        }
        val shader = helper.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "setShader" } ?: return null
        if (!matchesShader(shader, "getPositionColorShader") || statement(shader)?.parentNode?.orElse(null) !== block ||
            stmts.indexOfFirst { it === statement(shader) } !in 0 until start) return null
        if (unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == helper.nameAsString }) return null
        val sites = calls.filter { it.nameAsString == helper.nameAsString }
        if (sites.size != 1) return null
        val site = sites.single()
        if (runCatching { site.resolve().qualifiedSignature != helper.resolve().qualifiedSignature }.getOrDefault(true)) return null
        val caller = method(site) ?: return null
        val gui = graphics(caller) ?: return null
        val tess = site.arguments.singleOrNull() as? NameExpr ?: return null
        val resolved = caller.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == tess.nameAsString } ?: return null
        val init = resolved.initializer.orElse(null) as? MethodCallExpr ?: return null
        if (init.nameAsString != "getInstance" || owner(init) != TESSELATOR || caller.findAll(NameExpr::class.java).count { it.nameAsString == tess.nameAsString } != 1) return null
        val declaration = resolved.findAncestor(ExpressionStmt::class.java).orElse(null) ?: return null
        val declarationExpr = declaration.expression as? VariableDeclarationExpr ?: return null
        if (declarationExpr.variables.size != 1 || declaration.parentNode.orElse(null) !is BlockStmt) return null
        val setup = caller.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "setShader" }
        if (setup == null && caller.findAll(MethodCallExpr::class.java).any { it.nameAsString == "setShader" }) return null
        if (setup != null && (!matchesShader(setup, "getPositionTexColorShader") || statement(setup) == null ||
            caller.findAll(MethodCallExpr::class.java).any { it.nameAsString in setOf("begin","drawWithShader","setShaderTexture") })) return null
        val remove = stmts.subList(start + 1, end + 1).toList()
        val shaderStmt = statement(shader) ?: return null
        val setupStmt = setup?.let(::statement)
        val declarationStmt = stmts[start]
        return {
            site.setArgument(0, NameExpr(gui))
            setupStmt?.remove()
            declaration.remove()
            parameter.setType(StaticJavaParser.parseType("net.minecraft.client.gui.GuiGraphicsExtractor"))
            parameter.setName(name)
            remove.forEach { it.remove() }
            val index = stmts.indexOfFirst { it === declarationStmt }
            check(index >= 0)
            stmts.set(index, fills.first())
            fills.drop(1).forEachIndexed { i, fill -> stmts.add(index + i + 1, fill) }
            shaderStmt.remove()
        }
    }

    private const val BUFFER_UPLOADER = VERTEX + "BufferUploader"
}
