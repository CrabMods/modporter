package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.type.PrimitiveType
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/** The request screen draws both keeper previews behind the frame and preserves the item list's decoration order. */
internal class Neo2612LegacyStockKeeper(private val project: Path, private val batch: () -> String) {
    private val claimedBufferSources = Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())

    fun ownsBufferSource(call: MethodCallExpr): Boolean = call in claimedBufferSources
    fun matches(unit: CompilationUnit): Boolean {
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        val backdrop = owner.getMethodsByName("renderBackground").singleOrNull()?.body?.orElse(null) ?: return false
        val bg = owner.getMethodsByName("renderBg").singleOrNull()?.body?.orElse(null) ?: return false
        if (owner.getMethodsByName("renderItemEntry").isEmpty() || owner.getMethodsByName("drawItemCount").isEmpty()) return false
        return backdrop.statements.size == 5 &&
            backdrop.statements[3].toString() == "super.renderBackground(graphics, mouseX, mouseY, partialTick);" &&
            bg.statements.filterIsInstance<IfStmt>().any { it.condition.toString() == "keeper != null && keeper.isAlive()" } &&
            bg.statements.filterIsInstance<IfStmt>().any { it.condition.toString() == "keeperBE != null && !keeperBE.isRemoved()" }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit>? {
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (!matches(unit)) return null
        fun method(name: String) = owner.getMethodsByName(name).single().body.orElseThrow()
        val backdrop = method("renderBackground")
        val outer = backdrop.callsOn("ms")
        require(outer.map(Any::toString) == listOf("ms.pushPose()", "ms.translate(0, 0, -300)", "ms.popPose()") &&
            backdrop.statements.size == 5 && backdrop.statements[3].toString() ==
            "super.renderBackground(graphics, mouseX, mouseY, partialTick);")
        val background = content(method("renderBg"))
        val entry = entry(method("renderItemEntry"))
        val oldBlend = method("drawItemCount").callsOn("RenderSystem").single()
        require(oldBlend.toString() == "RenderSystem.enableBlend()")
        return listOf({
            check(backdrop.statements[0].remove())
            outer.forEach { check(it.statement().remove()) }
            background()
            entry()
            check(oldBlend.statement().remove())
            unit.imports.removeIf { it.nameAsString in setOf("com.mojang.blaze3d.systems.RenderSystem", "com.mojang.blaze3d.platform.Lighting") }
        })
    }

    private fun content(body: BlockStmt): () -> Unit {
        val uiPose = body.pose()
        val entity = body.statements.filterIsInstance<IfStmt>().single { it.condition.toString() == "keeper != null && keeper.isAlive()" }
        val burner = body.statements.filterIsInstance<IfStmt>().single { it.condition.toString() == "keeperBE != null && !keeperBE.isRemoved()" }
        val entityBody = entity.thenStmt.asBlockStmt()
        val burnerBody = burner.thenStmt.asBlockStmt()
        val entityMoves = entityBody.callsOn("ms")
        require(entityMoves.map(Any::toString) == listOf("ms.pushPose()", "ms.translate(0, 0, -300)", "ms.popPose()"))
        val burnerMoves = burnerBody.callsOn("ms")
        require(burnerMoves.map { it.nameAsString } == listOf("pushPose", "translate", "mulPose", "mulPose", "scale", "popPose"))
        val lighting = burnerBody.callsOn("Lighting")
        require(lighting.map(Any::toString) == listOf("Lighting.setupForEntityInInventory()", "Lighting.setupFor3DItems()"))
        val vertex = burnerBody.statements.single { it.toString().startsWith("VertexConsumer cutout = ") } as ExpressionStmt
        val drawIndex = burnerBody.statements.indexOf(vertex)
        val draw = burnerBody.statements.subList(drawIndex, drawIndex + 3).toList()
        require(draw[2].toString().startsWith("BlazeBurnerRenderer.renderShared("))
        val buffers = draw.flatMap { it.findAll(MethodCallExpr::class.java) }.filter { it.toString() == "graphics.bufferSource()" }
        require(buffers.size == 2 && draw.flatMap { it.findAll(NameExpr::class.java) }.count { it.nameAsString == "ms" } == 2)
        claimedBufferSources.addAll(buffers)
        val sizeLocal = body.findAll(VariableDeclarator::class.java).single {
            it.nameAsString == "entitySizeOffset" && it.initializer.orElse(null)?.toString() == "0"
        }
        val declaration = sizeLocal.parentNode.orElseThrow() as VariableDeclarationExpr
        val starts = body.statements.indexOfFirst { it === declaration.parentNode.orElse(null) }
        val ends = body.statements.indexOf(burner)
        require(starts >= 0 && ends == starts + 4)
        val block = body.statements.subList(starts, ends + 1).toList()
        require(block.size == 5 && block[1].toString() == "LivingEntity keeper = stockKeeper.get();" && block[2] === entity &&
            block[3].toString() == "BlazeBurnerBlockEntity keeperBE = blaze.get();" && block[4] === burner)
        val frame = body.findAll(MethodCallExpr::class.java).single {
            it.toString() == "HEADER.render(graphics, x - 15, y)"
        }.statement()
        val planarCalls = body.callsOn("ms").filterNot { entity.isAncestorOf(it) || burner.isAncestorOf(it) }
        require(planarCalls.filter { it.nameAsString == "translate" && it.getArgument(2).toString() != "0" }
            .map(Any::toString) == listOf("ms.translate(jeiX, jeiY, 200)"))
        val icon = body.findAll(MethodCallExpr::class.java).single { it.toString() == "GuiGameElement.of(itemToProgram).render(graphics)" }
        return {
            uiPose.setType("org.joml.Matrix3x2fStack")
            planarCalls.forEach(::flatten)
            icon.setName("submit")
            entityMoves.forEach { check(it.statement().remove()) }
            lighting.forEach { it.parentNode.ifPresent { st -> if (st.parentNode.isPresent) check(st.remove()) } }
            check(burnerMoves.first().statement().remove() && burnerMoves.last().statement().remove())
            val modelPose = "modporterKeeperPose"
            val preview = "modporterKeeperPreview"
            burnerMoves.subList(1, 5).forEach { it.setScope(NameExpr(modelPose)) }
            for (call in buffers) check(call.replace(NameExpr("keeperBuffers")))
            for (statement in draw) statement.findAll(NameExpr::class.java).filter { it.nameAsString == "ms" }
                .forEach { it.setName(modelPose) }
            val drawText = draw.joinToString("\n")
            val firstDraw = burnerBody.statements.indexOfFirst { it === vertex }
            draw.forEach { check(it.remove()) }
            burnerBody.addStatement(firstDraw, StaticJavaParser.parseStatement("$preview.capture(keeperBuffers -> {\n$drawText\n});"))
            burnerBody.addStatement("$preview.submit();")
            burnerBody.addStatement(0, StaticJavaParser.parseStatement("var $preview = ${batch()}.livingPreview(graphics);"))
            burnerBody.addStatement(1, StaticJavaParser.parseStatement("PoseStack $modelPose = $preview.pose();"))
            val moved = block.map { StaticJavaParser.parseStatement(it.toString()) }
            block.forEach { check(it.remove()) }
            val first = body.statements.indexOfFirst { it === frame }
            moved.forEachIndexed { offset, statement ->
                val comment = statement.comment.orElse(null)?.clone()
                statement.removeComment()
                body.statements.add(first + offset, statement)
                if (comment != null) statement.setComment(comment)
            }
        }
    }

    private fun entry(body: BlockStmt): () -> Unit {
        val pose = body.pose()
        val moves = body.callsOn("ms")
        val raised = moves.filter { it.nameAsString == "translate" && it.getArgument(2).toString() != "0" }
        require(raised.map(Any::toString) == listOf("ms.translate(0, 0, 190)", "ms.translate(0, 0, 10)"))
        val item = body.findAll(MethodCallExpr::class.java).single { it.toString() == "GuiGameElement.of(entry.stack).render(graphics)" }
        val decorations = body.findAll(MethodCallExpr::class.java).single { it.nameAsString == "renderItemDecorations" }
        return {
            pose.setType("org.joml.Matrix3x2fStack")
            moves.filterNot { node -> raised.any { it === node } }.forEach(::flatten)
            raised.forEach { check(it.statement().remove()) }
            item.setName("submit")
            decorations.setName("itemDecorations")
        }
    }

    private fun flatten(call: MethodCallExpr) {
        when (call.nameAsString) {
            "pushPose" -> call.setName("pushMatrix")
            "popPose" -> call.setName("popMatrix")
            "translate", "scale" -> {
                check(call.arguments.size == 3)
                for (axis in 0..1) call.setArgument(axis, CastExpr(PrimitiveType.floatType(), EnclosedExpr(call.getArgument(axis).clone())))
                call.arguments.removeLast()
            }
            else -> error("Unexpected request screen pose operation: $call")
        }
    }

    private fun BlockStmt.pose() = findAll(VariableDeclarator::class.java).single { it.nameAsString == "ms" && it.typeAsString == "PoseStack" }
    private fun BlockStmt.callsOn(scope: String) = findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null)?.toString() == scope }
    private fun MethodCallExpr.statement() = parentNode.orElseThrow() as ExpressionStmt
}
