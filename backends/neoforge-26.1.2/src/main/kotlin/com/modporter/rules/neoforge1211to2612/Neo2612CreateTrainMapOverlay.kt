package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.Statement
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Keep the source's picking traversal while submitting its map sprites and screen overlays in visual order. */
internal class Neo2612CreateTrainMapOverlay(
    private val project: Path,
    private val targetPonderPinned: Boolean,
    private val targetFtbPinned: Boolean
) {
    private val snapshot = Neo2612CreateSourceSnapshot()
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.gui" }
    private val atlasProven by lazy {
        val assets = project.resolve("src/main/resources/assets/create/textures/gui")
        runCatching {
            ATLAS_HASHES.all { (file, expected) ->
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(assets.resolve(file)))) == expected
            }
        }.getOrDefault(false)
    }
    private var used = false

    fun plan(unit: CompilationUnit): List<() -> Unit>? {
        val owner = unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null)
        if (owner == MANAGER && targetPonderPinned && snapshot.matches(project) && atlasProven) {
            val action = manager(unit, "$pkg.LegacyTrainMapLayers")
            used = true
            return listOf(action)
        }
        if (owner !in FTB_OWNERS || !targetPonderPinned || !targetFtbPinned || !snapshot.matches(project) || !atlasProven) return null
        return listOf(if (owner == FTB) ftb(unit) else accessor(unit))
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val name = "LegacyTrainMapLayers"
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java") to template.replace("@PACKAGE@", pkg))
    }

    companion object {
        const val FTB_CHUNKS = "dev.ftb.mods:ftb-chunks-neoforge"
        const val FTB_LIBRARY = "dev.ftb.mods:ftb-library-neoforge"
        const val TARGET_CHUNKS = "$FTB_CHUNKS:26.1.2.11"
        const val TARGET_LIBRARY = "$FTB_LIBRARY:26.1.2.12"
        private const val MANAGER = "com.simibubi.create.compat.trainmap.TrainMapManager"
        private const val FTB = "com.simibubi.create.compat.trainmap.FTBChunksTrainMap"
        private const val CHUNKS_GUI = "dev.ftb.mods.ftbchunks.client.gui."
        private val FTB_OWNERS = setOf(FTB, "com.simibubi.create.foundation.mixin.modporter.ModPorterLargeMapScreenAccessor",
            "com.simibubi.create.foundation.mixin.modporter.ModPorterRegionMapPanelAccessor")
        // The queued atlas regions are binary alpha in these inputs.
        private val ATLAS_HASHES = mapOf(
            "widgets.png" to "7d4539fedc0e99d4045c536f0ba4990189c373fa2f2d22577f010c73fce42049",
            "trainmap_sprite_sheet.png" to "383ff2c33d09d49ffddf617812800c93f7c6e7d8f36c3b10de88d7699fa7c2e5"
        )

        private fun parentBlock(statement: Statement): BlockStmt = statement.parentNode.orElseThrow() as BlockStmt
        private fun methodBody(method: MethodDeclaration): BlockStmt = method.body.orElseThrow()
        private fun uniqueStatement(method: MethodDeclaration, text: String): Statement =
            method.findAll(Statement::class.java).single { it.toString() == text }

        private fun replaceRange(first: Statement, last: Statement, vararg lines: String) {
            val body = parentBlock(first)
            require(parentBlock(last) === body)
            val start = body.statements.indexOfFirst { it === first }
            val end = body.statements.indexOfFirst { it === last }
            check(start >= 0 && end >= start)
            for (index in end downTo start) body.statements.removeAt(index)
            for ((offset, line) in lines.withIndex()) body.addStatement(start + offset, StaticJavaParser.parseStatement(line))
        }

        private fun manager(unit: CompilationUnit, helper: String): () -> Unit {
            val owner = unit.getClassByName("TrainMapManager").orElseThrow()
            val render = owner.getMethodsByName("renderAndPick").single()
            val points = owner.getMethodsByName("drawPoints").single()
            val trains = owner.getMethodsByName("drawTrains").single()
            val enqueue = render.findAll(MethodCallExpr::class.java).filter { it.nameAsString in setOf("drawTrains", "drawPoints") }
            require(enqueue.size == 2 && enqueue.all { it.arguments.size == 6 })
            val drain = uniqueStatement(render, "graphics.bufferSource().endBatch();")
            val firstPick = enqueue.first().findAncestor(ExpressionStmt::class.java).orElseThrow()
            val stationDepth = uniqueStatement(points, "pose.translate(x - 2, y - 2, 5);")
            val stationBlock = parentBlock(stationDepth)
            val stationStart = stationBlock.statements[stationBlock.statements.indexOf(stationDepth) - 1]
            val stationEnd = stationBlock.statements.last()
            require(stationStart.toString() == "pose.pushPose();" && stationEnd.toString() == "pose.popPose();")
            val carriageStart = uniqueStatement(trains, "sprite.bind();")
            val carriageBlock = parentBlock(carriageStart)
            val carriageEnd = carriageBlock.statements.single { it.toString() == "pose.popPose();" }
            val pivots = carriageBlock.statements.filter { it.toString().startsWith("float pivot") }.map(Any::toString)
            require(pivots.size == 2)
            val signal = trains.findAll(IfStmt::class.java).single { it.condition.toString() == "trainEntry.signalState != SignalState.NOT_WAITING" }
            val carriageDepth = carriageBlock.findAll(MethodCallExpr::class.java).single {
                it.nameAsString == "translate" && it.arguments.size == 3 && it.getArgument(0).toString() == "pX - pivotX"
            }.getArgument(2).toString()
            val signalDepth = signal.thenStmt.asBlockStmt().findAll(MethodCallExpr::class.java)
                .single { it.nameAsString == "translate" }.getArgument(2).toString()
            val toggle = owner.getMethodsByName("renderToggleWidget").single()
            val togglePose = uniqueStatement(toggle, "PoseStack pose = graphics.pose();")
            val togglePop = uniqueStatement(toggle, "pose.popPose();")
            val toggleDepth = uniqueStatement(toggle, "pose.translate(0, 0, 300);")
            val togglePush = uniqueStatement(toggle, "pose.pushPose();")
            val toggleBlend = uniqueStatement(toggle, "RenderSystem.enableBlend();")
            val remove = listOf(points, trains).flatMap { method ->
                methodBody(method).statements.filter {
                    it.toString() in setOf("PoseStack pose = graphics.pose();", "RenderSystem.enableDepthTest();", "RenderSystem.enableBlend();")
                }
            }
            require(remove.size == 5)
            return {
                val statements = methodBody(render).statements
                methodBody(render).addStatement(statements.indexOfFirst { it === firstPick },
                    StaticJavaParser.parseStatement("var layers = new $helper();"))
                for (call in enqueue) call.addArgument("layers")
                for (method in listOf(trains, points)) method.addParameter(helper, "layers")
                check(drain.replace(StaticJavaParser.parseStatement("layers.submit();")))
                for (statement in remove) check(statement.remove())
                replaceRange(stationStart, stationEnd,
                    "layers.station(graphics, x, y, rotation, sprite, highlightSprite, highlight);",
                    "if (highlight) hoveredElement = station;")
                replaceRange(carriageStart, carriageEnd, pivots[0], pivots[1],
                    "layers.carriage(graphics, (float) (pX - pivotX), (float) (pY - pivotY), (float) ($carriageDepth), " +
                        "sprite, slices, rotation, sliceXShiftByRotationIndex[rotation], sliceYShiftByRotationIndex[rotation], spriteYOffset, train.mapColorIndex);")
                signal.setThenStmt(StaticJavaParser.parseBlock(
                    "{ layers.signal(graphics, (float) (frontPos.x - 0.5), (float) (frontPos.z - 0.5), (float) ($signalDepth)); }"))
                for (statement in listOf(togglePose, togglePush, togglePop, toggleBlend)) check(statement.remove())
                check(toggleDepth.replace(StaticJavaParser.parseStatement("graphics.nextStratum();")))
                unit.imports.removeIf { it.nameAsString in setOf("com.mojang.blaze3d.vertex.PoseStack",
                    "com.mojang.blaze3d.systems.RenderSystem", "com.mojang.math.Axis") }
                for (entry in unit.imports) {
                    val name = entry.nameAsString
                    if (name.startsWith("net.createmod.catnip.data.")) entry.setName(name.replace("catnip.data.", "catnip.api.data."))
                    if (name == "net.createmod.catnip.animation.AnimationTickHolder")
                        entry.setName("net.createmod.catnip.api.client.animation.AnimationTickHolder")
                }
            }
        }

        private fun ftb(unit: CompilationUnit): () -> Unit {
            val owner = unit.getClassByName("FTBChunksTrainMap").orElseThrow()
            val render = owner.getMethodsByName("renderGui").single()
            val toggle = owner.getMethodsByName("renderToggleWidgetAndTooltip").single()
            val calls = render.findAll(MethodCallExpr::class.java).filter { it.nameAsString == toggle.nameAsString }
            require(calls.size == 2 && calls.all { it.arguments.size == 3 })
            val redraw = methodBody(render).statements.filterIsInstance<ForEachStmt>().single()
            val lastPush = methodBody(render).statements.last { it.toString() == "pose.pushPose();" }
            val lastPop = methodBody(render).statements.last()
            require(lastPop.toString() == "pose.popPose();")
            val pose = uniqueStatement(render, "PoseStack pose = graphics.pose();")
            uniqueStatement(render, "pose.translate(0, 0, 300);")
            val moves = methodBody(render).statements.takeWhile { it !== lastPush }
                .flatMap { it.findAll(MethodCallExpr::class.java) }.filter { it.scope.orElse(null)?.toString() == "pose" }
            return {
                // Earlier widgets occupied depth 300, above the map and below either tooltip even when painted later.
                calls[0].addArgument(StaticJavaParser.parseExpression("() -> {}"))
                calls[1].addArgument(StaticJavaParser.parseExpression("""
                    () -> {
                        graphics.nextStratum();
                        pose.pushMatrix();
                        $redraw
                        pose.popMatrix();
                    }
                """.trimIndent()))
                toggle.addParameter("Runnable", "redrawWidgets")
                methodBody(toggle).addStatement(1, StaticJavaParser.parseStatement("redrawWidgets.run();"))
                val body = methodBody(render).statements
                val start = body.indexOfFirst { it === lastPush }
                val end = body.indexOfFirst { it === lastPop }
                check(start >= 0 && end > start)
                for (index in end downTo start) body.removeAt(index)
                pose.asExpressionStmt().expression.asVariableDeclarationExpr().getVariable(0).setType("org.joml.Matrix3x2fStack")
                for (move in moves) when (move.nameAsString) {
                    "pushPose" -> move.setName("pushMatrix")
                    "popPose" -> move.setName("popMatrix")
                    "translate", "scale" -> move.arguments.removeLast()
                }
                unit.imports.removeIf { it.nameAsString == "com.mojang.blaze3d.vertex.PoseStack" }
                for (entry in unit.imports) {
                    val name = entry.nameAsString
                    if (name in setOf("${CHUNKS_GUI}LargeMapScreen", "${CHUNKS_GUI}RegionMapPanel"))
                        entry.setName(name.replace(CHUNKS_GUI, "${CHUNKS_GUI}map."))
                    if (name.startsWith("dev.ftb.mods.ftblibrary.ui."))
                        entry.setName(name.replace("ftblibrary.ui.", "ftblibrary.client.gui.widget."))
                }
            }
        }

        private fun accessor(unit: CompilationUnit): () -> Unit {
            val target = unit.findAll(StringLiteralExpr::class.java).single { it.asString().startsWith(CHUNKS_GUI) }
            val method = unit.findAll(MethodDeclaration::class.java).singleOrNull { it.nameAsString == "modporter\$getRegionPanel" }
            return {
                target.setValue(target.asString().replace(CHUNKS_GUI, "${CHUNKS_GUI}map."))
                method?.setType("${CHUNKS_GUI}map.RegionMapPanel")
            }
        }
    }
}
