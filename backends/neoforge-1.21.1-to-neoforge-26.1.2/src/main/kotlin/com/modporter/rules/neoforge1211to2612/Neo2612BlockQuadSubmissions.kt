package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExpressionStmt

/** Route self-contained position/colour quads through the block entity's submission
 * buffer. The recorder receives the original pose-transformed vertices in source order. */
internal object Neo2612BlockQuadSubmissions {
    private const val VERTEX = "com.mojang.blaze3d.vertex"
    private const val BUFFERS = "net.minecraft.client.renderer.MultiBufferSource"
    private const val RENDERER = "net.minecraft.client.renderer.blockentity.BlockEntityRenderer"
    private const val LAYER = "modporter\$positionColorLayer"
    private const val OUTPUT = "modporter\$positionColorVertices"

    fun plan(unit: CompilationUnit): (() -> Unit)? {
        if (unit.imports.none { it.nameAsString == "$VERTEX.BufferUploader" }) return null
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (owner.implementedTypes.none { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == RENDERER }) return null
        val render = owner.getMethodsByName("render").singleOrNull { it.parameters.size == 6 } ?: return null
        val buffers = render.parameters.singleOrNull { runCatching { it.type.resolve().describe() }.getOrNull() == BUFFERS } ?: return null
        val states = render.findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null)?.toString() == "RenderSystem" }
        if (states.map { it.nameAsString } != listOf("enableBlend", "enableDepthTest", "defaultBlendFunc", "setShader", "setShaderColor", "disableBlend") ||
            states.any { it.parentNode.orElse(null) !is ExpressionStmt } ||
            states[3].arguments.singleOrNull()?.toString() != "GameRenderer::getPositionColorShader" ||
            states[4].arguments.size != 4 || states[4].arguments.any { it !is DoubleLiteralExpr || it.asDouble() != 1.0 }) return null
        if (unit.imports.none { it.nameAsString == "com.mojang.blaze3d.systems.RenderSystem" } ||
            unit.imports.none { it.nameAsString == "net.minecraft.client.renderer.GameRenderer" }) return null
        val draws = unit.findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null)?.toString() == "BufferUploader" }
        val helper = draws.firstOrNull()?.findAncestor(MethodDeclaration::class.java)?.orElse(null) ?: return null
        if (!helper.isPrivate && !helper.isProtected || !helper.isStatic || !helper.type.isVoidType || helper.parameters.any { it.isVarArgs } ||
            owner.getMethodsByName(helper.nameAsString).size != 1 || unit.findAll(MethodReferenceExpr::class.java).any {
                it.identifier == helper.nameAsString
            } || unit.findAll(SimpleName::class.java).any { it.identifier == LAYER || it.identifier == OUTPUT }) return null
        val calls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == helper.nameAsString }
        if (calls.isEmpty() || calls.any { !render.isAncestorOf(it) || it.arguments.size != helper.parameters.size ||
                it.scope.isPresent || !states[3].begin.orElseThrow().isBefore(it.begin.orElseThrow()) ||
                !it.begin.orElseThrow().isBefore(states[5].begin.orElseThrow()) }) return null
        val locals = helper.findAll(VariableDeclarator::class.java)
        val tess = locals.singleOrNull { it.initializer.orElse(null)?.toString() == "Tesselator.getInstance()" } ?: return null
        val builder = locals.singleOrNull { it.typeAsString == "BufferBuilder" } ?: return null
        if (runCatching { builder.type.resolve().describe() }.getOrNull() != "$VERTEX.BufferBuilder") return null
        val body = helper.body.orElseThrow()
        val sequence = body.statements
        val start = sequence.indexOfFirst { it.isAncestorOf(builder) }
        if (start < 0 || sequence.size - start != draws.size * 6 || sequence.none { it.isAncestorOf(tess) }) return null
        val begin = "${tess.nameAsString}.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR)"
        val remove = mutableListOf<ExpressionStmt>()
        val tessStmt = tess.findAncestor(ExpressionStmt::class.java).orElseThrow()
        if (tessStmt.expression.asVariableDeclarationExpr().variables.size != 1 ||
            body.findAll(NameExpr::class.java).count { it.nameAsString == tess.nameAsString } != draws.size) return null
        remove += tessStmt
        for (i in draws.indices) {
            val first = start + i * 6
            val init = (sequence[first] as? ExpressionStmt)?.expression ?: return null
            if (i == 0) {
                if (builder.initializer.orElse(null)?.toString() != begin ||
                    (init as? VariableDeclarationExpr)?.variables?.size != 1) return null
            } else {
                if (init !is AssignExpr || init.operator != AssignExpr.Operator.ASSIGN ||
                    init.target.toString() != builder.nameAsString || init.value.toString() != begin) return null
            }
            remove += sequence[first].asExpressionStmt()
            for (j in 1..4) {
                val color = (sequence[first + j] as? ExpressionStmt)?.expression as? MethodCallExpr ?: return null
                val vertex = color.scope.orElse(null) as? MethodCallExpr ?: return null
                if (color.nameAsString != "setColor" || vertex.nameAsString != "addVertex" ||
                    vertex.scope.orElse(null)?.toString() != builder.nameAsString) return null
            }
            val end = sequence[first + 5] as? ExpressionStmt ?: return null
            if (end.expression !== draws[i] ||
                end.expression.toString() != "BufferUploader.drawWithShader(${builder.nameAsString}.buildOrThrow())") return null
            remove += end
        }
        return {
            // DEBUG_FILLED_BOX uses POSITION_COLOR, QUADS, translucent blending, depth and culling.
            // Do not use debugFilledBox(), which additionally offsets the geometry in view space.
            val renderType = "net.minecraft.client.renderer.rendertype.RenderType"
            val setup = "net.minecraft.client.renderer.rendertype.RenderSetup"
            owner.addMember(StaticJavaParser.parseBodyDeclaration("""
                private static final $renderType $LAYER = $renderType.create("modporter_position_color_quads",
                    $setup.builder(net.minecraft.client.renderer.RenderPipelines.DEBUG_FILLED_BOX).createRenderSetup());
            """.trimIndent()))
            helper.addParameter("$VERTEX.VertexConsumer", OUTPUT)
            for (call in calls) call.addArgument("${buffers.nameAsString}.getBuffer($LAYER)")
            remove.forEach { check(it.remove()) }
            body.findAll(NameExpr::class.java).filter { it.nameAsString == builder.nameAsString }.forEach { it.setName(OUTPUT) }
            // The general tint pass owns the neutral white reset.
            states.filter { it.nameAsString != "setShaderColor" }.mapNotNull { it.parentNode.orElse(null) as? ExpressionStmt }.forEach { it.remove() }
            unit.imports.removeIf { it.nameAsString == "$VERTEX.BufferUploader" }
        }
    }
}
