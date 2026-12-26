package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import java.nio.file.Path

/** Legacy 2D foregrounds and isolated 3D previews use distinct target pose stacks. */
internal class Neo2612LegacyGuiWindows(private val project: Path, private val batchType: () -> String) {
    private val stockKeeper = Neo2612LegacyStockKeeper(project, batchType)
    var usesBlockBatch = false
        private set

    fun ownsBufferSource(call: MethodCallExpr): Boolean = stockKeeper.ownsBufferSource(call)

    private companion object {
        const val BATCH = "modporterBlockBatch"
    }

    private data class PoseSite(val variable: VariableDeclarator, val initializer: MethodCallExpr,
        val statement: ExpressionStmt, val body: BlockStmt, val graphics: String, val moves: List<MethodCallExpr>)

    private enum class WindowKind {
        DISPLAY, THRESHOLD, ITEM_COUNTS, STATION, FACTORY_PANEL, MAIN_MENU
    }

    fun matches(unit: CompilationUnit): Boolean {
        if (stockKeeper.matches(unit)) return true
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        return classify(owner) != null
    }

    fun plan(unit: CompilationUnit): List<() -> Unit>? {
        stockKeeper.plan(unit)?.let { edits ->
            usesBlockBatch = true
            return edits
        }
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val kind = classify(owner) ?: return null
        val action = when (kind) {
            WindowKind.DISPLAY -> displayLink(pose(owner, "renderWindow")!!)
            WindowKind.THRESHOLD -> thresholds(pose(owner, "renderWindow")!!)
            WindowKind.ITEM_COUNTS -> {
                val site = pose(owner, "renderForeground")!!
                val depth = site.moves[1].arguments[2].toString()
                itemCounts(site, depth)
            }
            WindowKind.STATION -> stationPreview(pose(owner, "renderAdditional")!!)
            WindowKind.FACTORY_PANEL -> factoryPanelPreview(pose(owner, "renderWindow")!!)
            WindowKind.MAIN_MENU -> mainMenu(pose(owner, "renderWindow")!!,
                owner.findAll(MethodDeclaration::class.java).single { it.nameAsString == "renderWidget" })
        }
        usesBlockBatch = usesBlockBatch || kind in setOf(WindowKind.DISPLAY, WindowKind.THRESHOLD, WindowKind.STATION, WindowKind.MAIN_MENU)
        return listOf({
            action()
            if (kind in setOf(WindowKind.DISPLAY, WindowKind.ITEM_COUNTS, WindowKind.FACTORY_PANEL)) {
                unit.imports.removeIf { it.nameAsString == "com.mojang.blaze3d.vertex.PoseStack" }
            }
            if (kind in setOf(WindowKind.DISPLAY, WindowKind.STATION, WindowKind.MAIN_MENU)) {
                unit.imports.removeIf { it.nameAsString.endsWith(".GuiGameElement") }
            }
        })
    }

    private fun classify(owner: ClassOrInterfaceDeclaration): WindowKind? {
        pose(owner, "renderForeground")?.let { site ->
            if (site.moves.map { it.nameAsString } == listOf("pushPose", "translate", "popPose") &&
                site.moves[1].arguments.size == 3 &&
                site.moves[1].arguments[0].toString() == "0" &&
                site.moves[1].arguments[1].toString() == "0" &&
                site.moves[1].arguments[2].toString() in setOf("100", "150")
            ) {
                val enclosing = site.statement.parentNode.orElse(null) as? BlockStmt
                val start = enclosing?.statements?.indexOf(site.statement) ?: -1
                if (start >= 0 && start + 4 < enclosing!!.statements.size) {
                    val decoration = (enclosing.statements[start + 3] as? ExpressionStmt)?.expression as? MethodCallExpr
                    if (decoration?.nameAsString == "renderItemDecorations" &&
                        decoration.scope.orElse(null)?.toString() == site.graphics &&
                        decoration.arguments.size == 5
                    ) {
                        return WindowKind.ITEM_COUNTS
                    }
                }
            }
        }
        pose(owner, "renderAdditional")?.let { site ->
            if (site.moves.map { it.nameAsString } == listOf("pushPose", "popPose") &&
                hasTransformStack(site) &&
                hasBlockDraw(site, "blockEntity.getBlockState()", scaled = false) &&
                hasBlockDraw(site, "getFlag(partialTicks)", scaled = false)
            ) {
                return WindowKind.STATION
            }
        }
        pose(owner, "renderWindow")?.let { site ->
            val moveNames = site.moves.map { it.nameAsString }
            if (moveNames == listOf("pushPose", "translate", "translate", "popPose", "pushPose", "popPose") &&
                hasTransformStack(site) && hasBlockDraw(site, "DisplayLinkBlock.FACING", scaled = false)
            ) {
                return WindowKind.DISPLAY
            }
            if (moveNames == listOf("pushPose", "translate", "translate", "popPose") &&
                hasTransformStack(site) && hasBlockDraw(site, "Blocks.REDSTONE_TORCH", scaled = true)
            ) {
                return WindowKind.THRESHOLD
            }
            if (moveNames == listOf("pushPose", "translate", "pushPose", "translate", "popPose", "popPose") &&
                site.moves[1].arguments.map(Any::toString) == listOf("0", "0", "10") &&
                site.moves[3].arguments.map(Any::toString) == listOf("0", "previewY", "0") &&
                site.body.findAll(MethodCallExpr::class.java).count {
                    it.nameAsString == "render" && it.arguments.size == 3 && it.getArgument(0).toString() == site.graphics &&
                        it.scope.orElse(null)?.toString()?.startsWith("GuiGameElement.of(") == true
                } == 2
            ) {
                return WindowKind.FACTORY_PANEL
            }
            if (site.body.findAll(ForEachStmt::class.java).any { it.iterable.toString() == "Iterate.positiveAndNegative" } &&
                site.body.findAll(MethodCallExpr::class.java).any {
                    it.nameAsString == "render" && it.scope.orElse(null)?.toString()?.startsWith("new BoxElement()") == true
                } &&
                owner.findAll(MethodDeclaration::class.java).singleOrNull { it.nameAsString == "renderWidget" } != null
            ) {
                return WindowKind.MAIN_MENU
            }
        }
        return null
    }

    private fun pose(owner: ClassOrInterfaceDeclaration, method: String): PoseSite? {
        val declaration = owner.getMethodsByName(method).singleOrNull() ?: return null
        val graphics = declaration.parameters.singleOrNull { it.typeAsString == "GuiGraphics" }?.nameAsString ?: return null
        val body = declaration.body.orElse(null) ?: return null
        val variable = body.findAll(VariableDeclarator::class.java).singleOrNull { it.typeAsString == "PoseStack" } ?: return null
        val initializer = variable.initializer.orElse(null) as? MethodCallExpr ?: return null
        if (initializer.toString() != "$graphics.pose()") return null
        val statement = variable.findAncestor(ExpressionStmt::class.java).orElse(null) ?: return null
        val moves = body.findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null)?.toString() == variable.nameAsString }
        return PoseSite(variable, initializer, statement, body, graphics, moves)
    }

    private fun hasTransformStack(site: PoseSite): Boolean =
        site.body.findAll(MethodCallExpr::class.java).any {
            it.nameAsString == "of" && it.scope.orElse(null)?.toString() == "TransformStack" &&
                it.arguments.singleOrNull()?.toString() == site.variable.nameAsString
        }

    private fun hasBlockDraw(site: PoseSite, model: String, scaled: Boolean): Boolean =
        site.body.findAll(MethodCallExpr::class.java).any {
            if (it.nameAsString != "render" || it.arguments.singleOrNull()?.toString() != site.graphics) return@any false
            val scopeText = it.scope.orElse(null)?.toString() ?: return@any false
            if (!scopeText.contains(model)) return@any false
            val scope = it.scope.orElse(null) as? MethodCallExpr ?: return@any false
            val factory = if (scaled) {
                if (scope.nameAsString != "scale" || scope.arguments.singleOrNull()?.toString() != "20") return@any false
                scope.scope.orElse(null) as? MethodCallExpr ?: return@any false
            } else scope
            factory.nameAsString == "of" && factory.scope.orElse(null)?.toString() == "GuiGameElement" && factory.arguments.size == 1
        }

    private fun expressionStatement(call: MethodCallExpr) = call.parentNode.orElseThrow() as ExpressionStmt

    /** The original decorations are already submitted after the slots, and preserve their count and foreground call order. */
    private fun itemCounts(site: PoseSite, depth: String): () -> Unit {
        require(site.moves.map { it.nameAsString } == listOf("pushPose", "translate", "popPose") &&
            site.moves[1].arguments.map { it.toString() } == listOf("0", "0", depth))
        val enclosing = site.statement.parentNode.orElseThrow() as BlockStmt
        val start = enclosing.statements.indexOf(site.statement)
        val region = enclosing.statements.subList(start, start + 5)
        require(region[1] === expressionStatement(site.moves[0]) && region[2] === expressionStatement(site.moves[1]) &&
            region[4] === expressionStatement(site.moves[2]))
        val decoration = (region[3] as ExpressionStmt).expression.asMethodCallExpr()
        require(decoration.nameAsString == "renderItemDecorations" && decoration.scope.orElse(null)?.toString() == site.graphics &&
            decoration.arguments.size == 5)
        return {
            check(site.statement.remove())
            site.moves.forEach { check(expressionStatement(it).remove()) }
            decoration.setName("itemDecorations")
        }
    }

    private fun displayLink(site: PoseSite): () -> Unit {
        val moves = site.moves
        require(moves.map { it.nameAsString } == listOf("pushPose", "translate", "translate", "popPose", "pushPose", "popPose"))
        require(moves.subList(1, 3).all { it.arguments.size == 3 && it.getArgument(2).toString() == "0" })
        val transform = transformStack(site)
        val (factory, draw) = blockDraw(site, "DisplayLinkBlock.FACING", scaled = false)
        val localModel = "modporterPreviewPose"
        return {
            site.variable.setType("org.joml.Matrix3x2fStack")
            moves.first().setName("pushMatrix")
            moves.subList(1, 3).forEach { it.arguments.removeLast() }
            moves[3].setName("popMatrix")

            val oldPush = expressionStatement(moves[4])
            val index = site.body.statements.indexOf(oldPush)
            site.body.addStatement(index, batchDeclaration(site))
            check(oldPush.replace(StaticJavaParser.parseStatement(
                "com.mojang.blaze3d.vertex.PoseStack $localModel = $BATCH.pose();"
            )))
            transform.setArgument(0, NameExpr(localModel))
            moves.last().setScope(NameExpr(localModel))
            useBatch(factory, draw)
            site.body.addStatement("$BATCH.submit();")
        }
    }

    private fun thresholds(site: PoseSite): () -> Unit {
        require(site.moves.map { it.nameAsString } == listOf("pushPose", "translate", "translate", "popPose"))
        val (factory, draw) = blockDraw(site, "Blocks.REDSTONE_TORCH", scaled = true)
        transformStack(site)
        return {
            site.body.addStatement(site.body.statements.indexOf(site.statement), batchDeclaration(site))
            site.initializer.setScope(NameExpr(BATCH))
            useBatch(factory, draw)
            val exit = expressionStatement(site.moves.last())
            site.body.addStatement(site.body.statements.indexOf(exit) + 1, StaticJavaParser.parseStatement("$BATCH.submit();"))
        }
    }

    private fun stationPreview(site: PoseSite): () -> Unit {
        require(site.moves.map { it.nameAsString } == listOf("pushPose", "popPose"))
        transformStack(site)
        val (station, drawStation) = blockDraw(site, "blockEntity.getBlockState()", scaled = false)
        val (flag, drawFlag) = blockDraw(site, "getFlag(partialTicks)", scaled = false)
        return {
            site.body.addStatement(site.body.statements.indexOf(site.statement), batchDeclaration(site))
            site.initializer.setScope(NameExpr(BATCH))
            check(expressionStatement(site.moves.first()).remove())
            useBatch(station, drawStation)
            useBatch(flag, drawFlag)
            site.body.addStatement("$BATCH.submit();")
        }
    }

    private fun factoryPanelPreview(site: PoseSite): () -> Unit {
        val moves = site.moves
        require(moves.map { it.nameAsString } == listOf("pushPose", "translate", "pushPose", "translate", "popPose", "popPose"))
        require(moves[1].arguments.map(Any::toString) == listOf("0", "0", "10") &&
            moves[3].arguments.map(Any::toString) == listOf("0", "previewY", "0"))
        val draws = site.body.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "render" && it.arguments.size == 3 && it.getArgument(0).toString() == site.graphics &&
                it.scope.orElse(null)?.toString()?.startsWith("GuiGameElement.of(") == true
        }
        require(draws.size == 2)
        val positions = draws.map { it.scope.orElseThrow().asMethodCallExpr() }
        require(positions.map { it.arguments.map(Any::toString) } == listOf(listOf("0", "0", "-200"), listOf("0", "0", "100")) &&
            positions.all { it.nameAsString == "at" })
        require(positions.size == 2 && positions.all { pos ->
            val scaled = pos.scope.orElse(null) as? MethodCallExpr
            scaled != null && scaled.nameAsString == "scale" &&
                scaled.scope.orElse(null)?.toString()?.startsWith("GuiGameElement.of(") == true
        })
        return {
            site.variable.setType("org.joml.Matrix3x2fStack")
            for (index in listOf(0, 1, 5)) check(expressionStatement(moves[index]).remove())
            moves[2].setName("pushMatrix")
            moves[3].arguments.removeLast()
            moves[4].setName("popMatrix")
            for ((draw, position) in draws.zip(positions)) {
                position.setArguments(NodeList(draw.getArgument(1).clone(), draw.getArgument(2).clone()))
                draw.setArguments(NodeList(draw.getArgument(0).clone()))
                draw.setName("submit")
            }
        }
    }

    private fun mainMenu(site: PoseSite, icon: MethodDeclaration): () -> Unit {
        val loop = site.body.findAll(ForEachStmt::class.java).single { it.iterable.toString() == "Iterate.positiveAndNegative" }
        val flat = site.moves.filterNot { loop.isAncestorOf(it) }
        require(flat.map(Any::toString) == listOf("ms.pushPose()", "ms.translate(width / 2 - 32, 32, -10)", "ms.pushPose()",
            "ms.scale(0.25f, 0.25f, 0.25f)", "ms.popPose()", "ms.popPose()", "ms.pushPose()", "ms.translate(0, 0, 200)", "ms.popPose()"))
        val gears = loop.findAll(MethodCallExpr::class.java).filter { draw ->
            draw.nameAsString == "render" && draw.arguments.singleOrNull()?.toString() == site.graphics &&
                draw.scope.orElse(null)?.toString()?.startsWith("GuiGameElement.of(") == true
        }.map { draw ->
            val rotation = draw.scope.orElseThrow().asMethodCallExpr()
            require(rotation.nameAsString == "rotateBlock" && rotation.arguments.size == 3)
            val factory = rotation.scope.orElseThrow().asMethodCallExpr()
            require(factory.nameAsString == "of" && factory.scope.orElse(null)?.toString() == "GuiGameElement")
            factory to draw
        }
        require(gears.size == 2 && gears.all { it.first.arguments.single().toString().endsWith(".getDefaultState()") })
        transformStack(site)
        val box = site.body.findAll(MethodCallExpr::class.java).single { call ->
            call.nameAsString == "render" && call.scope.orElse(null)?.toString()?.startsWith("new BoxElement()") == true
        }
        val position = box.findAll(MethodCallExpr::class.java).single { it.nameAsString == "at" }
        require(position.arguments.map(Any::toString) == listOf("-32", "56", "100"))
        val toggles = site.body.findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null)?.toString() == "RenderSystem" }
        require(toggles.map { it.nameAsString } == listOf("enableBlend", "blendFunc", "enableDepthTest", "enableBlend", "disableDepthTest"))

        val iconBody = icon.body.orElseThrow()
        val base = iconBody.findAll(MethodCallExpr::class.java).single { it.scope.orElse(null)?.isSuperExpr == true }
        val iconPose = iconBody.findAll(VariableDeclarator::class.java).single { it.nameAsString == "pPoseStack" }
        val iconMoves = iconBody.findAll(MethodCallExpr::class.java).filter { it.scope.orElse(null)?.toString() == "pPoseStack" }
        require(base.nameAsString == "renderWidget" && iconPose.typeAsString == "PoseStack" &&
            iconMoves.map { it.nameAsString } == listOf("pushPose", "translate", "scale", "popPose") &&
            iconMoves[1].getArgument(2).toString() == "0" && iconMoves[2].getArgument(2).toString() == "1")
        return {
            site.body.statements.addBefore(batchDeclaration(site), site.statement)
            site.initializer.setScope(NameExpr(BATCH))
            gears.forEach { (factory, draw) -> useBatch(factory, draw) }
            val plane = "modporterFlatPose"
            site.body.statements.addAfter(StaticJavaParser.parseStatement("org.joml.Matrix3x2fStack $plane = ${site.graphics}.pose();"), loop)
            flat.take(6).forEach { it.setScope(NameExpr(plane)) }
            for (i in listOf(0, 2)) flat[i].setName("pushMatrix")
            for (i in listOf(1, 3)) flat[i].arguments.removeLast()
            for (i in listOf(4, 5)) flat[i].setName("popMatrix")
            flat.drop(6).forEach { check(expressionStatement(it).remove()) }
            position.arguments.removeLast()
            box.setName("submit")
            val panelEnd = site.body.statements.indexOfFirst { it === expressionStatement(flat[5]) }
            check(panelEnd >= 0)
            site.body.addStatement(panelEnd + 1, StaticJavaParser.parseStatement("$BATCH.submit();"))
            toggles.forEach { check(expressionStatement(it).remove()) }
            if (icon.nameAsString == "renderWidget") {
                icon.setName("extractWidgetRenderState")
                base.setName("extractWidgetRenderState")
            }
            iconPose.setType("org.joml.Matrix3x2fStack")
            iconMoves.first().setName("pushMatrix")
            iconMoves[1].arguments.removeLast()
            iconMoves[2].arguments.removeLast()
            iconMoves.last().setName("popMatrix")
        }
    }

    private fun transformStack(site: PoseSite) = site.body.findAll(MethodCallExpr::class.java).single {
        it.nameAsString == "of" && it.scope.orElse(null)?.toString() == "TransformStack" &&
            it.arguments.singleOrNull()?.toString() == site.variable.nameAsString
    }

    private fun blockDraw(site: PoseSite, model: String, scaled: Boolean): Pair<MethodCallExpr, MethodCallExpr> {
        val draw = site.body.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "render" && it.arguments.singleOrNull()?.toString() == site.graphics &&
                it.scope.orElse(null)?.toString()?.contains(model) == true
        }
        val scope = draw.scope.orElseThrow().asMethodCallExpr()
        val factory = if (scaled) {
            require(scope.nameAsString == "scale" && scope.arguments.single().toString() == "20")
            scope.scope.orElseThrow().asMethodCallExpr()
        } else scope
        require(factory.nameAsString == "of" && factory.scope.orElseThrow().toString() == "GuiGameElement" && factory.arguments.size == 1)
        return factory to draw
    }

    private fun batchDeclaration(site: PoseSite) = StaticJavaParser.parseStatement(
        "${batchType()} $BATCH = ${batchType()}.equipmentPreview(${site.graphics});"
    )

    private fun useBatch(factory: MethodCallExpr, draw: MethodCallExpr) {
        factory.setScope(NameExpr(BATCH)).setName("block")
        draw.setName("draw").arguments.clear()
    }
}
